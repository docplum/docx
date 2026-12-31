package org.docplum.docx.internal.ooxml.opc;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.ooxml.Xml;

import org.apache.pdfbox.io.RandomAccessReadBuffer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.zip.ZipEntry.*;
import static org.docplum.docx.checks.Assertions.rejects;
import static org.docplum.docx.checks.Assertions.require;

/** 只读包的边界。试件由 JDK 写入，修改特定字段来区分目录、局部头和实际数据。 */
public final class PackageSourceChecks {
    private PackageSourceChecks() {}

    public static void run(DocxFixtures docs) throws IOException {
        byte[] bytes = sample();
        var file = docs.dir().resolve("部件.zip");
        rejects(() -> DocxDocument.open(docs.dir()));
        Files.write(file, bytes);
        try (var disk = PackageSource.open(file); var memory = PackageSource.open(bytes)) {
            require(file.toRealPath().equals(disk.original()) && memory.original() == null, "包的来源路径错误");
            interleave(disk);
            interleave(memory);
        }
        // ZIP 有效但缺失 DOCX 主文档。目录打开后的解析失败也必须归还游标。
        try (var data = new RandomAccessReadBuffer(bytes)) {
            data.seek(3);
            rejects(() -> DocxDocument.open(data));
            require(!data.isClosed() && data.getPosition() == 3, "解析失败后未恢复原位置");
        }
        var buffer = little(bytes);
        int end = bytes.length - ENDHDR;
        int central = buffer.getInt(end + ENDOFF);
        var comment = Arrays.copyOf(bytes, bytes.length + ENDHDR);
        little(comment).putShort(end + ENDCOM, (short) ENDHDR).putInt(bytes.length, (int) ENDSIG)
                .putInt(bytes.length + ENDOFF, bytes.length);
        // 注释末端自称是一个空包。文件和流都应找到有实际条目的目录。
        Files.write(file, comment);
        try (var disk = PackageSource.open(file); var source = PackageSource.open(new ByteArrayInputStream(comment))) {
            interleave(disk);
            interleave(source);
        }
        // 伪记录引用真实的起点与条目数，但其目录范围越过了真正的结束记录。
        System.arraycopy(bytes, end, comment, bytes.length, ENDHDR);
        little(comment).putInt(bytes.length + ENDSIZ, bytes.length - central);
        Files.write(file, comment);
        try (var disk = PackageSource.open(file)) {
            interleave(disk);
        }
        // 同一处长度矛盾在没有有效目录时必须拒绝。
        rejects(() -> read(changed(comment, end, 0), "字"));
        zip64(bytes, end, central);

        // 中央目录结束记录被截去。即使本地头和正文仍在，也不能当作完整包读取。
        rejects(() -> read(Arrays.copyOf(bytes, end), "字"));
        rejects(() -> read(Arrays.copyOf(bytes, bytes.length - 1), "字"));
        rejects(() -> read(changed(bytes, end + 4, 1), "字"));
        rejects(() -> read(changed(bytes, central + CENOFF, Integer.MAX_VALUE), "字"));
        rejects(() -> read(changed(bytes, central + CENSIZ, -1), "字"));
        rejects(() -> read(changed(bytes, central + CENDSK, 1), "字"));
        rejects(() -> read(changed(bytes, central + CENFLG, 1), "字"));
        rejects(() -> read(changed(bytes, LOCHOW, 8), "字"));
        rejects(() -> read(changed(bytes, LOCHDR, 0), "字"));

        int second = central + CENHDR + "字".getBytes(UTF_8).length;
        int local = buffer.getInt(second + CENOFF);
        int descriptor = local + LOCHDR + 1 + buffer.getInt(second + CENSIZ);
        require(buffer.getInt(descriptor) == EXTSIG, "试件应带数据描述符");
        byte[] wrongDescriptor = changed(bytes, descriptor + 4, 0);
        rejects(() -> read(wrongDescriptor, "B"));
        Files.write(file, wrongDescriptor);
        try (var disk = PackageSource.open(file)) {
            require(Arrays.equals(read(disk, "字"), "abcde".getBytes(UTF_8)), "应能读取其他完好的部件");
            rejects(() -> read(disk, "B"));
        }
        for (int size : new int[]{1, 30_001, Integer.MAX_VALUE}) {
            byte[] wrong = changed(bytes, second + CENLEN, size);
            little(wrong).putInt(descriptor + 12, size);
            rejects(() -> read(wrong, "B"));
        }
        // XML 已闭合、部件却少一字节。解析器不应将坏包当成正常结束。
        byte[] xml = "<doc/>".getBytes(UTF_8);
        var crc = new CRC32();
        crc.update(xml);
        try (var data = new RandomAccessReadBuffer(xml);
             var input = new PartStream("doc.xml", data, 0, xml.length + 1, STORED, xml.length + 1, crc.getValue())) {
            rejects(() -> Xml.parse(input, "doc.xml"));
        }
        // 目录和本地头一致，实际存储的数据发生变化。未访问这项时不应解压或校验它。
        byte[] damaged = bytes.clone();
        damaged[LOCHDR + "字".getBytes(UTF_8).length] ^= 1;
        Files.write(file, damaged);
        try (var disk = PackageSource.open(file); var memory = PackageSource.open(damaged)) {
            for (var source : new PackageSource[]{disk, memory}) {
                require(read(source, "B").length == 30_000, "无关部件阻碍读取");
                rejects(() -> read(source, "字"));
            }
        }
        // 改写最后一项的名称，与 B 重名。两个入口都取中央目录最后一项。
        byte[] duplicate = bytes.clone();
        int third = second + CENHDR + 1;
        duplicate[third + CENHDR] = duplicate[buffer.getInt(third + CENOFF) + LOCHDR] = 'B';
        Files.write(file, duplicate);
        try (var disk = PackageSource.open(file); var memory = PackageSource.open(duplicate)) {
            require(Arrays.equals(read(disk, "B"), new byte[]{'c'}) && Arrays.equals(read(memory, "B"), new byte[]{'c'}),
                    "重名部件应取中央目录最后一项");
        }
        // 仅模拟 OLE 头，不能据此断定输入一定设置了打开密码。
        byte[] ole = HexFormat.of().parseHex("d0cf11e0a1b11ae1");
        Files.write(file, ole);
        for (boolean disk : new boolean[]{true, false}) {
            try {
                if (disk) DocxDocument.open(file);
                else DocxDocument.open(ole);
                throw new AssertionError("不应把 OLE 当作 DOCX");
            } catch (IOException e) {
                require(e.getMessage().contains("打开密码") && e.getMessage().contains(".doc"), "未提示不支持的容器");
            }
        }
        sparseRead();
    }

    private static void zip64(byte[] bytes, int end, int central) throws IOException {
        // 保留短部件，改用 ZIP64 的完整目录结束记录和定位器。
        int count = Short.toUnsignedInt(little(bytes).getShort(end + ENDTOT));
        var buffer = little(Arrays.copyOf(bytes, bytes.length + 56 + 20));
        buffer.position(end);
        buffer.putInt(0x06064b50).putLong(44).putShort((short) 45).putShort((short) 45)
                .putLong(0).putLong(count).putLong(count).putLong(end - central).putLong(central);
        buffer.putInt(0x07064b50).putInt(0).putLong(end).putInt(1);
        buffer.putInt((int) ENDSIG).putInt(0).putInt(-1).putLong(-1).putShort((short) 0);
        try (var source = PackageSource.open(buffer.array())) {
            interleave(source);
        }
        buffer.putLong(end + 56 + 8, Long.MAX_VALUE);
        rejects(() -> read(buffer.array(), "B"));
    }

    private static byte[] sample() throws IOException {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            var first = new ZipEntry("字");
            byte[] value = "abcde".getBytes(UTF_8);
            var crc = new CRC32();
            crc.update(value);
            first.setMethod(ZipEntry.STORED);
            first.setSize(value.length);
            first.setCrc(crc.getValue());
            zip.putNextEntry(first);
            zip.write(value);
            zip.putNextEntry(new ZipEntry("B"));
            zip.write("xyz".repeat(10_000).getBytes(UTF_8));
            zip.putNextEntry(new ZipEntry("C"));
            zip.write('c');
        }
        return out.toByteArray();
    }

    private static void interleave(PackageSource source) throws IOException {
        try (var stored = source.openPart("字"); var compressed = source.openPart("B")) {
            require(stored.read() == 'a' && compressed.read() == 'x' && stored.skip(2) == 2
                    && stored.read() == 'd' && compressed.readAllBytes().length == 29_999
                    && stored.read() == 'e' && stored.read() == -1, "部件游标串读或跨越数据边界");
        }
    }

    private static void sparseRead() throws IOException {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("media"));
            byte[] chunk = new byte[8192];
            new java.util.Random(16).nextBytes(chunk);
            for (int i = 0; i < 512; i++) zip.write(chunk);
            zip.putNextEntry(new ZipEntry("small"));
            zip.write('s');
        }
        var data = new RandomAccessReadBuffer(out.toByteArray()) {
            long bytes;
            @Override public int read(byte[] buffer, int start, int count) throws IOException {
                int n = super.read(buffer, start, Math.min(11, count));
                if (n > 0) bytes += n;
                return n;
            }
        };
        try (data) {
            data.seek(4);
            try (var source = PackageSource.open(data)) {
                require(Arrays.equals(read(source, "small"), new byte[]{'s'}), "短读损坏了小部件");
            }
            require(data.getPosition() == 4 && data.bytes < data.length() / 2, "随机读入口复制了无关媒体或未恢复位置");
        }
    }

    private static ByteBuffer little(byte[] bytes) { return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN); }
    private static byte[] changed(byte[] bytes, int at, int value) {
        return little(bytes.clone()).putInt(at, value).array();
    }
    private static void read(byte[] bytes, String name) throws IOException {
        try (var source = PackageSource.open(bytes)) { read(source, name); }
    }
    private static byte[] read(PackageSource source, String name) throws IOException {
        try (var input = source.openPart(name)) { return input.readAllBytes(); }
    }
}

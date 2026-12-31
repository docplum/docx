package org.docplum.docx.internal.typography.font;

import org.apache.fontbox.ttf.OTFParser;
import org.apache.fontbox.ttf.TTFParser;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.docplum.docx.internal.typography.font.FontNames.fontKey;

/**
 * 选字前只读 OpenType 目录、名称、样式和字符覆盖范围。TTC 成员共享文件，所有表偏移均相对文件首字节。
 * 需保留每种语言下的族名、全名和首选族名，才能在解析轮廓前识别「等线」等本地化名称。
 */
public record FontIndex(Path path, long start, int faceIndex, Set<String> names, boolean trueType,
                        int weight, boolean italic, boolean lastResort, BitSet blocks, Sbix sbix) {
    public record Source(Path path, boolean explicitFile) {}

    public static List<Source> supplied(Path[] paths, Path target) throws IOException {
        var sources = new LinkedHashMap<Path, Source>();
        for (Path path : paths) {
            if (Files.isDirectory(path)) {
                var files = directory(path.toRealPath());
                if (files.isEmpty()) throw new IOException("指定的目录中没有字体文件 " + path);
                for (Path file : files) sources.putIfAbsent(file, new Source(file, false));
            } else {
                if (!Files.isRegularFile(path)) throw new IOException("指定的字体文件不存在 " + path);
                var file = path.toRealPath();
                sources.put(file, new Source(file, true));
            }
        }
        if (target != null && Files.exists(target)) {
            for (Path file : sources.keySet()) {
                if (Files.isSameFile(file, target)) throw new IOException("输出路径不能覆盖指定字体");
            }
        }
        return List.copyOf(sources.values());
    }

    static List<Path> directory(Path root) throws IOException {
        var files = new ArrayList<Path>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                if (attrs.isRegularFile() && (name.endsWith(".ttf") || name.endsWith(".ttc")
                        || name.endsWith(".otf") || name.endsWith(".otc"))) files.add(file);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFileFailed(Path file, IOException ex) throws IOException {
                if (file.equals(root)) throw ex;
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(null);
        return files;
    }

    public static List<FontIndex> read(Path path) throws IOException {
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            var fonts = new ArrayList<FontIndex>();
            if (file.readInt() == 0x74746366) { // ttcf
                file.readInt();
                int count = file.readInt();
                if (count <= 0 || 12L + 4L * count > file.length()) throw new IOException("字体集合目录无效 " + path);
                for (int i = 0; i < count; i++) {
                    file.seek(12L + 4L * i);
                    scan(path, file, Integer.toUnsignedLong(file.readInt()), i, fonts);
                }
            } else scan(path, file, 0, 0, fonts);
            return fonts;
        }
    }

    private static void scan(Path path, RandomAccessFile file, long start, int faceIndex, List<FontIndex> fonts)
            throws IOException {
        file.seek(start);
        int format = file.readInt();
        if (format != 0x00010000 && format != 0x4f54544f && format != 0x74727565) return;
        int count = file.readUnsignedShort();
        file.seek(start + 12);
        byte[] entries = new byte[count * 16];
        file.readFully(entries);
        var directory = ByteBuffer.wrap(entries);
        boolean glyf = false, cff = false;
        Sbix sbix = null;
        long head = -1, os = -1, name = -1, cmap = -1;
        int nameBytes = 0, cmapBytes = 0;
        long size = file.length();
        for (int i = 0; i < count; i++) {
            int tag = directory.getInt();
            directory.getInt();
            long offset = Integer.toUnsignedLong(directory.getInt());
            long length = Integer.toUnsignedLong(directory.getInt());
            if (offset + length > size) continue;
            switch (tag) {
                case Sbix.TAG -> sbix = new Sbix(path, offset, length);
                case 0x676c7966 -> glyf = true; // glyf
                case 0x43464620 -> cff = true; // CFF
                case 0x68656164 -> { if (length >= 46) head = offset; } // head
                case 0x4f532f32 -> { if (length >= 10) os = offset; } // OS/2
                case 0x636d6170 -> { // cmap 过大时跳过预筛，不限制字体本身。
                    cmap = offset;
                    if (length <= 1024 * 1024) cmapBytes = (int) length;
                }
                case 0x6e616d65 -> { // name 的字符串起点、记录偏移和长度各为一个无符号短整数。
                    name = offset;
                    nameBytes = (int) Math.min(length, 3 * 65535);
                }
                default -> { }
            }
        }
        if ((!glyf && !cff) || head < 0 || nameBytes < 6) return;
        int weight = 400;
        if (os >= 0) {
            file.seek(os + 4);
            weight = file.readUnsignedShort();
            file.readUnsignedShort();
            if (!canSubset(file.readUnsignedShort())) return;
        }
        // OpenType head.flags 位 14 表示区段通用图示，cmap 命中不代表有对应字符的真实字形。
        file.seek(head + 16);
        boolean lastResort = (file.readUnsignedShort() & 0x4000) != 0;
        file.seek(head + 44);
        boolean italic = (file.readUnsignedShort() & 2) != 0;
        var bytes = new byte[nameBytes];
        file.seek(name);
        file.readFully(bytes);
        var data = ByteBuffer.wrap(bytes);
        int records = Short.toUnsignedInt(data.getShort(2)), base = Short.toUnsignedInt(data.getShort(4));
        var names = new HashSet<String>();
        for (int i = 0, pos = 6; i < records && pos + 12 <= nameBytes; i++, pos += 12) {
            int id = data.getShort(pos + 6);
            if (id != 1 && id != 4 && id != 6 && id != 16) continue;
            int platform = data.getShort(pos);
            int length = Short.toUnsignedInt(data.getShort(pos + 8));
            int offset = base + Short.toUnsignedInt(data.getShort(pos + 10));
            if (length == 0 || offset + length > nameBytes) continue;
            var charset = platform == 0 || platform == 3 ? StandardCharsets.UTF_16BE : StandardCharsets.ISO_8859_1;
            String value = new String(bytes, offset, length, charset);
            names.add(fontKey(value));
        }
        if (!names.isEmpty()) fonts.add(new FontIndex(path, start, faceIndex, Set.copyOf(names), glyf, weight, italic, lastResort,
                coverage(file, cmap, cmapBytes), sbix));
    }

    // 通用文字和符号区逐码位标记映射区间，避免为少数字符打开多份大型中日韩字库。
    // 从中日韩标点区起保留每 256 个码位一组的预筛。实际字形仍由 FontBox 确认。
    private static int coverageIndex(int cp) {
        return cp < 0x3000 ? cp : 0x3000 + ((cp - 0x3000) >>> 8);
    }

    // 符号字库有单独的 F000 映射，其他格式或不完整的数据一律交回原来的解析路径。
    private static BitSet coverage(RandomAccessFile file, long offset, int length) throws IOException {
        if (length < 4) return null;
        byte[] bytes = new byte[length];
        file.seek(offset);
        file.readFully(bytes);
        var table = ByteBuffer.wrap(bytes);
        int records = table.getChar(2);
        if (4 + 8 * records > length) return null;
        var blocks = new BitSet();
        var seen = new HashSet<Integer>();
        for (int i = 0, pos = 4; i < records; i++, pos += 8) {
            int platform = table.getChar(pos), encoding = table.getChar(pos + 2);
            if (platform == 3 && encoding == 0) return null;
            if (platform != 0 && !(platform == 3 && (encoding == 1 || encoding == 10))) continue;
            int base = table.getInt(pos + 4);
            if (base < 0 || base > length - 2) return null;
            if (!seen.add(base)) continue;
            int format = table.getChar(base);
            if (format == 14) continue; // 变体选择符，不提供基础映射。
            if (format == 4) {
                if (base > length - 16) return null;
                int twice = table.getChar(base + 6);
                if (twice % 2 != 0 || base + 16 + twice * 4 > length) return null;
                for (int j = 0; j < twice; j += 2) {
                    int start = table.getChar(base + 16 + twice + j), end = table.getChar(base + 14 + j);
                    if (start > end) return null;
                    blocks.set(coverageIndex(start), coverageIndex(end) + 1);
                }
            } else if (format == 12 || format == 13) {
                if (base > length - 16) return null;
                int groups = table.getInt(base + 12);
                if (groups < 0 || groups > (length - base - 16) / 12) return null;
                for (int j = 0, p = base + 16; j < groups; j++, p += 12) {
                    int start = table.getInt(p), end = table.getInt(p + 4);
                    if (start < 0 || start > end || end > Character.MAX_CODE_POINT) return null;
                    blocks.set(coverageIndex(start), coverageIndex(end) + 1);
                }
            } else return null;
        }
        return blocks.isEmpty() ? null : blocks;
    }

    public boolean mayContain(int cp) {
        return blocks == null || blocks.get(coverageIndex(cp));
    }

    // 集合成员可能共用轮廓。仅将该成员引用的表交给 FontBox，避免为选中第 N 个字型
    // 逐个解码前 N-1 个字型。原文件始终只读，单字体视图只在解析时存在。
    public TrueTypeFont open() throws IOException {
        try (var input = start == 0 ? new RandomAccessReadBufferedFile(path) : memberData()) {
            return (trueType ? new TTFParser(true) : new OTFParser(true)).parse(input);
        }
    }

    private RandomAccessReadBuffer memberData() throws IOException {
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            file.seek(start + 4);
            int count = file.readUnsignedShort();
            byte[] header = new byte[12 + count * 16];
            file.seek(start);
            file.readFully(header);
            var directory = ByteBuffer.wrap(header);
            // PDF 的文字子集只需字体度量与轮廓。sbix 另从原集合读取，不复制整张位图表。
            if (sbix != null) {
                int kept = 0;
                for (int p = 12; p < header.length; p += 16) {
                    if (directory.getInt(p) == Sbix.TAG) continue;
                    System.arraycopy(header, p, header, 12 + 16 * kept, 16);
                    kept++;
                }
                if (kept == 0) throw new IOException("字体集合成员缺少轮廓表 " + path);
                header = java.util.Arrays.copyOf(header, 12 + 16 * kept);
                directory = ByteBuffer.wrap(header);
                count = kept;
                int search = Integer.highestOneBit(kept);
                directory.putShort(4, (short) kept);
                directory.putShort(6, (short) (16 * search));
                directory.putShort(8, (short) Integer.numberOfTrailingZeros(search));
                directory.putShort(10, (short) (16 * (kept - search)));
            }
            long length = header.length;
            for (int p = 12; p < header.length; p += 16) {
                long offset = Integer.toUnsignedLong(directory.getInt(p + 8));
                long bytes = Integer.toUnsignedLong(directory.getInt(p + 12));
                if (offset + bytes > file.length()) throw new IOException("字体表越界 " + path);
                length += (bytes + 3) & ~3L;
            }
            if (length > file.length() + 3L * count || length > Integer.MAX_VALUE - 8) {
                throw new IOException("字体集合成员长度无效 " + path);
            }
            var data = ByteBuffer.allocate((int) length);
            data.put(header);
            int head = -1;
            for (int p = 12; p < header.length; p += 16) {
                int offset = data.position();
                int bytes = directory.getInt(p + 12);
                file.seek(Integer.toUnsignedLong(directory.getInt(p + 8)));
                file.readFully(data.array(), offset, bytes);
                data.putInt(p + 8, offset);
                data.position((offset + bytes + 3) & ~3);
                if (directory.getInt(p) == 0x68656164 && bytes >= 12) head = offset;
            }
            // OpenType 集合内的 head.checkSumAdjustment 无效，恢复单字体校验值。
            if (head < 0) throw new IOException("字体集合缺少 head 表 " + path);
            data.putInt(head + 8, 0);
            int sum = 0;
            for (int p = 0; p < data.capacity(); p += 4) sum += data.getInt(p);
            data.putInt(head + 8, 0xb1b0afba - sum);
            return new RandomAccessReadBuffer(data.array());
        }
    }

    public static boolean canSubset(int fsType) {
        // Restricted License、No subsetting 或 Bitmap embedding only。
        return (fsType & 0x0302) == 0;
    }
}

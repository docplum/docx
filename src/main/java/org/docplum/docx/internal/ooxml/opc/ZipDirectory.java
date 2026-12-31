package org.docplum.docx.internal.ooxml.opc;

import org.apache.pdfbox.io.RandomAccessRead;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipException;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.zip.ZipEntry.*;

/**
 * 单卷 ZIP 的按名索引。遵循 PKWARE APPNOTE §4.3、§4.5.3。
 * 目录只保存部件位置与校验信息，访问部件时才读本地头。所有偏移均为压缩包内的绝对位置。
 */
final class ZipDirectory {
    private static final long MAX32 = 0xffff_ffffL;
    private static final int DESCRIPTOR = 8;
    private static final int ZIP64_LOCATOR = 0x07064b50;
    private static final int ZIP64_END = 0x06064b50;

    private final RandomAccessRead data;
    private final long length;
    private final Index index;

    private record End(long start, long end, long count) {}
    private record Index(long start, Map<String, Entry> entries) {}
    private record Sizes(long size, long compressed, long offset) {}
    private record Entry(Sizes sizes, int flags, int method, long crc) {}

    ZipDirectory(RandomAccessRead data) throws IOException {
        this.data = data;
        length = data.length();
        index = locateIndex();
    }

    // 注释可包含看似正确的结束记录，甚至能指回真实的目录开头。
    // 只有条目数与实际结束位置吻合才接纳索引。读取错误、加密及不支持的压缩方式仍直接报告。
    private Index tryIndex(End end) throws IOException {
        if (end == null) return null;
        var entries = new HashMap<String, Entry>();
        long cursor = end.start;
        for (long i = 0; i < end.count; i++) {
            if (cursor > end.end - CENHDR) return null;
            var header = read(cursor, CENHDR);
            if (u32(header, 0) != CENSIG) return null;
            int nameSize = u16(header, CENNAM);
            int extraSize = u16(header, CENEXT);
            int fields = nameSize + extraSize + u16(header, CENCOM);
            cursor += CENHDR;
            if (nameSize == 0 || fields > end.end - cursor) return null;
            int flags = u16(header, CENFLG);
            int method = u16(header, CENHOW);
            if ((flags & 0x2041) != 0) throw new ZipException("不支持加密的 DOCX 部件");
            if (method != STORED && method != DEFLATED) {
                throw new ZipException("不支持的 DOCX 部件压缩方式 " + method);
            }
            String name = name(cursor, nameSize);
            Sizes sizes = sizes(u32(header, CENLEN), u32(header, CENSIZ), u32(header, CENOFF),
                    u16(header, CENDSK), cursor + nameSize, extraSize);
            require(sizes.offset <= end.start - LOCHDR && sizes.compressed <= end.start - sizes.offset - LOCHDR);
            require(method != STORED || sizes.compressed == sizes.size);
            if (!name.endsWith("/")) {
                // 重名时取中央目录中的最后一项。
                entries.put(name, new Entry(sizes, flags, method, u32(header, CENCRC)));
            }
            cursor += fields;
        }
        return cursor == end.end ? new Index(end.start, entries) : null;
    }

    boolean contains(String name) { return index.entries.containsKey(name); }

    InputStream open(String name) throws IOException {
        Entry entry = index.entries.get(name);
        if (entry == null) throw new IOException("DOCX 缺少部件 " + name);
        Sizes sizes = entry.sizes;
        var header = read(sizes.offset, LOCHDR);
        require(u32(header, 0) == LOCSIG && u16(header, LOCFLG) == entry.flags
                && u16(header, LOCHOW) == entry.method);
        int nameSize = u16(header, LOCNAM);
        int extraSize = u16(header, LOCEXT);
        long fields = sizes.offset + LOCHDR;
        require(nameSize + extraSize <= index.start - fields && name.equals(name(fields, nameSize)));
        long body = fields + nameSize + extraSize;
        require(sizes.compressed <= index.start - body);
        Sizes local = sizes(u32(header, LOCLEN), u32(header, LOCSIZ), 0, 0, fields + nameSize, extraSize);
        boolean descriptor = (entry.flags & DESCRIPTOR) != 0;
        require(matches(local.size, sizes.size, descriptor)
                && matches(local.compressed, sizes.compressed, descriptor)
                && matches(u32(header, LOCCRC), entry.crc, descriptor));
        if (descriptor) checkDescriptor(body + sizes.compressed, entry);
        return new PartStream(name, data, body, sizes.compressed, entry.method, sizes.size, entry.crc);
    }

    private static boolean matches(long local, long actual, boolean descriptor) {
        return local == actual || descriptor && local == 0;
    }

    // 数据描述符允许不带签名。CRC 本身也可能与签名相同，必须核对完整字段。
    private void checkDescriptor(long at, Entry entry) throws IOException {
        var bytes = read(at, (int) Math.min(24, index.start - at));
        require(descriptorMatches(bytes, 0, entry)
                || bytes.limit() >= 4 && u32(bytes, 0) == EXTSIG && descriptorMatches(bytes, 4, entry));
    }

    private static boolean descriptorMatches(ByteBuffer bytes, int at, Entry entry) {
        if (bytes.limit() < at + 12 || u32(bytes, at) != entry.crc) return false;
        Sizes s = entry.sizes;
        return u32(bytes, at + 4) == s.compressed && u32(bytes, at + 8) == s.size
                || bytes.limit() >= at + 20 && bytes.getLong(at + 4) == s.compressed && bytes.getLong(at + 12) == s.size;
    }

    private Index locateIndex() throws IOException {
        require(length >= ENDHDR);
        // 常见无注释包只需定位最后 22 字节，其他情况查找长度不超过 65535 字节的注释。
        long at = length - ENDHDR;
        var direct = tryIndex(candidate(read(at, ENDHDR), 0, at));
        if (direct != null) return direct;
        int size = (int) Math.min(length, ENDHDR + 0xffff);
        var tail = read(length - size, size);
        for (int i = 0; i < size - ENDHDR; i++) {
            var found = tryIndex(candidate(tail, i, length - size + i));
            if (found != null) return found;
        }
        throw new ZipException("DOCX 缺少有效的单卷 ZIP 中央目录，请检查文件是否完整");
    }

    private End candidate(ByteBuffer tail, int i, long at) throws IOException {
        if (u32(tail, i) != ENDSIG || u16(tail, i + ENDCOM) != tail.limit() - i - ENDHDR
                || tail.getInt(i + 4) != 0) return null;
        int count = u16(tail, i + ENDTOT);
        if (count != u16(tail, i + ENDSUB)) return null;
        long size = u32(tail, i + ENDSIZ);
        long offset = u32(tail, i + ENDOFF);
        if (offset + size == at && count <= size / CENHDR) {
            // 空 ZIP 不能带前置数据。忽略注释内自称有效、却没有对应目录的结束记录。
            if (count == 0) return at == 0 ? new End(0, 0, 0) : null;
            return new End(offset, at, count);
        }
        if (at < 20) return null;
        var locator = read(at - 20, 20);
        if (locator.getInt(0) != ZIP64_LOCATOR || locator.getInt(4) != 0 || locator.getInt(16) != 1) return null;
        long record = locator.getLong(8);
        if (record < 0 || record > at - 20 - 56) return null;
        var end = read(record, 56);
        long total = end.getLong(32);
        long bytes = end.getLong(40);
        long start64 = end.getLong(48);
        if (end.getInt(0) != ZIP64_END || end.getLong(4) != at - 20 - record - 12
                || end.getLong(16) != 0 || total < 0 || total != end.getLong(24)
                || bytes < 0 || start64 < 0 || start64 != record - bytes || total > bytes / CENHDR
                || count != 0xffff && count != total || size != MAX32 && size != bytes
                || offset != MAX32 && offset != start64) return null;
        return new End(start64, record, total);
    }

    // ZIP64 扩展域按顺序补足标成全 1 的字段。卷号原为 16 位，展开后仍必须为零。
    private Sizes sizes(long size, long compressed, long offset, int disk, long extra, int length) throws IOException {
        require(disk == 0 || disk == 0xffff);
        if (size != MAX32 && compressed != MAX32 && offset != MAX32 && disk == 0) {
            return new Sizes(size, compressed, offset);
        }
        var bytes = read(extra, length);
        for (int i = 0; i <= length - 4;) {
            int tag = u16(bytes, i);
            int n = u16(bytes, i + 2);
            i += 4;
            require(n <= length - i);
            if (tag == 1) {
                int required = (size == MAX32 ? 8 : 0) + (compressed == MAX32 ? 8 : 0)
                        + (offset == MAX32 ? 8 : 0) + (disk == 0xffff ? 4 : 0);
                require(n >= required);
                bytes.position(i);
                if (size == MAX32) size = bytes.getLong();
                if (compressed == MAX32) compressed = bytes.getLong();
                if (offset == MAX32) offset = bytes.getLong();
                if (disk == 0xffff) require(bytes.getInt() == 0);
                require(size >= 0 && compressed >= 0 && offset >= 0);
                return new Sizes(size, compressed, offset);
            }
            i += n;
        }
        throw new ZipException("DOCX 的 ZIP64 扩展信息不完整");
    }

    private String name(long position, int size) throws IOException {
        var bytes = read(position, size);
        try {
            String value = UTF_8.newDecoder().decode(bytes).toString();
            require(value.indexOf(0) < 0);
            return value;
        } catch (CharacterCodingException invalid) {
            throw new IOException("DOCX 部件名不是有效的 UTF-8", invalid);
        }
    }

    private ByteBuffer read(long position, int size) throws IOException {
        require(position >= 0 && size >= 0 && position <= length - size);
        data.seek(position);
        var bytes = new byte[size];
        data.readFully(bytes);
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static int u16(ByteBuffer bytes, int at) { return Short.toUnsignedInt(bytes.getShort(at)); }
    private static long u32(ByteBuffer bytes, int at) { return Integer.toUnsignedLong(bytes.getInt(at)); }
    private static void require(boolean valid) throws ZipException {
        if (!valid) throw new ZipException("DOCX 的 ZIP 目录、部件头或数据范围无效");
    }
}

package org.docplum.docx.internal.ooxml.opc;

import org.apache.pdfbox.io.RandomAccessRead;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;

/** 文件和内存中的完整部件共用长度与 CRC 校验。只取控件前缀或图片尺寸时不强制展开余文。 */
final class PartStream extends InputStream {
    private final String name;
    private final InputStream input;
    private final long expectedCrc;
    private final CRC32 crc = new CRC32();
    private final byte[] single = new byte[1];
    private long remaining;
    private boolean finished;

    PartStream(String name, RandomAccessRead data, long offset, long compressed, int method,
               long size, long expectedCrc) {
        this.name = name;
        var range = new Range(data, offset, compressed);
        input = method == ZipEntry.STORED ? range : new Deflated(range, compressed);
        remaining = size;
        this.expectedCrc = expectedCrc;
    }

    @Override public int read() throws IOException {
        return read(single, 0, 1) < 0 ? -1 : Byte.toUnsignedInt(single[0]);
    }

    @Override public int read(byte[] bytes, int off, int len) throws IOException {
        Objects.checkFromIndexSize(off, len, bytes.length);
        if (len == 0) return 0;
        if (finished) return -1;
        try {
            return readPart(bytes, off, len);
        } catch (EOFException truncated) {
            // XML 解析器可能把 EOFException 当成文档正常结束。压缩数据提前结束是格式错误。
            var invalid = new ZipException("DOCX 部件被截断 " + name);
            invalid.initCause(truncated);
            throw invalid;
        }
    }

    private int readPart(byte[] bytes, int off, int len) throws IOException {
        int n = 0;
        if (remaining > 0) {
            n = input.read(bytes, off, (int) Math.min(remaining, len));
            if (n <= 0) throw new ZipException("DOCX 部件长度不符 " + name);
            crc.update(bytes, off, n);
            remaining -= n;
        }
        if (remaining == 0) {
            if (input.read() != -1) throw new ZipException("DOCX 部件长度不符 " + name);
            if (crc.getValue() != expectedCrc) throw new ZipException("DOCX 部件 CRC32 不符 " + name);
            finished = true;
        }
        return n == 0 ? -1 : n;
    }

    @Override public void close() throws IOException { input.close(); }

    /** 每个流独立保存游标。部件可以交错读取，不关闭共享的随机读对象。 */
    private static final class Range extends InputStream {
        private final RandomAccessRead data;
        private final long end;
        private long position;

        Range(RandomAccessRead data, long offset, long compressed) {
            this.data = data;
            position = offset;
            end = offset + compressed;
        }

        @Override public int read() throws IOException {
            if (position == end) return -1;
            data.seek(position);
            int value = data.read();
            if (value < 0) throw new EOFException("DOCX 部件数据被截断");
            position++;
            return value;
        }

        @Override public int read(byte[] bytes, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (position == end) return -1;
            data.seek(position);
            int n = data.read(bytes, off, (int) Math.min(len, end - position));
            if (n <= 0) throw new EOFException("DOCX 部件数据被截断");
            position += n;
            return n;
        }
    }

    /** ZIP 使用无 zlib 头的 DEFLATE。按 Inflater 的 nowrap 约定只在范围末端补一次哑字节。 */
    private static final class Deflated extends InflaterInputStream {
        private final long compressed;
        private boolean padded;

        Deflated(InputStream input, long compressed) {
            super(input, new Inflater(true), 8192);
            this.compressed = compressed;
        }

        @Override protected void fill() throws IOException {
            if (padded) throw new EOFException("DOCX 的 DEFLATE 数据被截断");
            len = in.read(buf);
            if (len < 0) {
                padded = true;
                buf[0] = 0;
                len = 1;
            }
            inf.setInput(buf, 0, len);
        }

        @Override public int read(byte[] bytes, int off, int len) throws IOException {
            int n = super.read(bytes, off, len);
            if (n < 0 && (!inf.finished() || inf.getBytesRead() != compressed)) {
                throw new ZipException("DOCX 的 DEFLATE 结束位置不符");
            }
            return n;
        }

        @Override public void close() throws IOException {
            try {
                super.close();
            } finally {
                inf.end();
            }
        }
    }
}

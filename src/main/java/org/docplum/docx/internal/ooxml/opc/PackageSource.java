package org.docplum.docx.internal.ooxml.opc;

import org.apache.pdfbox.io.RandomAccessRead;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.zip.ZipException;

/** 一个打开的 OPC 包。统一管理输入的来源与寿命，所有输入共用同一个目录和部件读取器。 */
public final class PackageSource implements Closeable {
    // MS-CFB §2.2。加密的 Office 包和旧版二进制文档共用此签名。
    private static final byte[] COMPOUND_FILE = HexFormat.of().parseHex("D0CF11E0A1B11AE1");

    private final Path original;
    private final ZipDirectory directory;
    private final Closeable release;

    private PackageSource(Path original, RandomAccessRead data, Closeable release) throws IOException {
        this.original = original;
        this.release = release;
        try {
            directory = readDirectory(data);
        } catch (IOException | RuntimeException | Error failure) {
            // 目录解析失败时，外层 try-with-resources 尚未获得包。保留原异常和可能的释放错误。
            try (release) {
                throw failure;
            }
        }
    }

    public static PackageSource open(Path source) throws IOException {
        Path path = source.toRealPath();
        if (Files.isDirectory(path)) throw new IOException("DOCX 输入不能是目录 " + path);
        var data = new RandomAccessReadBufferedFile(path);
        return new PackageSource(path, data, data);
    }

    public static PackageSource open(byte[] bytes) throws IOException {
        var data = new RandomAccessReadBuffer(bytes);
        return new PackageSource(null, data, data);
    }

    public static PackageSource open(InputStream source) throws IOException {
        // PDFBox 分块缓存压缩数据，不关闭调用方的流。
        var data = new RandomAccessReadBuffer(source);
        return new PackageSource(null, data, data);
    }

    public static PackageSource open(RandomAccessRead source) throws IOException {
        long position = source.getPosition();
        return new PackageSource(null, source, () -> source.seek(position));
    }

    private static ZipDirectory readDirectory(RandomAccessRead data) throws IOException {
        try {
            return new ZipDirectory(data);
        } catch (ZipException invalid) {
            if (data.length() >= COMPOUND_FILE.length) {
                data.seek(0);
                var header = new byte[COMPOUND_FILE.length];
                data.readFully(header);
                if (Arrays.equals(header, COMPOUND_FILE)) {
                    throw new IOException("检测到 OLE 复合文件，不支持带打开密码的 DOCX 或旧版 .doc，请另存为未加密的 DOCX", invalid);
                }
            }
            throw invalid;
        }
    }

    /** 仅文件输入有可用于输出保护的原路径。 */
    public Path original() { return original; }

    boolean contains(String name) { return directory.contains(name); }

    InputStream openPart(String name) throws IOException { return directory.open(name); }

    @Override public void close() throws IOException { release.close(); }
}

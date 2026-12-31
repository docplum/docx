package org.docplum.docx.internal.typography.font;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.BitSet;

/** OpenType sbix。按需读取单个字形，字体集合中的图片表可能比所有文字轮廓大得多。 */
public record Sbix(Path path, long offset, long length) {
    static final int TAG = 0x73626978;
    private static final int PNG = 0x706e6720, JPEG = 0x6a706720, TIFF = 0x74696666;
    public record Bitmap(BufferedImage image, int ppem, int x, int y, boolean drawOutline) {}

    public Bitmap read(int id, int glyphs) throws IOException {
        if (id < 0 || id >= glyphs || length < 12) return null;
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            file.seek(offset);
            if (file.readUnsignedShort() != 1) return null;
            int flags = file.readUnsignedShort(), count = file.readInt();
            if (count <= 0 || count > 65536 || 8L + 4L * count > length) return null;
            // PDF 不依赖特定屏幕分辨率，优先使用含有该字形的最大字号。
            Bitmap best = null;
            for (int i = count - 1; i >= 0; i--) {
                file.seek(offset + 8 + 4L * i);
                long start = Integer.toUnsignedLong(file.readInt());
                long end = i + 1 == count ? length : Integer.toUnsignedLong(file.readInt());
                if (start < 8L + 4L * count || end > length || end - start < 8L + 4L * glyphs) continue;
                file.seek(offset + start);
                int ppem = file.readUnsignedShort();
                if (ppem == 0 || best != null && best.ppem() >= ppem) continue;
                try {
                    var bitmap = glyph(file, offset + start, end - start, glyphs, id, ppem, (flags & 2) != 0);
                    if (bitmap != null) best = bitmap;
                } catch (IOException | IllegalArgumentException ignored) {
                    // 单档损坏时仍可使用另一档或原有的轮廓。
                }
            }
            return best;
        }
    }

    private static Bitmap glyph(RandomAccessFile file, long strike, long size, int glyphs, int id,
                                int ppem, boolean outline) throws IOException {
        var seen = new BitSet();
        int x = 0, y = 0;
        while (id < glyphs && !seen.get(id)) {
            file.seek(strike + 4 + 4L * id);
            long start = Integer.toUnsignedLong(file.readInt());
            long end = Integer.toUnsignedLong(file.readInt());
            if (start < 8L + 4L * glyphs || end > size || end - start <= 8) return null;
            file.seek(strike + start);
            int dx = file.readShort(), dy = file.readShort(), type = file.readInt();
            if (seen.isEmpty()) {
                x = dx;
                y = dy;
            }
            if (type == 0x64757065) { // dupe 共用图像，保留原字形的偏移
                if (end - start != 10) return null;
                seen.set(id);
                id = file.readUnsignedShort();
                continue;
            }
            if (type != PNG && type != JPEG && type != TIFF) return null;
            if (end - start - 8 > 16 * 1024 * 1024) return null;
            var bytes = new byte[(int) (end - start - 8)];
            file.readFully(bytes);
            try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(stream);
                if (!readers.hasNext()) return null;
                var reader = readers.next();
                try {
                    reader.setInput(stream, true, true);
                    if ((long) reader.getWidth(0) * reader.getHeight(0) > 16 * 1024 * 1024) return null;
                    return new Bitmap(reader.read(0), ppem, x, y, outline);
                } finally {
                    reader.dispose();
                }
            }
        }
        return null;
    }
}

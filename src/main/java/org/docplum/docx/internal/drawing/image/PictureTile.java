package org.docplum.docx.internal.drawing.image;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.ooxml.DrawingProperties;

import org.w3c.dom.Element;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.function.Consumer;

import static org.docplum.docx.internal.ooxml.Xml.attr;
import static org.docplum.docx.internal.ooxml.Xml.number;

/** DrawingML 纹理的位置相对外框，重复周期由源图像素密度和 tile 缩放共同决定。 */
public final class PictureTile {
    private PictureTile() {}

    public static Media apply(Media source, Element tile, float width, float height, Consumer<String> warnings) {
        if (tile == null || width <= 0 || height <= 0) return source;
        int w = source.width(), h = source.height();
        if (source.layers() != null || (long) w * h > 16 * 1024 * 1024) {
            warnings.accept("矢量图或超大图片未平铺，保留原图");
            return source;
        }
        try (var data = new MemoryCacheImageInputStream(new ByteArrayInputStream(source.bytes()))) {
            var readers = ImageIO.getImageReaders(data);
            if (!readers.hasNext()) return source;
            var reader = readers.next();
            try {
                reader.setInput(data);
                var info = reader.getImageMetadata(0);
                var tree = info != null && info.isStandardMetadataFormatSupported()
                        ? (Element) info.getAsTree("javax_imageio_1.0") : null;
                double dx = pixel(tree, "HorizontalPixelSize") * scale(tile, "sx");
                double dy = pixel(tree, "VerticalPixelSize") * scale(tile, "sy");
                String align = attr(tile, "algn"), flip = attr(tile, "flip");
                double tx = DrawingProperties.emu(tile, "tx") + (width - w * dx) * switch (align) {
                    case "tr", "r", "br" -> 1;
                    case "t", "ctr", "b" -> .5;
                    default -> 0;
                };
                double ty = DrawingProperties.emu(tile, "ty") + (height - h * dy) * switch (align) {
                    case "bl", "b", "br" -> 1;
                    case "l", "ctr", "r" -> .5;
                    default -> 0;
                };
                // 直接反查每个像素的源位置。即使纹理极小也不会创建大量重复图层。
                int nx = samples(width, dx), ny = samples(height, dy);
                int[] xs = offsets(nx, width, tx, dx, w, flip.contains("x"));
                int[] ys = offsets(ny, height, ty, dy, h, flip.contains("y"));
                var image = PictureRegion.displayColors(reader.read(0));
                var output = new BufferedImage(nx, ny, BufferedImage.TYPE_INT_ARGB);
                int[] pixels = ((DataBufferInt) output.getRaster().getDataBuffer()).getData();
                int[] row = new int[w];
                for (int y = 0; y < ny; y++) {
                    if (y == 0 || ys[y] != ys[y - 1]) image.getRGB(0, ys[y], w, 1, row, 0, w);
                    for (int x = 0; x < nx; x++) pixels[y * nx + x] = row[xs[x]];
                }
                return PictureRegion.png(output);
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException invalid) {
            warnings.accept("未能平铺图片，保留原图");
            return source;
        }
    }

    private static double pixel(Element tree, String name) {
        // 标准 ImageIO 元数据以毫米为单位。无物理尺寸时，Mac Word 导出的纹理每像素占半磅。
        if (tree != null && tree.getElementsByTagName(name).item(0) instanceof Element size) {
            double mm = Double.parseDouble(size.getAttribute("value"));
            if (mm > 0 && Double.isFinite(mm)) return mm * 72 / 25.4;
        }
        return .5;
    }

    private static double scale(Element tile, String key) {
        String value = attr(tile, key);
        double scale = value.endsWith("%") ? Double.parseDouble(value.substring(0, value.length() - 1)) / 100
                : number(value, 100000) / 100000d;
        return scale > 0 && Double.isFinite(scale) ? scale : 1;
    }

    private static int samples(float length, double pixel) {
        return (int) Numbers.clamp(Math.round(length / pixel), 1, 4096);
    }

    private static int[] offsets(int n, float length, double origin, double pixel, int size, boolean mirror) {
        var entries = new int[n];
        for (int i = 0; i < n; i++) {
            long index = (long) Math.floor(((i + .5) * length / n - origin) / pixel);
            int source = Math.floorMod(index, size);
            if (mirror && (Math.floorDiv(index, size) & 1) != 0) source = size - 1 - source;
            entries[i] = source;
        }
        return entries;
    }
}

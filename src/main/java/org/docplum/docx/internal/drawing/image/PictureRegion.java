package org.docplum.docx.internal.drawing.image;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.model.EmfText;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.Model.BitmapLayer;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.Model.PictureLayer;
import org.docplum.docx.internal.ooxml.VmlProperties;
import org.docplum.docx.internal.ooxml.Xml;

import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceCMYK;
import org.w3c.dom.Element;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.color.ColorSpace;
import java.awt.color.ICC_ColorSpace;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.docplum.docx.internal.ooxml.Xml.attr;

/** DrawingML 源图裁剪和目标填充。相同的图片部件在每个引用位置可以有不同的可见范围。 */
public record PictureRegion(String path, Rect source, Rect fill, String transparent, Tone tone) {
    // 滤镜参数属于图片引用。缓存按解析后的值区分，同一图像部件可以有多种外观。
    public sealed interface Tone {
        Tone GRAY = new Duotone(0, 0xffffff);
        int apply(int pixel, boolean jpeg);
        default boolean addsAlpha() { return false; }
    }

    // 替色和二值化优先于色调调整。二者同时出现时，Word 按文件顺序执行。
    public record Pair(Tone first, Tone second) implements Tone {
        public static Pair of(Tone a, Tone b) {
            boolean reverse = (a instanceof Lum || a instanceof Duotone) && (b instanceof Change || b instanceof BiLevel)
                    || a instanceof Lum && b == GRAY;
            return reverse ? new Pair(b, a) : new Pair(a, b);
        }

        public boolean addsAlpha() { return first.addsAlpha() || second.addsAlpha(); }

        public int apply(int pixel, boolean jpeg) {
            // 先调光再双色时允许中间亮度超出 0..255，只有最终像素才截断。
            if (first instanceof Lum lum && second instanceof Duotone duo)
                return duo.mix(pixel, lum.adjust(luminance(pixel) / 10000d));
            return second.apply(first.apply(pixel, jpeg), jpeg);
        }
    }

    private static int luminance(int p) {
        return 2126 * (p >> 16 & 255) + 7152 * (p >> 8 & 255) + 722 * (p & 255);
    }

    public record Duotone(int dark, int light) implements Tone {
        public int apply(int pixel, boolean jpeg) {
            int level = (luminance(pixel) + 5000) / 10000;
            if (equals(GRAY)) return (pixel & 0xff000000) | level * 0x010101;
            return mix(pixel, level);
        }

        private int mix(int pixel, double level) {
            int result = pixel & 0xff000000;
            for (int shift = 0; shift <= 16; shift += 8) {
                int lo = dark >> shift & 255, hi = light >> shift & 255;
                int value = lo == hi ? lo : Numbers.clamp(Math.round(lo + (hi - lo) * level / 255), 0, 255);
                result |= value << shift;
            }
            return result;
        }
    }

    public record BiLevel(int threshold) implements Tone {
        public int apply(int pixel, boolean jpeg) {
            return (pixel & 0xff000000) | (luminance(pixel) < threshold * 10000 ? 0 : 0xffffff);
        }
    }

    public record Lum(double gain, double midpoint, boolean grayscale) implements Tone {
        // 以中灰为中心调对比度。Word 在对比度变换前后各加一半亮度，最后截到 8 位。
        public static Lum of(double bright, double contrast) {
            double gain = contrast < 0 ? 1 + contrast : 1 / (1 - contrast);
            return new Lum(gain, 127.5 * (1 + bright), false);
        }

        private double adjust(double x) {
            double relative = x + midpoint - 255;
            // 正对比度达到 100% 时增益无穷大，位于分界点的样本仍取中间值。
            return relative == 0 ? midpoint : relative * gain + midpoint;
        }

        private int channel(int x) { return Numbers.clamp(Math.round(adjust(x)), 0, 255); }

        public int apply(int p, boolean jpeg) {
            if (grayscale) return (p & 0xff000000) | channel((luminance(p) + 5000) / 10000) * 0x010101;
            return (p & 0xff000000) | channel(p >> 16 & 255) << 16 | channel(p >> 8 & 255) << 8 | channel(p & 255);
        }
    }

    public record Change(int from, int to, boolean useAlpha) implements Tone {
        public boolean addsAlpha() { return useAlpha && (to >>> 24) < 255; }

        public int apply(int pixel, boolean jpeg) {
            // JPEG 压缩会改变目标色。Word 对各 RGB 通道独立容许 16 级偏差。
            int tolerance = jpeg ? 16 : useAlpha ? 1 : 0;
            for (int shift = 0; shift < 24; shift += 8) {
                if (Math.abs((pixel >> shift & 255) - (from >> shift & 255)) > tolerance) return pixel;
            }
            if (!useAlpha) return (pixel & 0xff000000) | (to & 0xffffff);
            return Math.abs((pixel >>> 24) - (from >>> 24)) <= 1 ? to : pixel;
        }
    }

    private record Rect(double left, double top, double right, double bottom) {
        static final Rect ALL = new Rect(0, 0, 1, 1);
        double width() { return right - left; }
        double height() { return bottom - top; }
    }

    public static PictureRegion from(String path, Element crop, Element fill, Tone tone) throws IOException {
        String key = crop != null && "imagedata".equals(crop.getLocalName()) ? attr(crop, "chromakey") : "";
        return new PictureRegion(path, bounds(crop), bounds(fill), key.isBlank() ? "" : VmlProperties.legacyColor(key, ""), tone);
    }

    public static Tone legacyTone(Element data) {
        if (data == null || !attr(data, "chromakey").isBlank() || !attr(data, "gamma").isBlank()) return null;
        String gray = attr(data, "grayscale"), binary = attr(data, "bilevel");
        boolean grayscale = "t".equals(gray) || Xml.enabled(gray);
        try {
            double gain = legacyNumber(Xml.or(attr(data, "gain"), "1"));
            double black = legacyNumber(Xml.or(attr(data, "blacklevel"), "0"));
            if (!Double.isFinite(gain) || gain < 0 || !Double.isFinite(black) || Math.abs(black) > .5) return null;
            if ("t".equals(binary) || Xml.enabled(binary)) return gain == 1 && black == 0 ? new BiLevel(128) : null;
            if (gain == 1 && black == 0) return grayscale ? Tone.GRAY : null;
            // VML 直接保存对比度倍率，blacklevel 是以归一化中灰为基准的亮度偏移。
            return new Lum(gain, 255 * (.5 + black), grayscale);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static double legacyNumber(String value) {
        return value.endsWith("f") ? Integer.parseInt(value.substring(0, value.length() - 1)) / 65536d
                : Double.parseDouble(value);
    }

    public boolean original() { return tone == null && transparent.isEmpty() && source.equals(Rect.ALL) && fill.equals(Rect.ALL); }

    private static Rect bounds(Element e) throws IOException {
        if (e == null) return Rect.ALL;
        var rect = "imagedata".equals(e.getLocalName())
                ? new Rect(ratio(e, "cropleft"), ratio(e, "croptop"), 1 - ratio(e, "cropright"), 1 - ratio(e, "cropbottom"))
                : new Rect(ratio(e, "l"), ratio(e, "t"), 1 - ratio(e, "r"), 1 - ratio(e, "b"));
        if (!(rect.width() > 0 && rect.height() > 0)) throw new IOException("图片裁剪范围为空");
        return rect;
    }

    private static double ratio(Element e, String key) throws IOException {
        String v = attr(e, key);
        if (v.isBlank()) return 0;
        try {
            // DrawingML 采用千分之一百分比，VML 采用小数或以 f 结尾的 16.16 定点数。
            String value = v.strip();
            double ratio;
            if (value.endsWith("%")) ratio = Double.parseDouble(value.substring(0, value.length() - 1)) / 100;
            else if (key.startsWith("crop")) ratio = legacyNumber(value);
            else ratio = Integer.parseInt(value) / 100000d;
            if (Double.isFinite(ratio) && (!key.startsWith("crop") || ratio >= -32768 && ratio < 32768)) return ratio;
        } catch (NumberFormatException ignored) {
            // 错误的裁剪信息不能退回整张原图。
        }
        throw new IOException("图片裁剪比例无效");
    }

    public Media render(Media original) throws IOException {
        // 映射至源图坐标，先和实际像素范围取交集。不能只用 PDF 的剪切路径遮挡原图。
        double dx = source.width() / fill.width();
        double dy = source.height() / fill.height();
        double l = source.left() - fill.left() * dx;
        double t = source.top() - fill.top() * dy;
        int w = original.width(), h = original.height();
        if (original.layers() != null) {
            if (source.equals(Rect.ALL) && fill.equals(Rect.ALL)) return original;
            return crop(original, l, t, dx, dy);
        }
        int x1 = pixel(Math.max(source.left(), l), w);
        int y1 = pixel(Math.max(source.top(), t), h);
        int x2 = pixel(Math.min(source.right(), l + dx), w);
        int y2 = pixel(Math.min(source.bottom(), t + dy), h);
        if (x2 <= x1 || y2 <= y1) throw new IOException("图片裁剪范围超出原图");
        var region = new Rectangle(x1, y1, x2 - x1, y2 - y1);
        BufferedImage result = read(original, region);
        if (!transparent.isEmpty() || tone != null) result = colors(result, "jpeg".equals(original.format()));
        // 负的 srcRect 偏移或正的 fillRect 偏移需要透明留白。按原始采样密度的上限计算画布。
        if (l < 0 || t < 0 || l + dx > 1 || t + dy > 1
                || fill.left() > 0 || fill.top() > 0 || fill.right() < 1 || fill.bottom() < 1) {
            double scale = Math.min(1, 1 / Math.max(dx, dy));
            int ow = Math.max(1, (int) Math.round(w * (dx * scale)));
            int oh = Math.max(1, (int) Math.round(h * (dy * scale)));
            var canvas = new BufferedImage(ow, oh, BufferedImage.TYPE_INT_ARGB);
            int left = pixel((x1 / (double) w - l) / dx, ow), right = pixel((x2 / (double) w - l) / dx, ow);
            int top = pixel((y1 / (double) h - t) / dy, oh), bottom = pixel((y2 / (double) h - t) / dy, oh);
            var g = canvas.createGraphics();
            try {
                // 这是裁剪后像素的复制，常规叠加会把全透明像素的原始颜色变为黑色。
                g.setComposite(AlphaComposite.Src);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(result, left, top, right, bottom, 0, 0, region.width, region.height, null);
            } finally {
                g.dispose();
            }
            extendColors(canvas, result, left, top, right, bottom);
            result = canvas;
        }
        return png(result);
    }

    // 只处理裁剪后可见的源像素，在填充缩放和透明补边前完成。已有灰阶的样本值不做颜色空间往返。
    private BufferedImage colors(BufferedImage source, boolean jpeg) {
        boolean graySource = source.getColorModel().getNumColorComponents() == 1;
        if (graySource && Tone.GRAY.equals(tone)) return source;
        int w = source.getWidth(), h = source.getHeight();
        int key = transparent.isEmpty() ? -1 : Integer.parseInt(transparent, 16);
        boolean alpha = key >= 0 || source.getColorModel().hasAlpha() || tone != null && tone.addsAlpha();
        var image = new BufferedImage(w, h, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        source.getRGB(0, 0, w, h, pixels, 0, w);
        boolean raw = graySource && source.getColorModel().getComponentSize(0) == 8;
        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            if (tone != null) {
                if (raw) p = (p & 0xff000000) | source.getRaster().getSample(i % w, i / w, 0) * 0x010101;
                pixels[i] = tone.apply(p, jpeg);
            } else if ((p & 0xffffff) == key) {
                pixels[i] = key; // VML chromakey 只去掉颜色完全相同的像素。
            }
        }
        return image;
    }

    // PDF 的彩色底图和软蒙版独立缩放。透明边距若保留默认黑色，浅色图片边缘会出现灰线。
    // 只延伸裁剪后可见的边缘色，边距的透明度仍为零，不再接触已裁掉的图像数据。
    private static void extendColors(BufferedImage canvas, BufferedImage source, int left, int top, int right, int bottom) {
        if (right <= left || bottom <= top) return;
        int w = canvas.getWidth(), h = canvas.getHeight();
        var pixels = ((DataBufferInt) canvas.getRaster().getDataBuffer()).getData();
        double sx = (double) source.getWidth() / (right - left);
        double sy = (double) source.getHeight() / (bottom - top);
        var colors = source.getColorModel();
        var raster = source.getRaster();
        Object sample = null;
        boolean scaledAlpha = colors.hasAlpha() && (sx != 1 || sy != 1);
        for (int y = top; y < bottom; y++) {
            int start = y * w;
            if (scaledAlpha) {
                // 双线性插值按预乘颜色计算。只给透明度归零的采样点补回最近源色，
                // 半透明与可见像素仍保留原有的混色结果。
                int row = (int) ((y - top + .5) * sy);
                for (int x = left; x < right; x++) {
                    if ((pixels[start + x] >>> 24) == 0) {
                        int column = (int) ((x - left + .5) * sx);
                        sample = raster.getDataElements(column, row, sample);
                        pixels[start + x] = colors.getRGB(sample) & 0xffffff;
                    }
                }
            }
            Arrays.fill(pixels, start, start + left, pixels[start + left] & 0xffffff);
            Arrays.fill(pixels, start + right, start + w, pixels[start + right - 1] & 0xffffff);
        }
        for (int y = 0; y < top; y++) {
            for (int x = 0; x < w; x++) pixels[y * w + x] = pixels[top * w + x] & 0xffffff;
        }
        for (int y = bottom; y < h; y++) {
            for (int x = 0; x < w; x++) pixels[y * w + x] = pixels[(bottom - 1) * w + x] & 0xffffff;
        }
    }

    // 图片填充形状的明暗面只能叠在不透明像素上。无法确认时保留原纹理。
    public static boolean opaque(Media media) {
        int w = media.width(), h = media.height();
        if ((long) w * h > 16 * 1024 * 1024 || w <= 0 || h <= 0) return false;
        try {
            var image = read(media, new Rectangle(w, h));
            if (!image.getColorModel().hasAlpha()) return true;
            int[] row = new int[w];
            for (int y = 0; y < h; y++) {
                image.getRGB(0, y, w, 1, row, 0, w);
                for (int p : row) if ((p >>> 24) < 255) return false;
            }
            return true;
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException ex) {
            return false;
        }
    }

    static BufferedImage read(Media original, Rectangle region) throws IOException {
        try (var data = new MemoryCacheImageInputStream(new ByteArrayInputStream(original.bytes()))) {
            var readers = ImageIO.getImageReaders(data);
            if (!readers.hasNext()) throw new IOException("无法读取需要裁剪的图片");
            var reader = readers.next();
            try {
                reader.setInput(data);
                var params = reader.getDefaultReadParam();
                params.setSourceRegion(region);
                return displayColors(reader.read(0, params));
            } finally {
                reader.dispose();
            }
        }
    }

    public static Media png(BufferedImage result) throws IOException {
        Media encoded = pngIfSupported(result);
        if (encoded == null) throw new IOException("无法编码裁剪后的图片");
        return encoded;
    }

    // PNG 没有 CMYK 色彩类型。在滤镜、补边或编码之前转换，不能把黑版当作透明度。
    static BufferedImage displayColors(BufferedImage image) throws IOException {
        var model = image.getColorModel();
        if (model.getColorSpace().getType() != ColorSpace.TYPE_CMYK) return image;
        // 无配置的 8 位四色图按 DeviceCMYK 处理。ImageIO 的通用转换会显著提亮暗色。
        if (!(model.getColorSpace() instanceof ICC_ColorSpace) && !model.hasAlpha()
                && model.getTransferType() == DataBuffer.TYPE_BYTE && model.getPixelSize() == 32) {
            return PDDeviceCMYK.INSTANCE.toRGBImage(image.getRaster());
        }
        int w = image.getWidth(), h = image.getHeight();
        var rgb = new BufferedImage(w, h, model.hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        image.getRGB(0, 0, w, h, ((DataBufferInt) rgb.getRaster().getDataBuffer()).getData(), 0, w);
        return rgb;
    }

    public static Media pngIfSupported(BufferedImage result) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            if (!ImageIO.write(displayColors(result), "png", output)) return null;
        }
        return new Media(bytes.toByteArray(), "png", result.getWidth(), result.getHeight());
    }

    // 与位图相同，实际删除裁剪范围外的内容。描边先转成轮廓，避免沿新切口重新描边。
    private Media crop(Media original, double l, double t, double dx, double dy) throws IOException {
        int w = original.width(), h = original.height();
        double x1 = Math.max(0, Math.max(l, source.left())) * w;
        double y1 = Math.max(0, Math.max(t, source.top())) * h;
        double x2 = Math.min(1, Math.min(l + dx, source.right())) * w;
        double y2 = Math.min(1, Math.min(t + dy, source.bottom())) * h;
        if (!(x2 > x1 && y2 > y1)) throw new IOException("图片裁剪范围超出原图");
        double scale = Math.min(1, 1 / Math.max(dx, dy));
        int ow = Math.max(1, (int) Math.round(w * (dx * scale)));
        int oh = Math.max(1, (int) Math.round(h * (dy * scale)));
        var clip = new Rectangle2D.Double(x1, y1, x2 - x1, y2 - y1);
        var map = AffineTransform.getScaleInstance(ow / (w * dx), oh / (h * dy));
        map.translate(-l * w, -t * h);
        var result = new ArrayList<PictureLayer>();
        var crop = new Crop(result, map);
        for (var layer : original.layers()) crop.add(layer, clip);
        return Media.vector(ow, oh, result);
    }

    /** 同一幅图片共享输出坐标变换，逐个图层接收当时生效的裁剪区。 */
    public static final class Crop implements PictureLayer.Visitor<Rectangle2D, IOException> {
        private final List<PictureLayer> out;
        private final AffineTransform map;

        public Crop(List<PictureLayer> out) { this(out, new AffineTransform()); }

        private Crop(List<PictureLayer> out, AffineTransform map) {
            this.out = out;
            this.map = map;
        }

        public void add(PictureLayer layer, Rectangle2D clip) throws IOException {
            if (!clip.isEmpty()) layer.accept(this, clip);
        }

        @Override public void visit(Figure path, Rectangle2D clip) {
            clipFigure(out, path, clip, map);
        }

        @Override public void visit(Model.PatternLayer pattern, Rectangle2D clip) {
            var visible = trim(pattern.path(), clip);
            if (visible == null) return;
            var grid = new AffineTransform(map);
            grid.concatenate(pattern.grid());
            out.add(new Model.PatternLayer(map.createTransformedShape(visible), pattern.tile(), grid));
        }

        @Override public void visit(EmfText text, Rectangle2D clip) throws IOException {
            text.crop(out, clip, map);
        }

        @Override public void visit(BitmapLayer bitmap, Rectangle2D clip) throws IOException {
            var bounds = bitmap.bounds();
            var visible = clip.createIntersection(bounds);
            if (visible.isEmpty()) return;
            Media image = bitmap.image();
            if (!clip.contains(bounds)) {
                var region = new Rect((visible.getMinX() - bounds.getMinX()) / bounds.getWidth(),
                        (visible.getMinY() - bounds.getMinY()) / bounds.getHeight(),
                        (visible.getMaxX() - bounds.getMinX()) / bounds.getWidth(),
                        (visible.getMaxY() - bounds.getMinY()) / bounds.getHeight());
                if (pixel(region.right(), image.width()) <= pixel(region.left(), image.width())
                        || pixel(region.bottom(), image.height()) <= pixel(region.top(), image.height())) return;
                image = new PictureRegion("", region, Rect.ALL, "", null).render(image);
            }
            out.add(new BitmapLayer(image, map.createTransformedShape(visible).getBounds2D()));
        }
    }

    public static void clipFigure(List<PictureLayer> out, Figure path, Shape clip, AffineTransform map) {
        add(out, path.path(), path.fill(), path.opacity(), clip, map);
        if (!path.stroke().isEmpty()) {
            var pen = new BasicStroke(path.weight(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
            add(out, pen.createStrokedShape(path.path()), path.stroke(), path.opacity(), clip, map);
        }
    }

    private static void add(List<PictureLayer> out, Shape path, String color, float opacity,
                            Shape clip, AffineTransform map) {
        if (color.isEmpty()) return;
        var visible = trim(path, clip);
        if (visible != null) out.add(new Figure(map.createTransformedShape(visible), color, "", 0, opacity));
    }

    public static Shape trim(Shape path, Shape clip) {
        var bounds = path.getBounds2D();
        if (!clip.intersects(bounds)) return null;
        if (clip.contains(bounds)) return path;
        var area = new Area(path);
        area.intersect(new Area(clip));
        return area.isEmpty() ? null : area;
    }

    private static int pixel(double proportion, int length) {
        return (int) Math.round(Numbers.clamp(proportion, 0, 1) * length);
    }
}

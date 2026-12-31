package org.docplum.docx.internal.drawing.metafile;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.Model.BitmapLayer;
import org.docplum.docx.internal.model.table.CellFill;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Shape;
import java.awt.TexturePaint;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.drawing.metafile.Metafile.check;

/** 完整页面使用一次 SRCCOPY 时直接取出原图。混合图元通过独立绘制记录处理。 */
public final class EmfBitmap {
    private EmfBitmap() {}

    // MS-EMF 2.3.7.4。偏移从记录起点算，r 已去掉 8 字节的类型和长度。点阵明示两色，
    // 不像 WMF 的单色图案那样随当前文字色和背景色变动。允许头和点阵之前有对齐空隙。
    static CellFill pattern(ByteBuffer r) {
        check(r.capacity() >= 24 && r.getInt(4) == 0); // DIB_RGB_COLORS
        int info = r.getInt(8), bits = r.getInt(16);
        int header = r.getInt(12), size = r.getInt(20);
        check(info >= 32 && bits >= 32 && (header == 48 && size == 32 || header == 52 && size == 256));
        info -= 8;
        bits -= 8;
        check(info <= r.capacity() - header && bits >= info + header && bits <= r.capacity() - size);
        int height = r.getInt(info + 8), length = r.getInt(info + 20), used = r.getInt(info + 32);
        check(r.getInt(info) == 40 && r.getInt(info + 4) == 8 && (height == 8 || height == -8)
                && r.getShort(info + 12) == 1 && (length == 0 || length == size));
        if (header == 52) {
            // 32 位 BI_BITFIELDS 和 1 位索引图能表示相同的点阵。只接受确实不超过两色的图案。
            check(rgbMasks(r, info, 32));
            long mask = 0;
            int first = r.getInt(bits) & 0xffffff, second = first;
            for (int y = 0; y < 8; y++) {
                int row = height > 0 ? 7 - y : y;
                for (int x = 0; x < 8; x++) {
                    int color = r.getInt(bits + row * 32 + x * 4) & 0xffffff;
                    if (second == first) second = color;
                    check(color == first || color == second);
                    mask = (mask << 1) | (color == first ? 0 : 1);
                }
            }
            return new CellFill("%06X".formatted(first), "%06X".formatted(second), mask);
        }
        check(r.getShort(info + 14) == 1 && r.getInt(info + 16) == 0 && (used == 0 || used == 2));
        long mask = 0;
        for (int y = 0; y < 8; y++) {
            int row = height > 0 ? 7 - y : y;
            mask = mask << 8 | Byte.toUnsignedLong(r.get(bits + row * 4));
        }
        return new CellFill("%06X".formatted(r.getInt(info + 40) & 0xffffff),
                "%06X".formatted(r.getInt(info + 44) & 0xffffff), mask);
    }

    // WMF 的 R2_XORPEN 按目标像素做异或。相同图案在黑色遮罩两侧各画一次，
    // 遮罩外的原色应当完全恢复，不能近似成透明叠色。仅这类图和设备点阵笔刷需要光栅化。
    record Mix(boolean xor, Long rows, String text, String paper) {}

    private static TexturePaint monoTile(long rows, String text, String paper) {
        var tile = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        int dark = Integer.parseInt(text, 16), light = Integer.parseInt(paper, 16);
        for (int y = 0; y < 8; y++)
            for (int x = 0; x < 8; x++)
                tile.setRGB(x, y, (rows & 1L << (y * 8 + 7 - x)) == 0 ? dark : light);
        return new TexturePaint(tile, new Rectangle2D.Double(0, 0, 8, 8));
    }

    static double rasterScale(int width, int height) { return Math.min(8, 2048d / Math.max(width, height)); }

    // 三角形顶点给出 16 位 RGB，alpha 字段保留。按输出像素中心的重心坐标在三点间插值。
    // 仅为该记录的可见外框分配画布，透明区、裁剪和后续 ALPHABLEND 由普通位图路径处理。
    static BufferedImage gradient(ByteBuffer r, int vertices, AffineTransform map, Rectangle2D bounds, double scale) {
        int w = Math.max(1, (int) Math.round(bounds.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(bounds.getHeight() * scale));
        var pixels = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var transform = AffineTransform.getScaleInstance(w / bounds.getWidth(), h / bounds.getHeight());
        transform.translate(-bounds.getX(), -bounds.getY());
        transform.concatenate(map);
        double[] points = new double[6];
        int[] rgb = new int[9];
        // GRADIENTFILL 不使用顶点的 alpha，后画的三角形覆盖先画的三角形。逆序扫描可让
        // 每个像素只着色一次。索引和记录长度已在构造网格时校验，提前结束不跳过校验。
        var covered = new BitSet[h];
        for (int row = 0; row < h; row++) covered[row] = new BitSet(w);
        int remaining = w * h;
        for (int offset = r.capacity() - 12; offset >= 28 + vertices * 16 && remaining > 0; offset -= 12) {
            for (int i = 0; i < 3; i++) {
                int at = 28 + 16 * r.getInt(offset + i * 4);
                points[2 * i] = r.getInt(at);
                points[2 * i + 1] = r.getInt(at + 4);
                for (int c = 0; c < 3; c++) rgb[3 * i + c] = Short.toUnsignedInt(r.getShort(at + 8 + c * 2));
            }
            transform.transform(points, 0, points, 0, 3);
            remaining -= triangle(pixels, covered, points, rgb);
        }
        return pixels;
    }

    private static int triangle(BufferedImage image, BitSet[] covered, double[] p, int[] rgb) {
        double bx = p[2] - p[0], by = p[3] - p[1], cx = p[4] - p[0], cy = p[5] - p[1];
        double area = bx * cy - by * cx;
        check(Double.isFinite(area));
        if (area == 0) return 0;
        int top = Math.max(0, (int) Math.ceil(Math.min(p[1], Math.min(p[3], p[5])) - .5));
        int end = Math.min(image.getHeight(), (int) Math.ceil(Math.max(p[1], Math.max(p[3], p[5])) - .5));
        int count = 0;
        for (int y = top; y < end; y++) {
            // 共边按同一方向求交，左闭右开。沿相反方向给出的两条边也不会留出一道白缝。
            double left = image.getWidth(), right = 0;
            for (int i = 0; i < 6; i += 2) {
                int j = (i + 2) % 6;
                int a = p[i + 1] < p[j + 1] ? i : j, b = a == i ? j : i;
                if (y + .5 < p[a + 1] || y + .5 >= p[b + 1]) continue;
                double t = (y + .5 - p[a + 1]) / (p[b + 1] - p[a + 1]);
                double x = p[a] + t * (p[b] - p[a]);
                left = Math.min(left, x);
                right = Math.max(right, x);
            }
            int from = Math.max(0, (int) Math.ceil(left - .5));
            int until = Math.min(image.getWidth(), (int) Math.ceil(right - .5));
            for (int x = covered[y].nextClearBit(from); x < until; x = covered[y].nextClearBit(x + 1)) {
                double dx = x + .5 - p[0], dy = y + .5 - p[1];
                double b = (dx * cy - dy * cx) / area, c = (dy * bx - dx * by) / area;
                int color = 255;
                for (int i = 0; i < 3; i++) {
                    double sample = rgb[i] + b * (rgb[i + 3] - rgb[i]) + c * (rgb[i + 6] - rgb[i]);
                    color = color << 8 | Numbers.clamp((int) sample >> 8, 0, 255);
                }
                image.setRGB(x, y, color);
                covered[y].set(x);
                count++;
            }
        }
        return count;
    }

    static BufferedImage maskedPattern(Rectangle2D area, CellFill pattern, int ox, int oy,
                                       Rectangle2D inverted, String color) {
        check(area.getWidth() * area.getHeight() <= 16 * 1024 * 1024);
        var tile = pattern.tile();
        var image = new BufferedImage((int) area.getWidth(), (int) area.getHeight(), BufferedImage.TYPE_INT_ARGB);
        int ink = 0xff000000 | Integer.parseInt(color, 16);
        for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
            int dx = (int) area.getX() + x, dy = (int) area.getY() + y;
            int mask = tile.getRGB((dx - ox) & 7, (dy - oy) & 7) & 0xffffff;
            check(mask == 0 || mask == 0xffffff);
            // 白点保留目标。黑点在异或区内取画刷，在异或区外取黑色。
            if (mask == 0) image.setRGB(x, y, inverted.contains(dx, dy) ? ink : 0xff000000);
        }
        return image;
    }

    // 非矩形裁剪保留折线与孔洞，按原位图分辨率生成透明区，无须光栅化整个图表。
    static BufferedImage clipped(BufferedImage pixels, Rectangle2D bounds, Shape clip) {
        check(!bounds.isEmpty());
        int w = pixels.getWidth(), h = pixels.getHeight();
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            var map = AffineTransform.getScaleInstance(w / bounds.getWidth(), h / bounds.getHeight());
            map.translate(-bounds.getX(), -bounds.getY());
            g.setClip(map.createTransformedShape(clip));
            g.drawImage(pixels, 0, 0, null);
        } finally { g.dispose(); }
        return image;
    }

    static Model.Media composite(int width, int height, List<Model.PictureLayer> paths,
                                 Map<Integer, Mix> mixes) throws IOException {
        // 使用过采样保留渐变的细分条带，限制单张工作画布，避免按任意逻辑坐标分配内存。
        double scale = rasterScale(width, height);
        int w = Math.max(1, (int) Math.round(width * scale)), h = Math.max(1, (int) Math.round(height * scale));
        var bitmap = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var g = bitmap.createGraphics();
        try {
            var map = AffineTransform.getScaleInstance((double) w / width, (double) h / height);
            for (int i = 0; i < paths.size(); i++) {
                check(paths.get(i) instanceof Model.Figure);
                var f = (Model.Figure) paths.get(i);
                check(f.opacity() == 1);
                var op = mixes.get(i);
                if (op != null && op.xor()) g.setXORMode(Color.BLACK);
                else g.setPaintMode();
                var shape = map.createTransformedShape(f.path());
                if (!f.fill().isEmpty()) {
                    if (op != null && op.rows() != null) g.setPaint(monoTile(op.rows(), op.text(), op.paper()));
                    else g.setColor(new Color(Integer.parseInt(f.fill(), 16)));
                    g.fill(shape);
                }
                if (!f.stroke().isEmpty()) {
                    g.setColor(new Color(Integer.parseInt(f.stroke(), 16)));
                    g.setStroke(new BasicStroke((float) (f.weight() * scale), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g.draw(shape);
                }
            }
        } finally { g.dispose(); }
        var layer = new BitmapLayer(PictureRegion.png(bitmap), new Rectangle2D.Double(0, 0, width, height));
        return Model.Media.vector(width, height, List.of(layer));
    }

    public static boolean matches(byte[] source) {
        if (source.length < 88) return false;
        var in = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        return in.getInt(0) == 1 && in.getInt(40) == 0x464d4520;
    }

    public static byte[] decode(byte[] source) {
        var in = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
        if (!matches(source) || in.getInt(48) != source.length || in.getInt(8) != 0 || in.getInt(12) != 0) return null;
        int w = in.getInt(16) + 1, h = in.getInt(20) + 1;
        int offset = in.getInt(4);
        if (w <= 0 || h <= 0 || offset < 88) return null;
        byte[] result = null;
        while (offset <= source.length - 8) {
            int size = in.getInt(offset + 4);
            if (size < 8 || size > source.length - offset) return null;
            var record = in.slice(offset, size).order(ByteOrder.LITTLE_ENDIAN);
            switch (record.getInt(0)) {
                case 14 -> { return offset + size == source.length ? result : null; }
                case 21, 33, 34, 98 -> { } // 伸缩模式、保存或恢复设备上下文、ICM 模式
                case 30 -> {
                    if (size < 24 || record.getInt(8) > 0 || record.getInt(12) > 0
                            || record.getInt(16) < w || record.getInt(20) < h) return null;
                }
                case 81 -> {
                    if (result != null) return null;
                    result = bitmap(record, w, h);
                    if (result == null) return null;
                }
                default -> { return null; }
            }
            offset += size;
        }
        return null;
    }

    // STRETCHDIBITS 中的二值蒙版和色彩图也能组成一个透明图层。
    // 只有与目标像素无关的颜色和完全透明的像素可无损拆成独立图片。
    record Transfer(BufferedImage pixels, Rectangle2D bounds, int operation) {
        BufferedImage standalone() {
            // 单幅 SRCAND 只有纯黑和纯白能脱离底图表示。D & 0 得黑，D & 白保留 D。
            check(operation == AND);
            return monochrome(0);
        }

        // PSDPxax = P ^ (S & (D ^ P))。黑源取画刷，白源保留原图，同样可以用透明度表示。
        BufferedImage monochrome(int ink) {
            var result = new BufferedImage(pixels.getWidth(), pixels.getHeight(), BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < result.getHeight(); y++) for (int x = 0; x < result.getWidth(); x++) {
                int value = pixels.getRGB(x, y) & 0xffffff;
                check(value == 0 || value == 0xffffff);
                if (value == 0) result.setRGB(x, y, 0xff000000 | ink);
            }
            return result;
        }

        BufferedImage combine(Transfer next) {
            check(next != null && next.bounds.equals(bounds) && pixels.getWidth() == next.pixels.getWidth()
                    && pixels.getHeight() == next.pixels.getHeight());
            check(operation == PAINT && next.operation == AND || operation == AND && next.operation == PAINT);
            var result = new BufferedImage(pixels.getWidth(), pixels.getHeight(), BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < result.getHeight(); y++) for (int x = 0; x < result.getWidth(); x++) {
                int a = pixels.getRGB(x, y), b = next.pixels.getRGB(x, y);
                // (D | a) & b 或 (D & a) | b。D 表示原来的背景。
                int variable = (operation == PAINT ? ~a & b : a & ~b) & 0xffffff;
                if (variable == 0xffffff) continue;
                check(variable == 0);
                result.setRGB(x, y, 0xff000000 | (operation == PAINT ? a & b : b));
            }
            return result;
        }
    }

    static final int COPY = 0x00cc0020;
    static final int BRUSH_MASK = 0x00b8074a;
    private static final int PAINT = 0x00ee0086;
    private static final int AND = 0x008800c6;

    static Transfer transfer(ByteBuffer r, AffineTransform map) throws IOException {
        // MS-EMF 2.3.1。BITBLT (76)、STRETCHBLT (77) 与 ALPHABLEND (114)
        // 共用源变换和偏移。仅 BITBLT 没有独立的源尺寸，STRETCHDIBITS (81) 没有源变换。
        boolean copySize = r.getInt(0) == 76;
        boolean alpha = r.getInt(0) == 114;
        boolean blt = copySize || r.getInt(0) == 77 || alpha;
        check(r.capacity() >= (copySize ? 100 : blt ? 108 : 80));
        if (blt) {
            check(r.getFloat(52) == 1 && r.getFloat(56) == 0 && r.getFloat(60) == 0 && r.getFloat(64) == 1
                    && r.getInt(80) == 0);
        }
        int operation = r.getInt(blt ? 40 : 68);
        if (alpha) check(operation == 0x01ff0000); // AC_SRC_OVER，常量 alpha 为 255，使用每像素 alpha。
        else check(operation == PAINT || operation == AND || operation == COPY || copySize && operation == BRUSH_MASK);
        int dw = r.getInt(blt ? 32 : 72), dh = r.getInt(blt ? 36 : 76);
        check((blt ? dw > 0 && dh > 0 : dw != 0 && dh != 0) && map.getScaleX() != 0 && map.getScaleY() != 0
                && map.getShearX() == 0 && map.getShearY() == 0);
        var box = new Rectangle2D.Double(r.getInt(24) + Math.min(0d, dw), r.getInt(28) + Math.min(0d, dh),
                Math.abs((double) dw), Math.abs((double) dh));
        var bounds = map.createTransformedShape(box).getBounds2D();
        check(Double.isFinite(bounds.getX() + bounds.getY() + bounds.getWidth() + bounds.getHeight()));
        int x = blt ? source(r.getInt(44), r.getFloat(68)) : r.getInt(32);
        int y = blt ? source(r.getInt(48), r.getFloat(72)) : r.getInt(36);
        int w = copySize ? dw : r.getInt(blt ? 100 : 40), h = copySize ? dh : r.getInt(blt ? 104 : 44);
        var pixels = alpha ? alphaPixels(r, x, y, w, h) : readPixels(dib(r, blt, x, y, w, h, true));
        if (pixels.getWidth() != w || pixels.getHeight() != h) {
            pixels = pixels.getSubimage(x, y, w, h);
        }
        // 目标矩形反向与窗口反向互相抵消。DIB 已按扫描行解码，只对裁片应用净反射。
        boolean flipX = (map.getScaleX() < 0) != (dw < 0), flipY = (map.getScaleY() < 0) != (dh < 0);
        if (flipX || flipY) {
            var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            var g = image.createGraphics();
            try {
                g.drawImage(pixels, flipX ? w : 0, flipY ? h : 0, flipX ? -w : w, flipY ? -h : h, null);
            } finally { g.dispose(); }
            pixels = image;
        }
        return new Transfer(pixels, bounds, alpha ? COPY : operation);
    }

    private static boolean rgbMasks(ByteBuffer r, int info, int depth) {
        if (r.getShort(info + 14) != depth || r.getInt(info + 16) != 3 || r.getInt(info + 32) != 0) return false;
        int red = r.getInt(info + 40), green = r.getInt(info + 44), blue = r.getInt(info + 48);
        return depth == 32 && red == 0xff0000 && green == 0xff00 && blue == 0xff
                || depth == 16 && red == 0xf800 && green == 0x07e0 && blue == 0x001f;
    }

    private static BufferedImage alphaPixels(ByteBuffer r, int x, int y, int w, int h) {
        int info = r.getInt(84), bits = r.getInt(92), n = r.getInt(96);
        check(info >= 108 && r.getInt(88) == 52 && info <= r.capacity() - 52 && bits >= info + 52
                && n > 0 && bits <= r.capacity() - n && r.getInt(info) == 40 && r.getShort(info + 12) == 1
                && rgbMasks(r, info, 32));
        int width = r.getInt(info + 4), height = r.getInt(info + 8);
        check(x >= 0 && y >= 0 && w > 0 && h > 0 && x + (long) w <= width && y + (long) h <= height
                && (long) width * height == n / 4 && n % 4 == 0 && (r.getInt(info + 20) == 0 || r.getInt(info + 20) == n));
        return premultiplied(r, bits + ((height - y - 1) * width + x) * 4, -4 * width, w, h);
    }

    // 普通 BMP 解码会丢弃高字节。EMF 的 ALPHABLEND 与 EMF+ 的 PARGB 都明确给出了
    // 预乘的四路样本。调用处先校验源区和步长，按实际扫描行方向交给同一解码器。
    static BufferedImage premultiplied(ByteBuffer r, int first, int stride, int w, int h) {
        var pixels = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE);
        var data = ((DataBufferInt) pixels.getRaster().getDataBuffer()).getData();
        for (int row = 0; row < h; row++) {
            int pos = first + row * stride;
            for (int col = 0; col < w; col++) {
                int p = r.getInt(pos + col * 4), a = p >>> 24;
                check((p & 255) <= a && ((p >>> 8) & 255) <= a && ((p >>> 16) & 255) <= a);
                data[row * w + col] = p;
            }
        }
        return pixels;
    }

    private static int source(int origin, float translation) {
        double position = origin + (double) translation;
        check(position >= 0 && position <= Integer.MAX_VALUE && position == Math.rint(position));
        return (int) position;
    }

    private static BufferedImage readPixels(byte[] bytes) throws IOException {
        check(bytes != null);
        var data = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes));
        var image = ImageIO.read(data);
        check(image != null);
        return image;
    }

    // 两种 WMF 记录都把 DIB 放在目标矩形之后。非拉伸的记录没有单独的源高度与宽度。
    static Transfer classic(ByteBuffer r, AffineTransform map, Shape excluded, int type) throws IOException {
        // META_STRETCHDIB 比 META_DIBSTRETCHBLT 多一个 ColorUsage，不能将调色板索引当作 RGB。
        boolean usage = type == 0x0f43;
        if (usage) check(r.getShort(4) == 0);
        int info = usage ? 22 : type == 0x0b41 ? 20 : 16;
        check(r.capacity() >= info + 40 && r.getInt(info - 12) == 0 && r.getInt(info) == 40);
        int op = r.getInt(0);
        check(op == COPY || excluded == null && (op == AND || op == PAINT));
        check(map.getScaleX() > 0 && map.getScaleY() > 0 && map.getShearX() == 0 && map.getShearY() == 0);
        var box = new Rectangle2D.Double(r.getShort(info - 2), r.getShort(info - 4),
                r.getShort(info - 6), r.getShort(info - 8));
        check(!box.isEmpty());
        var bounds = map.createTransformedShape(box).getBounds2D();
        int depth = r.getShort(info + 14), colors = r.getInt(info + 32);
        if (colors == 0 && depth > 0 && depth <= 8) colors = 1 << depth;
        check(colors >= 0 && colors <= (r.capacity() - info - 40) / 4);
        int infoBytes = 40 + colors * 4, start = info + infoBytes;
        int src = usage ? 6 : type == 0x0b41 ? 4 : 8;
        var pixels = readPixels(dib(r, info, infoBytes, start, r.capacity() - start,
                r.getShort(src + 2), r.getShort(src)));
        if (excluded != null) {
            // 裁剪带的坐标在绘图平面上，先映射到原图像素，再一次性清除排除区。
            var result = new BufferedImage(pixels.getWidth(), pixels.getHeight(), BufferedImage.TYPE_INT_ARGB);
            var g = result.createGraphics();
            try {
                g.drawImage(pixels, 0, 0, null);
                g.setComposite(AlphaComposite.Clear);
                g.scale(pixels.getWidth() / bounds.getWidth(), pixels.getHeight() / bounds.getHeight());
                g.translate(-bounds.getX(), -bounds.getY());
                g.fill(excluded);
            } finally {
                g.dispose();
            }
            pixels = result;
        }
        return new Transfer(pixels, bounds, op);
    }

    private static byte[] bitmap(ByteBuffer r, int w, int h) {
        if (r.capacity() < 80 || r.getInt(68) != COPY || r.getInt(24) != 0 || r.getInt(28) != 0
                || r.getInt(72) != w || r.getInt(76) != h) return null;
        return dib(r, false, r.getInt(32), r.getInt(36), r.getInt(40), r.getInt(44), false);
    }

    private static byte[] dib(ByteBuffer r, boolean blt, int x, int y, int w, int h, boolean crop) {
        int offset = blt ? 84 : 48;
        int info = r.getInt(offset), infoBytes = r.getInt(offset + 4), pixels = r.getInt(offset + 8), bytes = r.getInt(offset + 12);
        int fixed = blt ? (r.getInt(0) == 76 ? 100 : 108) : 80;
        if (!blt && r.getInt(64) != 0 || info < fixed || info > r.capacity() - 40) return null;
        // 两者都允许从源图裁片。只有完整源矩形才能直接提取。
        int width = r.getInt(info + 4), height = r.getInt(info + 8);
        // 有些完整的 32 位 SRCCOPY 记录将源区和画布宽度都向上补齐到 4 像素，
        // 位图头和像素数组仍是原宽。只在整幅复制时使用真实宽度，不把对齐值当作像素。
        if (!crop && x == 0 && y == 0 && h == height && w == r.getInt(72) && w == ((width + 3L) & ~3L)
                && r.getShort(info + 14) == 32 && r.getInt(info + 16) == 0) w = width;
        if (x < 0 || y < 0 || w <= 0 || h <= 0 || (long) x + w > width || (long) y + h > height
                || !crop && (w != width || h != height)) return null;
        return dib(r, info, infoBytes, pixels, bytes, width, height);
    }

    private static byte[] dib(ByteBuffer r, int info, int infoBytes, int pixels, int bytes,
                              int sourceWidth, int sourceHeight) {
        if (infoBytes < 40 || info > r.capacity() - infoBytes || pixels < info + infoBytes
                || bytes <= 0 || pixels > r.capacity() - bytes || r.getInt(info) != 40) return null;
        int width = r.getInt(info + 4), height = r.getInt(info + 8);
        int depth = r.getShort(info + 14), compression = r.getInt(info + 16);
        // BI_BITFIELDS 的三个通道掩码跟在 BITMAPINFOHEADER 后，不能把它们读作调色板。
        boolean masks = infoBytes == 52 && rgbMasks(r, info, depth);
        boolean rle8 = compression == 1 && depth == 8;
        if (width <= 0 || height <= 0 || sourceWidth != width || sourceHeight != height
                || r.getShort(info + 12) != 1 || compression != 0 && !masks && !rle8
                || !(depth == 1 || depth == 4 || depth == 8 || depth == 16 || depth == 24 || depth == 32)) return null;
        long stride = ((long) width * depth + 31) / 32 * 4;
        int colors = r.getInt(info + 32);
        if (colors == 0 && depth <= 8) colors = 1 << depth;
        if (colors < 0 || colors > (infoBytes - 40) / 4) return null;
        int size = r.getInt(info + 20);
        if (rle8) {
            // BI_RLE8 以索引编码。按项目位图处理上限约束解压后的行宽和高度。
            if (colors > 256 || size <= 0 || size > bytes || stride * height > 16 * 1024 * 1024
                    || infoBytes != 40 + 4 * colors) return null;
        } else if (stride > bytes / height) return null;
        // DIB 已有 BITMAPINFO，补齐文件头后交给 JDK 的 BMP 解码器处理调色板和扫描行。
        int length = rle8 ? (int) stride * height : bytes;
        var bmp = ByteBuffer.allocate(14 + infoBytes + length).order(ByteOrder.LITTLE_ENDIAN);
        bmp.putShort((short) 0x4d42).putInt(bmp.capacity()).putInt(0).putInt(14 + infoBytes);
        bmp.put(r.slice(info, infoBytes));
        if (rle8) {
            bmp.putInt(14 + 16, 0).putInt(14 + 20, length);
            if (!decodeRle8(r.slice(pixels, size), bmp, width, height, (int) stride, colors)) return null;
        } else bmp.put(r.slice(pixels, bytes));
        return bmp.array();
    }

    // 源和目标都从底行开始，补齐字节不属于像素。拒绝越过扫描行或调色板的残缺记录。
    private static boolean decodeRle8(ByteBuffer src, ByteBuffer bmp, int width, int height, int stride, int colors) {
        int x = 0, y = 0;
        while (src.remaining() >= 2) {
            int count = src.get() & 255, value = src.get() & 255;
            if (count == 0 && value == 1) return true;
            if (y >= height) return false;
            if (count == 0 && value == 0) {
                x = 0;
                y++;
            } else if (count == 0 && value == 2) {
                if (src.remaining() < 2) return false;
                x += src.get() & 255;
                y += src.get() & 255;
                if (x > width || y >= height) return false;
            } else {
                int length = count == 0 ? value : count;
                if (length > width - x) return false;
                int offset = bmp.position() + y * stride + x;
                if (count != 0) {
                    if (value >= colors) return false;
                    Arrays.fill(bmp.array(), offset, offset + count, (byte) value);
                } else {
                    if (src.remaining() < length + (length & 1)) return false;
                    for (int i = 0; i < length; i++) {
                        byte index = src.get();
                        if ((index & 255) >= colors) return false;
                        bmp.put(offset + i, index);
                    }
                    if ((length & 1) != 0) src.get();
                }
                x += length;
            }
        }
        return false;
    }
}

package org.docplum.docx.internal.drawing.metafile;

import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.docplum.docx.internal.model.Model.BitmapLayer;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.Model.PictureLayer;

import java.awt.BasicStroke;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HexFormat;
import java.util.List;

import static org.docplum.docx.internal.drawing.metafile.Metafile.check;

/** MS-EMFPLUS。跨注释保留对象和变换，按记录顺序与 GetDC 中的 GDI 共用图层列表。 */
final class EmfPlus {
    private static final int SIGNATURE = 0x2b464d45;
    private record Saved(int id, AffineTransform map, Rectangle2D clip) {}
    private record Pen(BasicStroke stroke, int color) {}
    private enum Format { NEAR }
    private enum ImageAttributes { DEFAULT }
    // 不支持的功能可让 Dual 改读 GDI。记录损坏仍由 check 拒绝，不混用两种失败。
    static final class Unsupported extends IllegalArgumentException {}

    private final Object[] objects = new Object[64];
    private final ArrayDeque<Saved> stack = new ArrayDeque<>();
    private final List<PictureLayer> out;
    private final PictureRegion.Crop crop;
    private final int width, height;
    private final AffineTransform page;
    private int dpiX, dpiY, unit;
    private boolean dual, dc, ended;
    private AffineTransform map;
    private Rectangle2D clip;

    EmfPlus(AffineTransform frame, int width, int height, List<PictureLayer> out) {
        this.width = width;
        this.height = height;
        page = new AffineTransform(frame);
        this.out = out;
        crop = new PictureRegion.Crop(out);
    }

    static boolean isComment(ByteBuffer body) {
        return body.capacity() >= 8 && body.getInt(4) == SIGNATURE;
    }

    // Dual 在 GetDC 外有 GDI 副本时仍优先它。全在 GetDC 内也可能没有任何
    // EMF+ 绘制，只有状态、裁剪和对象声明，这时直接保留 GDI 的全部内容。
    static boolean needsPlayback(ByteBuffer in, int start) {
        if (in.capacity() - start < 16 || in.getInt(start) != 70 || in.getInt(start + 4) < 16
                || in.getInt(start + 12) != SIGNATURE) return false;
        check(in.capacity() - start >= 20 && in.getInt(start + 4) >= 20 && in.getShort(start + 16) == 0x4001);
        if ((in.getShort(start + 18) & 1) == 0) return true;
        int first = start;
        boolean dc = false, draws = false, ended = false;
        while (start <= in.capacity() - 8) {
            int type = in.getInt(start), length = in.getInt(start + 4);
            check(length >= 8 && length % 4 == 0 && length <= in.capacity() - start);
            if (type == 14) break;
            if (type == 70) {
                var body = in.slice(start + 8, length - 8).order(in.order());
                if (isComment(body)) {
                    check(!ended && body.capacity() >= 20 && body.getInt(0) == body.capacity() - 4);
                    for (int i = 8; i < body.capacity();) {
                        int size = recordLength(body, i);
                        int record = Short.toUnsignedInt(body.getShort(i));
                        check((record == 0x4001) == (start == first && i == 8));
                        if (record == 0x4001) {
                            header(body.slice(i + 12, body.getInt(i + 8)).order(in.order()), body.getShort(i + 2));
                        }
                        dc = record == 0x4004;
                        if (dc) check(size == 12);
                        if (record == 0x4002) {
                            check(size == 12 && body.getShort(i + 2) == 0 && i + size == body.capacity());
                            ended = true;
                        }
                        // Clear、FillPath、DrawPath、DrawImage、DrawString 是当前能输出图层的指令。
                        if (record == 0x4009 || record == 0x4014 || record == 0x4015
                                || record == 0x401a || record == 0x401c) draws = true;
                        i += size;
                    }
                }
            } else if (!dc) return false;
            start += length;
        }
        check(ended);
        return draws;
    }

    private static int recordLength(ByteBuffer b, int start) {
        check(b.capacity() - start >= 12);
        int length = b.getInt(start + 4), size = b.getInt(start + 8);
        check(length >= 12 && length % 4 == 0 && length <= b.capacity() - start
                && size >= 0 && size <= length - 12 && length - 12 - size < 4);
        return length;
    }

    boolean acceptsGdi() { return dc; }
    boolean dual() { return dual; }
    boolean ended() { return ended; }

    private static void header(ByteBuffer r, int flags) {
        check(r.capacity() == 16 && (flags & ~1) == 0 && version(r) && r.getInt(8) > 0 && r.getInt(12) > 0);
    }

    void read(ByteBuffer comment) throws IOException {
        check(comment.capacity() >= 20 && comment.getInt(0) == comment.capacity() - 4);
        for (int start = 8; start < comment.capacity();) {
            int length = recordLength(comment, start), size = comment.getInt(start + 8);
            int type = Short.toUnsignedInt(comment.getShort(start));
            int flags = Short.toUnsignedInt(comment.getShort(start + 2));
            var r = comment.slice(start + 12, size).order(ByteOrder.LITTLE_ENDIAN);
            check((dpiX == 0) == (type == 0x4001));
            dc = type == 0x4004;
            start += length;
            switch (type) {
                case 0x4001 -> {
                    header(r, flags);
                    dual = (flags & 1) != 0;
                    dpiX = r.getInt(8);
                    dpiY = r.getInt(12);
                }
                case 0x4002 -> {
                    check(flags == 0 && size == 0 && start == comment.capacity() && stack.isEmpty());
                    ended = true;
                }
                case 0x4004 -> {
                    check(size == 0);
                    if (clip != null) throw new Unsupported();
                }
                case 0x4030 -> {
                    check(size == 4);
                    float scale = number(r);
                    check(scale > 0);
                    if (unit != 0 || (flags != 2 && flags != 3) || scale != 1) throw new Unsupported();
                    unit = flags;
                    if (unit == 3) page.scale(dpiX / 72d, dpiY / 72d);
                    map = new AffineTransform(page);
                }
                case 0x401e, 0x401f, 0x4021, 0x4022 -> check(size == 0); // 抗锯齿、文字、插值和像素采样提示
                default -> {
                    if (unit == 0) throw new Unsupported();
                    draw(type, flags, r);
                }
            }
        }
    }

    private void draw(int type, int flags, ByteBuffer r) throws IOException {
        int slot = flags & 255, size = r.capacity();
        switch (type) {
            case 0x4008 -> {
                check(slot < objects.length && version(r));
                objects[slot] = switch (flags >>> 8) {
                    case 2 -> pen(r);
                    case 3 -> path(r);
                    case 5 -> bitmap(r);
                    case 6 -> font(r);
                    case 7 -> format(r);
                    case 8 -> {
                        check(size == 24);
                        if (r.getInt(4) != 0 || r.getInt(8) != 0 || r.getLong(16) != 0) throw new Unsupported();
                        yield ImageAttributes.DEFAULT;
                    }
                    default -> throw new Unsupported();
                };
            }
            case 0x4009 -> { // Clear
                check(flags == 0 && size == 4);
                if (!out.isEmpty() || clip != null) throw new Unsupported();
                int color = r.getInt();
                if ((color >>> 24) != 0) fill(new Rectangle2D.Double(0, 0, width, height), color);
            }
            case 0x4014, 0x4015 -> {
                var geometry = get(slot, Path2D.class);
                check(size == 4);
                if (type == 0x4014) {
                    if ((flags & 0xff00) == 0) throw new Unsupported(); // 按对象编号选择画刷
                    check((flags & 0xff00) == 0x8000);
                    fill(map.createTransformedShape(geometry), r.getInt());
                } else {
                    check((flags & 0x7f00) == 0);
                    var pen = get(r.getInt(), Pen.class);
                    // 笔宽以世界单位指定。先描边再变换，保留非等比缩放下的笔宽。
                    fill(map.createTransformedShape(pen.stroke().createStrokedShape(geometry)), pen.color());
                }
            }
            case 0x401a -> drawImage(flags, r);
            case 0x4023 -> { // SetCompositingMode
                check(size == 0);
                if (flags != 0) throw new Unsupported(); // 目前只支持 SourceOver。
            }
            case 0x401c -> {
                if (unit != 3) throw new Unsupported(); // 字体和文字布局框目前只支持同为磅。
                text(flags, r);
            }
            case 0x4025 -> {
                check(size == 4 && flags == 0);
                stack.push(new Saved(r.getInt(), new AffineTransform(map), clip));
            }
            case 0x4026 -> {
                check(size == 4 && flags == 0 && !stack.isEmpty());
                var saved = stack.pop();
                check(r.getInt() == saved.id());
                map = saved.map();
                clip = saved.clip();
            }
            case 0x402b -> {
                check(flags == 0 && size == 0);
                map.setTransform(page);
            }
            case 0x402a, 0x402c, 0x402e -> {
                check(size == (type == 0x402e ? 8 : 24));
                if (type != 0x402a && flags == 0x2000) throw new Unsupported();
                check(flags == 0);
                if (type == 0x402a) map.setTransform(page);
                // GDI+ 的前乘使用行向量，Java2D 使用列向量。
                if (type == 0x402e) map.scale(number(r), number(r));
                else map.concatenate(new AffineTransform(number(r), number(r), number(r),
                        number(r), number(r), number(r)));
                check(Double.isFinite(map.getDeterminant()) && map.getDeterminant() != 0);
            }
            case 0x4033 -> {
                check(size == 0 && (flags & 0xff00) == 0x100);
                var region = new Area(map.createTransformedShape(get(slot, Path2D.class)));
                if (!region.isRectangular()) throw new Unsupported();
                var box = region.getBounds2D();
                clip = clip == null ? box : clip.createIntersection(box);
            }
            default -> throw new Unsupported();
        }
    }

    private static Media bitmap(ByteBuffer r) throws IOException {
        check(r.capacity() >= 8);
        if (r.getInt(4) != 1) throw new Unsupported();
        check(r.capacity() >= 28);
        int w = r.getInt(8), h = r.getInt(12), stride = r.getInt(16);
        if (r.getInt(20) != 0x000e200b || r.getInt(24) != 0) throw new Unsupported(); // 未压缩 PARGB
        check(w > 0 && h > 0 && stride == 4L * w && (long) stride * h == r.capacity() - 28);
        return PictureRegion.png(EmfBitmap.premultiplied(r, 28, stride, w, h));
    }

    private void drawImage(int flags, ByteBuffer r) throws IOException {
        if ((flags & 0xff00) != 0 || unit != 2 || map.getShearX() != 0 || map.getShearY() != 0
                || map.getScaleX() <= 0 || map.getScaleY() <= 0) throw new Unsupported();
        check(r.capacity() == 40);
        var image = get(flags & 255, Media.class);
        int attributes = r.getInt();
        if (attributes != -1) get(attributes, ImageAttributes.class);
        if (r.getInt() != 2 || number(r) != 0 || number(r) != 0
                || number(r) != image.width() || number(r) != image.height()) throw new Unsupported();
        var rect = new Rectangle2D.Double(number(r), number(r), number(r), number(r));
        if (rect.isEmpty()) throw new Unsupported();
        var bounds = map.createTransformedShape(rect).getBounds2D();
        check(Double.isFinite(bounds.getX() + bounds.getY() + bounds.getWidth() + bounds.getHeight()));
        var layer = new BitmapLayer(image, bounds);
        if (clip == null) out.add(layer);
        else crop.add(layer, clip);
    }

    private <T> T get(int index, Class<T> type) {
        check(index >= 0 && index < objects.length && type.isInstance(objects[index]));
        return type.cast(objects[index]);
    }

    private static boolean version(ByteBuffer r) { return (r.getInt(0) >>> 12) == 0xdbc01; }

    private static float number(ByteBuffer r) {
        float n = r.getFloat();
        check(Float.isFinite(n));
        return n;
    }

    private static Pen pen(ByteBuffer r) {
        int options = r.getInt(8);
        check(r.getInt(4) == 0 && (options & ~0x498) == 0 && r.getInt(12) == 0);
        r.position(16);
        float width = number(r);
        int join = (options & 8) == 0 ? 0 : r.getInt();
        float limit = (options & 0x10) == 0 ? 10 : number(r);
        check(width > 0 && limit >= 1 && join >= 0 && join <= 2);
        if ((options & 0x80) != 0) check(number(r) == 0);
        // 复合画笔仅支持一条占满整个笔宽的实线，不把线间空隙涂实。
        if ((options & 0x400) != 0) check(r.getInt() == 2 && number(r) == 0 && number(r) == 1);
        var brush = r.slice().order(r.order());
        check(brush.capacity() == 12 && version(brush) && brush.getInt(4) == 0);
        int kind = join == 1 ? BasicStroke.JOIN_BEVEL : join == 2 ? BasicStroke.JOIN_ROUND : BasicStroke.JOIN_MITER;
        return new Pen(new BasicStroke(width, BasicStroke.CAP_BUTT, kind, limit), brush.getInt(8));
    }

    private static Path2D path(ByteBuffer r) {
        int count = r.getInt(4);
        check(count > 0 && r.getInt(8) == 0 && 9L * count <= r.capacity() - 12 && r.capacity() - 12 - count * 9 < 4);
        var path = new Path2D.Float(Path2D.WIND_EVEN_ODD);
        r.position(12);
        int types = 12 + count * 8;
        for (int i = 0; i < count; i++) {
            int type = Byte.toUnsignedInt(r.get(types + i));
            float x = number(r), y = number(r);
            if (type == 0) path.moveTo(x, y);
            else if (type == 3) {
                check(i > 0 && i + 2 < count && r.get(types + i + 1) == 3);
                i += 2;
                int end = Byte.toUnsignedInt(r.get(types + i));
                check(end == 3 || end == 0x83);
                path.curveTo(x, y, number(r), number(r), number(r), number(r));
                if (end == 0x83) path.closePath();
            } else {
                check(i > 0 && (type == 1 || type == 0x81));
                path.lineTo(x, y);
                if (type == 0x81) path.closePath();
            }
        }
        return path;
    }

    private static String string(ByteBuffer r, int start, int count) throws IOException {
        long length = 2L * count;
        check(count >= 0 && length <= r.capacity() - start && r.capacity() - start - length < 4);
        var text = StandardCharsets.UTF_16LE.newDecoder().decode(r.slice(start, (int) length)).toString();
        check(text.codePoints().noneMatch(Character::isISOControl));
        return text;
    }

    private static EmfTextReader.Face font(ByteBuffer r) throws IOException {
        int style = r.getInt(12);
        float size = r.getFloat(4);
        check((style & ~15) == 0 && r.getInt(8) == 3 && Float.isFinite(size) && size > 0);
        var family = string(r, 24, r.getInt(20));
        check(!family.isBlank());
        return new EmfTextReader.Face(family, -size, (style & 1) != 0, (style & 2) != 0, (style & 4) != 0,
                (style & 8) != 0, 0, StandardCharsets.UTF_16LE);
    }

    private static Format format(ByteBuffer r) {
        // 仅实现从起点绘制的单行文字，无额外边距、字距、制表符及区域。
        check(r.capacity() == 60 && (r.getInt(4) & ~0x7804) == 0 && r.getLong(12) == 0
                && r.getInt(20) == 0 && r.getInt(32) == 0 && r.getLong(36) == 0
                && r.getFloat(44) == 1 && r.getLong(52) == 0);
        return Format.NEAR;
    }

    private static String rgb(int color) { return HexFormat.of().withUpperCase().toHexDigits(color, 6); }

    private void fill(Shape shape, int color) {
        var box = shape.getBounds2D();
        check(Double.isFinite(box.getX() + box.getY() + box.getWidth() + box.getHeight()));
        if (clip != null) shape = PictureRegion.trim(shape, clip);
        if (shape != null) out.add(new Figure(shape, rgb(color), "", 0, (color >>> 24) / 255f));
    }

    private void text(int flags, ByteBuffer r) throws IOException {
        var face = get(flags & 255, EmfTextReader.Face.class);
        get(r.getInt(4), Format.class);
        check((flags & 0xff00) == 0x8000 && (r.getInt(0) >>> 24) == 255 && r.getLong(20) == 0);
        String text = string(r, 28, r.getInt(8));
        if (text.isEmpty()) return;
        var local = new AffineTransform(map);
        r.position(12);
        local.translate(number(r), number(r));
        var label = EmfTextReader.position(text, 0, 0, face, 0, rgb(r.getInt(0)), local, true);
        if (clip == null) out.add(label);
        else crop.add(label, clip);
    }
}

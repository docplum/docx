package org.docplum.docx.internal.drawing.metafile;

import org.docplum.docx.internal.drawing.effects.DrawingStroke;
import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.Model.PictureLayer;
import org.docplum.docx.internal.model.table.CellFill;

import java.awt.BasicStroke;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.NoninvertibleTransformException;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * GDI 图元文件中的矢量绘制。只解释支持的记录，不调用操作系统的图元文件播放器。
 * 不认识的绘制、裁切、混合模式使整个图元文件回退，避免把半张图当作完整结果。
 */
public final class Metafile {
    private static final int PLACEABLE = 0x9ac6cdd7;
    private static final int TNPP = 0x50504e54;
    private static final ByteOrder LE = ByteOrder.LITTLE_ENDIAN;
    private static final EmfTextReader.Face SYSTEM_FONT =
            new EmfTextReader.Face("Arial", -12, false, false, false, false, 0, EmfTextReader.ANSI);
    private final Map<Integer, Item> objects = new HashMap<>();
    private final PriorityQueue<Integer> unused = new PriorityQueue<>();
    private final ArrayDeque<State> stack = new ArrayDeque<>();
    private final List<PictureLayer> paths = new ArrayList<>();
    private final PictureRegion.Crop crop = new PictureRegion.Crop(paths);
    private final Map<Integer, EmfBitmap.Mix> mixes = new HashMap<>();
    private State state = new State();
    private int width, height, next;
    private int deviceWidth, deviceHeight;
    private double unitsX, unitsY;
    private final AffineTransform frame = new AffineTransform();
    private final boolean wmf;
    private Path2D.Float path;

    private EmfBitmap.Transfer mask;
    private record Invert(Rectangle2D bounds, String color, boolean masked) {}
    private Invert invert;
    private boolean noOp, printPreview;

    sealed interface Item permits Paint, EmfTextReader.Face, Palette, Tile {}
    private record Tile(long rows) implements Item {}
    private record Palette(int[] colors) implements Item {
        static Palette read(ByteBuffer r) {
            check(r.getShort() == 0x300);
            int count = Short.toUnsignedInt(r.getShort());
            check(count > 0 && r.remaining() == count * 4);
            int[] colors = new int[count];
            for (int i = 0; i < count; i++) {
                int c = r.getInt();
                check((c & 0x02000000) == 0); // PC_EXPLICIT 需要原设备的系统调色板。
                colors[i] = c & 0xffffff;
            }
            return new Palette(colors);
        }
    }
    private record Paint(boolean pen, String color, float width, int flags, boolean devicePixel, float[] dash,
                         CellFill pattern) implements Item {
        Paint(boolean pen, String color, float width, int flags, boolean devicePixel, float[] dash) {
            this(pen, color, width, flags, devicePixel, dash, null);
        }
        Paint(boolean pen, String color, float width) { this(pen, color, width, 0, pen && width == 0, null); }

        // EMR_EXTCREATEPEN 的几何画笔单独规定端帽和转角，尖角长度来自当前绘图状态。
        BasicStroke stroke(float weight, float limit, float[] pattern) {
            int cap = switch (flags & 0xf00) {
                case 0x100 -> BasicStroke.CAP_SQUARE;
                case 0x200 -> BasicStroke.CAP_BUTT;
                default -> BasicStroke.CAP_ROUND;
            };
            int join = switch (flags & 0xf000) {
                case 0x1000 -> BasicStroke.JOIN_BEVEL;
                case 0x2000 -> BasicStroke.JOIN_MITER;
                default -> BasicStroke.JOIN_ROUND;
            };
            return new BasicStroke(weight, cap, join, limit, pattern, 0);
        }

        Shape dashed(Shape geometry, AffineTransform transform, float limit) {
            // 路径已经映射到画布。先在逻辑坐标排完整的虚实段，再一同变换，避免用两轴平均倍率累积尾差。
            try {
                var logical = transform.createInverse().createTransformedShape(geometry);
                var pattern = DrawingStroke.pattern(dash, logical);
                return transform.createTransformedShape(stroke(width, limit, pattern).createStrokedShape(logical));
            } catch (NoninvertibleTransformException invalid) {
                throw new IllegalArgumentException(invalid);
            }
        }
    }

    // SaveDC 与 RestoreDC 复用之前积累的各条排除带，不为每次保存复制整条路径。
    private record Exclusion(Rectangle2D bounds, Exclusion previous) {
        Shape path() {
            var path = new Path2D.Double();
            for (var band = this; band != null; band = band.previous) path.append(band.bounds, false);
            return path;
        }
    }

    private static final class State {
        double x, y, w = 1, h = 1, vx, vy, vw = 1, vh = 1;
        int rule = Path2D.WIND_EVEN_ODD;
        int mode = 1, align;
        boolean opaque = true;
        String text = "000000", background = "FFFFFF";
        EmfTextReader.Face font;
        Palette palette;
        Tile tile;
        int brushX, brushY;
        boolean xor;
        Shape clip, meta;
        float miterLimit = 10;
        Exclusion excluded;
        Paint brush = new Paint(false, "FFFFFF", 0);
        Paint pen = new Paint(true, "000000", 0);
        AffineTransform world = new AffineTransform();
        int cx, cy;
        // 当前点刚用于文字时，仅后续文字可使用由 Dx 确定的终点。缺少步进时为 null。
        boolean afterText;
        Integer textEndX;

        State() {}

        State(State s) {
            x = s.x; y = s.y; w = s.w; h = s.h;
            vx = s.vx; vy = s.vy; vw = s.vw; vh = s.vh;
            rule = s.rule;
            mode = s.mode; align = s.align; opaque = s.opaque;
            palette = s.palette; tile = s.tile; xor = s.xor;
            brushX = s.brushX; brushY = s.brushY;
            text = s.text; background = s.background; font = s.font; clip = s.clip;
            excluded = s.excluded;
            meta = s.meta;
            miterLimit = s.miterLimit;
            brush = s.brush;
            pen = s.pen;
            world = new AffineTransform(s.world);
            cx = s.cx; cy = s.cy; afterText = s.afterText; textEndX = s.textEndX;
        }
    }

    private Metafile(boolean wmf) { this.wmf = wmf; }

    public static boolean wmf(byte[] source) {
        if (source.length < 18) return false;
        var b = ByteBuffer.wrap(source).order(LE);
        return b.getInt(0) == PLACEABLE || (b.getShort(0) == 1 || b.getShort(0) == 2)
                && b.getShort(2) == 9 && (b.getShort(4) == 0x100 || b.getShort(4) == 0x300);
    }

    public static Media decode(byte[] source) {
        return decode(source, wmf(source), false);
    }

    /** 图片部件可能在完整的 WMF 流之外附加零填充。裸文件仍按声明长度严格校验。 */
    public static Media decodePart(byte[] source, boolean classic) {
        return decode(source, classic, true);
    }

    private static Media decode(byte[] source, boolean classic, boolean part) {
        if (!classic && !EmfBitmap.matches(source)) return null;
        try {
            return new Metafile(classic).read(ByteBuffer.wrap(source).order(LE), part);
        } catch (BufferUnderflowException | IndexOutOfBoundsException | IllegalArgumentException | IOException ex) {
            return null;
        }
    }

    static void check(boolean condition) {
        if (!condition) throw new IllegalArgumentException("不支持或不完整的图元文件记录");
    }

    private Media read(ByteBuffer in, boolean part) throws IOException {
        if (wmf) in = classicHeader(in, part);
        int start = wmf ? in.position() : enhancedHeader(in);
        if (wmf && in.capacity() - start >= 14 && in.getShort(start + 4) == 0x0626
                && in.getShort(start + 6) == 15 && in.getInt(start + 10) == 0x43464d57) {
            var alt = embedded(in, start);
            var image = alt == null ? null : decode(alt, false, false);
            if (image != null) return image;
            start = in.position();
        }
        var plus = !wmf && EmfPlus.needsPlayback(in, start) ? new EmfPlus(frame, width, height, paths) : null;
        try {
            return records(in, start, plus);
        } catch (EmfPlus.Unsupported ex) {
            if (plus == null || !plus.dual()) return null;
            // 已经绘制的部分路径、GDI 状态和位图混合都不能带到备用流。仅重读一次，仍走原 GDI 校验。
            var fallback = new Metafile(false);
            return fallback.records(in, fallback.enhancedHeader(in), null);
        }
    }

    private Media records(ByteBuffer in, int start, EmfPlus plus) throws IOException {
        int header = wmf ? 6 : 8;
        while (start <= in.capacity() - header) {
            int type = wmf ? Short.toUnsignedInt(in.getShort(start + 4)) : in.getInt(start);
            long length = wmf ? 2L * in.getInt(start) : in.getInt(start + 4);
            check(length >= header && length <= in.capacity() - start && length % (wmf ? 2 : 4) == 0);
            int offset = start;
            var body = in.slice(start + header, (int) length - header).order(LE);
            start += (int) length;
            // 两次 PATINVERT 之间只能切换画刷、颜色和世界变换，并绘制一次 DPa 蒙版。
            if (invert != null) check(type == 24 || type == 36 || type == 37 || type == 94 || type == 76);
            if (mask != null && type == (wmf ? 0 : 14)) {
                bitmap(mask.standalone(), mask.bounds());
                mask = null;
            }
            boolean bitmap = !wmf && (type == 77 || type == 81 || type == 114);
            if (mask != null && !(wmf ? type == 0x0940 || type == 0x0b41 || type == 0x0f43 : bitmap)) return null;
            if (plus != null) {
                if (type == 70 && plus.ended()) {
                    validateFormats(body);
                    continue;
                }
                check((type == 14) == plus.ended());
                if (type == 70 && EmfPlus.isComment(body)) {
                    check(path == null);
                    plus.read(body);
                    continue;
                }
                // 按 MS-EMFPLUS §1.3.1，只在 GetDC 到下一条 EMF+ 记录之间回放 GDI。
                // GDI 使用自己的设备映射，不能再次叠加 EMF+ 世界变换。
                if (type != 14 && !plus.acceptsGdi()) continue;
            }
            if (!wmf && type == 76) {
                bitBlt(in.slice(offset, (int) length).order(LE));
                continue;
            }
            if (bitmap) {
                transfer(EmfBitmap.transfer(in.slice(offset, (int) length).order(LE), mapping()));
                continue;
            }
            if (type == (wmf ? 0 : 14)) {
                // WMF 末尾双字对齐可从文件开头或标准头起算。可选的 Placeable 前缀占 22 字节。
                // classicHeader 已核对总长，EOF 后只接受一个零填充字。
                if (wmf && classicAlignment(in, start)) start += 2;
                if (start != in.capacity() || width <= 0 || height <= 0 || paths.isEmpty() || path != null) return null;
                return mixes.isEmpty() ? Media.vector(width, height, paths)
                        : EmfBitmap.composite(width, height, paths, mixes);
            }
            if (wmf) classic(type, body);
            else enhanced(type, body);
        }
        return null;
    }

    private static void validateFormats(ByteBuffer body) {
        // EMR_COMMENT_MULTIFORMATS 有时紧随 EMF+ EOF。只核验外层结构，不解析或输出备用格式。
        check(body.capacity() >= 48 && body.getInt(4) == 0x43494447 && body.getInt(8) == 0x40000004);
        int count = body.getInt(0), formats = body.getInt(28);
        check(count >= 44 && count <= body.capacity() - 4 && body.capacity() - 4 - count < 4
                && formats >= 1 && formats <= (count - 28) / 16);
        for (int i = 0; i < formats; i++) {
            int bytes = body.getInt(40 + 16 * i), at = body.getInt(44 + 16 * i);
            check(bytes > 0 && at >= 28 + formats * 16 && at <= count - bytes);
        }
    }

    private ByteBuffer classicHeader(ByteBuffer b, boolean part) {
        int off = 0;
        if (b.getInt(0) == PLACEABLE) {
            state.x = b.getShort(6);
            state.y = b.getShort(8);
            state.w = b.getShort(10) - state.x;
            state.h = b.getShort(12) - state.y;
            int dpi = Short.toUnsignedInt(b.getShort(14));
            check(dpi > 0 && state.w != 0 && state.h != 0);
            width = Math.max(1, (int) Math.round(Math.abs(state.w) * 96 / dpi));
            height = Math.max(1, (int) Math.round(Math.abs(state.h) * 96 / dpi));
            off = 22;
        }
        long end = off + b.getInt(off + 6) * 2L;
        check(b.getShort(off + 2) == 9 && end >= off + 18 && end <= b.capacity());
        if (end < b.capacity()) {
            check(part);
            for (int i = (int) end; i < b.capacity(); i++) check(b.get(i) == 0);
            // 注释校验和、记录边界和 EOF 都只能在声明的流内解析。
            b = b.slice(0, (int) end).order(LE);
            // WMFC 的完整 EMF 副本可提前结束回放，部件填充不得掩盖截断的 WMF 终止记录。
            int last = b.capacity() - 6;
            check(classicEnd(b, last) || classicEnd(b, last - 2) && classicAlignment(b, last + 4));
        }
        return b.position(off + 18);
    }

    private static boolean classicEnd(ByteBuffer b, int offset) {
        return b.getInt(offset) == 3 && b.getShort(offset + 4) == 0;
    }

    private static boolean classicAlignment(ByteBuffer b, int start) {
        return b.capacity() - start == 2 && b.getShort(start) == 0 && (start % 4 == 2 || b.getInt(0) == PLACEABLE);
    }

    // MS-WMF 的开头可以分段携带同一幅图的 EMF 副本。只接受连续完整的 WMFC 注释。
    // 副本仅交给现有 EMF 解析器，不能递归嵌入。它不支持的图仍尝试后续 WMF 绘制。
    private static byte[] embedded(ByteBuffer b, int start) {
        int base = start - 18; // 不含可选的 22 字节 Placeable 头
        int checksum = Short.toUnsignedInt(b.getShort(start + 22));
        int count = b.getInt(start + 28), total = b.getInt(start + 40);
        check(count > 0 && total >= 88 && total % 4 == 0 && total <= b.capacity() - start - 44L * count);
        byte[] data = new byte[total];
        int remaining = total;
        for (int i = 0; i < count; i++) {
            int size = b.getInt(start + 32);
            check(size > 0 && size <= 8192 && size <= remaining);
            int length = 44 + size + (size & 1);
            check(length <= b.capacity() - start && b.getInt(start) * 2L == length
                    && b.getShort(start + 4) == 0x0626 && b.getShort(start + 6) == 15
                    && b.getShort(start + 8) == 34 + size && b.getInt(start + 10) == 0x43464d57
                    && b.getInt(start + 14) == 1 && b.getInt(start + 18) == 0x10000
                    && (i == 0 || b.getShort(start + 22) == 0) && b.getInt(start + 24) == 0
                    && b.getInt(start + 28) == count && b.getInt(start + 36) == remaining - size
                    && b.getInt(start + 40) == total);
            b.get(start + 44, data, total - remaining, size);
            remaining -= size;
            start += length;
        }
        check(remaining == 0);
        b.position(start);
        // MS-WMF 对嵌入数据按 WORD 异或后取反。部分生成器使用整个 WMF 的 16 位加和补码。
        var stream = ByteBuffer.wrap(data).order(LE);
        int xor = 0xffff;
        while (stream.hasRemaining()) xor ^= Short.toUnsignedInt(stream.getShort());
        if (xor == checksum) return data;
        int sum = 0;
        for (int i = base; i < b.capacity(); i += 2) sum += b.getShort(i);
        return (sum & 0xffff) == 0 ? data : null;
    }

    private int enhancedHeader(ByteBuffer b) {
        int start = b.getInt(4);
        check(start >= 88 && start <= b.capacity() && b.getInt(48) == b.capacity());
        // rclFrame 的单位为 0.01 mm。先从参考设备坐标换算到图框，再应用窗口和视口映射。
        double left = b.getInt(24), top = b.getInt(28);
        double dx = b.getInt(32) - left, dy = b.getInt(36) - top;
        // 头后可以紧接描述字符串和像素格式。须先排除这两段，才能判断是否有微米精度的设备尺寸。
        int fixed = start;
        if (b.getInt(60) != 0 && b.getInt(64) > 0) fixed = Math.min(fixed, b.getInt(64));
        if (fixed >= 100 && b.getInt(88) != 0 && b.getInt(92) > 0) fixed = Math.min(fixed, b.getInt(92));
        boolean precise = fixed >= 108 && b.getInt(100) > 0 && b.getInt(104) > 0;
        double sx = b.getInt(72) / (precise ? b.getInt(100) / 10d : 100d * b.getInt(80));
        double sy = b.getInt(76) / (precise ? b.getInt(104) / 10d : 100d * b.getInt(84));
        if (dx > 0 && dy > 0 && b.getInt(72) > 0 && b.getInt(76) > 0
                && sx > 0 && sy > 0 && Double.isFinite(sx + sy)) {
            deviceWidth = b.getInt(72);
            deviceHeight = b.getInt(76);
            unitsX = sx;
            unitsY = sy;
            width = Math.max(1, (int) Math.round(dx * 96 / 2540));
            height = Math.max(1, (int) Math.round(dy * 96 / 2540));
            // 两端都在图框内。参考设备的最后一个坐标也是一个完整像素。
            double x0 = Math.rint(left * sx), y0 = Math.rint(top * sy);
            frame.scale(width / (Math.rint((left + dx) * sx) - x0 + 1),
                    height / (Math.rint((top + dy) * sy) - y0 + 1));
            frame.translate(-x0, -y0);
        } else {
            width = b.getInt(16) - b.getInt(8) + 1;
            height = b.getInt(20) - b.getInt(12) + 1;
            check(width > 0 && height > 0);
            frame.translate(-(double) b.getInt(8), -(double) b.getInt(12));
        }
        return start;
    }

    private AffineTransform mapping() {
        var m = new AffineTransform(frame);
        State s = state;
        check(s.w != 0 && s.h != 0 && s.vw != 0 && s.vh != 0);
        if (wmf) m.scale(width, height);
        m.translate(s.vx, s.vy);
        // MM_TEXT 的窗口和视口原点仍然生效，但不按窗口范围缩放。
        if (s.mode == 7 && deviceWidth > 0) {
            // MM_ISOTROPIC 要求两轴的逻辑单位等长。按物理尺寸计算，保留各轴方向。
            double sx = s.vw / s.w, sy = s.vh / s.h;
            double unit = Math.min(Math.abs(sx / unitsX), Math.abs(sy / unitsY));
            m.scale(Math.copySign(unit * unitsX, sx), Math.copySign(unit * unitsY, sy));
        } else if (wmf || s.mode != 1) {
            m.scale(s.vw / s.w, s.vh / s.h);
        }
        m.translate(-s.x, -s.y);
        m.concatenate(s.world);
        return m;
    }

    private static String rgb(int color) {
        int value = (color & 0xff) << 16 | (color & 0xff00) | color >> 16 & 0xff;
        return "%06X".formatted(value);
    }

    private void selectPalette(int index) {
        var item = objects.get(index);
        check(item instanceof Palette);
        state.palette = (Palette) item;
    }

    // COLORREF 的 0x02 仍是 RGB，0x01 才是逻辑调色板索引。
    private int colorRef(int color) {
        if ((color >>> 24) != 1) return color;
        int i = color & 0xffff;
        check(state.palette != null && i < state.palette.colors().length);
        return state.palette.colors()[i];
    }

    private static Paint brush(int style, int color) {
        check(style == 0 || style == 1);
        return new Paint(false, style == 1 ? "" : rgb(color), 0);
    }

    private static Paint pen(int style, int width, int color, boolean extended) {
        int kind = style & 15;
        check(kind == 0 || kind == 5 || kind == 6);
        // CreatePen 仅在零宽时为设备笔。ExtCreatePen 由 PS_COSMETIC / PS_GEOMETRIC 决定。
        boolean devicePixel = extended ? (style & 0x10000) == 0 : width == 0;
        return new Paint(true, kind == 5 ? "" : rgb(color), Math.abs((float) width), style, devicePixel, null);
    }

    private Paint extendedPen(ByteBuffer r) {
        int style = r.getInt(20), width = r.getInt(24), brush = r.getInt(28), color = colorRef(r.getInt(32));
        int count = r.getInt(40);
        if (count == 0) {
            check(brush <= 1);
            return pen(style, width, color, true);
        }
        // ExtCreatePen 的自定义几何画笔至多有 16 段。只处理实色画刷。
        check((style & 0xf000f) == 0x10007 && brush == 0 && width > 0
                && count > 0 && count <= 16 && r.capacity() >= 44 + 4 * count);
        float[] dash = new float[count];
        for (int i = 0; i < count; i++) {
            // Word 回放几何笔时按笔宽缩放段长和间隙，与 Win32 ExtCreatePen 的逻辑单位不同。
            dash[i] = r.getInt(44 + 4 * i) * (float) width;
            check(dash[i] > 0);
        }
        return new Paint(true, rgb(color), width, style, false, dash);
    }

    private void create(Item item) {
        objects.put(unused.isEmpty() ? next++ : unused.remove(), item);
    }

    private void select(int id) {
        Item item = switch (id) {
            case 0x80000000 -> new Paint(false, "FFFFFF", 0);
            case 0x80000001 -> new Paint(false, "C0C0C0", 0);
            case 0x80000002 -> new Paint(false, "808080", 0);
            case 0x80000003 -> new Paint(false, "404040", 0);
            case 0x80000004 -> new Paint(false, "000000", 0);
            case 0x80000005 -> new Paint(false, "", 0);
            case 0x80000006 -> new Paint(true, "FFFFFF", 0);
            case 0x80000007 -> new Paint(true, "000000", 0);
            case 0x80000008 -> new Paint(true, "", 0);
            case 0x8000000a, 0x8000000b, 0x8000000c, 0x8000000d, 0x8000000e, 0x80000010, 0x80000011 -> SYSTEM_FONT;
            default -> objects.get(id);
        };
        check(item != null);
        if (item instanceof EmfTextReader.Face face) state.font = face;
        else if (item instanceof Paint paint) {
            if (paint.pen()) state.pen = paint;
            else { state.brush = paint; state.tile = null; }
        } else if (item instanceof Tile tile) {
            state.tile = tile;
            state.brush = new Paint(false, "000000", 0);
        }
    }

    private void restore(int offset) {
        int count = offset < 0 ? -offset : stack.size() + 1 - offset;
        check(count > 0 && count <= stack.size());
        while (count-- > 0) state = stack.pop();
    }

    private void rule(int mode) {
        check(mode == 1 || mode == 2);
        state.rule = mode == 1 ? Path2D.WIND_EVEN_ODD : Path2D.WIND_NON_ZERO;
    }

    // 旧 WMF 的 Office 分组注释有三种长度表示。起止标记可省略长度，
    // 也可带 WORD 或 DWORD 长度。应用程序说明要同时校验签名或内部字符串长度。
    private static void officeComment(ByteBuffer r, int count) {
        int kind = r.getShort(8);
        boolean wordLength = count >= 8 && Short.toUnsignedInt(r.getShort(10)) == count - 8;
        boolean dwordLength = count >= 10 && r.getInt(10) == count - 10;
        switch (kind) {
            case 0 -> check(count == 22 || dwordLength || wordLength && (count == 8 || count == 24));
            case 1 -> check(count == 6 || dwordLength || wordLength && count == 8);
            case 2, 3 -> check(wordLength && count == 8);
            case 4 -> check(wordLength && count == 18 && r.getInt(12) == TNPP
                    || dwordLength && count >= 16 && Short.toUnsignedInt(r.getShort(18)) == count - 16);
            default -> check(false);
        }
    }

    // 只读 WMF 的屏幕预览。校验打印机数据的外层和内层长度，不解释、不转发 PostScript。
    private void printerData(ByteBuffer r) {
        int kind = Short.toUnsignedInt(r.getShort()), count = Short.toUnsignedInt(r.getShort());
        check(r.remaining() == count + (count & 1));
        switch (kind) {
            // MFCOMMENT 可携带打印预览、分组界定或公式编辑器标记。未知格式仍不能忽略。
            case 15 -> {
                check(count >= 6);
                if (count >= 8 && r.getLong(4) == 0x535045425550534dL) printPreview = true; // MSPUBEPS
                else if (count == 72 && r.getLong(4) == 0x202033425550534dL) { // MSPUB3，空载荷的对象起止标记。
                    check(r.getInt(12) == 0x10000 && r.getInt(16) == count && r.getInt(20) == 1
                            && r.getInt(24) == 6 && (r.getInt(28) == 1 || r.getInt(28) == 2));
                    for (int i = 32; i < r.capacity(); i++) check(r.get(i) == 0);
                } else if (r.getInt(4) == -1) officeComment(r, count);
                else if (r.getInt(4) == TNPP) {
                    check(count >= 8 && r.getShort(10) == count - 8);
                    check(r.getShort(8) == 0 && count == 10 || r.getShort(8) == 4 && count == 20);
                } else if (r.getInt(4) == 0x4958474d) { // MGXI: 创建程序的说明，ASCII 零终止字符串。
                    check(count >= 8 && r.getShort(8) == 0x203a && r.get(count + 3) == 0);
                    for (int i = 10; i < count + 3; i++) check(r.get(i) >= 32 && r.get(i) < 127);
                } else if (r.getInt(4) == 0x6445724d) { // MrEd，Microsoft Draw 的对象标记、属性和范围。
                    check(count >= 10 && r.getInt(10) == count - 10);
                    switch (r.getShort(8)) {
                        case 1 -> check(count == 12);
                        case 2 -> check(count >= 12 && Short.toUnsignedInt(r.getShort(14)) == count - 12);
                        case 3 -> check(count == 18);
                        default -> check(false);
                    }
                } else check(count >= 10 && r.getLong(4) == 0x657079546874614dL && r.getShort(12) == 0); // MathType
            }
            case 37 -> check(count >= 2 && Short.toUnsignedInt(r.getShort()) == count - 2); // POSTSCRIPT_DATA
            case 38 -> check(count == 2 && (r.getShort() & ~1) == 0); // POSTSCRIPT_IGNORE
            default -> check(false);
        }
    }

    private void classic(int type, ByteBuffer r) throws IOException {
        if (noOp && type != 0x0104) {
            // R2_NOP 保留目标像素。只省略不改变绘图状态的占位矩形。
            check(type == 0x041b && r.remaining() == 8);
            return;
        }
        switch (type) {
            case 0x0626 -> printerData(r);
            case 0x001e -> stack.push(new State(state));
            case 0x0127 -> restore(r.getShort());
            case 0x0102 -> state.opaque = r.getShort() == 2;
            case 0x0105 -> { } // MS-WMF §2.3.5.21 要求回放时忽略 META_SETRELABS。
            case 0x0107 -> { } // 位图拉伸模式不改变目标尺寸
            case 0x012e -> state.align = Short.toUnsignedInt(r.getShort());
            case 0x0231 -> check(r.capacity() == 4 && (r.getInt() & ~1) == 0); // 位图字体匹配提示 SETMAPPERFLAGS。
            case 0x00f7 -> create(Palette.read(r));
            case 0x0234 -> selectPalette(Short.toUnsignedInt(r.getShort()));
            case 0x0035 -> { } // REALIZEPALETTE 不改变真彩色画布。
            case 0x0201 -> state.background = rgb(colorRef(r.getInt()));
            case 0x0209 -> state.text = rgb(colorRef(r.getInt()));
            case 0x02fb -> create(EmfTextReader.Face.classic(r));
            case 0x0a32 -> classicText(r);
            case 0x0521 -> {
                check(!state.opaque && state.excluded == null);
                append(EmfTextReader.textOut(r, state.font, state.align, state.text, mapping()), state.clip);
            }
            case 0x012c -> { // SelectClipRgn(NULL) 恢复设备上下文的默认裁剪区。
                check(r.capacity() == 2 && r.getShort() == 0);
                state.clip = state.meta;
                state.excluded = null;
            }
            case 0x0416 -> state.clip = intersect(classicBox(r));
            case 0x0415 -> state.excluded = new Exclusion(classicBox(r), state.excluded);
            case 0x061d -> { // META_PATBLT 的参数顺序是高度、宽度、纵坐标、横坐标。
                check(state.excluded == null);
                pattern(r.getInt(0), r.getShort(10), r.getShort(8), r.getShort(6), r.getShort(4));
            }
            case 0x0940, 0x0b41, 0x0f43 -> {
                // MS-WMF 2.3.1.2.2。无源位图的 DIBBITBLT 在目标矩形前多一个保留字。
                if (type == 0x0940 && r.capacity() == 18) {
                    check(mask == null && state.excluded == null);
                    pattern(r.getInt(0), r.getShort(16), r.getShort(14), r.getShort(12), r.getShort(10));
                    return;
                }
                var excluded = state.excluded == null ? null : state.excluded.path();
                transfer(EmfBitmap.classic(r, mapping(), excluded, type));
            }
            case 0x0103 -> {
                int mode = r.getShort();
                check(mode == 1 || mode == 7 || mode == 8);
            }
            case 0x0104 -> {
                int mode = r.getShort();
                check(mode == 7 || mode == 11 || mode == 13); // R2_XORPEN、R2_NOP、R2_COPYPEN
                state.xor = mode == 7;
                noOp = mode == 11;
            }
            case 0x0106 -> rule(r.getShort());
            case 0x020b -> { state.y = r.getShort(); state.x = r.getShort(); }
            case 0x020c -> {
                state.h = r.getShort();
                state.w = r.getShort();
                if (width == 0) {
                    width = (int) Math.abs(state.w);
                    height = (int) Math.abs(state.h);
                }
            }
            case 0x020f -> { state.y += r.getShort(); state.x += r.getShort(); }
            case 0x0142 -> { // BS_PATTERN，8×8 单色 DIB。图案在选用时才取得当前的前景色和背景色。
                check(r.capacity() == 84 && r.getShort(0) == 3 && r.getShort(2) == 0 && r.getInt(4) == 40
                        && r.getInt(8) == 8 && r.getInt(12) == 8 && r.getShort(16) == 1 && r.getShort(18) == 1
                        && r.getInt(20) == 0 && r.getInt(44) == 0 && r.getInt(48) == 0xffffff);
                long rows = 0;
                for (int y = 0; y < 8; y++) rows = (rows << 8) | Byte.toUnsignedInt(r.get(52 + 4 * y));
                create(new Tile(rows));
            }
            case 0x02fc -> create(brush(r.getShort(), colorRef(r.getInt())));
            case 0x02fa -> {
                int kind = r.getShort(0), width = r.getShort(2), color = colorRef(r.getInt(6));
                if (kind == 3 && width == 1) create(new Paint(true, rgb(color), 1, kind, false, null));
                else create(pen(kind, width, color, false));
            }
            case 0x012d -> {
                int id = Short.toUnsignedInt(r.getShort());
                select((id & 0x8000) == 0 ? id : 0x80000000 | (id & 0x7fff));
            }
            case 0x01f0 -> {
                int id = Short.toUnsignedInt(r.getShort());
                if (objects.remove(id) != null) unused.add(id);
            }
            case 0x0214 -> move(r.getShort(2), r.getShort(0));
            case 0x0213 -> line(r.getShort(2), r.getShort(0));
            case 0x0324, 0x0325, 0x0538 -> polygons(r, true, type == 0x0325 ? 4 : type == 0x0324 ? 3 : 8);
            case 0x0418, 0x041b, 0x061c -> {
                int off = type == 0x061c ? 4 : 0;
                rectangle(r.getShort(off + 6), r.getShort(off + 4), r.getShort(off + 2), r.getShort(off),
                        type == 0x0418, off > 0 ? r.getShort(2) : 0, off > 0 ? r.getShort(0) : 0);
            }
            default -> check(false);
        }
    }

    private Rectangle2D classicBox(ByteBuffer r) {
        // 与 ETO_CLIPPED 的矩形不同，WMF 裁剪记录按下、右、上、左排列。
        return classicBox(r.getShort(6), r.getShort(4), r.getShort(2), r.getShort(0));
    }

    private Rectangle2D classicBox(int left, int top, int right, int bottom) {
        check((left <= right || state.w < 0) && (top <= bottom || state.h < 0));
        var area = new Rectangle2D.Double(Math.min(left, right), Math.min(top, bottom),
                Math.abs(right - left), Math.abs(bottom - top));
        return mapping().createTransformedShape(area).getBounds2D();
    }

    private void classicText(ByteBuffer r) throws IOException {
        int options = Short.toUnsignedInt(r.getShort(6));
        check(state.excluded == null && (options & ~6) == 0);
        var box = options == 0 ? null : classicBox(r.getShort(8), r.getShort(10), r.getShort(12), r.getShort(14));
        if ((options & 2) != 0) append(new Figure(box, state.background, "", 0), state.clip);
        if (r.getShort(4) == 0) return;
        check(!state.opaque || (options & 2) != 0);
        var label = EmfTextReader.classic(r, state.font, state.align, state.text, mapping());
        append(label, (options & 4) == 0 ? state.clip : intersect(box));
    }

    private Rectangle2D rectangle(ByteBuffer r, int offset) {
        return rectangle(r, offset, mapping());
    }

    private Rectangle2D rectangle(ByteBuffer r, int offset, AffineTransform map) {
        check(map.getShearX() == 0 && map.getShearY() == 0);
        double x = r.getInt(offset), y = r.getInt(offset + 4);
        double right = r.getInt(offset + 8), bottom = r.getInt(offset + 12);
        // 等比例映射的逻辑坐标可以沿 Y 轴向上。映射两个对角点后才有设备上的上下界。
        if (state.mode != 7 || map == frame) check(right >= x && bottom >= y);
        var rect = new Rectangle2D.Double();
        rect.setFrameFromDiagonal(x, y, right, bottom);
        return map.createTransformedShape(rect).getBounds2D();
    }

    private Shape intersect(Shape clip) {
        if (state.clip == null) return clip;
        if (state.clip instanceof Rectangle2D a && clip instanceof Rectangle2D b) return a.createIntersection(b);
        // SaveDC 保留旧的区域引用，求交时不能改动它。
        var result = new Area(state.clip);
        result.intersect(new Area(clip));
        return result.isRectangular() ? result.getBounds2D() : result;
    }

    private void append(PictureLayer layer, Shape clip) throws IOException {
        if (clip == null) paths.add(layer);
        else if (clip instanceof Rectangle2D rect) crop.add(layer, rect);
        else if (layer instanceof Figure figure) PictureRegion.clipFigure(paths, figure, clip, new AffineTransform());
        else check(false); // 文字仍要求矩形裁剪。
    }

    private void bitmap(BufferedImage pixels, Rectangle2D bounds) throws IOException {
        var clip = state.clip;
        if (clip != null && !(clip instanceof Rectangle2D)) {
            if (!clip.intersects(bounds)) return;
            if (!clip.contains(bounds)) pixels = EmfBitmap.clipped(pixels, bounds, clip);
            clip = null;
        }
        append(new Model.BitmapLayer(PictureRegion.png(pixels), bounds), clip);
    }

    private void transfer(EmfBitmap.Transfer current) throws IOException {
        check(path == null);
        if (mask != null) {
            bitmap(mask.combine(current), mask.bounds());
            mask = null;
        } else if (current.operation() == EmfBitmap.COPY) {
            bitmap(current.pixels(), current.bounds());
        } else mask = current;
    }

    private void bitBlt(ByteBuffer record) throws IOException {
        var r = record.slice(8, record.capacity() - 8).order(LE);
        check(path == null && r.capacity() >= 92);
        // EMR_BITBLT 的 Bounds 含右、下端点。反向的空边界与任何裁剪区都不相交。
        if (r.getInt(8) < r.getInt(0) || r.getInt(12) < r.getInt(4)) return;
        int op = r.getInt(32);
        if (op == 0x005a0049 || op == 0x00a000c9) {
            invertPattern(r, op);
            return;
        }
        check(invert == null);
        if (op == EmfBitmap.COPY || op == EmfBitmap.BRUSH_MASK) {
            var source = EmfBitmap.transfer(record, mapping());
            if (op == EmfBitmap.COPY) transfer(source);
            else {
                check(state.brush.pattern() == null && !state.brush.color().isEmpty());
                bitmap(source.monochrome(Integer.parseInt(state.brush.color(), 16)), source.bounds());
            }
            return;
        }
        pattern(op, r.getInt(16), r.getInt(20), r.getInt(24), r.getInt(28));
    }

    // 图例中的 (D XOR P) AND M XOR P。只在两次异或确实可消去时输出一幅局部透明位图。
    private void invertPattern(ByteBuffer r, int op) throws IOException {
        // 限于 MM_TEXT 和未裁短的目标，按参考设备的像素对齐。两道工序可能相差一个像素。
        check(state.mode == 1 && state.x == state.vx && state.y == state.vy
                && state.world.getShearX() == 0 && state.world.getShearY() == 0);
        double x = r.getInt(0), y = r.getInt(4), right = r.getInt(8) + 1d, bottom = r.getInt(12) + 1d;
        var area = new Rectangle2D.Double(x, y, right - x, bottom - y);
        var logical = new Rectangle2D.Double(r.getInt(16), r.getInt(20), r.getInt(24), r.getInt(28));
        var box = state.world.createTransformedShape(logical).getBounds2D();
        check(!logical.isEmpty() && Math.round(box.getX()) == x && Math.round(box.getY()) == y
                && Math.round(box.getMaxX()) == right && Math.round(box.getMaxY()) == bottom);
        if (op == 0x005a0049) {
            check(state.brush.pattern() == null && !state.brush.color().isEmpty());
            if (invert == null) invert = new Invert(area, state.brush.color(), false);
            else {
                check(invert.masked && area.equals(invert.bounds) && state.brush.color().equals(invert.color));
                invert = null;
            }
        } else {
            check(invert != null && !invert.masked && state.brush.pattern() != null);
            var image = EmfBitmap.maskedPattern(area, state.brush.pattern(), state.brushX, state.brushY,
                    invert.bounds, invert.color);
            bitmap(image, frame.createTransformedShape(area).getBounds2D());
            invert = new Invert(invert.bounds, invert.color, true);
        }
    }

    private void pattern(int op, int x, int y, int width, int height) throws IOException {
        if (op == 0x00aa0029) return; // 保留目标像素
        check(op == 0x00f00021 && state.tile == null && !state.brush.color().isEmpty()); // PATCOPY
        // PATCOPY 的负尺寸从指定原点反向延伸，图案仍以设备原点为基准。
        var area = new Rectangle2D.Double(x + Math.min(0d, width), y + Math.min(0d, height),
                Math.abs((double) width), Math.abs((double) height));
        if (area.isEmpty()) return; // 零宽或零高的 PATCOPY 没有目标像素。
        var mapped = mapping().createTransformedShape(area);
        if (state.brush.pattern() == null) append(new Figure(mapped, state.brush.color(), "", 0), state.clip);
        else patterned(mapped);
    }

    private void patterned(Shape geometry) {
        Shape visible = state.clip == null ? geometry : PictureRegion.trim(geometry, state.clip);
        if (visible == null) return;
        // 画刷的八个点是设备像素，不能再乘坐标窗口和世界变换，也不能从每根柱子重新起算。
        var grid = new AffineTransform(frame);
        grid.translate(state.brushX, state.brushY);
        paths.add(new Model.PatternLayer(visible, state.brush.pattern(), grid));
    }

    private void text(ByteBuffer r) throws IOException {
        check(path == null && r.capacity() >= 68 && (r.getInt(16) == 1 || r.getInt(16) == 2));
        int options = r.getInt(44);
        if (r.getInt(36) == 0) options &= ~0x10; // ETO_GLYPH_INDEX 对空字符数组无影响，仍处理背景。
        check((options & ~0x886) == 0); // ETO_OPAQUE、ETO_CLIPPED、ETO_RTLREADING、ETO_NUMERICSLATIN
        if ((options & 2) != 0) append(new Figure(rectangle(r, 48), state.background, "", 0), state.clip);
        if (r.getInt(36) == 0) return;
        var clip = (options & 4) != 0 ? intersect(rectangle(r, 48)) : state.clip;
        if (state.opaque && (options & 2) == 0) {
            // rclBounds 是设备坐标，不能再次应用窗口变换。
            double x = r.getInt(0), y = r.getInt(4);
            var area = new Rectangle2D.Double(x, y, r.getInt(8) + 1d - x, r.getInt(12) + 1d - y);
            check(!area.isEmpty());
            append(new Figure(frame.createTransformedShape(area), state.background, "", 0), clip);
        }
        // 未选字体时沿用 GDI 的系统字体。TA_UPDATECP 从当前点绘制，忽略记录中的参考点。
        var face = state.font == null ? SYSTEM_FONT : state.font;
        boolean current = (state.align & 1) != 0;
        check(!current || !state.afterText || state.textEndX != null);
        int x = !current ? r.getInt(28) : state.afterText ? state.textEndX : state.cx;
        var label = EmfTextReader.read(r, face, state.align & ~1, state.text, mapping(),
                x, current ? state.cy : r.getInt(32), clip);
        if (current) {
            state.afterText = true;
            state.textEndX = EmfTextReader.nextTextX(r, face, state.align, x);
        }
        append(label, clip);
    }

    // EMR_EXTSELECTCLIPRGN。只接受一个完整矩形，不能把带孔或分离区域扩大成外接框。
    private void selectRegion(ByteBuffer r) {
        int length = r.getInt(0), mode = r.getInt(4);
        check(length == r.capacity() - 8 && (mode == 1 || mode == 5));
        if (length == 0) {
            check(mode == 5);
            state.clip = state.meta;
            return;
        }
        check(length == 48 && r.getInt(8) == 32 && r.getInt(12) == 1
                && r.getInt(16) == 1 && r.getInt(20) == 16);
        for (int i = 24; i < 40; i += 4) check(r.getInt(i) == r.getInt(i + 16));
        // 等比例图中的 SelectClipRgn 使用设备像素。不能像 IntersectClipRect 一样再次翻转或缩放。
        var region = state.mode == 7 ? rectangle(r, 40, frame) : rectangle(r, 40);
        if (mode == 5) state.clip = state.meta;
        state.clip = intersect(region);
    }

    private void enhanced(int type, ByteBuffer r) throws IOException {
        switch (type) {
            case 9 -> { state.w = r.getInt(); state.h = r.getInt(); }
            case 10 -> { state.x = r.getInt(); state.y = r.getInt(); }
            case 11 -> { state.vw = r.getInt(); state.vh = r.getInt(); }
            case 12 -> { state.vx = r.getInt(); state.vy = r.getInt(); }
            case 17 -> {
                int mode = r.getInt();
                check(mode == 1 || mode == 7 || mode == 8);
                if (mode == 7 && state.mode != 7 && deviceWidth > 0) {
                    // 初始窗口以 0.1 mm 计，视口为参考设备。后续显式的窗口和视口范围各自覆盖。
                    state.w = deviceWidth / (10 * unitsX);
                    state.h = deviceHeight / (10 * unitsY);
                    state.vw = deviceWidth;
                    state.vh = -deviceHeight;
                }
                state.mode = mode;
            }
            case 13 -> { state.brushX = r.getInt(); state.brushY = r.getInt(); }
            case 15 -> { // SETPIXELV 的位置按逻辑坐标映射，面积固定为一个设备像素。
                check(path == null && r.capacity() == 12);
                var p = mapping().transform(new java.awt.geom.Point2D.Double(r.getInt(0), r.getInt(4)), null);
                var dot = new Rectangle2D.Double(p.getX(), p.getY(), frame.getScaleX(), frame.getScaleY());
                append(new Figure(dot, rgb(colorRef(r.getInt(8))), "", 0), state.clip);
            }
            case 48 -> {
                int index = r.getInt();
                if (index == 0x8000000f) state.palette = null; // DEFAULT_PALETTE
                else selectPalette(index);
            }
            case 49 -> objects.put(r.getInt(), Palette.read(r));
            case 52 -> check(r.capacity() == 0); // REALIZEPALETTE 不改变真彩色画布。
            case 21, 70, 98 -> { } // 位图模式、注释和 ICM
            case 18 -> state.opaque = r.getInt() == 2;
            case 22 -> state.align = r.getInt();
            case 24 -> state.text = rgb(colorRef(r.getInt()));
            case 25 -> state.background = rgb(colorRef(r.getInt()));
            case 29 -> {
                // EMR_EXCLUDECLIPRECT 从当前可见区扣除矩形，SaveDC 保留的旧区域不变。
                var area = new Area(state.clip == null ? new Rectangle2D.Double(0, 0, width, height) : state.clip);
                area.subtract(new Area(rectangle(r, 0)));
                state.clip = area.isRectangular() ? area.getBounds2D() : area;
            }
            case 30 -> state.clip = intersect(rectangle(r, 0));
            case 19 -> rule(r.getInt());
            case 20 -> check(r.getInt() == 13);
            case 27 -> move(r.getInt(), r.getInt());
            case 28 -> {
                check(!r.hasRemaining());
                state.meta = state.clip;
            }
            case 58 -> {
                check(r.remaining() == 4);
                state.miterLimit = Integer.toUnsignedLong(r.getInt());
                check(state.miterLimit >= 1);
            }
            case 33 -> stack.push(new State(state));
            case 34 -> restore(r.getInt());
            case 35, 36 -> {
                var m = new AffineTransform(r.getFloat(), r.getFloat(), r.getFloat(), r.getFloat(),
                        r.getFloat(), r.getFloat());
                switch (type == 35 ? 4 : r.getInt()) {
                    case 1 -> state.world.setToIdentity();
                    case 2 -> state.world.concatenate(m);
                    case 3 -> state.world.preConcatenate(m);
                    case 4 -> state.world = m;
                    default -> check(false);
                }
            }
            case 37 -> select(r.getInt());
            case 38 -> objects.put(r.getInt(0), pen(r.getInt(4), r.getInt(8), colorRef(r.getInt(16)), false));
            case 39 -> objects.put(r.getInt(0), brush(r.getInt(4), colorRef(r.getInt(8))));
            case 40 -> objects.remove(r.getInt());
            case 42, 43, 44 -> rectangle(r.getInt(), r.getInt(), r.getInt(), r.getInt(),
                    type == 42, type == 44 ? r.getInt() : 0, type == 44 ? r.getInt() : 0);
            case 54 -> line(r.getInt(), r.getInt());
            case 59 -> path = new Path2D.Float(state.rule);
            case 60 -> check(path != null);
            case 61 -> {
                check(path != null && path.getCurrentPoint() != null);
                path.closePath();
            }
            case 62, 63, 64 -> {
                check(path != null);
                draw(path, type != 64, type != 62);
                path = null;
            }
            case 67 -> {
                // EMR_SELECTCLIPPATH。图例等区域可能从绘图区扣除，必须保留真实轮廓。
                check(path != null);
                int mode = r.getInt();
                check(mode == 1 || mode == 5);
                var area = new Area(path);
                if (mode == 5) state.clip = state.meta;
                state.clip = intersect(area.isRectangular() ? area.getBounds2D() : area);
                path = null;
            }
            case 68 -> path = null;
            case 75 -> selectRegion(r);
            case 115 -> check(r.getInt() == 0); // EMR_SETLAYOUT，当前画布按从左至右绘制。
            case 82 -> objects.put(r.getInt(0), EmfTextReader.Face.read(r));
            case 84 -> text(r);
            case 94 -> {
                var pattern = EmfBitmap.pattern(r);
                objects.put(r.getInt(0), new Paint(false, pattern.background(), 0, 0, false, null, pattern));
            }
            case 95 -> objects.put(r.getInt(0), extendedPen(r));
            case 118 -> gradient(r);
            case 2, 3, 4, 5, 6, 7, 8, 85, 86, 87, 88, 89, 90, 91 -> {
                r.position(16);
                polygons(r, type >= 85, type >= 85 ? type - 83 : type);
            }
            default -> check(false);
        }
    }

    // EMR_GRADIENTFILL 的图表常以许多细条带描述渐变。单条若各顶点的每个通道
    // 在 8 位输出上至多相差 1 级，可共用中值色。保留几何、裁剪和各条带的绘制顺序。
    private void gradient(ByteBuffer r) throws IOException {
        check(path == null && r.capacity() >= 28);
        int vertices = r.getInt(16), triangles = r.getInt(20);
        check(r.getInt(24) == 2 && vertices >= 3 && triangles > 0
                && r.capacity() == 28 + 16L * vertices + 12L * triangles);
        int color = 0;
        boolean solid = true;
        for (int channel = 0; channel < 3; channel++) {
            int min = 65535, max = 0;
            for (int i = 0; i < vertices; i++) {
                int c = Short.toUnsignedInt(r.getShort(36 + 16 * i + 2 * channel));
                min = Math.min(min, c);
                max = Math.max(max, c);
            }
            solid &= max - min <= 256;
            color = color << 8 | ((min + max) >> 9);
        }
        var mesh = new Path2D.Double();
        double[] x = new double[3], y = new double[3];
        r.position(28 + 16 * vertices);
        for (int i = 0; i < triangles; i++) {
            for (int j = 0; j < 3; j++) {
                int index = r.getInt();
                check(index >= 0 && index < vertices);
                x[j] = r.getInt(28 + 16 * index);
                y[j] = r.getInt(32 + 16 * index);
            }
            // 统一绕向，使重叠的同色三角形不会互相挖空。
            int second = Line2D.relativeCCW(x[0], y[0], x[1], y[1], x[2], y[2]) < 0 ? 1 : 2;
            mesh.moveTo(x[0], y[0]);
            mesh.lineTo(x[second], y[second]);
            mesh.lineTo(x[3 - second], y[3 - second]);
            mesh.closePath();
        }
        var map = mapping();
        var shape = map.createTransformedShape(mesh);
        if (solid) {
            append(new Figure(shape, "%06X".formatted(color), "", 0), state.clip);
        } else {
            var bounds = shape.getBounds2D().createIntersection(new Rectangle2D.Double(0, 0, width, height));
            if (state.clip != null) bounds = bounds.createIntersection(state.clip.getBounds2D());
            if (!bounds.isEmpty()) {
                bitmap(EmfBitmap.gradient(r, vertices, map, bounds, EmfBitmap.rasterScale(width, height)), bounds);
            }
        }
    }

    private void move(int x, int y) {
        state.afterText = false;
        state.textEndX = null;
        state.cx = x;
        state.cy = y;
        if (path != null) {
            var point = mapping().transform(new java.awt.geom.Point2D.Float(x, y), null);
            path.moveTo(point.getX(), point.getY());
        }
    }

    private void line(int x, int y) {
        check(!state.afterText);
        emit(new Line2D.Float(state.cx, state.cy, x, y), false, true);
        state.cx = x;
        state.cy = y;
    }

    private void rectangle(double x1, double y1, double x2, double y2, boolean oval, int rx, int ry) {
        double x = Math.min(x1, x2), y = Math.min(y1, y2);
        double w = Math.abs(x2 - x1), h = Math.abs(y2 - y1);
        emit(oval ? new Ellipse2D.Double(x, y, w, h)
                : rx > 0 && ry > 0 ? new RoundRectangle2D.Double(x, y, w, h, rx, ry)
                : new Rectangle2D.Double(x, y, w, h), true, false);
    }

    private int count(ByteBuffer in) {
        return wmf ? Short.toUnsignedInt(in.getShort()) : in.getInt();
    }

    private static int coord(ByteBuffer in, boolean small) {
        return small ? in.getShort() : in.getInt();
    }

    // EMR_POLYBEZIER ... EMR_POLYPOLYGON 的 16/32 位坐标仅字段宽度不同。
    private void polygons(ByteBuffer r, boolean small, int kind) {
        boolean multi = kind == 7 || kind == 8, closed = kind == 3 || kind == 8;
        boolean bezier = kind == 2 || kind == 5, relative = kind == 5 || kind == 6;
        check(!relative || !state.afterText);
        int groups = multi ? count(r) : 1;
        int total = multi && wmf ? -1 : count(r);
        int size = wmf ? 2 : 4;
        check(groups > 0 && (!multi || groups <= r.remaining() / size));
        var counts = r.duplicate().order(LE);
        if (multi) r.position(r.position() + groups * size);
        var result = new Path2D.Float(state.rule);
        int points = 0;
        for (int j = 0; j < groups; j++) {
            int n = multi ? count(counts) : total;
            check(n > 0 && n <= r.remaining() / (small ? 4 : 8));
            points += n;
            int x = state.cx, y = state.cy;
            if (!relative) {
                x = coord(r, small);
                y = coord(r, small);
                n--;
            }
            result.moveTo(x, y);
            if (bezier) check(n % 3 == 0);
            for (int i = 0; i < n; i += bezier ? 3 : 1) {
                if (bezier) {
                    int ax = coord(r, small), ay = coord(r, small);
                    int bx = coord(r, small), by = coord(r, small);
                    x = coord(r, small); y = coord(r, small);
                    result.curveTo(ax, ay, bx, by, x, y);
                } else {
                    x = coord(r, small); y = coord(r, small);
                    result.lineTo(x, y);
                }
            }
            if (closed) result.closePath();
            if (relative) { state.cx = x; state.cy = y; }
        }
        check(multi && wmf || points == total);
        emit(result, closed, relative);
    }

    private void emit(Shape geometry, boolean fill, boolean connect) {
        var mapped = mapping().createTransformedShape(geometry);
        if (path != null) path.append(mapped, connect);
        else draw(mapped, fill, true);
    }

    private void draw(Shape geometry, boolean fill, boolean stroke) {
        check(state.excluded == null); // 非矩形排除区目前只用于位图传输
        var bounds = geometry.getBounds2D();
        check(Double.isFinite(bounds.getX() + bounds.getY() + bounds.getWidth() + bounds.getHeight()));
        String ink = stroke ? state.pen.color() : "";
        if (fill && state.brush.pattern() != null) {
            patterned(geometry);
            fill = false;
        }
        String paper = fill ? state.brush.color() : "";
        if (ink.isEmpty() && paper.isEmpty()) return;
        float weight = 0;
        if (!ink.isEmpty()) {
            double scale = Math.sqrt(Math.abs(mapping().getDeterminant()));
            if (wmf && state.pen.devicePixel() && (state.xor || state.tile != null || !mixes.isEmpty())) {
                weight = (float) (1 / EmfBitmap.rasterScale(width, height));
            } else if (state.mode == 7 && deviceWidth > 0 && state.pen.devicePixel()) {
                // 参考设备的一个像素，不随逻辑窗口缩放。
                weight = (float) Math.sqrt(Math.abs(frame.getDeterminant()));
            } else {
                // 打印预览中的零宽笔按原图一个坐标单位描边，不能把细小字形加粗到一个屏幕像素。
                weight = state.pen.width() == 0 ? (printPreview ? (float) scale : 1) : (float) (state.pen.width() * scale);
            }
            // WMF 合成位图时，裁剪会先把 PS_INSIDEFRAME 描边变成填充轮廓。
            // 不足一个采样像素的轮廓可能整条落空。先补足一个像素，再按原裁剪区取交集。
            if (wmf && state.clip != null && state.pen.flags() == 6
                    && (!mixes.isEmpty() || state.xor || state.tile != null && !paper.isEmpty())) {
                weight = Math.max(weight, (float) (1 / EmfBitmap.rasterScale(width, height)));
            }
            check(Float.isFinite(weight));
        }
        // 裁剪区完整包含笔画时，圆角的闭合图案和圆头圆角的 EMF 折线可保留描边。
        // 若提前把密集细线拆成填充形状，缩小时 PDF 阅读器可能淡化整条曲线。
        int flags = state.pen.flags();
        boolean geometric = (flags & 0x10000) != 0;
        boolean round = fill ? geometric && (flags & 0xf000) == 0 : !wmf && (flags & 0xff00) == 0;
        if (wmf && flags == 3 && !ink.isEmpty() && weight > 0) {
            if (!paper.isEmpty()) figure(new Figure(geometry, paper, "", 0));
            var dash = new float[]{6 * weight, 2 * weight, weight, 2 * weight};
            var pen = new BasicStroke(weight, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1, dash, 0);
            figure(new Figure(pen.createStrokedShape(geometry), ink, "", 0));
        } else if (!ink.isEmpty() && weight > 0 && round && state.pen.dash() == null && path == null
                && (state.clip == null || state.clip.contains(bounds.getX() - weight / 2,
                        bounds.getY() - weight / 2, bounds.getWidth() + weight, bounds.getHeight() + weight))) {
            paths.add(new Figure(geometry, paper, ink, weight));
        } else if (!ink.isEmpty() && geometric && ((flags & 0xff00) != 0 || state.pen.dash() != null)) {
            if (!paper.isEmpty()) figure(new Figure(geometry, paper, "", 0));
            var outline = state.pen.dash() == null
                    ? state.pen.stroke(weight, state.miterLimit, null).createStrokedShape(geometry)
                    : state.pen.dashed(geometry, mapping(), state.miterLimit);
            figure(new Figure(outline, ink, "", 0));
        } else figure(new Figure(geometry, paper, ink, weight));
    }

    private void figure(Figure layer) {
        int first = paths.size();
        if (state.clip == null) paths.add(layer);
        else PictureRegion.clipFigure(paths, layer, state.clip, new AffineTransform());
        if (state.xor || state.tile != null && !layer.fill().isEmpty()) {
            for (int i = first; i < paths.size(); i++) {
                // 裁剪会把填充和描边拆开，点阵只能用于填充。
                var tile = state.tile == null || layer.fill().isEmpty() || i != first ? null : state.tile.rows();
                mixes.put(i, new EmfBitmap.Mix(state.xor, tile, state.text, state.background));
            }
        }
    }
}

package org.docplum.docx.internal.drawing.geometry;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.effects.TextWarp;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.ooxml.VmlProperties;

import org.w3c.dom.Element;

import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** VML 组合内的无单位数值使用父坐标系。图形的 path 再使用自己的局部坐标系。 */
public record VmlGeometry(float left, float top, float sx, float sy) {
    public static VmlGeometry read(Element owner, float width, float height) {
        return read(owner, width, height, 1000);
    }

    // 旧版组合有时保留外框但将内部坐标尺寸写为 0,0。按直属子项的实际范围还原坐标系，
    // 不能把内部的大坐标当成磅或直接使用上一级组合的比例。
    private static Point groupSize(Element owner, float width, float height) {
        float right = 0, bottom = 0;
        for (var item : children(owner)) {
            Point from, to;
            switch (item.getLocalName()) {
                case "line" -> {
                    from = pair(attr(item, "from"), 0);
                    to = pair(attr(item, "to"), 0);
                    if (from == null || to == null) return null;
                }
                case "group", "rect", "roundrect", "oval", "shape" -> {
                    from = new Point(coordinate(VmlProperties.legacy(item, "left")), coordinate(VmlProperties.legacy(item, "top")));
                    float w = coordinate(VmlProperties.legacy(item, "width")), h = coordinate(VmlProperties.legacy(item, "height"));
                    if (w < 0 || h < 0) return null;
                    to = new Point(from.x() + w, from.y() + h);
                }
                default -> { continue; }
            }
            if (Math.min(from.x(), to.x()) < 0 || Math.min(from.y(), to.y()) < 0) return null;
            right = Math.max(right, Math.max(from.x(), to.x()));
            bottom = Math.max(bottom, Math.max(from.y(), to.y()));
        }
        if (!Float.isFinite(right) || !Float.isFinite(bottom) || right == 0 && bottom == 0) return null;
        if ((width == 0) != (right == 0) || (height == 0) != (bottom == 0)) return null;
        return new Point(right, bottom);
    }

    static VmlGeometry read(Element owner, float width, float height, float defaultSize) {
        return read(owner, null, width, height, defaultSize, null);
    }

    private static VmlGeometry read(Element owner, Element type, float width, float height, float defaultSize,
                                    List<ShapePath.Contour> paths) {
        // Word 也会只写原点的横坐标，纵坐标仍为零。尺寸和线段端点须单独校验。
        String value = or(attr(owner, "coordorigin"), attr(type, "coordorigin")).strip();
        Point origin = pair(value.matches("[+-]?[0-9]+") ? value + "," : value, 0);
        Point size = pair(or(attr(owner, "coordsize"), attr(type, "coordsize")), defaultSize);
        if (origin == null || size == null || size.x() < 0 || size.y() < 0) return null;
        boolean group = "group".equals(owner.getLocalName());
        if (group) {
            if (size.x() == 0 && size.y() == 0) {
                if (origin.x() != 0 || origin.y() != 0) return null;
                size = groupSize(owner, width, height);
                if (size == null) return null;
            } else if ((width == 0) != (size.x() == 0) || (height == 0) != (size.y() == 0)) return null;
        } else if (size.x() == 0 || size.y() == 0 || width == 0 || height == 0) {
            // 水平或垂直线段会将固定轴的 coordsize 写成零。路径在该轴也必须没有跨度。
            if (paths == null || size.x() == 0 && size.y() == 0) return null;
            var bounds = Lists.first(paths).outline().getBounds2D();
            for (int i = 1; i < paths.size(); i++) bounds.add(paths.get(i).outline().getBounds2D());
            if ((size.x() == 0 || width == 0) && bounds.getWidth() != 0
                    || (size.y() == 0 || height == 0) && bounds.getHeight() != 0) return null;
        }
        // 组合的固定轴无缩放基准，Word 把该轴上的子项偏移和长度按 EMU 解释。
        float unit = group ? 1f / 12700 : 0;
        float sx = size.x() == 0 ? unit : width / size.x(), sy = size.y() == 0 ? unit : height / size.y();
        return Float.isFinite(sx) && Float.isFinite(sy) ? new VmlGeometry(origin.x(), origin.y(), sx, sy) : null;
    }

    private static Point pair(String value, float fallback) {
        if (value.isBlank()) return new Point(fallback, fallback);
        String[] parts = value.strip().split("\\s*,\\s*|\\s+", -1);
        if (parts.length != 2) return null;
        float x = coordinate(parts[0]), y = coordinate(parts[1]);
        return Float.isFinite(x) && Float.isFinite(y) ? new Point(x, y) : null;
    }

    public static float coordinate(String value) {
        if (value.isEmpty()) return 0;
        return pt(value + "pt", Float.NaN);
    }

    public float x(float value) { return (value - left) * sx; }
    public float y(float value) { return (value - top) * sy; }

    public Point point(String value) {
        Point p = pair(value, 0);
        return p == null ? null : new Point(x(p.x()), y(p.y()));
    }

    // 实例可在局部坐标系中重设文字区。shapetype 中预设图形的正方形参考框不能直接拉伸到实例宽高，
    // 圆角等需要由实际长短边计算。多区域或公式未解析时，保留预设路径的文字区。
    public static Insets textInsets(Element owner, Element type, float w, float h, String flip, Insets fallback) {
        String value = attr(child(owner, "path"), "textboxrect");
        if (value.isBlank()) return fallback;
        String[] parts = value.strip().split(",", 5);
        if (parts.length != 4) return fallback;
        var space = read(attr(owner, "coordsize").isBlank() && type != null ? type : owner, w, h, 21600);
        if (space == null) return fallback;
        float l = space.x(coordinate(parts[0].strip())), t = space.y(coordinate(parts[1].strip()));
        float r = space.x(coordinate(parts[2].strip())), b = space.y(coordinate(parts[3].strip()));
        if (!(l < r && t < b) || !Float.isFinite(r - l) || !Float.isFinite(b - t)) return fallback;
        boolean x = flip.contains("x"), y = flip.contains("y");
        return new Insets(y ? h - b : t, x ? l : w - r, y ? t : h - b, x ? w - r : l);
    }

    // VML 的 adj 可逐项省略，未写出的各项独立继承类型声明。
    private static String[] adjustments(Element owner, Element type) {
        String[] a = attr(owner, "adj").split(",", 7);
        String[] defaults = attr(type, "adj").split(",", 7);
        a = java.util.Arrays.copyOf(a, Math.max(a.length, defaults.length));
        for (int i = 0; i < defaults.length; i++) {
            if (a[i] == null || a[i].isBlank()) a[i] = defaults[i];
        }
        return a;
    }

    // spt 163 的下边界中点取第一个调节点，折算到 DrawingML 的十万分比。
    public static TextWarp deflateBottom(Element owner, Element type) {
        int mid = number(adjustments(owner, type)[0], 10800);
        return new TextWarp("textDeflateBottom", Map.of("adj", Math.round(mid * 100000f / 21600)), true);
    }

    // 标注的引线折点使用形状自己的坐标，允许在边框外。
    public static ShapePath preset(Element owner, Element type, String kind, float w, float h, Edge pen, String flip) {
        // 过程框的类型声明可另给实际轮廓。不能用预设矩形覆盖自定义或无法解析的路径。
        if (kind.equals("flowChartProcess") && !commands(type).isBlank()) return path(owner, type, w, h);
        var space = read(owner, w, h, 21600);
        if (space == null) return null;
        var a = adjustments(owner, type);
        if (Connectors.supports(kind)) {
            var controls = new java.util.HashMap<String, Float>();
            for (int i = 0; i < Math.min(3, a.length); i++) {
                float v = number(a[i], 10800);
                controls.put("adj" + (i + 1), i == 1 ? space.y(v) / h : space.x(v) / w);
            }
            var ends = new java.util.ArrayList<Figure>();
            var line = Connectors.build(kind, w, h, controls, child(owner, "stroke"), pen, ends);
            return new ShapePath(w, h, line, true, Insets.ZERO, "", List.copyOf(ends))
                    .mirror(flip.contains("x"), flip.contains("y"));
        }
        float s = Math.min(w, h);
        if ("cube".equals(kind)) {
            // spt 16 的深度受短边约束，各面共享同一张填充图片。
            float d = s * Numbers.clamp(number(a[0], 5400), 0, 21600) / 21600;
            var front = ShapePath.polygon(0, d, w - d, d, w - d, h, 0, h);
            var top = ShapePath.polygon(0, d, d, 0, w, 0, w - d, d);
            var right = ShapePath.polygon(w - d, d, w, 0, w, h - d, w - d, h);
            var outline = ShapePath.polygon(0, d, d, 0, w, 0, w, h - d, w - d, h, 0, h);
            outline.moveTo(0, d);
            outline.lineTo(w - d, d);
            outline.lineTo(w, 0);
            outline.moveTo(w - d, d);
            outline.lineTo(w - d, h);
            return new ShapePath(w, h, List.of(new ShapePath.Contour(front, true, false),
                    new ShapePath.Contour(top, true, false, .2, true),
                    new ShapePath.Contour(right, true, false, -.2, true),
                    new ShapePath.Contour(outline, false, true)), new Insets(d, d, 0, 0), "", List.of())
                    .mirror(flip.contains("x"), flip.contains("y"));
        }
        if (kind.startsWith("wedge")) {
            boolean ellipse = kind.equals("wedgeEllipseCallout");
            int y = ellipse ? 24300 : 25920;
            float dx = space.x(number(a[0], ellipse ? 6300 : 1350)) / w - .5f;
            float dy = space.y(a.length > 1 ? number(a[1], y) : y) / h - .5f;
            return ShapePath.legacyPreset(kind, w, h, Map.of("adj1", dx, "adj2", dy), flip);
        }
        if (kind.endsWith("Callout1") || kind.endsWith("Callout2")) {
            int[] p = kind.endsWith("1") ? new int[]{-8280, 24300, -1800, 4050}
                    : new int[]{-10080, 24300, -3600, 4050, -1800, 4050};
            for (int i = 0; i < Math.min(a.length, p.length); i++) p[i] = number(a[i], p[i]);
            float x = space.x(p[p.length - 2]);
            var leader = ShapePath.lines(space.x(p[0]), space.y(p[1]), space.x(p[2]), space.y(p[3]));
            if (p.length == 6) leader.lineTo(x, space.y(p[5]));
            if (kind.startsWith("accent")) {
                leader.moveTo(x, 0);
                leader.lineTo(x, h);
            }
            if (flip.contains("x")) leader.transform(new AffineTransform(-1, 0, 0, 1, w, 0));
            if (flip.contains("y")) leader.transform(new AffineTransform(1, 0, 0, -1, 0, h));
            var border = ShapePath.polygon(0, 0, w, 0, w, h, 0, h);
            var details = pen.width() > 0 ? List.of(new Figure(leader, "", pen.color(), pen.width())) : List.<Figure>of();
            return new ShapePath(w, h, border, false, Insets.ZERO, "", details);
        }
        Map<String, Float> controls = switch (kind) {
            case "roundRect" -> Map.of("adj", arcSize(attr(owner, "arcsize")));
            case "triangle" -> Map.of("adj", space.x(number(a[0], 10800)) / w);
            case "leftBracket", "rightBracket", "bracketPair", "bracePair" -> Map.of("adj", space.y(number(a[0], 1800)) / s);
            case "leftBrace", "rightBrace" -> Map.of("adj1", space.y(number(a[0], 1800)) / s,
                    "adj2", a.length > 1 ? space.y(number(a[1], 10800)) / h : .5f);
            case "downArrow" -> Map.of("adj1", 1 - 2 * space.x(a.length > 1 ? number(a[1], 5400) : 5400) / w,
                    "adj2", (h - space.y(number(a[0], 16200))) / s);
            default -> Map.of();
        };
        return ShapePath.legacyPreset(kind, w, h, controls, flip);
    }

    public static float opacity(Element spec, Element base) {
        String value = or(attr(spec, "opacity"), attr(base, "opacity")).strip();
        float alpha = value.endsWith("f") ? number(value.substring(0, value.length() - 1), 65536) / 65536f
                : value.endsWith("%") ? pt(value.substring(0, value.length() - 1) + "pt", 100) / 100
                : pt(value + "pt", 1);
        return Numbers.clamp(alpha, 0f, 1f);
    }

    private static float arcSize(String value) {
        if (value.endsWith("f")) return number(value.substring(0, value.length() - 1), 10923) / 65536f;
        if (value.endsWith("%")) return pt(value.substring(0, value.length() - 1) + "pt", 20) / 100;
        return pt(value + "pt", .2f);
    }

    public static ShapePath path(Element owner, float width, float height) {
        return path(owner, null, width, height);
    }

    private static String commands(Element shape) {
        return or(attr(child(shape, "path"), "v"), attr(shape, "path"));
    }

    public static ShapePath path(Element owner, Element type, float width, float height) {
        String source = or(commands(owner), commands(type));
        var paths = new Commands(source).parse();
        if (paths == null) return null;
        var space = read(owner, type, width, height, 1000, paths);
        if (space == null) return null;
        String flip = VmlProperties.legacy(owner, "flip");
        boolean x = flip.contains("x"), y = flip.contains("y");
        var transform = new AffineTransform(x ? -space.sx : space.sx, 0, 0, y ? -space.sy : space.sy,
                x ? width : 0, y ? height : 0);
        transform.translate(-space.left, -space.top);
        var contours = paths.stream().map(c -> new ShapePath.Contour(
                new Path2D.Float(c.outline(), transform), c.fill(), c.stroke())).toList();
        if (contours.size() > 1) {
            // Word 按 e 分段独立填色，最后叠加所有描边。合并填充会把内层误挖成孔。
            var layers = new ArrayList<ShapePath.Contour>();
            for (var c : contours) if (c.fill()) layers.add(new ShapePath.Contour(c.outline(), true, false));
            for (var c : contours) if (c.stroke()) layers.add(new ShapePath.Contour(c.outline(), false, true));
            if (!layers.isEmpty()) contours = List.copyOf(layers);
        }
        return new ShapePath(width, height, contours, Insets.ZERO, "", List.of());
    }

    // 缺省的坐标分量为零，如 r-74, 或 r,-364。遇到公式或未知指令放弃整条路径。
    private static final class Commands {
        final String source;
        int at;

        Commands(String source) { this.source = source; }

        private char peek() {
            while (at < source.length() && Character.isWhitespace(source.charAt(at))) at++;
            return at < source.length() ? source.charAt(at) : 0;
        }

        private int next() {
            char c = peek();
            int start = at;
            if (c == '-' || c == '+') at++;
            while (at < source.length() && Character.isDigit(source.charAt(at))) at++;
            int value = start == at ? 0 : Integer.parseInt(source, start, at, 10);
            if (peek() == ',') at++;
            return value;
        }

        private boolean argument() {
            char c = peek();
            return c == ',' || c == '-' || c == '+' || Character.isDigit(c);
        }

        // ar/at 逆时针，wr/wa 顺时针。起止坐标给出射线，不要求端点已经落在椭圆上。
        // 在 VML 局部坐标求交后再统一缩放和镜像，避免把组内的非等比缩放套到角度上。
        private boolean arc(Path2D.Float path, boolean clockwise) {
            char kind = peek();
            if (kind != 'r' && kind != (clockwise ? 'a' : 't')) return false;
            at++;
            boolean connect = kind != 'r';
            do {
                double x = next(), y = next(), w = next() - x, h = next() - y;
                double x1 = next(), y1 = next();
                if (w <= 0 || h <= 0 || !argument()) return false;
                double x2 = next();
                if (source.charAt(at - 1) != ',' && !argument()) return false;
                double y2 = next();
                var segment = new Arc2D.Double(x, y, w, h, 0, 0, Arc2D.OPEN);
                segment.setAngles(x1, y1, x2, y2);
                if (clockwise) {
                    double angle = segment.getAngleExtent();
                    segment.setAngleExtent(angle == 360 ? -360 : angle - 360);
                }
                path.append(segment, connect);
                // 一条命令的第二组坐标起，Word 从上一段的终点连到新弧的起点。
                connect = true;
            } while (argument());
            return true;
        }

        List<ShapePath.Contour> parse() {
            var result = new ArrayList<ShapePath.Contour>();
            try {
                while (peek() != 0) {
                    var part = contour();
                    if (part == null) return null;
                    result.add(part);
                }
            } catch (NumberFormatException malformed) {
                return null;
            }
            return result.isEmpty() ? null : result;
        }

        // e 分隔独立的着色范围，nf 和 ns 只关闭本段的填充或描边。
        private ShapePath.Contour contour() {
            var path = new Path2D.Float(Path2D.WIND_EVEN_ODD);
            boolean drawn = false, fill = true, stroke = true;
            while (peek() != 0) {
                char op = source.charAt(at++);
                if (op == 'e') break;
                if (op == 'n') {
                    if (peek() == 'f') fill = false;
                    else if (peek() == 's') stroke = false;
                    else return null;
                    at++;
                    continue;
                }
                if (op == 'a' || op == 'w') {
                    if (!arc(path, op == 'w')) return null;
                    drawn = true;
                    continue;
                }
                if (op == 'h' && peek() == 'd' && path.getCurrentPoint() != null) {
                    at++;
                    continue;
                }
                if (op != 'm' && path.getCurrentPoint() == null) return null;
                if (op == 'x') {
                    path.closePath();
                    continue;
                }
                boolean relative = op == 't' || op == 'r' || op == 'v';
                do {
                    var p = relative ? path.getCurrentPoint() : null;
                    float x = p == null ? 0 : (float) p.getX();
                    float y = p == null ? 0 : (float) p.getY();
                    switch (op) {
                        case 'm', 't' -> path.moveTo(x + next(), y + next());
                        case 'l', 'r' -> path.lineTo(x + next(), y + next());
                        case 'c', 'v' -> path.curveTo(x + next(), y + next(), x + next(), y + next(),
                                x + next(), y + next());
                        default -> { return null; }
                    }
                    if (op != 'm' && op != 't') drawn = true;
                    if (op == 'm') op = 'l';
                } while (argument());
            }
            return drawn ? new ShapePath.Contour(path, fill, stroke) : null;
        }
    }
}

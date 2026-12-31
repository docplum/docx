package org.docplum.docx.internal.drawing.geometry;

import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Orientation;
import org.docplum.docx.internal.model.Model.Shadow;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.model.drawing.Gradient.Stop;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;

import java.awt.BasicStroke;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 局部坐标从左上角开始，单位为磅。形状和内部可用文字矩形来自同一组几何参数。 */
public record ShapePath(float width, float height, List<Contour> contours, Insets padding,
                        DrawingPaint paint, List<Figure> details) {
    public ShapePath(float width, float height, List<Contour> contours, Insets padding, String dash, List<Figure> details) {
        this(width, height, contours, padding, new DrawingPaint(dash), details);
    }

    // 每条 DrawingML 路径都有自己的坐标系和绘制开关。重叠路径不能共用一次填充。
    public record Contour(java.awt.Shape outline, boolean fill, boolean stroke, double tone, boolean extrude) {
        public Contour(java.awt.Shape outline, boolean fill, boolean stroke) {
            this(outline, fill, stroke, 0, true);
        }

        public Gradient gradient(Gradient base) {
            if (tone == 0 || base == null) return base;
            return base.withStops(base.stops().stream()
                    .map(stop -> new Stop(stop.position(), color(stop.color()), stop.opacity())).toList());
        }

        public String color(String base) {
            if (tone == 0 || base.isEmpty()) return base;
            int rgb = Integer.parseInt(base, 16);
            double factor = (1 - Math.abs(tone)) / 255, add = Math.max(0, tone);
            return Styles.rgb((rgb >> 16) * factor + add, (rgb >> 8 & 255) * factor + add,
                    (rgb & 255) * factor + add);
        }
    }

    public ShapePath(float width, float height, java.awt.Shape outline, boolean open, Insets padding,
                     String dash, List<Figure> details) {
        this(width, height, List.of(new Contour(outline, !open, true)), padding, dash, details);
    }

    public AffineTransform transform(float left, float bottom, float w, float h) {
        return new AffineTransform(width > 0 ? w / width : 1, 0, 0, height > 0 ? -h / height : -1, left, bottom + h);
    }

    public static ShapePath shadowPath(Shape shape) {
        return shape.path() != null ? shape.path()
                : new ShapePath(shape.width(), shape.height(),
                        new Rectangle2D.Float(0, 0, shape.width(), shape.height()), false, Insets.ZERO, "", List.of());
    }

    // algn 的原点是实绘轮廓的边界，斜接可能伸出原框数十磅。虚线不影响定位框。
    public Rectangle2D inkBounds(Shape shape) {
        var box = new Path2D.Double();
        for (var c : contours) {
            if (c.fill() && (shape.gradient() != null || !shape.fill().isEmpty() && paint.fillAlpha() > 0)) {
                box.append(c.outline(), false);
            }
            if (!shape.strokeOutline() || !c.stroke() || paint.strokeAlpha() <= 0) continue;
            box.append(paint.banded() ? paint.band(shape, c.outline())
                    : new BasicStroke(shape.border().width(), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 8)
                            .createStrokedShape(c.outline()), false);
        }
        return box.getBounds2D();
    }

    // 返回原尺寸下相对于外框的占用量。声明的效果框可能已包含笔画，不能叠加两次。
    // 普通行内图和浮图借用下页边距时都要保护外侧笔画，包括锐角处的斜接。
    public Insets paintedInsets(Shape shape) {
        var e = shape.effect();
        var ink = inkBounds(shape);
        double sx = width > 0 ? shape.width() / (double) width : 1;
        double sy = height > 0 ? shape.height() / (double) height : 1;
        return new Insets(Math.max(e.top(), (float) (-ink.getMinY() * sy)),
                Math.max(e.right(), (float) (ink.getMaxX() * sx - shape.width())),
                Math.max(e.bottom(), (float) (ink.getMaxY() * sy - shape.height())),
                Math.max(e.left(), (float) (-ink.getMinX() * sx)));
    }

    public static AffineTransform project(Shadow sh, Rectangle2D box) {
        double x = box.getX() + box.getWidth() * sh.origin().x();
        double y = box.getY() + box.getHeight() * sh.origin().y();
        return new AffineTransform(sh.scaleX(), 0, 0, sh.scaleY(),
                sh.dx() + (1 - sh.scaleX()) * x, sh.dy() + (1 - sh.scaleY()) * y);
    }

    public static float[] dashes(String preset, float u) {
        return switch (preset) {
            case "dash" -> new float[]{4 * u, 3 * u};
            case "dot" -> new float[]{u, 3 * u};
            case "dashDot" -> new float[]{4 * u, 3 * u, u, 3 * u};
            case "lgDash" -> new float[]{8 * u, 3 * u};
            case "lgDashDot" -> new float[]{8 * u, 3 * u, u, 3 * u};
            case "lgDashDotDot" -> new float[]{8 * u, 3 * u, u, 3 * u, u, 3 * u};
            case "sysDash" -> new float[]{3 * u, u};
            case "sysDot" -> new float[]{u, u};
            case "sysDashDot" -> new float[]{3 * u, u, u, u};
            case "sysDashDotDot" -> new float[]{3 * u, u, u, u, u, u};
            default -> new float[0];
        };
    }

    public static boolean supports(String type) {
        return Connectors.supports(type) || DrawingGeometry.supports(type);
    }

    // 数值路径有自己的坐标系。旧式签字线可能只有 w，所有 y 坐标均为 0。
    // 含未解析的公式或绘制命令时必须整体回退，不能把部分图案画成实心矩形。
    public static List<Contour> custom(Element geometry, float w, float h) {
        var paths = children(child(geometry, "pathLst"));
        if (paths.isEmpty()) return null;
        var result = new ArrayList<Contour>(paths.size());
        for (var source : paths) {
            if (!addPath(result, source, w, h)) return null;
        }
        return result.isEmpty() ? null : result;
    }

    private static boolean addPath(List<Contour> result, Element source, float w, float h) {
        if (!"path".equals(source.getLocalName())) return false;
        String fill = attr(source, "fill");
        if (!fill.isEmpty() && !fill.equals("norm") && !fill.equals("none")) return false;
        float sx = scale(source, "w", w), sy = scale(source, "h", h);
        if (!Float.isFinite(sx) || !Float.isFinite(sy)) return false;
        var path = new Path2D.Float();
        var coords = new float[6];
        boolean drawn = false;
        for (var command : children(source)) {
            String op = command.getLocalName();
            if (!op.equals("moveTo") && path.getCurrentPoint() == null) return false;
            int count = switch (op) {
                case "close" -> 0;
                case "moveTo", "lnTo" -> 1;
                case "quadBezTo" -> 2;
                case "cubicBezTo" -> 3;
                default -> -1;
            };
            var points = children(command);
            if (points.size() != count) return false;
            int n = 0;
            for (var pt : points) {
                if (!"pt".equals(pt.getLocalName())) return false;
                int x = number(attr(pt, "x"), Integer.MIN_VALUE), y = number(attr(pt, "y"), Integer.MIN_VALUE);
                if (x == Integer.MIN_VALUE || y == Integer.MIN_VALUE) return false;
                // 单轴直线有时把另一轴的坐标系写成零，只有该轴所有点也为零时才有确定位置。
                if (sx == 0 && x != 0 || sy == 0 && y != 0) return false;
                coords[n++] = x * sx;
                coords[n++] = y * sy;
            }
            switch (op) {
                case "moveTo" -> path.moveTo(coords[0], coords[1]);
                case "lnTo" -> path.lineTo(coords[0], coords[1]);
                case "quadBezTo" -> path.quadTo(coords[0], coords[1], coords[2], coords[3]);
                case "cubicBezTo" -> path.curveTo(coords[0], coords[1], coords[2], coords[3], coords[4], coords[5]);
                case "close" -> path.closePath();
            }
            drawn |= count > 0 && !op.equals("moveTo");
        }
        // moveTo 后立即 close 没有可绘制的线段，不能因此丢弃同一图形中的其它路径。
        if (drawn) result.add(new Contour(path, !"none".equals(fill), enabled(or(attr(source, "stroke"), "1"))));
        return true;
    }

    private static float scale(Element path, String axis, float size) {
        String v = attr(path, axis);
        if (v.isEmpty()) return 1f / 12700;
        int extent = number(v, -1);
        if (extent == 0) return 0;
        return extent > 0 ? size / extent : Float.NaN;
    }

    public static ShapePath read(Element properties, float w, float h, Edge pen, Orientation orientation, DrawingPaint paint) {
        var preset = child(properties, "prstGeom");
        var line = child(properties, "ln");
        String type = or(attr(preset, "prst"), "rect");
        String dash = paint.dash();
        var custom = custom(child(properties, "custGeom"), w, h);
        if (custom == null && (!supports(type) || type.equals("rect") && paint.plain())) return null;
        if (custom == null && !Connectors.supports(type) && (w <= 0 || h <= 0)) return null;
        var raw = DrawingGeometry.adjustments(preset);
        ShapePath path;
        if (custom != null) {
            path = new ShapePath(w, h, List.copyOf(custom), Insets.ZERO, dash, List.of());
        } else if (Connectors.supports(type)) {
            Map<String, Float> controls = new HashMap<>();
            raw.forEach((key, value) -> controls.put(key, value / 100000f));
            var details = new ArrayList<Figure>();
            var outline = Connectors.build(type, w, h, controls, line, pen, details);
            path = new ShapePath(w, h, outline, true, Insets.ZERO, dash, List.copyOf(details));
        } else {
            path = DrawingGeometry.shape(type, w, h, raw, dash);
        }
        if (!paint.equals(path.paint)) path = new ShapePath(w, h, path.contours, path.padding, paint, path.details);
        return path.mirror(orientation.flipH(), orientation.flipV());
    }

    public ShapePath mirror(boolean flipX, boolean flipY) {
        if (!flipX && !flipY) return this;
        var mirror = new AffineTransform(flipX ? -1 : 1, 0, 0, flipY ? -1 : 1, flipX ? width : 0, flipY ? height : 0);
        var paths = contours.stream().map(c -> new Contour(mirror.createTransformedShape(c.outline()),
                c.fill(), c.stroke(), c.tone(), c.extrude())).toList();
        var parts = details.stream().map(f -> new Figure(mirror.createTransformedShape(f.path()),
                f.fill(), f.stroke(), f.weight(), f.opacity())).toList();
        var pad = new Insets(flipY ? padding.bottom() : padding.top(), flipX ? padding.left() : padding.right(),
                flipY ? padding.top() : padding.bottom(), flipX ? padding.right() : padding.left());
        return new ShapePath(width, height, paths, pad, paint, parts);
    }

    static ShapePath legacyPreset(String kind, float w, float h, Map<String, Float> controls, String flip) {
        var raw = new HashMap<String, Integer>();
        controls.forEach((name, value) -> raw.put(name, Math.round(value * 100000)));
        return DrawingGeometry.shape(kind, w, h, raw, "").mirror(flip.contains("x"), flip.contains("y"));
    }

    public static Path2D.Float lines(float... points) {
        var path = new Path2D.Float();
        path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
        return path;
    }

    public static Path2D.Float polygon(float... points) {
        var path = lines(points);
        path.closePath();
        return path;
    }
}

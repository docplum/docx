package org.docplum.docx.internal.drawing.geometry;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Point;

import org.w3c.dom.Element;

import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.docplum.docx.internal.drawing.geometry.ShapePath.lines;
import static org.docplum.docx.internal.drawing.geometry.ShapePath.polygon;
import static org.docplum.docx.internal.ooxml.Xml.attr;
import static org.docplum.docx.internal.ooxml.Xml.child;

/** 折线和曲线共享控制点。端点沿曲线切向定位，填充颜色取自连接线本身。 */
public final class Connectors {
    private static final Set<String> TYPES = Set.of("line", "lineInv", "straightConnector1",
            "bentConnector2", "bentConnector3", "bentConnector4", "bentConnector5",
            "curvedConnector2", "curvedConnector3", "curvedConnector4", "curvedConnector5");

    private Connectors() {}

    static boolean supports(String type) { return TYPES.contains(type); }

    static java.awt.Shape build(String type, float w, float h, Map<String, Float> controls, Element line,
                                Edge pen, List<Figure> details) {
        boolean inverse = type.equals("lineInv");
        int segments = type.startsWith("line") ? 1 : type.charAt(type.length() - 1) - '0';
        float x = controls.getOrDefault("adj1", .5f) * w;
        float y = controls.getOrDefault("adj2", .5f) * h;
        float z = controls.getOrDefault("adj3", .5f) * w;
        var points = new ArrayList<Point>();
        points.add(new Point(0, inverse ? h : 0));
        if (segments >= 2) points.add(new Point(segments == 2 ? w : x, 0));
        if (segments >= 3) points.add(new Point(x, segments == 3 ? h : y));
        if (segments >= 4) points.add(new Point(segments == 4 ? w : z, y));
        if (segments == 5) points.add(new Point(z, h));
        points.add(new Point(w, inverse ? 0 : h));
        boolean vml = line != null && "stroke".equals(line.getLocalName());
        var startEnd = vml ? End.legacy(line, "startarrow") : End.drawing(child(line, "headEnd"));
        var finishEnd = vml ? End.legacy(line, "endarrow") : End.drawing(child(line, "tailEnd"));
        Point head = mark(startEnd, pen, points, 0, 1, details);
        Point tail = mark(finishEnd, pen, points, segments, -1, details);
        var path = lines(head.x(), head.y());
        if (type.startsWith("curved")) {
            Point start = Lists.first(points);
            for (int j = 1; j < segments; j++) {
                var bend = points.get(j);
                // 端点为箭头缩短时不拉动整段曲线，控制点仍按原始折线计算。
                Point end = j == segments - 1 ? Lists.last(points) : mid(bend, points.get(j + 1));
                var curve = new Point[]{start, mid(start, bend), mid(bend, end), end};
                if (j == 1 && !start.equals(head)) {
                    shorten(curve, 0, 1, head);
                    path.moveTo(curve[0].x(), curve[0].y());
                }
                if (j == segments - 1 && !end.equals(tail)) shorten(curve, 3, -1, tail);
                path.curveTo(curve[1].x(), curve[1].y(), curve[2].x(), curve[2].y(), curve[3].x(), curve[3].y());
                start = end;
            }
        } else {
            for (int i = 1; i < segments; i++) path.lineTo(points.get(i).x(), points.get(i).y());
            path.lineTo(tail.x(), tail.y());
        }
        return path;
    }

    // 在三次贝塞尔曲线上截去箭头遮住的首段。末段反向使用相同的 de Casteljau 切分。
    private static void shorten(Point[] curve, int start, int step, Point trim) {
        Point p = curve[start], a = curve[start + step], b = curve[start + 2 * step], end = curve[start + 3 * step];
        double distance = Math.hypot(trim.x() - p.x(), trim.y() - p.y());
        float low = 0, high = 1;
        for (int i = 0; i < 14; i++) {
            float t = (low + high) / 2;
            var m = interpolate(a, b, t);
            var c = interpolate(b, end, t);
            var d = interpolate(m, c, t);
            var cut = interpolate(interpolate(interpolate(p, a, t), m, t), d, t);
            if (Math.hypot(cut.x() - p.x(), cut.y() - p.y()) < distance) low = t;
            else high = t;
            curve[start] = cut;
            curve[start + step] = d;
            curve[start + 2 * step] = c;
        }
    }

    private static Point interpolate(Point a, Point b, float t) {
        return new Point(a.x() + t * (b.x() - a.x()), a.y() + t * (b.y() - a.y()));
    }

    private static Point mid(Point a, Point b) {
        return new Point((a.x() + b.x()) / 2, (a.y() + b.y()) / 2);
    }

    // VML 线段从翻转后的起点指向终点。保留虚线，端点与 DrawingML 共用笔宽、切向和截短计算。
    public static ShapePath legacyLine(Element stroke, float w, float h, float x, float y, Edge pen, String dash) {
        var points = List.of(new Point(x, y), new Point(w - x, h - y));
        var details = new ArrayList<Figure>(2);
        var head = mark(End.legacy(stroke, "startarrow"), pen, points, 0, 1, details);
        var tail = mark(End.legacy(stroke, "endarrow"), pen, points, 1, -1, details);
        var line = lines(head.x(), head.y(), tail.x(), tail.y());
        return new ShapePath(w, h, line, true, Insets.ZERO, dash, List.copyOf(details));
    }

    private record End(String type, int length, int width) {
        static End drawing(Element node) {
            if (node == null) return null;
            return new End(attr(node, "type"), factor(attr(node, "len")), factor(attr(node, "w")));
        }

        static End legacy(Element stroke, String key) {
            String type = switch (attr(stroke, key)) {
                case "block" -> "triangle";
                case "open" -> "arrow";
                case "classic" -> "stealth";
                case "oval", "diamond" -> attr(stroke, key);
                default -> "";
            };
            if (type.isEmpty()) return null;
            return new End(type, factor(attr(stroke, key + "length")), factor(attr(stroke, key + "width")));
        }

        private static int factor(String size) {
            return switch (size) {
                case "sm", "short", "narrow" -> 2;
                case "lg", "long", "wide" -> 5;
                default -> 3;
            };
        }
    }

    private static Point mark(End end, Edge pen, List<Point> points, int first, int step, List<Figure> details) {
        Point tip = points.get(first);
        if (end == null || pen.width() <= 0) return tip;
        int i = first + step;
        while (i >= 0 && i < points.size() && tip.equals(points.get(i))) i += step;
        if (i < 0 || i >= points.size()) return tip;
        float dx = tip.x() - points.get(i).x(), dy = tip.y() - points.get(i).y();
        float distance = (float) Math.hypot(dx, dy);
        if (distance == 0) return tip;
        dx /= distance;
        dy /= distance;
        float unit = Math.max(2, pen.width());
        float len = end.length() * unit, r = end.width() * unit / 2;
        float trim = 0;
        java.awt.Shape path;
        switch (end.type()) {
            case "triangle" -> {
                path = polygon(-len, -r, 0, 0, -len, r);
                trim = len - unit / 2;
            }
            case "stealth" -> {
                path = polygon(-len, -r, 0, 0, -len, r, -2 * len / 3, 0);
                trim = 2 * len / 3;
            }
            case "diamond" -> path = polygon(-len / 2, 0, 0, -r, len / 2, 0, 0, r);
            case "oval" -> path = new Ellipse2D.Float(-len / 2, -r, len, 2 * r);
            case "arrow" -> {
                float arm = len + pen.width() * .75f;
                float half = r + pen.width() * .75f;
                var outline = lines(-arm, -half, -pen.width() / 2, 0, -arm, half);
                path = new java.awt.BasicStroke(pen.width(), java.awt.BasicStroke.CAP_ROUND,
                        java.awt.BasicStroke.JOIN_ROUND).createStrokedShape(outline);
                trim = pen.width();
            }
            default -> { return tip; }
        }
        var turn = new AffineTransform(dx, dy, -dy, dx, tip.x(), tip.y());
        details.add(new Figure(turn.createTransformedShape(path), pen.color(), "", 0));
        trim = Math.min(trim, distance / 2);
        return new Point(tip.x() - trim * dx, tip.y() - trim * dy);
    }
}

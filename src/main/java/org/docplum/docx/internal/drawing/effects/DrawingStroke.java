package org.docplum.docx.internal.drawing.effects;

import org.docplum.docx.internal.Lists;

import java.awt.BasicStroke;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.FlatteningPathIterator;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;

/** DrawingML 复合描边的可见区域。使用左上原点的局部坐标，缝隙保留下方的填充或图片。 */
public final class DrawingStroke {
    private DrawingStroke() {}

    // 图片复合虚线从顶部切点的前一顶点起算。先展平原裁剪轮廓再外移半支笔，
    // 直接放大椭圆的包围框会改变周长，虚线走到另一侧时已错开。
    public static Shape pictureContour(float w, float h, float rx, float ry, float outset) {
        // 交换两轴，让 RoundRectangle2D 左侧向下的起始边变为顶部向右。
        var curve = new RoundRectangle2D.Double(0, 0, h, w, 2 * ry, 2 * rx);
        var swap = new AffineTransform(0, 1, 1, 0, 0, 0);
        var it = new FlatteningPathIterator(curve.getPathIterator(swap), .125, 6);
        var points = new ArrayList<Point2D.Double>();
        var xy = new double[2];
        for (; !it.isDone(); it.next()) {
            if (it.currentSegment(xy) == PathIterator.SEG_CLOSE) break;
            var p = new Point2D.Double(xy[0], xy[1]);
            if (points.isEmpty() || !Lists.last(points).equals(p)) points.add(p);
        }
        if (!points.isEmpty() && Lists.first(points).equals(Lists.last(points))) Lists.removeLast(points);
        return parallel(points, true, outset);
    }

    // 直线、折线与展平的轮廓共用法向偏移。开放路径在两端垂直收笔，不能凭空连接首尾。
    private static Path2D.Double parallel(List<Point2D.Double> points, boolean closed, double outset) {
        var path = new Path2D.Double();
        if (points.size() < (closed ? 3 : 2)) return path;
        Point2D.Double previous = closed ? normal(Lists.last(points), Lists.first(points))
                : normal(Lists.first(points), points.get(1));
        for (int i = 0; i < points.size(); i++) {
            var p = points.get(i);
            var next = i + 1 < points.size() ? normal(p, points.get(i + 1))
                    : closed ? normal(p, Lists.first(points)) : previous;
            double denominator = 1 + previous.x * next.x + previous.y * next.y;
            // 与 BasicStroke 相同的斜接上限。折返处退到斜切，避免接近零的分母。
            if (denominator < 2.0 / (8 * 8)) {
                if (i == 0) path.moveTo(p.x + previous.x * outset, p.y + previous.y * outset);
                else path.lineTo(p.x + previous.x * outset, p.y + previous.y * outset);
                path.lineTo(p.x + next.x * outset, p.y + next.y * outset);
            } else {
                double distance = outset / denominator;
                double x = p.x + (previous.x + next.x) * distance;
                double y = p.y + (previous.y + next.y) * distance;
                if (i == 0) path.moveTo(x, y);
                else path.lineTo(x, y);
            }
            previous = next;
        }
        if (closed) path.closePath();
        return path;
    }

    private static Point2D.Double normal(Point2D.Double from, Point2D.Double to) {
        double length = from.distance(to);
        return new Point2D.Double((to.y - from.y) / length, (from.x - to.x) / length);
    }

    public static Shape band(Shape path, float width, String compound, boolean inset, float[] dashes, String geometry) {
        if (!(width > 0) || !Float.isFinite(2 * width)) return new Area();
        // Word 从外向内的各条带边界，以整支笔的宽度为单位。开放直线从行进方向的左侧起算。
        double[] edges = switch (compound == null ? "" : compound) {
            case "dbl" -> new double[]{0, 1d / 3, 2d / 3, 1};
            case "thickThin" -> new double[]{0, .6, .8, 1};
            case "thinThick" -> new double[]{0, .2, .4, 1};
            case "tri" -> new double[]{0, 1d / 6, 2d / 6, 4d / 6, 5d / 6, 1};
            default -> new double[]{0, 1};
        };
        var rings = new ArrayList<List<Point2D.Double>>();
        var lines = new ArrayList<List<Point2D.Double>>();
        if (!flatten(path, inset, rings, lines)) return stroke(path, width, null);
        double origin = inset ? 0 : -.5;
        // Word 的单线内描边在闭合凸轮廓上缩放中心线，保留一个 300 dpi 设备点。
        // 填充仍用原轮廓。凹角和复合线需按法向逐带求差，直接缩放会在尖角处断开。
        if (inset && edges.length == 2 && rings.size() == 1 && lines.isEmpty() && scaleInset(geometry, Lists.first(rings))) {
            var bounds = "heart".equals(geometry) ? controlBounds(path) : path.getBounds2D();
            if (bounds.isEmpty()) return new Area();
            double shrink = width - 2 * (72.0 / 300);
            double sx = 1 - shrink / bounds.getWidth(), sy = 1 - shrink / bounds.getHeight();
            var center = new AffineTransform(sx, 0, 0, sy,
                    bounds.getCenterX() * (1 - sx), bounds.getCenterY() * (1 - sy));
            var scaled = center.createTransformedShape(path);
            return stroke(scaled, width, pattern(dashes, scaled));
        }

        // 以轮廓裁出单支内置虚线时，节距按半笔宽量取。缩放中心线及复合线仍用原节距。
        boolean singleInset = inset && edges.length == 2;
        var dash = pattern(dashes, path);
        if (singleInset && dash != null) {
            dash = dash.clone();
            for (int i = 0; i < dash.length; i++) dash[i] /= 2;
            dash = pattern(dash, path);
        }
        var stripes = new Path2D.Double();
        if (!lines.isEmpty()) {
            for (int i = 0; i < edges.length; i += 2) {
                double offset = (origin + (edges[i] + edges[i + 1]) / 2) * width;
                var center = new Path2D.Double();
                for (var line : lines) center.append(parallel(line, false, -offset), false);
                float pen = (float) ((edges[i + 1] - edges[i]) * width);
                if (singleInset && dash != null) {
                    // 先在原折线上量取节距，转弯后沿用已走过的长度。
                    var original = new Path2D.Double();
                    for (var line : lines) original.append(parallel(line, false, 0), false);
                    var visible = new Area(stroke(original, width * 2, pattern(dash, original)));
                    visible.intersect(new Area(stroke(center, pen, null)));
                    stripes.append(visible, false);
                } else {
                    stripes.append(stroke(center, pen, pattern(dash, center)), false);
                }
            }
        }
        if (rings.isEmpty()) return stripes;
        if (inset && dash == null && (rings.size() > 1 || !lines.isEmpty())) {
            // 同一条路径中的内外环各自偏移，再按反向内缘填充。窄于笔宽的边框仍保留交叠部分。
            for (var ring : rings) {
                for (int i = 0; i < edges.length; i += 2) {
                    stripes.append(parallel(ring, true, -edges[i] * width), false);
                    stripes.append(parallel(Lists.reversed(ring), true, edges[i + 1] * width), false);
                }
            }
            return stripes;
        }
        if (!lines.isEmpty()) {
            var outline = new Path2D.Double(path.getPathIterator(null).getWindingRule());
            for (var ring : rings) outline.append(parallel(ring, true, 0), false);
            path = outline;
        }
        var inside = new Area(path);
        if (dash != null) {
            // Word 转为轮廓的虚线从闭合点的前一个顶点起笔。
            var shifted = new Path2D.Double();
            for (var ring : rings) {
                shifted.moveTo(Lists.last(ring).x, Lists.last(ring).y);
                for (int i = 0; i < ring.size() - 1; i++) shifted.lineTo(ring.get(i).x, ring.get(i).y);
                shifted.closePath();
            }
            path = shifted;
        }
        Area result;
        if (singleInset) {
            // 外缘就是原轮廓。直接相交，避免相同曲线连续求差产生细碎的零面积子路径。
            result = inside;
            result.intersect(new Area(stroke(path, 2 * width, dash)));
        } else {
            result = new Area();
            for (int i = 0; i < edges.length; i += 2) {
                var stripe = boundary(inside, path, (origin + edges[i]) * width, dash);
                stripe.subtract(boundary(inside, path, (origin + edges[i + 1]) * width, dash));
                result.add(stripe);
            }
        }
        if (!lines.isEmpty()) result.add(new Area(stripes));
        return dash == null ? result : visibleStripes(result, width);
    }

    // Area 裁切很细的虚线时会留下大量数值误差形成的往返折线。这里只处理填充带，
    // 不过滤需要描边的原线段。保留内环方向和每条曲线的控制点。
    private static Shape visibleStripes(Area ink, float width) {
        double epsilon = Math.min(1e-4, width * .001);
        var visible = new Path2D.Double();
        var part = new Path2D.Double();
        var xy = new double[6];
        for (var it = ink.getPathIterator(null); !it.isDone(); it.next()) {
            switch (it.currentSegment(xy)) {
                case PathIterator.SEG_MOVETO -> part.moveTo(xy[0], xy[1]);
                case PathIterator.SEG_LINETO -> part.lineTo(xy[0], xy[1]);
                case PathIterator.SEG_QUADTO -> part.quadTo(xy[0], xy[1], xy[2], xy[3]);
                case PathIterator.SEG_CUBICTO -> part.curveTo(xy[0], xy[1], xy[2], xy[3], xy[4], xy[5]);
                case PathIterator.SEG_CLOSE -> {
                    var box = part.getBounds2D();
                    if (box.getWidth() > epsilon && box.getHeight() > epsilon) {
                        part.closePath();
                        visible.append(part, false);
                    }
                    part.reset();
                }
            }
        }
        return visible;
    }

    // 分开闭合轮廓和开放线段，保留内外环绕向。限制布尔运算的输入规模。
    private static boolean flatten(Shape path, boolean inset, List<List<Point2D.Double>> rings,
                                  List<List<Point2D.Double>> lines) {
        var vertices = new ArrayList<Point2D.Double>();
        var it = new FlatteningPathIterator(path.getPathIterator(null), .05, 8);
        var xy = new double[2];
        boolean afterClose = false;
        for (int count = 0; ; it.next()) {
            if (!it.isDone() && ++count > 512) return false;
            int kind = it.isDone() ? -1 : it.currentSegment(xy);
            if (kind != PathIterator.SEG_LINETO) {
                var start = vertices.isEmpty() ? null : Lists.first(vertices);
                if (kind == PathIterator.SEG_CLOSE && start != null) {
                    if (Lists.last(vertices).distance(start) < 1e-6) Lists.removeLast(vertices);
                    if (vertices.size() >= 3) rings.add(vertices);
                    else if (vertices.size() == 2) lines.add(vertices);
                } else if (vertices.size() >= 2) {
                    lines.add(vertices);
                    // close 后的线段从同一起点折回，例如带强调线的标注。保留往返两侧的内描边。
                    if (afterClose && inset) lines.add(Lists.reversed(vertices));
                }
                if (kind == -1) break;
                vertices = new ArrayList<>();
                afterClose = kind == PathIterator.SEG_CLOSE;
                if (afterClose) {
                    if (start != null) vertices.add(start);
                    continue;
                }
            }
            if (!Double.isFinite(xy[0]) || !Double.isFinite(xy[1])) {
                rings.clear();
                lines.clear();
                return true;
            }
            var point = new Point2D.Double(xy[0], xy[1]);
            if (!vertices.isEmpty() && point.distance(Lists.last(vertices)) < 1e-6) continue;
            vertices.add(point);
        }
        return true;
    }

    private static Rectangle2D controlBounds(Shape path) {
        var it = path.getPathIterator(null);
        var xy = new double[6];
        it.currentSegment(xy);
        var box = new Rectangle2D.Double(xy[0], xy[1], 0, 0);
        for (; !it.isDone(); it.next()) {
            int end = switch (it.currentSegment(xy)) {
                case PathIterator.SEG_CLOSE -> 0;
                case PathIterator.SEG_CUBICTO -> 6;
                case PathIterator.SEG_QUADTO -> 4;
                default -> 2;
            };
            for (int i = 0; i < end; i += 2) box.add(xy[i], xy[i + 1]);
        }
        return box;
    }

    private static boolean scaleInset(String geometry, List<Point2D.Double> points) {
        // Word 对带弦的圆弧和这三类流程图逐带裁切，对心形按两段三次曲线的控制框缩放。
        // 普通凸多边形和圆角矩形则按轮廓判断，保留自定义路径与调整手柄造成的凹角。
        switch (geometry) {
            case "chord", "flowChartTerminator", "flowChartMagneticDrum", "flowChartDisplay" -> { return false; }
            case "heart" -> { return true; }
        }
        if (points.size() < 3) return false;
        var a = points.get(points.size() - 2);
        var b = Lists.last(points);
        double turn = 0;
        for (var c : points) {
            double ux = b.x - a.x, uy = b.y - a.y, vx = c.x - b.x, vy = c.y - b.y;
            double angle = Math.atan2(ux * vy - uy * vx, ux * vx + uy * vy);
            if (angle * turn < 0) return false;
            turn += angle;
            a = b;
            b = c;
        }
        return Math.abs(Math.abs(turn) - (2 * Math.PI)) < 1e-6;
    }

    // 复合线从外向内按法向距离做斜接。正值向内收，负值向外扩。
    private static Area boundary(Area inside, Shape path, double offset, float[] dash) {
        var result = new Area(inside);
        if (offset != 0) {
            var rim = new Area(stroke(path, (float) (2 * Math.abs(offset)), dash));
            if (offset < 0) result.add(rim);
            else result.subtract(rim);
        }
        return result;
    }

    private static Shape stroke(Shape path, float width, float[] dash) {
        return new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 8, dash, 0)
                .createStrokedShape(path);
    }

    // 按最终描边路径的控制多边形估算长度上限，缩放或斜接后不能沿用原轮廓的长度。
    public static float[] pattern(float[] dash, Shape path) {
        if (dash == null || dash.length == 0 || dash.length > 2048) return null;
        double length = 0, x = 0, y = 0, startX = 0, startY = 0;
        var xy = new double[6];
        for (var it = path.getPathIterator(null); !it.isDone(); it.next()) {
            int kind = it.currentSegment(xy);
            if (kind == PathIterator.SEG_MOVETO) {
                startX = x = xy[0];
                startY = y = xy[1];
                continue;
            }
            if (kind == PathIterator.SEG_CLOSE) {
                xy[0] = startX;
                xy[1] = startY;
            }
            int end = kind == PathIterator.SEG_CUBICTO ? 6 : kind == PathIterator.SEG_QUADTO ? 4 : 2;
            for (int i = 0; i < end; i += 2) {
                length += Point2D.distance(x, y, xy[i], xy[i + 1]);
                x = xy[i];
                y = xy[i + 1];
            }
        }
        double period = 0;
        for (float part : dash) {
            if (!Float.isFinite(part) || part < 0) return null;
            period += part;
        }
        // 极小的自定义节距会让 BasicStroke 在很短的路径上也生成海量片段。
        return period > 0 && length / period * dash.length <= 2048 ? dash : null;
    }
}

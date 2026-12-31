package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.chart.ChartArea.Axes;
import org.docplum.docx.internal.drawing.chart.ChartData.Series;
import org.docplum.docx.internal.model.Chart;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Model.VectorMark;

import java.awt.geom.Path2D;
import java.awt.geom.QuadCurve2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;

/** 一段连续的折线、散点连线或面积。先按真实值投影，断口两侧各自闭合并裁剪。 */
final class ChartTrace {
    private final Axes axes;
    private final Series series;
    private final ChartData.Ink ink;
    private final boolean filled, smooth, draw;
    private final List<Vertex> points = new ArrayList<>();
    private final List<Vertex> base = new ArrayList<>();
    private boolean outside;

    ChartTrace(Axes axes, Series series, boolean filled, boolean smooth, boolean draw) {
        this.axes = axes;
        this.series = series;
        this.filled = filled;
        this.ink = filled ? series.fill() : series.stroke();
        this.smooth = smooth;
        this.draw = draw && ink.visible() && (filled || series.weight() > 0)
                && axes.area().width() > 0 && axes.area().height() > 0;
    }

    // 轴内仍用图面单精度坐标。轴外点可能远超单精度范围，先在双精度下求交。
    Point add(int index, int key, double value, double previous) {
        var area = axes.area();
        boolean scatter = axes.xs() != null;
        double fx = scatter ? axes.xs().project(series.xs().get(key)) : 0;
        double fy = axes.values().project(value);
        float x = scatter ? area.x(ChartAxis.bounded(fx)) : axes.category(index);
        float y = area.y(ChartAxis.bounded(fy));
        if (!draw) return new Point(x, y);
        double px = inside(fx) ? x : area.left() + area.width() * fx;
        double py = inside(fy) ? y : area.bottom() - area.height() * fy;
        points.add(new Vertex(px, py));
        outside |= !inside(fx) || !inside(fy);
        if (filled) {
            double start = axes.values().project(previous);
            base.add(new Vertex(px, inside(start) ? area.y((float) start) : area.bottom() - area.height() * start));
            outside |= !inside(start);
        }
        // 数据标签与标记仍依附原始数据点，不能改挂到线段与边界的交点。
        return new Point(x, y);
    }

    private static boolean inside(double value) { return value >= 0 && value <= 1; }

    void finish(List<VectorMark> marks) {
        if (points.isEmpty()) return;
        draw(marks);
        points.clear();
        base.clear();
        outside = false;
    }

    private void draw(List<VectorMark> marks) {
        var path = new Path2D.Double();
        var area = axes.area();
        float weight = filled ? 0 : series.weight();
        var band = new ChartArea(area.left() - weight / 2, area.top() - weight / 2,
                area.right() + weight / 2, area.bottom() + weight / 2);
        if (filled) {
            points.addAll(Lists.reversed(base));
            var polygon = outside ? ChartArea.band(points, area.top(), area.bottom()) : points;
            if (polygon.isEmpty()) return;
            var first = Lists.first(polygon);
            path.moveTo(first.x, first.y);
            for (int i = 1; i < polygon.size(); i++) path.lineTo(polygon.get(i).x, polygon.get(i).y);
            path.closePath();
        } else {
            stroke(path, band);
        }
        if (path.getCurrentPoint() == null) return;
        var figure = new Figure(path, filled ? ink.rgb() : "", filled ? "" : ink.rgb(), weight, ink.opacity());
        if (!outside || filled) marks.add(figure);
        else {
            // 由 PDF 和 SVG 在描边时裁剪，避免对相邻笔迹逐一求并集。
            var clip = new Rectangle2D.Float(area.left(), area.top(), area.width(), area.height());
            marks.add(new Chart.ClippedFigure(clip, figure));
        }
    }

    private void stroke(Path2D.Double path, ChartArea band) {
        var area = axes.area();
        var first = Lists.first(points);
        if (!outside) path.moveTo(first.x, first.y);
        for (int i = 1; i < points.size(); i++) {
            var a = points.get(i - 1);
            var b = points.get(i);
            if (!smooth || points.size() < 3) {
                if (outside) a.lineTo(path, b, band);
                else path.lineTo(b.x, b.y);
                continue;
            }
            var prev = i > 1 ? points.get(i - 2) : a;
            var next = i + 1 < points.size() ? points.get(i + 1) : b;
            var u = a.control(prev, b, i == 1 ? 3 : 6);
            var v = b.control(next, a, i == points.size() - 1 ? 3 : 6);
            if (!outside) {
                outside = exceeds(a.x, u.x, v.x, b.x, area.left(), area.right())
                        || exceeds(a.y, u.y, v.y, b.y, area.top(), area.bottom());
            }
            if (outside) curve(path, band, a, u, v, b, 1);
            else path.curveTo(u.x, u.y, v.x, v.y, b.x, b.y);
        }
    }

    // 输出坐标只有单精度。按 de Casteljau 对分控制多边形，只保留可能进入笔宽范围的子弧。
    // 当子弧与绘图区同量级时，交给两个后端原生裁剪，不展平成折线。
    private static void curve(Path2D.Double path, ChartArea band, Vertex a, Vertex u, Vertex v, Vertex b, double span) {
        double left = Math.min(Math.min(a.x, b.x), Math.min(u.x, v.x));
        double right = Math.max(Math.max(a.x, b.x), Math.max(u.x, v.x));
        double top = Math.min(Math.min(a.y, b.y), Math.min(u.y, v.y));
        double bottom = Math.max(Math.max(a.y, b.y), Math.max(u.y, v.y));
        if (right < band.left() || left > band.right() || bottom < band.top() || top > band.bottom()) return;
        if (right - left <= band.width() && bottom - top <= band.height()) {
            a.start(path);
            path.curveTo(u.x, u.y, v.x, v.y, b.x, b.y);
        } else if (span <= Math.ulp(1d)) {
            // 参数间隔已小于双精度在端点的分辨率，直接截取两端之间的笔迹。
            a.lineTo(path, b, band);
        } else {
            var au = a.mid(u);
            var uv = u.mid(v);
            var vb = v.mid(b);
            var p = au.mid(uv);
            var q = uv.mid(vb);
            var mid = p.mid(q);
            curve(path, band, a, au, p, mid, span / 2);
            curve(path, band, mid, q, vb, b, span / 2);
        }
    }

    // 控制点越界时，求三次曲线的一阶导数零点。控制点在框外并不代表曲线越界。
    private static boolean exceeds(double a, double b, double c, double d, double min, double max) {
        if (Math.min(b, c) >= min && Math.max(b, c) <= max) return false;
        double[] roots = { b - a, 2 * (a - 2 * b + c), d - 3 * c + 3 * b - a };
        int count = QuadCurve2D.solveQuadratic(roots);
        for (int i = 0; i < count; i++) {
            double t = roots[i], s = 1 - t;
            if (t <= 0 || t >= 1) continue;
            double v = a * s * s * s + 3 * b * s * s * t + 3 * c * s * t * t + d * t * t * t;
            if (v < min || v > max) return true;
        }
        return false;
    }

    private record Vertex(double x, double y) implements ChartArea.Vertex<Vertex> {
        private Vertex {
            x = Numbers.clamp(x, -Double.MAX_VALUE, Double.MAX_VALUE);
            y = Numbers.clamp(y, -Double.MAX_VALUE, Double.MAX_VALUE);
        }

        @Override public double value() { return y; }
        @Override public Vertex at(Vertex end, double level) {
            return new Vertex(interpolate(y, end.y, level, x, end.x), level);
        }

        Vertex mid(Vertex b) { return new Vertex(x / 2 + b.x / 2, y / 2 + b.y / 2); }

        void start(Path2D.Double path) {
            var p = path.getCurrentPoint();
            if (p == null || p.getX() != x || p.getY() != y) path.moveTo(x, y);
        }

        void lineTo(Path2D.Double path, Vertex b, ChartArea band) {
            var from = clip(b, band);
            var to = b.clip(this, band);
            if (from == null || to == null) return;
            from.start(path);
            path.lineTo(to.x, to.y);
        }

        Vertex control(Vertex prev, Vertex next, float d) {
            return new Vertex(control(x, prev.x, next.x, d), control(y, prev.y, next.y, d));
        }

        private static double control(double p, double a, double b, float d) {
            float v = (float) p + ((float) b - (float) a) / d;
            return Float.isFinite(v) ? v : p + b / d - a / d;
        }

        Vertex clip(Vertex b, ChartArea rect) {
            double u = Numbers.clamp(x, rect.left(), rect.right());
            double v = Numbers.clamp(y, rect.top(), rect.bottom());
            if (u == x && v == y) return this;
            if (u != x && (x < u ? b.x >= u : b.x <= u)) {
                double z = interpolate(x, b.x, u, y, b.y);
                if (z >= rect.top() && z <= rect.bottom()) return new Vertex(u, z);
            }
            if (v != y && (y < v ? b.y >= v : b.y <= v)) {
                double z = interpolate(y, b.y, v, x, b.x);
                if (z >= rect.left() && z <= rect.right()) return new Vertex(z, v);
            }
            return null;
        }

        // 先除以较大的距离，避免两端异号时求差溢出。
        private static double interpolate(double a, double b, double limit, double start, double end) {
            double da = Math.abs(limit - a), db = Math.abs(limit - b);
            double ratio = Math.min(da, db) / Math.max(da, db);
            double near = 1 / (1 + ratio), far = ratio * near;
            return da < db ? near * start + far * end : far * start + near * end;
        }
    }
}

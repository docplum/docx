package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.chart.ChartData.BarPaint;
import org.docplum.docx.internal.drawing.chart.ChartData.Ink;
import org.docplum.docx.internal.drawing.chart.ChartData.Pen;
import org.docplum.docx.internal.model.Model;

import org.w3c.dom.Element;

import java.awt.Shape;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.model.Chart.Align.END;
import static org.docplum.docx.internal.model.Chart.Align.MIDDLE;
import static org.docplum.docx.internal.model.Chart.Align.START;
import static org.docplum.docx.internal.ooxml.Xml.*;

/** 旧式 DrawingML 图表的三维投影。使用图表内的系列缓存，不读嵌入或外部工作簿。 */
final class Chart3D {
    private final ChartPlot plot;
    private final ChartData data;
    private final double sinX, cosX, sinY, cosY, depth, perspective;
    private final String ink;
    private final boolean rectangular;
    private final double heightScale;

    // 值轴长度仍由 ChartPlot 分配。截锥在同一方向上以实际最高的数据点为尖端。
    private enum BarShape {
        BOX, CYLINDER, CONE, CONE_MAX, PYRAMID, PYRAMID_MAX;

        static BarShape read(Element owner, BarShape fallback) {
            return switch (val(child(owner, "shape"))) {
                case "box" -> BOX;
                case "cylinder" -> CYLINDER;
                case "cone" -> CONE;
                case "coneToMax" -> CONE_MAX;
                case "pyramid" -> PYRAMID;
                case "pyramidToMax" -> PYRAMID_MAX;
                default -> fallback;
            };
        }
    }

    Chart3D(ChartPlot plot, String ink) {
        this.plot = plot;
        this.data = plot.data;
        this.ink = ink;
        Element view = child(data.chart, "view3D");
        boolean pie = data.kind.equals("pie3DChart");
        double x = Math.toRadians(Numbers.clamp(number(val(child(view, "rotX")), pie ? 30 : 15), -90, 90));
        double y = Math.toRadians(number(val(child(view, "rotY")), pie ? 0 : 20) % 360);
        sinX = Math.sin(x);
        cosX = Math.cos(x);
        sinY = Math.sin(y);
        cosY = Math.cos(y);
        depth = Numbers.clamp(number(val(child(view, "depthPercent")), 100), 20, 2000) / 100d;
        int fov = Numbers.clamp(number(val(child(view, "perspective")), 30), 0, 240);
        rectangular = on(child(view, "rAngAx"));
        perspective = rectangular ? 0 : Math.min(1, Math.tan(Math.toRadians(fov / 4d)));
        heightScale = Numbers.clamp(number(val(child(view, "hPercent")), 42), 5, 500) / 100d;
    }

    private double barDepth(float thickness) {
        return Math.min(thickness * depth, .12 * Math.min(plot.width, plot.height));
    }

    private double gapDepth() {
        return Numbers.clamp(number(val(child(data.seriesGroup, "gapDepth")), 150), 0, 500) / 100d;
    }

    // 同一层上的柱体具有相同的投影方向。堆积锥体逐段收窄，正负两侧分别累计。
    final class Columns {
        private final List<BarShape> shapes;
        private final double[] positive, negative;
        private double max, min, thickness;
        private double shiftX, shiftY;

        Columns(List<BarShape> shapes, boolean stacked, double[] totals) {
            this.shapes = shapes;
            positive = stacked ? new double[plot.keys.size()] : null;
            negative = stacked ? new double[plot.keys.size()] : null;
            for (var series : data.series) {
                for (var entry : series.values().entrySet()) {
                    double value = entry.getValue();
                    if (stacked) {
                        int i = plot.column(entry.getKey());
                        if (totals != null && totals[i] != 0) value /= totals[i];
                        value = value < 0 ? (negative[i] += value) : (positive[i] += value);
                    }
                    max = Math.max(max, value);
                    min = Math.min(min, value);
                }
            }
        }

        // 网格、立柱轴心和外置标签消费同一个簇的最终投影。曲面围绕柱心绘制。
        void fit(Depth cluster, float bar) {
            thickness = bar * depth;
            shiftX = cluster.dx() / 2;
            shiftY = -cluster.dy() / 2;
        }

        ChartArea fit(ChartArea area, float bar, boolean horizontal) {
            double w = area.width(), h = area.height();
            if (w <= 0 || h <= 0) return area;
            // 类别轴缩短后柱宽也随之缩小。解出包含前后间隙的投影深度，一次预留空间。
            double ratio = bar * depth * (1 + gapDepth());
            double extent = ratio / (1 + ratio * (horizontal ? Math.abs(sinX) / h : Math.abs(sinY) / w));
            extent = Math.min(extent, Math.min(w, h) * .4);
            thickness = extent / (1 + gapDepth());
            shiftX = sinY * extent / 2;
            shiftY = -sinX * extent / 2;
            return new ChartArea(area.left() - (float) Math.min(0, 2 * shiftX),
                    area.top() - (float) Math.min(0, 2 * shiftY),
                    area.right() - (float) Math.max(0, 2 * shiftX),
                    area.bottom() - (float) Math.max(0, 2 * shiftY));
        }

        private double peak(BarShape kind, int i, double value) {
            return switch (kind) {
                case CONE_MAX, PYRAMID_MAX -> value < 0 ? min : max;
                case CONE, PYRAMID -> positive == null ? value : value < 0 ? negative[i] : positive[i];
                default -> 0;
            };
        }

        void bar(int series, int index, double base, double value, float a, float b, float p, float width,
                 boolean horizontal, BarPaint paint) {
            BarShape kind = shapes.get(series);
            double d = thickness > 0 ? thickness : barDepth(width);
            double dx = d * sinY / 2, dy = -d * sinX / 2;
            double cx = (thickness > 0 ? shiftX : dx) + (horizontal ? 0 : p + width / 2);
            double cy = (thickness > 0 ? shiftY : dy) + (horizontal ? p + width / 2 : 0);
            double along = horizontal ? dx : dy;
            mesh(kind, width, peak(kind, index, value), base, value, horizontal ? a - b : b - a,
                    along * (b - a) >= 0, paint, (u, v, end) -> {
                        double level = end ? b : a;
                        return new Screen(cx + v * dx + (horizontal ? level : u * width / 2),
                                cy + v * dy + (horizontal ? u * width / 2 : level));
                    });
        }

        void layer(float width, int series, int index, double x, double z, double half, double dz, double y, BarPaint paint) {
            BarShape kind = shapes.get(series);
            double towards = range.reverse() ? -y : y;
            mesh(kind, width * 2 * half, peak(kind, index, y), 0, y, -towards,
                    sinX * towards >= 0, paint, (u, v, end) ->
                            project(new Vertex(x + u * half, z + v * dz, end ? y : 0)));
        }

        float dx() { return (float) shiftX; }
        float dy() { return (float) shiftY; }
    }

    private interface Section {
        Screen point(double u, double v, boolean end);
    }

    // 同一立体的相邻面共用棱。先分别着色，最后只提交一条描边路径，
    // 否则半透明画笔落在同一条棱上两次，会比外轮廓更深。
    private final class Faces {
        final Pen pen;
        final Path2D outline;

        Faces(Pen pen) {
            this.pen = pen;
            outline = pen.visible() ? new Path2D.Double() : null;
        }

        void paint(Shape face, Ink color, float seam) {
            if (outline != null) {
                outline.append(face, false);
                plot.shape(face, color, Ink.NONE, 0);
            } else plot.shape(face, color, color, seam);
        }

        void finish() {
            if (outline != null && outline.getCurrentPoint() != null) {
                plot.shape(outline, Ink.NONE, pen.ink(), pen.weight());
            }
        }
    }

    // 以柱宽确定圆面的采样密度。棱锥和同组的方柱保留四个平面。
    private void mesh(BarShape kind, double width, double peak, double base, double value,
                      double winding, boolean end, BarPaint paint, Section view) {
        var fill = paint.fill();
        var edge = paint.pen();
        if (width <= 0 || !fill.visible() && !edge.visible()) return;
        double r0 = peak == 0 ? 1 : Numbers.clamp(1 - base / peak, 0, 1);
        double r1 = peak == 0 ? 1 : Numbers.clamp(1 - (base + value) / peak, 0, 1);
        boolean round = kind == BarShape.CYLINDER || kind == BarShape.CONE || kind == BarShape.CONE_MAX;
        int count = round ? 4 * Numbers.clamp((int) Math.round(width / 6), 2, 6) : 4;
        var cap = new Path2D.Double();
        var faces = new Faces(edge);
        var rim = round ? faces.outline : null;
        boolean firstVisible = false, previousVisible = false;
        Screen last0 = null, last1 = null;
        for (int k = 0; k <= count; k++) {
            double angle = k * (2 * Math.PI) / count;
            double u = round ? Math.cos(angle) : k == 1 || k == 2 ? -1 : 1;
            double v = round ? Math.sin(angle) : k == 2 || k == 3 ? -1 : 1;
            Screen x = view.point(r0 * u, r0 * v, false);
            Screen y = view.point(r1 * u, r1 * v, true);
            var tip = end ? y : x;
            if (k == 0) cap.moveTo(tip.x, tip.y);
            else {
                cap.lineTo(tip.x, tip.y);
                // 两条对角线的叉积给出投影方向。跳过背面，避免负值或反转轴遮住前景。
                double area = (y.x - last0.x) * (last1.y - x.y) - (y.y - last0.y) * (last1.x - x.x);
                boolean visible = area * winding > 0;
                if (rim != null) {
                    // 反色的圆柱靠两条外缘与白纸区分。只描可见面的外边，不描相邻切片的接缝。
                    if (visible) segment(rim, end ? last0 : last1, end ? x : y);
                    if (k == 1) firstVisible = visible;
                    else if (visible != previousVisible) segment(rim, last0, last1);
                    if (k == count && visible != firstVisible) segment(rim, x, y);
                    previousVisible = visible;
                }
                if (visible) {
                    var side = new Path2D.Double();
                    side.moveTo(last0.x, last0.y);
                    side.lineTo(x.x, x.y);
                    side.lineTo(y.x, y.y);
                    side.lineTo(last1.x, last1.y);
                    side.closePath();
                    double shade = round ? -.52 * (1 + Math.sin(angle - Math.PI / count)) : k == 3 ? 0 : -.54;
                    var color = fill.shade(Math.max(-.65, shade));
                    if (round) plot.shape(side, color, color, .14f);
                    else faces.paint(side, color, .14f);
                }
            }
            last0 = x;
            last1 = y;
        }
        cap.closePath();
        if ((end ? r1 : r0) > 0) faces.paint(cap, fill.shade(-.38), 0);
        faces.finish();
    }

    private static void segment(Path2D path, Screen a, Screen b) {
        path.moveTo(a.x, a.y);
        path.lineTo(b.x, b.y);
    }

    Columns columns(boolean stacked, double[] totals) {
        var group = BarShape.read(data.seriesGroup, BarShape.BOX);
        var shapes = data.series.stream().map(s -> BarShape.read(s.spec(), group)).toList();
        return shapes.stream().allMatch(s -> s == BarShape.BOX) ? null : new Columns(shapes, stacked, totals);
    }

    // 直角坐标的簇状立柱共用一个前平面。柱宽取决于前轴，纵深又随柱宽变化；
    // 先在单位宽度上算比例，表头分行、坐标轴和柱面才会使用相同的几何。
    Cluster cluster(CategoryAxis axis, float barRatio, Rectangle2D.Float inner) {
        if (axis.horizontal || axis.reverse || plot.rightAxis || !axis.between) return null;
        if (!rectangular || sinX < 0 || sinY < 0 || cosY < 0
                || !"clustered".equals(val(child(data.seriesGroup, "grouping")))
                || child(child(data.chart, "view3D"), "hPercent") != null) return null;
        if (data.yDomain.log() || reversed(data.yAxis)
                || axis.crossing != 0 || child(data.yAxis, "crossesAt") != null
                || child(child(child(data.chart, "floor"), "spPr"), "solidFill") != null) return null;
        var values = data.series.stream().flatMapToDouble(s -> s.values().values().stream()
                .mapToDouble(Double::doubleValue)).summaryStatistics();
        if (values.getMin() < 0 || !(values.getMax() > 0)) return null;
        return new Cluster(barRatio, inner, values.getMin(), values.getMax());
    }

    final class Cluster {
        private final Rectangle2D.Float inner;
        private final double run, rise, gap, min, max;

        Cluster(float barRatio, Rectangle2D.Float inner, double min, double max) {
            this.inner = inner;
            this.min = min;
            this.max = max;
            double spacing = gapDepth();
            gap = spacing / (1 + spacing);
            run = barRatio * depth * (1 + spacing) * sinY;
            rise = barRatio * depth * (1 + spacing) * sinX;
        }

        ChartAxis axis(float availableHeight) {
            // 与曲面共用约 1.5em 一段的容量估计。手动 inner 包含纵深，取前轴净高。
            double height = inner == null ? availableHeight
                    : frontWidth(inner.width, inner.height) * inner.height / inner.width;
            int capacity = Numbers.clamp((int) (height / (1.5 * plot.size)), 2, 10);
            return ChartAxis.scale(data.yAxis, min, max, false, 0, data.display, data.yDomain, capacity);
        }

        boolean fixed() { return inner != null; }

        private float frontWidth(float available, float availableHeight) {
            double w = inner == null ? available : inner.width;
            double h = inner == null ? availableHeight : inner.height;
            if (w <= 0 || h <= 0) return 0;
            // 与曲面相同，两个方向共同约束取景比例，留出约 3% 的边缘。
            return (float) (Math.min(w / (1 + run), h / (h / w + rise)) / 1.03);
        }

        // 先定投影后的轴长。列标题试排和最终定位使用同一个结果。
        float frontWidth(float available, float height, float minLeft) {
            return Math.min(frontWidth(available, height), (float) ((plot.width - minLeft) / (1 + run)));
        }

        Plane fit(ChartArea area, float width, float minLeft) {
            float available = area.width(), height = area.height();
            float w = inner == null ? available : inner.width, h = inner == null ? height : inner.height;
            float left = inner == null ? area.left() : inner.x, top = inner == null ? area.top() : inner.y;
            if (width <= 0 || w <= 0 || h <= 0 || height <= 0) return new Plane(area, new Depth(0, 0, gap), null);
            float boxWidth = (float) (width * (1 + run));
            float boxHeight = (float) (width * (h / w + rise));
            float x = Math.max(minLeft, left + (w - boxWidth) / 2);
            float y = Math.max(area.top(), top + (h - boxHeight) / 2);
            float bottom = Math.min(area.bottom(), y + boxHeight);
            top = Math.max(area.top(), bottom - boxHeight);
            float dx = (float) (width * run);
            float dy = (float) Math.min(width * rise, (bottom - top) * .4);
            return new Plane(new ChartArea(x, top + dy, x + width, bottom), new Depth(dx, dy, gap), null);
        }
    }

    record Depth(float dx, float dy, double gap) {
        float insetX() { return (float) (dx * gap / 2); }
        float insetY() { return (float) (dy * gap / 2); }
        float faceX() { return (float) (dx * (1 - gap)); }
        float faceY() { return (float) (dy * (1 - gap)); }
    }

    // 只有簇状投影会令数据表和背景跟随前轴。地板或独立柱体的纵深只缩小坐标轴。
    record Plane(ChartArea axes, Depth cluster, Model.Figure floor) {
        Plane(ChartArea area) { this(area, null, null); }
    }

    Plane columnPlane(ChartArea area, float bar, boolean horizontal, Columns volumes, boolean table) {
        var floor = horizontal ? null : columnFloor(area, bar);
        if (floor != null) return floor;
        return new Plane(volumes == null || table ? area : volumes.fit(area, bar, horizontal));
    }

    // 单排柱体前后各留一半 gapDepth。地板和柱顶使用同一投影，先从纵轴扣除纵深占用。
    private Plane columnFloor(ChartArea area, float bar) {
        var props = child(child(data.chart, "floor"), "spPr");
        var fill = child(props, "solidFill");
        if (fill == null || sinX <= 0 || child(props, "noFill") != null) return null;
        var color = data.ink(fill, Ink.NONE);
        if (!color.visible()) return null;
        double depth = barDepth(bar), inset = depth * gapDepth() / 2;
        double span = depth + 2 * inset;
        if (span * sinX >= area.height()) return null;
        double x = area.left() - inset * sinY;
        var path = face(x, area.bottom(), area.right() - inset * sinY, area.bottom(), span * sinY, -span * sinX);
        var axes = new ChartArea(area.left(), area.top() + (float) ((depth + inset) * sinX),
                area.right(), area.bottom() - (float) (inset * sinX));
        return new Plane(axes, null, new Model.Figure(path, color.rgb(), "", 0, color.opacity()));
    }

    void box(float x, float y, float w, float h, float thickness, BarPaint paint, Depth cluster) {
        var color = paint.fill();
        var edge = paint.pen();
        if (w < 0 || h < 0 || thickness <= 0 || !color.visible() && !edge.visible() && paint.image() == null) return;
        double d = cluster == null ? barDepth(thickness) : 0;
        double dx = cluster == null ? d * sinY : cluster.faceX();
        double dy = cluster == null ? -d * sinX : -cluster.faceY();
        double edgeX = dx < 0 ? x : x + w, edgeY = dy < 0 ? y : y + h;
        // 零值柱也有深度，仍能看到端面，空值则不会调用 box。
        var faces = new Faces(edge);
        if (h > 0) faces.paint(face(edgeX, y, edgeX, y + h, dx, dy), color.shade(-.58), 0);
        if (w > 0) faces.paint(face(x, edgeY, x + w, edgeY, dx, dy), color.shade(-.38), 0);
        if (w > 0 && h > 0) {
            var front = new Rectangle2D.Float(x, y, w, h);
            plot.pointShape(front, paint.image(), color, Ink.NONE, 0);
            if (faces.outline != null) faces.outline.append(front, false);
        }
        faces.finish();
    }

    private static Path2D face(double x1, double y1, double x2, double y2, double dx, double dy) {
        var path = new Path2D.Double();
        path.moveTo(x1, y1);
        path.lineTo(x1 + dx, y1 + dy);
        path.lineTo(x2 + dx, y2 + dy);
        path.lineTo(x2, y2);
        path.closePath();
        return path;
    }

    float labelShift(float bar) {
        double thickness = barDepth(bar);
        return (float) (thickness * cosX * Math.abs(sinX));
    }

    double rotation() { return Math.atan2(sinY, cosY); }

    // 将圆饼的顶面、底面和标签放在同一台相机下。透视投影后，扇区相交点偏离椭圆中心。
    // 三维饼图没有系列纵深轴；Word 在 depthPercent 为 40、100、150 和 250 时厚度相同。
    private static final double PIE_HEIGHT = .25;
    private double pieLens, pieOrigin, pieScaleX;

    private double pieY(double z, double h) {
        double tilt = Math.abs(sinX);
        return -(tilt * z + cosX * h) / (1 + pieLens * (z * cosX - h * tilt));
    }

    double pieRadius(double w, double h) {
        double tilt = Math.abs(sinX);
        double lens = 2 * perspective / (1 + perspective * perspective);
        pieLens = Math.min(Math.min(.8, lens * cosX), tilt / PIE_HEIGHT);
        double back = pieY(1, PIE_HEIGHT), front = pieY(-1, 0);
        pieOrigin = (back + front) / 2;
        double a = 1 - pieLens * tilt * PIE_HEIGHT, b = pieLens * cosX;
        pieScaleX = 1 / Math.sqrt(a * a - b * b);
        return Math.min(w / (2 * pieScaleX), h / (front - back));
    }

    float pieHalfWidth(float radius) { return (float) (radius * pieScaleX); }

    private Screen piePoint(double angle, double radial, double height) {
        double z = radial * Math.cos(angle);
        double d = 1 + pieLens * (z * cosX - height * Math.abs(sinX));
        return new Screen(radial * Math.sin(angle) / d, pieY(z, height) - pieOrigin);
    }

    Model.Point pieCaption(double cx, double cy, double r, double angle, double radial) {
        return pieScreen(cx, cy, r, piePoint(angle, radial, PIE_HEIGHT));
    }

    // 前半圆从侧壁下沿引出引导线，后半圆从顶面引出。文字与轮廓共用同一台相机。
    Model.Point pieBoundary(double cx, double cy, double r, double angle, Model.Point top) {
        return Math.cos(angle) < 0 ? pieScreen(cx, cy, r, piePoint(angle, 1, 0)) : top;
    }

    private static Model.Point pieScreen(double cx, double cy, double r, Screen p) {
        return new Model.Point((float) (cx + r * p.x), (float) (cy + r * p.y));
    }

    void slice(double x, double y, double r, double start, double span, Ink fill, int key) {
        // 侧壁的明暗随外法线变化。分段只决定弧线精度，与数据点数量无关。
        int steps = Math.max(1, (int) Math.ceil(span * 24));
        var face = new Path2D.Double();
        face.moveTo(x, y + r * (pieY(0, PIE_HEIGHT) - pieOrigin));
        Screen a = null, b = null;
        for (int i = 0; i <= steps; i++) {
            double angle = start + span * i / steps;
            var edge = piePoint(angle, 1, PIE_HEIGHT);
            var base = piePoint(angle, 1, 0);
            face.lineTo(x + r * edge.x, y + r * edge.y);
            if (i > 0 && cosX > 1e-7 && edge.x < a.x) {
                var wall = new Path2D.Double();
                wall.moveTo(x + r * a.x, y + r * a.y);
                wall.lineTo(x + r * b.x, y + r * b.y);
                wall.lineTo(x + r * base.x, y + r * base.y);
                wall.lineTo(x + r * edge.x, y + r * edge.y);
                wall.closePath();
                var shadow = fill.shade(-.72 - .14 * Math.sin(angle));
                plot.shape(wall, shadow, shadow, .35f);
            }
            a = edge;
            b = base;
        }
        face.closePath();
        var stroke = Lists.first(data.series).point(key).pen();
        // 顶面线宽随投影半径和图表短边的比例变化，侧壁的光照另绘。
        float scale = (float) Math.min(1, r / (2 * Math.min(plot.width, plot.height)));
        plot.shape(face, fill, stroke.ink(), stroke.weight() * scale);
    }

    // 三维曲面按数值轴的主刻度分带，图例也使用这些区间，而不是系列名。
    private ChartAxis range;
    private final List<Ink> bands = new ArrayList<>();

    private ChartAxis fitRange(ChartAxis axis) {
        var scaling = child(data.yAxis, "scaling");
        if (!axis.domain().log() && child(scaling, "max") == null && axis.intervals() > 1) {
            double top = data.series.stream().flatMap(s -> s.values().values().stream())
                    .mapToDouble(Double::doubleValue).max().orElse(axis.high());
            double limit = axis.tick(axis.intervals() - 1);
            if (top == limit && child(data.yAxis, "majorUnit") == null) {
                axis = axis.linearGrid(limit, axis.step());
            }
        }
        return axis;
    }

    void bands(ChartAxis axis) {
        axis = fitRange(axis);
        range = axis;
        int count = axis.bands();
        for (int i = 0; i < count; i++) bands.add(new Ink(data.palette(i, count)));
        for (var fmt : children(child(data.seriesGroup, "bandFmts"))) {
            int i = number(val(child(fmt, "idx")), -1);
            if (i < 0 || i >= count) continue;
            var props = child(fmt, "spPr");
            var stops = children(child(child(props, "gradFill"), "gsLst"));
            var source = stops.isEmpty() ? child(props, "solidFill") : stops.get(stops.size() / 2);
            bands.set(i, data.ink(source, bands.get(i)));
        }
    }

    void legend(List<ChartLegend> entries) {
        for (int i = 0; i < bands.size(); i++) {
            var name = range.label(range.tick(i)) + "-" + range.label(Math.min(range.high(), range.tick(i + 1)));
            entries.add(new ChartLegend(i, name, bands.get(i), null));
        }
    }

    private record Vertex(double x, double z, double value) implements ChartArea.Vertex<Vertex> {
        @Override public Vertex at(Vertex end, double level) {
            double f = (level - value) / (end.value - value);
            return new Vertex(x + (end.x - x) * f, z + (end.z - z) * f, level);
        }
    }
    private record Screen(double x, double y) {}
    private double distanceScale;
    private double distance(double x, double z) {
        return cosY * (z - .5) * distanceScale - sinY * (x - .5);
    }

    private double left, top, sx, sy;
    private Screen camera(double x, double z, double value) {
        double level = (range.fraction(value) - .5) * heightScale;
        if (rectangular) {
            double offset = (z - .5) * distanceScale;
            return new Screen(x - .5 + sinY * offset, -level - sinX * offset);
        }
        double d = distance(x, z);
        double div = Math.max(.05, 1 + perspective * (d * cosX + level * sinX) / Math.max(1, distanceScale));
        return new Screen((cosY * (x - .5) + sinY * (z - .5) * distanceScale) / div,
                (-sinX * d - cosX * level) / div);
    }

    private record View(double x, double y, double z) {}
    private double surfaceHeight, lens, shiftX, shiftY;

    // 曲面、底轴、墙面网格共用相机。仰角为正时，高处离观察者更近。
    private View surfaceView(double x, double z, double level) {
        double offset = (z - .5) * distanceScale;
        if (rectangular) return new View(x - .5 + sinY * offset, -level - sinX * offset, 0);
        double d = distance(x, z);
        return new View(cosY * (x - .5) + sinY * offset, -sinX * d - cosX * level, cosX * d - sinX * level);
    }

    private Screen project(Vertex v) {
        if (plot.surface) {
            var p = surfaceView(v.x, v.z, (range.fraction(v.value) - .5) * surfaceHeight);
            double scale = sx / (1 + lens * p.z * sx);
            return new Screen(left + (p.x + shiftX) * scale, top + (p.y + shiftY) * scale);
        }
        var p = camera(v.x, v.z, v.value);
        return new Screen(left + p.x * sx, top + p.y * sy);
    }

    private void fitLayers(ChartArea area) {
        double minX = Double.POSITIVE_INFINITY, minY = minX, maxX = -minX, maxY = -minY;
        // 以完整的坐标轴框来适配投影，不让个别离群值改变两轴比例。
        for (int i = 0; i < 8; i++) {
            var p = camera(i & 1, (i >> 1) & 1, i < 4 ? range.low() : range.high());
            minX = Math.min(minX, p.x);
            maxX = Math.max(maxX, p.x);
            minY = Math.min(minY, p.y);
            maxY = Math.max(maxY, p.y);
        }
        float w = area.width(), h = area.height();
        sx = w * .96 / (maxX - minX);
        sy = h * .96 / (maxY - minY);
        left = area.left() + w * .02 - minX * sx;
        top = area.top() - minY * sy;
    }

    int surfaceCapacity(ChartAxis axis, float reserve) {
        if (plot.bottom - plot.top <= reserve) return 1;
        range = fitRange(axis);
        fitSurface(child(data.plot, "serAx"), reserve);
        var a = valuePoint(range.low());
        var b = valuePoint(range.high());
        return Math.max(1, (int) (Math.abs(b.y - a.y) / (1.5 * plot.size)));
    }

    private void fitSurface(Element seriesAxis, float reserve) {
        float size = plot.size;
        double w = plot.right - plot.left, h = plot.bottom - plot.top - reserve;
        double values = 0, names = 0;
        if (ChartPlot.labels(data.yAxis)) {
            for (int i = 0; i <= range.intervals(); i++) {
                values = Math.max(values, plot.measure(range.label(range.tick(i)), size));
            }
            values += .45 * size;
        }
        if (ChartPlot.labels(seriesAxis)) {
            for (var s : data.series) names = Math.max(names, plot.measure(s.name(), size));
            names += .125 * size;
        }
        // 旋转后分类轴和系列轴可以互换位置，也可以同时落在底边。
        // 先按整个框确认朝向，再给同侧的标签留一份足够大的空间。
        fitView(w, h, 0);
        boolean bottomSeries = labelsBelow(true), bottomCategory = labelsBelow(false);
        // 当视角把数值轴转到对侧时，优先利用透视投影留下的空白。
        if (valueRight() != plot.rightAxis && values > 0) {
            var a = valuePoint(range.low());
            var b = valuePoint(range.high());
            double free = valueRight() ? plot.right - Math.max(a.x, b.x) : Math.min(a.x, b.x) - plot.left;
            values = Numbers.clamp(values + .55 * size - free, 0, values);
        }
        double l = valueRight() ? 0 : values, r = valueRight() ? values : 0;
        if (bottomCategory && ChartPlot.labels(data.xAxis)) {
            double half = Math.max(plot.measure(data.categories.get(Lists.first(plot.keys)), size),
                    plot.measure(data.categories.get(Lists.last(plot.keys)), size)) / 2;
            l = Math.max(l, half);
            r = Math.max(r, half);
        }
        if (!bottomSeries || !bottomCategory) {
            boolean series = !bottomSeries;
            boolean right = (floorPoint(series, 0).x + floorPoint(series, 1).x) / 2 >= left;
            if (!series) {
                names = 0;
                if (ChartPlot.labels(data.xAxis)) {
                    for (var s : data.categories.values()) names = Math.max(names, plot.measure(s, size));
                    names += .55 * size;
                }
            }
            if (right) r = Math.max(r, names);
            else l = Math.max(l, names);
        }
        if (bottomCategory && ChartPlot.labels(data.xAxis) || bottomSeries && ChartPlot.labels(seriesAxis)) {
            h -= Math.min(h / 3, 1.36 * size);
        }
        l = Math.min(l, w / 3);
        r = Math.min(r, w / 3);
        fitView(w - l - r, h, l);
    }

    private void fitView(double w, double h, double margin) {
        int n = plot.keys.size(), m = data.series.size();
        left = plot.left + margin + w / 2;
        top = plot.top + h / 2;
        // 纵深按行列比，高度按两个方向的平均间隔数。hPercent 省略时由可用高宽比决定。
        distanceScale = depth * m / n;
        double ratio = child(child(data.chart, "view3D"), "hPercent") == null ? h / w : heightScale;
        surfaceHeight = ratio * ((n - 1d) + (m - 1d)) / (2d * n);
        lens = 2 * perspective / h;
        double minX = Double.POSITIVE_INFINITY, minY = minX, maxX = -minX, maxY = -minY;
        // 从八个角在透视除法后的边界约束求平移和统一比例，保留 Word 试件中约 3% 的取景余量。
        for (int i = 0; i < 8; i++) {
            var p = surfaceView(i & 1, (i >> 1) & 1, i < 4 ? -.5 * surfaceHeight : .5 * surfaceHeight);
            double t = lens * p.z / 2;
            minX = Math.min(minX, p.x + t * w);
            maxX = Math.max(maxX, p.x - t * w);
            minY = Math.min(minY, p.y + t * h);
            maxY = Math.max(maxY, p.y - t * h);
        }
        sx = Math.min(w / (maxX - minX), h / (maxY - minY)) / 1.03;
        shiftX = -(minX + maxX) / 2;
        shiftY = -(minY + maxY) / 2;
    }

    private Path2D polygon(List<Vertex> points) {
        var path = new Path2D.Double();
        for (var v : points) {
            var p = project(v);
            if (path.getCurrentPoint() == null) path.moveTo(p.x, p.y);
            else path.lineTo(p.x, p.y);
        }
        path.closePath();
        return path;
    }

    // 先在未投影空间按三角面的法向估算光照，再将一个面裁成若干等值色带，保留色带界线。
    private void surfaceFace(Vertex p, Vertex q, Vertex r) {
        double dx1 = (q.x - p.x), dz1 = (q.z - p.z) * distanceScale;
        double dx2 = (r.x - p.x), dz2 = (r.z - p.z) * distanceScale;
        double h = range.fraction(p.value);
        double dy = (range.fraction(q.value) - h) * surfaceHeight;
        double dz = (range.fraction(r.value) - h) * surfaceHeight;
        double determinant = dx1 * dz2 - dz1 * dx2;
        double nx = (dz1 * dz - dz2 * dy) / determinant, nz = (dx2 * dy - dx1 * dz) / determinant;
        double diffuse = (.6 + .78 * nx - .18 * nz) / Math.sqrt(1 + nx * nx + nz * nz);
        double light = Numbers.clamp(diffuse - .6, -.7, .06);
        var points = List.of(p, q, r);
        double lo = Math.min(p.value, Math.min(q.value, r.value));
        double hi = Math.max(p.value, Math.max(q.value, r.value));
        for (int i = 0; i < bands.size(); i++) {
            double a = range.tick(i), b = Math.min(range.high(), range.tick(i + 1));
            // 斜面只接触区间端点时没有面积。平面仍归入上界等于其高度的色带。
            if (hi == lo) {
                if (lo < a || lo > b || lo == a && i > 0) continue;
            } else if (hi <= a || lo >= b) continue;
            var piece = ChartArea.band(points, a, b);
            if (piece.size() < 3) continue;
            // 给相邻色带的共边留出抗锯齿覆盖，避免在深底上出现三角形的白缝。
            var fill = light == 0 ? bands.get(i) : bands.get(i).shade(light);
            plot.shape(polygon(piece), fill, fill, .32f);
        }
    }

    private void line(Vertex a, Vertex b, Ink color) {
        var p = project(a);
        var q = project(b);
        plot.line((float) p.x, (float) p.y, (float) q.x, (float) q.y, color, .55f);
    }

    private static boolean reversed(Element axis) {
        return val(child(child(axis, "scaling"), "orientation")).equals("maxMin");
    }

    // 三维标准分组沿纵深排系列；堆积图共享纵深，按分类累加。缓存中缺失的值不能左移后续点。
    void layers(ChartArea.Axes axes, boolean stacked, boolean percent, Ink grid) {
        var axis = axes.values();
        var categories = axes.categories();
        int n = plot.keys.size(), m = data.series.size();
        range = stacked ? axis : fitRange(axis);
        if (percent && child(data.yAxis, "majorUnit") == null && range.step() == .2) {
            range = range.linearGrid(range.high(), .1);
        }
        boolean bars = data.kind.equals("bar3DChart"), area = data.kind.equals("area3DChart");
        var serAx = child(data.plot, "serAx");
        int layers = stacked ? 1 : m;
        distanceScale = depth * layers / n;
        fitLayers(axes.area());
        axes(grid);
        double dz = .5 / layers / (1 + gapDepth());
        double half = .5 / n / (1 + plot.gapWidth / 100d);
        double front = cosY < 0 ? 1 : 0, floor = range.reverse() ? range.high() : range.low();
        boolean reverse = categories.reverse, reverseSeries = reversed(serAx);
        if (categories.visible && child(data.plot, "dTable") == null) {
            for (int i = 0; i < n; i++) {
                double x = categories.columnCenter(i) / n;
                var q = project(new Vertex(x, front, floor));
                plot.label(data.categories.get(plot.keys.get(i)), (float) q.x, (float) q.y + 1.5f * plot.size,
                        plot.size, ink, MIDDLE, 0, axes.slot());
            }
        }
        double[] totals = percent ? plot.totals() : null;
        var volumes = bars ? columns(stacked, totals) : null;
        double[] sums = new double[n];
        // Word 对三维面积图补零，对三维折线图的 span 保留断口。
        boolean fillZero = !bars && "zero".equals(val(child(data.chart, "dispBlanksAs")));
        boolean zero = axis.domain().accepts(0) && (area || fillZero);
        for (int layer = 0; layer < m; layer++) {
            int j = stacked || (cosY < 0) != reverseSeries ? layer : m - 1 - layer;
            var series = data.series.get(j);
            double z = stacked ? .5 : ((reverseSeries ? m - 1 - j : j) + .5) / m;
            if (ChartPlot.labels(serAx) && !stacked) {
                var p = project(new Vertex(sinY < 0 ? 0 : 1, z, floor));
                plot.label(series.name(), (float) p.x + plot.size, (float) p.y + .3f * plot.size,
                        plot.size, ink, START, 0, 0);
            }
            double near = z + (cosY < 0 ? dz : -dz), far = 2 * z - near;
            int last = -1;
            double prevX = 0, prevBase = 0, prevY = 0;
            var captions = new ChartLabels(data, series);
            boolean show = captions.any();
            for (int i : plot.traceColumns(series, zero, show && fillZero)) {
                int key = plot.keys.get(i);
                double raw = series.values().getOrDefault(key, 0d);
                double base = sums[i], y = base + (percent ? totals[i] == 0 ? 0 : raw / totals[i] : raw);
                if (stacked) sums[i] = y;
                double x = categories.columnCenter(i) / n;
                if (bars) {
                    var paint = plot.barPaint(series, key, i, raw);
                    if (volumes == null) slab(x - half, x + half, base, base, y, y, near, far,
                            paint.fill(), paint.pen(), true);
                    else volumes.layer(axes.area().width(), j, i, x, z, half, dz, y, paint);
                } else if (last >= 0 && (last == i - 1 || zero)) {
                    slab(prevX, x, prevBase, base, prevY, y, near, far, area ? series.fill() : series.stroke(),
                            Pen.NONE, area);
                } else if (series.values().size() == 1 && (!zero || n == 1)) {
                    var p = project(new Vertex(x, z, y));
                    plot.dot((float) p.x, (float) p.y, plot.size / 4, series.stroke());
                }
                if (show && (fillZero || series.values().containsKey(key))) {
                    String caption = captions.text(key, raw);
                    if (!caption.isBlank()) {
                        var p = project(new Vertex(x, z, y));
                        plot.label(caption, (float) p.x, (float) p.y - .4f * plot.size,
                                plot.basicLabel(captions, key, ink), MIDDLE, 0, 0);
                    }
                }
                last = i;
                prevX = x;
                prevBase = base;
                prevY = y;
            }
        }
        if (bars) {
            floorAxis(data.xAxis, false, n, reverse);
            floorAxis(serAx, true, layers, reverseSeries);
        }
    }

    // 深度分组的标签在格子中央，刻度沿投影后的地板边界分布。
    private void floorAxis(Element axis, boolean series, int count, boolean reverse) {
        if (axis == null || !ChartPlot.explicitAxis(axis)) return;
        var pen = plot.axisStroke(axis);
        if (!pen.visible()) return;
        var a = floorPoint(series, 0);
        var b = floorPoint(series, 1);
        plot.axisLine(pen, (float) a.x, (float) a.y, (float) b.x, (float) b.y);
        int skip = Math.max(1, number(val(child(axis, "tickMarkSkip")), 1));
        for (int i = 0; i <= count; i++) {
            if (i % skip != 0) continue;
            var p = floorPoint(series, (reverse ? count - i : i) / (double) count);
            plot.majorTick(axis, (float) p.x, (float) p.y, series ? sinY < 0 ? -1 : 1 : 0, series ? 0 : 1, pen);
        }
    }

    private void slab(double x0, double x1, double base0, double base1, double y0, double y1,
                      double near, double far, Ink color, Pen border, boolean solid) {
        if (!color.visible() && !border.visible()) return;
        var a = new Vertex(x0, near, y0);
        var b = new Vertex(x1, near, y1);
        var c = new Vertex(x1, far, y1);
        var d = new Vertex(x0, far, y0);
        var faces = new Faces(border);
        faces.paint(polygon(List.of(a, b, c, d)), color.shade(-.28), .32f);
        if (solid) {
            var start = new Vertex(x0, near, base0);
            var end = new Vertex(x1, near, base1);
            faces.paint(polygon(List.of(start, a, b, end)), color, .32f);
            var edge = (x1 > x0) == (sinY >= 0)
                    ? List.of(end, b, c, new Vertex(x1, far, base1))
                    : List.of(start, a, d, new Vertex(x0, far, base0));
            faces.paint(polygon(edge), color.shade(-.46), .32f);
        }
        faces.finish();
    }

    float frontX(boolean end) {
        double x = end == (rectangular || cosY >= 0) ? 1 : 0;
        return (float) project(new Vertex(x, cosY < 0 ? 1 : 0, range.reverse() ? range.high() : range.low())).x;
    }

    private boolean valueRight() { return plot.rightAxis != (plot.surface && cosY < 0); }

    private Screen valuePoint(double tick) {
        boolean opposite = plot.rightAxis != (plot.surface && sinY < 0);
        double x = (sinY < 0) != opposite ? 1 : 0;
        double z = (cosY < 0) != opposite ? 1 : 0;
        return project(new Vertex(x, z, tick));
    }

    private void axes(Ink grid) {
        double front = cosY < 0 ? 1 : 0, side = sinY < 0 ? 1 : 0;
        boolean right = valueRight();
        float size = plot.size;
        var pen = ChartPlot.explicitAxis(data.yAxis) ? plot.axisStroke(data.yAxis) : null;
        if (pen != null) {
            var a = valuePoint(range.low());
            var b = valuePoint(range.high());
            plot.axisLine(pen, (float) a.x, (float) a.y, (float) b.x, (float) b.y);
        }
        for (int i = 0; i <= range.intervals(); i++) {
            double tick = range.tick(i);
            var edge = new Vertex(side, front, tick);
            var far = new Vertex(side, 1 - front, tick);
            if (child(data.yAxis, "majorGridlines") != null) {
                line(edge, far, grid);
                line(far, new Vertex(1 - side, 1 - front, tick), grid);
            }
            var p = valuePoint(tick);
            if (pen != null) plot.majorTick(data.yAxis, (float) p.x, (float) p.y, right ? 1 : -1, 0, pen);
            if (ChartPlot.labels(data.yAxis)) plot.label(range.label(tick), (float) p.x + (right ? size : -size),
                    (float) p.y + .3f * size, size, ink, right ? START : END, 0, 0);
        }
    }

    private Screen floorPoint(boolean series, double t) {
        double x = series ? (sinY < 0 ? 0 : 1) : t;
        double z = series ? t : (cosY < 0 ? 1 : 0);
        return project(new Vertex(x, z, range.reverse() ? range.high() : range.low()));
    }

    private boolean labelsBelow(boolean series) {
        var a = floorPoint(series, 0);
        var b = floorPoint(series, 1);
        // 投影后接近水平的轴向下标注。约 30° 以上移到侧边，避免文字沿轴重叠。
        return Math.abs(a.y - b.y) * Math.sqrt(3) <= Math.abs(a.x - b.x);
    }

    // 轴线与刻度使用各自的线条样式。tickLblPos 只影响文字，不能隐藏刻度。
    private void surfaceAxis(Element axis, boolean series, boolean reverse, boolean sharedCorner) {
        if (axis == null || on(child(axis, "delete"))) return;
        var a = floorPoint(series, 0);
        var b = floorPoint(series, 1);
        var pen = plot.axisStroke(axis);
        plot.axisLine(pen, (float) a.x, (float) a.y, (float) b.x, (float) b.y);
        int count = series ? data.series.size() : plot.keys.size();
        int markSkip = Math.max(1, number(val(child(axis, "tickMarkSkip")), 1));
        int labelSkip = number(val(child(axis, "tickLblSkip")), 0);
        boolean labels = ChartPlot.labels(axis);
        boolean below = labelsBelow(series);
        boolean right = (a.x + b.x) / 2 >= left;
        float size = plot.size;
        if (labelSkip <= 0 && !below) {
            double step = 1d / (count - 1);
            var next = floorPoint(series, step);
            var previous = floorPoint(series, 1 - step);
            double pitch = Math.min(Math.max(Math.abs(next.y - a.y), Math.abs(next.x - a.x)),
                    Math.max(Math.abs(b.y - previous.y), Math.abs(b.x - previous.x)));
            labelSkip = Numbers.clamp((int) Math.ceil(size / pitch), 1, count);
        }
        labelSkip = Math.max(1, labelSkip);
        double joint = series ? (cosY < 0 ? 1 : 0) : (sinY < 0 ? 0 : 1);
        for (int i = 0; i < count; i++) {
            double t = (reverse ? count - 1 - i : i) / (count - 1d);
            var p = floorPoint(series, t);
            float x = (float) p.x, y = (float) p.y;
            if (i % markSkip == 0) plot.majorTick(axis, x, y, below ? 0 : right ? 1 : -1, below ? 1 : 0, pen);
            if (!labels || i % labelSkip != 0) continue;
            String name = series ? data.series.get(i).name() : data.categories.get(plot.keys.get(i));
            if (below) {
                // 两条轴在底角共享刻度位置时，保留各自的名称，分列交点两边。
                boolean split = sharedCorner && t == joint;
                boolean before = t == 0 ? b.x < a.x : a.x < b.x;
                if (split) x += (before ? -.2f : .2f) * size;
                plot.label(name, x, y + 1.65f * size, size, ink, split ? (before ? END : START) : MIDDLE,
                        0, (plot.right - plot.left) / count);
            } else {
                float gap = .85f * size;
                if (t == 1 - joint && right == valueRight() && ChartPlot.labels(data.yAxis)) {
                    double floor = range.reverse() ? range.high() : range.low();
                    gap += plot.measure(range.label(floor), size) + .5f * size;
                }
                float start = x + (right ? gap : -gap);
                plot.label(name, start, y + .33f * size, size, ink, right ? START : END, 0,
                        Math.max(1, right ? plot.right - start : start - plot.left));
            }
        }
    }

    boolean surface(Ink grid) {
        int n = plot.keys.size(), m = data.series.size();
        if (n < 2 || m < 2) return false;
        boolean zero = range.domain().accepts(0) && "zero".equals(val(child(data.chart, "dispBlanksAs")));
        var seriesAxis = child(data.plot, "serAx");
        fitSurface(seriesAxis, 0);
        axes(grid);
        boolean reverseX = reversed(data.xAxis), reverseZ = reversed(seriesAxis);
        boolean wire = on(child(data.seriesGroup, "wireframe"));
        boolean drewFace = false;
        ChartData.Series previous = null;
        double lastZ = 0;
        // 沿相机深度从远到近逐行绘制。每次只保留相邻两行有值的列和空白区的端点。
        for (int row = 0; row < m; row++) {
            int j = (cosY < 0) != reverseZ ? row : m - 1 - row;
            var series = data.series.get(j);
            double z = (reverseZ ? m - 1 - j : j) / (m - 1d);
            if (previous != null) {
                var columns = new java.util.TreeSet<Integer>();
                for (int i : plot.columns(series, zero)) columns.add(i);
                for (int i : plot.columns(previous, zero)) columns.add(i);
                Vertex a = null, b = null;
                int last = -1;
                for (int i : (sinY < 0) != reverseX ? columns.descendingSet() : columns) {
                    int key = plot.keys.get(i);
                    Double u = previous.values().get(key), v = series.values().get(key);
                    if (!zero && (u == null || v == null)) continue;
                    double x = (reverseX ? n - 1 - i : i) / (n - 1d);
                    var c = new Vertex(x, lastZ, u == null ? 0 : u);
                    var d = new Vertex(x, z, v == null ? 0 : v);
                    if (a != null && (zero || Math.abs(i - last) == 1)) {
                        if (wire) plot.shape(polygon(List.of(a, c, d, b)), Ink.NONE, new Ink(ink), .55f);
                        else {
                            surfaceFace(a, c, d);
                            surfaceFace(a, d, b);
                        }
                        drewFace = true;
                    }
                    a = c;
                    b = d;
                    last = i;
                }
            }
            previous = series;
            lastZ = z;
        }
        boolean sharedCorner = ChartPlot.labels(seriesAxis) && ChartPlot.labels(data.xAxis)
                && labelsBelow(true) && labelsBelow(false);
        surfaceAxis(seriesAxis, true, reverseZ, sharedCorner);
        surfaceAxis(data.xAxis, false, reverseX, sharedCorner);
        return drewFace;
    }
}

package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.chart.ChartData.Ink;
import org.docplum.docx.internal.drawing.geometry.DrawingGeometry;
import org.docplum.docx.internal.model.Chart.Align;
import org.docplum.docx.internal.model.Chart.Label;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Model.VectorMark;
import org.docplum.docx.internal.model.text.TextStyle;

import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 标签与引导线共用扇区的投影。先排扇区外的标签，再绘制全部文字，避免后续扇区遮挡。 */
final class PieLabels {
    record Slice(Point origin, Point edge) {}

    private record Manual(Point edge, List<String> lines, float width) {}

    private record Caption(String text, TextStyle style, Point rim, boolean leader,
                           ChartLabels.Appearance visual, String color, Manual manual) {
        Caption outside(TextStyle style, Manual manual) {
            return new Caption(text, style, rim, leader, visual, color, manual);
        }

        List<String> lines(ChartText lettering, float limit) {
            if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
                return ChartText.explicitLines(text).stream().flatMap(s -> lettering.wrap(s, style, limit).stream()).toList();
            }
            // 无空格的值或显式分隔串保持整体，避免把一个数据标签切成几个独立值。
            return text.indexOf(' ') < 0 ? List.of(text) : lettering.wrap(text, style, limit);
        }
    }

    private final ChartPlot plot;
    private final Ellipse2D projected;
    private final float cx, cy, radius, minX, maxX;
    final float insideWidth;
    private final List<Caption> outside = new ArrayList<>();
    private final List<Label> labels = new ArrayList<>();
    private final List<RingLabel> rings = new ArrayList<>();
    private final List<VectorMark> frames = new ArrayList<>();

    PieLabels(ChartPlot plot, float cx, float cy, float radius, Ellipse2D projected) {
        this(plot, cx, cy, radius, radius * .8f, plot.left, plot.right, projected);
    }

    PieLabels(ChartPlot plot, float cx, float cy, float radius,
              float insideWidth, float minX, float maxX) {
        this(plot, cx, cy, radius, insideWidth, minX, maxX, null);
    }

    private PieLabels(ChartPlot plot, float cx, float cy, float radius,
                      float insideWidth, float minX, float maxX, Ellipse2D projected) {
        this.projected = projected;
        this.insideWidth = insideWidth;
        this.minX = minX;
        this.maxX = maxX;
        this.plot = plot;
        this.cx = cx;
        this.cy = cy;
        this.radius = radius;
    }

    void add(String text, TextStyle inside, TextStyle outer, Point position, Point rim,
             double angle, String alignment, Slice slice, ChartLabels settings, int key, String color) {
        Point origin = slice == null ? null : slice.origin;
        var visual = settings.appearance(key);
        boolean leader = settings.leaders(key);
        String marker = settings.legendKey(key) ? color : "";
        var inner = new Caption(text, inside, rim, leader, visual, marker, null);
        if (plot.data.kind.equals("doughnutChart") && alignment.equals("ctr")) {
            boolean fixed = !settings.position(key).isEmpty() || visual.across().specified() || visual.down().specified();
            ringLabel(inner, inner.outside(outer, null), position, fixed);
            return;
        }
        float size = inside.size();
        float limit = Math.max(1, Math.min(insideWidth, 2 * Math.min(position.x(), plot.width - position.x())));
        var lines = inner.lines(plot.lettering, limit);
        // 同时约束径向宽度和扇区内可容纳的行高。小角度（含显式零值）不能把文字叠在圆周上。
        boolean auto = alignment.isEmpty() || alignment.equals("bestFit");
        if ((auto || alignment.equals("outEnd")) && visual.wedge() != null && plot.labelPaint(visual).visible()) {
            callout(inner.outside(outer, null));
            return;
        }
        float length = width(lines, inside);
        boolean fits = radius * .6 * angle >= lines.size() * 1.2 * size + .3 * Math.min(length, limit)
                && length <= 2 * radius && radius >= 5 * size;
        if (length > limit && Math.min(maxX - cx, cx - minX) > radius + limit) fits = false;
        if (auto && fits && !plot.paperColor.equalsIgnoreCase(outer.color())
                && movedOutside(inner, lines.size(), Math.min(length, limit), position, origin)
                && preservesContrast(inner, outer, color)) fits = false;
        if (!alignment.equals("outEnd") && (!auto || fits)) {
            label(lines, position.x(), position.y(), inside, Align.MIDDLE, limit, inner);
            return;
        }
        // 宽标签折行后仍可能放在二维扇区内。外侧有空位不能单独决定位置，
        // 否则图表设置的浅色文字会离开原来的深色扇区。
        if (auto && origin != null && angle > 0 && plot.paperColor.equalsIgnoreCase(outer.color())) {
            if (fitSlice(inner, lines, position, origin, angle)) return;
            var words = inner.lines(plot.lettering, 1);
            if (words.size() > lines.size() && fitSlice(inner, words, position, origin, angle)) return;
        }
        // 普通饼图的内外文字只改颜色。保留原字号的自然分行，避免再次按外栏宽度反推人工框。
        var move = slice != null && (visual.across().specified() || visual.down().specified())
                && marker.isEmpty() && visual.wedge() == null && !plot.paperColor.equalsIgnoreCase(outer.color())
                && length > 0 && length <= limit ? new Manual(slice.edge, lines, length) : null;
        outside.add(inner.outside(outer, move));
    }

    // 仅在原本放得下的自动内标拟移到纸面时比较两处对比度。保留指定字色和显式内外标。
    private boolean preservesContrast(Caption inner, TextStyle outer, String sector) {
        String paper = plot.paperColor;
        var props = child(inner.visual.frame(), "spPr");
        if (props != null) {
            // 透明框透出底色，不透明实心框两处都用框底。图案、渐变和半透明底无法用单色比较。
            if (child(props, "gradFill") != null || child(props, "pattFill") != null
                    || child(props, "blipFill") != null) return false;
            if (child(props, "solidFill") != null) {
                var paint = plot.labelPaint(inner.visual);
                if (paint.fill().opacity() > 0) {
                    if (paint.fill().opacity() < 1) return false;
                    paper = sector = paint.fill().rgb();
                }
            }
        }
        return !paper.isEmpty() && !sector.isEmpty()
                && contrast(outer.color(), paper) >= contrast(inner.style.color(), sector);
    }

    private static double contrast(String ink, String fill) {
        double a = luminance(ink), b = luminance(fill);
        return (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
    }

    private static double luminance(String color) {
        int rgb = Integer.parseInt(color, 16);
        return .2126 * linear(rgb >> 16) + .7152 * linear(rgb >> 8) + .0722 * linear(rgb);
    }

    private static double linear(int channel) {
        double n = (channel & 255) / 255d;
        return n <= .04045 ? n / 12.92 : Math.pow((n + .055) / 1.055, 2.4);
    }

    // 手动位移相对自动位置。偏移后的分行框放不进饼面时，转入外标排布。
    // 栏宽不足时不强制挤到外侧。三维图按投影顶面，分离的二维扇区按自己的圆心。
    private boolean movedOutside(Caption c, int count, float width, Point position, Point origin) {
        var x = c.visual.across();
        var y = c.visual.down();
        if (origin == null && projected == null || !x.specified() && !y.specified()) return false;
        var frame = box(c, count, position.x() - width / 2, position.y(), c.style, width);
        if (columnSpace(c.rim.x() >= cx) < frame.width) return false;
        float left = frame.x + x.shift(plot.width, frame.x);
        float top = frame.y + y.shift(plot.height, frame.y);
        if (left == frame.x && top == frame.y) return false;
        var face = projected;
        if (origin != null) {
            double r = Math.hypot(c.rim.x() - origin.x(), c.rim.y() - origin.y());
            face = new Ellipse2D.Double(origin.x() - r, origin.y() - r, 2 * r, 2 * r);
        }
        return !face.contains(left, top, frame.width, frame.height);
    }

    private record RingLabel(Caption caption, Caption outer, Point center, List<String> lines,
                             float width, float pitch, Rectangle2D.Float box, boolean fixed) {}

    // 圆环的自动锚点在环带中线。Word 用整图宽度的 1/5 作为含内边距的换行预算。
    // 分类缓存自带的换行先于软折行，平移标签不改变可用宽度。
    private void ringLabel(Caption c, Caption outer, Point center, boolean fixed) {
        var body = c.visual.body();
        var pad = body.pad();
        float key = c.color.isEmpty() ? 0 : 1.1f * c.style.size();
        float inset = key + pad.left() + pad.right();
        float available = Math.max(1, plot.width - inset);
        float limit = body.wrap() ? Math.max(1, plot.width / 5 - inset) : Float.MAX_VALUE;
        var lines = c.lines(plot.lettering, limit);
        float pitch = 1.15f * c.style.size();
        if (lines.size() * pitch + pad.top() + pad.bottom() > plot.height && available > limit) {
            lines = c.lines(plot.lettering, available);
        }
        float width = Math.min(available, width(lines, c.style));
        float w = width + inset;
        float h = lines.size() * pitch + pad.top() + pad.bottom();
        float x = center(center.x() + c.visual.across().shift(plot.width, center.x() - w / 2), 0, plot.width, w / 2);
        float y = center(center.y() + c.visual.down().shift(plot.height, center.y() - h / 2), 0, plot.height, h / 2);
        var box = new Rectangle2D.Float(x - w / 2, y - h / 2, w, h);
        var caption = Math.hypot(x - cx, y - cy) > radius ? outer : c;
        rings.add(new RingLabel(caption, outer, center, lines, width, pitch, box, fixed));
    }

    private void ringLabels() {
        var space = plot.new LabelSpace();
        // 人工指定的位置即使彼此相交也保留。仅自动标签可让到已有的外侧栏，且不把浅色字移到同色纸面。
        for (var item : rings) if (item.fixed) space.reserve(item.box);
        for (var item : rings) {
            var c = item.caption;
            var box = item.box;
            var style = c.style;
            if (!item.fixed) {
                if (!space.available(box) && !plot.paperColor.equalsIgnoreCase(item.outer.style.color())) {
                    outside.add(item.outer);
                    continue;
                }
                space.reserve(box);
            }
            if (c.leader && !box.contains(item.center.x(), item.center.y())) ringLeader(c, item.center, box);
            // 圆环中心标签的矩形背景独立于 c15 的标注预设。色键也属于已预留的空间。
            if (c.visual.frame() != null) plot.labelPaint(c.visual).draw(frames, box);
            var pad = c.visual.body().pad();
            float x = box.x + box.width - pad.right() - item.width / 2;
            marker(c, style, x - item.width / 2 - pad.left(), (float) box.getCenterY());
            float y = box.y + pad.top() + item.pitch / 2 + .36f * style.size();
            text(item.lines, x, y, style, Align.MIDDLE, item.width, item.pitch);
        }
    }

    // 引导线始于原自动位置，在文字框外折向最近一侧。平移量不足以离开标签框时没有引导线。
    private void ringLeader(Caption c, Point origin, Rectangle2D.Float box) {
        var leader = c.visual.body().leaderLines();
        var line = child(child(leader, "spPr"), "ln");
        var ink = plot.data.lineInk(leader, new Ink("000000"));
        float weight = number(attr(line, "w"), 12700) / 12700f;
        if (!ink.visible() || weight <= 0) return;
        var path = new Path2D.Float();
        path.moveTo(origin.x(), origin.y());
        if (origin.x() < box.x || origin.x() > box.x + box.width) {
            float edge = origin.x() < box.x ? box.x : box.x + box.width;
            float y = box.y + box.height / 2;
            float gap = Math.min(c.style.size() / 2, Math.abs(edge - origin.x()));
            path.lineTo(edge + Math.copySign(gap, origin.x() - edge), y);
            path.lineTo(edge, y);
        } else {
            path.lineTo(box.x + box.width / 2, origin.y() < box.y ? box.y : box.y + box.height);
        }
        frames.add(new Figure(path, "", ink.rgb(), weight, ink.opacity()));
    }

    // 标注指向投影后的扇区边缘。人工移动按整图比例平移标注，箭头端点仍在扇区。
    private void callout(Caption c) {
        float limit = Math.max(1, Math.min(insideWidth, (maxX - minX) / 5));
        var lines = c.lines(plot.lettering, limit);
        float width = Math.min(limit, width(lines, c.style));
        float height = lines.size() * c.style.size() * 1.2f;
        float dx = c.rim.x() - cx, dy = c.rim.y() - cy;
        float x = c.rim.x() + Math.copySign(width / 2, dx) + c.visual.x() * plot.width;
        float y = c.rim.y() + c.visual.y() * plot.height;
        if (Math.abs(dy) * 2 >= Math.abs(dx)) y += Math.copySign(height / 2, dy);
        label(lines, center(x, minX, maxX, width / 2 + 3), center(y, plot.top, plot.bottom, height / 2 + 1.5f),
                c.style, Align.MIDDLE, limit, c);
    }

    private static float center(float target, float lo, float hi, float half) {
        return hi - half > lo + half ? Numbers.clamp(target, lo + half, hi - half) : (lo + hi) / 2;
    }

    // 横向仍沿用标签中心，纵向取每行在圆内及两条半径之间可用区间的交集。
    // 大于半圆的扇区保守取中间半圆，不缩字，不把候选放到相邻扇区。
    private boolean fitSlice(Caption caption, List<String> lines, Point position, Point origin, double angle) {
        double x = position.x() - origin.x(), y = position.y() - origin.y();
        double dx = caption.rim.x() - origin.x(), dy = caption.rim.y() - origin.y();
        double r = Math.hypot(dx, dy), half = Math.min(angle, Math.PI) / 2;
        double size = caption.style.size(), lo = -r, hi = r;
        if (r == 0 || (1.2 * lines.size() - .2) * size > 2 * r) return false;
        for (int i = 0; i < lines.size(); i++) {
            double w = plot.lettering.width(lines.get(i), caption.style) / 2;
            double offset = (i - (lines.size() - 1) * .5) * size * 1.2;
            double edge = Math.abs(x) + w;
            if (edge > r) return false;
            double vertical = Math.sqrt(r * r - edge * edge) - size / 2;
            lo = Math.max(lo, -vertical - offset);
            hi = Math.min(hi, vertical - offset);
            for (int side = -1; side <= 1; side += 2) {
                double nx = Math.sin(half) * dx + side * Math.cos(half) * dy;
                double ny = Math.sin(half) * dy - side * Math.cos(half) * dx;
                double need = Math.abs(nx) * w + Math.abs(ny) * size / 2 - nx * x;
                if (ny > 0) lo = Math.max(lo, need / ny - offset);
                else if (ny < 0) hi = Math.min(hi, need / ny - offset);
                else if (need > 0) return false;
            }
            if (hi < lo) return false;
        }
        label(lines, position.x(), origin.y() + (float) Numbers.clamp(y, lo, hi), caption.style, Align.MIDDLE, 0, caption);
        return true;
    }

    float rightEdge() {
        return outside.stream().anyMatch(c -> c.rim.x() >= cx) ? maxX : cx + radius;
    }

    List<VectorMark> layout() {
        return layout(cy - radius, false);
    }

    List<VectorMark> layout(float peak, boolean unobstructed) {
        // 先完成扇区和所有引导线，再画框和文字。后画的背景不能遮住前面标签的文字。
        if (!rings.isEmpty()) ringLabels();
        if (!outside.isEmpty()) layoutOutside(peak, unobstructed);
        var result = new ArrayList<>(frames);
        result.addAll(labels);
        return result;
    }

    private void layoutOutside(float peak, boolean unobstructed) {
        float above = peak - plot.top;
        // 靠近左右边缘的小扇区沿侧边放置，避免引导线跨越整块上方空白。
        if (above > plot.size * 5 && outside.stream().allMatch(c -> c.rim.y() < cy)
                && outside.stream().anyMatch(c -> c.rim.y() - peak <= Math.min(c.rim.x() - minX, maxX - c.rim.x()))) {
            above(above);
        } else {
            var left = new ArrayList<Caption>();
            var right = new ArrayList<Caption>();
            for (var c : outside) (c.rim.x() < cx ? left : right).add(c);
            var plan = new ArrayList<External>();
            column(left, false, plan);
            column(right, true, plan);
            if (unobstructed && frames.isEmpty() && !plot.paperColor.isEmpty()) placeMoved(plan, peak);
            for (var p : plan) {
                var line = p.line;
                if (line != null) plot.line(line.x1, line.y1, line.x2, line.y2, new Ink("909090"), .55f);
                label(p.lines, p.x, p.middle, p.style, p.align, p.limit, p.caption);
            }
        }
    }

    private float columnSpace(boolean right) {
        return (right ? maxX - cx : cx - minX) - radius - 4;
    }

    private record External(Caption caption, List<String> lines, float x, float middle, TextStyle style,
                            Align align, float limit, Rectangle2D.Float area, Line2D.Float line) {
        boolean covers(Rectangle2D box) {
            return area.intersects(box) || line != null && line.intersects(box);
        }

        boolean interferes(External other) {
            return covers(other.area) || other.line != null
                    && (other.line.intersects(area) || line != null && line.intersectsLine(other.line));
        }
    }

    private void column(List<Caption> items, boolean right, List<External> plan) {
        if (items.isEmpty()) return;
        items.sort(Comparator.comparingDouble(c -> c.rim.y()));
        float half = right ? maxX - cx : cx - minX;
        float width = Math.max(1, Math.max(columnSpace(right), half * .18f));
        float x = right ? maxX - width : minX + width;
        var lines = items.stream().map(c -> c.lines(plot.lettering, width)).toList();
        float total = 0;
        for (int i = 0; i < items.size(); i++) total += (1.2f * lines.get(i).size() + .4f) * items.get(i).style.size();
        float scale = Math.min(1, (plot.bottom - plot.top) / total);
        // 从上到下排列，同时为剩余文字留足空间，底部的小扇区也能各占一行。
        float y = plot.top, remaining = total * scale;
        for (int i = 0; i < items.size(); i++) {
            var c = items.get(i);
            var style = c.style.scaled(scale);
            float h = (1.2f * lines.get(i).size() + .4f) * style.size();
            y = Math.max(y, Math.min(c.rim.y() - h / 2, plot.bottom - remaining));
            float middle = y + h / 2;
            var text = lines.get(i);
            float used = Math.min(width, width(text, style));
            var area = box(c, text.size(), right ? x : x - used, middle, style, used);
            if (!c.color.isEmpty()) {
                area.x -= 1.1f * style.size();
                area.width += 1.1f * style.size();
            }
            var line = c.leader ? new Line2D.Float(c.rim.x(), c.rim.y(), x + (right ? -1 : 1), middle) : null;
            plan.add(new External(c, text, x, middle, style, right ? Align.START : Align.END, width, area, line));
            remaining -= h;
            y += h;
        }
    }

    // 保留所有标签的原栏位置，逐个替换可用的人工位置。后续候选须同时避开已接纳框和仍需保留的原框。
    private void placeMoved(List<External> plan, float peak) {
        if (plan.stream().noneMatch(p -> p.caption.manual != null)) return;
        var fixed = new ArrayList<Rectangle2D>();
        for (var label : labels) {
            float span = plot.lettering.width(label.text(), label.style());
            span *= label.scale(span);
            var size = label.style().size();
            float middle = label.y() - .32f * size;
            fixed.add(new Rectangle2D.Float(label.x() + label.offset(span), middle - .6f * size, span, 1.2f * size));
        }
        var bounds = new Rectangle2D.Float(minX, plot.top, maxX - minX, plot.bottom - plot.top);
        float radiusY = cy - peak;
        var body = new Rectangle2D.Float(cx - radius, peak, 2 * radius, 2 * radiusY);
        for (int i = 0; i < plan.size(); i++) {
            var old = plan.get(i);
            if (old.caption.manual == null) continue;
            var moved = moved(old.caption, radiusY);
            if (moved == null || !bounds.contains(moved.area) || body.intersects(moved.area)) continue;
            if (fixed.stream().anyMatch(moved::covers)
                    || plan.stream().anyMatch(p -> p != old && p.interferes(moved))) continue;
            plan.set(i, moved);
        }
    }

    private External moved(Caption c, float radiusY) {
        var edge = c.manual.edge;
        var lines = c.manual.lines;
        float width = c.manual.width;
        // 自动外标以扇区边缘为基准。框含文字内边距，factor 平移整个框，edge 直接指定框边。
        var area = box(c, lines.size(), -width / 2, 0, c.style, width);
        float x = c.rim.x() - area.x - (c.rim.x() < cx ? area.width : 0);
        float y = edge.y();
        // 按可见轮廓的水平、竖直半径归一化。侧向从框侧引出，顶端和底端从靠饼面的框角引出。
        if (y != cy && Math.abs(y - cy) * radius >= Math.abs(c.rim.x() - cx) * radiusY) {
            y -= area.y + (y < cy ? area.height : 0);
        }
        float dx = c.visual.across().shift(plot.width, x + area.x);
        float dy = c.visual.down().shift(plot.height, y + area.y);
        if (dx == 0 && dy == 0) return null;
        x += dx;
        y += dy;
        area.x += x;
        area.y += y;
        boolean side = edge.x() < area.x || edge.x() > area.x + area.width;
        var line = c.leader ? new Line2D.Float(edge.x(), edge.y(),
                side ? Numbers.clamp(edge.x(), area.x, area.x + area.width) : x,
                side ? y : Numbers.clamp(edge.y(), area.y, area.y + area.height)) : null;
        // 不把引导线从可见边缘反向穿过饼面。
        if (line != null && (line.x1 - cx) * (line.x2 - line.x1)
                + (line.y1 - cy) * (line.y2 - line.y1) < 0) return null;
        return new External(c, lines, x, y, c.style, Align.MIDDLE, width, area, line);
    }

    // 绘图区上方有足够留白且小扇区集中在上半圆时，横向分栏可避免图例挤占两侧。
    private void above(float space) {
        outside.sort(Comparator.comparingDouble(c -> c.rim.x()));
        int columns = Numbers.clamp((int) ((maxX - minX) / (10 * plot.size)), 1, outside.size());
        // 两栏放得下所有单行数字时，按扇区顺序从两侧向顶点排，避免引导线被下方标签盖住。
        float row = 0;
        for (var c : outside) row = Math.max(row, 1.6f * c.style.size());
        boolean fan = columns >= 2 && row * Numbers.ceilDiv(outside.size(), 2) <= space
                && outside.stream().allMatch(c -> c.lines(plot.lettering, (maxX - minX) / 2).size() == 1);
        if (fan) columns = 2;
        int rows = Numbers.ceilDiv(outside.size(), columns);
        float w = (maxX - minX) / columns, h = space / rows;
        for (int i = 0; i < outside.size(); i++) {
            var c = outside.get(i);
            float x = minX + (i / rows + .5f) * w, y = plot.top + (i % rows + .5f) * h;
            if (fan) {
                int level = i < rows ? rows - 1 - i : i - rows;
                y = plot.top + (level + .5f) * h;
                float span = plot.lettering.width(c.text, c.style) + c.style.size() * (c.color.isEmpty() ? 1 : 3);
                float reach = Math.min(w, span) / 2 + Math.max(0, w - span) * (level + .5f) / rows;
                x = (minX + maxX) / 2 + (i < rows ? -reach : reach);
            }
            var lines = c.lines(plot.lettering, w * .95f);
            var style = c.style.scaled(Math.min(1, h / ((lines.size() * 1.2f + .4f) * c.style.size())));
            if (c.leader) plot.line(c.rim.x(), c.rim.y(), x, y + lines.size() * .6f * style.size(), new Ink("909090"), .55f);
            label(lines, x, y, style, Align.MIDDLE, w * .95f, c);
        }
    }

    private float width(List<String> lines, TextStyle style) {
        float width = 0;
        for (var line : lines) width = Math.max(width, plot.lettering.width(line, style));
        return width;
    }

    private static Shape outline(Caption c, Rectangle2D.Float box) {
        var preset = c.visual.wedge();
        if (preset == null || !(box.width > 0 && box.height > 0)) return box;
        var values = DrawingGeometry.adjustments(preset);
        values.putIfAbsent("adj1", Math.round(100000f * ((c.rim.x() - box.x) / box.width - .5f)));
        values.putIfAbsent("adj2", Math.round(100000f * ((c.rim.y() - box.y) / box.height - .5f)));
        var path = DrawingGeometry.shape("wedgeRectCallout", box.width, box.height, values, "");
        if (path == null || path.contours().isEmpty()) return box;
        return AffineTransform.getTranslateInstance(box.x, box.y)
                .createTransformedShape(Lists.first(path.contours()).outline());
    }

    private void frame(Caption c, List<String> lines, float x, float middle, TextStyle style, Align align, float limit) {
        if (c.visual.frame() == null && c.color.isEmpty()) return;
        var paint = plot.labelPaint(c.visual);
        if (!paint.visible() && c.color.isEmpty()) return;
        float width = width(lines, style);
        if (limit > 0) width = Math.min(limit, width);
        if (width <= 0) return;
        float start = switch (align) { case START -> x; case MIDDLE -> x - width / 2; case END -> x - width; };
        var box = box(c, lines.size(), start, middle, style, width);
        paint.draw(frames, outline(c, box));
        marker(c, style, box.x, middle);
    }

    private static Rectangle2D.Float box(Caption c, int count, float start, float middle, TextStyle style, float width) {
        var props = child(child(c.visual.frame(), "txPr"), "bodyPr");
        float left = number(attr(props, "lIns"), 38100) / 12700f;
        float right = number(attr(props, "rIns"), 38100) / 12700f;
        float top = number(attr(props, "tIns"), 19050) / 12700f;
        float bottom = number(attr(props, "bIns"), 19050) / 12700f;
        float h = count * 1.2f * style.size();
        return new Rectangle2D.Float(start - left, middle - h / 2 - top, width + left + right, h + top + bottom);
    }

    private void marker(Caption c, TextStyle style, float x, float middle) {
        if (!c.color.isEmpty()) {
            float side = style.size() * .55f;
            var mark = new Rectangle2D.Float(x - side * 2, middle - side / 2, side, side);
            frames.add(new Figure(mark, c.color, "", 0));
        }
    }

    private void label(List<String> lines, float x, float middle, TextStyle style, Align align, float limit, Caption c) {
        frame(c, lines, x, middle, style, align, limit);
        float y = middle + (.32f - (lines.size() - 1) * .6f) * style.size();
        text(lines, x, y, style, align, limit, 1.2f * style.size());
    }

    private void text(List<String> lines, float x, float y, TextStyle style, Align align, float limit, float pitch) {
        for (var line : lines) {
            if (!line.isBlank()) labels.add(new Label(line, x, y, style, align, 0, limit));
            y += pitch;
        }
    }
}

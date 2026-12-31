package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.chart.ChartData.Ink;
import org.docplum.docx.internal.model.Model.VectorMark;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.text.TextStyle;

import org.w3c.dom.Element;

import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.drawing.chart.ChartData.numeric;
import static org.docplum.docx.internal.ooxml.Xml.*;

/** 复合饼图。主图末尾的汇总扇区有独立的标签和点颜色，不进入原始数据、图例或占比分母。 */
record SplitPie(Map<Integer, Double> main, Map<Integer, Double> detail,
                double total, double subtotal, boolean bar) {
    static SplitPie read(ChartData data) {
        var group = data.seriesGroup;
        String type = or(val(child(group, "ofPieType")), "pie");
        if (!type.equals("pie") && !type.equals("bar")) return null;
        var series = Lists.first(data.series);
        int summary = data.summaryIndex(series);
        var values = series.values();
        if (summary < 2 || values.values().stream().anyMatch(v -> v < 0)) return null;
        double total = values.values().stream().mapToDouble(Double::doubleValue).sum();
        if (!(total > 0) || !Double.isFinite(total)) return null;
        String split = val(child(group, "splitType"));
        double threshold = numeric(val(child(group, "splitPos")), Double.NaN);
        var selected = new HashSet<Integer>();
        for (var point : children(child(group, "custSplit"))) {
            if ("secondPiePt".equals(point.getLocalName())) selected.add(number(val(point), -1));
        }
        var main = new LinkedHashMap<Integer, Double>();
        var detail = new LinkedHashMap<Integer, Double>();
        for (var point : values.entrySet()) {
            int key = point.getKey();
            double value = point.getValue();
            boolean second = switch (split) {
                case "pos" -> threshold == Math.rint(threshold) && key >= summary - threshold;
                case "val" -> value < threshold;
                case "percent" -> value / total < threshold / 100;
                case "cust" -> selected.contains(key);
                default -> false;
            };
            (second ? detail : main).put(key, value);
        }
        double subtotal = detail.values().stream().mapToDouble(Double::doubleValue).sum();
        if (!(subtotal > 0 && subtotal < total)) return null;
        main.put(summary, subtotal);
        return new SplitPie(main, detail, total, subtotal, type.equals("bar"));
    }

    private static int percent(Element node, int fallback) {
        var value = val(node);
        return number(value.endsWith("%") ? value.substring(0, value.length() - 1) : value, fallback);
    }

    List<VectorMark> draw(ChartPlot plot, Rectangle2D.Float box, TextStyle inside, TextStyle outer) {
        var group = plot.data.seriesGroup;
        var labels = new ChartLabels(plot.data, Lists.first(plot.data.series));
        float scale = Numbers.clamp(percent(child(group, "secondPieSize"), 75), 5, 200) / 100f;
        float gap = Numbers.clamp(percent(child(group, "gapWidth"), 100), 0, 500) / 100f;
        float width = (bar ? 1 : 2) * scale;
        var area = box != null ? box : new Rectangle2D.Float(plot.left, plot.top, plot.right - plot.left, plot.bottom - plot.top);
        float radius = Math.min(area.width / (2 + gap + width), area.height / (2 * Math.max(1, scale)));
        if (box == null && labels.any()) radius *= .86f;
        float x = (float) area.getCenterX() - radius * (gap + width) / 2;
        float y = (float) area.getCenterY();
        float other = x + radius * (1 + gap + width / 2);
        float half = radius * scale;
        float divide = x + radius * (1 + (bar ? gap : gap / 2));
        var lines = child(group, "serLines");
        if (lines != null && radius > 0) {
            float weight = Math.max(0, number(attr(child(child(lines, "spPr"), "ln"), "w"), 9525) / 12700f);
            var color = plot.data.lineInk(lines, new Ink("A6A6A6"));
            // 连线画在两图下方，饼图两端取共同外切线，条形图一端取矩形的上下角。
            float edge = bar ? other - half / 2 : other;
            float dx = edge - x;
            float slope = (radius - half) / dx;
            if (bar) {
                double length = Math.hypot(dx, half);
                slope = (float) Math.cos(Math.atan2(half, dx) + Math.acos(radius / length));
            }
            float vertical = (float) Math.sqrt(Math.max(0, 1 - slope * slope));
            for (int sign : new int[]{-1, 1}) {
                plot.line(x + radius * slope, y + sign * radius * vertical,
                        bar ? edge : edge + half * slope, y + sign * half * (bar ? 1 : vertical), color, weight);
            }
        }
        var first = new PieLabels(plot, x, y, radius, radius * .8f, plot.left, divide);
        // 汇总扇区朝向副图。副饼从下端顺时针排列，条形图按原序从下至上堆叠。
        paint(plot, labels, first, inside, outer, x, y, radius, false);
        // 主图右侧未放外部标签时，整个间隙都可供副图标签使用。
        // 副条的外侧标签从半宽开始避让，内部文字可使用整条的净宽。
        float insideWidth = bar ? half - .4f * inside.size() : half * .8f;
        var second = new PieLabels(plot, other, y, bar ? half / 2 : half,
                insideWidth, first.rightEdge(), plot.right);
        paint(plot, labels, second, inside, outer, other, y, half, true);
        var result = new ArrayList<>(first.layout());
        result.addAll(second.layout());
        return result;
    }

    private void paint(ChartPlot plot, ChartLabels labels, PieLabels captions, TextStyle inside, TextStyle outer,
                       float x, float y, float radius, boolean secondary) {
        var points = secondary ? detail : main;
        var series = Lists.first(plot.data.series);
        double start = secondary ? Math.PI : Math.PI / 2 + Math.PI * subtotal / total;
        float bottom = y + radius;
        for (var entry : points.entrySet()) {
            int key = entry.getKey();
            double value = entry.getValue();
            double portion = value / (secondary ? subtotal : total);
            double angle = (2 * Math.PI) * portion;
            var color = plot.data.sectorColor(series, key);
            // 副图的面积按分组总量绘制，占比标签始终按原系列总量显示。
            double fraction = value / total;
            String text = labels.text(key, value, fraction, (int) Math.round(fraction * 100));
            String align = labels.position(key);
            boolean auto = align.isEmpty() || align.equals("bestFit");
            Point position, rim;
            if (secondary && bar) {
                float height = (float) (2 * radius * portion);
                plot.rect(x - radius / 2, bottom - height, radius, height, color, Ink.WHITE, Math.min(1, height / 4));
                position = new Point(x, bottom - height / 2);
                rim = new Point(x + radius / 2, position.y());
                if (auto) align = height >= 1.3f * inside.size()
                        && plot.lettering.width(text, inside) <= captions.insideWidth ? "ctr" : "outEnd";
                bottom -= height;
            } else {
                float sin = (float) Math.sin(start + angle / 2), cos = (float) Math.cos(start + angle / 2);
                if (angle > 0) plot.slice(x, y, 0, radius, start, angle, color);
                float distance = radius * (align.equals("inEnd") ? .72f : .55f);
                position = new Point(x + distance * sin, y - distance * cos);
                rim = new Point(x + radius * sin, y - radius * cos);
                if (auto && radius >= 2.5f * inside.size() && plot.lettering.width(text, inside) < .9f * radius
                        && distance * angle > 1.5 * inside.size()) align = "ctr";
                start += angle;
            }
            if (!text.isBlank()) captions.add(text, labels.style(key, inside), labels.style(key, outer),
                    position, rim, angle, align, null, labels, key, color.rgb());
        }
    }
}

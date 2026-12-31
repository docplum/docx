package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.chart.ChartData.Ink;

import org.w3c.dom.Element;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.DoubleSummaryStatistics;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static org.docplum.docx.internal.ooxml.Xml.attr;
import static org.docplum.docx.internal.ooxml.Xml.child;
import static org.docplum.docx.internal.ooxml.Xml.children;
import static org.docplum.docx.internal.ooxml.Xml.number;

/** Office 2016 扩展统计图和层次图，数据来自 cx:chartData。 */
final class ChartEx {
    private ChartEx() {}

    // 先按分类计算箱线统计量。自动定界和绘图必须使用同一组可见值，隐藏离群点时尤为重要。
    record Box(int series, int category, double low, double q1, double median, double q3, double high,
               double mean, boolean marker, boolean connect, List<Double> points, Ink fill, Ink outline) {}

    static boolean flag(Element node, String key, boolean fallback) {
        return switch (attr(node, key)) {
            case "1", "true", "on" -> true;
            case "0", "false", "off" -> false;
            default -> fallback;
        };
    }

    static List<Box> statistics(ChartData data, List<String> categories) {
        var result = new ArrayList<Box>();
        var indices = new HashMap<String, Integer>();
        for (int i = 0; i < categories.size(); i++) indices.put(categories.get(i), i);
        for (int s = 0; s < data.series.size(); s++) {
            var series = data.series.get(s);
            var options = child(series.spec(), "layoutPr");
            var visible = child(options, "visibility");
            boolean inclusive = "inclusive".equals(attr(child(options, "statistics"), "quartileMethod"));
            boolean outliers = flag(visible, "outliers", true);
            boolean inner = flag(visible, "nonoutliers", true);
            boolean marker = flag(visible, "meanMarker", true);
            boolean connect = flag(visible, "meanLine", false);
            // 取共同分类轴，按点的原始索引对应。后续序列拥有独立缓存，标签可能与轴上的文字不同。
            var groups = new TreeMap<Integer, List<Double>>();
            series.values().forEach((index, value) -> {
                int category = indices.get(data.categories.get(index));
                groups.computeIfAbsent(category, k -> new ArrayList<>()).add(value);
            });
            var color = new Color(Integer.parseInt(series.fill().rgb(), 16));
            String ink = "%02X%02X%02X".formatted(Math.round(color.getRed() * .8f),
                    Math.round(color.getGreen() * .8f), Math.round(color.getBlue() * .8f));
            for (var entry : groups.entrySet()) {
                var group = entry.getValue();
                group.sort(null);
                double q1 = quartile(group, .25, inclusive);
                double median = quartile(group, .5, inclusive);
                double q3 = quartile(group, .75, inclusive);
                double fence = (q3 - q1) * 1.5;
                double min = median, max = median;
                var points = new ArrayList<Double>();
                for (double value : group) {
                    boolean outside = value < q1 - fence || value > q3 + fence;
                    if (!outside) {
                        min = Math.min(min, value);
                        max = Math.max(max, value);
                    }
                    if (outside ? outliers : inner) points.add(value);
                }
                double mean = group.stream().mapToDouble(Double::doubleValue).average().orElseThrow();
                result.add(new Box(s, entry.getKey(), min, q1, median, q3, max, mean, marker, connect,
                        points, series.fill(), series.fill().withColor(ink)));
            }
        }
        return result;
    }

    static ChartAxis range(ChartData data, List<Box> boxes) {
        var range = new DoubleSummaryStatistics();
        for (var box : boxes) {
            range.accept(box.low());
            range.accept(box.high());
            box.points().forEach(range::accept);
            if (box.marker() || box.connect()) range.accept(box.mean());
        }
        return ChartAxis.scale(data.yAxis, range.getMin(), range.getMax(), false);
    }

    static void boxes(ChartPlot plot, ChartArea.Axes axes, List<Box> boxes) {
        var axis = axes.values();
        int n = plot.data.series.size();
        float step = axes.slot();
        double gap = ChartData.numeric(attr(child(plot.data.xAxis, "catScaling"), "gapWidth"), 1d / 3);
        // 分类之间按 gapWidth 留白，同分类的系列之间留出一成间距，末端仅保留半个间距。
        float group = step / (float) (1 + Math.max(0, gap));
        float pitch = n == 1 ? group : group / (n - .05f);
        float dx = n == 1 ? group / 2 : pitch * .45f;
        // 与图形边框对齐到半个显示像素。极窄的分组仍留在自身范围内。
        float inset = Math.min(.375f, Math.min(dx, (step - group) / 2));
        float cap = dx * .3f;
        float previousX = 0, previousMean = 0;
        int previous = -1;
        for (var box : boxes) {
            var ink = box.outline();
            float x = axes.category(box.category()) - group / 2 + box.series() * pitch + dx - inset;
            float top = axes.value(box.q3()), bottom = axes.value(box.q1());
            float a = axes.value(box.high()), b = axes.value(box.low());
            plot.line(x, a, x, b, ink, .75f);
            if (visible(axis, box.high())) plot.line(x - cap, a, x + cap, a, ink, .75f);
            if (visible(axis, box.low())) plot.line(x - cap, b, x + cap, b, ink, .75f);
            plot.rect(x - dx, Math.min(top, bottom), dx * 2, Math.abs(bottom - top), box.fill(), ink, .75f);
            if (visible(axis, box.median())) {
                float y = axes.value(box.median());
                plot.line(x - dx, y, x + dx, y, ink, .75f);
            }
            for (double value : box.points()) {
                if (visible(axis, value)) plot.dot(x, axes.value(value), 1.5f, box.fill(), ink);
            }
            float mean = axes.value(box.mean());
            if (box.marker() && visible(axis, box.mean())) {
                plot.line(x - 3, mean - 3, x + 3, mean + 3, ink, .75f);
                plot.line(x - 3, mean + 3, x + 3, mean - 3, ink, .75f);
            }
            if (box.connect() && previous == box.series()) {
                plot.line(previousX, previousMean, x, mean, ink, .75f);
            }
            previous = box.series();
            previousX = x;
            previousMean = mean;
        }
    }

    private static boolean visible(ChartAxis axis, double v) {
        return v >= axis.low() && v <= axis.high();
    }

    // QUARTILE.INC 与 EXC 采用不同的百分位位置，在相邻观测值间线性插值。
    private static double quartile(List<Double> values, double fraction, boolean inclusive) {
        double index = inclusive ? (values.size() - 1) * fraction : (values.size() + 1) * fraction - 1;
        index = Numbers.clamp(index, 0, values.size() - 1);
        int i = (int) index;
        double a = values.get(i), b = values.get(Math.min(i + 1, values.size() - 1));
        return a + (b - a) * (index - i);
    }

    private static final Pattern NUMBER = Pattern.compile("[+\\-−]?\\p{Nd}++(?:[.,]\\p{Nd}++)*+%?");

    // 矩形树图和旭日图都允许单词中间换行，但数值（含符号和小数部分）要整组保留。
    // 装不下时由调用方决定缩排还是隐藏整个标签，不能只留下数值的前半段。
    static List<String> labelLines(String text, float size, float room, int limit) {
        var lines = new ArrayList<String>();
        var number = NUMBER.matcher(text);
        int start = 0;
        while (start < text.length()) {
            if (lines.size() >= limit) return List.of();
            int end = start;
            float used = 0;
            while (end < text.length()) {
                int next = number.region(end, text.length()).lookingAt() ? number.end()
                        : end + Character.charCount(text.codePointAt(end));
                for (int i = end; i < next;) {
                    int cp = text.codePointAt(i);
                    used += advance(cp) * size;
                    i += Character.charCount(cp);
                }
                if (used > room) break;
                end = next;
            }
            if (end == start) return List.of();
            var line = text.substring(start, end).strip();
            if (!line.isEmpty()) lines.add(line);
            start = end;
            while (start < text.length() && text.charAt(start) == ' ') start++;
        }
        return lines;
    }

    // 读取图表时只有字体族名。按常用办公字体的字符宽度估算换行，PDF 绘制时再按实际字形度量居中。
    static float advance(int cp) {
        if (cp >= 0x2e80) return 1;
        if (" ilIj.,:'".indexOf(cp) >= 0) return .225f;
        if (cp == 'M') return .86f;
        if ("wmW".indexOf(cp) >= 0) return .80f;
        if ("t-".indexOf(cp) >= 0) return .33f;
        if (cp == 'r') return .35f;
        if (cp == 'f') return .305f;
        if ("Lscz".indexOf(cp) >= 0) return .42f;
        if (cp == 'S') return .46f;
        if (cp == 'a') return .48f;
        if (cp == 'e') return .50f;
        if (cp == 'B') return .54f;
        if ("bhdnpqu".indexOf(cp) >= 0) return .53f;
        return .51f;
    }

    static final class HierarchyLabels {
        private final String series;
        private final boolean value;
        private final Set<Integer> hidden = new HashSet<>();
        final boolean category;

        HierarchyLabels(ChartData data) {
            var first = Lists.first(data.series);
            var labels = child(first.spec(), "dataLabels");
            var show = child(labels, "visibility");
            category = labels != null && flag(show, "categoryName", true);
            value = labels != null && flag(show, "value", false);
            series = labels != null && flag(show, "seriesName", false) ? first.name() : "";
            for (var entry : children(labels)) {
                if (entry.getLocalName().equals("dataLabelHidden")) hidden.add(number(attr(entry, "idx"), -1));
            }
        }

        String text(Node node) {
            if (!node.children.isEmpty()) return category ? node.label : "";
            if (hidden.contains(node.index)) return "";
            var label = new StringJoiner(", ");
            if (!series.isBlank()) label.add(series);
            if (category) label.add(node.label);
            if (value) label.add(ChartPlot.numberLabel(node.weight));
            return label.toString();
        }
    }

    static final class Node {
        final String label;
        final LinkedHashMap<String, Node> children = new LinkedHashMap<>();
        double weight;
        Ink color;
        double angle;
        int depth, index;

        Node(String label) { this.label = label; }

        List<Node> byWeight(boolean reverseTies) {
            var ordered = new ArrayList<>(children.values());
            if (reverseTies) Collections.reverse(ordered);
            ordered.sort(Comparator.comparingDouble((Node n) -> n.weight).reversed());
            return ordered;
        }
    }

    static Node hierarchy(ChartData data) {
        var levels = data.hierarchy;
        var root = new Node("");
        var colors = Lists.first(levels).values().stream().distinct().count();
        var series = Lists.first(data.series);
        for (var item : series.values().entrySet()) {
            double weight = item.getValue();
            if (weight <= 0) continue;
            var parent = root;
            for (var level : levels) {
                var key = level.get(item.getKey());
                if (key == null || key.isBlank()) break;
                var node = parent.children.computeIfAbsent(key, Node::new);
                if (node.color == null) {
                    node.color = parent == root
                            ? series.fill().withColor(data.palette(parent.children.size() - 1, (int) colors)) : parent.color;
                    node.depth = parent.depth + 1;
                    node.index = item.getKey();
                }
                if (parent == root) root.weight += weight;
                node.weight += weight;
                parent = node;
            }
        }
        return root;
    }
}

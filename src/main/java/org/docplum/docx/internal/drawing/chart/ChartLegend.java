package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.chart.ChartData.Ink;
import org.docplum.docx.internal.model.text.TextStyle;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 每个图例项与颜色、标记及其源索引一起排序。删除图例不改变系列、分类或缓存。 */
record ChartLegend(int index, String name, Ink color, ChartData.Series series) {
    ChartData.Pen pen() { return series == null ? ChartData.Pen.NONE : series.keyPen(); }

    static List<ChartLegend> entries(ChartData data, ChartEx.Node root, Chart3D surface) {
        var hidden = new HashSet<Integer>();
        for (var item : children(child(data.chart, "legend"))) {
            if ("legendEntry".equals(item.getLocalName()) && on(child(item, "delete"))) {
                hidden.add(number(val(child(item, "idx")), -1));
            }
        }
        var entries = new ArrayList<ChartLegend>();
        if (root != null) {
            for (var item : root.children.values()) {
                entries.add(new ChartLegend(entries.size(), item.label, item.color, null));
            }
        } else if (data.kind.equals("waterfall")) {
            var names = List.of("Increase", "Decrease", "Total");
            for (int i = 0; i < names.size(); i++) {
                entries.add(new ChartLegend(i, names.get(i), new Ink(data.palette(i, names.size())), null));
            }
        } else if (surface != null) {
            surface.legend(entries);
        } else if (data.radial()) {
            var series = Lists.first(data.series);
            data.categories.forEach((key, name) ->
                    entries.add(new ChartLegend(key, name, data.sectorColor(series, key), null)));
        } else {
            for (var s : data.extended ? data.series : data.legendSeries) {
                entries.add(new ChartLegend(s.index(), s.legendName(), s.keyInk(), s));
            }
        }
        entries.removeIf(item -> hidden.contains(item.index));
        return List.copyOf(entries);
    }

    enum Frame { SINGLE, AUTO, FIXED }

    /** 行列顺序由源图例给出。每列使用该列最长一项的实际宽度，各行等距，色键对齐第一行。 */
    record Grid(List<List<String>> captions, float[] columns, int lines, float width) {
        int rows() { return Numbers.ceilDiv(captions.size(), columns.length); }
    }

    static Grid measure(List<ChartLegend> items, ChartText lettering, TextStyle text,
                        float prefix, float gap, float available, boolean side, boolean wrap, Frame frame) {
        var captions = new ArrayList<List<String>>(items.size());
        float[] widths = new float[items.size()];
        float longest = 0, total = -gap;
        int lines = 1;
        for (int i = 0; i < items.size(); i++) {
            String name = items.get(i).name();
            var parts = frame == Frame.SINGLE ? ChartText.cachedLines(name)
                    : lettering.cellLines(name, text, available - prefix, false, wrap);
            captions.add(parts);
            lines = Math.max(lines, parts.size());
            for (var part : parts) widths[i] = Math.max(widths[i], prefix + lettering.width(part, text));
            total += widths[i] + gap;
            longest = Math.max(longest, widths[i]);
        }
        if (side) return new Grid(captions, new float[]{longest}, lines, longest);
        if (frame == Frame.SINGLE || total + (frame == Frame.FIXED ? 0 : gap) <= available || items.size() == 1) {
            return new Grid(captions, widths, lines, total);
        }
        // 一行摆不下时，以最长项确定并排列数，再收回短列用不到的空间。
        int count = Numbers.clamp((int) ((available + gap) / (longest + gap)), 1, widths.length);
        float[] columns = new float[count];
        for (int i = 0; i < widths.length; i++) columns[i % count] = Math.max(columns[i % count], widths[i]);
        float block = gap * (count - 1);
        for (float column : columns) block += column;
        return new Grid(captions, columns, lines, block);
    }
}

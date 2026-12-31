package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.docplum.docx.internal.model.Chart.Align.MIDDLE;
import static org.docplum.docx.internal.ooxml.Xml.*;

/** 以图表缓存为准。普通列代表增量，标为小计的列从零开始，并重置后续列的基数。 */
final class Waterfall {
    private record Bar(int index, double start, double end, double value, int kind) {}
    private final List<Bar> bars = new ArrayList<>();
    private final ChartData.Series series;
    private final boolean connectors;
    private final double gap;
    final ChartAxis axis;

    Waterfall(ChartData data, List<Integer> keys) {
        series = Lists.first(data.series);
        var layout = child(series.spec(), "layoutPr");
        connectors = ChartEx.flag(child(layout, "visibility"), "connectorLines", true);
        gap = Math.max(0, ChartData.numeric(attr(child(data.xAxis, "catScaling"), "gapWidth"), 1d / 3));
        var totals = new HashSet<Integer>();
        for (var idx : children(child(layout, "subtotals"))) {
            if (idx.getLocalName().equals("idx")) totals.add(number(val(idx), -1));
        }
        double running = 0, min = 0, max = 0;
        for (int i : keys) {
            boolean total = totals.contains(i);
            double value = series.values().getOrDefault(i, 0d);
            double start = total ? 0 : running;
            double next = start + value;
            if (!Double.isFinite(next)) next = start;
            bars.add(new Bar(i, start, next, value, total ? 2 : value < 0 ? 1 : 0));
            min = Math.min(min, next);
            max = Math.max(max, next);
            running = next;
        }
        axis = ChartAxis.scale(data.yAxis, min, max, false);
    }

    void draw(ChartPlot plot, ChartArea.Axes axes) {
        var labels = child(series.spec(), "dataLabels");
        var hidden = new HashSet<Integer>();
        for (var label : children(labels)) {
            if (label.getLocalName().equals("dataLabelHidden")) hidden.add(number(attr(label, "idx"), -1));
        }
        float slot = axes.slot();
        float width = (float) (slot / (1 + gap));
        float previous = 0;
        for (int i = 0; i < bars.size(); i++) {
            var bar = bars.get(i);
            float center = axes.category(i);
            float x = center - width / 2;
            float start = axes.value(bar.start()), end = axes.value(bar.end());
            if (connectors && i > 0 && slot > width) {
                plot.line(center - slot + width / 2, previous, x, previous, new ChartData.Ink("D9D9D9"), .75f);
            }
            var color = series.color(bar.index(), series.fill().withColor(plot.data.palette(bar.kind(), 3)));
            plot.dataPoint(x, Math.min(start, end), width, Math.abs(end - start), color);
            if (labels != null && !hidden.contains(bar.index())) label(plot, axes.area(), labels, bar, center, start, end, slot);
            previous = end;
        }
    }

    private void label(ChartPlot plot, ChartArea area, Element labels, Bar bar, float x, float start, float end, float width) {
        var show = child(labels, "visibility");
        var parts = new ArrayList<String>();
        if (ChartEx.flag(show, "seriesName", false)) parts.add(series.name());
        if (ChartEx.flag(show, "categoryName", false)) parts.add(plot.data.categories.get(bar.index()));
        if (ChartEx.flag(show, "value", true)) parts.add(axis.label(bar.value()));
        String label = String.join(", ", parts);
        float pt = plot.size;
        boolean up = end < start;
        float y;
        boolean inside = start != end;
        switch (attr(labels, "pos")) {
            case "ctr" -> y = (start + end) / 2 + pt * .35f;
            case "inEnd" -> y = end + pt * (up ? 1.13f : -.44f);
            case "inBase" -> y = start + pt * (up ? -.44f : 1.13f);
            default -> {
                inside = false;
                y = end + pt * (up ? -.44f : 1.13f);
                y = Numbers.clamp(y, area.top() + pt, area.bottom() + pt);
            }
        }
        plot.label(label, x, y, pt, plot.labelInk(inside), MIDDLE, 0, width * .96f);
    }
}

package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.chart.ChartData.Ink;
import org.docplum.docx.internal.drawing.chart.ChartData.Series;
import org.docplum.docx.internal.model.text.TextStyle;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.model.Chart.Align.MIDDLE;
import static org.docplum.docx.internal.model.Chart.Align.START;
import static org.docplum.docx.internal.ooxml.Xml.*;

/** 图表下方的数据表。先按图例键、系列名和分类的实际行数分配高度，再定稿上方坐标轴。 */
record ChartTable(TextStyle style, float names, float symbol, float top, float bottom, float header, Columns columns,
                  List<List<String>> titles, List<Row> rows) {
    record Row(Series series, List<String> lines, float height) {}

    // 数值轴的横坐标，按图幅原点计。手动轴题只排除会与刻度文字相交的那一段。
    record Axis(ChartArea area, Chart3D.Cluster cluster, float minimum, float before, float after) {
        Axis(ChartArea area, Chart3D.Cluster cluster, float minimum) { this(area, cluster, minimum, 0, 0); }

        Axis exclude(float start, float end) { return new Axis(area, cluster, minimum, start, end); }

        private Columns columns(float names) {
            float limit = area.right() - area.width() * .42f;
            float x = Math.min(limit, Math.max(minimum, area.left() + names));
            float reserved = x - area.left();
            if (x > before && after > 0 && after <= limit) {
                x = Math.max(x, after);
                reserved = Math.max(reserved, after);
            }
            // 三维的指定位置可以吃掉外边距。表格本身和轴题留出的净空不可占用。
            float width = area.right() - x;
            if (cluster != null) width = cluster.frontWidth(width, area.height(), reserved);
            return new Columns(x, reserved, width);
        }
    }

    record Columns(float start, float minimum, float width) {}

    private static final float PITCH = 1.22f;

    static ChartTable layout(ChartPlot plot, Element table, TextStyle text, float symbolEm,
                             float bottom, Axis axis, boolean dates, boolean classic) {
        boolean wrap = !"none".equals(attr(child(child(table, "txPr"), "bodyPr"), "wrap"));
        float key = on(child(table, "showKeys")) ? symbolEm : 0;
        boolean border = !classic && on(child(table, "showHorzBorder"));
        var space = new Space(plot, bottom, axis, key, dates, wrap, border);
        float room = (bottom - axis.area.top()) * .6f;
        var natural = space.measure(text);
        if (natural.bottom - natural.top <= room) return natural;
        // 小图不能让表头吞掉整张图。用统一字号重新分行，数值、系列名和表头共享此结果。
        float low = 0, high = 1;
        ChartTable best = null;
        for (int i = 0; i < 6; i++) {
            float scale = (low + high) / 2;
            var candidate = space.measure(text.scaled(scale));
            if (candidate.bottom - candidate.top > room) high = scale;
            else {
                best = candidate;
                low = scale;
            }
        }
        return best != null ? best : space.measure(text.scaled(room / (bottom - natural.top)));
    }

    private record Space(ChartPlot plot, float bottom, Axis axis, float key,
                         boolean dates, boolean wrap, boolean horizontal) {
        ChartTable measure(TextStyle text) {
            float pt = text.size();
            // 先按系列名预算分行，再把实际未使用的宽度归还给所有数据列。
            float cap = Math.min(plot.width * .32f, axis.area.width() * .4f);
            float symbol = Math.min(key * pt, cap / 2);
            float inset = Math.min(cap, .35f * pt + (symbol > 0 ? symbol + .2f * pt : 0));
            float limit = Math.max(.1f, cap - inset);
            float names = 0;
            float height = 0;
            var rows = new ArrayList<Row>();
            for (var series : plot.data.series) {
                var lines = plot.lettering.cellLines(series.legendName(), text, limit, false, wrap);
                for (var line : lines) names = Math.max(names, inset + plot.lettering.width(line, text));
                float advance = rowHeight(lines.size(), pt, horizontal);
                rows.add(new Row(series, lines, advance));
                height += advance;
            }
            names = Math.min(names + (symbol > pt ? .2f : symbol > 0 ? .5f : .35f) * pt, cap);
            var columns = axis.columns(names);
            float axisWidth = columns.width();
            float slot = axisWidth / plot.keys.size();
            // 仅三维指定框内的表头先扣系列列试排，绘制仍对齐前轴。
            float preview = axis.cluster != null && axis.cluster.fixed() ? (axisWidth - names) / plot.keys.size() : slot;
            var titles = new ArrayList<List<String>>();
            int count = 1;
            float span = Math.max(.1f, dates ? slot : slot - pt * .4f);
            for (var category : plot.data.categories.values()) {
                var parts = plot.lettering.cellLines(category, text, span, dates, wrap);
                if (wrap && !dates && preview > pt && preview < slot && parts.size() == 1) {
                    // 试排宽度仅用于选择词间断点。实际列宽容得下的单词不拆成单个字母。
                    parts = plot.lettering.wrap(Lists.first(parts), text, preview - pt * .6f);
                }
                titles.add(parts);
                count = Math.max(count, parts.size());
            }
            float header = rowHeight(count, pt, horizontal);
            return new ChartTable(text, names, symbol, bottom - height - header, bottom, header,
                    columns, List.copyOf(titles), List.copyOf(rows));
        }
    }

    // 有横边框时按边框内距留白，多行只增加行距，上下留白仅计一次。
    private static float rowHeight(int lines, float pt, boolean border) {
        return lines * PITCH * pt + (border ? Math.min(3.375f, .5f * pt) : .3f * pt);
    }

    ChartTable at(float y) {
        return y == top ? this : new ChartTable(style, names, symbol, y, y + (bottom - top), header, columns, titles, rows);
    }

    void draw(ChartPlot plot, Element table, float left, float right, CategoryAxis categories) {
        float pt = style.size(), start = left - names;
        int cols = titles.size();
        float y = top + header, dx = (right - left) / cols;
        java.util.function.IntToDoubleFunction center = i -> left + (float) categories.columnCenter(i) * dx;
        var edge = plot.data.lineInk(table, new Ink(plot.tableEdge()));
        boolean vertical = on(child(table, "showVertBorder"));
        boolean horizontal = on(child(table, "showHorzBorder"));
        for (int i = 0; i < cols; i++) {
            var lines = titles.get(i);
            float base = baseline(top, header, lines.size());
            for (var line : lines) {
                plot.label(line, (float) center.applyAsDouble(i), base, style, MIDDLE, 0, dx);
                base += PITCH * pt;
            }
            if (vertical && i > 0) plot.line(left + dx * i, top, left + dx * i, bottom, edge, .5f);
        }
        if (vertical) plot.line(left, y, left, bottom, edge, .5f);
        if (horizontal) plot.line(left, y, right, y, edge, .5f);
        for (int j = 0; j < rows.size(); j++) {
            var row = rows.get(j);
            var series = row.series;
            float height = row.height;
            if (horizontal && j > 0) plot.line(start, y, right, y, edge, .5f);
            if (symbol > pt) {
                plot.line(start + .35f * pt, y + .8f * pt, start + .35f * pt + symbol, y + .8f * pt,
                        series.stroke(), series.weight());
            } else if (symbol > 0) {
                var pen = series.keyPen();
                plot.rect(start + .35f * pt, y + .5f * pt, symbol, symbol, series.keyInk(), pen.ink(), pen.weight());
            }
            float x = start + Math.min(names, symbol + (symbol > 0 ? .55f : .35f) * pt);
            float base = baseline(y, height, row.lines.size());
            for (var line : row.lines) {
                if (row.lines.size() == 1) plot.label(line, x, base, style, START, 0, Math.max(.1f, left - x));
                else plot.label(line, (x + left) / 2, base, style, MIDDLE, 0, Math.max(.1f, left - x));
                base += PITCH * pt;
            }
            float mid = baseline(y, height, 1);
            for (var point : series.samples().raw().entrySet()) {
                plot.label(series.format(point.getKey()).text(point.getValue()),
                        (float) center.applyAsDouble(plot.column(point.getKey())), mid, style, MIDDLE, 0, dx);
            }
            y += height;
        }
        if (on(child(table, "showOutline"))) {
            plot.line(left, top, right, top, edge, .5f);
            plot.line(right, top, right, bottom, edge, .5f);
            plot.line(right, bottom, start, bottom, edge, .5f);
            plot.line(start, bottom, start, top + header, edge, .5f);
            plot.line(start, top + header, left, top + header, edge, .5f);
            plot.line(left, top + header, left, top, edge, .5f);
        }
    }

    private float baseline(float y, float height, int lines) {
        return y + height / 2 + (.37f - (lines - 1) * PITCH / 2) * style.size();
    }
}


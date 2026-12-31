package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.model.text.TextStyle;
import org.w3c.dom.Element;

import java.util.List;

import static org.docplum.docx.internal.drawing.chart.ChartData.numeric;
import static org.docplum.docx.internal.model.Chart.Align.MIDDLE;
import static org.docplum.docx.internal.ooxml.Xml.child;
import static org.docplum.docx.internal.ooxml.Xml.val;

/** 纵轴题与倍率说明在同一坐标系内占位。旋转后文字沿纵向延伸，换行沿横向进给。 */
record ChartSideText(List<String> lines, TextStyle style, float length, float pitch, double dx, double dy) {
    static ChartSideText measure(ChartText font, String caption, TextStyle text, Element layout) {
        var lines = List.of(caption.split("\\R", -1));
        float length = 0;
        for (var line : lines) length = Math.max(length, font.width(line, text));
        float step = lines.size() > 1 ? font.pitch(String.join(" ", lines), text) : 0;
        return new ChartSideText(lines, text, length, step, edge(layout, "x"), edge(layout, "y"));
    }

    private static double edge(Element layout, String axis) {
        return "edge".equals(val(child(layout, axis + "Mode")))
                ? numeric(val(child(layout, axis)), Double.NaN) : Double.NaN;
    }

    float extra() { return pitch * (lines.size() - 1); }
    boolean fixedX() { return Double.isFinite(dx); }
    float baseline(float width) { return (float) (width * dx) + 1.5f + ChartPlot.titleAscent(style); }

    private record Placed(ChartSideText text, float x, float y, float limit) {
        float half() { return .5f * Math.min(text.length, limit); }
        float left() { return x - text.style.size() * .85f; }
        float right() {
            // 空段参与框的宽度预算，但它的空白可以容纳相邻的轴题。
            int end = text.lines.size() - 1;
            while (end > 0 && text.lines.get(end).isBlank()) end--;
            return x + text.style.size() * .25f + text.pitch * end;
        }

        void draw(ChartPlot plot) {
            float at = x;
            for (var line : text.lines) {
                plot.label(line, at, y, text.style, MIDDLE, -90, limit);
                at += text.pitch;
            }
        }

        // 只移动自动坐标。先沿原轴寻找足够的净空，短轴再利用标题列的横向余量。
        Placed beside(Placed unit, ChartArea area, float low, float high) {
            if (left() >= unit.right() || right() <= unit.left()
                    || Math.abs(y - unit.y) >= half() + unit.half()) return this;
            float space = Math.min(text.style.size(), unit.text.style.size()) * .2f;
            if (!Double.isFinite(text.dy)) {
                float after = unit.y + unit.half() + space;
                float before = unit.y - unit.half() - space;
                if (after + 2 * half() <= area.bottom()) return new Placed(text, x, after + half(), limit);
                if (before - 2 * half() >= area.top()) return new Placed(text, x, before - half(), limit);
            }
            if (!text.fixedX()) {
                float shift = unit.left() - right() - space;
                if (left() + shift >= low) return new Placed(text, x + shift, y, limit);
                shift = unit.right() - left() + space;
                if (right() + shift <= high) return new Placed(text, x + shift, y, limit);
            }
            return this;
        }
    }

    private Placed place(ChartPlot plot, ChartArea area, float x, boolean unit) {
        float limit = Math.max(0, area.height());
        float y = unit ? area.top() + .5f * style.size() + Math.min(limit, length) / 2 : (area.top() + area.bottom()) / 2;
        float inset = 0;
        if (fixedX() && plot.width > style.size() + 3) {
            inset = 1.5f;
            x = baseline(plot.width);
        }
        if (Double.isFinite(dy) && plot.height > 6) {
            limit = Math.min(limit, plot.height - 6);
            float half = Math.min(limit, length) / 2;
            y = Numbers.clamp((float) (plot.height * dy) + 3, 3, Math.max(3, plot.height - 3 - half * 2)) + half;
        }
        if (unit || inset > 0) {
            float minX = inset + .8f * style.size();
            x = Numbers.clamp(x, minX, Math.max(minX, plot.width - inset - .2f * style.size() - extra()));
        }
        return new Placed(this, x, y, limit);
    }

    static void draw(ChartPlot plot, ChartArea area, ChartSideText title, ChartSideText units, float x, float ticks) {
        var unit = units == null ? null : units.place(plot, area, x, true);
        if (title != null) {
            var heading = title.place(plot, area, x, false);
            if (unit != null) heading = heading.beside(unit, area, plot.rightAxis ? area.right() + ticks : 0,
                    plot.rightAxis ? plot.width : area.left() - ticks);
            heading.draw(plot);
        }
        if (unit != null) unit.draw(plot);
    }
}


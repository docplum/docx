package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.chart.ChartEx.Node;

import org.w3c.dom.Element;

import java.util.ArrayDeque;

import static org.docplum.docx.internal.model.Chart.Align.MIDDLE;
import static org.docplum.docx.internal.ooxml.Xml.attr;
import static org.docplum.docx.internal.ooxml.Xml.child;
import static org.docplum.docx.internal.ooxml.Xml.find;
import static org.docplum.docx.internal.ooxml.Xml.number;

/** 旭日图。层级决定半径，节点占全图的比重决定扇区角度。 */
final class Sunburst {
    private final ChartPlot plot;
    private final ChartEx.HierarchyLabels labels;
    private final float cx, cy, ring, size, room, padding, pitch;
    private final String color;

    Sunburst(ChartPlot plot) {
        this.plot = plot;
        labels = new ChartEx.HierarchyLabels(plot.data);
        cx = (plot.left + plot.right) / 2;
        cy = (plot.top + plot.bottom) / 2;
        ring = Math.min(plot.bottom - plot.top, plot.right - plot.left) / (2 * (plot.data.hierarchy.size() + 1));
        var style = child(plot.data.style, "dataLabel");
        var body = child(style, "bodyPr");
        var direct = child(child(Lists.first(plot.data.series).spec(), "dataLabels"), "txPr");
        size = ChartText.textSize(direct, ChartText.textSize(style, plot.size * 17 / 18));
        pitch = size * 1.22f;
        room = ring - inset(body, "lIns", 38100) - inset(body, "rIns", 38100);
        padding = inset(body, "tIns", 19050) + inset(body, "bIns", 19050);
        color = plot.data.styles.drawingColor(child(find(direct, "defRPr"), "solidFill"),
                plot.data.styles.drawingColor(child(style, "fontRef"), "FFFFFF"));
    }

    private static float inset(Element body, String side, int standard) {
        return Math.max(0, number(attr(body, side), standard)) / 12700f;
    }

    void draw(Node root) {
        var pending = new ArrayDeque<Node>();
        pending.add(root);
        while (!pending.isEmpty()) {
            var node = pending.removeFirst();
            if (node != root) {
                float inner = ring * node.depth;
                double span = (2 * Math.PI) * (node.weight / root.weight);
                plot.slice(cx, cy, inner, inner + ring, node.angle, span, node.color);
                label(labels.text(node), inner, span, node.angle + span / 2);
            }
            // 顺时针按权重降序排，同权重从末项开始。文字按原始树顺序输出。
            if (node.children.isEmpty()) continue;
            double angle = node.angle;
            for (var child : node.byWeight(true)) {
                child.angle = angle;
                angle += (2 * Math.PI) * (child.weight / root.weight);
            }
            var children = node.children.values().toArray(Node[]::new);
            for (int i = children.length - 1; i >= 0; i--) pending.addFirst(children[i]);
        }
    }

    private void label(String text, float inner, double span, double mid) {
        if (text.isBlank() || room <= 0) return;
        // 径向文本框靠近内圈的一边最窄。用两条半径与内圈切线的交点确定可用高度。
        double clear = inner - .75;
        double space = 2 * clear * (span >= Math.PI ? 1 : Math.tan(span / 2));
        space -= padding;
        if (space < pitch) return;
        var lines = ChartEx.labelLines(text, size, room, (int) (space / pitch));
        if (lines.isEmpty()) return;
        // 防止紧贴弧边的文字被描边截断，保留一个 300 dpi 像素的余量。
        for (var line : lines) {
            if (line.codePoints().mapToDouble(ChartEx::advance).sum() * size > room - .24f) return;
        }
        float angle = (float) Math.toDegrees(mid) - 90;
        if (angle > 90) angle -= 180;
        float distance = inner + ring / 2;
        float x = cx + distance * (float) Math.sin(mid), y = cy - distance * (float) Math.cos(mid);
        float dx = (float) -Math.sin(Math.toRadians(angle)), dy = (float) Math.cos(Math.toRadians(angle));
        for (int i = 0; i < lines.size(); i++) {
            float offset = (i - (lines.size() - 1) / 2f) * pitch + size * .35f;
            plot.label(lines.get(i), x + offset * dx, y + offset * dy, size, color, MIDDLE, angle, room);
        }
    }
}

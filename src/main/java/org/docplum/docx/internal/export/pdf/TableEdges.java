package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.layout.table.BorderRules;
import org.docplum.docx.internal.model.Model.Edge;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;

/** 共边在相邻两行同页时合并。试放和绘制各自持有待定边，使用相同的相邻关系与页尾结算。 */
final class TableEdges {
    private final PdfBorders.Stroke stroke;

    TableEdges(PdfBorders.Stroke stroke) { this.stroke = stroke; }

    void border(float x1, float y1, float x2, float y2, Edge edge) throws IOException {
        stroke.draw(x1, y1, x2, y2, edge);
    }

    // 下一行可能另起一页或一栏。等到遇到相邻上边才画共边，页尾仍用上行自己的下边。
    private record Horizontal(float left, float right, float top, Edge edge, int order) {
        void draw(TableEdges canvas) throws IOException {
            float y = top + edge.width() / 2;
            canvas.border(left, y, right, y, edge);
        }
    }

    private final Map<BorderRules.Part, Horizontal> tableLines = new java.util.IdentityHashMap<>();
    private int lineOrder;

    void joint(BorderRules.Part part, float x1, float x2, float start, float rowY,
               boolean top, Edge original) throws IOException {
        var previous = tableLines.remove(part);
        if (previous != null && top && Math.abs(previous.left() - x1) < .01f
                && Math.abs(previous.top() - start) < .01f) {
            float y = start + part.edge().width() / 2;
            border(x1, y, x2, y, part.edge());
            return;
        }
        if (previous != null) previous.draw(this);
        if (top) new Horizontal(x1, x2, rowY, original, 0).draw(this);
        else tableLines.put(part, new Horizontal(x1, x2, start, original, lineOrder++));
    }

    void finish() throws IOException {
        if (tableLines.isEmpty()) return;
        // 不同行可能有值相同的 Part，仍按对象配对。未配到下沿的线按原绘制顺序结算，
        // 避免交点颜色和内容流次序依赖对象哈希。
        var pending = new ArrayList<>(tableLines.values());
        pending.sort(Comparator.comparingInt(Horizontal::order));
        for (var line : pending) line.draw(this);
        tableLines.clear();
    }
}

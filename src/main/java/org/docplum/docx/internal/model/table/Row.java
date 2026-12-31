package org.docplum.docx.internal.model.table;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.text.ParagraphStyle;

import java.util.List;

/** 表行及其跨页约束。 */
public record Row(List<Cell> cells, int before, int after, float afterWidth, String alignment, boolean header, float height, boolean exact, boolean cantSplit,
                  float top, float bottom, float topRule, float bottomRule, float spacing, CellFill spacingFill, Paragraph continuation, ParagraphStyle mergedLead) {
    // 分离格网的外侧，从格框到表框占两份行内间距。
    public float edgeGap() { return 2 * spacing; }

    // 无格间距时，首格文字的左边距包含贴在表格左沿的半条边线。
    public float touchingInset() {
        if (spacing != 0 || cells.isEmpty()) return 0;
        var cell = Lists.first(cells);
        return Math.min(cell.padding().left(), cell.borders().left().width() / 2);
    }

    public Row withCells(List<Cell> replacement) {
        return new Row(replacement, before, after, afterWidth, alignment, header, height, exact, cantSplit,
                top, bottom, topRule, bottomRule, spacing, spacingFill, continuation, mergedLead);
    }

    public Row asHeader() {
        return header ? this : new Row(cells, before, after, afterWidth, alignment, true, height, exact, cantSplit,
                top, bottom, topRule, bottomRule, spacing, spacingFill, continuation, mergedLead);
    }

    // 表格整行的分页控制由第一格的首段决定，不能把其他格的属性提升到整行。
    private ParagraphStyle firstStyle() {
        if (cells.isEmpty() || Lists.first(cells).column() != before) return mergedLead;
        var first = Lists.first(cells).blocks();
        return !first.isEmpty() && Lists.first(first) instanceof Paragraph p ? p.style() : null;
    }
    public float pageTopRule() {
        float top = 0;
        for (var cell : cells) top = Math.max(top, cell.borders().pageTop().width());
        return top;
    }
    public boolean keepNext() { return firstStyle() != null && firstStyle().keepNext(); }
    public boolean pageBefore() { return firstStyle() != null && firstStyle().pageBefore(); }
}

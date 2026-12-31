package org.docplum.docx.internal.layout.paragraph;

import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphBorders;

import java.util.List;
import java.util.Objects;

/** 相邻段落的上下文间距及连续边框判定。 */
public final class ParagraphSpacing {
    private ParagraphSpacing() {}

    static boolean suppress(Paragraph p, List<Block> blocks, int neighbor) {
        return p.style().contextual() && neighbor >= 0 && neighbor < blocks.size()
                && blocks.get(neighbor) instanceof Paragraph other
                && p.style().styleId().equals(other.style().styleId());
    }
    public static float before(Paragraph p, List<Block> blocks, int index) {
        float value = suppress(p, blocks, index - 1) ? 0 : p.style().before();
        // 只在分页符与标记共用行框时省去纯分页段的段前距。分排的标记在新页结算段距。
        if (value > 0 && p.pageStart().sharedMark()) value = 0;
        if (index > 0 && blocks.get(index - 1) instanceof Paragraph previous) {
            // §17.3.1.9 合并段距时从较大值扣去被抑制的段后距。
            // 段距相加时两端各自结算，前段取消段后距不抵扣本段的段前距。
            if (!p.style().addSpacing() && value > 0 && suppress(previous, blocks, index)) {
                value = Math.max(0, value - previous.style().requestedAfter());
            }
            // 独立图文框已单独占高。格内各段同处一条文字流，跨越框边界时分别保留前后段距。
            if (Objects.equals(previous.style().frame(), p.style().frame())
                    && (p.style().addSpacing() || !Objects.equals(previous.style().cellFrame(), p.style().cellFrame()))) {
                value += after(previous, blocks, index - 1);
            }
        }
        return value;
    }

    public static float after(Paragraph p, List<Block> blocks, int index) {
        // 隐藏的段落标记不能把文字并入表格，但也不在同一文流的表前留段后距。
        // 定位表有独立的锚点，不能据它省去正文的间距。
        if (p.base().hidden() && index + 1 < blocks.size() && blocks.get(index + 1) instanceof Table table
                && table.position() == null && Objects.equals(p.style().frame(), table.frame())) return 0;
        return suppress(p, blocks, index + 1) ? 0 : p.style().after();
    }

    public static boolean joins(List<Block> blocks, int index) {
        if (index < 1 || index >= blocks.size() || !(blocks.get(index - 1) instanceof Paragraph first)
                || !(blocks.get(index) instanceof Paragraph second)) return false;
        var a = first.style();
        var b = second.style();
        return !b.pageBefore() && Objects.equals(a.frame(), b.frame())
                && Math.abs(a.frameLeft() - b.frameLeft()) < .001f && Math.abs(a.right() - b.right()) < .001f
                && a.borders().sameFrame(b.borders()) && (!a.borders().equals(ParagraphBorders.NONE)
                || !a.shading().isEmpty() && a.shading().equals(b.shading())) && second.leadingPages() == 0;
    }
}

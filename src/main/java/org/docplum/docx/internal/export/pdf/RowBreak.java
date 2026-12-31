package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.model.Model.Break;

/** 已通过的断点。源行与上一段相抵后的余额随断点移动，目标栏决定是否保留。 */
record RowBreak(Break advance, float unpaid) {
    static final RowBreak NONE = new RowBreak(Break.LINE, 0);

    static RowBreak after(Band line, float previous) {
        return line.pageAfter() ? new RowBreak(line.advance(), line.remainingAtBreak(previous)) : NONE;
    }

    // 连续分页之间没有真实正文。零高断点不能消费上一段的段后距。
    static float trailing(Band line, float previous) {
        return line.leadingBreak() ? previous : line.after();
    }

    /** 本栏重试、已随续注换栏、尚须换栏和必须换页四者互斥。 */
    enum Target {
        HERE, WITH_NOTE, COLUMN, PAGE;

        static Target from(FloatingTables.Advance advance) {
            return advance == FloatingTables.Advance.PAGE ? PAGE : COLUMN;
        }

        static Target afterSplit(PageFootnotes.Placement notes) {
            return notes == PageFootnotes.Placement.CURRENT ? COLUMN : WITH_NOTE;
        }
    }

    Target target(PageFootnotes.Placement notes, boolean requirePage) {
        if (advance == Break.PAGE || requirePage) return Target.PAGE;
        if (advance == Break.COLUMN) return Target.COLUMN;
        return notes == PageFootnotes.Placement.CURRENT ? Target.HERE : Target.WITH_NOTE;
    }

    // 旧版自动行高可让出末行下方留白。已越过版心的零高分页符先自然换页。
    boolean standalone(BodyIndex index, Band line, boolean pastBottom) {
        return advance == Break.LINE && index.bareBreak(line) && !line.pageBefore()
                && (line.advance() == Break.PAGE || index.legacy && line.advance() == Break.COLUMN)
                && (!index.legacy || !pastBottom);
    }

    // 续注已经兑现的断点也同时结清其段前距。
    RowBreak remaining(PageFootnotes.Placement placed) {
        return placed.satisfies(advance) ? NONE : this;
    }

    boolean leavesSheet(boolean moreColumns) {
        return advance == Break.PAGE || advance == Break.COLUMN && !moreColumns;
    }

    // 整注延后到下一段前才放置时，只可兑现已结束段落请求的换页。
    // 段中强制分页（包括连续两个分页符之间的空行）仍是独立事件。
    RowBreak afterDeferred(PageFootnotes.Placement placed, ParagraphPlan.Binding next) {
        return next != null && next.ordinal() > 0 ? this : remaining(placed);
    }

    float columnBefore(BodyIndex index, Band source, float previous, boolean insidePage, float room) {
        if (advance != Break.LINE) {
            return !index.suppressBeforeAfterBreak && (index.legacy || advance == Break.COLUMN && insidePage)
                    ? unpaid : 0;
        }
        // 独立注段保留自己的段前距，不受上一条注的段后距折抵，也不能仅靠空白挤出整行。
        if (index.startsNote(source)) return source.before() + source.fitHeight() <= room + .01f ? source.before() : 0;
        // 新版在页内连续节自动换栏时只补差额。自然换页及旧版折叠首行间距。
        return !index.legacy && insidePage ? source.remainingBefore(previous) : 0;
    }
}

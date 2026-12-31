package org.docplum.docx.internal.model.drawing;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphBorders;

/** 固定行距下可连续借用的空行，或终止这段空白的单幅行内图。留白量由具体容器结算。 */
public record FixedPictureLine(DrawingRun picture) {
    private static final FixedPictureLine BLANK = new FixedPictureLine(null);

    private static boolean plain(Paragraph p) {
        var s = p.style();
        return s.rule().equals("exact") && s.line() > 0 && p.marker().isEmpty() && p.initial() == null
                && p.formInlines() == null && !s.floatingFrame() && s.borders().equals(ParagraphBorders.NONE)
                && s.shading().isEmpty() && !s.pageBefore();
    }

    // 固定行距的正文中，普通图片由行框裁切，画布、组合和形状可以画到前面的空白里。
    public static boolean bodyArt(Paragraph p) {
        if (p.inlines().size() != 1 || !(Lists.first(p.inlines()) instanceof DrawingRun run)
                || run.position() != 0 || !plain(p)) return false;
        var d = run.drawing();
        return (d instanceof Group || d instanceof Shape) && d.anchor() == null && d.height() > p.style().line();
    }

    public static FixedPictureLine of(Paragraph p) {
        if (!plain(p)) return null;
        if (p.inlines().isEmpty()) return BLANK;
        if (p.inlines().size() == 1 && Lists.first(p.inlines()) instanceof DrawingRun run
                && run.drawing() instanceof Picture pic && pic.anchor() == null && !pic.frame().clipAtLine()
                && run.position() == 0 && pic.height() > p.style().line()) return new FixedPictureLine(run);
        return null;
    }
}

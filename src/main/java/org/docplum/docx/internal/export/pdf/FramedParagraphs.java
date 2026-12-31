package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.Painter;
import org.docplum.docx.internal.layout.floating.TextWrap;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphFrame;

import java.io.IOException;
import java.util.List;

// 图文框的宽度决定内部折行。排版与绘制按同一页码、纸张和框高解析位置。
// 组合后的框本身不占正文行高，但要给后续文字保留环绕空间。
record FramedParagraphs(Block source, ParagraphFrame frame, float width, Box body, float left, float right, float side)
        implements Painter {
    @Override public void draw(PdfCanvas canvas, float x, float y) throws IOException {
        drawAt(canvas, y, 0);
    }

    Box shift(Box source, Point by) {
        if (by.x() == 0 && by.y() == 0) return source;
        return source.decorated(source.height(), (c, x, y) -> drawAt(c, y + by.y(), by.x()), source.leadingBelow());
    }

    private void drawAt(PdfCanvas canvas, float y, float dx) throws IOException {
        float at = frame.left(canvas.paper, width, canvas.oddPage) + dx;
        float top = frame.top(canvas.paper, height(), y, canvas.oddPage);
        if (!frame.exact() && frame.width() > 0) canvas.checkFrameBounds(at, top, width, body.height());
        if (frame.exact() && body.height() > frame.height()) {
            canvas.clipped(body, at, top, 0, top, canvas.paper.width(), frame.height());
        } else body.draw(canvas, at, top);
    }

    float height() { return frame.exact() ? frame.height() : Math.max(frame.height(), body.height()); }

    // 随文字移动的框按框高判断本栏能否容纳。纵向偏移和环绕距离只用于定位及避让，
    // 不能再次从可用高度中扣除。框本身仍不推进正文，留给后续文字在侧边排版。
    float fitHeight() {
        return followsText() ? height() : 0;
    }

    boolean followsText() { return frame.followsText(); }

    static FramedParagraphs wrapping(Box box) {
        return box.painter() instanceof FramedParagraphs group && group.frame.wrap() != null ? group : null;
    }

    // 绝对边界不随正文换栏而变。整行避让与窄边判定只属于目标栏，不能写回纸面边界。
    record Area(TextWrap.Exclusion bounds, float side, TextWrap.Exclusion footprint) implements PageExclusions.PaperArea {
        Area translated(Point by) {
            return new Area(bounds.translated(by.x(), by.y()), side, footprint.translated(by.x(), by.y()));
        }

        public TextWrap.Exclusion inColumn(float column, float available) {
            float a = bounds.left() - column, b = bounds.right() - column;
            // notBeside 只占与环绕区相交的栏。Word 以 twip 判断边界，右侧相接算入，
            // 左侧须伸入超过一个 twip。
            if (!bounds.wrap().allowsBeside() && Math.round(a * 20) <= Math.round(available * 20)
                    && Math.round(b * 20) > 1) {
                var zone = new TextWrap.Exclusion(0, available, bounds.top(), bounds.bottom());
                return bounds.includeTop() ? zone.includingTop() : zone;
            }
            // 旧版框侧至少留 1 英寸，新版留 1/4 英寸。左侧恰好达到阈值时仍绕到框下。
            if (a < available && b > 0) {
                if (a <= side + .01f) a = 0;
                if (available - b < side - .01f) b = available;
            }
            return new TextWrap.Exclusion(a, b, bounds.top(), bounds.bottom(), bounds.wrap(), List.of());
        }
    }

    Area area(Paper paper, float y, boolean odd) {
        float x = frame.left(paper, width, odd), top = frame.top(paper, height(), y, odd);
        // 物理框直接保留，回排核对碰撞时不从环绕外沿反推位置。
        var footprint = new TextWrap.Exclusion(x, x + width, top, top + height());
        // Word 的定高纸面框在上下相接处按前一缇判定。随文框用实际排文边界，
        // 自动高度仍保留内容实占和上下环绕的上沿。绘制坐标、裁切高度均不变。
        boolean fixed = !followsText();
        if (fixed && frame.exact()) top -= 1 / 20f;
        var pad = frame.wrap();
        var zone = new TextWrap.Exclusion(x - left - pad.left(), x + width + right + pad.right(),
                top - pad.top(), top + height() + pad.bottom(), pad, List.of());
        if (fixed && !frame.exact() && frame.fullLine()) zone = zone.includingTop();
        return new Area(zone, side, footprint);
    }

    TextWrap.Exclusion zone(Paper paper, float column, float available, float y, boolean odd) {
        return area(paper, y, odd).inColumn(column, available);
    }
}

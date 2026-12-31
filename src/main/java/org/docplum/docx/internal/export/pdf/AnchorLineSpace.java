package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PageExclusions.FloatingPicture;
import org.docplum.docx.internal.export.pdf.PdfLayout.AnchoredLine;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Keep;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Region;
import org.docplum.docx.internal.layout.floating.TextWrap.Clearance;
import org.docplum.docx.internal.model.Model.Drawing;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import static org.docplum.docx.internal.layout.floating.AnchorPosition.followsText;

/**
 * 空栏首行被自己的浮动对象推出版心时，换页会原样重现同一组约束。
 * 侧绕的整行让位已在行坐标中，上下环绕只给出待消费的距离。统一还原到文字的高度后，
 * 用图形实际底边决定是否能留页，用绕排底边决定行的位置。
 */
record AnchorLineSpace(Band measured, Band text, Clearance paid) {
    enum Outcome {
        FIT, NEXT, CONFLICT, MARGIN;

        void report(Set<String> warnings) {
            if (this == CONFLICT) warnings.add("浮图与锚点所在行无法同页容纳，保留原定位");
            if (this == MARGIN) warnings.add("浮图避让后的首行可能与页脚重叠或被纸边裁切");
        }
    }

    record Slot(Band line, float before, float atFoot, Outcome outcome) {}

    // 只归并与本栏相交的对象。未知的外沿会阻止借用页边，但不能抵消另一幅图已知的遮挡。
    private static final class Extents {
        boolean attached;
        boolean complete = true;
        float edge;
        float painted;

        void include(Drawing drawing, float bottom) {
            attached = true;
            if (!followsText(drawing)) return;
            edge = Math.max(edge, bottom);
            float ink = PageExclusions.paintBottom(drawing, bottom);
            if (Float.isFinite(ink)) painted = Math.max(painted, ink);
            else complete = false;
        }
    }

    static AnchorLineSpace of(Band line, ParagraphPlan.Binding binding) {
        var paid = binding == null ? Clearance.NONE : binding.row().displaced();
        var text = paid.height() == 0 ? line : line.withBox(withoutSideGap(line.box(), paid.height()));
        return new AnchorLineSpace(line, text, paid);
    }

    // 只有按原行框落位时，侧绕空白仍内嵌在行内。重选行底时已改由外部段距消费。
    float clearance(Band actual) { return actual == measured ? paid.height() : 0; }

    // 侧绕距离只内嵌在文字行。扣回时若平移整个外框，段落锚点就会被反向推到纸外。
    private static Box withoutSideGap(Box box, float amount) {
        if (!(box.painter() instanceof AnchoredLine a)) return box.offset(0, -amount);
        var layer = a.positioned(a.text().offset(0, -amount), a.paragraphShift(), a.lineShift(), a.advance());
        return box.decorated(Math.max(0, box.height() - amount), layer, box.leadingBelow());
    }

    // 旧版仅在本行被推到版心末尾时连同段锚一起移动。新版的行锚随文字移动，
    // 段锚则保留起点。版心末尾已重新结算侧绕和上下避让，两者不能再加一次。
    Box placed(Band actual, float pending, float atFoot, FloatingTables.Following follow) {
        var box = actual.box();
        if (!(box.painter() instanceof AnchoredLine a)) return box;
        float distance = atFoot > 0 ? atFoot : pending + clearance(actual);
        float table = follow == null ? 0 : follow.tableAdvance();
        if (distance == 0 && table == 0) return box;
        boolean modern = a.style().punctuation().modern();
        float paragraph = !modern && atFoot > 0 ? distance : a.paragraphShift();
        // 旧版的行锚按未避让浮表时的位置计算，包括段内稍后才出现的锚点。
        var advance = table == 0 ? a.advance() : new PdfLayout.AnchorAdvance(table, modern ? 0 : table);
        float line = distance == 0 ? a.lineShift() : modern ? distance : paragraph;
        var layer = a.positioned(a.text(), paragraph, line, advance);
        return box.decorated(box.height(), layer, box.leadingBelow());
    }

    // 先前整栏障碍已将断行起点推迟 prior，侧绕又在该起点下方消费 paid。
    // 只让后遇到的整栏障碍补尚未跨过的距离，不能把两个投影的高度相加。
    float remaining(TopBottomWrap wrap, List<Region> committed, List<Region> pending, Keep keep,
                    float before, int column, float y, float after, float prior) {
        float applied = paid.height();
        if (applied == 0) return wrap.clearance(committed, pending, measured, keep, before, column, y, after);
        if (keep.height() > 0) keep = new Keep(Math.max(0, keep.height() - applied), keep.rest());
        return prior + wrap.clearance(committed, pending, text, keep, before, column, y + prior + applied, after);
    }

    Slot place(ParagraphPlan.Binding binding, List<FloatingPicture> pictures, List<Region> regions,
               float left, float width, float top, float before, float limit, float lineLimit,
               float pictureLimit, PdfMargin.Floor floor, float pending, float notes, boolean atTable, boolean later) throws IOException {
        float applied = paid.height();
        if (applied + pending <= 0) return new Slot(measured, pending, 0, Outcome.FIT);

        // 借用原表投影的本栏首行已在行框内付过侧绕距离。纸面能容纳时保留文字实际位置，
        // 只让版心内的部分推进游标。随后表格从原始锚点提交，不再为同一空白换栏。
        float end = top + pending + measured.box().fitHeight();
        if (atTable && notes == 0 && end > limit + .01f && end <= lineLimit + .01f && top <= limit
                && binding != null && pictures.isEmpty() && regions.isEmpty()) {
            var painted = measured.box().offset(0, pending).resized(limit - top, 0);
            return new Slot(measured.withBox(painted), 0, 0, Outcome.FIT);
        }
        if (later) return new Slot(measured, 0, 0, Outcome.NEXT);
        if (end <= limit + .01f) return new Slot(measured, pending, 0, Outcome.FIT);

        // 固定在纸面或页边的图形不随行移动，只有随段、随行的图形需要和文字一起放下。
        var bounds = new Extents();
        for (var region : regions) {
            if (region.drawing() != null && region.crosses(left, width))
                bounds.include(region.drawing(), region.pictureBottom());
        }
        if (binding != null && applied > 0) {
            for (var picture : pictures) {
                if (picture.block() == binding.block() && picture.zone().intersectsX(left, left + width))
                    bounds.include(picture.drawing(), picture.bottom());
            }
        }
        // 已提交的前栏障碍不随本行移动。页眉脚却可能逐页重现，不能靠反复换纸解除。
        if (!bounds.attached && !paid.margin()) return new Slot(measured, 0, 0, Outcome.NEXT);

        boolean onlyMark = binding != null && binding.paragraph().anchorMark();
        if (bounds.edge > limit + .01f) {
            // 侧绕已把空锚段整体推开。先校验图形本身的可用下沿，不能靠虚增行高间接拒绝。
            // 图形能留在本页时只恢复固有行高，后文仍需避开已经提交的投影。
            if (applied > 0 && onlyMark && bounds.edge > pictureLimit + .01f
                    && (!bounds.complete || floor == null || notes > 0 || !floor.clearsPicture(bounds.painted)))
                throw new IOException("浮图高度超过锚点所在页的可用区域，请检查图片、页脚或页边距");
            return new Slot(text, 0, 0, Outcome.CONFLICT);
        }

        // Word 限制的是首行起点。边缘的字形仍可能跨入页脚或被纸边截断，保留位置并提示。
        // 先把避让终点限制到版心，再叠加本行实际保留的段前距。
        float start = Math.min(limit + before, top + applied + pending);
        // 空锚段保留推进量，但段标记没有墨迹。图身恰好贴到版心时，外侧笔画仍可能盖住页脚。
        boolean clipped = onlyMark
                ? bounds.painted > lineLimit + .01f && (floor == null || !floor.clearsPicture(bounds.painted))
                : start + text.box().fitHeight() > lineLimit + .01f;
        // 单由重复的页边障碍造成、整行放不下的避让不能提交。保留本栏原点和告警，
        // 后续仍按固有行高推进。随本行定位的图则保留锚点与首行的相对位置。
        float shift = clipped && !bounds.attached ? 0 : Math.max(0, start - top);
        return new Slot(text, 0, shift, clipped ? Outcome.MARGIN : Outcome.FIT);
    }
}

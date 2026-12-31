package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.layout.floating.AnchorPosition;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section;

import java.awt.geom.AffineTransform;
import java.util.List;

/** 正文在行内、段进两轴上排版。字形按书写方向度量，承载正文的物理纸面和锚点不随文字旋转。 */
record BodyAxes(Section physical, Section logical) {
    static final BodyAxes HORIZONTAL = new BodyAxes(null, null);

    // 以 SectionPlan 的共页范围确定书写轴。同页的节必须共享纸面、边距及排文方向。
    static BodyAxes forGroup(Model.Document doc, int from, int limit) {
        var sheet = doc.sections().get(from);
        if (!sheet.verticalBody() || !doc.notes().isEmpty()) return HORIZONTAL;
        var p = sheet.paper();
        for (int i = from; i < limit; i++) {
            var section = doc.sections().get(i);
            if (!section.verticalBody() || !simpleText(section) || !p.equals(section.paper())
                    || i != from && !section.start().equals("continuous")) return HORIZONTAL;
        }
        var axes = new Paper(p.height(), p.width(), p.top(), p.bottom(), p.right(), p.left(),
                0, 0, p.code(), false);
        return new BodyAxes(sheet, sheet.withPaper(axes));
    }

    // 共页时只复用纸面换轴结果，节属性和正文仍取各自原件。
    BodyAxes next(Section section) {
        return physical == null ? HORIZONTAL : new BodyAxes(section, section.withPaper(logical.paper()));
    }

    // 单栏正文。页眉页脚、表格、分栏和环绕要先有各自的轴映射。
    private static boolean simpleText(Section s) {
        if (s.legacy() || !s.headers().isEmpty() || !s.footers().isEmpty() || s.paper().mirrorMargins()
                || s.columns().count() != 1 || !s.columns().sizes().isEmpty()
                || s.borders().visible(true) || s.borders().visible(false)
                || !s.vertical().isEmpty() && !s.vertical().equals("top")) return false;
        boolean text = false;
        for (var block : s.body()) {
            if (!(block instanceof Paragraph p) || p.initial() != null || !p.marker().isEmpty()
                    || p.style().floatingFrame() || p.style().lineNumbers() != null || p.style().rtl()
                    || p.formInlines() != null || p.base().chars().pitch() > 0) return false;
            for (var item : p.inlines()) {
                if (item instanceof Model.Text run) {
                    if (run.position() != null || run.noteReference() || run.style().chars().pitch() > 0) return false;
                    text |= !run.value().isBlank();
                } else if (item instanceof DrawingRun run) {
                    var a = run.drawing().anchor();
                    if (a == null || !a.verticalReference() || !a.x().align().isEmpty() || !a.y().align().isEmpty()
                            || !List.of("column", "page", "margin").contains(a.x().relative())
                            || !List.of("paragraph", "line", "page", "margin").contains(a.y().relative())) return false;
                } else if (!(item instanceof Model.Bookmark || item instanceof Model.Break || item instanceof Model.LineBreak)) {
                    return false;
                }
            }
        }
        return text;
    }

    Section layout(Section section) { return logical == null ? section : logical; }
    Section sheet(Section section) { return physical == null ? section : physical; }
    Paper paper(Paper paper) { return physical == null ? paper : physical.paper(); }

    // 节的 tbRl 对应直立汉字，格内 tbRl 则将整行转向。
    Writing writing() {
        return physical == null ? Writing.NORMAL : Writing.of("tbRlV");
    }

    AnchorPosition.Frame frame(AnchorPosition.Frame frame) {
        if (physical == null) return frame;
        var p = physical.paper();
        return new AnchorPosition.Frame(p, frame.oddPage(), p.top(), p.height() - p.bottom(), List.of(), frame.top());
    }

    AffineTransform transform() {
        if (physical == null) return null;
        // 纸面左上坐标 (x,y) = (纸宽-段进, 行内)，转为 PDF 左下坐标后的同一映射。
        var p = physical.paper();
        return new AffineTransform(0, -1, 1, 0, p.width() - p.height(), p.height());
    }
}

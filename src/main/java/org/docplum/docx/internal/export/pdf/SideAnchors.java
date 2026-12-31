package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PageExclusions.FloatingPicture;
import org.docplum.docx.internal.export.pdf.ParagraphPlan.Binding;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.drawing.Anchor.DrawingOrder;

import java.util.ArrayList;
import java.util.List;

/** 两侧绕排的图形不占字宽。源插入点决定图随哪一行过栏，坐标参照决定它在该栏的落点。 */
record SideAnchors(List<Site> sites) {
    static final SideAnchors NONE = new SideAnchors(List.of());

    // 和无环绕图共用文字游标。断行恰在锚点处时归后行，段末仍归末行。
    record Mark(Drawing drawing, int atom, int region) {}

    static SideAnchors bind(List<Mark> marks, List<ParagraphPlan.Row> rows, List<Band> bands) {
        if (marks.isEmpty()) return NONE;
        var sites = new ArrayList<Site>(marks.size());
        // 分行后才知道锚点之前实际包含哪些脚注。同一轮内共享不可变前缀，重排后随行重新绑定。
        var notes = bands.stream().flatMap(b -> b.box().notes().stream()).toList();
        int i = 0, joined = 0, calls = 0;
        for (var mark : marks) {
            while (i + 1 < rows.size() && !before(mark, rows.get(i).end())) {
                calls += bands.get(i).box().notes().size();
                if (!bands.get(i).keepNext()) joined = i + 1;
                i++;
            }
            var row = rows.get(i);
            var cursor = row.start();
            if (before(mark, cursor)) continue;
            sites.add(new Site(mark.drawing().anchor().order(), cursor.line(), rows.get(joined).start().line(), cursor.region(),
                    row.y(), bands.get(i).fitHeight(), notes.subList(0, calls + bands.get(i).box().notes().size()),
                    RowNotes.trailing(bands.get(i))));
        }
        return new SideAnchors(List.copyOf(sites));
    }

    private static boolean before(Mark mark, ParagraphPlan.Cursor at) {
        return mark.region() < at.region() || mark.region() == at.region() && mark.atom() < at.atom();
    }

    // 段首预排必须到达本区段的最后一个锚点。显式换页、换栏之后的图不在这次预排内。
    boolean reached(int line) {
        for (var site : sites) {
            if (!site.atStart()) break;
            if (site.line() > line) return false;
        }
        return true;
    }

    boolean starts(int line) {
        return sites.isEmpty() ? line == 0 : Lists.first(sites).group() == line;
    }

    // 同层图形可以有相同的层号。拟合外框和换栏不改变原稿次序对象。
    Site find(Drawing d) {
        for (var site : sites) if (site.source() == d.anchor().order()) return site;
        return null;
    }

    record Site(DrawingOrder source, int line, int group, int region, float y, float height,
                List<Note> notes, float below) {
        // 明示分页或分栏不随行宽改变。整段回看只可取第一个区段的图。
        boolean atStart() { return region == 0; }
        boolean inRegion(Binding at) { return region == at.cursor().region(); }

        float offset(Binding at) { return Math.max(0, y - at.row().y()); }

        float reference(Binding at, Drawing d, float paragraph, float first) {
            return line > at.ordinal() && d.anchor().y().relative().equals("line")
                    ? first + offset(at) : paragraph;
        }

        // 提前投影必须能排到锚点所在行。显式分页、分栏隔开两侧，不能跨越。
        float required(Binding at, FloatingPicture picture, float first, boolean legacy) {
            if (line <= at.ordinal()) return Float.NEGATIVE_INFINITY;
            if (!inRegion(at)) return Float.POSITIVE_INFINITY;
            float end = first + offset(at) + height;
            return legacy ? end : Math.max(end, picture.bottom());
        }
    }
}

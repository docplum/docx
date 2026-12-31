package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.layout.floating.AnchorPosition;
import org.docplum.docx.internal.layout.table.CellArea;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.table.Cell;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** 格内图层与段落的交接。段锚随首行，行锚随源行。只交接未接纳的源，续片另算坐标与绕排。 */
final class CellAnchors {
    record Continuation(ParagraphPlan.Binding text, Set<DrawingRun> pending) {}
    record Placement(DrawingRun source, int row) {}

    record Planned(ParagraphPlan text, List<Placement> placements) {
        Continuation at(int consumed) {
            var point = text.binding(consumed, 0);
            if (placements.isEmpty()) return new Continuation(point, Set.of());
            var pending = runs();
            for (var mark : placements) if (mark.row() >= consumed) pending.add(mark.source());
            return new Continuation(point, Collections.unmodifiableSet(pending));
        }
    }

    private static Set<DrawingRun> runs() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    record ObjectSource(DrawingRun run, int prefix, boolean byLine, boolean character) {
        Drawing drawing() { return run.drawing(); }
        boolean waitsForText() { return byLine && drawing().anchor().wrap() == null; }

        // 环绕图使用放置前的行首，避免被自己的绕排区推入下一片。无环绕图随最终文字落位。
        int owner(ParagraphPlan plan, Site site) {
            if (!byLine) return 0;
            if (!waitsForText()) return site.owner(plan);
            var settled = plan.sides().find(drawing());
            return settled == null ? -1 : settled.line() - plan.first();
        }
    }

    record Site(float x, float y, ParagraphPlan.Cursor start) {
        int owner(ParagraphPlan plan) {
            int i = 0;
            while (i + 1 < plan.rows().size() && plan.rows().get(i).end().atom() <= start.atom()) i++;
            return i;
        }
    }

    final Paragraph text;
    final List<ObjectSource> sources = new ArrayList<>();
    final boolean hidden;
    final ParagraphPlan.Markers markers;

    CellAnchors(CellArea area, Paragraph p, boolean last, Continuation continuation) {
        hidden = hiddenPictures(area.cell(), p, last);
        var references = runs();
        var deferred = runs();
        var items = new ArrayList<Inline>();
        for (var item : p.inlines()) {
            if (!handles(item, area, hidden)) {
                items.add(item);
                continue;
            }
            var run = (DrawingRun) item;
            var a = run.drawing().anchor();
            boolean character = atCharacter(run.drawing());
            // 首行前没有可拆的正文。隐藏格尾标记仍只保留图层。
            boolean byLine = !hidden && !a.outsideCell() && a.y().relative().equals("line")
                    && (continuation != null || !items.isEmpty() || character);
            if (continuation == null || continuation.pending().contains(run)) {
                var source = new ObjectSource(run, items.size(), byLine, character);
                sources.add(source);
                if (source.waitsForText()) deferred.add(run);
            }
            if (byLine || character) {
                items.add(run);
                references.add(run);
            }
        }
        text = p.withInlines(items);
        markers = references.isEmpty() ? ParagraphPlan.Markers.NONE
                : new ParagraphPlan.Markers(Collections.unmodifiableSet(references), Collections.unmodifiableSet(deferred), null);
    }

    private static boolean hiddenPictures(Cell cell, Paragraph p, boolean last) {
        return last && cell.hidePictureMark() && p.initial() == null && p.anchorsOnly()
                && p.inlines().stream().allMatch(item -> item instanceof DrawingRun r
                && r.drawing() instanceof Picture d && !d.anchor().outsideCell());
    }

    static boolean owns(CellArea area, Paragraph p, boolean last) {
        boolean hidden = hiddenPictures(area.cell(), p, last);
        return p.inlines().stream().anyMatch(item -> handles(item, area, hidden));
    }

    // 正文中的字符锚点留给页面排版。格内随文字绕排的对象才需要捕获本次实际插入点。
    private static boolean atCharacter(Drawing d) {
        var a = d.anchor();
        return a != null && a.wrap() != null && !a.outsideCell() && a.x().relative().equals("character")
                && AnchorPosition.followsText(d);
    }

    private static boolean handles(Inline inline, CellArea area, boolean hidden) {
        if (!(inline instanceof DrawingRun run)) return false;
        var a = run.drawing().anchor();
        if (a == null) return false;
        if (a.wrapsInCell() || atCharacter(run.drawing())) return true;
        if (!(a.y().relative().equals("paragraph") || a.y().relative().equals("line"))) return false;
        boolean column = a.x().relative().equals("column");
        if (column && a.wrap() != null) return true;
        if (!a.y().align().isEmpty()) return false;
        if (!a.x().align().isEmpty()) return area.alignedToFrame(a);
        // 横排的行锚跟随插入点，btLr 的栏锚跟随文字起点。格内定位同时给出对齐所需的图形边缘。
        if (column) return !a.outsideCell() && (hidden || area.cell().writing().degrees() < 0
                || !area.cell().writing().vertical() && a.y().relative().equals("line"));
        return (!a.outsideCell() || a.y().relative().equals("line"))
                && (a.x().relative().equals("page") || a.x().relative().equals("margin"));
    }

    // 横向参照字符时需要本行真实进宽。其余行锚和正文侧绕共用源位置，不能按前缀高度猜行。
    Site locate(ObjectSource object, PdfLines layout, float height, ParagraphPlan.Space space,
                ParagraphPlan.Binding resume) throws IOException {
        var d = object.drawing();
        // 每次只定位当前图。多个图同时回指前字时，源次序不一定等于字符次序。
        var current = runs();
        current.add(object.run());
        var locate = new ParagraphPlan.Markers(markers.sources(), current, object.character() ? object.run() : null);
        var probe = ParagraphPlan.cell(layout, 0, text, height, 0, 0, space, resume, false, locate);
        var site = probe.sides().find(d);
        if (site == null) return null;
        var positions = new ArrayList<PdfLayout.Placed>();
        PdfLayout.stackPositions(probe.bands(), positions);
        int i = site.line() - probe.first();
        var row = positions.get(i);
        float cursor = 0, top = row.y();
        if (object.character()) {
            for (var mark : row.box().wraps()) {
                if (!mark.cell() || mark.drawing() != d) continue;
                cursor = mark.cursor();
                top += mark.cellTop();
                break;
            }
        }
        return new Site(cursor, top, probe.rows().get(i).start());
    }
}

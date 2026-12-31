package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.layout.floating.TextWrap.Span;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.text.ParagraphStyle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 段内锚点以剥离浮动对象后的源字簇为坐标。试排时只收集，行带定稿时才消费。
 * 强制换栏或换页开始新的区域，续排同时恢复区域和该区已经接纳的锚点数。
 */
final class ParagraphAnchors {
    private record Anchored(int offset, Drawing drawing) {}

    private final Map<Integer, List<Anchored>> groups = new HashMap<>();
    private final ParagraphStyle style;
    private final boolean inCell, retainParagraphOrigin;
    private final float full;
    private Span firstBand;
    private InlineOrigins origins;
    private int region, next;

    ParagraphAnchors(ParagraphStyle style, boolean inCell, ParagraphPlan.Space area,
                     ParagraphPlan.Cursor resume) {
        this.style = style;
        this.inCell = inCell;
        this.full = area.width();
        this.retainParagraphOrigin = area.retainParagraphOrigin();
        region = resume.region();
        next = resume.anchor();
    }

    void collect(List<Atom> atoms, int leading, Writing writing, ParagraphPlan.Trial trial) {
        // 段末分页符后若只剩无环绕浮图，锚点随段落标记留在分页前，不另开一行。
        if (!style.splitPageMark() && atoms.size() > 1) {
            int tail = atoms.size() - 1;
            while (tail > 0 && atoms.get(tail).item() instanceof DrawingRun run) {
                var anchor = run.drawing().anchor();
                if (anchor == null || anchor.wrap() != null) break;
                tail--;
            }
            if (tail < atoms.size() - 1 && atoms.get(tail).item() == Break.PAGE) atoms.add(atoms.remove(tail));
        }
        int area = leading;
        for (var it = atoms.listIterator(); it.hasNext();) {
            var item = it.next().item();
            if (item.advance() == Break.PAGE || item.advance() == Break.COLUMN) area++;
            if (!(item instanceof DrawingRun run)) continue;
            var a = run.drawing().anchor();
            if (trial != null && (inCell ? trial.marks(run) : run.drawing().sideWrap())) {
                int at = it.previousIndex();
                if (trial.markers.character() == run) {
                    if (origins == null) origins = new InlineOrigins();
                    // 字符给出横坐标，图所在的行仍由源插入点决定。
                    origins.character(run.drawing(), atoms, at, trial.afterCharacter);
                }
                trial.side(new SideAnchors.Mark(run.drawing(), at, area));
                it.remove();
                continue;
            }
            if (a == null || a.wrap() != null || a.x().relative().equals("character")) continue;
            // 页眉页脚中的栏锚与正文一样相对整栏定位，不能使用侧绕后的可写区作原点。
            // 纸面坐标只决定页内位置。落在自动断点上的锚点与紧随的字符在同一页。
            boolean byLine = !inCell && (a.order().body() || a.horizontalColumn());
            if (!a.y().relative().equals("paragraph") && !(byLine && (a.frameRelative() || a.y().relative().equals("line")))) continue;
            int offset = byLine ? it.previousIndex() : 0;
            if (writing.turnEastAsian() && a.verticalReference() && a.y().relative().equals("line")) {
                if (origins == null) origins = new InlineOrigins();
                origins.watch(run.drawing(), atoms, offset);
            }
            groups.computeIfAbsent(area, ignored -> new ArrayList<>()).add(new Anchored(offset, run.drawing()));
            it.remove();
        }
    }

    InlineOrigins origins() { return origins; }
    int region() { return region; }
    int consumed() { return next; }

    // 旧版仅在首行从浮图侧边起排时，才移动同段的无环绕图。仅跨过通栏图不移动原点。
    void firstBand(Span span, boolean besidePicture) {
        if (!style.punctuation().modern() && besidePicture && span.width() < full) firstBand = span;
    }

    Box attach(Box body, int through, Break advance, boolean first, boolean last, float after) {
        var group = groups.get(region);
        if (group != null && next < group.size()) {
            int from = next;
            while (next < group.size() && (last || advance != Break.LINE
                    || group.get(next).offset() < through)) next++;
            var anchors = group.subList(from, next).stream().map(Anchored::drawing).toList();
            // 无环绕对象随锚点落页。即使组合图越出纸底，也不把外框高度计入分页。
            var origin = first ? firstBand : null;
            float left = origin == null ? 0 : origin.columnLeft(full, style.rtl());
            float skip = origin == null ? 0 : origin.skip();
            var layer = new PdfLayout.AnchoredLine(group, anchors, body, left,
                    skip, skip, PdfLayout.AnchorAdvance.NONE, last ? after : 0,
                    retainParagraphOrigin, full, style,
                    origins == null ? Map.of() : origins.positions());
            var marks = inCell ? Box.concat(body.wraps(), anchors.stream()
                    .map(d -> new PdfLayout.LineAnchor(d, style, 0)).toList()) : body.wraps();
            body = new Box(body.height(), layer, body.notes(), body.bookmarks(), body.leadingBelow(), marks,
                    Box.concat(body.requests(), anchors.stream().flatMap(d -> PageContent.drawing(d, full).stream()).toList()));
        }
        if (advance != Break.LINE) {
            region++;
            next = 0;
        }
        return body;
    }
}

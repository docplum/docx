package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.NoteDividers;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.Paper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 正文行试排只取得候选脚注。选定断点后才追加到本页，后续段落、分栏和绘制共享实际占高。 */
final class PageFootnotes {
    record Format(Band separator, Box notice, FootnoteArea bounds, FootnoteColumns columns, boolean beneathText) {
        Column column(PageExclusions page, float left) {
            return new Column(page.tableBoxes(left, width()), beneathText);
        }

        float width() { return bounds.width(); }
        float rowWidth() { return columns == null ? width() : columns.width(); }
        float overhead() { return separator.box().height() + notice.height(); }
        Box layout(List<FootnoteLine> rows) throws IOException {
            return columns == null ? FootnoteLine.stack(separator, rows) : columns.layout(separator, rows);
        }
    }

    // 旧版随栏注。试注按连续净空选择行数，正文可以排到整片注区的最晚起点。
    // 封栏时紧随正文的脚注取最早可用位置，贴底注只用最下方的空区。
    record Column(List<Exclusion> tables, boolean beneath) {
        float room(float top, float available) {
            float bottom = top + available;
            float best = 0;
            for (var table : tables) {
                if (table.top() >= bottom - .01f) break;
                if (beneath) best = Math.max(best, table.top() - top + .01f);
                top = Math.max(top, table.bottom());
            }
            return Math.max(best, bottom - top);
        }

        float latest(float top, float height) {
            if (!beneath) return top;
            for (var table : Lists.reversed(tables)) {
                if (table.bottom() > top + .01f && table.top() < top + height - .01f)
                    top = table.top() - height;
            }
            return top;
        }

        float first(float top, float height) {
            if (!beneath) return top;
            for (var table : tables) {
                if (table.top() >= top + height - .01f) break;
                top = Math.max(top, table.bottom());
            }
            return top;
        }
    }

    record Footnotes(List<FootnoteLine> rows, NoteDividers dividers, Format format, float minimum, float previousAfter) {
        static final Footnotes NONE = new Footnotes(List.of(), null, null, 0, 0);
        Footnotes { rows = List.copyOf(rows); }

        Footnotes remaining(List<FootnoteLine> tail) {
            return tail.isEmpty() ? null : new Footnotes(tail, dividers, format, 0, 0);
        }

        List<FootnoteLine> atStart() {
            return FootnoteLine.continued(rows, previousAfter);
        }

        Footnotes atWidth(Format next, float after) throws IOException {
            var flow = FootnoteLine.inColumn(rows, next.rowWidth(), null);
            return new Footnotes(flow, dividers, next, 0, after);
        }
    }

    // 只有被接纳的片段可以更新页状态。续注的首行段距属于本次放置，原计划不得回写。
    record Allocation(Format format, List<FootnoteLine> rows, Box box, Footnotes remainder) {
        float height(boolean legacy) {
            return box.height() + (legacy || remainder != null ? format.notice().height() : 0);
        }
    }

    // 续注可能只换了一栏。与引用行同属一个断点的换页才能被结算，独立断点仍由正文处理。
    enum Placement {
        CURRENT, NEXT_COLUMN, NEXT_PAGE;

        Placement acrossColumn() { return this == NEXT_PAGE ? NEXT_PAGE : NEXT_COLUMN; }

        // 旧版段前分页只要求新段在新纸面开始。续注已经换页时满足该要求，换栏仍不够。
        boolean needsPageBefore(boolean requested, boolean legacy) {
            return requested && (!legacy || this != NEXT_PAGE);
        }

        boolean satisfies(Break requested) {
            // 旧版同一引用行紧跟的分页符和分栏符均由已经发生的续栏兑现。
            return this == NEXT_COLUMN || this == NEXT_PAGE && requested == Break.PAGE;
        }
    }

    // 物理注区由页边距和页脚投影确定，和试排中的栏底无关。引用行、均栏和实际放注
    // 均以同一高度查询连续净空。侧区已与页脚错开，整宽注区才需逐个避开纸面障碍。
    private final FootnoteArea bounds;
    private final float start, limit, textWidth;
    private final List<Exclusion> footer;
    private final boolean legacy;
    // 接纳即保留试排结果，行、几何、续注和占高一起生效，也一起随栏结束。
    private Allocation current;
    private Box completed = Box.EMPTY;
    private float nextSectionLimit = Float.POSITIVE_INFINITY;
    // 跨段接纳标题时，下一段已连同标题脚注的首组试放。后段重排仍需兑现这份最小占高。
    record BodyEnd(ParagraphPlan.SourceEnd source, float minimum) {}

    private record Deferred(Footnotes first, Table owner, BodyEnd through, List<FootnoteLine> following) {
        Footnotes plan() {
            if (following.isEmpty()) return first;
            var rows = new ArrayList<>(first.rows());
            rows.addAll(following);
            return new Footnotes(rows, first.dividers(), first.format(), first.minimum(), first.previousAfter());
        }
    }

    private Deferred deferred;

    // 跨栏共同预留的底边属于造成收缩的引用。较早的短注落纸时，后面的引用尚未结算。
    private record Reservation(String through, float bottom) {}
    private Reservation reservation;

    boolean reservedThrough(String key) { return reservation != null && reservation.through().equals(key); }
    void endPreview() { reservation = null; }
    float bodyBottom(float limit) { return reservation == null ? limit : Math.min(limit, reservation.bottom()); }

    // 新版延后的整注属于当前纸面。旧版的后续注只让到同页组末行。
    boolean hasDeferred() { return deferred != null; }
    boolean holdsBody() { return deferred != null && deferred.through() != null; }

    boolean keepWhole(Footnotes note) {
        return !legacy && isEmpty() && note != Footnotes.NONE && Lists.first(note.rows()).band().keepNext();
    }

    boolean cannotStart(Footnotes note, float room) {
        return isEmpty() && note != Footnotes.NONE && note.minimum() > room;
    }

    boolean followsDeferred(Table table) {
        return deferred != null && table != null && deferred.owner() == table;
    }

    // 旧版等到已选的正文组末行，新版只允许同表的后续引用并入整注。
    boolean endsBefore(Band next) {
        if (holdsBody()) return next.splitter() != null;
        return !next.box().notes().isEmpty() && !followsDeferred(PdfTables.owner(next));
    }

    // 只消费获选试排的组尾。后缀重排而来源不变时，已有引用继续等待；
    // 换成别的断点或走到末行时，按实际余量一次性结算已接纳的引用。
    Footnotes acceptBody(Footnotes note, BodyEnd through) {
        if (deferred == null) {
            if (through == null || !mayCarry(note)) return note;
            endPreview();
            deferred = new Deferred(note, null, through, new ArrayList<>());
        } else {
            if (note != Footnotes.NONE) deferred.following().addAll(note.rows());
            if (through == null || !deferred.through().source().equals(through.source())) return takeDeferred();
        }
        return Footnotes.NONE;
    }

    void defer(Footnotes note, Table table) {
        if (deferred == null) {
            endPreview();
            deferred = new Deferred(note, table, null, new ArrayList<>());
        } else {
            if (!followsDeferred(table)) throw new IllegalStateException("前一组延后脚注尚未结算");
            deferred.following().addAll(note.rows());
        }
    }

    Footnotes takeDeferred() {
        if (deferred == null) return Footnotes.NONE;
        var note = deferred.plan();
        deferred = null;
        return note;
    }

    PageFootnotes(boolean legacy, Paper paper, float start, float limit, FootnoteArea bounds, List<Exclusion> footer) {
        this.legacy = legacy;
        this.textWidth = paper.textWidth();
        this.start = start;
        this.limit = limit;
        this.bounds = bounds;
        this.footer = footer;
    }

    float left() { return bounds.left(); }

    FootnoteArea bounds(float width) {
        return new FootnoteArea(bounds.left(), width, bounds.bottom());
    }

    float width(float requested) {
        return bounds.width() < textWidth ? Math.min(bounds.width(), requested) : requested;
    }

    float bottom(float height) {
        if (bounds.width() < textWidth) return limit;
        float bottom = bounds.bottom();
        for (var zone : footer) {
            if (zone.top() < bottom && zone.bottom() > bottom - height + .01f && zone.top() > start)
                bottom = zone.top();
        }
        return bottom;
    }

    float ceiling(float height) { return bottom(height) - height; }

    // 页脚可把注区向上推，不能用零高注区的底边直接估算实际可容纳的高度。
    float room(float end) {
        float low = 0, high = bottom(0) - end + .01f;
        if (footer.isEmpty() || end + high <= bottom(high) + .01f) return high;
        for (int i = 0; i < 24 && high - low > .001f; i++) {
            float mid = (low + high) / 2;
            if (end + mid <= bottom(mid) + .01f) low = mid;
            else high = mid;
        }
        return low;
    }

    boolean isEmpty() { return current == null; }
    // 已闭栏的注不再占当前栏，但仍占着纸面。尚未兑现的注区也不能借出。
    boolean pageEmpty() { return isEmpty() && completed == Box.EMPTY && deferred == null && reservation == null; }
    boolean closesSection() { return legacy && !isEmpty() && !format().beneathText(); }
    private List<FootnoteLine> rows() { return isEmpty() ? List.of() : current.rows(); }
    Format format() { return isEmpty() ? null : current.format(); }
    Footnotes remainder() { return isEmpty() ? null : current.remainder(); }
    // 本页已有跨页断点时，正文可继续使用空栏。新的脚注必须排在旧后缀之后，
    // 不能把已经截断的行再当成完整来源去和新注一起分栏。
    boolean accepts(Footnotes plan) { return remainder() == null || plan == Footnotes.NONE; }
    Box box() { return isEmpty() ? Box.EMPTY : current.box(); }
    Box completed() { return completed; }
    float nextSectionLimit() { return nextSectionLimit; }

    // 固定脚注占至纸底。紧随正文的脚注随整组参与居中或靠下，分散对齐只拉开正文段界。
    float groupBottom(float end, float limit) {
        if (isEmpty()) return end;
        return format().beneathText() ? end + height() : limit;
    }

    float top(float bodyEnd, float bottom) {
        return !isEmpty() && format().beneathText() ? Math.min(bodyEnd, bottom) : bottom;
    }

    // 已排栏的脚注不再参与当前栏试排。连续分节若使用整幅版心，必须止于这些脚注之前。
    Exclusion closeColumn(float left, float end, float bottom, PageExclusions page) {
        float top = format().column(page, left).first(top(end, bottom), height());
        completed = completed.overlay(box().offset(left, top));
        if (remainder() != null) completed = completed.overlay(format().notice().offset(left, top + box().height()));
        nextSectionLimit = Math.min(nextSectionLimit, top);
        // 宽度沿用这一栏的实排值。分隔段已在注框内，续注提示只在实际绘出时占纸面。
        float height = box().height() + (remainder() == null ? 0 : format().notice().height());
        var sealed = new Exclusion(left, left + format().width(), top, top + height);
        current = null;
        return sealed;
    }

    Preview preview() { return new Preview(); }
    float height() { return isEmpty() ? 0 : current.height(legacy); }

    // 分隔段属于注区，不属于来源。既有内容和候选只合并脚注行。
    private static List<FootnoteLine> joined(List<FootnoteLine> prior, List<FootnoteLine> more) {
        if (prior.isEmpty()) return more;
        var all = new ArrayList<FootnoteLine>(prior.size() + more.size());
        all.addAll(prior);
        all.addAll(more);
        return all;
    }

    private static Allocation compose(Format area, List<FootnoteLine> all, Footnotes remainder) throws IOException {
        return new Allocation(area, List.copyOf(all), area.layout(all), remainder);
    }

    float completeHeight(Footnotes plan) throws IOException {
        return compose(plan.format(), plan.atStart(), null).height(legacy);
    }

    // 试算总高只加入本次候选。需要新增占高的路径再减一次实收部分。
    float projectedHeight(Footnotes plan) throws IOException {
        return plan == Footnotes.NONE ? height() : preview().add(plan);
    }

    float addedHeight(Footnotes plan) throws IOException {
        return projectedHeight(plan) - height();
    }

    final class Preview {
        private List<FootnoteLine> merged = rows();
        private Format area = format();

        float add(Footnotes plan) throws IOException {
            if (!accepts(plan)) return Float.POSITIVE_INFINITY;
            if (area == null) area = plan.format();
            var rows = merged.isEmpty() ? plan.atStart() : plan.rows();
            var candidate = compose(area, joined(merged, rows), null);
            merged = candidate.rows();
            return candidate.height(legacy);
        }

        String lastReference() {
            for (int i = merged.size() - 1; i >= 0; i--) {
                var key = merged.get(i).key();
                if (key != null) return key;
            }
            throw new IllegalStateException("脚注预排中没有引用");
        }

        // 后续引用可能继续收窄前栏。仅在整个前缀可容纳时继续，保留真正压低栏底的引用。
        private Reservation accepted;

        boolean extend(float top, float body) {
            float bound = Math.max(top, body);
            if (accepted == null || bound < accepted.bottom()) accepted = new Reservation(lastReference(), bound);
            return body <= top;
        }

        void commit() {
            if (accepted != null) reservation = accepted;
        }
    }

    enum Calls { LINE, ROW, FRAGMENT }

    Footnotes plan(List<FootnoteLine> rows, NoteDividers dividers, Format area, int lastNote, Calls calls, float lastAfter) throws IOException {
        if (rows.isEmpty()) return Footnotes.NONE;
        if (remainder() != null) return new Footnotes(rows, dividers, area, 0, lastAfter);
        // 旧版整行能放下且本页已有脚注时，新增脚注可独自续页。试切表格行时先留到
        // 当前片段的最后一处引用，再由 RowNotes 选择允许延后的引用边界。
        boolean throughLast = calls == Calls.FRAGMENT || calls == Calls.ROW && isEmpty();
        float reserve = 0;
        if (area.columns() != null) {
            var all = joined(rows(), rows);
            float need = area.columns().minimum(all, rows.get(lastNote).key(), area.notice().height());
            reserve = Math.max(0, area.separator().box().height() + need - height());
        } else if (throughLast || isEmpty() || !legacy) {
            float separator = isEmpty() ? area.separator().box().height() : 0;
            reserve = separator + requiredNoteHeight(rows, lastNote, area.notice().height(), !throughLast && legacy, lastAfter);
        }
        return new Footnotes(rows, dividers, area, reserve, lastAfter);
    }

    boolean mayCarry(Footnotes plan) {
        return legacy && plan != Footnotes.NONE && plan.minimum() == 0;
    }

    float bodyMinimum(Footnotes plan, boolean protect) {
        float cost = protect ? groupMinimum(plan) : plan.minimum();
        return holdsBody() ? Math.max(cost, deferred.through().minimum()) : cost;
    }

    float groupMinimum(Footnotes plan) {
        if (!mayCarry(plan)) return plan.minimum();
        // 旧版已有脚注时，height() 已计入本栏的续注提示。试排只增加新注首组的占高。
        return requiredNoteHeight(plan.rows(), 0, 0, true, plan.previousAfter());
    }

    // 多个引用在同一行时，新版须一直保留到最后一个引用对应的首组，不能只放下第一条脚注。
    private static float requiredNoteHeight(List<FootnoteLine> rows, int lastNote, float notice, boolean legacy, float lastNoteAfter) {
        float before = Lists.first(rows).band().before();
        float used = Math.max(0, before - lastNoteAfter) - before;
        float gap = 0, reserved = Float.POSITIVE_INFINITY;
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i).band();
            used += row.gapAfter(gap) + row.box().height();
            gap = row.after();
            if (legacy) {
                if (!row.keepNext() || row.pageAfter()) return used + notice;
            } else {
                // 新版只有拆开时才加续页提示，完整脚注反而可能占用更小。
                if (i == rows.size() - 1) return Math.min(reserved, used + gap);
                if (i >= lastNote && !row.keepNext()) reserved = Math.min(reserved, used + gap + notice);
                if (used >= reserved) return reserved;
            }
            if (row.pageAfter()) return Math.min(reserved, used + gap + notice);
        }
        return used + notice;
    }

    Allocation trial(Footnotes plan, float room, boolean emptyBody) throws IOException {
        if (!accepts(plan)) throw new IOException("上一条脚注尚有续排内容，无法在当前注区插入新注");
        var area = isEmpty() ? plan.format() : format();
        var rows = isEmpty() ? plan.atStart() : plan.rows();
        var divider = area.separator();
        if (area.columns() != null) {
            var all = joined(rows(), rows);
            float available = room - divider.box().height();
            var attempt = area.columns().fit(all, available);
            if (!attempt.tail().isEmpty() && area.notice().height() > 0)
                attempt = area.columns().fit(all, available - area.notice().height());
            if (attempt.tail().isEmpty()) return compose(area, all, null);
            // 后栏重排会改变行数。用注首标识判断本次引用是否进入，而非比较重排行号。
            if (isEmpty() ? !attempt.parts().isEmpty() : attempt.contains(Lists.first(rows).key())) {
                return new Allocation(area, attempt.accepted(), attempt.layout(divider), plan.remaining(attempt.tail()));
            }
            // 单个不可分组比整页还高时，沿用下方的逐行强制续排。
            if (!emptyBody || !isEmpty()) return null;
        }
        int count = singleColumn(rows, area, room, emptyBody);
        if (count == 0) return null;
        var rest = plan.remaining(rows.subList(count, rows.size()));
        return compose(area, joined(rows(), rows.subList(0, count)), rest);
    }

    private int singleColumn(List<FootnoteLine> rows, Format area, float room, boolean emptyBody) throws IOException {
        var divider = area.separator();
        float prior = isEmpty() ? 0 : Lists.last(rows()).band().after();
        float used = isEmpty() ? divider.box().height() : box().height() - prior;
        int next = 0, partial = 0, lastFit = 0;
        while (next < rows.size()) {
            var line = rows.get(next).band();
            used += line.gapAfter(prior) + line.box().height();
            prior = line.after();
            float height = used + (legacy ? 0 : prior);
            if (height > room) break;
            next++;
            if (height + area.notice().height() <= room) {
                lastFit = next;
                if (!line.keepNext() || line.pageAfter() || next == rows.size()) partial = next;
            } else if (legacy) break;
            if (line.pageAfter()) break;
        }
        if (legacy || next < rows.size()) next = partial;
        if (next == 0 && isEmpty()) {
            // 超长同页段按可容纳的最大行数拆分。新版先尝试在独立续页放下整段。
            if (emptyBody && lastFit == 0) throw new IOException("单行脚注高于页面可用区域");
            if (emptyBody || legacy) next = lastFit;
        }
        return next;
    }

    float commit(Allocation accepted) {
        if (reservation != null && (accepted.remainder() != null ||
                accepted.rows().stream().anyMatch(row -> reservation.through().equals(row.key())))) endPreview();
        current = accepted;
        return Lists.last(current.rows()).band().after();
    }

    List<PdfLayout.Placed> placed(float left, float top) {
        if (isEmpty()) return completed == Box.EMPTY ? List.of() : List.of(new PdfLayout.Placed(completed, 0, 0));
        var all = new ArrayList<PdfLayout.Placed>(3);
        if (completed != Box.EMPTY) all.add(new PdfLayout.Placed(completed, 0, 0));
        all.add(new PdfLayout.Placed(box(), left, top));
        if (remainder() != null) all.add(new PdfLayout.Placed(format().notice(), left, top + box().height()));
        return all;
    }
}

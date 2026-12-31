package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PageFootnotes.Calls;
import org.docplum.docx.internal.export.pdf.PageFootnotes.Footnotes;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Cut;
import org.docplum.docx.internal.export.pdf.PdfTables.Trial;
import org.docplum.docx.internal.export.pdf.RowGroups.Group;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.Table;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

/**
 * 在一次栏位试排中，引用所属的正文片段和为它留位的脚注必须共同被接纳或撤销。
 * 同页组把组中已确定的引用作为前缀，末行与独立表格行使用相同的试切和前栏冲突检查。
 */
record RowNotes(PageFootnotes area, boolean legacy, float limit, float windowBottom, boolean shortColumn, float previousBottom,
                Reader reader) {
    interface Reader { Footnotes read(List<Note> notes, Calls calls) throws IOException; }

    record Offer(Footnotes plan, Table owner, float reserve, boolean conflict, boolean delayed, float top) {
        float room(float available) { return conflict ? Float.NEGATIVE_INFINITY : available - reserve; }
        boolean excludes(float anchor) { return conflict || anchor > top + .01f; }
    }
    record Fragment(Cut cut, Offer offer) {}

    // 新版在已有脚注的页面也保留正文末行下留白和段后距，后续段落不必再次引用脚注。
    // 提前平衡各栏时，整页脚注占用栏底以外的空间，不能重复从短栏扣除。
    float reserve(float minimum, Band last) {
        return space(minimum, trailing(last)).cost();
    }

    // 脚注从栏底或页底占位。行片若已受浮动对象截短，只扣与当前窗口实际相交的部分。
    private float inWindow(float reserve) {
        return Math.max(0, reserve - Math.max(0, limit - windowBottom));
    }

    // 物理注区上沿约束已落位的前栏与独立表。当前短栏只扣与本栏相交的部分。
    private record Space(float top, float cost) {
        static final Space NONE = new Space(Float.POSITIVE_INFINITY, 0);
    }

    static float trailing(Band last) {
        return last.box().leadingBelow() + last.after();
    }

    private Space space(float minimum, float below) {
        if (minimum <= 0 && (area.isEmpty() || legacy)) return Space.NONE;
        float height = minimum + area.height();
        float top = area.ceiling(height);
        float cost = minimum <= 0 || shortColumn ? Math.max(0, limit + below - top)
                : Math.max(minimum, limit - top) + below;
        return new Space(top, inWindow(cost));
    }

    private Offer quote(Footnotes plan, Band last, Table owner) {
        return quote(plan, trailing(last), owner);
    }

    private Offer quote(Footnotes plan, float below, Table owner) {
        boolean delayed = area.followsDeferred(owner);
        var space = delayed ? Space.NONE : space(plan.minimum(), below);
        boolean conflict = !area.accepts(plan) || plan != Footnotes.NONE && previousBottom > space.top();
        return new Offer(plan, owner, space.cost(), conflict, delayed, space.top());
    }

    // 带引用的正文组遇到前栏已占用的注区时，下一栏仍放不下。旧版允许延后放注。
    Break groupAdvance(Footnotes plan, boolean body) {
        if (plan == Footnotes.NONE) return Break.LINE;
        if (!legacy && body) return quote(plan, 0, null).conflict() ? Break.PAGE : Break.LINE;
        return area.accepts(plan) ? Break.LINE : Break.COLUMN;
    }

    // 锚点随引用所在行移动。短栏和已预留的注区仍按本窗口实际相交的高度扣除。
    float through(List<Note> notes, float below) throws IOException {
        if (notes.isEmpty()) return windowBottom;
        return quote(reader.read(notes, Calls.LINE), below, null).room(windowBottom);
    }

    Offer whole(Band row) throws IOException {
        var plan = reader.read(row.box().notes(), row.splitter() == null ? Calls.LINE : Calls.ROW);
        return quote(plan, row, plan == Footnotes.NONE ? null : PdfTables.owner(row));
    }

    private Footnotes read(Band row, Calls calls, List<Note> prefix) throws IOException {
        return read(row.box().notes(), calls, prefix);
    }

    private Footnotes read(List<Note> notes, Calls calls, List<Note> prefix) throws IOException {
        return reader.read(prefix.isEmpty() ? notes : Stream.concat(prefix.stream(), notes.stream()).toList(), calls);
    }

    // 先由候选确定实收引用，再由所在窗口结算注高、页边障碍和已占高度。
    @FunctionalInterface interface Window { float room(Offer offer) throws IOException; }

    record GroupFit(boolean fits, Offer whole, List<Note> prefix) {}

    GroupFit project(Group group, List<Note> prefix, float available, Window window) throws IOException {
        var last = group.last();
        var whole = quote(read(last, Calls.ROW, prefix), last, PdfTables.owner(last));
        return new GroupFit(fits(group, prefix, whole, available, window), whole, prefix);
    }

    // 空栏不继承当前栏的脚注或障碍。仍只计算能与标题同时接纳的首片，不能扣掉后行的整注。
    boolean fitsFresh(Group group, GroupFit trial, float capacity) throws IOException {
        return fits(group, trial.prefix(), trial.whole(), capacity, offer ->
                offer.plan() == Footnotes.NONE ? capacity : capacity - area.completeHeight(offer.plan()));
    }

    private boolean fits(Group group, List<Note> prefix, Offer whole, float available, Window window) throws IOException {
        var last = group.last();
        float usable = window.room(whole);
        if (last.splitter() == null || last.box().notes().isEmpty() || whole.delayed())
            return usable >= 0 && group.fits(usable);
        if (Group.fitsHeight(last, group.height(), usable)) return true;
        float before = group.height() - last.fitHeight();
        float room = available - before;
        if (legacy) return search(last, whole, room, false, prefix) != null;
        var cuts = new PdfTables.NoteCuts(last, false, false, room);
        return choices(cuts, last, whole, room, prefix, offer -> window.room(offer) - before).best() != null;
    }

    /**
     * 一次行片试排的栏高。physical 是原窗口实余，extension 只属于定位表首片。
     * 附加预留同时约束正文和同页组，不能用已扣脚注的正文净空反推物理高度。
     */
    record Budget(Selection selection, float physical, float extension, float available) {
        float room() { return available - selection.offer.reserve(); }

        Budget hold(float reserved) {
            return reserved == 0 ? this : new Budget(selection, physical, extension, available - reserved);
        }

        // 整注是否延后看自然栏底，不借用定位表的纵向偏移，也不再扣一次尾注和分隔线。
        Footnotes commit(RowGroups.Accepted accepted, boolean fresh, float end, Endnotes endnotes) throws IOException {
            if (endnotes != null && !endnotes.allowsBodyDeferral()) return accepted.offer().plan();
            return selection.notes.commit(accepted.offer(), fresh, end, accepted.remaining(), physical, accepted.through());
        }
    }

    // 共享页底注区按带注首片选窗。旧版随栏注只有正文自身放得下时才回到图上、移注到后栏，
    // 连正文都放不下则仍由分页器把表头和首片一起移走。
    record Selection(RowPlacement window, RowNotes notes, Offer offer, boolean carry, Fit fit) {
        Budget budget(float y, float before, FloatingTables.FirstSlice first, boolean singleColumn) {
            float physical = window.bottom() - y - before;
            float extension = first == null ? 0 : first.limitShift(physical, singleColumn);
            return new Budget(this, physical, extension, physical + extension);
        }

        // 只有候选表确需缩短时才创建。只读新增引用，最后一条可直接沿用已试算的整组。
        TableCalls table(float anchor, float top, List<Note> all) { return new TableCalls(anchor, top, all); }

        final class TableCalls {
            private final float anchor, top;
            private final List<Note> all, calls = new ArrayList<>();
            private float room = Float.POSITIVE_INFINITY;

            TableCalls(float anchor, float top, List<Note> all) {
                this.anchor = anchor;
                this.top = top;
                this.all = all;
            }

            float room(Band row) throws IOException {
                if (row.box().notes().isEmpty()) return room;
                calls.addAll(row.box().notes());
                var part = calls.equals(all) ? offer : notes.quote(notes.reader.read(calls, Calls.LINE), 0, null);
                room = part.excludes(anchor) ? Float.NEGATIVE_INFINITY : part.top() - top;
                return room;
            }
        }

        // 换窗、后续预留变化或拆行条件改变时，不沿用原窗口的试切。
        Fragment split(Band row, float room, boolean fullColumn) throws IOException {
            boolean fixedPage = window.scope() == RowPlacement.Scope.PAGE_MARGINS;
            boolean force = fullColumn || fixedPage;
            return fit != null && fit.fragment() != null && fit.room() == room && fixedPage == force
                    ? fit.fragment() : notes.split(row, offer, room, force);
        }
    }

    private record Fit(Offer offer, Fragment fragment, float room) {}

    Selection select(RowPlacement window, Band row, float top) throws IOException {
        var scope = window.scope();
        boolean fixedPage = scope == RowPlacement.Scope.PAGE_MARGINS;
        RowNotes notes = this;
        Offer offer = whole(row);
        boolean carry = false;
        while (window.alternative() != null) {
            float room = window.space(top);
            var fit = notes.first(row, room, offer, fixedPage);
            if (fit != null) return new Selection(window, notes, offer, carry, fit);
            if (!fixedPage && legacy && !Group.fitsHeight(row, row.fitHeight(), room) && row.cut(room, false) == null) break;
            window = window.alternative();
            // 仍是同一栏、同一行的引用。只重算新窗口与注区的交集，不再读取注或猜测是否移注。
            notes = new RowNotes(area, legacy, limit, window.bottom(), shortColumn, previousBottom, reader);
            offer = notes.quote(offer.plan(), row, offer.owner());
            carry = scope == RowPlacement.Scope.COLUMN_NOTES;
        }
        return new Selection(window, notes, offer, carry, null);
    }

    // 表头下方只能放入行的一部分时，按试切实际带入的引用评估落点。
    Offer first(Band row, float available) throws IOException {
        var fit = first(row, available, whole(row), false);
        return fit == null ? null : fit.offer();
    }

    private Fit first(Band row, float available, Offer offer, boolean force) throws IOException {
        float room = available - offer.reserve();
        if (!offer.conflict() && Group.fitsHeight(row, row.fitHeight(), room)) return new Fit(offer, null, room);
        if (force && available <= 0) return null;
        var fragment = split(row, offer, room, force);
        return fragment == null ? null : new Fit(fragment.offer(), fragment, room);
    }

    Fragment fragment(Cut cut, Band row, Offer offer) throws IOException {
        return cut == null ? null : fragment(cut, row, offer, List.of());
    }

    Fragment split(Band row, Offer offer, float room, boolean fresh) throws IOException {
        if (row.splitter() != null && offer.plan() != Footnotes.NONE && !offer.delayed()) {
            var chosen = search(row, offer, room + offer.reserve(), fresh && !offer.conflict(), List.of());
            if (chosen != null || offer.conflict()) return chosen;
        }
        // 原行的所有引用未必出现在首片。也包括当前表格已有整注延后的情形。
        return fragment(row.cut(room, fresh), row, offer);
    }

    private Fragment fragment(Cut cut, Band row, Offer offer, List<Note> prefix) throws IOException {
        var head = cut.first();
        var plan = fragmentPlan(head.box().notes(), row, offer, prefix);
        return new Fragment(cut, quote(plan, head, offer.owner()));
    }

    private Footnotes fragmentPlan(List<Note> notes, Band row, Offer offer, List<Note> prefix) throws IOException {
        return !legacy && notes.equals(row.box().notes()) ? offer.plan() : read(notes, Calls.FRAGMENT, prefix);
    }

    private record Option(Trial trial, Offer offer, float room) {
        Option withTrial(Trial next) { return new Option(next, offer, room); }
        Fragment finish() { return new Fragment(trial.finish(), offer); }
        boolean fits() { return nearestLayoutUnit(trial.fitHeight()) <= nearestLayoutUnit(room); }
    }

    private record Choices(Option best, Option overflow) {}

    // 同页试高只需知道有没有合法断点。正式分片再按选定引用延伸余行、生成首片和续片。
    private Choices choices(PdfTables.NoteCuts cuts, Band row, Offer offer, float available,
                            List<Note> prefix, Window window) throws IOException {
        int low = 1, high = (int) Math.floor(Math.min(available, row.box().height() - .02f) * 20);
        Option best = null, overflow = null, prior = null;
        while (low <= high) {
            int mid = low + (high - low) / 2;
            var trial = cuts.at(mid / 20f);
            if (trial == null) {
                low = mid + 1;
                continue;
            }
            var notes = trial.notes();
            if (prior != null && notes.equals(prior.trial().notes())) {
                prior = prior.withTrial(trial);
            } else {
                // 切开的表格行已将边框计入断点，没有正文末行下留白和段后距。
                var cost = quote(fragmentPlan(notes, row, offer, prefix), 0, offer.owner());
                prior = new Option(trial, cost, window.room(cost));
            }
            if (prior.fits()) {
                best = prior;
                low = mid + 1;
            } else {
                overflow = prior;
                high = mid - 1;
            }
        }
        // 同一物理行界还可能有较短的引用前缀。逐次退回末注所在行，不撤销已能放下的引用。
        var rejected = legacy || overflow == null ? null : overflow.trial();
        while (rejected != null) {
            var cut = rejected.beforeLastNote();
            if (cut == null || best != null && !best.trial().prefixOf(cut)) break;
            var cost = quote(fragmentPlan(cut.notes(), row, offer, prefix), 0, offer.owner());
            var reduced = new Option(cut, cost, window.room(cost));
            if (reduced.fits()) {
                best = reduced;
                break;
            }
            rejected = cut;
        }
        return new Choices(best, overflow);
    }

    private Fragment search(Band row, Offer offer, float available, boolean force, List<Note> prefix) throws IOException {
        var cuts = new PdfTables.NoteCuts(row, legacy, force, available);
        var candidates = choices(cuts, row, offer, available, prefix, cost -> cost.room(available));
        var best = candidates.best();
        var overflow = candidates.overflow();
        // 空栏没有更早的可用断点，首片能放下而首条脚注无法起排。
        // 连段脚注仍允许正文占满栏高。其余情况只提交已选首片的引用，不把后文一起带入。
        if (best == null && force && overflow != null) {
            var call = overflow.offer();
            float room = available - overflow.trial().fitHeight();
            if (room >= -.01f && !call.conflict() && area.cannotStart(call.plan(), room + .01f)) {
                if (legacy) return overflow.finish();
                if (area.keepWhole(call.plan())) {
                    var cut = row.cut(available, true, available);
                    if (cut != null) return fragment(cut, row, offer, prefix);
                }
                return new Fragment(overflow.trial().finish(), new Offer(call.plan(), call.owner(), 0, false, true, Float.POSITIVE_INFINITY));
            }
        }
        if (legacy) return allowCarriedNote(best == null ? null : best.finish(),
                overflow == null ? null : overflow.finish(), available);
        if (best == null) return null;
        var trial = best.trial();
        float space = best.room();
        if (!trial.notes().isEmpty()) {
            if (best.offer().plan() == Footnotes.NONE) return best.finish();
            float full = area.addedHeight(best.offer().plan());
            space = available - space(full, 0).cost();
            trial = preferNotes(cuts, trial, space);
        }
        var expanded = cuts.extend(trial, space);
        if (expanded != null && expanded.notes().equals(trial.notes())) trial = expanded;
        if (trial == best.trial()) return best.finish();
        var next = best.withTrial(trial);
        return next.fits() ? next.finish() : best.finish();
    }

    // 旧版允许本页多排一个带引用的片段，新脚注转到续页，只留到这条引用为止。
    private Fragment allowCarriedNote(Fragment best, Fragment overflow, float available) throws IOException {
        if (overflow == null) return best;
        var head = overflow.cut().first();
        var notes = head.box().notes();
        List<Note> prior = best == null ? List.of() : best.cut().first().box().notes();
        if (notes.size() <= prior.size() || !notes.subList(0, prior.size()).equals(prior)) return best;
        float cost;
        if (prior.isEmpty()) {
            if (area.isEmpty() && (notes.size() == 1 || head.fitHeight() <= overflow.cut().minimum())) return best;
            cost = reserve(reader.read(notes, Calls.LINE).minimum(), head);
        } else cost = best.offer().reserve();
        return nearestLayoutUnit(head.fitHeight()) <= nearestLayoutUnit(available - cost) ? overflow : best;
    }

    Footnotes commit(Offer offer, boolean fresh, float end, Group group, float available,
                     PageFootnotes.BodyEnd through) throws IOException {
        var note = offer.plan();
        if (legacy) return area.acceptBody(note, through);
        if (note == Footnotes.NONE && !area.hasDeferred()) return note;
        if (!offer.delayed()) {
            // 新版整段脚注即使在页首也放不下时，后续正文仍可使用本页。
            if (!fresh || !area.keepWhole(note)) return note;
            float room = area.bottom(note.minimum()) - end + .01f;
            if (note.minimum() <= room && (group == null || !group.linkedRows()
                    || group.fits(available - note.minimum()) || !group.fits(available))) return note;
        }
        area.defer(note, offer.owner());
        return Footnotes.NONE;
    }

    // 已选定能容纳的引用后，先排这些引用的脚注，再用余量容纳同格后面的无引用内容。
    // 不能直接按整注扣高，否则放不下整注时会丢掉引用本身。
    private static Trial preferNotes(PdfTables.NoteCuts cuts, Trial best, float space) throws IOException {
        var calls = best.notes();
        if (best.fitHeight() <= space + .01f) return best;
        var cut = space <= 0 ? null : cuts.at(space);
        if (cut != null && cut.notes().equals(calls)) return cut;

        // 整注排不下就停在最后一条引用。续注或孤行控制腾出的空间不再填入后续正文。
        int low = 1, high = (int) Math.ceil(best.fitHeight() * 20);
        var required = best;
        while (low <= high) {
            int mid = low + (high - low) / 2;
            var trial = cuts.at(mid / 20f);
            if (trial != null && trial.notes().equals(calls)) {
                high = mid - 1;
                required = trial;
            } else low = mid + 1;
        }
        return required;
    }
}

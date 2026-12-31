package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PageExclusions.FloatingPicture;
import org.docplum.docx.internal.export.pdf.PageExclusions.Reservation;
import org.docplum.docx.internal.export.pdf.PdfLayout.Placed;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Region;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section;
import org.docplum.docx.internal.model.section.Section.Columns;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 记录纸面固定对象的实际落位。只在与前文相交的页上借用几何，锚点仍在原处提交。 */
final class FixedWrapPlan {
    private final List<Region> areas = new ArrayList<>();
    private final List<TableArea> tables = new ArrayList<>();
    private boolean conflict;
    private final List<Exclusion> rows = new ArrayList<>();
    private final List<FloatingPicture> accepted = new ArrayList<>();
    private final List<FloatingPicture> onRows = new ArrayList<>();
    private final List<FrameArea> frames = new ArrayList<>();
    private final Map<Block, FramedParagraphs.Area> expected = new IdentityHashMap<>();
    private boolean frameConflict;
    private List<FrameArea> pending;

    record FrameArea(Block source, FramedParagraphs.Area area) {}

    void observe(PdfTables.RowExtent row, Placed placed, PdfLayout.Band accepted, RowPlacement.Trial trial) {
        if (row.positioned() || RowPlacement.occupied(accepted) <= 0) return;
        rows.add(new Exclusion(placed.x() + row.left(), placed.x() + row.right(),
                placed.y(), placed.y() + RowPlacement.occupied(accepted)));
        for (var target : trial.frames()) {
            var prior = expected.putIfAbsent(target.source(), target.area());
            if (prior != null && !prior.equals(target.area())) frameConflict = true;
        }
    }

    // 分节和强制换栏都不能证明同页。实际落位后，逐一核对投影是否到位、是否压住已排表行。
    void observe(FramedParagraphs frame, FramedParagraphs.Area area) {
        if (frame.followsText()) return;
        frames.add(new FrameArea(frame.source(), area));
        if (pending != null) pending.removeIf(target -> target.source() == frame.source());
        var used = expected.remove(frame.source());
        if (used != null && !used.equals(area)) frameConflict = true;
        if (!frameConflict && !rows.isEmpty()) frameConflict = rows.stream().anyMatch(area.footprint()::intersects);
    }

    private boolean reviseFrames() { return frameConflict || !expected.isEmpty(); }

    // 只借同页实际落下、且在本轮仍未提交的框。上一轮已移页的锚点不能因撤掉
    // 占位又回到这页，否则表行和带注框会来回改变对方的页码。
    List<FrameArea> project(PageExclusions.Window window, PdfTables.RowExtent row, BodyIndex.RowAhead ahead,
                            Replay replay, int physical) {
        if (row.positioned()) return List.of();
        var prior = replay.at(physical);
        if (prior == null || !prior.reviseFrames()) {
            if (ahead == null || replay.blocked(ahead.frame().source(), physical)) return List.of();
            return List.of(window.project(ahead.frame()));
        }
        // 只在确需回排的页面建立待投影列表。帧提交后从后续行的试排输入中退出。
        if (pending == null) {
            pending = new ArrayList<>(prior.frames);
            for (var seen : frames) pending.removeIf(f -> f.source() == seen.source());
        }
        return pending;
    }

    // 同一原表的各片可分别移页。断点指向已消费源位置，不能用重排后会变化的纸面坐标作键。
    private record Source(Block block, TableSlice.Point from) {
        Source(Block block) { this(block, TableSlice.Point.START); }

        @Override public boolean equals(Object o) {
            return o instanceof Source other && block == other.block && from.equals(other.from);
        }

        @Override public int hashCode() { return 31 * System.identityHashCode(block) + from.hashCode(); }
    }

    // 回排只借上一次实收的几何。已离开的页或栏不能因撤销该占位让同一锚点来回跳。
    private record Slot(int page, int column) {
        Slot later(Slot other) {
            return page < other.page || page == other.page && column < other.column ? other : this;
        }

        Slot following(int columns) {
            return column + 1 < columns ? new Slot(page, column + 1) : new Slot(page + 1, 0);
        }

        FloatingTables.Advance advance(int physical, int current) {
            if (physical < page) return FloatingTables.Advance.PAGE;
            return physical == page && current < column ? FloatingTables.Advance.COLUMN : null;
        }
    }

    // 一个试排窗口只有一对物理页栏。整表预放和实际分片遵守同一来源下界。
    record Cursor(Replay replay, int page, int column) {
        FloatingTables.Advance advance(Table table, TableSlice.Point from) {
            if (replay.minimum.isEmpty()) return null;
            var min = replay.minimum.get(new Source(table, from));
            return min == null ? null : min.advance(page, column);
        }

        // 已借用的片可在同页改由后栏接收。撤销旧投影不取消原稿的水平参照，
        // 只在同页、同一段来源内沿用，换纸以后按目标页重新定位。
        int reference(Table table, TableSlice.Point from) {
            var prior = replay.anchors.get(page);
            if (prior != null) {
                for (var t : prior.tables) {
                    var anchor = t.area();
                    if (anchor.source() != table) continue;
                    // 实际断点可以在回排后延展。同页同栏追加的行仍沿用首行的原始定位栏。
                    var first = replay.landed.get(t.source());
                    if (anchor.slice().consumes(from) || first != null && first.page() == page && first.column() == column)
                        return Math.min(column, anchor.column());
                }
            }
            return column;
        }

        void land(TableSlice slice) {
            if (!replay.active()) return;
            var source = new Source(slice.table(), slice.from());
            replay.landed.put(source, new Slot(page, column));
            // 断点也可能并入另一片。只在对应行组被完整接纳时，才核销组内消失的旧断点。
            if (slice.until().row() > slice.from().row() && !replay.pending.isEmpty())
                replay.pending.removeIf(old -> old.block() == slice.table() && slice.consumes(old.from()));
        }
    }

    // 前栏注区随正文移动后，同一起点的首片可接纳更多内容。只有来源区间、引用或
    // 接纳页栏的变化才形成新的重试，坐标只用于检查借用占区是否仍有效。
    private record Attempt(Source source, Slot slot, TableSlice.Point until, List<String> notes, List<String> calls) {
        // 同一来源区间和注集合只因停滞恢复一次占位或前移一次下界。
        Attempt exhausted() { return new Attempt(source, null, until, notes, calls); }

        static Attempt dropped(Source source, Slot now) { return new Attempt(source, now, null, List.of(), List.of()); }
    }

    static final class Replay {
        static final Replay NONE = new Replay(Map.of());
        private final Map<Integer, FixedWrapPlan> targets, anchors;
        private final Map<Source, Slot> minimum;
        private final Set<Attempt> revised;
        private final Map<Source, Slot> landed = new HashMap<>();
        private final Set<Source> pending;

        Replay(Map<Integer, FixedWrapPlan> targets) {
            this(targets, Map.of(), Set.of(), targets);
        }

        private Replay(Map<Integer, FixedWrapPlan> targets, Map<Source, Slot> minimum, Set<Attempt> revised,
                       Map<Integer, FixedWrapPlan> anchors) {
            this.anchors = anchors;
            this.targets = targets;
            this.minimum = minimum;
            this.revised = revised;
            pending = new HashSet<>(minimum.keySet());
            for (var target : targets.values()) {
                for (var area : target.tables) pending.add(area.source());
            }
        }

        boolean active() { return this != NONE; }

        FixedWrapPlan at(int physical) { return targets.get(physical); }

        boolean moved(Table table) { return minimum.containsKey(new Source(table)); }

        private boolean blocked(Block source, int physical) {
            var min = minimum.get(new Source(source));
            return min != null && physical < min.page();
        }

        Cursor cursor(int physical, int column) { return new Cursor(this, physical, column); }

        boolean deferred(PdfLayout.Box box, FramedParagraphs deferred, int physical) {
            if (deferred == null && !active()) return false;
            var frame = FramedParagraphs.wrapping(box);
            if (frame == null) return false;
            var prior = at(physical);
            return frame == deferred || prior != null && prior.expected.containsKey(frame.source())
                    || blocked(frame.source(), physical);
        }

        record Decision(boolean accept, Replay retry) {}

        Decision review(int first, List<FixedWrapPlan> pages) {
            for (int i = 0; i < pages.size(); i++)
                for (var frame : pages.get(i).frames) landed.put(new Source(frame.source()), new Slot(first + i, 0));
            boolean stable = pages.stream().noneMatch(FixedWrapPlan::conflict)
                    && minimum.keySet().stream().allMatch(k -> landed.containsKey(k) || !pending.contains(k));
            for (var entry : targets.entrySet()) {
                int i = entry.getKey() - first;
                if (i < 0 || i >= pages.size() || !entry.getValue().sameAs(pages.get(i))) stable = false;
            }
            if (stable) return new Decision(true, NONE);
            return new Decision(false, revise(first, pages));
        }

        // 换栏但纸面占区不变时，原占位仍然有效。随文横轴改变时撤销旧占位，
        // 在实际到达的栏重新定位。前一张表的避让还可能首次暴露后一张表和前文的碰撞。
        private Replay revise(int first, List<FixedWrapPlan> pages) {
            var next = new HashMap<Integer, FixedWrapPlan>();
            var floors = new HashMap<>(minimum);
            var refreshed = new HashSet<>(revised);
            for (var entry : targets.entrySet()) {
                int number = entry.getKey(), i = number - first;
                var prior = entry.getValue();
                var keep = new FixedWrapPlan();
                keep.areas.addAll(prior.areas);
                keep.onRows.addAll(prior.onRows);
                for (var frame : prior.frames) {
                    var block = new Source(frame.source());
                    var now = landed.get(block);
                    if (now != null && now.page() > number) floors.putIfAbsent(block, new Slot(number + 1, 0));
                    else keep.frames.add(frame);
                }
                keep.frameConflict = prior.frameConflict;
                keep.expected.putAll(prior.expected);
                for (var area : prior.tables) {
                    var source = area.source();
                    var now = landed.get(source);
                    var actual = i >= 0 && i < pages.size() ? pages.get(i).find(source) : null;
                    if (area.sameAs(actual)) keep.tables.add(area);
                    else if (i >= 0 && i < pages.size() && pages.get(i).merged.contains(source))
                        refreshed.add(Attempt.dropped(source, now));
                    else if (now != null && now.page() > number) floors.merge(source, new Slot(number + 1, 0), Slot::later);
                    else if (now != null && now.page() == number && now.column() > area.area().column()) {
                        floors.merge(source, now, Slot::later);
                    } else if (actual != null && refreshed.add(actual.attempt(number))) keep.tables.add(actual.preview());
                    else if (now != null && now.page() < number
                            || now == null && !pending.contains(source)) {
                        refreshed.add(Attempt.dropped(source, now));
                    } else keep.tables.add(area);
                }
                if (!keep.tables.isEmpty() || !keep.areas.isEmpty() || !keep.onRows.isEmpty() || !keep.frames.isEmpty() || keep.reviseFrames())
                    next.put(number, keep);
            }
            for (int i = 0; i < pages.size(); i++) {
                int number = first + i;
                var before = at(number);
                for (var area : pages.get(i).tables) {
                    if (area.area().use() != PageExclusions.Use.PREVIEW) continue;
                    if (before != null && before.find(area.source()) != null) continue;
                    if (refreshed.add(area.attempt(number))) next.computeIfAbsent(number, key -> new FixedWrapPlan()).tables.add(area);
                }
            }
            // 每轮必须确定新的来源下界或新的实际断点，不能用浮点坐标轮询。
            if (floors.equals(minimum) && refreshed.size() == revised.size()) {
                // 借位改变前文或随文注，新的实收区又把前文推回原处。仅在其余来源也不能推进时，
                // 优先恢复已撤销的实际占位，已有占位反复失效时再让该片移栏。不能推进则回滚。
                for (int i = 0; i < pages.size(); i++) {
                    int number = first + i;
                    for (var actual : pages.get(i).tables) {
                        var plan = next.get(number);
                        var prior = plan == null ? null : plan.find(actual.source());
                        if (prior == null ? actual.area().use() != PageExclusions.Use.PREVIEW : prior.sameAs(actual)) continue;
                        var trial = actual.attempt(number);
                        if (!refreshed.add(trial.exhausted())) continue;
                        if (prior == null) {
                            // 先前的投影曾因别处改页而被撤销。前文已稳定，须恢复当前实收的占位。
                            next.computeIfAbsent(number, key -> new FixedWrapPlan()).tables.add(actual);
                        } else {
                            plan.tables.removeIf(t -> t == prior);
                            floors.put(trial.source(), trial.slot().following(actual.owner().columns().count()));
                        }
                        return new Replay(next, floors, refreshed, anchors);
                    }
                }
                return NONE;
            }
            return new Replay(next, floors, refreshed, anchors);
        }
    }

    private TableArea find(Source source) {
        for (var area : tables) if (area.source().equals(source)) return area;
        return null;
    }

    // 同一表可能从第二栏改在第三栏接纳。核对原节和原表的身份及纸面范围，不绑定候选栏号。
    private record TableArea(Section first, Section owner, Paper paper, Reservation area, List<String> notes) {
        Source source() { return new Source(area.source(), area.start()); }

        Attempt attempt(int physical) {
            var slice = area.slice();
            return new Attempt(source(), new Slot(physical, area.column()), slice.until(), notes, slice.notes());
        }

        TableArea preview() {
            var item = new Reservation(area.zone(), area.source(), PageExclusions.Use.PREVIEW, area.slice(), area.column());
            return new TableArea(first, owner, paper, item, notes);
        }

        boolean sameAs(TableArea other) {
            return other != null && first == other.first && owner == other.owner && paper.equals(other.paper)
                    && source().equals(other.source()) && area.sameBounds(other.area.zone())
                    && area.slice().until().equals(other.area.slice().until())
                    && area.slice().notes().equals(other.area.slice().notes())
                    && notes.equals(other.notes);
        }
    }

    private TableArea tail;
    private final Set<Source> merged = new HashSet<>();

    void observe(Section first, Section owner, Paper paper, List<Placed> content, Reservation area, FixedWrapPlan prior) {
        if (area == null) return;
        List<String> notes = null;
        if (tail != null && tail.owner == owner && tail.area.column() == area.column()
                && tail.paper.equals(paper)) {
            var joined = tail.area.slice().followedBy(area.slice());
            if (joined != null) {
                // 每行仍登记来源和实收位置。它已并入前片时不再单独保留旧投影。
                if (prior != null) merged.add(new Source(area.source(), area.start()));
                if (!tables.isEmpty() && Lists.last(tables) == tail) Lists.removeLast(tables);
                notes = tail.notes;
                var why = tail.area.use() == PageExclusions.Use.PREVIEW ? tail.area.use() : area.use();
                area = new Reservation(joined, why, area.column());
            }
        }
        if (notes == null) notes = content.stream().flatMap(r -> r.box().notes().stream()).map(Note::key).toList();
        var current = new TableArea(first, owner, paper, area, notes);
        tail = current;
        boolean borrowed = prior != null && prior.find(current.source()) != null;
        if (!borrowed) {
            if (area.use() != PageExclusions.Use.PREVIEW) return;
            conflict = true;
        }
        tables.add(current);
    }

    boolean conflict() { return conflict || reviseFrames(); }

    void observe(List<Placed> content, Paper paper, Columns columns, List<Region> full, List<FloatingPicture> sides) {
        for (var area : full) {
            if (!area.fixed()) continue;
            for (int c = 0; c < columns.count(); c++) {
                float x = columns.left(paper, c), width = columns.width(paper, c);
                if (area.crosses(x, width)) add(content, area.drawing(), x, width, area.top(), area.bottom());
            }
        }
        for (var picture : sides) {
            accepted.add(picture);
            // 通栏投影只约束被盖满的栏。同图可能只伸入相邻栏的一部分，仍须核对实收表行。
            cover(content, paper, columns, picture);
            if (rows.isEmpty()) continue;
            // 表行按真实外框选侧带。它未必占满整栏，只有实收的行与图形相交才借给表格重排。
            if (rows.stream().anyMatch(picture.zone().tableBounds()::intersects)) {
                conflict = true;
                onRows.add(picture);
            }
        }
    }

    private void cover(List<Placed> content, Paper paper, Columns columns, FloatingPicture picture) {
        if (!Region.fixed(picture.drawing())) return;
        for (int c = 0; c < columns.count(); c++) {
            float x = columns.left(paper, c), width = columns.width(paper, c);
            if (!picture.covers(x, width)) continue;
            add(content, picture.drawing(), x, width, picture.zone().top(), picture.zone().bottom());
        }
    }

    private void add(List<Placed> content, Drawing drawing, float x, float width, float top, float bottom) {
        if (bottom <= top) return;
        areas.add(new Region(top, bottom, x, x + width, drawing, null));
        if (conflict) return;
        for (var row : content) {
            if (row.x() < x || row.x() >= x + width || row.contentTop() >= bottom - .01f) continue;
            if (row.contentBottom() > row.contentTop() && row.contentBottom() > top + .01f) {
                conflict = true;
                break;
            }
        }
    }

    void reserve(Section first, PageExclusions exclusions, List<Region> obstacles) {
        obstacles.addAll(areas);
        exclusions.reserveForRows(onRows);
        for (var table : tables) if (first == table.first) exclusions.commit(table.area, 0);
    }

    // 排版可复制图形，保留原锚点的次序对象。图层数值相同不代表同一个对象。
    boolean sameAs(FixedWrapPlan next) {
        if (areas.size() != next.areas.size() || tables.size() != next.tables.size()) return false;
        for (var area : tables) if (!area.sameAs(next.find(area.source()))) return false;
        for (var picture : onRows) {
            if (next.accepted.stream().noneMatch(pic -> pic.matches(picture.drawing()) && picture.zone().equals(pic.zone())))
                return false;
        }
        for (var a : areas) {
            if (next.areas.stream().noneMatch(b -> a.drawing().anchor().order() == b.drawing().anchor().order()
                    && a.top() == b.top() && a.bottom() == b.bottom()
                    && a.left() == b.left() && a.right() == b.right())) return false;
        }
        return true;
    }
}

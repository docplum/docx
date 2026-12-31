package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.export.pdf.PdfLayout.Placed;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Region;
import org.docplum.docx.internal.layout.floating.TextWrap;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.Columns;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.docplum.docx.internal.layout.floating.AnchorPosition.fitOffset;
import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

/** 侧绕图、浮表及图文框都按纸面坐标提交。连续分节只重建投影，不平移已提交的避让区。 */
final class PageExclusions {
    // 只有借用页脚上方的空白时才需要证明实际绘制下沿。环绕间距不属于图形，
    // 而描边可以伸到已声明的效果框之外。不能从外框可靠还原的对象不借空间。
    static float paintBottom(Drawing drawing, float bottom) {
        float extra = Math.max(0, drawing.effect().bottom());
        if (drawing instanceof Picture p && p.orientation().degrees() == 0 && p.shadow() == null
                && p.frame().sides() == null && p.frame().plane() == null && p.frame().border().width() == 0)
            return bottom + extra;
        if (drawing instanceof Shape s && s.orientation().degrees() == 0 && !s.orientation().flipV()
                && s.shadow() == null && s.glow() == null && s.text() == null) {
            var path = ShapePath.shadowPath(s);
            if (path.height() > 0 && path.details().isEmpty())
                return bottom + Math.max(0, path.paintedInsets(s).bottom());
        }
        return Float.POSITIVE_INFINITY;
    }

    record FloatingPicture(int block, Drawing drawing, float x, float y, Exclusion zone) {
        FloatingPicture(int block, Drawing drawing, float x, float y) {
            this(block, drawing, x, y, Exclusion.of(drawing, x, y));
        }

        boolean matches(Drawing source) { return drawing.anchor().order() == source.anchor().order(); }

        float bottom() { return y + drawing.height() + drawing.turnInset(); }

        boolean covers(float left, float width) {
            return !zone.tight() && zone.left() <= left && zone.right() >= left + width;
        }

        FloatingPicture fit(float lineBottom, float limit) {
            float top = fitOffset(drawing, y, lineBottom, limit);
            return top == y ? this : new FloatingPicture(block, drawing, x, top);
        }

        Exclusion inColumn(float left) { return zone.translated(-left, 0); }
    }

    // 待选栏底不同，正文锚点的落栏和坐标也会变化。试排只共享已提交的纸面几何，
    // 按目标栏重新投影；本次新排入的锚点随候选一起丢弃或由正式分页重建。
    record Window(List<Region> obstacles, PageExclusions sides, List<Exclusion> margins) {
        // 单栏只有固定页边对象时，上下窗口合起来就是本页实际可供表格使用的全部空间。
        // 正文浮动对象可以随锚点移动，浮表和多栏也有自己的后继落点。
        boolean onlyPageMargins() {
            return !margins.isEmpty() && obstacles.isEmpty() && sides.columns.count() == 1 && !sides.active(0);
        }

        // 侧绕图即使已从当前行的排除区移走，在上方空段中仍占用纸面。
        float freeAbove(int column, boolean legacy, float from, float top) {
            float width = sides.columns.width(sides.paper, column);
            float left = sides.columns.left(sides.paper, column);
            for (var zone : sides.rowZones(column, margins, legacy, null)) {
                if (zone.top() < top && zone.intersectsX(0, width)) from = Math.max(from, zone.bottom());
            }
            for (var region : obstacles) {
                if (region.top() < top && region.crosses(left, width)) from = Math.max(from, region.bottom());
            }
            return Math.max(0, top - from);
        }

        // 同一栏内，正文初排、续排和均栏试高都从纸面重投影页眉脚，叠加已接纳的正文占位。
        List<Exclusion> textZones(int column, float y, boolean includeMargins) {
            var zones = sides.zones(column);
            if (!includeMargins || margins.isEmpty()) return zones;
            var combined = new ArrayList<>(zones);
            sides.addMargins(combined, margins, column, y);
            return combined;
        }

        // 后文尚未进入当前栏，未必已经按本栏的页眉脚环绕区重排。
        // 只把贴住栏底、完全没有侧排空间的区间并入下边界。栏中间的障碍仍可跨越。
        float textRoom(int column, float y, float available) {
            if (margins.isEmpty()) return available;
            float left = sides.columns.left(sides.paper, column);
            float width = sides.columns.width(sides.paper, column);
            float room = available;
            // 页边区按顶边升序。自下往上并合相接区域，不再从已扣脚注的净空里重复减高度。
            for (var zone : Lists.reversed(margins)) {
                float bottom = y + room;
                if (zone.top() >= bottom || zone.bottom() < bottom - .01f || zone.tight()
                        || !zone.intersectsX(left, left + width)) continue;
                if (zone.inColumn(left, width).spansColumn(width)) room = zone.top() - y;
            }
            return room;
        }

        RowPlacement row(PdfTables.RowExtent row, RowPlacement.Lane lane, int column, boolean start,
                         float origin, PdfLayout.Band line, float limit, RowPlacement.Clearance above, RowPlacement.Scope scope) {
            var columns = sides.columns;
            float width = columns.width(sides.paper, column);
            // 末栏外是页边距，其余栏的右侧还要留给后文。坐标相对本栏起点。
            float outer = column + 1 == columns.count() ? sides.paper.width() - columns.left(sides.paper, column) : width;
            return RowPlacement.resolve(row, lane, start, width, outer, origin, line, limit,
                    sides.rowZones(column, margins, !row.positioned() && row.table().legacy(),
                            row.positioned() ? row.table() : null), above, scope);
        }

        // 只试已跨过且实际覆盖当前栏的上下环绕图。先回到最近的一幅，不跨过浮表预留。
        List<Float> earlier(int column, float top, float below) {
            float left = sides.columns.left(sides.paper, column), width = sides.columns.width(sides.paper, column);
            return obstacles.stream().filter(r -> r.drawing() != null && r.crosses(left, width)
                            && r.top() > top && r.top() < below)
                    .map(Region::top).distinct().sorted(Comparator.reverseOrder()).toList();
        }

        Window before(float bottom) {
            return new Window(obstacles.stream().filter(r -> r.top() < bottom).toList(), sides, margins);
        }

        // 一张表横移后可能撞到原来不相交的第二个框。相邻固定框共享试排，
        // 在原锚点正式落页前，不改已提交的纸面投影。
        FixedWrapPlan.FrameArea project(FramedParagraphs frame) {
            return new FixedWrapPlan.FrameArea(frame.source(), frame.area(sides.paper, 0, sides.odd));
        }

        Window withFrames(List<FixedWrapPlan.FrameArea> frames, int column) {
            var projected = trial();
            for (var frame : frames) projected.sides.commit(frame.area(), column);
            return projected;
        }

        Window trial() {
            var copy = new PageExclusions();
            copy.begin(sides.columns, sides.paper, sides.top, sides.odd, 0);
            copy.areas.addAll(sides.areas);
            copy.placed.addAll(sides.placed);
            copy.reserveForRows(sides.onRows);
            copy.landings.addAll(sides.landings);
            copy.tableEnd = sides.tableEnd;
            copy.closedNotes.addAll(sides.closedNotes);
            copy.paragraph = sides.paragraph;
            copy.reservations.addAll(sides.reservations);
            return new Window(new ArrayList<>(obstacles), copy, margins);
        }
    }

    // 几何相同的两个占位依然属于不同源对象。撤销时不能按坐标删除另一个对象。
    private record Projected(PaperArea owner, Exclusion zone) {}

    private record Projection(float left, float width, List<Exclusion> zones, List<Region> covered,
                              List<Projected> areas) {
        void add(PaperArea area) {
            var zone = area.inColumn(left, width);
            if (zone.intersectsX(0, width)) areas.add(new Projected(area, zone));
        }

        List<Exclusion> paperZones() {
            if (areas.isEmpty()) return zones;
            var all = new ArrayList<Exclusion>(areas.size() + zones.size());
            for (var item : areas) all.add(item.zone());
            all.addAll(zones);
            return all;
        }

        void add(FloatingPicture pic, boolean laterColumn) {
            var zone = pic.zone();
            if (!zone.intersectsX(left, left + width)) return;
            zones.add(pic.inColumn(left));
            // 后栏完整落在矩形内时，显式换栏符所在的行也须避开它。不能沿用到下一节的宽栏。
            if (laterColumn && pic.covers(left, width)) {
                covered.add(new Region(zone.top(), zone.bottom(), left, left + width));
            }
        }
    }

    private final List<FloatingPicture> placed = new ArrayList<>();
    // 只借实际挡住表行的侧绕区，正文和绘制仍等锚点到达。每个试排窗口独立消费。
    private List<FloatingPicture> onRows = List.of();

    void reserveForRows(List<FloatingPicture> pictures) {
        if (!pictures.isEmpty()) onRows = new ArrayList<>(pictures);
    }

    float beforeRows(Drawing drawing, float y) {
        for (var prior : onRows) if (prior.matches(drawing)) return prior.y();
        return y;
    }

    // 已落位的图文框与跨栏独立浮表按纸面保存，各栏只消费本栏的投影。
    interface PaperArea {
        Exclusion bounds();
        Exclusion inColumn(float left, float width);
    }
    private final List<PaperArea> areas = new ArrayList<>();
    // 临时首片、独立整表和已承载正文的环绕区分别持有原表。零行高并不表示独立定位。
    enum Use { PREVIEW, INDEPENDENT, FLOW }
    record Reservation(Exclusion zone, Table source, Use use, TableSlice slice, int column) implements PaperArea {
        Reservation(Exclusion zone, Table source, Use use) { this(zone, source, use, null, -1); }
        Reservation(TableSlice slice, Use use, int column) { this(slice.wrap(), slice.table(), use, slice, column); }
        TableSlice.Point start() { return slice == null ? TableSlice.Point.START : slice.from(); }

        boolean preview(Table table) { return use == Use.PREVIEW && source == table; }

        public Exclusion bounds() { return zone; }

        // 局部坐标减原点再还原到纸面会带入浮点尾差。用排版单位比较各边，不能吞掉一缇的变化。
        boolean sameBounds(Exclusion other) {
            return nearestLayoutUnit(zone.left() - other.left()) == 0
                    && nearestLayoutUnit(zone.right() - other.right()) == 0
                    && nearestLayoutUnit(zone.top() - other.top()) == 0
                    && nearestLayoutUnit(zone.bottom() - other.bottom()) == 0;
        }
        public Exclusion inColumn(float left, float width) { return zone.translated(-left, 0); }
    }
    private final List<Reservation> reservations = new ArrayList<>();
    // 由断行返回真正挡住整栏的投影；已有落位的普通表、同高的页边对象都不属于它。
    boolean behindKeptTable(int column, Exclusion boundary) {
        if (boundary == null || areas.isEmpty()) return false;
        var local = project(column);
        for (var entry : local.areas()) {
            if (entry.zone() == boundary && entry.owner() instanceof Reservation table
                    && table.use() == Use.PREVIEW && table.source().position().keep())
                return boundary.spansColumn(local.width());
        }
        return false;
    }

    private Reservation tail;
    // 正文绕排用的临时预留会随行进过期。实收记录同时保留该栏接纳时的绕排区和物理表片，直至整页定稿。
    private final List<Reservation> landings = new ArrayList<>();
    // 实收浮表的下沿约束整页脚注。侧文仍可从表旁继续，预放的绕排外距不计为实高。
    private float tableEnd = Float.NEGATIVE_INFINITY;
    float tableEnd() { return tableEnd; }

    // 前节或前栏的表底仍约束本页注区，但不能证明待均栏段落之间的表已经独立落位。
    boolean placed(Table table, int groups) {
        for (var item : landings) {
            var slice = item.slice();
            if (slice.table() == table && slice.from().equals(TableSlice.Point.START)
                    && slice.until().equals(TableSlice.Point.at(groups))) return true;
        }
        return false;
    }

    // 前栏脚注随纸面保留，只约束实际伸回其上方的浮表，不截短后栏正文。
    private final List<Exclusion> closedNotes = new ArrayList<>();

    // 随栏注只避让实收表框，预投影和绕排留白不占注区。换栏后按实际栏宽重新取交。
    List<Exclusion> tableBoxes(float left, float width) {
        if (landings.isEmpty()) return List.of();
        return landings.stream().map(item -> item.slice().zone()).filter(b -> b.intersectsX(left, left + width))
                .sorted(Comparator.comparingDouble(Exclusion::top)).toList();
    }

    // 分散对齐只能使用原行到下一个实收表框的净空。已在表侧的行保持原有横向避让。
    float roomBelow(int index, Placed line) {
        if (landings.isEmpty()) return Float.POSITIVE_INFINITY;
        for (var section : previous) {
            if (index < section.end()) return roomBelow(line, section.columns(), section.paper());
        }
        return roomBelow(line, columns, paper);
    }

    private float roomBelow(Placed line, Columns format, Paper sheet) {
        float left = format.left(sheet, line.column()), right = left + format.width(sheet, line.column());
        float end = line.contentBottom(), room = Float.POSITIVE_INFINITY;
        for (var item : landings) {
            var box = item.slice().zone();
            if (!box.intersectsX(left, right)) continue;
            // 同栏按接纳此行的绕排区分辨表前和表侧。外距或编码余量都不能用来穿过实框。
            float top = item.column() == line.column() ? Math.max(item.zone().top(), box.top()) : box.top();
            if (top >= end - .01f) room = Math.min(room, box.top() - end);
        }
        return Math.max(0, room);
    }

    void seal(Exclusion notes) { closedNotes.add(notes); }

    private final Map<Integer, Projection> projections = new HashMap<>();
    private Columns columns;
    private Paper paper;
    private float top;
    private boolean odd;

    // 连续节从首栏重新编号，已排的行保留旧栏界。下一栏分节则继续使用同一组栏。
    private record Previous(int end, Columns columns, Paper paper) {}
    private final List<Previous> previous = new ArrayList<>();

    void begin(Columns columns, Paper paper, float top, boolean odd, int placed) {
        if (placed > 0 && (previous.isEmpty() || Lists.last(previous).end() < placed)) {
            previous.add(new Previous(placed, this.columns, this.paper));
        }
        this.odd = odd;
        this.columns = columns;
        this.paper = paper;
        this.top = top;
        projections.clear();
    }

    // 与试排窗口同寿命。只有接纳行后才能确立本页段首，失败重试不得留下旧栏坐标。
    private SidePlacement.Origin paragraph;

    SidePlacement.Origin paragraph() { return paragraph; }

    void accept(SidePlacement.Origin value) {
        if (value != null) paragraph = value;
    }

    List<FloatingPicture> placed() { return placed; }
    boolean picturesEmpty() { return placed.isEmpty(); }

    boolean reachesStart() { return reachesStart(null); }

    // 正文要避开同页所有有效投影。预放另一张独立表时，有来源的表片由实收时的
    // occupied 核对，借给前文的绕排区不应改变前表原本的落位方式。
    boolean reachesStart(Table independent) {
        if (!reservations.isEmpty()) return true;
        for (var pic : placed) if (!pic.zone().passed(top)) return true;
        for (var area : areas) {
            if (independent != null && area instanceof Reservation r && r.slice() != null && r.source() != independent) continue;
            if (!area.bounds().passed(top)) return true;
        }
        return false;
    }

    private Projection project(int index) {
        return projections.computeIfAbsent(index, i -> {
            var column = new Projection(columns.left(paper, i), columns.width(paper, i),
                    new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            for (var area : areas) if (!area.bounds().passed(top)) column.add(area);
            for (var pic : placed) if (!pic.zone().passed(top)) column.add(pic, i > 0);
            return column;
        });
    }

    void commit(FloatingPicture pic, int current) {
        project(current);
        if (!onRows.isEmpty()) onRows.removeIf(prior -> prior.matches(pic.drawing()));
        placed.add(pic);
        for (var entry : projections.entrySet()) {
            if (entry.getKey() >= current) entry.getValue().add(pic, entry.getKey() > current);
        }
    }

    record FramePosition(FramedParagraphs.Area area, Point shift) {}

    FramePosition commit(FramedParagraphs frame, int current, float y) {
        var area = frame.area(paper, y, odd);
        var shift = TextWrap.NO_SHIFT;
        if (frame.followsText() && !reservations.isEmpty()) {
            var tables = reservations.stream().filter(r -> r.use() != Use.PREVIEW && r.source().position() != null
                    && r.source().position().noOverlap()).map(r -> r.zone().translated(-paper.left(), 0)).toList();
            var box = area.bounds().translated(-paper.left(), 0);
            shift = TextWrap.displacement(box, tables, paper.textWidth(), true);
            if (shift.x() != 0 || shift.y() != 0) area = area.translated(shift);
        }
        commit(area, current);
        return new FramePosition(area, shift);
    }

    void commit(PaperArea area, int current) {
        areas.add(area);
        for (var entry : projections.entrySet()) {
            if (entry.getKey() >= current) entry.getValue().add(area);
        }
    }

    // 栏间留白也可以容纳绕排距离。只有伸入已经排完的栏才需要回排前文。
    boolean reachesPriorColumn(int column, Exclusion local) {
        if (column == 0 || local.left() >= 0) return false;
        float previousRight = columns.left(paper, column - 1) + columns.width(paper, column - 1);
        return columns.left(paper, column) + local.left() < previousRight;
    }

    // 在本页版心内为禁叠整表选空位。和格内浮表一样，先按含外距的绕排框求位移，
    // 落位后另按实际表框验收。若找不到空位，不改变原位置和既有的移页判断。
    Point shift(Table table, int column, Exclusion local, float bottom) {
        if (landings.isEmpty()) return TextWrap.NO_SHIFT;
        var blockers = new ArrayList<Exclusion>();
        for (var item : landings) {
            var prior = item.slice();
            if (prior.table() != table && prior.preventsOverlap(table))
                blockers.add(prior.wrap().translated(-paper.left(), 0));
        }
        if (blockers.isEmpty()) return TextWrap.NO_SHIFT;
        var box = local.translated(columns.left(paper, column) - paper.left(), 0);
        var shift = TextWrap.displacement(box, blockers, paper.textWidth(), !table.position().textOffset());
        return box.bottom() + shift.y() <= bottom + .01f ? shift : TextWrap.NO_SHIFT;
    }

    // 同栏余文使用带文字间距的避让区，跨栏回排和碰撞复验使用实际表片。
    // 两者可以同时存在，都只在接纳本次试排后生效。换栏清除前者，换页重新定位后者。
    record TablePlacement(Reservation local, Reservation paper, FloatingTables.Footprint whole) {
        TableSlice slice() { return paper == null ? null : paper.slice(); }
    }

    List<TablePlacement> candidates(FloatingTables.Combined whole, PdfTables.RowExtent extent, RowGroups.Accepted accepted,
                                    RowPlacement.Start start, RowPlacement window, FixedWrapPlan.Cursor cursor, float top) {
        int column = cursor.column();
        if (whole != null) return whole(whole, column, top);
        if (extent == null || !extent.positioned()) return List.of();
        float left = columns.left(paper, column) + window.shift();
        var slice = extent.slice(accepted.cut(), accepted.line(), left, top + extent.topShift(cursor.page()));
        var area = new Reservation(start == null ? slice : start.includeHeader(slice), Use.INDEPENDENT, column);
        return List.of(new TablePlacement(null, area, null));
    }

    private List<TablePlacement> whole(FloatingTables.Combined table, int column, float origin) {
        var carry = table.reservation();
        var local = carry == null ? null : translate(column, carry, origin);
        if (table.footprints().isEmpty())
            return local == null ? List.of() : List.of(new TablePlacement(local, null, null));
        float left = columns.left(paper, column);
        var result = new ArrayList<TablePlacement>(table.footprints().size());
        for (var area : table.footprints()) {
            var shared = local != null && local.source() == area.source() ? local : null;
            var slice = shared == null ? area.slice().translated(left, origin) : shared.slice();
            var projected = new Reservation(area.zone().translated(left, origin), area.source(), Use.INDEPENDENT, slice, column);
            result.add(new TablePlacement(shared, projected, area));
        }
        return result;
    }

    // 检查整组后才允许提交其中任何一个成员。试排失败不保留本组的占位、锚点和回排状态。
    FloatingTables.Advance check(List<TablePlacement> candidates, FixedWrapPlan.Cursor cursor) {
        for (var candidate : candidates) {
            var retry = check(candidate.slice(), cursor);
            if (retry != null) return retry;
        }
        return null;
    }

    FloatingTables.Advance check(TableSlice next, FixedWrapPlan.Cursor cursor) {
        if (next == null) return null;
        var action = cursor.advance(next.table(), next.from());
        if (action != null) return action;
        return occupied(next) ? FloatingTables.Advance.PAGE : null;
    }

    // 只用实收表框检查重复来源和片间碰撞。表的绕排外距可以相交，试排投影也不是成品。
    private boolean occupied(TableSlice next) {
        for (var prior : landings) if (prior.slice().conflicts(next)) return true;
        for (var notes : closedNotes) if (notes.intersects(next.zone())) return true;
        return false;
    }

    // 只以提交前已有的正文判定是否需要向前回排。整表已记录同栏前文，逐行落位则同时核对当前栏。
    Reservation commit(TablePlacement candidate, List<Placed> content) {
        if (candidate.local() != null) reservations.add(candidate.local());
        var area = candidate.paper();
        if (area == null) {
            receive(candidate.local());
            return null;
        }
        var whole = candidate.whole();
        var slice = area.slice();
        int column = area.column();
        float left = columns.left(paper, column);
        boolean conflict = whole == null
                ? overlapsEarlier(content, column + 1, null, 0, slice.zone())
                : whole.currentBody() != null && area.zone().intersects(whole.currentBody().translated(left, 0))
                    || overlapsEarlier(content, column, whole, left, area.zone());
        receive(candidate.local() == null ? area : candidate.local());
        int next = column + 1;
        if (next < columns.count() && area.zone().right() > columns.left(paper, next)) {
            project(column);
            commit(area, next);
        }
        return conflict ? new Reservation(area.zone(), area.source(), Use.PREVIEW, slice, column) : area;
    }

    // 已经确认能提前放下的整表也要登记实际表框。正文投影仍由所在栏的接收方式决定。
    boolean place(TableSlice slice, FixedWrapPlan.Cursor cursor) {
        return place(new Reservation(slice, Use.INDEPENDENT, cursor.column()), cursor);
    }

    private boolean place(Reservation item, FixedWrapPlan.Cursor cursor) {
        if (check(item.slice(), cursor) != null) return false;
        receive(item);
        cursor.land(item.slice());
        return true;
    }

    // 预放可保守地让出栏间距。真正回排要求表框触及原文字栏，且纵向确实遇到已排行。
    private boolean overlapsEarlier(List<Placed> content, int column, FloatingTables.Footprint item,
                                    float origin, Exclusion zone) {
        if (column == 0 && previous.isEmpty()) return false;
        int prior = 0;
        for (int i = 0; i < content.size(); i++) {
            var row = content.get(i);
            if (row.contentBottom() <= row.contentTop() || zone.passed(row.contentTop())
                    || !zone.reachedBy(row.contentBottom())) continue;
            while (prior < previous.size() && i >= previous.get(prior).end()) prior++;
            boolean current = prior == previous.size();
            if (current && row.column() >= column) continue;
            var format = current ? columns : previous.get(prior).columns();
            var sheet = current ? paper : previous.get(prior).paper();
            float left = format.left(sheet, row.column()), width = format.width(sheet, row.column());
            if (item == null ? zone.intersectsX(left, left + width) : item.touches(origin, left, width)) return true;
        }
        return false;
    }

    boolean hasTableArea() { return areas.stream().anyMatch(Reservation.class::isInstance); }

    void reserve(int column, Reservation item, float origin) {
        reserve(column, translate(column, item, origin));
    }

    private Reservation translate(int column, Reservation item, float origin) {
        var zone = item.zone().translated(columns.left(paper, column), origin);
        var slice = item.slice() == null ? null : item.slice().translated(columns.left(paper, column), origin);
        return new Reservation(zone, item.source(), item.use(), slice, column);
    }

    boolean place(FloatingTables.Ahead at, FixedWrapPlan.Cursor cursor) {
        int column = cursor.column();
        float left = columns.left(paper, column);
        var slice = at.slice().translated(left, 0);
        var item = new Reservation(at.zone().translated(left, 0), slice.table(), Use.INDEPENDENT, slice, column);
        if (!place(item, cursor)) return false;
        reserve(column, item);
        return true;
    }

    private void reserve(int column, Reservation area) {
        if (area.use() == Use.INDEPENDENT && columns.count() > 1) commit(area, column);
        else reservations.add(area);
    }

    // 借给前段的栏内预留到表首即结束。同页回排投影保持到首片实收。
    void endLocalPreview(Table table) {
        reservations.removeIf(item -> item.preview(table));
    }

    Reservation preview(Table table, boolean previous, TableSlice.Point from) {
        if (previous) return null;
        for (var area : areas)
            if (area instanceof Reservation item && item.preview(table) && item.start().equals(from)) return item;
        return null;
    }

    private void receive(Reservation accepted) {
        var slice = accepted.slice();
        var table = slice.table();
        landings.add(accepted);
        tableEnd = Math.max(tableEnd, slice.zone().bottom());
        if (areas.isEmpty()) return;
        for (var items = areas.iterator(); items.hasNext();) {
            if (!(items.next() instanceof Reservation item) || !item.preview(table)) continue;
            if (!slice.consumes(item.start())) continue;
            items.remove();
            for (var p : projections.values()) p.areas().removeIf(projection -> projection.owner() == item);
        }
    }

    // 末行接纳时封存本栏实际表高。相邻表可能先预放或后落位，均不改变此处的已用空间。
    void land(PdfTables.RowExtent row, float left, float top, float bottom) {
        var area = TextWrap.tableZone(row.table(), left, top, row.width(), bottom - top);
        tail = new Reservation(area, row.table(), Use.FLOW);
    }

    // 末片和其后的独立浮表可以共用栏顶。不能在前一表已经占掉的正文高度下合并后表和正文。
    boolean besideTail(BodyIndex.TableTail flow, Table next, Exclusion area, float origin) {
        if (tail == null || flow == null || tail.source() != flow.table()
                || flow.between().stream().noneMatch(item -> item == next)) return false;
        return !tail.zone().intersects(area.translated(0, origin));
    }

    // 只有原稿相邻表均在本栏独立落位才可回到末片旁。临时首片和已承载正文的表不出让空间。
    Exclusion open(BodyIndex.TableTail flow, int column) {
        if (tail == null || tail.source() != flow.table()) return null;
        var settled = tail;
        tail = null;
        var area = settled.zone().translated(columns.left(paper, column), 0);
        for (var table : flow.between()) {
            if (reservations.stream().noneMatch(item -> item.use() == Use.INDEPENDENT
                    && item.source() == table && !item.zone().intersects(area))) return null;
        }
        reserve(column, settled, 0);
        return settled.zone();
    }

    void leaveColumn() {
        reservations.clear();
        tail = null;
    }

    boolean hasReservations(int column) {
        return !reservations.isEmpty() || !areas.isEmpty() && !project(column).areas().isEmpty();
    }

    List<Exclusion> reservations(int column) {
        return reservations(column, 0, null);
    }

    // 本次重选的表框取代同一片的借位。其余实收片和后表投影继续约束侧文。
    List<Exclusion> reservations(int column, float origin, Reservation replacing) {
        if (!hasReservations(column)) return List.of();
        float left = columns.left(paper, column);
        var result = new ArrayList<Exclusion>();
        for (var item : reservations) result.add(item.zone().translated(-left, -origin));
        if (!areas.isEmpty()) {
            for (var entry : project(column).areas()) {
                if (entry.owner() != replacing) result.add(entry.zone().translated(0, -origin));
            }
        }
        return result;
    }

    boolean active(int column) {
        return hasReservations(column) || !picturesEmpty() && !project(column).zones().isEmpty();
    }

    List<Exclusion> zones(int column) {
        if (picturesEmpty() && areas.isEmpty()) return reservations(column);
        if (reservations.isEmpty()) return project(column).paperZones();
        var result = new ArrayList<>(reservations(column));
        if (!picturesEmpty()) result.addAll(project(column).zones());
        return result;
    }

    void addMargins(List<Exclusion> output, List<Exclusion> margins, int column, float y) {
        if (margins.isEmpty()) return;
        float left = columns.left(paper, column), width = columns.width(paper, column);
        for (var zone : margins)
            if (zone.bottom() > y && zone.intersectsX(left, left + width))
                output.add(zone.inColumn(left, width));
    }

    // 换栏不继承上一栏的表格预留。上下环绕与侧绕合在同一坐标中求可用区间。
    List<Exclusion> projected(int column, float y, List<Exclusion> margins,
                              List<Region> obstacles, List<Region> pending) {
        var area = project(column);
        var zones = new ArrayList<>(area.paperZones());
        addMargins(zones, margins, column, y);
        for (var regions : List.of(obstacles, pending)) {
            for (var region : regions) {
                if (region.bottom() > y && region.crosses(area.left(), area.width()))
                    zones.add(new Exclusion(0, area.width(), region.top(), region.bottom()));
            }
        }
        return zones;
    }

    // 表格按整行避让轮廓的外接框。每次查询从原始纸面框投影到目标栏，取不到上一栏的坐标。
    List<Exclusion> rowZones(int column, List<Exclusion> margins, boolean legacy, Table owner) {
        boolean priorNotes = owner != null && !closedNotes.isEmpty();
        if (!priorNotes && onRows.isEmpty() && margins.isEmpty() && picturesEmpty() && !hasReservations(column)) return List.of();
        float x = columns.left(paper, column);
        var all = new ArrayList<Exclusion>(margins.size());
        // 旧版行内表在页眉脚方形环绕的上沿相接也避让，底边、正文和紧密轮廓仍按各自的开闭条件。
        for (var zone : margins) {
            boolean touch = legacy && zone.wrap() != null && zone.contour().isEmpty();
            var projected = zone.across(x, columns.width(paper, column));
            all.add(touch ? projected.includingTop() : projected);
        }
        if (priorNotes) all.addAll(closedNotes);
        for (var item : reservations) if (item.source() != owner) all.add(item.zone());
        for (var pic : placed) all.add(pic.zone());
        if (owner == null) for (var pic : onRows) all.add(pic.zone());
        // 旧版行内表仅在紧密或穿越轮廓本身进入本栏后，才计入左右环绕距离。
        // 方形图按含环绕距离的外框判断，不能先按图身裁掉位于页边的图。
        float right = x + columns.width(paper, column);
        var local = all.stream().filter(z -> !legacy || z.contour().isEmpty()
                        || z.left() + z.wrap().left() < right && z.right() - z.wrap().right() >= x)
                .map(z -> z.tableBounds().translated(-x, 0));
        // 同源表不避让自己的绕排外距。已落下片的物理冲突由 occupied 单独核对。
        if (!areas.isEmpty()) local = Stream.concat(local, project(column).areas().stream()
                .filter(p -> !(p.owner() instanceof Reservation r) || r.source() != owner).map(Projected::zone));
        return local.sorted(java.util.Comparator.comparingDouble(Exclusion::top)).toList();
    }

    void advance(int column, float y) {
        reservations.removeIf(item -> item.zone().passed(y));
        if (!areas.isEmpty()) project(column).areas().removeIf(item -> item.zone().passed(y));
        if (!picturesEmpty()) project(column).zones().removeIf(zone -> zone.passed(y));
    }

    List<Region> withCoverage(int column, List<Region> pending) {
        if (column == 0 || picturesEmpty()) return pending;
        var covered = project(column).covered();
        if (covered.isEmpty()) return pending;
        if (pending.isEmpty()) return covered;
        var active = new ArrayList<>(covered);
        active.addAll(pending);
        return active;
    }

    // 试排只决定整行放不下时必须让出的距离。词宽、缩进和左右分行由断行时的行带决定。
    static float sideGap(List<Exclusion> zones, float width, float top, float height, float below, boolean legacy) {
        return zones.isEmpty() ? 0 : TextWrap.available(zones, width, top, height, below, 1, legacy, 0, 0).skip();
    }
}

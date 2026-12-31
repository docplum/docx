package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PageExclusions.Window;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfTables.RowExtent;
import org.docplum.docx.internal.layout.floating.TextWrap;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.model.Table;

import java.io.IOException;
import java.util.List;
import java.util.function.Function;

/** 表格分片的可用窗口。所有横坐标相对当前栏，纵坐标相对纸面。 */
record RowPlacement(float skip, float bottom, float shift, Lane lane, Scope scope, RowPlacement alternative) {
    static RowPlacement free(float skip, float bottom) {
        return new RowPlacement(skip, bottom, 0, null, Scope.FLOW, null);
    }

    // 固定框和普通表行先共享候选窗口。仅按选中行的实际纵移判断锚点能否跟上，
    // 不足时重选原窗口。延期意图随行接纳，拒收换栏时一并作废。
    record Trial(Window window, RowPlacement placement, FramedParagraphs defer, List<FixedWrapPlan.FrameArea> frames) {
        Trial(Window window, RowPlacement placement, FramedParagraphs defer) {
            this(window, placement, defer, List.of());
        }
    }

    static Trial trial(Window state, BodyIndex.RowAhead ahead, FramedParagraphs deferred, int column,
                       float top, float limit, List<FixedWrapPlan.FrameArea> frames, Function<Window, RowPlacement> place) {
        if (frames.isEmpty()) return new Trial(state, place.apply(state), null);
        // 移页后最早的同纸框可能已换。只有本次首投影仍属原锚时，源距离才能决定延期。
        var anchor = ahead == null ? null : ahead.frame();
        boolean linked = anchor != null && Lists.first(frames).source() == anchor.source();
        if (linked && (deferred == anchor || top + ahead.distance() > limit + .01f))
            return new Trial(state, place.apply(state), null);
        var projected = state.withFrames(frames, column);
        var choice = place.apply(projected);
        if (linked && top + ahead.distance() + choice.skip() > Math.min(limit, choice.bottom()) + .01f)
            return new Trial(state, place.apply(state), anchor);
        return new Trial(projected, choice, null, frames);
    }

    // 随栏注只用于旧版多栏。单栏页的固定障碍则需在本页选出可用行片。
    enum Scope {
        FLOW, COLUMN_NOTES, PAGE_MARGINS;

        static Scope of(Window window, RowExtent row, boolean columnNotes, boolean pageStart) {
            if (columnNotes) return COLUMN_NOTES;
            return pageStart && !row.positioned() && window.onlyPageMargins() ? PAGE_MARGINS : FLOW;
        }
    }

    /** 首行确定整表对齐区。续栏继承区间，只释放旧版途中遇图产生的局部内移。 */
    record Lane(Table owner, float x, float width, float local) {
        boolean intersects(Exclusion zone, float left, float right, boolean aligned, float end) {
            // 居中或靠右由整个对齐区决定。试放失败后，不能改按表格的边线绕过同一障碍。
            if (aligned && zone.intersectsX(x, x + width)) return true;
            if (!zone.intersectsX(left, right)) return false;
            if (zone.source() == Exclusion.Source.TABLE && owner.usesTextEdges())
                return zone.intersectsX(owner.contentLeft(left), owner.contentRight(right));
            return owner.bidiVisual() || !zone.sharesGap(x + local, end,
                    owner.outerLeft(left), owner.outerRight(right));
        }

        Lane nextColumn() {
            return local == 0 ? this : new Lane(owner, x, width, 0);
        }

        // 旧版允许各行单独设置对齐。窄栏中同一组列线对居中行可用，对靠右行却可能越纸。
        // 仅为本行重选对齐区，后续行仍继承首行的列线和续表身份。
        Lane forRow(RowExtent row, float available, float boundary) {
            if (x + width <= available + .001f) return this;
            float left = row.left() + row.shift(x + local, width);
            return owner.outerRight(left + row.width()) <= boundary + .001f ? this : new Lane(owner, 0, available, 0);
        }

        Lane inset(float start) {
            return start <= x + local ? this : new Lane(owner, x, width, start - x);
        }
    }

    // 片尾边框可能超出共边，避让时两者都需容下。行进仍按实际行高。
    static float occupied(Band line) { return Math.max(line.box().height(), line.fitHeight()); }

    // 已知的同表前缀只扩展试放窗口，当前行负责片尾外框和可舍余量。断点仍取原行。
    static Band withPrefix(Band line, PdfLayout.Box first, float advance) {
        var box = line.box();
        return line.withBox(first.resized(advance + box.height(), box.leadingBelow()));
    }

    // 表头与首行共用一次试放。表头只改变试放原点和对齐区，直到带它的行片获准落栏。
    record Start(Band line, float top, Lane lane, RowPlacement header, Window window) {
        // 旧版表头单独避让，新版按表头和首个续行选区。侧绕和上下环绕使用相同的高度。
        // 试放只决定位置。真实表头的高度保持不变，续行仍需按下方实际净空分片。
        static Band headerTrial(Band source, boolean legacy) {
            var header = source.repeat();
            if (header == null) return null;
            // 单独试放表头不能沿用其后续行的页底外框。
            return legacy ? source.withBox(header, 0)
                    : withPrefix(source, header, header.height());
        }

        float bottom(float limit) {
            return header == null ? limit : Math.min(limit, header.bottom());
        }

        // 重复表头按已选窗口实际落位。只扩大物理占区，不再推进源行断点或重复接纳引用。
        TableSlice includeHeader(TableSlice row) {
            if (row == null || header == null) return row;
            var body = row.zone();
            float first = Math.min(body.top(), top - line.repeat().height());
            return new TableSlice(row.table(), row.from(), row.until(),
                    new Exclusion(body.left(), body.right(), first, body.bottom()), row.notes());
        }

        static Start measure(Band source, float y, Lane lane, RowPlacement header, Window window) throws IOException {
            Band line = header == null ? source.atStart() : source.atStart(header.space(y));
            if (header == null || line.repeat() == null) return new Start(line, y, lane, null, window);
            return new Start(line, y + (header.skip() + line.repeat().height()), header.lane(), header, window);
        }
    }

    @FunctionalInterface
    interface Clearance {
        float above(float y);
    }

    // 正文底和可用纸面底是不同的约束。额外空间只供能完整放下的当前行使用，
    // 不能用来多切一行或使下一行、脚注和表头获得额外净空。
    RowPlacement wholeRow(Start start, Band line, float left, float top, PdfMargin.Floor floor) throws IOException {
        if (floor == null || alternative != null || skip != 0 || start != null && start.header() != null) return this;
        float end = top + line.fitHeight();
        if (end <= bottom || end > floor.paper().height()) return this;
        return PdfTables.keepWhole(line, left + shift, top, floor)
                ? new RowPlacement(skip, end, shift, lane, scope, null) : this;
    }

    // 最终行片可舍段前距，但必须留出障碍和本片实墨。不能把已让出的共边再算回来。
    float acceptedGap(Band line, float y, float gap) throws IOException {
        float required = line.box().fitHeight() + Math.min(0, line.bottomReserve());
        if (y + gap + required <= bottom + .01f) return gap;
        if (y + skip + required <= bottom + .01f) return skip;
        throw new IOException("单行内容高于页面可用区域，请检查行距、图片或页边距");
    }

    float space(float y) { return bottom - y - skip; }

    // 页边图截短的窗口可按当前行的实际断点拆格，但同页组不能据此认定拥有完整栏高。
    boolean unobstructed(float limit, Start start) {
        return skip == 0 && bottom >= limit
                && (start == null || start.header() == null || start.header().skip() == 0);
    }

    // 每次纵移都越过至少一个障碍的底边。上下避让和侧绕共同判定落点，不能将两次
    // 独立试算的偏移简单相加。有固定横向锚点的浮表不横移。
    static RowPlacement resolve(RowExtent row, Lane accepted, boolean newColumn, float width, float outer,
                                float origin, Band line, float limit, List<Exclusion> zones, Clearance fullLine,
                                Scope scope) {
        float height = line.box().height();
        var owner = row.table();
        var inherited = accepted != null && accepted.owner() == owner ? accepted : null;
        boolean aligned = !row.positioned() && !owner.bidiVisual() && switch (row.alignment()) {
            case "center", "right", "end" -> true;
            default -> false;
        };
        if (inherited != null && newColumn) inherited = inherited.nextColumn();
        float remaining = height + (owner.legacy() || row.positioned() ? 0 : row.following());
        boolean preferLower = scope == Scope.COLUMN_NOTES || inherited != null;
        RowPlacement upper = null;
        float at = origin;
        while (true) {
            at += fullLine.above(at);
            var lane = inherited;
            boolean twoSides = false;
            // 原对齐区在后续行保留。当前行与方形图共享的右边缘由这次选中的行带决定。
            float selectedEnd = inherited == null ? width : inherited.x() + inherited.width();
            if (!row.positioned()) {
                if (inherited == null) lane = new Lane(owner, 0, width, 0);
                // 新版用本栏能放下的首片定列线。旧版只看当前行，左对齐可在遇图时内移；
                // 已被上下环绕推下的旧版行不再横移。两种模式在换栏后都复核纵向交集。
                boolean movable = owner.legacy() ? at == origin && (inherited == null || !aligned && !owner.bidiVisual())
                        : inherited == null;
                float span = Math.min(limit - at, remaining);
                if (movable && span > 0 && !zones.isEmpty()) {
                    float minimum = owner.wrapMinimum(row.width(), row.alignment());
                    var room = TextWrap.available(zones, width, at, span, 0, minimum, false, 0, 0);
                    twoSides = scope == Scope.COLUMN_NOTES && inherited != null && room.skip() == 0 && room.next() != null;
                    if (!owner.legacy() && room.skip() > 0 && at + room.skip() + height <= limit + .01f) {
                        at += room.skip();
                        continue;
                    }
                    if (room.skip() == 0 && room.width() < width) {
                        float end = room.x() + room.width();
                        var selected = inherited == null ? new Lane(owner, room.x(), room.width(), 0) : lane.inset(room.x());
                        if (owner.fitsSelected(end - (selected.x() + selected.local()), row.width(), row.alignment())) {
                            selectedEnd = end;
                            lane = selected;
                        }
                    }
                }
            }
            // 居中、靠右延续原对齐区时可以借用纸内的外边距。侧绕让出的左侧距离只在栏内保留。
            var placed = row.positioned() ? null : lane.forRow(row, width, aligned ? outer : width);
            float shift = row.positioned() ? row.left() : row.shift(placed.x() + placed.local(), placed.width());
            float left = row.positioned() ? row.left() : row.left() + shift;
            float right = left + row.width();
            float next = at;
            float end = Math.min(limit, at + occupied(line));
            // 续栏继承原来的水平位置，但仍须按本栏中的整片复查浮表预留区。
            float fragmentEnd = inherited != null && newColumn ? Math.min(limit, at + remaining) : end;
            for (var zone : zones) {
                // 相同上沿可同时有相接即避让和仅相交时避让的区域，不得在前一项提前退出。
                if (zone.top() > Math.max(end, fragmentEnd) + .01f) break;
                boolean reserve = !zone.margin() && zone.wrap() == null && zone.bottom() + remaining <= limit + .01f;
                if (!zone.reachedBy(reserve ? fragmentEnd : end) || zone.passed(at)) continue;
                if (row.positioned() ? !zone.intersectsX(left, right)
                        : !placed.intersects(zone, left, right, aligned, Math.min(selectedEnd, placed.x() + placed.width()))) continue;
                // 正文侧绕图只给续片和随栏注提供上下候选。固定页边图还要给首片留出
                // 图下的窗口。浮表预留区不参加图片窗口的选择。
                if (zone.top() > at + .01f && zone.bottom() + height > limit + .01f) {
                    boolean picture = !zone.margin() && zone.wrap() != null;
                    // 旧版的续行与图相交且图两侧都是有效的书写区时，本栏不再切出一个跨图首片。
                    if (picture && twoSides) return new RowPlacement(at - origin, at, shift, lane, scope, null);
                    if (picture && !row.positioned() && (preferLower || scope == Scope.PAGE_MARGINS) && zone.top() < limit - .01f) {
                        upper = new RowPlacement(at - origin, zone.top(), shift, lane, scope, upper);
                    } else if (inherited == null || !picture || limit - zone.bottom() < zone.top() - at) {
                        return new RowPlacement(at - origin, zone.top(), shift, lane, scope, null);
                    }
                }
                next = zone.bottom();
                break;
            }
            if (next <= at) {
                var result = new RowPlacement(at - origin, limit, shift, lane, scope, upper);
                if (preferLower || upper == null) return result;
                // 首行优先图上。上下都能选时先试上窗，首片放不下再试下窗。
                RowPlacement reversed = null;
                for (var option = result; option != null; option = option.alternative)
                    reversed = new RowPlacement(option.skip, option.bottom, option.shift, option.lane, scope, reversed);
                return reversed;
            }
            at = next;
        }
    }
}

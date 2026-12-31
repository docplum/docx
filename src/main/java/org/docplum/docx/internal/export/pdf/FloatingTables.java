package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.export.pdf.PageExclusions.FloatingPicture;
import org.docplum.docx.internal.export.pdf.PageExclusions.Reservation;
import org.docplum.docx.internal.export.pdf.PageExclusions.Use;
import org.docplum.docx.internal.export.pdf.PageFootnotes.Footnotes;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.layout.floating.TextWrap;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.drawing.Anchor.Axis;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.Columns;
import org.docplum.docx.internal.model.table.TablePosition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.export.pdf.PdfLayout.stack;
import static org.docplum.docx.internal.layout.floating.TextWrap.tableZone;
import static org.docplum.docx.internal.layout.paragraph.ParagraphSpacing.before;

/** 当前栏的浮表定位、避让和首片测量。用同一版心、栏宽和可用下沿计算，不写入页面或源行。 */
record FloatingTables(BodyIndex index, List<Band> lines, float width, Paper paper, float bottom, float lineLimit,
                      TextWrap.Exclusion committed, List<PreviewLine> blanks,
                      PdfMargin.Clearance clearance, float columnTop, boolean nextColumn,
                      FixedWrapPlan.Cursor cursor, PageExclusions exclusions) {
    // 相对文字时 tblpYSpec 的参照是一处文字起点，没有整页高度。页面和页边距才有可供对齐的矩形。
    // 窄表、通栏表以及分片表共用该坐标；表宽只决定能否在旁边排字。
    private float top(TablePosition position, float extent, float anchor) {
        var axis = position.y();
        if (position.textAligned()) return Math.max(0, anchor + position.textAnchorOffset());
        return axis.position(extent, paper.height(), paper.top(), paper.bottom(), anchor);
    }

    // 仅含内容和横向测量，不缓存原页的纵向坐标。当前位置及换页后的实际版心分别求解一次。
    record Candidate(Frame frame, int first, int from, List<Band> parts, Box rows,
                     boolean previous, float preceding, boolean full) {
        int count() { return parts.size(); }

        // 表头与第一条表身共享一个合法起点。repeat 在合并行分组后由首个正文行携带。
        boolean headerOnly(int count) {
            return from == 0 && Lists.last(parts).repeat() != null && parts.get(count - 1).repeat() == null;
        }

        // 预放和正式落位均使用已接纳的行组区间，勿将绕排外距计入表框。
        TableSlice slice(float top) {
            float x = frame.x();
            return new TableSlice(frame.table(), TableSlice.Point.at(from),
                    TableSlice.Point.at(from + count()),
                    new TextWrap.Exclusion(x, x + frame.extent(), top, top + rows.height()),
                    rows.notes().stream().map(Note::key).toList());
        }

        PdfTables.RowExtent extent(int row) {
            return new PdfTables.RowExtent(0, frame.extent(), frame.table()).atGroup(row);
        }

        Candidate moved(float x, boolean spans) {
            if (x == frame.x()) return this;
            var shifted = new Frame(frame.block(), frame.table(), x, frame.extent(), frame.reference());
            return new Candidate(shifted, first, from, parts, rows, previous, preceding, spans);
        }

        Candidate prefix(int count) {
            var head = parts.subList(0, count);
            return new Candidate(frame, first, from, head, stack(head), previous, preceding, full);
        }

        // 直接定位的整表已有独立锚点。回排前段、对齐定位和显式同页兼容设置仍按整组判断。
        boolean independentBody() {
            var position = frame.table().position();
            return !previous && !position.keep() && position.y().align().isEmpty()
                    && (!position.textOffset() || position.y().offset() >= 0);
        }

        boolean textAnchor() {
            var position = frame.table().position();
            return !previous && position.textOffset() && position.y().offset() >= 0;
        }
    }

    Candidate candidate(Frame frame, int first, BodyIndex.TableAt at, float preceding) {
        return candidate(frame, first, at, preceding, null);
    }

    Candidate candidate(Frame frame, int first, BodyIndex.TableAt at, float preceding, Band entered) {
        var parts = lines.subList(first, first + at.remaining(index));
        if (at.from() > 0 && entered != null) {
            // 续片与普通表格共享本页已选出的表头和首行接缝。表头归入浮表坐标，不再由正文另绘。
            parts = new ArrayList<>(parts);
            var header = entered.repeat();
            if (header != null) {
                // 重复的表头仍有字形、图形和域。书签与脚注已经在源行中接收。
                var copy = new Box(header.height(), header.painter(), List.of(), List.of(), 0,
                        header.wraps(), header.requests());
                entered = entered.withBox(copy.overlay(entered.box().offset(0, header.height())));
            }
            parts.set(0, entered);
        }
        var rows = stack(parts);
        return new Candidate(frame, first, at.from(), parts, rows, at.previous(), preceding,
                frame.zone(0, rows.height()).spansColumn(width));
    }

    // 新版单栏文字锚点的上边距可回伸至前段。即使前段已经留在前页，整表也要按同一规则判断。
    private boolean wrapsAboveAnchor(TablePosition position) {
        return modernText(index, position) && position.y().offset() >= 0 && position.overlapsPrevious();
    }

    static boolean modernText(BodyIndex index, TablePosition position) {
        return index.singleColumn != null && !index.legacy && position.textOffset();
    }

    // 段前净额和整行让到表底时应留的间隙同时决定。表侧免掉的段距只对当前栏首行有效。
    record TextGap(float before, float below) {
        static TextGap beside(float requested, boolean restore) {
            return new TextGap(0, restore ? requested : 0);
        }

        static float unpaid(float before, float after) { return Math.max(0, before - after); }

        // before 是本行实际推进量，below 是若被推至障碍下方须保留的净额。
        // 即使页首已免段前距，正文也不能丢失浮表交接的 below。
        static TextGap line(float before, float after, TextGap beside) {
            return new TextGap(before, beside == null ? unpaid(before, after) : beside.below());
        }

        float clearance(float requested, float after, boolean marginStart) {
            return marginStart ? unpaid(Math.max(requested, before), after) : below;
        }
    }

    // 锚点前的段后距已计入表格原点。只有原稿相邻的段落才能用它折抵本段的段前距。
    record TextStart(boolean modern, TextGap previous) {
        // 这里只测表前的同一正文段。首行从抵扣后的净额起算，末行段后距仍推进文字锚点。
        float height(List<Band> bands) {
            return ParagraphPlan.Edge.of(bands, 0, bands.size(), previous.before()).bottom();
        }
    }

    TextStart textStart(TablePosition position, int first, boolean moved, float gap) {
        boolean modern = modernText(index, position);
        var line = lines.get(first);
        float paid = 0;
        if (modern) {
            if (moved) paid = line.before();
            else if (first == 0 || !index.separated(lines.get(first - 1), line)) paid = gap;
        }
        float before = line.remainingBefore(paid);
        return new TextStart(modern, new TextGap(before, modern ? before : 0));
    }

    sealed interface Decision {}
    enum Advance implements Decision, Placement { PAGE, COLUMN }
    record Start(float offset, boolean inMargin, boolean fixedPage, Fragment fragment, boolean fromNextColumn,
                 ShiftedText shifted) implements Decision {
        Start(float offset, boolean inMargin, boolean fixedPage, Fragment fragment) {
            this(offset, inMargin, fixedPage, fragment, false, null);
        }

        boolean wrapsPrevious(TablePosition position) {
            return fromNextColumn || position.overlapsPrevious();
        }
    }
    record Fragment(FirstSlice anchor, int shiftedRows, float shift, boolean fallback) {}

    // 末片的表框由目标栏实排确定。窄表还可侧排，通栏表的下方绕排距离也须按末片而非首片结算。
    private boolean wrapsTail(Candidate c, Fragment part, int end, float height) {
        if (!part.fallback() && !c.full()) return true;
        var position = c.frame().table().position();
        if (index.legacy || index.singleColumn == null || !position.y().align().isEmpty()) return false;
        if (!part.fallback() && position.distance().bottom() > 0) return true;
        // 段落相对的框仍从末片页顶起算。正文和行锚点随后避让实际表框。
        int next = c.frame().block() + 1;
        return c.rows().height() > height + .01f && next < end && index.usesParagraphOrigin(next);
    }

    static boolean columnAnchor(Table t) {
        var p = t.position();
        return !t.legacy() && !p.x().relative().equals("text") && p.textOffset() && p.y().offset() >= 0;
    }

    // 纸张或边距参照的横坐标不随栏变动。文字锚点可以到后栏，但表格的排除区仍可能落在前栏。
    // 未带偏移的行高决定是否换栏，纵向偏移仅决定绘制位置。页脚或脚注已占用的空间不可出借。
    private Decision columnPlacement(Candidate c, float origin, float capacity, boolean canMove) {
        var frame = c.frame();
        if (!nextColumn || !columnAnchor(frame.table()) || !c.rows().notes().isEmpty()) return null;
        var position = frame.table().position();
        float height = c.rows().height(), offset = position.y().offset(), room = bottom - origin;
        float needed = height + offset + position.textClearance();
        if (needed > capacity + .01f) return null;
        boolean beside = !c.full() && frame.table().touchesColumn(frame.x(), frame.extent(), width);
        if (c.previous()) {
            if (beside && c.preceding() <= room + .01f && c.preceding() + height > room + .01f
                    && !position.noOverlap() && columnTop + offset >= origin - .01f) {
                return new Start(columnTop + offset - origin, false, false, null, true, null);
            }
            return null;
        }
        if (!canMove || needed <= room + .01f) return null;
        if (beside && height <= room + .01f && clearance.below()) {
            return new Start(Math.min(offset, paper.height() - origin - height), true, false, null);
        }
        return Advance.COLUMN;
    }

    // 直接定位的通栏浮表需先决定能否在本页落下。仅以首行或其首片衡量同页组，
    // 会把前段留在已经放不下表格的页尾。试排不提交位置，换页后用目标页重新定位。
    boolean movesWithPrefix(int block, RowGroups.Group group, float room, float capacity,
                            PageFootnotes area, Footnotes plan) throws IOException {
        if (index.singleColumn == null) return false;
        if (plan != Footnotes.NONE) {
            // 旧版允许延后新注。只有首片含引用时，标题还要为表的偏移和首行脚注留位。
            var row = group.last();
            if (!index.legacy || row.splitter() == null || group.firstNote() != row.box()) return false;
            var position = ((Table) index.blocks.get(block)).position();
            if (!position.textOffset() || position.y().offset() < 0) return false;
            room -= position.y().offset();
            var head = row.cut(room - group.height() + row.fitHeight(), false);
            if (head != null && head.first().box().notes().isEmpty()) return false;
            float extra = area.addedHeight(plan);
            return !group.fits(room - extra)
                    && group.fits(capacity - position.y().offset() - area.completeHeight(plan));
        }
        if (index.legacy) return false;
        var frame = frame(block, paper.left());
        var axis = frame.table().position().y();
        if (axis.relative().equals("text") || !axis.align().isEmpty()) return false;
        int first = group.end() - 1;
        var trial = candidate(frame, first, new BodyIndex.TableAt(block, false), 0);
        if (!trial.full() || !trial.rows().notes().isEmpty()) return false;
        float prefix = group.height() - group.last().fitHeight();
        float body = paper.textHeight(capacity);
        if (prefix + trial.rows().height() > body + .01f) return false;
        return start(trial, first, bottom - room + prefix, body, 0, true) == Advance.PAGE;
    }

    Decision start(Candidate c, int first, float origin, float capacity, float header, boolean canMove)
            throws IOException {
        return start(c, first, origin, capacity, header, canMove, null, 0);
    }

    // 随文表先前在栏首接纳，正文为避让它换栏。只在同页由新栏顶复算仍是原占区，
    // 且表已完全在当前文字起点左侧或上方时，才复用该参照。
    Decision start(Candidate c, int columnStart, float origin, float capacity, float headerClearance, boolean canMove,
                   Reservation preview, float column) throws IOException {
        var action = cursor.advance(c.frame().table(), TableSlice.Point.at(c.from()));
        if (action != null) return action;
        if (preview != null && c.textAnchor() && c.independentBody() && !c.full() && c.rows().notes().isEmpty()) {
            var frame = c.frame();
            float y = columnTop + frame.table().position().y().offset();
            var zone = frame.zone(y, c.rows().height()).translated(column, 0);
            if ((zone.right() <= column || zone.bottom() <= origin) && zone.bottom() <= bottom && preview.sameBounds(zone))
                return new Start(y - origin, false, false, null, true, null);
        }
        // 换栏和换页只返回动作。到达新位置时重取页眉、脚注和栏宽。
        var position = c.frame().table().position();
        var axis = position.y();
        var rows = c.rows();
        var window = new FirstWindow(c, columnStart, origin);
        float height = rows.height(), room = window.room;
        boolean full = c.full();
        boolean single = index.singleColumn != null;
        boolean fixed = !axis.relative().equals("text");
        boolean overflow = height > room + .01f;
        boolean taller = height > capacity + .01f;
        boolean ownAnchor = single && !c.previous();
        boolean fixedAnchor = ownAnchor && fixed;
        boolean direct = fixedAnchor && axis.align().isEmpty();
        boolean aligned = ownAnchor && (position.textAligned() || axis.align().equals("bottom")
                || axis.align().equals("center") || axis.align().equals("top"));
        boolean keep = index.legacy && position.keep() && height <= paper.height() + .01f
                && (aligned || !single && clearance == PdfMargin.Clearance.PAGE_MARGINS && !c.previous() && rows.notes().isEmpty());

        var placement = columnPlacement(c, origin, capacity, canMove);
        if (placement != null) return placement;
        if (direct) {
            var anchored = window.atOffset(canMove, overflow);
            if (anchored != null) return anchored;
        }
        // 正向文字偏移和环绕下沿的编码余量一起参与整表校验，前段占高仅在当前页计入。
        boolean above = wrapsAboveAnchor(position);
        float needed = above ? height + axis.offset() + position.textClearance() : height;
        // 向上定位不增加前文下方的空间。旧版允许窄表进入前段旁边，但不能覆盖前一张普通表。
        if (canMove && single && (fixed || axis.offset() < 0 || above) && (!aligned || keep)
                && needed <= capacity + .01f && c.preceding() + needed > room + .01f) {
            if (keep || !window.besidePrevious()) return Advance.PAGE;
        }
        // 文字对齐只上移表框。原始锚点放不下整表时，交还前段，按表格自身的行界重新决定首片。
        if (c.previous() && position.textAligned() && c.preceding() + height > room + .01f) return Advance.PAGE;
        boolean split = aligned && !keep && overflow;
        var part = split ? window.prefix() : new TablePart(c.count(), height);
        float y = top(position, part.height(), origin + c.preceding()) - origin;
        if (split) {
            // 旧版窄表只在上移后的表框也越过栏底时才在当前栏拆片。
            boolean moveWhole = fixed ? y < -.01f && (!index.legacy || axis.align().equals("center"))
                    : !index.legacy || full || y + height <= room + .01f;
            if (canMove && (part.height() <= 0 || moveWhole)) return Advance.PAGE;
            if (part.height() <= 0) y = 0;
            else if (fixed) y = Math.max(0, y);
        }
        boolean pageBottom = aligned && axis.relative().equals("page") && axis.align().equals("bottom");
        boolean fitsAnchor = axis.align().isEmpty() && !c.previous() && !overflow;
        boolean fixedPage = fitsAnchor && axis.relative().equals("page");
        // 旧版固定页边距表按锚点余量判断整表能否落页。绘制偏移可用空白下边距，不能盖住页脚。
        boolean fixedMargin = single && fitsAnchor && axis.relative().equals("margin")
                && origin + y + height <= lineLimit + .01f;
        if (!single && keep && fixed && !axis.align().isEmpty()) y = Numbers.clamp(origin + y, 0, Math.max(0, paper.height() - height)) - origin;
        boolean margin = index.legacy && (pageBottom || keep || fixedPage || fixedMargin) && origin + y >= 0
                && origin + y + height <= paper.height() + .01f && rows.notes().isEmpty();
        if (position.textOffset()) {
            if (index.legacy && position.explicitOffset() && single) y -= headerClearance;
            y = Math.max(-origin, y);
        }

        var first = Lists.first(c.parts());
        ShiftedText shiftedText = null;
        // 通栏表即使能借用页边距，也不能倒压已提交的前文。固定参照拆片时，只有实际首片占用本页。
        if (canMove && full && (position.textAligned() || fixedAnchor && !split)) {
            var zone = c.frame().zone(origin + y, height);
            if (zone.intersects(committed)) return Advance.PAGE;
            if (direct && !index.legacy) shiftedText = below(blanks, zone);
        }
        if (direct && index.legacy) {
            var anchored = window.legacyFragment(y, canMove, overflow, taller);
            if (anchored != null) return anchored;
        }
        int shifted = 0;
        float shift = 0;
        if (c.textAnchor() && (full || single) && y >= 0) {
            float space = room - y - position.textClearance();
            split = !position.keep() && height > space + .01f;
            if (split && first.fitHeight() > space + .01f) {
                // 旧版允许把首片完整的行画入下边距。逐行拆开的内容和续页不继承绘制位移。
                if (index.legacy && rows.notes().isEmpty() && (y == 0 || clearance.below())
                        && bottom + y <= paper.height() + .01f
                        && first.fitHeight() <= room + .01f) {
                    split = overflow;
                    if (split) {
                        // 借位只保证第一行，不增加余下的可排容量。
                        var slice = new FirstSlice(0, null, 0, first.fitHeight());
                        return new Start(y, false, false, new Fragment(slice, 1, y, false));
                    }
                } else if (canMove && first.cut(space, false) == null) return Advance.PAGE;
            }
        }
        if (c.textAnchor() && index.legacy && !overflow && origin + y + height > paper.height()) {
            y = paper.height() - origin - height;
        }
        boolean offsetFits = false;
        if (!c.previous() && axis.align().isEmpty() && taller) {
            if (canMove && y < 0 && (!index.legacy || (fixed ? y + height <= capacity + .01f : full))) {
                return Advance.PAGE;
            }
            if (canMove && fixed && !index.legacy && single && axis.relative().equals("margin")
                    && rows.notes().isEmpty()) {
                var prefix = window.prefix();
                offsetFits = prefix.count() > 0 && y + prefix.height() <= room + .01f;
            }
        }
        split |= !margin && pageBottom && y + height > room + .01f;
        if (!split && (margin || y + height <= capacity + .01f))
            return new Start(y, margin, fixedPage, null, false, shiftedText);
        if (pageBottom && index.legacy && part.count() > 0 && y >= paper.bottom() - .01f
                && rows.notes().isEmpty() && paper.bottom() > 0) {
            shifted = part.count();
            shift = paper.bottom();
        }
        boolean atTop = !canMove && !c.previous() && axis.align().isEmpty() && origin + y >= 0
                && origin + y + first.fitHeight() <= bottom;
        FirstSlice anchor = null;
        if (atTop && fixed) anchor = new FirstSlice(0, axis, 0, room);
        else if (atTop || split || offsetFits) {
            float offset = atTop || position.textAligned() ? y - shift : Math.max(0, y - shift);
            float prefix = position.textAligned() ? room : Float.POSITIVE_INFINITY;
            anchor = new FirstSlice(offset, null, shift == 0 ? position.textClearance() : 0, prefix);
        }
        return new Start(y, false, false, new Fragment(anchor, shifted, shift, anchor == null));
    }

    // 只在本次定位中共用。同一栏同一锚点的自然行前缀与横向净空不受候选纵向偏移影响。
    // 换栏或重选锚点后重建；实收行的逐行脚注预留另由分片阶段核算。
    private final class FirstWindow {
        private final Candidate table;
        private final int columnStart;
        private final float origin, room;
        private final TablePosition position;
        private TablePart natural;
        private Boolean beside;

        FirstWindow(Candidate table, int columnStart, float origin) {
            this.table = table;
            this.columnStart = columnStart;
            this.origin = origin;
            room = bottom - origin;
            position = table.frame().table().position();
        }

        TablePart prefix() throws IOException {
            if (natural == null) natural = firstRows(table.parts(), ignored -> room);
            return natural;
        }

        // 旧版窄浮表可上移至前文旁边，但不能盖住本栏前一张普通表。
        boolean besidePrevious() {
            if (!index.legacy || table.full() || position.textOffset()) return false;
            if (beside != null) return beside;
            var zone = table.frame().zone(0, 0);
            for (int i = columnStart; i < table.first(); i++) {
                var row = index.rowExtents.get(lines.get(i));
                if (row != null && !row.positioned() && zone.intersectsX(row.left(), row.right())) {
                    beside = false;
                    return false;
                }
            }
            beside = true;
            return true;
        }

        // 明示纸面或页边距偏移。旧版原始零值未指定位置，显式 1 缇解码为零仍需定位。
        Start atOffset(boolean canMove, boolean overflow) throws IOException {
            if (index.legacy && overflow && !position.explicitOffset()) {
                return new Start(0, false, false, new Fragment(new FirstSlice(0, null, 0, room), 0, 0, false));
            }
            if (position.keep() || !table.rows().notes().isEmpty()) return null;
            if (table.full() ? index.legacy : !canMove || !overflow) return null;
            float height = table.rows().height();
            float desired = top(position, height, origin);
            if (desired + height <= bottom + .01f) return null;
            // 现代通栏表先以未偏移的自然前缀限制纸面位置，再用就位后的栏底净空分片。
            float unshifted = table.full() ? prefix().height() : 0;
            float y = FirstSlice.paperTop(paper, desired, unshifted);
            var area = table.frame().zone(y, height);
            if (area.top() < origin - .01f || !area.intersectsX(0, width)
                    || table.full() && area.intersects(committed)
                    || Lists.first(table.parts()).fitHeight() > bottom - y + .01f) return null;
            var slice = new FirstSlice(0, position.y(), 0, bottom - y, unshifted);
            return new Start(y - origin, false, false, new Fragment(slice, 0, 0, false));
        }

        Start legacyFragment(float y, boolean canMove, boolean overflow, boolean taller) throws IOException {
            // 上移后即使能放下整表，也以原锚点决定前缀。不可分的首行不能吞入第二行。
            if (overflow && y < -.01f && besidePrevious()) {
                var first = Lists.first(table.parts());
                float minimum = first.fitHeight();
                float height = table.rows().height();
                boolean indivisible = minimum > room + .01f && first.cut(room, false) == null;
                if (indivisible && table.count() == 1 && origin + y + height <= bottom + .01f) {
                    return new Start(y, false, false, null);
                }
                float limit = indivisible ? Math.max(room, minimum) : room;
                if (limit > 0 && (height > limit + .01f || table.count() > 1)) {
                    var slice = new FirstSlice(0, position.y(), 0, limit);
                    return new Start(y, false, false, new Fragment(slice, 0, 0, false));
                }
            }
            // 从页顶起排的旧版固定表只可借空白下边距，不能压脚注或页脚。
            if (canMove || !taller || !clearance.below() || !table.rows().notes().isEmpty() || y <= 0) return null;
            var part = prefix();
            if (part.count() == 0 || part.count() == table.count()) return null;
            float delta = Math.min(y, paper.height() - origin - part.height());
            if (delta <= 0) return null;
            return new Start(delta, false, false,
                    new Fragment(new FirstSlice(0, null, 0, room), part.count(), delta, false));
        }
    }

    // 来源边界以实际替换的半开区间为准。未排完的段落从原段内续排，不能同时再交给下一块。
    record Exit(int until, boolean partial, Block next) {}

    Exit exit(int until, int end, List<Band> rest) {
        boolean partial = !rest.isEmpty();
        return new Exit(until, partial, !partial && until < end ? index.blocks.get(until) : null);
    }

    // 只在正文可从表侧继续时留下占区。推进量含已消耗的原段，段后距仍交给下一段折抵。
    private TextWrap.Exclusion continuation(Positioned space, boolean independent, Block block, Band last, float used) {
        var c = space.table();
        var start = space.start();
        var region = space.zone();
        // 行内表的侧绕、拆行和脚注都由行分页接管。旧版按原表外距，新版沿用正文的文字锚点边界。
        if (block instanceof Table next && next.position() == null) {
            var rows = index.legacy ? space.bounds() : region;
            return !c.full() && used < rows.bottom() ? rows : null;
        }
        if (index.singleColumn == null) return null;
        var frame = block instanceof Paragraph p ? p.positionedFrame() : null;
        boolean follows = frame != null && frame.followsText();
        if (last != null && (used > region.bottom() || index.legacy && !follows)) return null;

        boolean anchored = follows || block instanceof Paragraph p && p.sideWrap();
        boolean fixed = last != null && block instanceof Table t && t.position() != null
                && !t.position().y().relative().equals("text");
        var position = c.frame().table().position();
        boolean beside = independent && !c.full();
        if (!beside && anchored && position.textOffset()) {
            beside = c.textAnchor() || !c.full() && !index.legacy && position.y().offset() < 0 && region.bottom() > used;
        }
        if (!beside && (anchored || fixed) && !c.previous() && !position.y().relative().equals("text")) {
            // 旧式浮图和固定表沿用整块推进。随文图文框在新旧模式下都保留自然锚点。
            beside = (!index.legacy || follows || start.fixedPage() && start.inMargin() && c.full() && anchored)
                    && (!c.full() || used < region.top());
        }
        return beside ? region : null;
    }

    // 判断侧文能否交回正文分页。仍需联合避让的相邻浮表保留给 following，
    // 已有行框足以确定的边界不再预排正文。
    boolean independent(Candidate c, TextWrap.Exclusion region, float room) {
        if (index.singleColumn == null || c.previous()
                || index.legacy && c.rows().fitHeight() > room + .01f) return false;
        var position = c.frame().table().position();
        // 通栏表若从文字锚点直接排到表底，无须吸收表下首段。后续浮表仍可回绕这段。
        if (c.full()) return modernText(index, position) && c.independentBody()
                && region.top() <= position.textClearance();
        boolean fixed = !position.y().relative().equals("text");
        if (!fixed && (!c.textAnchor() || position.noOverlap())) return false;
        float remaining = Math.min(room, region.bottom());
        for (int i = c.first() + c.count(); i < lines.size() && remaining > 0; i++) {
            var line = lines.get(i);
            if (line.pageBefore() || line.pageAfter() || index.rowExtents.containsKey(line)) break;
            var at = index.tables.get(line);
            if (at != null) {
                // 后表借用的上一段仍属于正文。后表横向覆盖前表的排除区时，可按后表的锚段回排。
                // 否则需要两侧联合避让，不能把前表的排除区丢掉。
                if (!at.previous() || fixed) return false;
                var next = frame(at.block(), paper.left());
                var anchor = next.table().position();
                if (!anchor.overlapsPrevious() || anchor.noOverlap()) return false;
                var side = next.zone(0, 0);
                return side.left() <= region.left() && side.right() >= region.right();
            }
            remaining -= line.box().height();
        }
        return fixed;
    }

    // 前段首行已被推到表后。后段的纸面锚点仍可回绕这几行。
    // 先以源段距计算后段起点。只在同一栏、同一节投影真正与这段文字相交的障碍。
    record FollowingText(int block, Paragraph source, float first, float origin, float top, float end, float height) {
        ParagraphPlan project(PdfLines text, ParagraphPlan plan, List<TextWrap.Exclusion> projected) throws IOException {
            if (projected.stream().noneMatch(z -> z.top() < end && !z.passed(top))) return plan;
            var areas = new ArrayList<>(plan.space().obstacles());
            for (var zone : projected) areas.add(zone.translated(0, -origin));
            var candidate = plan.remeasure(text, plan.space().withObstacles(areas));
            // 改变后段起点会使预看的同页保证失效，此时仍在后段实排时定位。
            return candidate.bands().size() == plan.bands().size()
                    && Math.abs(stack(candidate.bands()).height() - height) <= .01f ? candidate : plan;
        }
    }

    FollowingText followingText(int table, ParagraphPlan flow, float origin, float tableBottom) {
        int next = table + 1;
        var scope = index.range(table);
        if (!flow.space().retainParagraphOrigin() || index.singleColumn == null || next >= scope.end()
                || !(index.blocks.get(next) instanceof Paragraph p) || p.style().pageBefore() || p.style().floatingFrame()) return null;
        float top = flow.space().top();
        if (top + Lists.first(flow.bands()).box().height() <= tableBottom
                || flow.bands().stream().anyMatch(line -> line.pageAfter() || !line.box().notes().isEmpty())) return null;
        // top 已含段前距。叠放高度的两端是源段距，与正文相接时只留相邻段距中较大的一个。
        float height = stack(flow.bands()).height();
        float end = origin + top + height - flow.before() - flow.after();
        float first = end + Math.max(flow.after(), before(p, scope.blocks(), next - scope.start()));
        return first >= bottom ? null : new FollowingText(next, p, first, origin, origin + tableBottom, end, height);
    }

    // 旧版通栏浮表要求末行连段后距一起放下。只调整末行可用区，前面的行不受影响。
    // 遇到相邻表时仍由正文断行器选择下一个可用位置及宽度，不能把成行的内容直接平移到首表下。
    List<TextWrap.Exclusion> lastLineAreas(List<TextWrap.Exclusion> zones, List<Band> paragraph, float top) {
        if (paragraph.isEmpty()) return zones;
        var edge = ParagraphPlan.Edge.of(paragraph, 0, paragraph.size(), top);
        if (zones.stream().noneMatch(z -> z.spansColumn(width) && edge.end() <= z.top() + .01f
                && edge.bottom() > z.top() + .01f)) return zones;
        return zones.stream().map(z -> !z.spansColumn(width) || z.top() < edge.end() - .01f ? z
                : new TextWrap.Exclusion(z.left(), z.right(), Math.max(edge.top(), z.top() - edge.after()), z.bottom()))
                .toList();
    }

    private static boolean paperAxes(TablePosition pos) {
        return !pos.y().relative().equals("text") && !pos.x().relative().equals("text") && pos.y().align().isEmpty();
    }

    static boolean fixedTop(Table table) {
        var y = table.position().y();
        return !table.legacy() && y.align().isEmpty() && !y.relative().equals("text");
    }

    // 固定表能否完整落在这张纸上，与正文是否可以提前接纳它是两次不同的决定。
    private Ahead paper(Frame frame, BodyIndex.TableAt at, int first, float origin, boolean fresh) {
        var table = frame.table();
        var pos = table.position();
        if (cursor.advance(table, TableSlice.Point.at(at.from())) != null || at.previous()) return null;
        int end = first + at.remaining(index);
        // 原表的重复表头已在源行中。只有续片确需重新拼接表头，才不能沿用原行直接叠放。
        if (end > lines.size() || lines.get(first).repeat() != null
                || lines.subList(first, end).stream().anyMatch(b -> b.pageBefore() || b.advance() != Break.LINE)) return null;
        var c = candidate(frame, first, at, 0);
        if (!c.independentBody()) return null;
        float height = c.rows().height();
        float y = top(pos, height, origin);
        if (y + height > bottom) {
            if (!clearance.below()) return null;
            y = Math.min(y, paper.height() - height);
        }
        if (y < 0 || y < origin && !fresh || height > bottom - origin) return null;
        // 独立落纸也沿用随文表的绕排坐标。绘制和脚注仍按实际表框计算。
        var zone = tableWrap(frame.zone(y, height), false, pos.textClearance());
        return new Ahead(lines.get(first), frame.block(), first, end, 0, c.rows(), frame.x(), y, zone, c.slice(y));
    }

    // 固定位置的整表不参与正文均高。表前若有正文，须先证明前缀可在其上方完整放下。
    Ahead independent(Frame frame, BodyIndex.TableAt at, int first, float origin, boolean fresh) {
        var prefix = lines.subList(0, first);
        if (prefix.stream().anyMatch(b -> b.keepNext() || b.pageBefore() || b.advance() != Break.LINE
                || b.splitter() != null || !b.box().notes().isEmpty() || !b.box().wraps().isEmpty())) return null;
        var pos = frame.table().position();
        if (!paperAxes(pos) && !(first == 0 && !frame.table().legacy() && pos.textOffset() && pos.y().offset() >= 0))
            return null;
        var plan = paper(frame, at, first, origin, fresh);
        if (plan == null || plan.end() == lines.size()
                || !plan.rows().notes().isEmpty() && (first != 0 || frame.table().legacy())) return null;
        if (first != 0 && origin + stack(prefix).height() > plan.zone().top()) return null;
        return plan;
    }

    // 整表内的注在同一纸面接纳。预留由各行的全部引用决定，不能按引用所在行数追加正文高度。
    Ahead noteTable(int first, float column) {
        var at = index.tables.get(lines.get(first));
        if (at == null) return null;
        var frame = frame(at.block(), column);
        return fixedTop(frame.table()) ? paper(frame, at, first, columnTop, true) : null;
    }

    // 表格测量只确定网格，落栏时再确定所在纸面的原点。预看、合并和最终绕排都用这对值。
    record Frame(int block, Table table, float x, float extent, int reference) {
        Frame(int block, Table table, float x, float extent) { this(block, table, x, extent, -1); }
        TextWrap.Exclusion zone(float y, float height) {
            return tableZone(table, x, y, extent, height);
        }
    }

    // 文字相对定位可以借回原稿栏。纸张与页边距有自己的坐标轴，绝不随正文挪栏。
    // 整表和逐行续片都先求定位栏，再只做一次到接收栏的坐标变换。
    record Horizontal(float x, int reference) {}

    static Horizontal horizontal(Table table, float extent, Paper paper, Columns columns, FixedWrapPlan.Cursor cursor,
                                 TableSlice.Point from, int inherited, Reservation preview) {
        float left = columns.left(paper, cursor.column());
        if (!table.position().x().relative().equals("text"))
            return new Horizontal(table.offset(paper, left, extent), -1);
        int reference = inherited;
        if (reference < 0) {
            reference = cursor.reference(table, from);
            if (preview != null && fixedTop(table)) reference = Math.min(reference, preview.column());
        }
        if (reference < 0 || reference >= columns.count()) reference = cursor.column();
        float origin = columns.left(paper, reference);
        return new Horizontal(table.offset(paper, origin, extent) + (origin - left), reference);
    }

    Frame frame(BodyIndex.TableAt at, Reservation preview, Columns columns) {
        var table = (Table) index.blocks.get(at.block());
        float extent = index.grids[at.block()].width();
        var atX = horizontal(table, extent, paper, columns, cursor, TableSlice.Point.at(at.from()), at.reference(), preview);
        return new Frame(at.block(), table, atX.x(), extent, atX.reference());
    }

    Frame frame(int block, float column) {
        var table = (Table) index.blocks.get(block);
        float extent = index.grids[block].width();
        return new Frame(block, table, table.offset(paper, column, extent), extent);
    }

    // 比较同一栏坐标中的最终占区。不能因为右栏有浮表就让左栏的普通表也空出一整行。
    record Ahead(Band anchor, int block, int from, int end, int committed, Box rows, float x, float top,
                 TextWrap.Exclusion zone, TableSlice slice) {
        boolean reserveOnly() { return slice == null; }
    }

    // 避让后行数、脚注和末行均可能改变。表框需完整落下，正文按新行首和本次断点重验。
    boolean fitsContinuation(Ahead table, ParagraphPlan trial, float limit) {
        if (table.top() + table.rows().height() > limit + .01f) return false;
        var bands = trial.bands();
        float start = trial.space().top();
        var edge = ParagraphPlan.Edge.of(bands, 0, bands.size(), start);
        // 与 lastLineAreas 一致，旧版要求完整行和段后距均落在这一页。
        if (index.legacy) return edge.bottom() <= limit + .01f;
        return fitsText(Lists.last(bands), edge.top() - start, limit - start);
    }

    // 行首已含段前净额。末行须留出自身预留量，可舍行距和段后距不计入本次落页。
    private static boolean fitsText(Band last, float toLast, float room) {
        return RowGroups.Group.fitsHeight(last, toLast + last.fitHeight(), room);
    }

    record PreviewLine(Band band, float top, float below) {
        // 预看续行和已排空段的文字起点都在行内已付的侧绕距离之后。推进游标仍用完整行高。
        static PreviewLine of(Band line, ParagraphPlan.Binding binding, float at, float below) {
            var space = AnchorLineSpace.of(line, binding);
            return new PreviewLine(space.text(), at + space.paid().height(), below);
        }
    }

    // 预看正文和已排纯空段使用同一段相交后缀。落页检查用末行净高，后文按实际行高推进。
    record ShiftedText(Band last, float top, float toLast, float advance) {
        boolean fits(float bottom) { return fitsText(last, toLast, bottom - top); }
    }

    private static ShiftedText below(List<PreviewLine> text, TextWrap.Exclusion zone) {
        for (var line : text) {
            if (!zone.reachedBy(line.top() + line.band().box().height())) continue;
            var last = Lists.last(text);
            float top = zone.bottom() + line.below();
            return top <= line.top() ? null : new ShiftedText(last.band(), top,
                    last.top() - line.top(), top - line.top());
        }
        return null;
    }

    // 固定在纸面、页边距或向上偏移的浮表可能与前文相交。在首行落页前，
    // 用不含环绕的原始行高检查锚点。表所在页已确定才移出行流并复用图片的避让逻辑。
    Ahead preceding(int start, Band initial, TextGap entry, float column, float cursor, float pageStart,
                    float headerClearance, float capacity) throws IOException {
        float y = cursor, gap = entry.before();
        var fragments = new ArrayList<TextWrap.Exclusion>();
        var text = new ArrayList<PreviewLine>();
        boolean pendingWrap = false;
        boolean notes = false;
        for (int j = start; j < lines.size() && y <= bottom; j++) {
            var band = lines.get(j);
            if (j > start && band.pageBefore() || band.advance() != Break.LINE || !band.box().wraps().isEmpty()) return null;
            notes |= !band.box().notes().isEmpty();
            var at = index.tables.get(band);
            if (at == null) {
                Integer paragraph = index.wrapStart(band);
                if (paragraph != null && ((Paragraph) index.blocks.get(paragraph)).sideWrap()) pendingWrap = true;
                // 跨页行实际从未排完的部分开始，原数组保留的是拆分前整行。
                var part = j == start ? initial : band;
                float before = j == start ? gap : index.gapAfter(lines, j, gap);
                var row = index.row(band);
                if (!index.legacy && row != null && !row.positioned()) {
                    float top = y + before;
                    fragments.add(new TextWrap.Exclusion(row.left(), row.right(), top,
                            top + part.box().height() + row.following()));
                } else if (!index.legacy && fragments.isEmpty() && !pendingWrap) {
                    float below = j == start ? entry.below() : TextGap.unpaid(before, gap);
                    text.add(PreviewLine.of(part, index.binding(band), y + before, below));
                }
                y += before + part.box().height();
                gap = part.after();
                continue;
            }
            int block = at.block();
            var table = (Table) index.blocks.get(block);
            var pos = table.position();
            int committed = 0;
            if (at.deferredStart() != null && pos.textOffset() && pos.overlapsPrevious()) {
                int first = j - index.count(block - 1);
                if (first >= 0 && first < start && lines.get(first) == at.deferredStart()) committed = start - first;
            }
            // 仅在确定上一页断点时，才能按尚未落页的引用重新计算脚注占用。
            if (notes && committed == 0) return null;
            // 尚未绕排的图文可能把后面的文字锚点推到另一页，不能用原行高提前取走浮表。
            if (pendingWrap && pos.textOffset()) return null;
            float shift = pos.textOffset() ? headerClearance : 0;
            if (pos.y().relative().equals("text") && !pos.overlapsPrevious() && pos.y().offset() >= shift) return null;
            int from = j + (at.previous() ? index.count(block - 1) : 0);
            int end = from + at.remaining(index);
            // repeat 只在续页时生效。下方同时检查整表的目标位置和首行锚点是否放得下。
            if (end > lines.size() || from == start
                    || lines.subList(from, end).stream().anyMatch(row -> row.pageBefore() || row.advance() != Break.LINE
                            || !row.box().notes().isEmpty())) return null;
            var frame = frame(block, column);
            // 多栏只提前接纳固定的独立整表。随文、通栏和首片由原有分栏和拆表流程决定。
            if (index.singleColumn == null && (pos.textOffset() || !pos.y().align().isEmpty()
                    || pendingWrap || !fragments.isEmpty())) return null;
            float prior = at.previous() ? textStart(pos, j, false, gap).height(lines.subList(j, from)) : 0;
            var c = candidate(frame, from, at, prior);
            float origin = y + gap;
            var decision = start(c, start, origin, capacity, 0, origin > pageStart);
            if (!(decision instanceof Start plan)) return null;
            float top = origin + plan.offset();
            var rows = c.rows();
            boolean full = c.full();
            float extent = rows.height();
            boolean reserveOnly = shift > 0 && !pos.explicitOffset();
            if (plan.fragment() != null) {
                // 固定首片可回伸到前文旁边。只预留当前页能确定的行，不取走表格，
                // 正文绕排后的锚点和实际分片仍由逐行分页决定。
                var slice = plan.fragment().anchor();
                if (full || pendingWrap || slice == null || slice.fixed() == null) return null;
                var prefix = firstRows(c.parts(), ignored -> slice.prefix());
                if (prefix.count() == 0) return null;
                extent = prefix.height();
                reserveOnly = true;
            }
            if (index.singleColumn == null && (full || reserveOnly)) return null;
            if (top < 0 || top + extent > bottom + .01f) return null;
            var zone = frame.zone(top, extent);
            // 页中重查只接纳不侵入已排正文的通栏表。新版文字锚点向上偏移时，
            // 确认落页的表也可能同时覆盖多段尚未提交的文字。
            boolean rises = modernText(index, pos) && pos.y().offset() < 0;
            if (cursor != pageStart && (!full || !pos.y().align().isEmpty()
                    || pos.y().relative().equals("text") && !rises || zone.top() < cursor - .05f)) return null;
            if (zone.bottom() <= cursor || !zone.intersectsX(0, width)) return null;
            // 新版行内表按本页剩余整片避让。后来的通栏定位表若会挤走其中几行，
            // 保留表片原位，等浮表锚点实际到达时再判断换页。相交按物理表框，不借正文的一缇。
            boolean crosses = false;
            for (var part : fragments) {
                if (!zone.intersects(part)) continue;
                if (full && !pos.textOffset() && zone.bottom() + part.bottom() - part.top() > bottom + .01f) return null;
                crosses = true;
            }
            if (full) zone = new TextWrap.Exclusion(0, width, zone.top() + (crosses ? 0 : pos.textClearance()),
                    zone.bottom() + (rises ? pos.textClearance() : 0));
            // 预放与正式避让共用实际顶线。固定参照按物理框求交，不能再借文字偏移的一缇。
            if (!zone.reachedBy(y + shift)) return null;
            if (!index.legacy && full && !pos.y().relative().equals("text") && pos.y().align().isEmpty()
                    && fragments.isEmpty() && !pendingWrap && zone.top() > cursor) {
                var shifted = below(text, zone);
                if (shifted != null && !shifted.fits(bottom)) return null;
            }
            // 零偏移仍随正文移动，预留绕排区域即可，表本身留在原行流中。
            return new Ahead(band, block, from, end, committed, rows, frame.x(), top, zone, reserveOnly ? null : c.slice(top));
        }
        return null;
    }

    // 锚点只约束首片。固定参照在目标页重求坐标，文字参照从目标行起笔。
    // 纸面上移只移动表框；文字锚点上移会改变可排的实际行数，两者不可共用负偏移补偿。
    record FirstSlice(float offset, Axis fixed, float clearance, float prefix, float unshiftedHeight) {
        FirstSlice(float offset, Axis fixed, float clearance, float prefix) {
            this(offset, fixed, clearance, prefix, 0);
        }

        // 只有按自然断点约束首片的直接定位表才传入非零高度。
        static float paperTop(Paper paper, float top, float unshiftedHeight) {
            return unshiftedHeight > 0 ? Math.min(top, paper.height() - unshiftedHeight) : top;
        }

        float gap(Paper paper, float cursor, float before) {
            if (fixed == null) return Math.max(-cursor, before + offset);
            float top = fixed.position(0, paper.height(), paper.top(), paper.bottom(), cursor);
            return Math.max(0, paperTop(paper, top, unshiftedHeight)) - cursor;
        }

        float limitShift(float room, boolean singleColumn) {
            return singleColumn ? Math.min(-clearance, prefix - room) : -clearance;
        }
    }

    record Deferred(TextGap gap, boolean below) {
        static final Deferred NORMAL = new Deferred(null, false);
        static final Deferred UNMEASURED = new Deferred(null, true);

        static Deferred beside(TextGap gap) { return new Deferred(gap, false); }

        // 已让到表底的首行按试排的净额接续。未试或尚未遇到障碍时，仍由正文计算入口段距。
        static Deferred below(TextGap spacing) {
            return new Deferred(new TextGap(spacing.below(), spacing.below()), true);
        }
    }

    // 表旁排的段落可能只有前几行进入合并框。剩下的行保留已塑形文字的实际续排起点。
    record Absorbed(ParagraphPlan plan, int used) {}

    // 表后只交给同一原稿的首个未消费段。按源块而非试排行框识别，换页换栏即失效。
    record Following(int page, int column, int block, TextGap gap, boolean below, float tableAdvance) {
        boolean starts(int physical, int col, ParagraphPlan.Binding at) {
            return page == physical && column == col && at != null && at.block() == block && at.ordinal() == 0;
        }
    }

    // 候选未接纳时，页码、段落来源、后表锚点和后文避让均不变。只有合并框会替换多个源块，
    // 行级拆分仍由原网格负责。两个半开区间分别对应正文块和当前试排序列。
    record Combined(List<Band> source, int from, int end, int fromBlock, int untilBlock,
                    Band band, List<Band> rest, List<Absorbed> paragraphs, Following following,
                    List<FloatingPicture> pictures, Reservation reservation, List<Footprint> footprints) implements Pending {
        // 合并框被本页注区拒收时，回到原始行组找可接纳的前缀。尚未提交的侧文留在源序列中。
        Combined prefix(RowNotes.Selection selected, float anchor) throws IOException {
            if (footprints.size() != 1) return null;
            var footprint = Lists.first(footprints);
            var table = footprint.candidate();
            float top = anchor + footprint.offset();
            float bottom = top + table.rows().height();
            if (!selected.offer().excludes(Math.max(anchor, bottom)) || table.count() < 2
                    || table.rows().notes().isEmpty() || !table.independentBody() || !fixedTop(footprint.source())) return null;
            var limits = selected.table(anchor, top, band.box().notes());
            int count = firstRows(table.parts(), limits::room).count();
            if (count == 0 || count == table.count() || table.headerOnly(count)) return null;
            var accepted = table.prefix(count);
            var frame = table.frame();
            var layer = accepted.rows().offset(frame.x(), footprint.offset());
            var first = new Band(layer, 0, 0, band.pageBefore(), Break.PAGE, false, null, null);
            // 原表与它的注区在纸面上互斥时，固定偏移属于首片。余行按普通续片进栏。
            // 若仅是前文或锚点被注区排斥，原位置仍有效，到新页按该页参照重新定位。
            var resume = bottom > selected.offer().top() + .01f ? Continuation.ROWS : Continuation.ANCHOR;
            return new Combined(source, from, from + count, frame.block(), frame.block() + 1, first,
                    List.of(), List.of(), null, List.of(), null, List.of(footprint.prefix(accepted, resume)));
        }

        List<Band> preview() {
            var trial = new ArrayList<>(source);
            trial.set(from, band);
            trial.subList(from + 1, end).clear();
            trial.addAll(from + 1, rest);
            return trial;
        }
    }

    sealed interface Placement {}

    // 只有这两种试排结果必须等到正文、脚注和避让同时通过才可提交。
    sealed interface Pending extends Placement {}

    // 与前段不能合排。前段按正文走，表重新从自己的首行进入。
    record Detached(Band firstRow) implements Placement {}

    // 同页组或脚注仍可拒收首行。只给试排返回本栏的行框，续行归属和末片避让延迟到接纳。
    record Split(Candidate table, Fragment fragment, PdfTables.RowExtent ordinary,
                 PdfTables.RowExtent first, boolean wrapTail) implements Pending {}

    Split split(Candidate source, Fragment fragment, int end, float height, int page) {
        var frame = source.frame();
        var row = source.extent(source.from());
        var first = fragment.shiftedRows() == 0 ? row
                : new PdfTables.RowExtent(0, frame.extent(), frame.table(), page, fragment.shift()).atGroup(source.from());
        return new Split(source, fragment, row, first, wrapsTail(source, fragment, end, height));
    }

    record TablePart(int count, float height) {}

    @FunctionalInterface private interface RowSpace { float room(Band row) throws IOException; }

    private static TablePart firstRows(List<Band> rows, RowSpace limit) throws IOException {
        float height = 0, filled = 0;
        int accepted = 0;
        for (var band : rows) {
            if (accepted > 0 && band.pageBefore() || filled + band.fitHeight() > limit.room(band) + .01f) break;
            height = filled + band.fitHeight();
            filled += band.box().height();
            accepted++;
            if (band.pageAfter()) break;
        }
        return new TablePart(accepted, height);
    }

    // 通栏浮表的正偏移给正文留出了空间。后一个文字锚点仍从已排正文的末端起算，
    // 若第二张通栏表连同绕排间距都能放在第一张上方，就不必等到第一张表底再起排。
    Band above(int block, List<Band> bands, float room, float column) {
        var table = (Table) index.blocks.get(block);
        var pos = table.position();
        if (room <= 0 || !pos.textOffset() || pos.overlapsPrevious() || pos.y().offset() < 0
                || Lists.last(bands).keepNext()) return null;
        var rows = stack(bands);
        float top = pos.y().offset();
        float after = pos.distance().bottom() + pos.textClearance();
        if (top + rows.height() + after > room + .01f || !rows.notes().isEmpty()) return null;
        var frame = frame(block, column);
        var zone = frame.zone(top, rows.height());
        if (!zone.spansColumn(width)) return null;
        return new Band(rows.offset(frame.x(), top), 0, after, false, Break.LINE, false, null, null);
    }

    // 同组成员共享正文起点，但各自保留源行、实收表框和带文字间距的绕排区。
    record Layer(Footprint footprint, TextWrap.Exclusion zone) {
        int block() { return footprint.frame().block(); }
        int rows() { return footprint.candidate().count(); }
    }

    // 物理外框用于跨栏投影，环绕区还包含 Word 的通栏和文字定位规则。末尾标记只在
    // 通栏表挡住其行框时与表共用一行，不能因此改变未消费的正文块边界。
    record Positioned(Layer layer, Start start, float room, int end, int contentEnd, boolean continuous, boolean markAbove) {
        Candidate table() { return layer.footprint().candidate(); }
        TextWrap.Exclusion bounds() { return layer.footprint().zone(); }
        TextWrap.Exclusion zone() { return layer.zone(); }
        boolean last() { return layer.block() + 1 == contentEnd; }

        boolean sharesMark(int block) {
            if (block != contentEnd || !last() || !table().full() || markAbove) return false;
            var source = table().frame().table();
            return table().textAnchor() ? source.position().explicitOffset() : source.legacy();
        }
    }

    // 首表和后续合排表分别避开本页实收的表片。横移和纵移同时更新表框、绘制和绕排。
    private Layer placeLayer(Candidate table, float offset, float origin, boolean whole) {
        var frame = table.frame();
        var bounds = frame.zone(offset, table.rows().height());
        if (whole && index.multipleColumns) {
            var delta = exclusions.shift(frame.table(), cursor.column(), bounds.translated(0, origin), bottom);
            bounds = bounds.translated(delta.x(), delta.y());
            table = table.moved(frame.x() + delta.x(), bounds.spansColumn(width));
            offset += delta.y();
        }
        float clearance = table.textAnchor() ? frame.table().position().textClearance() : 0;
        return layer(table, offset, bounds, tableWrap(bounds, table.full(), clearance));
    }

    Positioned positioned(Candidate table, Start start, float origin, int end, boolean continuous) {
        var layer = placeLayer(table, start.offset(), origin, start.fragment() == null);
        float offset = layer.footprint().offset();
        if (offset != start.offset()) start = new Start(offset, start.inMargin(), start.fixedPage(),
                null, start.fromNextColumn(), start.shifted());
        boolean markAbove = index.trailingMark && Lists.last(lines).fitHeight() <= layer.zone().top() + .01f;
        return new Positioned(layer, start, bottom - origin, end, end - (index.trailingMark ? 1 : 0), continuous, markAbove);
    }

    // 试排一次确定三种量。正文按 advance 前进，fit 是不可舍弃的占高，required 还包括
    // 本页须为浮表预留的部分。预留不再次推进正文，边距内能绘制的部分也不占用栏高。
    private record Handoff(float advance, float fit, float required, float after, TextWrap.Exclusion carry) {
        static Handoff beside(float advance, float required, float after, TextWrap.Exclusion zone) {
            return new Handoff(advance, advance, required, after, zone);
        }

        Band band(Box layers, boolean before, Band last, float room) {
            var box = layers.resized(advance, advance - Math.min(fit, room));
            return new Band(box, 0, after, before, last == null ? Break.LINE : last.advance(),
                    last != null && last.keepNext(), null, null, null, Math.max(0, required - fit));
        }
    }

    // 保存实测表框与排字用的绕排区。前栏是否接触按表框和栏侧距判定，不能反推自侧文的最小留白。
    enum Continuation { DONE, ROWS, ANCHOR }

    record Footprint(Candidate candidate, float offset, TextWrap.Exclusion zone,
                     TextWrap.Exclusion currentBody, Continuation continuation) {
        Frame frame() { return candidate.frame(); }
        Table source() { return frame().table(); }

        TableSlice slice() { return candidate.slice(offset); }
        Box box() { return candidate.rows().offset(frame().x(), offset); }

        Footprint prefix(Candidate accepted, Continuation continuation) {
            return new Footprint(accepted, offset, frame().zone(offset, accepted.rows().height()),
                    currentBody, continuation);
        }

        boolean touches(float origin, float left, float width) {
            return source().touchesColumn(origin + frame().x() - left, frame().extent(), width);
        }
    }

    private Layer layer(Candidate candidate, float offset, TextWrap.Exclusion bounds, TextWrap.Exclusion wrap) {
        var table = candidate.frame().table();
        boolean anchored = !candidate.previous() && !table.position().y().relative().equals("text");
        return new Layer(new Footprint(candidate, offset, bounds, anchored ? committed : null, Continuation.DONE), wrap);
    }

    record Result(Band band, Reservation reservation, Exit exit, float tableAdvance) {
        Following following(int page, int column, Deferred next) {
            return exit.next() instanceof Paragraph
                    ? new Following(page, column, exit.until(), next.gap(), next.below(), tableAdvance) : null;
        }
    }

    Result finish(Positioned space, FloatingTableGroup.Layout layout, Band last, Exit exit, List<TextWrap.Exclusion> tables,
                  boolean independent, boolean pageBefore) {
        var c = space.table();
        var frame = c.frame();
        var table = frame.table();
        var pos = table.position();
        var zone = space.zone();
        var start = space.start();
        float bottom = layout.bottom();
        float used = layout.used();
        float after = last == null ? 0 : last.after();
        // 被锚点隔开的表前段距不与表后段折抵。表格本身覆盖掉的段后距也不能再算一次。
        float trailing = modernText(index, pos) && c.previous() && exit.until() == frame.block() + 1
                ? 0 : Math.min(after, Math.max(0, used - bottom));
        // 整张表向上移过文字锚点时，仍在锚点下方检查一份原表的高度。
        float anchor = !c.previous() && !start.fromNextColumn() && pos.y().relative().equals("text") && start.offset() + c.rows().height() <= 0
                ? c.rows().height() : 0;
        boolean single = tables.size() == 1;
        Handoff result = null;
        if (single && !exit.partial()) {
            if (space.continuous() && exit.until() >= space.contentEnd()) {
                result = sectionEnd(space, bottom, used, trailing);
            }
            if (result == null && !space.last()) {
                var next = continuation(space, independent, exit.next(), last, used);
                if (next != null) {
                    float required = index.legacy ? c.rows().fitHeight() : next.bottom();
                    result = Handoff.beside(used - after, Math.max(anchor, required), after, next);
                }
            }
        }
        if (result == null) {
            result = below(space, bottom, used, last, single, independent, trailing, anchor);
        }

        float limit = start.inMargin() && used <= space.room() + .01f && result.advance() <= Math.max(bottom, zone.bottom()) + .01f
                ? space.room() : Float.POSITIVE_INFINITY;
        var band = result.band(layout.box(), pageBefore, last, limit);
        // 同栏后文只接续未用完的绕排区。其他栏从实际表框独立投影，不能用正文推进量代替。
        var carry = result.carry();
        boolean untouched = single && last == null;
        var use = untouched && c.independentBody() ? Use.INDEPENDENT : Use.FLOW;
        float tableAdvance = anchorAdvance(tables, result.advance(), used);
        var local = carry == null ? null : new Reservation(carry, table, use, c.slice(start.offset()), -1);
        return new Result(band, local, exit, tableAdvance);
    }

    // 通栏表只推开文字行。前文已占的行高和段后距属于正文，下一段的原点在它们之后。
    // 旧版在相邻通栏表之间有净空时，还能先把段锚推进到空隙。
    private float anchorAdvance(List<TextWrap.Exclusion> tables, float advance, float used) {
        if (advance <= used) return 0;
        for (var zone : tables) if (!zone.spansColumn(width)) return 0;
        if (!index.legacy || tables.size() == 1) return advance - used;
        float start = used, end = 0;
        for (var zone : tables.stream().sorted(java.util.Comparator.comparingDouble(TextWrap.Exclusion::top)).toList()) {
            if (zone.top() > end + .01f) start = Math.max(start, end);
            end = Math.max(end, zone.bottom());
        }
        return Math.max(0, advance - start);
    }

    private Handoff below(Positioned space, float bottom, float used, Band last, boolean single,
                          boolean independent, float trailing, float anchor) {
        var c = space.table();
        var frame = c.frame();
        var pos = frame.table().position();
        float advance = Math.max(bottom, used) - trailing;
        float fit = advance;
        // 通栏随文定位多占一缇。旧版只要求原表能落页。
        if (c.full() && c.textAnchor() && bottom >= used && (pos.explicitOffset()
                || index.legacy && frame.block() + 1 == space.end())) {
            advance += .05f;
            fit = index.legacy ? bottom - space.start().offset() - trailing : advance;
        } else if (used > bottom && last != null && (last.after() == 0 || c.full() && !index.legacy)) {
            // 末行的网格留白可舍，不能借用表格或行间的空间。
            float spare = Math.max(0, last.box().leadingBelow() - last.bottomReserve());
            fit -= Math.min(advance - bottom, spare);
        }
        // 表下绕排距离只影响下一段的起点，不增加表框所需的高度。
        if (single && used <= bottom) {
            float edge = space.bounds().bottom();
            if (c.textAnchor() && (!c.full() || independent)) {
                if (index.legacy) {
                    fit = Math.max(c.rows().fitHeight(), used);
                    edge = Math.max(edge, fit);
                } else {
                    // 新版多栏的定位编码余量只影响绕排下沿，末行恰好落在栏底时不额外消耗一缇。
                    edge = space.zone().bottom();
                    float extent = index.singleColumn == null ? space.bounds().bottom() : edge;
                    fit = Math.max(advance, extent - Math.max(0, pos.distance().bottom()));
                }
            }
            advance = Math.max(advance, edge);
        }
        return new Handoff(advance, fit, anchor, trailing, null);
    }

    private Handoff sectionEnd(Positioned space, float bottom, float text, float trailing) {
        var table = space.table();
        var zone = space.zone();
        var position = table.frame().table().position();
        boolean fitsAbove = text <= zone.top() + .01f;
        if (!position.y().relative().equals("text")) {
            if (text >= bottom || table.full() && !fitsAbove) return null;
            return Handoff.beside(text, bottom, trailing, zone);
        }
        if (!table.textAnchor() || !space.last() && text >= zone.bottom()) return null;
        // 没有显式偏移的通栏文字锚点随正文推进。其余通栏表只有上方仍可接排时才交出避让区。
        if (table.full() && (!position.explicitOffset() || !(space.last() ? index.legacy || space.markAbove() : fitsAbove))) return null;
        if (!index.legacy) return Handoff.beside(text, zone.bottom(), trailing, zone);
        // 旧版只按原表高度检查落页。跨越版心下沿时沿用整表占高。
        float height = table.rows().height();
        if (!table.full()) {
            // 旧版窄表占用一缇节标记。节末表把文字锚点的编码余量带到下节，
            // 只延长绕排下界，不能移动已排定的表框和上界。
            text += .05f;
            if (space.last() && position.textClearance() > 0) {
                zone = new TextWrap.Exclusion(zone.left(), zone.right(), zone.top(),
                        zone.bottom() + position.textClearance());
            }
        }
        if (height > space.room() + .01f) text = table.full() ? zone.bottom() : height;
        return Handoff.beside(text, height, trailing, zone);
    }

    // 同栏浮表可伸入页边距，不可覆盖邻栏。跨栏表仍须独立保留后栏避让范围。
    private boolean inColumn(float column, float x, float span) {
        return x < width && x + span > 0 && (x >= 0 || column == paper.left())
                && (x + span <= width + .01f || column + width >= paper.width() - paper.right() - .01f);
    }

    // 多栏中只有同栏、允许相叠且没有脚注的纸面横向定位表可以共用一个正文起点。
    boolean sharesColumn(Frame frame, Box rows, float column) {
        var position = frame.table().position();
        return position.textOffset() && position.y().offset() >= 0 && !position.noOverlap()
                && position.x().relative().equals("page") && rows.notes().isEmpty()
                && inColumn(column, frame.x(), frame.extent());
    }

    // 显式文字偏移以编码的缇数确定绕排范围，纸张和页边距定位按实际表框。
    // tblpY=1 与 0 均按原点绘制，文字锚点的非零编码仍使绕排下沿多出一缇。
    private TextWrap.Exclusion tableWrap(TextWrap.Exclusion zone, boolean full, float offset) {
        if (!full) return zone.translated(0, offset);
        return new TextWrap.Exclusion(0, width,
                zone.top() + offset, zone.bottom() + offset);
    }

    // 相邻窄浮表共享正文起点。各自的纵向位置仍按纸面、页边距或文字锚点计算。
    // 多栏只合并同栏内直接相邻、允许重叠的文字锚点。跨页和强制换页仍由各表独立处理。
    Layer adjacent(int start, int block, TablePosition first, TextWrap.Exclusion region,
                   float origin, float preceding, float column, List<TextWrap.Exclusion> occupied) {
        if (start >= lines.size()) return null;
        var at = index.tables.get(lines.get(start));
        if (at == null || at.block() != block + (at.previous() ? 2 : 1)
                || at.block() >= index.range(block).end()) return null;
        var table = (Table) index.blocks.get(at.block());
        var position = table.position();
        if (!position.y().align().isEmpty()) return null;
        if (index.singleColumn == null && at.previous()) return null;
        int from = start + (at.previous() ? index.count(block + 1) : 0);
        int end = from + at.remaining(index);
        if (end > lines.size() || lines.subList(start, end).stream().anyMatch(b -> b.pageBefore() || b.pageAfter())) return null;
        var frame = frame(at.block(), column);
        var candidate = candidate(frame, from, at, preceding);
        var rows = candidate.rows();
        float anchor = origin + preceding + (at.previous() ? stack(lines.subList(start, from)).height() : 0);
        float y = top(position, rows.height(), anchor) - origin;
        if (position.textOffset()) y = Math.max(-origin, y);
        if (origin + y < 0 || origin + y + rows.height() > bottom + .01f) return null;
        if (index.singleColumn == null) {
            if (!sharesColumn(frame, rows, column)) return null;
            var layer = placeLayer(candidate, y, origin, true);
            // 已移往邻栏或另页的成员需从自己的锚点重新进入，不能拖走此前已可落位的表。
            if (exclusions.check(layer.footprint().slice().translated(column, origin), cursor) != null) return null;
            return layer;
        }
        float span = frame.extent(), x = frame.x();
        var zone = frame.zone(y, rows.height());
        boolean avoid = first.noOverlap() || position.noOverlap();
        if (region.spansColumn(width) || zone.spansColumn(width)) {
            if (at.previous() || !rows.notes().isEmpty()) return null;
            boolean full = zone.spansColumn(width);
            if (!position.textOffset()) {
                // 纸面坐标不能因另一张表整体移页而改用旧页参照。两张表有独立空位时可原地放下。
                if (first.textOffset() && zone.bottom() > region.top() || avoid && region.intersects(zone)) return null;
            } else if (position.y().offset() < 0) {
                // 两张表之间没有正文，向上定位仍共享原文字起点。禁重叠时先用前表上方的空间。
                if (avoid && region.intersects(zone)) {
                    y += region.top() - first.textClearance() - zone.bottom();
                    if (origin + y < 0) return null;
                    zone = frame.zone(y, rows.height());
                }
            } else {
                var wrap = tableWrap(zone, full, position.textClearance());
                if (region.intersects(wrap)) {
                    if (!avoid && region.spansColumn(width)) return null;
                    if (avoid) {
                        y += region.bottom() - wrap.top();
                        if (origin + y + rows.height() > bottom + .01f) return null;
                        zone = frame.zone(y, rows.height());
                    }
                }
            }
            if (zone.top() < 0 && frame.zone(origin + y, rows.height()).intersects(committed)) return null;
            var wrap = tableWrap(zone, full, position.textClearance());
            return layer(candidate, y, zone, wrap);
        }
        // 两张窄表间已接纳正文时，后表只能使用原锚点的净空。不能再横移前表旁的对象，
        // 也不能事后追加预留而改变已排文字的脚注边界。
        if (!occupied.isEmpty()) {
            if (!rows.notes().isEmpty() || zone.reachedBy(preceding) || occupied.stream().anyMatch(zone::intersects))
                return null;
        } else if (avoid && region.intersects(zone)) {
            x += x > (width - span) / 2 ? region.left() - zone.right() : region.right() - zone.left();
            if (x < 0 || x + span > width) return null;
            zone = tableZone(table, x, y, span, rows.height());
        }
        return layer(candidate.moved(x, zone.spansColumn(width)), y, zone, zone);
    }
}

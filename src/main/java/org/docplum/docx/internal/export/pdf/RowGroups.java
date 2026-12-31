package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PageExclusions.FloatingPicture;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.Cut;
import org.docplum.docx.internal.export.pdf.PageFootnotes.Footnotes;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.Columns;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

// 一次行布局内按需找同页组。等宽栏可复用后缀，不等宽栏可能在试排期间替换行。
final class RowGroups {
    // linkedRows 指来源链跨过带同页要求的表行。local 只保留这条链内当前段或表的
    // 试排范围，仍受原链的行间规则约束。它没有下一层 local。
    record Group(float height, Band last, int end, Box firstNote, boolean linkedRows, Group local) {
        private static Group single(int index, Band line, boolean linkedRows) {
            var note = line.box().notes().isEmpty() ? null : line.box();
            return new Group(line.fitHeight(), line, index + 1, note, linkedRows, null);
        }

        // 标题接一行表也要按表格断点接纳。是否跨过带同页要求的表行只决定如何拆链。
        boolean includesTable() { return linkedRows || last.splitter() != null; }

        Band bodyEnd() { return includesTable() ? null : last; }

        // 栏末的可舍行距用于判断能否放下正文。平衡网格时须比较完整行框，
        // 否则同样占一格，末行字号较小的一栏反而会抢走另一栏的一行。
        float columnHeight(boolean wholeGrid) {
            return wholeGrid ? height + Math.max(0, last.box().height() - last.fitHeight()) : height;
        }

        // 整链超过物理栏高时，空栏仍要优先容纳能独立放下的一段或首表。
        // 用暂定栏高判断是否拆链会让均栏试排拆开本来能完整放下的段落。
        Group opening(float capacity) {
            return local != null && height > capacity ? local : this;
        }

        // 一整组放不下时还需逐段判断。两次判断都要与逐行落页使用同一精度。
        static boolean fitsHeight(Band last, float height, float room) {
            return last.splitter() == null ? nearestLayoutUnit(height) <= nearestLayoutUnit(room) : height <= room + .01f;
        }

        private boolean fitsAfter(float prefix, float room, RowNotes notes, float minimum) throws IOException {
            float reserve = minimum > 0 ? notes.reserve(minimum, last) : 0;
            return fits(room - reserve - prefix);
        }

        // 与下段同页只需容纳末尾表格行的首个可拆分片段。
        boolean fits(float room) throws IOException {
            return fitsHeight(last, height, room)
                    || last.splitter() != null && last.cut(room - (height - last.fitHeight()), false) != null;
        }
    }

    // 注区先按实际引用结算。尚未落位的正文在剩余空间内再与页边障碍取交集。
    record Position(PageExclusions.Window window, int column, float top) {
        float textRoom(float available) { return window.textRoom(column, top, available); }
    }

    // 标题和表头同页时，只有同一张表的连续行共用列线。按实际末行类型选择窗口，
    // 前面连着表行的正文仍须满足当前栏的文本边界。
    float room(int start, Group group, Position position, float available) throws IOException {
        if (group.last().splitter() == null) return position.textRoom(available);
        var window = position.window();
        if (group.end() == start + 1 || !window.onlyPageMargins()) return available;
        int last = group.end() - 1;
        var row = index.row(lines.get(last));
        if (row == null || row.positioned()) return available;
        int first = last;
        if (index.rowAhead(lines.get(last)) != null) return available;
        while (first > start && lines.get(first - 1).splitter() != null) {
            var line = lines.get(--first);
            var source = index.row(line);
            if (source == null || source.table() != row.table() || index.rowAhead(line) != null) return available;
        }
        var trial = group.last();
        if (first < last) {
            var rows = first == start ? group : at(first);
            if (rows.end() != group.end()) return available;
            trial = RowPlacement.withPrefix(trial, lines.get(first).box(), rows.height() - trial.fitHeight());
        }
        float prefix = group.height() - trial.fitHeight();
        float top = position.top();
        var at = window.row(row, null, position.column(), false, top + prefix, trial, top + available,
                ignored -> 0, RowPlacement.Scope.FLOW);
        return Math.min(at.space(top), position.textRoom(available));
    }

    final List<Band> lines;
    private Map<Integer, Group> cached;
    private int firstCached = Integer.MAX_VALUE;
    private int placedCount;
    private final BodyIndex index;
    private Band splitAfter;
    private PdfTables.PageSpace space;
    private Map<Integer, Group> projected;
    // 当前页栏中已按同一宽高量过的连续行。分组拆开时，余文仍可复用相同几何。
    private int measuredFrom, measuredEnd;
    private float measuredWidth, measuredHeight;

    RowGroups(List<Band> lines, BodyIndex index) {
        this.lines = lines;
        this.index = index;
        cached = index.variableWidth ? null : new HashMap<>();
        placedCount = index.placed.size();
    }

    // 正文段后缀替换后，组高、脚注及跨段连接只向前传递。行数未变时后续原段的行号仍然有效。
    void replace(int first, ParagraphPlan plan) {
        int size = lines.size();
        index.replace(lines, first, plan);
        measuredEnd = 0;
        projected = null;
        space = null;
        if (cached == null || cached.isEmpty()) return;
        int end = first + plan.bands().size();
        if (size != lines.size()) cached = new HashMap<>();
        else for (int i = firstCached; i < end; i++) cached.remove(i);
        firstCached = end;
    }

    // 缓存只保留原始行与同页关系。目标版心变化时仅失效表格参与的组高。
    // 源行仍用于书签、同页和浮动对象索引，不把试排后的行写回原表。
    RowGroups forPage(Paper paper, float capacity) {
        float body = paper.textHeight(capacity);
        float nominal = index.singleColumn == null ? 0 : paper.textHeight();
        if (space == null || space.capacity() != body || space.nominal() != nominal) {
            space = new PdfTables.PageSpace(body, nominal, index.imageMargin);
            projected = null;
        }
        return this;
    }

    Band resolve(Band band) throws IOException {
        return space == null ? band : space.resolve(band);
    }

    // 跨页段落剩三行时，不能为保留段末两行而把本栏第一行单独留下。
    private boolean orphan(int first, int columnStart) {
        return first == columnStart + 1 && first + 1 < lines.size()
                && index.joinedLength(lines.get(first + 1)) > 2;
    }

    // 换栏和回排只替换未接纳的后缀。即使源行和组尾变化，也不重新合拢已拆的同页链。
    RowGroups reflow(List<Band> replacement) {
        var next = new RowGroups(replacement, index);
        next.splitAfter = splitAfter;
        return next;
    }

    Band splitAfter() { return splitAfter; }

    void accepted(int first, boolean split) {
        splitAfter = split ? lines.get(first) : null;
    }

    enum Policy { TOGETHER, NEXT_WIDER, SEPARATE }

    @FunctionalInterface interface Reflow {
        ParagraphPlan measure(BodyIndex index, ParagraphPlan.Binding source, ParagraphPlan.Space space,
                              float height) throws IOException;
    }

    // 正排和均栏试排都只替换同页链里尚未接纳的部分。换栏续行先接收实际障碍，
    // 后续段的起点未定，只按整栏宽高复量。替换同时作废本组的缓存和表格投影。
    void resize(int start, float width, float height, ParagraphPlan.Space entry, Reflow reflow) throws IOException {
        if (!index.variableSize() && entry == null) return;
        boolean ready = start >= measuredFrom && start < measuredEnd && measuredWidth == width && measuredHeight == height;
        if (ready && entry == null) return;
        int i = start;
        while (i < lines.size()) {
            var row = index.binding(lines.get(i));
            if (row == null) break;
            boolean arriving = i == start && entry != null;
            var target = arriving && row.ordinal() > 0 ? entry : ParagraphPlan.Space.column(width);
            // 换栏时即使净宽高不变，续段的障碍也可能改变。
            if (arriving && !row.fits(target) || row.needsMeasure(width, height)) {
                replace(i, reflow.measure(index, row, target, height));
            } else if (ready && i == start) return;
            int remaining = index.count(row.block()) - row.ordinal();
            if (remaining <= 0) throw new IOException("换栏续排位置无效 段 " + row.block() + " 行 " + row.ordinal()
                    + "/" + index.count(row.block()));
            i += remaining;
            var end = lines.get(i - 1);
            if (!index.variableSize() || !end.keepNext() && index.joinedLength(end) == 0) break;
        }
        measuredFrom = start;
        measuredEnd = i;
        measuredWidth = width;
        measuredHeight = height;
    }

    // 同页关系依照物理整栏判断。均栏时尝试的较小高度只能影响本次是否放得下。
    record Column(int start, boolean fresh, float capacity, Columns columns, Paper paper, int number) {
        float width() { return columns.width(paper, number); }
        float nextWidth() { return columns.width(paper, (number + 1) % columns.count()); }
    }

    boolean continuing(int first) throws IOException {
        return first > 0 && splitAfter != null && splitAfter == lines.get(first - 1) && linked(first - 1);
    }

    // 试排使用自己的已接纳前缀。只有组首发现整栏也放不下时才值得尝试下一宽栏。
    Policy policy(int first, Band previous, Group group, Column column, Reflow reflow) throws IOException {
        if (group.linkedRows() || group.firstNote() != null) return Policy.TOGETHER;
        if (first > 0 && linked(first - 1))
            return previous == lines.get(first - 1) ? Policy.SEPARATE : Policy.TOGETHER;
        if (!group.fits(column.capacity()))
            return fitsWider(first, column, reflow) ? Policy.NEXT_WIDER : Policy.SEPARATE;
        return orphan(first, column.start()) ? Policy.SEPARATE : Policy.TOGETHER;
    }

    // 旧版在空栏优先排能放下的整段。预览和实际换栏都从同一源位置恢复，
    // 不能用新的段落列表重新装行，丢失段间边框、断点和同页链的来源。
    private boolean fitsWider(int first, Column column, Reflow reflow) throws IOException {
        if (!index.variableWidth) return false;
        var at = index.binding(lines.get(first));
        if (at == null || at.ordinal() != 0 || !at.paragraph().style().keepLines()) return false;
        int block = at.block();
        var range = index.range(block);
        if (index.legacy && (column.fresh() || block > range.start()
                && index.blocks.get(block - 1) instanceof Paragraph previous && previous.style().keepNext())) return false;
        float target = column.nextWidth();
        if (target <= column.width()) return false;
        // 整组预览只适用于一串相连的普通段落。表格仍按能否放入首片决定。
        for (int i = block; i < range.end(); i++) {
            if (!(index.blocks.get(i) instanceof Paragraph p)) return false;
            if (!p.style().keepNext()) break;
        }
        var trial = new BodyIndex.Trial(index, lines, first);
        var preview = new RowGroups(trial, trial.index);
        preview.resize(first, target, index.paragraphHeight(column.paper(), column.capacity()), null, reflow);
        return preview.at(first).fits(column.capacity());
    }

    // 只放宽段间连接，保留段内同页和孤行控制。
    private boolean movePart(int first, int columnStart, float room) throws IOException {
        if (first == 0 || !linked(first - 1)) return !orphan(first, columnStart);
        return index.joinedLength(lines.get(first - 1)) > 0 && !fitsPart(first, room);
    }

    // 均栏试排不能靠缩短空栏拆开一个能独立排完的自然段。
    boolean fitsPart(int first, float room) throws IOException {
        for (int i = first; ; i++) {
            Band line = resolve(lines.get(i));
            if (!linked(i) || index.joinedLength(lines.get(i)) > 0) {
                return Group.fitsHeight(line, line.fitHeight(), room);
            }
            room -= line.box().height() + index.gapAfter(lines, i + 1, line.after());
        }
    }

    // 同页组确定后，栏末的断词和孤行制约对试高和正式落栏都有效。
    boolean moveAtBottom(int first, int columnStart, Group group, boolean split, float room) throws IOException {
        if (split && movePart(first, columnStart, room)) return true;
        // 整组沿用本次试排或正式排版已确定的组尾。拆开的行和未连接的行只检查自身。
        var chain = split ? null : group;
        var last = chain == null ? lines.get(first) : chain.last();
        if (!last.lineEnd().moveLine()) return false;
        int next = chain == null ? first + 1 : chain.end();
        if (next >= lines.size()) return false;
        // 连续断词只回退一次，不把后续断词串成同页组。
        if (chain != null) room -= chain.height() - last.fitHeight();
        room -= last.box().height() + index.gapAfter(lines, next, last.after());
        return split ? resolve(lines.get(next)).fitHeight() > room + .01f : !at(next).fits(room);
    }

    private boolean canJoin(int i) {
        return lines.get(i).keepNext() && i + 1 < lines.size() && !lines.get(i + 1).pageBefore()
                && !index.separated(lines.get(i), lines.get(i + 1));
    }

    // 由实际断点决定续行能否随脚注移动。段首两行一同入栏后，不能在第二行重新拆组。
    private boolean keepsNote(int first, Group group) throws IOException {
        if (!index.legacy || group.linkedRows() || group.firstNote() == null) return false;
        var start = index.binding(lines.get(first));
        if (start == null) return false;
        if (start.ordinal() == 0) return start.paragraph().style().keepLines();
        var previous = first == 0 ? null : index.binding(lines.get(first - 1));
        return previous == null || previous.block() != start.block() || !linked(first - 1);
    }

    private boolean linked(int i) throws IOException {
        if (!canJoin(i)) return false;
        // 旧版段尾的实际连接由 prepend 判断，变宽重排也使用相同语义。
        return !index.legacy || index.joinedLength(lines.get(i)) == 0 || at(i).end() > i + 1;
    }

    // 浮图回排可频繁换入新行。只走到本次请求的同页链末尾或已知后缀，
    // 再反向结算脚注与段距。即使整节是一条长链也不递归。
    private Group natural(int first) {
        // 提前落页的浮图不再占用下一段的同页高度。同一节的已落页集合只增不减。
        if (!index.legacy && index.hasSideWrap && placedCount != index.placed.size()) {
            cached = new HashMap<>();
            projected = null;
            placedCount = index.placed.size();
        }
        firstCached = Math.min(firstCached, first);
        int end = first;
        Group tail = cached.get(first);
        while (tail == null) {
            boolean more = canJoin(end);
            end++;
            if (!more) break;
            tail = cached.get(end);
        }
        for (int j = end - 1; j >= first; j--) {
            var line = lines.get(j);
            tail = prepend(j, line, tail);
            cached.put(j, tail);
        }
        return tail;
    }

    private Group prepend(int i, Band line, Group next) {
        // 旧版多行段落由 moveParagraphs 试排。下一段带脚注时仍须为标题和脚注一起留位。
        if (next == null || index.legacy && next.firstNote() == null && index.joinedLength(lines.get(i)) != 0)
            return Group.single(i, line, false);
        Band first = lines.get(i + 1);
        // 前缀只需与合并区内的首片同页。末片与后续行的同页要求由末片另行判断。
        if (first.keepNext() && PdfTables.between(first) != null) next = Group.single(i + 1, first, false);
        float gap = index.gapAfter(lines, i + 1, line.after());
        // 完整同页链用于组首。若后面另有一组相连表行，同步保留本表和紧邻正文的
        // 段内同页部分，交接到下一段时再试其余正文和表格。两种范围共用已量好的行。
        Group local = null;
        if (!index.legacy && next.linkedRows()) {
            if (line.splitter() == null && startsBlock(i + 1))
                local = Group.single(i, line, true);
            else if (next.local() != null) local = join(line, first, gap, next.local(), null);
        }
        return join(line, first, gap, next, local);
    }

    private Group join(Band line, Band first, float gap, Group next, Group local) {
        float tail = index.joinedHeight(line, first, gap, next.height());
        return new Group(line.box().height() + gap + tail, next.last(), next.end(),
                line.box().notes().isEmpty() ? next.firstNote() : line.box(),
                line.splitter() != null || next.linkedRows(), local);
    }

    // 末行可以只放首片，不能把其中尚未入页的引用算入已确定的前缀。
    private List<Note> notesBeforeLast(int start, Group group) throws IOException {
        if (group.firstNote() == null || group.firstNote() == group.last().box()) return List.of();
        var notes = new ArrayList<Note>();
        for (int i = start; i < group.end() - 1; i++) notes.addAll(resolve(lines.get(i)).box().notes());
        return notes;
    }

    // 只有本栏已接纳的相连前缀允许按段或表重新判断。移栏后从当前源位置试完整余组。
    Group entry(int first, int columnStart) throws IOException {
        var group = at(first);
        if (group.local() == null || first <= columnStart || !canJoin(first - 1)) return group;
        return group.local();
    }

    private boolean startsBlock(int first) {
        var line = lines.get(first);
        if (line.splitter() != null) return lines.get(first - 1).splitter() == null;
        var source = index.binding(line);
        return source != null && source.ordinal() == 0;
    }

    // 旧版从标题起只试一次。新版在段首和表首按新位置重验，段内或表内不重新合拢已拆的链。
    boolean insideBlock(int first, Group group) {
        return group.linkedRows() && first > 0 && canJoin(first - 1) && (index.legacy || !startsBlock(first));
    }

    Group at(int i) throws IOException {
        int end = i;
        Group next = null;
        if (cached == null) {
            while (canJoin(end)) end++;
            end++;
        } else {
            var base = natural(i);
            if (space == null || base.bodyEnd() != null) return base;
            if (projected == null) projected = new HashMap<>();
            // 合并区可以提前截断组高，不能把截断的后缀作为下一组的完整缓存。
            while (end < base.end() || canJoin(end - 1)) {
                next = projected.get(end);
                if (next != null) break;
                end++;
            }
        }
        for (int j = end - 1; j >= i; j--) {
            next = prepend(j, resolve(lines.get(j)), next);
            if (cached != null) projected.put(j, next);
        }
        return next;
    }

    interface Preview {
        Footnotes groupNotes(Box first) throws IOException;
        FloatingTables groupTables(BodyIndex body, List<Band> source, int committed);
    }

    sealed interface Decision {}
    record Move(Break advance, List<FloatingPicture> pictures) implements Decision {
        static final Move COLUMN = new Move(Break.COLUMN, List.of());
        static final Move PAGE = new Move(Break.PAGE, List.of());
    }
    // 唯一允许把节尾标记并到前一行的结果。脚注冲突和同页要求不属于容量不足。
    enum Overflow implements Decision { NO_ROOM }
    record Accepted(Band line, Cut cut, RowNotes.Offer offer, boolean separate,
                    Group remaining, PageFootnotes.BodyEnd through) implements Decision {}

    // 只对当前源位置、窗口及注区有效。合并格的接缝与整组试放可能询问同一组末行
    // 能否连同脚注放下。两处共用一次实际试切，重排行、换栏或撤回均丢弃本次结果。
    final class Trial {
        private final int first;
        private final Band line;
        private final Column column;
        private final Position position;
        private final RowNotes.Selection selected;
        private final float room, available;
        private Group chain;
        private RowNotes.GroupFit noteFit;
        private PageFootnotes.BodyEnd through;

        Trial(int first, Band line, Column column, Position position, RowNotes.Budget budget) {
            this.first = first;
            this.line = line;
            this.column = column;
            this.position = position;
            selected = budget.selection();
            room = budget.room();
            available = budget.available();
        }

        private Group group() throws IOException {
            if (chain == null) chain = entry(first, column.start());
            return chain;
        }

        private RowNotes.GroupFit withNotes() throws IOException {
            if (noteFit == null) {
                var group = group();
                noteFit = selected.notes().project(group, notesBeforeLast(first, group), available,
                        offer -> room(first, group, position, offer.room(available)));
            }
            return noteFit;
        }

        // 同页链在空栏仍然放不下时，只在这条链内放宽衔接，不遗下单独的重复表头。
        private RowNotes.Fragment between(boolean fullColumn) throws IOException {
            if (line.splitter() == null) return null;
            var seam = PdfTables.between(line);
            if (seam == null) {
                if (line.fitHeight() <= room + .01f || !fullColumn
                        && (column.start() >= first || at(column.start()).end() <= first)) return null;
                seam = PdfTables.between(line, room, PdfTables.SplitPolicy.RELAX_KEEP);
                if (seam == null) return null;
            } else if (!seam.required() && (!line.keepNext() || line.fitHeight() > room + .01f || withNotes().fits())) {
                return null;
            }
            if (seam.top() + seam.reserve() > room + .01f) return null;
            return selected.notes().fragment(seam.cut(), line, selected.offer());
        }

        private Move keep(Group group, Preview page) throws IOException {
            boolean protect = keepsNote(first, group);
            if (!line.keepNext() && !protect || insideBlock(first, group)) return null;
            var notes = selected.notes();
            float capacity = column.capacity() - (line.repeat() == null ? 0 : line.repeat().height());
            if (!index.legacy && group.includesTable() && group.firstNote() != null) {
                var trial = withNotes();
                if (trial.fits()) return null;
                // 首行与标题在新栏也放不下时，仍可就地放宽段间连接。跨行链保留表头保护。
                return group.linkedRows() || notes.fitsFresh(group, trial, capacity) ? Move.COLUMN : null;
            }
            // 正文或旧版的整注策略。标题后的引用可能是本组第一个脚注。
            var area = notes.area();
            var plan = selected.offer().plan();
            if (plan == Footnotes.NONE && group.firstNote() != null) plan = page.groupNotes(group.firstNote());
            var advance = notes.groupAdvance(plan, group.bodyEnd() != null);
            if (advance == Break.PAGE) return Move.PAGE;
            if (advance == Break.COLUMN) return Move.COLUMN;
            // 锚点归原稿行，投影过的行框只提供本栏净高和脚注。
            var anchor = index.tables.get(lines.get(group.end() - 1));
            if (anchor != null && !anchor.previous() && page.groupTables(index, lines, first)
                    .movesWithPrefix(anchor.block(), group, available, column.capacity(), area, plan)) return Move.COLUMN;
            float space = available - notes.reserve(area.bodyMinimum(plan, protect), group.last());
            if (group.fits(room(first, group, position, space))) {
                through = bodyEnd(group, area, plan);
                return null;
            }
            if (group.linkedRows()) return Move.COLUMN;
            // 整个新栏也无法同时放下时就地放宽，避免连续拆散已经同页的前几行。
            if (plan != Footnotes.NONE) capacity -= area.completeHeight(plan);
            return group.fits(capacity) ? Move.COLUMN : null;
        }

        private PageFootnotes.BodyEnd bodyEnd(Group group, PageFootnotes area, Footnotes plan) {
            if (group.end() == first + 1 || group.bodyEnd() == null
                    || !area.holdsBody() && !area.mayCarry(plan)) return null;
            var tail = index.binding(group.bodyEnd());
            if (tail == null) return null;
            var source = index.binding(lines.get(first));
            float committed = source != null && source.block() != tail.block() ? area.groupMinimum(plan) : 0;
            return new PageFootnotes.BodyEnd(tail.sourceEnd(index.count(tail.block())), committed);
        }

        Decision decide(float height, boolean fullColumn, Reflow reflow, WrapNext wrap, Preview page) throws IOException {
            var boundary = between(fullColumn);
            if (boundary != null) return fragment(boundary);
            var notes = selected.notes();
            var offer = selected.offer();
            boolean keep = line.keepNext();
            var group = keep || line.splitter() == null && notes.area().mayCarry(offer.plan()) ? group() : null;
            var policy = keep ? policy(first, splitAfter, group, column, reflow) : Policy.TOGETHER;
            if (policy == Policy.NEXT_WIDER) return Move.COLUMN;
            boolean separate = policy == Policy.SEPARATE;
            if (!column.fresh()) {
                if (moveAtBottom(first, column.start(), group, separate, room)) return Move.COLUMN;
                if (!separate) {
                    var next = moveParagraphs(first, available, column.capacity(), notes, offer, position.top(), wrap);
                    if (next == null && group != null) next = keep(group, page);
                    if (next != null) return next;
                }
            }
            if (offer.conflict() || nearestLayoutUnit(height) > nearestLayoutUnit(room)) {
                var choice = selected.split(line, room, fullColumn);
                if (choice != null) return fragment(choice);
                if (offer.conflict()) return Move.PAGE;
                if (!fullColumn) return Overflow.NO_ROOM;
            }
            var remaining = keep && group.end() > first + 1 ? group : null;
            return new Accepted(line, null, offer, separate, remaining, through);
        }

        private Accepted fragment(RowNotes.Fragment choice) {
            return new Accepted(choice.cut().first(), choice.cut(), choice.offer(), false, null, through);
        }
    }

    record Projection(Group group, List<FloatingPicture> pictures) {}

    @FunctionalInterface interface WrapNext {
        Projection measure(BodyIndex.Trial trial, int first, float at, float prior, float gap) throws IOException;
    }

    // 旧版先把段落排到当前页。能排完、但下一段连开头都放不下时，回退整段及此前相连的标题。
    // 当前段本身放不下时仍按孤行控制正常拆段，不能一律把多行段落当作不可拆分的块。
    boolean moveParagraphs(int first, float room, float capacity) throws IOException {
        return moveParagraphs(first, room, capacity, null, null, 0, null) != null;
    }

    private Move moveParagraphs(int first, float room, float capacity, RowNotes notes, RowNotes.Offer offer,
                                float top, WrapNext wrap) throws IOException {
        if (!index.legacy || first > 0 && index.joinedLength(lines.get(first - 1)) > 0 && !lines.get(first).pageBefore()) return null;
        float used = 0;
        float lineMinimum = 0, jointMinimum = 0;
        int start = first;
        while (start < lines.size()) {
            int count = index.keptLength(lines.get(start));
            if (count == 0) return null;
            int end = start + count;
            if (end >= lines.size() || lines.get(end).pageBefore()) return null;
            float gap = 0;
            for (int i = start; i < end; i++) {
                var line = lines.get(i);
                // 标题自身能否排完按普通行的脚注预留判断。要再接下一段或表格首片时，
                // 已有注也不能把前缀的新注首组推给下栏。均栏试排已整体扣除注区。
                if (notes != null && jointMinimum == 0 && !line.box().notes().isEmpty()) {
                    var plan = (i == first ? offer : notes.whole(line)).plan();
                    jointMinimum = notes.area().groupMinimum(plan);
                    // 引用前已有可用段内断点时，续行和新注首组一起移动。
                    // 段首同页组仍允许新注续排，接下段时才要求一起放下。
                    lineMinimum = i > start && at(start).end() <= i ? jointMinimum : plan.minimum();
                }
                float space = lineMinimum > 0 ? room - notes.reserve(lineMinimum, line) : room;
                if (line.pageAfter() || used + line.fitHeight() > space + .01f) return null;
                gap = index.gapAfter(lines, i + 1, line.after());
                used += line.box().height() + gap;
            }
            var next = at(end);
            if (!next.fitsAfter(used, room, notes, jointMinimum)) {
                return index.joinedLength(lines.get(end - 1)) > 0 || next.fits(capacity - used) ? Move.COLUMN : null;
            }
            // 原行能接上标题，后段自身的侧绕仍可能增加行数。未接纳时只保留本栏已经定位的图，
            // 接纳标题时由后段按实际起点重新提交，试排不提前登记正文、引用或避让。
            if (wrap != null && next.bodyEnd() != null && index.joinedLength(lines.get(end - 1)) > 0) {
                var projected = following(wrap, end, top + used - gap, gap);
                if (projected != null && !projected.group().fitsAfter(used, room, notes, jointMinimum))
                    return new Move(Break.COLUMN, projected.pictures());
            }
            start = end;
        }
        return null;
    }

    private Projection following(WrapNext wrap, int end, float at, float gap) throws IOException {
        var block = index.wrapStart(lines.get(end));
        if (block == null || !index.pending(block) || index.ahead.containsKey(block)) return null;
        float prior = lines.get(end - 1).after();
        return wrap.measure(new BodyIndex.Trial(index, lines, end), end, at, prior, gap);
    }
}

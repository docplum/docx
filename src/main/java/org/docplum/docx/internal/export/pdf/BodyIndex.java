package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.layout.table.TableGrid;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.PageUnits;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.drawing.Anchor.DrawingOrder;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.docplum.docx.internal.layout.floating.AnchorPosition.followsText;

/** 单节的行与来源段落、表格和浮动锚点的对应关系。重排只替换未落页的行。 */
final class BodyIndex implements Band.Target {
    boolean carriesSectionBreak(int block) { return block == sectionBreak; }

    // 无环绕的段落锚定文字框沿用避让之前的段首。字符或行锚点随文字移动。
    boolean usesParagraphOrigin(int block) {
        if (!(blocks.get(block) instanceof Paragraph p)) return false;
        for (var item : p.inlines()) {
            if (!(item instanceof DrawingRun run && run.drawing() instanceof Shape shape) || shape.text() == null)
                continue;
            var anchor = shape.anchor();
            if (anchor != null && anchor.wrap() == null && anchor.y().relative().equals("paragraph")
                    && !anchor.x().relative().equals("character")) return true;
        }
        return false;
    }

    static boolean marginPicture(Inline item, boolean header, boolean pageFooter) {
        if (!(item instanceof DrawingRun run)) return false;
        var a = run.drawing().anchor();
        if (a == null || a.wrap() == null || a.x().relative().equals("character")) return false;
        if (run.drawing().sideWrap()) return !a.y().relative().equals("line");
        // 新版上下环绕图也能推开它所锚定的页脚段落。先按绕排量扩展页脚，再反推绘图原点。
        return header || pageFooter && (a.y().relative().equals("page")
                || !a.order().vml() && a.y().relative().equals("paragraph"));
    }

    static boolean marginFrame(Block block) {
        var frame = block instanceof Paragraph p ? p.style().frame() : block.positionedFrame();
        if (frame == null || frame.wrap() == null) return false;
        return block instanceof Table t ? !t.legacy() && !frame.followsText() : ((Paragraph) block).style().punctuation().modern();
    }

    static boolean hasMarginWrap(List<Block> blocks, boolean header, boolean pageFooter) {
        boolean aligned = false, text = false;
        for (var block : blocks) {
            if (block instanceof Table t && t.position() != null) return true;
            if (marginFrame(block)) {
                if (block.positionedFrame() != null) return true;
                aligned = true;
            } else if (block instanceof Paragraph p && !p.style().floatingFrame()) {
                if (p.inlines().stream().anyMatch(item -> marginPicture(item, header, pageFooter))) return true;
                text |= !p.anchorsOnly();
            }
        }
        // 自动宽度的对齐框只在同层有绕排文字时才需要量出边界。
        return aligned && text;
    }

    // 前段未能随表整体落页时保存段首行的身份。下页只在这一段仍未排完时才可回绕续行。
    record TableAt(int block, boolean previous, Band deferredStart, int from, int reference) {
        TableAt(int block, boolean previous) {
            this(block, previous, null, 0, -1);
        }

        TableAt detached(Band first) { return new TableAt(block, false, first, from, reference); }
        int remaining(BodyIndex index) { return index.count(block) - from; }
    }
    record TableTail(int start, Band last, int text, Band stop, Table table, List<Table> between) {
        boolean starts(ParagraphPlan.Binding at) {
            return at != null && at.block() == text && at.ordinal() == 0;
        }
    }
    record Ahead(int block, float distance, FramedParagraphs frame, boolean fixed, String throughNote) {}

    final Map<Integer, Ahead> ahead = new HashMap<>();
    record RowAhead(float distance, FramedParagraphs frame) {}
    private final Map<Band, RowAhead> aheadRows;
    final Set<DrawingOrder> placed;
    // 初排只登记不随自动断行改变的归属。换栏后使用新行的绑定，不保留初排的坐标或行号。
    private final Set<DrawingOrder> afterBreak;
    final Map<Band, TableAt> tables = new IdentityHashMap<>();
    TableTail tail;
    private final Map<Integer, Integer> acrossTables;
    final Map<Band, PdfTables.RowExtent> rowExtents;
    // 按源段记录，换栏后首行身份会变。只有浮表末片能使原本不参与侧绕的后段进入绕排行列。
    private final BitSet wrapBlocks = new BitSet();
    private final int[] counts;
    private final Trial trial;
    // 列线和行内容是同一次测量的结果。换栏只改变定位原点，不另按较宽栏扩表。
    final TableGrid[] grids;
    private Map<Band, Integer> starts;
    private final int sectionBreak;
    final boolean legacy, hasSideWrap, sectionWrap, trailingMark, suppressBeforeAfterBreak;
    final boolean variableWidth, multipleColumns;
    private boolean usesHeight;
    boolean variableSize() { return variableWidth || usesHeight; }
    private final Map<Band, ParagraphPlan.Binding> source = new IdentityHashMap<>();
    final List<Block> blocks;
    // 栏内流排的序号连续。段距、连续边框和书签仍以各自的原稿为界，不能串到前一条注。
    record Range(List<Block> blocks, int start, String bookmark) {
        int end() { return start + blocks.size(); }
    }
    private final Range body;
    private final List<Range> notes;
    Range range(int block) { return notes.isEmpty() ? body : notes.get(block); }

    boolean startsNote(Band line) {
        if (notes.isEmpty()) return false;
        var at = binding(line);
        return at != null && at.ordinal() == 0 && at.block() == range(at.block()).start();
    }

    String bookmark(Integer block) {
        if (block == null || notes.isEmpty()) return null;
        var range = range(block);
        return range.start() == block ? range.bookmark() : null;
    }
    final float height, tableWidth, bottomMargin, imageMargin, previousAfter;
    final Paper singleColumn;

    // 初排以节的起始页为准。改变页眉或页脚后，行内图和表行按目标页完整净高重算。
    // 均栏试高、已排正文和脚注只影响当前余量，不能反过来压缩图像。尾注保留分隔区。
    float paragraphHeight(Paper paper, float capacity) {
        return notes.isEmpty() ? paper.textHeight(capacity) : Math.min(capacity, height);
    }

    // 新版将与下段同页的标题和下一段的浮图一起分页。正偏移按 fitOffset 能收短到的下限估算。
    float joinedHeight(Band line, Band first, float gap, float height) {
        if (legacy || !hasSideWrap || joinedLength(line) == 0) return height;
        Integer block = wrapStart(first);
        if (block == null || !pending(block)) return height;
        for (var item : ((Paragraph) blocks.get(block)).inlines()) {
            if (!(item instanceof DrawingRun run) || !run.drawing().sideWrap()) continue;
            var d = run.drawing();
            var site = binding(first).sides().find(d);
            if (site != null && site.line() > 0) continue;
            var y = d.anchor().y();
            if (!followsText(d) || !y.align().isEmpty()) continue;
            // 段落原点在段后距之下，行原点还要考虑下一段较大的段前距。
            float top = y.offset() + (y.relative().equals("paragraph") ? line.after() - gap : 0);
            height = Math.max(height, Math.min(top, first.box().height() + first.after()) + d.height() + d.turnInset());
        }
        return height;
    }

    // 均栏试排会重新绑定行与脚注。未实收的表仍须先由正式行分页决定分片。
    boolean tablesPlaced(PageExclusions page) {
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i) instanceof Table table && !page.placed(table, count(i))) return false;
        }
        return true;
    }

    int count(int block) {
        if (trial == null) return counts[block];
        var n = trial.counts.get(block);
        return n != null ? n : trial.parent.count(block);
    }

    ParagraphPlan.Binding binding(Band line) {
        // null 在候选中表示旧行已撤销，不得再从上一次试排取得它的断点。
        if (trial != null && !source.containsKey(line)) return trial.parent.binding(line);
        return source.get(line);
    }

    // 浮表预放后会退出行流。按原稿记录表两侧的段落，换栏试排与实排共享这份关系。
    private Map<Integer, Integer> tableBoundaries() {
        if (singleColumn == null || rowExtents == null) return Map.of();
        var edges = new HashMap<Integer, Integer>();
        int prior = -1;
        for (int i = 0; i < blocks.size(); i++) {
            var block = blocks.get(i);
            if (block instanceof Table t && t.position() != null && !t.position().textAligned()) continue;
            if (prior >= 0 && prior + 1 < i && block instanceof Paragraph && range(prior) == range(i))
                edges.put(i, prior);
            prior = block instanceof Paragraph ? i : -1;
        }
        return Map.copyOf(edges);
    }

    boolean separated(Band left, Band right) {
        if (acrossTables.isEmpty()) return false;
        var next = binding(right);
        if (next == null || next.ordinal() != 0) return false;
        var prior = binding(left);
        return prior != null && separated(prior.block(), next.block());
    }

    boolean separated(int prior, int next) {
        return prior >= 0 && prior == acrossTables.getOrDefault(next, -1);
    }

    float entryGap(List<Band> lines, int i, Band line, float after, float room) {
        boolean acrossTable = i > 0 && after > 0 && line.before() > 0 && separated(lines.get(i - 1), lines.get(i));
        return line.entryGap(after, room, acrossTable);
    }

    float gapAfter(List<Band> lines, int i, float after) {
        return entryGap(lines, i, lines.get(i), after, Float.POSITIVE_INFINITY);
    }

    boolean pending(int block) {
        for (var item : ((Paragraph) blocks.get(block)).inlines()) {
            if (item instanceof DrawingRun r && pending(r.drawing())) return true;
        }
        return false;
    }

    boolean pending(Drawing drawing) {
        return drawing.sideWrap() && !placed.contains(drawing.anchor().order());
    }

    // 侧绕图由来源行提交。即使断点行没有墨迹，后面的锚点仍可能使用本栏的段首原点。
    boolean bareBreak(Band line) {
        if (line.box() != PdfLayout.Box.EMPTY) return false;
        var at = binding(line);
        if (at != null) for (var site : at.sides().sites()) {
            if (site.line() >= at.ordinal() && !placed.contains(site.source())) return false;
        }
        return true;
    }

    boolean deferred(Band line, Paragraph source) {
        if (source == null) return false;
        var at = binding(line);
        return at != null && blocks.get(at.block()) == source && at.sides().starts(at.ordinal());
    }

    Integer sideStart(ParagraphPlan.Binding at, boolean occupied, boolean entered) {
        if (at == null || at.ordinal() == 0) return wrapStart(at, occupied);
        for (var site : at.sides().sites()) {
            if ((site.group() == at.ordinal() || entered && site.group() > at.ordinal())
                    && !placed.contains(site.source())) return at.block();
        }
        return null;
    }

    // 独占一节的空分节符仍占一行，但没有正文需要绕开页眉中的环绕图。
    boolean wrapsMargins(ParagraphPlan.Binding source) {
        return !trailingMark || blocks.size() != 1 || source == null || !source.paragraph().anchorsOnly();
    }

    Integer wrapStart(Band line) {
        return wrapStart(binding(line), false);
    }

    // 静态索引只覆盖源节。跨栏或连续分节时，先前已落位的纸面对象也可能占据新栏。
    Integer wrapStart(ParagraphPlan.Binding at, boolean occupied) {
        return at != null && at.ordinal() == 0 && (occupied || hasSideWrap || wrapBlocks.get(at.block()))
                ? at.block() : null;
    }

    int keptLength(Band first) {
        var at = binding(first);
        return legacy && at != null && at.ordinal() == 0 && at.paragraph().style().keepNext() ? count(at.block()) : 0;
    }

    // 同页关系属于源段。只有段尾可连接下一段，已排在浮表旁的行不再参与段内孤行判断。
    int joinedLength(Band last) {
        var at = binding(last);
        if (at == null || at.ordinal() + 1 != count(at.block()) || !at.paragraph().style().keepNext()
                || last.pageAfter() || at.block() + 1 >= blocks.size()
                || range(at.block()) != range(at.block() + 1)
                || !(blocks.get(at.block() + 1) instanceof Paragraph next) || next.style().floatingFrame()) return 0;
        return count(at.block()) - at.absorbed();
    }

    void trackStarts() { starts = new IdentityHashMap<>(); }
    Integer startOf(Band line) { return starts == null ? null : starts.get(line); }

    void record(int block, Band first, int count) {
        if (trial == null) counts[block] = count;
        else trial.counts.put(block, count);
        if (starts != null && first != null) starts.put(first, block);
    }

    void record(ParagraphPlan plan) {
        for (var site : plan.sides().sites()) if (!site.atStart()) afterBreak.add(site.source());
        if (!Lists.first(plan.bands()).box().wraps().isEmpty()) wrapBlocks.set(plan.block());
        publish(plan, 0, true);
    }

    // 普通段、换栏后缀、浮表旁剩余文字共用一次登记。已接纳段首的后缀不再登记页码。
    private void publish(ParagraphPlan plan, int absorbed, boolean pendingStart) {
        // 只根据实际采用的文字、公式、控件和图形度量登记，试排副本不回写正式索引。
        usesHeight |= plan.usesHeight();
        var lines = plan.bands();
        var first = pendingStart ? lines.get(Band.firstContent(lines, 0)) : null;
        record(plan.block(), first, plan.count());
        for (int j = Math.max(0, absorbed - plan.first()); j < lines.size(); j++) {
            source.put(lines.get(j), plan.binding(j, absorbed));
        }
    }

    private boolean discard(List<Band> lines, int from, int end) {
        boolean pending = false;
        for (int j = from; j < end; j++) {
            var old = lines.get(j);
            if (trial == null) source.remove(old);
            else source.put(old, null);
            tables.remove(old);
            if (starts != null && starts.remove(old) != null) pending = true;
        }
        return pending;
    }

    void detach(Band prior, FloatingTables.Detached move) {
        var anchor = tables.remove(prior);
        tables.put(move.firstRow(), anchor.detached(prior));
    }

    void accept(FloatingTables.Split split, List<Band> lines) {
        var table = split.table();
        int first = table.first(), end = first + table.count();
        tables.remove(lines.get(first));
        rows(lines, first, end, split.ordinary(), first + split.fragment().shiftedRows(), split.first());
        if (split.wrapTail()) wrapTail(lines, first, end, table.frame().block());
    }

    private void rows(List<Band> lines, int first, int end, PdfTables.RowExtent row, int shifted,
                      PdfTables.RowExtent head) {
        for (int i = first; i < end; i++)
            rowExtents.put(lines.get(i), (i < shifted ? head : row).atGroup(row.start().row() + i - first));
    }

    void accept(FloatingTables.Combined box, List<Band> lines, int[] locations, int pageNumber) {
        discard(box.source(), box.from(), box.end());
        int first = box.fromBlock();
        for (var footprint : box.footprints()) {
            var table = footprint.candidate();
            int until = table.from() + table.count();
            int block = table.frame().block();
            switch (footprint.continuation()) {
                case DONE -> {}
                case ANCHOR -> tables.put(box.source().get(box.end()), new TableAt(block, false, null, until, table.frame().reference()));
                case ROWS -> {
                    int start = box.from() + 1;
                    int end = start + count(block) - until;
                    var row = table.extent(until);
                    rows(lines, start, end, row, start, row);
                    if (!table.full()) wrapTail(lines, start, end, block);
                }
            }
            if (table.from() > 0) first = block + 1;
        }
        if (locations != null) java.util.Arrays.fill(locations, first, box.untilBlock(), pageNumber);
        acceptParagraphs(box, locations);
    }

    private void acceptParagraphs(FloatingTables.Combined box, int[] locations) {
        for (var item : box.paragraphs()) {
            boolean pending = item.used() <= Band.firstContent(item.plan().bands(), 0);
            if (pending && locations != null) locations[item.plan().block()] = 0;
            publish(item.plan(), item.used(), pending);
        }
    }

    PdfTables.RowExtent row(Band source) { return rowExtents == null ? null : rowExtents.get(source); }

    float belowTableHeight(Band band) {
        // 旧版按整行和段后距避让。新版可用掉末行下方的留白，但所需高度按整缇向上取整。
        if (legacy) return band.box().height() + band.after();
        return PageUnits.twipsUp(band.fitHeight());
    }

    // 同一组节可能共页。后节有固定框或侧绕图时保留前节表行横界，不预设同页，也不改变前节正文环绕。
    static int lastRowObstacle(List<Section> sections, int from, int end) {
        for (int i = end - 1; i > from; i--) {
            for (var block : sections.get(i).body()) {
                if (block instanceof Paragraph p && p.sideWrap()) return i;
                var frame = block.positionedFrame();
                if (frame != null && frame.wrap() != null && !frame.followsText()) return i;
            }
        }
        return from;
    }

    BodyIndex(Section section, boolean marginWrap, float height, Section.Columns initial, Paper paper,
              boolean laterObstacle, boolean continuousEnd) {
        this(section, marginWrap, height, initial, paper, laterObstacle, continuousEnd, List.of());
    }

    // 尾注使用独立的原稿索引。重排注段不覆盖正文的段首、页码、图形或已接纳的来源。
    static BodyIndex endnotes(Section section, List<Note> notes, float height, Section.Columns initial, Paper paper) {
        var blocks = new ArrayList<Block>();
        var ranges = new ArrayList<Range>();
        for (var note : notes) {
            var range = new Range(note.body(), blocks.size(), note.key());
            blocks.addAll(note.body());
            for (int i = 0; i < note.body().size(); i++) ranges.add(range);
        }
        var result = new BodyIndex(section.withBody(List.copyOf(blocks)), false, height, initial, paper, false, false, List.copyOf(ranges));
        result.trackStarts();
        return result;
    }

    private BodyIndex(Section section, boolean marginWrap, float height, Section.Columns initial, Paper paper,
                      boolean laterObstacle, boolean continuousEnd, List<Range> notes) {
        trial = null;
        aheadRows = new IdentityHashMap<>();
        placed = Collections.newSetFromMap(new IdentityHashMap<>());
        afterBreak = Collections.newSetFromMap(new IdentityHashMap<>());
        this.height = height;
        this.notes = notes;
        trailingMark = notes.isEmpty() && section.trailingMark();
        previousAfter = notes.isEmpty() ? section.previousAfter() : 0;
        blocks = section.body();
        sectionBreak = continuousEnd && section.endMark() == Section.EndMark.ATTACHED ? blocks.size() - 1 : -1;
        body = new Range(blocks, 0, null);
        tableWidth = Math.min(initial.narrowest(paper), section.columns().narrowest(section.paper()));
        bottomMargin = section.paper().bottom();
        singleColumn = section.columns().count() == 1 ? section.paper() : null;
        multipleColumns = singleColumn == null || initial.count() > 1;
        // 连续分节的起始栏和后续页必须一起比较，只有实际行宽改变才需要跨栏重新断行。
        variableWidth = !section.columns().uniformWidth() || !initial.uniformWidth()
                || initial.width(paper, 0) != section.columns().width(section.paper(), 0);
        // 原稿自带的侧绕源独立于本页的临时投影，回排不改变原稿属性。
        sectionWrap = section.headers().values().stream().anyMatch(h -> hasMarginWrap(h, true, false))
                || section.footers().values().stream().anyMatch(f -> hasMarginWrap(f, false, !section.legacy()))
                || section.body().stream().anyMatch(b -> b instanceof Paragraph p && p.sideWrap()
                || b.positionedFrame() != null && b.positionedFrame().wrap() != null
                || section.columns().count() == 1 && b instanceof Table table && table.position() != null
                && (!table.position().y().relative().equals("text") || table.position().overlapsPrevious()));
        hasSideWrap = marginWrap || sectionWrap;
        // 只有所有可能使用的页脚均为空时，才能在断行前确认下页边距没有文字、锚点或装饰。
        imageMargin = singleColumn != null && !hasSideWrap && section.footers().values().stream()
                .flatMap(List::stream).allMatch(b -> b instanceof Paragraph p && p.emptyMark())
                ? Math.max(0, bottomMargin) : 0;
        // 不等宽栏即使没有浮图也要保留首片的对齐基准。
        rowExtents = hasSideWrap || blocks.stream().anyMatch(b -> b instanceof Table t
                && (laterObstacle || variableWidth || t.position() != null))
                ? new IdentityHashMap<>() : null;
        counts = new int[section.body().size()];
        grids = new TableGrid[counts.length];
        legacy = section.legacy();
        suppressBeforeAfterBreak = section.suppressBeforeAfterBreak();
        acrossTables = tableBoundaries();
    }

    // 候选只在当前试排中有效。保留完整行号供孤行和前一行同页约束查询，
    // 仅保存试排实际改动的区间。查下一宽栏时可以继续从当前候选派生。
    static final class Trial extends AbstractList<Band> {
        private final BodyIndex parent;
        private final List<Band> original;
        private final int start;
        private int tail;
        private final List<Band> changed = new ArrayList<>();
        private final Map<Integer, Integer> counts = new HashMap<>();
        final BodyIndex index;

        Trial(BodyIndex parent, List<Band> lines, int start) {
            this.parent = parent;
            original = lines;
            this.start = tail = start;
            index = new BodyIndex(this);
        }

        // 合并框试高也要从侧文的实收断点换栏。只登记候选余文，表片与页码仍由正式落页接纳。
        Trial(BodyIndex parent, FloatingTables.Combined box) {
            this(parent, box.preview(), box.from());
            index.acceptParagraphs(box, null);
        }

        @Override public int size() { return start + changed.size() + original.size() - tail; }

        @Override public Band get(int i) {
            if (i < start) return original.get(i);
            int at = i - start;
            return at < changed.size() ? changed.get(at) : original.get(tail + at - changed.size());
        }

        // 原始前缀 [0, start)、已改区间和原始后缀 [tail, size) 拼成当前行序。
        private void replace(int from, int end, List<Band> rows) {
            int limit = start + changed.size();
            if (from > limit) {
                int next = tail + from - limit;
                changed.addAll(original.subList(tail, next));
                tail = next;
                limit = from;
            }
            int until = Math.min(limit, end);
            changed.subList(from - start, until - start).clear();
            tail += end - until;
            changed.addAll(from - start, rows);
            modCount++;
        }
    }

    private BodyIndex(Trial trial) {
        this.trial = trial;
        var source = trial.parent;
        body = source.body;
        notes = source.notes;
        sectionBreak = source.sectionBreak;
        trailingMark = source.trailingMark;
        blocks = source.blocks;
        height = source.height;
        tableWidth = source.tableWidth;
        bottomMargin = source.bottomMargin;
        imageMargin = source.imageMargin;
        previousAfter = source.previousAfter;
        singleColumn = source.singleColumn;
        multipleColumns = source.multipleColumns;
        legacy = source.legacy;
        suppressBeforeAfterBreak = source.suppressBeforeAfterBreak;
        acrossTables = source.acrossTables;
        hasSideWrap = source.hasSideWrap;
        sectionWrap = source.sectionWrap;
        // 表格网格先按节的最窄栏解析。不等宽栏仅替换正文段，现有行的固有列宽只读共享。
        rowExtents = source.rowExtents;
        aheadRows = source.aheadRows;
        counts = null;
        grids = source.grids;
        variableWidth = source.variableWidth;
        usesHeight = source.usesHeight;
        wrapBlocks.or(source.wrapBlocks);
        placed = Collections.unmodifiableSet(source.placed);
        afterBreak = Collections.unmodifiableSet(source.afterBreak);
    }

    // 这里只登记最早可能受影响的段。落在哪一栏、是否回绕以及向前占多少空间，须等目标栏已知。
    void registerTable(int block, Table table, List<Band> rows, List<Band> before, boolean ownAnchor) {
        Band own = Lists.first(rows);
        var pos = table.position();
        var source = range(block);
        boolean earlier = pos.overlapsPrevious() || pos.textOffset() && block + 1 < source.end()
                && blocks.get(block + 1) instanceof Table next && next.position() != null
                && next.position().textOffset() && next.position().overlapsPrevious();
        boolean column = multipleColumns && FloatingTables.columnAnchor(table);
        if (!ownAnchor && (earlier || column) && block > source.start() && count(block - 1) > 0
                && blocks.get(block - 1) instanceof Paragraph p && !p.style().floatingFrame()
                && !p.sideWrap() && !Lists.last(before).pageAfter()) {
            int first = before.size() - count(block - 1);
            var anchor = before.get(first);
            // 空段没有可绕排的文字。整表位于锚点上方时，保留自己的分页位置。
            boolean blank = p.marker().isEmpty() && p.inlines().isEmpty();
            boolean lookBack = earlier && !(blank && pos.textAnchorOffset() + PdfLayout.stack(rows).height() <= 0);
            if (!lookBack && column && !blank) {
                lookBack = before.subList(first, before.size()).stream()
                        .allMatch(b -> !b.pageAfter() && b.box().notes().isEmpty() && b.box().wraps().isEmpty());
            }
            if (lookBack && tables.putIfAbsent(anchor, new TableAt(block, true)) == null) return;
        }
        tables.put(own, new TableAt(block, false));
    }

    // 末片旁只容纳同一原稿的后续正文。相邻固定浮表是否占用正文高度，等它实际落位后判断。
    private void wrapTail(List<Band> lines, int first, int next, int block) {
        int text = block + 1;
        Band last = lines.get(next - 1);
        var between = new ArrayList<Table>();
        while (text < range(block).end() && blocks.get(text) instanceof Table t && t.position() != null
                && !t.position().y().relative().equals("text") && t.position().y().align().isEmpty()) {
            between.add(t);
            next += count(text);
            text++;
        }
        int stop = next;
        for (int j = text; j < range(block).end() && stop < lines.size(); j++) {
            if (!(blocks.get(j) instanceof Paragraph p) || p.style().floatingFrame()
                    || p.style().pageBefore() || tables.containsKey(lines.get(stop))) break;
            if (count(j) > 0) wrapBlocks.set(j);
            stop += count(j);
        }
        if (stop > next) {
            tail = new TableTail(first, last, text, stop < lines.size() ? lines.get(stop) : null,
                    (Table) blocks.get(block), List.copyOf(between));
        }
    }

    // 固定图在实排前参与避让。旧版单栏遇到前段的非位图形状，保留原有的独立定位顺序。
    boolean fixedPictures(Paragraph p) {
        return fixedPictures(p, false);
    }

    boolean previewable(Drawing drawing) {
        return pending(drawing) && !afterBreak.contains(drawing.anchor().order());
    }

    private boolean fixedPictures(Paragraph p, boolean acrossAnchor) {
        boolean found = false;
        for (var item : p.inlines()) {
            if (!(item instanceof DrawingRun run) || !previewable(run.drawing())) continue;
            found = true;
            if (acrossAnchor && legacy && singleColumn != null && !(run.drawing() instanceof Picture)) return false;
            String rel = run.drawing().anchor().y().relative();
            if (!rel.equals("page") && !rel.equals("margin") && !rel.equals("topMargin")) return false;
        }
        return found;
    }

    void lookBack(int block, Paragraph source, List<Band> lines) {
        if (fixedPictures(source)) {
            lookBack(block, lines, height, null, true);
            return;
        }
        lookBack(block, lines, backReach(source), null, false);
    }

    // 负偏移和上方的环绕距离可能覆盖前几段。行锚前有文字时，得先排出它实际所在的行。
    // 与前段有图、需等其避让后才能定位的情形共用同一判定。
    float backReach(Paragraph source) {
        float reach = 0;
        boolean initial = true;
        for (var item : source.inlines()) {
            if (!(item instanceof DrawingRun run) || !previewable(run.drawing())) {
                initial = false;
                continue;
            }
            var d = run.drawing();
            var a = d.anchor();
            if (!a.y().align().isEmpty() || !(a.y().relative().equals("paragraph")
                    || initial && a.y().relative().equals("line"))) return 0;
            // 旧版越过纸底的图会上移。最大的回排距离是图高扣掉下页边距。
            float offset = legacy ? Math.min(a.y().offset(), bottomMargin - d.height()) : a.y().offset();
            reach = Math.max(reach, a.wrap().top() + d.wrapInsets().top() - offset);
        }
        return reach;
    }

    RowAhead rowAhead(Band line) { return aheadRows.get(line); }

    void lookBack(int block, List<Band> lines, float reach, FramedParagraphs frame, boolean fixed) {
        float distance = 0, before = 0;
        String throughNote = null;
        int end = lines.size();
        for (int j = block - 1; j >= range(block).start() && reach > distance + .01f; j--) {
            var prior = blocks.get(j);
            if (count(j) == 0) break;
            if (prior instanceof Paragraph p) {
                if (p.style().floatingFrame() || p.sideWrap() && !(fixed && fixedPictures(p, true))) break;
            } else if (prior instanceof Table t) {
                // 页坐标框可越过普通表格影响更早的正文。文字锚仍以相邻段落为界。
                if (frame == null || frame.followsText()
                        || t.position() != null || t.frame() != null) break;
            }
            var last = lines.get(end - 1);
            distance += Math.max(before, last.after());
            // 旧版矩形环绕可能只触及段后距。预筛保留该段，锚点距离仍须完整计入段距。
            float tail = legacy && frame == null && !fixed ? last.after() : 0;
            if (distance - tail + .01f >= reach || last.pageAfter()) break;
            int start = end - count(j);
            for (int k = end - 1; k >= start; k--) {
                var line = lines.get(k);
                if (line.pageAfter()) return;
                // 从锚点往前查，只能跨过本页已预留的脚注。当前栏的预留在实际放置时确认。
                if (!line.box().notes().isEmpty()) {
                    if (!fixed || !multipleColumns || legacy) return;
                    if (throughNote == null) throughNote = Lists.last(line.box().notes()).key();
                }
                distance += line.box().height();
                if (prior instanceof Table) aheadRows.put(line, new RowAhead(distance, frame));
            }
            if (prior instanceof Paragraph) ahead.put(j, new Ahead(block, distance, frame, fixed, throughNote));
            if (prior instanceof Paragraph p && p.sideWrap()) break;
            if (lines.get(start).pageBefore()) break;
            before = lines.get(start).before();
            end = start;
        }
    }

    // 原子地换入未提交后缀。首行、段尾与源位置一起迁移，已消费的行不重建。
    void replace(List<Band> lines, int i, ParagraphPlan plan) {
        if (trial != null && lines != trial) throw new IllegalStateException("候选行与试排索引不匹配");
        int block = plan.block();
        var original = lines.get(i);
        var replacement = plan.bands();
        var at = binding(original);
        if (at == null || block != at.block() || !at.cursor().equals(Lists.first(plan.rows()).start()))
            throw new IllegalStateException("段落续排起点失效 " + block + "/" + plan.first());
        int end = i + count(block) - plan.first();
        var table = tables.get(original);
        boolean pending = discard(lines, i, end);
        if (trial != null) {
            trial.replace(i, end, replacement);
        } else if (end - i == replacement.size()) {
            for (int j = i; j < end; j++) lines.set(j, replacement.get(j - i));
        } else {
            lines.subList(i, end).clear();
            lines.addAll(i, replacement);
        }
        publish(plan, at.absorbed(), pending);
        if (table != null) tables.put(Lists.first(replacement), table);
    }
}

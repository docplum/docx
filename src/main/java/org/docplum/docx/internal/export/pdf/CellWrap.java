package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.CellSpace;
import org.docplum.docx.internal.export.pdf.CellAnchors.Continuation;
import org.docplum.docx.internal.export.pdf.CellAnchors.Planned;
import org.docplum.docx.internal.layout.floating.TextWrap;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.layout.table.CellArea;
import org.docplum.docx.internal.model.table.Cell;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.export.pdf.PdfLayout.stack;
import static org.docplum.docx.internal.layout.floating.TextWrap.tableZone;

/** 单元格的浮表和图形共用内容坐标与绕排区，边框和内边距由表格布局负责。 */
final class CellWrap implements Band.Target {
    private final CellArea area;
    private final float width;
    private final PdfTables tables;
    private final PdfLines text;
    private final Cell cell;
    private final boolean firstPiece;
    private final List<TextWrap.Exclusion> zones = new ArrayList<>();
    private final Map<Drawing, Float> fixedTops = new IdentityHashMap<>();
    private Map<Table, Rows> fixedTables;
    // 块起点和绕排终点均为本次布局的行号。只在断点之后仍可能受障碍影响时重排。
    private int[] starts;
    private int wrappedEnd;
    private Planned[] paragraphs;
    private float[] sources;
    private Band[] placed;
    private float prefixBottom;
    private boolean measureSource;
    private List<Band> lead = List.of();
    private CellWrap ahead;
    private record Rows(List<Band> lines, float x, float width, Box box) {
        Rows(List<Band> lines, float x, float width) { this(lines, x, width, stack(lines)); }
    }
    // 试排可以只排源内容的前缀。续排始终从完整输入的断点开始，已拆内表只携带剩余行。
    private record Source(List<Block> input, int start, Layout layout, Rows carried, Continuation continuation,
                          Map<Integer, List<Inline>> pictures, float paidAfter) {
        ParagraphPlan.Binding resume() { return continuation == null ? null : continuation.text(); }
        List<Block> blocks() { return start == 0 ? input : input.subList(start, input.size()); }

        Source from(int offset, Rows rest, float paid) {
            return new Source(input, start + offset, layout, rest, offset == 0 ? continuation : null, pictures, paid);
        }

        Source from(Continuation next) {
            return new Source(input, start + next.text().block(), layout, null, next, pictures, 0);
        }

        // 行图只附着在首次起排的内容上。标题索引仍识别原段，续片的段内断点不再带图。
        Paragraph attach(int block, Paragraph p) {
            var items = pictures.get(start + block);
            return items == null ? p : p.withInlines(Box.concat(p.inlines(), items));
        }
    }
    private final Source source;
    private float y, after, reservedBottom, rowArtBottom, freeRight;

    private enum Placement { CLEAR, COINCIDENT, CONFLICT }
    private Placement placement = Placement.CLEAR;
    // 贴底图按实际登记的避让区找回裁去格外留白前的原框。其他对象可能有相等的避让区。
    private Map<TextWrap.Exclusion, TextWrap.Exclusion> pinned;

    record Content(CellArea area, List<Band> lines, Fragmenter fragments, float freeRight) {
        boolean fitsColumn(float height) {
            for (int i = 0; i < lines.size(); i++) {
                var line = lines.get(i);
                if (line.cellSpace().below() <= 0) continue;
                // 续片不重复结算已排入上片的避让量和段距。
                float glued = i == 0 ? line.gapAfter(0) : 0;
                if (glued + line.box().height() + line.cellSpace().below() > height + .01f) return false;
            }
            return true;
        }
    }

    @FunctionalInterface
    interface Layout {
        List<Band> layout(List<Block> blocks, CellWrap wrap) throws IOException;
    }

    // 表格在源位置试排时必须能容下。排好后实际只占绘制下缘，旁边仍可放置正文。
    private record Anchor(int block, float required) {}

    record Cursor(int block, int atom, int nestedRows) {}

    final class Fragmenter {
        Cursor cursor() {
            return new Cursor(source.start(), source.resume() == null ? 0 : source.resume().row().start().atom(),
                    source.carried() == null ? 0 : source.carried().lines().size());
        }

        private final List<Block> blocks;
        private final List<Band> lines;
        private final List<Anchor> anchors = new ArrayList<>();
        private float required;

        Fragmenter(List<Band> lines) throws IOException {
            this.blocks = source.blocks();
            this.lines = lines;
            if (sources == null) return;
            var natural = fragment(lead, firstPiece, source);
            natural.measureSource = true;
            source.layout().layout(blocks, natural);
            for (int i = 0; i < blocks.size(); i++) {
                if (!fixed(i)) continue;
                var table = (Table) blocks.get(i);
                var rows = fixedTables.get(table);
                float room = natural.sources[i] + rows.box().height();
                required = Math.max(required, room);
                anchors.add(new Anchor(i, room));
            }
        }

        float required() { return required; }

        PdfTables.Fragments split(float room, boolean force, boolean legacy, PdfTables.SplitRange range) throws IOException {
            // 格首的独立固定表可直接沿用内表切分区间。先重排前文再定锚点时，净空变化须重新排源前缀。
            if (range != null && !anchors.isEmpty()
                    && (legacy || !lead.isEmpty() || anchors.size() != 1 || Lists.first(anchors).block() != 0)) {
                range.discard();
                range = null;
            }
            int count = 0;
            while (count < anchors.size() && anchors.get(count).required() <= room + .01f) count++;
            // 先按未经绕排的源位置分配锚点，再核对实际源前缀的占高。每次试排至少排除
            // 一张内表，后面格片的对象不能反过来将前一个锚点推下去。
            var candidate = CellWrap.this;
            var before = lines;
            while (true) {
                if (count < anchors.size()) {
                    candidate = fragment(lead, firstPiece, source);
                    int end = anchors.get(count).block();
                    before = source.layout().layout(blocks.subList(0, end), candidate);
                }
                if (count == 0 || candidate.sources[anchors.get(count - 1).block()] <= room + .01f) break;
                count--;
            }
            // 旧版若连格首定位表都放不下，先整体移栏。完整空栏仍保留内表的拆分入口。
            if (before.isEmpty()) {
                if (legacy && !force) return new PdfTables.Fragments(List.of(), lines, this);
                candidate = CellWrap.this;
                before = lines;
            }
            var cut = tables.splitBands(before, room, force, range, candidate);
            return cut.first().isEmpty() ? new PdfTables.Fragments(List.of(), lines, this) : cut;
        }
    }

    // 只按本片实收的断点取下一段源。待放锚点、左右净空和段内余文都在新片重新结算，
    // 已拆行内表没有段落断点，其余行保留为起始前缀。
    private Content resume(List<Band> head, List<Band> tail, int from) throws IOException {
        int first = starts.length;
        int carry = tail.size();
        while (first > 0 && starts[first - 1] >= head.size() && !fixed(first - 1)) {
            carry = starts[--first] - from;
        }
        var partial = carry > 0 && first > 0 && paragraphs != null ? paragraphs[first - 1] : null;
        int consumed = partial == null ? 0 : from - starts[first - 1];
        Source rest;
        if (consumed > 0 && consumed < partial.text().rows().size()) {
            rest = source.from(partial.at(consumed));
            carry = 0;
        } else {
            float paid = Lists.last(head).after();
            if (carry > 0 && paid > 0) tail.set(0, Lists.first(tail).continued(paid));
            rest = source.from(first, first == 0 ? source.carried() : null, carry == 0 ? paid : 0);
        }
        return fragment(tail.subList(0, carry), false, rest).content();
    }

    static Content layout(CellArea area, PdfTables tables, PdfLines text, Layout layout) throws IOException {
        var cell = area.cell();
        var blocks = cell.blocks();
        boolean wraps = cell.rowDrawings().stream().anyMatch(r -> r.drawing().anchor().wrapsInCell())
                || blocks.stream().anyMatch(b -> b instanceof Table t && t.position() != null
                || b instanceof Paragraph p && CellAnchors.owns(area, p, b == Lists.last(blocks)));
        if (!wraps) return new Content(area, layout.layout(blocks, null), null, 0);
        var source = new Source(blocks, 0, layout, null, null, Map.of(), 0);
        var frame = area.frame();
        if (!Float.isFinite(frame.height())) return new CellWrap(area, tables, text, true, source).content();
        // 新版保留可以正常分页的格子。不可分行连同它的占位在空栏也放不下时再按格框重测。
        Content original = null;
        if (!frame.legacy()) {
            original = new CellWrap(area.unbounded(), tables, text, true, source).content();
            if (original.fitsColumn(frame.height())) return original;
        }
        var trial = new CellWrap(area.bounded(), tables, text, true, source).resolveRowImages();
        var measured = trial.content();
        if (trial.placement == Placement.CLEAR) return measured;
        // 同格旧版图在格底重合时，Word 保留两幅图的绘制次序。可按原始定位分页时不改变原稿。
        if (original == null) original = new CellWrap(area.unbounded(), tables, text, true, source).content();
        if (trial.placement == Placement.COINCIDENT && !original.fitsColumn(frame.height())
                && measured.fitsColumn(frame.height())) return measured;
        return original;
    }

    // 在正文切分之前，行图都以格顶为参照。新版空栏重测若让不同段的图相撞，
    // 交回各自的源段，沿用该段首行的占位和续排。不能拆散同一段的图或改动非图片对象。
    private CellWrap resolveRowImages() {
        if (placement != Placement.CONFLICT || !area.frame().modernDocument()) return this;
        var images = area.images();
        if (images.size() < 2 || Lists.first(images).block() == Lists.last(images).block()
                || images.stream().noneMatch(img -> area.frame().usesOriginal(img.drawing()))) return this;
        var pictures = new HashMap<Integer, List<Inline>>();
        for (var image : images) {
            if (!area.frame().localPicture(image.drawing())
                    || !(source.input().get(image.block()) instanceof Paragraph p) || p.style().floatingFrame()) return this;
            pictures.computeIfAbsent(image.block(), ignored -> new ArrayList<>()).add(image.source());
        }
        var paragraphs = new Source(source.input(), 0, source.layout(), null, null, pictures, 0);
        return new CellWrap(area.withoutImages(), tables, text, true, paragraphs);
    }

    private Content content() throws IOException {
        var layout = source.layout();
        var blocks = source.blocks();
        var lines = layout.layout(blocks, this);
        // 后段浮图伸到前文时，用首轮确定的图位重排一次，避免前文增行又把图推走。内表不递归重排。
        if (ahead != null && blocks.stream().allMatch(b -> b instanceof Paragraph p && !p.style().floatingFrame())) {
            var revised = layout.layout(blocks, ahead);
            if (placement == Placement.CLEAR || ahead.placement == Placement.CONFLICT) placement = ahead.placement;
            return ahead.measured(revised);
        }
        return measured(lines);
    }

    private Content measured(List<Band> lines) throws IOException {
        var pending = sources != null || wrappedEnd > 0 ? new Fragmenter(lines) : null;
        return new Content(area, lines, pending, freeRight);
    }

    private CellWrap(CellArea area, PdfTables tables, PdfLines text, boolean firstPiece, Source source) {
        this.area = area;
        this.width = area.contentWidth();
        this.tables = tables;
        this.text = text;
        this.cell = area.cell();
        this.source = source;
        this.firstPiece = firstPiece;
        // 行所属的图片只在首片绘制，续片也不再为它留空。
        if (!firstPiece) return;
        // 图片由表格连同单元格绘制。先登记环绕位置，前面的段落也应避让。
        for (var run : area.images()) {
            var d = run.drawing();
            var a = d.anchor();
            if (!a.wrapsInCell()) continue;
            float x = run.horizontal().at(tables.inputs.odd(d)) - area.left();
            var zone = placeImage(d, x, run.vertical().offset());
            rowArtBottom = Math.max(rowArtBottom, zone.bottom());
        }
    }

    // 下绕排距离只影响格内后文；不能让落在纸内的图仅因距离越界就推走首行。
    private TextWrap.Exclusion placeImage(Drawing d, float x, float top) {
        var zone = TextWrap.Exclusion.of(d, x, top);
        var frame = area.frame();
        boolean atBottom = frame.pinned(d, top);
        if (Float.isFinite(frame.height())) {
            for (var other : zones) {
                if (!zone.intersects(other)) continue;
                if (!atBottom || pinned == null || !zone.equals(pinned.get(other))) {
                    placement = Placement.CONFLICT;
                    break;
                }
                if (placement == Placement.CLEAR) placement = Placement.COINCIDENT;
            }
        }
        float bottom = frame.reserve(d, zone.bottom());
        var effective = bottom == zone.bottom() ? zone : new TextWrap.Exclusion(zone.left(), zone.right(),
                zone.top(), bottom, zone.wrap(), zone.contour(), zone.source(), zone.includeTop());
        var obstacle = effective.across(0, width);
        registerImage(obstacle, atBottom ? zone : null);
        return obstacle;
    }

    private void registerImage(TextWrap.Exclusion obstacle, TextWrap.Exclusion original) {
        zones.add(obstacle);
        if (original == null) return;
        if (pinned == null) pinned = new IdentityHashMap<>();
        pinned.put(obstacle, original);
    }

    List<TextWrap.Exclusion> zones() { return zones; }

    private boolean fixed(int index) {
        // 续片按格首的剩余行避让。原表纸面坐标在首片已经生效。
        if (index == 0 && source.carried() != null) return false;
        return source.input().get(source.start() + index) instanceof Table t && t.position() != null
                && !t.position().y().relative().equals("text");
    }

    // 格片起点没有待排前文时，首表和上片的余行都在自己的源位置。先放它并保留拆分入口，
    // 再预放后面的固定表。其余锚点须等 Fragmenter 确认前文和锚点能在同一片放下。
    void prepare(List<Band> result, List<Block> blocks, float height, float originalHeight) throws IOException {
        if (!measureSource) starts = new int[blocks.size()];
        for (int i = 0; i < blocks.size(); i++) {
            if (!(blocks.get(i) instanceof Table table) || table.position() == null) continue;
            boolean atStart = i == 0 && lead.isEmpty();
            if (fixed(i)) {
                if (fixedTables == null) fixedTables = new IdentityHashMap<>();
                if (sources == null) sources = new float[blocks.size()];
            } else if (!atStart) continue;
            if (measureSource) continue;
            var measured = rows(table, height, originalHeight, i);
            if (measured.lines().isEmpty()) continue;
            Band band;
            if (atStart) {
                band = atSource(table, measured, height, i);
                if (band == null) continue;
            } else {
                float top = Math.max(0, table.position().y().offset());
                if (top + measured.box().height() > height) continue;
                band = floating(table, measured, top, -1);
            }
            if (placed == null) placed = new Band[blocks.size()];
            placed[i] = band;
            result.add(band);
        }
        // 无段落源位置的余行（例如已经拆开的行内表）仍需避让本片重新定位的通栏对象。
        for (var line : lead) {
            var space = line.cellSpace();
            if (space.before() > 0) line = line.withCellSpace(space.withBefore(0));
            var box = line.box();
            if (!zones.isEmpty() && box.height() > 0) {
                var span = TextWrap.available(zones, width, y + line.gapAfter(after), box.height(),
                        box.leadingBelow(), 1, false, 0, 0);
                if (span.skip() > 0) line = line.withCellSpace(space.withBefore(span.skip()));
            }
            result.add(line);
            advance(result, result.size() - 1);
        }
    }

    private boolean prefix() { return starts.length < source.input().size() - source.start(); }

    @Override public void startBlock(int i, int line) {
        var band = placed == null ? null : placed[i];
        if (starts != null) starts[i] = i == 0 && band != null && lead.isEmpty() ? 0 : line;
        // 正文能在浮表侧面提前结束。后面的固定表只有在源前缀（含各表下沿）
        // 都能放下时才可留在本片，否则会随前表的续排后缀再出现一次。
        if (band != null) prefixBottom = Math.max(prefixBottom, band.cellSpace().below());
        if (sources != null) sources[i] = Math.max(y + after, prefixBottom);
    }

    private CellWrap fragment(List<Band> before, boolean first, Source input) {
        var fragment = new CellWrap(area, tables, text, first, input);
        fragment.lead = before;
        fragment.fixedTables = fixedTables;
        return fragment;
    }

    // 只有格尾标记和格内浮图时，文本行不会再提供段锚。预检与实排都由本格接管这些图片。
    @FunctionalInterface
    interface Nested {
        PdfTables.Fragments split(float room, boolean force, PdfTables.SplitRange range) throws IOException;
    }

    private Rows measure(Table table, float height, float originalHeight) throws IOException {
        var grid = tables.widths.nested(table, area, height);
        var lines = tables.layout(table, width, height, 0, null, grid, originalHeight, 0);
        float x = table.cellOffset(width, grid.width(), area.left(), area.right());
        return new Rows(lines, x, grid.width());
    }

    private Rows rows(Table table, float height, float originalHeight, int block) throws IOException {
        if (block == 0 && source.carried() != null) return source.carried();
        var measured = fixedTables == null ? null : fixedTables.get(table);
        if (measured == null) {
            measured = measure(table, height, originalHeight);
            if (fixedTables != null) fixedTables.put(table, measured);
        }
        return measured;
    }

    // 预放和续片在自己的源断点重新分配空间。正文推进量不包含未消耗的图形下缘。
    boolean clearTail() { return firstPiece && fixedTables == null; }
    float nextTop() { return y + after; }

    // 行内表原有的对齐不变。每次移过一个障碍下缘，按实际内容区复核与后续障碍的交集。
    float gap(List<TextWrap.Exclusion> cells) {
        float start = nextTop(), at = start;
        while (true) {
            float bottom = at;
            for (var cell : cells) {
                var box = cell.translated(0, at);
                for (var zone : zones) {
                    if (zone.intersects(box)) bottom = Math.max(bottom, zone.bottom() - cell.top());
                }
            }
            if (bottom <= at) return at - start;
            at = bottom;
        }
    }

    // 未拆的内表与旁边的正文共享高度。发生拆分时首片独占剩余空间，后文在续页重新参与绕排。
    List<Band> positioned(Table table, float height, float originalHeight, int block) throws IOException {
        if (placed != null && placed[block] != null || measureSource && fixed(block)) return List.of();
        var measured = rows(table, height, originalHeight, block);
        if (measured.lines().isEmpty()) return measured.lines();
        var band = atSource(table, measured, height, block);
        if (band == null) return measured.lines();
        if (!measureSource) prefixBottom = Math.max(prefixBottom, y + after + band.cellSpace().below());
        return List.of(band);
    }

    private Band atSource(Table table, Rows measured, float height, int block) throws IOException {
        boolean continuation = block == 0 && source.carried() != null;
        float dy = continuation ? 0 : Math.max(-y - after, table.position().y().offset());
        if (fixed(block)) {
            // 连首行都容不下的纸底定位沿用超高表的行内回退，避免在纸外画出不可见行。
            var first = Lists.first(measured.lines());
            float room = height - dy;
            if (first.fitHeight() > room && first.cut(room, true) == null) return null;
            dy = Math.max(0, dy - y - after);
        }
        return dy >= height ? null : floating(table, measured, dy, block);
    }

    private Band floating(Table table, Rows measured, float offset, int block) {
        var rows = measured.box();
        float extent = measured.width();
        var origin = TextWrap.placeCellTable(table, zones, width, measured.x(), y + after + offset, extent, rows.height());
        float x = origin.x(), dy = origin.y() - (y + after);
        Nested nested = block < 0 ? null : (room, force, range) -> {
            if (room <= dy || room >= rows.height() + dy) return null;
            var parts = tables.splitBands(measured.lines(), room - dy, force,
                    range == null ? null : range.child(dy, rows.height() + dy), null);
            if (parts.first().isEmpty() || parts.rest().isEmpty()) return null;
            var rest = source.from(block, new Rows(parts.rest(), x, extent), 0);
            var next = fragment(List.of(), false, rest).content();
            var head = stack(parts.first()).offset(x, dy);
            return new PdfTables.Fragments(List.of(new Band(head, 0, 0, false, true, false, null)),
                    next.lines(), next.fragments());
        };
        zones.add(tableZone(table, x, origin.y(), extent, rows.height()));
        var positioned = rows.offset(x, dy);
        var anchor = positioned.resized(0, 0);
        return reserve(new Band(anchor, 0, 0, false, Break.LINE, false, null, null), y + after, positioned.height(), nested);
    }

    // 格内浮表与图形共享同一个占位。当前格内用绝对下缘判断是否还要绕排，
    // 分片器只接收相对这一行的伸出量，不必重建原锚点。
    private Band reserve(Band line, float origin, float height, Nested nested) {
        if (height <= 0) return line;
        reservedBottom = Math.max(reservedBottom, origin + height);
        return line.withCellSpace(new CellSpace(line.cellSpace().before(), Math.max(0, height - line.box().height()), nested));
    }

    boolean continued(int block) {
        var row = source.resume();
        return block == 0 && row != null && row.ordinal() > row.paragraph().leadingPages();
    }

    List<Band> paragraph(int block, Paragraph p, float height, float before, float spacing, boolean last)
            throws IOException {
        var resume = block == 0 ? source.resume() : null;
        if (block == 0 && source.paidAfter() > 0) before = Math.max(0, before - source.paidAfter());
        if (resume != null) {
            // 段锚已经消费。行锚仍在同一段源中，文字游标决定当前片还要接纳哪些对象。
            p = resume.paragraph();
            if (continued(block)) before = 0;
        } else if (!source.pictures().isEmpty()) {
            p = source.attach(block, p);
        }
        zones.removeIf(z -> z.bottom() <= y);
        float first = y + Math.max(after, before);
        float extra = Math.max(0, before - after);
        // page / margin 环绕图已移交表格绘制。隐藏格尾标记时，仍由 finish 按绕排下缘占高。
        if (last && cell.hidePictureMark() && p.initial() == null && p.inlines().isEmpty()
                && cell.rowDrawings().stream().anyMatch(r -> r.drawing().anchor().wrapsInCell())) {
            return List.of(new Band(Box.EMPTY, before, spacing, false, false, p.style().keepNext(), null));
        }
        var anchors = CellAnchors.owns(area, p, last)
                ? new CellAnchors(area, p, last, block == 0 ? source.continuation() : null) : null;
        var layers = anchors == null ? List.<Layer>of() : project(anchors, first, extra, height, resume);
        if (anchors != null) {
            p = anchors.text;
            if (anchors.hidden && p.inlines().isEmpty()) {
                var empty = new Band(Box.EMPTY, before, 0, false, false, p.style().keepNext(), null);
                return List.of(attach(empty, layers, first, 0, 0));
            }
        }
        boolean follows = first < reservedBottom && p.initial() == null
                && (layers.isEmpty() || layers.stream().allMatch(layer -> layer.object().waitsForText()));
        var markers = anchors == null ? ParagraphPlan.Markers.NONE : anchors.markers;
        boolean marked = !markers.sources().isEmpty();
        if (!marked && resume == null && (starts == null || zones.isEmpty() && !prefix())) {
            var lines = text.layout(p, width, height, before,
                    spacing, true, zones, first, extra, null, Float.POSITIVE_INFINITY, follows);
            if (layers.isEmpty()) return lines;
            var result = new ArrayList<>(lines);
            result.set(0, attach(result.get(0), layers, first, 0, 0));
            return result;
        }
        var space = new ParagraphPlan.Space(width, zones, first, extra, Float.POSITIVE_INFINITY);
        var plan = ParagraphPlan.cell(text, block, p, height, before, spacing, space, resume, follows, markers);
        List<CellAnchors.Placement> placed = List.of();
        List<Band> lines = plan.bands();
        if (!layers.isEmpty()) {
            placed = new ArrayList<>();
            var rows = new HashMap<Integer, List<Layer>>();
            for (var layer : layers) {
                var object = layer.object();
                int row = object.owner(plan, layer.site());
                if (row < 0) continue;
                rows.computeIfAbsent(row, ignored -> new ArrayList<>()).add(layer);
                if (object.byLine()) placed.add(new CellAnchors.Placement(object.run(), row));
            }
            lines = new ArrayList<>(lines);
            for (var entry : rows.entrySet()) {
                int i = entry.getKey();
                var line = lines.get(i);
                float origin = i == 0 ? first : plan.rows().get(i).y() + line.cellSpace().before();
                lines.set(i, attach(line, entry.getValue(), origin, first - origin, i == 0 ? -extra : 0));
            }
        }
        if (starts != null && plan.rows().size() > 1) {
            if (paragraphs == null) paragraphs = new Planned[starts.length];
            paragraphs[block] = new Planned(plan, List.copyOf(placed));
        }
        return lines;
    }

    private record Layer(CellAnchors.ObjectSource object, CellAnchors.Site site, Box art,
                         float required, float edge, boolean clear) {}

    // 每张图只解一次横坐标，并按文档顺序合成。只有环绕区影响后续图的参考行。
    private List<Layer> project(CellAnchors anchors, float first, float extra, float height,
                                ParagraphPlan.Binding resume) throws IOException {
        var layers = new ArrayList<Layer>();
        for (var object : anchors.sources) {
            var d = object.drawing();
            var a = d.anchor();
            boolean character = object.character();
            CellAnchors.Site site = null;
            if (character || object.byLine() && !object.waitsForText()) {
                var space = new ParagraphPlan.Space(width, zones, first, extra, Float.POSITIVE_INFINITY);
                site = anchors.locate(object, text, height, space, resume);
                if (site == null) continue;
            }
            var position = character ? area.characterPosition(d, site.x()) : area.textPosition(d, anchors.text.style());
            float dx = position.at(tables.inputs.odd(d));
            // 无环绕图的物理右缘只参与横向余量分配，不抬高行，也不改变拆格和绕排区。
            if (cell.writing().degrees() < 0 && a.wrap() == null && !a.outsideCell()) {
                freeRight = Math.max(freeRight, dx + d.width() - d.turnInset());
            }
            if (object.waitsForText()) {
                float dy = a.y().offset();
                var box = Box.cellAnchor(d, position, dy, area.contentWidth());
                layers.add(new Layer(object, null, box, 0, a.usesCellWidth() ? dy + d.height() : 0, false));
                continue;
            }
            float origin = first - extra;
            // 横向参照字符不改变竖向原点。只有纵轴相对行时，才加上该行在段内的位移。
            if (object.byLine()) origin += site.y();
            else if (a.y().relative().equals("line") && object.prefix() > 0) {
                var prefix = text.layout(anchors.text.withInlines(anchors.text.inlines().subList(0, object.prefix())), width, height,
                        0, 0, true, zones, first, extra);
                for (int j = 0; j + 1 < prefix.size(); j++) origin += prefix.get(j).box().height();
            }
            Float fixed = fixedTops.get(d);
            // 只有环绕图从格顶开始避让。无环绕图可相对段落或行向上伸出单元格。
            float top = origin + a.y().offset();
            if (fixed != null) top = fixed;
            else if (a.wrap() != null && !character) top = area.frame().top(d, origin, Math.max(0, top));
            float need = 0;
            boolean clear = false;
            // 已投影的图不用再绕排，仍要让本片容下它的实体下沿。
            // 上沿可以借用段前或前行的空白，超出整栏的图不强制反复换栏。
            if (a.wrap() != null && !a.outsideCell()) {
                float bottom = top - first + d.height() + d.wrapInsets().bottom();
                if (bottom - (object.byLine() ? site.y() : 0) <= height) need = Math.max(0, bottom);
                clear = fixed == null && !area.frame().legacy() && top != Math.max(0, origin + a.y().offset());
            }
            if (a.wrap() != null && fixed == null) {
                var zone = placeImage(d, dx, top);
                if (y > 0 && zone.top() < y && zone.bottom() > 0 && d.sideWrap()
                        && a.y().relative().equals("paragraph") && fixedTops.isEmpty()) {
                    if (ahead == null) ahead = new CellWrap(area, tables, text, firstPiece, source);
                    ahead.registerImage(zone, pinned == null ? null : pinned.get(zone));
                    ahead.fixedTops.put(d, top);
                }
            }
            float dy = (area.frame().usesOriginal(d) ? origin + a.y().offset() : top) - first;
            float edge = a.wrap() == null && a.usesCellWidth()
                    ? dy + d.height() + (anchors.hidden ? d.effect().bottom() : 0) : 0;
            layers.add(new Layer(object, site, Box.cellAnchor(d, position, dy, area.contentWidth()), need, edge, clear));
        }
        return layers;
    }

    private Band attach(Band line, List<Layer> layers, float origin, float offset, float baseline) {
        var box = line.box();
        float bottom = 0, ink = 0;
        boolean clears = false;
        for (var layer : layers) {
            float dy = layer.object().waitsForText() ? baseline : offset;
            box = box.overlay(layer.art().offset(0, dy));
            bottom = Math.max(bottom, layer.required() + dy);
            ink = Math.max(ink, layer.edge() + dy);
            clears |= layer.clear();
        }
        var placed = reserve(line.withBox(box), origin, bottom, null);
        if (clears) placed = placed.withCellSpace(placed.cellSpace().clearBelow());
        float overhang = ink - box.height();
        return overhang > 0 ? placed.withCellSpace(placed.cellSpace().withArt(overhang)) : placed;
    }

    void advance(List<Band> lines, int start) {
        if (!zones.isEmpty()) wrappedEnd = lines.size();
        for (int i = start; i < lines.size(); i++) {
            var line = lines.get(i);
            y += line.gapAfter(after) + line.box().height();
            y += line.clearance();
            after = line.after();
        }
    }

    // 来源完整的普通余行可直接沿用。内表在一个行带中拆开时，首片和续片共同占用原行号。
    static PdfTables.Fragments split(List<Band> head, List<Band> tail, int from, CellWrap wrap) throws IOException {
        if (head.isEmpty()) return new PdfTables.Fragments(head, tail);
        if (wrap != null && (wrap.prefix() || from < wrap.wrappedEnd)) {
            var next = wrap.resume(head, tail, from);
            return new PdfTables.Fragments(head, next.lines(), next.fragments());
        }
        float paid = Lists.last(head).after();
        if (!tail.isEmpty() && paid > 0) tail.set(0, Lists.first(tail).continued(paid));
        return new PdfTables.Fragments(head, tail);
    }

    void finish(List<Band> lines) {
        if (lines.isEmpty()) return;
        // 随格图归首个接纳内容的片段。预放的内表和图文框可先于逐段 advance 入列，
        // 因此按最终首行的实际间距与高度记账，续片不继承图的伸出量。
        if (rowArtBottom > 0) {
            var line = Lists.first(lines);
            var space = line.cellSpace();
            float below = rowArtBottom - line.gapAfter(0) - line.box().height();
            if (below > space.below()) space = space.withBelow(below);
            if (!area.frame().legacy() && area.images().stream().anyMatch(
                    img -> img.vertical().offset() != img.drawing().anchor().cellY().offset())) {
                space = space.clearBelow();
            }
            if (space != line.cellSpace()) lines.set(0, line.withCellSpace(space));
        }
        // 仅补未被行图、段落锚点或浮表计入的外距。
        float occupied = Math.max(y + after, Math.max(rowArtBottom, reservedBottom));
        float bottom = occupied;
        for (var zone : zones) bottom = Math.max(bottom, zone.bottom());
        if (bottom <= occupied) return;
        var last = Lists.last(lines);
        var space = last.cellSpace();
        lines.set(lines.size() - 1, last.withCellSpace(space.withBelow(bottom - y)));
    }
}

// 自动调整的文本框用本次排版的内容高度替代文档中上次保存的尺寸。

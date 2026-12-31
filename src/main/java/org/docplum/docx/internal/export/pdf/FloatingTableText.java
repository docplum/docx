package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.FloatingTables.Absorbed;
import org.docplum.docx.internal.export.pdf.FloatingTables.Deferred;
import org.docplum.docx.internal.export.pdf.FloatingTables.Positioned;
import org.docplum.docx.internal.export.pdf.FloatingTables.TextGap;
import org.docplum.docx.internal.export.pdf.FloatingTables.TextStart;
import org.docplum.docx.internal.export.pdf.PageExclusions.FloatingPicture;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.layout.paragraph.ParagraphSpacing.after;
import static org.docplum.docx.internal.layout.paragraph.ParagraphSpacing.before;

/** 一组浮表的侧文试排。表组持有表行，侧文持有被替换的原稿和实际接纳的行，两者在提交前均不改正文。 */
final class FloatingTableText {
    record Request(int block, Paragraph source, TextGap spacing, float after, ParagraphPlan.Space space) {}
    record Measured(ParagraphPlan plan, List<FloatingPicture> pictures) {}
    @FunctionalInterface interface Measure { Measured at(Request request) throws IOException; }

    private final FloatingTables layout;
    private final BodyIndex index;
    private final Positioned placed;
    private final FloatingTableGroup group;
    private final TextStart entry;
    private final int start, anchor, fromBlock;
    private final float capacity, displacement;
    private final boolean besideStart;
    private final List<Band> body = new ArrayList<>();
    private final List<Band> rest = new ArrayList<>();
    private final List<Absorbed> paragraphs = new ArrayList<>();
    private List<FloatingPicture> pictures = List.of();
    private int bodyRows, bodyEnd;
    private float cursor, gap;
    private Deferred deferred = Deferred.NORMAL;
    private boolean independent;

    FloatingTableText(FloatingTables layout, Positioned placed, FloatingTableGroup group, TextStart entry,
                      int start, boolean moved, float capacity) {
        this.layout = layout;
        this.index = layout.index();
        this.placed = placed;
        this.group = group;
        this.entry = entry;
        this.start = start;
        this.capacity = capacity;
        var table = placed.table();
        anchor = table.frame().block();
        fromBlock = table.previous() ? anchor - 1 : anchor;
        bodyEnd = fromBlock;
        besideStart = start == 0 || moved && index.singleColumn != null && table.frame().table().position().y().align().isEmpty();
        displacement = placed.start().shifted() == null ? 0 : placed.start().shifted().advance();
        cursor = displacement;
        independent = group.besideTail();
    }

    // 续片和相邻表的行数归表组。合并框替换的是原始行，不能以重断后的侧文行数推进源游标。
    private int nextRow() { return start + group.rows() + bodyRows; }

    private void consume(int block) {
        bodyRows += index.count(block);
        bodyEnd = block + 1;
    }

    FloatingTables.Placement compose(int page, int column, float room, Measure measure) throws IOException {
        for (int j = group.firstText(fromBlock); !independent && j < placed.end()
                && (j < group.last() || cursor < group.wrapBottom()); j++) {
            if (j == anchor || j == group.last()) continue;
            if (placed.sharesMark(j)) {
                consume(j);
                break;
            }
            var block = index.blocks.get(j);
            if (j > anchor && block instanceof Table table) {
                if (table.position() == null || !includeFloating(j)) break;
                continue;
            }
            if (!(block instanceof Paragraph p) || p.style().floatingFrame() || p.sideWrap()) break;
            if (j > group.last() && (p.style().pageBefore() || nextRow() >= layout.lines().size()
                    || index.tables.containsKey(layout.lines().get(nextRow())))) break;
            if (!includeText(j, p, room, measure)) break;
        }
        var result = group.layout(body, displacement);
        if (placed.table().previous() && Math.max(result.bottom(), result.used()) > capacity + .01f)
            return new FloatingTables.Detached(layout.lines().get(placed.table().first()));
        int until = Math.max(group.last() + 1, bodyEnd);
        var exit = layout.exit(until, placed.end(), rest);
        var band = layout.finish(placed, result, body.isEmpty() ? null : Lists.last(body), exit,
                group.areas(), independent, layout.lines().get(start).pageBefore());
        return new FloatingTables.Combined(layout.lines(), start, nextRow(), fromBlock, until, band.band(),
                rest, paragraphs, band.following(page, column, deferred), pictures, band.reservation(), group.footprints());
    }

    // 有定位的后表可成为表组成员，也可以整体放进通栏浮表上方的空档。
    private boolean includeFloating(int block) {
        int n = index.count(block), row = nextRow();
        if (!group.single() || n == 0 || index.grids[block] == null || row + n > layout.lines().size()) return false;
        var bands = layout.lines().subList(row, row + n);
        if (bands.stream().anyMatch(b -> b.pageBefore() || b.pageAfter())) return false;
        if (!body.isEmpty() && rest.isEmpty()
                && group.follow(row, block, cursor + gap, body.size())) return true;
        var grid = group.above(block, bands, cursor, gap);
        if (grid == null) return false;
        body.add(grid);
        consume(block);
        cursor += gap + grid.box().height();
        gap = grid.after();
        return true;
    }

    // 表前段已经与锚点共同试高。表后段先核对原稿相邻关系，再决定能否折抵段距。
    private TextGap spacing(int block, float requested, boolean first) {
        if (block < anchor) return entry.previous();
        var table = placed.table();
        if (first) {
            // 旧版允许两侧起笔且环绕区已达行首时保留段前距。文字锚点偏移一缇即可改变该边界。
            var zone = placed.zone();
            if (index.legacy && zone.bothSides(layout.width()) && zone.top() <= .01f)
                return new TextGap(requested, requested);
            return TextGap.beside(requested, table.full() || !index.legacy);
        }
        boolean separated = !paragraphs.isEmpty() && index.separated(Lists.last(paragraphs).plan().block(), block);
        return TextGap.line(separated ? requested + gap : requested, gap, null);
    }

    private boolean includeText(int block, Paragraph p, float room, Measure measure) throws IOException {
        var table = placed.table();
        var scope = index.range(block);
        int local = block - scope.start();
        boolean first = block > anchor && body.isEmpty() && besideStart;
        var spacing = spacing(block, before(p, scope.blocks(), local), first);
        if (group.single() && body.isEmpty() && layout.independent(table, placed.zone(), placed.room())) {
            independent = true;
            if (!table.full() && first) deferred = Deferred.beside(spacing);
            return false;
        }
        // 断行保留完整源段，接纳时只取实际能留下的前缀，余文交回正文重新断行。
        boolean anchored = block < anchor && index.legacy && table.full() && group.single();
        var space = new ParagraphPlan.Space(layout.width(), group.obstacles(), cursor + Math.max(spacing.before(), gap),
                spacing.below(), Float.POSITIVE_INFINITY, anchored);
        var measured = measure.at(new Request(block, p, spacing, after(p, scope.blocks(), local), space));
        if (!measured.pictures().isEmpty()) pictures = measured.pictures();
        var plan = measured.plan();
        boolean required = block <= group.last();
        float bottom = rest.isEmpty() ? group.wrapBottom() : cursor;
        var row = Lists.first(plan.rows());
        var clearance = row.displaced();
        // 真正让到表底才交回。窄带首词放不下产生的移动仍属于本次排段。
        if (!required && !clearance.wordStep() && clearance.height() > 0
                && row.y() + clearance.height() >= bottom - .01f) {
            deferred = Deferred.below(spacing);
            return false;
        }
        if (block <= anchor || !table.full() && !entry.modern() && index.singleColumn != null)
            room = Float.POSITIVE_INFINITY;
        boolean emptyEnd = block == placed.end() - 1 && p.marker().isEmpty() && p.inlines().isEmpty();
        boolean keepFirst = body.isEmpty() && !emptyEnd && !table.independentBody();
        int used = accept(plan.bands(), bottom, room, keepFirst ? Math.max(room, capacity) : room);
        if (used == 0 && !required) {
            deferred = Deferred.UNMEASURED;
            return false;
        }
        consume(block);
        paragraphs.add(new Absorbed(plan, used));
        rest.addAll(plan.bands().subList(used, plan.bands().size()));
        // 两表之间的原稿仍属本组。越过末表后才可把余文交还正文。
        return rest.isEmpty() || block + 1 < group.last();
    }

    private int accept(List<Band> lines, float bottom, float room, float firstRoom) {
        int start = body.size();
        for (var band : lines) {
            if (cursor >= bottom) break;
            float top = cursor + band.gapAfter(gap);
            float limit = body.size() == start ? firstRoom : room;
            if (top + index.belowTableHeight(band) > limit + .01f) break;
            body.add(band);
            cursor = band.pageAfter() ? bottom : top + band.box().height();
            gap = band.after();
        }
        return body.size() - start;
    }
}

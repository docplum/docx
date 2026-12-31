package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PageExclusions.Window;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Keep;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Region;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.Columns;

import java.io.IOException;
import java.util.List;

import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

/** 连续分节的分栏试排。返回栏底、段后距上限和首栏可用性，试排行不能代替正式分页行。 */
record ColumnBalance(Columns columns, Paper paper, int firstColumn, Area area, float capacity, float gap, boolean insidePage,
                     RowGroups.Reflow refit, Wrapping wrapping, Prefix prefix) {
    // 均衡的是各栏可排的文字高度。新版续注分隔段只平移首栏，遇到页脚或纸底时以实际空间为限。
    record Area(float base, float firstInset, float firstLimit) {
        Area(float base) { this(base, 0, Float.POSITIVE_INFINITY); }
        float top(int column) { return column == 0 ? base + firstInset : base; }
        float bottom(int column, float limit) {
            return column == 0 ? Math.min(limit + firstInset, firstLimit) : limit;
        }
        double height(int column, double target) {
            return column == 0 ? Math.min(target, firstLimit - top(column)) : target;
        }
    }
    @FunctionalInterface interface Clearance {
        Wrap check(Window window, BodyIndex index, Band source, Band line, Keep keep, float before,
                   int column, float y, float after, float limit, RowPlacement.Lane lane, boolean entered) throws IOException;
    }
    record Wrapping(Window start, Clearance measure, boolean wholeLines) {}
    // skip 是还要推进的距离。比较无障碍空栏的容量时须计回原行已让出的空间，
    // 且只认进入试排时的障碍，本行随后投影的图不能成为跳空栏的理由。
    record Wrap(float skip, float priorSide, float minimum, RowPlacement row,
                List<Region> pending, SidePlacement.Projection projection) {
        static Wrap table(RowPlacement row, List<Region> pending) {
            return new Wrap(row.skip(), row.skip(), 0, row, pending, SidePlacement.Projection.EMPTY);
        }

        static Wrap text(AnchorLineSpace entry, float above, float side, float minimum,
                         List<Region> pending, SidePlacement.Projection projection) {
            return new Wrap(above + side, entry.paid().height() + side, minimum, null, pending, projection);
        }

        boolean blockedAtStart(float need, float room) {
            return priorSide > 0 && nearestLayoutUnit(need) <= nearestLayoutUnit(room + priorSide);
        }
    }
    record Limits(float bottom, float gapBottom, boolean skipFirstColumn) {}
    // 表内引用与整表一起落在纸面。只试正文到表的来源位置，不把引用所在行再拼到正文下方。
    record Prefix(String key, Table detached, float top) {
        boolean includes(Band line) {
            return line.box().notes().stream().anyMatch(note -> key.equals(note.key()));
        }

        // 段后距属于引用行。不能把这段留白从所有栏重复扣除。
        float room(Band last, float at, float available) {
            if (detached != null || !includes(last)) return available;
            return Math.min(available, top - at - RowNotes.trailing(last));
        }

        boolean atAnchor(Band line) {
            return detached != null && PdfTables.owner(line) == detached;
        }
    }

    private record Usage(float height, boolean skipFirstColumn, float shortest, double next) {
        static Usage overflow(float shortest, double next) {
            return new Usage(Float.POSITIVE_INFINITY, false, shortest, next);
        }
        boolean fits() { return Float.isFinite(height); }
    }

    Limits fit(PageRows rows, int offset, int end, int count, float low, float high,
               boolean wholeGrid, boolean capAfter) throws IOException {
        var index = rows.index;
        var groups = rows.groups();
        // 独立均栏的尾注不参与前段试高。同页连接和脚注定位仍按相同的原稿索引查找。
        var lines = end == rows.lines().size() ? rows.lines() : rows.lines().subList(0, end);
        if (prefix != null) {
            high = Math.min(high, prefix.top() - area.base());
            if (high <= 0) return null;
        }
        boolean stepped = !wholeGrid && prefix == null && lineSteps(lines, offset, index);
        var fit = usage(lines, offset, index, groups, count, high, wholeGrid, stepped);
        if (!fit.fits()) return null;
        float total = fit.height();
        stepped &= Float.isFinite(fit.shortest()) && fit.shortest() > 0;
        if (stepped) {
            // 按完整试排的最短正文行距，将均高向下对齐到整行。表行只占高度。
            double pitch = fit.shortest();
            double target = Math.max(0, Math.floor(total / count / pitch) * pitch);
            while (target < high) {
                var trial = usage(lines, offset, index, groups, count, target, false, true);
                if (trial.fits()) {
                    high = (float) target;
                    fit = trial;
                    break;
                }
                // 仅已排入的正文行能决定下次增量，未排入的短尾行不能压低步长。
                double step = Math.max(12, Float.isFinite(trial.shortest()) ? trial.shortest() : pitch);
                // 按同一步长跳到首个可能变化的位置之前。仍不可表示更高试排值时保留已通过的上界。
                double next = target + Math.max(1, Math.floor((trial.next() - target) / step)) * step;
                if (!(next > target)) break;
                target = next;
            }
        } else {
            for (int n = 0; n < 18 && high - low > .01f; n++) {
                float mid = (low + high) / 2;
                var trial = usage(lines, offset, index, groups, count, mid, wholeGrid, false);
                if (trial.fits()) {
                    high = mid;
                    fit = trial;
                } else low = mid;
            }
        }
        // 旧版自然平衡等宽栏时，栏末空白最多补到试排均高。
        float average = total / count;
        float gapBottom = capAfter && average + .01f >= high ? area.base() + average : Float.POSITIVE_INFINITY;
        // 整行求解已精确到版式单位，不能再补连续二分的收敛余量。
        float bottom = area.base() + high + (stepped ? 0 : .01f);
        return new Limits(prefix == null ? bottom : Math.min(bottom, prefix.top()), gapBottom, fit.skipFirstColumn());
    }

    private boolean lineSteps(List<Band> lines, int offset, BodyIndex index) {
        // 只有整行固定框时，文字仍保留既有行宽和行距。按行距均栏可避免一缇的避让余量改变断栏行。
        if (index.legacy || index.variableWidth || wrapping != null && !wrapping.wholeLines()) return false;
        boolean mixed = index.blocks.stream().anyMatch(Table.class::isInstance);
        boolean body = !mixed;
        for (var block : index.blocks) {
            if (block instanceof Table table && table.position() != null) return false;
            if (block instanceof Paragraph p && (p.style().grid() > 0
                    || mixed && p.inlines().stream().anyMatch(DrawingRun.class::isInstance))) return false;
        }
        for (int i = offset; i < lines.size(); i++) {
            Band line = lines.get(i);
            if (!line.box().notes().isEmpty() || !line.box().wraps().isEmpty()) return false;
            // 表行按自身高度参与试排，不提供正文行距。表尾分节空段不能单独决定分栏步长。
            if (mixed) {
                var source = index.binding(line);
                if (source == null) continue;
                if (!body) body = source.paragraph().inlines().stream()
                        .anyMatch(item -> item instanceof Text text && !text.value().isBlank());
            }
            // 同页链只影响断点，行距按相邻基线的步长计。栏末可免去的下方留白只影响能否接纳。
            if (line.columnStart() != null || mixed && (line.keepNext() || line.fitHeight() != line.box().height())) return false;
        }
        return body;
    }

    private Usage usage(List<Band> lines, int offset, BodyIndex index, RowGroups groups,
                        int count, double target, boolean wholeGrid, boolean stepped) throws IOException {
        float shortest = Float.POSITIVE_INFINITY;
        double next = Double.POSITIVE_INFINITY;
        Band splitAfter = groups.splitAfter();
        // 浮表与侧绕图会改变实际断点。每次试高只替换候选自己的未消费后缀。
        boolean reflow = wrapping != null && (wrapping.start().sides().hasTableArea()
                || !wrapping.start().margins().isEmpty() || index.hasSideWrap);
        if (index.variableSize() || reflow) {
            var trial = new BodyIndex.Trial(index, lines, offset);
            index = trial.index;
            lines = trial;
            groups = new RowGroups(lines, index);
        }
        float netHeight = index.paragraphHeight(paper, capacity);
        int column = firstColumn, columnStart = offset;
        double height = area.height(column, target);
        var window = wrapping == null ? null : wrapping.start().trial();
        RowPlacement.Lane lane = null;
        boolean skipFirstColumn = false;
        // 整行高乘以行数与逐行累加须在同一精度比较。长栏的浮点误差会使末行多占一个高度单位。
        double used = 0, total = 0;
        float after = gap;
        boolean reached = prefix == null;
        RowBreak boundary = RowBreak.NONE;
        for (int i = offset; i < lines.size(); i++) {
            if (prefix != null && prefix.atAnchor(lines.get(i))) {
                reached = true;
                break;
            }
            boolean first = i == offset && offset > 0;
            boolean move = boundary.advance() == Break.COLUMN;
            Wrap wrap = null;
            while (true) {
                if (move) {
                    wrap = null;
                    if (column + 1 >= firstColumn + count) return Usage.overflow(shortest, next);
                    if (window != null) window.sides().leaveColumn();
                    column++;
                    columnStart = i;
                    total += Math.min(height, used + after);
                    height = area.height(column, target);
                    used = 0;
                    first = true;
                    move = false;
                }
                groups.resize(i, columns.width(paper, column), netHeight, null, refit);
                Band original = groups.forPage(paper, capacity).resolve(lines.get(i));
                Band line = first ? groups.resolve(original.atStart()) : original;
                float before;
                if (i == 0) before = line.remainingBefore(index.previousAfter);
                else if (!first) before = index.entryGap(lines, i, line, after, (float) (height - used));
                else before = boundary.columnBefore(index, lines.get(i), after, i > offset && insidePage, capacity);
                var source = reflow ? index.binding(lines.get(i)) : null;
                if (wrap == null && source != null && (first || source.ordinal() == 0 && !source.paragraph().sideWrap())) {
                    float top = area.top(column);
                    float y = (float) (top + used);
                    float preceding = source.ordinal() > 0 ? 0 : FloatingTables.TextGap.unpaid(before, first ? 0 : after);
                    var zones = window.textZones(column, y, index.wrapsMargins(source));
                    var space = new ParagraphPlan.Space(columns.width(paper, column), zones, y + before, preceding,
                            (float) (top + height));
                    if (!source.fits(space)) {
                        groups.replace(i, refit.measure(index, source, space, netHeight));
                        original = groups.forPage(paper, capacity).resolve(lines.get(i));
                        line = first ? groups.resolve(original.atStart()) : original;
                        source = index.binding(lines.get(i));
                    }
                }
                // 续排表格的上边框可能从半线宽变成整线宽。整组放不下整页时退回逐行布局。
                var group = groups.entry(i, columnStart);
                if (i == columnStart && !insidePage) group = group.opening(capacity);
                float need = group.columnHeight(wholeGrid) + (line.box().height() - original.box().height());
                var policy = line.keepNext() ? groups.policy(i, splitAfter, group,
                        new RowGroups.Column(columnStart, i == columnStart && !insidePage, capacity, columns, paper, column),
                        refit) : RowGroups.Policy.TOGETHER;
                boolean advance = policy == RowGroups.Policy.NEXT_WIDER;
                boolean split = policy == RowGroups.Policy.SEPARATE;
                boolean individual = split || groups.insideBlock(i, group);
                boolean one = need > capacity || individual;
                if (one) need = line.fitHeight();
                if (split && used == 0 && !groups.fitsPart(i, (float) height - before)
                        && groups.fitsPart(i, capacity)) return Usage.overflow(shortest, target);
                float room = (float) (height - used - before);
                if (!advance && wrapping != null) {
                    float top = area.top(column);
                    float at = (float) (top + used);
                    if (wrap == null) {
                        var keep = !individual && line.keepNext() && group.height() <= capacity
                                ? Keep.of(lines, i, group, need) : new Keep(need, List.of());
                        wrap = wrapping.measure().check(window, index, lines.get(i), line, keep, before,
                                column, at, first ? 0 : after, (float) (top + height), lane, first);
                        // 图已定位，净宽改变时须用实际重断的后缀求组高和引用位置。换栏才丢弃本次投影。
                        var projection = wrap.projection();
                        if (source != null && projection.space() != null && !source.fits(projection.space())) {
                            var plan = projection.measured();
                            if (plan == null) plan = refit.measure(index, source, projection.space(), netHeight);
                            groups.replace(i, plan);
                            groups.forPage(paper, capacity);
                            continue;
                        }
                    }
                    var placed = wrap.row();
                    room = placed != null ? placed.space(at + before) : room - wrap.skip();
                    before += wrap.skip();
                    if (line.keepNext() && !individual)
                        room = groups.room(i, group, new RowGroups.Position(window, column, at + before), room);
                    need = Math.max(need, wrap.minimum() - wrap.skip());
                }
                if (prefix != null) room = prefix.room(one ? line : group.last(), (float) (area.top(column) + used) + before, room);
                boolean fresh = used == 0 && !insidePage;
                if (!advance && nearestLayoutUnit(need) <= nearestLayoutUnit(room)
                        && (fresh || !groups.moveAtBottom(i, columnStart, group, split, room))
                        && !(used > 0 && !split && groups.moveParagraphs(i, room, capacity))) {
                    if (wrap != null) {
                        // 只有放入本栏的锚点影响后续行。失败候选换栏后用新的参照重新定位。
                        window.obstacles().addAll(wrap.pending());
                        var frame = FramedParagraphs.wrapping(line.box());
                        // 整节试排已包含固定框。仅排到脚注引用时，仍以实际接纳的锚点为界。
                        if (frame != null && (frame.followsText() || prefix != null))
                            window.sides().commit(frame, column, (float) (area.top(column) + used) + before);
                        window.sides().accept(wrap.projection().paragraph());
                        for (var pic : wrap.projection().pictures()) window.sides().commit(pic, column);
                        lane = wrap.row() == null ? null : wrap.row().lane();
                    }
                    if (stepped && index.binding(lines.get(i)) != null) shortest = Math.min(shortest, line.box().height());
                    used += (double) before + line.box().height();
                    splitAfter = split ? lines.get(i) : null;
                    float previous = i == 0 ? index.previousAfter : after;
                    boundary = RowBreak.after(line, previous);
                    after = RowBreak.trailing(line, previous);
                    break;
                }
                // 本栏未接纳的行要在此位置放下，至少要容纳它的段前距和整组高度。
                // 记录各栏最早可能改变落点的高度，略向下取值以覆盖比较时的取整。
                if (stepped) {
                    float required = nearestLayoutUnit(need);
                    double threshold = ((double) required + Math.nextDown(required)) / 2;
                    next = Math.min(next, used + before + threshold);
                }
                // 仅在明确移入宽栏或上节侧绕图挡住栏首时允许跳过空栏。
                if (!advance && (first || i == 0 && insidePage) && (wrap == null || !wrap.blockedAtStart(need, room)))
                    return Usage.overflow(shortest, next);
                if (i == 0) skipFirstColumn = true;
                move = true;
            }
            // 变宽后，同一个引用可能移入另一行。保留整段来源供重排，仅以实际接纳的引用结束前缀。
            if (prefix != null && prefix.includes(lines.get(i))) {
                reached = true;
                break;
            }
        }
        if (!reached) return Usage.overflow(shortest, next);
        float extent = (float) (total + (used >= height ? used + after : Math.min(height, used + after)));
        return new Usage(extent, skipFirstColumn, shortest, next);
    }
}

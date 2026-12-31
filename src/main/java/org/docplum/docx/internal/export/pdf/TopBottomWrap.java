package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.LineAnchor;
import org.docplum.docx.internal.export.pdf.PdfLayout.Placed;
import org.docplum.docx.internal.layout.floating.AnchorPosition;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.Columns;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

/** 整栏避让。候选图可能改变前面行的栏位，只有锚点也放得下才能提交回排。 */
record TopBottomWrap(Columns columns, Paper paper, float top, float bottom, boolean legacy) {
    record Region(float top, float bottom, float left, float right, Drawing drawing, Point origin) {
        Region(float top, float bottom, float left, float right) {
            this(top, bottom, left, right, null, null);
        }
        float pictureBottom() {
            return bottom - drawing.anchor().wrap().bottom() - drawing.wrapInsets().bottom();
        }
        boolean fixed() {
            return fixed(drawing);
        }
        static boolean fixed(Drawing drawing) {
            String axis = drawing.anchor().y().relative();
            return axis.equals("page") || axis.equals("margin");
        }
        boolean crosses(float x, float width) {
            return right > x && left < x + width;
        }
    }

    record Positions(List<Region> regions, Map<Drawing, Float> references) {
        static final Positions EMPTY = new Positions(List.of(), Map.of());

        float reference(Drawing drawing, float original) {
            return references.getOrDefault(drawing, original);
        }
    }

    // 行首及回伸到上方的图可能使前文回排，不套用本行正偏移的次序。
    private static boolean followsLine(Drawing drawing) {
        var y = drawing.anchor().y();
        return y.relative().equals("line") && y.align().isEmpty() && y.offset() > 0;
    }

    private static float topSpace(Drawing drawing) {
        return drawing.anchor().wrap().top() + drawing.wrapInsets().top();
    }

    private static boolean belowLine(Drawing drawing, float extent) {
        return drawing.anchor().y().offset() - topSpace(drawing) + .01f >= extent;
    }

    // 侧绕图不参与通栏图的移位。与行相交且在首个障碍前的图已就位，其余行锚使用最终起点。
    private static Map<Drawing, Float> sideOrigins(Paragraph paragraph, Drawing first, float origin,
                                                  float end, float extent) {
        if (first == null || paragraph == null || !paragraph.sideWrap()) return Map.of();
        var references = new IdentityHashMap<Drawing, Float>();
        boolean prior = true;
        for (var item : paragraph.inlines()) {
            if (!(item instanceof DrawingRun run)) continue;
            var drawing = run.drawing();
            if (drawing == first) prior = false;
            if (drawing.sideWrap() && followsLine(drawing)) {
                references.put(drawing, prior && !belowLine(drawing, extent) ? origin : end);
            }
        }
        return references;
    }

    // 现代版先按文档顺序处理与本行相交的锚点。上下环绕图推迟行起点，不移动自身。
    // 原本放得下本行的行相对图，等起点确定后再定位。每张图只定位一次。
    Positions positions(AnchorPosition.Frame frame, Box box, int column, float origin, float extra, Paragraph paragraph) {
        var result = new ArrayList<Region>();
        Drawing first = null;
        float height = box.fitHeight(), current = origin, extent = height + extra;
        List<LineAnchor> later = List.of();
        for (var mark : box.wraps()) {
            var drawing = mark.drawing();
            var anchor = drawing.anchor();
            if (anchor.wrap() == null) continue;
            boolean line = !legacy && followsLine(drawing);
            if (line && box.wraps().size() > 1 && belowLine(drawing, extent)) {
                if (later.isEmpty()) later = new ArrayList<>();
                later.add(mark);
                continue;
            }
            Region region = position(frame, mark, column, line ? current : origin, height);
            // 零高横线仍绘制。只在有环绕距离时占行。
            if (region.top() >= region.bottom()) continue;
            // 新版段落图放不下时先试下一栏。上方留白越过栏首时，前一栏仍可接排文字。
            if (!legacy && column + 1 < columns.count() && box.wraps().size() == 1
                    && anchor.y().relative().equals("paragraph") && region.origin() != null
                    && region.pictureBottom() > bottom + .01f) {
                var next = position(frame, mark, column + 1, top, height);
                if (next.top() < top && next.pictureBottom() <= bottom + .01f) region = next;
            }
            result.add(region);
            if (!legacy && region.origin() != null && (line || !anchor.y().relative().equals("line"))
                    && region.crosses(columns.left(paper, column), columns.width(paper, column))
                    && region.bottom() > current && region.top() + .01f - current < extent) {
                current = region.bottom();
                if (first == null) first = drawing;
            }
        }
        for (var mark : later) {
            var region = position(frame, mark, column, current, height);
            if (region.top() < region.bottom()) result.add(region);
        }
        return new Positions(result, sideOrigins(paragraph, first, origin, current, extent));
    }

    private Region position(AnchorPosition.Frame frame, LineAnchor mark, int column, float origin, float height) {
        var drawing = mark.drawing();
        var anchor = drawing.anchor();
        float x = columns.left(paper, column), width = columns.width(paper, column);
        boolean dynamic = anchor.x().relative().equals("character") && !Float.isFinite(mark.cursor());
        float cursor = x + (dynamic ? 0 : mark.cursor());
        var pad = drawing.wrapInsets();
        float above = topSpace(drawing);
        float below = drawing.height() + anchor.wrap().bottom() + pad.bottom();
        // 正偏移可以收短到行下沿。留给行本身和图上距的空间不能被收回。
        var point = frame.origin(drawing, x, width, cursor, origin, mark.style(), 0, origin + height + above);
        return new Region(point.y() - above, point.y() + below,
                point.x(), point.x() + drawing.width(), drawing, dynamic ? null : point);
    }

    // 新版允许图顶落在行距的下留白或段后距内。行本身的推进量和下一行的段距折抵不变。
    float pictureHeight(Box box, float after) {
        return legacy ? box.height() + after : box.fitHeight();
    }

    record Keep(float height, List<Band> rest) {
        static final Keep NONE = new Keep(0, List.of());

        static Keep of(List<Band> lines, int i, RowGroups.Group group, float height) {
            // 表格和脚注另有拆分与预留规则，仍按原组高避让。
            if (group.linkedRows() || group.firstNote() != null || group.end() > lines.size()) {
                return new Keep(height, List.of());
            }
            return new Keep(height, lines.subList(i + 1, group.end()));
        }
    }

    float clearance(List<Region> committed, List<Region> pending, Band line, Keep keep,
                    float before, int column, float y, float after) {
        if (pending.isEmpty() && committed.isEmpty()) return 0;
        float left = columns.left(paper, column), width = columns.width(paper, column);
        var regions = committed.isEmpty() && pending.size() == 1 ? pending
                : Stream.concat(committed.stream(), pending.stream()).sorted(Comparator.comparingDouble(Region::top)).toList();
        if (keep.rest().isEmpty() || legacy || committed.stream().noneMatch(r -> r.drawing() != null)) {
            return skip(regions, left, width, y, before, after, line, keep.height(), keep.height());
        }
        // 与下段同页允许组内跨过图片。逐行试放至栏底，放不下时仍为整组找连续空间。
        float first = skip(regions, left, width, y, before, after, line, keep.height(), 0);
        float top = y + before + first;
        Band prior = line;
        for (var row : keep.rest()) {
            float gap = row.gapAfter(prior.after());
            float cursor = top + prior.box().height();
            top = cursor + gap + skip(regions, left, width, cursor, gap, prior.after(), row, 0, 0);
            if (nearestLayoutUnit(top + row.fitHeight()) > nearestLayoutUnit(bottom)) {
                return skip(regions, left, width, y, before, after, line, keep.height(), keep.height());
            }
            prior = row;
        }
        return first;
    }

    // 段后距已计入上一行与本行的间隔，避让时只在图下补齐未覆盖的段前距。
    private float skip(List<Region> regions, float left, float width, float y, float before, float after,
                       Band line, float minimum, float pictureMinimum) {
        float start = y + Math.min(after, before), next = start;
        float full = Math.max(minimum, line.box().height() + line.after());
        float picture = Math.max(pictureMinimum, pictureHeight(line.box(), line.after()));
        float remaining = Math.max(0, before - after);
        float restored = 0;
        for (var region : regions) {
            if (region.bottom() <= y || !region.crosses(left, width)) continue;
            // 浮表及跨栏侧绕仍要求整行放下。只有两类占高都够时才能跳过更低的障碍。
            float available = region.top() + .01f - next - remaining;
            if (Math.max(full, picture) <= available) break;
            if ((region.drawing() == null ? full : picture) <= available) continue;
            // 栏首已省略的段前距，在固定图下重新起段时恢复。继续检查其余图时也计入这一段距。
            if (region.drawing() != null && region.fixed() && region.bottom() > next && before == 0 && after == 0) {
                restored = Math.max(0, line.before());
                remaining = restored;
            }
            next = Math.max(next, region.bottom());
        }
        return next - start + restored;
    }

    record Cursor(int column, float y, float after) {}
    record Plan(List<Placed> rows, float y, float previousBottom, int column, int columnStart) {
        static final Plan ADVANCE = new Plan(List.of(), 0, 0, -1, -1);
    }
    @FunctionalInterface interface Rewrap {
        Box at(Band line, float y) throws IOException;
    }

    // 纸面图可以影响整页。段落图只影响与原图框相交、可独立移动的连续文字。
    private int firstAffected(List<Placed> placed, List<Band> lines, int at, BodyIndex index, int block,
                              int column, Region region) {
        float left = columns.left(paper, column);
        if (!region.crosses(left, columns.width(paper, column))) return placed.size();
        float edge = legacy ? Math.round(region.top() * 20) / 20f : region.top();
        int first = placed.size();
        for (int j = block - 1; j >= 0 && first > 0 && at > 0; j--) {
            if (!(index.blocks.get(j) instanceof Paragraph p) || p.style().floatingFrame()
                    || p.inlines().stream().anyMatch(item -> item instanceof DrawingRun)) break;
            for (int n = 0; n < index.count(j) && first > 0 && at > 0; n++) {
                var prior = placed.get(first - 1);
                var row = lines.get(--at);
                float bottom = prior.y() + pictureHeight(prior.box(), row.after());
                if (prior.x() != left || nearestLayoutUnit(bottom) <= nearestLayoutUnit(edge)) return first;
                if (prior.box() != row.box() || !prior.box().notes().isEmpty()) return placed.size();
                first--;
            }
        }
        return first;
    }

    // 只提交能逐行对应的正文。表格、脚注和异宽栏需要重新断行，不能只移动坐标。
    Plan project(List<Placed> placed, List<Band> lines, int at, Cursor current, float before,
                 List<Region> pending, Rewrap rewrap, BodyIndex index, Integer paragraph) throws IOException {
        if (placed.isEmpty()) return null;
        int anchorIndex = at, anchorColumn = current.column(), first = 0;
        boolean relative = pending.size() == 1 && Lists.first(pending).drawing().anchor().y().relative().equals("paragraph");
        if (relative) {
            var region = Lists.first(pending);
            if (paragraph == null || rewrap != null || region.origin() == null
                    || nearestLayoutUnit(current.y() + before + lines.get(at).fitHeight()) > nearestLayoutUnit(bottom)
                    || !legacy && region.pictureBottom() > bottom + .01f) return null;
            first = firstAffected(placed, lines, at, index, paragraph, anchorColumn, region);
            // 新版只在图与前文相交时允许图文分栏，旧版图可留在下页边距、仅文字跨栏。
            if (first == placed.size()) {
                if (!legacy || anchorColumn + 1 >= columns.count()) return null;
            } else if (region.bottom() <= placed.get(first).y()) return null;
        } else if (pending.stream().anyMatch(r -> !r.fixed())) return null;
        Band[] rows = new Band[placed.size()];
        for (int i = rows.length - 1; i >= first; i--) {
            var box = placed.get(i).box();
            while (at > 0 && lines.get(at - 1).leadingBreak() && lines.get(at - 1).box() != box) at--;
            if (box.height() == 0) {
                if (at > 0 && lines.get(at - 1).box() == box) at--;
                continue;
            }
            if (at == 0 || lines.get(--at).box() != box || lines.get(at).splitter() != null
                    || box.painter() instanceof FramedParagraphs || !box.notes().isEmpty()) return null;
            rows[i] = lines.get(at);
        }
        int column = relative ? anchorColumn : 0, source = column, start = -1;
        float cursor = relative ? current.y() : top;
        if (relative && first < rows.length) cursor = placed.get(first).y();
        float sourceY = cursor, after = first == rows.length ? current.after() : 0, used = top;
        ArrayList<Placed> moved = null;
        for (int i = first; i < rows.length; i++) {
            Band row = rows[i];
            if (row == null) continue;
            var old = placed.get(i);
            while (source <= anchorColumn && old.x() != columns.left(paper, source)) {
                source++;
                sourceY = top;
            }
            if (source > anchorColumn) return null;
            // 显式换栏是下一行的起始栏下限，自动换栏则可能已由前面的溢出行占用。
            if (column < source) {
                used = Math.max(used, cursor + after);
                column = source;
                cursor = top;
                after = 0;
            }
            float gap = old.y() - sourceY;
            var box = old.box();
            sourceY = old.y() + box.height();
            float y = relative && i == first ? Lists.first(pending).bottom()
                    : cursor + gap + clearance(List.of(), pending, row, Keep.NONE, gap, column, cursor, after);
            // 已提交且不受图片影响的行不再用本次试排的栏底复判。
            if (column == source && Math.abs(y - old.y()) <= .01f) {
                cursor = sourceY;
                after = row.after();
                continue;
            }
            if (nearestLayoutUnit(y + row.fitHeight()) > nearestLayoutUnit(bottom)) {
                if (column == (relative ? columns.count() - 1 : anchorColumn)) return Plan.ADVANCE;
                if (row.keepNext() || columns.width(paper, column) != columns.width(paper, column + 1)) return null;
                used = Math.max(used, cursor + after);
                column++;
                start = anchorIndex - (rows.length - i);
                y = top + clearance(List.of(), pending, row, Keep.NONE, 0, column, top, 0);
                if (nearestLayoutUnit(y + row.fitHeight()) > nearestLayoutUnit(bottom)) return Plan.ADVANCE;
            }
            if (rewrap != null) {
                box = rewrap.at(row, y);
                if (box == null) return Plan.ADVANCE;
            }
            if (moved == null) moved = new ArrayList<>(placed);
            moved.set(i, new Placed(box, columns.left(paper, column), y, old.before(), column, box == old.box() ? old.clearance() : 0));
            cursor = y + box.height();
            after = row.after();
        }
        if (moved == null && first < rows.length) return null;
        if (column < anchorColumn) {
            column = anchorColumn;
            used = Math.max(used, cursor + after);
            cursor = top;
        }
        // 图留在原栏时，最后一行前文可能正好写到栏底，锚点首行从等宽后栏开始。
        if (relative) {
            var anchor = lines.get(anchorIndex);
            float skip = clearance(List.of(), pending, anchor, Keep.NONE, before, column, cursor, after);
            if (nearestLayoutUnit(cursor + before + skip + anchor.fitHeight()) > nearestLayoutUnit(bottom)) {
                if (column + 1 == columns.count()) return Plan.ADVANCE;
                if (columns.width(paper, column) != columns.width(paper, column + 1)) return null;
                used = Math.max(used, cursor + after);
                column++;
                start = anchorIndex;
                cursor = top;
            }
        }
        if (moved == null && column == anchorColumn) return null;
        return new Plan(moved == null ? List.of() : moved, cursor, used, column, start);
    }
}

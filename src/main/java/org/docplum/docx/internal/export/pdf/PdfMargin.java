package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.Placed;
import org.docplum.docx.internal.layout.floating.AnchorPosition;
import org.docplum.docx.internal.layout.floating.TextWrap;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.Paper;

import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.export.pdf.PdfLayout.stack;
import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

/** 同一可用高度下的整行内容、浮动对象和纸面排除区。只有最终选中的结果才影响正文。 */
record PdfMargin(Box box, List<Band> lines, int count, Sources sources, List<Exclusion> zones) {
    // 锚点命中和整块接纳共用同一批行号。重选可用高度时保留，重新断行时另建。
    static final class Sources implements Band.Target {
        private final int[] firstLine;

        Sources(int blocks) { firstLine = new int[blocks]; }

        @Override public void startBlock(int block, int row) { firstLine[block] = row; }
    }

    // 矩形浮表没有图形的 wrap 属性。保留它的锚点来源，防止后面的随文表反过来推动自己的起点。
    private record TableArea(Exclusion zone, int source, boolean followsText) {}

    record Projection(List<Exclusion> text, List<TableArea> tables) {
        static final Projection EMPTY = new Projection(List.of(), List.of());

        // 整表按首行外框避让。侧面放得下时，所有行一起平移并保留原宽。
        void placeTable(int index, Table table, List<Band> rows, float width, float extent, float y, float gap) {
            var bounds = new ArrayList<Exclusion>();
            for (var zone : text) if (zone.wrap() != null) bounds.add(zone.tableBounds());
            for (var area : tables) if (!area.followsText() || area.source() < index) bounds.add(area.zone());
            if (bounds.isEmpty()) return;
            var first = Lists.first(rows);
            var span = TextWrap.available(bounds, width, y + Math.max(gap, first.before()),
                    first.box().height(), 0, extent, false, 0, 0);
            float dx = 0;
            if (span.width() < width) {
                float left = table.alignedOffset(width, extent, Lists.first(table.rows()).alignment());
                dx = Numbers.clamp(left, span.x(), span.x() + Math.max(0, span.width() - extent)) - left;
            }
            if (dx == 0 && span.skip() == 0) return;
            int count = dx == 0 ? 1 : rows.size();
            for (int i = 0; i < count; i++) {
                var row = rows.get(i);
                rows.set(i, row.withBox(row.box().offset(dx, i == 0 ? span.skip() : 0)));
            }
        }
    }

    // 用同一位置登记绘制对象和绕排区域。版心以外的上下环绕图不挤正文，
    // 但纸面的实际占位不能丢，否则伸入页边的表格会与它重叠。
    static final class Anchors {
        private final List<Placed> drawings = new ArrayList<>();
        private final List<Exclusion> outside = new ArrayList<>();
        private final List<Exclusion> wrap = new ArrayList<>();

        private final List<TableArea> tables = new ArrayList<>();

        Projection projected(float width) {
            return new Projection(wrap.stream().map(z -> z.across(0, width)).toList(), List.copyOf(tables));
        }

        void frame(Exclusion zone) { wrap.add(zone); }

        void table(Placed table, Exclusion zone, int source, boolean followsText) {
            drawings.add(table);
            tables.add(new TableArea(zone, source, followsText));
            wrap.add(zone);
        }

        Exclusion picture(Drawing d, float x, float y, boolean header, float width) {
            drawings.add(new Placed(Box.positioned(d), x, y));
            var zone = Exclusion.of(d, x, y);
            if (header && !d.sideWrap() && !d.anchor().order().vml() && !zone.intersectsX(0, width)) outside.add(zone);
            else wrap.add(zone);
            return zone;
        }
    }

    private record Anchored(Box flow, Anchors objects) implements PdfLayout.Painter {
        @Override public void draw(PdfCanvas canvas, float x, float y) throws IOException {
            flow.draw(canvas, x, y);
            for (var item : objects.drawings) item.draw(canvas, x, y);
        }
    }

    boolean wrapped() { return box.painter() instanceof Anchored; }
    boolean clipped() { return count < lines.size(); }

    boolean acceptsBlock(int block) { return !clipped() || sources.firstLine[block] < count; }

    // 页眉先按文档给出的版心试排，接纳的高度决定实际版心。相对版心的图随之重定位，
    // 此后重算图旁文字和最终障碍时，不再把这次重排的结果反馈到同一个参照系。
    static final class Header {
        private final Paper paper;
        private final boolean relative;
        private float accepted = Float.NaN;

        Header(Paper paper, boolean relative) {
            this.paper = paper;
            this.relative = relative;
        }

        float height(float measured, boolean first) {
            if (!relative || first) return measured;
            if (Float.isNaN(accepted)) accepted = measured;
            return accepted;
        }

        float bodyTop(float occupied, boolean first) {
            return relative && first ? paper.top() : paper.bodyMargin(true, occupied);
        }
    }

    // 固定在纸面底部的通栏表与页脚末行相交时，向上给相交部分留空。
    // 若改为把末行排到纸外，下一轮反推原点又会使相交消失，导致占高来回变化。
    static float footerLift(Exclusion zone, float width, float height) {
        return zone.spansColumn(width) && zone.bottom() > 0 ? Math.max(0, height - zone.top()) : 0;
    }

    // 固定在纸上的图与锚点段只按初始页脚原点求一次相交。以新原点重排时图不跟随文字移动。
    static float footerLift(Paper paper, PdfLines text, Paragraph p, Drawing d, Exclusion zone,
                            float at, float end, float occupied) throws IOException {
        if (zone.top() >= end - .01f || zone.bottom() <= at + .01f) return 0;
        if (d.sideWrap() && !text.blockedBy(p, paper.textWidth(), paper.height(), zone, at, end)) return 0;
        float above = end - zone.top();
        float below = zone.bottom() - at;
        // 只有整行都固定在纸面上才能借用边距。随段移动的图即使无环绕，也依赖本行的落点。
        if (p.anchorMark() && p.inlines().stream().noneMatch(item ->
                item instanceof DrawingRun run && AnchorPosition.followsText(run.drawing()))) {
            float margin = paper.bodyMargin(false, occupied);
            return Math.max(0, margin - paper.footer() - occupied) + below;
        }
        // 侧绕时先为图上方让出一行。上下环绕若图下放不下则同样上移，否则保留图下的位置。
        return d.sideWrap() || below > paper.footer() && above > below ? above : below;
    }

    static float footerTop(Paper paper, float occupied) {
        return paper.height() - paper.footer() - occupied;
    }

    private static Rectangle2D bounds(Exclusion zone) {
        return new Rectangle2D.Float(zone.left(), zone.top(), zone.right() - zone.left(), zone.bottom() - zone.top());
    }

    private boolean collect(PdfFonts fonts, float left, float y, List<Rectangle2D> ink, boolean protectText) {
        var flow = box;
        if (box.painter() instanceof Anchored a) {
            flow = a.flow;
            for (var zone : a.objects.outside) ink.add(bounds(zone.translated(left, y)));
        }
        if (clipped() || !(flow.painter() instanceof PdfLayout.Stack stack)) return false;
        for (var zone : zones) ink.add(bounds(zone));
        for (var p : stack.items()) {
            var item = TextLine.bounds(fonts, p.box(), left + p.x(), y + p.y(), Double.NEGATIVE_INFINITY, protectText);
            if (item == null) return false;
            if (!item.isEmpty()) ink.add(item);
        }
        return true;
    }

    enum Clearance {
        CLOSED, COLUMN_BOTTOM, PAGE_MARGINS;
        boolean below() { return this != CLOSED; }
    }

    // 版心的排除区会在投影前裁剪。整行试借下边距时仍须看原始纸面，包括伸到页脚旁的页眉图。
    record Floor(Paper paper, Pair margins, PdfFonts fonts, PdfBorders.Page frame) {
        // 跨栏对象能同时伸进上、下页边。零流高的页边浮图也有纸面范围。
        Clearance clearance(boolean columnOpen, boolean pageWithoutNotes) {
            if (!columnOpen) return Clearance.CLOSED;
            boolean clear = pageWithoutNotes && frame == null
                    && margins.header.lines.isEmpty() && !margins.header.wrapped()
                    && margins.footer.lines.isEmpty() && !margins.footer.wrapped();
            return clear ? Clearance.PAGE_MARGINS : Clearance.COLUMN_BOTTOM;
        }

        float edge() {
            float height = margins.footer.box.height();
            return height == 0 ? paper.height() : footerTop(paper, height);
        }

        // 仅以已确定位置的对象和可度量文字放宽纸面限制。仍须定位的内容保留原有分片方式。
        // 浮图需要一段连续净空。除轮廓外保留页脚当前字面的升部，不能把大写、小写之间的
        // 高度差借给图形。表格逐项核对实际笔迹，仍可利用各行左右的留白。
        boolean clearsPicture(float bottom) throws IOException {
            if (!Float.isFinite(bottom) || bottom > paper.height()) return false;
            var space = freeSpace(true);
            return space != null && bottom <= space.top();
        }

        FreeSpace freeSpace() throws IOException {
            return freeSpace(false);
        }

        private FreeSpace freeSpace(boolean protectText) throws IOException {
            if (margins.footer.wrapped()) return null;
            var ink = new ArrayList<Rectangle2D>();
            if (frame != null && !frame.collect(ink)
                    || !margins.header.collect(fonts, paper.left(), paper.header(), ink, false)
                    || !margins.footer.collect(fonts, paper.left(), edge(), ink, protectText)) return null;
            float start = margins.start(paper);
            ink.removeIf(area -> area.getMaxY() <= start);
            double top = paper.height();
            for (var area : ink) top = Math.min(top, area.getMinY());
            return new FreeSpace(fonts, paper.height(), ink, top);
        }
    }

    // 无页脚也要检查纸底。边线、底纹、字面分别判断，不能用一块大矩形填满空白的格子。
    record FreeSpace(PdfFonts fonts, float bottom, List<Rectangle2D> ink, double top) {
        boolean clear(Rectangle2D area) {
            if (area == null) return false;
            if (area.isEmpty()) return true;
            if (area.getMaxY() > bottom) return false;
            for (var mark : ink) if (area.intersects(mark)) return false;
            return true;
        }

        boolean clear(Box line, float x, float y) {
            return clear(TextLine.bounds(fonts, line, x, y, top, false));
        }
    }

    static PdfMargin rows(List<Band> bands, float available, Sources sources) {
        float y = 0, gap = 0;
        int count = 0;
        for (var band : bands) {
            float next = y + band.gapAfter(gap) + band.box().height();
            if (next > available + .01f) break;
            y = next;
            gap = band.after();
            count++;
        }
        var lines = stack(bands.subList(0, count));
        var box = lines.resized(Math.min(available, lines.height()), 0);
        return new PdfMargin(box, bands, count, sources, List.of());
    }

    PdfMargin placed(float left, float origin, float occupied, Anchors objects) {
        var content = new Box(occupied, new Anchored(box, objects),
                box.notes(), box.bookmarks(), 0, List.of(), Box.concat(box.requests(),
                objects.drawings.stream().flatMap(p -> p.box().requests().stream()).toList()));
        return new PdfMargin(content, lines, count, sources,
                objects.wrap.stream().map(z -> z.translated(left, origin)).toList());
    }

    // 初排用半页。现代版有余行时，从纸高扣掉另一侧的实际占高、外侧留白及正文必须占用的空间。
    // 另一侧已排完时不改变其高度。负页边距仍按文档明示的固定边界处理。
    private float capacity(Paper paper, boolean header, PdfMargin opposite, float reserve) {
        if (!clipped()) return paper.height() / 2;
        return Math.max(0, paper.height() - reserve - (header ? paper.header() : paper.footer())
                - paper.bodyMargin(!header, opposite.box.height()));
    }

    @FunctionalInterface interface Measure {
        PdfMargin at(boolean header, float capacity) throws IOException;
    }

    record Pair(PdfMargin header, PdfMargin footer) {
        boolean clipped() { return header.clipped() || footer.clipped(); }

        // 只有容量发生变化的绕排区域才需要重新取得锚点。普通文字保留初排的行、页域和绘制结果。
        boolean reflow() { return header.clipped() && header.wrapped() || footer.clipped() && footer.wrapped(); }

        static Pair initial(Paper paper, Measure layout) throws IOException {
            float half = paper.height() / 2;
            return new Pair(layout.at(true, half), layout.at(false, half));
        }

        // 两条重试路径共用同一分配顺序。先按原页脚给页眉让位，再用已选页眉决定页脚容量。
        Pair resize(Paper paper, float reserve, Measure layout) throws IOException {
            var top = layout.at(true, header.capacity(paper, true, footer, reserve));
            return new Pair(top, layout.at(false, footer.capacity(paper, false, top, reserve)));
        }

        Pair resize(Paper paper, float reserve) throws IOException {
            return resize(paper, reserve, (above, capacity) -> {
                var region = above ? header : footer;
                return region.clipped() ? rows(region.lines, capacity, region.sources) : region;
            });
        }

        float start(Paper paper) { return nearestLayoutUnit(paper.bodyMargin(true, header.box.height())); }
        float limit(Paper paper) { return nearestLayoutUnit(paper.height() - paper.bodyMargin(false, footer.box.height())); }

        // 页边图可能只挡住文字的一侧，甚至完全在版心之外。沿用正文的行框求交，只有必须向下避让
        // 且挤掉首行时才收回页边空间。先按最终原点投影，不能把页脚试排时的坐标留在正文。
        float blocked(Paper paper, float left, float width, float reserve) {
            if (header.zones.isEmpty() && footer.zones.isEmpty()) return 0;
            float top = start(paper), bottom = limit(paper);
            var zones = java.util.stream.Stream.concat(header.zones.stream(), footer.zones.stream())
                    .filter(z -> z.bottom() > top && z.top() < bottom && z.intersectsX(left, left + width))
                    .map(z -> z.inColumn(left, width)).toList();
            float skip = PageExclusions.sideGap(zones, width, top, reserve, 0, false);
            return top + skip + reserve > bottom + .01f ? skip : 0;
        }
    }
}

package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.FloatingTables.Candidate;
import org.docplum.docx.internal.export.pdf.FloatingTables.Footprint;
import org.docplum.docx.internal.export.pdf.FloatingTables.Layer;
import org.docplum.docx.internal.export.pdf.FloatingTables.Positioned;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.table.TablePosition;

import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.export.pdf.PdfLayout.stack;

/**
 * 一次试排中共享正文的浮表。每个成员同时提供源行数、已定位的绘制框和绕排区。
 * 前栏投影只约束正文，不属于本组。未接纳的试排不修改页面和源行。
 */
final class FloatingTableGroup {
    private final FloatingTables layout;
    private final Candidate first;
    private final float origin;
    private final float column;
    private final List<Footprint> layers = new ArrayList<>();
    private final List<Exclusion> zones;
    private final int prior;
    private final boolean besideTail;
    private int last;
    private int rows;
    private int between;
    private float wrapBottom;

    FloatingTableGroup(FloatingTables layout, Positioned placed, float origin, float column, float capacity,
                       List<Exclusion> prior) {
        this.layout = layout;
        this.origin = origin;
        this.column = column;
        this.prior = prior.size();
        zones = new ArrayList<>(prior);
        first = placed.table();
        var frame = first.frame();
        float y = placed.start().offset();
        add(placed.layer());

        var index = layout.index();
        var position = frame.table().position();
        // 已落栏的末片只贡献侧面避让。与它并排的独立表不再吸收下一张表或后文。
        besideTail = index.singleColumn != null && !first.full() && first.independentBody()
                && first.rows().notes().isEmpty() && !position.noOverlap()
                && layout.exclusions().besideTail(index.tail, frame.table(), region(), origin);
        if (besideTail || !position.y().align().isEmpty() || y + first.rows().height() > capacity + .01f) return;
        if (index.singleColumn == null) {
            if (index.legacy || first.previous() || origin + y + first.rows().height() > layout.bottom() + .01f
                    || !layout.sharesColumn(frame, first.rows(), column)) return;
        } else if (first.full() && (first.previous() || !first.rows().notes().isEmpty())) return;

        int start = first.first() + first.count();
        var next = layout.adjacent(start, frame.block(), position, region(), origin, first.preceding(), column, List.of());
        if (next == null) return;
        // 额外的连续表若与早先的成员相撞，整段扩展作废。已核实的第一对仍有效。
        add(next);
        for (var item : extension(start, next)) add(item);
    }

    private Exclusion region() { return zones.get(prior); }

    private void add(Layer item) {
        last = item.block();
        rows += item.rows();
        wrapBottom = layers.isEmpty() ? item.zone().bottom() : Math.max(wrapBottom, item.zone().bottom());
        layers.add(item.footprint());
        zones.add(item.zone());
    }

    private List<Layer> extension(int start, Layer second) {
        boolean multi = layout.index().singleColumn == null;
        if (!multi && (!first.textAnchor() || !first.full() && !second.zone().spansColumn(layout.width())))
            return List.of();
        var result = new ArrayList<Layer>();
        var previous = second;
        while (true) {
            int block = previous.block();
            start += previous.rows();
            if (start >= layout.lines().size()) break;
            Layer next;
            if (multi) {
                next = layout.adjacent(start, block, first.frame().table().position(), region(), origin, 0, column, List.of());
                if (next == null) break;
            } else {
                var anchor = position(block);
                if (!forward(anchor)) break;
                next = layout.adjacent(start, block, anchor, previous.zone(), origin, 0, column, List.of());
                if (next == null || next.block() != block + 1 || !forward(position(next.block()))) break;
                for (var area : areas()) if (area.intersects(next.zone())) return List.of();
                for (var item : result) if (item.zone().intersects(next.zone())) return List.of();
            }
            result.add(next);
            previous = next;
        }
        return result;
    }

    private TablePosition position(int block) {
        return ((Table) layout.index().blocks.get(block)).position();
    }

    private static boolean forward(TablePosition position) {
        return position.textOffset() && position.y().offset() >= 0;
    }

    // 双表间可能有一个原稿段落要吸收。多栏和连续表组中间只有表，直接从组尾接正文。
    int firstText(int fromBlock) {
        if (single()) return fromBlock;
        return layers.size() > 2 || layout.index().singleColumn == null ? last + 1 : fromBlock;
    }

    boolean single() { return layers.size() == 1; }
    boolean besideTail() { return besideTail; }
    int last() { return last; }
    int rows() { return rows; }
    float wrapBottom() { return wrapBottom; }
    List<Footprint> footprints() { return layout.index().multipleColumns ? List.copyOf(layers) : List.of(); }
    List<Exclusion> obstacles() { return zones; }
    List<Exclusion> areas() { return zones.subList(prior, zones.size()); }

    // 在两张表间已经收下正文后，后表只从实收的段底定位，前表高度不再推进锚点。
    boolean follow(int start, int block, float consumed, int bodyLines) {
        if (!single() || first.full() || first.previous() || !first.rows().notes().isEmpty()
                || layout.index().singleColumn == null || consumed >= region().bottom()) return false;
        var at = layout.index().tables.get(layout.lines().get(start));
        if (at == null || at.previous()) return false;
        var next = layout.adjacent(start, block - 1, first.frame().table().position(), region(), origin, consumed, column, zones);
        if (next == null) return false;
        // 通栏表可依原始偏移覆盖侧文，保持原有覆画次序。已验证互不相交的窄表按源序穿插。
        if (!next.zone().spansColumn(layout.width())) between = bodyLines;
        add(next);
        return true;
    }

    // 两张有定位的浮表可以上下重排。普通网格始终保留自己的行组、脚注与断点。
    Band above(int block, List<Band> bands, float cursor, float gap) {
        var index = layout.index();
        var at = index.tables.get(Lists.first(bands));
        if (!first.full() || !first.textAnchor() || index.legacy || index.singleColumn == null
                || at == null || at.previous() || at.block() != block) return null;
        return layout.above(block, bands, region().top() - cursor - gap, column);
    }

    // 表格占高、正文推进量和绘制顺序相互独立。两表间的正文保留已选定的坐标和源序，
    // 不能因为浮表在同一个组内就把第二张表提前画到正文之前。
    record Layout(Box box, float bottom, float used) {}

    Layout layout(List<Band> body, float shift) {
        if (between == 0) {
            var text = stack(body);
            var table = single() ? Lists.first(layers).box() : overlay(layers.stream().map(Footprint::box).toList());
            var wrapped = text.offset(0, shift);
            return new Layout(table.overlay(wrapped), table.height(), wrapped.height());
        }
        var items = new ArrayList<PdfLayout.Placed>(body.size());
        float used = PdfLayout.stackPositions(body, items) + shift;
        var order = new ArrayList<Box>(items.size() + layers.size());
        var first = Lists.first(layers).box();
        var last = Lists.last(layers).box();
        order.add(first);
        for (int i = 0; i < items.size(); i++) {
            var line = items.get(i);
            order.add(line.box().offset(line.x(), line.y() + shift));
            if (i + 1 == between) order.add(last);
        }
        return new Layout(overlay(order), Math.max(first.height(), last.height()), used);
    }

    // 逐张绘制，避免大量同锚点的表格形成递归调用链。
    private static Box overlay(List<Box> layers) {
        if (layers.size() == 2) return Lists.first(layers).overlay(Lists.last(layers));
        float height = 0;
        for (var box : layers) height = Math.max(height, box.height());
        return new Box(height, (canvas, x, y) -> {
            for (var box : layers) box.draw(canvas, x, y);
        }, layers.stream().flatMap(b -> b.notes().stream()).toList(),
                layers.stream().flatMap(b -> b.bookmarks().stream()).toList(), 0,
                layers.stream().flatMap(b -> b.wraps().stream()).toList(),
                layers.stream().flatMap(b -> b.requests().stream()).toList());
    }
}

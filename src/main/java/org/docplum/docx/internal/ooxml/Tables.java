package org.docplum.docx.internal.ooxml;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.layout.table.BorderRules;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Edges;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.drawing.Anchor.Axis;
import org.docplum.docx.internal.model.table.Cell;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.table.Row;
import org.docplum.docx.internal.model.table.TablePosition;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphFrame;
import org.docplum.docx.internal.ooxml.styles.Styles;
import org.docplum.docx.internal.ooxml.styles.Styles.TableStyle;

import org.w3c.dom.Element;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.docplum.docx.internal.ooxml.Xml.*;

public final class Tables {
    private Tables() {}
    private record Merge(List<Cell> row, int index) {
        Cell cell() { return row.get(index); }
        void extend(Edges next) { row.set(index, cell().extend(next)); }
    }

    static boolean adjacent(Element first, Element next) {
        if (!"tbl".equals(next.getLocalName())) return false;
        var a = child(first, "tblPr");
        var b = child(next, "tblPr");
        return val(child(a, "tblStyle")).equals(val(child(b, "tblStyle")))
                && on(child(a, "bidiVisual")) == on(child(b, "bidiVisual"))
                && sharedAnchor(first, a, b)
                && child(a, "tblCellSpacing") == null && child(b, "tblCellSpacing") == null
                && attr(child(a, "tblLayout"), "type").equals(attr(child(b, "tblLayout"), "type"))
                && ("fixed".equals(attr(child(a, "tblLayout"), "type"))
                    || attr(child(a, "tblInd"), "w").equals(attr(child(b, "tblInd"), "w"))
                    && attr(child(a, "tblInd"), "type").equals(attr(child(b, "tblInd"), "type"))
                    && val(child(a, "jc")).equals(val(child(b, "jc"))));
    }

    // 格内紧邻、同位的文字锚定表共享一次定位。正文浮表各有自己的分页锚点。
    private static boolean sharedAnchor(Element first, Element a, Element b) {
        var p = child(a, "tblpPr");
        var q = child(b, "tblpPr");
        if (p == null || q == null) return p == q;
        return "tc".equals(first.getParentNode().getLocalName()) && "text".equals(attr(p, "vertAnchor"))
                && p.isEqualNode(q);
    }

    // 读完才能确认相邻表是否可以合并。只在实际合并时改用内部横边和共用起点。
    private static final class Join {
        final Map<Edges, Edges> inner = new IdentityHashMap<>();
        final Set<Table> implicit = Collections.newSetFromMap(new IdentityHashMap<>());

        long origin(Table table) {
            return implicit.contains(table) ? 0L : Math.round(table.indent() * 20d);
        }
    }

    static void read(List<Element> items, Styles styles, WordReader.ReadBlocks body,
                     boolean nested, boolean bidiSection, List<Block> blocks) throws IOException {
        var tables = new ArrayList<Table>(items.size());
        var join = items.size() > 1 ? new Join() : null;
        for (var item : items) append(item, styles, body, nested, bidiSection, join, tables);
        if (tables.size() < 2 || tables.stream().anyMatch(t -> t.frame() != null || !t.fixed() && t.needsContentWidths()
                || !Objects.equals(t.position(), Lists.first(tables).position())
                || t.position() != null && (!nested || !t.position().textOffset())
                || t.outer() != null || t.bidiVisual() != Lists.first(tables).bidiVisual())) {
            blocks.addAll(tables);
        } else blocks.add(join(tables, join));
    }

    // 同样式的相邻表格合用首表的首选总宽和各行的网格。按 twip 合并列边界，
    // 保留短行尾部的空列。各行的实际单元格、纵向合并和行级覆盖不变。
    private static Table join(List<Table> tables, Join join) {
        var boundaries = new TreeMap<Long, Integer>();
        var offsets = new ArrayList<long[]>(tables.size());
        var first = Lists.first(tables);
        long left = tables.stream().mapToLong(join::origin).min().orElseThrow();
        boolean noIndent = join.implicit.contains(first);
        boolean shifted = false;
        for (var table : tables) {
            var points = new long[table.grid().size() + 1];
            points[0] = first.fixed() ? join.origin(table) - left : 0;
            shifted |= points[0] != 0;
            boundaries.put(points[0], 0);
            for (int i = 0; i < table.grid().size(); i++) {
                points[i + 1] = points[i] + Math.max(1L, Math.round(table.grid().get(i) * 20d));
                boundaries.put(points[i + 1], 0);
            }
            offsets.add(points);
        }
        var grid = new ArrayList<Float>();
        long prev = 0;
        for (var entry : boundaries.entrySet()) {
            if (entry.getKey() > 0) grid.add((entry.getKey() - prev) / 20f);
            entry.setValue(grid.size());
            prev = entry.getKey();
        }
        boolean constrain = shifted && !implicitGrid(tables, offsets, boundaries, grid);
        var widths = new ArrayList<RequestedWidth>();
        var rows = new ArrayList<Row>();
        for (int i = 0; i < tables.size(); i++) {
            var points = offsets.get(i);
            if (noIndent && constrain && points[0] > 0) {
                widths.add(new RequestedWidth(0, boundaries.get(points[0]), points[0] / 20f));
            }
            var source = tables.get(i).rows();
            for (var row : source) {
                boolean innerTop = first.fixed() && i > 0 && row == Lists.first(source);
                boolean innerBottom = first.fixed() && i + 1 < tables.size() && row == Lists.last(source)
                        && row.cells().stream().mapToInt(Cell::columns).sum() + row.before() + row.after()
                        == points.length - 1;
                float top = innerTop ? 0 : row.topRule(), bottom = innerBottom ? 0 : row.bottomRule();
                var cells = new ArrayList<Cell>();
                for (var c : row.cells()) {
                    int start = boundaries.get(points[c.column()]);
                    int end = boundaries.get(points[c.column() + c.columns()]);
                    float width = c.width();
                    var type = c.widthType();
                    if (constrain && (width > 0 || width == 0 && first.width() != 0)) {
                        float requested = width > 0 ? width : (points[c.column() + c.columns()] - points[c.column()]) / 20f;
                        widths.add(new RequestedWidth(start, end, requested));
                        width = 0; // 下面统一计算，无需再次调整单列。
                        type = Cell.WidthType.AUTO;
                    }
                    var edges = c.borders();
                    var inside = join.inner.get(edges);
                    if (inside != null && (innerTop || innerBottom)) {
                        edges = new Edges(innerTop ? inside.top() : edges.top(), edges.right(),
                                innerBottom ? inside.bottom() : edges.bottom(), edges.left(), edges.down(), edges.up(),
                                edges.pageTop(), edges.pageBottom());
                    }
                    if (innerTop) top = Math.max(top, edges.top().width());
                    if (innerBottom) bottom = Math.max(bottom, edges.bottom().width());
                    cells.add(new Cell(start, end - start, c.rows(), width, type, c.noWrap(), c.hidePictureMark(),
                            c.blocks(), c.fill(), c.align(), c.padding(), edges, c.writing(), c.art(), c.mergeEdges()));
                }
                int before = boundaries.get(points[row.before()]);
                int after = grid.size() - boundaries.get(points[points.length - 1 - row.after()]);
                // 旧版 Word 允许共用网格的各行单独居中或右对齐。
                String alignment = first.legacy() ? row.alignment() : first.align();
                rows.add(new Row(cells, before, after, row.afterWidth(), alignment, row.header(), row.height(), row.exact(), row.cantSplit(),
                        row.top(), row.bottom(), top, bottom, row.spacing(), row.spacingFill(), row.continuation(), row.mergedLead()));
            }
        }
        if (constrain) shiftedGrid(grid, widths, first, Lists.first(offsets), boundaries);
        return new Table(grid, first.width(), noIndent ? left / 20f : first.indent(), first.align(), rows, first.legacy(),
                first.alignRows(), first.fixed(), first.position(), null, first.bidiVisual(), first.bidiSection(), null);
    }

    // 相邻固定表只有网格宽度、没有首选单元格宽度时，先按缩进行划分公共列。
    // 未缩进的行按完整覆盖的列跨格，首列内的缩进与正文平分前导空间。
    private static boolean implicitGrid(List<Table> tables, List<long[]> offsets,
                                        TreeMap<Long, Integer> boundaries, List<Float> grid) {
        float target = Lists.first(tables).width();
        if (target < 0) return false;
        var inset = new TreeSet<Long>();
        long indent = 0;
        for (int i = 0; i < tables.size(); i++) {
            var table = tables.get(i);
            for (var row : table.rows()) {
                if (row.cells().size() != table.grid().size()) return false;
                for (var c : row.cells()) if (c.width() != 0) return false;
            }
            long[] points = offsets.get(i);
            if (points[0] == 0) continue;
            if (indent != 0 && indent != points[0]) return false;
            indent = points[0];
            for (long point : points) inset.add(point);
        }
        // 缩进在首格内时先为前导单元格留出整列，不能把缩进当作单元格的首选宽度。
        long firstEnd = inset.higher(indent);
        var leading = boundaries.headMap(firstEnd, false);
        if (boundaries.higherKey(0L) != indent) return false;
        long prefix = leading.lastKey();
        int before = prefix > indent ? 2 : 0;
        var index = new HashMap<Long, Integer>();
        index.put(0L, 0);
        index.put(indent, before / 2);
        var widths = new ArrayList<Float>();
        if (before != 0) {
            for (long point : leading.tailMap(indent, false).keySet()) index.put(point, before);
            widths.add(prefix / 40f);
            widths.add(prefix / 40f);
        }
        long prev = indent;
        for (long x : inset.tailSet(firstEnd)) {
            widths.add((x - prev) / 20f);
            index.put(x, widths.size());
            prev = x;
        }
        for (var points : offsets) {
            if (points[0] != 0) continue;
            for (int i = 1; i < points.length; i++) {
                long right = points[i];
                if (right < firstEnd) {
                    if (i > 1) return false;
                    continue;
                }
                int from = Math.max(before, index.get(points[i - 1]));
                int to = index.get(inset.floor(right));
                if (from >= to) return false;
                float requested = (right - points[i - 1]) / 20f;
                float span = 0;
                for (int j = from; j < to; j++) span += widths.get(j);
                if (requested > span && right > inset.last() && from > before) {
                    if (to < widths.size() || right != boundaries.lastKey()) return false;
                    widths.add(requested - span);
                    to++;
                } else if (requested > span) {
                    for (int j = from; j < to; j++) widths.set(j, widths.get(j) * requested / span);
                }
                var previous = index.put(right, to);
                if (previous != null && previous != to) return false;
            }
        }
        if (before > 0 && target > 0) {
            // 保留实际列宽。若剩余空间不足以形成前导列，不把这一列压扁或排到表框之外。
            float free = target;
            for (int i = before; i < widths.size(); i++) free -= widths.get(i);
            if (free <= 0) return false;
            widths.set(0, free / 2);
            widths.set(1, free / 2);
        }
        boundaries.putAll(index);
        grid.clear();
        grid.addAll(widths);
        return true;
    }

    private record RequestedWidth(int start, int end, float width) {}

    // 缩进不同的表格接在一起时，先按原始位置判断哪些边界重合，再用各格的
    // 首选宽度推算这些边界。没有单元格结束的行首空列通常只保留 5 twip。
    private static void shiftedGrid(List<Float> grid, List<RequestedWidth> widths, Table first, long[] firstRow,
                                    Map<Long, Integer> boundaries) {
        if (widths.isEmpty() && first.width() == 0) {
            // 未给出任何首选宽度时，首表每一列在新增网格之间等分。
            for (int j = 0; j < first.grid().size(); j++) {
                int start = boundaries.get(firstRow[j]), end = boundaries.get(firstRow[j + 1]);
                float each = first.grid().get(j) / (end - start);
                for (int i = start; i < end; i++) grid.set(i, each);
            }
            return;
        }
        widths.sort(java.util.Comparator.comparingInt(RequestedWidth::end));
        float[] x = new float[grid.size() + 1];
        float total = 0;
        for (float size : grid) total += size;
        int index = 0;
        for (int end = 1; end < x.length; end++) {
            float right = x[end - 1] + .25f;
            while (index < widths.size() && widths.get(index).end() == end) {
                var width = widths.get(index++);
                right = Math.max(right, x[width.start()] + width.width());
            }
            if (end == grid.size()) right = Math.max(right, total);
            x[end] = right;
            grid.set(end - 1, right - x[end - 1]);
        }
    }

    private static void append(Element table, Styles styles, WordReader.ReadBlocks body,
                               boolean nested, boolean bidiSection, Join join, List<Table> tables) throws IOException {
        Element props = child(table, "tblPr");
        var style = styles.new TableStyle(props);
        var p = style.properties();
        var grid = new ArrayList<Float>();
        for (var col : children(child(table, "tblGrid"))) {
            if (col.getLocalName().equals("gridCol")) grid.add(Math.max(0, pt(attr(col, "w"), 0)));
        }
        int declaredColumns = grid.size();
        boolean legacy = styles.legacyLayout() && !nested;
        boolean fixed = "fixed".equals(attr(p.element("tblLayout"), "type"));
        var placement = position(table, p.element("tblpPr"), styles.legacyLayout(),
                styles.keepFloatingTables(), "never".equals(val(p.element("tblOverlap"))));
        // 浮表横向内边距省略时 Word 按半磅定位。表格样式、行和单元格的明示值仍优先。
        float horizontalMargin = placement == null || style.normalTable() ? style.horizontalMargin() : .5f;
        var source = rowsOrCells(table, "tr");
        // 先排除整行隐藏的内容，再计算可见首末行、网格共边、跨行合并和表单。
        int originalRows = source.size();
        int visible = 0;
        for (int i = 0; i < source.size(); i++) {
            var tr = source.get(i);
            boolean last = i + 1 == source.size();
            // MS-OI29500 §2.1.133：Word 只读取行上的 hidden，不从表格样式继承行尾标记。
            if (on(child(child(tr, "trPr"), "hidden"))
                    && hiddenRow(tr, styles, style, i, last)) continue;
            source.set(visible++, tr);
        }
        source.subList(visible, source.size()).clear();
        List<Row> rows = new ArrayList<>();
        boolean separate = false;
        int usedColumns = 0;
        Map<Integer, Merge> previous = Map.of();
        for (var tr : source) {
            var rowProps = child(tr, "trPr");
            // 合并自其他表格的行可用 tblPrEx 覆盖本行默认边距和边框，不能影响相邻行。
            var defaults = p.overlay(child(tr, "tblPrEx"));
            var rowStyle = style.row(rows.size(), rows.size() == source.size() - 1).add(rowProps);
            var space = rowStyle.element("tblCellSpacing");
            // 显式 dxa=0 保留各格边框，两线相接。nil 或省略时相邻格共用边框。
            float gap = spacing(space == null ? defaults.element("tblCellSpacing") : space);
            separate |= gap >= 0;
            var layer = gap >= 0 ? BorderLayer.CELL : BorderLayer.SHARED;
            float spacing = Math.max(0, gap);
            var tableFill = styles.shading(defaults.element("shd"));
            int before = Math.max(0, number(val(child(rowProps, "gridBefore")), 0));
            int after = Math.max(0, number(val(child(rowProps, "gridAfter")), 0));
            int col = before;
            Paragraph lead = null;
            extendGrid(grid, 0, before, child(rowProps, "wBefore"));
            List<Cell> cells = new ArrayList<>();
            float top = 0, bottom = 0, topRule = 0, bottomRule = 0;
            Map<Integer, Merge> next = new HashMap<>();
            var entries = rowsOrCells(tr, "tc");
            int[] spans = cellSpans(entries, grid, before, previous);
            for (int i = 0; i < entries.size(); i++) {
                var tc = entries.get(i);
                var cp = child(tc, "tcPr");
                int span = spans[i];
                var width = child(cp, "tcW");
                extendGrid(grid, col, span, width);
                // 定宽表在既有网格之外多出的独立格，Word 按 1/4 英寸参与整表压缩。
                // 只补没有宽度来源的列，保留原网格、显式格宽和跨列分配。
                if (fixed && declaredColumns > 0 && col >= declaredColumns && span == 1
                        && width == null && grid.get(col) == 0) grid.set(col, 18f);
                int row = rows.size();
                boolean lastCol = tc == Lists.last(entries);
                var context = style.cell(row, col, row == source.size() - 1, lastCol && after == 0);
                var cell = context.apply(new Styles.Properties(), "tcPr").add(cp);
                var insets = padding(defaults, cell, horizontalMargin, layer);
                // 纵向合并只隐藏内部横线，最小行高仍为原始网格的边框留出位置。
                var borders = borders(styles, defaults, cell, style.band(row, col, span), layer,
                        row == 0, lastCol, row == source.size() - 1, col == before);
                if (join != null && fixed && (row == 0 || row == source.size() - 1)) {
                    var inside = borders(styles, defaults, cell, style.band(row, col, span), layer,
                            false, lastCol, false, col == before);
                    if (!borders.equals(inside)) join.inner.put(borders, inside);
                }
                // 逐格计算上下留白，避免把一格的最大内边距和另一格的最粗边框重复计入。
                top = Math.max(top, insets.top() + borders.top().width());
                bottom = Math.max(bottom, insets.bottom() + borders.bottom().width());
                topRule = Math.max(topRule, borders.top().width());
                bottomRule = Math.max(bottomRule, borders.bottom().width());
                var merge = child(cp, "vMerge");
                var start = previous.get(col);
                if (merge != null && !"restart".equals(val(merge)) && start != null
                        && start.cell().columns() == span) {
                    // 续格没有独立正文，首格首段仍决定这一物理行的同页及段前分页设置。
                    if (col == before) lead = styles.continuationMark(child(tc, "p"), context);
                    start.extend(borders);
                    next.put(col, start);
                } else {
                    // 表底纹只铺在格间。格内底纹由单元格样式和直接格式决定。
                    var fill = styles.shading(cell.element("shd"));
                    String shade = fill.background();
                    var blocks = body.read(tc, shade.isEmpty() ? context : new Styles.CellStyle(context.sources(), shade));
                    // 隐藏单元格结束标记或紧跟嵌套表格的空尾段不占行，保留编号、换页与所有可见内容。
                    boolean hide = on(child(cp, "hideMark"));
                    boolean hidePictureMark = false;
                    boolean followsTable = blocks.size() > 1 && blocks.get(blocks.size() - 2) instanceof Table;
                    if ((hide || followsTable) && !blocks.isEmpty() && Lists.last(blocks) instanceof Paragraph last
                            && last.marker().isEmpty() && !last.style().pageBefore()) {
                        // 隐藏格尾标记不改变显式分页和分栏。试排与正式排版均使用同一个末行。
                        if (hide) blocks.set(blocks.size() - 1, last.hideCellMark());
                        if (last.inlines().isEmpty()) {
                            // 正文以表格开头时，首格唯一的空段即使有 hideMark 也保留一行。
                            if (row != 0 || i != 0 || blocks.size() > 1 || !startsBody(table)) Lists.removeLast(blocks);
                        } else if (hide && (!styles.legacyLayout() || last.inlines().stream().allMatch(item ->
                                item instanceof DrawingRun r && r.drawing().anchor() != null
                                        && r.drawing().anchor().wrapsInCell()))) {
                            // 在格内定位浮图后再判断本段是否只剩结束标记。已移除的空尾段不能影响上一段。
                            hidePictureMark = true;
                        } else if (hide && blocks.size() == 1
                                && last.inlines().stream().allMatch(item -> item instanceof DrawingRun r
                                && r.drawing().anchor() == null)) {
                            // 旧兼容模式下单段纯图的最小字高取半磅。仅改变段落标记，不缩放实际图片。
                            var base = last.base().scaled(.5f / last.base().size());
                            blocks.set(0, new Paragraph(last.style(), base, last.marker(), last.inlines()));
                        }
                    }
                    // 先确定整格的有效对齐，再把按行定位的图形从锚点段落取出。
                    String vertical = val(cell.element("vAlign"));
                    if (styles.topAlignFloatingCells() && (vertical.equals("center") || vertical.equals("bottom"))
                            && blocks.stream().anyMatch(Tables::hasCellAnchor)) vertical = "top";
                    var art = rowDrawings(blocks, styles.legacyLayout());
                    // 自动布局的独立列由单元格自身声明宽度。Word 不把表格样式里的 tcW 当成该列的声明。
                    var cellWidth = !fixed && span == 1 ? width : cell.element("tcW");
                    var type = widthType(cellWidth);
                    cells.add(new Cell(col, span, 1, preferred(cellWidth, type), type, cell.flag("noWrap"),
                            hidePictureMark, List.copyOf(blocks), fill, vertical, insets, borders,
                            Writing.of(val(child(cp, "textDirection"))), art, List.of()));
                    if (merge != null) next.put(col, new Merge(cells, cells.size() - 1));
                }
                col += span;
            }
            var afterWidth = after > 0 ? child(rowProps, "wAfter") : null;
            extendGrid(grid, col, after, afterWidth);
            usedColumns = Math.max(usedColumns, col + after);
            var height = rowStyle.element("trHeight");
            // 行界单独计算边框，余量作为整行共用的内边距。
            top -= topRule;
            bottom -= bottomRule;
            // 最小行高不含上下内边距，固定行高只包含上内边距。
            String rule = attr(height, "hRule");
            boolean exact = "exact".equals(rule);
            // 显式 auto 由内容定高。省略 hRule 时 val 仍是最小行高。
            float requested = "auto".equals(rule) ? 0 : Math.max(0, pt(val(height), 0));
            float extent = requested + bottom + (exact ? 0 : top);
            // 行直接对齐优先于表格例外和表格本身。现代布局整表沿用首行对齐。
            String alignment = !legacy && !rows.isEmpty() ? Lists.first(rows).alignment()
                    : or(val(child(rowProps, "jc")), or(val(defaults.element("jc")), val(rowStyle.element("jc"))));
            rows.add(new Row(cells, before, after, preferred(afterWidth), alignment, rowStyle.flag("tblHeader"),
                    extent, exact, rowStyle.flag("cantSplit"),
                    top, bottom, topRule, bottomRule, spacing, spacing > 0 ? tableFill : CellFill.NONE, null, lead == null ? null : lead.style()));
            previous = next;
        }
        if (usedColumns > 0 && usedColumns < grid.size() && visible == originalRows) {
            trimGrid(grid, rows, usedColumns);
        }
        // 纵向合并完成后才能确定末行的下边距。
        for (int i = 0; i < rows.size(); i++) {
            int start = i;
            var row = rows.get(i);
            row.cells().replaceAll(cell -> cell.withVerticalPadding(row.top(), rows.get(start + cell.rows() - 1).bottom()));
            // 纵向合并的内容按整个合并区测量。没有独立格撑高本行时，起行和续行都按首格段落标记留位。
            if (row.exact() || row.cells().stream().anyMatch(cell -> cell.rows() == 1)) continue;
            var cells = rowsOrCells(source.get(i), "tc");
            if (cells.isEmpty()) continue;
            var first = Lists.first(cells);
            var context = style.cell(i, row.before(), i == rows.size() - 1, cells.size() == 1 && row.after() == 0);
            var mark = rowMark(row, first, styles, context);
            rows.set(i, new Row(row.cells(), row.before(), row.after(), row.afterWidth(), row.alignment(), row.header(),
                    row.height(), false, row.cantSplit(), row.top(), row.bottom(), row.topRule(), row.bottomRule(),
                    row.spacing(), row.spacingFill(), mark, row.mergedLead()));
        }
        for (int i = 0; i < grid.size(); i++) if (grid.get(i) <= 0) grid.set(i, 1f);
        float preferred = preferred(p.element("tblW"));
        // Word 的表格缩进只使用绝对长度。nil、auto 和 pct 下的 w 不表示磅值。
        var indentation = p.element("tblInd");
        float indent = indent(indentation, nested);
        if (placement != null) {
            if (!legacy || p.flag("bidiVisual")) indent = 0;
        } else if (!rows.isEmpty() && !Lists.first(rows).cells().isEmpty()) {
            var first = Lists.first(Lists.first(rows).cells());
            if (separate) {
                float gap = Lists.first(rows).spacing();
                float line = first.borders().left().width();
                float pad = first.padding().left();
                indent -= Lists.first(rows).touchingInset();
                if (legacy && indentation != null) indent -= pad + line + 2 * gap;
            } else if (legacy) {
                // 旧版普通表样式和明示 tblInd（含零）按首格文字对齐。其他表格保留
                // 首格的默认或显式内距，不能在缩进和侧绕净宽中再次抵扣。
                boolean alignText = first.writing().vertical() || style.normalTable();
                if (indentation != null || alignText && spacing(p.element("tblCellSpacing")) < 0)
                    indent -= first.leftInset();
            }
        }
        var outer = separate ? borders(styles, p, new Styles.Properties(), Styles.TableStyle.Band.NONE,
                BorderLayer.OUTER, true, true, true, true) : null;
        String alignment = legacy || rows.isEmpty() ? val(p.element("jc")) : Lists.first(rows).alignment();
        if (grid.isEmpty() || rows.isEmpty()) return;
        var columns = !fixed && preferred >= 0 && !separate && placement == null
                ? Table.nestedGrid(grid, rows, nested) : grid;
        // 每行以首格首段的图文框为准。只有定位一致的连续行才共用一个框，
        // 先完成条件样式和纵向合并，跨行的格子不能拆到两个框里。
        int start = 0;
        while (start < rows.size()) {
            ParagraphFrame frame = null;
            int end = rows.size();
            if (!nested && placement == null) {
                frame = styles.tableFrame(child(child(source.get(start), "tc"), "p"));
                end = start;
                do {
                    end = groupEnd(rows, end);
                } while (end < rows.size() && Objects.equals(frame,
                        styles.tableFrame(child(child(source.get(end), "tc"), "p"))));
            }
            var section = rows.subList(start, end);
            // 表头和图文框共用纵向合并的完整行界。条件样式已按原行应用，只补齐重复区域。
            for (int i = 0; i < section.size() && section.get(i).header();) {
                int limit = groupEnd(section, i);
                while (++i < limit) section.set(i, section.get(i).asHeader());
            }
            var result = new Table(columns, preferred, indent, alignment, section, legacy, legacy && styles.alignTablesRowByRow(), fixed, placement,
                    outer, p.flag("bidiVisual"),
                    bidiSection && !nested && !legacy && placement == null && frame == null, frame);
            if (join != null && fixed && indentation == null) join.implicit.add(result);
            tables.add(result);
            start = end;
        }
    }

    private static int groupEnd(List<Row> rows, int start) {
        int end = start + 1;
        for (int i = start; i < end && i < rows.size(); i++) {
            for (var cell : rows.get(i).cells()) end = Math.max(end, i + cell.rows());
        }
        return Math.min(end, rows.size());
    }

    // 所有行均未引用的尾列不能分走表宽。按最后一格的绝对首选宽恢复右界，
    // 跨格只补其余列尚未覆盖的部分。显式 gridAfter 已计入列数。
    private static void trimGrid(List<Float> grid, List<Row> rows, int count) {
        grid.subList(count, grid.size()).clear();
        float last = Lists.last(grid);
        for (var row : rows) {
            if (row.cells().isEmpty()) continue;
            var cell = Lists.last(row.cells());
            if (cell.column() + cell.columns() != count || cell.width() <= 0) continue;
            float need = cell.width();
            for (int i = cell.column(); i < count - 1; i++) need -= grid.get(i);
            last = Math.max(last, need);
        }
        grid.set(count - 1, last);
    }

    private static boolean startsBody(Element table) {
        if (!"body".equals(table.getParentNode().getLocalName())) return false;
        for (var node = table.getPreviousSibling(); node != null; node = node.getPreviousSibling()) {
            if (node instanceof Element) return false;
        }
        return true;
    }

    // Word 把行属性写成单侧间距，两个单元格之间以及单元格与表框之间各留两份。
    private static float spacing(Element element) {
        return switch (attr(element, "type")) {
            case "", "dxa" -> pt(attr(element, "w"), -1);
            default -> -1;
        };
    }

    // 只检查直接属于当前格的浮动对象。行内图片和嵌套表格的锚点不改变外层格的对齐。
    private static boolean hasCellAnchor(Block block) {
        if (!(block instanceof Paragraph p)) return false;
        for (var item : p.inlines()) {
            if (!(item instanceof DrawingRun run)) continue;
            var anchor = run.drawing().anchor();
            if (anchor != null && !anchor.outsideCell()) return true;
        }
        return false;
    }

    // 单元格的页边距和页面原点分别对应格内正文、格框。旧版允许退出格内定位。
    // 这类对象在行高和跨页位置定稿后绘制一次，锚点段落和书签仍按正常文流排版。
    private static Cell.RowArt rowDrawings(List<Block> blocks, boolean legacy) {
        var drawings = new ArrayList<DrawingRun>();
        var owners = new ArrayList<Integer>();
        for (int i = 0; i < blocks.size(); i++) {
            if (!(blocks.get(i) instanceof Paragraph p)) continue;
            List<Inline> items = null;
            for (int j = 0; j < p.inlines().size(); j++) {
                var item = p.inlines().get(j);
                if (relativeToRow(item)) {
                    if (items == null) items = new ArrayList<>(p.inlines().subList(0, j));
                    drawings.add((DrawingRun) item);
                    owners.add(i);
                } else if (items != null) items.add(item);
            }
            if (items != null) {
                var forms = p.formInlines() == null ? null
                        : p.formInlines().stream().filter(item -> !relativeToRow(item)).toList();
                blocks.set(i, new Paragraph(p.style(), p.base(), p.marker(), List.copyOf(items), p.lastLine(), forms, p.initial()));
            }
        }
        return Cell.RowArt.of(legacy, drawings, owners);
    }

    private static boolean relativeToRow(Inline item) {
        if (!(item instanceof DrawingRun run)) return false;
        var a = run.drawing().anchor();
        if (a == null) return false;
        if (!a.outsideCell()) return a.frameRelative() || a.wrapsInCell();
        if (!a.x().align().isEmpty() || !a.y().align().isEmpty()) return false;
        return switch (a.y().relative()) {
            case "paragraph" -> a.x().relative().equals("column") || a.x().relative().equals("margin")
                    || a.x().relative().equals("page") && a.wrap() == null;
            case "page", "margin" -> a.x().relative().equals("column");
            default -> false;
        };
    }

    private static float indent(Element indentation, boolean nested) {
        String type = attr(indentation, "type");
        if (!type.isEmpty() && !type.equals("dxa")) return 0;
        String value = attr(indentation, "w");
        int point = value.indexOf('.');
        // 部分生成器把缇数写成了小数。Word 只读整数部分，嵌表不沿用负值。
        // 仅兼容明示 dxa 的十进制缩进，不改变其他属性、带单位长度或普通整数的读取。
        if (type.equals("dxa") && point > 0 && value.matches("-?[0-9]+[.][0-9]+")) {
            int whole = number(value.substring(0, point), 0);
            if (whole == Integer.MAX_VALUE || whole == Integer.MIN_VALUE || nested && whole < 0) return 0;
            return whole / 20f;
        }
        return pt(value, 0);
    }

    private static Cell.WidthType widthType(Element width) {
        if (width == null) return Cell.WidthType.AUTO;
        return switch (attr(width, "type")) {
            case "dxa", "" -> Cell.WidthType.DXA;
            case "nil" -> Cell.WidthType.NIL;
            case "pct" -> Cell.WidthType.PCT;
            default -> Cell.WidthType.AUTO;
        };
    }

    private static float preferred(Element width) {
        return preferred(width, widthType(width));
    }

    private static float preferred(Element width, Cell.WidthType type) {
        String raw = attr(width, "w");
        return switch (type) {
            case PCT -> raw.endsWith("%") ? -pt(raw.substring(0, raw.length() - 1) + "pt", 100) / 100
                    : -number(raw, 5000) / 5000f;
            case DXA -> pt(raw, 0);
            default -> 0;
        };
    }

    public static TablePosition position(Element table, Element p, boolean legacy, boolean keep, boolean noOverlap) {
        if (p == null || !p.hasAttributes()) return null;
        boolean inCell = false;
        for (var parent = table.getParentNode(); parent instanceof Element e; parent = parent.getParentNode()) {
            switch (e.getLocalName()) {
                case "tc" -> inCell = true;
                case "footnote", "endnote", "txbxContent", "comment" -> { return null; }
            }
        }
        String horizontal = or(attr(p, "horzAnchor"), "text");
        String vertical = or(attr(p, "vertAnchor"), "margin");
        String x = attr(p, "tblpXSpec"), y = attr(p, "tblpYSpec");
        if (horizontal.equals("text") && !vertical.equals("text") && x.isEmpty() && y.isEmpty()
                && number(attr(p, "tblpX"), 0) == 0 && number(attr(p, "tblpY"), 0) == 0) return null;
        // 旧兼容模式把原始 tblpY=0 和显式零偏移 (tblpY=1) 区分开。
        boolean explicit = number(attr(p, "tblpY"), 0) != 0;
        // 原始零值或省略时，旧版未指定纵向对齐的浮表随文字定位。非零编码仍以原轴为准。
        if (legacy && y.isEmpty() && !explicit) vertical = "text";
        boolean inline = legacy && !inCell && vertical.equals("text") && y.isEmpty() && !explicit;
        var distance = new Insets(inline ? 0 : pt(attr(p, "topFromText"), 0), pt(attr(p, "rightFromText"), 0),
                inline ? 0 : pt(attr(p, "bottomFromText"), 0), pt(attr(p, "leftFromText"), 0));
        // 格内的文字相对纵坐标使用原始缇数。Word 在一行高的临界点恰能从上一行下方开始绕排。
        float top = inCell && vertical.equals("text") ? pt(attr(p, "tblpY"), 0) : offset(p, "tblpY");
        return new TablePosition(new Axis(horizontal, x, offset(p, "tblpX")),
                new Axis(vertical, y, top), distance, keep, noOverlap, explicit);
    }

    // MS-OI29500 17.4.57，Word 写入非零定位值时会额外加一个 twip。
    private static float offset(Element p, String name) {
        float value = pt(attr(p, name), 0);
        return value == 0 ? 0 : value - .05f;
    }

    private static int[] cellSpans(List<Element> entries, List<Float> grid, int col, Map<Integer, Merge> previous) {
        int[] spans = new int[entries.size()];
        for (int i = 0; i < spans.length; i++) {
            spans[i] = Math.max(1, number(val(child(child(entries.get(i), "tcPr"), "gridSpan")), 1));
        }
        // 多格 vMerge 可能整段错开一道窄网格。仅将空续格两侧仍在上行笔画内的边界归位。
        // 相邻普通格可让出或接收窄网格，但不得吞并有内容的续格或改变本行总跨度。
        if (previous.isEmpty()) return spans;
        for (int i = 0; i < spans.length; col += spans[i], i++) {
            if (col > grid.size() - spans[i]) break;
            var exact = previous.get(col);
            if (exact != null && exact.cell().columns() == spans[i]) continue;
            if (!emptyContinuation(entries.get(i))) continue;
            int end = col + spans[i];
            boolean adjustLeft = i > 0 && exact == null && movable(entries.get(i - 1));
            int first = adjustLeft ? col - spans[i - 1] + 1 : col;
            int limit = adjustLeft ? end : col + 1;
            for (int start = first; start < limit; start++) {
                var match = previous.get(start);
                if (match == null) continue;
                var cell = match.cell();
                int stop = start + cell.columns();
                if (stop <= col || stop > grid.size()) continue;
                if (start != col && !withinStroke(grid, col, start, cell.borders().left().width())) continue;
                if (stop != end) {
                    if (i + 1 == spans.length || spans[i + 1] > grid.size() - end
                            || stop - end >= spans[i + 1] || !movable(entries.get(i + 1))) continue;
                    var right = previous.get(stop);
                    float rule = cell.borders().right().width();
                    if (right != null) rule = Math.max(rule, right.cell().borders().left().width());
                    if (!withinStroke(grid, end, stop, rule)) continue;
                    spans[i + 1] += end - stop;
                }
                if (start != col) spans[i - 1] += start - col;
                spans[i] = cell.columns();
                col = start;
                break;
            }
        }
        return spans;
    }

    private static boolean movable(Element cell) {
        return child(child(cell, "tcPr"), "vMerge") == null || emptyContinuation(cell);
    }

    private static boolean withinStroke(List<Float> grid, int from, int to, float width) {
        if (width <= 0) return false;
        float distance = 0;
        for (int i = Math.min(from, to); i < Math.max(from, to); i++) {
            distance += grid.get(i);
            if (distance > width / 2) return false;
        }
        return true;
    }

    private static Paragraph rowMark(Row row, Element first, Styles styles, Styles.CellStyle context) {
        if (on(child(child(first, "tcPr"), "hideMark"))) return styles.continuationMark(null, context);
        // 复用已读入的起格末段，避免重读编号。续格只有物理标记，没有独立的正文。
        if (!row.cells().isEmpty() && Lists.first(row.cells()).column() == row.before()) {
            var blocks = Lists.first(row.cells()).blocks();
            if (!blocks.isEmpty() && Lists.last(blocks) instanceof Paragraph p) return p;
        }
        var last = Lists.reversed(children(first)).stream().filter(e -> "p".equals(e.getLocalName())).findFirst();
        return styles.continuationMark(last.orElse(null), context);
    }

    private static boolean emptyContinuation(Element cell) {
        var merge = child(child(cell, "tcPr"), "vMerge");
        if (merge == null || !"continue".equals(or(val(merge), "continue"))) return false;
        for (var e : children(cell)) {
            if ("tcPr".equals(e.getLocalName())) continue;
            if (!"p".equals(e.getLocalName())) return false;
            for (var node : children(e)) {
                // 某些生成器为空段保留一个只有格式的 run。空格、分页和绘图仍须单独排版。
                if ("r".equals(node.getLocalName())
                        && children(node).stream().allMatch(r -> "rPr".equals(r.getLocalName()))) continue;
                if (!"pPr".equals(node.getLocalName()) || child(node, "numPr") != null
                        || on(child(node, "pageBreakBefore"))) return false;
            }
        }
        return true;
    }

    private static void extendGrid(List<Float> grid, int start, int span, Element width) throws IOException {
        if (start > 65535 - span) throw new IOException("无效的表格列跨度");
        if (span == 0 || start + span <= grid.size()) return;
        float cellWidth = Math.max(0, preferred(width)) / span;
        while (grid.size() < start + span) grid.add(cellWidth);
    }

    // w:hidden 隐藏的是行尾标记。普通空格、空白填写行或任一可见段落都足以保留此行。
    private static boolean hiddenRow(Element tr, Styles styles, Styles.TableStyle style, int index, boolean last) {
        var cells = rowsOrCells(tr, "tc");
        var props = child(tr, "trPr");
        int col = Math.max(0, number(val(child(props, "gridBefore")), 0));
        boolean atEnd = number(val(child(props, "gridAfter")), 0) <= 0;
        for (var tc : cells) {
            var context = style.cell(index, col, last, atEnd && tc == Lists.last(cells));
            boolean paragraph = false;
            for (var e : WordReader.content(tc)) {
                String name = e.getLocalName();
                if ("tcPr".equals(name) || "bookmarkStart".equals(name) || "bookmarkEnd".equals(name)) continue;
                if (!"p".equals(e.getLocalName()) || !styles.hiddenParagraph(e, context)) return false;
                paragraph = true;
            }
            if (!paragraph) return false;
            col += Math.max(1, number(val(child(child(tc, "tcPr"), "gridSpan")), 1));
        }
        return !cells.isEmpty();
    }

    private static List<Element> rowsOrCells(Element parent, String name) {
        List<Element> items = new ArrayList<>();
        boolean row = name.equals("tr");
        for (var e : WordReader.content(parent)) {
            if (!e.getLocalName().equals(name)) continue;
            var props = child(e, row ? "trPr" : "tcPr");
            if (child(props, row ? "del" : "cellDel") == null) items.add(e);
        }
        return items;
    }

    private static Insets padding(Styles.Properties table, Styles.Properties cell, float horizontal, BorderLayer layer) {
        float left = pad(table, cell, "left", horizontal);
        float right = pad(table, cell, "right", horizontal);
        // 共用格线的水平留白参与合计，保留文档中的负值。独立格框的各边分别占宽。
        if (layer != BorderLayer.SHARED) {
            left = Math.max(0, left);
            right = Math.max(0, right);
        }
        return new Insets(Math.max(0, pad(table, cell, "top", 0)), right,
                Math.max(0, pad(table, cell, "bottom", 0)), left);
    }

    private static float pad(Styles.Properties table, Styles.Properties cell, String key, float fallback) {
        // MS-OI29500 §2.1.125、§2.1.146。表格和行上的非绝对边距按零计，单元格则沿用表格值。
        var side = cell.side("tcMar", key);
        if (side == null || !absoluteMargin(side)) side = table.side("tblCellMar", key);
        if (side == null) return fallback;
        return absoluteMargin(side) ? pt(attr(side, "w"), 0) : 0;
    }

    private static boolean absoluteMargin(Element side) {
        String type = attr(side, "type");
        return type.isEmpty() || type.equals("dxa");
    }

    private enum BorderLayer { SHARED, CELL, OUTER }

    private static Edges borders(Styles styles, Styles.Properties table, Styles.Properties cell,
                                 Styles.TableStyle.Band band, BorderLayer layer, boolean top, boolean right, boolean bottom,
                                 boolean left) {
        var upper = cell.side("tcBorders", "top", top, band.top());
        var lower = cell.side("tcBorders", "bottom", bottom, band.bottom());
        var start = cell.side("tcBorders", "left", left, band.left());
        var end = cell.side("tcBorders", "right", right, band.right());
        var above = edge(styles, table, upper, "top", top, layer);
        var below = edge(styles, table, lower, "bottom", bottom, layer);
        // 换页只改变表级外框，条件样式仍按原网格判断。
        return new Edges(above, edge(styles, table, end, "right", right, layer), below,
                edge(styles, table, start, "left", left, layer),
                styles.edge(cell.side("tcBorders", "tl2br")), styles.edge(cell.side("tcBorders", "tr2bl")),
                top ? above : edge(styles, table, upper, "top", true, layer),
                bottom ? below : edge(styles, table, lower, "bottom", true, layer));
    }

    // 空的 none 清除条件样式，接着取行例外或表级边框。nil 和带非默认参数的 none 则取消本侧。
    private static boolean resetBorder(Element e) {
        return "none".equals(val(e)) && number(attr(e, "sz"), 0) == 0 && number(attr(e, "space"), 0) == 0
                && "auto".equals(or(attr(e, "color"), "auto")) && attr(e, "themeColor").isEmpty()
                && !List.of("1", "on", "true").contains(attr(e, "shadow"))
                && !List.of("1", "on", "true").contains(attr(e, "frame"));
    }

    private static Edge edge(Styles styles, Styles.Properties table, Element e,
                             String key, boolean outside, BorderLayer layer) {
        String inside = key.equals("top") || key.equals("bottom") ? "insideH" : "insideV";
        boolean inherited = e == null || resetBorder(e);
        if (inherited) e = table.side("tblBorders", outside ? key : inside);
        // 样式引用没有对应定义时，Word 不会根据 TableGrid 这个名字补画格线。
        var edge = styles.edge(e);
        if (e == null) return edge;
        // Word 按整 twip 计算每行的边框占位。保留原始笔宽用于比较边框优先级和绘制。
        float width = edge.width();
        if (inside.equals("insideH") && width == edge.pen()) width = (float) Math.floor(width * 20) / 20;
        // none 仍留出指定的间距，nil 同时清除线条和间距。
        int space = number(attr(e, "space"), 0);
        if ("nil".equals(val(e)) || space > 31 || space < 0) space = 0;
        // 独立模式下，只有表级外框而没有同方向格线时，格内沿用占位但不再描边。
        // 明示格框、表内线和行例外仍单独绘制。
        if (layer == BorderLayer.CELL && inherited && outside && width > 0
                && !"tblPrEx".equals(e.getParentNode().getParentNode().getLocalName())
                && table.side("tblBorders", inside) == null) {
            return new Edge(width + space, edge.color(), true, "none", 0, space);
        }
        // MS-OI29500 §2.1.528。只有独立边框按方向着色，格框的明暗方向与表框相反。
        if (layer != BorderLayer.SHARED && (edge.kind().equals("outset") || edge.kind().equals("inset"))) {
            boolean leading = key.equals("top") || key.equals(table.flag("bidiVisual") ? "right" : "left");
            boolean light = leading == edge.kind().equals("outset");
            String theme = attr(e, "themeColor");
            boolean auto = (theme.isEmpty() || theme.equals("none")) && or(attr(e, "color"), "auto").equals("auto");
            String color = BorderRules.bevel(edge.color(), auto, layer == BorderLayer.CELL ? !light : light);
            return new Edge(width + space, color, true, edge.kind(), edge.pen(), space);
        }
        return width == edge.width() && space == 0 ? edge
                : new Edge(width + space, edge.color(), edge.defined(), edge.kind(), edge.pen(), space);
    }
}

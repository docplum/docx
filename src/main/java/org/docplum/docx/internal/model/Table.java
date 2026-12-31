package org.docplum.docx.internal.model;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Edges;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.drawing.Anchor;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.table.Cell;
import org.docplum.docx.internal.model.table.Row;
import org.docplum.docx.internal.model.table.TablePosition;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphFrame;

import java.util.List;
import java.util.function.Consumer;

/** 共享的表格网格、宽度约束与行集合。 */
public record Table(List<Float> grid, float width, float indent, String align, List<Row> rows, boolean legacy, boolean alignRows,
                    boolean fixed, TablePosition position, Edges outer,
                    boolean bidiVisual, boolean bidiSection, ParagraphFrame frame) implements Block {
    // 表内段落仍在正文的逻辑顺序中。图形文字另属框内文流，重复表头也只在原处出现一次。
    public void paragraphs(Consumer<Paragraph> visit) {
        for (var row : rows) {
            for (var cell : row.cells()) {
                for (var block : cell.blocks()) {
                    if (block instanceof Paragraph p) visit.accept(p);
                    else ((Table) block).paragraphs(visit);
                }
            }
        }
    }

    public Table withRows(List<Row> replacement) {
        return new Table(grid, width, indent, align, replacement, legacy, alignRows, fixed, position,
                outer, bidiVisual, bidiSection, frame);
    }

    public boolean pageBefore(int index) {
        var row = rows.get(index);
        if (legacy) return row.pageBefore();
        // 新版首行重复表头尽量与数据一起移动。普通行之间的同页要求优先于段前分页。
        if (index == 0) {
            int firstBody = 0;
            while (firstBody < rows.size() && rows.get(firstBody).header()) firstBody++;
            return row.pageBefore() || firstBody < rows.size() && rows.get(firstBody).pageBefore();
        }
        var prev = rows.get(index - 1);
        return row.pageBefore() && (prev.header() || !prev.keepNext());
    }

    // 没有声明右边线的浮动表格在定位、绕排时保留 15 twip，显式 nil 或 none 则为零。
    private float rightEdge() {
        var cells = Lists.first(rows).cells();
        if (cells.isEmpty()) return 0;
        return rightEdge(Lists.last(cells).borders().right());
    }

    private static float rightEdge(Model.Edge edge) {
        return edge.defined() ? edge.width() / 2 : .75f;
    }

    private float leftEdge() {
        var cells = Lists.first(rows).cells();
        return cells.isEmpty() ? 0 : Lists.first(cells).borders().left().width() / 2;
    }

    // 新版左对齐表中的半笔缩进只作用于文字。列宽核对纸面和绘制独立外框时需恢复同一起点。
    public float separateBorderShift() {
        return outer != null && outer.left().width() > 0 && !legacy && !bidiVisual
                && position == null && List.of("", "left", "start").contains(align)
                ? Lists.first(rows).touchingInset() : 0;
    }

    public float outerLeft(float start) { return start - leftEdge(); }
    public float outerRight(float end) {
        var cells = Lists.first(rows).cells();
        return cells.isEmpty() ? end : end + Lists.last(cells).borders().right().width() / 2;
    }

    // 新版在所有空隙中寻找能容纳行内表右外框的区间。缩进与定位共用带符号的值。
    // 旧版先确定第一块可排区域，随后才按其中的实际对齐位置检查末格的文字右缘。
    public float wrapMinimum(float extent, String alignment) {
        if (legacy) return 0;
        if (rows.isEmpty() || Lists.first(rows).cells().isEmpty()) return extent;
        float start = switch (alignment) {
            case "center", "right", "end" -> 0;
            default -> bidiVisual ? Math.max(0, indent) : indent;
        };
        return outerRight(extent + start + leftEdge());
    }

    // 旧版窄浮表与行内表按两端文字区避让。图文框、图形和新版按各自的实体边界核对。
    public boolean usesTextEdges() {
        return legacy && !bidiVisual && !rows.isEmpty() && !Lists.first(rows).cells().isEmpty();
    }

    public float contentLeft(float start) { return start + Lists.first(Lists.first(rows).cells()).leftInset(); }
    public float contentRight(float end) { return end - Lists.last(Lists.first(rows).cells()).rightInset(); }

    public boolean fitsSelected(float available, float extent, String alignment) {
        if (!legacy) return true;
        if (!usesTextEdges()) return extent <= available;
        float start = alignedOffset(available, extent, alignment);
        // 居中均分后先恢复半缇，再将奇数半缇向下取整，避免浮点误差多让一缇。
        if ("center".equals(alignment)) start = Math.floorDiv(Math.round(start * 40), 2) / 20f;
        return contentRight(start + extent) <= available + .001f;
    }

    // 定位先确定物理左右基准。旧版左起表的缩进移动起边，居中只移一半，靠右不移。
    // 右起表的首格在最右。旧版物理左边以表格为准，不叠加首格内边距或表格缩进。
    private float floatingStart() {
        var cells = Lists.first(rows).cells();
        if (legacy) return cells.isEmpty() || bidiVisual ? 0 : Lists.first(cells).leftInset() - indent;
        return bidiVisual ? -rightEdge() : -leftEdge();
    }

    public float offset(Paper paper, float column, float extent) {
        var cells = Lists.first(rows).cells();
        float left = floatingStart();
        float right = legacy && !cells.isEmpty()
                ? (bidiVisual ? Lists.first(cells) : Lists.last(cells)).rightInset()
                : -(bidiVisual ? leftEdge() : rightEdge());
        float start = position.x().position(extent - left - right, paper.width(), paper.left(), paper.right(), column);
        // 从纸边起算的文字/外框定位基准不得越过纸张左边缘。表格自身缩进另计。
        if (position.x().align().isEmpty()) start = Math.max(0, start);
        return start - column - left;
    }

    public boolean pagePositioned(Anchor a) {
        return a.outsideCell() && (!a.y().relative().equals("paragraph")
                || position != null && position.y().relative().equals("text") && position.y().align().isEmpty());
    }

    // 旧版退出格内定位时，column 从浮表原点量取，不带首列内边距或表格缩进。
    // 文字锚定浮表内的 paragraph 从 tblpY 量取，普通表格则从锚定行顶部量取。
    public Point outsidePoint(Anchor a, Paper paper, float x, float rowTop) {
        if (a.x().relative().equals("page")) x = 0;
        else if (a.x().relative().equals("margin")) x = paper.left();
        else if (position != null && !rows.isEmpty() && !Lists.first(rows).cells().isEmpty()) {
            x += floatingStart();
        }
        float top = switch (a.y().relative()) {
            case "page" -> 0;
            case "margin" -> paper.top();
            default -> position != null && pagePositioned(a) ? position.y().offset() : rowTop;
        };
        return new Point(x + a.x().offset(), top + a.y().offset());
    }

    public float cellOffset(float available, float extent, float left, float right) {
        float x = position.x().position(extent + leftEdge() + rightEdge(), available, 0, 0, 0) + leftEdge();
        return Numbers.clamp(x, -left, Math.max(-left, available + right - extent));
    }

    // 自动图文框在旧版按表格文字边界取宽，新版按表格外框取宽。计算题注和各行时使用同一左沿。
    private float frameStart() {
        var cells = Lists.first(rows).cells();
        return legacy && !cells.isEmpty() ? switch (align) {
            case "right", "end", "center" -> -Lists.first(cells).leftInset();
            default -> indent;
        } : leftEdge();
    }

    public float frameWidth(float extent) {
        var cells = Lists.first(rows).cells();
        return extent + frameStart() + (legacy && !cells.isEmpty() ? -Lists.last(cells).rightInset() : rightEdge());
    }

    // 定宽图文框只扩展环绕，不改列宽。显式水平间隔由框加入，这里只补足 9 缇。
    // 旧版框宽止于末格文字，右侧还要越过格内留白（至少半条边线）和外沿。
    public float frameOverhang() {
        if (frame == null || frame.width() <= 0 || frame.wrap() == null || frame.fullLine()) return 0;
        float gap = Math.max(0, 9 / 20f - frame.wrap().right());
        if (!legacy || rows.isEmpty() || Lists.first(rows).cells().isEmpty()) return gap;
        var row = Lists.first(rows);
        var last = Lists.last(row.cells());
        // 分离格网中，格框在格内留白之外。经过格框和格间距，再量到表框外沿。
        if (outer != null) return gap + last.padding().right() + last.borders().right().width()
                + row.edgeGap() + rightEdge(outer.right());
        return gap + Math.max(last.padding().right(), last.borders().right().width() / 2) + rightEdge();
    }

    // 兼容选项启用时，行首和行尾省略的格不参与本行居中。靠右只去掉尾部空位。
    public float rowShift(Row row, float[] sizes) {
        if (!alignRows || bidiVisual || row.before() == 0 && row.after() == 0) return 0;
        float before = 0, after = 0;
        for (int i = 0; i < Math.min(row.before(), sizes.length); i++) before += sizes[i];
        for (int i = Math.max(0, sizes.length - row.after()); i < sizes.length; i++) after += sizes[i];
        return switch (row.alignment()) {
            case "center" -> (after - before) / 2;
            case "right", "end" -> after;
            default -> 0;
        };
    }

    public float alignedOffset(float available, float extent, String alignment) {
        if (frame != null && frame.width() <= 0 && !bidiVisual) return frameStart();
        var first = rows.isEmpty() ? List.<Cell>of() : Lists.first(rows).cells();
        float left = legacy || first.isEmpty() ? 0 : leftEdge();
        float right = legacy || first.isEmpty() ? 0 : Lists.last(first).borders().right().width() / 2;
        if (bidiVisual) {
            // Word 从右侧扣除起始缩进，按表格的逻辑末端边线对齐。
            return switch (alignment) {
                case "center" -> (available - extent - right) / 2;
                case "right", "end" -> 0;
                // 右起节内的右起表格，Word 限制缩进至物理左边界。仅 rtlGutter 不改变节方向。
                default -> {
                    float x = available - extent - right - indent;
                    yield bidiSection ? Math.max(left, x) : x;
                }
            };
        }
        return switch (alignment) {
            case "center" -> (available - extent + left - right) / 2;
            case "right", "end" -> available - extent - right
                    + (legacy && !first.isEmpty() ? Lists.first(first).padding().left() : 0);
            default -> indent + left;
        };
    }

    public Insets wrapDistance() { return wrapDistance(.6f); }

    // 纸面浮表与文字栏接触的边界按半磅。栏内实际排字仍有自己的最小侧距。
    public boolean touchesColumn(float x, float extent, float width) {
        var margin = wrapDistance(.5f);
        return x - margin.left() < width - .001f && x + extent + margin.right() > .001f;
    }

    private Insets wrapDistance(float minimum) {
        var gap = position.distance();
        // 旧版按文字定位，但两侧绕排都计入未声明边线的 15 twip。新版左边线已参与外框定位。
        var cells = Lists.first(rows).cells();
        float left = legacy && !cells.isEmpty() && !Lists.first(cells).borders().left().defined() ? .75f : leftEdge();
        float right = rightEdge();
        return new Insets(gap.top(), Math.max(minimum, gap.right()) + (bidiVisual ? left : right),
                gap.bottom(), Math.max(minimum, gap.left()) + (bidiVisual ? right : left));
    }

    // 自动布局的嵌套表和父表可同时保留旧网格。只在各行都明确给出相同的绝对格宽时采用 tcW。
    public static List<Float> nestedGrid(List<Float> grid, List<Row> rows, boolean nested) {
        var first = Lists.first(rows).cells();
        for (var row : rows) {
            if (row.cells().size() != grid.size()) return grid;
            for (var cell : row.cells()) {
                if (cell.columns() != 1 || cell.rows() != 1 || cell.width() <= 0
                        || cell.width() != first.get(cell.column()).width() || cell.writing().vertical()
                        || !cell.rowDrawings().isEmpty()) return grid;
                for (var block : cell.blocks()) if (block instanceof Table) nested = true;
            }
        }
        return nested ? first.stream().map(Cell::width).toList() : grid;
    }

    // 只描述单元格声明，固定或自动列界由当前容器决定。
    public boolean needsContentWidths() {
        // 百分比与绝对格宽混用时，单按保存的网格无法确定列界。
        boolean specified = false, ratio = false, absolute = false;
        for (var row : rows) for (var cell : row.cells()) {
            if (cell.width() != 0) specified = true;
            if (cell.columns() != 1) continue;
            if (cell.width() == 0) return true;
            if (cell.width() < 0) ratio = true;
            else absolute = true;
            if (ratio && absolute) return true;
        }
        // 单列已给宽度时，跨列空白格的 auto 只表示沿用原来各列之和。
        return !specified;
    }
}

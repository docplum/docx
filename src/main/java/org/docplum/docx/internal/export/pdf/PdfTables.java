package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.Cut;
import org.docplum.docx.internal.export.pdf.PdfLayout.Splitter;
import org.docplum.docx.internal.export.pdf.PdfLayout.Start;
import org.docplum.docx.internal.layout.floating.TextWrap;
import org.docplum.docx.internal.layout.table.CellArea;
import org.docplum.docx.internal.layout.table.BorderRules;
import org.docplum.docx.internal.layout.table.TableGrid;
import org.docplum.docx.internal.layout.table.TableWidths;
import org.docplum.docx.internal.model.Model.Border;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Edges;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Marker;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.PageUnits;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.table.Cell;
import org.docplum.docx.internal.model.table.Row;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.Columns;

import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.docplum.docx.internal.export.pdf.PdfLayout.stack;
import static org.docplum.docx.internal.layout.table.TableWidths.separateLeft;
import static org.docplum.docx.internal.layout.table.TableWidths.separateRight;
import static org.docplum.docx.internal.layout.table.TableWidths.sum;
import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

/** 合并单元格以网格列定位，跨页时按实际行界切分。 */
final class PdfTables {
    private final PdfFlow flow;
    private final BorderRules.Outlines tableBorders = new BorderRules.Outlines();

    private final PdfLines text;
    final TableWidths widths;
    final PageInputs inputs;

    PdfTables(PdfFlow flow, PdfLines text, PageInputs inputs) {
        this.flow = flow;
        this.text = text;
        this.inputs = inputs;
        widths = new TableWidths(text::measure, this::verticalWidth);
    }

    // 复用正式竖排的字体、行高和段距。若试排已产生软折行，仍由最终格片决定排法。
    private TableWidths.StackWidth verticalWidth(Cell cell, float length, float space, int lines) throws IOException {
        var area = CellArea.verticalText(cell, length);
        var bands = flow.cellBands(area, space, 0).lines();
        if (bands.size() != lines) return null;
        float widest = 0;
        for (var line : bands) widest = Math.max(widest, line.box().height());
        float width = stack(bands, cell.writing().reverseColumns()).height();
        return new TableWidths.StackWidth(width, Math.max(0, width - widest));
    }

    // 相邻两行共用一条横线。下行上内边距能容纳上行较粗的下框线，
    // 但不能抵消下行自己的上框线。线条的绘制宽度与额外占用的高度因此可能不同。
    private record Boundary(float inset, float offset, float visible) {
        static Boundary separate(Row row, Edge outer, boolean top) {
            float line = top ? row.topRule() : row.bottomRule();
            float inset = row.spacing() + line + (outer == null ? 0 : outer.width() + row.spacing());
            return new Boundary(inset, (top ? 1 : -1) * (inset - line / 2), line);
        }
    }

    private static Boundary[] boundaries(List<Row> rows) {
        var result = new Boundary[rows.size() + 1];
        if (rows.isEmpty()) return result;
        float first = Lists.first(rows).topRule();
        result[0] = new Boundary(first, first / 2, first);
        for (int i = 1; i < rows.size(); i++) {
            float above = rows.get(i - 1).bottomRule(), below = rows.get(i).topRule();
            float visible = Math.max(above, below);
            float extra = Math.max(below, above - rows.get(i).top());
            result[i] = new Boundary(extra / 2, (visible - extra) / 2, visible);
        }
        float last = Lists.last(rows).bottomRule();
        result[rows.size()] = new Boundary(last, -last / 2, last);
        return result;
    }

    // 只在同色、无间距、无分段的单实线之间延长笔画。复杂边仍沿用独立裁切。
    private enum Joins { NONE, UNIFORM, MIXED }
    private enum VerticalEdge { START, END, SHARED }
    private enum Layer { GRID, OUTLINE }

    private static Joins joins(Table table, Map<Cell, BorderRules.Outline> outlines) {
        if (table.outer() != null) return Joins.NONE;
        Edge pen = null;
        boolean mixed = false, missing = false;
        for (var outline : outlines.values()) {
            if (outline.top().size() != 1 || outline.bottom().size() != 1
                    || outline.left().size() != 1 || outline.right().size() != 1) return Joins.NONE;
            for (var part : List.of(Lists.first(outline.top()), Lists.first(outline.bottom()),
                    Lists.first(outline.left()), Lists.first(outline.right()))) {
                var edge = part.edge();
                if (edge.width() <= 0) {
                    if (!part.shared() || !edge.defined() || edge.space() > 0) return Joins.NONE;
                    missing = true;
                } else if (pen == null) {
                    if (edge.space() > 0 || !(edge.kind().equals("single") || edge.kind().equals("thick")
                            || BorderRules.dashes(edge) != null)) return Joins.NONE;
                    pen = edge;
                } else if (!pen.equals(edge)) {
                    if (edge.space() > 0 || !pen.kind().equals("single")
                            || !edge.kind().equals("single") || !java.util.Objects.equals(pen.color(), edge.color())) {
                        return Joins.NONE;
                    }
                    mixed = true;
                }
            }
        }
        if (pen == null || missing && (!mixed || !closedJoints(table, outlines))) return Joins.NONE;
        return mixed ? Joins.MIXED : Joins.UNIFORM;
    }

    // 内边留空时只接合规则网格，竖线端点至少一侧要有横线，避免向空白处伸出。
    private static boolean closedJoints(Table table, Map<Cell, BorderRules.Outline> outlines) {
        if (table.bidiVisual()) return false;
        for (var row : table.rows()) {
            if (row.before() != 0 || row.after() != 0 || row.header()) return false;
            if (row.cells().size() != table.grid().size()) return false;
            boolean previous = false;
            for (var cell : row.cells()) {
                if (cell.columns() != 1 || cell.rows() != 1) return false;
                var outline = outlines.get(cell);
                boolean top = Lists.first(outline.top()).edge().width() > 0;
                if (!top && !previous) return false;
                previous = top;
            }
            if (!previous) return false;
        }
        return true;
    }

    // 先保存文档指定高与边界成本，再按落页环境分配。最小高中的空白可以收回，
    // 内容高则只能由实际断点缩短。固定行仅在整页设高或末行无法独立落页时核算空白。
    private record RowDemand(float specified, float pageEdges, float top, boolean exact, boolean wholePage) {
        // 纵向合并的内容不足只补最后一行。该行指定固定高度时仍按原框裁切，
        // 不能反向改动已经分配的上方行，分页后的续格也遵守同一规则。
        float extra(float required, float allocated) {
            return exact ? 0 : Math.max(0, required - allocated);
        }

        static RowDemand measure(Table table, int i, float declared, Boundary top, Boundary bottom) {
            var row = table.rows().get(i);
            float value = nearestLayoutUnit(declared);
            if (row.exact()) {
                // 共边表扣回上一行已计入的半条横线。独立边框的上沿含本行格间距。
                float upper = i == 0 || table.outer() != null ? 0 : top.inset();
                float height = Math.max(0, value + bottom.inset() - upper);
                boolean single = table.rows().size() == 1 && table.outer() == null
                        && table.position() == null && table.frame() == null;
                return new RowDemand(height, 0, top.inset(), true, single);
            }
            float edges = 0;
            if (declared > 0 && table.outer() == null && !row.header()
                    && row.cells().stream().allMatch(c -> c.rows() == 1)) {
                float outer = 0;
                for (var c : row.cells()) outer = Math.max(outer, c.borders().pageBottom().width());
                edges = Math.max(0, row.pageTopRule() - top.inset()) + Math.max(0, outer - bottom.inset());
            }
            return new RowDemand(value + top.inset() + bottom.inset(), edges, top.inset(), false, false);
        }

        boolean recoverable(float capacity, float nominal) {
            return wholePage && specified > capacity + .01f && specified <= nominal + .01f;
        }

        // 只有单格固定外表能独立核定内表末行的余量。目标页改变时仍按同一资格、原始设高重测。
        boolean singleCell(Table table, int count, Cell cell) {
            return wholePage && table.fixed() && count == 1 && !cell.writing().vertical() && cell.rowDrawings().isEmpty();
        }

        float originalHeight(float height, float capacity, float nominal) {
            return recoverable(capacity, nominal) ? height + (specified - capacity) : 0;
        }

        float minimum(float capacity) {
            return exact ? 0 : Math.min(specified, Math.max(0, capacity - pageEdges));
        }

        // 原共边、栏首外框和表头接缝可以多次试排。每次从原始声明求值，不累计换页差。
        float minimum(float capacity, Boundary upper) {
            return Math.max(0, minimum(capacity) + (upper.inset() - top));
        }

        float allocate(float capacity, float nominal, float content, List<Measured> cells) {
            if (!exact) return Math.max(minimum(capacity), content);
            return recoverable(capacity, nominal) && fitsCells(cells, capacity) ? capacity : specified;
        }

        // 末行能单独移到下一片时，仍尊重超过外格原设高的内表。
        // 如果整页也放不下，在本片和完整续片上依次验证。只回收文字以下的空白。
        float tail(float capacity, float room, float originalRoom, List<Measured> cells) {
            if (specified <= room || specified > originalRoom + .01f && specified <= capacity + .01f)
                return specified;
            if (cells.stream().anyMatch(m -> !plainTop(m.cell()))) return specified;
            if (fitsCells(cells, room)) return room;
            return specified > capacity && fitsCells(cells, capacity) ? capacity : specified;
        }
    }

    private record Grid(float[] columns, double[] rows, Boundary[] borders, float[] pageBottom, Table table, Joins joins,
                        BorderRules.Part outerJoint, float borderShift, RowDemand[] constraints, float[] intrinsic,
                        float capacity, float nominal, int first) {
        float distance(int from, int to) {
            return (float) (rows[to - first] - rows[from - first]);
        }
        float offset(int from, int to) {
            return distance(from, to) + borders[to].offset();
        }

        // 页底外框替换原行界已计入的共边。外框较细时需把差额还给格内。
        float pageAdjustment(int end, Boundary lower) {
            return lower == null ? 0 : pageBottom[end] - lower.inset();
        }

        Grid group(int start, float[] heights, float target) {
            var offsets = new double[heights.length + 1];
            for (int i = 0; i < heights.length; i++) offsets[i + 1] = offsets[i] + heights[i];
            return new Grid(columns, offsets, borders, pageBottom, table, joins, outerJoint, borderShift,
                    constraints, intrinsic, target, nominal, start);
        }
    }

    // 完整行界和行内拆分可能落在同一物理续格。共边归属相同，表头下的预留规则不同。
    private record CutTop(Edges borders, boolean insideRow) {}

    private record Frame(Grid grid, int row, BorderRules.Outline outline, List<BorderRules.Part> headerEdge,
                         CutTop splitTop, Edge splitBottom) {
        boolean separate() { return grid.table().outer() != null; }

        // 表底纹只补格框与网格之间的间距，显式 auto 或 nil 仍可透出纸色。
        void fillSpacing(PdfCanvas canvas, Position pos, float x, float y, float above, float below) throws IOException {
            var table = grid.table();
            var current = table.rows().get(row);
            var fill = current.spacingFill();
            if (fill.isEmpty()) return;
            var m = pos.measured();
            float left = separateLeft(current, m.cell());
            float right = separateRight(current, m.cell(), grid.columns().length - 1);
            float start = x - (table.bidiVisual() ? right : left);
            float width = left + m.width() + right;
            float height = pos.height();
            above = Math.min(above, height);
            below = Math.min(below, height - above);
            canvas.fill(start, y, width, above, fill);
            canvas.fill(start, y + height - below, width, below, fill);
            canvas.fill(start, y + above, x - start, height - above - below, fill);
            canvas.fill(x + m.width(), y + above, table.bidiVisual() ? left : right, height - above - below, fill);
        }

        // 独立边框模式中，外围表框在单元格之外额外绘制。
        void separateEdges(TableEdges canvas, Position pos, float l, float r, float t, float b, float upper, float lower)
                throws IOException {
            var c = pos.measured().cell();
            var table = grid.table();
            boolean rtl = table.bidiVisual();
            var edges = c.borders().visual(rtl);
            l += grid.borderShift();
            r += grid.borderShift();
            canvas.border(l, upper, r, upper, edges.top());
            canvas.border(l, lower, r, lower, edges.bottom());
            vertical(canvas, rtl ? r : l, t, pos, VerticalEdge.START);
            vertical(canvas, rtl ? l : r, t, pos, VerticalEdge.END);
            var outer = table.outer().visual(rtl);
            boolean first = c.column() == 0, last = c.column() + c.columns() == grid.columns().length - 1;
            if (rtl ? last : first) {
                float left = l - table.rows().get(row).edgeGap() - edges.left().width() / 2;
                float right = left + grid.columns()[grid.columns().length - 1];
                canvas.border(left, t, left, b, outer.left());
                // 同页相邻两行共享一条空的表框接缝，分页或分栏时才分别补上外框。
                canvas.joint(grid.outerJoint(), left, right, t, t, true, outer.top());
                if (row + c.rows() == table.rows().size()) {
                    float y = b - outer.bottom().width() / 2;
                    canvas.border(left, y, right, y, outer.bottom());
                } else canvas.joint(grid.outerJoint(), left, right, b, b, false, outer.bottom());
            }
            if (rtl ? first : last) {
                float right = r + table.rows().get(row).edgeGap() + edges.right().width() / 2;
                canvas.border(right, t, right, b, outer.right());
            }
        }

        // 外角由横线接合。行间的交点由竖线贯穿，避免下一行的虚线间隙涂掉半截竖线。
        private static float far(float center, Edge edge) {
            return PdfBorders.firstDot(center, edge) + PdfBorders.pen(edge);
        }

        void horizontals(TableEdges canvas, float left, float top, Position pos, Boundary omitted,
                         Layer layer) throws IOException {
            var m = pos.measured();
            horizontal(canvas, left, top, m.cell(), m.upper(), true, layer);
            if (m.lower() != omitted)
                horizontal(canvas, left, top + pos.height(), m.cell(), m.lower(), false, layer);
        }

        private void horizontal(TableEdges canvas, float left, float y, Cell cell, Boundary boundary,
                                boolean top, Layer layer) throws IOException {
            boolean repeated = top && headerEdge != null;
            var pageTop = splitTop == null ? null : splitTop.borders().pageTop();
            var cut = top ? pageTop : splitBottom;
            if (cut != null && !repeated) {
                if (layer == Layer.GRID) return;
                float right = left + (grid.columns()[cell.column() + cell.columns()] - grid.columns()[cell.column()]);
                float start = top ? y : y + boundary.offset() - boundary.visible() / 2;
                canvas.border(left, start + cut.width() / 2, right, start + cut.width() / 2, cut);
                return;
            }
            for (var part : repeated ? headerEdge : top ? outline.top() : outline.bottom()) {
                var owner = part.shared() && !repeated ? Layer.GRID : Layer.OUTLINE;
                if (owner != layer) continue;
                var edge = part.edge();
                if (!part.shared() && edge.width() <= 0) continue;
                float x1, x2;
                if (grid.table().bidiVisual()) {
                    float end = grid.columns()[cell.column() + cell.columns()];
                    x1 = left + end - grid.columns()[part.to()];
                    x2 = left + end - grid.columns()[part.from()];
                } else {
                    x1 = left + (grid.columns()[part.from()] - grid.columns()[cell.column()]);
                    x2 = left + (grid.columns()[part.to()] - grid.columns()[cell.column()]);
                }
                if (grid.joins() == Joins.UNIFORM && !repeated) {
                    var start = grid.table().bidiVisual() ? outline.right() : outline.left();
                    if (Lists.first(start).shared()) x1 = far(x1, edge);
                    else if (!part.shared()) x1 = PageUnits.nearestDot(x1 - edge.width() / 2);
                    x2 = far(x2, edge);
                }
                float center = y + boundary.offset();
                if (repeated) {
                    canvas.border(x1, y + edge.width() / 2, x2, y + edge.width() / 2, edge);
                } else if (part.shared()) {
                    var original = top ? cell.borders().pageTop() : cell.borders().pageBottom();
                    canvas.joint(part, x1, x2, center - boundary.visible() / 2, y, top, original);
                } else {
                    float line = ruleCenter(boundary, center, edge, top);
                    canvas.border(x1, line, x2, line, edge);
                }
            }
        }

        private float ruleCenter(Boundary boundary, float center, Edge edge, boolean top) {
            // 同一行的粗、细线共用上沿，与相邻两行共边的起点一致。
            if (grid.joins() == Joins.MIXED) center -= (boundary.visible() - edge.width()) / 2;
            return top ? center : PdfBorders.bottomCenter(center, edge);
        }

        void vertical(TableEdges canvas, float x, float y, Position pos, VerticalEdge side) throws IOException {
            var m = pos.measured();
            float first = m.upper().offset(), last = pos.height() + m.lower().offset();
            // 栏首改用外框引起的位移只影响原网格坐标，不算已经绘制过的单元格内容。
            float delta = pos.gridShift();
            for (var part : side == VerticalEdge.END ? outline.right() : outline.left()) {
                // 跨行的各格归入同一绘制组，右侧格负责共边。切分页尾时仅绘制本页的交集。
                if (part.edge().width() <= 0 || part.shared() != (side == VerticalEdge.SHARED)) continue;
                float start = part.from() == row ? first : Math.max(first, grid.offset(row, part.from()) + delta);
                float end = part.to() == row + m.cell().rows() ? last
                        : Math.min(last, grid.offset(row, part.to()) + delta);
                if (grid.joins() == Joins.MIXED) {
                    if (splitTop == null && headerEdge == null) {
                        start = PageUnits.nearestDot(y + start - m.upper().visible() / 2) - y;
                    }
                    if (splitBottom == null) {
                        // 交点按相接的两笔中较粗的一笔收尾，不得超过该行的边界。
                        var bottom = Lists.first(outline.bottom());
                        float visible = m.lower().visible();
                        float reach = Math.max(PdfBorders.pen(bottom.edge()), PdfBorders.pen(part.edge()));
                        float from = PageUnits.nearestDot(y + end - visible / 2);
                        end = Math.min(from + reach, PageUnits.nearestDot(y + end + visible / 2)) - y;
                    }
                } else if (grid.joins() == Joins.UNIFORM) {
                    var edge = part.edge();
                    if (splitTop == null && headerEdge == null) {
                        start = (Lists.first(outline.top()).shared() ? PageUnits.nearestDot(y + start - edge.width() / 2)
                                : far(y + start, edge)) - y;
                    }
                    if (splitBottom == null) {
                        float center = Lists.first(outline.bottom()).shared() ? y + end
                                : PdfBorders.bottomCenter(y + end, edge);
                        end = PdfBorders.firstDot(center, edge) - y;
                    }
                }
                if (end > start) canvas.border(x, y + start, x, y + end, part.edge());
            }
        }
    }

    // Word 把紧随内表的格尾编号画在内表底边。只借末行确有的留白，不能覆盖文字或边线。
    private static List<Band> fitCellMarker(Cell cell, List<Band> bands) {
        var blocks = cell.blocks();
        if (bands.size() < 2 || blocks.size() < 2 || Lists.last(bands).pageBefore()
                || !(Lists.last(bands).box().painter() instanceof PdfLines.LabelOnly label)
                || !(blocks.get(blocks.size() - 2) instanceof Table nested) || nested.position() != null
                || !(bands.get(bands.size() - 2).splitter() instanceof RowSlice row) || row.positions.isEmpty())
            return bands;
        // 各格可借用区间取交集，使用与绘制相同的垂直对齐结果。合并格、图形和浮表不借位。
        float room = Float.POSITIVE_INFINITY, inset = 0;
        for (var pos : row.positions) {
            var m = pos.measured();
            if (m.cell().rows() != 1 || !m.cell().textOnly()) return bands;
            var parts = m.cell().blocks();
            boolean empty = parts.size() == 1 && Lists.first(parts) instanceof Paragraph p
                    && p.inlines().isEmpty() && p.anchorsOnly() && p.formInlines() == null;
            float used = empty ? 0 : m.content().height() + CellPlacement.of(pos).shift();
            room = Math.min(room, pos.height() - m.top() - used);
            inset = Math.max(inset, m.bottom());
        }
        if (room - inset + .01f < label.up() + label.down()) return bands;
        var mark = Lists.last(bands);
        var box = mark.box().offset(0, -label.baseline() - label.down() - inset).resized(0, 0);
        var result = new ArrayList<>(bands);
        result.set(result.size() - 1, new Band(box, 0, 0, false, mark.advance(), mark.keepNext(), null, null));
        return result;
    }

    private record Measured(CellArea area, Frame frame, float x, Boundary upper, Boundary lower,
                            List<Band> lines, Box content, CellWrap.Fragmenter fragments) {
        Cell cell() { return area.cell(); }
        float width() { return area.width(); }

        Measured fragment(boolean startsCell, boolean startsText) {
            var fragment = area.fragment(startsCell, startsText);
            return area == fragment ? this : new Measured(fragment, frame, x, upper, lower, lines, content, fragments);
        }

        Measured inGrid(Grid grid) {
            var f = new Frame(grid, frame.row(), frame.outline(), frame.headerEdge(), frame.splitTop(), frame.splitBottom());
            return new Measured(area, f, x, upper, lower, lines, content, fragments);
        }

        Measured atCut(CutTop top, Edge bottom, Boundary upper, Boundary lower) {
            var f = new Frame(frame.grid(), frame.row(), frame.outline(), frame.headerEdge(), top, bottom);
            return new Measured(area, f, x, upper, lower, lines, content, fragments);
        }

        Measured withLines(List<Band> bands) {
            return withLines(bands, null);
        }

        Measured withLines(List<Band> bands, CellWrap.Fragmenter fragments) {
            return new Measured(area, frame, x, upper, lower, bands, stack(bands), fragments);
        }

        // 非环绕浮图不增加行高，但参加单元格内已有空白的垂直分配。
        float verticalSlack(float available) {
            float ink = content.height(), y = 0, gap = 0;
            if (cell().align().equals("center") || cell().align().equals("bottom")) {
                for (var image : area.images()) {
                    var d = image.drawing();
                    if (d.anchor().usesCellWidth() && d.anchor().wrap() == null)
                        ink = Math.max(ink, image.vertical().offset() + d.height());
                }
                for (var line : lines) {
                    for (var mark : line.box().wraps()) {
                        var drawing = mark.drawing();
                        var a = drawing.anchor();
                        if (a.wrap() == null && a.x().relative().equals("column")) {
                            ink = Math.max(ink, y + gap + a.y().offset() + drawing.height());
                        }
                    }
                    y += line.gapAfter(gap) + line.box().height();
                    if (line.cellSpace().artBelow() > 0) ink = Math.max(ink, y + line.cellSpace().artBelow());
                    y += line.clearance();
                    gap = line.after();
                }
            }
            return Math.max(0, available - top() - ink - bottom());
        }
        float height() { return top() + content.height() + bottom(); }
        float contentRoom(float room) { return room - top() - bottom(); }
        // 竖排文字的行长由格片决定，纵向合并时不能作为反推整组行高的需求。
        float spanMinimum() { return cell().writing().vertical() ? top() + bottom() : height(); }
        float top() { return cell().padding().top() + upper.inset(); }
        float bottom() { return cell().padding().bottom() + lower.inset(); }
    }

    // consumed 沿原网格累计。页首外框或重复表头替换共边产生的 seam 只作用于本片。
    private record Position(Measured measured, float top, float height, float consumed, float seam) {
        Position placed(Measured m, float y, float h) { return new Position(m, y, h, consumed, seam); }

        Position atTop(Measured m, float delta) {
            float h = Math.max(0, height + delta);
            return new Position(m, 0, h, consumed, seam + (h - height));
        }

        Position continuation(Measured m, float painted, float rest) {
            return new Position(m, 0, rest, consumed + Math.max(0, painted - seam), 0);
        }

        float gridShift() { return seam - consumed; }

        // 行界仍使用原网格坐标，片内只要求剩余空间。差值还包含首片已消费的行高和接缝的变化。
        Span demand(float needed) {
            int start = measured.frame().row(), end = start + measured.cell().rows();
            float nominal = measured.frame().grid().distance(start, end);
            return new Span(start, end, nominal + (needed - height));
        }
    }

    // 行内断点来自已切好的余格。原网格消耗量不含重复页眉、表头和新接缝。
    record CellBreak(int row, int column, int lines, float consumed, CellWrap.Cursor cursor) {
        static CellBreak of(Position p) {
            var m = p.measured();
            return new CellBreak(m.frame().row(), m.cell().column(), m.lines().size(), nearestLayoutUnit(p.consumed()),
                    m.fragments() == null ? null : m.fragments().cursor());
        }
    }

    // 行固有的列线与目标栏分开。普通表格的格坐标已含原始对齐量，侧绕只补目标区间的差。
    record RowExtent(float left, float right, Table table, String alignment, float following,
                     int shiftedPage, float paintingOffset, TableSlice.Point start) {
        RowExtent(float left, float right, Table floating) { this(left, right, floating, 0, 0); }
        RowExtent(float left, float right, Table floating, int shiftedPage, float offset) {
            this(left, right, floating, "", 0, shiftedPage, offset, TableSlice.Point.START);
        }

        RowExtent atGroup(int number) {
            return start.row() == number ? this : new RowExtent(left, right, table, alignment, following,
                    shiftedPage, paintingOffset, TableSlice.Point.at(number));
        }

        private TableSlice.Point point(Band remaining) {
            var slice = (RowSlice) remaining.splitter();
            return new TableSlice.Point(start.row(), slice.positions.stream().map(CellBreak::of).toList());
        }

        TableSlice slice(Cut cut, Band accepted, float x, float y) {
            var end = cut == null ? TableSlice.Point.at(start.row() + 1) : point(cut.rest());
            var box = accepted.box();
            return new TableSlice(table, start, end, new TextWrap.Exclusion(x, x + width(), y, y + box.height()),
                    box.notes().stream().map(Note::key).toList());
        }

        boolean positioned() { return table.position() != null; }
        float width() { return right - left; }

        float shift(float start, float available) {
            return positioned() ? left : start + table.alignedOffset(available, width(), alignment) - left;
        }

        // 个别旧版首片可以画入下边距。换页后仍使用相同的拆行器，表头和续行都不带这次偏移。
        float topShift(int page) { return page == shiftedPage ? paintingOffset : 0; }

        RowExtent inColumn(Paper paper, Columns columns, FixedWrapPlan.Cursor cursor, Band remainder) {
            if (!positioned()) return this;
            var from = remainder == null ? start : point(remainder);
            float x = FloatingTables.horizontal(table, width(), paper, columns, cursor, from, -1, null).x();
            return new RowExtent(x, x + width(), table, alignment, following, shiftedPage, paintingOffset, from);
        }
    }

    // 行内表与锚图是否需要格内绕排无关。按同一段距、避让和前缀占高计算末块实际净空。
    List<Band> nested(Table table, CellArea area, float height, float originalHeight,
                      List<Band> before, boolean last, CellWrap wrap) throws IOException {
        float room = 0;
        if (last && originalHeight > height && table.fixed() && canReduce(before)
                && (wrap == null || wrap.clearTail())) {
            room = height - (wrap == null ? stack(before).height() : wrap.nextTop());
        }
        var grid = widths.nested(table, area, height);
        var plan = new TablePlan(table, area.contentWidth(), height, 0, grid, originalHeight, room);
        return compose(plan, table.rows().size(), null, wrap);
    }

    // 固定行下部可能只有原设高的留白。按每格实际文本下沿判断遮挡，沿用绘制的垂直分配。
    private static float nestedGap(CellWrap wrap, List<List<Measured>> rows, float[] heights) {
        if (wrap == null || wrap.zones().isEmpty()) return 0;
        var content = new ArrayList<TextWrap.Exclusion>();
        float top = 0;
        for (int i = 0; i < rows.size(); i++) {
            for (var m : rows.get(i)) {
                if (m.cell().rowDrawings().isEmpty() && m.cell().blocks().stream().allMatch(
                        block -> block instanceof Paragraph p && p.formInlines() == null && p.emptyMark())) continue;
                float h = sum(heights, i, i + m.cell().rows());
                var cell = CellPlacement.of(new Position(m, top, h, 0, 0));
                float x = cell.textLeft(m.x()), y = cell.textTop(top);
                float end = Math.min(top + h, y + m.content().height());
                if (end > y) content.add(new TextWrap.Exclusion(x, x + m.area().contentWidth(), y, end));
            }
            top += heights[i];
        }
        return wrap.gap(content);
    }

    List<Band> layout(Table table, float available, float pageHeight, float offset) throws IOException {
        return layout(table, available, pageHeight, offset, null, widths.grid(table, available, pageHeight, null), 0, 0);
    }

    List<Band> layout(Table table, float available, float pageHeight, float offset, Map<Band, RowExtent> extents,
                      TableGrid grid, float originalHeight, float tailRoom) throws IOException {
        return compose(new TablePlan(table, available, pageHeight, offset, grid, originalHeight, tailRoom),
                table.rows().size(), extents, null);
    }

    // 续页表头沿用已经求得的列和与首行表体的共边。遇到内外侧环绕时仅重新度量表头。
    private record TablePlan(Table table, float available, float pageHeight, float offset, TableGrid grid,
                             float originalHeight, float tailRoom) {}

    private List<Band> compose(TablePlan plan, int count, Map<Band, RowExtent> extents, CellWrap wrap) throws IOException {
        var table = plan.table();
        var grid = plan.grid();
        float available = plan.available(), pageHeight = plan.pageHeight(), offset = plan.offset();
        float originalHeight = plan.originalHeight();
        float width = grid.width();
        float[] columns = new float[grid.sizes().length + 1];
        for (int i = 0; i < grid.sizes().length; i++) columns[i + 1] = columns[i] + grid.sizes()[i];

        List<Row> rows = table.rows();
        var outlines = tableBorders.of(table);
        var borders = boundaries(rows);
        var outer = table.outer();
        var outerJoint = outer == null ? null : new BorderRules.Part(0, columns.length - 1, Border.NONE.edge(), true);
        float borderShift = table.separateBorderShift();
        var pageBottom = new float[rows.size() + 1];
        // 首格定位图需要页底的净高，不能只看已测量各格的边线。
        for (int i = 0; i < rows.size(); i++) {
            for (Cell c : rows.get(i).cells()) {
                // 同一合并组内的每个物理行界都可能变成页底。续格可以逐行指定不同的外框。
                for (int n = 0; n < c.rows(); n++) {
                    var edge = n < c.mergeEdges().size() ? c.mergeEdges().get(n).bottom() : c.borders().pageBottom();
                    int end = i + n + 1;
                    pageBottom[end] = Math.max(pageBottom[end], edge.width());
                }
            }
        }
        var coordinates = new Grid(columns, new double[rows.size() + 1], borders, pageBottom, table, joins(table, outlines),
                outerJoint, borderShift, new RowDemand[rows.size()], new float[rows.size()], pageHeight, originalHeight, 0);
        var uppers = borders;
        var lowers = borders;
        if (outer != null) {
            uppers = new Boundary[rows.size()];
            lowers = new Boundary[rows.size() + 1];
            for (int i = 0; i < rows.size(); i++) {
                uppers[i] = Boundary.separate(rows.get(i), i == 0 ? outer.top() : null, true);
                lowers[i + 1] = Boundary.separate(rows.get(i), i + 1 == rows.size() ? outer.bottom() : null, false);
            }
        }
        var data = new ArrayList<List<Measured>>();
        var merged = new ArrayList<Span>();
        float[] heights = new float[count];
        for (int i = 0; i < count; i++) {
            Row row = rows.get(i);
            float x = table.position() != null ? offset : table.alignedOffset(available, width, row.alignment())
                    + table.rowShift(row, grid.sizes());
            // 最小行高只限定两条边框之间的空间。固定行高已包含上边框，末行还要加下边框。
            float minimum = row.height();
            if (row.continuation() != null) {
                var paragraph = row.continuation();
                var style = paragraph.style();
                // 有正文的末段已经排过段前距。空段或隐去结束标记后的默认空段保留前后段距。
                float before = paragraph.inlines().isEmpty() ? style.before() : 0;
                var mark = stack(text.layout(endMark(paragraph), width, pageHeight, before, style.after(), true));
                minimum = Math.max(minimum, row.top() + mark.height() + row.bottom());
            }
            var demand = RowDemand.measure(table, i, minimum, uppers[i], lowers[i + 1]);
            coordinates.constraints()[i] = demand;
            float contentHeight = 0;
            var cells = new ArrayList<Measured>();
            for (Cell c : row.cells()) {
                float left = columns[c.column()];
                float w = columns[c.column() + c.columns()] - left;
                Insets pad = c.padding();
                if (outer != null) {
                    float l = separateLeft(row, c);
                    float r = separateRight(row, c, columns.length - 1);
                    left += l;
                    w = Math.max(1, w - l - r);
                }
                // 在网格中反转合并格的整个区间，保留原文、段落方向和遍历顺序。
                if (table.bidiVisual()) left = width - left - w;
                float cellHeight = pageHeight - pad.top() - pad.bottom() - uppers[i].inset()
                        - lowers[i + c.rows()].inset();
                // 合并格、指定行高仍保留原有裁切。自动高的普通格使用整栏可能生效的页底边线。
                float wrapHeight = row.exact() || row.height() > 0 || c.rows() != 1 ? Float.POSITIVE_INFINITY
                        : cellHeight - Math.max(0, coordinates.pageAdjustment(i + 1, lowers[i + 1]));
                var area = CellArea.of(table, grid, c, w, wrapHeight,
                        (label, span) -> flow.textBoxes.fit(label, span, Math.max(1, cellHeight)));
                List<Band> bands;
                CellWrap.Fragmenter fragments = null;
                if (c.writing().vertical()) {
                    // 竖排的可用行长由最终行高决定。此时只用段落标记为全竖排的空行留位。
                    bands = List.of();
                    if (c.rows() == 1 && !row.exact() && !c.blocks().isEmpty()
                            && Lists.first(c.blocks()) instanceof Paragraph p) {
                        bands = text.layout(endMark(p), w, pageHeight, 0, 0, true);
                    }
                } else {
                    float original = demand.singleCell(table, row.cells().size(), c)
                            ? demand.originalHeight(cellHeight, pageHeight, originalHeight) : 0;
                    var content = flow.cellBands(area, Math.max(1, cellHeight), original);
                    area = content.area();
                    bands = content.lines();
                    fragments = content.fragments();
                    if (fragments == null) bands = fitCellMarker(c, bands);
                }
                var frame = new Frame(coordinates, i, outlines.get(c), null, null, null);
                var measured = new Measured(area, frame, x + left, uppers[i], lowers[i + c.rows()],
                        bands, stack(bands), fragments);
                cells.add(measured);
                if (c.rows() > 1) merged.add(new Span(i, i + c.rows(), measured.spanMinimum()));
                if (c.rows() == 1) contentHeight = Math.max(contentHeight, measured.height());
            }
            coordinates.intrinsic()[i] = contentHeight;
            heights[i] = demand.allocate(pageHeight, originalHeight, contentHeight, cells);
            data.add(cells);
        }

        distribute(merged, coordinates, heights, 0);
        float gap = nestedGap(wrap, data, heights);
        // 末行仅收回纯空白。实际避让和末块余量共用一次测量，重复表头不继承原片的格内障碍。
        int last = count - 1;
        if (plan.tailRoom() > gap && last > 0 && count == rows.size()
                && outer == null && table.position() == null && table.frame() == null
                && rows.stream().allMatch(row -> row.exact() && !row.header()
                && row.cells().stream().allMatch(c -> c.rows() == 1))) {
            float room = plan.tailRoom() - gap - sum(heights, 0, last);
            heights[last] = coordinates.constraints()[last].tail(pageHeight, room, room + originalHeight - pageHeight, data.get(last));
        }
        for (int i = 0; i < heights.length; i++) {
            coordinates.rows()[i + 1] = coordinates.rows()[i] + heights[i];
        }
        var result = new ArrayList<Band>();
        Header repeat = null;
        boolean inHeader = true;
        for (int i = 0; i < count;) {
            int end = i + 1;
            float top = 0;
            var positions = new ArrayList<Position>();
            for (int j = i; j < end; j++) {
                inHeader &= rows.get(j).header();
                for (var m : data.get(j)) {
                    int next = j + m.cell().rows();
                    end = Math.max(end, next);
                    float span = sum(heights, j, next);
                    var measured = m.cell().writing().vertical() ? vertical(m, span, table.legacy()) : m;
                    positions.add(new Position(measured, top, span, 0, 0));
                }
                top += heights[j];
            }
            var first = rows.get(i);
            // 新版表头只连到表内的下一行。若全表都是表头，末行与表后段落只服从显式同页设置。
            boolean keepNext = inHeader && end < rows.size() && !table.legacy() || rows.get(end - 1).keepNext();
            // 新版浮表的普通行遇到 cantSplit 仍可在内容断点分片，首片必须容纳最小行高。
            boolean keep = inHeader || end > i + 1 || first.exact() || keepNext
                    || first.cantSplit() && (table.position() == null || table.legacy());
            float minimum = end == i + 1 ? coordinates.constraints()[i].minimum(pageHeight) : 0;
            float height = top;
            var joint = borders[i];
            float pageRule = first.pageTopRule();
            boolean change = repeat != null || i > 0 && (joint.inset() != pageRule || joint.offset() != pageRule / 2);
            var band = rowBand(positions, height, minimum, table.pageBefore(i), keepNext, keep, repeat, change);
            if (inHeader && end < rows.size() && !rows.get(end).header()) {
                // 重复表头的下边由续行绘制。先扣除原共边的半份占位，新共边全部计入续行。
                var bottom = borders[end];
                var head = new ArrayList<>(result);
                head.add(outer == null ? band.withBox(row(positions, height - bottom.inset(), bottom)) : band);
                if (end == count) return head;
                var cells = positions.stream().map(Position::measured).filter(m -> m.lower() == bottom)
                        .map(Measured::cell).toList();
                var box = stack(head);
                boolean facing = box.requests().stream().anyMatch(r -> r instanceof PageContent.Graphic g && g.side() != null);
                repeat = new Header(box, cells, rows.get(end - 1).bottomRule(), table.legacy(),
                        facing ? new HeaderSides(plan, end) : null);
            }
            if (extents != null && table.position() == null) {
                float left = table.alignedOffset(available, width, first.alignment());
                float following = (float) (coordinates.rows()[heights.length] - coordinates.rows()[end]);
                extents.put(band, new RowExtent(left, left + width, table, first.alignment(), following, 0, 0, TableSlice.Point.START));
            }
            if (i == 0 && gap > 0) {
                var space = band.cellSpace();
                band = band.withCellSpace(space.withBefore(space.before() + gap));
            }
            result.add(band);
            i = end;
        }
        return result;
    }

    private record Span(int start, int end, float required) {}

    // 初排、栏高变化、续格都在实际末行分配。较早行界已增加的高度可以同时满足后面的跨行格。
    private static void distribute(List<Span> spans, Grid grid, float[] heights, int first) {
        spans.sort(java.util.Comparator.comparingInt(Span::end));
        for (var span : spans) {
            float allocated = sum(heights, span.start() - first, span.end() - first);
            heights[span.end() - 1 - first] += grid.constraints()[span.end() - 1].extra(span.required(), allocated);
        }
    }

    // 位置、后续拆分的断点和分段竖边必须看到同一份行界。已经提交的首片仍引用原网格。
    private float reframe(List<Position> positions, Grid grid, int first, float[] heights, float capacity,
                          List<Span> spans) throws IOException {
        distribute(spans, grid, heights, first);
        var target = grid.group(first, heights, capacity);
        for (int i = 0; i < positions.size(); i++) {
            var pos = positions.get(i);
            var m = pos.measured().inGrid(target);
            int from = m.frame().row(), to = from + m.cell().rows();
            float top = pos.top() + (target.distance(first, from) - grid.distance(first, from));
            float h = pos.height() + (target.distance(from, to) - grid.distance(from, to));
            if (m.cell().writing().vertical() && !m.lines().isEmpty() && Math.abs(h - pos.height()) > .01f)
                m = vertical(m, h, grid.table().legacy());
            positions.set(i, pos.placed(m, top, h));
        }
        int end = first + heights.length;
        return target.distance(first, end) - grid.distance(first, end);
    }

    private static boolean plainTop(Cell cell) {
        return (cell.align().isEmpty() || cell.align().equals("top"))
                && cell.blocks().stream().allMatch(b -> b instanceof Paragraph p && !p.style().floatingFrame()
                && p.inlines().stream().noneMatch(DrawingRun.class::isInstance));
    }

    // 内表末行和外行消减同一块设高。若外行还需处理绕排或脚注，内表也不能先行压缩。
    private static boolean canReduce(List<Band> lines) {
        return lines.stream().noneMatch(line -> line.box().hasWrapping() || !line.box().notes().isEmpty());
    }

    private static boolean fitsCells(List<Measured> cells, float height) {
        return !cells.isEmpty() && cells.stream().allMatch(m -> m.cell().rows() == 1
                && m.height() <= height + .01f && !m.cell().writing().vertical() && m.cell().rowDrawings().isEmpty()
                && canReduce(m.lines()));
    }

    private static Paragraph endMark(Paragraph p) {
        return new Paragraph(p.style(), p.base(), new Marker("", p.base(), false, "", ""), List.of());
    }

    private Measured vertical(Measured m, float height, boolean legacy) throws IOException {
        var cell = m.cell();
        var direction = cell.writing();
        boolean fromLeft = direction.degrees() < 0 || direction.reverseColumns();
        float left = cell.leftInset();
        float right = Math.max(cell.padding().right(), cell.borders().right().width() / 2);
        // 旧版只计入起始侧的左右内边距，末侧保留半根边线；新版两侧都参与居中。
        if (legacy && fromLeft) right = cell.borders().right().width() / 2;
        if (legacy && !fromLeft) left = cell.borders().left().width() / 2;
        float width = m.width() - left - right;
        float length = Math.max(0, height - m.top() - m.bottom());
        var layout = flow.cellBands(m.area().vertical(length), Math.max(1, width), 0);
        var content = stack(layout.lines(), direction.reverseColumns());
        float slack = width - Math.max(content.height(), layout.freeRight());
        float offset = switch (cell.align()) {
            case "center" -> (legacy ? slack : Math.max(0, slack)) / 2;
            case "bottom" -> legacy ? slack : Math.max(0, slack);
            default -> 0;
        };
        float start = fromLeft ? left + offset : m.width() - right - offset;
        float dx = (direction.reverseColumns() ? start + content.height() : start) - m.area().left();
        // 旋转前的可用行长来自当前格片。段内对齐、空段和段距都已在这个坐标系中排好。
        float dy = direction.degrees() < 0 ? length : 0;
        var rotated = content.decorated(length,
                (canvas, x, y) -> canvas.vertical(content, x + dx, y + dy, direction.degrees()), 0);
        return m.withLines(List.of(new Band(rotated, 0, 0, false, false, false, null)));
    }

    private record Header(Box box, List<Cell> cells, float rule, boolean legacy, HeaderSides sides) {}

    private final class HeaderSides {
        private final TablePlan plan;
        private final int count;
        private Box odd, even;

        HeaderSides(TablePlan plan, int count) {
            this.plan = plan;
            this.count = count;
        }

        Box forSheet(boolean oddPage) throws IOException {
            var ready = oddPage ? odd : even;
            if (ready != null) return ready;
            try (var sheet = inputs.onSheet(oddPage)) {
                var box = stack(compose(plan, count, null, null));
                if (oddPage) odd = box;
                else even = box;
                return box;
            }
        }
    }

    // 在检查表头避让和可用空间之前选择对应纸面的内容，不写回源行。
    Band forSheet(Band band, boolean odd) throws IOException {
        if (!(band.splitter() instanceof RowSlice row) || band.columnStart() == null) return band;
        var repeat = row.repeat;
        if (repeat == null || repeat.sides() == null) return band;
        var box = repeat.sides().forSheet(odd);
        var header = new Header(box, repeat.cells(), repeat.rule(), repeat.legacy(), repeat.sides());
        return rowBand(row.positions, row.height, row.minimum, band.pageBefore(), band.keepNext(), row.keep, header, true);
    }

    // 先按目标栏的实际空间试放表头。新版不为重复表头强拆整行。放不下时只取消
    // 本次重复，按表格上外框重新起排，续片仍有资格带表头。
    private Start rowStart(List<Position> positions, float height, float minimum, boolean keep,
                           Header repeat, float space) throws IOException {
        if (repeat != null) {
            float available = space - repeat.box().height();
            if (available > 0) {
                var row = firstRow(positions, height, minimum, keep, repeat, true);
                if (row.fitHeight() <= available + .01f || row.cut(available, repeat.legacy()) != null)
                    return new Start(row, repeat.box());
            }
        }
        return new Start(firstRow(positions, height, minimum, keep, repeat, false), null);
    }

    // 换页或换栏后，续行不再和原来的上一行共边。有重复表头时需逐格重新判断线型和宽度。
    private Band firstRow(List<Position> positions, float height, float minimum, boolean keep,
                          Header repeat, boolean underHeader) {
        Header header = underHeader ? repeat : null;
        var first = new IdentityHashMap<Cell, Edge>();
        float top = 0, outer = 0, padding = 0, old = 0;
        boolean continued = false, insideRow = false;
        for (var pos : positions) {
            if (pos.top() != 0) continue;
            var m = pos.measured();
            // 合并起点保留内容归属。选边和度量都按切点下方的物理格，避免把首格顶线带到下一页。
            var cut = m.frame().splitTop();
            var borders = cut == null ? m.cell().borders() : cut.borders();
            first.put(m.cell(), borders.top());
            top = Math.max(top, borders.top().width());
            outer = Math.max(outer, borders.pageTop().width());
            padding = Math.max(padding, m.cell().padding().top());
            old = Math.max(old, m.upper().inset());
            continued |= pos.consumed() > 0;
            insideRow |= pos.consumed() > 0 && (cut == null || cut.insideRow());
        }
        boolean separate = !positions.isEmpty() && Lists.first(positions).measured().frame().separate();
        var edges = header == null || separate ? null : BorderRules.underHeader(header.cells(), first);
        Boundary seam;
        if (separate) {
            // 独立格框与表头不共边。新版拆行续片在格内留出一笔表框宽度，格线位置不变。
            // 从行本身的格距重新算起，跨越第三页时不能再叠加上一片的预留。
            var frame = Lists.first(positions).measured().frame();
            var table = frame.grid().table();
            var cellTop = Boundary.separate(table.rows().get(frame.row()), null, true);
            float outerWidth = table.outer().top().width();
            float extra = header == null || continued && !header.legacy() ? outerWidth : 0;
            seam = new Boundary(cellTop.inset() + extra, cellTop.offset() + (header == null ? extra : 0), cellTop.visible());
        } else {
            // 新版重复表头下，完整续格只预留本格顶线，行内拆分才沿用页首外框。
            float visible = header == null ? outer : Math.max(top, header.rule());
            float inset;
            if (header == null) inset = outer;
            else if (continued && !header.legacy()) inset = insideRow ? outer : top;
            else inset = Math.max(top, header.rule() - padding);
            seam = new Boundary(inset, visible / 2, visible);
        }
        var shifted = new ArrayList<Position>();
        float delta = seam.inset() - old;
        for (var pos : positions) {
            var m = pos.measured();
            if (pos.top() == 0) {
                var f = m.frame();
                if (edges != null)
                    f = new Frame(f.grid(), f.row(), f.outline(), edges.get(m.cell()), f.splitTop(), f.splitBottom());
                if (separate && header == null)
                    f = new Frame(f.grid(), f.row(), f.outline(), null,
                            new CutTop(f.grid().table().outer(), false), f.splitBottom());
                var start = new Measured(m.area(), f, m.x(), seam, m.lower(), m.lines(), m.content(), m.fragments());
                shifted.add(pos.atTop(start, delta));
            } else shifted.add(pos.placed(m, pos.top() + delta, pos.height()));
        }
        return rowBand(shifted, Math.max(0, height + delta), Math.max(0, minimum + delta),
                false, false, keep, repeat, false);
    }

    // 只有外层排版确定页眉、页脚、脚注和前文占用后，才知道表格行的真实可用高度。
    private Band rowBand(List<Position> positions, float height, float minimum,
                                boolean pageBefore, boolean keepNext, boolean keep, Header repeat,
                                boolean changeAtStart) {
        // 跨页后每段都保留最小行高，页尾不足时先换页，避免把下一页的表格拆进页脚上方。
        // 同页两行各占一半共边。若在此处换页，PdfCanvas.joint 会改画本表外框，
        // 此时应从共边上沿起计入整条下边框。外框也可能比半条共边更细。
        float outer = 0, shared = 0;
        for (var pos : positions) {
            var m = pos.measured();
            if (pos.top() + pos.height() < height - .01f) continue;
            if (m.frame().separate()) {
                var table = m.frame().grid().table();
                if (m.frame().row() + m.cell().rows() < table.rows().size()) outer = table.outer().bottom().width();
                continue;
            }
            outer = Math.max(outer, m.cell().borders().pageBottom().width());
            shared = Math.max(shared, m.lower().inset());
        }
        float reserve = outer - shared;
        float required = height;
        for (var pos : positions) {
            var m = pos.measured();
            if (m.fragments() != null && !m.frame().grid().table().rows().get(m.frame().row()).exact()) {
                required = Math.max(required, pos.top() + m.top() + m.fragments().required() + m.bottom());
            }
        }
        if (!positions.isEmpty()) {
            var f = Lists.first(positions).measured().frame();
            if (f.separate() && repeat == null) {
                changeAtStart = f.row() > 0 && f.splitTop() == null
                        && f.grid().table().outer().top().width() > 0;
            }
        }
        var slice = new RowSlice(positions, height, minimum, keep, repeat, reserve);
        return new Band(row(positions, height, null), 0, 0, pageBefore, Break.LINE, keepNext,
                repeat == null ? null : repeat.box(), slice,
                changeAtStart ? space -> rowStart(positions, height, minimum, keep, repeat, space) : null,
                reserve + (required - height));
    }

    // 必需高只按目标页的完整净容量求值，当前栏余量留给同页组判断和拆行。
    record PageSpace(float capacity, float nominal, float emptyMargin) {
        Band resolve(Band band) throws IOException {
            return band.splitter() instanceof RowSlice row ? row.allocate(band, this) : band;
        }
    }

    static Table owner(Band band) {
        return band.splitter() instanceof RowSlice row && !row.positions.isEmpty()
                ? Lists.first(row.positions).measured().frame().grid().table() : null;
    }

    // 旧版禁止拆行的原始行可作为一个整体试放。续片已经消费过部分内容，
    // 不能因继承了行属性再要求整行；合并行、固定裁切和重复表头另有分片约束。
    static boolean keepWhole(Band band, float left, float top, PdfMargin.Floor floor) throws IOException {
        if (!(band.splitter() instanceof RowSlice row) || !row.keep || row.merged || row.repeat != null
                || row.positions.isEmpty() || !band.box().notes().isEmpty() || !band.box().wraps().isEmpty()) return false;
        var frame = Lists.first(row.positions).measured().frame();
        var table = frame.grid().table();
        if (!table.legacy() || table.position() != null || table.frame() != null) return false;
        var source = table.rows().get(frame.row());
        if (!source.cantSplit() || source.exact() || source.header()) return false;
        var space = floor.freeSpace();
        return space != null && band.box().painter() instanceof RowPaint paint && paint.clear(space, left, top);
    }

    // 一个测量带可以包含多个物理行。段前分页选第一个强制行界，同页约束选最后一个可拆行界。
    record Seam(RowSlice owner, float top, int row, Boundary lower, Boundary upper, float reserve, boolean required) {
        Trial trial(boolean retain) throws IOException {
            return owner.cut(this, retain ? new Parts[owner.positions.size()] : null);
        }

        Cut cut() throws IOException { return finish(trial(false)); }

        // 格内只扣本行界的下边线。合并格末行的外框留给末片。
        float available(Position pos) {
            var m = pos.measured();
            return top - pos.top() + (m.cell().rows() > 1 ? m.lower().inset() - lower.inset() : 0);
        }
    }

    enum SplitPolicy { NORMAL, WITHIN_HEADER, RELAX_KEEP }

    static Seam between(Band line) {
        return between(line, line.box().height(), SplitPolicy.NORMAL);
    }

    static Seam between(Band line, float room, SplitPolicy policy) {
        return line.splitter() instanceof RowSlice row && row.merged ? row.boundary(room, policy) : null;
    }

    // 试排净空已经扣除行底外框。各格携带同一次试切的首片和余片，提交前不再按实占高重切。
    // 行界穿过合并格时，完整格没有可撤回的格片。末注来源按落入首片的格序记录。
    private record Selection(float net, Parts[] cells, Seam seam, int lastCall) {}

    // 试排只取得本次选中的断点和实际引用。决定采用后才生成绘制框和续行。
    record Trial(float fitHeight, List<Note> notes, Supplier<Cut> build, Selection selection) {
        static Trial of(Cut cut) {
            return cut == null ? null : new Trial(cut.first().fitHeight(), cut.first().box().notes(), () -> cut, null);
        }

        Cut finish() { return build.get(); }

        Trial beforeLastNote() throws IOException {
            if (selection == null || selection.seam() == null || selection.lastCall() < 0) return null;
            var next = selection.seam().owner().beforeNote(selection);
            return next != null && next.notes().size() < notes.size() && next.prefixOf(this) ? next : null;
        }

        boolean prefixOf(Trial other) {
            return notes.size() <= other.notes().size() && notes.equals(other.notes().subList(0, notes.size()));
        }
    }

    private static Cut finish(Trial trial) { return trial == null ? null : trial.finish(); }

    // 一次脚注搜索中的输入行、边框和栏位不变。重排或换栏后使用新的输入，不能把旧断点带过去。
    static final class NoteCuts {
        private final Band band;
        private final RowSlice row;
        private final boolean legacy, force;
        private final float available;
        private final List<CellCuts> cells;

        NoteCuts(Band band, boolean legacy, boolean force, float available) {
            this.band = band;
            this.legacy = legacy;
            this.force = force;
            this.available = available;
            row = !legacy && band.splitter() instanceof RowSlice r && r.positions.size() > 1 && r.sameTop() ? r : null;
            cells = row == null ? List.of() : row.cuts();
        }

        Trial at(float room) throws IOException {
            if (!legacy && band.splitter() instanceof RowSlice r && r.merged)
                return band.canCut(room) ? r.choose(room, force, available, null, true) : null;
            if (row == null) return Trial.of(band.cut(room, force, legacy ? room : available));
            return band.canCut(room) ? select(room, null) : null;
        }

        Trial extend(Trial base, float room) throws IOException {
            if (room + .01f < base.fitHeight()) return null;
            if (row != null) return select(room, base.selection());
            var selection = base.selection();
            if (selection == null || selection.seam() == null) return null;
            var from = selection.seam();
            var next = from.owner().boundary(room, SplitPolicy.NORMAL);
            if (next == null || next.row() <= from.row()) return null;
            // 退回引用后，余量可能还放得下其它完整行。仍只接纳与已有引用序列一致的格片。
            var cut = next.trial(true);
            while (cut != null && cut.notes().size() > base.notes().size()) cut = cut.beforeLastNote();
            return cut;
        }

        private Trial select(float room, Selection base) throws IOException {
            boolean forced = base == null && force;
            float space = base == null ? available : room;
            if (!row.allows(forced, space)) return null;
            float net = room - row.adjustment();
            float lower = base == null ? 0 : base.net();
            if (base != null && net <= lower) return null;
            var selected = new Parts[cells.size()];
            boolean advanced = false;
            for (int i = 0; i < cells.size(); i++) {
                var prior = base == null ? null : base.cells()[i];
                var next = cells.get(i).at(net, forced, prior, lower);
                if (prior != null) {
                    // 增排不能改变任何一格已选中的引用。最小行高可能掩盖真实的文字进展。
                    var before = prior.first();
                    var after = next.first();
                    if (!after.content().notes().equals(before.content().notes())
                            || after.lines().size() < before.lines().size()) next = prior;
                    else advanced |= after.lines().size() > before.lines().size() || after.height() > before.height();
                }
                selected[i] = next;
            }
            return base != null && !advanced ? null : row.plan(net, forced, selected, null);
        }
    }

    // 只在同一次行试排内复用。上次确实通过和未通过的边界来自切分器，
    // 动态格还须逐层满足原内表的断点，不能从首片绘制高度反推可用区间。
    static final class SplitRange {
        private interface Check { boolean accepts(float room); }
        private float from = Float.NEGATIVE_INFINITY, until = Float.POSITIVE_INFINITY;
        private Check nested;

        boolean accepts(float room) {
            return from <= room + .01f && room + .01f < until && (nested == null || nested.accepts(room));
        }

        void discard() { from = Float.POSITIVE_INFINITY; }

        SplitRange child(float offset, float end) {
            var child = new SplitRange();
            nested = room -> room > offset && room < end && child.accepts(room - offset);
            return child;
        }
    }

    private record Window(SplitRange range, boolean force, Parts parts) {}
    private final class CellCuts {
        private final Measured cell;
        private final boolean dynamic;
        private final List<Window> used = new ArrayList<>();

        CellCuts(Measured cell) {
            this.cell = cell;
            dynamic = cell.fragments() != null || cell.lines().stream()
                    .anyMatch(b -> b.cellSpace().nested() != null || b.splitter() != null);
        }

        private Parts query(float room, boolean force, int stop) throws IOException {
            float limit = cell.contentRoom(room);
            for (var w : used)
                if (w.force() == force && w.range().accepts(limit)
                        && (dynamic || w.parts().first().lines().size() <= stop)) return w.parts();
            var range = new SplitRange();
            var parts = splitCell(cell, room, force, range, stop);
            if (stop == cell.lines().size() && range.from < range.until) used.add(new Window(range, force, parts));
            return parts;
        }

        // 同一内表行带可包含多个断点，新增引用也可能排在原引用前。沿用已接纳的完整引用序列，
        // 只在整格扩展越过它时核实中间断点。相同的分片区间直接沿用首片和余片。
        private Parts nested(float room, boolean force, Parts prior, float lower) throws IOException {
            var full = query(room, force, cell.lines().size());
            if (prior == null) return full;
            var accepted = prior.first().content().notes();
            if (full.first().content().notes().equals(accepted)) return full;
            int low = (int) Math.floor(lower * 20) + 1, high = (int) Math.ceil(room * 20) - 1;
            var best = prior;
            while (low <= high) {
                int mid = low + (high - low) / 2;
                var cut = query(mid / 20f, force, cell.lines().size());
                if (cut.first().content().notes().equals(accepted)) {
                    best = cut;
                    low = mid + 1;
                } else high = mid - 1;
            }
            return best;
        }

        Parts at(float room, boolean force, Parts prior, float lower) throws IOException {
            if (dynamic) return nested(room, force, prior, lower);
            // 仅延伸到本格第一条尚未获准的引用。引用前的孤行和连段仍由原断行器处理。
            var lines = cell.lines();
            int stop = lines.size();
            if (prior != null) {
                int start = prior.first().lines().size();
                stop = start;
                while (stop < lines.size() && lines.get(stop).box().notes().isEmpty()) stop++;
                if (stop == start) return prior;
            }
            return query(room, force, stop);
        }
    }

    private final class RowSlice implements Splitter {
        private final List<Position> positions;
        private final float height, minimum, reserve;
        private final boolean keep, merged;
        private final Header repeat;

        RowSlice(List<Position> positions, float height, float minimum, boolean keep, Header repeat, float reserve) {
            this.positions = positions;
            this.height = height;
            this.minimum = minimum;
            this.keep = keep;
            this.repeat = repeat;
            this.reserve = reserve;
            this.merged = positions.stream().anyMatch(p -> p.measured().cell().rows() > 1);
        }

        Band allocate(Band band, PageSpace page) throws IOException {
            float capacity = page.capacity(), nominal = page.nominal();
            if (positions.isEmpty() || band.box().height() != height) return band;
            var first = Lists.first(positions);
            var frame = first.measured().frame();
            var grid = frame.grid();
            if (grid.table().position() != null || grid.table().frame() != null) return band;
            if (merged) return allocateGroup(band, grid, capacity);
            var demand = grid.constraints()[frame.row()];
            // 已有内容或脚注压缩的是当前页余量，不能据此改短原始设高。
            float targetMin = demand.minimum(capacity, first.measured().upper());
            if (demand.exact()) {
                if (!demand.wholePage() || first.consumed() > 0
                        || height == demand.specified() && !demand.recoverable(capacity, nominal)) return band;
            } else if (Math.abs(targetMin - minimum) < .01f) return band;
            float content = 0;
            var cells = new ArrayList<Measured>(positions.size());
            for (var pos : positions) {
                var m = pos.measured();
                // 单格整页设高允许内表末行回收空白。目标版心变化后从格源重测，
                // 不能把首页已经收回的内表空白带到次页，也不能只缩外框而裁掉内表。
                // 新版首次试排还未结算外框。版心相同而可回收的空白改变时，也须重测内表。
                if (demand.singleCell(grid.table(), positions.size(), m.cell())
                        && (grid.capacity() != capacity || demand.recoverable(grid.capacity(), grid.nominal())
                            != demand.recoverable(capacity, nominal))
                        && m.cell().blocks().stream().anyMatch(Table.class::isInstance)) {
                    float h = capacity - m.top() - m.bottom();
                    var layout = flow.cellBands(m.area(), Math.max(1, h),
                            demand.originalHeight(h, capacity, nominal));
                    m = m.withLines(layout.lines(), layout.fragments());
                }
                cells.add(m);
                if (!m.cell().writing().vertical()) content = Math.max(content, m.height());
                else if (first.consumed() == 0) content = Math.max(content, grid.intrinsic()[frame.row()]);
            }
            float target = demand.exact() ? demand.allocate(capacity, nominal, content, cells) : Math.max(targetMin, content);
            // 兼容模式 15 的固定行仍按原高绘制。仅在空页、底部空白可容纳整框且
            // 正文都在版心内时，让空白部分跨过版心。脚注、页脚内容和环绕不得重叠。
            if (demand.exact() && !grid.table().legacy() && target < height
                    && height - target <= page.emptyMargin() && cells.stream().allMatch(m -> plainTop(m.cell()))) {
                var box = band.box();
                return band.withBox(box.resized(height, height - target));
            }
            if (Math.abs(target - height) < .01f && Math.abs(targetMin - minimum) < .01f
                    && Lists.first(cells) == first.measured()) return band;
            var adjusted = new ArrayList<Position>(positions.size());
            for (int i = 0; i < positions.size(); i++) {
                var pos = positions.get(i);
                var m = cells.get(i);
                if (m.cell().writing().vertical()) m = vertical(m, target, grid.table().legacy());
                adjusted.add(pos.placed(m, pos.top(), target));
            }
            return resize(band, adjusted, target, targetMin);
        }

        // 不重排已消费的行。只给尚未落页的物理行分配新高度，跨行边线和拆分断点
        // 使用同一份局部行界。首片一旦提交，后续试排不改原片的网格。
        private Band allocateGroup(Band band, Grid grid, float capacity) throws IOException {
            if (Math.abs(grid.capacity() - capacity) < .01f) return band;
            int first = Integer.MAX_VALUE, end = 0, fixed = 0;
            for (var pos : positions) {
                var m = pos.measured();
                int start = m.frame().row();
                first = Math.min(first, start);
                end = Math.max(end, start + m.cell().rows());
                if (pos.consumed() > 0) {
                    int r = start;
                    while (r < end && grid.distance(start, r) + .01f < pos.consumed()) r++;
                    fixed = Math.max(fixed, r);
                }
            }
            boolean changed = false;
            for (int j = Math.max(first, fixed); j < end && !changed; j++) {
                var d = grid.constraints()[j];
                changed = Math.abs(d.minimum(grid.capacity()) - d.minimum(capacity)) > .01f;
            }
            if (!changed) return band;
            float[] heights = new float[end - first];
            for (int j = first; j < end; j++) {
                var d = grid.constraints()[j];
                heights[j - first] = j < fixed || d.exact() ? grid.distance(j, j + 1)
                        : Math.max(d.minimum(capacity), grid.intrinsic()[j]);
            }
            var spans = new ArrayList<Span>();
            for (var pos : positions) {
                var m = pos.measured();
                if (m.cell().rows() > 1) spans.add(pos.demand(m.spanMinimum()));
            }
            var adjusted = new ArrayList<>(positions);
            float extent = height + reframe(adjusted, grid, first, heights, capacity, spans);
            return resize(band, adjusted, extent, 0);
        }

        private Band resize(Band band, List<Position> adjusted, float target, float targetMin) {
            return rowBand(adjusted, target, targetMin, band.pageBefore(), band.keepNext(), keep, repeat,
                    band.columnStart() != null);
        }

        private Seam boundary(float room, SplitPolicy policy) {
            Seam best = null;
            for (var pos : positions) {
                var m = pos.measured();
                var frame = m.frame();
                var grid = frame.grid();
                var rows = grid.table().rows();
                for (int r = frame.row(); r < frame.row() + m.cell().rows(); r++) {
                    float edge = pos.top();
                    Boundary seam = frame.separate() ? null : m.upper();
                    if (r > frame.row()) {
                        // 整行都是纵向合并的续格时没有新格给出行界，沿用物理行高并扣去已分页的部分。
                        if (frame.separate() || !rows.get(r).cells().isEmpty()) continue;
                        float distance = grid.distance(frame.row(), r);
                        // 先排除已消耗的行界，避免页首增宽后将上一个切点再次纳入候选。
                        if (distance <= pos.consumed() + .01f) continue;
                        edge += distance + pos.gridShift();
                        seam = grid.borders()[r];
                    }
                    if (edge - (seam == null ? 0 : seam.inset()) > room + .01f) break;
                    if (r == 0 || edge <= .01f) continue;
                    // 断点高度按整条页底外框判断，格内排字仍只扣原行界的半条共边。
                    float extra = grid.pageAdjustment(r, seam);
                    if (edge + extra > room + .01f) continue;
                    var above = rows.get(r - 1);
                    // 表头本身超过整栏时才允许从其内部的完整行界拆分。
                    boolean required = grid.table().pageBefore(r);
                    if (above.header() && policy != SplitPolicy.WITHIN_HEADER
                            || above.keepNext() && !required && policy != SplitPolicy.RELAX_KEEP) continue;
                    if (best == null || (required ? !best.required() || edge < best.top()
                            : !best.required() && edge > best.top())) {
                        // 有单元格间距时，相邻两格不共边。两片分别沿用上行底线和下行顶线。
                        var lower = seam == null ? Boundary.separate(above, null, false) : seam;
                        best = new Seam(this, edge, r, lower, seam == null ? m.upper() : seam, extra, required);
                    }
                }
            }
            return best;
        }

        private Trial cut(Seam seam, Parts[] selected) throws IOException {
            return splitRow(positions, seam.top(), 0, repeat, false,
                    seam, seam.row(), seam.reserve(), null, selected, null);
        }

        // 物理行界不变。只有穿过行界的合并格可以把末条引用连同所在行退给续片，
        // 其余各格仍使用原断点。完整格的引用不能单独后移，也不能越过它撤回前面的引用。
        private Trial beforeNote(Selection prior) throws IOException {
            int i = prior.lastCall();
            var part = prior.cells()[i];
            var pos = positions.get(i);
            var m = pos.measured();
            if (part == null || m.cell().rows() < 2 || !m.cell().splittableText()) return null;
            var lines = part.first().lines();
            int stop = lines.size() - 1;
            while (stop >= 0 && lines.get(stop).box().notes().isEmpty()) stop--;
            if (stop < 0) return null;
            var next = prior.cells().clone();
            next[i] = splitCell(m, prior.seam().available(pos), false, null, stop);
            return cut(prior.seam(), next);
        }

        @Override public Cut split(float room, boolean force, float space) throws IOException {
            return split(room, force, space, null);
        }

        private Cut split(float room, boolean force, float space, SplitRange range) throws IOException {
            return finish(choose(room, force, space, range, false));
        }

        private Trial choose(float room, boolean force, float space, SplitRange range,
                             boolean retain) throws IOException {
            // 纵向合并只把各行关联起来测量。先用整行断点，再试下行的首个可拆片段。
            var seam = boundary(room, force ? SplitPolicy.WITHIN_HEADER : SplitPolicy.NORMAL);
            if (merged && (seam == null || !seam.required())) {
                var partial = splitInsideRow(positions, seam == null ? -1 : seam.row(), seam == null ? 0 : seam.top(),
                        room, repeat, force && seam == null);
                if (partial != null) return partial;
            }
            if (seam != null) return seam.trial(retain);
            return allows(force, space) ? plan(room - adjustment(), force, null, range) : null;
        }

        private boolean sameTop() {
            return !merged && positions.stream().allMatch(p -> p.top() == 0);
        }

        private List<CellCuts> cuts() {
            return positions.stream().map(p -> new CellCuts(p.measured())).toList();
        }

        // 普通行拆开后页底按整条外框留位。合并区在所选物理行界另算边框。
        private float adjustment() { return merged ? 0 : reserve; }

        private boolean allows(boolean force, float space) {
            return force || !keep && space - adjustment() + .01f >= minimum;
        }

        private Trial plan(float net, boolean force, Parts[] selected, SplitRange range) throws IOException {
            return splitRow(positions, net, minimum, repeat, force, null, -1, adjustment(), null, selected, range);
        }
    }

    private record Parts(Measured first, Measured rest) {}

    private Parts splitCell(Measured m, float room, boolean force) throws IOException {
        return splitCell(m, room, force, null, m.lines().size());
    }

    private Parts splitCell(Measured m, float room, boolean force, SplitRange range, int stop) throws IOException {
        // 合并格沿物理行界断开。旋转文字的行长是分片的结果，不能反过来把整格的
        // 行长当成不可拆的首行高度。标题只属于首片，续片仍保留网格、边框和底色。
        if (m.cell().rows() > 1 && m.cell().writing().degrees() != 0 && !m.lines().isEmpty()
                && room > m.top() + m.bottom() && room < m.height() - .01f) {
            return new Parts(vertical(m, room, m.frame().grid().table().legacy()), m.withLines(List.of()));
        }
        float limit = m.contentRoom(room);
        var parts = m.fragments() == null ? splitBands(m.lines(), limit, force, range, stop, null)
                : m.fragments().split(limit, force, m.frame().grid().table().legacy(), range);
        return measured(m, parts);
    }

    private static Parts measured(Measured m, Fragments parts) {
        return new Parts(m.withLines(parts.first()), m.withLines(parts.rest(), parts.remaining()));
    }

    record Fragments(List<Band> first, List<Band> rest, CellWrap.Fragmenter remaining) {
        Fragments(List<Band> first, List<Band> rest) { this(first, rest, null); }
    }

    // 普通格、行内表和浮表共用断点。浮表拆开后，锚点之后的正文交给续格按剩余表宽重排。
    Fragments splitBands(List<Band> lines, float limit, boolean force, SplitRange range, CellWrap wrap) throws IOException {
        return splitBands(lines, limit, force, range, lines.size(), wrap);
    }

    private Fragments splitBands(List<Band> lines, float limit, boolean force, SplitRange range, int stop,
                                 CellWrap wrap) throws IOException {
        float y = 0, gap = 0;
        int cursor = 0, preferred = 0, eligible = 0;
        Cut nested = null;
        while (cursor < lines.size()) {
            Band band = lines.get(cursor);
            float start = y + band.gapAfter(gap);
            float next = start + band.box().height();
            float required = next + band.cellEnd();
            if (required > limit + .01f || cursor == stop) {
                if (range != null) range.until = required;
                boolean forceFirst = force && cursor == 0;
                var anchor = band.cellSpace().nested();
                if (anchor != null) {
                    var split = anchor.split(limit - start, forceFirst,
                            range == null ? null : range.child(start, Float.POSITIVE_INFINITY));
                    if (split != null) {
                        var head = new ArrayList<>(lines.subList(0, cursor));
                        head.addAll(split.first());
                        return new Fragments(head, split.rest(), split.remaining());
                    }
                }
                float remaining = limit - start;
                if (range != null && anchor == null && !forceFirst && band.canCut(remaining)
                        && band.splitter() instanceof RowSlice row && row.sameTop()) {
                    var inner = new SplitRange();
                    nested = row.split(remaining, false, remaining, inner);
                    if (nested == null) range.discard();
                    else range.nested = nextLimit -> band.canCut(nextLimit - start) && inner.accepts(nextLimit - start);
                } else {
                    if (range != null && (anchor != null || band.splitter() != null)) range.discard();
                    nested = band.cut(remaining, forceFirst);
                }
                if (nested == null && (preferred > 0 || !force)) cursor = preferred;
                break;
            }
            if (range != null) range.from = Math.max(range.from, required);
            y = next + band.clearance();
            gap = band.after();
            cursor++;
            if (!band.keepNext()) {
                preferred = band.lineEnd().moveLine() ? eligible : cursor;
                eligible = cursor;
            }
            if (band.pageAfter()) break;
        }
        int firstRemaining = cursor;
        var head = new ArrayList<>(lines.subList(0, cursor));
        var tail = new ArrayList<Band>();
        if (nested != null) {
            head.add(nested.first());
            tail.add(nested.rest());
            cursor++;
        }
        tail.addAll(lines.subList(cursor, lines.size()));
        return CellWrap.split(head, tail, firstRemaining, wrap);
    }

    // 按物理行号归属可拆内容。栏首重算外框会改变边线坐标，不能用原表格纵坐标反查行号。
    private Trial splitInsideRow(List<Position> positions, int rowIndex, float top, float room, Header repeat,
                               boolean forceFirst) throws IOException {
        float head = 0, reserve = 0, minimum = 0;
        boolean continues = false;
        int end = -1;
        Parts[] accepted = null;
        for (int i = 0; i < positions.size(); i++) {
            var pos = positions.get(i);
            var m = pos.measured();
            var frame = m.frame();
            var grid = frame.grid();
            boolean span = m.cell().rows() > 1;
            int last = frame.row() + m.cell().rows() - 1;
            // 合并格的剩余需求在末行结算。只在当前行内试切，
            // 即使同一行没有普通单元格，也能从已消费高度确定所属行。
            if (span && m.cell().writing().vertical()) continue;
            if (rowIndex >= 0) {
                if (last != rowIndex) continue;
            } else if (pos.top() > 0 || grid.distance(frame.row(), last) > pos.consumed() + .01f) continue;
            // 首片还没有完整行界时，同样从正在拆分的物理行取得下边线。
            if (end < 0) {
                end = last + 1;
                reserve = grid.pageAdjustment(end, m.lower());
            }
            float available = room - reserve - top;
            if (available <= .01f) return null;
            var row = grid.table().rows().get(last);
            float extent = pos.height() + pos.top() - top;
            // 能移至下一栏时仍尊重 cantSplit。空栏中没有可用行界而必须强拆时，
            // 也按实际排入的内容结算首片，并保留续片的最小高度。
            if (row.header() || row.cantSplit() && !forceFirst || row.keepNext() || row.exact()
                    || frame.separate() || !span && !m.cell().splittableText() || extent <= available + .01f) return null;
            var upper = span && rowIndex >= 0 ? grid.borders()[last] : m.upper();
            minimum = Math.max(minimum, nearestLayoutUnit(row.height()) + upper.inset() + m.lower().inset());
            if (minimum > available + .01f) return null;
            // 合并格正文从合并区起点开始。不能只给它当前物理行的余量。
            var parts = splitCell(m, room - reserve - pos.top(), false);
            if (parts.first().lines().isEmpty() && !m.lines().isEmpty()) return null;
            float used = parts.first().height() + pos.top() - top;
            head = Math.max(head, Math.max(minimum, used));
            if (accepted == null) accepted = new Parts[positions.size()];
            accepted[i] = parts;
            continues |= used > .01f && !parts.rest().lines().isEmpty();
        }
        if (!continues || head <= 0 || top + head + reserve > room + .01f) return null;
        // 已选格片包含正文、续排位置和脚注。仅跨过本行的其它合并格需要按最终切点结算。
        var inside = new InsideRow(end, minimum, accepted);
        return splitRow(positions, top + head, 0, repeat, false, null, rowIndex, reserve, inside, null, null);
    }

    private record InsideRow(int end, float minimum, Parts[] accepted) {}

    private Trial splitRow(List<Position> positions, float room, float minimum, Header repeat, boolean force,
                           Seam seam, int breakRow, float reserve, InsideRow inside,
                           Parts[] selected, SplitRange range) throws IOException {
        var atBreak = seam == null ? null : seam.lower();
        int lastCall = -1;
        // 仅在脚注试切穿过普通内表时，沿原分片路径带回各格的断点。合并和强拆不共享区间。
        var cells = range == null ? null : new ArrayList<SplitRange>(positions.size());
        boolean merged = positions.stream().anyMatch(p -> p.measured().cell().rows() > 1);
        float firstHeight = Math.min(minimum, room), restHeight = minimum;
        var head = new ArrayList<Position>();
        var tail = new ArrayList<Position>();
        List<Span> growth = null;
        boolean progress = false, remaining = false;
        for (int i = 0; i < positions.size(); i++) {
            var pos = positions.get(i);
            var m = pos.measured();
            float bottom = pos.top() + pos.height();
            int placed = head.size();
            if (merged && bottom <= room + .01f) {
                head.add(pos);
                firstHeight = Math.max(firstHeight, bottom);
                progress = true;
            } else if (pos.top() + .01f >= room && pos.top() > 0) {
                tail.add(pos.placed(m, Math.max(0, pos.top() - room), pos.height()));
                restHeight = Math.max(restHeight, bottom - room);
                remaining = true;
            } else {
                float available = seam == null ? room - pos.top() : seam.available(pos);
                var child = cells == null ? null : new SplitRange();
                if (cells != null) cells.add(child);
                var parts = selected != null ? selected[i] : inside == null ? null : inside.accepted()[i];
                if (parts == null) {
                    parts = splitCell(m, available, force, child, m.lines().size());
                    if (selected != null) selected[i] = parts;
                }
                int cut = breakRow - m.frame().row() - 1;
                var edge = cut >= 0 && cut < m.cell().mergeEdges().size() ? m.cell().mergeEdges().get(cut) : null;
                if (atBreak != null && m.frame().separate()) {
                    parts = new Parts(parts.first().atCut(m.frame().splitTop(), null, m.upper(), atBreak),
                            parts.rest().atCut(null, m.frame().splitBottom(), seam.upper(), m.lower()));
                } else if (atBreak != null && edge != null) {
                    // 实际行界同时确定上片页底和下片页首。行内切点只改变下片的格来源。
                    // 文字可能已排完，剩下的物理续行仍有高度和格框。
                    remaining = true;
                    progress |= m.lines().isEmpty();
                    var next = new CutTop(edge.next(), false);
                    parts = new Parts(parts.first().atCut(m.frame().splitTop(), edge.bottom(), m.upper(), atBreak),
                            parts.rest().atCut(next, m.frame().splitBottom(), seam.upper(), m.lower()));
                } else if (atBreak == null && !m.frame().separate() && (edge != null || m.frame().splitTop() != null)) {
                    // 行内切点只更新续格来源，不改页底。再次拆分时沿用当前物理格。
                    var current = edge != null ? edge.next() : m.frame().splitTop().borders();
                    var next = new CutTop(current, true);
                    parts = new Parts(parts.first(),
                            parts.rest().atCut(next, m.frame().splitBottom(), m.upper(), m.lower()));
                }
                // 任一单元格连首行都放不下时整行换页，避免图在下一页而图注留在上一页。
                if (!force && !merged && parts.first().lines().isEmpty() && !m.lines().isEmpty()) return null;
                progress |= !parts.first().lines().isEmpty();
                remaining |= !parts.rest().lines().isEmpty();
                float h = merged ? room - pos.top() : parts.first().height();
                float rest = merged ? bottom - room : parts.rest().height();
                boolean deferred = parts.first().lines().isEmpty() && !parts.rest().lines().isEmpty();
                head.add(pos.placed(parts.first().fragment(true, !deferred), pos.top(), h));
                var next = pos.continuation(parts.rest().fragment(false, deferred), h, rest);
                tail.add(next);
                if (merged) {
                    float need = parts.rest().spanMinimum();
                    if (inside != null && inside.end() == m.frame().row() + m.cell().rows()) need = Math.max(need, inside.minimum());
                    if (need > rest + .01f) {
                        if (growth == null) growth = new ArrayList<>();
                        growth.add(next.demand(need));
                    }
                }
                firstHeight = Math.max(firstHeight, pos.top() + h);
                restHeight = Math.max(restHeight, rest);
            }
            if (selected != null && seam != null && head.size() > placed
                    && !Lists.last(head).measured().content().notes().isEmpty()) lastCall = i;
        }
        // 两侧整行都是续格时，物理行界本身就是进展。格内的文字可能已经全部在首片。
        boolean acrossRows = merged && atBreak != null && firstHeight > 0 && restHeight > 0;
        if (!acrossRows && (!progress || !remaining) || firstHeight > room + .01f) return null;
        // 脚注试排时 room 限制格内内容的截取位置，表格外框仍需留足最小行高。
        if (!force) firstHeight = Math.max(minimum, firstHeight);
        if (!merged) {
            alignHeights(head, firstHeight);
            alignHeights(tail, restHeight);
        } else if (growth != null) {
            restHeight += settleTail(tail, growth);
        }
        float used = firstHeight, remainingHeight = restHeight;
        if (range != null) {
            // 所有内格必须同时可复用。保留原来的运算次序，边框只在本层扣一次。
            range.nested = next -> {
                float net = next - reserve;
                if (used > net + .01f) return false;
                for (int i = 0; i < positions.size(); i++)
                    if (!cells.get(i).accepts(positions.get(i).measured().contentRoom(net))) return false;
                return true;
            };
        }
        var notes = notes(head);
        return new Trial(used + reserve, notes, () -> new Cut(
                new Band(row(head, used, null, notes), 0, 0, false, Break.PAGE, false,
                        repeat == null ? null : repeat.box(), null, null, reserve),
                rowBand(tail, remainingHeight, minimum, false, false, merged, repeat, true), minimum),
                selected == null ? null : new Selection(room, selected, seam, lastCall));
    }

    private float settleTail(List<Position> tail, List<Span> growth) throws IOException {
        var grid = Lists.first(tail).measured().frame().grid();
        int first = Integer.MAX_VALUE, end = 0;
        for (var pos : tail) {
            var m = pos.measured();
            first = Math.min(first, m.frame().row());
            end = Math.max(end, m.frame().row() + m.cell().rows());
        }
        var heights = new float[end - first];
        for (int j = first; j < end; j++) heights[j - first] = grid.distance(j, j + 1);
        return reframe(tail, grid, first, heights, grid.capacity(), growth);
    }

    private static void alignHeights(List<Position> positions, float height) {
        positions.replaceAll(p -> p.placed(p.measured(), 0, height));
    }

    // 行界和续片确定后结算垂直对齐。图形、文字和可借用空行共享这个格片的偏移。
    private record CellPlacement(Position pos, float shift, boolean clipText) {
        static CellPlacement of(Position pos) {
            var m = pos.measured();
            var cell = m.cell();
            // 竖排格在旋转前已应用 vAlign。续格从格顶接排，不能重复抵扣首片的空白。
            float slack = cell.writing().vertical() || pos.consumed() > 0 ? 0 : m.verticalSlack(pos.height());
            float dy = switch (cell.align()) {
                case "center" -> slack / 2;
                case "bottom" -> slack;
                default -> 0;
            };
            boolean clip = cell.writing().vertical() || cell.overflowTab() || m.content().height() + m.top() > pos.height() + .01f;
            return new CellPlacement(pos, dy, clip);
        }

        private float textLeft(float l) { return l + pos.measured().area().left(); }
        private float textTop(float t) { return t + pos.measured().top() + shift; }

        boolean clear(PdfMargin.FreeSpace space, TableEdges edges, float left, float top) throws IOException {
            var m = pos.measured();
            if (clipText || m.frame().separate() || !m.area().images().isEmpty()
                    || !(m.content().painter() instanceof PdfLayout.Stack stack)) return false;
            float l = left + m.x(), t = top + pos.top();
            if (!m.cell().fill().isEmpty() && !space.clear(new Rectangle2D.Float(l, t, m.width(), pos.height())))
                return false;
            for (var placed : stack.items()) {
                float y = textTop(t) + placed.y();
                float x = textLeft(l) + placed.x();
                if (placed.box().painter() instanceof RowPaint row) {
                    if (!row.clear(space, edges, x, y)) return false;
                } else if (!space.clear(placed.box(), x, y)) return false;
            }
            return true;
        }

        void draw(PdfCanvas canvas, float x, float l, float t) throws IOException {
            var m = pos.measured();
            var area = m.area();
            var table = m.frame().grid().table();
            var frame = m.cell().writing().vertical() ? null : new CellGraphics(l + area.innerLeft(), l + area.innerRight(),
                    t + m.top(), t + pos.height() - m.bottom(), table.legacy(), shift, area.frame());
            canvas.inCell(frame, () -> {
                for (var run : area.images()) {
                    var d = canvas.content.resolved(run.drawing());
                    var anchor = d.anchor();
                    if (anchor.outsideCell()) {
                        canvas.outsideCell(d, table, x, t + m.upper().offset() - m.upper().visible() / 2);
                    } else {
                        float offset = run.drawingAxis().position(d.height(), pos.height(), m.top(), m.bottom(), 0);
                        canvas.positioned(d, l + area.imageX(run, d, canvas.oddPage),
                                t + offset + (anchor.usesCellWidth() ? shift : 0));
                    }
                }
                float left = textLeft(l);
                float top = textTop(t);
                if (clipText) canvas.clipped(m.content(), left, top, l, t, m.width(), pos.height());
                else m.content().draw(canvas, left, top);
            });
        }
    }

    private static List<Note> notes(List<Position> positions) {
        return positions.stream().flatMap(p -> p.measured().content().notes().stream()).toList();
    }

    private static Box row(List<Position> positions, float height, Boundary omitted) {
        return row(positions, height, omitted, notes(positions));
    }

    private static Box row(List<Position> positions, float height, Boundary omitted, List<Note> notes) {
        var cells = positions.stream().map(CellPlacement::of).toList();
        var requests = new ArrayList<PageContent.Request>();
        for (var pos : positions) {
            var cell = pos.measured();
            for (var image : cell.area().images())
                requests.addAll(PageContent.cellDrawing(image.drawing(), cell.area().contentWidth()));
            requests.addAll(cell.content().requests());
        }
        return new Box(height, new RowPaint(positions, cells, omitted), notes,
                positions.stream().flatMap(p -> p.measured().content().bookmarks().stream()).toList(), 0,
                List.of(), List.copyOf(requests));
    }

    private record RowPaint(List<Position> positions, List<CellPlacement> cells, Boundary omitted) implements PdfLayout.Painter {
        boolean clear(PdfMargin.FreeSpace space, float x, float top) throws IOException {
            var probe = new PdfBorders.Probe(space::clear);
            var edges = new TableEdges(probe::border);
            if (!clear(space, edges, x, top)) return false;
            edges.finish();
            return probe.clear();
        }

        private boolean clear(PdfMargin.FreeSpace space, TableEdges edges, float x, float top) throws IOException {
            grid(edges, x, top);
            for (var cell : cells) {
                if (!cell.clear(space, edges, x, top)) return false;
                var pos = cell.pos();
                float l = x + pos.measured().x(), t = top + pos.top();
                diagonals(edges, pos, l, t);
                outline(edges, pos, l, t);
            }
            return true;
        }

        private void grid(TableEdges canvas, float x, float top) throws IOException {
            // 共边作为格网绘制在内容下面。先横后竖，点划线的间隙也要遵循交点顺序。
            for (var pos : positions) {
                var m = pos.measured();
                if (m.frame().separate()) continue;
                m.frame().horizontals(canvas, x + m.x(), top + pos.top(), pos, omitted, Layer.GRID);
            }
            for (var pos : positions) {
                var m = pos.measured();
                if (m.frame().separate()) continue;
                float l = x + m.x();
                float edge = m.frame().grid().table().bidiVisual() ? l + m.width() : l;
                m.frame().vertical(canvas, edge, top + pos.top(), pos, VerticalEdge.SHARED);
            }
        }

        private void diagonals(TableEdges edges, Position pos, float l, float t) throws IOException {
            var m = pos.measured();
            var border = m.cell().borders().visual(m.frame().grid().table().bidiVisual());
            float upper = t + m.upper().offset();
            float lower = t + pos.height() + m.lower().offset();
            float r = l + m.width();
            edges.border(l, upper, r, lower, border.down());
            edges.border(r, upper, l, lower, border.up());
        }

        private void outline(TableEdges edges, Position pos, float l, float t) throws IOException {
            var m = pos.measured();
            boolean rtl = m.frame().grid().table().bidiVisual();
            float r = l + m.width();
            if (m.frame().separate()) {
                float b = t + pos.height();
                m.frame().separateEdges(edges, pos, l, r, t, b, t + m.upper().offset(), b + m.lower().offset());
                return;
            }
            m.frame().horizontals(edges, l, t, pos, omitted, Layer.OUTLINE);
            m.frame().vertical(edges, rtl ? r : l, t, pos, VerticalEdge.START);
            m.frame().vertical(edges, rtl ? l : r, t, pos, VerticalEdge.END);
        }

        @Override public void draw(PdfCanvas canvas, float x, float top) throws IOException {
            for (var pos : positions) {
                var m = pos.measured();
                float above = m.frame().separate() ? m.upper().offset() - m.upper().visible() / 2 : 0;
                float below = m.frame().separate() ? m.lower().inset() - m.lower().visible() : 0;
                float left = x + m.x(), y = top + pos.top();
                if (m.frame().separate()) m.frame().fillSpacing(canvas, pos, left, y, above, below);
                canvas.fill(left, y + above, m.width(), Math.max(0, pos.height() - above - below), m.cell().fill());
            }
            var edges = canvas.tableLines();
            grid(edges, x, top);
            for (var placement : cells) {
                var pos = placement.pos();
                float l = x + pos.measured().x(), t = top + pos.top();
                diagonals(edges, pos, l, t);
                placement.draw(canvas, x, l, t);
                outline(edges, pos, l, t);
            }
        }
    }
}

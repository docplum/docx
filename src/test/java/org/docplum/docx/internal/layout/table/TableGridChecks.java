package org.docplum.docx.internal.layout.table;

import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Edges;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.table.Cell;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.table.Row;

import java.io.IOException;
import java.util.List;

import static org.docplum.docx.checks.Assertions.require;

/** 随主回归运行的包内检查。 */
public final class TableGridChecks {
    private TableGridChecks() {}

    public static void rounding() {
        var grid = TableGrid.rounded(new float[]{12, 40.03f, 40.03f, 40.04f}, 132.10f, new float[]{12, 20, 20, 20});
        float totalWidth = 0;
        for (float column : grid.sizes()) totalWidth += column;
        require(grid.sizes()[0] == 12 && Math.abs(totalWidth - 132.1f) < .001,
                "补齐取整差额时应保留正好能排下序号的列宽和整表总宽");
    }

    // 单元格在域解析后可能值不变但身份已换。边线由格身份索引，列宽由容器决定。
    public static void context() throws IOException {
        var edge = new Edge(0, "000000", false);
        var borders = new Edges(edge, edge, edge, edge, edge, edge, edge, edge);
        var cell = new Cell(0, 1, 1, 40, Cell.WidthType.DXA, false, false, List.of(), CellFill.NONE, "",
                Insets.ZERO, borders, Writing.NORMAL, Cell.RowArt.of(false, List.of(), List.of()), List.of());
        var row = new Row(List.of(cell), 0, 0, 0, "", false, 0, false, false, 0, 0, 0, 0, 0, CellFill.NONE, null, null);
        var table = new Table(List.of(100f), 0, 0, "", List.of(row), false, false, true, null, null, false, false, null);
        var replaced = cell.withContent(cell.blocks(), cell.art());
        var other = table.withRows(List.of(row.withCells(List.of(replaced))));
        var session = new BorderRules.Outlines();
        var first = session.of(table);
        require(table.equals(other) && first.get(cell) != null && first.get(replaced) == null
                && session.of(other).get(replaced) != null, "值相同的新格必须使用自己的共边");
        require(first == session.of(table) && first != new BorderRules.Outlines().of(table),
                "同表重排应复用共边，独立导出应分开求交");

        var parent = CellArea.of(table, new TableGrid(new float[]{80}, 80), cell, 80);
        var inner = TableSizing.of(table, parent.contentWidth(), parent);
        require(inner.table() == table && !inner.fixed() && inner.extent() == 40
                && table.fixed() && TableSizing.of(table, 80).extent() == 100,
                "自动父格可恢复内表明示列宽，不可改变源表布局或顶层网格");
        var percent = new Table(table.grid(), -.5f, 0, "", table.rows(), false, false, false, null, null, false, false, null);
        for (int width : List.of(80, 120, 80)) {
            var fixed = CellArea.of(table, new TableGrid(new float[]{width}, width, true), cell, width);
            var plan = TableSizing.of(percent, fixed.contentWidth(), fixed);
            var grid = TableGrid.resolve(plan, Table::width);
            require(grid.fixed() && !percent.fixed() && grid.width() == width / 2f,
                    "百分比内表应按本次父格净宽分列 " + width);
        }
    }
}

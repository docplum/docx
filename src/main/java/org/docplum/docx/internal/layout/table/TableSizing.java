package org.docplum.docx.internal.layout.table;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Table;

import java.util.List;

/** 一张表在当前容器中的列宽依据。源表保留原始声明，分列、百分比、首选宽和图片约束使用同一份结果。 */
public record TableSizing(Table table, List<Float> columns, boolean fixed, boolean contentSized,
                          float available, float space, float preferred, float extent, boolean inlineOverflow) {
    public static TableSizing of(Table table, float available) {
        return measure(table, available, table.fixed(), table.grid());
    }

    // 继承只作用于本次分列。浮表、图文框独立，绘制与裁切仍读取原表声明。
    public static TableSizing of(Table table, float available, CellArea parent) {
        if (parent == null || parent.fixedParent() == table.fixed() || table.position() != null || table.frame() != null)
            return of(table, available);
        if (parent.fixedParent()) {
            // 固定父格允许自动子表把已越界的行内图所需空间向相邻列借足。
            var own = of(table, available);
            return own.inlineOverflow() ? own : measure(table, available, true, table.grid());
        }
        var columns = table.width() >= 0 && table.outer() == null
                ? Table.nestedGrid(table.grid(), table.rows(), true) : table.grid();
        return measure(table, available, false, columns);
    }

    // 首选宽只按本层容器折算一次。行内图可把粗排网格撑宽，重分相邻列时仍需保留首选宽。
    private static TableSizing measure(Table table, float available, boolean fixed, List<Float> columns) {
        boolean natural = !fixed && table.needsContentWidths();
        float space = space(table, available, fixed, natural);
        float width = table.width();
        float grid = 0;
        for (float col : columns) grid += col;
        float preferred = width < 0 ? -width * space : width;
        float desired = width == 0 ? grid : preferred;
        // 固定布局可越过页边距或父格。
        if (fixed) return new TableSizing(table, columns, true, false, available, space, preferred, desired, false);
        float base = width == 0 ? Math.min(space, desired) : desired;
        boolean overflow = false;
        for (var row : table.rows()) {
            float reserved = 0;
            for (var cell : row.cells()) {
                reserved += cell.reservedWidth();
                float minimum = cell.inlineWidth();
                if (minimum == 0) continue;
                float span = 0;
                for (int i = cell.column(); i < cell.column() + cell.columns(); i++) span += columns.get(i);
                overflow |= minimum > span * base / grid + .01f;
                desired = Math.max(desired, minimum * grid / span);
            }
            desired = Math.max(desired, reserved);
        }
        float extent = Math.max(preferred, Math.min(space, desired > 0 ? desired : space));
        return new TableSizing(table, columns, false, natural, available, space, preferred, extent, overflow);
    }

    float autoFitLimit(String alignment) {
        return autoFitLimit(table, available, alignment);
    }

    // 自动分配长词时，旧版以首末格文字边界确定可用宽度。新版按外框线中心，
    // 只有靠左排版才扣表缩进。百分比首选宽仍按版心求值。
    private static float autoFitLimit(Table table, float available, String alignment) {
        if (table.rows().isEmpty() || Lists.first(table.rows()).cells().isEmpty()) return available;
        var last = Lists.last(Lists.first(table.rows()).cells());
        float right = last.borders().right().width() / 2;
        if (table.legacy()) return Math.max(1, available - table.indent() + Math.max(last.padding().right(), right));
        if (!List.of("center", "right", "end").contains(alignment)) available -= table.indent();
        return Math.max(1, table.outerLeft(available) - right);
    }

    private static float space(Table table, float available, boolean fixed, boolean natural) {
        if (table.rows().isEmpty() || Lists.first(table.rows()).cells().isEmpty()) return available;
        var row = Lists.first(table.rows());
        var first = Lists.first(row.cells());
        var last = Lists.last(row.cells());
        float right = last.borders().right().width() / 2;
        float width = table.width();
        if (table.legacy() && table.outer() != null && width <= 0 && table.position() == null && natural) {
            if (width < 0) {
                // 旧式百分比表格按两侧文字间距确定基准，包含独立边框和两端各两份格间距。
                return Math.max(1, available + 4 * row.spacing() + first.padding().left()
                        + last.padding().right() + first.borders().left().width() + last.borders().right().width());
            }
            // 旧版独立边框表格右侧的空白可伸到页边距。起点由表框而非首格正文对齐。
            return Math.max(1, available - table.indent() + 2 * row.spacing() + 2 * right + last.padding().right());
        }
        if (width == 0 && !fixed && table.position() == null) return autoFitLimit(table, available, table.align());
        if (table.legacy()) return Math.max(1, available + first.leftInset() + Math.max(last.padding().right(), right));
        // 新版百分比和自动列宽按两个外边框中线间距分配，绝对宽度保持不变。
        return width > 0 ? available : Math.max(1, table.outerLeft(available) - right);
    }

    // 各独立列的 tcW 一致时可还原首选宽度。排版端有完整段落度量时，
    // 合并格只提供跨度约束，不能让其他行已经声明的首选列宽丢失。
    float[] preferredWidths(boolean measureLines, boolean spans) {
        if (fixed || columns.size() < 2 || table.rows().isEmpty()) return null;
        float[] requested = new float[columns.size()];
        for (var row : table.rows()) {
            if (!spans && row.cells().size() != requested.length) return null;
            for (var cell : row.cells()) {
                int i = cell.column();
                float w = cell.width();
                if (spans ? !cell.measurable() : !cell.textOnly(measureLines)) return null;
                if (!spans && cell.rows() != 1) return null;
                if (cell.columns() != 1) {
                    if (!spans) return null;
                    continue;
                }
                if (w == 0 || requested[i] != 0 && requested[i] != w) return null;
                requested[i] = w;
            }
        }
        for (float w : requested) if (w == 0 || (w < 0) != (requested[0] < 0)) return null;
        if (requested[0] < 0) {
            float total = 0;
            for (float w : requested) total -= w;
            // 百分比以 1/50% 存储，允许每列分别取整。
            if (Math.abs(total - 1) > requested.length / 5000f) return null;
            // 网格用 twip 保存，通常比 tcW 精细。两者只差一个百分比刻度时
            // 沿用保存的列界，避免换算时的舍入误差逐列累积。
            float width = 0;
            for (float w : columns) width += w;
            for (int i = 0; i < requested.length; i++) {
                if (Math.abs(requested[i] * width + columns.get(i)) > width / 5000f + .05f) return requested;
            }
            for (int i = 0; i < requested.length; i++) requested[i] = -columns.get(i) / width;
        }
        return requested;
    }
}

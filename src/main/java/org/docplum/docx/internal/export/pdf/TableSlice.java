package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.layout.floating.TextWrap;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.model.Table;

import java.util.List;

import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

/** 实收的浮表区间。行组号与逐格断点沿用源表，纸面位置和引用只属于这一片。 */
record TableSlice(Table table, Point from, Point until, Exclusion zone, List<String> notes) {
    record Point(int row, List<PdfTables.CellBreak> offsets) {
        static final Point START = new Point(0, List.of());

        static Point at(int row) { return row == 0 ? START : new Point(row, List.of()); }

        Point { offsets = List.copyOf(offsets); }
    }

    TableSlice { notes = List.copyOf(notes); }

    TableSlice translated(float left, float top) {
        return new TableSlice(table, from, until, zone.translated(left, top), notes);
    }

    // 只撤销实际接纳的源段。旧行内断点在本行完整接纳后也一同失效。
    boolean consumes(Point point) {
        return from.equals(point) || point.row() >= from.row() && point.row() < until.row();
    }

    boolean preventsOverlap(Table other) {
        return flowing() || table.position().noOverlap() || other.position().noOverlap();
    }

    private boolean flowing() {
        return !from.equals(Point.START) || !until.offsets().isEmpty();
    }

    boolean conflicts(TableSlice next) {
        if (table == next.table()) return from.equals(next.from())
                || zone.intersectsX(next.zone().left(), next.zone().right()) && zone.bottom() > next.zone().top() + .01f;
        return (preventsOverlap(next.table()) || next.flowing()) && zone.intersects(next.zone());
    }

    Exclusion wrap() {
        return TextWrap.tableZone(table, zone.left(), zone.top(), zone.right() - zone.left(), zone.bottom() - zone.top());
    }

    // 同栏连续实收的行组成一片。换栏、行间留白或实际宽度改变后各自保留边界。
    TableSlice followedBy(TableSlice next) {
        var b = next.zone();
        if (table != next.table() || !until.equals(next.from())
                || nearestLayoutUnit(zone.bottom() - b.top()) != 0
                || nearestLayoutUnit(zone.left() - b.left()) != 0
                || nearestLayoutUnit(zone.right() - b.right()) != 0) return null;
        return new TableSlice(table, from, next.until(), new Exclusion(zone.left(), zone.right(), zone.top(), b.bottom()),
                PdfLayout.Box.concat(notes, next.notes()));
    }
}

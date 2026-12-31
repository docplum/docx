package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.CellSpace;
import org.docplum.docx.internal.layout.table.CellArea;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.drawing.FixedPictureLine;
import org.docplum.docx.internal.model.table.Cell;

import java.util.List;

/** 当前格片的图形边界。左右以边线内沿为界，上下按格片的文字区裁切。 */
record CellGraphics(float left, float right, float top, float bottom, boolean legacy, float shift,
                    CellArea.WrapFrame frame) {
    static List<Band> fixedLine(Cell cell, Paragraph p, List<Band> bands) {
        if (bands.size() != 1 || cell.writing().vertical() || !cell.rowDrawings().isEmpty()) return bands;
        var line = FixedPictureLine.of(p);
        if (line == null) return bands;
        var band = Lists.first(bands);
        var box = band.box();
        if (band.pageBefore() || band.pageAfter() || band.splitter() != null || !CellSpace.NONE.equals(band.cellSpace())
                || !box.notes().isEmpty() || !box.requests().isEmpty() || !box.wraps().isEmpty()) return bands;
        return List.of(band.withCellSpace(new CellSpace(0, 0, null, line, 0)));
    }

    // 旧版先把行内图形移入边线，仍超宽时才裁；新版保留指定缩进和对齐产生的原点。
    float inlineX(Drawing drawing, float x, float width) {
        return legacy && bounded(drawing) ? Numbers.clamp(x, left, Math.max(left, right - width)) : x;
    }

    // 后缀制表位可能回到格内，文字方向也会改变它所在的一侧。用实际落位的字符取范围。
    static final class NumberBounds {
        private float first = Float.POSITIVE_INFINITY, last = Float.NEGATIVE_INFINITY;

        static NumberBounds of(Paragraph p) {
            return p.marker().generated() && p.inlines().isEmpty() ? new NumberBounds() : null;
        }

        void include(PdfText.Atom a, float x) {
            if (a.wordSpace() && !a.textStyle().paintsSpaces()) return;
            first = Math.min(first, x + a.inset());
            last = Math.max(last, x + a.width() - a.tail());
        }

        boolean outside(CellGraphics cell, float x) {
            return last > first && (x + first >= cell.right || x + last <= cell.left);
        }
    }

    record Clip(float left, float top, float width, float height) {}

    Clip clip(Drawing drawing, float x, float y, float w, float h, float paperHeight) {
        if (!bounded(drawing)) return null;
        var a = drawing.anchor();
        if (a != null && (a.outsideCell() || a.wrap() == null)) return null;
        float limit = legacy || a != null && frame.usesOriginal(drawing) ? paperHeight : bottom;
        if (x >= left - .001f && x + w <= right + .001f && y >= top - .001f && y + h <= limit + .001f)
            return null;
        return new Clip(left, top, Math.max(0, right - left), Math.max(0, limit - top));
    }

    private static boolean bounded(Drawing drawing) {
        return drawing instanceof Picture || drawing instanceof Shape;
    }
}

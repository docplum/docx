package org.docplum.docx.internal.model.table;

import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.drawing.Anchor.Axis;

/** 浮表定位及与正文的间距。 */
public record TablePosition(Axis x, Axis y, Insets distance, boolean keep, boolean noOverlap, boolean explicitOffset) {
    public boolean textAligned() { return y.relative().equals("text") && !y.align().isEmpty(); }
    public boolean textOffset() { return y.relative().equals("text") && y.align().isEmpty(); }

    /** 正文浮表的非零 tblpY 有一缇编码差，只影响分页与绕排下界，不移动已解析的绘制原点。 */
    public float textClearance() { return textOffset() && explicitOffset ? .05f : 0; }

    // 正文浮表按相对文字起点的负缇数对齐。格内表仍用原始纵向距离。
    // 绕排的上沿和绘制用同一偏移。纸面和页边距仍按各自的对齐矩形计算。
    public float textAnchorOffset() {
        if (!textAligned()) return y.offset();
        return switch (y.align()) {
            case "top" -> -4 / 20f;
            case "center" -> -8 / 20f;
            case "bottom" -> -12 / 20f;
            case "inside" -> -16 / 20f;
            case "outside" -> -20 / 20f;
            default -> 0;
        };
    }

    public boolean overlapsPrevious() {
        return y.relative().equals("text") && textAnchorOffset() + .06f < distance.top();
    }
}

/** 正值为固定宽度，负值为可用宽度比例的相反数，0 表示按网格计算。 */

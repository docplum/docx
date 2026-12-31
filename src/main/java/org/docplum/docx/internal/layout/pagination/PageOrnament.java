package org.docplum.docx.internal.layout.pagination;

import org.docplum.docx.internal.model.Model.Border;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.PageBorders;

import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.model.PageUnits.nearestDot;

/** 页框抽象为相对外沿的色条。按轮廓绘制，不依赖位图资源。 */
public record PageOrnament(float width, float height, List<Bar> bars) {
    public record Bar(float x, float y, float width, float height, String color) {}

    public static boolean supported(Border top, Border right, Border bottom, Border left) {
        return "twistedLines1".equals(top.edge().kind()) && !top.shadow()
                && top.equals(right) && top.equals(bottom) && top.equals(left);
    }

    public static PageOrnament layout(PageBorders frame, Paper paper, Insets inset) {
        var edge = frame.top().edge();
        if (!supported(frame.top(), frame.right(), frame.bottom(), frame.left())) return null;
        float w = nearestDot(paper.width() - inset.left() - inset.right());
        float h = nearestDot(paper.height() - inset.top() - inset.bottom());
        float size = nearestDot(edge.pen());
        if (size <= 0 || Math.min(w, h) <= 2 * size) return null;

        // 交织线由宽框和穿过四角的细框构成。宽框用藏蓝底色与明示边色滤色混合。
        String color = edge.color();
        int rgb = Integer.parseInt(color, 16);
        String blue = "%06X".formatted(rgb + (255 - (rgb & 255)) * 128 / 255);
        float offset = size / 6, band = size * 4 / 15;
        float pen = size / 24, near = size * 5 / 8, far = size * 5 / 6;
        var bars = new ArrayList<Bar>();
        for (int side = 0; side < 2; side++) {
            bars.add(new Bar(offset, side == 0 ? offset : h - offset - band, w - 2 * offset, band, blue));
            bars.add(new Bar(side == 0 ? offset : w - offset - band, offset, band, h - 2 * offset, blue));
        }
        for (int side = 0; side < 2; side++) {
            bars.add(new Bar(far, side == 0 ? 0 : h - pen, w - 2 * far, pen, color));
            bars.add(new Bar(side == 0 ? 0 : w - pen, far, pen, h - 2 * far, color));
        }
        for (int corner = 0; corner < 4; corner++) {
            boolean left = (corner & 1) == 0, top = corner < 2;
            for (float at : new float[]{0, near, far}) {
                float end = (at == near ? far : near) + pen;
                bars.add(new Bar(left ? 0 : w - end, top ? at : h - at - pen, end, pen, color));
                bars.add(new Bar(left ? at : w - at - pen, top ? 0 : h - end, pen, end, color));
            }
        }
        return new PageOrnament(w, h, List.copyOf(bars));
    }
}

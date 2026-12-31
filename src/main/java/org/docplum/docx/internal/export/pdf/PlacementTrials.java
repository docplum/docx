package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Region;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 只跟踪当前尚未落纸的源片。换栏、约束断字各试其余可行位置，不能靠递增页号掩盖循环。 */
final class PlacementTrials {
    enum Action { ENTER, MOVE_WORD }

    record Area(boolean first, boolean odd, int column, float left, float width, float top, float y, float bottom,
                float gap, float priorBottom, List<Exclusion> margins, List<Exclusion> sides, List<Region> obstacles) {
        Area {
            margins = List.copyOf(margins);
            sides = List.copyOf(sides);
            obstacles = List.copyOf(obstacles);
        }
    }

    private record Attempt(Action action, int block, ParagraphPlan.Row row, float height, Area area) {
        String describe() {
            String origin = row == null ? "" : " 段 " + block + " 源 " + row.start().atom() + "→" + row.end().atom();
            return action + origin + " 栏 " + area.column + " 宽 " + area.width + " 纵区间 "
                    + area.y + "…" + area.bottom + " 行高 " + height;
        }
    }

    private final Set<Attempt> tried = new HashSet<>();
    private Attempt previous;

    void tryAt(Action action, int line, ParagraphPlan.Binding binding, Band band, Area area) throws IOException {
        var next = new Attempt(action, binding == null ? -1 : binding.block(), binding == null ? null : binding.row(),
                band.fitHeight(), area);
        if (!tried.add(next))
            throw new IOException("排版重复且未消耗内容 行 " + line + " " + previous.describe() + " → " + next.describe());
        previous = next;
    }

    void consumed() {
        if (previous == null) return;
        tried.clear();
        previous = null;
    }
}

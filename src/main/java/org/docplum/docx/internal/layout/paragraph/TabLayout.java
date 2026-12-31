package org.docplum.docx.internal.layout.paragraph;

import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.Tab;
import org.docplum.docx.internal.typography.breaking.LineBreakRules;
import org.docplum.docx.internal.typography.breaking.WordSpacing.Measured;

import java.util.List;

/** 一次制表位定位。试排检查站点，排入行内时使用同一组的实际进宽。 */
public record TabLayout(Tab stop, float width, float edge, boolean absolute,
                        boolean continued, float left, float right) {
    // 有下一站时，Word 以站点本身判断能否起组。站点尚在界内，即使右半段太长也先贴边排。
    // 刚好贴边时仅能容纳全部落在站点左侧的组。空尾 Tab 也会找站，手动换行则结束本组。
    public boolean wraps(Measured previous, float cursor, boolean bounded, float groupEdge) {
        if (absolute) return false;
        if (continued && (stop.position() > groupEdge + .001f
                || right > 0 && stop.position() >= groupEdge - .001f)) return true;
        if (stop.position() <= edge + .001f) return false;
        if (stop.align().equals("left") || stop.align().equals("start")) return true;
        // 在可继续越栏的旧版布局中保留放开的行宽。其余连续默认站不允许停在同一边界。
        return bounded && previous != null && previous.tab() && (cursor >= edge - .001f
                || stop.align().isEmpty() && previous.stop() != null && previous.stop().right());
    }

    // 居中组的起点可能仍在当前可写区。只有换行器实际找到断点，本站才算已消耗。
    public boolean canStartBeforeEdge(Measured control) {
        return !absolute && stop.align().equals("center") && stop.leader().isEmpty()
                && stop.position() - left < edge - .001f
                && control.item() instanceof Text t && !t.style().paintsSpaces() && !t.style().underline();
    }

    // 尾站令本组整体移行时，新行先按原站点容纳组内字符。截断后的最终对齐只量本行。
    public float leadingWidth(float cursor, float groupEdge) {
        if (!continued || absolute || stop.align().equals("decimal")
                || !wraps(null, cursor, false, groupEdge)) return width;
        return Math.max(0, Math.min(edge, stop.position() - left) - cursor);
    }

    // Word 用自然行的相邻站点差求最小列宽。连续的相对制表符可分段计量，
    // 即使排字时某个显式站点与前文不允许自动分开，也不能重复计入前面已占用的站距。
    public boolean separateWidth(Measured previous) {
        return previous.tab() && !absolute;
    }

    public boolean usesIndent(ParagraphStyle style, float lineWidth) {
        return style.right() > 0 && edge > lineWidth - style.right() && style.punctuation().modern();
    }

    private static boolean boundary(Measured atom) {
        return atom.tab() || atom.item().advance() != null;
    }

    // 组内断行只按本行字面重算。已接纳整组时，末尾未绘制的空格仍属于该组，
    // 是否计入站距由 measure 统一决定。只保存这段尾部，不让行持有整个源段。
    public static <T extends Measured> List<T> completedTail(List<T> atoms, int visible, int consumed) {
        if (visible >= consumed) return List.of();
        var next = LineBreakRules.nextMeasured(atoms, consumed);
        if (next != null && !boundary(next)) return List.of();
        return List.copyOf(atoms.subList(visible, consumed));
    }

    public static TabLayout measure(ParagraphStyle style, List<? extends Measured> atoms, int index,
                                    float cursor, float limit, float lineWidth) {
        var text = (Text) atoms.get(index).item();
        var stop = text.tabStop(style, cursor, lineWidth);
        float edge = stop.textLimit(style, lineWidth);
        boolean absolute = text.position() != null;
        if (!stop.aligned()) {
            float position = stop.align().isEmpty() ? stop.position() : Math.min(stop.position(), edge);
            return new TabLayout(stop, Math.max(0, position - cursor), edge, absolute, false, 0, 0);
        }

        boolean decimal = stop.align().equals("decimal");
        boolean digits = false;
        double point = -1, total = 0, visible = 0;
        Measured previous = null;
        int i = index + 1;
        for (; i < atoms.size(); i++) {
            var a = atoms.get(i);
            if (boundary(a)) break;
            if (a.spacingTransparent()) continue;
            total += a.advance(style, previous);
            if (decimal && point < 0 && Tab.decimalPoint(a.code(), digits))
                point = total - a.width() - a.frameAdvance(previous);
            digits |= Tab.digit(a.code());
            if (!a.space()) visible = total;
            previous = a;
        }
        // 是否还有下一站与组内可见宽度相互独立。尾站仍参与临界换行，居中或右对齐只量取本组字面。
        // 小数对齐没有小数点时保留完整计宽，不能按普通右对齐处理。
        if (!decimal && !style.punctuation().wrapSpaces()) total = visible;
        double left = point >= 0 ? point : stop.align().equals("center") ? total / 2 : total;
        double right = total - left;
        double position = Math.min(stop.position(), edge - right);
        if (stop.right()) position = Math.min(position, limit);
        return new TabLayout(stop, (float) Math.max(0, position - cursor - left), edge, absolute,
                i < atoms.size() && atoms.get(i).tab(), (float) left, (float) right);
    }
}

package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.layout.paragraph.TabLayout;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.FieldKind;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.text.ParagraphStyle;

import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.typography.breaking.WordSpacing.between;
import static org.docplum.docx.internal.typography.breaking.WordSpacing.expandableAfter;

/** 折行时选定制表组的度量范围。页码解析只能在相同范围内更新站点。 */
record LineTabs(boolean wholeGroup, List<Atom> tail) {
    static final LineTabs LINE = new LineTabs(false, List.of());
    private static final LineTabs WHOLE_GROUP = new LineTabs(true, List.of());

    static LineTabs accepted(List<Atom> atoms, int visible, int consumed) {
        var tail = TabLayout.completedTail(atoms, visible, consumed);
        return tail.isEmpty() ? LINE : new LineTabs(false, tail);
    }

    static float limit(Paragraph p, float width) {
        if (p.style().punctuation().modern()) return Float.POSITIVE_INFINITY;
        // 自动目录换用较窄页面时，旧的右制表位可能还记录着原页宽。
        for (var item : p.inlines()) {
            if (item instanceof Field f && f.kind() == FieldKind.PAGEREF && f.bookmark().startsWith("_Toc")) {
                return width;
            }
        }
        return Float.POSITIVE_INFINITY;
    }

    LineTabs afterBreak(ParagraphStyle style, List<Atom> row, int markerEnd,
                        float left, float edge, float limit) {
        // 只看实收的尾站。试过但已退回下一行的站点不参与这次决定。
        for (int i = row.size() - 1; i >= markerEnd; i--) {
            var tab = row.get(i);
            if (!tab.tab()) continue;
            if (tab.stop() == null || !tab.stop().aligned()) break;
            if (style.rtl() || justifyTabTail(style, row, markerEnd)) return WHOLE_GROUP;
            position(style, row, left, edge, markerEnd, limit);
            break;
        }
        return this;
    }

    // 行尾实际挂出的部分可以借用末个左制表位的空白。只减定稿宽度，重排仍按原站点度量。
    static List<Atom> fitOverhang(List<Atom> row, int index, float overhang) {
        if (index < 0 || overhang <= 0) return row;
        var tab = row.get(index);
        var stop = tab.stop();
        if (stop == null || stop.aligned() || tab.width() <= 0) return row;
        var result = new ArrayList<>(row);
        result.set(index, tab.positioned(stop, Math.max(0, tab.width() - overhang)));
        return result;
    }

    // 两端对齐优先扩展站点后的词间空格；仅剩一个词时才把整词移到右端。
    private static boolean justifyTabTail(ParagraphStyle style, List<Atom> row, int markerEnd) {
        if (!style.align().equals("both")) return false;
        for (int i = row.size() - 1; i >= markerEnd; i--) {
            if (row.get(i).tab()) break;
            if (expandableAfter(style, row, i)) return true;
        }
        return false;
    }

    void position(ParagraphStyle style, List<Atom> resolved, float left, float width,
                  int markerEnd, float tabLimit) {
        // 整组站距包含移到后续行的正文。用解析后的单行反算会把首站推走。
        if (wholeGroup) return;
        List<Atom> measured = resolved;
        if (!tail.isEmpty()) {
            measured = new ArrayList<>(resolved.size() + tail.size());
            measured.addAll(resolved);
            measured.addAll(tail);
        }
        double cursor = left;
        Atom previous = null;
        for (int i = 0; i < resolved.size(); i++) {
            var a = resolved.get(i);
            if (a.spacingTransparent()) continue;
            if (previous != null) cursor += between(style, previous, a) + a.kern();
            if (a.tab() && i >= markerEnd) {
                a = a.positioned(TabLayout.measure(style, measured, i, (float) cursor, tabLimit, width));
                resolved.set(i, a);
            }
            cursor += a.advance(previous, 0);
            previous = a;
        }
    }
}

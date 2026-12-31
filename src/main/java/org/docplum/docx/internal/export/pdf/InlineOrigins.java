package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.text.ParagraphStyle;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 格内字符锚和纵排行锚都使用所附字簇排定后的起点。 */
final class InlineOrigins {
    private Drawing reference;
    private int boundary = -1;
    private int source = -1;
    private boolean after;
    private final Map<Atom, List<Drawing>> watched = new IdentityHashMap<>();
    private final Map<Drawing, Float> starts = new IdentityHashMap<>();

    void watch(Drawing drawing, List<Atom> atoms, int offset) {
        int index = previous(atoms, offset);
        if (index >= 0) watched.computeIfAbsent(atoms.get(index), ignored -> new ArrayList<>()).add(drawing);
    }

    void character(Drawing drawing, List<Atom> atoms, int offset, boolean trailing) {
        reference = drawing;
        boundary = offset;
        source = previous(atoms, offset);
        after = trailing;
    }

    private static int previous(List<Atom> atoms, int offset) {
        for (int i = offset - 1; i >= 0; i--) {
            var atom = atoms.get(i);
            if (atom.hardBreak()) break;
            if (atom.spacingTransparent()) continue;
            return i;
        }
        return -1;
    }

    Map<Drawing, Float> positions() { return starts; }
    int source() { return source; }

    // 以插入点归行。前字在上一行时用新行的实际起点，同一行裁去的尾空白取行末。
    Line line(int start, LineScanner.Cut cut, int index) {
        var anchor = cut.contains(start, boundary) ? reference : null;
        return anchor == null && watched.isEmpty() ? null : new Line(this, anchor, index, source < start);
    }

    // 源下标经裁尾、制表位定位、域展开及双向重排后仍指向同一处，不依赖替换前的字形对象。
    record Line(InlineOrigins paragraph, Drawing anchor, int index, boolean leading) {
        Line at(int resolved) { return new Line(paragraph, anchor, resolved, leading); }

        void mark(PdfText.VisualOrder order, int visual, float x, List<PdfLayout.LineAnchor> wraps, ParagraphStyle style) {
            var atom = order.row().get(visual);
            var drawings = paragraph.watched.get(atom);
            if (drawings != null) for (var drawing : drawings) paragraph.starts.put(drawing, x + atom.inset());
            if (anchor != null && order.logical(visual) == index) {
                float at = x + (paragraph.after ? atom.width() : atom.inset());
                wraps.add(new PdfLayout.LineAnchor(anchor, style, at, 0, true));
            }
        }

        void finish(float start, float end, List<PdfLayout.LineAnchor> wraps, ParagraphStyle style) {
            if (anchor != null && index < 0) wraps.add(new PdfLayout.LineAnchor(anchor, style, leading ? start : end, 0, true));
        }
    }
}

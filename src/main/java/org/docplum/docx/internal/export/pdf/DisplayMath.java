package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.InlineBox;
import org.docplum.docx.internal.export.pdf.PdfLayout.LinePosition;
import org.docplum.docx.internal.export.pdf.PdfLayout.Painter;
import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.layout.paragraph.ParagraphMeasure;
import org.docplum.docx.internal.model.Equation;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Break;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

/** 独立显示公式的断行与成组对齐。断点保留段内原子下标，重排不改写试排输入。 */
final class DisplayMath {
    // 同一处算符的连续、行尾和行首形态。断开时只留与同一行操作数相邻的一侧间距。
    private record Part(InlineBox whole, InlineBox tail, InlineBox head, int rank) implements Painter {
        @Override public void draw(PdfCanvas canvas, float x, float y) throws IOException {
            whole.painter().draw(canvas, x, y);
        }
    }

    static InlineBox part(InlineBox body, InlineBox symbol, float left, float right,
                          InlineBox end, InlineBox start, int rank) {
        var whole = join(body, left, symbol, right);
        var tail = end == null ? body : join(body, left, end, 0);
        var head = start == null ? null : join(InlineBox.EMPTY, 0, start, right);
        return new InlineBox(whole.width(), whole.up(), whole.down(), new Part(whole, tail, head, rank));
    }

    private static InlineBox join(InlineBox body, float left, InlineBox sign, float right) {
        float offset = body.width() + left;
        return new InlineBox(offset + sign.width() + right, Math.max(body.up(), sign.up()),
                Math.max(body.down(), sign.down()), (canvas, x, y) -> {
            body.painter().draw(canvas, x, y);
            sign.painter().draw(canvas, x + offset, y);
        });
    }

    private record Band(float space, float left, float full) {}
    private record Cut(int start, int end, float indent, float width, InlineBox head, InlineBox tail) {}

    private final Band band;
    private final Cut cut;
    private final float offset;
    private final DisplayMath next;

    private DisplayMath(Band band, Cut cut, float offset, DisplayMath next) {
        this.band = band;
        this.cut = cut;
        this.offset = offset;
        this.next = next;
    }

    int end() { return cut.end; }

    // 自动断点连接的是同一条独立公式。显式换行即使参与同组居中，也允许分页。
    boolean continues() { return cut.tail != null; }

    LinePosition place(List<Atom> row) {
        int first = 0;
        while (!(row.get(first).item() instanceof Equation)) first++;
        var atom = row.get(first);
        if (cut.tail == null && cut.head == null) {
            var wrap = ((Equation) atom.item()).wrapping();
            if (PdfMath.placeNumbered(row, atom, band.space - wrap.left() - wrap.right())) {
                return new LinePosition("left", band.left + wrap.left(), false);
            }
        }
        if (cut.tail != null) row.set(row.size() - 1, fragment(Lists.last(row), cut.tail));
        if (cut.head != null) row.add(first, fragment(atom, cut.head));
        return new LinePosition("left", offset, false);
    }

    private static Atom fragment(Atom original, InlineBox box) {
        return new Atom(original.item(), -1, null, box.width(), box.height(), box, 0, 0, 0);
    }

    // 列宽未定时只要求能放下独立公式的不可拆片段。实排允许释放段落和续行缩进，
    // 故二者不计入固有宽。断点两侧使用同一份算符及边距，不能按完整算符重复预留。
    static ParagraphMeasure.Widths measure(List<Atom> atoms) {
        float width = 0, ideal = 0, minimum = 0, run = 0, margins = 0;
        for (var atom : atoms) {
            if (atom.item() instanceof Bookmark) continue;
            if (atom.item().advance() == Break.LINE) {
                ideal = Math.max(ideal, width);
                minimum = Math.max(minimum, run);
                width = run = 0;
                continue;
            }
            if (!(atom.item() instanceof Equation eq) || eq.wrapping() == null) return null;
            margins = Math.max(margins, eq.wrapping().left() + eq.wrapping().right());
            width += atom.width();
            var part = part(atom);
            if (part == null) run += atom.width();
            else {
                minimum = Math.max(minimum, run + part.tail.width());
                run = part.head == null ? 0 : part.head.width();
            }
        }
        if (ideal == 0 && width == 0) return null;
        minimum = Math.max(minimum, run) + margins;
        return new ParagraphMeasure.Widths(minimum, Math.max(ideal, width) + margins, minimum);
    }

    static DisplayMath fit(DisplayMath prior, List<Atom> atoms, int start, int limit, float space, float left, float full) {
        int first = start;
        while (first < limit && atoms.get(first).item() instanceof Bookmark) first++;
        if (first >= limit || !(atoms.get(first).item() instanceof Equation eq) || eq.wrapping() == null)
            return null;
        var band = new Band(space, left, full);
        if (prior != null && prior.band.equals(band)) {
            if (prior.cut.start == start) return prior;
            if (prior.next != null && prior.next.cut.start == start) return prior.next;
        }
        var wrap = eq.wrapping();
        float width = Math.max(0, space - wrap.left() - wrap.right());
        float origin = left + wrap.left();
        boolean group = eq.lineAlignment().equals("centerGroup");
        var lines = new ArrayList<Cut>();
        int at = start;
        // 重新对齐已收下的短前缀时只换行带。沿用断点才能保留算符在行尾与续行的两种形态。
        if (limit < atoms.size()) {
            if (prior == null) return null;
            lines.add(prior.cut);
            at = prior.end();
        }
        // centerGroup 把手动分行和自动折行排在同一组，空行和正文截断分组。
        while (at < limit) {
            int end = at;
            boolean found = false;
            while (end < limit) {
                var atom = atoms.get(end);
                if (!(atom.item() instanceof Bookmark)) {
                    if (!(atom.item() instanceof Equation e) || e.wrapping() == null
                            || group && at != start && !e.lineAlignment().equals("centerGroup")) break;
                    found = true;
                }
                end++;
            }
            if (!found || end < limit && !atoms.get(end).hardBreak()) break;
            // 不可拆的操作数放不下时依次释放续行缩进、段落缩进，始终以当前行带为界。
            if (!split(lines, atoms, at, end, width, wrap.indent(), false)
                    && (wrap.indent() == 0 || !split(lines, atoms, at, end, width, 0, false))) {
                if (full > space) {
                    width = Math.max(0, full - wrap.left() - wrap.right());
                    origin = wrap.left();
                }
                split(lines, atoms, at, end, width, 0, true);
            }
            if (!group || end == limit || atoms.get(end).item().advance() != Break.LINE) break;
            at = end + 1;
        }
        float widest = 0;
        for (var line : lines) widest = Math.max(widest, line.indent + line.width);
        boolean right = wrap.wrapRight() && lines.size() > 1;
        DisplayMath result = null;
        for (int i = lines.size() - 1; i >= 0; i--) {
            var line = lines.get(i);
            boolean continuation = line.start > 0 && !atoms.get(line.start - 1).hardBreak();
            float free = Math.max(0, width - line.width);
            float x = origin;
            if (continuation && right) x += free;
            else if (group) x += line.indent + (right ? 0 : Math.max(0, width - widest) / 2);
            else if (continuation) x += line.indent;
            else if (eq.lineAlignment().equals("right")) x += free;
            else if (eq.lineAlignment().equals("center")) x += free / 2;
            result = new DisplayMath(band, line, x, result);
        }
        return result;
    }

    private static Part part(Atom atom) {
        return atom.item() instanceof Equation && atom.inline().painter() instanceof Part p ? p : null;
    }

    private static boolean split(List<Cut> lines, List<Atom> atoms, int start, int end,
                                 float width, float indent, boolean allowOversize) {
        int saved = lines.size();
        while (start < end) {
            var previous = start == 0 ? null : part(atoms.get(start - 1));
            var head = previous == null ? null : previous.head;
            float offset = previous == null ? 0 : indent;
            float room = nearestLayoutUnit(width - offset);
            float pen = head == null ? 0 : head.width();
            int rank = 0;
            Cut cut = null;
            for (int i = start; i < end; i++) {
                var atom = atoms.get(i);
                var part = part(atom);
                if (part != null) {
                    float tail = pen + part.tail.width();
                    // 优先在关系符前后断开，再到加减和乘除。首行不足缩进时优先靠后断。
                    int priority = previous == null && tail < indent ? 0 : part.rank;
                    if (priority >= rank && (nearestLayoutUnit(tail) <= room || allowOversize && cut == null)) {
                        rank = priority;
                        cut = new Cut(start, i + 1, offset, tail, head, part.tail);
                    }
                }
                pen += atom.width();
                if (nearestLayoutUnit(pen) > room) {
                    if (cut != null) break;
                    if (!allowOversize) {
                        lines.subList(saved, lines.size()).clear();
                        return false;
                    }
                }
                if (i + 1 == end) cut = new Cut(start, end, offset, pen, head, null);
            }
            lines.add(cut);
            start = cut.end;
        }
        return true;
    }
}

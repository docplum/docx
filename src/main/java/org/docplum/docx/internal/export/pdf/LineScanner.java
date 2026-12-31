package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.layout.floating.TextWrap.Span;
import org.docplum.docx.internal.layout.paragraph.TabLayout;
import org.docplum.docx.internal.model.FormControl;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.HorizontalRule;
import org.docplum.docx.internal.model.Model.LineBreak;
import org.docplum.docx.internal.model.Model.NoteRule;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.BottomHyphen;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.typography.breaking.LineFit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;

import static org.docplum.docx.internal.export.pdf.PdfText.sum;
import static org.docplum.docx.internal.typography.breaking.LineBreakRules.*;
import static org.docplum.docx.internal.typography.breaking.WordSpacing.*;

/** 每个段落的断行输入。源字簇保留原始度量，依赖行带的尺寸仅供本次试排使用。 */
final class LineScanner {
    private final PdfFonts fonts;
    private final PageFields fields;
    private final ParagraphStyle style;
    private final List<Atom> atoms;
    private final boolean inCell, fillCell;
    private final float full, height;
    private final LineTail tail;
    private final int latinPrefix;
    private final BitSet cuts;

    LineScanner(PdfFonts fonts, PageFields fields, ParagraphStyle style, List<Atom> atoms,
                float full, float height, boolean inCell, boolean fillCell, int latinPrefix, BitSet cuts) {
        this.fonts = fonts;
        this.fields = fields;
        this.style = style;
        this.atoms = atoms;
        this.full = full;
        this.height = height;
        this.inCell = inCell;
        this.fillCell = fillCell;
        this.latinPrefix = latinPrefix;
        this.cuts = cuts;
        this.tail = new LineTail(style, inCell, atoms);
    }

    /** 重选较宽行带时只保留源断点、裁尾和续排位置，不携带上一行带的宽度和页码空位。 */
    record Cut(int end, int inkEnd, int next, Break advance, boolean hard, boolean wrapped,
               boolean hasBreak, boolean softHyphen, Atom autoHyphen) {
        // 自动断点或显式换行后的插入点归后行，段末归末行。
        boolean contains(int start, int boundary) {
            return boundary >= start && (boundary < next || boundary == next && !wrapped && !hard);
        }

        BottomHyphen bottom(BottomHyphen policy) {
            return autoHyphen != null || softHyphen && policy == BottomHyphen.MOVE_LINE ? policy : BottomHyphen.ALLOW;
        }

        TextStyle endMark(Paragraph p, List<Atom> atoms) {
            if (hard && atoms.get(end).item() instanceof LineBreak br) return br.style();
            if (wrapped) return inkEnd < end && atoms.get(end - 1).item() instanceof Text t ? t.style() : null;
            return p.base();
        }
    }

    record Lane(Span span, float width, float left, float markerWidth, float space, float tabLimit) {
        float edge() { return span.x() + width; }
        float origin() { return span.x() + left; }
    }

    Attempt scan(int start, Lane lane, Cut retained, DisplayMath formula, boolean separate, boolean allowHyphen)
            throws IOException {
        var attempt = new Attempt(start, lane);
        int end = retained == null ? atoms.size() : retained.end();
        if (!separate) {
            if (formula == null) attempt.read(end, allowHyphen);
            else attempt.afterInk = attempt.at = formula.end();
        }
        attempt.cut = retained != null && attempt.at == end ? retained : attempt.select();
        return attempt;
    }

    record Content(List<Atom> atoms, int markerEnd, LineTabs tabs, InlineOrigins.Line origins) {}

    final class Attempt {
        private final Lane lane;
        private final int start;
        private final LineFit fit = new LineFit(tail);
        private final PageFields.Slots slots = fields.inMargin() ? new PageFields.Slots() : null;
        private final BreakCursor<Atom> boundary = new BreakCursor<>(style.punctuation());
        private int at, afterInk;
        private float available;
        private double pen;
        private Atom dash;
        private boolean usesIndent;
        private boolean indenting = fixedIndent(style), keepOpening, tabBoundary, trialTab;
        private Cut cut;
        // 只有站点、控件及分隔线需要行带相关的尺寸。未收下的值不会出现在下一次试排。
        private HashMap<Integer, Atom> replacements;

        private Attempt(int start, Lane lane) {
            this.lane = lane;
            this.start = at = afterInk = start;
            available = Math.max(1, lane.space * style.kashidaFit());
        }

        Cut cut() { return cut; }
        PageFields.Slots slots() { return slots; }
        boolean emptyColumn() { return cut.advance == Break.COLUMN && afterInk == start; }

        // 失败的制表组单独换区。普通单词在没有合法断点时优先尝试较宽的右侧。
        boolean preferNext() {
            var next = lane.span.next();
            if (next == null) return false;
            if (tabBoundary) return pen == 0;
            return !cut.hasBreak && at < atoms.size() && at > start && !atoms.get(at).hardBreak()
                    && (trialTab || next.width() > lane.width);
        }

        private Cut select() {
            boolean hard = at < atoms.size() && atoms.get(at).hardBreak();
            boolean wrapped = at < atoms.size() && !hard;
            int visible = fit.visibleEnd(start, at, wrapped);
            boolean soft = wrapped && at > start && visible == at && atoms.get(at - 1).optionalHyphen() && fit.breakAt(at);
            return new Cut(at, visible, hard ? at + 1 : fit.resume(at, wrapped),
                    hard ? atoms.get(at).item().advance() : Break.LINE, hard, wrapped, fit.hasBreak(), soft,
                    wrapped && fit.hyphenAt(at) ? dash : null);
        }

        private void read(int limit, boolean allowHyphen) throws IOException {
            while (at < limit) {
                var source = atoms.get(at);
                if (source.hardBreak()) break;
                // 书签不占宽，自动折行时跟随后文。它也不能截断前后字之间的换行机会。
                if (source.item() instanceof Bookmark) {
                    at++;
                    continue;
                }
                var previous = boundary.measured();
                if (previous != null && previous.item() instanceof HorizontalRule) break;
                // 无字面的登记项只推进源游标，不用它重新裁决前一字的悬挂或压缩。
                // 有实际注号时仍和紧随的数字一起试放、一起撤销。
                if (source.spacingTransparent() && (at + 1 == atoms.size() || !sameNoteMark(source, atoms.get(at + 1)))) {
                    opening(source, previous);
                    boundary.advance(source);
                    afterInk = ++at;
                    continue;
                }
                if (source.item() instanceof HorizontalRule && afterInk > start) break;
                int through = at + 1;
                float used = (float) pen;
                var a = measure(source, used, through);
                if (tabBoundary) break;
                if (a != source) {
                    if (replacements == null) replacements = new HashMap<>();
                    replacements.put(at, a);
                }
                float gap = previous == null ? 0 : between(style, previous, a);
                boolean inRightIndent = a.tab() && usesIndent;
                offer(a, gap, used, inRightIndent, allowHyphen);
                gap = append(a, gap);
                double candidate = pen + a.advance(previous, gap);
                // 字簇和自动注号分别整组试放。各字面参与字距和边框，组内不产生断点。
                while (through < atoms.size()) {
                    var mark = atoms.get(through);
                    if (!mark.attached() && !sameNoteMark(boundary.source(), mark)) break;
                    var last = boundary.measured();
                    float inner = last == null ? 0 : between(style, last, mark);
                    candidate += mark.advance(last, append(mark, inner));
                    through++;
                }
                if (slots != null && used > 0 && a.item() instanceof Field)
                    slots.followingText(style.punctuation(), atoms, at, available - used - gap - a.frameAdvance(previous));
                if (!fit.accept(at, through, boundary.source(), previous, used, (float) candidate, available)) {
                    at = thaiSaraAmBreak(atoms, start, fit.fallback(start, afterInk));
                    return;
                }
                opening(boundary.source(), previous);
                pen = candidate;
                afterInk = at = through;
            }
        }

        private float append(Atom item, float gap) {
            var previous = boundary.measured();
            boundary.advance(item);
            if (previous == null || item.spacingTransparent()) return 0;
            if (indenting && !inIndent(previous)) indenting = false;
            if (!indenting) fit.append(previous, item, gap);
            if (item.tab()) indenting = fixedIndent(style);
            return gap + item.kern();
        }

        private Atom measure(Atom a, float used, int through) throws IOException {
            if (a.tab()) return placeTab(a, used, through);
            if (a.item() instanceof FormControl field)
                return FormLayout.fit(fonts, atoms, at, field, available, used, height, style, fillCell);
            if (a.item() instanceof HorizontalRule)
                return new Atom(a.item(), -1, a.glyph(), Math.max(0, Math.min(full, available)), 0);
            var previous = boundary.measured();
            if (previous != null && previous.item() instanceof NoteRule && a.item() instanceof NoteRule rule
                    && !rule.continued() && available > used + .01f && a.width() > available - used) {
                // 脚注分隔线每段两英寸。末段只占剩余宽度，下一段才另起一行。
                return new Atom(rule, -1, a.glyph(), available - used, 0);
            }
            return a;
        }

        private Atom placeTab(Atom a, float used, int through) {
            var previous = boundary.measured();
            float cursor = lane.origin() + lane.markerWidth + used;
            float edge = lane.edge();
            var tab = TabLayout.measure(style, atoms, at, cursor, lane.tabLimit, edge);
            float groupEdge = style.punctuation().modern() && !style.rtl()
                    ? fields.tabEdge(edge, inCell) : Float.POSITIVE_INFINITY;
            if ((used > 0 || lane.span.next() != null) && tab.wraps(previous, cursor, Float.isFinite(available), groupEdge)) {
                if (at != start || !fields.inMargin() || !tab.canStartBeforeEdge(a)) {
                    tabBoundary = true;
                    return a;
                }
                trialTab = true;
            }
            var stop = tab.stop();
            if (slots != null && previous != null && previous.tab() && stop.right() && style.punctuation().modern()) {
                slots.afterTab(following(atoms, through), Math.min(stop.position(), tab.edge()) - cursor);
            }
            usesIndent = tab.usesIndent(style, edge);
            // 旧版右对齐站点允许越栏，缩窄后的目录仍受原栏制表边界限制。
            float right = stop.right() ? Math.min(tab.edge(), lane.tabLimit) : tab.edge();
            available = Math.max(available, right - cursor + used);
            return a.positioned(stop, used == 0 ? tab.leadingWidth(cursor, groupEdge) : tab.width());
        }

        private void offer(Atom a, float gap, float used, boolean inRightIndent, boolean allowHyphen) throws IOException {
            var previous = boundary.source();
            // 无环绕浮动锚点不单独占行，伸入右缩进的站点也不保留前置断点。
            if (!keepOpening && !inRightIndent && boundary.canBreakBefore(a, at < latinPrefix, fields.inMargin())
                    && (used > 0 || !(previous.item() instanceof DrawingRun) && !previous.zeroWidthBreak())) {
                fit.offer(afterInk, previous, a, used, previous.breakAdvance(boundary.measured()), gap, available);
            }
            // 自然断点和自动断词竞争，选定前不插入字形。
            if (allowHyphen && cuts.get(at) && previous != null && previous.item() instanceof Text t
                    && fit.tryHyphen(available, style.punctuation().hyphenation().zone())) {
                var candidate = fonts.text.autoHyphen(t);
                if (fit.offerHyphen(afterInk, previous, candidate, gap + a.width(), used, available, cuts)) dash = candidate;
            }
        }

        private void opening(Atom a, Atom previous) {
            // 裁去空格后最后的东亚开符号或自定义禁排字符须连同留白一起移行。
            if (!fit.wrapsSpaces() && (fit.trimsSpaces() ? a.space() : a.ignorableSpace())) return;
            var rules = style.punctuation();
            keepOpening = !fit.wrapsSpaces() && rules.kinsoku() && cannotEnd(rules, a)
                    && (eastSlot(a) || previous != null && previous.ideograph()
                    || rules.limits().containsKey(language(rules, a)));
        }

        Content content(List<Atom> marker, TextStyle base, InlineOrigins origins) {
            var row = new ArrayList<Atom>(marker.size() + cut.end - start + 1);
            if (!marker.isEmpty()) {
                row.addAll(marker);
                row.add(new Atom(new Text("\t", base, ""), '\t', null, lane.markerWidth - sum(marker), 0));
            }
            int markerEnd = row.size();
            int source = origins == null ? -1 : origins.source(), local = -1;
            for (int i = start; i < cut.end; i++) {
                var atom = replacements == null ? atoms.get(i) : replacements.getOrDefault(i, atoms.get(i));
                if (i >= cut.inkEnd && !(atom.item() instanceof Bookmark)) continue;
                if (i == source) local = row.size();
                if (!atom.breakHint()) row.add(atom);
                else if (cut.softHyphen && i + 1 == cut.end) row.add(atom.visibleHyphen());
            }
            if (cut.autoHyphen != null) row.add(cut.autoHyphen);
            var tabs = LineTabs.LINE;
            if (replacements != null) {
                tabs = LineTabs.accepted(atoms, cut.inkEnd, cut.wrapped ? cut.next : cut.end);
                if (cut.wrapped)
                    tabs = tabs.afterBreak(style, row, markerEnd, lane.origin(), lane.edge(), lane.tabLimit);
            }
            return new Content(row, markerEnd, tabs, origins == null ? null : origins.line(start, cut, local));
        }
    }
}

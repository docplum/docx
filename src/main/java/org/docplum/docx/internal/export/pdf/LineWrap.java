package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.layout.floating.TextWrap.Clearance;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.layout.floating.TextWrap.LineWidth;
import org.docplum.docx.internal.layout.floating.TextWrap.Span;
import org.docplum.docx.internal.layout.paragraph.MarkerLayout;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.LineBreak;
import org.docplum.docx.internal.model.Model.Marker;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.LineLimits;

import java.io.IOException;
import java.util.List;

import static org.docplum.docx.internal.export.pdf.PdfText.balancedBold;
import static org.docplum.docx.internal.export.pdf.PdfText.sum;
import static org.docplum.docx.internal.layout.floating.TextWrap.available;
import static org.docplum.docx.internal.typography.breaking.LineBreakRules.*;
import static org.docplum.docx.internal.typography.breaking.WordSpacing.*;

/** 当前段落的可写区。选带时保留需求，得到实际行高后用相同的需求复验。 */
final class LineWrap {
    record Indents(float first, float rest) {}

    static Indents indents(ParagraphStyle style, List<Atom> items) {
        if (style.glyphIndent()) {
            for (int i = 0; i < items.size(); i++) {
                var atom = items.get(i);
                if (atom.glyph() == null) continue;
                // 开头的平衡空格可能用西文字体绘制。字符缩进仍以相同格式的首个全角字为准。
                if (i + 1 < items.size() && balancedBold(atom, items.get(i + 1))) continue;
                // 正缩进只影响首行，悬挂缩进只移动续行。取同一个起点避免两次抵消时引入误差。
                float shift = style.first(atom.glyph().boldAdvance());
                float base = style.frameLeft();
                return new Indents(base + Math.max(0, shift), base - Math.min(0, shift));
            }
        }
        return new Indents(style.left() + style.first(), style.left());
    }

    @FunctionalInterface
    interface Markers {
        List<Atom> measure(Marker marker, float width, float height) throws IOException;
    }

    private record Zones(List<Exclusion> items, boolean shapes, boolean modern, boolean twoSides, boolean tight) {
        static final Zones EMPTY = new Zones(List.of(), false, false, false, false);

        static Zones of(List<Exclusion> items, boolean modern, float width) {
            if (items.isEmpty()) return EMPTY;
            boolean shapes = items.stream().anyMatch(z -> z.wrap() != null);
            boolean both = !modern && !shapes && items.stream().anyMatch(z -> !z.margin() && z.bothSides(width));
            return new Zones(items, shapes, modern, both, !modern && items.stream().anyMatch(Exclusion::tight));
        }
    }

    private final Paragraph p;
    private final ParagraphStyle style;
    private final List<Atom> atoms;
    private final int latinPrefix;
    private final ParagraphPlan.Space area;
    private final Indents indent;
    private final Markers markers;
    private final boolean margin;
    private final float full, height, wrapLeft;
    private Zones zones;
    private final Span normal;
    private final int initial, markerLine, leading;

    LineWrap(Paragraph p, List<Atom> atoms, int latinPrefix, ParagraphPlan.Space area, int leading,
             float height, boolean margin, Markers markers) {
        this.p = p;
        style = p.style();
        this.atoms = atoms;
        this.latinPrefix = latinPrefix;
        this.area = area;
        indent = indents(style, atoms);
        this.leading = leading;
        // 段首分栏符和书签不消耗首行缩进或编号。一个实际空格就足以把编号留在原栏。
        int initial = 0;
        int markerLine = leading;
        while (initial < atoms.size()) {
            var item = atoms.get(initial).item();
            if (item.advance() == Break.COLUMN) markerLine++;
            else if (!(item instanceof Bookmark)) break;
            initial++;
        }
        this.initial = initial;
        this.markerLine = p.marker().isEmpty() ? -1 : markerLine;
        this.markers = markers;
        this.margin = margin;
        full = area.width();
        this.height = height;
        wrapLeft = Math.max(0, indent.rest());
        zones = Zones.of(area.obstacles(), style.punctuation().modern(), full);
        normal = new Span(0, full, Clearance.NONE, null);
    }

    boolean constrained() { return !zones.items.isEmpty(); }
    boolean hasPicture() { return zones.shapes; }

    // 跨页或跨栏时随原障碍一起失效的还有首词要求、轮廓步长和编号参照。
    void leaveColumn() { zones = Zones.EMPTY; }

    float continuationIndent() { return indent.rest(); }
    boolean hasMarker(int ordinal) { return ordinal == markerLine; }

    // 一次选择绑定到同一个源位置、原始行框和上次试切。复验不能重新推断本次消费了哪段余文。
    record Start(int ordinal, int atom, boolean partial, boolean clearAll, float y, Box natural, Retry retry) {}
    record Choice(Start origin, LineScanner.Lane lane, List<Atom> marker, boolean separate,
                  LineWidth demand, float extra) {
        LineScanner.Cut retained() { return origin.retry == null ? null : origin.retry.retained; }
        Retry nextBand() {
            var next = lane.span().next();
            return origin.retry == null ? Retry.beside(next) : origin.retry.next(next);
        }
    }

    Choice select(Start origin) throws IOException {
        int start = origin.atom;
        boolean partial = origin.partial, clearAll = origin.clearAll;
        boolean first = origin.ordinal == leading && !partial;
        boolean numbered = hasMarker(origin.ordinal) && !partial;
        boolean firstIndent = start <= initial && !partial;
        Box natural = origin.natural;
        float y = origin.y;
        if (!first && !partial && y + natural.fitHeight() > area.limit() + .01f) leaveColumn();
        float left = firstIndent ? indent.first() : indent.rest();
        boolean shapeWrap = zones.shapes;
        boolean modernWrap = zones.modern;
        boolean twoSides = zones.twoSides;
        // 旧版单侧浮表可拆词，双侧须同时检查可选行带。浮图才额外要求 1.5 倍字号。
        // 仅当该行还有文字或编号时才要求容纳文字。空行仍须满足 TextWrap 的几何边界。
        float minimum = shapeWrap && (start < atoms.size() || numbered) ? p.base().size() * 1.5f : 0;
        float besideWord = 0;
        // 同一行的后续行带已按实际余文选好，直接使用其断点和缩进。
        if (!partial && (modernWrap || twoSides || shapeWrap && (zones.tight || left > 0))) {
            float word = wordWidth(atoms, start, style, full, latinPrefix, margin);
            if (twoSides) besideWord = word;
            else minimum = modernWrap ? word : Math.min(minimum, word);
        }
        // 绕排时仍从版心边缘计算缩进。段首额外的缩进从可写区起算。
        boolean mark = first && constrained() && p.emptyMark();
        float inset = shapeWrap || mark ? left : Math.max(left, indent.rest());
        float endIndent = mark ? 0 : style.right();
        minimum = clearAll ? full : minimum + inset + endIndent;
        // clear 约束的是下一行。仅有清除符的首行不需要在浮表侧边再容纳正文和缩进。
        if (first && constrained() && p.marker().isEmpty()) {
            int at = start;
            while (at < atoms.size() && atoms.get(at).item() instanceof Bookmark) at++;
            if (at < atoms.size() && atoms.get(at).item() instanceof LineBreak br && br.clearAll()) minimum = 1;
        }
        boolean hanging = first && left < indent.rest() && !modernWrap && !mark;
        float shared = clearAll || hanging ? 0 : Math.min(wrapLeft, Math.max(0, inset));
        float extra = first ? area.preceding() : 0;
        boolean textNumber = numbered && style.punctuation().modern() && !style.rtl()
                && p.marker().picture() == null && p.marker().legacy() == null;
        List<Atom> marker = List.of();
        MarkerLayout number = null;
        if (textNumber && shapeWrap && p.marker().leadingTextTab()) {
            marker = markers.measure(p.marker(), full - left - style.right(), height);
            number = new MarkerLayout(style, p.marker(), left, indent.rest(), sum(marker));
        }
        LineWidth demand = !constrained() ? null : new LineWidth(minimum, shared,
                clearAll ? 0 : inset, clearAll ? 0 : endIndent, style.rtl(), number, besideWord);
        Span remainder = origin.retry == null ? null : origin.retry.span;
        Span span = remainder != null ? remainder : !constrained() ? normal
                : available(zones.items, full, y - extra, natural.height() + extra, natural.leadingBelow(),
                !style.punctuation().modern(), demand);
        return place(origin, span, left, numbered, marker, demand, extra);
    }

    private Choice place(Start origin, Span span, float left, boolean numbered, List<Atom> marker,
                         LineWidth demand, float extra) throws IOException {
        int start = origin.atom;
        float shared = demand == null ? 0 : demand.shared();
        MarkerLayout number = demand == null ? null : demand.number();
        float width = span.width();
        // 负右缩进允许伸入页边距，不能越过行内被浮图或表格截短的右边界。
        if (style.right() < 0 && !span.reachesEnd(full)) width += style.right();
        // 绕排块改变可写区的起点，制表位仍以原栏为坐标原点。
        float tabLimit = LineTabs.limit(p, span.x() + width);
        float overlap = Math.min(shared, span.x());
        left -= overlap;
        if (span.x() > 0) left = Math.max(0, left);
        float markerWidth = 0;
        if (numbered) {
            if (number == null) marker = markers.measure(p.marker(), width - left - style.right(), height);
            var layout = number == null
                    ? new MarkerLayout(style, p.marker(), indent.first(), indent.rest(), sum(marker)) : number;
            var at = layout.place(left, width, number == null ? 0 : span.x());
            left = at.start();
            markerWidth = at.extent();
        }
        if (style.punctuation().topLine() && markerWidth == 0) {
            int firstText = start;
            while (firstText < atoms.size() && atoms.get(firstText).item() instanceof Bookmark) firstText++;
            if (firstText < atoms.size()) {
                var a = atoms.get(firstText);
                if (eastSlot(a) && a.fullWidth() && LineLimits.OPEN.indexOf(a.code()) >= 0) left -= a.halfCell();
            }
        }
        float space = width - style.right() - left - markerWidth;
        // 图标和后缀占满本行时正文从续行开始。不能把第一个字强放在纸外。
        boolean separate = false;
        if (!marker.isEmpty() && p.marker().picture() != null) {
            for (int i = start; i < atoms.size(); i++) {
                var item = atoms.get(i);
                if (item.hardBreak()) break;
                if (item.width() <= 0 || item.ignorableSpace()) continue;
                separate = item.width() > space + .0001f;
                break;
            }
        }
        var lane = new LineScanner.Lane(span, width, left, markerWidth, space, tabLimit);
        return new Choice(origin, lane, marker, separate, demand, extra);
    }

    // 只保留被迫缩短的前缀断点。试排扩大了行高时要重选带，两个方向不能交替取回行内大图。
    sealed interface Result permits Accepted, Retry {
        Span span();
    }
    record Accepted(Span span) implements Result {}
    record Retry(Span span, int previousEnd, LineScanner.Cut retained) implements Result {
        static Retry beside(Span span) { return new Retry(span, -1, null); }
        Retry next(Span span) { return new Retry(span, previousEnd, retained); }
    }

    Result check(Choice choice, LineScanner.Cut cut, Box box, float objectHeight, float after) {
        var origin = choice.origin;
        Retry prior = origin.retry;
        int start = origin.atom;
        boolean partial = origin.partial;
        Box natural = origin.natural;
        boolean checkBand = prior == null && !partial && choice.demand != null;
        var span = choice.lane.span();
        boolean prefix = prior != null && cut.end() < prior.previousEnd && cut.end() > start && !partial
                && span.next() == null;
        float tailGap = zones.shapes && !zones.modern && cut.end() == atoms.size() && start < cut.end() ? after : 0;
        float top = origin.y - choice.extra;
        if (prefix || checkBand && (box.height() > natural.height() || tailGap > 0)) {
            var measured = prefix || box.height() > natural.height() ? box : natural;
            // 混排字号改变行框，不改变轮廓步距。撑高本行的行内实体按自身占高跨越轮廓。
            float step = Math.min(measured.fitHeight(), Math.max(natural.fitHeight(), objectHeight));
            var exact = available(zones.items, full, top, measured.height() + choice.extra, measured.leadingBelow(),
                    !style.punctuation().modern(), choice.demand, tailGap, step + choice.extra);
            if (!exact.equals(span) && (!prefix || exact.width() >= span.width()))
                return prefix ? new Retry(exact, -1, cut) : new Retry(exact, cut.end(), null);
        } else if (span.skip() > 0 && span.width() == full && !partial && box.height() < natural.height()) {
            var exact = available(zones.items, full, top, box.height() + choice.extra, box.leadingBelow(),
                    !style.punctuation().modern(), choice.demand);
            if (exact.width() == full) return new Accepted(exact);
        }
        return new Accepted(span);
    }

    Span beside(Span span, int start) {
        float need = wordWidth(atoms, start, style, full, latinPrefix, margin) + indent.rest() + style.right();
        return span.next().fitting(full, new LineWidth(need, wrapLeft, indent.rest(), style.right(), style.rtl(), null));
    }

    float emptyClearance(float y, Box natural, boolean clearAll) {
        return available(zones.items, full, y, natural.height(), clearAll ? 0 : natural.leadingBelow(),
                clearAll ? full : 1, !style.punctuation().modern(), 0, 0).skip();
    }

    // 页眉页脚先检查整个首词能否进入图侧。正文是否可拆词由 select 按实际环绕方式决定。
    static boolean blocksStart(ParagraphStyle style, List<Atom> items, float width, boolean margin,
                               Exclusion zone, float at, float bottom) {
        var indent = indents(style, items);
        float need = wordWidth(items, 0, style, width, latinPrefix(style.punctuation(), items), margin);
        float min = need + indent.first() + style.right();
        float shared = Math.max(0, Math.min(indent.first(), indent.rest()));
        return available(List.of(zone), width, at, bottom - at, 0, false,
                new LineWidth(min, shared, indent.first(), style.right(), style.rtl(), null)).skip() > 0;
    }

    private static float wordWidth(List<Atom> atoms, int start, ParagraphStyle style, float limit, int latinPrefix, boolean margin) {
        double width = 0;
        var boundary = new BreakCursor<Atom>(style.punctuation());
        for (int i = start; i < atoms.size() && width < limit; i++) {
            var atom = atoms.get(i);
            if (atom.item() instanceof Bookmark) continue;
            // 底色、文字框或下划线让空格需要绘制，但不会把连续普通空格变为一个不可拆的词。
            if (atom.hardBreak() || atom.tab()) break;
            var previous = boundary.source();
            if ((atom.wordSpace() || atom.ignorableSpace()) && !boundary.joins(atom)) {
                if (previous != null && atom.wordSpace()) {
                    int end = oppositeSpaces(atoms, i, atoms.size(), style.rtl());
                    for (; i < end; i++) width += atoms.get(i).width();
                }
                break;
            }
            if (boundary.canBreakBefore(atom, i < latinPrefix, margin))
                return (float) (width + previous.breakAdvance(boundary.measured()));
            if (!atom.spacingTransparent()) width += atom.advance(style, boundary.measured());
            boundary.advance(atom);
        }
        return (float) width;
    }
}

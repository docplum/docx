package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfLayout.LinePosition;
import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.typography.breaking.LineCompression;
import org.docplum.docx.internal.typography.breaking.LineExpansion;
import org.docplum.docx.internal.typography.breaking.LineFit;
import org.docplum.docx.internal.typography.breaking.WordSpacing;
import org.docplum.docx.internal.typography.eastasia.PunctuationPairs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

import static org.docplum.docx.internal.export.pdf.PdfText.sum;
import static org.docplum.docx.internal.typography.breaking.LineBreakRules.*;
import static org.docplum.docx.internal.typography.breaking.WordSpacing.*;

/** 对本行已接纳的逻辑字簇分配余量，按双向排版的映射只投影一次。 */
final class LineAlignment {
    record Result(PdfText.VisualOrder order, float x, float spare, int measuredEnd, int trailing,
                  boolean distribute, float frameTail, float[] before, float[] extra, float[] reductions) {
        List<Atom> row() { return order.row(); }
        float before(int index) { return before == null ? 0 : before[index]; }
        float extra(int index) { return extra == null ? 0 : extra[index]; }
        float reduction(int index) { return reductions == null ? 0 : reductions[index]; }
    }

    private final Paragraph p;
    private final ParagraphStyle style;
    private final String horizontal;
    private final List<Atom> row;
    private final int markerEnd, measuredEnd, firstWord;
    private final Atom following, paragraphEnd;
    private final LineCompression compression;
    private final boolean rtl, lastLine, alignedTab, thai, stretchLine, distribute, justify;
    private boolean hasAsian, balancedSpace, onlyFixed, plainText = true;
    private int lastTab = -1, lastIndex = -1;
    private float measured, wordSpaces, spaceWidthDelta;
    private float[] capacity;
    private Atom previous, penultimate;
    private BitSet opportunities, cellGaps;
    private final LineExpansion stretch;

    LineAlignment(Paragraph p, LinePosition placement, List<Atom> row, int markerEnd, Atom following, boolean lastLine) {
        this.p = p;
        this.row = row;
        this.markerEnd = markerEnd;
        this.following = following;
        this.lastLine = lastLine;
        style = p.style();
        rtl = placement.rtl();
        horizontal = placement.alignment();
        measuredEnd = alignmentEnd(style, horizontal, rtl, lastLine, row, markerEnd);
        int end = following == null ? inkEnd(row, markerEnd, measuredEnd, false) : 0;
        paragraphEnd = end > markerEnd ? row.get(end - 1) : null;
        measured = sum(measuredEnd == row.size() ? row : row.subList(0, measuredEnd));
        compression = new LineCompression(style);
        var indent = indent();
        firstWord = indent.end();
        alignedTab = indent.aligned();
        thai = following != null && horizontal.equals("thaiDistribute");
        stretchLine = following != null && ParagraphStyle.stretchWords(horizontal);
        // 旧模式按字符折行时也按字符拉伸，末行仍保持自然宽度。
        distribute = thai || horizontal.equals("distribute") || stretchLine && !rtl
                && !style.punctuation().modern() && style.punctuation().wrapSpaces();
        justify = !alignedTab && (distribute || stretchLine);
        stretch = justify && (!distribute || LineExpansion.distributed(style)) ? new LineExpansion(style) : null;
        onlyFixed = horizontal.equals("distribute") && !rtl && markerEnd == 0;
    }

    private record Indent(int end, boolean aligned) {}

    private Indent indent() {
        if (fixedIndent(style)) {
            // 最后一个制表位后的行首空格也属于缩进。纯空白行沿用原来的填空线处理。
            int start = measuredEnd;
            while (start > markerEnd && !row.get(start - 1).tab()) start--;
            int i = start;
            while (i < measuredEnd && inIndent(row.get(i))) i++;
            // 制表位前的文字固定。最后一站后没有正文时，整行都不再分配余量。
            if (start > markerEnd || i < measuredEnd && (i > start || horizontal.equals("distribute"))) {
                var stop = start > markerEnd ? row.get(start - 1).stop() : null;
                // 居中、右对齐和小数点站以尾段宽度定位。尾段放不下、站宽归零且自动换行时仍需拉伸。
                boolean aligned = stop != null && (stop.right() || stop.align().equals("center") || stop.align().equals("decimal"))
                        && (row.get(start - 1).width() > 0 || following == null || following.hardBreak());
                return new Indent(i, aligned);
            }
        }
        return new Indent(0, false);
    }

    int measuredEnd() { return measuredEnd; }
    int lastTab() { return lastTab; }

    /** 书签和被裁去的尾空格不参与行宽分配，容纳量记在对应的源字簇上。 */
    void include(Atom atom, int i) {
        if (atom.spacingTransparent()) return;
        if (!(atom.item() instanceof Text)) plainText = false;
        if (onlyFixed && !fixedText(atom)) onlyFixed = false;
        if (justify && !hasAsian) hasAsian = atom.eastAsianBreak();
        if (atom.tab()) lastTab = i;
        if (previous != null) {
            float gap = between(style, previous, atom);
            measured += gap;
            if (i > firstWord || atom.tab()) {
                float room = compression.append(previous, atom, gap, atom == paragraphEnd);
                if (!distribute && lastIndex >= firstWord && i < measuredEnd) {
                    collect(lastIndex, previous, atom, opportunities != null && opportunities.get(lastIndex));
                }
                if (room > 0) {
                    if (capacity == null) capacity = new float[measuredEnd];
                    capacity[lastIndex] = room;
                }
            }
        }
        lastIndex = i;
        penultimate = previous;
        previous = atom;
        if (justify && !distribute && i >= firstWord && i + 1 < measuredEnd && expandableAfter(style, row, i)) {
            allowGap(i, atom);
        }
    }

    private void collect(int index, Atom left, Atom right, boolean allowed) {
        if (stretch == null || !stretch.append(left, right, allowed)) return;
        if (cellGaps == null) cellGaps = new BitSet(measuredEnd);
        cellGaps.set(index);
    }

    private void allowGap(int i, Atom atom) {
        if (opportunities == null) opportunities = new BitSet(measuredEnd);
        opportunities.set(i);
        if (!atom.wordSpace()) return;
        wordSpaces += atom.width();
        if (atom.item() instanceof Text t && t.halfSpaces()) {
            balancedSpace = true;
            if (distribute) spaceWidthDelta += t.style().advance(atom.glyph().em()) - atom.width();
        }
    }

    // 分散对齐拉开相邻视觉字簇，书签仍跟随原文，但既不占用也不截断字距。
    // 缩进、制表位和裁尾的范围由逻辑行决定，基字与附标间仍受同一伸缩规则约束。
    private void distributedGaps(PdfText.VisualOrder order) {
        var visual = order.row();
        int left = -1;
        for (int i = 0; i < visual.size(); i++) {
            var atom = visual.get(i);
            if (atom.spacingTransparent()) continue;
            int source = order.logical(i);
            if (source < firstWord || source >= measuredEnd) {
                left = -1;
                continue;
            }
            if (left >= 0) {
                var previous = visual.get(left);
                boolean allowed = expandable(style, previous, atom, true);
                if (allowed) allowGap(left, previous);
                collect(left, previous, atom, allowed);
            }
            left = i;
        }
    }

    private record Fit(LineCompression.Adjustment applied, boolean includeLast, float overhang) {}

    private Fit fit(float room) {
        boolean includeLast = false;
        float overhang = 0;
        float excess = LineFit.naturalExcess(measured, room);
        var applied = LineCompression.Adjustment.NONE;
        if (excess > 0 && previous != null) {
            var last = previous;
            var punctuation = style.punctuation();
            var margin = lineEnd(punctuation, penultimate, last, following, compression.total());
            float blank = margin.placedBlank();
            if (margin.hangs()) {
                // 悬挂的宽度不参与两端对齐的余量分配。
                float hang = margin.hangingWidth(excess, compression.available(), last.width());
                overhang = Math.max(0, hang - blank);
                // 不压缩时，段尾全角标点若整字悬挂，正文仍排至右边界。手动换行由换行符自己的设置决定。
                boolean extendLast = lastLine && !justify && !alignedTab && !rtl && !punctuation.compress()
                        && last == paragraphEnd && last.fullWidth() && hang > excess
                        && (horizontal.equals("both") || !punctuation.modern() && horizontal.equals("left"));
                // 旧版简中左对齐的全角行悬挂半格后按字数分配余量，行末标点本身也占一份。
                includeLast = hang == blank && hang > excess && !punctuation.modern() && horizontal.equals("left")
                        && !rtl && firstWord == 0 && markerEnd == 0
                        && language(punctuation, last) == PunctuationPairs.SIMPLIFIED
                        && row.stream().allMatch(a -> a.eastAsianBreak() && a.fullWidth() && !a.space() && !a.koreanWord());
                if (extendLast || includeLast) {
                    opportunities = new BitSet(measuredEnd);
                    for (int i = Math.max(firstWord, markerEnd); i + 1 < measuredEnd; i++) {
                        if (expandableAfter(style, row, i)) opportunities.set(i);
                    }
                }
                measured -= hang;
                excess -= hang;
            } else {
                // 禁止悬挂时（包括表格），只借用末尾的空白，不把文字向右拉伸。
                excess -= blank;
                excess -= compression.endPadding(last);
            }
            applied = compression.distribute(excess);
            measured = compression.width(measured, applied);
        }
        return new Fit(applied, includeLast, overhang);
    }

    private record Expansion(float spaces, float automatic) {}

    private Expansion expand(float room, float initialScale, boolean byCell) {
        float autoGaps = compression.automatic(), autoScale = initialScale;
        float stretchWords = 0;
        boolean stretchDistributed = distribute && !thai && !rtl && (hasAsian || !style.punctuation().distributeByWord());
        if (!alignedTab && (stretchLine && style.punctuation().squeezeStops() || stretchDistributed)
                && room > measured && autoScale == 1) {
            // 先拉开半角空格（最多增加一半），再放宽中西文间距，余量用于普通字间距。
            // 日文行即使没有中西文自动间距，也会优先拉开词间空格。
            // 遇到为全角对齐而固定的半角空格，保留普通字间均分。
            boolean stretchSpaces = byCell || stretchDistributed && (!balancedSpace || !hasAsian)
                    || hasAsian && !balancedSpace && style.punctuation().language() == PunctuationPairs.JAPANESE;
            if (style.punctuation().modern() && wordSpaces > 0 && lastTab < firstWord
                    && (autoGaps > 0 || stretchSpaces)) {
                // 西文分散对齐按平衡后的空格断行，但可拉伸的上限仍从原字宽计算。
                float limit = .5f;
                if (distribute && !hasAsian && balancedSpace) {
                    limit = Math.max(0, limit + 1.5f * spaceWidthDelta / wordSpaces);
                }
                stretchWords = Math.min(limit, (room - measured) / wordSpaces);
                measured += stretchWords * wordSpaces;
            }
            if (autoGaps > 0) {
                float grow = Math.min(room - measured, autoGaps);
                autoScale += grow / autoGaps;
                measured += grow;
            }
        }
        return new Expansion(stretchWords, autoScale);
    }

    private List<Atom> lengthen(List<Atom> logical, float room, int gaps) throws IOException {
        var lengthened = logical;
        // 断点确定后才分配余宽。保留试排字簇，扣除实际延长量后再分配词间空格。
        if (stretchLine && gaps > 0 && room > measured && lastTab < 0) {
            var sites = kashidaSites(style, horizontal, logical, markerEnd, measuredEnd);
            if (!sites.isEmpty()) {
                lengthened = new ArrayList<>(logical);
                float share = (room - measured) / sites.size();
                for (int i : sites) {
                    var original = logical.get(i);
                    var extended = original.lengthen(share);
                    lengthened.set(i, extended);
                    measured += extended.width() - original.width();
                }
            }
        }
        return lengthened;
    }

    Result finish(PdfFonts fonts, float left, float width) throws IOException {
        float room = width - style.right() - left;
        // 分散对齐先选视觉边界。普通两端对齐保留逻辑字簇的空格和连写延展，定稿后才重排。
        var fit = fit(room);
        var logical = !rtl && lastTab >= markerEnd ? LineTabs.fitOverhang(row, lastTab, fit.overhang()) : row;
        PdfText.VisualOrder order = null;
        if (distribute) {
            order = fonts.text.visual(logical, markerEnd, rtl, p.marker());
            if (justify) distributedGaps(order);
        }
        var applied = fit.applied();
        int gaps = fit.includeLast() ? measuredEnd : opportunities == null ? 0 : opportunities.cardinality();
        boolean byCell = stretch != null && lastTab < firstWord && room > measured
                && stretch.weighted(hasAsian, compression.automatic());
        if (byCell) wordSpaces = stretch.wordWidth();
        var expansion = expand(room, applied.autoScale(), byCell);
        if (!distribute) {
            logical = lengthen(logical, room, gaps);
            order = fonts.text.visual(logical, markerEnd, rtl, p.marker());
        }
        float spare = Math.max(0, room - measured);
        float edge = measured > room && following != null && !following.hardBreak()
                ? boundaryGap(style, previous, following, gaps) : 0;
        // 旧版只有定宽组时也给末组留出一份间隔，新版整行居中。
        if (onlyFixed && gaps > 0 && !style.punctuation().modern()) gaps++;
        float advance = gaps == 0 ? 0 : Math.max(-edge, room - measured) / gaps;
        float wordAdvance = advance;
        if (byCell) {
            var spacing = stretch.distribute(spare, expansion.spaces() * wordSpaces);
            advance = spacing.ordinary();
            wordAdvance = spacing.space();
            if (cellGaps != null) opportunities.or(cellGaps);
        }
        // 超宽内容从段落起点向行尾伸出。双向段落的起点在右，余量为负时仍要保留右边界。
        float x = (rtl ? style.right() + Math.min(0, room - measured) : left) + switch (horizontal) {
            case "center" -> spare / 2;
            // 纯文字无可伸缩点时按单词居中，含图片或其他行内对象的段落不套用这条规则。
            case "distribute" -> gaps == 0 && !rtl && markerEnd == 0
                    && (plainText && inkEnd(logical, 0, measuredEnd, true) > 0
                    || onlyFixed && style.punctuation().modern()) ? spare / 2 : 0;
            case "right", "end" -> rtl ? 0 : spare;
            default -> rtl && gaps == 0 ? spare : 0;
        };
        var row = order.row();
        int trailing = trailingBoundary(row, markerEnd, rtl);
        if (rtl && trailing > 0 && trailing < row.size() - markerEnd && !style.punctuation().wrapSpaces()) {
            // 双向重排将同向尾空格置于视觉行首。按可见正文对齐，保留反向串的空格。
            float tail = sum(row.subList(0, trailing));
            if (horizontal.equals("right") || horizontal.equals("end")) x -= tail;
            else if (horizontal.equals("center")) x -= tail / 2;
        }
        float[] thaiGaps = thai && opportunities != null && room > measured
                ? WordSpacing.thaiExpansion(style, row, opportunities, room - measured, fonts::spacingGlyphs) : null;
        float[] extra = opportunities == null ? null : new float[row.size()];
        float[] reductions = capacity == null || applied.space() == 0 && applied.punctuation() == 0
                ? null : new float[row.size()];
        float[] before = null;
        int previousIndex = -1;
        int fixedThrough = Math.max(firstWord, lastTab);
        for (int i = 0; i < row.size(); i++) {
            var atom = row.get(i);
            if (atom.spacingTransparent()) continue;
            int source = order.logical(i);
            // 分散对齐拉开视觉边界。普通两端对齐的伸缩量随字素一起移动。
            int site = distribute ? i : source;
            if (extra != null && opportunities.get(site)) {
                extra[i] = thaiGaps != null ? thaiGaps[i]
                        : atom.wordSpace() && !(byCell && cellGaps != null && cellGaps.get(site))
                        ? wordAdvance + expansion.spaces() * atom.width() : advance;
            }
            if (reductions != null && source >= fixedThrough && source < measuredEnd && capacity[source] > 0)
                reductions[i] = applied.reduction(logical.get(source), capacity[source]);
            if (previousIndex >= 0) {
                float scale = i > fixedThrough ? expansion.automatic() : 1;
                float gap = between(style, row.get(previousIndex), atom) * scale + atom.kern();
                if (reductions != null) gap -= reductions[previousIndex];
                if (gap != 0) {
                    if (before == null) before = new float[row.size()];
                    before[i] = gap;
                }
            }
            previousIndex = i;
        }
        float frameTail = onlyFixed && !style.punctuation().modern() ? advance : 0;
        return new Result(order, x, spare, measuredEnd, trailing, distribute, frameTail, before, extra, reductions);
    }
}

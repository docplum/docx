package org.docplum.docx.internal.typography.breaking;

import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.Punctuation;
import org.docplum.docx.internal.typography.breaking.WordSpacing.Measured;
import org.docplum.docx.internal.typography.eastasia.PunctuationPairs;

import java.util.BitSet;

import static org.docplum.docx.internal.typography.breaking.LineBreakRules.*;
import static org.docplum.docx.internal.typography.breaking.LineExpansion.SPACE_WEIGHT;
import static org.docplum.docx.internal.typography.breaking.WordSpacing.*;

/**
 * 单个可写区内的断点选择。自然断点记录当时可用的字距，词内断点单独记录连字符的占宽。
 * 只在本行放不下时比较两者。实际接纳的文字可因连字符或裁尾不同，定稿用 LineCompression 重放。
 */
public final class LineFit {
    private static final float EPSILON = .0001f;
    private static final float HYPHEN_STRETCH = .49f;
    private final LineTail tail;
    private final ParagraphStyle style;
    private final LineCompression compression;
    private final boolean wrapSpaces;
    private boolean compressedTail, overflow;
    private int naturalEnd, alignedEnd, carriedSpace = -1;
    private int index = -1, cut = -1;
    private float cutWidth;
    private int count;
    private float spaceTail, wideTail;
    private final LastBreak prior = new LastBreak();
    private final LineExpansion stretch;
    private int stretches;
    private boolean fillRun;
    private boolean mixed, afterPeriods;

    public LineFit(LineTail tail) {
        this.tail = tail;
        style = tail.style;
        wrapSpaces = tail.wrap;
        compression = new LineCompression(style);
        stretch = new LineExpansion(style);
    }

    public boolean wrapsSpaces() { return wrapSpaces; }
    public boolean trimsSpaces() { return tail.trim; }
    public int visibleEnd(int start, int end, boolean wrapped) {
        return tail.visibleEnd(start, end, wrapped, compressedTail, alignedEnd);
    }

    // 断行与定稿按同一自然进宽判断是否需要借位。裁尾、连字符和域可能改变定稿时的宽度。
    public static float naturalExcess(float width, float available) {
        float excess = width - available;
        return excess > EPSILON ? excess : 0;
    }

    // 首个字位须保证进展。比较完候选区间才计入字数及尾空格，不能污染已记录的断点。
    public boolean accept(int start, int through, Measured atom, Measured previous,
                          float used, float next, float available) {
        float excess = naturalExcess(next, available);
        // 绝对制表位可恰好停在行首。已排入的站点允许后续内容换行，
        // 但零宽锚点或断字提示不能单独占一行。
        boolean positionedTab = previous != null && previous.tab()
                && previous.item() instanceof Text text && text.position() != null;
        if ((used > 0 || positionedTab) && excess > 0) {
            boolean blank = atom.lineSpace() && !wrapSpaces;
            // 可见尾串整体能放下才按定稿的容量接纳。否则仍按自然宽度截尾，
            // 不把较早空格能压缩的结果留给更长的尾串。可裁的顺向空格不改变该边界。
            if (blank && tail.alignedSpace(atom))
                alignedEnd = excess <= compression.available() + EPSILON ? through : naturalEnd;
            if (blank && tail.movesWord(through, alignedEnd, Math.max(index, cut))) {
                overflow = true;
                return false;
            }
            if (blank ? tail.breaksBefore(start, previous, used, available + EPSILON, count == 1)
                    : excess > allowance(atom, previous, following(tail.atoms, through),
                            available, next, cut > index) + EPSILON) {
                // 空白前断行时保留已选断点，不能把刚好容纳的前一词退回下一行。
                if (blank) {
                    index = start;
                    carriedSpace = index;
                }
                overflow = true;
                return false;
            }
        }
        if (excess == 0) naturalEnd = alignedEnd = through;
        compressedTail = wrapSpaces && excess > 0 && compression.fitsAsWideText(atom);
        count++;
        spaceTail = atom.wordSpace() ? spaceTail + atom.width() : 0;
        wideTail = atom.code() == 0x3000 || atom.wordSpace() && chineseSpace(style)
                ? wideTail + atom.width() : 0;
        return true;
    }

    // 已选中的空白前断点由本次试排保留，续行不能再按普通尾空格舍弃。
    public int resume(int end, boolean wrapped) {
        return end == carriedSpace ? end : tail.resume(end, wrapped);
    }

    public boolean tryHyphen(float available, float zone) {
        float room = prior.trailingRoom(available);
        if (zone != 0 && room <= zone) return false;
        if (!style.punctuation().modern() || !style.align().equals("both")) return true;
        // 现代两端对齐的同文异宽试排：词间空格拉伸约 49% 即可填满时优先保留整词。
        // 压缩容量按空格原宽的四分之一累计。这里只有断词选择，不改变实际字距。
        return room > HYPHEN_STRETCH * (4 * compression.wordSpaceShrink(prior.trailing));
    }

    public boolean offerHyphen(int afterInk, Measured previous, Measured dash, float next,
                               float used, float available, BitSet cuts) {
        float width = used + hyphenAdvance(style, dash.width(), next);
        if (width > available + EPSILON) {
            // 新版两端对齐允许收紧词间空格。只与同一个词内的前一处断点比较代价。
            if (!style.punctuation().modern() || !style.align().equals("both")) return false;
            boolean adjacent = cut > 0 && previous.item() instanceof Text t
                    && t.style().fonts().hyphenator() == HyphenationRules.DE && cuts.get(cut - 1);
            if (cut > index && !adjacent && 2 * (width - available) > available - cutWidth + EPSILON)
                return false;
            if (width > available + allowance(dash, previous, null, available, width, false) + EPSILON) return false;
        }
        cutWidth = width;
        cut = afterInk;
        return true;
    }

    public boolean hyphenAt(int end) { return end == cut; }
    private int chosen() { return overflow ? Math.max(index, cut) : index; }
    public boolean breakAt(int end) { return end == chosen(); }
    public boolean hasBreak() { return chosen() >= 0; }

    // 点串连同尾词整体都放不下，行内又没有断点时，按自然宽度拆分。
    public int fallback(int start, int afterInk) {
        int end = chosen();
        if (end > start) return end;
        return !style.punctuation().modern() && compression.marks() > 0 && naturalEnd > start
                ? naturalEnd : afterInk;
    }

    // 备选断点的度量必须来自同一位置。只在 offer 真正通过时一起更新，
    // 试排词内的连字符或下一个字不能回写。每行复用同一份记录，按字换行也无须逐字分配。
    private final class LastBreak {
        Measured mark;
        float width, gap, automatic, trailing, wordWidth, interwordWidth;
        int characters, expansion, spaces, ordinary;
        boolean byCell;

        void save(Measured last, float advance, float wordGap) {
            mark = last;
            width = advance;
            gap = wordGap;
            automatic = compression.automatic();
            trailing = spaceTail;
            characters = count;
            expansion = stretches;
            spaces = stretch.spaces();
            ordinary = stretch.ordinary();
            wordWidth = stretch.wordWidth();
            interwordWidth = stretch.interwordWidth();
            byCell = stretch.weighted(mixed || last.eastAsianBreak(), automatic)
                    || fillRun && style.punctuation().modern() && style.punctuation().balanceSpaces() && chineseSpace(style);
        }

        float trailingRoom(float available) {
            if (mark == null || !mark.space()) return available - width;
            return available - width + (mark.wordSpace() ? trailing : mark.width());
        }

        // 两端对齐的空格按实际进宽伸缩。比较两个断点时，压缩和拉伸必须用同一字位换算，
        // 否则字号或字距改变了进宽，只有压缩一侧的代价会随之改变。
        float opportunities(float em, boolean blankCell, boolean weighted) {
            if (blankCell || byCell) {
                // 按字位排入的空格保留自身进宽。普通混排只为有后文的词间距计入额外拉伸权重。
                float spacing = blankCell || weighted ? wordWidth : interwordWidth;
                float cells = ordinary + (em > 0 ? spacing / (em / 2) * SPACE_WEIGHT : 0);
                return blankCell ? cells : Math.max(expansion, cells);
            }
            if (weighted || spaces == 0) return expansion + spaces * (SPACE_WEIGHT - 1);
            return characters - 1;
        }

        float limitHalfCell(float half) {
            if (mark == null || mark.space() || !(mark.item() instanceof Text) || mark.width() <= 0) return half;
            return Math.min(half, (mark.width() + gap) / 2);
        }
    }

    public void offer(int index, Measured last, Measured next, float used, float dash, float gap, float available) {
        if (last.code() != '．' && !last.wordSpace()) afterPeriods = false;
        // 显式可选连字符只在实际断行时占宽。已挤入的正文在这里仍可压缩，
        // 但连字符本身要完整放下，不能沿用上一个标点的行尾悬挂。
        if ((dash != 0 || afterPeriods) && used + dash > available + EPSILON) {
            if (dash == 0 || !style.punctuation().modern() || !style.align().equals("both")
                    || used + dash > available + compression.available() + EPSILON) return;
        }
        // 断点前的可裁空白不会参与上一行的拉伸，比较两种排法时扣掉相同宽度。
        float tail = trimsSpaces() && style.punctuation().modern()
                && (last.code() == 0x3000 || last.wordSpace() && next.eastAsianBreak() && chineseSpace(style))
                ? wideTail : 0;
        this.index = index;
        // 仅在整串空格之后确有断点时计为填写区。禁排行首的标点不能让前面一串空格变成填写区。
        if (last.wordSpace() && !next.wordSpace() && spaceTail > last.width()) fillRun = true;
        prior.save(last, used + dash - tail, gap);
    }

    public void append(Measured left, Measured right, float gap) {
        float amount = compression.append(left, right, gap, false);
        if (right.tab()) {
            stretches = 0;
            stretch.reset();
            fillRun = false;
            mixed = afterPeriods = false;
            return;
        }
        boolean thai = style.align().equals("thaiDistribute");
        boolean gapAllowed = expandable(style, left, right, thai);
        stretch.append(left, right, LineExpansion.distributed(style) ? expandable(style, left, right, true) : gapAllowed);
        // 泰语分散对齐比较原文字数，绘制仍在完整字簇之间拉伸。
        if (gapAllowed) stretches += thai ? left.scalarCount() : 1;
        if (left.code() == '．' && right.code() == '．' && amount > 0) {
            var p = style.punctuation();
            afterPeriods = !p.modern() && p.kinsoku() && !p.breakWords() && cannotStart(p, left);
        } else if (right.space() && left.code() != '．' && !left.space()) {
            afterPeriods = false;
        }
        mixed |= left.eastAsianBreak();
    }

    private float allowance(Measured last, Measured adjacent, Measured following,
                            float available, float used, boolean wordHasHyphen) {
        return new Overflow(last, adjacent, following, available, used).allowance(wordHasHyphen);
    }

    /** 一次越界比较。前一断点提供可拉伸的空间，当前候选提供可压缩的空间。
     * 两者只能比较代价，悬挂量和绘制时的实际压缩量仍由行尾与字距度量决定。 */
    private final class Overflow {
        private final Measured last, adjacent, following;
        private final Punctuation p = style.punctuation();
        private final float shrinkable = compression.total(), autoGaps = compression.automatic(), marks = compression.marks();
        private final float available, used, edge, capacity;
        private final boolean adjust, wideSpace, japanese, hanging;
        private final LineEnd end;

        Overflow(Measured last, Measured adjacent, Measured following, float available, float used) {
            this.last = last;
            this.adjacent = adjacent;
            this.following = following;
            this.available = available;
            this.used = used;
            edge = boundaryGap(style, last, following, stretches);
            capacity = compression.allowance(prior.mark, prior.trailing) + edge;
            // 西文段落只有实际生成过中西文间距，才采用混排的压缩预算。
            adjust = adjustAutoGaps(style) && (p.squeezeStops() || autoGaps > 0);
            wideSpace = last.space() && compression.fitsAsWideText(last);
            japanese = p.modern() && p.language() == PunctuationPairs.JAPANESE;
            end = lineEnd(p, adjacent, last, following, shrinkable);
            hanging = end.fullHang();
        }

        float allowance(boolean wordHasHyphen) {
            float spare = available - prior.width;
            // 允许西文词中断行时，前一字符也是断点，空格可以留在行尾。候选行末的空格
            // 只能参与本次压缩，不能拉宽上一个断点。比较两侧代价后仍以空格实际余量为限。
            if (p.modern() && p.wrapSpaces() && !style.rtl() && wordAlignment(style)
                    && !mixed && marks == 0 && shrinkable > 0 && prior.mark != null && prior.mark == adjacent
                    && !last.eastAsianBreak() && last.item() instanceof Text t && !t.halfSpaces()
                    && (prior.mark.wordSpace() || Character.isLetterOrDigit(prior.mark.code()))
                    && (last.wordSpace() || Character.isLetterOrDigit(last.code()))) {
                float before = shrinkable - compressible(style, prior.mark, last, false);
                float after = shrinkable + (last.wordSpace() ? last.width() / 4 : 0);
                return before <= 0 ? after : Math.min(after, Math.max(0, spare) * after / (2 * before));
            }
            if (!p.modern() && wideSpace) return Math.min(marks, legacyBlankLimit(adjacent, last));
            if (last.space() && !wideSpace) return chineseBlank(style, last) ? marks : 0;
            boolean byCharacter = last.eastAsianBreak() || wideSpace;
            // 连写标点在前一个断点已用完余量时，第二个字仍可使用字偶距释放的空间。
            if (p.modern() && !p.kinsoku() && last.kern() < 0 && prior.mark == adjacent && eastSlot(last)
                    && shrinkable == 0 && end.markMayHang() && spare >= last.kern() - EPSILON)
                return last.width();
            if (prior.mark == null && following != null && p.kinsoku() && cannotEnd(p, last)
                    && cannotStart(p, last)) return capacity;
            if (end.suffixMayHang() && (following == null || following.space() || following.tab()
                    || following.eastAsianBreak() || following.hardBreak()))
                return capacity + last.width();
            // 连续半角空格后接东亚文字时，按回退后真正保留的空格比较断行代价。
            // 已平衡到半格的填写区仍按字位计算。
            boolean trimEast = last.eastAsianBreak() && style.align().equals("both") && !p.balanceSpaces()
                    && trimsSpaces() && adjacent != null && prior.mark == adjacent && adjacent.wordSpace()
                    && prior.trailing > adjacent.width();
            // 韩文按词断行时，空格后的整词也可以借用词间空白。按音节断行仍按字位计算。
            boolean koreanWords = p.language() == PunctuationPairs.KOREAN && !p.breakWords();
            if (p.modern() && wordAlignment(style) && shrinkable > 0
                    && (!byCharacter || koreanWords || trimEast)
                    && prior.mark != null && (prior.mark.wordSpace() || prior.mark.code() == '-')
                    && (last.item() instanceof Text || prior.mark == adjacent && pictureAfterSpace(style, prior.mark, last))) {
                return wordCost(koreanWords, wordHasHyphen);
            }
            // 旧版左对齐日文，后接可悬挂标点的数字也能借用本行句读的空白。
            if (!p.modern() && p.language() == PunctuationPairs.JAPANESE && p.hang() && !adjust && capacity > 0
                    && Character.isDigit(last.code()) && following != null && language(p, following).overflow(following.code()))
                return capacity;
            boolean suffix = westernSuffix(p, adjacent, last);
            if (!hanging && suffix && !p.chinese() && !p.modern()) return marks + end.fitBlank();
            boolean latin = adjust && !last.eastAsianBreak() && (westernWord(p, adjacent, last, following, marks > 0)
                    || japanese && !p.kinsoku() && cannotStart(p, last));
            // 手打的全角点串可连同后面的一个词一起压紧。句号和顿号仍可在标点后折行。
            if (afterPeriods) return capacity;
            if (latin && !hanging && !p.chinese() && p.modern()) {
                var lang = language(p, last);
                // 日文两端对齐要比较拉宽上一断点与挤入整个西文词的代价。
                // 行内已有中西文自动间距时，标点可压缩的余量也要参与比较。
                boolean mixedWord = lang == PunctuationPairs.JAPANESE && prior.mark != null
                        && (prior.mark.eastAsianBreak() && (prior.spaces > 0 || marks > 0)
                        || marks > 0 && mixed && p.breakWords());
                if (!mixedWord && lang != PunctuationPairs.SIMPLIFIED
                        && lang != PunctuationPairs.TRADITIONAL) return capacity;
            }
            // 旧版日文行中不借居中标点两侧的空白，段尾可以。繁中保留原来的段尾限制。
            if (!p.modern() && p.compress() && p.language().centered(last.code()) && last.fullWidth()
                    && (p.language() == PunctuationPairs.JAPANESE ? following != null : following == null))
                return Math.max(0, shrinkable - (adjacent != null && adjacent.eastAsianBreak() ? last.size() / 4 : 0));
            float blank = end.fitBlank();
            float tail = hanging ? last.width() : blank;
            if (hanging && !p.kinsoku() && japanese && adjacent != null && prior.mark == adjacent
                    && !adjacent.eastAsianBreak() && adjacent.wideSymbol())
                return capacity + tail;
            if (hanging && !p.modern() && !p.kinsoku()
                    && (adjacent != null && adjacent.eastAsianBreak() || !closingQuote(last) && last.code() != '·')) return tail;
            if (p.squeezeStops() && !p.modern() && p.compress()) {
                return legacyCost(latin, tail, blank);
            }
            boolean english = englishLimits(p, last) && (last.eastAsianBreak() || englishSuffix(p, adjacent, last));
            boolean numericSuffix = japanese && p.kinsoku() && adjacent != null && Character.isDigit(adjacent.code())
                    && last.code() < 128 && cannotStart(p, last);
            if (!hanging && !byCharacter && !latin && !suffix && !english && last.code() != '·'
                    && !numericSuffix) return 0;
            if (english && !p.modern()) return Math.max(tail, Math.min(shrinkable, last.size() / 2));
            return stretchCost(english, tail, blank);
        }

        private float wordCost(boolean koreanWords, boolean wordHasHyphen) {
            // 行内图片前同样可压缩已有的词间空白，不缩放图本身。
            // 末词已经通过逐字宽度检查。韩文段尾允许悬挂的标点另占自身宽度，与绘制时的扣减一致。
            if (koreanWords && language(p, last) == PunctuationPairs.KOREAN
                    && end.markMayHang()) return capacity + last.width();
            // 断在空格时排除行尾空白。连字符仍占据行宽，此前的词间空格仍能压缩。
            // 这些比率取自同一段文字改变行宽时的 Word 试排，最终不能突破可压缩的实测宽度。
            // 句点后的连续空格即使分属不同文本段，也全部落在上一行的可裁区域。
            float spaces = compression.wordSpaceShrink(prior.trailing);
            float room = Math.max(0, available - prior.width + prior.trailing);
            if (style.align().equals("thaiDistribute") && prior.mark.wordSpace()) {
                // 扣掉断点前最后一个字到尾空格的边界，避免把行尾当作可拉伸的字间距。
                int between = Math.max(0, prior.expansion - prior.spaces - 1);
                float stretch = 2 * Math.max(0, spaces) + between * prior.mark.width() / 2;
                return stretch > 0 ? Math.min(capacity, room * capacity / stretch) : capacity;
            }
            if (marks > 0 && p.squeezeStops()) {
                float stretch = 2 * Math.max(0, spaces) + prior.expansion * last.size() / 72 + prior.automatic;
                if (stretch > 0) return Math.min(capacity, room * capacity / stretch);
            }
            if (p.squeezeStops() && mixed && spaces > 0) {
                return Math.min(capacity, room * shrinkable / (2 * spaces + last.size() / 4));
            }
            // 同一词已有可用的自动断点时，收紧空格以接纳整词的幅度是拉伸幅度的一半。
            // 断点被后继词界取代或未获接纳时，保留普通整词的压缩容量。
            float limit = capacity;
            if (wordHasHyphen && style.align().equals("both") && !mixed && marks == 0 && autoGaps == 0)
                limit = Math.min(capacity, 2 * HYPHEN_STRETCH * shrinkable);
            if (spaces <= 0) return limit;
            return Math.min(limit, Math.max(room - 2 * spaces, room * shrinkable / (2 * spaces)));
        }

        private float legacyCost(boolean latin, float tail, float blank) {
            float em = last.size();
            // 禁则标点与前一个字一起排。否则一次至多挤进半个汉字，连续数字按整词比较。
            if (p.kinsoku() && !latin && cannotStart(p, last)) return capacity + tail;
            if (!p.kinsoku() && (last.code() == '·' || closingQuote(last)) && last.fullWidth())
                return capacity + tail;
            if (!last.eastAsianBreak() && !latin) {
                boolean mark = closingQuote(last) || last.code() == '·' || last.code() < 128 && cannotStart(p, last)
                        || p.language() == PunctuationPairs.JAPANESE && last.wideSymbol();
                return mark ? Math.min(capacity, em / 2) + tail : 0;
            }
            if (afterChineseBlank(style, adjacent, last)) return capacity + tail;
            // 全角填写位后可借用本行标点已有的空白，至多一格。普通空格须另判是否按字位排版。
            if (adjacent != null && adjacent.code() == 0x3000) return Math.min(marks, em) + tail;
            if (adjacent != null && adjacent.wordSpace() && compression.fitsAsWideText(adjacent))
                return Math.min(marks, adjacent.width() / 2) + tail;
            if (p.kinsoku() && adjacent != null && cannotEnd(p, adjacent)) return capacity + tail;
            float word = used - prior.width - prior.gap;
            // 按字符断词和“数字＋年月日”的断点都可能落在半角字后。
            // 旧版按断点前字宽和中西文间距的一半借位，全角字位含显式字距。
            float half = last.eastAsianBreak() ? breakHalfCell(last, language(p, last), em / 2) : em / 2;
            half = prior.limitHalfCell(half);
            float limit = latin ? Math.max(half, word - em / 2) : half;
            return Math.min(limit, capacity) + (p.kinsoku() ? tail : blank);
        }

        private float stretchCost(boolean english, float tail, float blank) {
            boolean blankCell = wideSpace && last.wordSpace();
            // 断点的补量只来自它自身，不能借用当前候选空格的补量。
            float spare = available - prior.width;
            if (blankCell && prior.mark != null) spare += balancePadding(prior.mark);
            float em = last.size();
            // 现代模式按实际字位比较普通字距与标点空白，两者须包含同一份字距。
            if (p.modern() && last.eastAsianBreak()) em = last.cellAdvance();
            float opportunities = prior.opportunities(em, blankCell, autoGaps > 0 || wideSpace && p.balanceSpaces());
            if ((p.squeezeStops() || adjust || english || hanging) && p.modern() && (capacity > 0 || hanging)
                    && opportunities > 0 && em > 0) {
                // 由 Word 同文异宽的对照页估算压缩与拉伸的相对权重。半角空白约 32，
                // 悬挂标点约 64，四分之一字的中西文间距拉宽约 16、压缩约 8。
                float spaces = shrinkable / (em / 2) + (blank > 0 && !hanging ? 1 : 0);
                float count = adjust ? (autoGaps + edge * 2) / (em / 4) : 0;
                // 断点之后才产生的中西文间距在回退时不存在，不能算入上一行可拉伸的宽度。
                float stretch = adjust && (!japanese || prior.spaces == 0)
                        ? prior.automatic / (em / 4) : count;
                // 有可挤压的间隙时，东亚标点按一字计算，西文标点仍按实际字宽。
                float hangWeight = hanging ? 64 * (capacity > 0 && last.eastAsianBreak() ? 1 : tail / em) : 0;
                // 后接已收紧的左括号，回退时还可以伸展两者之间的间隔。
                if (hanging && end.pairedOpening())
                    opportunities++;
                float budget = Math.max(0, spare) * (spaces * 32 + count * 8 + hangWeight)
                        / (opportunities + stretch * SPACE_WEIGHT);
                // 代价相同则保留前一个断点，采用与本行越界判定相同的浮点容差。
                if (blankCell && available + budget <= used + EPSILON) return 0;
                return Math.min(budget, capacity + tail);
            }
            return hanging ? tail + Math.min(shrinkable, em / 2)
                    : blank + Math.min(shrinkable, blank > 0 ? em : em / 2);
        }
    }
}

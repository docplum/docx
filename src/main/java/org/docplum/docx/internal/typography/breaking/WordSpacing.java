package org.docplum.docx.internal.typography.breaking;

import org.docplum.docx.internal.model.EastAsianText;
import org.docplum.docx.internal.model.Equation;
import org.docplum.docx.internal.model.FormControl;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.CheckBox;
import org.docplum.docx.internal.model.Model.Border;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.LineLimits;
import org.docplum.docx.internal.model.text.ParagraphStyle.Punctuation;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.typography.eastasia.EastAsianCharacters;
import org.docplum.docx.internal.typography.eastasia.PunctuationPairs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

import static org.docplum.docx.internal.typography.breaking.LineBreakRules.cannotStart;
import static org.docplum.docx.internal.typography.breaking.LineBreakRules.closingQuote;
import static org.docplum.docx.internal.typography.breaking.LineBreakRules.eastSlot;
import static org.docplum.docx.internal.typography.breaking.LineBreakRules.language;

/** 用实测字宽、段落对齐和语言确定自动间距、可压缩量和悬挂标点。 */
public final class WordSpacing {
    private WordSpacing() {}

    private static final String OPEN = LineLimits.OPEN;
    private static final String RIGHT_BRACKETS = PunctuationPairs.FULL_WIDTH_CLOSERS + "”’";

    public interface Face {
        float em();
        float averageWidth();
        boolean eastAsian();
        boolean nativeFace();
    }

    public interface Measured extends LineBreakRules.Unit {
        Face glyph();
        @Override Measured leading();
        @Override Measured trailing();
        default int scalarCount() { return 1; }
        float width();
        float height();
        default boolean hardBreak() { return item().advance() != null; }
        default boolean ignorableSpace() {
            return space() && item() instanceof Text t && !t.style().paintsSpaces();
        }
        default boolean inlinePicture() {
            return item() instanceof DrawingRun run && run.drawing() instanceof Picture pic && pic.anchor() == null;
        }

        // ℃ 可使用西文字体槽，但所选字形仍有完整的东亚字宽。
        default boolean wideSymbol() {
            return fullWidth() && glyph() != null && glyph().eastAsian()
                    && Character.getType(code()) == Character.OTHER_SYMBOL;
        }

        float kern();
        float inset();
        float tail();
        float pitch();
        float size();
        default boolean marginNumber() { return false; }
        // 断行按实际字位比较压缩和拉伸。额外字距只加一次，不算进标点本身的半格留白。
        default float halfCell() {
            float extra = item() instanceof Text t ? t.style().chars().extra() : 0;
            return Math.max(0, size() + extra) / 2;
        }
        default float cellAdvance() { return 2 * halfCell() + explicitSpacing(); }
        float explicitSpacing();
        boolean joinedTo(Measured next);
        default Border frame() { return tab() || zeroWidthBreak() ? Border.NONE : item().runBorder(); }
        // 初测的原始进宽包含字偶距和自动间距，之后由行内策略决定能否压缩。
        default double advance(ParagraphStyle style, Measured previous) {
            return advance(previous, previous == null ? 0 : between(style, previous, this) + kern());
        }

        // 制表组、自然行和断行从不同的横坐标开始累加。中途逐字取整会使贴边的同一组多出一行。
        default double advance(Measured previous, float gap) {
            return (double) width() + frameAdvance(previous) + gap;
        }

        // 相邻相同的字符边框每行只预留一次两侧宽度。换行后新行从空的 previous 重新计算。
        default float frameAdvance(Measured previous) {
            var border = frame();
            return border.edge().width() > 0 && (previous == null || !border.equals(previous.frame()))
                    ? 2 * border.extent() : 0;
        }
    }

    // Word 的泰语负字距不能扣在零进宽的尾附标上。正字距仍按整个字簇加一次。
    public static float clusterTracking(float spacing, String logical) {
        if (spacing >= 0) return spacing;
        int last = logical.codePointBefore(logical.length());
        return Character.getType(last) == Character.NON_SPACING_MARK
                && Character.UnicodeScript.of(last) == Character.UnicodeScript.THAI ? 0 : spacing;
    }

    public static int inkEnd(List<? extends Measured> atoms, int start, int end, boolean includePainted) {
        while (end > start) {
            var tail = atoms.get(end - 1);
            if (!(tail.item() instanceof Bookmark) && !(includePainted ? tail.space() : tail.ignorableSpace())) break;
            end--;
        }
        return end;
    }

    private static boolean opposite(Measured atom, boolean rtl) {
        return atom.item() instanceof Text t && t.style().fonts().rtl() != rtl;
    }

    // 反向串的逻辑尾空格位于串的视觉起点，首词试排与行末取宽共用同一段边界。
    public static int oppositeSpaces(List<? extends Measured> atoms, int i, int end, boolean rtl) {
        while (i < end && atoms.get(i).wordSpace() && opposite(atoms.get(i), rtl)) i++;
        return i;
    }

    /** 每段共享一个尾空格边界。软换行是否裁去空格，与段末保留的反向串分开判定。 */
    public static final class LineTail {
        final ParagraphStyle style;
        final List<? extends Measured> atoms;
        final boolean wrap, trim;
        private final int reverseStart;
        private final boolean reverseTail;

        public LineTail(ParagraphStyle style, boolean inCell, List<? extends Measured> atoms) {
            this.style = style;
            this.atoms = atoms;
            var p = style.punctuation();
            wrap = inCell ? p.wrapCellSpaces() : p.wrapSpaces();
            trim = !wrap && wordAlignment(style);
            reverseTail = p.modern() && !style.rtl();
            // 旧版允许在反向尾空格中间折行。空段、显式装饰和按字位换行各有自己的规则。
            int last = p.modern() || wrap ? atoms.size() : inkEnd(atoms, 0, atoms.size(), false);
            reverseStart = last > 0 && last < atoms.size() && reverseSpace(atoms.get(last)) ? last : atoms.size();
        }

        boolean alignedSpace(Measured space) {
            return reverseTail && opposite(space, false);
        }

        private boolean reverseSpace(Measured a) {
            return a.wordSpace() && opposite(a, style.rtl());
        }

        private boolean carries(int i) {
            return i >= reverseStart && i < atoms.size() && reverseSpace(atoms.get(i));
        }

        // 夹在反向串间的顺向空格只需容纳到新串起点。连续反向空格按各自的实际字宽折行。
        boolean breaksBefore(int i, Measured previous, float used, float available, boolean first) {
            // 旧版首字已超出行宽时，该行只留首字。其后的空白串从下一行开始。
            if (first && used > available && !style.punctuation().modern()
                    && previous != null && previous.item() instanceof Text && !previous.lineSpace()) return true;
            if (!carries(i)) return false;
            boolean newRun = previous != null && previous.wordSpace() && !reverseSpace(previous);
            return !newRun || used > available;
        }

        // 顺排段中，反向串的逻辑尾空格位于词的视觉起点。只计算真正进入对齐范围的部分。
        private boolean exceeds(int ink, int end, int fitted) {
            return end > fitted && trailingBoundary(atoms, ink, end, false) > Math.max(ink, fitted);
        }

        // 段末或显式换行前才结算。单元格可能按词放置空格却提供逐字断点，
        // 落在尾空格中的候选不能当作末词之前的断点。
        boolean movesWord(int through, int fitted, int offered) {
            if (!reverseTail || offered < 0 || offered > fitted) return false;
            int next = through;
            while (next < atoms.size() && atoms.get(next).item() instanceof Bookmark) next++;
            if (next < atoms.size() && !atoms.get(next).hardBreak()) return false;
            int ink = inkEnd(atoms, 0, through, false);
            return offered < ink && exceeds(ink, through, fitted);
        }

        int visibleEnd(int start, int end, boolean wrapped, boolean compressed, int fitted) {
            int ink = inkEnd(atoms, start, end, wrapped && trim);
            // 整行都是填空线时保留可见部分，由绘制端限制在版心内。
            if (wrapped && trim && ink == start && style.punctuation().underlineTrailing())
                ink = inkEnd(atoms, start, end, false);
            // 没有更早断点时只接纳放得下的反向尾格，不裁正文，也不让空格独占续行。
            if (!wrapped && !wrap && reverseTail && ink > start && exceeds(ink, end, fitted))
                end = Math.max(ink, fitted);
            if (wrapped ? wrap : (compressed || style.alignsEndSpaces()) && ink > start) return end;
            if (ink == start || ink == end) return ink;
            // 新版顺排段的反向空格位于反向串内。即使前面还有顺向空格，也需保留至该串末。
            if (!wrapped && reverseTail)
                return trailingBoundary(atoms, ink, end, false);
            if (!wrapped && end <= reverseStart) return ink;
            if (wrapped && end >= reverseStart) {
                // 软折行整行都与段落方向相反时，视觉起点不跟着末尾的填空移动。
                int from = ink;
                while (from > start && opposite(atoms.get(from - 1), style.rtl())) from--;
                if (from == start) return ink;
            }
            return oppositeSpaces(atoms, ink, end, style.rtl());
        }

        public int resume(int end, boolean wrapped) {
            if (!wrapped || wrap) return end;
            while (end < atoms.size() && atoms.get(end).ignorableSpace() && !carries(end)) end++;
            return end;
        }
    }

    // 断行试算和绘制分配按同一相邻边界计数，实际分配时再扣除书签等不可见项。
    // 旧版先排下一个字母再替换为连字符。最窄列和逐行试排须容纳同一段宽度。
    public static float hyphenAdvance(ParagraphStyle style, float dash, float next) {
        return style.punctuation().modern() ? dash : Math.max(dash, next);
    }

    public static boolean fixedText(Measured atom) {
        return atom.item() instanceof EastAsianText group && group.width() > 0;
    }

    @FunctionalInterface
    public interface SpacingGlyphs<T> {
        int count(T atom) throws IOException;
    }

    // 按合法拉伸点分配余量。旧模式按字形进宽，新模式按字形数。遇到组合附标时，
    // 把同簇的余量留到簇尾，保持附标与基字符的相对位置。
    public static <T extends Measured> float[] thaiExpansion(ParagraphStyle style, List<T> row, BitSet sites,
                                                             float extra, SpacingGlyphs<T> glyphs) throws IOException {
        boolean westernByWord = style.punctuation().distributeByWord();
        if (westernByWord) {
            for (var a : row) {
                if (a.code() >= 0x0E00 && a.code() <= 0x0E7F && a.item() instanceof Text t
                        && t.style().fonts().complex().isEmpty()) {
                    westernByWord = false;
                    break;
                }
            }
        }
        float[] result = new float[sites.length()];
        float total = 0;
        for (int i = sites.nextSetBit(0); i >= 0; i = sites.nextSetBit(i + 1)) {
            var a = row.get(i);
            if (westernByWord && !a.wordSpace() && a.item() instanceof Text t
                    && t.style().fonts().complex().isEmpty()) continue;
            result[i] = style.punctuation().modern() ? glyphs.count(a) : a.width();
            total += result[i];
        }
        if (total > 0) {
            float scale = extra / total;
            for (int i = 0; i < result.length; i++) result[i] *= scale;
        }
        return result;
    }

    static boolean pictureAfterSpace(ParagraphStyle style, Measured left, Measured right) {
        return !style.rtl() && left.wordSpace() && right.inlinePicture() && right.width() > 0 && right.height() > 0;
    }

    // 断行后的拉伸机会和断行前能借用的空白分别计算。
    public static boolean expandableAfter(ParagraphStyle style, List<? extends Measured> row, int i) {
        var left = row.get(i);
        if (!(left.item() instanceof Text) || left.spacingTransparent()) return false;
        var right = LineBreakRules.nextMeasured(row, i + 1);
        if (right == null) return false;
        if (!style.rtl() && style.align().equals("both") && left.wordSpace()
                && right.width() > 0 && right.height() > 0
                && (right.inlinePicture() || right.item() instanceof Equation eq && !eq.display() && !eq.legacy()
                    || right.item() instanceof CheckBox
                    || right.item() instanceof FormControl form && form.kind() == FormControl.Kind.CHECK)) return true;
        return expandable(style, left, right, false);
    }

    public static boolean expandable(ParagraphStyle style, Measured a, Measured b, boolean distribute) {
        if (a.tab() || b.tab() || b.attached()) return false;
        if (!(a.item() instanceof Text) || !(b.item() instanceof Text)) {
            // 分散对齐时，定宽文字组与旁文之间也有可拉伸的边界。新版相邻组保持紧贴。
            if (!distribute || !style.align().equals("distribute") || style.rtl()) return false;
            if (fixedText(a) && fixedText(b)) return !style.punctuation().modern();
            if (fixedText(a) && b.item() instanceof Text) {
                return !style.punctuation().distributeByWord() || !b.wordSpace();
            }
            return a.item() instanceof Text && fixedText(b);
        }
        if (distribute) {
            if (style.align().equals("thaiDistribute")) {
                // 泰语分散对齐分配到字间和词间，但不把组合附标从基字上推开。
                return b.code() >= 0 && b.code() != 0x200d && a.code() != 0x200d
                        && Character.getType(b.code()) != Character.NON_SPACING_MARK
                        && Character.getType(b.code()) != Character.COMBINING_SPACING_MARK;
            }
            if (!style.punctuation().distributeByWord() || a.wordSpace()) return true;
            if (b.wordSpace()) return false;
            // 西文词内的全角符号随词一起移动。东亚文字与西文之间仍可增加间距。
            return eastSlot(a) && Character.isLetterOrDigit(a.code())
                    || eastSlot(b) && Character.isLetterOrDigit(b.code());
        }
        if (a.space()) return true;
        // eastAsianBreak() 包括借用禁排规则的西文标点。省略号、弯引号、破折号在西文字体槽内仍然组词。
        if (a.eastAsianBreak() && b.eastAsianBreak()) return (eastSlot(a) || eastSlot(b)) && !a.koreanWord() && !b.koreanWord();
        // 平衡全半角宽度时，数字和全角符号等没有自动间距的混排边界也能均分余量。
        // 实际已有自动间距的地方只伸缩该间距，不能再加一次普通字距。
        var p = style.punctuation();
        if (eastSlot(a) && LineBreakRules.englishSuffix(p, a, b)) return true;
        if (!p.modern() || !p.balanceSpaces() || !p.squeezeStops() || a.eastAsianBreak() == b.eastAsianBreak()) return false;
        var western = a.eastAsianBreak() ? b : a;
        int code = western.code();
        // 两端对齐时西文引号等仍与词内文字组成一组，组与东亚文字之间有字距。
        if (style.align().equals("both") && !a.koreanWord() && !b.koreanWord()
                && LineBreakRules.westernLabel(western)) return between(style, a, b) == 0;
        // 现代日文中，半角符号后的全角字符同样有一个可拉伸的字间距。
        boolean latinEnd = !a.eastAsianBreak() && p.language() == PunctuationPairs.JAPANESE;
        return code > 32 && code < 127 && (Character.isLetterOrDigit(code) || latinEnd)
                && between(style, a, b) == 0;
    }

    public static float between(ParagraphStyle p, Measured a, Measured b) {
        // 页眉页脚（含框文）的自动页码前后均不加中西文间距，正文域读取与邻字相接的实测字形。
        if (a.marginNumber() || b.marginNumber()) return 0;
        a = a.trailing();
        b = b.leading();
        if (a.code() < 0 || b.code() < 0 || a.tab() || b.tab()) return 0;
        if (a.pitch() > 0 || b.pitch() > 0) return 0;
        if (!p.spaceBetween(a.code(), b.code())) return 0;
        // 自动注号两侧都不按普通数字留空。制表组量宽时会跳过引用登记项。
        if (a.item() instanceof Text before && before.noteReference()
                || b.item() instanceof Text after && after.noteReference()) return 0;
        return a.item() instanceof Text t ? autoGap(p, a.code(), t.style(), a.glyph()) : Math.max(0, a.size() / 4);
    }

    // 旋转文字在旋转前也按同一规则留出中西文自动间距。
    public static float autoGap(ParagraphStyle p, int cp, TextStyle style, Face glyph) {
        float em = style.fontSize();
        float tracking = style.tracking();
        // 东亚字体里的半角数字和拉丁字母仍以全角字位为基准。只有西文字体采用 OS/2 平均字宽。
        if (!EastAsianCharacters.ideograph(cp) && glyph != null) {
            if (p.punctuation().balanceSpaces()) tracking *= 2;
            else if (!glyph.eastAsian()) em *= 2 * glyph.averageWidth();
        }
        return Math.max(0, (em + (style.chars().extra() + tracking)) / 4);
    }

    // 日文全角假名可以借出约 1/16 字宽。保留汉字的原始进宽，也不压缩半角假名。
    private static float kanaBlank(Punctuation p, Measured a) {
        if (!p.compressKana() || language(p, a) != PunctuationPairs.JAPANESE) return 0;
        int cp = a.code();
        return cp >= 0x3041 && cp <= 0x3096 || cp >= 0x30a1 && cp <= 0x30fa ? a.halfCell() / 8 : 0;
    }

    // 中文表单的下划线可借用前面的标点空白，横线自身宽度不变。
    public static boolean canCompressBefore(Punctuation p, Measured b) {
        return Character.isLetterOrDigit(b.code()) || b.code() == '_' && p.chinese();
    }

    // 试排要逐字走完整个西文词。在 «…}» 这样的连续收尾符中，任何一字拒绝借位都会令整词退行。
    // 只有本行已有标点留白时才放宽字符范围，词本身的进宽和断点不变。
    static boolean westernWord(Punctuation p, Measured previous, Measured last, Measured following,
                               boolean hasMarkSpace) {
        if (canCompressBefore(p, last) || last.code() == '%') return true;
        if (p.compress() && hasMarkSpace && LineBreakRules.westernLabel(last) && !last.noBreakHyphen()) return true;
        if (previous == null) return false;
        // 如“互联网+政务”，紧随汉字的半角运算符也可借用行内的自动间距。
        if (p.chinese() && p.modern() && p.compress() && previous.eastAsianBreak() && last.item() instanceof Text
                && last.code() < 128 && Character.getType(last.code()) == Character.MATH_SYMBOL) return true;
        int before = previous.code();
        return switch (last.code()) {
            case '.' -> Character.isDigit(before);
            case '/' -> Character.isLetterOrDigit(before) && following != null && Character.isLetterOrDigit(following.code());
            case '-' -> p.modern() ? p.chinese() && Character.isLetterOrDigit(before) && !last.noBreakHyphen()
                    : !p.breakWords() && Character.isDigit(before) && following != null && Character.isDigit(following.code());
            default -> false;
        };
    }

    // 中日文的半角收尾符号参与行首禁则。可借用同行的全角标点空白。
    public static boolean westernSuffix(Punctuation p, Measured a, Measured b) {
        boolean japanese = p.language() == PunctuationPairs.JAPANESE;
        if (!p.kinsoku() || a == null || !a.eastAsianBreak() || b.eastAsianBreak() && !(japanese && closingQuote(b))
                || !cannotStart(p, b)) return false;
        if (japanese && (b.code() == '.' || b.code() == ',')) return true;
        return (japanese || p.chinese()) && p.modern() && p.compress()
                && b.item() instanceof Text && !Character.isLetterOrDigit(b.code());
    }

    // 先按字面宽度试排，越界时才收紧词间空格或借用全角标点的半角空白。
    public static boolean chineseSpace(ParagraphStyle style) {
        var p = style.punctuation();
        return p.compress() && p.language() == PunctuationPairs.SIMPLIFIED && style.align().equals("both");
    }

    // Word 新版的低延展优先拉长 س、ش、ص、ض 后的连接笔画。旧版逐词选点，
    // 未支持的层级、连字和带附标的字簇继续按空格分摊，不拆字簇。
    public static List<Integer> kashidaSites(ParagraphStyle style, String align, List<? extends Measured> row,
                                             int start, int end) {
        if (!style.rtl() || !style.punctuation().modern() || !align.equals("lowKashida")) return List.of();
        var sites = new ArrayList<Integer>();
        for (int i = start; i + 1 < end; i++) {
            var current = row.get(i);
            if (current.code() < 0x633 || current.code() > 0x636) continue;
            var next = row.get(i + 1);
            int letter = next.code();
            if ((letter >= 0x622 && letter <= 0x63a || letter >= 0x641 && letter <= 0x64a)
                    && current.joinedTo(next) && current.inset() == 0 && current.tail() == 0
                    && current.explicitSpacing() == 0) sites.add(i);
        }
        return sites;
    }

    // Word 的低延展在无尾侧缩进时允许挤入临界末词。以断点处空格的半宽为限，
    // 替代字体不借用原字体的字距余量。实际绘制按可压缩空格分摊。
    public static float wordAllowance(ParagraphStyle style, Measured atBreak, float shrinkable, float trailing) {
        if (!style.rtl() || !style.align().equals("lowKashida")) return shrinkable;
        return atBreak != null && atBreak.glyph() != null && atBreak.glyph().nativeFace()
                ? Math.min(shrinkable, trailing / 2) : 0;
    }

    public static boolean wordAlignment(ParagraphStyle style) {
        // 低延展先按自然宽度选词。新版在段尾侧无缩进时仍可收紧词间空格。
        return style.justifiesLines() || !style.rtl() && style.align().equals("distribute")
                || style.rtl() && style.punctuation().modern() && style.align().equals("lowKashida") && style.right() == 0;
    }

    // 字体空格已在排版时补到半格，补量不含显式字距或两侧边框。
    public static float balancePadding(Measured space) {
        if (!space.wordSpace() || !(space.item() instanceof Text t) || !t.halfSpaces() || space.glyph() == null)
            return 0;
        float natural = t.style().advance(space.glyph().em()) + t.style().tracking();
        return Math.max(0, space.width() - space.inset() - space.tail() - natural);
    }

    // 只有存在可借用的标点或全角留白时，普通词间空格才参与东亚行尾压缩。
    public static boolean fitsAsWideText(ParagraphStyle style, Measured space, float marks) {
        var p = style.punctuation();
        if (!p.compress() || !p.squeezeStops() || p.modern() && !wordAlignment(style)) return false;
        if (!p.modern() && (p.language() != PunctuationPairs.JAPANESE || !p.balanceSpaces() || !p.wrapSpaces())) return false;
        return space.code() == 0x3000 || balancedBlank(space) || space.wordSpace() && marks > 0;
    }

    // 旧版日文把连续填空当字位，只借标点已有的留白。跨格式的第一个全角空格
    // 可以借一格，同格式的后续空格又回到半格。普通空格之后取该空格宽度的一半。
    static float legacyBlankLimit(Measured previous, Measured space) {
        if (space.code() != 0x3000 || previous == null) return space.cellAdvance() / 2;
        if (previous.wordSpace()) return previous.width() / 2;
        if (previous.code() == 0x3000 && previous.item() instanceof Text a && space.item() instanceof Text b
                && !a.style().equals(b.style())) return space.cellAdvance();
        return previous.cellAdvance() / 2;
    }

    // 行首普通空格仍按各自字体的自然宽度缩进。
    public static boolean fixedIndent(ParagraphStyle style) {
        return !style.rtl() && wordAlignment(style);
    }

    public static boolean inIndent(Measured a) {
        return a.wordSpace() || a.tab() || a.item() instanceof Bookmark;
    }

    static boolean balancedBlank(Measured space) {
        return space.wordSpace() && space.item() instanceof Text t && t.halfSpaces();
    }

    // 中文填写空格保持半格宽度，两侧标点的留白仍可用于断行。
    public static boolean chineseBlank(ParagraphStyle style, Measured space) {
        var p = style.punctuation();
        return p.chinese() && p.compress() && (!p.modern() || style.align().equals("both"))
                && balancedBlank(space);
    }

    // 遇到字母或东亚字符时，填写空格之后可使用已测得的全行标点余量。
    public static boolean afterChineseBlank(ParagraphStyle style, Measured adjacent, Measured last) {
        return adjacent != null && adjacent.space()
                && (last.eastAsianBreak() && chineseSpace(style) || chineseBlank(style, adjacent));
    }

    // 双向重排后，从段落的行尾向内找。反向文字串的空格不属于本段的尾空格。
    public static int trailingBoundary(List<? extends Measured> row, int markerEnd, boolean rtl) {
        return trailingBoundary(row, rtl ? 0 : markerEnd, rtl ? row.size() - markerEnd : row.size(), rtl);
    }

    private static int trailingBoundary(List<? extends Measured> row, int from, int to, boolean rtl) {
        int end = rtl ? from : to;
        while (rtl ? end < to : end > from) {
            var atom = row.get(rtl ? end : end - 1);
            if (!(atom.item() instanceof Bookmark) && (!atom.lineSpace() || opposite(atom, rtl))) break;
            end += rtl ? 1 : -1;
        }
        return end;
    }

    // 尾部填写线可以画到版心边缘。沿起点对齐的行只量正文，不能为容纳下划线而压缩前面的标点。
    // 纯填写线、反向空格及要求按空格折行的段落仍按原字宽排版。
    public static int alignmentEnd(ParagraphStyle style, String alignment, boolean rtl, boolean lastLine,
                                   List<? extends Measured> row, int markerEnd) {
        int size = row.size();
        if (rtl || style.punctuation().wrapSpaces()) return size;
        boolean fill = alignment.equals("left") && legacyChineseLeft(style) || alignment.equals("both") && lastLine;
        if (!fill && !alignment.equals("center") && !alignment.equals("right")
                && !alignment.equals("end") && !alignment.equals("distribute")) return size;
        int end = trailingBoundary(row, markerEnd, false);
        if (end == markerEnd || end == size) return size;
        if (!fill) return end;
        for (int i = end; i < size; i++) if (fillSpace(row.get(i))) return end;
        return size;
    }

    private static boolean fillSpace(Measured space) {
        return balancedBlank(space) && space.item() instanceof Text t
                && t.style().underline() && !t.style().decoration().wordsOnly();
    }

    public static boolean legacyChineseLeft(ParagraphStyle style) {
        var p = style.punctuation();
        return !p.modern() && p.compress() && style.align().equals("left")
                && p.language() == PunctuationPairs.SIMPLIFIED;
    }

    private static boolean besideWestern(Punctuation p, Measured mark, Measured neighbor) {
        return p.language() == PunctuationPairs.SIMPLIFIED && language(p, mark) == PunctuationPairs.SIMPLIFIED
                && LineBreakRules.westernLabel(neighbor);
    }

    public static float compressible(ParagraphStyle style, Measured a, Measured b, boolean paragraphEnd) {
        var p = style.punctuation();
        // 西文两端对齐允许收紧紧邻行内图片的最后一个普通空格。东亚版式只借用此前的词间空白。
        if (p.modern() && wordAlignment(style) && a.space() && a.item() instanceof Text text && !text.halfSpaces()
                && (b.item() instanceof Text && !b.tab()
                    || !p.eastAsianLayout() && style.align().equals("both") && pictureAfterSpace(style, a, b))) {
            float quarter = Math.max(0, a.width()) / 4;
            // Word 新版泰语分散对齐仅在段尾侧无缩进时借用词间空格。
            if (a.wordSpace()) return style.align().equals("thaiDistribute") && style.right() != 0 ? 0 : quarter;
            // 允许标点压缩时，全角空格可压至四分之一格。启用半角与全角平衡的表单保留原宽度。
            if (p.squeezeWideSpace()) return 3 * quarter;
        }
        if (!p.compress()) return 0;
        // 旧版简中左对齐先收紧西文词间空格。全半角平衡后的空格保持半格宽，只借相邻标点的留白。
        if (legacyChineseLeft(style) && p.balanceSpaces() && a.wordSpace()
                && a.item() instanceof Text t && !t.halfSpaces() && b.item() instanceof Text && !b.tab())
            return Math.max(0, a.width()) / 2;
        boolean field = !p.modern() && p.chinese()
                && (balancedBlank(a) && language(p, b) == p.language()
                || balancedBlank(b) && language(p, a) == p.language());
        if (!a.eastAsianBreak()) {
            if (!b.eastAsianBreak() || !(a.item() instanceof Text)) return 0;
            boolean opening = OPEN.indexOf(b.code()) >= 0;
            boolean latin = a.code() < 128 && Character.isLetterOrDigit(a.code());
            // 简中括号与西文符号相邻时可借括号的留白，西文自身不缩窄。旧版只借左括号。
            boolean westernOpening = opening && besideWestern(p, b, a);
            // 平衡后的填写空格和行内符号保留自己的进宽，后面的全角标点仍有左侧留白。
            boolean slot = balancedBlank(a) || opening && Character.getType(a.code()) == Character.OTHER_SYMBOL;
            boolean modern = p.modern() && p.squeezeStops() && style.align().equals("both")
                    && (latin || slot || westernOpening || a.code() == 0xa0 && opening);
            boolean legacy = !p.modern() && westernOpening;
            if (!modern && !legacy && !(field && opening)) return 0;
        }
        if (!b.eastAsianBreak() && !field) {
            // 旧版中文在左、右或居中对齐时，同样允许压缩填写线前的全角标点。
            boolean legacyStop = !p.modern() && p.chinese() && (b.code() == '_'
                    || Character.isLetterOrDigit(b.code()) && (RIGHT_BRACKETS.indexOf(a.code()) >= 0
                    || legacyChineseLeft(style) && p.language().closingStop(a.code())));
            if (!p.squeezeStops() || !style.align().equals("both") && !legacyStop) return 0;
            // 文字槽与字面宽度不同。日文字体的 ○、△ 等即使来自西文槽，也可借用前一标点的空白。
            boolean symbol = p.modern() && p.language() == PunctuationPairs.JAPANESE
                    && b.item() instanceof Text && Character.getType(b.code()) == Character.OTHER_SYMBOL
                    && b.glyph() != null && b.glyph().eastAsian() && b.glyph().em() >= .99f;
            boolean space = b.wordSpace() && (chineseSpace(style) || fitsAsWideText(style, b, 0));
            if (!symbol && !space && !westernSuffix(p, a, b) && !(p.chinese() && p.modern() && OPEN.indexOf(b.code()) >= 0)
                    && !canCompressBefore(p, b) && !(p.modern() && besideWestern(p, a, b))
                    && !(a.code() == '．' && b.wordSpace() && !p.modern() && p.kinsoku())) return 0;
        }

        // 全角标点的可压缩量随字距变化，不借用相邻拉丁字形的宽度。
        float left = Math.max(0, a.width() - a.inset() - a.tail()) / 2;
        float right = Math.max(0, b.width() - b.inset() - b.tail()) / 2;
        boolean bracket = RIGHT_BRACKETS.indexOf(a.code()) >= 0 && eastSlot(a);
        var before = language(p, a);
        var after = language(p, b);
        if (!bracket && !before.closingStop(a.code())) left = before.centered(a.code()) ? left / 2 : 0;
        if (OPEN.indexOf(b.code()) < 0 || !eastSlot(b)) right = after.centered(b.code()) ? right / 2 : 0;
        // 全角点与尾词之间的空格可同时让出半个空格的宽度。
        if (!a.fullWidth()) left = 0;
        // 旧版繁中段末居中标点保留自身空白，行宽不足时仅压缩前面的标点。
        if (!b.fullWidth() || paragraphEnd && !p.modern() && after == PunctuationPairs.TRADITIONAL
                && after.centered(b.code())) right = 0;
        if (a.code() == '．' && b.wordSpace() && !p.modern() && p.kinsoku()) {
            right = Math.max(0, b.width()) / 2;
        }
        // 标点字偶距只能扣掉已经压过的空白。中点接左括号时，左括号缩了半格，
        // 中点右侧仍有四分之一格可以借给行末的文字。
        float paired = pairedSpace(a, b);
        return paired > 0 ? Math.max(0, left + right - paired) : left + right + kanaBlank(p, a);
    }

    // 只计标点字偶实际占用的空白。字形塑形或普通西文字偶距不属于标点压缩。
    private static float pairedSpace(Measured a, Measured b) {
        return b.kern() < 0 && a.item() instanceof Text first && b.item() instanceof Text second
                && PunctuationPairs.kern(first.style(), a.code(), second.style(), b.code()) < 0 ? -b.kern() : 0;
    }

    /**
     * 候选断点两侧仍相邻，确定断行后两侧分属两行，字偶距随之解除。
     * Word 现代模式下禁止悬挂的「）（」不能同时借用右括号留白和下一字的负字偶距。
     * 落行后恢复右括号的实际留白。允许悬挂时另按可借的边界宽度比较。
     */
    public record LineEnd(float fitBlank, float placedBlank, boolean markMayHang, boolean suffixMayHang,
                          boolean fullHang, boolean pairedOpening, boolean alternate) {
        public boolean hangs() { return markMayHang || suffixMayHang; }

        // 替代禁排先借实际超出的空白。其他模式可优先压缩行内间距。
        // 若连留白和行内压缩都不足（如首字强制落行），保留整字悬挂的定稿行为。
        public float hangingWidth(float excess, float available, float width) {
            if (excess <= placedBlank + .001f) return alternate ? excess : placedBlank;
            if (!alternate && excess <= available + .001f) return 0;
            return excess <= available + placedBlank + .001f ? placedBlank : width;
        }
    }

    public static LineEnd lineEnd(Punctuation p, Measured previous, Measured last, Measured next, float shrinkable) {
        boolean mark = mayHang(p, previous, last, next);
        boolean suffix = hangSuffix(p, previous, last, next);
        boolean kerned = next != null && next.kern() < 0;
        boolean joined = kerned && eastSlot(next);
        boolean opening = kerned && OPEN.indexOf(next.code()) >= 0;
        float blank = endBlank(p, last, false);
        float fit = blank > 0 && p.modern() && !p.hang() && opening && joined
                ? Math.max(0, blank - pairedSpace(last, next)) : blank;
        float placed = mark || suffix ? endBlank(p, last, true) : blank;
        // 简中连写的左括号已与前一停顿号共用留白，不能再为该停顿号计入整格悬挂。
        boolean paired = opening && (p.language() == PunctuationPairs.SIMPLIFIED || shrinkable < last.width());
        boolean restricted = p.modern() && joined && !language(p, last).centered(last.code())
                && (paired || shrinkable == 0 && !p.kinsoku());
        // 旧版简中替代禁排时，可压缩的行尾标点只借自身留白。对齐方式不改变断行边界。
        boolean alternate = !p.modern() && p.alternateKinsoku() && p.kinsoku()
                && language(p, last) == PunctuationPairs.SIMPLIFIED;
        boolean full = mark && !restricted && !(alternate && blank > 0);
        return new LineEnd(fit, placed, mark, suffix, full, opening, alternate);
    }

    // MS-OI29500 §17.3.1.21 也列出半角标点。西文词尾的句读可悬挂，
    // 但不能借用它的宽度排入后续字母或数字。全角右括号后也可用半角句号收尾。
    private static boolean hangSuffix(Punctuation p, Measured previous, Measured last, Measured following) {
        if (following == null && !p.modern() && p.compress()) return false;
        if (!p.hang() || previous == null || !(last.item() instanceof Text text) || last.code() >= 128) return false;
        // 西文词尾悬挂要求文档开启东亚版式，仅给文字设东亚语言或字体不够。
        if (!previous.eastAsianBreak()) {
            if (!p.eastAsianLayout()) return false;
            var fonts = text.style().fonts();
            if (fonts.pairs() == PunctuationPairs.OTHER && !fonts.languages().eastAsia().isEmpty()) return false;
        }
        if (previous.eastAsianBreak() && !(last.code() == '.' && RIGHT_BRACKETS.indexOf(previous.code()) >= 0)) return false;
        return switch (language(p, last)) {
            case SIMPLIFIED, TRADITIONAL -> "!),.:;?]}".indexOf(last.code()) >= 0;
            case JAPANESE, KOREAN -> last.code() == '.' || last.code() == ',';
            default -> false;
        };
    }

    private static boolean mayHang(Punctuation p, Measured previous, Measured last, Measured following) {
        if (!p.hang() || !(last.item() instanceof Text)) return false;
        // 韩文按词折行时，只有新版的段尾仍可将最后一个标点悬挂。
        if (p.language() == PunctuationPairs.KOREAN && !p.breakWords() && (!p.modern() || following != null)) return false;
        if (last.code() < 128 && (previous == null || !previous.eastAsianBreak())) return false;
        var lang = language(p, last);
        // 旧版压缩模式在段尾只悬挂字面靠前的全角标点，居中标点与西文尾符只使用可压缩量。
        if (!p.modern() && p.compress() && following == null && (closingQuote(last) || last.code() == '·'
                || last.code() < 128 || lang.centered(last.code()))) return false;
        return lang.overflow(last.code()) && cannotStart(p, last);
    }

    // 简体中文和日文的全角字，无论断行还是悬挂，都按含显式字距的半个字位判断。
    static float breakHalfCell(Measured last, PunctuationPairs lang, float half) {
        return last.fullWidth() && (lang == PunctuationPairs.SIMPLIFIED || lang == PunctuationPairs.JAPANESE)
                ? Math.max(0, half + last.explicitSpacing() / 2) : half;
    }

    // 旧版繁中居中标点不能靠四分之一字空白挤进一行。已决定悬挂后，排字仍须扣回这部分。
    private static float endBlank(Punctuation p, Measured last, boolean hanging) {
        if (!p.compress() || !last.eastAsianBreak() && !(closingQuote(last) && last.width() > last.size() * .75f)) return 0;
        var lang = language(p, last);
        float half = last.fullWidth() ? breakHalfCell(last, lang, last.halfCell()) : 0;
        if (lang == PunctuationPairs.KOREAN
                || lang == PunctuationPairs.JAPANESE && closingQuote(last) && !eastSlot(last)) return 0;
        if (lang.centered(last.code())) return p.modern() || lang == PunctuationPairs.JAPANESE
                || hanging && lang == PunctuationPairs.TRADITIONAL ? half / 2 : 0;
        if (p.modern() && lang == PunctuationPairs.JAPANESE && closingQuote(last)) return half;
        if (p.compressKana()) {
            float kana = kanaBlank(p, last);
            if (kana > 0) return kana;
        }
        return lang.closingStop(last.code()) || PunctuationPairs.FULL_WIDTH_CLOSERS.indexOf(last.code()) >= 0 ? half : 0;
    }

    // 新兼容模式两端对齐时，断点两侧的中西文自动间距即使不落在同一行，
    // Word 仍允许借用该间距的一半，先压标点和行内自动间距，再均摊到普通字间。
    public static float boundaryGap(ParagraphStyle style, Measured last, Measured following, int stretches) {
        return stretches > 0 && last != null && following != null
                && style.punctuation().modern() && adjustAutoGaps(style)
                ? between(style, last, following) / 2 : 0;
    }

    public static boolean adjustAutoGaps(ParagraphStyle style) {
        var p = style.punctuation();
        // 现代两端对齐可收紧已生成的中西文间距，文档缺省西文语言不取消实际间距。
        if (!p.modern()) return p.squeezeStops() && p.compress();
        return style.align().equals("both") && (p.squeezeStops() || p.language() == PunctuationPairs.OTHER);
    }
}

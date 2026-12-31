package org.docplum.docx.internal.typography.breaking;

import org.docplum.docx.internal.model.EastAsianText;
import org.docplum.docx.internal.model.FormControl;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.FieldKind;
import org.docplum.docx.internal.model.Model.Hyphen;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.NoteCall;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.ParagraphStyle.LineLimits;
import org.docplum.docx.internal.model.text.ParagraphStyle.Punctuation;
import org.docplum.docx.internal.model.text.ParagraphStyle.Tab;
import org.docplum.docx.internal.typography.eastasia.PunctuationPairs;

import java.util.List;

/** Word 段落的最终断行约束。正文和艺术字共用，先于按可用宽度选择落点。 */
public final class LineBreakRules {
    private LineBreakRules() {}

    private static final String CLOSE = LineLimits.CLOSE;
    // ECMA-376 §17.3.1.16。日文严格禁则另含小假名、长音及其半角形式。
    private static final String JA_STRICT = "ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶーｧｨｩｪｫｬｭｮｯｰ";
    private static final String CLOSING_MARKS = "，。！？：；、";

    /** 断行只需要文字、制表位和文字簇边界。字形对象和绘制指令留给各自的输出端。 */
    public interface Unit {
        Inline item();
        int code();
        default Unit leading() { return this; }
        default Unit trailing() { return this; }
        default Tab stop() { return null; }
        default boolean fullWidth() { return false; }
        default boolean hasBox() { return false; }
        default boolean shaped() { return false; }
        default boolean attached() { return false; }
        default boolean optionalHyphen() { return code() == 0xad; }
        default boolean zeroWidthBreak() { return code() == 0x200b; }
        // 仅提供断点。选中的软连字符转为普通连字符后才参与行宽。
        default boolean breakHint() { return optionalHyphen() || zeroWidthBreak(); }
        // 登记项保留位置和来源。注号由后续的文字项绘制，未采用的断字提示也不占字位。
        default boolean spacingTransparent() {
            return item() instanceof Bookmark || item() instanceof NoteCall || breakHint();
        }
        default boolean noBreakHyphen() { return code() == '-' && item() instanceof Text t && t.hyphen() == Hyphen.NO_BREAK; }
        default boolean tab() { return code() == '\t'; }
        default boolean markedSpace() { return false; }
        default boolean wordSpace() { return code() == ' ' && !markedSpace(); }
        default boolean space() { return wordSpace() || code() == 0x3000 && !markedSpace(); }
        // EN SPACE 和 EM SPACE 可以留在行尾，仍保留实际字宽和字高，不参与普通词间空格的压缩和伸展。
        // FORMTEXT 的缓存用相同码点占位，必须按字段内容计入行宽。
        default boolean fixedSpace() {
            return (code() == 0x2002 || code() == 0x2003) && !markedSpace()
                    && item() instanceof Text t && t.origin() != Text.Origin.FORM_TEXT;
        }
        default boolean lineSpace() { return space() || fixedSpace(); }
        default boolean eastAsianBreak() {
            return item() instanceof Text t && (t.style().fonts().eastAsian(code()) || "“”—…".indexOf(code()) >= 0);
        }
        default boolean korean() {
            return item() instanceof Text t && t.style().fonts().pairs() == PunctuationPairs.KOREAN;
        }
        default boolean koreanWord() {
            return korean() || code() >= 0x1100 && Character.UnicodeScript.of(code()) == Character.UnicodeScript.HANGUL;
        }
    }

    private record Letter(Text item) implements Unit {
        @Override public int code() { return item.value().codePointAt(0); }
    }

    // 断点看源序列。书签不改变边界，断字提示与注号登记仍有语义。
    public static <T extends Unit> T following(List<T> atoms, int at) {
        while (at < atoms.size() && atoms.get(at).item() instanceof Bookmark) at++;
        return at < atoms.size() ? atoms.get(at) : null;
    }

    // 定稿时找与 BreakCursor.measured 相同的计宽邻项，登记项仍在原位置。
    public static <T extends Unit> T nextMeasured(List<T> atoms, int at) {
        while (at < atoms.size() && atoms.get(at).spacingTransparent()) at++;
        return at < atoms.size() ? atoms.get(at) : null;
    }

    // MS-OI29500 §2.1.67：韩文断词还取决于段落中的实际文字。非韩文段首先遇到纯西文时，
    // 仅为这段西文指定 eastAsia="ko-KR" 不应禁止断词。遇到东亚字符或切换语言后按各自的文字处理。
    public static int latinPrefix(Punctuation punctuation, List<? extends Unit> atoms) {
        if (!punctuation.breakWords() || punctuation.koreanParagraph()) return 0;
        int i = 0;
        for (var atom : atoms) {
            if (!(atom.item() instanceof Bookmark) && (!atom.korean() || atom.eastAsianBreak())) break;
            i++;
        }
        return i;
    }

    public static PunctuationPairs language(Punctuation p, Unit a) {
        if (a.item() instanceof Text t && !t.style().fonts().languages().eastAsia().isEmpty()) {
            return t.style().fonts().pairs();
        }
        return p.language();
    }

    // 显式英语环境下，汉字相邻的标点可换行。具有自身东亚语言的文字仍按该语言禁则处理。
    public static boolean englishLimits(Punctuation p, Unit a) {
        return !p.forbidInitialStops() && language(p, a) == PunctuationPairs.OTHER;
    }

    public static boolean englishSuffix(Punctuation p, Unit previous, Unit mark) {
        return previous != null && previous.eastAsianBreak() && englishLimits(p, mark)
                && (mark.code() == ')' || closingQuote(mark) && mark.fullWidth());
    }

    public static boolean cannotStart(Punctuation p, Unit a) {
        var lang = language(p, a);
        var custom = p.limits().get(lang);
        int cp = a.code();
        if (custom != null) return custom.noStart(cp);
        if (lang == PunctuationPairs.OTHER)
            return CLOSE.indexOf(cp) >= 0 && (p.forbidInitialStops() || CLOSING_MARKS.indexOf(cp) < 0);
        return lang.noStart(cp) || lang == PunctuationPairs.JAPANESE && p.strictJapanese() && JA_STRICT.indexOf(cp) >= 0
                || lang == PunctuationPairs.TRADITIONAL && !p.modern() && cp == '—';
    }

    public static boolean cannotEnd(Punctuation p, Unit a) {
        var lang = language(p, a);
        var custom = p.limits().get(lang);
        int cp = a.code();
        if (custom != null) return custom.noEnd(cp);
        return lang.noEnd(cp);
    }

    // 泰文 ำ 有独立进宽，但自动断行不能把它和前面的辅音、声调拆开。
    // 既要检查按字符记录的断点，也要检查长词放不下时的强制断点。
    public static int thaiSaraAmBreak(List<? extends Unit> atoms, int start, int end) {
        int vowel = end;
        while (vowel < atoms.size() && atoms.get(vowel).item() instanceof Bookmark) vowel++;
        if (vowel == atoms.size() || atoms.get(vowel).code() != 'ำ') return end;
        int base = end - 1;
        while (base >= start) {
            var a = atoms.get(base);
            boolean mark = a.code() >= 0x0e31 && a.code() <= 0x0e4e
                    && Character.getType(a.code()) == Character.NON_SPACING_MARK;
            if (!mark && !(a.item() instanceof Bookmark)) break;
            base--;
        }
        if (base < start || atoms.get(base).code() < 'ก' || atoms.get(base).code() > 'ฮ') return end;
        while (base > start && atoms.get(base - 1).item() instanceof Bookmark) base--;
        // 行首已经放不下一个完整组合字时，仍排完这个字，保证断行前进。
        if (base != start) return base;
        int next = vowel + 1;
        while (next < atoms.size() && atoms.get(next).attached()) next++;
        return next;
    }

    // 艺术字用导轨上的字宽计量，断词和禁排与正文共用。
    public static boolean canBreak(Punctuation rules, Text left, Text right) {
        return canBreak(rules, new Letter(left), new Letter(right), false);
    }

    public static boolean canBreak(Punctuation punctuation, Unit left, Unit right, boolean latinPrefix) {
        return canBreak(punctuation, left, right, latinPrefix, false);
    }

    private static boolean pageNumber(Unit unit) {
        return unit.item() instanceof Field field && (field.kind() == FieldKind.PAGE || field.kind() == FieldKind.NUMPAGES);
    }

    // 西文词内也可能有引号、括号和符号。页码断点和混排压缩使用相同的文字槽与字簇边界。
    static boolean westernLabel(Unit unit) {
        int c = unit.code();
        if (!(unit.item() instanceof Text) || c <= ' ' || unit.shaped() || eastSlot(unit)) return false;
        if (c < 127) return true;
        return switch (Character.UnicodeScript.of(c)) {
            case LATIN, CYRILLIC, GREEK -> true;
            case COMMON -> switch (Character.getType(c)) {
                case Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
                        Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                        Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
                        Character.OTHER_SYMBOL -> true;
                default -> false;
            };
            default -> false;
        };
    }

    // 度数、百分号等和数字一起移行。计算跨页共用的余宽时也必须计入这些后缀。
    public static boolean pageSuffix(Punctuation p, Unit mark) {
        return mark.code() == 0xA0 || westernLabel(mark) && (cannotStart(p, mark) || ">·°¢‰′″".indexOf(mark.code()) >= 0);
    }

    /** 试排的两个左邻。附标随基字换行，断字提示保留原文断点。字距和边框只看实际排入的项。 */
    public static final class BreakCursor<T extends Unit> {
        private final boolean extend;
        private final Punctuation rules;
        private T source, measured;
        private boolean bound;

        public BreakCursor(Punctuation rules) {
            this.rules = rules;
            extend = rules.compatibility() >= 14 || rules.eastAsianLayout();
        }

        public T source() { return source; }
        public T measured() { return measured; }

        public void advance(T item) {
            if (!item.attached()) {
                bound = item.space() && joins(item);
                source = item;
            }
            if (!item.spacingTransparent()) measured = item;
        }

        public void reset() {
            source = measured = null;
            bound = false;
        }

        // 东亚版式及兼容模式 14 起，U+00A0 后连续半角、全角空格与下一个词仍不可分。
        public boolean joins(Unit right) {
            T left = source;
            // 同时禁行首、行尾的间隔号在西文字体槽也与后续词相连。前一侧由 canBreak 检查。
            return bound || extend && left != null && right.space() && (left.code() == 0xa0
                    || rules.kinsoku() && !rules.breakWords() && cannotEnd(rules, left) && cannotStart(rules, left));
        }

        public boolean canBreakBefore(Unit right, boolean latinPrefix, boolean margin) {
            return measured != null && !joins(right) && canBreak(rules, source, right, latinPrefix, margin);
        }
    }

    // 登记引用和绘制注号是两个行内对象。无论一个注号含几位，都只有一个断行单位。
    public static boolean sameNoteMark(Unit left, Unit right) {
        return right.item() instanceof Text mark && mark.noteReference()
                && (left.item() instanceof NoteCall || left.item() == mark);
    }

    public static boolean canBreak(Punctuation punctuation, Unit left, Unit right, boolean latinPrefix, boolean margin) {
        if (right.attached() || right.item() instanceof NoteCall || left.item() instanceof NoteCall || sameNoteMark(left, right)) return false;
        if (left.noBreakHyphen() || right.noBreakHyphen() || right.breakHint()) return false;
        if (!punctuation.breakWords() && (left.code() == 0x2011 || right.code() == 0x2011)) return false;
        if (left.optionalHyphen()) return !punctuation.breakWords() && !right.space();
        if (margin) {
            if (pageNumber(left) && westernLabel(right)) return !pageSuffix(punctuation, right);
            if (pageNumber(right) && westernLabel(left)) return !cannotEnd(punctuation, left) && "$£¥".indexOf(left.code()) < 0;
        }
        left = left.trailing();
        right = right.leading();
        if (left.hasBox() && right.hasBox()) return true;
        boolean dash = left.code() == '-' || left.code() == '–' || left.code() == '—';
        // 西文按词换行时，连接号后的半角标点和空格后的标点一样可移至下一行。
        // 例如表单中的「标签-......」在连字符后断开，东亚禁排和显式不换行连字符仍按原规则。
        if ((left.wordSpace() || dash && !punctuation.breakWords() && right.code() < 128
                && !punctuation.limits().containsKey(PunctuationPairs.OTHER)) && CLOSE.indexOf(right.code()) >= 0
                && language(punctuation, right) == PunctuationPairs.OTHER) return true;
        // 按词断行时，省略号连接西文字母、数字、连续省略号及斜线。西文填空线还应连着左括号后的提示语。
        if (!punctuation.breakWords() && (left.code() == '…' && (right.code() == '…' || right.code() == '/'
                || "([{<".indexOf(right.code()) >= 0 && !eastSlot(left)
                || right.code() < 128 && Character.isLetterOrDigit(right.code()))
                || right.code() == '…' && left.code() < 128 && Character.isLetterOrDigit(left.code()))) return false;
        // eastAsianBreak() 也包含西文弯引号、破折号和省略号。只有真正按东亚字体排版的相邻字符才适用这条例外。
        if (punctuation.kinsoku() && (cannotEnd(punctuation, left) && !(eastSlot(right) && englishLimits(punctuation, left))
                || cannotStart(punctuation, right) && !(eastSlot(left) && englishLimits(punctuation, right)))) return false;
        // 普通制表符重新找站时，已经放下的前一站留在本行。绝对站不跟随当前游标找站。
        if (left.tab()) {
            if (!right.tab() || left.stop() == null || !(right.item() instanceof Text t) || t.position() != null)
                return false;
            if (left.stop().align().isEmpty()) return true;
            var stop = right.stop();
            return stop != null && (punctuation.modern() && stop.right()
                    || !stop.aligned() && left.item() instanceof Text prior && prior.position() == null);
        }
        if (left.code() == 0xA0 || right.code() == 0xA0) return false;
        // 原文明确给出的零宽空格是可选断点。没有标记时保留按可用宽度排到最后一个完整字形簇的行为。
        if (left.zeroWidthBreak()) return !right.space();
        if (right.lineSpace()) return punctuation.wrapSpaces() && left.item() instanceof Text;
        // 西文槽的 “ 也会用作收引号。按词断行时不能只因它属于弯引号就在它前面拆词。
        if (!punctuation.breakWords() && right.code() == '“' && !eastSlot(right)
                && left.item() instanceof Text && !eastSlot(left) && !left.space()) return false;
        // 按词断行时西文连接号留在前词末尾。旧版标点压缩可使西文槽的一字线与后文相连，
        // 短横线还须启用东亚排版。仅设置东亚语言并不改变它的断点。
        if (!punctuation.breakWords()) {
            boolean compressed = !punctuation.modern() && punctuation.compress();
            if (!left.eastAsianBreak() && !left.space() && (right.code() == '–'
                    || right.code() == '—' && (!compressed || !eastSlot(right)
                    || language(punctuation, right) == PunctuationPairs.TRADITIONAL))) return false;
            if (compressed && (left.code() == '-' && punctuation.eastAsianLayout() || left.code() == '—' && !eastSlot(left))
                    && (!right.eastAsianBreak() && Character.isLetterOrDigit(right.code())
                    || left.code() == '—' && right.code() == '—' && !eastSlot(right))) return false;
        }
        // §17.3.1.45 的 wordWrap 为 off 才按字符断词。保持字形簇、不可断空格和连字符的约束。
        // 韩文按词排时，音节块和同文种的汉字不能自动拆开。允许逐字排韩文也不等于拆开西文单词。
        if (punctuation.breakWords() && (latinPrefix || !left.korean() || !right.korean())
                && left.item() instanceof Text && right.item() instanceof Text
                && Character.getType(right.code()) != Character.NON_SPACING_MARK
                && !left.shaped() && !right.shaped()) return true;
        return left.lineSpace() || left.eastAsianBreak() && (punctuation.breakWords() || !left.koreanWord())
                || right.eastAsianBreak() && (punctuation.breakWords() || !right.koreanWord())
                || dash || right.tab() || left.item() instanceof DrawingRun || right.item() instanceof DrawingRun
                || left.item() instanceof EastAsianText || right.item() instanceof EastAsianText
                || left.item() instanceof FormControl || right.item() instanceof FormControl;
    }

    public static boolean closingQuote(Unit mark) {
        return mark.code() == '’' || mark.code() == '”';
    }

    public static boolean eastSlot(Unit a) {
        return a.item() instanceof Text t && t.style().fonts().eastAsian(a.code());
    }
}

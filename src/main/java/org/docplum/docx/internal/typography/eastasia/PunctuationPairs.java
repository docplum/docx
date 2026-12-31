package org.docplum.docx.internal.typography.eastasia;

import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.TextStyle;

import java.util.Locale;

/** Word 以东亚语言区分标点的字面位置。字偶距只借用相邻两字间的空白。 */
public enum PunctuationPairs {
    SIMPLIFIED("〖“‘", "", "〗”’，。．、！：；·＇"),
    TRADITIONAL("〝﹙", "，。．、：；﹒", "〞﹚﹐﹑"),
    JAPANESE("“‘", "：；・·", "”’，。．、"),
    KOREAN("", "", ""),
    OTHER("", "", "");

    private enum Part { START, MIDDLE, END, NONE }
    public static final String FULL_WIDTH_CLOSERS = "）》〉】〕］｝」』";
    private final String opening, middle, closing;

    PunctuationPairs(String opening, String middle, String closing) {
        this.opening = "（《〈【〔［｛「『" + opening;
        this.middle = middle;
        this.closing = FULL_WIDTH_CLOSERS + closing;
    }

    public static PunctuationPairs forLanguage(String language) {
        var name = language.toLowerCase(Locale.ROOT);
        if (name.startsWith("ja")) return JAPANESE;
        if (name.startsWith("ko")) return KOREAN;
        if (!name.startsWith("zh")) return OTHER;
        if (name.startsWith("zh-hant") || name.equals("zh-tw") || name.equals("zh-hk")
                || name.equals("zh-mo") || name.equals("zh-cht")) return TRADITIONAL;
        return SIMPLIFIED;
    }

    // 居中的标点两侧各有四分之一字宽可压缩。行内字偶距与段落压缩分别受不同设置控制。
    // MS-OI29500 §2.1.52。行末可悬挂的符号按文字语言区分，不等同于行首禁排字符。
    public boolean overflow(int cp) {
        return (switch (this) {
            case SIMPLIFIED -> "!%),.:;>?]}¢°·ˇ’”‰′″℃∶、。〃〉》」』】〕〗〞﹚﹜﹞！＂％＇），．：；？］｝￠";
            case TRADITIONAL -> "!),.:;?]}’”′、。〉》」』】〕〞﹚﹜﹞！），．：；？］｝";
            case JAPANESE -> ",.’”、。」』】），．］｝｡､";
            case KOREAN -> "!%),.:;?]}¢°’”′″℃〉》」』】〕！％），．：；？］｝￠";
            case OTHER -> "";
        }).indexOf(cp) >= 0;
    }

    // 这是行首禁排集合中不允许悬挂的部分。自定义的行首集合会替换整个默认集合。
    public boolean noStart(int cp) {
        return overflow(cp) || (switch (this) {
            case SIMPLIFIED -> "¨ˉ―‖…›︶︺︾﹀﹄｀｜～";
            case TRADITIONAL -> "¢·‥…‧╴︰︱︳︴︶︸︺︼︾﹀﹂﹄﹏﹐﹑﹒﹔﹕﹖﹗｜､";
            case JAPANESE -> "!%):;?]}¢°‰′″℃々〉》〕゛゜ゝゞ・ヽヾ！％：；？｣･ﾞﾟ￠";
            case KOREAN, OTHER -> "";
        }).indexOf(cp) >= 0;
    }

    public boolean noEnd(int cp) {
        return (switch (this) {
            case SIMPLIFIED -> "$([{£¥·‘“〈《「『【〔〖〝﹙﹛﹝＄（．［｛￡￥";
            case TRADITIONAL -> "([{£¥‘“‵〈《「『【〔〝︵︷︹︻︽︿﹁﹃﹙﹛﹝（｛";
            case JAPANESE -> "$([\\{£¥‘“〈《「『【〔＄（［｛｢￡￥";
            case KOREAN -> "$([\\{£¥‘“〈《「『【〔＄（［｛￡￥";
            case OTHER -> ParagraphStyle.LineLimits.OPEN;
        }).indexOf(cp) >= 0;
    }

    public boolean centered(int cp) { return middle.indexOf(cp) >= 0; }
    public boolean closingStop(int cp) { return "，。．、！：；·＇".indexOf(cp) >= 0 && closing.indexOf(cp) >= 0; }

    private Part part(int cp) {
        if (this == KOREAN) return Part.NONE;
        if (opening.indexOf(cp) >= 0) return Part.START;
        if (closing.indexOf(cp) >= 0) return Part.END;
        return middle.indexOf(cp) >= 0 ? Part.MIDDLE : Part.NONE;
    }

    public static float kern(TextStyle before, int left, TextStyle after, int right) {
        if (!before.kernPunctuation() || !after.kernPunctuation()
                || !before.fonts().eastAsian(left) || !after.fonts().eastAsian(right)) return 0;
        var a = before.fonts().pairs().part(left);
        if (a == Part.NONE) return 0;
        var b = after.fonts().pairs().part(right);
        if (b == Part.NONE) return 0;
        if (a != Part.END && b != Part.START) return 0;
        var mark = a == Part.END ? before : after;
        return -Math.max(0, mark.halfCell() + mark.tracking() / 2);
    }
}

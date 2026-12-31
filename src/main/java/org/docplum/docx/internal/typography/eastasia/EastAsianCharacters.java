package org.docplum.docx.internal.typography.eastasia;

import org.docplum.docx.internal.model.text.TextStyle;

/** 行内文字的东亚字符分类与全角判定。 */
public final class EastAsianCharacters {
    private EastAsianCharacters() {}

    public static boolean ideograph(int cp) {
        return cp >= 0 && (Character.isIdeographic(cp) || cp >= 0x3040 && cp <= 0x30ff
                || cp >= 0xac00 && cp <= 0xd7af);
    }

    public static boolean spacingVoicing(int cp) { return cp == 0xff9e || cp == 0xff9f; }

    // 半角浊音和半浊音在非假名后各占一个字位，不能把基字带到后备字体或随空格一起隐藏。
    public static boolean separateVoicing(int base, char next) {
        if (!spacingVoicing(next)) return false;
        var script = Character.UnicodeScript.of(base);
        return script != Character.UnicodeScript.KATAKANA && script != Character.UnicodeScript.HIRAGANA;
    }

    public static boolean fullWidth(TextStyle style, int cp) {
        return cp >= 0x2e80 && style.fonts().eastAsian(cp) && (cp < 0xff61 || cp > 0xffdc);
    }

    // 比例字面中的韩文音节、部分假名和符号即使占一整格，也只取一份字距和半格增量。
    // 旧版启用韩文固定字宽时，韩文音节与汉字一样取整格，不影响同一字面的假名和符号。
    private static boolean singleShare(TextStyle style, int cp) {
        return symbol(cp) || cp >= 0x3000 && cp <= 0x3002 || cp >= 0x3005 && cp <= 0x3007
                || cp >= 0x3016 && cp <= 0x3017 || cp >= 0x3041 && cp <= 0x309a
                || cp >= 0x309d && cp <= 0x30fa || cp >= 0x30fc && cp <= 0x30ff
                || cp >= 0x3200 && cp <= 0x33ff
                || cp >= 0xac00 && cp <= 0xd7a3 && (!style.chars().fixedHangul() || style.fonts().singleLatinFace());
    }

    private static boolean symbol(int cp) {
        return cp >= 0x2000 && cp <= 0x27bf && !Character.isSpaceChar(cp);
    }

    public static boolean halfGrid(TextStyle style, int cp, float em, boolean proportional) {
        if (proportional) {
            if (singleShare(style, cp)) return true;
            // 括号、浊点、中点和全角英数即使进宽较窄仍取全格。
            if (cp >= 0x3008 && cp <= 0x3015 || cp == 0x309b || cp == 0x309c
                    || cp == 0x30fb || cp >= 0xff01 && cp <= 0xff60) return false;
        }
        return em < .75f;
    }

    // 选面完成后从原始字距直接取份额。未经过正文全半角分段的编号沿用自身的网格基准。
    public static float tracking(TextStyle style, int cp, float em, boolean eastAsian, boolean proportional) {
        var spacing = style.spacing();
        if (proportional) {
            if (cp >= 0x2e80 && singleShare(style, cp))
                return spacing.wide() ? spacing.raw() : spacing.raw() * .5f;
        } else if (symbol(cp) && eastAsian && em >= .99f && style.fonts().eastAsian(cp)) {
            return 2 * spacing.raw();
        }
        return style.tracking();
    }
}

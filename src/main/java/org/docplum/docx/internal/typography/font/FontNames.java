package org.docplum.docx.internal.typography.font;

import java.util.List;
import java.util.Locale;

/** 文档和本机字体目录共用的字族比较规则。 */
public final class FontNames {
    private FontNames() {}

    public static final List<String> SYMBOL_FONTS = List.of("Symbol", "Wingdings", "Wingdings 2", "Wingdings 3", "Webdings");
    public static final List<String> SYMBOL_KEYS = SYMBOL_FONTS.stream().map(FontNames::fontKey).toList();

    public static String fontKey(String name) {
        return name.toLowerCase(Locale.ROOT).replace(" ", "").replace("-", "");
    }

    // 本机 Word 对这些日文字体缺失的汉字优先使用微軟正黑體。
    public static boolean usesJhengHei(String familyKey) {
        return switch (familyKey) {
            case "osaka", "msgothic", "mspgothic", "msmincho", "meiryo",
                    "メイリオ", "ｍｓゴシック", "ｍｓｐゴシック", "ｍｓ明朝" -> true;
            default -> false;
        };
    }
}

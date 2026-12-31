package org.docplum.docx.internal.model.section;

import java.util.Locale;

/** 纸张取地区，字体取书写系统。不读取进程或当前用户的语言设置。 */
public final class LanguageDefaults {
    private LanguageDefaults() {}

    // Unicode CLDR supplementalData.xml / measurementData / paperSize，未单列地区使用 A4。
    public static boolean letter(Locale locale) {
        String region = locale.getCountry();
        String override = locale.getUnicodeLocaleType("rg");
        if (override != null && override.matches("[a-z]{2}zzzz")) {
            region = override.substring(0, 2).toUpperCase(Locale.ROOT);
        }
        return switch (region) {
            case "BZ", "CA", "CL", "CO", "CR", "GT", "MX", "NI", "PA", "PH", "PR", "SV", "US", "VE" -> true;
            default -> false;
        };
    }

    // 字体方案中的 script 使用 ISO 15924。显式书写系统优先于语言和地区。
    public static String script(Locale locale) {
        if (!locale.getScript().isEmpty()) {
            return switch (locale.getScript()) {
                case "Kore" -> "Hang";
                case "Kana", "Hira", "Hrkt" -> "Jpan";
                default -> locale.getScript();
            };
        }
        return switch (locale.getLanguage()) {
            case "zh", "yue", "cmn" -> switch (locale.getCountry()) {
                case "HK", "MO", "TW" -> "Hant";
                case "CN", "SG" -> "Hans";
                default -> locale.getLanguage().equals("yue") ? "Hant" : "Hans";
            };
            case "ja" -> "Jpan";
            case "ko" -> "Hang";
            case "ar", "fa", "ur", "ps" -> "Arab";
            case "he", "yi" -> "Hebr";
            case "th" -> "Thai";
            case "hi", "mr", "ne", "sa" -> "Deva";
            case "bn", "as" -> "Beng";
            case "gu" -> "Gujr";
            case "pa" -> "Guru";
            case "kn" -> "Knda";
            case "ta" -> "Taml";
            case "te" -> "Telu";
            case "ml" -> "Mlym";
            case "si" -> "Sinh";
            case "km" -> "Khmr";
            case "am" -> "Ethi";
            default -> "";
        };
    }

    public static boolean eastAsian(String script) {
        return switch (script) {
            case "Hans", "Hant", "Jpan", "Hang" -> true;
            default -> false;
        };
    }

    // 本机 Word 的默认 Office 主题及公开样本中的正文补充字体。旧主题可以另行指定。
    static String bodyFont(String script, String fallback) {
        return switch (script) {
            case "Hans" -> "等线";
            case "Hant" -> "新細明體";
            case "Jpan" -> "游明朝";
            case "Hang" -> "맑은 고딕";
            case "Arab", "Hebr" -> "Arial";
            case "Thai" -> "Cordia New";
            case "Deva" -> "Mangal";
            case "Beng" -> "Vrinda";
            case "Gujr" -> "Shruti";
            case "Guru" -> "Raavi";
            case "Knda" -> "Tunga";
            case "Taml" -> "Latha";
            case "Telu" -> "Gautami";
            case "Mlym" -> "Kartika";
            case "Khmr" -> "DaunPenh";
            case "Ethi" -> "Nyala";
            default -> fallback;
        };
    }
}

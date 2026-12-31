package org.docplum.docx.internal.model.text;

import org.docplum.docx.internal.typography.eastasia.EastAsianNumber;

import java.util.Locale;

import static org.docplum.docx.internal.typography.unicode.DecimalDigits.digits;

/** 编号、脚注、页码和域共用的数字表示。 */
public final class NumberText {
    private NumberText() {}

    public static String format(int n, String fmt) {
        if (n < 0) return Integer.toString(n);
        return switch (fmt) {
            case "decimal", "decimalHalfWidth" -> Integer.toString(n);
            case "thaiNumbers" -> digits(n, "๐๑๒๓๔๕๖๗๘๙");
            case "decimalZero" -> n < 10 ? "0" + n : Integer.toString(n);
            case "numberInDash" -> "- " + n + " -";
            case "upperLetter" -> repeated(n, "ABCDEFGHIJKLMNOPQRSTUVWXYZ");
            case "lowerLetter" -> repeated(n, "abcdefghijklmnopqrstuvwxyz");
            case "arabicAlpha" -> repeated(n, "أبتثجحخدذرزسشصضطظعغفقكلمنهوي");
            case "arabicAbjad" -> repeated(n, "أبجدهوزحطيكلمنسعفصقرشتثخذضظغ");
            case "hebrew1", "hebrew2" -> hebrew(n, fmt.equals("hebrew2"));
            case "chicago" -> n == 0 ? "" : repeated(n, "*†‡§");
            case "upperRoman", "lowerRoman" -> {
                String roman = roman(n);
                yield fmt.equals("upperRoman") ? roman : roman.toLowerCase(Locale.ROOT);
            }
            case "ordinal" -> n + switch (n % 100) {
                case 11, 12, 13 -> "th";
                default -> switch (n % 10) {
                    case 1 -> "st";
                    case 2 -> "nd";
                    case 3 -> "rd";
                    default -> "th";
                };
            };
            case "hex" -> Integer.toHexString(n).toUpperCase(Locale.ROOT);
            case "decimalEnclosedCircle" -> enclosed(n, 20, '①');
            case "decimalEnclosedCircleChinese" -> enclosed(n, 10, '①');
            case "decimalEnclosedFullstop" -> enclosed(n, 20, '⒈');
            case "decimalEnclosedParen" -> enclosed(n, 20, '⑴');
            default -> EastAsianNumber.format(n, fmt);
        };
    }

    private static String enclosed(int n, int last, char first) {
        return n > 0 && n <= last ? Character.toString(first + n - 1) : Integer.toString(n);
    }

    // ECMA-376 §17.18.59。按逻辑顺序写字母。hebrew2 每满 22 在右侧增加一个 ת。
    private static String hebrew(int n, boolean alphabetic) {
        if (n == 0 || n > 9999) return Integer.toString(n);
        if (alphabetic) return "ת".repeat((n - 1) / 22) + "אבגדהוזחטיכלמנסעפצקרשת".charAt((n - 1) % 22);
        var label = new StringBuilder();
        String ones = "אבגדהוזחט";
        if (n >= 1000) label.append(ones.charAt(n / 1000 - 1));
        if (n / 100 % 10 != 0) label.append("קרשתךםןףץ".charAt(n / 100 % 10 - 1));
        int rest = n % 100;
        if (rest == 15 || rest == 16) return label.append(rest == 15 ? "טו" : "טז").toString();
        if (rest >= 10) label.append("יכלמנסעפצ".charAt(rest / 10 - 1));
        if (rest % 10 != 0) label.append(ones.charAt(rest % 10 - 1));
        return label.toString();
    }

    // 字母编号在 Z 后接 AA、BB。Word 重复到 30 个相同字符后从单字符重新开始。
    private static String repeated(int n, String alphabet) {
        if (n == 0) return " ";
        int index = n - 1;
        return String.valueOf(alphabet.charAt(index % alphabet.length())).repeat(1 + index / alphabet.length() % 30);
    }

    private static String roman(int n) {
        if (n == 0) return " ";
        n = 1 + (n - 1) % 32767;
        int[] values = {1000,900,500,400,100,90,50,40,10,9,5,4,1};
        String[] symbols = {"M","CM","D","CD","C","XC","L","XL","X","IX","V","IV","I"};
        var result = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            result.append(symbols[i].repeat(n / values[i]));
            n %= values[i];
        }
        return result.toString();
    }
}

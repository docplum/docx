package org.docplum.docx.internal.typography.eastasia;

import static org.docplum.docx.internal.typography.unicode.DecimalDigits.digits;

/** 列表、脚注与页码共用的东亚编号。区分逐位读数和带计数单位的读数。 */
public final class EastAsianNumber {
    private static final String STEMS = "甲乙丙丁戊己庚辛壬癸";
    // Word 输出的第十一项是「戍」(U+620D)。
    private static final String BRANCHES = "子丑寅卯辰巳午未申酉戍亥";
    private static final String IDEOGRAPHS = "〇一二三四五六七八九";
    private static final String CHINESE = "零一二三四五六七八九";
    private static final String TAIWANESE = "○一二三四五六七八九";
    private static final String KOREAN = "영일이삼사오육칠팔구";
    private static final String[] ONES = {"", "하나", "둘", "셋", "넷", "다섯", "여섯", "일곱", "여덟", "아홉"};
    private static final String[] TENS = {"", "열", "스물", "서른", "마흔", "쉰", "예순", "일흔", "여든", "아흔"};

    private EastAsianNumber() {}

    public static String format(int n, String fmt) {
        return switch (fmt) {
            case "ideographTraditional" -> n > 10 ? Integer.toString(n) : cycle(n, STEMS);
            case "ideographZodiac" -> n > 12 ? Integer.toString(n) : cycle(n, BRANCHES);
            case "ideographZodiacTraditional" -> n == 0 ? "0" : cycle(n, STEMS) + cycle(n, BRANCHES);
            case "chineseCounting", "taiwaneseCounting" -> n < 100
                    ? count(n, TAIWANESE, "十百千万", true, false) : digits(n, TAIWANESE);
            case "chineseCountingThousand" -> count(n, IDEOGRAPHS, "十百千万", true, false);
            case "taiwaneseCountingThousand" -> count(n, CHINESE, "十百千萬", true, false);
            case "chineseLegalSimplified" -> count(n, "零壹贰叁肆伍陆柒捌玖", "拾佰仟萬", true, true);
            case "ideographLegalTraditional" -> count(n, "零壹貳參肆伍陸柒捌玖", "拾佰仟萬", true, true);
            case "ideographDigital" -> digits(n, IDEOGRAPHS);
            case "taiwaneseDigital" -> digits(n, TAIWANESE);
            case "japaneseCounting" -> count(n, IDEOGRAPHS, "十百千万", false, false);
            case "japaneseLegal" -> count(n, "〇壱弐参四伍六七八九", "拾百阡萬億", false, true);
            case "japaneseDigitalTenThousand" -> n < 10000 ? digits(n, IDEOGRAPHS) : "";
            case "koreanDigital" -> digits(n, KOREAN);
            case "koreanDigital2" -> n == 0 ? "零" : digits(n, CHINESE);
            case "koreanCounting", "koreanLegal" -> {
                if ("koreanLegal".equals(fmt) && n < 100) yield n == 0 ? "0" : TENS[n / 10] + ONES[n % 10];
                if ("koreanLegal".equals(fmt)) yield n >= 10_000_000 ? "" : count(n, KOREAN, "십백천만억", false, false);
                yield count(n, KOREAN, "십백천만", false, false);
            }
            case "ganada" -> cycle(n, "가나다라마바사아자차카타파하");
            case "chosung" -> cycle(n, "ㄱㄴㄷㄹㅁㅂㅅㅇㅈㅊㅋㅌㅍㅎ");
            case "aiueo" -> cycle(n, "ｱｲｳｴｵｶｷｸｹｺｻｼｽｾｿﾀﾁﾂﾃﾄﾅﾆﾇﾈﾉﾊﾋﾌﾍﾎﾏﾐﾑﾒﾓﾔﾕﾖﾗﾘﾙﾚﾛﾜｦﾝ");
            case "aiueoFullWidth" -> cycle(n, "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヲン");
            case "iroha" -> cycle(n, "ｲﾛﾊﾆﾎﾍﾄﾁﾘﾇﾙｦﾜｶﾖﾀﾚｿﾂﾈﾅﾗﾑｳヰﾉｵｸﾔﾏｹﾌｺｴﾃｱｻｷﾕﾒﾐｼヱﾋﾓｾｽﾝ");
            case "irohaFullWidth" -> cycle(n, "イロハニホヘトチリヌルヲワカヨタレソツネナラムウヰノオクヤマケフコエテアサキユメミシヱヒモセスン");
            case "decimalFullWidth", "decimalFullWidth2" -> digits(n, "０１２３４５６７８９");
            default -> Integer.toString(n);
        };
    }

    private static String cycle(int n, String alphabet) {
        return n == 0 ? "0" : String.valueOf(alphabet.charAt((n - 1) % alphabet.length()));
    }

    // 每四位一组。简繁中文在组内和跨组缺位时补零，日文和韩文跳过空位。
    private static String count(int n, String digits, String units, boolean chinese, boolean legal) {
        if (n < 10) return String.valueOf(digits.charAt(n));
        if (n >= 1_000_000 && units.length() < 5) return "";
        var result = new StringBuilder();
        boolean zero = false;
        for (int place = 100_000_000, group = 2; place > 0; place /= 10000, group--) {
            int value = n / place % 10000;
            if (value == 0) continue;
            for (int i = 3, factor = 1000; i >= 0; i--, factor /= 10) {
                int d = value / factor % 10;
                if (d == 0) {
                    zero = chinese && !result.isEmpty();
                    continue;
                }
                if (zero) result.append(digits.charAt(0));
                zero = false;
                boolean omitOne = chinese ? i == 1 && group == 0 && result.isEmpty()
                        : i == 1 || i == 2 || i == 3 && result.isEmpty() || i == 0 && group > 0 && digits.equals(KOREAN);
                if (d != 1 || legal || !omitOne) result.append(digits.charAt(d));
                if (i > 0) result.append(units.charAt(i - 1));
            }
            if (group > 0) result.append(units.charAt(2 + group));
            zero = false;
        }
        return result.toString();
    }
}

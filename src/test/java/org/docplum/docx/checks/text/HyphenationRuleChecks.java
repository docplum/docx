package org.docplum.docx.checks.text;

import org.docplum.docx.internal.typography.breaking.HyphenationRules;

import java.util.List;

import static org.docplum.docx.checks.Assertions.require;

/** 逐词断点、语言变体、兼容级别与词表例外。 */
public final class HyphenationRuleChecks {
    private HyphenationRuleChecks() {}

    public static void run() {
        hyphenPoints("en-US", "project");
        // 美式词典的例外按完整词干查找。词根相同不表示断点或禁断状态相同。
        hyphenPoints("en-US", "knowledge acknowledge acknowl·edged");
        hyphenPoints("en-US", "for·mation In·for·mation’s de·for·mation");
        hyphenPoints("en-CA", "in·for·mation");
        hyphenPoints("en-AU", "in·for·mation");
        hyphenPoints("en-GB", "pro·ject");
        hyphenPoints("en-US", "stu·dent's stu·dent’s stu·dentʼs project’s");
        hyphenPoints("en-GB", "pro·ject'S");
        var possessive = new HyphenationRules.Passage();
        possessive.append("STUDENT", HyphenationRules.US);
        possessive.append("’s", HyphenationRules.US);
        require(possessive.breaks(false, true).isEmpty(), "小写所有格不能解除全大写单词的禁断设置");
        hyphenPoints("de-AT", "Haupt·au·tor");
        hyphenPoints("de-DE", "R. Müller");
        for (String separator : List.of("-", "/")) {
            var connector = new HyphenationRules.Passage();
            connector.append("Offenheit" + separator + "An", HyphenationRules.DE);
            connector.append("halt", HyphenationRules.DE);
            var before = connector.breaks(true, false);
            var current = connector.breaks(true, true);
            require(before.get(2) && !before.get(12) && current.get(2) && current.get(12),
                    "德语旧模式仅对连接符前的词断字，现代模式允许两侧断字 " + separator);
        }
        hyphenPoints("de-DE", "Hierzu ohne Diese neuen Me·thode");
        hyphenPoints("de-CH", "Größe Haupt·au·tor");
        hyphenPoints("de-DE", "Meck·len·burg-Vor·pom·mern");
        hyphenPoints("de-DE", "Office office Home-Office Test-office Of·fen·heit of·fen An·halt");
        hyphenPoints("en-US", "Of·fice");
        hyphenPoints("es-MX", "in·for·ma·ción");
        hyphenPoints("fr-FR", "de\u0301·ve·lop·pe·ment");
        hyphenPoints("pt-BR", "uni·ver·si·dade");
        hyphenPoints("it-IT", "uni·ver·si·tà ami·co", false);
        hyphenPoints("it-IT", "uni·ver·sità amico");
        hyphenPoints("fr-FR", "uni·ver·sité li·berté");
        // 同一词典例外先按新版查，再按旧版查，不能改写共用的断点。
        hyphenPoints("nl-NL", "meestal");
        hyphenPoints("nl-NL", "meest·al", false);
        hyphenPoints("nl-NL", "uni·ver·si·teit");
        hyphenPoints("pl-PL", "przed·się·bior·stwo");
        hyphenPoints("uk-UA", "об’·єд·на·н·ня");
        hyphenPoints("el-GR", "πα·νε·πι·στή·μιο");
        hyphenPoints("sk-SK", "me·tóda");
        hyphenPoints("da-DK", "uni·ver·si·tet");
        hyphenPoints("da-DK", "uni·ver·si·tet/rap·port rap·port-uni·ver·si·tet");
        hyphenPoints("da-DK", "1/universitet universitet-2 https://example.org/rapport-universitet");
        hyphenPoints("fi-FI", "yli·opis·to jol·la sa·maa Ete·nee·kö", false);
        hyphenPoints("fi-FI", "yli·opisto jolla sa·maa Ete·neekö");
        hyphenPoints("fi-FI", "opin·to·ja/a a-opintoja", false);
        hyphenPoints("fi-FI", "opin·toja/a a-opin·toja 1/opintoja opintoja-2 https://a.fi/abc/opintoja");
        hyphenPoints("ru-RU", "уни·вер·си·тет");
        hyphenPoints("sv-SE", "uni·ver·si·tet");
        hyphenPoints("tr-TR", "İS·TAN·BUL");
        hyphenPoints("ca-ES", "uni·ver·si·tat");
        hyphenPoints("hr-HR", "sve·uči·li·šte");
        hyphenPoints("de-DE", "https://support.office.com/Handbuch www.beispiel.de neu.Handbuch@beispiel.de A1Handbuch");
        hyphenPoints("de-DE-1901", "Handbuch");
        hyphenPoints("el-polyton", "πανεπιστήμιο");
    }

    // 连字符表示规则允许的断点。按源字符位置核对，兼顾词表例外以及分解重音。
    private static void hyphenPoints(String language, String expected) {
        hyphenPoints(language, expected, true);
    }

    private static void hyphenPoints(String language, String expected, boolean modern) {
        var passage = new HyphenationRules.Passage();
        String word = expected.replace("·", "");
        passage.append(word, HyphenationRules.forLanguage(language));
        var breaks = passage.breaks(true, modern);
        var result = new StringBuilder(word);
        for (int at = breaks.length() - 1; at >= 0; at = breaks.previousSetBit(at - 1)) result.insert(at, '·');
        require(result.toString().equals(expected), language + " 应为 " + expected + " 实为 " + result);
    }
}

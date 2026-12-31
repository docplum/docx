package org.docplum.docx.internal.ooxml.numbering;

import java.util.Locale;

/** 列表 ordinalText。未识别的语言或超出已实现的位数沿用数字，不借用宿主机语言。 */
final class OrdinalText {
    private OrdinalText() {}

    static String format(int n, String tag) {
        if (n < 1 || n >= 10_000) return Integer.toString(n);
        String word = switch (Locale.forLanguageTag(tag).getLanguage()) {
            case "en" -> english(n);
            case "fr" -> french(n);
            case "de" -> german(n);
            case "es" -> spanish(n);
            case "it" -> italian(n);
            case "pt" -> portuguese(n);
            default -> "";
        };
        if (word.isEmpty()) return Integer.toString(n);
        return Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }

    private static final String[] EN_UNITS = "zero one two three four five six seven eight nine".split(" ");
    private static final String[] EN_TEENS = ("zeroth first second third fourth fifth sixth seventh eighth ninth tenth eleventh"
            + " twelfth thirteenth fourteenth fifteenth sixteenth seventeenth eighteenth nineteenth").split(" ");
    private static final String[] EN_TENS = "- - twenty thirty forty fifty sixty seventy eighty ninety".split(" ");

    private static String english(int n) {
        if (n < 20) return EN_TEENS[n];
        if (n < 100) {
            String tens = EN_TENS[n / 10];
            return n % 10 == 0 ? tens.substring(0, tens.length() - 1) + "ieth" : tens + "-" + EN_TEENS[n % 10];
        }
        int unit = n < 1000 ? 100 : 1000;
        String prefix = EN_UNITS[n / unit] + (unit == 100 ? " hundred" : " thousand");
        return prefix + (n % unit == 0 ? "th" : " " + english(n % unit));
    }

    private static final String[] DE_UNITS = "- ein zwei drei vier fünf sechs sieben acht neun".split(" ");
    private static final String[] DE_TEENS = ("- erste zweite dritte vierte fünfte sechste siebente achte neunte zehnte"
            + " elfte zwölfte dreizehnte vierzehnte fünfzehnte sechzehnte siebzehnte achtzehnte neunzehnte").split(" ");
    private static final String[] DE_TENS = "- - zwanzig dreißig vierzig fünfzig sechzig siebzig achtzig neunzig".split(" ");

    private static String german(int n) {
        if (n < 20) return DE_TEENS[n];
        if (n < 100) return (n % 10 == 0 ? "" : DE_UNITS[n % 10] + "und") + DE_TENS[n / 10] + "ste";
        int unit = n < 1000 ? 100 : 1000;
        String prefix = (n < 200 ? "" : DE_UNITS[n / unit]) + (unit == 100 ? "hundert" : "tausend");
        return prefix + (n % unit == 0 ? "ste" : german(n % unit));
    }

    private static final String[] FR_TEENS = ("- un deux trois quatre cinq six sept huit neuf dix onze douze treize"
            + " quatorze quinze seize dix-sept dix-huit dix-neuf").split(" ");
    private static final String[] FR_TENS = "- - vingt trente quarante cinquante soixante soixante quatre-vingt quatre-vingt".split(" ");

    private static String french(int n) {
        if (n == 1) return "premier";
        String prefix = "";
        if (n >= 1000) {
            if (n >= 2000) prefix = FR_TEENS[n / 1000] + " ";
            n %= 1000;
            if (n == 0) return prefix + "millième";
            prefix += "mille ";
        }
        if (n >= 100) {
            if (n >= 200) prefix += FR_TEENS[n / 100] + " ";
            n %= 100;
            if (n == 0) return prefix + "centième";
            prefix += "cent ";
        }
        String stem;
        if (n < 20) stem = FR_TEENS[n];
        else {
            int tens = n / 10;
            int rest = n % 10 + (tens == 7 || tens == 9 ? 10 : 0);
            stem = FR_TENS[tens];
            if (rest != 0) stem += (tens < 8 && rest % 10 == 1 ? " et " : "-") + FR_TEENS[rest];
        }
        if (stem.endsWith("e")) stem = stem.substring(0, stem.length() - 1);
        else if (stem.endsWith("cinq")) stem += "u";
        else if (stem.endsWith("neuf")) stem = stem.substring(0, stem.length() - 1) + "v";
        return prefix + stem + "ième";
    }

    private static final String[] ES_TEENS = ("- primero segundo tercero cuarto quinto sexto séptimo octavo noveno"
            + " décimo undécimo duodécimo decimotercero decimocuarto decimoquinto decimosexto decimoséptimo"
            + " decimoctavo decimonoveno").split(" ");
    private static final String[] ES_TENS = ("- décimo vigésimo trigésimo cuadragésimo quincuagésimo sexagésimo"
            + " septuagésimo octogésimo nonagésimo").split(" ");
    private static final String[] ES_HUNDREDS = ("- centésimo ducentésimo tricentésimo cuadringentésimo quingentésimo"
            + " sexcentésimo septingentésimo octingentésimo noningentésimo").split(" ");
    private static final String[] ES_THOUSANDS = "- - dos tres cuatro cinco seis siete ocho nueve".split(" ");

    private static String spanish(int n) {
        if (n < 20) return ES_TEENS[n];
        if (n < 100) return ES_TENS[n / 10] + (n % 10 == 0 ? "" : " " + ES_TEENS[n % 10]);
        if (n < 1000) return ES_HUNDREDS[n / 100] + (n % 100 == 0 ? "" : " " + spanish(n % 100));
        return (n < 2000 ? "" : ES_THOUSANDS[n / 1000]) + "milésimo"
                + (n % 1000 == 0 ? "" : " " + spanish(n % 1000));
    }

    private static final String[] PT_UNITS = "- primeiro segundo terceiro quarto quinto sexto sétimo oitavo nono".split(" ");
    private static final String[] PT_TENS = ("- décimo vigésimo trigésimo quadragésimo qüinquagésimo sexagésimo"
            + " setuagésimo octogésimo nonagésimo").split(" ");
    private static final String[] PT_HUNDREDS = ("- centésimo ducentésimo trecentésimo quadringentésimo qüingentésimo"
            + " sexcentésimo setingentésimo octingentésimo nongentésimo").split(" ");
    private static final String[] PT_THOUSANDS = "- - dois três quatro cinco seis sete oito nove".split(" ");

    private static String portuguese(int n) {
        if (n < 10) return PT_UNITS[n];
        if (n < 100) return PT_TENS[n / 10] + (n % 10 == 0 ? "" : " " + PT_UNITS[n % 10]);
        if (n < 1000) return PT_HUNDREDS[n / 100] + (n % 100 == 0 ? "" : " " + portuguese(n % 100));
        return (n < 2000 ? "milésimo" : PT_THOUSANDS[n / 1000] + " milésimos")
                + (n % 1000 == 0 ? "" : " " + portuguese(n % 1000));
    }

    private static final String[] IT_ORDINALS = "- primo secondo terzo quarto quinto sesto settimo ottavo nono decimo".split(" ");
    private static final String[] IT_TEENS = ("- uno due tre quattro cinque sei sette otto nove dieci undici dodici tredici"
            + " quattordici quindici sedici diciassette diciotto diciannove").split(" ");
    private static final String[] IT_TENS = "- - venti trenta quaranta cinquanta sessanta settanta ottanta novanta".split(" ");

    private static String italian(int n) {
        if (n <= 10) return IT_ORDINALS[n];
        String stem = "";
        if (n >= 1000) {
            if (n >= 2000) stem = IT_TEENS[n / 1000];
            n %= 1000;
            if (n == 0) return stem + "millesimo";
            stem += stem.isEmpty() ? "mille" : "mila";
        }
        if (n >= 100) {
            if (n >= 200) stem += IT_TEENS[n / 100];
            n %= 100;
            stem += n == 1 || n == 8 || n / 10 == 8 ? "cent" : "cento";
        }
        if (n == 10) return stem + "decimo";
        if (n >= 20) {
            String tens = IT_TENS[n / 10];
            n %= 10;
            stem += n == 1 || n == 8 ? tens.substring(0, tens.length() - 1) : tens;
        }
        if (n != 0) stem += IT_TEENS[n];
        if (n != 3 && n != 6) stem = stem.substring(0, stem.length() - 1);
        return stem + "esimo";
    }
}

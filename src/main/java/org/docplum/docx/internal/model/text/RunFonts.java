package org.docplum.docx.internal.model.text;

import org.docplum.docx.internal.model.section.LanguageDefaults;
import org.docplum.docx.internal.typography.breaking.HyphenationRules;
import org.docplum.docx.internal.typography.eastasia.PunctuationPairs;

import java.util.Locale;

/** Word 的字体槽按字符、rFonts/@hint 和语言共同确定，不能仅凭字体是否包含字形选择。 */
public record RunFonts(String ascii, String highAnsi, String eastAsia, boolean eastHint, boolean chinese, PunctuationPairs pairs,
                       boolean implicitKerning, boolean punctuationKerning, String complex, boolean rtl, String ligatures, boolean openType,
                       String numForm, String numSpacing, HyphenationRules hyphenator, int embedding, RunLanguages languages,
                       boolean eastSpacing) {
    public RunFonts(String latin, String eastAsia) {
        this(latin, eastAsia, RunLanguages.NONE, true);
    }

    RunFonts(String latin, String eastAsia, RunLanguages languages, boolean eastSpacing) {
        this(latin, eastAsia, languages, eastSpacing, "", false);
    }

    private RunFonts(String latin, String eastAsia, RunLanguages languages, boolean eastSpacing, String complex, boolean rtl) {
        this(latin, latin, eastAsia, false, false, PunctuationPairs.OTHER, false, true, complex, rtl, "", false,
                "", "", null, 0, languages, eastSpacing);
    }

    public static RunFonts drawing(String latin, String east, String complex, boolean rtl, RunLanguages languages) {
        return new RunFonts(latin, east, languages, true, complex, rtl);
    }

    RunFonts withEmbedding(int level) {
        return embedding == level ? this : withScriptContext(complex, level);
    }

    public RunFonts forLegacyCheckBox() {
        // 方框按指令起始处的西文字体度量。仍保留该 run 的方向和双向嵌入级别。
        return complex.isEmpty() ? this : withScriptContext("", embedding);
    }

    private RunFonts withScriptContext(String complexFace, int level) {
        return new RunFonts(ascii, highAnsi, eastAsia, eastHint, chinese, pairs, implicitKerning,
                punctuationKerning, complexFace, rtl, ligatures, openType, numForm, numSpacing, hyphenator, level, languages, eastSpacing);
    }

    public boolean hasLigatures() {
        return !ligatures.isEmpty() && !ligatures.equals("none");
    }

    public boolean standardLigatures() {
        return switch (ligatures) {
            case "all", "standard", "standardContextual", "standardDiscretional", "standardHistorical",
                    "standardContextualHistorical", "standardContextualDiscretional", "standardHistoricalDiscretional" -> true;
            default -> false;
        };
    }

    // Word 对东亚槽中的 Times New Roman 保留完整的拉丁字符网格。
    // ASCII 与高 ANSI 还须相同时才将全部字符交给同一西文字面。
    public boolean westernGrid() {
        return eastAsia.equalsIgnoreCase("Times New Roman");
    }

    public boolean singleLatinFace() {
        return ascii.equals(highAnsi) && westernGrid();
    }

    public enum Slot { ASCII, HIGH_ANSI, EAST_ASIA, COMPLEX }

    public String family(int cp) {
        return family(slot(cp));
    }

    public String family(Slot slot) {
        return switch (slot) {
            case ASCII -> ascii;
            case HIGH_ANSI -> highAnsi;
            case EAST_ASIA -> eastAsia;
            case COMPLEX -> complex;
        };
    }

    // 不同槽可以声明同一字族。保留来源才能选对后备字体和行间留白。
    public Slot slot(int cp) {
        if (!complex.isEmpty()) {
            // 希伯来文的 RTL 数字沿用复杂文字字体，阿拉伯文的西文数字仍取 ascii 槽。
            if (rtl && cp >= '0' && cp <= '9'
                    && !LanguageDefaults.script(Locale.forLanguageTag(languages.bidi())).equals("Hebr")) return Slot.ASCII;
            return Slot.COMPLEX;
        }
        if (cp < 128 || singleLatinFace()) return Slot.ASCII;
        if (eastAsian(cp)) return Slot.EAST_ASIA;
        if (cp >= 0x590 && cp <= 0x7BF || cp >= 0xFB1D && cp <= 0xFDFF || cp >= 0xFE70 && cp <= 0xFEFE) return Slot.ASCII;
        return Slot.HIGH_ANSI;
    }

    // MS-OI29500, 17.3.2.26。比如 × 在默认西文串中和东亚文字串中的字宽不同。
    public boolean eastAsian(int cp) {
        if (cp >= 0x1100 && cp <= 0x11FF || cp >= 0x2F00 && cp <= 0xA4CF
                || cp >= 0xAC00 && cp <= 0xD7AF || cp >= 0xF900 && cp <= 0xFAFF
                || cp >= 0xFE30 && cp <= 0xFE6F || cp >= 0xFF00 && cp <= 0xFFEF
                || cp >= 0x20000 && cp <= 0x323AF) return true;
        if (!eastHint || cp < 0xA0) return false;
        if (cp < 0x100) {
            return switch (cp) {
                case 0xA1, 0xA4, 0xA7, 0xA8, 0xAA, 0xAD, 0xAF, 0xB0, 0xB1, 0xB2, 0xB3, 0xB4,
                        0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xBC, 0xBD, 0xBE, 0xBF, 0xD7, 0xF7 -> true;
                case 0xE0, 0xE1, 0xE8, 0xE9, 0xEA, 0xEC, 0xED, 0xF2, 0xF3, 0xF9, 0xFA, 0xFC -> chinese;
                default -> false;
            };
        }
        return chinese && (cp <= 0x2AF || cp >= 0x1E00 && cp <= 0x1EFF)
                || cp >= 0x2B0 && cp <= 0x3CF || cp >= 0x400 && cp <= 0x4FF
                || cp >= 0x2000 && cp <= 0x27BF || cp >= 0x2E80 && cp <= 0x2EFF
                || cp >= 0xE000 && cp <= 0xF8FF || cp >= 0xFB00 && cp <= 0xFB1C;
    }

    // 三个属性独立继承。没有语言声明时不使用运行机器的地区设置。
    public record RunLanguages(String western, String eastAsia, String bidi, boolean drawing) {
        public RunLanguages(String western, String eastAsia, String bidi) {
            this(western, eastAsia, bidi, false);
        }

        static final RunLanguages NONE = new RunLanguages("", "", "");

        // DrawingML 的 lang 和 altLang 没有固定西文、东亚或复杂文字槽。按声明的文字系统归槽。
        public RunLanguages withDrawingTag(String tag) {
            if (tag.isEmpty()) return this;
            var locale = Locale.forLanguageTag(tag);
            if (locale.getLanguage().isEmpty()) return this;
            String script = LanguageDefaults.script(locale);
            if (LanguageDefaults.eastAsian(script)) return new RunLanguages(western, tag, bidi, true);
            if (!script.isEmpty() && !script.equals("Latn") && !script.equals("Cyrl") && !script.equals("Grek")) {
                return new RunLanguages(western, eastAsia, tag, true);
            }
            return new RunLanguages(tag, eastAsia, bidi, true);
        }
    }
}

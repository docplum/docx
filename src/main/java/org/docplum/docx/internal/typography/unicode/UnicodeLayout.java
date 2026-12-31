package org.docplum.docx.internal.typography.unicode;

import org.docplum.docx.DocxDocument.UnicodeBackend;
import org.docplum.docx.internal.model.text.RunFonts;

import java.lang.Character.UnicodeScript;
import java.text.Bidi;
import java.text.BreakIterator;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Locale;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import java.util.regex.Pattern;

/** 每份文档选定一次。只提供 Unicode 边界和方向，不决定 Word 正文在哪里断行。 */
public class UnicodeLayout {
    private static final UnicodeLayout JDK = new UnicodeLayout("");
    private static final class Automatic {
        static final UnicodeLayout INSTANCE = detect();
    }

    private final String warning;
    public String warning() { return warning; }

    UnicodeLayout(String warning) { this.warning = warning; }

    public static UnicodeLayout select(UnicodeBackend choice) {
        if (choice == UnicodeBackend.JDK) return JDK;
        var layout = Automatic.INSTANCE;
        if (choice == UnicodeBackend.ICU4J && layout == JDK) {
            return new UnicodeLayout("未安装指定的 ICU4J，已使用 JDK Unicode");
        }
        return layout;
    }

    private static UnicodeLayout detect() {
        try {
            Class.forName("com.ibm.icu.util.VersionInfo", false, UnicodeLayout.class.getClassLoader());
            return IcuLayout.checked();
        } catch (ClassNotFoundException absent) {
            return JDK;
        } catch (LinkageError | RuntimeException failed) {
            return new UnicodeLayout("ICU4J 不可用，已使用 JDK Unicode（" + failed.getClass().getSimpleName() + "）");
        }
    }

    public UnicodeBackend backend() { return UnicodeBackend.JDK; }
    public String version() { return Runtime.version().toString(); }

    // 两端都按 UTF-16 偏移返回边界，含 0 和末尾。迭代器只在当前调用中使用。
    static int[] boundaries(String value, IntSupplier next) {
        int[] ends = new int[value.length() + 1];
        int size = 1;
        for (int i = next.getAsInt(); i >= 0; i = next.getAsInt()) ends[size++] = i;
        return size == ends.length ? ends : Arrays.copyOf(ends, size);
    }

    // \X 按扩展字素取边界。旧的字符迭代器会拆开泰文元音、国旗和 ZWJ 图形。
    private static final Pattern GRAPHEME = Pattern.compile("\\X");
    private static final boolean NEEDS_GB9C = !GRAPHEME.matcher("क्ष").matches();

    public int[] characters(String value) {
        var matcher = GRAPHEME.matcher(value);
        int[] ends = boundaries(value, () -> matcher.find() ? matcher.end() : -1);
        return NEEDS_GB9C ? IndicConjuncts.join(value, ends) : ends;
    }

    public int[] lines(String value) {
        // JDK 的 ROOT 断行器不加载泰语词典。仅供表单外观使用。
        var locale = value.codePoints().anyMatch(c -> c >= 0xe01 && c <= 0xe5b)
                ? Locale.forLanguageTag("th-TH") : Locale.ROOT;
        var iter = BreakIterator.getLineInstance(locale);
        iter.setText(value);
        return boundaries(value, iter::next);
    }

    public IntUnaryOperator levels(String value, byte[] embeddings, boolean rtl) {
        int direction = rtl ? Bidi.DIRECTION_RIGHT_TO_LEFT : Bidi.DIRECTION_LEFT_TO_RIGHT;
        var order = embeddings == null ? new Bidi(value, direction)
                : new Bidi(value.toCharArray(), 0, embeddings, 0, value.length(), direction);
        return order::getLevelAt;
    }

    public void reorder(byte[] levels, Object[] items) {
        Bidi.reorderVisually(levels, 0, items, 0, items.length);
    }

    record WritingSystem(String code, boolean rtl) {}

    // UnicodeScript 公开了从 ISO 15924 短名到枚举的转换，HarfBuzz 需要反向转换。
    // 用名称关联，避免依赖枚举序号或将不同 JDK 的脚本编号传给原生库。
    private static final class JdkScripts {
        static final EnumMap<UnicodeScript, WritingSystem> SCRIPTS = new EnumMap<>(UnicodeScript.class);
        static {
            register(true, "Adlm Arab Armi Avst Chrs Cprt Elym Gara Hatr Hebr Hung Khar Lydi Mand Mani Mend "
                    + "Merc Mero Narb Nbat Nkoo Orkh Ougr Palm Phli Phlp Phnx Prti Rohg Samr Sarb Sidt Sogd "
                    + "Sogo Syrc Thaa Yezi");
            register(false, "Aghb Ahom Armn Bali Bamu Bass Batk Beng Berf Bhks Bopo Brah Brai Bugi Buhd Cakm Cans "
                    + "Cari Cham Cher Copt Cpmn Cyrl Deva Diak Dogr Dsrt Dupl Egyp Elba Ethi Geor Glag Gong Gonm "
                    + "Goth Gran Grek Gujr Gukh Guru Hang Hani Hano Hira Hluw Hmng Hmnp Ital Java Kali Kana Kawi "
                    + "Khmr Khoj Kits Knda Krai Kthi Lana Laoo Latn Lepc Limb Lina Linb Lisu Lyci Mahj Maka Marc "
                    + "Medf Mlym Modi Mong Mroo Mtei Mult Mymr Nagm Nand Newa Nshu Ogam Olck Onao Orya Osge Osma "
                    + "Pauc Perm Phag Plrd Rjng Runr Saur Sgnw Shaw Shrd Sidd Sind Sinh Sora Soyo Sund Sunu Sylo "
                    + "Tagb Takr Tale Talu Taml Tang Tavt Tayo Telu Tfng Tglg Thai Tibt Tirh Tnsa Todr Tols Toto "
                    + "Tutg Ugar Vaii Vith Wara Wcho Xpeo Xsux Yiii Zanb Zinh Zyyy Zzzz");
        }

        private static void register(boolean rtl, String names) {
            for (var name : names.split(" ")) {
                try {
                    SCRIPTS.put(UnicodeScript.forName(name), new WritingSystem(name, rtl));
                } catch (IllegalArgumentException unknown) {
                    // 较早的 JDK 尚未收录这个文字系统。
                }
            }
        }
    }

    WritingSystem system(int cp) {
        var scripts = JdkScripts.SCRIPTS;
        return scripts.getOrDefault(UnicodeScript.of(cp), scripts.get(UnicodeScript.UNKNOWN));
    }

    public boolean letter(int cp) {
        if (cp < 0x590 || !Character.isLetter(cp)) return false;
        var script = system(cp);
        return script.rtl() || switch (script.code()) {
            case "Thai", "Laoo", "Khmr", "Mymr", "Tibt", "Deva", "Beng", "Gujr", "Guru", "Orya",
                    "Taml", "Telu", "Knda", "Mlym", "Sinh", "Mong" -> true;
            default -> false;
        };
    }

    public static boolean variationSelector(int cp) {
        return cp >= 0xfe00 && cp <= 0xfe0f || cp >= 0xe0100 && cp <= 0xe01ef
                || cp >= 0x180b && cp <= 0x180d || cp == 0x180f;
    }

    public static boolean variationBase(int cp) {
        return cp > 0 && !Character.isSpaceChar(cp) && !Character.isISOControl(cp)
                && Character.getType(cp) != Character.FORMAT && !variationSelector(cp);
    }

    public static boolean mark(int cp) {
        return switch (Character.getType(cp)) {
            case Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true;
            default -> cp == 0x200c || cp == 0x200d;
        };
    }

    public record Script(String code, boolean rtl, String tag) {
        // Word 可在连写的阿拉伯词中途切换地区。保留实际语言和文字系统变化产生的选形边界。
        public boolean canJoin(Script next) {
            if (equals(next)) return true;
            return rtl && next.rtl && code.equals("Arab") && code.equals(next.code)
                    && arabicLocale(tag) && arabicLocale(next.tag);
        }

        private static boolean arabicLocale(String tag) {
            return tag.equalsIgnoreCase("ar") || tag.length() == 5 && tag.regionMatches(true, 0, "ar-", 0, 3)
                    && Locale.forLanguageTag(tag).getCountry().length() == 2;
        }
    }

    public boolean continuation(int cp) { return letter(cp) || mark(cp); }

    // 塑形要看整个字素。空格等中性基字后的占位附标可能自带文字系统。
    // 保留当前 run 选定的语言和方向。遇到全中性字素时不向下一字素借用脚本。
    public Script shapingScript(String text, RunFonts run) {
        int cp = text.codePointAt(0);
        var context = script(cp, run);
        int i = Character.charCount(cp);
        if (i == text.length() || specific(context.code())) return context;
        int end = characters(text)[1];
        while (i < end) {
            cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (variationSelector(cp) || Character.getType(cp) == Character.FORMAT) continue;
            var code = system(cp).code();
            if (specific(code)) return new Script(code, context.rtl(), context.tag());
        }
        return context;
    }

    private static boolean specific(String code) {
        return !code.equals("Zyyy") && !code.equals("Zinh") && !code.equals("Zzzz");
    }

    // U+0640 伸展符属于 Common。仅在已有兼容词内继承文字系统，独立横线不改作阿拉伯词。
    public Script joiningScript(int cp, RunFonts run, Script active) {
        if (cp != 0x0640) return letter(cp) ? script(cp, run) : null;
        if (active == null) return null;
        // Script_Extensions(U+0640)，保持可选 ICU 和 JDK 采用同一组文字系统。
        return switch (active.code()) {
            case "Arab", "Syrc", "Mand", "Mani", "Phlp", "Adlm", "Rohg", "Sogd", "Ougr" ->
                    active;
            default -> null;
        };
    }

    public Script script(int cp, RunFonts run) {
        var system = system(cp);
        var langs = run.languages();
        String tag = langs.western();
        if ((letter(cp) || system.rtl() || !run.complex().isEmpty()) && !langs.bidi().isEmpty()) {
            tag = langs.bidi();
        } else if (run.eastAsian(cp) && !langs.eastAsia().isEmpty()) {
            tag = langs.eastAsia();
        }
        return new Script(system.code(), system.rtl(), tag);
    }
}

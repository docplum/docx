package org.docplum.docx.internal.typography.shaping;

import org.docplum.docx.internal.typography.font.FontIndex;
import org.docplum.docx.internal.typography.shaping.GlyphShaper.Position;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout.Script;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import org.apache.fontbox.ttf.TrueTypeFont;

import java.io.Closeable;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** HarfBuzz 仅选形和定位。字体的选择、授权、进宽规则和 PDF 子集仍由渲染器管理。 */
public final class HarfBuzz implements Closeable {
    // 只绑定公开的 C API。无需在消费者的类路径上注册原生库、字体或回调。
    private interface Api extends Library {
        String hb_version_string();
        int hb_version_atleast(int major, int minor, int micro);
        Pointer hb_blob_create_from_file(String path);
        void hb_blob_destroy(Pointer blob);
        Pointer hb_face_create(Pointer blob, int index);
        int hb_face_get_glyph_count(Pointer face);
        int hb_face_get_upem(Pointer face);
        void hb_face_destroy(Pointer face);
        Pointer hb_font_create(Pointer face);
        void hb_ot_font_set_funcs(Pointer font);
        void hb_font_set_scale(Pointer font, int x, int y);
        void hb_font_destroy(Pointer font);
        Pointer hb_language_from_string(String lang, int len);
        int hb_script_from_string(String script, int len);
        void hb_ot_tags_from_script_and_language(int script, Pointer language, int[] ns, int[] scripts,
                                                int[] nl, int[] languages);
        int hb_ot_layout_table_select_script(Pointer face, int table, int n, int[] tags, int[] index, Pointer chosen);
        int hb_ot_layout_script_select_language(Pointer face, int table, int script, int n, int[] tags, int[] index);
        int hb_ot_layout_language_find_feature(Pointer face, int table, int script, int lang, int feature, Pointer index);
        Pointer hb_buffer_create();
        void hb_buffer_add_utf16(Pointer buffer, short[] text, int length, int offset, int count);
        void hb_buffer_set_direction(Pointer buffer, int direction);
        void hb_buffer_set_script(Pointer buffer, int script);
        void hb_buffer_set_language(Pointer buffer, Pointer language);
        void hb_shape(Pointer font, Pointer buffer, int[] features, int count);
        int hb_buffer_allocation_successful(Pointer buffer);
        int hb_buffer_get_length(Pointer buffer);
        Pointer hb_buffer_get_glyph_infos(Pointer buffer, Pointer length);
        Pointer hb_buffer_get_glyph_positions(Pointer buffer, Pointer length);
        void hb_buffer_destroy(Pointer buffer);
    }

    private record Binding(Api api, String version, String warning) {}

    private static Binding load() {
        String reason = "找不到动态库或无法加载";
        try {
            // Maven 下游未引入可选的 JNA 时，JDK 是正常路径。先检查类，不执行 JNA 的原生初始化。
            Class.forName("com.sun.jna.Native", false, HarfBuzz.class.getClassLoader());
            var names = Platform.isMac() ? List.of("harfbuzz", "/opt/homebrew/opt/harfbuzz/lib/libharfbuzz.0.dylib",
                    "/usr/local/opt/harfbuzz/lib/libharfbuzz.0.dylib")
                    : Platform.isWindows() ? List.of("harfbuzz", "libharfbuzz-0") : List.of("harfbuzz", "libharfbuzz.so.0");
            for (String name : names) {
                try {
                    var api = Native.load(name, Api.class, Map.of(Library.OPTION_STRING_ENCODING, StandardCharsets.UTF_8.name()));
                    String version = api.hb_version_string();
                    if (api.hb_version_atleast(2, 0, 0) == 0) {
                        reason = "版本 " + version + " 低于 2.0";
                        continue;
                    }
                    // JNA 延迟解析函数。检查这个代理实际加载的库，避免遇到特定语言才发现缺符号。
                    var library = ((Library.Handler) Proxy.getInvocationHandler(api)).getNativeLibrary();
                    for (var method : Api.class.getDeclaredMethods()) {
                        reason = "版本 " + version + " 缺少 " + method.getName();
                        library.getFunction(method.getName());
                    }
                    return new Binding(api, version, "");
                } catch (UnsatisfiedLinkError ignored) {
                    // 优先尊重 JNA 的部署目录和系统库，再尝试平台常用的运行库名称。
                }
            }
        } catch (ClassNotFoundException absent) {
            return new Binding(null, "", "");
        } catch (LinkageError | RuntimeException unavailable) {
            Throwable cause = unavailable;
            while (cause instanceof ExceptionInInitializerError && cause.getCause() != null) cause = cause.getCause();
            if (cause instanceof IllegalCallerException || cause instanceof SecurityException) reason = "JVM 限制了原生访问";
            else if (cause instanceof UnsatisfiedLinkError || cause instanceof NoClassDefFoundError) reason = "JNA 桥接未能加载";
            else reason = cause.getClass().getSimpleName();
        }
        return new Binding(null, "", "HarfBuzz 不可用，已回退到 JDK 塑形（" + reason + "），地区字形可能不同");
    }

    private static final Binding BINDING = load();
    private static final Api API = BINDING.api();
    public static boolean bridgePresent() { return API != null || !warning().isEmpty(); }
    public static String version() { return BINDING.version(); }
    public static String warning() { return BINDING.warning(); }

    private final Pointer face;
    private final Pointer font;
    private final int glyphCount;
    private final Map<Script, Language> languages = new HashMap<>();

    static HarfBuzz open(FontIndex index, TrueTypeFont source) throws IOException {
        if (API == null) return null;
        int glyphs = source.getNumberOfGlyphs(), units = source.getUnitsPerEm();
        try {
            Pointer blob = API.hb_blob_create_from_file(index.path().toString());
            Pointer face;
            try {
                face = API.hb_face_create(blob, index.faceIndex());
            } finally {
                API.hb_blob_destroy(blob);
            }
            // 以同一文件的原始 TTC 序号选面。不能按过滤后的列表次序或字体名称猜测。
            try {
                if (API.hb_face_get_glyph_count(face) != glyphs || API.hb_face_get_upem(face) != units) return null;
                return new HarfBuzz(face, glyphs);
            } finally {
                API.hb_face_destroy(face);
            }
        } catch (UnsatisfiedLinkError unavailable) {
            return null;
        }
    }

    private HarfBuzz(Pointer face, int glyphCount) {
        this.face = face; // hb_font_create 持有一份 face 的引用。
        this.glyphCount = glyphCount;
        font = API.hb_font_create(face);
        try {
            API.hb_ot_font_set_funcs(font);
            API.hb_font_set_scale(font, 1024000, 1024000);
        } catch (LinkageError | RuntimeException failed) {
            API.hb_font_destroy(font);
            throw failed;
        }
    }

    @Override public void close() { API.hb_font_destroy(font); }

    private static final class Language {
        final int script;
        final Pointer language;
        Boolean localized;

        Language(Script key) {
            script = API.hb_script_from_string(key.code(), -1);
            language = API.hb_language_from_string(key.tag().isEmpty() ? "und" : key.tag(), -1);
        }
    }

    // 常规文字仅当所选 GSUB 语言系统含 locl 时才另行选形。绝大部分正文沿用普通子集和字距。
    boolean localized(Script script) {
        var lang = languages.computeIfAbsent(script, Language::new);
        if (lang.localized != null) return lang.localized;
        int[] scripts = new int[3], tags = new int[3], ns = {scripts.length}, nl = {tags.length};
        int[] s = {0xffff}, l = {0xffff};
        int gsub = tag("GSUB");
        API.hb_ot_tags_from_script_and_language(lang.script, lang.language, ns, scripts, nl, tags);
        API.hb_ot_layout_table_select_script(face, gsub, ns[0], scripts, s, null);
        if (s[0] != 0xffff) API.hb_ot_layout_script_select_language(face, gsub, s[0], nl[0], tags, l);
        lang.localized = s[0] != 0xffff && API.hb_ot_layout_language_find_feature(face, gsub, s[0], l[0],
                tag("locl"), null) != 0;
        return lang.localized;
    }

    private static int tag(String name) {
        return name.charAt(0) << 24 | name.charAt(1) << 16 | name.charAt(2) << 8 | name.charAt(3);
    }

    // hb_feature_t 依次为 tag、开关、起始和结束偏移。只对 PdfLines 交给塑形器的字对启用 kern。
    private static int[] features(String ligatures, boolean thaiLatinFallback, boolean kern) {
        boolean standard = !thaiLatinFallback && (ligatures.equals("all") || ligatures.startsWith("standard"));
        boolean contextual = ligatures.equals("all") || ligatures.contains("Contextual") || ligatures.startsWith("contextual");
        boolean discretionary = ligatures.equals("all") || ligatures.contains("Discretional") || ligatures.startsWith("discretional");
        boolean historical = ligatures.equals("all") || ligatures.contains("Historical") || ligatures.startsWith("historical");
        int[] flags = {tag("kern"), kern ? 1 : 0, 0, -1, tag("liga"), standard ? 1 : 0, 0, -1,
                tag("clig"), contextual ? 1 : 0, 0, -1, tag("dlig"), discretionary ? 1 : 0, 0, -1,
                tag("hlig"), historical ? 1 : 0, 0, -1};
        if (!thaiLatinFallback) return flags;
        // 旧式泰文字体缺 thai 表时，HarfBuzz 可能套用 latn 的 liga 和 rlig，将声调替换为低位字形。
        // Word 此时保留原声调。正常 thai、DFLT 与其他文字的必需连字仍交给字体处理。
        int[] adjusted = java.util.Arrays.copyOf(flags, flags.length + 4);
        adjusted[flags.length] = tag("rlig");
        adjusted[flags.length + 3] = -1;
        return adjusted;
    }

    // cluster 与 Java substring 共用 UTF-16 索引。C 的 uint16_t 不能使用随平台改变宽度的 wchar_t。
    Position[] shape(String text, Script script, boolean rtl, String ligatures, boolean legacyThai, boolean kern) {
        var lang = languages.computeIfAbsent(script, Language::new);
        var buffer = API.hb_buffer_create();
        try {
            var data = new short[text.length()];
            for (int i = 0; i < data.length; i++) data[i] = (short) text.charAt(i);
            API.hb_buffer_add_utf16(buffer, data, data.length, 0, data.length);
            API.hb_buffer_set_direction(buffer, rtl ? 5 : 4);
            API.hb_buffer_set_script(buffer, lang.script);
            API.hb_buffer_set_language(buffer, lang.language);
            int[] flags = features(ligatures, legacyThai, kern);
            API.hb_shape(font, buffer, flags, flags.length / 4);
            int n = API.hb_buffer_get_length(buffer);
            if (n <= 0 || API.hb_buffer_allocation_successful(buffer) == 0) return null;
            // hb_glyph_info_t 和 hb_glyph_position_t 均为五个 32 位字段。复制完再释放 buffer。
            int[] ids = API.hb_buffer_get_glyph_infos(buffer, null).getIntArray(0, Math.multiplyExact(n, 5));
            int[] xy = API.hb_buffer_get_glyph_positions(buffer, null).getIntArray(0, n * 5);
            var result = new Position[n];
            for (int i = 0; i < n; i++) {
                int k = i * 5, gid = ids[k], cluster = ids[k + 2];
                if (gid <= 0 || gid >= glyphCount || cluster < 0 || cluster >= data.length) return null;
                result[i] = new Position(gid, cluster, xy[k] / 1024f, xy[k + 2] / 1024f, -xy[k + 3] / 1024f);
            }
            return result;
        } finally {
            API.hb_buffer_destroy(buffer);
        }
    }
}

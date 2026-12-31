package org.docplum.docx.internal.typography.font;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.docplum.docx.internal.typography.font.FontNames.fontKey;

/** 文档的 altName 在前，调用方的选择依次追加。以原始字族为键，不递归展开后备关系。 */
public record FontFallbacks(Map<String, List<String>> alternatives, Map<String, String> defaults,
                            Map<String, String> families, Set<String> fixedEastAsian) {
    public static String checkedFamily(String family) {
        if (family == null || family.isBlank() || family.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请提供有效的回退字体族名");
        }
        return family.strip();
    }

    public FontFallbacks with(String family, String... fallbacks) {
        String key = fontKey(FontFallbacks.checkedFamily(family));
        if (key.isEmpty() || fallbacks == null || fallbacks.length == 0) {
            throw new IllegalArgumentException("请指定原字体和至少一个后备字体");
        }
        var names = new LinkedHashMap<String, String>();
        for (String name : alternatives.getOrDefault(key, List.of())) addAlternative(names, key, name);
        for (String name : fallbacks) {
            String candidate = FontFallbacks.checkedFamily(name);
            if (fontKey(candidate).isEmpty()) throw new IllegalArgumentException("请指定有效的后备字体");
            addAlternative(names, key, candidate);
        }
        var copy = new HashMap<>(alternatives);
        copy.put(key, List.copyOf(names.values()));
        return new FontFallbacks(Map.copyOf(copy), defaults, families, fixedEastAsian);
    }

    public static void addAlternative(Map<String, String> names, String key, String family) {
        String id = fontKey(family);
        if (!id.isEmpty() && !id.equals(key)) names.putIfAbsent(id, family);
    }

    public List<String> names(String key) {
        return alternatives.getOrDefault(key, List.of());
    }

    // 常规和粗体共用同一符号后备，避免仅因字重而跳到不相干的东亚字族。
    // 仅在原字体、文档替代名、调用方和字族候选均缺字时使用。
    public static String geometricFont(int cp) {
        if (cp >= 0x2610 && cp <= 0x2612) return "Segoe UI Symbol";
        if (cp < 0x25A0 || cp > 0x25FF) return "";
        return cp == 0x25B3 ? "Cambria Math" : "Segoe UI Symbol";
    }

    public String defaultName(String key) {
        return defaults.getOrDefault(key, "");
    }
}

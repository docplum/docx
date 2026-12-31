package org.docplum.docx.internal.ooxml.styles;

import org.docplum.docx.internal.typography.font.FontFallbacks;

import org.w3c.dom.Element;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.docplum.docx.internal.ooxml.Xml.attr;
import static org.docplum.docx.internal.ooxml.Xml.child;
import static org.docplum.docx.internal.ooxml.Xml.children;
import static org.docplum.docx.internal.ooxml.Xml.val;
import static org.docplum.docx.internal.typography.font.FontNames.fontKey;

/** 从 w:fontTable 的替代名、字符集和字族建立文档字体候选。 */
public final class FontTable {
    private FontTable() {}

    public static FontFallbacks read(Element table) {
        var alternatives = new HashMap<String, List<String>>();
        var defaults = new HashMap<String, String>();
        var byFamily = new HashMap<String, String>();
        var families = new HashMap<String, String>();
        var fixedEastAsian = new HashSet<String>();
        for (var entry : children(table)) {
            if (!entry.getLocalName().equals("font")) continue;
            String name = fontKey(attr(entry, "name").strip());
            if (name.isEmpty()) continue;
            var names = new LinkedHashMap<String, String>();
            for (var child : children(entry)) {
                if (!child.getLocalName().equals("altName")) continue;
                for (String value : val(child).split(",")) FontFallbacks.addAlternative(names, name, value.strip());
            }
            if (!names.isEmpty()) alternatives.putIfAbsent(name, List.copyOf(names.values()));
            // 缺少文档替代名时，只根据字体本身声明的字符集和字族补充候选。
            String family = val(child(entry, "family"));
            String charset = val(child(entry, "charset"));
            String pitch = val(child(entry, "pitch"));
            if ("fixed".equals(pitch) && switch (charset) {
                case "80", "81", "82", "86", "88" -> true;
                default -> false;
            }) fixedEastAsian.add(name);
            // 日文变宽的 Gothic 也常写成 modern。仅在字族与字距相矛盾时取 PANOSE 文本族的衬线分类。
            if ("modern".equals(family) && !"fixed".equals(pitch)) {
                family = "80".equals(charset) && "variable".equals(pitch)
                        ? panoseFamily(val(child(entry, "panose1"))) : "auto";
            }
            if (!family.isEmpty()) families.putIfAbsent(name, family);
            if ("80".equals(charset)) {
                if ("roman".equals(family)) defaults.putIfAbsent(name, "Yu Mincho");
                if ("swiss".equals(family)) defaults.putIfAbsent(name, "Yu Gothic");
            }
            if ("86".equals(charset)) defaults.putIfAbsent(name, "微软雅黑");
            if ("81".equals(charset) && "roman".equals(family)) defaults.putIfAbsent(name, "Batang");
            String other = switch (family) {
                case "roman" -> "Cambria";
                case "swiss" -> "Calibri";
                default -> "";
            };
            if (!other.isEmpty() && !name.equals(fontKey(other))) byFamily.putIfAbsent(name, other);
        }
        // 未带 fontTable 的文档也能使用常见的等宽度替代。
        Map.of("Liberation Serif", "Times New Roman", "Liberation Sans", "Arial",
                "Liberation Mono", "Courier New").forEach((a, b) -> {
                    defaults.putIfAbsent(fontKey(a), b);
                    defaults.putIfAbsent(fontKey(b), a);
                });
        defaults.putIfAbsent("times", "Cambria");
        defaults.putIfAbsent("newyork", "Times New Roman");
        defaults.putIfAbsent("courier", "Courier New");
        // 最后再参考字体表声明的衬线或无衬线分类，不覆盖已知的等宽替代及具体字符集偏好。
        byFamily.forEach(defaults::putIfAbsent);
        alternatives.keySet().forEach(defaults::remove);
        return new FontFallbacks(Map.copyOf(alternatives), Map.copyOf(defaults),
                Map.copyOf(families), Set.copyOf(fixedEastAsian));
    }

    // MS-DOC PANOSE。第一字节为 02 时，第二字节 2–10 带衬线，11–15 不带衬线。
    private static String panoseFamily(String panose) {
        if (!panose.matches("020[0-9a-fA-F]{17}")) return "auto";
        int serif = Character.digit(panose.charAt(3), 16);
        return serif < 2 ? "auto" : serif <= 10 ? "roman" : "swiss";
    }
}

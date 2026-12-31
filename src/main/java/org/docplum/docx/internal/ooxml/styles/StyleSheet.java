package org.docplum.docx.internal.ooxml.styles;

import org.docplum.docx.internal.ooxml.fields.HeadingFields;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 本次读取的样式标识、默认项和继承关系。模板与文档各自解析父引用，应用属性时只沿同类型父链。 */
final class StyleSheet {
    private final Map<String, Element> definitions = new HashMap<>();
    private final Map<String, String> defaults = new HashMap<>();
    private final Map<Element, Element> parents = new HashMap<>();
    private final Element originalParagraph;

    StyleSheet(Element root, Element template) {
        for (var style : children(root)) {
            if (!"style".equals(style.getLocalName())) continue;
            String id = id(style);
            if (id.isEmpty()) continue;
            definitions.put(id, style);
            if (List.of("1", "true", "on").contains(attr(style, "default"))) defaults.put(type(style), id);
        }
        // 东亚版式由源文档声明决定。链接模板只覆盖后续属性继承所用的样式。
        originalParagraph = defaultStyle("paragraph");
        if (template != null) StyleTemplate.apply(template, definitions, parents);
        for (var style : definitions.values()) {
            if (style.getOwnerDocument() == root.getOwnerDocument()) link(style, definitions, parents);
        }
    }

    static String type(Element style) {
        return or(attr(style, "type"), "paragraph");
    }

    // 缺少 styleId 时 Word 以原名作键。已有 ID 的样式不另设同名别名。
    static String id(Element style) {
        return or(attr(style, "styleId"), val(child(style, "name")));
    }

    static void link(Element style, Map<String, Element> definitions, Map<Element, Element> parents) {
        var parent = definitions.get(val(child(style, "basedOn")));
        if (parent != null && type(parent).equals(type(style))) parents.put(style, parent);
    }

    Element originalParagraph() { return originalParagraph; }

    Element get(String id) { return definitions.get(id); }

    private Element lookup(String id, String kind) {
        var style = get(id);
        return style != null && kind.equals(type(style)) ? style : null;
    }

    String defaultId(String kind) {
        String id = defaults.get(kind);
        return id != null && lookup(id, kind) != null ? id : "";
    }

    Element defaultStyle(String kind) { return get(defaultId(kind)); }

    // 仅段落和表格的悬空引用使用默认样式。字符和编号引用缺失时不添加任何属性。
    String resolveOrDefault(String id, String kind) {
        return lookup(id, kind) != null ? id : defaultId(kind);
    }

    List<Element> chain(String id, String kind) {
        var style = lookup(id, kind);
        if (style == null) return List.of();
        if (!parents.containsKey(style)) return List.of(style);
        var chain = new ArrayList<Element>();
        var visited = new HashSet<Element>();
        while (style != null && visited.add(style)) {
            chain.add(style);
            style = parents.get(style);
        }
        Collections.reverse(chain);
        return chain;
    }

    String named(String kind, String name) {
        for (var entry : definitions.entrySet()) {
            var style = entry.getValue();
            if (kind.equals(type(style)) && name.equalsIgnoreCase(val(child(style, "name")))) return entry.getKey();
        }
        return "";
    }

    // STYLEREF 要求唯一的内置标题样式。仅有 outlineLvl 的段落不参与。
    String headingId(int level) {
        String result = null;
        for (var entry : definitions.entrySet()) {
            var style = entry.getValue();
            if (!"paragraph".equals(type(style))) continue;
            String name = or(val(child(style, "name")), entry.getKey());
            if (HeadingFields.level(name) != level) continue;
            if (result != null) return null;
            result = entry.getKey();
        }
        return result;
    }
}

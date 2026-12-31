package org.docplum.docx.internal.ooxml.styles;

import org.docplum.docx.internal.ooxml.opc.PackageSource;
import org.docplum.docx.internal.ooxml.opc.WordPackage;

import org.w3c.dom.Element;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 只读调用方指定的样式表。附加模板关系、正文、主题和编号实例都不跨包导入。 */
public final class StyleTemplate {
    private StyleTemplate() {}

    public static Element read(Path path) throws IOException {
        if (!Files.isRegularFile(path)) throw new IOException("找不到指定的本地样式模板 " + path);
        try (var source = PackageSource.open(path)) {
            var file = new WordPackage(source);
            String main = file.mainPart(true);
            Element root = file.optional(main, "styles");
            if (root == null || !"styles".equals(root.getLocalName())
                    || !(W.equals(root.getNamespaceURI()) || STRICT_W.equals(root.getNamespaceURI()))) {
                throw new IOException("缺少有效的 Word 样式表");
            }
            return root;
        } catch (IOException ex) {
            throw new IOException("无法读取样式模板 " + path + "，" + ex.getMessage(), ex);
        }
    }

    private record Key(String type, String name) {
        static Key of(Element style) {
            String type = StyleSheet.type(style);
            String name = val(child(style, "name")).strip().toLowerCase(Locale.ROOT);
            return new Key(type, name);
        }
    }

    static void apply(Element template, Map<String, Element> styles, Map<Element, Element> parents) {
        var definitions = new HashMap<String, Element>();
        var named = new HashMap<Key, Element>();
        var ambiguous = new HashSet<Key>();
        var local = new HashSet<Key>();
        for (var original : styles.values()) {
            var key = Key.of(original);
            if (!local.add(key)) ambiguous.add(key);
        }
        for (var style : children(template)) {
            String id = attr(style, "styleId");
            if (!"style".equals(style.getLocalName()) || id.isBlank()) continue;
            definitions.put(id, style);
            var key = Key.of(style);
            if (!key.name().isEmpty() && named.putIfAbsent(key, style) != null) ambiguous.add(key);
            // numId 在两个包里可能指向完全不同的列表。
            removeNumbering(style);
            for (var condition : children(style)) {
                if ("tblStylePr".equals(condition.getLocalName())) removeNumbering(condition);
            }
        }
        // 在模板自身的 ID 空间解析继承关系，含只在模板中存在的父样式。
        for (var style : definitions.values()) StyleSheet.link(style, definitions, parents);
        styles.replaceAll((id, original) -> {
            var key = Key.of(original);
            var replacement = named.get(key);
            if (replacement == null || ambiguous.contains(key)) return original;
            // 直接更新本次读取的模板节点，让同样匹配到模板的子样式继承本地编号。
            // 父子关系已按模板 ID 解析，编号级别仍用原文样式 ID。
            var ns = replacement.getNamespaceURI();
            replacement.setAttributeNS(ns, "w:styleId", id);
            var list = child(child(original, "pPr"), "numPr");
            if (list != null) {
                var p = child(replacement, "pPr");
                var doc = replacement.getOwnerDocument();
                if (p == null) {
                    p = doc.createElementNS(ns, "w:pPr");
                    replacement.appendChild(p);
                }
                p.appendChild(doc.importNode(list, true));
            }
            return replacement;
        });
    }

    private static void removeNumbering(Element style) {
        var p = child(style, "pPr");
        var list = child(p, "numPr");
        if (list != null) p.removeChild(list);
    }
}

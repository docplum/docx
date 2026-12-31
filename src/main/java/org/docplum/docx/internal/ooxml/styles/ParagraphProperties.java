package org.docplum.docx.internal.ooxml.styles;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.Objects;

import static org.docplum.docx.internal.ooxml.Xml.child;

/** 段落自己的连续 pPr。样式、分节和书签读相同的属性组，恢复正文时也不能把它拆开。 */
public final class ParagraphProperties {
    private ParagraphProperties() {}

    // 仅接受同命名空间的相邻声明，不能跨过文字、修订或书签。
    private static Element next(Element layer) {
        for (var node = layer.getNextSibling(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element e) return "pPr".equals(e.getLocalName())
                    && Objects.equals(layer.getNamespaceURI(), e.getNamespaceURI()) ? e : null;
        }
        return null;
    }

    // 同名属性取最后声明。缩进、间距等需要逐项继承的复合属性交给 Styles.Properties。
    public static Element directProperty(Element paragraph, String name) {
        Element result = null;
        for (var layer = child(paragraph, "pPr"); layer != null; layer = next(layer)) {
            var value = child(layer, name);
            if (value != null) result = value;
        }
        return result;
    }

    static void append(Element paragraph, Styles.Properties target) {
        for (var layer = child(paragraph, "pPr"); layer != null; layer = next(layer)) target.add(layer);
    }

    public static Node firstContent(Element paragraph) {
        var last = child(paragraph, "pPr");
        if (last == null) return paragraph.getFirstChild();
        for (var layer = next(last); layer != null; layer = next(layer)) last = layer;
        return last.getNextSibling();
    }
}

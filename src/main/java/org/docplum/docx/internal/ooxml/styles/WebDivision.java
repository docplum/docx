package org.docplum.docx.internal.ooxml.styles;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** webSettings 中的 div。嵌套左右边距累加，段前后只考虑本次进入或离开的层级。 */
record WebDivision(WebDivision parent, int depth, float left, float right, float top, float bottom) {
    static Map<String, WebDivision> read(Element web, NodeList references) {
        var root = child(web, "divs");
        if (root == null) return Map.of();

        // Word 按 div 引用划分表格范围。同一 div 在表内外复用时也保持同一父子关系。
        var inTable = new HashSet<String>();
        for (int i = 0, n = references.getLength(); i < n; i++) {
            var reference = (Element) references.item(i);
            for (var p = reference.getParentNode(); p instanceof Element; p = p.getParentNode()) {
                if ("tc".equals(p.getLocalName())) {
                    inTable.add(val(reference));
                    break;
                }
            }
        }

        var byId = new HashMap<String, WebDivision>();
        var nodes = root.getElementsByTagNameNS(root.getNamespaceURI(), "div");
        for (int i = 0, n = nodes.getLength(); i < n; i++) {
            var node = (Element) nodes.item(i);
            String id = attr(node, "id");
            if (id.isEmpty()) continue;
            WebDivision parent = null;
            var group = node.getParentNode();
            if ("divsChild".equals(group.getLocalName()) && group.getParentNode() instanceof Element owner) {
                String outer = attr(owner, "id");
                if (!inTable.contains(id) || inTable.contains(outer)) parent = byId.get(outer);
            }
            float left = pt(val(child(node, "marLeft")), 0);
            float right = pt(val(child(node, "marRight")), 0);
            byId.put(id, new WebDivision(parent, parent == null ? 1 : parent.depth + 1,
                    parent == null ? left : left + parent.left, parent == null ? right : right + parent.right,
                    pt(val(child(node, "marTop")), 0), pt(val(child(node, "marBottom")), 0)));
        }
        return byId;
    }

    // 两段共用的祖先不产生额外段距。其余各层与本段同侧的段距取最大值。
    float margin(WebDivision adjacent, boolean before) {
        while (adjacent != null && adjacent.depth > depth) adjacent = adjacent.parent;
        float result = 0;
        for (var current = this; current != null && current != adjacent; current = current.parent) {
            result = Math.max(result, before ? current.top : current.bottom);
            if (adjacent != null && adjacent.depth == current.depth) adjacent = adjacent.parent;
        }
        return result;
    }
}

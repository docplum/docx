package org.docplum.docx.internal.ooxml.fields;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;
import static org.docplum.docx.internal.ooxml.styles.ParagraphProperties.directProperty;

// 普通 REF 只刷新明确的纯文字。先按原始范围取 run，避免排版时移动书签把跨页范围误判为单段。
public final class BookmarkText {
    public record Target(List<Element> runs, boolean paragraphMark) {
        public String text(Styles styles) { return BookmarkText.text(runs, styles); }
    }

    private final Map<String, Target> ranges = new HashMap<>();

    public BookmarkText(Element body) {
        var starts = body.getElementsByTagNameNS(body.getNamespaceURI(), "bookmarkStart");
        if (starts.getLength() == 0) return;
        var repeated = new HashSet<String>();
        var ids = new HashSet<String>();
        for (int i = 0; i < starts.getLength(); i++) {
            String id = attr((Element) starts.item(i), "id");
            if (!ids.add(id)) repeated.add(id);
        }
        var ends = body.getElementsByTagNameNS(body.getNamespaceURI(), "bookmarkEnd");
        ids.clear();
        for (int i = 0; i < ends.getLength(); i++) {
            String id = attr((Element) ends.item(i), "id");
            if (!ids.add(id)) repeated.add(id);
        }
        for (int i = 0; i < starts.getLength(); i++) {
            var start = (Element) starts.item(i);
            String name = attr(start, "name").toLowerCase(Locale.ROOT);
            String id = attr(start, "id");
            if (name.isBlank() || name.equals("_goback")) continue;
            List<Element> runs = ranges.containsKey(name) || id.isEmpty() || repeated.contains(id)
                    ? List.of() : runs(start, body, id);
            ranges.put(name, new Target(runs, start.getParentNode() == body));
        }
    }

    private static List<Element> runs(Element start, Element body, String id) {
        var last = next(start);
        var runs = new ArrayList<Element>();
        if (start.getParentNode() == body) {
            if (last == null) return List.of();
            Element p = last;
            if ("sdt".equals(p.getLocalName())) {
                var props = child(p, "sdtPr");
                var inside = children(child(p, "sdtContent"));
                if (child(props, "text") == null || on(child(props, "showingPlcHdr")) || inside.size() != 1) {
                    return List.of();
                }
                p = Lists.first(inside);
            }
            if (!"p".equals(p.getLocalName())) return List.of();
            for (var node : children(p)) {
                if (!"pPr".equals(node.getLocalName())) runs.add(node);
            }
            last = next(last);
        } else if (start.getParentNode() instanceof Element p && "p".equals(p.getLocalName())
                && p.getParentNode() == body) {
            while (last != null && "r".equals(last.getLocalName())) {
                runs.add(last);
                last = next(last);
            }
        }
        return last != null && "bookmarkEnd".equals(last.getLocalName())
                && body.getNamespaceURI().equals(last.getNamespaceURI()) && id.equals(attr(last, "id"))
                ? runs : List.of();
    }

    private static Element next(Element e) {
        for (Node n = e.getNextSibling(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element el) return el;
        }
        return null;
    }

    public Target target(String name) {
        return ranges.get(name.toLowerCase(Locale.ROOT));
    }

    private static String text(List<Element> runs, Styles styles) {
        if (runs.isEmpty()) return "";
        var p = (Element) Lists.first(runs).getParentNode();
        String paragraph = val(directProperty(p, "pStyle"));
        var value = new StringBuilder();
        TextStyle first = null;
        for (var run : runs) {
            if (!"r".equals(run.getLocalName()) || !p.getNamespaceURI().equals(run.getNamespaceURI())) return "";
            var props = child(run, "rPr");
            var style = styles.text(paragraph, Styles.CellStyle.NONE, props);
            if (style.hidden() || style.webHidden() || first != null && !first.equals(style)
                    || child(props, "eastAsianLayout") != null || child(props, "fitText") != null) return "";
            first = style;
            for (var item : children(run)) {
                if (item == props) continue;
                if (!"t".equals(item.getLocalName()) || !p.getNamespaceURI().equals(item.getNamespaceURI())) return "";
                value.append(runText(item));
            }
        }
        return value.toString();
    }
}

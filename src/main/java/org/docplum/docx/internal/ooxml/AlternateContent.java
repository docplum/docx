package org.docplum.docx.internal.ooxml;

import org.docplum.docx.internal.drawing.geometry.InkDrawing;

import org.w3c.dom.Element;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 按文档顺序选择一条可读分支。需要备用图时，先确定组内主图与备用图的对应关系。 */
final class AlternateContent {
    private Map<Element, Element> previews;

    static Element select(Element parent, Element alternate) {
        var fallback = child(alternate, "Fallback");
        Element first = null;
        for (var choice : children(alternate)) {
            if (!"Choice".equals(choice.getLocalName())) continue;
            if (first == null) first = choice;
            // 隐藏图形不需要解码器，不能因缺少可解码内容而选中可见的备用图。
            if (child(choice, "drawing") != null && children(choice).stream().allMatch(e ->
                    "drawing".equals(e.getLocalName()) && DrawingProperties.hidden(e))) return choice;
            // 外链图片不能抢占本地编号，DrawingML 与 VML 的来源规则和正式读取一致。
            if ("numPicBullet".equals(parent.getLocalName()) || child(choice, "numPicBullet") != null) {
                var fill = child(find(choice, "pic"), "blipFill");
                if (!Drawings.bulletSource(fill).isEmpty() || !rel(find(choice, "imagedata"), "id").isEmpty()) return choice;
            } else if (supported(choice)) return choice;
        }
        // 没有备用时仍尝试展开首项中能识别的部分。
        return fallback != null ? fallback : first;
    }

    private static boolean supported(Element choice) {
        return find(choice, "blip") != null || find(choice, "txbxContent") != null || find(choice, "oMath") != null
                || find(choice, "chart") != null || Drawings.supportsShape(choice) || InkDrawing.supports(choice)
                || diagramFallback(child(choice, "drawing")) != null
                || child(choice, "p") != null || child(choice, "tbl") != null
                || choice.getElementsByTagNameNS(W16SE, "symEx").getLength() > 0;
    }

    private static Element fallback(Element drawing) {
        if (drawing == null || !(drawing.getParentNode() instanceof Element choice)
                || !"Choice".equals(choice.getLocalName()) || !(choice.getParentNode() instanceof Element alternate)
                || !"AlternateContent".equals(alternate.getLocalName())) return null;
        return child(alternate, "Fallback");
    }

    // SmartArt 可切换到包含文字或多幅图的整条备用内容，只在主分支恰为一幅图解时生效。
    static Element diagramFallback(Element drawing) {
        var fallback = fallback(drawing);
        if (fallback == null || children((Element) drawing.getParentNode()).size() != 1) return null;
        var frame = DrawingProperties.frame(drawing);
        var data = child(child(frame, "graphic"), "graphicData");
        return !rel(child(data, "relIds"), "dm").isBlank() && children(data).size() == 1 ? fallback : null;
    }

    Element preview(Element drawing) {
        var fallback = fallback(drawing);
        if (fallback == null) return null;
        if (previews == null) previews = new IdentityHashMap<>();
        if (!previews.containsKey(drawing)) pair((Element) drawing.getParentNode(), fallback);
        var copy = previews.get(drawing);
        return copy == null || DrawingProperties.hidden(copy) ? null : copy;
    }

    private enum Role { PICTURE, CHART, INK, OTHER }

    // 只看图元本身。文本框内的图片不是外框的预览，多个引用也可以共享一个媒体部件。
    private record Member(Element node, Element docPr, Role role, int order) {
        static Member of(Element node, int order) {
            var frame = DrawingProperties.frame(node);
            var graphic = DrawingProperties.graphic(frame);
            Role role = Role.OTHER;
            if ("pict".equals(node.getLocalName())) {
                if (WordReader.previewContent(node).stream().anyMatch(VmlProperties::legacyImage)) role = Role.PICTURE;
            } else if (graphic != null) {
                role = switch (graphic.getLocalName()) {
                    case "chart" -> Role.CHART;
                    case "contentPart" -> Role.INK;
                    default -> child(child(graphic, "blipFill"), "blip") != null ? Role.PICTURE : Role.OTHER;
                };
            }
            return new Member(node, child(frame, "docPr"), role, order);
        }

        boolean accepts(Member copy) {
            return switch (role) {
                case CHART, PICTURE -> copy.role == Role.PICTURE;
                case INK, OTHER -> true;
            };
        }
    }

    // 先按两侧唯一的身份配对，再分配匿名预览。已解码及隐藏的主图同样保留位置。
    private void pair(Element choice, Element fallback) {
        var sources = new ArrayList<Member>();
        for (var e : children(choice)) {
            if ("drawing".equals(e.getLocalName())) sources.add(Member.of(e, sources.size()));
        }
        var copies = new ArrayList<Member>();
        collect(fallback, copies);
        match(sources, copies, "id");
        match(sources, copies, "name");

        var pictures = new ArrayDeque<Member>();
        var vectors = new ArrayDeque<Member>();
        for (var copy : copies) {
            if (copy.role == Role.PICTURE) pictures.addLast(copy);
            else vectors.addLast(copy);
        }
        int charts = 0, ink = 0;
        for (var source : sources) {
            if (source.role == Role.CHART) charts++;
            if (source.role == Role.INK) ink++;
        }
        // 图表只能用图片，墨迹也能用矢量。普通图只在两者都有足够的候选时占用匿名图片。
        for (var source : sources) {
            Member copy;
            switch (source.role) {
                case CHART -> {
                    charts--;
                    copy = pictures.pollFirst();
                }
                case INK -> {
                    ink--;
                    boolean vector = !vectors.isEmpty() && (pictures.size() <= charts
                            || vectors.getFirst().order < pictures.getFirst().order);
                    copy = (vector ? vectors : pictures).pollFirst();
                }
                case PICTURE -> {
                    if (pictures.size() <= charts + Math.max(0, ink - vectors.size())) continue;
                    copy = pictures.removeFirst();
                }
                default -> { continue; }
            }
            previews.put(source.node, copy == null ? null : copy.node);
        }
    }

    private void match(List<Member> sources, List<Member> copies, String attribute) {
        if (copies.isEmpty() || sources.isEmpty()) return;
        var primary = unique(sources, attribute);
        var alternate = unique(copies, attribute);
        copies.removeIf(copy -> {
            String key = attr(copy.docPr, attribute);
            var source = primary.get(key);
            if (source == null || alternate.get(key) != copy || !source.accepts(copy)) return false;
            previews.put(source.node, copy.node);
            return true;
        });
        sources.removeIf(source -> previews.containsKey(source.node));
    }

    private static Map<String, Member> unique(List<Member> items, String attribute) {
        var result = new HashMap<String, Member>();
        for (var item : items) {
            String key = attr(item.docPr, attribute);
            if (!key.isBlank()) result.put(key, result.containsKey(key) ? null : item);
        }
        return result;
    }

    private static void collect(Element parent, List<Member> result) {
        for (var item : WordReader.previewContent(parent)) {
            switch (item.getLocalName()) {
                case "drawing", "pict" -> result.add(Member.of(item, result.size()));
                case "r", "p" -> collect(item, result);
            }
        }
    }
}

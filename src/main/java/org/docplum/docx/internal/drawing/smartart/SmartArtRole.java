package org.docplum.docx.internal.drawing.smartart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.ooxml.DrawingProperties;
import org.docplum.docx.internal.ooxml.DrawingText;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 仅用于无绘图缓存的 SmartArt。一个数据点可能关联背景、前景、图像和多组文字。 */
record SmartArtRole(Element point, Element definition, Element quickStyle, String fill, float alpha, String line, String ink) {
    static final SmartArtRole NONE = new SmartArtRole(null, null, null, "", 1, "", "");

    static Map<String, SmartArtRole> read(Element model, Element layout, Element colors, Element quick, Styles styles) {
        var definitions = new HashMap<String, Element>();
        if (layout != null) {
            var list = layout.getElementsByTagNameNS("*", "layoutNode");
            for (int i = 0; i < list.getLength(); i++) {
                var node = (Element) list.item(i);
                definitions.putIfAbsent(attr(node, "name"), node);
            }
        }
        var quickStyles = new HashMap<String, Element>();
        for (var label : children(quick)) {
            var style = child(label, "style");
            if (style != null) quickStyles.put(attr(label, "name"), style);
        }
        var opacity = new HashMap<String, Opacity>();
        for (var label : children(colors)) {
            var list = child(label, "fillClrLst");
            var values = children(list).stream()
                    .map(c -> (float) Numbers.clamp(Styles.fraction(val(child(c, "alpha")), 1), 0, 1)).toList();
            if (!values.isEmpty()) opacity.put(attr(label, "name"), new Opacity(attr(list, "meth"), values));
        }
        var fills = DrawingText.colors(model, colors, null, styles, "fillClrLst");
        var lines = DrawingText.colors(model, colors, null, styles, "linClrLst");
        var inks = DrawingText.colors(model, colors, layout, styles);
        var roles = new HashMap<String, SmartArtRole>();
        for (var point : children(child(model, "ptLst"))) {
            if (!"pres".equals(attr(point, "type"))) continue;
            var props = child(point, "prSet");
            String id = attr(point, "modelId"), label = attr(props, "presStyleLbl");
            var palette = opacity.get(label);
            var shape = child(point, "spPr");
            var solid = child(shape, "solidFill");
            String fill = styles.drawingColor(solid, fills.getOrDefault(id, ""));
            float alpha = palette == null ? 1 : palette.at(props);
            if (child(shape, "noFill") != null) alpha = 0;
            roles.put(id, new SmartArtRole(point, definitions.get(attr(props, "presName")), quickStyles.get(label),
                    fill, DrawingPaint.opacity(solid, alpha), lines.getOrDefault(id, ""), inks.getOrDefault(id, "")));
        }
        return roles;
    }

    // 与 DrawingText 的色标分段相同。透明度单独插值，避免在不透明白底上预混，遮住下面的图层。
    private record Opacity(String method, List<Float> values) {
        float at(Element props) {
            int index = number(attr(props, "presStyleIdx"), 0);
            int count = number(attr(props, "presStyleCnt"), 1);
            if (index <= 0 || values.size() == 1) return Lists.first(values);
            if (method.equals("repeat")) return values.get(index % values.size());
            if (count <= 1) return Lists.first(values);
            double i = Math.min(index, count - 1);
            double progress = method.equals("cycle") ? 2 * Math.min(i, count - i) / count : i / (count - 1);
            double at = progress * (values.size() - 1);
            int start = (int) at;
            float a = values.get(start);
            return start == values.size() - 1 ? a : (float) (a + (values.get(start + 1) - a) * (at - start));
        }
    }

    Element reference(String type) {
        var ref = child(child(child(point, "prSet"), "style"), type);
        return ref != null ? ref : child(quickStyle, type);
    }

    Model.Edge edge(Styles styles, Element properties, float width, String fallback) {
        var edge = child(properties, "ln");
        if (edge == null) edge = child(child(point, "spPr"), "ln");
        var ref = reference("lnRef");
        if (ref != null) width = styles.themeLineWidth(ref);
        if (child(edge, "noFill") != null) width = 0;
        else if (!attr(edge, "w").isEmpty()) width = number(attr(edge, "w"), 0) / 12700f;
        String color = styles.drawingColor(child(edge, "solidFill"), or(line, fallback));
        return new Model.Edge(color.isEmpty() ? 0 : Math.max(0, width), or(color, "000000"));
    }

    Gradient gradient(Styles styles, Element properties, String placeholder) {
        var shape = child(point, "spPr");
        if (child(properties, "gradFill") != null) return DrawingProperties.gradient(styles, properties, placeholder);
        if (child(properties, "solidFill") != null || child(properties, "noFill") != null) return null;
        if (child(shape, "gradFill") != null) return DrawingProperties.gradient(styles, shape, placeholder);
        if (child(shape, "solidFill") != null || child(shape, "noFill") != null) return null;
        var theme = styles.themeFill(number(attr(reference("fillRef"), "idx"), 0));
        return theme != null && "gradFill".equals(theme.getLocalName())
                ? DrawingProperties.gradient(styles, shape, placeholder, theme) : null;
    }

    Element preset() {
        return child(child(point, "spPr"), "prstGeom");
    }

    Element shape(boolean reverse) {
        var shape = child(definition, "shape");
        if (shape != null) return shape;
        var choose = child(definition, "choose");
        var condition = child(choose, "if");
        if (!"dir".equals(attr(condition, "arg")) || !"equ".equals(attr(condition, "op"))) return null;
        return child(reverse == val(condition).equals("rev") ? condition : child(choose, "else"), "shape");
    }

    boolean hidden(boolean reverse) {
        return enabled(attr(shape(reverse), "hideGeom"));
    }

    // 布局的调节点与间距使用小数比例，a:prstGeom 则使用整数调节点。
    private static float factor(String raw) {
        try {
            float value = Float.parseFloat(raw);
            return value >= 0 && value <= 1 ? value : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    void corner(Map<String, Integer> adjustments, boolean reverse) {
        var radius = child(child(shape(reverse), "adjLst"), "adj");
        if (!"1".equals(attr(radius, "idx"))) return;
        float value = factor(val(radius));
        if (value >= 0) adjustments.putIfAbsent("adj", Math.round(value * 100000));
    }

    float horizontalMargin() {
        for (var rule : children(child(definition, "constrLst"))) {
            if ("lMarg".equals(attr(rule, "type")) && "primFontSz".equals(attr(rule, "refType"))) {
                return Math.max(0, factor(attr(rule, "fact")));
            }
        }
        return 0;
    }

    boolean bullet(int level) {
        var setting = child(child(child(point, "prSet"), "presLayoutVars"), "bulletEnabled");
        if (setting == null) setting = child(child(definition, "varLst"), "bulletEnabled");
        if (!on(setting)) return false;
        for (var param : children(child(definition, "alg"))) {
            if (attr(param, "type").equals("stBulletLvl")) return number(val(param), Integer.MAX_VALUE) <= level;
        }
        return false;
    }
}

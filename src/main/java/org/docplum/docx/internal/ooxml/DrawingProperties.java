package org.docplum.docx.internal.ooxml;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Orientation;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Model.Shadow;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.model.drawing.Gradient.Stop;
import org.docplum.docx.internal.ooxml.styles.Styles;
import org.docplum.docx.internal.ooxml.styles.Styles.DrawingTheme;

import org.w3c.dom.Element;

import java.util.List;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 多种 DrawingML 对象共享的尺寸、旋转、渐变及阴影属性。 */
public final class DrawingProperties {
    private DrawingProperties() {}

    static Element frame(Element drawing) {
        var anchor = child(drawing, "anchor");
        return anchor == null ? child(drawing, "inline") : anchor;
    }

    static Element graphic(Element frame) {
        var data = child(child(frame, "graphic"), "graphicData");
        if (data == null) return null;
        for (var node = data.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element e) return e;
        }
        return null;
    }

    // 只读本图元的非可视属性。子图元的可见性、链接和说明均不属于外框。
    static Element nonVisual(Element node) {
        var properties = child(node, "cNvPr");
        if (properties == null) properties = child(child(node, "nvPicPr"), "cNvPr");
        if (properties == null) properties = child(child(node, "nvSpPr"), "cNvPr");
        if (properties == null) properties = child(child(node, "nvGrpSpPr"), "cNvPr");
        return properties;
    }

    static boolean hidden(Element node) {
        if ("drawing".equals(node.getLocalName())) {
            var frame = frame(node);
            if (enabled(attr(child(frame, "docPr"), "hidden"))) return true;
            node = graphic(frame);
        }
        return enabled(attr(nonVisual(node), "hidden"));
    }

    public static float emu(Element e, String key) {
        return number(attr(e, key), 0) / 12700f;
    }

    static Orientation orientation(Element props) {
        return matrixTurn(child(props, "xfrm"));
    }

    static Orientation matrixTurn(Element matrix) {
        return new Orientation(Math.floorMod(number(attr(matrix, "rot"), 0), 21600000) / 60000f,
                enabled(attr(matrix, "flipH")), enabled(attr(matrix, "flipV")));
    }

    public static Gradient gradient(Styles styles, Element props, String placeholder) {
        return gradient(styles.drawingTheme(), props, placeholder);
    }

    public static Gradient gradient(DrawingTheme theme, Element props, String placeholder) {
        return gradient(theme, props, placeholder, child(props, "gradFill"), orientation(props), false);
    }

    public static Gradient gradient(Styles styles, Element props, String placeholder, Element fill) {
        return gradient(styles.drawingTheme(), props, placeholder, fill, orientation(props), false);
    }

    static Gradient gradient(DrawingTheme styles, Element props, String placeholder, Element fill,
                             Orientation turn, boolean picture) {
        var direction = child(fill, "lin");
        var path = child(fill, "path");
        Point focus = null;
        Insets rect = null;
        if (path != null) {
            var target = child(path, "fillToRect");
            String mode = or(attr(path, "path"), "rect");
            if ("shape".equals(mode)) {
                // 椭圆、矩形按本身的轮廓插值。任意复杂路径取外接矩形，仍按实际轮廓裁切。
                String preset = attr(child(props, "prstGeom"), "prst");
                mode = "ellipse".equals(preset) ? "circle" : "rect";
            }
            if ("circle".equals(mode)) {
                focus = new Point(focus(target, "l", "r"), focus(target, "t", "b"));
            } else if ("rect".equals(mode)) {
                rect = new Insets(gradientInset(target, "t"), gradientInset(target, "r"),
                        gradientInset(target, "b"), gradientInset(target, "l"));
                if (rect.left() + rect.right() > 1 || rect.top() + rect.bottom() > 1) return null;
            } else return null;
        } else if (direction == null) return null;
        var steps = new java.util.TreeMap<Integer, Stop>();
        for (var point : children(child(fill, "gsLst"))) {
            int position = (int) Math.round(Numbers.clamp(Styles.fraction(attr(point, "pos")), 0, 1) * 100000);
            String color = styles.drawingColor(point, placeholder);
            if (color.isEmpty()) continue;
            float alpha = W14.equals(point.getNamespaceURI()) ? TextEffects.opacity(point) : DrawingPaint.opacity(point, 1);
            steps.put(position, new Stop(position / 100000f, color, alpha));
        }
        if (steps.size() < 2) return null;
        steps.putIfAbsent(0, steps.firstEntry().getValue().at(0));
        steps.putIfAbsent(100000, steps.lastEntry().getValue().at(1));
        float angle = number(attr(direction, "ang"), 0) / 60000f;
        if (path != null) return new Gradient(angle, focus, List.copyOf(steps.values()), rect);
        boolean fixed = !enabled(or(attr(fill, "rotWithShape"), "1"));
        // 形状的翻转已写入轮廓，图片则由绘制矩阵翻转。只补齐渐变参照系与绘制矩阵相差的反射。
        boolean mirror = picture ? fixed : !fixed;
        var plane = new Orientation(fixed ? turn.degrees() : 0, mirror && turn.flipH(), mirror && turn.flipV());
        return new Gradient(angle, null, List.copyOf(steps.values()), null, enabled(attr(direction, "scaled")), plane);
    }

    private static float gradientInset(Element rect, String side) {
        return (float) Numbers.clamp(Styles.fraction(attr(rect, side)), 0, 1);
    }

    private static float focus(Element rect, String low, String high) {
        return .5f + number(attr(rect, low), 0) / 200000f - number(attr(rect, high), 0) / 200000f;
    }

    public static Shadow shadow(Styles styles, Element sh) {
        return shadow(styles.drawingTheme(), sh, null);
    }

    public static Shadow shadow(DrawingTheme theme, Element sh) {
        return shadow(theme, sh, null);
    }

    static Shadow shadow(Styles styles, Element sh, Orientation turn) {
        return shadow(styles.drawingTheme(), sh, turn);
    }

    private static Shadow shadow(DrawingTheme styles, Element sh, Orientation turn) {
        if (sh == null) return null;
        float dist = emu(sh, "dist");
        double angle = Math.toRadians(number(attr(sh, "dir"), 0) / 60000d);
        if (turn != null && turn.changed()) {
            // 形状轮廓已镜像，投影和轮廓会一起旋转。固定页面方向的投影先抵消该旋转。
            if (!attr(sh, "rotWithShape").isEmpty() && !enabled(attr(sh, "rotWithShape"))) {
                angle -= Math.toRadians(turn.degrees());
            } else {
                if (turn.flipH()) angle = Math.PI - angle;
                if (turn.flipV()) angle = -angle;
            }
        }
        float alpha = W14.equals(sh.getNamespaceURI()) ? TextEffects.opacity(sh) : DrawingPaint.opacity(sh, 1);
        var align = or(attr(sh, "algn"), "b");
        float x = align.endsWith("l") ? 0 : align.endsWith("r") && !align.equals("ctr") ? 1 : .5f;
        float y = align.startsWith("t") ? 0 : align.startsWith("b") ? 1 : .5f;
        // 普通 DrawingML 默认不缩放。w14 的无缩放、无对齐阴影是字内阴影，不应撑高行框。
        boolean text = W14.equals(sh.getNamespaceURI());
        float sx = number(attr(sh, "sx"), text ? 0 : 100000) / 100000f;
        float sy = number(attr(sh, "sy"), text ? 0 : 100000) / 100000f;
        boolean inner = text && sx == 0 && sy == 0 && "none".equals(or(attr(sh, "algn"), "none"));
        if (alpha == 0 || !inner && (sx == 0 || sy == 0)) return null;
        return new Shadow((float) (dist * Math.cos(angle)), (float) (dist * Math.sin(angle)),
                Math.max(0, emu(sh, "blurRad")), styles.drawingColor(sh, "000000"), alpha, sx, sy, new Point(x, y));
    }
}

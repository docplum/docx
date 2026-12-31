package org.docplum.docx.internal.drawing.effects;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.model.Model.Shadow;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.ooxml.DrawingProperties;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;

import static org.docplum.docx.internal.ooxml.DrawingProperties.emu;
import static org.docplum.docx.internal.ooxml.Xml.*;

/** Word 2010 文字效果。可见文字只绘制一次，效果不参与文字宽度计算。 */
public record TextEffects(String color, Gradient gradient, float opacity, Pen outline,
                          Glow glow, Shadow shadow, float shear, Reflection reflection, Relief relief, float above, float below,
                          ShapeUnits shapeUnits) {
    // w14 的普通文字效果随字号变化，艺术字则按变形后的图形坐标绘制，保留原始磅数。
    private record ShapeUnits(Glow glow, Shadow shadow, Reflection reflection) {}

    public TextEffects warped() {
        if (shapeUnits == null) return this;
        return new TextEffects(color, gradient, opacity, outline, shapeUnits.glow, shapeUnits.shadow, shear,
                shapeUnits.reflection, relief, 0, 0, null);
    }

    public record Pen(float width, String color, Gradient gradient, float opacity, String dash, String cap, boolean doubleLine) {
        public boolean patterned() { return gradient != null || doubleLine || !dash.isEmpty() && !dash.equals("solid"); }
    }
    public record Glow(String color, float radius, float opacity) {}
    public record Relief(Pen contour, float width, float height, boolean metal, Scene scene) {}
    public Scene scene() { return relief == null ? null : relief.scene(); }

    // 预设相机用正面的缩放和背面相对位移近似，保持正文排版宽度及可选文字。
    public record Scene(float sx, float sy, float dx, float dy, String side, double light) {
        static Scene read(Styles styles, Element view, Element depth) {
            var camera = child(view, "camera");
            if (camera == null || child(camera, "rot") != null) return null;
            int x = 0, y = 0;
            switch (attr(camera, "prst")) {
                case "perspectiveLeft" -> x = 1;
                case "perspectiveRight" -> x = -1;
                case "perspectiveAbove" -> y = 1;
                case "perspectiveBelow" -> y = -1;
                case "perspectiveFront", "orthographicFront" -> { }
                default -> { return null; }
            }
            var lamp = child(view, "lightRig");
            // 用预设斜视角的近似值压缩字面，深度按文档中的磅值投影。
            double angle = Math.toRadians(20);
            float sx = (float) Math.cos(angle * x), sy = (float) Math.cos(angle * y);
            float shift = Math.max(0, emu(depth, "extrusionH")) * (float) Math.sin(angle);
            String base = styles.drawingColor(child(depth, "extrusionClr"), "000000");
            String side = Shape3D.sideColor(lamp, attr(depth, "prstMaterial"), base, x, y, angle);
            return new Scene(sx, sy, x * shift / sx, -y * shift / sy, side, Shape3D.direction(lamp));
        }
    }
    public Pen edge() { return relief != null && relief.contour() != null ? relief.contour() : outline; }
    public boolean beveled() { return relief != null && relief.width() > 0 && relief.height() > 0 && opacity > 0; }
    public boolean innerShadow() { return shadow != null && shadow.scaleX() == 0 && shadow.scaleY() == 0; }
    public record Reflection(float gap, float blur, float start, float end, float startAlpha, float endAlpha) {}

    public static TextEffects read(Styles styles, Styles.Properties props, float size, Element body) {
        var fill = props.effect("textFill");
        var line = props.effect("textOutline");
        var halo = props.effect("glow");
        var shade = props.effect("shadow");
        var mirror = props.effect("reflection");
        var depth = props.effect("props3d");
        var view = props.effect("scene3d");
        if (view == null) view = child(body, "scene3d");
        if (fill == null && line == null && halo == null && shade == null && mirror == null && depth == null && view == null) return null;
        Relief relief = null;
        if (depth != null || view != null) {
            float edge = emu(depth, "contourW");
            var contour = edge > 0 ? new Pen(edge, styles.drawingColor(child(depth, "contourClr"), "000000"),
                    null, 1, "", "", false) : null;
            var bevel = child(depth, "bevelT");
            float w = emu(bevel, "w"), h = emu(bevel, "h");
            var scene = Scene.read(styles, view, depth);
            if (contour != null || w > 0 && h > 0 || scene != null) {
                relief = new Relief(contour, w, h, "metal".equals(attr(depth, "prstMaterial")), scene);
            }
        }

        boolean hollow = child(fill, "noFill") != null;
        String color = styles.drawingColor(child(fill, "solidFill"), "");
        var gradient = DrawingProperties.gradient(styles, fill, "");
        var outlineGradient = DrawingProperties.gradient(styles, line, "");
        String stroke = styles.drawingColor(child(line, "solidFill"), "");
        if (outlineGradient != null) stroke = Lists.first(outlineGradient.stops()).color();
        float pen = emu(line, "w");
        var outline = pen > 0 && !stroke.isEmpty() ? new Pen(pen, stroke, outlineGradient, opacity(line),
                val(child(line, "prstDash")), attr(line, "cap"), "dbl".equals(attr(line, "cmpd"))) : null;

        // 根据同一组字形在 4–120 磅下的 Word 输出估算。发光和阴影随字号非线性缩放。
        float scale = (float) Math.pow(size / 72, .7);
        float points = Math.max(0, emu(halo, "rad")) * .75f;
        float radius = points * scale;
        float opacity = opacity(halo);
        Glow glow = radius > 0 && opacity > 0 ? new Glow(styles.drawingColor(halo, "000000"), radius, opacity) : null;
        float above = glow == null ? 0 : radius;
        float below = above;
        float shear = 0;
        var raw = DrawingProperties.shadow(styles, shade);
        var shadow = raw;
        if (shadow != null) {
            // 内阴影的方向指向字内变暗的一边，需反向平移用来扣除的蒙版。
            // 用 24、48、72 磅直笔画实测，内阴影宽度随字号成比例变化。
            boolean inner = shadow.scaleX() == 0 && shadow.scaleY() == 0;
            float offset = inner ? -size / 108 : scale;
            float dx = shadow.dx() * offset, blur = shadow.blur() * (inner ? size / 72 : scale);
            if (body != null && shadow.scaleX() > 0 && shadow.origin().x() == 0 && dx < 0) {
                // 左侧投影随阴影一起缩放，缩放前的外缘包含模糊半径。
                dx += (1 - shadow.scaleX()) * (blur - dx);
            }
            shadow = new Shadow(dx, shadow.dy() * offset, blur,
                    shadow.color(), shadow.opacity(), shadow.scaleX(), shadow.scaleY(), shadow.origin());
            shear = (float) Math.tan(Math.toRadians(number(attr(shade, "kx"), 0) / 60000d));
            if (shadow.scaleY() != 0) {
                float h = size * 1.22f;
                float top = shadow.top(h);
                float margin = shadow.blur() - top;
                if (body != null && margin > 0 && shadow.scaleY() > 0 && shadow.scaleY() < 1) {
                    // 文本框上沿取发光与投影两者的并集，投影里的发光随投影一起缩放。
                    above = Math.max(above, margin + above * shadow.scaleY());
                } else above += Math.max(0, margin);
                below += Math.max(0, shadow.blur() + top + h * (Math.abs(shadow.scaleY()) - 1));
            }
        }
        Reflection reflection = null, rawMirror = null;
        if (mirror != null && number(attr(mirror, "sy"), -100000) < 0) {
            // Word 文字倒影的偏移以字号为参照，测得每磅偏移约等于 0.071 em。
            float distance = Math.max(0, emu(mirror, "dist"));
            float radiusPt = Math.max(0, emu(mirror, "blurRad"));
            rawMirror = mirror(mirror, distance, radiusPt);
            float gap = distance * size * .0707f;
            reflection = mirror(mirror, gap, radiusPt * scale);
            if (reflection != null) {
                below = Math.max(below, gap + size * .21f);
            }
        }
        if (!hollow && color.isEmpty() && gradient == null && outline == null && glow == null
                && shadow == null && reflection == null && relief == null) return null;
        var units = glow == null && raw == null && rawMirror == null ? null : new ShapeUnits(
                glow == null ? null : new Glow(glow.color, points * .9f, opacity), raw, rawMirror);
        return new TextEffects(color, gradient, hollow ? 0 : opacity(fill), outline,
                glow, shadow, shear, reflection, relief, above, below, units);
    }

    public static Reflection mirror(Element spec, float gap, float blur) {
        if (spec == null || number(attr(spec, "sy"), -100000) >= 0) return null;
        float start = percentage(spec, "stPos", 0);
        float end = percentage(spec, "endPos", 100000);
        float alpha = percentage(spec, "stA", 100000);
        float last = percentage(spec, "endA", 0);
        return end > start && (alpha > 0 || last > 0) ? new Reflection(gap, blur, start, end, alpha, last) : null;
    }

    // a:rPr 的描边、填色与阴影以图形单位保存。这里的 alpha 直接表示不透明度。
    public static TextEffects drawing(Styles styles, Element props, TextEffects inherited) {
        var line = child(props, "ln");
        var effects = child(props, "effectLst");
        var solid = child(props, "solidFill");
        boolean hollow = child(props, "noFill") != null;
        if (line == null && effects == null && solid == null && !hollow) return inherited;
        Pen pen = inherited == null ? null : inherited.edge();
        if (line != null) {
            float weight = emu(line, "w");
            String ink = styles.drawingColor(child(line, "solidFill"), "");
            pen = weight > 0 && !ink.isEmpty() ? new Pen(weight, ink, null, DrawingPaint.opacity(child(line, "solidFill"), 1),
                    val(child(line, "prstDash")), attr(line, "cap"), "dbl".equals(attr(line, "cmpd"))) : null;
        }
        Shadow shadow = effects == null && inherited != null ? inherited.shadow()
                : DrawingProperties.shadow(styles, child(effects, "outerShdw"));
        float alpha = hollow ? 0 : solid == null && inherited != null ? inherited.opacity() : DrawingPaint.opacity(solid, 1);
        var spec = child(effects, "reflection");
        var reflection = effects == null && inherited != null ? inherited.reflection()
                : mirror(spec, Math.max(0, emu(spec, "dist")), Math.max(0, emu(spec, "blurRad")));
        if (pen == null && shadow == null && reflection == null && alpha == 1) return null;
        return new TextEffects("", null, alpha, pen, null, shadow, 0, reflection, null, 0, 0, null);
    }

    // w14 文字效果中的 alpha 表示透明度。普通 DrawingML 填充仍按不透明度处理。
    public static float opacity(Element e) {
        // 渐变透明度逐站读取，不能用第一站替代整段的透明度。
        if (child(e, "gradFill") != null) return 1;
        return 1 - percentage(find(e, "alpha"), "val", 0);
    }

    private static float percentage(Element e, String key, int fallback) {
        return Numbers.clamp(number(attr(e, key), fallback) / 100000f, 0, 1);
    }
}

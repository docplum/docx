package org.docplum.docx.internal.drawing.image;

import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.drawing.effects.Shape3D;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.model.Model.Component;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;

import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.ooxml.DrawingProperties.emu;
import static org.docplum.docx.internal.ooxml.Xml.attr;
import static org.docplum.docx.internal.ooxml.Xml.child;
import static org.docplum.docx.internal.ooxml.Xml.number;

/** isometricRightUp 图片正面保留透明度，不能按不透明立体形状剔除内壁或封底。 */
record IsometricPicture(float depth, List<String> sideColors) {
    static IsometricPicture read(Picture pic, Styles styles, Element props) {
        var scene = child(props, "scene3d");
        var camera = child(scene, "camera");
        var model = child(props, "sp3d");
        var ink = child(model, "extrusionClr");
        var material = attr(model, "prstMaterial");
        float depth = emu(model, "extrusionH");
        String base = styles.drawingColor(ink, "");
        if (depth <= 0 || base.isEmpty() || DrawingPaint.opacity(ink, 1) != 1 || emu(model, "z") != 0
                || !material.isEmpty() && !material.equals("warmMatte") || pic.frame().sides() != null
                || child(camera, "rot") != null || number(attr(camera, "zoom"), 100000) != 100000
                || child(model, "bevelT") != null || child(model, "bevelB") != null || emu(model, "contourW") > 0
                || !"rect".equals(attr(child(props, "prstGeom"), "prst"))) return null;
        var lamp = child(scene, "lightRig");
        return new IsometricPicture(depth, List.of(
                Shape3D.sideColor(lamp, material, base, 0, 1, 0),
                Shape3D.sideColor(lamp, material, base, 1, 0, 0),
                Shape3D.sideColor(lamp, material, base, 0, 1, Math.acos(Math.sqrt(2d / 3))),
                Shape3D.sideColor(lamp, material, base, -1, 0, 0)));
    }

    Drawing project(Picture pic, BufferedImage source, float radius, int color, float opacity) throws IOException {
        float w = pic.width(), h = pic.height();
        // 等轴测投影，绕 Y 轴转 -45°，再绕 X 轴转 asin(1/√3)。保持版面原图心不变。
        double a = Math.sqrt(.5), b = Math.sqrt(2d / 3), c = Math.sqrt(1d / 6);
        var view = new AffineTransform(a, -c, 0, b, w * (1 - a) / 2, (h * (1 - b) + w * c) / 2);
        var layers = new ArrayList<Component>();
        float dx = -(float) a * depth, dy = -(float) c * depth;
        var surface = new Rectangle2D.Float(0, 0, w, h);
        var front = map(pic, source, view, surface, 0, 0);
        if (front == null) return null;
        if (radius > 0) {
            // 发光源是正投影前的透明轮廓。挤出后光晕跟随后侧平面，侧壁本身不发光。
            float scale = Math.min(4, 1440 / (Math.max(w, h) + 2 * radius));
            var baseImage = PictureEffects.padded(source, Math.max(1, Math.round(w * scale)),
                    Math.max(1, Math.round(h * scale)), Math.round(radius * scale));
            var halo = PictureEffects.glow(baseImage, radius * scale, color, opacity);
            var box = new Rectangle2D.Float(-radius, -radius, w + 2 * radius, h + 2 * radius);
            layers.add(map(null, halo, view, box, dx, dy));
        }
        float[] q = {0, 0, w, 0, w, h, 0, h};
        view.transform(q, 0, q, 0, 4);
        var sides = new ArrayList<Figure>();
        for (int i = 0; i < q.length; i += 2) {
            int j = (i + 2) % q.length;
            var path = ShapePath.polygon(q[i], q[i + 1], q[j], q[j + 1],
                    q[j] + dx, q[j + 1] + dy, q[i] + dx, q[i + 1] + dy);
            // 顺时针四面。侧壁沿用现有灯光近似，朝上的底部内壁也接受正面光。
            sides.add(new Figure(path, sideColors.get(i / 2), "", 0));
        }
        var path = new ShapePath(w, h, List.of(), Insets.ZERO, "", List.copyOf(sides));
        layers.add(new Component(0, 0, new Shape("custom", w, h, "", new Edge(0, ""), null, null,
                null, null, path, pic.orientation(), Insets.ZERO)));
        layers.add(front);
        return new Group(w, h, List.copyOf(layers), pic.anchor(), pic.effect());
    }

    // pic 为 null 时只投影光晕。正面如需降低原图采样尺寸，就退回未投影的原图。
    private static Component map(Picture pic, BufferedImage source, AffineTransform view, Rectangle2D.Float box,
                                 float dx, float dy) throws IOException {
        var bounds = view.createTransformedShape(box).getBounds2D();
        float x = (float) bounds.getX(), y = (float) bounds.getY();
        float width = (float) bounds.getWidth(), height = (float) bounds.getHeight();
        float density = Math.max(4, Math.max(source.getWidth() / width, source.getHeight() / height));
        float scale = Math.min(density, 1440 / Math.max(width, height));
        int nx = Math.max(1, Math.round(width * scale)), ny = Math.max(1, Math.round(height * scale));
        if (pic != null && (nx < source.getWidth() || ny < source.getHeight())) return null;
        var image = new BufferedImage(nx, ny, BufferedImage.TYPE_INT_ARGB_PRE);
        var painter = image.createGraphics();
        try {
            painter.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            painter.scale(nx / (double) width, ny / (double) height);
            painter.translate(-x, -y);
            painter.transform(view);
            painter.translate(box.x, box.y);
            painter.scale(box.width / source.getWidth(), box.height / source.getHeight());
            painter.drawImage(source, 0, 0, null);
        } finally {
            painter.dispose();
        }
        if (pic == null) return PictureEffects.layer(image, x + dx, y + dy, width, height, 1, false);
        return new Component(x, y, new Picture(PictureRegion.png(image), width, height, pic.alt(), pic.link(),
                Insets.ZERO, null, null, pic.orientation(), "", null, pic.frame()));
    }
}

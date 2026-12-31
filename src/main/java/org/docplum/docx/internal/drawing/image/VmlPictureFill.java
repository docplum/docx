package org.docplum.docx.internal.drawing.image;

import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.drawing.geometry.VmlGeometry;
import org.docplum.docx.internal.model.Model.Component;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.drawing.PictureFrame;
import org.docplum.docx.internal.ooxml.VmlProperties;
import org.docplum.docx.internal.ooxml.opc.WordPackage;

import org.w3c.dom.Element;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** v:fill type="frame" 是形状内的图片。只对填充层应用透明度，保留原轮廓、描边和锚点。 */
public final class VmlPictureFill {
    private VmlPictureFill() {}

    public static Drawing apply(Element owner, Shape shape, WordPackage file, String part, String link) {
        var fill = child(owner, "fill");
        if (shape.fill().isEmpty() || !"frame".equals(attr(fill, "type"))) return shape;
        var path = ShapePath.shadowPath(shape);
        float alpha = path.paint().fillAlpha();
        if (alpha == 0) return shape;
        var turn = shape.orientation();
        boolean ellipse = "ellipse".equals(shape.geometry());
        Media media;
        try {
            media = file.image(part, rel(fill, "id"), null, null);
            if (media == null) return shape;
            if (!ellipse && !"rect".equals(shape.geometry())) {
                // 图片绘制时会翻转，先还原已经镜像的轮廓，避免裁剪两次翻转。
                var masked = mask(media, path.mirror(turn.flipH(), turn.flipV()));
                if (masked != null) media = masked;
                else file.warn("VML 填充图片无法按轮廓裁剪，已保留完整图片");
            }
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException invalid) {
            file.warn("未读取或不支持的 VML 填充图片，已保留形状");
            return shape;
        }

        float w = shape.width(), h = shape.height();
        var parts = new ArrayList<Component>();
        var shadow = shadow(child(owner, "shadow"), shape, path);
        if (shadow != null) parts.add(shadow);
        var paint = new DrawingPaint(alpha, 1, "", List.of(), null, "sng", false, null, null);
        var frame = new PictureFrame(ellipse, 0, new Edge(0, "000000"), paint, false, true, false);
        String title = fill.getAttributeNS("urn:schemas-microsoft-com:office:office", "title");
        parts.add(new Component(0, 0, new Picture(media, w, h, or(attr(owner, "alt"), title),
                link, Insets.ZERO, null, null, turn, "", null, frame)));
        if (shape.strokeOutline() || shape.text() != null || !path.details().isEmpty()) {
            parts.add(new Component(0, 0, new Shape(shape.geometry(), w, h, "", shape.border(), shape.text(),
                    null, null, null, shape.path(), turn, Insets.ZERO)));
        }
        return new Group(w, h, List.copyOf(parts), shape.anchor(), shape.effect());
    }

    // 矩形和椭圆直接用原图。其它形状沿原图像素裁剪，避免按页面尺寸任意放大位图。
    private static Media mask(Media media, ShapePath path) throws IOException {
        int w = media.width(), h = media.height();
        if (media.layers() != null || (long) w * h > 16 * 1024 * 1024) return null;
        var image = PictureRegion.read(media, new Rectangle(w, h));
        var result = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var g = result.createGraphics();
        try {
            g.drawImage(image, 0, 0, null);
            g.scale((double) w / path.width(), (double) h / path.height());
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            var outside = new Path2D.Float(Path2D.WIND_EVEN_ODD);
            outside.append(new Rectangle2D.Float(0, 0, path.width(), path.height()), false);
            for (var c : path.contours()) {
                if (!c.fill()) continue;
                outside.append(c.outline(), false);
                if (c.tone() == 0) continue;
                g.setComposite(AlphaComposite.SrcAtop.derive((float) Math.abs(c.tone())));
                g.setColor(c.tone() > 0 ? Color.WHITE : Color.BLACK);
                g.fill(c.outline());
            }
            g.setComposite(AlphaComposite.Clear);
            g.fill(outside);
        } finally {
            g.dispose();
        }
        return PictureRegion.png(result);
    }

    // VML 的单一偏移阴影使用填充轮廓，透明填充与阴影的不透明度相乘。
    private static Component shadow(Element shadow, Shape shape, ShapePath path) {
        String on = attr(shadow, "on");
        if ((!on.equals("t") && !enabled(on)) || !"single".equals(or(attr(shadow, "type"), "single"))) return null;
        String[] offset = attr(shadow, "offset").split(",", 2);
        float dx = pt(offset[0].strip(), 2), dy = offset.length > 1 ? pt(offset[1].strip(), 2) : 2;
        float alpha = VmlGeometry.opacity(shadow, null);
        String color = VmlProperties.legacyColor(or(attr(shadow, "color"), "#808080"));
        var pen = path.paint();
        var paint = new DrawingPaint(alpha * pen.fillAlpha(), alpha * pen.strokeAlpha(), pen.dash(),
                pen.custom(), null, pen.compound(), pen.inset(), null, null, pen.roundDash());
        var contours = path.contours().stream()
                .map(c -> new ShapePath.Contour(c.outline(), c.fill(), c.stroke())).toList();
        var mask = new ShapePath(path.width(), path.height(), contours, Insets.ZERO, paint, List.of());
        return new Component(dx, dy, new Shape(shape.geometry(), shape.width(), shape.height(), color,
                new Edge(shape.border().width(), color), null, null, null, null, mask, shape.orientation(), Insets.ZERO));
    }
}

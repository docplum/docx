package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.effects.DrawingBlur;
import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.drawing.effects.TextOutline;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.model.text.TextStyle;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.LinearGradientPaint;
import java.awt.MultipleGradientPaint;
import java.awt.Paint;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.GeneralPath;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;

/** 文字下方的透明图层。合成倒影时不包含纸张或行底色，也不往 PDF 再写一遍正文。 */
final class PdfTextLayers {
    private PdfTextLayers() {}

    record Layer(BufferedImage image, float x, float y, float w, float h) {
        void paint(java.awt.Graphics2D g) {
            var tx = new AffineTransform(w / image.getWidth(), 0, 0, -h / image.getHeight(), x, y + h);
            g.drawImage(image, tx, null);
        }

        void draw(PDDocument document, PDPageContentStream out) throws IOException {
            var mask = LosslessFactory.createFromImage(document, image);
            mask.setInterpolate(true);
            out.drawImage(mask, x, y, w, h);
        }
    }

    static Layer draw(PDDocument document, PDPageContentStream out, GeneralPath ink,
                     TextEffects fx, TextStyle style, PdfFonts.Glyph glyph, float width) throws IOException {
        float ascent = glyph.ascent() * style.fontSize();
        float descent = glyph.descent() * style.fontSize();
        return draw(document, out, ink, fx, style, 0, 0, width, ascent, descent);
    }

    // 多行艺术字共用整个轮廓的下缘作为镜面，原始字体的升部和基线不再对应可见轮廓。
    static Layer draw(PDDocument document, PDPageContentStream out, GeneralPath ink,
                      TextEffects fx, TextStyle style, Rectangle2D bounds) throws IOException {
        return draw(document, out, ink, fx, style, (float) bounds.getX(), (float) bounds.getY(),
                (float) bounds.getWidth(), (float) bounds.getHeight(), 0);
    }

    private static Layer draw(PDDocument document, PDPageContentStream out, GeneralPath ink, TextEffects fx,
                              TextStyle style, float left, float baseline, float width, float ascent, float descent)
            throws IOException {
        float border = fx.outline() == null ? 0 : fx.outline().width();
        var glow = fx.glow();
        var shadow = fx.shadow();
        Layer shade = null, halo = null;
        if (shadow != null && !fx.innerShadow()) {
            double x = left + width * shadow.origin().x();
            double y = baseline + ascent - (ascent + descent) * shadow.origin().y();
            var tx = AffineTransform.getTranslateInstance(x + shadow.dx(), y - shadow.dy());
            tx.scale(shadow.scaleX(), shadow.scaleY());
            tx.shear(-fx.shear(), 0);
            tx.translate(-x, -y);
            // 外阴影也会被发光轮廓稍微扩宽，偏移和行框仍取自原始文字。
            float spread = glow == null ? 0 : glow.radius() / 2;
            float edge = fx.scene() == null ? border + spread : spread * Math.abs(shadow.scaleX());
            shade = mask(tx.createTransformedShape(ink), shadow.color(), shadow.opacity(), shadow.blur(), edge);
        }
        if (glow != null) {
            halo = mask(ink, glow.color(), glow.opacity(), glow.radius(), border + glow.radius() * 4 / 3);
        }
        var face = light(ink, fx);
        if (fx.reflection() != null) {
            var copy = reflect(ink, style, fx, width, ascent, descent, baseline, shade, halo, face.inner());
            if (copy != null) copy.draw(document, out);
        }
        if (shade != null) shade.draw(document, out);
        if (halo != null) halo.draw(document, out);
        return face.front();
    }

    private record Lighting(Layer front, Layer inner) {
        static final Lighting NONE = new Lighting(null, null);
    }

    // 普通字面显示内阴影。斜面取代正面明暗，但倒影里仍能看到内阴影。
    private static Lighting light(Shape ink, TextEffects fx) {
        var relief = fx.relief();
        boolean bevel = fx.beveled();
        if (fx.opacity() == 0 || !bevel && !fx.innerShadow()) return Lighting.NONE;
        var base = coverage(ink, 0, 0);
        if (base == null) return Lighting.NONE;
        int w = base.nx, h = base.ny;
        float sx = w / base.w, sy = h / base.h;
        int[] alpha = base.data;
        Layer surface = null, inner = null;
        if (bevel) {
            int[] colors = new int[alpha.length];
            // 在字形边界附近估算法线，用来自左上方的光近似正面斜面。保留原字色和渐变。
            int[] field = alpha.clone();
            double radius = relief.width() * Math.min(sx, sy);
            DrawingBlur.blur(field, w, h, radius / 2);
            double slope = Math.min(5, relief.height() / relief.width());
            var scene = relief.scene();
            double light = (relief.metal() ? 1 : .65) * fx.opacity();
            // 平缓的斜面只有微弱反光，避免浅色水印呈现深色字边。
            if (scene != null) light *= Math.min(1, slope * slope);
            double cos = scene == null ? 1 : Math.cos(scene.light());
            double sin = scene == null ? 0 : Math.sin(scene.light());
            for (int i = 0; i < alpha.length; i++) {
                if (alpha[i] == 0) continue;
                int x = i % w, y = i / w;
                double dx = point(field, w, h, x + 1, y) - point(field, w, h, x - 1, y);
                double dy = point(field, w, h, x, y + 1) - point(field, w, h, x, y - 1);
                double norm = Math.hypot(dx, dy);
                if (norm == 0) continue;
                double tilt = slope * Math.min(1, norm * radius / 120);
                double nx = (dx * cos + dy * sin) / norm;
                double ny = (dy * cos - dx * sin) / norm;
                double value = (1 + tilt * (.18 * nx + .32 * ny)) / Math.hypot(1, tilt);
                if (scene != null) {
                    double shine = Math.pow(Math.max(0, .32 * nx + .94 * ny), 12);
                    value += shine * Math.min(1, tilt);
                }
                int a = (int) Math.round(Math.abs(1 - value) * light * alpha[i]);
                colors[i] = Math.min(255, a) << 24 | (value > 1 ? 0xffffff : 0);
            }
            surface = base.color(colors);
        }
        if (fx.innerShadow() && (!bevel || fx.reflection() != null)) {
            int[] colors = new int[alpha.length];
            var sh = fx.shadow();
            var shifted = alpha.clone();
            DrawingBlur.blur(shifted, w, h, sh.blur() * Math.min(sx, sy) / 3);
            int dx = Math.round(sx * sh.dx()), dy = Math.round(sy * sh.dy());
            int rgb = Integer.parseInt(sh.color(), 16);
            for (int i = 0; i < alpha.length; i++) {
                if (alpha[i] == 0) continue;
                int other = point(shifted, w, h, i % w - dx, i / w - dy);
                int a = Math.round(alpha[i] * (1 - other / 255f) * sh.opacity() * fx.opacity());
                if (a > 0) colors[i] = a << 24 | rgb;
            }
            inner = base.color(colors);
        }
        return new Lighting(bevel ? surface : inner, inner);
    }

    private static int point(int[] values, int w, int h, int x, int y) {
        return x < 0 || y < 0 || x >= w || y >= h ? 0 : values[y * w + x];
    }

    private record Coverage(int nx, int ny, float x, float y, float w, float h, int[] data) {
        Layer color(int[] argb) {
            var image = new BufferedImage(nx, ny, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, nx, ny, argb, 0, nx);
            return new Layer(image, x, y, w, h);
        }
    }

    private static Layer mask(Shape shape, String color, float alpha, float blur, float edge) {
        var base = coverage(shape, blur, edge);
        if (base == null) return null;
        int rgb = Integer.parseInt(color, 16);
        int[] data = base.data;
        for (int i = 0; i < data.length; i++) data[i] = Math.round(data[i] * alpha) << 24 | rgb;
        return base.color(data);
    }

    private static Coverage coverage(Shape shape, float blur, float edge) {
        Rectangle2D b = shape.getBounds2D();
        float pad = blur + edge / 2;
        float x = (float) b.getX() - pad, y = (float) b.getY() - pad;
        float w = (float) b.getWidth() + 2 * pad, h = (float) b.getHeight() + 2 * pad;
        if (!(w > 0 && h > 0) || !Float.isFinite(w + h)) return null;
        // 与图片阴影相同，限制模糊蒙版的采样量。文字和渐变仍保留矢量。
        float scale = Math.min(4, 1440 / Math.max(w, h));
        int nx = Math.max(1, Math.round(w * scale)), ny = Math.max(1, Math.round(h * scale));
        var layer = new BufferedImage(nx, ny, BufferedImage.TYPE_BYTE_GRAY);
        var g = layer.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.translate(0, ny);
            g.scale(nx / w, -ny / h);
            g.translate(-x, -y);
            g.setColor(Color.WHITE);
            g.fill(shape);
            if (edge > 0) {
                g.setStroke(new BasicStroke(edge, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(shape);
            }
        } finally {
            g.dispose();
        }
        int[] data = layer.getRaster().getSamples(0, 0, nx, ny, 0, (int[]) null);
        if (blur > 0) DrawingBlur.blur(data, nx, ny, blur * scale / 3);
        return new Coverage(nx, ny, x, y, w, h, data);
    }

    private static Layer reflect(Shape ink, TextStyle style, TextEffects fx, float width, float ascent,
                                 float descent, float baseline, Layer shade, Layer halo, Layer inner) {
        var fade = fx.reflection();
        var pen = fx.edge();
        if (fx.opacity() == 0 && pen == null && halo == null) return null;
        Shape edge = pen == null ? null : TextOutline.border(ink, pen);
        var outline = fx.outline();
        Shape stroke = outline == null || pen == outline ? null : TextOutline.border(ink, outline);
        var box = ink.getBounds2D();
        if (edge != null) box.add(edge.getBounds2D());
        if (stroke != null) box.add(stroke.getBounds2D());
        if (halo != null) box.add(new Rectangle2D.Float(halo.x, halo.y, halo.w, halo.h));
        if (shade != null) box.add(new Rectangle2D.Float(shade.x, shade.y, shade.w, shade.h));
        float pad = fade.blur();
        float x = (float) box.getX() - pad, y = (float) box.getY() - pad;
        float w = (float) box.getWidth() + 2 * pad, h = (float) box.getHeight() + 2 * pad;
        if (!(w > 0 && h > 0) || !Float.isFinite(w + h)) return null;
        float scale = Math.min(4, 1440 / Math.max(w, h));
        int nx = Math.max(1, Math.round(w * scale)), ny = Math.max(1, Math.round(h * scale));
        var image = new BufferedImage(nx, ny, BufferedImage.TYPE_INT_ARGB_PRE);
        var g = image.createGraphics();
        try {
            // PDF 字形向上为正，图像向下为正。保留坐标方向即为沿基线翻转。
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.scale(nx / w, ny / h);
            g.translate(-x, -y);
            if (shade != null) shade.paint(g);
            if (halo != null) halo.paint(g);
            if (fx.opacity() > 0) {
                var paint = PdfTextEffects.fill(ink, fx.gradient(), width, style.fontSize(), ascent, descent);
                fill(g, ink, paint.paint(), style.color(), fx.opacity(), paint.bounds());
            }
            // Word 的倒影包含原描边、立体轮廓及字内阴影，不反射斜面受光。
            if (inner != null) inner.paint(g);
            if (stroke != null) {
                fill(g, stroke, outline.gradient(), outline.color(), outline.opacity(), stroke.getBounds2D());
            }
            if (edge != null) {
                fill(g, edge, pen.gradient(), pen.color(), pen.opacity(), edge.getBounds2D());
            }
        } finally {
            g.dispose();
        }
        // 在预乘颜色上模糊，避免透明像素中的黑色在彩色笔画边缘形成黑边。
        var pixels = image.getRaster();
        double sigma = fade.blur() * scale / 3;
        if (sigma > 0) {
            int[] data = new int[nx * ny];
            for (int c = 0; c < 4; c++) {
                pixels.getSamples(0, 0, nx, ny, c, data);
                DrawingBlur.blur(data, nx, ny, sigma);
                pixels.setSamples(0, 0, nx, ny, c, data);
            }
        }
        int[] row = new int[nx];
        for (int j = 0; j < ny; j++) {
            float d = y - baseline + h * (j + .5f) / ny + fade.gap() / 2;
            float t = d / Math.max(.01f, ascent + fade.gap() / 2);
            float r = Numbers.clamp((t - fade.start()) / (fade.end() - fade.start()), 0, 1);
            float alpha = t < 0 ? 0 : fade.startAlpha() + (fade.endAlpha() - fade.startAlpha()) * r;
            image.getRGB(0, j, nx, 1, row, 0, nx);
            for (int i = 0; i < nx; i++) row[i] = Math.round((row[i] >>> 24) * alpha) << 24 | (row[i] & 0xFFFFFF);
            image.setRGB(0, j, nx, 1, row, 0, nx);
        }
        return new Layer(image, x, 2 * baseline - fade.gap() - y - h, w, h);
    }

    private static void fill(java.awt.Graphics2D g, Shape ink, Gradient fill, String color, float opacity, Rectangle2D box) {
        if (fill == null || fill.focusRect() == null) {
            g.setPaint(paint(fill, color, opacity, box));
            g.fill(ink);
            return;
        }
        var clip = g.getClip();
        for (var panel : fill.panels((float) box.getX(), (float) box.getMaxY(),
                (float) box.getWidth(), (float) -box.getHeight(), opacity)) {
            g.clip(panel.outline());
            g.setPaint(paint(panel.fill(), color, opacity, panel.outline().getBounds2D()));
            g.fill(ink);
            g.setClip(clip);
        }
    }

    private static Paint paint(Gradient fill, String color, float opacity, Rectangle2D box) {
        if (fill == null) return rgba(color, opacity);
        int n = fill.stops().size();
        float[] stops = new float[n];
        Color[] colors = new Color[n];
        for (int i = 0; i < n; i++) {
            var stop = fill.stops().get(i);
            stops[i] = stop.position();
            colors[i] = rgba(stop.color(), opacity * stop.opacity());
        }
        float cx = (float) box.getCenterX(), cy = (float) box.getCenterY();
        float w = (float) box.getWidth(), h = (float) box.getHeight();
        if (fill.focus() == null) {
            var d = fill.span(w, h);
            return new LinearGradientPaint(cx - d.x(), cy + d.y(), cx + d.x(), cy - d.y(), stops, colors);
        }
        float fx = cx + (fill.focus().x() - .5f) * w, fy = cy - (fill.focus().y() - .5f) * h;
        return new RadialGradientPaint(cx, cy, fill.radius(w, h), fx, fy,
                stops, colors, MultipleGradientPaint.CycleMethod.NO_CYCLE);
    }

    private static Color rgba(String hex, float a) {
        return new Color(Math.round(255 * a) << 24 | Integer.parseInt(hex, 16), true);
    }
}

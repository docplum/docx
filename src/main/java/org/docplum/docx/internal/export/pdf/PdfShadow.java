package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.drawing.effects.DrawingBlur;
import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.drawing.image.PictureEffects;
import org.docplum.docx.internal.model.EmfText;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.Model.BitmapLayer;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.Model.Orientation;
import org.docplum.docx.internal.model.Model.Shadow;
import org.docplum.docx.internal.model.drawing.PictureFrame;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;

/** 透明图片和空心图形的投影蒙版。原图和轮廓仍以原分辨率单独绘制。 */
final class PdfShadow {
    record Key(Media media, Orientation orientation, Shadow shadow, float width, float height,
               PictureFrame frame, boolean filled) {}
    private final PDImageXObject mask;
    private final Shadow sh;
    private final float width, height, outset;

    private static final Model.PictureLayer.Visitor<Graphics2D, IOException> SILHOUETTE = new Model.PictureLayer.Visitor<>() {
        @Override public void visit(Model.PatternLayer brush, Graphics2D g) {
            g.fill(brush.path());
        }

        @Override public void visit(Figure path, Graphics2D g) {
            if (path.opacity() <= 0) return;
            if (path.opacity() < 1) g.setColor(new Color(1f, 1f, 1f, path.opacity()));
            if (!path.fill().isEmpty()) g.fill(path.path());
            if (!path.stroke().isEmpty()) {
                g.setStroke(new java.awt.BasicStroke(path.weight()));
                g.draw(path.path());
            }
            if (path.opacity() < 1) g.setColor(Color.WHITE);
        }

        @Override public void visit(EmfText text, Graphics2D g) throws IOException {
            var before = text.upward() ? g.getTransform() : null;
            if (before != null) g.rotate(-Math.PI / 2);
            text.draw(null, run -> run.shadow(g), path -> visit(path, g));
            if (before != null) g.setTransform(before);
        }

        @Override public void visit(BitmapLayer bitmap, Graphics2D g) throws IOException {
            var bounds = bitmap.bounds();
            var input = new javax.imageio.stream.MemoryCacheImageInputStream(
                    new java.io.ByteArrayInputStream(bitmap.image().bytes()));
            var img = javax.imageio.ImageIO.read(input);
            // 阴影只取位图的透明度，不能用原本的亮度替代它。
            var mask = img.createGraphics();
            try {
                mask.setComposite(java.awt.AlphaComposite.SrcIn);
                mask.setColor(Color.WHITE);
                mask.fillRect(0, 0, img.getWidth(), img.getHeight());
            } finally {
                mask.dispose();
            }
            var map = java.awt.geom.AffineTransform.getTranslateInstance(bounds.getX(), bounds.getY());
            map.scale(bounds.getWidth() / img.getWidth(), bounds.getHeight() / img.getHeight());
            g.drawImage(img, map, null);
        }
    };

    PdfShadow(PDDocument document, PDImageXObject source, Key key) throws IOException {
        // 图片本身的透明度作用于整张投影，不能在各个子层上重复结算。底色填满时仍投完整轮廓。
        sh = key.shadow().fromOpacity(key.filled() ? 1 : key.frame().paint().fillAlpha());
        var turn = key.orientation();
        double angle = Math.toRadians(turn.degrees());
        boolean swapped = key.frame().swapped(turn);
        float w = swapped ? key.height() : key.width();
        float h = swapped ? key.width() : key.height();
        float cos = Math.abs((float) Math.cos(angle)), sin = Math.abs((float) Math.sin(angle));
        width = (w * cos + h * sin) * Math.abs(sh.scaleX()) + 2 * sh.blur();
        height = (h * cos + w * sin) * Math.abs(sh.scaleY()) + 2 * sh.blur();
        var paths = key.filled() ? null : key.media().layers();
        var alpha = key.filled() || paths != null ? null : source.getSoftMask();
        var pixels = alpha == null ? null : alpha.getImage();
        var frame = key.frame();
        // 普通矩形图片的实线外框也会投影，不能让边框把原图的投影盖住。
        // 阴影跟随柔化后大约半透明处的轮廓，避免从四周露出未收缩的深色矩形。
        outset = !frame.centered() && frame.paint().plain() ? frame.border().width() - frame.fadeWidth() / 2 : 0;
        if (paths == null && frame.rectangle() && turn.degrees() % 90 == 0 && (pixels == null || opaque(pixels))) {
            mask = null;
            return;
        }
        // 不让文档声明的任意缩放倍数或模糊半径决定分配量。
        float density = Math.min(2.5f, 1440 / Math.max(width, height));
        int nx = Math.max(1, Math.round(width * density)), ny = Math.max(1, Math.round(height * density));
        var layer = new BufferedImage(nx, ny, BufferedImage.TYPE_BYTE_GRAY);
        var g = layer.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.translate(nx * .5, ny * .5);
            g.scale(nx / width * sh.scaleX(), ny / height * sh.scaleY());
            g.rotate(angle);
            g.scale(turn.flipH() ? -w : w, turn.flipV() ? -h : h);
            g.translate(-.5, -.5);
            if (!frame.rectangle()) g.clip(new RoundRectangle2D.Float(0, 0, 1, 1,
                    2 * frame.radiusX(w, h) / w, 2 * frame.radiusY(w, h) / h));
            if (paths != null) {
                g.scale(1d / key.media().width(), 1d / key.media().height());
                g.setColor(Color.WHITE);
                for (var item : paths) item.accept(SILHOUETTE, g);
            } else if (pixels == null) {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, 1, 1);
            } else g.drawImage(pixels, 0, 0, 1, 1, null);
        } finally {
            g.dispose();
        }
        mask = mask(document, layer, sh, density, null);
    }

    static void blurred(PDDocument document, PDPageContentStream out, Shadow sh, AffineTransform map,
                        Rectangle2D inkBox, Path2D fill, float fillAlpha, Path2D line,
                        BasicStroke pen, float opacity, TextEffects.Glow glow) throws IOException {
        // 用实际斜接边界留出卷积空间，避免把整段尖角裁掉，或为普通矩形预留八倍线宽。
        var bounds = map.createTransformedShape(inkBox).getBounds2D();
        float extent = (sh == null ? 0 : sh.blur()) + (glow == null ? 0 : glow.radius());
        float x = (float) bounds.getMinX() - extent, y = (float) bounds.getMinY() - extent;
        float width = (float) bounds.getWidth() + 2 * extent, height = (float) bounds.getHeight() + 2 * extent;
        if (!(width > 0 && height > 0)) return;
        float density = Math.min(2.5f, 1440 / Math.max(width, height));
        // 一个完整的虚线周期不足一个蒙版像素时，只按覆盖率投影，避免展开海量微小线段。
        float[] dash = pen == null ? null : pen.getDashArray();
        if (dash != null) {
            double ink = 0, cycle = 0;
            for (int i = 0; i < dash.length; i++) {
                cycle += dash[i];
                if ((i & 1) == 0) ink += dash[i];
            }
            float scale = sh == null ? 1 : Math.max(Math.abs(sh.scaleX()), Math.abs(sh.scaleY()));
            if (cycle * density * scale < 1) {
                opacity *= ink / cycle;
                pen = new BasicStroke(pen.getLineWidth(), pen.getEndCap(), pen.getLineJoin(), pen.getMiterLimit());
            }
        }
        int nx = Math.max(1, Math.round(width * density)), ny = Math.max(1, Math.round(height * density));
        var layer = new BufferedImage(nx, ny, BufferedImage.TYPE_BYTE_GRAY);
        var g = layer.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.scale(nx / width, -ny / height);
            g.translate(-x, -y - height);
            g.transform(map);
            if (fillAlpha > 0) {
                g.setColor(new Color(1f, 1f, 1f, fillAlpha));
                g.fill(fill);
            }
            g.setColor(new Color(1f, 1f, 1f, opacity));
            if (pen == null) g.fill(line);
            else {
                g.setStroke(pen);
                g.draw(line);
            }
        } finally {
            g.dispose();
        }
        out.drawImage(mask(document, layer, sh, density, glow), x, y, width, height);
    }

    private static PDImageXObject mask(PDDocument document, BufferedImage layer, Shadow sh,
                                       float density, TextEffects.Glow glow) throws IOException {
        int nx = layer.getWidth(), ny = layer.getHeight();
        int[] data = layer.getRaster().getSamples(0, 0, nx, ny, 0, (int[]) null);
        if (glow != null) {
            int[] halo = sh == null ? data : data.clone();
            PictureEffects.glowMask(halo, nx, ny, glow.radius() * density);
            if (sh != null) {
                for (int i = 0; i < data.length; i++) {
                    data[i] += Math.round((255 - data[i]) * halo[i] * glow.opacity() / 255);
                }
            }
        }
        if (sh != null && sh.blur() > 0) DrawingBlur.blur(data, nx, ny, sh.blur() * density / 3);
        int rgb = Integer.parseInt(sh == null ? glow.color() : sh.color(), 16);
        float alpha = sh == null ? glow.opacity() : sh.opacity();
        for (int i = 0; i < data.length; i++) data[i] = Math.round(alpha * data[i]) << 24 | rgb;
        var image = new BufferedImage(nx, ny, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, nx, ny, data, 0, nx);
        var mask = LosslessFactory.createFromImage(document, image);
        mask.setInterpolate(true);
        return mask;
    }

    void draw(PDPageContentStream out, float x, float y, float w, float h) throws IOException {
        if (mask == null) {
            PdfShapes.boxShadow(out, sh, x - outset, y - outset, w + 2 * outset, h + 2 * outset);
            return;
        }
        float cx = x + sh.left(w) + w * Math.abs(sh.scaleX()) / 2;
        float cy = y + h - sh.top(h) - h * Math.abs(sh.scaleY()) / 2;
        out.drawImage(mask, cx - width / 2, cy - height / 2, width, height);
    }

    private static boolean opaque(BufferedImage image) {
        var raster = image.getRaster();
        int[] row = new int[image.getWidth()];
        for (int y = 0; y < image.getHeight(); y++) {
            raster.getSamples(0, y, row.length, 1, 0, row);
            for (var sample : row) if (sample != 255) return false;
        }
        return true;
    }
}

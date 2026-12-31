package org.docplum.docx.internal.drawing.effects;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.docplum.docx.internal.model.Model.Component;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Orientation;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.drawing.PictureFrame;
import org.docplum.docx.internal.ooxml.DrawingProperties;

import org.w3c.dom.Element;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** DrawingML 模糊作用于当前层的合成结果，保留原对象的排版尺寸和效果留白。 */
public final class DrawingBlur {
    private DrawingBlur() {}

    private record Paint(java.awt.Shape area, String color, float opacity) {}

    public static Drawing apply(Drawing source, Element effects) throws IOException {
        if (effects != null && "effectStyle".equals(effects.getLocalName())) effects = child(effects, "effectLst");
        var blur = child(effects, "blur");
        if (blur == null || !"effectLst".equals(effects.getLocalName()) || children(effects).size() != 1) return source;
        float radius = DrawingProperties.emu(blur, "rad");
        if (radius <= 0 || source.width() <= 0 || source.height() <= 0) return source;
        var items = source instanceof Group group ? group.children() : List.of(new Component(0, 0, source));
        var paints = new ArrayList<Paint>();
        // 不把文字、图片或未支持的组合效果压平或丢弃。
        for (var item : items) {
            if (!(item.drawing() instanceof Shape s) || !collect(paints, s, item.x(), item.y())) return source;
        }
        if (paints.isEmpty()) return source;
        var bounds = new Rectangle2D.Float();
        bounds.setRect(Lists.first(paints).area().getBounds2D());
        for (int i = 1; i < paints.size(); i++) bounds.add(paints.get(i).area().getBounds2D());
        if (!(bounds.width > 0 && bounds.height > 0)) return source;

        // 沿用阴影的栅格密度和上限。卷积需要透明留白，grow=false 在完成后才裁回原外接矩形。
        float density = Math.min(2.5f, 1440 / (Math.max(bounds.width, bounds.height) + 2 * radius));
        if (Math.min(radius, Math.min(bounds.width, bounds.height)) * density < 1) return source;
        int pad = Math.round(radius * density);
        int w = Math.round(bounds.width * density), h = Math.round(bounds.height * density);
        int nx = w + 2 * pad, ny = h + 2 * pad;
        var layer = new BufferedImage(nx, ny, BufferedImage.TYPE_INT_ARGB_PRE);
        var g = layer.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.translate(pad, pad);
            g.scale(w / bounds.width, h / bounds.height);
            g.translate(-bounds.x, -bounds.y);
            for (var paint : paints) {
                int rgb = Integer.parseInt(paint.color(), 16);
                g.setColor(new Color(Math.round(paint.opacity() * 255) << 24 | rgb, true));
                g.fill(paint.area());
            }
        } finally {
            g.dispose();
        }

        blur(layer, radius * density / 3);
        if (!enabled(or(attr(blur, "grow"), "true"))) {
            layer = layer.getSubimage(pad, pad, w, h);
            radius = 0;
        }
        var image = new Picture(PictureRegion.png(layer), bounds.width + 2 * radius, bounds.height + 2 * radius,
                "", "", Insets.ZERO, null, null, new Orientation(0, false, false), "", null,
                new PictureFrame(false, 0, new Edge(0, "000000"), ""));
        var layers = new ArrayList<Component>();
        layers.add(new Component(bounds.x - radius, bounds.y - radius, image));
        // 光晕不扩大链接。模糊组仍按每个原始图元的中心、尺寸和角度生成热区。
        for (var item : items) {
            if (item.drawing() instanceof Shape s && !s.link().isEmpty()) {
                var hot = new Shape("rect", s.width(), s.height(), "", new Edge(0, "000000"), null, null,
                        null, null, null, s.orientation(), Insets.ZERO, null, s.alt(), s.link());
                layers.add(new Component(item.x(), item.y(), hot));
            }
        }
        return new Group(source.width(), source.height(), List.copyOf(layers), source.anchor(), source.effect());
    }

    // 颜色预乘透明度后分别卷积四个通道，避免透明像素把边缘染黑。
    public static void blur(BufferedImage layer, double sigma) {
        int nx = layer.getWidth(), ny = layer.getHeight();
        var raster = layer.getRaster();
        int[] samples = new int[nx * ny];
        for (int band = 0; band < raster.getNumBands(); band++) {
            raster.getSamples(0, 0, nx, ny, band, samples);
            blur(samples, nx, ny, sigma);
            raster.setSamples(0, 0, nx, ny, band, samples);
        }
    }

    // 按实际路径（含描边和旋转）求边界，尖角、自定义路径可能超出原始框。
    private static boolean collect(List<Paint> paints, Shape s, float x, float y) {
        if (s.text() != null || s.shadow() != null || !DrawingPaint.solidColors(s)) return false;
        var path = s.path();
        if (path == null && !s.geometry().equals("rect")) return false;
        if (path != null && (!path.details().isEmpty() || path.paint().pattern(s.border().width()).length > 0)) return false;
        var placement = AffineTransform.getTranslateInstance(x, y);
        placement.rotate(Math.toRadians(s.orientation().degrees()), s.width() / 2, s.height() / 2);
        var paths = path == null ? List.of(new ShapePath.Contour(
                new Rectangle2D.Float(0, 0, s.width(), s.height()), true, true)) : path.contours();
        for (var contour : paths) {
            var outline = placement.createTransformedShape(contour.outline());
            if (contour.fill() && !s.fill().isEmpty()) {
                paints.add(new Paint(outline, contour.color(s.fill()), path == null ? 1 : path.paint().fillAlpha()));
            }
            if (contour.stroke() && s.strokeOutline()) {
                var ink = path != null && path.paint().banded()
                        ? placement.createTransformedShape(path.paint().band(s, contour.outline()))
                        : new BasicStroke(s.border().width(), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 8)
                                .createStrokedShape(outline);
                paints.add(new Paint(ink, s.border().color(),
                        path == null ? 1 : path.paint().strokeAlpha()));
            }
        }
        return true;
    }

    // 三次滑动均值逼近高斯卷积。边界外是透明像素，按方差分配相邻的整数半径。
    public static void blur(int[] data, int w, int h, double sigma) {
        int r = (int) (Math.sqrt(.25 + sigma * sigma) - .5);
        int larger = (int) Math.round(3 * (sigma * sigma - r * (r + 1)) / (2 * (r + 1)));
        int[] tmp = new int[data.length];
        for (int pass = 0; pass < 3; pass++) {
            int radius = pass < larger ? r + 1 : r;
            if (radius == 0) break;
            average(data, tmp, w, h, radius);
            average(tmp, data, h, w, radius);
        }
    }

    private static void average(int[] in, int[] out, int w, int h, int r) {
        for (int y = 0, start = 0; y < h; y++, start += w) {
            int sum = 0;
            for (int i = 0; i < Math.min(w, r); i++) sum += in[start + i];
            for (int x = 0; x < w; x++) {
                if (x + r < w) sum += in[start + x + r];
                if (x > r) sum -= in[start + x - r - 1];
                out[x * h + y] = (sum + r) / (2 * r + 1);
            }
        }
    }
}

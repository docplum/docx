package org.docplum.docx.internal.drawing.image;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.effects.DrawingBlur;
import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.drawing.svg.SvgPicture;
import org.docplum.docx.internal.model.Model.Component;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.Model.Orientation;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.drawing.PictureFrame;
import org.docplum.docx.internal.ooxml.styles.Styles;
import org.docplum.docx.internal.typography.font.FontIndex;

import org.w3c.dom.Element;

import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.docplum.docx.internal.ooxml.DrawingProperties.emu;
import static org.docplum.docx.internal.ooxml.Xml.attr;
import static org.docplum.docx.internal.ooxml.Xml.child;
import static org.docplum.docx.internal.ooxml.Xml.number;

/** 只处理图片本身的活动效果。装饰图层相对原框定位，不能重复占行或重复生成超链接。 */
public record PictureEffects(float soft, float radius, int color, float opacity, TextEffects.Reflection fade,
                             IsometricPicture projection) implements Picture.Appearance {

    // 字体由本次导出提供。确定原图或预览后再从同一份像素派生所有图层，不能跨调用缓存。
    public static final class Output {
        private final List<FontIndex.Source> paths;
        private SvgPicture.Fonts fonts;
        private final Set<String> warnings;
        private final Map<Media, Media> sources = new IdentityHashMap<>();
        private final Map<Picture, Drawing> layers = new IdentityHashMap<>();

        public Output(List<FontIndex.Source> paths, Set<String> warnings) {
            this.paths = paths;
            this.warnings = warnings;
        }

        public Media media(Media source) {
            if (source.svg() == null) return source;
            if (fonts == null) fonts = new SvgPicture.Fonts(paths);
            return sources.computeIfAbsent(source, m -> m.svg().resolve(m, fonts, warnings));
        }

        public Drawing resolve(Drawing source) {
            if (!(source instanceof Picture pic) || pic.appearance() == null) return source;
            return layers.computeIfAbsent(pic, p -> p.appearance().render(p.source(media(p.media()), null),
                    warnings == null ? ignored -> {} : warnings::add));
        }
    }

    public static Picture apply(Picture pic, Styles styles, Element props, Consumer<String> warnings) {
        var effects = child(props, "effectLst");
        var glow = child(effects, "glow");
        float radius = Math.max(0, emu(glow, "rad"));
        float opacity = DrawingPaint.opacity(glow, 1);
        if (opacity == 0) radius = 0;
        var spec = child(effects, "reflection");
        var fade = TextEffects.mirror(spec, Math.max(0, emu(spec, "dist")), Math.max(0, emu(spec, "blurRad")));
        float soft = Math.max(0, emu(child(effects, "softEdge"), "rad"));
        if (fade != null && (number(attr(spec, "sy"), -100000) != -100000 || number(attr(spec, "sx"), 100000) != 100000
                || number(attr(spec, "kx"), 0) != 0 || number(attr(spec, "ky"), 0) != 0
                || number(attr(spec, "dir"), 5400000) != 5400000 || number(attr(spec, "fadeDir"), 5400000) != 5400000)) {
            warnings.accept("未支持倾斜、缩放或非垂直图片倒影，已保留原图");
            fade = null;
        }
        var scene = child(props, "scene3d");
        boolean isometric = "isometricRightUp".equals(attr(child(scene, "camera"), "prst"));
        if (radius == 0 && fade == null && soft == 0 && !isometric) return pic;
        boolean curved = !pic.frame().rectangle();
        boolean turned = pic.orientation().changed();
        boolean unsupportedTransform = (turned || curved) && (fade != null || scene != null)
                || curved && radius > 0 || turned && pic.frame().clipAtLine();
        if (unsupportedTransform || scene != null && !isometric) {
            warnings.accept("未支持该图片的组合效果，已保留原图");
            return pic;
        }
        try {
            var model = isometric ? IsometricPicture.read(pic, styles, props) : null;
            if (isometric && model == null) {
                warnings.accept("未支持该图片的三维效果，已保留原图");
                return pic;
            }
            int color = radius == 0 ? 0 : Integer.parseInt(styles.drawingColor(glow, "000000"), 16);
            var request = new PictureEffects(soft, radius, color, opacity, fade, model);
            if (pic.media().svg() != null) return pic.source(pic.media(), request);
            // 位图仍在读取期生成一次效果并报告降级。只有绘制时才展开组合图层。
            var prepared = request.render(pic, warnings);
            return prepared instanceof Picture result ? result : pic.source(pic.media(), (source, notices) -> prepared);
        } catch (IllegalArgumentException | IndexOutOfBoundsException invalid) {
            warnings.accept("图片效果解码失败，已保留原图");
            return pic;
        }
    }

    @Override public boolean extendsFrame() { return radius > 0 || fade != null || projection != null; }

    @Override public Drawing render(Picture pic, Consumer<String> warnings) {
        var media = pic.media();
        var frame = pic.frame();
        boolean framed = frame.border().width() > 0 || !pic.fill().isEmpty() || pic.gradient() != null;
        // 不透明矩形先和描边合成，再从外沿向内柔化。单独改原图透明度会露出底色。
        if (framed && soft > 0 && !pic.orientation().changed() && frame.rectangle() && radius == 0 && fade == null && projection == null
                && !frame.centered() && frame.paint().plain() && frame.sides() == null && media.layers() == null
                && frame.plane() == null && 2 * soft < Math.min(pic.width(), pic.height()) && PictureRegion.opaque(media)) {
            var softened = new PictureFrame(false, 0, frame.border(), frame.paint(), false,
                    frame.originalAxes(), frame.clipAtLine(), null, null, soft);
            return new Picture(media, pic.width(), pic.height(), pic.alt(), pic.link(), pic.effect(), pic.shadow(),
                    pic.anchor(), pic.orientation(), pic.fill(), pic.gradient(), softened);
        }
        if (framed || media.layers() != null || (long) media.width() * media.height() > 16 * 1024 * 1024) {
            warnings.accept("未支持该图片的组合效果，已保留原图");
            return pic;
        }
        try {
            var source = PictureRegion.read(media, new Rectangle(media.width(), media.height()));
            if (projection != null) {
                if (soft == 0 && fade == null && pic.shadow() == null && pic.frame().paint().fillAlpha() == 1) {
                    var projected = projection.project(pic, source, radius, color, opacity);
                    if (projected != null) return projected;
                }
                warnings.accept("未支持该图片的三维效果，已保留原图");
                return pic;
            }
            if (soft > 0) {
                var softened = soften(source, pic, soft);
                if (softened == null) warnings.accept("柔化边缘将覆盖整幅图片，已保留原图");
                else {
                    source = softened;
                    pic = pic.source(PictureRegion.png(source), null);
                }
            }
            if (radius == 0 && fade == null) return pic;
            return decorate(pic, source, fade, radius, color, opacity);
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException invalid) {
            warnings.accept("图片效果解码失败，已保留原图");
            return pic;
        }
    }

    private static Drawing decorate(Picture pic, BufferedImage image, TextEffects.Reflection fade,
                                    float radius, int color, float opacity) throws IOException {
        float w = pic.width(), h = pic.height();
        float pad = Math.max(radius, fade == null ? 0 : fade.blur());
        float scale = Math.min(4, 1440 / (Math.max(w, h) + 2 * pad));
        int pix = Math.round(pad * scale);
        int nx = Math.max(1, Math.round(w * scale)), ny = Math.max(1, Math.round(h * scale));
        // 柔边与发光在原图局部坐标生成。装饰图层与原图用同一个图心和变换。
        boolean swap = pic.frame().swapped(pic.orientation());
        var base = padded(image, swap ? ny : nx, swap ? nx : ny, pix);
        var parts = new ArrayList<Component>();
        float k = pic.frame().paint().fillAlpha();
        if (radius > 0) {
            var halo = glow(base, scale * radius, color, opacity);
            parts.add(layer(halo, -pad, -pad, w + 2 * pad, h + 2 * pad, k,
                    pic.orientation(), pic.frame().originalAxes()));
            if (fade != null) {
                var painter = halo.createGraphics();
                try {
                    painter.drawImage(base, 0, 0, null);
                } finally {
                    painter.dispose();
                }
                base = halo;
            }
        }
        if (fade != null) {
            // 原图沿底边垂直翻转，渐隐覆盖整个倒影，包括一同翻转的发光轮廓。
            if (fade.blur() > 0) DrawingBlur.blur(base, scale * fade.blur() / 3);
            int[] row = new int[base.getWidth()];
            for (int j = 0; j < base.getHeight(); j++) {
                float t = (j + .5f) / base.getHeight();
                float u = Numbers.clamp((t - fade.start()) / (fade.end() - fade.start()), 0, 1);
                float alpha = fade.startAlpha() + u * (fade.endAlpha() - fade.startAlpha());
                int y = base.getHeight() - 1 - j;
                base.getRGB(0, y, row.length, 1, row, 0, row.length);
                for (int x = 0; x < row.length; x++) {
                    row[x] = Math.round((row[x] >>> 24) * alpha) << 24 | (row[x] & 0xffffff);
                }
                base.setRGB(0, y, row.length, 1, row, 0, row.length);
            }
            parts.add(layer(base, -pad, h + fade.gap() - pad, w + 2 * pad, h + 2 * pad, k, true));
        }
        parts.add(new Component(0, 0, new Picture(pic.media(), w, h, pic.alt(), pic.link(), Insets.ZERO,
                pic.shadow(), null, pic.orientation(), pic.fill(), pic.gradient(), pic.frame())));
        return new Group(w, h, List.copyOf(parts), pic.anchor(), pic.effect());
    }

    static BufferedImage padded(BufferedImage image, int nx, int ny, int pad) {
        var base = new BufferedImage(nx + 2 * pad, ny + 2 * pad, BufferedImage.TYPE_INT_ARGB_PRE);
        var g = base.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image, pad, pad, nx, ny, null);
        } finally {
            g.dispose();
        }
        return base;
    }

    static Component layer(BufferedImage image, float x, float y, float w, float h, float alpha, boolean flip)
            throws IOException {
        return layer(image, x, y, w, h, alpha, new Orientation(0, false, flip), false);
    }

    private static Component layer(BufferedImage image, float x, float y, float w, float h, float alpha,
                                   Orientation turn, boolean originalAxes) throws IOException {
        var paint = new DrawingPaint(alpha, 1, "", List.of(), null, "sng", false, null, null);
        var frame = new PictureFrame(false, 0, new Edge(0, "000000"), paint, false, originalAxes, false);
        return new Component(x, y, new Picture(PictureRegion.png(image), w, h, "", "", Insets.ZERO, null, null,
                turn, "", null, frame));
    }

    static BufferedImage glow(BufferedImage image, float radius, int color, float opacity) {
        int w = image.getWidth(), h = image.getHeight();
        int[] data = image.getRaster().getSamples(0, 0, w, h, 3, (int[]) null);
        glowMask(data, w, h, radius);
        for (int i = 0; i < data.length; i++) data[i] = Math.round(data[i] * opacity) << 24 | color;
        var halo = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE);
        halo.setRGB(0, 0, w, h, data, 0, w);
        return halo;
    }

    public static void glowMask(int[] data, int w, int h, float radius) {
        morph(data, w, h, Math.round(radius / 2), Math.round(radius / 2), true);
        DrawingBlur.blur(data, w, h, radius / 6);
    }

    private static BufferedImage soften(BufferedImage source, Picture pic, float radius) {
        var frame = pic.frame();
        boolean swap = frame.swapped(pic.orientation());
        float width = swap ? pic.height() : pic.width(), height = swap ? pic.width() : pic.height();
        int w = source.getWidth(), h = source.getHeight();
        int dx = Math.round(radius * w / width), dy = Math.round(radius * h / height);
        if (dx > (w - 1) / 2 || dy > (h - 1) / 2) return null;
        int[] data = source.getRGB(0, 0, w, h, null, 0, w);
        int[] mask = new int[data.length];
        for (int i = 0; i < data.length; i++) mask[i] = data[i] >>> 24;
        if (!frame.rectangle()) {
            var clip = new RoundRectangle2D.Float(0, 0, w, h, 2 * frame.radiusX(width, height) * w / width,
                    2 * frame.radiusY(width, height) * h / height);
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                if (!clip.contains(x + .5, y + .5)) mask[y * w + x] = 0;
            }
        }
        // 正方形窗口在各方向的平均半径是边长的一半乘以 4/π，按该比例近似圆形收缩。
        morph(mask, w, h, (int) Math.round(Math.PI * dx / 4), (int) Math.round(Math.PI * dy / 4), false);
        DrawingBlur.blur(mask, w, h, (dx + dy) / 6d);
        boolean visible = false;
        for (int i = 0; i < data.length; i++) {
            int alpha = Math.min(mask[i], data[i] >>> 24);
            data[i] = alpha << 24 | (data[i] & 0xffffff);
            visible |= alpha > 0;
        }
        if (!visible) return null;
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, w, h, data, 0, w);
        return image;
    }

    // 发光沿不透明轮廓向外扩张，柔化边缘向内收缩。滑动极值用单调队列，复杂度与半径无关。
    private static void morph(int[] mask, int w, int h, int dx, int dy, boolean grow) {
        int[] work = new int[mask.length];
        extrema(mask, work, w, h, dx, grow);
        extrema(work, mask, h, w, dy, grow);
    }

    private static void extrema(int[] input, int[] output, int w, int h, int radius, boolean grow) {
        int[] q = new int[w];
        for (int y = 0; y < h; y++) {
            int off = y * w, head = 0, tail = 0;
            for (int x = 0; x < w + radius; x++) {
                if (x < w) {
                    while (tail > head) {
                        int last = input[off + q[tail - 1]];
                        if (grow ? last > input[off + x] : last < input[off + x]) break;
                        tail--;
                    }
                    q[tail++] = x;
                }
                if (x < radius) continue;
                while (head < tail && q[head] < x - 2 * radius) head++;
                output[(x - radius) * h + y] = !grow && (x < 2 * radius || x >= w) ? 0 : input[off + q[head]];
            }
        }
    }
}

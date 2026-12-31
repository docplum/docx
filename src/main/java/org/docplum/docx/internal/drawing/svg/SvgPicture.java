package org.docplum.docx.internal.drawing.svg;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.ooxml.Xml;
import org.docplum.docx.internal.typography.font.FontIndex;
import org.docplum.docx.internal.typography.font.FontNames;

import com.github.weisj.jsvg.attributes.font.FontResolver;
import com.github.weisj.jsvg.parser.DomElement;
import com.github.weisj.jsvg.parser.LoaderContext;
import com.github.weisj.jsvg.parser.SVGLoader;
import com.github.weisj.jsvg.parser.resources.ResourcePolicy;
import com.github.weisj.jsvg.renderer.PlatformSupport;
import com.github.weisj.jsvg.view.ViewBox;
import org.w3c.dom.Element;

import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.ImageObserver;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** SVG 原件只在包内解析。文字图要等到输出时才能确定调用方提供的字体。 */
public record SvgPicture(byte[] data, PictureRegion region, float width, float height, boolean preview) {
    private static final String SVG = "http://www.w3.org/2000/svg";
    private static final String ASVG = "http://schemas.microsoft.com/office/drawing/2016/SVG/main";

    public static String reference(Element blip) {
        if (blip != null) {
            var list = Xml.child(blip, "extLst");
            if (list != null) {
                var svg = (Element) list.getElementsByTagNameNS(ASVG, "svgBlip").item(0);
                return Xml.rel(svg, "embed");
            }
        }
        return "";
    }

    public static Media read(byte[] data, PictureRegion region, float width, float height, Media fallback) throws IOException {
        // XML 先经过与正文相同的 DTD 和实体限制。外部引用即使只影响部分内容也改用完整预览图。
        Element root = Xml.parse(new ByteArrayInputStream(data), region.path());
        if (!"svg".equals(root.getLocalName()) || !SVG.equals(root.getNamespaceURI())) return null;
        var nodes = root.getElementsByTagName("*");
        boolean text = false;
        for (int i = -1; i < nodes.getLength(); i++) {
            var node = i < 0 ? root : (Element) nodes.item(i);
            switch (node.getLocalName()) {
                case "text" -> text = true;
                case "script", "foreignObject", "image", "feImage", "animate", "animateTransform",
                     "animateMotion", "set" -> { return null; }
                default -> { }
            }
            var attrs = node.getAttributes();
            for (int a = 0; a < attrs.getLength(); a++) {
                var attr = attrs.item(a);
                if ("href".equals(attr.getLocalName()) && !attr.getNodeValue().strip().startsWith("#")) return null;
            }
        }
        var svg = new SvgPicture(data, region, width, height, fallback != null);
        // 包中有文字预览时先保留其原始尺寸，不能提前锁定本机缺省字形。
        if (!text || fallback == null) {
            var platform = new Fonts(List.of());
            var raster = svg.render(platform);
            if (raster == null || platform.missing && fallback != null) return null;
            if (!text || !platform.missing) return raster;
            fallback = raster;
        }
        return new Media(fallback.bytes(), fallback.format(), fallback.width(), fallback.height(), null, svg);
    }

    public Media resolve(Media fallback, Fonts fonts, Set<String> warnings) {
        try {
            var raster = render(fonts);
            if (raster != null && !fonts.missing) return raster;
            if (!preview && raster != null) {
                if (warnings != null) warnings.add("SVG 无兼容图片，缺少原始字体时使用替代字形");
                return raster;
            }
        } catch (IOException | RuntimeException invalid) {
            // 原图无法完整绘制时，沿用已裁剪和调色的兼容图。
        }
        if (warnings != null) warnings.add(preview ? "SVG 字体缺失或绘制不完整，已保留兼容图片" : "SVG 无兼容图片，已使用替代字形");
        // 兼容图片也是最终选定的像素。其派生的前景不能再次触发 SVG 解析。
        return new Media(fallback.bytes(), fallback.format(), fallback.width(), fallback.height(), fallback.layers(), null);
    }

    private Media render(Fonts fonts) throws IOException {
        fonts.missing = false;
        var context = LoaderContext.builder().externalResourcePolicy(ResourcePolicy.DENY_ALL)
                .preProcessor(fonts::selectFaces).build();
        var doc = new SVGLoader().load(new ByteArrayInputStream(data), null, context);
        if (doc == null || doc.isAnimated() || preview && fonts.missing) return null;
        var size = doc.size();
        if (!(size.width > 0 && size.height > 0 && Float.isFinite(size.width) && Float.isFinite(size.height))) return null;
        // SVG 的 viewport 保持原始比例。外层 DrawingML 再独立映射到目标矩形。
        // 目标按每磅 8 像素绘制，大图沿用图片调色的像素预算。没有声明尺寸时按原始像素测量。
        double density = Math.max(8, Math.min(16, 512 / Math.max(width, height)));
        double w = width > 0 && height > 0 ? width * density : size.width;
        double h = width > 0 && height > 0 ? height * density : size.height;
        double scale = Math.min(1, Math.sqrt(16 * 1024 * 1024 / (w * h)));
        int nx = Math.max(1, (int) Math.round(w * scale)), ny = Math.max(1, (int) Math.round(h * scale));
        if ((long) nx * ny > 16 * 1024 * 1024) {
            nx = Math.max(1, (int) (w * scale));
            ny = Math.max(1, (int) (h * scale));
            if ((long) nx * ny > 16 * 1024 * 1024) return null;
        }
        var pixels = new BufferedImage(nx, ny, BufferedImage.TYPE_INT_ARGB);
        var g = pixels.createGraphics();
        try {
            g.scale(nx / (double) size.width, ny / (double) size.height);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            // JSVG 2.2 的字体缓存键不含 PlatformSupport。不同文档或同一文档的两次输出不能互借字体。
            synchronized (SvgPicture.class) {
                FontResolver.clearFontCache();
                try {
                    doc.renderWithPlatform(fonts, g, new ViewBox(size));
                } finally {
                    FontResolver.clearFontCache();
                }
            }
        } finally {
            g.dispose();
        }
        for (int argb : ((DataBufferInt) pixels.getRaster().getDataBuffer()).getData()) {
            if ((argb >>> 24) != 0) {
                var result = PictureRegion.png(pixels);
                return region.original() ? result : region.render(result);
            }
        }
        return null;
    }

    public static final class Fonts implements PlatformSupport {
        private static final int MAX_WEIGHT = 1000;
        private final List<FontIndex.Source> supplied;
        // 不同数值字重可以落到同一字面。索引和字形只在本次导出内按文件读取一次。
        private final Map<FontIndex.Source, List<FontIndex>> indexed = new HashMap<>();
        private final Map<FontIndex.Source, Font[]> opened = new HashMap<>();
        private final Map<String, Font> resolved = new HashMap<>();
        private boolean missing;

        public Fonts(List<FontIndex.Source> supplied) { this.supplied = supplied; }

        @Override public ImageObserver imageObserver() { return null; }
        @Override public TargetSurface targetSurface() { return () -> {}; }

        // customFont 只有族名。按 SVG 继承的字重和斜体选择实际字体面，不在常规字形上再模拟粗体。
        private void selectFaces(DomElement node) {
            for (var child : node.children()) selectFaces(child);
            if (!("text".equals(node.tagName()) || "tspan".equals(node.tagName()))) return;
            String family = inherited(node, "font-family").split(",", 2)[0].strip().replace("'", "").replace("\"", "");
            if (family.isEmpty()) {
                missing = true;
                return;
            }
            String value = inherited(node, "font-weight");
            int weight = value.equals("bold") ? 700 : Xml.number(value, 400);
            if (weight < 1 || weight > MAX_WEIGHT) weight = 400;
            boolean italic = inherited(node, "font-style").equals("italic");
            String name = FontNames.fontKey(family);
            String key = "docx" + name + "w" + weight + (italic ? "i" : "n");
            if (!resolved.containsKey(key)) resolved.put(key, find(name, weight, italic));
            Font font = resolved.get(key);
            if (font == null) {
                missing = true;
                return;
            }
            var data = node.textContent();
            for (int i = -1; i < node.children().size(); i++) {
                for (var segment : data.contentAfterChildIndex(i)) {
                    if (font.canDisplayUpTo(segment.text()) >= 0) missing = true;
                }
            }
            node.setAttribute("font-family", key);
            node.setAttribute("font-weight", "400");
            node.setAttribute("font-style", "normal");
        }

        private static String inherited(DomElement node, String name) {
            for (var e = node; e != null; e = e.parent()) {
                String value = e.attribute(name);
                if (value != null && !value.isBlank() && !value.equals("inherit")) return value.strip();
            }
            return "";
        }

        @Override public Font customFont(String family) {
            var font = resolved.get(family);
            if (font == null) missing = true;
            return font;
        }

        // CSS Fonts 4 §5。先从目标字重升至上界，再从目标向下，最后才取超过上界的字面。
        // 例如只有 300 和 400 时，350 应取 300，不由文件名或目录次序决定。
        private static int weightRank(int target, int weight) {
            int top = target < 400 ? target : target <= 500 ? 500 : MAX_WEIGHT;
            int actual = Numbers.clamp(weight, 1, MAX_WEIGHT);
            if (actual > top) return actual - 1;
            return actual >= target ? actual - target : top - actual;
        }

        private Font find(String name, int weight, boolean italic) {
            Font best = null;
            int distance = Integer.MAX_VALUE;
            for (var file : supplied) {
                for (var face : indexed.computeIfAbsent(file, Fonts::index)) {
                    if (!face.names().contains(name) || (face.weight() >= 600) != (weight >= 600)
                            || face.italic() != italic) continue;
                    int score = weightRank(weight, face.weight()) + (file.explicitFile() ? 0 : MAX_WEIGHT);
                    if (score >= distance) continue;
                    var faces = opened.computeIfAbsent(file, Fonts::open);
                    if (face.faceIndex() >= faces.length) continue;
                    best = faces[face.faceIndex()];
                    distance = score;
                    if (distance == 0) return best;
                }
            }
            return best;
        }

        private static List<FontIndex> index(FontIndex.Source file) {
            try {
                return FontIndex.read(file.path());
            } catch (IOException ignored) {
                return List.of();
            }
        }

        private static Font[] open(FontIndex.Source file) {
            try {
                return Font.createFonts(file.path().toFile());
            } catch (IOException | FontFormatException ignored) {
                return new Font[0];
            }
        }
    }
}

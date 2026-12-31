package org.docplum.docx.internal.ooxml.opc;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.docplum.docx.internal.drawing.metafile.EmfBitmap;
import org.docplum.docx.internal.drawing.metafile.Metafile;
import org.docplum.docx.internal.drawing.svg.SvgPicture;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.ooxml.forms.WordForms;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import org.w3c.dom.Element;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 每个部件有独立的关系 ID 空间。解析内部引用时只访问当前 ZIP。 */
public final class WordPackage {
    private final PackageSource parts;
    private final long maxEmbeddedWorkbookBytes;
    private final WordForms forms = new WordForms();
    private final Map<String, Map<String, Relationship>> relationships = new HashMap<>();
    private final Map<String, XmlPart> layoutParts = new HashMap<>();
    private final Map<String, EmbeddedWorkbook> workbooks = new HashMap<>();
    private final Map<String, Media> images = new HashMap<>();
    private final Map<PictureRegion, Media> variants = new HashMap<>();
    private record SvgKey(PictureRegion region, String preview, float width, float height) {}
    private final Map<SvgKey, Media> svgImages = new HashMap<>();
    private final Set<String> warnings = new LinkedHashSet<>();
    private final UnicodeLayout unicode;

    record Relationship(String type, String target, boolean external) {}

    public WordPackage(PackageSource parts) {
        this(parts, UnicodeLayout.select(DocxDocument.UnicodeBackend.JDK), 0);
    }

    public WordPackage(PackageSource parts, UnicodeLayout unicode, long maxEmbeddedWorkbookBytes) {
        this.parts = parts;
        this.maxEmbeddedWorkbookBytes = maxEmbeddedWorkbookBytes;
        this.unicode = unicode;
    }

    public WordForms forms() { return forms; }
    public UnicodeLayout unicode() { return unicode; }
    public List<String> warnings() { return List.copyOf(warnings); }
    public void warn(String warning) { warnings.add(warning); }

    public String mainPart(boolean allowTemplate) throws IOException {
        String main = related("", "officeDocument");
        if (main == null) throw new IOException("未找到 DOCX 主文档关系");
        String prefix = "application/vnd.openxmlformats-officedocument.wordprocessingml.";
        String type = contentType(main, xml("[Content_Types].xml"));
        if (type.equals(prefix + "document.main+xml") || allowTemplate && type.equals(prefix + "template.main+xml")) {
            return main;
        }
        throw new IOException(allowTemplate ? "模板应为 Word DOCX 或 DOTX" : "文件类型不是 Word DOCX");
    }

    static String contentType(String main, Element types) {
        int dot = main.lastIndexOf('.');
        String extension = dot > main.lastIndexOf('/') ? main.substring(dot + 1) : "";
        String type = "";
        // OPC 先按部件名查 Override，只有未指定时才使用该扩展名的 Default。
        for (var entry : children(types)) {
            if (!"http://schemas.openxmlformats.org/package/2006/content-types".equals(entry.getNamespaceURI())) continue;
            if ("Override".equals(entry.getLocalName()) && ("/" + main).equalsIgnoreCase(entry.getAttribute("PartName"))) {
                type = entry.getAttribute("ContentType");
                break;
            }
            if ("Default".equals(entry.getLocalName()) && !extension.isEmpty()
                    && extension.equalsIgnoreCase(entry.getAttribute("Extension"))) {
                type = entry.getAttribute("ContentType");
            }
        }
        return type;
    }

    public boolean hasPart(String path) {
        return parts.contains(path);
    }

    public Element xml(String path) throws IOException {
        return xml(path, false);
    }

    /** 依赖导出字库的布局延迟到输出时。只保留已引用部件的内容，不共享 DOM 或 ZIP 句柄。 */
    public static final class XmlPart {
        private final String path;
        private final byte[] bytes;

        XmlPart(String path, byte[] bytes) {
            this.path = path;
            this.bytes = bytes;
        }

        public Element read() throws IOException {
            return parse(new ByteArrayInputStream(bytes), path);
        }
    }

    public XmlPart layoutPart(String path) throws IOException {
        var part = layoutParts.get(path);
        if (part != null) return part;
        try (var stream = parts.openPart(path)) {
            part = new XmlPart(path, stream.readAllBytes());
            layoutParts.put(path, part);
            return part;
        }
    }

    public Element xml(String path, boolean mainDocument) throws IOException {
        try (var stream = parts.openPart(path)) {
            return parse(stream, path, mainDocument);
        }
    }

    public byte[] controlData(String part, String id) throws IOException {
        String target = related(part, id, "activeXControlBinary");
        if (target == null || !hasPart(target)) return null;
        try (var stream = parts.openPart(target)) {
            // 可选 GUID、版本和 16 位数据块长度。后面的图像等流数据不属于表单值。
            return stream.readNBytes(16 + 4 + 0xffff);
        }
    }

    private Map<String, Relationship> relations(String part) throws IOException {
        var cached = relationships.get(part);
        if (cached != null) return cached;
        String path = relationshipPath(part);
        var result = hasPart(path) ? readRelationships(path, xml(path)) : Map.<String, Relationship>of();
        relationships.put(part, result);
        return result;
    }

    static String relationshipPath(String part) {
        int split = part.lastIndexOf('/') + 1;
        return part.substring(0, split) + "_rels/" + part.substring(split) + ".rels";
    }

    static Map<String, Relationship> readRelationships(String path, Element root) throws IOException {
        Map<String, Relationship> result = new HashMap<>();
        for (Element e : children(root)) {
            if (!e.getLocalName().equals("Relationship")) continue;
            String type = attr(e, "Type");
            String target = attr(e, "Target");
            boolean external = "External".equalsIgnoreCase(attr(e, "TargetMode"));
            String id = attr(e, "Id");
            if (id.isBlank() || result.containsKey(id)) throw new IOException("无效的关系 ID，部件 " + path);
            result.put(id, new Relationship(type.substring(type.lastIndexOf('/') + 1), target, external));
        }
        return result;
    }

    public EmbeddedWorkbook workbook(String part, String id, boolean object) throws IOException {
        var relation = relations(part).get(id);
        if (relation == null || !relation.type().equals("package")
                && !(object && relation.type().equals("oleObject"))) return null;
        var path = resolve(part, relation);
        if (path == null || !path.toLowerCase(Locale.ROOT).endsWith(".xlsx")) return null;
        if (!hasPart(path)) return null;
        // 多张图可经不同关系引用同一包。仅本次打开期间复用已验证的目录，不保留单元格或工作表 DOM。
        var workbook = workbooks.get(path);
        if (workbook == null) {
            workbook = new EmbeddedWorkbook(() -> parts.openPart(path), maxEmbeddedWorkbookBytes);
            workbooks.put(path, workbook);
        }
        return workbook;
    }

    private String resolve(String part, Relationship r) throws IOException {
        return resolve(part, r, this::hasPart);
    }

    static String resolve(String part, Relationship r, Predicate<String> exists) throws IOException {
        if (r == null || r.external() || r.target().isBlank()) return null;
        try {
            URI base = new URI(null, null, "/" + part, null);
            URI target = base.resolve(new URI(r.target().replace(" ", "%20"))).normalize();
            if (target.isAbsolute() || target.getRawAuthority() != null) return null;
            String path = target.getPath();
            if (path == null || !path.startsWith("/") || path.contains("/../") || path.contains("\\")) return null;
            String encoded = target.getRawPath().substring(1);
            return exists.test(encoded) ? encoded : path.substring(1);
        } catch (URISyntaxException | IllegalArgumentException ex) {
            throw new IOException("无法解析 DOCX 部件关系，来源 " + part, ex);
        }
    }

    public String related(String part, String type) throws IOException {
        for (var r : relations(part).values()) {
            if (r.type().equals(type) && !r.external()) return resolve(part, r);
        }
        return null;
    }

    public List<String> relatedParts(String part, String type) throws IOException {
        var paths = new ArrayList<String>();
        for (var r : relations(part).values()) {
            if (!r.type().equals(type)) continue;
            String path = resolve(part, r);
            if (path != null) paths.add(path);
        }
        return paths;
    }

    public String related(String part, String id, String type) throws IOException {
        var r = relations(part).get(id);
        return r != null && r.type().equals(type) ? resolve(part, r) : null;
    }

    public Element optional(String part, String type) throws IOException {
        var path = optionalPath(part, type);
        return path == null ? null : xml(path);
    }

    public XmlPart optionalLayoutPart(String part, String type) throws IOException {
        var path = optionalPath(part, type);
        return path == null ? null : layoutPart(path);
    }

    private String optionalPath(String part, String type) throws IOException {
        String path = related(part, type);
        if (path == null) return null;
        if (!hasPart(path)) {
            warnings.add("DOCX 缺少可选部件 " + path);
            return null;
        }
        return path;
    }

    public String hyperlink(String part, String id) throws IOException {
        var r = relations(part).get(id);
        return r == null || !r.type().equals("hyperlink") ? "" : safeLink(r.target());
    }

    public String safeLink(String value) {
        try {
            var uri = URI.create(value.replace(" ", "%20"));
            String scheme = uri.getScheme();
            if ("mailto".equalsIgnoreCase(scheme)
                    || (("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    && uri.getRawAuthority() != null)) return uri.toASCIIString();
        } catch (IllegalArgumentException ignored) {
            // 无效地址保留可见文字。
        }
        warnings.add("已忽略不支持的链接目标");
        return "";
    }

    // VML 的二色点阵与普通图片分开读取。先检查原始尺寸，遇到不支持的图案仍保留形状。
    public Long patternMask(String part, String id) throws IOException {
        var path = related(part, id, "image");
        if (path == null || !hasPart(path)) return null;
        try (var input = parts.openPart(path); var data = new MemoryCacheImageInputStream(input)) {
            var readers = ImageIO.getImageReaders(data);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(data, true, true);
                if (reader.getWidth(0) != CellFill.SIDE || reader.getHeight(0) != CellFill.SIDE) return null;
                var image = reader.read(0);
                long mask = 0;
                for (int y = 0; y < CellFill.SIDE; y++) {
                    for (int x = 0; x < CellFill.SIDE; x++) {
                        // 白点取主色，黑点取 color2。彩色图和透明像素不能当作黑白点阵。
                        int rgb = image.getRGB(x, y);
                        if (rgb != 0xFFFFFFFF && rgb != 0xFF000000) return null;
                        mask = (mask << 1) | (rgb & 1);
                    }
                }
                return mask;
            } catch (IndexOutOfBoundsException ignored) {
                // 能识别文件头的图像也可能没有任何可读取的帧。
                return null;
            } finally {
                reader.dispose();
            }
        }
    }

    public Media image(String part, String id, Element crop, Element fill) throws IOException {
        return image(part, id, crop, fill, null);
    }

    public Media drawingImage(String part, Element blip, Element crop, Element fill, PictureRegion.Tone tone,
                              float width, float height) throws IOException {
        String id = rel(blip, "embed");
        String svg = SvgPicture.reference(blip);
        String preview = related(part, id, "image");
        boolean direct = preview != null && preview.toLowerCase(Locale.ROOT).endsWith(".svg");
        if (svg.isEmpty() && !direct) return image(part, id, crop, fill, tone);
        // 平铺、图片编号和按源图测量的占位符使用图片像素数或像素密度。不要以输出 DPI 改变布局。
        if (child((Element) blip.getParentNode(), "tile") != null) width = height = 0;
        String path = direct ? preview : related(part, svg, "image");
        var region = PictureRegion.from(path, crop, fill, tone);
        var key = new SvgKey(region, preview, width, height);
        if (svgImages.containsKey(key)) return svgImages.get(key);
        Media fallback = null;
        if (!direct && preview != null && hasPart(preview)) {
            try {
                fallback = image(part, id, crop, fill, tone);
                if (fallback != null && (width <= 0 || height <= 0 || fallback.layers() != null)) return fallback;
            } catch (IOException invalid) {
                warnings.add("SVG 的兼容图片无法解码");
            }
        }
        Media result = null;
        if (path != null && hasPart(path)) {
            try (var input = parts.openPart(path)) {
                result = SvgPicture.read(input.readAllBytes(), region, width, height, fallback);
            } catch (IOException | RuntimeException invalid) {
                // 单个损坏的图像部件不能阻断同一文档的其余内容。
            }
        }
        if (result == null) {
            warnings.add(fallback == null ? "无法绘制 SVG 且没有可用的兼容图片" : "无法完整绘制 SVG，已保留兼容图片");
            result = fallback;
        }
        svgImages.put(key, result);
        return result;
    }

    public Media image(String part, String id, Element crop, Element fill, PictureRegion.Tone tone) throws IOException {
        String path = related(part, id, "image");
        if (path == null || !hasPart(path)) {
            warnings.add("未读取外链或缺失的图片");
            return null;
        }
        if (!images.containsKey(path)) {
            try (var input = parts.openPart(path)) {
                byte[] raw = input.readAllBytes();
                boolean emf = EmfBitmap.matches(raw);
                boolean wmf = !emf && Metafile.wmf(raw);
                byte[] raster = emf ? EmfBitmap.decode(raw) : wmf ? null : raw;
                var media = raster == null ? Metafile.decodePart(raw, wmf) : decode(raster);
                if (media == null) warnings.add(emf || wmf ? "图元文件含不支持的绘制记录或数据不完整" : "暂不支持的图片格式");
                images.put(path, media);
            }
        }
        Media source = images.get(path);
        if (source == null) return null;
        if (tone != null && (source.layers() != null || (long) source.width() * source.height() > 16 * 1024 * 1024)) {
            String effect = tone == PictureRegion.Tone.GRAY ? "灰度" : tone instanceof PictureRegion.Duotone ? "双色" : "颜色";
            warnings.add("未支持该图片的" + effect + "效果，已保留原有颜色");
            tone = null;
        }
        PictureRegion region = PictureRegion.from(path, crop, fill, tone);
        if (region.original()) return source;
        Media variant = variants.get(region);
        if (variant == null) {
            variant = region.render(source);
            variants.put(region, variant);
        }
        return variant;
    }

    private static Media decode(byte[] bytes) throws IOException {
        try (var data = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(data);
            if (!readers.hasNext()) return null;
            var reader = readers.next();
            try {
                reader.setInput(data);
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (format.equals("png") || format.equals("jpeg") || format.equals("gif")) {
                    return new Media(bytes, format, width, height);
                }
                // BMP、TIFF 等由 JDK 转成 PDF 可用的 PNG。
                return PictureRegion.pngIfSupported(reader.read(0));
            } finally {
                reader.dispose();
            }
        }
    }
}

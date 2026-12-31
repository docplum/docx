package org.docplum.docx.internal.ooxml.opc;

import org.docplum.docx.internal.ooxml.opc.WordPackage.Relationship;
import org.docplum.docx.internal.ooxml.opc.WordPackage.XmlPart;
import org.w3c.dom.Element;
import org.xml.sax.Attributes;
import org.xml.sax.helpers.DefaultHandler;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipInputStream;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 只读一层包内 XLSX。按 OPC 关系选择部件，流式读表格，不落盘、不打开链接。 */
public final class EmbeddedWorkbook {
    @FunctionalInterface interface Source {
        InputStream open() throws IOException;
    }
    @FunctionalInterface private interface Reader {
        void accept(String path, InputStream stream) throws IOException;
    }

    private final Source source;
    private final long maxBytes;
    private final String main;
    // 按包内次序保存目录。null 表示只登记了路径，内容仍从原始流读取。
    private final Map<String, byte[]> entries = new LinkedHashMap<>();
    private final Map<String, String> sheets = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, Relationship> relationships;

    EmbeddedWorkbook(Source source, long maxBytes) throws IOException {
        this.source = source;
        this.maxBytes = maxBytes;
        var packageInfo = index();
        main = unique("", WordPackage.readRelationships("_rels/.rels", required(packageInfo, "_rels/.rels")), "officeDocument");
        if (main == null || !WordPackage.contentType(main, required(packageInfo, "[Content_Types].xml"))
                .equals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml")) {
            throw new IOException("嵌入部件不是 XLSX 工作簿");
        }
        String rels = WordPackage.relationshipPath(main);
        var workbook = metadata(main, rels);
        var root = required(workbook, main);
        if (!root.getLocalName().equals("workbook") || !spreadsheet(root.getNamespaceURI())) {
            throw new IOException("无效的 XLSX 工作簿");
        }
        relationships = WordPackage.readRelationships(rels, required(workbook, rels));
        for (var sheet : children(child(root, "sheets"))) {
            if (!sheet.getLocalName().equals("sheet")) continue;
            if (sheets.put(attr(sheet, "name"), rel(sheet, "id")) != null) {
                throw new IOException("XLSX 工作表重名");
            }
        }
    }

    public static boolean spreadsheet(String uri) {
        return "http://schemas.openxmlformats.org/spreadsheetml/2006/main".equals(uri)
                || "http://purl.oclc.org/ooxml/spreadsheetml/main".equals(uri);
    }

    public String worksheet(String name) throws IOException {
        var relation = relationships.get(sheets.get(name));
        return relation != null && relation.type().equals("worksheet") ? resolve(main, relation) : null;
    }

    // OLE 对象需要能够唯一定位一张实际引用的图。不能仅凭 ZIP 里存在 chart1.xml 选图。
    public XmlPart singleChart() throws IOException {
        var drawing = new HashMap<String, String>();
        var readers = new HashMap<String, DefaultHandler>();
        for (String id : sheets.values()) {
            var ref = relationships.get(id);
            if (ref == null || !ref.type().equals("worksheet") && !ref.type().equals("chartsheet")) continue;
            String sheet = resolve(main, ref);
            if (sheet == null || !entries.containsKey(WordPackage.relationshipPath(sheet))) continue;
            readers.put(sheet, new DefaultHandler() {
                @Override public void startElement(String uri, String name, String qName, Attributes attrs) {
                    if (spreadsheet(uri) && name.equals("drawing")) {
                        String id = relationshipId(attrs);
                        if (id != null) drawing.merge(sheet, id, (a, b) -> "");
                    }
                }
            });
        }
        read(readers);
        if (drawing.isEmpty()) return null;
        // 另一个工作表有图片或形状不代表还有一张图表。每批按关系选取部件，
        // 不为每张表重新遍历 ZIP，也不把所有绘图的 DOM 留在内存里。
        var relations = metadata(drawing.keySet().stream().map(WordPackage::relationshipPath).toArray(String[]::new));
        var layers = new HashSet<String>();
        for (var ref : drawing.entrySet()) {
            String sheet = ref.getKey();
            String layer = linked(sheet, ref.getValue(), "drawing", relations.get(WordPackage.relationshipPath(sheet)));
            if (layer == null || !layers.add(layer)) return null;
        }
        var charts = new HashMap<String, String>();
        scan(layers, (name, stream) -> {
            var root = parse(stream, name);
            var frames = root.getElementsByTagNameNS(root.getNamespaceURI(), "graphicFrame");
            for (int i = 0; i < frames.getLength(); i++) {
                var data = child(child((Element) frames.item(i), "graphic"), "graphicData");
                var item = child(data, "chart");
                if (item != null) charts.merge(name, rel(item, "id"), (a, b) -> "");
            }
        });
        if (charts.size() != 1) return null;
        var target = charts.entrySet().iterator().next();
        String layer = target.getKey();
        var rels = WordPackage.relationshipPath(layer);
        String chart = linked(layer, target.getValue(), "chart", metadata(rels).get(rels));
        if (chart == null) return null;
        var found = new HashMap<String, XmlPart>();
        scan(Set.of(chart), (name, stream) -> found.put(name, new XmlPart(name, stream.readAllBytes())));
        return found.get(chart);
    }

    private String linked(String owner, String id, String type, Element rels) throws IOException {
        if (rels == null || id.isEmpty()) return null;
        var ref = WordPackage.readRelationships(WordPackage.relationshipPath(owner), rels).get(id);
        return ref != null && ref.type().equals(type) ? resolve(owner, ref) : null;
    }

    public String sharedStrings() throws IOException {
        return unique(main, relationships, "sharedStrings");
    }

    public void read(Map<String, ? extends DefaultHandler> parts) throws IOException {
        if (!parts.isEmpty()) scan(parts.keySet(), (name, stream) -> streamXml(stream, name, parts.get(name)));
    }

    private String resolve(String owner, Relationship relation) throws IOException {
        String target = WordPackage.resolve(owner, relation, entries::containsKey);
        return entries.containsKey(target) ? target : null;
    }

    private String unique(String owner, Map<String, Relationship> links, String type) throws IOException {
        String found = null;
        for (var link : links.values()) {
            if (!link.type().equals(type) || link.external()) continue;
            if (found != null) throw new IOException("XLSX 部件关系不唯一");
            found = resolve(owner, link);
        }
        return found;
    }

    private Map<String, Element> metadata(String... names) throws IOException {
        var result = new HashMap<String, Element>();
        scan(Set.of(names), (name, stream) -> result.put(name, parse(stream, name)));
        return result;
    }

    private static Element required(Map<String, Element> parts, String path) throws IOException {
        var part = parts.get(path);
        if (part == null) throw new IOException("缺少 XLSX 元数据");
        return part;
    }

    // 首遍必须读尽所有条目才能确定总展开量及重名。整份索引最多保留一个缓冲区的内容。
    private Map<String, Element> index() throws IOException {
        var info = new HashMap<String, Element>();
        try (var zip = new ZipInputStream(source.open())) {
            var all = new Bounded(zip, maxBytes);
            var scratch = new byte[8192];
            int free = scratch.length;
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                if (entries.containsKey(name)) throw new IOException("嵌入工作簿部件重名");
                byte[] content = null;
                if (name.equals("_rels/.rels") || name.equals("[Content_Types].xml")) {
                    info.put(name, parse(all, name));
                } else if (!entry.isDirectory() && free > 0) {
                    int n = all.readNBytes(scratch, 0, free);
                    // 只保留实际读至末尾的完整部件，不根据 ZIP 头声明的大小分配内存。
                    if (n > 0 && (n < free || all.read() == -1)) {
                        content = Arrays.copyOf(scratch, n);
                        free -= n;
                    }
                }
                all.finishEntry(scratch);
                entries.put(name, content);
            }
        }
        return info;
    }

    private void scan(Set<String> selected, Reader reader) throws IOException {
        // 一批部件按原顺序交给解析器。无法全部复用时仍然只顺序扫描一次。
        if (selected.stream().allMatch(name -> entries.get(name) != null)) {
            for (var entry : entries.entrySet()) {
                if (selected.contains(entry.getKey())) {
                    reader.accept(entry.getKey(), new ByteArrayInputStream(entry.getValue()));
                }
            }
            return;
        }
        // 首遍已确认部件唯一，读完所需部件即可停止。
        int pending = selected.size();
        try (var zip = new ZipInputStream(source.open())) {
            var all = new Bounded(zip, maxBytes);
            var scratch = new byte[8192];
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                if (!entry.isDirectory() && selected.contains(name)) {
                    reader.accept(name, all);
                    pending--;
                }
                all.finishEntry(scratch);
                if (pending == 0) break;
            }
        }
    }

    // 交给 XML 解析器的视图只读当前条目，解析器关闭视图时不能关闭整个 ZIP。
    private static final class Bounded extends InputStream {
        private final InputStream source;
        private long remaining;
        Bounded(InputStream source, long maxBytes) {
            this.source = source;
            remaining = maxBytes == 0 ? Long.MAX_VALUE : maxBytes;
        }
        void finishEntry(byte[] scratch) throws IOException {
            while (read(scratch) != -1) { /* 读取到条目末尾，校验长度和 CRC */ }
        }
        @Override public int read() throws IOException {
            int b = source.read();
            if (b >= 0 && --remaining < 0) throw new IOException("嵌入工作簿大小超限");
            return b;
        }
        @Override public int read(byte[] bytes, int off, int length) throws IOException {
            int n = source.read(bytes, off, remaining < length ? (int) remaining + 1 : length);
            if (n > 0 && (remaining -= n) < 0) throw new IOException("嵌入工作簿大小超限");
            return n;
        }
    }
}

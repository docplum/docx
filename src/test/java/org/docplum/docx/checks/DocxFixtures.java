package org.docplum.docx.checks;

import org.docplum.docx.DocxDocument;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.R;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.TYPES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;
import static org.docplum.docx.checks.WordXml.wordPartType;

/** 每次启动在独立临时目录生成试件。显式字体按调用顺序原样传入 SDK。 */
public final class DocxFixtures implements AutoCloseable {
    private final Path dir;
    private final Path[] fonts;
    private final List<String> fontNames;
    private final Set<String> missingFonts = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private int serial;

    public DocxFixtures(Path[] fonts) throws IOException {
        this.fonts = fonts.clone();
        fontNames = Arrays.stream(fonts).map(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)).toList();
        dir = Files.createTempDirectory("docplum-docx-test-");
    }

    public Path dir() {
        return dir;
    }

    public Path[] fonts() {
        return fonts.clone();
    }

    public List<String> fontNames() {
        return fontNames;
    }

    // 这些条件只识别命令行明确给出的字体文件名，不把系统回退字面视作同一份度量样本。
    public Optional<Path> findFont(String name) {
        int at = fontNames.indexOf(name.toLowerCase(Locale.ROOT));
        if (at >= 0) return Optional.of(fonts[at]);
        missingFonts.add(name);
        return Optional.empty();
    }

    public boolean hasFont(String name) {
        return findFont(name).isPresent();
    }

    public List<String> missingFonts() {
        return List.copyOf(missingFonts);
    }

    @Override public void close() throws IOException {
        try (var paths = Files.walk(dir)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    public Path input(String body, String cols, String relationships, Map<String, byte[]> parts) throws IOException {
        return input(body, cols, relationships, parts, PAGE, STYLES);
    }

    public Path input(String body, String cols, String relationships, Map<String, byte[]> parts,
                      String page, String styles) throws IOException {
        return input(body, cols, relationships, parts, page, styles, "");
    }

    /** 调用方可覆盖包关系与内容类型来构造无效输入。page 为 null 时由正文携带节属性。 */
    public Path input(String body, String cols, String relationships, Map<String, byte[]> parts,
                      String page, String styles, String background) throws IOException {
        String xml = """
                <w:document xmlns:w="%s" xmlns:r="%s"
                  xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math"
                  xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                  xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
                  %s<w:body>%s%s</w:body>
                </w:document>
                """.formatted(W, R, background, body, page == null ? "" : "<w:sectPr>" + page + cols + "</w:sectPr>");
        var entries = new HashMap<>(parts);
        String settingsType = parts.containsKey("word/settings.xml") ? wordPartType("settings") : "";
        String types = TYPES.replace("</Types>", settingsType + wordPartType("styles") + "</Types>");
        entries.putIfAbsent("[Content_Types].xml", types.getBytes(UTF_8));
        entries.putIfAbsent("_rels/.rels", rels(rel("doc", "officeDocument", "word/document.xml")).getBytes(UTF_8));
        entries.put("word/document.xml", xml.getBytes(UTF_8));
        entries.put("word/styles.xml", styles.getBytes(UTF_8));
        entries.put("word/_rels/document.xml.rels",
                rels(rel("s", "styles", "styles.xml") + relationships).getBytes(UTF_8));
        var path = dir.resolve("测试 " + ++serial + ".docx");
        return writePackage(path, entries);
    }

    public static Path writePackage(Path path, Map<String, byte[]> entries) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return path;
    }

    public Path modern(String body) throws IOException {
        return input(body, "", rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN));
    }

    /** 先核对输出流与页数契约。返回的 PDF 由用例关闭。 */
    public PDDocument pdf(DocxDocument doc) throws IOException {
        class Target extends ByteArrayOutputStream {
            boolean closed;
            @Override public void close() throws IOException { closed = true; super.close(); }
        }
        var stream = new Target();
        if (fonts.length > 0) doc = doc.withLayoutFonts(fonts);
        var result = doc.writePdf(stream);
        require(!stream.closed, "关闭了调用方传入的输出流");
        var file = Loader.loadPDF(stream.toByteArray());
        require(file.getNumberOfPages() == result.pages(), "页数与实际 PDF 不符");
        return file;
    }
}

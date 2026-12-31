package org.docplum.docx.checks;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.DocxDocument.OpenOptions;
import org.docplum.docx.FallbackLayout;
import org.docplum.docx.internal.ooxml.Xml;
import org.docplum.docx.internal.ooxml.opc.PackageSourceChecks;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.RandomAccessReadBuffer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.rejects;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;

/** 输入校验、原件保护、可复制正文与 PDF 元数据。 */
public record DocumentChecks(DocxFixtures docs) {
    public void run() throws IOException {
        PackageSourceChecks.run(docs);
        packageContentTypes();
        rejectedInput();
        openSources();
        configuredSources();
        outputTargets();
        filesAndText();
        documentMetadata();
    }

    private void checkPage(DocxDocument doc, String expected, int width, int height, String message) throws IOException {
        try (var pdf = docs.pdf(doc)) {
            require(pdf.getNumberOfPages() == 1, message + "，实际页数 " + pdf.getNumberOfPages());
            var box = pdf.getPage(0).getMediaBox();
            var actual = text(pdf, 1);
            require(actual.equals(expected) && box.getWidth() == width && box.getHeight() == height,
                    message + "，实际正文与纸张 " + actual + " " + box);
        }
    }

    private void openSources() throws IOException {
        String settings = "<w:settings xmlns:w=\"" + WordXml.W + "\"><w:documentProtection w:edit=\"readOnly\""
                + " w:enforcement=\"1\"/></w:settings>";
        var path = docs.input(para("ReadOnly"), "", rel("s1", "settings", "settings.xml"),
                Map.of("word/settings.xml", settings.getBytes(UTF_8)));
        byte[] data = Files.readAllBytes(path);
        checkPage(DocxDocument.open(path), "ReadOnly", 240, 120, "限制编辑的文档应能正常打开");
        var byName = DocxDocument.open(path.toString());
        var byFile = DocxDocument.open(path.toFile());
        checkPage(byName, "ReadOnly", 240, 120, "文件名输入的解析结果不同");
        checkPage(byFile, "ReadOnly", 240, 120, "File 输入的解析结果不同");
        rejects(() -> byName.writePdf(path.toFile()));
        rejects(() -> byFile.writePdf(path.toString()));
        require(Arrays.equals(data, Files.readAllBytes(path)), "文件名和 File 未保护原件");

        byte[] framed = new byte[data.length + 1];
        System.arraycopy(data, 0, framed, 1, data.length);
        var stream = new ByteArrayInputStream(framed) {
            @Override public int read(byte[] b, int off, int len) {
                return super.read(b, off, Math.min(len, 13));
            }
            @Override public boolean markSupported() { return false; }
            @Override public void reset() { throw new AssertionError("不应重置调用方输入流"); }
            @Override public void close() { throw new AssertionError("不应关闭调用方输入流"); }
        };
        stream.read();
        var fromStream = DocxDocument.open(stream);
        require(stream.read() == -1, "输入流没有读到末尾");
        var fromBytes = DocxDocument.open(data);
        DocxDocument random;
        try (var input = new RandomAccessReadBuffer(data)) {
            input.seek(19);
            random = DocxDocument.open(input, OpenOptions.DEFAULT.withStyleTemplate(path)
                    .withUnicodeBackend(DocxDocument.UnicodeBackend.JDK));
            require(!input.isClosed() && input.getPosition() == 19 && input.read() == (data[19] & 255),
                    "随机读输入须从零开始读取并恢复原位置");
        }
        rejects(() -> DocxDocument.open(new InputStream() {
            @Override public int read() throws IOException { throw new IOException("读取中断"); }
            @Override public void close() { throw new AssertionError("异常时不应关闭调用方输入流"); }
        }));
        Arrays.fill(data, (byte) 0);
        checkPage(fromBytes, "ReadOnly", 240, 120, "返回的视图不能依赖输入数组的寿命");
        checkPage(fromStream, "ReadOnly", 240, 120, "返回的视图不能依赖输入流的寿命");
        require(random.textBackends().unicode() == DocxDocument.UnicodeBackend.JDK, "关闭随机读输入后文字后端配置丢失");
        rejects(() -> random.withInteractiveForms().writePdf(path.toFile()));
        rejects(() -> fromBytes.writePdf(docs.dir()));
        checkPage(random, "ReadOnly", 240, 120, "关闭随机读输入后 PDF 内容不完整");
        try (var input = new RandomAccessReadBuffer(data)) {
            input.seek(12);
            rejects(() -> DocxDocument.open(input));
            require(!input.isClosed() && input.getPosition() == 12, "打开失败未归还随机读输入");
        }
        var untouched = new ByteArrayInputStream(data);
        try {
            DocxDocument.open(untouched, OpenOptions.DEFAULT.withMaxEmbeddedWorkbookBytes(-1));
            throw new AssertionError("负数限制必须拒绝");
        } catch (IllegalArgumentException expected) {
            require(untouched.available() == data.length, "无效配置消耗了流");
        }
        try {
            DocxDocument.open(untouched, null);
            throw new AssertionError("缺少配置时不应读取流");
        } catch (NullPointerException expected) {
            require(untouched.available() == data.length, "空配置消耗了流");
        }
    }

    private void configuredSources() throws IOException {
        var source = docs.input(para("Custom"), "", "", Map.of(), "", "<w:styles xmlns:w=\"" + WordXml.W + "\"/>");
        var defaults = OpenOptions.DEFAULT;
        var options = defaults
                .withFallbackLayout(FallbackLayout.WORD.withPaper(540, 720))
                .withRefreshControls(true).withEastAsianLocale(Locale.JAPAN)
                .withStyleTemplate(source).withUnicodeBackend(DocxDocument.UnicodeBackend.JDK)
                .withMaxEmbeddedWorkbookBytes(1024);
        byte[] bytes = Files.readAllBytes(source);
        try (var stream = new ByteArrayInputStream(bytes); var random = new RandomAccessReadBuffer(bytes)) {
            for (var other : List.of(DocxDocument.open(source, options), DocxDocument.open(source.toFile(), options),
                    DocxDocument.open(source.toString(), options), DocxDocument.open(bytes, options),
                    DocxDocument.open(stream, options), DocxDocument.open(random, options))) {
                checkPage(other, "Custom", 540, 720, "指定版式没有生效");
                require(other.textBackends().unicode() == DocxDocument.UnicodeBackend.JDK,
                        "配置在输入入口之间不一致");
                rejects(() -> other.writePdf(source));
            }
        }
        var reset = options.withStyleTemplate(null).withEastAsianLocale(null).withRefreshControls(false);
        require(reset.styleTemplate() == null && reset.eastAsianLocale() == null && !reset.refreshControls()
                && reset.maxEmbeddedWorkbookBytes() == 1024 && source.equals(options.styleTemplate())
                && Locale.JAPAN.equals(options.eastAsianLocale()) && options.refreshControls(), "替换选项影响了其他项或原配置");
        require(defaults.styleTemplate() == null && defaults.eastAsianLocale() == null && !defaults.refreshControls()
                && defaults.unicodeBackend() == DocxDocument.UnicodeBackend.AUTO && defaults.maxEmbeddedWorkbookBytes() == 0,
                "默认配置被修改");
        checkPage(DocxDocument.open(source), "Custom", 612, 792, "默认纸张配置被修改");
    }

    private void outputTargets() throws IOException {
        var input = docs.input(para("Export") + para("Caf&#233;"), "", "", Map.of());
        var doc = DocxDocument.open(Files.readAllBytes(input)).withLayoutFonts(docs.fonts());
        var pdfPath = docs.dir().resolve("输出 1/报告.pdf");
        var result = doc.writePdf(pdfPath.toFile());
        try (var pdf = Loader.loadPDF(pdfPath.toFile())) {
            require(result.pages() == 1 && text(pdf, 1).equals("ExportCafé"), "File PDF 输出不完整");
        }
        Files.writeString(pdfPath, "previous");
        require(doc.writePdf(pdfPath.toString()).equals(result), "PDF 文件名输出的页数或警告不同");
        try (var pdf = Loader.loadPDF(pdfPath.toFile())) {
            require(text(pdf, 1).equals("ExportCafé"), "PDF 文件名未替换已有输出");
        }
        var out = new ByteArrayOutputStream() {
            @Override public void close() { throw new AssertionError("不应关闭调用方输出流"); }
        };
        require(doc.writePdf(out).equals(result), "PDF 输出流的页数或警告不同");
        try (var pdf = Loader.loadPDF(out.toByteArray())) {
            require(text(pdf, 1).equals("ExportCafé"), "PDF 输出流正文不完整");
        }
        var failure = new OutputStream() {
            @Override public void write(int value) throws IOException { throw new IOException("写入中断"); }
            @Override public void close() { throw new AssertionError("异常时不应关闭调用方输出流"); }
        };
        rejects(() -> doc.writePdf(failure));
    }

    private void filesAndText() throws IOException {
        var input = docs.input(para("Office left implementation") + """
                <w:p><w:r><w:rPr><w:vanish/></w:rPr><w:t>Hidden</w:t></w:r>
                <w:r><w:rPr><w:webHidden/></w:rPr><w:t>PrintOnly</w:t></w:r></w:p>
                """ + para("&lt;script&gt; &amp;"), "", "", Map.of());
        var doc = DocxDocument.open(input);
        var before = Files.readAllBytes(input);
        rejects(() -> doc.withLayoutFonts(docs.fonts()).writePdf(input));
        require(Arrays.equals(before, Files.readAllBytes(input)), "原件被覆盖");
        try (var file = docs.pdf(doc)) {
            String s = text(file, 1);
            require(s.contains("OfficeleftimplementationPrintOnly") && !s.contains("Hidden")
                    && s.contains("<script>&"), "PDF 可复制文字错误 " + s);
        }
        var out = docs.dir().resolve("已有.pdf");
        Files.writeString(out, "保持原样");
        rejects(() -> doc.withLayoutFonts(docs.dir().resolve("missing.ttf")).writePdf(out));
        require(Files.readString(out).equals("保持原样"), "生成失败破坏了已有文件");
        var source = input.toRealPath();
        Files.delete(input);
        rejects(() -> doc.writePdf(source));
        doc.withLayoutFonts(docs.fonts()).writePdf(out);
        try (var file = Loader.loadPDF(out.toFile())) {
            require(text(file, 1).contains("PrintOnly"), "移除临时输入后仍应能更新已有的 PDF");
        }
    }

    private void documentMetadata() throws IOException {
        String relation = """
                <Relationship Id="cp" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties"
                  Target="metadata/author.xml"/>
                """;
        String main = rel("doc", "officeDocument", "word/document.xml");
        String core = """
                <cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
                        xmlns:d="http://purl.org/dc/elements/1.1/" xmlns:other="urn:other">
                  <cp:lastModifiedBy>Editor</cp:lastModifiedBy><other:creator>Other</other:creator>
                  %s
                </cp:coreProperties>
                """;
        String author = "周一 & Renée / 吴二";
        String filled = core.formatted("<d:creator>周一 &amp; Renée / 吴二</d:creator><d:language> zh-Hant-TW </d:language>");
        var source = docs.input(para("Body"), "", "", Map.of("_rels/.rels", rels(main + relation).getBytes(UTF_8),
                "metadata/author.xml", filled.getBytes(UTF_8)));
        var renderer = DocxDocument.open(source);
        var output = docs.dir().resolve("作者.pdf");
        renderer.withLayoutFonts(docs.fonts()).writePdf(output);
        try (var stream = docs.pdf(renderer); var path = Loader.loadPDF(output.toFile())) {
            for (var file : List.of(stream, path)) {
                var info = file.getDocumentInformation();
                require(author.equals(info.getAuthor()) && "DocPlum Docx 1.0".equals(info.getProducer())
                        && text(file, 1).equals("Body"), "PDF 作者、生成器或正文错误");
            }
        }
        for (String value : List.of(core.formatted(""), core.formatted("<d:creator>   </d:creator>"),
                core.formatted("<other:language>en</other:language><d:language>de-DE!</d:language>"),
                core.formatted("<d:language>und</d:language>"), core.formatted("<d:language>x-private</d:language>"),
                "<cp:coreProperties", filled)) {
            // 最后一组引用的是外部关系，即使包内恰有同名文件也不能采用。
            String link = value.equals(filled) ? relation.replace("/>", " TargetMode=\"External\"/>") : relation;
            var other = docs.input(para("Body"), "", "", Map.of("_rels/.rels", rels(main + link).getBytes(UTF_8),
                    "metadata/author.xml", value.getBytes(UTF_8)));
            var omitted = DocxDocument.open(other);
            try (var file = docs.pdf(omitted)) {
                var info = file.getDocumentInformation();
                require(info.getAuthor() == null && "DocPlum Docx 1.0".equals(info.getProducer())
                        && text(file, 1).equals("Body"), "缺少有效作者时不得借用编辑者、外部属性或上一份文档的作者");
            }
        }
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("Body"), "", "", Map.of())))) {
            require(file.getDocumentInformation().getAuthor() == null
                    && "DocPlum Docx 1.0".equals(file.getDocumentInformation().getProducer()),
                    "没有核心属性的文档也应写入 PDF 生成器");
        }
    }

    private void packageContentTypes() throws IOException {
        String type = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml";
        String types = """
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="XML" ContentType="%s"/>
                  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
                </Types>
                """.formatted(type);
        var path = docs.input(para("DefaultType"), "", "", Map.of("[Content_Types].xml", types.getBytes(UTF_8)));
        checkPage(DocxDocument.open(path), "DefaultType", 240, 120, "按主文档的扩展名查找默认内容类型");
        for (String invalid : List.of(types.replace("Extension=\"XML\"", "Extension=\"other\""),
                types.replace("</Types>", "<Override PartName=\"/word/document.xml\" ContentType=\"application/xml\"/></Types>"),
                types.replace("document.main", "template.main"))) {
            var other = docs.input(para("IncorrectType"), "", "", Map.of("[Content_Types].xml", invalid.getBytes(UTF_8)));
            rejects(() -> DocxDocument.open(other));
        }
    }

    private void rejectedInput() throws IOException {
        var file = docs.input("<w:p>", "", "", Map.of());
        rejects(() -> DocxDocument.open(file));
        byte[] dtd = "<!DOCTYPE a><a/>".getBytes(UTF_8);
        rejects(() -> Xml.parse(new ByteArrayInputStream(dtd), "test.xml"));
        rejects(() -> Xml.parse(new ByteArrayInputStream(dtd), "word/document.xml", true));
        String equation = "<w:p data=\"" + "&quot;".repeat(60_000) + "\"/>";
        DocxDocument.open(docs.input(equation + para("X"), "", "", Map.of()));
        byte[] large = ("<a x=\"" + "&quot;".repeat(1_000_001) + "\"/>").getBytes(UTF_8);
        rejects(() -> Xml.parse(new ByteArrayInputStream(large), "word/document.xml", true));
    }
}

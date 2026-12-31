package org.docplum.docx.cli;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.DocxDocument.OpenOptions;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.Loader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.TYPES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;

/** 绑定控件缓存与外部样式模板。 */
public record TemplateChecks(DocxFixtures docs) {
    public void run() throws IOException {
        controlCaches();
        styleTemplate();
    }

    private void controlCaches() throws IOException {
        // 正文标题绑定了一个不同的属性值，页眉日期的绑定目标则缺失。两种情况都按缓存排版。
        String properties = """
                <c:coreProperties xmlns:c="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
                        xmlns:d="http://purl.org/dc/elements/1.1/"><d:title>HiddenTitle</d:title></c:coreProperties>
                """;
        String core = """
                <Relationship Id="cp" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties"
                  Target="docProps/core.xml"/>
                """;
        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4320"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="2760"/><w:gridCol w:w="1560"/></w:tblGrid>
                  <w:tr><w:tc><w:p><w:r><w:t>%s</w:t></w:r></w:p></w:tc>
                    <w:sdt><w:sdtPr>%s</w:sdtPr><w:sdtContent>
                      <w:tc><w:p><w:r><w:t>%s</w:t></w:r></w:p></w:tc>
                    </w:sdtContent></w:sdt></w:tr>
                </w:tbl>
                """;
        String title = """
                <w:dataBinding w:storeItemID="{6C3C8BC8-F283-45AE-878A-BAB7291924A1}"
                  w:prefixMappings="xmlns:c='http://schemas.openxmlformats.org/package/2006/metadata/core-properties' xmlns:d='http://purl.org/dc/elements/1.1/'"
                  w:xpath="/c:coreProperties[1]/d:title[1]"/><w:text/>
                """;
        String date = """
                <w:dataBinding w:storeItemID="{55AF091B-3C7A-41E3-B477-F2FDAA23CFDA}"
                  w:prefixMappings="xmlns:c='http://schemas.microsoft.com/office/2006/coverPageProps'"
                  w:xpath="/c:CoverPageProperties[1]/c:PublishDate[1]"/><w:date w:fullDate="2021-10-03T00:00:00Z"/>
                """;
        String header = "<w:hdr xmlns:w=\"" + W + "\">" + table.formatted("Label", date, "February") + "</w:hdr>";
        var source = docs.input(table.formatted("Title", title, "Saved"), "<w:headerReference w:type=\"default\" r:id=\"f\"/>",
                rel("f", "header", "header.xml"), Map.of("word/header.xml", header.getBytes(UTF_8),
                        "_rels/.rels", rels(rel("doc", "officeDocument", "word/document.xml") + core).getBytes(UTF_8),
                        "docProps/core.xml", properties.getBytes(UTF_8)));
        var doc = DocxDocument.open(source);
        try (var file = docs.pdf(doc)) {
            var value = text(file, 1);
            require(value.contains("February") && value.contains("Saved") && !value.contains("HiddenTitle")
                            && value.indexOf("February") == value.lastIndexOf("February")
                            && value.indexOf("Saved") == value.lastIndexOf("Saved"),
                    "PDF 内容控件缓存丢失、重复或被意外刷新 " + value);
        }

        var refresh = OpenOptions.DEFAULT.withRefreshControls(true);
        var updated = DocxDocument.open(source, refresh);
        try (var file = docs.pdf(updated)) {
            String value = text(file, 1);
            require(value.contains("HiddenTitle") && value.contains("Label") && !value.contains("February")
                    && !value.contains("Saved"), "PDF 标题或缺失的发布日期没有刷新 " + value);
        }
        var out = docs.dir().resolve("更新.pdf");
        Main.convert(new String[]{source.toString(), out.toString(), "--refresh-controls"});
        try (var cli = Loader.loadPDF(out.toFile()); var initial = docs.pdf(DocxDocument.open(source))) {
            require(text(cli, 1).contains("HiddenTitle") && !text(cli, 1).contains("February")
                            && !text(cli, 1).contains("Saved") && text(initial, 1).contains("Saved"),
                    "命令行刷新与 Java 不一致，或刷新污染了原始文档");
        }

        String content = """
                <w:p><w:sdt><w:sdtPr>%s</w:sdtPr><w:sdtContent>
                  <w:r><w:rPr><w:b/></w:rPr><w:t>Old</w:t></w:r><w:r><w:t>Part</w:t></w:r>
                </w:sdtContent></w:sdt></w:p>
                """;
        var coreParts = Map.of("_rels/.rels", rels(rel("doc", "officeDocument", "word/document.xml") + core).getBytes(UTF_8),
                "docProps/core.xml", properties.replace("HiddenTitle", "AB").getBytes(UTF_8));
        var noTitle = new HashMap<>(coreParts);
        noTitle.put("docProps/core.xml", properties.replace("HiddenTitle", "").getBytes(UTF_8));
        for (boolean hint : new boolean[]{true, false}) {
            String flag = hint ? "<w:showingPlcHdr/>" : "<w:showingPlcHdr w:val=\"0\"/>";
            String field = table.formatted("Label", flag + title, "Prompt");
            var empty = DocxDocument.open(docs.input(field, "", "", noTitle), refresh);
            var filled = DocxDocument.open(docs.input(field, "", "", coreParts), refresh);
            try (var blankPdf = docs.pdf(empty); var filledPdf = docs.pdf(filled)) {
                require(text(blankPdf, 1).equals(hint ? "LabelPrompt" : "Label"), "空绑定只保留明确标出的占位提示");
                require(text(filledPdf, 1).equals("LabelAB"), "有值的绑定应替换占位提示或旧值");
            }
        }
        String styled = "<w:rPr><w:sz w:val=\"28\"/></w:rPr>" + title;
        String block = "<w:sdt><w:sdtPr>" + styled + "</w:sdtPr><w:sdtContent/></w:sdt>";
        var spaced = new HashMap<>(coreParts);
        spaced.put("docProps/core.xml", properties.replace("HiddenTitle", " AB ").getBytes(UTF_8));
        var spacedDoc = SourceProbe.read(docs.input(block, "", "", spaced), SourceProbe.WORD, refresh);
        require(spacedDoc.style(" AB ").size() == 14, "控件刷新时丢失了属性值自身的首尾空格或字号");
        String same = content.formatted(styled).replace("Old", "A").replace("Part", "B")
                .replace("<w:b/>", "<w:sz w:val=\"24\"/>");
        String changed = same.replace(">B<", ">C<");
        String trimmed = same.replace(">A<", "> A <").replace(">B<", "> B <");
        for (String field : List.of(block, same, trimmed, changed)) {
            var result = DocxDocument.open(docs.input(field, "", "", coreParts), refresh);
            try (var file = docs.pdf(result)) {
                var sizes = fontSizes(file);
                boolean unchanged = field.equals(same) || field.equals(trimmed);
                require(text(file, 1).equals("AB") && sizes.get("A") == (unchanged ? 12 : 14)
                        && sizes.get("B") == (unchanged ? 9 : 14), "空块或多段标题的控件格式错误 " + sizes);
            }
        }
        String mapped = "<w:rPr><w:b/><w:sz w:val=\"20\"/></w:rPr>" + date.replace("00Z\"/>", """
                00Z"><w:dateFormat w:val="dddd, d MMMM yyyy"/><w:lid w:val="en-GB"/>
                <w:storeMappedDataAs w:val="dateTime"/></w:date>""");
        String ds = """
                <s:datastoreItem xmlns:s="http://schemas.openxmlformats.org/officeDocument/2006/customXml"
                       s:itemID="{55af091b-3c7a-41e3-b477-f2fdaa23cfda}"/>
                """;
        String cover = """
                <CoverPageProperties xmlns="http://schemas.microsoft.com/office/2006/coverPageProps">
                  <PublishDate>2024-03-04T12:00:00</PublishDate>
                </CoverPageProperties>
                """;
        var parts = new HashMap<String, byte[]>();
        String links = "";
        for (String id : List.of("a", "b")) {
            links += rel(id, "customXml", "../customXml/" + id + ".xml");
            boolean wrong = id.equals("a");
            parts.put("customXml/" + id + ".xml", (wrong ? cover.replace("2024", "1999") : cover).getBytes(UTF_8));
            parts.put("customXml/_rels/" + id + ".xml.rels",
                    rels(rel("item", "customXmlProps", id + ".props.xml")).getBytes(UTF_8));
            parts.put("customXml/" + id + ".props.xml", (wrong ? ds.replace("55af", "54af") : ds).getBytes(UTF_8));
        }
        String body = content.formatted(mapped) + content.formatted(mapped.replace("PublishDate[1]", "PublishDate[2]"))
                .replace("Old", "Index") + content.formatted(mapped.replace("coverPageProps", "other")).replace("Old", "Other")
                + content.formatted(title.replace("<w:text/>", "<w:richText/>")).replace("Old", "Rich");
        var boundSource = docs.input(body, "", links, parts);
        var bound = DocxDocument.open(boundSource, refresh);
        var dateStyle = SourceProbe.read(boundSource, SourceProbe.WORD, refresh).style("Monday");
        require(dateStyle.size() == 10 && dateStyle.bold() && dateStyle.color().equals("000000"),
                "日期没有按控件文字样式刷新");
        try (var file = docs.pdf(bound)) {
            String value = text(file, 1);
            require(value.contains("Monday,4March2024") && !value.contains("Old") && !value.contains("1999")
                    && value.contains("IndexPart") && value.contains("OtherPart") && value.contains("RichPart"),
                    "日期控件跨包关系、分段缓存或未支持绑定的保留错误 " + value);
        }
        parts.put("customXml/b.xml", "<broken".getBytes(UTF_8));
        var bad = DocxDocument.open(docs.input(content.formatted(mapped), "", links, parts), refresh);
        try (var file = docs.pdf(bad)) {
            require(text(file, 1).contains("Old") && !bad.warnings().isEmpty(), "绑定损坏时须保留缓存并告警");
        }
    }

    private void styleTemplate() throws IOException {
        String styles = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:styleId="Doc" w:default="1"><w:name w:val="Normal"/>
                  <w:rPr><w:sz w:val="20"/><w:color w:val="112233"/></w:rPr></w:style>
                <w:style w:type="paragraph" w:styleId="Extra"><w:name w:val="Unmatched"/>
                  <w:basedOn w:val="Doc"/><w:rPr><w:i/></w:rPr></w:style>
                <w:style w:type="paragraph" w:styleId="List"><w:name w:val="Steps"/>
                  <w:pPr><w:numPr><w:numId w:val="5"/></w:numPr></w:pPr></w:style>
                <w:style w:type="paragraph" w:styleId="Child"><w:name w:val="Next step"/>
                  <w:basedOn w:val="List"/></w:style>
                </w:styles>
                """);
        String tmpl = """
                <w:styles xmlns:w="%s">
                  <w:style w:type="paragraph" w:styleId="Doc"><w:name w:val="Base"/>
                    <w:rPr><w:sz w:val="26"/></w:rPr></w:style>
                  <w:style w:type="paragraph" w:styleId="New"><w:name w:val="NORMAL"/><w:basedOn w:val="Doc"/>
                    <w:rPr><w:color w:val="005599"/></w:rPr></w:style>
                  <w:style w:type="character" w:styleId="Extra"><w:name w:val="Unmatched"/>
                    <w:rPr><w:sz w:val="40"/></w:rPr></w:style>
                  <w:style w:type="paragraph" w:styleId="C"><w:name w:val="Next step"/><w:basedOn w:val="L"/></w:style>
                  <w:style w:type="paragraph" w:styleId="L"><w:name w:val="Steps"/><w:basedOn w:val="New"/>
                    <w:pPr><w:numPr><w:numId w:val="0"/></w:numPr></w:pPr></w:style>
                </w:styles>
                """.formatted(W);
        String numbering = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="0">
                  <w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%%1."/></w:lvl>
                </w:abstractNum><w:num w:numId="5"><w:abstractNumId w:val="0"/></w:num></w:numbering>
                """.formatted(W);
        String body = para("A") + """
                <w:p><w:pPr><w:pStyle w:val="Extra"/></w:pPr><w:r><w:t>B</w:t></w:r>
                  <w:r><w:rPr><w:sz w:val="22"/></w:rPr><w:t>C</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="List"/></w:pPr><w:r><w:t>D</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="List"/><w:numPr><w:numId w:val="0"/></w:numPr></w:pPr>
                  <w:r><w:t>E</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="Child"/></w:pPr><w:r><w:t>F</w:t></w:r></w:p>
                """;
        String settings = "<w:settings xmlns:w=\"" + W + "\"><w:linkStyles/></w:settings>";
        String links = rel("set", "settings", "settings.xml") + rel("num", "numbering", "numbering.xml");
        var source = docs.input(body, "", links, Map.of("word/settings.xml", settings.getBytes(UTF_8),
                "word/numbering.xml", numbering.getBytes(UTF_8)), PAGE, styles);
        var saved = SourceProbe.read(source).style("A");
        require(saved.color().equals("112233") && saved.size() == 10, "未传模板时不得同步");
        for (boolean dotx : new boolean[]{true, false}) {
            var template = docs.input(para("TemplateBody"), "", "",
                    Map.of("[Content_Types].xml", (dotx ? TYPES.replace("document.main", "template.main") : TYPES)
                            .getBytes(UTF_8)), PAGE, tmpl);
            if (dotx) template = Files.move(template, docs.dir().resolve("样式.dotx"));
            byte[] before = Files.readAllBytes(template);
            var options = OpenOptions.DEFAULT.withStyleTemplate(template);
            var doc = DocxDocument.open(source, options);
            var stylesRead = SourceProbe.read(source, SourceProbe.WORD, options);
            require(stylesRead.style("A").color().equals("005599") && stylesRead.style("B").italic()
                            && stylesRead.style("B").color().equals("005599") && stylesRead.style("C").size() == 11,
                    "模板匹配、父样式或直接格式错误");
            try (var file = docs.pdf(doc)) {
                var value = text(file, 1);
                require(value.equals("ABC1.DE2.F"), "模板误改本地编号或导入正文 " + value);
                var sizes = fontSizes(file);
                require(sizes.get("A") == 13 && sizes.get("B") == 13 && sizes.get("C") == 11
                        && sizes.get("D") == 13 && sizes.get("E") == 13, "PDF 没有应用模板继承和直接格式 " + sizes);
            }
            var output = docs.dir().resolve("模板.pdf");
            Main.convert(new String[]{source.toString(), output.toString(), "--refresh-controls", "--style-template",
                    template.toString(), "--missing-symbol", "blank"});
            try (var cli = Loader.loadPDF(output.toFile())) {
                require(text(cli, 1).equals("ABC1.DE2.F") && fontSizes(cli).get("A") == 13,
                        "命令行未正确组合样式模板与控件刷新选项");
            }
            try {
                doc.withMissingSymbol(DocxDocument.MissingSymbol.BLANK).writePdf(template);
                throw new AssertionError("不应覆盖模板");
            } catch (IOException expected) {
                require(Arrays.equals(before, Files.readAllBytes(template)), "模板被写入");
            }
        }
        Path missing = docs.dir().resolve("不存在.dotx");
        var options = OpenOptions.DEFAULT.withStyleTemplate(missing);
        for (String flag : List.of("", "<w:linkStyles w:val=\"0\"/>")) {
            var disabled = docs.input(body, "", links, Map.of("word/numbering.xml", numbering.getBytes(UTF_8),
                    "word/settings.xml", settings.replace("<w:linkStyles/>", flag).getBytes(UTF_8)), PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(disabled, options))) {
                require(fontSizes(file).get("A") == saved.size(), "未开启 linkStyles 时不应读取本地模板");
            }
        }
        try {
            DocxDocument.open(source, options);
            throw new AssertionError("显式传入的模板不存在时应报告错误");
        } catch (IOException expected) {
            require(expected.getMessage().contains("模板"), "模板错误信息不明确");
        }
    }
}

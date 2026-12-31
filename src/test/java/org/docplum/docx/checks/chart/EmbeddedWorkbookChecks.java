package org.docplum.docx.checks.chart;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.DocxDocument.OpenOptions;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.apache.pdfbox.io.RandomAccessReadBuffer;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.R;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;
import static org.docplum.docx.checks.chart.ChartSamples.DRAWING;

/** 嵌入工作簿、缓存、公式已保存结果及 OLE 预览。 */
public record EmbeddedWorkbookChecks(DocxFixtures docs) {
    public void run() throws IOException {
        embeddedCharts(DRAWING);
    }

    private static byte[] xlsx(Map<String, String> parts) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var entry : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private Path workbookChart(String drawing, String chart, byte[] book, String relationship) throws IOException {
        return docs.input(drawing, "", rel("chart", "chart", "charts/chart.xml"), Map.of(
                "word/charts/chart.xml", chart.getBytes(UTF_8),
                "word/charts/_rels/chart.xml.rels", rels(relationship).getBytes(UTF_8),
                "word/embeddings/table.xlsx", book));
    }

    private void sharedWorkbook(String drawing, String chart, String link, Map<String, String> content) throws IOException {
        checkSource(drawing, chart, link, content);
        var parts = new java.util.LinkedHashMap<>(content);
        byte[] media = new byte[512 * 1024];
        new java.util.Random(19).nextBytes(media);
        parts.put("tail.bin", java.util.Base64.getEncoder().encodeToString(media));
        checkSource(drawing, chart, link, parts);
        // 同时需要小元数据和不能留在读缓冲区中的工作表，仍须读至工作表末尾。
        parts.compute("data/tabs/s.xml", (k, v) -> v.replace("<sheetData>", "<sheetData>" + " ".repeat(32768)));
        checkSource(drawing, chart, link, parts);
    }

    private void checkSource(String drawing, String chart, String link, Map<String, String> parts) throws IOException {
        byte[] book = xlsx(parts);
        long size = parts.values().stream().mapToLong(v -> v.getBytes(UTF_8).length).sum();
        var pair = docs.input(drawing + drawing.replace("r:id=\"chart\"", "r:id=\"other\""), "",
                rel("chart", "chart", "charts/chart.xml") + rel("other", "chart", "charts/other.xml"),
                Map.of("word/charts/chart.xml", chart.getBytes(UTF_8),
                        "word/charts/other.xml", chart.getBytes(UTF_8),
                        "word/charts/_rels/chart.xml.rels", rels(link).getBytes(UTF_8),
                        "word/charts/_rels/other.xml.rels", rels(link).getBytes(UTF_8),
                        "word/embeddings/table.xlsx", book));
        try (var source = new RandomAccessReadBuffer(Files.readAllBytes(pair)) {
            long bytes;
            @Override public int read(byte[] data, int off, int len) throws IOException {
                int count = super.read(data, off, len);
                if (count > 0) bytes += count;
                return count;
            }
        }) {
            var doc = DocxDocument.open(source, OpenOptions.DEFAULT.withMaxEmbeddedWorkbookBytes(size));
            require(ChartSamples.chartText(docs, doc).split("Ledger", -1).length == 3 && source.bytes < 2 * source.length()
                    && source.getPosition() == 0, "重复读取整份工作簿或未恢复位置 " + source.bytes + "/" + source.length());
        }
        var capped = DocxDocument.open(pair, OpenOptions.DEFAULT.withMaxEmbeddedWorkbookBytes(size - 1));
        require(!ChartSamples.chartText(docs, capped).contains("Ledger") && capped.warnings().stream().anyMatch(v -> v.contains("超限")),
                "首遍核对必须计入未引用部件");
    }

    private void embeddedCharts(String drawing) throws IOException {
        String sheet = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
        String ns = "http://schemas.openxmlformats.org/drawingml/2006/chart";
        String link = rel("book", "package", "../embeddings/table.xlsx");
        var parts = new java.util.LinkedHashMap<String, String>();
        parts.put("data/tabs/s.xml", """
                <worksheet xmlns="%s"><sheetData>
                  <row r="1"><c r="B1" t="s"><v>2</v></c></row>
                  <row r="2"><c r="A2" t="s"><v>0</v></c><c r="B2"><v>29</v></c></row>
                  <row r="3"><c r="A3" t="str"><f>777+8</f></c><c r="B3"><f>122+3</f></c></row>
                  <row r="4"><c r="A4" t="inlineStr"><is><t>South</t></is></c><c r="B4"><f>1000+77</f><v>73</v></c></row>
                </sheetData></worksheet>
                """.formatted(sheet));
        parts.put("data/book.xml", """
                <workbook xmlns="%s" xmlns:r="%s"><sheets>
                  <sheet name="Q1 Data" sheetId="9" r:id="tab"/>
                </sheets></workbook>
                """.formatted(sheet, R));
        parts.put("[Content_Types].xml", """
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Override PartName="/data/book.xml"
                    ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                </Types>
                """);
        parts.put("_rels/.rels", rels(rel("book", "officeDocument", "data/book.xml")));
        parts.put("data/_rels/book.xml.rels", rels(rel("tab", "worksheet", "tabs/s.xml")
                + rel("ss", "sharedStrings", "strings.xml")));
        parts.put("data/strings.xml", """
                <sst xmlns="%s"><si><r><t>Nor</t></r><r><t>th</t></r><rPh sb="0" eb="1"><t>IGNORE</t></rPh></si>
                  <si><t>Unused</t></si><si><t>Ledger</t></si></sst>
                """.formatted(sheet));
        parts.put("unused.bin", "x".repeat(1024));
        String series = """
                <c:ser><c:idx val="0"/><c:order val="0"/>
                  <c:tx><c:strRef><c:f>'Q1 Data'!$B$1</c:f></c:strRef></c:tx>
                  <c:cat><c:strRef><c:f>'Q1 Data'!$A$2:$A$1048576</c:f></c:strRef></c:cat>
                  <c:val><c:numRef><c:f>'Q1 Data'!$B$2:$B$1048576</c:f></c:numRef></c:val>
                </c:ser>
                """;
        String chart = """
                <c:chartSpace xmlns:c="%s" xmlns:r="%s"><c:chart><c:autoTitleDeleted val="1"/><c:plotArea>
                  <c:barChart><c:barDir val="col"/><c:grouping val="clustered"/>%s
                    <c:dLbls><c:showVal val="1"/></c:dLbls></c:barChart><c:catAx/><c:valAx/>
                </c:plotArea><c:legend><c:legendPos val="b"/></c:legend></c:chart>
                  <c:externalData r:id="book"><c:autoUpdate val="1"/></c:externalData></c:chartSpace>
                """.formatted(ns, R, series);
        drawing = drawing.replace("2540000", "4953000").replace("1016000", "2857500");
        sharedWorkbook(drawing, chart, link, parts);
        byte[] book = xlsx(parts);
        long size = parts.values().stream().mapToLong(v -> v.getBytes(UTF_8).length).sum();
        var path = workbookChart(drawing, chart, book, link);
        for (long limit : List.of(0L, size, size - 1)) {
            var options = OpenOptions.DEFAULT.withMaxEmbeddedWorkbookBytes(limit);
            var doc = DocxDocument.open(path, options);
            boolean allowed = limit != size - 1;
            var copy = DocxDocument.open(Files.readAllBytes(path), options);
            try (var pdf = docs.pdf(doc)) {
                var text = text(pdf, 1);
                require(text.equals(ChartSamples.chartText(docs, copy)) && copy.warnings().equals(doc.warnings()),
                        "内存输入的工作簿回读结果或超限提示与文件不同 " + limit);
                for (String expected : List.of("Ledger", "North", "South", "29", "73")) {
                    require(text.contains(expected) == allowed,
                            "工作簿展开上限或引用结果错误 " + limit + " " + expected + " " + text);
                }
                require(!text.contains("IGNORE") && !text.contains("1077") && !text.contains("777")
                        && !text.contains("125") && !text.contains("Unused"), "错误执行公式或把拼音当标签");
            }
            require(doc.warnings().stream().anyMatch(v -> v.contains("超限")) != allowed, "嵌入工作簿超限提示错误");
        }
        // 恢复明确的空文字，不让空字符串变成自动序号。无保存结果的公式仍缺值。
        String cell = "<c r=\"A3\" t=\"str\"><f>777+8</f></c>";
        for (String value : List.of(cell, "", "<c r=\"A3\" t=\"inlineStr\"/>",
                "<c r=\"A3\" t=\"inlineStr\"><is><t/></is></c>", "<c r=\"A3\" t=\"s\"><v>1</v></c>",
                "<c r=\"A3\" t=\"str\"><f>777+8</f><v/></c>")) {
            var data = new java.util.LinkedHashMap<>(parts);
            data.compute("data/strings.xml", (key, raw) -> raw.replace("Unused", ""));
            data.compute("data/tabs/s.xml", (key, raw) -> raw.replace(cell, value)
                    .replace("<f>122+3</f>", "<f>122+3</f><v>51</v>"));
            var doc = DocxDocument.open(workbookChart(drawing, chart, xlsx(data), link));
            boolean missing = !value.contains("<v") && !value.contains("<t/");
            try (var file = docs.pdf(doc)) {
                String text = text(file, 1);
                require(text.contains("51") && !text.contains("777") && !text.contains("125")
                                && text.contains(missing ? "North2South" : "NorthSouth"),
                        "空文字与缺值没有区分 " + value + text);
            }
        }
        String saved = series.replace("val=\"0\"", "val=\"1\"").replace("</c:numRef>",
                "<c:numCache><c:ptCount val=\"3\"/><c:pt idx=\"1\"><c:v>47</c:v></c:pt></c:numCache></c:numRef>");
        var sparse = DocxDocument.open(workbookChart(drawing, chart.replace(series, saved), book, link));
        try (var file = docs.pdf(sparse)) {
            var text = text(file, 1);
            require(text.contains("Ledger") && text.contains("47") && !text.contains("29") && !text.contains("73"),
                    "工作簿填补了显式稀疏缓存的空位");
        }
        // 首系列缺分类或只提供部分分类。首个明示值优先，后续系列只补缺口。
        String names = """
                <c:cat><c:strLit><c:ptCount val="3"/><c:pt idx="0"><c:v>East</c:v></c:pt>
                  <c:pt idx="1"><c:v/></c:pt></c:strLit></c:cat>""";
        for (String categories : List.of("", names)) {
            String lead = series.replaceFirst("(?s)<c:cat>.*?</c:cat>", categories);
            var doc = DocxDocument.open(workbookChart(drawing, chart.replace(series, lead + saved), book, link));
            try (var file = docs.pdf(doc)) {
                String text = text(file, 1);
                require(text.contains("South") && text.contains("North") == categories.isEmpty()
                                && text.contains("East") != categories.isEmpty(),
                        "共享分类轴不应以序号遮住其他系列的名称，或覆盖显式空文字 " + text);
            }
        }
        for (String type : List.of("barChart", "pieChart")) {
            String multiple = chart.replace(series, series + saved).replace("barChart", type);
            try (var file = docs.pdf(DocxDocument.open(workbookChart(drawing, multiple, book, link)))) {
                var text = text(file, 1);
                require(text.contains("47") && text.contains("29") == type.equals("barChart"),
                        "单系列饼图的有效缓存被替换或多系列柱图丢失恢复值 " + text);
            }
        }
        for (var invalid : List.of(workbookChart(drawing, chart, book, link.replace("/>", " TargetMode=\"External\"/>")),
                workbookChart(drawing, chart, new byte[]{1, 2, 3}, link),
                workbookChart(drawing, chart.replace("</c:numRef>", "<c:numCache><c:ptCount val=\"3\"/></c:numCache></c:numRef>"), book, link))) {
            require(!ChartSamples.chartText(docs, DocxDocument.open(invalid)).contains("Ledger"), "图表错误使用外链、无效工作簿或显式空缓存");
        }
        var second = new java.util.LinkedHashMap<>(parts);
        second.compute("data/strings.xml", (key, value) -> value.replace("Ledger", "Second"));
        for (boolean larger : List.of(false, true)) {
            if (larger) second.compute("unused.bin", (key, value) -> value + "x");
            var pair = docs.input(drawing.replace("r:id=\"chart\"", "r:id=\"chart2\"") + drawing, "",
                    rel("chart", "chart", "charts/chart.xml") + rel("chart2", "chart", "charts/chart2.xml"),
                    Map.of("word/charts/chart.xml", chart.getBytes(UTF_8),
                            "word/charts/chart2.xml", chart.getBytes(UTF_8),
                            "word/charts/_rels/chart.xml.rels", rels(link).getBytes(UTF_8),
                            "word/charts/_rels/chart2.xml.rels", rels(link.replace("table.xlsx", "second.xlsx")).getBytes(UTF_8),
                            "word/embeddings/table.xlsx", book, "word/embeddings/second.xlsx", xlsx(second)));
            byte[] source = Files.readAllBytes(pair);
            var doc = DocxDocument.open(pair, OpenOptions.DEFAULT.withMaxEmbeddedWorkbookBytes(size));
            String text = ChartSamples.chartText(docs, doc);
            require(text.contains("Ledger") && text.contains("Second") != larger
                    && doc.warnings().stream().anyMatch(v -> v.contains("超限")) == larger,
                    "相同部件 ID 的工作簿应分别限额，首个超限不能丢掉后面的图 " + text);
            require(ChartSamples.chartText(docs, doc).equals(text) && java.util.Arrays.equals(source, Files.readAllBytes(pair)),
                    "重复导出改变了图表缓存或输入文件");
        }

        var missing = workbookChart(drawing, chart.replace("Q1 Data", "absent"), book, link);
        require(!ChartSamples.chartText(docs, DocxDocument.open(missing)).contains("Ledger"), "缺失工作表错误读取其他表的数据");
        String reference = "'Q1 Data'!";
        String label = "季度🟣Sales";
        var unicode = new java.util.LinkedHashMap<>(parts);
        unicode.compute("data/book.xml", (key, value) -> value.replace("Q1 Data", label));
        var named = workbookChart(drawing, chart.replace(reference, "'" + label + "'!"), xlsx(unicode), link);
        require(ChartSamples.chartText(docs, DocxDocument.open(named)).contains("Ledger"), "非 BMP 字符工作表名未按原文解析");
        String tab = parts.get("data/tabs/s.xml");
        parts.put("data/tabs/s.xml", tab.replace("<row r=\"2\"", "<row hidden=\"1\" r=\"2\"")
                .replace("<sheetData>", "<cols><col min=\"1\" max=\"1\" hidden=\"true\"/></cols><sheetData>"));
        for (boolean visibleOnly : List.of(false, true)) {
            String source = chart.replace("</c:chart>", "<c:plotVisOnly val=\"" + visibleOnly + "\"/></c:chart>");
            var doc = DocxDocument.open(workbookChart(drawing, source, xlsx(parts), link));
            try (var file = docs.pdf(doc)) {
                var text = text(file, 1);
                require(text.contains("73") && text.contains("29") != visibleOnly && text.contains("South") != visibleOnly,
                        "图表未按 plotVisOnly 尊重源行、列的隐藏状态 " + text);
            }
        }

        // 无预览的 OLE 只选择实际引用且唯一的图表，原生缓存和完整预览均优先。
        parts.put("data/tabs/s.xml", tab.replace("</worksheet>", "<drawing xmlns:r=\"" + R + "\" r:id=\"d\"/></worksheet>"));
        parts.put("data/tabs/_rels/s.xml.rels", rels(rel("d", "drawing", "../layers/l.xml")));
        parts.put("data/layers/_rels/l.xml.rels", rels(rel("g", "chart", "../plot.xml")));
        parts.put("data/plot.xml", chart.substring(0, chart.indexOf("<c:externalData")) + "</c:chartSpace>");
        String frame = """
                <xdr:twoCellAnchor><xdr:graphicFrame><a:graphic><a:graphicData>
                  <c:chart r:id="g"/>
                </a:graphicData></a:graphic></xdr:graphicFrame></xdr:twoCellAnchor>
                """;
        String object = """
                <w:p><w:r><w:object xmlns:v="urn:schemas-microsoft-com:vml" xmlns:o="urn:schemas-microsoft-com:office:office">
                  <v:shape id="source" style="width:390pt;height:225pt">%s</v:shape>
                  <o:OLEObject Type="Embed" ProgID="Excel.Chart.12" ShapeID="source" r:id="book"/>
                </w:object></w:r></w:p>
                """;
        var png = PictureRegion.png(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB)).bytes();
        // 图形组内仍按实际图表引用计数。另一直接图框使选择不再唯一。
        String grouped = frame.replace("<xdr:graphicFrame>", "<xdr:grpSp><xdr:graphicFrame>")
                .replace("</xdr:graphicFrame>", "</xdr:graphicFrame></xdr:grpSp>");
        for (String mode : List.of("one", "many", "preview", "broken", "grouped", "groupAndDirect",
                "missingRels", "otherShape", "otherChart")) {
            var layers = new java.util.LinkedHashMap<>(parts);
            String frames = switch (mode) {
                case "many" -> frame.repeat(2);
                case "grouped", "missingRels" -> grouped;
                case "groupAndDirect" -> {
                    layers.put("data/layers/_rels/l.xml.rels", rels(rel("g", "chart", "../plot.xml")
                            + rel("h", "chart", "../other.xml")));
                    layers.put("data/other.xml", parts.get("data/plot.xml"));
                    yield frame.replace("r:id=\"g\"", "r:id=\"h\"") + grouped;
                }
                default -> frame;
            };
            if (mode.equals("missingRels")) layers.remove("data/layers/_rels/l.xml.rels");
            layers.put("data/layers/l.xml", """
                    <xdr:wsDr xmlns:xdr="http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing"
                      xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:c="%s" xmlns:r="%s">%s</xdr:wsDr>
                    """.formatted(ns, R, frames));
            if (mode.startsWith("other")) {
                layers.compute("data/book.xml", (k, v) -> v.replace("</sheets>",
                        "<sheet name=\"Other\" sheetId=\"10\" r:id=\"other\"/></sheets>"));
                layers.compute("data/_rels/book.xml.rels", (k, v) -> v.replace("</Relationships>",
                        rel("other", "worksheet", "tabs/other.xml") + "</Relationships>"));
                layers.put("data/tabs/other.xml", layers.get("data/tabs/s.xml"));
                layers.put("data/tabs/_rels/other.xml.rels", rels(rel("d", "drawing", "../layers/photo.xml")));
                layers.put("data/layers/photo.xml", layers.get("data/layers/l.xml").replace(frame, "<xdr:sp/>"));
            }
            if (mode.equals("otherChart")) {
                layers.put("data/layers/photo.xml", layers.get("data/layers/l.xml"));
                layers.put("data/layers/_rels/photo.xml.rels", rels(rel("g", "chart", "../other.xml")));
                layers.put("data/other.xml", layers.get("data/plot.xml"));
            }
            boolean preview = mode.equals("preview"), broken = mode.equals("broken");
            String body = object.formatted(preview || broken ? "<v:imagedata r:id=\"preview\"/>" : "");
            var input = docs.input(body, "", rel("book", "package", "embeddings/table.xlsx") + rel("preview", "image", "media/p.png"),
                    Map.of("word/embeddings/table.xlsx", xlsx(layers), "word/media/p.png", broken ? new byte[]{1} : png));
            var doc = DocxDocument.open(input, OpenOptions.DEFAULT.withMaxEmbeddedWorkbookBytes(preview ? 1 : 0));
            boolean recover = mode.equals("one") || mode.equals("grouped") || mode.equals("otherShape") || broken;
            try (var pdf = docs.pdf(doc)) {
                require(text(pdf, 1).contains("Ledger") == recover
                        && pdf.getPage(0).getResources().getXObjectNames().iterator().hasNext() == preview
                        && doc.warnings().stream().noneMatch(v -> v.contains("超限")), "OLE 图表选择错误 " + mode);
            }
        }
    }
}

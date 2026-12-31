package org.docplum.docx.checks.pagination;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 页框、行号、页面对齐、段落标记与节切换。 */
public record PageChecks(DocxFixtures docs) {
    public void run() throws IOException {
        lineNumbers();
        pageBorders();
        pageJustification();
        hiddenParagraphMark();
        sectionPageBreaks();
    }

    private void lineNumbers() throws IOException {
        String page = PAGE.replace("w:left=\"240\"", "w:left=\"960\"");
        String skip = "<w:p><w:pPr><w:suppressLineNumbers/></w:pPr><w:r><w:t>S</w:t></w:r></w:p>";
        String table = "<w:tbl><w:tblGrid><w:gridCol w:w=\"1600\"/></w:tblGrid>"
                + "<w:tr><w:tc>" + para("T") + "</w:tc></w:tr></w:tbl>";
        String body = para("A") + "<w:p/>" + skip + table + para("B") + para("C")
                + "<w:p><w:pPr><w:pageBreakBefore/></w:pPr><w:r><w:t>D</w:t><w:br/><w:t>E</w:t></w:r></w:p>";
        String numbers = "<w:lnNumType w:countBy=\"1\" w:restart=\"continuous\"/>";
        for (var entry : Map.of(numbers, "5D6E", "<w:lnNumType w:countBy=\"1\"/>", "1D2E",
                "<w:lnNumType w:countBy=\"2\" w:start=\"3\" w:restart=\"continuous\"/>", "8DE",
                "<w:lnNumType/>", "DE").entrySet()) {
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, entry.getKey(), "", Map.of(), page, STYLES)))) {
                var first = text(file, 1);
                require(file.getNumberOfPages() == 2 && text(file, 2).equals(entry.getValue())
                        && (!entry.getKey().equals(numbers) || first.equals("1A2ST3B4C")),
                        "行号应与最终排出的正文行同步，跳过表格和排除段落 " + first + " / " + text(file, 2));
            }
        }
        String continuous = "<w:type w:val=\"continuous\"/>";
        String restart = numbers.replace("continuous", "newSection");
        String boundary = "<w:p><w:pPr><w:sectPr>" + page + restart + "</w:sectPr></w:pPr></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("A") + boundary + para("B"), continuous + restart,
                "", Map.of(), page, STYLES)))) {
            require(text(file, 1).equals("1A1B"), "连续分节的行号也可逐节重启");
        }
        String square = rectangle(SQUARE_WRAP, 40, 10, 0)
                .replace(">0</wp:posOffset></wp:positionH>", ">762000</wp:posOffset></wp:positionH>");
        String wrap = "<w:p>" + square + "<w:r><w:t>AAA BBB CCC DDD EEE FFF</w:t></w:r></w:p>" + para("Z");
        // 图左仍为 60 磅，右侧给出 105 磅，避免回退字体稍宽就把末词挤到下一行。
        String wide = page.replace("w:w=\"4800\"", "w:w=\"5400\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(wrap, numbers, "", Map.of(), wide, STYLES)))) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("1") - x.get("2")) < .1 && x.get("1") < 30
                    && x.get("A") < 108 && x.get("F") >= 148 && y.get("A").equals(y.get("F"))
                    && y.get("2").equals(y.get("Z")), "同一行绕图的两段只占一个行号 " + x + " " + y);
        }
        // 在原页宽强制换行，确保第二行与随后的独立段落分别递增一次。
        String twoLines = wrap.replace(" EEE FFF", " EEE</w:t><w:br/><w:t>FFF");
        try (var file = docs.pdf(DocxDocument.open(docs.input(twoLines, numbers, "", Map.of(), page, STYLES)))) {
            var x = positions(file);
            var y = positions(file, true);
            require(x.get("A") < 108 && x.get("D") >= 148 && y.get("A").equals(y.get("D"))
                    && y.get("2").equals(y.get("F")) && y.get("3").equals(y.get("Z")),
                    "绕图遇到真实换行时应递增行号 " + x + " " + y);
        }
    }

    private void pageBorders() throws IOException {
        String body = para("One") + "<w:p><w:pPr><w:pageBreakBefore/></w:pPr><w:r><w:t>Two</w:t></w:r></w:p>";
        String border = """
                <w:pgBorders w:offsetFrom="%s" w:display="%s" w:zOrder="%s">
                  <w:top w:val="single" w:sz="16" w:space="4" w:color="004488"/>
                  <w:left w:val="single" w:sz="16" w:space="2" w:color="BB3344"/>
                </w:pgBorders>
                """;
        for (boolean first : new boolean[]{true, false}) {
            var frame = border.formatted(first ? "page" : "text", first ? "firstPage" : "notFirstPage",
                    first ? "back" : "front");
            var render = DocxDocument.open(docs.input(body, frame, "", Map.of()));
            try (var file = docs.pdf(render)) {
                require(file.getNumberOfPages() == 2 && text(file, 2).equals("Two"), "页边框挤占了正文空间");
                var renderer = new PDFRenderer(file);
                var shown = renderer.renderImage(first ? 0 : 1, 4);
                var blank = renderer.renderImage(first ? 1 : 0, 4);
                int x = first ? 12 : 36, y = first ? 20 : 28;
                require((shown.getRGB(240, y) & 0xffffff) == 0x004488 && (shown.getRGB(x, 160) & 0xffffff) == 0xbb3344
                        && (blank.getRGB(240, y) & 0xffffff) == 0xffffff && (blank.getRGB(x, 160) & 0xffffff) == 0xffffff,
                        "页边框的偏移基准或首页范围错误");
            }
        }
        String edges = "";
        for (String side : List.of("top", "left", "bottom", "right")) {
            edges += "<w:" + side + " w:val=\"single\" w:sz=\"24\" w:space=\"6\" w:color=\"3366CC\" w:shadow=\"1\"/>";
        }
        // 艺术页框以磅计宽。自动黑与明示红共用交织轮廓，正文和非首页不受影响。
        String pattern = edges.replace("single", "twistedLines1").replace("24", "10").replace(" w:shadow=\"1\"", "");
        for (String color : List.of("auto", "FF0000")) {
            String art = "<w:pgBorders w:offsetFrom=\"page\" w:display=\"firstPage\">"
                    + pattern.replace("3366CC", color) + "</w:pgBorders>";
            var doc = DocxDocument.open(docs.input(body, art, "", Map.of()));
            int band = color.equals("auto") ? 0x000080 : 0xff0080;
            try (var file = docs.pdf(doc)) {
                var renderer = new PDFRenderer(file);
                var page = renderer.renderImage(0, 4);
                require((page.getRGB(480, 36) & 0xffffff) == band && (page.getRGB(36, 240) & 0xffffff) == band
                                && (renderer.renderImage(1, 4).getRGB(480, 36) & 0xffffff) == 0xffffff
                                && text(file, 1).equals("One") && text(file, 2).equals("Two"),
                        "交织页框的画幅、颜色或适用页错误 " + color);
            }
        }
        for (String origin : List.of("page", "text")) {
            String frame = "<w:pgBorders w:offsetFrom=\"" + origin + "\">" + edges + "</w:pgBorders>";
            var doc = DocxDocument.open(docs.input(para("Border"), frame, "", Map.of()));
            boolean page = origin.equals("page");
            try (var file = docs.pdf(doc)) {
                var img = new PDFRenderer(file).renderImage(0, 3);
                int edge = page ? 10 : 4;
                require((img.getRGB(300, edge * 3) & 0xffffff) == 0x3366cc
                        && (img.getRGB(300, (120 - edge) * 3) & 0xffffff) == 0x3366cc
                        && (img.getRGB(300, (123 - edge) * 3) & 0xffffff) == 0
                        && (img.getRGB((243 - edge) * 3, 150) & 0xffffff) == 0
                        && (img.getRGB(300, (edge - 2) * 3) & 0xffffff) == 0xffffff,
                        "PDF 投影应只出现在右侧和底部，并遵循指定的定位基准 " + origin);
            }
        }
    }

    private void hiddenParagraphMark() throws IOException {
        String styles = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:styleId="Notes"><w:rPr><w:vanish/></w:rPr></w:style>
                <w:style w:type="paragraph" w:styleId="Hint"><w:basedOn w:val="Notes"/></w:style>
                </w:styles>""");
        String hidden = """
                <w:p><w:pPr><w:pStyle w:val="Hint"/>%s</w:pPr>
                  <w:r>%s<w:t>H</w:t></w:r></w:p>
                """;
        var show = "<w:rPr><w:vanish w:val=\"0\"/></w:rPr>";
        var body = para("A") + hidden.formatted("", "") + "<w:bookmarkStart w:id=\"1\" w:name=\"here\"/>"
                + "<w:bookmarkEnd w:id=\"1\"/>" + para("B") + hidden.formatted("", show) + para("C")
                + hidden.formatted(show, "") + para("D");
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, styles)))) {
            var y = positions(file, true);
            float line = y.get("H") - y.get("B");
            require(line > 0 && Math.abs(y.get("B") - y.get("A") - line) < .1
                    && Math.abs(y.get("H") - y.get("C")) < .1 && Math.abs(y.get("D") - y.get("C") - 2 * line) < .1,
                    "隐藏段落标记应继承样式，显式显示标记和显示文字分别处理 " + y);
        }

        // 标记隐藏时保留表前标题、页码域和书签。定位表不与标题共用换段位置。
        String heading = """
                <w:p><w:pPr><w:spacing w:after="120"/><w:rPr>%s</w:rPr></w:pPr>
                  <w:r><w:t>H</w:t></w:r><w:fldSimple w:instr=" PAGE "><w:r><w:t>9</w:t></w:r></w:fldSimple>
                  <w:bookmarkStart w:id="1" w:name="Lead"/><w:r><w:t>A</w:t></w:r><w:bookmarkEnd w:id="1"/></w:p>
                <w:bookmarkStart w:id="2" w:name="here"/><w:bookmarkEnd w:id="2"/>
                <w:tbl><w:tblPr>%s<w:tblW w:type="dxa" w:w="1800"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1800"/></w:tblGrid>%s</w:tbl>
                <w:p><w:fldSimple w:instr=" REF Lead \\h "><w:r><w:t>Q</w:t></w:r></w:fldSimple></w:p>
                """;
        for (String kind : List.of("hidden", "visible", "spec", "floating")) {
            String mark = switch (kind) {
                case "spec" -> "<w:specVanish/>";
                case "visible" -> "<w:vanish w:val=\"0\"/>";
                default -> "<w:vanish/>";
            };
            String pos = kind.equals("floating")
                    ? "<w:tblpPr w:horzAnchor=\"margin\" w:vertAnchor=\"text\" w:tblpX=\"1\" w:tblpY=\"1\"/>" : "";
            var source = DocxDocument.open(docs.modern(heading.formatted(mark, pos, row("", para("T")))));
            try (var file = docs.pdf(source)) {
                var y = positions(file, true);
                require(text(file, 1).equals("H1ATA") && file.getPage(0).getAnnotations().size() == 1
                                && Math.abs(y.get("T") - y.get("H") - (kind.equals("hidden") ? 12 : 18)) < .05,
                        "表前隐藏标记、书签或段距错误 " + kind + y);
            }
        }

        String blank = "<w:p><w:pPr><w:rPr><w:vanish/></w:rPr></w:pPr></w:p>";
        String visible = blank.replace("</w:p>", "<w:r><w:t>X</w:t></w:r></w:p>");
        String refs = "<w:headerReference w:type=\"default\" r:id=\"h\"/><w:footerReference w:type=\"default\" r:id=\"f\"/>";
        String links = rel("h", "header", "header.xml") + rel("f", "footer", "footer.xml");
        for (String tail : List.of(blank, blank + blank, "<w:p/>", blank + "<w:p/>", visible)) {
            String header = "<w:hdr xmlns:w='" + W + "'>" + para("T") + "<w:p/>" + tail + "</w:hdr>";
            String footer = "<w:ftr xmlns:w='" + W + "'>" + para("F") + "<w:p/>" + tail + "</w:ftr>";
            var parts = Map.of("word/header.xml", header.getBytes(UTF_8), "word/footer.xml", footer.getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(para("G"), refs, links, parts)))) {
                var y = positions(file, true);
                int height = tail.endsWith(blank) ? 24 : 36;
                require(Math.abs(y.get("G") - y.get("T") - height) < .1 && Math.abs(y.get("F") - y.get("T") - 120 + height) < .1
                                && y.containsKey("X") == tail.equals(visible),
                        "页眉页脚隐藏空标记不占行，保留可见文字和显式空段 " + tail + y);
            }
        }

        // 正文区恰好容纳八行。末尾书签不另占行，显式分页和可见内容仍需翻页。
        String full = para("F").repeat(8);
        String end = blank.replace("</w:p>", "<w:bookmarkStart w:id='7' w:name='end'/>"
                + "<w:bookmarkEnd w:id='7'/></w:p>");
        for (String tail : List.of(blank, end, "<w:p/>", visible, blank.replace("<w:pPr>", "<w:pPr><w:pageBreakBefore/>"))) {
            try (var file = docs.pdf(DocxDocument.open(docs.input(full + tail, "", "", Map.of())))) {
                int expected = tail.equals(blank) || tail.equals(end) ? 1 : 2;
                require(file.getNumberOfPages() == expected && (!tail.equals(visible) || text(file, 2).contains("X")),
                        "正文隐藏末标记不得产生孤页或吞掉分页与可见文字 " + tail);
            }
        }

        String separator = """
                <w:p><w:pPr><w:rPr><w:vanish/><w:specVanish/></w:rPr></w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                <w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:sdt><w:sdtPr><w:text/></w:sdtPr>
                  <w:sdtContent><w:r><w:t>B</w:t></w:r></w:sdtContent></w:sdt></w:p>
                """;
        var paired = DocxDocument.open(docs.input(separator + para("C"), "", "", Map.of()));
        try (var file = docs.pdf(paired)) {
            var y = positions(file, true);
            require(Math.abs(y.get("A") - y.get("B")) < .1 && positions(file).get("B") < 30
                    && Math.abs(y.get("C") - y.get("A") - 12) < .1, "隐藏段落标记应合并同一行的两种样式");
        }
        try (var file = docs.pdf(paired.withInteractiveForms())) {
            require("B".equals(Lists.first(file.getDocumentCatalog().getAcroForm().getFields()).getValueAsString())
                    && Math.abs(positions(file, true).get("C") - positions(file, true).get("A") - 12) < .1,
                    "样式分隔符后面的可填写内容或行距丢失");
        }
        try (var file = docs.pdf(DocxDocument.open(docs.input(separator.replace("<w:vanish/>", ""), "", "", Map.of())))) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 12) < .1, "单独 specVanish 不应吞掉可见的换段");
        }
    }

    private void sectionAnchors() throws IOException {
        String terminal = "<w:p><w:pPr><w:sectPr>" + PAGE + "</w:sectPr></w:pPr>%s</w:p>";
        String bare = rectangle("<wp:wrapNone/>", 19, 8, 0);
        String full = para("A").repeat(8);
        for (int version : List.of(14, 15)) {
            var config = new String(MODERN, UTF_8).replace("\"15\"", "\"" + version + "\"");
            var parts = Map.of("word/settings.xml", config.getBytes(UTF_8));
            for (String item : List.of(bare, bare.replace("<wp:wrapNone/>", "<wp:wrapTopAndBottom/>"),
                    bare + "<w:r><w:t xml:space=\"preserve\"> </w:t></w:r>")) {
                String body = full + terminal.formatted(item) + para("Z");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("conf", "settings", "settings.xml"), parts)))) {
                    int pages = item.equals(bare) ? 2 : 3;
                    require(file.getNumberOfPages() == pages && text(file, pages).equals("Z")
                                    && new PDFRenderer(file).renderImage(pages - 2).getRGB(17, pages == 2 ? 111 : 15) == 0xff126599,
                            "分节段只含无环绕锚点时保留原页，对有正文或环绕的段落正常翻页 " + version + " " + pages);
                }
            }
        }

        // 分节重编页码不会翻转纸面。另起奇偶页的空白页按第一张纸的奇偶面推算。
        String outside = bare.replace("<wp:posOffset>0</wp:posOffset></wp:positionH>", "<wp:align>outside</wp:align></wp:positionH>");
        String restart = "<w:pgNumType w:start=\"1\"/>";
        for (int first : List.of(0, 1)) {
            String front = "<w:p><w:pPr><w:sectPr>" + PAGE + "<w:pgNumType w:start=\"" + first
                    + "\"/></w:sectPr></w:pPr><w:r><w:t>A</w:t></w:r></w:p>";
            String even = "<w:type w:val=\"evenPage\"/>";
            // 单面显式重编时 evenPage 只顺延页码，未重编时才需要补实际空白页。
            for (String next : List.of(PAGE + restart, even + PAGE, even + PAGE + restart)) {
                String body = front + "<w:p>" + outside + "<w:r><w:t>B</w:t></w:r></w:p>";
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), next, STYLES)))) {
                    int pages = next.equals(even + PAGE) && first == 0 ? 3 : 2;
                    boolean right = pages == 2 && first == 0;
                    require(file.getNumberOfPages() == pages && (pages == 2 || text(file, 2).isBlank())
                                    && new PDFRenderer(file).renderImage(pages - 1).getRGB(right ? 215 : 17, 15) == 0xff126599,
                            "对页定位和空白页须按纸面交替 " + first + "/" + next);
                }
            }
        }
    }

    private void sectionPageBreaks() throws IOException {
        sectionAnchors();
        String header = "<w:hdr xmlns:w=\"" + W + "\">" + para("H") + "</w:hdr>";
        String refs = rel("head", "header", "header.xml") + rel("conf", "settings", "settings.xml");
        String br = "<w:r><w:br w:type=\"page\"/></w:r>";
        String end = "<w:p><w:pPr><w:sectPr><w:headerReference w:type=\"default\" r:id=\"head\"/>"
                + PAGE + "</w:sectPr></w:pPr>%s</w:p>";
        for (boolean split : List.of(false, true)) {
            String settings = new String(MODERN, UTF_8).replace("\"15\"", "\"14\"");
            if (split) settings = settings.replace("<w:compat>", "<w:compat><w:splitPgBreakAndParaMark/>");
            var parts = Map.of("word/settings.xml", settings.getBytes(UTF_8), "word/header.xml", header.getBytes(UTF_8));
            for (int count : List.of(1, 2)) {
                String body = para("A") + end.formatted(br.repeat(count)) + para("B");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", refs, parts)))) {
                    int pages = count + (split ? 2 : 1);
                    require(file.getNumberOfPages() == pages && text(file, pages).contains("B"),
                            "节尾分页与段落标记未按兼容设置分开 " + split + "/" + count);
                    for (int i = 2; i < pages; i++) {
                        require(text(file, i).equals("H"), "手动分页产生的空页仍应保留上一节的页眉");
                    }
                }
                // 分排时标记移到目标页，前段已留出的段后距仍需折抵。中间空页不重复记段距。
                for (int after : List.of(0, 120)) {
                    String first = "<w:p><w:pPr><w:spacing w:after=\"" + after
                            + "\"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>";
                    String mark = "<w:p><w:pPr><w:spacing w:before=\"120\"/></w:pPr>"
                            + br.repeat(count) + "</w:p>";
                    try (var file = docs.pdf(DocxDocument.open(docs.input(first + mark + para("B"), "", refs, parts)))) {
                        var y = positions(file, true);
                        float delta = split ? 12 + (120 - after) / 20f : 0;
                        require(file.getNumberOfPages() == count + 1 && Math.abs(y.get("B") - y.get("A") - delta) < .1f,
                                "连续分页后的段落标记或段前距错误 " + split + "/" + count + "/" + after + " " + y);
                    }
                }
            }
        }
        String nearBottom = para("A").repeat(7) + "<w:p><w:pPr><w:spacing w:line=\"120\" w:lineRule=\"exact\"/></w:pPr></w:p>";
        String separate = new String(MODERN, UTF_8).replace("\"15\"", "\"14\"")
                .replace("<w:compat>", "<w:compat><w:splitPgBreakAndParaMark/>");
        for (boolean split : List.of(false, true)) {
            String settings = split ? separate : separate.replace("<w:splitPgBreakAndParaMark/>", "");
            var parts = Map.of("word/settings.xml", settings.getBytes(UTF_8));
            String body = nearBottom + "<w:p>" + br + "</w:p>" + para("B");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("conf", "settings", "settings.xml"), parts)))) {
                int pages = split ? 2 : 3;
                require(file.getNumberOfPages() == pages && text(file, pages).equals("B"),
                        "分页符与标记分排时不应在页底多占一行 " + split);
            }
        }
        // 首面余 17 pt，10 pt Courier New 可以排入，22 pt 放不下。交换标记和手动换行的字号。
        String mark = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/>
                <w:rPr><w:rFonts w:ascii="Courier New"/><w:sz w:val="%d"/></w:rPr>
                <w:sectPr>%s</w:sectPr></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="Courier New"/><w:sz w:val="%d"/></w:rPr>%s</w:r></w:p>
                """;
        String fill = "<w:p><w:pPr><w:spacing w:line=\"1580\" w:lineRule=\"exact\"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>";
        var old = new String(MODERN, UTF_8).replace("\"15\"", "\"14\"").getBytes(UTF_8);
        for (boolean page : List.of(false, true)) {
            for (int size : List.of(20, 44)) {
                String extra = mark.formatted(size, PAGE, 64 - size, page ? "<w:br w:type=\"page\"/>" : "<w:br/>");
                try (var file = docs.pdf(DocxDocument.open(docs.input(fill + extra + para("B"), "",
                        rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", old))))) {
                    int pages = (page ? size : 64 - size) == 20 ? 2 : 3;
                    require(file.getNumberOfPages() == pages && text(file, pages).equals("B"),
                            "节尾共用行框的字号来源错误 " + page + "/" + size);
                }
            }
        }
    }

    private void alignedFootnotes() throws IOException {
        String ref = "<w:p><w:r><w:t>A</w:t><w:footnoteReference w:id=\"1\"/></w:r></w:p>" + para("B");
        String foot = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:type="separator" w:id="-1"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1">%s</w:footnote>
                </w:footnotes>
                """.formatted(W, para("N"));
        String settings = new String(MODERN, UTF_8).replace("<w:compat>",
                "<w:footnotePr><w:footnote w:id=\"-1\"/></w:footnotePr><w:compat>");
        var parts = Map.of("word/footnotes.xml", foot.getBytes(UTF_8), "word/settings.xml", settings.getBytes(UTF_8));
        String links = rel("n", "footnotes", "footnotes.xml") + rel("c", "settings", "settings.xml");
        // 两行脚注共占 24 磅。版心居中移 12 磅，纸面居中不动。相同页眉下一页须重新定位。
        for (String position : List.of("pageBottom", "beneathText")) {
            String marks = """
                    <w:hdr xmlns:w="%s" xmlns:v="urn:schemas-microsoft-com:vml">
                      <w:p><w:r><w:pict>
                        <v:rect stroked="f" fillcolor="red" style="position:absolute;z-index:-1;width:12pt;height:6pt;
                          margin-left:90pt;mso-position-horizontal-relative:margin;
                          mso-position-vertical:center;mso-position-vertical-relative:margin"/>
                        <v:rect stroked="f" fillcolor="red" style="position:absolute;z-index:-2;width:12pt;height:6pt;
                          margin-left:130pt;mso-position-horizontal-relative:margin;
                          mso-position-vertical:center;mso-position-vertical-relative:page"/>
                      </w:pict></w:r></w:p>
                    </w:hdr>
                    """.formatted(W);
            String header = "<w:headerReference w:type=\"default\" r:id=\"h\"/><w:footnotePr><w:pos w:val=\""
                    + position + "\"/></w:footnotePr>";
            var files = new HashMap<>(parts);
            files.put("word/header.xml", marks.getBytes(UTF_8));
            var source = docs.input(ref + para("C").replace("<w:p>", "<w:p><w:pPr><w:pageBreakBefore/></w:pPr>"),
                    header, links + rel("h", "header", "header.xml"), files);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var raster = new PDFRenderer(file);
                var first = raster.renderImage(0);
                var next = raster.renderImage(1);
                require((first.getRGB(108, 48) & 0xffffff) == 0xff0000 && (first.getRGB(108, 60) & 0xffffff) == 0xffffff
                                && (first.getRGB(148, 60) & 0xffffff) == 0xff0000
                                && (next.getRGB(108, 60) & 0xffffff) == 0xff0000,
                        "脚注只缩短当页版心，不应改变纸面或下页参照 " + position);
            }
        }
        // 纸面上下各预留 240 缇。任一处多出一缇，两处都按撑开后的版心定位，正文仍须让出脚注。
        String mark = """
                <w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:rect stroked="f" fillcolor="red" style="position:absolute;z-index:-1;width:12pt;height:6pt;
                    margin-left:%dpt;mso-position-horizontal-relative:margin;
                    mso-position-vertical:center;mso-position-vertical-relative:margin"/>
                </w:pict>
                """;
        String band = """
                <w:%1$s xmlns:w="%2$s"><w:p><w:pPr><w:spacing w:line="%3$d" w:lineRule="exact"/></w:pPr>
                  <w:r>%4$s</w:r></w:p></w:%1$s>
                """;
        String story = "<w:headerReference w:type=\"default\" r:id=\"h\"/><w:footerReference w:type=\"default\" r:id=\"f\"/>";
        String pair = links + rel("h", "header", "header.xml") + rel("f", "footer", "footer.xml");
        for (int mode : new int[]{14, 15}) for (int delta : List.of(-1, 0, 1)) {
            var files = new HashMap<>(parts);
            files.put("word/settings.xml", settings.replace("15", String.valueOf(mode)).getBytes(UTF_8));
            files.put("word/header.xml", band.formatted("hdr", W, 240 - delta, mark.formatted(90)).getBytes(UTF_8));
            files.put("word/footer.xml", band.formatted("ftr", W, 240 + delta, mark.formatted(130)).getBytes(UTF_8));
            String body = ref.replace("<w:t>A</w:t>", "<w:t>A</w:t>" + mark.formatted(170));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, story, pair, files)))) {
                var image = new PDFRenderer(file).renderImage(0);
                int y = mode == 15 && delta == 0 ? 48 : 60;
                require((image.getRGB(108, y) & 0xffffff) == 0xff0000 && (image.getRGB(148, y) & 0xffffff) == 0xff0000
                                && (image.getRGB(188, mode == 15 ? 48 : 60) & 0xffffff) == 0xff0000,
                        "页眉页脚和正文的脚注参照不符 " + mode + "/" + delta);
            }
        }
        for (String align : List.of("center", "bottom")) {
            String section = "<w:vAlign w:val=\"" + align + "\"/>";
            String together = "<w:footnotePr><w:pos w:val=\"beneathText\"/></w:footnotePr>" + section;
            try (var fixed = docs.pdf(DocxDocument.open(docs.input(ref, section, links, parts)));
                 var moving = docs.pdf(DocxDocument.open(docs.input(ref, together, links, parts)))) {
                var a = positions(fixed, true);
                var b = positions(moving, true);
                float shift = align.equals("center") ? 12 : 24;
                require(Math.abs(a.get("N") - a.get("A") - 84) < .15
                                && Math.abs(b.get("N") - b.get("A") - 36) < .15
                                && Math.abs(b.get("A") - a.get("A") - shift) < .15,
                        "固定脚注和随正文脚注参与垂直对齐的范围不同 " + align + a + b);
            }
        }
    }

    private void alignedPictures() throws IOException {
        String settings = rel("cfg", "settings", "settings.xml");
        for (String alignment : List.of("center", "bottom")) {
            String section = "<w:vAlign w:val=\"" + alignment + "\"/>";
            for (String reference : List.of("page", "margin", "paragraph", "line")) {
                int offset = reference.equals("page") ? 80 : reference.equals("margin") ? 68 : 0;
                for (String wrap : List.of(SQUARE_WRAP, "<wp:wrapTopAndBottom/>")) {
                    String picture = rectangle(wrap, 30, 20, offset).replace("paragraph", reference);
                    String body = para("A").replace("</w:p>", picture + "</w:p>");
                    var input = docs.input(body, section, settings, Map.of("word/settings.xml", MODERN));
                    try (var file = docs.pdf(DocxDocument.open(input))) {
                        var raster = new PDFRenderer(file).renderImage(0);
                        // 正文高 12 磅。上下环绕的随文图另占 20 磅，纸面图从 80 磅起，不挡原行。
                        int gap = offset == 0 && !wrap.equals(SQUARE_WRAP) ? 20 : 0;
                        int shift = (84 - gap) / (alignment.equals("center") ? 2 : 1);
                        int y = offset != 0 ? 80 : 12 + shift;
                        int blue = 0;
                        for (int row = 0; row < raster.getHeight(); row++) {
                            if ((raster.getRGB(26, row) & 0xffffff) == 0x126599) blue++;
                        }
                        require(file.getNumberOfPages() == 1 && text(file, 1).equals("A")
                                        && Math.abs(positions(file, true).get("A") - (21.6f + gap + shift)) < .1f
                                        && blue == 20 && (raster.getRGB(26, y) & 0xffffff) == 0x126599
                                        && (raster.getRGB(26, y + 19) & 0xffffff) == 0x126599,
                                "垂直对齐后纸面图留在原位，行段锚点随正文移动 " + alignment + " " + reference + " " + wrap);
                    }
                }
            }
        }
    }

    private void pageJustification() throws IOException {
        alignedFootnotes();
        alignedPictures();
        String both = "<w:vAlign w:val=\"both\"/>";
        String lineBreak = para("B</w:t><w:br/><w:t>C");
        String tail = para("D").replace("<w:p>", "<w:p><w:pPr><w:spacing w:after=\"120\"/></w:pPr>");
        String table = "<w:tbl><w:tblGrid><w:gridCol w:w=\"2400\"/></w:tblGrid>"
                + row("", para("B")) + row("", para("C")) + "</w:tbl>";
        for (var middle : List.of(lineBreak, table)) {
            try (var file = docs.pdf(DocxDocument.open(docs.input(para("A") + middle + tail, both, "", Map.of())))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("B") - y.get("A") - 33) < .1f
                                && Math.abs(y.get("C") - y.get("B") - 12) < .1f && Math.abs(y.get("D") - y.get("C") - 33) < .1f,
                        "垂直两端对齐应保留尾段段后距，并保持软换行和表内行距 " + y);
            }
        }
        String pic = rectangle("<wp:wrapNone/>", 30, 24, 0);
        String body = para("A") + para("B").replace("</w:p>", pic + "</w:p>") + para("C") + para("D");
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, both, "", Map.of())))) {
            var y = positions(file, true);
            var raster = new PDFRenderer(file).renderImage(0);
            require(Math.abs(y.get("B") - y.get("A") - 36) < .1f && Math.abs(y.get("C") - y.get("B") - 12) < .1f
                            && Math.abs(y.get("D") - y.get("C") - 36) < .1f
                            && (raster.getRGB(26, 50) & 0xffffff) == 0x126599
                            && (raster.getRGB(26, 40) & 0xffffff) != 0x126599,
                    "垂直两端对齐不应拉开图形跨过的段界 " + y);
        }
        // 分页符后的图不能锁住上一页的段距。图旁的 E 紧跟 D，书签和跨页链接使用排好后的坐标。
        String next = para("C</w:t><w:br w:type=\"page\"/><w:t>D").replace("</w:p>", pic + "</w:p>");
        String jump = "<w:p><w:hyperlink w:anchor=\"Next\"><w:r><w:t>B</w:t></w:r></w:hyperlink></w:p>";
        String mark = "<w:p><w:bookmarkStart w:id=\"5\" w:name=\"Next\"/><w:r><w:t>F</w:t></w:r>"
                + "<w:bookmarkEnd w:id=\"5\"/></w:p>";
        String pages = para("A") + jump + next + para("E") + mark + para("G");
        try (var file = docs.pdf(DocxDocument.open(docs.input(pages, both, "", Map.of())))) {
            var y = positions(file, true);
            var link = (PDAnnotationLink) Lists.first(file.getPage(0).getAnnotations());
            var target = (org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination)
                    link.getDestination();
            var raster = new PDFRenderer(file).renderImage(1);
            require(file.getNumberOfPages() == 2 && Math.abs(y.get("C") - y.get("A") - 84) < .1f
                            && Math.abs(y.get("E") - y.get("D") - 12) < .1f
                            && Math.abs(y.get("F") - y.get("E") - 36) < .1f
                            && (raster.getRGB(26, 18) & 0xffffff) == 0x126599
                            && target.retrievePageNumber() == 1 && target.getTop() == 60,
                    "跨页段落应按锚点所在行锁定间隙和书签位置 " + y + " " + target.getTop());
        }
    }
}

package org.docplum.docx.checks.pagination;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.FLOATING_TABLE;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.paragraphLines;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 页眉页脚、页边距、页内浮表与页脚注区。 */
public record MarginChecks(DocxFixtures docs) {
    public void run() throws IOException {
        tallMargins();
        marginTables(FLOATING_TABLE);
    }

    private void wrappedMargins() throws IOException {
        String page = PAGE.replace("2400", "4800").replace("header=\"0\"", "header=\"240\"")
                .replace("footer=\"0\"", "footer=\"240\"");
        String part = """
                <w:%1$s xmlns:w="%2$s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  %3$s</w:%1$s>
                """;
        String picture = rectangle("%s", 4, 4, 2).replace("distR=\"63500\"", "distR=\"0\"")
                .replace("relativeFrom=\"column\"", "relativeFrom=\"page\"")
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"")
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>25400");
        String top = picture.formatted("<wp:wrapTopAndBottom/>");
        String square = picture.formatted(SQUARE_WRAP);
        for (boolean header : List.of(true, false)) {
            String tag = header ? "hdr" : "ftr";
            String name = header ? "header" : "footer";
            String ref = "<w:" + name + "Reference w:type=\"default\" r:id=\"e\"/>";
            String rels = rel("e", name, name + ".xml") + rel("cfg", "settings", "settings.xml");
            String key = "word/" + name + ".xml";
            if (!header) {
                // 纸高 240，页脚距底 12，占一行 12。空锚段只把图底至初始行顶的 24 磅
                // 预留一次。底边距 36 时正文下缘应为 180，图本身仍在纸面 196..240。
                for (int wide : new int[]{96, 216}) for (String other : List.of("empty", "text", "moving")) {
                    var fixed = rectangle(SQUARE_WRAP, wide, 44, 196)
                            .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
                    String label = switch (other) {
                        case "text" -> "<w:r><w:t>F</w:t></w:r>";
                        case "moving" -> rectangle("<wp:wrapNone/>", 18, 6, 0);
                        default -> "";
                    };
                    var area = part.formatted(tag, W, "<w:p>" + fixed + label + "</w:p>");
                    var data = Map.of(key, area.getBytes(UTF_8), "word/settings.xml", MODERN);
                    for (int delta : List.of(-1, 0, 1)) {
                        var body = paragraphLines("A", 1, "<w:spacing w:line=\"" + (3120 + delta)
                                + "\" w:lineRule=\"exact\"/>") + para("Q");
                        var sheet = page.replace("bottom=\"240\"", "bottom=\"720\"");
                        try (var file = docs.pdf(DocxDocument.open(docs.input(body, ref, rels, data, sheet, STYLES)))) {
                            var img = new PDFRenderer(file).renderImage(0);
                            boolean advance = wide == 216 && other.equals("empty") && delta > 0;
                            require(file.getNumberOfPages() == (advance ? 2 : 1)
                                            && text(file, advance ? 2 : 1).contains("Q")
                                            && text(file, 1).contains("F") == other.equals("text")
                                            && (img.getRGB(24, 198) & 0xffffff) == 0x126599,
                                    "页脚纸面图与锚点行的避让应只结算一次 " + wide + "/" + other + "/" + delta);
                        }
                    }
                }
                // 正文从 12 到 180 磅，页脚图从 159 开始。标题和后两行共需 36 磅。
                String deepFooter = page.replace("bottom=\"240\"", "bottom=\"1200\"");
                for (var wrap : List.of("<wp:wrapNone/>", SQUARE_WRAP,
                        "<wp:wrapTopAndBottom/>")) {
                    String anchor = rectangle(wrap, 40, 34, 159).replace("paragraph", "page");
                    var band = part.formatted(tag, W, "<w:p>" + anchor + "</w:p>");
                    var data = Map.of(key, band.getBytes(UTF_8), "word/settings.xml", MODERN);
                    for (int delta : List.of(-1, 0, 1)) {
                        String body = paragraphLines("P", 1, "<w:spacing w:line=\"" + (2220 + delta) + "\" w:lineRule=\"exact\"/>")
                                + paragraphLines("A", 1, "<w:keepNext/>")
                                + paragraphLines("B", 2, "<w:widowControl/>");
                        try (var file = docs.pdf(DocxDocument.open(docs.input(body, ref, rels, data, deepFooter, STYLES)))) {
                            boolean move = wrap.contains("TopAndBottom") && delta > 0;
                            require(text(file, 1).equals(move ? "P" : "PABB") && (!move || text(file, 2).equals("ABB")),
                                    "与后文同页应使用页脚环绕后的栏底 " + wrap + delta + text(file, 1));
                        }
                    }
                }

                // 图从第 159 磅起只占右侧。表格首行落在 136–160，窄表可并排，普通行可只放首片。
                String pictureAtRight = rectangle(SQUARE_WRAP, 86, 34, 159)
                        .replace("paragraph", "page").replaceFirst("<wp:posOffset>0", "<wp:posOffset>1651000");
                String footer = part.formatted(tag, W, "<w:p>" + pictureAtRight + "</w:p>");
                var data = Map.of(key, footer.getBytes(UTF_8), "word/settings.xml", MODERN);
                for (int col : List.of(2000, 4320)) for (boolean split : List.of(false, true)) {
                    String body = paragraphLines("X", 1, "<w:spacing w:line=\"2240\" w:lineRule=\"exact\"/>")
                            + paragraphLines("T", 1, "<w:keepNext/>")
                            + "<w:tbl><w:tblPr><w:tblW w:w=\"%1$d\" w:type=\"dxa\"/><w:tblLayout w:type=\"fixed\"/></w:tblPr>"
                                    .formatted(col)
                            + "<w:tblGrid><w:gridCol w:w=\"%d\"/></w:tblGrid>".formatted(col)
                            + row(split ? "" : "<w:cantSplit/>", para("A") + para("B")) + "</w:tbl>";
                    try (var file = docs.pdf(DocxDocument.open(docs.input(body, ref, rels, data, deepFooter, STYLES)))) {
                        String first = text(file, 1);
                        String next = file.getNumberOfPages() < 2 ? "" : text(file, 2);
                        require(first.equals(col == 2000 ? "XTAB" : split ? "XTA" : "X") && (first + next).equals("XTAB"),
                                "标题和表格首片应按实际列线避开页脚图 " + col + " " + split + " " + first + "/" + next);
                    }
                }

                // T+A 刚好抵达页脚图上沿。末行 D 的注不占首片，但整宽表仍须避开图。
                var footnotes = """
                        <w:footnotes xmlns:w="%s">
                          <w:footnote w:id="-1" w:type="separator"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                          <w:footnote w:id="1">%s</w:footnote></w:footnotes>""".formatted(W,
                        paragraphLines("N", 2, "<w:keepLines/>"));
                var annotated = Map.of(key, footer.getBytes(UTF_8), "word/settings.xml", MODERN,
                        "word/footnotes.xml", footnotes.getBytes(UTF_8));
                var call = para("D").replace("</w:r>", "<w:footnoteReference w:id=\"1\"/></w:r>");
                for (int delta : List.of(-1, 0, 1)) {
                    var body = paragraphLines("X", 1, "<w:spacing w:line=\"" + (2460 + delta) + "\" w:lineRule=\"exact\"/>")
                            + paragraphLines("T", 1, "<w:keepNext/>")
                            + "<w:tbl><w:tblPr><w:tblW w:w=\"4320\" w:type=\"dxa\"/><w:tblLayout w:type=\"fixed\"/></w:tblPr>"
                            + "<w:tblGrid><w:gridCol w:w=\"4320\"/></w:tblGrid>"
                            + row("", para("A") + para("B") + para("C") + call) + "</w:tbl>";
                    var path = docs.input(body, ref, rels + rel("n", "footnotes", "footnotes.xml"), annotated, deepFooter, STYLES);
                    try (var file = docs.pdf(DocxDocument.open(path))) {
                        var first = text(file, 1);
                        require(file.getNumberOfPages() == 2 && first.equals(delta <= 0 ? "XTA" : "X")
                                        && (first + text(file, 2)).equals("XTABCD1NN"),
                                "标题首片的页脚图和脚注约束冲突 " + delta + "/" + first);
                    }
                }

                // 无同页约束。共边只占半线，首行在此结束时必须容下 0.5 磅的完整外框。
                String grid = """
                        <w:tbl><w:tblPr><w:tblW w:w="4320" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                        <w:tblBorders><w:top w:val="single" w:sz="4"/><w:bottom w:val="single" w:sz="4"/>
                        <w:insideH w:val="single" w:sz="4"/></w:tblBorders></w:tblPr>
                        <w:tblGrid><w:gridCol w:w="4320"/></w:tblGrid>""";
                String bordered = grid
                        + row("<w:cantSplit/>", paragraphLines("A", 1, "<w:spacing w:line=\"444\" w:lineRule=\"exact\"/>"))
                        + row("<w:cantSplit/>", para("Z")) + "</w:tbl>";
                for (int delta : List.of(-1, 0, 1)) {
                    String body = paragraphLines("X", 1, "<w:spacing w:line=\"" + (2236 + delta) + "\" w:lineRule=\"exact\"/>")
                            + para("T") + bordered;
                    try (var file = docs.pdf(DocxDocument.open(docs.input(body, ref, rels, data, deepFooter, STYLES)))) {
                        String first = text(file, 1);
                        require(file.getNumberOfPages() == 2 && first.equals(delta > 0 ? "XT" : "XTA")
                                        && (first + text(file, 2)).equals("XTAZ"),
                                "页尾行的完整下边线不能压到页脚图 " + delta + " " + first);
                    }
                }

                // 表头与首个数据行仍占 464 缇，内共边分给两行，片尾只计一次完整外框。
                String head = grid
                        + row("<w:tblHeader/>", paragraphLines("H", 1, "<w:spacing w:line=\"217\" w:lineRule=\"exact\"/>"))
                        + row("<w:cantSplit/>", paragraphLines("B", 1, "<w:spacing w:line=\"217\" w:lineRule=\"exact\"/>"))
                        + row("<w:cantSplit/>", para("Z")) + "</w:tbl>";
                for (boolean keep : List.of(false, true)) for (int delta : List.of(-1, 0, 1)) {
                    String body = paragraphLines("X", 1, "<w:spacing w:line=\"" + (2236 + delta) + "\" w:lineRule=\"exact\"/>")
                            + paragraphLines("T", 1, keep ? "<w:keepNext/>" : "") + head;
                    try (var file = docs.pdf(DocxDocument.open(docs.input(body, ref, rels, data, deepFooter, STYLES)))) {
                        String first = text(file, 1), next = text(file, 2);
                        require(file.getNumberOfPages() == 2 && first.equals(delta <= 0 ? "XTHB" : keep ? "X" : "XT")
                                        && next.equals(delta <= 0 ? "HZ" : keep ? "THBZ" : "HBZ"),
                                "页脚图不应让重复表头单独留页 " + delta + "/" + keep + " " + first + "/" + next);
                    }
                }
            }
            if (header) {
                // 五行页眉将正文上缘从 12 推到 77 磅。页边距锚随之移动，绝对页锚不动。
                for (boolean relative : List.of(true, false)) {
                    var icon = rectangle(SQUARE_WRAP, 16, 8,
                            relative ? -24 : 24).replace("paragraph", relative ? "margin" : "page");
                    var row = "<w:p><w:pPr><w:spacing w:line=\"260\" w:lineRule=\"exact\" w:after=\"0\"/>"
                            + "</w:pPr>%s<w:r><w:t>H</w:t></w:r></w:p>";
                    var band = part.formatted(tag, W, row.formatted(icon) + row.formatted("").repeat(4));
                    var data = Map.of(key, band.getBytes(UTF_8), "word/settings.xml", MODERN);
                    try (var file = docs.pdf(DocxDocument.open(docs.input(para("A"), ref, rels, data, page, STYLES)))) {
                        var image = new PDFRenderer(file).renderImage(0);
                        require((image.getRGB(16, relative ? 57 : 28) & 0xffffff) == 0x126599
                                        && positions(file, true).get("A") > 77,
                                "高页眉中的图形和正文必须使用同一次测量的版心 " + relative);
                    }
                }
            }
            // 文字绕到右侧时，栏相对的页眉页脚徽标仍以原栏左边定位。
            String side = rectangle(SQUARE_WRAP, 60, 26, 0);
            for (String axis : List.of("page", "margin")) {
                String logo = rectangle("<wp:wrapNone/>", 18, 9, 4).replace("paragraph", axis)
                        .replaceFirst("<wp:posOffset>0", "<wp:posOffset>1905000").replace("126599", "a92516");
                String band = part.formatted(tag, W, "<w:p>" + side + logo + "<w:r><w:t>H</w:t></w:r></w:p>");
                var parts = Map.of(key, band.getBytes(UTF_8), "word/settings.xml", MODERN);
                try (var file = docs.pdf(DocxDocument.open(docs.input(para("A"), ref, rels, parts, page, STYLES)))) {
                    var image = new PDFRenderer(file).renderImage(0);
                    int visible = 0;
                    for (int y = 0; y < image.getHeight(); y++) if ((image.getRGB(170, y) & 0xffffff) == 0xa92516) visible++;
                    require(positions(file).get("H") > 70 && visible == 9,
                            "栏锚不随页边文字的绕排宽度平移 " + name + " " + axis + " " + positions(file));
                }
            }
            // 末行的锚点初排在半页外。定稿时重新判断是否可见，不能漏画或沿用旧页脚原点。
            String labels = para("F").repeat(11) + para("L").replace("</w:p>", "%s</w:p>");
            for (boolean legacy : List.of(true, false)) for (String drawing : List.of(top, square)) {
                var edge = part.formatted(tag, W, labels.formatted(drawing));
                var parts = Map.of(key, edge.getBytes(UTF_8), "word/settings.xml",
                        legacy ? new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8) : MODERN);
                try (var file = docs.pdf(DocxDocument.open(docs.input(para("A"), ref, rels, parts, page, STYLES)))) {
                    String actual = text(file, 1).replace("A", "");
                    var image = new PDFRenderer(file).renderImage(0);
                    require(actual.equals(legacy ? "F".repeat(10) : "F".repeat(11) + "L")
                                    && ((image.getRGB(4, 4) & 0xffffff) == 0x126599) != legacy,
                            "页边完整行与后段锚点的接纳范围应一致 " + name + "/" + legacy + actual);
                }
            }
            var parts = Map.of(key, part.formatted(tag, W, labels.formatted(top)).getBytes(UTF_8),
                    "word/settings.xml", MODERN);
            for (int height : List.of(1439, 1440, 1441, 1921)) {
                String body = "<w:p><w:pPr><w:spacing w:line=\"" + height
                        + "\" w:lineRule=\"exact\"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>";
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, ref, rels, parts, page, STYLES)))) {
                    String actual = text(file, 1);
                    require(file.getNumberOfPages() == 1 && actual.contains("A")
                                    && actual.length() == 1 + (height <= 1440 ? 12 : height == 1441 ? 11 : 9)
                                    && ((new PDFRenderer(file).renderImage(0).getRGB(4, 4) & 0xffffff) == 0x126599)
                                    == actual.contains("L"),
                            "首行越过可用边界一缇时只收回必要的完整页边行 " + name + height + actual);
                }
            }
        }
        // 先按图底与锚点之差从纸底反推页脚，再让每一行按新原点与纸上固定图求交。
        for (int offset : List.of(2, 6)) {
            String drawing = top.replaceFirst("<wp:posOffset>25400", "<wp:posOffset>152400")
                    .replace("<wp:posOffset>25400", "<wp:posOffset>" + (84 + offset) * 12700);
            String lines = para("X").replace("</w:p>", drawing + "</w:p>") + para("Y") + para("Z").repeat(10);
            var footer = part.formatted("ftr", W, lines);
            try (var file = docs.pdf(DocxDocument.open(footerNote(footer, page, para("N"), false)))) {
                var y = positions(file, true);
                float first = offset == 2 ? 90 : 74;
                require(Math.abs(y.get("X") - y.get("A") - first + 12) < .1
                                && Math.abs(y.get("Y") - y.get("X") - (offset == 2 ? 12 : 20)) < .1
                                && y.get("N") < y.get("X"), "页脚的反推原点和实际绕排行不一致 " + offset + y);
            }
        }
    }

    private void tallMargins() throws IOException {
        wrappedMargins();
        String links = rel("p", "settings", "settings.xml");
        for (boolean legacy : List.of(true, false)) for (boolean header : List.of(true, false)) {
            String part = header ? "header" : "footer";
            String tag = header ? "hdr" : "ftr";
            String ref = "<w:" + part + "Reference w:type=\"default\" r:id=\"f\"/>";
            String rels = links + rel("f", part, part + ".xml");
            String rows = "<w:" + tag + " xmlns:w=\"" + W + "\">" + para("F").repeat(7) + "</w:" + tag + ">";
            var parts = Map.of("word/" + part + ".xml", rows.getBytes(UTF_8),
                    "word/settings.xml", new String(MODERN, UTF_8).replace("15", legacy ? "14" : "15").getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(para("A").repeat(4), ref, rels, parts)))) {
                require(file.getNumberOfPages() == (legacy ? 1 : 2)
                        && text(file, 1).replace("A", "").equals("F".repeat(legacy ? 5 : 7)),
                        "新版普通页眉页脚保留超过半页的整行，旧版最多半页 " + part + text(file, 1));
            }
            if (legacy) continue;
            String large = "<w:p><w:pPr><w:spacing w:line=\"960\" w:lineRule=\"exact\"/></w:pPr>"
                    + "<w:r><w:t>G</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(para("A").repeat(2) + large, ref, rels, parts)))) {
                require(file.getNumberOfPages() == 2 && text(file, 2).replace("G", "").equals("FFFFF"),
                        "超高页眉页脚必须给新页首行留足空间 " + part + text(file, 2));
            }
        }
        String foot = "<w:ftr xmlns:w=\"" + W + "\">" + para("F").repeat(13) + "</w:ftr>";
        String notes = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:id="-1" w:type="separator"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="0" w:type="continuationSeparator"><w:p><w:r><w:continuationSeparator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1">%s</w:footnote>
                </w:footnotes>
                """.formatted(W, para("N").repeat(11));
        String cite = "<w:p><w:r><w:t>C</w:t><w:footnoteReference w:id=\"1\"/></w:r></w:p>";
        var parts = Map.of("word/footnotes.xml", notes.getBytes(UTF_8), "word/footer.xml", foot.getBytes(UTF_8),
                "word/settings.xml", MODERN);
        var path = docs.input(cite, "<w:footerReference w:type=\"default\" r:id=\"f\"/>",
                links + rel("f", "footer", "footer.xml") + rel("n", "footnotes", "footnotes.xml"),
                parts, PAGE.replace("2400", "4800"), STYLES);
        try (var file = docs.pdf(DocxDocument.open(path))) {
            int count = 0;
            for (int i = 1; i <= file.getNumberOfPages(); i++) {
                String written = text(file, i);
                require(written.contains("F".repeat(13)), "续注页丢失页脚 " + written);
                count += (int) written.chars().filter(c -> c == 'N').count();
            }
            require(count == 11 && file.getNumberOfPages() == 3, "首行脚注的分隔线与续注没有正确留位");
        }
    }

    private void implicitMarginBorders() throws IOException {
        // 页眉两行、页脚一行、六行正文和一个空段正好 120 磅，任一边线占高都会把末段挤到次页。
        String edge = "<w:pBdr><w:%s w:val=\"single\" w:sz=\"8\" w:color=\"208040\"/></w:pBdr>";
        for (boolean headerBorder : List.of(true, false)) {
            String styled = STYLES.replace("</w:styles>", """
                    <w:style w:type="paragraph" w:styleId="a7"><w:name w:val="header"/>
                      <w:pPr>%s</w:pPr></w:style>
                    <w:style w:type="paragraph" w:styleId="a8"><w:name w:val="footer"/>
                      <w:pPr>%s</w:pPr></w:style></w:styles>
                    """.formatted(headerBorder ? edge.formatted("bottom") : "", headerBorder ? "" : edge.formatted("top")));
            for (String bg : List.of("", "<w:background/>", "<w:background w:color=\"FFFFFF\"/>")) {
                boolean implicit = bg.contains("color");
                var doc = DocxDocument.open(docs.input(para("A").repeat(6) + "<w:p/>", "", "", Map.of(), PAGE, styled, bg));
                try (var file = docs.pdf(doc)) {
                    require(file.getNumberOfPages() == (implicit ? 2 : 1), "隐式页眉或页脚的段落边框没有正确占高");
                    var renderer = new PDFRenderer(file);
                    for (int page = 0; page < file.getNumberOfPages(); page++) {
                        int rgb = renderer.renderImage(page, 4).getRGB(480, headerBorder ? 50 : 430);
                        require((rgb == 0xff208040) == implicit, "背景应按隐式页眉和页脚样式绘制边框");
                    }
                }
            }
        }
    }

    private void backgroundHeader() throws IOException {
        implicitMarginBorders();
        String ref = "<w:headerReference w:type=\"default\" r:id=\"h\"/>";
        String header = "<w:hdr xmlns:w=\"" + W + "\">" + para("H") + "</w:hdr>";
        String first = "<w:p><w:pPr><w:sectPr>" + ref + PAGE + "</w:sectPr></w:pPr><w:r><w:t>A</w:t></w:r></w:p>";
        for (String background : List.of("", "<w:background/>", "<w:background w:color=\"FFFFFF\"/>")) {
            for (String last : List.of("", ref)) {
                var path = docs.input(first + para("B"), last, rel("h", "header", "header.xml"),
                        Map.of("word/header.xml", header.getBytes(UTF_8)), PAGE, STYLES, background);
                try (var file = docs.pdf(DocxDocument.open(path))) {
                    var y = positions(file, true);
                    float extra = background.contains("color") ? 12 : 0;
                    require(file.getNumberOfPages() == 2 && Math.abs(y.get("A") - y.get("H") - 12 - extra) < .1
                            && Math.abs(y.get("B") - y.get("H") - 12 - (last.isEmpty() ? extra : 0)) < .1,
                            "纯色背景的页眉高度应随首节引用继承 " + y);
                }
            }
        }
    }

    private void headerPercentOffset() throws IOException {
        String fixed = rectangle("<wp:wrapNone/>", 20, 3, 3)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"topMargin\"");
        String percent = fixed.replace("<wp:positionV relativeFrom=\"topMargin\"><wp:posOffset>38100</wp:posOffset></wp:positionV>", """
                <mc:AlternateContent xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
                  <mc:Choice Requires="wp14"><wp:positionV relativeFrom="topMargin">
                    <wp14:pctPosVOffset>50000</wp14:pctPosVOffset></wp:positionV></mc:Choice>
                  <mc:Fallback><wp:positionV relativeFrom="page"><wp:posOffset>190500</wp:posOffset></wp:positionV></mc:Fallback>
                </mc:AlternateContent>""");
        String header = """
                <w:hdr xmlns:w="%s" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                  xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                  xmlns:wp14="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing">
                  %s<w:p><w:r><w:t>K</w:t></w:r>%s%s</w:p></w:hdr>""".formatted(W, para("H"), fixed, percent);
        String ref = "<w:headerReference w:type=\"default\" r:id=\"h\"/>";
        // 四节引用同一页眉。两行各 12 磅撑开前两节，第三节负值固定，末节留白充足。
        String section = "<w:p><w:pPr><w:sectPr>" + ref + PAGE.replace("top=\"240\"", "top=\"%d\"")
                + "</w:sectPr></w:pPr><w:r><w:t>A</w:t></w:r></w:p>";
        String body = section.formatted(0) + section.formatted(240) + section.formatted(-240) + para("B");
        var doc = DocxDocument.open(docs.input(body, ref, rel("h", "header", "header.xml"),
                Map.of("word/header.xml", header.getBytes(UTF_8)), PAGE.replace("top=\"240\"", "top=\"720\""), STYLES));
        try (var file = docs.pdf(doc)) {
            int[] y = {12, 12, 6, 18};
            require(file.getNumberOfPages() == y.length, "页眉定位改变了分节页数");
            var renderer = new PDFRenderer(file);
            for (int i = 0; i < y.length; i++) {
                var image = renderer.renderImage(i);
                require(image.getRGB(26, y[i] + 1) == 0xff126599 && image.getRGB(26, 4) == 0xff126599,
                        "共用页眉的百分比应以当页实际上边距为准，固定偏移保持原值，页码 " + (i + 1));
            }
        }
    }

    private void signedMargins() throws IOException {
        headerPercentOffset();
        var references = "<w:headerReference w:type=\"default\" r:id=\"h\"/>"
                + "<w:footerReference w:type=\"default\" r:id=\"f\"/>";
        var rels = rel("h", "header", "header.xml") + rel("f", "footer", "footer.xml");
        var parts = Map.of("word/header.xml", ("<w:hdr xmlns:w=\"" + W + "\">" + para("H") + "</w:hdr>").getBytes(UTF_8),
                "word/footer.xml", ("<w:ftr xmlns:w=\"" + W + "\">" + para("F") + "</w:ftr>").getBytes(UTF_8));
        for (int top : List.of(120, -120)) {
            for (int bottom : List.of(120, -120)) {
                String page = PAGE.replace("top=\"240\"", "top=\"" + top + "\"")
                        .replace("bottom=\"240\"", "bottom=\"" + bottom + "\"");
                String body = para("A") + para("B").repeat(7) + para("C");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, references, rels, parts, page, STYLES)))) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("A") - y.get("H") - (top < 0 ? 6 : 12)) < .1
                            && file.getNumberOfPages() == (top < 0 && bottom < 0 ? 1 : 2),
                            "负边距仅固定对应一端的正文边界 " + top + "/" + bottom + " " + y);
                }
            }
        }
        var binding = new HashMap<>(parts);
        for (String setting : List.of("<w:mirrorMargins w:val=\"0\"/>", "<w:mirrorMargins/>",
                "<w:mirrorMargins/><w:gutterAtTop/>")) {
            binding.put("word/settings.xml", ("<w:settings xmlns:w=\"" + W + "\">" + setting
                    + "</w:settings>").getBytes(UTF_8));
            String page = PAGE.replace("left=\"240\"", "left=\"720\" w:gutter=\"60\"");
            String links = rels + rel("s1", "settings", "settings.xml");
            String body = para("A") + "<w:p><w:r><w:br w:type=\"page\"/><w:t>B</w:t></w:r></w:p>";
            var doc = DocxDocument.open(docs.input(body, references + "<w:pgNumType w:start=\"2\"/>", links, binding,
                    page, STYLES));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                float odd = setting.contains("gutterAtTop") ? 36 : 39;
                float even = setting.equals("<w:mirrorMargins/>") ? 12 : odd;
                require(file.getNumberOfPages() == 2 && Math.abs(x.get("A") - even) < .1
                                && Math.abs(x.get("B") - odd) < .1,
                        "镜像边距应以节页号为准，顶部装订时不互换 " + setting + x);
            }
        }
        binding.put("word/settings.xml", ("<w:settings xmlns:w=\"" + W + "\"><w:gutterAtTop/></w:settings>").getBytes(UTF_8));
        for (int gutter : new int[]{60, 180}) {
            String page = PAGE.replace("top=\"240\"", "top=\"-120\" w:gutter=\"" + gutter + "\"");
            String links = rels + rel("s1", "settings", "settings.xml");
            try (var file = docs.pdf(DocxDocument.open(docs.input(para("A"), references, links, binding, page, STYLES)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("A") - y.get("H") - (6 + gutter / 20f)) < .1,
                        "上装订线应扩大固定边距并保留与页眉重叠的设置 " + y);
            }
        }
    }

    private Path footerNote(String footer, String page, String noteBody, boolean continuous) throws IOException {
        String start = continuous
                ? "<w:p><w:pPr><w:sectPr>" + page + "</w:sectPr></w:pPr><w:r><w:t>I</w:t></w:r></w:p>" : "";
        String ref = "<w:footerReference w:type=\"default\" r:id=\"f\"/>"
                + (continuous ? "<w:type w:val=\"continuous\"/>" : "");
        String notes = "<w:footnotes xmlns:w=\"" + W + "\"><w:footnote w:id=\"2\">"
                + noteBody + "</w:footnote></w:footnotes>";
        return docs.input(start + para("A").replace("</w:r>", "<w:footnoteReference w:id=\"2\"/></w:r>"), ref,
                rel("f", "footer", "footer.xml") + rel("n", "footnotes", "footnotes.xml")
                        + rel("cfg", "settings", "settings.xml"),
                Map.of("word/footer.xml", footer.getBytes(UTF_8), "word/settings.xml", MODERN,
                        "word/footnotes.xml", notes.getBytes(UTF_8)), page, STYLES);
    }

    private void marginTables(String table) throws IOException {
        backgroundHeader();
        signedMargins();
        String footer = "<w:ftr xmlns:w=\"" + W + "\">"
                + table.replace("tblpY=\"1\"", "tblpY=\"-199\"") + para("Q") + "</w:ftr>";
        String ref = "<w:footerReference w:type=\"default\" r:id=\"f\"/>";
        var legacy = docs.input(para("A"), ref, rel("f", "footer", "footer.xml"),
                Map.of("word/footer.xml", footer.getBytes(UTF_8)));
        try (var file = docs.pdf(DocxDocument.open(legacy))) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("C") - 10) < .1 && Math.abs(x.get("Q") - 12) < .1
                    && Math.abs(y.get("C") - y.get("Q") + 7) < .1 && Math.abs(y.get("Q") - y.get("A") - 96) < .1,
                    "页脚浮表应相对本段定位，不能作为普通行把整段向上推");
        }
        String header = "<w:hdr xmlns:w=\"" + W + "\">" + table + para("Q") + "</w:hdr>";
        var modern = docs.input(para("A") + para("B") + para("D") + para("F"), ref.replace("footer", "header"),
                rel("f", "header", "header.xml") + rel("conf", "settings", "settings.xml"),
                Map.of("word/header.xml", header.getBytes(UTF_8), "word/settings.xml", MODERN));
        try (var file = docs.pdf(DocxDocument.open(modern))) {
            var x = positions(file);
            require(Math.abs(x.get("Q") - 94.75f) < .1 && Math.abs(x.get("A") - 94.75f) < .1
                    && Math.abs(x.get("F") - 12) < .1, "新版页眉浮表未参与页眉和正文的绕排");
        }
        String wrap = SQUARE_WRAP;
        String headerPart = """
                <w:hdr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                       xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <w:p>%s<w:r><w:t>H</w:t></w:r></w:p>
                </w:hdr>
                """;
        String normal = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="%d"/><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="%d"/></w:tblGrid>
                <w:tr><w:tc><w:p><w:r><w:t>X</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                """;
        // 页首的矩形浮表没有图形轮廓。普通表能放在旁边时平移，放不下则移至其下。
        for (int twips : List.of(1500, 4320)) {
            String fixed = table.replace("vertAnchor=\"text\"", "vertAnchor=\"page\"");
            var part = "<w:hdr xmlns:w=\"" + W + "\">" + fixed + normal.formatted(twips, twips) + "</w:hdr>";
            var data = docs.input(para("A"), ref.replace("footer", "header"),
                    rel("f", "header", "header.xml") + rel("cfg", "settings", "settings.xml"),
                    Map.of("word/header.xml", part.getBytes(UTF_8), "word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(data))) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("X") - (twips == 1500 ? 95.25 : 12.5)) < .1
                                && Math.abs(y.get("X") - (twips == 1500 ? 9.6 : 54.6)) < .1
                                && Math.abs(y.get("A") - y.get("X") - 12) < .1,
                        "页眉普通表应避让矩形浮表并推进正文 " + twips + x + y);
            }
        }
        // 可容下右侧窄表时只平移。通栏表避让到图底，后续正文随表下移。
        for (int twips : new int[]{1500, 4320}) {
            String shape = rectangle(SQUARE_WRAP, 50, 36, 0);
            String content = headerPart.formatted(W, shape).replace("<w:r><w:t>H</w:t></w:r>", "")
                    .replace("</w:hdr>", normal.formatted(twips, twips) + "</w:hdr>");
            var data = docs.input(para("A"), ref.replace("footer", "header"),
                    rel("f", "header", "header.xml") + rel("cfg", "settings", "settings.xml"),
                    Map.of("word/header.xml", content.getBytes(UTF_8), "word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(data))) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("X") - (twips == 1500 ? 67.5 : 12.5)) < .05
                                && Math.abs(y.get("X") - (twips == 1500 ? 21.6 : 45.6)) < .05
                                && Math.abs(y.get("A") - y.get("X") - 12) < .05,
                        "页眉普通表格与环绕图形的相对位置错误 " + x + y);
            }
        }
        // 前两节各只有一个空分节符。两个 12 磅行框已越过页眉背景，正文不应再多避让一次。
        String bg = rectangle(wrap, 216, 17, 14).replace("distR=\"63500\"", "behindDoc=\"1\"");
        String headerBg = headerPart.formatted(W, bg).replace("<w:r><w:t>H</w:t></w:r>", "");
        String blank = "<w:p><w:pPr><w:sectPr>%s" + PAGE + "</w:sectPr></w:pPr></w:p>";
        String cont = "<w:type w:val=\"continuous\"/>";
        String sections = blank.formatted(ref.replace("footer", "header")) + blank.formatted(cont) + para("A");
        var emptyBreaks = docs.input(sections, cont, rel("f", "header", "header.xml") + rel("cfg", "settings", "settings.xml"),
                Map.of("word/header.xml", headerBg.getBytes(UTF_8), "word/settings.xml", MODERN));
        try (var file = docs.pdf(DocxDocument.open(emptyBreaks))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 1 && Math.abs(y.get("A") - 45.6f) < .1f,
                    "只有分节符的空段不应绕排页眉 " + y);
        }
        // 页眉图上下环绕的左右距离均为 4.15 磅。相切仍可排字，伸入一 twip 才避让。
        for (float offset : new float[]{-8.2f, -8.15f, -8.1f, 220.1f, 220.15f, 220.2f}) {
            String image = rectangle("<wp:wrapTopAndBottom/>", 4, 20, 16)
                    .replace("distR=\"63500\"", "distL=\"52705\" distR=\"52705\"")
                    .replaceFirst("<wp:posOffset>0", "<wp:posOffset>" + Math.round(offset * 12700));
            String part = headerPart.formatted(W, image);
            var doc = docs.input(para("A"), ref.replace("footer", "header"),
                    rel("f", "header", "header.xml") + rel("cfg", "settings", "settings.xml"),
                    Map.of("word/header.xml", part.getBytes(UTF_8), "word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                int gap = offset == -8.1f || offset == 220.1f ? 36 : 12;
                int x = Math.round(12 + offset + 2);
                require(Math.abs(y.get("A") - y.get("H") - gap) < .1
                        && (new PDFRenderer(file).renderImage(0).getRGB(x, 20) & 0xffffff) == 0x126599,
                        "页眉上下环绕图形未按左右间距和版心求交 " + offset + " " + y);
            }
        }
        // 通栏图旁另有紧密轮廓，只有独立挡住整行的轮廓才会按行距步进。交换锚点次序不改变结果。
        String contour = """
                <wp:wrapThrough wrapText="bothSides"><wp:wrapPolygon edited="0">
                  <wp:start x="0" y="0"/><wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/>
                  <wp:lineTo x="21600" y="0"/><wp:lineTo x="0" y="0"/>
                </wp:wrapPolygon></wp:wrapThrough>
                """;
        for (boolean whole : List.of(false, true)) for (boolean reverse : List.of(false, true)) {
            String bar = rectangle("<wp:wrapTopAndBottom/>", 20, 17, 4);
            String side = rectangle(contour, whole ? 216 : 40, 32, 0);
            String part = headerPart.formatted(W, reverse ? bar + side : side + bar);
            var data = docs.input(para("A"), ref.replace("footer", "header"),
                    rel("f", "header", "header.xml") + rel("cfg", "settings", "settings.xml"),
                    Map.of("word/header.xml", part.getBytes(UTF_8), "word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(data))) {
                var y = positions(file, true);
                require(Math.abs(y.get("H") - (whole ? 45.6f : 30.6f)) < .1f
                                && Math.abs(y.get("A") - y.get("H") - 12) < .1f,
                        "上下环绕和轮廓混排的有效起点错误 " + whole + " " + reverse + " " + y);
            }
        }
        // 纸底 40 磅浮表与页脚末段的接触边界，撤销试排后不能再预留一张表的高度。
        for (int distance : new int[]{799, 800, 801}) {
            String bottom = table.replace("1600", "4320").replace("w:vertAnchor=\"text\"", "w:vertAnchor=\"page\"")
                    .replace("w:tblpY=\"1\"", "w:tblpYSpec=\"bottom\"");
            String part = "<w:ftr xmlns:w=\"" + W + "\">" + bottom + "<w:p/></w:ftr>";
            var data = docs.input(para("A") + para("B") + para("D") + para("E"), ref,
                    rel("f", "footer", "footer.xml") + rel("cfg", "settings", "settings.xml"),
                    Map.of("word/footer.xml", part.getBytes(UTF_8), "word/settings.xml", MODERN),
                    PAGE.replace("w:footer=\"0\"", "w:footer=\"" + distance + "\""), STYLES);
            try (var file = docs.pdf(DocxDocument.open(data))) {
                require(file.getNumberOfPages() == 1 && positions(file).containsKey("C"),
                        "页脚浮表轻触末段挤出正文 " + distance);
            }
        }
        // 页脚的 12 磅行框与上下环绕图相交时，整段的原点上移，图下仍有一行。
        for (int offset : new int[]{6, 12}) {
            String image = rectangle("<wp:wrapTopAndBottom/>", 42, 16, offset)
                    + rectangle(wrap, 28, 12, 8).replaceFirst("<wp:posOffset>0", "<wp:posOffset>1219200");
            String part = headerPart.replace("w:hdr", "w:ftr").formatted(W, image);
            var doc = footerNote(part, PAGE.replace("w:footer=\"0\"", "w:footer=\"360\""), para("N"), false);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var page = new PDFRenderer(file).renderImage(0);
                int top = offset == 6 ? 74 : 102;
                require(file.getNumberOfPages() == 1 && Math.abs(positions(file, true).get("H") - 99.6) < .1
                                && (page.getRGB(32, top + 1) & 0xffffff) == 0x126599
                                && (page.getRGB(118, offset == 6 ? 77 : 99) & 0xffffff) == 0x126599,
                        "上下环绕页脚图应与同段侧排图共用锚点，恰好相切时不上移 " + offset);
            }
        }
        // 固定在纸上的横幅不能随页脚一起移动。左右环绕时文字上移，上下环绕时还可落在图形下方。
        for (boolean full : new boolean[]{true, false}) {
            String image = rectangle(full ? wrap : "<wp:wrapTopAndBottom/>", full ? 216 : 42, 16, 78)
                    .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
            String part = headerPart.replace("w:hdr", "w:ftr").formatted(W, image);
            var doc = footerNote(part, PAGE.replace("w:footer=\"0\"", "w:footer=\"360\""), para("N"), false);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && y.get("N") < 78
                        && (full ? y.get("H") < 78 && y.get("N") < y.get("H") : y.get("H") > 100),
                        "页脚图形遮挡文字或脚注 " + full + " " + y);
            }
        }
        // 单个矩形仍留有侧栏时，脚注可以在侧栏换行。对象偏下且上方更宽敞时则整块上移。
        for (int top : new int[]{115, 232, 211}) {
            String image = rectangle(top == 211 ? "<wp:wrapTopAndBottom/>" : wrap, 130, top == 115 ? 130 : 32, top)
                    .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
            String part = headerPart.replace("w:hdr", "w:ftr").formatted(W, image);
            var doc = footerNote(part, PAGE.replace("2400", "6000"), para("Note Alpha Beta Gamma Z"), false);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && (top == 115
                        ? Math.abs(x.get("N") - 147) < .1 && x.get("Z") >= 147 && y.get("N") < y.get("Z")
                        : Math.abs(x.get("N") - 12) < .1 && Math.abs(y.get("N") - (top - 2.4f)) < .1
                            && y.get("N").equals(y.get("Z"))),
                        "页脚图形旁的脚注宽度或位置不对 " + top + " " + x + " " + y);
            }
        }
        // 连续分节首个引用与上节共页，续页换用带图形的页脚。上一页按整宽拆好的行不能直接平移到窄栏。
        {
            String paper = PAGE.replace("2400", "6000");
            String image = rectangle(wrap, 130, 130, 115).replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
            String part = headerPart.replace("w:hdr", "w:ftr").formatted(W, image);
            var doc = footerNote(part, paper, para("WWWW WWWW WWWW WWWW Z").repeat(40), true);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                String contents = new PDFTextStripper() {
                    @Override protected void processTextPosition(org.apache.pdfbox.text.TextPosition t) {
                        if ("Z".equals(t.getUnicode())) {
                            require(t.getXDirAdj() + t.getWidthDirAdj() <= 228, "连续节的脚注续行超出了版心");
                        }
                        super.processTextPosition(t);
                    }
                }.getText(file);
                require(file.getNumberOfPages() > 2 && text(file, 1).contains("Z")
                        && text(file, file.getNumberOfPages()).contains("Z")
                        && contents.chars().filter(c -> c == 'Z').count() == 40, "连续节脚注跨页后丢行");
            }
        }
        for (int width : new int[]{60, 180, 216}) {
            boolean full = width == 216;
            String box = rectangle(wrap, full ? 216 : 68, 30, 0)
                    .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
            if (!full) box = box.replaceFirst("<wp:posOffset>0", "<wp:posOffset>1270000");
            var sample = docs.input(normal.formatted(width * 20, width * 20), ref.replace("footer", "header"),
                    rel("f", "header", "header.xml") + rel("conf", "settings", "settings.xml"),
                    Map.of("word/header.xml", headerPart.formatted(W, box).getBytes(UTF_8), "word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require(Math.abs(y.get("X") - y.get("H") - (width == 180 ? 30 : 12)) < .1
                        && (y.get("H") > 30) == full, "页眉图形只应推开与其相交的文字和表格");
            }
        }
        String rule = rectangle(wrap, 216, 2, 100)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
        String footerPart = headerPart.replace("w:hdr", "w:ftr").replace(">H<", ">Z<").formatted(W, rule);
        String links = rel("f", "footer", "footer.xml") + rel("conf", "settings", "settings.xml");
        var parts = Map.of("word/footer.xml", footerPart.getBytes(UTF_8), "word/settings.xml", MODERN);
        String body = "<w:p><w:pPr><w:widowControl w:val=\"0\"/></w:pPr><w:r><w:t>"
                + String.join("</w:t><w:br/><w:t>", "A", "B", "C", "D", "E", "F", "G", "H", "I")
                + "</w:t></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, ref, links, parts)))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 2 && text(file, 1).contains("G") && text(file, 2).contains("H")
                    && Math.abs(y.get("H") - y.get("A")) < .1,
                    "跨页续行不应继续为上一页的页脚横线留白");
        }
        for (boolean overlap : new boolean[]{true, false}) {
            String picture = rectangle("<wp:wrapTopAndBottom/>", 55, 40, 76)
                    .replace("wp:anchor distR", "wp:anchor allowOverlap=\"" + (overlap ? "1" : "0") + "\" distR")
                    .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"")
                    .replace("relativeFrom=\"column\"", "relativeFrom=\"page\"");
            try (var file = docs.pdf(DocxDocument.open(docs.input("<w:p>" + picture + "</w:p>", ref, links, parts)))) {
                var page = new PDFRenderer(file).renderImage(0);
                require((page.getRGB(33, 64) & 0xffffff) == (overlap ? 0xffffff : 0x126599)
                        && (page.getRGB(33, 83) & 0xffffff) == 0x126599,
                        "allowOverlap 关闭时，页面定位图形须上移避开页脚横线");
            }
        }
    }
}

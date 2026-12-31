package org.docplum.docx.checks.fields;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.model.text.NumberText;

import org.apache.pdfbox.pdmodel.font.PDType3Font;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.IOException;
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

/** 列表标记、段落编号、文本框编号与序数。 */
public record NumberingChecks(DocxFixtures docs) {
    public void run() throws IOException {
        numbering();
    }

    private void markerGrid() throws IOException {
        String list = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="1">
                  <w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/>
                    <w:suff w:val="space"/><w:lvlText w:val="%%1.23"/>
                    <w:rPr><w:sz w:val="24"/>%s</w:rPr></w:lvl>
                </w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num></w:numbering>
                """;
        String body = """
                <w:p><w:pPr><w:numPr><w:numId w:val="1"/></w:numPr></w:pPr><w:r><w:t>XY</w:t></w:r></w:p>
                """;
        String grid = "<w:docGrid w:type=\"linesAndChars\" w:linePitch=\"360\" w:charSpace=\"%d\"/>";
        for (boolean snap : List.of(true, false)) {
            var parts = Map.of("word/numbering.xml", list.formatted(W, snap ? "" : "<w:snapToGrid w:val=\"0\"/>").getBytes(UTF_8));
            String links = rel("list", "numbering", "numbering.xml");
            try (var plain = docs.pdf(DocxDocument.open(docs.input(body, grid.formatted(0), links, parts)));
                 var full = docs.pdf(DocxDocument.open(docs.input(body, grid.formatted(4096), links, parts)))) {
                var a = positions(plain);
                var b = positions(full);
                require(Math.abs(b.get("3") - a.get("3") - (snap ? 3 : 0)) < .05f
                        && Math.abs(b.get("X") - a.get("X") - (snap ? 5 : 0)) < .05f,
                        "编号和空格后缀应遵循字符网格及编号的局部开关 " + a + " / " + b);
            }
        }
    }

    private void markerLeading() throws IOException {
        String list = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="1">
                  <w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/><w:lvlText w:val="%%1."/>
                    <w:pPr><w:ind w:left="720" w:hanging="360"/></w:pPr>
                    <w:rPr><w:sz w:val="32"/></w:rPr>
                  </w:lvl></w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num></w:numbering>
                """.formatted(W);
        String item = """
                <w:p><w:pPr><w:numPr><w:numId w:val="1"/></w:numPr>
                  <w:spacing w:line="%d" w:lineRule="auto"/></w:pPr>%s</w:p>
                """;
        float single = 0;
        for (int line : new int[]{240, 480, 180}) {
            // 压缩时空项目和有文字项目的基线高度不同，只比较同类项目之间的步进。
            String body = item.formatted(line, "<w:r><w:t xml:space=\"preserve\"> </w:t></w:r>")
                    + item.formatted(line, "").repeat(2) + item.formatted(line, "<w:r><w:t>A</w:t></w:r>").repeat(2);
            var doc = DocxDocument.open(docs.input(body, "", rel("list", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", list.getBytes(UTF_8)), PAGE.replace("2400", "4800"), STYLES));
            try (var file = docs.pdf(doc)) {
                var y = positions(file, true);
                float space = y.get("2") - y.get("1"), empty = y.get("3") - y.get("2");
                float filled = y.get("5") - y.get("4");
                if (line == 240) single = space;
                require(Math.abs(space - empty) < .02f && Math.abs(space - single * line / 240) < .02f,
                        "空项目应连同大号编号按倍数调整行高 " + line + " " + y);
                require(line == 240 ? Math.abs(space - filled) < .02f : (space - filled) * (line - 240) > 0,
                        "有正文的项目应保留编号超出的高度 " + line + " " + y);
            }
        }
    }

    private void legacyLabelSpacing() throws IOException {
        String list = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="1">
                  <w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/>
                    <w:suff w:val="%s"/><w:lvlText w:val="2.%%1"/><w:legacy %s w:legacySpace="144" w:legacyIndent="%d"/>
                    <w:pPr><w:ind w:left="%d" w:hanging="%d"/></w:pPr>
                    <w:rPr><w:rFonts w:ascii="Courier New" w:hAnsi="Courier New"/><w:sz w:val="20"/></w:rPr>
                  </w:lvl></w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num></w:numbering>
                """;
        String body = """
                <w:p><w:pPr><w:numPr><w:numId w:val="1"/></w:numPr></w:pPr><w:r><w:t>X</w:t></w:r></w:p>
                """;
        String link = rel("n", "numbering", "numbering.xml");
        record Case(String suffix, String enabled, int indent, int hanging, float expected) {}
        for (var c : List.of(new Case("tab", "w:legacy=\"1\"", 0, 410, 25.2f),
                new Case("tab", "w:legacy=\"0\"", 0, 410, 20.5f), new Case("tab", "", 0, 410, 20.5f),
                new Case("tab", "w:legacy=\"1\"", 800, 300, 40), new Case("space", "w:legacy=\"1\"", 0, 820, 41),
                new Case("nothing", "w:legacy=\"1\"", 0, 300, 25.2f))) {
            var xml = list.formatted(W, c.suffix(), c.enabled(), c.indent(), c.hanging(), c.hanging());
            var parts = Map.of("word/numbering.xml", xml.getBytes(UTF_8));
            try (var doc = docs.pdf(DocxDocument.open(docs.input(body, "", link, parts)))) {
                var x = positions(doc);
                require(Math.abs(x.get("X") - x.get("2") - c.expected()) < .1,
                        "旧式编号必须为文字预留指定间距，并尊重关闭状态 " + c + x);
            }
        }
    }

    private void ordinalLabels() throws IOException {
        String list = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="1">
                  <w:lvl w:ilvl="0"><w:start w:val="%d"/><w:numFmt w:val="ordinalText"/>%s
                    <w:lvlText w:val="%%1:"/><w:rPr><w:lang w:val="fr-FR"/>%s</w:rPr></w:lvl>
                </w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num></w:numbering>
                """;
        String body = """
                <w:p><w:pPr><w:numPr><w:numId w:val="1"/></w:numPr>
                  <w:rPr><w:lang w:val="%s"/></w:rPr></w:pPr>
                  <w:r><w:rPr><w:lang w:val="en-US"/></w:rPr><w:t>X</w:t></w:r></w:p>
                """;
        record Example(String lang, int value, String word, boolean caps, boolean legal) {}
        for (var row : List.of(new Example("es-PE", 1, "PRIMERO", true, false),
                new Example("es-ES", 21, "Vigésimo primero", false, false),
                new Example("en-GB", 31, "Thirty-first", false, false),
                new Example("de-DE", 13, "Dreizehnte", false, false),
                new Example("fr-FR", 21, "Vingt et unième", false, false),
                new Example("it-IT", 3, "Terzo", false, false),
                new Example("it-IT", 110, "Centodecimo", false, false),
                new Example("pt-BR", 19, "Décimo nono", false, false),
                new Example("es-PE", 1, "1", true, true),
                new Example("th-TH", 2, "2", false, false))) {
            String numbering = list.formatted(W, row.value(), row.legal() ? "<w:isLgl/>" : "", row.caps() ? "<w:caps/>" : "");
            var document = DocxDocument.open(docs.input(body.formatted(row.lang()), "", rel("n", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", numbering.getBytes(UTF_8))));
            try (var file = docs.pdf(document)) {
                String expected = row.word() + ":";
                require(text(file, 1).replace(" ", "").equals(expected.replace(" ", "") + "X"),
                        "序数词、语言或层级覆盖错误 " + row + " " + text(file, 1));
            }
        }
        for (var row : List.of(new Example("hu-HU", 2, "2.", false, false),
                new Example("en-US", 2, "2nd", false, false),
                new Example("hu-HU", 2, "2", false, true))) {
            String numbering = list.replace("ordinalText", "ordinal").formatted(W, row.value(),
                    row.legal() ? "<w:isLgl/>" : "", "");
            var document = DocxDocument.open(docs.input(body.formatted(row.lang()), "", rel("n", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", numbering.getBytes(UTF_8))));
            try (var file = docs.pdf(document)) {
                String expected = row.word() + ":";
                require(text(file, 1).replace(" ", "").equals(expected + "X"),
                        "数字序数应使用段落标记的语言并保留后缀 " + row);
            }
        }
    }

    private void cellMarkerClip() throws IOException {
        String list = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0">
                  <w:start w:val="88"/><w:numFmt w:val="%s"/><w:suff w:val="%s"/><w:lvlText w:val="%s"/>
                  <w:lvlJc w:val="%s"/><w:pPr><w:ind w:%s="%d" w:hanging="360"/></w:pPr></w:lvl></w:abstractNum>
                  <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num></w:numbering>
                """;
        String body = """
                <w:tbl><w:tblPr><w:tblW w:w="3600" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:w="0"/><w:right w:w="0"/></w:tblCellMar></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="1200"/><w:gridCol w:w="1200"/></w:tblGrid>
                  <w:tr><w:tc><w:p/></w:tc><w:tc>
                    <w:p><w:pPr><w:numPr><w:numId w:val="1"/></w:numPr>%s</w:pPr>%s</w:p>
                    <w:p><w:r><w:t>X</w:t></w:r></w:p>
                  </w:tc><w:tc><w:p/></w:tc></w:tr></w:tbl>
                """;
        enum Mode { LTR, RTL, BULLET }
        record Example(int start, String pattern, String suffix, Mode mode, String body, boolean inside, boolean outside) {}
        for (var c : List.of(new Example(10, "%1", "tab", Mode.LTR, "", true, false),
                new Example(55, "%1", "space", Mode.LTR, "", true, true),
                new Example(70, "%1", "nothing", Mode.LTR, "", false, false),
                new Example(-16, "%1", "tab", Mode.LTR, "", false, false),
                new Example(-16, "%1    ", "nothing", Mode.LTR, "", false, false),
                new Example(55, "    %1", "nothing", Mode.LTR, "", false, false),
                new Example(70, "Title %1", "space", Mode.LTR, "", false, false),
                new Example(70, "%1", "space", Mode.RTL, "", false, false),
                new Example(70, "88", "tab", Mode.LTR, "", false, true),
                new Example(70, "88", "tab", Mode.BULLET, "", false, true),
                new Example(70, "%1", "space", Mode.LTR, "A", false, true),
                new Example(70, "%1", "tab", Mode.LTR, " ", false, true))) {
            boolean rtl = c.mode() == Mode.RTL;
            String edge = rtl ? "right" : "left";
            var label = list.formatted(W, c.mode() == Mode.BULLET ? "bullet" : "decimal", c.suffix(), c.pattern(), edge, edge,
                    c.start() * 20 + 360);
            var text = c.body().isEmpty() ? "" : "<w:r><w:t xml:space=\"preserve\">" + c.body() + "</w:t></w:r>";
            var table = body.formatted(rtl ? "<w:bidi/><w:jc w:val=\"right\"/>" : "", text);
            var parts = Map.of("word/numbering.xml", label.getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(table, "", rel("n", "numbering", "numbering.xml"), parts)))) {
                var page = new PDFRenderer(file).renderImage(0, 4);
                int marker = 0, following = 0, outside = 0;
                for (int y = 48; y < 144; y++) for (int x = 0; x < page.getWidth(); x++) {
                    if ((page.getRGB(x, y) & 255) > 128) continue;
                    if (x < 72 * 4 || x >= 132 * 4) outside++;
                    else if (y < 96) marker++;
                    else following++;
                }
                require(text(file, 1).contains("88") && (marker > 0) == c.inside()
                        && (outside > 0) == c.outside() && following > 0,
                        "空段自动编号不得覆盖相邻格，保留半悬挂、正文、项目符号及提取层 " + c + " " + marker + "/" + following + "/" + outside);
            }
        }
    }

    private void textBoxNumbering(String list, String styles, String item) throws IOException {
        String box = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:rect style="width:160pt;height:26pt" filled="f" stroked="f"><v:textbox inset="0,0,0,0">
                    <w:txbxContent>%s</w:txbxContent>
                  </v:textbox></v:rect>
                </w:pict></w:r></w:p>""";
        String restart = """
                <w:num w:numId="6"><w:abstractNumId w:val="1"/>
                  <w:lvlOverride w:ilvl="0"><w:startOverride w:val="8"/></w:lvlOverride>
                </w:num>""";
        String resetItem = """
                <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="6"/></w:numPr></w:pPr>
                  <w:r><w:t>D</w:t></w:r></w:p>""";
        String body = item.formatted("A") + box.formatted(item.formatted("B")) + item.formatted("C")
                + box.formatted(resetItem) + box.formatted(item.formatted("E")) + item.formatted("F");
        var doc = DocxDocument.open(docs.input(body, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", list.replace("</w:numbering>", restart + "</w:numbering>").getBytes(UTF_8)),
                PAGE.replace("2400", "6000"), styles));
        // 框内从 8 重新起算，后框的样式编号续为 9。正文仍从 2 续为 3。
        String expected = "1.A1.B2.C8.D9.E3.F";
        try (var file = docs.pdf(doc)) {
            String actual = text(file, 1);
            require(actual.equals(expected), "PDF 框内列表续号或正文隔离错误 " + actual);
        }
        // 未命名的域延续前框的实际列表；正文有自己的 1、2、3、4。
        String field = "<w:p><w:fldSimple w:instr=\"LISTNUM\"/><w:r><w:t>Y</w:t></w:r></w:p>";
        String flow = item.formatted("A") + box.formatted(item.formatted("X")) + field + box.formatted(field)
                + box.formatted(item.formatted("Z")) + item.formatted("C") + field + box.formatted(field);
        var mixed = DocxDocument.open(docs.input(flow,
                "", rel("list", "numbering", "numbering.xml"), Map.of("word/numbering.xml", list.getBytes(UTF_8)),
                PAGE.replace("2400", "6000"), styles));
        String sequence = "1.A1.X2.Y2.Y3.Z3.C4.Y4.Y";
        try (var file = docs.pdf(mixed)) {
            String actual = text(file, 1);
            require(actual.equals(sequence), "LISTNUM 未与所属正文或框内列表同步推进 " + actual);
        }
    }

    private void paragraphListFields(String list, String styles, String item) throws IOException {
        String levels = list.replace("</w:abstractNum>", """
                <w:lvl w:ilvl="1"><w:start w:val="1"/><w:numFmt w:val="lowerLetter"/>
                  <w:lvlText w:val="%1.%2)"/></w:lvl></w:abstractNum>""");
        String fields = """
                <w:p><w:fldSimple w:instr="LISTNUM"/><w:fldSimple w:instr="LISTNUM"/></w:p>
                <w:p><w:r><w:fldChar w:fldCharType="begin"/><w:instrText> LISTNUM </w:instrText>
                  <w:fldChar w:fldCharType="end"/></w:r></w:p>
                <w:p><w:fldSimple w:instr="LISTNUM \\l 2 \\s 5"/></w:p>
                <w:p><w:fldSimple w:instr="LISTNUM"/></w:p>
                <w:p><w:fldSimple w:instr="LISTNUM \\l 1" w:fldLock="1"><w:r><w:t>Keep</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:fldSimple w:instr="LISTNUM"><w:r><w:t>Cached</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:fldSimple w:instr="LISTNUM \\l 8"/></w:p>
                """;
        String body = item.formatted("A") + fields + item.formatted("B");
        var doc = DocxDocument.open(docs.input(body, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", levels.getBytes(UTF_8)), PAGE.replace("2400", "6000"), styles));
        String expected = "1.A2.2.a)3.3.e)3.f)KeepCached6.B";
        try (var file = docs.pdf(doc)) {
            String actual = text(file, 1);
            require(actual.equals(expected), "LISTNUM 首域、子级、重启、缓存和未知层级 " + actual);
        }

        // 同段隐式子级在明确的单级列表中仍占本级。未知实例不能借用前一个段落的列表。
        String single = list.replace("<w:lvl ", "<w:multiLevelType w:val=\"singleLevel\"/><w:lvl ");
        String mark = "<w:fldSimple w:instr=\"LISTNUM\"/>";
        String other = "<w:p><w:pPr><w:numPr><w:numId w:val=\"999\"/></w:numPr></w:pPr></w:p>";
        String content = item.formatted("A").replace("</w:p>", mark + "</w:p>") + "<w:p>" + mark + "</w:p>"
                + other + "<w:p>" + mark + "</w:p>" + item.formatted("B");
        var flat = DocxDocument.open(docs.input(content, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", single.getBytes(UTF_8)), PAGE.replace("2400", "6000"), styles));
        try (var file = docs.pdf(flat)) {
            String actual = text(file, 1);
            require(actual.equals("1.A2.3.4.B"), "单级 LISTNUM 或未定义列表承接错误 " + actual);
        }
    }

    private void numbering() throws IOException {
        legacyLabelSpacing();
        markerGrid();
        cellMarkerClip();
        markerLeading();
        ordinalLabels();
        String list = """
                <w:numbering xmlns:w="%s">
                  <w:abstractNum w:abstractNumId="1">
                    <w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/><w:lvlText w:val="%%1."/>
                      <w:pPr><w:ind w:left="840" w:hanging="420"/></w:pPr>
                    </w:lvl>
                  </w:abstractNum>
                  <w:num w:numId="5"><w:abstractNumId w:val="1"/></w:num>
                </w:numbering>
                """.formatted(W);
        String body = """
                <w:p><w:pPr><w:pStyle w:val="Indented"/><w:numPr><w:numId w:val="5"/></w:numPr></w:pPr>
                  <w:r><w:t>Override</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="Indented"/><w:numPr><w:numId w:val="0"/></w:numPr></w:pPr>
                  <w:r><w:t>Clear</w:t></w:r></w:p>
                """;
        var render = DocxDocument.open(docs.input(body, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", list.getBytes(UTF_8))));
        try (var file = docs.pdf(render)) {
            require(text(file, 1).equals("1.OverrideClear"), "取消编号后仍产生标记");
        }
        // 首行编号与其制表后缀共用段落标记底色，正文单独高亮不应染到缩进区。
        String yellow = "<w:rPr><w:highlight w:val=\"yellow\"/></w:rPr>";
        String marked = """
                <w:p><w:pPr><w:numPr><w:numId w:val="5"/></w:numPr>%s</w:pPr>
                  <w:r>%s<w:t>A</w:t></w:r></w:p>
                <w:p><w:pPr><w:numPr><w:numId w:val="5"/></w:numPr></w:pPr>
                  <w:r>%s<w:t>B</w:t></w:r></w:p>
                """.formatted(yellow, yellow, yellow);
        try (var file = docs.pdf(DocxDocument.open(docs.input(marked, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", list.getBytes(UTF_8)))))) {
            var image = new PDFRenderer(file).renderImage(0, 2);
            // 缩进 42 磅、悬挂 21 磅，页边距 12 磅。x=50 在标记与正文之间。
            require(text(file, 1).equals("1.A2.B") && (image.getRGB(100, 36) & 0xffffff) == 0xffff00
                    && (image.getRGB(100, 60) & 0xffffff) == 0xffffff, "编号后缀制表符高亮缺失或误用了正文底色");
        }
        String linkList = list.replace("<w:numFmt", "<w:pStyle w:val=\"Owner\"/><w:numFmt");
        String listStyle = """
                <w:style w:type="paragraph" w:styleId="%s"><w:pPr>
                  <w:numPr><w:numId w:val="5"/></w:numPr></w:pPr></w:style>
                """;
        String sharedStyles = STYLES.replace("</w:styles>",
                listStyle.formatted("Owner") + listStyle.formatted("Other") + "</w:styles>");
        String owner = "<w:p><w:pPr><w:pStyle w:val=\"Owner\"/></w:pPr><w:r><w:t>%s</w:t></w:r></w:p>";
        textBoxNumbering(linkList, sharedStyles, owner);
        paragraphListFields(linkList, sharedStyles, owner);
        String unmarked = """
                <w:p><w:pPr><w:pStyle w:val="Other"/></w:pPr><w:r><w:t>A</w:t><w:br/><w:t>B</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="Other"/><w:ind w:left="960"/></w:pPr><w:r><w:t>C</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(owner.formatted("X") + unmarked + owner.formatted("Y"),
                "", rel("list", "numbering", "numbering.xml"), Map.of("word/numbering.xml", linkList.getBytes(UTF_8)),
                PAGE, sharedStyles)))) {
            var x = positions(file);
            require(text(file, 1).equals("1.XABC2.Y") && Math.abs(x.get("A") - 33) < .1
                    && Math.abs(x.get("B") - 54) < .1 && Math.abs(x.get("C") - 39) < .1,
                    "非绑定样式应继承编号缩进，保留同层设置且不消耗序号 " + x);
        }
        // 编号接管下层样式的首个编号站。普通站、后续编号站以及同层段落另设的站点继续生效。
        String tabStyles = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:styleId="Old"><w:pPr><w:tabs>
                  <w:tab w:val="num" w:pos="360"/><w:tab w:val="num" w:pos="1600"/>
                </w:tabs></w:pPr></w:style>
                <w:style w:type="paragraph" w:styleId="Ordinary"><w:pPr>
                  <w:tabs><w:tab w:val="left" w:pos="360"/></w:tabs></w:pPr></w:style>
                </w:styles>
                """);
        String tabEntry = """
                <w:p><w:pPr><w:pStyle w:val="%s"/><w:numPr><w:numId w:val="5"/></w:numPr>%s</w:pPr>
                  <w:r>%s</w:r></w:p>
                """;
        String tabBody = tabEntry.formatted("Old", "", "<w:t>A</w:t><w:tab/><w:t>B</w:t>")
                + tabEntry.formatted("Ordinary", "", "<w:t>C</w:t>")
                + tabEntry.formatted("Old", "<w:tabs><w:tab w:val=\"num\" w:pos=\"500\"/></w:tabs>", "<w:t>D</w:t>");
        String tabLevel = list.replace("<w:ind", "<w:tabs><w:tab w:val=\"num\" w:pos=\"840\"/></w:tabs><w:ind")
                .replace("hanging=\"420\"", "hanging=\"840\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(tabBody, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", tabLevel.getBytes(UTF_8)), PAGE, tabStyles)))) {
            var x = positions(file);
            require(Math.abs(x.get("A") - 54) < .1 && Math.abs(x.get("B") - 92) < .1
                            && Math.abs(x.get("C") - 30) < .1 && Math.abs(x.get("D") - 37) < .1,
                    "编号制表位继承次序错误 " + x);
        }
        String bullet = list.replace("\"decimal\"", "\"bullet\"").replace("%1.", "*");
        String entry = """
                <w:p><w:pPr><w:numPr><w:numId w:val="5"/></w:numPr></w:pPr><w:r>%s</w:r></w:p>
                """;
        String bare = list.replace("<w:ind w:left=\"840\" w:hanging=\"420\"/>", "");
        String hungEntry = entry.replace("</w:pPr>", "<w:ind w:left=\"420\" w:hanging=\"420\"/></w:pPr>");
        String explicit = hungEntry.replace("<w:ind", "<w:tabs><w:tab w:val=\"left\" w:pos=\"840\"/></w:tabs><w:ind");
        String entries = hungEntry.formatted("<w:t>P</w:t>") + hungEntry.replace("420", "1200").formatted("<w:t>Q</w:t>")
                + explicit.formatted("<w:t>R</w:t>") + entry.formatted("<w:t>S</w:t><w:br/><w:t>T</w:t>");
        for (int mode : new int[]{14, 15}) {
            String opts = """
                    <w:settings xmlns:w="%s"><w:compat><w:doNotUseIndentAsNumberingTabStop/>
                      <w:compatSetting w:name="compatibilityMode" w:val="%d"/></w:compat></w:settings>
                    """.formatted(W, mode);
            var checks = docs.input(entries, "", rel("list", "numbering", "numbering.xml") + rel("s1", "settings", "settings.xml"),
                    Map.of("word/numbering.xml", bare.getBytes(UTF_8), "word/settings.xml", opts.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(checks))) {
                var x = positions(file);
                require(Math.abs(x.get("P") - 33) < .1 && Math.abs(x.get("Q") - (mode == 14 ? 48 : 72)) < .1
                                && Math.abs(x.get("R") - (mode == 14 ? 54 : 33)) < .1,
                        "旧版编号应先用可达的显式制表位，再取悬挂位置和默认制表位中靠前者 " + x);
                require(Math.abs(x.get("S") - 48) < .1 && Math.abs(x.get("T") - 12) < .1,
                        "编号级未指定缩进时，制表符只移动首行正文 " + x);
            }
            String zero = opts.replace("<w:compat>", "<w:defaultTabStop w:val=\"0\"/><w:compat>");
            var disabled = docs.input(entries, "", rel("list", "numbering", "numbering.xml") + rel("s1", "settings", "settings.xml"),
                    Map.of("word/numbering.xml", bare.getBytes(UTF_8), "word/settings.xml", zero.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(disabled))) {
                var x = positions(file);
                float end = x.get("S");
                require(end > 12 && end < 33 && Math.abs(x.get("P") - (mode == 14 ? end : 33)) < .1
                                && Math.abs(x.get("R") - (mode == 14 ? 54 : 33)) < .1,
                        "零默认间距下仍须区分编号可用的悬挂与显式站点 " + x);
            }
        }

        // 版心 216 磅。右侧从 162 开始时可排到 180 磅的默认制表位，179 开始时下站已在栏尾。
        for (int start : new int[]{162, 179}) {
            String art = rectangle(SQUARE_WRAP, start - 5, 36, 0);
            String words = "<w:p>" + art + "</w:p>" + hungEntry.formatted("<w:t>XY</w:t>");
            var page = docs.input(words, "", rel("list", "numbering", "numbering.xml") + rel("cfg", "settings", "settings.xml"),
                    Map.of("word/numbering.xml", bare.getBytes(UTF_8), "word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(page))) {
                var x = positions(file);
                var y = positions(file, true);
                require(text(file, 1).equals("1.XY") && Math.abs(x.get("X") - (start == 162 ? 192 : 33)) < .1
                                && Math.abs(y.get("X") - (start == 162 ? 33.6 : 57.6)) < .1 && y.get("X").equals(y.get("Y")),
                        "浮图侧边须同时容纳悬挂编号、制表后缀与首词 " + start + " " + x + " " + y);
            }
        }
        String gridList = list.replace("</w:lvl>", "<w:rPr><w:sz w:val=\"32\"/></w:rPr></w:lvl>");
        String gridEntries = entry.formatted("<w:t>A</w:t>") + entry.formatted("<w:t>B</w:t>");
        var onGrid = docs.input(gridEntries, "<w:docGrid w:type=\"lines\" w:linePitch=\"360\"/>",
                rel("list", "numbering", "numbering.xml"), Map.of("word/numbering.xml", gridList.getBytes(UTF_8)),
                PAGE, STYLES.replace("w:lineRule=\"exact\"", "w:lineRule=\"auto\""));
        try (var file = docs.pdf(DocxDocument.open(onGrid))) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 18) < .1, "编号字形的下伸部不应多占一格 " + y);
        }
        // 右对齐编号末端与正文缩进相接。显式站也不重复推进，改成正首行缩进才去下一站。
        String rightList = list.replace("<w:pPr>", "<w:lvlJc w:val=\"right\"/><w:pPr>")
                .replace("w:left=\"840\" w:hanging=\"420\"", "w:left=\"397\" w:firstLine=\"0\"");
        String labelsAtIndent = entry.formatted("<w:t>U</w:t>")
                + entry.replace("</w:pPr>", "<w:ind w:firstLine=\"60\"/></w:pPr>").formatted("<w:t>V</w:t>")
                + entry.replace("</w:pPr>", "<w:tabs><w:tab w:val=\"num\" w:pos=\"1080\"/></w:tabs></w:pPr>")
                        .formatted("<w:t>W</w:t>")
                + entry.replace("</w:pPr>", "<w:tabs><w:tab w:val=\"num\" w:pos=\"1080\"/></w:tabs>"
                        + "<w:ind w:firstLine=\"60\"/></w:pPr>").formatted("<w:t>Y</w:t>");
        for (boolean space : new boolean[]{false, true}) {
            String labelsXml = space ? rightList.replace("<w:lvlText", "<w:suff w:val=\"space\"/><w:lvlText") : rightList;
            var rightDoc = docs.input(labelsAtIndent, "", rel("list", "numbering", "numbering.xml")
                            + rel("cfg", "settings", "settings.xml"),
                    Map.of("word/numbering.xml", labelsXml.getBytes(UTF_8), "word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(rightDoc))) {
                var x = positions(file);
                require(Math.abs(x.get("U") - 31.85) < .1 && Math.abs(x.get("W") - 31.85) < .1
                                && Math.abs(x.get("V") - (space ? 34.85 : 48)) < .1
                                && Math.abs(x.get("Y") - (space ? 34.85 : 66)) < .1,
                        "右对齐编号的正文起点或显式后缀不正确 " + space + " " + x);
            }
        }
        String levelTab = list.replace("<w:ind w:left=\"840\" w:hanging=\"420\"/>",
                "<w:tabs><w:tab w:val=\"left\" w:pos=\"360\"/></w:tabs>");
        for (boolean hanging : new boolean[]{false, true}) {
            String item = entry.formatted("<w:t>A</w:t><w:br/><w:t>B</w:t>");
            if (hanging) item = item.replace("</w:pPr>", "<w:ind w:left=\"480\" w:hanging=\"480\"/></w:pPr>");
            var tabbed = DocxDocument.open(docs.input(item, "", rel("list", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", levelTab.getBytes(UTF_8))));
            try (var file = docs.pdf(tabbed)) {
                var x = positions(file);
                require(Math.abs(x.get("A") - x.get("1") - 18) < .05
                        && Math.abs(x.get("B") - x.get("1") - (hanging ? 24 : 0)) < .05,
                        "编号制表位与续行缩进应分别生效 " + x);
            }
        }
        String split = entry.formatted("<w:t>A</w:t>") + entry.formatted("<w:br w:type=\"page\"/>")
                + entry.formatted("<w:t>B</w:t>");
        var splitList = DocxDocument.open(docs.input(split, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", bullet.getBytes(UTF_8))));
        try (var file = docs.pdf(splitList)) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("*A") && text(file, 2).equals("*B"),
                    "独立分页符不能留下项目符号，也不能丢掉前后两项 " + text(file, 1));
        }
        String choice = """
                <mc:AlternateContent xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"
                    xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml">
                  <mc:Choice Requires="w14"><w:numFmt w:val="custom" w:format="%s"/></mc:Choice>
                  <mc:Fallback><w:numFmt w:val="upperRoman"/></mc:Fallback>
                </mc:AlternateContent>
                """;
        for (String pattern : List.of("001, 002, 003, ...", "Unsupported")) {
            String custom = list.replace("<w:numFmt w:val=\"decimal\"/>", choice.formatted(pattern));
            var framed = DocxDocument.open(docs.input(body, "", rel("list", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", custom.getBytes(UTF_8))));
            String label = pattern.startsWith("0") ? "001." : "I.";
            try (var file = docs.pdf(framed)) {
                require(text(file, 1).equals(label + "OverrideClear"),
                        "自定义位数与兼容编号应选择正确的分支 " + pattern);
            }
        }
        var empty = list.replace("w:val=\"%1.\"", "w:val=\"\"");
        var unlabeled = DocxDocument.open(docs.input(body, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", empty.getBytes(UTF_8))));
        try (var file = docs.pdf(unlabeled)) {
            require(text(file, 1).equals("OverrideClear"), "空编号应保留原段落文字");
        }
        String numbered = "<w:p><w:pPr><w:numPr><w:numId w:val=\"5\"/></w:numPr></w:pPr>";
        for (String definition : List.of(empty, empty.replace("\"decimal\"", "\"none\""))) {
            String item = numbered + "<w:r><w:t>X</w:t><w:tab/><w:t>Y</w:t></w:r></w:p>";
            var noLabel = docs.input(item, "", rel("list", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", definition.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(noLabel))) {
                var x = positions(file);
                require(Math.abs(x.get("X") - 54) < .1f && Math.abs(x.get("Y") - 84) < .1f,
                        "无编号字符时仍应先推进到编号缩进，再处理正文制表符 " + x);
            }
        }
        String aliases = list.replace("<w:num w:numId=\"5\">", """
                <w:abstractNum w:abstractNumId="2"><w:numStyleLink w:val="Linked"/></w:abstractNum>
                <w:abstractNum w:abstractNumId="3"><w:numStyleLink w:val="Cycle"/></w:abstractNum>
                <w:num w:numId="6"><w:abstractNumId w:val="2"/>
                  <w:lvlOverride w:ilvl="0"><w:startOverride w:val="8"/></w:lvlOverride></w:num>
                <w:num w:numId="7"><w:abstractNumId w:val="3"/></w:num>
                <w:num w:numId="5">""");
        String style = """
                <w:style w:type="numbering" w:styleId="%s"><w:pPr><w:numPr><w:numId w:val="%s"/></w:numPr>
                </w:pPr></w:style>
                """;
        String styles = STYLES.replace("</w:styles>", style.formatted("Linked", 5) + style.formatted("Cycle", 7) + "</w:styles>");
        String item = numbered.replace("\"5\"", "\"%d\"") + "<w:r><w:t>%s</w:t></w:r></w:p>";
        var linked = DocxDocument.open(docs.input(item.formatted(6, "A") + item.formatted(5, "B")
                + item.formatted(6, "C") + item.formatted(7, "D"), "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", aliases.getBytes(UTF_8)), PAGE, styles));
        try (var file = docs.pdf(linked)) {
            require(text(file, 1).equals("8.A1.B9.CD"),
                    "编号样式链接应使用本实例的起始值，循环引用应保留正文");
        }
        String page = "<w:br w:type=\"page\"/>";
        for (int breaks : new int[]{1, 2}) {
            String jump = para("A") + numbered + "<w:bookmarkStart w:id=\"1\" w:name=\"Jump\"/><w:r>"
                    + page.repeat(breaks) + "<w:t>B</w:t></w:r><w:bookmarkEnd w:id=\"1\"/></w:p>";
            var pages = DocxDocument.open(docs.input(jump, "", rel("list", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", list.getBytes(UTF_8))));
            try (var file = docs.pdf(pages)) {
                require(file.getNumberOfPages() == breaks + 1 && text(file, 1).equals("A")
                        && text(file, breaks + 1).equals("1.B"), "段首分页后书签与编号必须随正文移动 " + breaks);
            }
        }
        String hidden = numbered.replace("</w:pPr>", "<w:rPr><w:vanish/></w:rPr></w:pPr>");
        String sequence = hidden + "</w:p>" + numbered + "<w:r><w:t>A</w:t></w:r></w:p>"
                + hidden + "<w:r><w:t>B</w:t></w:r></w:p>" + numbered + "<w:r><w:t>C</w:t></w:r></w:p>"
                + hidden + "</w:p><w:tbl><w:tblGrid><w:gridCol w:w=\"1000\"/></w:tblGrid>"
                + "<w:tr><w:tc>" + para("T") + "</w:tc></w:tr></w:tbl>"
                + numbered + "<w:r><w:t>D</w:t></w:r></w:p>";
        var joined = DocxDocument.open(docs.input(sequence, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", list.getBytes(UTF_8))));
        try (var file = docs.pdf(joined)) {
            require(text(file, 1).equals("2.A3.BCT6.D"), "隐藏的段落标记应计数，同一行显示首个可见段落的编号");
        }
        String compressed = """
                <w:p><w:pPr><w:numPr><w:numId w:val="5"/></w:numPr>
                  <w:spacing w:line="120" w:lineRule="auto"/></w:pPr>
                  <w:r><w:t>A</w:t><w:br/><w:t>B</w:t><w:br/><w:t>C</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(compressed, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", list.getBytes(UTF_8)))))) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - (y.get("C") - y.get("B"))) < .02,
                    "编号不应迫使压缩行距的首行采用单倍高度");
        }
        String levels = list.replace("</w:abstractNum>", """
                  <w:lvl w:ilvl="1"><w:numFmt w:val="decimal"/><w:lvlText w:val="%1.%2."/>
                    <w:pPr><w:ind w:left="920" w:hanging="420"/></w:pPr>
                  </w:lvl>
                </w:abstractNum><w:num w:numId="6"><w:abstractNumId w:val="1"/></w:num>
                """);
        String auto = """
                <w:p><w:pPr><w:numPr><w:ilvl w:val="%d"/><w:numId w:val="%d"/></w:numPr>
                  <w:spacing w:beforeAutospacing="1" w:afterAutospacing="1"/>
                </w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                """;
        String switched = auto.formatted(0, 5, "A") + auto.formatted(1, 5, "B")
                + auto.formatted(0, 6, "C") + auto.formatted(1, 6, "D");
        for (boolean restart : new boolean[]{true, false}) {
            String overrides = levels.replace("<w:num w:numId=\"6\"><w:abstractNumId w:val=\"1\"/></w:num>", """
                    <w:num w:numId="6"><w:abstractNumId w:val="1"/>
                      <w:lvlOverride w:ilvl="0"><w:startOverride w:val="5"/></w:lvlOverride>
                      <w:lvlOverride w:ilvl="1"><w:startOverride w:val="6"/></w:lvlOverride>
                    </w:num>""");
            if (!restart) overrides = overrides.replace("<w:lvl w:ilvl=\"1\">", "<w:lvl w:ilvl=\"1\"><w:lvlRestart w:val=\"0\"/>");
            var numbering = DocxDocument.open(docs.input(switched, "", rel("list", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", overrides.getBytes(UTF_8))));
            try (var file = docs.pdf(numbering)) {
                require(text(file, 1).equals("1.A1.1.B5.C5." + (restart ? "6" : "2") + ".D"),
                        "共享编号切换实例时应区分重启层和独立层 " + restart);
            }
        }
        String ordered = auto.formatted(1, 5, "A") + auto.formatted(0, 6, "B")
                + auto.formatted(0, 6, "C").replace("beforeAutospacing=\"1\"", "before=\"100\" w:beforeAutospacing=\"0\"")
                + para("D");
        var skipped = DocxDocument.open(docs.input(ordered, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", levels.getBytes(UTF_8))));
        try (var file = docs.pdf(skipped)) {
            var y = positions(file, true);
            require(text(file, 1).equals("1.1.A2.B3.CD"), "跳级列表的起始值丢失或预读相邻段落时消耗了序号");
            require(Math.abs(y.get("B") - y.get("A") - 12) < .1
                    && Math.abs(y.get("C") - y.get("B") - 17) < .1
                    && Math.abs(y.get("D") - y.get("C") - 26) < .1, "自动列表间距未折叠或误删手动段距");
        }
        String control = "<w:sdt><w:sdtContent>" + auto.formatted(0, 6, "B") + "</w:sdtContent></w:sdt>";
        var wrappedList = docs.input(ordered.replace(auto.formatted(0, 6, "B"), control), "",
                rel("list", "numbering", "numbering.xml"), Map.of("word/numbering.xml", levels.getBytes(UTF_8)));
        try (var file = docs.pdf(DocxDocument.open(wrappedList))) {
            var y = positions(file, true);
            require(text(file, 1).equals("1.1.A2.B3.CD") && Math.abs(y.get("B") - y.get("A") - 12) < .1
                            && Math.abs(y.get("C") - y.get("B") - 17) < .1,
                    "相邻列表跨控件仍应折叠自动间距，不重复消费编号 " + y);
        }
        String legalLevels = levels.replace("w:val=\"decimal\"", "w:val=\"upperRoman\"")
                .replace("<w:numFmt w:val=\"upperRoman\"/><w:lvlText w:val=\"%1.%2.\"",
                        "<w:numFmt w:val=\"decimalZero\"/><w:isLgl/><w:lvlText w:val=\"%1.%2.\"");
        var legal = DocxDocument.open(docs.input(ordered, "",
                rel("list", "numbering", "numbering.xml") + rel("fonts", "fontTable", "fontTable.xml"),
                Map.of("word/numbering.xml", legalLevels.getBytes(UTF_8))));
        require(legal.warnings().stream().anyMatch(w -> w.contains("fontTable.xml")),
                "缺失字体表时应报告");
        try (var file = docs.pdf(legal)) {
            require(text(file, 1).equals("1.01.AII.BIII.CD"), "法律编号错误地修改了同一级别以外的标记");
        }
        require(NumberText.format(10, "ideographTraditional").equals("癸")
                        && NumberText.format(105, "thaiNumbers").equals("๑๐๕")
                && NumberText.format(11, "ideographTraditional").equals("11")
                && NumberText.format(12, "ideographZodiac").equals("亥")
                && NumberText.format(61, "ideographZodiacTraditional").equals("甲子")
                && NumberText.format(101, "chineseCounting").equals("一○一")
                && NumberText.format(101, "chineseCountingThousand").equals("一百〇一")
                && NumberText.format(1006, "ideographLegalTraditional").equals("壹仟零陸")
                && NumberText.format(13, "koreanDigital2").equals("一三")
                && NumberText.format(12, "japaneseCounting").equals("十二"), "东亚编号字形与进位错误");
        require(NumberText.format(16, "hebrew1").equals("טז")
                && NumberText.format(115, "hebrew1").equals("קטו")
                && NumberText.format(1521, "hebrew1").equals("אךכא")
                && NumberText.format(45, "hebrew2").equals("תתא")
                && NumberText.format(28, "arabicAlpha").equals("ي")
                && NumberText.format(29, "arabicAbjad").equals("أأ"), "希伯来或阿拉伯编号进位错误");
        require(NumberText.format(0, "decimalZero").equals("00")
                && NumberText.format(21, "decimalEnclosedCircle").equals("21")
                && NumberText.format(6, "chicago").equals("††")
                && NumberText.format(112, "ordinal").equals("112th")
                && NumberText.format(780, "upperLetter").equals("Z".repeat(30))
                && NumberText.format(781, "upperLetter").equals("A"), "编号越界回退或循环错误");
        String suffixes = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="1">
                  <w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/><w:suff w:val="space"/><w:lvlText w:val="X"/>
                    <w:rPr><w:sz w:val="20"/></w:rPr></w:lvl>
                  <w:lvl w:ilvl="1"><w:numFmt w:val="decimal"/><w:suff w:val="nothing"/><w:lvlText w:val="X"/>
                    <w:rPr><w:sz w:val="20"/></w:rPr></w:lvl>
                </w:abstractNum><w:num w:numId="5"><w:abstractNumId w:val="1"/></w:num></w:numbering>
                """.formatted(W);
        var suffix = DocxDocument.open(docs.input(auto.formatted(0, 5, "Y") + auto.formatted(1, 5, "Z"), "",
                rel("list", "numbering", "numbering.xml"), Map.of("word/numbering.xml", suffixes.getBytes(UTF_8))));
        try (var file = docs.pdf(suffix)) {
            var x = positions(file);
            require(Math.abs(x.get("Y") - x.get("Z") - 2.78f) < .03f, "编号后空格宽度或空后缀错误");
        }
        String symbols = list.replace("decimal", "bullet")
                .replace("<w:lvlText w:val=\"%1.\"/>", "<w:lvlText w:val=\"&#xF075;\"/>")
                .replace("</w:lvl>", "<w:rPr><w:rFonts w:ascii=\"Wingdings\"/></w:rPr></w:lvl>");
        body = body.replace("<w:t>Clear</w:t>", """
                <w:sym w:font="Symbol" w:char="F0B7"/><w:sym w:font="Wingdings" w:char="F06E"/>
                <w:sym w:font="Symbol" w:char="F0A8"/><w:sym w:font="Symbol" w:char="F061"/>""");
        var bullets = DocxDocument.open(docs.input(body, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", symbols.getBytes(UTF_8))));
        for (var family : List.of("Arial", "Symbol")) {
            var shy = symbols.replace("Wingdings", family).replace("&#xF075;", "&#xAD;");
            var mark = DocxDocument.open(docs.input(body, "", rel("list", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", shy.getBytes(UTF_8))));
            var expected = family.equals("Arial") ? "-" : "↑";
            try (var file = docs.pdf(mark)) {
                require(text(file, 1).startsWith(expected + "Override"), "PDF 项目符号缺失 " + family);
            }
        }
        try (var file = docs.pdf(bullets)) {
            require(text(file, 1).equals("◆Override•■♦α"), "PDF 复制文本时符号错误");
            if (docs.hasFont("Wingdings.ttf")) {
                var resources = file.getPage(0).getResources();
                boolean embedded = false;
                for (var name : resources.getFontNames()) {
                    if (resources.getFont(name) instanceof PDType3Font font && font.getName().contains("Wingdings")) {
                        embedded = true;
                    }
                }
                require(embedded, "提供符号字体时未使用原始轮廓");
                new PDFRenderer(file).renderImage(0);
            }
        }
    }
}

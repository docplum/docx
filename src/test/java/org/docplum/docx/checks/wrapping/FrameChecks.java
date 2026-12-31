package org.docplum.docx.checks.wrapping;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;

/** 框文、固定页眉框和框外避让。 */
public record FrameChecks(DocxFixtures docs) {
    public void run() throws IOException {
        marginFrames();
        frameClearance();
    }

    private void frameClearance() throws IOException {
        frameColumns();
        String frame = """
                <w:framePr w:w="1440" w:h="1920" w:hRule="exact" w:wrap="notBeside"
                    w:hAnchor="margin" w:vAnchor="page" w:x="0" w:y="240"/>
                """;
        String box = "<w:p><w:pPr>" + frame + "</w:pPr><w:r><w:t>F</w:t></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("A") + box + para("B"))))) {
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("A") && text(file, 2).equals("F")
                            && text(file, 3).equals("B"), "图文框占满版心时应单独移到下一页");
        }
        String small = box.replace("1920", "800");
        String table = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1440"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1440"/></w:tcPr>%s</w:tc></w:tr>
                </w:tbl>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(table.formatted(para("A")) + small + para("B"))))) {
            var y = positions(file, true);
            require(y.get("A") - y.get("F") >= 39.9f && y.get("B") > y.get("A"),
                    "前置表格应避开通栏图文框 " + y);
        }
        String styled = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:styleId="Framed"><w:pPr>%s</w:pPr></w:style></w:styles>
                """.formatted(frame.replace("1920", "800")));
        String cell = para("A").replace("<w:p>", "<w:p><w:pPr><w:pStyle w:val=\"Framed\"/></w:pPr>");
        var framed = docs.input(para("P") + table.formatted(cell) + small + para("B"), "",
                rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN), PAGE, styled);
        try (var file = docs.pdf(DocxDocument.open(framed))) {
            var y = positions(file, true);
            require(y.get("P") - y.get("A") >= 39.9f && y.get("A") < y.get("F") && y.get("F") < y.get("P"),
                    "首格从段落样式继承图文框时，表格与紧随段落同框 " + y);
        }
        // 首格只覆写横向放置，纵向锚点、框高和环绕从样式继承。题注明示完整属性。
        String right = styled.replace("w:x=\"0\"", "w:xAlign=\"right\"");
        for (String axis : List.of("w:xAlign=\"left\"", "w:x=\"0\"")) {
            String firstCell = cell.replace("</w:pPr>", "<w:framePr " + axis + "/></w:pPr>");
            String caption = small.replace("w:x=\"0\"", axis);
            var combined = docs.input(para("P") + table.formatted(firstCell) + caption + para("B"), "",
                    rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN), PAGE, right);
            try (var file = docs.pdf(DocxDocument.open(combined))) {
                var y = positions(file, true);
                require(y.get("P") - y.get("A") >= 39.9f && y.get("A") < y.get("F") && y.get("F") < y.get("P"),
                        "首格框的轴覆盖丢失、遮蔽了其余继承属性，或与题注错误分框 " + axis + y);
            }
        }
        for (boolean legacy : List.of(false, true)) {
            int gap = legacy ? 1440 : 360;
            for (int left : List.of(0, gap)) {
                String body = para("A") + small.replace("notBeside", "around")
                        .replace("w:w=\"1440\"", "w:w=\"" + (4320 - gap) + "\"")
                        .replace("w:x=\"0\"", "w:x=\"" + left + "\"");
                try (var file = docs.pdf(DocxDocument.open(legacy ? docs.input(body, "", "", Map.of()) : docs.modern(body)))) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("A") - y.get("F") - (left > 0 ? 40 : 0)) < .2f,
                            "框左留白恰达阈值时绕到下方，框右留白恰达阈值时可以同行 " + y);
                }
            }
        }
    }

    private void frameColumns() throws IOException {
        // 每栏 90 × 192 磅，左起点 24、右起点 126。正文每行 12 磅，框在左栏第五行之后声明。
        String sheet = """
                <w:pgSz w:w="4800" w:h="4800"/>
                <w:pgMar w:top="480" w:bottom="480" w:left="480" w:right="480" w:header="0" w:footer="0"/>
                """;
        String cols = "<w:cols w:num=\"2\" w:space=\"240\"/>";
        String settings = rel("cfg", "settings", "settings.xml");
        var parts = Map.of("word/settings.xml", MODERN);
        String frame = """
                <w:p><w:pPr><w:framePr w:w="1200" w:h="%d" w:hRule="exact" w:wrap="%s"
                  w:hAnchor="page" w:vAnchor="%s" w:x="%d" w:y="%d"/></w:pPr><w:r><w:t>F</w:t></w:r></w:p>
                """;
        String start = para("A") + para("M").repeat(4);
        for (String wrap : List.of("notBeside", "around", "none")) {
            String box = frame.formatted(960, wrap, "page", 2520, 480);
            String body = start + box + para("M").repeat(11) + para("B") + para("N").repeat(11) + para("C");
            var doc = docs.input(body, cols, settings, parts, sheet, STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                var y = positions(file, true);
                boolean full = wrap.equals("notBeside");
                require(file.getNumberOfPages() == (full ? 2 : 1)
                                && Math.abs(x.get("B") - (wrap.equals("around") ? 186 : 126)) < .1f
                                && Math.abs(y.get("B") - y.get("A") - (full ? 48 : 0)) < .1f
                                && (!full || text(file, 2).equals("C") && Math.abs(y.get("C") - y.get("A")) < .1f),
                        "换栏应按框的纸面交集重新绕排，换页不再保留 " + wrap + x + y);
            }
        }
        // 同一框顶，定页框和随文框的前一行恰好相接时结果不同。
        for (String ref : List.of("page", "text")) {
            boolean fixed = ref.equals("page");
            String box = frame.formatted(960, "notBeside", ref, 2520, fixed ? 1680 : 0);
            var doc = docs.input(start + box + para("M").repeat(15) + para("B"), cols, settings, parts, sheet, STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                require(Math.abs(y.get("B") - y.get("A") - (fixed ? 108 : 48)) < .1f,
                        "框顶与行底相接时应区分纵锚 " + ref + y);
            }
        }
        // 纸面位置不随前文换栏而变。仅有一行空间时检查框底相接、差一缇和差两缇。
        for (int h : List.of(3600, 3601, 3602)) {
            String box = frame.formatted(h, "notBeside", "page", 480, 480);
            var doc = docs.input(start + box + para("B"), cols, settings, parts, sheet, STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("F") - 24) < .1f
                                && Math.abs(x.get("A") - (h <= 3601 ? 24 : 126)) < .1f,
                        "固定框挤出前文时应先检查同页后栏 " + h + x);
            }
        }
        for (int left : List.of(480, 2520)) {
            String box = frame.formatted(960, "notBeside", "page", left, 480);
            String end = "<w:p><w:pPr><w:sectPr>" + sheet + cols + "</w:sectPr></w:pPr><w:r><w:t>E</w:t></w:r></w:p>";
            String body = start + box + para("M").repeat(3) + para("L") + para("M").repeat(3)
                    + para("R") + para("N").repeat(5) + end + para("S");
            var doc = docs.input(body, "<w:type w:val=\"continuous\"/>", settings, parts, sheet, STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("L") - (left == 480 ? 126 : 24)) < .1f
                                && Math.abs(x.get("R") - 126) < .1f && Math.abs(positions(file, true).get("S") - 177.6f) < .2f,
                        "均栏试排应完整计入固定框，正文按实际行距换栏 " + left + x);
            }
        }
    }

    private void frameAtPageEnd() throws IOException {
        // 余高 96pt。框的文字偏移不计入所需高度，超出一 twip 时移到下页。
        String sheet = """
                <w:pgSz w:w="7200" w:h="7200"/>
                <w:pgMar w:top="1440" w:left="1440" w:right="1440" w:bottom="1440"/>
                """;
        String line = """
                <w:p><w:pPr><w:widowControl w:val="0"/>%s
                    <w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="exact"/></w:pPr>
                    <w:r><w:t>%s</w:t></w:r></w:p>
                """;
        record AnchorCase(int height, int width, String wrap, String anchor, int framePage, int afterPage) {}
        for (var trial : List.of(new AnchorCase(1920, 4200, "notBeside", "text", 1, 2),
                new AnchorCase(1921, 4200, "notBeside", "text", 2, 2),
                new AnchorCase(1960, 1200, "around", "text", 2, 2),
                new AnchorCase(1960, 4200, "none", "text", 2, 2),
                new AnchorCase(1960, 4200, "notBeside", "margin", 1, 2),
                new AnchorCase(4400, 4200, "notBeside", "text", 2, 3))) {
            String frame = """
                    <w:framePr w:w="%d" w:h="%d" w:hRule="exact" w:wrap="%s"
                        w:vAnchor="%s" w:hAnchor="page" w:x="1440" w:y="%d"/>
                    """.formatted(trial.width(), trial.height(), trial.wrap(), trial.anchor(),
                            trial.anchor().equals("text") ? 160 : 2560);
            String body = line.formatted("", "A").repeat(10) + line.formatted(frame, "F") + line.formatted("", "B");
            var sample = docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), sheet, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                require(file.getNumberOfPages() == trial.afterPage()
                                && text(file, trial.framePage()).contains("F") && text(file, trial.afterPage()).contains("B"),
                        "图文框按框高试排，侧绕段不应再扣框高，超整页不可循环移页 " + trial);
            }
        }
    }

    private void automaticFrameWidth() throws IOException {
        // 版心左缘 12 pt，环绕间距 6 pt。单段自动宽不应把正文推到整个框的下方。
        String box = """
                <w:p><w:pPr><w:framePr w:hAnchor="margin" w:xAlign="left" w:vAnchor="text"
                    w:y="0" w:wrap="%s" w:hSpace="120" %s/>%s<w:rPr><w:rFonts w:ascii="Calibri"
                    w:hAnsi="Calibri"/><w:sz w:val="24"/></w:rPr></w:pPr>%s</w:p>
                """;
        String run = """
                <w:r><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri"/><w:sz w:val="24"/></w:rPr>
                    <w:t xml:space="preserve">%s</w:t></w:r>
                """;
        String empty = box.formatted("around", "", "", "");
        String shaded = box.formatted("around", "w:w=\"0\"", "<w:shd w:fill=\"FFDD00\"/>", "");
        String narrow = box.formatted("around", "w:w=\"1\"", "", "");
        String clear = box.formatted("notBeside", "", "", "");
        String mark = box.formatted("around", "", "", run.formatted("¶"));
        String single = box.formatted("around", "", "", run.formatted(" "));
        String spaces = box.formatted("around", "", "", run.formatted("   "));
        float start, space;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("A") + mark + para("B"))))) {
            start = positions(file).get("B");
        }
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("A") + single + para("B"))))) {
            space = positions(file).get("B");
        }
        require(start > 18 && space > 18, "标记与空格均应具有实际进宽 " + start + " " + space);
        record Sample(String frame, float start, float step) {}
        for (var sample : List.of(new Sample(empty, start, 12), new Sample(shaded, start, 12),
                new Sample(spaces, space, 12), new Sample(narrow, 18.05f, 12),
                new Sample(empty + empty, 12, 36), new Sample(clear, 12, 24))) {
            try (var file = docs.pdf(DocxDocument.open(docs.modern(para("A") + sample.frame() + para("B"))))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && !x.containsKey("¶")
                                && Math.abs(x.get("B") - sample.start()) < .1
                                && Math.abs(y.get("B") - y.get("A") - sample.step()) < .1,
                        "自动宽、整行避让或分组有误 " + sample + x + y);
            }
        }
    }

    private void frameAfterTable() throws IOException {
        String page = """
                <w:pgSz w:w="12240" w:h="15840"/>
                <w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="0" w:footer="720"/>
                """;
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:leftFromText="180" w:rightFromText="180" w:vertAnchor="page"
                    w:horzAnchor="margin" w:tblpXSpec="center" w:tblpY="2266"/>%s
                    <w:tblW w:w="%2$d" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="%2$d"/></w:tblGrid><w:tr>
                <w:trPr><w:trHeight w:val="6200" w:hRule="exact"/></w:trPr>
                <w:tc><w:tcPr><w:tcW w:w="%2$d" w:type="dxa"/></w:tcPr>%3$s</w:tc></w:tr></w:tbl>
                """;
        String line = """
                <w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="300" w:lineRule="exact"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="Calibri"/><w:sz w:val="22"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                """;
        String frame = """
                <w:p><w:pPr><w:framePr w:w="360" w:hSpace="180" w:wrap="%s" w:vAnchor="text" w:hAnchor="margin"
                    w:xAlign="%s" w:y="%d"/><w:spacing w:before="0" w:after="0" w:line="207" w:lineRule="exact"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="Calibri"/><w:sz w:val="12"/></w:rPr><w:t>X</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:line="290" w:lineRule="exact" w:before="0" w:after="160"/></w:pPr></w:p>
                """;
        // 实测表顶 113.25 pt，正文锚点 102 pt，框高 10.35 pt。18 缇正好相接，19 缇才相交。
        record Sample(int width, boolean never, String wrap, String align, int y, float left, float top, float tail) {}
        for (var s : List.of(
                new Sample(10728, true, "around", "center", 18, 297.12f, 111.12f, 457.68f),
                new Sample(10728, true, "around", "center", 19, 297.12f, 431.52f, 457.68f),
                new Sample(10728, true, "around", "center", 238, 297.12f, 431.52f, 457.68f),
                new Sample(10728, false, "around", "center", 238, 297.12f, 122.16f, 457.68f),
                new Sample(10728, true, "none", "center", 238, 297.12f, 122.16f, 457.68f),
                new Sample(2800, true, "around", "center", 238, 394.32f, 122.16f, 136.32f),
                new Sample(2800, true, "around", "left", 238, 72, 122.16f, 136.32f))) {
            String overlap = s.never() ? "<w:tblOverlap w:val=\"never\"/>" : "";
            String body = table.formatted(overlap, s.width(), line.formatted("U")) + line.formatted("A")
                    + line.formatted("B") + frame.formatted(s.wrap(), s.align(), s.y()) + line.formatted("Z");
            var path = docs.input(body, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(path))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && x.keySet().containsAll(List.of("U", "A", "B", "X", "Z"))
                                && Math.abs(x.get("X") - s.left()) < .3 && Math.abs(y.get("X") - s.top()) < .3
                                && Math.abs(y.get("Z") - s.tail()) < .3,
                        "浮表后的锚点定位或正文占位异常 " + s + x + y);
            }
        }
    }

    private void pageFrames() throws IOException {
        frameAfterTable();
        automaticFrameWidth();
        frameAtPageEnd();
        String side = """
                <w:p><w:pPr><w:framePr w:w="640" w:h="840" w:hRule="exact" w:wrap="notBeside"
                    w:hAnchor="page" w:vAnchor="page" w:x="%d" w:y="240" w:hSpace="180"/></w:pPr>
                  <w:r><w:t>F</w:t></w:r></w:p>
                """;
        for (int distance : new int[]{180, 181}) {
            var body = para("A") + side.formatted(3600 + distance) + para("B");
            var page = PAGE.replace("w:right=\"240\"", "w:right=\"1200\"");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), page, STYLES)))) {
                var y = positions(file, true);
                require(y.get("B") - y.get("A") > 11 && (distance == 180 ? y.get("A") > 54 : y.get("B") < 40),
                        "外侧 notBeside 框只在环绕边距接触版心时占整行 " + distance + y);
            }
        }
        String zeroFrame = """
                <w:framePr w:w="0" w:h="0" w:xAlign="left" w:vAnchor="margin" w:y="0" w:hRule="exact"/>
                """;
        String defaults = STYLES.replace("<w:pPr><w:spacing", "<w:pPr>" + zeroFrame + "<w:spacing");
        var ordinary = DocxDocument.open(docs.input(para("A").repeat(8) + para("B"), "",
                rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN), PAGE, defaults));
        try (var file = docs.pdf(ordinary)) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("AAAAAAAA") && text(file, 2).equals("B"),
                    "默认零尺寸左对齐不得把多页正文合成单个图文框");
        }
        String wrapped = "<w:p><w:pPr><w:framePr w:w=\"0\" w:h=\"0\" w:wrap=\"around\"/></w:pPr>"
                + "<w:r><w:t>F</w:t></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("A") + wrapped + wrapped + para("B"))))) {
            var y = positions(file, true);
            require(y.get("A") > y.get("F") && y.get("B") > y.get("A"),
                    "零尺寸时明示四周环绕仍应启用图文框 " + y);
        }
        String box = """
                <w:p><w:pPr><w:framePr w:w="1200" w:h="800" w:wrap="%s"
                    w:vAnchor="%s" w:hAnchor="page" w:x="200" w:y="240" w:hSpace="100"/>
                    <w:pBdr><w:top w:val="single" w:sz="4" w:space="1"/><w:bottom w:val="single" w:sz="4" w:space="1"/></w:pBdr>
                </w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                """;
        var doc = DocxDocument.open(docs.input(para("A") + box.formatted("around", "page", "F")
                + box.formatted("around", "page", "G") + para("B"), "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("F") - 10) < .2f && Math.abs(x.get("G") - 10) < .2f
                            && Math.abs(y.get("G") - y.get("F") - 12) < .2f
                            && x.get("A") >= 75 && x.get("B") >= 75,
                    "图文框坐标或前后段落的绕排错误 " + x + " " + y);
            var page = new PDFRenderer(file).renderImage(0, 4);
            require((page.getRGB(160, 207) & 255) < 150, "下边线应出现在指定的框高处");
        }
        var relative = DocxDocument.open(docs.input(para("A") + box.formatted("none", "text", "F")
                + para("B"), "", "", Map.of()));
        try (var file = docs.pdf(relative)) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("A") - 12) < .2f && Math.abs(x.get("B") - 12) < .2f
                            && Math.abs(y.get("B") - y.get("A") - 12) < .2f
                            && Math.abs(y.get("F") - y.get("B") - 13.5f) < .2f,
                    "相对文字的纵向偏移应计入上框留白，禁用环绕时正文位置不变 " + x + " " + y);
        }
    }

    private void checkFrameWarning(String content, boolean expected) throws IOException {
        var sample = DocxDocument.open(docs.modern(content));
        var result = sample.withLayoutFonts(docs.fonts()).writePdf(new ByteArrayOutputStream());
        require(result.warnings().stream().anyMatch(v -> v.contains("图文框内容超出纸张")) == expected,
                "图文框告警应区分实际纸边、页边距和原文指定的裁切 " + content + result.warnings());
    }

    private void footerFrameSpacing() throws IOException {
        String footer = """
                <w:ftr xmlns:w="%s"><w:p><w:pPr>
                    <w:framePr w:wrap="around" w:vAnchor="text" w:hAnchor="margin" w:xAlign="right" w:y="1"/>
                    <w:spacing w:after="%d"/></w:pPr><w:r><w:t>F</w:t></w:r></w:p>%s</w:ftr>
                """;
        String spacing = new String(MODERN, UTF_8).replace("<w:compat>", "<w:compat><w:doNotUseHTMLParagraphAutoSpacing/>");
        String refs = "<w:footerReference w:type=\"default\" r:id=\"f\"/>";
        String links = rel("f", "footer", "footer.xml") + rel("cfg", "settings", "settings.xml");
        for (int after : new int[]{0, 160}) {
            var parts = Map.of("word/footer.xml", footer.formatted(W, after, para("T")).getBytes(UTF_8),
                    "word/settings.xml", spacing.getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(para("A").repeat(8), refs, links, parts)))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("T") - y.get("F")) < .1,
                        "浮动页码的段后距不应抬高框、挤走末行 " + y);
            }
        }
    }

    private void fixedHeaderFrame() throws IOException {
        // 固定在纸面上的框要参与整段页眉试排，框的 XML 先后次序不应改变避让量。
        String page = """
                <w:pgSz w:w="6000" w:h="5600"/>
                <w:pgMar w:left="600" w:right="600" w:top="1600" w:bottom="1600" w:header="300" w:footer="300"/>
                """;
        String avoid = """
                <w:p><w:pPr><w:framePr w:w="960" w:h="480" w:hRule="exact" w:wrap="notBeside"
                  w:vAnchor="page" w:hAnchor="page" w:x="2240" w:y="320" w:vSpace="120"/></w:pPr>
                  <w:r><w:t>X</w:t></w:r></w:p>
                """;
        for (int mode : List.of(14, 15)) {
            byte[] config = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + mode + "\"").getBytes(UTF_8);
            for (String blocks : List.of(para("H") + avoid, avoid + para("H"))) {
                String header = "<w:hdr xmlns:w=\"" + W + "\">" + blocks + para("Q") + "</w:hdr>";
                var source = docs.input(para("A"), "<w:headerReference w:type=\"default\" r:id=\"h\"/>",
                        rel("h", "header", "header.xml") + rel("a", "settings", "settings.xml"),
                        Map.of("word/header.xml", header.getBytes(UTF_8), "word/settings.xml", config), page, STYLES);
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("A") - y.get("H") - (mode == 15 ? 34 : 65)) < .2
                                    && Math.abs(y.get("Q") - y.get("H") - 12) < .2,
                            "页眉固定框的上下环绕与垂直间距错误 " + mode + " " + y);
                }
            }
        }
        // 同一页眉框投到正文栏，auto 和 around 允许正文首行与框并排，第二行回到版心。
        for (String kind : List.of("auto", "around", "none")) {
            String frame = """
                    <w:p><w:pPr><w:framePr w:wrap="%s" w:vAnchor="margin" w:hAnchor="text"
                      w:xAlign="left" w:yAlign="inline" w:w="960"/></w:pPr><w:r><w:t>X</w:t></w:r></w:p>
                    """.formatted(kind);
            String header = "<w:hdr xmlns:w=\"" + W + "\">" + para("H") + frame + para("Q") + "</w:hdr>";
            var source = docs.input(para("A") + para("B"), "<w:headerReference w:type=\"default\" r:id=\"h\"/>",
                    rel("h", "header", "header.xml") + rel("a", "settings", "settings.xml"),
                    Map.of("word/header.xml", header.getBytes(UTF_8), "word/settings.xml", MODERN), page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file, false);
                var y = positions(file, true);
                require(Math.abs(x.get("A") - (kind.equals("none") ? 30 : 78)) < .2
                                && Math.abs(x.get("B") - 30) < .2 && Math.abs(y.get("A") - 89.52) < .2,
                        "页眉图文框向正文投影的环绕方式错误 " + kind + x + y);
            }
        }
        pageFrames();
        footerFrameSpacing();
    }

    private void marginFrames() throws IOException {
        fixedHeaderFrame();
        String full = """
                <w:p><w:pPr><w:framePr w:w="2000" w:h="1840" w:hRule="exact" w:wrap="notBeside"
                    w:hAnchor="margin" w:vAnchor="page" w:xAlign="inside" w:y="240"/></w:pPr>
                  <w:r><w:t>F</w:t></w:r></w:p>
                """;
        String corner = """
                <w:framePr w:hAnchor="margin" w:xAlign="outside" w:yAlign="top" w:wrap="notBeside"/>
                """;
        String grouped = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/><w:jc w:val="right"/>
                    <w:tblCellMar><w:left w:w="72" w:type="dxa"/><w:right w:w="72" w:type="dxa"/></w:tblCellMar>
                  </w:tblPr><w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="720"/></w:tblGrid>
                  <w:tr><w:tc><w:p><w:pPr>%s</w:pPr><w:r><w:t>T</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p/></w:tc></w:tr></w:tbl>
                <w:p><w:pPr>%s<w:jc w:val="center"/></w:pPr><w:r><w:t>C</w:t></w:r></w:p>
                """.formatted(corner, corner);
        var framed = DocxDocument.open(docs.input(full + grouped + para("B"), "", "", Map.of()));
        try (var file = docs.pdf(framed)) {
            var x = positions(file);
            require(file.getNumberOfPages() == 2 && text(file, 2).equals("B")
                            && Math.abs(x.get("F") - 12) < .2f && Math.abs(x.get("T") - 139.2f) < .2f
                            && x.get("C") > 179 && x.get("C") < 184,
                    "整行避让不应移动其他框，旧版题注应按表格文字边界居中 " + x);
        }
        String rowFrame = """
                <w:framePr w:w="2000" w:hAnchor="margin" w:vAnchor="margin" w:x="320" w:yAlign="top" w:wrap="around"/>
                """;
        for (boolean whole : List.of(false, true)) {
            var grid = new StringBuilder("""
                    <w:tbl><w:tblPr><w:tblW w:w="2000" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                      <w:tblGrid><w:gridCol w:w="2000"/></w:tblGrid>
                    """);
            for (char letter = 'A'; letter <= 'H'; letter++) {
                grid.append("""
                        <w:tr><w:trPr><w:trHeight w:val="400" w:hRule="exact"/></w:trPr>
                          <w:tc><w:p><w:pPr>%s</w:pPr><w:r><w:t>%s</w:t></w:r></w:p></w:tc></w:tr>
                        """.formatted(whole || letter == 'A' ? rowFrame : "", letter));
            }
            grid.append("</w:tbl>");
            if (whole) grid.append("<w:p><w:pPr>").append(rowFrame).append("</w:pPr><w:r><w:t>X</w:t></w:r></w:p>");
            var sample = DocxDocument.open(docs.modern(grid + "<w:p/>"));
            try (var file = docs.pdf(sample)) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == (whole ? 3 : 2) && (!whole || text(file, 3).isEmpty())
                        && y.get("H") < 108 && text(file, 2).contains("H")
                        && (whole ? text(file, 2).contains("X") && y.get("X") > y.get("H") && y.get("X") < 108
                                : Math.abs(x.get("A") - x.get("B") - 16) < .2f),
                        "框内表格只应合并相同定位的行，自动高长表的末行和题注应排在纸内 " + x + y);
            }
        }
        String clip = """
                <w:p><w:pPr><w:framePr w:w="1200" w:h="240" w:hRule="%s" w:wrap="notBeside"
                    w:hAnchor="margin" w:vAnchor="page" w:xAlign="center" w:y="480"/></w:pPr>
                  <w:r><w:t>S</w:t><w:br/><w:t>U</w:t></w:r></w:p>
                """;
        String atBottom = clip.replace("w:y=\"480\"", "w:y=\"1920\"");
        for (String rule : List.of("auto", "exact", "atLeast")) {
            String row = atBottom.formatted(rule);
            checkFrameWarning(row, false);
            checkFrameWarning(row.repeat(2), !rule.equals("exact"));
        }
        checkFrameWarning(atBottom.formatted("exact").replace("w:h=\"240\"", "w:h=\"0\"").repeat(2), true);
        String side = clip.formatted("auto").replace("w:hAnchor=\"margin\"", "w:hAnchor=\"page\"")
                .replace("w:xAlign=\"center\"", "w:x=\"%d\"");
        checkFrameWarning(side.formatted(4400), false);
        checkFrameWarning(side.formatted(4800), true);
        for (String rule : List.of("exact", "atLeast")) {
            var frameDoc = DocxDocument.open(docs.modern(para("A") + clip.formatted(rule) + para("B")));
            try (var file = docs.pdf(frameDoc)) {
                var y = positions(file, true);
                boolean exact = rule.equals("exact");
                require(Math.abs(y.get("A") - y.get("S") - (exact ? 12 : 24)) < .2f
                                && Math.abs(y.get("B") - y.get("A") - 12) < .2f,
                        "框顶接触前一行时按有效框高避让 " + y);
                var page = new PDFRenderer(file).renderImage(0, 2);
                int ink = 0;
                for (int j = 72; j < 96; j++) for (int i = 178; i < 216; i++)
                    if ((page.getRGB(i, j) & 255) < 150) ink++;
                require(exact ? ink == 0 : ink > 0, "仅固定框高应裁掉超出的第二行 " + ink);
            }
        }
        String zero = para("A") + """
                <w:p><w:pPr><w:framePr w:w="800" w:hAnchor="margin" w:vAnchor="margin"
                    w:x="800" w:y="0" w:wrap="none"/></w:pPr><w:r><w:t>Z</w:t></w:r></w:p>
                """;
        for (boolean legacy : List.of(true, false)) {
            try (var file = docs.pdf(DocxDocument.open(legacy ? docs.input(zero, "", "", Map.of()) : docs.modern(zero)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("Z") - y.get("A") - (legacy ? 12 : 0)) < .2f,
                        "零偏移时旧版随段落定位，新版按版心定位 " + y);
            }
        }
        String uneven = PAGE.replace("w:left=\"240\"", "w:left=\"960\"").replace("w:footer=\"0\"", "w:footer=\"360\"");
        String centered = """
                <w:ftr xmlns:w="%s">
                  <w:p><w:pPr><w:framePr w:hAnchor="page" w:xAlign="center" w:vAnchor="text" w:y="-80"/></w:pPr>
                    <w:fldSimple w:instr="PAGE"><w:r><w:t>9</w:t></w:r></w:fldSimple></w:p>
                  <w:p><w:r><w:t>P</w:t></w:r></w:p>
                </w:ftr>
                """.formatted(W);
        var sheet = DocxDocument.open(docs.input(para("A"), "<w:footerReference w:type=\"default\" r:id=\"f\"/>",
                rel("f", "footer", "footer.xml"), Map.of("word/footer.xml", centered.getBytes(UTF_8)), uneven, STYLES));
        try (var file = docs.pdf(sheet)) {
            var x = positions(file);
            var y = positions(file, true);
            require(x.containsKey("1") && Math.abs(x.get("1") - 120) < 6 && Math.abs(y.get("P") - y.get("1") - 4) < .1f,
                    "页脚应按纸张中线对齐并更新页码，不受正文左右边距差影响 " + x + " " + y);
        }
        // 随文字锚定的自动宽度页码框。在本行的另一侧续排，未声明框宽仍要遵守 around。
        // 居中组没有断点时，右侧需重寻制表位。有前导空格时，框左已消费本站。
        record FooterRun(String xml, boolean reseek, int next) {}
        String plain = "<w:tab/><w:t>P</w:t>";
        String spaced = "<w:tab/><w:t xml:space=\"preserve\"> P</w:t>";
        String emptyTail = "<w:tab/><w:tab/><w:tab/>";
        String nextGroup = "<w:tab/><w:t>Y</w:t>";
        for (var sample : List.of(
                new FooterRun("<w:t>X" + " ".repeat(180) + "P</w:t>", false, 0),
                new FooterRun(plain + emptyTail, true, 0), new FooterRun(spaced + emptyTail, false, 0),
                new FooterRun(plain + nextGroup, true, 162), new FooterRun(spaced + nextGroup, false, 147))) {
            String part = """
                    <w:ftr xmlns:w="%s">
                      <w:p><w:pPr><w:framePr w:wrap="around" w:vAnchor="text" w:hAnchor="margin"
                         w:xAlign="center" w:y="1"/></w:pPr><w:fldSimple w:instr="PAGE"><w:r><w:t>9</w:t></w:r></w:fldSimple></w:p>
                      <w:p><w:pPr><w:tabs><w:tab w:val="center" w:pos="2160"/><w:tab w:val="left" w:pos="2700"/>
                         <w:tab w:val="left" w:pos="3000"/><w:tab w:val="left" w:pos="3280"/>
                         <w:tab w:val="right" w:pos="4320"/></w:tabs></w:pPr><w:r>%s</w:r></w:p>
                    </w:ftr>
                    """.formatted(W, sample.xml());
            var data = docs.input(para("A"), "<w:footerReference w:type=\"default\" r:id=\"f\"/>",
                    rel("f", "footer", "footer.xml") + rel("cfg", "settings", "settings.xml"),
                    Map.of("word/footer.xml", part.getBytes(UTF_8), "word/settings.xml", MODERN),
                    PAGE.replace("w:footer=\"0\"", "w:footer=\"360\""), STYLES);
            try (var file = docs.pdf(DocxDocument.open(data))) {
                var x = positions(file);
                var y = positions(file, true);
                float px = x.get("P");
                require((sample.reseek() ? Math.abs(px - 147) < .2f : px > 120 && px < 128)
                                && Math.abs(y.get("P") - y.get("1")) < .1f
                                && Math.abs(y.get("P") - y.get("A") - 78) < .1f
                                && (sample.next() == 0 || Math.abs(x.get("Y") - sample.next()) < .2f
                                && Math.abs(y.get("Y") - y.get("P")) < .1f),
                        "居中页码框两侧应按实际断点续排，不能重复占行 " + sample + " " + x + y);
            }
        }
        String ref = "<w:footerReference w:type=\"default\" r:id=\"f\"/>";
        for (String align : List.of("left", "center", "right")) {
            String footer = """
                    <w:ftr xmlns:w="%s">
                      <w:p><w:pPr><w:framePr w:wrap="around" w:vAnchor="text" w:hAnchor="margin"
                          w:xAlign="%s" w:y="80"/><w:spacing w:after="240"/></w:pPr>
                        <w:r><w:t>F</w:t></w:r></w:p>
                      <w:p><w:r><w:t>P</w:t></w:r></w:p>
                    </w:ftr>
                    """.formatted(W, align);
            var doc = DocxDocument.open(docs.input(para("A"), ref, rel("f", "footer", "footer.xml"),
                    Map.of("word/footer.xml", footer.getBytes(UTF_8)), PAGE.replace("w:footer=\"0\"", "w:footer=\"360\""), STYLES));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                var y = positions(file, true);
                float edge = align.equals("left") ? 12 : align.equals("center") ? 120 : 228;
                require(Math.abs(x.get("F") - edge) < 8 && Math.abs(y.get("F") - y.get("P") - 4) < .1f
                                && Math.abs(y.get("P") - y.get("A") - 78) < .1f,
                        "页脚浮动框应相对正文栏对齐且不推高锚点段落 " + align + " " + x + " " + y);
            }
        }
    }
}

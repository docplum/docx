package org.docplum.docx.checks.table;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.TABLE_PADDING;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 表格偏移、首格缩进、列位置与几何边界。 */
public record TablePositionChecks(DocxFixtures docs) {
    public void run() throws IOException {
        tableOffsets();
        adjacentColumns();
        residualColumn();
        firstCellIndent();
        tableGeometry();
        cellDirection();
    }

    private static String fixedRow(int total, int indent, int column, String letters) {
        var cells = new StringBuilder();
        for (int i = 0; i < letters.length(); i++) {
            cells.append("<w:tc>").append(para(letters.substring(i, i + 1))).append("</w:tc>");
        }
        return """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="%d"/><w:tblInd w:type="dxa" w:w="%d"/>
                <w:tblBorders><w:top w:val="single" w:sz="8"/><w:bottom w:val="single" w:sz="8"/></w:tblBorders>
                <w:tblLayout w:type="fixed"/>%s</w:tblPr><w:tblGrid>%s</w:tblGrid>
                <w:tr><w:trPr><w:trHeight w:val="400" w:hRule="atLeast"/></w:trPr>%s</w:tr></w:tbl>
                """.formatted(total, indent, TABLE_PADDING, ("<w:gridCol w:w=\"" + column + "\"/>").repeat(letters.length()), cells);
    }

    private static void checkSpaceFonts(PDDocument file, String tail) throws IOException {
        var used = new HashSet<COSDictionary>();
        var reader = new PDFTextStripper() {
            @Override protected void processTextPosition(TextPosition t) {
                used.add(t.getFont().getCOSObject());
                super.processTextPosition(t);
            }
        };
        require(reader.getText(file).contains("AB" + tail), "单元格末尾带下划线的空格应保留原字符");
        var resources = file.getPage(0).getResources();
        for (var name : resources.getFontNames()) {
            require(used.contains(resources.getFont(name).getCOSObject()), "空格切换子集时写入了未出字的字体 " + name);
        }
    }

    private void firstCellIndent() throws IOException {
        String blanks = """
                <w:tbl><w:tblPr><w:tblW w:w="4200" w:type="dxa"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="392"/><w:gridCol w:w="283"/><w:gridCol w:w="3525"/></w:tblGrid><w:tr>
                  <w:tc><w:tcPr><w:tcW w:w="392" w:type="dxa"/></w:tcPr><w:p><w:pPr><w:ind w:right="%1$d"/></w:pPr></w:p></w:tc>
                  <w:tc><w:tcPr><w:tcW w:w="283" w:type="dxa"/></w:tcPr><w:p><w:pPr><w:ind w:right="%1$d"/></w:pPr>
                    <w:bookmarkStart w:name="Box" w:id="1"/><w:bookmarkEnd w:id="1"/></w:p></w:tc>
                  <w:tc><w:tcPr><w:tcW w:w="3525" w:type="dxa"/></w:tcPr>%2$s</w:tc></w:tr></w:tbl>
                """;
        float origin = 0;
        for (int indent : new int[]{0, 360}) {
            try (var file = docs.pdf(DocxDocument.open(docs.modern(blanks.formatted(indent, para("X")))))) {
                float x = positions(file).get("X");
                if (indent == 0) origin = x;
                require(Math.abs(x - origin) < .1, "空段与书签的右缩进不应扩大空列 " + x + " / " + origin);
            }
        }
        String numbering = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0">
                  <w:start w:val="10"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%%1-"/><w:lvlJc w:val="left"/>
                </w:lvl></w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num></w:numbering>
                """.formatted(W);
        String numbered = """
                <w:tbl><w:tblPr><w:tblW w:type="auto" w:w="0"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="1200"/></w:tblGrid>
                  <w:tr><w:tc><w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>
                    <w:tabs><w:tab w:val="num" w:pos="%d"/></w:tabs><w:ind w:left="40" w:hanging="40"/>
                  </w:pPr><w:r><w:t>Sept</w:t></w:r></w:p></w:tc><w:tc>%s</w:tc></w:tr></w:tbl>
                """;
        String links = rel("n", "numbering", "numbering.xml") + rel("c", "settings", "settings.xml");
        var parts = Map.of("word/numbering.xml", numbering.getBytes(UTF_8), "word/settings.xml", MODERN);
        float previous = 0;
        for (int tab : new int[]{480, 720}) {
            try (var file = docs.pdf(DocxDocument.open(docs.input(numbered.formatted(tab, para("Q")), "", links, parts)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(y.get("S").equals(y.get("t")) && (tab == 480 || Math.abs(x.get("Q") - previous - 12) < .1),
                        "自动列宽未保留编号后缀制表位 " + tab + " " + x + y);
                previous = x.get("Q");
            }
        }
        float empty = 0;
        for (String body : List.of("", "<w:r><w:t xml:space=\"preserve\"> </w:t></w:r>")) {
            String table = numbered.formatted(720, para("Q")).replace("<w:r><w:t>Sept</w:t></w:r>", body);
            try (var file = docs.pdf(DocxDocument.open(docs.input(table, "", links, parts)))) {
                var x = positions(file);
                if (body.isEmpty()) empty = x.get("Q");
                else require(x.get("Q") > empty + 30, "空编号与实际键入空格的编号不应占用相同列宽 " + empty + x);
            }
        }
        // 制表位可以早于悬挂缩进。格内带装饰的尾空格与无装饰的空格遵循相同的占宽规则。
        String earlierTab = numbered.formatted(360, para("Q")).replace("=\"40\"", "=\"420\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(earlierTab, "", links, parts)))) {
            float shortTab = positions(file).get("Q");
            require(Math.abs(previous - shortTab - 18) < .1, "制表位早于悬挂缩进时仍应按实际位置分列");
        }
        String field = """
                <w:r><w:t>AB</w:t></w:r><w:r><w:rPr><w:u w:val="single"/></w:rPr>
                <w:t xml:space="preserve">%s</w:t></w:r>
                """;
        String auto = """
                <w:tbl><w:tblPr><w:tblW w:type="auto" w:w="0"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="1200"/></w:tblGrid>
                  <w:tr><w:tc><w:p><w:pPr><w:wordWrap w:val="%d"/></w:pPr>%s</w:p>%s</w:tc>
                    <w:tc>%s</w:tc></w:tr></w:tbl>
                """;
        float plain = 0;
        for (boolean east : List.of(false, true)) for (int wrap : new int[]{1, 0}) {
            String conf = new String(MODERN, UTF_8).replace("<w:compat>", east ? "<w:compat><w:useFELayout/>" : "<w:compat>");
            var settings = Map.of("word/settings.xml", conf.getBytes(UTF_8));
            for (String tail : List.of("", " ".repeat(8), "\u00a0".repeat(8))) {
                String body = auto.formatted(wrap, field.formatted(tail), para("C"), para("Q"));
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("c", "settings", "settings.xml"), settings)))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    if (tail.isEmpty()) plain = x.get("Q");
                    else checkSpaceFonts(file, tail);
                    boolean grows = tail.startsWith("\u00a0") || !tail.isEmpty() && east && wrap == 0;
                    require((grows ? x.get("Q") > plain + 10 : Math.abs(x.get("Q") - plain) < .1)
                                    && Math.abs(y.get("C") - y.get("A") - 12) < .1,
                            "自动列宽与排字对尾空格处理不一致 " + east + "/" + wrap + " " + x + y);
                }
            }
        }

        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4000"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1100"/><w:gridCol w:w="2900"/></w:tblGrid><w:tr>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1100"/></w:tcPr>
                      <w:p><w:pPr><w:ind %s/></w:pPr>
                        <w:r>%s<w:t>AMMMMMMMMMZ</w:t></w:r></w:p>
                    </w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2900"/></w:tcPr>%s</w:tc>
                  </w:tr>
                </w:tbl>
                """;
        String first = "w:firstLine=\"200\"", hanging = "w:left=\"200\" w:hanging=\"200\"";
        String next = "<w:t>I</w:t><w:br/>";
        record Sample(String indent, String prefix, int shift, int growth, boolean wrap) {}
        for (boolean legacy : List.of(true, false)) {
            byte[] setting = new String(MODERN, UTF_8).replace("15", legacy ? "14" : "15").getBytes(UTF_8);
            float start = 0, edge = 0;
            for (var sample : List.of(new Sample("w:left=\"0\"", "", 0, 0, false),
                    new Sample(first, "", 10, legacy ? 0 : 10, legacy),
                    new Sample("w:left=\"200\"", "", 10, 10, false),
                    new Sample(first, next, 0, 0, false),
                    new Sample(hanging, next, 10, legacy ? 0 : 10, legacy))) {
                String rows = table.formatted(sample.indent(), sample.prefix(), para("B"));
                var path = docs.input(rows, "", rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", setting));
                try (var file = docs.pdf(DocxDocument.open(path))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    if (edge == 0) {
                        start = x.get("A");
                        edge = x.get("B");
                    }
                    require(Math.abs(x.get("A") - start - sample.shift()) < .1
                            && Math.abs(x.get("B") - edge - sample.growth()) < .1
                            && Math.abs(y.get("Z") - y.get("A") - (sample.wrap() ? 12 : 0)) < .1,
                            "自动列宽的首行、悬挂、整段缩进或手动换行处理错误 " + legacy + " " + sample + x + y);
                }
            }
        }
    }

    private void residualColumn() throws IOException {
        // 定宽表末行多出一格。gridSpan=0 与 1 相同，新增列必须给之前的列留下相同的分隔线。
        String shortGrid = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4800"/><w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:w="70" w:type="dxa"/><w:right w:w="70" w:type="dxa"/></w:tblCellMar>
                  </w:tblPr><w:tblGrid><w:gridCol w:w="2400"/><w:gridCol w:w="2400"/></w:tblGrid>
                  <w:tr><w:tc>%s</w:tc><w:tc>%s</w:tc></w:tr>
                  <w:tr><w:tc>%s</w:tc><w:tc>%s</w:tc>
                    <w:tc><w:tcPr>%s<w:gridSpan w:val="0"/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """;
        for (boolean explicit : new boolean[]{false, true}) {
            String extra = explicit ? "<w:tcW w:type=\"dxa\" w:w=\"800\"/>" : "";
            String rows = shortGrid.formatted(para("A"), para("B"), para("C"), para("D"), extra, para("I"));
            var path = docs.input(rows, "", rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    PAGE.replace("4800", "6980"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(path))) {
                var x = positions(file);
                double offset = x.get("I") - x.get("C");
                require(Math.abs(x.get("B") - x.get("D")) < .1 && Math.abs(offset - (explicit ? 205 : 223)) < .8,
                        "固定表格新增列应保留默认宽度并尊重显式格宽 " + x);
            }
        }
        String cell = "<w:tc><w:tcPr><w:tcW w:type=\"dxa\" w:w=\"%d\"/>"
                + "<w:gridSpan w:val=\"%d\"/></w:tcPr>%s</w:tc>";
        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="6500"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="1200"/><w:gridCol w:w="600"/>
                    <w:gridCol w:w="900"/><w:gridCol w:w="1800"/></w:tblGrid>
                  <w:tr>%s</w:tr><w:tr>%s</w:tr></w:tbl>
                """;
        String wide = cell.formatted(2000, 1, para("A")) + cell.formatted(1800, 2, para("B"))
                + cell.formatted(2700, 2, para("C"));
        String mixed = cell.formatted(3200, 2, para("D")) + cell.formatted(1500, 2, para("E"))
                + cell.formatted(0, 1, para("F")).replace("dxa", "auto");
        for (String rows : List.of(table.formatted(wide, mixed), table.formatted(mixed, wide))) {
            var path = docs.input(rows, "", rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    PAGE.replace("4800", "6980"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(path))) {
                var x = positions(file);
                require(Math.abs(x.get("C") - x.get("A") - 190) < .1 && Math.abs(x.get("F") - x.get("D") - 235) < .1,
                        "相邻行跨格只留一格自动宽时应保留已确定的分隔线 " + x);
            }
        }
    }

    private void adjacentColumns() throws IOException {
        String grid = fixedRow(3600, 0, 1800, "A") + fixedRow(2700, 100, 1350, "BC")
                + fixedRow(3600, 0, 1200, "DEF") + fixedRow(2400, 100, 2400, "G");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(grid)))) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("B") - x.get("A") - 11.25f) < .1 && x.get("B").equals(x.get("G"))
                    && Math.abs(x.get("E") - x.get("D") - 22.5f) < .1 && x.get("F").equals(x.get("C"))
                    && Math.abs(x.get("C") - x.get("A") - 112.5f) < .1,
                    "未写 tcW 的相邻固定表应按缩进行共享列界 " + x);
            require(Math.abs(y.get("G") - y.get("A") - 60) < .1,
                    "合表后的内侧不能重复应用原表外框 " + y);
        }
    }

    private void tableOffsets() throws IOException {
        // 15 个等宽字符略宽于 1800 缇。格框内起点遵守半条边线，断行宽度使用两侧净留白。
        for (int left : new int[]{-7, 0, 10}) for (int extra : new int[]{0, 1}) {
            int width = 1800 + left + 100 + extra;
            var grid = """
                    <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/>
                    <w:tblBorders><w:left w:val="single" w:sz="8"/><w:right w:val="single" w:sz="8"/></w:tblBorders>
                    <w:tblCellMar><w:left w:w="%d" w:type="dxa"/><w:right w:w="100" w:type="dxa"/></w:tblCellMar>
                    </w:tblPr><w:tblGrid><w:gridCol w:w="%d"/></w:tblGrid>
                    <w:tr><w:tc><w:p><w:r><w:rPr><w:rFonts w:ascii="Courier New"/><w:sz w:val="20"/></w:rPr>
                    <w:t>ABCDEFGHIJKLM Z</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                    """.formatted(left, width);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(grid)))) {
                var y = positions(file, true);
                require(Math.abs(positions(file).get("A") - 13) < .05
                                && (y.get("Z") > y.get("A") + 1) == (extra == 0),
                        "格线和声明内边距重复扣宽 " + left + "/" + width + " " + y);
            }
        }
        String one = """
                <w:tbl><w:tblPr>%s<w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1800"/></w:tblGrid>
                <w:tr><w:tc>%s</w:tc></w:tr></w:tbl>
                """;
        String own = "<w:tblStyle w:val=\"Separate\"/>";
        String explicitMargin = "<w:tblCellMar><w:left w:w=\"144\" w:type=\"dxa\"/></w:tblCellMar>";
        String definitions = STYLES.replace("</w:styles>", """
                <w:style w:type="table" w:styleId="TableNormal" w:default="1"><w:name w:val="Normal Table"/></w:style>
                <w:style w:type="table" w:styleId="Separate"><w:name w:val="Separate"/></w:style>
                </w:styles>""");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(one.formatted("", para("A")))))) {
            require(Math.abs(positions(file).get("A") - 12.5) < .1, "没有定义表格样式时保留半磅起距");
        }
        String different = one.formatted("", para("A")) + para("") + one.formatted(own, para("B"))
                + para("") + one.formatted(own + explicitMargin, para("C"));
        try (var file = docs.pdf(DocxDocument.open(docs.input(different, "", rel("conf", "settings", "settings.xml"),
                Map.of("word/settings.xml", MODERN), PAGE, definitions)))) {
            var x = positions(file);
            require(Math.abs(x.get("A") - 17.4) < .1 && Math.abs(x.get("B") - 12) < .1
                    && Math.abs(x.get("C") - 19.2) < .1, "普通表格样式、独立样式与表格指定的内边距应分别生效");
        }
        // 表格错引段落或字符样式时，表级属性和格中文字须回到同一默认表格样式。
        String fallbackStyles = definitions.replace("<w:name w:val=\"Normal Table\"/>",
                "<w:name w:val=\"CustomBase\"/><w:tblPr>" + explicitMargin + "</w:tblPr>")
                .replace("</w:styles>", """
                        <w:style w:type="paragraph" w:styleId="Wrong"><w:pPr><w:ind w:left="560"/></w:pPr></w:style>
                        <w:style w:type="character" w:styleId="Glyph"><w:rPr><w:b/></w:rPr></w:style>
                        <w:style w:type="table" w:styleId="Derived"><w:basedOn w:val="TableNormal"/></w:style>
                        </w:styles>""");
        String wrong = "<w:tblStyle w:val=\"Wrong\"/>";
        String cells = one.formatted(wrong, para("A")) + para("") + one.formatted(own, para("B")) + para("")
                + one.formatted(wrong + explicitMargin.replace("144", "0"), para("C")) + para("")
                + one.formatted(wrong.replace("Wrong", "Glyph"), para("D")) + para("")
                + one.formatted(wrong.replace("Wrong", "Derived"), para("E")) + para("")
                + one.formatted(wrong.replace("Wrong", "Missing"), para("F")) + para("")
                + one.formatted(wrong + explicitMargin.replace("144", "360"), para("G"));
        try (var file = docs.pdf(DocxDocument.open(docs.input(cells, "", rel("conf", "settings", "settings.xml"),
                Map.of("word/settings.xml", MODERN), PAGE, fallbackStyles)))) {
            var x = positions(file);
            for (String key : List.of("A", "D", "E", "F"))
                require(Math.abs(x.get(key) - 19.2) < .1, "表格默认值或有效继承未生效 " + x);
            require(Math.abs(x.get("B") - 12) < .1 && Math.abs(x.get("C") - 12) < .1
                    && Math.abs(x.get("G") - 30) < .1, "默认表格样式影响了有效引用或明示边距 " + x);
        }
        String zeroIndent = "<w:tblInd w:type=\"dxa\" w:w=\"0\"/>";
        String legacyTables = one.formatted(explicitMargin, para("A")) + para("")
                + one.formatted(own + explicitMargin, para("B")) + para("")
                + one.formatted(own + zeroIndent + explicitMargin, para("C"));
        byte[] oldLayout = new String(MODERN, UTF_8).replace("\"15\"", "\"14\"").getBytes(UTF_8);
        try (var file = docs.pdf(DocxDocument.open(docs.input(legacyTables, "", rel("conf", "settings", "settings.xml"),
                Map.of("word/settings.xml", oldLayout), PAGE, definitions)))) {
            var x = positions(file);
            require(Math.abs(x.get("A") - 12) < .1 && Math.abs(x.get("B") - 19.2) < .1
                    && Math.abs(x.get("C") - 12) < .1, "旧版表格缩进继承、缺省与明示为零的区别 " + x);
        }
        // 兼容开关与命名选项可能分两段写入。既有兼容模式不得被后段同名项改变。
        for (boolean conflict : List.of(false, true)) {
            String prior = conflict ? "<w:compatSetting w:name=\"compatibilityMode\" w:val=\"14\"/>" : "";
            String split = new String(MODERN, UTF_8).replace("<w:compat>",
                    "<w:compat><w:doNotExpandShiftReturn/>" + prior + "</w:compat><w:compat>");
            var sample = docs.input(legacyTables, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", split.getBytes(UTF_8)), PAGE, definitions);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var x = positions(file);
                require(Math.abs(x.get("C") - (conflict ? 12 : 19.2)) < .1, "分段兼容选项丢失或覆盖 " + x);
            }
        }
        String padded = definitions.replace("<w:name w:val=\"Separate\"/>",
                "<w:name w:val=\"Separate\"/><w:tblPr>" + explicitMargin + "</w:tblPr>");
        String cell = one.replace("<w:tc>", "<w:tc><w:tcPr><w:tcMar>%s</w:tcMar></w:tcPr>");
        String leftMargin = "<w:left w:type=\"dxa\" w:w=\"80\"/>";
        String standalone = cell.formatted("", leftMargin, para("A")) + para("")
                + cell.formatted(zeroIndent, leftMargin, para("B"));
        try (var file = docs.pdf(DocxDocument.open(docs.input(standalone, "", "", Map.of())))) {
            var x = positions(file);
            require(Math.abs(x.get("A") - 16) < .1 && Math.abs(x.get("B") - 12) < .1,
                    "无普通表格样式时，省略缩进与明示零缩进应分别对齐网格和首格文字 " + x);
        }
        for (String unit : List.of("pct", "auto", "nil", "dxa")) {
            String start = "<w:start w:type=\"" + unit + "\" w:w=\"320\"/>";
            String table = one.formatted(own + "<w:tblCellMar>" + start + "</w:tblCellMar>", para("A"));
            String override = cell.formatted(own, start, para("B"));
            String sides = cell.formatted(own, "<w:start w:w=\"60\"/><w:left w:w=\"40\"/>", para("C"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(table + para("") + override + para("") + sides,
                    "", rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN), PAGE, padded)))) {
                var x = positions(file);
                require(Math.abs(x.get("A") - (unit.equals("dxa") ? 28 : 12)) < .1
                        && Math.abs(x.get("B") - (unit.equals("dxa") ? 28 : 19.2)) < .1
                        && Math.abs(x.get("C") - 15) < .1, "表格和单元格边距单位或方向失效 " + unit + x);
            }
        }
        String mirrored = """
                <w:tbl><w:tblPr><w:bidiVisual/><w:tblLayout w:type="fixed"/>
                  <w:tblBorders><w:left w:val="single" w:sz="16" w:color="FF0000"/>
                  <w:right w:val="single" w:sz="24" w:color="0000FF"/></w:tblBorders></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1000"/><w:gridCol w:w="800"/><w:gridCol w:w="1200"/></w:tblGrid>
                  <w:tr><w:trPr><w:tblHeader/></w:trPr><w:tc>%s</w:tc><w:tc>%s</w:tc><w:tc>%s</w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr>%s</w:tc><w:tc>%s</w:tc></w:tr>
                </w:tbl>
                """.formatted(para("A"), para("B"), para("C"), para("D"), para("E"))
                .replace("</w:tblPr>", TABLE_PADDING + "</w:tblPr>");
        var reverse = DocxDocument.open(docs.modern(mirrored));
        try (var file = docs.pdf(reverse)) {
            var x = positions(file);
            require(Math.abs(x.get("A") - x.get("B") - 40) < .1 && Math.abs(x.get("B") - x.get("C") - 60) < .1
                            && Math.abs(x.get("D") - x.get("B")) < .1 && Math.abs(x.get("C") - x.get("E")) < .1,
                    "从右向左放置完整的合并单元格");
        }
        // 大缩进只在右起节中受限，右装订或单独的表格方向都不能触发限制。
        for (String sect : new String[]{"<w:bidi/>", "<w:bidi w:val=\"0\"/>", "<w:rtlGutter/>"}) {
            String indented = mirrored.replace("<w:bidiVisual/>",
                    "<w:bidiVisual/><w:tblInd w:type=\"dxa\" w:w=\"2100\"/>");
            var doc = DocxDocument.open(docs.input(indented, sect, rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN)));
            boolean rightToLeft = sect.equals("<w:bidi/>");
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                require(Math.abs(x.get("C") - (rightToLeft ? 18.4f : -23.1f)) < .3f
                                && Math.abs(x.get("A") - x.get("C") - 100) < .1f,
                        "节方向或表格缩进丢失 " + sect + x);
            }
        }
        var normal = DocxDocument.open(docs.modern(mirrored.replace("<w:bidiVisual/>", "<w:bidiVisual w:val=\"0\"/>")));
        try (var file = docs.pdf(normal)) {
            var x = positions(file);
            require(Math.abs(x.get("B") - x.get("A") - 50) < .1,
                    "明确关闭双向表格后第一列应在左侧");
        }

        String spacing = """
                <w:tbl><w:tblPr><w:tblCellSpacing w:type="dxa" w:w="120"/><w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:w="20"/><w:right w:w="20"/></w:tblCellMar></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="1600"/></w:tblGrid>
                  <w:tr><w:tc>%s</w:tc><w:tc>%s</w:tc></w:tr>
                  <w:tr><w:tc>%s</w:tc><w:tc>%s</w:tc></w:tr></w:tbl>
                """.formatted(para("M"), para("N"), para("O"), para("P")) + para("Q");
        var spaced = DocxDocument.open(docs.modern(spacing));
        // 两行，格间距 6 磅。自动高只取正文的 12 磅。省略 hRule 时 20 磅仍为下限。
        for (String rule : List.of("auto", "", "atLeast", "exact")) {
            String attr = rule.isEmpty() ? "" : " w:hRule=\"" + rule + "\"";
            String rows = spacing.replace("<w:tr>", "<w:tr><w:trPr><w:trHeight w:val=\"400\"" + attr + "/></w:trPr>");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(rows)))) {
                var y = positions(file, true);
                int expected = switch (rule) {
                    case "auto" -> 48;
                    case "exact" -> 46;
                    default -> 64;
                };
                require(Math.abs(y.get("Q") - y.get("M") - expected) < .1,
                        "独立边框的格间距或行高类型处理错误 " + rule + " " + y);
            }
        }
        String gapFill = spacing.replace("<w:tblPr>", "<w:tblPr><w:shd w:val=\"clear\" w:fill=\"336699\"/>")
                .replace(para("M"), "<w:tcPr><w:shd w:val=\"clear\" w:fill=\"A7E5D2\"/></w:tcPr>" + para("M"))
                .replace(para("N"), "<w:tcPr><w:shd w:val=\"clear\" w:fill=\"auto\"/></w:tcPr>" + para("N"))
                .replace(para("O"), "<w:tcPr><w:shd w:val=\"clear\" w:fill=\"FFFFFF\"/></w:tcPr>" + para("O"))
                .replace(para("P"), "<w:tcPr><w:shd w:val=\"nil\"/></w:tcPr>" + para("P"));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(gapFill)))) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            require((page.getRGB(32, 56) & 0xffffff) == 0x336699 && (page.getRGB(184, 56) & 0xffffff) == 0x336699
                            && (page.getRGB(240, 80) & 0xffffff) == 0x336699 && (page.getRGB(240, 32) & 0xffffff) == 0x336699,
                    "表底纹应覆盖外侧和格间的横纵间距");
            require((page.getRGB(120, 56) & 0xffffff) == 0xa7e5d2 && (page.getRGB(240, 56) & 0xffffff) == 0xffffff
                            && (page.getRGB(120, 108) & 0xffffff) == 0xffffff && (page.getRGB(240, 108) & 0xffffff) == 0xffffff,
                    "格内的指定颜色、自动底色和 nil 不受表格间距底纹影响");
        }
        String tableFill = spacing.replace("<w:tblPr>", "<w:tblPr><w:shd w:val=\"clear\" w:fill=\"336699\"/>");
        for (String rows : List.of(tableFill, tableFill.replace("<w:tblCellSpacing w:type=\"dxa\" w:w=\"120\"/>", ""))) {
            try (var file = docs.pdf(DocxDocument.open(docs.modern(rows)))) {
                var page = new PDFRenderer(file).renderImage(0, 2);
                require((page.getRGB(120, 56) & 0xffffff) == 0xffffff,
                        "未指定格底纹时，表级底纹不能填入单元格");
            }
        }
        String mixedWidths = """
                <w:tbl><w:tblPr><w:tblW w:type="pct" w:w="5000"/><w:tblCellSpacing w:type="dxa" w:w="30"/>
                <w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="990"/><w:gridCol w:w="2340"/><w:gridCol w:w="990"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="900"/></w:tcPr>%s</w:tc>
                <w:tc><w:tcPr><w:tcW w:type="auto" w:w="0"/></w:tcPr>%s</w:tc>
                <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="900"/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """.formatted(para("A"), para("B"), para("C"));
        for (boolean legacy : new boolean[]{false, true}) {
            var source = legacy ? docs.input(mixedWidths, "", "", Map.of()) : docs.modern(mixedWidths);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - 48) < .1
                                && Math.abs(x.get("C") - x.get("A") - (legacy ? 171 : 165)) < .1,
                        "独立边框下绝对列宽不含格间距，旧版表宽要容纳左右两端的空隙 " + x);
            }
        }
        String tabbed = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1440"/><w:gridCol w:w="2880"/></w:tblGrid><w:tr><w:tc>
                <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="%d"/></w:tabs></w:pPr><w:r><w:t>L</w:t><w:tab/></w:r>
                <w:r><w:rPr><w:color w:val="FF0000"/></w:rPr><w:t>X</w:t></w:r></w:p>
                </w:tc><w:tc>%s</w:tc></w:tr></w:tbl>
                """;
        for (int stop : new int[]{480, 1960}) {
            var sample = docs.input(tabbed.formatted(stop, para("R")), "", "", Map.of());
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var raster = new PDFRenderer(file).renderImage(0, 3);
                int redPixels = 0;
                for (int y = 0; y < raster.getHeight(); y++) for (int x = 0; x < raster.getWidth(); x++) {
                    if ((raster.getRGB(x, y) & 0xffffff) == 0xff0000) redPixels++;
                }
                require(text(file, 1).contains("X") && (redPixels > 0) == (stop == 480),
                        "旧版表格应保留原文，但不允许超出本格的制表文字覆盖相邻列 " + stop + " " + redPixels);
            }
        }
        String edged = spacing.replace("<w:tc>", """
                <w:tc><w:tcPr><w:tcBorders>
                <w:left w:val="single" w:sz="8"/><w:right w:val="single" w:sz="8"/>
                </w:tcBorders></w:tcPr>""");
        String touching = edged.replace("w:w=\"120\"", "w:w=\"0\"");
        var zero = DocxDocument.open(docs.modern(touching));
        try (var file = docs.pdf(zero)) {
            var x = positions(file);
            require(Math.abs(x.get("M") - 14) < .1 && Math.abs(x.get("N") - 94) < .1,
                    "零间距不应丢失左右边线或在表格起点重复计入半条边线");
        }
        String indented = touching.replace("<w:tblPr>", "<w:tblPr><w:tblInd w:type=\"dxa\" w:w=\"144\"/>");
        try (var file = docs.pdf(DocxDocument.open(docs.input(indented, "", "", Map.of())))) {
            require(Math.abs(positions(file).get("M") - 18.7f) < .1, "旧版独立边框的显式缩进按首格文字对齐");
        }
        String nilRows = touching.replace("<w:tr>", "<w:tr><w:trPr><w:tblCellSpacing w:type=\"nil\"/></w:trPr>");
        var collapsed = DocxDocument.open(docs.input(nilRows, "", "", Map.of()));
        try (var file = docs.pdf(collapsed)) {
            require(Math.abs(positions(file).get("M") - 13) < .1,
                    "全部行取消间距后应共用边线，表格左沿保持原位");
        }
        try (var file = docs.pdf(spaced)) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("M") - 25) < .1 && Math.abs(x.get("N") - 99) < .1
                    && Math.abs(y.get("O") - y.get("M") - 24) < .1 && Math.abs(y.get("Q") - y.get("O") - 24) < .1,
                    "独立单元格内外间距错误");
        }
        String auto = spacing.replace("<w:tblLayout w:type=\"fixed\"/>", "<w:tblW w:type=\"auto\" w:w=\"0\"/>")
                .replace("<w:tc>", """
                        <w:tc><w:tcPr><w:tcW w:type="auto" w:w="0"/><w:tcBorders>
                         <w:left w:val="single" w:sz="8"/><w:right w:val="single" w:sz="8"/>
                        </w:tcBorders></w:tcPr>""")
                .replace(">M<", ">MMMM<");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(auto)))) {
            var x = positions(file);
            var y = positions(file, true);
            // positions 取末个 M。后一个字的起点须越过余下字宽、两边内边距与边框以及 12 磅间距。
            require(x.get("N") - x.get("M") > 20 && y.get("M").equals(y.get("N"))
                            && y.get("O").equals(y.get("P")) && Math.abs(y.get("O") - y.get("M") - 24) < .1,
                    "自动列宽应为单元格的独立边框与间距留出空间，避免同一行文字被折断");
        }
        String override = "<w:tr><w:trPr><w:tblCellSpacing w:type=\"dxa\" w:w=\"0\"/></w:trPr>";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(spacing.replaceFirst("<w:tr>", override))))) {
            require(Math.abs(positions(file).get("M") - 13) < .1, "本行显式指定零间距应覆盖表格默认间距");
        }
        String t = """
                <w:tbl><w:tblPr><w:tblInd w:type="%s" w:w="400"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1600"/></w:tblGrid><w:tr><w:tc>%s</w:tc></w:tr>
                </w:tbl>
                """.replace("</w:tblPr>", TABLE_PADDING + "</w:tblPr>");
        // 用空段隔开，确保这些表格独立计算边距、对齐和百分比。
        String body = String.join("<w:p/>", t.formatted("pct", para("A")), t.formatted("nil", para("B")),
                t.formatted("auto", para("C")), t.formatted("dxa", para("D")));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
            var x = positions(file);
            require(Math.abs(x.get("A") - 17.4f) < .1 && x.get("A").equals(x.get("B"))
                    && x.get("B").equals(x.get("C")) && Math.abs(x.get("D") - x.get("A") - 20) < .1,
                    "表格绝对缩进未按单位解析");
        }
        // 生成器常把整数缇保存成带小数尾数的字符串。只对明确的 dxa 缩进兼容这种写法。
        String format = t.replace("w:w=\"400\"", "w:w=\"%s\"");
        String decimal = String.join("<w:p/>", format.formatted("dxa", "0", para("A")),
                format.formatted("dxa", "472.0", para("B")), format.formatted("dxa", "923.9999999999999", para("C")),
                format.formatted("dxa", "-140.7", para("D")));
        for (boolean inner : List.of(false, true)) {
            String sample = inner ? one.formatted("", decimal + "<w:p/>").replace("1800", "3840") : decimal;
            try (var file = docs.pdf(DocxDocument.open(docs.modern(sample)))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - 23.6f) < .01f
                                && Math.abs(x.get("C") - x.get("A") - 46.15f) < .01f
                                && Math.abs(x.get("D") - x.get("A") + (inner ? 0 : 7)) < .01f,
                        "表格绝对缩进小数处理错误 " + inner + x);
            }
        }
        String invalid = String.join("<w:p/>", format.formatted("pct", "400.0", para("A")),
                format.formatted("dxa", "310.9x", para("B")), format.formatted("dxa", "2147483648.0", para("C")),
                format.formatted("dxa", "12.5pt", para("D")));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(invalid)))) {
            var x = positions(file);
            require(x.get("A").equals(x.get("B")) && x.get("B").equals(x.get("C"))
                            && Math.abs(x.get("D") - x.get("A") - 12.5f) < .01f,
                    "表格缩进未保留单位、非法数或整数溢出的原有语义 " + x);
        }
        String aligned = t.replace("<w:tblInd w:type=\"%s\" w:w=\"400\"/>", "<w:jc w:val=\"%s\"/>");
        String cases = String.join("<w:p/>", aligned.formatted("center", para("A")), aligned.formatted("right", para("B")),
                aligned.replace("<w:tblPr>", "<w:tblPr><w:tblW w:w=\"2500\" w:type=\"pct\"/>")
                        .formatted("center", para("C")));
        for (boolean legacy : new boolean[]{false, true}) {
            var path = legacy ? docs.input(cases, "", "", Map.of()) : docs.modern(cases);
            try (var file = docs.pdf(DocxDocument.open(path))) {
                var x = positions(file);
                require(Math.abs(x.get("A") - 85.4f) < .1 && Math.abs(x.get("B") - (legacy ? 158.8f : 153.4f)) < .1
                        && Math.abs(x.get("C") - (legacy ? 68.7f : 71.4f)) < .1,
                        "表格居中、右对齐或百分比基准错误 " + x);
            }
        }
        try (var file = docs.pdf(DocxDocument.open(docs.modern(body.replace("<w:p/>", ""))))) {
            var x = positions(file);
            require(Math.abs(x.get("A") - 17.4f) < .1 && x.get("A").equals(x.get("B"))
                    && x.get("B").equals(x.get("C")) && Math.abs(x.get("D") - x.get("A") - 40) < .1,
                    "未指定宽度的相邻表格应按原列网格划分缩进");
        }
        String perRow = aligned.formatted("left", para("A"))
                .replace("<w:tr>", """
                        <w:tr><w:tblPrEx><w:jc w:val="right"/></w:tblPrEx>
                        <w:trPr><w:jc w:val="center"/></w:trPr>""")
                .replace("</w:tbl>", """
                        <w:tr><w:tblPrEx><w:jc w:val="right"/></w:tblPrEx><w:tc>%s</w:tc></w:tr></w:tbl>
                        """.formatted(para("B")));
        for (boolean legacy : new boolean[]{false, true}) {
            var doc = DocxDocument.open(legacy ? docs.input(perRow, "", "", Map.of()) : docs.modern(perRow));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                require(Math.abs(x.get("A") - 85.4f) < .1 && Math.abs(x.get("B") - (legacy ? 158.8f : 85.4f)) < .1,
                        "行对齐优先于表格例外，现代兼容模式整表取首行 " + x);
            }
        }
        String adjacent = cases.replace("<w:p/>", "");
        for (boolean legacy : new boolean[]{false, true}) {
            var doc = DocxDocument.open(legacy ? docs.input(adjacent, "", "", Map.of()) : docs.modern(adjacent));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                require(Math.abs(x.get("A") - 85.4f) < .1 && Math.abs(x.get("C") - 85.4f) < .1
                                && Math.abs(x.get("B") - (legacy ? 158.8f : 85.4f)) < .1,
                        "直接相邻的表格未共用首表宽度，或旧版单行对齐丢失 " + x);
            }
        }
        String row = """
                <w:tr><w:tc><w:tcPr>
                  <w:tcBorders><w:bottom w:val="single" w:sz="12"/></w:tcBorders>
                  <w:tcMar><w:top w:w="%d" w:type="dxa"/></w:tcMar>
                </w:tcPr>%s</w:tc></w:tr>
                """;
        String rows = row.formatted(0, para("A")) + row.formatted(0, para("B"))
                + row.formatted(10, para("C")) + row.formatted(55, para("D"));
        try (var file = docs.pdf(DocxDocument.open(docs.modern("<w:tbl><w:tblGrid><w:gridCol w:w=\"1600\"/></w:tblGrid>"
                + rows + "</w:tbl>")))) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 13.5f) < .1
                    && Math.abs(y.get("C") - y.get("B") - 13.5f) < .1
                    && Math.abs(y.get("D") - y.get("C") - 14.75f) < .1,
                    "单侧横线和下一行上内边距应共用空间");
        }
        String cellInset = """
                <w:tc><w:tcPr><w:tcBorders><w:top w:val="single" w:sz="%1$d"/>
                  <w:bottom w:val="single" w:sz="%1$d"/></w:tcBorders>
                  <w:tcMar><w:top w:w="%2$d" w:type="dxa"/><w:bottom w:w="%2$d" w:type="dxa"/></w:tcMar>
                </w:tcPr>%3$s</w:tc>
                """;
        String unequal = """
                <w:tbl><w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="1600"/></w:tblGrid>
                  <w:tr>%s%s</w:tr><w:tr>%s%s</w:tr>
                </w:tbl>
                """.formatted(cellInset.formatted(4, 180, para("A")), cellInset.formatted(12, 100, para("B")),
                        cellInset.formatted(4, 180, para("C")), cellInset.formatted(12, 100, para("D")));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(unequal)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("A") - y.get("B")) < .1 && Math.abs(y.get("D") - y.get("A") - 29.5f) < .1,
                    "应逐格合计内边距和边框后再对齐整行 " + y);
        }
        String mixedPadding = """
                <w:tbl><w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="1600"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:vMerge w:val="restart"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcMar><w:top w:w="100" w:type="dxa"/></w:tcMar></w:tcPr>%s</w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:vMerge/><w:tcMar><w:bottom w:w="80" w:type="dxa"/></w:tcMar>
                    </w:tcPr><w:p/></w:tc><w:tc>%s</w:tc></w:tr>
                  <w:tr><w:tc>%s</w:tc><w:tc>%s</w:tc></w:tr>
                </w:tbl>
                """.formatted(para("A"), para("B"), para("C"), para("D"), para("E"));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(mixedPadding)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("A") - y.get("B")) < .1
                            && Math.abs(y.get("D") - y.get("C") - 16) < .1,
                    "同一行应共用上下内边距，合并格取起行上边距和末行下边距 " + y);
        }
    }

    private void cellDirection() throws IOException {
        // 单元格换轴后，两条强制段界增加两个行框的宽度。固定网格和明示格宽不跟随内容撑开。
        String grid = """
                <w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/>%s</w:tblPr>
                <w:tblGrid><w:gridCol w:w="600"/><w:gridCol w:w="800"/></w:tblGrid>
                <w:tr><w:trPr><w:trHeight w:val="1200"/></w:trPr>
                  <w:tc><w:tcPr><w:tcW w:w="%d" w:type="%s"/><w:textDirection w:val="btLr"/></w:tcPr>
                    %s</w:tc><w:tc><w:tcPr><w:tcW w:w="800" w:type="dxa"/></w:tcPr>
                    <w:p><w:r><w:t>R</w:t></w:r></w:p></w:tc>
                </w:tr></w:tbl>
                """;
        for (String mode : List.of("auto", "fixed", "declared")) {
            float first = 0;
            for (int count : List.of(1, 3)) {
                boolean automatic = mode.equals("auto");
                var source = grid.formatted(mode.equals("fixed") ? "<w:tblLayout w:type=\"fixed\"/>" : "",
                        automatic ? 0 : 600, automatic ? "auto" : "dxa", para("I").repeat(count));
                var document = DocxDocument.open(docs.modern(source));
                try (var file = docs.pdf(document)) {
                    float start = positions(file).get("R");
                    if (count == 1) first = start;
                    else require(Math.abs(start - first - (automatic ? 24 : 0)) < .25f,
                            "竖排单元格的段界与指定宽度处理有误 " + mode + " " + first + " " + start);
                }
            }
        }
        String body = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1000"/><w:gridCol w:w="1000"/></w:tblGrid>
                <w:tr><w:trPr><w:trHeight w:val="1440" w:hRule="exact"/></w:trPr>
                  <w:tc><w:tcPr><w:textDirection w:val="tbRlV"/><w:vAlign w:val="center"/></w:tcPr>
                    <w:p><w:hyperlink w:anchor="here"><w:r><w:t>ABCD</w:t></w:r></w:hyperlink></w:p></w:tc>
                  <w:tc><w:tcPr><w:textDirection w:val="btLr"/></w:tcPr>
                    <w:p><w:bookmarkStart w:id="1" w:name="here"/><w:r><w:t>EF</w:t></w:r></w:p></w:tc>
                </w:tr></w:tbl>
                """;
        var doc = DocxDocument.open(docs.modern(body + para("Z")));
        try (var file = docs.pdf(doc)) {
            var page = file.getPage(0);
            var link = (PDAnnotationLink) Lists.first(page.getAnnotations());
            var bounds = link.getRectangle();
            var target = (org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination)
                    link.getDestination();
            require(bounds.getHeight() > bounds.getWidth() && bounds.getLowerLeftX() > 20
                    && bounds.getUpperRightX() < 62 && Math.abs(bounds.getUpperRightY() - 108) < .2
                    && target.getLeft() >= 62 && target.getLeft() < 112 && target.getTop() == 36,
                    "旋转单元格的链接点击区域或目标书签未变换到页面坐标");
            require(Math.abs(positions(file, true).get("Z") - 93.6f) < .1, "竖排列字错误地撑高固定行高");
        }
    }

    private void tableGeometry() throws IOException {
        String frame = """
                <w:tbl><w:tblPr><w:tblStyle w:val="TableGrid"/>%s</w:tblPr>
                  <w:tblGrid><w:gridCol w:w="2600"/></w:tblGrid>%s
                </w:tbl>
                """;
        String marked = row("", "<w:tcPr><w:hideMark/></w:tcPr><w:p/>");
        String table = frame.formatted("", marked + marked + row("", para("B")));
        var doc = DocxDocument.open(docs.modern(table));
        try (var file = docs.pdf(doc); var reference = docs.pdf(DocxDocument.open(docs.modern(para("A") + para("B"))))) {
            require(Math.abs(positions(file, true).get("B") - positions(reference, true).get("B")) < .1,
                    "正文起始表格只保留首格的空段标记高度");
        }

        String merged = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/>
                  <w:tblBorders><w:insideV w:val="single" w:sz="4"/></w:tblBorders></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1000"/><w:gridCol w:w="1"/><w:gridCol w:w="1000"/>
                    <w:gridCol w:w="1"/><w:gridCol w:w="1000"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:gridSpan w:val="2"/><w:vMerge w:val="restart"/><w:vAlign w:val="center"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:vMerge w:val="restart"/><w:vAlign w:val="center"/></w:tcPr>%s</w:tc></w:tr>
                  <w:tr><w:tc>%s</w:tc>
                    <w:tc><w:tcPr><w:gridSpan w:val="2"/><w:vMerge/></w:tcPr><w:p><w:r><w:rPr/></w:r></w:p></w:tc>
                    <w:tc><w:tcPr><w:gridSpan w:val="2"/><w:vMerge/></w:tcPr><w:p/></w:tc></w:tr>
                </w:tbl>
                """.formatted(para("A"), para("B"), para("C"), para("D"));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(merged)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 6) < .1 && y.get("C").equals(y.get("B")),
                    "多格续行整体偏移一个 twip 时应在合并区内居中 " + y);
        }

        String mixed = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="3600"/><w:tblCellMar>
                  <w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="600"/><w:gridCol w:w="3000"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="600"/></w:tcPr>%s</w:tc><w:tc>%s</w:tc></w:tr>
                </w:tbl>
                """.formatted(para("A"), para("B" + " word".repeat(14)));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(mixed)))) {
            var x = positions(file);
            require(Math.abs(x.get("B") - x.get("A") - 30) < .1, "自动列需换行时不能随意缩小指定宽度列 " + x);
        }
        String slash = """
                <w:tbl><w:tblGrid><w:gridCol w:w="720"/><w:gridCol w:w="700"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="720"/></w:tcPr>%s</w:tc>
                    <w:tc>%s</w:tc></w:tr>
                </w:tbl>
                """.formatted(para("…………/100%"), para("Z"));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(slash)))) {
            var y = positions(file, true);
            require(y.get("%").equals(y.get("…")) && positions(file).get("Z") > 56,
                    "自动列宽应给带省略号的评分项留出整词宽度 " + y);
        }

        // 上排跨第一、二列，下排跨第二、三列。第二列没有独立格，压缩时仍有边距。
        // 较长的首词使列宽取整后少一个 twip。Word 补足表宽时移动共界，第二个词多占一行。
        if (docs.hasFont("calibri.ttf")) {
            String staggered = """
                    <w:tbl><w:tblPr><w:tblW w:type="auto" w:w="0"/><w:tblBorders>
                      <w:left w:val="single" w:sz="4"/><w:right w:val="single" w:sz="4"/>
                      <w:insideV w:val="single" w:sz="4"/></w:tblBorders>
                      <w:tblCellMar><w:left w:w="58"/><w:right w:w="58"/></w:tblCellMar></w:tblPr>
                      <w:tblGrid><w:gridCol w:w="680"/><w:gridCol w:w="%d"/><w:gridCol w:w="593"/>
                        <w:gridCol w:w="680"/><w:gridCol w:w="640"/></w:tblGrid>
                      <w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr>%s</w:tc>
                        <w:tc>%s</w:tc><w:tc>%s</w:tc><w:tc>%s</w:tc></w:tr>
                      <w:tr><w:tc><w:p/></w:tc><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p/></w:tc>
                        <w:tc><w:p/></w:tc><w:tc><w:p/></w:tc></w:tr></w:tbl>
                    """;
            String styles = STYLES.replace("w:sz w:val=\"18\"", "w:sz w:val=\"14\"");
            String left = "ww12345678912", right = para("yy123456789");
            float normal = 0;
            for (int gap : new int[]{1, 47, 116}) {
                String body = staggered.formatted(gap, para(left + "3"), right, para(left), right) + para("Z");
                var path = docs.input(body, "", rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                        PAGE.replace("4800", "3120"), styles);
                try (var file = docs.pdf(DocxDocument.open(path))) {
                    float y = positions(file, true).get("Z");
                    if (gap == 1) normal = y;
                    else require(Math.abs(y - normal - 12) < .1, "错开合并的窄列应保留边距并参与折行 " + gap + " " + y);
                }
            }
        }

        // 首列的 auto 格有另一行明确给出的列宽。其余各行错开的合并边界也都与网格一致。
        String savedGrid = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="3600"/><w:tblCellMar>
                  <w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="600"/><w:gridCol w:w="800"/>
                    <w:gridCol w:w="1000"/><w:gridCol w:w="1200"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="600"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:gridSpan w:val="3"/><w:tcW w:type="dxa" w:w="3000"/></w:tcPr><w:p/></w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="auto" w:w="0"/></w:tcPr><w:p/></w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="800"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:gridSpan w:val="2"/><w:tcW w:type="dxa" w:w="2200"/></w:tcPr>%s</w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="auto" w:w="0"/></w:tcPr><w:p/></w:tc>
                    <w:tc><w:tcPr><w:gridSpan w:val="2"/><w:tcW w:type="dxa" w:w="1800"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1200"/></w:tcPr>%s</w:tc></w:tr>
                </w:tbl>
                """.formatted(para("A"), para("B"), para("C"), para("D"), para("E"));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(savedGrid)))) {
            var x = positions(file);
            require(Math.abs(x.get("B") - x.get("A") - 30) < .1f && x.get("B").equals(x.get("D"))
                            && Math.abs(x.get("C") - x.get("B") - 40) < .1f && Math.abs(x.get("E") - x.get("C") - 50) < .1f,
                    "错开的合并格应保留已有列界及可填写的空白 " + x);
        }
        try (var file = docs.pdf(DocxDocument.open(docs.modern(savedGrid.replace(">B<", ">BWWWWWWZ<"))))) {
            var x = positions(file);
            var y = positions(file, true);
            require(x.get("C") - x.get("B") > 50 && y.get("B").equals(y.get("Z")),
                    "网格不足以容纳普通格的长词时仍须按文字调整 " + x);
        }
        String crossing = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="3600"/><w:tblCellMar>
                  <w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="800"/><w:gridCol w:w="400"/><w:gridCol w:w="400"/>
                    <w:gridCol w:w="800"/><w:gridCol w:w="1200"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:gridSpan w:val="3"/></w:tcPr>%s</w:tc></w:tr>
                  <w:tr><w:tc>%s</w:tc><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr>%s</w:tc>
                    <w:tc>%s</w:tc><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1200"/></w:tcPr>%s</w:tc></w:tr>
                </w:tbl>
                """.formatted(para("A"), para("B"), para("P abc def ghijkl"), para("M medium words"),
                        para("Q abc def ghijkl"), para("Z"));
        String uninterrupted = crossing.replaceFirst("(?s)<w:tr>.*?</w:tr>", "");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(crossing)));
             var plain = docs.pdf(DocxDocument.open(docs.modern(uninterrupted)))) {
            var x = positions(file);
            var y = positions(plain);
            require(x.get("Q") - x.get("M") < y.get("Q") - y.get("M") - 1 && x.get("Z").equals(y.get("Z")),
                    "错开合并的自动列不应重复分配词宽下限或挤占指定宽度列 " + x + " / " + y);
        }

        // 9pt Calibri 的 W 和两侧 108 twip 边距合计接近 18.8pt。邻格可以压缩，但不能压住 W。
        String compact = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4000"/><w:tblCellMar>
                  <w:left w:type="dxa" w:w="108"/><w:right w:type="dxa" w:w="108"/></w:tblCellMar></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1000"/><w:gridCol w:w="1000"/><w:gridCol w:w="1000"/>
                    <w:gridCol w:w="1000"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="400"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr>%s</w:tc><w:tc>%s</w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p/></w:tc>
                    <w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p/></w:tc></w:tr>
                </w:tbl>
                """.formatted(para("A"), para("W"), para("Q" + " i".repeat(100)));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(compact)))) {
            var x = positions(file);
            require(Math.abs(x.get("W") - x.get("A") - 20) < .1 && x.get("Q") - x.get("W") >= 18.7,
                    "相邻自动列的长段落不应挤占合并格的 W 和两侧边距 " + x);
        }
        for (var word : List.of("WZ", "WMMMMMMZ")) {
            String split = compact.replace(">W<", ">" + word + "<");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(split)))) {
                var y = positions(file, true);
                require(y.get("Z") > y.get("W"), "保护合并格中的单个字形时仍应允许词内折行 " + y);
            }
        }
    }
}

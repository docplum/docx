package org.docplum.docx.checks.table;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;

/** 底纹、条件边框、样式和单元格边线绘制。 */
public record TableFormatChecks(DocxFixtures docs) {
    public void run() throws IOException {
        tableShading();
        conditionalBorders();
        tableLook();
        cellRules();
    }

    private void tableLook() throws IOException {
        String styled = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
                  <w:pPr><w:jc w:val="left"/></w:pPr><w:rPr><w:sz w:val="24"/></w:rPr>
                </w:style>
                <w:style w:type="table" w:styleId="Grid">
                  <w:pPr><w:jc w:val="right"/></w:pPr><w:rPr><w:sz w:val="16"/></w:rPr>
                </w:style>
                <w:style><w:name w:val="By Name"/><w:basedOn w:val="Normal"/>
                  <w:pPr><w:jc w:val="left"/></w:pPr><w:rPr><w:sz w:val="26"/></w:rPr>
                </w:style>
                </w:styles>""");
        String content = """
                <w:tbl><w:tblPr><w:tblStyle w:val="Grid"/><w:tblW w:w="2200" w:type="dxa"/>
                  <w:tblLayout w:type="fixed"/></w:tblPr><w:tblGrid><w:gridCol w:w="2200"/></w:tblGrid>
                <w:tr><w:tc><w:p><w:r><w:t>A</w:t></w:r></w:p>
                  <w:p><w:pPr><w:pStyle w:val="By Name"/></w:pPr><w:r><w:t>B</w:t></w:r></w:p>
                  <w:p><w:r><w:rPr><w:sz w:val="22"/></w:rPr><w:t>C</w:t></w:r></w:p>
                </w:tc></w:tr></w:tbl>
                """;
        // 旧版的表样式 10 磅让位于正文 12 磅，左右相邻的半磅仍按表样式，直接字号和对齐独立生效。
        record Override(int mode, String flag, String size, String tableSize, boolean right, float result) {}
        for (var row : List.of(new Override(14, "", "24", "16", true, 8),
                new Override(14, "", "24.0", "16", true, 8), new Override(14, "", "24", "8pt", true, 8),
                new Override(14, "", "12pt", "19.0", true, 9.5f), new Override(15, "0", "24", "10pt", true, 12),
                new Override(14, "", "22", "16", true, 11),
                new Override(15, "", "24", "16", false, 12), new Override(15, "0", "24", "16", true, 8),
                new Override(14, "1", "24", "16", false, 12), new Override(12, "", "24", "20", true, 12),
                new Override(14, "", "24", "19", true, 9.5f), new Override(14, "", "24", "20", true, 12),
                new Override(14, "", "24", "21", true, 10.5f), new Override(15, "0", "24", "20", true, 12))) {
            String setting = row.flag().isEmpty() ? "" : """
                    <w:compatSetting w:name="overrideTableStyleFontSizeAndJustification"
                        w:uri="http://schemas.microsoft.com/office/word" w:val="%s"/>""".formatted(row.flag());
            String settings = new String(MODERN, UTF_8).replace("15", Integer.toString(row.mode()))
                    .replace("</w:compat>", setting + "</w:compat>");
            var doc = DocxDocument.open(docs.input(content, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE,
                    styled.replace("24\"", row.size() + "\"").replace("16\"", row.tableSize() + "\"")));
            try (var file = docs.pdf(doc)) {
                var sizes = fontSizes(file);
                var x = positions(file);
                require(sizes.get("A") == row.result() && sizes.get("B") == 13 && sizes.get("C") == 11
                        && (x.get("A") > x.get("B") + 40) == row.right(),
                        "表格与默认段落样式优先级错误 " + row + sizes + x);
            }
        }
        String styles = STYLES.replace("</w:styles>", """
                <w:style w:type="table" w:styleId="BaseTable"><w:tblPr>
                  <w:tblLook w:val="0600"/><w:tblStyleRowBandSize w:val="1"/>
                </w:tblPr>
                  <w:tblStylePr w:type="firstRow"><w:tcPr><w:shd w:fill="145B82"/></w:tcPr></w:tblStylePr>
                  <w:tblStylePr w:type="firstCol"><w:tcPr><w:shd w:fill="611290"/></w:tcPr></w:tblStylePr>
                  <w:tblStylePr w:type="band1Horz"><w:tcPr><w:shd w:fill="709126"/></w:tcPr></w:tblStylePr>
                </w:style>
                <w:style w:type="table" w:styleId="DerivedTable"><w:basedOn w:val="BaseTable"/></w:style>
                </w:styles>""");
        String grid = """
                <w:tbl><w:tblPr><w:tblStyle w:val="DerivedTable"/>%s</w:tblPr>
                <w:tblGrid><w:gridCol w:w="1000"/><w:gridCol w:w="1000"/></w:tblGrid>
                <w:tr><w:tc><w:p/></w:tc><w:tc><w:p/></w:tc></w:tr>
                <w:tr><w:tc><w:p/></w:tc><w:tc><w:p/></w:tc></w:tr></w:tbl>
                """;
        record Sample(String look, int first, int next) {}
        for (var sample : List.of(new Sample("", 0x145b82, 0x709126),
                new Sample("<w:tblLook/>", 0x145b82, 0x709126),
                new Sample("<w:tblLook w:val=\"0000\"/>", 0x709126, 0xffffff),
                new Sample("<w:tblLook w:val=\"0600\"/>", 0xffffff, 0xffffff),
                new Sample("<w:tblLook w:val=\"0000\" w:firstRow=\"0\"/>", 0x611290, 0xffffff))) {
            var doc = DocxDocument.open(docs.input(grid.formatted(sample.look()), "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, styles));
            try (var file = docs.pdf(doc)) {
                var image = new PDFRenderer(file).renderImage(0, 2);
                require((image.getRGB(60, 32) & 0xffffff) == sample.first()
                        && (image.getRGB(160, 60) & 0xffffff) == sample.next(),
                        "表格外观缺省、显式零、分项或条带继承错误 " + sample);
            }
        }
    }

    private void conditionalBorders() throws IOException {
        String styles = STYLES.replace("</w:styles>", """
                <w:style w:type="table" w:styleId="Form">
                  <w:tblStylePr w:type="firstCol"><w:rPr><w:b/></w:rPr></w:tblStylePr>
                  <w:tblStylePr w:type="lastCol"><w:tcPr><w:tcBorders><w:left w:val="nil"/>
                  </w:tcBorders></w:tcPr></w:tblStylePr>
                  <w:tblStylePr w:type="firstRow"><w:tcPr><w:tcBorders>
                    <w:bottom w:val="double" w:sz="4" w:color="CBEDFD"/>
                    <w:insideV w:val="single" w:sz="8" w:color="0077DD"/>
                  </w:tcBorders></w:tcPr></w:tblStylePr>
                </w:style></w:styles>
                """);
        String form = """
                <w:tbl><w:tblPr><w:tblStyle w:val="Form"/><w:tblBorders>
                   <w:left w:val="single" w:sz="8" w:color="1E46A0"/>
                   <w:right w:val="single" w:sz="8" w:color="1E46A0"/>
                   <w:insideH w:val="single" w:sz="8" w:color="1E46A0"/>
                 </w:tblBorders><w:tblLook w:val="01E0"/></w:tblPr>
                 <w:tblGrid><w:gridCol w:w="1600"/></w:tblGrid>
                 <w:tr><w:trPr><w:trHeight w:val="400"/></w:trPr><w:tc><w:tcPr><w:tcBorders>
                   <w:bottom w:val="none" w:sz="0" w:color="auto"/><w:right w:val="none"/>
                 </w:tcBorders></w:tcPr><w:p/></w:tc></w:tr>
                 <w:tr><w:trPr><w:trHeight w:val="400"/></w:trPr><w:tc><w:tcPr><w:tcBorders>
                   <w:top w:val="none"/><w:right w:val="nil"/>
                 </w:tcBorders></w:tcPr><w:p/></w:tc></w:tr>
                </w:tbl>
                """;
        var doc = DocxDocument.open(docs.input(form, "", rel("conf", "settings", "settings.xml"),
                Map.of("word/settings.xml", MODERN), PAGE, styles));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            require((image.getRGB(48, 80) & 0xffffff) == 0x1e46a0
                    && (image.getRGB(48, 165) & 0xffffff) == 0x1e46a0,
                    "单列表 PDF 左边框断开");
        }

        String spaced = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/><w:tblBorders>
                <w:top w:val="none" w:space="3"/><w:insideH w:val="none" w:space="3"/>
                <w:bottom w:val="nil" w:space="3"/><w:left w:val="none" w:space="4"/>
                </w:tblBorders></w:tblPr><w:tblGrid><w:gridCol w:w="1800"/></w:tblGrid>
                <w:tr><w:tc>%s</w:tc></w:tr><w:tr><w:tc>%s</w:tc></w:tr></w:tbl>
                """.formatted(para("A"), para("B")) + para("C");
        var plain = DocxDocument.open(docs.modern(spaced));
        try (var file = docs.pdf(plain)) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("A") - 16) < .1 && Math.abs(y.get("B") - y.get("A") - 15) < .1
                    && Math.abs(y.get("C") - y.get("B") - 12) < .1,
                    "单元格边框 none 保留间距，nil 清除间距 " + x + y);
        }

        String bands = STYLES.replace("</w:styles>", """
                <w:style w:type="table" w:styleId="Bands">
                  <w:tblStylePr w:type="band1Horz"><w:tcPr><w:shd w:val="clear" w:fill="4081C0"/></w:tcPr></w:tblStylePr>
                  <w:tblStylePr w:type="band1Vert"><w:tcPr><w:shd w:val="clear" w:fill="A03433"/></w:tcPr></w:tblStylePr>
                </w:style></w:styles>
                """);
        String table = """
                <w:tbl><w:tblPr><w:tblStyle w:val="Bands"/>%s<w:tblLook w:val="0000"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1000"/><w:gridCol w:w="1000"/></w:tblGrid>
                <w:tr><w:tc><w:p/></w:tc><w:tc><w:p/></w:tc></w:tr></w:tbl>
                """;
        String rowSize = "<w:tblStyleRowBandSize w:val=\"1\"/>";
        String colSize = "<w:tblStyleColBandSize w:val=\"1\"/>";
        for (String size : List.of("", rowSize, colSize, rowSize + colSize, rowSize.replace('1', '0'))) {
            var styled = DocxDocument.open(docs.input(table.formatted(size), "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, bands));
            int row = size.contains(rowSize) ? 0x4081c0 : 0xffffff;
            int column = size.contains(colSize) ? 0xa03433 : row;
            try (var file = docs.pdf(styled)) {
                var image = new PDFRenderer(file).renderImage(0, 2);
                require((image.getRGB(60, 32) & 0xffffff) == column && (image.getRGB(160, 32) & 0xffffff) == row,
                        "条带宽度未指定或为 0 时关闭，行列交叉取列底色 " + size);
            }
        }
        String bandLook = table.replace("w:val=\"0000\"", "w:noHBand=\"0\" w:noVBand=\"0\"");
        String withCorner = bands.replace("<w:tblStylePr w:type=\"band1Horz\">", """
                <w:tblStylePr w:type="nwCell"><w:tcPr><w:shd w:fill="145B82"/></w:tcPr></w:tblStylePr>
                <w:tblStylePr w:type="band1Horz">""");
        for (String style : List.of(bands, withCorner)) {
            var bandDoc = DocxDocument.open(docs.input(bandLook.formatted(rowSize + colSize), "",
                    rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN), PAGE, style));
            try (var file = docs.pdf(bandDoc)) {
                var image = new PDFRenderer(file).renderImage(0, 2);
                require((image.getRGB(60, 32) & 0xffffff) == (style.equals(bands) ? 0xa03433 : 0x145b82)
                        && (image.getRGB(160, 32) & 0xffffff) == (style.equals(bands) ? 0x4081c0 : 0xa03433),
                        "未定义首行、首列样式时，只有启用的角格样式才为条带预留位置");
            }
        }
    }

    private void tableShading() throws IOException {
        // 单格中的长段落跨页。段落底线及其 5 磅间距在末页绘制，首页格框应止于第 12 行。
        String sheet = """
                <w:pgSz w:w="7040" w:h="5680"/>
                <w:pgMar w:top="720" w:bottom="720" w:left="720" w:right="720"/>
                """;
        String across = """
                <w:p><w:pPr><w:spacing w:line="360" w:lineRule="exact" w:after="0"/></w:pPr><w:r><w:t>S</w:t></w:r></w:p>
                <w:tbl><w:tblPr><w:tblBorders>
                  <w:top w:val="single" w:sz="8" w:color="225588"/><w:bottom w:val="single" w:sz="8" w:color="225588"/>
                </w:tblBorders><w:tblLayout w:type="fixed"/></w:tblPr><w:tblGrid><w:gridCol w:w="5400"/></w:tblGrid>
                <w:tr><w:tc><w:p><w:pPr><w:widowControl w:val="0"/>
                  <w:pBdr><w:bottom w:val="single" w:sz="24" w:space="5" w:color="A04020"/></w:pBdr>
                  <w:spacing w:before="0" w:after="0" w:line="300" w:lineRule="exact"/>
                </w:pPr><w:r>%s<w:t>Z</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                """.formatted("<w:t>X</w:t><w:br/>".repeat(19));
        try (var file = docs.pdf(DocxDocument.open(docs.input(across, "", "", Map.of(), sheet, STYLES)))) {
            var renderer = new PDFRenderer(file);
            require(file.getNumberOfPages() == 2 && (renderer.renderImage(0, 2).getRGB(200, 470) & 0xffffff) == 0x225588
                    && (renderer.renderImage(1, 2).getRGB(200, 326) & 0xffffff) == 0xa04020,
                    "表格拆页不应把尚未绘制的段落底框预留量加到首页边线位置");
        }

        String divider = """
                <w:p><w:pPr><w:pBdr><w:between w:val="single" w:sz="16" w:color="336699"/></w:pBdr>
                  <w:spacing w:before="%d" w:after="40"/></w:pPr><w:r><w:t>X</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(divider.formatted(0) + divider.formatted(160))))) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            require((page.getRGB(100, 54) & 0xffffff) == 0x336699 && (page.getRGB(100, 66) & 0xffffff) == 0xffffff,
                    "段间线应跟随上一段的段后距，下一段的段前距只补差额");
        }

        String shadowed = """
                <w:p><w:pPr><w:pBdr>
                  <w:top w:val="single" w:sz="24" w:color="336699" w:shadow="1"/>
                  <w:bottom w:val="single" w:sz="24" w:color="336699" w:shadow="1"/>
                  <w:right w:val="single" w:sz="24" w:color="336699" w:shadow="1"/>
                </w:pBdr></w:pPr><w:r><w:t>B</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("A") + shadowed + para("C"))))) {
            var pos = positions(file, true);
            require(Math.abs(pos.get("B") - pos.get("A") - 18) < .05 && Math.abs(pos.get("C") - pos.get("B") - 18) < .05,
                    "阴影横框应各多占一条线宽 " + pos);
            var page = new PDFRenderer(file).renderImage(0, 2);
            require((page.getRGB(100, 50) & 0xffffff) == 0xffffff && (page.getRGB(100, 56) & 0xffffff) == 0x336699
                    && (page.getRGB(100, 92) & 0xffffff) == 0 && (page.getRGB(464, 66) & 0xffffff) == 0,
                    "上框阴影留空，下框和右框应有实心投影");
        }

        String hanging = """
                <w:p><w:pPr><w:pBdr><w:top w:val="single" w:sz="16"/><w:bottom w:val="single" w:sz="16"/></w:pBdr>
                  <w:ind w:left="%d" w:hanging="%d"/></w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(hanging.formatted(142, 0, "A")
                + hanging.formatted(502, 360, "B") + hanging.formatted(503, 360, "C"))))) {
            var pos = positions(file, true);
            require(Math.abs(pos.get("B") - pos.get("A") - 12) < .05 && Math.abs(pos.get("C") - pos.get("B") - 16) < .05,
                    "相同悬挂边缘应连续，差一 twip 仍应分框 " + pos);
        }

        String framedBreak = """
                <w:p><w:pPr><w:pBdr><w:top w:val="single" w:sz="16" w:space="1" w:color="336699"/>
                  <w:bottom w:val="single" w:sz="16" w:space="1" w:color="336699"/></w:pBdr>
                  <w:spacing w:before="%d"/></w:pPr><w:r>%s<w:t>%s</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(framedBreak.formatted(0, "", "A")
                + framedBreak.formatted(120, "<w:br w:type=\"page\"/>", "B"))))) {
            var pos = positions(file, true);
            require(file.getNumberOfPages() == 2 && Math.abs(pos.get("B") - pos.get("A")) < .05,
                    "段首分页应断开前一个框，上边线随正文换页 " + pos);
            var renderer = new PDFRenderer(file);
            require((renderer.renderImage(0, 2).getRGB(100, 58) & 0xffffff) == 0x336699
                    && (renderer.renderImage(1, 2).getRGB(100, 26) & 0xffffff) == 0x336699,
                    "分页前一段的下框或后一段的上框丢失");
        }

        String blankBorder = """
                <w:p><w:pPr><w:pBdr><w:top w:val="%s" w:space="7"/><w:bottom w:val="%s" w:space="9"/>
                </w:pBdr></w:pPr><w:r><w:t>B</w:t></w:r></w:p>
                """;
        for (String kind : List.of("none", "nil")) {
            String group = para("A") + blankBorder.formatted(kind, kind) + para("C");
            for (String part : List.of(group, "<w:tbl><w:tblGrid><w:gridCol w:w=\"3600\"/></w:tblGrid>"
                    + "<w:tr><w:tc>" + group + "</w:tc></w:tr></w:tbl>")) {
                try (var file = docs.pdf(DocxDocument.open(docs.modern(part)))) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("B") - y.get("A") - (kind.equals("none") ? 19 : 12)) < .1
                                    && Math.abs(y.get("C") - y.get("B") - (kind.equals("none") ? 21 : 12)) < .1,
                            "空段框的上下留白 " + kind + " " + y);
                }
            }
        }
        String bottom = """
                <w:p><w:pPr><w:pBdr><w:bottom w:val="single" w:sz="16" w:color="336699"/></w:pBdr>
                </w:pPr><w:r>%s</w:r></w:p>
                """;
        byte[] splitMark = new String(MODERN, UTF_8).replace("\"15\"", "\"11\"")
                .replace("<w:compat>", "<w:compat><w:splitPgBreakAndParaMark/>").getBytes(UTF_8);
        for (boolean separate : List.of(false, true)) {
            String group = bottom.formatted("<w:t>A</w:t>") + bottom.formatted(separate ? "<w:br w:type=\"page\"/>" : "")
                    + bottom.formatted("<w:t>B</w:t>");
            try (var file = docs.pdf(DocxDocument.open(docs.input(group, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", splitMark))))) {
                var renderer = new PDFRenderer(file);
                var first = renderer.renderImage(0, 2);
                require(file.getNumberOfPages() == (separate ? 2 : 1)
                        && ((first.getRGB(100, 50) & 0xffffff) == 0x336699) == separate
                        && (renderer.renderImage(separate ? 1 : 0, 2).getRGB(100, separate ? 74 : 98) & 0xffffff) == 0x336699,
                        "独立分页符前应收尾，普通同框空段仍须合并，末段下框应保留");
            }
        }

        String body = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="3200"/><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="3200"/></w:tblGrid><w:tr><w:tc>
                <w:tcPr><w:shd w:val="solid" w:color="auto" w:fill="auto"/></w:tcPr>
                <w:p><w:r><w:t>Label</w:t></w:r>
                <w:r><w:rPr><w:color w:val="000000"/></w:rPr><w:t>Fixed</w:t></w:r></w:p>
                <w:p><w:pPr><w:shd w:val="pct12" w:color="auto" w:fill="auto"/></w:pPr>
                <w:r><w:t>Light</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                <w:p><w:r><w:rPr><w:shd w:val="pct25" w:color="FF0000" w:fill="00FF00"/></w:rPr>
                <w:t>Mixed</w:t></w:r></w:p>
                """;
        var doc = DocxDocument.open(docs.modern(body));
        try (var file = docs.pdf(doc)) {
            var p = new PDFRenderer(file).renderImage(0);
            require((p.getRGB(100, 17) & 0xffffff) == 0 && (p.getRGB(100, 29) & 0xffffff) == 0xdfdfdf,
                    "深色单元格或内部段落浅色底纹丢失");
        }

        String sideOnly = """
                <w:p><w:pPr><w:pBdr><w:left w:val="single" w:sz="24" w:space="4" w:color="BFA100"/></w:pBdr>
                <w:ind w:left="288"/><w:spacing w:before="200" w:after="100" w:line="340" w:lineRule="exact"/>
                </w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("Z") + sideOnly)))) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            for (int y : new int[]{23, 26, 38, 54, 58}) {
                boolean ink = (page.getRGB(42, y * 2) & 0xffffff) == 0xbfa100;
                require(ink == (y >= 24 && y < 56), "段落竖框应覆盖段前与段后并止于外沿 " + y);
            }
        }
        // 单侧有底色时外沿不再延伸到段前、段后，只有同框段落之间继续着色。
        String shadedSide = sideOnly.replace("</w:pBdr>",
                "</w:pBdr><w:shd w:val=\"clear\" w:fill=\"E3DFEE\"/>");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("Z") + shadedSide.repeat(2))))) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            for (int y : new int[]{27, 36, 54, 63, 77, 81}) {
                boolean inside = y >= 34 && y < 78;
                require((page.getRGB(42, y * 2) & 0xffffff) == (inside ? 0xbfa100 : 0xffffff)
                        && (page.getRGB(46, y * 2) & 0xffffff) == 0xffffff
                        && (page.getRGB(84, y * 2) & 0xffffff) == (inside ? 0xe3dfee : 0xffffff),
                        "段落左侧线与底纹应保留间距，首尾对齐段落内容 " + y);
            }
        }

        String callout = """
                <w:p><w:pPr><w:pBdr><w:top w:val="single" w:sz="8" w:space="3"/>
                  <w:bottom w:val="single" w:sz="8" w:space="3"/>
                  <w:left w:val="single" w:sz="8" w:space="3"/></w:pBdr>
                  <w:shd w:val="clear" w:fill="E3DFEE"/><w:ind w:left="720" w:hanging="360"/>
                  <w:spacing w:line="340" w:lineRule="exact" w:before="0" w:after="120"/></w:pPr>
                  <w:r><w:t>Example</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(callout.repeat(2))))) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            for (int y = 14; y < 58; y++)
                require((page.getRGB(57, y * 2) & 0xffffff) == 0xe3dfee,
                        "段落悬挂区、段间或边框内侧底纹断开 " + y);
            require((page.getRGB(48, 50) & 0xffffff) == 0xffffff
                    && (page.getRGB(76, 76) & 0xffffff) == 0xe3dfee
                    && (page.getRGB(80, 130) & 0xffffff) == 0xffffff, "段落底纹缺失或越界");
        }

        // 相同文字配两种反色底纹，换文字保留同一底纹，最后一格显式清除图案。
        String cell = """
                <w:tc><w:tcPr><w:shd w:val="%s" w:color="%s" w:fill="%s"/></w:tcPr>
                <w:p><w:r><w:t>%s</w:t></w:r></w:p></w:tc>
                """;
        String grid = "<w:tbl><w:tblPr><w:tblLayout w:type=\"fixed\"/></w:tblPr><w:tblGrid>"
                + "<w:gridCol w:w=\"960\"/>".repeat(4) + "</w:tblGrid><w:tr>"
                + "<w:trPr><w:trHeight w:val=\"600\" w:hRule=\"exact\"/></w:trPr>"
                + cell.formatted("diagStripe", "1953C4", "F19D37", "A")
                + cell.formatted("diagStripe", "F19D37", "1953C4", "A")
                + cell.formatted("diagStripe", "1953C4", "F19D37", "B")
                + cell.formatted("clear", "1953C4", "F19D37", "B") + "</w:tr></w:tbl>";
        var stripes = DocxDocument.open(docs.modern(grid));
        try (var file = docs.pdf(stripes)) {
            var page = new PDFRenderer(file).renderImageWithDPI(0, 300);
            for (int col = 0; col < 4; col++) {
                int blue = 0, orange = 0;
                for (int x = 100 + 200 * col; x < 180 + 200 * col; x++) {
                    int pixel = page.getRGB(x, 140) & 0xffffff;
                    if ((pixel & 255) > (pixel >> 16)) blue++;
                    if ((pixel & 255) < (pixel >> 16)) orange++;
                }
                require(col == 3 ? orange == 80 : blue > 30 && orange > 30, "PDF 底纹缺色或越界 " + col);
            }
        }
        String checkered = """
                <w:p><w:pPr><w:shd w:val="diagStripe" w:color="0000FF" w:fill="FFFF00"/></w:pPr>
                  <w:r><w:rPr><w:shd w:val="horzCross" w:color="00FF00" w:fill="FF6600"/></w:rPr>
                    <w:t>Sample</w:t></w:r>
                  <w:r><w:rPr><w:highlight w:val="cyan"/>
                    <w:shd w:val="horzCross" w:color="FF0000" w:fill="FF00FF"/></w:rPr>
                    <w:t>Marked</w:t></w:r></w:p>
                """;
        var patterned = DocxDocument.open(docs.modern(checkered));
        try (var file = docs.pdf(patterned)) {
            var page = new PDFRenderer(file).renderImageWithDPI(0, 300);
            var colors = new java.util.HashSet<Integer>();
            for (int y = 40; y < 140; y++) {
                for (int x = 40; x < 560; x++) colors.add(page.getRGB(x, y) & 0xffffff);
            }
            require(colors.containsAll(List.of(0x0000FF, 0xFFFF00, 0x00FF00, 0xFF6600, 0x00FFFF))
                    && !colors.contains(0xFF00FF), "PDF 段落底纹、文字图案或高亮的覆盖顺序错误");
        }
    }

    private void separateBorderColors() throws IOException {
        String table = """
                <w:tbl><w:tblPr><w:tblCellSpacing w:type="dxa" w:w="15"/><w:tblBorders>%s</w:tblBorders>
                <w:tblLayout w:type="fixed"/></w:tblPr><w:tblGrid><w:gridCol w:w="2400"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcBorders>%s</w:tcBorders></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """;
        record Paint(String kind, String color, int top, int bottom) {}
        for (var paint : List.of(new Paint("outset", "auto", 0xf0f0f0, 0xa0a0a0),
                new Paint("inset", "auto", 0xa0a0a0, 0xf0f0f0),
                new Paint("outset", "000000", 0, 0),
                new Paint("outset", "3858B0", 0x3858b0, 0x1c2c58),
                new Paint("single", "3858B0", 0x3858b0, 0x3858b0))) {
            String sides = """
                    <w:top w:val="%1$s" w:sz="6" w:color="%2$s"/>
                    <w:bottom w:val="%1$s" w:sz="6" w:color="%2$s"/>
                    """.formatted(paint.kind(), paint.color());
            String input = table.formatted(sides, sides, para("T"));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(input)))) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                require((image.getRGB(240, 49) & 0xffffff) == paint.top()
                                && (image.getRGB(240, 58) & 0xffffff) == paint.bottom()
                                && (image.getRGB(240, 109) & 0xffffff) == paint.top()
                                && (image.getRGB(240, 118) & 0xffffff) == paint.bottom(),
                        "独立表框和格框的明暗方向相反，明示颜色优先 " + paint);
            }
            if (paint.kind().equals("outset") && paint.color().equals("auto")) {
                String gap = "<w:tblCellSpacing w:type=\"dxa\" w:w=\"15\"/>";
                for (String mode : List.of(gap.replace("15", "0"), "", "<w:tblCellSpacing w:type=\"nil\"/>")) {
                    try (var file = docs.pdf(DocxDocument.open(docs.modern(input.replace(gap, mode))))) {
                        var image = new PDFRenderer(file).renderImage(0, 4);
                        int expected = mode.contains("dxa") ? paint.top() : 0;
                        require((image.getRGB(240, 49) & 0xffffff) == expected,
                                "零间距的自动色应保留立体表框，省略和 nil 为共边单色 " + mode);
                    }
                }
            }
        }
        String top = "<w:top w:val=\"single\" w:sz=\"6\" w:color=\"990000\"/>";
        for (boolean inner : new boolean[]{false, true}) {
            String rules = inner ? top + top.replace("top", "insideH") : top;
            try (var file = docs.pdf(DocxDocument.open(docs.modern(table.formatted(rules, "", para("T")))))) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                require((image.getRGB(240, 49) & 0xffffff) == 0x990000
                                && (image.getRGB(240, 58) & 0xffffff) == (inner ? 0x990000 : 0xffffff),
                        "独立表框不应吞掉同方向的表内格线，insideH " + inner);
            }
        }
    }

    private void splitTableFrame() throws IOException {
        String table = """
                <w:tbl><w:tblPr><w:tblCellSpacing w:type="dxa" w:w="0"/>
                <w:tblBorders><w:top w:val="single" w:sz="6" w:color="CCCCCC"/>
                <w:left w:val="single" w:sz="6" w:color="CCCCCC"/>
                <w:bottom w:val="single" w:sz="6" w:color="CCCCCC"/></w:tblBorders>
                <w:tblLayout w:type="fixed"/><w:tblCellMar><w:left w:type="dxa" w:w="20"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="2400"/></w:tblGrid>
                <w:tr><w:tc>%s</w:tc></w:tr><w:tr><w:tc>%s</w:tc></w:tr><w:tr><w:tc>%s</w:tc></w:tr></w:tbl>
                """.formatted(para("A"), para("B").repeat(10), para("C"));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(table)))) {
            require(file.getNumberOfPages() == 2 && (text(file, 1) + text(file, 2)).equals("A" + "B".repeat(10) + "C"),
                    "独立表框续页应完整保留文字");
            var renderer = new PDFRenderer(file);
            for (int page = 0; page < 2; page++) {
                var image = renderer.renderImage(page, 4);
                require((image.getRGB(240, 49) & 0xffffff) == 0xcccccc
                                && (image.getRGB(240, 53) & 0xffffff) == 0xffffff,
                        "独立框每页顶部应有一条外框线，未指定格框不能重复描边，页码 " + (page + 1));
                require((image.getRGB(47, 85) & 0xffffff) == 0xffffff
                                && (image.getRGB(49, 85) & 0xffffff) == 0xcccccc,
                        "左框应位于版心内，不能随文字缩进向左偏移");
                int rules = 0;
                boolean previous = false;
                for (int y = 0; y < image.getHeight(); y++) {
                    boolean ink = (image.getRGB(240, y) & 0xffffff) == 0xcccccc;
                    if (ink && !previous) rules++;
                    previous = ink;
                }
                require(rules == 2, "跨页时应补齐上框和下框，同页行间不画表框 " + rules);
            }
        }
    }

    private void cellRules() throws IOException {
        separateBorderColors();
        splitTableFrame();
        String cellShade = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="3600"/><w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:type="dxa" w:w="100"/><w:right w:type="dxa" w:w="100"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="1200"/><w:gridCol w:w="1200"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:shd w:fill="ECC240"/></w:tcPr><w:p><w:r><w:t>7</w:t></w:r></w:p></w:tc>
                  <w:tc><w:p><w:pPr><w:shd w:val="clear" w:fill="00D590"/><w:spacing w:after="80"/>
                    <w:ind w:left="-1400" w:right="-1400"/><w:jc w:val="center"/></w:pPr><w:r><w:t>8</w:t></w:r></w:p>
                    <w:p><w:pPr><w:shd w:val="clear" w:fill="00D590"/><w:ind w:left="-1400" w:right="-1400"/>
                    <w:jc w:val="center"/></w:pPr><w:r><w:t>9</w:t></w:r></w:p></w:tc>
                  <w:tc><w:p/></w:tc></w:tr></w:tbl>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(cellShade)))) {
            var image = new PDFRenderer(file).renderImage(0);
            for (int row : new int[]{18, 26, 33})
                require((image.getRGB(42, row) & 0xffffff) == 0xecc240
                                && (image.getRGB(74, row) & 0xffffff) == 0x00d590
                                && (image.getRGB(168, row) & 0xffffff) == 0xffffff,
                        "格内负缩进段落的底色及段间留白可扩至格边，不能盖住邻格 " + row);
        }
        String breaks = """
                <w:tbl><w:tblGrid><w:gridCol w:w="3000"/></w:tblGrid><w:tr><w:tc><w:p>
                  <w:r><w:br w:type="column"/><w:t>A</w:t><w:br w:type="column"/><w:t>B</w:t></w:r>
                  <w:fldSimple w:instr=" REF Source "><w:r><w:t>C</w:t><w:br w:type="page"/><w:t>D</w:t></w:r></w:fldSimple>
                  <w:r><w:br/><w:t>E</w:t></w:r>
                </w:p></w:tc></w:tr></w:tbl>
                <w:p><w:bookmarkStart w:id="1" w:name="Source"/><w:r><w:t>F</w:t></w:r><w:bookmarkEnd w:id="1"/></w:p>
                """;
        for (int mode : new int[]{14, 15}) {
            byte[] settings = new String(MODERN, UTF_8).replace("15", "" + mode).getBytes(UTF_8);
            var doc = docs.input(breaks, "", rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", settings));
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("ABCDEF")
                        && y.get("A").equals(y.get("D")) && Math.abs(y.get("E") - y.get("A") - 12) < .1
                        && Math.abs(y.get("F") - y.get("A") - 24) < .1,
                        "表格内分栏与分页不占行，手动换行和跨页 REF 缓存必须保留 " + mode + " " + y);
            }
        }

        String paragraphFrame = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/><w:tblCellMar>
                <w:left w:type="dxa" w:w="70"/><w:right w:type="dxa" w:w="70"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="2000"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcBorders>
                <w:left w:val="nil"/><w:right w:val="nil"/></w:tcBorders></w:tcPr><w:p><w:pPr>
                <w:pBdr><w:top w:val="single" w:sz="8" w:space="1" w:color="990000"/>
                <w:left w:val="single" w:sz="8" w:space="%d" w:color="00009A"/>
                <w:right w:val="single" w:sz="8" w:space="2" w:color="00009A"/></w:pBdr>
                </w:pPr><w:r><w:t>ABC</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                """;
        for (int space : new int[]{2, 4}) {
            try (var file = docs.pdf(DocxDocument.open(docs.modern(paragraphFrame.formatted(space))))) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                int left = 0, right = 0;
                for (int x = 0; x < image.getWidth(); x++) {
                    if ((image.getRGB(x, 80) & 0xffffff) != 0x00009a) continue;
                    if (x < 240) left++;
                    else right++;
                }
                require((left > 0) == (space == 2) && right > 0 && text(file, 1).contains("ABC")
                                && (image.getRGB(210, 50) & 0xffffff) == 0x990000,
                        "段落侧线完全超出格界时不应越界绘制，格内边线和文字应保留 " + space + " " + left + "/" + right);
            }
        }
        String body = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/>
                  <w:tblBorders><w:top w:val="double" w:sz="8" w:color="0066CC"/></w:tblBorders></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="1600"/></w:tblGrid>
                  <w:tr><w:trPr><w:trHeight w:val="560"/></w:trPr>
                    <w:tc><w:tcPr><w:tcBorders><w:right w:val="double" w:sz="8" w:color="0066CC"/>
                      <w:tl2br w:val="single" w:sz="16" w:color="00CC66"/></w:tcBorders></w:tcPr><w:p/></w:tc>
                    <w:tc><w:tcPr><w:tcBorders><w:left w:val="single" w:sz="16" w:color="DD2222"/>
                      <w:bottom w:val="dashed" w:sz="4" w:color="444444"/></w:tcBorders></w:tcPr><w:p/></w:tc>
                  </w:tr>
                </w:tbl>
                """;
        var doc = DocxDocument.open(docs.modern(body + para("Z")));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            require((image.getRGB(364, 84) & 0xffffff) == 0x0066cc
                    && (image.getRGB(368, 84) & 0xffffff) == 0xffffff
                    && (image.getRGB(372, 84) & 0xffffff) == 0x0066cc
                    && (image.getRGB(208, 113) & 0xffffff) == 0x00cc66, "PDF 双线间隙或斜线丢失");
            require(Math.abs(positions(file, true).get("Z") - 53.1f) < .06, "双线宽度未计入表格高度");
        }
        // 300 dpi 下每周期 20 点（实 16、空 4），跨两列仍以同一页原点为基准。
        String dashed = body.replace("w:val=\"double\"", "w:val=\"dashSmallGap\"")
                .replace("<w:tcPr>", "<w:tcPr><w:shd w:fill=\"FFE0DC\"/>");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(dashed)))) {
            var image = new PDFRenderer(file).renderImageWithDPI(0, 300);
            for (int origin : new int[]{100, 260, 440, 600}) {
                require((image.getRGB(origin + 3, 51) & 0xffffff) == 0x0066cc
                        && (image.getRGB(origin + 17, 51) & 0xffffff) == 0xffffff
                        && (image.getRGB(origin + 17, 58) & 0xffffff) == 0xffe0dc,
                        "细虚线在单元格内重新起笔或笔画过长 " + origin);
            }
        }

        StringBuilder rules = new StringBuilder();
        for (var side : List.of("left", "top", "right", "bottom", "insideV", "insideH")) {
            rules.append("<w:").append(side).append(" w:val=\"dotDash\" w:sz=\"32\" w:color=\"003399\"/>");
        }
        String pair = """
                <w:tr><w:trPr><w:trHeight w:val="600" w:hRule="exact"/></w:trPr>
                <w:tc><w:p/></w:tc><w:tc><w:p/></w:tc></w:tr>
                """;
        String crossings = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/><w:tblBorders>%s</w:tblBorders></w:tblPr>
                <w:tblGrid><w:gridCol w:w="2194"/><w:gridCol w:w="1100"/></w:tblGrid>%s</w:tbl>
                """.formatted(rules, pair.repeat(2));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(crossings)))) {
            var image = new PDFRenderer(file).renderImageWithDPI(0, 300);
            for (int x : new int[]{509, 740}) {
                require((image.getRGB(x, 179) & 0xffffff) == 0x003399
                        && (image.getRGB(x, 61) & 0xffffff) == 0xffffff,
                        "点划线交点应保留贯通的竖线及顶边的白色间隙 " + x);
            }
        }
        String solid = crossings.replace("dotDash", "single").replace("w:sz=\"32\"", "w:sz=\"48\"");
        String mixed = solid.replaceFirst("<w:tc>", """
                        <w:tc><w:tcPr><w:tcBorders><w:top w:val="single" w:sz="2" w:color="003399"/>
                        </w:tcBorders></w:tcPr>""");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(mixed)))) {
            var image = new PDFRenderer(file).renderImageWithDPI(0, 288);
            require((image.getRGB(120, 48) & 0xffffff) == 0x003399
                    && (image.getRGB(120, 60) & 0xffffff) == 0xffffff
                    && (image.getRGB(48, 53) & 0xffffff) == 0x003399,
                    "同色粗细实线应共用上沿，左上角不能留白");
        }
        String cell = "<w:tc><w:tcPr><w:tcBorders>%s</w:tcBorders></w:tcPr><w:p/></w:tc>";
        String thin = "<w:%s w:val=\"single\" w:sz=\"8\" w:color=\"003399\"/>";
        String nil = "<w:%s w:val=\"nil\"/>";
        String partial = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/><w:tblBorders>%s</w:tblBorders></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="1200"/><w:gridCol w:w="1200"/></w:tblGrid>
                <w:tr><w:trPr><w:trHeight w:val="520" w:hRule="exact"/></w:trPr>%s%s<w:tc><w:p/></w:tc></w:tr>
                <w:tr><w:trPr><w:trHeight w:val="520" w:hRule="exact"/></w:trPr>%s%s<w:tc><w:p/></w:tc></w:tr></w:tbl>
                """.formatted(rules.toString().replace("dotDash", "single"),
                cell.formatted(thin.formatted("bottom") + nil.formatted("right")),
                cell.formatted(nil.formatted("bottom") + nil.formatted("left")),
                cell.formatted(thin.formatted("top")), cell.formatted(nil.formatted("top")));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(partial)))) {
            var image = new PDFRenderer(file).renderImageWithDPI(0, 288);
            require((image.getRGB(296, 157) & 0xffffff) == 0x003399
                            && (image.getRGB(296, 132) & 0xffffff) == 0xffffff
                            && (image.getRGB(328, 154) & 0xffffff) == 0xffffff,
                    "下方竖线应接上左侧细横线，不能补画上方和右侧的空边");
        }
        String trim = solid.replace(pair.repeat(2), pair).replaceFirst("<w:tc>", """
                <w:tc><w:tcPr><w:tcBorders>
                <w:left w:val="single" w:sz="2" w:color="003399"/>
                <w:bottom w:val="single" w:sz="2" w:color="003399"/>
                </w:tcBorders></w:tcPr>""");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(trim)))) {
            var image = new PDFRenderer(file).renderImageWithDPI(0, 300);
            require((image.getRGB(50, 175) & 0xffffff) == 0x003399
                    && (image.getRGB(50, 176) & 0xffffff) == 0xffffff
                    && (image.getRGB(520, 196) & 0xffffff) == 0x003399,
                    "竖线不得伸出本格细底边，相邻粗底边须保持完整");
        }
        String row = """
                <w:tr><w:trPr><w:trHeight w:val="400"/></w:trPr>
                  <w:tc><w:tcPr><w:vMerge w:val="%s"/></w:tcPr><w:p/></w:tc>
                </w:tr>
                """;
        body = """
                <w:tbl><w:tblPr><w:tblBorders><w:insideH w:val="double" w:sz="8" w:color="DD2222"/>
                </w:tblBorders></w:tblPr><w:tblGrid><w:gridCol w:w="1600"/></w:tblGrid>
                """ + row.formatted("restart") + row.formatted("continue").repeat(2) + "</w:tbl>";
        doc = DocxDocument.open(docs.modern(body + para("Z")));
        try (var file = docs.pdf(doc)) {
            require(Math.abs(positions(file, true).get("Z") - 87.6f) < .06, "合并区丢失隐藏边框占用的行高");
        }

        String grid = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="1600"/></w:tblGrid>
                """;
        String across = grid.replace("</w:tblPr>", """
                <w:tblBorders><w:bottom w:val="single" w:sz="4"/><w:insideH w:val="single" w:sz="4"/>
                </w:tblBorders></w:tblPr>""") + """
                <w:tr><w:tc>%s</w:tc>
                  <w:tc><w:tcPr><w:vMerge w:val="restart"/><w:vAlign w:val="center"/></w:tcPr>%s</w:tc>
                </w:tr>
                <w:tr><w:trPr><w:trHeight w:val="960"/></w:trPr><w:tc>%s</w:tc>
                  <w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc></w:tr></w:tbl>
                """.formatted(para("A").repeat(5) + para("L"), para("B").repeat(5) + para("R") + para("S"), para("C"));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(across)))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 2 && text(file, 1).contains("R") && text(file, 2).contains("S")
                    && Math.abs(y.get("L") - y.get("R")) < .01f, "合并格跨页时不应提前扣除末行下框 " + text(file, 1));
        }
        String merged = grid + """
                <w:tr><w:trPr><w:trHeight w:val="600" w:hRule="exact"/></w:trPr>
                  <w:tc><w:tcPr><w:gridSpan w:val="2"/><w:tcBorders>
                    <w:bottom w:val="single" w:sz="12" w:color="1864B5"/>
                  </w:tcBorders></w:tcPr><w:p/></w:tc>
                </w:tr>
                <w:tr><w:trPr><w:trHeight w:val="600" w:hRule="exact"/></w:trPr>
                  <w:tc><w:tcPr><w:tcBorders><w:top w:val="single" w:sz="4" w:color="0FA241"/>
                    </w:tcBorders><w:shd w:fill="FEF4D0"/></w:tcPr><w:p/></w:tc>
                  <w:tc><w:tcPr><w:tcBorders><w:top w:val="single" w:sz="24" w:color="A64F12"/>
                    </w:tcBorders></w:tcPr><w:p/></w:tc>
                </w:tr></w:tbl>
                """;
        doc = DocxDocument.open(docs.modern(merged));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            require((image.getRGB(208, 171) & 0xffffff) == 0x1864b5 && (image.getRGB(528, 171) & 0xffffff) == 0xa64f12,
                    "横向合并格的两段共边不应互相覆盖");
        }
        try (var file = docs.pdf(DocxDocument.open(docs.modern(merged.replace("600\" w:hRule", "1200\" w:hRule"))))) {
            var renderer = new PDFRenderer(file);
            // 0.5 磅上框量化为 0.48 磅。按 Word 的 300 dpi 网格检查两像素实线和紧邻的底色。
            var head = renderer.renderImageWithDPI(0, 300);
            var tail = renderer.renderImageWithDPI(1, 300);
            require((head.getRGB(217, 303) & 0xffffff) == 0x1864b5 && (head.getRGB(550, 303) & 0xffffff) == 0x1864b5
                    && (tail.getRGB(217, 50) & 0xffffff) == 0x0fa241 && (tail.getRGB(217, 51) & 0xffffff) == 0x0fa241
                    && (tail.getRGB(217, 52) & 0xffffff) == 0xfef4d0 && (tail.getRGB(550, 51) & 0xffffff) == 0xa64f12,
                    "跨页后两行应独立绘制各自的边线");
        }

        String pageRules = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/><w:tblBorders>
                  <w:bottom w:val="single" w:sz="12" w:color="1864B5"/>
                  <w:insideH w:val="single" w:sz="8" w:color="CC1100"/>
                </w:tblBorders></w:tblPr><w:tblGrid><w:gridCol w:w="1600"/></w:tblGrid>
                <w:tr><w:trPr><w:trHeight w:val="1200" w:hRule="exact"/></w:trPr>
                  <w:tc><w:p/></w:tc></w:tr>
                <w:tr><w:tblPrEx><w:tblBorders><w:top w:val="single" w:sz="16" w:color="0FA241"/>
                  </w:tblBorders></w:tblPrEx><w:trPr><w:trHeight w:val="1200" w:hRule="exact"/></w:trPr>
                  <w:tc><w:p/></w:tc></w:tr></w:tbl>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(pageRules)))) {
            var renderer = new PDFRenderer(file);
            require((renderer.renderImage(0, 4).getRGB(208, 291) & 0xffffff) == 0x1864b5
                    && (renderer.renderImage(1, 4).getRGB(208, 51) & 0xffffff) == 0x0fa241,
                    "分页处应使用表格外框和续行的边框例外，不能沿用表格内部横线");
        }

        // 首页最后一行只占一格，续页有两格，重复表头的横线须重新分段。
        String repeat = merged.replaceFirst("<w:trPr>", "<w:trPr><w:tblHeader/>")
                .replaceFirst("</w:tr>", """
                        </w:tr><w:tr><w:trPr><w:trHeight w:val="1000" w:hRule="exact"/></w:trPr>
                        <w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p/></w:tc></w:tr>""");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(repeat)))) {
            var image = new PDFRenderer(file).renderImage(1, 4);
            require((image.getRGB(208, 171) & 0xffffff) == 0x1864b5 && (image.getRGB(528, 171) & 0xffffff) == 0xa64f12,
                    "重复表头应和续页第一行逐列选取共边");
        }

        // 切点恰好在两行之间或落在合并区末行内，续页均用物理续格与表头选边。
        String sliced = grid.replace("</w:tblPr>", """
                <w:tblBorders><w:top w:val="single" w:sz="16" w:color="FFAA11"/></w:tblBorders></w:tblPr>""") + """
                <w:tr><w:trPr><w:trHeight w:val="480" w:hRule="exact"/><w:tblHeader/></w:trPr>
                  <w:tc><w:tcPr><w:gridSpan w:val="2"/><w:tcBorders>
                    <w:bottom w:val="single" w:sz="4" w:color="1864B5"/></w:tcBorders></w:tcPr><w:p/></w:tc></w:tr>
                <w:tr><w:trPr><w:trHeight w:val="1060" w:hRule="exact"/></w:trPr>
                  <w:tc><w:tcPr><w:vMerge w:val="restart"/><w:tcBorders>
                    <w:top w:val="single" w:sz="24" w:color="CC1100"/></w:tcBorders></w:tcPr><w:p/></w:tc>
                  <w:tc><w:p/></w:tc></w:tr>
                <w:tr>%s<w:tc><w:tcPr><w:vMerge/>%s</w:tcPr><w:p/></w:tc>
                  <w:tc>%s</w:tc></w:tr></w:tbl>
                """;
        String green = "<w:tcBorders><w:top w:val=\"single\" w:sz=\"12\" w:color=\"0FA241\"/></w:tcBorders>";
        float wholeBaseline = 0;
        for (boolean inside : new boolean[]{false, true}) {
            String props = inside ? "" : "<w:trPr><w:cantSplit/></w:trPr>";
            String content = para("A").repeat(inside ? 4 : 2) + para("B");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(sliced.formatted(props, inside ? green : "", content))))) {
                String first = text(file, 1).strip();
                require(file.getNumberOfPages() == 2 && first.equals(inside ? "A" : "")
                                && text(file, 2).replaceAll("\\s", "").equals(inside ? "AAAB" : "AAB"),
                        "合并区应按实际可用行界拆分 " + inside);
                float baseline = positions(file, true, 2).get("B");
                if (!inside) wholeBaseline = baseline;
                else require(Math.abs(baseline - wholeBaseline - 14) < .05f,
                        "行内续片的末字应比物理续格多一行 12 磅和表格外框 2 磅");
                var renderer = new PDFRenderer(file);
                var image = renderer.renderImageWithDPI(1, 300);
                require((renderer.renderImageWithDPI(0, 300).getRGB(217, 151) & 0xffffff) == 0xcc1100
                                && (image.getRGB(217, 151) & 0xffffff) == (inside ? 0x0fa241 : 0x1864b5)
                                && (image.getRGB(550, 151) & 0xffffff) == 0x1864b5,
                        "续格与表头的共边不能沿用合并起点或表格外框 " + inside);
            }
        }

        String joined = grid + """
                <w:tr><w:trPr><w:trHeight w:val="600" w:hRule="exact"/></w:trPr>
                  <w:tc><w:tcPr><w:vMerge w:val="restart"/><w:tcBorders>
                    <w:right w:val="single" w:sz="12" w:color="1864B5"/></w:tcBorders></w:tcPr><w:p/></w:tc>
                  <w:tc><w:tcPr><w:tcBorders><w:left w:val="single" w:sz="4" w:color="0FA241"/>
                    </w:tcBorders></w:tcPr><w:p/></w:tc>
                </w:tr>
                <w:tr><w:trPr><w:trHeight w:val="600" w:hRule="exact"/></w:trPr>
                  <w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc>
                  <w:tc><w:tcPr><w:tcBorders><w:left w:val="single" w:sz="24" w:color="A64F12"/>
                    </w:tcBorders></w:tcPr><w:p/></w:tc>
                </w:tr></w:tbl>
                """;
        doc = DocxDocument.open(docs.modern(joined));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            require((image.getRGB(368, 108) & 0xffffff) == 0x1864b5 && (image.getRGB(368, 228) & 0xffffff) == 0xa64f12,
                    "跨行格两段竖线应分别处理冲突");
        }
        String interrupted = joined
                .replace("<w:vMerge/>", "<w:vMerge/><w:tcBorders><w:right w:val=\"nil\"/></w:tcBorders>")
                .replace("<w:left w:val=\"single\" w:sz=\"24\" w:color=\"A64F12\"/>", "<w:left w:val=\"nil\"/>");
        doc = DocxDocument.open(docs.modern(interrupted));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            require((image.getRGB(368, 108) & 0xffffff) == 0x1864b5 && (image.getRGB(368, 228) & 0xffffff) == 0xffffff,
                    "两侧都取消了续行边框，不能延长上一行的竖线");
        }
        var spaced = interrupted.replace("</w:tblPr>", "<w:tblCellSpacing w:w=\"80\" w:type=\"dxa\"/></w:tblPr>");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(spaced)))) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            require((image.getRGB(348, 108) & 0xffffff) == 0x1864b5 && (image.getRGB(348, 228) & 0xffffff) == 0xffffff,
                    "有单元格间距时也应尊重跨行格各行的独立竖线");
        }
    }
}

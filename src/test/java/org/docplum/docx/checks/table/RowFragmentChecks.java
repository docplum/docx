package org.docplum.docx.checks.table;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.rejects;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.LATIN_STYLES;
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

/** 跨页行、合并格、重复表头、页底净空与单元格链接。 */
public record RowFragmentChecks(DocxFixtures docs) {
    public void run() throws IOException {
        mergedRows();
        tablePageEdge();
        hiddenTableRows();
        rowBoundaries();
    }

    private void hiddenTableRows() throws IOException {
        String inner = """
                <w:tbl><w:tr><w:tc><w:p><w:r><w:t>Outer</w:t><w:br w:type="textWrapping"/></w:r>
                <w:tbl><w:tr><w:tc><w:p><w:r><w:t>Inner</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                <w:r><w:t>Tail</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                """;
        String styles = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:styleId="H"><w:rPr><w:vanish/><w:caps/></w:rPr></w:style>
                <w:style w:type="character" w:styleId="C"><w:rPr><w:vanish/><w:caps/></w:rPr></w:style>
                <w:style w:type="character" w:styleId="D"><w:basedOn w:val="C"/><w:rPr><w:vanish w:val="0"/></w:rPr></w:style>
                </w:styles>
                """);
        String toggles = """
                <w:p><w:pPr><w:pStyle w:val="H"/></w:pPr>
                <w:r><w:t>gone</w:t></w:r>
                <w:r><w:rPr><w:rStyle w:val="C"/></w:rPr><w:t>Visible</w:t></w:r>
                <w:r><w:rPr><w:rStyle w:val="C"/><w:vanish/></w:rPr><w:t>direct</w:t></w:r>
                <w:r><w:rPr><w:rStyle w:val="D"/></w:rPr><w:t>inherit</w:t></w:r></w:p>
                """;
        var source = DocxDocument.open(docs.input(inner + toggles, "", "", Map.of(), PAGE, styles));
        try (var file = docs.pdf(source)) {
            require(text(file, 1).equals("OuterInnerTailVisible"), "嵌套表格的前后段或样式切换结果丢失");
        }
        String row = """
                <w:tr><w:trPr><w:hidden w:val="%s"/></w:trPr><w:tc><w:tcPr><w:shd w:fill="7BD4CF"/></w:tcPr>
                <w:p><w:pPr><w:rPr><w:vanish/></w:rPr></w:pPr><w:bookmarkStart w:id="8" w:name="mark"/>
                <w:r><w:rPr><w:vanish w:val="%s"/></w:rPr><w:t>%s</w:t></w:r></w:p></w:tc></w:tr>
                """;
        String hidden = row.formatted("1", "1", "Archive")
                .replace("</w:tcPr>", "</w:tcPr><w:bookmarkStart w:id=\"9\" w:name=\"cell\"/>")
                .replace("</w:tc>", "<w:bookmarkEnd w:id=\"9\"/></w:tc>");
        String vanished = """
                <w:p><w:pPr><w:rPr><w:vanish/></w:rPr></w:pPr><w:r><w:rPr><w:vanish/></w:rPr><w:t>Old</w:t></w:r></w:p>
                """;
        String table = "<w:tbl><w:tblGrid><w:gridCol w:w=\"2900\"/></w:tblGrid>%s</w:tbl>";
        for (boolean forms : new boolean[]{false, true}) {
            var renderer = DocxDocument.open(docs.input(para("Before") + vanished + table.formatted(hidden) + para("After")
                    + table.formatted(hidden + row.formatted("0", "1", "Blank") + row.formatted("1", "0", "Keep")
                    + "<w:tr><w:trPr><w:hidden/></w:trPr><w:tc><w:p/></w:tc></w:tr>"), "", "", Map.of()));
            if (forms) renderer = renderer.withInteractiveForms();
            try (var file = docs.pdf(renderer)) {
                var y = positions(file, true);
                require(Math.abs(y.get("A") - y.get("B") - 12) < .05 && text(file, 1).contains("Keep"),
                        "完全隐藏的表格不应留下空白，可见单元格不能丢失");
            }
        }
    }

    private void headerEnd() throws IOException {
        // 三行全是重复表头，页尾只剩一行。表后两行必须同页。
        String props = "<w:tblHeader/><w:trHeight w:val=\"480\" w:hRule=\"exact\"/>";
        String follow = "<w:p><w:pPr><w:keepLines/></w:pPr><w:r><w:t>X</w:t><w:br/><w:t>Y</w:t></w:r></w:p>";
        for (boolean keep : new boolean[]{false, true}) {
            String end = keep ? "<w:p><w:pPr><w:keepNext/></w:pPr><w:r><w:t>J</w:t></w:r></w:p>" : para("J");
            String body = para("A") + "<w:tbl><w:tblGrid><w:gridCol w:w=\"3000\"/></w:tblGrid>"
                    + row(props, para("H")) + row(props, para("I")) + row(props, end) + "</w:tbl>" + follow;
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).equals(keep ? "A" : "AHIJ")
                        && text(file, 2).equals(keep ? "HIJXY" : "XY"),
                        "全表头末行只在显式同页时连接表后段落 " + keep);
            }
        }
    }

    private void tablePageEdge() throws IOException {
        headerEnd();
        String tall = """
                <w:tbl><w:tblPr><w:tblBorders><w:top w:val="single" w:sz="8"/>
                <w:insideH w:val="single" w:sz="6"/><w:bottom w:val="single" w:sz="8"/>
                </w:tblBorders></w:tblPr><w:tblGrid><w:gridCol w:w="3600"/></w:tblGrid>
                <w:tr><w:tc>%s</w:tc></w:tr>
                <w:tr><w:trPr><w:trHeight w:val="2200"/></w:trPr><w:tc>%s</w:tc></w:tr>
                <w:tr><w:tc>%s</w:tc></w:tr></w:tbl>
                """.formatted(para("A"), para("B"), para("C"));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(tall)))) {
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("A") && text(file, 2).equals("B")
                    && text(file, 3).equals("C"), "整页最小行高换用外框时应先扣除新增边宽");
        }
        // 96 磅版心。两行各 12 磅，上框和内框各 2 磅，外框在页末取代内框的一半。
        for (int bottom : new int[]{4, 16}) {
            String table = """
                    <w:tbl><w:tblPr><w:tblBorders><w:top w:val="single" w:sz="16"/>
                    <w:insideH w:val="single" w:sz="16"/><w:bottom w:val="single" w:sz="%d"/>
                    </w:tblBorders></w:tblPr><w:tblGrid><w:gridCol w:w="3600"/></w:tblGrid>
                    <w:tr><w:tc>%s</w:tc></w:tr><w:tr><w:tc>%s</w:tc></w:tr>
                    <w:tr><w:tc>%s</w:tc></w:tr></w:tbl>
                    """.formatted(bottom, para("Upper"), para("Middle"), para("Lower"));
            for (int extra : new int[]{0, 1}) {
                int lead = 1920 - 2 * 240 - 2 * 40 - bottom * 20 / 8 + extra;
                String start = "<w:p><w:pPr><w:spacing w:line=\"" + lead + "\" w:lineRule=\"exact\"/></w:pPr></w:p>";
                try (var file = docs.pdf(DocxDocument.open(docs.input(start + table, "", "", Map.of())))) {
                    String a = text(file, 1), b = text(file, 2);
                    require(file.getNumberOfPages() == 2 && a.contains("Upper") && b.contains("Lower")
                            && a.contains("Middle") == (extra == 0) && b.contains("Middle") == (extra != 0),
                            "页尾表格按外框厚度换页 " + bottom + "/" + extra + " " + a + " / " + b);
                }
            }
        }
        // 两段或三段共用一个单元格，行内拆分时也要按下外框留位，内框不能多扣或少扣。
        for (int bottom : new int[]{4, 16}) for (int extra : new int[]{0, 1}) {
            int lead = 1920 - 2 * 240 - bottom * 20 / 8 + extra;
            String body = """
                    <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr></w:p>
                    <w:tbl><w:tblPr><w:tblBorders><w:insideH w:val="single" w:sz="16"/>
                    <w:bottom w:val="single" w:sz="%d"/></w:tblBorders></w:tblPr>
                    <w:tblGrid><w:gridCol w:w="3600"/></w:tblGrid>
                    <w:tr><w:tc>%s%s%s</w:tc></w:tr><w:tr><w:tc>%s</w:tc></w:tr></w:tbl>
                    """.formatted(lead, bottom, para("First"), para("Second"), bottom == 4 ? para("Third") : "", para("Last"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                String a = text(file, 1), b = text(file, 2);
                require(file.getNumberOfPages() == 2 && a.contains("First") && b.contains("Last")
                                && a.contains("Second") == (extra == 0) && b.contains("Second") == (extra != 0),
                        "跨页单元格拆分位置错误 " + bottom + "/" + extra + " " + a + " / " + b);
            }
        }
        // 纵向合并内换页同样按页底外框留位。格内文字仍按物理行界排，内外框粗细可互换。
        for (int bottom : new int[]{4, 16}) for (int extra : new int[]{0, 1}) {
            int lead = 1920 - 2 * 400 - 40 - bottom * 20 / 8 + extra;
            String row = """
                    <w:tr><w:trPr><w:trHeight w:val="400"/></w:trPr>
                    <w:tc><w:tcPr><w:vMerge w:val="%s"/></w:tcPr>%s</w:tc><w:tc>%s</w:tc></w:tr>
                    """;
            String body = """
                    <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr></w:p>
                    <w:tbl><w:tblPr><w:tblBorders><w:insideH w:val="single" w:sz="16"/>
                    <w:bottom w:val="single" w:sz="%d"/></w:tblBorders></w:tblPr>
                    <w:tblGrid><w:gridCol w:w="1800"/><w:gridCol w:w="1800"/></w:tblGrid>%s%s%s</w:tbl>
                    """.formatted(lead, bottom, row.formatted("restart", para("Key"), para("First")),
                    row.formatted("continue", "<w:p/>", para("Second")), row.formatted("continue", "<w:p/>", para("Last")));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                String a = text(file, 1), b = text(file, 2);
                require(file.getNumberOfPages() == 2 && a.contains("First") && b.contains("Last")
                                && a.contains("Second") == (extra == 0) && b.contains("Second") == (extra != 0),
                        "合并格页底外框占位错误 " + bottom + "/" + extra + " " + a + " / " + b);
            }
        }
    }

    private void mergedContent() throws IOException {
        String layout = """
                <w:tbl><w:tblPr>%s<w:tblW w:w="3000" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1900"/><w:gridCol w:w="1100"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:vMerge w:val="restart"/></w:tcPr>%s</w:tc><w:tc>%s</w:tc></w:tr>
                  <w:tr><w:trPr>%s</w:trPr><w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc><w:tc>%s</w:tc></w:tr>
                </w:tbl>
                """;
        String art = rectangle(SQUARE_WRAP, 20, 18, 0)
                .replace("distR=\"63500\"", "layoutInCell=\"1\" distL=\"0\" distR=\"0\"")
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"margin\"");
        String cells = para("A").replace("</w:p>", art + "</w:p>") + para("B")
                + paragraphLines("C", 1, "<w:spacing w:before=\"60\"/>") + para("D") + para("E");
        var lines = new StringBuilder(cells);
        for (char c = 'F'; c <= 'R'; c++) lines.append(para(String.valueOf(c)));
        String floating = "<w:tblpPr w:vertAnchor=\"text\" w:horzAnchor=\"margin\" w:tblpX=\"0\" w:tblpY=\"120\"/>";
        for (String position : List.of("", floating)) {
            String table = layout.formatted(position, lines, para("x"), "", para("y"));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(para("S") + table + para("Z"))))) {
                String a = text(file, 1), b = text(file, 2), c = text(file, 3);
                require(file.getNumberOfPages() == 3 && a.equals("SABCDEFxy") && b.equals("GHIJKLMN")
                                && c.equals("OPQRZ"), "合并格续排应使用前页剩余高度，真实段距只计一次 " + a + "/" + b + "/" + c);
            }
        }
        // 第二行禁拆时，第一行只剩 12 磅，放不下 18 磅的绕排图。图与首行文字一起换页。
        String lead = paragraphLines("S", 1, "<w:spacing w:line=\"840\" w:lineRule=\"exact\"/>");
        for (boolean keep : List.of(false, true)) {
            String table = layout.formatted("", cells, para("x"), keep ? "<w:cantSplit/>" : "", para("y"));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(lead + table + para("Z"))))) {
                String a = text(file, 1), b = text(file, 2);
                var renderer = new PDFRenderer(file);
                boolean first = (renderer.renderImage(0).getRGB(22, 60) & 0xffffff) == 0x126599;
                boolean second = (renderer.renderImage(1).getRGB(22, 18) & 0xffffff) == 0x126599;
                require(file.getNumberOfPages() == 2 && first != keep && second == keep
                                && a.equals(keep ? "Sx" : "SABCDxy") && b.equals(keep ? "ABCDEyZ" : "EZ"),
                        "合并格绕排图须与首个接纳正文的片段同页，只绘一次 " + keep + " " + a + "/" + b + " " + first + "/" + second);
            }
        }
    }

    private void mergedGridCuts() throws IOException {
        for (int last : List.of(1579, 1580, 1581)) {
            for (boolean merge : List.of(false, true)) {
                var table = new StringBuilder("""
                        <w:tbl><w:tblPr><w:tblBorders>
                          <w:top w:val="single" w:sz="48"/><w:insideH w:val="single" w:sz="8"/>
                        </w:tblBorders></w:tblPr><w:tblGrid><w:gridCol w:w="1920"/><w:gridCol w:w="1920"/></w:tblGrid>
                        """);
                String restart = "<w:vMerge w:val=\"restart\"/>", next = "<w:vMerge/>";
                for (int row = 0; row < 3; row++) {
                    String right = !merge || row == 0 ? "" : row == 1 ? restart : next;
                    table.append("""
                            <w:tr><w:trPr><w:cantSplit/><w:trHeight w:hRule="exact" w:val="%d"/></w:trPr>
                            <w:tc><w:tcPr>%s</w:tcPr>%s</w:tc><w:tc><w:tcPr>%s</w:tcPr>%s</w:tc></w:tr>
                            """.formatted(row == 2 ? last : 1080, row == 0 ? restart : next,
                                    row == 0 ? para("A") : "<w:p/>", right, row == 1 ? para("B") : "<w:p/>"));
                }
                try (var file = docs.pdf(DocxDocument.open(docs.modern(table + "</w:tbl>" + para("Z"))))) {
                    int pages = last <= 1580 ? 3 : 4;
                    require(file.getNumberOfPages() == pages && text(file, 1).strip().equals("A")
                            && text(file, 2).strip().equals("B") && text(file, pages).strip().equals("Z"),
                            "续格页首外框被重复计入 " + merge + "/" + last);
                }
            }
        }
    }

    // 仍有整行断点时 cantSplit 保持整行。续行超过空栏后必须拆开，尾片保留 64 磅最小行高。
    private void mergedRowMinimum() throws IOException {
        for (int count : List.of(8, 13)) {
            for (boolean keep : List.of(true, false)) {
                String body = """
                        <w:tbl><w:tblPr><w:tblBorders>
                          <w:top w:val="single" w:sz="48"/><w:insideH w:val="single" w:sz="8"/>
                        </w:tblBorders></w:tblPr><w:tblGrid><w:gridCol w:w="1920"/></w:tblGrid>
                        <w:tr><w:trPr><w:cantSplit/><w:trHeight w:val="1080"/></w:trPr>
                          <w:tc><w:tcPr><w:vMerge w:val="restart"/></w:tcPr>%s</w:tc></w:tr>
                        <w:tr><w:trPr>%s<w:trHeight w:val="%d"/></w:trPr>
                          <w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc></w:tr></w:tbl>
                        """.formatted(para("A").repeat(count), keep ? "<w:cantSplit/>" : "", count == 8 ? 480 : 1280) + para("Z");
                try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                    int[] lines = count == 13 ? new int[]{4, 7, 2} : keep ? new int[]{4, 4} : new int[]{7, 1};
                    require(file.getNumberOfPages() == lines.length, "跨行格超高后分页错误 " + count + "/" + keep);
                    for (int i = 0; i < lines.length; i++) {
                        String expected = "A".repeat(lines[i]) + (i == lines.length - 1 ? "Z" : "");
                        require(text(file, i + 1).replaceAll("\\s", "").equals(expected), "跨行格文字断点错误 " + i);
                    }
                    if (count == 13) {
                        var y = positions(file, true, 3);
                        require(Math.abs(y.get("Z") - y.get("A") - 52) < .1f, "续片最小高或上边距错误 " + y);
                    }
                }
            }
        }
    }

    private void mergedRows() throws IOException {
        mergedRowMinimum();
        mergedGridCuts();
        mergedContent();
        // 普通单元格跨页后续段从页顶排。同行更长的内容不应再次把它推到中间或底部。
        String cells = "";
        for (String align : List.of("top", "center", "bottom")) {
            String letter = align.equals("top") ? "X" : align.equals("center") ? "Y" : "Z";
            cells += "<w:tc><w:tcPr><w:vAlign w:val=\"" + align + "\"/></w:tcPr>"
                    + para("a").repeat(4) + para(letter) + (align.equals("top") ? para("b").repeat(2) : "") + "</w:tc>";
        }
        String split = para("c").repeat(4) + "<w:tbl><w:tblGrid>" + "<w:gridCol w:w=\"1440\"/>".repeat(3)
                + "</w:tblGrid><w:tr>" + cells + "</w:tr></w:tbl>";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(split)))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 2 && text(file, 2).contains("X")
                    && y.get("X").equals(y.get("Y")) && y.get("X").equals(y.get("Z")), "续页首行错位 " + y);
        }
        StringBuilder data = new StringBuilder(para("Cover").repeat(4));
        data.append("""
                <w:tbl><w:tblPr><w:tblStyle w:val="Split"/><w:tblLook w:firstRow="1"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1800"/><w:gridCol w:w="1800"/></w:tblGrid>
                """);
        for (int i = 1; i <= 4; i++) {
            data.append("""
                    <w:tr><w:trPr><w:cantSplit/><w:trHeight w:val="400"/></w:trPr>
                    <w:tc><w:tcPr><w:vMerge w:val="%s"/><w:tcBorders>
                    <w:top w:val="none"/></w:tcBorders><w:vAlign w:val="center"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcBorders><w:top w:val="nil"/></w:tcBorders></w:tcPr>%s</w:tc></w:tr>
                    """.formatted(i == 1 ? "restart" : "continue",
                    i == 1 ? para("Alpha") + para("Beta") + para("Gamma") + para("Delta") : "<w:p/>", para("R" + i)));
        }
        String styles = STYLES.replace("</w:styles>", """
                <w:style w:type="table" w:styleId="Split"><w:tblStylePr w:type="firstRow">
                  <w:tcPr><w:tcBorders><w:top w:val="single" w:sz="8" w:color="4637BC"/></w:tcBorders></w:tcPr>
                </w:tblStylePr></w:style></w:styles>
                """);
        String table = data + "</w:tbl>";
        var doc = DocxDocument.open(docs.input(table, "", "", Map.of(), PAGE, styles));
        try (var file = docs.pdf(doc)) {
            var first = text(file, 1);
            var next = text(file, 2);
            require(file.getNumberOfPages() == 2 && first.contains("R2") && next.contains("R3")
                    && first.contains("Gamma") && next.contains("Delta") && !next.contains("Gamma")
                    && !first.contains("Delta"), "纵向合并格没有沿行界续排 " + first + " / " + next);
        }
        String vertical = table.substring(table.indexOf("<w:tbl>"))
                .replace(para("Alpha") + para("Beta") + para("Gamma") + para("Delta"), para("V"))
                .replace("<w:vAlign", "<w:textDirection w:val=\"tbRlV\"/><w:vAlign")
                .replace("w:val=\"400\"", "w:val=\"750\"");
        for (var direction : List.of("tbRlV", "tbRl", "btLr")) {
            String body = vertical.replace("tbRlV", direction);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, styles)))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).contains("V") && text(file, 1).contains("R2")
                        && !text(file, 2).contains("V") && text(file, 2).contains("R4"),
                        "短竖排标题应留在跨页合并格首个片段内 " + direction);
                var image = new PDFRenderer(file).renderImage(0, 2);
                int ink = 0;
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 20; x < 196; x++) if ((image.getRGB(x, y) & 0xff) < 100) ink++;
                }
                require(ink > 0, "首个片段未绘制竖排标题 " + direction);
            }
            for (String tail : List.of("", "K")) {
                String more = "<w:p><w:pPr><w:spacing w:before=\"90\" w:after=\"80\"/><w:jc w:val=\"right\"/>"
                        + "</w:pPr><w:r><w:t>" + tail + "</w:t></w:r></w:p>";
                String multi = body.replace(para("V"), para("V") + more);
                try (var file = docs.pdf(DocxDocument.open(docs.input(multi, "", "", Map.of(), PAGE, styles)))) {
                    String a = text(file, 1), b = text(file, 2);
                    require(file.getNumberOfPages() == 2 && a.contains("V") && a.contains(tail)
                            && !b.contains("V") && !b.contains("K") && b.contains("R4"),
                            "竖排纵向合并格的段落应在首片按实际行长绘制 " + direction + " " + a + "/" + b);
                }
            }
        }
        // 整行纵向合并没有普通格提供行高。隐藏结束标记仍使用文档默认段距。
        String markerStyles = STYLES.replace("w:line=\"240\"", "w:line=\"280\" w:before=\"80\" w:after=\"40\"")
                .replace("</w:styles>", """
                        <w:style w:type="paragraph" w:styleId="Normal" w:default="1">
                          <w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="exact"/></w:pPr>
                        </w:style></w:styles>
                        """);
        String joinedRows = """
                <w:tbl><w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="1200"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/><w:vMerge w:val="restart"/><w:hideMark/></w:tcPr>
                    %s</w:tc></w:tr>%s</w:tbl>
                """;
        String continuation = """
                <w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/><w:vMerge/><w:hideMark/></w:tcPr><w:p/></w:tc></w:tr>
                """;
        for (boolean hide : List.of(true, false)) {
            String body = joinedRows.formatted(para("A"), continuation.repeat(2)) + para("B");
            if (!hide) body = body.replace("<w:hideMark/>", "");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, markerStyles)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("B") - y.get("A") - (hide ? 60 : 36)) < .1, "合并行标记高度有误 " + y);
            }
        }
        // 每页能放四行。正文排完后，仍需为余下的空续行保留物理行高。
        String full = joinedRows.formatted(para("A"), continuation.repeat(8)) + para("B");
        try (var file = docs.pdf(DocxDocument.open(docs.input(full, "", "", Map.of(), PAGE, markerStyles)))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("A") && text(file, 2).isEmpty()
                    && text(file, 3).equals("B") && Math.abs(y.get("B") - y.get("A") - 20) < .1,
                    "空续行跨页后丢失或重复 " + y);
        }
        String paragraph = """
                <w:p><w:pPr><w:spacing w:line="400" w:lineRule="exact" w:before="100" w:after="60"/></w:pPr>
                  <w:r><w:t>X</w:t></w:r></w:p>
                """;
        String end = joinedRows.formatted(para("A") + paragraph, continuation.repeat(2))
                .replace("<w:hideMark/>", "") + para("B");
        try (var file = docs.pdf(DocxDocument.open(docs.input(end, "", "", Map.of(), PAGE, markerStyles)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 47) < .1, "应取合并起格末段的行高和段后距 " + y);
        }
        String partial = para("Cover").repeat(5) + """
                <w:tbl><w:tblGrid><w:gridCol w:w="1800"/><w:gridCol w:w="1800"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:vMerge w:val="restart"/></w:tcPr>%s</w:tc><w:tc>%s</w:tc></w:tr>
                  <w:tr><w:trPr>%s</w:trPr><w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc>
                    <w:tc>%s</w:tc></w:tr>
                </w:tbl>
                """;
        for (boolean keep : List.of(false, true)) {
            String body = partial.formatted(para("Key"), para("A"), keep ? "<w:cantSplit/>" : "",
                    para("B") + para("C") + para("D"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                var first = text(file, 1);
                var next = text(file, 2);
                require(file.getNumberOfPages() == 2 && first.endsWith(keep ? "KeyA" : "KeyABC")
                        && next.equals(keep ? "BCD" : "D"), "合并区内的普通格拆行错误 " + first + " / " + next);
            }
        }
        // 两格同起，跨两行的五行正文也给跨三行的四行正文留足高度。交换两列不应改变表高。
        String start = "<w:tc><w:tcPr><w:vMerge w:val=\"restart\"/></w:tcPr>";
        String longer = start + para("H") + para("L").repeat(3) + "</w:tc>";
        String shorter = start + para("K") + para("S").repeat(4) + "</w:tc>";
        String follow = "<w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc>";
        String tail = "<w:tc>" + para("N") + "</w:tc>";
        for (boolean reverse : List.of(false, true)) {
            String nested = """
                    <w:tbl><w:tblGrid><w:gridCol w:w="1800"/><w:gridCol w:w="1800"/></w:tblGrid>
                      <w:tr><w:trPr><w:trHeight w:val="240" w:hRule="exact"/></w:trPr>%s</w:tr>
                      <w:tr>%s</w:tr>
                      <w:tr>%s</w:tr>
                    </w:tbl>
                    """.formatted(reverse ? shorter + longer : longer + shorter, follow.repeat(2),
                    reverse ? tail + follow : follow + tail) + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(nested)))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && y.get("H").equals(y.get("K"))
                                && Math.abs(y.get("N") - y.get("H") - 60) < .1f
                                && Math.abs(y.get("Z") - y.get("H") - 72) < .1f,
                        "合并格已共用的行高不能重复累加 " + y);
            }
        }
    }

    // 旧版不拆行表可以借用空白下页边距。右侧签名能与居中页码并排，撞字、撞线均须退回分页。
    private void rowAtFooter() throws IOException {
        String refs = rel("f", "footer", "footer.xml") + rel("s1", "settings", "settings.xml");
        String page = """
                <w:footerReference w:type="default" r:id="f"/>
                <w:pgSz w:w="10000" w:h="8600"/>
                <w:pgMar w:top="1000" w:bottom="1600" w:left="1000" w:right="1000" w:header="360" w:footer="500"/>
                """;
        String line = """
                <w:p><w:pPr><w:jc w:val="%s"/><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr>
                <w:r><w:t>%s</w:t></w:r></w:p>
                """;
        String field = "<w:fldSimple w:instr=\" PAGE \"><w:r><w:t>9</w:t></w:r></w:fldSimple>";
        String footer = "<w:ftr xmlns:w=\"" + W + "\">"
                + line.formatted("center", 400, "F").replace("</w:p>", field + "</w:p>") + "</w:ftr>";
        String table = """
                <w:tbl><w:tblPr><w:tblW w:w="8000" w:type="dxa"/><w:tblLayout w:type="fixed"/>%s</w:tblPr>
                <w:tblGrid><w:gridCol w:w="8000"/></w:tblGrid>%s</w:tbl>
                """;
        String border = "<w:tblBorders><w:bottom w:val=\"single\" w:sz=\"8\"/></w:tblBorders>";
        String keep = "<w:cantSplit/>";
        String styles = LATIN_STYLES.replace("Calibri", "Arial").replace("\"18\"", "\"24\"");
        record End(int mode, String align, int blank, boolean frame, String rule, boolean whole) {}
        for (var last : List.of(new End(12, "right", 0, false, keep, true),
                new End(12, "center", 0, false, keep, false),
                new End(12, "right", 160, true, keep, true),
                new End(12, "center", 160, true, keep, false),
                new End(12, "right", 0, true, keep, false),
                new End(12, "right", 0, false, "", false),
                new End(15, "right", 160, true, keep, false))) {
            String data = line.formatted("center", 330, "A") + line.formatted("center", 3000, "B")
                    + line.formatted("center", 3260, "C") + line.formatted(last.align(), 400, "D")
                    + (last.blank() > 0 ? line.formatted("center", last.blank(), "") : "");
            String body = table.formatted(last.frame() ? border : "", row(last.rule(), data) + row(keep, para("Z")));
            byte[] settings = new String(MODERN, UTF_8).replace("\"15\"", "\"" + last.mode() + "\"").getBytes(UTF_8);
            var parts = Map.of("word/settings.xml", settings, "word/footer.xml", footer.getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", refs, parts, page, styles)))) {
                String first = text(file, 1), second = text(file, 2);
                require(file.getNumberOfPages() == 2 && first.contains("F1") && second.contains("F2")
                                && first.contains("D") == last.whole()
                                && (first + second).replaceAll("F[12]", "").equals("ABCDZ"),
                        "不拆行时应保护页脚且只绘制一次 " + last + " " + first + "/" + second);
            }
        }

        var old = new String(MODERN, UTF_8).replace("\"15\"", "\"12\"").getBytes(UTF_8);
        var start = line.formatted("center", 330, "A") + line.formatted("center", 3000, "B");
        // 借用版心下方的空白时，纸边前景线会盖住末字，同色背景线也会吞字。横向不相交的图仍可共存。
        String base = table.formatted("", row(keep, start + line.formatted("center", 3260, "C")
                + line.formatted("right", 400, "D")) + row(keep, para("Z")));
        String rule = """
                <w:pgBorders w:offsetFrom="page" w:display="firstPage" w:zOrder="%s">
                <w:bottom w:val="single" w:sz="%d" w:color="FF3333" w:space="31"/></w:pgBorders>
                """;
        String head = """
                <w:hdr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><w:p>%s</w:p></w:hdr>
                """;
        String square = rectangle(SQUARE_WRAP, 25, 50, 350)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"")
                .replace("<wp:posOffset>0", "<wp:posOffset>%d");
        // 8047 和 8048 缇分处版心投影边界两侧，图仍盖住伸入右页边距的末字。
        String extended = base.replace("<w:tblLayout", "<w:tblInd w:w=\"620\" w:type=\"dxa\"/><w:tblLayout");
        String above = square.replace(SQUARE_WRAP, "<wp:wrapTopAndBottom/>")
                .replace("distR=\"63500\"", "distL=\"30000\" distR=\"30000\"");
        record Mark(String body, String border, String picture, boolean clear) {}
        for (var mark : List.of(new Mark(base, rule.formatted("front", 96), "", false),
                new Mark(base, rule.formatted("front", 48), "", false), new Mark(base, rule.formatted("front", 8), "", true),
                new Mark(base, rule.formatted("back", 96).replace("FF3333", "000000"), "", false),
                new Mark(base, "", square.formatted(375 * 12700), false), new Mark(base, "", square.formatted(70 * 12700), true),
                new Mark(extended, "", above.formatted(8047 * 635), false),
                new Mark(extended, "", above.formatted(8048 * 635), false),
                new Mark(extended, "", above.formatted(8080 * 635), false))) {
            var files = Map.of("word/settings.xml", old, "word/footer.xml", footer.getBytes(UTF_8),
                    "word/header.xml", head.formatted(W, mark.picture()).getBytes(UTF_8));
            var links = refs + rel("h", "header", "header.xml");
            try (var file = docs.pdf(DocxDocument.open(docs.input(mark.body(), "<w:headerReference w:type=\"default\" r:id=\"h\"/>",
                    links, files, page + mark.border(), styles)))) {
                String first = text(file, 1), second = text(file, 2);
                require(file.getNumberOfPages() == 2 && first.contains("D") == mark.clear()
                                && (first + second).replaceAll("F[12]", "").equals("ABCDZ"),
                        "版心外的页边对象 " + mark + " " + first + "/" + second);
            }
        }

        // 固定页眉把可用窗口收窄到 A+B 的临界高度。单栏保留能容纳的首片，多栏仍按目标栏试排。
        record WindowCase(int top, String option, String first, String second) {}
        for (int mode : List.of(12, 15)) for (var test : List.of(
                new WindowCase(4329, "", "A", "B"), new WindowCase(4330, "", "AB", "CDZ"),
                new WindowCase(4331, "", "AB", "CDZ"), new WindowCase(6999, "", "AB", "CDZ"),
                new WindowCase(5600, "first", "AB", "CDZ"), new WindowCase(5600, "odd", "AB", "CDZ"),
                new WindowCase(6599, "lead", "H", "ABC"), new WindowCase(6600, "lead", "H", "ABCD"),
                new WindowCase(6601, "lead", "H", "ABCD"),
                new WindowCase(6800, "repeat", mode == 12 ? "H" : "HABCD", mode == 12 ? "HABCD" : "HZ"),
                new WindowCase(5600, "columns", "ABCDZ", ""), new WindowCase(5600, "outside", "AB", "CDZ"))) {
            boolean title = test.option().equals("first");
            boolean tall = test.top() == 6999;
            boolean repeat = test.option().equals("repeat");
            var lead = repeat || test.option().equals("lead") ?
                    row((repeat ? "<w:tblHeader/>" : "") + keep, line.formatted("center", 200, "H")) : "";
            String body = table.formatted("", lead + row(keep, start + line.formatted("center", tall ? 3260 : 1870, "C")
                    + line.formatted("right", 400, "D")) + row(keep, para("Z")));
            String sheet = "<w:headerReference w:type=\"" + (title ? "first" : "default") + "\" r:id=\"h\"/>"
                    + page + (title ? "<w:titlePg/>" : "");
            String shape = rectangle(SQUARE_WRAP, 100, 190, 0)
                    .replace("relativeFrom=\"paragraph\"><wp:posOffset>0", "relativeFrom=\"page\"><wp:posOffset>" + test.top() * 635);
            if (test.option().equals("outside")) {
                sheet = sheet.replace("w:w=\"10000\"", "w:w=\"11600\"").replace("w:left=\"1000\" w:right=\"1000\"",
                        "w:left=\"3000\" w:right=\"600\"");
                shape = shape.replace("relativeFrom=\"column\"><wp:posOffset>0</wp:posOffset>",
                        "relativeFrom=\"page\"><wp:align>outside</wp:align>");
            } else if (test.option().equals("columns")) {
                sheet = sheet.replace("w:w=\"10000\"", "w:w=\"18500\"") + "<w:cols w:num=\"2\" w:space=\"500\"/>";
            }
            String header = """
                    <w:hdr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                      xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><w:p>%s</w:p></w:hdr>
                    """.formatted(W, shape);
            String config = new String(MODERN, UTF_8).replace("\"15\"", "\"" + mode + "\"");
            if (test.option().equals("odd")) config = config.replace("<w:compat>", "<w:evenAndOddHeaders/><w:compat>");
            var parts = Map.of("word/header.xml", header.getBytes(UTF_8), "word/footer.xml", footer.getBytes(UTF_8),
                    "word/settings.xml", config.getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", refs + rel("h", "header", "header.xml"), parts, sheet, styles)))) {
                String first = text(file, 1).replace("F1", "");
                String second = text(file, 2).replace("F2", "");
                String third = file.getNumberOfPages() == 3 ? text(file, 3).replace("F3", "") : "";
                require(first.equals(test.first()) && second.equals(test.second()) && (first + second + third).replace("H", "").equals("ABCDZ"),
                        "固定页眉下的可用行片与可换栏反例 " + mode + " " + test + " " + first + "/" + second + "/" + third);
            }
        }

        // 方形图旁的表格可以借用环绕留白，不能借图形本体。
        for (int mode : List.of(12, 15)) for (int dist : List.of(0, 10)) {
            var header = rectangle(SQUARE_WRAP, 70, 100, 0)
                    .replace("distR=\"63500\"", "distR=\"" + dist * 12700 + "\"")
                    .replace("relativeFrom=\"paragraph\"><wp:posOffset>0", "relativeFrom=\"page\"><wp:posOffset>635000");
            var files = Map.of("word/settings.xml", new String(MODERN, UTF_8).replace("\"15\"", "\"" + mode + "\"").getBytes(UTF_8),
                    "word/header.xml", head.formatted(W, header).getBytes(UTF_8), "word/footer.xml", footer.getBytes(UTF_8));
            String body = table.replace("8000", "4000").formatted("<w:tblInd w:type=\"dxa\" w:w=\"-40\"/>", row(keep, para("P")));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "<w:headerReference w:type=\"default\" r:id=\"h\"/>",
                    refs + rel("h", "header", "header.xml"), files, page, styles)))) {
                float x = positions(file).get("P"), y = positions(file, true).get("P");
                require(dist == 0 ? x < 60 && y > 150 : x > 120 && y < 80,
                        "页眉方形图与负缩进表格 " + mode + "/" + dist + " " + x + "/" + y);
            }
        }

        // 固定图上 40 磅，图下 225 磅。上窗放不下首行时，下窗仍可容纳 A、B 和 B 的脚注。
        String fixed = rectangle(SQUARE_WRAP, 400, 35, 0)
                .replace("relativeFrom=\"paragraph\"><wp:posOffset>0", "relativeFrom=\"page\"><wp:posOffset>1143000");
        String note = "<w:footnotes xmlns:w=\"" + W + "\"><w:footnote w:id=\"1\"><w:p><w:r><w:footnoteRef/>"
                + "<w:t>NOTE</w:t></w:r></w:p></w:footnote></w:footnotes>";
        for (int mode : List.of(12, 15)) for (int h : List.of(799, 800, 801)) {
            String data = line.formatted("center", h, "A") + line.formatted("center", 2200, "B")
                    .replace("</w:r>", "<w:footnoteReference w:id=\"1\"/></w:r>")
                    + line.formatted("center", 3400 - h, "C");
            var files = Map.of("word/settings.xml", mode == 12 ? old : MODERN, "word/footnotes.xml", note.getBytes(UTF_8),
                    "word/header.xml", head.formatted(W, fixed).getBytes(UTF_8), "word/footer.xml", footer.getBytes(UTF_8));
            String links = refs + rel("h", "header", "header.xml") + rel("n", "footnotes", "footnotes.xml");
            String body = table.formatted("", row(keep, data) + row(keep, para("Z")));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "<w:headerReference w:type=\"default\" r:id=\"h\"/>",
                    links, files, page, styles)))) {
                String summary = text(file, 1) + "/" + text(file, 2);
                if (file.getNumberOfPages() == 3) summary += "/" + text(file, 3);
                String expected = h <= 800 ? "F1A/F2B11NOTE/F3CZ" : "F1AB11NOTE/F2CZ";
                require(file.getNumberOfPages() == (h <= 800 ? 3 : 2) && summary.equals(expected),
                        "重复页眉的可放首片与脚注 " + mode + "/" + h + " " + summary);
            }
        }

        // 上窗能接纳 A。遇到延伸到栏底的第二幅页眉图时，不能丢失已取得的上窗。
        String low = rectangle(SQUARE_WRAP, 400, 65, 0)
                .replace("relativeFrom=\"paragraph\"><wp:posOffset>0", "relativeFrom=\"page\"><wp:posOffset>3619500");
        var stacked = Map.of("word/settings.xml", MODERN, "word/footer.xml", footer.getBytes(UTF_8),
                "word/header.xml", head.formatted(W, fixed + low).getBytes(UTF_8));
        String early = line.formatted("center", 800, "A") + line.formatted("center", 2200, "B")
                + line.formatted("center", 2600, "C");
        String content = table.formatted("", row(keep, early) + row(keep, para("Z")));
        try (var file = docs.pdf(DocxDocument.open(docs.input(content, "<w:headerReference w:type=\"default\" r:id=\"h\"/>",
                refs + rel("h", "header", "header.xml"), stacked, page, styles)))) {
            String summary = text(file, 1) + "/" + text(file, 2) + "/" + text(file, 3);
            require(file.getNumberOfPages() == 3 && summary.equals("F1A/F2B/F3CZ"), "双页眉图下的表格顺序 " + file.getNumberOfPages() + " " + summary);
        }

        // 没有页脚也要检查纸底。下沉 3 磅的文字在 30 和 31 缇间越过纸边。
        var noFooter = page.substring(page.indexOf("<w:pgSz"));
        for (int gap : new int[]{29, 30, 31, 32}) {
            String data = start + line.formatted("center", 3870 - gap, "C")
                    + line.formatted("right", 400, "Dggy").replace("<w:r>", "<w:r><w:rPr><w:position w:val=\"-6\"/></w:rPr>");
            String body = table.formatted("", row(keep, data) + row(keep, para("Z")));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("s1", "settings", "settings.xml"),
                    Map.of("word/settings.xml", old), noFooter, styles)))) {
                String first = text(file, 1), second = text(file, 2);
                require(file.getNumberOfPages() == 2 && first.contains("D") == (gap >= 31)
                                && (first + second).equals("ABCDggyZ"),
                        "无页脚时也要保护纸底 " + gap + " " + first + "/" + second);
            }
        }

        // 文字在右边，内表的上边或共边仍可能碰到居中的动态页码。
        record Cross(String edge, int extra, boolean clear) {}
        var parts = Map.of("word/settings.xml", old, "word/footer.xml", footer.getBytes(UTF_8));
        for (var cross : List.of(new Cross("top", 428, false), new Cross("top", 429, true),
                new Cross("insideH", -120, true), new Cross("insideH", 20, false))) {
            var stroke = "<w:tblBorders><w:" + cross.edge() + " w:val=\"single\" w:sz=\"16\"/></w:tblBorders>";
            boolean top = cross.edge().equals("top");
            var rows = top ? row(keep, line.formatted("right", 360, "D"))
                    : row("", line.formatted("right", 260, "D")) + row("", line.formatted("right", 260, "E"));
            String data = start + line.formatted("center", 3260 + cross.extra(), "C")
                    + table.replace("8000", "7740").formatted(stroke, rows) + line.formatted("center", 70, "");
            String body = table.formatted("", row(keep, data) + row(keep, para("Z")));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", refs, parts, page, styles)))) {
                String first = text(file, 1), second = text(file, 2);
                require(file.getNumberOfPages() == 2 && first.contains("F1") && second.contains("F2")
                                && first.contains("D") == cross.clear()
                                && (first + second).replaceAll("F[12]", "").equals(top ? "ABCDZ" : "ABCDEZ"),
                        "内表笔触与动态页码 " + cross + " " + first + "/" + second);
            }
        }

        // 小号页码能落在双线中间。两条笔画分别与它相交时都必须重新分页。
        String small = "<w:ftr xmlns:w=\"" + W + "\">" + line.formatted("center", 400, "F")
                .replace("<w:r>", "<w:r><w:rPr><w:sz w:val=\"12\"/></w:rPr>") + "</w:ftr>";
        for (int shift : new int[]{180, 200, 240}) {
            var doubleLine = "<w:tblBorders><w:top w:val=\"double\" w:sz=\"48\"/></w:tblBorders>";
            String data = start + line.formatted("center", 3260 + shift, "C")
                    + table.replace("8000", "7740").formatted(doubleLine, row(keep, line.formatted("right", 360, "D")))
                    + line.formatted("center", 70, "");
            String body = table.formatted("", row(keep, data) + row(keep, para("Z")));
            var files = Map.of("word/settings.xml", old, "word/footer.xml", small.getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", refs, files, page, styles)))) {
                String first = text(file, 1), second = text(file, 2);
                require(file.getNumberOfPages() == 2 && first.contains("D") == (shift == 200)
                                && (first + second).replace("F", "").equals("ABCDZ"),
                        "双线与小号页脚 " + shift + " " + first + "/" + second);
            }
        }
    }

    private void reducedBodyRow() throws IOException {
        rowAtFooter();
        String page = PAGE.replace("w:header=\"0\"", "w:header=\"240\"").replace("w:footer=\"0\"", "w:footer=\"240\"");
        String refs = "<w:headerReference w:type=\"default\" r:id=\"h\"/><w:footerReference w:type=\"default\" r:id=\"f\"/>";
        String rels = rel("h", "header", "header.xml") + rel("f", "footer", "footer.xml") + rel("s1", "settings", "settings.xml");
        var parts = Map.of("word/header.xml", ("<w:hdr xmlns:w=\"" + W + "\"><w:p/></w:hdr>").getBytes(UTF_8),
                "word/footer.xml", ("<w:ftr xmlns:w=\"" + W + "\"><w:p/></w:ftr>").getBytes(UTF_8),
                "word/settings.xml", new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8));
        String table = """
                <w:tbl><w:tblPr><w:tblBorders><w:top w:val="single" w:sz="4"/>
                <w:bottom w:val="single" w:sz="4" w:color="185CA8"/></w:tblBorders>
                <w:tblLayout w:type="fixed"/></w:tblPr><w:tblGrid><w:gridCol w:w="3600"/></w:tblGrid>
                """ + row("<w:trHeight w:hRule=\"exact\" w:val=\"%d\"/>", "%s") + "</w:tbl>";
        // 版心 96 磅，空白页眉页脚各占 12 磅。原设高放得下时仍保留指定高度。
        for (int height : new int[]{1200, 1680}) {
            String body = table.formatted(height, para("A") + para("B"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, refs, rels, parts, page, STYLES)))) {
                var image = new PDFRenderer(file).renderImage(0, 8);
                int bottom = height == 1200 ? 84 * 8 + 2 : 96 * 8 - 2;
                require(text(file, 1).equals("AB") && Math.abs(positions(file, true).get("B") - 46.1f) < .2f
                                && (image.getRGB(200, bottom) & 0xffffff) == 0x185ca8,
                        "页眉页脚占高后应只收回固定行的空白 " + height + positions(file, true));
            }
        }
        // 首页和奇偶页都能改变下一页的版心。指定高度、文字和后续空白必须一起核对。
        String start = "<w:p><w:r><w:t>H</w:t><w:br w:type=\"page\"/></w:r></w:p>";
        String colored = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="3600"/></w:tblGrid>
                <w:tr><w:trPr><w:trHeight w:hRule="%s" w:val="1600"/></w:trPr>
                <w:tc><w:tcPr><w:shd w:fill="126599"/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """;
        for (int mode : List.of(14, 15)) for (boolean even : List.of(true, false)) {
            var options = new HashMap<>(parts);
            var settings = new String(MODERN, UTF_8).replace("\"15\"", "\"" + mode + "\"");
            if (even) settings = settings.replace("<w:compat>", "<w:evenAndOddHeaders/><w:compat>");
            options.put("word/settings.xml", settings.getBytes(UTF_8));
            for (boolean shrink : List.of(true, false)) for (String rule : List.of("atLeast", "exact")) {
                String type = even ? shrink ? "even" : "default" : shrink ? "default" : "first";
                String refsAt = refs.replace("default", type) + (even ? "" : "<w:titlePg/>");
                String sample = start + colored.formatted(rule, para("X"));
                try (var file = docs.pdf(DocxDocument.open(docs.input(sample, refsAt, rels, options, page, STYLES)))) {
                    int bottom = !shrink ? 92 : mode == 15 && rule.equals("exact") ? 104 : 96;
                    var image = new PDFRenderer(file).renderImage(1, 4);
                    require(text(file, 1).equals("H") && text(file, 2).equals("X")
                                    && (image.getRGB(200, 4 * bottom - 2) & 0xffffff) == 0x126599
                                    && (image.getRGB(200, 4 * bottom + 2) & 0xffffff) != 0x126599,
                            "整页行高应以目标页为准 " + mode + " " + type + " " + rule + " 期望底边 " + bottom);
                }
            }
        }
        String nested = table.formatted(1480, para("N")).replace("3600", "2400");
        for (boolean inner : List.of(false, true)) {
            String body = table.formatted(1680, para("A") + (inner ? nested : para("M").repeat(7)) + para("Z"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, refs, rels, parts, page, STYLES)))) {
                require(text(file, 1).equals(inner ? "A" : "AMMMM") && text(file, 2).equals(inner ? "N" : "MMMZ")
                                && (!inner || text(file, 3).equals("Z")),
                        "超高内容必须跨页保留首尾和嵌表 " + inner + text(file, 1) + "/" + text(file, 2));
            }
        }
        // 内表前有 12 磅正文。末行的字能放下，设高造成的尾部空白才允许回收。
        String innerTable = table.substring(0, table.indexOf("<w:tr>")).replace("3600", "2400")
                + row("<w:trHeight w:hRule=\"exact\" w:val=\"240\"/>", para("B"));
        for (int last : new int[]{1120, 1360, 2400}) {
            for (boolean longText : List.of(false, true)) {
                String end = (longText ? para("M").repeat(3) : "") + para("Z");
                String content = innerTable + row("<w:trHeight w:hRule=\"exact\" w:val=\"" + last + "\"/>", end)
                        + "</w:tbl><w:p/>";
                String body = table.formatted(1680, para("A") + content);
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, refs, rels, parts, page, STYLES)))) {
                    // 1360 缇可以整行移页。2400 缇超过整页，核算末行实际内容后再决定是否移页。
                    boolean same = (last == 1120 || last == 2400) && !longText;
                    String next = text(file, 2);
                    require(text(file, 1).equals(same ? "ABZ" : "AB")
                                    && next.equals(same ? "" : longText ? "MMMZ" : "Z")
                                    && (!same || Math.abs(positions(file, true).get("Z") - 58.1f) < .2f),
                            "固定行内表跨页时不能截断长内容或压缩原本放不下的内表 "
                                    + last + "/" + longText + " " + text(file, 1) + "/" + next + positions(file, true));
                }
            }
        }
        // 仅真实相交的环绕区要求内表让位。字符锚先定位图，避让后不能再随文字下移。
        record Probe(String wrap, String from, int x, int last, float a, float b, boolean same) {}
        for (var p : List.of(new Probe("<wp:wrapNone/>", "column", 60, 2400, 34.1f, 46.6f, true),
                new Probe(SQUARE_WRAP, "column", 0, 1120, 34.1f, 58.1f, false),
                new Probe(SQUARE_WRAP, "column", 140, 1120, 34.1f, 46.6f, true),
                new Probe("<wp:wrapTopAndBottom/>", "character", -4, 1120, 58.1f, 70.6f, false))) {
            String drawing = rectangle(p.wrap(), 16, 24, 0).replace("paragraph", "line")
                    .replace("column", p.from()).replaceFirst(">0</wp:posOffset>", ">" + p.x() * 12700 + "</wp:posOffset>");
            String body = table.formatted(1680, para("A").replace("</w:p>", drawing + "</w:p>") + innerTable
                    + row("<w:trHeight w:hRule=\"exact\" w:val=\"" + p.last() + "\"/>", para("Z")) + "</w:tbl><w:p/>");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, refs, rels, parts, page, STYLES)))) {
                var x = positions(file, false, 1);
                var y = positions(file, true, 1);
                var image = new PDFRenderer(file).renderImage(0, 4);
                require(text(file, 1).equals(p.same() ? "ABZ" : "AB") && text(file, 2).equals(p.same() ? "" : "Z")
                                && Math.abs(y.get("A") - p.a()) < .2f && Math.abs(y.get("B") - p.b()) < .2f
                                && (image.getRGB(4 * (20 + Math.max(0, p.x())), 4 * 30) & 0xffffff) == 0x126599,
                        "格内锚图和末行净空必须使用同一占区 " + p + " " + y);
                for (String letter : List.of("A", "B")) {
                    int[] mark = image.getRGB(Math.round(x.get(letter) * 4), Math.round(y.get(letter) * 4) - 32, 24, 32, null, 0, 24);
                    require(java.util.Arrays.stream(mark).anyMatch(rgb -> (rgb & 0xffffff) == 0),
                            "锚图覆盖文字 " + p + " " + letter);
                }
            }
        }
        // 同行页码变宽或收窄后，插入点和格内避让应与等值明文一致。
        record PageAnchor(String wrap, String cache, String value) {}
        for (var p : List.of(new PageAnchor("<wp:wrapTopAndBottom/>", "1", "10"), new PageAnchor(SQUARE_WRAP, "111", "9"))) {
            String drawing = rectangle(p.wrap(), 16, 24, 0).replace("paragraph", "line").replace("column", "character")
                    .replaceFirst(">0</wp:posOffset>", ">-50800</wp:posOffset>");
            String numbered = refs + "<w:pgNumType w:start=\"" + p.value() + "\"/>";
            String shape = table.formatted(1680, para("A").replace("</w:p>", "%s" + drawing + "</w:p>") + innerTable
                    + row("<w:trHeight w:hRule=\"exact\" w:val=\"2400\"/>", para("Z")) + "</w:tbl><w:p/>");
            String run = "<w:r><w:t>%s</w:t></w:r>";
            String field = "<w:fldSimple w:instr=\" PAGE \">" + run.formatted(p.cache()) + "</w:fldSimple>";
            String literal = shape.formatted(run.formatted(p.value()));
            try (var file = docs.pdf(DocxDocument.open(docs.input(shape.formatted(field), numbered, rels, parts, page, STYLES)));
                 var expected = docs.pdf(DocxDocument.open(docs.input(literal, numbered, rels, parts, page, STYLES)))) {
                var actual = new PDFRenderer(file).renderImage(0, 4);
                var target = new PDFRenderer(expected).renderImage(0, 4);
                require(text(file, 1).equals("A" + p.value() + "BZ") && positions(file, true).equals(positions(expected, true))
                                && Math.abs(positions(file).get("A") - positions(expected).get("A")) < .2f
                                && java.util.Arrays.equals(actual.getRGB(0, 120, 240, 1, null, 0, 240),
                                        target.getRGB(0, 120, 240, 1, null, 0, 240)),
                        "字符锚应使用本轮页码的实际位置 " + p + " " + positions(file));
            }
        }
        // 第一页页眉和页脚压缩了正文，下一页有完整的 96 磅可用，表格不得沿用上一页的 72 磅。
        String next = "<w:p><w:r><w:t>H</w:t><w:br w:type=\"page\"/></w:r></w:p>" + table.formatted(1600, para("X"));
        for (boolean first : List.of(false, true)) {
            var margins = new HashMap<>(parts);
            String selected = refs;
            if (first) selected = refs.replace("default", "first") + "<w:titlePg/>";
            else margins.put("word/settings.xml", new String(parts.get("word/settings.xml"), UTF_8)
                    .replace("<w:compat>", "<w:evenAndOddHeaders/><w:compat>").getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(next, selected, rels, margins, page, STYLES)))) {
                var image = new PDFRenderer(file).renderImage(1, 8);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("H") && text(file, 2).equals("X")
                                && (image.getRGB(200, 92 * 8 + 2) & 0xffffff) == 0x185ca8,
                        "页眉页脚切换后应保留放得下的原始行高 " + first + " " + file.getNumberOfPages() + " " + positions(file, true));
            }
        }
        String outside = table.formatted(2640, para("A"));
        rejects(() -> docs.pdf(DocxDocument.open(docs.input(outside, refs, rels, parts, page, STYLES))).close());
    }

    // 一栏恰放八行。不能仅为放下重复表头而强拆正文，取消重复只对本片生效。
    private void repeatedHeaderWrap() throws IOException {
        String page = PAGE.replace("4800", "9360").replace("w:h=\"2400\"", "w:h=\"2880\"");
        String columns = "<w:cols w:num=\"2\" w:space=\"240\"/>";
        String cell = "<w:tcPr><w:tcW w:type=\"dxa\" w:w=\"4140\"/></w:tcPr>";
        String grid = """
                <w:tbl><w:tblPr><w:tblW w:w="4140" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="4140"/></w:tblGrid>"""
                + row("<w:tblHeader/>", cell + para("H"));
        String table = grid + row("", cell + para("b").repeat(5) + para("g") + para("h")) + "</w:tbl>";
        String shape = rectangle("<wp:wrapTopAndBottom/>", 88, 24, 0)
                .replace("column", "page").replace("paragraph", "page")
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>3048000");
        for (int version : new int[]{14, 15}) {
            String setting = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + version + "\"");
            // 第二栏上缘 12 磅。表头与两行合计 36 磅。新版在恰好放下时留在图上。
            for (int twips : new int[]{240, 719, 959, 960, 961}) {
                String picture = shape
                        .replace("<wp:posOffset>0", "<wp:posOffset>" + twips * 635);
                String body = para("A").replace("</w:p>", picture + "</w:p>") + para("B").repeat(3)
                        + table + para("Z");
                var doc = docs.input(body, columns, rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", setting.getBytes(UTF_8)), page, STYLES);
                try (var file = docs.pdf(DocxDocument.open(doc))) {
                    var y = positions(file, true);
                    float expected = twips < (version == 15 ? 960 : 480) ? twips / 20f + 24 : 12;
                    require(file.getNumberOfPages() == 1 && positions(file).get("H") >= 240
                                    && Math.abs(y.get("H") - expected - 9.6f) < .2f && y.get("h") > y.get("g"),
                            "重复表头未按续栏实际障碍避让 " + version + " " + twips + " " + y);
                }
            }
        }
        // 现代版优先在图下放表头和首片。已有脚注或首片将带入的脚注可能使图下只够表头。
        String foot = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:type="separator" w:id="-1"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1"><w:p><w:r><w:footnoteRef/><w:t>q</w:t></w:r></w:p></w:footnote>
                </w:footnotes>
                """.formatted(W);
        String links = rel("n", "footnotes", "footnotes.xml") + rel("cfg", "settings", "settings.xml");
        StringBuilder lines = new StringBuilder();
        for (char c : "EFGKLMNOPQRSTabcdefgi".toCharArray()) lines.append(para(String.valueOf(c)));
        record Trial(int top, String call, String last, float header) {}
        for (var trial : List.of(new Trial(1200, "F", "K", 93.6f), new Trial(1439, "F", "M", 21.6f),
                new Trial(1440, "F", "N", 21.6f), new Trial(1441, "F", "N", 21.6f),
                new Trial(1440, "K", "N", 21.6f), new Trial(1440, "H", "N", 21.6f))) {
            String picture = shape.replace("<wp:posOffset>0", "<wp:posOffset>" + trial.top() * 635);
            String mark = ">" + trial.call() + "</w:t>";
            String rows = (grid + row("", cell + lines) + "</w:tbl>")
                    .replace(mark, mark + "<w:footnoteReference w:id=\"1\"/>");
            String body = para("A").replace("</w:p>", picture + "</w:p>") + para("B").repeat(3) + rows + para("Z");
            var doc = docs.input(body, columns, links, Map.of("word/settings.xml", MODERN,
                    "word/footnotes.xml", foot.getBytes(UTF_8)), page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true, 1);
                require(file.getNumberOfPages() == 2 && Math.abs(y.get("H") - trial.header()) < .2f
                                && y.containsKey(trial.last()) && !y.containsKey(String.valueOf((char) (trial.last().charAt(0) + 1)))
                                && y.containsKey("q") && !text(file, 2).contains("q") && text(file, 2).endsWith("iZ")
                                && file.getPage(0).getAnnotations().size() == (trial.call().equals("H") ? 2 : 1),
                        "重复表头与脚注首片应共用净空 " + trial + " " + y);
            }
        }
        // 图压到栏底时，Word 会让图遮住第二条脚注。检查引用和可见性，不固定后续页数。
        String low = shape.replace("<wp:posOffset>0", "<wp:posOffset>" + 2160 * 635);
        String marked = (grid + row("", cell + lines + para("j")) + "</w:tbl>")
                .replace(">K</w:t>", ">K</w:t><w:footnoteReference w:id=\"1\"/>")
                .replace(">N</w:t>", ">N</w:t><w:footnoteReference w:id=\"2\"/>");
        String notes = foot.replace("</w:footnotes>", """
                <w:footnote w:id="2"><w:p><w:r><w:footnoteRef/><w:t>r</w:t></w:r></w:p></w:footnote></w:footnotes>
                """);
        var source = docs.input(para("A").replace("</w:p>", low + "</w:p>") + para("B").repeat(3) + marked + para("Z"),
                columns, links, Map.of("word/settings.xml", MODERN, "word/footnotes.xml", notes.getBytes(UTF_8)), page, STYLES);
        try (var file = docs.pdf(DocxDocument.open(source))) {
            int calls = 0;
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < file.getNumberOfPages(); i++) {
                calls += file.getPage(i).getAnnotations().size();
                text.append(text(file, i + 1));
            }
            var x = positions(file, false, 1);
            var y = positions(file, true, 1);
            require(calls == 2 && text.indexOf("q") >= 0 && text.indexOf("r") >= 0
                            && (!x.containsKey("r") || x.get("r") < 240 || x.get("r") >= 328 || y.get("r") < 108),
                    "图上续行不能让第二条脚注隐藏在图后 " + text + " " + x + " " + y);
        }
    }

    private void repeatedHeaderSpace() throws IOException {
        repeatedHeaderWrap();
        String start = "<w:tbl><w:tblGrid><w:gridCol w:w=\"1900\"/></w:tblGrid>"
                + row("<w:tblHeader/><w:cantSplit/>", para("H").repeat(2));
        String end = row("", para("W")) + row("", para("X")) + "</w:tbl>" + para("Z");
        for (int count : new int[]{6, 7, 9}) {
            String body = start + row("<w:cantSplit/>", para("A").repeat(count)) + end;
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                String[] expected = switch (count) {
                    case 6 -> new String[]{"HHAAAAAA", "HHWXZ"};
                    case 7 -> new String[]{"HH", "AAAAAAAW", "HHXZ"};
                    default -> new String[]{"HH", "AAAAAAAA", "HHAWXZ"};
                };
                require(file.getNumberOfPages() == expected.length, "重复表头首片页数 " + count);
                for (int n = 0; n < expected.length; n++)
                    require(text(file, n + 1).equals(expected[n]), "重复表头与整行的取舍 " + count + "/" + (n + 1));
            }
        }
        try (var file = docs.pdf(DocxDocument.open(docs.modern(start + row("", para("A").repeat(7)) + end)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("HHAAAAAA")
                    && text(file, 2).equals("HHAWXZ"), "可正常拆分的表格应保留表头");
        }
        // 格距 1 磅，表上框 2 磅。新行保留原格距，拆开的续行在格内另留一笔外框。
        String framed = start.replace("<w:tbl>", """
                <w:tbl><w:tblPr><w:tblCellSpacing w:type="dxa" w:w="20"/>
                <w:tblBorders><w:top w:val="single" w:sz="16"/><w:insideH w:val="single" w:sz="4"/>
                <w:bottom w:val="single" w:sz="4"/></w:tblBorders></w:tblPr>""");
        for (int count : new int[]{5, 7}) {
            var xml = framed + row("", para("A").repeat(count)) + end;
            try (var file = docs.pdf(DocxDocument.open(docs.modern(xml)))) {
                var y = positions(file, true, 2);
                require(Math.abs(y.get(count == 5 ? "W" : "A") - y.get("H") - (count == 5 ? 15 : 29)) < .1f,
                        "续页表头与独立格框高度重复或遗漏 " + y);
            }
        }
    }

    private void mergedHeaderRows() throws IOException {
        String table = "<w:tbl><w:tblGrid>" + "<w:gridCol w:w=\"1100\"/>".repeat(3) + "</w:tblGrid>";
        String empty = "<w:tc><w:p/></w:tc>";
        String start = "<w:tc><w:tcPr><w:vMerge w:val=\"restart\"/></w:tcPr><w:p/></w:tc>";
        String next = "<w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc>";
        String line = "<w:tr><w:trPr>%s</w:trPr>%s<w:tc>%s</w:tc></w:tr>";
        // 表头中的合并格连到第二行，第二行再连到第三行。仅在正文开始的合并不扩大表头。
        for (boolean linked : List.of(false, true)) {
            var xml = table + line.formatted("<w:tblHeader/>", (linked ? start : empty) + empty, para("A"))
                    + line.formatted("<w:tblHeader w:val=\"0\"/>", (linked ? next : empty) + start, para("B"))
                    + line.formatted("", empty + next, para("C"))
                    + line.formatted("", empty + empty, para("D")).repeat(7) + "</w:tbl>";
            var doc = DocxDocument.open(docs.modern(xml));
            try (var pdf = docs.pdf(doc)) {
                require(pdf.getNumberOfPages() == 2 && text(pdf, 1).equals("ABCDDDDD")
                                && text(pdf, 2).equals(linked ? "ABCDD" : "ADD"), "重复范围必须覆盖整个表头合并区");
            }
        }

        // 空栏高 96 磅。七个 13 磅表头行后还剩 5 磅，续页首行仍需完整 13 磅。
        String head = "<w:trHeight w:val=\"260\" w:hRule=\"exact\"/><w:tblHeader/>";
        var body = new StringBuilder(table);
        for (char c = 'A'; c <= 'I'; c++)
            body.append(line.formatted(head, (c == 'A' ? start : next) + empty, para(String.valueOf(c))));
        body.append(line.formatted("", empty + empty, para("J"))).append("</w:tbl>");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(body.toString())))) {
            var y = positions(file, true, 2);
            require(file.getNumberOfPages() == 2 && text(file, 2).equals("HIJ")
                            && Math.abs(y.get("I") - y.get("H") - 13) < .1f,
                    "整组表头高于一栏时应优先按实际行界分片 " + y);
        }
    }

    private void mergedRowLinks() throws IOException {
        // 96 磅版心，前缀和 A、B 能放下，C 需翻页。跨行合并不改变每行独立的同页约束。
        String table = """
                <w:tbl><w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="1200"/></w:tblGrid>
                  <w:tr><w:trPr><w:cantSplit/><w:trHeight w:val="360"/></w:trPr>
                  <w:tc><w:tcPr><w:vMerge w:val="restart"/></w:tcPr><w:p><w:pPr>%s</w:pPr></w:p></w:tc><w:tc>%s</w:tc></w:tr>
                  <w:tr><w:trPr><w:cantSplit/><w:trHeight w:val="360"/></w:trPr>
                  <w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p><w:pPr>%s</w:pPr></w:p></w:tc>
                  <w:tc><w:p><w:pPr>%s</w:pPr><w:r><w:t>B</w:t></w:r></w:p></w:tc></w:tr>
                  <w:tr><w:trPr><w:trHeight w:val="360"/></w:trPr><w:tc>%s</w:tc><w:tc><w:p/></w:tc></w:tr>
                </w:tbl>
                """;
        String link = "<w:keepNext/>";
        for (boolean current : List.of(false, true)) {
            for (String mode : List.of("right", "tail", "whole", "break")) {
                String first = mode.equals("whole") ? link : "";
                String left = mode.equals("right") ? "" : mode.equals("break") ? "<w:pageBreakBefore/>" : link;
                String right = mode.equals("right") ? link : "";
                String body = para("P").repeat(4) + table.formatted(first, para("A"), left, right, para("C"));
                try (var file = docs.pdf(DocxDocument.open(current ? docs.modern(body) : docs.input(body, "", "", Map.of())))) {
                    String end = mode.equals("whole") ? "ABC" : mode.equals("right") ? "C" : "BC";
                    require(file.getNumberOfPages() == 2 && text(file, 2).equals(end)
                                    && (text(file, 1) + text(file, 2)).equals("PPPPABC"),
                            "纵向合并续格首段控制所在物理行，首格以外不应带动整行 " + mode + current);
                }
            }
            // 每行 25 磅，整条同页链为 100 磅。先从新页起排，再在第三行后放开连接。
            StringBuilder chain = new StringBuilder(table.substring(0, table.indexOf("<w:tr>")));
            for (String label : List.of("A", "B", "C", "D")) {
                String merge = label.equals("A") ? "<w:vMerge w:val=\"restart\"/>" : "<w:vMerge/>";
                chain.append("<w:tr><w:trPr><w:cantSplit/><w:trHeight w:hRule=\"exact\" w:val=\"500\"/>")
                        .append("</w:trPr><w:tc><w:tcPr>").append(merge).append("</w:tcPr><w:p><w:pPr>")
                        .append(link).append("</w:pPr></w:p></w:tc><w:tc>").append(para(label)).append("</w:tc></w:tr>");
            }
            String overflow = para("P") + chain + "</w:tbl>";
            try (var file = docs.pdf(DocxDocument.open(current ? docs.modern(overflow) : docs.input(overflow, "", "", Map.of())))) {
                require(file.getNumberOfPages() == 3 && text(file, 1).equals("P") && text(file, 2).equals("ABC")
                                && text(file, 3).equals("D"), "过高的纵向合并同页链应在空栏内拆开 " + current);
            }
        }
    }

    private void linkedTableEntries() throws IOException {
        String keep = "<w:keepNext/>", head = "<w:tblHeader/><w:cantSplit/>";
        String fixed = "<w:cantSplit/><w:trHeight w:hRule=\"exact\" w:val=\"%d\"/>";
        String table = "<w:tbl><w:tblPr><w:tblW w:type=\"dxa\" w:w=\"1440\"/><w:jc w:val=\"center\"/>"
                + "</w:tblPr><w:tblGrid><w:gridCol w:w=\"1440\"/></w:tblGrid>";
        String title = paragraphLines("H", 1, keep);
        String a = table + row(head, para("A")), b = paragraphLines("B", 1, keep);
        String first = a + row("", b) + "</w:tbl>";
        String middle = paragraphLines("K", 1, keep);
        String c = table + row(head, para("C")), end = "</w:tbl>" + para("Z");
        String second = c + row("", para("D")) + end;
        // 版心 1920 缇。H、AB、K 和 CD 整组或仅前四行恰好放下，分别核对两个断点。
        for (int delta : List.of(-1, 0, 1)) {
            String all = first + middle + c + row(fixed.formatted(720 + delta), para("D")) + end;
            boolean fits = delta <= 0;
            try (var file = docs.pdf(DocxDocument.open(docs.modern(title + all)))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).equals(fits ? "HABKCD" : "HABK")
                                && text(file, 2).equals(fits ? "Z" : "CDZ"),
                        "本栏已接纳标题，下一张表应另按剩余空间试放 " + delta);
            }
            String local = title + a + row(fixed.formatted(1200 + delta), b) + "</w:tbl>" + middle + second;
            try (var file = docs.pdf(DocxDocument.open(docs.modern(local)))) {
                require(file.getNumberOfPages() == (fits ? 2 : 3) && text(file, 1).equals(fits ? "HABK" : "H")
                                && (fits || text(file, 2).equals("ABK")) && text(file, fits ? 2 : 3).equals("CDZ"),
                        "首表仍需容纳自身末行相连的首段 " + delta);
            }
        }
        String linked = first + middle + c + row("<w:cantSplit/>", para("D").repeat(5)) + end;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("P") + linked)))) {
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("P") && text(file, 2).equals("ABK")
                            && text(file, 3).equals("CDDDDDZ"), "未接纳组首时必须先按整链换页");
        }
        String soft = title + first + middle + c + row("", para("D").repeat(5)) + end;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(soft)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("HABKCDDD") && text(file, 2).equals("CDDZ"),
                    "后表可拆行时先接纳首片，续页仍重复表头");
        }
        String whole = keep + "<w:keepLines/>";
        String grouped = title + first + paragraphLines("K", 4, whole) + paragraphLines("V", 2, whole) + second;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(grouped)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("HABKKKK") && text(file, 2).equals("VVCDZ"),
                    "两表之间允许断在标题段前，保留段内同页");
        }
        String longTitle = paragraphLines("S", 17, whole) + first + middle + second;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(longTitle)))) {
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("S".repeat(8))
                            && text(file, 2).equals("S".repeat(8)) && text(file, 3).equals("SABKCDZ"),
                    "过长段只在段首重验，续行不能重新合拢后缀");
        }
        String note = "<w:footnotes xmlns:w=\"" + W + "\"><w:footnote w:id=\"1\">" + para("N")
                + "</w:footnote></w:footnotes>";
        String links = rel("f", "footnotes", "footnotes.xml") + rel("c", "settings", "settings.xml");
        var parts = Map.of("word/footnotes.xml", note.getBytes(UTF_8), "word/settings.xml", MODERN);
        for (String mark : List.of("H", "D")) {
            String content = title + first + middle + c + row("<w:cantSplit/>", para("D").repeat(4)) + end;
            content = content.replaceFirst(mark + "</w:t>", mark + "</w:t><w:footnoteReference w:id=\"1\"/>");
            try (var file = docs.pdf(DocxDocument.open(docs.input(content, "", links, parts)))) {
                boolean early = mark.equals("H");
                int page = early ? 0 : 1;
                var calls = file.getPage(page).getAnnotations();
                require(file.getNumberOfPages() == 2 && text(file, 1).equals(early ? "H1ABKN" : "HABK")
                                && text(file, 2).equals(early ? "CDDDDZ" : "CD1DDDZN")
                                && calls.size() == 1 && ((PDAnnotationLink) Lists.first(calls)).getDestination()
                                instanceof PDPageDestination dest && dest.retrievePageNumber() == page,
                        "两表的既有与后续引用分别随实际接纳的正文落页 " + mark);
            }
        }
        // H 先在空栏接纳，AB 和相连的两行 V 一共还需 960 缇。页边图自
        // 1440 缇起盖住栏底，先扣注再取交集，不能从图顶再扣一次注高。
        String header = """
                <w:hdr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><w:p>%s</w:p></w:hdr>
                """;
        String page = "<w:headerReference w:type=\"first\" r:id=\"h\"/>" + PAGE + "<w:titlePg/>";
        String twoLines = paragraphLines("V", 2, whole);
        for (int edge : List.of(1439, 1440, 1441)) {
            String picture = rectangle(SQUARE_WRAP, 216, 75, 0)
                    .replace("distR=\"63500\"", "distR=\"0\"")
                    .replace("relativeFrom=\"paragraph\"><wp:posOffset>0", "relativeFrom=\"page\"><wp:posOffset>" + edge * 635);
            var files = new HashMap<>(parts);
            files.put("word/header.xml", header.formatted(W, picture).getBytes(UTF_8));
            for (boolean cited : List.of(false, true)) {
                String rows = cited ? first.replace("B</w:t>", "B</w:t><w:footnoteReference w:id=\"1\"/>") : first;
                String content = title + rows + twoLines + second;
                var doc = docs.input(content, "", links + rel("h", "header", "header.xml"), files, page, STYLES);
                try (var file = docs.pdf(DocxDocument.open(doc))) {
                    String visible = edge < 1440 ? "H" : cited ? "HAB1VVN" : "HABVV";
                    String tail = edge >= 1440 ? "CDZ" : cited ? "AB1VVCDN" : "ABVVCDZ";
                    require(text(file, 1).equals(visible) && text(file, 2).equals(tail)
                                    && (cited && edge < 1440 ? file.getNumberOfPages() == 3 && text(file, 3).equals("Z")
                                    : file.getNumberOfPages() == 2),
                            "表后正文应与页边障碍、当前引用共用净空 " + edge + "/" + cited);
                }
            }
        }
        // 显式行间同页，不使用会独立触发重复表头分页的 tblHeader。
        String paper = PAGE.replace("4800", "9000");
        String boundary = "<w:p><w:pPr><w:sectPr>" + paper + "<w:cols w:num=\"2\" w:space=\"240\"/>"
                + "</w:sectPr></w:pPr><w:r><w:t>Y</w:t></w:r></w:p>" + para("Z");
        String rows = table + row("", paragraphLines("A", 1, keep)) + row("", b) + "</w:tbl>" + middle
                + table + row("", paragraphLines("C", 1, keep)) + row("", para("D")) + "</w:tbl>";
        for (int lines : List.of(8, 9)) {
            String content = paragraphLines("S", lines, whole) + rows + boundary;
            var doc = docs.input(content, "<w:type w:val=\"continuous\"/>", links, parts, paper, STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("S".repeat(lines) + "ABKCDY")
                                && text(file, 2).equals("Z") && x.get("A") > 200 && (x.get("S") > 200) == (lines == 9),
                        "均栏须先容纳恰好占满整栏的标题，过长时从余文续排 " + lines + " " + x);
            }
        }
    }

    private void anchoredCellBottom() throws IOException {
        // 版心高 96 磅。格内先排 48 磅，锚点偏移 12 磅、实框 24 磅。边界以效果下沿计，
        // 不把下绕排距离也强加给首行。锚点所在行和图只能出现在一个片段中。
        String top = "<wp:wrapTopAndBottom/>";
        String effect = "<wp:effectExtent l=\"0\" t=\"0\" r=\"0\" b=\"25400\"/>" + top;
        String anchor = rectangle("%s", 60, 24, 12)
                .replaceFirst(">0</wp:posOffset>", ">1524000</wp:posOffset>")
                .replace("<wp:anchor", "<wp:anchor layoutInCell=\"1\" distB=\"45720\"")
                .replace("</wps:wsp>", "<wps:txbx><w:txbxContent>" + para("X") + "</w:txbxContent></wps:txbx></wps:wsp>");
        record Case(String wrap, int room, String axis, boolean moved) {}
        for (var test : List.of(new Case(top, 719, "paragraph", true),
                new Case(top, 720, "paragraph", false), new Case(top, 721, "paragraph", false),
                new Case(effect, 759, "paragraph", true), new Case(effect, 760, "paragraph", false),
                new Case(SQUARE_WRAP, 650, "paragraph", true), new Case(top, 650, "line", true),
                new Case("<wp:wrapNone/>", 650, "paragraph", false))) {
            String lead = paragraphLines("P", 1, "<w:spacing w:line=\"" + (960 - test.room())
                    + "\" w:lineRule=\"exact\"/>");
            String box = anchor.formatted(test.wrap()).replace("paragraph", test.axis());
            String cell = para("A").repeat(4) + para("B").replace("</w:p>", box + "</w:p>") + para("D").repeat(3);
            String body = lead + "<w:tbl><w:tblGrid><w:gridCol w:w=\"3960\"/></w:tblGrid>" + row("", cell) + "</w:tbl>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                String first = text(file, 1), second = text(file, 2);
                String placed = test.moved() ? second : first;
                String all = first + second;
                require(file.getNumberOfPages() == 2 && placed.contains("B") && placed.contains("X")
                                && all.replaceFirst("X", "").equals("PAAAABDDD"),
                        "格内浮框和锚点未同片或重复输出 " + test + " " + first + "/" + second);
                // 分片边框可能恰好裁掉可提取的文字，另查文本框内部实色。
                int page = test.moved() ? 2 : 1;
                var image = new PDFRenderer(file).renderImage(page - 1, 2);
                float x = positions(file, false, page).get("X") + 30;
                float y = positions(file, true, page).get("X") + 6;
                require((image.getRGB(Math.round(2 * x), Math.round(2 * y)) & 0xffffff) == 0x126599,
                        "格内浮框已定位但被裁掉 " + test + " " + x + "/" + y);
            }
        }

        // 行锚上沿进入前一行，下沿仍有 20 磅需要本片容纳。单独核实图身触底的边界。
        for (String axis : List.of("line", "paragraph")) for (int room : List.of(399, 400, 401)) {
            String lead = paragraphLines("P", 1, "<w:spacing w:line=\"" + (960 - room) + "\" w:lineRule=\"exact\"/>");
            String above = anchor.formatted(SQUARE_WRAP).replace("paragraph", axis).replace("distB=\"45720\"", "distB=\"0\"")
                    .replace(">152400</wp:posOffset>", ">-50800</wp:posOffset>");
            String cell = para("A").repeat(4) + para("B").replace("</w:p>", above + "</w:p>") + para("D").repeat(3);
            // 固定净宽留出侧文。自动窄表会把锚行挤到图下，不能按相同的净空判断。
            String body = lead + "<w:tbl><w:tblPr><w:tblW w:type=\"dxa\" w:w=\"3960\"/><w:tblLayout w:type=\"fixed\"/></w:tblPr>"
                    + "<w:tblGrid><w:gridCol w:w=\"3960\"/></w:tblGrid>" + row("", cell) + "</w:tbl>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                String first = text(file, 1), second = text(file, 2);
                String placed = room < 400 ? second : first;
                require(placed.contains("X") && placed.contains("B")
                                && (first + second).replaceFirst("X", "").equals("PAAAABDDD"),
                        "上移的框不能只结算绕排，仍要保留图身 " + axis + room + " " + first + "/" + second);
            }
        }
        // 第二行开始才遇到锚点。少一缇时首行应留下，第二次拆段不能再带走已提交的图。
        String line = anchor.formatted(top).replace("paragraph", "line");
        for (int room : List.of(719, 720, 721)) {
            String lead = paragraphLines("P", 1, "<w:spacing w:line=\"" + (960 - room) + "\" w:lineRule=\"exact\"/>");
            String p = "<w:p><w:pPr><w:widowControl w:val=\"0\"/></w:pPr><w:r><w:t>A</w:t><w:br/></w:r>" + line
                    + "<w:r><w:t>B</w:t></w:r>";
            if (room == 719) p += "<w:r><w:br/><w:t>D</w:t></w:r>".repeat(3)
                    + "<w:r><w:br/></w:r>" + line.replace(">X<", ">Y<") + "<w:r><w:t>C</w:t></w:r>";
            String cell = para("A").repeat(3) + p + "</w:p>" + para("Z").repeat(3);
            String body = lead + "<w:tbl><w:tblGrid><w:gridCol w:w=\"3960\"/></w:tblGrid>" + row("", cell) + "</w:tbl>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var expected = room == 719 ? List.of("PAAAA", "BDDDX", "CZZZY") : List.of("PAAAABX", "ZZZ");
                require(file.getNumberOfPages() == expected.size(), "行锚点跨片分配 " + room);
                for (int i = 0; i < expected.size(); i++) {
                    String actual = text(file, i + 1);
                    require(expected.get(i).equals(actual), "行锚点丢重 " + room + "/" + (i + 1) + " " + actual);
                }
            }
        }
    }

    private void adjacentAnchors() throws IOException {
        String line = rectangle("<wp:wrapNone/>", 7, 8, 57).replace("paragraph", "line");
        String letter = rectangle(SQUARE_WRAP, 7, 8, 34).replace("paragraph", "line")
                .replace("column", "character").replace("126599", "ee5500");
        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="280"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="280"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="280"/></w:tcPr>
                  <w:p><w:pPr><w:ind w:left="120"/></w:pPr><w:r><w:t>A</w:t></w:r>%s<w:r><w:t>B</w:t></w:r></w:p>
                </w:tc></w:tr></w:tbl>""";
        for (String sequence : List.of(line + letter, letter + line)) {
            try (var file = docs.pdf(DocxDocument.open(docs.modern(table.formatted(sequence))))) {
                var image = new PDFRenderer(file).renderImage(0, 2);
                int blue = 0, red = 0, column = image.getWidth(), character = image.getWidth();
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int color = image.getRGB(x, y) & 0xffffff;
                    if (color == 0x126599) { blue++; column = Math.min(column, x); }
                    if (color == 0xee5500) { red++; character = Math.min(character, x); }
                }
                // 7 × 8 磅，按 2 倍栅格化后每张图内至少有 13 × 15 个整色像素。
                require(blue >= 13 * 15 && red >= 13 * 15 && text(file, 1).equals("AB"),
                        "相邻的行锚与前字锚必须各自落位 " + blue + "/" + red);
                require(Math.abs(character - column - 12) <= 1,
                        "断点处的字符锚应计入新行的 6 磅缩进 " + column + "/" + character);
            }
        }
    }

    private void rowBoundaries() throws IOException {
        anchoredCellBottom();
        adjacentAnchors();
        linkedTableEntries();
        reducedBodyRow();
        repeatedHeaderSpace();
        mergedHeaderRows();
        mergedRowLinks();
        String table = "<w:tbl><w:tblGrid><w:gridCol w:w=\"3960\"/></w:tblGrid>";
        String spaced = "<w:p><w:pPr><w:spacing w:before=\"220\" w:after=\"100\"/></w:pPr>"
                + "<w:r><w:t>%s</w:t></w:r></w:p>";
        String hidden = "<w:tcPr><w:hideMark/></w:tcPr>";
        String markers = table + row("", hidden + "<w:p/>") + row("", hidden + para("B"))
                + row("<w:trHeight w:val=\"140\"/>", hidden + "<w:p/>") + "</w:tbl>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("A") + markers + para("C"), "", "", Map.of())))) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 12) < .1 && Math.abs(y.get("C") - y.get("B") - 19) < .1,
                    "隐藏单元格标记应保留文本和最小行高，空行不增高");
        }
        String continued = table + row("", spaced.formatted("A").repeat(3) + spaced.formatted("B")) + "</w:tbl>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(continued, "", "", Map.of())))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("AAA") && text(file, 2).equals("B")
                    && Math.abs(positions(file, true).get("B") - 27.6) < .1, "跨页单元格重复使用上一页已计入的段距");
        }
        String content = row("<w:trHeight w:val=\"1200\" w:hRule=\"atLeast\"/>",
                para("First") + para("Data").repeat(5) + para("Last"));
        for (int prefix : new int[]{3, 4}) {
            String body = para("Before").repeat(prefix) + table + content + "</w:tbl>" + para("After").repeat(4);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                String a = text(file, 1), b = text(file, 2);
                require(file.getNumberOfPages() == 3 && a.contains("First") == (prefix == 3)
                        && b.contains("Last") && text(file, 3).equals("After".repeat(prefix == 3 ? 1 : 3)),
                        "表格跨页应保留最小行高 " + prefix);
            }
        }
        String title = row("", para("Title").replace("<w:p>", "<w:p><w:pPr><w:keepNext/></w:pPr>"));
        for (int prefix : new int[]{6, 7}) {
            String body = para("Before").repeat(prefix) + table + title + row("", para("Line").repeat(4)) + "</w:tbl>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                String a = text(file, 1), b = text(file, 2);
                require(file.getNumberOfPages() == 2 && (a + b).endsWith("Title" + "Line".repeat(4))
                        && a.endsWith("TitleLine") == (prefix == 6) && b.startsWith("Title") == (prefix == 7),
                        "表格首段应与下一行的第一行文字同页，不能成为重复表头 " + prefix);
            }
        }
        String paged = table + row("", para("Pre"))
                + row("", para("New").replace("<w:p>", "<w:p><w:pPr><w:pageBreakBefore/></w:pPr>")) + "</w:tbl>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(paged, "", "", Map.of())))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("Pre") && text(file, 2).equals("New"),
                    "表格首格的段前分页应作用于整行");
        }
        String data = row("", para("Left").repeat(3).replaceFirst("<w:p>", "<w:p><w:pPr><w:keepNext/></w:pPr>"));
        String longGroup = para("Before").repeat(2) + table + title + data + title
                + row("<w:cantSplit/>", para("Right").repeat(5)) + "</w:tbl>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(longGroup, "", "", Map.of())))) {
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("BeforeBefore")
                    && text(file, 2).equals("Title" + "Left".repeat(3) + "Title")
                    && text(file, 3).equals("Right".repeat(5)), "过长的同页表格组应先换页，再尽量填满新页");
        }
        String body = para("Above").repeat(5) + table + row("<w:tblHeader/>", para("Head"))
                + row("", "<w:p><w:pPr><w:widowControl/><w:keepLines/></w:pPr><w:r>"
                + "<w:t>A</w:t><w:br/><w:t>B</w:t><w:br/><w:t>C</w:t></w:r></w:p>") + "</w:tbl>";
        String settings = "<w:settings xmlns:w=\"" + W + "\"><w:compat>"
                + "<w:compatSetting w:name=\"compatibilityMode\" w:val=\"14\"/></w:compat></w:settings>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("config", "settings", "settings.xml"),
                Map.of("word/settings.xml", settings.getBytes(UTF_8)))))) {
            require(text(file, 1).endsWith("HeadAB") && text(file, 2).equals("HeadC"),
                    "兼容模式 14 的表格允许段内拆行并重复表头");
        }
        try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
            require(text(file, 1).equals("Above".repeat(5)) && text(file, 2).equals("HeadABC"),
                    "兼容模式 15 需保留段内同页与表头");
        }
        for (String setting : new String[]{"", "<w:widowControl w:val=\"0\"/>"}) {
            var sample = body.replace("<w:widowControl/><w:keepLines/>", setting);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(sample)))) {
                require(text(file, 2).equals(setting.isEmpty() ? "HeadABC" : "HeadC"),
                        "新版表格段落应默认控制孤行并尊重显式关闭");
            }
        }
    }
}

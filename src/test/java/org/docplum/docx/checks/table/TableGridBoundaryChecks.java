package org.docplum.docx.checks.table;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.layout.table.TableGridChecks;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.LATIN_STYLES;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 列宽取整、重复表头、允许拆行和跨页合并格的临界行框。 */
public record TableGridBoundaryChecks(DocxFixtures docs) {
    public void run() throws IOException {
        TableGridChecks.rounding();
        TableGridChecks.context();
        table(false);
        table(true);
        cellCutBoundary();
    }

    // 续页外框替代行间共边。最后一行只有续格时，行界仍应与右列独立分格时相同。
    // 第四个物理行框恰好到达分片边界。纵向合并只影响首列，不得二次扣掉共边。
    private void cellCutBoundary() throws IOException {
        String line = "<w:p><w:pPr><w:widowControl w:val=\"0\"/><w:spacing w:lineRule=\"exact\" w:line=\"%d\"/>"
                + "</w:pPr><w:r><w:t>%s</w:t></w:r></w:p>";
        StringBuilder border = new StringBuilder();
        for (String side : List.of("top", "bottom", "left", "right", "insideH", "insideV"))
            border.append("<w:" + side + " w:val=\"single\" w:sz=\"4\"/>");
        String start = "<w:tbl><w:tblPr><w:tblW w:w=\"6600\" w:type=\"dxa\"/><w:tblBorders>" + border
                + "</w:tblBorders><w:tblLayout w:type=\"fixed\"/></w:tblPr><w:tblGrid>"
                + "<w:gridCol w:w=\"2200\"/>".repeat(3) + "</w:tblGrid>";
        byte[] mode = new String(MODERN, UTF_8).replace("\"15\"", "\"12\"").getBytes(UTF_8);
        for (boolean merged : List.of(true, false)) {
            var table = new StringBuilder(start);
            for (int i = 0; i < 3; i++) {
                String merge = !merged ? "" : i == 0 ? "<w:vMerge w:val=\"restart\"/>" : "<w:vMerge/>";
                table.append("<w:tr><w:tc><w:tcPr>").append(merge).append("</w:tcPr>")
                        .append(line.formatted(320, i == 0 ? "M" : "")).append("</w:tc><w:tc>")
                        .append(line.formatted(320, i + 1)).append("</w:tc><w:tc>");
                for (int j = 1; j <= new int[]{3, 4, 2}[i]; j++)
                    table.append(line.formatted(320, "ABC".substring(i, i + 1) + j));
                table.append("</w:tc></w:tr>");
            }
            table.append("</w:tbl>");
            for (int room : List.of(1309, 1310, 1311)) {
                String body = line.formatted(1920 - room, "P") + table;
                var fileName = docs.input(body, "", rel("s1", "settings", "settings.xml"), Map.of("word/settings.xml", mode),
                        PAGE.replace("4800", "7080"), LATIN_STYLES);
                try (var file = docs.pdf(DocxDocument.open(fileName))) {
                    String first = text(file, 1);
                    var content = new StringBuilder();
                    for (int page = 1; page <= file.getNumberOfPages(); page++) content.append(text(file, page));
                    require(first.contains("A3") && first.contains("B1") == (room >= 1310) && !first.contains("B2")
                                    && content.toString().replaceAll("[^ABC]", "").equals("AAABBBBCC"),
                            "格线临界处切分遗漏或重复 " + merged + "/" + room + " " + first + "/" + content);
                }
            }
        }
    }

    private void table(boolean keep) throws IOException {
        String table = "<w:tbl><w:tblPr><w:tblStyle w:val=\"Keep\"/></w:tblPr>"
                + "<w:tblGrid><w:gridCol w:w=\"3960\"/></w:tblGrid>"
                + row("<w:tblHeader/>", para("Header"))
                + row("", para("Start").repeat(3))
                + row(keep ? "" : "<w:cantSplit w:val=\"0\"/>",
                para("Alpha") + para("Continue").repeat(4) + para("Omega")) + "</w:tbl>";
        var doc = DocxDocument.open(docs.input(table, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            String a = text(file, 1), b = text(file, 2);
            require(file.getNumberOfPages() == 2 && a.startsWith("Header") && b.startsWith("Header"),
                    "跨页表头缺失");
            require(a.contains("Alpha") != keep && b.contains("Alpha") == keep && b.endsWith("Omega"),
                    "表格的样式继承或显式允许拆行错误");
            require((a + b).split("Continue", -1).length == 5, "跨页漏行或重复");
        }
    }
}

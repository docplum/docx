package org.docplum.docx.checks.table;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.endPositions;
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

/** 环绕宽度、先前内容的回排与多侧空间。 */
public record TableWrapChecks(DocxFixtures docs) {
    public void run() throws IOException {
        tableWrapWidth();
        tableWrapSides();
        adjacentTables();
    }

    private void adjacentTables() throws IOException {
        String table = """
                <w:tbl><w:tblPr>%s<w:tblW w:w="1200" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="1200"/></w:tblGrid>%s</w:tbl>
                """;
        String row = """
                <w:tr><w:trPr><w:trHeight w:hRule="exact" w:val="%d"/></w:trPr>
                  <w:tc><w:tcPr><w:vAlign w:val="bottom"/></w:tcPr>%s</w:tc></w:tr>
                """;
        narrowerContinuation(table, row);
        alignedContinuation(table, row);
        mixedRowAlignment(table, row);
        verticalTableEdge(table, row);
    }

    // 续行继承的对齐区在窄栏仍须容纳实际表宽。前栏侧绕偏移 1227 缇、表宽 1200 缇。
    private void narrowerContinuation(String table, String row) throws IOException {
        String lead = table.formatted("<w:tblpPr w:horzAnchor=\"text\" w:vertAnchor=\"text\" w:tblpX=\"0\" w:tblpY=\"0\"/>",
                row.formatted(1200, para("A")));
        String right = "<w:jc w:val=\"right\"/>";
        String end = para("E").replace("<w:p>", "<w:p><w:pPr>" + right + "</w:pPr>");
        String rows = row.formatted(2000, para("B")) + row.formatted(1400, end);
        for (int width : List.of(1400, 2426, 2427, 2428, 3600)) {
            String sheet = """
                    <w:pgSz w:w="9200" w:h="4600"/>
                    <w:pgMar w:left="800" w:right="800" w:top="800" w:bottom="800" w:header="240" w:footer="240"/>
                    <w:cols w:num="2" w:equalWidth="0"><w:col w:w="%d" w:space="400"/><w:col w:w="%d"/></w:cols>
                    """.formatted(7200 - width, width);
            // 没有浮表时，右对齐的普通表也须在目标栏内重新核对。
            for (String prefix : width == 1400 ? List.of("", lead) : List.of(lead)) {
                String body = prefix + table.formatted(prefix.isEmpty() ? right : "", rows) + para("D");
                var input = docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", MODERN), sheet, STYLES);
                try (var file = docs.pdf(DocxDocument.open(input))) {
                    float edge = endPositions(file).get("E");
                    float left = 420 - width / 20f;
                    require(file.getNumberOfPages() == 1 && edge > left && edge <= 420.01f
                                    && (width < 2427 || Math.abs(edge - left - 121.35f) < .01f),
                            "续栏列线越界或丢失可用的原对齐区 " + width + " " + edge);
                }
            }
        }
    }

    // 末栏右边距 800 缇。沿用原栏的靠右列线时，右端分别在纸内一缇、贴纸边、超纸一缇。
    private void alignedContinuation(String table, String row) throws IOException {
        String right = "<w:jc w:val=\"right\"/>";
        String end = para("E").replace("<w:p>", "<w:p><w:pPr>" + right + "</w:pPr>");
        String body = table.formatted(right, row.formatted(2000, para("B")) + row.formatted(1400, end)) + para("D");
        for (int delta : List.of(-1, 0, 1)) {
            String sheet = """
                    <w:pgSz w:w="%d" w:h="4600"/>
                    <w:pgMar w:left="800" w:right="800" w:top="800" w:bottom="800" w:header="240" w:footer="240"/>
                    <w:cols w:num="2" w:equalWidth="0"><w:col w:w="%d" w:space="400"/><w:col w:w="3200"/></w:cols>
                    """.formatted(9200 + delta, 4000 + delta);
            var input = docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), sheet, STYLES);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                float edge = endPositions(file).get("E");
                float expected = delta <= 0 ? 460 + 2 * delta / 20f : 420 + delta / 20f;
                require(file.getNumberOfPages() == 1 && Math.abs(edge - expected) < .01f,
                        "续表的靠右列线只可在纸内保留 " + delta + " " + edge);
            }
        }
    }

    // E、G 居中能沿用原列线，F 若沿用则会出纸或落入第三栏。只核首行会漏掉 F。
    private void mixedRowAlignment(String table, String row) throws IOException {
        String center = "<w:jc w:val=\"center\"/>";
        String right = "<w:jc w:val=\"right\"/>";
        var rows = new StringBuilder();
        for (String c : List.of("B", "C", "D", "E", "F", "G")) {
            String p = para(c).replace("<w:p>", "<w:p><w:pPr>" + right + "</w:pPr>");
            rows.append(row.formatted(400, p).replace("<w:trPr>", "<w:trPr>" + (c.equals("F") ? right : center)));
        }
        String body = para("A") + table.replace("1200", "1440").formatted(center, rows);
        for (boolean last : List.of(true, false)) {
            int first = last ? 150 : 142;
            String sheet = """
                    <w:pgSz w:w="%d" w:h="1920"/>
                    <w:pgMar w:left="240" w:right="240" w:top="240" w:bottom="240" w:header="0" w:footer="0"/>
                    <w:cols w:num="%d" w:equalWidth="0"><w:col w:w="%d" w:space="400"/><w:col w:w="%d"%s/>%s</w:cols>
                    """.formatted(last ? 6000 : 8720, last ? 2 : 3, first * 20, (256 - first) * 20,
                    last ? "" : " w:space=\"400\"", last ? "" : "<w:col w:w=\"2320\"/>");
            for (boolean modern : List.of(true, false)) {
                var settings = modern ? Map.of("word/settings.xml", MODERN) : Map.<String, byte[]>of();
                var input = docs.input(body, "", modern ? rel("cfg", "settings", "settings.xml") : "", settings, sheet, STYLES);
                try (var file = docs.pdf(DocxDocument.open(input))) {
                    var edges = endPositions(file);
                    float inherited = 32 + first + (first + 72) / 2f;
                    require(file.getNumberOfPages() == 1 && text(file, 1).equals("ABCDEFG")
                                    && Math.abs(edges.get("E") - inherited) < .01f
                                    && Math.abs(edges.get("F") - (modern ? inherited : 288)) < .01f
                                    && Math.abs(edges.get("G") - inherited) < .01f,
                            "行对齐改变时应仅重选越界行的对齐区 " + first + " " + modern + " " + edges);
                }
            }
        }
    }

    // 整页平移受实收表底约束。分散对齐还需检查将要移入的区域，不能阻断其他栏的段距。
    private void verticalTableEdge(String table, String row) throws IOException {
        String anchor = "<w:tblpPr w:horzAnchor=\"text\" w:vertAnchor=\"text\" w:tblpX=\"%d\" w:tblpY=\"%d\"/>";
        String tail = table.formatted("", row.formatted(400, para("B")) + row.formatted(400, para("C"))) + para("D");
        String sheet = """
                <w:pgSz w:w="%d" w:h="4600"/>
                <w:pgMar w:left="800" w:right="800" w:top="800" w:bottom="800" w:header="240" w:footer="240"/>
                <w:cols w:num="%d" w:space="400"/><w:vAlign w:val="%s"/>
                """;
        byte[] legacy = new String(MODERN, UTF_8).replace("\"15\"", "\"14\"").getBytes(UTF_8);
        record Sample(String align, int mode, int cols, int x, int y, int height, boolean free) {}
        for (var s : List.of(
                new Sample("center", 14, 2, 0, 0, 2998, false),
                new Sample("bottom", 14, 2, 0, 0, 2998, false),
                new Sample("both", 15, 1, 0, 1198, 1800, false),
                new Sample("both", 14, 2, 0, 1198, 822, false),
                // D 行底为 92pt。非零随文坐标含 1 缇编码量，实际表顶分别是 91.95、92、92.05pt。
                new Sample("both", 15, 2, 0, 1040, 1958, false),
                new Sample("both", 15, 2, 0, 1041, 1957, false),
                new Sample("both", 15, 2, 0, 1042, 1956, false),
                // 表侧、表下、隔栏。C 行底以下尚余 150 − 2 × 20 = 110pt。
                new Sample("both", 15, 2, 0, 0, 2998, true),
                new Sample("both", 14, 1, 0, 0, 400, true),
                new Sample("both", 15, 3, 8000, 1198, 1800, true))) {
            String lead = table.formatted(anchor.formatted(s.x(), s.y()), row.formatted(s.height(), para("A")));
            String page = sheet.formatted(1200 + 4000 * s.cols(), s.cols(), s.align());
            var input = docs.input(lead + tail, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", s.mode() == 14 ? legacy : MODERN), page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("ABCD"), "浮表与后文丢重或换页 " + s);
                var x = positions(file);
                var y = positions(file, true);
                float a = y.get("A"), d = y.get("D");
                // A 在 60pt 宽的格底。两处行高均为 12pt，用基线差直接核对行框是否相交。
                boolean apart = x.get("D") >= x.get("A") + 60 || endPositions(file).get("D") <= x.get("A");
                // 自然行底可在文字锚点边界恰好停住。分散间距不能把 D 进一步推入表内。
                float above = Math.max(y.get("C") + 12, a - s.height() / 20f);
                boolean clear = Math.abs(d - a) >= 12 - .01f && (d <= above + .01f || d > a);
                require(a < 190 && d < 190 && (apart || clear)
                                && (!s.free() || Math.abs(d - y.get("C") - 110) < .01f),
                        "纵向对齐使浮表越界、压字或阻断可用的段距 " + s + " " + x + " " + y);
            }
        }
    }

    // 纸内净宽 216pt，框宽 100pt，围绕距离 9 缇。行内表宽量到格线中心。
    private void tableWrapWidth() throws IOException {
        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="2000"/>%s<w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="2000"/></w:tblGrid><w:tr><w:trPr><w:trHeight w:val="400" w:hRule="exact"/></w:trPr>
                <w:tc><w:p><w:pPr>%s</w:pPr><w:r><w:t>%s</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                """;
        String frame = """
                <w:framePr w:w="2000" w:hAnchor="margin" w:vAnchor="margin" w:x="%d" w:yAlign="top" w:wrap="around"/>
                """;
        String edge = "<w:right w:val=\"single\" w:sz=\"24\"/>";
        for (int sides = 0; sides <= 2; sides++) {
            String border = "<w:tblBorders>" + switch (sides) {
                case 1 -> edge;
                case 2 -> edge.replace("right", "left") + edge;
                default -> "";
            } + "</w:tblBorders>";
            for (int extra : new int[]{0, 1}) {
                int x = 311 - 30 * sides + extra; // 3pt 边线的外伸量为 30 缇。
                String body = table.formatted("", frame.formatted(x), "A") + "<w:p/>" + table.formatted(border, "", "B");
                try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                    float bx = positions(file).get("B"), by = positions(file, true).get("B");
                    require(extra == 0 ? bx > 120 && by < 36 : bx < 20 && by > 39,
                            "并排时未计入行内表实际外边框 " + sides + "/" + x + " 落点 " + bx + "/" + by);
                }
            }
        }

        // 旧版同一张表只有首行在图文框中。后续行仅在侧带确实够宽时并排。
        byte[] legacy = new String(MODERN, UTF_8).replace("\"15\"", "\"14\"").getBytes(UTF_8);
        // 两表分开时，改变前表的左内距不会移动 B。右内距、边线和显式环绕距离各计一次。
        String margins = "<w:tblCellMar><w:left w:w=\"%d\" w:type=\"dxa\"/>"
                + "<w:right w:w=\"%d\" w:type=\"dxa\"/></w:tblCellMar>";
        String spaced = "<w:tblCellSpacing w:w=\"40\" w:type=\"dxa\"/>";
        record Side(String properties, String anchor, float x) {}
        for (var side : List.of(new Side(margins.formatted(80, 0), frame, 113.76f),
                new Side(margins.formatted(0, 80), frame, 117.84f),
                new Side("<w:tblBorders>" + edge + "</w:tblBorders>", frame, 115.92f),
                new Side(spaced, frame, 118.32f),
                new Side(spaced + "<w:tblBorders>" + edge + "</w:tblBorders>", frame, 121.92f),
                new Side("", frame.replace("<w:framePr", "<w:framePr w:hSpace=\"50\""), 116.16f))) {
            String body = table.formatted(side.properties(), side.anchor().formatted(0), "A")
                    + "<w:p/>" + table.formatted("", "", "B");
            var sample = docs.input(body, "", rel("settings", "settings", "settings.xml"), Map.of("word/settings.xml", legacy));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                float x = positions(file).get("B");
                require(Math.abs(x - side.x()) < .2f, "框后表格起点 " + side + "/" + x);
            }
        }
        String row = table.substring(table.indexOf("<w:tr>"), table.indexOf("</w:tbl>"));
        String rest = "";
        for (String letter : List.of("B", "C", "D", "E")) rest += row.formatted("", letter);
        for (int x : List.of(296, 297)) {
            String first = table.formatted("", frame.formatted(x), "A");
            String body = first.replace("</w:tbl>", rest + "</w:tbl>") + "<w:p/>";
            var sample = docs.input(body, "", rel("settings", "settings", "settings.xml"), Map.of("word/settings.xml", legacy));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                float bx = positions(file).get("B"), by = positions(file, true).get("B");
                require(x == 296 ? bx > 120 && by < 36 : bx < 20 && by > 39,
                        "旧版表格图文框侧带 " + x + "/" + bx + "/" + by);
                require(file.getNumberOfPages() == (x == 296 ? 1 : 2), "旧版框后分行 " + x);
            }
        }

        // 第二页开头的 E 可以排到后文定位段 X 旁边，不应先按框高整行下推。
        for (String letter : List.of("F", "G", "H")) rest += row.formatted("", letter);
        String first = table.formatted("", frame.formatted(320), "A");
        String caption = "<w:p><w:pPr>" + frame.formatted(320) + "<w:spacing w:line=\"240\" w:lineRule=\"exact\"/>"
                + "</w:pPr><w:r><w:t>X</w:t></w:r></w:p><w:p/>";
        String body = first.replace("</w:tbl>", rest + "</w:tbl>") + caption;
        var sample = docs.input(body, "", rel("settings", "settings", "settings.xml"), Map.of("word/settings.xml", legacy));
        try (var file = docs.pdf(DocxDocument.open(sample))) {
            var next = positions(file, false, 2);
            require(file.getNumberOfPages() == 2 && next.get("E") > 120 && next.get("X") < 40
                    && positions(file, true, 2).get("E") < 32, "表格续页与后文图文框试放区不一致");
        }

        // 旧版显式 y=0 跟随正文。y=1 时两个纸面框共同占满侧带，不可让 B 压到 Y 上。
        String anchor = "<w:p><w:pPr>%s<w:spacing w:line=\"240\" w:lineRule=\"exact\"/>"
                + "</w:pPr><w:r><w:t>%s</w:t></w:r></w:p>";
        String b = table.formatted("", "", "B");
        String offset = frame.replace("w:yAlign=\"top\"", "w:y=\"%d\"");
        for (int y : List.of(0, 1)) {
            String pair = b + anchor.formatted(frame.formatted(0), "X") + anchor.formatted(offset.formatted(2000, y), "Y");
            var input = docs.input(pair, "", rel("settings", "settings", "settings.xml"), Map.of("word/settings.xml", legacy));
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var x = positions(file);
                var top = positions(file, true);
                require(file.getNumberOfPages() == 1 && x.get("Y") > 110 && top.get("X") < 30
                        && (y == 0 ? x.get("B") > 110 && top.get("Y") > 36 : x.get("B") < 20 && top.get("B") > 30),
                        "相邻定位框与普通行 " + y + "/" + x + "/" + top);
            }
        }
        // 左右互换。Y 底边是 399 + 240，完整表行还占 400，窄一缇时两框共同延期。
        String pair = b + anchor.formatted(frame.formatted(2000), "X") + anchor.formatted(offset.formatted(0, 399), "Y");
        for (int h : List.of(1038, 1039, 1040)) {
            var input = docs.input(pair, "", rel("settings", "settings", "settings.xml"), Map.of("word/settings.xml", legacy),
                    PAGE.replace("2400", Integer.toString(h + 480)), STYLES);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                int page = h < 1039 ? 2 : 1;
                var at = positions(file, false, page);
                require(file.getNumberOfPages() == page && at.containsKey("X") && at.containsKey("Y")
                        && (positions(file, true, 1).get("B") < 30) == (page == 2), "框后净高 " + h);
            }
        }

        // 换到同页第二栏的纸面框可以回伸前栏。再换一栏已到下一页，前页不留占位。
        String columns = "<w:cols w:num=\"2\" w:equalWidth=\"0\"><w:col w:w=\"4320\" w:space=\"240\"/>"
                + "<w:col w:w=\"6080\"/></w:cols>";
        String columnBreak = "<w:p><w:r><w:br w:type=\"column\"/></w:r></w:p>";
        for (int count : List.of(1, 2)) {
            String across = b + anchor.formatted(frame.formatted(0), "X") + columnBreak.repeat(count)
                    + anchor.formatted(offset.formatted(2000, 1), "Y") + "<w:p/>";
            var input = docs.input(across, columns, rel("settings", "settings", "settings.xml"), Map.of("word/settings.xml", legacy),
                    PAGE.replace("4800", "11120"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var x = positions(file, false, 1);
                var y = positions(file, true, 1);
                require(file.getNumberOfPages() == count && positions(file, false, count).containsKey("Y")
                        && (count == 1 ? x.get("B") < 20 && y.get("B") > 30 : !x.containsKey("Y") && x.get("B") > 110),
                        "换栏后定位框占位 " + count + "/" + x + "/" + y);
            }
        }

        // 固定框带注后移时，B 只需绕开仍留在同页的框。撤去投影不使已移走的框反跳。
        String ref = "<w:r><w:footnoteReference w:id=\"%d\"/></w:r>";
        String note = "<w:footnote w:id=\"%d\"><w:p><w:r><w:footnoteRef/></w:r><w:r><w:t>%s</w:t></w:r></w:p></w:footnote>";
        String rels = rel("settings", "settings", "settings.xml") + rel("n", "footnotes", "footnotes.xml");
        for (String cited : List.of("X", "Y", "XY")) {
            String notes = "<w:footnotes xmlns:w=\"" + W + "\">" + note.formatted(1, "K")
                    + (cited.equals("XY") ? note.formatted(2, "L") : "") + "</w:footnotes>";
            var parts = Map.of("word/settings.xml", legacy, "word/footnotes.xml", notes.getBytes(UTF_8));
            String left = anchor.formatted(frame.formatted(0), "X");
            String right = anchor.formatted(offset.formatted(2000, 1), "Y");
            if (cited.contains("X")) left = left.replace("</w:p>", ref.formatted(1) + "</w:p>");
            if (cited.contains("Y")) right = right.replace("</w:p>", ref.formatted(cited.length()) + "</w:p>");
            for (int h : List.of(1040, 1260)) {
                var input = docs.input(b + left + right, "", rels, parts, PAGE.replace("2400", Integer.toString(h + 480)), STYLES);
                try (var file = docs.pdf(DocxDocument.open(input))) {
                    var x = positions(file, false, 1);
                    boolean fits = h == 1260;
                    boolean beside = !fits && cited.equals("Y");
                    require(x.containsKey("X") == (fits || beside) && x.containsKey("Y") == fits
                            && (x.get("B") > 110) == beside && (positions(file, true, 1).get("B") > 30) == fits
                            && positions(file, false, fits ? 1 : 2).keySet().containsAll(Set.of("Y", "K")),
                            "带注框落页与撤回 " + cited + "/" + h + "/" + x);
                }
            }
        }

        // 前节本身没有侧绕对象，后节纸面框仍可能进入前节表行。
        String sectionEnd = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"exact\"/><w:sectPr>"
                + PAGE + "</w:sectPr></w:pPr></w:p>";
        String joined = b + sectionEnd + anchor.formatted(offset.formatted(0, 1), "Y") + "<w:p/>";
        for (String type : List.of("continuous", "nextPage")) {
            var input = docs.input(joined, "<w:type w:val=\"" + type + "\"/>",
                    rel("settings", "settings", "settings.xml"), Map.of("word/settings.xml", legacy));
            try (var file = docs.pdf(DocxDocument.open(input))) {
                boolean same = type.equals("continuous");
                var x = positions(file, false, 1);
                require(file.getNumberOfPages() == (same ? 1 : 2) && x.containsKey("Y") == same
                        && positions(file, false, same ? 1 : 2).get("Y") < 20
                        && (same ? x.get("B") > 110 : x.get("B") < 20), "后节定位框与前节表行 " + type + "/" + x);
            }
        }
    }

    // 页眉矩形下方能容纳整行。旧版在第一块可排空隙停下，新版可继续选右侧。
    private void tableBackWrap() throws IOException {
        String table = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="%d"/></w:tblGrid>
                <w:tr><w:trPr><w:trHeight w:val="720" w:hRule="exact"/></w:trPr>
                <w:tc>%s</w:tc></w:tr></w:tbl>
                """;
        String art = rectangle(SQUARE_WRAP, 30, 18, -32);
        // 表顶 12，高 36。后段图顶 16，图底 34。横向相交一缇时表到图下，恰好相接时不动。
        for (int delta : List.of(-1, 0, 1)) {
            String edge = art.replace("column\"><wp:posOffset>0", "column\"><wp:posOffset>" + (3700 + delta) * 635);
            String body = table.formatted(3700, para("A")) + "<w:p>" + edge + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("A") - (delta < 0 ? 43.6f : 21.6f)) < .1f,
                        "表行与随后环绕图的水平交集错误 " + delta + " " + y);
            }
        }
        String paper = PAGE.replace("2400", "4800");
        String cut = "<w:p><w:pPr><w:sectPr>" + paper + "</w:sectPr></w:pPr></w:p>";
        String continuous = "<w:type w:val=\"continuous\"/>";
        String wrap = SQUARE_WRAP;
        var settings = Map.of("word/settings.xml", MODERN);
        String config = rel("cfg", "settings", "settings.xml");
        for (boolean samePage : new boolean[]{true, false}) {
            var side = rectangle(wrap, 30, 18, 16).replace("paragraph", "page");
            var xml = table.formatted(3700, para("A")) + cut + "<w:p>" + side + "<w:r><w:t>H</w:t></w:r></w:p>";
            var doc = docs.input(xml, "", config, settings, (samePage ? continuous : "") + paper, STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == (samePage ? 1 : 2)
                                && (text(file, 1) + (samePage ? "" : text(file, 2))).equals("AH")
                                && Math.abs(y.get("A") - (samePage ? 43.6 : 21.6)) < .1,
                        "连续节后图只借给同页已收表行 " + samePage + " " + y);
            }
        }
        // 左栏表行与图左边相交。图右边连同环绕距刚好盖满右栏时也要保留左栏占区。
        for (int delta : List.of(-1, 0, 1)) {
            var side = rectangle(wrap, 139, 18, 16).replace("paragraph", "page").replace("column", "page")
                    .replaceFirst("<wp:posOffset>0", "<wp:posOffset>" + 84 * 12700)
                    .replace("cx=\"1765300\"", "cx=\"" + (2780 + delta) * 635 + "\"");
            String body = table.formatted(1980, para("A")) + "<w:p><w:r><w:br w:type=\"column\"/></w:r></w:p>"
                    + "<w:p>" + side + "<w:r><w:t>H</w:t></w:r></w:p>";
            var doc = docs.input(body, "", config, settings, paper + "<w:cols w:num=\"2\" w:space=\"240\"/>", STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("AH")
                                && Math.abs(y.get("A") - 43.6) < .1 && positions(file).get("H") >= 126,
                        "通栏环绕仍须保护邻栏表行 " + delta + " " + y);
            }
        }
        String foot = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:id="1"><w:p><w:r><w:footnoteRef/><w:t>N</w:t></w:r></w:p></w:footnote>
                </w:footnotes>""".formatted(W);
        var parts = Map.of("word/settings.xml", MODERN, "word/footnotes.xml", foot.getBytes(UTF_8));
        String rels = rel("c", "settings", "settings.xml") + rel("f", "footnotes", "footnotes.xml");
        String ref = "<w:r><w:footnoteReference w:id=\"1\"/></w:r>";
        for (boolean inside : List.of(true, false)) for (int height : List.of(4800, 1800)) {
            String cell = para("A").replace("</w:p>", (inside ? ref : "") + "</w:p>");
            String body = table.formatted(3700, cell) + "<w:p>" + art + "<w:r><w:t>H</w:t></w:r>"
                    + (inside ? "" : ref) + "</w:p>" + para("Z");
            String page = PAGE.replace("2400", Integer.toString(height));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rels, parts, page, STYLES)))) {
                boolean next = height == 1800;
                var first = text(file, 1);
                var y = positions(file, true);
                var image = new PDFRenderer(file).renderImage(0);
                int notePage = next && !inside ? 1 : 0;
                var links = file.getPage(notePage).getAnnotations();
                require(file.getNumberOfPages() == (next ? 2 : 1)
                                && (first + (next ? text(file, 2) : "")).equals(inside ? next ? "A11NHZ" : "A1HZ1N" : "AH1Z1N")
                                && Math.abs(y.get("A") - (next ? 21.6f : 43.6f)) < .1f
                                && ((image.getRGB(20, 20) & 0xffffff) == 0x126599) != next
                                && links.size() == 1 && Lists.first(links) instanceof PDAnnotationLink link
                                && link.getDestination() instanceof PDPageDestination to && to.retrievePageNumber() == notePage,
                        "后段图只借给同页表行，脚注与链接应随引用唯一落页 " + height + "/" + inside + " " + first + y);
            }
        }
    }

    private void tableWrapSides() throws IOException {
        tableBackWrap();
        // 216 磅正文，图宽 40 磅、右侧留白 9 磅。旧版按末格文字右缘试宽，新版按表格外框。
        String side = "<w:p>" + rectangle(SQUARE_WRAP, 40, 40, 0)
                .replace("distR=\"63500\"", "distR=\"114300\"") + "</w:p>";
        String band = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/>%s</w:tblPr>
                <w:tblGrid><w:gridCol w:w="%d"/></w:tblGrid><w:tr><w:tc>%s</w:tc></w:tr></w:tbl>
                """;
        String margins = """
                <w:tblCellMar><w:left w:w="80" w:type="dxa"/><w:right w:w="40" w:type="dxa"/></w:tblCellMar>
                """;
        String zero = "<w:tblInd w:type=\"dxa\" w:w=\"0\"/>";
        String negative = zero.replace("\"0\"", "\"-80\"");
        record Edge(int mode, String props, int width, float x) {}
        for (var sample : List.of(new Edge(14, "", 3350, 61.5f), new Edge(14, margins, 3380, 65),
                new Edge(14, margins + zero, 3460, 61), new Edge(14, margins + negative, 3540, 57),
                new Edge(14, margins + "<w:jc w:val=\"center\"/>", 3421, 63),
                new Edge(15, margins, 3340, 65), new Edge(15, margins + negative, 3420, 61))) {
            var config = new String(MODERN, UTF_8).replace("\"15\"", "\"" + sample.mode() + "\"").getBytes(UTF_8);
            for (int extra : new int[]{0, 1}) {
                String content = side + band.formatted(sample.props(), sample.width() + extra, para("E"));
                var data = docs.input(content, "", rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", config));
                try (var file = docs.pdf(DocxDocument.open(data))) {
                    float x = positions(file).get("E"), y = positions(file, true).get("E");
                    require(extra == 0 ? Math.abs(x - sample.x()) < .1 && y < 50 : x < 45 && y > 58,
                            "侧绕区间内的首格缩进或末格余量错误 " + sample + "/" + extra + " " + x + "/" + y);
                }
            }
        }
        // 旧版右对齐时，左内距大于右内距会令末格文字超出侧绕区。
        String rightTable = side + band.formatted(margins + "<w:jc w:val=\"right\"/>", 3000, para("E"));
        try (var file = docs.pdf(DocxDocument.open(docs.input(rightTable, "", "", Map.of())))) {
            require(positions(file, true).get("E") > 58, "靠右表格的可用区不能退回整栏");
        }
        // 负缩进使表框穿过图形的真实边缘时不借用其内部空间。
        String overlap = side.replace("114300", "0") + band.formatted(margins + negative, 3000, para("E"));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(overlap)))) {
            require(positions(file, true).get("E") > 58, "负缩进不能导致表格盖住图形");
        }

        // 216 磅版心。轮廓向右跨过栏边一缇，只有旧版紧密环绕不再为栏外距离推表。
        String polygon = """
                <wp:wrapTight wrapText="bothSides"><wp:wrapPolygon>
                <wp:start x="0" y="0"/><wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/>
                <wp:lineTo x="21600" y="0"/><wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapTight>
                """;
        String row = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4320"/><w:tblLayout w:type="fixed"/>
                <w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="4320"/></w:tblGrid><w:tr><w:tc>%s</w:tc></w:tr></w:tbl>
                """.formatted(para("T"));
        for (int mode : List.of(14, 15)) for (boolean tight : List.of(false, true)) {
            byte[] config = new String(MODERN, UTF_8).replace("\"15\"", "\"" + mode + "\"").getBytes(UTF_8);
            for (int x : List.of(4319, 4320, 4321)) {
                String mark = rectangle(tight ? polygon : SQUARE_WRAP, 8, 50, 0)
                        .replace("distR=\"63500\"", "distL=\"114300\"")
                        .replace("<wp:posOffset>0</wp:posOffset></wp:positionH>", "<wp:posOffset>"
                                + x * 635 + "</wp:posOffset></wp:positionH>");
                var sample = docs.input("<w:p>" + mark + "</w:p>" + row, "", rel("settings", "settings", "settings.xml"),
                        Map.of("word/settings.xml", config));
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    float y = positions(file, true).get("T");
                    require((y < 40) == (mode == 14 && tight && x >= 4320), "栏外轮廓避让 " + mode + "/" + x + "/" + y);
                }
            }
        }

        String body = """
                <w:p><w:pPr><w:spacing w:line="1760" w:lineRule="exact"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="3600"/><w:tblLayout w:type="fixed"/>
                <w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="3600"/></w:tblGrid><w:tr><w:trPr><w:trHeight w:val="400" w:hRule="exact"/></w:trPr>
                <w:tc><w:p><w:r><w:t>R</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                """;
        String page = PAGE.replace("4800", "6000").replace("2400", "4400").replace("header=\"0\"", "header=\"240\"");
        String header = """
                <w:hdr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                       xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <w:p><w:pPr><w:spacing w:line="20" w:lineRule="exact"/></w:pPr>%s</w:p>
                </w:hdr>
                """;
        String links = rel("h", "header", "header.xml") + rel("conf", "settings", "settings.xml");
        for (int mode : new int[]{14, 15}) {
            byte[] settings = new String(MODERN, UTF_8).replace("15", Integer.toString(mode)).getBytes(UTF_8);
            // 左空隙分别为 17.95pt、18pt。表格底边在 121pt，旧版相接也避让。
            for (int[] at : new int[][]{{599, 2100}, {600, 2100}, {600, 2420}, {600, 2421}}) {
                int x = at[0], y = at[1];
                String shape = rectangle(SQUARE_WRAP, 56, 20, 1)
                        .replace("distR=\"63500\"", "distR=\"0\"").replace("column", "page").replace("paragraph", "page")
                        .replace(">0</wp:posOffset>", ">" + x * 635 + "</wp:posOffset>")
                        .replace(">12700</wp:posOffset>", ">" + y * 635 + "</wp:posOffset>");
                var data = docs.input(body, "<w:headerReference w:type=\"default\" r:id=\"h\"/>", links,
                        Map.of("word/header.xml", header.formatted(W, shape).getBytes(UTF_8), "word/settings.xml", settings),
                        page, STYLES);
                try (var file = docs.pdf(DocxDocument.open(data))) {
                    float rx = positions(file).get("R"), ry = positions(file, true).get("R");
                    boolean below = mode == 14 && x == 600 && y <= 2420;
                    float right = !below && y == 2100 ? x / 20f + 56 : 12;
                    require(Math.abs(rx - right) < .1 && Math.abs(ry - (below ? y / 20f + 29.6f : 110.6f)) < .2,
                            "页边方形环绕的表格选侧 " + mode + "/" + x + "/" + y + " 落点 " + rx + "/" + ry);
                }
            }
        }
    }
}

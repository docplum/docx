package org.docplum.docx.checks.table;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.WordXml.LATIN_STYLES;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.MONO_10;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.TABLE_PADDING;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;

/** 网格列宽、跨列约束、合并格和首选宽度。 */
public record TableWidthChecks(DocxFixtures docs) {
    public void run() throws IOException {
        widthConstraints();
        columnWidths();
        mergedTableWidth();
        spanWidths();
        negativeCellWidth();
    }

    private void floatingSpanWidths() throws IOException {
        String table = """
                <w:tbl><w:tblPr>%1$s%2$s
                  <w:tblpPr w:vertAnchor="text" w:horzAnchor="margin" w:tblpY="1" w:tblpX="0"/>
                  <w:tblBorders><w:left w:val="single" w:sz="4"/><w:right w:val="single" w:sz="4"/></w:tblBorders>
                  %3$s</w:tblPr>
                  <w:tblGrid><w:gridCol w:w="480"/><w:gridCol w:w="1440"/><w:gridCol w:w="2160"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="4080"/><w:gridSpan w:val="3"/></w:tcPr>%4$s</w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="480"/></w:tcPr>%5$s</w:tc>
                        <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1440"/></w:tcPr>%6$s</w:tc>
                        <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2160"/></w:tcPr>%7$s</w:tc></w:tr>
                </w:tbl>
                """;
        // 第二列含 16 个 6 磅字符和共 6 磅内边距。只有固定布局保留网格中的 72 磅。
        String styles = MONO_10;
        for (String kind : List.of("auto", "dxa", "pct", "fixed")) {
            boolean fixed = kind.equals("fixed");
            int size = kind.equals("dxa") ? 4080 : kind.equals("pct") ? 5000 : 0;
            String preferred = "<w:tblW w:type=\"" + (fixed ? "auto" : kind) + "\" w:w=\"" + size + "\"/>";
            String body = table.formatted(preferred, fixed ? "<w:tblLayout w:type=\"fixed\"/>" : "",
                    TABLE_PADDING.replace("108", "60"), para("H"), para("A"), para("B" + "x".repeat(15)), para("F"));
            var source = docs.input(para("P") + body + para("Z"), "", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE.replace("2400", "4800"), styles);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require(Math.abs(x.get("F") - x.get("B") - (fixed ? 72 : 102)) < .15f,
                        "浮表首行合并时仍须满足独立列宽 " + kind + x);
            }
        }
    }

    private void declaredCellWidths() throws IOException {
        // 等宽 10 磅字，最长词 9 字。dxa 0 让出跨格余量后按词宽加边距分配，nil 取网格。
        String zero = "<w:tcW w:type=\"dxa\" w:w=\"0\"/>";
        String positive = "<w:tcW w:type=\"dxa\" w:w=\"1800\"/>";
        String nil = "<w:tcW w:type=\"nil\"/>";
        String auto = "<w:tcW w:type=\"auto\"/>";
        String styles = MONO_10
                .replace("</w:styles>", "<w:style w:type=\"table\" w:styleId=\"Wide\"><w:tcPr>" + positive
                        + "</w:tcPr></w:style></w:styles>");
        String row = """
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3600"/></w:tcPr>%s</w:tc>
                  <w:tc><w:tcPr>%s</w:tcPr>%s</w:tc>
                  <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="7160"/></w:tcPr>%s</w:tc></w:tr>
                """;
        record Case(String header, String direct, boolean noWrap, double first, double second) {}
        for (var test : List.of(new Case(null, zero, false, 166, 64.85), new Case(null, zero, true, 166, 64.85),
                new Case(null, nil, true, 180, 110), new Case(null, auto, false, 180, 110),
                new Case(null, "<w:tcW w:type=\"pct\" w:w=\"504\"/>", true, 142.9, 244.85),
                new Case(null, auto, true, 142.9, 244.85), new Case(null, "", true, 142.9, 244.85),
                new Case(zero, positive, false, 180, 90), new Case(positive, zero, false, 180, 90),
                new Case(nil, positive, false, 180, 90))) {
            String header = test.header() == null ? "" : row.formatted(para("a"), test.header(), para("b"), para("c"));
            String content = row.formatted(para("X") + para("A foundation protects nearby neighbors"),
                    test.direct() + (test.noWrap() ? "<w:noWrap/>" : ""), para("Y") + para("B".repeat(9) + " tool".repeat(6)),
                    para("Z") + para("Many details about this public sample will normally occupy most of this longer paragraph."));
            String table = """
                    <w:tbl><w:tblPr><w:tblStyle w:val="Wide"/><w:tblW w:type="dxa" w:w="12960"/>%s</w:tblPr>
                      <w:tblGrid><w:gridCol w:w="3600"/><w:gridCol w:w="2200"/><w:gridCol w:w="7160"/></w:tblGrid>
                      <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="12960"/><w:gridSpan w:val="3"/></w:tcPr>
                      <w:p/></w:tc></w:tr>%s%s</w:tbl>
                    """.formatted(TABLE_PADDING, header, content);
            var source = docs.input(table, "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    PAGE.replace("4800", "13440").replace("2400", "6000"), styles);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require(Math.abs(x.get("Y") - x.get("X") - test.first()) < .25
                                && Math.abs(x.get("Z") - x.get("Y") - test.second()) < .25,
                        "明确的零宽、同列正宽、nil 和自动宽度须分别处理 " + test + x);
            }
        }
        // 普通表取同列最大的绝对首选宽，跨列标题和缺少 gridCol 宽度都不改变这组约束。
        String cells = """
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="%d"/>%s</w:tcPr>%s</w:tc>
                  <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="%d"/>%s</w:tcPr>%s</w:tc>
                  <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="%d"/>%s</w:tcPr>%s</w:tc></w:tr>
                """;
        String ab = cells.formatted(3600, "", para("A"), 2400, "", para("B"), 1200, "", para("C"));
        String de = cells.formatted(1800, "", para("D"), 3000, "", para("E"), 2400, "", para("F"));
        String title = """
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="5500"/><w:gridSpan w:val="2"/></w:tcPr>%s</w:tc>
                  <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1200"/></w:tcPr>%s</w:tc></w:tr>
                """.formatted(para("U"), para("V"));
        String grid = "<w:gridCol w:w=\"2400\"/>".repeat(3);
        String locked = "<w:noWrap/>";
        String math = "<w:p><w:r><w:t>B</w:t></w:r><m:oMath><m:r><m:t>∆</m:t></m:r></m:oMath></w:p>";
        String protectedRow = cells.formatted(3600, locked, para("A"), 2400, locked, math, 1200, locked, para("C"));
        record Columns(String grid, String rows, float first, float second) {}
        for (var c : List.of(new Columns("<w:gridCol/>".repeat(3), ab + de, 143.28f, 120),
                new Columns(grid, de + ab, 143.28f, 120), new Columns(grid, title + ab + de, 143.28f, 120),
                new Columns(grid, ab.replace(para("B"), math) + de, 142.56f, 121.2f),
                new Columns(grid, protectedRow, 180, 120))) {
            var content = """
                    <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="7200"/>%s</w:tblPr>
                      <w:tblGrid>%s</w:tblGrid>%s</w:tbl>
                    """.formatted(TABLE_PADDING.replace("108", "100"), c.grid(), c.rows());
            var source = docs.input(content, "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    PAGE.replace("4800", "12000"), LATIN_STYLES.replace("Calibri", "Cambria Math")
                            .replace("w:val=\"18\"", "w:val=\"24\""));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - c.first()) < .25
                                && Math.abs(x.get("C") - x.get("B") - c.second()) < .25,
                        "首选宽冲突与公式格的不可断内容应参与列宽约束 " + x);
            }
        }
    }

    private void percentSpanMinimum() throws IOException {
        String grid = """
                <w:tbl><w:tblPr><w:tblW w:w="%d" w:type="pct"/>%s%s</w:tblPr>
                  <w:tblGrid><w:gridCol w:w="2400"/><w:gridCol w:w="2400"/></w:tblGrid>%s
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="pct" w:w="2500"/>%s</w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="pct" w:w="2500"/></w:tcPr>%s</w:tc></w:tr>
                </w:tbl>
                """;
        String banner = """
                <w:tr><w:tc><w:tcPr><w:tcW w:type="pct" w:w="5000"/><w:gridSpan w:val="2"/></w:tcPr>
                  <w:p><w:pPr><w:jc w:val="right"/></w:pPr><w:r><w:t>Q</w:t></w:r></w:p></w:tc></w:tr>
                """;
        String face = MONO_10;
        for (String kind : List.of("plain", "fixed", "span", "short", "tooWide", "prior", "free", "inside", "anchor", "spanTooWide", "gap")) {
            int count = switch (kind) {
                case "short", "gap" -> 17;
                case "tooWide", "spanTooWide" -> 19;
                case "prior" -> 20;
                default -> 18;
            };
            String title = switch (kind) {
                case "free" -> "";
                case "anchor", "tooWide", "inside", "prior" -> banner.replace("</w:pPr>",
                        "</w:pPr>" + rectangle("<wp:wrapNone/>", 9, 9, 0));
                default -> banner;
            };
            String sample = grid.formatted(kind.equals("inside") ? 4800 : 5100,
                    kind.equals("fixed") ? "<w:tblLayout w:type=\"fixed\"/>" : "",
                    TABLE_PADDING.replace("108", "40"), title,
                    kind.equals("plain") ? "" : "<w:noWrap/>", para("A " + "x".repeat(count - 3) + "Z"), para("B"));
            if (kind.equals("gap")) sample = sample.replace("5100", "5001")
                    .replace("</w:tblPr>", "<w:tblCellSpacing w:type=\"dxa\" w:w=\"20\"/></w:tblPr>");
            var source = docs.input(sample, "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    PAGE, face);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                var y = positions(file, true);
                // 可还原独立列时，标题不应改变整表宽度，右端 Q 保留原位置。
                // 含锚点不具备独立列重分配条件。只有整表仍能落纸时才放宽各列。
                float width = switch (kind) {
                    case "free", "span", "anchor" -> 112.05f;
                    case "spanTooWide" -> 118.05f;
                    case "inside" -> 103.68f;
                    case "gap" -> 108.05f;
                    default -> 110.16f;
                };
                boolean whole = List.of("free", "span", "anchor", "spanTooWide", "gap", "short").contains(kind);
                require(Math.abs(x.get("B") - x.get("A") - width) < .06
                                && (Math.abs(y.get("A") - y.get("Z")) < .05) == whole,
                        "百分比缩表时不可换行的实测下限或纸面边界错误 " + kind + x + y);
                if (kind.equals("span") || kind.equals("spanTooWide") || kind.equals("anchor")) {
                    require(Math.abs(x.get("Q") - (kind.equals("anchor") ? 228.10 : 224.32)) < .05,
                            "可让出的独立列未参与分配 " + kind + x);
                }
            }
        }
    }

    private void percentGridPaper() throws IOException {
        String grid = """
                <w:tbl><w:tblPr><w:tblW w:type="pct" w:w="%d"/>%s<w:tblInd w:type="dxa" w:w="%d"/>
                  <w:jc w:val="%s"/>%s</w:tblPr><w:tblGrid><w:gridCol w:w="4521"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="pct" w:w="5000"/><w:noWrap/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """;
        String face = MONO_10;
        String gap = "<w:tblCellSpacing w:w=\"20\" w:type=\"dxa\"/>";
        String border = "<w:tblBorders><w:right w:val=\"single\" w:sz=\"16\"/></w:tblBorders>";
        // 文字 204.05 磅，格距再占 4 磅，右边框占 2 磅。4300 的首选宽超过缩进后版心时，
        // 纸面拒绝扩张必须保持原列界。右对齐不使用左缩进。
        record Probe(int pct, String extra, int edge, int tail) {}
        for (var p : List.of(new Probe(4000, gap, 399, 30), new Probe(4600, "", 479, 0),
                new Probe(4600, border, 439, 6), new Probe(4300, "", 0, 18))) {
            for (String align : List.of("left", "right")) {
                var indents = align.equals("right") ? List.of(720) : p.edge() == 0 ? List.of(0, 720)
                        : List.of(p.edge() - 1, p.edge(), p.edge() + 1);
                for (int indent : indents) {
                    String sample = grid.formatted(p.pct(), p.extra(), indent, align, TABLE_PADDING.replace("108", "0"),
                            para("A" + "_".repeat(32) + "Z")) + para("B");
                    var source = docs.input(sample, "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                            PAGE, face);
                    try (var file = docs.pdf(DocxDocument.open(source))) {
                        var x = positions(file);
                        var y = positions(file, true);
                        boolean whole = align.equals("right") || indent <= p.edge();
                        require(Math.abs(y.get("Z") - y.get("A") - (whole ? 0 : 12)) < .05
                                        && Math.abs(x.get("Z") - x.get("A") - (whole ? 198 : p.tail())) < .05,
                                "百分比表扩张后越纸或丢失原列宽 " + p + "/" + align + "/" + indent + x + y);
                    }
                }
            }
        }
    }

    private void separateGridPaper() throws IOException {
        String grid = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4400"/><w:tblCellSpacing w:w="20" w:type="dxa"/>
                  <w:tblInd w:type="dxa" w:w="%d"/>%s%s</w:tblPr>
                <w:tblGrid><w:gridCol w:w="4521"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="4320"/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """;
        String face = MONO_10;
        for (String kind : List.of("large", "fixed", "border", "separate")) {
            String fmt = switch (kind) {
                case "fixed" -> "<w:tblLayout w:type=\"fixed\"/>";
                case "border" -> "<w:tblBorders><w:right w:val=\"single\" w:sz=\"16\"/></w:tblBorders>";
                default -> "";
            };
            for (int left : List.of(38, 39, 40)) {
                String sample = grid.formatted(left, TABLE_PADDING.replace("108", "0"), fmt,
                        para("A" + "_".repeat(kind.equals("large") ? 36 : 35) + "Z")) + para("B");
                var source = docs.input(sample, "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                        PAGE, face);
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    var y = positions(file, true);
                    // 正文 222.05 磅，左右格距各 2 磅。缩进 39 缇时恰好触纸，外框和下一缇均不可越界。
                    boolean oneLine = kind.equals("separate") && left <= 39;
                    require(Math.abs(y.get("Z") - y.get("A") - (oneLine ? 0 : 12)) < .05
                                    && Math.abs(y.get("B") - y.get("Z") - 14) < .05,
                            "独立格距表扩张时须核对外框和纸面 " + kind + "/" + left + y);
                }
            }
        }
    }

    private void widthConstraints() throws IOException {
        percentSpanMinimum();
        separateGridPaper();
        percentGridPaper();
        declaredCellWidths();
        floatingSpanWidths();
        // 第 2、3 列上方的空合并格只约束两列之和。相邻图片需要额外空间时，仍应容纳各列。
        String span = """
                <w:tbl><w:tblPr>%s<w:tblW w:type="dxa" w:w="6000"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="1400"/>
                    <w:gridCol w:w="2000"/><w:gridCol w:w="1400"/></w:tblGrid>
                  <w:tr><w:tc><w:p/></w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3400"/><w:gridSpan w:val="2"/>%s</w:tcPr><w:p/></w:tc>
                    <w:tc><w:p/></w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1200"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1400"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2000"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1400"/></w:tcPr>%s</w:tc></w:tr>
                  <w:tr><w:tc><w:p>%s</w:p></w:tc><w:tc><w:p/></w:tc><w:tc><w:p/></w:tc><w:tc><w:p/></w:tc></w:tr>
                </w:tbl>
                """;
        for (String kind : List.of("plain", "noWrap", "partial", "image")) {
            boolean image = kind.equals("image");
            String drawing = image ? rectangle("", 84, 8, 0)
                    .replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                    .replace("</wp:anchor>", "</wp:inline>") : "";
            String body = span.formatted(TABLE_PADDING.replace("108", "40"), kind.equals("plain") ? "" : "<w:noWrap/>",
                    para("A"), para("WIDTH"), para("C"), para("Z"), drawing);
            if (kind.equals("partial")) body = body.replace("w:type=\"dxa\" w:w=\"2000\"", "w:type=\"auto\" w:w=\"0\"");
            var source = docs.input(body, "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    PAGE.replace("4800", "7200"), LATIN_STYLES);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require(Math.abs(x.get("W") - x.get("A") - (image ? 88 : 60)) < .2
                                && Math.abs(x.get("C") - x.get("W") - 70) < .2
                                && Math.abs(x.get("Z") - x.get("C") - 100) < .2,
                        "跨格保护按声明的列界分配，邻图仍须容纳 " + kind + x);
            }
        }
        String padding = TABLE_PADDING.replace("108", "60");
        String styles = MONO_10;
        String parent = """
                <w:tbl><w:tblPr>%1$s<w:tblW w:type="pct" w:w="5000"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="2160"/><w:gridCol w:w="2160"/></w:tblGrid>
                  <w:tr><w:tc>%2$s</w:tc><w:tc>%3$s
                    <w:tbl><w:tblPr>%1$s<w:tblW w:type="%4$s" w:w="%5$d"/></w:tblPr>
                      <w:tblGrid><w:gridCol w:w="1000"/><w:gridCol w:w="1000"/></w:tblGrid>
                      <w:tr><w:tc>%6$s</w:tc><w:tc>%7$s</w:tc></w:tr></w:tbl>
                  <w:p/></w:tc></w:tr>
                </w:tbl>
                """;
        record Nested(String unit, int value, float outer, float inner) {}
        for (var sizes : List.of(new Nested("auto", 0, 107.76f, 12), new Nested("pct", 1250, 107.76f, 12),
                new Nested("pct", 2500, 107.76f, 20.4f), new Nested("pct", 5000, 107.76f, 40.8f),
                new Nested("dxa", 2000, 54.72f, 40.08f))) {
            var body = parent.formatted(padding, para("Aaaaa"), para("B"), sizes.unit(), sizes.value(),
                    para("I"), para("Jj"));
            var source = docs.input(body, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - sizes.outer()) < .25
                                && Math.abs(x.get("J") - x.get("I") - sizes.inner()) < .25,
                        "先按多列内表的内容分配父列，再以父格净宽求内表百分比 " + sizes + x);
            }
        }
        String table = """
                <w:tbl><w:tblPr>%s<w:tblW w:type="dxa" w:w="4320"/>%s</w:tblPr>
                  <w:tblGrid><w:gridCol w:w="3000"/><w:gridCol w:w="1320"/></w:tblGrid>%s
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3000"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1320"/></w:tcPr>%s<w:p>%s</w:p></w:tc></w:tr>
                </w:tbl>
                """;
        String title = """
                <w:tr><w:tc><w:tcPr><w:tcW w:type="auto" w:w="0"/><w:gridSpan w:val="2"/></w:tcPr>
                  <w:p><w:r><w:t>T</w:t></w:r></w:p></w:tc></w:tr>
                """;
        for (var heading : List.of("", title)) for (String kind : List.of("single", "pair", "fixed")) {
            boolean pair = kind.equals("pair");
            var art = rectangle("", pair ? 46 : 92, 12, 0)
                    .replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                    .replace("</wp:anchor>", "</wp:inline>");
            var fixed = kind.equals("fixed") ? "<w:tblLayout w:type=\"fixed\"/>" : "";
            var body = table.formatted(padding, fixed, heading, para("A"), para("B"), art.repeat(pair ? 2 : 1));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - (kind.equals("single") ? 118 : 150)) < .1,
                        "跨列标题不应取消图片宽度约束，连续图片可分行，固定表保留列界 " + kind + x);
            }
        }
        String merged = """
                <w:tbl><w:tblPr>%s<w:tblW w:type="auto" w:w="0"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="2140"/><w:gridCol w:w="860"/><w:gridCol w:w="1320"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2140"/><w:vMerge w:val="restart"/></w:tcPr>
                    <w:p><w:r><w:t>A</w:t><w:br/><w:t>a</w:t></w:r></w:p></w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="860"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1320"/></w:tcPr>%s%s</w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2140"/><w:vMerge/></w:tcPr><w:p/></w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="860"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1320"/></w:tcPr>%s</w:tc></w:tr>%s
                </w:tbl>
                """;
        for (var heading : List.of("", title.replace("w:val=\"2\"", "w:val=\"3\""))) {
            String body = merged.formatted(padding, para("B"), para("C"), para("b".repeat(14)),
                    para("U"), para("V"), heading);
            var source = docs.input(body, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - 88.8) < .25,
                        "纵向合并格中的手动换行不应取消相邻列的长词下限 " + x);
            }
        }
    }

    private void spanWidths() throws IOException {
        String cell = """
                <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="%d"/><w:gridSpan w:val="%d"/></w:tcPr>%s</w:tc>
                """;
        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4000"/>%s</w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1300"/><w:gridCol w:w="700"/><w:gridCol w:w="700"/>
                    <w:gridCol w:w="1300"/></w:tblGrid><w:tr>%s</w:tr><w:tr>%s</w:tr>
                </w:tbl>
                """;
        String first = cell.formatted(1300, 1, para("A")) + cell.formatted(700, 1, para("B"))
                + cell.formatted(700, 1, para("C")) + cell.formatted(1300, 1, para("D"));
        String last = cell.formatted(1300, 1, para("L")) + cell.formatted(1400, 2, para("MMMMMMMMMMMM"))
                + cell.formatted(1300, 1, para("R"));
        for (boolean fixed : List.of(true, false)) {
            String body = table.formatted(fixed ? "<w:tblLayout w:type=\"fixed\"/>" : "", first, last);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var x = positions(file);
                float span = x.get("D") - x.get("B");
                require((fixed ? Math.abs(span - 70) < .1 : span > 90) && Math.abs(x.get("D") - x.get("R")) < .1,
                        "跨列格和相邻行须共用网格，自动表按连续长词重分列宽 " + x);
            }
        }
        // 两列首选 180、360 磅，独立格最长词各 36、144 磅。跨格先后出现短词和 660 磅长词。
        // 调换行序、保存上次排版的列宽都不应再次压缩首列。
        String paper = PAGE.replace("4800", "9480");
        String font = STYLES.replace("Calibri", "Courier New").replace("val=\"18\"", "val=\"20\"");
        String labels = cell.formatted(3600, 1, para("A")) + cell.formatted(7200, 1, para("B"));
        // 各格的 tcW 都是自动。跨格要求变宽时，有余量的列可以扩大，已达首选宽的首列应保持原宽。
        String auto = cell.replace("dxa", "auto");
        String heading = auto.formatted(0, 1, para("ABCD")) + auto.formatted(0, 1, para("Q" + " x".repeat(8)))
                + auto.formatted(0, 1, para("R" + " x".repeat(12))) + auto.formatted(0, 1, para("T" + " x".repeat(8)));
        for (int count : List.of(3, 4)) {
            float firstWidth = 0;
            for (int length : List.of(1, 17)) {
                String content = auto.formatted(0, count, para("M".repeat(length)))
                        + (count == 4 ? "" : auto.formatted(0, 1, para("Y")));
                var source = docs.input(table.formatted("", heading, content), "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", MODERN), PAGE, font);
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    var x = positions(file);
                    float actual = x.get("Q") - x.get("A");
                    if (length == 1) firstWidth = actual;
                    else require(Math.abs(firstWidth - actual) < .2,
                            "跨格不应扩大已达首选宽的列 " + count + " " + firstWidth + " " + x);
                }
            }
        }
        String words = cell.formatted(3600, 1, para("X".repeat(6))) + cell.formatted(7200, 1, para("X".repeat(24)));
        String shortRow = "<w:tr>" + cell.formatted(10800, 2, para("X".repeat(42))) + "</w:tr>";
        String longRow = "<w:tr>" + cell.formatted(10800, 2, para("X".repeat(110))) + "</w:tr>";
        for (boolean saved : List.of(false, true)) {
            String body = """
                    <w:tbl><w:tblPr><w:tblW w:type="auto" w:w="0"/>
                      <w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar>
                    </w:tblPr><w:tblGrid><w:gridCol w:w="%d"/><w:gridCol w:w="%d"/></w:tblGrid>
                    <w:tr>%s</w:tr><w:tr>%s</w:tr>%s</w:tbl>
                    """.formatted(saved ? 2700 : 3600, saved ? 6300 : 7200, labels, words,
                    saved ? longRow + shortRow : shortRow + longRow);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), paper, font)))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - 135) < .2,
                        "合并格按独立格的首选宽与不可断宽分配，不能重复按旧列宽压缩 " + x);
            }
        }
        // 六个等宽字和边距占 40 磅，八个把首列撑至 52 磅。跨格还需第二列提供 42 磅。
        // 同时覆盖第二列恰好够宽和有余量两种情况。末列的空格不能挤走首列或跨格的末字。
        String empty = cell.formatted(20, 1, "<w:p/>");
        String shared = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="%d"/>
                  <w:tblCellMar><w:left w:w="40" w:type="dxa"/><w:right w:w="40" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="800"/><w:gridCol w:w="%d"/><w:gridCol w:w="20"/></w:tblGrid>
                  <w:tr>%s%s%s</w:tr><w:tr>%s%s</w:tr></w:tbl>
                """;
        for (int count : List.of(6, 8)) {
            for (int second : List.of(900, 840)) {
                String body = shared.formatted(820 + second, second,
                        cell.formatted(800, 1, para("A" + "X".repeat(count - 1))),
                        cell.formatted(second, 1, para("B")), empty,
                        cell.formatted(800 + second, 2, para("Y".repeat(count + 6) + "Z")), empty);
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("c", "settings", "settings.xml"),
                        Map.of("word/settings.xml", MODERN), PAGE, font)))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    require(Math.abs(x.get("B") - x.get("A") - (6 * count + 4)) < .2
                                    && Math.abs(y.get("X") - y.get("A")) < .2
                                    && Math.abs(y.get("Z") - y.get("Y")) < .2,
                            "跨格应保留已撑宽的首列及两行末字 " + count + "/" + second + " " + x + " " + y);
                }
            }
        }
    }

    private void negativeCellWidth() throws IOException {
        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4000"/>%s</w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1100"/><w:gridCol w:w="2900"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1100"/></w:tcPr>
                    <w:p><w:pPr><w:ind w:right="%d"/></w:pPr><w:r><w:t>MMMMMMMMMM</w:t></w:r></w:p>
                    <w:p><w:pPr><w:ind w:right="%d"/><w:jc w:val="right"/></w:pPr><w:r><w:t>R</w:t></w:r></w:p>
                  </w:tc><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2900"/></w:tcPr>%s</w:tc></w:tr>
                </w:tbl>
                """;
        for (boolean legacy : List.of(true, false)) for (boolean fixed : List.of(true, false)) {
            float previous = 0;
            for (int right : List.of(0, -200, 200)) {
                String body = table.formatted(fixed ? "<w:tblLayout w:type=\"fixed\"/>" : "", right, right, para("B"));
                try (var file = docs.pdf(DocxDocument.open(legacy ? docs.input(body, "", "", Map.of()) : docs.modern(body)))) {
                    var x = positions(file);
                    if (right == 0) previous = x.get("B");
                    float more = fixed || !legacy && right < 0 ? 0 : right / 20f;
                    require(Math.abs(x.get("B") - previous - more) < .1f,
                            "新版自动列宽不因负右缩进变窄，固定表宽不受影响 " + x);
                    if (right < 0) require(x.get("R") > x.get("B"), "负缩进仍应移动右对齐的实际文字 " + x);
                }
            }
        }
    }

    private void mergedTableWidth() throws IOException {
        String tails = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="3000"/>%s</w:tblPr>
                <w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="1200"/><w:gridCol w:w="600"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1200"/></w:tcPr>%s</w:tc>
                <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="%d"/></w:tcPr>%s
                <w:p><w:pPr><w:jc w:val="right"/></w:pPr><w:r><w:t>D</w:t></w:r></w:p></w:tc></w:tr>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3000"/><w:gridSpan w:val="%d"/></w:tcPr>%s</w:tc></w:tr>
                </w:tbl><w:p/>""";
        for (boolean fixed : List.of(false, true)) {
            for (int span : new int[]{2, 3}) {
                String body = tails.formatted(fixed ? "<w:tblLayout w:type=\"fixed\"/>" : "",
                        para("A"), span == 2 ? 1800 : 1200, para("B"), span, para("C"));
                var doc = DocxDocument.open(docs.input(body, "", rel("c", "settings", "settings.xml"),
                        Map.of("word/settings.xml", MODERN)));
                try (var pdf = docs.pdf(doc)) {
                    var x = positions(pdf);
                    require((x.get("D") - x.get("A") > 120) == (span == 2),
                            "行尾只有在网格确无引用时才补至表宽 " + x);
                    require(Math.abs(x.get("B") - x.get("A") - 60) < .1,
                            "末格不足由本格补宽，不能挤动前列 " + x);
                }
            }
        }

        if (!docs.hasFont("calibri.ttf")) return;
        // Word 15，12 磅 Calibri。末行 439.0078125 磅的不可断文字需要撑宽行尾留空的跨列格。
        String widePage = PAGE.replace("4800", "11906")
                .replace("w:left=\"240\" w:right=\"240\"", "w:left=\"1701\" w:right=\"1701\"");
        String wideCell = """
                <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="%d"/><w:gridSpan w:val="%d"/></w:tcPr>
                <w:p><w:pPr><w:jc w:val="right"/></w:pPr><w:r><w:t>%s</w:t></w:r></w:p></w:tc>""";
        String wideTable = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="8684"/>
                <w:tblBorders><w:left w:val="single" w:sz="4"/><w:right w:val="single" w:sz="4"/></w:tblBorders>
                <w:tblCellMar><w:left w:type="dxa" w:w="108"/><w:right w:type="dxa" w:w="108"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="5581"/><w:gridCol w:w="3416"/><w:gridCol w:w="%d"/></w:tblGrid>
                <w:tr>%s</w:tr><w:tr>%s</w:tr><w:tr>%s</w:tr><w:tr>%s</w:tr></w:tbl><w:p/>""";
        for (int saved : new int[]{11, 600}) for (int reserve : new int[]{14, 600}) {
            String after = "<w:trPr><w:gridAfter w:val=\"1\"/><w:wAfter w:type=\"dxa\" w:w=\"" + reserve + "\"/></w:trPr>";
            String body = wideTable.formatted(saved, after + wideCell.formatted(8670, 2, "P000A"),
                    wideCell.formatted(5198, 1, "P001A") + wideCell.formatted(3486, 2, "P002B"),
                    wideCell.formatted(8684, 3, "P003A"), after + wideCell.formatted(8670, 2, "M".repeat(41) + "0ed"));
            var path = docs.input(body, "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    widePage, STYLES.replace("w:sz w:val=\"18\"", "w:sz w:val=\"24\""));
            try (var doc = docs.pdf(DocxDocument.open(path))) {
                var x = positions(doc);
                require(Math.abs(x.get("1") - (reserve == 14 ? 329.69f : 331.39f)) < .1
                        && Math.abs(x.get("P") - (reserve == 14 ? 498.78f : 502.18f)) < .1,
                        "留空宽度参与跨格分配，旧网格不能作为原始格宽 " + x);
            }
        }

        String table = """
                <w:tbl><w:tblPr>%s<w:tblW w:type="dxa" w:w="3600"/>%s
                <w:tblCellMar><w:left w:type="dxa" w:w="108"/><w:right w:type="dxa" w:w="108"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1800"/><w:gridCol w:w="1800"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1800"/></w:tcPr>%s</w:tc>
                <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1800"/></w:tcPr>%s</w:tc></w:tr>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3600"/><w:gridSpan w:val="2"/></w:tcPr>%s</w:tc></w:tr>
                </w:tbl><w:p/>""";
        String floating = """
                <w:tblpPr w:horzAnchor="margin" w:vertAnchor="text" w:tblpXSpec="center" w:tblpY="100"/>""";
        String page = PAGE.replace("w:left=\"240\" w:right=\"240\"", "w:left=\"720\" w:right=\"720\"");
        for (String position : List.of(floating, "<w:jc w:val=\"center\"/>")) {
            for (boolean fixed : List.of(false, true)) {
                String body = table.formatted(position, fixed ? "<w:tblLayout w:type=\"fixed\"/>" : "",
                        para("A"), para("B"), para("M".repeat(27)));
                var path = docs.input(body, "", rel("c", "settings", "settings.xml"),
                        Map.of("word/settings.xml", MODERN), page, STYLES);
                try (var doc = docs.pdf(DocxDocument.open(path))) {
                    var x = positions(doc);
                    float width = x.get("B") - x.get("A");
                    require(fixed ? Math.abs(width - 90) < .1 : width > 100 && width < 117,
                            "通栏长词应撑开自动表，固定表保留原宽 " + x);
                    require(Math.abs(x.get("B") - 125.4f) < 1, "居中表应按最终宽度定位 " + x);
                }
            }
        }
    }

    private void mixedCellWidths(String grid, String font) throws IOException {
        // 百分比只锁住中列，剩下的宽度归自动列。不能先将余量按比例分给首列。
        String flexible = grid.formatted("", "dxa", 2000, para("A"), "pct", 500, para("B"),
                "auto", 0, para("C"));
        try (var file = docs.pdf(DocxDocument.open(docs.input(flexible, "", "", Map.of(), PAGE, font)))) {
            var x = positions(file);
            require(Math.abs(x.get("B") - x.get("A") - 100) < .1
                            && Math.abs(x.get("C") - x.get("B") - 20) < .1,
                    "定宽列与百分比列不得抢占短文本自动列的剩余宽度 " + x);
        }

        // 200 磅表，首列 10% 放不下 36 磅的整词。其余两列各让 8 磅，
        // 次列有 54 磅长词时只能让 6 磅。下行缺省格宽不应改变上行给出的比例。
        for (String second : List.of("x", "xxxxxxxxx")) {
            String first = grid.formatted("", "pct", 500, para("A"), "pct", 1500, para("B"),
                    "pct", 3000, para("C"));
            String next = grid.formatted("", "pct", 500, para("abcdef"), "pct", 1500, para(second),
                    "pct", 3000, para("z"));
            String row2 = next.substring(next.indexOf("<w:tr>"));
            for (String row : List.of(row2, row2.replaceAll("<w:tcW [^>]+/>", ""))) {
                String body = first.replace("</w:tbl>", row);
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, font)))) {
                    var x = positions(file);
                    double boundary = second.length() == 1 ? 88 : 90;
                    require(Math.abs(x.get("B") - x.get("A") - 36) < .1
                                    && Math.abs(x.get("C") - x.get("A") - boundary) < .1,
                            "完整百分比列应均摊缺口并保护不可断内容 " + x);
                }
            }
        }
        String mixed = grid.formatted("", "dxa", 1200, para("A"), "pct", 1000, para("B"),
                "auto", 0, para("C " + "word ".repeat(9)));
        try (var file = docs.pdf(DocxDocument.open(docs.input(mixed, "", "", Map.of(), PAGE, font)))) {
            var x = positions(file);
            require(Math.abs(x.get("B") - x.get("A") - 60) < .1 && Math.abs(x.get("C") - x.get("A") - 100) < .1,
                    "自动列中的长段落不能挤掉已给百分比列和绝对列预留的宽度 " + x);
        }
        // 300 磅表格，三列共用 24 磅格间距，百分比在净宽 276 磅上分配。
        String paper = PAGE.replace("4800", "6480");
        String wide = grid.replace("4000", "6000");
        String spacing = "<w:tblCellSpacing w:type=\"dxa\" w:w=\"60\"/>";
        for (String layout : List.of("", "<w:tblLayout w:type=\"fixed\"/>")) {
            String body = wide.replace("<w:tr>", "<w:tr><w:trPr>" + spacing + "</w:trPr>").formatted(
                    spacing + layout, "pct", 2500, para("A"), "pct", 2000, para("B"), "auto", 0, para("C"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), paper, font)))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - 144) < .1 && Math.abs(x.get("C") - x.get("A") - 260.4) < .1,
                        "格间距只分配一次 " + layout + x);
            }
        }
        for (int first : List.of(3300, 2000)) {
            String body = wide.formatted("", "pct", first, para("A"), "pct", 5300 - first, para("B"), "auto", 0, para("C"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), paper, font)))) {
                var x = positions(file);
                float available = x.get("C") - x.get("A");
                require(Math.abs(available - 294) < .1 && Math.abs(x.get("B") - x.get("A") - available * first / 5000) < .1,
                        "百分比相加超出表宽时按列序截断，仍给自动列留出一个字符 " + x);
            }
        }
        String single = """
                <w:tbl><w:tblPr><w:tblW w:type="auto" w:w="0"/><w:jc w:val="right"/>
                <w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="4000"/></w:tblGrid>%s%s</w:tbl>
                """;
        String row = "<w:tr><w:tc><w:tcPr><w:tcW w:type=\"%s\" w:w=\"%d\"/></w:tcPr>%s</w:tc></w:tr>";
        String absolute = row.formatted("dxa", 1200, para("A"));
        String explicit = row.formatted("dxa", 1200, para("Z word word word"));
        try (var file = docs.pdf(DocxDocument.open(docs.input(single.formatted(absolute, explicit), "", "", Map.of(), PAGE, font)))) {
            var x = positions(file);
            require(Math.abs(x.get("A") - 168) < .15, "同列首选宽度一致时不得采用过宽的旧网格 " + x);
        }
        String auto = row.formatted("auto", 0, para("Z word word word"));
        for (boolean first : List.of(true, false)) {
            String body = first ? single.formatted(absolute, auto) : single.formatted(auto, absolute);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, font)))) {
                var x = positions(file);
                require(Math.abs(x.get("A") - (first ? 132 : 168)) < .15,
                        "首个绝对宽度之后的自动格可以撑宽本列 " + first + x);
            }
        }
        // 指定表宽时同样遵守顺序。增加不改变需求的跨列标题，不能让后续自动格失去首选宽。
        String uniform = grid.replace("4000", "3600").replace("1600", "1200")
                .formatted("", "dxa", 1200, para("A"), "dxa", 1200, para("B"), "dxa", 1200, para("C"));
        String declared = uniform.substring(uniform.indexOf("<w:tr>"), uniform.indexOf("</w:tbl>"));
        String title = "<w:tr><w:tc><w:tcPr><w:tcW w:type=\"dxa\" w:w=\"3600\"/>"
                + "<w:gridSpan w:val=\"3\"/></w:tcPr>" + para("H") + "</w:tc></w:tr>";
        String middle = """
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1200"/></w:tcPr><w:p/></w:tc>
                <w:tc><w:tcPr><w:tcW w:type="auto" w:w="0"/></w:tcPr>
                  <w:p><w:pPr><w:ind w:left="%d"/>%s</w:pPr><w:r><w:t>12345 12345</w:t>%s</w:r></w:p>%s</w:tc>
                <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1200"/></w:tcPr><w:p/></w:tc></w:tr>
                """;
        // 段末与格末用不同的 Times New Roman 标记。手动换行和回车则取所在 run（Courier New 10 磅）。
        String mark = "<w:rPr><w:rFonts w:ascii=\"Times New Roman\" w:hAnsi=\"Times New Roman\"/><w:sz w:val=\"32\"/></w:rPr>";
        record Probe(boolean first, int indent, String line, String after, float width) {}
        for (var probe : List.of(
                new Probe(false, 0, "", "", 60), new Probe(true, 0, "", "", 64.5f),
                new Probe(false, -1, "", "", 60), new Probe(true, -1, "", "", 68.6f),
                new Probe(true, -120, "", "", 64.5f),
                new Probe(true, -20, "", "", 69.3f), new Probe(true, -20, "", "<w:p/>", 68.75f),
                new Probe(true, -20, "<w:br/><w:t>D</w:t>", "", 71.85f),
                new Probe(true, -20, "<w:cr/><w:t>D</w:t>", "", 68))) {
            String data = middle.formatted(probe.indent(), probe.indent() == -20 ? mark : "", probe.line(), probe.after());
            String rows = (probe.indent() < 0 ? title : "") + (probe.first() ? declared + data : data + declared);
            String body = uniform.replace(declared, rows);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, font)))) {
                var x = positions(file);
                float actual = x.get("C") - x.get("B");
                require(Math.abs(actual - probe.width()) < .2f,
                        "跨列标题、负缩进或声明顺序错误改变自动列宽 " + probe + " " + x);
            }
        }
        // 左右各半磅边距。未将后续自动格的首选宽向上取整到整缇时，中列先丢一缇，末词掉行。
        String narrow = grid.replace("4000", "2800").replace("1200", "800").replace("1600", "1200")
                .replace("w:w=\"0\"", "w:w=\"10\"");
        String heading = narrow.formatted("", "dxa", 800, para("A"), "dxa", 1200, para("B"), "dxa", 800, para("C"));
        String line = """
                <w:p><w:pPr><w:ind w:left="-20"/></w:pPr><w:r><w:t>12345 67890</w:t></w:r>
                <w:r><w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman"/>
                  <w:sz w:val="16"/></w:rPr><w:cr/></w:r><w:r><w:t>D</w:t></w:r></w:p>
                """;
        String next = narrow.formatted("", "dxa", 800, para("A"), "auto", 0, line, "dxa", 800, para("C"));
        String example = heading.replace("</w:tbl>", next.substring(next.indexOf("<w:tr>")));
        try (var file = docs.pdf(DocxDocument.open(docs.input(example, "", rel("c", "settings", "settings.xml"),
                Map.of("word/settings.xml", MODERN), PAGE, font)))) {
            var y = positions(file, true);
            require(y.get("1").equals(y.get("0")) && y.get("D") > y.get("0"), "自动格首选宽被提前截断 " + y);
        }
    }

    private void columnWidths() throws IOException {
        // 首列 50 磅，等宽字每字 6 磅。段落允许的断点应参与最小列宽，不能把右列挤走。
        String words = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4000"/>
                  <w:tblCellMar><w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="1000"/><w:gridCol w:w="3000"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1000"/></w:tcPr>%s</w:tc>
                  <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3000"/></w:tcPr><w:p><w:r><w:t>X</w:t></w:r></w:p></w:tc></w:tr>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="4000"/><w:gridSpan w:val="2"/></w:tcPr>
                  <w:p/></w:tc></w:tr></w:tbl>
                """;
        String font = STYLES.replace("Calibri", "Courier New")
                .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"20\"/><w:lang w:val=\"de-DE\"/>");
        // 表首选宽度 220 磅大于版心 216 磅。首列 15 磅不足以容纳一个词，保存的网格已撑宽到 18.05 磅。
        String saved = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4400"/><w:tblInd w:type="dxa" w:w="%d"/>
                  <w:tblCellMar><w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="361"/><w:gridCol w:w="4100"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="300"/><w:noWrap/></w:tcPr>%s</w:tc>
                  <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="4100"/><w:noWrap/></w:tcPr>%s</w:tc></w:tr>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="4400"/><w:gridSpan w:val="2"/></w:tcPr>
                  <w:p/></w:tc></w:tr></w:tbl>
                """;
        for (int indent : List.of(0, 120)) {
            String body = saved.formatted(indent, para("ABC"), para("X"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, font)))) {
                var x = positions(file);
                var y = positions(file, true);
                require((y.get("A").equals(y.get("C"))) == (indent == 0)
                                && (indent != 0 || Math.abs(x.get("X") - x.get("A") - 18.05f) < .05f),
                        "仅在纸面容得下时保留撑宽过的网格 " + indent + " " + x + " " + y);
            }
        }
        // 版心 216 磅，缩进 36 磅。只在靠左且表宽未超过剩余空间时压缩两个长词。
        for (String alignment : List.of("left", "center", "right", "wide")) {
            boolean wide = alignment.equals("wide");
            String table = """
                    <w:tbl><w:tblPr><w:tblW w:type="%s" w:w="%s"/><w:jc w:val="%s"/><w:tblInd w:type="dxa" w:w="%s"/>
                    <w:tblCellMar><w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar></w:tblPr>
                    <w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="1600"/></w:tblGrid>
                    <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2000"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1600"/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                    """.formatted(wide ? "pct" : "dxa", wide ? "5085" : "3600", wide ? "left" : alignment,
                    wide ? 0 : 720, para("A" + "x".repeat(wide ? 28 : 24)), para("B" + "x".repeat(6) + "Z"));
            var doc = DocxDocument.open(docs.input(table, "", rel("s1", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, font));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                double first = wide ? 174 : alignment.equals("left") ? 180 * 25.0 / 33 : 150;
                if (wide) {
                    var y = positions(file, true);
                    require(y.get("B").equals(y.get("Z")), "明示超出版心且纸面有余量时不应把词尾挤到下一行");
                }
                require(Math.abs(x.get("B") - x.get("A") - first) < .1,
                        "自动列宽应保留起始缩进，居中和靠右不扣缩进 " + alignment + x);
            }
            if (!wide) {
                // 旧版按格内文字边距确定可伸展宽度，居中和靠右也扣缩进。
                // 末尾空跨格及首格的 auto 声明都不应改变这条限制。
                byte[] legacy = new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8);
                String merged = table.replace("</w:tbl>", """
                        <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3600"/>
                        <w:gridSpan w:val="2"/></w:tcPr><w:p/></w:tc></w:tr></w:tbl>""");
                String mixed = table.replace("<w:tcW w:type=\"dxa\" w:w=\"2000\"/>", "<w:tcW w:type=\"auto\" w:w=\"0\"/>");
                for (String body : List.of(table, merged, mixed)) {
                    var old = DocxDocument.open(docs.input(body, "", rel("s1", "settings", "settings.xml"),
                            Map.of("word/settings.xml", legacy), PAGE, font));
                    try (var file = docs.pdf(old)) {
                        var x = positions(file);
                        require(Math.abs(x.get("B") - x.get("A") - 180 * 25.0 / 33) < .1,
                                "旧版分配长词前应扣除表缩进 " + alignment + x);
                    }
                }
            }
        }
        String hyphens = new String(MODERN, UTF_8).replace("<w:compat>", "<w:autoHyphenation/><w:compat>");
        for (var enabled : List.of(false, true)) {
            String prefix = enabled ? "" : "<w:suppressAutoHyphens/>";
            String body = words.formatted("<w:p><w:pPr>" + prefix + "</w:pPr><w:r><w:t>Meilenstein</w:t></w:r></w:p>");
            var doc = DocxDocument.open(docs.input(body, "", rel("s1", "settings", "settings.xml"),
                    Map.of("word/settings.xml", hyphens.getBytes(UTF_8)), PAGE, font));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                require(Math.abs(x.get("X") - x.get("M") - (enabled ? 50 : 66)) < .1
                                && x.containsKey("-") == enabled,
                        "自动断字和段落禁断应与实际断行一致 " + x);
            }
        }
        String marked = words.formatted("""
                <w:p><w:r><w:rPr><w:strike/></w:rPr><w:t>ABCDEFGH I</w:t></w:r></w:p>
                """);
        try (var file = docs.pdf(DocxDocument.open(docs.input(marked, "", "", Map.of(), PAGE, font)))) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("X") - x.get("A") - 50) < .1 && y.get("I") > y.get("H"),
                    "带删除线的可换行空格不应增加前词的不可断宽度 " + x);
        }

        String grid = """
                <w:tbl><w:tblPr><w:tblCellMar>
                  <w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/>
                </w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="1000"/><w:gridCol w:w="3000"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr>%s</w:tcPr>%s</w:tc><w:tc><w:tcPr>%s</w:tcPr>%s</w:tc></w:tr>
                <w:tr><w:tblPrEx><w:tblCellMar><w:left w:type="dxa" w:w="100"/></w:tblCellMar></w:tblPrEx>
                  <w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr>%s</w:tc></w:tr>
                <w:tr><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """;
        for (boolean defined : new boolean[]{false, true}) {
            String cell = "<w:tcW w:type=\"dxa\" w:w=\"%d\"/>";
            String body = grid.formatted(defined ? cell.formatted(1000) : "", para("A"),
                    defined ? cell.formatted(3000) : "", para("B"), para("C"), para("D"));
            var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                require(defined ? Math.abs(x.get("B") - 62) < .1 : x.get("B") > 14 && x.get("B") < 28,
                        "未设置列宽时应按内容测量，自动合并格不应覆盖独立列宽");
                require(Math.abs(x.get("C") - 17) < .1 && Math.abs(x.get("D") - 12) < .1,
                        "表格行单独设置的内边距未生效或影响其他行");
            }
        }
        String explicitTableWidth = grid.replace("<w:tblPr>", "<w:tblPr><w:tblW w:type=\"dxa\" w:w=\"4000\"/>");
        String auto = "<w:tcW w:type=\"auto\" w:w=\"0\"/>";
        for (boolean first : new boolean[]{true, false}) {
            String body = explicitTableWidth.formatted(first ? "<w:tcW w:type=\"dxa\" w:w=\"1000\"/>" : auto, para("A"),
                    first ? auto : "<w:tcW w:type=\"pct\" w:w=\"1250\"/>", para("B"), para("C"), para("D"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - (first ? 50 : 150)) < .1,
                        "指定表宽时应优先将多余宽度分给自动列");
            }
        }
        // 216 磅减去三列各 12 磅的内边距，余下 180 磅按三个长词的字宽 6:40:8 分配。
        String ratio = "<w:tcW w:type=\"pct\" w:w=\"1500\"/>";
        for (String header : List.of(ratio, "<w:tcW w:type=\"dxa\" w:w=\"2000\"/>")) {
            String body = explicitTableWidth.replace("<w:tr><w:tc>", """
                    <w:tr><w:tc><w:tcPr>%s</w:tcPr>%s</w:tc><w:tc><w:tcPr>%s</w:tcPr>%s</w:tc></w:tr>
                    <w:tr><w:tc>""".formatted(header, para("X"), auto, para("Y"))).formatted(
                    ratio, para("A"), auto, para("B " + "long phrase ".repeat(5)), para("C"), para("D"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - 60) < .05, "自动列挤占了百分比列的首选宽度 " + x);
            }
        }
        String crowded = explicitTableWidth.formatted(ratio.replace("1500", "4500"), para("A"),
                auto, para("ZXWVUTSRQPONMLK"), para("C"), para("D"));
        try (var file = docs.pdf(DocxDocument.open(docs.input(crowded, "", "", Map.of())))) {
            var y = positions(file, true);
            require(Math.abs(y.get("Z") - y.get("K")) < .05, "首选百分比不应拆开相邻列的单词 " + y);
        }
        String narrow = """
                <w:tbl><w:tblPr><w:tblW w:type="pct" w:w="5000"/><w:tblCellMar>
                <w:left w:type="dxa" w:w="120"/><w:right w:type="dxa" w:w="120"/>
                </w:tblCellMar></w:tblPr><w:tblGrid>
                <w:gridCol w:w="1440"/><w:gridCol w:w="1440"/><w:gridCol w:w="1440"/></w:tblGrid>
                <w:tr><w:tc>%s%s</w:tc><w:tc>%s%s</w:tc><w:tc>%s%s</w:tc></w:tr></w:tbl>
                """.formatted(para("Q"), para("W".repeat(6)), para("R"), para("W".repeat(40)), para("Z"), para("W".repeat(8)));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(narrow)))) {
            var x = positions(file);
            require(Math.abs(x.get("R") - x.get("Q") - 32) < .15 && Math.abs(x.get("Z") - x.get("Q") - 177.33) < .15,
                    "自动列被长词撑满时应保留各列的内边距 " + x);
        }
        String prefer = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4000"/>%s
                <w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="1600"/><w:gridCol w:w="1200"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:type="%s" w:w="%d"/></w:tcPr>%s</w:tc>
                <w:tc><w:tcPr><w:tcW w:type="%s" w:w="%d"/></w:tcPr>%s</w:tc>
                <w:tc><w:tcPr><w:tcW w:type="%s" w:w="%d"/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """;
        mixedCellWidths(prefer, font);
        for (String flag : List.of("<w:noWrap/>", "<w:noWrap w:val=\"0\"/>", "")) {
            boolean keep = flag.equals("<w:noWrap/>");
            String cells = prefer.replace("</w:tcPr>", flag + "</w:tcPr>");
            String body = cells.formatted("", "dxa", 1200, para("A"), "dxa", 2200, para("B"), "dxa", 800, para("C"));
            var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                float third = x.get("C") - x.get("A");
                require(keep ? Math.abs(third - 170) < .05 : third < 169, "自动布局丢失绝对宽度保护 " + x);
            }
        }
        for (String kind : List.of("auto", "pct", "fixed")) {
            boolean fixed = kind.equals("fixed");
            String layout = fixed ? "<w:tblLayout w:type=\"fixed\"/>" : "";
            String body = prefer.replaceFirst("</w:tcPr>", "<w:noWrap/></w:tcPr>").formatted(layout,
                    fixed ? "pct" : kind, kind.equals("auto") ? 0 : 500, para("K one two three Z"),
                    "pct", 3000, para("B"), "pct", 1500, para("C"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                var y = positions(file, true);
                require((y.get("Z") > y.get("K") + 1) == fixed, "只有自动布局按整行保留无换行列 " + kind + y);
            }
        }
        // 绝对列宽之和大于版心时，应先保留相邻列能容下一个整词的宽度。
        String pressured = prefer.replaceFirst("</w:tcPr>", "<w:noWrap/></w:tcPr>").formatted("",
                "dxa", 4000, para("A"), "dxa", 1800, para("ZXWVUTSRQPONMLK"), "dxa", 600, para("C"));
        try (var file = docs.pdf(DocxDocument.open(docs.input(pressured, "", "", Map.of())))) {
            var y = positions(file, true);
            require(Math.abs(y.get("Z") - y.get("K")) < .1, "保留首列宽度时拆开了相邻列的单词 " + y);
        }
        // 独立列有一列受保护。跨格与两列声明一致时不得移动列线，跨格多出的首选宽补到末列。
        String reserved = "<w:noWrap/>";
        for (boolean left : List.of(true, false)) for (int extra : List.of(-1, 0, 1, 120)) {
            String body = """
                    <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="5400"/></w:tblPr>
                      <w:tblGrid><w:gridCol w:w="1202"/><w:gridCol w:w="1799"/><w:gridCol w:w="2399"/></w:tblGrid>
                      <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1202"/>%s</w:tcPr>%s</w:tc>
                        <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1799"/>%s</w:tcPr>%s</w:tc>
                        <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2399"/></w:tcPr>%s</w:tc></w:tr>
                      <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="%d"/><w:gridSpan w:val="2"/><w:noWrap/></w:tcPr>%s</w:tc>
                        <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="%d"/></w:tcPr>%s</w:tc></w:tr>
                    </w:tbl>
                    """.formatted(left ? reserved : "", para("A"), left ? "" : reserved, para("B"), para("C"),
                    3001 + extra, para("D"), 2399 - extra, para("E"));
            var source = docs.input(body, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE.replace("4800", "6800"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                float right = 150.05f + Math.max(extra, 0) / 20f;
                require(Math.abs(x.get("B") - x.get("A") - 60.1f) < .1
                                && Math.abs(x.get("C") - x.get("A") - right) < .1
                                && Math.abs(x.get("E") - x.get("C")) < .01,
                        "跨格重复分配独立列宽 " + left + " " + extra + " " + x);
            }
        }
        // 相同的首选列宽。下行跨格中的长词会撑宽上行的第二列，短词则允许上行在词内折行。
        String protectedSpan = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4230"/><w:tblCellMar>
                  <w:left w:type="dxa" w:w="70"/><w:right w:type="dxa" w:w="70"/></w:tblCellMar></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1300"/><w:gridCol w:w="1315"/><w:gridCol w:w="1705"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1300"/><w:noWrap/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1120"/><w:noWrap/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1810"/>%s</w:tcPr>%s</w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2420"/><w:gridSpan w:val="2"/><w:noWrap/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1810"/>%s</w:tcPr>%s</w:tc></w:tr>
                </w:tbl>
                """;
        String bold = "<w:p><w:r><w:rPr><w:rFonts w:ascii=\"Arial\"/><w:b/><w:sz w:val=\"22\"/></w:rPr>"
                + "<w:t>%s</w:t></w:r></w:p>";
        record SpanCase(int letters, boolean reserveLast, boolean wraps, float right) {}
        for (var sample : List.of(new SpanCase(14, true, false, 151.2f), new SpanCase(1, true, true, 143.28f),
                new SpanCase(14, false, false, 168))) {
            String flag = sample.reserveLast() ? "<w:noWrap/>" : "<w:noWrap w:val=\"0\"/>";
            String body = protectedSpan.formatted(para("L"), bold.formatted("ASOCIADO"), flag,
                    para("R"), bold.formatted("W".repeat(sample.letters())), flag, para("Q"));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var x = positions(file);
                var y = positions(file, true);
                require((y.get("O") > y.get("S") + 1) == sample.wraps(), "跨格与相邻列宽度保护影响词内断行 " + y);
                require(Math.abs(x.get("R") - x.get("Q")) < .01 && Math.abs(x.get("R") - sample.right()) < .25,
                        "两行应共用列界，未保护的末列应先让出余量 " + x);
            }
        }
        for (String kind : List.of("pct", "dxa", "fixed")) {
            boolean locked = kind.equals("fixed");
            String unit = locked ? "pct" : kind;
            int scale = unit.equals("pct") ? 50 : 40;
            String body = prefer.formatted(locked ? "<w:tblLayout w:type=\"fixed\"/>" : "",
                    unit, 25 * scale, para("A"), unit, 65 * scale, para("B"), unit, 10 * scale, para("14/02/2027"));
            var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                var y = positions(file, true);
                float first = x.get("B") - x.get("A");
                float start = x.get("1") - x.get("A");
                require((y.get("7") > y.get("1") + 1) == locked, "只有固定布局可以拆开窄列日期 " + kind);
                if (locked) {
                    require(Math.abs(first - 50) < .1 && Math.abs(start - 180) < .1, "固定列宽被日期撑开");
                } else {
                    float equalShare = 50 - (180 - start) / 2;
                    require(start < 176 && start > 130 && (unit.equals("pct")
                                    ? Math.abs(first - equalShare) < .1 : first > equalShare + 1 && first < 50),
                            "自动列宽未按百分比和绝对宽度的规则分配可用空间 " + kind);
                }
            }
        }
        String fixed = """
                <w:tbl><w:tblPr><w:tblW w:w="%d" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:w="120" w:type="dxa"/><w:right w:w="120" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="1200"/><w:gridCol w:w="3600"/></w:tblGrid>
                <w:tr><w:tc>%s</w:tc><w:tc>%s</w:tc></w:tr>
                <w:tr><w:trPr><w:gridBefore w:val="1"/><w:wBefore w:w="1200" w:type="dxa"/></w:trPr>
                  <w:tc>%s</w:tc></w:tr></w:tbl>
                """;
        String align = fixed.formatted(3000, para("A"), para("B"), para("C"))
                .replace("<w:tblPr>", """
                        <w:tblPr><w:jc w:val="center"/><w:tblBorders>
                          <w:insideV w:val="single" w:sz="8" w:color="112233"/>
                          <w:insideH w:val="single" w:sz="8" w:color="223344"/>
                        </w:tblBorders>""");
        for (int mode : new int[]{11, 15}) for (boolean on : new boolean[]{true, false}) {
            String settings = new String(MODERN, UTF_8).replace("\"15\"", "\"" + mode + "\"")
                    .replace("<w:compat>", "<w:compat><w:alignTablesRowByRow w:val=\"" + (on ? 1 : 0) + "\"/>");
            var doc = DocxDocument.open(docs.input(align, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8))));
            boolean centeredRow = on && mode == 11;
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                float shift = centeredRow ? (x.get("B") - x.get("A")) / 2 : 0;
                require(Math.abs(x.get("B") - x.get("C") - shift) < .1, "省略首格的行未按兼容设置居中 " + x);
            }
        }
        for (int width : new int[]{2400, 400}) {
            var doc = DocxDocument.open(docs.input(fixed.formatted(width, para("A"), para("B"), para("C")), "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - (width == 2400 ? 33.65f : 13)) < .03f
                                && Math.abs(x.get("C") - x.get("B")) < .03f, "固定表格缩窄时压缩了单元格边距");
            }
        }
        String percent = fixed.formatted(2600, "<w:tcPr><w:tcW w:w=\"1900\" w:type=\"pct\"/></w:tcPr>" + para("E"),
                para("F"), para("G"));
        var mixed = DocxDocument.open(docs.input(percent, "", "", Map.of()));
        try (var file = docs.pdf(mixed)) {
            var x = positions(file);
            require(Math.abs(x.get("F") - x.get("E") - 49.4f) < .05f, "百分比列未按首选表宽分配");
        }
        String indented = grid.replace("<w:tblPr>", """
                <w:tblPr><w:jc w:val="center"/><w:tblW w:type="pct" w:w="4000"/><w:tblInd w:w="720" w:type="dxa"/>
                <w:tblLayout w:type="fixed"/>""").formatted("", para("P"), "", para("Q"), para("R"), para("S"));
        var centered = DocxDocument.open(docs.input(indented, "", "", Map.of()));
        try (var file = docs.pdf(centered)) {
            var x = positions(file);
            require(Math.abs(x.get("P") - 33.6f) < .06 && Math.abs(x.get("Q") - x.get("P") - 43.2f) < .06,
                    "居中表格不应按左缩进缩窄百分比宽度");
        }
        String declared = grid.replace("<w:tblPr>", "<w:tblPr><w:tblLayout w:type=\"fixed\"/>")
                .formatted("<w:tcW w:type=\"dxa\" w:w=\"1540\"/>", para("K"), "", para("L"), para("M"), para("N"));
        try (var file = docs.pdf(DocxDocument.open(docs.input(declared, "", "", Map.of())))) {
            var x = positions(file);
            require(Math.abs(x.get("L") - x.get("K") - 77) < .05f, "固定列首选宽度未覆盖文档网格");
        }
    }
}

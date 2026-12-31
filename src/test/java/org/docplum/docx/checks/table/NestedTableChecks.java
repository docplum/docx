package org.docplum.docx.checks.table;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.checks.WordXml;

import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.MONO_10;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.TABLE_PADDING;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;

/** 内表自动宽、相对父列的百分比及内浮表切分。 */
public record NestedTableChecks(DocxFixtures docs) {
    public void run() throws IOException {
        nestedWidths();
        floatingCellBreaks();
    }

    // 96 磅版心。内表首行的偏移差一缇，分别使 C 避让、C 挤进表上方、内表自身拆页。
    private void floatingCellBreaks() throws IOException {
        String table = """
                <w:tbl><w:tblPr>%s<w:tblW w:w="%2$d" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="%2$d"/></w:tblGrid><w:tr><w:tc>
                <w:tcPr><w:tcW w:w="%2$d" w:type="dxa"/></w:tcPr>%3$s</w:tc></w:tr></w:tbl>
                """;
        String place = """
                <w:tblpPr w:horzAnchor="margin" w:vertAnchor="text" w:tblpY="%d"
                   w:tblpXSpec="right" w:leftFromText="120" w:rightFromText="120"/>""";
        String items = para("E") + para("F") + para("G") + para("H") + para("I");
        continuationWidth(table, place);
        for (int offset : List.of(479, 480, 481)) {
            for (int width : List.of(3972, 1000)) {
                String inner = table.formatted(place.formatted(offset), width, items);
                String body = table.formatted("", 4320, para("A") + inner + para("B") + para("C") + para("D"));
                try (var file = docs.pdf(DocxDocument.open(docs.modern(body + para("Z"))))) {
                    String note = "格内浮表偏移 " + offset + " 宽 " + width;
                    var y = positions(file, true, 2);
                    var x = positions(file);
                    require(file.getNumberOfPages() == 2 && x.size() == 10
                                    && text(file, 1).length() + text(file, 2).length() == 10, note + " 丢字、重字或多页");
                    require(Math.abs(x.get("E") - x.get("I")) < .1f && x.get("I") > x.get("A") + 10,
                            note + " 续表改变水平位置");
                    if (offset == 481) {
                        require(y.keySet().equals(Set.of("I", "B", "C", "D", "Z"))
                                        && Math.abs(y.get("B") - y.get("I") - (width == 1000 ? 0 : 12)) < .1f,
                                note + " 续表应清除纵向偏移并按余下的表格重新绕排");
                    } else {
                        var rest = width == 1000 ? Set.of("Z") : offset == 479 ? Set.of("C", "D", "Z") : Set.of("D", "Z");
                        require(y.keySet().equals(rest) && Math.abs(y.get("Z") - positions(file, true).get("A")
                                - 12 * (rest.size() - 1)) < .1f, note + " 续格重复扣除上页浮表高度");
                    }
                }
            }
        }
        // 96 pt 的格片中，前文跨了两页之后才到内表的源位置。纸面和页边距定位均相对第三片。
        StringBuilder prefix = new StringBuilder();
        for (char c = 'A'; c <= 'Q'; c++) prefix.append(para(Character.toString(c)));
        for (String anchor : List.of("page", "margin")) {
            for (int width : List.of(1000, 3900)) {
                String fixed = place.replace("\"text\"", "\"" + anchor + "\"").formatted(240);
                String inner = table.formatted(fixed, width, para("1") + para("2"));
                String outer = table.formatted("", 4320, prefix + inner + para("X") + para("Y"));
                try (var file = docs.pdf(DocxDocument.open(docs.modern(outer + para("Z"))))) {
                    var y = positions(file, true, 3);
                    require(file.getNumberOfPages() == 3 && text(file, 1).equals("ABCDEFGH")
                            && text(file, 2).equals("IJKLMNOP") && text(file, 3).length() == 6
                            && y.keySet().equals(Set.of("Q", "1", "2", "X", "Y", "Z"))
                            && Math.abs(y.get("1") - positions(file, true, 1).get("A") - 12) < .15f
                            && Math.abs(y.get("Q") - y.get("1") - (width == 1000 ? -12 : 24)) < .15f,
                            "格内固定表应只影响锚点所在片段 " + anchor + " " + width + " " + y);
                }
            }
        }
        // 文字锚点表在页底拆开，下一张固定表属于续页。检查余行、后文和第二张表的共同避让。
        for (int width : List.of(1000, 3900)) {
            String first = table.formatted(place.formatted(240), 3900, para("1") + para("2"));
            String second = table.formatted(place.replace("\"text\"", "\"page\"").formatted(480),
                    width, para("3") + para("4"));
            String body = table.formatted("", 4320, para("A").repeat(6) + first + para("a") + para("b")
                    + second + para("X"));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body + para("Z"))))) {
                var y = positions(file, true, 2);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("AAAAAA1")
                                && text(file, 2).length() == 7 && y.keySet().equals(Set.of("2", "3", "4", "a", "b", "X", "Z"))
                                && Math.abs(y.get("3") - y.get("2") - 24) < .15f
                                && Math.abs(y.get("a") - y.get("2") - (width == 1000 ? 12 : 48)) < .15f,
                        "双浮表拆页后不应重排已消费的内表行，余行也须参与后文避让 " + width + " " + y);
            }
        }
        // 文字和内表并排时，最终行高比锚点试排的最小空间短。须用后者判定能否留在本页。
        String fixed = place.replace("\"text\"", "\"page\"").formatted(240);
        String inner = table.formatted(fixed, 1000, items);
        String outer = table.formatted("", 4320, para("A").repeat(4) + inner + para("X") + para("Y"));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(outer + para("Z"))))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("AAAA")
                    && positions(file, true, 2).keySet().equals(Set.of("E", "F", "G", "H", "I", "X", "Y", "Z")),
                    "旁排未给内表锚点预留必要的放置高度");
        }

        // 纸面、页边距定位的非零 tblpY 减去一缇。余 48 磅，偏移 12 磅时恰好能放三行。
        String before = para("A") + para("B") + para("C") + para("D");
        for (String anchor : List.of("page", "margin")) {
            String anchored = place.replace("\"text\"", "\"" + anchor + "\"");
            for (int offset : List.of(240, 241, 242)) {
                String child = table.formatted(anchored.formatted(offset), 3900, items + para("J"));
                String body = before + table.formatted("", 4320, child + "<w:p/>");
                try (var file = docs.pdf(DocxDocument.open(docs.modern(body + para("Z"))))) {
                    String head = offset == 242 ? "ABCDEF" : "ABCDEFG";
                    String tail = offset == 242 ? "GHIJZ" : "HIJZ";
                    var next = positions(file, true, 2);
                    require(file.getNumberOfPages() == 2 && text(file, 1).equals(head) && text(file, 2).equals(tail)
                                    && Math.abs(next.get(tail.substring(0, 1)) - positions(file, true).get("A")) < .1f,
                            "格首浮表应按实际净空拆行，续片不再扣首片偏移 " + anchor + "/" + offset);
                }
            }
        }
        // 旧版格首浮表先整体移栏，检查实际偏移后的下缘。超高时仍保留所有源断点。
        for (boolean tall : new boolean[]{false, true}) {
            String content = items + para("J") + (tall ? para("K").repeat(7) : "");
            String child = table.formatted(place.replace("\"text\"", "\"page\"").formatted(240), 3900, content);
            String body = before + table.formatted("", 4320, child + para("W")) + para("Z");
            var mode = new String(MODERN, UTF_8).replace("\"15\"", "\"14\"").getBytes(UTF_8);
            var doc = docs.input(body, "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", mode),
                    PAGE.replace("2400", "2880"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                require(text(file, 1).equals("ABCD") && file.getNumberOfPages() == (tall ? 3 : 2)
                                && text(file, 2).startsWith("EFGHIJ")
                                && (text(file, 2) + (tall ? text(file, 3) : "")).equals("EFGHIJ" + (tall ? "K".repeat(7) : "") + "WZ"),
                        "旧版格首浮表应整体移栏，空栏仍放不下才拆分 " + tall);
            }
        }
        // 后表预放时不能先于前表落页，前表续片也不能把后表再带一遍。
        for (String anchor : List.of("page", "text")) {
            String first = table.formatted(place.replace("\"text\"", "\"" + anchor + "\"").formatted(240),
                    3900, items + para("J"));
            String second = table.formatted(place.replace("\"text\"", "\"page\"").formatted(480),
                    1000, para("X") + para("Y"));
            String body = before + table.formatted("", 4320, first + para("K") + second + para("L"));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body + para("Z"))))) {
                var next = positions(file, true, 2);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("ABCDEFG")
                                && text(file, 2).length() == 8 && next.keySet().equals(Set.of("H", "I", "J", "K", "L", "X", "Y", "Z"))
                                && Math.abs(next.get("X") - next.get("H") - 36) < .1f
                                && Math.abs(next.get("K") - next.get("X")) < .1f,
                        "前表续片应先于后表占位，后表应与旁文只出现一次 " + anchor + "/" + next);
            }
        }

        // 首表在第一页拆开，余三行与一个段的前五行填满第二页。第三页的窄表只占右侧，
        // 未消费的 f 行必须重新断词。分段写法同样应把 U 放在第二行。
        String pagePlacement = place.replace("\"text\"", "\"page\"");
        String wide = "f " + "M ".repeat(15) + "U";
        var fragments = List.of("a", "b", "c", "d", "e", wide, "g", "h");
        for (boolean multiLine : List.of(true, false)) {
            String first = table.formatted(fixed, 3900, items + para("J"));
            String second = table.formatted(pagePlacement.formatted(1), 2000, para("X") + para("Y"));
            String middle = multiLine ? para(String.join("</w:t><w:br/><w:t>", fragments))
                    : String.join("", fragments.stream().map(WordXml::para).toList());
            String body = before + table.formatted("", 4320, first + middle + second + para("W"));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body + para("Z"))))) {
                var y = positions(file, true, 3);
                require(file.getNumberOfPages() == 3 && text(file, 1).equals("ABCDEFG")
                                && text(file, 2).equals("HIJabcde")
                                && Arrays.equals(text(file, 3).chars().sorted().toArray(),
                                        (wide.replace(" ", "") + "ghXYWZ").chars().sorted().toArray())
                                && Math.abs(y.get("f") - y.get("X")) < .1f && Math.abs(y.get("U") - y.get("Y")) < .1f
                                && Math.abs(y.get("g") - y.get("Y") - 12) < .1f,
                        "格内续段应在新浮表侧面重新断行，保留首片断点 " + multiLine + "/" + y);
            }
        }
    }

    // 内浮表四行共 960 缇。短一缇时 H 必须继续占宽；放下整表时由孤行控制移走的 I 要恢复全宽。
    private void continuationWidth(String table, String place) throws IOException {
        var items = para("E") + para("F") + para("G") + para("H");
        var left = place.replace("Spec=\"right\"", "Spec=\"left\"");
        var inner = table.formatted(left.formatted(0), 1000, items);
        var lines = para(String.join("</w:t><w:br/><w:t>", "B", "C", "D", "I", "J"));
        for (int room : List.of(959, 960, 961)) {
            var lead = WordXml.paragraphLines("P", 1, "<w:spacing w:lineRule=\"exact\" w:line=\"" + (1920 - room) + "\"/>");
            var input = lead + table.formatted("", 4320, inner + lines) + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(input)))) {
                boolean carried = room < 960;
                var x = positions(file, false, 2);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals(carried ? "PEFG" : "PEFGHBCD")
                                && text(file, 2).equals(carried ? "HBCDIJZ" : "IJZ")
                                && (!carried || x.get("B") > x.get("C") + 50 && Math.abs(x.get("C") - x.get("J")) < .1f)
                                && Math.abs(x.get("I") - x.get("J")) < .1f,
                        "格内余文应仅避让本片内表 " + room + "/" + x);
            }
        }
        // 内表先拆，余八行占满第二片，正文再在段内拆开。第三片 h 不能继承第二片的侧距。
        var rows = items + para("I") + para("J") + para("K") + para("L") + para("M") + para("N") + para("O");
        var text = para(String.join("</w:t><w:br/><w:t>", "a", "b", "c", "d", "e", "f", "g", "h", "i"));
        var nested = table.formatted(left.formatted(0), 1000, rows);
        var thirds = para("P").repeat(5) + table.formatted("", 4320, nested + text) + para("Z");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(thirds)))) {
            var x = positions(file);
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("PPPPPEFG")
                            && text(file, 2).equals("HIJKLMNOabcdefg") && text(file, 3).equals("hiZ")
                            && x.get("g") > x.get("h") + 50 && Math.abs(x.get("h") - x.get("i")) < .1f,
                    "续表结束后未按余文重排 " + x);
        }

        // 连段和整段同页都让 C 整段移到续页。左右浮表均已完成，U 应随 C 同行。
        String wide = "C " + "M ".repeat(17) + "U";
        var body = List.of(wide, "D", "I", "J", "K");
        for (boolean chain : new boolean[]{true, false}) {
            var content = chain ? String.join("", body.stream().map(item -> item.equals("K") ? para(item)
                    : para(item).replace("<w:p>", "<w:p><w:pPr><w:keepNext/></w:pPr>")).toList())
                    : para(String.join("</w:t><w:br/><w:t>", body)).replace("<w:p>", "<w:p><w:pPr><w:keepLines/></w:pPr>");
            for (var anchor : List.of(left, place)) {
                var child = table.formatted(anchor.formatted(0), 1000, items);
                var input = para("P").repeat(4) + table.formatted("", 4320, child + para("B") + content) + para("Z");
                try (var file = docs.pdf(DocxDocument.open(docs.modern(input)))) {
                    var x = positions(file, false, 2);
                    var y = positions(file, true, 2);
                    require(file.getNumberOfPages() == 2 && text(file, 1).equals("PPPPEFGHB")
                                    && text(file, 2).equals(wide.replace(" ", "") + "DIJKZ")
                                    && Math.abs(x.get("C") - x.get("K")) < .1f && Math.abs(y.get("C") - y.get("U")) < .1f,
                            "格内余文应按恢复后的净宽重断 " + chain + "/" + x + "/" + y);
                }
            }
        }
    }

    // 固定内表没有绝对表宽。auto 父格只提供 138 磅，原始列网格共 300 磅。
    // 跨列首选来自 tcW 或内容度量。仅看提取文字无法发现末列画到纸外。
    private void nestedAutoGrid() throws IOException {
        String padding = TABLE_PADDING.replace("108", "60");
        String outer = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4320"/>%s%s</w:tblPr>
                <w:tblGrid><w:gridCol w:w="1440"/><w:gridCol w:w="2880"/></w:tblGrid><w:tr>
                <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1440"/></w:tcPr>%s</w:tc>
                <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2880"/></w:tcPr>%s%s%s</w:tc></w:tr></w:tbl>
                """;
        String inner = """
                <w:tbl><w:tblPr>%s<w:tblLayout w:type="fixed"/>%s</w:tblPr>
                <w:tblGrid><w:gridCol w:w="4800"/><w:gridCol w:w="1200"/></w:tblGrid>%s
                <w:tr><w:tc><w:tcPr>%s</w:tcPr>%s</w:tc>
                <w:tc><w:tcPr>%s</w:tcPr>%s</w:tc></w:tr></w:tbl>
                """;
        String auto = "<w:tblW w:type=\"auto\" w:w=\"0\"/>";
        String styles = MONO_10;
        for (boolean explicit : List.of(true, false)) {
            String preferred = explicit ? "<w:tcW w:type=\"dxa\" w:w=\"%d\"/>" : "";
            String child = inner.formatted(auto, padding, "", preferred.formatted(4800), para("I"),
                    preferred.formatted(1200), para("J"));
            var body = outer.formatted("", padding, para("A"), para("B"), child, para("K"));
            var source = docs.input(body, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, styles);
            var doc = DocxDocument.open(source);
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                float j = x.get("J"), y = positions(file, true).get("J");
                var image = new PDFRenderer(file).renderImage(0, 4);
                int pixels = 0;
                for (int iy = (int) (y - 8) * 4; iy < y * 4; iy++) {
                    for (int ix = (int) j * 4; ix < Math.min(image.getWidth(), (j + 7) * 4); ix++) {
                        if ((image.getRGB(ix, iy) & 255) < 140) pixels++;
                    }
                }
                require(Math.abs(j - (explicit ? 196.2f : 102.05f)) < .3f && pixels > 30,
                        "子表须在父格内实际绘出末列 " + explicit + " " + x + " 墨迹 " + pixels);
            }
            if (explicit) {
                String middle = """
                        <w:tbl><w:tblPr><w:tblW w:type="pct" w:w="5000"/><w:tblLayout w:type="fixed"/>%s</w:tblPr>
                        <w:tblGrid><w:gridCol w:w="2760"/></w:tblGrid><w:tr>
                        <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2760"/></w:tcPr>%s%s<w:p/></w:tc></w:tr></w:tbl>
                        """.formatted(padding, para("F"), child);
                checkLastColumn(outer.formatted("", padding, para("A"), para("B"), middle, para("K")),
                        styles, PAGE, 194.16f);
                checkLastColumn(outer.formatted("<w:tblLayout w:type=\"fixed\"/>", padding,
                        para("A"), para("B"), child, para("K")), styles, PAGE, 330);
                // 同一首选列声明分别遇到窄/宽跨格、另一行冲突、纵向续格。J 为末列的第一个字形。
                String spanning = """
                        <w:tr><w:tc><w:tcPr>%s<w:gridSpan w:val="2"/></w:tcPr>%s</w:tc></w:tr>
                        """;
                String row = """
                        <w:tr><w:tc><w:tcPr>%s</w:tcPr>%s</w:tc>
                        <w:tc><w:tcPr>%s</w:tcPr>%s</w:tc></w:tr>
                        """;
                String other = row.formatted(preferred.formatted(2100), para("U"), preferred.formatted(3900), para("V"));
                String restart = row.formatted(preferred.formatted(4800) + "<w:vMerge w:val=\"restart\"/>",
                        para("U"), preferred.formatted(1200), para("V"));
                String narrow = spanning.formatted(preferred.formatted(3200), para("H"));
                record Columns(String prior, boolean continuation, float x) {}
                for (var item : List.of(new Columns(narrow, false, 196.08f),
                        new Columns(spanning.formatted(preferred.formatted(7400), para("H")), false, 177.12f),
                        new Columns(other, false, 165.36f), new Columns(narrow + other, false, 165.36f),
                        new Columns(restart, true, 196.08f))) {
                    var full = inner.formatted("<w:tblW w:type=\"pct\" w:w=\"5000\"/>", padding, item.prior(),
                            preferred.formatted(4800) + (item.continuation() ? "<w:vMerge/>" : ""),
                            item.continuation() ? "<w:p/>" : para("I"), preferred.formatted(1200), para("J"));
                    checkLastColumn(outer.formatted("", padding, para("A"), para("B"), full, para("K")),
                            styles, PAGE, item.x());
                }
                for (var title : List.of("H", "W".repeat(14))) {
                    String span = "<w:tr><w:tc><w:tcPr><w:tcW w:type=\"auto\" w:w=\"0\"/><w:gridSpan w:val=\"2\"/>"
                            + "</w:tcPr>" + para(title) + "</w:tc></w:tr>";
                    var half = inner.formatted("<w:tblW w:type=\"pct\" w:w=\"2500\"/>", padding, span,
                            preferred.formatted(4800), para("I"), preferred.formatted(1200), para("J"));
                    float x = title.equals("H") ? 139.2f : 159.12f;
                    checkLastColumn(outer.formatted("", padding, para("A"), para("B"), half, para("K")),
                            styles, PAGE, x);
                    // 让普通表也从同一横坐标起排，净宽同为 138 磅。
                    String page = PAGE.replace("left=\"240\"", "left=\"1740\"").replace("right=\"240\"", "right=\"300\"");
                    checkLastColumn(half.replace("<w:tblLayout w:type=\"fixed\"/>", ""), styles, page, x);
                }
            }
        }
    }

    private void checkLastColumn(String body, String styles, String page, float expected) throws IOException {
        var source = docs.input(body, "", rel("conf", "settings", "settings.xml"),
                Map.of("word/settings.xml", MODERN), page, styles);
        try (var file = docs.pdf(DocxDocument.open(source))) {
            var x = positions(file);
            require(Math.abs(x.get("J") - expected) < .3f, "内表列界应按有效父格和跨度需求分配 " + expected + " " + x);
        }
    }

    private void innerPreferredMinimum() throws IOException {
        // 两层单格表首选宽均 120 磅。内表有 4 磅边距和不可断的 20 个等宽字形。
        String shell = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="2400"/><w:jc w:val="center"/>%s%s</w:tblPr>
                  <w:tblGrid><w:gridCol w:w="%d"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="auto" w:w="0"/><w:hideMark/></w:tcPr>%s</w:tc></w:tr>
                </w:tbl>
                """;
        String mono = MONO_10;
        for (String kind : List.of("auto", "stale", "fixed", "words", "short")) {
            String word = "A" + (kind.equals("words") ? "x ".repeat(9) : "x".repeat(kind.equals("short") ? 17 : 18)) + "Z";
            String layout = kind.equals("fixed") ? "<w:tblLayout w:type=\"fixed\"/>" : "";
            int saved = kind.equals("stale") ? 4000 : 2400;
            String innerTable = shell.formatted(TABLE_PADDING.replace("108", "40"), layout, saved, para(word));
            String outerTable = shell.formatted(TABLE_PADDING.replace("108", "0"), "", saved, innerTable + "<w:p/>");
            var sample = docs.input(outerTable, "", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, mono);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var x = positions(file);
                var y = positions(file, true);
                boolean grow = kind.equals("auto") || kind.equals("stale");
                require(Math.abs(x.get("A") - (grow ? 59.975 : 62)) < .05
                                && (Math.abs(y.get("A") - y.get("Z")) < .05) == (grow || kind.equals("short")),
                        "内表绝对首选宽不能覆盖实际最小宽，也不能用可断行的理想宽挤压父格 " + kind + x + y);
            }
        }
    }

    private void nestedWidths() throws IOException {
        innerPreferredMinimum();
        // 内表格尾只有编号时借用末行现成留白。有字挤满、底对齐和普通空格都必须保留新行。
        String labels = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0">
                <w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%%1."/></w:lvl></w:abstractNum>
                <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num></w:numbering>
                """.formatted(W);
        String nestedEnd = """
                <w:tbl><w:tr><w:tc><w:tbl><w:tr><w:trPr><w:trHeight w:val="%d"/></w:trPr><w:tc>
                <w:tcPr><w:vAlign w:val="%s"/></w:tcPr>%s</w:tc></w:tr></w:tbl><w:p>
                <w:pPr><w:numPr><w:numId w:val="1"/></w:numPr></w:pPr>%s</w:p></w:tc></w:tr></w:tbl>
                """;
        for (String kind : List.of("empty", "space", "full", "top", "center", "bottom")) {
            boolean filled = !kind.equals("empty") && !kind.equals("space");
            boolean expanded = filled && !kind.equals("full");
            int height = expanded ? 36 : 12;
            String content = kind.equals("space") ? "<w:r><w:t xml:space=\"preserve\"> </w:t></w:r>" : "";
            String rows = nestedEnd.formatted(height * 20, expanded ? kind : "top", filled ? para("X") : "<w:p/>", content);
            var sample = docs.input(para("A") + rows + para("B"), "", rel("n", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", labels.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                boolean fits = kind.equals("empty") || kind.equals("top") || kind.equals("center");
                require(y.containsKey("1") && (!filled || y.get("1") > y.get("X") + 5)
                                && Math.abs(y.get("B") - y.get("A") - height - (fits ? 12 : 24)) < .2,
                        "格尾编号丢失、重叠或额外占行 " + kind + " " + y);
            }
        }

        nestedAutoGrid();
        String placed = """
                <w:tbl><w:tblPr><w:tblW w:w="4320" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="4320"/></w:tblGrid><w:tr><w:tc>
                <w:p><w:r><w:t>A</w:t></w:r></w:p><w:p><w:r><w:t>B</w:t></w:r></w:p>
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="margin" w:vertAnchor="%s" w:tblpY="%d"
                    w:tblpXSpec="right" w:leftFromText="120"/><w:tblW w:w="1200" w:type="dxa"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1200"/></w:tblGrid>
                <w:tr><w:tc><w:p><w:r><w:t>T</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                <w:p><w:r><w:t>C</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                """;
        for (int mode : List.of(14, 15)) {
            var settings = new String(MODERN, UTF_8).replace("\"15\"", "\"" + mode + "\"").getBytes(UTF_8);
            for (var axis : List.of("page", "margin", "text")) {
                for (int offset : List.of(0, 1, 241)) {
                    var source = docs.input(placed.formatted(axis, offset), "", rel("conf", "settings", "settings.xml"),
                            Map.of("word/settings.xml", settings));
                    try (var file = docs.pdf(DocxDocument.open(source))) {
                        var x = positions(file);
                        var y = positions(file, true);
                        boolean relative = axis.equals("text") || mode == 14 && offset == 0;
                        int delta = (relative ? 24 : 0) + (offset == 241 ? 12 : 0);
                        require(x.get("T") > x.get("C") + 110
                                        && Math.abs(y.get("T") - y.get("A") - delta) < .5f
                                        && Math.abs(y.get("C") - y.get("A") - 24) < .5f,
                                "格内浮表定位或重复占高 " + mode + " " + axis + " " + offset + " " + x + y);
                    }
                }
            }
        }
        String icon = rectangle("", 38, 8, 0)
                .replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                .replace("</wp:anchor>", "</wp:inline>");
        String adjacent = """
                <w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1760"/><w:gridCol w:w="1680"/><w:gridCol w:w="880"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:w="3440" w:type="dxa"/><w:gridSpan w:val="2"/></w:tcPr>
                <w:tbl><w:tblPr><w:tblW w:w="4160" w:type="dxa"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="4160"/></w:tblGrid><w:tr><w:tc><w:p/></w:tc></w:tr></w:tbl>
                <w:p/></w:tc><w:tc><w:tcPr><w:tcW w:w="880" w:type="dxa"/></w:tcPr>
                <w:p><w:pPr><w:ind w:left="-80"/></w:pPr>%s</w:p></w:tc></w:tr></w:tbl>
                """.formatted(icon);
        // 内表与邻图的需求超过版心时只保留格边距。负缩进让 38 磅原图左出格，右侧也会裁切。
        try (var file = docs.pdf(DocxDocument.open(docs.modern(adjacent)))) {
            var image = new PDFRenderer(file).renderImage(0);
            require(image.getRGB(195, 16) == -1 && image.getRGB(198, 16) == 0xff126599
                            && image.getRGB(226, 16) == 0xff126599 && image.getRGB(229, 16) == -1,
                    "自动表应按格内边界裁切邻图，不能挤掉整列或溢出版心");
        }
        String margin = """
                w:w="880" w:type="dxa"/><w:tcMar><w:left w:type="dxa" w:w="%d"/>
                <w:right w:type="dxa" w:w="%d"/></w:tcMar>""";
        String column = "w:w=\"880\" w:type=\"dxa\"/>";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(adjacent.replace(column, margin.formatted(108, 108)))))) {
            var image = new PDFRenderer(file).renderImage(0);
            require(image.getRGB(189, 16) == -1 && image.getRGB(190, 16) == 0xff126599
                            && image.getRGB(227, 16) == 0xff126599 && image.getRGB(228, 16) == -1,
                    "自动表有足够格内空间时应显示完整的 38 磅邻图");
        }
        // 固定列宽不参与压缩。左边距恰好抵消负缩进，完整保留 38 磅的图。
        String fixedIcon = adjacent.replaceFirst("</w:tblPr>", "<w:tblLayout w:type=\"fixed\"/></w:tblPr>")
                .replace(column, margin.formatted(80, 0));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(fixedIcon)))) {
            var image = new PDFRenderer(file).renderImage(0);
            require(image.getRGB(183, 16) == -1 && image.getRGB(184, 16) == 0xff126599
                            && image.getRGB(221, 16) == 0xff126599 && image.getRGB(222, 16) == -1,
                    "固定布局不应改变邻图宽度或重复扣除边距");
        }
        String withWord = adjacent.replace(icon, "<w:r><w:t>Right</w:t></w:r>");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(withWord)))) {
            var lines = new PDFTextStripper().getText(file).lines().filter(line -> !line.isBlank()).toList();
            require(text(file, 1).equals("Right") && lines.size() == 2,
                    "内表与相邻文字应共同分配宽度，Right 应排成两行，实际为 " + lines);
        }
        String host = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/><w:tblW w:type="dxa" w:w="4320"/>
                <w:tblCellMar><w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="4320"/></w:tblGrid><w:tr><w:tc>
                <w:tbl><w:tblPr><w:tblW w:type="auto" w:w="0"/>%s%s</w:tblPr>
                <w:tblGrid><w:gridCol w:w="2344"/><w:gridCol w:w="1976"/></w:tblGrid><w:tr>
                <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2640"/></w:tcPr>%s</w:tc>
                <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1680"/></w:tcPr>%s<w:p>%s</w:p></w:tc>
                </w:tr></w:tbl><w:p/></w:tc></w:tr></w:tbl>
                """;
        for (String kind : List.of("large", "small", "fixed", "anchor")) {
            String art = rectangle("<wp:wrapNone/>", kind.equals("small") ? 60 : 80, 8, 0);
            if (!kind.equals("anchor")) {
                art = art.replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                        .replace("<wp:wrapNone/>", "<wp:effectExtent l=\"50800\" t=\"0\" r=\"50800\" b=\"0\"/>")
                        .replace("</wp:anchor>", "</wp:inline>");
            }
            String layout = kind.equals("fixed") ? "<w:tblLayout w:type=\"fixed\"/>" : "";
            String body = host.formatted(TABLE_PADDING, layout, para("A"), para("B"), art);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var x = positions(file);
                // 行内图 80 + 两侧效果 8 + 格距 10.8，满宽时右列至少要 98.8 磅。
                require(Math.abs(x.get("B") - x.get("A") - (kind.equals("large") ? 117.2f : 132)) < .1,
                        "满宽 auto 表按行内图下限分列，不应改动固定表、锚图或已足宽的列 " + kind + x);
            }
            String reversed = host.formatted(TABLE_PADDING, "<w:tblLayout w:type=\"fixed\"/>",
                    para("A"), para("B"), art).replaceFirst("<w:tblLayout w:type=\"fixed\"/>", "");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(reversed)))) {
                var x = positions(file);
                boolean inline = !kind.equals("small") && !kind.equals("anchor");
                require(Math.abs(x.get("B") - x.get("A") - (inline ? 117.2f : 132)) < .1,
                        "自动父表内的固定子表按同一列宽约束分配空间 " + kind + x);
            }
        }
        String blank = host.formatted(TABLE_PADDING, "", para("A"), para("B"), "")
                .replace("<w:tcW w:type=\"dxa\" w:w=\"2640\"/>", "");
        // 首列值相同，百分比零只留边距和格内下限，绝对零则与右列按比例伸缩。
        for (String type : List.of("pct", "dxa")) {
            String declared = host.formatted(TABLE_PADDING, "", para("A"), para("B"), "")
                    .replace("w:type=\"auto\" w:w=\"0\"", "w:type=\"dxa\" w:w=\"4320\"")
                    .replace("w:type=\"dxa\" w:w=\"2640\"", "w:type=\"" + type + "\" w:w=\"0\"");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(declared)))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - (type.equals("pct") ? 11.8 : 26.6)) < .1,
                        "分列时不可用宽度为零推断声明类型 " + type + x);
            }
        }
        var autoChild = DocxDocument.open(docs.modern(blank));
        try (var file = docs.pdf(autoChild)) {
            var x = positions(file);
            require(Math.abs(x.get("B") - x.get("A") - 117.2f) < .1,
                    "父表固定，子表无图。首格无声明取保存网格，右格取声明，两端应为 201.2 磅 " + x);
        }
        String pair = """
                <w:tbl><w:tblPr><w:tblW w:w="5000" w:type="pct"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="2160"/><w:gridCol w:w="2160"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr>%1$s</w:tcPr>%2$s</w:tc><w:tc><w:tcPr>%1$s</w:tcPr>%3$s
                  <w:tbl><w:tblPr>%4$s</w:tblPr><w:tblGrid><w:gridCol w:w="1000"/></w:tblGrid>
                  <w:tr><w:tc>%5$s</w:tc></w:tr></w:tbl><w:p/></w:tc></w:tr></w:tbl>
                """;
        for (boolean relative : new boolean[]{true, false}) {
            float first = 0;
            for (int pct : new int[]{100, 50, 0}) {
                var width = relative ? "<w:tcW w:w=\"2500\" w:type=\"pct\"/>" : "";
                var inner = pct == 0 ? "" : "<w:tblW w:w=\"" + (pct * 50) + "\" w:type=\"pct\"/>";
                var body = pair.formatted(width, para("A"), para("B"), inner, para("alpha beta ".repeat(4)));
                try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                    var x = positions(file);
                    float delta = x.get("B") - x.get("A");
                    if (pct == 100) first = delta;
                    require(Math.abs(delta - first) < .1 && (relative ? Math.abs(delta - 108) < .1 : delta > 4 && delta < 30),
                            "父列分配应使用父列比例或内表内容，不应把内表百分比换算为整行可用宽度 " + x);
                }
            }
        }
        // 内表的可断行内容不能按整页宽度挤压左右两列。明确要求 153 磅则应扩列。
        String wrappedInner = """
                <w:tbl><w:tblPr><w:tblW w:w="4240" w:type="dxa"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="860"/><w:gridCol w:w="2320"/><w:gridCol w:w="1060"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:w="860" w:type="dxa"/></w:tcPr>%s</w:tc>
                <w:tc><w:tcPr><w:tcW w:w="2320" w:type="dxa"/></w:tcPr>
                  <w:tbl><w:tblPr>%s</w:tblPr><w:tblGrid><w:gridCol w:w="360"/><w:gridCol w:w="1560"/></w:tblGrid>
                  <w:tr><w:tc>%s</w:tc><w:tc>%s</w:tc></w:tr></w:tbl>%s</w:tc>
                <w:tc><w:tcPr><w:tcW w:w="1060" w:type="dxa"/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """.replace("</w:tblPr>", "<w:tblCellMar><w:left w:w=\"40\" w:type=\"dxa\"/>"
                        + "<w:right w:w=\"40\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr>");
        for (boolean explicit : List.of(false, true)) {
            String sizing = explicit ? "<w:tblW w:w=\"3060\" w:type=\"dxa\"/>"
                    : "<w:tblW w:w=\"0\" w:type=\"auto\"/><w:tblCellSpacing w:w=\"15\" w:type=\"dxa\"/>";
            String body = wrappedInner.formatted(para("A"), sizing, para("1"), para("word ".repeat(9)), para("M"), para("Z"));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var x = positions(file);
                float middle = x.get("Z") - x.get("M");
                require(explicit ? middle >= 157 && middle < 160
                                : Math.abs(x.get("M") - x.get("A") - 43) < .1 && Math.abs(middle - 116) < .1,
                        "内表的最小宽度与理想宽度应分开处理 " + explicit + " " + x);
            }
        }
        String outer = """
                <w:tbl><w:tblPr><w:tblW w:w="4000" w:type="dxa"/>%s</w:tblPr>
                  <w:tblGrid><w:gridCol w:w="400"/><w:gridCol w:w="2000"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:w="400" w:type="dxa"/></w:tcPr>
                    <w:tbl><w:tblPr><w:tblW w:w="1400" w:type="dxa"/></w:tblPr>
                      <w:tblGrid><w:gridCol w:w="1400"/></w:tblGrid>
                      <w:tr><w:tc>%s</w:tc></w:tr>
                    </w:tbl><w:p/></w:tc>
                    <w:tc><w:tcPr><w:tcW w:w="2000" w:type="dxa"/></w:tcPr>%s</w:tc>
                  </w:tr></w:tbl>
                """;
        for (boolean fixed : new boolean[]{true, false}) {
            String layout = fixed ? "<w:tblLayout w:type=\"fixed\"/>" : "";
            String body = outer.formatted(layout, para("I"), para("O")).replace("</w:tblPr>", TABLE_PADDING + "</w:tblPr>");
            var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                // 内表中的 I 比同列的直接文本多一层 5.4 磅的默认单元格内边距。
                float width = x.get("O") - x.get("I") + 5.4f;
                require(Math.abs(width - (fixed ? 33.35f : 89.38f)) < .1, "内表与相邻列重叠或撑开固定列 " + width);
            }
        }
        String fields = """
                <w:tbl><w:tblPr>%s%s</w:tblPr>
                  <w:tblGrid><w:gridCol w:w="2200"/><w:gridCol w:w="2200"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr>%s</w:tcPr>%s
                    <w:tbl><w:tblPr><w:tblW w:type="auto" w:w="0"/>%s</w:tblPr>
                      <w:tblGrid><w:gridCol w:w="2200"/></w:tblGrid>
                      <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1400"/>
                        <w:tcBorders><w:left w:val="single" w:sz="24"/><w:right w:val="single" w:sz="24"/></w:tcBorders>
                      </w:tcPr>%s</w:tc></w:tr>
                    </w:tbl><w:p/></w:tc>
                    <w:tc><w:tcPr><w:tcW w:w="1800" w:type="dxa"/></w:tcPr>%s</w:tc></w:tr>
                </w:tbl>
                """;
        for (boolean auto : new boolean[]{false, true}) {
            String first = auto ? "" : "<w:tcW w:w=\"1800\" w:type=\"dxa\"/>";
            String body = fields.formatted("<w:tblW w:type=\"auto\" w:w=\"0\"/>", TABLE_PADDING, first, para("A"),
                    TABLE_PADDING, para("X"), para("B"));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var x = positions(file);
                // 首格给宽时按自身 90 pt，自动时由内格 70 pt、两侧半框与两侧内边距撑开。
                require(Math.abs(x.get("B") - x.get("A") - (auto ? 83.8f : 90)) < .1,
                        "嵌套表格的绝对格宽和边线应优先于旧网格 " + x);
            }
        }
        // 同一对 75、90 pt 的列，收窄时要保留内表文字和内外两层边距，放宽时直接按比例。
        for (int total : new int[]{1800, 3600}) {
            String body = fields.formatted("<w:tblW w:type=\"dxa\" w:w=\"" + total + "\"/>", TABLE_PADDING,
                    "<w:tcW w:type=\"dxa\" w:w=\"1500\"/>", para("A"), TABLE_PADDING, para("X"), para("B"))
                    .replace("<w:r>", "<w:r><w:rPr><w:rFonts w:ascii=\"Arial\"/><w:sz w:val=\"20\"/></w:rPr>");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - (total == 1800 ? 46.8f : 81.8f)) < .15,
                        "嵌套文本列未按总宽保留文字宽度 " + x);
            }
        }
    }
}

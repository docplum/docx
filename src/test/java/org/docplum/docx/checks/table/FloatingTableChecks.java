package org.docplum.docx.checks.table;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 浮表原点、正文锚点、相邻表与允许碰撞。 */
public record FloatingTableChecks(DocxFixtures docs) {
    public void run() throws IOException {
        floatingTable();
    }

    private void floatingTableOrigin(String table) throws IOException {
        String ref = "<w:headerReference w:type=\"default\" r:id=\"h\"/>";
        String rels = rel("h", "header", "header.xml") + rel("c", "settings", "settings.xml");
        String wide = table.replace("1600", "4320").replace("w:vertAnchor=\"text\"", "w:vertAnchor=\"page\"")
                .replace("w:val=\"800\"", "w:val=\"400\"").replace(para("Cell"), para("H"));
        String header = "<w:hdr xmlns:w=\"" + W + "\">" + wide + "<w:p/></w:hdr>";
        // 新版的文字锚点随正文避让通栏页眉。旧版的显式偏移按避让前的坐标计算，并向前绕排。
        for (int mode : new int[]{14, 15}) {
            byte[] settings = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + mode + "\"").getBytes(UTF_8);
            String body = para("A") + para("B") + table + para("Z");
            var base = Map.of("word/settings.xml", settings);
            var parts = Map.of("word/settings.xml", settings, "word/header.xml", header.getBytes(UTF_8));
            try (var plain = docs.pdf(DocxDocument.open(docs.input(body, "", rel("c", "settings", "settings.xml"), base)));
                 var file = docs.pdf(DocxDocument.open(docs.input(body, ref, rels, parts)))) {
                var y = positions(file, true);
                var prior = positions(plain, true);
                float shift = y.get("A") - prior.get("A");
                require(shift > 5 && Math.abs(y.get("C") - prior.get("C") - (mode == 14 ? 0 : shift)) < .1
                                && (positions(file).get("B") > 80) == (mode == 14),
                        "避让页眉后浮表锚点和前段位置错误 " + mode + y + prior + positions(file));
            }
        }
        // 双倍行距的下方留白碰到浮表。实际字面没有相交。
        String below = wide.replace("w:vertAnchor=\"page\"", "w:vertAnchor=\"text\"").replace("tblpY=\"1\"", "tblpY=\"301\"");
        String doubled = "<w:p><w:pPr><w:spacing w:line=\"480\" w:lineRule=\"auto\"/></w:pPr><w:r><w:t>B</w:t></w:r></w:p>";
        String body = para("A") + below + doubled;
        for (boolean modern : List.of(false, true)) {
            try (var file = docs.pdf(DocxDocument.open(modern ? docs.modern(body) : docs.input(body, "", "", Map.of())))) {
                var y = positions(file, true);
                require((y.get("B") < y.get("H")) == modern, "浮表上方倍数行距时避让错误 " + y);
            }
        }
    }

    private void legacyRowGap() throws IOException {
        String tab = """
                <w:tbl><w:tblPr><w:tblW w:w="3000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="100" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="3000"/></w:tblGrid>%s</w:tbl>
                """.formatted(row("",para("A")) + row("",para("B")) + row("",para("C")));
        var old = new String(MODERN, UTF_8).replace("15", "11").getBytes(UTF_8);
        String wrap = SQUARE_WRAP;
        String first = rectangle(wrap, 30, 12, 12).replace("distR=\"63500\"", "distL=\"127000\"")
                .replace("<wp:posOffset>0<", "<wp:posOffset>2057400<");
        for (boolean legacy : new boolean[]{true, false}) {
            int boundary = legacy ? 3000 : 3100;
            for (int left : List.of(boundary - 1, boundary, boundary + 1)) {
                String second = rectangle(wrap, 30, 12, 24)
                        .replace("distR=\"63500\"", "distL=\"63500\"")
                        .replace("<wp:posOffset>0<", "<wp:posOffset>" + left * 635 + "<");
                String body = "<w:p>" + first + second + "<w:r><w:t>P</w:t></w:r></w:p>" + tab + para("Z");
                var sample = docs.input(body, "", rel("c","settings","settings.xml"),
                        Map.of("word/settings.xml", legacy ? old : MODERN));
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    // 旧版逐行借用方形图的侧距，新版以首片决定列线，按整表避让。
                    float firstY = !legacy && left < boundary ? 36 : 12;
                    float gap = legacy && left < boundary ? 24 : 12;
                    require(text(file, 1).equals("PABCZ") && Math.abs(y.get("A") - y.get("P") - firstY) < .1
                                    && Math.abs(y.get("B") - y.get("A") - gap) < .1
                                    && Math.abs(y.get("Z") - y.get("B") - 24) < .1,
                            "旧版后行应以当前行带核对共享边距 " + legacy + "/" + left + y);
                }
            }
        }
    }

    private void adjacentTableAnchors() throws IOException {
        String height = "<w:trHeight w:val=\"800\" w:hRule=\"exact\"/>";
        String table = """
                <w:tbl><w:tblPr>%s<w:tblW w:w="8400" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="8400"/></w:tblGrid>%s</w:tbl>
                """;
        String position = "<w:tblpPr w:horzAnchor=\"margin\" w:vertAnchor=\"%s\" w:tblpX=\"1\" w:tblpY=\"%d\"/>";
        String page = """
                <w:pgSz w:w="9600" w:h="8400"/>
                <w:pgMar w:top="480" w:bottom="480" w:left="600" w:right="600" w:header="0" w:footer="0"/>
                """;
        String rels = rel("c", "settings", "settings.xml");
        var parts = Map.of("word/settings.xml", MODERN);
        // 隐藏的分隔段没有推动文字锚点，第三张表也必须从同一位置计算。
        String hidden = "<w:p><w:pPr><w:rPr><w:vanish/></w:rPr></w:pPr></w:p>";
        String series = para("P") + table.formatted(position.formatted("text", 81), row(height, para("A")))
                + hidden + table.formatted(position.formatted("text", 1021), row(height, para("B")))
                + hidden + table.formatted(position.formatted("text", 2081), row(height, para("C")))
                + "<w:p><w:pPr><w:spacing w:line=\"280\" w:lineRule=\"exact\"/></w:pPr><w:r><w:t>Z</w:t></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(series, "", rels, parts, page, STYLES)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("C") - y.get("A") - 100) < .2f && y.get("Z") > y.get("C"),
                    "连续浮表不应按两张一组反复累加表高 " + y);
        }
        // 第一张窄表的上方环绕会回到前段。并入第三张表时，前段仍须排一次且只排一次。
        String narrow = table.replace("8400", "1800").formatted(
                position.formatted("text", 81).replace("/>", " w:topFromText=\"200\"/>"), row(height, para("A")));
        String prior = series.replace(table.formatted(position.formatted("text", 81), row(height, para("A"))), narrow)
                .replace("1021", "1421").replace("2081", "2581");
        try (var file = docs.pdf(DocxDocument.open(docs.input(prior, "", rels, parts, page, STYLES)))) {
            String shown = text(file, 1);
            require(file.getNumberOfPages() == 1 && shown.length() == 5 && "ABCPZ".chars().allMatch(c -> shown.indexOf(c) >= 0),
                    "回溯前段的连续浮表丢失或重复内容 " + shown);
        }
        // 续页只剩 B、C 两行，合计 80 磅。页内能整体让位才可提前放入后面的浮表。
        String previous = "<w:p><w:pPr><w:spacing w:line=\"6100\" w:lineRule=\"exact\"/></w:pPr>"
                + "<w:r><w:t>P</w:t></w:r></w:p>"
                + table.formatted("", row(height, para("A")) + row(height, para("B")) + row(height, para("C")));
        for (int h : new int[] {3000, 4650}) {
            String late = table.formatted(position.formatted("page", 1901),
                    row(height.replace("800", String.valueOf(h)), para("D")));
            try (var file = docs.pdf(DocxDocument.open(docs.input(previous + "<w:p/>" + late + para("Z"),
                    "", rels, parts, page, STYLES)))) {
                var y = positions(file, true, 2);
                require(Math.abs(y.get("C") - y.get("B") - 40) < .2f
                                && (h == 3000 ? y.get("B") > y.get("D") : !y.containsKey("D") && text(file, 3).contains("D")),
                        "预排浮表不得插入普通表格的续行之间 " + h + "/" + y);
            }
        }
    }

    private void adjacentColumnTables() throws IOException {
        // 左栏连续表共用正文起点，纵向各占 400 缇。右栏 C 按纸面横坐标回伸到左栏。
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="page" w:vertAnchor="text" w:tblpX="241" w:tblpY="%d"/>
                %s<w:tblW w:w="2000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                <w:tblCellMar><w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="2000"/></w:tblGrid>
                <w:tr><w:trPr><w:trHeight w:hRule="exact" w:val="400"/></w:trPr><w:tc>%s</w:tc></w:tr></w:tbl>
                """;
        String first = table.formatted(401, "", para("A"));
        String second = table.formatted(1, "", para("B"));
        String third = table.formatted(801, "", para("D"));
        String middle = para("P") + "<w:p><w:r><w:br w:type=\"column\"/></w:r></w:p>";
        String columns = "<w:cols w:num=\"2\" w:space=\"320\"/>";
        String never = "<w:tblOverlap w:val=\"never\"/>";
        record Trial(String prior, String order, int y, boolean avoid, boolean move) {}
        for (var t : List.of(new Trial(first, "A", 401, true, true), new Trial(first + second, "AB", 401, true, true),
                new Trial(first + second, "AB", 1, true, true), new Trial(first + second + third, "ABD", 801, true, true),
                new Trial(first + second, "AB", 401, false, false), new Trial(first + second, "AB", 800, true, true),
                new Trial(first + second, "AB", 801, true, false), new Trial(first + second, "AB", 802, true, false))) {
            String body = para("H") + t.prior() + middle + table.formatted(t.y(), t.avoid() ? never : "", para("C")) + para("Z");
            var input = docs.input(body, columns, rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("H" + t.order() + "PCZ")
                                && Math.abs(x.get("A") - 12) < .1f && (t.move() ? x.get("C") >= x.get("A") + 100
                                : Math.abs(x.get("C") - x.get("A")) < .1f),
                        "合排浮表逐张约束后栏。禁叠且表框相交才避让 " + t.order() + " " + t.y() + " " + t.avoid() + " " + x);
            }
        }
        // 反向次序。此前左栏的禁叠表 X 已在右栏占位，随后合排的 A 可原地放下，但 B 需要独立让开。
        String right = table.replace("tblpX=\"241\"", "tblpX=\"2561\"");
        String prior = para("H") + right.formatted(241, never, para("X")) + middle + para("J");
        String pair = right.formatted(401, "", para("A")) + right.formatted(1, "", para("B"));
        var input = docs.input(prior + pair + para("Z"), columns, rel("c", "settings", "settings.xml"),
                Map.of("word/settings.xml", MODERN));
        try (var file = docs.pdf(DocxDocument.open(input))) {
            var x = positions(file);
            var y = positions(file, true);
            require(file.getNumberOfPages() == 1 && text(file, 1).equals("HXPJABZ")
                            && Math.abs(x.get("A") - x.get("X")) < .1f && x.get("B") + 100 <= x.get("X")
                            && Math.abs(y.get("B") - y.get("X")) < .1f,
                    "合排后表与前栏禁叠表相交时，按自身表框避让 " + x + " " + y);
        }
    }

    private void fixedMarginTableFit() throws IOException {
        // 版心 468 磅。前两行合计 305 磅，固定表下移 20 磅。页脚起点为 516 磅。
        String paper = """
                <w:pgSz w:w="9600" w:h="10800"/>
                <w:pgMar w:top="480" w:bottom="960" w:left="600" w:right="600" w:header="100" w:footer="200"/>
                """;
        String heights = "<w:cantSplit/><w:trHeight w:val=\"%d\" w:hRule=\"exact\"/>";
        String body = """
                <w:p><w:r><w:t>U</w:t><w:br w:type="page"/></w:r></w:p>
                <w:tbl><w:tblPr><w:tblpPr %s w:tblpY="%d"/>
                  <w:tblW w:w="8400" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="8400"/></w:tblGrid>%s</w:tbl>
                <w:p><w:r><w:t>Z</w:t></w:r></w:p>
                """;
        String head = row(heights.formatted(2800), para("A")) + row(heights.formatted(3300), para("B"));
        String footer = "<w:ftr xmlns:w=\"" + W + "\"><w:p><w:pPr><w:spacing w:line=\"280\" w:lineRule=\"exact\"/>"
                + "</w:pPr><w:r><w:t>F</w:t></w:r></w:p></w:ftr>";
        String refs = rel("c", "settings", "settings.xml") + rel("f", "footer", "footer.xml");
        String part = "<w:footerReference w:type=\"default\" r:id=\"f\"/>";
        byte[] old = new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8);
        record Case(String axis, int offset, int last, boolean modern, boolean fits) {}
        for (var c : List.of(new Case("", 401, 3260, false, true),
                new Case("margin", 401, 3261, false, false), new Case("margin", 401, 2900, false, true),
                new Case("margin", 401, 2900, true, false), new Case("text", 401, 2900, false, false),
                new Case("margin", 1281, 2900, false, false))) {
            String attr = c.axis().isEmpty() ? "" : "w:vertAnchor=\"" + c.axis() + "\"";
            String rows = head + row(heights.formatted(c.last()), para("C"));
            var parts = Map.of("word/settings.xml", c.modern() ? MODERN : old, "word/footer.xml", footer.getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body.formatted(attr, c.offset(), rows), part, refs, parts, paper, STYLES)))) {
                String page = text(file, 2);
                require(page.contains("A") && page.contains("B") && page.contains("F")
                        && page.contains("C") == c.fits() && (c.fits() || text(file, 3).contains("C")),
                        "浮表应在锚点校验整表高度，偏移不得压住页脚 " + c + " " + page);
            }
        }
    }

    private void floatingTablePairs() throws IOException {
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:vertAnchor="%1$s" w:horzAnchor="margin" w:tblpXSpec="right"
                  w:tblpY="%2$d" w:rightFromText="120" w:leftFromText="120"/><w:tblOverlap w:val="never"/>
                  <w:tblW w:type="dxa" w:w="%3$d"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="%3$d"/></w:tblGrid>%4$s</w:tbl>
                """;
        String first = row("", para("1")) + row("", para("2"));
        String second = row("", para("3")) + row("", para("4"));
        String settings = rel("c", "settings", "settings.xml");
        String page = PAGE.replace("2400", "4800");
        var old = new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8);
        // 两张窄表之间有一行正文。后表按实收段底向下 8 磅，不重计前表的 60 磅。
        String right = table.formatted("text", 1, 1620, first + row("", para("5")) + row("", para("6"))
                + row("", para("7")));
        for (int offset : List.of(160, 161, 162)) {
            String left = table.formatted("text", offset, 1200, second)
                    .replace("tblpXSpec=\"right\"", "tblpXSpec=\"left\" w:topFromText=\"160\"");
            var sample = docs.input(right + para("A") + left + para("Z"), "", settings,
                    Map.of("word/settings.xml", MODERN), page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                var shown = text(file, 1);
                float expected = offset == 160 ? 68 : 12 + (offset - 1) / 20f;
                require(Math.abs(y.get("3") - y.get("1") - expected) < .02 && shown.equals("12567A34Z"),
                        "两张窄表间的段底、避让或读取顺序错误 " + offset + y + shown);
            }
        }
        // 表间 12 磅只能放下行框，22 磅还可放下段后距。旧版需两者同时满足。
        for (int gap : new int[]{240, 440}) {
            String pair = para("P") + table.formatted("text", 301, 4320, first)
                    + table.formatted("text", 781 + gap, 4320, second);
            String end = "<w:p><w:pPr><w:spacing w:after=\"200\"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(pair + end + para("B"), "", settings,
                    Map.of("word/settings.xml", old), page, STYLES)))) {
                var y = positions(file, true);
                float expected = gap == 240 ? 24 : -22;
                require(Math.abs(y.get("A") - y.get("3") - expected) < .3f,
                        "旧版末行及段后距应共同避让连续通栏浮表 " + y);
            }
        }
        // 侧文末端仍在前表的环绕区内。后表禁止重叠时必须从前表下方起排。
        String body = table.formatted("page", 241, 1620, first + row("", para("5"))) + para("A")
                + table.formatted("text", 241, 4320, second) + para("Z");
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings,
                Map.of("word/settings.xml", MODERN), page, STYLES)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("3") - y.get("1") - 36) < .3f, "两表之间的侧文不能解除禁止重叠 " + y);
        }
        // 先写的纸面表 A 在 B 下方。C 借上一空段定位时，先让该段避开 A，再按 C 的最终位置回绕正文。
        String placed = table.replace("<w:tblOverlap w:val=\"never\"/>", "");
        String height = "<w:trHeight w:val=\"600\" w:hRule=\"exact\"/>";
        // 正文位置在 y=12，前表从 y=72 开始。后表向上偏 10 磅，分别放在前表上面、刚好接触、相交。
        for (int h : List.of(900, 1400, 1420)) {
            String pair = table.formatted("margin", 1201, 4320,
                    row(height.replace("600", "3120"), para("A")))
                    + table.formatted("text", -199, 1400, row(height.replace("600", "" + h), para("B")));
            try (var file = docs.pdf(DocxDocument.open(docs.input(pair + "<w:p/>", "", settings,
                    Map.of("word/settings.xml", MODERN), page, STYLES)))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("A") - y.get("B") - Math.max(70, h / 20f)) < .2,
                        "相邻浮表的负偏移应沿用文字锚点，并按实际占位避碰 " + h + y);
            }
        }
        for (boolean earlier : List.of(false, true)) {
            String triple = (earlier ? placed.formatted("page", 1880, 4320, row(height, para("A"))) : "")
                    + para("L") + para("T") + placed.formatted("page", 920, 4320, row(height, para("B")))
                    + "<w:p/><w:p/>" + placed.formatted("text", -23, 4320, row(height, para("C"))) + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(triple, "", settings,
                    Map.of("word/settings.xml", MODERN), page, STYLES)))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("C") - y.get("B") - (earlier ? 88.8 : 52.8)) < .2
                        && Math.abs(y.get("Z") - y.get("C") - 42) < .2, "浮表借用前段时漏掉已提交的排除区 " + y);
            }
        }
    }

    private void floatingTableAnchors() throws IOException {
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:vertAnchor="%1$s" w:horzAnchor="page" w:tblpX="%2$d"
                  w:tblpY="%3$d" w:rightFromText="120" w:leftFromText="120"/>%4$s
                  <w:tblW w:type="dxa" w:w="%5$d"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="%5$d"/></w:tblGrid>%6$s</w:tbl>
                """;
        String height = "<w:trHeight w:val=\"%d\" w:hRule=\"exact\"/>";
        String page = PAGE.replace("2400", "3840").replace("\"240\"", "\"480\"");
        String settings = rel("c", "settings", "settings.xml");
        var parts = Map.of("word/settings.xml", MODERN);
        // 固定参照的通栏表相隔一行时，正文留在两表之间。少一缇时正文让到第二张表下。
        String firstFixed = table.formatted("page", 481, 481, "", 3840, row(height.formatted(700), para("A")));
        for (String axis : List.of("page", "margin")) {
            for (int gap : new int[]{239, 240}) {
                int y = (axis.equals("page") ? 481 : 1) + 700 + gap;
                String nextFixed = table.formatted(axis, 481, y, "", 3840, row(height.formatted(700), para("B")));
                String body = firstFixed + para("P") + nextFixed + para("Q");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page, STYLES)))) {
                    var at = positions(file, true);
                    require(file.getNumberOfPages() == 1 && at.keySet().containsAll(List.of("A", "B", "P", "Q"))
                            && (at.get("P") > at.get("B")) == (gap < 240) && at.get("Q") > at.get("P"),
                            "固定浮表回看与正文避让应使用相同的物理上沿 " + axis + "/" + gap + at);
                }
            }
        }
        // 窄表侵入一缇时，前段的末行向右侧绕排。触线则保留原行首。
        for (int gap : new int[]{239, 240}) {
            String side = table.formatted("page", 481, 481 + 240 + gap, "", 2400,
                    row(height.formatted(700), para("B")));
            String body = para("A") + para("P") + side + para("Q");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page, STYLES)))) {
                var at = positions(file);
                require(file.getNumberOfPages() == 1 && at.get("Q") > at.get("A")
                        && Math.abs(at.get("P") - at.get(gap < 240 ? "Q" : "A")) < .1,
                        "窄浮表预放应按前段实际相交的行避让 " + gap + at);
            }
        }
        // 通栏浮表推开正文，段锚仍以表前为基准。第二行才出现的行锚只在新版随正文下移。
        String full = table.formatted("text", 480, 0, "", 3840, row(height.formatted(1400), para("T")));
        String marker = """
                <w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml"><v:rect fillcolor="#CC0000" stroked="f"
                  style="position:absolute;margin-left:%dpt;margin-top:12pt;width:22pt;height:8pt;mso-position-horizontal-relative:text;mso-position-vertical-relative:%s"/>
                </w:pict></w:r>
                """;
        String anchored = """
                <w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="320" w:lineRule="exact"/></w:pPr>
                  <w:r><w:t>P</w:t><w:br/></w:r>%s%s<w:r><w:t>Q</w:t></w:r></w:p>
                """.formatted(marker.formatted(90, "text"), marker.formatted(150, "line"));
        for (int mode : new int[]{14, 15}) {
            byte[] config = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + mode + "\"").getBytes(UTF_8);
            var source = docs.input(full + anchored, "", settings, Map.of("word/settings.xml", config), page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var image = new PDFRenderer(file).renderImage(0);
                var pos = positions(file, true);
                require(file.getNumberOfPages() == 1 && pos.get("P") > 94 && pos.get("Q") > 110
                                && (image.getRGB(125, 40) & 0xffffff) == 0xcc0000
                                && (image.getRGB(185, mode == 14 ? 56 : 126) & 0xffffff) == 0xcc0000,
                        "通栏浮表后的段锚、行锚或正文位置错误 " + mode + " " + pos);
            }
        }
        // 表前恰有一行正文可放下时，用掉的是自己的行高和段后距，段锚只退回余下的避让距离。
        String prefix = "<w:p><w:pPr><w:spacing w:after=\"120\" w:line=\"320\" w:lineRule=\"exact\"/></w:pPr>"
                + "<w:r><w:t>A</w:t></w:r></w:p>";
        for (int offset : new int[]{319, 320, 321}) {
            String trialTable = table.formatted("text", 480, offset, "", 3840, row(height.formatted(700), para("T")));
            try (var file = docs.pdf(DocxDocument.open(docs.input(trialTable + prefix + anchored, "", settings, parts, page, STYLES)))) {
                var image = new PDFRenderer(file).renderImage(0);
                var pos = positions(file, true);
                boolean above = offset >= 320;
                require(file.getNumberOfPages() == 1 && (pos.get("A") < pos.get("T")) == above
                                && pos.get("P") > pos.get("T") && pos.get("Q") > pos.get("P")
                                && (image.getRGB(125, above ? 62 : 113) & 0xffffff) == 0xcc0000
                                && (image.getRGB(185, above ? 107 : 129) & 0xffffff) == 0xcc0000,
                        "浮表上方已排的段落必须保留在段锚之前，行锚仍随文字定位 " + offset + " " + pos);
            }
        }
        // 两张相邻通栏表只移开正文。段落有底纹或边框时，仍要传递同一个段锚起点。
        String twoTables = table.formatted("page", 480, 480, "", 3840, row(height.formatted(800), para("T")))
                + table.formatted("page", 480, 1480, "", 3840, row(height.formatted(800), para("U")));
        for (String decoration : List.of("", "<w:shd w:fill=\"FFFFFF\"/>",
                "<w:pBdr><w:top w:val=\"single\" w:sz=\"8\" w:space=\"4\"/></w:pBdr>")) {
            var body = twoTables + anchored.replace("<w:pPr>", "<w:pPr>" + decoration)
                    + "<w:p><w:pPr>" + decoration + "</w:pPr></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page, STYLES)))) {
                var image = new PDFRenderer(file).renderImage(0);
                var pos = positions(file, true);
                require(file.getNumberOfPages() == 1 && pos.get("P") > 114 && pos.get("Q") > 130
                                && (image.getRGB(125, 40) & 0xffffff) == 0xcc0000
                                && (image.getRGB(125, 130) & 0xffffff) != 0xcc0000,
                        "相邻通栏表后的段锚随正文下移 " + decoration + " " + pos);
            }
        }
        // 旧版的通栏绕排区之间只要留一缇，段锚就能先停在前表底。接触时仍取两表前。
        for (int gap : new int[]{-1, 0, 1}) {
            String pair = twoTables.replace("1480", Integer.toString(1280 + gap));
            var oldMode = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"14\"").getBytes(UTF_8);
            try (var file = docs.pdf(DocxDocument.open(docs.input(pair + anchored, "", settings,
                    Map.of("word/settings.xml", oldMode), page, STYLES)))) {
                var image = new PDFRenderer(file).renderImage(0);
                require((image.getRGB(125, gap > 0 ? 80 : 40) & 0xffffff) == 0xcc0000,
                        "旧版相邻表的段锚未按净空定位 " + gap);
            }
        }
        // 版心 2880 缇，前段 240 缇，整表 2100 缇。临界前后各加一缇，后文不能把已放下的表拉走。
        record TextAnchor(int lead, int y, int top, boolean firstRow, boolean lastRow) {}
        String fixedRows = row(height.formatted(700), para("A")) + row(height.formatted(700), para("B"))
                + row(height.formatted(700), para("C"));
        for (var test : List.of(new TextAnchor(540, 0, 180, true, true), new TextAnchor(541, 0, 180, false, false),
                new TextAnchor(379, 161, 180, true, true), new TextAnchor(380, 161, 180, false, false),
                new TextAnchor(1440, 0, 0, true, false))) {
            String lead = para("H").replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\"" + test.lead()
                    + "\" w:lineRule=\"exact\"/></w:pPr>");
            String anchor = table.formatted("text", 960, test.y(), "", 2400, fixedRows)
                    .replace("<w:tblpPr", "<w:tblpPr w:topFromText=\"" + test.top() + "\"");
            var sample = docs.input(lead + para("P") + anchor + para("Z").repeat(9), "", settings, parts, page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                String start = text(file, 1);
                require(start.contains("P") && start.contains("A") == test.firstRow()
                                && start.contains("C") == test.lastRow() && (test.lastRow() || text(file, 2).contains("C")),
                        "文字锚点浮表的回看和整表跨页位置错误 " + test + start);
            }
        }
        // 相邻 H、P 的段距取大。浮表隔开 P、Q，Q 的段前距从表侧重新计入，翻页后省略。
        String floats = table.formatted("text", 960, 0, "", 2400, row(height.formatted(900), para("T")))
                .replace("<w:tblpPr", "<w:tblpPr w:topFromText=\"180\"");
        String paragraph = """
                <w:p><w:pPr><w:spacing w:before="120" w:after="240"/></w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                """;
        for (int lead : new int[]{240, 1440}) {
            String head = para("H").replace("<w:p>", "<w:p><w:pPr><w:spacing w:after=\"240\" w:line=\""
                    + lead + "\" w:lineRule=\"exact\"/></w:pPr>");
            String body = head + paragraph.formatted("P") + floats + paragraph.formatted("Q");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page, STYLES)))) {
                var previous = positions(file, true, 1);
                var next = positions(file, true, lead == 240 ? 1 : 2);
                require(previous.containsKey("P") && (lead != 240 || Math.abs(previous.get("P") - previous.get("H") - 24) < .01)
                                && Math.abs(next.get("Q") - next.get("T") - (lead == 240 ? 6 : 0)) < .01,
                        "浮表前后段距结算错误 " + previous + next);
            }
        }
        // 行高合计恰好 2100 缇时，下方间距只阻挡后文。差一缇才拆表，末片旁的首段由页顶起排。
        String beside = table.formatted("text", 960, 0, "", 2400, fixedRows)
                .replace("<w:tblpPr", "<w:tblpPr w:bottomFromText=\"180\"");
        for (int lead : new int[]{540, 541}) {
            String head = para("H").replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\""
                    + lead + "\" w:lineRule=\"exact\"/></w:pPr>");
            String body = head + para("P") + beside + paragraph.formatted("Q") + para("Z").repeat(8);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page, STYLES)))) {
                var firstPage = positions(file, true, 1);
                var at = positions(file, true, lead == 540 ? 1 : 2);
                require(firstPage.containsKey("A") && firstPage.containsKey("C") == (lead == 540)
                                && at.containsKey("C") && at.containsKey("Q")
                                && Math.abs(at.get("Q") - at.get(lead == 540 ? "A" : "C") - (lead == 540 ? 6 : 0)) < .01,
                        "表格落页高度误收环绕间距或续页首段未齐顶 " + lead + firstPage + at);
            }
        }
        // 前段被通栏表推到下方，表前段与表后段仍由表格隔开。
        String upward = table.formatted("text", 480, -159, "", 3840, row(height.formatted(900), para("T")))
                .replace("<w:tblpPr", "<w:tblpPr w:topFromText=\"180\" w:bottomFromText=\"180\"");
        String separated = para("H") + paragraph.formatted("P") + upward + paragraph.formatted("Q");
        try (var file = docs.pdf(DocxDocument.open(docs.input(separated, "", settings, parts, page.replace("3840", "5400"), STYLES)))) {
            var at = positions(file, true);
            require(Math.abs(at.get("P") - at.get("T") - 60) < .01 && Math.abs(at.get("Q") - at.get("P") - 30) < .01,
                    "前段避让通栏浮表后两侧段距有误 " + at);
        }
        // 固定浮表已经提前落位时，P 与 Q 在行流中相邻，原稿仍由表格隔开。
        for (String axis : List.of("page", "margin")) {
            for (int width : new int[]{2400, 3840}) {
                String fixed = table.formatted(axis, 481, axis.equals("page") ? 481 : 1, "", width,
                        row(height.formatted(900), para("T")));
                String body = paragraph.formatted("P") + fixed + paragraph.formatted("Q");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page, STYLES)))) {
                    var at = positions(file, true);
                    require(Math.abs(at.get("Q") - at.get("P") - 30) < .01,
                            "固定浮表前后的段距应分别保留 " + axis + "/" + width + at);
                }
            }
        }
        // 版心 6000 缇，表前段 400 缇，整表 1500 缇。表顶占去 39 缇时，前文到
        // 4061 缇恰可落下。整表留页时 keepNext 到表为止，移页时才带走前段。
        String edgePage = """
                <w:pgSz w:w="9600" w:h="7600"/>
                <w:pgMar w:left="800" w:right="800" w:top="800" w:bottom="800" w:header="240" w:footer="240"/>
                """;
        String exactLine = """
                <w:p><w:pPr>%s<w:spacing w:before="0" w:after="0" w:line="%d" w:lineRule="exact"/></w:pPr>
                  <w:r><w:t>%s</w:t></w:r></w:p>
                """;
        // 前表已经将第二个空段让至表底。后表下沿相同，这一段只保留自己的 400 缇。
        String blank = exactLine.formatted("", 400, "").replace("<w:r><w:t></w:t></w:r>", "");
        String overlapTable = table.replace("w:horzAnchor=\"page\" w:tblpX=\"%2$d\"",
                "w:horzAnchor=\"margin\" w:tblpXSpec=\"right\"");
        String source = overlapTable.formatted("page", 0, 3400, "", 8000, row("<w:cantSplit/>" + height.formatted(1000),
                exactLine.formatted("", 400, "A")));
        String stacked = source + exactLine.formatted("", 400, "L") + exactLine.formatted("", 400, "T")
                + source.replace("3400", "1800").replace(">A<", ">B<") + blank.repeat(2)
                + source.replace(">A<", ">C<") + exactLine.formatted("", 400, "Z");
        try (var file = docs.pdf(DocxDocument.open(docs.input(stacked, "", settings, parts, edgePage, STYLES)))) {
            var at = positions(file, true);
            require(file.getNumberOfPages() == 1 && at.keySet().containsAll(Set.of("A", "B", "C", "L", "T", "Z"))
                            && Math.abs(at.get("Z") - at.get("C") - 70) < .1,
                    "已让至表底的空段不能重复消费侧绕距离 " + at);
        }
        String rowStyle = "<w:cantSplit/>" + height.formatted(500);
        String edgeRows = row(rowStyle, exactLine.formatted("", 400, "A")) + row(rowStyle, exactLine.formatted("", 400, "B"))
                + row(rowStyle, exactLine.formatted("", 400, "C"));
        // 版心 6000 缇，前文 1200 缇。原地能排 8 行，按纸面定位后再看实际净空。
        // 余量刚好 4200 缇时留 7 行，向下多一缇只留 6 行。高偏移不能把自然首片推出纸面。
        StringBuilder fixedGrid = new StringBuilder();
        for (char c = 'A'; c <= 'J'; c++) {
            fixedGrid.append(row("<w:cantSplit/>" + height.formatted(600), exactLine.formatted("", 400, "" + c)));
        }
        // 末片后文还须保留表下 300 缇的绕排距离。
        String fixedTail = table.replace("w:rightFromText=", "w:bottomFromText=\"300\" w:rightFromText=");
        record Slice(String axis, int y, int firstPage, String continuation, float delta) {}
        for (var test : List.of(new Slice("page", 2600, 1, "H", 90), new Slice("page", 2601, 1, "H", 90),
                new Slice("margin", 1802, 1, "G", 90), new Slice("page", 5881, 1, "G", 100),
                new Slice("page", 2000, 2, "I", 40))) {
            String body = exactLine.formatted("", 1200, "S")
                    + fixedTail.formatted(test.axis(), 801, test.y(), "", 8000, fixedGrid)
                    + exactLine.formatted("", 400, "Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, edgePage, STYLES)))) {
                var top = positions(file, true, test.firstPage());
                var rest = positions(file, true, test.firstPage() + 1);
                require(file.getNumberOfPages() == test.firstPage() + 1 && top.containsKey("A")
                        && rest.containsKey(test.continuation()) && !top.containsKey(test.continuation())
                        && Math.abs(top.get("A") - rest.get(test.continuation()) - test.delta()) < .2f
                        && Math.abs(rest.get("Z") - rest.get("J") - 45) < .2f,
                        "固定浮表首片定位与断点应分别取纸面、版心约束 " + test + top + rest);
            }
        }
        for (int lead : new int[]{4061, 4062, 4900}) {
            for (boolean keep : List.of(false, true)) {
                var body = exactLine.formatted("", lead, "S") + exactLine.formatted(keep ? "<w:keepNext/>" : "", 400, lead == 4900 ? "P" : "")
                        + table.formatted("page", 801, 840, "", 8000, edgeRows) + exactLine.formatted("", 400, "Z");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, edgePage, STYLES)))) {
                    var one = positions(file, true, 1);
                    var two = positions(file, true, 2);
                    boolean moved = lead > 4061;
                    require(file.getNumberOfPages() == 2 && one.containsKey("S") && one.containsKey("A") != moved
                                    && (moved ? Math.abs(two.get("Z") - two.get("A") - (keep ? 95 : 75)) < .01
                                              : two.get("Z") < 60)
                                    && (lead != 4900 || (keep ? two : one).containsKey("P")),
                            "固定浮表应给上方留空并保留表前同页关系 " + lead + "/" + keep + one + two);
                }
            }
        }
        // 两浮表之间有 B、A、P 三段。后表的上边界恰好接触 A 时不回推，再上移一缇则回推。
        String early = table.formatted("text", 481, 1, "", 3840, row(height.formatted(700), para("I")));
        String spaced = para("A").replace("<w:p>", "<w:p><w:pPr><w:spacing w:after=\"160\"/></w:pPr>");
        record Overlap(int y, int after, boolean moveA, boolean moveB) {}
        for (var item : List.of(new Overlap(-560, 160, false, false), new Overlap(-561, 160, true, false),
                new Overlap(-659, 0, true, true))) {
            String second = table.formatted("text", 481, item.y(), "", 3840, row(height.formatted(700), para("T")));
            String middle = item.after() == 0 ? para("P") : spaced.replace(">A<", ">P<");
            String body = para("H") + early + para("B") + spaced + middle + second + paragraph.formatted("Q");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page.replace("3840", "6000"), STYLES)))) {
                var at = positions(file, true, 1);
                require((at.get("B") > at.get("T")) == item.moveB() && (at.get("A") > at.get("T")) == item.moveA()
                                && at.get("P") > at.get("T") && Math.abs(at.get("Q") - at.get("P") - 18 - item.after() / 20f) < .01,
                        "多段正文须按后表的上界避让，表两侧段距分别保留 " + item + at);
            }
        }
        // 版心 5740 缇。表前段被推到表底后，P 的段后距与 Q 的段前距都保留。
        // P 与表同页即可，不能把已提前定位的表两侧正文再连成同页组。
        String far = table.formatted("text", 481, -819, "", 3840, fixedRows)
                .replace("<w:tblpPr", "<w:tblpPr w:bottomFromText=\"180\"");
        for (int lead : new int[]{1999, 2000, 2001}) {
            String body = """
                    <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr><w:r><w:t>H</w:t></w:r></w:p>
                    <w:p><w:pPr><w:spacing w:line="300" w:after="160"/></w:pPr><w:r><w:t>U</w:t></w:r></w:p>
                    <w:p><w:pPr><w:keepNext/><w:spacing w:line="340" w:after="160"/></w:pPr><w:r><w:t>P</w:t></w:r></w:p>
                    """.formatted(lead) + far + paragraph.formatted("Q");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page.replace("3840", "6700"), STYLES)))) {
                String first = text(file, 1);
                require(first.contains("P") && first.contains("Q") == (lead == 1999)
                                && (lead == 1999 || text(file, 2).contains("Q")),
                        "通栏表回看后应按原文分隔同页组，避让下界应包含显式偏移一缇 " + lead + first);
            }
        }
        // 纸面浮表本身和表内引用的脚注均放得下，只有下一段在脚注上方排不下。
        String notes = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:id="-1" w:type="separator"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1">%s</w:footnote>
                </w:footnotes>
                """.formatted(W, para("N"));
        var old = new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8);
        var withNotes = Map.of("word/settings.xml", old, "word/footnotes.xml", notes.getBytes(UTF_8));
        // 纸面表的上方留空 439 缇，表身 1500 缇，表下还剩 4061 缇。
        // 新版只在表底恢复有效段前距，旧版还要求末行段后距。空段同样消耗行高。
        record Below(int line, int before, int after, boolean blank, boolean legacy, boolean moved) {}
        for (var c : List.of(new Below(4061, 0, 100, false, false, false),
                new Below(4061, 0, 100, false, true, true), new Below(4062, 0, 0, true, false, true),
                new Below(3960, 100, 100, true, false, false), new Below(3961, 100, 100, false, false, false),
                new Below(3962, 100, 100, false, false, true))) {
            String lead = exactLine.formatted("", c.line(), c.blank() ? "" : "P")
                    .replace("before=\"0\"", "before=\"" + c.before() + "\"")
                    .replace("after=\"0\"", "after=\"" + c.after() + "\"");
            String body = lead + table.formatted("page", 801, 1240, "", 8000, edgeRows) + exactLine.formatted("", 400, "Z");
            var profile = Map.of("word/settings.xml", c.legacy() ? old : MODERN);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, profile, edgePage, STYLES)))) {
                String one = text(file, 1);
                String two = text(file, 2);
                require(file.getNumberOfPages() == 2 && one.contains("P") != c.blank()
                                && (c.moved() ? two : one).contains("ABC") && two.contains("Z")
                                && one.length() + two.length() == (c.blank() ? 4 : 5),
                        "固定浮表下首末行按同一净空试放 " + c + " " + one + "/" + two);
            }
        }
        // 表内有注时不能提前移走浮表。已排的空段若被表压到下方，必须与表内注共同报价。
        String annotated = edgeRows.replace(">A</w:t>", ">A</w:t><w:footnoteReference w:id=\"1\"/>");
        var notebook = Map.of("word/settings.xml", MODERN, "word/footnotes.xml", notes.getBytes(UTF_8));
        for (int line : List.of(400, 800, 3520, 4060)) {
            String body = exactLine.formatted("", line, "") + table.formatted("page", 801, 1240, "", 8000, annotated)
                    + exactLine.formatted("", 400, "Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings + rel("n", "footnotes", "footnotes.xml"),
                    notebook, edgePage, STYLES)))) {
                var at = positions(file, true, line == 4060 ? 2 : 1);
                require(file.getNumberOfPages() == (line > 800 ? 2 : 1)
                                && at.keySet().containsAll(Set.of("A", "1", "B", "C", "N"))
                                && at.get("N") > at.get("C") && Math.abs(at.get("1") - at.get("A")) < .1
                                && (line > 800 ? text(file, 2).contains("Z")
                                    : Math.abs(at.get("Z") - at.get("A") - (line == 400 ? 75 : 115)) < .1),
                        "表下空段须保留行高并尊重表内注区 " + line + " " + at);
            }
        }
        for (boolean cite : new boolean[]{false, true}) {
            String label = cite ? "<w:p><w:r><w:t>T</w:t><w:footnoteReference w:id=\"1\"/></w:r></w:p>" : para("T");
            String floated = table.formatted("page", 480, 781, "", 3840, row(height.formatted(2000), label));
            String body = para("P") + floated + para("Q");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings + rel("n", "footnotes", "footnotes.xml"),
                    withNotes, page, STYLES)))) {
                String text = text(file, 1);
                require(text.contains("P") && text.contains("T") && file.getNumberOfPages() == (cite ? 2 : 1)
                        && (cite ? text.contains("N") && text(file, 2).equals("Q") : text.contains("Q")),
                        "浮表后段应避让表内脚注 " + cite + text + "/" + file.getNumberOfPages());
            }
        }
        // 整表在同一页时，重复表头标志不影响文前避让。
        for (String header : List.of("", "<w:tblHeader/>")) {
            String rows = row(height.formatted(320) + header, para("A")) + row(height.formatted(320), para("B"));
            String body = para("P") + table.formatted("page", 480, 80, "", 3840, rows) + para("J");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page, STYLES)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("P") - y.get("A") - 32) < .2f, "整张浮表提前避让 " + header + y);
            }
        }
        // 先写下表不影响上表落页。禁止重叠且实际相交时，第二张表要独立换页。
        String avoid = "<w:tblOverlap w:val=\"never\"/>";
        String lower = table.formatted("page", 480, 1200, avoid, 3840, row(height.formatted(2000), para("L")));
        for (int top : new int[]{680, 760}) {
            String upper = table.formatted("page", 480, top, avoid, 3840, row(height.formatted(480), para("U")));
            String body = lower + upper + para("A") + para("B") + para("C");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page, STYLES)))) {
                var first = positions(file, true, 1);
                require(file.getNumberOfPages() == 2 && first.containsKey("L")
                        && (top == 680 ? Math.abs(first.getOrDefault("U", 0f) - first.get("L") + 26) < .2f
                        : !first.containsKey("U") && text(file, 2).contains("U")), "相邻纸面浮表 " + top + first);
            }
        }
        // 余下空间容得下两张纸面浮表，只是放不下正文首行。两种顺序的正文都应单独换页。
        String high = table.formatted("page", 480, 780, "", 3840, row(height.formatted(480), para("U")));
        String low = table.formatted("page", 480, 1200, "", 3840, row(height.formatted(2000), para("L")));
        for (String pair : List.of(low + high, high + low)) {
            String body = para("P") + pair + para("A") + para("B") + para("C");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page, STYLES)))) {
                var first = positions(file, true, 1);
                require(file.getNumberOfPages() == 2 && first.keySet().containsAll(List.of("P", "L", "U"))
                        && text(file, 2).equals("ABC"), "纸面浮表下的首行单独换页 " + first);
            }
        }
        // 表框上方只有 239 缇。纸张参照按表框计，文字参照按显式编码 240 缇计。
        for (String axis : List.of("page", "text")) {
            boolean fixed = axis.equals("page");
            String body = table.formatted(axis, 480, fixed ? 720 : 240, "", 3840,
                    row(height.formatted(480), para("U"))) + para("A") + para("B");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page, STYLES)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("A") - y.get("U") - (fixed ? 24 : -12)) < .2f,
                        "通栏浮表上方的临界距离 " + axis + y);
            }
        }
        // 窄浮表的排除区不应把另一张表借用的段落推到前表下方。
        String first = table.formatted("text", 2720, 360, "", 1440, row(height.formatted(800), para("X")));
        String second = table.formatted("text", 2720, -49, "", 1440, row(height.formatted(800), para("Y")));
        String body = para("P").repeat(3) + first + para("A").repeat(5) + second
                + para("Q") + para("R") + para("S") + para("Z");
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, page, STYLES)))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 1 && Math.abs(y.get("Q") - y.get("Y") - 2.5f) < .2f
                    && Math.abs(y.get("Y") - y.get("X") - 39.55f) < .2f, "相邻文字浮表 " + y);
        }
    }

    private void floatedLead() throws IOException {
        String stamp = rectangle("<wp:wrapNone/>", 6, 6, 10).replace("126599", "CC0000");
        String lead = "<w:p><w:pPr><w:spacing w:after=\"100\"/></w:pPr>" + stamp + "<w:r><w:t>H</w:t></w:r></w:p>";
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="margin" w:vertAnchor="text" w:tblpX="0" w:tblpY="%d"/>
                  <w:tblW w:w="4320" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="4320"/></w:tblGrid>
                  <w:tr><w:trPr><w:trHeight w:val="480" w:hRule="exact"/></w:trPr><w:tc>%s</w:tc></w:tr>
                </w:tbl>
                """;
        // 通栏表与段后距相交一缇时，段落落到表底。纸面框只横向推开该行和段内红标，红标纵坐标保留。
        for (int dy : new int[]{-40, -1, 0, 1}) {
            for (boolean wrap : new boolean[]{true, false}) {
                String mode = wrap ? SQUARE_WRAP : "<wp:wrapNone/>";
                String side = rectangle(mode, 64, 20, 49).replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
                String sample = lead + table.formatted(dy, para("C")) + para("M") + "<w:p>" + side + "</w:p>";
                try (var file = docs.pdf(DocxDocument.open(docs.input(sample, "", "", Map.of())))) {
                    var image = new PDFRenderer(file).renderImage(0);
                    var x = positions(file);
                    var y = positions(file, true);
                    int left = dy < 0 && wrap ? 81 : 12;
                    require(file.getNumberOfPages() == 1 && Math.abs(x.get("H") - left) < .1
                                    && (image.getRGB(left + 2, 24) & 0xffffff) == 0xcc0000
                                    && (dy >= 0 || Math.abs(x.get("M") - (wrap && dy == -40 ? 81 : 12)) < .1)
                                    && (dy < 0 ? y.get("H") > y.get("C") : y.get("H") < y.get("C"))
                                    && Math.abs(y.get("M") - y.get("H") - (dy < 0 ? 17 : 41)) < .1,
                            "浮表前的文字和段落锚点应分别定位 " + dy + "/" + wrap + " " + x + " " + y);
                }
            }
        }
        // 纸面框先于组合行写入。分配垂直余量时，表文随段落移动，纸面框不动。
        Map<String, Float> baseline = null;
        for (String mode : List.of("<wp:wrapNone/>", SQUARE_WRAP)) {
            String side = rectangle(mode, 64, 20, 61).replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
            String body = para("P") + lead + table.formatted(-1, para("C")) + para("M") + "<w:p>" + side + "</w:p>";
            var input = docs.input(body, "<w:vAlign w:val=\"both\"/>", "", Map.of());
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && (image.getRGB(60, 244) & 0xffffff) == 0x126599
                                && (image.getRGB(60, 324) & 0xffffff) != 0x126599
                                && (baseline == null || baseline.equals(y)),
                        "垂直两端对齐须分别登记固定图和表文 " + mode + " " + y + " " + baseline);
                baseline = y;
            }
        }
        // 图形相对段落定位。通栏浮表上方少一缇时，锚点仍在原位，只有文字行落到表下。
        for (int dy : new int[]{0, 239, 240, 241}) {
            String box = rectangle(SQUARE_WRAP, 32, 8, 60);
            String body = para("P") + table.formatted(dy, para("C")) + "<w:p>" + box + "</w:p>" + para("N");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                var image = new PDFRenderer(file).renderImage(0);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && (image.getRGB(15, 88) & 0xffffff) == 0x126599
                                && Math.abs(y.get("N") - y.get("C") - (dy < 240 ? 36 : 24)) < .1,
                        "通栏浮表和表后浮图应共享正文起点 " + dy + " " + y);
            }
        }
    }

    private void textAlignedTables(String narrow, String exact) throws IOException {
        // 窄表上移，后续三行仍能原地并排。正文不随表框一同移动。
        record Shift(String align, float rise) {}
        for (var sample : List.of(new Shift("top", .2f), new Shift("center", .4f), new Shift("bottom", .6f),
                new Shift("inside", .8f), new Shift("outside", 1))) {
            String answer = narrow.replace("tblpY=\"61\"", "tblpYSpec=\"" + sample.align() + "\"")
                    .formatted(exact.formatted(para("A")) + exact.formatted(para("B")));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(para("P") + answer + para("").repeat(3) + para("Z"))))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("A") - y.get("P") - (12 - sample.rise())) < .1
                                && Math.abs(y.get("B") - y.get("A") - 20) < .1 && Math.abs(y.get("Z") - y.get("P") - 48) < .1,
                        "文字旁浮表的对齐位置或表后空行错误 " + sample + " " + y);
            }
        }
        // 通栏表高 1440 缇，前段让到表下时需占两次行高。250 × 2 + 1440 − 20 恰好等于 1920。
        // 旧版窄表在自然锚点下放不下整表时，只有实占表框也越过栏底才拆片。
        record Probe(int mode, int width, int lead, String align, String rows, String expected) {}
        for (var sample : List.of(new Probe(14, 4320, 250, "outside", "123456", "123456A/X"),
                new Probe(14, 4320, 251, "outside", "123456", "A/123456X"),
                new Probe(14, 1620, 980, "outside", "1234", "A/1234X"),
                new Probe(14, 1620, 981, "outside", "1234", "A123/4X"),
                new Probe(14, 1620, 964, "top", "1234", "A/1234X"),
                new Probe(14, 1620, 965, "top", "1234", "A123/4X"),
                new Probe(15, 4320, 420, "outside", "123456", "A/123456X"))) {
            String lead = para("A").replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\"" + sample.lead()
                    + "\" w:lineRule=\"exact\"/></w:pPr>");
            var rows = new StringBuilder();
            for (char c : sample.rows().toCharArray())
                rows.append("<w:tr><w:tc>").append(para(String.valueOf(c))).append("</w:tc></w:tr>");
            String table = narrow.replace("1440", Integer.toString(sample.width()))
                    .replace("tblpY=\"61\"", "tblpYSpec=\"" + sample.align() + "\"")
                    .replace("<w:tblW ", "<w:tblOverlap w:val=\"never\"/><w:tblW ").formatted(rows);
            var settings = new String(MODERN, UTF_8).replace("\"15\"", "\"" + sample.mode() + "\"").getBytes(UTF_8);
            var fixture = docs.input(lead + table + para("X"), "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings));
            try (var file = docs.pdf(DocxDocument.open(fixture))) {
                require(file.getNumberOfPages() == 2 && (text(file, 1) + "/" + text(file, 2)).equals(sample.expected()),
                        "对齐浮表的前段避让或首片行界错误 " + sample + " " + text(file, 1));
            }
        }
    }

    private void fixedTableClearance(String table, String config, String columns) throws IOException {
        String legacy = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"14\"");
        String keep = legacy.replace("</w:compat>", "<w:doNotBreakWrappedTables/></w:compat>");
        var whole = Map.of("word/settings.xml", keep.getBytes(UTF_8));
        // 版心 96 磅，表高 100 磅。借用页边距的整表不能倒压已经排好的 P。
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("P") + table + para("Z"), "", config, whole)))) {
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("P")
                    && text(file, 2).equals("ABCDE") && text(file, 3).equals("Z"),
                    "页边距对齐的整表覆盖前文或丢失后文");
        }
        // 纸面底边对齐后表顶在 24 磅，正文从 12 磅开始。刚好接触时仍可同页。
        String page = PAGE.replace("2400", "2480").replace("bottom=\"240\"", "bottom=\"320\"");
        String tail = table.replace("vertAnchor=\"margin\"", "vertAnchor=\"page\"") + para("Z");
        String prefix = """
                <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr><w:r><w:t>P</w:t></w:r></w:p>
                """;
        for (int height : new int[]{239, 240, 241}) {
            String lead = prefix.formatted(height);
            try (var file = docs.pdf(DocxDocument.open(docs.input(lead + tail, "", config, whole, page, STYLES)))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).equals(height > 240 ? "P" : "PABCDE")
                        && text(file, 2).equals(height > 240 ? "ABCDEZ" : "Z"),
                        "纸面底部的浮表误判前文交叠 " + height);
            }
            var split = Map.of("word/settings.xml", legacy.getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(lead + tail, "", config, split, page, STYLES)))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("PABCD") && text(file, 2).equals("EZ"),
                        "用整表范围误判可拆首片 " + height);
            }
        }
        // 五行各 336 缇正好触及 P 下沿。每行再多一缇，旧版在表底借一行，现代版转到右栏。
        String left = table.replace("4320", "2000");
        record Start(int height, boolean modern, int leftOffset) {}
        for (var sample : List.of(new Start(335, false, 0), new Start(336, false, 0),
                new Start(337, false, 96), new Start(337, true, 0), new Start(400, true, 0))) {
            String form = prefix.formatted(240) + left.replace("val=\"400\"", "val=\"" + sample.height() + "\"") + para("Z");
            var rules = sample.modern() ? Map.of("word/settings.xml", MODERN) : whole;
            try (var file = docs.pdf(DocxDocument.open(docs.input(form, columns, config, rules, page, STYLES)))) {
                var x = positions(file);
                var y = positions(file, true);
                boolean placed = sample.modern() ? x.get("P") > 120 && y.get("Z") > y.get("P") + 10
                        : x.get("P") < 20 && Math.abs(y.get("P") - y.get("Z") - sample.leftOffset()) < .1;
                require(file.getNumberOfPages() == 1 && x.get("A") < 20 && x.get("Z") > 120 && placed,
                        "双栏底端整表未按实测表框核对前文 " + sample + " " + x + " / " + y);
            }
        }
        // 版心固定。下边距至少能放下 P 整行，且没有页脚占用，才能借用。不得让定位表跟随 P 换栏。
        String lead = prefix.formatted(240) + left + para("Z");
        for (int margin : new int[]{239, 240, 241}) {
            String paper = page.replace("2480", Integer.toString(2160 + margin))
                    .replace("bottom=\"320\"", "bottom=\"" + margin + "\"");
            try (var file = docs.pdf(DocxDocument.open(docs.input(lead, columns, config, whole, paper, STYLES)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && x.get("A") < 20 && x.get("Z") > 120
                                && (margin < 240 ? x.get("P") > 120 && y.get("P") < y.get("Z")
                                : x.get("P") < 20 && Math.abs(y.get("P") - y.get("Z") - 96) < .1),
                        "浮表下方的正文应核对整行空间 " + margin + " " + x + " / " + y);
            }
        }
        String footer = "<w:ftr xmlns:w=\"" + W + "\">" + para("T") + "</w:ftr>";
        var withFooter = new HashMap<>(whole);
        withFooter.put("word/footer.xml", footer.getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(lead, "<w:footerReference w:type=\"default\" r:id=\"f\"/>" + columns,
                config + rel("f", "footer", "footer.xml"), withFooter, page, STYLES)))) {
            var x = positions(file);
            require(file.getNumberOfPages() == 1 && x.get("A") < 20 && x.get("P") > 120
                            && x.get("Z") > 120 && x.containsKey("T"),
                    "首行不能借用页脚已有文字的下边距 " + x);
        }
        String side = prefix.formatted(240) + left.replace("2000", "1390") + para("Z");
        try (var file = docs.pdf(DocxDocument.open(docs.input(side, columns, config, whole, page, STYLES)))) {
            var x = positions(file);
            require(file.getNumberOfPages() == 1 && x.get("A") < 20 && x.get("P") > 81 && x.get("P") < 112
                            && Math.abs(x.get("P") - x.get("Z")) < 1,
                    "窄表旁有空间时前文应留在本栏 " + x);
        }
        // 跨过版心的末行仍能放在空白下边距中。若错拆，末行会从右栏画回已有正文的左栏顶。
        for (String position : List.of("top", "center", "bottom")) {
            String placed = position.equals("bottom") ? left.replace("vertAnchor=\"margin\"", "vertAnchor=\"page\"")
                    : left.replace("tblpYSpec=\"bottom\"", "tblpYSpec=\"" + position + "\"");
            var form = docs.input(prefix.formatted(240) + placed + para("Z"), columns, config, whole, page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(form))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("E") - y.get("A") - 80) < .1
                                && x.get("A") < 20 && x.get("Z") > 120
                                && x.get("P") < 20 && (position.equals("bottom") ? y.get("P") < y.get("A")
                                : y.get("P") > y.get("E") + 12 && y.get("P") < 122),
                        "双栏中明确保持的整表被拆开或压字 " + position + " " + x + " / " + y);
            }
        }
        String header = "<w:hdr xmlns:w=\"" + W + "\">" + para("H") + "</w:hdr>";
        var parts = new HashMap<>(whole);
        parts.put("word/header.xml", header.getBytes(UTF_8));
        int last = left.lastIndexOf("<w:tr>");
        String taller = left.substring(0, last) + left.substring(last).replace("val=\"400\"", "val=\"800\"");
        String center = taller.replace("tblpYSpec=\"bottom\"", "tblpYSpec=\"center\"");
        var form = docs.input(prefix.formatted(240) + center + para("Z"),
                "<w:headerReference w:type=\"default\" r:id=\"h\"/>" + columns,
                config + rel("h", "header", "header.xml"), parts, page, STYLES);
        try (var file = docs.pdf(DocxDocument.open(form))) {
            var y = positions(file, true, 1);
            require(!y.containsKey("A") || y.get("A") > y.get("H") + 8, "居中的整表上移压到了页眉 " + y);
        }
        String notes = "<w:footnotes xmlns:w=\"" + W + "\"><w:footnote w:id=\"1\">" + para("N") + "</w:footnote></w:footnotes>";
        parts = new HashMap<>(whole);
        parts.put("word/footnotes.xml", notes.getBytes(UTF_8));
        String ref = prefix.formatted(240).replace("</w:r>", "<w:footnoteReference w:id=\"1\"/></w:r>");
        form = docs.input(ref + left.replace("tblpYSpec=\"bottom\"", "tblpYSpec=\"top\"") + para("Z"), columns,
                config + rel("n", "footnotes", "footnotes.xml"), parts, page, STYLES);
        try (var file = docs.pdf(DocxDocument.open(form))) {
            var y = positions(file, true, 1);
            require(y.containsKey("N") && (!y.containsKey("E") || y.get("E") < y.get("N") - 8),
                    "换到右栏后覆盖左栏已收脚注 " + y);
        }
    }

    private void floatingTable() throws IOException {
        String table = FLOATING_TABLE;
        floatingTableOrigin(table);
        legacyRowGap();
        fixedMarginTableFit();
        adjacentTableAnchors();
        adjacentColumnTables();
        floatingTablePairs();
        floatingTableAnchors();
        floatedLead();
        String nested = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="4000"/></w:tblGrid><w:tr><w:tc>
                    %s<w:p><w:r><w:t>W</w:t><w:br w:clear="all"/><w:t>R</w:t></w:r></w:p>
                  </w:tc></w:tr>
                </w:tbl>
                """.formatted(table.replace("w:horzAnchor=\"page\"", "w:horzAnchor=\"text\""));
        try (var file = docs.pdf(DocxDocument.open(docs.input(nested, "", "", Map.of())))) {
            var x = positions(file);
            var y = positions(file, true);
            require(x.get("W") > x.get("R") + 75 && Math.abs(y.get("W") - y.get("C")) < 5
                    && y.get("R") > y.get("W") + 35, "单元格应先绕内浮表，清除环绕的换行回到表下 " + x + " / " + y);
        }
        String firstPage = para("P").repeat(4);
        String floating = """
                <w:tbl><w:tblPr>
                  <w:tblpPr w:horzAnchor="margin" w:vertAnchor="text" w:tblpX="1" w:tblpY="61"/>
                  <w:tblW w:w="4320" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                </w:tblPr><w:tblGrid><w:gridCol w:w="4320"/></w:tblGrid>%s</w:tbl>
                """;
        String row = "<w:tr><w:trPr><w:trHeight w:val=\"400\"/></w:trPr><w:tc>%s</w:tc></w:tr>";
        String narrow = floating.replace("4320", "1440").replace("w:tblpX=\"1\"", "w:tblpXSpec=\"right\"");
        String exact = row.replace("w:trHeight ", "w:trHeight w:hRule=\"exact\" ");
        // 方形环绕将普通表推到下一页，向上对齐它的浮表不能按未绕排的行高先画到第一页。
        String labelGrid = narrow.replaceFirst("<w:tblpPr [^>]+/>", "").formatted(exact.formatted(para("L")));
        String check = narrow.replace("tblpY=\"61\"", "tblpY=\"-399\"").formatted(exact.formatted(para("K")));
        for (boolean wrapped : List.of(true, false)) {
            String wrap = wrapped ? SQUARE_WRAP : "<wp:wrapNone/>";
            String lead = "<w:p>" + rectangle(wrap, 216, 48, 0) + "<w:r><w:t>A</w:t></w:r></w:p>" + para("P").repeat(3);
            try (var file = docs.pdf(DocxDocument.open(docs.input(lead + labelGrid + check + para("Z"), "", "", Map.of())))) {
                var y = positions(file, true);
                int last = wrapped ? 2 : 1;
                require(file.getNumberOfPages() == last && text(file, last).contains("L") && text(file, last).contains("K")
                                && (!wrapped || !text(file, 1).contains("K"))
                                && Math.abs(y.get("L") - y.get("K")) < .1,
                        "浮表应随前面重新绕排的文字锚点换页 " + wrapped + " " + y);
            }
        }
        // 两栏左缘在纸面 12、128 磅。纸面横坐标不会随锚点换栏而再偏移 116 磅。
        String twoColumns = "<w:cols w:num=\"2\" w:space=\"320\"/>";
        String columnTable = floating.replace("4320", "2000").replace("horzAnchor=\"margin\"", "horzAnchor=\"page\"")
                .replace("tblpX=\"1\"", "tblpX=\"2561\"").replace("tblpY=\"61\"", "tblpY=\"1\"");
        String config = rel("conf", "settings", "settings.xml");
        // 旧版固定 Y 的浮表可以占下边距。文档顺序在后的徽标和标题仍排在表上。
        String onPaper = floating.replace("vertAnchor=\"text\"", "vertAnchor=\"page\"")
                .replace("tblpY=\"61\"", "tblpY=\"721\"")
                .formatted(exact.formatted(para("T")).repeat(3) + exact.formatted(para("Q")));
        String title = "<w:p>" + rectangle(SQUARE_WRAP, 12, 6, 0)
                + "<w:r><w:t>L</w:t></w:r></w:p>";
        byte[] old = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"12\"").getBytes(UTF_8);
        try (var file = docs.pdf(DocxDocument.open(docs.input(onPaper + title, "", config, Map.of("word/settings.xml", old))))) {
            var xy = positions(file, true);
            require(file.getNumberOfPages() == 1 && xy.get("L") < 24 && xy.get("Q") > 96 && xy.get("Q") < 116
                            && positions(file).get("L") > 24, "纸面浮表末行或表上徽标错位 " + xy);
        }
        // 第一张文字锚定浮表后，第二张纸面通栏表占用 D 的原位置。即使仍可提取 D，也不能让底纹盖住它。
        String secondFloat = floating.replace("vertAnchor=\"text\"", "vertAnchor=\"page\"")
                .replace("tblpY=\"61\"", "tblpY=\"1481\"")
                .formatted(exact.formatted(para("U")).replace("<w:tc>", "<w:tc><w:tcPr><w:shd w:fill=\"CCE4FF\"/></w:tcPr>"));
        String betweenTables = para("A") + floating.formatted(exact.formatted(para("T")))
                + para("B") + para("C") + para("D") + secondFloat + para("Z");
        var twoTables = docs.input(betweenTables, "", config, Map.of("word/settings.xml", MODERN), PAGE.replace("2400", "3000"), STYLES);
        try (var file = docs.pdf(DocxDocument.open(twoTables))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 1 && y.get("C") < y.get("U")
                    && y.get("D") > y.get("U") + 18 && y.get("Z") > y.get("D") + 10,
                    "第二张定位浮表遮住前面的正文 " + y);
        }
        for (String lead : List.of(para("P").repeat(7), "<w:p><w:r><w:t>P</w:t><w:br w:type=\"column\"/></w:r></w:p>")) {
            var form = docs.input(lead + columnTable.formatted(exact.formatted(para("A"))) + para("Z"),
                    twoColumns, config, Map.of("word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(form))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("A") - 128.5f) < .1f
                                && Math.abs(x.get("Z") - 128) < .1f && y.get("Z") > y.get("A") + 19,
                        "换栏后的纸面浮表和下方正文应在右栏内 " + x + " / " + y);
            }
        }
        String leftForm = columnTable.replace("2561", "241");
        for (boolean allow : List.of(true, false)) {
            String middle = allow ? leftForm.replace("tblpY=\"1\"", "tblpY=\"401\"")
                    : leftForm.replace("<w:tblW ", "<w:tblOverlap w:val=\"never\"/><w:tblW ");
            var form = docs.input(para("P") + leftForm.formatted(exact.formatted(para("A")))
                    + middle.formatted(exact.formatted(para("B")))
                    + (allow ? leftForm.replace("tblpY=\"1\"", "tblpY=\"801\"").formatted(exact.formatted(para("C"))) : "")
                    + para("Z"), twoColumns, config, Map.of("word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(form))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && x.get("Z") < 20 && Math.abs(y.get("B") - y.get("A") - 20) < .1
                                && (!allow || Math.abs(y.get("C") - y.get("B") - 20) < .1)
                                && y.get("Z") > y.get(allow ? "C" : "B") + 19,
                        "同栏连续浮表应共享文字起点，显式禁重叠时应独立避让 " + allow + " " + x + " / " + y);
            }
        }
        textAlignedTables(narrow, exact);
        // 按本页放得下的完整行确定浮表对齐高度。下一页回到正文上缘，不重复首片偏移。
        String alignedTable = floating.replace("w:vertAnchor=\"text\"", "w:vertAnchor=\"margin\"")
                .replace("w:tblpY=\"61\"", "w:tblpYSpec=\"bottom\"");
        StringBuilder bands = new StringBuilder();
        for (char c = 'A'; c <= 'E'; c++) bands.append(exact.formatted(para(String.valueOf(c))));
        fixedTableClearance(alignedTable.formatted(bands), config, twoColumns);
        for (char c = 'F'; c <= 'H'; c++) bands.append(exact.formatted(para(String.valueOf(c))));
        String fragment = alignedTable.formatted(bands);
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("P") + fragment + para("Z"))))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("PABCD") && text(file, 2).equals("EFGHZ")
                            && Math.abs(y.get("A") - y.get("P") - 16) < .1 && Math.abs(y.get("E") - y.get("P")) < .1,
                    "底部对齐的跨页浮表不能把前几行移出纸面 " + y);
        }
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("P").repeat(3) + fragment.replace("bottom", "center"))))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("PPP") && text(file, 2).equals("ABCD")
                            && text(file, 3).equals("EFGH") && Math.abs(y.get("A") - y.get("E") - 8) < .1,
                    "居中浮表首片碰到前文时换页并保留首片的居中位置 " + y);
        }
        // 版心 96 磅。首片保留 15 磅页边距偏移后仍能放下四行，若与前文冲突则从下一页量起。
        String offsetTable = fragment.replace("w:tblpYSpec=\"bottom\"", "w:tblpY=\"301\"");
        for (int prefix : new int[]{1, 7}) {
            String lead = para("P").repeat(prefix);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(lead + offsetTable + para("Z"))))) {
                var y = positions(file, true);
                int startPage = prefix == 1 ? 1 : 2;
                require(file.getNumberOfPages() == startPage + 1 && text(file, startPage).endsWith("ABCD")
                                && text(file, startPage + 1).equals("EFGHZ")
                                && Math.abs(y.get("A") - y.get("E") - 15) < .1f,
                        "跨页浮表首片须相对页边距定位，不能把上页位移带到续页 " + prefix + " " + y);
            }
        }
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("P") + offsetTable.replace("tblpY=\"301\"", "tblpY=\"1901\""))))) {
            var y = positions(file, true);
            // 版心还可放 4 行，首片的纸面上限为 120 - 4 × 20 = 40 磅。
            // 由此处到正文下沿 108 磅只能放 3 行，续页从正文上缘起排。
            var next = positions(file, true, 2);
            var tailY = positions(file, true, 3);
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("PABC")
                            && text(file, 2).equals("DEFG") && text(file, 3).equals("H")
                            && Math.abs(y.get("A") - y.get("P") - 28) < .1f
                            && y.get("C") <= 108 && next.get("G") <= 108
                            && Math.abs(next.get("D") - y.get("P")) < .1f
                            && Math.abs(tailY.get("H") - y.get("P")) < .1f,
                    "首片须限于纸面并按版心重算断点，续页从版心顶接排 " + y + next + tailY);
        }
        // 末片上的首段从版心顶避让。文字与行锚点落在表下，段落锚点仍以避让前的位置为准。
        // 锚点偏移 14 磅，内框上边距 3.6 磅。框中文字与参照段落字号、行距相同。
        String captionBody = "<wps:txbx><w:txbxContent>" + para("X") + "</w:txbxContent></wps:txbx><wps:bodyPr/></wps:wsp>";
        String caption = rectangle("<wp:wrapNone/>", 34, 20, 14).replace("</wps:wsp>", captionBody);
        String tail = floating.replace("w:vertAnchor=\"text\"", "w:vertAnchor=\"margin\"")
                .formatted(exact.formatted(para("A")).repeat(7));
        for (var origin : List.of("paragraph", "line", "inline")) {
            String base = origin.equals("inline") ? tail.replaceFirst("<w:tblpPr[^>]*/>", "") : tail;
            String run = origin.equals("line") ? caption.replace("relativeFrom=\"paragraph\"", "relativeFrom=\"line\"") : caption;
            var sample = docs.modern(para("P") + base + "<w:p>" + run + "<w:r><w:t>T</w:t></w:r></w:p>");
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                float start = y.get(origin.equals("paragraph") ? "P" : "T");
                // Word 将与前文相交的固定浮表从次页起排，行内表从首页起排。末片的锚点语义相同。
                int last = origin.equals("inline") ? 2 : 3;
                require(file.getNumberOfPages() == last && text(file, last).contains("X")
                                && (last == 2 || text(file, 1).equals("P") && text(file, 2).equals("AAAA"))
                                && y.get("T") > y.get("P") + 50
                                && Math.abs(y.get("X") - start - 17.6f) < .1f,
                        "跨页浮表后的段落锚点、行锚点与普通表格须分别定位 " + origin + " " + y);
            }
        }
        // 先出现的签字浮表在文字锚点下方 60 磅。12 磅正文之后仍可放下 40 磅的通栏浮表。
        String signature = floating.replace("tblpY=\"61\"", "tblpY=\"1201\"").formatted(exact.formatted(para("S")));
        String services = floating.replace("tblpY=\"61\"", "tblpY=\"1\"")
                .replace("<w:tblW ", "<w:tblOverlap w:val=\"never\"/><w:tblW ")
                .formatted(exact.formatted(para("A")) + exact.formatted(para("B")));
        for (boolean fitsAbove : List.of(true, false)) {
            String lead = signature + para("P").repeat(fitsAbove ? 1 : 2);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(lead + services + para("Z"))))) {
                var y = positions(file, true);
                require(fitsAbove ? file.getNumberOfPages() == 1 && Math.abs(y.get("A") - y.get("P") - 12) < .1
                                && Math.abs(y.get("S") - y.get("B") - 28) < .1 && y.get("Z") > y.get("S") + 19
                                : file.getNumberOfPages() == 2 && !text(file, 1).contains("A") && text(file, 2).equals("ABZ"),
                        "后表只能在整张放得下时排到签字浮表上方 " + fitsAbove + " " + y);
            }
        }
        // 窄浮表和自动列宽的普通表并排。分节标记只带无环绕文本框时，即使文本越过纸底也留页。
        String inlineGrid = narrow.replaceFirst("<w:tblpPr [^>]+/>", "").replace("<w:tblLayout w:type=\"fixed\"/>", "")
                .formatted(exact.replace("400", "470").formatted(para("B")));
        String pair = para("P").repeat(6) + narrow.formatted(exact.formatted(para("A"))) + inlineGrid;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(pair.replace(inlineGrid, inlineGrid.replace("1440", "3400")) + para("Z"))))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("PPPPPPA") && text(file, 2).equals("BZ"),
                    "浮表旁放不下普通表的完整网格时应逐行分页");
        }
        String sheet = PAGE.replace("2400", "2880").replace("bottom=\"240\"", "bottom=\"720\"");
        for (String variant : List.of("anchor", "text", "break", "outside")) {
            String box = variant.equals("outside") ? rectangle("<wp:wrapNone/>", 34, 20, 30)
                    .replace("</wps:wsp>", captionBody) : caption;
            String mark = "<w:p><w:pPr>" + (variant.equals("break") ? "<w:pageBreakBefore/>" : "")
                    + "<w:sectPr>" + sheet + "</w:sectPr></w:pPr>" + box
                    + (variant.equals("text") ? "<w:r><w:t>T</w:t></w:r>" : "") + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(pair + mark + para("Z"))))) {
                var y = positions(file, true);
                int pageOfBox = variant.equals("anchor") || variant.equals("outside") ? 1 : 2;
                require(file.getNumberOfPages() == pageOfBox + 1 && text(file, 1).contains("B")
                                && Math.abs(y.get("A") - y.get("B") - 3) < .1 && text(file, pageOfBox).contains("X")
                                && (!variant.equals("text") || text(file, 2).contains("T"))
                                && text(file, pageOfBox + 1).equals("Z")
                                && (!variant.equals("outside") || Math.abs(y.get("X") - 150.72f) < .1
                                    && y.get("X") > file.getPage(0).getMediaBox().getHeight()),
                        "并排表后的分节文本框分页错误 " + variant + " " + y);
            }
        }
        String low = narrow.replace("tblpY=\"61\"", "tblpY=\"840\"").formatted(exact.formatted(para("A")));
        String high = narrow.replace("tblpY=\"61\"", "tblpY=\"-40\"").formatted(exact.formatted(para("B")));
        for (var between : List.of("", para("X"))) {
            var anchors = DocxDocument.open(docs.input(para("Z") + low + between + high + para("N"), "", "", Map.of()));
            try (var file = docs.pdf(anchors)) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && y.get("B") < y.get("A") - 20
                                && Math.abs(y.get("B") - y.get("N")) < 4 && y.get("N") > y.get("Z"),
                        "相邻浮表相对文字定位，已有下移量不能重复累加 " + y);
            }
        }
        String rightTable = narrow.replace("tblpY=\"61\"", "tblpY=\"0\"").formatted(exact.formatted(para("A")));
        String leftTable = narrow.replace("tblpY=\"61\"", "tblpY=\"-320\"")
                .replace("tblpXSpec=\"right\"", "tblpXSpec=\"left\"").formatted(exact.formatted(para("B")));
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("Z") + rightTable + leftTable + para("N"), "", "", Map.of())))) {
            var x = positions(file);
            require(x.get("Z") > x.get("B") + 70 && x.get("A") > x.get("Z") + 55,
                    "同一锚点的第二张表上移到上一段时，前段也应绕开表格 " + x);
        }
        // 两张浮表各自锚在上一段的中部。首段有文字落在环绕区之下，不能吞掉中间那一段。
        String lines = "<w:p><w:r><w:t>P</w:t><w:br/><w:t>Q</w:t><w:br/><w:t>R</w:t><w:br/><w:t>S</w:t></w:r></w:p>";
        String placed = narrow.replace("tblpY=\"61\"", "tblpY=\"-880\"").formatted(exact.formatted(para("A")));
        String next = narrow.replace("tblpY=\"61\"", "tblpY=\"-920\"")
                .replace("tblpXSpec=\"right\"", "tblpXSpec=\"left\"").formatted(exact.formatted(para("B")));
        try (var file = docs.pdf(DocxDocument.open(docs.input(lines + placed + para("X") + next + para("N"), "", "", Map.of())))) {
            String text = new PDFTextStripper().getText(file).replaceAll("\\s+", "");
            require(text.length() == 8 && "ABNPQRSX".chars().allMatch(ch -> text.indexOf(ch) >= 0),
                    "浮表合并环绕时每段文字只能出现一次 " + text);
        }
        var above = floating.replace("w:tblpY=\"61\"", "w:tblpY=\"-440\"")
                .replace("4320", "1600").formatted(row.formatted(para("T")));
        String raised = para("A").repeat(6) + "<w:p/>" + above + para("B");
        var page = PAGE.replace("2400", "2640").replace("top=\"240\"", "top=\"480\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(raised, "", "", Map.of(), page, STYLES)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("AAAAAA") && text(file, 2).equals("TB"),
                    "负偏移浮表应随文字锚点换页，不能被前一空段保留在页底 " + text(file, 1) + "/"
                            + text(file, 2) + " " + positions(file, true));
        }
        // 版心 96 磅。前段恰能留在首页时只移动表，差一缇时前段必须跟到次页重新绕排。
        String lifted = floating.replace("tblpY=\"61\"", "tblpY=\"-73\"").formatted(row.formatted(para("T")));
        for (int extra : new int[]{0, 1}) {
            String lead = "<w:p><w:pPr><w:spacing w:line=\"" + (1680 + extra) + "\" w:lineRule=\"exact\"/></w:pPr></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(lead + para("P") + lifted + para("B"))))) {
                var y = positions(file, true, 2);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals(extra == 0 ? "P" : "")
                                && text(file, 2).equals(extra == 0 ? "TB" : "TPB")
                                && Math.abs(y.get("B") - y.get("T") - (extra == 0 ? 20 : 32)) < .1,
                        "浮表不能覆盖随它换页的前段，也不能带走能留在原页的正文 " + extra + "/" + y);
            }
        }
        // 负偏移小于空段的段后距。旧版要求连段后距也在表顶以上，新版只检查行框。
        for (boolean legacy : List.of(false, true)) {
            String body = para("L").repeat(8) + "<w:p><w:pPr><w:spacing w:after=\"120\"/></w:pPr></w:p>" + lifted + para("B");
            try (var file = docs.pdf(DocxDocument.open(legacy ? docs.input(body, "", "", Map.of()) : docs.modern(body)))) {
                var y = positions(file, true, 2);
                require(file.getNumberOfPages() == 2 && text(file, 2).equals("TB")
                                && Math.abs(y.get("B") - y.get("T") - (legacy ? 38 : 20)) < .1,
                        "换页浮表前的空段应按兼容模式避让表框 " + legacy + "/" + y);
            }
        }
        String beside = floating.replace("4320", "3480").replace("tblpX=\"1\"", "tblpX=\"840\"")
                .formatted(row.formatted(para("T"))) + """
                <w:p><w:pPr><w:ind w:firstLine="1000"/></w:pPr><w:r><w:t>ABC</w:t></w:r></w:p>""";
        try (var file = docs.pdf(DocxDocument.open(docs.input(beside, "", "", Map.of())))) {
            var x = positions(file);
            var y = positions(file, true);
            require(y.get("A") - y.get("T") >= 19 && Math.abs(x.get("A") - 62) < .1f
                    && Math.abs(y.get("C") - y.get("A")) < .1f, "缩进占满侧栏时，首行应完整移到浮表下方");
        }
        for (String type : List.of("column", "page", "textWrapping")) {
            String turn = floating.replace("4320", "3240").formatted(exact.replace("400", "1440")
                    .formatted(para("T"))) + """
                    <w:p><w:r><w:t>A</w:t><w:br w:type="%s"/><w:t>BCDEFGHIJKLMNOP</w:t></w:r></w:p>
                    """.formatted(type);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(turn)))) {
                var x = positions(file);
                var y = positions(file, true);
                if (type.equals("textWrapping")) {
                    // 同一浮表与行宽下，Word 将完整长词移到表下。换成短词后才会继续从右侧绕排。
                    require(file.getNumberOfPages() == 1 && x.get("A") > 160 && Math.abs(x.get("B") - 12) < .1f
                                    && y.get("B") - y.get("T") >= 71 && Math.abs(y.get("P") - y.get("B")) < .1f,
                            "换行后放不下的整词应在浮表下方同一行排完 " + x + " / " + y);
                    String words = turn.replace("BCDEFGHIJKLMNOP", "BCDE FGH IJK LMNOP");
                    try (var shortWords = docs.pdf(DocxDocument.open(docs.modern(words)))) {
                        var start = positions(shortWords);
                        var base = positions(shortWords, true);
                        require(shortWords.getNumberOfPages() == 1 && start.get("A") > 160 && start.get("B") > 160
                                        && Math.abs(base.get("B") - base.get("A") - 12) < .1f,
                                "普通换行后能放下的词应继续绕排浮表 " + start + " / " + base);
                    }
                    continue;
                }
                require(file.getNumberOfPages() == 2 && text(file, 1).contains("T") && x.get("A") > 160
                                && text(file, 2).equals("BCDEFGHIJKLMNOP") && Math.abs(x.get("B") - 12) < .1f
                                && Math.abs(y.get("P") - y.get("B")) < .1f,
                        "浮表绕排越过分页或分栏符 " + type + " " + x + " / " + y);
            }
        }
        // 浮表左侧尚可容纳缩进，但放不下正文。清除符本身不应在表底再占一行。
        String clear = beside.replace("w:firstLine=\"1000\"", "w:left=\"760\"")
                .replace("<w:t>ABC", "<w:br w:clear=\"all\"/><w:t>ABC");
        try (var file = docs.pdf(DocxDocument.open(docs.input(clear, "", "", Map.of())))) {
            var y = positions(file, true);
            require(Math.abs(y.get("A") - y.get("T") - 20) < .2f, "空行清除绕排后多留了一行 " + y);
        }
        String titled = """
                <w:p><w:pPr><w:spacing w:before="160"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:before="160"/></w:pPr><w:r><w:t>B</w:t></w:r></w:p>
                """;
        String afloat = floating.formatted(row.formatted(para("T")));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(afloat.replace("tblpY=\"61\"", "tblpY=\"720\"") + titled)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("T") - y.get("A") - 36) < .1f && Math.abs(y.get("B") - y.get("A") - 20) < .1f,
                    "节首浮表后的首段应贴顶，第二段应留段前距 " + y);
        }
        String side = afloat.replace("4320", "1440").replace("tblpY=\"61\"", "tblpY=\"0\"")
                .replace("w:val=\"400\"", "w:val=\"280\"");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(side + titled)))) {
            var x = positions(file);
            require(x.get("A") > 80 && x.get("A").equals(x.get("B")), "窄浮表尾部与段前距相交也须避让 " + x);
        }
        // 表边仍有 27 磅。短词可贴顶，首词放不下时整行移到表下，再留 8 磅段前距。
        for (var axis : List.of("text", "margin")) {
            String edge = afloat.replace("4320", "3780").replace("tblpY=\"61\"", "tblpY=\"1\"")
                    .replace("vertAnchor=\"text\"", "vertAnchor=\"" + axis + "\"");
            for (String word : List.of("A", "ABCDEFGH")) {
                String sideTitle = titled.replace(">A<", ">" + word + "<");
                try (var file = docs.pdf(DocxDocument.open(docs.modern(edge + sideTitle)))) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("A") - y.get("T") - (word.equals("A") ? 0 : 28)) < .3f,
                            "节首浮表只有实际侧排的首行才免段前距 " + axis + word + y);
                }
            }
        }
        // 通栏浮表后的手工段前距在表底重新起算，后一段只补足两个段距之差。
        String spaced = floating.formatted(row.formatted(para("T"))) + """
                <w:p><w:pPr><w:spacing w:before="120" w:after="60"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:before="120"/></w:pPr><w:r><w:t>B</w:t></w:r></w:p>
                """;
        // 远处的页边距浮表会启用侧绕跟踪，但不能改变通栏表下方正文的起点。
        String remote = narrow.replace("vertAnchor=\"text\"", "vertAnchor=\"margin\"")
                .replace("tblpY=\"61\"", "tblpY=\"1281\"").formatted(row.formatted(para("H"))) + para("J");
        for (String later : List.of("", remote)) {
            String top = spaced.replace("tblpY=\"61\"", "tblpY=\"1\"");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(top + later)))) {
                var y = positions(file, true);
                require((later.isEmpty() || y.get("H") - y.get("B") > 12)
                        && Math.abs(y.get("A") - y.get("T") - 26) < .1f
                        && Math.abs(y.get("B") - y.get("A") - 18) < .1f,
                        "通栏浮表下的段前距不应受远处绕排影响 " + y);
            }
        }
        for (boolean auto : new boolean[]{false, true}) {
            String body = auto ? spaced.replace("w:after=\"60\"", "w:beforeAutospacing=\"1\" w:after=\"60\"") : spaced;
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                var y = positions(file, true);
                require(Math.abs(y.get("A") - y.get("T") - (auto ? 20 : 26)) < .1f
                        && Math.abs(y.get("B") - y.get("A") - 18) < .1f, "浮表后的自动或手工段距有误 " + y);
            }
        }
        String edge = floating.replace("w:tblpY=\"61\"", "w:tblpY=\"240\"").formatted(row.formatted(para("T")))
                + "<w:p><w:pPr><w:spacing w:after=\"60\"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>" + para("B");
        for (int mode : new int[]{14, 15}) {
            String settings = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:compatSetting w:name=\"compatibilityMode\""
                    + " w:uri=\"http://schemas.microsoft.com/office/word\" w:val=\"" + mode + "\"/></w:compat></w:settings>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(edge, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)))))) {
                var y = positions(file, true);
                require(Math.abs(y.get("A") - y.get("T") - (mode == 14 ? 20 : -12)) < .1f,
                        "通栏浮表上沿的末行避让未按兼容模式处理段后距 " + mode + " " + y);
            }
            // 旧版要给首行留出完整行高和段后距。新版只要字面放得下即可，不能把下留白计回组合高度。
            String below = """
                    <w:p><w:pPr><w:spacing w:line="285" w:lineRule="auto" w:after="120"/></w:pPr>
                      <w:r><w:rPr><w:sz w:val="20"/></w:rPr><w:t>Z</w:t></w:r></w:p>
                    """;
            for (int room : new int[]{120, 276, 390, 480}) {
                String top = floating.replace("tblpY=\"61\"", "tblpY=\"1\"")
                        .formatted(exact.replace("400", Integer.toString(1920 - room)).formatted(para("T")));
                var sample = docs.input(top + below, "", rel("conf", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8)));
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    boolean split = room == 120 || mode == 14 && room < 480;
                    require(file.getNumberOfPages() == (split ? 2 : 1) && text(file, 1).equals(split ? "T" : "TZ")
                            && (!split || text(file, 2).equals("Z")), "通栏浮表后首行分页错误 " + mode + "/" + room);
                }
            }
        }
        String nearBottom = floating.replace("vertAnchor=\"text\"", "vertAnchor=\"margin\"")
                .replace("tblpY=\"61\"", "tblpY=\"1\"").formatted(exact.replace("400", "1820").formatted(para("T")));
        try (var file = docs.pdf(DocxDocument.open(docs.input(nearBottom + para("Z"), "", "", Map.of())))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("T") && text(file, 2).equals("Z"),
                    "整条版心不能容纳浮表和首行时应在表后换页");
        }
        String fits = floating.formatted(row.formatted(para("A")) + row.formatted(para("B")));
        var ending = docs.input(firstPage + fits + "<w:p/>", "", "", Map.of());
        try (var file = docs.pdf(DocxDocument.open(ending))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("PPPPAB") && text(file, 2).isEmpty(),
                    "通栏浮表放得下时不能被文末空段带到下一页");
        }
        String full = floating.formatted(row.formatted(para("A")) + row.formatted(para("B")) + row.formatted(para("C")));
        for (boolean keep : new boolean[]{true, false}) {
            String setting = "<w:settings xmlns:w=\"" + W + "\"><w:compat>"
                    + (keep ? "<w:doNotBreakWrappedTables/>" : "") + "</w:compat></w:settings>";
            var sample = docs.input(firstPage + full, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", setting.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).equals(keep ? "PPPP" : "PPPPAB")
                        && text(file, 2).equals(keep ? "ABC" : "C"), "正文锚定的通栏浮表未按设置跨页");
                var y = positions(file, true);
                if (!keep) require(Math.abs(y.get("A") - y.get("P") - 15) < .15,
                        "跨页浮表在第一页丢失了文字锚点偏移");
            }
        }
        // 超过版心高度的窄浮表，末页表头和后续两段共用栏顶。下一张普通表仍须排到浮表下方。
        String slim = floating.replace("4320", "1440").replace("w:tblpY=\"61\"", "w:tblpY=\"1\" w:rightFromText=\"120\"");
        String header = exact.replace("<w:trPr>", "<w:trPr><w:tblHeader/>").formatted(para("H"));
        String tall = slim.formatted(header + exact.replace("400", "1040").formatted(para("J"))
                + exact.replace("400", "1040").formatted(para("K")));
        String under = floating.replaceAll("<w:tblpPr [^>]+/>", "").formatted(row.formatted(para("U")));
        try (var file = docs.pdf(DocxDocument.open(docs.input(tall + para("L") + para("M") + under, "", "", Map.of())))) {
            var x = positions(file);
            var y = positions(file, true);
            // 末行 U 紧贴页底，表后的段落标记单独占据下一页。
            require(file.getNumberOfPages() == 3 && text(file, 3).isEmpty()
                    && text(file, 1).equals("HJ") && text(file, 2).contains("H")
                    && x.get("L") > 89 && x.get("M") > 89 && Math.abs(y.get("L") - y.get("H")) < .1f
                    && y.get("U") >= y.get("K") + 51, "窄浮表续页绕排、表头或表底避让错误 " + x + " / " + y);
        }
        String body = table + para("Wrap").repeat(4) + para("Below");
        // Word 的无兼容声明、12 和 14 三组实测均以首列文字为锚。仅给出上下边距时横向按半磅。
        for (boolean explicit : new boolean[]{false, true}) {
            String sample = explicit ? body.replace("</w:tblCellMar>",
                    "<w:left w:w=\"108\" w:type=\"dxa\"/></w:tblCellMar>") : body;
            try (var legacy = docs.pdf(DocxDocument.open(docs.input(sample, "", "", Map.of())))) {
                var x = positions(legacy);
                require(Math.abs(x.get("W") - (explicit ? 89.35f : 94.25f)) < .1
                                && Math.abs(x.get("C") - 10.05f) < .1 && Math.abs(x.get("B") - 12) < .1,
                        "缺少兼容模式时没有按首列的文字起点定位 " + x);
            }
        }
        var doc = DocxDocument.open(docs.modern(body));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0);
            require((image.getRGB(11, 56) & 0xffffff) == 0x126599
                    && (image.getRGB(11, 57) & 0xffffff) == 0xffffff, "浮动表格位置或高度错误");
            var positions = positions(file);
            require(Math.abs(positions.get("W") - 94.75f) < .1 && Math.abs(positions.get("B") - 12) < .1,
                    "浮动表格未绕排，或下方文字没有恢复正文宽度");
        }
    }
}

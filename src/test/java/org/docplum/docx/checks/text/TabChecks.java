package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.MONO_10;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;

/** 制表组、引导符、续行与绕排。 */
public record TabChecks(DocxFixtures docs) {
    public void run() throws IOException {
        tabStops();
    }

    private void wrappedTabAlignment() throws IOException {
        String line = """
                <w:p><w:pPr><w:jc w:val="%s"/><w:tabs><w:tab w:val="%s" w:pos="%d"/></w:tabs></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Courier New" w:hAnsi="Courier New"/><w:sz w:val="20"/></w:rPr>
                    <w:tab/><w:t xml:space="preserve">%sARE 1234 X ZYYYYYYYY</w:t></w:r></w:p>
                """;
        for (String stop : List.of("center", "decimal", "right")) {
            for (String align : List.of("left", "both")) {
                var body = line.formatted(align, stop, 3300, " ".repeat(16));
                var parts = Map.of("word/settings.xml", MODERN);
                var page = PAGE.replace("4800", "4080");
                try (var doc = docs.pdf(DocxDocument.open(docs.input(body, "", rel("s1", "settings", "settings.xml"), parts, page, STYLES)))) {
                    var x = positions(doc);
                    float expected = align.equals("both") ? 108 : stop.equals("center") ? 132 : stop.equals("right") ? 117 : 129;
                    require(Math.abs(x.get("A") - expected) < .1f && Math.abs(x.get("Z") - 12) < .1f,
                            "制表位按折行后留在本行的内容重算，保留两端对齐 " + stop + " " + align + x);
                }
            }
        }
    }

    // PAGE 解析前后均为一个等宽数字。折行后 X 仍在本站，Z 是下一行的第一个字。
    private void wrappedTabWithField() throws IOException {
        String line = """
                <w:p><w:pPr><w:jc w:val="%s"/><w:tabs><w:tab w:val="%s" w:pos="3300"/></w:tabs></w:pPr>
                  <w:r><w:tab/><w:t xml:space="preserve">%sARE </w:t></w:r>
                  <w:fldSimple w:instr="PAGE"><w:r><w:t>1</w:t></w:r></w:fldSimple>
                  <w:r><w:t>234 X ZYYYYYYYY</w:t></w:r></w:p>
                """;
        for (String stop : List.of("center", "decimal", "right")) {
            for (String align : List.of("left", "both")) {
                String field = line.formatted(align, stop, " ".repeat(16));
                String plain = field.replace("<w:fldSimple w:instr=\"PAGE\">", "").replace("</w:fldSimple>", "");
                var expected = tabPositions(plain);
                var actual = tabPositions(field);
                for (String mark : List.of("A", "1", "X", "Z"))
                    require(Math.abs(expected.get(mark) - actual.get(mark)) < .1f,
                            "解析页码不得改变折行时选定的站距 " + stop + " " + align + " " + mark
                                    + " " + expected.get(mark) + " / " + actual.get(mark));
            }
        }
    }

    // 小数站在右边界。B 后的空格虽不绘制，完整站组仍计入它的 6 磅进宽。
    private void completedTabTail() throws IOException {
        String line = """
                <w:p><w:pPr><w:tabs><w:tab w:val="decimal" w:pos="%d"/></w:tabs></w:pPr>
                  %s<w:r><w:tab/><w:t xml:space="preserve">B </w:t></w:r>%s</w:p>
                """;
        String digit = "<w:r><w:t>1</w:t></w:r>";
        String field = "<w:fldSimple w:instr=\"PAGE\">" + digit + "</w:fldSimple>";
        String bookmark = "<w:bookmarkStart w:id=\"11\" w:name=\"After\"/><w:bookmarkEnd w:id=\"11\"/>";
        String tab = "<w:r><w:tab/></w:r>";
        for (String suffix : List.of("", tab, bookmark + tab, "<w:r><w:br/></w:r>")) {
            for (int stop : List.of(3599, 3600)) {
                float expected = 12 + stop / 20f - 12;
                for (String prefix : List.of(digit, field)) {
                    float x = tabPositions(line.formatted(stop, prefix, suffix)).get("B");
                    require(Math.abs(x - expected) < .01f,
                            "完整制表组的计宽尾格在换行或域解析时丢失 " + stop + " " + suffix + " " + x);
                }
            }
        }
    }

    private Map<String, Float> tabPositions(String body) throws IOException {
        var input = docs.input(body, "", rel("s1", "settings", "settings.xml"),
                Map.of("word/settings.xml", MODERN), PAGE.replace("4800", "4080"), MONO_10);
        try (var doc = docs.pdf(DocxDocument.open(input))) {
            return positions(doc);
        }
    }

    private void continuedTabAtEdge() throws IOException {
        // 两组页边距的正文净宽都为 9072 缇。Word 实测页眉在第一组少一缇，
        // 仅当右制表位后还有制表项时，才把整组移到下一行的第一个站点。
        String run = """
                <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="1240"/>
                  <w:tab w:val="center" w:pos="4536"/><w:tab w:val="right" w:pos="%d"/>
                </w:tabs></w:pPr><w:r><w:rPr><w:rFonts w:ascii="Courier New"/><w:sz w:val="20"/></w:rPr>
                  <w:t>MMMMMMMMMMMM</w:t><w:tab/><w:tab/><w:t>%s</w:t>%s</w:r></w:p>
                """;
        String page = """
                <w:headerReference w:type="default" r:id="h"/><w:pgSz w:w="11906" w:h="4800"/>
                <w:pgMar w:top="1920" w:bottom="240" w:left="%d" w:right="%d" w:header="240" w:footer="0"/>
                """;
        String links = rel("h", "header", "header.xml") + rel("c", "settings", "settings.xml");
        for (int left : new int[]{1416, 1418}) {
            String content = run.formatted(9072, "H", "<w:tab/>") + run.formatted(9071, "I", "<w:tab/>")
                    + run.formatted(9072, "J", "");
            String header = "<w:hdr xmlns:w=\"" + W + "\">" + content + "</w:hdr>";
            String body = run.formatted(9072, "X", "<w:tab/>") + run.formatted(9073, "Y", "<w:tab/>");
            var parts = Map.of("word/header.xml", header.getBytes(UTF_8), "word/settings.xml", MODERN);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", links, parts, page.formatted(left, 2834 - left), STYLES)))) {
                var x = positions(file);
                float first = left / 20f + 62;
                require((left == 1416 ? Math.abs(x.get("H") - first) < .1 : x.get("H") > 500)
                                && x.get("I") > 500 && x.get("J") > 500 && x.get("X") > 500
                                && Math.abs(x.get("Y") - first) < .1,
                        "页眉和正文越界的中间制表项应分别换行 " + left + " " + x);
            }
        }
    }

    // 216 pt 净宽。后面还有一站时，Word 看站点和对齐点右侧是否有字，不按整组的原始右端回退。
    private void tabGroupBoundary() throws IOException {
        String row = """
                <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="440"/>
                  <w:tab w:val="%s" w:pos="%d"/></w:tabs></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Courier New"/><w:sz w:val="20"/></w:rPr>
                  <w:t>%saaa</w:t><w:tab/><w:t>%s</w:t>%s</w:r></w:p>
                """;
        String body = row.formatted("center", 4319, "A", "Babcdef", "<w:tab/>")
                + row.formatted("center", 4319, "C", "Dabcdef", "<w:tab/><w:t>k</w:t>")
                + row.formatted("center", 4320, "E", "F", "<w:tab/>")
                + row.formatted("right", 4320, "G", "H", "<w:tab/>")
                + row.formatted("decimal", 4320, "I", "J.5", "<w:tab/>")
                + row.formatted("decimal", 4320, "K", "L", "<w:tab/>")
                + row.formatted("center", 4320, "M", "N", "<w:br/><w:tab/>");
        var doc = DocxDocument.open(docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                Map.of("word/settings.xml", MODERN), PAGE.replace("2400", "7200"), STYLES));
        try (var file = docs.pdf(doc)) {
            var y = positions(file, true);
            for (String pair : List.of("AB", "CD", "GH", "KL", "MN"))
                require(Math.abs(y.get(pair.substring(0, 1)) - y.get(pair.substring(1))) < .1,
                        "贴边后仍能排入本行的制表组发生回退 " + pair + y);
            require(y.get("F") > y.get("E") + 10 && y.get("J") > y.get("I") + 10 && y.get("k") > y.get("D"),
                    "占用右侧空间的下一制表项没有单独重找站点 " + y);
        }
    }

    private void intrinsicTabWidths() throws IOException {
        String table = """
                <w:tbl><w:tblPr><w:tblW w:w="0" w:type="auto"/><w:tblLayout w:type="autofit"/>
                  <w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="1000"/><w:gridCol w:w="920"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:w="0" w:type="auto"/></w:tcPr>
                  <w:p><w:pPr>%s</w:pPr><w:r>%s<w:t>M</w:t></w:r></w:p></w:tc>
                  <w:tc><w:tcPr><w:tcW w:w="0" w:type="auto"/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """;
        String stops = """
                <w:tabs><w:tab w:val="left" w:pos="720"/><w:tab w:val="center" w:pos="1440"/></w:tabs>
                """;
        String body = table.formatted("", "<w:tab/><w:tab/>", para("Q00 AABB CCCC Z")) + para(".")
                + table.formatted(stops, "<w:tab/><w:tab/>", para("R00 AABB CCCC Z")) + para(".")
                + table.formatted("", "<w:t>ABC</w:t><w:tab/>", para("S00 AABB CCCC Z"));
        String styles = STYLES.replace("Calibri", "Courier New").replace("val=\"18\"", "val=\"20\"");
        var original = docs.input(body, "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                PAGE.replace("4800", "2960").replace("2400", "5000"), styles);
        try (var file = docs.pdf(DocxDocument.open(original))) {
            var x = positions(file);
            require(Math.abs(x.get("Q") - 74.4) < .25 && Math.abs(x.get("R") - 72.48) < .25
                            && Math.abs(x.get("S") - 52.32) < .25,
                    "连续默认站、显式站和文字后的单站应按各自实际占宽分列 " + x);
        }
    }

    private void positionedTabAtEdge() throws IOException {
        String center = """
                <w:r><w:ptab w:alignment="center" w:relativeTo="margin" w:leader="none"/></w:r>
                """;
        // 版心 216 磅。超宽时绝对制表位的进宽为零，但它已占用了第一行。
        float baseline = 0;
        for (int delta : new int[]{-1, 0, 1}) {
            String art = rectangle("", 216, 18, 0)
                    .replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                    .replace("</wp:anchor>", "</wp:inline>").replace("2743200", Integer.toString(2743200 + delta * 635));
            for (String prefix : List.of("", center)) {
                String body = "<w:p>" + prefix + art + "</w:p><w:p><w:r><w:t>Z</w:t></w:r></w:p>";
                try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                    float y = positions(file, true).get("Z");
                    if (baseline == 0) baseline = y;
                    boolean wrap = delta > 0 && !prefix.isEmpty();
                    require(file.getNumberOfPages() == 1 && (wrap ? y > baseline + 8 : Math.abs(y - baseline) < .1),
                            "绝对制表位后行内图的临界换行 " + delta + " " + prefix + " " + baseline + " " + y);
                }
            }
        }
    }

    private void tabStops() throws IOException {
        positionedTabAtEdge();
        intrinsicTabWidths();
        continuedTabAtEdge();
        tabGroupBoundary();
        // 20.01、20.03 磅在 20.05 磅的显式站点前，分别舍入到前一格和当前格。
        for (int extra : new int[]{127, 381}) {
            String art = rectangle("", 20, 6, 0)
                    .replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                    .replace("</wp:anchor>", "</wp:inline>").replace("254000", Integer.toString(254000 + extra));
            String tab = """
                    <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="401"/><w:tab w:val="left" w:pos="800"/>
                    </w:tabs></w:pPr>%s<w:r><w:tab/><w:t>Z</w:t></w:r></w:p>
                    """.formatted(art);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(tab)))) {
                float x = positions(file).get("Z");
                require(Math.abs(x - (extra == 127 ? 32.05f : 52)) < .01,
                        "制表符不能跳过相邻站点或原地停留 " + extra + " " + x);
            }
        }
        if (docs.hasFont("Calibri.ttf")) {
            String fill = """
                    <w:p><w:pPr><w:tabs><w:tab w:val="left" w:leader="%s" w:pos="3865"/></w:tabs></w:pPr>
                    <w:r><w:rPr><w:rFonts w:ascii="Calibri"/><w:sz w:val="%d"/>%s</w:rPr>
                    <w:tab/><w:t>Y</w:t></w:r></w:p>
                    """;
            // 纸张左边距 12pt。全行前导符只保留落在 12 至 205.25pt 之间的完整字格。
            for (String leader : List.of("dot", "underscore", "none")) {
                boolean dot = leader.equals("dot");
                String marks = dot ? ".".repeat(68) : leader.equals("underscore") ? "_".repeat(38) : "";
                try (var file = docs.pdf(DocxDocument.open(docs.modern(fill.formatted(leader, dot ? 22 : 20, ""))))) {
                    var x = positions(file);
                    require(text(file, 1).equals(marks + "Y") && Math.abs(x.get("Y") - 205.25) < .01
                            && (marks.isEmpty() || Math.abs(x.get(marks.substring(0, 1)) - (dot ? 199.93 : 199.22)) < .03),
                            "前导符不能越过制表位，长串不能累积字宽偏差 " + leader + x);
                }
            }
            String expanded = fill.formatted("underscore", 20, "<w:spacing w:val=\"4\"/>");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(expanded)))) {
                require(text(file, 1).equals("_".repeat(36) + "Y") && Math.abs(positions(file).get("_") - 196.86) < .03,
                        "下划线的字距应参与整格定位和绘制");
            }
        }
        wrappedTabAlignment();
        wrappedTabWithField();
        completedTabTail();
        String options = """
                <w:p><w:pPr><w:jc w:val="both"/><w:tabs><w:tab w:val="left" w:pos="1440"/>
                <w:tab w:val="%s" w:pos="3000"/></w:tabs></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="Courier New"/><w:sz w:val="20"/></w:rPr>
                <w:t>A B</w:t><w:tab/><w:t>C D</w:t><w:tab/><w:t>E F</w:t><w:br/><w:t>End</w:t></w:r></w:p>
                """;
        for (String stop : List.of("left", "center", "right")) {
            try (var file = docs.pdf(DocxDocument.open(docs.modern(options.formatted(stop))))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - 12) < .1 && Math.abs(x.get("C") - 84) < .1
                                && Math.abs(x.get("D") - 96) < .1, "对齐不能推移前面的选项 " + stop + x);
                float expected = stop.equals("left") ? 222 : stop.equals("center") ? 165 : 156;
                require(Math.abs(x.get("F") - expected) < .1, "只有末尾左制表位后允许拉伸 " + stop + x);
            }
        }
        String quote = """
                <w:p><w:pPr><w:ind w:right="1920"/></w:pPr><w:r><w:rPr>
                  <w:rFonts w:ascii="Courier New" w:hAnsi="Courier New"/><w:sz w:val="20"/>
                  <w:lang w:val="de-DE"/></w:rPr><w:t>AAAA BBBBBBBBBB ...“), Ende</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(quote)))) {
            var y = positions(file, true);
            require(y.get(".").equals(y.get("“")) && y.get(".") > y.get("B"),
                    "西文收引号应与前面的省略号一起折行 " + y);
        }
        String atEdge = """
                <w:p><w:pPr><w:tabs><w:tab w:val="center" w:pos="3840"/><w:tab w:val="right" w:pos="4320"/>
                </w:tabs><w:jc w:val="center"/></w:pPr>
                <w:r><w:tab/><w:tab/><w:t>ABC WWW</w:t></w:r></w:p>
                """;
        for (int mode : new int[]{14, 15}) {
            String settings = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:compatSetting "
                    + "w:name=\"compatibilityMode\" w:val=\"" + mode + "\"/></w:compat></w:settings>";
            var doc = DocxDocument.open(docs.input(atEdge, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8))));
            try (var file = docs.pdf(doc)) {
                var y = positions(file, true);
                float left = positions(file).get("A");
                require(mode == 14 ? Math.abs(y.get("A") - y.get("W")) < .1 && Math.abs(left - 204) < .1
                                : y.get("W") > y.get("A") + 10 && left > 209,
                        "栏边右制表位应按兼容模式换行，断行后仅对齐本行内容 " + mode + " " + left + " " + y);
            }
            // 第一站已到 208 磅。第二站按默认间隔到 216 磅，差一缇放不下时只移第二个 Tab。
            String pair = """
                    <w:p><w:pPr><w:tabs><w:tab w:val="left" w:leader="dot" w:pos="4160"/></w:tabs>
                      <w:jc w:val="both"/></w:pPr>
                      <w:r><w:rPr><w:rFonts w:ascii="Courier New"/><w:sz w:val="20"/></w:rPr>
                        <w:t>X Z</w:t><w:tab/><w:tab/></w:r></w:p>
                    """;
            for (int edge : new int[]{4799, 4800, 4801}) {
                var source = docs.input(pair + para("Y"), "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8)),
                        PAGE.replace("4800", Integer.toString(edge)), STYLES);
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("Y") - y.get("X") - (edge < 4800 ? 24 : 12)) < .1,
                            "连续制表符回退了已容纳的显式前导站 " + mode + " " + edge + " " + y);
                    var x = positions(file);
                    require(Math.abs(x.get("Z") - x.get("X") - 12) < .1,
                            "两端对齐拉伸了制表位前的文字 " + mode + " " + edge + " " + x);
                }
            }
            // 三个制表符。第二站在栏边时，旧版允许继续到下一默认站。提前一磅则两版都须折回。
            for (int stop : new int[]{4300, 4320}) {
                String tabs = atEdge.replace("3840", "2160").replace("4320", Integer.toString(stop))
                        .replace("<w:t>ABC WWW</w:t>", "<w:tab/><w:t>Z</w:t>");
                var paragraph = DocxDocument.open(docs.input(para("A") + tabs + para("B"), "",
                        rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", settings.getBytes(UTF_8))));
                try (var file = docs.pdf(paragraph)) {
                    var y = positions(file, true);
                    boolean sameLine = mode == 14 && stop == 4320;
                    require(Math.abs(y.get("B") - y.get("A") - (sameLine ? 24 : 36)) < .1
                                    && (positions(file).get("Z") > 228) == sameLine,
                            "栏边连续制表符误增空行或回退到错误的站点 " + mode + " " + stop + " " + y);
                }
            }
        }
        // 栏宽 216 pt，超出 0.1 pt 的右对齐站点仍可作末项，相邻制表符需逐行重算。
        String leaders = """
                <w:p><w:pPr><w:tabs><w:tab w:val="right" w:leader="dot" w:pos="4322"/></w:tabs></w:pPr>
                  <w:r><w:tab/><w:tab/><w:tab/><w:tab/></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(para("A") + leaders + para("B"))))) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 60) < .1 && y.containsKey("."),
                    "越栏的连续制表符应保留四行引线 " + y);
        }

        String body = """
                <w:p><w:pPr><w:tabs>
                  <w:tab w:val="left" w:pos="600"/><w:tab w:val="left" w:pos="1680"/>
                </w:tabs><w:ind w:left="960" w:hanging="840"/></w:pPr>
                  <w:r><w:tab/><w:t>X</w:t><w:tab/><w:t>Y</w:t><w:tab/><w:t>Z</w:t></w:r></w:p>
                <w:p><w:pPr><w:tabs><w:tab w:val="bar" w:pos="600"/>
                  <w:tab w:val="decimal" w:pos="2160" w:leader="dot"/>
                </w:tabs></w:pPr><w:r><w:t>A</w:t><w:tab/><w:t>1,234%</w:t></w:r></w:p>
                """;
        for (int mode : new int[]{14, 15}) {
            String settings = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:noTabHangInd/>"
                    + "<w:compatSetting w:name=\"compatibilityMode\" w:val=\"" + mode + "\"/></w:compat></w:settings>";
            var doc = DocxDocument.open(docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8))));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                require(Math.abs(x.get("X") - 42) < .05 && Math.abs(x.get("Y") - (mode == 14 ? 96 : 60)) < .05
                        && Math.abs(x.get("Z") - (mode == 14 ? 120 : 96)) < .05, "未按兼容模式处理悬挂缩进");
                require(Math.abs(x.get("%") - 120) < .05 && x.containsKey("."), "竖线制表位、数字对齐或前导符错误");
            }
        }
        // 右缩进内仍有足够的栏宽。站点越过默认一格时必须保留显式位置。
        var inset = DocxDocument.open(docs.modern("""
                <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="1440"/></w:tabs></w:pPr>
                  <w:r><w:t>ACS</w:t><w:tab/><w:t>Example</w:t></w:r></w:p>
                <w:p><w:pPr><w:tabs><w:tab w:val="right" w:leader="dot" w:pos="4880"/></w:tabs>
                  <w:ind w:right="2400"/></w:pPr><w:r><w:t>Title</w:t><w:tab/><w:t>99</w:t></w:r></w:p>
                <w:p><w:pPr><w:tabs><w:tab w:val="right" w:leader="dot" w:pos="4200"/></w:tabs>
                  <w:ind w:right="2400"/></w:pPr><w:r><w:t>Title</w:t><w:tab/><w:t>77</w:t></w:r></w:p>
                """));
        try (var file = docs.pdf(inset)) {
            var x = positions(file);
            require(Math.abs(x.get("E") - 84) < .05 && x.get("9") > 99 && x.get("9") < 108
                    && Math.abs(x.get("7") - x.get("9") - 114) < .05,
                    "跨格左制表位或超过右缩进的目录页码未按版心定位 " + x);
        }
        for (String align : List.of("right", "center")) {
            String row = """
                    <w:p><w:pPr><w:tabs><w:tab w:val="%s" w:pos="2400"/></w:tabs></w:pPr>
                    <w:r><w:tab/><w:t xml:space="preserve">End%s</w:t></w:r></w:p>
                    """;
            float start = 0;
            for (String suffix : List.of("", "   ", "　", "\u00a0")) {
                var doc = DocxDocument.open(docs.modern(row.formatted(align, suffix)));
                boolean nbsp = suffix.equals("\u00a0");
                try (var file = docs.pdf(doc)) {
                    float x = positions(file).get("E");
                    if (suffix.isEmpty()) start = x;
                    require(nbsp ? x < start - .5 : Math.abs(x - start) < .05,
                            "普通及全角尾空格不计入末制表位的对齐宽度，不换行空格仍占宽 " + align + x);
                }
            }
        }
        String settings = "<w:settings xmlns:w=\"" + W + "\"><w:defaultTabStop w:val=\"454\"/></w:settings>";
        String tabDefaults = """
                <w:p><w:r><w:tab/><w:tab/><w:t>A</w:t></w:r></w:p>
                <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="1800"/></w:tabs></w:pPr>
                  <w:r><w:tab/><w:tab/><w:t>B</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:left="720" w:hanging="360"/></w:pPr>
                  <w:r><w:tab/><w:t>C</w:t></w:r></w:p>
                """;
        for (int spacing : new int[]{0, 1, 720}) {
            var tabsDoc = DocxDocument.open(docs.input(tabDefaults, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.replace("454", Integer.toString(spacing)).getBytes(UTF_8))));
            try (var file = docs.pdf(tabsDoc)) {
                var x = positions(file);
                require(Math.abs(x.get("A") - (12 + spacing / 10f)) < .01
                        && Math.abs(x.get("B") - (spacing == 720 ? 120 : 102 + spacing / 20f)) < .01
                        && Math.abs(x.get("C") - 48) < .01, "默认间距仅控制隐式站点 " + spacing + " " + x);
            }
        }
        String chain = """
                <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="1701"/></w:tabs><w:ind w:left="1418"/></w:pPr>
                  <w:r><w:t>X</w:t>%s<w:t>Z</w:t></w:r></w:p>
                """.formatted("<w:tab/>".repeat(7));
        var chained = docs.input(chain, "", rel("cfg", "settings", "settings.xml"),
                Map.of("word/settings.xml", settings.replace("454", "708").getBytes(UTF_8)), PAGE.replace("4800", "9000"), STYLES);
        try (var file = docs.pdf(DocxDocument.open(chained))) {
            var x = positions(file);
            require(Math.abs(x.get("Z") - 295.2) < .01, "带缩进的连续制表符不能因浮点误差丢站 " + x);
        }
        var absolute = DocxDocument.open(docs.modern("""
                <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="600"/></w:tabs></w:pPr>
                  <w:r><w:t>A</w:t><w:ptab w:alignment="center" w:relativeTo="margin" w:leader="none"/><w:t>C</w:t>
                  <w:ptab w:alignment="right" w:relativeTo="margin" w:leader="hyphen"/><w:t>R</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:left="800" w:right="400"/></w:pPr>
                  <w:r><w:ptab w:alignment="center" w:relativeTo="indent" w:leader="none"/><w:t>D</w:t>
                  <w:ptab w:alignment="right" w:relativeTo="indent" w:leader="none"/><w:t>S</w:t></w:r></w:p>
                """));
        try (var file = docs.pdf(absolute)) {
            var x = positions(file);
            require(x.get("C") > 113 && x.get("C") < 120 && x.get("R") > 216 && x.get("R") < 228
                    && x.get("D") > 133 && x.get("D") < 140 && x.get("S") > 196 && x.get("S") < 208,
                    "绝对制表位未按版心与缩进定位 " + x);
        }
        String indents = """
                <w:p><w:pPr><w:ind w:left="60" w:leftChars="-50" w:hanging="180" w:hangingChars="50"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="24"/></w:rPr><w:t>A</w:t><w:br/><w:t>B</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:left="120" w:leftChars="0" w:hanging="60" w:hangingChars="0"/></w:pPr>
                  <w:r><w:t>C</w:t><w:br/><w:t>D</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="Indented"/><w:ind w:firstLineChars="0"/></w:pPr>
                  <w:r><w:t>E</w:t><w:br/><w:t>F</w:t></w:r></w:p>
                """;
        var doc = DocxDocument.open(docs.input(indents, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var x = positions(file);
            require(Math.abs(x.get("A") - 7.5f) < .05 && Math.abs(x.get("B") - 13.5f) < .05
                    && Math.abs(x.get("C") - 15) < .05 && Math.abs(x.get("D") - 18) < .05
                    && Math.abs(x.get("E") - 12) < .05 && Math.abs(x.get("F") - 22) < .05,
                    "首行和续行缩进错误，须分别继承字符值和磅值");
        }
    }
}

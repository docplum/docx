package org.docplum.docx.checks.fields;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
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

/** 章节页码、自动编号、页眉页脚域宽与接纳页。 */
public record PageFieldChecks(DocxFixtures docs) {
    public void run() throws IOException {
        mixedLabels();
        chapterPages();
        automaticNumbers();
        footerTabWidth();
        headerFieldWidth();
        acceptedPageFields();
    }

    private void mixedLabels() throws IOException {
        String settings = rel("cfg", "settings", "settings.xml");
        String fonts = MONO_10.replace("<w:rFonts", "<w:rFonts w:eastAsia=\"SimSun\"");
        String row = """
                <w:p><w:pPr><w:autoSpaceDE/><w:autoSpaceDN w:val="0"/><w:ind w:right="%d"/></w:pPr>%s</w:p>
                """;
        String chinese = "<w:r><w:t>中</w:t></w:r>";
        String field = "<w:fldSimple w:instr=\" PAGE \"><w:r><w:t>%s</w:t></w:r></w:fldSimple>";
        // 同宽的缓存与实值可能是数字和字母。序数的首尾还分别受 DN、DE 控制。
        record Example(String format, String cached, String label, List<Integer> widths) {}
        for (var sample : List.of(new Example("upperLetter", "1", "A", List.of(321, 370, 371, 381)),
                new Example("decimal", "A", "1", List.of(321, 381)),
                new Example("ordinal", "111", "1st", List.of(561, 621)))) {
            String format = "<w:pgNumType w:fmt=\"" + sample.format() + "\"/>";
            String label = sample.label();
            for (boolean before : List.of(true, false)) for (int room : sample.widths()) {
                Map<String, Float> x = null, y = null;
                for (String value : List.of("<w:r><w:t>" + label + "</w:t></w:r>", field.formatted(sample.cached()))) {
                    var source = docs.input(row.formatted(4320 - room, before ? value + chinese : chinese + value),
                            format, settings, Map.of("word/settings.xml", MODERN), PAGE, fonts);
                    try (var file = docs.pdf(DocxDocument.open(source))) {
                        var actualX = positions(file, false);
                        var actualY = positions(file, true);
                        require(text(file, 1).equals(before ? label + "中" : "中" + label)
                                        && (x == null || x.equals(actualX) && y.equals(actualY)),
                                "中西文混排页码 " + room + "/" + label + "/" + before
                                        + " " + x + y + " 与 " + actualX + actualY);
                        x = actualX;
                        y = actualY;
                    }
                }
            }
        }
        // 页码独占自动行时，下一行基线取决于页码的实际字面。
        String auto = fonts.replace("lineRule=\"exact\"", "lineRule=\"auto\"");
        String count = "<w:pgNumType w:fmt=\"chineseCounting\"/>";
        Map<String, Float> original = null;
        for (String value : List.of("<w:r><w:t>一</w:t></w:r>", field.formatted("一"), field.formatted("1"))) {
            var source = docs.input("<w:p>" + value + "</w:p>" + para("Z"), count, settings,
                    Map.of("word/settings.xml", MODERN), PAGE, auto);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                require(text(file, 1).equals("一Z") && (original == null || original.equals(y)),
                        "中文页码的实测行高与手写不一致 " + original + " 与 " + y);
                original = y;
            }
        }
    }

    private void footerTabWidth() throws IOException {
        String ref = "<w:footerReference w:type=\"default\" r:id=\"f\"/>";
        String rels = rel("f", "footer", "footer.xml") + rel("conf", "settings", "settings.xml");
        String field = "<w:fldSimple w:instr=\" PAGE \"><w:r><w:t>1</w:t></w:r></w:fldSimple>";
        String foot = """
                <w:ftr xmlns:w="%s"><w:p><w:pPr><w:tabs>
                  <w:tab w:val="center" w:pos="2160"/><w:tab w:val="left" w:pos="4208"/>
                  <w:tab w:val="right" w:pos="4320"/></w:tabs></w:pPr>
                  <w:r><w:t>MMMMMMMMMMMMMMMMMM</w:t><w:tab/><w:tab/></w:r>%s</w:p></w:ftr>
                """;
        String next = "<w:p><w:pPr><w:pageBreakBefore/></w:pPr><w:r><w:t>Z</w:t></w:r></w:p>";
        for (String kind : List.of("PAGE", "NUMPAGES", "locked", "one", "literal")) {
            String item = switch (kind) {
                case "locked" -> field.replace("w:instr", "w:fldLock=\"1\" w:instr");
                case "NUMPAGES" -> field.replace("PAGE", kind);
                case "literal" -> "<w:r><w:t>11</w:t></w:r>";
                default -> field;
            };
            var parts = Map.of("word/settings.xml", MODERN, "word/footer.xml", foot.formatted(W, item).getBytes(UTF_8));
            int pages = kind.equals("NUMPAGES") ? 11 : kind.equals("one") ? 1 : 3;
            String start = kind.equals("one") ? "" : "<w:pgNumType w:start=\"9\"/>";
            var document = DocxDocument.open(docs.input(para("A") + next.repeat(pages - 1), ref + start, rels, parts));
            try (var file = docs.pdf(document)) {
                var y = positions(file, true);
                boolean wide = !(kind.equals("one") || kind.equals("locked"));
                String digit = kind.equals("PAGE") ? "9" : "1";
                require(file.getNumberOfPages() == pages && Math.abs(y.get(digit) - y.get("M") - (wide ? 12 : 0)) < .1,
                        "连续制表符后页码的实宽未反映到重复页脚 " + kind + y);
            }
        }
    }

    private void headerFieldWidth() throws IOException {
        // 净宽 56 磅，10 磅等宽字能容下九个字符。同一页眉的段末页码按最宽标签移行。
        String header = """
                <w:hdr xmlns:w="%s"><w:tbl>
                  <w:tblPr><w:tblW w:w="1120" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                    <w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar>
                  </w:tblPr><w:tblGrid><w:gridCol w:w="1120"/></w:tblGrid>
                  <w:tr><w:tc><w:p><w:pPr><w:jc w:val="center"/></w:pPr>
                    <w:r><w:t xml:space="preserve">H      P</w:t></w:r>
                    <w:fldSimple w:instr=" %s " w:fldLock="%d"><w:r><w:t>%s</w:t></w:r></w:fldSimple>
                  </w:p></w:tc></w:tr></w:tbl></w:hdr>
                """;
        String styles = STYLES.replace("Calibri", "Courier New").replace("val=\"18\"", "val=\"20\"");
        String next = "<w:p><w:pPr><w:pageBreakBefore/></w:pPr><w:r><w:t>Z</w:t></w:r></w:p>";
        String ref = "<w:headerReference w:type=\"default\" r:id=\"h\"/><w:pgNumType w:start=\"9\"/>";
        String links = rel("h", "header", "header.xml") + rel("cfg", "settings", "settings.xml");
        record Case(String kind, int locked, String cached, int count, String first, String second) {}
        for (var test : List.of(new Case("PAGE", 0, "13", 2, "9", "10"),
                new Case("NUMPAGES", 0, "13", 2, "2", "2"),
                new Case("NUMPAGES", 0, "1", 10, "10", "10"),
                new Case("PAGE", 1, "13", 2, "13", "13"))) {
            var parts = Map.of("word/header.xml", header.formatted(W, test.kind(), test.locked(), test.cached()).getBytes(UTF_8),
                    "word/settings.xml", MODERN);
            var source = docs.input(para("A") + next.repeat(test.count() - 1), ref, links, parts, PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                require(file.getNumberOfPages() == test.count(), "页眉表格意外改变页数 " + test);
                for (int i = 1; i <= 2; i++) {
                    String value = i == 1 ? test.first() : test.second();
                    var y = positions(file, true, i);
                    boolean wrap = test.kind().equals("PAGE") || value.length() > 1;
                    require(text(file, i).contains("HP" + value)
                                    && Math.abs(y.get(value.substring(0, 1)) - y.get("H") - (wrap ? 12 : 0)) < .1,
                            "页眉表格按当页域值折行 " + test + "/" + i + y + text(file, i));
                }
            }
        }
        // 连字符可以另起一行，闭括号必须随页码移行。两种情况下的页码和缓存完全相同。
        for (String mark : List.of("-", ")", ":", "/")) {
            String h = header.formatted(W, "PAGE", 0, "13").replace("H      P", "H     P")
                    .replace("</w:p>", "<w:r><w:t>" + mark + "</w:t></w:r></w:p>");
            var extra = Map.of("word/header.xml", h.getBytes(UTF_8), "word/settings.xml", MODERN);
            try (var file = docs.pdf(DocxDocument.open(docs.input(para("A") + next, ref, links, extra, PAGE, styles)))) {
                boolean close = "):".contains(mark);
                for (int i = 1; i <= 2; i++) {
                    var y = positions(file, true, i);
                    require(Math.abs(y.get(i == 1 ? "9" : "1") - y.get("P") - (close ? 12 : 0)) < .1
                                    && Math.abs(y.get(mark) - y.get("P") - (close || i == 2 ? 12 : 0)) < .1,
                            "西文标点与页码的断行位置不对 " + mark + "/" + i + y);
                }
            }
        }
        // 页码本身放得下，只有后面的总页数在第十页移行。不能为前九页预留缓存中的两位。
        String pair = header.formatted(W, "PAGE", 0, "13").replace("H      P", "H P")
                .replace("</w:p>", """
                        <w:r><w:t xml:space="preserve"> de </w:t></w:r>
                        <w:fldSimple w:instr=" NUMPAGES "><w:r><w:t>2</w:t></w:r></w:fldSimple></w:p>
                        """);
        var parts = Map.of("word/header.xml", pair.getBytes(UTF_8), "word/settings.xml", MODERN);
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("A") + next, ref, links, parts, PAGE, styles)))) {
            for (int i = 1; i <= 2; i++) {
                var y = positions(file, true, i);
                require(text(file, i).contains(i == 1 ? "HP9de2" : "HP10de2")
                        && Math.abs(y.get("2") - y.get("H") - (i == 1 ? 0 : 12)) < .1,
                        "页码后面的总页数应按当页余宽折行 " + i + " " + y);
            }
        }
    }

    private void acceptedPageFields() throws IOException {
        String styles = STYLES.replace("Calibri", "Courier New").replace("val=\"18\"", "val=\"20\"")
                .replace("</w:styles>", """
                        <w:style w:type="paragraph" w:styleId="H"><w:name w:val="heading 1"/></w:style>
                        </w:styles>
                        """);
        // 简单域刷新从段落文字样式取字宽，不套用段落标记。MERGEFORMAT 保留已有结果格式。
        String simple = """
                <w:p><w:pPr><w:rPr><w:sz w:val="34"/></w:rPr></w:pPr><w:fldSimple w:instr=" %s ">
                <w:r><w:rPr><w:sz w:val="48"/></w:rPr><w:t>7</w:t></w:r></w:fldSimple>
                <w:r><w:t>Q</w:t></w:r></w:p>
                """;
        for (var op : List.of("PAGE", "NUMPAGES", "PAGE \\* MERGEFORMAT")) {
            var doc = DocxDocument.open(docs.input(simple.formatted(op), "", "", Map.of(), PAGE, styles));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                float advance = x.get("Q") - x.get("1");
                require(Math.abs(advance - (op.contains("MERGEFORMAT") ? 14.4f : 6)) < .2f,
                        "简单页码域刷新字宽 " + op + x);
            }
        }
        String page = PAGE.replace("4800", "1600"); // 净宽 56 磅，一行可放九个等宽字。
        String line = """
                <w:p><w:r><w:t xml:space="preserve">ABC DEF </w:t></w:r>
                <w:fldSimple w:instr="%s"><w:r><w:t>%s</w:t></w:r></w:fldSimple></w:p>
                """;
        String reset = "<w:pgNumType w:start=\"%d\"/>";
        // 两处结构相同且缓存相同的域必须分开量。总页数、跨节书签及纯文字段落要能一起回排。
        String end = "<w:p><w:pPr><w:sectPr>" + page + reset.formatted(9)
                + "</w:sectPr></w:pPr><w:r><w:t>Z</w:t></w:r></w:p>";
        for (var kind : List.of("PAGE", "NUMPAGES", "PAGEREF Fresh")) {
            String row = line.formatted(kind, "11111");
            String second = kind.equals("NUMPAGES") ? "2" : "1234";
            String first = kind.equals("PAGE") ? "9" : second;
            String bookmark = "<w:p><w:bookmarkStart w:id=\"1\" w:name=\"Fresh\"/><w:r><w:t>Y</w:t></w:r>"
                    + "<w:bookmarkEnd w:id=\"1\"/></w:p>";
            var doc = DocxDocument.open(docs.input(row + para("X") + end + row + bookmark, reset.formatted(1234),
                    "", Map.of(), page, styles));
            try (var file = docs.pdf(doc)) {
                require(file.getNumberOfPages() == 2, "重编号分节页数 " + kind);
                for (int i = 1; i <= 2; i++) {
                    String label = i == 1 ? first : second;
                    var y = positions(file, true, i);
                    require(text(file, i).equals("ABCDEF" + label + (i == 1 ? "XZ" : "Y"))
                                    && Math.abs(y.get(label.substring(0, 1)) - y.get("A") - (label.length() > 1 ? 12 : 0)) < .1
                                    && Math.abs(y.get(i == 1 ? "X" : "Y") - y.get("A") - (label.length() > 1 ? 24 : 12)) < .1,
                            "真实域值应能增加或减少行数，后段只移动一次 " + kind + " " + i + " " + text(file, i) + y);
                }
            }
        }
        // 扩宽缓存也必须重新断行。页边标题域走普通字素和单词边界，不作为一个数字原子。
        String footer = """
                <w:ftr xmlns:w="%s"><w:p><w:r><w:t xml:space="preserve">L </w:t></w:r>
                <w:fldSimple w:instr="STYLEREF 1"><w:r><w:t>K</w:t></w:r></w:fldSimple>
                <w:r><w:t xml:space="preserve"> R</w:t></w:r></w:p></w:ftr>
                """.formatted(W);
        String title = "<w:p><w:pPr><w:pStyle w:val=\"H\"/>%s</w:pPr><w:r><w:t>%s</w:t></w:r></w:p>";
        String body = title.formatted("", "LOW") + para("X") +
                title.formatted("<w:pageBreakBefore/>", "Alpha Beta Gamma Work Course") + para("Y");
        var doc = DocxDocument.open(docs.input(body, "", rel("f", "footer", "footer.xml"),
                Map.of("word/footer.xml", footer.getBytes(UTF_8)),
                "<w:footerReference w:type=\"default\" r:id=\"f\"/>" + PAGE.replace("4800", "2580"), styles));
        try (var file = docs.pdf(doc)) {
            var one = positions(file, true, 1);
            var two = positions(file, true, 2);
            require(file.getNumberOfPages() == 2 && text(file, 1).endsWith("LLOWR")
                            && text(file, 2).endsWith("LAlphaBetaGammaWorkCourseR")
                            && Math.abs(one.get("R") - one.get("L")) < .1
                            && Math.abs(two.get("R") - two.get("L") - 24) < .1
                            && Math.abs(one.get("R") - two.get("R")) < .1,
                    "当前页标题应在页脚断行前生效 " + text(file, 2) + one + two);
        }
    }

    private void automaticNumbers() throws IOException {
        var body = """
                <w:p><w:pPr><w:outlineLvl w:val="0"/></w:pPr>
                  <w:r><w:fldChar w:fldCharType="begin"/><w:instrText> AUTO</w:instrText></w:r>
                  <w:r><w:instrText>NUMLGL \\* ARABIC </w:instrText><w:fldChar w:fldCharType="end"/></w:r>
                  <w:r><w:tab/><w:t>First</w:t></w:r></w:p>
                <w:p><w:pPr><w:outlineLvl w:val="1"/></w:pPr><w:fldSimple w:instr="AUTONUMLGL \\e"/>
                  <w:r><w:t>Next</w:t></w:r></w:p>
                <w:p><w:fldSimple w:instr="AUTONUMLGL \\s )"/><w:r><w:t>Body</w:t></w:r>
                  <w:fldSimple w:instr="AUTONUM"/><w:r><w:t>Same</w:t></w:r></w:p>
                <w:p><w:fldSimple w:instr="AUTONUM" w:fldLock="1"><w:r><w:t>Kept</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:fldSimple w:instr="AUTONUM"><w:r><w:t>Cache</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:fldSimple w:instr="AUTONUM \\* roman"/></w:p>
                <w:p><w:pPr><w:outlineLvl w:val="0"/></w:pPr><w:fldSimple w:instr="AUTONUMOUT"/></w:p>
                """;
        var doc = DocxDocument.open(docs.modern(body));
        try (var file = docs.pdf(doc)) {
            String actual = text(file, 1);
            require(actual.equals("1.First1.1Next1)1)1)Body1.SameKeptCacheiv.II."),
                    "旧式编号域应按段落和大纲级别计数，保留已有结果 " + actual);
        }

        var lists = DocxDocument.open(docs.modern("""
                <w:p><w:r><w:fldChar w:fldCharType="begin"/><w:instrText> LIST</w:instrText></w:r>
                  <w:r><w:instrText>NUM LegalDefault</w:instrText><w:fldChar w:fldCharType="end"/></w:r>
                  <w:fldSimple w:instr="LISTNUM LegalDefault"/><w:fldSimple w:instr="LISTNUM LegalDefault"/></w:p>
                <w:p><w:fldSimple w:instr="LISTNUM LegalDefault" w:fldLock="1"><w:r><w:t>K</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:fldSimple w:instr="QUOTE"><w:fldSimple w:instr="LISTNUM LegalDefault"/></w:fldSimple>
                  <w:fldSimple w:instr="LISTNUM LegalDefault"/><w:fldSimple w:instr="AUTONUM"/></w:p>
                <w:p><w:fldSimple w:instr="LISTNUM LegalDefault \\s 7"/></w:p>
                <w:p><w:fldSimple w:instr="LISTNUM \\l 2 \\s 3"/></w:p>
                <w:p><w:fldSimple w:instr="LISTNUM OutlineDefault"/><w:fldSimple w:instr="LISTNUM NumberDefault"/>
                  <w:fldSimple w:instr="LISTNUM \\l 10"/><w:fldSimple w:instr="LISTNUM Custom">
                  <w:r><w:t>Cached</w:t></w:r></w:fldSimple><w:fldSimple w:instr="LISTNUM"/></w:p>
                """));
        try (var file = docs.pdf(lists)) {
            String actual = text(file, 1);
            require(actual.equals("1.1.1.1.2.K3.1.7.7.3.VIII.a)Cached"),
                    "LISTNUM 应按同段层级和重设序号组合，忽略嵌套域并独立于 AUTONUM " + actual);
        }
    }

    private void chapterPages() throws IOException {
        String numbering = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0">
                <w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="第%%1章"/>
                </w:lvl></w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num></w:numbering>
                """.formatted(W);
        String footer = """
                <w:ftr xmlns:w="%s"><w:p><w:fldSimple w:instr="PAGE"><w:r><w:t>9</w:t></w:r></w:fldSimple>
                <w:r><w:t>/</w:t></w:r><w:fldSimple w:instr="NUMPAGES"><w:r><w:t>9</w:t></w:r></w:fldSimple></w:p></w:ftr>
                """.formatted(W);
        String head = """
                <w:p><w:pPr>%s<w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>
                <w:outlineLvl w:val="0"/></w:pPr><w:r><w:t>H</w:t></w:r></w:p>
                """;
        String margin = "<w:footerReference w:type=\"default\" r:id=\"f\"/>";
        String body = para("X") + head.formatted("<w:pageBreakBefore/>") + head.formatted("")
                + "<w:p><w:pPr><w:sectPr>" + margin + PAGE + "<w:pgNumType w:chapStyle=\"1\"/>"
                + "</w:sectPr></w:pPr></w:p>" + para("Y");
        String rels = rel("n", "numbering", "numbering.xml") + rel("f", "footer", "footer.xml");
        var parts = Map.of("word/numbering.xml", numbering.getBytes(UTF_8), "word/footer.xml", footer.getBytes(UTF_8));
        String end = "<w:pgNumType w:start=\"7\" w:chapStyle=\"%d\" w:chapSep=\"period\"/>";
        for (int level : List.of(1, 2)) {
            var doc = DocxDocument.open(docs.input(body, end.formatted(level), rels, parts, margin + PAGE, STYLES));
            try (var file = docs.pdf(doc)) {
                require(file.getNumberOfPages() == 3 && text(file, 1).contains("1-1/3")
                        && text(file, 2).contains("2-2/3") && text(file, 3).equals(level == 1 ? "Y2.7/3" : "Y7/3"),
                        "章节号应随最后一个同级标题跨节延续，只影响 PAGE，缺少该级标题时不显示前缀");
            }
        }
        String code = """
                <w:r><w:fldChar w:fldCharType="begin"%s/></w:r>
                <w:r><w:rPr><w:sz w:val="16"/></w:rPr><w:instrText>%s</w:instrText></w:r>
                <w:r><w:fldChar w:fldCharType="separate"/></w:r>
                <w:r><w:rPr><w:sz w:val="28"/></w:rPr><w:t>7</w:t></w:r>
                <w:r><w:fldChar w:fldCharType="end"/></w:r>
                """;
        for (String op : List.of("PAGE", "NUMPAGES", "PAGE \\* MERGEFORMAT", "PAGE \\* CHARFORMAT", "locked")) {
            boolean locked = op.equals("locked");
            String field = code.formatted(locked ? " w:fldLock=\"1\"" : "", locked ? "PAGE" : op);
            String ftr = "<w:ftr xmlns:w=\"" + W + "\"><w:p>" + field + "</w:p></w:ftr>";
            var updated = Map.of("word/footer.xml", ftr.getBytes(UTF_8));
            var doc = DocxDocument.open(docs.input(para("X"), "", rel("f", "footer", "footer.xml"), updated, margin + PAGE, STYLES));
            try (var file = docs.pdf(doc)) {
                float expected = locked || op.endsWith("MERGEFORMAT") ? 14 : 8;
                var sizes = fontSizes(file);
                require(Math.abs(sizes.getOrDefault(locked ? "7" : "1", 0f) - expected) < .01,
                        "复杂页码域未按指令、保留格式开关或锁定状态选取结果字号 " + op + sizes);
            }
        }
        headingReferences(numbering, head, rels, margin);
    }

    private void headingReferences(String numbering, String head, String rels, String margin) throws IOException {
        String styles = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:styleId="a"><w:name w:val="heading 1"/></w:style>
                <w:style w:type="paragraph" w:styleId="b"><w:name w:val="heading 2"/></w:style>
                </w:styles>
                """);
        String title = "<w:pStyle w:val=\"a\"/>";
        String field = "<w:fldSimple w:instr=\"STYLEREF %s\"><w:r><w:t>%s</w:t></w:r></w:fldSimple>";
        String first = field.formatted("&quot;标题 1&quot;", "stale");
        String footer = "<w:ftr xmlns:w=\"" + W + "\"><w:p>" + first
                + field.formatted("1 \\l", "old") + "</w:p></w:ftr>";
        String body = "<w:p>" + first + "</w:p>" + head.formatted(title).replace(">H<", ">Alpha<")
                + head.formatted(title).replace(">H<", ">Bravo<") + """
                <w:p><w:r><w:t>Fig</w:t><w:fldChar w:fldCharType="begin"/></w:r>
                <w:r><w:instrText> STYLEREF 1 \\s \\* MERGEFORMAT </w:instrText></w:r>
                <w:r><w:fldChar w:fldCharType="separate"/></w:r><w:r><w:t>1</w:t></w:r>
                <w:r><w:fldChar w:fldCharType="end"/><w:t>.1</w:t></w:r></w:p>
                """ + "<w:p><w:pPr><w:pageBreakBefore/></w:pPr>" + first
                + field.formatted("1", "locked").replace("<w:fldSimple ", "<w:fldSimple w:fldLock=\"1\" ")
                + field.formatted("2", "unmatched") + field.formatted("1 \\p", "unsupported") + "</w:p>";
        var parts = Map.of("word/numbering.xml", numbering.getBytes(UTF_8), "word/footer.xml", footer.getBytes(UTF_8));
        var doc = DocxDocument.open(docs.input(body, "", rels, parts, margin + PAGE, styles));
        try (var file = docs.pdf(doc)) {
            String p1 = text(file, 1), p2 = text(file, 2);
            require(p1.startsWith("Alpha") && p1.contains("Fig2.1") && p1.endsWith("AlphaBravo")
                    && p2.equals("BravolockedunmatchedunsupportedBravoBravo"),
                    "标题域正文按所在段更新，页脚按本页首末标题或前页末标题更新，锁定和无确定结果时保持缓存");
        }
        // 表格及锚定框内按源位置引用最近标题。即使页脚引用同一级的首末标题也不能改写正文。
        String heading = "<w:p><w:pPr>" + title + "</w:pPr><w:r><w:t>%s</w:t></w:r></w:p>";
        String cell = "<w:tbl><w:tblGrid><w:gridCol w:w=\"3740\"/></w:tblGrid>"
                + "<w:tr><w:tc>%s</w:tc></w:tr></w:tbl>";
        String pair = first + field.formatted("1 \\l", "old");
        String shape = rectangle("<wp:wrapNone/>", 88, 24, 0).replace("</wps:wsp>",
                "<wps:txbx><w:txbxContent><w:p>" + pair + "</w:p></w:txbxContent></wps:txbx>"
                        + "<wps:bodyPr/></wps:wsp>");
        for (boolean withFooter : List.of(false, true)) {
            String mixed = heading.formatted("Alpha") + cell.formatted(heading.formatted("Beta")
                    + cell.formatted("<w:p>" + pair + "</w:p>") + "<w:p/>")
                    + "<w:p>" + shape + "</w:p><w:p/><w:p/>" + heading.formatted("Gamma");
            var sample = DocxDocument.open(docs.input(mixed, "", rels, parts, (withFooter ? margin : "") + PAGE, styles));
            try (var file = docs.pdf(sample)) {
                String output = text(file, 1);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && output.split("Beta", -1).length == 6
                                && y.get("B") < 108 && (y.get("A") > 108) == withFooter && (y.get("G") > 108) == withFooter
                                && (!withFooter || output.contains("AlphaGamma")),
                        "表格、文本框和页脚的标题查找顺序 " + output + y);
            }
        }
        // 表内标题也可以是本页唯一标题。首个标题出现前的正文向后查找。
        var tableOnly = DocxDocument.open(docs.input("<w:p>" + first + "</w:p>" + cell.formatted(heading.formatted("Solo")),
                "", rels, parts, margin + PAGE, styles));
        try (var file = docs.pdf(tableOnly)) {
            require(text(file, 1).equals("SoloSoloSoloSolo"), "表内标题未随落页进入页脚索引 " + text(file, 1));
        }
        // 空标题兼作分节符时，不多占一行。当页首标题、末标题和下一页回查的结果有别。
        String section = "<w:sectPr>" + margin + PAGE + "</w:sectPr>";
        for (String anchor : List.of("", "<w:bookmarkStart w:id=\"1\" w:name=\"cut\"/><w:bookmarkEnd w:id=\"1\"/>")) {
            String flow = "<w:p><w:pPr>" + title + "</w:pPr><w:r><w:t>Alpha</w:t></w:r></w:p>"
                    + "<w:p><w:pPr>" + section + "</w:pPr><w:r><w:t>X</w:t></w:r></w:p>"
                    + para("Y") + "<w:p><w:pPr>" + title + section + "</w:pPr>" + anchor + "</w:p>"
                    + "<w:p><w:r><w:t>Z</w:t></w:r>" + first + "</w:p>";
            var marked = DocxDocument.open(docs.input(flow, "", rels, parts, margin + PAGE, styles));
            try (var file = docs.pdf(marked)) {
                require(file.getNumberOfPages() == 3 && text(file, 1).equals("AlphaXAlphaAlpha")
                        && text(file, 2).equals("YAlpha") && text(file, 3).equals("Z"),
                        "空分节标题没有截断正文和页脚的标题引用");
            }
        }
        String levels = numbering.replace("第%1章", "%1.").replace("</w:abstractNum>", """
                <w:lvl w:ilvl="1"><w:start w:val="3"/><w:numFmt w:val="decimal"/>
                <w:lvlText w:val="%2."/></w:lvl></w:abstractNum>""");
        String two = head.formatted("<w:pStyle w:val=\"b\"/>").replace("w:val=\"0\"", "w:val=\"1\"");
        String nested = head.formatted(title) + two + "<w:p>" + field.formatted("2 \\n", "stale")
                + field.formatted("2 \\w", "old") + "</w:p>";
        for (String label : List.of("%2.", "%1.%2.", "(%2)")) {
            String template = levels.replace("%2.", label);
            var chapter = DocxDocument.open(docs.input(nested, "", rels, Map.of("word/numbering.xml", template.getBytes(UTF_8)),
                    PAGE, styles));
            String current = label.equals("%2.") ? "3" : label.equals("(%2)") ? "(3)" : "1.3";
            String full = label.equals("(%2)") ? "1(3)" : "1.3";
            try (var file = docs.pdf(chapter)) {
                require(text(file, 1).endsWith(current + full),
                        "完整标题编号应补齐缺少的父级，不应重复已有上级 " + label + " " + text(file, 1));
            }
        }
    }
}

package org.docplum.docx.checks.pagination;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.paragraphLines;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 同页组和跨栏浮表分片的脚注归属、前栏预留和接纳边界。 */
public record TableNoteChecks(DocxFixtures docs) {
    public void run() throws IOException {
        titleAndFirstSlice();
        tableSliceNotes();
        gridBesideNote();
    }

    // H 在正文或重复表头。与 A 合占 480 缇；只有实际接纳带引用的那一行才应扣注高。
    private void titleAndFirstSlice() throws IOException {
        String notes = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:id="-1" w:type="separator"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="0" w:type="continuationSeparator"><w:p><w:r><w:continuationSeparator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1"><w:p><w:pPr><w:keepLines/></w:pPr><w:r><w:t>X</w:t>%s</w:r></w:p></w:footnote>
                </w:footnotes>""";
        String links = rel("n", "footnotes", "footnotes.xml") + rel("c", "settings", "settings.xml");
        String table = """
                <w:tbl><w:tblPr><w:tblW w:w="4320" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="4320"/></w:tblGrid>%s%s</w:tbl>""";
        String heading = para("H").replace("<w:p>", "<w:p><w:pPr><w:keepNext/></w:pPr>");
        String call = "<w:footnoteReference w:id=\"1\"/>";
        var items = para("A") + para("B") + para("C") + para("D");
        record Probe(int room, boolean shortNote) {}
        for (var probe : List.of(new Probe(479, false), new Probe(480, false), new Probe(481, false),
                new Probe(600, false), new Probe(600, true))) {
            int room = probe.room();
            var lead = paragraphLines("P", 1, "<w:spacing w:lineRule=\"exact\" w:line=\"" + (1920 - room) + "\"/>");
            var note = notes.formatted(W, probe.shortNote() ? "" : "<w:br/><w:t>X</w:t>");
            var parts = Map.of("word/settings.xml", MODERN, "word/footnotes.xml", note.getBytes(UTF_8));
            for (boolean repeat : new boolean[]{false, true}) {
                for (String ref : List.of("D", "A")) {
                    var body = items.replace(ref + "</w:t>", ref + "</w:t>" + call);
                    var input = lead + (repeat ? "" : heading) + table.formatted(
                            repeat ? row("<w:tblHeader/>", heading) : "", row("", body));
                    try (var file = docs.pdf(DocxDocument.open(docs.input(input, "", links, parts)))) {
                        boolean cut = room >= 480 && ref.equals("D");
                        String tail = cut ? (repeat ? "H" : "") + "BCD1" : "H" + (ref.equals("D") ? "ABCD1" : "A1BCD");
                        // 未拆表加长注占满第二页，保留文末表格生成的空段。
                        boolean mark = !cut && !probe.shortNote();
                        require(file.getNumberOfPages() == (mark ? 3 : 2) && text(file, 1).equals(cut ? "PHA" : "P")
                                        && text(file, 2).equals(tail + (probe.shortNote() ? "X" : "XX"))
                                        && (!mark || text(file, 3).isEmpty())
                                        && file.getPage(0).getAnnotations().isEmpty() && file.getPage(1).getAnnotations().size() == 1,
                                "标题、首片与实收脚注位置错误 " + room + "/" + repeat + "/" + ref + "/" + text(file, 1));
                    }
                }
            }
        }

        // 余 479 缇时 H+A 需整体移走。D 的六行同页注放不下，但下一页仍可容纳 H+ABC。
        var longNote = notes.formatted(W, "<w:br/><w:t>X</w:t>".repeat(5));
        var late = Map.of("word/settings.xml", MODERN, "word/footnotes.xml", longNote.getBytes(UTF_8));
        var lead = paragraphLines("P", 1, "<w:spacing w:lineRule=\"exact\" w:line=\"1441\"/>");
        var lateCall = items.replace("D</w:t>", "D</w:t>" + call);
        var body = lead + heading + table.formatted("", row("", lateCall));
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", links, late)))) {
            require(file.getNumberOfPages() == 4 && text(file, 1).equals("P") && text(file, 2).equals("HABC")
                            && text(file, 3).equals("D1XXXXXX") && text(file, 4).isEmpty(),
                    "不能因末行长注遗下孤立标题 " + text(file, 1));
        }

        // 即使整栏也放不下禁止拆开的带注长行，不应为标题单独空出一页。
        var parts = Map.of("word/settings.xml", MODERN,
                "word/footnotes.xml", notes.formatted(W, "<w:br/><w:t>X</w:t>").getBytes(UTF_8));
        String longRow = para("A").replace("</w:r>", call + "</w:r>") + para("L").repeat(6);
        String input = para("P").repeat(5) + heading + table.formatted("", row("<w:cantSplit/>", longRow));
        try (var file = docs.pdf(DocxDocument.open(docs.input(input, "", links, parts)))) {
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("PPPPPH")
                            && (text(file, 2) + text(file, 3)).equals("A1LLLLXXLL"),
                    "换栏仍超高的连段应保留标题 " + text(file, 1));
        }
    }

    // 浮表与窄网格同起，脚注和分隔符各占 240 缇。第二行刚好越过可用下沿时，
    // 只换走该行，保留第一行选定的对齐区。移去注号的对照仍可原栏放下。
    private void gridBesideNote() throws IOException {
        String notes = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:type="separator" w:id="-1"><w:p><w:pPr><w:spacing w:lineRule="exact" w:line="240"/></w:pPr><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1">%s</w:footnote>
                </w:footnotes>
                """.formatted(W, para("N"));
        String settings = new String(MODERN, UTF_8).replace("<w:compat>",
                "<w:footnotePr><w:footnote w:id=\"-1\"/></w:footnotePr><w:compat>");
        var parts = Map.of("word/settings.xml", settings.getBytes(UTF_8), "word/footnotes.xml", notes.getBytes(UTF_8));
        String links = rel("n", "footnotes", "footnotes.xml") + rel("config", "settings", "settings.xml");
        String table = """
                <w:tbl><w:tblPr>%s<w:tblW w:w="1200" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="1200"/></w:tblGrid>%s</w:tbl>
                """;
        String row = """
                <w:tr><w:trPr><w:trHeight w:hRule="exact" w:val="%d"/></w:trPr><w:tc>%s</w:tc></w:tr>
                """;
        String anchor = "<w:tblpPr w:horzAnchor=\"text\" w:vertAnchor=\"text\" w:tblpX=\"0\" w:tblpY=\"0\"/>";
        for (int cols : List.of(1, 2)) {
            String sheet = """
                    <w:pgSz w:w="%d" w:h="4600"/>
                    <w:pgMar w:left="800" w:right="800" w:top="800" w:bottom="800" w:header="240" w:footer="240"/>
                    <w:cols w:num="%d" w:space="400"/>
                    """.formatted(cols == 1 ? 5200 : 9200, cols);
            record Tail(int delta, boolean note) {}
            for (var trial : List.of(new Tail(-1, true), new Tail(0, true), new Tail(1, true), new Tail(1, false))) {
                int delta = trial.delta();
                boolean note = trial.note();
                String lead = note ? para("A").replace("</w:r>", "<w:footnoteReference w:id=\"1\"/></w:r>") : para("A");
                String body = table.formatted(anchor, row.formatted(1200, lead))
                        + table.formatted("", row.formatted(1500, para("B")) + row.formatted(1020 + delta, para("C")))
                        + para("D");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", links, parts, sheet, STYLES)))) {
                    var x = positions(file, false);
                    var y = positions(file, true, 1);
                    var first = text(file, 1);
                    boolean next = note && delta > 0;
                    float shift = next && cols == 2 ? 200 : 0;
                    require(first.contains("A") && first.contains("B") && first.contains("N") == note
                                    && first.contains("C") == (!next || cols == 2)
                                    && Math.abs(y.get("B") - y.get("A")) < 1
                                    && Math.abs(x.get("B") - x.get("A") - 61.35f) < .1f
                                    && Math.abs(x.get("C") - x.get("B") - shift) < 1,
                            "侧表的脚注归属或首片列线有误 " + cols + " " + delta + " " + first + " " + x + " " + y);
                }
            }
            // 后表带来的脚注必须看已落位浮表的表底。脚注可以迁移，不能压到末行。
            String bottom = row.replace("<w:tc>", "<w:tc><w:tcPr><w:vAlign w:val=\"bottom\"/></w:tcPr>");
            String call = para("B").replace("</w:r>", "<w:footnoteReference w:id=\"1\"/></w:r>");
            for (int height : List.of(2519, 2520, 2521, 2998)) {
                String body = table.formatted(anchor, bottom.formatted(height, para("A")))
                        + table.formatted("", bottom.formatted(480, call) + bottom.formatted(480, para("C")))
                        + para("D");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", links, parts, sheet, STYLES)))) {
                    String first = text(file, 1);
                    int pages = file.getNumberOfPages();
                    String all = first + (pages > 1 ? text(file, 2) : "");
                    int target = -1, count = 0;
                    for (var page : file.getPages()) for (var a : page.getAnnotations()) {
                        if (!(a instanceof PDAnnotationLink link)) continue;
                        count++;
                        var dest = link.getAction() instanceof PDActionGoTo go ? go.getDestination() : link.getDestination();
                        if (dest instanceof PDPageDestination point) target = point.retrievePageNumber() + 1;
                    }
                    int expected = height <= 2520 ? 1 : 2;
                    require(first.contains("A") && pages == expected && text(file, expected).contains("N")
                                    && count == 1 && target == expected && all.length() == 6
                                    && "AB1CDN".chars().allMatch(c -> all.indexOf(c) >= 0),
                            "已排浮表的实收表底与后表引用冲突 " + cols + " " + height + " " + all + " " + target);
                }
            }
        }
    }

    private void tableSliceNotes() throws IOException {
        String notes = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:type="separator" w:id="-1"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1">%s</w:footnote><w:footnote w:id="2">%s</w:footnote>
                </w:footnotes>
                """.formatted(W, para("N"), para("O"));
        String settings = """
                <w:settings xmlns:w="%s"><w:footnotePr><w:footnote w:id="-1"/></w:footnotePr><w:compat>
                  <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="14"/>
                  <w:doNotBreakWrappedTables/></w:compat></w:settings>
                """.formatted(W);
        var parts = Map.of("word/settings.xml", settings.getBytes(UTF_8), "word/footnotes.xml", notes.getBytes(UTF_8));
        String links = rel("n", "footnotes", "footnotes.xml") + rel("config", "settings", "settings.xml");
        String paper = PAGE.replace("2400", "2480").replace("bottom=\"240\"", "bottom=\"320\"")
                + "<w:cols w:num=\"2\" w:space=\"320\"/>";
        String column = "<w:p><w:r><w:br w:type=\"column\"/></w:r></w:p>";
        String p = para("P").replace("</w:r>", "<w:footnoteReference w:id=\"2\"/></w:r>");
        String lead = p + column;
        String box = """
                <w:tbl><w:tblPr>
                  <w:tblpPr w:horzAnchor="margin" w:vertAnchor="margin" w:tblpX="%d" w:tblpY="%d"/>
                  <w:tblOverlap w:val="never"/><w:tblW w:w="1650" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="1650"/></w:tblGrid>%s</w:tbl>
                """;
        String row = """
                <w:tr><w:trPr><w:trHeight w:hRule="exact" w:val="%d"/></w:trPr><w:tc>%s</w:tc></w:tr>
                """;

        // 前栏宽 100 磅，注区从 84 磅开始。表框横向或纵向恰好碰边都可放下，多一缇就必须让位。
        String pair = row.formatted(480, para("A")) + row.formatted(480, para("B"));
        StringBuilder letters = new StringBuilder();
        for (char ch : "Aabcdefghijklm".toCharArray()) letters.append(para(String.valueOf(ch)));
        String split = "<w:tr><w:tc>" + letters.toString().replace(">g</w:t>", ">g</w:t><w:footnoteReference w:id=\"1\"/>")
                + "</w:tc></w:tr>" + row.formatted(400, para("B")) + row.formatted(400, para("C")) + row.formatted(400, para("D"));
        for (int delta : new int[]{-1, 0, 1}) {
            String vertical = lead + box.formatted(1, 481 + delta, pair) + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(vertical, "", links, parts, paper, STYLES)))) {
                require(file.getNumberOfPages() == (delta > 0 ? 2 : 1)
                                && text(file, 1).contains("O") && text(file, 1).contains("AB") == (delta <= 0),
                        "前栏注区上沿判定错误 " + delta + " " + text(file, 1));
            }
            String horizontal = lead + box.formatted(2001 + delta, 241, split) + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(horizontal, "", links, parts, paper, STYLES)))) {
                String first = text(file, 1);
                require(file.getNumberOfPages() == 3 && first.contains("e") == (delta >= 0)
                                && first.contains("O") && text(file, 2).contains("N") && text(file, 3).contains("BCD"),
                        "表片应按本片实际宽度避让封存脚注 " + delta + " " + first);
            }
        }

        // 前栏脚注紧随正文。让出表片占位后，P、O 向下移动，同一格可再接纳一行。直到首片移页才能稳定。
        String under = "<w:footnotePr><w:pos w:val=\"beneathText\"/></w:footnotePr>"
                + paper.replace("num=\"2\"", "num=\"3\"");
        String moving = column + lead + box.formatted(1551, 0, split) + para("S") + para("Z");
        try (var file = docs.pdf(DocxDocument.open(docs.input(moving, "", links, parts, under, STYLES)))) {
            String first = text(file, 1);
            require(file.getNumberOfPages() == 4, "浮表页数或脚注位置错误 " + file.getNumberOfPages());
            String rest = text(file, 2) + text(file, 3) + text(file, 4);
            require(first.equals("P1O") && rest.equals("Aabcdefg2hijklNmBCDSZ")
                            && file.getPage(0).getAnnotations().size() == 1 && file.getPage(2).getAnnotations().size() == 1,
                    "浮表回排未保留逐格断点、正文或脚注 " + first + "/" + rest);
        }

        // 后栏接收不等于改用后栏定位。首片回压前栏时记住原水平参照，换页后按新页重算。
        String widths = """
                <w:cols w:num="5" w:equalWidth="0">
                  <w:col w:w="540" w:space="320"/><w:col w:w="900" w:space="320"/>
                  <w:col w:w="540" w:space="320"/><w:col w:w="440" w:space="320"/><w:col w:w="620"/>
                </w:cols>
                """;
        String sheet = under.substring(0, under.indexOf("<w:cols"));
        String narrow = sheet + widths;
        String relative = box.replace("horzAnchor=\"margin\"", "horzAnchor=\"text\"").replace("1650", "3000");
        String right = "<w:p><w:pPr><w:jc w:val=\"right\"/></w:pPr>";
        String wide = relative.formatted(-1219, 0, split.replace("400", "480").replace("<w:p>", right));
        StringBuilder leadText = new StringBuilder(column).append(p);
        for (char ch : "QRTUVWX".toCharArray()) leadText.append(para(String.valueOf(ch)));
        String displaced = leadText + wide + para("S") + para("Z");
        try (var file = docs.pdf(DocxDocument.open(docs.input(displaced, "", links, parts, narrow, STYLES)))) {
            var x = positions(file);
            String first = text(file, 1);
            require(file.getNumberOfPages() == 4 && first.equals("P1QRTUVWXO")
                            && x.get("A") > 135 && x.get("A") < 150 && text(file, 2).startsWith("Aabcde")
                            && text(file, 3).contains("g2") && text(file, 4).contains("BCDSZ"),
                    "回排不能把浮表从原定位栏推到纸外 " + first + " " + x);
        }

        // 前一栏的实际表框跨过了注区，注体在有连续净空的栏内落位，保留两处引用与目标。
        String four = sheet + """
                <w:cols w:num="4" w:equalWidth="0">
                  <w:col w:w="620" w:space="320"/><w:col w:w="1180" w:space="320"/>
                  <w:col w:w="1020" w:space="320"/><w:col w:w="540"/>
                </w:cols>
                """;
        StringBuilder body = new StringBuilder();
        for (char ch : "ABCDEFG".toCharArray()) {
            String content = para(String.valueOf(ch));
            if (ch == 'G') content = content.replace("</w:r>", "<w:footnoteReference w:id=\"1\"/></w:r>");
            body.append(row.formatted(240, content));
        }
        String notesBelow = column + lead + box.replace("1650", "1600").formatted(941, 0, body) + para("S") + para("Z");
        try (var file = docs.pdf(DocxDocument.open(docs.input(notesBelow, "", links, parts, four, STYLES)))) {
            var x = positions(file);
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("P1O") && text(file, 2).equals("ABCDEFG2SZN")
                            && x.get("N") > 195 && file.getPage(1).getAnnotations().size() == 1,
                    "注体不能压住同栏已有的表格行 " + x);
        }

        // 已接纳的第一片从两行扩为六行时，新增的四行仍使用同一水平参照。
        for (char ch : "HIJKLM".toCharArray()) body.append(row.formatted(240, para(String.valueOf(ch))));
        String growing = column + p + para("Q") + column + relative.formatted(-1499, 0,
                body.toString().replace("<w:p>", right)) + para("S") + para("Z");
        try (var file = docs.pdf(DocxDocument.open(docs.input(growing, "", links, parts, four, STYLES)))) {
            var x = positions(file);
            require(file.getNumberOfPages() == 4 && text(file, 1).equals("P1QO") && text(file, 2).equals("ABCDEF")
                            && text(file, 3).equals("G2HIJKLN") && text(file, 4).equals("MSZ"),
                    "扩大的表片不能遗漏中间行或错放脚注 " + x);
            for (String id : List.of("A", "B", "C", "D", "E", "F"))
                require(x.get(id) > 135 && x.get(id) < 150, "同一表片的行必须在纸面上对齐 " + id + " " + x);
        }

        // 同页连续分节的两张表各有自己的定位栏和正文。先占满首表，再检查第二张的重排位置。
        String section = "<w:type w:val=\"continuous\"/>" + paper.replace("2480", "4400");
        String mark = "<w:p><w:pPr><w:sectPr>" + section + "</w:sectPr></w:pPr><w:r><w:t>%s</w:t></w:r></w:p>";
        for (byte[] config : List.of(MODERN, settings.getBytes(UTF_8))) {
            String content = box.formatted(1, 1200, pair) + mark.formatted("P")
                    + box.formatted(1, 1200, row.formatted(480, para("G")) + row.formatted(480, para("H")))
                    + mark.formatted("Q") + para("Z");
            var conf = Map.of("word/settings.xml", config);
            try (var file = docs.pdf(DocxDocument.open(docs.input(content, "", rel("config", "settings", "settings.xml"), conf, section, STYLES)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("ABPGHQZ")
                                && (Math.abs(x.get("A") - x.get("G")) > 80 || Math.abs(y.get("G") - y.get("A")) > 46),
                        "连续节均栏必须包含浮表实收高度，第二张表不能盖住第一张 " + x + y);
            }
        }
    }
}

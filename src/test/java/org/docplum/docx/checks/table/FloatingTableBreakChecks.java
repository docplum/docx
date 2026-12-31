package org.docplum.docx.checks.table;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.LATIN_STYLES;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.MONO_10;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 浮表预排、首片、跨页续片、切行与侧文交接。 */
public record FloatingTableBreakChecks(DocxFixtures docs) {
    public void run() throws IOException {
        floatingTablePlan();
        floatingTableContinuation();
        floatingTableParagraphSplit();
        floatingTableSideSpace();
        floatingTableSideBreak();
        floatingTableGaps();
        floatingTableAfterGrid();
        floatingTableSpacing();
        floatingRowCuts();
        floatingTableHead();
    }

    private void floatingTablePlan() throws IOException {
        String lead = """
                <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>""";
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="margin" w:tblpXSpec="right" w:vertAnchor="%s" w:tblpY="%d"/>
                  <w:tblW w:w="%3$d" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="%3$d"/></w:tblGrid>%4$s</w:tbl>""";
        String row = "<w:tr><w:tc>%s</w:tc></w:tr>";
        String lines = row.formatted(para("E") + para("F") + para("G"));
        // 旧模式单栏窄表可上移到前文旁边，拆分容量仍以锚点为准。首片前后各一缇。
        for (int room : List.of(239, 240, 241)) {
            String body = lead.formatted(1920 - room) + table.formatted("page", 481, 1620, lines) + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                var first = positions(file, true, 1);
                var second = positions(file, true, 2);
                require(file.getNumberOfPages() == 2 && first.keySet().containsAll(Set.of("A", "E"))
                                && Math.abs(first.get("E") - 33.6f) < .2f
                                && first.containsKey("F") == (room < 240) && second.containsKey("Z")
                                && second.containsKey("G") == (room >= 240)
                                && text(file, 1).length() + text(file, 2).length() == 5,
                        "浮表首片不能把纸面绘制位置当成锚点余量 " + room + first + second);
            }
        }
        for (int offset : List.of(0, 1)) {
            String body = lead.formatted(1680) + table.formatted("margin", offset, 1620, lines) + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                var first = positions(file, true, 1);
                var second = positions(file, true, 2);
                require(file.getNumberOfPages() == 2 && first.containsKey("E")
                                && Math.abs(first.get("E") - (offset == 0 ? 105.6f : 21.6f)) < .2f
                                && second.keySet().containsAll(Set.of("F", "G", "Z")),
                        "旧式浮表未给定位和显式零偏移的首片起点应有区别 " + offset + first + second);
            }
        }
        // 纸面首表在正文上方。表底与 24 磅正文上沿相切及前后各一缇，后表始终随 J，不能误换页。
        String sheet = PAGE.replace("w:h=\"2400\"", "w:h=\"3840\"").replace("=\"240\"", "=\"480\"");
        String fixed = table.replace("w:tblpXSpec=\"right\"", "w:tblpX=\"0\"")
                .replace("</w:tblPr>", "<w:tblOverlap w:val=\"never\"/></w:tblPr>");
        String exact = "<w:trHeight w:hRule=\"exact\" w:val=\"%d\"/>";
        String next = fixed.formatted("text", 1, 3840, row(exact.formatted(480), para("L")));
        for (int delta : List.of(-1, 0, 1)) {
            String head = row(exact.formatted(240) + "<w:tblHeader/>", para("H"))
                    + row(exact.formatted(240 + delta), para("B"));
            String prior = lead.formatted(240).replace("<w:spacing ", "<w:spacing w:after=\"160\" ");
            String suffix = para("J") + next + para("Z");
            // 旧版纸面原点须编码为 1 缇。原始 0 则与未给纵坐标相同，首表紧随前段。
            String follows = prior + fixed.formatted("page", 0, 3840, head) + suffix;
            try (var file = docs.pdf(DocxDocument.open(docs.input(follows, "", "", Map.of(), sheet, STYLES)))) {
                var y = positions(file, true, 1);
                require(file.getNumberOfPages() == 1 && y.keySet().containsAll(Set.of("A", "H", "B", "J", "L", "Z"))
                                && Math.abs(y.get("A") - 33.6f) < .02f && Math.abs(y.get("H") - 53.6f) < .02f
                                && Math.abs(y.get("J") - 77.6f - delta / 20f) < .02f
                                && Math.abs(y.get("L") - y.get("J") - 12) < .1f && y.get("Z") > y.get("L"),
                        "旧版纸面纵坐标原始零值应跟随前段 " + delta + y);
            }
            String content = prior + fixed.formatted("page", 1, 3840, head) + suffix;
            try (var file = docs.pdf(DocxDocument.open(docs.input(content, "", "", Map.of(), sheet, STYLES)))) {
                var y = positions(file, true, 1);
                require(file.getNumberOfPages() == 1 && y.keySet().containsAll(Set.of("A", "H", "B", "J", "L", "Z"))
                                && Math.abs(y.get("H") - 9.6f) < .1f
                                && Math.abs(y.get("A") - 33.6f - Math.max(0, delta) / 20f) < .02f
                                && Math.abs(y.get("J") - y.get("A") - 20) < .1f
                                && Math.abs(y.get("L") - y.get("J") - 12) < .1f && y.get("Z") > y.get("L"),
                        "正文上方相切的固定浮表应保住前段和后表锚点 " + delta + y);
            }
        }
        // 脚注在合并框试排后才占位。首片整体换页时必须重新定位，在表上方排得下的正文也要重新绕排。
        String foot = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:id="-1" w:type="separator"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="0" w:type="continuationSeparator"><w:p><w:r><w:continuationSeparator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1"><w:p><w:pPr><w:keepLines/></w:pPr><w:r><w:t>X</w:t><w:br/><w:t>X</w:t></w:r></w:p></w:footnote>
                </w:footnotes>""".formatted(W);
        var parts = Map.of("word/settings.xml", MODERN, "word/footnotes.xml", foot.getBytes(UTF_8));
        String rels = rel("c", "settings", "settings.xml") + rel("f", "footnotes", "footnotes.xml");
        for (String axis : List.of("page", "margin", "text")) {
            boolean relative = axis.equals("text");
            int offset = relative ? 201 : axis.equals("margin") ? 1161 : 1401;
            for (boolean note : List.of(false, true)) {
                String ref = note ? "<w:footnoteReference w:id=\"1\"/>" : "";
                String content = row.formatted(para("T").replace("</w:r>", ref + "</w:r>"))
                        .replace("<w:tr>", "<w:tr><w:trPr><w:cantSplit/></w:trPr>");
                String body = lead.formatted(960) + table.formatted(axis, offset, 4320, content) + para("Z");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rels, parts)))) {
                    var y = positions(file, true, note ? 2 : 1);
                    require(file.getNumberOfPages() == (note ? relative ? 2 : 3 : 1)
                                    && y.keySet().containsAll(Set.of("T", "Z"))
                                    && Math.abs(y.get("T") - (note && relative ? 31.6f : 79.6f)) < .2f
                                    && (y.get("Z") < y.get("T")) == (note && !relative)
                                    && (!note || text(file, 1).equals("A") && text(file, file.getNumberOfPages()).endsWith("XX")),
                            "脚注使浮表迟移，纸面绝对锚点必须重新求解 " + axis + note + y);
                }
            }
        }
        // 表内脚注会阻止提前绕排。首个空段保留行高，但没有可与纸面浮表相撞的文字。
        String noted = row.formatted(para("T").replace("</w:r>", "<w:footnoteReference w:id=\"1\"/></w:r>"));
        for (String prefix : List.of("", lead.formatted(1820))) {
            String body = prefix + "<w:p/>" + table.formatted("page", 281, 4320, noted) + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rels, parts)))) {
                int target = prefix.isEmpty() ? 1 : 2;
                var y = positions(file, true, target);
                require(file.getNumberOfPages() == target && y.keySet().containsAll(Set.of("T", "Z", "X"))
                                && Math.abs(y.get("T") - 23.6f) < .2f && y.get("Z") > y.get("T"),
                        "页首空段不应把带脚注的浮表推迟一页 " + prefix.length() + " " + y);
            }
        }
        // 连续分节的纯标记占一行，窄浮表保留排除区，下一节可以先在表上方排正文。
        String mark = "<w:p><w:pPr><w:sectPr>" + PAGE + "</w:sectPr></w:pPr></w:p>";
        String sectionTable = table.formatted("page", 961, 1800, row.formatted(para("T"))) + mark + para("B");
        try (var file = docs.pdf(DocxDocument.open(docs.input(sectionTable, "<w:type w:val=\"continuous\"/>", rels, parts)))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 1 && Math.abs(y.get("T") - y.get("B") - 24) < .2f,
                    "连续分节后的正文不应叠加浮表的纸面偏移 " + y);
        }
        // 旧版连续两次分节，中间空段和窄表恰好等高。显式零偏移与省略偏移在后一节仍可区分。
        String continuous = "<w:type w:val=\"continuous\"/>";
        String middle = mark.replace("<w:sectPr>", "<w:sectPr>" + continuous);
        String narrow = table.replace("w:tblpXSpec=\"right\"", "w:rightFromText=\"142\"");
        var legacySettings = new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8);
        for (int offset : List.of(0, 1, 2)) {
            String body = para("S") + narrow.formatted("text", offset, 1600, row.formatted(para("T")))
                    + mark + middle + para("B");
            var source = docs.input(body, continuous, rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", legacySettings));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("B") - (offset == 0 ? 12 : 99.35f)) < .15f,
                        "连续分节窄表的绕排下沿 " + offset + " " + x);
            }
        }
        // 48pt 的首行碰到通栏浮表，下移后能放就留在原页，放不下时应保留原行并把表移到下一页。
        for (int top : List.of(48, 59, 60)) {
            String body = lead.formatted(960) + table.formatted("page", 20 * top + 1, 4320, row.formatted(para("T")))
                    + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var first = positions(file, true, 1);
                require(file.getNumberOfPages() == (top == 60 ? 1 : 2)
                                && first.containsKey("A") && first.containsKey("T") == (top != 59)
                                && Math.abs(first.get("A") - (top == 48 ? 98.4f : 50.4f)) < .2f
                                && (top != 59 || Math.abs(positions(file, true, 2).get("T") - 68.6f) < .2f),
                        "提取通栏浮表前须确认避让后的锚段仍能排下 " + top + first);
            }
        }
        // 普通分页符也会留下行号大于零的续段，不能把它误作失效的前段锚点。
        String continued = para("P") + "<w:p><w:r><w:br w:type=\"page\"/><w:t>Y</w:t></w:r></w:p>"
                + table.formatted("page", 361, 4320, row.formatted(para("T"))) + para("Z");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(continued)))) {
            var y = positions(file, true, 2);
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("P")
                            && y.keySet().containsAll(Set.of("T", "Y", "Z")) && y.get("Y") > y.get("T"),
                    "分页符后的续段应在新页绕开纸面浮表 " + y);
        }
        // 标题首行与浮表一起提交，页脚标题域仍须引用该页的标题。
        String styles = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:styleId="a"><w:name w:val="heading 1"/></w:style>
                </w:styles>""");
        String footer = """
                <w:ftr xmlns:w="%s"><w:p><w:fldSimple w:instr="STYLEREF 1">
                  <w:r><w:t>old</w:t></w:r></w:fldSimple></w:p></w:ftr>""".formatted(W);
        String heading = "<w:p><w:pPr><w:pStyle w:val=\"a\"/></w:pPr><w:r><w:t>%s</w:t></w:r></w:p>";
        String body = heading.formatted("P") + "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>"
                + table.formatted("text", 1, 4320, row.formatted(para("T"))) + heading.formatted("H")
                + para("Z");
        var doc = DocxDocument.open(docs.input(body, "<w:footerReference w:type=\"default\" r:id=\"f\"/>",
                rel("c", "settings", "settings.xml") + rel("f", "footer", "footer.xml"),
                Map.of("word/settings.xml", MODERN, "word/footer.xml", footer.getBytes(UTF_8)), PAGE, styles));
        try (var file = docs.pdf(doc)) {
            String a = text(file, 1), b = text(file, 2);
            require(file.getNumberOfPages() == 2 && a.equals("PP") && b.equals("THZH"),
                    "随浮表提交的标题未进入所属页的页脚索引 " + a + "/" + b);
        }
    }

    private void floatingTableContinuation() throws IOException {
        String paper = """
                <w:pgSz w:w="6240" w:h="6000"/>
                <w:pgMar w:top="480" w:left="480" w:right="480" w:bottom="480"/>
                """;
        String paragraph = """
                <w:p><w:pPr><w:spacing w:line="2640" w:lineRule="exact"/></w:pPr><w:r><w:t>X</w:t></w:r></w:p>
                <w:p><w:pPr><w:widowControl w:val="0"/><w:jc w:val="right"/></w:pPr>
                <w:r><w:t>A</w:t>%s</w:r></w:p>
                """.formatted("<w:br/><w:t>B</w:t>".repeat(9) + "<w:br/><w:t>C</w:t>".repeat(6));
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:leftFromText="120" w:vertAnchor="text"
                    w:horzAnchor="margin" w:tblpXSpec="right" w:tblpY="%d"/>
                  <w:tblW w:w="2520" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="2520"/></w:tblGrid>
                  <w:tr><w:trPr><w:trHeight w:val="1440" w:hRule="exact"/></w:trPr>
                    <w:tc><w:tcPr><w:shd w:fill="EBDC40"/></w:tcPr><w:p><w:r><w:t>T</w:t></w:r></w:p></w:tc>
                  </w:tr></w:tbl>
                """;
        for (int offset : new int[]{-1440, 0}) {
            var data = docs.input(paragraph + table.formatted(offset) + para("Z"), "",
                    rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN), paper, STYLES);
            try (var file = docs.pdf(DocxDocument.open(data))) {
                var first = positions(file, false, 1);
                var second = positions(file, false, 2);
                String suffix = text(file, 2);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("XABBBBBBBBB")
                                && suffix.replace("T", "").equals("CCCCCCZ") && suffix.length() == 8
                                && first.get("B") > 270 && (offset == 0 ? second.get("C") > 270
                                : second.get("C") < second.get("T") - 10),
                        "上移浮表应在续页绕开正文，不能回改上页或重复文字 " + first + " " + second + suffix);
            }
        }
        // 文字锚点的非零偏移要占一缇。页底正好够一行时，明示 1 与 0 的绘制位置相同、可用高度不同。
        String anchored = """
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="margin" w:vertAnchor="text" w:tblpXSpec="right" w:tblpY="%d"/>
                  <w:tblW w:w="1620" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1620"/></w:tblGrid>%s</w:tbl>""";
        String tr = "<w:tr><w:tc>%s</w:tc></w:tr>";
        String rows = tr.formatted(para("E")) + tr.formatted(para("F")) + tr.formatted(para("G"));
        for (String lines : List.of(rows, tr.formatted(para("E") + para("F") + para("G")))) {
            for (int offset : List.of(0, 1, 240, 241)) {
                int room = offset < 240 ? 240 : 480;
                String prefix = """
                        <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                        """.formatted(1920 - room);
                try (var file = docs.pdf(DocxDocument.open(docs.modern(prefix + anchored.formatted(offset, lines) + para("Z"))))) {
                    var first = positions(file, true, 1);
                    var second = positions(file, true, 2);
                    boolean moved = offset == 1 || offset == 241;
                    require(file.getNumberOfPages() == 2 && first.containsKey("E") == !moved && first.containsKey("A")
                                    && second.containsKey("E") == moved && second.keySet().containsAll(Set.of("F", "G", "Z"))
                                    && text(file, 1).length() + text(file, 2).length() == 5
                                    && Math.abs(second.get(moved ? "E" : "F") - second.get("Z")
                                            - (offset == 241 ? 12 : 0)) < .1f,
                            "锚点只作用于首片 " + offset + " " + first + " " + second);
                }
            }
        }
        // 表格整体能装进空页，首页仍有四行空间。后文应绕在末片左侧。
        String twoRows = table.formatted(0).replace("1440", "720");
        var row = twoRows.substring(twoRows.indexOf("<w:tr>"), twoRows.indexOf("</w:tr>") + "</w:tr>".length());
        twoRows = twoRows.replace("</w:tbl>", row.replace(">T<", ">U<") + "</w:tbl>");
        var partial = paragraph.substring(0, paragraph.indexOf("</w:p>") + "</w:p>".length()).replace("2640", "4080");
        var split = docs.input(partial + twoRows + para("Z"), "", rel("c", "settings", "settings.xml"),
                Map.of("word/settings.xml", MODERN), paper, STYLES);
        try (var file = docs.pdf(DocxDocument.open(split))) {
            var second = positions(file, true, 2);
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("XT")
                            && Math.abs(second.get("U") - second.get("Z")) < 1,
                    "窄浮表仍能按行分页，正文与末片顶部平齐 " + second);
        }
    }

    private void floatingTableParagraphSplit() throws IOException {
        String page = """
                <w:pgSz w:w="8000" w:h="8600"/>
                <w:pgMar w:top="800" w:left="800" w:bottom="800" w:right="800" w:header="200" w:footer="200"/>
                """;
        String table = """
                <w:tbl><w:tblPr>
                  <w:tblpPr w:vertAnchor="page" w:horzAnchor="page" w:tblpX="801" w:tblpY="%d"/>
                  <w:tblOverlap w:val="never"/><w:tblW w:w="%d" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                </w:tblPr><w:tblGrid><w:gridCol w:w="%d"/></w:tblGrid>
                  <w:tr><w:trPr><w:trHeight w:val="960" w:hRule="exact"/></w:trPr>
                    <w:tc><w:p><w:r><w:t>T</w:t></w:r></w:p></w:tc></w:tr>
                </w:tbl>
                """;
        String body = "<w:p><w:pPr><w:widowControl w:val=\"0\"/></w:pPr><w:r>"
                + "<w:t>A</w:t><w:br/>".repeat(24) + "<w:t>B</w:t><w:br/><w:t>C</w:t></w:r></w:p>";
        // 前 24 行在表上方，第 25 行恰好能排在表下。表下移 1 缇后应从第 25 行续排。
        for (int columns : new int[]{1, 2}) for (int offset : new int[]{-1, 0, 1}) {
            int width = columns == 1 ? 6400 : 3000;
            String cols = "<w:cols w:num=\"" + columns + "\" w:space=\"400\"/>";
            var sample = docs.input(table.formatted(6601 + offset, width, width) + body, cols,
                    rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN), page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                String content = text(file, 1);
                if (columns == 1) {
                    require(file.getNumberOfPages() == 2 && text(file, 2).equals(offset > 0 ? "BC" : "C"),
                            "通栏浮表中途避让后换页位置错误 " + offset);
                    content += text(file, 2);
                } else {
                    var x = positions(file);
                    require(file.getNumberOfPages() == 1 && x.get("A") < 200 && x.get("C") > 200
                            && (x.get("B") > 200) == (offset > 0), "浮表下方续栏位置错误 " + offset + x);
                }
                require(content.replace("T", "").equals("A".repeat(24) + "BC")
                        && content.length() == 27, "浮表分段后文字或表格丢失、重复 " + content);
            }
        }
        // 续段在下一页先绕开页眉，再遇到隔了一段的固定浮表。消耗位置和段距都只能提交一次。
        String suffix = """
                <w:p><w:pPr><w:widowControl w:val="0"/>
                  <w:spacing w:before="100" w:after="100" w:line="500" w:lineRule="exact"/></w:pPr>
                  <w:r><w:t>P</w:t><w:br/><w:t>Q</w:t><w:br w:type="page"/>
                    <w:t>R</w:t><w:br/><w:t>S</w:t><w:br/><w:t>D</w:t><w:br/><w:t>U</w:t><w:br/><w:t>V</w:t></w:r></w:p>
                """;
        String links = rel("conf", "settings", "settings.xml") + rel("head", "header", "header1.xml");
        String header = """
                <w:hdr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <w:p><w:pPr><w:spacing w:line="20" w:lineRule="exact"/></w:pPr>%s</w:p></w:hdr>
                """;
        String section = "<w:headerReference w:type=\"default\" r:id=\"head\"/><w:titlePg/>";
        String fixed = table.replace("960", "1500");
        for (boolean wraps : List.of(false, true)) {
            String kind = wraps ? SQUARE_WRAP : "<wp:wrapNone/>";
            String box = rectangle(kind, 320, 60, 40).replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
            var parts = Map.of("word/settings.xml", MODERN, "word/header1.xml", header.formatted(W, box).getBytes(UTF_8));
            for (int y : List.of(1900, 2400)) {
                var content = suffix + para("W") + fixed.formatted(y, 6400, 6400) + para("Z");
                var sample = docs.input(content, section, links, parts, page.replace("8600", "7600"), STYLES);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var pos = positions(file, true, 2);
                    int last = wraps && y > 1900 ? 3 : 2;
                    String all = text(file, 2) + (file.getNumberOfPages() == 3 ? text(file, 3) : "");
                    require(file.getNumberOfPages() == last && text(file, 1).equals("PQ")
                                    && all.replace("T", "").equals("RSDUVWZ") && all.length() == 8
                                    && pos.containsKey("T") && pos.containsKey("W") && text(file, last).contains("Z")
                                    && pos.get(y == 1900 ? "D" : "U") > pos.get("T") + 60
                                    && Math.abs(pos.get("R") - (wraps ? y / 20f + 95 : 60)) < .1f
                                    && Math.abs(pos.get("W") - pos.get("V") - 19.6f) < .1f,
                            "页眉和固定浮表应共用续段断点 " + wraps + "/" + y + " " + pos + " " + all);
                }
            }
            if (!wraps) {
                // 避让只限于被窄表挡住的三行。表上和表下均须回到栏左边，不能重放前页 P、Q。
                var content = suffix + para("W") + fixed.formatted(1900, 3200, 3200) + para("Z");
                var sample = docs.input(content, section, links, parts, page.replace("8600", "7600"), STYLES);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var x = positions(file, false, 2);
                    String all = text(file, 2);
                    require(file.getNumberOfPages() == 2 && text(file, 1).equals("PQ")
                                    && all.replace("T", "").equals("RSDUVWZ") && all.length() == 8
                                    && x.get("S") < 41 && x.get("D") >= 200 && x.get("U") >= 200
                                    && x.get("V") >= 200 && x.get("W") < 41 && x.get("Z") < 41,
                            "窄浮表仅应让相交的续行横移 " + x + " " + all);
                }
            }
        }
        // 同一续段从首页首栏换至下一页首栏或同页中栏。另一栏的表不能让本栏的行横移。
        String columns = """
                <w:cols w:num="3" w:equalWidth="0">
                  <w:col w:w="1900" w:space="320"/><w:col w:w="2060" w:space="320"/><w:col w:w="1800"/>
                </w:cols>
                """;
        for (boolean nextPage : List.of(false, true)) for (int offset : new int[]{0, 2, -1}) {
            int left = nextPage ? 40 : 151;
            boolean local = offset >= 0;
            int boxLeft = local ? left + offset : 272;
            String before = nextPage ? suffix : suffix.replace("type=\"page\"", "type=\"column\"");
            String narrow = fixed.formatted(1900, 1000, 1000).replace("801", Integer.toString(boxLeft * 20 + 1));
            var sample = docs.input(before + para("W") + narrow + para("Z"), columns,
                    rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    page.replace("8600", "7600"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                int last = nextPage ? 2 : 1;
                var x = positions(file, false, last);
                String all = text(file, 1) + (nextPage ? text(file, 2) : "");
                require(file.getNumberOfPages() == last && all.replace("T", "").equals("PQRSDUVWZ")
                                && all.length() == 10 && Math.abs(x.get("T") - boxLeft) < 1
                                && Math.abs(x.get("S") - left) < 1 && Math.abs(x.get("W") - left) < 1
                                && (x.get("D") >= left + 50) == local && (x.get("V") >= left + 50) == local,
                        "续段绕排与固定表应使用相同的栏原点 " + nextPage + "/" + local + " " + x + " " + all);
            }
        }
        // 整表锚点已经落位。首栏越过表底后，下一栏仍须避开同一纸面框，离开表底再还原净宽。
        String crossing = fixed.formatted(1900, 1600, 1600)
                .replace("w:tblpX=\"801\"", "w:tblpX=\"2201\" w:rightFromText=\"180\"");
        String three = "<w:cols w:num=\"3\" w:space=\"400\"/>";
        String tail = "<w:p><w:pPr><w:spacing w:line=\"500\" w:lineRule=\"exact\"/></w:pPr>"
                + "<w:r><w:t>%s</w:t></w:r></w:p>";
        for (boolean forced : List.of(false, true)) {
            String more = forced ? "<w:p><w:r><w:br w:type=\"column\"/></w:r></w:p>" : "";
            String marks = "ABCEFGHIJKLMNOX";
            for (char ch : marks.toCharArray()) more += tail.formatted(ch);
            var sample = docs.input(suffix + para("W") + crossing + para("Z") + more, three,
                    rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    page.replace("8600", "7600").replace("8000", "9600"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var x = positions(file, false, 2);
                var y = positions(file, true, 2);
                String content = text(file, 2);
                int clear = 0, wrapped = 0;
                for (String mark : marks.split("")) {
                    if (x.get(mark) < 175 || x.get(mark) > 300) continue;
                    if (y.get(mark) > 99 && y.get(mark) < 171) {
                        require(Math.abs(x.get(mark) - 199.7f) < 1, "跨栏浮表后栏范围丢失 " + mark + x);
                        wrapped++;
                    } else if (y.get(mark) > 200) {
                        require(Math.abs(x.get(mark) - 180) < 1, "跨栏浮表底部仍在占位 " + mark + x);
                        clear++;
                    }
                }
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("PQ")
                                && content.replace("T", "").equals("RSDUVWZ" + marks)
                                && content.length() == marks.length() + 8 && clear > 0 && wrapped >= 2,
                        "换栏时复用浮表几何，不重放行 " + forced + x + y + content);
            }
        }

    }

    private void floatingTableSideSpace() throws IOException {
        String paper = """
                <w:pgSz w:w="6240" w:h="6000"/>
                <w:pgMar w:top="480" w:left="480" w:right="480" w:bottom="480"/>
                """;
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="margin" w:vertAnchor="text"
                    w:tblpXSpec="right" w:tblpY="1" w:leftFromText="120"/>
                  <w:tblW w:w="%1$d" w:type="dxa"/>%2$s<w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="%1$d"/></w:tblGrid>
                  <w:tr><w:trPr><w:trHeight w:val="1200" w:hRule="exact"/></w:trPr><w:tc>%3$s</w:tc></w:tr></w:tbl>
                """;
        var old = new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8);
        String blank = "<w:p><w:pPr><w:rPr><w:sz w:val=\"28\"/></w:rPr></w:pPr></w:p>";
        String nil = "<w:tblBorders><w:left w:val=\"nil\"/><w:right w:val=\"nil\"/></w:tblBorders>";
        // 版心 264 磅，左侧可写 25 磅。首行只占 14 磅，续行缩进为 35 磅。
        String hanging = "<w:ind w:left=\"700\" w:hanging=\"420\"/>";
        for (String item : List.of("", "<w:bookmarkStart w:id=\"0\" w:name=\"here\"/><w:bookmarkEnd w:id=\"0\"/>",
                "<w:r><w:t xml:space=\"preserve\"> </w:t></w:r>", "<w:r><w:t>A</w:t></w:r>",
                rectangle("<wp:wrapNone/>", 9, 10, 0))) {
            String middle = "<w:p><w:pPr>" + hanging + "</w:pPr>" + item + "</w:p>";
            var sample = docs.input(para("P") + table.formatted(4660, nil, para("T")) + middle + para("Z"),
                    "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN), paper, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                boolean empty = item.isEmpty() || item.startsWith("<w:bookmark");
                require(Math.abs(y.get("Z") - y.get("T") - (empty ? 12 : 72)) < .1,
                        "浮表侧应按空段首行留位，空格、文字及图锚仍须避让 " + item + y);
            }
        }
        for (int first : List.of(499, 500, 501)) {
            String ind = hanging.replace("420", String.valueOf(700 - first));
            String middle = "<w:p><w:pPr>" + ind + "</w:pPr></w:p>";
            var sample = docs.input(para("P") + table.formatted(4660, nil, para("T")) + middle + para("Z"),
                    "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN), paper, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require(Math.abs(y.get("Z") - y.get("T") - (first <= 500 ? 12 : 72)) < .1,
                        "空段真实首行缩进在侧边临界宽度错位 " + first + y);
            }
        }
        // 只有空段标记时不排续行，也没有尾字需要右缩进。真实正文仍要满足两端缩进。
        for (String item : List.of("", "<w:r><w:t xml:space=\"preserve\"> </w:t></w:r>", "<w:r><w:t>A</w:t></w:r>")) {
            String center = table.replace("right\"", "center\"").formatted(3840, nil, para("T"));
            String middle = "<w:p><w:pPr><w:ind w:left=\"700\" w:right=\"700\" w:hanging=\"20\"/>"
                    + "<w:jc w:val=\"center\"/></w:pPr>" + item + "</w:p>";
            var sample = docs.input(para("P") + center + middle + para("Z"), "", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), paper, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require(Math.abs(y.get("Z") - y.get("T") - (item.isEmpty() ? 12 : 72)) < .1,
                        "居中浮表侧首行起点和尾端需求不相符 " + item + y);
            }
        }
        // 等宽首词 ABCDE 约 30 磅，选中软连字符时才需要 36 磅。段首、段尾的提示不构成断点。
        String soft = "</w:t><w:softHyphen/><w:t>";
        record FirstWord(int room, String source, String visible, boolean beside, boolean split) {}
        for (var word : List.of(
                new FirstWord(719, "ABCDE", "ABCDE", true, false),
                new FirstWord(719, "ABCDE" + soft, "ABCDE", true, false),
                new FirstWord(719, "ABCDEFGHI", "ABCDEFGHI", false, false),
                new FirstWord(719, "&#x200B;ABCDEFGHI", "ABCDEFGHI", false, false),
                new FirstWord(719, "ABCDE&#x200B;FGHI", "ABCDEFGHI", true, true),
                new FirstWord(719, "ABCDE" + soft + "FGHI", "ABCDEFGHI", false, false),
                new FirstWord(721, "ABCDE" + soft + "FGHI", "ABCDE-FGHI", true, true))) {
            String body = table.formatted(5280 - 120 - word.room(), nil, para("T")) + para(word.source());
            var sample = docs.input(body, "", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), paper, MONO_10);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                String shown = text(file, 1).replace("T", "");
                require(file.getNumberOfPages() == 1 && shown.equals(word.visible())
                                && Math.abs(y.get("A") - y.get("T") - (word.beside() ? 0 : 60)) < .1
                                && Math.abs(y.getOrDefault("F", y.get("E")) - y.get("E") - (word.split() ? 12 : 0)) < .1,
                        "浮表侧首词选带和实际断点不符 " + word + shown + y);
            }
        }
        // 版心 264 磅，扣掉表宽和 6 磅边距后，第一、二组余 18.6 磅，第三组余 20 磅。
        for (boolean legacy : new boolean[]{true, false}) {
            var settings = Map.of("word/settings.xml", legacy ? old : MODERN);
            for (String border : new String[]{"", nil}) {
                String body = para("P") + table.formatted(4788, border, para("T")) + blank + para("Z");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("c", "settings", "settings.xml"),
                        settings, paper, STYLES)))) {
                    var y = positions(file, true);
                    require((y.get("Z") - y.get("T") > 50) == border.isEmpty(),
                            "浮表缺省边线参与绕排，显式 nil 不占宽 " + legacy + border + y);
                }
            }
            String body = para("P") + table.formatted(4760, "", para("T")) + blank + para("ABCDEFGH");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("c", "settings", "settings.xml"),
                    settings, paper, STYLES)))) {
                var y = positions(file, true);
                require((y.get("A") - y.get("T") < 24) == legacy && text(file, 1).contains("ABCDEFGH"),
                        "旧版空段不占首词宽度且浮表侧边允许拆词，新版等待完整首词 " + legacy + y);
            }
            String indented = table.replace("w:tblpXSpec=\"right\"", "w:tblpXSpec=\"left\"")
                    .replace("w:w=\"0\"", "w:w=\"108\"");
            for (boolean rtl : new boolean[]{true, false}) {
                String props = (rtl ? "<w:bidiVisual/>" : "") + "<w:tblInd w:type=\"dxa\" w:w=\"600\"/>";
                String floated = indented.formatted(2400, props, para("T"));
                try (var file = docs.pdf(DocxDocument.open(docs.input(para("P") + floated + para("Z"), "",
                        rel("c", "settings", "settings.xml"), settings, paper, STYLES)))) {
                    float expected = legacy && !rtl ? 54 : rtl && !legacy ? 30.15f : 29.4f;
                    require(Math.abs(positions(file).get("T") - expected) < .15f,
                            "浮表定位须用物理起边，右起表不重复施加缩进 " + legacy + "/" + rtl);
                }
            }
        }
    }

    private void floatingTableGaps() throws IOException {
        String styles = LATIN_STYLES.replace("Calibri", "Arial").replace("w:val=\"18\"", "w:val=\"48\"")
                .replace("w:line=\"240\"", "w:line=\"600\"");
        String page = """
                <w:pgSz w:w="5600" w:h="3450"/>
                <w:pgMar w:top="800" w:bottom="800" w:left="800" w:right="800"/>
                """;
        // 先量实际字体。右侧能放窄字但放不下首字，不能用左侧的首字筛掉整条右侧行带。
        int wide;
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("WH"), "", "", Map.of(), page, styles)))) {
            var x = positions(file);
            wide = Math.round((x.get("H") - x.get("W")) * 20);
        }
        // 左比 W 多 3 磅，右比 W 少 1 磅。三行表侧只要浪费一次余位就会分页。
        int left = wide + 60, right = wide - 20;
        String height = "<w:cantSplit/><w:trHeight w:hRule=\"exact\" w:val=\"600\"/>";
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="margin" w:vertAnchor="page" w:tblpX="%d" w:tblpY="800"
                  w:leftFromText="0" w:rightFromText="0"/><w:tblW w:type="dxa" w:w="%d"/>
                <w:tblLayout w:type="fixed"/></w:tblPr><w:tblGrid><w:gridCol w:w="%2$d"/></w:tblGrid>
                """.formatted(left, 4000 - left - right)
                + row(height, para("A")) + row(height, para("B")) + row(height, para("C")) + "</w:tbl>";
        for (String next : List.of("i", "W")) {
            var data = docs.input(table + para("W " + next + " H T N R"), "", "", Map.of(), page, styles);
            try (var file = docs.pdf(DocxDocument.open(data))) {
                if (next.equals("i")) {
                    var x = positions(file);
                    var y = positions(file, true);
                    require(file.getNumberOfPages() == 1 && text(file, 1).contains("WiHTNR")
                            && Math.abs(y.get("W") - y.get("i")) < .1f && x.get("i") > x.get("A"),
                            "浮表的另一侧放得下余词 " + x + " / " + y);
                } else require(file.getNumberOfPages() == 2 && text(file, 2).contains("R"), "右侧不能强排第二个宽字");
            }
        }
    }

    private void floatingTableSideBreak() throws IOException {
        // 105 磅版心、12 磅行高。第九行从 96 磅起排，仍在表侧，但不能留在本页。
        String height = "<w:trHeight w:val=\"480\" w:hRule=\"exact\"/>";
        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="1800"/>
                  <w:tblpPr w:vertAnchor="margin" w:horzAnchor="margin" w:tblpYSpec="bottom"
                    w:rightFromText="120" w:leftFromText="120"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1800"/></w:tblGrid>
                """ + row(height, para("T")) + row(height, para("U")) + "</w:tbl>";
        for (boolean keep : new boolean[]{false, true}) {
            String eighth = keep ? "<w:p><w:pPr><w:keepNext/></w:pPr><w:r><w:t>F</w:t></w:r></w:p>" : para("F");
            String body = table + para("A").repeat(7) + eighth + para("G") + para("Z");
            var source = docs.input(body, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE.replace("2400", "2580"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var first = text(file, 1);
                require(file.getNumberOfPages() == 2 && first.contains("T") && first.contains("U")
                        && first.replace("T", "").replace("U", "").equals("A".repeat(7) + (keep ? "" : "F"))
                        && text(file, 2).equals(keep ? "FGZ" : "GZ"), "侧文独立分页并遵守同页约束 " + keep);
            }
        }
        // 节首浮表后的首段从版心顶起排。前面已有正文时保留段前距。
        for (boolean first : new boolean[]{true, false}) {
            String title = "<w:p><w:pPr><w:spacing w:before=\"240\"/></w:pPr><w:r><w:t>X</w:t></w:r></w:p>";
            String body = (first ? "" : para("P")) + table + title;
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var y = positions(file, true);
                float delta = y.get("T") - y.get("X");
                require(Math.abs(delta - (first ? 48f : 24f)) < .3f, "浮表侧文的段前距只结算一次 " + y);
            }
        }
    }

    private void floatingTableAfterGrid() throws IOException {
        String height = "<w:trHeight w:val=\"480\" w:hRule=\"exact\"/>";
        String previous = "<w:tbl><w:tblPr><w:tblW w:type=\"dxa\" w:w=\"1800\"/></w:tblPr>"
                + "<w:tblGrid><w:gridCol w:w=\"1800\"/></w:tblGrid>"
                + row("<w:trHeight w:val=\"1440\" w:hRule=\"exact\"/>", para("A")) + "</w:tbl>";
        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="1440"/>
                  <w:tblpPr w:vertAnchor="page" w:horzAnchor="page" w:tblpY="720" w:tblpX="%d"
                    w:rightFromText="120" w:leftFromText="120"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1440"/></w:tblGrid>
                """ + row(height, para("T")) + row(height, para("U")) + "</w:tbl>";
        var old = new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8);
        // 旧版窄浮表能否借用前表旁的空间取决于两者横向交集。换页后用新页原点。
        for (int x : new int[]{240, 2840}) {
            for (int blanks = 0; blanks <= (x == 240 ? 2 : 1); blanks++) {
                String body = previous + "<w:p/>".repeat(blanks) + table.formatted(x) + para("Z") + para("K");
                var source = docs.input(body, "", rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", old),
                        PAGE.replace("2400", "2640"), STYLES);
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    int page = x == 240 ? 2 : 1;
                    float top = positions(file, true, 1).get("A");
                    require(file.getNumberOfPages() >= page
                            && Math.abs(positions(file, true, page).getOrDefault("T", 0f) - top - 24f) < .3f,
                            "浮表首行不覆盖普通表，横向错开时仍可并排 " + blanks + "/" + x);
                }
            }
        }
    }

    private void floatingTableSpacing() throws IOException {
        String paper = PAGE.replace("2400", "3840").replace("\"240\"", "\"480\"");
        String settings = rel("c", "settings", "settings.xml");
        byte[] old = new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8);
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="margin" w:tblpXSpec="%1$s" %2$s/>
                  <w:tblW w:type="dxa" w:w="%3$d"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="%3$d"/></w:tblGrid>%4$s</w:tbl>
                """;
        String height = "<w:cantSplit/><w:trHeight w:val=\"700\" w:hRule=\"exact\"/>";
        String spaced = """
                <w:p><w:pPr><w:spacing w:before="%d" w:after="240"/></w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                """;
        String second = table.formatted("right", "w:vertAnchor=\"text\" w:tblpY=\"0\" w:topFromText=\"180\"",
                1200, row(height, para("B")));
        // 旧版的原始零值跟随前文。显式 ±1 缇、明示纵向对齐和新版仍使用原来的参照轴。
        for (String axis : List.of("margin", "page", "")) {
            var offsets = axis.equals("margin") ? List.of("", "0", "-1", "1", "top") : List.of("", "0", "1");
            for (String offset : offsets) {
                String vertical = axis.isEmpty() ? "" : "w:vertAnchor=\"" + axis + "\" ";
                String placement = offset.isEmpty() ? "" : offset.equals("top")
                        ? "w:tblpYSpec=\"top\"" : "w:tblpY=\"" + offset + "\"";
                String box = table.formatted("center", vertical + placement + " w:bottomFromText=\"140\"",
                        3840, row(height, para("T")));
                for (boolean legacy : List.of(false, true)) {
                    String body = spaced.formatted(0, "P") + box + para("Q");
                    var flags = Map.of("word/settings.xml", legacy ? old : MODERN);
                    try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, flags, paper, STYLES)))) {
                        var y = positions(file, true);
                        boolean follows = legacy && (offset.isEmpty() || offset.equals("0"));
                        require(file.getNumberOfPages() == 1 && (y.get("T") > y.get("P")) == follows
                                        && (!follows || Math.abs(y.get("Q") - y.get("T") - 35) < .15),
                                "浮表原始纵坐标和前后段 " + axis + "/" + offset + "/" + legacy + y);
                    }
                }
            }
        }
        // 表前已排入 B，C 整段让到表底。C 段前 240 缇只补 B 段后未支付的部分，空段也一样。
        String sheet = """
                <w:pgSz w:w="6320" w:h="4540"/>
                <w:pgMar w:top="720" w:bottom="720" w:left="1000" w:right="1000" w:header="360" w:footer="360"/>
                """;
        String line = """
                <w:p><w:pPr><w:spacing w:before="%d" w:after="%d" w:lineRule="exact" w:line="240"/></w:pPr>
                  <w:r><w:t>%s</w:t></w:r></w:p>
                """;
        String obstacle = table.formatted("left",
                "w:vertAnchor=\"text\" w:tblpY=\"522\" w:leftFromText=\"141\" w:rightFromText=\"141\"",
                4120, row("<w:trHeight w:val=\"600\" w:hRule=\"exact\"/>", line.formatted(0, 0, "T")));
        for (byte[] mode : List.of(old, MODERN)) {
            for (int paid : new int[]{0, 120, 240}) {
                String body = line.formatted(0, 0, "A") + obstacle + line.formatted(0, paid, "B")
                        + line.formatted(240, 0, paid == 120 ? "" : "C") + line.formatted(0, 0, "D");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings,
                        Map.of("word/settings.xml", mode), sheet, STYLES)))) {
                    var y = positions(file, true);
                    require(file.getNumberOfPages() == 1 && y.get("B") < y.get("T")
                                    && Math.abs(y.get("D") - y.get("T") - (54 - paid / 20f)) < .15,
                            "通栏表下的净段距 " + (mode == old) + "/" + paid + y);
                }
            }
        }
        // 无可写侧带时整段退到表下。正文恢复自身段距，表下绕排距离只付一次。
        for (byte[] mode : List.of(old, MODERN)) {
            for (int padding : List.of(0, 140)) {
                String anchor = "w:vertAnchor=\"page\" w:tblpY=\"481\" w:bottomFromText=\"" + padding + "\"";
                String box = table.formatted("center", anchor, 3840, row(height, para("T")));
                for (int before : List.of(0, 160)) {
                    try (var file = docs.pdf(DocxDocument.open(docs.input(box + spaced.formatted(before, "Q"),
                            "", settings, Map.of("word/settings.xml", mode), paper, STYLES)))) {
                        var y = positions(file, true);
                        float expected = 35 + (padding + before) / 20f;
                        require(file.getNumberOfPages() == 1 && Math.abs(y.get("Q") - y.get("T") - expected) < .15,
                                "通栏表下的段距与绕排距离 " + (mode == old) + "/" + padding + "/" + before + y);
                    }
                }
            }
        }
        // 旧版两侧都可写时才要求整个首词。版心 192 磅，居中表两侧各余 21 磅左右。
        // 明示 1 缇与原始零值的绘制原点相同，但前者的避让从正文起点之后开始。
        for (String side : List.of("center", "left", "right")) {
            for (int offset : List.of(0, 1)) {
                String anchor = "w:vertAnchor=\"text\" w:tblpY=\"" + offset
                        + "\" w:leftFromText=\"180\" w:rightFromText=\"180\"";
                boolean both = side.equals("center");
                String box = table.formatted(side, anchor, both ? 2600 : 3040, row(height, para("T")));
                for (String word : List.of("Q", "QRRRRRRR")) {
                    try (var file = docs.pdf(DocxDocument.open(docs.input(box + spaced.formatted(160, word),
                            "", settings, Map.of("word/settings.xml", old), paper, STYLES)))) {
                        var y = positions(file, true);
                        float expected = both && offset == 0 ? 8 : 0;
                        if (both && word.length() > 1) expected += offset == 0 ? 40 : 36;
                        require(Math.abs(y.get("Q") - y.get("T") - expected) < .15
                                        && text(file, 1).replace("T", "").equals(word),
                                "旧版侧文应按可选行带保留首词、段前距和余文 " + side + offset + word + y);
                    }
                }
            }
        }
        // 固定表已从行流移除。后表回看 M 时，P 的段后距不能折抵 M 的段前距，
        // M 的文字虽已低于前表，段前距仍与它相交。无表对照仍按相邻段距取大。
        for (String placement : List.of("", "w:tblpY=\"1\"", "w:tblpYSpec=\"top\"", "w:tblpY=\"1700\"")) {
            String first = placement.isEmpty() ? "" : table.formatted("left", "w:vertAnchor=\"margin\" " + placement,
                    1200, row(height, para("A")));
            String body = spaced.formatted(120, "P") + first + spaced.formatted(120, "M") + second
                    + spaced.formatted(160, "Q") + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, Map.of("word/settings.xml", MODERN),
                    paper, STYLES)))) {
                var y = positions(file, true);
                var x = positions(file);
                require(Math.abs(y.get("M") - y.get("P") - (first.isEmpty() ? 24 : 30)) < .1
                        && Math.abs(y.get("B") - y.get("M") - 24) < .1
                        && Math.abs(y.get("Q") - y.get("B") - 8) < .1
                        && Math.abs(x.get("P") - x.get("M")) < .1,
                        "预放或组合浮表不应改变原段关系及段前避让 " + placement + x + y);
            }
        }
        // 版心 2880 缇，表前已用 781 缇，第三行差一缇移页。表侧短词免段前距，
        // 新版长词须整行退到表下并恢复 8 磅。旧版可拆词，首行仍和末片齐顶。
        String lead = "<w:p><w:pPr><w:spacing w:line=\"541\" w:lineRule=\"exact\"/></w:pPr><w:r><w:t>H</w:t></w:r></w:p>";
        String rows = row(height, para("A")) + row(height, para("B")) + row(height, para("C"));
        String tail = table.formatted("left", "w:vertAnchor=\"text\" w:tblpY=\"0\" w:bottomFromText=\"180\"", 3300, rows);
        for (var version : List.of(old, MODERN)) {
            for (String word : List.of("Q", "QRSTUVW")) {
                String body = lead + para("P") + tail + spaced.formatted(160, word) + para("Z");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, Map.of("word/settings.xml", version),
                        paper, STYLES)))) {
                    var y = positions(file, true, 2);
                    float expected = version == MODERN && word.length() > 1 ? 52 : 0;
                    require(file.getNumberOfPages() == 2 && text(file, 1).contains("B") && y.containsKey("C")
                            && Math.abs(y.get("Q") - y.get("C") - expected) < .1,
                            "浮表末片须根据首行实际位置结算段前距 " + word + y);
                }
            }
        }
        // 正向文字锚点的下环绕距离只推进正文，不把首段的同页关系交给浮表。
        // 2880 - 360 - 120 - 160 - 240 - 1 = 1999，超过一缇时表仍留在原页。
        for (int size : new int[]{1999, 2000, 2001}) {
            for (boolean keep : new boolean[]{false, true}) {
                String full = table.formatted("left", "w:vertAnchor=\"text\" w:tblpY=\"1\" w:bottomFromText=\"120\"",
                        3840, row(height.replace("700", Integer.toString(size)), para("A")));
                String q = spaced.formatted(160, "Q").replace("after=\"240\"", "after=\"120\"");
                if (keep) q = q.replace("<w:pPr>", "<w:pPr><w:keepNext/>");
                String body = lead.replace("541", "360") + full + q
                        + spaced.formatted(120, "Z").replace("after=\"240\"", "after=\"0\"");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings,
                        Map.of("word/settings.xml", MODERN), paper, STYLES)))) {
                    var first = positions(file, true, 1);
                    require(file.getNumberOfPages() == 2 && first.containsKey("A")
                            && first.containsKey("Q") == (size == 1999 && !keep) && text(file, 2).contains("Z"),
                            "浮表后段的环绕距离和同页关系 " + size + " keep=" + keep + first);
                }
            }
        }
    }

    private void floatingRowCuts() throws IOException {
        String paper = PAGE.replace("2400", "5200").replace("\"240\"", "\"360\"");
        String styles = STYLES.replace("line=\"240\"", "line=\"260\"");
        String settings = rel("c", "settings", "settings.xml");
        byte[] old = new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8);
        String anchor = """
                <w:tblpPr w:leftFromText="180" w:rightFromText="180" w:vertAnchor="text"
                  w:horzAnchor="margin" w:tblpX="108" w:tblpY="73"/>
                """;
        // 4480 缇正文减去 6 行前文、浮表偏移和 2 行表头，本行首片可用 2327 缇。
        record Cut(boolean floating, boolean modern, boolean cantSplit, int minimum, int accepted) {}
        for (var cut : List.of(new Cut(true, true, true, 2326, 8), new Cut(true, true, true, 2327, 8),
                new Cut(true, true, true, 2328, 0), new Cut(false, true, true, 1040, 0),
                new Cut(true, false, true, 1040, 0), new Cut(true, false, false, 1040, 8))) {
            String height = "<w:trHeight w:val=\"" + cut.minimum() + "\"/>";
            String body = para("A").repeat(6) + "<w:tbl><w:tblPr>" + (cut.floating() ? anchor : "")
                    + "<w:tblW w:w=\"4080\" w:type=\"dxa\"/><w:tblLayout w:type=\"fixed\"/></w:tblPr>"
                    + "<w:tblGrid><w:gridCol w:w=\"4080\"/></w:tblGrid>"
                    + row("<w:trHeight w:val=\"520\"/>", para("H").repeat(2))
                    + row((cut.cantSplit() ? "<w:cantSplit/>" : "") + height, para("B").repeat(12))
                    + row("<w:cantSplit/><w:trHeight w:val=\"320\"/>", para("Q")) + "</w:tbl>" + para("Z");
            var parts = Map.of("word/settings.xml", cut.modern() ? MODERN : old);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, paper, styles)))) {
                String first = text(file, 1);
                String last = text(file, file.getNumberOfPages());
                require(file.getNumberOfPages() == 2 && first.equals("AAAAAAHH" + "B".repeat(cut.accepted()))
                        && last.equals("B".repeat(12 - cut.accepted()) + "QZ"),
                        "浮表拆行与最小行高、兼容模式不符 " + cut + " " + first + " / " + last);
            }
        }
        // 4480 缇正文，文字锚点 260 缇加 1 缇避让，两个表头与第一个数据行共 1560 缇。
        // 首行可排而同页组未接纳时，应在新页重试整表，已接纳首片不能重排。
        for (int lead : new int[]{2658, 2659, 2660}) {
            String line = "<w:cantSplit/><w:trHeight w:val=\"520\" w:hRule=\"exact\"/>";
            String body = "<w:p><w:pPr><w:spacing w:lineRule=\"exact\" w:line=\"" + lead
                    + "\"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>"
                    + "<w:tbl><w:tblPr>" + anchor.replace("73", "261")
                    + "<w:tblW w:w=\"4080\" w:type=\"dxa\"/><w:tblLayout w:type=\"fixed\"/></w:tblPr>"
                    + "<w:tblGrid><w:gridCol w:w=\"4080\"/></w:tblGrid>"
                    + row("<w:tblHeader/>" + line, para("H")) + row("<w:tblHeader/>" + line, para("I"))
                    + row(line, para("B")) + row(line, para("Q")) + "</w:tbl>" + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings,
                    Map.of("word/settings.xml", MODERN), paper, styles)))) {
                String one = text(file, 1), two = text(file, 2);
                var pos = positions(file, true, 2);
                boolean cut = lead <= 2659;
                require(file.getNumberOfPages() == 2 && one.equals(cut ? "AHIB" : "A")
                        && two.equals(cut ? "HIQZ" : "HIBQZ")
                        && (cut ? pos.get("Z") > pos.get("Q") : pos.get("Z") < pos.get("H")),
                        "浮表的同页组拒收后应重试整表，已拆片时保留续表 " + lead + " " + one + " / " + two + pos);
            }
        }
    }

    private void floatingTableHead() throws IOException {
        String paper = PAGE.replace("2400", "3840").replace("\"240\"", "\"480\"");
        String settings = rel("c", "settings", "settings.xml");
        byte[] old = new String(MODERN, UTF_8).replace("15", "14").getBytes(UTF_8);
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="margin" w:tblpXSpec="%1$s" w:vertAnchor="margin"
                  w:tblpY="%2$d" w:bottomFromText="180"/><w:tblW w:type="dxa" w:w="%3$d"/>
                  <w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="%3$d"/></w:tblGrid>%4$s</w:tbl>
                """;
        String lead = "<w:p><w:pPr><w:spacing w:line=\"541\" w:lineRule=\"exact\"/></w:pPr><w:r><w:t>H</w:t></w:r></w:p>";
        String height = "<w:cantSplit/><w:trHeight w:val=\"700\" w:hRule=\"exact\"/>";
        String rows = row(height, para("A")) + row(height, para("B")) + row(height, para("C"));
        String right = table.formatted("right", 1, 940, row(height.replace("700", "360"), para("D")))
                .replace("w:bottomFromText=\"180\"", "");
        // H、P 合计 781 缇。正值按 Word 编码减去一缇，782 恰好相切，781 侵入前段一缇。
        // 旧版可回绕窄表首片。新版存在交叠才整体移页，表格自身不能再避让预留区。
        record Head(int encoded, boolean modern, boolean pair, boolean wrap, boolean moved) {}
        for (var test : List.of(new Head(1, false, false, true, false), new Head(1, false, true, true, false),
                new Head(0, false, false, false, false), new Head(781, false, false, true, false),
                new Head(782, false, false, false, false), new Head(781, true, false, false, true),
                new Head(782, true, false, false, false))) {
            String left = table.formatted("left", test.encoded(), 2100, rows);
            String body = lead + (test.pair() ? right : "") + para("P") + left + para("Q");
            var parts = Map.of("word/settings.xml", test.modern() ? MODERN : old);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, parts, paper, STYLES)))) {
                var x = positions(file, false, 1);
                var y = positions(file, true, test.moved() ? 2 : 1);
                float origin = positions(file, true, 1).get("P") - 541 / 20f;
                float expected = origin + (test.encoded() == 0 ? 781 : test.encoded() - 1) / 20f;
                require(file.getNumberOfPages() == 2 && x.containsKey("P") && (x.get("P") > 100) == test.wrap()
                        && x.containsKey("B") != test.moved() && positions(file, true, 2).containsKey("C")
                        && Math.abs(y.get("A") - expected) < .2
                        && (!test.pair() || x.get("H") > 100 && x.get("D") > x.get("P")),
                        "固定浮表首片的预放、撤回或跨页决策与正文冲突 " + test + x + y);
            }
        }
        // 后表既可能由预放提前提交，也可能直接在右侧落下。两者均不推进左表末片旁的正文。
        for (int offset : new int[]{1, 1551}) {
            String other = right.replace("tblpY=\"1\"", "tblpY=\"" + offset + "\"");
            String body = lead + para("P") + table.formatted("left", 1, 2100, rows) + other + para("Q");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, Map.of("word/settings.xml", old),
                    paper, STYLES)))) {
                var x = positions(file, false, 2);
                var y = positions(file, true, 2);
                require(file.getNumberOfPages() == 2 && x.get("Q") > 100 && x.get("Q") < x.get("D")
                        && Math.abs(y.get("Q") - y.get("C")) < .1,
                        "独立右表不应吞没前表末片旁的正文空间 " + offset + x + y);
            }
        }
        // 预放与落位的顺序不应影响绕排。两张右表互换顺序，或右表仅横向相交，正文仍从末片栏顶起排。
        String lower = right.replace("tblpY=\"1\"", "tblpY=\"1551\"");
        String extra = lower.replace(">D<", ">E<");
        for (String pair : List.of(right + extra, extra + right, lower.replace("940", "1741"))) {
            String body = lead + para("P") + table.formatted("left", 1, 2100, rows) + pair + para("Q");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, Map.of("word/settings.xml", old),
                    paper, STYLES)))) {
                var x = positions(file, false, 2);
                var y = positions(file, true, 2);
                require(file.getNumberOfPages() == 2 && x.get("Q") > 100 && x.containsKey("D")
                        && (!pair.contains(">E<") || x.containsKey("E")) && Math.abs(y.get("Q") - y.get("C")) < .1,
                        "相邻浮表必须按实际落位的矩形与末片共同避让 " + x + y);
            }
        }
    }
}

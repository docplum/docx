package org.docplum.docx.checks.pagination;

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
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.endPositions;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.MONO_10;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.paragraphLines;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 脚注尾注、跨栏预留、续排与引用。 */
public record FootnoteChecks(DocxFixtures docs) {
    public void run() throws IOException {
        noteCallBreak();
        notes();
        paragraphFootnoteKeep();
    }

    private void noteCallBreak() throws IOException {
        String links = rel("f", "footnotes", "footnotes.xml") + rel("cfg", "settings", "settings.xml");
        String notes = "<w:footnotes xmlns:w=\"%s\"><w:footnote w:id=\"1\">%s</w:footnote></w:footnotes>"
                .formatted(W, paragraphLines("X", 2, "<w:keepLines/>"));
        var parts = Map.of("word/footnotes.xml", notes.getBytes(UTF_8), "word/settings.xml", MODERN);
        // Courier New 每位略宽于 120 缇。第一张纸只能容纳一行正文与两行不可拆脚注。
        String body = para("P").repeat(4) + """
                <w:p><w:pPr><w:widowControl w:val="0"/><w:ind w:right="%d"/></w:pPr>
                  <w:r><w:t>ABC</w:t></w:r><w:r>%s<w:footnoteReference w:id="1"/></w:r></w:p>
                """;
        for (String label : List.of("1", "10", "")) {
            String style = label.isEmpty() ? "<w:rPr><w:vanish/></w:rPr>" : "";
            String start = label.equals("10") ? "<w:footnotePr><w:numStart w:val=\"10\"/></w:footnotePr>" : "";
            int needed = 360 + label.length() * 120;
            for (int room : label.isEmpty() ? List.of(370) : List.of(370, needed - 1, needed, needed + 1)) {
                var input = docs.input(body.formatted(4320 - room, style), start, links, parts, PAGE, MONO_10);
                try (var file = docs.pdf(DocxDocument.open(input))) {
                    boolean split = room <= needed;
                    String first = text(file, 1), last = text(file, file.getNumberOfPages());
                    require(file.getNumberOfPages() == (split ? 2 : 1)
                                    && first.equals("PPPPABC" + (split ? "" : label + "XX"))
                                    && last.endsWith(label + "XX"),
                            "自动注号与注文本须在同一页 " + label + "/" + room + " " + first + " / " + last);
                    var linksOnPage = file.getPage(split ? 1 : 0).getAnnotations();
                    require(label.isEmpty() ? linksOnPage.isEmpty() : linksOnPage.size() == 1
                                    && Lists.first(linksOnPage) instanceof PDAnnotationLink link
                                    && link.getDestination() instanceof PDPageDestination d
                                    && d.retrievePageNumber() == (split ? 1 : 0),
                            "注号只链接到同页的本注 " + label + "/" + room);
                }
            }
        }
        // 右对齐制表组跳过零宽引用，不能因此给自动注号增加中数间距。
        String tab = """
                <w:p><w:pPr><w:autoSpaceDN w:val="%d"/><w:tabs><w:tab w:val="right" w:pos="3000"/></w:tabs></w:pPr>
                  <w:r><w:tab/><w:t>中</w:t><w:footnoteReference w:id="1"/></w:r></w:p>
                """;
        for (int auto : List.of(0, 1)) {
            var input = docs.input(tab.formatted(auto), "", links, parts, PAGE, MONO_10);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                require(text(file, 1).equals("中1XX") && Math.abs(endPositions(file).get("1") - 162) < .05,
                        "注号未落到右制表位 " + auto + " " + endPositions(file));
            }
        }
    }

    private void paragraphFootnoteKeep() throws IOException {
        String links = rel("f", "footnotes", "footnotes.xml") + rel("cfg", "settings", "settings.xml");
        String notes = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:id="-1" w:type="separator"><w:p><w:pPr><w:spacing w:line="240" w:lineRule="exact"/></w:pPr>
                    <w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1">%s</w:footnote>
                </w:footnotes>
                """.formatted(W, para("N"));
        var settings = new String(MODERN, UTF_8).replace("\"15\"", "\"14\"").replace("</w:settings>",
                "<w:footnotePr><w:footnote w:id=\"-1\"/></w:footnotePr></w:settings>");
        var parts = Map.of("word/footnotes.xml", notes.getBytes(UTF_8), "word/settings.xml", settings.getBytes(UTF_8));
        // 版心 126 磅。标题、两行带注正文、相连三行和分隔线、脚注合计 96 磅。
        String body = """
                <w:p><w:pPr><w:spacing w:lineRule="exact" w:line="%d"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                <w:p><w:pPr><w:keepNext/><w:keepLines/></w:pPr><w:r><w:t>H</w:t></w:r></w:p>
                <w:p><w:pPr>%s%s</w:pPr><w:r><w:t>B</w:t>%s<w:br/><w:t>C</w:t>%s</w:r></w:p>
                """ + paragraphLines("D", 3, "<w:keepLines/>");
        String ref = "<w:footnoteReference w:id=\"1\"/>";
        for (int height : new int[]{599, 600, 601, 960}) for (int variant = 0; variant < 4; variant++) {
            boolean join = variant != 0;
            String xml = body.formatted(height, join ? "<w:keepNext/>" : "", variant == 3 ? "" : "<w:keepLines/>",
                    variant == 2 ? ref : "", variant == 2 ? "" : ref);
            var doc = docs.input(xml, "", links, parts,
                    PAGE.replace("2400", "3000"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                boolean move = join && height > 600;
                String first = text(file, 1);
                require(first.contains("H") != move && first.contains("N") != move
                                && file.getNumberOfPages() == (height > 600 ? 2 : 1)
                                && text(file, move ? 2 : 1).contains(variant == 2 ? "B1C" : "BC1"),
                        "旧版同页链中间引用须参与试排 " + height + " " + variant + " " + first);
            }
        }
        // 旧版同页已放过一条注。末两行中任一行有引用，两行和新注首组在同一断点试放。
        String paired = notes.replace("</w:footnotes>", "<w:footnote w:id=\"2\">"
                + paragraphLines("Z", 2, "<w:widowControl/>") + "</w:footnote></w:footnotes>");
        var pair = Map.of("word/footnotes.xml", paired.getBytes(UTF_8), "word/settings.xml", settings.getBytes(UTF_8));
        String call = "<w:footnoteReference w:id=\"2\"/>";
        String article = "<w:p><w:r><w:t>M</w:t>" + ref + "</w:r></w:p>"
                + "<w:p><w:pPr><w:widowControl/></w:pPr><w:r>"
                + "%s<w:t>X</w:t>%s<w:br/><w:t>Y</w:t>%s</w:r></w:p>";
        String row = "<w:t>A</w:t><w:br/>";
        // 7 行正文、分隔线和 3 行脚注一共 132 磅。
        for (int height : List.of(3119, 3120, 3121)) for (boolean last : List.of(true, false)) {
            var item = docs.input(article.formatted(row.repeat(4), last ? "" : call, last ? call : ""), "", links, pair,
                    PAGE.replace("2400", Integer.toString(height)), STYLES);
            try (var file = docs.pdf(DocxDocument.open(item))) {
                int target = height < 3120 ? 2 : 1;
                String output = text(file, target);
                require(file.getNumberOfPages() == target && output.contains(last ? "XY2" : "X2Y")
                                && output.contains("ZZ") && text(file, 1).contains("AAAA"),
                        "旧版正文段尾和第二条脚注 " + height + " " + last + " " + output);
            }
        }

        // 三行段不能留下孤首，四行段可将末两行移页。关闭孤行控制时可单独移动最后的引用行。
        String extra = notes.replace("</w:footnotes>", "<w:footnote w:id=\"2\">" + para("Z") + "</w:footnote></w:footnotes>");
        var single = Map.of("word/footnotes.xml", extra.getBytes(UTF_8), "word/settings.xml", settings.getBytes(UTF_8));
        for (int prefix : List.of(0, 1, 2)) for (boolean last : List.of(true, false)) {
            var xml = article.formatted(row.repeat(prefix), last ? "" : call, last ? call : "");
            // 两行段前已有一个带注段、分隔线和脚注。余量比单行脚注少 6 磅。
            String paper = PAGE.replace("2400", Integer.toString(1800 + 240 * prefix));
            try (var file = docs.pdf(DocxDocument.open(docs.input(xml, "", links, single, paper, STYLES)))) {
                String first = text(file, 1), second = text(file, 2);
                require(file.getNumberOfPages() == 2 && first.contains("A".repeat(prefix)) && first.contains("N")
                                && (prefix < 2 ? first : second).contains(last ? "XY2" : "X2Y") && second.contains("Z"),
                        "孤行控制和第二条脚注 " + prefix + " " + last + " " + first + " / " + second);
            }
            if (last) {
                var split = xml.replace("<w:widowControl/>", "<w:widowControl w:val=\"0\"/>");
                try (var file = docs.pdf(DocxDocument.open(docs.input(split, "", links, single, paper, STYLES)))) {
                    require(file.getNumberOfPages() == 2 && text(file, 1).contains("X") && text(file, 2).contains("Y2Z"),
                            "允许拆开的续行要给自己的脚注留位 " + prefix);
                }
            }
        }
        // 旧版脚注区只预留一条续注提示。第二个引用在正文末两行，提示高 12 磅，整页需 144 磅。
        var flagged = paired.replace("</w:footnotes>", "<w:footnote w:id=\"9\" w:type=\"continuationNotice\">"
                + para("Next") + "</w:footnote></w:footnotes>");
        var withNotice = settings.replace("</w:footnotePr>", "<w:footnote w:id=\"9\"/></w:footnotePr>");
        var noticeParts = Map.of("word/footnotes.xml", flagged.getBytes(UTF_8),
                "word/settings.xml", withNotice.getBytes(UTF_8));
        for (int height : List.of(3359, 3360, 3361)) {
            var item = docs.input(article.formatted(row.repeat(4), call, ""), "", links, noticeParts,
                    PAGE.replace("2400", Integer.toString(height)), STYLES);
            try (var file = docs.pdf(DocxDocument.open(item))) {
                int target = height < 3360 ? 2 : 1;
                String output = text(file, target);
                require(file.getNumberOfPages() == target && output.contains("X2Y") && output.contains("ZZ")
                                && text(file, 1).contains("N") && !output.contains("Next"),
                        "第二注同页试排重复预留续注提示 " + height + " " + output);
            }
        }

        // 旧版 72 磅版心。正文和已有注占 60 磅，另两行脚注须在下一页或下一栏同排。
        String shortPage = PAGE.replace("2400", "1920");
        String cols = "<w:cols w:num=\"2\" w:space=\"240\"/>";
        String boundary = "<w:sectPr>" + shortPage + cols + "</w:sectPr>";
        String left = article.formatted("", call, "").replace("</w:pPr>", boundary + "</w:pPr>");
        String right = "<w:type w:val=\"nextColumn\"/>" + shortPage;
        try (var file = docs.pdf(DocxDocument.open(docs.input(left + para("T"), cols, links, pair, right, STYLES)))) {
            var x = positions(file, false, 1);
            require(file.getNumberOfPages() == 1 && x.get("Y") == 12f && x.get("N") == 12f
                            && x.get("Z") == 126f && x.get("T") == 126f,
                    "节尾脚注已进入后栏，下一栏分节不能重复推进 " + x);
        }
        String more = paired.replace("</w:footnotes>",
                "<w:footnote w:id=\"3\">" + para("Q") + "</w:footnote></w:footnotes>");
        var triple = new HashMap<>(pair);
        triple.put("word/footnotes.xml", more.getBytes(UTF_8));
        String both = article.formatted("", call, "<w:footnoteReference w:id=\"3\"/>");
        try (var file = docs.pdf(DocxDocument.open(docs.input(both, "", links, triple, shortPage, STYLES)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("M1X2Y3N") && text(file, 2).equals("ZZQ"),
                    "同组内的新引用不能提前结算前一行脚注 " + text(file, 1));
        }
        // 旧版 keepNext 跨段或接表，前缀脚注须与下一段的开头试放。表内新注仍可独自续页。
        // 首段和已有注 36 磅，标题和首行各 12 磅，标题注 24 磅。临界版心为 84 磅。
        String lead = "<w:p><w:r><w:t>M</w:t>" + ref + "</w:r></w:p>";
        String heading = "<w:p><w:pPr><w:keepNext/></w:pPr><w:r><w:t>X</w:t>%s</w:r></w:p>";
        String cell = "<w:p><w:r><w:t>Y</w:t>%s</w:r></w:p>";
        String grid = "<w:tbl><w:tblGrid><w:gridCol w:w=\"1800\"/></w:tblGrid>%s</w:tbl>";
        String third = "<w:footnoteReference w:id=\"3\"/>";
        // 旧版已有一条脚注。五行标题的末行带新注，前缀能否留页取决于真实的段内断点。
        // 含分隔线、首注及新注首组，标题自身刚好占 120 磅，接下一行须 132 磅。
        String longTitle = heading.formatted(call).replace("<w:t>X", row.repeat(4) + "<w:t>X");
        for (int height : List.of(2879, 2880, 2881, 3119, 3120, 3121)) for (boolean whole : List.of(false, true)) {
            String keep = whole ? "<w:keepLines/>" : "<w:widowControl/>";
            String bodyWithCall = lead + longTitle.replace("<w:keepNext/>", "<w:keepNext/>" + keep) + para("Y");
            String paper = PAGE.replace("2400", Integer.toString(height));
            try (var file = docs.pdf(DocxDocument.open(docs.input(bodyWithCall, "", links, pair, paper, STYLES)))) {
                int target = height < 3120 ? 2 : 1;
                String first = text(file, 1), last = text(file, target);
                boolean split = !whole && height < 2880;
                require(file.getNumberOfPages() == target && first.contains("M1") && first.contains("N")
                                && first.chars().filter(c -> c == 'A').count() == (split ? 3 : target == 1 ? 4 : 0)
                                && last.contains((split ? "A" : "AAAA") + "X2Y") && last.contains("ZZ"),
                        "可拆标题的续行须和新注首组共同试放 " + height + " 整段=" + whole + " " + first + " / " + last);
            }
        }
        for (int height : List.of(2159, 2160, 2161)) for (boolean table : List.of(true, false)) {
            for (String column : List.of("", cols)) {
                String following = table ? grid.formatted(row("", cell.formatted(third))) : para("Y");
                String bodyWithNote = lead + heading.formatted(call) + following;
                String paper = PAGE.replace("2400", Integer.toString(height));
                try (var file = docs.pdf(DocxDocument.open(docs.input(bodyWithNote, column, links, triple, paper, STYLES)))) {
                    boolean next = height < 2160;
                    int target = next && column.isEmpty() ? 2 : 1;
                    var x = positions(file, false, target);
                    boolean inRight = next && !column.isEmpty();
                    require(x.keySet().containsAll(List.of("X", "Y", "Z")) && (x.get("X") > 100) == inRight
                                    && (x.get("Y") > 100) == inRight && (x.get("Z") > 100) == inRight
                                    && text(file, 1).contains("N") && (!table || positions(file).containsKey("Q")),
                            "跨段同页和标题脚注 " + height + " 表=" + table + " 右栏=" + inRight + " " + x);
                }
            }
        }
        // 侧绕图移出文字流后，末段的字簇数会减少，正文组仍以同一源段末尾结束。
        // 无图时 96 磅正好容纳 M、X、Y、D、分隔线和 N、Z、Z，第三注 Q 续排。
        String square = rectangle("<wp:wrapSquare wrapText=\"left\"/>", 6, 6, 0)
                .replaceFirst("<wp:posOffset>0</wp:posOffset>", "<wp:posOffset>762000</wp:posOffset>");
        for (String picture : List.of("", square)) for (String column : List.of("", cols)) {
            String together = lead + heading.formatted(call) + "<w:p><w:pPr><w:keepLines/></w:pPr>" + picture
                    + "<w:r><w:t>Y</w:t>" + third + "<w:br/><w:t>D</w:t></w:r></w:p>";
            var item = docs.input(together + para("T"), column, links, triple, PAGE, STYLES);
            try (var file = docs.pdf(DocxDocument.open(item))) {
                int to = column.isEmpty() ? 2 : 1;
                var first = positions(file, false, 1);
                var last = positions(file, false, to);
                var same = first.containsKey("Y") ? first : last;
                require(file.getNumberOfPages() == to && same.containsKey("Y") && same.get("Y").equals(same.get("D"))
                                && text(file, 1).contains("N") && text(file, to).contains("T") && last.containsKey("Q")
                                && (!picture.isEmpty() || first.get("Z") == 12f && last.get("Q") == (to == 2 ? 12f : 126f)),
                        "重排后正文脚注不能提前拆散同段的 Y、D " + first + " / " + last);
            }
        }
        // 左栏首段、分隔线和首注占 36 磅。标题 12 磅，首组脚注 24 磅，
        // 后段原有两行，在左侧窄区重排为三行。组共需 108 磅净高。
        String narrow = square.replace("762000", "444500").replace("<a:srgbClr val=\"126599\"/>",
                "<a:srgbClr val=\"126599\"><a:alpha val=\"50000\"/></a:srgbClr>");
        for (int height : List.of(2639, 2640, 2641)) {
            var bodyWithShape = lead + heading.formatted(call) + "<w:p><w:pPr><w:keepLines/></w:pPr>" + narrow
                    + "<w:r><w:t>Y alpha beta</w:t><w:br/><w:t>D</w:t></w:r></w:p>";
            var item = docs.input(bodyWithShape, cols, links, pair, PAGE.replace("2400", Integer.toString(height)), STYLES);
            try (var file = docs.pdf(DocxDocument.open(item))) {
                var x = positions(file);
                var image = new PDFRenderer(file).renderImage(0);
                float at = height < 2640 ? 126 : 12;
                // 50% 透明度的蓝色块叠画两次会变深，不能只检查像素是否存在。
                int red = image.getRGB(50, 39) >> 16 & 255;
                require(file.getNumberOfPages() == 1 && x.get("X") == at && x.get("Y") == at && x.get("D") == at
                                && x.get("Z") == at && x.get("N") == 12f
                                && red >= 133 && red <= 140
                                && (image.getRGB(164, 27) & 0xffffff) == 0xffffff,
                        "后段侧绕实际断行与标题、脚注共用栏底，已定位的图留在原栏 " + height + " " + red + " " + x);
            }
        }
        // 只有表内的新注时，带引用的首行可随标题留在本页。
        String citedRow = lead + heading.formatted("") + grid.formatted(row("", cell.formatted(call)));
        try (var file = docs.pdf(DocxDocument.open(docs.input(citedRow, "", links, pair, shortPage, STYLES)))) {
            require(text(file, 1).contains("XY2") && text(file, 2).contains("ZZ"), "表内引用不属于标题");
        }

        // 旧版脚注已转到新页。段前分页只要求从该页起排，连续分节从注区之后另起一页。
        String cited = article.formatted("", call, "");
        String after = paragraphLines("T", 1, "<w:pageBreakBefore/>");
        try (var file = docs.pdf(DocxDocument.open(docs.input(cited + after, "", links, pair, shortPage, STYLES)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).contains("X2Y") && text(file, 2).contains("TZZ"),
                    "段前分页不应多留一张只有脚注的页");
        }
        String ending = cited.replace("</w:pPr>", "<w:sectPr>" + shortPage + "</w:sectPr></w:pPr>");
        String continuous = "<w:type w:val=\"continuous\"/>" + shortPage;
        try (var file = docs.pdf(DocxDocument.open(docs.input(ending + para("T"), "", links, pair, continuous, STYLES)))) {
            require(file.getNumberOfPages() == 3 && text(file, 2).equals("ZZ") && text(file, 3).equals("T"),
                    "连续分节与前节续注的归属");
        }

        // 首注与正文余量同上。第二注可拆时，本页恰能容纳 X、Y 和注的第一行。
        var splitParts = new HashMap<>(pair);
        splitParts.put("word/footnotes.xml", paired.replace("<w:widowControl/>",
                "<w:widowControl w:val=\"0\"/>").getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(cited, "", links, splitParts, shortPage, STYLES)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("M1X2YNZ") && text(file, 2).equals("Z"),
                    "组内脚注不能提前占去正文末行 " + text(file, 1));
        }
        // 上一节纸面仍有余量。页底有注时连续节不能落在正文与脚注之间。
        String nextSection = "<w:type w:val=\"continuous\"/>" + PAGE;
        for (boolean withNote : List.of(true, false)) {
            String first = withNote ? lead : para("M");
            String end = paragraphLines("X", 1, "<w:sectPr>" + PAGE + "</w:sectPr>");
            var item = docs.input(first + end + para("T"), "", links, pair, nextSection, STYLES);
            try (var file = docs.pdf(DocxDocument.open(item))) {
                int target = withNote ? 2 : 1;
                require(file.getNumberOfPages() == target && text(file, target).contains("T"),
                        "旧版连续节共页与页底注 " + withNote);
            }
        }

        var mixed = new HashMap<>(pair);
        mixed.put("word/endnotes.xml", ("<w:endnotes xmlns:w=\"" + W + "\"><w:endnote w:id=\"1\">"
                + para("End") + "</w:endnote></w:endnotes>").getBytes(UTF_8));
        String withEnd = article.formatted("", call, "")
                + "<w:p><w:r><w:t>T</w:t><w:endnoteReference w:id=\"1\"/></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(withEnd, "", links + rel("e", "endnotes", "endnotes.xml"),
                mixed, shortPage, STYLES)))) {
            require(text(file, 1).contains("X2Y") && text(file, 2).contains("ZZ")
                            && text(file, file.getNumberOfPages()).contains("End"),
                    "节末的尾注不能打断前面正文与脚注的同页关系");
        }
    }

    private void noteSpaces() throws IOException {
        String first = "<w:p><w:r><w:t>Test</w:t><w:footnoteReference w:id=\"1\"/></w:r></w:p>";
        String notes = """
                <w:footnotes xmlns:w="%s"><w:footnote w:id="1"><w:p>
                 <w:r><w:footnoteRef/></w:r>
                 <w:r><w:t xml:space="preserve"> X Y</w:t></w:r>
                </w:p></w:footnote></w:footnotes>
                """.formatted(W);
        var settings = new String(MODERN, UTF_8).replace("<w:compat>", "<w:compat><w:useFELayout/>");
        var options = settings.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/>");
        String links = rel("f", "footnotes", "footnotes.xml") + rel("settings", "settings", "settings.xml");
        var plain = Map.of("word/footnotes.xml", notes.getBytes(UTF_8), "word/settings.xml", settings.getBytes(UTF_8));
        var balanced = Map.of("word/footnotes.xml", notes.getBytes(UTF_8), "word/settings.xml", options.getBytes(UTF_8));
        try (var a = docs.pdf(DocxDocument.open(docs.input(first, "", links, plain)));
             var b = docs.pdf(DocxDocument.open(docs.input(first, "", links, balanced)))) {
            var left = positions(a);
            var right = positions(b);
            float change = right.get("X") - left.get("X");
            require(change > 1 && Math.abs(right.get("Y") - left.get("Y") - change) < .1,
                    "仅在启用兼容设置时平衡脚注正文开头的空格 " + left + right);
        }
        // 同样式的两条脚注按正文规则折抵间距，声明次序与引用次序相反。
        String both = first.replace("</w:r>", "<w:footnoteReference w:id=\"2\"/></w:r>");
        String notePair = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:id="2"><w:p><w:pPr>%s<w:spacing w:before="240"/></w:pPr>
                    <w:r><w:t>V</w:t></w:r></w:p></w:footnote>
                  <w:footnote w:id="1"><w:p><w:r><w:t>U</w:t></w:r></w:p></w:footnote>
                </w:footnotes>
                """;
        for (String option : List.of("", "<w:contextualSpacing/>")) {
            var pair = Map.of("word/footnotes.xml", notePair.formatted(W, option).getBytes(UTF_8),
                    "word/settings.xml", MODERN);
            try (var file = docs.pdf(DocxDocument.open(docs.input(both, "", links, pair)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("V") - y.get("U") - (option.isEmpty() ? 24 : 12)) < .1,
                        "独立脚注之间同样式段前距 " + option + y);
            }
        }
    }

    private void noteGrid() throws IOException {
        String ref = "<w:p><w:r><w:t>Q</w:t><w:footnoteReference w:id=\"1\"/></w:r></w:p>";
        String foot = """
                <w:footnotes xmlns:w="%s">
                   <w:footnote w:id="1"><w:p><w:pPr>%s<w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                     <w:r><w:t>A</w:t><w:br/><w:t>B</w:t></w:r></w:p></w:footnote>
                </w:footnotes>
                """;
        for (boolean snap : new boolean[]{false, true}) {
            var parts = Map.of("word/footnotes.xml", foot.formatted(W, snap ? "" : "<w:snapToGrid w:val=\"0\"/>").getBytes(UTF_8));
            var doc = docs.input(ref, "<w:docGrid w:type=\"lines\" w:linePitch=\"400\"/>",
                    rel("n", "footnotes", "footnotes.xml"), parts);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                float distance = y.get("B") - y.get("A");
                require(snap ? Math.abs(distance - 20) < .1 : distance > 6 && distance < 18,
                        "脚注正文应按所在节和段落的 snapToGrid 排行，实测 " + distance);
            }
        }
    }

    // 续行遇到第二栏侧绕图。图下能放下真实首片和脚注时，即使图上窗口更高也优先图下。
    private void rowNoteWindows() throws IOException {
        String foot = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:type="separator" w:id="-1"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1"><w:p><w:r><w:footnoteRef/><w:t>q</w:t></w:r></w:p></w:footnote>
                </w:footnotes>
                """.formatted(W);
        String links = rel("n", "footnotes", "footnotes.xml") + rel("c", "settings", "settings.xml");
        String page = PAGE.replace("4800", "9360").replace("2400", "2880");
        String row = "<w:tr>%s<w:tc><w:tcPr><w:tcW w:type=\"dxa\" w:w=\"4140\"/></w:tcPr>%s</w:tc></w:tr>";
        String head = row.formatted("<w:trPr><w:tblHeader/></w:trPr>", para("H"));
        StringBuilder letters = new StringBuilder();
        for (char c : "EFGKLMNOPQRST".toCharArray()) letters.append(para(String.valueOf(c)));
        String shape = rectangle(SQUARE_WRAP, 88, 24, 36)
                .replace("\"column\"", "\"page\"").replace("\"paragraph\"", "\"page\"")
                .replace(">0</wp:posOffset>", ">3048000</wp:posOffset>");
        for (boolean modern : new boolean[]{false, true}) for (int y : List.of(719, 720, 721, 1439, 1440, 1441)) {
            boolean repeat = y == 719 || y == 721;
            float expected = y >= 1439 ? y / 20f + 12 : repeat && modern ? 60 : 48;
            String call = repeat ? "K" : "L";
            String content = letters.toString().replace(">" + call + "</w:t>", ">" + call + "</w:t><w:footnoteReference w:id=\"1\"/>");
            String table = """
                    <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4140"/><w:tblLayout w:type="fixed"/></w:tblPr>
                      <w:tblGrid><w:gridCol w:w="4140"/></w:tblGrid>%s%s</w:tbl>
                    """.formatted(repeat ? head : "", row.formatted("", content));
            String picture = shape.replace("457200", Integer.toString(y * 635));
            String body = para("A").replace("</w:p>", picture + "</w:p>") + para("B") + para("C") + para("D") + table + para("Z");
            var mode = modern ? MODERN : new String(MODERN, UTF_8).replace("\"15\"", "\"14\"").getBytes(UTF_8);
            var parts = Map.of("word/footnotes.xml", foot.getBytes(UTF_8), "word/settings.xml", mode);
            var input = docs.input(body, "<w:cols w:num=\"2\" w:space=\"240\"/>", links, parts, page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var pos = positions(file, true, 1);
                require(file.getNumberOfPages() == 2 && pos.containsKey("q")
                                && Math.abs(pos.get(call) - pos.get("A") - expected) < .2
                                && (y < 1439 || !pos.containsKey("P") && text(file, 2).equals("MNOPQRSTZ")
                                && Math.abs(positions(file, true, 2).get("P") - pos.get("A") - 36) < .2)
                                && (!repeat || Math.abs(pos.get("H") - pos.get("A") - (modern ? 48 : 0)) < .2)
                                && text(file, 2).endsWith("RSTZ"),
                        "图下行片、重复表头和脚注窗口未共同提交 " + modern + "/" + y + " " + pos);
            }
        }
        // 旧版图下只剩一行。可排入 K 但放不下脚注时，正文放图上，注体进下一栏。
        // 少一缇时 K 自身放不下，重复表头也不能独留在前一栏。
        var old = new String(MODERN, UTF_8).replace("\"15\"", "\"14\"").getBytes(UTF_8);
        var files = Map.of("word/footnotes.xml", foot.getBytes(UTF_8), "word/settings.xml", old);
        for (char c : "abcdefgij".toCharArray()) letters.append(para(String.valueOf(c)));
        String content = letters.toString().replace(">K</w:t>", ">K</w:t><w:footnoteReference w:id=\"1\"/>");
        String table = "<w:tbl><w:tblPr><w:tblW w:type=\"dxa\" w:w=\"4140\"/><w:tblLayout w:type=\"fixed\"/></w:tblPr>"
                + "<w:tblGrid><w:gridCol w:w=\"4140\"/></w:tblGrid>" + head + row.formatted("", content) + "</w:tbl>";
        // 共享页底、无注的反例。图下仍能连续容纳表头和两行，不应由更大的图上窗口抢占。
        String plain = table.replace("<w:footnoteReference w:id=\"1\"/>", "");
        String modern = para("A").replace("</w:p>", shape.replace("457200", "914400") + "</w:p>")
                + para("B") + para("C") + para("D") + plain + para("Z");
        var input15 = docs.input(modern, "<w:cols w:num=\"2\" w:space=\"240\"/>", rel("c", "settings", "settings.xml"),
                Map.of("word/settings.xml", MODERN), page, STYLES);
        try (var file = docs.pdf(DocxDocument.open(input15))) {
            var pos = positions(file, true, 1);
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("ABCDHEFGKLHMN")
                            && Math.abs(pos.get("H") - pos.get("A") - 84) < .2
                            && Math.abs(pos.get("M") - pos.get("H") - 12) < .2,
                    "未按图下实际可排首片放置重复表头 " + pos);
        }
        for (int y : List.of(1919, 1920, 1921, 2160)) {
            String picture = shape.replace("457200", Integer.toString(y * 635));
            String body = para("A").replace("</w:p>", picture + "</w:p>") + para("B") + para("C") + para("D") + table + para("Z");
            var input = docs.input(body, "<w:cols w:num=\"2\" w:space=\"240\"/>", links, files, page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                String first = text(file, 1), second = text(file, 2);
                boolean moves = y > 1920;
                require(file.getNumberOfPages() == (moves ? 3 : 2)
                                && first.equals(moves ? "ABCDHEFG" : y == 1920 ? "ABCDHEFGHK1LMNOP" : "ABCDHEFGHK1LMNO")
                                && second.contains("1q") && second.contains("K1") == moves,
                        "旧版侧绕图的表格首片、重复表头及脚注未共同落栏 " + y + " " + first + " / " + second);
                var link = (PDAnnotationLink) Lists.first(file.getPage(moves ? 1 : 0).getAnnotations());
                require(link.getDestination() instanceof PDPageDestination to && to.retrievePageNumber() == 1,
                        "移到下一栏的脚注必须保留目标 " + y);
            }
        }
        // 矩形两旁各有可写区时，旧版不在穿过矩形的位置提交续行。表本身未碰到矩形仍保留。
        record LaneCase(int x, int width, boolean moves) {}
        for (var test : List.of(new LaneCase(5159, 4140, false), new LaneCase(5160, 4140, true),
                new LaneCase(5161, 4140, true), new LaneCase(5400, 1600, true),
                new LaneCase(6600, 1600, false), new LaneCase(6600, 1830, true))) {
            String picture = shape.replace("63500", "0").replace("457200", "1219200")
                    .replace("3048000", Integer.toString(test.x() * 635));
            String body = para("A").replace("</w:p>", picture + "</w:p>") + para("B") + para("C") + para("D")
                    + table.replace("4140", Integer.toString(test.width())) + para("Z");
            var input = docs.input(body, "<w:cols w:num=\"2\" w:space=\"240\"/>", links, files, page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var first = text(file, 1);
                require(file.getNumberOfPages() == (test.moves() ? 3 : 2)
                                && (test.moves() ? first.equals("ABCDHEFG") : first.startsWith("ABCDHEFGHK1"))
                                && (first + text(file, 2)).contains("1q"),
                        "旧版分栏没有按本行与两侧可写区的实际关系避让 " + test + " " + first);
            }
        }
        // 下方窗口只有一行。两图中间能排下表头和首行时取中间，否则回到第一幅图上。
        for (int room : List.of(479, 480, 481)) {
            String square = shape.replace("63500", "0");
            String two = square.replace("457200", "609600") + square.replace("457200", Integer.toString((1440 + room) * 635));
            String body = para("A").replace("</w:p>", two + "</w:p>") + para("B") + para("C") + para("D") + plain + para("Z");
            var input = docs.input(body, "<w:cols w:num=\"2\" w:space=\"240\"/>", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var pos = positions(file, true, 1);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals(room < 480 ? "ABCDHEFGKLHMN" : "ABCDHEFGKLHM")
                                && Math.abs(pos.get("H") - pos.get("A") - (room < 480 ? 0 : 60)) < .2
                                && Math.abs(pos.get("M") - pos.get("H") - 12) < .2,
                        "连续两图之间放不下首片时，不能漏掉更早的合法窗口 " + room + " " + pos);
            }
        }
    }

    private void noteColumns() throws IOException {
        rowNoteWindows();
        String ref = "<w:p><w:r><w:t>Q</w:t><w:footnoteReference w:id=\"1\"/></w:r></w:p>";
        String foot = """
                <w:footnotes xmlns:w="%s"><w:footnote w:id="1">
                  <w:p><w:pPr><w:spacing w:line="360" w:lineRule="exact"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                  %s%s
                </w:footnote></w:footnotes>
                """.formatted(W, para("B"), para("C"));
        var parts = Map.of("word/footnotes.xml", foot.getBytes(UTF_8), "word/settings.xml", MODERN);
        String links = rel("n", "footnotes", "footnotes.xml") + rel("c", "settings", "settings.xml");
        String cols = "<w:cols w:num=\"2\" w:space=\"240\"/>";
        // 两栏各八行。第二个引用仍只占一行注，第三个引用才会把可排正文从六行减为五行。
        String numbered = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:id="1">%s</w:footnote>
                  <w:footnote w:id="2">%s</w:footnote>
                  <w:footnote w:id="3">%s</w:footnote>
                </w:footnotes>
                """.formatted(W, para("X"), para("Y"), para("Z"));
        var grouped = Map.of("word/footnotes.xml", numbered.getBytes(UTF_8), "word/settings.xml", MODERN);
        for (boolean third : new boolean[]{false, true}) {
            String calls = para("P").repeat(3) + para("A") + ref.replace("Q", "B") + para("C") + para("D")
                    + ref.replace("Q", "E").replace("id=\"1\"", "id=\"2\"") + para("F")
                    + (third ? ref.replace("Q", "G").replace("id=\"1\"", "id=\"3\"") : para("G"));
            try (var file = docs.pdf(DocxDocument.open(docs.input(calls, cols, links, grouped)))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && x.get("B") == 12f && (x.get("C") == 126f) == third
                                && x.get("G") == 126f && x.containsKey("Z") == third
                                && file.getPage(0).getAnnotations().size() == (third ? 3 : 2),
                        "多栏共享注区应预留到最晚收窄栏底的引用 " + third + " " + x);
            }
        }
        // B 上的注使 D 去下页或右栏。图按 D 所在行定位，不能先占住原栏的注区。
        String anchored = rectangle(SQUARE_WRAP, 10, 12, 0)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"line\"")
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>914400");
        String paragraph = """
                <w:p><w:pPr><w:widowControl w:val="0"/></w:pPr>
                  <w:r><w:t>A</w:t><w:br/><w:t>B</w:t><w:footnoteReference w:id="1"/><w:br/><w:t>C</w:t><w:br/></w:r>
                  %s<w:r><w:t>D</w:t><w:br/><w:t>E</w:t><w:br/><w:t>F</w:t></w:r>
                </w:p>
                """.formatted(anchored);
        for (String column : List.of("", cols)) {
            var item = docs.input(para("P").repeat(3) + paragraph, column, links, grouped);
            try (var file = docs.pdf(DocxDocument.open(item))) {
                int page = column.isEmpty() ? 2 : 1;
                var picture = new PDFRenderer(file);
                var original = picture.renderImage(0);
                var actual = page == 1 ? original : picture.renderImage(1);
                int left = column.isEmpty() ? 12 : 126;
                require(file.getNumberOfPages() == page && positions(file, false, page).get("D") == left
                                && (actual.getRGB(left + 76, 18) & 0xffffff) == 0x126599
                                && (original.getRGB(88, 90) & 0xffffff) == 0xffffff
                                && file.getPage(0).getAnnotations().size() == 1 && text(file, 1).contains("X"),
                        "提前放图遗漏了同一段的脚注 " + column);
            }
        }
        // 栏高 300 磅，首段 200 磅，三处正文引用。两栏分别按 200 磅均分后，连续节 T 仍能留在本页。
        String paper = """
                <w:pgSz w:w="14300" w:h="8000"/>
                <w:pgMar w:left="1000" w:right="1000" w:top="1000" w:bottom="1000"/>
                """;
        String lineFigure = rectangle(SQUARE_WRAP, 30, 25, 0)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"line\"")
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>2794000");
        String segment = """
                <w:p><w:pPr><w:spacing w:line="4000" w:lineRule="exact"/></w:pPr><w:r><w:t>P</w:t></w:r></w:p>
                <w:p><w:pPr><w:widowControl w:val="0"/><w:spacing w:line="400" w:lineRule="exact"/></w:pPr>
                  <w:r><w:t>A</w:t><w:br/><w:t>B</w:t><w:footnoteReference w:id="1"/><w:br/><w:t>C</w:t><w:br/>
                    <w:t>D</w:t><w:br/><w:t>E</w:t><w:footnoteReference w:id="2"/><w:br/></w:r>
                  %s<w:r><w:t>F</w:t><w:br/><w:t>G</w:t><w:footnoteReference w:id="3"/><w:br/>
                    <w:t>H</w:t><w:br/><w:t>I</w:t><w:br/><w:t>J</w:t></w:r>
                </w:p>
                <w:p><w:pPr><w:spacing w:line="300" w:lineRule="exact"/></w:pPr><w:r><w:t>O</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:line="100" w:lineRule="exact"/><w:sectPr>
                  %s<w:cols w:num="2" w:space="300"/></w:sectPr></w:pPr></w:p>
                <w:p><w:pPr><w:spacing w:line="300" w:lineRule="exact"/></w:pPr><w:r><w:t>T</w:t></w:r></w:p>
                """.formatted(lineFigure, paper);
        String exact = numbered.replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\"400\" w:lineRule=\"exact\"/></w:pPr>");
        var appended = Map.of("word/footnotes.xml", exact.getBytes(UTF_8), "word/settings.xml", MODERN);
        String continuous = "<w:type w:val=\"continuous\"/>" + paper;
        try (var file = docs.pdf(DocxDocument.open(docs.input(segment, "", links, appended, continuous, STYLES)))) {
            var x = positions(file);
            require(file.getNumberOfPages() == 1 && x.get("A") == 365f && x.get("T") == 50f
                            && file.getPage(0).getAnnotations().size() == 3
                            && (new PDFRenderer(file).renderImage(0).getRGB(590, 155) & 0xffffff) == 0x126599,
                    "含脚注正文的连续节未按均栏重算随行图位置 " + x);
        }
        // 另让 F 行由 300 磅缩至两侧合计 195 磅。图不挡后段，但该行折返会增加正文占高。
        String wide = rectangle(SQUARE_WRAP, 100, 25, 0)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"line\"")
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>1270000");
        String flowing = segment.replaceFirst("4000", "4600").replace(lineFigure, wide)
                .replace("<w:footnoteReference w:id=\"2\"/>", "").replace("<w:footnoteReference w:id=\"3\"/>", "")
                .replace(">F<", ">F" + " abc def".repeat(10) + "<");
        try (var file = docs.pdf(DocxDocument.open(docs.input(flowing, "", links, appended, continuous, STYLES)))) {
            var x = positions(file);
            require(file.getNumberOfPages() == 1 && x.get("A") == 365f && x.get("T") == 50f
                            && positions(file, true).get("G") - positions(file, true).get("F") == 40f
                            && file.getPage(0).getAnnotations().size() == 1
                            && (new PDFRenderer(file).renderImage(0).getRGB(470, 155) & 0xffffff) == 0x126599,
                    "均栏试排没有使用图形环绕后的断点 " + x);
        }
        String bottom = "<w:footnotePr><w:pos w:val=\"beneathText\"/></w:footnotePr>";
        for (boolean beneath : new boolean[]{false, true}) {
            String body = ref + para("T").repeat(beneath ? 1 : 9);
            var document = DocxDocument.open(docs.input(body, (beneath ? bottom : "") + cols, links, parts));
            try (var file = docs.pdf(document)) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("B") - x.get("A") - 114) < .1
                                && x.get("C").equals(x.get("B")) && Math.abs(y.get("C") - y.get("B") - 12) < .1
                                && (beneath ? y.get("C") < 78 : y.get("C") > 95) && y.get("B") > y.get("T"),
                        "脚注应随正文两栏按实际行高分为一行和两行，只预留最高栏与分隔线的高度 " + x + y);
            }
        }
        String override = "<w15:footnoteColumns xmlns:w15=\"http://schemas.microsoft.com/office/word/2012/wordml\" w:val=\"1\"/>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(ref, cols + override, links, parts)))) {
            var x = positions(file);
            var y = positions(file, true);
            require(x.get("A").equals(x.get("C")) && y.get("C") > y.get("A") + 22,
                    "明示的单栏脚注应优先于正文分栏 " + x + y);
        }
        String split = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:type="separator" w:id="-1"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1">%s</w:footnote>
                </w:footnotes>
                """;
        // 全页宽 490.5 磅。前三段分隔线各 144 磅，第四段用余宽，第五段才另占一行。
        String notePage = """
                <w:pgSz w:w="11410" w:h="5808"/>
                <w:pgMar w:top="800" w:bottom="800" w:left="800" w:right="800"/>
                """;
        String line = "<w:p><w:pPr><w:spacing w:line=\"300\" w:lineRule=\"exact\"/></w:pPr>";
        var settings = new String(MODERN, UTF_8).replace("<w:compat>",
                "<w:footnotePr><w:footnote w:id=\"-1\"/></w:footnotePr><w:compat>").getBytes(UTF_8);
        for (int count : List.of(1, 4, 5)) {
            String sep = split.formatted(W, para("A") + para("B") + para("C"))
                    .replace("<w:separator/>", "<w:separator/>".repeat(count)).replace("<w:p>", line);
            var files = Map.of("word/footnotes.xml", sep.getBytes(UTF_8), "word/settings.xml", settings);
            String pic = count == 4 ? rectangle(SQUARE_WRAP, 70, 24, 42)
                    .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"topMargin\"") : "";
            String rows = para("P").repeat(9) + para("H") + para("I") + para("P").repeat(3)
                    + ref + para("T") + para("T").replace("<w:p>", "<w:p>" + pic) + para("T");
            var source = docs.input(rows.replace("<w:p>", line), cols + override, links, files, notePage, STYLES);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && (count == 5 ? x.get("H") > 280 : x.get("H") < 50)
                                && x.get("I") > (count == 4 ? 360 : 280) && x.get("Q") > 280 && x.get("A") < 50,
                        "双栏正文须为最后一栏引用的单栏脚注预留实际行数 " + count + x);
            }
        }
        // 一页共八行。脚注分隔线和两栏各四行占五行，正文两栏各可用三行。
        String notes = split.formatted(W, para("N").repeat(7) + para("X") + para("Y"));
        var carry = Map.of("word/footnotes.xml", notes.getBytes(UTF_8), "word/settings.xml", MODERN);
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("P").repeat(4) + ref + para("T"), cols, links, carry)))) {
            var first = positions(file, false, 1);
            var second = positions(file, false, 2);
            require(file.getNumberOfPages() == 2 && first.get("Q") > 120 && first.get("Q").equals(first.get("T"))
                            && first.containsKey("X") && !first.containsKey("Y") && second.containsKey("Y")
                            && !second.containsKey("T") && !second.containsKey("X"),
                    "先给长脚注分栏留位，末栏的正文仍能填满。只有剩下的脚注行进入续页 " + first + second);
        }
        String one = """
                <w:p><w:pPr><w:widowControl/></w:pPr><w:r><w:t>A</w:t><w:br/><w:t>B</w:t><w:br/>
                <w:t>C</w:t><w:br/><w:t>D</w:t><w:br/><w:t>E</w:t></w:r></w:p>
                """;
        var widow = Map.of("word/footnotes.xml", split.formatted(W, one).getBytes(UTF_8), "word/settings.xml", MODERN);
        try (var file = docs.pdf(DocxDocument.open(docs.input(ref, "<w:cols w:num=\"3\" w:space=\"240\"/>", links, widow)))) {
            var x = positions(file);
            require(x.get("C").equals(x.get("A")) && x.get("D") > x.get("C") && x.get("E").equals(x.get("D")),
                    "启用孤行控制的五行脚注应排成三行和两行，不能将中间一行单独排在一栏 " + x);
        }
        var old = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"14\"").getBytes(UTF_8);
        String both = split.formatted(W, para("A")).replace("</w:footnotes>",
                "<w:footnote w:id=\"2\">" + para("B") + "</w:footnote></w:footnotes>");
        String second = ref.replace("w:id=\"1\"", "w:id=\"2\"");
        String next = "<w:p><w:r><w:br w:type=\"column\"/></w:r></w:p>";
        var legacy = Map.of("word/footnotes.xml", both.getBytes(UTF_8), "word/settings.xml", old);
        try (var file = docs.pdf(DocxDocument.open(docs.input(ref + next + second + para("T"), bottom + cols, links, legacy)))) {
            var x = positions(file);
            var y = positions(file, true);
            require(file.getNumberOfPages() == 1 && Math.abs(x.get("B") - x.get("A") - 114) < .1
                            && y.get("B") > y.get("A") + 10 && y.get("B") > y.get("T"),
                    "旧版两栏各保留分隔线和栏下脚注，后栏正文不应把前栏脚注推低 " + x + y);
        }
    }

    private void noteColumnContinuations() throws IOException {
        String links = rel("n", "footnotes", "footnotes.xml") + rel("c", "settings", "settings.xml");
        String cols = "<w:cols w:num=\"2\" w:space=\"240\"/>";
        String note = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:type="separator" w:id="-1">%s</w:footnote>
                  <w:footnote w:type="continuationSeparator" w:id="0">%s</w:footnote>
                  <w:footnote w:id="1">%s</w:footnote><w:footnote w:id="2">%s</w:footnote>
                </w:footnotes>
                """;
        var settings = new String(MODERN, UTF_8).replace("<w:compat>",
                "<w:footnotePr><w:footnote w:id=\"-1\"/><w:footnote w:id=\"0\"/></w:footnotePr><w:compat>");
        String old = settings.replace("w:val=\"15\"", "w:val=\"14\"");
        String first = "<w:p><w:r><w:t>A</w:t><w:footnoteReference w:id=\"1\"/></w:r></w:p>";
        String second = "<w:r><w:t>B</w:t><w:footnoteReference w:id=\"2\"/></w:r>";
        var parts = Map.of("word/footnotes.xml", note.formatted(W, para("L"), para("M"), para("X"), para("Y")).getBytes(UTF_8),
                "word/settings.xml", old.getBytes(UTF_8));
        // 正文 60 磅加分隔段和两条脚注刚好 96 磅。超出一缇后仅注 2 和后续正文入右栏。
        for (int pitch : List.of(719, 720, 721)) {
            String head = first + paragraphLines("H", 1, "<w:spacing w:line=\"" + pitch + "\" w:lineRule=\"exact\"/>");
            String end = "<w:p>" + second + "</w:p>" + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(head + end, cols, links, parts)))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && x.get("B") < 20 && x.get("X") < 20 && x.get("Z") > 120
                                && (pitch > 720 ? x.get("Y") > 120 && x.get("M") > 120 : x.get("Y") < 20 && !x.containsKey("M"))
                                && file.getPage(0).getAnnotations().size() == 2,
                        "旧版续注应先占余栏，不能挤走引用或重复断页 " + pitch + " " + x);
            }
            if (pitch != 721) continue;
            for (String cut : List.of("column", "page")) {
                String same = "<w:p>" + second + "<w:r><w:br w:type=\"" + cut + "\"/><w:t>Z</w:t></w:r></w:p>";
                try (var file = docs.pdf(DocxDocument.open(docs.input(head + same, cols, links, parts)))) {
                    var x = positions(file);
                    require(file.getNumberOfPages() == 1 && x.get("Z") > 120 && x.get("Y") > 120,
                            "引用行自身的断点由续栏结算一次 " + cut + " " + x);
                }
            }
            try (var file = docs.pdf(DocxDocument.open(docs.input(head + end, "", links, parts)))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).contains("B")
                                && text(file, 2).contains("Y") && text(file, 2).contains("Z"),
                        "没有余栏时续注与正文才翻页");
            }
        }
        // 新引用换页后，前注可能仍有未排完的不可拆组。普通正文可利用余栏，新注不得覆盖旧后缀。
        String longNote = paragraphLines("Q", 4, "<w:keepLines/>").repeat(6);
        var three = note.formatted(W, para("L"), para("M"), para("X"), longNote)
                .replace("</w:footnotes>", "<w:footnote w:id=\"3\">" + para("Y") + "</w:footnote></w:footnotes>");
        var keep = Map.of("word/footnotes.xml", three.getBytes(UTF_8), "word/settings.xml", settings.getBytes(UTF_8));
        String third = "<w:p><w:r><w:t>Z</w:t><w:footnoteReference w:id=\"3\"/></w:r></w:p>";
        for (String grid : List.of(cols, "<w:cols w:num=\"2\" w:equalWidth=\"0\"><w:col w:w=\"1200\" w:space=\"240\"/>"
                + "<w:col w:w=\"2880\"/></w:cols>")) {
            try (var file = docs.pdf(DocxDocument.open(docs.input(first + "<w:p>" + second + "</w:p>" + third, grid, links, keep)))) {
                var output = new StringBuilder();
                int calls = 0;
                for (int n = 1; n <= file.getNumberOfPages(); n++) {
                    output.append(text(file, n));
                    calls += file.getPage(n - 1).getAnnotations().size();
                }
                require(output.chars().filter(c -> c == 'Q').count() == 24 && calls == 3
                                && output.indexOf("Y") > output.lastIndexOf("Q"),
                        "已有续注时接纳下一处引用丢失内容或乱序 " + output + " " + calls);
            }
        }
        // 同一段的后缀要从已消费的字簇开始，不得将第一栏的固定行宽带到后栏。
        String letters = "CDEFGHIJKLMNOPQRSTUV";
        String content = para(letters).replace("<w:p>", "<w:p><w:pPr><w:widowControl w:val=\"0\"/></w:pPr>");
        var modern = Map.of("word/footnotes.xml", note.formatted(W, para("L"), para("M"), content, para("W")).getBytes(UTF_8),
                "word/settings.xml", settings.getBytes(UTF_8));
        for (int left : List.of(960, 3120)) {
            String unequal = "<w:cols w:equalWidth=\"0\" w:num=\"2\"><w:col w:w=\"" + left
                    + "\" w:space=\"240\"/><w:col w:w=\"" + (4080 - left) + "\"/></w:cols>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(first, unequal, links, modern)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && x.get("C") < 20 && Math.abs(y.get("C") - y.get("V")) < .01
                                && (left == 960 ? x.get("V") > 100 : x.get("V") < 160)
                                && text(file, 1).contains(letters) && file.getPage(0).getAnnotations().size() == 1,
                        "脚注在各栏按实际宽度独立断行，保留文字顺序及注首链接 " + left + " " + x + y);
            }
        }
    }

    private void notes() throws IOException {
        noteColumns();
        noteColumnContinuations();
        noteSpaces();
        noteGrid();
        String body = """
                <w:p><w:r><w:t>Marker</w:t><w:footnoteReference w:id="7"/></w:r>
                  <w:r><w:t>End</w:t><w:endnoteReference w:id="18"/></w:r></w:p>
                """;
        String f = """
                <w:footnotes xmlns:w="%s"><w:footnote w:id="7">
                <w:p><w:r><w:footnoteRef/><w:t>Footnote</w:t></w:r></w:p>
                </w:footnote></w:footnotes>
                """.formatted(W);
        String e = """
                <w:endnotes xmlns:w="%s"><w:endnote w:id="18">
                <w:p><w:r><w:endnoteRef/><w:t>Endnote</w:t></w:r></w:p>
                </w:endnote></w:endnotes>
                """.formatted(W);
        var links = rel("f", "footnotes", "footnotes.xml") + rel("e", "endnotes", "endnotes.xml");
        var breaks = DocxDocument.open(docs.input(body, "", links,
                Map.of("word/footnotes.xml", f.replace("</w:t>", "</w:t><w:br w:type=\"page\"/><w:t>AfterF</w:t>").getBytes(UTF_8),
                       "word/endnotes.xml", e.replace("</w:t>", "</w:t><w:br w:type=\"column\"/><w:t>AfterE</w:t>").getBytes(UTF_8))));
        try (var file = docs.pdf(breaks)) {
            var result = text(file, 1);
            require(file.getNumberOfPages() == 1 && result.contains("FootnoteAfterF") && result.contains("EndnoteAfterE"),
                    "注释内的分页和分栏应断行并保留其后文字 " + result);
        }
        var doc = DocxDocument.open(docs.input(para("Preface").repeat(6) + body, "", links,
                Map.of("word/footnotes.xml", f.getBytes(UTF_8), "word/endnotes.xml", e.getBytes(UTF_8))));
        try (var file = docs.pdf(doc)) {
            var visible = text(file, 2);
            require(file.getNumberOfPages() == 2 && !text(file, 1).contains("Marker")
                    && visible.contains("Marker1Endi") && visible.contains("1Footnote") && visible.contains("iEndnote"),
                    "注释内容、编号或分页错误 " + visible);
            long linked = 0;
            for (var link : file.getPage(1).getAnnotations()) {
                if (link instanceof PDAnnotationLink a && a.getDestination() != null) linked++;
            }
            require(linked == 2, "注释跳转目标未解析");
        }
        String hidden = """
                <w:p><w:r><w:t>Lead</w:t></w:r>
                <w:r><w:rPr><w:vanish/></w:rPr><w:footnoteReference w:id="7" w:customMarkFollows="1"/><w:t>*</w:t>
                <w:endnoteReference w:id="18"/><w:t>UNPRINTED</w:t></w:r>
                <w:r><w:t>Tail</w:t><w:endnoteReference w:id="19"/></w:r></w:p>
                """;
        var ends = e.replace("</w:endnotes>", """
                <w:endnote w:id="19"><w:p><w:r><w:endnoteRef/><w:t>Next</w:t></w:r></w:p></w:endnote></w:endnotes>
                """);
        var linkedNotes = DocxDocument.open(docs.input(hidden, "", links,
                Map.of("word/footnotes.xml", f.getBytes(UTF_8), "word/endnotes.xml", ends.getBytes(UTF_8))));
        try (var file = docs.pdf(linkedNotes)) {
            var printed = text(file, 1);
            require(printed.contains("LeadTailii") && printed.contains("Footnote") && printed.contains("iEndnote")
                            && printed.contains("iiNext") && !printed.contains("*") && !printed.contains("UNPRINTED"),
                    "引用处隐藏标记仍需排入注释并计数 " + printed);
        }
    }
}

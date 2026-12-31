package org.docplum.docx.checks.wrapping;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.IOException;
import java.util.List;
import java.util.Map;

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

/** 跨栏投影、已排前栏和连续节图片。 */
public record ColumnAnchorChecks(DocxFixtures docs) {
    public void run() throws IOException {
        fixedWrapColumns();
        headerFrameColumns();
        columnPictures(SQUARE_WRAP);
        leadingColumnIndent();
    }

    private void headerFrameColumns() throws IOException {
        // 两栏各宽 112 磅，高 120 磅。八行正文后续接单栏 S。页眉图文框与左栏起点相同。
        String paper = """
                <w:pgSz w:w="6000" w:h="5600"/>
                <w:pgMar w:left="600" w:right="600" w:top="1600" w:bottom="1600" w:header="300" w:footer="300"/>
                """;
        String section = "<w:headerReference w:type=\"default\" r:id=\"h\"/>" + paper + "<w:cols w:num=\"2\" w:space=\"320\"/>";
        String body = para("A") + para("B") + para("C") + para("D") + para("E") + para("F") + para("G")
                + para("H").replace("<w:p>", "<w:p><w:pPr><w:sectPr>" + section + "</w:sectPr></w:pPr>") + para("S");
        String rels = rel("cfg", "settings", "settings.xml") + rel("h", "header", "header.xml");
        String frame = """
                <w:p><w:pPr><w:framePr w:w="%d" w:h="%d" w:hRule="exact" w:wrap="%s"
                w:hAnchor="page" w:vAnchor="page" w:x="600" w:y="1600"/></w:pPr><w:r><w:t>X</w:t></w:r></w:p>
                """;
        for (String wrap : List.of("around", "notBeside", "none")) {
            for (int width : wrap.equals("around") ? List.of(1120, 2240) : List.of(2240)) {
                boolean left = wrap.equals("around") && width == 2240;
                boolean both = wrap.equals("notBeside");
                for (int h : left ? List.of(479, 480, 481) : List.of(480)) {
                    String header = "<w:hdr xmlns:w=\"" + W + "\">" + para("U") + frame.formatted(width, h, wrap)
                            + para("Q") + "</w:hdr>";
                    var parts = Map.of("word/settings.xml", MODERN, "word/header.xml", header.getBytes(UTF_8));
                    var input = docs.input(body, "<w:type w:val=\"continuous\"/>", rels, parts, paper, STYLES);
                    try (var file = docs.pdf(DocxDocument.open(input))) {
                        var x = positions(file);
                        var y = positions(file, true);
                        require(file.getNumberOfPages() == 1 && text(file, 1).equals("UXQABCDEFGHS")
                                        && Math.abs(x.get("A") - (width == 1120 ? 86 : 30)) < .1f
                                        && Math.abs(x.get("D") - (left ? 158 : 30)) < .1f && Math.abs(x.get("E") - 158) < .1f
                                        && Math.abs(y.get("A") - y.get("X") - (left || both ? h / 20f : 0)) < .1f
                                        && Math.abs(y.get("S") - y.get("X") - (both ? 72 : left ? 60 : 48)) < .1f,
                                "均栏和正文应使用相同的页眉绕排区 " + wrap + " " + width + " " + h + " " + x + " " + y);
                    }
                }
            }
        }
    }

    private void continuousPictureColumns(String square) throws IOException {
        String paper = """
                <w:pgSz w:w="6480" w:h="4800"/>
                <w:pgMar w:top="360" w:bottom="360" w:left="360" w:right="360" w:header="240" w:footer="240"/>
                """;
        String type = "<w:type w:val=\"continuous\"/>";
        String two = "<w:cols w:num=\"2\" w:space=\"240\"/>";
        String end = "<w:pPr><w:sectPr>" + type + paper + "%s</w:sectPr></w:pPr>";
        String rels = rel("cfg", "settings", "settings.xml");
        var settings = Map.of("word/settings.xml", MODERN);
        // 纸面原点相同。第一栏和第二栏在同一栏内偏移处放图，回到通栏后只应左侧图推开首词。
        String side = rectangle(square, 48, 48, 50).replace("paragraph", "page").replace("distR=\"63500\"", "");
        for (boolean first : List.of(true, false)) {
            String body = "<w:p>" + (first ? side : "") + "<w:r><w:t>A</w:t><w:br w:type=\"column\"/></w:r></w:p>"
                    + "<w:p>" + end.formatted(two) + (first ? "" : side) + "<w:r><w:t>B</w:t></w:r></w:p>" + para("L");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, type, rels, settings, paper, STYLES)))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("L") - (first ? 66 : 18)) < .1f,
                        "连续分节的侧绕区应保留原纸面位置 " + first + " " + x);
            }
        }
        for (int width : List.of(52, 138)) {
            String cross = rectangle(square, width, 48, 18).replace("paragraph", "page").replace("distR=\"63500\"", "")
                    .replace("relativeFrom=\"column\"><wp:posOffset>0", "relativeFrom=\"page\"><wp:posOffset>2133600");
            String body = "<w:p>" + cross + "<w:r><w:t>A</w:t><w:br w:type=\"column\"/></w:r></w:p>" + para("B");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, type + two, rels, settings, paper, STYLES)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("B") - (width == 52 ? 220 : 168)) < .1f
                                && Math.abs(y.get("B") - (width == 52 ? 39.6f : 87.6f)) < .1f,
                        "后栏仅被部分挡住时可侧排，被完全挡住时换栏符也要避让 " + x + y);
            }
        }
        String block = rectangle(square, 138, 36, 38).replace("paragraph", "page").replace("distR=\"63500\"", "");
        String start = "<w:p>" + end.formatted("") + "%s<w:r><w:t>A</w:t></w:r></w:p>";
        String body = "<w:p>%s<w:r><w:t>B</w:t></w:r></w:p>" + para("C") + para("D")
                + "<w:p>" + end.formatted(two) + "<w:r><w:t>E</w:t></w:r></w:p>" + para("L");
        try (var file = docs.pdf(DocxDocument.open(docs.input(start.formatted(block) + body.formatted(""), type,
                rels, settings, paper, STYLES)))) {
            var x = positions(file);
            require(file.getNumberOfPages() == 1 && Math.abs(x.get("B") - 168) < .1f && x.get("E").equals(x.get("B")),
                    "第一栏被前节图片挡住时，后栏仍可从本页起排 " + x);
        }
        String offset = rectangle(square, 48, 36, 66).replace("distR=\"63500\"", "")
                .replace("relativeFrom=\"column\"><wp:posOffset>0", "relativeFrom=\"page\"><wp:posOffset>2387600");
        for (boolean modern : List.of(true, false)) {
            var modes = modern ? MODERN : new String(MODERN, UTF_8).replace("\"15\"", "\"14\"").getBytes(UTF_8);
            var doc = docs.input(start.formatted("") + body.formatted(offset), type, rels,
                    Map.of("word/settings.xml", modes), paper, STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                var preview = new PDFRenderer(file).renderImage(0);
                int y = modern ? 43 : 97;
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("D") - (modern ? 18 : 168)) < .1f
                                && (preview.getRGB(192, y) & 0xffffff) == 0x126599,
                        "新版试排容纳图框并收短浮图正偏移，旧版只按锚点行均栏 " + modern + " " + x);
            }
        }
    }

    private void wrappedColumnSuffix(String square) throws IOException {
        // 版心 216 磅。段尾标记在新栏避让前栏图片，空行只受 18 磅侧边界约束。
        for (int version : new int[]{14, 15}) for (int delta : new int[]{-1, 0, 1}) {
            String prior = rectangle(square, 193, 24, 0).replace("63500", Integer.toString(63500 - delta * 635));
            String next = rectangle("<wp:wrapNone/>", 20, 10, 24).replace("126599", "994411")
                    .replace("relativeFrom=\"column\"", "relativeFrom=\"page\"");
            String large = "<w:rPr><w:sz w:val=\"28\"/></w:rPr>";
            String content = "<w:p><w:pPr>" + large + "</w:pPr>" + prior + "<w:r>" + large +
                    "<w:t>A</w:t><w:br w:type=\"column\"/></w:r></w:p><w:p>" + next + "<w:r><w:t>B</w:t></w:r></w:p>";
            String config = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + version + "\"");
            var doc = docs.input(content, "<w:cols w:num=\"2\" w:space=\"240\"/>", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var raster = new PDFRenderer(file).renderImage(0);
                var pos = positions(file, true);
                int top = delta < 0 ? 72 : 48;
                require(file.getNumberOfPages() == 1 && Math.abs(pos.get("B") - (top - 14.4f)) < .1f
                                && (raster.getRGB(4, top + 2) & 0xffffff) == 0x994411
                                && (raster.getRGB(4, top - 2) & 0xffffff) != 0x994411,
                        "后栏避让应只计一次并同步后续图形 " + version + " " + delta + " " + pos);
            }
        }
        String styles = MONO_10;
        String body = """
                <w:p><w:pPr><w:widowControl w:val="0"/></w:pPr><w:r><w:t>A</w:t></w:r>%s
                <w:r><w:br w:type="column"/></w:r><w:bookmarkStart w:id="7" w:name="Target"/>
                <w:hyperlink w:anchor="Target"><w:r><w:t>BCCC DDD EEEE FFF G</w:t></w:r></w:hyperlink>
                <w:bookmarkEnd w:id="7"/></w:p>
                """.formatted(rectangle(square, 10, 6, 0));
        // 8 个等宽字符实际略超 960 缇。前栏有绕排图，切换后只按后栏宽度排剩余文字和链接。
        for (int right : List.of(2880, 1080, 959, 960, 961)) {
            String cols = """
                    <w:cols w:num="2" w:equalWidth="0"><w:col w:w="%d" w:space="360"/><w:col w:w="%d"/></w:cols>
                    """.formatted(3960 - right, right);
            var source = docs.input(body, cols, rel("s1", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                int lines = right == 2880 ? 1 : right <= 960 ? 4 : 3;
                var links = file.getPage(0).getAnnotations();
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("ABCCCDDDEEEEFFFG")
                                && Math.abs(y.get("G") - y.get("B") - 12 * (lines - 1)) < .1f
                                && links.size() == lines && links.stream().allMatch(a ->
                                a.getRectangle().getLowerLeftX() >= 228 - right / 20f - .01f
                                        && a.getRectangle().getUpperRightX() <= 228.01f),
                        "前缀绕排不得截断换栏后的字簇或链接 " + right + " " + y + " " + links.size());
            }
        }
    }

    private void tableColumnSuffix() throws IOException {
        String row = """
                <w:tr><w:trPr><w:trHeight w:hRule="exact" w:val="400"/></w:trPr><w:tc>%s</w:tc></w:tr>
                """;
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="margin" w:vertAnchor="margin" w:tblpX="1" w:tblpY="600"/>
                <w:tblW w:w="1200" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1200"/></w:tblGrid>
                """ + row.formatted(para("A")) + row.formatted(para("B")) + "</w:tbl>";
        var settings = new String(MODERN, UTF_8).replace("</w:compat>", "<w:doNotBreakWrappedTables/></w:compat>");
        String styles = MONO_10;
        // 125 磅可放三个词，75 磅可放两个。前栏浮表旁已排的词不能在后栏重排，余词应按新栏宽试高。
        for (int left : List.of(2500, 1500)) {
            String section = "<w:type w:val=\"continuous\"/>" + PAGE.replace("2400", "4320") + """
                    <w:cols w:num="2" w:equalWidth="0"><w:col w:w="%d" w:space="320"/><w:col w:w="%d"/></w:cols>
                    """.formatted(left, 4000 - left);
            StringBuilder words = new StringBuilder("L0000");
            int count = left == 2500 ? 25 : 57;
            for (int i = 1; i < count - 1; i++) words.append(" n").append(1000 + i);
            words.append(" R9999");
            String lead = "<w:p><w:pPr><w:sectPr>" + section
                    + "</w:sectPr></w:pPr><w:r><w:t>" + words + "</w:t></w:r></w:p>";
            var doc = docs.input(table + lead + para("Z"), "", rel("s1", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), section, styles);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("AB" + words.toString().replace(" ", "") + "Z")
                                && x.get("L") < 15 && x.get("R") >= 28 + left / 20f - .1f && x.get("Z") < 15
                                && y.get("Z") > y.get("R") && y.get("Z") > y.get("B"),
                        "均栏应按后栏宽度接排浮表旁的余文，连续节紧随两栏 " + left + " " + file.getNumberOfPages() + " " + x + y);
            }
        }
    }

    private void columnProjection() throws IOException {
        tableColumnSuffix();
        String paper = """
                <w:pgSz w:w="9600" w:h="7600"/>
                <w:pgMar w:left="800" w:right="800" w:top="800" w:bottom="800"/>
                <w:cols w:num="3" w:space="400"/>
                """;
        String paragraph = """
                <w:p><w:pPr><w:spacing w:line="500" w:lineRule="exact"/>%s</w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                """;
        String row = """
                <w:tr><w:trPr><w:cantSplit/><w:trHeight w:hRule="exact" w:val="500"/></w:trPr>
                <w:tc><w:tcPr><w:tcW w:w="1600" w:type="dxa"/></w:tcPr>%s</w:tc></w:tr>
                """;
        String table = """
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="margin" w:vertAnchor="page" w:tblpX="%d" w:tblpY="%d"
                    w:leftFromText="180" w:rightFromText="180"/><w:tblW w:w="1600" w:type="dxa"/>
                    <w:tblLayout w:type="fixed"/></w:tblPr><w:tblGrid><w:gridCol w:w="1600"/></w:tblGrid>
                """ + row.formatted(para("A")) + row.formatted(para("B")) + row.formatted(para("C")) + "</w:tbl>";
        String styles = LATIN_STYLES.replace("Calibri", "Arial").replace("w:val=\"18\"", "w:val=\"20\"");
        String br = "</w:t><w:br/><w:t>";
        String first = String.join(br, "DEFGHIJKL".chars().mapToObj(c -> (char) c + "0 one two three four").toList());
        String more = paragraph.formatted("",
                "P" + br + "Q</w:t><w:br w:type=\"column\"/><w:t>R" + br + "S" + br + "T one two three four five" + br + "U");
        // 同栏已走过表底不代表后栏已清空，连续节的均栏底也不是这张表的绘制原点。
        record Probe(int left, int top, boolean leading, boolean balance) {}
        for (var test : List.of(new Probe(1800, 1900, false, false), new Probe(3400, 1900, true, false),
                new Probe(1800, 1801, true, true), new Probe(1800, 1802, true, true))) {
            String lead = paragraph.formatted(test.balance() ? "<w:sectPr>" + paper + "</w:sectPr>" : "", first);
            String box = table.formatted(test.left(), test.top());
            String body = (test.leading() ? box + lead + more : lead + more + box) + para("Z");
            var doc = docs.input(body, "", rel("s1", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    (test.balance() ? "<w:type w:val=\"continuous\"/>" : "") + paper, styles);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                var y = positions(file, true);
                String marks = text(file, 1).replaceAll("[^A-Z]", "");
                require(file.getNumberOfPages() == 1 && marks.contains("ABC")
                                && marks.replaceFirst("ABC", "").equals("DEFGHIJKLPQRSTUZ"),
                        "浮表或正文顺序、分页不符 " + test + " " + marks);
                boolean clear = test.balance()
                        ? x.get("I") > x.get("A") + 80 && (x.get("S") > 210) == (test.top() == 1802)
                        : test.leading() ? y.get("U") > y.get("C") + 20
                        : x.get("P") > 160 && x.get("R") > 300;
                require(clear, "浮表与前后栏未按实际范围绕排 " + test + " " + x + y);
            }
        }

        // 相同绘制原点。随文表用原始编码确定环绕边界，纸面定位则取实际框顶。
        for (boolean relative : List.of(false, true)) {
            for (int delta : List.of(-1, 0, 1)) {
                String box = table.formatted(1800, (relative ? 1500 : 2300) + delta);
                if (relative) box = box.replace("w:vertAnchor=\"page\"", "w:vertAnchor=\"text\"");
                String lead = paragraph.formatted("<w:sectPr>" + paper + "</w:sectPr>", first);
                var doc = docs.input(box + lead + more + para("Z"), "", rel("s1", "settings", "settings.xml"),
                        Map.of("word/settings.xml", MODERN), "<w:type w:val=\"continuous\"/>" + paper, styles);
                try (var file = docs.pdf(DocxDocument.open(doc))) {
                    var x = positions(file);
                    boolean avoided = x.get("I") > x.get("A") + 80;
                    require(avoided == (relative ? delta < 0 : delta <= 0),
                            "表上沿与正文行底的接触边界 " + relative + "/" + delta + " " + x);
                }
            }
        }

        // 页脚和脚注均为空时，随文定位的整表能进入下边距，但不能越出纸面。
        for (int shift : List.of(4502, 5302)) {
            String box = table.formatted(1800, shift).replace("w:vertAnchor=\"page\"", "w:vertAnchor=\"text\"");
            String lead = paragraph.formatted("<w:sectPr>" + paper + "</w:sectPr>", first);
            box = box.replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\"400\" w:lineRule=\"exact\"/></w:pPr>");
            var doc = docs.input(box + lead + more + para("Z"), "", rel("s1", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), "<w:type w:val=\"continuous\"/>" + paper, styles);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                float expected = shift == 4502 ? 331 : 371;
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("C") - expected) < 2,
                        "定位表没有使用实际纸面边界 " + shift + " " + y);
            }
        }

        String extra = " one two three four five six seven eight nine ten eleven";
        StringBuilder longRun = new StringBuilder("P" + br + "Q</w:t><w:br w:type=\"column\"/><w:t>R"
                + br + "S" + br + "T" + extra + br + "U" + extra + br + "V");
        String spaced = paragraph.replace("w:line=", "w:before=\"100\" w:after=\"100\" w:line=");
        String shortFollow = spaced.formatted("", longRun + br + "extra1" + br + "extra2");
        for (int i = 1; i <= 10; i++) longRun.append(br).append("extra").append(i);
        String follow = spaced.formatted("", longRun);
        // 同一表框对后栏有三种结果。未接触保持原位，部分进入走侧边，铺满后栏才退到表底。
        for (int width : List.of(120, 175, 260)) {
            String box = table.replace("w:w=\"1600\"", "w:w=\"" + width * 20 + "\"").formatted(0, 1900);
            var doc = docs.input(box + paragraph.formatted("", first) + follow, "", rel("s1", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), paper, styles);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                var y = positions(file, true);
                String marks = text(file, 1).replaceAll("[^A-Z]", "");
                require(marks.replaceFirst("ABC", "").equals("DEFGHIJKLPQRSTUV") && marks.contains("ABC"),
                        "跨栏表框或后文重复、丢失 " + width + " " + marks);
                for (String mark : List.of("P", "Q")) {
                    boolean beside = x.get(mark) > 215 && x.get(mark) < 300;
                    boolean left = Math.abs(x.get(mark) - 180) < 1;
                    require((width == 175 ? beside : left) && (width == 260 ? y.get(mark) > 170 : y.get(mark) < 170),
                            "浮表进入后栏的范围与正文避让不符 " + width + " " + mark + " " + x + y);
                }
            }
        }

        // 避让使原表离开第一页时，撤掉原占位。移页前的段落和移页后的表各提交一次。
        StringBuilder body = new StringBuilder(paragraph.formatted("", first));
        String marker = paragraph.replace("500", "240").formatted("", "W");
        StringBuilder tail = new StringBuilder(paragraph.replace("500", "400").formatted("", "Z"));
        for (int i = 1; i <= 20; i++) tail.append(paragraph.formatted("", "k" + i + " one two three four"));
        body.append(follow).append(marker).append(table.formatted(1800, 1900)).append(tail);
        var moved = docs.input(body.toString(), "", rel("s1", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                paper, styles);
        try (var file = docs.pdf(DocxDocument.open(moved))) {
            String before = text(file, 1).replaceAll("[^A-Z]", "");
            String after = file.getNumberOfPages() == 2 ? text(file, 2).replaceAll("[^A-Z]", "") : "";
            require(before.equals("DEFGHIJKLPQRSTUVW") && after.equals("ABCZ"),
                    "跨页浮表的锚段或表体重复、丢失 " + before + "/" + after);
        }
        // 前栏已排到 320 磅。整表带注时放不下，仍要保留注号之前的普通行。
        String calls = rel("config", "settings", "settings.xml") + rel("n", "footnotes", "footnotes.xml");
        String note = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:type="separator" w:id="-1"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1"><w:p><w:pPr><w:spacing w:line="200" w:lineRule="exact"/></w:pPr>
                    <w:r><w:footnoteRef/><w:t> footref</w:t></w:r></w:p></w:footnote>
                </w:footnotes>
                """.formatted(W);
        String beforeTable = paragraph.formatted("", first) + shortFollow + marker;
        for (String call : List.of("B", "C")) {
            String grid = table.formatted(1800, 1900).replace(">" + call + "</w:t>",
                    ">" + call + "</w:t><w:footnoteReference w:id=\"1\"/>");
            var pkg = Map.of("word/settings.xml", MODERN, "word/footnotes.xml", note.getBytes(UTF_8));
            String content = beforeTable + grid + tail;
            try (var file = docs.pdf(DocxDocument.open(docs.input(content, "", calls, pkg, paper, styles)))) {
                require(file.getNumberOfPages() == 2, "脚注与表片分页错误 " + call + " " + file.getNumberOfPages());
                String p1 = text(file, 1), p2 = text(file, 2);
                require(p1.endsWith(call.equals("B") ? "WA" : "WAB")
                                && p2.startsWith(call + "1") && p2.endsWith("1footref")
                                && file.getPage(0).getAnnotations().isEmpty() && file.getPage(1).getAnnotations().size() == 1,
                        "只接纳当前表片的引用和行 " + call + " " + p1 + "/" + p2);
            }
        }
    }

    private void columnTables() throws IOException {
        String paper = PAGE.replace("4800", "6000").replace("2400", "7200");
        String previous = """
                <w:p><w:pPr><w:sectPr>%s<w:cols w:num="3" w:equalWidth="0">
                  <w:col w:w="1680" w:space="240"/><w:col w:w="2400" w:space="240"/><w:col w:w="960" w:space="240"/>
                </w:cols></w:sectPr></w:pPr><w:r><w:t>S</w:t></w:r></w:p>
                """.formatted(paper);
        String layout = "<w:type w:val=\"nextColumn\"/>" + paper + "<w:cols w:num=\"3\" w:space=\"240\"/>";
        String table = """
                <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr><w:r><w:t>M</w:t></w:r></w:p>
                <w:tbl><w:tblPr><w:tblpPr w:horzAnchor="page" w:vertAnchor="text" w:tblpX="%d"
                  w:tblpY="480" %s/><w:tblW w:w="800" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="800"/></w:tblGrid><w:tr>
                <w:trPr><w:trHeight w:val="1920" w:hRule="exact"/></w:trPr>
                <w:tc><w:tcPr><w:tcW w:w="800" w:type="dxa"/></w:tcPr>%s</w:tc>
                </w:tr></w:tbl>
                """;
        String option = rel("opt", "settings", "settings.xml");
        var parts = Map.of("word/settings.xml", MODERN);
        // 前栏右缘在 4560 缇，水平避让相切时仍计入前栏。纵向仅多一缇不应把表推到栏顶。
        for (int distance : new int[]{0, 36, 144}) for (int d = -1; d <= 1; d++) {
            int x = 4560 + (distance == 0 ? 10 : distance) + d;
            String pad = distance == 0 ? "" : "w:leftFromText=\"" + distance + "\"";
            for (boolean near : new boolean[]{false, true}) {
                String middle = table.formatted(near ? 4320 + d : 5040, near ? 4160 : x, pad, para("B"));
                try (var file = docs.pdf(DocxDocument.open(docs.input(previous + middle + para("E"), layout, option, parts, "", STYLES)))) {
                    var xs = positions(file);
                    var ys = positions(file, true);
                    require(file.getNumberOfPages() == 1 && text(file, 1).length() == 4
                            && Math.abs(xs.get("M") - 108) < .2f && Math.abs(xs.get("E") - (near || d <= 0 ? 108 : 240)) < .2f
                            && Math.abs(ys.get("B") - (near ? 262 : 46)) < 2,
                            "跨栏浮表的锚点和相邻文字应使用实际栏界 " + distance + "/" + d + " " + xs + ys);
                }
            }
        }
    }

    private void widerColumnKeeps() throws IOException {
        // 两个段落在窄栏分别超过整栏，在宽栏能排完。均栏不能用窄栏允许拆段的
        // 结果限制实际接收整段的宽栏。下一节应紧接两段，而非再占一页。
        String paper = PAGE.replace("4800", "6000").replace("2400", "2080");
        String pair = """
                <w:sectPr>%s<w:cols w:num="2" w:equalWidth="0">
                  <w:col w:w="1200" w:space="400"/><w:col w:w="3920"/></w:cols></w:sectPr>
                """.formatted(paper);
        String row = """
                <w:p><w:pPr><w:spacing w:line="200" w:lineRule="exact"/>%s<w:keepLines/>
                  <w:widowControl w:val="0"/>%s</w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                """;
        String words = " aaaaaa".repeat(10) + " aa";
        for (var link : List.of("<w:keepNext/>", "")) {
            String body = row.formatted(link, "", "R01" + words)
                    + row.formatted("", pair, "S02" + words) + row.formatted("", "", "M");
            var sample = docs.input(body, "<w:type w:val=\"continuous\"/>", rel("s1", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), paper, STYLES.replace("Calibri", "Courier New"));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && x.get("R") > 90 && x.get("S") > 90
                                && x.get("M") < 15 && y.get("M") > y.get("S") && y.get("S") > y.get("R"),
                        "宽栏应整体接纳段落，保留后续连续节 " + link + " " + file.getNumberOfPages() + " " + x + y);
            }
        }
    }

    private void columnGapKeeps() throws IOException {
        // 长同页链分片后，栏间的图无论有无环绕都不与任一栏相交。
        // 比较原稿内容与落点，不把某个版本对超长同页组的页数选择固化到断言中。
        var rows = new StringBuilder();
        for (int j = 0; j < 30; j++) {
            rows.append("""
                    <w:p><w:pPr>%s<w:keepLines/><w:widowControl w:val="0"/>
                      <w:spacing w:line="200" w:lineRule="exact"/></w:pPr>
                      <w:r><w:rPr><w:sz w:val="12"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                    """.formatted(j < 29 ? "<w:keepNext/>" : "", (char) (j < 26 ? 'A' + j : 'a' + j - 26)));
        }
        var side = rectangle(SQUARE_WRAP, 10, 20, 12)
                .replace("distR=\"63500\"", "distR=\"0\"")
                .replace("relativeFrom=\"column\"><wp:posOffset>0", "relativeFrom=\"page\"><wp:posOffset>1841500")
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
        String header = """
                <w:hdr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <w:p><w:pPr><w:spacing w:line="20" w:lineRule="exact"/></w:pPr>%s</w:p></w:hdr>
                """.formatted(W, side);
        var links = rel("s1", "settings", "settings.xml") + rel("h", "header", "header1.xml");
        String section = "<w:headerReference w:type=\"default\" r:id=\"h\"/><w:cols w:num=\"2\" w:space=\"400\"/>";
        var page = PAGE.replace("4800", "6000").replace("2400", "2080");
        var parts = Map.of("word/settings.xml", MODERN, "word/header1.xml", header.getBytes(UTF_8));
        var free = header.replace(SQUARE_WRAP, "<wp:wrapNone/>");
        var control = Map.of("word/settings.xml", MODERN, "word/header1.xml", free.getBytes(UTF_8));
        // 逐栏声明的宽度和间距完全相同。声明形式不能影响跨页时同页链的拆分。
        String sized = section.replace("w:space=\"400\"/>", """
                w:equalWidth="0"><w:col w:w="2560" w:space="400"/><w:col w:w="2560"/></w:cols>""");
        try (var a = docs.pdf(DocxDocument.open(docs.input(rows.toString(), section, links, parts, page, STYLES)));
             var b = docs.pdf(DocxDocument.open(docs.input(rows.toString(), section, links, control, page, STYLES)));
             var c = docs.pdf(DocxDocument.open(docs.input(rows.toString(), sized, links, parts, page, STYLES)))) {
            require(a.getNumberOfPages() == b.getNumberOfPages() && positions(a).size() == 30, "栏间图形丢行");
            require(a.getNumberOfPages() == c.getNumberOfPages(), "逐栏指定相同宽度改变了总页数");
            for (int i = 1; i <= a.getNumberOfPages(); i++) {
                require(positions(a, false, i).equals(positions(b, false, i))
                                && positions(a, true, i).equals(positions(b, true, i)),
                        "未相交的页眉图改变了同页组分片 " + i);
                require(positions(a, false, i).equals(positions(c, false, i))
                                && positions(a, true, i).equals(positions(c, true, i)),
                        "逐栏指定相同宽度改变了同页组分片 " + i);
            }
            // 一缇不足以改变任何一行的字数，却会触发换栏重排。已拆开的段间连接不能重新收紧。
            for (int delta : List.of(-1, 1)) {
                String varied = sized.replace("w:w=\"2560\" w:space", "w:w=\"" + (2560 + delta) + "\" w:space")
                        .replace("w:w=\"2560\"/>", "w:w=\"" + (2560 - delta) + "\"/>");
                try (var d = docs.pdf(DocxDocument.open(docs.input(rows.toString(), varied, links, parts, page, STYLES)))) {
                    require(a.getNumberOfPages() == d.getNumberOfPages(), "微调栏宽改变了总页数 " + delta);
                    for (int i = 1; i <= a.getNumberOfPages(); i++) {
                        require(positions(a, true, i).equals(positions(d, true, i)),
                                "换栏重排使已拆的同页链重新合拢 " + delta + "/" + i);
                    }
                }
            }
        }
    }

    private void columnPictures(String square) throws IOException {
        widerColumnKeeps();
        columnGapKeeps();
        columnTables();
        columnProjection();
        wrappedColumnSuffix(square);
        continuousPictureColumns(square);
        for (var overlap : List.of("0", "1")) {
            String cover = rectangle("<wp:wrapTopAndBottom/>", 216, 18, 0)
                    .replace("<wp:anchor ", "<wp:anchor allowOverlap=\"" + overlap + "\" ");
            String next = rectangle(square, 34, 11, -29).replace("126599", "994411")
                    .replace("<wp:anchor ", "<wp:anchor allowOverlap=\"1\" ");
            String body = "<w:p>" + cover + "<w:r><w:t>A</w:t><w:br w:type=\"column\"/></w:r></w:p>"
                    + "<w:p>" + next + "<w:r><w:t>B</w:t></w:r></w:p>";
            var doc = docs.input(body, "<w:cols w:num=\"2\" w:space=\"240\"/>", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                var page = new PDFRenderer(file).renderImage(0, 2);
                int top = overlap.equals("1") ? 13 : 30;
                require(Math.abs(y.get("A") - 39.6f) < .1f && Math.abs(y.get("B") - 51.6f) < .1f
                                && (page.getRGB(270, 2 * (top + 3)) & 0xffffff) == 0x994411,
                        "后栏文字需避开通栏图，负偏移锚点应独立遵守允许重叠 " + overlap + " " + y);
            }
        }
    }

    private void columnBookmarkBorders() throws IOException {
        // 版心 126 磅。分栏前只有书签时，先进入目标栏再排标题和上框。
        // 若有实字或显式保留空格，原栏留上框和 18 磅文字，下框随末行进入目标栏。
        String body = """
                <w:p><w:pPr><w:spacing w:lineRule="exact" w:line="%d" w:after="%d"/></w:pPr>
                  <w:hyperlink w:anchor="Target"><w:r><w:t>A</w:t></w:r></w:hyperlink>
                  <w:hyperlink w:anchor="Behind"><w:r><w:t>Z</w:t></w:r></w:hyperlink></w:p>
                <w:p><w:pPr><w:pBdr><w:top w:val="single" w:sz="48" w:space="22"/>
                  <w:bottom w:val="single" w:sz="48" w:space="18"/></w:pBdr>
                  <w:spacing w:lineRule="exact" w:line="360" w:before="%d"/></w:pPr>
                  <w:bookmarkStart w:id="1" w:name="Target"/>%s
                  <w:r><w:br w:type="%s"/></w:r><w:bookmarkStart w:id="2" w:name="Behind"/>
                  <w:r><w:t>B</w:t></w:r><w:bookmarkEnd w:id="2"/><w:bookmarkEnd w:id="1"/></w:p>
                """;
        for (boolean two : List.of(false, true)) for (int variant = 0; variant < 6; variant++) {
            String lead = switch (variant) {
                case 2, 5 -> "<w:r><w:t>X</w:t></w:r>";
                case 3 -> "<w:r><w:t xml:space=\"preserve\"> </w:t></w:r>";
                default -> "";
            };
            boolean column = variant != 4;
            String xml = body.formatted(lead.isEmpty() ? 2460 : 1200, variant == 0 ? 100 : 0,
                    variant == 1 ? 100 : 0, lead, column ? "column" : "page");
            boolean legacy = variant == 5;
            byte[] settings = legacy ? new String(MODERN, UTF_8).replace("\"15\"", "\"14\"").getBytes(UTF_8) : MODERN;
            var doc = docs.input(xml, two ? "<w:cols w:num=\"2\" w:space=\"240\"/>" : "",
                    rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", settings),
                    PAGE.replace("2400", "3000"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                int page = legacy ? (two ? 2 : 3) : two && column ? 1 : 2;
                int anchor = column ? (legacy && !two ? 2 : 1) : page;
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == page && text(file, page).contains("B")
                                && (x.get("B") > 120) == (page == 1) && (y.get("B") > 40) == lead.isEmpty()
                                && (variant != 2 || text(file, 1).contains("X")),
                        "分栏或分页前的书签、段距和上框位置 " + two + "/" + variant + " " + x + " " + y);
                var links = file.getPage(0).getAnnotations();
                require(links.size() == 2 && ((PDAnnotationLink) Lists.first(links)).getDestination()
                                instanceof PDPageDestination first && first.retrievePageNumber() == anchor - 1
                                && ((PDAnnotationLink) Lists.last(links)).getDestination()
                                instanceof PDPageDestination last && last.retrievePageNumber() == page - 1,
                        "分栏前后书签分别指向原栏与目标栏，显式分页仍按段首分页处理 " + variant);
            }
        }
    }

    private void leadingColumnIndent() throws IOException {
        columnBookmarkBorders();
        // 页内连续节只把未折抵的段前距带至下一栏。书签不消耗前距，有文字则按续行。
        for (int after : List.of(0, 80, 160)) for (boolean ink : List.of(false, true)) {
            String probe = """
                    <w:p><w:pPr><w:sectPr>%s</w:sectPr></w:pPr><w:r><w:t>H</w:t></w:r></w:p>
                    <w:p><w:pPr><w:spacing w:after="%d"/></w:pPr><w:r><w:t>P</w:t></w:r></w:p>
                    <w:p><w:pPr><w:spacing w:before="120"/></w:pPr><w:bookmarkStart w:id="1" w:name="Start"/>
                      <w:r>%s<w:br w:type="column"/><w:t>R</w:t></w:r><w:bookmarkEnd w:id="1"/></w:p>
                    <w:p><w:pPr><w:sectPr><w:type w:val="continuous"/>%s<w:cols w:num="2" w:space="240"/>
                      </w:sectPr></w:pPr><w:r><w:t>Z</w:t></w:r></w:p>
                    """.formatted(PAGE, after, ink ? "<w:t>L</w:t>" : "", PAGE) + para("F");
            var source = docs.input(probe, "", rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    "<w:type w:val=\"continuous\"/>" + PAGE, STYLES);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                float expected = ink || after == 160 ? 12 : after == 80 ? 14 : 18;
                float following = after == 160 ? 44 : ink || after == 0 ? 42 : 40;
                require(file.getNumberOfPages() == 1 && positions(file).get("R") > 120
                                && Math.abs(y.get("R") - y.get("H") - expected) < .1
                                && Math.abs(y.get("F") - y.get("H") - following) < .1,
                        "页内分栏的段前区间应扣除已结算段后距 " + after + " " + ink + y);
            }
        }
        // 双栏转单栏。分栏符按自身 12 磅计高，不用 20 磅段末标记。符前只有书签时，原栏不加段前距。
        String columnEnd = """
                <w:p><w:pPr><w:spacing w:before="120" w:lineRule="auto"/><w:rPr><w:sz w:val="40"/></w:rPr></w:pPr>
                  <w:bookmarkStart w:id="1" w:name="Start"/><w:r><w:rPr><w:sz w:val="24"/></w:rPr>
                  %s<w:br w:type="column"/><w:t>R</w:t></w:r><w:bookmarkEnd w:id="1"/></w:p>
                <w:p><w:pPr><w:sectPr>%s<w:cols w:num="2" w:space="240"/></w:sectPr></w:pPr></w:p>
                """;
        for (boolean ink : List.of(false, true)) {
            String probe = para("A") + para("B") + para("C")
                    + columnEnd.formatted(ink ? "<w:t>L</w:t>" : "", PAGE) + para("F") + """
                    <w:p><w:pPr><w:spacing w:lineRule="auto"/></w:pPr>
                      <w:r><w:rPr><w:sz w:val="24"/></w:rPr><w:t>M</w:t></w:r></w:p>
                    """ + para("Z");
            var source = docs.input(probe, "", rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    "<w:type w:val=\"continuous\"/>" + PAGE, STYLES);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                float nominal = y.get("Z") - y.get("F") - 12;
                require(file.getNumberOfPages() == 1 && positions(file).get("R") > 120
                                && Math.abs(y.get("F") - y.get("A") - 36 - nominal - (ink ? 6 : 0)) < .1,
                        "分栏符占高与段前距的归属 " + ink + y);
            }
        }
        String body = """
                <w:p><w:pPr><w:ind w:left="640" w:hanging="260"/></w:pPr>
                  <w:r>%s<w:br w:type="column"/><w:t>A</w:t><w:br/><w:t>B</w:t></w:r></w:p>
                """;
        for (boolean legacy : List.of(false, true)) for (String lead : List.of("", "<w:t>P</w:t>")) {
            var path = docs.input(body.formatted(lead), "<w:cols w:num=\"2\" w:space=\"240\"/>",
                    legacy ? "" : rel("conf", "settings", "settings.xml"),
                    legacy ? Map.of() : Map.of("word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(path))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - (lead.isEmpty() ? 13 : 0)) < .1f,
                        "纯段首分栏不消耗首行缩进，前面有文字时按续行处理 " + x);
            }
        }
        numberedColumns();
    }

    private void numberedColumns() throws IOException {
        String list = """
                <w:numbering xmlns:w="%s">
                  <w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0"><w:start w:val="1"/>
                    <w:numFmt w:val="decimal"/><w:lvlText w:val="%%1."/>
                    <w:pPr><w:ind w:left="840" w:hanging="840"/></w:pPr>
                  </w:lvl></w:abstractNum>
                  <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num>
                </w:numbering>
                """.formatted(W);
        String body = """
                <w:p><w:pPr><w:numPr><w:numId w:val="1"/></w:numPr></w:pPr>%s
                  <w:r><w:br w:type="column"/>%s</w:r>%s</w:p>
                """;
        String links = rel("list", "numbering", "numbering.xml") + rel("conf", "settings", "settings.xml");
        byte[] legacy = new String(MODERN, UTF_8).replace("\"15\"", "\"14\"").getBytes(UTF_8);
        for (var mode : List.of(MODERN, legacy)) for (int kind = 0; kind < 5; kind++) {
            String prefix = switch (kind) {
                case 1 -> "<w:bookmarkStart w:id=\"6\" w:name=\"Location\"/>";
                case 2 -> "<w:r><w:t>P</w:t></w:r>";
                case 3 -> "<w:r><w:t xml:space=\"preserve\"> </w:t></w:r>";
                default -> "";
            };
            String source = body.formatted(prefix, kind == 4 ? "" : "<w:t>A</w:t>",
                    kind == 1 ? "<w:bookmarkEnd w:id=\"6\"/>" : "");
            var path = docs.input(source, "<w:cols w:num=\"2\" w:space=\"240\"/>", links,
                    Map.of("word/numbering.xml", list.getBytes(UTF_8), "word/settings.xml", mode));
            try (var file = docs.pdf(DocxDocument.open(path))) {
                var x = positions(file);
                boolean shift = kind != 2 && kind != 3;
                require(file.getNumberOfPages() == 1 && text(file, 1).chars().filter(c -> c == '1').count() == 1
                        && (x.get("1") > file.getPage(0).getMediaBox().getWidth() / 2) == shift
                        && (kind == 4 || !shift || Math.abs(x.get("A") - x.get("1") - 42) < .1f),
                        "分栏后首行编号或悬挂缩进错位 " + kind + " " + x);
            }
        }
    }

    private void fixedWrapColumns() throws IOException {
        // 先排左栏正文和右栏表，最后才读到两处固定图。回排必须重新选择换栏点和表格起点。
        String large = """
                <w:pgSz w:w="8000" w:h="8600"/>
                <w:pgMar w:top="800" w:bottom="800" w:left="800" w:right="800"/>
                """;
        String band = "<w:p><w:pPr><w:spacing w:line=\"400\" w:lineRule=\"exact\"/></w:pPr>";
        String banner = rectangle("<wp:wrapTopAndBottom/>", 148, 36, 92)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"")
                .replace("relativeFrom=\"column\"", "relativeFrom=\"margin\"");
        String right = rectangle(SQUARE_WRAP, 150, 40, 40)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
        String rows = "<w:tbl><w:tblPr><w:tblW w:w=\"2800\" w:type=\"dxa\"/><w:tblLayout w:type=\"fixed\"/>"
                + "</w:tblPr><w:tblGrid><w:gridCol w:w=\"2800\"/></w:tblGrid>"
                + row("<w:trHeight w:val=\"400\" w:hRule=\"exact\"/>", para("U")).repeat(3) + "</w:tbl>";
        for (boolean cover : List.of(false, true)) {
            String data = (para("S") + para("A").repeat(14)).replace("<w:p>", band) + rows
                    + band + banner + (cover ? right : "") + "<w:r><w:t>F</w:t></w:r></w:p>" + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(data, "<w:cols w:num=\"2\" w:space=\"400\"/>",
                    rel("c", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN), large, STYLES)))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("S" + "A".repeat(14) + "UUUFZ")
                                && positions(file).get("U") > 200 && Math.abs(y.get("F") - y.get("S") - (cover ? 100 : 60)) < .2,
                        "后置图应先为表行预留整栏范围，不可漏排、重排或保留上次试排的位置 " + y);
            }
        }
        String section = """
                <w:pgSz w:w="6000" w:h="3600"/>
                <w:pgMar w:left="480" w:right="480" w:top="480" w:bottom="480"/>
                """;
        String columns = "<w:cols w:num=\"2\" w:space=\"240\"/>";
        String fixed = rectangle("<wp:wrapTopAndBottom/>", 53, 24, 24)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"")
                .replace("relativeFrom=\"column\"><wp:posOffset>0</wp:posOffset>",
                        "relativeFrom=\"margin\"><wp:align>inside</wp:align>");
        String anchor = "<w:p>" + fixed + "<w:r><w:t>A</w:t></w:r></w:p>";
        String full = para("1") + para("2").repeat(8) + para("L") + para("M");
        String column = "<w:r><w:br w:type=\"column\"/></w:r>";
        for (int mode : List.of(14, 15)) {
            var config = new String(MODERN, UTF_8).replace("\"15\"", "\"" + mode + "\"");
            var parts = Map.of("word/settings.xml", config.getBytes(UTF_8));
            String settings = rel("a", "settings", "settings.xml");
            // 一栏可放八行。第八行的固定图会把引用挤到右栏，第九行的图应直接在右栏定位。
            String paper = """
                    <w:pgSz w:w="10700" w:h="4008"/>
                    <w:pgMar w:top="800" w:bottom="800" w:left="800" w:right="800"/>
                    """;
            String dual = "<w:cols w:num=\"2\" w:space=\"300\"/>";
            String lead = "<w:p><w:pPr><w:spacing w:line=\"300\" w:lineRule=\"exact\"/></w:pPr>";
            for (int row : List.of(8, 9)) {
                String square = rectangle(SQUARE_WRAP, 220, 35, 40)
                        .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"topMargin\"");
                String body = para("P") + para("D").repeat(row - 2) + "<w:p>" + square + "<w:r><w:t>F</w:t></w:r></w:p>";
                var src = docs.input(body.replace("<w:p>", lead), dual, settings, parts, paper, STYLES);
                try (var file = docs.pdf(DocxDocument.open(src))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    var image = new PDFRenderer(file).renderImage(0);
                    require(file.getNumberOfPages() == 1 && x.get("P") < 50 && x.get("F") > 270
                                    && (row == 8 ? y.get("P") > 75 : y.get("P") < 60)
                                    && image.getRGB(row == 8 ? 60 : 300, 55) == 0xff126599,
                            "固定方形图按加入自身前的引用所在栏定位 " + mode + " " + row + x + y);
                }
            }
            // 通栏图放入后，两栏合计只能排六行。第八行的图和引用应共同移到次页。
            String wide = rectangle(SQUARE_WRAP, 455, 75, 40)
                    .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"topMargin\"");
            String spill = para("P").repeat(7) + "<w:p>" + wide + "<w:r><w:t>F</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(spill.replace("<w:p>", lead), dual, settings, parts, paper, STYLES)))) {
                var raster = new PDFRenderer(file);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("PPPPPPP") && text(file, 2).equals("F")
                                && raster.renderImage(0).getRGB(60, 55) != 0xff126599
                                && raster.renderImage(1).getRGB(60, 55) == 0xff126599,
                        "预排固定图跨页必须撤销原页占位 " + mode);
            }
            // 左栏恰好十一行。固定图让出两行，L、M 和锚点一起排到右栏。
            try (var file = docs.pdf(DocxDocument.open(docs.input(full + anchor + para("B"), columns, settings, parts, section, STYLES)))) {
                var x = positions(file, false);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && x.get("1") < 30 && x.get("L") > 150
                                && Math.abs(y.get("A") - y.get("L") - 24) < .1
                                && Math.abs(y.get("A") - y.get("1")) < .1,
                        "上下环绕应在换栏时重排前面的行且每行只计一次 " + mode + y);
            }
            // 同样位置改为单栏时图和锚点必须移页，第一页不能遗留试排的位移。
            try (var file = docs.pdf(DocxDocument.open(docs.input(full.replace(para("M"), "") + anchor + para("B"),
                    "", settings, parts, section, STYLES)))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).startsWith("122222222L")
                                && text(file, 2).equals("AB") && new PDFRenderer(file).renderImage(1).getRGB(264, 32) == 0xff126599,
                        "换页后须放弃前页的避让量并重算 inside 的纸面 " + mode);
            }
            for (boolean first : List.of(true, false)) {
                String body = first ? para("L") + anchor.replace("<w:p>", "<w:p>" + column)
                        : para("L").replace("</w:p>", column + "</w:p>") + anchor;
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, columns, settings, parts, section, STYLES)))) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("L") - y.get("A") - (first ? 24 : 12)) < .1,
                            "显式分栏符前后的空行须各归本栏 " + mode + " " + first + y);
                }
            }
        }
    }
}

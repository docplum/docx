package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.directions;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.LATIN_STYLES;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.MONO_10;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;

/** 显式连字符、自动断字、单元格和分栏的换行边界。 */
public record LineBreakChecks(DocxFixtures docs) {
    public void run() throws IOException {
        hyphens();
        automaticHyphens();
    }

    private void hyphens() throws IOException {
        // 旧版兼容文档可同时开启标点压缩、设置东亚语言，短横线仍按实际东亚排版开关决定是否断开。
        String settings = """
                <w:settings xmlns:w="%s"><w:characterSpacingControl w:val="compressPunctuation"/>
                  <w:compat>%s<w:compatSetting w:name="compatibilityMode"
                    w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>
                </w:settings>""";
        String pair = """
                <w:p><w:pPr><w:ind w:right="3480"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="Courier New" w:hAnsi="Courier New"/><w:sz w:val="20"/>
                <w:lang w:val="de-DE" w:eastAsia="zh-CN"/></w:rPr><w:t>X abc-uvw</w:t></w:r></w:p>""";
        for (boolean east : new boolean[]{false, true}) {
            byte[] xml = settings.formatted(W, east ? "<w:useFELayout/>" : "").getBytes(UTF_8);
            var sample = docs.input(pair, "", rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", xml));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require((y.get("-") > y.get("X")) == east && y.get("u") > y.get("X"),
                        "旧版短横线受东亚版式影响，不能仅凭压缩开关禁止断开 " + y);
            }
        }
        for (String blank : List.of("\u2002", "\u2003")) {
            String body = """
                    <w:p><w:r><w:t>X</w:t></w:r>%s<w:r><w:t>Y</w:t></w:r></w:p>"""
                    .formatted("<w:r><w:t>" + blank.repeat(80) + "</w:t></w:r>");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("Y") - y.get("X") - 12) < .1f,
                        "定宽空格可留在上一行，后续正文只换行一次 " + y);
            }
        }
        // 首词到 Z 共 29 个等宽字符，约 174 磅。5 个词间空格能让出 3 磅，不能让出 9 磅。
        String compound = """
                <w:p><w:pPr><w:ind w:right="%d"/><w:jc w:val="both"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="Courier New"/><w:sz w:val="20"/></w:rPr>
                <w:t>A word in a short multi-partZ next</w:t></w:r></w:p>
                """;
        for (int indent : new int[]{900, 1020}) {
            try (var file = docs.pdf(DocxDocument.open(docs.modern(compound.formatted(indent))))) {
                var y = positions(file, true);
                require((Math.abs(y.get("-") - y.get("Z")) < .1) == (indent == 900)
                                && y.get("x") > y.get("-"),
                        "两端对齐时，连字符后的文字应能借用前面的词间空白 " + y);
            }
        }

        // 西文表单的点串在普通连接号后另起行，显式不换行连接号仍和前后内容一起移行。
        String fill = """
                <w:p><w:pPr><w:ind w:right="2880"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="Courier New"/><w:sz w:val="20"/>
                  <w:lang w:val="en-US" w:eastAsia="en-US"/></w:rPr>
                  <w:t>X abc</w:t>%s<w:t>................</w:t></w:r></w:p>
                """;
        for (boolean joined : new boolean[]{false, true}) {
            String mark = joined ? "<w:noBreakHyphen/>" : "<w:t>-</w:t>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(fill.formatted(mark))))) {
                var y = positions(file, true);
                require((y.get("-") > y.get("X")) == joined && y.get(".") > y.get("X")
                        && text(file, 1).equals("Xabc-................"), "连接号后的点串断行不符 " + y);
            }
        }
        // 32 磅放得下 X 123- 和单独的 123-456，放不下 X 123-456。
        String line = """
                <w:p><w:pPr><w:ind w:right="3680"/>%s</w:pPr>
                  <w:r><w:t>X 123</w:t>%s<w:t>456</w:t></w:r></w:p>
                """;
        for (String hyphen : List.of("<w:noBreakHyphen/>", "<w:t>\u00ad</w:t>")) {
            var doc = DocxDocument.open(docs.input(line.formatted("", hyphen), "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var y = positions(file, true);
                require(text(file, 1).equals("X123-456") && y.get("1") > y.get("X") && y.get("1").equals(y.get("6")),
                        "不可断连字符应以原字体描画，并与两侧的文字一起换行");
            }
        }
        var literal = DocxDocument.open(docs.input(line.formatted("", "<w:t>\u2011</w:t>"), "", "", Map.of()));
        try (var file = docs.pdf(literal)) {
            var y = positions(file, true);
            require(y.get("1") > y.get("X") && y.get("1").equals(y.get("6")), "原生不换行连字符两侧不应断开");
            if (docs.hasFont("Cambria.ttc")) {
                require(text(file, 1).equals("X123\u2011456"), "有对应字形时不得用普通连字符覆盖 U+2011");
            }
        }
        var squeeze = settings.formatted(W, "<w:useFELayout/>").replace("\"14\"", "\"15\"").getBytes(UTF_8);
        String compact = """
                <w:p><w:pPr><w:ind w:right="2960"/><w:jc w:val="both"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:eastAsia="SimSun" w:hint="eastAsia"/>
                    <w:lang w:eastAsia="zh-CN"/></w:rPr><w:t>甲（乙）丙（丁）</w:t></w:r>
                  <w:r>%s</w:r>
                </w:p>""";
        for (String tail : List.of("", "<w:softHyphen/><w:softHyphen/>", "<w:t>\u200B</w:t>")) {
            var sample = docs.input(compact.formatted(tail), "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", squeeze));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require(y.get("甲").equals(y.get("丁")) && !y.containsKey("-"),
                        "零宽断点不能令已压入一行的尾词换行或添字 " + tail + " " + y);
            }
        }
        for (int size : List.of(18, 88)) {
            String hint = """
                    <w:rPr><w:rFonts w:ascii="Courier New" w:hAnsi="Courier New"/><w:sz w:val="%d"/></w:rPr>
                    <w:softHyphen/></w:r><w:r><w:t>MoreText</w:t>""".formatted(size);
            var sample = docs.input(compact.formatted(hint), "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", squeeze));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require((size == 18 ? y.get("甲").equals(y.get("-")) : !y.containsKey("-"))
                                && y.get("M") > y.get("甲"),
                        "选用可选断点时可压缩正文，连字符必须完整放下 " + size + " " + y);
            }
        }
        String selected = """
                <w:p><w:pPr><w:ind w:right="3270"/><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Courier New"/></w:rPr><w:t>X 123</w:t></w:r>
                  <w:r><w:rPr><w:rFonts w:ascii="Courier New" w:hAnsi="Courier New"/><w:sz w:val="56"/></w:rPr>%s</w:r>
                  <w:r><w:rPr><w:rFonts w:ascii="Courier New"/></w:rPr><w:t>4567890</w:t></w:r>
                </w:p>""";
        for (boolean optional : List.of(true, false)) {
            var dash = optional ? "<w:softHyphen/>" : "<w:t>-</w:t>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(selected.formatted(dash))))) {
                var y = positions(file, true);
                require(y.get("X").equals(y.get("-")) && y.get("4") > y.get("X")
                                && (y.get("X") < 25) == optional,
                        "选中断点生成的连字符不撑高正文，原文短横线照常计高 " + y);
            }
        }
        // 五个等宽字位约 30 磅。断点新开的字符框占 4 磅，延续前文的同一框不再计宽。
        String border = "<w:bdr w:val=\"single\" w:sz=\"8\" w:space=\"1\"/>";
        String framed = """
                <w:p><w:pPr><w:ind w:right="%d"/></w:pPr>
                  <w:r><w:rPr>%s</w:rPr><w:t>A BC</w:t></w:r>
                  <w:r><w:rPr>%s</w:rPr><w:softHyphen/></w:r><w:r><w:t>DEFG</w:t></w:r></w:p>
                """;
        for (String prior : List.of("", border)) {
            for (int width : List.of(679, 681)) {
                var input = docs.input(framed.formatted(4320 - width, prior, border), "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", MODERN), PAGE, MONO_10);
                try (var file = docs.pdf(DocxDocument.open(input))) {
                    var y = positions(file, true);
                    require(y.get("A").equals(y.get("B")) == (width == 681) && y.get("B").equals(y.get("-"))
                                    && y.get("D") > y.get("B"),
                            "断点处的字符框应按相邻可见文字只计一次 " + width + prior + y);
                }
            }
        }
        String soft = line.formatted("", "<w:softHyphen/>");
        for (int indent : List.of(3680, 0)) {
            String marked = line.formatted("", "<w:t>\u200B</w:t>").replace("3680", Integer.toString(indent));
            var markedDoc = DocxDocument.open(docs.input(marked, "", "", Map.of()));
            try (var file = docs.pdf(markedDoc)) {
                var y = positions(file, true);
                require(text(file, 1).equals("X123456")
                                && y.get("1").equals(y.get("X")) && (y.get("4") > y.get("1")) == (indent > 0),
                        "原稿显式零宽空格只提供断点，不应占宽、添字或强制断行 " + y);
            }
        }
        var doc = DocxDocument.open(docs.input(soft, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var y = positions(file, true);
            require(text(file, 1).equals("X123-456") && y.get("X").equals(y.get("-")) && y.get("4") > y.get("-"),
                    "选用可选断点时，应在上行末尾补上连字符");
        }
        try (var file = docs.pdf(DocxDocument.open(docs.input(soft.replace("3680", "0"), "", "", Map.of())))) {
            require(text(file, 1).equals("X123456"), "无需断行时可选连字符不应占宽或出现在 PDF 文字中");
        }
        var any = DocxDocument.open(docs.input(line.formatted("<w:wordWrap w:val=\"0\"/>", "<w:softHyphen/>"),
                "", "", Map.of()));
        try (var file = docs.pdf(any)) {
            var y = positions(file, true);
            require(text(file, 1).equals("X123456") && y.get("4").equals(y.get("X")) && y.get("6") > y.get("X"),
                    "按字符换行时不应在可选断点强制换行");
        }
    }

    private void verticalBottomWord(String styles, String settings, String row) throws IOException {
        String body = para("X").repeat(7) + row.replace("A xyz", "中 xyz").replace("<w:ind w:right=\"2820\"/>", "");
        String page = PAGE.replace("4800", "2400") + "<w:textDirection w:val=\"tbRl\"/>";
        var parts = Map.of("word/settings.xml", settings.getBytes(UTF_8));
        var path = docs.input(body, "", rel("s1", "settings", "settings.xml"), parts, page, styles);
        try (var file = docs.pdf(DocxDocument.open(path))) {
            var angles = directions(file);
            var first = text(file, 1);
            var rest = text(file, 2);
            boolean allowBreak = settings.contains("allowHyphenationAtTrackBottom");
            require(file.getNumberOfPages() == 2 && (allowBreak ? first.endsWith("-") : rest.equals("information"))
                            && (first + rest).replace("-", "").equals("XXXXXXX中xyzinformation")
                            && angles.get("中") == 0 && angles.get("x") == 270 && angles.get("f") == 270,
                    "竖排页末移词要保留汉字直立和拉丁字转向 " + first + "/" + rest + " " + angles);
        }
    }

    private void automaticHyphens() throws IOException {
        String styles = LATIN_STYLES.replace("Calibri", "Courier New")
                .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"20\"/><w:lang w:val=\"en-US\"/>")
                .replace("</w:styles>", """
                        <w:style w:type="paragraph" w:styleId="Whole">
                          <w:pPr><w:suppressAutoHyphens/></w:pPr>
                        </w:style></w:styles>""");
        String settings = new String(MODERN, UTF_8).replace("<w:compat>", "<w:autoHyphenation/><w:compat>");
        String link = rel("s1", "settings", "settings.xml");
        String path = "word/settings.xml";
        // Word 同一两端对齐段落，正文净宽从 202.45 增到 202.65 磅才接受词内首断点。
        String narrow = """
                <w:p><w:pPr><w:jc w:val="both"/><w:ind w:right="271"/></w:pPr>
                  <w:r><w:t>This is the second item of the inner list. \\LaTeX allows us now.</w:t></w:r></w:p>
                """;
        var stretch = DocxDocument.open(docs.input(narrow + narrow.replace("271", "267"), "", link,
                Map.of(path, settings.getBytes(UTF_8)), PAGE, styles.replace("Courier New", "Times New Roman")));
        try (var file = docs.pdf(stretch)) {
            String normal = "Thisistheseconditemoftheinnerlist.\\LaTeXallowsusnow.";
            String actual = text(file, 1);
            require(actual.equals(normal + normal.replace("allows", "al-lows")),
                    "现代两端对齐在词界换行和词内首断点之间按可伸展空格宽度选择 " + actual);
        }

        // Word 同文异宽。4178 缇有词内断点时断字，4180 缇可留整词。禁断时仍可借普通空格。
        String tested = """
                <w:p><w:pPr><w:jc w:val="both"/><w:ind w:right="142"/></w:pPr>
                <w:r><w:t>%sjulkaistut TTTTTT</w:t></w:r></w:p>
                """.formatted("rrrr ".repeat(9));
        var fi = DocxDocument.open(docs.input(tested + tested.replace("142", "140")
                + tested.replace("<w:pPr>", "<w:pPr><w:suppressAutoHyphens/>"), "", link,
                Map.of(path, settings.getBytes(UTF_8)), PAGE, styles.replace("Courier New", "Times New Roman")
                        .replace("en-US", "fi-FI").replace("w:val=\"20\"", "w:val=\"24\"")));
        try (var file = docs.pdf(fi)) {
            String prefix = "r".repeat(36);
            String actual = text(file, 1);
            require(actual.equals(prefix + "julkais-tutTTTTTT" + (prefix + "julkaistutTTTTTT").repeat(2)),
                    "自动断点与整词收紧的选择错误 " + actual);
        }

        // 两个候选连字符相互竞争时，后一个断点仍可使用全部压缩量。
        String pairCuts = """
                <w:p><w:pPr><w:jc w:val="both"/><w:ind w:right="1045"/></w:pPr>
                <w:r><w:t>Y042 Anweisung Test-Information ab.</w:t></w:r></w:p>
                """;
        var alternatives = DocxDocument.open(docs.input(pairCuts, "", link, Map.of(path, settings.getBytes(UTF_8)), PAGE,
                styles.replace("Courier New", "Arial").replace("en-US", "de-DE").replace("w:val=\"20\"", "w:val=\"24\"")));
        try (var file = docs.pdf(alternatives)) {
            String actual = text(file, 1);
            require(actual.equals("Y042AnweisungTest-Informa-tionab."), "连字符候选间的压缩余量错误 " + actual);
        }

        // 75 磅，12 个等宽字符。断点跨越 run、书签和内部链接，词中换语言时不拆半个词。
        String row = """
                <w:p><w:pPr><w:widowControl w:val="0"/><w:ind w:right="2820"/></w:pPr>
                  <w:r><w:t>A xyz information</w:t></w:r></w:p>
                """;
        // 等宽 10 磅，一字 6 磅。十个词间空格可借 15 磅。150 磅时保留较短断点，
        // 增至 155 磅后允许收紧词间距，把后一个断点也放进本行。
        String ladder = row.replace("<w:ind w:right=\"2820\"/>", "<w:jc w:val=\"both\"/><w:ind w:right=\"1320\"/>")
                .replace("A xyz information", "A ".repeat(10) + "bestanden");
        var compressed = DocxDocument.open(docs.input(ladder + ladder.replace("1320", "1220"), "", link,
                Map.of(path, settings.getBytes(UTF_8)), PAGE, styles.replace("en-US", "de-DE")));
        try (var file = docs.pdf(compressed)) {
            String prefix = "A".repeat(10);
            String actual = text(file, 1);
            require(actual.equals(prefix + "be-standen" + prefix + "bestan-den"),
                    "两端对齐应按行内余量选择自然断点或收紧后的断点 " + actual);
        }

        String bookmark = "<w:bookmarkStart w:id=\"1\" w:name=\"Target\"/><w:bookmarkEnd w:id=\"1\"/>";
        String mixed = row.replace("information</w:t></w:r>", "infor</w:t></w:r>" + bookmark
                + "<w:hyperlink w:anchor=\"Target\"><w:r><w:rPr><w:i/><w:lang w:val=\"eN-uS\"/></w:rPr>"
                + "<w:t>mation</w:t></w:r></w:hyperlink>");
        String whole = row.replace("<w:pPr>", "<w:pPr><w:pStyle w:val=\"Whole\"/>");
        String enabled = mixed + row.replace("information", "computers") + whole.replace("</w:pPr>",
                "<w:suppressAutoHyphens w:val=\"0\"/></w:pPr>");
        var doc = DocxDocument.open(docs.input(enabled, "", link, Map.of(path, settings.getBytes(UTF_8)), PAGE, styles));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("Axyzinfor-mationAxyzcom-putersAxyzinfor-mation"),
                    "美式断词应同时使用模式与例外，支持跨样式单词和段落解除禁用");
        }
        // Courier New 10 磅，80% 水平缩放、字距 +10 缇。含连字符须容纳 12 个字位，
        // 零宽断点只需 11 个。相差一缇时，自动断字还能回到较早的 in-。
        String scaledLink = """
                <w:p><w:pPr><w:ind w:right="%d"/>%s</w:pPr>%s<w:hyperlink w:anchor="Target">
                  <w:r><w:rPr><w:w w:val="80"/><w:spacing w:val="10"/></w:rPr>
                    <w:t>A xyz infor</w:t>%s<w:t>mation</w:t></w:r></w:hyperlink></w:p>
                """;
        for (String hint : List.of("", "<w:softHyphen/>", "<w:t>\u200B</w:t>")) {
            boolean zero = hint.contains("\u200B");
            for (int delta : List.of(-1, 0, 1)) {
                int width = (zero ? 1166 : 1272) + delta;
                String body = scaledLink.formatted(4320 - width, hint.isEmpty() ? "" : "<w:suppressAutoHyphens/>",
                        bookmark, hint);
                var source = docs.input(body, "", link, Map.of(path, settings.getBytes(UTF_8)), PAGE, styles);
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    var y = positions(file, true);
                    String expected = delta < 0 && hint.isEmpty() ? "Axyzin-formation"
                            : delta >= 0 && !zero ? "Axyzinfor-mation" : "Axyzinformation";
                    require(text(file, 1).equals(expected) && y.get("A").equals(y.get("f")) == (delta >= 0)
                                    && y.get("m") > y.get("A"),
                            "缩放与字距应同时计入断点和成行 " + hint + " " + width + " " + y);
                    if (expected.contains("-")) {
                        var page = file.getPage(0);
                        float x = positions(file).get("-") + 2;
                        float base = page.getMediaBox().getHeight() - y.get("-");
                        require(page.getAnnotations().stream().anyMatch(a -> a instanceof PDAnnotationLink
                                        && a.getRectangle().contains(x, base)),
                                "实际断开的连字符应保留原链接 " + hint + " " + width);
                    }
                }
            }
        }
        String disabled = whole + mixed.replace("eN-uS", "de-DE")
                + row.replace("information", "INFORMATION") + row.replace("</w:pPr>", "<w:wordWrap w:val=\"0\"/></w:pPr>");
        var caps = settings.replace("<w:compat>", "<w:doNotHyphenateCaps/><w:compat>");
        var off = DocxDocument.open(docs.input(disabled, "", link, Map.of(path, caps.getBytes(UTF_8)), PAGE, styles));
        try (var file = docs.pdf(off)) {
            require(text(file, 1).equals("AxyzinformationAxyzinformationAxyzINFORMATIONAxyzinformation"),
                    "禁用、混合语言、大写例外与逐字符换行不应添加连字符");
        }
        String british = row.replace("information", "project");
        String german = mixed.replace("infor", "Hau").replace("mation", "ptautor").replace("eN-uS", "de-AT");
        german = german.replace("<w:r><w:t>A xyz", "<w:r><w:rPr><w:lang w:val=\"de-DE\"/></w:rPr><w:t>A xyz");
        String small = row.replace("2820", "2960").replace("<w:r><w:t>A xyz information",
                "<w:r><w:t xml:space=\"preserve\">A xyz </w:t></w:r><w:r><w:rPr><w:smallCaps/>"
                        + "<w:lang w:val=\"de-DE\"/></w:rPr><w:t>Straße");
        var multi = DocxDocument.open(docs.input(british + german + small + small.replace("Straße", "Straßenbahn"),
                "", link, Map.of(path, settings.getBytes(UTF_8)), PAGE, styles.replace("en-US", "en-GB")));
        try (var file = docs.pdf(multi)) {
            String actual = text(file, 1);
            require(actual.equals("Axyzpro-jectAxyzHaupt-autorAxyzSTRAßEAxyzSTRA-ßENBAHN")
                    && fontSizes(file).get("ß") == 8,
                    "英德跨样式和书签断词须落在源字母边界，德语小型大写保留缩小的 ß " + actual);
        }
        // 其他语言中仍可展开小型大写字母。普通全大写转换也不能被德语小型大写的处理改变。
        var expanded = DocxDocument.open(docs.input(small.replace("de-DE", "en-US") + small.replace("smallCaps", "caps"),
                "", link, Map.of(path, settings.getBytes(UTF_8)), PAGE, styles));
        try (var file = docs.pdf(expanded)) {
            require(text(file, 1).equals("AxyzSTRASSEAxyzSTRASSE"), "不能在同一源字母展开的两个 S 之间断词");
        }
        String method = row.replace("information", "Methode");
        String soft = method.replace("Methode", "Metho</w:t><w:softHyphen/><w:t>de");
        for (boolean legacy : List.of(false, true)) {
            String config = legacy ? settings.replace("15", "14") : settings;
            // 斜杠和连接号两侧的词分别断字，旧兼容模式只对前一词自动断字。
            String pair = row.replace("information", "universitet-rapport")
                    + row.replace("2820", "2580").replace("information", "krav/behov");
            var da = DocxDocument.open(docs.input(pair, "", link, Map.of(path, config.getBytes(UTF_8)), PAGE,
                    styles.replace("en-US", "da-DK")));
            try (var file = docs.pdf(da)) {
                String actual = text(file, 1);
                require(actual.equals("Axyzuni-versitet-rapportAxyzkrav/" + (legacy ? "behov" : "be-hov")),
                        "丹麦语并列词的自动断点未遵从兼容模式 " + actual);
            }
            var de = DocxDocument.open(docs.input(method + soft + whole.replace("information", "Methode"), "", link,
                    Map.of(path, config.getBytes(UTF_8)), PAGE, styles.replace("en-US", "de-DE")));
            try (var file = docs.pdf(de)) {
                String actual = text(file, 1);
                require(actual.equals((legacy ? "AxyzMetho-de" : "AxyzMe-thode") + "AxyzMetho-deAxyzMethode"),
                        "德语新版自动断字不留两个尾字母，显式软连字符与段落禁用应分别保留 " + actual);
            }
        }
        // noProof 随样式继承，显式关闭后恢复断字。跨样式的单词只要一段禁用，就不能拆词。
        String unchecked = styles.replace("</w:rPr></w:rPrDefault>", "<w:noProof/></w:rPr></w:rPrDefault>");
        String checked = row.replace("<w:r>", "<w:r><w:rPr><w:noProof w:val=\"0\"/></w:rPr>");
        var proof = DocxDocument.open(docs.input(row + checked, "", link, Map.of(path, settings.getBytes(UTF_8)),
                PAGE, unchecked));
        try (var file = docs.pdf(proof)) {
            require(text(file, 1).equals("AxyzinformationAxyzinfor-mation"), "未区分 noProof 的继承和局部覆盖");
        }
        var partial = DocxDocument.open(docs.input(german.replace("<w:i/>", "<w:i/><w:noProof/>"), "", link,
                Map.of(path, settings.getBytes(UTF_8)), PAGE, styles));
        try (var file = docs.pdf(partial)) {
            require(text(file, 1).equals("AxyzHauptautor"), "部分禁用校对的德语词不应自动断字");
        }
        for (String lang : List.of("", "en", "en-NZ", "en-US")) {
            String style = styles.replace("<w:lang w:val=\"en-US\"/>", lang.isEmpty() ? "" : "<w:lang w:val=\"" + lang + "\"/>");
            String flags = lang.equals("en-US") ? new String(MODERN, UTF_8) : settings;
            var plain = DocxDocument.open(docs.input(row, "", link, Map.of(path, flags.getBytes(UTF_8)), PAGE, style));
            try (var file = docs.pdf(plain)) {
                require(text(file, 1).equals("Axyzinformation"), "自动断词必须由文档开启并有匹配的语言规则");
            }
        }
        String series = row.replace("2820", "2600").replace("information", "information information information");
        var seriesDoc = DocxDocument.open(docs.input(para("X").repeat(6) + series, "", link,
                Map.of(path, settings.getBytes(UTF_8)), PAGE, styles));
        try (var file = docs.pdf(seriesDoc)) {
            require(text(file, 1).equals("XXXXXXAxyzinfor-") && text(file, 2).equals("mationinfor-mationinfor-mation"),
                    "连续行断词且页尾只能放下两行时只回退一次，不能把整段搬到下页");
        }
        String limit = settings.replace("<w:compat>", "<w:consecutiveHyphenLimit w:val=\"1\"/><w:compat>");
        var limited = DocxDocument.open(docs.input(series, "", link, Map.of(path, limit.getBytes(UTF_8)), PAGE, styles));
        try (var file = docs.pdf(limited)) {
            require(text(file, 1).equals("Axyzinfor-mationinformationinformation"), "连续断词上限应让下一行保留完整单词");
        }
        String zone = settings.replace("<w:compat>", "<w:hyphenationZone w:val=\"2400\"/><w:compat>");
        for (boolean legacy : List.of(false, true)) {
            String config = legacy ? zone.replace("15", "14") : zone;
            var zoned = DocxDocument.open(docs.input(row, "", link, Map.of(path, config.getBytes(UTF_8)), PAGE, styles));
            try (var file = docs.pdf(zoned)) {
                require(text(file, 1).equals(legacy ? "Axyzinformation" : "Axyzinfor-mation"),
                        "断字区只影响旧兼容模式");
            }
        }
        String flag = "<w:compatSetting w:uri=\"http://schemas.microsoft.com/office/word\" w:name=\"%s\" w:val=\"%s\"/>";
        bottomWordColumns(row, styles, settings.replace("</w:compat>",
                flag.formatted("useWord2013TrackBottomHyphenation", "0") + "</w:compat>"));
        // 四行正文的前两行都以显式软连字符断开，页尾仅有两行空间，文档关闭自动断字。
        String manual = para("X").repeat(6) + """
                <w:p><w:pPr>%s<w:ind w:right="2880"/></w:pPr>
                  <w:r><w:t>Alpha frag</w:t><w:softHyphen/><w:t>ment char</w:t>
                  <w:softHyphen/><w:t>acter third end fourth</w:t></w:r></w:p>
                """;
        for (String behavior : List.of("", flag.formatted("useWord2013TrackBottomHyphenation", "0"),
                flag.formatted("allowHyphenationAtTrackBottom", "1"))) {
            String config = settings.replace("</w:compat>", behavior + "</w:compat>");
            if (!behavior.isEmpty()) verticalBottomWord(styles, config, row);
            String last = behavior.isEmpty() ? "" : behavior.contains("allowHyphenation") ? "Axyzinfor-" : "Axyz";
            var end = DocxDocument.open(docs.input(para("X").repeat(7) + row, "", link,
                    Map.of(path, config.getBytes(UTF_8)), PAGE, styles));
            try (var file = docs.pdf(end)) {
                String first = text(file, 1);
                require(file.getNumberOfPages() == 2 && first.equals("XXXXXXX" + last)
                        && (first + text(file, 2)).replace("-", "").equals("XXXXXXXAxyzinformation"),
                        "依兼容设置在页末移动整行、移词或保留断点，原词不重不漏");
            }
            String flags = new String(MODERN, UTF_8).replace("</w:compat>", behavior + "</w:compat>");
            for (boolean widow : List.of(true, false)) {
                String body = manual.formatted(widow ? "" : "<w:widowControl w:val=\"0\"/>");
                var source = docs.input(body, "", link, Map.of(path, flags.getBytes(UTF_8)), PAGE, styles);
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    String first = text(file, 1);
                    String kept = !behavior.isEmpty() ? "Alphafrag-mentchar-" : widow ? "" : "Alphafrag-";
                    require(file.getNumberOfPages() == 2 && first.equals("XXXXXX" + kept)
                                    && (first + text(file, 2)).equals("XXXXXXAlphafrag-mentchar-acterthirdendfourth"),
                            "手动断点的页底处理须遵从兼容选项和孤行控制 " + behavior + "/" + widow + " " + first);
                }
            }
        }
        // 六行两栏，第三行以软连字符结束。禁止栏尾断词时应再给左栏一行，
        // 不能先按 3+3 定高，落栏时才撤回第三行，丢给下一页。
        for (boolean allow : List.of(false, true)) for (int pitch : List.of(239, 240, 241)) {
            String flags = new String(MODERN, UTF_8).replace("</w:compat>", (allow
                    ? flag.formatted("allowHyphenationAtTrackBottom", "1") : "") + "</w:compat>");
            String body = """
                    <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/><w:ind w:right="480"/>
                      <w:sectPr>%s<w:cols w:num="2" w:space="480"/></w:sectPr></w:pPr>
                      <w:r><w:t>X</w:t><w:br/><w:t>Alpha frag</w:t><w:softHyphen/><w:t>ment char</w:t>
                      <w:softHyphen/><w:t>acter third end fourth</w:t><w:br/><w:t>Z</w:t></w:r></w:p>
                    """.formatted(pitch, PAGE) + para("Q");
            var source = docs.input(body, "<w:type w:val=\"continuous\"/>", link,
                    Map.of(path, flags.getBytes(UTF_8)), PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("XAlphafrag-mentchar-acterthirdendfourthZQ")
                                && x.get("m") < 120 && (x.get("i") > 120) == allow && x.get("Z") > 120,
                        "均栏试高和落栏应共用栏尾断词约束 " + allow + "/" + pitch + " " + x);
            }
        }
        bottomCellHyphen();
    }

    // 两格都还有八行，页尾只够三行。左格末词带软连字符，右格按显式换行独立消耗。
    private void bottomCellHyphen() throws IOException {
        String cell = """
                <w:tc><w:tcPr><w:tcW w:w="800" w:type="dxa"/></w:tcPr>
                <w:p><w:pPr><w:widowControl w:val="0"/><w:spacing w:line="320" w:lineRule="exact"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Courier New" w:hAnsi="Courier New"/><w:sz w:val="20"/></w:rPr>
                    <w:t>%s</w:t></w:r></w:p>%s</w:tc>
                """;
        String left = String.join("</w:t><w:softHyphen/><w:t>", "AAAAA", "BBBBB", "CCCCC", "DDDDD", "EEEEE",
                "FFFFF", "GGGGG", "HHHHH");
        String right = String.join("</w:t><w:br/><w:t>", "KKKKK", "LLLLL", "MMMMM", "NNNNN", "OOOOO",
                "PPPPP", "QQQQQ", "RRRRR");
        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="1600"/><w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid><w:gridCol w:w="800"/><w:gridCol w:w="800"/></w:tblGrid>
                <w:tr>%s%s</w:tr></w:tbl>
                """.formatted(cell.formatted(left, "<w:p/>"), cell.formatted(right, ""));
        for (boolean allow : List.of(false, true)) {
            byte[] settings = allow ? new String(MODERN, UTF_8).replace("</w:compat>",
                    "<w:compatSetting w:name=\"allowHyphenationAtTrackBottom\" w:val=\"1\""
                            + " w:uri=\"http://schemas.microsoft.com/office/word\"/></w:compat>").getBytes(UTF_8) : MODERN;
            var input = docs.input(para("X").repeat(4) + table, "", rel("s1", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings));
            try (var file = docs.pdf(DocxDocument.open(input))) {
                String first = text(file, 1);
                StringBuilder all = new StringBuilder();
                for (int page = 1; page <= file.getNumberOfPages(); page++) all.append(text(file, page));
                require(first.contains("BBBBB-") && first.contains("CCCCC") == allow && first.contains("MMMMM")
                                && !first.contains("NNNNN")
                                && all.toString().replaceAll("[^A-H]", "").equals("AAAAABBBBBCCCCCDDDDDEEEEEFFFFFGGGGGHHHHH")
                                && all.toString().replaceAll("[^K-R]", "").equals("KKKKKLLLLLMMMMMNNNNNOOOOOPPPPPQQQQQRRRRR"),
                        "页底退行不能连带邻格或重复退让 " + allow + "/" + first + "/" + all);
            }
        }
    }

    private void bottomWordColumns(String row, String styles, String settings) throws IOException {
        String side = rectangle(SQUARE_WRAP, 18, 14, 20)
                .replace("relativeFrom=\"column\"><wp:posOffset>0", "relativeFrom=\"page\"><wp:posOffset>2311400")
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
        String header = """
                <w:hdr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <w:p><w:pPr><w:spacing w:line="20" w:lineRule="exact"/></w:pPr>%s</w:p></w:hdr>
                """.formatted(W, side);
        String columns = """
                <w:cols w:num="2" w:equalWidth="0"><w:col w:w="4320" w:space="300"/><w:col w:w="4320"/></w:cols>
                """;
        var parts = Map.of("word/settings.xml", settings.getBytes(UTF_8), "word/header1.xml", header.getBytes(UTF_8));
        var links = rel("s1", "settings", "settings.xml") + rel("h", "header", "header1.xml");
        // 七行后只差一缇时先换栏，断词资格随新栏恢复。余量足够则仅移末词，同页标记跟随段尾。
        for (int height : List.of(2399, 2400, 2401)) {
            String page = "<w:headerReference w:type=\"default\" r:id=\"h\"/>"
                    + PAGE.replace("4800", "9420").replace("2400", Integer.toString(height));
            String body = para("X").repeat(7) + row.replace("<w:pPr>", "<w:pPr><w:keepNext/>") + para("Z");
            var source = docs.input(body, columns, links, parts, page, styles);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                var raw = text(file, 1);
                require(file.getNumberOfPages() == 1 && raw.equals("XXXXXXXAxyz"
                                + (height < 2400 ? "infor-mation" : "information") + "Z")
                                && x.get("f") > 240 && x.get("Z") > 240 && (x.get("A") > 240) == (height < 2400),
                        "页眉绕排与栏底退词应共用断点 " + height + " " + raw + " " + x);
            }
        }
    }
}

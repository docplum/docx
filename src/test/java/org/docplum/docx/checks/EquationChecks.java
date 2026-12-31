package org.docplum.docx.checks;

import org.docplum.docx.DocxDocument;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.checkMissingSymbols;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.LATIN_STYLES;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.TABLE_PADDING;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;

/** 公式、编号、运算符和公式区几何。 */
public record EquationChecks(DocxFixtures docs) {
    public void run() throws IOException {
        numberedEquations();
        equations();
        equationLayout();
        revisedEquations();
        nestedInlines();
    }

    // 框内的分式和链接递归排版。回到外层后，页码域和换行仍使用原段落的位置。
    private void nestedInlines() throws IOException {
        String body = """
                <w:p/><w:p/>
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="%s"/></w:pPr>
                  <w:bookmarkStart w:id="42" w:name="Target"/><w:r><w:t>A</w:t></w:r><w:bookmarkEnd w:id="42"/>
                  <w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                    <v:rect style="width:62pt;height:30pt" stroked="f">
                      <v:textbox inset="2pt,2pt,2pt,2pt"><w:txbxContent><w:p>
                        <w:r><w:t>B</w:t></w:r><m:oMath><m:f><m:num><m:r><m:t>2</m:t></m:r></m:num>
                          <m:den><m:r><m:t>3</m:t></m:r></m:den></m:f></m:oMath>
                        <w:hyperlink w:anchor="Target"><w:r><w:t>C</w:t></w:r></w:hyperlink>
                      </w:p></w:txbxContent></v:textbox>
                    </v:rect>
                  </w:pict></w:r>
                  <w:fldSimple w:instr="PAGE"><w:r><w:t>1</w:t></w:r></w:fldSimple>
                  <w:r><w:t>D</w:t><w:br/><w:t>E</w:t></w:r>
                </w:p>
                """;
        for (String rule : List.of("auto", "exact")) {
            var document = DocxDocument.open(docs.modern(body.formatted(rule)));
            try (var pdf = docs.pdf(document)) {
                var x = positions(pdf);
                var y = positions(pdf, true);
                require(pdf.getNumberOfPages() == 1 && text(pdf, 1).equals("AB23C1DE")
                                && x.get("A") < x.get("B") && x.get("C") < x.get("1") && x.get("1") < x.get("D")
                                && y.get("2") < y.get("3") && y.get("E") > y.get("D"),
                        "框内分式或框外域与换行错位 " + rule + x + y);
                var links = pdf.getPage(0).getAnnotations();
                // 12 磅固定行距会裁去 30 磅高的行内框上部，不能留下悬空点击区。
                if (rule.equals("exact")) require(links.isEmpty(), "裁掉的框内文字仍可点击");
                else require(links.size() == 1 && links.get(0) instanceof PDAnnotationLink link
                                && link.getDestination() instanceof PDPageDestination target && target.retrievePageNumber() == 0,
                        "框内链接未指回正文书签");
            }
        }
    }

    private void revisedEquations() throws IOException {
        String right = """
                <m:oMathPara><m:oMathParaPr><m:jc m:val="right"/></m:oMathParaPr>
                  <m:oMath>%s</m:oMath></m:oMathPara>
                """;
        String run = "<m:r><m:t>%s</m:t></m:r>";
        String pair = "<m:r><m:t>%s</m:t><w:br/><m:t>%s</m:t></m:r>";
        String deleted = "<w:del w:id=\"0\" w:author=\"A\"><w:r><w:delText>X</w:delText></w:r></w:del>";
        String added = "<w:ins w:id=\"%d\" w:author=\"A\">%s</w:ins>";
        String space = "<w:r><w:t xml:space=\"preserve\"> </w:t></w:r>";
        String body = "<w:p>" + deleted + right.formatted(run.formatted("1")) + "</w:p>"
                + "<w:p>" + added.formatted(1, right.formatted(pair.formatted("2", "3"))) + "</w:p>"
                + "<w:p>" + right.formatted(added.formatted(2, pair.formatted("4", "5"))) + "</w:p>"
                + "<w:p>" + space + right.formatted(run.formatted("6")) + "</w:p>";
        var document = DocxDocument.open(docs.modern(body));
        try (var file = docs.pdf(document)) {
            var x = positions(file);
            var y = positions(file, true);
            require(text(file, 1).equals("123456") && x.get("6") < 40
                            && y.get("3") > y.get("2") && y.get("5") > y.get("4")
                            && List.of("1", "2", "3", "4", "5").stream().allMatch(k -> x.get(k) > 200),
                    "修订后的公式应按可见内容独立对齐，保留手动换行和段首显式空格 " + x + y);
        }
    }

    private void equationLayout() throws IOException {
        String numbering = """
                <w:numbering xmlns:w="%s">
                  <w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0">
                    <w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="%%1."/>
                    <w:pPr><w:tabs><w:tab w:val="num" w:pos="720"/></w:tabs>
                      <w:ind w:left="720" w:hanging="720"/></w:pPr>
                  </w:lvl></w:abstractNum>
                  <w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num>
                </w:numbering>
                """.formatted(W);
        String numbered = """
                <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
                  <m:oMath><m:r><m:t>5</m:t></m:r></m:oMath></w:p>
                <w:p><w:pPr><w:numPr><w:numId w:val="1"/></w:numPr></w:pPr>
                  <m:oMathPara><m:oMathParaPr><m:jc m:val="right"/></m:oMathParaPr>
                    <m:oMath><m:r><m:t>6</m:t></m:r></m:oMath></m:oMathPara><w:r><w:br/></w:r>
                  <m:oMathPara><m:oMathParaPr><m:jc m:val="right"/></m:oMathParaPr>
                    <m:oMath><m:r><m:t>7</m:t></m:r></m:oMath></m:oMathPara></w:p>
                <w:p><w:pPr><w:numPr><w:numId w:val="0"/></w:numPr></w:pPr>
                  <m:oMath><m:r><m:t>8</m:t></m:r></m:oMath></w:p>
                """;
        var list = DocxDocument.open(docs.input(numbered, "", rel("n", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", numbering.getBytes(UTF_8))));
        try (var file = docs.pdf(list)) {
            var x = positions(file);
            require(Math.abs(x.get("5") - 48) < 1 && Math.abs(x.get("6") - 48) < 1
                    && x.get("7") > 200 && x.get("8") > 100 && x.get("8") < 130,
                    "有效编号只影响首行公式，换行后应恢复显式对齐，取消编号不占位 " + x);
        }

        String array = """
                <w:p><m:oMath><m:eqArr>
                  <m:e><m:r><m:t>1&amp;=3</m:t></m:r></m:e>
                  <m:e><m:r><m:t>222</m:t></m:r><m:r><m:t>&amp;=4</m:t></m:r></m:e>
                </m:eqArr></m:oMath></w:p>
                <w:p><m:oMath><m:eqArr>
                  <m:e><m:r><m:rPr><m:nor/></m:rPr><m:t>R&amp;D</m:t></m:r></m:e>
                  <m:e><m:f><m:num><m:r><m:t>5&amp;6</m:t></m:r></m:num>
                    <m:den><m:r><m:t>7</m:t></m:r></m:den></m:f></m:e>
                </m:eqArr></m:oMath></w:p>
                """;
        var equations = DocxDocument.open(docs.input(array, "", "", Map.of(), PAGE, STYLES.replace("exact", "auto")));
        try (var file = docs.pdf(equations)) {
            var x = positions(file);
            var body = text(file, 1);
            require(Math.abs(x.get("1") - x.get("2")) < .2f && Math.abs(x.get("3") - x.get("4")) < .2f
                    && body.contains("R&D") && body.contains("5&6") && body.chars().filter(c -> c == '&').count() == 2,
                    "阵列按数学对齐点分列，保留普通文本和分子中的 & " + body + x);
        }

        String phantom = """
                <w:p><w:r><w:t>X</w:t></w:r><m:oMath><m:phant><m:phantPr>%s</m:phantPr>
                  <m:e><m:r><m:t>%s</m:t></m:r></m:e></m:phant></m:oMath><w:r><w:t>%s</w:t></w:r></w:p>
                """;
        String hidden = "<m:show m:val=\"0\"/>";
        var spaces = DocxDocument.open(docs.input(phantom.formatted("", "777", "A")
                + phantom.formatted(hidden, "888", "B") + phantom.formatted(hidden + "<m:zeroWid/>", "999", "C"),
                "", "", Map.of()));
        try (var file = docs.pdf(spaces)) {
            var x = positions(file);
            require(x.containsKey("7") && !x.containsKey("8") && !x.containsKey("9")
                    && Math.abs(x.get("A") - x.get("B")) < .2f && x.get("B") - x.get("C") > 5,
                    "隐藏公式的可见性与占位宽度应独立 " + x);
        }
    }

    private void numberedEquations() throws IOException {
        String array = """
                <m:oMath><m:eqArr><m:eqArrPr><m:maxDist m:val="1"/></m:eqArrPr>
                  <m:e><m:r><m:t>4#</m:t></m:r><m:d><m:e><m:r><m:t>1</m:t></m:r></m:e></m:d></m:e>
                  <m:e><m:r><m:t>5#2</m:t></m:r></m:e>
                </m:eqArr></m:oMath>
                """;
        String body = "<w:p><m:oMathPara>" + array + "</m:oMathPara></w:p>";
        var eq = DocxDocument.open(docs.modern(body));
        try (var file = docs.pdf(eq)) {
            var x = positions(file);
            var y = positions(file, true);
            require(text(file, 1).equals("4(1)52") && Math.abs(x.get("4") - x.get("5")) < .2f
                            && Math.abs(x.get("4") - 118) < 4 && x.get("1") > 210 && x.get("2") > x.get("1")
                            && Math.abs(y.get("4") - y.get("1")) < .2f && y.get("5") > y.get("1"),
                    "显示公式应以行净宽居中，编号靠右并在同一行复制 " + text(file, 1) + x + y);
        }
        for (int page : List.of(2399, 2400, 2401)) {
            var narrow = docs.input(body, "", rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    PAGE.replace("4800", Integer.toString(page)), STYLES);
            try (var file = docs.pdf(DocxDocument.open(narrow))) {
                var x = positions(file);
                require(text(file, 1).equals("4(1)52") && x.get("2") > 99 && x.get("2") < 108 && x.get("4") < 61,
                        "公式和编号都应适应纸宽变化 " + page + x);
            }
        }
        String source = "<m:r><m:t>4#</m:t></m:r>";
        for (String literal : List.of(body.replace("m:val=\"1\"", "m:val=\"0\""),
                "<w:p><w:r><w:t>A</w:t></w:r>" + array + "</w:p>",
                body.replace(source, "<m:d><m:e>" + source + "</m:e></m:d>"),
                body.replace(source, source.replace("4#", "4\\#")),
                body.replace(source, source.replace("4#", "4##")),
                body.replace(source, source.replace("<m:r>", "<m:r><m:rPr><m:nor/></m:rPr>")),
                body.replace(source, source.replace("<m:r>", "<m:r><m:rPr><m:lit/></m:rPr>")))) {
            var doc = DocxDocument.open(docs.modern(literal));
            try (var file = docs.pdf(doc)) {
                require(text(file, 1).contains("#"),
                        "行内、嵌套、转义及普通文本中的字面 # 不应被编号识别吞掉 " + literal);
            }
        }
    }

    private void mathBand() throws IOException {
        String style = LATIN_STYLES.replace("Calibri", "Cambria Math").replace("exact", "auto")
                .replace("w:val=\"18\"", "w:val=\"20\"");
        String row = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="exact"/></w:pPr>%s</w:p>
                <w:p><m:oMathPara><m:oMathParaPr><m:jc m:val="left"/></m:oMathParaPr>
                  <m:oMath><m:r><m:t>1111111111+</m:t></m:r>
                    <m:f><m:num><m:r><m:t>422222222222</m:t></m:r></m:num>
                      <m:den><m:r><m:t>533333333333</m:t></m:r></m:den></m:f>
                  </m:oMath>
                </m:oMathPara></w:p>
                """;
        for (String mode : List.of("before", "after", "repeat")) for (boolean beside : new boolean[]{true, false}) {
            String settings = """
                    <w:settings xmlns:w="%s" xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math">
                      <w:compat><w:compatSetting w:name="compatibilityMode" w:val="14"/></w:compat>
                      <m:mathPr><m:brkBin m:val="%s"/></m:mathPr>
                    </w:settings>
                    """.formatted(W, mode);
            String side = rectangle(SQUARE_WRAP, 90, 26, beside ? 27 : 50);
            var source = docs.input(row.formatted(side) + para("Z"), "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE, style);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                var y = positions(file, true);
                String signs = beside && mode.equals("repeat") ? "++" : "+";
                boolean moved = beside && !mode.equals("after");
                require(text(file, 1).equals("1111111111" + signs + "422222222222533333333333Z")
                                && (x.get("5") >= 107) == beside && (y.get("4") > y.get("1")) == beside
                                && (y.get("+") > y.get("1")) == moved && y.get("Z") > y.get("5"),
                        "高分式侧绕应保留已选前缀、算符和后续文字 " + mode + " " + beside + " " + x + " " + y);
            }
        }
    }

    private void matrixPageHeight(String array, String style) throws IOException {
        String header = """
                <w:hdr xmlns:w="%s"><w:p><w:pPr><w:spacing w:line="1680" w:lineRule="exact"/></w:pPr>
                <w:r><w:t>H</w:t></w:r></w:p></w:hdr>
                """.formatted(W);
        String page = PAGE.replace("2400", "4800");
        for (int gap : List.of(1619, 1620, 1621)) {
            var body = para("P") + array.replace("1080", String.valueOf(gap))
                    .replace("<w:p>", "<w:p><w:pPr><w:pageBreakBefore/></w:pPr>");
            // 只有第二页的净高决定是否收紧矩阵。首页页眉不能影响第二页的行距。
            for (boolean shortPage : List.of(true, false)) {
                String ref = "<w:headerReference w:type=\"%s\" r:id=\"h\"/>";
                var parts = Map.of("word/header1.xml", header.getBytes(UTF_8));
                String link = rel("h", "header", "header1.xml");
                var swapped = ref.formatted(shortPage ? "default" : "first") + page + "<w:titlePg/>";
                var fixed = shortPage ? ref.formatted("default") + page : page;
                try (var control = docs.pdf(DocxDocument.open(docs.input(body, "", link, parts, fixed, style)));
                     var actual = docs.pdf(DocxDocument.open(docs.input(body, "", link, parts, swapped, style)))) {
                    var y = positions(actual, true, 2);
                    var expected = positions(control, true, 2);
                    float step = y.get("2") - y.get("1");
                    require(actual.getNumberOfPages() == 2 && y.equals(expected) && y.get("3") < 240
                                    && (shortPage ? step > 0 && step < gap / 20f : Math.abs(step - gap / 20f) < .2),
                            "等宽异高跨页公式应按落页净高重测 " + expected + " / " + y);
                }
            }
        }
    }

    private void equations() throws IOException {
        String automatic = STYLES.replace("exact", "auto");
        if (docs.hasFont("Cambria.ttc")) {
            mathBand();
            String mathStyle = LATIN_STYLES.replace("Calibri", "Cambria Math").replace("exact", "auto")
                    .replace("w:val=\"18\"", "w:val=\"24\"");
            String display = "<w:p><m:oMathPara><m:oMath>%s</m:oMath></m:oMathPara></w:p>";
            String plain = "<m:r><m:rPr><m:sty m:val=\"p\"/></m:rPr><m:t>%s</m:t></m:r>";
            // Word 12 磅 Cambria Math 的实际进宽 149.207 磅。先四舍五入到整缇会多接纳一行。
            for (int width : List.of(2984, 2985, 2986)) {
                var eq = display.formatted(plain.formatted("1234+3456+5678+7890"));
                var shape = PAGE.replace("4800", Integer.toString(480 + width));
                try (var file = docs.pdf(DocxDocument.open(docs.input(eq, "", "", Map.of(), shape, mathStyle)))) {
                    var y = positions(file, true);
                    require(text(file, 1).equals("1234+3456+5678+7890") && (y.get("0") > y.get("1")) == (width < 2985),
                            "按显示公式净宽断行，断点两侧不可丢字或重字 " + width + y);
                }
            }
            // 不换行空格仍有进宽，并不会把后面的加号变成一元正号。
            for (String space : List.of("\u00a0", "\u202f")) {
                var exp = "1234+3456" + space + "+5678+7890";
                var eq = display.formatted(plain.formatted(exp));
                var doc = DocxDocument.open(docs.input(eq, "", "", Map.of(), PAGE.replace("4800", "3465"), mathStyle));
                try (var file = docs.pdf(doc)) {
                    var y = positions(file, true);
                    require(y.get("0") > y.get("1"),
                            "公式空格误作运算符 " + (int) space.charAt(0) + y);
                }
            }
            // 同一独立公式自动折行后的两行合计需 563 缇。显式换行允许两行分在两页。
            String shortPage = PAGE.replace("4800", "2980");
            String first = "1234+3456", second = "+5678+7890";
            for (int room : List.of(562, 563, 564)) {
                String prefix = """
                        <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr><w:r><w:t>X</w:t></w:r></w:p>
                        """.formatted(1920 - room);
                for (boolean hard : List.of(false, true)) {
                    String math = hard ? plain.formatted(first) + "<m:r><w:br/></m:r>" + plain.formatted(second)
                            : plain.formatted(first + second);
                    String eq = display.formatted(math).replace("<w:p>", "<w:p><w:pPr><w:widowControl w:val=\"0\"/></w:pPr>");
                    var source = docs.input(prefix + eq, "", rel("config", "settings", "settings.xml"),
                            Map.of("word/settings.xml", MODERN), shortPage, mathStyle);
                    try (var file = docs.pdf(DocxDocument.open(source))) {
                        String one = text(file, 1);
                        String two = file.getNumberOfPages() == 2 ? text(file, 2) : "";
                        String expected = room >= 563 ? first + second : hard ? first : "";
                        require(one.equals("X" + expected) && (one + two).equals("X" + first + second),
                                "公式断点跨页 " + room + " 硬换行 " + hard + " " + one + "|" + two);
                    }
                }
            }
            String mathPage = PAGE.replace("4800", "3880");
            for (String mode : List.of("before", "after", "repeat")) {
                String settings = """
                        <w:settings xmlns:w="%s" xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math">
                          <m:mathPr><m:brkBin m:val="%s"/><m:wrapIndent m:val="1440"/></m:mathPr>
                        </w:settings>
                        """.formatted(W, mode);
                String expression = "A=1234+3456+5678−7890+8912";
                var eq = docs.input(display.formatted(plain.formatted(expression)), "", rel("config", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8)), mathPage, mathStyle);
                try (var file = docs.pdf(DocxDocument.open(eq))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    boolean after = mode.equals("after");
                    require(text(file, 1).equals(mode.equals("repeat") ? expression.replace("−", "−−") : expression)
                                    && Math.abs(x.get(after ? "7" : "−") - x.get("A") - 72) < .1f
                                    && (y.get("−") > y.get("A")) != after,
                            "按算符归属断开，续行缩进参与整组居中 " + mode + text(file, 1) + x + y);
                }
            }
            String factor = "<m:d><m:e><m:f><m:num>" + plain.formatted("P") + "</m:num><m:den>"
                    + plain.formatted("F") + "</m:den></m:f>" + plain.formatted(",3") + "</m:e></m:d>";
            var multi = display.formatted(plain.formatted("D=1234") + factor + plain.formatted("+5678")
                    + factor + plain.formatted("+9012") + factor);
            try (var file = docs.pdf(DocxDocument.open(docs.input(multi, "", "", Map.of(), mathPage, mathStyle)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("D") - 17.71f) < .15f && Math.abs(x.get("+") - x.get("D") - 72) < .1f
                                && y.get("9") > y.get("D"),
                        "多参数定界符与分数后的逗号须按实际字距选择断点 " + x + y);
            }
            // 独立公式在双向段落内仍按数学顺序排，不能把每个断点的候选片段各自反向。
            for (boolean bidi : List.of(false, true)) {
                String eq = """
                        <w:p><w:pPr><w:bidi w:val="%s"/></w:pPr><m:oMathPara>
                        <m:oMathParaPr><m:jc m:val="left"/></m:oMathParaPr><m:oMath>%s</m:oMath></m:oMathPara></w:p>
                        """.formatted(bidi, plain.formatted("∇×E(r)=0."));
                try (var file = docs.pdf(DocxDocument.open(docs.input(eq, "", "", Map.of(), mathPage, mathStyle)))) {
                    var x = positions(file);
                    require(text(file, 1).equals("∇×E(r)=0.") && Math.abs(x.get("∇") - 12) < .1f
                                    && Math.abs(x.get("×") - x.get("∇") - 9.82f) < .1f,
                            "独立公式的方向和二元算符间距 " + bidi + x);
                }
            }
            // 段落缩进在窄格内可以释放。真正不可拆的长数及其行首等号仍需撑宽该列。
            String cellFormula = """
                    <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="6000"/>%s</w:tblPr>
                      <w:tblGrid><w:gridCol w:w="2400"/><w:gridCol w:w="3600"/></w:tblGrid>
                      <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2400"/></w:tcPr>
                        <w:p><w:pPr><w:ind w:left="2100"/></w:pPr><m:oMathPara><m:oMath>%s</m:oMath></m:oMathPara></w:p></w:tc>
                        <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3600"/></w:tcPr>%s</w:tc></w:tr>
                      <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2400"/></w:tcPr>%s</w:tc>
                        <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3600"/></w:tcPr>%s</w:tc></w:tr>
                    </w:tbl>
                    """;
            for (boolean longNumber : List.of(false, true)) {
                String eq = plain.formatted(longNumber ? "C=1234567890123456789" : "A=1234");
                var body = cellFormula.formatted(TABLE_PADDING.replace("108", "100"), eq, para("B"), para("U"), para("V"));
                var shape = PAGE.replace("4800", "12000");
                var source = docs.input(body, "", rel("c", "settings", "settings.xml"),
                        Map.of("word/settings.xml", MODERN), shape, mathStyle);
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    var x = positions(file);
                    require(Math.abs(x.get("V") - x.get("U") - (longNumber ? 148.56f : 120)) < .15f,
                            "独立公式按断点两侧实际占宽约束列宽 " + x);
                }
            }
            String vector = """
                    <w:p><w:r><w:t>A</w:t></w:r><m:oMath>
                      <m:acc><m:accPr><m:chr m:val="&#x20D7;"/></m:accPr>
                        <m:e><m:r><m:t>i</m:t></m:r></m:e></m:acc>
                    </m:oMath><w:r><w:t>B</w:t></w:r></w:p>
                    <w:p><w:r><w:t>C</w:t></w:r><m:oMath>
                      <m:acc><m:accPr><m:chr m:val="&#x20D7;"/></m:accPr>
                        <m:e><m:r><m:t>AB</m:t></m:r></m:e></m:acc>
                    </m:oMath><w:r><w:t>D</w:t></w:r></w:p>
                    """;
            String numeric = """
                    <w:p><w:r><w:t>X</w:t></w:r><m:oMath>
                      <m:sSup><m:e><m:r><w:rPr><w:rFonts w:ascii="%s"/></w:rPr><m:t>123456</m:t></m:r></m:e>
                        <m:sup><m:r><m:t>%s</m:t></m:r></m:sup></m:sSup>
                    </m:oMath><w:r><w:t>%s</w:t></w:r></w:p>
                    """;
            String body = vector + numeric.formatted("Courier New", "7", "Y") + numeric.formatted("Cambria Math", "8", "Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, automatic)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(x.containsKey("\u20d7") && x.containsKey("𝑖") && x.containsKey("𝐵")
                                && x.get("B") - x.get("𝑖") < 3.1f && x.get("\u20d7") > x.get("𝐵")
                                && Math.abs(x.get("D") - x.get("\u20d7") - 3.31f) < .1f
                                && y.get("\u20d7") < y.get("𝐵"),
                        "窄字母上方的矢量箭头不能增宽主体，多字母箭头应延伸到右端 " + x + y);
                require(x.get("Y") - x.get("Z") > 2.4f
                                && y.get("Y") - y.get("7") > y.get("Z") - y.get("8") + .15f,
                        "显式 Courier New 数字的进宽和上标位置应按实际字体计算 " + x + y);
            }
            String term = "<w:p><w:r><w:t>X</w:t></w:r><m:oMath><m:r>%s<m:t>%s</m:t></m:r></m:oMath></w:p>";
            String normal = "<m:rPr><m:nor/></m:rPr>";
            String operators = term.formatted("", "1∙2") + term.formatted(normal, "1∙3")
                    + term.formatted("", "∙4") + term.formatted(normal, "∙5")
                    + term.formatted("", "−6") + term.formatted(normal, "−7")
                    + term.formatted("", "1:8") + term.formatted(normal, "1:9");
            // 比较运算符间距时，普通文本与数学文本须使用相同的字形宽度。
            String mathFont = LATIN_STYLES.replace("exact", "auto").replace("Calibri", "Cambria Math");
            String symbols = """
                    <w:p xmlns:ex="http://schemas.microsoft.com/office/word/2015/wordml/symex"
                         xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
                      <m:oMath>
                        <m:r><w:sym w:font="Symbol" w:char="F044"/><m:t>1</m:t>
                          <w:sym w:font="Symbol" w:char="002D"/><w:sym w:font="Symbol" w:char="F071"/></m:r>
                        <m:sSub><m:e><m:r><w:sym w:font="Symbol" w:char="F074"/></m:r></m:e>
                          <m:sub><m:r><w:sym w:font="Symbol" w:char="F06D"/></m:r></m:sub></m:sSub>
                        <m:r><w:rPr><w:vanish/></w:rPr><w:sym w:font="Symbol" w:char="F061"/></m:r>
                        <m:r><ex:sym w:font="Symbol" w:char="F062"/><mc:AlternateContent>
                          <mc:Choice Requires="ex"><ex:symEx ex:font="Cambria Math" ex:char="0001D400"/></mc:Choice>
                          <mc:Fallback><w:t>old</w:t></mc:Fallback>
                        </mc:AlternateContent></m:r>
                      </m:oMath>
                    </w:p>
                    """;
            var marked = DocxDocument.open(docs.input(symbols, "", "", Map.of(), PAGE, mathFont));
            try (var file = docs.pdf(marked)) {
                require(text(file, 1).equals("Δ1−θτμ𝐀"), "公式的符号键位应按原序输出一次 " + text(file, 1));
            }
            try (var file = docs.pdf(DocxDocument.open(docs.input(operators, "", "", Map.of(), PAGE, mathFont)))) {
                var x = positions(file);
                require(Math.abs(x.get("2") - x.get("3") - 4) < .1f && Math.abs(x.get("4") - x.get("5") - 2) < .1f
                                && Math.abs(x.get("6") - x.get("7")) < .1f && Math.abs(x.get("8") - x.get("9") - 1.5f) < .1f,
                        "乘点每侧留 4/18 字宽，单目负号不加间距，冒号后留细空格，普通文本保持原宽 " + x);
            }
            String prime = """
                    <w:p><w:r><w:t>X</w:t></w:r><m:oMath><m:sSup><m:e><m:r><m:t>p</m:t></m:r></m:e>
                      <m:sup><m:r>%s<m:t>%s</m:t></m:r></m:sup></m:sSup><m:r><m:t>%s</m:t></m:r></m:oMath></w:p>
                    """;
            String signs = prime.formatted("", "'''", "1") + prime.formatted("", "′′′", "2")
                    + prime.formatted(normal, "'''", "3") + term.formatted("", "p*4") + term.formatted("", "p∗5");
            try (var file = docs.pdf(DocxDocument.open(docs.input(signs, "", "", Map.of(), PAGE, mathFont)))) {
                var x = positions(file);
                require(Math.abs(x.get("1") - x.get("2")) < .1f && x.get("1") - x.get("3") > 1
                                && Math.abs(x.get("4") - x.get("5")) < .1f && x.containsKey("*")
                                && new PDFTextStripper().getText(file).chars().filter(c -> c == '\'').count() == 6,
                        "数学撇号和星号应按运算字形绘制并保留原始字符，普通文本的单引号不替换 " + x);
            }
            String stacked = """
                    <w:p><m:oMath><m:f><m:fPr><m:type m:val="noBar"/>
                      <m:ctrlPr><w:rPr><w:highlight w:val="yellow"/></w:rPr></m:ctrlPr></m:fPr>
                      <m:num><m:r><m:t>1</m:t></m:r></m:num>
                      <m:den><m:f><m:fPr><m:type m:val="noBar"/></m:fPr>
                        <m:num><m:r><m:t>2</m:t></m:r></m:num>
                        <m:den><m:r><m:t>3</m:t></m:r></m:den>
                      </m:f></m:den>
                    </m:f></m:oMath></w:p>
                    """;
            try (var file = docs.pdf(DocxDocument.open(docs.input(stacked, "", "", Map.of(), PAGE, mathFont)))) {
                var sizes = new HashMap<String, Float>();
                new PDFTextStripper() {
                    @Override protected void processTextPosition(org.apache.pdfbox.text.TextPosition t) {
                        sizes.put(t.getUnicode(), t.getFontSize());
                        super.processTextPosition(t);
                    }
                }.getText(file);
                var x = positions(file);
                var y = positions(file, true);
                require(sizes.get("1") == 9 && sizes.get("2") == 6.5f && sizes.get("3") == 6.5f
                                && y.get("1") < y.get("2") && y.get("2") < y.get("3"),
                        "无横线分式的内层应缩小到脚标字号并保留三行数字 " + sizes + y);
                var image = new PDFRenderer(file).renderImage(0, 4);
                int column = Math.round(4 * (x.get("1") + .4f));
                for (int j = Math.round(y.get("1") * 4); j < Math.round(y.get("3") * 4); j++) {
                    require((image.getRGB(column, j) & 0xffffff) != 0xffffff, "分式控制底纹在行内断开 " + j);
                }
            }
            String twelve = mathFont.replace("w:sz w:val=\"18\"", "w:sz w:val=\"24\"");
            String upperFraction = """
                    <w:p><m:oMathPara><m:oMath><m:nary>
                      <m:naryPr><m:chr m:val="∫"/><m:limLoc m:val="%s"/></m:naryPr>
                      <m:sub><m:r><m:t>2</m:t></m:r></m:sub>
                      <m:sup><m:f><m:num><m:r><m:t>5</m:t></m:r></m:num>
                        <m:den><m:r><m:t>4</m:t></m:r></m:den></m:f></m:sup>
                      <m:e><m:r><m:t>u</m:t></m:r></m:e>
                    </m:nary></m:oMath></m:oMathPara></w:p>
                    """;
            for (boolean above : new boolean[]{false, true}) {
                String formula = upperFraction.formatted(above ? "undOvr" : "subSup");
                try (var file = docs.pdf(DocxDocument.open(docs.input(formula, "", "", Map.of(), PAGE, twelve)))) {
                    var y = positions(file, true);
                    float baseline = y.get("𝑢");
                    require(Math.abs(baseline - y.get("4") - (above ? 19.2f : 9.36f)) < .2f
                                    && Math.abs(y.get("4") - y.get("5") - 9.36f) < .2f
                                    && Math.abs(y.get("2") - baseline - (above ? 16.8f : 11.28f)) < .2f,
                            "积分上方分式要为分母留足空间，下限与右侧脚标应保持各自的基线 " + y);
                }
            }
            String frac54 = "<m:f><m:num><m:r><m:t>5</m:t></m:r></m:num>"
                    + "<m:den><m:r><m:t>4</m:t></m:r></m:den></m:f>";
            String bracket = "<m:d><m:dPr><m:grow m:val=\"%d\"/></m:dPr><m:e>%s</m:e></m:d>";
            // 同一式子中，外层分式、分母中的分式及上标中的分式应分别按自己的层级选字号。
            String nestedFraction = "<m:f><m:num><m:r><m:t>6</m:t></m:r></m:num><m:den>" + frac54 + "</m:den></m:f>";
            String exponent = "<m:sSup><m:e><m:r><m:t>3</m:t></m:r></m:e><m:sup>"
                    + "<m:r><m:t>8+</m:t></m:r>" + frac54 + "</m:sup></m:sSup>";
            String config = """
                    <w:settings xmlns:w="%s" xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math">
                      <m:mathPr>%s</m:mathPr>
                    </w:settings>
                    """;
            for (String mode : List.of("", "off", "0", "empty", "1")) {
                boolean small = mode.equals("empty") || mode.equals("1");
                String flag = switch (mode) {
                    case "" -> "";
                    case "empty" -> "<m:smallFrac/>";
                    default -> "<m:smallFrac m:val=\"" + mode + "\"/>";
                };
                for (boolean power : new boolean[]{false, true}) {
                    String expression = power ? bracket.formatted(1, exponent) : nestedFraction;
                    var source = docs.input(display.formatted(expression), "", rel("config", "settings", "settings.xml"),
                            Map.of("word/settings.xml", config.formatted(W, flag).getBytes(UTF_8)), PAGE, twelve);
                    try (var file = docs.pdf(DocxDocument.open(source))) {
                        var sizes = fontSizes(file);
                        var y = positions(file, true);
                        float expected = power ? (small ? 7 : 8.5f) : (small ? 8.5f : 12);
                        require(sizes.get("5") == expected && sizes.get("4") == expected && y.get("5") < y.get("4")
                                        && sizes.get(power ? "3" : "6") == 12 && (!power || sizes.get("8") == 8.5f),
                                "smallFrac 应按分式所在层级处理 " + mode + " 上标 " + power + sizes + y);
                    }
                }
            }
            String sideScripts = """
                    <w:p><m:oMathPara><m:oMath><m:sSubSup><m:e>%s</m:e>
                      <m:sub><m:r><m:t>9</m:t></m:r></m:sub><m:sup><m:r><m:t>8</m:t></m:r></m:sup>
                    </m:sSubSup><m:r><m:t>Z</m:t></m:r></m:oMath></m:oMathPara></w:p>
                    """;
            String tall = bracket.formatted(1, frac54);
            String zed = "<m:r><m:t>z</m:t></m:r>";
            record SideCase(String basis, float rise, float drop) {}
            for (var sample : List.of(new SideCase(tall, 14.88f, 10.32f), new SideCase(zed + tall, 14.88f, 10.32f),
                    new SideCase(tall + zed, 4.56f, 2.64f), new SideCase(bracket.formatted(0, frac54), 4.56f, 2.64f),
                    new SideCase(bracket.formatted(1, zed), 4.56f, 2.64f))) {
                String formula = sideScripts.formatted(sample.basis());
                try (var file = docs.pdf(DocxDocument.open(docs.input(formula, "", "", Map.of(), PAGE, twelve)))) {
                    var y = positions(file, true);
                    float baseline = y.get("𝑍");
                    require(Math.abs(baseline - y.get("8") - sample.rise()) < .2f
                                    && Math.abs(y.get("9") - baseline - sample.drop()) < .2f,
                            "脚标应避让末尾伸展的括号，普通及关闭伸展的括号保留原基线 " + y);
                }
            }
            String doubleFence = bracket.formatted(1, bracket.formatted(1, frac54
                    + "<m:r><m:t>+</m:t></m:r><m:rad><m:radPr><m:degHide/></m:radPr>"
                    + "<m:deg/><m:e><m:r><m:t>u</m:t></m:r></m:e></m:rad>"));
            String raisedFence = """
                    <w:p><m:oMathPara><m:oMath><m:sSup><m:e>%s</m:e>
                      <m:sup><m:r><m:t>8</m:t></m:r></m:sup>
                    </m:sSup><m:r><m:t>Z</m:t></m:r></m:oMath></m:oMathPara></w:p>
                    """.formatted(doubleFence);
            try (var file = docs.pdf(DocxDocument.open(docs.input(raisedFence, "", "", Map.of(), PAGE, twelve)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("𝑍") - y.get("8") - 18.48f) < .2f,
                        "嵌套高括号由外层字面决定上标位置 " + y);
            }
            String angled = """
                    <w:p><w:r><w:t>A</w:t></w:r><m:oMath><m:f><m:fPr><m:type m:val="skw"/></m:fPr>
                      <m:num><m:r><m:t>7</m:t></m:r></m:num>
                      <m:den><m:f><m:fPr><m:type m:val="noBar"/></m:fPr>
                        <m:num><m:r><m:t>8</m:t></m:r></m:num><m:den><m:r><m:t>9</m:t></m:r></m:den>
                      </m:f></m:den></m:f></m:oMath></w:p>
                    <w:p><w:r><w:t>A</w:t></w:r><m:oMath><m:sSubSup><m:e><m:sPre>
                      <m:sub><m:r><m:t>4</m:t></m:r></m:sub><m:sup><m:r><m:t>5</m:t></m:r></m:sup>
                      <m:e><m:limLow><m:e><m:limUpp><m:e><m:r><m:t>x</m:t></m:r></m:e>
                        <m:lim><m:r><m:t>6</m:t></m:r></m:lim></m:limUpp></m:e>
                        <m:lim><m:r><m:t>3</m:t></m:r></m:lim></m:limLow></m:e></m:sPre></m:e>
                      <m:sub><m:r><m:t>2</m:t></m:r></m:sub><m:sup><m:r><m:t>1</m:t></m:r></m:sup>
                    </m:sSubSup></m:oMath></w:p>
                    """;
            try (var file = docs.pdf(DocxDocument.open(docs.input(angled, "", "", Map.of(), PAGE, twelve)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("8") - x.get("7") - 11.33f) < .1f && x.get("⁄") < x.get("7") + 4.3f
                                && Math.abs(y.get("8") - y.get("7") - 6.2f) < .2f && y.get("9") > y.get("8") + 9,
                        "斜分式的分母应整体下移，斜线按两侧高度选型并保留字符 " + x + y);
                require(Math.abs(x.get("4") - x.get("7") - .5f) < .05f && x.get("4").equals(x.get("5"))
                                && Math.abs(x.get("6") - x.get("3") - .36f) < .05f
                                && Math.abs(x.get("1") - x.get("2") - .52f) < .05f,
                        "前置脚标前应留白，嵌套上下限和后置脚标应保持底字的斜度 " + x);
            }
            String accents = """
                    <w:p><m:oMath><m:acc><m:e><m:r><m:t xml:space="preserve"> GHI </m:t></m:r></m:e></m:acc>
                      <m:acc><m:accPr><m:chr m:val="&#x301;"/></m:accPr><m:e><m:r><m:t>a</m:t></m:r></m:e></m:acc>
                      <m:acc><m:accPr><m:chr m:val="&#x303;"/><m:ctrlPr><w:rPr><w:sz w:val="40"/></w:rPr></m:ctrlPr>
                      </m:accPr><m:e><m:r><m:t>x</m:t></m:r></m:e></m:acc></m:oMath></w:p>
                    """;
            try (var file = docs.pdf(DocxDocument.open(docs.input(accents, "", "", Map.of(), PAGE, twelve)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(x.containsKey("\u0302") && x.containsKey("\u0303") && !x.containsKey("^") && !x.containsKey("~")
                                && x.get("\u0302") < x.get("𝐺") && Math.abs(y.get("𝐺") - y.get("\u0302") - 2.4f) < .2f
                                && Math.abs(x.get("\u0301") - x.get("𝑎") - 5.4f) < .15f
                                && Math.abs(y.get("\u0303") - y.get("𝑥")) < .1f,
                        "角帽须覆盖多字母并保留重音编码，单字重音应按底字锚点及整式字号定位 " + x + y);
            }
            String braces = """
                    <w:p><m:oMath><m:groupChr>
                      <m:groupChrPr><m:chr m:val="⏞"/><m:pos m:val="top"/><m:vertJc m:val="bot"/>
                        <m:ctrlPr><w:rPr><w:color w:val="FF0000"/></w:rPr></m:ctrlPr></m:groupChrPr>
                      <m:e><m:r><m:t>abcdefgh</m:t></m:r></m:e></m:groupChr></m:oMath><w:r><w:t>Y</w:t></w:r></w:p>
                    <w:p><m:oMath><m:groupChr>
                      <m:groupChrPr><m:chr m:val="⏟"/><m:pos m:val="bot"/><m:vertJc m:val="top"/></m:groupChrPr>
                      <m:e><m:r><m:t>xyz</m:t></m:r></m:e></m:groupChr></m:oMath></w:p>
                    """;
            try (var file = docs.pdf(DocxDocument.open(docs.input(braces, "", "", Map.of(), PAGE, twelve)))) {
                var x = positions(file);
                String copy = text(file, 1);
                require(copy.chars().filter(c -> c == '⏞' || c == '⏟').count() == 2
                                && x.containsKey("⏞") && x.containsKey("⏟") && x.get("Y") - x.get("⏞") > 50
                                && Math.abs(x.get("⏟") - x.get("𝑥") - .8f) < .1f,
                        "长括号应只映射一次，下括号应在底式内居中 " + x);
                var image = new PDFRenderer(file).renderImage(0, 4);
                for (int i = Math.round(x.get("⏞") * 4) + 2; i < Math.round(x.get("Y") * 4) - 2; i++) {
                    boolean connected = false;
                    for (int j = 0; j < image.getHeight() && !connected; j++) {
                        int rgb = image.getRGB(i, j) & 0xffffff;
                        connected = (rgb >> 16) > 200 && (rgb & 255) < 160;
                    }
                    require(connected, "拼接的上括号存在空列 " + i);
                }
            }
            String unit = """
                    <w:p><w:r><w:t>X</w:t></w:r><m:oMath><m:f><m:num><m:r><m:t>1</m:t></m:r></m:num>
                      <m:den><m:r><m:t>2</m:t></m:r></m:den></m:f><m:r><m:t xml:space="preserve">%s</m:t></m:r>
                    </m:oMath><w:r><w:t>%s</w:t></w:r></w:p>
                    """;
            String units = term.formatted("", "10²=100") + unit.formatted(" m", "A")
                    + unit.formatted(" ", "B") + unit.formatted("&#xA0;", "C");
            try (var file = docs.pdf(DocxDocument.open(docs.input(units, "", "", Map.of(), PAGE, twelve)))) {
                var x = positions(file);
                require(Math.abs(x.get("=") - x.get("²") - 8.22f) < .1f
                                && Math.abs(x.get("𝑚") - x.get("B") - 2) < .1f && Math.abs(x.get("𝑚") - x.get("C")) < .1f,
                        "等号左侧或分式后单位缺少间距，或误加宽了末尾普通空格 " + x);
            }
            String powers = """
                    <w:p><w:r><w:t>P</w:t></w:r><m:oMath>
                      <m:sSup><m:e><m:sSup><m:e><m:r><m:t>W</m:t></m:r></m:e>
                        <m:sup><m:r><m:t>8</m:t></m:r></m:sup></m:sSup></m:e>
                        <m:sup><m:r><m:t>2</m:t></m:r></m:sup></m:sSup>
                    </m:oMath></w:p>
                    <w:p><w:r><w:t>Q</w:t></w:r><m:oMath><m:r>
                      <m:rPr><m:sty m:val="bi"/></m:rPr><m:t>6,12</m:t></m:r>
                    </m:oMath><w:r><w:t>R</w:t></w:r></w:p>
                    """;
            try (var file = docs.pdf(DocxDocument.open(docs.input(powers, "", "", Map.of(), PAGE, automatic)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(y.get("8") - y.get("2") > 2, "直接嵌套的外层上标应高于内层上标 " + y);
                require(Math.abs(x.get("𝟏") - x.get(",") - 3.35f) < .1f,
                        "数学粗体数字之间的逗号应保留细空格 " + x);
            }
        }

        String array = """
                <w:p><m:oMathPara><m:oMath><m:eqArr><m:eqArrPr><m:rSpRule m:val="3"/><m:rSp m:val="1080"/></m:eqArrPr>
                  <m:e><m:r><m:t>1</m:t></m:r></m:e><m:e><m:r><m:t>2</m:t></m:r></m:e>
                  <m:e><m:r><m:t>3</m:t></m:r></m:e></m:eqArr></m:oMath></m:oMathPara></w:p>
                """;
        for (boolean oversized : List.of(false, true)) {
            String body = oversized ? array.replace("val=\"3\"", "val=\"4\"").replace("1080", "240") : array;
            var doc = DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE.replace("2400", "4800"), automatic));
            try (var file = docs.pdf(doc)) {
                var y = positions(file, true);
                float step = y.get("2") - y.get("1");
                require(file.getNumberOfPages() == 1 && y.get("1") > 0 && y.get("3") < 240
                        && step > 0 && Math.abs(y.get("3") - y.get("2") - step) < .2
                        && (oversized || Math.abs(step - 54) < .2), "公式数组的行距或超高保护错误 " + y);
            }
        }
        matrixPageHeight(array, automatic);
        String breaks = """
                <w:p><w:r><w:t>A</w:t></w:r><m:oMath><m:r><w:br/></m:r></m:oMath>
                  <m:oMathPara><m:oMath><m:r><m:t>3</m:t><w:br/><m:t>4</m:t></m:r></m:oMath></m:oMathPara>
                  <w:r><w:t>B</w:t></w:r></w:p>
                <m:oMathPara><m:oMath><m:r><m:t>5</m:t><w:cr/><m:t>6</m:t></m:r></m:oMath></m:oMathPara>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(breaks, "", "", Map.of())))) {
            var x = positions(file);
            var y = positions(file, true);
            require(y.get("3") > y.get("A") && y.get("4") > y.get("3") && Math.abs(y.get("4") - y.get("B")) < .3
                    && x.get("3") > 100 && x.get("4") < 20 && y.get("6") > y.get("5"),
                    "公式内的显式换行、独占行对齐或前后正文错误 " + x + y);
        }
        String spaced = """
                <w:p><w:pPr><w:jc w:val="both"/></w:pPr>
                  <w:r><w:t xml:space="preserve">A B </w:t></w:r><w:bookmarkStart w:id="1" w:name="eq"/>
                  <m:oMath><m:r><m:t>1</m:t></m:r></m:oMath><w:bookmarkEnd w:id="1"/>
                  <w:r><w:t xml:space="preserve"> C</w:t><w:br/><w:t>D E&#160;</w:t></w:r>
                  <m:oMath><m:r><m:t>2</m:t></m:r></m:oMath>
                  <w:r><w:t xml:space="preserve"> F</w:t><w:br/><w:t>G H&#x202F;</w:t></w:r>
                  <m:oMath><m:r><m:t>3</m:t></m:r></m:oMath>
                  <w:r><w:t xml:space="preserve"> I</w:t><w:br/><w:t xml:space="preserve">J K </w:t></w:r>
                  <m:oMath><m:r><m:t>4</m:t></m:r></m:oMath></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(spaced, "", "", Map.of())))) {
            var x = positions(file);
            require(x.get("1") - x.get("B") > 50 && Math.abs(x.get("1") - 2 * x.get("B") + x.get("A")) < 2
                            && x.get("2") - x.get("E") < 12 && x.get("3") - x.get("H") < 12
                            && x.get("4") - x.get("K") < 12,
                    "两端对齐应拉开行内公式前的普通空格，保留两种不换行空格和末行间距 " + x);
        }
        String aligned = """
                <m:oMathPara><m:oMathParaPr><m:jc m:val="%s"/></m:oMathParaPr>
                <m:oMath><m:r><m:t>%s</m:t></m:r></m:oMath></m:oMathPara>
                """;
        String lines = "<w:p><w:r><w:t>A</w:t><w:br/></w:r><m:oMath><m:r><m:t>1</m:t></m:r></m:oMath>"
                + aligned.formatted("right", "2") + aligned.formatted("left", "3")
                + "<w:r><w:cr/></w:r>" + aligned.formatted("left", "4") + "</w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(lines, "", "", Map.of())))) {
            var x = positions(file);
            require(x.get("1") > 180 && x.get("2") > x.get("1") && x.get("3") > x.get("2") && x.get("4") < 20,
                    "混排公式应逐行采用首个显式对齐值 " + x);
        }
        String marks = """
                <w:p><m:oMath><m:borderBox><m:borderBoxPr><m:hideTop/><m:hideBot/><m:hideLeft/><m:hideRight/>
                  <m:strikeH/><m:ctrlPr><w:rPr><w:color w:val="FF0000"/></w:rPr></m:ctrlPr></m:borderBoxPr>
                  <m:e><m:r><m:t>22</m:t></m:r></m:e></m:borderBox>
                <m:f><m:fPr><m:ctrlPr><w:rPr><w:color w:val="0000FF"/></w:rPr></m:ctrlPr></m:fPr>
                  <m:num><m:r><m:t>34</m:t></m:r></m:num><m:den><m:r><m:t>56</m:t></m:r></m:den></m:f>
                <m:groupChr><m:groupChrPr><m:chr m:val="⏞"/><m:pos m:val="top"/></m:groupChrPr>
                  <m:e><m:r><m:t>789</m:t></m:r></m:e></m:groupChr></m:oMath></w:p>
                """;
        var marked = DocxDocument.open(docs.input(marks, "", "", Map.of(), PAGE, automatic));
        try (var file = docs.pdf(marked)) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            int red = 0, blue = 0;
            for (int j = 0; j < image.getHeight(); j++) {
                for (int i = 0; i < image.getWidth(); i++) {
                    int pixel = image.getRGB(i, j) & 0xffffff;
                    if (pixel == 0xff0000) red++;
                    if (pixel == 0x0000ff) blue++;
                }
            }
            require(red > 4 && blue > 4, "公式框删除线或分数线未应用指定颜色 " + red + "/" + blue);
        }
        String large = """
                <m:oMath><m:nary><m:naryPr><m:chr m:val="%s"/><m:grow/><m:subHide m:val="0"/>%s</m:naryPr>
                  <m:sub><m:r><m:t>2</m:t></m:r></m:sub><m:sup><m:r><m:t>9</m:t></m:r></m:sup>
                  <m:e><m:r><m:t>7</m:t></m:r></m:e></m:nary></m:oMath>
                """;
        for (boolean display : new boolean[]{true, false}) {
            for (String sign : List.of("∫", "∑")) {
                String form = large.formatted(sign, "");
                var formula = DocxDocument.open(docs.input(display ? "<m:oMathPara>" + form + "</m:oMathPara>"
                        : "<w:p><w:r><w:t>P</w:t></w:r>" + form + "</w:p>", "", "", Map.of()));
                try (var file = docs.pdf(formula)) {
                    String line = text(file, 1);
                    require(line.contains(sign) && line.contains("2") && line.contains("9") && line.contains("7"),
                            "大算符变体或脚标丢失原文 " + line);
                }
            }
        }
        var suppressed = DocxDocument.open(docs.input("<m:oMathPara>"
                + large.formatted("∫", "<m:limLoc m:val=\"undOvr\"/><m:supHide/>") + "</m:oMathPara>", "", "", Map.of()));
        try (var file = docs.pdf(suppressed)) {
            var line = text(file, 1);
            var y = positions(file, true);
            require(line.contains("∫") && line.contains("2") && line.contains("7") && !line.contains("9")
                    && y.get("2") > y.get("7"), "大算符的显式限位或隐藏属性失效 " + line + y);
        }
        String fields = """
                <w:p><w:r><w:fldChar w:fldCharType="begin"/><w:instrText> EQ </w:instrText>
                  <w:instrText>\\F(num,\\r(3,den))</w:instrText><w:fldChar w:fldCharType="separate"/>
                  <w:fldChar w:fldCharType="end"/></w:r></w:p>
                <w:p><w:fldSimple w:instr=" EQ \\b \\bc\\[ (\\a \\co2 \\al \\hs3 (p;q;r;s))"/></w:p>
                <w:p><w:fldSimple w:instr=" EQ \\x(5) \\d \\fo5 \\li() \\s \\up3(A) \\i \\su(0,2,k)"/></w:p>
                <w:p><w:fldSimple w:instr=" EQ \\l(Ignore,It)"><w:r><w:t>Cached</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" EQ \\f(locked,field)" w:fldLock="1"/>
                  <w:fldSimple w:instr=" EQ \\a \\co0(bad,col)"/><w:fldSimple w:instr=" EQ \\f(Broken"/>
                  <w:fldSimple w:instr=" EQ \\s(hidden)"><w:r><w:rPr><w:vanish/></w:rPr>
                    <w:t>Hidden</w:t></w:r></w:fldSimple></w:p>
                """;
        var legacy = DocxDocument.open(docs.input(fields, "", "", Map.of(), PAGE.replace("2400", "5200"), STYLES));
        try (var file = docs.pdf(legacy)) {
            String s = text(file, 1);
            require(s.contains("num") && s.contains("den") && s.contains("Cached") && !s.contains("Ignore")
                    && !s.contains("hidden") && !s.contains("Broken") && !s.contains("locked"), "旧式 EQ 域结果错误 " + s);
        }
        String layers = """
                <w:p><w:r><w:fldChar w:fldCharType="begin"/><w:instrText> eq \\O \\ac(</w:instrText></w:r>
                  <w:r><w:rPr><w:sz w:val="32"/><w:position w:val="-4"/></w:rPr><w:instrText>O</w:instrText></w:r>
                  <w:r><w:instrText>,</w:instrText><w:instrText>I)</w:instrText><w:fldChar w:fldCharType="end"/>
                    <w:t>Z</w:t></w:r></w:p>
                <w:p><w:fldSimple w:instr=" EQ \\o\\ad(AB;WWWWWW) "/></w:p>
                <w:p><w:fldSimple w:instr=" EQ \\o(X,cached)"><w:r><w:t>Saved</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" EQ \\o(H,locked)" w:fldLock="1"/>
                  <w:fldSimple w:instr=" EQ \\o(secret,\\s\\up2(Y))"/>
                  <w:fldSimple w:instr=" EQ \\o(bad,last)trailing"/></w:p>
                """;
        var overlaid = DocxDocument.open(docs.input(layers, "", "", Map.of(), PAGE, STYLES));
        try (var file = docs.pdf(overlaid)) {
            var content = text(file, 1);
            require(content.contains("Saved") && !content.contains("cached") && !content.contains("locked")
                    && !content.contains("secret") && !content.contains("trailing"), "旧式 EQ 叠印层、缓存或回退错误 " + content);
            var x = positions(file);
            var y = positions(file, true);
            require(x.get("I") - x.get("O") > 2 && x.get("I") < x.get("Z") && x.get("Z") - x.get("O") < 14
                    && Math.abs(y.get("O") - y.get("I") - 2) < .2f && x.get("B") - x.get("A") > 25
                    && !x.containsKey("X") && !x.containsKey("H") && !x.containsKey("Y"), "旧式 EQ 叠印宽度或基线错误 " + x + y);
        }
        String distributedFields = """
                <w:p><w:r><w:fldChar w:fldCharType="begin"/><w:instrText>eq \\o\\ad(</w:instrText></w:r>
                  <w:r><w:instrText>AB</w:instrText><w:instrText xml:space="preserve">,                    )</w:instrText>
                    <w:fldChar w:fldCharType="separate"/></w:r>
                  <w:r><w:rPr><w:sz w:val="22"/></w:rPr><w:t>A</w:t></w:r>
                  <w:r><w:rPr><w:sz w:val="22"/></w:rPr><w:t>B</w:t><w:fldChar w:fldCharType="end"/></w:r></w:p>
                <w:p><w:fldSimple w:instr="EQ \\o\\ad(        ,CD)"><w:r><w:t>CD</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:fldSimple w:instr="EQ \\o\\ad(EF,                    )" w:fldLock="1"><w:r><w:t>EF</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:fldSimple w:instr="EQ \\o\\ad(X,        )"><w:r><w:t>!Saved</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr="EQ \\o\\ad(GH,Y)"><w:r><w:t>GH</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr="EQ \\o\\ad(IJ,        )"><w:bookmarkStart w:id="1" w:name="Mark"/>
                    <w:r><w:t>IJ</w:t></w:r><w:bookmarkEnd w:id="1"/></w:fldSimple></w:p>
                """;
        var distributed = DocxDocument.open(docs.input(distributedFields, "", "", Map.of()));
        try (var file = docs.pdf(distributed)) {
            var x = positions(file);
            require(text(file, 1).equals("ABCDEF!SavedGHIJ") && x.get("B") - x.get("A") > 25
                    && x.get("D") - x.get("C") > 8 && x.get("F") - x.get("E") < 10
                    && Math.abs(fontSizes(file).get("A") - 11) < .1, "缓存文字、样式或层宽有误 " + x);
        }
        // 真正的移位层不能当成普通分散补宽，即使一层恰好全为空格、另一层与缓存相同。
        String movedCache = """
                <w:p><w:fldSimple w:instr="EQ \\o\\ad(\\s\\up7(AB),\\s\\up-4(                    ))">
                  <w:r><w:t>AB</w:t></w:r></w:fldSimple></w:p>
                """;
        var savedLabel = DocxDocument.open(docs.input(movedCache, "", "", Map.of()));
        try (var file = docs.pdf(savedLabel)) {
            var x = positions(file);
            require(text(file, 1).equals("AB") && x.get("B") - x.get("A") < 10,
                    "移位空格层不得改变原缓存的宽度 " + x);
        }
        // 五个固定字格，分散域占前四格。相邻正文不能令域内各字再次吸附到网格。
        String gridLabels = """
                <w:p><w:fldSimple w:instr="EQ \\o\\ad(甲乙丙,　　　　)"><w:r><w:t>甲乙</w:t></w:r>
                  <w:r><w:t>丙</w:t></w:r></w:fldSimple><w:r><w:t>丁</w:t></w:r></w:p>
                <w:p><w:fldSimple w:instr="EQ \\o\\ad(戊,　　　　)"><w:r><w:t>戊</w:t></w:r></w:fldSimple>
                  <w:r><w:t>己</w:t></w:r></w:p>
                """;
        var gridLabelPage = docs.input(gridLabels, "<w:docGrid w:type=\"snapToChars\" w:charSpace=\"36864\"/>",
                "", Map.of(), PAGE.replace("4800", "2280"), STYLES);
        try (var file = docs.pdf(DocxDocument.open(gridLabelPage))) {
            var x = positions(file);
            var y = positions(file, true);
            require(text(file, 1).equals("甲乙丙丁戊己") && Math.abs(y.get("甲") - y.get("丁")) < .1
                    && Math.abs(x.get("乙") - x.get("甲") - 27) < .1 && Math.abs(x.get("戊") - x.get("乙")) < .1
                    && Math.abs(x.get("丁") - x.get("己")) < .1, "分散域的网格宽度或单字居中有误 " + x + y);
        }
        String safeLabels = """
                <w:p><w:pPr><w:bidi/></w:pPr><w:fldSimple w:instr="EQ \\o\\ad(אבגד,                    )">
                  <w:r><w:t>אבגד</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:bookmarkStart w:id="1" w:name="Target"/><w:r><w:t>M</w:t></w:r><w:bookmarkEnd w:id="1"/>
                  <w:hyperlink w:anchor="Target"><w:fldSimple w:instr="EQ \\o\\ad(KL,                    )">
                    <w:r><w:t>KL</w:t></w:r></w:fldSimple></w:hyperlink></w:p>
                <w:p><w:fldSimple w:instr="EQ \\o\\ad(UV,                    )"><w:r>
                  <w:rPr><w:bdr w:val="single" w:sz="12" w:color="FF0000"/></w:rPr><w:t>UV</w:t></w:r></w:fldSimple></w:p>
                """;
        var labelsWithStyle = DocxDocument.open(docs.input(safeLabels, "", "", Map.of()));
        try (var file = docs.pdf(labelsWithStyle)) {
            var x = positions(file);
            var frameImage = new PDFRenderer(file).renderImage(0, 2);
            boolean frame = false;
            for (int y = 0; !frame && y < frameImage.getHeight(); y++) {
                for (int col = 0; col < frameImage.getWidth(); col++) {
                    if ((frameImage.getRGB(col, y) & 0xffffff) == 0xff0000) {
                        frame = true;
                        break;
                    }
                }
            }
            require(frame && x.get("א") > x.get("ד") && x.get("V") - x.get("U") < 10
                    && file.getPage(0).getAnnotations().size() == 1, "旧式 EQ 的双向顺序、链接或边框丢失 " + x);
        }
        String longLayer = "<w:p><w:fldSimple w:instr=\"EQ \\o\\ad(EF," + " ".repeat(180)
                + ")\"><w:r><w:t>EF</w:t></w:r></w:fldSimple></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(longLayer, "", "", Map.of())))) {
            var x = positions(file);
            require(x.get("F") - x.get("E") < 10 && text(file, 1).equals("EF"), "空白宽度不得将缓存推到纸外 " + x);
        }
        String labels = """
                <w:p><w:r><w:t>B</w:t><w:fldChar w:fldCharType="begin"/><w:instrText>eq \\o\\ad(\\s\\up 9(</w:instrText></w:r>
                  <w:r><w:rPr><w:sz w:val="14"/></w:rPr><w:instrText>RT</w:instrText></w:r>
                  <w:r><w:instrText>),C)</w:instrText><w:fldChar w:fldCharType="end"/></w:r></w:p>
                <w:p><w:r><w:t>D</w:t></w:r><w:fldSimple w:instr=" EQ \\o(\\s\\up 7(U),\\s\\do 3(V))"/></w:p>
                <w:p><w:fldSimple w:instr=" EQ \\o(\\s\\up 7(K),\\s\\do 3(L))"><w:r><w:t>Saved</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" EQ \\o(\\s\\up 7(M);\\s\\do 3(N))"/>
                  <w:fldSimple w:instr=" EQ \\o(\\s\\up 4(Y),Z)"/>
                  <w:fldSimple w:instr=" EQ \\o(\\s\\up 4(Q),\\s\\do2(X)"/>
                  <w:fldSimple w:instr=" EQ \\o\\ad(\\s\\up4(\\f(N,P)),F)"/></w:p>
                <w:p><w:r><w:fldChar w:fldCharType="begin"/><w:instrText>EQ \\o\\ad(\\s\\up 6(M</w:instrText>
                  <w:fldChar w:fldCharType="begin"/><w:instrText>PAGE</w:instrText><w:fldChar w:fldCharType="end"/>
                  <w:instrText>),J)</w:instrText><w:fldChar w:fldCharType="end"/></w:r></w:p>
                """;
        var labelled = DocxDocument.open(docs.input(labels, "", "", Map.of(), PAGE, STYLES));
        try (var file = docs.pdf(labelled)) {
            var y = positions(file, true);
            require(y.keySet().containsAll(List.of("B", "R", "T", "C", "D", "U", "V"))
                    && Math.abs(y.get("C") - y.get("B")) < .1f && Math.abs(y.get("C") - y.get("R") - 9) < .1f
                    && Math.abs(y.get("D") - y.get("U") - 7) < .1f && Math.abs(y.get("V") - y.get("D") - 3) < .1f
                    && y.keySet().stream().noneMatch(List.of("K", "L", "Y", "Z", "Q", "X", "N", "P", "F", "M", "J")::contains),
                    "旧式 EQ 双层文字、基线或无效指令回退错误 " + y);
        }

        String shifted = """
                <w:p><w:r><w:t>A</w:t><w:fldChar w:fldCharType="begin"/><w:instrText>EQ \\o \\ad(\\s \\up 7(</w:instrText></w:r>
                  <w:r><w:rPr><w:sz w:val="16"/></w:rPr><w:instrText>B</w:instrText></w:r>
                  <w:r><w:instrText>),\\s \\up-4(C))</w:instrText><w:fldChar w:fldCharType="end"/></w:r></w:p>
                <w:p><w:fldSimple w:instr="EQ \\o\\ad(\\s\\up7(X),\\s\\up-4(Y))"><w:r><w:t>S</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr="EQ \\o\\ad(\\s\\up7(X),\\s\\up4(Y))"/>
                  <w:fldSimple w:instr="EQ \\o\\ad(\\s\\up7(X),\\s\\up-(Y))"/></w:p>
                """;
        var shiftedLabels = DocxDocument.open(docs.input(shifted, "", "", Map.of()));
        try (var file = docs.pdf(shiftedLabels)) {
            var y = positions(file, true);
            require(y.keySet().containsAll(List.of("A", "B", "C", "S")) && !y.containsKey("X") && !y.containsKey("Y")
                            && Math.abs(y.get("A") - y.get("B") - 7) < .1 && Math.abs(y.get("C") - y.get("A") - 4) < .1
                            && fontSizes(file).get("B") == 8, "双行移位、缓存或无效指令处理错误 " + y);
        }

        String special = """
                <w:p><m:oMath>
                  <m:d><m:dPr><m:begChr m:val="&#x10FFFD;"/><m:endChr m:val="&#x10FFFD;"/></m:dPr>
                    <m:e><m:r><m:rPr><m:nor/></m:rPr><m:t>K&#x10FFFD;Z</m:t></m:r></m:e>
                  </m:d>
                  <m:acc><m:accPr><m:chr m:val="&#x10FFFD;"/></m:accPr><m:e><m:r><m:t>8</m:t></m:r></m:e></m:acc>
                </m:oMath></w:p>
                """;
        checkMissingSymbols(docs, DocxDocument.open(docs.input(special, "", "", Map.of())), 4, "KZ", "8");
        var legacySymbol = "<w:p><w:fldSimple w:instr=\" EQ \\F(K&#x10FFFD;Z,8)\"/></w:p>";
        checkMissingSymbols(docs, DocxDocument.open(docs.modern(legacySymbol)), 1, "KZ", "8");

        String body = """
                <w:p><w:r><w:t>Start</w:t></w:r>
                  <m:oMath>
                    <m:sSup><m:e><m:r><m:rPr><m:sty m:val="bi"/></m:rPr>
                      <w:rPr><w:color w:val="CC0022"/></w:rPr><m:t>a</m:t></m:r></m:e>
                      <m:sup><m:r><m:t>2</m:t></m:r></m:sup></m:sSup>
                    <m:r><m:t>+b</m:t></m:r>
                  </m:oMath>
                  <w:r><w:t>End</w:t></w:r>
                </w:p>
                <m:oMathPara><m:oMath>
                  <m:rad><m:radPr><m:degHide m:val="1"/></m:radPr><m:deg/>
                    <m:e><m:f><m:num><m:r><m:t>1</m:t></m:r></m:num>
                      <m:den><m:r><m:t>3</m:t></m:r></m:den></m:f></m:e>
                  </m:rad>
                  <m:r><m:t>&lt;&amp;&gt;</m:t></m:r>
                </m:oMath></m:oMathPara>
                """;
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var line = java.text.Normalizer.normalize(text(file, 1), java.text.Normalizer.Form.NFKC);
            for (String value : new String[]{"Start", "a", "2", "+", "b", "End", "1", "3", "√"}) {
                require(line.contains(value), "PDF 缺少可提取的公式字符 " + value + " / " + line);
            }
        }
    }
}

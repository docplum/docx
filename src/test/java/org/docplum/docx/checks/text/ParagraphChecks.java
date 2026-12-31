package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.characterFonts;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.LATIN_STYLES;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 段距、网格、网页段落与段首下沉。 */
public record ParagraphChecks(DocxFixtures docs) {
    public void run() throws IOException {
        paragraphPropertyBoundaries();
        styleIdentity();
        gridPagination();
        contextualSpacing();
        webDivisions();
        dropCaps();
    }

    private void webDivisions() throws IOException {
        String web = """
                <w:webSettings xmlns:w="%s"><w:divs>
                  <w:div w:id="1"><w:marLeft w:val="100"/><w:marRight w:val="0"/>
                    <w:marTop w:val="180"/><w:marBottom w:val="20"/>
                    <w:divsChild><w:div w:id="2"><w:marLeft w:val="60"/><w:marRight w:val="0"/>
                      <w:marTop w:val="40"/><w:marBottom w:val="80"/>
                    </w:div></w:divsChild>
                  </w:div>
                </w:divs></w:webSettings>
                """.formatted(W);
        String content = para("A") + """
                <w:p><w:pPr><w:spacing w:before="80"/><w:divId w:val="2"/></w:pPr><w:r><w:t>B</w:t></w:r></w:p>
                <w:bookmarkStart w:id="0" w:name="letter"/>
                <w:p><w:pPr><w:divId w:val="2"/></w:pPr><w:r><w:t>C</w:t></w:r></w:p>
                <w:bookmarkEnd w:id="0"/>
                <w:p><w:pPr><w:divId w:val="1"/></w:pPr><w:r><w:t>D</w:t></w:r></w:p>
                <w:p><w:pPr><w:divId w:val="8"/></w:pPr><w:r><w:t>E</w:t></w:r></w:p>
                """;
        var sample = docs.input(content, "", rel("web", "webSettings", "webSettings.xml"),
                Map.of("word/webSettings.xml", web.getBytes(UTF_8)));
        try (var file = docs.pdf(DocxDocument.open(sample))) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("B") - x.get("A") - 8) < .1f && Math.abs(x.get("D") - x.get("A") - 5) < .1f
                    && Math.abs(x.get("E") - x.get("A")) < .1f, "嵌套 div 应累计物理边距，忽略未知引用 " + x);
            require(Math.abs(y.get("B") - y.get("A") - 21) < .1f && Math.abs(y.get("C") - y.get("B") - 12) < .1f
                    && Math.abs(y.get("D") - y.get("C") - 16) < .1f && Math.abs(y.get("E") - y.get("D") - 13) < .1f,
                    "div 仅在进入和离开时参与段距比较 " + y);
        }
        // 表内引用的 div 从自身开始，未在表内引用的上层 div 不侵入单元格。
        String cell = """
                <w:p><w:pPr><w:divId w:val="2"/></w:pPr><w:r><w:t>B</w:t></w:r></w:p>
                """;
        String table = "<w:tbl><w:tblPr><w:tblW w:w=\"3000\" w:type=\"dxa\"/></w:tblPr>"
                + "<w:tblGrid><w:gridCol w:w=\"3000\"/></w:tblGrid><w:tr><w:tc>"
                + cell.replace(">B<", ">C<") + "</w:tc></w:tr></w:tbl>";
        var mixed = docs.input(para("A") + cell + table, "", rel("web", "webSettings", "webSettings.xml"),
                Map.of("word/webSettings.xml", web.getBytes(UTF_8)));
        try (var file = docs.pdf(DocxDocument.open(mixed))) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("B") - x.get("A") - 3) < .1f && Math.abs(x.get("C") - x.get("B")) < 1
                    && Math.abs(y.get("B") - y.get("A") - 14) < .1f, "表内引用的 div 不应继承表外边距 " + x + y);
        }
    }

    private void fractionalParagraphUnits() throws IOException {
        // 部分转换器连续写出两组 pPr。正文与单元格应按属性合并，不能穿过正文采纳后续 pPr。
        String repeated = """
                <w:p><w:pPr><w:ind w:left="400"/><w:jc w:val="right"/></w:pPr>
                  <w:pPr><w:ind w:right="200"/><w:jc w:val="left"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:left="200"/></w:pPr><w:r><w:t>B</w:t></w:r>
                  <w:pPr><w:ind w:left="800"/></w:pPr></w:p>
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="3600"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="3600"/></w:tblGrid><w:tr><w:tc>
                  <w:tcPr><w:tcW w:w="3600" w:type="dxa"/></w:tcPr><w:p>
                  <w:pPr><w:keepNext/></w:pPr><w:pPr><w:keepNext/><w:jc w:val="center"/></w:pPr>
                  <w:r><w:t>C</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(repeated, "", "", Map.of())))) {
            var x = positions(file);
            require(Math.abs(x.get("A") - 32) < .1 && Math.abs(x.get("B") - 22) < .1 && x.get("C") > 90,
                    "连续直接段落属性覆盖或继承失效 " + x);
        }
        // 无单位字号按半磅计，保留显式 pt 的小数与非法属性的原有回退。
        String sizes = """
                <w:p><w:r><w:rPr><w:sz w:val="40.08"/></w:rPr><w:t>Aa</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:sz w:val="19.92"/></w:rPr><w:t>Bb</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:sz w:val="24"/><w:cs/><w:szCs w:val="22.08"/></w:rPr><w:t>Cc</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:sz w:val="11.5pt"/></w:rPr><w:t>Dd</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:sz w:val="42.1x"/></w:rPr><w:t>Ee</w:t></w:r></w:p>
                """;
        String whole = sizes.replace("40.08", "40").replace("19.92", "19").replace("22.08", "22")
                .replace("11.5pt", "23").replace("42.1x", "20");
        try (var a = docs.pdf(DocxDocument.open(docs.modern(sizes))); var b = docs.pdf(DocxDocument.open(docs.modern(whole)))) {
            require(positions(a).equals(positions(b)) && positions(a, true).equals(positions(b, true)),
                    "半磅字号的小数处理不应改变普通和复杂文字的字号槽、单位或回退");
        }
        String fractional = """
                <w:p><w:pPr><w:ind w:left="900" w:hanging="359.9"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:left="-359.9"/></w:pPr><w:r><w:t>B</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:line="14.399999999999999" w:lineRule="auto"/></w:pPr></w:p>
                <w:p><w:pPr><w:ind w:left="18.5pt"/><w:spacing w:line="222.9" w:lineRule="exact"/></w:pPr>
                  <w:r><w:t>C</w:t></w:r></w:p>
                <w:p><w:r><w:t>D</w:t></w:r></w:p>
                """;
        String integers = fractional.replace("359.9", "359").replace("14.399999999999999", "14")
                .replace("18.5pt", "370").replace("222.9", "222");
        try (var a = docs.pdf(DocxDocument.open(docs.input(fractional, "", "", Map.of())));
             var b = docs.pdf(DocxDocument.open(docs.input(integers, "", "", Map.of())))) {
            require(positions(a).equals(positions(b)) && positions(a, true).equals(positions(b, true)),
                    "段落缩进和行距的小数应向零截断，显式单位应保留换算");
        }
        String measures = """
                <w:p><w:pPr><w:spacing w:line="13.80pt" w:lineRule="auto" w:after="125.91"/></w:pPr>
                  <w:r><w:t>J</w:t><w:br/><w:t>K</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:line="0.25in" w:lineRule="auto"/></w:pPr>
                  <w:r><w:t>L</w:t><w:br/><w:t>M</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:line="-12pt" w:lineRule="auto" w:before="87.99"/></w:pPr>
                  <w:r><w:t>N</w:t></w:r></w:p>
                """;
        String twips = measures.replace("13.80pt", "276").replace("0.25in", "360").replace("-12pt", "-240")
                .replace("125.91", "125").replace("87.99", "87");
        String page = PAGE.replace("2400", "4800");
        try (var a = docs.pdf(DocxDocument.open(docs.input(measures, "", "", Map.of(), page.replace("\"240\"", "\"240.91\""), STYLES)));
             var b = docs.pdf(DocxDocument.open(docs.input(twips, "", "", Map.of(), page, STYLES)))) {
            var y = positions(a, true);
            require(y.size() == 5 && a.getNumberOfPages() == 1 && b.getNumberOfPages() == 1
                            && y.equals(positions(b, true)) && positions(a).equals(positions(b)),
                    "自动行距带单位时应换算为整缇，页边距和段距的小数向零截断 " + y + positions(b, true));
        }
        // 三个极小自动行距的空段与同字体、合计相同行距的一个空段占高一致。
        String empty = "<w:p><w:pPr><w:spacing w:line=\"%d\" w:lineRule=\"auto\"/></w:pPr></w:p>";
        String gaps = para("A") + empty.formatted(1) + empty.formatted(14) + empty.formatted(23)
                + para("B") + empty.formatted(38) + para("C");
        try (var file = docs.pdf(DocxDocument.open(docs.input(gaps, "", "", Map.of())))) {
            var y = positions(file, true);
            require(Math.abs(y.get("C") - 2 * y.get("B") + y.get("A")) < .01,
                    "小于 0.1 倍的自动行距应按文档指定的倍数排版 " + y);
        }
    }

    private void contextualSpacing() throws IOException {
        fractionalParagraphUnits();
        // 首格无框，次格的段落只比较框属性，不可将整表或段落移到纸面坐标。
        String itemStyles = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:styleId="Box"><w:pPr>
                  <w:framePr w:hAnchor="page" w:vAnchor="page" w:xAlign="center" w:y="708" w:wrap="around"/>
                  <w:suppressOverlap/>
                </w:pPr></w:style></w:styles>
                """);
        String item = """
                <w:p><w:pPr><w:pStyle w:val="Box"/>%s<w:spacing w:before="120" w:after="120"/>
                </w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                """;
        String plain = """
                <w:framePr w:hAnchor="text" w:vAnchor="margin" w:xAlign="left" w:yAlign="inline" w:wrap="auto"/>
                """;
        String around = "<w:framePr w:wrap=\"around\"/>";
        record Pair(String a, String b, int gap) {}
        for (var pair : List.of(new Pair(plain, around, 24), new Pair(around, "", 18),
                new Pair("", "<w:framePr w:y=\"709\"/>", 24), new Pair("", "<w:suppressOverlap w:val=\"0\"/>", 24),
                new Pair(plain, plain + "<w:suppressOverlap w:val=\"0\"/>", 18))) {
            String cells = """
                    <w:tbl><w:tblGrid><w:gridCol w:w="1440"/><w:gridCol w:w="1440"/></w:tblGrid>
                    <w:tr><w:tc>%s</w:tc><w:tc>%s%s</w:tc></w:tr></w:tbl>
                    """.formatted(para("T"), item.formatted(pair.a(), "A"), item.formatted(pair.b(), "B"));
            var sample = docs.input(cells, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, itemStyles);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("A") - y.get("T") - 6) < .2
                                && Math.abs(y.get("B") - y.get("A") - pair.gap()) < .2,
                        "格内段距应依有效框属性合并或相加 " + pair + y);
            }
        }
        String spaced = "<w:p><w:pPr><w:contextualSpacing/><w:spacing w:before=\"140\" w:after=\"220\"/>"
                + "</w:pPr><w:r><w:t>%s</w:t></w:r></w:p>";
        String table = "<w:tbl><w:tblGrid><w:gridCol w:w=\"3960\"/></w:tblGrid>"
                + row("", spaced.formatted("B")) + "</w:tbl>";
        var doc = DocxDocument.open(docs.input(spaced.formatted("A") + table + spaced.formatted("C"), "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 12) < .1 && Math.abs(y.get("C") - y.get("B") - 12) < .1,
                    "同样式段距没有跨过表格边界");
        }
        String first = spaced.formatted("A").replace("</w:pPr>", "<w:sectPr>" + PAGE + "</w:sectPr></w:pPr>");
        var next = DocxDocument.open(docs.input(first + spaced.formatted("B"), "<w:type w:val=\"continuous\"/>", "", Map.of()));
        try (var file = docs.pdf(next)) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 12) < .1, "连续分节不应恢复被同样式抵消的段距");
        }
        String wrapped = "<w:sdt><w:sdtPr/><w:sdtContent>%s</w:sdtContent></w:sdt>";
        String nested = wrapped.formatted("<w:ins>" + wrapped.formatted("%s") + "</w:ins>");
        String deleted = "<w:del>" + para("X") + "</w:del><w:moveFrom>" + para("Y") + "</w:moveFrom>";
        String section = nested.formatted(first) + deleted + wrapped.formatted(spaced.formatted("B"));
        String inTable = wrapped.formatted(spaced.formatted("A")) + deleted
                + nested.formatted(table.replace(spaced.formatted("B"), wrapped.formatted(spaced.formatted("B"))))
                + spaced.formatted("C");
        for (String body : List.of(section, inTable)) {
            var sample = docs.input(body, "<w:type w:val=\"continuous\"/>", "", Map.of());
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require(Math.abs(y.get("B") - y.get("A") - 12) < .1 && !y.containsKey("X") && !y.containsKey("Y")
                                && (body.equals(section) || Math.abs(y.get("C") - y.get("B") - 12) < .1),
                        "同样式段距应跨可见块判断，跳过删除的内容，保留表格和分节边界 " + y);
            }
        }
        String automatic = """
                <w:p><w:pPr><w:spacing w:beforeAutospacing="1" w:afterAutospacing="1"/></w:pPr>
                  <w:r><w:t>%s</w:t></w:r></w:p>
                """;
        String inside = nested.formatted(automatic.formatted("A"))
                + deleted + "<w:moveTo>" + wrapped.formatted(automatic.formatted("B")) + "</w:moveTo>";
        String after = table.replace(spaced.formatted("B"), nested.formatted(automatic.formatted("C")));
        try (var file = docs.pdf(DocxDocument.open(docs.input(inside + after + para("D"), "", "", Map.of())))) {
            var y = positions(file, true);
            require(text(file, 1).equals("ABCD") && Math.abs(y.get("B") - y.get("A") - 26) < .1
                            && Math.abs(y.get("C") - y.get("B") - 26) < .1 && Math.abs(y.get("D") - y.get("C") - 12) < .1,
                    "跨控件应保留自动段距，单元格首尾的普通段落不留自动间隔 " + y);
        }
        // 首段段前在一般模式下折抵分节符的段后距。明确要求段距相加时，
        // 新页首段单独保留段前距，连续节则还须结算上节已占用的段后距。
        for (boolean add : List.of(false, true)) for (boolean continuous : List.of(false, true)) {
            var config = add ? new String(MODERN, UTF_8).replace("<w:compat>",
                    "<w:compat><w:doNotUseHTMLParagraphAutoSpacing/>").getBytes(UTF_8) : MODERN;
            String sections = """
                    <w:p><w:pPr><w:spacing w:after="120"/><w:sectPr>%s</w:sectPr></w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                    <w:p><w:pPr><w:spacing w:before="240"/></w:pPr><w:r><w:t>B</w:t></w:r></w:p>
                    """.formatted(PAGE);
            String type = continuous ? "<w:type w:val=\"continuous\"/>" : "";
            var source = docs.input(sections, type, rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                float expected = (continuous ? 18 : 0) + (add ? 12 : 6);
                require(file.getNumberOfPages() == (continuous ? 1 : 2)
                                && Math.abs(y.get("B") - y.get("A") - expected) < .1f,
                        "跨节段前距折抵错误 " + add + " " + continuous + " " + y);
            }
        }
        // 前段段后 10 磅，下一段显式保留段前 12 磅，应剩 2 磅。反向仅下一段开启则保留前段段后。
        String asymmetry = """
                <w:p><w:pPr><w:contextualSpacing/><w:spacing w:after="200"/></w:pPr><w:r><w:t>X</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:before="240" w:after="200"/></w:pPr><w:r><w:t>Y</w:t></w:r></w:p>
                <w:p><w:pPr><w:contextualSpacing/><w:spacing w:before="240"/></w:pPr><w:r><w:t>Z</w:t></w:r></w:p>
                """;
        var asymmetric = DocxDocument.open(docs.input(asymmetry, "", "", Map.of()));
        try (var file = docs.pdf(asymmetric)) {
            var y = positions(file, true);
            require(Math.abs(y.get("Y") - y.get("X") - 14) < .1 && Math.abs(y.get("Z") - y.get("Y") - 22) < .1,
                    "同样式单侧段距抵消时丢失差额或多余留白");
        }
        for (boolean add : List.of(false, true)) for (int prior : List.of(119, 120, 121)) {
            var cfg = add ? new String(MODERN, UTF_8).replace("<w:compat>",
                    "<w:compat><w:doNotUseHTMLParagraphAutoSpacing/>").getBytes(UTF_8) : MODERN;
            var text = """
                    <w:p><w:pPr><w:contextualSpacing/><w:spacing w:after="%d"/></w:pPr><w:r><w:t>P</w:t></w:r></w:p>
                    <w:p><w:pPr><w:contextualSpacing w:val="0"/><w:spacing w:before="120" w:after="120"/></w:pPr><w:r><w:t>Q</w:t></w:r></w:p>
                    <w:p><w:pPr><w:contextualSpacing/><w:spacing w:before="120"/></w:pPr><w:r><w:t>R</w:t></w:r></w:p>
                    """.formatted(prior);
            try (var file = docs.pdf(DocxDocument.open(docs.input(text, "", rel("cfg","settings","settings.xml"),
                    Map.of("word/settings.xml", cfg))))) {
                var points = positions(file, true);
                float expected = add ? 6 : Math.max(0, 120-prior)/20f;
                require(Math.abs(points.get("Q") - points.get("P") - 12 - expected) < .02f
                                && Math.abs(points.get("R") - points.get("Q") - 18) < .02f,
                        "单侧取消段距应分别服从相加和折叠模式 " + add + " " + prior + " " + points);
            }
        }
        String gaps = """
                <w:p><w:pPr><w:spacing w:beforeLines="0" w:before="40" w:afterLines="50" w:after="100"/></w:pPr>
                  <w:r><w:t>B</w:t></w:r></w:p>
                """;
        for (var grid : new String[]{"", "<w:docGrid w:type=\"lines\" w:linePitch=\"312\"/>"}) {
            var dots = DocxDocument.open(docs.input(para("A") + gaps + para("C"), grid, "", Map.of()));
            try (var file = docs.pdf(dots)) {
                var y = positions(file, true);
                require(Math.abs(y.get("B") - y.get("A") - 14) < .1
                        && Math.abs(y.get("C") - y.get("B") - (grid.isEmpty() ? 18 : 19.8)) < .1,
                        "段距的磅值、按行计量与文档网格优先级错误");
            }
        }

        String inherited = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:styleId="Gaps"><w:pPr>
                  <w:spacing w:before="60" w:beforeLines="50" w:after="100" w:afterLines="50"/>
                </w:pPr></w:style></w:styles>
                """);
        String mixed = """
                <w:p><w:pPr><w:pStyle w:val="Gaps"/><w:spacing w:beforeLines="0" w:after="20"/></w:pPr>
                  <w:r><w:t>B</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("A") + mixed + para("C"), "", "", Map.of(), PAGE, inherited)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 15) < .1 && Math.abs(y.get("C") - y.get("B") - 18) < .1,
                    "0 行仅取消行数，磅值与行数须分别继承");
        }
    }

    private void gridPagination() throws IOException {
        // 混排行的上下缘可来自不同字面，增减的行距按最高单一字面计算。
        String mixedLine = """
                <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="auto" w:before="0" w:after="0"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Book Antiqua" w:hAnsi="Book Antiqua"/>
                    <w:sz w:val="24"/></w:rPr><w:t>%s</w:t></w:r>
                  <w:r><w:rPr><w:rFonts w:ascii="Symbol" w:hAnsi="Symbol" w:eastAsia="Symbol" w:cs="Symbol"/>
                    <w:sz w:val="24"/></w:rPr><w:t>\uf07b</w:t></w:r></w:p>
                """;
        for (int line : new int[]{180, 240, 360}) {
            String mixed = mixedLine.formatted(line, "X") + mixedLine.formatted(line, "Y");
            try (var file = docs.pdf(DocxDocument.open(docs.input(mixed, "", "", Map.of())))) {
                var faces = characterFonts(file);
                if (faces.getOrDefault("X", "").contains("BookAntiqua")
                        && faces.values().stream().anyMatch(name -> name.contains("SymbolMT"))) {
                    var y = positions(file, true);
                    float expected = line == 180 ? 11.78f : line == 240 ? 15.45f : 22.80f;
                    require(Math.abs(y.get("Y") - y.get("X") - expected) < .05,
                            "混排行误将跨字面行框乘以行距 " + line + " " + y);
                }
            }
        }

        // 9 磅 Arial 上移 5 磅。空段按完整的移动后字高计算倍数行距，
        // 正文和 FORMTEXT 只对原字高取倍数。单元格和正文使用同一基线。
        String rise = "<w:rPr><w:position w:val=\"10\"/></w:rPr>";
        String form = """
                <w:r>%s<w:fldChar w:fldCharType="begin"/></w:r>
                <w:r>%s<w:instrText> FORMTEXT </w:instrText></w:r>
                <w:r>%s<w:fldChar w:fldCharType="separate"/></w:r>
                <w:r>%s<w:t>\u2002</w:t></w:r>
                <w:r>%s<w:fldChar w:fldCharType="end"/></w:r>
                """.formatted(rise, rise, rise, rise, rise);
        String frame = """
                <w:p><w:pPr><w:spacing w:line="360" w:lineRule="auto"/>%s</w:pPr>%s</w:p>""";
        String shifted = para("A") + frame.formatted(rise, "") + para("B") + frame.formatted(rise, form) + para("C");
        String cell = "<w:tbl><w:tblGrid><w:gridCol w:w=\"3000\"/></w:tblGrid><w:tr><w:tc>"
                + shifted + "</w:tc></w:tr></w:tbl>";
        for (String body : List.of(shifted, cell)) {
            var path = docs.input(body, "", "", Map.of(), PAGE, LATIN_STYLES.replace("Calibri", "Arial"));
            try (var file = docs.pdf(DocxDocument.open(path))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("B") - y.get("A") - 32.16) < .05
                                && Math.abs(y.get("C") - y.get("B") - 30.62) < .05,
                        "空段与域的升降量未按相应行框计入倍数行距 " + y);
            }
        }
        // 同样的半方空格，文本域占位符保留字符框的上下边距，普通留白不改变行高。
        String borderRun = "<w:rPr><w:bdr w:val=\"single\" w:sz=\"8\"/></w:rPr>";
        String placeholder = form.replace(rise, borderRun).replace("w:fldCharType=\"begin\"/>",
                "w:fldCharType=\"begin\"><w:ffData><w:name w:val=\"field\"/><w:textInput/></w:ffData></w:fldChar>");
        String comparison = para("A") + frame.formatted("", placeholder) + para("B")
                + frame.formatted("", "<w:r>" + borderRun + "<w:t>\u2002</w:t></w:r>") + para("C");
        try (var file = docs.pdf(DocxDocument.open(docs.input(comparison, "", "", Map.of(), PAGE, LATIN_STYLES)))) {
            var y = positions(file, true);
            require(Math.abs((y.get("B") - y.get("A")) - (y.get("C") - y.get("B")) - 3) < .05,
                    "文本域字符框应随行距计高一次 " + y);
        }
        String top = """
                <w:p><w:pPr><w:spacing w:line="360" w:lineRule="auto"/><w:textAlignment w:val="top"/>
                <w:rPr><w:position w:val="-10"/><w:sz w:val="22"/></w:rPr></w:pPr></w:p>""";
        String compressed = """
                <w:p><w:pPr><w:spacing w:line="180" w:lineRule="auto"/></w:pPr>
                <w:r><w:rPr><w:position w:val="-30"/></w:rPr><w:t>X</w:t></w:r>
                <w:r><w:t>Y</w:t></w:r></w:p>""";
        var marks = docs.input(para("A") + top + para("B") + compressed + para("C"), "", "", Map.of(),
                PAGE, LATIN_STYLES.replace("Calibri", "Arial"));
        try (var file = docs.pdf(DocxDocument.open(marks))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 1 && Math.abs(y.get("B") - y.get("A") - 37.93) < .05
                            && Math.abs(y.get("C") - y.get("B") - 34.76) < .05
                            && Math.abs(y.get("X") - y.get("B") - 27.48) < .05
                            && Math.abs(y.get("Y") - y.get("B") - 12.48) < .05,
                    "空段未共用顶端对齐点，或压缩时重复缩减了文字升降占高 " + y);
        }
        String minimum = """
                <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="atLeast"/></w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                """;
        for (var settings : new String[]{"", "<w:docGrid w:type=\"lines\" w:linePitch=\"312\"/>"}) {
            var body = minimum.formatted(480, "A") + minimum.formatted(720, "B");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, settings, "", Map.of())))) {
                var y = positions(file, true);
                require(Math.abs(y.get("B") - y.get("A") - 36) < .06, "最小行距的新增空白应放在基线上方");
            }
        }
        // 正文区余 30 磅。36 磅网格中的 9 磅文字可排下，固定行高和最小行距上方的增量仍要保留。
        String first = minimum.formatted(1320, "A").replace("atLeast", "exact");
        String largeGrid = "<w:docGrid w:type=\"lines\" w:linePitch=\"720\"/>";
        for (int spacing : new int[]{25, 960, 720}) {
            String last = minimum.formatted(spacing, "B");
            if (spacing == 720) last = last.replace("atLeast", "exact");
            try (var file = docs.pdf(DocxDocument.open(docs.input(first + last, largeGrid, "", Map.of())))) {
                boolean fits = spacing == 25;
                require(file.getNumberOfPages() == (fits ? 1 : 2) && text(file, fits ? 1 : 2).endsWith("B"),
                        "最小行距在页底只扣除网格下方留白 " + last);
            }
        }
        String centered = """
                <w:p><w:pPr><w:textAlignment w:val="center"/><w:spacing w:line="600" w:lineRule="exact"/></w:pPr>
                  <w:r><w:t>A</w:t></w:r><w:r><w:rPr><w:sz w:val="36"/></w:rPr><w:t>B</w:t></w:r></w:p>
                """;
        String compat = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:spaceForUL/></w:compat></w:settings>";
        var legacy = DocxDocument.open(docs.input(centered, "", rel("a", "settings", "settings.xml"),
                Map.of("word/settings.xml", compat.getBytes(UTF_8))));
        try (var normal = docs.pdf(DocxDocument.open(docs.input(centered, "", "", Map.of()))); var other = docs.pdf(legacy)) {
            var y = positions(normal, true);
            var y2 = positions(other, true);
            require(y.get("B") > y.get("A") && Math.abs(y.get("B") - y2.get("B") - 9) < .05,
                    "固定行距居中应区分字体基线和 spaceForUL 兼容选项");
        }
        String indexed = """
                <w:p><w:pPr><w:textAlignment w:val="%s"/><w:spacing w:line="360" w:lineRule="auto"/></w:pPr>
                <w:r><w:rPr><w:sz w:val="24"/></w:rPr><w:t>%s</w:t></w:r>
                <w:r><w:rPr><w:sz w:val="24"/><w:vertAlign w:val="%s"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                """;
        for (String alignment : List.of("center", "top")) {
            String lines = indexed.formatted(alignment, "D", "baseline", "H")
                    + indexed.formatted(alignment, "A", "baseline", "N")
                    + indexed.formatted(alignment, "B", "superscript", "S")
                    + indexed.formatted(alignment, "C", "subscript", "T");
            var path = docs.input(lines, "<w:docGrid w:type=\"lines\" w:linePitch=\"312\"/>", "", Map.of(),
                    PAGE.replace("2400", "4800"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(path))) {
                var y = positions(file, true);
                float leading = y.get("A") - y.get("D");
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("B") - y.get("A") - leading) < .06
                        && Math.abs(y.get("C") - y.get("B") - leading) < .06
                        && y.get("B") - y.get("S") > 3 && y.get("B") - y.get("S") < 5
                        && y.get("T") > y.get("C"), "上下标影响原字号的网格行高或对齐点 " + alignment + y);
            }
        }
        // Word 按原字号计算行高。Calibri 11、12 磅的上标都上移约 4 磅，Cambria 12 磅上移约 3 磅。
        String cambria = indexed.replace("<w:rPr>", "<w:rPr><w:rFonts w:ascii=\"Cambria\"/>");
        String scripts = indexed.formatted("baseline", "A", "superscript", "I").replace("val=\"24\"", "val=\"22\"")
                + indexed.formatted("baseline", "B", "superscript", "J")
                + cambria.formatted("baseline", "C", "superscript", "K")
                + cambria.formatted("baseline", "D", "subscript", "L").replace("val=\"24\"", "val=\"32\"")
                + indexed.formatted("baseline", "E", "superscript", "M").replace("val=\"24\"", "val=\"30\"")
                + cambria.formatted("baseline", "F", "subscript", "N").replace("val=\"24\"", "val=\"50\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(scripts, "", "", Map.of(), PAGE.replace("2400", "6000"), STYLES)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("A") - y.get("I") - 4) < .05 && Math.abs(y.get("B") - y.get("J") - 4) < .05
                    && Math.abs(y.get("C") - y.get("K") - 3) < .05 && Math.abs(y.get("L") - y.get("D") - 1) < .05,
                    "Calibri 和 Cambria 的上下标升降应遵循各自的字族度量 " + y);
            var sizes = fontSizes(file);
            require(sizes.get("M") == 9.5f && sizes.get("N") == 16,
                    "上下标按字族的精确缩放比例舍入到半磅 " + sizes);
        }

        // Word 在 96 磅版心能放下这五行和 216 twip 的尾行。尾行再加一个 twip 就要换页。
        String grid = "<w:docGrid w:type=\"lines\" w:linePitch=\"311\"/>";
        String rows = """
                <w:p><w:pPr><w:spacing w:line="263" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="16"/></w:rPr><w:t>G</w:t></w:r></w:p>
                """.repeat(5);
        for (int height : new int[]{216, 217}) {
            String end = """
                    <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr>
                      <w:r><w:rPr><w:sz w:val="16"/></w:rPr><w:t>Z</w:t></w:r></w:p>
                    """.formatted(height);
            try (var file = docs.pdf(DocxDocument.open(docs.input(rows + end, grid, "", Map.of())))) {
                if (height == 216) {
                    require(file.getNumberOfPages() == 1 && text(file, 1).equals("GGGGGZ"), "文档网格提前换页");
                } else {
                    require(file.getNumberOfPages() == 2 && text(file, 1).equals("GGGGG")
                            && text(file, 2).equals("Z"), "尾行越过文档网格分页边界");
                }
            }
        }
    }

    private void dropCaps() throws IOException {
        String initial = """
                <w:p><w:pPr><w:framePr w:dropCap="%s" w:lines="2" w:hSpace="80" w:wrap="around"/>
                  <w:spacing w:line="480" w:lineRule="exact"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="40"/></w:rPr><w:t>L</w:t></w:r></w:p>
                """;
        String body = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="exact"/>
                  <w:ind w:left="80" w:firstLine="60"/></w:pPr>
                  <w:r><w:t>A</w:t><w:br/><w:t>B</w:t><w:br/><w:t>C</w:t></w:r></w:p>
                """;
        for (boolean margin : List.of(false, true)) {
            String cap = initial.formatted(margin ? "margin" : "drop");
            String mark = margin ? "" : "<w:bookmarkStart w:id=\"2\" w:name=\"body\"/>";
            var doc = DocxDocument.open(docs.input(cap + mark + body, "", "", Map.of(),
                    PAGE.replace("w:left=\"240\"", "w:left=\"720\""), STYLES));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("C") - 40) < .1 && Math.abs(x.get("A") - x.get("B") - 3) < .1
                                && Math.abs(y.get("C") - y.get("A") - 24) < .1
                                && (margin ? x.get("L") < 32 && Math.abs(x.get("B") - 40) < .1
                                : Math.abs(x.get("L") - 36) < .1 && x.get("B") > 46),
                        "首字框应占用指定的实测高度，栏外首字不挤占正文，缩进不能重复计算 " + x + " " + y);
            }
        }
        var orphan = DocxDocument.open(docs.modern(initial.formatted("drop")));
        try (var file = docs.pdf(orphan)) {
            require(positions(file).containsKey("L"), "没有后续正文时仍保留首字");
        }
    }

    private void paragraphPropertyBoundaries() throws IOException {
        String styles = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:styleId="Hidden"><w:rPr><w:vanish/></w:rPr></w:style>
                </w:styles>""");
        String body = """
                <w:p><w:pPr/><w:pPr><w:pStyle w:val="Hidden"/></w:pPr>
                  <w:bookmarkStart w:id="1" w:name="Ref"/><w:r><w:t>hidden</w:t></w:r><w:bookmarkEnd w:id="1"/>
                </w:p>
                <w:p><w:fldSimple w:instr=" REF Ref "><w:r><w:t>cache</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:pPr/><w:pPr><w:sectPr>%s</w:sectPr></w:pPr></w:p>
                <w:p><w:pPr/><w:r><w:t>B</w:t></w:r><w:pPr><w:sectPr>%s</w:sectPr></w:pPr></w:p>
                """.formatted(PAGE, PAGE);
        var doc = DocxDocument.open(docs.input(body + para("C"), "", "", Map.of(), PAGE, styles));
        try (var file = docs.pdf(doc)) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("cache") && text(file, 2).equals("BC"),
                    "REF 与分节须按连续 pPr 取值，不能跨过正文");
        }
    }

    private void styleIdentity() throws IOException {
        String styles = STYLES.replace("</w:styles>", """
                <w:style w:styleId="H"><w:name w:val="heading 1"/></w:style>
                <w:style w:type="character" w:styleId="Hide"><w:rPr><w:vanish/></w:rPr></w:style>
                <w:style w:type="paragraph" w:styleId="P"><w:basedOn w:val="Hide"/></w:style>
                <w:style w:type="table" w:styleId="Grid"><w:rPr><w:vanish/></w:rPr></w:style>
                </w:styles>""");
        String body = """
                <w:p><w:pPr><w:pStyle w:val="H"/></w:pPr><w:r><w:t>New</w:t></w:r></w:p>
                <w:p><w:fldSimple w:instr=" STYLEREF 1 "><w:r><w:t>Old</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:pPr><w:pStyle w:val="P"/></w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:rStyle w:val="Grid"/></w:rPr><w:t>B</w:t></w:r>
                  <w:r><w:rPr><w:rStyle w:val="Hide"/></w:rPr><w:t>C</w:t></w:r></w:p>
                """;
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, styles));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("NewNewAB"),
                    "缺省类型为段落样式，错引其他类型不能隐藏正文");
        }
    }
}

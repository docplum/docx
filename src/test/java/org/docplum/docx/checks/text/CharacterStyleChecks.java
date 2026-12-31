package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.PdfProbe.yellowHeight;
import static org.docplum.docx.checks.WordXml.LATIN_STYLES;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;

/** 文字装饰、边框、复杂文字字号、大小写与修订。 */
public record CharacterStyleChecks(DocxFixtures docs) {
    public void run() throws IOException {
        textDecoration();
        characterBorders();
        scriptSizes();
        smallCapitals();
        trackedChanges();
    }

    private void textDecoration() throws IOException {
        // 字符样式的着重号按非空白字符绘制，局部 none 取消。固定行距不随标记扩大。
        String accent = """
                <w:p><w:pPr><w:spacing w:line="600" w:lineRule="exact"/></w:pPr>
                  <w:r><w:rPr><w:rStyle w:val="Marked"/></w:rPr><w:t>A B</w:t></w:r>
                  <w:r><w:rPr><w:rStyle w:val="Marked"/><w:em w:val="none"/></w:rPr><w:t>C</w:t></w:r>
                </w:p>
                """;
        String accents = STYLES.replace("</w:styles>", """
                <w:style w:type="character" w:styleId="Marked">
                  <w:rPr><w:sz w:val="36"/><w:em w:val="dot"/></w:rPr>
                </w:style></w:styles>""");
        var markedDoc = DocxDocument.open(docs.input(accent, "", "", Map.of(), PAGE, accents));
        try (var marked = docs.pdf(markedDoc);
             var plain = docs.pdf(DocxDocument.open(docs.input(accent, "", "", Map.of(), PAGE,
                     accents.replace("val=\"dot\"", "val=\"none\""))))) {
            var xs = positions(plain);
            require(xs.equals(positions(marked)) && positions(plain, true).equals(positions(marked, true))
                    && new PDFTextStripper().getText(marked).strip().equals("A BC"), "着重号改变了固定行距或正文");
            var image = new PDFRenderer(marked).renderImage(0, 6);
            var ref = new PDFRenderer(plain).renderImage(0, 6);
            int first = 0, second = 0, other = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    if (image.getRGB(x, y) == ref.getRGB(x, y)) continue;
                    if (x / 6f < xs.get("A") + 11) first++;
                    else if (x / 6f >= xs.get("B") && x / 6f < xs.get("C")) second++;
                    else other++;
                }
            }
            require(first > 10 && second > 10 && other == 0,
                    "着重号缺失或多画 " + first + "/" + second + "/" + other);
        }
        String auto = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:em w:val="%s"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(auto.formatted("none", "A") + auto.formatted("none", "B")
                + auto.formatted("dot", "C") + auto.formatted("underDot", "D") + auto.formatted("none", "E"))))) {
            var ys = positions(file, true);
            float step = ys.get("B") - ys.get("A");
            require(Math.abs(ys.get("C") - ys.get("B") - 1.25f * step) < .1f
                    && Math.abs(ys.get("D") - ys.get("C") - step) < .1f
                    && Math.abs(ys.get("E") - ys.get("D") - 1.25f * step) < .1f, "上下着重号留白方向 " + ys);
        }

        String lit = """
                <w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="%d" w:lineRule="%s"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Calibri"/><w:sz w:val="%d"/>
                    <w:highlight w:val="yellow"/><w:shd w:fill="0000FF"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                """;
        String sample = lit.formatted(240, "auto", 40, "A A") + lit.formatted(240, "auto", 40, "V V")
                + lit.formatted(520, "exact", 16, "M M");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(sample)))) {
            var ys = positions(file, true);
            float line = Math.abs(ys.get("V") - ys.get("A"));
            float height = yellowHeight(file);
            require(Math.abs(height - 2 * line - 26) < .6f,
                    "高亮须覆盖两行单倍行距与一行固定行距，优先于文字底纹 " + height + " / " + line);
        }

        String pair = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Arial"/><w:kern w:val="2"/><w:sz w:val="144"/>%s</w:rPr><w:t>A</w:t></w:r>
                  <w:r><w:rPr><w:rFonts w:ascii="Arial"/><w:kern w:val="2"/><w:sz w:val="144"/>%s</w:rPr><w:t>V</w:t></w:r>
                </w:p>
                """;
        String highlighted = pair.formatted("<w:highlight w:val=\"lightGray\"/>", "<w:highlight w:val=\"yellow\"/>");
        try (var plain = docs.pdf(DocxDocument.open(docs.modern(pair.formatted("", ""))));
             var marked = docs.pdf(DocxDocument.open(docs.modern(highlighted)))) {
            require(positions(plain).equals(positions(marked)), "相邻异色高亮不应改变字偶距");
            var reference = new PDFRenderer(plain).renderImage(0, 4);
            var actual = new PDFRenderer(marked).renderImage(0, 4);
            int hidden = 0, gray = 0, yellow = 0;
            for (int y = 0; y < reference.getHeight(); y++) {
                for (int x = 0; x < reference.getWidth(); x++) {
                    int rgb = actual.getRGB(x, y) & 0xffffff;
                    if ((reference.getRGB(x, y) & 0xffffff) == 0 && rgb != 0) hidden++;
                    if (rgb == 0xc0c0c0) gray++;
                    if (rgb == 0xffff00) yellow++;
                }
            }
            require(hidden == 0 && gray > 0 && yellow > 0, "后字的高亮截断了前字笔画或丢失底色 " + hidden);
        }
        String firstOnly = pair.formatted("<w:u w:val=\"single\" w:color=\"008000\"/>", "<w:highlight w:val=\"yellow\"/>");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(firstOnly)))) {
            int edge = Math.round(4 * positions(file).get("V"));
            var image = new PDFRenderer(file).renderImage(0, 4);
            int last = -1;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = last + 1; x < image.getWidth(); x++) {
                    if ((image.getRGB(x, y) & 0xffffff) == 0x008000) last = x;
                }
            }
            require(last >= 0 && Math.abs(last + 1 - edge) <= 1, "前字下划线须在后字高亮边缘结束 " + last + " / " + edge);
        }

        // 两个同字号的空段，第二个仅在段落标记上设置阴影。不能丢失占位或画出多余文字。
        String blank = """
                <w:p xmlns:e="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:pPr><w:spacing w:line="240" w:lineRule="atLeast"/>
                    <w:rPr><w:sz w:val="32"/>%s</w:rPr>
                  </w:pPr>
                </w:p>
                """;
        String shadow = """
                <e:shadow e:blurRad="50800" e:dist="38100" e:dir="2700000" e:sx="100000" e:sy="100000">
                  <e:srgbClr e:val="000000"/>
                </e:shadow>
                """;
        String label = "<w:p><w:r><w:t>%s</w:t></w:r></w:p>";
        String lines = label.formatted("A") + blank.formatted("") + label.formatted("B")
                + blank.formatted(shadow) + label.formatted("C");
        try (var file = docs.pdf(DocxDocument.open(docs.input(lines, "", "", Map.of(), PAGE.replace("2400", "4800"), STYLES)))) {
            var y = positions(file, true);
            float extra = y.get("C") - y.get("B") - (y.get("B") - y.get("A"));
            require(text(file, 1).equals("ABC") && Math.abs(extra - 2.8f) < .25f, "空行文字阴影的行高错误 " + y);
        }

        String theme = """
                <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <a:themeElements><a:clrScheme name="Test">
                    <a:lt2><a:srgbClr val="E7E6E6"/></a:lt2>
                    <a:accent1><a:srgbClr val="FFCA08"/></a:accent1>
                    <a:accent2><a:srgbClr val="4F81BD"/></a:accent2>
                  </a:clrScheme></a:themeElements>
                </a:theme>
                """;
        String body = """
                <w:p><w:pPr><w:spacing w:line="480" w:lineRule="exact"/></w:pPr><w:r><w:rPr>
                  <w:sz w:val="36"/><w:color w:val="000001" w:themeColor="accent2" w:themeShade="80"/>
                  <w:u w:val="double" w:color="00FF00" w:themeColor="accent1" w:themeShade="BF"/>
                </w:rPr><w:t>Double</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:u w:val="words" w:color="FF0000"/></w:rPr><w:t>One Two</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:u w:val="wavyHeavy"/></w:rPr><w:t>Wave</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:dstrike/></w:rPr><w:t>Strike</w:t></w:r></w:p>
                """;
        var doc = DocxDocument.open(docs.input(body, "", rel("t", "theme", "theme/theme1.xml"),
                Map.of("word/theme/theme1.xml", theme.getBytes(UTF_8))));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0, 6);
            int bands = 0;
            boolean inBand = false;
            for (int y = 0; y < image.getHeight(); y++) {
                int count = 0;
                for (int x = 0; x < image.getWidth(); x++) {
                    if ((image.getRGB(x, y) & 0xffffff) == 0xc49a00) count++;
                }
                if (count > 60 && !inBand) bands++;
                inBand = count > 60;
            }
            require(bands == 2 && text(file, 1).equals("DoubleOneTwoWaveStrike"),
                    "PDF 主题色双下划线或可复制文本错误 " + bands);
        }
    }

    private void characterBorders() throws IOException {
        var content = """
                <w:p><w:pPr><w:spacing w:line="480" w:lineRule="exact"/></w:pPr>
                  <w:r><w:rPr><w:rStyle w:val="25"/></w:rPr><w:t xml:space="preserve"> A</w:t></w:r>
                  <w:bookmarkStart w:id="3" w:name="split"/>
                  <w:r><w:rPr><w:bdr w:val="single" w:sz="8" w:space="1" w:color="CA2112"/><w:b/></w:rPr><w:t>B</w:t></w:r>
                  <w:bookmarkEnd w:id="3"/>
                  <w:r><w:rPr><w:rStyle w:val="25"/></w:rPr><w:t xml:space="preserve"> </w:t></w:r>
                  <w:r><w:rPr><w:rStyle w:val="25"/><w:bdr w:val="nil"/></w:rPr><w:t>outside</w:t></w:r>
                </w:p>
                """;
        var styles = STYLES.replace("<w:u w:val=\"single\"/>",
                "<w:bdr w:val=\"single\" w:sz=\"8\" w:space=\"1\" w:color=\"CA2112\"/>");
        var doc = DocxDocument.open(docs.input(content, "", "", Map.of(), PAGE, styles));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            int left = image.getWidth(), right = 0, vertical = 0;
            for (int x = 0; x < image.getWidth(); x++) {
                int count = 0;
                for (int y = 0; y < image.getHeight(); y++) {
                    if ((image.getRGB(x, y) & 0xffffff) == 0xca2112) count++;
                }
                if (count > 20) {
                    if (x > right + 1) vertical++;
                    left = Math.min(left, x);
                    right = x;
                }
            }
            require(vertical == 2 && Math.abs(left - 48) <= 1 && right - left > 65 && right - left < 120
                    && text(file, 1).contains("outside"), "字符边框应保留首尾空格且不分割文字 " + vertical + "/" + left + "/" + right);
        }
        String fit = """
                <w:p>
                  <w:r><w:rPr><w:rStyle w:val="25"/><w:fitText w:id="2" w:val="800"/></w:rPr><w:t>A</w:t></w:r>
                  <w:r><w:rPr><w:fitText w:id="2" w:val="800"/><w:color w:val="004488"/></w:rPr><w:t>BC</w:t></w:r>
                  <w:r><w:t>Z</w:t></w:r>
                </w:p>
                """;
        doc = DocxDocument.open(docs.input(fit, "", "", Map.of(), PAGE, styles));
        try (var file = docs.pdf(doc)) {
            var x = positions(file);
            var image = new PDFRenderer(file).renderImage(0, 4);
            int sides = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                if ((image.getRGB(50, y) & 0xffffff) == 0xca2112
                        && (image.getRGB(222, y) & 0xffffff) == 0xca2112) sides++;
            }
            require(sides > 30 && Math.abs(x.get("A") - 14) < .05f && Math.abs(x.get("Z") - 56) < .05f,
                    "固定宽度的多个文字片段应用一个完整边框 " + x + "/" + sides);
        }

        var row = """
                <w:p><w:pPr><w:spacing w:line="360" w:lineRule="auto" w:before="0" w:after="0"/></w:pPr>
                  <w:r><w:rPr>%s</w:rPr><w:t xml:space="preserve">%s</w:t></w:r>
                </w:p>
                """;
        var box = "<w:bdr w:val=\"single\" w:sz=\"8\" w:space=\"1\"/>";
        var rows = row.formatted("", "A") + row.formatted("", "B")
                + row.formatted(box, "C") + row.formatted(box, "D")
                + row.formatted(box, " E") + row.formatted(box, " F");
        try (var file = docs.pdf(DocxDocument.open(docs.input(rows, "", "", Map.of(), PAGE.replace("2400", "4800"), STYLES)))) {
            var y = positions(file, true);
            float normal = y.get("B") - y.get("A");
            require(file.getNumberOfPages() == 1 && Math.abs(y.get("D") - y.get("C") - normal - 6) < .1f
                    && Math.abs(y.get("F") - y.get("E") - normal) < .1f,
                    "字面上下的边框和内距应计入多倍行距，首个字符为空格的框保留原行距 " + y);
        }
    }

    private void trackedChanges() throws IOException {
        String body = """
                <w:p><w:pPr><w:ind w:left="1000"/><w:rPr><w:del w:id="1"/></w:rPr></w:pPr>
                  <w:r><w:t>A</w:t></w:r><w:del w:id="2"><w:r><w:delText>Old</w:delText></w:r></w:del></w:p>
                <w:bookmarkStart w:id="0" w:name="SectionA"/>
                <w:p><w:pPr><w:rPr><w:del w:id="3"/></w:rPr></w:pPr>
                  <w:ins w:id="4"><w:r><w:t>B</w:t></w:r></w:ins></w:p>
                <w:p><w:pPr><w:ind w:left="400"/></w:pPr><w:r><w:t>C</w:t></w:r></w:p>
                <w:bookmarkEnd w:id="0"/>
                <w:tbl><w:tblGrid><w:gridCol w:w="1120"/></w:tblGrid>
                  <w:tr><w:trPr><w:del w:id="5"/></w:trPr><w:tc><w:p><w:r><w:t>OldRow</w:t></w:r></w:p></w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:cellDel w:id="6"/></w:tcPr><w:p><w:r><w:t>OldCell</w:t></w:r></w:p></w:tc>
                    <w:tc><w:p><w:r><w:t>D</w:t></w:r></w:p></w:tc></w:tr>
                </w:tbl>
                """;
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var y = positions(file, true);
            require(text(file, 1).equals("ABCD") && Math.abs(positions(file).get("A") - 32) < .1
                    && y.get("A").equals(y.get("B")) && y.get("B").equals(y.get("C")),
                    "多段删除段落标记后须合并到最后保留的段落并继承其缩进");
        }
    }

    private void smallCapitals() throws IOException {
        String words = """
                <w:p><w:r><w:rPr><w:smallCaps/><w:sz w:val="28"/></w:rPr><w:t>Abc def G</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:sz w:val="28"/></w:rPr><w:t>A</w:t></w:r>
                  <w:r><w:rPr><w:sz w:val="22"/></w:rPr><w:t xml:space="preserve">BC DEF </w:t></w:r>
                  <w:r><w:t>H</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(words, "", "", Map.of())))) {
            var x = positions(file);
            require(Math.abs(x.get("G") - x.get("H")) < .05,
                    "14 磅小型大写中的原小写字母和普通空格应以 11 磅计宽 " + x);
        }

        String styles = LATIN_STYLES.replace("w:line=\"240\"", "w:line=\"520\"")
                .replace("w:sz w:val=\"18\"", "w:sz w:val=\"40\"")
                .replace("</w:styles>", """
                    <w:style w:type="character" w:styleId="Small"><w:rPr><w:smallCaps/></w:rPr></w:style>
                    <w:style w:type="character" w:styleId="Plain"><w:basedOn w:val="Small"/>
                      <w:rPr><w:smallCaps/></w:rPr></w:style>
                    </w:styles>
                    """);
        String body = """
                <w:p>
                  <w:r><w:rPr><w:rStyle w:val="Small"/></w:rPr><w:t>Ab3,ß</w:t></w:r>
                  <w:r><w:rPr><w:rStyle w:val="Small"/><w:smallCaps w:val="0"/></w:rPr><w:t>c</w:t></w:r>
                  <w:r><w:rPr><w:rStyle w:val="Plain"/></w:rPr><w:t>d</w:t></w:r>
                  <w:r><w:rPr><w:caps/></w:rPr><w:t>e</w:t></w:r>
                </w:p>
                """;
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, styles));
        try (var file = docs.pdf(doc)) {
            var sizes = fontSizes(file);
            require(text(file, 1).equals("AB3,SScDE") && sizes.get("A") == 20 && sizes.get("B") == 16
                    && sizes.get("3") == 20 && sizes.get(",") == 20 && sizes.get("S") == 16
                    && sizes.get("c") == 20 && sizes.get("D") == 16 && sizes.get("E") == 20,
                    "小型大写只应缩小原小写字母，派生字符样式重复声明应保持开启，显式关闭须生效 " + sizes);
        }
    }

    private void emptyBidiLines() throws IOException {
        String styles = STYLES.replace("w:lineRule=\"exact\"", "w:lineRule=\"auto\"")
                .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"20\"/><w:szCs w:val=\"36\"/>")
                .replace("</w:styles>", """
                  <w:style w:type="paragraph" w:styleId="Right"><w:pPr><w:bidi/></w:pPr></w:style>
                </w:styles>
                """);
        String right = "<w:pPr><w:pStyle w:val=\"Right\"/></w:pPr>";
        String blank = "<w:p>" + right + "</w:p>";
        String body = para("A") + blank + para("B")
                + "<w:p><w:pPr><w:pStyle w:val=\"Right\"/><w:bidi w:val=\"0\"/></w:pPr></w:p>" + para("C")
                + "<w:p><w:pPr><w:bidi/><w:rPr><w:rtl w:val=\"0\"/></w:rPr></w:pPr>"
                + "<w:r><w:t xml:space=\"preserve\"> </w:t></w:r></w:p>" + para("D")
                + "<w:p>" + right + "<w:r><w:br/></w:r></w:p>" + para("E")
                + "<w:p>" + right + "<w:r><w:t>F</w:t></w:r></w:p>" + para("G");
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE.replace("2400", "5600"), styles)))) {
            var y = positions(file, true);
            float line = y.get("G") - y.get("F");
            float blankLine = y.get("B") - y.get("A") - line;
            require(file.getNumberOfPages() == 1 && Math.abs(blankLine - 1.8f * line) < .3f
                            && Math.abs(y.get("C") - y.get("B") - 2 * line) < .3f
                            && Math.abs(y.get("D") - y.get("C") - line - blankLine) < .3f
                            && Math.abs(y.get("E") - y.get("D") - line - 2 * blankLine) < .3f
                            && fontSizes(file).get("F") == 10f,
                    "双向段落按 szCs 量空段与手动换行，显式关闭和普通西文仍按 sz " + y);
        }
    }

    private void complexLineHeight() throws IOException {
        if (!docs.hasFont("Arial Unicode.ttf")) return;
        String pair = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto" w:before="0" w:after="0"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Arial Unicode MS" w:cs="Arial Unicode MS"/>
                    <w:sz w:val="16"/><w:szCs w:val="16"/>%s</w:rPr>
                    <w:t>%s</w:t><w:br/><w:t>%s</w:t></w:r></w:p>
                """;
        String digits = pair.replace("<w:sz w:val=\"16\"/>", "<w:sz w:val=\"22\"/>");
        String body = pair.formatted("", "A", "B") + pair.formatted("<w:cs/>", "C", "D")
                + pair.formatted("<w:rtl/>", "E", "F")
                + digits.formatted("<w:rtl/><w:lang w:bidi=\"ar-SA\"/>", "1", "2")
                + digits.formatted("<w:rtl/><w:lang w:bidi=\"he-IL\"/>", "3", "4");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
            var y = positions(file, true);
            float regular = y.get("B") - y.get("A"), complex = y.get("D") - y.get("C");
            require(Math.abs(complex - (y.get("F") - y.get("E"))) < .02f
                            && Math.abs(regular - 1.3f * complex) < .02f,
                    "Arial Unicode MS 显式复杂文字与 RTL 同行高，普通行保留上下留白 " + y);
            var sizes = fontSizes(file);
            require(sizes.get("1") == 8f && sizes.get("3") == 8f
                            && Math.abs(y.get("2") - y.get("1") - regular) < .02f
                            && Math.abs(y.get("4") - y.get("3") - complex) < .02f,
                    "RTL 数字按 szCs 取字号。同名字族时，阿拉伯语西文数字取 ASCII 行高，希伯来语取复杂文字行高 " + y);
        }
    }

    private void scriptSizes() throws IOException {
        emptyBidiLines();
        complexLineHeight();
        String duplicate = """
                <w:p>
                  <w:r><w:rPr><w:sz w:val="24"/><w:szCs w:val="52"/><w:szCs w:val="40"/>
                    <w:cs/></w:rPr><w:t>H</w:t></w:r>
                  <w:r><w:rPr><w:sz w:val="38"/><w:sz w:val="21.0"/><w:szCs w:val="40"/></w:rPr><w:t>J</w:t></w:r>
                </w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(duplicate)))) {
            var sizes = fontSizes(file);
            require(sizes.equals(Map.of("H", 20f, "J", 10.5f)), "同层重复字号应在各自文字槽内覆盖 " + sizes);
        }
        String separate = """
                <w:p>
                  <w:r><w:t>K</w:t></w:r>
                  <w:r><w:rPr><w:cs/></w:rPr><w:t>L</w:t></w:r>
                  <w:r><w:rPr><w:cs/><w:sz w:val="28"/></w:rPr><w:t>M</w:t></w:r>
                  <w:r><w:rPr><w:cs/><w:sz w:val="28"/><w:szCs w:val="24"/></w:rPr><w:t>N</w:t></w:r>
                </w:p>
                """;
        var input = docs.input(separate, "", "", Map.of(), PAGE, STYLES.replace("w:val=\"18\"", "w:val=\"22\""));
        try (var file = docs.pdf(DocxDocument.open(input))) {
            var sizes = fontSizes(file);
            require(sizes.equals(Map.of("K", 11f, "L", 10f, "M", 10f, "N", 12f)),
                    "复杂文字没有声明字号时不能继承普通文字字号 " + sizes);
        }
        String styles = STYLES.replace("<w:sz w:val=\"18\"/>", "").replace("</w:styles>", """
                  <w:style w:type="character" w:styleId="Label">
                    <w:rPr><w:b/><w:szCs w:val="38"/></w:rPr>
                  </w:style>
                </w:styles>
                """);
        String body = """
                <w:p>
                  <w:r><w:rPr><w:rStyle w:val="Label"/></w:rPr><w:t>A</w:t></w:r>
                  <w:r><w:rPr><w:szCs w:val="38"/></w:rPr><w:t>B</w:t></w:r>
                  <w:r><w:rPr><w:rStyle w:val="Label"/><w:cs/></w:rPr><w:t>C</w:t></w:r>
                  <w:r><w:rPr><w:rStyle w:val="Label"/><w:sz w:val="28"/></w:rPr><w:t>D</w:t></w:r>
                </w:p>
                """;
        styles = styles.replace("</w:rPr></w:rPrDefault>", "<w:szCs w:val=\"32\"/></w:rPr></w:rPrDefault>");
        body = body.replace("</w:p>", "<w:r><w:rPr><w:cs/></w:rPr><w:t>E</w:t></w:r></w:p>");
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, styles));
        try (var file = docs.pdf(doc)) {
            var sizes = fontSizes(file);
            require(sizes.equals(Map.of("A", 10f, "B", 10f, "C", 19f, "D", 14f, "E", 16f)),
                    "字符样式与直接格式的复杂文字字号越界 " + sizes);
        }
    }
}

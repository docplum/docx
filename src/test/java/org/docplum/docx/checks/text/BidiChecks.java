package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.characterFonts;
import static org.docplum.docx.checks.PdfProbe.endPositions;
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

/** 双向顺序、RTL 段落与行尾反向文字。 */
public record BidiChecks(DocxFixtures docs) {
    public void run() throws IOException {
        rightToLeft();
        distributedBookmarks();
    }

    // 反向串中的书签会移动到另一个视觉下标，但可分配的字距和制表位两侧的正文都应保持不变。
    private void distributedBookmarks() throws IOException {
        String run = """
                <w:r><w:rPr><w:rFonts w:ascii="Tahoma" w:hAnsi="Tahoma" w:cs="Tahoma"/><w:rtl/></w:rPr>
                  <w:t>%s</w:t></w:r>""";
        String bookmark = "<w:bookmarkStart w:id=\"1\" w:name=\"start\"/><w:bookmarkEnd w:id=\"1\"/>";
        for (boolean rtl : List.of(false, true)) {
            for (boolean tab : List.of(false, true)) {
                String content = run.formatted("א") + "%s" + run.formatted("בגד");
                if (tab) content = "<w:r><w:t>X</w:t><w:tab/></w:r>" + content + "<w:r><w:t>Y</w:t></w:r>";
                String line = """
                        <w:p><w:pPr>%s<w:jc w:val="distribute"/><w:tabs>
                          <w:tab w:val="left" w:pos="1440"/></w:tabs></w:pPr>%s</w:p>
                        """.formatted(rtl ? "<w:bidi/>" : "", content);
                try (var bare = docs.pdf(DocxDocument.open(docs.modern(line.formatted(""))));
                     var named = docs.pdf(DocxDocument.open(docs.modern(line.formatted(bookmark))))) {
                    var x = positions(bare);
                    var marked = positions(named);
                    // 版心为 12 至 228 磅。制表位从段落起点内移 72 磅。
                    var end = endPositions(bare);
                    float inset = tab ? 72 : 0;
                    require(Math.abs((rtl ? 228 - end.get("א") : x.get("ד") - 12) - inset) < .1f
                                    && x.equals(marked) && text(bare, 1).equals(text(named, 1)),
                            "分散对齐应在视觉字簇之间拉伸，书签和制表符不分配字距 " + x + " / " + marked);
                }
            }
        }
    }

    private void rightToLeft() throws IOException {
        // Word 将包着纯左向文字的括号与内容一起排列，尾部标点仍可随 w:rtl 移到行首。
        // 纯数字没有这样的强方向。未设 w:rtl 的希伯来文正好相反。
        String grouped = """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Tahoma" w:cs="Tahoma"/>%s</w:rPr>
                <w:t xml:space="preserve">%s</w:t></w:r></w:p>
                """;
        String samples = grouped.formatted("<w:rtl/>", "(AB CD) EF!   ")
                + grouped.formatted("<w:rtl/>", "(กข คง) จฉ")
                + grouped.formatted("<w:rtl/>", "(123) XY")
                + grouped.formatted("", "(אב גד) וז");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(samples)))) {
            var x = positions(file);
            require(x.get("A") < x.get("E") && x.get("!") < x.get("A") && x.get("ก") < x.get("จ")
                    && x.get("X") < x.get("1") && x.get("ו") < x.get("א"),
                    "成对括号与相邻词的视觉顺序错误 " + x);
        }
        // 版心 270 磅。三个空格在逻辑行尾，重排后落到视觉行首，最多只能分摊两处间隙。
        // 两词标签本身还有一个间距，不能把多出来的一份余宽算到词内。
        String pair = """
                <w:p><w:pPr><w:bidi/><w:spacing w:line="380" w:lineRule="exact"/><w:jc w:val="both"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Tahoma" w:hAnsi="Tahoma" w:cs="Tahoma"/><w:sz w:val="28"/>
                  <w:szCs w:val="28"/><w:rtl/><w:lang w:bidi="ar-SA"/></w:rPr><w:t>عمل جديد</w:t></w:r>
                  <w:r><w:rPr><w:rFonts w:ascii="Tahoma" w:hAnsi="Tahoma" w:cs="Tahoma"/><w:sz w:val="28"/>
                  <w:szCs w:val="28"/><w:lang w:bidi="ar-SA"/></w:rPr>
                  <w:t xml:space="preserve">   %s</w:t></w:r></w:p>
                """.formatted("_".repeat(48));
        var pairSample = docs.input(pair, "", rel("cfg", "settings", "settings.xml"),
                Map.of("word/settings.xml", MODERN), PAGE.replace("4800", "5880"), STYLES);
        try (var file = docs.pdf(DocxDocument.open(pairSample))) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("ع") - 273.75f) < .2f && Math.abs(x.get("ج") - 175.82f) < .2f
                    && y.get("_") > y.get("ع"), "双向行的余宽只能按同一组间隙分配 " + x + y);
        }

        reverseTail();

        String splitArabic = """
                <w:p><w:pPr><w:bidi/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:cs="Arial"/><w:rtl/><w:szCs w:val="32"/>
                    <w:lang w:bidi="ar-SA"/></w:rPr><w:t>لإعطائ</w:t></w:r>
                  <w:r><w:rPr><w:rFonts w:cs="Arial"/><w:rtl/><w:szCs w:val="32"/>
                    <w:lang w:bidi="%s"/><w:color w:val="0044FF"/></w:rPr><w:t>ه#</w:t></w:r>
                </w:p>
                """;
        try (var same = docs.pdf(DocxDocument.open(docs.modern(splitArabic.formatted("ar-SA"))));
             var region = docs.pdf(DocxDocument.open(docs.modern(splitArabic.formatted("ar-EG"))))) {
            require(positions(same).equals(positions(region)) && text(region, 1).equals("لإعطائه#"),
                    "阿拉伯语地区切换不应拆开同一词的连写 " + positions(region));
        }

        // 伸展符属于已有的连写词，不能让它自身的语言标签或颜色拆开同一词。
        String extended = splitArabic.replace("لإعطائ", "ب").replace("ه#", "ـب");
        String broken = extended.replaceFirst("ب</w:t>", "ب\u200c</w:t>").replace("ـب", "ـ\u200cب");
        try (var joined = docs.pdf(DocxDocument.open(docs.modern(extended.formatted("ar-EG"))));
             var separate = docs.pdf(DocxDocument.open(docs.modern(broken.formatted("ar-EG"))))) {
            require(text(joined, 1).equals("بـب")
                            && positions(joined).get("ـ") > positions(separate).get("ـ\u200c") + 4,
                    "伸展符两侧应连写，显式 ZWNJ 仍需断开 " + positions(joined) + positions(separate));
        }

        String stretchedArabic = """
                <w:p><w:pPr><w:bidi/><w:ind w:right="2520"/><w:jc w:val="%s"/>
                  <w:spacing w:line="460" w:lineRule="exact"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:cs="Arial"/><w:rtl/><w:szCs w:val="32"/>
                    <w:lang w:bidi="ar-SA"/></w:rPr><w:t>غنم رس%sالة عتب كككككككككك</w:t></w:r>
                </w:p>
                """;
        for (String control : List.of("", "\u200c")) {
            try (var plain = docs.pdf(DocxDocument.open(docs.modern(stretchedArabic.formatted("start", control))));
                 var low = docs.pdf(DocxDocument.open(docs.modern(stretchedArabic.formatted("lowKashida", control))))) {
                var natural = positions(plain);
                var actual = positions(low);
                float firstGap = natural.get("ر") - actual.get("ر");
                require(natural.get("ب") - actual.get("ب") > 4 && (Math.abs(firstGap) < .1f) == control.isEmpty()
                                && text(low, 1).equals("غنمرس" + control + "الةعتبكككككككككك"),
                        "低延展优先使用连写笔画，保留断连控制符且不能添加正文 " + actual);
            }
        }

        // 216 磅净宽。Word 对双向段落中的等宽西文也预留延展量，纯词间空格不改变此规则。
        String kashida = """
                <w:p><w:pPr><w:bidi/><w:jc w:val="%s"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Courier New" w:hAnsi="Courier New" w:cs="Courier New"/>
                    <w:sz w:val="20"/><w:szCs w:val="20"/><w:rtl/></w:rPr>
                    <w:t>AAAAAAAAAAAAAAAAAAAAAAAA BBBB CCC D</w:t></w:r></w:p>
                """;
        for (String align : List.of("lowKashida", "mediumKashida", "highKashida")) {
            try (var file = docs.pdf(DocxDocument.open(docs.input(kashida.formatted(align), "", "", Map.of())))) {
                var y = positions(file, true);
                require((y.get("B") > y.get("A") + 1) == align.equals("highKashida")
                                && (y.get("C") > y.get("A") + 1) == !align.equals("lowKashida")
                                && y.get("D").equals(y.get("C")), "双向段落的延展断点错误 " + align + y);
            }
        }

        // 书写方向不决定是否延展。西文低延展在实际折行时补齐余宽，末行仍用自然字距。
        String latin = kashida.replace("<w:bidi/>", "").replace("<w:rtl/>", "");
        var justified = DocxDocument.open(docs.modern(latin.formatted("lowKashida")
                .replace("BBBB CCC D", "BBBX CCCCCCCCD").replace("<w:t>A", "<w:t>Y")));
        try (var file = docs.pdf(justified)) {
            var x = positions(file);
            var y = positions(file, true);
            require(y.get("X").equals(y.get("Y")) && y.get("C") > y.get("X")
                            && Math.abs(x.get("X") - x.get("Y") - 210) < .1f
                            && Math.abs(x.get("D") - x.get("C") - 6) < .1f,
                    "西文低延展须按词间空格补齐已折行的正文 " + x + " " + y);
        }

        // 同为 232pt 的版心余宽，低延展在段尾侧已有缩进时不挤入临界末词。
        for (int right : new int[]{0, 1}) {
            String body = """
                    <w:p><w:pPr><w:bidi/><w:jc w:val="lowKashida"/><w:ind w:right="%d" w:left="%d"/>
                    <w:spacing w:line="420" w:lineRule="exact"/></w:pPr>
                    <w:r><w:rPr><w:rFonts w:ascii="Courier New" w:hAnsi="Courier New" w:cs="Courier New"/>
                    <w:sz w:val="20"/><w:szCs w:val="20"/><w:rtl/><w:lang w:bidi="ar-IQ"/></w:rPr>
                    <w:t>AAA BBB CCC DDD EEE FFF GGG HHH III JJJ KKK</w:t></w:r></w:p>
                    """.formatted(right, 4387 - right);
            var sample = docs.input(body, "", rel("settings", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE.replace("4800", "9507"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require(y.get("K") > y.get("A") && y.get("I").equals(y.get("A"))
                        && y.get("J").equals(y.get("A")) == (right == 0),
                        "低延展应按尾侧缩进判断是否压缩空格以容纳末词 " + right + y);
            }
        }

        // 剩 10 磅时 Arial 25 磅的 W 宽 23.6 磅。Word 在各对齐方式下均从右端 125 磅向左伸出。
        for (String align : List.of("left", "right", "start", "end", "center")) {
            String single = """
                    <w:p><w:pPr><w:bidi/><w:ind w:left="2060" w:right="2060"/><w:jc w:val="%s"/>
                      <w:spacing w:line="660" w:lineRule="exact"/></w:pPr>
                      <w:r><w:rPr><w:rFonts w:ascii="Arial" w:cs="Arial"/><w:sz w:val="50"/><w:szCs w:val="50"/>
                        <w:rtl/></w:rPr><w:t>W</w:t></w:r></w:p>
                    """.formatted(align);
            try (var file = docs.pdf(DocxDocument.open(docs.input(single, "", "", Map.of())))) {
                var x = positions(file);
                require(Math.abs(x.get("W") - 101.4f) < .1f, "超宽单字的双向起点错误 " + align + x);
            }
        }

        // 西文数字的字形顺序不变。RTL 行内的字体槽取决于继承或覆写后的双向语言。
        String digit = """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Courier New" w:cs="Arial"/>%s</w:rPr>
                  <w:t>%s</w:t></w:r></w:p>
                """;
        String digits = digit.formatted("<w:rtl/>", "1")
                + digit.formatted("<w:rtl/><w:lang w:bidi=\"ar-SA\"/>", "2") + digit.formatted("", "3");
        String defaults = STYLES.replace("<w:sz ", "<w:lang w:bidi=\"he-IL\"/><w:sz ");
        try (var file = docs.pdf(DocxDocument.open(docs.input(digits, "", "", Map.of(), PAGE, defaults)))) {
            var faces = characterFonts(file);
            require(faces.getOrDefault("1", "").contains("Arial")
                            && faces.getOrDefault("2", "").contains("CourierNew")
                            && faces.getOrDefault("3", "").contains("CourierNew"),
                    "希伯来文、阿拉伯文和普通数字的字体槽错误 " + faces);
        }
        String r = """
                <w:r><w:rPr><w:rFonts w:ascii="Times New Roman" w:cs="Times New Roman"/>
                  <w:sz w:val="18"/><w:szCs w:val="24"/><w:rtl/>%s
                </w:rPr><w:t xml:space="preserve">%s</w:t></w:r>
                """;
        String p = """
                <w:p><w:pPr><w:bidi/><w:spacing w:line="320" w:lineRule="exact"/><w:ind w:start="200" w:firstLine="120"/><w:jc w:val="start"/></w:pPr>%s</w:p>
                """;
        String tabbed = """
                <w:p><w:pPr><w:bidi/><w:tabs><w:tab w:val="left" w:pos="1440"/></w:tabs></w:pPr>
                  <w:r>%s<w:tab/></w:r><w:r><w:t>XyX</w:t></w:r></w:p>
                """;
        float[] at = new float[2];
        for (int i = 0; i < at.length; i++) {
            var row = tabbed.formatted(i == 0 ? "" : "<w:rPr><w:rtl/></w:rPr>");
            try (var file = docs.pdf(DocxDocument.open(docs.input(row, "", "", Map.of())))) {
                at[i] = positions(file).get("y");
            }
        }
        require(Math.abs(at[0] - at[1]) < .01f && at[0] < 150, "双向段落的制表位不能随相邻文字的方向移动");

        String list = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="1">
                  <w:lvl w:ilvl="0"><w:start w:val="%d"/><w:numFmt w:val="%s"/><w:lvlText w:val="%%1-"/>
                    <w:rPr><w:rFonts w:ascii="Times New Roman" w:cs="Times New Roman"/></w:rPr>
                  </w:lvl></w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num>
                </w:numbering>
                """;
        String entry = """
                <w:p><w:pPr><w:bidi/><w:numPr><w:numId w:val="1"/></w:numPr></w:pPr>
                  <w:r><w:t>X</w:t></w:r></w:p>
                """;
        record Label(String format, int start, String logical, String visual) {}
        for (var label : List.of(new Label("decimal", 12, "12", "12"), new Label("hebrew1", 15, "טו", "וט"),
                new Label("hebrew2", 23, "תא", "את"), new Label("arabicAlpha", 3, "ت", "ت"),
                new Label("arabicAbjad", 3, "ج", "ج"))) {
            String spec = list.formatted(W, label.start(), label.format());
            var numbered = DocxDocument.open(docs.input(entry, "", rel("n", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", spec.getBytes(UTF_8))));
            try (var file = docs.pdf(numbered)) {
                var x = positions(file);
                float previous = -1;
                for (String letter : ("X-" + label.visual()).split("")) {
                    require(x.getOrDefault(letter, -1f) > previous, "RTL 编号标点、数位或制表位置错误 " + label + x);
                    previous = x.get(letter);
                }
            }
        }

        // 段落标记未写 rtl 时，纯希伯来编号继承 cs。显式关闭或混排西文字母时保留原字体槽。
        for (String variant : List.of("plain", "mixed", "disabled")) {
            String spec = list.formatted(W, 1, "hebrew1").replace(" w:cs=\"Times New Roman\"", "");
            if (variant.equals("mixed")) spec = spec.replace("%1-", "A%1-");
            String props = "<w:rPr><w:rFonts w:cs=\"Arial\"/>"
                    + (variant.equals("disabled") ? "<w:rtl w:val=\"0\"/>" : "") + "</w:rPr>";
            var source = docs.input(entry.replace("</w:pPr>", props + "</w:pPr>"), "", rel("n", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", spec.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var faces = new HashMap<String, String>();
                new PDFTextStripper() {
                    @Override protected void processTextPosition(org.apache.pdfbox.text.TextPosition t) {
                        faces.put(t.getUnicode(), t.getFont().getName());
                    }
                }.getText(file);
                String expected = variant.equals("plain") ? "Arial" : "TimesNewRoman";
                require(faces.getOrDefault("א", "").contains(expected) && faces.getOrDefault("-", "").contains(expected),
                        "希伯来编号和标点的字体槽错误 " + variant + faces);
            }
        }

        // 自动十进制编号由段落方向、编号级和有效 bidi 语言共同决定。控制开关和含字母的标记保留原槽。
        record Decimal(String lang, String format, String prefix, String flags, boolean bidi,
                       boolean csDigit, boolean csPunctuation) {}
        for (var test : List.of(new Decimal("he-IL", "decimal", "", "", true, true, true),
                new Decimal("ar-SA", "decimal", "", "", true, false, true),
                new Decimal("he-IL", "decimalZero", "", "", true, true, true),
                new Decimal("he-IL", "decimal", "A", "", true, false, false),
                new Decimal("he-IL", "decimal", "", "<w:rtl w:val=\"0\"/>", true, false, false),
                new Decimal("he-IL", "decimal", "", "<w:cs w:val=\"0\"/>", true, false, false),
                new Decimal("he-IL", "decimal", "", "", false, false, false))) {
            String spec = list.formatted(W, 3, test.format()).replace("%1-", test.prefix() + "%1-")
                    .replace("w:cs=\"Times New Roman\"", "w:cs=\"Arial\"")
                    .replace("</w:rPr>", "<w:sz w:val=\"16\"/><w:szCs w:val=\"24\"/><w:bCs/>"
                            + "<w:lang w:bidi=\"" + test.lang() + "\"/>" + test.flags() + "</w:rPr>");
            String body = test.bidi() ? entry : entry.replace("<w:bidi/>", "");
            var source = docs.input(body, "", rel("n", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", spec.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var names = characterFonts(file);
                require(names.getOrDefault("3", "").contains(test.csDigit() ? "Arial" : "TimesNewRoman")
                                && names.getOrDefault("-", "").contains(test.csPunctuation() ? "Arial" : "TimesNewRoman")
                                && names.get("3").contains("Bold") == test.csPunctuation()
                                && fontSizes(file).getOrDefault("3", 0f) == (test.csPunctuation() ? 12 : 8),
                        "双向自动编号的数字、标点、字号或粗体错误 " + test + names);
            }
        }

        String numberedText = r.formatted("", "رقم 1") + r.formatted("<w:color w:val=\"002244\"/>", "2 و ٣٤");
        try (var file = docs.pdf(DocxDocument.open(docs.input(p.formatted(numberedText), "", "", Map.of())))) {
            var x = positions(file);
            require(x.get("٣") < x.get("٤") && x.get("٤") < x.get("1") && x.get("1") < x.get("2")
                    && text(file, 1).equals("رقم12و٣٤"), "跨样式数字和阿拉伯文数字的字位或读回顺序错误 " + x);
        }

        if (docs.hasFont("Calibri.ttf")) {
            String arabic = """
                    <w:p><w:pPr><w:bidi/></w:pPr><w:r><w:rPr><w:rFonts w:cs="Calibri"/>
                    %s<w:szCs w:val="20"/><w:rtl/></w:rPr>
                    <w:t>الكلية المركز الوضع الذي ترى الكلية أو العمادة أو المركز#</w:t></w:r></w:p>
                    """;
            var settings = List.of("", "<w:kern w:val=\"0\"/>", "<w:kern w:val=\"2\"/>", "<w:kern w:val=\"30\"/>");
            float[] left = new float[settings.size()];
            for (int i = 0; i < left.length; i++) {
                try (var file = docs.pdf(DocxDocument.open(docs.modern(arabic.formatted(settings.get(i)))))) {
                    left[i] = positions(file).get("#");
                }
            }
            require(left[0] > left[1] + 1 && Math.abs(left[0] - left[2]) < .01f && Math.abs(left[1] - left[3]) < .01f,
                    "阿拉伯字形应只定位一次，并保留明示关闭和字号门槛 " + Arrays.toString(left));
        }

        String nested = """
                <w:p><w:r><w:t>A</w:t></w:r><w:dir w:val="rtl"><w:r><w:t>BC.</w:t></w:r></w:dir>
                  <w:r><w:t>D</w:t></w:r><w:bdo w:val="rtl"><w:r><w:t>EF</w:t></w:r>
                  <w:bdo w:val="ltr"><w:r><w:t>GH</w:t></w:r></w:bdo>
                  <w:r><w:rPr><w:vanish/></w:rPr><w:t>hide</w:t></w:r>
                  <w:r><w:t>JK</w:t></w:r></w:bdo><w:r><w:t>Z</w:t></w:r></w:p>
                """;
        var directed = DocxDocument.open(docs.modern(nested));
        try (var file = docs.pdf(directed)) {
            var x = positions(file);
            float previous = -1;
            for (String letter : "A.BCDKJGHFEZ".split("")) {
                require(x.getOrDefault(letter, -1f) > previous, "显式方向、嵌套或相邻文字次序错误 " + x);
                previous = x.get(letter);
            }
            require(!x.containsKey("h"), "方向片段仍应尊重隐藏属性");
        }

        // Word 会保留方向片段旁无属性包装中的纯文本。不得把扩展数据、删除内容或隐藏文字一起展开。
        var wrapped = DocxDocument.open(docs.modern("""
                <w:p><w:carry><w:r><w:t>First</w:t></w:r>
                  <w:r><w:rPr><w:vanish/></w:rPr><w:t>Hidden</w:t></w:r>
                  <w:r><w:rPr><w:b/></w:rPr><w:t>Next</w:t></w:r></w:carry>
                  <w:bdo w:val="ltr"><w:r><w:t>Last</w:t></w:r></w:bdo>
                  <x:carry xmlns:x="urn:other"><w:r><w:t>Foreign</w:t></w:r></x:carry>
                  <w:del><w:r><w:t>Deleted</w:t></w:r></w:del>
                  <w:part><w:r><w:instrText>Instruction</w:instrText><w:t>Cache</w:t></w:r></w:part>
                </w:p>
                """));
        try (var file = docs.pdf(wrapped)) {
            var output = text(file, 1);
            require(output.contains("First") && output.contains("Next") && output.contains("Last")
                    && !output.contains("Hidden") && !output.contains("Foreign") && !output.contains("Deleted")
                    && !output.contains("Cache"), "不能丢失正文，或把非正文内容当作未知容器中的文字");
        }

        String whole = r.formatted("", "سلام عليكم");
        String split = r.formatted("", "س") + r.formatted("<w:color w:val=\"000000\"/>", "لا")
                + r.formatted("", "م عليكم");
        String mixed = r.formatted("", "الطريق 123.45 إلى (")
                + "<w:r><w:t>ABC</w:t></w:r>" + r.formatted("", ") المدينة");
        String last = r.formatted("<w:bCs/>", "مَرْحَبًا") + r.formatted("", " اللَّهُ");
        String colored = r.formatted("", "س") + "<w:hyperlink r:id=\"colorLink\">"
                + r.formatted("<w:color w:val=\"FF0000\"/><w:u w:val=\"single\"/>", "لا")
                + "</w:hyperlink>" + r.formatted("", "م");
        var doc = DocxDocument.open(docs.input(p.formatted(whole) + p.formatted(split) + p.formatted(mixed)
                + p.formatted(last) + p.formatted(r.formatted("", "שלום עולם")) + p.formatted(colored), "",
                rel("colorLink", "hyperlink", "https://example.org").replace("/>", " TargetMode=\"External\"/>"), Map.of()));
        try (var file = docs.pdf(doc)) {
            String expected = "سلامعليكمسلامعليكمالطريق123.45إلى(ABC)المدينةمَرْحَبًااللَّهُשלוםעולםسلام";
            require(text(file, 1).equals(expected), "双向文字、附标或数值读回顺序异常 " + text(file, 1));
            var page = new PDFRenderer(file).renderImage(0, 3);
            int right = 0;
            for (int y = 36; y < 84; y++) for (int x = 0; x < page.getWidth(); x++) {
                int pixel = page.getRGB(x, y);
                require(pixel == page.getRGB(x, y + 48), "跨 run 的字形在边界上断开");
                if ((pixel & 255) < 128) right = Math.max(right, x);
            }
            require(right > 618 && right <= 638, "双向段落没有从右侧计算缩进 " + right);
            var links = file.getPage(0).getAnnotations();
            require(links.size() == 1, "词中超链接丢失或被拆分");
            var rect = Lists.first(links).getRectangle();
            require(rect.getWidth() > 3 && rect.getWidth() < 13 && rect.getUpperRightX() < 211,
                    "词中超链接范围异常 " + rect);
            int red = 0, underline = 0;
            for (int y = 276; y < 324; y++) for (int x = 480; x < 640; x++) {
                var color = new java.awt.Color(page.getRGB(x, y));
                if (color.getRed() - color.getGreen() < 90) continue;
                if (y < 315) red++;
                else if (y >= 317) underline++;
            }
            require(red > 8 && underline > 8, "连写后未保留局部颜色和下划线");
        }
    }

    private void reverseTail() throws IOException {
        String rtlRun = """
                <w:r><w:rPr><w:rFonts w:cs="Arial" w:hint="cs"/><w:rtl/></w:rPr>
                  <w:t xml:space="preserve">%s</w:t></w:r>""";
        String ordinary = "<w:r><w:t xml:space=\"preserve\">%s</w:t></w:r>";
        String mixed = "<w:p>" + ordinary.formatted("C") + rtlRun + "</w:p>";
        try (var bare = docs.pdf(DocxDocument.open(docs.input(mixed.formatted("خ"), "", "", Map.of(), PAGE, STYLES)));
             var padded = docs.pdf(DocxDocument.open(docs.input(mixed.formatted("خ   "), "", "", Map.of(), PAGE, STYLES)))) {
            var a = positions(bare);
            var b = positions(padded);
            require(Math.abs(a.get("C") - b.get("C")) < .01 && b.get("خ") > a.get("خ") + 3,
                    "反向尾空格只移动反向串 " + a + b);
        }
        // 顺向空格后接反向空格时保留两者。反向空格后的普通尾空格仍可裁去。
        for (var align : List.of("right", "center")) {
            String row = "<w:p><w:pPr><w:jc w:val=\"" + align + "\"/></w:pPr>%s</w:p>";
            String reverse = rtlRun.formatted("   ");
            var starts = new java.util.ArrayList<Float>();
            for (var suffix : List.of("", reverse, reverse + ordinary.formatted("   "))) {
                String body = row.formatted(ordinary.formatted("A ") + suffix);
                try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                    starts.add(positions(file).get("A"));
                }
            }
            require(starts.get(0) - starts.get(1) > 2 && Math.abs(starts.get(1) - starts.get(2)) < .02,
                    "混向空格的段末对齐有误 " + align + " " + starts);
        }
        // 该断点取决于 Calibri 的拉丁字宽。缺字体时只验证上面的相对位移。
        if (!docs.hasFont("Calibri.ttf")) return;
        String heading = "<w:p>" + ordinary.formatted("Chercheurs impliqués dans le projet" + " ".repeat(50))
                + rtlRun.formatted("أعضاء المشروع و المؤسسة المستخدمة");
        String widths = LATIN_STYLES.replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/>");
        // 现代布局下，反向尾格随末词一起断行。保留短尾，两种断点都不多占空行。
        for (int spaces : new int[] {10, 11, 120}) {
            String data = heading + rtlRun.formatted(" ".repeat(spaces)) + "</w:p>" + para("Z");
            var source = docs.input(data, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE.replace("4800", "9552"), widths);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(y.get("خ") - y.get("C") - (spaces == 10 ? 0 : 12)) < .1
                                && Math.abs(y.get("Z") - y.get("خ") - 12) < .1 && x.get("خ") < 465.6,
                        "反向尾格与末词应共同参加断行 " + spaces + " " + x + y);
            }
        }
        // 只有一个词时，保留行宽允许的空格。显式换行不能被吞掉，也不能多生成一行。
        String longTail = rtlRun.formatted("خ" + " ".repeat(125));
        for (var separator : List.of("</w:p><w:p>", "<w:r><w:br/></w:r>")) {
            String data = "<w:p>" + longTail + separator + ordinary.formatted("Z") + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(data)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(x.get("خ") > 200 && x.get("خ") < 228 && Math.abs(y.get("Z") - y.get("خ") - 12) < .1,
                        "反向长尾应在行内定位并保留下行 " + x + y);
            }
        }
        // 非东亚单元格的按字换行不把尾格单独送往下行，仍须限制视觉起点。
        String cell = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr><w:tblGrid><w:gridCol w:w="3840"/></w:tblGrid>
                  <w:tr><w:tc><w:p><w:pPr><w:wordWrap w:val="0"/><w:jc w:val="right"/></w:pPr>%s</w:p></w:tc></w:tr>
                </w:tbl>""".formatted(longTail);
        try (var file = docs.pdf(DocxDocument.open(docs.modern(cell)))) {
            var x = positions(file);
            require(x.get("خ") > 180 && x.get("خ") < 204, "反向尾格不能把文字推离单元格 " + x);
        }
        // 两端对齐的反向尾格参与定稿压缩。两个词间空格和第一个尾格可压缩，
        // 最后一个空格后没有相邻字。11 磅时压缩后的行宽为 552.39 缇。
        String stop = "<w:bookmarkStart w:id=\"1\" w:name=\"end\"/><w:bookmarkEnd w:id=\"1\"/>";
        record Limit(int width, int spaces, String extra, boolean fits) {}
        for (var t : List.of(new Limit(552, 2, "", false), new Limit(553, 2, "", true),
                new Limit(554, 2, stop, true), new Limit(553, 3, "", false),
                new Limit(553, 2, ordinary.formatted(" ".repeat(12)), true),
                new Limit(720, 120, "", false))) {
            var paragraph = "<w:p><w:pPr><w:jc w:val=\"both\"/><w:ind w:right=\"" + (4320 - t.width())
                    + "\"/></w:pPr>" + ordinary.formatted("A B ") + rtlRun.formatted("خ" + " ".repeat(t.spaces()));
            for (var separator : List.of("</w:p><w:p>", "<w:r><w:br/></w:r>")) {
                var body = paragraph + t.extra() + separator + ordinary.formatted("Z") + "</w:p>";
                var data = docs.input(body, "", rel("conf", "settings", "settings.xml"),
                        Map.of("word/settings.xml", MODERN), PAGE, widths);
                try (var file = docs.pdf(DocxDocument.open(data))) {
                    var y = positions(file, true);
                    float x = positions(file).get("خ");
                    require(Math.abs(y.get("خ") - y.get("A") - (t.fits() ? 0 : 12)) < .1
                                    && Math.abs(y.get("Z") - y.get("خ") - 12) < .1 && x < 12 + t.width() / 20f,
                            "反向尾格压缩须保留末词和换行 " + t + separator + y + " x=" + x);
                    if (t.fits()) {
                        // 压缩后整行恰好占满。视觉重排不能把末尾空格再计作一个可压缩间隔。
                        float end = endPositions(file).get("خ");
                        require(Math.abs(end - (12 + t.width() / 20f)) < .05f,
                                "字形的最终右边界须与断行使用的净宽相符 " + t + separator + " end=" + end);
                    }
                }
            }
        }
        // 旧版段末反向串可留十个空格，第十一个落在续行。转回段落方向的普通空格仍可裁去。
        String changeBack = ordinary.formatted(" ") + rtlRun.formatted(" ");
        record Tail(int spaces, String suffix, boolean extraLine) {}
        for (Tail test : List.of(new Tail(10, "", false), new Tail(11, "", true),
                new Tail(9, changeBack, false), new Tail(10, changeBack, true),
                new Tail(0, ordinary.formatted(" ".repeat(20)), false))) {
            String data = heading + rtlRun.formatted(" ".repeat(test.spaces())) + test.suffix() + "</w:p>" + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(data, "", "", Map.of(), PAGE.replace("4800", "9552"), widths)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("Z") - y.get("C") - (test.extraLine() ? 24 : 12)) < .1,
                        "反向串应只把容纳不下的尾空格留给续行 " + test + " " + y);
                if (test.suffix().isEmpty()) {
                    float start = positions(file).get("خ");
                    require(Math.abs(start - 339.6f) < .5, "反向串的尾空格应留在视觉起点 " + start);
                }
            }
        }
    }
}

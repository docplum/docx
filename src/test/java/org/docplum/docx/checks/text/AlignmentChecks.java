package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.characterFonts;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;

/** 泰文、两端对齐及分散对齐。 */
public record AlignmentChecks(DocxFixtures docs) {
    public void run() throws IOException {
        thaiDistribution();
        justifiedWords();
        distributedWords();
    }

    // 取自 15 磅泰文表单的临界行。Word 在 320 磅宽时只允许常规两端对齐压缩空格。
    private void thaiDistribution() throws IOException {
        if (!docs.hasFont("thsarabun.ttf")) return;
        // 居中组碰到右边距时整体左移，制表后累加各字形应与先量整组得到相同的终点。
        String signed = """
                <w:p><w:pPr><w:tabs><w:tab w:val="center" w:pos="8100"/></w:tabs></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="TH SarabunPSK" w:hAnsi="TH SarabunPSK" w:cs="TH SarabunPSK"/>
                <w:sz w:val="28"/><w:szCs w:val="28"/><w:cs/><w:lang w:bidi="th-TH"/></w:rPr>
                <w:tab/><w:t>ลงชื่อ%s (นักศึกษา)</w:t></w:r></w:p>
                """.formatted(".".repeat(78));
        for (int twips : List.of(10465, 10466, 10467)) {
            var source = docs.input(para("X") + signed + para("Y"), "", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE.replace("4800", Integer.toString(twips + 480)), STYLES);
            try (var doc = docs.pdf(DocxDocument.open(source))) {
                var y = positions(doc, true);
                require(Math.abs(y.get("Y") - y.get("X") - 24) < .1f, "贴边签名组应留在同一行 " + twips + y);
            }
        }
        // 同样 7 个字簇。负字距不扣在零进宽的泰文尾附标上，正字距仍加一份。
        String tracked = """
                <w:p><w:r><w:rPr><w:rFonts w:cs="TH SarabunPSK"/><w:szCs w:val="32"/>
                <w:cs/><w:lang w:bidi="th-TH"/><w:spacing w:val="%d"/></w:rPr><w:t>%s</w:t></w:r>
                <w:r><w:t>%s</w:t></w:r></w:p>""";
        String rows = tracked.formatted(0, "ก".repeat(7), "A")
                + tracked.formatted(-6, "ก".repeat(7), "B") + tracked.formatted(-6, "กุ".repeat(7), "C")
                + tracked.formatted(-6, "กุ้".repeat(7), "D") + tracked.formatted(6, "กุ้".repeat(7), "E");
        try (var file = docs.pdf(DocxDocument.open(docs.input(rows, "", "", Map.of())))) {
            var x = positions(file);
            float base = x.get("A");
            require(Math.abs(x.get("B") - base + 2.1f) < .1f && Math.abs(x.get("C") - base) < .1f
                    && Math.abs(x.get("D") - base) < .1f && Math.abs(x.get("E") - base - 2.1f) < .1f,
                    "泰文字簇尾附标处理正负字距错误 " + x);
        }

        String paragraph = """
                <w:p><w:pPr><w:ind w:left="1026" w:hanging="280"/><w:jc w:val="%s"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="TH SarabunPSK" w:hAnsi="TH SarabunPSK" w:cs="TH SarabunPSK"/>
                <w:sz w:val="30"/><w:szCs w:val="30"/><w:cs/></w:rPr>
                <w:t xml:space="preserve">      ค่าใช้สอย    ...ค่าอาหารว่างและเครื่องดื่ม จำนวน 70 ชุด  x 25 บาท</w:t></w:r></w:p>
                """;
        for (String align : List.of("thaiDistribute", "both", "left")) {
            var source = docs.input(paragraph.formatted(align), "", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE.replace("4800", "6880"), STYLES);
            try (var doc = docs.pdf(DocxDocument.open(source))) {
                var y = positions(doc, true);
                require((y.get("ท") - y.get("5") > 5) == !align.equals("both"), "泰文行尾 " + align + " " + y);
            }
        }
        // 把相同净宽放在左右两种缩进中。普通空格可收紧的上限还取决于断在空格前的拉伸代价。
        String line = """
                <w:p><w:pPr><w:ind w:left="%d" w:right="%d"/><w:jc w:val="thaiDistribute"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="TH SarabunPSK" w:hAnsi="TH SarabunPSK" w:cs="TH SarabunPSK"/>
                  <w:sz w:val="30"/><w:szCs w:val="30"/><w:cs/><w:lang w:val="en-US" w:bidi="th-TH"/></w:rPr>
                  <w:t>%s</w:t></w:r></w:p>
                """;
        for (int width : List.of(1137, 1138)) {
            for (int right : List.of(0, 1)) {
                var words = line.formatted(4320 - width - right, right, "word A B C x");
                try (var file = docs.pdf(DocxDocument.open(docs.modern(words)))) {
                    var y = positions(file, true);
                    require((Math.abs(y.get("w") - y.get("x")) < .1) == (width == 1138 && right == 0),
                            "泰语分散对齐的断行临界宽度 " + width + "/" + right + " " + y);
                }
            }
        }
        // 附标参与两种断法的代价比较，但绘制不可将字簇拆开。
        try (var file = docs.pdf(DocxDocument.open(docs.modern(line.formatted(4320 - 1629, 0, "เพื่อน ใหม่ ความ เงิน"))))) {
            var y = positions(file, true);
            require(y.entrySet().stream().anyMatch(e -> e.getKey().startsWith("ง") && e.getValue() - y.get("ค") > 5),
                    "泰语附标与行末词 " + y);
        }
    }

    private void justifiedWords() throws IOException {
        // 西文省略号参与禁排判定，也要与后面的右括号组词，不能分摊两端对齐的余宽。
        String dots = """
                <w:p><w:pPr><w:jc w:val="both"/><w:rPr><w:lang w:val="fr-BE" w:eastAsia="en-US"/></w:rPr></w:pPr>
                  <w:r><w:rPr><w:lang w:val="fr-BE" w:eastAsia="en-US"/></w:rPr>
                    <w:t>A B…) C</w:t><w:br/><w:t>D E</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(dots, "", "", Map.of())))) {
            var x = positions(file);
            require(x.get(")") - x.get("…") < 14 && x.get("B") - x.get("A") > 50,
                    "西文省略号与右括号间不应拉开 " + x);
        }
        String words = "Wxx xx xx xxZ";
        float natural, last, indented, space, lastWidth;
        String prefix = "<w:r><w:t xml:space=\"preserve\">       </w:t></w:r>";
        String mark = "<w:p>" + prefix + "<w:r><w:t>D</w:t></w:r></w:p>";
        // 先测量当前可用字体，行宽再收窄半磅，避免对系统字体或替代字体的字宽作假设。
        try (var file = docs.pdf(DocxDocument.open(docs.input(para(words + "Q") + mark, "", "", Map.of())))) {
            var x = positions(file);
            natural = x.get("Q") - x.get("W");
            last = x.get("Z");
            lastWidth = x.get("Q") - last;
            indented = x.get("D");
            space = (indented - x.get("W")) / 7;
        }
        String paragraph = "<w:p><w:pPr><w:ind w:right=\"" + Math.round(20 * (216.5f - natural))
                + "\"/><w:jc w:val=\"both\"/></w:pPr><w:r><w:t>" + words + "</w:t></w:r></w:p>";
        for (boolean modern : new boolean[]{false, true}) {
            String compat = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:compatSetting w:name=\"compatibilityMode\""
                    + " w:val=\"" + (modern ? 15 : 14) + "\"/></w:compat></w:settings>";
            var doc = DocxDocument.open(docs.input(paragraph, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", compat.getBytes(UTF_8))));
            try (var file = docs.pdf(doc)) {
                var y = positions(file, true);
                require(text(file, 1).equals(words.replace(" ", ""))
                        && (Math.abs(y.get("W") - y.get("Z")) < .1) == modern, "西文两端对齐的换行时机错误");
                if (modern) require(Math.abs(positions(file).get("Z") - last + .5) < .08, "收紧空格后仍然越界");
            }
            // 明示按字符断行后，新版仍可收紧词间空格。挤入末字的上限约为该字宽度的三分之一。
            float limit = Math.min(lastWidth / 3, 3 * space / 4);
            for (float excess : new float[]{.8f, 1.2f}) {
                int right = Math.round(20 * (216 - natural + limit * excess));
                String body = "<w:p><w:pPr><w:wordWrap w:val=\"0\"/><w:ind w:right=\"" + right
                        + "\"/><w:jc w:val=\"both\"/></w:pPr><w:r><w:t>" + words + "</w:t></w:r></w:p>";
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", compat.getBytes(UTF_8)))))) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("W") - y.get("x")) < .1
                                    && (Math.abs(y.get("W") - y.get("Z")) < .1) == (modern && excess < 1),
                            "西文按字符断行时未按实际空格余量选择断点 " + y);
                }
            }
            int edge = Math.round(20 * (216 - natural + lastWidth - .8f * space));
            String trailing = "<w:p><w:pPr><w:wordWrap w:val=\"off\"/><w:ind w:right=\"" + edge
                    + "\"/><w:jc w:val=\"both\"/></w:pPr><w:r><w:t>" + words.replace("Z", " Z") + "</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(trailing, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", compat.getBytes(UTF_8)))))) {
                var x = positions(file);
                require(Math.abs(x.get("Z") - x.get("W") - (modern ? 0 : space)) < .08,
                        "西文按字符断行时没有保留临界空格的正确位置 " + x);
            }
            // 现代模式下，三个词间空格可以让出半个空格，但不能向七个行首空格借宽。
            for (float excess : new float[]{.5f, 1.25f}) {
                int right = Math.round(20 * (216 - natural - (7 - excess) * space));
                String body = "<w:p><w:pPr><w:ind w:right=\"" + right + "\"/><w:jc w:val=\"both\"/></w:pPr>"
                        + prefix + "<w:r><w:t>" + words + "</w:t></w:r></w:p>";
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", compat.getBytes(UTF_8)))))) {
                    var y = positions(file, true);
                    require(Math.abs(positions(file).get("W") - indented) < .08
                                    && (Math.abs(y.get("W") - y.get("Z")) < .1) == (modern && excess == .5f),
                            "两端对齐改变了行首缩进或换行，现代模式 " + modern + "，超出空格数 " + excess);
                }
            }
        }
    }

    private void thaiAlignment() throws IOException {
        String browallia = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Browallia New" w:hAnsi="Browallia New"/>
                    <w:sz w:val="30"/></w:rPr><w:t>X</w:t><w:br/><w:t>Y</w:t><w:br/><w:t>Z</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(browallia, "", "", Map.of())))) {
            if (characterFonts(file).getOrDefault("X", "").contains("BrowalliaNew")) {
                var y = positions(file, true);
                require(Math.abs(y.get("Z") - y.get("X") - 33.88f) < .25, "Browallia New 使用 OS/2 排印行框");
            }
        }

        String body = """
                <w:p><w:pPr><w:jc w:val="thaiDistribute"/></w:pPr>
                  <w:r><w:t>AB CD</w:t><w:br/><w:t>EF GH</w:t></w:r></w:p>
                """;
        for (boolean forced : new boolean[]{false, true}) {
            String run = forced ? "<w:rPr><w:cs/><w:szCs w:val=\"18\"/><w:rFonts w:cs=\"Calibri\"/></w:rPr>" : "";
            String content = body.replace("<w:r>", "<w:r>" + run);
            for (boolean off : new boolean[]{false, true}) {
                String settings = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:doNotExpandShiftReturn w:val=\""
                        + (off ? 1 : 0) + "\"/></w:compat></w:settings>";
                try (var file = docs.pdf(DocxDocument.open(docs.input(content, "", rel("thai", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8)))))) {
                    var x = positions(file);
                    require(x.get("H") < 100 && (off ? x.get("D") < 100 : x.get("D") > 210)
                            && (forced && !off ? x.get("B") > 40 : x.get("B") < 40),
                            "泰语分散对齐保留普通西文词内间距，复杂文字按字展开，关闭手动换行扩展后保持原宽");
                }
            }
        }
        if (!docs.hasFont("thsarabun.ttf")) return;
        String thai = """
                <w:r><w:rPr><w:rFonts w:cs="TH SarabunPSK"/><w:szCs w:val="32"/><w:cs/>
                <w:lang w:bidi="th-TH"/></w:rPr><w:t>%s</w:t></w:r>""";
        String tone = "<w:p><w:pPr><w:spacing w:line=\"600\" w:lineRule=\"exact\"/></w:pPr>"
                + thai.formatted("ข่า ข้า ข๊า ข๋า") + "</w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(tone, "", "", Map.of())))) {
            // 16 磅 TH SarabunPSK 的高位声调在 Word 中整行约 55 像素，误套 latn 连字后只剩 43。
            var image = new PDFRenderer(file).renderImage(0, 4);
            int top = image.getHeight(), bottom = 0;
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) & 255) < 200) {
                    top = Math.min(top, y);
                    bottom = y;
                    break;
                }
            }
            require(bottom - top >= 48 && bottom - top <= 60, "泰文声调高度异常 " + (bottom - top));
        }
        String linked = "<w:p>" + thai.formatted("น้") + "<w:hyperlink r:id=\"part\">" + thai.formatted("ำ")
                + "</w:hyperlink>" + thai.formatted("ใจ") + "</w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(linked, "",
                rel("part", "hyperlink", "https://example.org").replace("/>", " TargetMode=\"External\"/>"), Map.of())))) {
            require(text(file, 1).equals("น้ำใจ") && file.getPage(0).getAnnotations().size() == 1,
                    "跨 run 附标不能吞掉合字后半段的链接");
        }
        // TH SarabunPSK 16 磅。前十个 ก 加上辅音可放入 69 磅，再加 ำ 则放不下。
        String prefix = "ก".repeat(10);
        record Case(String first, String next, int width, String flags, boolean together, boolean moved) {}
        for (var item : List.of(
                new Case(prefix + "ส", "ำคัญ", 69, "", true, true),
                new Case(prefix + "น้", "ำใจ", 69, "<w:wordWrap w:val=\"0\"/>", true, true),
                new Case("ส", "ำก", 8, "", true, false),
                new Case(prefix + "ส", "ำคัญ", 76, "", true, false),
                new Case(prefix + "ส", "าคัญ", 69, "", false, false))) {
            String props = "<w:rPr><w:rFonts w:ascii=\"TH SarabunPSK\" w:cs=\"TH SarabunPSK\"/>"
                    + "<w:sz w:val=\"32\"/><w:szCs w:val=\"32\"/><w:cs/></w:rPr>";
            String text = "<w:p><w:pPr>" + item.flags() + "<w:ind w:right=\"" + (216 - item.width()) * 20
                    + "\"/><w:jc w:val=\"thaiDistribute\"/></w:pPr><w:r>" + props + "<w:t>" + item.first()
                    + "</w:t></w:r><w:r>" + props + "<w:t>" + item.next() + "</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(text, "", "", Map.of())))) {
                // 一个嵌入字形可以对应整个字形簇。按原文逐字检查同一条基线，并确认复制时没有漏掉附标。
                var y = new HashMap<String, Float>();
                var actual = new StringBuilder();
                new PDFTextStripper() {
                    @Override protected void processTextPosition(org.apache.pdfbox.text.TextPosition t) {
                        actual.append(t.getUnicode());
                        t.getUnicode().codePoints().forEach(c -> y.put(Character.toString(c), t.getYDirAdj()));
                    }
                }.getText(file);
                require(actual.toString().equals(item.first() + item.next()), "泰文跨行仍保留原文 " + item);
                var base = y.get(item.first().endsWith("้") ? "น" : "ส");
                require((Math.abs(base - y.get(item.next().substring(0, 1))) < .1f) == item.together()
                                && (base > y.get("ก") + 1) == item.moved(),
                        "泰文 ำ 应随辅音和声调移行，普通 า 仍可单独移行 " + item);
            }
        }
    }

    private void distributedWords() throws IOException {
        thaiAlignment();
        distributedBlanks();
        // 单个西文词居中时，多个词只伸长词间空白。空 rPrDefault 与省略时不同。
        String body = """
                <w:p><w:pPr><w:jc w:val="distribute"/></w:pPr>
                  <w:r><w:rPr><w:u w:val="single"/></w:rPr><w:t xml:space="preserve">ABC  </w:t></w:r></w:p>
                <w:p><w:pPr><w:jc w:val="distribute"/></w:pPr><w:r><w:t>DEF GHI</w:t></w:r></w:p>
                <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="720"/></w:tabs><w:jc w:val="distribute"/></w:pPr>
                  <w:r><w:t>JK</w:t><w:tab/><w:t>LM NO</w:t></w:r></w:p>
                """;
        record Case(int mode, String defaults, String flags, boolean byWord) {}
        for (var item : List.of(new Case(14, "", "", false), new Case(15, "", "", true),
                new Case(15, "<w:rPrDefault/>", "", false),
                new Case(15, "", "<w:balanceSingleByteDoubleByteWidth/>", false),
                new Case(15, "", "<w:balanceSingleByteDoubleByteWidth w:val=\"0\"/>", true))) {
            String settings = "<w:settings xmlns:w=\"" + W + "\"><w:compat>" + item.flags()
                    + "<w:compatSetting w:name=\"compatibilityMode\" w:val=\"" + item.mode() + "\"/></w:compat></w:settings>";
            String styles = "<w:styles xmlns:w=\"" + W + "\"><w:docDefaults>" + item.defaults()
                    + "<w:pPrDefault/></w:docDefaults></w:styles>";
            var parts = Map.of("word/settings.xml", settings.getBytes(UTF_8));
            String rels = rel("a", "settings", "settings.xml");
            try (var plain = docs.pdf(DocxDocument.open(docs.input(para("ABCP") + para("DEF GHIQ"), "", rels, parts, PAGE, styles)));
                 var file = docs.pdf(DocxDocument.open(docs.input(body, "", rels, parts, PAGE, styles)))) {
                var base = positions(plain);
                var x = positions(file);
                float left = base.get("A"), title = base.get("P") - left;
                require(Math.abs(x.get("A") - left - (item.byWord() ? (216 - title) / 2 : 0)) < .08
                                && Math.abs(x.get("I") + base.get("Q") - base.get("I") - left - 216) < .08
                                && (Math.abs(x.get("E") - base.get("E")) < .08) == item.byWord()
                                && Math.abs(x.get("L") - left - 36) < .08,
                        "西文分散对齐应区分兼容模式、默认文字及平衡开关，保留制表位 " + item + x);
            }
        }
    }

    // 在有无默认字符属性两种文档中，词前边界不同，两个半角空格仍然参与分配。
    private void distributedBlanks() throws IOException {
        if (!docs.hasFont("Simsun.ttc")) return;
        String body = """
                <w:p><w:pPr><w:jc w:val="distribute"/><w:rPr><w:lang w:eastAsia="zh-CN"/></w:rPr></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="宋体" w:hAnsi="宋体" w:eastAsia="宋体"/>
                    <w:sz w:val="24"/><w:lang w:eastAsia="zh-CN"/></w:rPr>
                    <w:t xml:space="preserve">甲乙  丙丁</w:t></w:r></w:p>""";
        for (boolean defaults : List.of(false, true)) {
            var styles = defaults ? STYLES : STYLES.replaceFirst("(?s)<w:rPrDefault>.*?</w:rPrDefault>", "");
            var path = docs.input(body, "", rel("a", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN),
                    PAGE.replace("4800", "2880"), styles);
            try (var file = docs.pdf(DocxDocument.open(path))) {
                var x = positions(file);
                float gap = defaults ? 22.875f : 25.594f;
                require(Math.abs(x.get("乙") - x.get("甲") - gap) < .05f
                        && Math.abs(x.get("丁") - x.get("丙") - gap) < .05f,
                        "按词分散不应补回已排除的空格前边界 " + defaults + " " + x);
            }
        }
    }
}

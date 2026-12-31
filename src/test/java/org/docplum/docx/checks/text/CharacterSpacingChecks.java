package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.LATIN_STYLES;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.text.MixedLines.checkMixedLine;

/** 字距、字偶、连字与西文槽位。 */
public record CharacterSpacingChecks(DocxFixtures docs) {
    public void run() throws IOException {
        characterSpacing();
        mixedBoundaries();
        mixedExpansion();
        trackedSpaces();
        pairKerning();
    }

    // 同文档逐缇改变行宽。相邻两个候选行的空格长度不同，分散对齐还需计算西文词内字距。
    private void mixedExpansion() throws IOException {
        if (!docs.hasFont("Kaiti.ttf") || !docs.hasFont("Calibri.ttf")) return;
        String settings = new String(MODERN, UTF_8).replace("<w:compat>", """
                <w:characterSpacingControl w:val="doNotCompress"/>
                <w:compat><w:balanceSingleByteDoubleByteWidth/><w:useFELayout/>""");
        String styles = STYLES.replace("w:ascii=\"Calibri\"", "w:ascii=\"楷体\" w:hAnsi=\"楷体\" w:eastAsia=\"楷体\"")
                .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"24\"/><w:lang w:eastAsia=\"zh-CN\"/>");
        record Sample(int width, String align, boolean tab, boolean hang, float quote, float close, String end) {}
        for (var s : List.of(new Sample(8186, "both", false, true, 126.29f, 252.58f, "日"),
                new Sample(8199, "both", true, true, 126.47f, 252.77f, "日"),
                new Sample(8200, "both", false, true, 120.85f, 242, "、"),
                new Sample(8200, "both", true, true, 108.85f, 230, "、"),
                new Sample(8200, "both", true, false, 126.49f, 252.78f, "日"),
                new Sample(8200, "distribute", false, true, 126.26f, 253.34f, "日"))) {
            var body = """
                    <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="480"/></w:tabs>
                      <w:ind w:firstLine="%d"/><w:jc w:val="%s"/>%s</w:pPr>%s
                      <w:r><w:t xml:space="preserve">天空湖水山（  </w:t></w:r>
                      <w:r><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri"/></w:rPr><w:t>«</w:t></w:r>
                      <w:r><w:t>abcdefg</w:t></w:r><w:r><w:t>hijklmnop</w:t></w:r>
                      <w:r><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri"/></w:rPr><w:t>»</w:t></w:r>
                      <w:r><w:t xml:space="preserve">  ）春夏秋冬青山绿水星空森林光影日月、松树溪流田野山川平原。</w:t></w:r>
                    </w:p>""".formatted(s.tab ? 0 : 480, s.align, s.hang ? "" : "<w:overflowPunct w:val=\"0\"/>",
                    s.tab ? "<w:r><w:t>引</w:t><w:tab/></w:r>" : "");
            var doc = docs.input(body, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)),
                    PAGE.replace("4800", Integer.toString(s.width + 960)), styles);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("«") - s.quote) < .05f && Math.abs(x.get("）") - s.close) < .05f
                                && Math.abs(y.get(s.end) - y.get("天")) < .1f
                                && y.get(s.end.equals("日") ? "月" : "松") > y.get("天") + 1,
                        "同一断点必须共用伸展边界，末站仅让出实际悬挂宽度 " + s + " " + x + " " + y);
            }
        }
    }

    // Word 同文变宽对照。压缩一侧和回退拉伸一侧都必须计入空格的实际进宽。
    private void trackedSpaces() throws IOException {
        if (!docs.hasFont("Simsun.ttc")) return;
        String settings = new String(MODERN, UTF_8).replace("<w:compat>", """
                <w:characterSpacingControl w:val="doNotCompress"/><w:compat><w:useFELayout/>""");
        String body = """
                <w:p><w:pPr><w:jc w:val="both"/><w:rPr><w:lang w:eastAsia="zh-CN"/></w:rPr></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="宋体" w:hAnsi="宋体" w:eastAsia="宋体"/>
                  <w:spacing w:val="-11"/><w:sz w:val="21"/><w:lang w:eastAsia="zh-CN"/></w:rPr>
                  <w:t xml:space="preserve">甲 %s完%s末尾终</w:t></w:r></w:p>""";
        for (String next : List.of("文", "、")) {
            for (int width : List.of(9424, 9425, 9426)) {
                var source = docs.input(body.formatted("乙".repeat(45), next), "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8)),
                        PAGE.replace("4800", Integer.toString(width + 480)), STYLES);
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    var y = positions(file, true);
                    boolean fits = Math.abs(y.get("甲") - y.get("完")) < .1f;
                    require(fits == (width >= 9425 && next.equals("文")) && y.get(next) > y.get("甲") + 1,
                            "负字距的普通收字与禁排标点具有不同断点 " + width + next + " " + y);
                }
            }
        }
    }

    private void mixedBoundaries() throws IOException {
        if (!docs.hasFont("Simsun.ttc") || !docs.hasFont("Courier New.ttf") && !docs.hasFont("cour.ttf")) return;
        String fonts = "w:ascii=\"Courier New\" w:hAnsi=\"Courier New\" w:eastAsia=\"宋体\"";
        String styles = STYLES.replace("w:ascii=\"Calibri\"", fonts)
                .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"24\"/><w:lang w:eastAsia=\"zh-CN\"/>");
        String rules = new String(MODERN, UTF_8).replace("<w:compat>", "<w:compat><w:useFELayout/>");
        String row = """
                <w:p><w:pPr><w:autoSpaceDN w:val="%d"/><w:ind w:right="%d"/></w:pPr>
                  <w:r><w:t>%s</w:t>%s<w:t>%s</w:t></w:r></w:p>""";
        String tab = """
                <w:p><w:pPr><w:tabs><w:tab w:val="right" w:pos="1800"/></w:tabs><w:autoSpaceDE/></w:pPr>
                  <w:r><w:tab/><w:t>戊</w:t>%s<w:t>X</w:t></w:r></w:p>""";
        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="auto" w:w="0"/></w:tblPr>
                  <w:tblGrid><w:gridCol/><w:gridCol/></w:tblGrid><w:tr>
                  <w:tc>%s</w:tc><w:tc><w:p><w:r><w:t>%s</w:t></w:r></w:p></w:tc></w:tr></w:tbl>""";
        Map<String, Float> reference = null;
        for (String hint : List.of("", "<w:t>\u200b</w:t>", "<w:softHyphen/>", "<w:softHyphen/><w:t>\u200b</w:t>")) {
            // Word 同组 12 磅试排。444 缇仍窄，445 缇可容下汉字、自动间距和数字。
            String body = row.formatted(1, 4320 - 444, "甲", hint, "1")
                    + row.formatted(1, 4320 - 445, "乙", hint, "2")
                    + row.formatted(0, 4320 - 400, "丙", hint, "3")
                    + tab.formatted(hint)
                    + table.formatted(row.formatted(1, 0, "丁", hint, "4"), "Y")
                    + para("") + table.formatted(row.formatted(1, 0, "WW", hint, ""), "Z");
            var input = docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", rules.getBytes(UTF_8)), PAGE.replace("2400", "4800"), styles);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var x = positions(file);
                var y = positions(file, true);
                require(y.get("甲") < y.get("1") && y.get("乙").equals(y.get("2")) && y.get("丙").equals(y.get("3"))
                                && x.containsKey("-") == hint.equals("<w:softHyphen/>"),
                        "未采用的断字提示不能截断混排字距，采用的软连字符才占宽 " + hint + y);
                if (reference == null) reference = x;
                for (String mark : List.of("戊", "X", "Y", "Z"))
                    require(Math.abs(x.get(mark) - reference.get(mark)) < .01,
                            "制表位与自动列宽必须按同样的相邻字形计宽，段尾提示不能撑宽单元格 " + hint + x);
            }
        }
        String note = "<w:footnotes xmlns:w=\"" + W + "\"><w:footnote w:id=\"1\">" + para("q")
                + "</w:footnote></w:footnotes>";
        String link = rel("cfg", "settings", "settings.xml") + rel("n", "footnotes", "footnotes.xml");
        String call = "</w:r><w:r><w:rPr><w:vanish/></w:rPr><w:footnoteReference w:id=\"1\"/></w:r><w:r>";
        String justified = """
                <w:p><w:pPr><w:ind w:right="%d"/><w:jc w:val="%s"/></w:pPr>
                  <w:r><w:t>甲</w:t>%s<w:t>%s</w:t></w:r></w:p>""";
        for (String boundary : List.of("", "<w:t>\u200b</w:t>", call, call.replace("<w:vanish/>", ""))) {
            boolean visible = boundary.contains("footnoteReference") && !boundary.contains("vanish");
            String body = visible ? justified.formatted(4320 - 1300, "distribute", boundary, "乙")
                    : justified.formatted(4320 - 580, "both", boundary, "乙丙丁");
            var input = docs.input(body, "", link, Map.of("word/settings.xml", rules.getBytes(UTF_8),
                    "word/footnotes.xml", note.getBytes(UTF_8)), PAGE.replace("2400", "4800"), styles);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var x = positions(file);
                require(Math.abs(x.get("乙") - x.get("甲") - (visible ? 53 : 17)) < .02,
                        "两端或分散对齐须在实际字位间伸展 " + boundary + x);
                if (visible) require(Math.abs(x.get("1") - x.get("甲") - 28.9) < .2,
                        "可见注号本身参与分散对齐 " + x);
                if (boundary.contains("footnoteReference")) require(text(file, 1).contains("q"), "伸展不能丢掉脚注");
            }
        }
        String ending = """
                <w:p><w:pPr><w:ind w:right="1800"/><w:jc w:val="both"/><w:kinsoku/><w:overflowPunct w:val="%d"/></w:pPr>
                  <w:r><w:t>甲乙丙丁戊己庚辛壬。</w:t>%s</w:r></w:p>""";
        String grid = "<w:docGrid w:type=\"linesAndChars\" w:linePitch=\"330\" w:charSpace=\"4096\"/>";
        for (int hang : List.of(0, 1)) {
            var setting = rules.replace("<w:compat>", "<w:characterSpacingControl w:val=\"doNotCompress\"/><w:compat>");
            var input = docs.input(ending.formatted(hang, call), grid, link, Map.of("word/settings.xml", setting.getBytes(UTF_8),
                    "word/footnotes.xml", note.getBytes(UTF_8)), PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var y = positions(file, true);
                require(y.get("甲").equals(y.get("。")) == (hang == 1) && text(file, 1).contains("q"),
                        "隐藏注号不占行宽，须保留末字悬挂与脚注正文 " + hang + " " + y);
            }
        }
        String opening = """
                <w:p><w:pPr><w:kinsoku/><w:autoSpaceDE w:val="0"/><w:ind w:right="3520"/></w:pPr>
                  <w:r><w:t>乙（%sABC</w:t></w:r></w:p>""";
        for (String hint : List.of("", "\u200b")) {
            String body = tab.formatted(call) + opening.formatted(hint);
            var input = docs.input(body, "", link, Map.of("word/settings.xml", rules.getBytes(UTF_8),
                    "word/footnotes.xml", note.getBytes(UTF_8)), PAGE.replace("2400", "4800"), styles);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("X") - x.get("戊") - 15) < .01 && Math.abs(x.get("X") - reference.get("X")) < .01
                                && text(file, 1).contains("q"),
                        "隐藏注号不能截断字距，右站不偏移，注体仍须输出 " + x);
                require(y.get("乙") < y.get("A") && y.get("（").equals(y.get(hint.isEmpty() ? "A" : "乙")),
                        "显式断点改变开括号的断行许可，不改变其宽度 " + y);
            }
        }
    }

    private void pairKerning() throws IOException {
        boolean aptos = docs.hasFont("Aptos.ttf");
        boolean verdana = docs.hasFont("Verdana.ttf");
        if (!aptos && !verdana) return;
        if (aptos) {
            String row = """
                    <w:p xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml">
                    <w:r><w:rPr><w:rFonts w:ascii="Aptos" w:hAnsi="Aptos"/><w:sz w:val="48"/>
                    <w:kern w:val="%d"/><w14:ligatures w14:val="standard"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                    """;
            String pairs = row.formatted(2, "AV#X") + row.formatted(2, "A\u0327V#Y")
                    + row.formatted(60, "A\u0327V#Z") + row.formatted(2, "Tï#P")
                    + row.formatted(2, "Ti\u0308#Q") + row.formatted(2, "ff.#R") + row.formatted(60, "ff.#S");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(pairs)))) {
                var x = positions(file);
                require(Math.abs(x.get("X") - x.get("Y")) < .04 && x.get("Z") - x.get("Y") > .8,
                        "附标不能切断 IgnoreMarks 字对，也不能越过文档的字偶距门槛 " + x);
                require(Math.abs(x.get("P") - x.get("Q")) < .04 && Math.abs(x.get("R") - x.get("S")) < .04,
                        "合成字母、连字与下一字的间距须按选形结果计算 " + x);
            }
        }
        if (verdana) {
            String numbering = """
                    <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="1">
                      <w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/><w:suff w:val="nothing"/>
                        <w:lvlText w:val="Te"/><w:lvlJc w:val="left"/>
                        <w:rPr><w:rFonts w:ascii="Verdana"/><w:sz w:val="24"/><w:kern w:val="2"/></w:rPr>
                      </w:lvl></w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num>
                    </w:numbering>
                    """.formatted(W);
            String row = """
                    <w:p>%s<w:r><w:rPr><w:rFonts w:ascii="Verdana"/><w:sz w:val="24"/>
                    <w:kern w:val="%d"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                    """;
            String numbered = "<w:pPr><w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"1\"/></w:numPr></w:pPr>";
            var doc = docs.input(row.formatted(numbered, 2, "#X") + row.formatted("", 0, "Te#Y")
                    + row.formatted("", 2, "Te#Z"), "", rel("list", "numbering", "numbering.xml"),
                    Map.of("word/numbering.xml", numbering.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                require(Math.abs(x.get("X") - x.get("Y")) < .04 && x.get("X") - x.get("Z") > 1,
                        "自动编号须按自然宽度排放，正文仍按字偶距排放 " + x);
            }
        }
        String para = """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Aptos"/><w:sz w:val="28"/>
                <w:kern w:val="%d"/></w:rPr><w:t>ab lo se cu le ll es.. elelelo cusese, .%s</w:t></w:r></w:p>
                """;
        String body = para.formatted(2, "Z") + para.formatted(32, "X") + para.formatted(0, "Q");
        String option = """
                <w:compatSetting w:name="enableOpenTypeFeatures" w:uri="http://schemas.microsoft.com/office/word" w:val="%s"/>
                """;
        for (String flag : List.of("1", "0", "")) {
            String settings = new String(MODERN, UTF_8);
            if (!flag.isEmpty()) {
                if (flag.equals("1")) settings = settings.replace("val=\"15\"", "val=\"14\"");
                settings = settings.replace("</w:compat>", option.formatted(flag) + "</w:compat>");
            }
            boolean openType = !flag.equals("0");
            if (verdana) {
                // Verdana 5.x 同时带有空 GPOS 功能列表和非空的旧 kern 表。
                String pair = """
                        <w:p xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml">
                        <w:r><w:rPr><w:rFonts w:ascii="Verdana"/><w:sz w:val="24"/>
                        <w:kern w:val="%d"/>%s</w:rPr><w:t>Te#%s</w:t></w:r></w:p>
                        """;
                var specimen = docs.input(pair.formatted(2, "<w14:ligatures w14:val=\"standardContextual\"/>", "A")
                        + pair.formatted(0, "", "B") + pair.formatted(2, "", "C"), "",
                        rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8)));
                try (var file = docs.pdf(DocxDocument.open(specimen))) {
                    var x = positions(file);
                    float legacy = 220f * 12 / 2048;
                    require(Math.abs(x.get("B") - x.get("A") - (openType ? 0 : legacy)) < .04
                            && Math.abs(x.get("B") - x.get("C") - legacy) < .04, "空 GPOS 与旧字偶距表混用 " + x);
                }
                String unset = pair.replace("<w:kern w:val=\"%d\"/>", "");
                String implicit = unset.formatted("", "A") + pair.formatted(0, "", "B")
                        + pair.formatted(26, "", "C") + unset.formatted("<w14:ligatures w14:val=\"none\"/>", "D");
                String config = settings.replace("<w:compat>", "<w:noPunctuationKerning/><w:compat>");
                for (String defaults : List.of("", "<w:rPrDefault/>")) {
                    String base = "<w:styles xmlns:w=\"" + W + "\"><w:docDefaults>" + defaults + "</w:docDefaults></w:styles>";
                    var doc = DocxDocument.open(docs.input(implicit, "", rel("cfg", "settings", "settings.xml"),
                            Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE, base));
                    try (var file = docs.pdf(doc)) {
                        var x = positions(file);
                        float legacy = defaults.isEmpty() ? 220f * 12 / 2048 : 0;
                        float delta = openType ? 0 : legacy;
                        require(Math.abs(x.get("B") - x.get("A") - delta) < .04
                                && Math.abs(x.get("B") - x.get("C")) < .04
                                && Math.abs(x.get("B") - x.get("D") - legacy) < .04,
                                "隐式西文字偶距独立于标点开关，并须保留显式零与字号门槛 " + x);
                    }
                }
            }
            if (!aptos) continue;
            var path = docs.input(body, "", rel("s1", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)),
                    PAGE.replace("4800", "7600"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(path))) {
                var x = positions(file);
                // 同一份 Aptos 的 GPOS 和 kern 表在这些字对上记录了不同的进宽。
                float delta = openType ? 1.253f : .612f;
                require(Math.abs(x.get("X") - x.get("Z") - delta) < .08f
                        && Math.abs(x.get("X") - x.get("Q")) < .01f, "字偶距开关、门槛或累计方式有误 " + x);
            }
        }
    }

    private void characterSpacing() throws IOException {
        // 空格独占一行时，自动折行的行高应和用末尾空格样式排出的空段落相同。
        String wrapped = """
                <w:p><w:pPr><w:ind w:right="1910"/><w:rPr><w:sz w:val="22"/></w:rPr></w:pPr>
                 <w:r><w:rPr><w:sz w:val="22"/></w:rPr><w:t xml:space="preserve">%s</w:t></w:r>
                 <w:r><w:t xml:space="preserve">%sBCDEFGHIJKLMNOP</w:t></w:r></w:p>
                """.formatted(" ".repeat(23), " ".repeat(18));
        String blanks = para("A") + wrapped + para("Z") + para("X") + "<w:p/>" + para("BCDEFGHIJKLMNOP") + para("Y");
        String autoLines = STYLES.replace("w:lineRule=\"exact\"", "w:lineRule=\"auto\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(blanks, "", "", Map.of(), PAGE, autoLines)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("Z") - y.get("A") - (y.get("Y") - y.get("X"))) < .05,
                    "仅余空格的自动折行不应改用段落标记的字高 " + y);
        }

        String ligatures = """
                <w:p xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:r><w:rPr><w14:ligatures w14:val="standard"/></w:rPr><w:t>Set</w:t></w:r>
                  <w:r><w:rPr><w14:ligatures w14:val="standard"/></w:rPr><w:t>ting</w:t></w:r>
                  <w:r><w:rPr><w14:ligatures w14:val="none"/></w:rPr><w:t xml:space="preserve"> Setting</w:t></w:r>
                  <w:r><w:rPr><w14:ligatures w14:val="standardContextual"/></w:rPr><w:t xml:space="preserve"> office</w:t></w:r>
                </w:p>
                """;
        var legacy = DocxDocument.open(docs.input(ligatures, "", "", Map.of()));
        try (var file = docs.pdf(legacy)) {
            require(!positions(file).containsKey("ffi"),
                    "旧兼容模式缺省不启用 OpenType 连字");
        }
        var letters = DocxDocument.open(docs.modern(ligatures));
        try (var file = docs.pdf(letters)) {
            require(new PDFTextStripper().getText(file).strip().equals("Setting Setting office"),
                    "PDF 连字的文字映射或词间空格错误");
            if (docs.hasFont("Calibri.ttf")) {
                var glyphs = positions(file);
                require(glyphs.containsKey("tti") && glyphs.containsKey("ffi") && glyphs.containsKey("t"),
                        "相同格式的跨 run 连字应可复制，关闭连字时须保留单字形");
            }
        }
        var helvetica = Path.of("/System/Library/Fonts/Helvetica.ttc");
        if (Files.isRegularFile(helvetica)) {
            var specimen = DocxDocument.open(docs.modern("""
                    <w:p><w:r><w:rPr><w:rFonts w:ascii="Helvetica" w:hAnsi="Helvetica"/><w:b/></w:rPr>
                    <w:t>VAT office</w:t></w:r></w:p>
                    """));
            var output = new ByteArrayOutputStream();
            specimen.withLayoutFonts(helvetica).writePdf(output);
            try (var file = Loader.loadPDF(output.toByteArray())) {
                var resources = file.getPage(0).getResources();
                boolean bold = false;
                for (var name : resources.getFontNames()) {
                    if (resources.getFont(name).getName().endsWith("Helvetica-Bold")) bold = true;
                }
                require(bold && text(file, 1).equals("VAToffice"), "集合全名与 PostScript 名不同时连字须保留粗体和可复制原文");
            }
            String vat = """
                    <w:p><w:r><w:rPr><w:rFonts w:ascii="Helvetica" w:hAnsi="Helvetica"/><w:b/><w:sz w:val="16"/>
                    <w:kern w:val="%d"/></w:rPr><w:t>VA#%s</w:t></w:r></w:p>
                    """;
            output.reset();
            var pairs = docs.input(vat.formatted(2, "X") + vat.formatted(0, "Y"), "", "", Map.of());
            DocxDocument.open(pairs).withLayoutFonts(helvetica).writePdf(output);
            try (var file = Loader.loadPDF(output.toByteArray())) {
                var x = positions(file);
                require(x.get("Y") - x.get("X") > .4f, "旧布局应使用 Helvetica 自带的 VA 字距，显式零应关闭 " + x);
            }
        }
        String boundaries = """
                <w:p><w:r><w:t>A </w:t><w:t>   </w:t><w:t xml:space="default">  B</w:t></w:r>
                <w:r><w:t xml:space="preserve"> C </w:t><w:t>   D  E  </w:t></w:r></w:p>
                <w:p><w:r><w:t>FG</w:t><w:t>&#x9; H &#xA;</w:t></w:r></w:p>
                <w:p><w:r><w:t> &#x3000;I&#xA0; </w:t></w:r></w:p>
                <w:p><w:r><w:t>JX</w:t></w:r></w:p>
                <w:p><w:r><w:t>q&#x9;y</w:t><w:t xml:space="preserve">u&#xD;&#xA;v&#xA;&#xA;z</w:t></w:r></w:p>
                <w:p xml:space="preserve"><w:r><w:t>J</w:t></w:r><w:r><w:t> </w:t></w:r>
                  <w:r><w:t>K </w:t></w:r><w:r xml:space="default"><w:t>  L </w:t><w:t> M</w:t>
                    <w:t xml:space="preserve"> N</w:t></w:r></w:p>
                """;
        var spaces = DocxDocument.open(docs.input(boundaries, "", "", Map.of()));
        try (var file = docs.pdf(spaces)) {
            var x = positions(file);
            require(x.get("K") - x.get("X") > 1, "PDF 没有保留独立 run 中的继承空格");
            require(Math.abs(x.get("A") - x.get("F")) < .05 && x.get("C") - x.get("B") > x.get("B") - x.get("A") + .5,
                    "PDF 首尾空格未按 xml:space 处理");
        }
        String aligned = """
                <w:p><w:pPr><w:jc w:val="right"/></w:pPr><w:r><w:t>1</w:t></w:r></w:p>
                <w:p><w:pPr><w:jc w:val="right"/></w:pPr><w:r><w:t xml:space="preserve">2    </w:t></w:r></w:p>
                <w:p><w:pPr><w:wordWrap w:val="0"/><w:jc w:val="right"/></w:pPr>
                  <w:r><w:t>3</w:t></w:r><w:r><w:t xml:space="preserve">    </w:t></w:r></w:p>
                <w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:r><w:t>4</w:t></w:r></w:p>
                <w:p><w:pPr><w:wordWrap w:val="0"/><w:jc w:val="center"/></w:pPr>
                  <w:r><w:t xml:space="preserve">5    </w:t><w:br/><w:t>6</w:t></w:r></w:p>
                <w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:r><w:t>7</w:t></w:r>
                  <w:r><w:rPr><w:u w:val="single"/></w:rPr><w:t xml:space="preserve">    </w:t></w:r></w:p>
                <w:p><w:pPr><w:wordWrap w:val="0"/><w:jc w:val="center"/>
                  <w:rPr><w:lang w:eastAsia="ko-KR"/></w:rPr></w:pPr><w:r>
                  <w:rPr><w:lang w:eastAsia="zh-CN"/><w:u w:val="single"/></w:rPr><w:t xml:space="preserve">8    </w:t></w:r></w:p>
                """;
        var alignedDoc = DocxDocument.open(docs.input(aligned, "", "", Map.of()));
        try (var file = docs.pdf(alignedDoc)) {
            var x = positions(file);
            float right = x.get("1") - x.get("3"), center = x.get("4") - x.get("5");
            require(right > 5 && Math.abs(right - center * 2) < .1 && Math.abs(x.get("2") - x.get("1")) < .1
                    && Math.abs(x.get("6") - x.get("4")) < .1 && Math.abs(x.get("7") - x.get("4")) < .1
                    && Math.abs(x.get("8") - x.get("4")) < .1,
                    "跨 run、手工换行与带下划线的尾空格参与对齐的条件不一致 " + x);
        }
        String widths = """
                <w:p><w:r><w:t>MX</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:rStyle w:val="Wide"/><w:spacing w:val="20"/></w:rPr><w:t>MY</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:rStyle w:val="Wide"/><w:w w:val="50"/></w:rPr><w:t>M</w:t></w:r>
                  <w:r><w:t>Z</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:w w:val="0"/></w:rPr><w:t>MQ</w:t></w:r></w:p>
                <w:p xml:space="preserve"><w:r><w:rPr><w:w w:val="125"/></w:rPr><w:t>one two </w:t></w:r></w:p>
                """;
        var scaled = DocxDocument.open(docs.input(widths, "", "", Map.of(), PAGE, STYLES.replace("</w:styles>", """
                <w:style w:type="character" w:styleId="Wide"><w:rPr><w:w w:val="150%"/></w:rPr></w:style></w:styles>
                """)));
        try (var file = docs.pdf(scaled)) {
            var x = positions(file);
            float em = x.get("X") - x.get("M");
            require(Math.abs(x.get("Y") - x.get("M") - em * 1.5f - 1) < .03f
                    && Math.abs(x.get("Z") - x.get("M") - em * .5f) < .03f
                    && Math.abs(x.get("Q") - x.get("X")) < .03f, "字符缩放应同时用于测量和绘制，额外字距不缩放");
        }
        String body = """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="NoSuchFace"/></w:rPr><w:t>A B  C</w:t></w:r></w:p>
                <w:p><w:r><w:t xml:space="preserve">A </w:t></w:r><w:r><w:t xml:space="preserve"> D</w:t></w:r></w:p>
                <w:p><w:r><w:t>AE</w:t></w:r></w:p>
                """;
        String settings = "<w:settings xmlns:w=\"" + W + "\"><w:compat>"
                + "<w:balanceSingleByteDoubleByteWidth/><w:useFELayout/></w:compat></w:settings>";
        String western = settings.replace("<w:useFELayout/>", "");
        String defaults = "<w:styles xmlns:w=\"" + W + "\"><w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\">"
                + "<w:rPr><w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\"/><w:sz w:val=\"18\"/></w:rPr></w:style></w:styles>";
        // Calibri 的普通空格和 U+00A0 会共用字形，首次出现的字符不能覆盖后面的另一种空格。
        for (String mixedText : List.of("A B\u00a0C", "A\u00a0B C", "D\u00a0\u00a0E F")) {
            var mixedSpaces = DocxDocument.open(docs.input(para(mixedText), "", "", Map.of(), PAGE, defaults));
            try (var file = docs.pdf(mixedSpaces)) {
                String copied = new PDFTextStripper().getText(file).strip();
                require(copied.equals(mixedText), "复制应区分普通空格和不换行空格 " + copied);
            }
        }

        // 部分 Arial 字体缺少窄不换行空格，代画的 Calibri 行框更高。
        String narrowSpace = para("A") + para("B\u202fX") + para("C\u202f\u202f") + para("D");
        String arial = defaults.replace("Calibri", "Arial").replace("val=\"18\"", "val=\"24\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(narrowSpace, "", "", Map.of(), PAGE, arial)))) {
            var y = positions(file, true);
            float step = y.get("B") - y.get("A");
            require(Math.abs(y.get("C") - y.get("B") - step) < .03f
                    && Math.abs(y.get("D") - y.get("C") - step) < .03f
                    && positions(file).containsKey("\u202f"),
                    "行中和行尾的窄不换行空格要保留原字符，替代字体不应增大行距 " + y);
        }
        // Garamond 缺少 U+2002。旧式文本域缓存应保留原字符和进宽，代画字体不抬高行框。
        String fieldSpaces = "\u2002".repeat(5);
        String formGap = """
                <w:p><w:r><w:t>X</w:t></w:r>
                <w:r><w:fldChar w:fldCharType="begin"><w:ffData><w:name w:val="Gap"/>
                <w:textInput/></w:ffData></w:fldChar><w:instrText> FORMTEXT </w:instrText>
                <w:fldChar w:fldCharType="separate"/><w:t xml:space="preserve">%s</w:t>
                <w:fldChar w:fldCharType="end"/></w:r><w:r><w:t>Y</w:t></w:r></w:p>
                """.formatted(fieldSpaces);
        String padded = para("A") + para("B") + formGap + para("C");
        String garamond = defaults.replace("Calibri", "Garamond");
        try (var file = docs.pdf(DocxDocument.open(docs.input(padded, "", "", Map.of(), PAGE, garamond)));
             var literal = docs.pdf(DocxDocument.open(docs.input(para("X" + fieldSpaces + "Y"), "", "", Map.of(), PAGE, garamond)))) {
            var y = positions(file, true);
            var x = positions(file);
            var control = positions(literal);
            require(Math.abs(y.get("C") - y.get("B") - 2 * (y.get("B") - y.get("A"))) < .03f
                            && x.containsKey("\u2002") && Math.abs(x.get("Y") - control.get("Y")) < .03f
                            && new PDFTextStripper().getText(file).contains(fieldSpaces),
                    "旧式文本域的占位空格改变了行高或丢失字符和进宽 " + y + " / " + x);
        }

        // EN 空格按同一字体的短横线计宽。覆盖普通、缩放、代画空格和模拟粗体。
        var gapStyles = new java.util.ArrayList<>(List.of(arial, arial.replace("</w:rPr>", "<w:w w:val=\"83\"/></w:rPr>")));
        if (docs.hasFont("Verdana.ttf"))
            gapStyles.add(arial.replace("Arial", "Verdana"));
        if (docs.hasFont("Arial Unicode.ttf"))
            gapStyles.add(arial.replace("Arial", "Arial Unicode MS").replace("</w:rPr>", "<w:b/></w:rPr>"));
        for (String styles : gapStyles) {
            String pair = formGap + para("X" + "–".repeat(5) + "Z");
            String basis = styles.replace("</w:rPr>", "<w:kern w:val=\"200\"/></w:rPr>");
            try (var file = docs.pdf(DocxDocument.open(docs.input(pair, "", "", Map.of(), PAGE, basis)))) {
                var x = positions(file);
                require(Math.abs(x.get("Y") - x.get("Z")) < .03f && new PDFTextStripper().getText(file).contains(fieldSpaces),
                        "旧式文本域的 EN 空格未按短横线计宽或丢失原字符 " + styles + " / " + x);
            }
        }
        String emSpaces = "\u2003".repeat(5);
        String emPair = para("X" + emSpaces + "Y") + para("X" + "—".repeat(5) + "Z");
        try (var file = docs.pdf(DocxDocument.open(docs.input(emPair, "", "", Map.of(), PAGE, defaults)))) {
            var x = positions(file);
            require(Math.abs(x.get("Y") - x.get("Z")) < .03f && new PDFTextStripper().getText(file).contains(emSpaces),
                    "正文的 EM 空格未按长横线计宽或丢失原字符 " + x);
        }

        // 相邻格的脚注只增加注号宽度。自动表仍能分配空白域需要的列宽，固定表保留原网格。
        String notePart = "<w:footnotes xmlns:w=\"" + W + "\"><w:footnote w:id=\"1\">" + para("q")
                + "</w:footnote></w:footnotes>";
        for (boolean fixed : new boolean[]{false, true}) {
            String withNote = """
                    <w:tbl><w:tblPr><w:tblW w:type="pct" w:w="5000"/>%s</w:tblPr>
                    <w:tblGrid><w:gridCol w:w="864"/><w:gridCol w:w="3456"/></w:tblGrid><w:tr>
                    <w:tc><w:tcPr><w:tcW w:type="pct" w:w="1000"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="pct" w:w="4000"/></w:tcPr>
                    <w:p><w:r><w:t>A</w:t><w:footnoteReference w:id="1"/></w:r></w:p></w:tc></w:tr></w:tbl>
                    """.formatted(fixed ? "<w:tblLayout w:type=\"fixed\"/>" : "", formGap);
            var source = docs.input(withNote, "", rel("n", "footnotes", "footnotes.xml"),
                    Map.of("word/footnotes.xml", notePart.getBytes(UTF_8)), PAGE, arial);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                require((y.get("Y") > y.get("X") + .03f) == fixed && text(file, 1).contains("q"),
                        "相邻格内的脚注改变了空白域的列宽计算 " + fixed + " / " + y);
            }
        }

        String nbsp = "\u00a0\u00a0";
        // Calibri 的 AC 本身有负字偶距。只关闭对照行的字偶距，以单独测量两个不换行空格。
        String nonBreaking = para("A" + nbsp + "B")
                + "<w:p><w:r><w:rPr><w:kern w:val=\"0\"/></w:rPr><w:t>AC</w:t></w:r></w:p>";
        var implicit = DocxDocument.open(docs.input(nonBreaking, "", rel("a", "settings", "settings.xml"),
                Map.of("word/settings.xml", western.getBytes(UTF_8)), PAGE, defaults));
        try (var file = docs.pdf(implicit)) {
            var x = positions(file);
            require(Math.abs(x.get("B") - x.get("C") - 9) < .05f, "省略 rPrDefault 时仍应执行显式的空格平衡");
        }
        String families = "<w:fonts xmlns:w=\"" + W + "\"><w:font w:name=\"NoSuchFace\">"
                + "<w:altName w:val=\"Courier New\"/></w:font></w:fonts>";
        var doc = DocxDocument.open(docs.input(body, "", rel("a", "settings", "settings.xml")
                + rel("b", "fontTable", "fontTable.xml"), Map.of("word/settings.xml", settings.getBytes(UTF_8),
                "word/fontTable.xml", families.getBytes(UTF_8))));
        try (var file = docs.pdf(doc)) {
            var pos = positions(file);
            require(Math.abs(pos.get("D") - pos.get("E") - 9) < .05f, "跨 run 的连续空格应占一个全角字");
        }
        String wordSpaces = """
                <w:p><w:r><w:t>FZ</w:t></w:r></w:p>
                <w:p><w:pPr><w:wordWrap w:val="0"/><w:rPr><w:lang w:eastAsia="zh-CN"/></w:rPr></w:pPr>
                  <w:r><w:t>F G</w:t></w:r></w:p>
                <w:p><w:pPr><w:wordWrap w:val="off"/><w:rPr><w:lang w:eastAsia="ja-JP"/></w:rPr></w:pPr>
                  <w:r><w:t xml:space="preserve">F </w:t></w:r><w:r><w:t>H</w:t></w:r></w:p>
                <w:p><w:pPr><w:rPr><w:lang w:eastAsia="zh-CN"/></w:rPr></w:pPr><w:r><w:t>F J</w:t></w:r></w:p>
                <w:p><w:pPr><w:wordWrap w:val="0"/><w:rPr><w:lang w:eastAsia="en-US"/></w:rPr></w:pPr>
                  <w:r><w:t>F ..................</w:t></w:r></w:p>
                <w:p><w:pPr><w:wordWrap w:val="0"/><w:rPr><w:lang w:eastAsia="ko-KR"/></w:rPr></w:pPr>
                  <w:r><w:t>F K</w:t></w:r></w:p>
                <w:p><w:pPr><w:wordWrap w:val="0"/><w:rPr><w:lang w:eastAsia="zh-TW"/></w:rPr></w:pPr>
                  <w:r><w:t>F&#160;N</w:t></w:r></w:p>
                """;
        var words = DocxDocument.open(docs.input(wordSpaces, "", rel("a", "settings", "settings.xml"),
                Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE, LATIN_STYLES));
        try (var file = docs.pdf(words)) {
            var x = positions(file);
            require(Math.abs(x.get("G") - x.get("Z") - 4.5f) < .05f && Math.abs(x.get("H") - x.get("G")) < .05f,
                    "中日文段落平衡词间空格时，跨 run 和同一 run 的空格都应按半字计算");
        }
        var grid = "<w:docGrid w:type=\"linesAndChars\" w:charSpace=\"8192\"/>";
        String pairs = """
                <w:p><w:r><w:rPr><w:kern w:val="18"/></w:rPr><w:t>AB</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:kern w:val="19"/><w:snapToGrid w:val="0"/></w:rPr><w:t>AC</w:t></w:r></w:p>
                """;
        var tracking = DocxDocument.open(docs.input(pairs, grid, "", Map.of()));
        try (var file = docs.pdf(tracking)) {
            var pos = positions(file);
            require(Math.abs(pos.get("B") - pos.get("C") - 2) < .06, "关闭字符网格后仍有额外间距");
        }
        for (int extra : List.of(2, -1)) {
            var mixedGrid = grid.replace("8192", Integer.toString(extra * 4096));
            var half = DocxDocument.open(docs.input(pairs, mixedGrid, rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8))));
            try (var file = docs.pdf(half)) {
                var pos = positions(file);
                require(Math.abs(pos.get("B") - pos.get("C") - extra * .5f) < .06, "半角平衡下的字符网格错误");
            }
        }
        // 东亚槽为 Times New Roman。即使数字本身只有半个 em，仍取整格增量。
        String digits = """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman"
                  w:eastAsia="Times New Roman"/><w:kern w:val="0"/><w:sz w:val="18"/>
                </w:rPr><w:t>02</w:t></w:r></w:p>
                """;
        for (String high : List.of("Times New Roman", "Arial")) {
            var latin = digits.replace("w:hAnsi=\"Times New Roman\"", "w:hAnsi=\"" + high + "\"");
            var westernGrid = DocxDocument.open(docs.input(latin, grid.replace("8192", "409"),
                    rel("a", "settings", "settings.xml"), Map.of("word/settings.xml", settings.getBytes(UTF_8))));
            try (var file = docs.pdf(westernGrid)) {
                var pos = positions(file);
                require(Math.abs(pos.get("2") - pos.get("0") - 4.6f) < .01f,
                        "西文字面误用半格网格 " + high + " " + pos);
            }
        }
        if (docs.hasFont("msmincho.ttc")) {
            var mincho = STYLES.replace("w:ascii=\"Calibri\"", "w:ascii=\"ＭＳ 明朝\" w:eastAsia=\"ＭＳ 明朝\"")
                    .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"20\"/><w:lang w:eastAsia=\"ja-JP\"/>");
            String label = """
                    <w:p><w:pPr><w:jc w:val="both"/><w:ind w:right="%d"/></w:pPr>
                      <w:r><w:rPr><w:rFonts w:ascii="ＭＳ Ｐ明朝" w:hAnsi="ＭＳ Ｐ明朝"/>
                      <w:sz w:val="16"/><w:w w:val="95"/></w:rPr><w:t>Academic Supervisor(main)</w:t></w:r></w:p>
                    """;
            // 正文宽 216 磅，缩进后可用 83.85 磅，刚好能借用词间空白。不足时仍须换行。
            for (int indent : new int[]{2643, 2668}) {
                try (var file = docs.pdf(DocxDocument.open(docs.modern(label.formatted(indent))))) {
                    var y = positions(file, true);
                    var x = positions(file);
                    boolean together = Math.abs(y.get("A") - y.get(")")) < .1f;
                    require(together == (indent == 2643)
                            && Math.abs(x.get("d") - x.get("A") - 11.90625f) < .02f,
                            "比例字宽的测量、绘制或窄行断点错误 " + indent + " " + x);
                }
            }
            String proportional = mincho.replace("ＭＳ 明朝", "ＭＳ Ｐ明朝")
                    .replace("</w:rPr>", "<w:kern w:val=\"2\"/></w:rPr>");
            String marks = "甲「，」『．』乙丙丁";
            try (var file = docs.pdf(DocxDocument.open(docs.input(para(marks), "", "", Map.of(), PAGE, proportional)))) {
                var x = positions(file);
                require(x.get("『") - x.get("」") > 4.9f && x.get("」") - x.get("，") > 6,
                        "比例字体的引号和逗号已是窄字形，不得再扣去半格 " + x);
            }
            checkMixedLine(docs, proportional, 15, 9080, marks, "甲", "乙", "丙");
            var ordinary = docs.input(pairs, grid, "", Map.of(), PAGE, mincho);
            try (var file = docs.pdf(DocxDocument.open(ordinary))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("C") - 2) < .06f,
                        "未启用全半角平衡时，明朝体的西文半角字也应使用整份网格增量 " + x);
            }
            String symbols = para("△□※文") + para("甲Ａ乙B丙");
            String symbolFace = mincho.replace("w:ascii=", "w:hAnsi=\"ＭＳ 明朝\" w:ascii=");
            checkMixedLine(docs, symbolFace, 15, 2278,
                    "甲" + "文".repeat(17) + "、○○" + "字".repeat(15) + "、○○乙丙", "甲", "乙", "丙");
            var sample = docs.input(symbols, grid, rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE, symbolFace);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var x = positions(file);
                require(Math.abs(x.get("文") - x.get("△") - 36) < .1, "日文全角符号未用整格 " + x);
                require(Math.abs(x.get("乙") - x.get("甲") - 24) < .1 && x.get("B") - x.get("乙") > 14,
                        "全角和半角拉丁字母混排间距混用 " + x);
            }
            String tight = """
                    <w:p><w:pPr><w:jc w:val="both"/><w:ind w:right="3020"/></w:pPr>
                    <w:r><w:t>一日。発表.</w:t></w:r></w:p>
                    """;
            var options = settings.replace("<w:compat>", "<w:characterSpacingControl w:val=\"compressPunctuation\"/><w:compat>");
            var page = docs.input(tight, grid, rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", options.getBytes(UTF_8)), PAGE, mincho);
            try (var file = docs.pdf(DocxDocument.open(page))) {
                var y = positions(file, true);
                require(Math.abs(y.get("一") - y.get(".")) < .15, "日文行尾的半角句号应先利用行内标点空白 " + y);
            }
        }
        String gridIndent = """
                <w:p><w:pPr><w:ind w:firstLineChars="100"/></w:pPr>
                  <w:r><w:t>L</w:t><w:br/><w:t>M</w:t></w:r></w:p>
                <w:p><w:pPr><w:snapToGrid w:val="0"/><w:ind w:firstLineChars="300"/></w:pPr>
                  <w:r><w:rPr><w:spacing w:val="-10"/></w:rPr><w:t>N</w:t><w:br/><w:t>O</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:firstLineChars="300"/></w:pPr>
                  <w:r><w:rPr><w:snapToGrid w:val="0"/></w:rPr><w:t>P</w:t><w:br/><w:t>Q</w:t></w:r></w:p>
                """;
        var indented = DocxDocument.open(docs.input(gridIndent, grid, "", Map.of()));
        try (var file = docs.pdf(indented)) {
            var x = positions(file);
            require(Math.abs(x.get("L") - x.get("M") - 11) < .05f, "字符缩进漏算了网格增量");
            require(Math.abs(x.get("N") - x.get("O") - 31.5f) < .05f
                    && Math.abs(x.get("P") - x.get("Q") - 33) < .05f, "段落行距或字符对齐开关干扰了首行缩进 " + x);
        }
        var snap = "<w:docGrid w:type=\"snapToChars\" w:charSpace=\"36864\"/>";
        String fixed = """
                <w:p><w:r>%s<w:t>i</w:t>%s</w:r><w:r><w:rPr><w:snapToGrid w:val="0"/></w:rPr><w:t>K</w:t></w:r></w:p>
                """;
        for (String hint : List.of("", "<w:t>\u200b</w:t>", "<w:softHyphen/>")) {
            try (var file = docs.pdf(DocxDocument.open(docs.input(fixed.formatted(hint, hint), snap, "", Map.of())))) {
                var pos = positions(file);
                require(pos.get("i") > 13 && Math.abs(pos.get("K") - 30) < .06,
                        "固定网格只给实际字位分配两侧留白 " + hint + pos);
            }
        }
    }
}

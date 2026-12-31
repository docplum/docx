package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.text.MixedLines.checkMixedLine;

/** 东亚禁则、标点挤压、混合断行与末行悬挂。 */
public record EastAsianBreakChecks(DocxFixtures docs) {
    public void run() throws IOException {
        punctuation();
    }

    private void koreanWrap() throws IOException {
        if (docs.hasFont("malgunsl.ttf")) {
            // 此字面没有“一”“日”，但有完整韩文。空段也要按所选字面的升降部留行间空白。
            String row = """
                    <w:p><w:pPr><w:spacing w:before="0" w:after="0" w:lineRule="auto" w:line="240"/>
                    %1$s</w:pPr><w:r>%1$s<w:t>%2$s</w:t></w:r></w:p>
                    """;
            String props = """
                    <w:rPr><w:rFonts w:ascii="Malgun Gothic Semilight" w:hAnsi="Malgun Gothic Semilight"
                        w:eastAsia="Malgun Gothic Semilight"/><w:sz w:val="36"/></w:rPr>
                    """;
            String body = row.formatted(props, "A") + row.formatted(props, "") + row.formatted(props, "B");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("B") - y.get("A") - 62.26) < .1,
                        "无汉字的韩文字面在空段和正文行采用了不同的行框 " + y);
            }
        }
        if (!docs.hasFont("batang.ttc")) return;
        String para = """
                <w:p><w:pPr><w:ind w:right="2640"/><w:autoSpaceDE w:val="0"/>%s</w:pPr><w:r>
                  <w:rPr><w:lang w:eastAsia="ko-KR"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                """;
        String any = "<w:wordWrap w:val=\"0\"/>";
        String settings = """
                <w:settings xmlns:w="%s"><w:noPunctuationKerning/><w:compat><w:useFELayout/>
                 <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
                </w:compat></w:settings>
                """.formatted(W);
        String styles = STYLES.replace("w:ascii=\"Calibri\"", "w:ascii=\"Arial\" w:eastAsia=\"Batang\"")
                .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"22\"/><w:lang w:eastAsia=\"ko-KR\"/>");
        String body = para.formatted("", "가나다라마 그림목차") + para.formatted(any, "바사아자차 건강관리")
                + para.formatted(any, "ELSEXX Application");
        for (String lang : List.of("ko-KR", "ja-JP")) {
            var input = docs.input(body, "", rel("config", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)),
                    PAGE.replace("h=\"2400\"", "h=\"4800\""), styles.replace("ko-KR", lang));
            var doc = DocxDocument.open(input);
            boolean korean = lang.equals("ko-KR");
            try (var file = docs.pdf(doc)) {
                var y = positions(file, true);
                require(y.get("그") > y.get("가") + 5 && Math.abs(y.get("건") - y.get("바")) < .1
                                && y.get("리") > y.get("건") + 5 && (y.get("A") > y.get("E") + 5) == korean,
                        "按词或音节换行、段首西文断词处理错误 " + lang + " " + y);
            }
        }
        if (docs.hasFont("malgun.ttf")) {
            // 10 磅的四个韩文字加一个普通空格约 43.5 磅。压紧词间隙后正文可留在 43 磅内，
            // 句点须从右边界悬挂。禁用悬挂、已有后文或空间不足，仍须整体移动末词。
            String sentence = """
                    <w:p><w:pPr><w:ind w:right="%d"/><w:jc w:val="both"/>%s</w:pPr>
                      <w:r><w:rPr><w:rFonts w:ascii="Malgun Gothic" w:hAnsi="Malgun Gothic" w:eastAsia="Malgun Gothic"/>
                        <w:sz w:val="20"/></w:rPr><w:t>여기 있다.%s</w:t></w:r></w:p>
                    """;
            String paragraphSettings = settings.replace("<w:compat>", "<w:characterSpacingControl w:val=\"doNotCompress\"/><w:compat>");
            for (String variant : List.of("hang", "off", "middle", "narrow")) {
                String value = sentence.formatted(variant.equals("narrow") ? 3480 : 3460,
                        variant.equals("off") ? "<w:overflowPunct w:val=\"0\"/>" : "", variant.equals("middle") ? " 다음" : "");
                var data = docs.input(value, "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", paragraphSettings.getBytes(UTF_8)), PAGE, styles);
                try (var file = docs.pdf(DocxDocument.open(data))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    boolean hang = variant.equals("hang");
                    require(y.get("있").equals(y.get(".")) && y.get("여").equals(y.get(".")) == hang
                                    && (!hang || Math.abs(x.get(".") - x.get("여") - 43) < .1f),
                            "韩文末词与悬挂句点的断点错误 " + variant + " " + x + " / " + y);
                }
            }
            String spaced = """
                    <w:p><w:r><w:rPr><w:rFonts w:eastAsia="%s"/><w:lang w:eastAsia="ko-KR"/>
                    <w:sz w:val="20"/><w:spacing w:val="20"/></w:rPr><w:t>가나一二</w:t></w:r></w:p>
                    """;
            String balance = "<w:balanceSingleByteDoubleByteWidth/>";
            for (String face : List.of("Malgun Gothic", "Batang")) {
                for (boolean enabled : new boolean[]{false, true}) {
                    var options = settings.replace("<w:compat>", "<w:compat>" + (enabled ? balance : ""));
                    // Malgun Gothic 的韩文音节即使占满一格也只取半份网格增量。汉字和 Batang 保留整份。
                    for (int grid : List.of(-1, 0, 1)) {
                        String section = grid == 0 ? PAGE : PAGE + "<w:docGrid w:type=\"linesAndChars\" w:linePitch=\"400\" w:charSpace=\""
                                + 4096 * grid + "\"/>";
                        var data = docs.input(spaced.formatted(face), "", rel("cfg", "settings", "settings.xml"),
                                Map.of("word/settings.xml", options.getBytes(UTF_8)), section, STYLES);
                        try (var file = docs.pdf(DocxDocument.open(data))) {
                            var x = positions(file);
                            float han = (enabled ? 12 : 11) + grid;
                            float hangul = enabled && face.equals("Malgun Gothic") ? 11 + grid / 2f : han;
                            require(Math.abs(x.get("나") - x.get("가") - hangul) < .05
                                            && Math.abs(x.get("二") - x.get("一") - han) < .05,
                                    "全半角平衡下韩语与汉字的附加字距错误 " + face + " " + enabled + "/" + grid + x);
                        }
                    }
                }
            }
            // 兼容模式和文档开关共同决定比例字面是否给韩文音节整份网格和两份字距。
            // 同字面的汉字与假名仍各取原份额。
            String fixed = "<w:displayHangulFixedWidth/>";
            String labels = spaced.formatted("Malgun Gothic").replace("가나一二", "가나一二あい")
                    .replace("w:spacing w:val=\"20\"", "w:spacing w:val=\"-22\"");
            String grid = PAGE + "<w:docGrid w:type=\"linesAndChars\" w:linePitch=\"400\" w:charSpace=\"4096\"/>";
            record Sample(int mode, String options, float hangul, float han, float kana) {}
            for (var sample : List.of(new Sample(14, balance + fixed, 8.8f, 8.8f, 9.4f),
                    new Sample(14, fixed, 9.9f, 9.9f, 9.9f), new Sample(14, balance, 9.4f, 8.8f, 9.4f),
                    new Sample(15, balance + fixed, 9.4f, 8.8f, 9.4f))) {
                String rules = settings.replace("w:val=\"15\"", "w:val=\"" + sample.mode() + "\"")
                        .replace("<w:compat>", "<w:compat>" + sample.options());
                var data = docs.input(labels, "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", rules.getBytes(UTF_8)), grid, STYLES);
                try (var file = docs.pdf(DocxDocument.open(data))) {
                    var x = positions(file);
                    require(Math.abs(x.get("나") - x.get("가") - sample.hangul()) < .05
                                    && Math.abs(x.get("二") - x.get("一") - sample.han()) < .05
                                    && Math.abs(x.get("い") - x.get("あ") - sample.kana()) < .05,
                            "韩文固定字宽对字距和网格的影响错误 " + sample + " " + x);
                }
            }

            // 东亚槽是 Times New Roman 且 ASCII 与高 ANSI 同字面时，旧版不再假设
            // 该 Malgun Gothic 音节来自固定宽的东亚字位。
            String english = spaced.formatted("Times New Roman").replace("<w:rFonts ",
                    "<w:rFonts w:ascii=\"Malgun Gothic\" w:hAnsi=\"Malgun Gothic\" ");
            String englishRules = settings.replace("w:val=\"15\"", "w:val=\"11\"")
                    .replace("<w:compat>", "<w:compat>" + balance + fixed);
            try (var file = docs.pdf(DocxDocument.open(docs.input(english, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", englishRules.getBytes(UTF_8)), PAGE, STYLES)))) {
                var x = positions(file);
                require(Math.abs(x.get("나") - x.get("가") - 11) < .05,
                        "单一西文字面误用固定韩文字距 " + x);
            }
            // 9 磅十个字，字距 -3 缇。兼容选项改变字距份额，网格另按半格向下取整。
            // 同样的拉丁语言标记不能改写韩文音节的字距。
            record Limit(int mode, int gridUnits, int width, boolean exact) {}
            for (var sample : List.of(new Limit(11, 0, 1740, false), new Limit(11, 409, 1760, true),
                    new Limit(11, 410, 1760, false), new Limit(15, -409, 1760, false))) {
                String rules = settings.replace("w:val=\"15\"", "w:val=\"" + sample.mode() + "\"")
                        .replace("<w:compat>", "<w:compat>" + balance + fixed);
                String section = sample.gridUnits() == 0 ? PAGE : grid.replace("4096", Integer.toString(sample.gridUnits()));
                for (int delta : List.of(-1, 0, 1)) {
                    String line = """
                            <w:p><w:pPr><w:wordWrap w:val="0"/><w:adjustRightInd w:val="0"/>
                              <w:ind w:right="%d"/></w:pPr><w:r><w:rPr><w:rFonts w:eastAsia="Malgun Gothic"/>
                              <w:spacing w:val="-3"/><w:sz w:val="18"/><w:lang w:eastAsia="en-US"/>
                            </w:rPr><w:t>가나다라마바사아자차</w:t></w:r></w:p>
                            """.formatted(4320 - sample.width() - delta);
                    var data = docs.input(line, "", rel("cfg", "settings", "settings.xml"),
                            Map.of("word/settings.xml", rules.getBytes(UTF_8)), section, STYLES);
                    try (var file = docs.pdf(DocxDocument.open(data))) {
                        var y = positions(file, true);
                        boolean fits = delta > 0 || delta == 0 && sample.exact();
                        require(y.get("가").equals(y.get("차")) == fits,
                                "显式字距和半格网格的换行边界错误 " + sample + "/" + delta + y);
                    }
                }
            }
        }
        // 未声明段落或文档语言。90 磅的行可容下 ELAPSE 和 Applicati。
        String western = """
                <w:p><w:pPr><w:ind w:right="2520"/><w:wordWrap w:val="0"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="Arial"/><w:sz w:val="22"/>
                  <w:lang w:val="en-US" w:eastAsia="ko-KR"/></w:rPr><w:t>ELAPSE Application</w:t></w:r></w:p>
                """;
        String plain = "<w:styles xmlns:w=\"" + W + "\"/>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(western, "", "", Map.of(), PAGE, plain)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("i") - y.get("E")) < .1 && y.get("n") > y.get("E") + 5,
                    "纯西文没有按字符换行 " + y);
        }
    }

    private void mixedBreaks(String styles, String rules) throws IOException {
        String legacy = rules.replace("w:val=\"15\"", "w:val=\"14\"");
        String mixed = """
                <w:p><w:pPr><w:jc w:val="both"/><w:spacing w:line="540" w:lineRule="exact"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:hint="eastAsia" w:eastAsia="ＭＳ 明朝" w:ascii="ＭＳ 明朝"/>
                <w:kern w:val="2"/><w:sz w:val="%d"/><w:lang w:eastAsia="%s"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                """;
        // 同样四个逗号，网格缩小和扩大时都按实际字位衡量可借宽度。
        String gridRules = rules.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/><w:useFELayout/>");
        String gridLine = mixed.formatted(21, "ja-JP", "東西南北".repeat(4) + "，" + "春夏秋冬".repeat(4)
                + "，甲乙丙丁第21条，第23条，第26条から第28条に")
                .replace("<w:pPr>", "<w:pPr><w:autoSpaceDE w:val=\"0\"/><w:autoSpaceDN w:val=\"0\"/><w:adjustRightInd w:val=\"0\"/>");
        // 比例字面的圆圈与假名只有半格增量。六个全宽字形在 ±1 磅网格下占 77/67 磅。
        if (docs.hasFont("msgothic.ttc")) {
            for (boolean proportional : List.of(true, false)) for (int extra : List.of(-4096, 0, 4096)) {
                String family = proportional ? "ＭＳ Ｐゴシック" : "ＭＳ ゴシック";
                String row = mixed.formatted(24, "ja-JP", "○空の見本例").replace("ＭＳ 明朝", family);
                if (extra == 0) row = row.replace("<w:kern", "<w:spacing w:val=\"10\"/><w:kern");
                int width = 1440 + (extra < 0 ? -1 : 1) * (proportional ? 100 : 120);
                for (int shift : List.of(-1, 0, 1)) {
                    String section = PAGE.replace("4800", Integer.toString(width + 480 + shift))
                            + "<w:docGrid w:type=\"linesAndChars\" w:linePitch=\"388\" w:charSpace=\"" + extra + "\"/>";
                    var sample = docs.input(row, "", rel("a", "settings", "settings.xml"),
                            Map.of("word/settings.xml", gridRules.getBytes(UTF_8)), section, styles);
                    try (var file = docs.pdf(DocxDocument.open(sample))) {
                        var y = positions(file, true);
                        require(y.get("○").equals(y.get("例")) == (shift >= 0),
                                "全半角平衡的字符网格与字距边界不符 " + family + extra + "/" + shift + y);
                    }
                }
            }
        }
        // 全半角平衡后，43 个全格比 9064 缇多 0.000684 磅。断行和定稿均应识别这次半格悬挂。
        for (int extra : List.of(162, 163, 164)) for (int shift : List.of(-1, 0, 1)) {
            String section = PAGE.replace("4800", Integer.toString(9064 + 480 + shift))
                    + "<w:docGrid w:type=\"linesAndChars\" w:linePitch=\"416\" w:charSpace=\"" + extra + "\"/>";
            String line = mixed.formatted(21, "ja-JP", "漢".repeat(42) + "、仮名");
            for (boolean hang : List.of(true, false)) {
                String row = hang ? line : line.replace("<w:pPr>", "<w:pPr><w:overflowPunct w:val=\"0\"/>");
                var sample = docs.input(row, "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", gridRules.getBytes(UTF_8)), section, styles);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    float expected = hang && shift <= 0 ? 447.85f : 442.60f;
                    require(Math.abs(x.get("、") - x.get("仮") - expected) < .15f
                                    && Math.abs(y.get("、") - y.get("漢")) < .1f && y.get("仮") > y.get("漢"),
                            "网格临界位置的顿号悬挂 " + extra + "/" + shift + "/" + hang + x + y);
                }
            }
        }
        record GridBoundary(int extra, int width) {}
        for (var edge : List.of(new GridBoundary(-4915, 10099), new GridBoundary(0, 11402),
                new GridBoundary(4915, 12705))) for (int shift : List.of(-1, 0)) {
            String section = PAGE.replace("4800", Integer.toString(edge.width() + 480 + shift))
                    + "<w:docGrid w:type=\"linesAndChars\" w:linePitch=\"386\" w:charSpace=\"" + edge.extra() + "\"/>";
            var sample = docs.input(gridLine, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", gridRules.getBytes(UTF_8)), section, styles);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require((Math.abs(y.get("に") - y.get("甲")) < .1) == (shift == 0),
                        "标点可缩量应与全角网格字位一致 " + edge + shift + y);
            }
        }
        // 平衡全半角后，半角符号和全角字之间保留一次拉伸机会。临界宽度相差一个 twip。
        String gapRules = rules.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/><w:useFELayout/>");
        for (String prefix : List.of(")　", "]甲", "1　")) for (int width : List.of(8084, 8085)) {
            String content = mixed.formatted(21, "ja-JP", prefix + "第18条又は第19条" + "東西南北".repeat(6) + "春夏秋終。");
            var sample = docs.input(content, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", gapRules.getBytes(UTF_8)), PAGE.replace("4800", Integer.toString(width + 480)), styles);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require((Math.abs(y.get("終") - y.get("東")) < .1) == (width == 8085),
                        "日文半角符号后的全角字符应有正常字间距 " + prefix + width + y);
            }
        }
        // Word 读入带符号行高。负的自动或最小行距按固定行距，负的固定行距按最小行距。
        record SignedLine(String type, int value, float step) {}
        for (var spec : List.of(new SignedLine("auto", -348, 17.4f), new SignedLine("atLeast", -240, 12),
                new SignedLine("exact", -240, 19.3f), new SignedLine("exact", 240, 12),
                new SignedLine("auto", 240, 19.3f), new SignedLine("auto", -540, 27))) {
            String content = mixed.formatted(21, "ja-JP", "甲</w:t><w:br/><w:t>乙")
                    .replace("w:line=\"540\"", "w:line=\"" + spec.value() + "\"")
                    .replace("w:lineRule=\"exact\"", "w:lineRule=\"" + spec.type() + "\"");
            String section = PAGE + "<w:docGrid w:type=\"lines\" w:linePitch=\"386\"/>";
            var sample = docs.input(content, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", rules.getBytes(UTF_8)), section, styles);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require(Math.abs(y.get("乙") - y.get("甲") - spec.step()) < .1,
                        "正负行高应与文档网格共同确定基线 " + spec + y);
            }
        }
        for (String config : List.of(legacy, rules)) for (String language : List.of("zh-CN", "ja-JP", "zh-TW")) {
            String range = mixed.formatted(36, language, "境更加可见可感可得。《济南都市圈发展规划（2024—2030年）》獲批實施。");
            var doc = docs.input(range, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE.replace("4800", "8380"), styles);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                boolean beforeDash = config.equals(legacy) && !language.equals("zh-TW");
                require((Math.abs(y.get("（") - y.get("境")) < .1) == beforeDash
                        && Math.abs(y.get("—") - y.get("年")) < .1,
                        "年份范围断点应遵循文字的语言、字体槽与兼容模式 " + language + y);
            }
        }
        for (String mark : List.of("（", "・")) {
            String phrase = mixed.formatted(24, "ja-JP", "甲".repeat(10) + "、乙1" + mark + "丙丁新增完")
                    .replace("<w:pPr>", "<w:pPr><w:autoSpaceDN w:val=\"0\"/>");
            for (String config : List.of(legacy, rules)) {
                var doc = docs.input(phrase, "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE.replace("4800", "4260"), styles);
                try (var file = docs.pdf(DocxDocument.open(doc))) {
                    var y = positions(file, true);
                    require((Math.abs(y.get("新") - y.get("丁")) < .1) == config.equals(rules),
                            "两端对齐的半角数字后应按兼容模式利用左括号或中点的左侧空白 " + mark + y);
                }
            }
        }
        // 旧版简中居中表头，行尾右括号让出半格后仍需压缩西文两侧的括号。西文字宽不变。
        String caption = mixed.formatted(24, "zh-CN", "甲）AB（乙丙）").replace("w:val=\"both\"", "w:val=\"center\"");
        String cell = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/><w:tblCellMar>
                <w:left w:w="108" w:type="dxa"/><w:right w:w="108" w:type="dxa"/>
                </w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="%d"/></w:tblGrid>
                <w:tr><w:tc>%s</w:tc></w:tr></w:tbl>
                """;
        record Heading(String settings, String content, int width, boolean fits) {}
        for (var h : List.of(new Heading(legacy, caption, 1560, true), new Heading(legacy, caption, 1520, false),
                new Heading(legacy.replace("compressPunctuation", "doNotCompress"), caption, 1560, false),
                new Heading(legacy, caption.replace("zh-CN", "ja-JP"), 1560, false),
                new Heading(rules, caption, 1560, false))) {
            var doc = docs.input(cell.formatted(h.width(), h.content()), "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", h.settings().getBytes(UTF_8)), PAGE, styles.replace("ja-JP", "zh-CN"));
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                var x = positions(file);
                require((Math.abs(y.get("甲") - y.get("丙")) < .1) == h.fits()
                        && Math.abs(x.get("B") - x.get("A") - 6) < .1
                        && (!h.fits() || x.get("A") - x.get("甲") < 19 && x.get("（") - x.get("B") < 1),
                        "表头标点压缩应尊重兼容模式、语言、开关和可用列宽 " + x + " " + y);
            }
        }
        // 甲+（乙丙自然宽 54 磅。旧版简中只压左括号的半格留白，保持西文字宽，禁压时仍要换行。
        String operator = mixed.formatted(24, "zh-CN", "甲+（乙丙");
        for (var h : List.of(new Heading(legacy, operator, 1440, true), new Heading(legacy, operator, 1439, false),
                new Heading(legacy, operator.replace("both", "left"), 1480, true),
                new Heading(legacy.replace("compressPunctuation", "doNotCompress"), operator, 1480, false))) {
            var sample = docs.input(h.content(), "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", h.settings().getBytes(UTF_8)),
                    PAGE.replace("4800", Integer.toString(h.width())), styles.replace("ja-JP", "zh-CN"));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                var x = positions(file);
                require((Math.abs(y.get("甲") - y.get("丙")) < .1) == h.fits()
                                && (!h.fits() || Math.abs(x.get("乙") - x.get("+") - (h.width() / 20f - 60)) < .1),
                        "简中左括号应按可借半格及压缩开关处理西文前邻 " + h.width() + " " + y + " " + x);
            }
        }
        // 10 磅明朝体，甲乙：占 30 磅，八个下划线占 40 磅。旧版中文可借用冒号的半格。
        String form = mixed.formatted(20, "zh-CN", "甲乙：________");
        for (String align : List.of("both", "right")) {
            for (var h : List.of(new Heading(legacy, form, 1820, true), new Heading(legacy, form, 1760, false),
                    new Heading(legacy.replace("compressPunctuation", "doNotCompress"), form, 1820, false),
                    new Heading(rules, form, 1820, align.equals("both")))) {
                var doc = docs.input(h.content().replace("w:val=\"both\"", "w:val=\"" + align + "\""), "",
                        rel("a", "settings", "settings.xml"), Map.of("word/settings.xml", h.settings().getBytes(UTF_8)),
                        PAGE.replace("4800", Integer.toString(h.width())), styles.replace("ja-JP", "zh-CN"));
                try (var file = docs.pdf(DocxDocument.open(doc))) {
                    var y = positions(file, true);
                    require((Math.abs(y.get("甲") - y.get("_")) < .1) == h.fits(),
                            "中文填写线应按对齐、兼容模式与压缩开关借用标点留白 " + align + " " + h.width() + y);
                }
            }
        }
        // 标点两侧填写空格保持半格。旧版中文可借三处标点的留白，现代左对齐和禁压仍换行。
        String balancedFields = legacy.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/><w:useFELayout/>");
        String newerFields = rules.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/><w:useFELayout/>");
        // 净宽 38.5 磅。旧版日文居中时可压缩西文与日文之间的自动间距，关闭压缩仍应换行。
        String fax = mixed.formatted(21, "ja-JP", "FAX送信").replace("w:val=\"both\"", "w:val=\"center\"");
        for (String config : List.of(balancedFields, balancedFields.replace("compressPunctuation", "doNotCompress"), newerFields)) {
            var doc = docs.input(fax, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE.replace("4800", "1250"), styles);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                require((Math.abs(y.get("F") - y.get("信")) < .1) == config.equals(balancedFields),
                        "日文居中混排未按兼容模式和压缩开关处理自动间距 " + config + y);
            }
        }
        // 日文平衡字距先把 0.3 磅取到 1/4096 磅，再加倍。净宽恰好 4 或 2.5 格时仍差一点。
        for (String value : List.of("甲、乙丙。", "甲乙：", "甲乙：丙", "甲、乙丙　")) {
            boolean tail = value.endsWith("　");
            int edge = tail ? 954 : value.endsWith("。") ? 848 : 530;
            String sample = mixed.formatted(20, "ja-JP", value)
                    .replace("<w:pPr>", "<w:pPr><w:wordWrap w:val=\"0\"/><w:overflowPunct w:val=\"0\"/>")
                    .replace("<w:rPr>", "<w:rPr><w:spacing w:val=\"6\"/>")
                    .replace("<w:t>", "<w:t xml:space=\"preserve\">");
            for (int extra : new int[]{0, 1}) {
                var doc = docs.input(sample + para("Z"), "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", balancedFields.getBytes(UTF_8)),
                        PAGE.replace("4800", Integer.toString(480 + edge + extra)), styles);
                try (var file = docs.pdf(DocxDocument.open(doc))) {
                    var y = positions(file, true);
                    boolean fits = tail ? y.get("Z") - y.get("甲") < 30
                            : Math.abs(y.get("甲") - y.get(value.endsWith("。") ? "。" : "：")) < .1;
                    require(fits == (extra == 1 && !value.endsWith("丙")),
                            "日文字距、居中标点或尾空格临界断行错误 " + value + extra + y);
                }
            }
        }
        String tags = mixed.formatted(20, "zh-CN", "甲：   （乙）  年  日").replace("w:val=\"both\"", "w:val=\"left\"");
        for (var h : List.of(new Heading(balancedFields, tags, 2380, true),
                new Heading(balancedFields, tags.replace("zh-CN", "zh-TW"), 2380, true),
                new Heading(newerFields, tags, 2380, false),
                new Heading(balancedFields.replace("compressPunctuation", "doNotCompress"), tags, 2380, false))) {
            String lang = h.content().contains("zh-TW") ? "zh-TW" : "zh-CN";
            var sample = docs.input(h.content(), "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", h.settings().getBytes(UTF_8)), PAGE.replace("4800", "2380"),
                    styles.replace("ja-JP", lang));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require((Math.abs(y.get("甲") - y.get("日")) < .1) == h.fits(),
                        "中文填写空格应能借三处标点的留白 " + lang + y);
            }
        }
        // 平衡后的普通空格保持半格进宽。Word 实测净宽 78 磅及两侧一缇均需换行，79 磅可借标点收紧。
        String padded = mixed.formatted(20, "zh-CN", "甲：   年  日   ")
                .replace("<w:pPr>", "<w:pPr><w:wordWrap w:val=\"0\"/>")
                .replace("<w:t>", "<w:t xml:space=\"preserve\">");
        for (var h : List.of(new Heading(newerFields, padded, 2060, true),
                new Heading(newerFields, padded, 2041, false),
                new Heading(newerFields, padded, 2040, false),
                new Heading(newerFields, padded, 2039, false),
                new Heading(newerFields, padded.replace("：", "字"), 2060, false),
                new Heading(newerFields, padded, 1940, false),
                new Heading(newerFields, padded.replace("：", "字"), 2040, false))) {
            var sample = docs.input(h.content() + para("Z"), "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", h.settings().getBytes(UTF_8)),
                    PAGE.replace("4800", Integer.toString(h.width())), styles.replace("ja-JP", "zh-CN"));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require((y.get("Z") - y.get("甲") < 25) == h.fits(),
                        "半格尾空格应受标点可借宽度限制 " + h.width() + y);
            }
        }
        // 符号可能在书签另一侧。以符号自身的 eastAsia 提示判断是否应平衡前一个 run 的空格。
        String spaceFonts = styles.replace("w:ascii=\"ＭＳ 明朝\"", "w:ascii=\"Times New Roman\" w:hAnsi=\"Times New Roman\"");
        String spaceRules = rules.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/><w:useFELayout/>");
        for (boolean east : List.of(true, false)) {
            String hint = "<w:rPr><w:rFonts w:hint=\"eastAsia\"/></w:rPr>";
            String body = "<w:p><w:r>" + (east ? "" : hint) + "<w:t xml:space=\"preserve\">. </w:t></w:r>"
                    + "<w:bookmarkStart w:id=\"7\" w:name=\"sym\"/><w:bookmarkEnd w:id=\"7\"/>"
                    + "<w:r>" + (east ? hint : "") + "<w:t>○</w:t></w:r></w:p>";
            var sample = docs.input(body, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", spaceRules.getBytes(UTF_8)), PAGE, spaceFonts);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var x = positions(file);
                require(Math.abs(x.get("○") - x.get(".") - (east ? 7.5f : 5)) < .1,
                        "跨 run 的空格平衡应使用相邻符号的字体槽 " + east + x);
            }
        }
        // 10.5 磅等宽日文字体，正文宽 4461 缇。切换兼容选项时 Word 的断点相差 1 缇。
        // 末尾的短横本身就超出可用宽度，前面的顿号和数字间距收紧后可以放下完整编号。
        String label = mixed.formatted(21, "ja-JP", "甲".repeat(9) + "62" + "乙".repeat(11)
                + "、" + "丙".repeat(13) + "表1-3次");
        for (String config : List.of(legacy, legacy.replace("compressPunctuation", "doNotCompress"))) {
            var doc = docs.input(label, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE.replace("4800", "8350"), styles);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                require((Math.abs(y.get("表") - y.get("3")) < .1) == config.equals(legacy)
                        && Math.abs(y.get("-") - y.get("3")) < .1 && y.get("次") > y.get("表"),
                        "编号中间的连字符不应提前中止标点压缩 " + y);
            }
        }
        String rate = mixed.formatted(21, "ja-JP", "点の30日以上の再入院率を17.4％以下、退院後365日現在完");
        for (boolean balance : List.of(true, false)) {
            String config = balance ? rules.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/>") : rules;
            var doc = docs.input(rate, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE.replace("4800", "4941"), styles);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                require((y.get("後") > y.get("退") + 5) == balance && y.get("6") > y.get("退") + 5,
                        "混排百分比的全半角平衡没有参与断行 " + balance + y);
            }
        }
        if (docs.hasFont("times.ttf")) {
            String blanks = """
                    <w:p><w:r><w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman"
                      w:eastAsia="Times New Roman"/><w:sz w:val="22"/></w:rPr><w:t>0    A</w:t></w:r></w:p>
                    <w:p><w:r><w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman"
                      w:eastAsia="ＭＳ 明朝"/><w:sz w:val="22"/></w:rPr><w:t>1    B</w:t></w:r></w:p>
                    """;
            String configBlanks = rules.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/>");
            try (var file = docs.pdf(DocxDocument.open(docs.input(blanks, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", configBlanks.getBytes(UTF_8)), PAGE, styles)))) {
                var x = positions(file);
                // 11 磅 Times New Roman 的平均字宽为 821/2048 em。配明朝体时仍按半格。
                require(Math.abs(x.get("A") - x.get("0") - 23.14f) < .04f
                                && Math.abs(x.get("B") - x.get("1") - 27.5f) < .04f,
                        "全半角平衡没有区分单一西文字体与东亚字体组合 " + x);
            }
            String note = mixed.formatted(21, "zh-CN", "甲（" + "乙".repeat(10) + "）Has the examZ but")
                    .replace("w:ascii=\"ＭＳ 明朝\"", "w:ascii=\"Times New Roman\"")
                    .replace("w:val=\"both\"", "w:val=\"left\"");
            for (String config : List.of(legacy, legacy.replace("compressPunctuation", "doNotCompress"))) {
                var doc = docs.input(note, "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE.replace("4800", "4330"),
                        styles.replace("ja-JP", "zh-CN"));
                try (var file = docs.pdf(DocxDocument.open(doc))) {
                    var y = positions(file, true);
                    require((Math.abs(y.get("甲") - y.get("Z")) < .1) == config.equals(legacy)
                            && y.get("b") > y.get("甲"), "旧版中文左对齐段落的右括号在西文前应能压缩 " + y);
                }
            }
            // 10 磅 Times New Roman 数字，1 磅字距。Word 在此字体下测得的两组实际起点差。
            String digits = mixed.formatted(20, "zh-TW", "1甲2乙")
                    .replace("w:ascii=\"ＭＳ 明朝\"", "w:ascii=\"Times New Roman\"")
                    .replace("<w:kern", "<w:spacing w:val=\"20\"/><w:kern");
            for (boolean balanced : List.of(true, false)) {
                String config = balanced ? rules.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/>") : rules;
                var doc = docs.input(digits, "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE, styles);
                try (var file = docs.pdf(DocxDocument.open(doc))) {
                    var x = positions(file);
                    require(Math.abs(x.get("甲") - x.get("1") - (balanced ? 9 : 8.25)) < .05
                                    && Math.abs(x.get("2") - x.get("甲") - (balanced ? 15 : 13.75)) < .05,
                            "全半角平衡与西文字体的平均字宽应分别影响数字前后的混排间距 " + balanced + x);
                }
            }
        }
        String date = mixed.formatted(32, "ja-JP", "甲，乙，丙丁戊己庚辛12月新增資料");
        for (boolean auto : List.of(true, false)) for (boolean fits : List.of(true, false)) {
            String phrase = auto ? date : date.replace("<w:pPr>", "<w:pPr><w:autoSpaceDN w:val=\"0\"/>");
            // 16 磅全角、8 磅数字。自动间距开启时 194.25 磅刚好容纳“月”，关闭时为 188.25 磅。
            int width = (auto ? 4365 : 4245) - (fits ? 0 : 40);
            var doc = docs.input(phrase, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", legacy.getBytes(UTF_8)), PAGE.replace("4800", Integer.toString(width)), styles);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                require((Math.abs(y.get("月") - y.get("2")) < .1) == fits && y.get("新") > y.get("2"),
                        "日文日期的半角数字及自动间距影响行末借位 " + auto + y);
            }
        }
        for (boolean alternate : List.of(true, false)) {
            String config = alternate ? legacy.replace("<w:compat>", "<w:compat><w:useAltKinsokuLineBreakRules/>") : legacy;
            String phrases = mixed.formatted(32, "zh-CN", "甲，乙，三1四2丁中中中中中中中中中中中中中终、新增信息资料。");
            var doc = docs.input(phrases, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE.replace("4800", "7805"), styles);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                require(Math.abs(x.get("、") - (alternate ? 370.25 : 362.25)) < .2,
                        "简中旧版行末顿号的悬挂与压缩顺序有误 " + alternate + x);
            }
        }
    }

    private void mixedIdentifier() throws IOException {
        String identifier = """
                <w:p><w:pPr><w:jc w:val="both"/></w:pPr><w:r><w:t>（GB/T 7713.2-2022）、《文摘编写规则》（GB/T 6447）、《学术出版规范注释》（CY</w:t></w:r>
                <w:r><w:rPr><w:rFonts w:hint="eastAsia"/></w:rPr><w:t>/</w:t></w:r>
                <w:r><w:t>T 121-2015）后</w:t></w:r></w:p>
                """;
        String mixedFonts = STYLES.replace("w:ascii=\"Calibri\"",
                "w:ascii=\"Times New Roman\" w:hAnsi=\"Times New Roman\" w:eastAsia=\"宋体\"")
                .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"24\"/><w:kern w:val=\"2\"/><w:lang w:eastAsia=\"zh-CN\"/>");
        for (boolean squeeze : List.of(true, false)) {
            String options = """
                    <w:settings xmlns:w="%s"><w:characterSpacingControl w:val="%s"/>
                    <w:compat><w:balanceSingleByteDoubleByteWidth/><w:useFELayout/>
                    <w:compatSetting w:name="compatibilityMode" w:val="14" w:uri="http://schemas.microsoft.com/office/word"/>
                    </w:compat></w:settings>
                    """.formatted(W, squeeze ? "compressPunctuation" : "doNotCompress");
            var source = docs.input(identifier, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", options.getBytes(UTF_8)), PAGE.replace("4800", "8786"), mixedFonts);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                require((Math.abs(y.get("文") - y.get("T")) < .1f) == squeeze
                                && y.get("后") > y.get("文"),
                        "跨格式的字母斜杠组合应保留此前标点的压缩空间，并尊重禁用压缩的设置 " + y);
            }
        }
    }

    private void englishLineBreaks(String cn) throws IOException {
        String english = cn.replace("zh-CN", "en-US").replace("w:val=\"20\"", "w:val=\"24\"");
        String quotes = """
                <w:p><w:pPr><w:ind w:right="%d"/><w:jc w:val="both"/></w:pPr>
                <w:r><w:t>甲乙丙丁戊（庚辛’子丑</w:t></w:r></w:p>
                """;
        for (int mode : new int[]{14, 15}) {
            var config = """
                    <w:settings xmlns:w="%s"><w:characterSpacingControl w:val="compressPunctuation"/>
                    <w:compat><w:balanceSingleByteDoubleByteWidth/><w:useFELayout/>
                    <w:compatSetting w:name="compatibilityMode" w:val="%d" w:uri="http://schemas.microsoft.com/office/word"/>
                    </w:compat></w:settings>
                    """.formatted(W, mode);
            String blank = quotes.formatted((216 - 43) * 20).replace("甲乙丙丁戊（庚辛’子丑", "A B ………");
            var form = docs.input(blank, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE, english);
            try (var file = docs.pdf(DocxDocument.open(form))) {
                String lines = new PDFTextStripper().getText(file).strip();
                require(lines.endsWith("………") && lines.lines().count() == 2,
                        "西文填空用的连续省略号应整体换行 " + mode + lines);
            }
            // 跨 run 的填空线与提示语。普通空格、明示逐字断行和东亚字体槽保留各自的断点。
            String latin = STYLES.replace("Calibri", "Arial").replace("w:val=\"18\"", "w:val=\"22\"");
            for (String variant : List.of("(date)", "[date]", "{date}", "&lt;date&gt;", "/100%", "100%", " (date)", "any", "east")) {
                boolean any = variant.equals("any"), east = variant.equals("east");
                String prompt = """
                        <w:p><w:pPr>%s<w:ind w:right="2640"/></w:pPr>
                        <w:r><w:rPr><w:rFonts w:eastAsia="Arial"%s/></w:rPr><w:t>AAAA …………</w:t></w:r>
                        <w:r><w:t xml:space="preserve">%s</w:t></w:r></w:p>
                        """.formatted(any ? "<w:wordWrap w:val=\"0\"/>" : "",
                        east ? " w:hint=\"eastAsia\"" : "", any || east ? "(date)" : variant);
                var sample = docs.input(prompt, "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE, latin);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    boolean together = !any && !east && !variant.startsWith(" ");
                    require((y.get("…") > y.get("A") + 8) == together && y.get(variant.contains("100") ? "%" : "e") > y.get("A") + 8,
                            "西文省略号与提示语断行有误 " + mode + " " + variant + " " + y);
                }
            }
            String dots = """
                    <w:p><w:pPr><w:jc w:val="both"/></w:pPr>
                    <w:r><w:t>X……… Y</w:t><w:br/><w:t>Z</w:t></w:r></w:p>
                    """;
            try (var file = docs.pdf(DocxDocument.open(docs.input(dots, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE, STYLES)))) {
                var x = positions(file);
                require(x.get("…") - x.get("X") < 30 && x.get("Y") > 210,
                        "西文两端对齐应拉开词间空格并保持填写线连续 " + mode + x);
            }
            String label = quotes.formatted((216 - 86) * 20)
                    .replace("甲乙丙丁戊（庚辛’子丑", "OK “New Zeeland”]&gt;&gt; ok");
            var west = STYLES.replace("<w:sz w:val=\"18\"/>",
                    "<w:sz w:val=\"22\"/><w:lang w:val=\"en-US\" w:eastAsia=\"en-US\"/>");
            var tableText = docs.input(label, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE, west);
            try (var file = docs.pdf(DocxDocument.open(tableText))) {
                String[] lines = new PDFTextStripper().getText(file).strip().split("\\R");
                require(lines.length == 2 && lines[0].stripTrailing().endsWith("“New") && lines[1].contains("Zeeland”]>>"),
                        "西文引号与右括号不能在词尾拆分 " + mode + List.of(lines));
            }
            for (int width : new int[]{101, 102}) {
                var sample = docs.input(quotes.formatted((216 - width) * 20), "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE, english);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("甲") - y.get("辛")) < .1f && y.get("子") > y.get("辛")
                                    && (Math.abs(y.get("辛") - y.get("’")) < .1f) == (width == 102),
                            "英文区域设置下应先压缩开括号空白，右引号可以另起行 " + mode + y);
                }
            }
        }
    }

    private void mixedChineseWidths(String cn, String config) throws IOException {
        var names = docs.fontNames();
        if (!names.contains("mingliu.ttc")) return;
        String tw = cn.replace("宋体", "新細明體").replace("zh-CN", "zh-TW").replace("w:val=\"20\"", "w:val=\"22\"");
        String en = tw.replace("zh-TW", "en-US").replace("新細明體", "Times New Roman")
                .replace("eastAsia=\"Times New Roman\"", "eastAsia=\"新細明體\"");
        String settings = config.replace("<w:compat>", "<w:compat><w:useFELayout/>");
        // 总空格数相同，只有行尾可舍去的空白不同。Word 同一宽度会选相反断点。
        String fields = "甲甲甲(乙乙乙)%s乙(丙丙)%s庚";
        record Trial(String text, String style, int mode, int width, boolean fits) {}
        for (var t : List.of(new Trial(fields.formatted(" ".repeat(10), " ".repeat(7)), tw, 15, 3223, true),
                new Trial(fields.formatted(" ".repeat(15), "  "), tw, 15, 3223, false),
                new Trial("甲甲10乙乙乙乙12庚", en, 15, 2115, true),
                new Trial("甲甲10乙乙乙乙12庚", en, 14, 2115, false))) {
            if (t.style().equals(en) && !names.contains("times.ttf")) continue;
            String p = """
                    <w:p><w:pPr><w:autoSpaceDN/><w:jc w:val="both"/></w:pPr>
                      <w:r><w:t xml:space="preserve">%s</w:t></w:r></w:p>""".formatted(t.text());
            var xml = settings.replace("w:val=\"15\"", "w:val=\"" + t.mode() + "\"");
            var doc = docs.input(p, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", xml.getBytes(UTF_8)), PAGE.replace("4800", Integer.toString(t.width() + 480)), t.style());
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                require((Math.abs(y.get("甲") - y.get("庚")) < .1) == t.fits(),
                        "混排断行按实有的自动间距与上个断点可裁空白计算 " + t.mode() + " " + t.text() + " " + y);
            }
        }
    }

    private void chineseFields(String cn, String config) throws IOException {
        String blank = config.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/><w:useFELayout/>");
        String rules = blank.replace("doNotCompress", "compressPunctuation");
        String numbering = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0">
                  <w:start w:val="1"/><w:numFmt w:val="decimal"/><w:suff w:val="nothing"/><w:lvlText w:val="（%%1）"/>
                </w:lvl></w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num></w:numbering>""".formatted(W);
        String paragraph = """
                <w:p><w:pPr>%s<w:kinsoku/><w:wordWrap/><w:overflowPunct w:val="%d"/><w:jc w:val="both"/></w:pPr>
                <w:r><w:t xml:space="preserve">%s</w:t></w:r></w:p>""";
        String label = paragraph.formatted("", 0, "甲".repeat(15) + "（乙乙）:" + " ".repeat(20) + ",丙 1111 丁 1  庚  11己己己己己己己");
        String list = paragraph.formatted("<w:numPr><w:numId w:val=\"1\"/></w:numPr><w:ind w:firstLine=\"640\"/>", 1,
                "甲".repeat(8) + "；（2）" + "乙".repeat(10) + "庚；（3）丙丙丙丙；（4）丁丁丁");
        String slash = paragraph.formatted("", 0, "甲甲甲）/（乙乙乙    丙丙丙丙）/（丁丁丁丁丁/戊戊戊庚辛壬）");
        String small = cn.replace("w:val=\"20\"", "w:val=\"24\"");
        String large = cn.replace("w:val=\"20\"", "w:val=\"32\"");
        String kern = large.replace("<w:sz ", "<w:kern w:val=\"2\"/><w:sz ");
        String mixed = large.replace("宋体", "Times New Roman").replace("eastAsia=\"Times New Roman\"", "eastAsia=\"宋体\"");
        boolean times = docs.hasFont("times.ttf");
        record Trial(String xml, String styles, String settings, int width, boolean fits) {}
        for (var t : List.of(new Trial(label, small, rules, 8971, false), new Trial(label, small, rules, 8973, false),
                new Trial(label, small, rules, 9072, true), new Trial(list, kern, rules, 8305, false),
                new Trial(list, kern, rules, 8307, false), new Trial(list, kern, rules, 8321, true),
                new Trial(slash, mixed, rules, 8235, true), new Trial(slash, mixed, blank, 8235, false))) {
            if (!times && t.xml().equals(slash)) continue;
            var doc = docs.input(t.xml(), "", rel("cfg", "settings", "settings.xml") + rel("n", "numbering", "numbering.xml"),
                    Map.of("word/settings.xml", t.settings().getBytes(UTF_8), "word/numbering.xml", numbering.getBytes(UTF_8)),
                    PAGE.replace("4800", Integer.toString(t.width() + 480)), t.styles());
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                require((Math.abs(y.get("甲") - y.get("庚")) < .1) == t.fits(),
                        "填写空格、斜杠两侧的括号和连写分号应按实际留白断行 " + t.width() + " " + y);
            }
        }
    }

    private void quotedWordCompression(String cn, String config) throws IOException {
        // Word 同文异宽试排。首行自然宽 443 磅，行内标点最多让出 30 磅，西文串本身仍占 77 磅。
        String quoted = """
                <w:p><w:pPr><w:spacing w:line="360" w:lineRule="exact"/><w:jc w:val="both"/></w:pPr>
                  <w:r><w:t>3、参考本次《识字手册》（下文称“手册”）开展图书阅读活动截至</w:t></w:r>
                  <w:r><w:rPr><w:sz w:val="22"/></w:rPr><w:t>«${eventDate}»</w:t></w:r>
                  <w:r><w:t>届时后续活动另行通知。</w:t></w:r></w:p>
                """;
        for (int width : new int[]{8259, 8260, 8261, 8750}) for (boolean compress : List.of(false, true)) {
            String options = config.replace("<w:compat>", "<w:compat><w:useFELayout/>");
            if (compress) options = options.replace("doNotCompress", "compressPunctuation");
            var sample = docs.input(quoted, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", options.getBytes(UTF_8)), PAGE.replace("4800", Integer.toString(width + 480)),
                    cn.replace("w:sz w:val=\"20\"", "w:sz w:val=\"24\""));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                var x = positions(file);
                require((Math.abs(y.get("3") - y.get("»")) < .1) == (compress && width >= 8260)
                                && y.get("届") > y.get("3") && Math.abs(x.get("»") - x.get("«") - 71.5) < .1,
                        "西文引号和括号应随词借用标点留白，不能单独缩放 " + width + "/" + compress + y);
            }
        }
    }

    private void trackedPunctuation(String cn) throws IOException {
        String row = """
                <w:p><w:pPr><w:kinsoku/><w:overflowPunct/><w:jc w:val="%s"/><w:ind w:right="%d"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:hint="eastAsia"/><w:sz w:val="18"/><w:spacing w:val="%d"/>
                    <w:kern w:val="0"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                """;
        String config = """
                <w:settings xmlns:w="%s"><w:characterSpacingControl w:val="compressPunctuation"/>
                  <w:compat><w:useFELayout/><w:balanceSingleByteDoubleByteWidth w:val="%s"/>
                    <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word"
                      w:val="%d"/></w:compat></w:settings>
                """;
        if (docs.hasFont("Times New Roman.ttf")) {
            String money = """
                    <w:p><w:pPr><w:snapToGrid w:val="0"/><w:jc w:val="both"/>
                    <w:ind w:firstLineChars="200" w:firstLine="482" w:right="%d"/>
                    <w:rPr><w:sz w:val="24"/></w:rPr></w:pPr>
                    <w:r><w:rPr><w:b/></w:rPr><w:t>三、本合同的总金额</w:t></w:r>
                    <w:r><w:t>为￥_______元（人民币大写：</w:t></w:r>
                    <w:r><w:t>__________________________</w:t></w:r><w:r><w:t>）。</w:t></w:r></w:p>
                    """;
            String layout = """
                    <w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1418"
                    w:left="1446" w:right="1418" w:bottom="1418"/>
                    """;
            String mixed = cn.replace("w:ascii=\"宋体\"", "w:ascii=\"Times New Roman\"")
                    .replace("w:hAnsi=\"宋体\"", "w:hAnsi=\"Times New Roman\"")
                    .replace("<w:sz w:val=\"20\"/>", "<w:sz w:val=\"24\"/><w:kern w:val=\"28\"/>");
            for (int right : new int[]{200, 240}) {
                var sample = docs.input(money.formatted(right), "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", config.formatted(W, true, 15).getBytes(UTF_8)), layout, mixed);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    require((Math.abs(y.get("元") - y.get("。")) < .1) == (right == 200)
                                    && text(file, 1).chars().filter(c -> c == '_').count() == 33,
                            "中文合同填空线及相邻标点在临界宽度处的断行错误 " + right + y);
                }
            }
            String reference = """
                    <w:p><w:pPr><w:ind w:left="420" w:hanging="420"/><w:jc w:val="both"/></w:pPr>
                    <w:r><w:rPr><w:kern w:val="0"/></w:rPr><w:t>甲甲甲（2012）%s，（%s）。测试</w:t></w:r></w:p>
                    """;
            String paper = """
                    <w:pgSz w:w="11186" w:h="16000"/>
                    <w:pgMar w:top="1440" w:left="1440" w:right="1440" w:bottom="1440"/>
                    """;
            for (String word : List.of("2013-2020", "code-word", "2013-abc", "2013/3/13", "2013.3.13")) {
                for (boolean compress : new boolean[]{true, false}) {
                    String settings = new String(MODERN, UTF_8).replace("<w:compat>",
                            (compress ? "<w:characterSpacingControl w:val=\"compressPunctuation\"/>" : "") + "<w:compat>");
                    var sample = docs.input(reference.formatted("乙".repeat(24), word), "", rel("cfg", "settings", "settings.xml"),
                            Map.of("word/settings.xml", settings.getBytes(UTF_8)), paper, mixed);
                    try (var file = docs.pdf(DocxDocument.open(sample))) {
                        var y = positions(file, true);
                        boolean firstLine = Math.abs(y.get("甲") - y.get("（")) < .2;
                        require(firstLine == (compress && word.contains("-")),
                                "中西文混排的连字符和不可拆分词要区分，压缩开关应生效 " + word + compress + y);
                    }
                }
            }
        }
        // 17 个字超出 4.7 磅时，旧版可借 5.25 或 4.875 磅。超出 5.45 磅和负字距另测。
        record Setting(int mode, boolean balance) {}
        for (var setting : List.of(new Setting(12, true), new Setting(12, false), new Setting(15, true))) {
            boolean balanced = setting.balance();
            int right = balanced ? 844 : 1099;
            String body = row.formatted("left", right, 15, "一甲乙，丙丁，戊己，庚辛壬癸子丑寅卯辰巳午未")
                    + row.formatted("left", right + 15, 15, "二甲乙，丙丁，戊己，庚辛壬癸子丑酉卯辰巳午未")
                    + row.formatted("left", balanced ? 1685 : 1524, -10, "三甲乙，丙丁，戊己，庚辛壬癸子丑申卯辰巳午未")
                    + row.formatted("both", right, 15, "四甲乙，丙丁，戊己，庚辛壬癸子丑。卯辰巳午未")
                    + row.formatted("left", 0, 15, "五“暖”风—南…向·北△花™落")
                    + row.formatted("left", right, 15, "六甲乙，丙丁，戊己，庚辛壬癸子丑、卯辰巳午未")
                    + row.formatted("left", right, 15, "七甲乙，丙丁，戊己，庚辛壬癸子丑，卯辰巳午未")
                            .replace("<w:overflowPunct/>", "<w:overflowPunct w:val=\"0\"/>");
            var settings = config.formatted(W, balanced, setting.mode()).getBytes(UTF_8);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings), PAGE, cn)))) {
                var y = positions(file, true);
                var x = positions(file);
                require(y.get("一").equals(y.get("寅")) == (setting.mode() == 12) && y.get("酉") > y.get("二")
                        && y.get("申") > y.get("三"), "简体中文的断点半格应计入正负字距并区分兼容模式 " + y);
                require(Math.abs(x.get("。") - x.get("四") - (balanced ? 168.55f : 156.175f)) < .05f,
                        "悬挂的半格应包含显式字距 " + x);
                float pitch = balanced ? 10.5f : 9.75f;
                if (setting.mode() == 12) {
                    require(Math.abs(x.get("、") - x.get("六") - (balanced ? 168.51f : 156.16f)) < .05f
                            && Math.abs(x.get("，") - x.get("七") - 16 * pitch) < .05f,
                            "左对齐仅在实际悬挂半格后均分余量 " + x);
                }
                require(Math.abs(x.get("暖") - x.get("“") - pitch) < .05f
                        && Math.abs(x.get("花") - x.get("△") - pitch) < .05f
                        && Math.abs(x.get("北") - x.get("·") - 9.75f) < .05f
                        && Math.abs(x.get("落") - x.get("™") - 5.25f) < .05f,
                        "东亚全角引号和符号应平衡字距，拉丁字符与半角字形仍用单份字距 " + x);
            }
        }
    }

    private void hangingLastLine() throws IOException {
        String body = """
                <w:p><w:pPr><w:jc w:val="%s"/><w:ind w:right="%d"/><w:overflowPunct w:val="%d"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:eastAsia="宋体"/><w:sz w:val="24"/><w:lang w:eastAsia="zh-CN"/></w:rPr>
                  <w:t>甲乙丙丁戊己庚辛壬。</w:t>%s</w:r></w:p>
                """;
        String grid = "<w:docGrid w:type=\"linesAndChars\" w:linePitch=\"330\" w:charSpace=\"4096\"/>";
        String styles = STYLES.replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"24\"/><w:lang w:eastAsia=\"zh-CN\"/>");
        String settings = new String(MODERN, UTF_8).replace("<w:compat>",
                "<w:characterSpacingControl w:val=\"doNotCompress\"/><w:compat><w:doNotExpandShiftReturn/>");
        for (int mode : new int[]{14, 15}) {
            var parts = Map.of("word/settings.xml", settings.replace("\"15\"", "\"" + mode + "\"").getBytes(UTF_8));
            String links = rel("conf", "settings", "settings.xml");
            // 正文宽 216 磅，旧模式只使用能排下的整格。两种模式都给这行留 126 磅。
            int right = mode == 14 ? 1640 : 1800;
            for (String align : List.of("both", "left")) {
                try (var file = docs.pdf(DocxDocument.open(docs.input(body.formatted(align, right, 1, ""), grid, links, parts, PAGE, styles)))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    if (mode == 15 && align.equals("left")) {
                        require(y.get("壬") > y.get("甲") && y.get("壬").equals(y.get("。")), "新版左对齐禁排 " + y);
                    } else {
                        require(y.get("甲").equals(y.get("。")) && Math.abs(x.get("。") - x.get("甲") - 126) < .1f,
                                "段尾悬挂句号应贴右边界 " + mode + " " + align + " " + x);
                    }
                }
            }
            var denied = docs.input(body.formatted("both", right, 0, ""), grid, links, parts, PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(denied))) {
                var y = positions(file, true);
                require(y.get("壬") > y.get("甲") && y.get("壬").equals(y.get("。")), "未遵循明确禁止悬挂 " + y);
            }
            for (boolean manual : List.of(true, false)) {
                String value = body.formatted("both", manual ? right : 900, 1, manual ? "<w:br/><w:t>尾</w:t>" : "");
                try (var file = docs.pdf(DocxDocument.open(docs.input(value, grid, links, parts, PAGE, styles)))) {
                    var x = positions(file);
                    require(Math.abs(x.get("。") - x.get("甲") - 117) < .1f,
                            "手动换行禁止扩展和未越界的尾行保留自然间距 " + x);
                }
            }
        }
        // 12 磅十字，句号留白 120 缇。行内再有一个可压缩的逗号时，边界再减 120 缇。
        String alternate = "<w:useAltKinsokuLineBreakRules/>";
        String others = "<w:doNotWrapTextWithPunct/><w:doNotUseEastAsianBreakRules/>";
        record Edge(int mode, String flags, String align, int width, int overflow, boolean comma, boolean fits) {}
        for (var edge : List.of(
                new Edge(14, alternate, "both", 2279, 1, false, false),
                new Edge(14, alternate, "both", 2280, 1, false, true),
                new Edge(14, alternate, "both", 2281, 1, false, true),
                new Edge(14, alternate, "left", 2279, 1, false, false),
                new Edge(14, alternate, "left", 2280, 1, false, true),
                new Edge(14, alternate, "both", 2159, 1, true, false),
                new Edge(14, alternate, "both", 2160, 1, true, true),
                new Edge(14, others, "both", 2279, 1, false, true),
                new Edge(15, alternate, "both", 2279, 1, false, true),
                new Edge(15, alternate, "both", 2279, 0, false, false))) {
            String config = settings.replace("doNotCompress", "compressPunctuation")
                    .replace("\"15\"", "\"" + edge.mode() + "\"")
                    .replace("<w:compat>", "<w:compat><w:useFELayout/>" + edge.flags());
            var parts = Map.of("word/settings.xml", config.getBytes(UTF_8));
            var content = body.formatted(edge.align(), 4320 - edge.width(), edge.overflow(), "");
            if (edge.comma()) content = content.replace("丁", "，");
            var data = docs.input(content, "", rel("conf", "settings", "settings.xml"), parts, PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(data))) {
                var y = positions(file, true);
                require(y.get("壬").equals(y.get("。")) && y.get("甲").equals(y.get("。")) == edge.fits(),
                        "行尾禁排与悬挂边界 " + edge + " " + y);
                if (edge.fits()) {
                    var x = positions(file);
                    require(Math.abs(x.get("。") - x.get("甲") - (edge.comma() ? 102 : 108)) < .1f,
                            "行尾与行内留白各结算一次 " + edge + " " + x);
                }
            }
        }
    }

    private void punctuationAtBreak(String styles, String rules) throws IOException {
        // Word 兼容模式 15，10.5 磅。禁止标点悬挂时「）（」占用的半格只能扣一次。
        // 十个字位减半格是 99.75 磅。以一缇为界，比较实际字位而非提取顺序。
        record Test(int width, String next, boolean hang, boolean kern, boolean fits) {}
        for (var t : List.of(new Test(1994, "（", false, true, false),
                new Test(1995, "（", false, true, true), new Test(1996, "（", false, true, true),
                new Test(1968, "（", true, true, true), new Test(1968, "（", false, false, true),
                new Test(1968, "文", false, true, true), new Test(1968, "「", false, true, false))) {
            String body = """
                    <w:p><w:pPr><w:kinsoku/><w:overflowPunct w:val="%d"/>
                      <w:ind w:right="%d"/><w:jc w:val="both"/></w:pPr>
                      <w:r><w:rPr><w:sz w:val="21"/><w:kern w:val="2"/></w:rPr><w:t>甲乙丙丁戊（己庚辛）</w:t></w:r>
                      <w:bookmarkStart w:id="10" w:name="Edge"/><w:bookmarkEnd w:id="10"/>
                      <w:r><w:rPr><w:sz w:val="21"/><w:kern w:val="2"/></w:rPr><w:t>%s尾</w:t></w:r></w:p>
                    """.formatted(t.hang() ? 1 : 0, 4320 - t.width(), t.next());
            String setting = t.kern() ? rules : rules.replace("<w:compat>", "<w:noPunctuationKerning/><w:compat>");
            var sample = docs.input(body, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", setting.getBytes(UTF_8)), PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require(y.get("辛").equals(y.get("）")) && y.get("尾") > y.get("甲")
                        && y.get("甲").equals(y.get("）")) == t.fits(), "相邻标点断点错误 " + t + " " + y);
            }
        }
    }

    private void trailingIdeographicSpaces(String styles, String rules) throws IOException {
        // 11 磅的十个全角字位。填空格不能缩窄，只有前面三个标点可压缩。
        // Word 在净宽 100 磅仍可单行，99 磅则换行。检查起笔可发现裁掉尾格后不再压字的错误。
        String spaces = """
                <w:p><w:pPr><w:ind w:right="%d"/><w:wordWrap w:val="0"/><w:jc w:val="both"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="22"/></w:rPr><w:t xml:space="preserve">甲：乙）丁：　　　　</w:t></w:r></w:p>
                """;
        String options = rules.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/><w:useFELayout/>");
        // 旧版日文在行尾填空时至多借用半格。左对齐和居中也遵循相同断点。
        String legacy = options.replace("w:val=\"15\"", "w:val=\"14\"");
        for (String align : List.of("both", "left", "center")) {
            for (int width : List.of(2089, 2090)) {
                String row = spaces.replace("both", align).formatted(4320 - width);
                var sample = docs.input(row + para("Z"), "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", legacy.getBytes(UTF_8)), PAGE, styles);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    require((y.get("Z") - y.get("甲") < 18) == (width == 2090),
                            "旧版日文尾格断点 " + align + "/" + width + " " + y);
                }
            }
        }
        // 旧版在全角填写位后可借一格标点留白，普通正文仍止于半格。新版半角填写位后只压括号。
        record Entry(String value, String config, int edge) {}
        for (var entry : List.of(new Entry("甲（乙）丁　戊", legacy, 1200), new Entry("甲（乙）丁己戊", legacy, 1300),
                new Entry("甲 （乙）", options, 700), new Entry("甲 （乙）", options.replace("compressPunctuation", "doNotCompress"), 900))) {
            for (int delta : List.of(-1, 0, 1)) {
                String body = spaces.replace("<w:wordWrap w:val=\"0\"/>", "<w:overflowPunct w:val=\"0\"/>")
                        .replace("甲：乙）丁：　　　　", entry.value()).replace("w:val=\"22\"", "w:val=\"20\"")
                        .formatted(4320 - entry.edge() - delta);
                var sample = docs.input(body + para("Z"), "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", entry.config().getBytes(UTF_8)), PAGE, styles);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    require((y.get("Z") - y.get("甲") < 18) == (delta >= 0),
                            "填写位两侧标点的断点与压缩量不符 " + entry + "/" + delta + " " + y);
                }
            }
        }
        // 35 磅刚好放下正文，需要压缩括号。多余的有线尾空格不能令 47.5 磅的正文也缩窄。
        for (int twips : List.of(700, 950)) {
            String body = spaces.replace("<w:wordWrap w:val=\"0\"/>", "<w:overflowPunct w:val=\"0\"/>")
                    .replace("甲：乙）丁：　　　　", "甲 （乙）    ")
                    .replace("<w:sz w:val=\"22\"/>", "<w:sz w:val=\"20\"/><w:u w:val=\"single\"/>")
                    .formatted(4320 - twips);
            var sample = docs.input(body, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", options.getBytes(UTF_8)), PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var x = positions(file);
                require(Math.abs(x.get("）") - x.get("甲") - (twips == 700 ? 30 : 35)) < .1f,
                        "末尾填写线不应参与标点压缩 " + twips + " " + x);
            }
        }
        // 同格式分段不能人为增加可用的半格。异格式的首个全角空格可利用已有的一格余量。
        for (String color : List.of("", "<w:color w:val=\"FF0000\"/>")) {
            String split = spaces.formatted(4320 - 1980).replace("　　　　</w:t>",
                    "　　　</w:t></w:r><w:r><w:rPr><w:sz w:val=\"22\"/>" + color + "</w:rPr><w:t>　</w:t>");
            var sample = docs.input(split + para("Z"), "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", legacy.getBytes(UTF_8)), PAGE, styles);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require((y.get("Z") - y.get("甲") < 18) == !color.isEmpty(), "尾格格式边界 " + color + " " + y);
            }
        }
        for (int width : new int[]{110, 105, 100, 99}) {
            for (boolean squeeze : new boolean[]{true, false}) {
                String setting = squeeze ? options : options.replace("compressPunctuation", "doNotCompress");
                var sample = docs.input(spaces.formatted(4320 - width * 20) + para("Z"), "",
                        rel("a", "settings", "settings.xml"), Map.of("word/settings.xml", setting.getBytes(UTF_8)),
                        PAGE, styles);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    boolean one = width == 110 || squeeze && width >= 100;
                    float x = positions(file).get("丁");
                    require((y.get("Z") - y.get("甲") < 18) == one
                                    && (!one || Math.abs(x - (56 - (110 - width) * 2f / 3)) < .2),
                            "全角尾格的断行与标点压缩量不一致 " + width + "/" + squeeze + " " + x + " " + y);
                }
            }
        }
        // 净宽 107.8 磅时三个标点能为八个普通空格让出 2.2 磅。少至 107.25 磅则需要换行。
        // 检查实绘的丁字，避免仅在试排认为标点压缩成功，绘制时却把行末空格裁掉。
        String balanced = spaces.replace("　　　　", " ".repeat(8));
        for (String language : List.of("ja-JP", "zh-CN", "zh-TW")) {
            for (int width : new int[]{2156, 2145}) {
                var sample = docs.input(balanced.formatted(4320 - width) + para("Z"), "",
                        rel("a", "settings", "settings.xml"), Map.of("word/settings.xml", options.getBytes(UTF_8)),
                        PAGE, styles.replace("ja-JP", language));
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    float x = positions(file).get("丁");
                    boolean one = width == 2156;
                    require((y.get("Z") - y.get("甲") < 18) == one && (!one || Math.abs(x - 54.53f) < .2),
                            "平衡后的普通空格断行或标点压缩量不一致 " + language + "/" + width + " " + x + " " + y);
                }
            }
        }
        // 保留三个标点和八个普通尾空格，单独关闭全半角平衡，验证前文的空格仍可收紧。
        for (int width : new int[]{2144, 2100}) {
            var sample = docs.input(balanced.formatted(4320 - width) + para("Z"), "",
                    rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", options.replace("<w:balanceSingleByteDoubleByteWidth/>", "").getBytes(UTF_8)),
                    PAGE, styles.replace("ja-JP", "zh-CN"));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require((y.get("Z") - y.get("甲") < 18) == (width == 2144), "普通尾空格的断行错误 " + y);
            }
        }
        // 尾部两个半角空格夹在全角填写位之间，前后没有词。Word 在 100 磅时仅开启
        // 全半角平衡的行要换行。99 磅两种都要换行，102.5 磅两种都能排下。
        String mixedTail = spaces.replace("　　　　", "　　\u0020\u0020　");
        for (boolean balance : List.of(false, true)) {
            String setting = balance ? options : options.replace("<w:balanceSingleByteDoubleByteWidth/>", "");
            for (int width : new int[]{1980, 2000, 2050}) {
                var sample = docs.input(mixedTail.formatted(4320 - width) + para("Z"), "",
                        rel("a", "settings", "settings.xml"), Map.of("word/settings.xml", setting.getBytes(UTF_8)),
                        PAGE, styles.replace("ja-JP", "zh-CN"));
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    boolean fits = width > 2000 || width == 2000 && !balance;
                    require((y.get("Z") - y.get("甲") < 18) == fits,
                            "全半角混合尾空格的断点 " + balance + "/" + width + " " + y);
                }
            }
        }
        // 只差一缇。一个尾空格恰好达到拉伸和压缩的平衡点，三个还须计入前一断点的间隔。
        for (int count : new int[]{1, 3}) {
            String value = spaces.replace("甲：乙）丁：　　　　", "甲：乙丙丁壬午申为" + " ".repeat(count))
                    .replace("w:val=\"22\"", "w:val=\"24\"");
            for (int delta : new int[]{0, 1}) {
                int width = (count == 1 ? 2184 : 2452) + delta;
                var sample = docs.input(value.formatted(4320 - width) + para("Z"), "",
                        rel("a", "settings", "settings.xml"), Map.of("word/settings.xml", options.getBytes(UTF_8)),
                        PAGE, styles.replace("ja-JP", "zh-CN"));
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    require((y.get("Z") - y.get("甲") < 20) == (delta == 1), "词间空格临界断点错误 " + width + " " + y);
                }
            }
        }
        if (!docs.hasFont("Deng.ttf")) return;
        // 两种字体平衡后都是 258 磅，等线的空格补到了半格，明朝原本就是半格。
        String signature = "申请人签字：" + " ".repeat(15) + "年    月   日   ";
        for (String font : List.of("等线", "ＭＳ 明朝")) {
            for (int width : new int[]{5148, 5100, 5040, 5039}) {
                String text = balanced.replace("甲：乙）丁：" + " ".repeat(8), signature)
                        .replace("w:val=\"22\"", "w:val=\"24\"");
                var sample = docs.input(text.formatted(6804 - width) + para("Z"), "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", options.getBytes(UTF_8)), PAGE.replace("4800", "7284"),
                        styles.replace("ja-JP", "zh-CN").replace("ＭＳ 明朝", font));
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    var x = positions(file);
                    boolean one = font.equals("等线") && width >= 5040;
                    float span = x.get("日") - x.get("申");
                    float expected = width == 5148 ? 228 : width == 5100 ? 227.71f : 224.71f;
                    require((y.get("Z") - y.get("申") < 20) == one && (!one || Math.abs(span - expected) < .2),
                            "签字行断行或原生空格补量错误 " + font + "/" + width + " " + span + " " + y);
                }
            }
        }
    }

    private void punctuation() throws IOException {
        // U+00A0 后的普通空格仍与下一词相连，换 run 和零宽书签不会重新开放断点。
        for (int mode : List.of(12, 14, 15)) for (String gap : List.of("  ", "\u00a0 ", "\u00a0  ")) {
            String text = """
                    <w:p><w:pPr><w:ind w:right="2600"/></w:pPr>
                      <w:r><w:t xml:space="preserve">Alpha beta Gamma%s</w:t></w:r>
                      <w:bookmarkStart w:id="1" w:name="gap"/><w:bookmarkEnd w:id="1"/>
                      <w:r><w:t xml:space="preserve">%sDelta</w:t></w:r>
                    </w:p>
                    """.formatted(gap.substring(0, 1), gap.substring(1));
            for (boolean east : List.of(false, true)) {
                String defaults = east ? STYLES.replace("<w:rFonts ", "<w:rFonts w:eastAsia=\"MS Mincho\" ") : STYLES;
                byte[] settings = new String(MODERN, UTF_8).replace("15", Integer.toString(mode)).getBytes(UTF_8);
                try (var file = docs.pdf(DocxDocument.open(docs.input(text, "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings), PAGE, defaults)))) {
                    var y = positions(file, true);
                    boolean together = (mode >= 14 || east) && gap.startsWith("\u00a0");
                    require(y.get("D") > y.get("A") && y.get("G").equals(y.get("D")) == together,
                            "不换行空格与后接空格 " + mode + "/" + east + " " + y);
                }
            }
        }

        if (docs.hasFont("times.ttf")) {
            // 即使实际文字都用 Times New Roman，也要按文档默认东亚字体判断西文词尾悬挂。
            String text = """
                    <w:p><w:pPr><w:overflowPunct/><w:ind w:right="3370"/><w:jc w:val="both"/></w:pPr>
                      <w:r><w:rPr><w:rFonts w:eastAsia="Times New Roman"/>%s</w:rPr><w:t>abcd efgh.</w:t></w:r></w:p>
                    """;
            String settings = new String(MODERN, UTF_8).replace("<w:compat>",
                    "<w:characterSpacingControl w:val=\"doNotCompress\"/><w:compat>");
            for (String east : List.of("Times New Roman", "ＭＳ 明朝")) {
                String styles = STYLES.replace("w:ascii=\"Calibri\"", "w:ascii=\"Times New Roman\" w:eastAsia=\"" + east + "\"")
                        .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"24\"/><w:lang w:val=\"en-US\" w:eastAsia=\"zh-CN\"/>");
                for (String lang : List.of("", "<w:lang w:eastAsia=\"en-US\"/>")) {
                    for (int mode : List.of(14, 15)) {
                        String config = settings.replace("w:val=\"15\"", "w:val=\"" + mode + "\"");
                        String content = text.formatted(lang);
                        if (mode == 14) content = content.replace("both", "left").replace("efgh.", "efgh, more");
                        try (var file = docs.pdf(DocxDocument.open(docs.input(content, "", rel("conf", "settings", "settings.xml"),
                                Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE, styles)))) {
                            var y = positions(file, true);
                            boolean hang = east.equals("ＭＳ 明朝") && lang.isEmpty();
                            require(y.get("a").equals(y.get("h")) == hang && y.get("h").equals(y.get(mode == 15 ? "." : ",")),
                                    "西文词尾悬挂应区分默认东亚版式和文字语言 " + mode + " " + east + " " + lang + " " + y);
                        }
                    }
                }
            }
        }

        // Word 允许西文单词和标点之间的普通空格断行；不换行空格仍将冒号留在单词后面。
        for (String gap : List.of(" ", "\u00a0", "\u202f")) {
            String stop = """
                    <w:p><w:pPr><w:ind w:right="2620"/></w:pPr><w:r><w:rPr>
                     <w:sz w:val="22"/><w:lang w:val="pt-PT" w:eastAsia="pt-PT"/>
                    </w:rPr><w:t>Alpha beta gamma%s:</w:t></w:r></w:p>
                    """.formatted(gap);
            try (var file = docs.pdf(DocxDocument.open(docs.input(stop, "", "", Map.of())))) {
                var y = positions(file, true);
                require(y.get(":") > y.get("A") && (y.get("g") < y.get(":")) == gap.equals(" "),
                        "西文标点前应区分普通空格与不换行空格 " + y);
            }
        }

        koreanWrap();
        if (docs.hasFont("msmincho.ttc")) {
            String ja = """
                    <w:p><w:pPr><w:ind w:right="2240"/><w:jc w:val="both"/>%s</w:pPr><w:r>
                     <w:t>日本語文書作成例文章%s楽書申請対象内容</w:t></w:r></w:p>
                    """;
            String styles = STYLES.replace("w:ascii=\"Calibri\"", "w:ascii=\"ＭＳ 明朝\" w:eastAsia=\"ＭＳ 明朝\"")
                    .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"20\"/><w:lang w:eastAsia=\"ja-JP\"/>");
            for (boolean strict : List.of(true, false)) {
                String options = "<w:settings xmlns:w=\"" + W + "\"><w:strictFirstAndLastChars w:val=\"" + strict
                        + "\"/></w:settings>";
                String body = ja.formatted("", "ー") + ja.formatted("<w:kinsoku w:val=\"0\"/>", "ィ")
                        + ja.formatted("", "。");
                var jp = DocxDocument.open(docs.input(body, "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", options.getBytes(UTF_8)), PAGE, styles));
                try (var file = docs.pdf(jp)) {
                    var x = positions(file);
                    require((x.get("ー") > 15) == strict && x.get("ィ") < 15 && x.get("。") > 111,
                            "日文严格禁则、段落关闭禁则和句号悬挂应分别生效");
                }
            }
            String blanks = """
                    <w:p><w:pPr><w:ind w:right="2080"/><w:jc w:val="both"/></w:pPr>
                      <w:r><w:t>あいう、えお、</w:t></w:r>
                      <w:r><w:rPr><w:u w:val="single"/></w:rPr><w:t xml:space="preserve">　　　　</w:t></w:r>
                      <w:r><w:t>株式会社</w:t></w:r></w:p>
                    <w:p><w:pPr><w:ind w:right="2080"/><w:wordWrap w:val="0"/><w:jc w:val="both"/></w:pPr>
                      <w:r><w:t xml:space="preserve">日本語の書類の例文　　　　次行</w:t></w:r></w:p>
                    """;
            String rules = """
                    <w:settings xmlns:w="%s"><w:characterSpacingControl w:val="compressPunctuation"/>
                    <w:compat><w:compatSetting w:name="compatibilityMode" w:val="15"
                       w:uri="http://schemas.microsoft.com/office/word"/></w:compat></w:settings>
                    """.formatted(W);
            // Word 在 112 磅宽处默认让第二段的三个空格留在上一行，开启全半角平衡时只留两个。
            for (boolean balance : List.of(false, true)) {
                String xml = balance ? rules.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/>") : rules;
                try (var file = docs.pdf(DocxDocument.open(docs.input(blanks, "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", xml.getBytes(UTF_8)), PAGE, styles)))) {
                    var y = positions(file, true);
                    var x = positions(file);
                    require(Math.abs(y.get("あ") - y.get("株")) < .1 && y.get("式") > y.get("株")
                            && Math.abs(x.get("次") - (balance ? 32 : 22)) < .15,
                            "标点挤压或全角空格跨行位置错误 " + balance + " " + x + " " + y);
                }
            }
            punctuationAtBreak(styles, rules.replace("<w:compat>", "<w:compat><w:useFELayout/>"));
            trailingIdeographicSpaces(styles, rules);
            mixedBreaks(styles, rules);
            String wide = """
                    <w:p><w:pPr><w:ind w:right="1620"/><w:jc w:val="both"/></w:pPr>
                      <w:r><w:t xml:space="preserve">　甲乙丙丁戊己庚辛壬癸春夏秋冬松竹梅</w:t></w:r></w:p>
                    """;
            for (String config : List.of(rules, rules.replace("compressPunctuation", "doNotCompress"),
                    rules.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/>"))) {
                var sample = docs.input(wide, "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE, styles);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var y = positions(file, true);
                    boolean compressed = config.equals(rules);
                    require((Math.abs(y.get("甲") - y.get("秋")) < .1f) == compressed
                            && y.get("冬") > y.get("甲") && (!compressed || Math.abs(positions(file).get("甲") - 17) < .1),
                            "两端对齐时全角空格的压缩量与断行应一致，且要遵守宽度平衡和标点压缩开关");
                }
            }
            String kana = """
                    <w:p><w:pPr><w:ind w:right="2220"/><w:jc w:val="both"/></w:pPr>
                      <w:r><w:t>甲あいうえおかきくけこ庚辛壬癸</w:t></w:r></w:p>
                    <w:p><w:pPr><w:topLinePunct/></w:pPr><w:r><w:t>「本」</w:t></w:r></w:p>
                    """;
            for (String kind : List.of("compressPunctuation", "compressPunctuationAndJapaneseKana")) {
                String options = """
                        <w:settings xmlns:w="%s"><w:characterSpacingControl w:val="%s"/>
                        <w:compat><w:compatSetting w:name="compatibilityMode" w:val="15"
                          w:uri="http://schemas.microsoft.com/office/word"/></w:compat></w:settings>
                        """.formatted(W, kind);
                var source = docs.input(kana, "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", options.getBytes(UTF_8)), PAGE, styles);
                var doc = DocxDocument.open(source);
                try (var file = docs.pdf(doc)) {
                    var x = positions(file);
                    require((x.get("こ") > 100) == kind.endsWith("Kana") && Math.abs(x.get("「") - 7) < .1,
                            "假名压缩和行首半角应分别生效 " + kind + x);
                }
            }
            String mixed = "仮名文書" + "申".repeat(16) + "・項".repeat(4) + "ABC DEF Bill Some text";
            checkMixedLine(docs, styles, 15, 3570, mixed, "B", "F", "S");
            // 同一字宽，含三个普通词间空格时，不能把下一对禁则字符挤进 439.6 磅。
            String words = "各地区APIの登録を進める際は、事前にCommon Application KeyとOpen Mapを用意しておくよう、手順を記載する。";
            checkMixedLine(docs, styles, 15, 1448, words, "各", "よ", "う");
            checkMixedLine(docs, styles, 15, 1448, words.replace(' ', 'X'), "各", "う", "手");
            // 两端对齐时可压缩前面的逗号，但不能越过它能让出的宽度。
            String op = "例文，公示互联网+甲乙";
            String zh = styles.replace("ja-JP", "zh-CN");
            checkMixedLine(docs, zh, 15, 8600, op, "例", "+", "甲");
            checkMixedLine(docs, zh, 15, 8680, op, "例", "网", "+");
            // 相同字体和内容，简体中文允许半角右括号悬挂，日文还要给它预留行内宽度。
            String closing = "仮、".repeat(4) + "甲".repeat(27) + "終”)項目例示";
            String mincho = styles.replace("w:ascii=", "w:hAnsi=\"ＭＳ 明朝\" w:ascii=");
            String minchoZh = mincho.replace("ja-JP", "zh-CN");
            checkMixedLine(docs, minchoZh, 15, 3160, closing, "仮", "甲", "終");
            checkMixedLine(docs, minchoZh, 15, 3140, closing, "仮", ")", "項");
            checkMixedLine(docs, mincho, 15, 3140, closing, "仮", "甲", "終");
            checkMixedLine(docs, mincho, 15, 3130, closing, "仮", ")", "項");
            // 缺省 hAnsi 时，Word 另用 Times New Roman 排右引号。同样的净宽能多容纳一组标点。
            if (docs.hasFont("times.ttf")) {
                checkMixedLine(docs, zh, 15, 3160, closing, "仮", ")", "項");
                checkMixedLine(docs, styles, 15, 3140, closing, "仮", ")", "項");
            }
            String suffix = """
                    <w:p><w:pPr><w:ind w:right="3420"/><w:jc w:val="both"/>
                      <w:overflowPunct w:val="%d"/></w:pPr><w:r><w:t>%s</w:t></w:r></w:p>
                    """;
            var latin = suffix.formatted(1, "abcd efgh.") + suffix.formatted(0, "ABCD EFGH,")
                    + suffix.formatted(1, "IJKL MNOPQ!");
            try (var file = docs.pdf(DocxDocument.open(docs.input(latin, "", "", Map.of(), PAGE, zh)))) {
                var y = positions(file, true);
                require(y.get("a").equals(y.get("h")) && y.get("h").equals(y.get("."))
                        && y.get("A") < y.get("H") && y.get("I") < y.get("Q"),
                        "仅允许半角句号悬挂，不得忽略开关或把词本身挤到行外 " + y);
            }
            String compress = """
                    <w:settings xmlns:w="%s"><w:characterSpacingControl w:val="compressPunctuation"/>
                      <w:compat><w:compatSetting w:name="compatibilityMode" w:val="%d"
                       w:uri="http://schemas.microsoft.com/office/word"/></w:compat>
                    </w:settings>
                    """;
            // 甲、冒号、四个半角空格、左括号和乙共 60 磅。旧版可在两个标点处各让 4 磅。
            String fill = """
                    <w:p><w:pPr><w:ind w:right="%d"/><w:jc w:val="left"/></w:pPr>
                    <w:r><w:t>%s</w:t></w:r>
                    <w:r><w:rPr><w:u w:val="single"/></w:rPr><w:t xml:space="preserve">    </w:t></w:r>
                    <w:r><w:t xml:space="preserve">%s</w:t></w:r>%s</w:p>
                    """;
            for (int mode : List.of(14, 15)) {
                String options = compress.formatted(W, mode).replace("<w:compat>",
                        "<w:compat><w:useFELayout/><w:balanceSingleByteDoubleByteWidth/>");
                var form = docs.input(fill.formatted(3280, "甲：", "（乙丙）", ""), "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", options.getBytes(UTF_8)), PAGE, zh);
                try (var file = docs.pdf(DocxDocument.open(form))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    require(y.get("甲").equals(y.get("乙")) == (mode == 14) && y.get("丙") > y.get("甲")
                                    && (mode == 15 || Math.abs(x.get("乙") - x.get("甲") - 42) < .1),
                            "左对齐简中填写线只借用标点空白 " + mode + x + y);
                }
            }
            String classic = compress.formatted(W, 14).replace("<w:compat>", "<w:compat><w:useFELayout/>"
                    + "<w:balanceSingleByteDoubleByteWidth/><w:ulTrailSpace/>");
            // 两段填写线之间的标签，正文自然宽 60 磅。末尾普通空格接下划线仍只按正文挤压。
            String underline = """
                    <w:r><w:rPr><w:u w:val="single"/></w:rPr><w:t xml:space="preserve">    </w:t></w:r>""";
            for (int width : List.of(65, 56)) {
                String labels = fill.formatted((216 - width) * 20, "甲：", "乙丙  ", underline);
                var form = docs.input(labels, "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", classic.getBytes(UTF_8)), PAGE, zh);
                try (var file = docs.pdf(DocxDocument.open(form))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    require(y.get("丙").equals(y.get("甲")) && Math.abs(x.get("乙") - x.get("甲")
                                    - (width == 65 ? 40 : 36)) < .1, "尾部填写线影响了标签位置 " + width + x + y);
                }
            }
            // 末尾为右括号、右括号加分号时分别需 125、130 磅。再窄 1 twip 时，替代禁排使金额整体移行。
            for (boolean alternate : List.of(false, true)) {
                String options = alternate ? classic.replace("<w:compat>",
                        "<w:compat><w:useAltKinsokuLineBreakRules/>") : classic;
                for (String end : List.of("）", "）；", "）；丁")) for (int less : List.of(0, 1)) {
                    int width = end.equals("）") ? 125 : 130;
                    String amount = fill.formatted((216 - width) * 20 + less, "甲，乙（丙）", "元整（￥    " + end, "");
                    var form = docs.input(amount, "", rel("cfg", "settings", "settings.xml"),
                            Map.of("word/settings.xml", options.getBytes(UTF_8)), PAGE, zh);
                    try (var file = docs.pdf(DocxDocument.open(form))) {
                        var y = positions(file, true);
                        require(y.get("整").equals(y.get("甲")) && (y.get("￥") > y.get("整")) == (alternate && less == 1)
                                        && (end.equals("）") || y.get("￥").equals(y.get("；"))),
                                "行尾标点悬挂改变了金额的断行 " + alternate + end + less + y);
                    }
                }
            }
            String marked = latin.replace("efgh.</w:t></w:r>", "efgh.</w:t></w:r>"
                    + "<w:bookmarkStart w:id=\"7\" w:name=\"Point\"/><w:bookmarkEnd w:id=\"7\"/>");
            for (int mode : List.of(14, 15)) {
                var settings = Map.of("word/settings.xml", compress.formatted(W, mode).getBytes(UTF_8));
                for (String body : List.of(latin, marked)) {
                    var sample = docs.input(body, "", rel("cfg", "settings", "settings.xml"), settings, PAGE, zh);
                    try (var file = docs.pdf(DocxDocument.open(sample))) {
                        var y = positions(file, true);
                        require(y.get("a").equals(y.get("h")) == (mode == 15) && y.get("h").equals(y.get("."))
                                        && y.get("A") < y.get("H") && y.get("I") < y.get("Q"),
                                "启用标点压缩后段尾半角句号的悬挂受兼容模式影响，空书签不影响断行 " + mode + y);
                    }
                }
            }
            // 旧版繁中，行中已占用的标点空白与实际悬挂时可借出的空白须分开计算。
            String traditional = suffix.formatted(1, "甲乙丙。戊己，").replace("3420", "3020")
                    + suffix.formatted(1, "一二三四五六、七八").replace("3420", "3010");
            var tw = docs.input(traditional, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", compress.formatted(W, 14).getBytes(UTF_8)),
                    PAGE, styles.replace("ja-JP", "zh-TW"));
            try (var file = docs.pdf(DocxDocument.open(tw))) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("己") - 57) < .1 && Math.abs(x.get("，") - 67) < .1
                                && Math.abs(x.get("、") - 70) < .1
                                && y.get("一").equals(y.get("、")) && y.get("七") > y.get("、"),
                        "繁中段末标点应压缩行内字距，仅自动折行处借出四分之一字宽 " + x + " " + y);
            }
            for (String locale : List.of("en-US", "ja-JP", "ko-KR", "zh-CN")) {
                String separated = suffix.formatted(0, "WW A ……").replace("3420", "3560");
                String face = styles.replace("ja-JP", locale);
                try (var file = docs.pdf(DocxDocument.open(docs.input(separated, "", "", Map.of(), PAGE, face)))) {
                    var y = positions(file, true);
                    require(y.get("W") < y.get("…") && (y.get("A") < y.get("…")) != locale.equals("zh-CN"),
                            "西文空格后的省略号应按文字语言处理，简体中文保留行首禁排 " + locale + y);
                }
            }
            String bracket = "填写\u00a0（采购部门名称）";
            checkMixedLine(docs, minchoZh, 15, 8800, bracket, "填", "门", "名");
            checkMixedLine(docs, minchoZh, 15, 8860, bracket, "填", "部", "门");
            if (docs.hasFont("times.ttf")) {
                checkMixedLine(docs, zh, 15, 8860, bracket, "填", "门", "名");
                try (var file = docs.pdf(DocxDocument.open(docs.input(para("型Ⅱ番"), "", "", Map.of(), PAGE, styles)))) {
                    var x = positions(file);
                    require(Math.abs(x.get("番") - x.get("型") - 16.465) < .05,
                            "缺省 hAnsi 的罗马数字应使用 Times New Roman 的字宽 " + x);
                }
            }
            // Word 将默认西文字体语言标成中日韩时，即使用同一套字，数字和字母两侧也不再加空。
            String pair = """
                    <w:p><w:pPr><w:autoSpaceDE w:val="%1$d"/><w:autoSpaceDN w:val="%1$d"/></w:pPr>
                    <w:r><w:rPr><w:lang w:val="en-US"/></w:rPr><w:t>甲%2$s乙%3$s丙</w:t></w:r></w:p>
                    """;
            for (String lang : List.of("ja-JP", "zh-CN", "zh-TW", "ko-KR", "en-US", "und", "ja-invalid_tag")) {
                String defaults = mincho.replace("<w:lang ", "<w:lang w:val=\"" + lang + "\" ");
                var sample = docs.input(pair.formatted(1, "6", "A") + pair.formatted(0, "7", "B"),
                        "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", rules.getBytes(UTF_8)), PAGE, defaults);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var x = positions(file);
                    double gap = List.of("en-US", "und", "ja-invalid_tag").contains(lang) ? 2.5 : 0;
                    require(Math.abs(x.get("6") - x.get("7") - gap) < .05
                                    && Math.abs(x.get("A") - x.get("B") - 3 * gap) < .05,
                            "中西文自动间距应辨别文档西文语言和文字块语言 " + lang + x);
                }
            }
            // 兼容单位两侧分别接受数字和西文字母间距。带括号符号以及全角英数不加入该组。
            String unitText = """
                    <w:p><w:pPr><w:autoSpaceDN w:val="%1$d"/><w:autoSpaceDE w:val="%2$d"/></w:pPr>
                      <w:r><w:t>1㎡2　A㎏B　3㈱4　CｍD</w:t></w:r></w:p>
                    """;
            for (int digits : List.of(0, 1)) {
                int latinFlag = 1 - digits;
                var sample = docs.input(unitText.formatted(digits, latinFlag), "", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", rules.getBytes(UTF_8)), PAGE, mincho);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var x = positions(file);
                    require(Math.abs(x.get("2") - x.get("1") - (x.get("4") - x.get("3")) - digits * 5) < .05
                                    && Math.abs(x.get("B") - x.get("A") - (x.get("D") - x.get("C")) - latinFlag * 5) < .05,
                            "兼容单位应分别按 autoSpaceDN 和 autoSpaceDE 计距 " + x);
                }
            }
            String middle = """
                    <w:p><w:pPr><w:autoSpaceDN/></w:pPr><w:r><w:t>支1・介2あ</w:t></w:r></w:p>
                    <w:p><w:pPr><w:autoSpaceDE/></w:pPr><w:r><w:t>型Ⅱ番</w:t></w:r></w:p>
                    <w:p><w:pPr><w:autoSpaceDN w:val="0"/></w:pPr><w:r><w:t>援3ー護4い</w:t></w:r></w:p>
                    <w:p><w:pPr><w:ind w:right="3320"/><w:kinsoku/></w:pPr>
                      <w:r><w:t>甲乙丙丁（　有</w:t></w:r></w:p>
                    """;
            try (var file = docs.pdf(DocxDocument.open(docs.input(middle, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", rules.getBytes(UTF_8)), PAGE, mincho)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("1") - x.get("3") - 2.5) < .05 && Math.abs(x.get("・") - x.get("ー") - 2.5) < .05
                        && Math.abs(x.get("あ") - x.get("い") - 7.5) < .05,
                        "数字与日文间隔号之间不得额外留空，假名和汉字仍应尊重 autoSpaceDN " + x);
                require(Math.abs(x.get("番") - x.get("型") - 20) < .05,
                        "罗马数字不应在 autoSpaceDE 下额外留出半角间隔 " + x);
                require(y.get("（").equals(y.get("有")) && y.get("（") > y.get("丁"),
                        "禁排左括号之后的全角空格不能让左括号落到上一行末尾 " + y);
            }
            // 日文两端对齐的混排行，先比较在「月」后断开和压入整个日期的代价。
            String date = "　データガバナンス法（Data Governance Act。以下「DGA」という。）は、2022年6月23日に発効し、その後の調査を行う。";
            String bodyStyle = mincho.replace("<w:sz w:val=\"20\"/>", "<w:sz w:val=\"21\"/><w:kern w:val=\"2\"/>");
            checkMixedLine(docs, bodyStyle, 15, 2056, date, "法", "月", "3");
            checkMixedLine(docs, bodyStyle, 15, 1996, date, "法", "3", "日");
            String csv = "甲" + "文".repeat(9) + "、" + "日".repeat(11) + "Python"
                    + "字".repeat(11) + "。形式変換、CSV乙";
            checkMixedLine(docs, bodyStyle, 15, 1214, csv, "甲", "換", "C");
            checkMixedLine(docs, bodyStyle, 15, 974, csv, "甲", "V", "乙");
            String gaps = """
                    <w:p><w:pPr><w:jc w:val="both"/></w:pPr><w:r>
                      <w:t>第一章の総則と%s検証に関する取り決めその他の検討を行う手段についてはこの規則の実施に必要な事項を含む。</w:t>
                    </w:r></w:p>
                    """;
            String fixed = rules.replace("compressPunctuation", "doNotCompress")
                    .replace("<w:compat>", "<w:compat><w:useFELayout/><w:balanceSingleByteDoubleByteWidth/>");
            var spaced = docs.input(gaps.formatted("（Sign In）") + gaps.formatted("（２） 甲"), "",
                    rel("a", "settings", "settings.xml"), Map.of("word/settings.xml", fixed.getBytes(UTF_8)),
                    PAGE.replace("4800", "5480").replace("2400", "4000"), styles);
            try (var file = docs.pdf(DocxDocument.open(spaced))) {
                var x = positions(file);
                require(Math.abs(x.get("I") - x.get("S") - 27.5f) < .2f
                                && Math.abs(x.get("甲") - x.get("）") - 15) < .6f,
                        "无自动间距的日文行仍应拉开英文词间空格，编号后平衡的半角空格保持原宽 " + x);
            }
            String cited = """
                    <w:p><w:pPr><w:autoSpaceDN/></w:pPr><w:r><w:t>甲</w:t></w:r>
                      <w:r><w:rPr><w:vertAlign w:val="superscript"/></w:rPr><w:footnoteReference w:id="7"/></w:r>
                      <w:r><w:t>乙</w:t></w:r></w:p>
                    <w:p><w:pPr><w:autoSpaceDN/></w:pPr><w:r><w:t>丙</w:t></w:r>
                      <w:r><w:rPr><w:vertAlign w:val="superscript"/></w:rPr><w:t>1</w:t></w:r>
                      <w:r><w:t>丁</w:t></w:r></w:p>
                    <w:p><w:pPr><w:autoSpaceDN w:val="0"/></w:pPr><w:r><w:t>戊</w:t></w:r>
                      <w:r><w:rPr><w:vertAlign w:val="superscript"/></w:rPr><w:t>1</w:t></w:r>
                      <w:r><w:t>己</w:t></w:r></w:p>
                    """;
            String note = """
                    <w:footnotes xmlns:w="%s"><w:footnote w:id="7">
                      <w:p><w:r><w:footnoteRef/><w:t>注</w:t></w:r></w:p></w:footnote></w:footnotes>
                    """.formatted(W);
            var reference = docs.input(cited, "", rel("f", "footnotes", "footnotes.xml"),
                    Map.of("word/footnotes.xml", note.getBytes(UTF_8)), PAGE, bodyStyle);
            try (var file = docs.pdf(DocxDocument.open(reference))) {
                var x = positions(file);
                float tight = x.get("己") - x.get("戊");
                require(Math.abs(x.get("乙") - x.get("甲") - tight) < .1
                                && Math.abs(x.get("丁") - x.get("丙") - tight - 4.25f) < .1,
                        "只有手打上标参与自动中西文间距，脚注号两侧都不应增加空隙 " + x);
            }
        }
        if (!docs.hasFont("Simsun.ttc")) return;
        String cn = STYLES.replace("w:ascii=\"Calibri\"", "w:ascii=\"宋体\" w:eastAsia=\"宋体\" w:hAnsi=\"宋体\"")
                .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"20\"/><w:lang w:eastAsia=\"zh-CN\"/>");
        trackedPunctuation(cn);
        hangingLastLine();
        String punctuation = """
                <w:p><w:pPr><w:jc w:val="both"/><w:ind w:right="3080"/>
                  <w:kinsoku w:val="%d"/><w:overflowPunct w:val="%d"/></w:pPr>
                  <w:r><w:t>甲乙丙丁戊己%s庚辛</w:t></w:r></w:p>
                """;
        String config = """
                <w:settings xmlns:w="%s"><w:characterSpacingControl w:val="doNotCompress"/>
                  <w:compat><w:compatSetting w:name="compatibilityMode"
                    w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>
                </w:settings>
                """.formatted(W);
        quotedWordCompression(cn, config);
        chineseFields(cn, config);
        mixedChineseWidths(cn, config);
        for (int k = 0; k <= 1; k++) {
            for (int overflow = 0; overflow <= 1; overflow++) {
                var input = docs.input(punctuation.formatted(k, overflow, "℃"), "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", config.getBytes(UTF_8)), PAGE, cn);
                try (var file = docs.pdf(DocxDocument.open(input))) {
                    var y = positions(file, true);
                    require(y.get("庚") > y.get("甲") && y.get("℃").equals(y.get(overflow == 1 ? "甲" : "庚"))
                                    && y.get("己").equals(y.get(overflow == 0 && k == 1 ? "庚" : "甲")),
                            "简体中文的禁排和行末悬挂相互独立，冲突时按悬挂开关处理 " + k + "/" + overflow + y);
                }
            }
        }
        String narrowBox = """
                <w:p><w:pPr><w:overflowPunct/><w:kinsoku/><w:jc w:val="both"/></w:pPr>
                  <w:r><w:t>甲乙丙丁戊己庚辛壬，子丑</w:t></w:r></w:p>
                """;
        for (int width : new int[]{90, 96}) {
            String drawing = rectangle("<wp:wrapNone/>", width, 42, 0).replace("</wps:wsp>",
                    "<wps:txbx><w:txbxContent>" + narrowBox + "</w:txbxContent></wps:txbx>"
                            + "<wps:bodyPr lIns=\"0\" rIns=\"0\" tIns=\"0\" bIns=\"0\"/></wps:wsp>");
            String framed = "<w:p>" + drawing + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(framed, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config.replace("doNotCompress", "compressPunctuation")
                            .replace("<w:compat>", "<w:compat><w:useFELayout/>").getBytes(UTF_8)), PAGE, cn)))) {
                var y = positions(file, true);
                require(y.get("壬").equals(y.get("，")) && y.get("，").equals(y.get("甲")) == (width == 96),
                        "文本框内标点允许压缩，不能悬到框外 " + width + y);
            }
        }
        englishLineBreaks(cn);
        if (docs.hasFont("times.ttf")) {
            mixedIdentifier();
            // 两个连续的行尾空格分属两个 run。两端对齐试排应同时忽略这两个空格。
            String words = """
                    <w:p><w:pPr><w:jc w:val="both"/></w:pPr>
                      <w:r><w:t xml:space="preserve">This is a line with some words and a few more at the very end of this case. </w:t></w:r>
                      <w:r><w:t xml:space="preserve"> ABZ following words go here.</w:t></w:r></w:p>
                    """;
            String roman = STYLES.replace("Calibri", "Times New Roman").replace("w:val=\"18\"", "w:val=\"24\"");
            for (int width : new int[]{375, 378}) {
                try (var file = docs.pdf(DocxDocument.open(docs.input(words, "", rel("conf", "settings", "settings.xml"),
                        Map.of("word/settings.xml", MODERN), PAGE.replace("4800", "" + (width * 20 + 480)), roman)))) {
                    var y = positions(file, true);
                    require(y.get("Z").equals(y.get("T")) == (width == 378), "连续空格后的整词适配错误 " + y);
                }
            }
        }
        String limits = """
                <w:settings xmlns:w="%s"><w:noLineBreaksBefore w:lang="zh-CN" w:val="·。乙甲首"/>
                <w:noLineBreaksAfter w:lang="zh-CN" w:val="·末"/></w:settings>
                """.formatted(W);
        String narrow = """
                <w:p><w:pPr><w:ind w:right="3100"/>%s</w:pPr><w:r><w:t>文文文文文</w:t></w:r>
                <w:r><w:rPr>%s</w:rPr><w:t>%s文文文</w:t></w:r></w:p>
                """;
        String custom = narrow.formatted("", "", "文首") + narrow.formatted("", "", "末文")
                + narrow.formatted("", "<w:lang w:eastAsia=\"ja-JP\"/>", "文甲")
                + narrow.formatted("<w:kinsoku w:val=\"0\"/>", "", "文乙") + narrow.formatted("<w:overflowPunct w:val=\"0\"/>", "", "文，")
                + narrow.formatted("<w:overflowPunct/>", "", "文。") + narrow.formatted("<w:overflowPunct/>", "", "文！")
                + """
                <w:p><w:r><w:t>正文山</w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>·</w:t></w:r>
                <w:r><w:t>水风光</w:t></w:r></w:p>
                """;
        var restricted = docs.input(custom, "", rel("cfg", "settings", "settings.xml"),
                Map.of("word/settings.xml", limits.getBytes(UTF_8)), PAGE.replace("2400", "4800"), cn);
        var controlled = DocxDocument.open(restricted);
        try (var file = docs.pdf(controlled)) {
            var x = positions(file);
            require(x.get("首") > 21 && x.get("末") < 13 && x.get("甲") < 13 && x.get("乙") < 13
                            && x.get("，") < 13 && x.get("。") > 71 && x.get("！") < 13,
                    "自定义行首行尾应按文字语言替代默认集合，并受段落开关控制 " + x);
        }
        // 自定义集合的顺序影响 Word 实际查找。与上一例分别验证非升序、升序的配置。
        String swapped = limits.replace("·。乙甲首", "，戊");
        String unsorted = narrow.formatted("", "", "文，") + narrow.formatted("", "", "文戊");
        try (var file = docs.pdf(DocxDocument.open(docs.input(unsorted, "", rel("cfg", "settings", "settings.xml"),
                Map.of("word/settings.xml", swapped.getBytes(UTF_8)), PAGE, cn)))) {
            var x = positions(file);
            require(x.get("，") < 13 && x.get("戊") < 13, "对非升序禁排表应保留 Word 原序查找结果 " + x);
        }
        String spaces = "\u00a0".repeat(4);
        String nb = para("名" + spaces + "称") + para("A" + spaces + "B")
                + "<w:p><w:r><w:t>C</w:t></w:r><w:bookmarkStart w:id=\"6\" w:name=\"start\"/>"
                + "<w:bookmarkEnd w:id=\"6\"/><w:r><w:t>" + spaces + "D</w:t></w:r></w:p>"
                + "<w:p><w:r><w:t>E</w:t></w:r><w:r><w:rPr><w:color w:val=\"AA0022\"/></w:rPr>"
                + "<w:t>" + spaces + "F</w:t></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(nb, "", "", Map.of(), PAGE, cn)))) {
            var x = positions(file);
            require(Math.abs(x.get("称") - x.get("名") - 50) < .05 && Math.abs(x.get("B") - x.get("A") - 25) < .05
                            && Math.abs(x.get("D") - x.get("C") - 25) < .05 && Math.abs(x.get("F") - x.get("E") - 45) < .05
                            && new PDFTextStripper().getText(file).contains("名" + spaces + "称"),
                    "宋体不换行空格应按前文区分东亚和西文宽度，保留原字符 " + x);
        }
        String western = "<w:p><w:r><w:rPr><w:rFonts w:ascii=\"宋体\" w:eastAsia=\"宋体\" w:hAnsi=\"宋体\"/>"
                + "<w:sz w:val=\"20\"/></w:rPr><w:t>名" + spaces + "称</w:t></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(western)))) {
            var x = positions(file);
            require(Math.abs(x.get("称") - x.get("名") - 30) < .05,
                    "仅切换文字字体不应启用东亚版式下的不换行空格宽度 " + x);
        }
        String mixed = "甲，乙，丙丁戊己" + "中".repeat(14) + "1前后测试文本";
        for (int mode : new int[]{14, 15}) checkMixedLine(docs, cn, mode, 5820, mixed, "己", "甲", "1");
        String paragraph = """
                <w:p><w:pPr><w:ind w:right="%d"/><w:jc w:val="both"/><w:overflowPunct w:val="%d"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:eastAsia="宋体"/><w:sz w:val="24"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                """;
        String settings = """
                <w:settings xmlns:w="%s"><w:characterSpacingControl w:val="compressPunctuation"/>
                  <w:themeFontLang w:eastAsia="zh-CN"/></w:settings>
                """.formatted(W);
        String body = paragraph.formatted(2220, 1, "甲乙丙丁戊己庚辛，子丑")
                + paragraph.formatted(2340, 0, "壹、贰叁肆伍陆柒。捌玖");
        var doc = DocxDocument.open(docs.input(body, "", rel("a", "settings", "settings.xml"),
                Map.of("word/settings.xml", settings.getBytes(UTF_8))));
        try (var file = docs.pdf(doc)) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("，") - x.get("甲") - 99) < .05f && y.get("子") > y.get("，"),
                    "悬挂标点的空白未分配给行内字间距");
            require(Math.abs(x.get("。") - x.get("壹") - 93) < .05f && Math.abs(x.get("贰") - x.get("壹") - 21) < .05f
                    && y.get("捌") > y.get("。"), "禁止悬挂时应先压行尾空白，再压行内顿号");
        }
        String hanging = paragraph.formatted(2220, 1, "春夏秋冬梅兰竹菊，")
                .replace("</w:p>", "<w:bookmarkStart w:id=\"2\" w:name=\"End\"/><w:bookmarkEnd w:id=\"2\"/></w:p>")
                + "<w:p><w:hyperlink w:anchor=\"End\"><w:r><w:t>后</w:t></w:r></w:hyperlink></w:p>";
        var withBookmark = DocxDocument.open(docs.input(hanging, "", rel("a", "settings", "settings.xml"),
                Map.of("word/settings.xml", settings.getBytes(UTF_8))));
        try (var file = docs.pdf(withBookmark)) {
            var y = positions(file, true);
            require(y.get("春").equals(y.get("，")) && y.get("后") - y.get("春") < 18,
                    "悬挂标点后的书签不能多占一行");
            var link = (PDAnnotationLink) Lists.first(file.getPage(0).getAnnotations());
            require(link.getDestination() instanceof PDPageDestination dest && dest.retrievePageNumber() == 0,
                    "段末书签仍须生成可跳转的目标");
        }
        String modern = settings.replace("</w:settings>", """
                <w:compat><w:compatSetting w:name="compatibilityMode"
                  w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat></w:settings>
                """);
        String cells = paragraph.formatted(2620, 0, "甲，乙、丙，丁戊。子丑")
                + paragraph.formatted(2616, 0, "壹，贰、叁，肆伍。陆柒");
        var dense = DocxDocument.open(docs.input(cells, "", rel("a", "settings", "settings.xml"),
                Map.of("word/settings.xml", modern.getBytes(UTF_8))));
        try (var file = docs.pdf(dense)) {
            var y = positions(file, true);
            require(y.get("戊") > y.get("丁") && y.get("伍").equals(y.get("肆")) && y.get("陆") > y.get("伍"),
                    "新版中文两端对齐应在 85 与 85.2 磅之间改变三处标点的压缩取舍");
        }
        String run = """
                <w:r><w:rPr><w:rFonts w:ascii="宋体" w:eastAsia="宋体"/><w:sz w:val="%d"/>
                <w:kern w:val="%d"/><w:lang w:eastAsia="%s"/></w:rPr><w:t>%s</w:t></w:r>
                """;
        String feCompat = "<w:compat><w:useFELayout/></w:compat>";
        String implicit = "<w:p>" + run.formatted(24, 0, "zh-CN", "甲，乙，【丙").replace("<w:kern w:val=\"0\"/>", "")
                + "</w:p><w:p>" + run.formatted(24, 0, "zh-CN", "丁，【戊") + "</w:p>";
        for (String defaults : List.of("", "<w:rPrDefault/>")) {
            String base = "<w:styles xmlns:w=\"" + W + "\"><w:docDefaults>" + defaults + "</w:docDefaults></w:styles>";
            var marks = DocxDocument.open(docs.input(implicit, "", "", Map.of(), PAGE, base));
            try (var file = docs.pdf(marks)) {
                var x = positions(file);
                require(Math.abs(x.get("丙") - x.get("乙") - (defaults.isEmpty() ? 30 : 36)) < .05f
                        && Math.abs(x.get("戊") - x.get("丁") - 36) < .05f,
                        "隐式标点字距不得越过空的 rPrDefault 或显式 kern=0 " + x);
            }
        }
        String pairs = "<w:p>" + run.formatted(24, 24, "zh-CN", "甲：") + run.formatted(20, 2, "zh-CN", "〔乙")
                + "</w:p><w:p>" + run.formatted(24, 25, "zh-CN", "丙，《丁")
                + "</w:p><w:p>" + run.formatted(24, 2, "ja-JP", "戊：、己")
                + "</w:p><w:p>" + run.formatted(24, 2, "zh-CN", "庚：、辛") + "</w:p>";
        // 提供了默认字符属性但没有东亚版式时，单独开启 kern 不会挤压东亚标点。
        String permitted = "<w:noPunctuationKerning w:val=\"0\"/>";
        for (String flags : List.of("", permitted, feCompat, permitted + feCompat, "<w:noPunctuationKerning/>" + feCompat)) {
            boolean enabled = flags.equals(feCompat) || flags.equals(permitted + feCompat);
            String options = "<w:settings xmlns:w=\"" + W + "\">" + flags + "</w:settings>";
            var marks = DocxDocument.open(docs.input(pairs, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", options.getBytes(UTF_8))));
            try (var file = docs.pdf(marks)) {
                var x = positions(file);
                require(Math.abs(x.get("乙") - x.get("甲") - (enabled ? 28 : 34)) < .05f
                        && Math.abs(x.get("辛") - x.get("庚") - (enabled ? 30 : 36)) < .05f
                        && Math.abs(x.get("丁") - x.get("丙") - 36) < .05f
                        && Math.abs(x.get("己") - x.get("戊") - 36) < .05f,
                        "PDF 未区分东亚标点字偶距开关、字号下限和语言，或跨字号时借错半字空白 " + flags);
            }
        }
    }
}

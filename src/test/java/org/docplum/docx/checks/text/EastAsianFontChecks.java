package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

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
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.rel;

/** 东亚字体槽、拼音、双行合一、假名与字形宽度。 */
public record EastAsianFontChecks(DocxFixtures docs) {
    public void run() throws IOException {
        eastAsianRuns();
        eastAsianFonts();
    }

    private void eastAsianRuns() throws IOException {
        rubyText();
        digitForms();
        String fit = "<w:r><w:rPr><w:fitText w:id=\"%s\" w:val=\"600\"/>%s</w:rPr><w:t>%s</w:t></w:r>";
        String pair = "<w:r><w:rPr><w:eastAsianLayout w:id=\"7\" w:combine=\"1\" w:combineBrackets=\"round\"/>"
                + "</w:rPr><w:t>%s</w:t></w:r>";
        String body = "<w:p>" + fit.formatted(1, "<w:spacing w:val=\"200\"/>", "AB")
                + fit.formatted(1, "<w:b/>", "CD") + fit.formatted(2, "", "EF")
                + "<w:r><w:t>G</w:t></w:r></w:p>"
                + "<w:p>" + pair.formatted("甲乙") + pair.formatted("丙丁") + "<w:r><w:t>Z</w:t></w:r></w:p>"
                + "<w:p><w:r><w:rPr><w:rFonts w:ascii=\"MS Mincho\"/><w:sz w:val=\"21\"/>"
                + "<w:vertAlign w:val=\"superscript\"/></w:rPr><w:t>363</w:t></w:r>"
                + "<w:r><w:rPr><w:rFonts w:ascii=\"Aptos\"/><w:sz w:val=\"24\"/>"
                + "<w:vertAlign w:val=\"superscript\"/></w:rPr><w:t>H</w:t></w:r>"
                + "<w:r><w:rPr><w:rFonts w:ascii=\"仿宋_GB2312\"/><w:sz w:val=\"24\"/>"
                + "<w:vertAlign w:val=\"subscript\"/></w:rPr><w:t>J</w:t></w:r></w:p>";
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("E") - x.get("A") - 30) < .1f && Math.abs(x.get("G") - x.get("E") - 30) < .1f,
                    "同编号共享一个指定宽度，换编号重新计宽，不能再叠加缓存字距");
            require(y.get("丙") > y.get("甲") && Math.abs(x.get("甲") - x.get("丙")) < .1f
                    && x.get("甲") > x.get("(") && x.get("丁") < x.get(")") && x.get(")") < x.get("Z"),
                    "双行合一应在一对括号内按上下两行读出，后续正文接在右括号外");
            var sizes = fontSizes(file);
            require(text(file, 1).contains("363") && sizes.get("6") == 6.5f,
                    "明朝体 10.5 磅的上标应按半磅取整，不能丢字 " + sizes);
            require(sizes.get("H") == 7 && sizes.get("J") == 6, "Aptos 上标与仿宋下标应按字族缩放 " + sizes);
        }
        String linked = "<w:p><w:fldSimple w:instr=\"HYPERLINK \\l Dest\">%s</w:fldSimple>"
                + "<w:r><w:t>C</w:t></w:r></w:p>"
                + "<w:p><w:pPr><w:pageBreakBefore/></w:pPr><w:bookmarkStart w:id=\"1\" w:name=\"Dest\"/>"
                + "<w:r><w:t>X</w:t></w:r><w:bookmarkEnd w:id=\"1\"/></w:p>";
        for (boolean fixed : new boolean[]{false, true}) {
            String run = fixed ? fit.formatted(7, "", "AB") : "<w:r><w:t>AB</w:t></w:r>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(linked.formatted(run), "", "", Map.of())))) {
                var x = positions(file);
                float advance = x.get("C") - x.get("A");
                require(fixed ? Math.abs(advance - 30) < .1f : advance > 0 && advance < 29,
                        "添加域内链接必须保留实际字宽或显式指定的组宽 " + advance);
                var links = file.getPage(0).getAnnotations().stream().filter(PDAnnotationLink.class::isInstance)
                        .map(PDAnnotationLink.class::cast).toList();
                require(!links.isEmpty(), "定宽与普通文字都应保留链接");
                for (var link : links)
                    require(link.getDestination() instanceof PDPageDestination dest && dest.retrievePageNumber() == 1,
                            "域结果的内部链接应指向书签所在的第二页");
            }
        }
        String vert = "<w:r><w:rPr><w:eastAsianLayout w:id=\"1\" w:vert=\"1\" w:vertCompress=\"1\"/></w:rPr><w:t>%s</w:t></w:r>";
        String mixed = "<w:p>" + vert.formatted("1") + vert.formatted("2")
                + vert.formatted("3").replace("vert=\"1\"", "vert=\"0\"")
                + pair.formatted("甲乙").replace("w:combine=", "w:vert=\"1\" w:combine=")
                + fit.formatted(2, "<w:eastAsianLayout w:vert=\"1\"/>", "AB") + "</w:p>";
        var rotated = DocxDocument.open(docs.modern(mixed));
        try (var file = docs.pdf(rotated)) {
            var angles = new HashMap<String, Float>();
            new PDFTextStripper() {
                @Override protected void processTextPosition(org.apache.pdfbox.text.TextPosition t) {
                    angles.put(t.getUnicode(), t.getDir());
                }
            }.getText(file);
            require(angles.get("1") == 90 && angles.get("2") == 90 && angles.get("3") == 0
                    && angles.get("A") == 0 && angles.get("甲") == 0, "纵横混排方向错误 " + angles);
        }
        String auto = "<w:spacing w:line=\"240\" w:lineRule=\"auto\"/>";
        String along = "<w:p><w:pPr>" + auto + "<w:autoSpaceDE/><w:autoSpaceDN/></w:pPr>%s</w:p>";
        String off = along.replace("<w:autoSpaceDE/><w:autoSpaceDN/>",
                "<w:autoSpaceDE w:val=\"0\"/><w:autoSpaceDN w:val=\"0\"/>");
        String rows = along.formatted(vert.formatted("x"))
                + along.formatted(vert.formatted("甲A")) + off.formatted(vert.formatted("乙B"))
                + along.formatted(vert.formatted("丙1")) + off.formatted(vert.formatted("丁2"));
        String layout = new String(MODERN, UTF_8).replace("<w:compat>", "<w:compat><w:useFELayout/>");
        var sample = docs.input(rows, "", rel("conf", "settings", "settings.xml"),
                Map.of("word/settings.xml", layout.getBytes(UTF_8)));
        try (var file = docs.pdf(DocxDocument.open(sample))) {
            var xpos = positions(file);
            // 90° 文字的 XDirAdj 从页底量起，页面高 120 pt，页顶距 12 pt。
            require(file.getNumberOfPages() == 1 && xpos.get("x") > 102 && xpos.get("x") < 108,
                    "单个旋转窄字不应被横排行高下推 " + xpos);
            require(Math.abs(xpos.get("A") - xpos.get("甲") - 11.25f) < .1f
                            && Math.abs(xpos.get("B") - xpos.get("乙") - 9) < .1f
                            && Math.abs(xpos.get("1") - xpos.get("丙") - 11.25f) < .1f
                            && Math.abs(xpos.get("2") - xpos.get("丁") - 9) < .1f,
                    "旋转前应按段落设置增减中英和中数间距 " + xpos);
        }

        String distributed = "<w:p><w:pPr><w:jc w:val=\"distribute\"/></w:pPr>"
                + fit.formatted(3, "", "AB") + fit.formatted(3, "<w:b/>", "CD") + "</w:p>";
        for (boolean recent : List.of(false, true)) {
            var title = DocxDocument.open(recent ? docs.modern(distributed) : docs.input(distributed, "", "", Map.of()));
            try (var file = docs.pdf(title)) {
                require(Math.abs(positions(file).get("A") - (recent ? 105 : 12)) < .1f,
                        "分散对齐段落里的单个指定总宽组应按兼容模式定位 " + positions(file));
            }
            String spread = "<w:p><w:pPr><w:jc w:val=\"distribute\"/></w:pPr>";
            String border = "<w:bdr w:val=\"single\" w:sz=\"8\" w:space=\"1\" w:color=\"CA2112\"/>";
            String groups = spread + "<w:r><w:t>Z</w:t></w:r>" + fit.formatted(4, "", "ABCDEF") + "</w:p>"
                    + spread + fit.formatted(5, border, "GHIJKL") + "<w:r><w:t>Y</w:t></w:r></w:p>"
                    + spread + fit.formatted(6, "", "MNOPQR") + fit.formatted(7, "", "STUVWX") + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(recent ? docs.modern(groups) : docs.input(groups, "", "", Map.of())))) {
                var x = positions(file);
                require(Math.abs(x.get("A") - 198) < .1f && Math.abs(x.get("G") - 14) < .1f && x.get("Y") > 210,
                        "分散对齐应在指定总宽组与普通文字之间留出余量 " + x);
                require(Math.abs(x.get("M") - (recent ? 90 : 12)) < .1f && Math.abs(x.get("S") - 120) < .1f,
                        "仅含相邻定宽组时，新版整体居中，旧版给末组也保留间隔 " + x);
                var image = new PDFRenderer(file).renderImage(0, 4);
                int right = 0;
                for (int i = 0; i < image.getWidth(); i++) for (int j = 0; j < image.getHeight(); j++) {
                    if ((image.getRGB(i, j) & 0xffffff) == 0xca2112) right = i;
                }
                require(recent ? Math.abs(right - 184) <= 2 : right > 840,
                        "新版定宽组边框应停在组末，旧版延伸到下一字 " + right);
            }
        }
        fittedMetrics(layout);
    }

    private void fittedMetrics(String settings) throws IOException {
        // 混排字距断言需要等宽假名和半宽数字。只有 Gothic 可用时直接选它，避免走比例字库。
        boolean gothic = docs.hasFont("msgothic.ttc")
                && !docs.hasFont("msmincho.ttc");
        String family = gothic ? "ＭＳ ゴシック" : "ＭＳ 明朝";
        String styles = STYLES.replace("w:ascii=\"Calibri\"", "w:ascii=\"" + family + "\" w:eastAsia=\"" + family + "\"")
                .replace("w:val=\"18\"", "w:val=\"16\"");
        String label = """
                <w:p><w:r><w:rPr><w:spacing w:val="80"/><w:fitText w:val="1120" w:id="7"/></w:rPr><w:t>研究計</w:t></w:r>
                  <w:r><w:rPr><w:fitText w:val="1120" w:id="7"/></w:rPr><w:t>画</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(label, "", "", Map.of(), PAGE, styles)))) {
            var tokens = new org.apache.pdfbox.pdfparser.PDFStreamParser(file.getPage(0)).parse();
            var x = positions(file);
            require(tokens.stream().filter(t -> t instanceof org.apache.pdfbox.cos.COSString).count() == 1
                            && text(file, 1).equals("研究計画") && Math.abs(x.get("画") - x.get("研") - 48) < .01f,
                    "等距全角标签应可连续复制，末字无缓存字距也要保留起点 " + x);
        }
        String mixedLabel = label.replace("研究計", """
                研</w:t></w:r><w:r><w:rPr><w:spacing w:val="40"/><w:fitText w:val="1120" w:id="7"/></w:rPr><w:t>究</w:t></w:r>
                <w:r><w:rPr><w:spacing w:val="120"/><w:fitText w:val="1120" w:id="7"/></w:rPr><w:t>計""");
        try (var file = docs.pdf(DocxDocument.open(docs.input(mixedLabel, "", "", Map.of(), PAGE, styles)))) {
            var x = positions(file);
            require(Math.abs(x.get("究") - x.get("研") - 16) < .01f && Math.abs(x.get("計") - x.get("究") - 12) < .01f
                            && Math.abs(x.get("画") - x.get("計") - 20) < .01f,
                    "不等距的定宽文字应保留各自的字间距 " + x);
        }
        String source = """
                <w:p><w:pPr><w:ind w:firstLineChars="500" w:firstLine="200"/></w:pPr>
                  <w:r><w:rPr><w:w w:val="90"/><w:fitText w:val="1440" w:id="1"/></w:rPr><w:t>必要のある具体的事由</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:w w:val="86"/><w:spacing w:val="2"/><w:fitText w:val="2080" w:id="2"/></w:rPr>
                  <w:t>休日における始業及び終業の時</w:t></w:r>
                  <w:r><w:rPr><w:w w:val="86"/><w:spacing w:val="-8"/><w:fitText w:val="2080" w:id="2"/></w:rPr>
                  <w:t>刻</w:t></w:r><w:r><w:t>次</w:t></w:r></w:p>
                <w:p><w:pPr><w:autoSpaceDN/><w:textAlignment w:val="center"/></w:pPr><w:r><w:t>前</w:t></w:r>
                  <w:r><w:rPr><w:fitText w:val="880" w:id="3"/></w:rPr><w:t>12甲乙丙</w:t></w:r></w:p>
                <w:p><w:pPr><w:autoSpaceDN w:val="0"/></w:pPr>
                  <w:r><w:rPr><w:fitText w:val="880" w:id="4"/></w:rPr><w:t>34丁戊己</w:t></w:r></w:p>
                <w:p><w:pPr><w:autoSpaceDN w:val="0"/></w:pPr>
                  <w:r><w:rPr><w:spacing w:val="20"/><w:fitText w:val="480" w:id="6"/></w:rPr><w:t>西7</w:t></w:r>
                  <w:r><w:rPr><w:spacing w:val="10"/><w:fitText w:val="480" w:id="6"/></w:rPr><w:t>東</w:t></w:r>
                  <w:r><w:t>外</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:lineRule="auto"/><w:rPr><w:sz w:val="24"/></w:rPr></w:pPr>
                  <w:r><w:rPr><w:sz w:val="14"/><w:fitText w:val="420" w:id="5"/></w:rPr><w:t>小字典</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="14"/></w:rPr><w:t>同</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="14"/></w:rPr><w:t>末</w:t></w:r></w:p>
                """;
        var options = settings.replace("<w:compat>", "<w:compat><w:balanceSingleByteDoubleByteWidth/>");
        // 未指定字体时，替代字库的自然行高较大。三个基线要在同一页比较。
        var doc = DocxDocument.open(docs.input(source, "", rel("conf", "settings", "settings.xml"),
                Map.of("word/settings.xml", options.getBytes(UTF_8)), PAGE.replace("2400", "4800"), styles));
        try (var file = docs.pdf(doc)) {
            require(file.getNumberOfPages() == 1, "定宽与普通正文基线对照意外分页");
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("必") - 48) < .05f, "字符缩进应按 5 个 90% 全角字位而非后备磅值");
            require(Math.abs(x.get("刻") - x.get("休") - 96.32f) < .1f
                            && Math.abs(x.get("次") - x.get("休") - 104) < .1f,
                    "过大的缓存字距不能挤出定宽组或移动后续文字 " + x);
            float half = x.get("2") - x.get("1");
            require(Math.abs(x.get("乙") - x.get("甲") - 2 * half) < .05f
                            && Math.abs(x.get("甲") - x.get("2") - 1.5f * half) < .05f
                            && Math.abs(x.get("丁") - 2 * x.get("4") + x.get("3")) < .05f,
                    "定宽组应平衡全半角，并保留明示的自动间距开关 " + x);
            require(Math.abs(x.get("東") - x.get("西") - 15) < .1f && Math.abs(x.get("外") - x.get("西") - 24) < .1f,
                    "混排缓存字距与总宽一致时，末字余数不能分摊到前面的数字 " + x);
            require(Math.abs(y.get("前") - y.get("甲")) < .1f
                            && Math.abs(y.get("末") - 2 * y.get("同") + y.get("小")) < .1f,
                    "定宽正文的居中基线与行高应和同字号普通文字一致 " + y);
        }
    }

    private void rubyText() throws IOException {
        String ruby = """
                <w:p><w:pPr><w:spacing w:line="480" w:lineRule="atLeast"/></w:pPr><w:r><w:ruby>
                <w:rubyPr><w:rubyAlign w:val="distributeSpace"/><w:hps w:val="12"/>
                  <w:hpsRaise w:val="24"/><w:hpsBaseText w:val="21"/></w:rubyPr>
                <w:rt><w:r><w:t>ab</w:t></w:r></w:rt>
                <w:rubyBase><w:r><w:t>W</w:t></w:r></w:rubyBase></w:ruby></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(ruby, "", "", Map.of())))) {
            var sizes = fontSizes(file);
            require(sizes.get("W") == 9 && sizes.get("a") == 6, "基文应继承字号，注音保留 hps " + sizes);
            var tokens = new org.apache.pdfbox.pdfparser.PDFStreamParser(file.getPage(0)).parse();
            long strings = tokens.stream().filter(t -> t instanceof org.apache.pdfbox.cos.COSString).count();
            require(strings == 2 && text(file, 1).contains("ab"), "等距注音需保留连续文字，避免复制时插入额外空格");
        }
        String units = ruby.replace("\"12\"", "\"6pt\"").replace("\"24\"", "\"24.0\"");
        try (var normal = docs.pdf(DocxDocument.open(docs.input(ruby, "", "", Map.of())));
             var same = docs.pdf(DocxDocument.open(docs.input(units, "", "", Map.of())))) {
            require(fontSizes(same).get("a") == 6 && java.util.Arrays.equals(
                            normal.getPage(0).getContents().readAllBytes(), same.getPage(0).getContents().readAllBytes()),
                    "等值半磅和显式磅值不应改变注音的字号或位置");
        }
        String mixed = ruby.replace("<w:t>W</w:t>", "<w:rPr><w:sz w:val=\"32\"/></w:rPr><w:t>W</w:t>")
                .replace("ab", "a</w:t></w:r><w:r><w:rPr><w:sz w:val=\"14\"/></w:rPr><w:t>b");
        try (var file = docs.pdf(DocxDocument.open(docs.input(mixed, "", "", Map.of())))) {
            var sizes = fontSizes(file);
            require(sizes.get("W") == 16 && sizes.get("a") == 6 && sizes.get("b") == 7,
                    "不同字号的注音不能合并，显式基文字号应优先 " + sizes);
        }
        // rt 在 XML 中早于 rubyBase。显式和继承的基文字号均不能被注音字号替换。
        for (String base : List.of("", "<w:rPr><w:sz w:val=\"32\"/></w:rPr>")) {
            String item = ruby.replace("<w:t>ab</w:t>", "<w:rPr><w:sz w:val=\"10\"/></w:rPr><w:t>a</w:t>")
                    .replace("<w:t>W</w:t>", base + "<w:t>W</w:t>");
            String indented = item.replace("<w:pPr>", "<w:pPr><w:ind w:firstLineChars=\"200\"/>")
                    .replace("<w:t>W</w:t>", "<w:t>M</w:t>");
            try (var file = docs.pdf(DocxDocument.open(docs.input(item + indented, "", "", Map.of())))) {
                var x = positions(file);
                require(Math.abs(x.get("M") - x.get("W") - (base.isEmpty() ? 18 : 32)) < .1,
                        "段首注音应按基文字号计算字符缩进 " + x);
            }
        }
    }

    private void digitForms() throws IOException {
        if (!docs.hasFont("Calibri.ttf")) return;
        String row = """
                <w:p xmlns:e="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:r><w:rPr><w:sz w:val="40"/>%s</w:rPr><w:t>444%s</w:t></w:r></w:p>
                """;
        String form = "<e:numForm e:val=\"oldStyle\"/><e:numSpacing e:val=\"proportional\"/>";
        String body = row.formatted(form, "A")
                + row.formatted(form.replace("oldStyle", "lining").replace("proportional", "tabular"), "B")
                + row.formatted("", "C") + row.formatted(form, "D");
        for (boolean enabled : new boolean[]{true, false}) {
            String settings = new String(MODERN, UTF_8);
            if (!enabled) settings = settings.replace("</w:compat>", """
                    <w:compatSetting w:name="enableOpenTypeFeatures" w:uri="http://schemas.microsoft.com/office/word"
                      w:val="0"/></w:compat>""");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)))))) {
                var x = positions(file);
                float delta = x.get("A") - x.get("B");
                require(Math.abs(x.get("A") - x.get("D")) < .01 && Math.abs(x.get("B") - x.get("C")) < .01
                                && (enabled ? delta > 1 : Math.abs(delta) < .01)
                                && text(file, 1).equals("444A444B444C444D"),
                        "旧式比例数字须按 run 选择并保留原码位，开关 " + enabled + " " + x);
            }
        }
    }

    // 半角假名的半浊点有自己的进宽，组合半浊点没有。两者都要和基字一起保留原文。
    private void boldGraphemes() throws IOException {
        String row = """
                <w:p><w:pPr><w:spacing w:line="420" w:lineRule="exact"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="%1$s" w:hAnsi="%1$s" w:eastAsia="%1$s" w:hint="eastAsia"/>
                    %2$s<w:sz w:val="20"/><w:lang w:eastAsia="ja-JP"/></w:rPr><w:t>X%3$sZ</w:t></w:r></w:p>""";
        for (var family : List.of("ＭＳ Ｐゴシック", "Meiryo")) {
            boolean simulated = !family.equals("Meiryo");
            String name = simulated ? "msgothic.ttc" : "meiryob.ttc";
            if (!docs.hasFont(name)) continue;
            for (boolean bold : List.of(false, true)) {
                var advances = new HashMap<String, Float>();
                for (String group : List.of("ﾌ", "ﾌﾟ", "ﾌﾟﾌﾟﾌﾟ", "プ", "プ")) {
                    String body = row.formatted(family, bold ? "<w:b/>" : "", group);
                    try (var doc = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                        var x = positions(doc);
                        var y = positions(doc, true);
                        require(text(doc, 1).equals("X" + group + "Z") && y.values().stream()
                                        .allMatch(value -> Math.abs(value - y.get("X")) < .01),
                                "半浊点改变了基线或复制文字 " + family + " " + y);
                        advances.put(group, x.get("Z") - x.get("X"));
                    }
                }
                require(Math.abs(advances.get("プ") - advances.get("プ")) < .01f,
                        "零宽附标重复增加进宽 " + advances);
                if (simulated) {
                    require(Math.abs(advances.get("ﾌﾟ") - advances.get("ﾌ") - (bold ? 2.5f : 2.3047f)) < .01f
                                    && Math.abs(advances.get("ﾌﾟﾌﾟﾌﾟ") - advances.get("ﾌﾟ") - (bold ? 16.3281f : 15.5469f)) < .01f,
                            "独立字位的模拟粗体进宽错误 " + advances);
                }
            }
        }
    }

    private void eastAsianFonts() throws IOException {
        boldGraphemes();
        // 10.5 磅的 0.05 字和 0.25 字都落在半个 twip 上，截到 1/4096 磅后取整方向不同。
        String partial = """
                <w:p><w:pPr><w:ind w:leftChars="5" w:firstLineChars="25"/></w:pPr>
                  <w:r><w:t>P</w:t><w:br/><w:t>Q</w:t></w:r></w:p>
                """;
        var standard = STYLES.replace("w:val=\"18\"", "w:val=\"21\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(partial, "", "", Map.of(), PAGE, standard)))) {
            var x = positions(file);
            require(Math.abs(x.get("P") - 15.15f) < .005f && Math.abs(x.get("Q") - 12.5f) < .005f,
                    "左右缩进和首行字符缩进应分别取整");
        }
        // 直接文字和超链接显示同一字号，但首行缩进分别取文字和隐式起始标记。
        // 段尾标记、空串和书签都不替代起始标记。复杂域读取显式 begin 的字号。
        String starts = """
                <w:p><w:pPr><w:ind w:firstLineChars="152"/><w:rPr><w:sz w:val="30"/></w:rPr></w:pPr>
                  <w:r><w:rPr><w:sz w:val="18"/></w:rPr><w:t/></w:r>
                  <w:r><w:rPr><w:sz w:val="28"/></w:rPr><w:t>A</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:firstLineChars="152" w:firstLine="426"/></w:pPr>
                  <w:bookmarkStart w:id="0" w:name="Top"/><w:bookmarkEnd w:id="0"/>
                  <w:hyperlink w:anchor="Top"><w:r><w:rPr><w:sz w:val="28"/></w:rPr><w:t>B</w:t></w:r></w:hyperlink></w:p>
                <w:p><w:pPr><w:ind w:hangingChars="152"/></w:pPr>
                  <w:sdt><w:sdtContent><w:r><w:rPr><w:sz w:val="28"/></w:rPr><w:t>C</w:t><w:br/>
                  <w:t>D</w:t></w:r></w:sdtContent></w:sdt></w:p>
                <w:p><w:pPr><w:ind w:firstLineChars="152"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="20"/></w:rPr><w:fldChar w:fldCharType="begin"/></w:r>
                  <w:r><w:instrText> PAGE </w:instrText></w:r><w:r><w:fldChar w:fldCharType="separate"/></w:r>
                  <w:r><w:rPr><w:sz w:val="32"/></w:rPr><w:t>1</w:t></w:r>
                  <w:r><w:fldChar w:fldCharType="end"/></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(starts, "", "", Map.of(), PAGE,
                STYLES.replace("w:val=\"18\"", "w:val=\"24\""))))) {
            var x = positions(file);
            require(Math.abs(x.get("A") - 33.3f) < .03f && Math.abs(x.get("B") - 30.25f) < .03f
                            && Math.abs(x.get("C") - 12) < .03f && Math.abs(x.get("D") - 30.25f) < .03f
                            && Math.abs(x.get("1") - 27.2f) < .03f, "段首来源与实际字符缩进 " + x);
        }
        String spacedIndent = """
                <w:p><w:pPr><w:ind w:firstLineChars="200" w:firstLine="800"/></w:pPr>
                  <w:r><w:rPr><w:spacing w:val="15"/></w:rPr><w:t>A</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:firstLineChars="200"/></w:pPr>
                  <w:r><w:rPr><w:spacing w:val="-10"/></w:rPr><w:t>B</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:firstLine="400"/></w:pPr>
                  <w:r><w:rPr><w:spacing w:val="15"/></w:rPr><w:t>C</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:left="800" w:hanging="800" w:hangingChars="200"/></w:pPr>
                  <w:r><w:rPr><w:spacing w:val="15"/></w:rPr><w:t>D</w:t><w:tab/><w:t>E</w:t>
                  <w:br/><w:t>F</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:firstLineChars="200" w:firstLine="800"/></w:pPr>
                  <w:r><w:rPr><w:spacing w:val="15"/><w:w w:val="80"/></w:rPr><w:t>漢</w:t></w:r></w:p>
                """;
        for (boolean balance : new boolean[]{false, true}) {
            String settings = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:useFELayout/>"
                    + (balance ? "<w:balanceSingleByteDoubleByteWidth/>" : "") + "</w:compat></w:settings>";
            var sample = DocxDocument.open(docs.input(spacedIndent, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE, STYLES));
            float positive = balance ? 21 : 19.5f, negative = balance ? 16 : 17;
            try (var file = docs.pdf(sample)) {
                var x = positions(file);
                require(Math.abs(x.get("A") - 12 - positive) < .05f && Math.abs(x.get("B") - 12 - negative) < .05f
                        && Math.abs(x.get("C") - 32) < .05f, "首行字符缩进与字距、磅值冲突 " + x);
                require(Math.abs(x.get("D") - 12) < .05f && Math.abs(x.get("E") - x.get("A")) < .05f
                        && Math.abs(x.get("F") - x.get("A")) < .05f, "悬挂缩进与隐式制表位须计入首字字距 " + x);
                require(Math.abs(x.get("漢") - (12 + positive - 3.6f)) < .05f, "首字缩放应只作用于字宽，保留字距 " + x);
            }
            String normal = STYLES.replace("</w:styles>", """
                    <w:style w:type="paragraph" w:default="1" w:styleId="Body">
                      <w:rPr><w:spacing w:val="15"/></w:rPr>
                    </w:style></w:styles>""");
            String inset = """
                    <w:p><w:pPr><w:ind w:leftChars="200" w:rightChars="100"/></w:pPr>
                      <w:r><w:rPr><w:spacing w:val="0"/><w:sz w:val="20"/></w:rPr><w:t>A</w:t></w:r></w:p>
                    <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="481"/></w:tabs>
                      <w:ind w:left="480" w:hanging="480"/></w:pPr>
                      <w:r><w:tab/><w:tab/><w:t>B</w:t></w:r></w:p>
                    """;
            var tracked = DocxDocument.open(docs.input(inset, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE, normal));
            try (var file = docs.pdf(tracked)) {
                var x = positions(file);
                require(Math.abs(x.get("A") - 12 - positive) < .01f, "左右字符缩进应使用正文样式的字距 " + x);
                require(Math.abs(x.get("B") - 36.05f) < .01f, "不应跳过距隐式悬挂位置仅一缇的制表位 " + x);
            }
        }
        String boxes = """
                <w:p><w:pPr><w:spacing w:line="420" w:lineRule="exact"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:eastAsia="MS Gothic" w:hint="eastAsia"/><w:b/><w:sz w:val="21"/></w:rPr>
                    <w:t>☐☐</w:t></w:r>
                  <w:r><w:t>Z</w:t></w:r></w:p>
                """;
        var checked = DocxDocument.open(docs.input(boxes, "", "", Map.of())).withMissingSymbol(DocxDocument.MissingSymbol.BLANK);
        require(checked.warnings().isEmpty(), "有 Unicode 编码的方框不应受私用符号缺字配置影响");
        String line = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:eastAsia="%s"/><w:sz w:val="%d"/></w:rPr><w:t>%s</w:t></w:r>
                </w:p>
                """;
        if (docs.hasFont("msgothic.ttc")) {
            try (var file = docs.pdf(checked)) {
                // Word 的 MS Gothic 10.5 磅模拟粗体前进 10.705 磅，连续两字后为 33.41 磅。
                require(text(file, 1).equals("☐☐Z") && Math.abs(positions(file).get("Z") - 33.41f) < .03f,
                        "方框未保留原字形或未计入模拟粗体字距");
                require(Math.abs(positions(file, true).get("☐") - 28.878f) < .015f, "固定行距的模拟粗体基线有偏移");
                var image = new PDFRenderer(file).renderImage(0, 24);
                int y = Math.round((positions(file, true).get("☐") - 4) * 24);
                float coverage = 0;
                for (int x = 12 * 24; x < 22 * 24; x++) coverage += 1 - (image.getRGB(x, y) & 255) / 255f;
                require(Math.abs(coverage / 48 - .764f) < .025f, "MS Gothic 勾选框的加粗边宽与 Word 不符");
            }
            String simulated = """
                    <w:p><w:r><w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic"/>
                      <w:b/><w:sz w:val="24"/></w:rPr><w:t>A B&#xA0;C</w:t></w:r></w:p>
                    """;
            try (var file = docs.pdf(DocxDocument.open(docs.input(simulated, "", "", Map.of())))) {
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("A") - 12.234375f) < .03f
                        && Math.abs(x.get("C") - x.get("B") - 12.234375f) < .03f,
                        "模拟粗体只为文字增加进宽，不换行空格和普通空格等宽");
            }
            String balanced = """
                    <w:p><w:pPr><w:ind w:firstLineChars="500"/></w:pPr>
                      <w:r><w:rPr><w:rFonts w:ascii="Times New Roman" w:eastAsia="MS Gothic"/>
                        <w:b/><w:sz w:val="24"/></w:rPr><w:t xml:space="preserve">  字</w:t></w:r></w:p>
                    """;
            String settings = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:useFELayout/>"
                    + "<w:balanceSingleByteDoubleByteWidth/></w:compat></w:settings>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(balanced, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE, standard)))) {
                require(Math.abs(positions(file).get("字") - 85.4f) < .04f,
                        "带两半角空格的五字缩进应与同字号模拟粗体的六个全角字等宽 " + positions(file));
            }
            String hanging = """
                    <w:p><w:pPr><w:ind w:leftChars="94" w:hangingChars="412"/></w:pPr>
                      <w:r><w:rPr><w:rFonts w:eastAsia="MS Gothic"/><w:b/></w:rPr><w:t>口</w:t><w:br/></w:r>
                      <w:r><w:rPr><w:rFonts w:eastAsia="MS Gothic"/></w:rPr><w:t>日</w:t></w:r>
                    </w:p>
                    """;
            String rows = hanging + line.formatted("MS Gothic", 24, "甲") + line.formatted("MS Gothic", 26, "乙")
                    + line.formatted("MS Gothic", 24, "丙");
            try (var file = docs.pdf(DocxDocument.open(docs.input(rows, "<w:docGrid w:type=\"lines\" w:linePitch=\"312\"/>",
                    "", Map.of(), PAGE, standard)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("口") - 21.85f) < .005f && Math.abs(x.get("日") - 65.95f) < .005f,
                        "悬挂缩进的模拟粗体进宽只影响续行");
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("丙") - y.get("甲") - 46.8f) < .02f,
                        "MS Gothic 在 15.6 磅网格内，12 磅占一格，13 磅占两格");
            }
            String zero = line.replace("w:line=\"240\" w:lineRule=\"auto\"", "w:line=\"0\" w:lineRule=\"atLeast\"");
            String positive = zero.replace("w:line=\"0\"", "w:line=\"20\"");
            String mixed = zero.formatted("MS Gothic", 20, "甲") + zero.formatted("MS Gothic", 20, "乙")
                    + positive.formatted("MS Gothic", 20, "丙") + positive.formatted("MS Gothic", 20, "丁");
            try (var plain = docs.pdf(DocxDocument.open(docs.input(mixed, "", "", Map.of(), PAGE, standard)));
                 var file = docs.pdf(DocxDocument.open(docs.input(mixed, "<w:docGrid w:type=\"lines\" w:linePitch=\"360\"/>",
                         "", Map.of(), PAGE, standard)))) {
                var y = positions(file, true);
                var natural = positions(plain, true);
                float step = natural.get("乙") - natural.get("甲");
                require(step < 15 && Math.abs(y.get("乙") - y.get("甲") - step) < .02f
                        && Math.abs(y.get("丁") - y.get("丙") - 18) < .02f, "显式零最小行距应取自然行高，正值仍对齐网格 " + y);
            }
        }
        if (docs.hasFont("Songti.ttc")) {
            String table = """
                    <w:fonts xmlns:w="%s"><w:font w:name="SimSun"><w:altName w:val="宋体"/></w:font></w:fonts>
                    """.formatted(W);
            String rows = line.formatted("宋体", 24, "甲") + line.formatted("SimSun", 24, "乙")
                    + line.formatted("Songti SC", 24, "丙") + line.formatted("Songti SC", 24, "丁");
            var source = docs.input(rows, "<w:docGrid w:type=\"lines\" w:linePitch=\"312\"/>",
                    rel("fonts", "fontTable", "fontTable.xml"), Map.of("word/fontTable.xml", table.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("乙") - y.get("甲") - 15.6f) < .02f
                        && Math.abs(y.get("丁") - y.get("丙") - 31.2f) < .02f,
                        "用宋体-简代画宋体时应沿用宋体行框，显式指定宋体-简时保留自身行框");
            }
        }
        if (docs.hasFont("Simsun.ttc")) {
            String mixed = """
                    <w:p><w:r><w:rPr><w:rFonts w:eastAsia="宋体"/></w:rPr><w:t>甲</w:t></w:r>
                      <w:r><w:rPr><w:rFonts w:eastAsia="新宋体"/></w:rPr><w:t>乙</w:t></w:r></w:p>
                    """;
            try (var file = docs.pdf(DocxDocument.open(docs.input(mixed, "", "", Map.of())))) {
                var resources = file.getPage(0).getResources();
                boolean song = false, newSong = false;
                for (var name : resources.getFontNames()) {
                    String family = resources.getFont(name).getName();
                    song |= family.endsWith("+SimSun");
                    newSong |= family.endsWith("+NSimSun");
                }
                require(song && newSong && text(file, 1).equals("甲乙"), "字体集合中同文件的两个成员未分别嵌入");
            }
        }
    }
}

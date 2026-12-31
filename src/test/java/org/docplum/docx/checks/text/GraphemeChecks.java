package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.text.RunFonts;
import org.docplum.docx.internal.typography.font.FontIndex;
import org.docplum.docx.internal.typography.shaping.GlyphShaper;
import org.docplum.docx.internal.typography.shaping.HarfBuzz;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.characterFonts;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.PdfProbe.vectorOutlines;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;

/** 变体选择符、附标、回落字形与地区字形。 */
public record GraphemeChecks(DocxFixtures docs) {
    public void run() throws IOException {
        variationSelectors();
        graphemeOwners();
        colorFontLineMetrics();
        languageForms();
    }

    private void variationSelectors() throws IOException {
        String selector = Character.toString(0xe0101);
        String split = """
                <w:p><w:r><w:t>11</w:t></w:r>
                  <w:r><w:rPr><w:b/><w:sz w:val="45"/><w:rtl/></w:rPr><w:t>%s</w:t></w:r>
                  <w:r><w:t>A</w:t></w:r></w:p>""".formatted(selector);
        try (var doc = docs.pdf(DocxDocument.open(docs.modern(split + para("11B") + para("&#xFE00;1&#xFE0F;C"))))) {
            var x = positions(doc);
            require(text(doc, 1).equals("11" + selector + "A11B1\ufe0fC") && x.containsKey("1" + selector)
                            && x.containsKey("1\ufe0f") && Math.abs(x.get("A") - x.get("B")) < .02f,
                    "跨 run 的选择符随基本字复制，不单独占宽或影响后续字形 " + x);
        }
        if (docs.hasFont("NotoSansMongolian-Regular.ttf")) {
            String row = """
                    <w:p><w:r><w:rPr><w:rFonts w:hAnsi="Noto Sans Mongolian"/></w:rPr><w:t>%s</w:t></w:r>
                      <w:r><w:t>%s</w:t></w:r></w:p>""";
            String a = "\u1820", selected = a + "\u180b";
            String body = row.formatted(a, "A") + row.formatted(selected, "B")
                    + row.formatted(a + a, "C") + row.formatted(selected + a, "D");
            try (var doc = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var x = positions(doc);
                float isolated = x.get("A") - x.get("B"), initial = x.get("C") - x.get("D");
                require(isolated > 0 && initial > isolated
                                && text(doc, 1).equals(a + "A" + selected + "B" + a + a + "C" + selected + a + "D"),
                        "蒙古文第一变体选择符在独立形和词首形会改变不同的进宽 " + x);
            }
        }
        if (!docs.hasFont("msmincho.ttc")) return;
        String ivs = "辻" + Character.toString(0xe0100);
        String row = """
                <w:p><w:r><w:rPr><w:rFonts w:eastAsia="MS Mincho"/>%s</w:rPr><w:t>%s</w:t></w:r></w:p>""";
        String body = row.formatted("", "辻" + ivs)
                + row.formatted("<w:fitText w:id=\"1\" w:val=\"540\"/>", ivs)
                + row.formatted("<w:eastAsianLayout w:id=\"2\" w:combine=\"1\"/>", ivs);
        try (var doc = docs.pdf(DocxDocument.open(docs.modern(body)))) {
            var paths = vectorOutlines(doc);
            require(text(doc, 1).equals("辻" + ivs.repeat(3)) && paths.size() == 4 && !paths.get(1).isEmpty()
                            && !Lists.first(paths).equals(paths.get(1)) && paths.get(1).equals(paths.get(2))
                            && paths.get(1).equals(paths.get(3)),
                    "正文、定宽和双行合一须使用同一异体字形，不能丢失选择符或拆开字素");
        }
    }

    private void colorFontLineMetrics() throws IOException {
        var names = docs.fontNames();
        if (names.stream().noneMatch(n -> n.equals("seguiemj.ttf") || n.startsWith("segoe_ui_emoji_"))
                || !names.contains("seguisym.ttf")) return;
        String body = para("A") + """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="%1$s" w:hAnsi="%1$s"/><w:b/><w:sz w:val="64"/><w:lang w:val="pl-PL"/></w:rPr>
                <w:t>%2$s</w:t></w:r></w:p>""" + para("Z");
        String styles = STYLES.replace("w:line=\"240\" w:lineRule=\"exact\"",
                "w:after=\"160\" w:line=\"259\" w:lineRule=\"auto\"").replace("w:val=\"18\"", "w:val=\"22\"");
        // 同一 hhea 数值，Word 的两行基线差分别为 67.44 和 76.56 pt。
        for (String face : List.of("Segoe UI Emoji", "Segoe UI Symbol")) {
            var source = docs.input(body.formatted(face, "P"), "", "", Map.of("word/settings.xml", MODERN), PAGE, styles);
            try (var doc = docs.pdf(DocxDocument.open(source))) {
                var y = positions(doc, true);
                float gap = y.get("Z") - y.get("A");
                require(Math.abs(gap - (face.endsWith("Emoji") ? 67.44f : 76.56f)) < .3f,
                        "行高应保留实际字面的度量来源 " + face + " " + y);
            }
        }
        // 同一物理面只作缺字回退时，保留原有行框。比较字面明确指定和回退的同一字符。
        for (String family : List.of("Segoe UI Emoji", "Arial")) {
            var source = docs.input(body.formatted(family, "🟢"), "", "", Map.of("word/settings.xml", MODERN), PAGE, styles);
            try (var doc = docs.pdf(DocxDocument.open(source).withFontFallback("Arial", "Segoe UI Emoji"))) {
                var y = positions(doc, true);
                float gap = y.get("Z") - y.get("A");
                require(y.containsKey("🟢") && Math.abs(gap - (family.equals("Arial") ? 76.42f : 67.44f)) < .3f,
                        "分层彩色字体的直接匹配与缺字回退需区分 " + family + " " + y);
            }
        }
    }

    // Courier New 的单独 U+0301 有自己的 hmtx 进宽。异字号附标应保留原样式、与基字同行且不挤走 Z。
    private void mixedMarkSizes() throws IOException {
        if (!docs.hasFont("Courier New.ttf") && !docs.hasFont("cour.ttf")) return;
        String part = """
                <w:r><w:rPr><w:rFonts w:ascii="Courier New" w:hAnsi="Courier New"/>
                <w:sz w:val="%d"/></w:rPr><w:t>%s</w:t></w:r>""";
        // 旧版的空格前断点不能落在空格与附标之间。4 磅连首字都放不下，8 磅只够首字。
        byte[] legacy = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"14\"").getBytes(UTF_8);
        String markedSpace = part.formatted(24, "W ").replace("<w:t>", "<w:t xml:space=\"preserve\">")
                + part.formatted(32, "\u0301") + part.formatted(24, "Z");
        for (int width : List.of(80, 160, 450)) {
            String row = """
                    <w:p><w:pPr><w:spacing w:line="400" w:lineRule="exact"/>
                    <w:ind w:right="%d"/></w:pPr>%s</w:p>""".formatted(4320 - width, markedSpace);
            var source = docs.input(row, "", "", Map.of("word/settings.xml", legacy));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("W\u0301Z")
                                && y.keySet().containsAll(List.of("W", " ", "\u0301", "Z"))
                                && y.get(" ").equals(y.get("\u0301")) && y.get("W") <= y.get(" ")
                                && (width == 450 ? y.get("W").equals(y.get("Z")) : y.get(" ") < y.get("Z")),
                        "异字号附标须随空格换行并保留后文 " + width + " " + y);
            }
        }
        if (docs.hasFont("msmincho.ttc")) mixedMarkSpacing(part);
        // 定宽组的末字可以被推远，零进宽的附标必须始终跟在基字后面。
        for (int width : List.of(239, 240, 241, 1200)) {
            String fit = part.replace("</w:rPr>", "<w:fitText w:id=\"1\" w:val=\"" + width + "\"/></w:rPr>");
            String row = "<w:p>" + fit.formatted(20, "e") + fit.formatted(32, "\u0301")
                    + fit.formatted(20, "Z") + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(row)))) {
                var x = positions(file);
                float base = Math.min(width / 40f, 6);
                require(x.keySet().containsAll(List.of("e", "\u0301", "Z"))
                                && Math.abs(x.get("\u0301") - x.get("e") - base) < .01
                                && Math.abs(x.get("Z") - x.get("e") - (width / 20f - base)) < .01
                                && fontSizes(file).get("\u0301") == 16,
                        "定宽文字只应在字簇之间分配字距 " + width + " " + x);
            }
        }
        // 注音较宽时也只在基字之间分配间距。附标的字号不能改变基字的落点。
        String ruby = """
                <w:p><w:pPr><w:spacing w:line="840" w:lineRule="atLeast"/></w:pPr><w:r><w:ruby>
                <w:rubyPr><w:rubyAlign w:val="%s"/><w:hps w:val="20"/><w:hpsRaise w:val="40"/></w:rubyPr>
                <w:rt>%s</w:rt><w:rubyBase>%s</w:rubyBase></w:ruby></w:r></w:p>
                """;
        for (String align : List.of("distributeLetter", "distributeSpace", "center")) {
            String layer = part.formatted(20, "0123456789");
            String first = part.formatted(20, "e"), last = part.formatted(20, "Z");
            var plain = docs.modern(ruby.formatted(align, layer, first + last));
            var marked = docs.modern(ruby.formatted(align, layer, first + part.formatted(32, "\u0301") + last));
            try (var before = docs.pdf(DocxDocument.open(plain)); var after = docs.pdf(DocxDocument.open(marked))) {
                var a = positions(before);
                var b = positions(after);
                require(Math.abs(b.get("\u0301") - b.get("e") - 6) < .01
                                && Math.abs(a.get("e") - b.get("e")) < .01 && Math.abs(a.get("Z") - b.get("Z")) < .01,
                        "注音分散对齐不能拆开字簇 " + align + " " + a + " " + b);
            }
        }
        for (int width : List.of(80, 120, 121, 359, 360, 361)) {
            String row = """
                    <w:p><w:pPr><w:spacing w:line="360" w:lineRule="exact"/>
                    <w:ind w:right="%d"/></w:pPr><w:bookmarkStart w:id="1" w:name="Root"/>
                    <w:bookmarkEnd w:id="1"/>%s<w:hyperlink w:anchor="Root">%s</w:hyperlink>%s</w:p>
                    """.formatted(4320 - width, part.formatted(20, "Xe"), part.formatted(32, "\u0301"),
                            part.formatted(20, "Z"));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(row)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(y.keySet().containsAll(List.of("e", "\u0301", "Z")) && y.get("e").equals(y.get("\u0301"))
                                && x.get("e") < x.get("\u0301") && fontSizes(file).get("\u0301") == 16
                                && (width == 361 ? y.get("e").equals(y.get("Z")) && Math.abs(x.get("Z") - x.get("\u0301")) < .01
                                        : y.get("e") < y.get("Z")),
                        "同簇异字号的进宽、基线或临界断行不符 " + width + " " + x + " " + y);
                require(file.getPage(0).getAnnotations().stream().filter(a -> a instanceof PDAnnotationLink link
                                && link.getRectangle().getWidth() > 0).count() == 1,
                        "只在附标上的链接没有附着到字素");
            }
        }
    }

    private void mixedMarkSpacing(String western) throws IOException {
        String jp = """
                <w:r><w:rPr><w:rFonts w:ascii="ＭＳ 明朝" w:hAnsi="ＭＳ 明朝" w:eastAsia="ＭＳ 明朝"/>
                <w:sz w:val="%d"/><w:lang w:eastAsia="ja-JP"/></w:rPr><w:t>%s</w:t></w:r>""";
        String row = """
                <w:p><w:pPr><w:autoSpaceDE/><w:autoSpaceDN/><w:ind w:right="%d"/></w:pPr>%s</w:p>""";
        // 同一字簇不可拆。独立字面在簇尾是否计入中西文间距，取决于最后一个字面的类别和字号。
        String body = row.formatted(3920, western.formatted(24, "e") + western.formatted(32, "\u0301") + jp.formatted(24, "甲"))
                + row.formatted(3870, jp.formatted(24, "か") + jp.formatted(32, "\u3099") + western.formatted(24, "1"))
                + row.formatted(0, jp.formatted(24, "は") + jp.formatted(20, "\u309a") + western.formatted(24, "B"));
        var rules = new String(MODERN, UTF_8).replace("<w:compat>", "<w:compat><w:useFELayout/>");
        var doc = docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                Map.of("word/settings.xml", rules.getBytes(UTF_8)), PAGE, STYLES);
        try (var file = docs.pdf(DocxDocument.open(doc))) {
            var x = positions(file);
            var y = positions(file, true);
            require(y.get("e").equals(y.get("甲")) && y.get("か").equals(y.get("\u3099"))
                            && y.get("か") < y.get("1") && Math.abs(x.get("B") - x.get("は") - 14.5) < .02,
                    "异字号组合附标的断点与实排字距必须一致 " + x + y);
        }
    }

    private void markedSpaces() throws IOException {
        String line = """
                <w:p><w:pPr><w:jc w:val="both"/></w:pPr>
                  <w:r><w:t>A B %s) C</w:t><w:br/><w:t>Z</w:t></w:r></w:p>""";
        // 首字都是半角空格。附标用空格作底字，选择符和连接控制本身不产生可见文字。
        for (String suffix : List.of("", "\u0301", "\u0301\ufe0f", "\ufe0f", "\u200d", "\u034f")) {
            try (var file = docs.pdf(DocxDocument.open(docs.modern(line.formatted(suffix))))) {
                var x = positions(file);
                float gap = x.get(")") - x.get("B");
                require(suffix.startsWith("\u0301") ? gap < 20 : gap > 40,
                        "两端对齐须区分带附标的文字簇与词间空格 " + x);
            }
        }
        String body = """
                <w:p><w:r><w:t>D \u0301</w:t><w:br/><w:t>E \u0308</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:right="4000"/></w:pPr><w:r><w:t>A B \u0327C</w:t></w:r></w:p>""";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
            var y = positions(file, true);
            require(y.keySet().containsAll(List.of(" \u0301", " \u0308", " \u0327"))
                            && y.get("D").equals(y.get(" \u0301")) && y.get("E").equals(y.get(" \u0308"))
                            && y.get("A") < y.get("B") && y.get("B").equals(y.get(" \u0327"))
                            && y.get("B").equals(y.get("C")),
                    "行尾和换行前不能省略空格上的附标，词内字簇不能充当自动断点 " + y);
        }
    }

    private void implicitLastResort() throws IOException {
        var last = Path.of("/System/Library/Fonts/LastResort.otf");
        var fallback = Path.of("/System/Library/Fonts/Supplemental/Arial Unicode.ttf");
        var batang = docs.findFont("batang.ttc");
        if (batang.isEmpty() || !Files.isRegularFile(last) || !Files.isRegularFile(fallback)) return;
        // Batang 只含韩文基字。候选池中的区段占位字体在真正覆盖浊音的字体之前。
        String body = """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Batang" w:hAnsi="Batang" w:eastAsia="Batang"/>
                  <w:lang w:eastAsia="ko-KR"/></w:rPr><w:t>바\uff9e바\uff9f</w:t></w:r></w:p>""";
        var result = new ByteArrayOutputStream();
        DocxDocument.open(docs.modern(body)).withLayoutFonts(batang.get(), last, fallback).writePdf(result);
        try (var file = Loader.loadPDF(result.toByteArray())) {
            require(text(file, 1).equals("바\uff9e바\uff9f"), "隐式占位字体不能阻断实际字形回退或吞掉浊音");
        }
    }

    private void halfwidthVoicing() throws IOException {
        boolean batang = docs.hasFont("batang.ttc");
        boolean mincho = docs.hasFont("msmincho.ttc");
        if (!batang || !mincho) return;
        // 空格后的半角浊音是独立字位，韩文不能随它换面；假名的组合保持原字素。
        String body = """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Batang" w:hAnsi="Batang" w:eastAsia="Batang"/></w:rPr>
                  <w:t>각 \uff9e</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Batang" w:hAnsi="Batang" w:eastAsia="Batang"/></w:rPr>
                  <w:t>바\uff9f</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:rFonts w:eastAsia="ＭＳ 明朝"/></w:rPr><w:t>ｶﾞﾊﾟカ\u3099</w:t></w:r></w:p>""";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
            var faces = characterFonts(file);
            require(text(file, 1).equals("각\uff9e바\uff9fｶﾞﾊﾟカ\u3099")
                            && faces.getOrDefault("바", "").contains("Batang")
                            && faces.containsKey("ｶﾞ") && faces.containsKey("ﾊﾟ") && faces.containsKey("カ\u3099"),
                    "半角浊音丢失、改变基字字面或拆开假名 " + faces);
        }
    }

    private void voicingSpacing() throws IOException {
        if (!docs.hasFont("msgothic.ttc")) return;
        String run = """
                <w:r><w:rPr><w:rFonts w:ascii="ＭＳ ゴシック" w:eastAsia="ＭＳ ゴシック" w:hint="eastAsia"/>
                <w:spacing w:val="%d"/><w:sz w:val="24"/><w:lang w:eastAsia="ja-JP"/>%s</w:rPr><w:t>%s</w:t></w:r>
                """;
        String settings = """
                <w:settings xmlns:w="%s"><w:compat><w:useFELayout/><w:balanceSingleByteDoubleByteWidth/>
                <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
                </w:compat></w:settings>""".formatted(W);
        String body = "<w:p><w:bookmarkStart w:id=\"1\" w:name=\"Here\"/><w:bookmarkEnd w:id=\"1\"/>"
                + run.formatted(10, "", "ｶ") + "<w:hyperlink w:anchor=\"Here\">" + run.formatted(20, "", "ﾞ")
                + "</w:hyperlink>" + run.formatted(10, "", "ﾊﾟ終") + "</w:p>";
        for (int grid : List.of(-1, 0, 1)) {
            String section = PAGE + "<w:docGrid w:type=\"linesAndChars\" w:linePitch=\"400\" w:charSpace=\""
                    + 4096 * grid + "\"/>";
            var sample = docs.input(body, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), section, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var x = positions(file);
                require(text(file, 1).equals("ｶﾞﾊﾟ終") && x.containsKey("ｶﾞ") && x.containsKey("ﾊﾟ")
                                && Math.abs(x.get("ﾊﾟ") - x.get("ｶﾞ") - 13.5f - grid) < .05f
                                && Math.abs(x.get("終") - x.get("ﾊﾟ") - 13 - grid) < .05f
                                && file.getPage(0).getAnnotations().stream().filter(a -> a instanceof PDAnnotationLink link
                                && Math.abs(link.getRectangle().getWidth() - 13.5f - grid) < .05f).count() == 1,
                        "半角浊音应独立计距，仍保留字素、文字和跨 run 链接 " + grid + " " + x);
            }
        }
        // 固定总宽的缓存不能预先改变字素轮廓或自然宽。
        String fit = "<w:fitText w:val=\"900\" w:id=\"1\"/>";
        Map<String, Float> original = null;
        for (int spacing : List.of(0, 15)) {
            String line = "<w:p>" + run.formatted(spacing, fit, "ｷｬﾝﾊﾟｽ") + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(line)))) {
                var x = positions(file);
                if (original == null) original = x;
                else require(x.equals(original), "定宽组合不能重复计入半角浊音字距 " + x + " " + original);
            }
        }
    }

    private void graphemeOwners() throws IOException {
        implicitLastResort();
        halfwidthVoicing();
        voicingSpacing();
        markedSpaces();
        mixedMarkSizes();
        var scriptFonts = RunFonts.drawing("Calibri", "Meiryo", "", false,
                new RunFonts.RunLanguages("en-US", "ja-JP", "hi-IN"));
        var unicode = UnicodeLayout.select(DocxDocument.UnicodeBackend.AUTO);
        var spacing = unicode.shapingScript(" \u093e", scriptFonts);
        require(spacing.code().equals("Deva") && spacing.tag().equals("en-US") && !spacing.rtl()
                        && unicode.shapingScript(" \u09be", scriptFonts).code().equals("Beng")
                        && unicode.shapingScript("A\u093e", scriptFonts).equals(unicode.script('A', scriptFonts))
                        && unicode.shapingScript(" \u0301क", scriptFonts).equals(unicode.script(' ', scriptFonts))
                        && unicode.shapingScript(" \u180b", scriptFonts).equals(unicode.script(' ', scriptFonts))
                        && unicode.shapingScript("神" + Character.toString(0xe0100), scriptFonts).equals(unicode.script('神', scriptFonts))
                        && unicode.shapingScript("👩\u200d💻", scriptFonts).equals(unicode.script(0x1f469, scriptFonts)),
                "字素塑形应保留明示文字系统及语言，中性基字仅从同一字素取得脚本");
        for (Path font : docs.fonts()) {
            if (!font.getFileName().toString().equalsIgnoreCase("Calibri.ttf")) continue;
            var index = Lists.first(FontIndex.read(font));
            try (var face = index.open(); var shaper = new GlyphShaper(index, face, unicode)) {
                if (face.getUnicodeCmapLookup().getGlyphId(0x0e49) != 0) continue;
                String absent = " \u0e49";
                require(!shaper.covers(absent, scriptFonts) && !shaper.usedFallback(),
                        "排除缺少附标的候选字体不能向实际排版报告塑形降级");
                shaper.shape(absent, scriptFonts, false, false, 0);
                require(shaper.usedFallback() && shaper.covers("A", scriptFonts) && shaper.usedFallback(),
                        "实际塑形发生的回退不能被后续查字覆盖");
            }
            break;
        }
        // 空格几乎处处可用，但其后的天城文元音必须同面。被排除的候选仍可供普通字符使用。
        if (Files.isRegularFile(Path.of("/System/Library/Fonts/Supplemental/Arial Unicode.ttf"))
                || docs.hasFont("mangal.ttf")) {
            String body = """
                    <w:p><w:r><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Calibri"/></w:rPr>
                      <w:t>A \u093eB C</w:t></w:r></w:p>""";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var x = positions(file);
                require(text(file, 1).equals("A\u093eBC") && x.containsKey(" \u093e")
                                && x.get("B") > x.get("A") && x.get("C") > x.get("B"),
                        "带占位附标的空格须完整回退，不能污染普通空格 " + x);
            }
        }
        String selected = "1" + Character.toString(0xe0100);
        String form = """
                <w:p><w:sdt><w:sdtPr><w:tag w:val="Value"/><w:text/></w:sdtPr>
                  <w:sdtContent><w:r><w:t>%s</w:t></w:r></w:sdtContent></w:sdt></w:p>
                """.formatted(selected);
        String normal = """
                <w:p><m:oMath><m:r><m:rPr><m:nor/></m:rPr><m:t>%s</m:t></m:r></m:oMath></w:p>
                """.formatted(selected);
        var doc = DocxDocument.open(docs.modern(normal + form));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals(selected.repeat(2)), "公式普通文本或静态控件丢失选择符");
        }
        try (var file = docs.pdf(doc.withInteractiveForms())) {
            var field = file.getDocumentCatalog().getAcroForm(null).getField("Value");
            require(field != null && selected.equals(field.getValueAsString()), "控件字段值没有保留选择符");
            // 把原外观直接放到一张空页，检查真正输出的字形映射，不能只读字段值。
            var page = new org.apache.pdfbox.pdmodel.PDPage();
            file.addPage(page);
            try (var out = new org.apache.pdfbox.pdmodel.PDPageContentStream(file, page)) {
                out.drawForm(Lists.first(field.getWidgets()).getNormalAppearanceStream());
            }
            require(text(file, file.getNumberOfPages()).equals(selected), "控件初始外观没有保留选择符");
        }
        if (docs.hasFont("meiryo.ttc")) {
            String run = """
                    <w:r><w:rPr><w:rFonts w:eastAsia="Meiryo" w:hAnsi="Meiryo"/>
                      <w:eastAsianLayout w:id="2" w:combine="1"/>%s</w:rPr><w:t>%s</w:t></w:r>""";
            String kana = "か\u3099";
            var grouped = DocxDocument.open(docs.modern("<w:p>" + run.formatted("", "か")
                    + run.formatted("<w:color w:val=\"2200BB\"/>", "\u3099") + "</w:p>"));
            try (var file = docs.pdf(grouped)) {
                require(positions(file).containsKey(kana) && text(file, 1).equals(kana),
                        "双行合一把跨 run 的浊点移到了另一行");
            }
        }
        if (!docs.hasFont("Arial Narrow.ttf")) return;
        String span = """
                <w:r><w:rPr><w:rFonts w:ascii="Arial Narrow" w:hAnsi="Arial Narrow"/>%s</w:rPr><w:t>%s</w:t></w:r>""";
        String accent = "i\u0301";
        String body = "<w:p><w:bookmarkStart w:id=\"2\" w:name=\"Here\"/><w:bookmarkEnd w:id=\"2\"/>"
                + span.formatted("", "í") + span.formatted("", "i") + "<w:hyperlink w:anchor=\"Here\">"
                + span.formatted("<w:color w:val=\"882200\"/>", "\u0301") + "</w:hyperlink></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
            var outlines = vectorOutlines(file);
            require(text(file, 1).equals("í" + accent) && outlines.size() == 2
                            && Lists.first(outlines).equals(Lists.last(outlines))
                            && file.getPage(0).getAnnotations().stream().filter(a -> a instanceof PDAnnotationLink).count() == 1,
                    "预组字与跨链接的分解字应使用同一字形并保留原文与链接");
        }
    }

    // 地区字形可能完全等宽。直接比较成品 PDF 中的字形轮廓，同时核对可复制的 Unicode。
    private void languageForms() throws IOException {
        record Pair(String file, String face, String text, String lang, String other, String feature) {}
        for (var pair : List.of(
                new Pair("tahoma.ttf", "Tahoma", "۴۵۶۷", "bidi", "fa-IR", "<w:cs/>"),
                new Pair("calibri.ttf", "Calibri", "б", "val", "ru-RU", ""))) {
            if (!docs.hasFont(pair.file())) continue;
            boolean bidi = pair.lang().equals("bidi");
            String lang = bidi ? "ur-PK" : "sr-Cyrl-RS";
            String styles = STYLES.replace("<w:sz ", "<w:lang w:" + pair.lang() + "=\"" + lang + "\"/><w:sz ")
                    .replace("</w:styles>", """
                            <w:style w:type="character" w:styleId="Other"><w:rPr><w:lang w:%s="%s"/></w:rPr></w:style>
                            </w:styles>""".formatted(pair.lang(), pair.other()));
            String row = """
                    <w:p><w:pPr><w:spacing w:line="480" w:lineRule="exact"/></w:pPr>
                      <w:r><w:rPr>%s<w:rFonts w:ascii="%s" w:hAnsi="%s" w:cs="%s"/>
                      <w:sz w:val="32"/><w:szCs w:val="32"/>%s</w:rPr><w:t>%s</w:t></w:r></w:p>""";
            String other = "<w:rStyle w:val=\"Other\"/>";
            StringBuilder body = new StringBuilder();
            for (String attrs : List.of(bidi ? "<w:lang w:val=\"en-GB\"/>" : "<w:lang w:bidi=\"ar-SA\"/>",
                    other, other + "<w:lang w:" + pair.lang() + "=\"" + (bidi ? "ur-IN" : lang) + "\"/>")) {
                body.append(row.formatted(attrs, pair.face(), pair.face(), pair.face(), pair.feature(), pair.text()));
            }
            try (var doc = docs.pdf(DocxDocument.open(docs.input(body.toString(), "", "", Map.of(), PAGE, styles)))) {
                require(text(doc, 1).equals(pair.text().repeat(3)), "地区字形应能复制回原文 " + pair);
                var outlines = vectorOutlines(doc);
                int n = pair.text().length();
                require(outlines.size() == n * 3, "地区字形数量变化 " + pair);
                for (int i = 0; i < n; i++) {
                    var first = outlines.get(i);
                    require(!first.isEmpty() && first.equals(outlines.get(2 * n + i)), "语言继承或覆盖错误 " + pair);
                    boolean different = !HarfBuzz.version().isEmpty() && pair.text().charAt(i) != '۵';
                    require(first.equals(outlines.get(n + i)) != different, "地区字形错误 " + pair.text().charAt(i));
                }
            }
        }
    }
}

package org.docplum.docx.cli;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.DocxDocument.OpenOptions;
import org.docplum.docx.FallbackLayout;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.LayoutDefaults;
import org.docplum.docx.internal.typography.eastasia.PunctuationPairs;

import org.apache.pdfbox.Loader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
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
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.cli.SourceProbe.WORD;
import static org.docplum.docx.cli.SourceProbe.read;

/** 缺省版式、区域与东亚语言的 CLI 和 SDK 一致性。 */
public record LayoutOptionChecks(DocxFixtures docs) {
    public void run() throws IOException {
        fallbackLayout();
        localeFallback();
        eastAsianLocale();
        characterSpacing();
    }

    private void fallbackLayout() throws IOException {
        String doc = para("A") + """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Arial"/><w:sz w:val="18"/></w:rPr>
                  <w:t>B</w:t></w:r></w:p>
                """;
        String styles = "<w:styles xmlns:w=\"" + W + "\">%s</w:styles>";
        var path = docs.input(doc, "", "", Map.of(), "", styles.formatted(""));
        var word = DocxDocument.open(path);
        var config = OpenOptions.DEFAULT.withFallbackLayout(new FallbackLayout(540, 720, "Calibri", 13.5f));
        var custom = DocxDocument.open(path, config);
        var customDefaults = new LayoutDefaults(540, 720, "Calibri", 13.5f, Locale.ROOT);
        var stylesRead = read(path, customDefaults, config);
        require(stylesRead.style("A").fonts().ascii().equals("Calibri") && stylesRead.style("A").size() == 13.5f
                        && stylesRead.style("B").fonts().ascii().equals("Arial") && stylesRead.style("B").size() == 9,
                "回退版式未应用或覆盖了直接格式");
        var initial = read(path).style("A");
        require(initial.fonts().ascii().equals("Aptos") && initial.size() == 12, "回退配置泄漏到了其他文档");
        try (var a = docs.pdf(word); var b = docs.pdf(custom)) {
            var letter = a.getPage(0).getMediaBox();
            var paper = b.getPage(0).getMediaBox();
            require(letter.getWidth() == 612 && letter.getHeight() == 792 && paper.getWidth() == 540
                    && paper.getHeight() == 720 && text(b, 1).equals("AB"), "PDF 回退纸张或正文错误");
        }
        // 没有 sectPr 和存在空 sectPr 时，一律按调用者的同一份配置处理，不能借用本机纸张。
        var bare = docs.input(doc, "", "", Map.of(), null, styles.formatted(""));
        var a4 = OpenOptions.DEFAULT.withFallbackLayout(new FallbackLayout(595.3f, 841.9f, "Aptos", 12));
        for (var variant : List.of(bare, path)) {
            var usual = DocxDocument.open(variant);
            var selected = DocxDocument.open(variant, a4);
            try (var before = docs.pdf(usual); var after = docs.pdf(selected)) {
                var box = after.getPage(0).getMediaBox();
                require(before.getPage(0).getMediaBox().getWidth() == 612 && box.getWidth() == 595.3f
                        && box.getHeight() == 841.9f, "PDF 不应因缺少节属性而更换配置");
            }
        }
        String normal = "<w:style w:default=\"1\" w:type=\"paragraph\" w:styleId=\"Normal\"/>";
        String size = "<w:docDefaults><w:rPrDefault><w:rPr><w:sz w:val=\"22\"/></w:rPr></w:rPrDefault></w:docDefaults>";
        for (var defined : List.of("", normal, size, size.replace("w:sz ", "w:szCs "))) {
            String page = defined.isEmpty() ? PAGE : "";
            var source = docs.input(doc, "", "", Map.of(), page, styles.formatted(defined));
            var actual = read(source, customDefaults, config);
            boolean implicit = defined.isEmpty() || defined.equals(normal);
            int points = implicit ? 12 : defined.equals(size) ? 11 : 10;
            var first = actual.style("A");
            require(first.size() == points && first.fonts().ascii().equals(implicit ? "Aptos" : "Times New Roman")
                            && actual.document().sections().get(0).paper().width() == (defined.isEmpty() ? 240 : 595.3f),
                    "纸张、默认段落或默认字号应阻止调用方回退，文档自己的默认文字属性仍应生效 " + defined);
        }
        // 同一个 20 磅网格，缺省行距、显式 276 和空段落默认属性的行距不同。
        String grid = "<w:docGrid w:type=\"lines\" w:linePitch=\"400\"/>";
        String two = para("A") + para("B");
        String explicit = two.replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\"276\"/></w:pPr>");
        String empty = styles.formatted("<w:docDefaults><w:pPrDefault/></w:docDefaults>");
        record LineSpacing(String body, String styles, float expected) {}
        for (var sample : List.of(new LineSpacing(two, styles.formatted(""), 31.167f),
                new LineSpacing(explicit, styles.formatted(""), 31), new LineSpacing(two, empty, 20))) {
            var source = docs.input(sample.body(), grid, "", Map.of(), PAGE, sample.styles());
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                require(Math.abs(y.get("B") - y.get("A") - sample.expected()) < .02f,
                        "段落行距应区分缺省、显式行距和空默认属性，预期基线间距 " + sample.expected() + "，实际坐标 " + y);
            }
        }
        String oldSection = "<w:sectPrChange w:id=\"1\"><w:sectPr>" + PAGE + "</w:sectPr></w:sectPrChange>";
        var changed = docs.input(doc, "", "", Map.of(), oldSection, styles.formatted(""));
        require(read(changed, customDefaults, config).document().sections().get(0).paper().width() == 540,
                "修订历史中已被替换的纸张不能阻止应用回退版式");
        String split = "<w:p><w:pPr><w:sectPr>" + PAGE + "</w:sectPr></w:pPr></w:p>";
        var multi = docs.input(para("C") + split + doc, "", "", Map.of(), "", styles.formatted(""));
        require(read(multi, customDefaults, config).style("A").size() == read(multi).style("A").size(),
                "前一节指定纸张时，不应在末节或正文启用回退版式");
        var named = new FallbackLayout(540, 720, "M+ O'Neil & \"宋\"", 12);
        require(named.fontFamily().equals("M+ O'Neil & \"宋\""), "回退字体名称中的标点丢失");
        var out = docs.dir().resolve("回退.PDF");
        Main.convert(new String[] {path.toString(), out.toString(), "--fallback-font", "Calibri",
                "--fallback-size", "13.5", "--fallback-paper", "540x720"});
        byte[] saved = Files.readAllBytes(out);
        try (var cli = Loader.loadPDF(saved); var sdk = docs.pdf(custom)) {
            require(cli.getPage(0).getMediaBox().getWidth() == 540 && cli.getPage(0).getMediaBox().getHeight() == 720
                            && fontSizes(cli).equals(fontSizes(sdk)) && text(cli, 1).equals("AB"),
                    "命令行与库使用的回退版式不一致");
        }
        for (String name : List.of("unknown", "unknown.txt", "report.pdf.tmp")) {
            var invalid = Files.writeString(docs.dir().resolve(name), "prior");
            try {
                Main.convert(new String[] {path.toString(), invalid.toString()});
                throw new AssertionError("应拒绝无效的输出文件名 " + name);
            } catch (IllegalArgumentException expected) {
                require(Files.readString(invalid).equals("prior"), "无效的输出格式不能改写现有文件");
            }
        }
        for (String[] bad : List.of(new String[] {"--fallback-paper", "540xNaN"},
                new String[] {"--east-asian-locale", "zh--CN"}, new String[] {"--east-asian-locale", "en-US"},
                new String[] {"--east-asian-locale", "zh-CN", "--east-asian-locale", "ko-KR"},
                new String[] {"--fallback-locale", "zh--CN"}, new String[] {"--fallback-locale", "und"},
                new String[] {"--fallback-locale", "en-US", "--fallback-locale", "zh-CN"},
                new String[] {"--font-fallback", "Missing"}, new String[] {"--font-fallback", "Missing= "},
                new String[] {"--font-fallback", "Missing=-"}, new String[] {"--font-fallback", "-=Arial"},
                new String[] {"--font-fallback", "=Arial"}, new String[] {"--font-fallback", "X=Y=Z"},
                new String[] {"--fallback-size", "0"}, new String[] {"--fallback-font", " "},
                new String[] {"--interactive-forms", "--interactive-forms"}, new String[] {"--interactive-forms", "false"},
                new String[] {"--refresh-controls", "--refresh-controls"}, new String[] {"--refresh-controls", "false"},
                new String[] {"--style-template"}, new String[] {"--style-template", "--refresh-controls"},
                new String[] {"--style-template", "a", "--style-template", "b"},
                new String[] {"--max-embedded-workbook-bytes"}, new String[] {"--max-embedded-workbook-bytes", "-1"},
                new String[] {"--max-embedded-workbook-bytes", "1M"},
                new String[] {"--max-embedded-workbook-bytes", "9223372036854775808"},
                new String[] {"--max-embedded-workbook-bytes", "1", "--max-embedded-workbook-bytes", "2"},
                new String[] {"--missing-symbol", "drop"}, new String[] {"--missing-symbol"},
                new String[] {"--missing-symbol", "blank", "--missing-symbol", "box"},
                new String[] {"--font"}, new String[] {"--font", " "}, new String[] {"--assets", "a"})) {
            String[] args = new String[bad.length + 2];
            args[0] = path.toString();
            args[1] = out.toString();
            System.arraycopy(bad, 0, args, 2, bad.length);
            try {
                Main.convert(args);
                throw new AssertionError("应拒绝无效回退参数或不匹配的输出选项");
            } catch (IllegalArgumentException expected) {
                require(Arrays.equals(Files.readAllBytes(out), saved), "参数错误时不应改写已有输出");
            }
        }
    }

    private void characterSpacing() throws IOException {
        String body = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1440"/></w:tblGrid><w:tr><w:tc>
                    <w:p><w:pPr><w:jc w:val="both"/><w:rPr><w:lang w:eastAsia="zh-CN"/></w:rPr></w:pPr>
                      <w:r><w:t>每周，每月</w:t></w:r></w:p>
                  </w:tc></w:tr></w:tbl>
                """;
        var choices = List.of("doNotCompress", "compressPunctuation", "compressPunctuationAndJapaneseKana");
        for (String control : List.of("", "doNotCompress", "compressPunctuation", "compressPunctuationAndJapaneseKana")) {
            var source = control.isEmpty() ? docs.modern(body)
                    : docs.input(body, "", rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", settings(control)));
            Table table = (Table) read(source).document().sections().get(0).body().get(0);
            Paragraph first = (Paragraph) table.rows().get(0).cells().get(0).blocks().get(0);
            var rule = first.style().punctuation();
            require(rule.compress() == control.startsWith("compress") && rule.compressKana() == control.endsWith("Kana"),
                    "固定表格应遵循文档字符间距，省略时不压缩 " + control);
        }
        String paragraph = """
                <w:p><w:pPr><w:jc w:val="both"/><w:overflowPunct/><w:rPr><w:lang w:eastAsia="zh-CN"/></w:rPr></w:pPr>
                  <w:r><w:t>一份说明。</w:t></w:r></w:p>
                """;
        var denied = docs.modern(paragraph.replace("<w:overflowPunct/>", "<w:overflowPunct w:val=\"0\"/>"));
        require(read(docs.modern(paragraph)).paragraph(0).style().punctuation().overflowPunct()
                        && !read(denied).paragraph(0).style().punctuation().overflowPunct(),
                "不压缩时仍应遵循段落的标点悬挂设置");

        // 用日文 PDF 分别检查标点和假名能否让第十一字留在首行。
        var mincho = docs.findFont("msmincho.ttc");
        if (mincho.isEmpty()) return;
        String styles = STYLES.replace("w:ascii=\"Calibri\"", "w:ascii=\"ＭＳ 明朝\" w:eastAsia=\"ＭＳ 明朝\"")
                .replace("<w:sz w:val=\"18\"/>", "<w:sz w:val=\"20\"/><w:lang w:eastAsia=\"ja-JP\"/>");
        String lines = """
                <w:p><w:pPr><w:ind w:right="2180"/><w:jc w:val="both"/></w:pPr>
                  <w:r><w:t>春夏秋、冬松竹梅東西南北山川風</w:t></w:r></w:p>
                <w:p><w:pPr><w:ind w:right="2220"/><w:jc w:val="both"/></w:pPr>
                  <w:r><w:t>甲あいうえおかきくけこ庚辛壬癸</w:t></w:r></w:p>
                """;
        var pdf = docs.dir().resolve("标点与假名.pdf");
        for (String control : choices) {
            var japanese = docs.input(lines.replace("<w:pPr>", "<w:pPr><w:overflowPunct w:val=\"0\"/>"),
                    "", rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", settings(control)), PAGE, styles);
            Main.convert(new String[] {japanese.toString(), pdf.toString(), "--font", mincho.get().toString()});
            try (var file = Loader.loadPDF(pdf.toFile())) {
                var y = positions(file, true);
                boolean punctuation = !control.equals("doNotCompress");
                boolean kana = control.endsWith("Kana");
                require((Math.abs(y.get("春") - y.get("南")) < .1) == punctuation
                                && (Math.abs(y.get("甲") - y.get("こ")) < .1) == kana,
                        "CLI 应区分不压缩、仅压缩标点和同时压缩日文假名 " + control + y);
            }
        }
    }

    private static byte[] settings(String control) {
        return new String(MODERN, UTF_8).replace("<w:compat>",
                "<w:characterSpacingControl w:val=\"" + control + "\"/><w:compat>").getBytes(UTF_8);
    }

    private void eastAsianLocale() throws IOException {
        String body = para("A中Z");
        String empty = "<w:styles xmlns:w=\"" + W + "\"/>";
        var path = docs.input(body, "", "", Map.of(), PAGE, empty);
        var china = OpenOptions.DEFAULT.withEastAsianLocale(Locale.CHINA);
        String dot = """
                <w:p><w:pPr><w:ind w:right="2520"/></w:pPr><w:r><w:rPr>%s<w:b/><w:sz w:val="20"/></w:rPr>
                <w:t>AAA (BCDEFG · HIJKLM XYZ)</w:t></w:r></w:p>
                """;
        for (String language : List.of("", "zh-CN", "ko-KR", "en-US")) {
            String tag = language.isEmpty() ? "" : "<w:lang w:eastAsia=\"" + language + "\"/>";
            var source = docs.input(dot.formatted(tag), "", rel("settings", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(source, china))) {
                var y = positions(file, true);
                require((y.get("B") > y.get("A") + 5) == (language.isEmpty() || language.equals("zh-CN")),
                        "间隔号的双侧禁则随文字地区生效，显式韩语、英语应优先于调用方回退地区");
            }
        }
        var japan = OpenOptions.DEFAULT.withEastAsianLocale(Locale.JAPAN);
        var plain = DocxDocument.open(path);
        var chinese = DocxDocument.open(path, china);
        var out = docs.dir().resolve("东亚排版.pdf");
        Main.convert(new String[]{path.toString(), out.toString(), "--east-asian-locale", "zh-CN"});
        var sdk = new ByteArrayOutputStream();
        chinese.writePdf(sdk);
        try (var cli = Loader.loadPDF(out.toFile()); var file = Loader.loadPDF(sdk.toByteArray())) {
            require(positions(cli).equals(positions(file)), "Java 和命令行应采用相同的排版地区");
        }
        try (var a = docs.pdf(plain); var b = docs.pdf(chinese)) {
            require(positions(b).get("Z") > positions(a).get("Z") + 1, "缺省东亚版式应在中西文间补间距");
        }
        String links = rel("c", "settings", "settings.xml");
        for (String hint : List.of("<w:themeFontLang w:eastAsia=\"ko-KR\"/>",
                "<w:compat><w:useFELayout w:val=\"0\"/></w:compat>")) {
            String settings = "<w:settings xmlns:w=\"" + W + "\">" + hint + "</w:settings>";
            var declared = docs.input(body, "", links, Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE, empty);
            require(read(declared).paragraph(0).style().punctuation()
                            .equals(read(declared, WORD, japan).paragraph(0).style().punctuation()),
                    "文档地区或显式关闭的东亚布局必须优先");
        }
        var scoped = docs.input(body.replace("<w:p>", "<w:p><w:pPr><w:rPr><w:lang w:eastAsia=\"zh-TW\"/></w:rPr></w:pPr>"),
                "", "", Map.of(), PAGE, empty);
        require(read(scoped, WORD, japan).paragraph(0).style().punctuation().language() == PunctuationPairs.TRADITIONAL,
                "段落指定的地区优先于回退地区");
        String tagged = """
                <w:p>%s<w:hyperlink w:anchor="here"><w:r><w:rPr><w:lang w:eastAsia="ja-JP"/></w:rPr>
                  <w:t>A中Z</w:t></w:r></w:hyperlink></w:p>
                """;
        var direct = DocxDocument.open(docs.input(tagged.formatted(""), "", "", Map.of(), PAGE, empty), china);
        String off = "<w:pPr><w:autoSpaceDE w:val=\"0\"/></w:pPr>";
        var compact = DocxDocument.open(docs.input(tagged.formatted(off), "", "", Map.of(), PAGE, empty));
        try (var a = docs.pdf(direct); var b = docs.pdf(compact)) {
            require(positions(a).get("Z") > positions(b).get("Z") + 1, "直接声明语言的文字仍应服从段落间距开关");
        }
        String mixed = tagged.formatted("").replace("</w:hyperlink>",
                "</w:hyperlink><w:r><w:rPr><w:lang w:eastAsia=\"zh-CN\"/></w:rPr><w:t>甲1</w:t></w:r>");
        var runs = read(docs.input(mixed, "", "", Map.of(), PAGE, empty));
        require(runs.style("A").fonts().pairs() == PunctuationPairs.JAPANESE
                        && runs.style("甲").fonts().pairs() == PunctuationPairs.SIMPLIFIED,
                "同段混排应保留各自的东亚语言");
    }

    private void localeFallback() throws IOException {
        String styles = "<w:styles xmlns:w=\"" + W + "\">%s</w:styles>";
        String body = para("A中") + """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Arial" w:eastAsia="KaiTi"/><w:sz w:val="18"/></w:rPr>
                  <w:t>B文</w:t></w:r></w:p>
                """;
        var bare = docs.input(body, "", "", Map.of(), null, styles.formatted(""));
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("A"), "", "", Map.of(),
                "<w:pgSz w:orient=\"landscape\"/>", styles.formatted(""))))) {
            var paper = file.getPage(0).getMediaBox();
            require(paper.getWidth() == 612 && paper.getHeight() == 792, "只给出打印方向时，读取默认纸张的实际宽高");
        }
        var china = FallbackLayout.forLocale(Locale.CHINA);
        var changed = china.withPaper(540, 720).withFontSize(13.5f);
        var single = OpenOptions.DEFAULT.withFallbackLayout(changed.withFontFamily("Calibri"));
        var regional = new LayoutDefaults(540, 720, null, 13.5f, Locale.CHINA);
        var specifiedFont = new LayoutDefaults(540, 720, "Calibri", 13.5f, Locale.CHINA);
        var chinese = read(bare, regional, OpenOptions.DEFAULT.withFallbackLayout(changed));
        require(chinese.style("A").size() == 13.5f && chinese.style("A").fonts().ascii().equals("Aptos")
                        && chinese.style("中").fonts().eastAsia().equals("等线")
                        && chinese.style("B").fonts().ascii().equals("Arial")
                        && chinese.style("文").fonts().eastAsia().equals("KaiTi") && chinese.style("B").size() == 9,
                "地区、单项配置和文档直接格式的优先级错误");
        var forced = read(bare, specifiedFont, single);
        require(forced.style("A").fonts().ascii().equals("Calibri") && forced.style("中").fonts().eastAsia().equals("Calibri")
                        && forced.style("文").fonts().eastAsia().equals("KaiTi") && forced.style("文").size() == 9,
                "单项字体应当优先于地区预设，同时保留直接格式");
        require(china.widthPt() == 595.3f && china.heightPt() == 841.9f && china.fontSizePt() == 12
                && china.eastAsiaFontFamily().equals("等线") && FallbackLayout.WORD.widthPt() == 612,
                "复用的地区预设或内置默认配置被后续调用修改");
        try (var file = docs.pdf(DocxDocument.open(bare, OpenOptions.DEFAULT.withFallbackLayout(china.withFontSize(14))))) {
            var paper = file.getPage(0).getMediaBox();
            require(paper.getWidth() == 595.3f && paper.getHeight() == 841.9f,
                    "指定字号不应重置地区纸张");
        }
        for (String tag : List.of("en-US", "fr-CA", "es-MX", "zh-Hans-US", "ja")) {
            require(FallbackLayout.forLocale(Locale.forLanguageTag(tag)).widthPt() == 612, "Letter 地区错误 " + tag);
        }
        for (String tag : List.of("en-GB", "en-AU", "en-US-u-rg-gbzzzz", "ja-JP", "zh-HK")) {
            require(FallbackLayout.forLocale(Locale.forLanguageTag(tag)).widthPt() == 595.3f, "A4 地区错误 " + tag);
        }
        for (var item : Map.of("zh-SG", "等线", "zh-Hans-HK", "等线", "zh-Hant-CN", "新細明體",
                "zh-HK", "新細明體", "zh-TW", "新細明體", "ja-JP", "游明朝", "ko-KR", "맑은 고딕").entrySet()) {
            var layout = FallbackLayout.forLocale(Locale.forLanguageTag(item.getKey()));
            require(layout.eastAsiaFontFamily().equals(item.getValue()),
                    "书写系统或语言对应的东亚字体错误 " + item.getKey());
        }
        var out = docs.dir().resolve("地区.pdf");
        Main.convert(new String[] {bare.toString(), out.toString(), "--fallback-paper", "540x720",
                "--fallback-size", "13.5", "--fallback-locale", "zh-CN"});
        try (var cli = Loader.loadPDF(out.toFile())) {
            require(cli.getPage(0).getMediaBox().getWidth() == 540 && fontSizes(cli).get("A") == 13.5f,
                    "后置的地区参数不应重置已传入的单项值");
        }
        Main.convert(new String[] {bare.toString(), out.toString(), "--fallback-font", "Calibri",
                "--fallback-locale", "zh_CN", "--fallback-paper", "540x720", "--fallback-size", "13.5"});
        var stream = new ByteArrayOutputStream();
        DocxDocument.open(bare, single).writePdf(stream);
        try (var cli = Loader.loadPDF(out.toFile()); var sdk = Loader.loadPDF(stream.toByteArray())) {
            require(positions(cli).equals(positions(sdk)) && fontSizes(cli).equals(fontSizes(sdk)),
                    "命令行和 Java 的地区字体优先级不一致");
        }

        String settings = "<w:settings xmlns:w=\"" + W + "\"><w:themeFontLang w:eastAsia=\"ja-JP\"/></w:settings>";
        String theme = """
                <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <a:themeElements><a:fontScheme><a:minorFont>
                    <a:latin typeface="LatinBody"/><a:ea typeface=""/><a:cs typeface=""/>
                    <a:font script="Hans" typeface="ChineseBody"/><a:font script="Jpan" typeface="JapaneseBody"/>
                  </a:minorFont></a:fontScheme></a:themeElements>
                </a:theme>
                """;
        String fonts = """
                <w:docDefaults><w:rPrDefault><w:rPr>
                  <w:rFonts w:asciiTheme="minorAscii" w:eastAsiaTheme="minorEastAsia"/>
                </w:rPr></w:rPrDefault></w:docDefaults>
                """;
        String links = rel("t", "theme", "theme/theme1.xml") + rel("c", "settings", "settings.xml");
        var parts = Map.of("word/settings.xml", settings.getBytes(UTF_8), "word/theme/theme1.xml", theme.getBytes(UTF_8));

        // 页与 Normal 已指定。西文主题按文档 val 取补充字体，不能借用 eastAsia 或覆盖直接字族。
        String normalTheme = styles.formatted(fonts.replace("minorAscii", "minorHAnsi")
                .replace("w:eastAsiaTheme=\"minorEastAsia\"", "w:eastAsia=\"EastDirect\"") + """
                <w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
                """);
        String latinTheme = theme.replace("</a:minorFont>",
                "<a:font script=\"Arab\" typeface=\"ArabicBody\"/></a:minorFont>");
        for (var mapping : Map.of("ja-JP", "JapaneseBody", "zh-cn", "ChineseBody", "ar-SA", "ArabicBody",
                "en-US", "LatinBody").entrySet()) {
            String lang = settings.replace("<w:themeFontLang ", "<w:themeFontLang w:val=\"" + mapping.getKey() + "\" ");
            var sample = docs.input(body, "", links, Map.of("word/settings.xml", lang.getBytes(UTF_8),
                    "word/theme/theme1.xml", latinTheme.getBytes(UTF_8)), PAGE, normalTheme);
            var sampleStyles = read(sample, specifiedFont, single);
            require(sampleStyles.style("A").fonts().ascii().equals(mapping.getValue())
                            && sampleStyles.style("B").fonts().ascii().equals("Arial")
                            && sampleStyles.style("文").fonts().eastAsia().equals("KaiTi"),
                    "西文主题语言和直接字体 " + mapping.getKey());
        }

        String bidi = settings.replace("w:eastAsia=\"ja-JP\"", "w:bidi=\"he-IL\"");
        String hebrew = theme.replace("<a:cs typeface=\"\"/>",
                "<a:cs typeface=\"Other\"/><a:font script=\"Hebr\" typeface=\"HebrewBody\"/>");
        // 显式书写系统优先；只有地区相同，不能借用另一种语言的补充字体。
        String mixed = hebrew.replace("</a:minorFont>", "<a:font script='Sinh' typeface='SinhalaBody'/></a:minorFont>");
        for (var mapping : Map.of("he-IL", "HebrewBody", "si-LK", "SinhalaBody",
                "si-Latn-LK", "Other", "en-LK", "Other").entrySet()) {
            String lang = bidi.replace("he-IL", mapping.getKey());
            var scripts = docs.input(para("ABC"), "", links,
                    Map.of("word/settings.xml", lang.getBytes(UTF_8), "word/theme/theme1.xml", mixed.getBytes(UTF_8)),
                    PAGE, styles.formatted(fonts.replace("minorAscii", "minorBidi")));
            require(read(scripts).style("A").fonts().ascii().equals(mapping.getValue()),
                    "文档指定纸张后，引用 minorBidi 的西文字体槽仍须读取主题语言 " + mapping.getKey());
        }
        String rtlRun = "<w:p><w:r><w:rPr><w:rtl/>%s</w:rPr><w:t>שלום</w:t></w:r></w:p>";
        String requested = fonts.replace("<w:rFonts ", "<w:rFonts w:cstheme=\"minorBidi\" ");
        for (String requestedFamily : List.of("", "Explicit")) {
            String direct = requestedFamily.isEmpty() ? "" : "<w:rFonts w:cs=\"Explicit\"/>";
            var file = docs.input(rtlRun.formatted(direct), "", links, parts, PAGE, styles.formatted(requested));
            var actual = read(file).style("ש").fonts().family('ש');
            require(actual.equals(direct.isEmpty() ? "Times New Roman" : requestedFamily),
                    "复杂文字主题未解析时优先用指定字体或该槽的默认字体");
        }
        var resolved = docs.input(rtlRun.formatted(""), "", links,
                Map.of("word/settings.xml", bidi.getBytes(UTF_8), "word/theme/theme1.xml", hebrew.getBytes(UTF_8)),
                PAGE, styles.formatted(requested));
        require(read(resolved).style("ש").fonts().family('ש').equals("HebrewBody"),
                "明确的复杂文字语言必须使用对应的补充字体");
        var themed = docs.input(body, "", links, parts, "", styles.formatted(fonts));
        var specified = read(themed, specifiedFont, single);
        require(specified.style("中").fonts().eastAsia().equals("JapaneseBody")
                        && specified.style("A").fonts().ascii().equals("LatinBody"),
                "文档主题字体和主题语言必须优先于单项和地区配置");
        var implicit = docs.input(body, "", links, parts, "", styles.formatted(""));
        var inherited = read(implicit, specifiedFont, single);
        require(inherited.style("中").fonts().eastAsia().equals("JapaneseBody")
                        && inherited.style("A").fonts().ascii().equals("LatinBody")
                        && inherited.style("文").fonts().eastAsia().equals("KaiTi") && inherited.style("文").size() == 9,
                "缺少整个默认文字属性时，文档主题中的正文字体仍然优先");
        var implicitPaper = docs.input(body, "", links, parts, PAGE, styles.formatted(""));
        var themedPaper = read(implicitPaper, specifiedFont, single);
        require(themedPaper.style("中").fonts().eastAsia().equals("JapaneseBody")
                        && themedPaper.style("A").fonts().ascii().equals("LatinBody") && themedPaper.style("A").size() == 12,
                "已有纸张时，缺少 rPrDefault 仍应读取主题正文和内置字号");
        var empty = docs.input(body, "", links, parts, "", styles.formatted("<w:docDefaults><w:rPrDefault/></w:docDefaults>"));
        var paperOnly = FallbackLayout.WORD.withPaper(540, 720);
        var builtIn = read(empty, new LayoutDefaults(540, 720, null, null, Locale.ROOT),
                OpenOptions.DEFAULT.withFallbackLayout(paperOnly)).style("A");
        var sized = read(empty, new LayoutDefaults(540, 720, null, 12f, Locale.ROOT),
                OpenOptions.DEFAULT.withFallbackLayout(paperOnly.withFontSize(12))).style("A");
        var family = read(empty, new LayoutDefaults(540, 720, "Calibri", null, Locale.ROOT),
                OpenOptions.DEFAULT.withFallbackLayout(paperOnly.withFontFamily("Calibri"))).style("A");
        require(builtIn.fonts().ascii().equals("Times New Roman") && builtIn.size() == 10
                        && sized.fonts().ascii().equals("Times New Roman") && sized.size() == 12
                        && family.fonts().ascii().equals("Calibri") && family.size() == 10,
                "空 rPrDefault 使用内置 10 磅，回退字体和字号应分别生效");
        var unkerned = read(empty, specifiedFont, single).style("A");
        require(forced.style("A").kern() && !unkerned.kern() && unkerned.fonts().ascii().equals("Calibri")
                        && unkerned.size() == forced.style("A").size(),
                "空的默认文字属性应关闭隐式字偶距，但不应引用文档主题或改变其他样式");
        var named = docs.input(body, "", rel("t", "theme", "theme/theme1.xml"),
                Map.of("word/theme/theme1.xml", theme.replace("<a:ea typeface=\"\"", "<a:ea typeface=\"ExplicitBody\"")
                        .getBytes(UTF_8)), "", styles.formatted(fonts));
        require(read(named, regional, OpenOptions.DEFAULT.withFallbackLayout(changed))
                        .style("中").fonts().eastAsia().equals("ExplicitBody"),
                "地区预设不应替换主题指定的东亚字体");
        var paper = docs.input(body, "", links, parts, PAGE, styles.formatted(fonts));
        require(read(paper).style("中").fonts().eastAsia().equals("JapaneseBody")
                        && read(paper, specifiedFont, single).style("中").fonts().eastAsia().equals("JapaneseBody"),
                "有纸张设置时仍应按文档的东亚主题语言选择补充字体");
        var noLanguage = docs.input(body, "", rel("t", "theme", "theme/theme1.xml"),
                Map.of("word/theme/theme1.xml", theme.getBytes(UTF_8)), PAGE, styles.formatted(fonts));
        require(read(noLanguage).style("中").fonts().eastAsia().equals("ChineseBody")
                        && read(noLanguage, specifiedFont, single).style("中").fonts().eastAsia().equals("ChineseBody"),
                "无文档主题语言时，地区功能不得改变已有纸张设置的旧版主题解析");
        var explicit = docs.input(body, "", links, Map.of("word/settings.xml", settings.getBytes(UTF_8),
                "word/theme/theme1.xml", theme.replace("<a:ea typeface=\"\"", "<a:ea typeface=\"ExplicitBody\"")
                        .getBytes(UTF_8)), PAGE, styles.formatted(fonts));
        require(read(explicit).style("中").fonts().eastAsia().equals("ExplicitBody"),
                "已命名的东亚主题字体被补充字体覆盖");
    }
}

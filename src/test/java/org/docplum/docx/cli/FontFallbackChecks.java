package org.docplum.docx.cli;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.text.RunFonts.Slot;
import org.docplum.docx.internal.typography.font.FontIndex;

import org.apache.pdfbox.Loader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.rejects;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.characterFonts;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;

/** 字体回落、候选优先级、无效文件与目录。 */
public record FontFallbackChecks(DocxFixtures docs) {
    public void run() throws IOException {
        fontFallbacks();
        westernSlots();
        sameNamedSlots();
        yaHeiMetrics();
    }

    // Word 的 12 磅、1.5 倍行距对照中，雅黑真粗体和 Light 的行距相同，M 的进宽不同。
    // 同一粗体集合的 UI 字面有独立的行框。限定实测字库版本，各样本可单独提供。
    private void yaHeiMetrics() throws IOException {
        record Sample(String file, int revision, String family, boolean bold, String face, float step, float advance) {}
        String line = """
                <w:p><w:pPr><w:snapToGrid w:val="0"/><w:spacing w:line="360" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="%1$s" w:hAnsi="%1$s" w:eastAsia="%1$s" w:hint="eastAsia"/>%2$s
                  <w:sz w:val="24"/><w:lang w:val="en-US" w:eastAsia="zh-CN"/></w:rPr><w:t>%3$s</w:t></w:r></w:p>""";
        for (var sample : List.of(
                new Sample("msyh.ttc", 630, "Microsoft YaHei", false, "MicrosoftYaHei", 30.96f, 11.73f),
                new Sample("msyhbd.ttc", 630, "Microsoft YaHei", true, "MicrosoftYaHei-Bold", 31.20f, 12.34f),
                new Sample("msyhbd.ttc", 630, "Microsoft YaHei UI", true, "MicrosoftYaHeiUI-Bold", 29.72f, 12.34f),
                new Sample("msyhl.ttc", 624, "Microsoft YaHei Light", false, "MicrosoftYaHeiLight", 31.20f, 10.79f))) {
            var path = docs.findFont(sample.file());
            if (path.isEmpty()) continue;
            try (var font = Lists.first(FontIndex.read(path.get())).open()) {
                if (Math.round(font.getHeader().getFontRevision() * 100) != sample.revision()) continue;
            }
            String bold = sample.bold() ? "<w:b/>" : "";
            String body = line.formatted(sample.family(), bold, "甲Ma") + line.formatted(sample.family(), bold, "乙");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var faces = characterFonts(file);
                require(text(file, 1).equals("甲Ma乙") && faces.get("甲").endsWith(sample.face())
                                && faces.get("M").endsWith(sample.face()),
                        "雅黑中西文选面错误 " + sample + " " + faces);
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(y.get("乙") - y.get("甲") - sample.step()) < .1f
                                && Math.abs(x.get("a") - x.get("M") - sample.advance()) < .03f,
                        "雅黑行距和字宽未分别使用实际字面度量 " + sample + " " + x + " " + y);
            }
        }
    }

    private void sameNamedSlots() throws IOException {
        String run = """
                <w:r><w:rPr><w:rFonts w:ascii="Missing Face" w:cs="%s" w:eastAsia="SimSun"/>
                  <w:rtl/><w:lang w:bidi="ar-SA"/></w:rPr>%s</w:r>
                """;
        String body = "<w:p>" + run.formatted("Missing Face", "<w:t>1</w:t>")
                + run.formatted("missing face", "<w:t>2</w:t>") + "</w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
            var faces = characterFonts(file);
            require(faces.get("1").equals(faces.get("2")), "未用的复杂文字槽大小写影响了 ASCII 后备 " + faces);
        }
        String mixed = "<w:p>" + run.formatted("Missing Face", "<w:t>ب1ت</w:t>") + "</w:p>";
        var fonts = SourceProbe.read(docs.modern(mixed)).style("ب").fonts();
        require(fonts.slot('1') == Slot.ASCII
                        && fonts.slot('ب') == Slot.COMPLEX,
                "同名字族的 RTL 数字和字母仍应区分字体槽");
        String marks = """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman"
                  w:eastAsia="%s" w:hint="eastAsia"/></w:rPr><w:t>①②</w:t></w:r></w:p>
                """;
        try (var first = docs.pdf(DocxDocument.open(docs.modern(marks.formatted("Times New Roman"))));
             var second = docs.pdf(DocxDocument.open(docs.modern(marks.formatted("Times new Roman"))))) {
            require(characterFonts(first).equals(characterFonts(second)) && positions(first).equals(positions(second)),
                    "西文网格中同名东亚字体槽的大小写影响了带圈编号的选字或宽度");
        }
    }

    private void westernSlots() throws IOException {
        String body = para("A…B") + """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Arial"/></w:rPr><w:t>Cé</w:t></w:r></w:p>
                <w:p><w:r><w:rPr><w:rFonts w:hAnsi="Arial"/></w:rPr><w:t>DΩ</w:t></w:r></w:p>
                """;
        for (boolean ascii : new boolean[]{true, false}) {
            String style = STYLES.replace("w:ascii=\"Calibri\"", (ascii ? "w:ascii" : "w:hAnsi") + "=\"Courier New\"")
                    .replace("val=\"18\"", "val=\"20\"");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, style)))) {
                var faces = characterFonts(file);
                String latin = ascii ? "CourierNew" : "TimesNewRoman";
                String high = ascii ? "TimesNewRoman" : "CourierNew";
                require(faces.get("A").contains(latin) && faces.get("…").contains(high)
                                && faces.get("C").contains("Arial") && faces.get("é").contains(high)
                                && faces.get("D").contains(latin) && faces.get("Ω").contains("Arial"),
                        "ASCII 和扩展西文字体应分别继承 " + faces);
                var x = positions(file);
                require(Math.abs(x.get("B") - x.get("…") - (ascii ? 10 : 6)) < .1,
                        "省略号须按扩展西文字体的实际宽度排入行内 " + x);
            }
        }
    }

    private void eastAsianFallbacks(String run) throws IOException {
        var mincho = DocxDocument.open(docs.input("<w:p>" + run.formatted("Calibri", "MS Mincho", "日测")
                + run.formatted("Calibri", "ＭＳ 明朝", "月试") + run.formatted("Calibri", "MS PMincho", "火")
                + "</w:p>", "", "", Map.of()));
        var supplied = docs.fontNames();
        if (supplied.contains("msmincho.ttc") && supplied.contains("msjh.ttf")) {
            try (var file = docs.pdf(mincho)) {
                var faces = characterFonts(file);
                require(faces.get("日").contains("Mincho") && faces.get("月").contains("Mincho")
                        && faces.get("测").contains("JhengHei") && faces.get("试").contains("JhengHei"),
                        "明朝支持的字应保留，缺字才选微軟正黑體 " + faces);
            }
        }
        if (supplied.containsAll(List.of("msmincho.ttc", "simsun.ttc", "mingliu.ttc"))) {
            String language = run.replace("</w:rPr>", "<w:lang w:eastAsia=\"zh-TW\"/></w:rPr>");
            var region = DocxDocument.open(docs.input("<w:p>" + language.formatted("Calibri", "ＭＳ 明朝", "日测")
                    + "</w:p>", "", "", Map.of()));
            var stream = new ByteArrayOutputStream();
            region.withLayoutFonts(docs.fonts()[supplied.indexOf("msmincho.ttc")],
                    docs.fonts()[supplied.indexOf("simsun.ttc")], docs.fonts()[supplied.indexOf("mingliu.ttc")])
                    .writePdf(stream);
            try (var file = Loader.loadPDF(stream.toByteArray())) {
                var faces = characterFonts(file);
                require(faces.get("日").contains("Mincho") && faces.get("测").contains("PMingLiU"),
                        "缺少微軟正黑體时仍应按地区候补 " + faces);
            }
        }
        if (supplied.contains("songti.ttc") && supplied.contains("msyh.ttc")) {
            var pair = DocxDocument.open(docs.input("<w:p>" + run.formatted("Calibri", "宋体", "甲")
                    + run.formatted("Calibri", "SimSun", "乙") + "</w:p>", "", rel("fonts", "fontTable", "fontTable.xml"),
                    Map.of("word/fontTable.xml", ("<w:fonts xmlns:w=\"" + W + "\"><w:font w:name=\"SimSun\">"
                            + "<w:charset w:val=\"86\"/></w:font></w:fonts>").getBytes(UTF_8))));
            var stream = new ByteArrayOutputStream();
            pair.withLayoutFonts(docs.fonts()[supplied.indexOf("msyh.ttc")], docs.fonts()[supplied.indexOf("songti.ttc")])
                    .writePdf(stream);
            try (var file = Loader.loadPDF(stream.toByteArray())) {
                var faces = characterFonts(file);
                require(faces.get("甲").equals(faces.get("乙")), "宋体和 SimSun 应选择同一后备 " + faces);
            }
        }
    }

    private void fontFallbacks() throws IOException {
        String run = "<w:r><w:rPr><w:rFonts w:ascii=\"%s\" w:eastAsia=\"%s\"/></w:rPr><w:t>%s</w:t></w:r>";
        eastAsianFallbacks(run);
        String body = "<w:p>" + run.formatted("Calibri", "Calibri", "A")
                + run.formatted("Missing", "Missing", "B") + run.formatted("Other", "Other", "C")
                + run.formatted("Face", "Face", "D") + run.formatted("Face", "Face", "甲")
                + run.formatted("BodySans", "BodySans", "E") + run.formatted("BodySerif", "BodySerif", "F")
                + run.formatted("Courier", "Courier", "G") + "</w:p>";
        String table = """
                <w:fonts xmlns:w="%s">
                  <w:font w:name="Missing"><w:altName w:val=" Missing, , Unavailable,, Calibri, CALIBRI "/></w:font>
                  <w:font w:name="BodySans"><w:family w:val="swiss"/></w:font>
                  <w:font w:name="BodySerif"><w:family w:val="roman"/></w:font>
                  <w:font w:name="Other"><w:charset w:val="81"/><w:family w:val="roman"/></w:font>
                  <w:font w:name="Face"><w:altName w:val="Calibri"/><w:charset w:val="81"/><w:family w:val="roman"/></w:font>
                </w:fonts>
                """.formatted(W);
        Path path = docs.input(body, "", rel("fonts", "fontTable", "fontTable.xml"),
                Map.of("word/fontTable.xml", table.getBytes(UTF_8)));
        var base = DocxDocument.open(path);
        var custom = base.withFontFallback("Calibri", "Arial").withFontFallback("Missing", "Courier New")
                .withFontFallback("Other", " Unavailable ", "Calibri").withFontFallback("other", "CALIBRI", "Arial")
                .withFontFallback("Face", "SimSun");
        var candidates = SourceProbe.read(path).document().fontFallbacks();
        var extended = candidates.with("Missing", "Courier New").with("Other", " Unavailable ", "Calibri")
                .with("other", "CALIBRI", "Arial");
        require(extended.names("missing").equals(List.of("Unavailable", "Calibri", "Courier New"))
                        && extended.names("other").equals(List.of("Unavailable", "Calibri", "Arial"))
                        && candidates.names("other").isEmpty() && candidates.defaultName("other").equals("Batang")
                        && candidates.defaultName("bodysans").equals("Calibri")
                        && candidates.defaultName("bodyserif").equals("Cambria"),
                "文档、调用方和字符集的后备顺序、去重或文档隔离错误");
        String classified = table.replace("</w:fonts>", """
                  <w:font w:name="Segoe UI"><w:altName w:val="First"/><w:family w:val="swiss"/></w:font>
                  <w:font w:name="Arial Narrow"><w:family w:val="roman"/></w:font>
                  <w:font w:name="JPBook"><w:charset w:val="80"/><w:family w:val="roman"/></w:font>
                  <w:font w:name="JPHead"><w:panose1 w:val="020b0600000000000000"/><w:charset w:val="80"/>
                    <w:family w:val="modern"/><w:pitch w:val="variable"/></w:font>
                  <w:font w:name="JPTab"><w:panose1 w:val="020B0600000000000000"/><w:charset w:val="80"/>
                    <w:family w:val="modern"/><w:pitch w:val="fixed"/></w:font>
                  <w:font w:name="JPAlt"><w:altName w:val="Named"/><w:charset w:val="80"/><w:family w:val="swiss"/></w:font>
                </w:fonts>""");
        var parsed = SourceProbe.read(docs.input(para("A"), "", rel("fonts", "fontTable", "fontTable.xml"),
                Map.of("word/fontTable.xml", classified.getBytes(UTF_8)))).document().fontFallbacks();
        require(parsed.with("Segoe UI", "Second").names("segoeui").equals(List.of("First", "Second"))
                        && parsed.defaultName("jpbook").equals("Yu Mincho") && parsed.defaultName("jphead").equals("Yu Gothic")
                        && parsed.defaultName("jptab").isEmpty() && parsed.names("jpalt").equals(List.of("Named"))
                        && parsed.defaultName("jpalt").isEmpty() && parsed.defaultName("arialnarrow").equals("Cambria"),
                "日文回退应尊重字族和文档替代名，仅在变宽的 modern 上检查衬线分类");
        var output = docs.dir().resolve("字体后备.pdf");
        Main.convert(new String[] {path.toString(), output.toString(), "--font-fallback", "Calibri=Arial",
                "--font-fallback", "Missing=Courier New", "--font-fallback", "Other=Unavailable",
                "--font-fallback", "Other=Calibri", "--font-fallback", "Other=Arial", "--font-fallback", "Face=SimSun"});
        byte[] saved = Files.readAllBytes(output);
        var sdk = new ByteArrayOutputStream();
        custom.writePdf(sdk);
        try (var cli = Loader.loadPDF(saved); var direct = Loader.loadPDF(sdk.toByteArray())) {
            require(characterFonts(cli).equals(characterFonts(direct)) && text(cli, 1).equals(text(direct, 1)),
                    "命令行普通文档后备顺序与 Java 不同");
        }
        var folder = Files.createDirectory(docs.dir().resolve("字库"));
        rejects(() -> custom.withLayoutFonts(folder).writePdf(new ByteArrayOutputStream()));
        rejects(() -> Main.convert(new String[] {path.toString(), output.toString(), "--font", folder.resolve("missing.ttf").toString()}));
        require(Arrays.equals(Files.readAllBytes(output), saved), "无效字体路径不应覆盖已有输出");
        var broken = Files.writeString(folder.resolve("broken.ttf"), "bad");
        rejects(() -> custom.withLayoutFonts(folder).writePdf(broken));
        rejects(() -> custom.withLayoutFonts(broken).writePdf(broken));
        rejects(() -> custom.withLayoutFonts(broken).writePdf(new ByteArrayOutputStream()));
        require(Files.readString(broken).equals("bad"), "目录中的字体文件被覆盖");
        var courier = Path.of("/System/Library/Fonts/Courier.ttc");
        if (Files.isRegularFile(courier)) {
            // 部分系统字面缺少 OS/2。验证显式提供的集合成员和普通目录回退两条路径。
            var sample = docs.modern("<w:p>" + run.formatted("Courier", "Courier", "G") + "</w:p>");
            var stream = new ByteArrayOutputStream();
            DocxDocument.open(sample).withLayoutFonts(courier).writePdf(stream);
            try (var file = Loader.loadPDF(stream.toByteArray())) {
                require(text(file, 1).equals("G"), "显式旧字体未保留可复制的字形");
            }
        }
        var calibri = docs.findFont("Calibri.ttf");
        if (calibri.isEmpty()) return;
        Files.copy(calibri.get(), Files.createDirectory(folder.resolve("内层")).resolve("a.TTF"));
        var pdf = docs.dir().resolve("后备.pdf");
        var args = new java.util.ArrayList<>(List.of(path.toString(), pdf.toString(), "--font", folder.toString(),
                "--font-fallback", "Calibri=Arial", "--font-fallback", "Missing=Courier New",
                "--font-fallback", "Other=Unavailable", "--font-fallback", "Other=Calibri",
                "--font-fallback", "Other=Arial", "--font-fallback", "Face=SimSun"));
        for (Path font : docs.fonts()) if (!font.equals(calibri.get())) args.addAll(List.of("--font", font.toString()));
        Main.convert(args.toArray(String[]::new));
        try (var file = Loader.loadPDF(pdf.toFile())) {
            var faces = characterFonts(file);
            for (String letter : List.of("A", "B", "C", "D", "E")) {
                require(faces.getOrDefault(letter, "").contains("Calibri"), "PDF 字体选择错误 " + faces);
            }
            require(faces.containsKey("G"), "系统 Courier 无法嵌入时应继续选字并保留原文");
            if (docs.hasFont("Simsun.ttc")) {
                require(faces.getOrDefault("甲", "").contains("SimSun"), "仅缺字字符应继续按序后备 " + faces);
            }
        }
    }
}

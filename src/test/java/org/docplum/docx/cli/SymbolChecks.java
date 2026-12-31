package org.docplum.docx.cli;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.checkMissingSymbols;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.rel;

/** 符号字体、位图字形、缺字符号策略与 CLI。 */
public record SymbolChecks(DocxFixtures docs) {
    public void run() throws IOException {
        extendedSymbols();
        bitmapGlyphs();
        missingSymbols();
        fittedAndCachedSymbols();
        artworkSymbols();
    }

    private void fittedAndCachedSymbols() throws IOException {
        String run = """
                <w:r><w:rPr><w:rFonts w:ascii="DocPlumAbsent" w:hAnsi="DocPlumAbsent" w:eastAsia="DocPlumAbsent"/>
                %s</w:rPr><w:t>X&#xF094;Y</w:t></w:r>""";
        var fit = "<w:fitText w:id=\"1\" w:val=\"900\"/>";
        var fitted = DocxDocument.open(docs.modern("<w:p>" + run.formatted(fit) + "</w:p>"));
        var stream = new ByteArrayOutputStream();
        var result = fitted.withLayoutFonts(docs.fonts()).writePdf(stream);
        try (var box = Loader.loadPDF(stream.toByteArray());
             var blank = docs.pdf(fitted.withMissingSymbol(DocxDocument.MissingSymbol.BLANK))) {
            require(text(box, 1).equals("XY") && text(blank, 1).equals("XY") && positions(box).equals(positions(blank))
                            && result.warnings().stream().anyMatch(w -> w.contains("U+F094")),
                    "定宽文字的占位必须保留两侧文字、总宽和缺字警告");
        }
        var plain = run.formatted("");
        for (boolean found : List.of(false, true)) for (boolean repeated : List.of(false, true)) {
            String ref = """
                    <w:p><w:bookmarkStart w:id="3" w:name="Known"/><w:bookmarkEnd w:id="3"/>
                    <w:fldSimple w:instr=" PAGEREF %s ">%s</w:fldSimple></w:p>"""
                    .formatted(found ? "Known" : "Missing", plain);
            var doc = DocxDocument.open(docs.modern(ref + (repeated ? "<w:p>" + plain + "</w:p>" : "")))
                    .withLayoutFonts(docs.fonts());
            int count = (found ? 0 : 1) + (repeated ? 1 : 0);
            stream.reset();
            var output = doc.writePdf(stream);
            try (var file = Loader.loadPDF(stream.toByteArray())) {
                String expected = (found ? "1" : "XY") + (repeated ? "XY" : "");
                require(text(file, 1).equals(expected)
                                && output.warnings().stream().filter(w -> w.contains("U+F094")).count() == Math.min(1, count),
                        "已定位的引用显示页码，其他引用保留缓存，仅报告实际排入 PDF 的缺字符号");
            }
        }
    }

    private void artworkSymbols() throws IOException {
        String source = """
                <w:p xmlns:v="urn:schemas-microsoft-com:vml" xmlns:o="urn:schemas-microsoft-com:office:office">
                  <w:r><w:pict><v:shapetype id="_x0000_t144" o:spt="144"><v:textpath on="t" fitshape="t"/></v:shapetype>
                    <v:shape type="#_x0000_t144" style="width:150pt;height:40pt" stroked="f" fillcolor="red">
                      <v:textpath style="font-family:Calibri;font-size:12pt" string="%s"/>
                    </v:shape></w:pict></w:r>
                </w:p>""";
        for (String value : List.of("&#x10FFFD;", "K&#x10FFFD;Z")) {
            var doc = DocxDocument.open(docs.input(source.formatted(value), "", "", Map.of(), PAGE,
                    STYLES.replace("exact", "auto")));
            checkMissingSymbols(docs, doc, 1, value.startsWith("K") ? "KZ" : "");
        }
    }

    private void bitmapGlyphs() throws IOException {
        if (!Files.isRegularFile(Path.of("/System/Library/Fonts/Apple Color Emoji.ttc"))) return;
        String body = """
                <w:p><w:r><w:rPr><w:rFonts w:ascii="Apple Color Emoji" w:hAnsi="Apple Color Emoji"/>
                <w:sz w:val="32"/></w:rPr><w:t>🤗🧩🤗</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            int[] color = new int[3];
            for (int y = 0; y < page.getHeight(); y++) for (int x = 24; x < 120; x++) {
                int rgb = page.getRGB(x, y);
                if (Math.abs((rgb >> 16 & 255) - (rgb & 255)) > 45) color[(x - 24) / 32]++;
            }
            int objects = 0;
            for (var ignored : file.getPage(0).getResources().getXObjectNames()) objects++;
            require(objects == 2 && text(file, 1).equals("🤗🧩🤗") && Arrays.stream(color).allMatch(k -> k > 40),
                    "相邻和重复的彩色字形需要逐字成像，并保留可复制的原文 " + Arrays.toString(color));
        }
    }

    private void extendedSymbols() throws IOException {
        String body = """
                <w:p xmlns:ex="http://schemas.microsoft.com/office/word/2015/wordml/symex"
                     xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
                  <w:r>
                    <ex:sym w:font="Webdings" w:char="F04E"/>
                    <mc:AlternateContent>
                      <mc:Choice Requires="ex"><ex:symEx ex:font="Arial" ex:char="000003A9"/></mc:Choice>
                      <mc:Fallback><w:t>旧版本</w:t></mc:Fallback>
                    </mc:AlternateContent>
                    <ex:symEx ex:font="Cambria Math" ex:char="0001D400"/>
                    <ex:symEx ex:font="Webdings" ex:char="0000F04E"/>
                  </w:r>
                </w:p>
                """;
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        require(doc.warnings().isEmpty(), "读取扩展符号不应产生警告");
        if (docs.hasFont("webdings.ttf")) {
            boolean math = docs.hasFont("Cambria.ttc");
            var test = math ? doc : DocxDocument.open(docs.input(body.replace("0001D400", "00000042"), "", "", Map.of()));
            try (var file = docs.pdf(test)) {
                require(text(file, 1).equals(math ? "Ω𝐀👁" : "ΩB👁"), "PDF 扩展符号复制错误");
            }
        }
        // 同一复选框可缓存为字节、私用区文字或显式符号。核对真正落下的字形及后续文字位置。
        var cached = """
                <w:p xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:sdt><w:sdtPr><w14:checkbox><w14:checked w14:val="%d"/>
                    <w14:checkedState w14:val="009D" w14:font="Wingdings 2"/>
                    <w14:uncheckedState w14:val="0099" w14:font="Wingdings 2"/>
                  </w14:checkbox></w:sdtPr><w:sdtContent><w:r>
                    <w:rPr><w:rFonts w:ascii="Wingdings 2" w:hAnsi="Wingdings 2"/></w:rPr>
                    %s</w:r></w:sdtContent></w:sdt><w:r><w:t>Z</w:t></w:r>
                </w:p>
                """;
        boolean available = docs.hasFont("Wingdings 2.ttf");
        for (int code : List.of(0x99, 0x9d)) {
            int state = code == 0x99 ? 0 : 1;
            String literal = cached.formatted(state, "<w:t>&#x%02X;</w:t>".formatted(code));
            var control = DocxDocument.open(docs.modern(literal));
            if (!available) continue;
            var expected = cached.formatted(state, "<w:sym w:font=\"Wingdings 2\" w:char=\"F0%02X\"/>".formatted(code));
            try (var rendered = docs.pdf(control); var explicit = docs.pdf(DocxDocument.open(docs.modern(expected)))) {
                var a = new PDFRenderer(rendered).renderImage(0, 3);
                var b = new PDFRenderer(explicit).renderImage(0, 3);
                require(text(rendered, 1).equals(Character.toString(code) + "Z")
                                && Arrays.equals(a.getRGB(0, 0, a.getWidth(), a.getHeight(), null, 0, a.getWidth()),
                                b.getRGB(0, 0, b.getWidth(), b.getHeight(), null, 0, b.getWidth())),
                        "符号文字应按原码复制并与显式符号同形 " + code);
            }
        }
    }

    private void missingSymbols() throws IOException {
        String list = """
                <w:numbering xmlns:w="%s"><w:abstractNum w:abstractNumId="3"><w:lvl w:ilvl="0">
                  <w:numFmt w:val="bullet"/><w:suff w:val="nothing"/><w:lvlText w:val="&#xF094;"/>
                  <w:rPr><w:rFonts w:ascii="Symbol"/><w:sz w:val="40"/></w:rPr>
                </w:lvl></w:abstractNum><w:num w:numId="4"><w:abstractNumId w:val="3"/></w:num></w:numbering>
                """.formatted(W);
        String body = """
                <w:p><w:pPr><w:spacing w:line="560" w:lineRule="exact"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="40"/></w:rPr>
                    <w:t>A</w:t><w:sym w:font="Symbol" w:char="F094"/>
                    <w:t>B</w:t><w:sym w:font="Symbol" w:char="0094"/><w:t>C</w:t>
                  </w:r></w:p>
                <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="4"/></w:numPr>
                  <w:spacing w:line="560" w:lineRule="exact"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="40"/></w:rPr><w:t>Q</w:t></w:r></w:p>
                <w:p><w:pPr><w:spacing w:line="560" w:lineRule="exact"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="DocPlumAbsent" w:hAnsi="DocPlumAbsent"/>
                  <w:sz w:val="40"/></w:rPr><w:t>X&#xF094;Y</w:t></w:r></w:p>
                """;
        Path input = docs.input(body, "", rel("list", "numbering", "numbering.xml"),
                Map.of("word/numbering.xml", list.getBytes(UTF_8)));
        var original = DocxDocument.open(input);
        var blank = original.withMissingSymbol(DocxDocument.MissingSymbol.BLANK);
        var cli = docs.dir().resolve("符号.pdf");
        Main.convert(new String[] {input.toString(), cli.toString(), "--missing-symbol", "blank"});
        var blankBytes = Files.readAllBytes(cli);
        Main.convert(new String[] {input.toString(), cli.toString(), "--missing-symbol", "BOX"});
        try (var a = Loader.loadPDF(cli.toFile()); var b = Loader.loadPDF(blankBytes)) {
            require(text(a, 1).equals("ABCQXY") && text(b, 1).equals(text(a, 1)) && positions(a).equals(positions(b))
                            && ink(a) > ink(b), "命令行切换空框和留空时仅应改变框线");
        }
        var path = docs.dir().resolve("空框.pdf");
        var target = new ByteArrayOutputStream();
        var boxedPdf = original.withLayoutFonts(docs.fonts()).writePdf(path);
        var blankPdf = blank.withLayoutFonts(docs.fonts()).writePdf(target);
        require(original.warnings().isEmpty() && blank.warnings().isEmpty(), "读取时不能预判排版后的符号缺字");
        require(boxedPdf.warnings().size() == 2 && blankPdf.warnings().size() == 2
                && boxedPdf.warnings().stream().allMatch(w -> w.contains("U+F094") && w.contains("空框"))
                && blankPdf.warnings().stream().allMatch(w -> w.contains("U+F094") && w.contains("等宽空白")),
                "应按字体和码位合并缺字警告，保留实际处理方式");
        try (var a = Loader.loadPDF(path.toFile()); var b = Loader.loadPDF(target.toByteArray())) {
            require(text(a, 1).equals("ABCQXY") && text(b, 1).equals(text(a, 1))
                    && positions(a).equals(positions(b)) && positions(a, true).equals(positions(b, true)),
                    "切换空框不应移动 PDF 文字或污染复制内容");
            var x = positions(a);
            var y = positions(a, true);
            require(Math.abs(x.get("Q") - 24) < .05f, "20 磅符号应占 12 磅进宽");
            var ink = new PDFRenderer(a).renderImage(0, 6);
            var clear = new PDFRenderer(b).renderImage(0, 6);
            for (String key : List.of("B", "C", "Q", "Y")) {
                int right = Math.round(x.get(key) * 6), bottom = Math.round(y.get(key) * 6);
                int painted = 0;
                for (int j = bottom - 76; j < bottom; j++) {
                    for (int i = right - 70; i < right - 2; i++) {
                        if ((ink.getRGB(i, j) & 255) < 128) painted++;
                        require((clear.getRGB(i, j) & 255) == 255, "留空仍有笔迹 " + key);
                    }
                }
                require(painted > 300 && painted < 800 && (ink.getRGB(right - 36, bottom - 37) & 255) == 255,
                        "缺字框缺失或出现了意外填充 " + key);
            }
        }
        if (docs.hasFont("Wingdings.ttf")) {
            String raw = "<w:p><w:r><w:sym w:font=\"Wingdings\" w:char=\"F094\"/></w:r></w:p>";
            var present = DocxDocument.open(docs.input(raw, "", "", Map.of())).withMissingSymbol(DocxDocument.MissingSymbol.BLANK);
            target.reset();
            require(present.withLayoutFonts(docs.fonts()).writePdf(target).warnings().isEmpty(), "同码位在 Wingdings 有字形，不应警告");
            try (var file = Loader.loadPDF(target.toByteArray())) {
                require(text(file, 1).equals("\uF094"), "未映射私用字符有字形时应保留原码位");
            }
        }

        // 保留非字符的占位，不能猜成可复制的段落符号。真实 ¶ 和私用码仍按各自规则处理。
        var reserved = DocxDocument.open(docs.input("""
                <w:p><w:r><w:rPr><w:sz w:val="40"/></w:rPr>
                  <w:t>L&#xFDD2;&#x1FFFE;&#x10FFFD;&#xFDD2;R¶</w:t></w:r>
                  <w:r><w:rPr><w:vanish/></w:rPr><w:t>&#xFDD3;</w:t></w:r>
                </w:p>""", "", "", Map.of()));
        checkMissingSymbols(docs, reserved, 4, "LR¶");
        target.reset();
        var warnings = reserved.withLayoutFonts(docs.fonts()).writePdf(target).warnings();
        require(reserved.warnings().isEmpty() && warnings.size() == 3
                && warnings.stream().anyMatch(w -> w.contains("非字符") && w.contains("U+FDD2"))
                && warnings.stream().anyMatch(w -> w.contains("非字符") && w.contains("U+1FFFE")),
                "非字符单独报告，隐藏或重复的码位不能增加警告 " + warnings);
    }

    private static int ink(org.apache.pdfbox.pdmodel.PDDocument file) throws IOException {
        var page = new PDFRenderer(file).renderImage(0, 2);
        int pixels = 0;
        for (int y = 0; y < page.getHeight(); y++) for (int x = 0; x < page.getWidth(); x++) {
            if ((page.getRGB(x, y) & 255) < 128) pixels++;
        }
        return pixels;
    }
}

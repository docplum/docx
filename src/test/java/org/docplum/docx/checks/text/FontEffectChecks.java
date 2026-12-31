package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.fontbox.ttf.OTFParser;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdmodel.font.PDType3Font;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.rel;

/** 文字特效、标题描边、倒影、浮雕与 CFF 子集。 */
public record FontEffectChecks(DocxFixtures docs) {
    public void run() throws IOException {
        textEffects("Calibri");
        headingOutline();
        reflection();
        reflectedRelief();
        cffFonts();
    }

    // 标题无 w:b，字重来自段落样式的主题色描边。只校验文字和换行会漏掉这种退化。
    private void headingOutline() throws IOException {
        String styles = STYLES.replace("</w:styles>", """
                <w:style w:type="paragraph" w:styleId="Heading1" xmlns:e="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:rPr><w:color w:val="A1A1A1"/><w:sz w:val="44"/>
                    <e:textOutline e:w="9525" e:cap="rnd" e:cmpd="sng" e:algn="ctr">
                      <e:solidFill><e:schemeClr e:val="bg2"><e:lumMod e:val="50000"/></e:schemeClr></e:solidFill>
                      <e:prstDash e:val="solid"/><e:bevel/>
                    </e:textOutline>
                  </w:rPr>
                </w:style></w:styles>
                """);
        String theme = """
                <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <a:themeElements><a:clrScheme name="Office"><a:lt2><a:srgbClr val="D8D8D8"/></a:lt2>
                  </a:clrScheme></a:themeElements>
                </a:theme>
                """;
        String body = """
                <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
                  <w:r><w:lastRenderedPageBreak/><w:t>Power User Tips</w:t></w:r>
                </w:p>
                """;
        var doc = DocxDocument.open(docs.input(body, "", rel("t", "theme", "theme/theme1.xml"),
                Map.of("word/theme/theme1.xml", theme.getBytes(UTF_8)), PAGE, styles));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("PowerUserTips"), "PDF 描边标题未保留可提取的正文");
            var image = new PDFRenderer(file).renderImage(0, 4);
            int edge = 0, fill = 0;
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                int gray = image.getRGB(x, y) & 255;
                if (Math.abs(gray - 108) <= 1) edge++;
                if (Math.abs(gray - 161) <= 1) fill++;
            }
            require(edge > 500 && fill > 100, "PDF 标题的描边或填充颜色丢失 " + List.of(edge, fill));
        }
    }

    private void reflection() throws IOException {
        String body = """
                <w:p xmlns:e="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="60"/>
                    <e:textOutline e:w="25400"><e:solidFill><e:srgbClr e:val="00B000"/></e:solidFill></e:textOutline>
                    <e:textFill><e:noFill/></e:textFill>
                    <e:reflection e:dist="25400" e:sx="100000" e:sy="-100000" e:stA="90000" e:endPos="100000"
                        e:dir="5400000" e:fadeDir="5400000" e:endA="10000"/>
                  </w:rPr><w:t>MM</w:t></w:r>
                  <w:r><w:rPr><w:sz w:val="60"/>
                    <e:textFill><e:noFill/></e:textFill>
                    <e:reflection e:dist="25400" e:sx="100000" e:sy="-100000" e:stA="90000" e:endPos="100000"
                        e:dir="5400000" e:fadeDir="5400000" e:endA="10000"/>
                  </w:rPr><w:t>YZ</w:t></w:r>
                </w:p>
                """;
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            require("MMYZ".equals(text(file, 1)), "倒影产生了多余的正文");
            var image = new PDFRenderer(file).renderImage(0, 3);
            int top = Math.round((positions(file, true).get("M") + 5) * 3);
            int right = Math.round(positions(file).get("Y") * 3);
            int green = 0, extra = 0;
            for (int y = top; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y);
                int red = rgb >> 16 & 255, g = rgb >> 8 & 255, blue = rgb & 255;
                if (x < right && g > Math.max(red, blue) + 30) green++;
                if (x > right && Math.min(red, Math.min(g, blue)) < 240) extra++;
            }
            require(green > 100 && extra == 0, "彩色描边未被反射，或透明字产生了灰色倒影 " + List.of(green, extra));
        }
    }

    private void reflectedRelief() throws IOException {
        String letter = """
                <w:p xmlns:e="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="72"/><w:color w:val="0044FF"/>
                    <e:props3d e:contourW="%d"><e:bevelT e:w="19050" e:h="19050"/>
                      <e:contourClr><e:srgbClr e:val="00DD00"/></e:contourClr>
                    </e:props3d></w:rPr><w:t>H</w:t></w:r>
                </w:p>
                """;
        int base = 0;
        for (int contour : new int[]{0, 25400}) {
            try (var file = docs.pdf(DocxDocument.open(docs.input(letter.formatted(contour), "", "", Map.of())))) {
                var image = new PDFRenderer(file).renderImage(0, 3);
                int blue = 0, green = 0;
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int rgb = image.getRGB(x, y);
                    int delta = (rgb & 255) - (rgb >> 8 & 255);
                    if (delta > 40) blue++;
                    if (delta < -40) green++;
                }
                if (contour == 0) base = blue;
                else require(base > 100 && blue > base * .8 && green > 30 && text(file, 1).equals("H"),
                        "立体轮廓不能侵蚀不透明字面或重复输出文字 " + List.of(base, blue, green));
            }
        }
        String radial = """
                <w:p xmlns:e="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:r><w:rPr><w:sz w:val="48"/>
                    <e:textFill><e:gradFill><e:gsLst>
                      <e:gs e:pos="0"><e:srgbClr e:val="EE0000"/></e:gs>
                      <e:gs e:pos="100000"><e:srgbClr e:val="220000"/></e:gs>
                    </e:gsLst><e:path e:path="circle">
                      <e:fillToRect e:l="50000" e:r="50000" e:t="130000" e:b="-30000"/>
                    </e:path></e:gradFill></e:textFill>
                  </w:rPr><w:t>Fill</w:t></w:r>
                </w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(radial, "", "", Map.of())))) {
            var res = file.getPage(0).getResources();
            var shade = res.getShading(res.getShadingNames().iterator().next());
            var c = ((org.apache.pdfbox.pdmodel.graphics.shading.PDShadingType3) shade).getCoords().toFloatArray();
            require("Fill".equals(text(file, 1)) && c[0] == c[3] && c[1] == c[4] && c[1] < -7
                    && c[2] == 0 && c[5] > 32, "字面外的焦点应以行框计算同心渐变 " + Arrays.toString(c));
        }

        String body = """
                <w:p xmlns:e="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="72"/>
                    <e:textFill><e:solidFill><e:srgbClr e:val="0040FF"/></e:solidFill></e:textFill>
                    <e:glow e:rad="76200"><e:srgbClr e:val="FF0000"/></e:glow>
                    <e:shadow e:dist="76200" e:dir="0"><e:srgbClr e:val="00DA00"/></e:shadow>
                    <e:reflection e:dist="25400" e:stA="90000" e:endA="10000" e:endPos="100000" e:blurRad="6350"/>
                    <e:props3d><e:bevelT e:w="19050" e:h="19050"/></e:props3d>
                  </w:rPr><w:t>HH</w:t></w:r>
                </w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
            require("HH".equals(text(file, 1)), "斜面或内阴影重复输出了文字");
            var image = new PDFRenderer(file).renderImage(0, 3);
            int split = Math.round((positions(file, true).get("H") + 5) * 3);
            int frontGreen = 0, green = 0, red = 0, blue = 0;
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y);
                int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
                if (y < split) {
                    if (g > Math.max(r, b) + 35) frontGreen++;
                } else {
                    if (g > Math.max(r, b) + 35) green++;
                    if (r > Math.max(g, b) + 35) red++;
                    if (b > Math.max(g, r) + 35) blue++;
                }
            }
            require(frontGreen == 0 && green > 20 && red > 20 && blue > 20,
                    "斜面正面不应有内阴影，倒影应保留内阴影、发光和字色 " + List.of(frontGreen, green, red, blue));
        }
    }

    private void textEffects(String family) throws IOException {
        String style = STYLES.replace("w:ascii=\"Calibri\"", "w:ascii=\"" + family + "\"").replace("</w:styles>", """
                <w:style w:type="character" w:styleId="Effect" xmlns:e="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:rPr><w:sz w:val="56"/>
                    <e:textFill><e:gradFill><e:gsLst>
                      <e:gs e:pos="0"><e:srgbClr e:val="FF0000"><e:alpha e:val="100000"/></e:srgbClr></e:gs>
                      <e:gs e:pos="100000"><e:srgbClr e:val="FF0000"><e:alpha e:val="0"/></e:srgbClr></e:gs>
                    </e:gsLst><e:lin e:ang="0"/></e:gradFill></e:textFill>
                  </w:rPr>
                </w:style></w:styles>
                """);
        String body = """
                <w:p xmlns:e="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:rStyle w:val="Effect"/><w:color w:val="00CC00"/></w:rPr><w:t>MMMM</w:t></w:r>
                  <w:r><w:rPr><w:rStyle w:val="Effect"/><w:color w:val="000000"/>
                    <e:textFill><e:solidFill><e:srgbClr e:val="000000"/></e:solidFill></e:textFill>
                    <e:glow e:rad="76200"><e:srgbClr e:val="00CC00"><e:alpha e:val="10000"/></e:srgbClr></e:glow>
                    <e:shadow e:blurRad="12700" e:dist="50800" e:dir="0" e:sx="100000" e:sy="100000"><e:srgbClr e:val="0000FF"/></e:shadow>
                    <e:reflection e:dist="12700" e:sx="100000" e:sy="-100000" e:stA="60000" e:endA="0" e:endPos="70000"/>
                  </w:rPr><w:t>Y</w:t></w:r>
                </w:p>
                """;
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of(), PAGE, style));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("MMMMY"), "文字效果不应改变或重复正文");
            var img = new PDFRenderer(file).renderImage(0, 3);
            int edge = Math.round(positions(file).get("Y") * 3);
            int start = 0, end = 0, green = 0, black = 0;
            for (int x = 36; x < img.getWidth(); x++) for (int y = 36; y < img.getHeight(); y++) {
                int rgb = img.getRGB(x, y);
                int red = rgb >> 16 & 255, g = rgb >> 8 & 255, blue = rgb & 255;
                if (x < edge && red - g > 150) {
                    if (x < 36 + (edge - 36) / 3) start++;
                    else if (x > edge - (edge - 36) / 3) end++;
                }
                if (x >= edge && g - red > 45 && g - blue > 45) green++;
                if (x >= edge && Math.max(red, Math.max(g, blue)) < 20) black++;
            }
            require(start == 0 && end > 50 && green > 10 && black > 10,
                    "渐变透明度、发光或后续文字颜色错误 " + List.of(start, end, green, black));
        }
    }

    // 可选传入带 CFF 轮廓的 .otf 文件。仓库不分发任何测试字体。
    private void cffFonts() throws IOException {
        for (Path font : docs.fonts()) {
            if (!font.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".otf")) continue;
            try (var src = new RandomAccessReadBufferedFile(font);
                 var face = new OTFParser(true).parse(src)) {
                if (!face.getTableMap().containsKey("CFF ")) continue;
                var cmap = face.getUnicodeCmapLookup();
                var letters = new StringBuilder();
                for (int i = 'A'; i <= 0x58F && letters.length() < 280; i++) {
                    if (Character.isLetter(i) && cmap.getGlyphId(i) != 0) letters.append((char) i);
                }
                if (letters.length() < 260) continue;
                String family = face.getName().replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;");
                String p = """
                        <w:p><w:r><w:rPr><w:rFonts w:ascii="%s" w:hAnsi="%s"/><w:sz w:val="10"/>
                        </w:rPr><w:t>%s</w:t></w:r></w:p>
                        """.formatted(family, family, letters);
                try (var file = docs.pdf(DocxDocument.open(docs.input(p, "", "", Map.of())))) {
                    int subsets = 0;
                    var resources = file.getPage(0).getResources();
                    for (var key : resources.getFontNames()) {
                        if (resources.getFont(key) instanceof PDType3Font) subsets++;
                    }
                    require(subsets >= 2 && text(file, 1).contentEquals(letters), "CFF 跨子集文字提取错误");
                    var page = new PDFRenderer(file).renderImage(0);
                    int ink = 0;
                    for (int y = 0; y < page.getHeight(); y++) {
                        for (int x = 0; x < page.getWidth(); x++) if ((page.getRGB(x, y) & 255) < 200) ink++;
                    }
                    require(ink > letters.length(), "CFF 字形轮廓未绘制");
                    System.out.println("通过　CFF 字体跨 " + subsets + " 个子集的绘制和文字提取");
                }
                if (cmap.getGlyphId('M') != 0 && cmap.getGlyphId('Y') != 0) textEffects(family);
            }
        }
    }
}

package org.docplum.docx.checks.drawing;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.drawing.image.PictureRegion;

import org.apache.pdfbox.rendering.PDFRenderer;

import javax.imageio.ImageIO;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.drawing.PictureSamples.colorBands;

/** VML 图层、图案、行内布局与曲线。 */
public record VmlChecks(DocxFixtures docs) {
    public void run() throws IOException {
        vmlLayers(colorBands().toByteArray());
    }

    private void vmlPatterns() throws IOException {
        String box = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:shape type="#_x0000_t202" fillcolor="%s"
                    style="position:absolute;margin-left:%dpt;margin-top:%dpt;width:100pt;height:32pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    %s<v:textbox><w:txbxContent><w:p><w:r><w:t>X</w:t></w:r></w:p></w:txbxContent></v:textbox>
                  </v:shape>
                </w:pict></w:r></w:p>
                """;
        var labels = DocxDocument.open(docs.input(box.formatted("window", 10, 10, "") + box.formatted("windowText", 120, 10, "")
                + box.formatted("Window [65]", 10, 60, "") + box.formatted("window", 120, 60, "<v:fill color='#13579B'/>"),
                "", "", Map.of()));
        try (var file = docs.pdf(labels)) {
            var page = new PDFRenderer(file).renderImage(0);
            int ink = 0;
            for (int y = 12; y < 40; y++) for (int x = 12; x < 50; x++) {
                if ((page.getRGB(x, y) & 255) < 128) ink++;
            }
            require(ink > 0 && ink < 200 && (page.getRGB(90, 25) & 0xffffff) == 0xffffff && (page.getRGB(200, 25) & 0xffffff) == 0
                            && (page.getRGB(90, 75) & 0xffffff) == 0xffffff && (page.getRGB(200, 75) & 0xffffff) == 0x13579b,
                    "VML 的 window 白底应与 windowText 区别，显式填充仍优先");
        }
        var tile = new BufferedImage(8, 8, BufferedImage.TYPE_BYTE_BINARY);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 2; x++) tile.setRGB(x, y, 0xFFFFFF);
        }
        var encoded = new ByteArrayOutputStream();
        ImageIO.write(tile, "png", encoded);
        String shape = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:rect style="position:absolute;margin-left:20pt;width:36pt;height:36pt" fillcolor="#FFFFFF" strokecolor="#FF0000" strokeweight="10pt">
                    <v:stroke filltype="pattern" color2="#FFFF00" r:id="dots"/>
                  </v:rect>
                </w:pict></w:r></w:p>
                """;
        String id = rel("dots", "image", "media/tile.png");
        var image = Map.of("word/media/tile.png", encoded.toByteArray());
        String shapes = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:group coordsize="210,92" style="position:absolute;margin-left:10pt;margin-top:10pt;width:210pt;height:92pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    <v:shape type="#_x0000_t16" style="left:0;top:0;width:80;height:80">
                      <v:fill r:id="dots" type="frame" opacity="32768f"/>
                      <v:shadow on="t" opacity=".5" offset="6pt,6pt"/>
                    </v:shape>
                    <v:shape coordorigin="30,40" coordsize="100,0" path="m30,40r100,e" strokecolor="#006600"
                             strokeweight="3pt" style="left:100;top:10;width:70;height:.1"/>
                    <v:shape coordorigin="30,40" coordsize="0,100" path="m30,40l30,140e" strokecolor="#0000AA"
                             strokeweight="3pt" style="left:190;top:10;width:.1;height:70"/>
                  </v:group>
                </w:pict></w:r></w:p>
                """;
        var framed = DocxDocument.open(docs.input(shapes, "", id, image));
        try (var file = docs.pdf(framed)) {
            var page = new PDFRenderer(file).renderImage(0);
            int front = page.getRGB(52, 51) & 255, top = page.getRGB(52, 21) & 255;
            int shadow = page.getRGB(52, 93) & 255;
            require((page.getRGB(12, 12) & 255) == 255 && front >= 107 && front <= 115
                            && top - front >= 20 && top - front <= 31 && shadow >= 221 && shadow <= 225,
                    "VML 立方体的图片裁剪、明暗或投影异常 " + front + "/" + top + "/" + shadow);
            require((page.getRGB(140, 20) & 0xffffff) == 0x006600
                            && (page.getRGB(200, 45) & 0xffffff) == 0x0000AA,
                    "VML 单轴零跨度的线条应按原点绘制");
        }
        var doc = DocxDocument.open(docs.input(shape, "", id, image));
        try (var pdf = docs.pdf(doc)) {
            var page = new PDFRenderer(pdf).renderImageWithDPI(0, 600);
            int red = 0, yellow = 0;
            for (int x = 0; x < page.getWidth(); x++) {
                int color = page.getRGB(x, 250);
                if ((color & 255) > 16 || (color >> 16 & 255) < 240) continue;
                if ((color >> 8 & 255) < 128) red++;
                else yellow++;
            }
            // 中间横截面应有两段完整的 10 磅线。白点占 1/4，取主色红，黑点取黄色。
            require(red + yellow >= 162 && red + yellow <= 170 && red >= 35 && red <= 50,
                    "点阵线宽或主副色错误 " + red + "/" + yellow);
        }
        var missing = DocxDocument.open(docs.input(shape, "", id, Map.of()));
        require(!missing.warnings().isEmpty(), "缺少点阵时应报告");
        // 只有文件头和结尾的 GIF 可被识别，却没有第 0 帧。
        var emptyGif = java.util.HexFormat.of().parseHex("474946383961080008000000003b");
        for (var data : List.of(Arrays.copyOf(encoded.toByteArray(), 24), emptyGif)) {
            var broken = DocxDocument.open(docs.input(shape + "<w:p><w:r><w:t>after</w:t></w:r></w:p>",
                    "", id, Map.of("word/media/tile.png", data)));
            try (var file = docs.pdf(broken)) {
                require(text(file, 1).contains("after") && !broken.warnings().isEmpty(),
                        "损坏的点阵应保留后文并报告");
            }
        }
        var disabled = DocxDocument.open(docs.input(shape.replace("v:rect style", "v:rect stroked=\"f\" style"), "", id, Map.of()));
        require(disabled.warnings().isEmpty(),
                "禁用描边时不应读取图案");
    }

    private void vmlInlineLayout() throws IOException {
        // 首字已超宽时，旧版把其后的空白移到续行。正文与文本框的断点相同。
        String narrow = """
                <w:p><w:pPr><w:wordWrap/><w:spacing w:line="240" w:lineRule="exact"/><w:jc w:val="left"/></w:pPr>
                  <w:r><w:t>A B</w:t></w:r></w:p>""";
        String narrowSlot = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:rect style="%sheight:0" filled="f" stroked="f"><v:textbox style="mso-fit-shape-to-text:t" inset="0,0,0,0">
                    <w:txbxContent>%s</w:txbxContent>
                  </v:textbox></v:rect>
                </w:pict></w:r></w:p>""";
        for (int mode : List.of(11, 15)) {
            var rules = new String(MODERN, UTF_8).replace("\"15\"", "\"" + mode + "\"").getBytes(UTF_8);
            int gap = mode == 11 ? 24 : 12;
            record Sample(String body, int delta) {}
            for (var test : List.of(new Sample(narrowSlot.formatted("width:1pt;", narrow), gap),
                    new Sample(narrowSlot.formatted("width:1pt;", narrow.replace("A B", "AB")), 12),
                    new Sample(narrowSlot.formatted("", narrow), 0),
                    new Sample(narrow.replace("<w:pPr>", "<w:pPr><w:ind w:right=\"4300\"/>"), gap))) {
                var data = docs.input(test.body(), "", rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", rules));
                try (var file = docs.pdf(DocxDocument.open(data))) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("B") - y.get("A") - test.delta()) < .1,
                            "窄行空白断点错误 " + mode + "/" + test + " " + y);
                }
            }
            // 自动框虽无文字可见，后段基线仍与同一断点、同一高度的窄框相同。
            var tail = "<w:p><w:r><w:t>Z</w:t></w:r></w:p>";
            var files = Map.of("word/settings.xml", rules);
            var cfg = rel("cfg", "settings", "settings.xml");
            var zero = narrowSlot.formatted("width:0;", narrow);
            var hidden = DocxDocument.open(docs.input(zero + tail, "", cfg, files));
            try (var file = docs.pdf(hidden); var visible = docs.pdf(DocxDocument.open(docs.input(
                    narrowSlot.formatted("width:1pt;", narrow) + tail, "", cfg, files)))) {
                var y = positions(file, true);
                require(!y.containsKey("A") && !y.containsKey("B")
                                && Math.abs(y.get("Z") - positions(visible, true).get("Z")) < .1,
                        "零宽行内框仅参与占高 " + mode + " " + y);
            }
        }
        String sealed = narrowSlot.formatted("width:0pt;", narrow)
                .replace("height:0", "height:40pt").replace("mso-fit-shape-to-text:t", "");
        for (var keep : List.of(sealed.replace("width:0pt;", ""), sealed.replace("0pt;", "auto;"),
                sealed.replace("0pt;", "0.5;"), sealed.replace("0pt;", "0pt;mso-width-percent:500;"),
                sealed.replace("0pt;", "0pt;mso-wrap-style:none;"), sealed.replace("stroked=\"f\"", "stroked=\"t\""),
                sealed.replace("0,0,0,0", "2pt,0,0,0"), sealed.replace("style=\"\"", "style=\"layout-flow:vertical\""),
                sealed.replace("0pt;", "0pt;position:absolute;"), sealed.replace("0pt;", "0pt;position:relative;"),
                sealed.replace("0pt;", "0pt;position:absolute;").replace("<v:textbox",
                        "<w10:wrap xmlns:w10=\"urn:schemas-microsoft-com:office:word\" type=\"unknown\"/><v:textbox"),
                sealed.replace("0pt;", "0dpt;"), sealed.replace("0pt;", "0pt;width:90pt;"),
                sealed.replace("style=\"\"", "style=\"mso-wrap-style:none\""))) {
            var shown = DocxDocument.open(docs.input(keep, "", "", Map.of()));
            try (var file = docs.pdf(shown)) {
                require(positions(file).containsKey("A"), "PDF 应保留有内容的 VML 框 " + keep);
            }
        }
        // 外段用自动行高，固定行高会按原设置裁剪高于本行的内容。
        var embedded = sealed.replace("<w:p><w:r><w:pict", """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr><w:r><w:pict""").replace(narrow, """
                <w:p><w:r><w:t>T</w:t><w:pict><v:shape type="#_x0000_t75" style="width:10pt;height:10pt">
                  <v:imagedata r:id="pic"/></v:shape></w:pict></w:r></w:p>""");
        var dot = new BufferedImage(15, 15, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 15; x++) for (int y = 0; y < 15; y++) dot.setRGB(x, y, 0xff0000);
        var mixed = DocxDocument.open(docs.input(embedded, "", rel("pic", "image", "icon.png"),
                Map.of("word/icon.png", PictureRegion.png(dot).bytes())));
        try (var file = docs.pdf(mixed)) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            require(text(file, 1).equals("T") && java.util.Arrays.stream(
                    page.getRGB(0, 0, page.getWidth(), page.getHeight(), null, 0, page.getWidth()))
                    .anyMatch(rgb -> (rgb & 0xffffff) == 0xff0000), "PDF 丢失零宽框内的图文");
        }
        String slot = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                    <v:group style="width:60pt;height:40pt" coordsize="600,400">%s</v:group>
                  </w:pict></w:r><w:r><w:t>%s</w:t></w:r>
                </w:p>""";
        String frame = """
                <v:shape style="left:0;top:0;width:600;height:400" filled="f" stroked="f"/>""";
        var sample = "<w:p><w:r><w:t>A</w:t></w:r></w:p>" + slot.formatted(frame, "B") + slot.formatted("", "C");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(sample)))) {
            var x = positions(file);
            var y = positions(file, true);
            require(Math.abs(x.get("B") - x.get("C") - 60) < .1f && y.get("B") - y.get("A") >= 39
                    && y.get("C") - y.get("B") < 20, "含透明行内框的组合应占位，纯空组不占位 " + x + " " + y);
        }
        String title = """
                <w:p><w:pPr><w:ind w:firstLineChars="200" w:firstLine="480"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="24"/></w:rPr><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                    <v:rect style="position:absolute;margin-left:130pt;width:42pt;height:32pt"><v:textbox>
                      <w:txbxContent><w:p><w:r><w:rPr><w:sz w:val="16"/></w:rPr><w:t>Z</w:t></w:r></w:p></w:txbxContent>
                    </v:textbox></v:rect>
                  </w:pict></w:r><w:r><w:rPr><w:sz w:val="24"/></w:rPr><w:t>X</w:t></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(title, "", "", Map.of())))) {
            var x = positions(file);
            require(x.containsKey("Z") && Math.abs(x.get("X") - 36) < .05f,
                    "首行两个字符的缩进不应取 VML 文本框内的字号 " + x);
        }
        String wrapping = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:rect style="position:absolute;margin-left:0pt;margin-top:0pt;width:42pt;height:24pt%s" stroked="f">
                    <w10:wrap xmlns:w10="urn:schemas-microsoft-com:office:word" type="tight"/>
                  </v:rect>
                </w:pict></w:r><w:r><w:t>X</w:t></w:r></w:p>
                """;
        float edge = 0;
        for (int gap : new int[]{0, -1, 14}) {
            String value = gap < 0 ? "" : ";mso-wrap-distance-right:" + gap + "pt";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(wrapping.formatted(value))))) {
                float x = positions(file).get("X");
                if (gap == 0) edge = x;
                require(edge > 52 && Math.abs(x - edge - (gap < 0 ? 9 : gap)) < .1f,
                        "旧式紧密环绕两边默认各 9 磅，显式零值和距离优先 " + x);
            }
        }
        String invoice = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:group coordsize="1500,0" style="position:absolute;margin-left:10pt;margin-top:16pt;width:150pt;height:0;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    <v:group coordsize="0,0" style="width:1500;height:0">
                      <v:line from="0,0" to="150000,0" strokeweight="3pt" strokecolor="#337700"/>
                    </v:group>
                  </v:group>
                </w:pict></w:r></w:p>
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:group coordsize="1500,400" style="position:absolute;margin-left:10pt;margin-top:35pt;width:150pt;height:40pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    <v:group coordsize="0,0" style="left:500;width:1000;height:400">
                      <v:rect style="width:100000;height:40000" fillcolor="#D9EAD2" stroked="f"/>
                      <v:line from="50000,40000" to="100000,40000" strokeweight="3pt" strokecolor="#335577"/>
                    </v:group>
                  </v:group>
                </w:pict></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(invoice, "", "", Map.of())))) {
            var page = new PDFRenderer(file).renderImage(0);
            require((page.getRGB(60, 16) & 0xffffff) == 0x337700 && (page.getRGB(165, 16) & 0xffffff) == 0xffffff
                            && (page.getRGB(50, 50) & 0xffffff) == 0xffffff && (page.getRGB(75, 50) & 0xffffff) == 0xd9ead2
                            && (page.getRGB(135, 75) & 0xffffff) == 0x335577,
                    "嵌套组合的零高度线段、内部坐标或结算格底色错误");
        }
        String axis = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:group coordsize="1500,400" style="position:absolute;margin-left:10pt;margin-top:35pt;width:150pt;height:40pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    <v:group coordorigin="100,32" coordsize="900,0" style="left:100;top:100;width:900;height:0">
                      <v:shape style="left:100;top:32;width:900;height:0" coordsize="900,0" path="m,l900,e"
                               filled="f" strokeweight="2pt" strokecolor="#13558C"/>
                      <v:group coordorigin="100,32" coordsize="0,127000" style="left:100;top:32;width:0;height:127000">
                        <v:shape style="left:100;top:32;width:0;height:127000" coordsize="0,127000" path="m,l,127000e"
                                 filled="f" strokeweight="2pt" strokecolor="#337700"/>
                      </v:group>
                    </v:group>
                  </v:group>
                </w:pict></w:r></w:p>
                """;
        var lines = DocxDocument.open(docs.modern(axis));
        try (var file = docs.pdf(lines)) {
            var page = new PDFRenderer(file).renderImage(0);
            require((page.getRGB(60, 45) & 0xffffff) == 0x13558c && (page.getRGB(112, 45) & 0xffffff) == 0xffffff
                            && (page.getRGB(20, 52) & 0xffffff) == 0x337700 && (page.getRGB(20, 58) & 0xffffff) == 0xffffff,
                    "零高组合中的水平线及竖向子组须保留起点和实际跨度");
        }
    }

    private void vmlProcessShapes() throws IOException {
        String body = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml" xmlns:o="urn:schemas-microsoft-com:office:office">
                  <v:shapetype id="frame" o:spt="109" coordsize="100,100" path="m,l,100r100,l100,xe"
                    fillcolor="#40AD58" strokecolor="#8833CC" strokeweight="2pt"/>
                  <v:shapetype id="triangle" o:spt="109" coordsize="100,100" path="m,l,100,100,100xe" fillcolor="#007733"/>
                  <v:group coordsize="210,70" style="position:absolute;margin-left:10pt;margin-top:10pt;width:210pt;height:70pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    <v:rect style="left:0;top:0;width:210;height:70" fillcolor="#ECE0DA" stroked="f"/>
                    <v:shape type="#frame" style="left:8;top:10;width:18;height:20"/>
                    <v:shape type="#frame" style="left:32;top:10;width:18;height:20" filled="f"/>
                    <v:shape type="#frame" style="left:56;top:10;width:18;height:20" stroked="f" fillcolor="#EECC99"/>
                    <v:shape type="#frame" style="left:80;top:10;width:18;height:20;visibility:hidden" fillcolor="#FF00FF"/>
                    <v:shape type="#frame" style="left:104;top:10;width:18;height:20" path="m,l,100r100,l100,xe">
                      <v:path v="m,l,100,100,100xe"/>
                    </v:shape>
                    <v:shape type="#triangle" style="left:128;top:10;width:18;height:20"/>
                    <v:shape type="#frame" style="left:152;top:10;width:18;height:20" path="m,l@1,@2xe"/>
                    <v:shape type="#_x0000_t109" style="left:176;top:10;width:18;height:20" fillcolor="#775533"/>
                    <v:shape type="#frame" style="left:8;top:40;width:18;height:20" filled="t" stroked="t">
                      <v:path strokeok="f" fillok="f"/>
                    </v:shape>
                  </v:group>
                </w:pict></w:r></w:p>
                """;
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var page = new PDFRenderer(file).renderImage(0);
            var samples = List.of(page.getRGB(18, 30), page.getRGB(27, 30), page.getRGB(42, 30), page.getRGB(51, 30),
                    page.getRGB(66, 30), page.getRGB(99, 30), page.getRGB(117, 36), page.getRGB(129, 24),
                    page.getRGB(141, 36), page.getRGB(153, 24), page.getRGB(171, 30), page.getRGB(195, 30),
                    page.getRGB(18, 60), page.getRGB(27, 60))
                    .stream().map(rgb -> rgb & 0xffffff).toList();
            require(samples.equals(List.of(0x8833cc, 0x40ad58, 0x8833cc, 0xece0da, 0xeecc99, 0xece0da,
                    0x40ad58, 0xece0da, 0x007733, 0xece0da, 0xece0da, 0x775533, 0xece0da, 0xece0da)),
                    "VML 过程框的描边、填充、隐藏或自定义路径错误 " + samples);
        }
    }

    private void vmlArcs() throws IOException {
        String body = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:group coordsize="310,160" style="position:absolute;margin-left:10pt;margin-top:10pt;width:310pt;height:160pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    <v:shape coordorigin="100,-100" coordsize="1000,1000" style="left:10;top:20;width:80;height:40"
                      fillcolor="#F29E22" strokecolor="#0066CB" strokeweight="3pt"
                      path="wr100,-100,1100,900,600,-100,1100,400nfewr100,-100,1100,900,600,-100,1100,400l600,400nsxe"/>
                    <v:shape style="left:110;top:20;width:80;height:40" filled="f" strokecolor="#0066CB"
                      strokeweight="3pt" path="ar,,1000,1000,500,,1000,500e"/>
                    <v:shape style="left:210;top:20;width:80;height:40" filled="f" strokecolor="#0066CB"
                      strokeweight="3pt" path="m,1000wa,,1000,1000,500,,1000,500e"/>
                    <v:shape style="left:10;top:100;width:80;height:40;rotation:-1966080fd;flip:x" filled="f"
                      strokecolor="#0066CB" strokeweight="3pt" path="wr,,1000,1000,500,,1000,500e"/>
                    <v:shape style="left:110;top:100;width:80;height:40" filled="f" strokecolor="#0066CB"
                      strokeweight="3pt" path="wr,,1000,1000,500,,500,100e"/>
                    <v:shape style="left:210;top:100;width:80;height:40" fillcolor="#F29E22" stroked="f"
                      path="m,l500,,500,1000,,1000xem100,200l400,200,400,800,100,800xem500,l1000,,1000,1000,500,1000xm600,200l900,200,900,800,600,800xe"/>
                    <v:shape style="left:210;top:100;width:80;height:40" filled="f" strokecolor="#FF00CC"
                      strokeweight="3pt" path="wr,,1000,1000,500,,1000,500em,l@1,@2xe"/>
                  </v:group>
                </w:pict></w:r></w:p>
                """;
        String section = PAGE.replace("4800", "7200").replace("2400", "4000");
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of(), section, STYLES));
        try (var file = docs.pdf(doc)) {
            var page = new PDFRenderer(file).renderImage(0);
            var samples = List.of(page.getRGB(94, 40), page.getRGB(78, 39), page.getRGB(60, 40),
                    page.getRGB(80, 50), page.getRGB(120, 50), page.getRGB(194, 40), page.getRGB(240, 50),
                    page.getRGB(42, 103), page.getRGB(28, 131), page.getRGB(120, 130), page.getRGB(200, 130),
                    page.getRGB(240, 130), page.getRGB(280, 130))
                    .stream().map(rgb -> rgb & 0xffffff).toList();
            int blue = 0x0066cb, orange = 0xf29e22, white = 0xffffff;
            require(samples.equals(List.of(blue, orange, orange, white, blue, white, blue, blue, white, blue, blue, orange, white)),
                    "VML 的填充、弧向、连线、镜像旋转或整圆错误 " + samples);
        }
    }

    private void vmlLayers(byte[] png) throws IOException {
        vmlPatterns();
        vmlInlineLayout();
        vmlProcessShapes();
        vmlArcs();
        String siblings = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:shapetype id="_x0000_t75" stroked="f"/>
                  <v:shape type="#_x0000_t75" style="width:42pt;height:16pt"><v:imagedata r:id="img"/></v:shape>
                  <v:group coordsize="54,16" style="width:54pt;height:16pt">
                    <v:rect style="left:0;top:0;width:54;height:16" stroked="f" fillcolor="#DD0033"/>
                  </v:group>
                  <v:oval style="width:32pt;height:18pt" stroked="f" fillcolor="#008866"/>
                  <v:shape type="#_x0000_t75" style="width:42pt;height:16pt"><v:imagedata r:id="img"/></v:shape>
                </w:pict><w:t>B</w:t></w:r></w:p>
                """;
        var multi = DocxDocument.open(docs.input(siblings, "", rel("img", "image", "media/image.png"),
                Map.of("word/media/image.png", png)));
        try (var file = docs.pdf(multi)) {
            var page = new PDFRenderer(file).renderImage(0);
            require(Math.abs(positions(file).get("B") - 182) < .1f
                            && (page.getRGB(15, 16) & 0xffffff) == 0x00ff00
                            && (page.getRGB(63, 16) & 0xffffff) == 0xdd0033
                            && (page.getRGB(124, 16) & 0xffffff) == 0x008866
                            && (page.getRGB(144, 16) & 0xffffff) == 0x00ff00,
                    "VML 多个同级图元应分别占位，组内组件不额外占行宽");
        }
        String oval = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:oval coordsize="100,100" stroked="f"
                    style="position:absolute;margin-left:10pt;margin-top:10pt;width:100pt;height:80pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    %s<v:textbox inset="1pt,2pt,1pt,2pt"><w:txbxContent><w:p>
                      <w:r><w:t>X</w:t></w:r></w:p></w:txbxContent></v:textbox>
                  </v:oval>
                </w:pict></w:r></w:p>
                """;
        for (boolean explicit : new boolean[]{false, true}) {
            String path = explicit ? "<v:path textboxrect=\"20,10,90,90\"/>" : "";
            var doc = DocxDocument.open(docs.input(oval.formatted(path), "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                float expected = 10 + 1 + (explicit ? 20 : 14.645f);
                require(Math.abs(positions(file).get("X") - expected) < .02f,
                        "VML 椭圆中的文字先定位到内部矩形，再加文本框边距 " + positions(file));
            }
        }
        String line = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml" xmlns:o="urn:schemas-microsoft-com:office:office">
                  <v:rect style="width:0;height:%spt" o:hr="t" o:hrstd="t" %s fillcolor="#FF0000" stroked="f"/>
                </w:pict></w:r></w:p>
                """;
        // 标准水平线的显式零高仍留一缇。普通矩形、没有高度或非法值不能据此生成通栏横线。
        String thin = line.formatted("0", "o:hrnoshade=\"t\"");
        var thinLines = DocxDocument.open(docs.input(thin.replace("0pt", "0")
                + thin.replace("0pt", "0.4pt") + thin.replace("0pt", "0.45pt")
                + thin.replace("o:hr=\"t\"", "") + thin.replace(";height:0pt", "")
                + thin.replace("0pt", "invalid"), "", "", Map.of()));
        try (var file = docs.pdf(thinLines)) {
            var page = new PDFRenderer(file).renderImage(0, 12);
            int count = 0;
            boolean red = false;
            for (int y = 0; y < page.getHeight(); y++) {
                boolean ink = (page.getRGB(210 * 12, y) & 255) < 250;
                if (ink && !red) count++;
                red = ink;
            }
            require(count == 3, "两条发丝线与一条细实线均应可见 " + count);
        }
        var lines = DocxDocument.open(docs.input(line.formatted("1", "o:hrnoshade=\"t\"")
                + line.formatted("1.5", ""), "", "", Map.of()));
        try (var file = docs.pdf(lines)) {
            var page = new PDFRenderer(file).renderImage(0, 8);
            int solid = page.getRGB(210 * 8, 147) & 0xFFFFFF;
            int dark = page.getRGB(210 * 8, 236) & 255;
            int light = page.getRGB(210 * 8, 244) & 255;
            require(solid == 0xFF0000 && dark < light && light < 255 && (page.getRGB(230 * 8, 147) & 255) == 255,
                    "标准横线应填满实际行宽，遵守页边距与对齐位置，并保留阴影 " + solid + "/" + dark + "/" + light);
        }
        // 同一横线，C 跟在横线之后，D 前面的横线独占一段。后者的线字号 8 磅，段落标记 16 磅。
        String auto = STYLES.replace("w:line=\"240\" w:lineRule=\"exact\"", "w:line=\"276\" w:lineRule=\"auto\"")
                .replace("w:val=\"18\"", "w:val=\"24\"");
        String separator = line.formatted("1.5", "");
        String lead = separator.replace("</w:p>", "<w:r><w:t>C</w:t></w:r></w:p>");
        String separate = separator.replace("<w:p>", "<w:p><w:pPr><w:rPr><w:sz w:val=\"32\"/></w:rPr></w:pPr>")
                .replace("<w:r>", "<w:r><w:rPr><w:sz w:val=\"16\"/></w:rPr>");
        for (int mode : List.of(14, 15)) {
            var settings = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + mode + "\"");
            var test = docs.input(para("A") + para("B") + lead + separate + para("D"), "",
                    rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", settings.getBytes(UTF_8)),
                    PAGE.replace("2400", "5000"), auto);
            try (var file = docs.pdf(DocxDocument.open(test))) {
                var y = positions(file, true);
                float normal = y.get("B") - y.get("A");
                float wrapped = mode == 14 ? 6.5f : normal;
                float standalone = normal * (mode == 14 ? 16 : 8) / 12;
                require(Math.abs(y.get("C") - y.get("B") - normal - wrapped) < .15f
                                && Math.abs(y.get("D") - y.get("C") - normal - standalone) < .15f,
                        "标准横线的折行和段末行高错误，兼容模式 " + mode + " " + y);
            }
        }
        String group = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:group coordorigin="20,40" coordsize="240,160"
                    style="position:absolute;margin-left:20pt;margin-top:15pt;width:120pt;height:80pt;z-index:-1;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    <v:rect style="left:20;top:40;width:240;height:160" fillcolor="#eee5cf" stroked="f"/>
                    <v:shape style="left:40;top:60;width:80;height:80" coordorigin="-5,5" coordsize="40,40"
                      fillcolor="#a7703a" stroked="f" path="m-5,5r40,r,40r-40,xm5,15l25,15,25,35,5,35xe"/>
                    <v:shape style="left:160;top:60;width:60;height:20"><v:imagedata r:id="img"/></v:shape>
                    <v:line from="220,160" to="40,160" strokecolor="#034694" strokeweight="2pt"/>
                    <v:shape style="left:20;top:40;width:240;height:160" path="m1,2l@1,@2xe" fillcolor="red"/>
                  </v:group>
                </w:pict></w:r></w:p>
                """;
        var doc = DocxDocument.open(docs.input(group, "", rel("img", "image", "media/image.png"),
                Map.of("word/media/image.png", png)));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0);
            require((image.getRGB(22, 17) & 0xffffff) == 0xeee5cf
                    && (image.getRGB(35, 35) & 0xffffff) == 0xa7703a
                    && (image.getRGB(50, 45) & 0xffffff) == 0xeee5cf
                    && (image.getRGB(95, 30) & 0xffffff) == 0x00ff00
                    && (image.getRGB(66, 75) & 0xffffff) == 0x034694,
                    "VML 组合图的两层局部坐标、图层、孔洞或线段不正确");
        }
        String preview = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:shape style="position:absolute;margin-left:50pt;width:92pt;height:32pt;mso-wrap-style:none"
                    filled="f" strokecolor="red"><v:textbox><w:txbxContent><w:p><w:r><w:pict>
                    <v:shape style="width:36pt;height:14pt"><v:imagedata r:id="img"/></v:shape>
                  </w:pict></w:r></w:p></w:txbxContent></v:textbox></v:shape>
                </w:pict></w:r></w:p>
                """;
        var nested = DocxDocument.open(docs.input(preview, "", rel("img", "image", "media/image.png"),
                Map.of("word/media/image.png", png)));
        try (var pdf = docs.pdf(nested)) {
            var page = new PDFRenderer(pdf).renderImageWithDPI(0, 144);
            int left = page.getWidth(), right = -1;
            for (int x = 0; x < page.getWidth(); x++) {
                for (int y = 0; y < page.getHeight(); y++) {
                    int rgb = page.getRGB(x, y);
                    if ((rgb >> 16 & 255) > 240 && (rgb >> 8 & 255) < 128 && (rgb & 255) < 128) {
                        left = Math.min(left, x);
                        right = Math.max(right, x);
                    }
                }
            }
            require(left >= 121 && left <= 126 && right - left >= 100 && right - left <= 106,
                    "不换行的图像标签应保留锚点并按图片和两侧内边距收放 " + left + " " + right);
        }
        String atBottom = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:group coordsize="60,30" style="position:absolute;margin-left:20pt;margin-top:100pt;width:60pt;height:30pt;mso-position-horizontal-relative:page">
                    <v:rect style="left:0;top:0;width:60;height:30" fillcolor="#007733" stroked="f"/>
                    <w10:wrap xmlns:w10="urn:schemas-microsoft-com:office:word" type="topAndBottom" anchorx="page"/>
                  </v:group>
                </w:pict></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(atBottom, "", "", Map.of())))) {
            var image = new PDFRenderer(file).renderImage(0);
            require((image.getRGB(25, 91) & 0xffffff) == 0x007733 && (image.getRGB(25, 118) & 0xffffff) == 0x007733,
                    "随段落偏移的上下环绕组合图在纸底被截断");
        }
        String legacy = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml" xmlns:o="urn:schemas-microsoft-com:office:office">
                  <v:shapetype id="br" o:spt="85" adj="1800" strokecolor="#1122AA" strokeweight="3pt" filled="f"/>
                  <v:group coordsize="160,80" style="position:absolute;margin-left:10pt;margin-top:10pt;width:160pt;height:80pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    <v:shape type="#br" style="left:10;top:10;width:28;height:60"/>
                    <v:shape type="#br" style="left:55;top:10;width:28;height:60;rotation:11796480fd" strokecolor="#AA2211"/>
                    <v:shape style="left:90;top:10;width:60;height:60">
                      <v:imagedata r:id="ink" cropleft="16384f" cropright=".25"/>
                    </v:shape>
                  </v:group>
                </w:pict></w:r></w:p>
                """;
        byte[] red = {(byte) 255, 0}, black = {0, 0};
        var palette = new java.awt.image.IndexColorModel(1, 2, red, black, black);
        var pair = new BufferedImage(4, 2, BufferedImage.TYPE_BYTE_BINARY, palette);
        for (int y = 0; y < 2; y++) {
            pair.getRaster().setSample(0, y, 0, 1);
            pair.getRaster().setSample(2, y, 0, 1);
        }
        var thumbnail = PictureRegion.png(pair).bytes();
        var clips = DocxDocument.open(docs.input(legacy, "", rel("ink", "image", "media/image.png"),
                Map.of("word/media/image.png", thumbnail)));
        try (var file = docs.pdf(clips)) {
            var page = new PDFRenderer(file).renderImage(0);
            var samples = List.of(page.getRGB(20, 50), page.getRGB(48, 50), page.getRGB(65, 50),
                            page.getRGB(93, 50), page.getRGB(111, 40), page.getRGB(149, 40))
                    .stream().map(rgb -> rgb & 0xffffff).toList();
            require(samples.equals(List.of(0x1122aa, 0xffffff, 0xffffff, 0xaa2211, 0xff0000, 0)),
                    "VML 共享括号、定点旋转、图片裁剪或索引颜色错误 " + samples);
        }
        String paired = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:group coordsize="200,80" coordorigin="300" style="position:absolute;margin-left:10pt;margin-top:10pt;width:200pt;height:80pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    <v:shape type="#_x0000_t185" style="left:310;top:10;width:80;height:60" filled="f" strokecolor="#284678" strokeweight="3pt"/>
                    <v:shape type="#_x0000_t186" style="left:410;top:10;width:80;height:60" filled="f" strokecolor="#885522" strokeweight="3pt"/>
                  </v:group>
                </w:pict></w:r></w:p>
                """;
        var braces = DocxDocument.open(docs.input(paired, "", "", Map.of()));
        try (var file = docs.pdf(braces)) {
            var page = new PDFRenderer(file).renderImage(0);
            var samples = List.of(page.getRGB(20, 50), page.getRGB(100, 50), page.getRGB(60, 20),
                            page.getRGB(125, 35), page.getRGB(195, 35), page.getRGB(160, 80))
                    .stream().map(rgb -> rgb & 0xffffff).toList();
            require(samples.equals(List.of(0x284678, 0x284678, 0xffffff, 0x885522, 0x885522, 0xffffff)),
                    "VML 单分量原点或两侧括号的坐标错误 " + samples);
        }
        String fit = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:rect fillcolor="#1966AA" stroked="f" style="position:absolute;margin-left:10pt;margin-top:10pt;width:50pt;height:80pt;mso-width-relative:margin;mso-width-percent:500;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    <v:textbox style="mso-fit-shape-to-text:t"><w:txbxContent>%s</w:txbxContent></v:textbox>
                  </v:rect>
                </w:pict></w:r></w:p>
                """.formatted(para("A"));
        for (boolean automatic : List.of(true, false)) {
            var vml = DocxDocument.open(docs.input(automatic ? fit : fit.replace("-text:t", "-text:f"), "", "", Map.of()));
            try (var file = docs.pdf(vml)) {
                var page = new PDFRenderer(file).renderImage(0);
                require((page.getRGB(115, 15) & 0xffffff) == 0x1966aa && (page.getRGB(120, 15) & 0xffffff) == 0xffffff
                        && (page.getRGB(115, 75) & 0xffffff) == (automatic ? 0xffffff : 0x1966aa),
                        "文本框应按明确开关自适应高度");
            }
        }
        String callout = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:group coordsize="180,80" style="position:absolute;margin-left:10pt;margin-top:10pt;width:180pt;height:80pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page">
                    <v:shape type="#_x0000_t75" style="left:0;top:0;width:180;height:80" stroked="t" strokecolor="#013357" strokeweight="2pt"/>
                    <v:roundrect style="left:10;top:10;width:40;height:40" arcsize="16384f" fillcolor="#239966" stroked="f">
                      <v:textbox><w:txbxContent><w:p/></w:txbxContent></v:textbox>
                    </v:roundrect>
                    <v:shape type="#_x0000_t32" style="left:15;top:65;width:45;height:0" strokeweight="2pt" strokecolor="#7722BB">
                      <v:stroke endarrow="open"/>
                    </v:shape>
                    <v:shape type="#_x0000_t51" style="left:100;top:10;width:60;height:40" strokeweight="2pt" strokecolor="#FF6644"
                      adj="-14400,21600,-7200,10800,-3600,10800"><v:textbox/></v:shape>
                  </v:group>
                </w:pict></w:r></w:p>
                """;
        var annotation = DocxDocument.open(docs.input(callout, "", "", Map.of()));
        try (var file = docs.pdf(annotation)) {
            var page = new PDFRenderer(file).renderImage(0);
            var samples = List.of(page.getRGB(10, 50), page.getRGB(21, 21), page.getRGB(32, 22),
                            page.getRGB(35, 75), page.getRGB(95, 40), page.getRGB(100, 26))
                    .stream().map(rgb -> rgb & 0xffffff).toList();
            require(samples.equals(List.of(0x013357, 0xffffff, 0x239966, 0x7722bb, 0xff6644, 0xff6644)),
                    "画布外框、圆角、零高线段、折线和强调线应按局部坐标绘制 " + samples);
        }
    }
}

package org.docplum.docx.checks.drawing;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.image.PictureRegion;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.rendering.PDFRenderer;

import javax.imageio.ImageIO;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.rejects;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.PdfProbe.yellowHeight;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.R;
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;
import static org.docplum.docx.checks.drawing.PictureSamples.IMAGE_REL;
import static org.docplum.docx.checks.drawing.PictureSamples.PICTURE;
import static org.docplum.docx.checks.drawing.PictureSamples.colorBands;

/** 图片颜色、裁剪、透明度、矢量回退和资源复用。 */
public record PictureLayoutChecks(DocxFixtures docs) {
    public void run() throws IOException {
        hiddenDrawings();
        pictureChoices();
        images();
    }

    private void hiddenDrawings() throws IOException {
        var parts = Map.of("word/media/image.png", colorBands().toByteArray());
        String frame = "<wp:docPr id=\"1\" name=\"Picture\" descr=\"HiddenAlt\" hidden=\"true\"/>";
        String inner = "<pic:nvPicPr><pic:cNvPr id=\"2\" name=\"Picture\" hidden=\"1\"/></pic:nvPicPr>";
        String inline = PICTURE.replace("<a:graphic>", frame + "<a:graphic>");
        String anchored = inline.replace("wp:inline", "wp:anchor");
        String picture = PICTURE.replace("<pic:blipFill>", inner + "<pic:blipFill>");
        String fallback = """
                <w:p><w:r><mc:AlternateContent xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
                <mc:Choice Requires="a"><w:drawing><wp:inline>%s<a:graphic><a:graphicData/>
                </a:graphic></wp:inline></w:drawing></mc:Choice>
                <mc:Fallback><w:t>HiddenFallback</w:t></mc:Fallback></mc:AlternateContent></w:r></w:p>
                """.formatted(frame);
        for (var image : List.of(inline, anchored, picture, fallback)) {
            var doc = DocxDocument.open(docs.input(para("A") + image + para("B"), "", IMAGE_REL, parts));
            try (var file = docs.pdf(doc)) {
                require(text(file, 1).equals("AB") && !file.getPage(0).getResources().getXObjectNames().iterator().hasNext(),
                        "隐藏图形不得读取图片、输出说明或启用备用内容");
            }
        }
        var pair = DocxDocument.open(docs.input(inline + inline.replace("hidden=\"true\"", "hidden=\"0\""),
                "", IMAGE_REL, parts));
        try (var file = docs.pdf(pair)) {
            require(file.getPage(0).getResources().getXObjectNames().iterator().hasNext(),
                    "同一图片的可见引用须保留");
        }
        String member = """
                <wps:wsp><wps:cNvPr hidden="%s"/><wps:spPr><a:xfrm>
                  <a:off x="%d" y="0"/><a:ext cx="50" cy="20"/></a:xfrm>
                  <a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="%s"/></a:solidFill>
                  <a:ln><a:noFill/></a:ln></wps:spPr></wps:wsp>""";
        String group = """
                <w:p><w:r><w:drawing><wp:inline><wp:extent cx="762000" cy="101600"/>
                <a:graphic><a:graphicData>
                <wpg:wgp xmlns:wpg="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup"
                  xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
                  <wpg:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="762000" cy="101600"/>
                    <a:chOff x="0" y="0"/><a:chExt cx="100" cy="20"/></a:xfrm></wpg:grpSpPr>
                  %s%s</wpg:wgp></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>
                """.formatted(member.formatted("1", 0, "FF0000"), member.formatted("0", 50, "0000FF"));
        var mixed = DocxDocument.open(docs.modern(group));
        try (var file = docs.pdf(mixed)) {
            var image = new PDFRenderer(file).renderImage(0, 2);
            int red = 0, blue = 0;
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y) & 0xffffff;
                if (rgb == 0xff0000) red++;
                if (rgb == 0x0000ff) blue++;
            }
            require(red == 0 && blue > 100,
                    "组内隐藏只影响所属图元 " + red + "/" + blue);
        }
    }

    private void ink(String preview, String imageRel, Map<String, byte[]> image) throws IOException {
        String content = """
                <w:p><w:r><mc:AlternateContent xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"
                  xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml">
                 <mc:Choice Requires="w14"><w:drawing><wp:inline><wp:extent cx="381000" cy="254000"/>
                  <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingInk">
                   <w14:contentPart r:id="ink"/>
                  </a:graphicData></a:graphic></wp:inline></w:drawing></mc:Choice>
                 <mc:Fallback>%s</mc:Fallback>
                </mc:AlternateContent></w:r></w:p>
                """.formatted(preview);
        String source = """
                <ink xmlns="http://www.w3.org/2003/InkML">
                 <definitions>
                  <context xml:id="c"><inkSource>
                   <traceFormat><channel name="X"/><channel name="Y"/></traceFormat>
                   <channelProperties>
                    <channelProperty channel="X" name="resolution" value="1" units="1/pt"/>
                    <channelProperty channel="Y" name="resolution" value="1" units="1/pt"/>
                   </channelProperties>
                  </inkSource></context>
                  <brush xml:id="b"><brushProperty name="width" value="2" units="pt"/>
                   <brushProperty name="height" value="2" units="pt"/>
                   <brushProperty name="color" value="#004F8B"/></brush>
                 </definitions>
                 <traceGroup><trace contextRef="#c" brushRef="#b">0 0, '10 '4, * *, "0 "0</trace>
                  <trace contextRef="#c" brushRef="#b">%s</trace></traceGroup>
                </ink>
                """;
        var parts = new HashMap<>(image);
        for (boolean valid : List.of(true, false)) {
            parts.put("word/ink/ink1.xml", source.formatted(valid ? "2 10,14 12" : "2").getBytes(UTF_8));
            var doc = DocxDocument.open(docs.input(content, "", imageRel + rel("ink", "customXml", "ink/ink1.xml"),
                    parts, PAGE, STYLES.replace("lineRule=\"exact\"", "lineRule=\"auto\"")));
            try (var file = docs.pdf(doc)) {
                var page = new PDFRenderer(file).renderImage(0, 3);
                int blue = 0, red = 0;
                for (int y = 0; y < 150; y++) for (int x = 0; x < 160; x++) {
                    int rgb = page.getRGB(x, y) & 0xffffff;
                    if (rgb == 0x004f8b) blue++;
                    if (rgb == 0xff0000) red++;
                }
                require(valid ? blue > 300 && red == 0 : blue == 0 && red > 300,
                        "PDF 应绘制完整墨迹，遇到异常笔画应改用备用图 " + blue + " " + red);
            }
        }

        // 压力只改变点的直径。无有效标尺、超出通道范围及变宽的笔迹仍应保留整幅预览。
        String pressure = source.substring(0, source.indexOf("<traceGroup>"))
                .replace("<traceFormat>", "<traceFormat><channel name=\"F\" type=\"integer\" units=\"dev\" max=\"100\"/>");
        String point = "<trace contextRef=\"#c\" brushRef=\"#b\">%s</trace>";
        record Sample(String data, int diameter) {}
        for (var sample : List.of(new Sample("0 10 8", 4), new Sample("50 10 8,", 16), new Sample("100 10 8", 28),
                new Sample("101 10 8", 0), new Sample("50 10 8,60 10 8", 0), new Sample("50 10", 0))) {
            String xml = pressure + point.formatted(sample.data()) + "</ink>";
            parts.put("word/ink/ink1.xml", xml.getBytes(UTF_8));
            var doc = DocxDocument.open(docs.input(content, "", imageRel + rel("ink", "customXml", "ink/ink1.xml"),
                    parts, PAGE, STYLES.replace("lineRule=\"exact\"", "lineRule=\"auto\"")));
            if (sample.diameter() == 0) {
                try (var file = docs.pdf(doc)) {
                    require(file.getPage(0).getResources().getXObjectNames().iterator().hasNext(),
                            "无效笔压或多点轨迹应整体使用备用图");
                }
                continue;
            }
            try (var file = docs.pdf(doc)) {
                var page = new PDFRenderer(file).renderImage(0, 8);
                var dot = new java.awt.Rectangle(-1, -1);
                for (int y = 0; y < 300; y++) for (int x = 0; x < 400; x++)
                    if ((page.getRGB(x, y) & 0xffffff) == 0x004f8b) dot.add(x, y);
                require(Math.abs(dot.width + 1 - sample.diameter()) <= 2 && Math.abs(dot.height + 1 - sample.diameter()) <= 2
                                && Math.abs(dot.getCenterX() - 176) < 2,
                        "笔压缩放应保留墨点中心 " + sample + dot);
            }
        }
        // 同一组里的独立笔划各有起点和压力。一笔解码失败时仍要回退整组。
        for (boolean moving : List.of(false, true)) {
            String data = point.formatted("0 10 8") + point.formatted(moving ? "50 20 8,55 22 9" : "50 20 8");
            String xml = pressure + "<traceGroup>" + data + "</traceGroup></ink>";
            parts.put("word/ink/ink1.xml", xml.getBytes(UTF_8));
            var doc = DocxDocument.open(docs.input(content, "", imageRel + rel("ink", "customXml", "ink/ink1.xml"),
                    parts, PAGE, STYLES.replace("lineRule=\"exact\"", "lineRule=\"auto\"")));
            try (var file = docs.pdf(doc)) {
                require(file.getPage(0).getResources().getXObjectNames().iterator().hasNext() == moving,
                        "同组笔迹应整体绘制或回退");
            }
        }
    }

    private void pictureBullets(byte[] png) throws IOException {
        String list = """
                <w:numbering xmlns:w="%s" xmlns:v="urn:schemas-microsoft-com:vml" xmlns:r="%s">
                  <w:numPicBullet w:numPicBulletId="0"><w:pict><v:shape style="width:2pt;height:1pt">
                    <v:imagedata r:id="b"/></v:shape></w:pict></w:numPicBullet>
                  <w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0">
                    <w:numFmt w:val="bullet"/><w:lvlText w:val="*"/><w:lvlPicBulletId w:val="0"/>
                    <w:pPr><w:ind w:left="420" w:hanging="420"/></w:pPr>
                  </w:lvl></w:abstractNum>
                  <w:num w:numId="5"><w:abstractNumId w:val="1"/></w:num>
                </w:numbering>
                """.formatted(W, R);
        String item = para("Text").replace("<w:p>", "<w:p><w:pPr><w:numPr><w:numId w:val=\"5\"/></w:numPr></w:pPr>");
        var numbering = list.getBytes(UTF_8);
        var links = rel("list", "numbering", "numbering.xml");
        var parts = Map.of("word/numbering.xml", numbering,
                "word/_rels/numbering.xml.rels", rels(rel("b", "image", "media/b.png")).getBytes(UTF_8),
                "word/media/b.png", png);
        var unused = DocxDocument.open(docs.input(para("No list"), "", links, parts));
        try (var file = docs.pdf(unused)) {
            require(!file.getPage(0).getResources().getXObjectNames().iterator().hasNext(),
                    "仅编号定义引用的项目符号图不得额外作为正文图输出");
        }
        var doc = DocxDocument.open(docs.input(item.repeat(2), "", links, parts));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("TextText"), "有图片时不应重复输出文字标记");
            var image = new PDFRenderer(file).renderImage(0, 2);
            for (int start : new int[]{24, 48}) {
                int green = 0;
                for (int y = start; y < start + 24; y++) for (int x = 24; x < 66; x++)
                    if ((image.getRGB(x, y) & 0xffffff) == 0x00ff00) green++;
                require(green > 40, "每行应绘制来自编号部件的图片");
            }
        }
        var missing = DocxDocument.open(docs.input(item, "", links, Map.of("word/numbering.xml", numbering)));
        try (var file = docs.pdf(missing)) {
            require(text(file, 1).equals("*Text"),
                    "图片缺失应保留备用标记");
        }

        String picture = """
                <w:drawing xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                  xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
                  <wp:inline><wp:extent cx="12700" cy="12700"/>
                    <a:graphic><a:graphicData><pic:pic>
                      <pic:blipFill><a:blip r:embed="b"/><a:srcRect r="50000"/></pic:blipFill>
                      <pic:spPr><a:xfrm rot="5400000"/><a:prstGeom prst="ellipse"/></pic:spPr>
                    </pic:pic></a:graphicData></a:graphic>
                  </wp:inline>
                </w:drawing>
                """;
        String modern = list.substring(0, list.indexOf("<w:pict>")) + picture
                + list.substring(list.indexOf("</w:numPicBullet>")).replace("w:val=\"*\"", "w:val=\"ab\"");
        var icons = DocxDocument.open(docs.input(item, "", links, Map.of("word/numbering.xml", modern.getBytes(UTF_8),
                "word/_rels/numbering.xml.rels", rels(rel("b", "image", "media/b.png")).getBytes(UTF_8),
                "word/media/b.png", png)));
        try (var file = docs.pdf(icons)) {
            require(text(file, 1).equals("Text"), "DrawingML 编号不能同时输出备用文字");
            var bitmap = new PDFRenderer(file).renderImage(0, 2);
            int green = 0, extra = 0;
            for (int y = 24; y < 48; y++) for (int x = 24; x < 66; x++) {
                int rgb = bitmap.getRGB(x, y) & 0xffffff;
                if (rgb == 0x00ff00) green++;
                if (rgb == 0xff0000 || rgb == 0x0000ff) extra++;
            }
            require(green > 250 && extra == 0, "两枚图片编号应只显示裁剪后的绿色区域 " + green + "/" + extra);
        }
        String alternative = """
                <mc:AlternateContent xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
                  <mc:Choice Requires="w">%s</mc:Choice><mc:Fallback>%s</mc:Fallback>
                </mc:AlternateContent>
                """;
        String legacy = list.substring(list.indexOf("<w:pict>"), list.indexOf("</w:numPicBullet>"));
        String local = modern.replace(picture, alternative.formatted(picture.replace("r:embed", "r:link"), legacy));
        var fallback = DocxDocument.open(docs.input(item, "", links, Map.of("word/numbering.xml", local.getBytes(UTF_8),
                "word/_rels/numbering.xml.rels", rels(rel("b", "image", "media/b.png")).getBytes(UTF_8),
                "word/media/b.png", png)));
        try (var file = docs.pdf(fallback)) {
            require(text(file, 1).equals("Text"),
                    "外链图片编号应选择本地 VML 备用图，且只输出一次列表");
        }
    }

    private void transparentCrop(String picture, String imageRel) throws IOException {
        // 两列紫色在裁剪区外。保留区依次包含有色透明、低透明度、跨色透明边界和不透明填充。
        int[] row = {0xffff00ff, 0xffff00ff, 0x0014629d, 0x0014629d, 0x1f123456,
                0x1f123456, 0x00ff0000, 0xff10a0e0, 0xff429943, 0xff429943};
        var alpha = new BufferedImage(row.length, 2, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 2; y++) alpha.setRGB(0, y, row.length, 1, row, 0, row.length);
        var data = new ByteArrayOutputStream();
        ImageIO.write(alpha, "PNG", data);
        for (boolean shrink : List.of(false, true)) {
            String crop = "l=\"20000\" r=\"" + (shrink ? -120000 : -20000) + "\"";
            var sample = docs.input(picture.replace("l=\"50000\"", crop), "", imageRel,
                    Map.of("word/media/image.png", data.toByteArray()));
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var images = file.getPage(0).getResources();
                var obj = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject)
                        images.getXObject(images.getXObjectNames().iterator().next());
                var rgb = obj.getOpaqueImage();
                var rgba = obj.getImage();
                require((rgb.getRGB(0, 0) & 0xffffff) == 0x14629d && rgba.getRGB(0, 0) >>> 24 == 0
                                && (rgb.getRGB(9, 0) & 0xffffff) == 0x429943 && rgba.getRGB(9, 0) >>> 24 == 0,
                        "透明像素应保留原色，外部补边仅取裁剪区颜色 " + shrink);
                if (shrink) {
                    int mixed = rgba.getRGB(2, 0);
                    require(Math.abs((mixed >>> 24) - 128) <= 1 && (mixed >> 16 & 255) < 30 && (mixed & 255) > 205,
                            "插值不能把透明红色混入可见蓝色 " + Integer.toHexString(mixed));
                } else {
                    require((rgb.getRGB(2, 0) & 0xffffff) == 0x123456 && rgba.getRGB(2, 0) >>> 24 == 31,
                            "等尺寸裁剪不能损失半透明颜色精度");
                }
            }
        }
    }

    private static int[] svgPixels(DocxDocument doc) throws IOException {
        var bytes = new ByteArrayOutputStream();
        doc.writePdf(bytes);
        try (var file = Loader.loadPDF(bytes.toByteArray())) {
            var resources = file.getPage(0).getResources();
            var image = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject)
                    resources.getXObject(resources.getXObjectNames().iterator().next());
            var bitmap = image.getImage();
            return bitmap.getRGB(0, 0, bitmap.getWidth(), bitmap.getHeight(), null, 0, bitmap.getWidth());
        }
    }

    private void svgBlip(String picture, String imageRel, byte[] preview) throws IOException {
        String rels = imageRel + rel("svg", "image", "media/vector.svg");
        String extended = picture.replace("<a:blip r:embed=\"img\"/>", """
                <a:blip r:embed="img"><a:extLst><a:ext uri="{96DAC541-7B7A-43D3-8B79-37D633B846F1}">
                  <s:svgBlip xmlns:s="http://schemas.microsoft.com/office/drawing/2016/SVG/main" r:embed="svg"/>
                </a:ext></a:extLst></a:blip>""");
        String svg = """
                <svg width="60" height="40" viewBox="0 0 60 40" xmlns="http://www.w3.org/2000/svg">
                  <rect width="30" height="40" fill="blue"/>
                  <rect x="30" width="15" height="40" fill="#ff00ff" opacity=".5"/>%s</svg>""";
        // 左裁一半后，SVG 应是半透明品红和透明，兼容图应是红色和蓝色。
        for (String fragment : List.of("", "<image href=\"file:///missing.png\"/>", "<foreignObject/>",
                "<text font-family=\"Missing SVG Font\" y=\"20\">A</text>", "<g>")) {
            var parts = Map.of("word/media/image.png", preview,
                    "word/media/vector.svg", svg.formatted(fragment).getBytes(UTF_8));
            var doc = DocxDocument.open(docs.input(extended, "", rels, parts));
            try (var file = docs.pdf(doc)) {
                var resources = file.getPage(0).getResources();
                var bitmap = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject)
                        resources.getXObject(resources.getXObjectNames().iterator().next());
                var image = bitmap.getImage();
                int left = image.getRGB(image.getWidth() / 4, 0), right = image.getRGB(image.getWidth() - 1, 0);
                if (fragment.isEmpty()) {
                    require((left & 0xffffff) == 0xff00ff && Math.abs((left >>> 24) - 128) <= 1
                            && right >>> 24 == 0, "SVG 原件、裁切或透明度丢失");
                } else require(left == 0xffff0000 && right == 0xff0000ff, "SVG 应回退到已裁剪的兼容图 " + fragment);
            }
        }
        var data = Map.of("word/media/vector.svg", svg.formatted("").getBytes(UTF_8));
        for (String only : List.of(extended.replace(" r:embed=\"img\"", ""), picture.replace("\"img\"", "\"svg\""))) {
            var doc = DocxDocument.open(docs.input(only, "", rels, data));
            try (var file = docs.pdf(doc)) {
                require(file.getPage(0).getResources().getXObjectNames().iterator().hasNext(),
                        "没有 PNG 时也应绘制包内 SVG");
            }
        }
        for (Path path : docs.fonts()) {
            if (!path.getFileName().toString().equalsIgnoreCase("Calibri.ttf")) continue;
            String label = "<g font-family=\"Calibri\"><text x=\"32\" y=\"28\" font-size=\"18\" fill=\"#00ff00\">A</text></g>";
            var light = docs.findFont("calibril.ttf");
            if (light.isPresent()) {
                // 同图的两个字面分别继承 300、400。文件次序和上一个文字节点均不能改变选择。
                String pair = label.replace("<g ", "<g font-weight=\"300\" ")
                        + label.replace("x=\"32\"", "x=\"47\"").replace("<g ", "<g font-weight=\"400\" ");
                var input = docs.input(extended, "", rels, Map.of("word/media/image.png", preview,
                        "word/media/vector.svg", svg.formatted(pair).getBytes(UTF_8)));
                var mixed = DocxDocument.open(input);
                var forward = svgPixels(mixed.withLayoutFonts(light.get(), path));
                var backward = svgPixels(mixed.withLayoutFonts(path, light.get()));
                var regular = svgPixels(mixed.withLayoutFonts(path));
                var thin = svgPixels(DocxDocument.open(input).withLayoutFonts(light.get()));
                require(Arrays.equals(forward, backward) && !Arrays.equals(forward, regular) && !Arrays.equals(forward, thin)
                        && !Arrays.equals(regular, thin), "SVG 未按实际字重选面或跨文档复用了字体");
                String absent = pair.replace("weight=\"300\"", "weight=\"350\"").replace("weight=\"400\"", "weight=\"500\"");
                var adjacent = DocxDocument.open(docs.input(extended, "", rels, Map.of("word/media/image.png", preview,
                        "word/media/vector.svg", svg.formatted(absent).getBytes(UTF_8))));
                require(Arrays.equals(forward, svgPixels(adjacent.withLayoutFonts(path, light.get()))),
                        "只有 300/400 两款时，350 应优先向下选 300，500 应回到 400");
            }
            var parts = Map.of("word/media/image.png", preview, "word/media/vector.svg", svg.formatted(label).getBytes(UTF_8));
            var doc = DocxDocument.open(docs.input(extended, "", rels, parts));
            // 同一 JVM、同一文档，交替提供和撤去字体。文字和图片缓存均不能越过这条边界。
            for (boolean supplied : new boolean[]{true, false, true}) {
                var bytes = new ByteArrayOutputStream();
                var view = supplied ? doc.withLayoutFonts(path) : doc;
                var result = view.writePdf(bytes);
                require(result.warnings().stream().anyMatch(w -> w.contains("SVG")) != supplied, "SVG 字体回退提示错误");
                try (var file = Loader.loadPDF(bytes.toByteArray())) {
                    var res = file.getPage(0).getResources();
                    var pic = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject)
                            res.getXObject(res.getXObjectNames().iterator().next());
                    var img = pic.getImage();
                    boolean green = false;
                    for (int y = 0; !green && y < img.getHeight(); y++) for (int x = 0; x < img.getWidth(); x++) {
                        if ((img.getRGB(x, y) & 0xffffff) == 0x00ff00) green = true;
                    }
                    require(green == supplied, "SVG 字体或缓存串用");
                }
            }
            String effects = """
                    <a:effectLst><a:softEdge rad="12700"/><a:glow rad="12700"><a:srgbClr val="00FF00"/></a:glow>
                    <a:reflection dist="12700" stA="75000" endA="25000"/></a:effectLst>""";
            var withEffects = DocxDocument.open(docs.input(extended.replace("flipH=\"1\"", "")
                    .replace("</pic:spPr>", effects + "</pic:spPr>"), "", rels, parts));
            for (boolean supplied : new boolean[]{true, false, true}) {
                var view = supplied ? withEffects.withLayoutFonts(path) : withEffects;
                var layers = new java.util.ArrayList<BufferedImage>();
                var bytes = new ByteArrayOutputStream();
                view.writePdf(bytes);
                try (var file = Loader.loadPDF(bytes.toByteArray())) {
                    var res = file.getPage(0).getResources();
                    for (var name : res.getXObjectNames()) {
                        if (res.getXObject(name) instanceof org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject pic) {
                            layers.add(pic.getImage());
                        }
                    }
                }
                require(layers.size() == 3, "PDF 应保留 SVG 柔边主体、倒影与发光");
                for (var layer : layers) {
                    int y = layer.getHeight() / 2;
                    boolean left = layer.getRGB(layer.getWidth() / 4, y) >>> 24 != 0;
                    boolean right = layer.getRGB(layer.getWidth() * 3 / 4, y) >>> 24 != 0;
                    require(left && right != supplied, "SVG 图层须共用按当前字库选定的原图或兼容预览");
                }
            }
        }
    }

    private void drawingLinks(String picture, String relationships, Map<String, byte[]> parts) throws IOException {
        String frame = """
                <w:p><w:r><w:drawing xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
                <wp:inline><wp:extent cx="381000" cy="254000"/>
                <wp:docPr id="1" name="Box" descr="A &amp; B">%s</wp:docPr>
                <a:graphic><a:graphicData><wps:wsp><wps:cNvSpPr/><wps:spPr>
                <a:xfrm rot="5400000"/><a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="126599"/></a:solidFill>
                <a:ln><a:noFill/></a:ln></wps:spPr><wps:bodyPr/></wps:wsp></a:graphicData></a:graphic>
                </wp:inline></w:drawing></w:r></w:p>""";
        String target = "https://example.org";
        String click = "<a:hlinkClick r:id=\"click\"/>";
        String outer = frame.formatted("").replace("<w:r>", "<w:hyperlink r:id=\"click\"><w:r>")
                .replace("</w:r>", "</w:r></w:hyperlink>");
        String filled = frame.formatted(click).replace("<a:solidFill><a:srgbClr val=\"126599\"/></a:solidFill>",
                "<a:blipFill><a:blip r:embed=\"img\"/></a:blipFill>");
        String body = frame.formatted("") + frame.formatted(click) + outer + filled;
        var shapes = DocxDocument.open(docs.input(body, "", relationships, parts, PAGE,
                STYLES.replace("w:lineRule=\"exact\"", "w:lineRule=\"auto\"")));
        try (var file = docs.pdf(shapes)) {
            var links = file.getPage(0).getAnnotations();
            require(links.size() == 3, "实色形状、外围链接、图片填充均应一处可点击，空目标不应产生链接");
            for (int i = 0; i < links.size(); i++) {
                var link = (PDAnnotationLink) links.get(i);
                require(link.getAction() instanceof org.apache.pdfbox.pdmodel.interactive.action.PDActionURI uri
                        && target.equals(uri.getURI()), "图形链接的目标错误");
                var box = link.getRectangle();
                // 图片填充产生的组合图还被行框上下裁掉各 5 磅，链接只能覆盖其中可见的 20 磅。
                float visible = i == 2 ? 20 : 30;
                require(Math.abs(box.getLowerLeftX() - 17) < .01f && Math.abs(box.getWidth() - 20) < .01f
                        && Math.abs(box.getHeight() - visible) < .01f, "旋转形状链接应使用最终绘制坐标 " + box);
            }
        }
        String angled = picture.replace("<a:graphic>", "<wp:docPr id=\"1\" name=\"P\">" + click + "</wp:docPr><a:graphic>")
                .replace("flipH=\"1\"", "rot=\"1800000\" flipH=\"1\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(angled, "", relationships, parts)))) {
            var links = file.getPage(0).getAnnotations();
            require(links.size() == 1 && Math.abs(Lists.first(links).getRectangle().getWidth() - 35.981f) < .01f,
                    "图片应按旋转后可见外框生成链接");
        }
    }

    private static String withGlow(String photo) {
        return photo.replace("</pic:spPr>", """
                <a:effectLst><a:glow rad="12700"><a:srgbClr val="0088FF"/></a:glow></a:effectLst></pic:spPr>""");
    }

    private void fixedInlineCanvas(String inlineCanvas, String exact, String inset, String imageRel,
                                   Map<String, byte[]> imagePart) throws IOException {
        // 固定行高只借同一页的已排空白。画布、普通位图和前文共用相同的绘制位置。
        String fixedStart = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"exact\"/></w:pPr>";
        String spacer = fixedStart + "</w:p>";
        String art = inlineCanvas.replaceFirst("254000", "609600").replace("<w:p>", fixedStart);
        String line = spacer.replace("<w:spacing", "<w:pBdr><w:bottom w:val=\"single\" w:sz=\"16\"/></w:pBdr><w:spacing");
        String photo = exact.replaceFirst("254000", "609600");
        String glow = withGlow(photo);
        String floating = fixedStart + rectangle("<wp:wrapNone/>", 30, 6, 30) + "</w:p>";
        String box = inset.substring(0, inset.indexOf("<wp:anchor")) + "<wp:inline>"
                + inset.substring(inset.indexOf("<wp:extent")).replace("<wp:wrapNone/>", "")
                .replace("</wp:anchor>", "</wp:inline>");
        // 线条位于 8 磅组框中间，完全落在 1 磅行框上方。只有实际着墨才能证明它没有被裁掉。
        String rule = fixedStart.replace("240", "20") + """
                <w:r><w:drawing><wp:inline><wp:extent cx="762000" cy="101600"/>
                <a:graphic><a:graphicData>
                <wpg:wgp xmlns:wpg="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup"
                  xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
                  <wpg:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="762000" cy="101600"/>
                  <a:chOff x="0" y="0"/><a:chExt cx="100" cy="20"/></a:xfrm></wpg:grpSpPr>
                  <wps:wsp><wps:spPr><a:xfrm><a:off x="0" y="10"/><a:ext cx="100" cy="20"/></a:xfrm>
                  <a:custGeom><a:pathLst><a:path w="100" h="20"><a:moveTo><a:pt x="0" y="0"/></a:moveTo>
                  <a:lnTo><a:pt x="100" y="0"/></a:lnTo></a:path></a:pathLst></a:custGeom>
                  <a:noFill/><a:ln w="12700"><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill></a:ln>
                  </wps:spPr></wps:wsp></wpg:wgp></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("X") + rule, "", "", Map.of())))) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            int red = 0;
            for (int y = 0; y < page.getHeight(); y++)
                if ((page.getRGB(80, y) & 0xffffff) == 0xff0000) red++;
            require(red > 0 && red <= 3, "固定行中的组合描边不可消失或变粗 " + red);
        }
        // 外框的留白不能传给内嵌照片。照片上方有正文 X，仍按内框的行高裁切。
        String nested = fixedStart + box.formatted(para("X") + photo) + "</w:p>";
        record Artwork(String preceding, String image, boolean full) {}
        for (var item : List.of(
                new Artwork(spacer.repeat(4), art, true),
                new Artwork(spacer.replace("<w:spacing", "<w:spacing w:after=\"150\"").repeat(2), art, true),
                new Artwork(spacer.repeat(2), art, false),
                new Artwork(spacer.repeat(3) + line, art, false),
                new Artwork(spacer.repeat(3) + para("X"), art, false),
                new Artwork(floating + spacer.repeat(4), art, false),
                new Artwork(fixedStart + rectangle("<wp:wrapNone/>", 30, 6, 0) + "</w:p>" + spacer.repeat(4), art, true),
                new Artwork(floating.replace("<wp:posOffset>0", "<wp:posOffset>1270000") + spacer.repeat(4), art, true),
                new Artwork(spacer.repeat(4), photo, false),
                new Artwork(spacer.repeat(4), glow, false),
                new Artwork(spacer.repeat(5), nested, false))) {
            String body = para("A") + item.preceding() + item.image() + para("B");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", imageRel, imagePart)))) {
                var page = new PDFRenderer(file).renderImage(0);
                int rows = 0;
                for (int y = 0; y < page.getHeight(); y++) {
                    int rgb = page.getRGB(16, y) & 0xffffff;
                    if (rgb == 0xfc7010 || rgb == 0x0000ff || rgb == 0xff0000) rows++;
                }
                require(file.getNumberOfPages() == 1 && (item.full() ? rows >= 47 : rows > 0 && rows <= 12),
                        "固定行画布不能越过正文或边线，普通位图仍应裁切 " + item.full() + "/" + rows + "/" + file.getNumberOfPages());
            }
        }
    }

    private void images() throws IOException {
        var png = colorBands();
        pictureBullets(png.toByteArray());
        String picture = PICTURE;
        String imageRel = IMAGE_REL;
        svgBlip(picture, imageRel, png.toByteArray());
        var imagePart = Map.of("word/media/image.png", png.toByteArray());
        // 两张图各宽 108 磅再加少量 EMU。216 磅宽正文，分别不足一缇时不累加为整缇。
        String inlineRun = picture.substring(picture.indexOf("<w:r>"), picture.indexOf("</w:p>"))
                .replace("254000", "101600").replace("<a:srcRect l=\"50000\"/>", "");
        // 同一行被浮图分成左右两段，两个行内图仍共享指定的对齐点。
        String barrier = rectangle(SQUARE_WRAP, 40, 20, 0)
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>1016000");
        String separatingSpaces = "<w:r><w:t xml:space=\"preserve\">" + " ".repeat(36) + "</w:t></w:r>";
        for (String alignment : List.of("baseline", "center", "top")) for (boolean reverse : List.of(false, true)) {
            String left = inlineRun.replace("101600", reverse ? "304800" : "609600");
            String right = inlineRun.replace("101600", reverse ? "609600" : "304800");
            String pair = "<w:p><w:pPr><w:spacing w:lineRule=\"auto\" w:line=\"240\"/><w:textAlignment w:val=\""
                    + alignment + "\"/></w:pPr>" + barrier + left + separatingSpaces + right + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(pair, "", imageRel, imagePart)))) {
                var raster = new PDFRenderer(file).renderImage(0, 2);
                int x = (reverse ? 25 : 150) * 2;
                int top = 0;
                while (top < raster.getHeight() && (raster.getRGB(x, top) & 0xffffff) == 0xffffff) top++;
                int expected = alignment.equals("baseline") ? 36 : alignment.equals("center") ? 24 : 12;
                require(Math.abs(top - 2 * expected) <= 1,
                        "环绕两侧行内图的对齐点应共用 " + alignment + " " + reverse + " " + top);
            }
        }
        for (int[] delta : List.of(new int[]{0, 634}, new int[]{0, 635}, new int[]{318, 318}, new int[]{6, 6})) {
            String one = inlineRun.replace("381000", String.valueOf(1371600 + delta[0]));
            String two = inlineRun.replace("381000", String.valueOf(1371600 + delta[1]));
            String body = para("A") + "<w:p>" + one + two + "</w:p>" + para("Z");
            var source = docs.input(body, "", imageRel + rel("cfg", "settings", "settings.xml"),
                    Map.of("word/media/image.png", png.toByteArray(), "word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                require(Math.abs(y.get("Z") - y.get("A") - (delta[1] == 635 ? 36 : 24)) < .1,
                        "行内图的占宽应逐图取整 " + Arrays.toString(delta) + " " + y);
            }
        }
        // 行内图前的普通词间空格可以借出已有压缩余量。超出余量时图片应完整换行。
        String spaced = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/><w:jc w:val="both"/></w:pPr>
                  <w:r><w:rPr><w:rFonts w:ascii="Courier New"/><w:sz w:val="20"/></w:rPr>
                  <w:t xml:space="preserve">A%s</w:t></w:r>%s</w:p>
                """;
        var spacedParts = Map.of("word/media/image.png", png.toByteArray(), "word/settings.xml", MODERN);
        for (int blanks : new int[]{34, 43}) {
            var body = spaced.formatted(" ".repeat(blanks), picture.strip().replace("<w:p>", "").replace("</w:p>", ""));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", imageRel + rel("c", "settings", "settings.xml"), spacedParts)))) {
                var page = new PDFRenderer(file).renderImage(0);
                int left = blanks == 34 ? 198 : 12;
                int top = blanks == 34 ? 12 : 24;
                require((page.getRGB(left + 5, top + 8) & 0xffffff) == 0x0000ff
                                && (page.getRGB(left + 24, top + 8) & 0xffffff) == 0xff0000,
                        "压缩空格不应缩放、移出或截断行内图 " + blanks);
            }
        }
        // 10 磅等宽 A 和空格加 30 磅图片，压缩这个空格后的临界宽是 810 缇略多。
        for (boolean east : List.of(false, true)) for (int available : new int[]{810, 811}) {
            String body = spaced.formatted(" ", picture.strip().replace("<w:p>", "").replace("</w:p>", ""))
                    .replace("<w:pPr>", "<w:pPr><w:ind w:right=\"" + (4320 - available) + "\"/>");
            byte[] settings = east ? new String(MODERN, UTF_8)
                    .replace("<w:compat>", "<w:compat><w:useFELayout/>").getBytes(UTF_8) : MODERN;
            var parts = Map.of("word/media/image.png", png.toByteArray(), "word/settings.xml", settings);
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", imageRel + rel("c", "settings", "settings.xml"), parts)))) {
                var page = new PDFRenderer(file).renderImage(0);
                int y = !east && available == 811 ? 20 : 32;
                require((page.getRGB(29, y) & 0xffffff) != 0xffffff && (page.getRGB(37, y) & 0xffffff) == 0xff0000,
                        "贴图空格的可压缩量与版式或断行不符 " + east + "/" + available);
            }
        }
        String cube = "<w:p>" + rectangle("<wp:wrapNone/>", 80, 48, 0)
                .replace("prst=\"rect\"", "prst=\"cube\"")
                .replace("<a:solidFill><a:srgbClr val=\"126599\"/></a:solidFill>", """
                        <a:blipFill><a:blip r:embed="img"/><a:stretch><a:fillRect/></a:stretch></a:blipFill>
                        <a:ln><a:noFill/></a:ln><a:scene3d><a:camera prst="orthographicFront">
                          <a:rot lat="0" lon="3600000" rev="0"/></a:camera><a:lightRig rig="threePt" dir="t"/></a:scene3d>
                        """) + "</w:p>";
        var textured = DocxDocument.open(docs.input(cube, "", imageRel, imagePart));
        try (var file = docs.pdf(textured)) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            require((page.getRGB(80, 76) & 0xffffff) == 0x00ff00 && (page.getRGB(120, 76) & 0xffffff) == 0xff0000
                    && (page.getRGB(68, 28) & 0xffffff) == 0xffffff && (page.getRGB(160, 76) & 0xffffff) == 0xffffff,
                    "图片填充立方体应沿旋转后的各面裁切，不得补满外框");
        }
        var clear = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(6, 2, BufferedImage.TYPE_INT_ARGB), "PNG", clear);
        var transparent = DocxDocument.open(docs.input(cube, "", imageRel, Map.of("word/media/image.png", clear.toByteArray())));
        try (var file = docs.pdf(transparent)) {
            require((new PDFRenderer(file).renderImage(0, 2).getRGB(138, 70) & 0xffffff) == 0xffffff,
                    "透明纹理的侧面不能叠加不透明色块");
        }
        // 普通空格在行内图片前仍可均摊余宽。两种不换行空格、末行空格保持原宽。
        String icon = picture.substring(picture.indexOf("<w:r>"), picture.indexOf("</w:p>"))
                .replace("381000", "127000").replace("254000", "127000");
        // 0.75 倍行距的小图不应把一整行文字还原为单倍行距。大图本身保留完整高度。
        String mixedImage = """
                <w:p><w:pPr><w:spacing w:line="180" w:lineRule="auto"/></w:pPr>
                 <w:r><w:t>%s</w:t></w:r>%s</w:p>
                """;
        String compact = mixedImage.formatted("A", "")
                + mixedImage.formatted("B", icon.replace("cy=\"127000\"", "cy=\"25400\""))
                + mixedImage.formatted("C", "") + mixedImage.formatted("D", "")
                + mixedImage.formatted("E", icon.replace("cy=\"127000\"", "cy=\"254000\""))
                + mixedImage.formatted("F", "");
        for (boolean current : List.of(true, false)) {
            var images = new HashMap<>(imagePart);
            String links = imageRel;
            if (current) {
                images.put("word/settings.xml", MODERN);
                links += rel("conf", "settings", "settings.xml");
            }
            // 0.75 倍行距下，上伸压缩量为首行基线到页顶边距距离的 1/3。
            // 图片最多借用已给的段前留白，只有 1 缇留白时不应向上一行挤入。
            String tallIcon = icon.replace("cy=\"127000\"", "cy=\"254000\"");
            String paidGap = mixedImage.formatted("A", "") + mixedImage.formatted("B", tallIcon)
                    + mixedImage.replace("<w:spacing", "<w:spacing w:before=\"1\"").formatted("C", tallIcon)
                    + mixedImage.replace("<w:spacing", "<w:spacing w:before=\"225\"").formatted("D", tallIcon);
            try (var file = docs.pdf(DocxDocument.open(docs.input(paidGap, "", links, images)))) {
                var y = positions(file, true);
                float full = y.get("B") - y.get("A");
                float share = (y.get("A") - 12) / 3;
                require(Math.abs(y.get("C") - y.get("B") - full) < .01
                                && Math.abs(y.get("D") - y.get("C") - full - 225 / 20f + share) < .01,
                        "首行图文与段前留白共用量错误 " + y);
            }
            try (var file = docs.pdf(DocxDocument.open(docs.input(compact, "", links, images)))) {
                var y = positions(file, true);
                float step = y.get("D") - y.get("C");
                require(Math.abs(y.get("C") - y.get("A") - 2 * step) < .1f
                                && y.get("F") - y.get("D") >= step + 20,
                        "压缩行距只作用于正文，行内图须保留实际高度 " + y);
            }
        }
        String justified = """
                <w:p><w:pPr><w:jc w:val="both"/></w:pPr>
                  <w:r><w:t xml:space="preserve">A B </w:t></w:r>%s<w:r><w:t>C</w:t><w:br/></w:r>
                  <w:r><w:t>D E&#160;</w:t></w:r>%s<w:r><w:t>F</w:t><w:br/></w:r>
                  <w:r><w:t>G H&#x202F;</w:t></w:r>%s<w:r><w:t>I</w:t><w:br/></w:r>
                  <w:r><w:t xml:space="preserve">J K </w:t></w:r>%s<w:r><w:t>L</w:t></w:r>
                </w:p>
                """.formatted(icon, icon, icon, icon);
        try (var file = docs.pdf(DocxDocument.open(docs.input(justified, "", imageRel, imagePart)))) {
            var x = positions(file);
            require(x.get("C") - x.get("B") > 80 && x.get("F") - x.get("E") < 24
                    && x.get("I") - x.get("H") < 24 && x.get("L") - x.get("K") < 24,
                    "图片前的两端对齐只应加宽普通词间空格 " + x);
        }
        // 行内图片的外边框不能伸进上一行。effectExtent 明示留白时则保留完整边框。
        for (boolean padded : List.of(false, true)) {
            String framed = picture.replace("</pic:spPr>", """
                    <a:ln w="76200"><a:solidFill><a:srgbClr val="000000"/></a:solidFill></a:ln></pic:spPr>""");
            if (padded) framed = framed.replace("<a:graphic>", """
                    <wp:effectExtent l="76200" t="76200" r="76200" b="76200"/><a:graphic>""");
            String body = para("") + framed.replace("<w:p>", """
                    <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>""");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", imageRel, imagePart)))) {
                var page = new PDFRenderer(file).renderImage(0);
                int top = 0;
                while (top < page.getHeight() && (page.getRGB(31, top) & 0xffffff) != 0xff0000) top++;
                require(top >= 6 && top + 10 < page.getHeight()
                                && (page.getRGB(31, top - 3) & 0xffffff) == (padded ? 0 : 0xffffff)
                                && (page.getRGB(padded ? 15 : 9, top + 10) & 0xffffff) == 0,
                        "外置图片边框纵向超行或横向被截，预留空间 " + padded + "，图顶 " + top);
            }
        }
        String effectsImage = """
                <w:p><w:r><w:drawing><wp:anchor>
                  <wp:positionH relativeFrom="page"><wp:posOffset>381000</wp:posOffset></wp:positionH>
                  <wp:positionV relativeFrom="page"><wp:posOffset>254000</wp:posOffset></wp:positionV>
                  <wp:extent cx="762000" cy="381000"/><wp:wrapNone/><wp:docPr id="1" name="pic" descr="Colored bars"/>
                  <a:graphic><a:graphicData><pic:pic>
                    <pic:blipFill><a:blip r:embed="img"/></pic:blipFill>
                    <pic:spPr><a:prstGeom prst="rect"/><a:effectLst>
                      <a:glow rad="101600"><a:srgbClr val="0088FF"><a:alpha val="50000"/></a:srgbClr></a:glow>
                      <a:outerShdw dist="381000"><a:srgbClr val="000000"><a:alphaMod val="0"/></a:srgbClr></a:outerShdw>
                      <a:reflection stA="60000" endA="0" dist="127000" dir="5400000" sy="-100000" algn="bl"/>
                    </a:effectLst></pic:spPr>
                  </pic:pic></a:graphicData></a:graphic>
                </wp:anchor></w:drawing></w:r></w:p>
                """;
        var layered = DocxDocument.open(docs.input(effectsImage, "", imageRel, imagePart));
        try (var file = docs.pdf(layered)) {
            var page = new PDFRenderer(file).renderImage(0);
            int glow = page.getRGB(28, 33) >> 16 & 255;
            int near = page.getRGB(43, 64) >> 16 & 255, far = page.getRGB(43, 84) >> 16 & 255;
            require(glow < 200 && (page.getRGB(43, 33) & 0xffffff) == 0x00ff00
                            && (page.getRGB(109, 33) & 0xffffff) == 0xffffff && near < 165 && far - near > 40,
                    "图片发光、阴影透明度或倒影渐隐异常 " + glow + "/" + near + "/" + far);
        }
        String turned = effectsImage.replaceFirst("(?s)<a:outerShdw.*?</a:effectLst>", "</a:effectLst>")
                .replace("<pic:spPr>", "<pic:spPr><a:xfrm rot=\"5400000\" flipH=\"1\"/>");
        var glowImage = DocxDocument.open(docs.input(turned, "", imageRel, imagePart));
        try (var file = docs.pdf(glowImage)) {
            var page = new PDFRenderer(file).renderImage(0);
            require((page.getRGB(43, 35) >> 16 & 255) < 200 && (page.getRGB(60, 46) & 0xffffff) == 0x00ff00
                    && (page.getRGB(35, 35) & 0xffffff) == 0xffffff,
                    "旋转翻转后的发光应跟随图片短边，画面只能变换一次");
        }
        String soft = effectsImage.replaceFirst("(?s)<a:prstGeom.*?</a:effectLst>", """
                <a:prstGeom prst="roundRect"><a:avLst><a:gd name="adj" fmla="val 50000"/></a:avLst></a:prstGeom>
                <a:effectLst><a:softEdge rad="101600"/></a:effectLst>""");
        var sample = new BufferedImage(120, 60, BufferedImage.TYPE_INT_RGB);
        var buffer = new ByteArrayOutputStream();
        ImageIO.write(sample, "PNG", buffer);
        try (var file = docs.pdf(DocxDocument.open(docs.input(soft, "", imageRel, Map.of("word/media/image.png", buffer.toByteArray()))))) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            require((page.getRGB(74, 54) & 255) > 160 && (page.getRGB(120, 70) & 255) < 10
                    && (page.getRGB(74, 54) & 255) > (page.getRGB(120, 54) & 255) + 50,
                    "柔化须从圆角轮廓向内收缩，同时保留图片中心");
        }
        // 描边和不透明位图一起柔化。先柔化黑图再填绿底会让底色透出，漏画则仍是黑色硬边。
        String softened = effectsImage.replaceFirst("(?s)<a:effectLst>.*?</a:effectLst>", """
                <a:solidFill><a:srgbClr val="00FF00"/></a:solidFill>
                <a:ln w="25400"><a:solidFill><a:srgbClr val="000000"/></a:solidFill></a:ln>
                <a:effectLst><a:softEdge rad="76200"/></a:effectLst>""");
        var framedSoft = DocxDocument.open(docs.input(softened, "", imageRel, Map.of("word/media/image.png", buffer.toByteArray())));
        try (var file = docs.pdf(framedSoft)) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            int outer = image.getRGB(29 * 4, 35 * 4) & 255, half = image.getRGB(33 * 4, 35 * 4);
            require(outer > 215 && (half & 255) > 75 && (half & 255) < 170
                            && (half & 255) == (half >> 8 & 255) && (image.getRGB(60 * 4, 35 * 4) & 0xffffff) == 0,
                    "柔化边框或图片中心色异常 " + outer + "/" + Integer.toHexString(half));
        }
        // 原图横向位于 [30,90] 磅，两端有色条。投影从框外向右延伸 6 磅。
        String frameCast = effectsImage.replaceFirst("(?s)<a:effectLst>.*?</a:effectLst>", """
                <a:ln w="101600"><a:solidFill><a:srgbClr val="000000"/></a:solidFill></a:ln>
                <a:effectLst><a:outerShdw dist="76200" dir="0"><a:srgbClr val="FF0000"/></a:outerShdw></a:effectLst>
                %s""");
        for (boolean bevel : List.of(false, true)) {
            String scene = bevel ? """
                    <a:scene3d><a:camera prst="orthographicFront"/><a:lightRig rig="twoPt" dir="t"/></a:scene3d>
                    <a:sp3d><a:bevelT w="25400" h="19050"/></a:sp3d>""" : "";
            try (var file = docs.pdf(DocxDocument.open(docs.input(frameCast.formatted(scene), "", imageRel, imagePart)))) {
                var page = new PDFRenderer(file).renderImage(0);
                int right = bevel ? 94 : 98;
                require((page.getRGB(31, 33) & 0xffffff) == 0x00ff00 && (page.getRGB(88, 33) & 0xffffff) == 0x0000ff
                                && (page.getRGB(right - 2, 33) & 0xffffff) == 0
                                && (page.getRGB(right + 4, 33) & 0xffffff) == 0xff0000
                                && (page.getRGB(right + 7, 33) & 0xffffff) == 0xffffff,
                        "图片投影应从外框投下且保留两侧色条，正视倒角 " + bevel);
            }
        }
        String projectedImage = effectsImage.replaceFirst("(?s)<a:effectLst>.*?</a:effectLst>", """
                <a:scene3d><a:camera prst="isometricRightUp"/><a:lightRig rig="threePt" dir="t"/></a:scene3d>
                <a:sp3d extrusionH="76200"><a:extrusionClr><a:srgbClr val="92D050"/></a:extrusionClr></a:sp3d>
                """);
        var projectedBars = DocxDocument.open(docs.input(projectedImage, "", imageRel, imagePart));
        try (var file = docs.pdf(projectedBars)) {
            var page = new PDFRenderer(file).renderImage(0);
            require((page.getRGB(36, 42) & 0xffffff) != 0xffffff
                            && (page.getRGB(46, 24) & 0xffffff) == 0xffffff
                            && (page.getRGB(73, 49) & 0xffffff) == 0xffffff
                            && (page.getRGB(46, 43) & 0xffffff) == 0x00ff00
                            && (page.getRGB(68, 26) >> 16 & 255) > 170,
                    "等轴测图片的侧壁、原图颜色或倾斜方向错误");
        }
        String otherCamera = projectedImage.replace("isometricRightUp", "perspectiveFront");
        try (var file = docs.pdf(DocxDocument.open(docs.input(otherCamera, "", imageRel, imagePart)))) {
            var page = new PDFRenderer(file).renderImage(0);
            require((page.getRGB(46, 24) & 0xffffff) == 0x00ff00, "其他相机预设应保留原图");
        }
        String imageColumns = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="3600"/><w:tblCellMar>
                  <w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="600"/><w:gridCol w:w="3000"/></w:tblGrid>
                  <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="600"/></w:tcPr>%s</w:tc>
                    <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3000"/></w:tcPr>%s</w:tc></w:tr>
                </w:tbl>
                """.formatted(picture.replace("<w:p>", "<w:p><w:pPr><w:ind w:right=\"2400\"/></w:pPr>"), para("Z"));
        try (var file = docs.pdf(DocxDocument.open(docs.input(imageColumns, "", imageRel, imagePart)))) {
            require(Math.abs(positions(file).get("Z") - 162) < .1, "行内图与右缩进未共同计入表格最小列宽");
        }
        var gray = new BufferedImage(4, 1, BufferedImage.TYPE_BYTE_GRAY);
        byte[] levels = {0, 105, (byte) 180, (byte) 255};
        gray.getRaster().setDataElements(0, 0, levels.length, 1, levels);
        var grayscale = DocxDocument.open(docs.input(picture.replace("<a:srcRect l=\"50000\"/>", ""), "", imageRel,
                Map.of("word/media/image.png", PictureRegion.png(gray).bytes())));
        try (var file = docs.pdf(grayscale)) {
            var resources = file.getPage(0).getResources();
            var bitmap = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject)
                    resources.getXObject(resources.getXObjectNames().iterator().next());
            try (var input = bitmap.createInputStream()) {
                require(Arrays.equals(input.readAllBytes(), levels), "灰度图的中间色阶被重复提亮");
            }
        }
        var grayModel = new java.awt.image.ComponentColorModel(
                java.awt.color.ColorSpace.getInstance(java.awt.color.ColorSpace.CS_GRAY), true, false,
                java.awt.Transparency.TRANSLUCENT, java.awt.image.DataBuffer.TYPE_BYTE);
        var grayWithAlpha = new BufferedImage(grayModel, grayModel.createCompatibleWritableRaster(4, 1), false, null);
        byte[] grayAlpha = {(byte) 255, (byte) 200, 50, 0};
        for (int i = 0; i < levels.length; i++) {
            grayWithAlpha.getRaster().setDataElements(i, 0, new byte[]{levels[i], grayAlpha[i]});
        }
        var softGray = DocxDocument.open(docs.input(picture.replace("<a:srcRect l=\"50000\"/>", ""), "", imageRel,
                Map.of("word/media/image.png", PictureRegion.png(grayWithAlpha).bytes())));
        try (var file = docs.pdf(softGray)) {
            var resources = file.getPage(0).getResources();
            var bitmap = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject)
                    resources.getXObject(resources.getXObjectNames().iterator().next());
            try (var ink = bitmap.createInputStream(); var mask = bitmap.getSoftMask().createInputStream()) {
                require(bitmap.getColorSpace() instanceof org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray
                                && Arrays.equals(ink.readAllBytes(), levels) && Arrays.equals(mask.readAllBytes(), grayAlpha),
                        "灰阶加透明度图应独立保留每个像素的原始灰度和透明度");
            }
        }
        String besideImage = picture.replace("<w:p>", """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>""").replace("</w:p>", """
                <w:r><w:rPr><w:sz w:val="12"/><w:highlight w:val="yellow"/></w:rPr>
                  <w:t xml:space="preserve">X  </w:t></w:r></w:p>""");
        try (var file = docs.pdf(DocxDocument.open(docs.input(besideImage, "", imageRel, imagePart)))) {
            float height = yellowHeight(file);
            require(height >= 5 && height <= 10, "图旁小字和尾空格的高亮不应扩到整张图的高度 " + height);
        }
        String oldImage = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr><w:r>
                <w:pict xmlns:v="urn:schemas-microsoft-com:vml" xmlns:o="urn:schemas-microsoft-com:office:office"
                        xmlns:w10="urn:schemas-microsoft-com:office:word">
                 <v:shapetype id="_x0000_t75" stroked="f">%s</v:shapetype>
                 <v:shape type="#_x0000_t75" style="width:30pt;height:20pt" o:bordertopcolor="this" %s>
                  <v:imagedata r:id="img"/>%s
                 </v:shape>
                </w:pict></w:r></w:p>
                """;
        String vmlPicture = oldImage.formatted("", "", "");
        String watermark = vmlPicture.replace("<v:imagedata ", "<v:imagedata gain=\"19661f\" blacklevel=\"22938f\" ");
        String grayLogo = vmlPicture.replace("<v:imagedata ", "<v:imagedata grayscale=\"t\" ");
        String binaryLogo = vmlPicture.replace("<v:imagedata ", "<v:imagedata bilevel=\"t\" ");
        var variants = DocxDocument.open(docs.input(vmlPicture + watermark + grayLogo + binaryLogo, "", imageRel, imagePart));
        try (var file = docs.pdf(variants)) {
            var resources = file.getPage(0).getResources();
            var tones = new java.util.HashSet<Integer>();
            for (var key : resources.getXObjectNames()) {
                var bitmap = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject) resources.getXObject(key);
                tones.add(bitmap.getImage().getRGB(0, 0) & 0xffffff);
            }
            require(tones.equals(java.util.Set.of(0x00ff00, 0xcdffcd, 0xb6b6b6, 0xffffff)),
                    "同一图片的原色、VML 水印、灰度和黑白版本应分别保留 " + tones);
        }
        var keyColor = DocxDocument.open(docs.input(vmlPicture.replace("<v:imagedata ", "<v:imagedata chromakey=\"red\" ")
                + vmlPicture + vmlPicture.replace("<v:imagedata ", "<v:imagedata chromakey=\"#00ff00\" "), "", imageRel, imagePart));
        try (var file = docs.pdf(keyColor)) {
            var resources = file.getPage(0).getResources();
            var visible = new java.util.HashSet<Integer>();
            for (var key : resources.getXObjectNames()) {
                var item = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject) resources.getXObject(key);
                var pixelsWithAlpha = item.getImage();
                int mask = 0;
                for (int i = 0; i < 6; i++) if (pixelsWithAlpha.getRGB(i, 0) >>> 24 == 255) mask |= 1 << i;
                visible.add(mask);
            }
            require(visible.equals(java.util.Set.of(0b100111, 0b111111, 0b111000)),
                    "同一张图片的两种透明色和原图必须分别缓存 " + visible);
        }
        String square = """
                <w10:bordertop type="single" width="4"/><w10:borderleft type="single" width="4"/>
                <w10:borderbottom type="single" width="4"/><w10:borderright type="single" width="4"/>""";
        String partial = oldImage.formatted(square, "o:borderleftcolor=\"#ff00ff\"",
                "<w10:borderbottom type=\"none\"/><w10:borderright type=\"double\" width=\"8\"/>");
        var custom = DocxDocument.open(docs.input(partial, "", imageRel, imagePart));
        try (var file = docs.pdf(custom)) {
            var page = new PDFRenderer(file).renderImage(0, 4);
            require((page.getRGB(47, 76) & 0xffffff) == 0xff00ff && (page.getRGB(170, 76) & 0xffffff) == 0
                            && (page.getRGB(174, 76) & 0xffffff) == 0xffffff && (page.getRGB(178, 76) & 0xffffff) == 0,
                    "PDF 图片左边框和右双线应分别绘制在图外");
        }
        String logo = picture.replace("</pic:spPr>", "%s</pic:spPr>");
        try (var plain = docs.pdf(DocxDocument.open(docs.input(logo.formatted(""), "", imageRel, imagePart)))) {
            var reference = new PDFRenderer(plain).renderImage(0, 3);
            for (var line : List.of("<a:ln/>", "<a:ln w=\"25400\"><a:noFill/></a:ln>",
                    "<a:ln w=\"25400\"><a:solidFill><a:srgbClr val=\"000000\"/></a:solidFill></a:ln>")) {
                var doc = DocxDocument.open(docs.input(logo.formatted(line), "", imageRel, imagePart));
                boolean black = line.contains("solidFill");
                try (var file = docs.pdf(doc)) {
                    var page = new PDFRenderer(file).renderImage(0, 3);
                    int changed = 0;
                    for (int y = 0; y < 120; y++) for (int x = 12; x < 150; x++)
                        if (page.getRGB(x, y) != reference.getRGB(x, y)) changed++;
                    require(black ? changed > 50 : changed == 0, "只有明示的实色线条才能给普通图片添框 " + line);
                }
            }
        }
        String tilted = picture.replace("381000", "1270000").replace("flipH=\"1\"", "rot=\"1320000\"")
                .replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>");
        var turn = DocxDocument.open(docs.input(para("Title") + tilted + para("Footer"), "", imageRel, imagePart));
        try (var file = docs.pdf(turn)) {
            var image = new PDFRenderer(file).renderImage(0, 2);
            int colored = 0;
            for (int y = 24; y < 100; y++) for (int x = 12; x < 260; x++) {
                int rgb = image.getRGB(x, y);
                if (Math.abs((rgb & 255) - (rgb >> 16 & 255)) > 100) {
                    colored++;
                    require(y >= 48, "旋转图片盖住了前一行 " + y);
                }
            }
            require(colored > 1000, "旋转图片仍须可见");
        }
        ink(picture.substring(picture.indexOf("<w:drawing>"), picture.indexOf("</w:r>")), imageRel, imagePart);
        String exact = picture.replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"exact\"/></w:pPr>");
        String inset = rectangle("<wp:wrapNone/>", 160, 65, 0).replace("</wps:wsp>", """
                <wps:txbx><w:txbxContent>%s</w:txbxContent></wps:txbx>
                <wps:bodyPr lIns="0" tIns="0" rIns="0" bIns="0"><a:noAutofit/></wps:bodyPr></wps:wsp>""");
        String withBackground = inset.formatted(para("Visible")).replace("<a:solidFill><a:srgbClr val=\"126599\"/></a:solidFill>",
                "<a:blipFill><a:blip r:embed=\"img\"/><a:stretch><a:fillRect/></a:stretch></a:blipFill>");
        String texture = withBackground.replace("<a:stretch><a:fillRect/></a:stretch>",
                "<a:tile tx=\"12700\" sx=\"200000\" sy=\"200000\" flip=\"x\" algn=\"tl\"/>");
        var repeated = DocxDocument.open(docs.input("<w:p>" + texture + "</w:p>", "", imageRel, imagePart));
        try (var file = docs.pdf(repeated)) {
            var resources = file.getPage(0).getResources();
            var key = resources.getXObjectNames().iterator().next();
            var tiled = ((org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject) resources.getXObject(key)).getImage();
            require(tiled.getWidth() == 160 && tiled.getHeight() == 65 && tiled.getRGB(6, 0) == 0xff0000ff
                            && tiled.getRGB(7, 0) == tiled.getRGB(6, 0) && tiled.getRGB(13, 0) == 0xff00ff00,
                    "纹理的缩放、偏移和交替镜像应在外框内部重复");
        }
        for (boolean missing : new boolean[]{false, true}) {
            var doc = DocxDocument.open(docs.input("<w:p>" + withBackground + "</w:p>", "", missing ? "" : imageRel, imagePart));
            try (var file = docs.pdf(doc)) {
                var bitmap = new PDFRenderer(file).renderImage(0);
                require(text(file, 1).equals("Visible") && ((bitmap.getRGB(40, 40) & 0xffffff) == 0x00ff00) != missing,
                        "背景图不能吞掉或重复文本框内容");
            }
        }
        for (boolean free : new boolean[]{true, false}) {
            String inside = (free ? "<w:p/>" : para("X")) + "<w:p/>" + exact.replace("254000", "381000") + para("B");
            var box = DocxDocument.open(docs.input("<w:p>" + inset.formatted(inside) + "</w:p>", "", imageRel, imagePart));
            try (var file = docs.pdf(box)) {
                var page = new PDFRenderer(file).renderImage(0);
                int rows = 0;
                for (int y = 0; y < page.getHeight(); y++) {
                    if ((page.getRGB(34, y) & 0xffffff) == 0xff0000) rows++;
                }
                require(free ? rows >= 29 : rows > 0 && rows <= 12,
                        "只允许独占行内图向上使用完整的空段，不能遮住前一段正文 " + free + " " + rows);
            }
        }
        String inlineCanvas = picture.replace("<pic:pic>", """
                <wpc:wpc xmlns:wpc="http://schemas.microsoft.com/office/word/2010/wordprocessingCanvas">
                <wpc:bg><a:solidFill><a:srgbClr val="FC7010"/></a:solidFill></wpc:bg><pic:pic>
                """).replace("<a:xfrm flipH=\"1\"/>", """
                <a:xfrm><a:off x="127000" y="0"/><a:ext cx="254000" cy="254000"/></a:xfrm>
                """).replace("</pic:pic>", "</pic:pic></wpc:wpc>");
        fixedInlineCanvas(inlineCanvas, exact, inset, imageRel, imagePart);
        // 双向行的右边界为 228 + 6 磅。超宽画布应从该边界向左伸出。
        String wideCanvas = inlineCanvas.replace("381000", "3111500")
                .replace("<w:p>", "<w:p><w:pPr><w:bidi/><w:ind w:left=\"-120\"/></w:pPr>");
        try (var file = docs.pdf(DocxDocument.open(docs.input(wideCanvas, "", imageRel, imagePart)))) {
            var page = new PDFRenderer(file).renderImage(0);
            require((page.getRGB(232, 17) & 0xffffff) == 0xfc7010 && (page.getRGB(236, 17) & 0xffffff) == 0xffffff,
                    "超宽行内画布应保留双向段落的右侧起点");
        }
        String linkedPicture = """
                <pic:pic><pic:nvPicPr><pic:cNvPr id="3" name="Logo"><a:hlinkClick r:id="click"/></pic:cNvPr>
                <pic:cNvPicPr/></pic:nvPicPr>
                """;
        String canvasPicture = inlineCanvas.replace("<pic:pic>", linkedPicture);
        String canvasRel = imageRel + rel("click", "hyperlink", "https://example.org").replace("/>", " TargetMode=\"External\"/>");
        drawingLinks(picture, canvasRel, imagePart);
        var canvas = DocxDocument.open(docs.input(canvasPicture, "", canvasRel, imagePart));
        try (var file = docs.pdf(canvas)) {
            var page = new PDFRenderer(file).renderImage(0);
            require((page.getRGB(16, 17) & 0xffffff) == 0xfc7010 && (page.getRGB(25, 17) & 0xffffff) == 0xff0000,
                    "行内画布应保留底色和使用画布原点定位的图片");
            require(file.getPage(0).getAnnotations().size() == 1,
                    "组合中的图片链接应只覆盖图片本身");
        }
        String owner = """
                <wp:docPr id="1" name="Art"><a:hlinkClick r:id="groupClick"/></wp:docPr><a:graphic>
                """;
        String both = canvasRel + rel("groupClick", "hyperlink", "https://example.org/frame")
                .replace("/>", " TargetMode=\"External\"/>");
        // 两个子图之间留 5 磅空隙。父级链接只传给没有独立目标的子图。
        String sibling = inlineCanvas.substring(inlineCanvas.indexOf("<pic:pic>"), inlineCanvas.indexOf("</wpc:wpc>"))
                .replace("x=\"127000\"", "x=\"0\"").replace("cx=\"254000\"", "cx=\"63500\"");
        String source = canvasPicture.replace("<a:graphic>", owner).replace("</wpc:wpc>", sibling + "</wpc:wpc>");
        for (boolean allowed : new boolean[]{true, false}) {
            String relations = allowed ? both : both.replace("https://example.org/frame", "file:///private/frame");
            var art = DocxDocument.open(docs.input(source, "", relations, imagePart));
            try (var file = docs.pdf(art)) {
                var links = file.getPage(0).getAnnotations();
                require(links.size() == (allowed ? 2 : 1), "组合图不能重复链接或泄漏未允许的目标");
                var widths = new HashMap<String, Integer>();
                for (var item : links) {
                    var link = (PDAnnotationLink) item;
                    String uri = link.getAction().getCOSObject().getString("URI");
                    widths.put(uri, Math.round(link.getRectangle().getWidth()));
                }
                require(widths.equals(allowed ? Map.of("https://example.org", 20, "https://example.org/frame", 5)
                        : Map.of("https://example.org", 20)), "子图应保留各自目标，画布背景和间隙无热点 " + widths);
            }
        }
        String full = picture.replace("cy=\"254000\"", "cy=\"1270000\"");
        String autoSpacing = STYLES.replace("w:lineRule=\"exact\"", "w:lineRule=\"auto\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(full, "<w:docGrid w:type=\"lines\" w:linePitch=\"260\"/>",
                imageRel, imagePart, PAGE, autoSpacing)))) {
            var page = new PDFRenderer(file).renderImage(0);
            require(file.getNumberOfPages() == 1 && (page.getRGB(37, 111) & 0xffffff) == 0xff0000
                    && (page.getRGB(37, 115) & 0xffffff) == 0xffffff, "独占一页的行内图应保持原尺寸并完整落在纸内");
        }
        String anchor = picture.replace("<wp:inline>", """
                <wp:anchor><wp:positionH relativeFrom="column"><wp:posOffset>0</wp:posOffset></wp:positionH>
                <wp:positionV relativeFrom="paragraph"><wp:posOffset>-50800</wp:posOffset></wp:positionV>
                """).replace("</wp:inline>", "</wp:anchor>")
                .replace("<wp:extent cx=\"381000\" cy=\"254000\"/>",
                        "<wp:extent cx=\"2743200\" cy=\"1168400\"/><wp:wrapSquare wrapText=\"bothSides\"/>");
        // 页顶空段仅含浮图，图底超过版心但仍在纸内。两张允许重叠的图沿用各自偏移。
        String tall = anchor.replace("-50800", "0").replace("1168400", "1244600")
                .replace("<wp:anchor>", "<wp:anchor allowOverlap=\"1\">");
        String insetPhoto = tall.substring(tall.indexOf("<w:r>"), tall.indexOf("</w:p>"))
                .replace("2743200", "2540000").replace("1244600", "1193800")
                .replace(">0</wp:posOffset></wp:positionH>", ">101600</wp:posOffset></wp:positionH>")
                .replace(">0</wp:posOffset></wp:positionV>", ">25400</wp:posOffset></wp:positionV>")
                .replace("flipH=\"1\"", "flipH=\"0\"");
        var pictureParts = Map.of("word/media/image.png", png.toByteArray(), "word/settings.xml", MODERN);
        var pictureRels = imageRel + rel("config", "settings", "settings.xml");
        for (boolean pair : List.of(false, true)) {
            String images = pair ? tall.replace("</w:p>", insetPhoto + "</w:p>") : tall;
            try (var file = docs.pdf(DocxDocument.open(docs.input(images + para("Next"), "", pictureRels, pictureParts)))) {
                var page = new PDFRenderer(file).renderImage(0);
                require(file.getNumberOfPages() == 2 && text(file, 1).isEmpty() && text(file, 2).equals("Next")
                                && (page.getRGB(15, 13) & 0xffffff) == 0x0000ff
                                && (page.getRGB(190, 104) & 0xffffff) == (pair ? 0x0000ff : 0xff0000)
                                && (page.getRGB(190, 109) & 0xffffff) == 0xff0000
                                && (page.getRGB(190, 111) & 0xffffff) == 0xffffff,
                        "页首浮图应保持原尺寸、相互位置及下文环绕 " + pair);
            }
        }
        String footer = "<w:ftr xmlns:w='" + W + "'>" + para("F") + "</w:ftr>";
        var withFooter = new HashMap<>(pictureParts);
        withFooter.put("word/footer.xml", footer.getBytes(UTF_8));
        String ref = "<w:footerReference w:type='default' r:id='foot'/>";
        rejects(() -> docs.pdf(DocxDocument.open(docs.input(tall, ref, pictureRels
                + rel("foot", "footer", "footer.xml"), withFooter))).close());
        String tooTall = tall.replace("1244600", "1422400");
        rejects(() -> docs.pdf(DocxDocument.open(docs.input(tooTall, "", pictureRels, pictureParts))).close());
        // 后文锚定在页顶的上下环绕图先让前文下移。锚点若因此放不下，只把图和锚点推到次页。
        String heading = "<w:hdr xmlns:w=\"" + W + "\">" + para("H") + "</w:hdr>";
        var withHeader = new HashMap<>(pictureParts);
        withHeader.put("word/header.xml", heading.getBytes(UTF_8));
        String headerLink = "<w:headerReference w:type=\"default\" r:id=\"head\"/>";
        String topImage = anchor.replace("2743200", "609600").replace("1168400", "304800")
                .replace("column", "page").replace("paragraph", "margin").replace("-50800", "38100")
                .replace(">0</wp:posOffset>", ">1219200</wp:posOffset>");
        String stacked = topImage.replace(SQUARE_WRAP, "<wp:wrapTopAndBottom/>");
        for (boolean prior : List.of(false, true)) for (int count : new int[]{3, 5}) {
            String body = (prior ? topImage : "<w:p/>") + para("A") + "<w:p/>".repeat(count - 2)
                    + stacked + para("Z");
            var input = docs.input(body, headerLink, pictureRels + rel("head", "header", "header.xml"), withHeader);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var y = positions(file, true);
                boolean moved = count == 5;
                int imagePage = moved ? 1 : 0;
                var bitmap = new PDFRenderer(file).renderImage(imagePage);
                require(file.getNumberOfPages() == imagePage + 1 && text(file, imagePage + 1).contains("Z")
                                && Math.abs(y.get("H") - 9.6f) < .2f
                                && Math.abs(y.get("A") - (moved ? 33.6f : 60.6f)) < .2f
                                && (bitmap.getRGB(130, 18) & 0xffffff) == 0xff0000,
                        "页顶上下环绕图的回排、分页或页眉位置错误 " + prior + "/" + count + y);
            }
        }
        // 首行原本在侧绕图上方。向下避让后应留在图左侧，不能只平移纵坐标。
        String leadLogo = topImage.replace("38100", "254000")
                .replace("<w:p>", "<w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr>")
                .replace("</w:p>", "<w:r><w:t>A</w:t></w:r></w:p>");
        String later = stacked.replace("1219200", "152400");
        try (var file = docs.pdf(DocxDocument.open(docs.input(leadLogo + "<w:p/>".repeat(2) + later + para("Z"),
                headerLink, pictureRels + rel("head", "header", "header.xml"), withHeader)))) {
            var x = positions(file);
            var y = positions(file, true);
            require(file.getNumberOfPages() == 1 && x.get("A") < 90 && Math.abs(y.get("A") - 48.6f) < .2f,
                    "回排首行时文字应继续避让侧绕图 " + x + y);
        }
        String squarePhoto = "<w:p/>" + para("A") + "<w:p/>".repeat(3) + topImage + para("Z");
        try (var file = docs.pdf(DocxDocument.open(docs.input(squarePhoto, headerLink,
                pictureRels + rel("head", "header", "header.xml"), withHeader)))) {
            require(file.getNumberOfPages() == 1 && Math.abs(positions(file, true).get("A") - 33.6f) < .2f,
                    "侧绕图片不能按上下环绕区域整体回排");
        }
        // 页坐标图片避让前面的段落，两幅图在不同段落上仍可共同约束同一行。
        String aheadImage = anchor.replace("2743200", "609600").replace("1168400", "304800")
                .replace("paragraph", "page").replace("-50800", "152400");
        String secondImage = aheadImage.replace(">0</wp:posOffset>", ">609600</wp:posOffset>");
        String contour = """
                <wp:wrapTight wrapText="bothSides"><wp:wrapPolygon>
                  <wp:start x="0" y="0"/><wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/>
                  <wp:lineTo x="21600" y="0"/><wp:lineTo x="0" y="0"/>
                </wp:wrapPolygon></wp:wrapTight>
                """;
        for (boolean tightEdge : new boolean[]{false, true}) {
            String left = tightEdge ? aheadImage.replace(SQUARE_WRAP, contour) : aheadImage;
            String example = para("A") + para("B") + para("C") + secondImage + left;
            try (var file = docs.pdf(DocxDocument.open(docs.input(example, "", imageRel, imagePart)))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("A") - 108) < .1f && Math.abs(x.get("B") - 108) < .1f
                        && Math.abs(x.get("C") - (tightEdge ? 60 : 12)) < .1f, "两幅浮图的回排和轮廓下边界错误 " + x);
            }
        }
        // 图框伸过版心底部。下一页同一段的续行要恢复整栏，前一页仍需避让。
        String overhang = aheadImage.replace("152400", "1066800").replace("304800", "457200")
                .replace("</w:p>", """
                        <w:r><w:t>W</w:t><w:br/><w:t>X</w:t><w:br/><w:t>Y</w:t><w:br/><w:t>Z</w:t></w:r></w:p>
                        """).replace("<w:p>", "<w:p><w:pPr><w:widowControl w:val=\"0\"/></w:pPr>");
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("P").repeat(5) + overhang, "", imageRel, imagePart)))) {
            var x = positions(file);
            require(file.getNumberOfPages() == 2 && text(file, 2).strip().equals("Z")
                    && Math.abs(x.get("Y") - 60) < .1f && Math.abs(x.get("Z") - 12) < .1f,
                    "图片的环绕区跨页污染了后续文字 " + x);
        }
        String rotated = anchor.replace("2743200", "1016000").replace("1168400", "254000")
                .replace(">0</wp:posOffset>", ">508000</wp:posOffset>").replace("-50800", "508000")
                .replace("flipH=\"1\"", "flipH=\"1\" rot=\"5400000\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(rotated, "", imageRel + rel("config", "settings", "settings.xml"),
                Map.of("word/media/image.png", png.toByteArray(), "word/settings.xml", MODERN))))) {
            var bitmap = new PDFRenderer(file).renderImage(0);
            require((bitmap.getRGB(92, 30) & 0xffffff) == 0x0000ff
                    && (bitmap.getRGB(92, 95) & 0xffffff) == 0xff0000
                    && (bitmap.getRGB(62, 72) & 0xffffff) == 0xffffff,
                    "旋转浮图应绕未旋转图框中心旋转，不能把外接框的左上角放在锚点");
        }
        try (var file = docs.pdf(DocxDocument.open(docs.input(anchor + para("Below"), "", imageRel, imagePart)))) {
            var page = new PDFRenderer(file).renderImage(0);
            require(file.getNumberOfPages() == 2 && text(file, 2).contains("Below")
                    && (page.getRGB(180, 9) & 0xffffff) == 0xff0000 && (page.getRGB(180, 101) & 0xffffff) == 0xffffff,
                    "独立浮图的空段落标记不应推走图片，原负偏移与后文环绕均须保留");
        }
        String webStyles = STYLES.replace("</w:styles>", """
                <w:style w:type="character" w:styleId="WebChar"><w:rPr><w:webHidden/></w:rPr></w:style>
                <w:style w:type="paragraph" w:styleId="WebPara"><w:rPr><w:webHidden/></w:rPr></w:style>
                </w:styles>
                """);
        String hidden = "<w:r><w:rPr><w:webHidden/></w:rPr>";
        var printOnly = DocxDocument.open(docs.input(picture.replace("<w:r>", hidden)
                + "<w:p>" + rectangle("<wp:wrapNone/>", 24, 10, 0).replace("<w:r>", hidden) + "</w:p>"
                + """
                <w:p><w:r><w:rPr><w:rStyle w:val="WebChar"/></w:rPr><w:t>ShowChar</w:t></w:r></w:p>
                <w:p><w:pPr><w:pStyle w:val="WebPara"/></w:pPr>
                  <w:r><w:t>OnlyPrint</w:t><w:tab/><w:br/><w:br w:type="column"/><w:br w:type="page"/></w:r>
                  <w:r><w:rPr><w:webHidden w:val="0"/></w:rPr><w:t>ShowDirect</w:t></w:r></w:p>
                """, "", rel("img", "image", "media/image.png"),
                Map.of("word/media/image.png", png.toByteArray()), PAGE, webStyles));
        try (var file = docs.pdf(printOnly)) {
            require(file.getNumberOfPages() >= 2 && file.getPage(0).getResources().getXObjectNames().iterator().hasNext()
                    && text(file, 1).contains("OnlyPrint") && text(file, file.getNumberOfPages()).contains("ShowDirect"),
                    "w:webHidden 不应使打印时的图、文字和分页符消失");
        }
        String small = picture.replace("cy=\"254000\"", "cy=\"19050\"")
                .replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\"20\" w:lineRule=\"atLeast\"/></w:pPr>")
                .replace("</w:drawing>", "</w:drawing><w:tab/>");
        String probe = para("A") + para("B") + small + para("C") + small.replace("<w:tab/>", "<w:t>M</w:t>") + para("D");
        try (var file = docs.pdf(DocxDocument.open(docs.input(probe, "", rel("img", "image", "media/image.png"),
                Map.of("word/media/image.png", png.toByteArray()), PAGE,
                STYLES.replace("w:lineRule=\"exact\"", "w:lineRule=\"auto\""))))) {
            var y = positions(file, true);
            float normal = y.get("B") - y.get("A");
            require(Math.abs(y.get("C") - y.get("B") - normal - 1.5f) < .1f
                    && Math.abs(y.get("D") - y.get("C") - normal * 2) < .1f,
                    "最小行距应保留签字线的实际高度，同行有可见文字时仍需容纳文字");
        }
        var doc = DocxDocument.open(docs.input(picture + picture, "", rel("img", "image", "media/image.png"),
                Map.of("word/media/image.png", png.toByteArray())));
        var padded = DocxDocument.open(docs.input(picture.replace("l=\"50000\"", "l=\"50000\" r=\"-50000\""),
                "", rel("img", "image", "media/image.png"), Map.of("word/media/image.png", png.toByteArray())));
        try (var file = docs.pdf(padded)) {
            var resources = file.getPage(0).getResources();
            var key = resources.getXObjectNames().iterator().next();
            var bitmap = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject) resources.getXObject(key);
            require((bitmap.getOpaqueImage().getRGB(4, 0) & 0xffffff) == 0x0000ff
                    && (bitmap.getImage().getRGB(4, 0) >>> 24) == 0, "透明留白不能引入黑边或泄露裁剪区");
        }
        transparentCrop(picture, imageRel);
        try (var file = docs.pdf(doc)) {
            var resources = file.getPage(0).getResources();
            var names = resources.getXObjectNames().iterator();
            var cropped = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject) resources.getXObject(names.next());
            require(!names.hasNext() && cropped.getWidth() == 3 && cropped.getHeight() == 2
                    && (cropped.getImage().getRGB(0, 0) & 0xffffff) == 0xff0000, "裁剪图片应复用且不保留被裁掉的像素");
            var pageImage = new PDFRenderer(file).renderImage(0);
            require((pageImage.getRGB(16, 10) & 0xffffff) == 0xffffff
                    && (pageImage.getRGB(16, 23) & 0xffffff) == 0xffffff
                    && (pageImage.getRGB(16, 25) & 0xffffff) == 0x0000ff, "固定行距没有按行裁切图片");
            require((pageImage.getRGB(16, 20) & 0xffffff) == 0x0000ff
                    && (pageImage.getRGB(36, 20) & 0xffffff) == 0xff0000, "PDF 图片翻转或位置错误");
        }
        String run = picture.strip().replace("<w:p>", "").replace("</w:p>", "");
        String thin = run.replace("254000", "19050");
        String blank = "<w:r><w:rPr><w:sz w:val=\"12\"/></w:rPr><w:tab/></w:r>";
        String tiny = blank.replace("<w:tab/>", "<w:t>M</w:t>");
        String lines = para("A") + para("B") + "<w:p>" + blank + thin + "</w:p>" + para("C")
                + "<w:p>" + thin + blank + "</w:p>" + para("D") + "<w:p>" + tiny + thin + "</w:p>";
        for (int mode : List.of(14, 15)) {
            String settings = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:compatSetting w:name=\"compatibilityMode\""
                    + " w:val=\"" + mode + "\"/></w:compat></w:settings>";
            var parts = Map.of("word/settings.xml", settings.getBytes(UTF_8), "word/media/image.png", png.toByteArray());
            try (var file = docs.pdf(DocxDocument.open(docs.input(lines, "", imageRel + rel("config", "settings", "settings.xml"),
                    parts, PAGE, autoSpacing)))) {
                var pos = positions(file, true);
                float step = pos.get("B") - pos.get("A");
                require(Math.abs(pos.get("C") - pos.get("B") - step * (mode == 14 ? 5f / 3 : 2)) < .1
                        && Math.abs(pos.get("D") - pos.get("C") - step * 2) < .1,
                        "制表符在行内图前后对纯图行高的影响错误 " + mode);
                float mixed = pos.get("M") - pos.get("D");
                require(mode == 14 ? mixed < step - 1 : mixed > step,
                        "图文混排行应按兼容模式分配基线上方的空间 " + mode);
            }
            // 行内图的下划线占用图所在 run 的下伸部，只有段落标记带下划线则不占。
            String rule = "<w:rPr><w:u w:val=\"words\" w:color=\"990099\"/></w:rPr>";
            String marks = para("A") + picture + para("B")
                    + picture.replace("<w:p>", "<w:p><w:pPr>" + rule + "</w:pPr>") + para("C")
                    + picture.replace("<w:r>", "<w:r>" + rule) + para("D");
            try (var file = docs.pdf(DocxDocument.open(docs.input(marks, "", imageRel + rel("config", "settings", "settings.xml"),
                    parts, PAGE.replace("2400", "3600"), autoSpacing)))) {
                var pos = positions(file, true);
                float plain = pos.get("B") - pos.get("A");
                // 纯图行高 20，页顶留白 12。以实际文字行高扣掉基线上方的距离，兼容缺字体回退。
                float descent = (plain - 20) - (pos.get("A") - 12);
                require(Math.abs(pos.get("C") - pos.get("B") - plain) < .1
                                && descent > 0 && Math.abs(pos.get("D") - pos.get("C") - plain - descent) < .2,
                        "行内图下划线应按图片所在文字的字号保留下伸距离 " + mode + " " + pos);
                var paintedMark = new PDFRenderer(file).renderImage(0, 4);
                int colored = 0;
                for (int y = 0; y < paintedMark.getHeight(); y++) {
                    if ((paintedMark.getRGB(80, y) & 0xffffff) == 0x990099) colored++;
                }
                require(colored > 0 && colored <= 4, "行内图的单词下划线应只绘制一次 " + mode + " " + colored);
            }
            // 行距缩紧量取文字行高。段尾 9 磅，图所在 run 为 18 磅时，两种模式的小图行高不同。
            String tight = """
                    <w:p><w:pPr><w:spacing w:line="228" w:lineRule="auto"/></w:pPr>"""
                    + run.replace("<a:xfrm flipH=\"1\"/>", "") + "</w:p>";
            String smallIcon = tight.replace("254000", "76200").replace("<w:r>", """
                    <w:r><w:rPr><w:sz w:val="36"/></w:rPr>""");
            // 20 磅图，上下留白 4.5 和 8.05 磅。0.95 倍能放下投影，0.75 倍会盖住上一行。
            String reserved = tight.replace("<a:graphic>", """
                    <wp:effectExtent l="0" t="57150" r="0" b="102235"/><a:graphic>""");
            String cast = reserved.replace("</pic:spPr>", """
                    <a:effectLst><a:outerShdw blurRad="63500" dist="25400" dir="2700000">
                    <a:srgbClr val="333333"/></a:outerShdw></a:effectLst></pic:spPr>""");
            String mirror = reserved.replace("102235", "279400").replace("</pic:spPr>", """
                    <a:effectLst><a:reflection stA="60000" endA="0" dist="25400" sy="-100000"/>
                    </a:effectLst></pic:spPr>""");
            String compressed = para("A") + para("B") + smallIcon + para("C") + cast + para("D") + tight + para("E")
                    + cast.replace("228", "180") + para("F") + mirror + para("G") + cast.replace("228", "300") + para("H");
            try (var file = docs.pdf(DocxDocument.open(docs.input(compressed, "", imageRel + rel("config", "settings", "settings.xml"),
                    parts, PAGE.replace("2400", "7200"), autoSpacing)))) {
                var y = positions(file, true);
                float step = y.get("B") - y.get("A");
                require(Math.abs(y.get("C") - y.get("B") - step * (mode == 14 ? 1.95f : 2.9f)) < .1
                                && Math.abs(y.get("D") - y.get("C") - step * .95f - 32.55f) < .1,
                        "自动行距应收回小图和投影上方的空白 " + mode + " " + y);
                require(Math.abs(y.get("E") - y.get("D") - step - 20) < .1
                                && Math.abs(y.get("F") - y.get("E") - step - 32.55f) < .1
                                && Math.abs(y.get("G") - y.get("F") - step - 46.5f) < .1
                                && Math.abs(y.get("H") - y.get("G") - step * 1.25f - 32.55f) < .1,
                        "不得压入原图、投影、倒影或丢失加宽行距 " + mode + " " + y);
                var raster = new PDFRenderer(file).renderImage(0, 4);
                // 以标记行的下伸部定位 80 像素高的画面。倒影与原图相隔 2 磅。
                float descent = 12 + step - y.get("A");
                int top = Math.round((y.get("C") + descent + 4.5f - step * .05f) * 4);
                int plain = Math.round((y.get("D") + descent) * 4);
                int reflection = Math.round((y.get("F") + descent + 26.5f) * 4);
                require((raster.getRGB(80, top + 1) & 0xffffff) == 0xff0000
                                && (raster.getRGB(80, top + 78) & 0xffffff) == 0xff0000
                                && (raster.getRGB(80, plain + 1) & 0xffffff) == 0xff0000
                                && (raster.getRGB(80, plain + 78) & 0xffffff) == 0xff0000
                                && (raster.getRGB(80, reflection + 4) & 255) < 200
                                && (raster.getRGB(80, reflection + 81) & 0xffffff) == 0xffffff,
                        "缩紧行距不能移动图框内的画面、裁图或让倒影越界 " + mode);
            }
        }
        String pair = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/>
                  <w:textAlignment w:val="%s"/></w:pPr>""" + run
                + run.replace("381000", "190500").replace("254000", "127000") + "</w:p>";
        var aligned = DocxDocument.open(docs.input(pair.formatted("center") + pair.formatted("top")
                        + pair.formatted("baseline"), "", rel("img", "image", "media/image.png"),
                Map.of("word/media/image.png", png.toByteArray())));
        try (var file = docs.pdf(aligned)) {
            var pageImage = new PDFRenderer(file).renderImage(0);
            for (int row = 0; row < 3; row++) {
                int start = 12 + 20 * row;
                int offset = new int[]{5, 0, 10}[row];
                for (int y = 1; y < 20; y += 2) {
                    if (y == offset || y == offset + 10) continue;
                    boolean filled = (pageImage.getRGB(50, start + y) & 0xffffff) != 0xffffff;
                    require(filled == (y > offset && y < offset + 10), "并排小图纵向对齐错误，第 " + (row + 1) + " 行");
                }
            }
        }
        String framed = picture.replace("<w:p>", """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>""")
                .replace("<a:graphic>", "<wp:effectExtent l=\"25400\" t=\"25400\" r=\"25400\" b=\"25400\"/><a:graphic>")
                .replace("<a:xfrm flipH=\"1\"/>", """
                        <a:prstGeom prst="ellipse"/>
                        <a:ln w="25400"><a:solidFill><a:srgbClr val="0088EE"/></a:solidFill>
                          <a:prstDash val="dash"/></a:ln>""");
        var oval = DocxDocument.open(docs.input(framed, "", rel("img", "image", "media/image.png"),
                Map.of("word/media/image.png", png.toByteArray())));
        try (var file = docs.pdf(oval)) {
            var raster = new PDFRenderer(file).renderImage(0, 4);
            int blue = 0;
            for (int y = 0; y < 180; y++) {
                for (int x = 0; x < 200; x++) if ((raster.getRGB(x, y) & 0xffffff) == 0x0088ee) blue++;
            }
            require(blue > 450 && blue < 2450 && (raster.getRGB(60, 60) & 0xffffff) == 0xffffff
                    && (raster.getRGB(100, 96) & 0xffffff) == 0xff0000, "PDF 未正确裁剪椭圆、虚线边框或图片位置错误");
        }
        pictureShadow(imagePart);
    }

    private void pictureShadow(Map<String, byte[]> opaque) throws IOException {
        // 图片中间半幅不透明。横向放大 1.4 倍后向右偏移 12 磅，阴影应延伸到 x=75。
        var translucent = new BufferedImage(60, 20, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 20; y++) for (int x = 15; x < 45; x++) translucent.setRGB(x, y, 0xffff0000);
        var png = new ByteArrayOutputStream();
        ImageIO.write(translucent, "PNG", png);
        String shadow = PICTURE.replace("381000", "762000").replace("<a:srcRect l=\"50000\"/>", "")
                .replace("<a:graphic>", "<wp:effectExtent l=\"0\" t=\"0\" r=\"228600\" b=\"0\"/><a:graphic>")
                .replace("<a:xfrm flipH=\"1\"/>", """
                        <a:effectLst><a:outerShdw blurRad="38100" dist="152400" sx="140000" algn="ctr">
                        <a:srgbClr val="000000"><a:alpha val="50000"/></a:srgbClr>
                        </a:outerShdw></a:effectLst>""");
        var partial = Map.of("word/media/image.png", png.toByteArray());
        var shaded = DocxDocument.open(docs.input(shadow, "", IMAGE_REL, partial));
        String half = shadow.replace("r:embed=\"img\"/>", "r:embed=\"img\"><a:alphaModFix amt=\"50000\"/></a:blip>");
        for (var source : List.of(partial, opaque)) {
            var faded = DocxDocument.open(docs.input(half, "", IMAGE_REL, source));
            try (var file = docs.pdf(faded)) {
                var raster = new PDFRenderer(file).renderImage(0, 2);
                int grey = raster.getRGB(72 * 2, 18 * 2) & 255;
                require(Math.abs(grey - 191) < 10,
                        "图片和外阴影均为半透明时应透出约四分之三白底 " + grey);
            }
        }
        String backed = half.replace("<a:effectLst>", "<a:solidFill><a:srgbClr val=\"FFFFFF\"/></a:solidFill><a:effectLst>");
        try (var file = docs.pdf(DocxDocument.open(docs.input(backed, "", IMAGE_REL, partial)))) {
            var raster = new PDFRenderer(file).renderImage(0, 2);
            int grey = raster.getRGB(84 * 2, 18 * 2) & 255;
            require(Math.abs(grey - 127) < 10, "实色底板独立投影，不应再次套用图像透明度 " + grey);
        }
        String hiddenEffect = shadow.replace("<a:effectLst>", """
                <a:effectLst/><a:extLst><a:ext uri="{AF9E1455-77D5-4B84-BCA8-2A11F18DD198}">
                <a14:hiddenEffects xmlns:a14="http://schemas.microsoft.com/office/drawing/2010/main">
                """).replace("</a:effectLst>", "</a14:hiddenEffects></a:ext></a:extLst>");
        var plain = DocxDocument.open(docs.input(hiddenEffect, "", IMAGE_REL, partial));
        try (var file = docs.pdf(plain)) {
            var bitmap = new PDFRenderer(file).renderImage(0, 2);
            require((bitmap.getRGB(144, 36) & 0xffffff) == 0xffffff,
                    "隐藏效果里的旧阴影不能覆盖图片的空效果列表");
        }
        try (var file = docs.pdf(shaded)) {
            var pageImage = new PDFRenderer(file).renderImage(0, 2);
            int grey = pageImage.getRGB(72 * 2, 18 * 2) & 255;
            require(grey >= 118 && grey < 150 && (pageImage.getRGB(84 * 2, 18 * 2) & 255) == 255
                    && (pageImage.getRGB(34 * 2, 18 * 2) & 0xffffff) == 0xff0000,
                    "图片阴影未按透明度、缩放中心和偏移量生成，阴影 / 背景 / 原图 %d / %06x / %06x"
                            .formatted(grey, pageImage.getRGB(84 * 2, 18 * 2) & 0xffffff,
                                    pageImage.getRGB(34 * 2, 18 * 2) & 0xffffff));
        }
    }

    private void pictureChoices() throws IOException {
        String picture = PICTURE.substring(PICTURE.indexOf("<w:drawing>"), PICTURE.indexOf("</w:r>"));
        String chart = """
                <w:drawing><wp:inline><wp:extent cx="381000" cy="254000"/>
                  <a:graphic><a:graphicData><c:chart r:id="missing"/></a:graphicData></a:graphic>
                </wp:inline></w:drawing>""";
        String legacy = """
                <w:pict xmlns:v="urn:schemas-microsoft-com:vml"><v:shape style="width:30pt;height:20pt">
                  <v:imagedata r:id="img"/></v:shape></w:pict>""";
        String alternate = """
                <w:p><w:r><mc:AlternateContent xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"
                    xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:u="urn:unknown">
                  %s
                  <mc:Choice Requires="w">%s</mc:Choice><mc:Fallback>%s</mc:Fallback>
                </mc:AlternateContent><w:t>END</w:t></w:r></w:p>""";
        var parts = Map.of("word/media/image.png", colorBands().toByteArray());
        String unsupported = "<mc:Choice Requires=\"u\"><u:unsupported/></mc:Choice>";
        record Example(String before, String choice, String fallback, int images) {}
        String decoration = "<w:pict xmlns:v=\"urn:schemas-microsoft-com:vml\"><v:rect/></w:pict>";
        for (var example : List.of(new Example("", chart + chart, picture, 1),
                new Example("", chart + chart, picture + picture, 2), new Example("", chart, legacy, 1),
                new Example("", chart, decoration + legacy, 1), new Example("", picture + chart, legacy, 2),
                new Example(unsupported, picture, "<w:t>old</w:t>", 1))) {
            String body = alternate.formatted(example.before(), example.choice(), example.fallback());
            var doc = DocxDocument.open(docs.input(body, "", IMAGE_REL, parts));
            try (var file = docs.pdf(doc)) {
                var tokens = new org.apache.pdfbox.pdfparser.PDFStreamParser(file.getPage(0)).parse();
                long images = tokens.stream().filter(item -> item instanceof org.apache.pdfbox.contentstream.operator.Operator op
                        && op.getName().equals("Do")).count();
                require(images == example.images() && text(file, 1).equals("END"),
                        "选首个可读分支，每个备用图元只绘制一次，实际图数 " + images);
            }
        }

        String left = "<wp:docPr id=\"1\" name=\"A\" descr=\"PreviewA\"/>";
        String right = "<wp:docPr id=\"2\" name=\"B\" descr=\"PreviewB\"/>";
        String a = picture.replace("<a:graphic>", left + "<a:graphic>");
        String b = picture.replace("<a:graphic>", right + "<a:graphic>").replace("l=\"50000\"", "r=\"50000\"");
        String hidden = chart.replace("<a:graphic>", left.replace("/>", " hidden=\"1\"/>") + "<a:graphic>");
        String visible = chart.replace("<a:graphic>", right + "<a:graphic>");
        String hiddenPic = a.replace(left, left.replace("/>", " hidden=\"1\"/>"));
        String newA = a.replace("id=\"1\"", "id=\"11\"");
        String newB = b.replace("id=\"2\"", "id=\"22\"");
        String nested = """
                <w:pict xmlns:v="urn:schemas-microsoft-com:vml"><v:shape style="width:30pt;height:20pt">
                  <v:textbox><w:txbxContent><w:p><w:r>%s</w:r></w:p></w:txbxContent></v:textbox>
                </v:shape></w:pict>""".formatted(legacy);
        record Pair(String primary, String previews) {}
        for (var pair : List.of(new Pair(hidden + visible, a + b), new Pair(hidden + visible, b + a),
                new Pair(hidden + visible, b), new Pair(hidden + visible, hiddenPic + b),
                new Pair(hiddenPic + visible, newA + newB), new Pair(hidden + visible, newB + newA),
                new Pair(hidden + visible, newB), new Pair(hidden + visible, b + a.replace("id=\"1\"", "id=\"2\"")),
                new Pair(hiddenPic + visible, picture + b.replace(right, "")),
                new Pair(visible, nested + newB.replace("name=\"B\"", "name=\"another\"")))) {
            String body = alternate.formatted("", pair.primary(), pair.previews());
            var doc = DocxDocument.open(docs.input(body, "", IMAGE_REL, parts));
            try (var file = docs.pdf(doc)) {
                var pixels = new PDFRenderer(file).renderImage(0);
                int green = 0, red = 0;
                for (int y = 0; y < pixels.getHeight(); y++) for (int x = 0; x < pixels.getWidth(); x++) {
                    int rgb = pixels.getRGB(x, y) & 0xffffff;
                    if (rgb == 0x00ff00) green++;
                    if (rgb == 0xff0000) red++;
                }
                require(green > 0 && red == 0,
                        "同组图表不得取走隐藏兄弟或嵌套图形的预览图");
            }
        }
        var own = DocxDocument.open(docs.input(alternate.formatted("", hiddenPic + visible, newA),
                "", IMAGE_REL, parts));
        try (var file = docs.pdf(own)) {
            require(!file.getPage(0).getResources().getXObjectNames().iterator().hasNext(),
                    "仅剩隐藏主图的具名副本时不能借给其他图表");
        }
        String ink = chart.replace("<c:chart r:id=\"missing\"/>",
                "<w14:contentPart xmlns:w14=\"http://schemas.microsoft.com/office/word/2010/wordml\" r:id=\"ink\"/>");
        String vector = decoration.replace("<v:rect/>",
                "<v:rect style=\"width:30pt;height:20pt\" fillcolor=\"#ff0000\"/>");
        for (String fallback : List.of(vector + picture, picture + vector)) {
            var doc = DocxDocument.open(docs.input(alternate.formatted("", ink + chart, fallback),
                    "", IMAGE_REL, parts));
            try (var file = docs.pdf(doc)) {
                require(text(file, 1).equals("END") && file.getPage(0).getResources().getXObjectNames().iterator().hasNext(),
                        "墨迹和图表各有可用的预览时不能抢用同一张图片");
            }
        }
    }
}

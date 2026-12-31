package org.docplum.docx.checks.drawing;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.effects.DrawingStroke;

import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;


import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;

/** 形状、主题、阴影、三维效果与填充。 */
public record ShapeChecks(DocxFixtures docs) {
    public void run() throws IOException {
        shapes();
        shapeTheme();
        shadowDirection();
        shape3D();
        shapeBlur();
        patternedEffects();
        canvasBorderBlur();
        gradients();
    }

    private void patternedEffects() throws IOException {
        String tile = """
                <a:pattFill prst="smCheck"><a:fgClr><a:srgbClr val="FF0000"/></a:fgClr>
                  <a:bgClr><a:srgbClr val="0000FF"/></a:bgClr></a:pattFill>
                """;
        String shape = rectangle("<wp:wrapNone/>", 80, 48, 0);
        String solid = "<a:solidFill><a:srgbClr val=\"126599\"/></a:solidFill>";
        String bevel = """
                <a:scene3d><a:camera prst="orthographicFront"/><a:lightRig rig="threePt" dir="t"/></a:scene3d>
                <a:sp3d prstMaterial="matte"><a:bevelT w="88900" h="88900"/></a:sp3d>
                """;
        String blur = "<a:effectLst><a:blur rad=\"12700\"/></a:effectLst>";
        for (boolean stroke : new boolean[]{true, false}) {
            String brush = stroke ? solid + "<a:ln w=\"101600\">" + tile + "</a:ln>" : tile;
            for (String effect : List.of(blur, bevel)) {
                String body = "<w:p>" + shape.replace(solid, brush + effect) + "</w:p>";
                var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
                try (var file = docs.pdf(doc)) {
                    var image = new PDFRenderer(file).renderImage(0, 4);
                    int red = 0, blue = 0;
                    for (int x = 24; x < 56; x++) {
                        int rgb = image.getRGB(4 * x + 2, stroke ? 50 : 130) & 0xffffff;
                        if (rgb == 0xff0000) red++;
                        if (rgb == 0x0000ff) blue++;
                    }
                    require(red == 16 && blue == 16, "模糊和倒角应保留双色图案 " + stroke + " " + effect);
                }
            }
        }
        String gradient = """
                <a:ln w="101600"><a:gradFill><a:gsLst>
                  <a:gs pos="0"><a:srgbClr val="FF0000"/></a:gs>
                  <a:gs pos="100000"><a:srgbClr val="0000FF"/></a:gs>
                </a:gsLst><a:lin ang="0"/></a:gradFill></a:ln>
                """;
        var body = "<w:p>" + shape.replace(solid, solid + gradient + bevel) + "</w:p>";
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            int left = image.getRGB(112, 50), right = image.getRGB(304, 50);
            require((left >> 16 & 255) > (left & 255)
                            && (right >> 16 & 255) < (right & 255), "倒角不能将渐变描边压成首色");
        }
    }

    private void shapeBlur() throws IOException {
        String rect = "<w:p>" + rectangle("<wp:wrapNone/>", 80, 48, 0) + "</w:p>";
        String effect = "<a:effectLst><a:blur rad=\"127000\"/></a:effectLst>";
        String blurred = rect.replace("</wps:spPr>", effect + "</wps:spPr>");
        for (boolean grow : new boolean[]{true, false}) {
            String xml = grow ? blurred : blurred.replace("<a:blur ", "<a:blur grow=\"0\" ");
            var doc = DocxDocument.open(docs.input(xml, "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var img = new PDFRenderer(file).renderImage(0, 2);
                int outside = img.getRGB(20, 72) >> 16 & 255;
                int inside = img.getRGB(25, 72) >> 16 & 255;
                require((grow ? outside < 245 && outside > 130 : outside == 255)
                        && inside > 60 && inside < 180 && (img.getRGB(104, 72) & 0xffffff) == 0x126599,
                        "PDF 模糊的透明过渡、外扩或中心色错误");
            }
        }
    }

    private void canvasBorderBlur() throws IOException {
        String rect = rectangle("<wp:wrapNone/>", 80, 48, 0);
        String scene = """
                <wpc:wpc xmlns:wpc="http://schemas.microsoft.com/office/word/2010/wordprocessingCanvas">
                  <wpc:bg><a:solidFill><a:srgbClr val="00FF00"/></a:solidFill>
                    <a:effectLst><a:blur rad="127000" grow="0"/></a:effectLst>
                  </wpc:bg>
                  <wpc:whole><a:ln w="50800"><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill></a:ln></wpc:whole>
                </wpc:wpc>
                """;
        String xml = "<w:p>" + rect.substring(0, rect.indexOf("<wps:wsp>")) + scene
                + rect.substring(rect.indexOf("</a:graphicData>")) + "</w:p>";
        var doc = DocxDocument.open(docs.input(xml, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            int border = page.getRGB(24, 72) & 0xffffff;
            int fill = page.getRGB(104, 72) & 0xffffff;
            require(border == 0xff0000 && fill == 0x00ff00, "画布背景的模糊不应覆盖边框 " + Integer.toHexString(border));
        }
    }

    private void shadowDirection() throws IOException {
        String vml = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:rect style="position:absolute;margin-left:30pt;margin-top:20pt;width:80pt;height:60pt;\
                mso-position-horizontal-relative:page;mso-position-vertical-relative:page" stroked="f" fillcolor="#ffffff">
                    <v:fill type="gradient" color2="#000000"/>
                    <v:shadow %s color="#808080" offset="6pt,6pt" opacity="50%%"/>
                  </v:rect>
                </w:pict></w:r></w:p>
                """;
        for (String on : List.of("on=\"t\"", "on=\"false\"", "")) {
            var doc = DocxDocument.open(docs.modern(vml.formatted(on)));
            boolean visible = on.equals("on=\"t\"");
            try (var file = docs.pdf(doc)) {
                var image = new PDFRenderer(file).renderImage(0, 2);
                int shadow = image.getRGB(226, 110) & 255;
                int middle = image.getRGB(140, 100) & 255;
                require(Math.abs(shadow - (visible ? 191 : 255)) < 3 && image.getRGB(226, 42) == -1
                                && middle > 174 && middle < 205,
                        "VML 阴影开关、偏移、透明度或渐变亮度错误 " + on + " " + shadow + " " + middle);
            }
        }
        // 40 磅正方形，框为 x=40..80、y=30..70。阴影方向要区分形状坐标和页面坐标。
        record Probe(String transform, String fixed, int dir, int x, int y, int clearX, int clearY) {}
        for (var p : List.of(new Probe("flipH=\"1\"", "", 0, 36, 50, 84, 50),
                new Probe("flipV=\"1\"", "", 90, 60, 26, 60, 74),
                new Probe("rot=\"16200000\" flipV=\"1\"", "rotWithShape=\"1\"", 90, 36, 50, 84, 50),
                new Probe("rot=\"10800000\"", "rotWithShape=\"0\"", 90, 60, 74, 60, 26))) {
            String shape = rectangle("<wp:wrapNone/>", 40, 40, 18)
                    .replace("<wp:posOffset>0<", "<wp:posOffset>355600<")
                    .replace("<wps:spPr>", "<wps:spPr><a:xfrm " + p.transform() + "/>")
                    .replace("</wps:spPr>", """
                            <a:effectLst><a:outerShdw dist="76200" dir="%d" %s>
                              <a:srgbClr val="FF0000"/></a:outerShdw></a:effectLst></wps:spPr>
                            """.formatted(60000 * p.dir(), p.fixed()));
            try (var file = docs.pdf(DocxDocument.open(docs.input("<w:p>" + shape + "</w:p>", "", "", Map.of())))) {
                var image = new PDFRenderer(file).renderImage(0);
                require(image.getRGB(p.x(), p.y()) == 0xffff0000 && image.getRGB(p.clearX(), p.clearY()) == -1
                        && image.getRGB(60, 50) == 0xff126599, "投影方向或形状本体位置错误 " + p);
            }
        }
    }

    private void shape3D() throws IOException {
        String base = rectangle("<wp:wrapNone/>", 80, 48, 0);
        String shaded = base.replace("</wps:spPr>", """
                <a:effectLst><a:outerShdw dist="50800" dir="5400000">
                  <a:srgbClr val="DD0000"/></a:outerShdw></a:effectLst>
                <a:scene3d><a:camera prst="orthographicFront"/><a:lightRig rig="threePt" dir="t"/></a:scene3d>
                <a:sp3d prstMaterial="matte"><a:bevelT w="88900" h="88900"/></a:sp3d></wps:spPr>
                """);
        for (String rig : List.of("threePt", "contrasting")) {
            String xml = "<w:p>" + shaded.replace("threePt", rig) + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(xml, "", "", Map.of())))) {
                var image = new PDFRenderer(file).renderImage(0, 2);
                boolean rim = image.getRGB(104, 28) != image.getRGB(104, 72);
                require(rim == rig.equals("threePt") && (image.getRGB(104, 123) & 0xffffff) == 0xdd0000
                                && image.getRGB(104, 132) == -1,
                        "正视哑光倒角应保留原阴影和外轮廓，高反差光照保留平面效果 " + rig);
            }
        }
        String block = base.replace("</wps:spPr>", """
                <a:scene3d><a:camera prst="orthographicFront">
                  <a:rot lat="0" lon="3600000" rev="0"/></a:camera><a:lightRig rig="soft" dir="t"/></a:scene3d>
                <a:sp3d extrusionH="203200"><a:extrusionClr><a:srgbClr val="DC1010"/></a:extrusionClr></a:sp3d>
                </wps:spPr>
                """);
        for (boolean left : new boolean[]{false, true}) {
            var xml = left ? block.replace("3600000", "18000000") : block;
            var doc = DocxDocument.open(docs.input("<w:p>" + xml + "</w:p>", "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var img = new PDFRenderer(file).renderImage(0);
                int side = img.getRGB(left ? 24 : 80, 36);
                int front = img.getRGB(52, 36);
                require((side >> 16 & 255) > (side & 255) && (front & 255) > (front >> 16 & 255)
                        && (img.getRGB(left ? 80 : 24, 36) & 0xffffff) == 0xffffff,
                        "正面应绕原框中心收窄，独立指定颜色的侧面应随经度换边");
            }
        }
        String wire = block.replace("<a:sp3d ", "<a:sp3d prstMaterial=\"legacyWireframe\" ");
        try (var file = docs.pdf(DocxDocument.open(docs.input("<w:p>" + wire + "</w:p>", "", "", Map.of())))) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            int dark = 0;
            for (int x = 0; x < image.getWidth(); x++) if ((image.getRGB(x, 144) & 255) < 150) dark++;
            require(dark >= 4 && dark <= 8 && image.getRGB(208, 144) == -1, "三维线框须显示四条细棱并保留空心 " + dark);
        }
        String wave = block.replace("prst=\"rect\"", "prst=\"wave\"").replace("</a:sp3d>",
                "<a:bevelT w=\"50800\" h=\"50800\"/></a:sp3d>");
        var curved = DocxDocument.open(docs.input("<w:p>" + wave + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(curved)) {
            var img = new PDFRenderer(file).renderImage(0, 2);
            require((img.getRGB(104, 72) & 0xffffff) != 0xffffff && (img.getRGB(104, 26) & 0xffffff) != 0xffffff
                    && (img.getRGB(138, 26) & 0xffffff) == 0xffffff,
                    "波形倒角应保留波峰、波谷之间的留白");
        }
    }

    private void shapeTheme() throws IOException {
        String theme = """
                <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <a:themeElements><a:clrScheme name="Test"><a:accent1><a:srgbClr val="4F81BD"/></a:accent1></a:clrScheme>
                  <a:fmtScheme name="Test"><a:fillStyleLst>
                    <a:solidFill><a:schemeClr val="phClr"/></a:solidFill>
                    <a:gradFill><a:gsLst>
                      <a:gs pos="0"><a:schemeClr val="phClr"><a:tint val="50000"/><a:satMod val="300000"/></a:schemeClr></a:gs>
                      <a:gs pos="100000"><a:srgbClr val="FFFFFF"/></a:gs>
                    </a:gsLst><a:lin ang="16200000"/></a:gradFill>
                  </a:fillStyleLst>
                  <a:effectStyleLst><a:effectStyle><a:effectLst><a:outerShdw dist="38100" dir="5400000">
                    <a:srgbClr val="DD0000"/></a:outerShdw></a:effectLst></a:effectStyle></a:effectStyleLst>
                  <a:bgFillStyleLst><a:solidFill><a:srgbClr val="12ACED"/></a:solidFill></a:bgFillStyleLst>
                  </a:fmtScheme></a:themeElements>
                </a:theme>
                """;
        var parts = Map.of("word/theme.xml", theme.getBytes(UTF_8));
        String links = rel("t", "theme", "theme.xml");
        String solid = "<a:solidFill><a:srgbClr val=\"126599\"/></a:solidFill>";
        String rect = "<w:p>" + rectangle("<wp:wrapNone/>", 80, 48, 0)
                .replace("</wps:wsp>", """
                        <wps:style><a:fillRef idx="2"><a:schemeClr val="accent1"/></a:fillRef>
                        <a:effectRef idx="1"/></wps:style></wps:wsp>
                        """) + "</w:p>";
        var doc = DocxDocument.open(docs.input(rect.replace(solid, ""), "", links, parts));
        try (var file = docs.pdf(doc)) {
            var img = new PDFRenderer(file).renderImage(0, 2);
            require((img.getRGB(94, 32) >> 16 & 255) > 235 && (img.getRGB(94, 112) >> 16 & 255) < 185
                    && (img.getRGB(94, 123) & 0xffffff) == 0xdd0000, "PDF 主题渐变方向或阴影错误");
        }
        String checker = """
                <a:pattFill prst="smCheck"><a:fgClr><a:schemeClr val="phClr"/></a:fgClr>
                  <a:bgClr><a:srgbClr val="FFFF00"><a:alpha val="50000"/></a:srgbClr></a:bgClr></a:pattFill>
                """;
        var tileTheme = Map.of("word/theme.xml", theme.replace("</a:fillStyleLst>", checker + "</a:fillStyleLst>").getBytes(UTF_8));
        String tiled = rect.replace("idx=\"2\"", "idx=\"3\"").replace(solid, """
                <a:ln w="101600"><a:pattFill prst="dkVert"><a:fgClr><a:srgbClr val="00CC00"/></a:fgClr>
                  <a:bgClr><a:srgbClr val="FF00FF"/></a:bgClr></a:pattFill></a:ln><a:effectLst/>""");
        var box = DocxDocument.open(docs.input(tiled, "", links, tileTheme));
        try (var file = docs.pdf(box)) {
            var page = new PDFRenderer(file).renderImage(0, 4);
            int dark = 0, light = 0, pink = 0;
            for (int x = 24; x < 56; x++) {
                int fill = page.getRGB(4 * x + 2, 130) & 0xffffff;
                if (fill == 0x4f81bd) dark++;
                if (fill == 0xffff7f || fill == 0xffff80) light++;
                if ((page.getRGB(4 * x + 2, 50) & 0xffffff) == 0xff00ff) pink++;
            }
            require(dark == 16 && light == 16 && pink == 16,
                    "PDF 图案填充、半透明背景或双色描边错误 " + dark + "/" + light + "/" + pink);
        }
        String bands = """
                <a:ln w="76200" cmpd="dbl" algn="in"><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill></a:ln>
                """;
        var reflected = DocxDocument.open(docs.input("<w:p>" + rectangle("<wp:wrapNone/>", 80, 48, 0)
                .replace(solid, """
                        <a:solidFill><a:srgbClr val="126599"><a:alpha val="50000"/></a:srgbClr></a:solidFill>
                        <a:ln w="50800"><a:solidFill><a:srgbClr val="0044CC"/></a:solidFill></a:ln>
                        <a:effectLst><a:outerShdw dist="228600" dir="5400000" sy="-25000" algn="b">
                          <a:srgbClr val="FF0000"/></a:outerShdw></a:effectLst>
                        """) + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(reflected)) {
            var reflectedPage = new PDFRenderer(file).renderImage(0, 3);
            int mid = reflectedPage.getRGB(140, 258);
            require((mid >> 16 & 255) == 255 && Math.abs((mid & 255) - 128) <= 2
                    && (reflectedPage.getRGB(140, 216) & 0xffffff) == 0xffffff
                    && (reflectedPage.getRGB(276, 258) & 255) < 8,
                    "形状的投影应以含描边的下沿为轴，保留半透明填充与实线的差别");
        }
        var diamond = DocxDocument.open(docs.input("<w:p>" + rectangle("<wp:wrapNone/>", 80, 48, 0)
                .replace("prst=\"rect\"", "prst=\"diamond\"")
                .replace(solid, solid + bands.replace("76200", "127000").replace("dbl", "sng"))
                + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(diamond)) {
            var img = new PDFRenderer(file).renderImage(0, 4);
            require((img.getRGB(38, 144) & 0xffffff) == 0xff0000
                    && (img.getRGB(102, 144) & 0xffffff) == 0xff0000
                    && (img.getRGB(124, 144) & 0xffffff) == 0x126599, "菱形内描边应保留缩放中心线的斜接尖角");
        }
        var frame = DocxDocument.open(docs.input("<w:p>" + rectangle("<wp:wrapNone/>", 80, 48, 0)
                .replace("prst=\"rect\"", "prst=\"frame\"")
                .replace(solid, solid + bands.replace("76200", "127000").replace("dbl", "sng"))
                + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(frame)) {
            var img = new PDFRenderer(file).renderImage(0, 4);
            require((img.getRGB(40, 144) & 0xffffff) == 0xff0000
                    && (img.getRGB(80, 144) & 0xffffff) == 0xff0000
                    && (img.getRGB(108, 144) & 0xffffff) == 0xffffff, "宽画笔内描边应保留内环且中间镂空");
        }
        var elbow = new java.awt.geom.Path2D.Double();
        elbow.moveTo(4, 4);
        elbow.lineTo(40, 4);
        elbow.lineTo(40, 32);
        elbow.moveTo(60, 0);
        elbow.closePath();
        elbow.lineTo(60, 32);
        float[] intervals = {16, 12};
        var dashed = DrawingStroke.band(elbow, 4, "sng", true, intervals, "");
        require(dashed.contains(10, 6) && !dashed.contains(15, 6) && dashed.contains(19, 6)
                && intervals[0] == 16, "内置折线应以半笔宽计算节距且不改变调用方的虚线参数");
        var ink = DrawingStroke.band(elbow, 4, "sng", true, null, "");
        require(ink.contains(37, 7) && !ink.contains(41, 9) && ink.contains(57, 16) && ink.contains(63, 16),
                "折线内描边应沿路径右侧连接，闭合后的强调线应保留两侧");
        var doubled = DocxDocument.open(docs.input("<w:p>" + rectangle("<wp:wrapNone/>", 80, 48, 0)
                .replace(solid, solid + bands) + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(doubled)) {
            var stripe = new PDFRenderer(file).renderImage(0, 3);
            require((stripe.getRGB(140, 33) & 0xffffff) == 0xffffff
                    && (stripe.getRGB(140, 39) & 0xffffff) == 0xff0000
                    && (stripe.getRGB(140, 45) & 0xffffff) == 0x126599
                    && (stripe.getRGB(140, 51) & 0xffffff) == 0xff0000,
                    "内侧双线应留在形状内部，两条之间露出原填充");
        }
        String stroke = "<a:ln w=\"25400\"><a:solidFill><a:srgbClr val=\"000000\"/></a:solidFill></a:ln>";
        String halo = """
                <a:effectLst><a:glow rad="152400"><a:srgbClr val="F00033"><a:alpha val="80000"/>
                  </a:srgbClr></a:glow></a:effectLst>
                """;
        String ring = "<w:p>" + rectangle("<wp:wrapNone/>", 80, 48, 0).replace("prst=\"rect\"", "prst=\"ellipse\"")
                .replace(solid, "<a:noFill/>" + stroke + halo) + "</w:p>";
        for (int alpha : new int[]{0, 80000}) {
            var outline = DocxDocument.open(docs.input(ring.replace("80000", String.valueOf(alpha)), "", "", Map.of()));
            try (var file = docs.pdf(outline)) {
                var img = new PDFRenderer(file).renderImage(0, 2);
                int outside = img.getRGB(104, 128);
                require((img.getRGB(104, 72) & 0xffffff) == 0xffffff
                                && (alpha == 0 ? (outside & 0xffffff) == 0xffffff
                                : (outside >> 16 & 255) - (outside >> 8 & 255) > 80),
                        "空心椭圆的发光应沿轮廓延伸并保留透明中心，透明度值 " + alpha);
            }
        }
        for (String preset : List.of("ellipse", "rect")) {
            for (int blur : new int[]{0, 38100}) {
                String effect = """
                        <a:effectLst><a:outerShdw blurRad="%d" dist="76200" dir="5400000">
                          <a:srgbClr val="FF0000"/></a:outerShdw></a:effectLst>
                        """.formatted(blur);
                String hollow = "<w:p>" + rectangle("<wp:wrapNone/>", 80, 48, 0)
                        .replace("prst=\"rect\"", "prst=\"" + preset + "\"")
                        .replace(solid, "<a:noFill/>" + stroke + effect) + "</w:p>";
                var outline = DocxDocument.open(docs.input(hollow, "", "", Map.of()));
                try (var file = docs.pdf(outline)) {
                    var img = new PDFRenderer(file).renderImage(0, 2);
                    int contrast = 0;
                    for (int y = 128; y <= 134; y++) {
                        int rgb = img.getRGB(94, y);
                        contrast = Math.max(contrast, (rgb >> 16 & 255) - (rgb >> 8 & 255));
                    }
                    require((img.getRGB(94, 80) & 0xffffff) == 0xffffff && contrast > 40,
                            "空心" + preset + "应只在描边处投影，模糊量 " + blur);
                }
            }
        }
    }

    private void vmlLineBounds() throws IOException {
        String vml = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:line style="position:absolute;margin-left:20pt;margin-top:4pt;width:0.4pt;height:40pt;flip:y"
                          strokecolor="#126599"><v:stroke endarrow="block"/></v:line>
                  <v:line style="position:absolute;width:40pt;height:0pt" from="80pt,4pt" to="80pt,44pt"
                          strokecolor="#126599"><v:stroke endarrow="block"/></v:line>
                </w:pict></w:r></w:p>
                """;
        var doc = DocxDocument.open(docs.modern(vml));
        try (var file = docs.pdf(doc)) {
            var page = new PDFRenderer(file).renderImage(0, 4);
            require((page.getRGB(136, 84) & 0xffffff) == 0x126599
                            && (page.getRGB(136, 204) & 0xffffff) == 0xffffff
                            && (page.getRGB(374, 204) & 0xffffff) == 0x126599,
                    "无端点的 VML 线应按外框翻转，明示端点应优先于样式尺寸");
        }
    }

    private void shapes() throws IOException {
        vmlLineBounds();
        // 信纸使用页眉或页脚的前景图。仅提取正文不足以确认它没有被图盖住。
        String paperImage = rectangle("<wp:wrapNone/>", 180, 85, 0)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"")
                .replace("relativeFrom=\"column\"", "relativeFrom=\"page\"")
                .replace("wp:anchor dist", "wp:anchor behindDoc=\"0\" dist");
        for (String owner : List.of("header", "footer", "body")) {
            boolean inBody = owner.equals("body");
            String tag = owner.equals("header") ? "hdr" : "ftr";
            String part = """
                    <w:%s xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                         xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                    <w:p>%s</w:p></w:%s>""".formatted(tag, W, paperImage, tag);
            String body = "<w:p>" + (inBody ? paperImage : "") + "<w:r><w:t>Visible text</w:t></w:r></w:p>";
            var letter = DocxDocument.open(docs.input(body,
                    inBody ? "" : "<w:" + owner + "Reference w:type=\"default\" r:id=\"h\"/>",
                    inBody ? "" : rel("h", owner, owner + ".xml"),
                    inBody ? Map.of() : Map.of("word/" + owner + ".xml", part.getBytes(UTF_8)), PAGE, STYLES));
            try (var file = docs.pdf(letter)) {
                require(new PDFTextStripper().getText(file).contains("Visible text"), "信纸上的正文丢失");
                var view = new PDFRenderer(file).renderImage(0, 2);
                require((view.getRGB(320, 80) & 0xffffff) == 0x126599, "前景图丢失 " + owner);
                int dark = 0;
                for (int y = 20; y < 140; y++) for (int x = 20; x < 270; x++) {
                    if ((view.getRGB(x, y) & 255) < 80) dark++;
                }
                require(inBody ? dark == 0 : dark > 20, "前景遮挡范围错误 " + owner + " " + dark);
            }
        }

        // 正文后景在页脚前景上方，VML 的 -18 映射到的层号高于 DrawingML 的 1。
        String backRect = rectangle("<wp:wrapNone/>", 120, 30, 36)
                .replace("relativeFrom=\"column\"", "relativeFrom=\"page\"")
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"")
                .replace("wp:anchor dist", "wp:anchor behindDoc=\"1\" relativeHeight=\"1\" dist");
        String vmlRect = """
                <w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:rect style="position:absolute;margin-left:12pt;margin-top:38pt;width:42pt;height:18pt;z-index:-18;mso-position-horizontal-relative:page;mso-position-vertical-relative:page" fillcolor="#118855" stroked="f"/>
                </w:pict></w:r>
                """;
        String marginRect = backRect.replace("126599", "CC3311").replace("1524000", "2286000")
                .replace("relativeHeight=\"1\"", "relativeHeight=\"4294967295\"");
        for (int z = 0; z <= 1; z++) {
            String ftr = """
                    <w:ftr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                      xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                      <w:p>%s</w:p></w:ftr>""".formatted(W, marginRect.replace("behindDoc=\"1\"", "behindDoc=\"" + z + "\""));
            var doc = DocxDocument.open(docs.input("<w:p>" + vmlRect + backRect + "</w:p>",
                    "<w:footerReference w:type=\"default\" r:id=\"f\"/>", rel("f", "footer", "footer.xml"),
                    Map.of("word/footer.xml", ftr.getBytes(UTF_8)), PAGE, STYLES));
            try (var file = docs.pdf(doc)) {
                var page = new PDFRenderer(file).renderImage(0);
                require((page.getRGB(25, 48) & 0xffffff) == 0x118855 && (page.getRGB(95, 48) & 0xffffff) == 0x126599
                                && (page.getRGB(153, 48) & 0xffffff) == 0xcc3311,
                        "复选框不应被页脚图案或同层 DrawingML 遮住");
            }
        }

        // 同一正文以统一层号排列不同格式的浮图。正文后页出现重号时才分格式，页脚不参与。
        String panel = vmlRect.replace("z-index:-18", "z-index:251661312");
        String mark = backRect.replace("behindDoc=\"1\" relativeHeight=\"1\"", "relativeHeight=\"251674624\"");
        String footerMark = "<w:ftr xmlns:w=\"" + W + "\"><w:p>"
                + panel.replace("251661312", "251674624") + "</w:p></w:ftr>";
        for (boolean repeated : new boolean[]{false, true}) {
            String nextPage = repeated ? "<w:p><w:pPr><w:pageBreakBefore/></w:pPr>"
                    + panel.replace("251661312", "251674624") + "</w:p>" : "";
            var doc = DocxDocument.open(docs.input("<w:p>" + mark + panel + "</w:p>" + nextPage,
                    "<w:footerReference w:type=\"default\" r:id=\"f\"/>", rel("f", "footer", "footer.xml"),
                    Map.of("word/footer.xml", footerMark.getBytes(UTF_8)), PAGE, STYLES));
            try (var file = docs.pdf(doc)) {
                var page = new PDFRenderer(file).renderImage(0);
                require(file.getNumberOfPages() == (repeated ? 2 : 1)
                                && (page.getRGB(25, 48) & 0xffffff) == (repeated ? 0x118855 : 0x126599),
                        "不同格式的浮图应按本部分有无重号决定遮挡顺序，正文重号 " + repeated);
            }
        }

        for (int mode : List.of(14, 15)) {
            String settings = """
                    <w:settings xmlns:w="%s"><w:compat><w:compatSetting w:name="compatibilityMode"
                      w:val="%d" w:uri="http://schemas.microsoft.com/office/word"/></w:compat></w:settings>
                    """.formatted(W, mode);
            for (boolean wrapped : new boolean[]{false, true}) {
                String blue = backRect.replace("relativeHeight=\"1\"", "relativeHeight=\"251674624\"");
                if (wrapped) blue = blue.replace("<wp:wrapNone/>", SQUARE_WRAP);
                var doc = DocxDocument.open(docs.input("<w:p>" + panel + blue + "</w:p>", "",
                        rel("config", "settings", "settings.xml"), Map.of("word/settings.xml", settings.getBytes(UTF_8))));
                try (var file = docs.pdf(doc)) {
                    var page = new PDFRenderer(file).renderImage(0);
                    require((page.getRGB(25, 48) & 0xffffff) == (mode == 15 && wrapped ? 0x126599 : 0x118855),
                            "环绕浮图与 behindDoc 组合时的前后景错误 " + mode + " " + wrapped);
                }
            }
        }

        String cover = rectangle("<wp:wrapNone/>", 240, 120, 0)
                .replace("wp:anchor dist", "wp:anchor behindDoc=\"1\" dist")
                .replace("relativeFrom=\"column\"", "relativeFrom=\"page\"")
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
        // 页脚先于正文中的整页底图绘制。透明时应仍可读，原始域和文字均保留在文件里。
        for (boolean opaque : new boolean[]{true, false}) {
            String image = opaque ? cover : cover.replace("<a:solidFill><a:srgbClr val=\"126599\"/></a:solidFill>", "<a:noFill/>");
            String footer = "<w:ftr xmlns:w=\"" + W + "\"><w:p><w:r><w:t>Footer</w:t></w:r>"
                    + "<w:fldSimple w:instr=\" PAGE \"><w:r><w:t>11</w:t></w:r></w:fldSimple></w:p></w:ftr>";
            var layered = DocxDocument.open(docs.input("<w:p>" + image + "</w:p>" + para("Heading"),
                    "<w:footerReference w:type=\"first\" r:id=\"f\"/><w:titlePg/>", rel("f", "footer", "footer.xml"),
                    Map.of("word/footer.xml", footer.getBytes(UTF_8)), PAGE, STYLES));
            try (var file = docs.pdf(layered)) {
                require(new PDFTextStripper().getText(file).contains("Footer"), "底图不能直接移除页脚");
                var page = new PDFRenderer(file).renderImage(0, 2);
                int dark = 0;
                for (int y = 198; y < 238; y++) for (int x = 20; x < 105; x++) {
                    if ((page.getRGB(x, y) & 255) < 100) dark++;
                }
                require(opaque ? dark == 0 : dark > 8, "页脚的可见性应由底图透明度决定");
            }
        }
        String rect = rectangle("<wp:wrapNone/>", 80, 48, 0);
        String star = rect.replace("prst=\"rect\"", "prst=\"star5\"")
                .replace("<a:srgbClr val=\"126599\"/>",
                        "<a:srgbClr val=\"FFFFFF\"><a:shade val=\"50000\"/></a:srgbClr>");
        var drawing = DocxDocument.open(docs.input("<w:p>" + star + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(drawing)) {
            var p = new PDFRenderer(file).renderImage(0);
            require((p.getRGB(52, 16) & 0xffffff) == 0xbcbcbc
                    && (p.getRGB(52, 55) & 0xffffff) == 0xffffff
                    && (p.getRGB(18, 15) & 0xffffff) == 0xffffff, "五角星被画成矩形或颜色错误");
        }
        String translucent = rect.replace("<a:srgbClr val=\"126599\"/>",
                "<a:srgbClr val=\"FF0000\"><a:alpha val=\"50000\"/></a:srgbClr>")
                .replace("</wps:spPr>", """
                        <a:ln w="101600"><a:solidFill><a:srgbClr val="0000FF">
                        <a:alpha val="50000"/></a:srgbClr></a:solidFill></a:ln></wps:spPr>
                        """);
        try (var file = docs.pdf(DocxDocument.open(docs.input("<w:p>" + translucent + "</w:p>", "", "", Map.of())))) {
            var p = new PDFRenderer(file).renderImage(0, 2);
            int outer = p.getRGB(20, 50) & 255, inner = p.getRGB(28, 50) & 255;
            require(outer > 245 && inner > 180 && inner < 205, "半透明描边应与框内底色叠加 " + outer + " " + inner);
        }
        String bracket = rect.replace("prst=\"rect\"", "prst=\"bracketPair\"")
                .replace("<a:solidFill><a:srgbClr val=\"126599\"/></a:solidFill>", """
                        <a:noFill/><a:ln w="25400"><a:solidFill><a:prstClr val="teal">
                          <a:alpha val="60000"/>
                        </a:prstClr></a:solidFill><a:custDash><a:ds d="200000" sp="100%"/></a:custDash></a:ln>
                        """);
        var brackets = DocxDocument.open(docs.input("<w:p>" + bracket + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(brackets)) {
            var p = new PDFRenderer(file).renderImage(0, 3);
            int left = 0, right = 0;
            for (int y = 60; y < 156; y++) {
                if ((p.getRGB(36, y) & 0xff0000) < 0xb00000) left++;
                if ((p.getRGB(276, y) & 0xff0000) < 0xb00000) right++;
            }
            require(left > 32 && left < 90 && right > 32 && right < 90 && (p.getRGB(154, 36) & 255) == 255,
                    "组合括号应有两条虚线，中间不得连接成矩形 " + left + " " + right);
        }
        for (String kind : List.of("wedgeRectCallout", "wedgeRoundRectCallout")) {
            String callout = rect.replace("<a:prstGeom prst=\"rect\"/>", """
                    <a:prstGeom prst="%s"><a:avLst><a:gd name="adj1" fmla="val -33778"/>
                    <a:gd name="adj2" fmla="val -21333"/></a:avLst></a:prstGeom>
                    """.formatted(kind));
            var inside = DocxDocument.open(docs.input("<w:p>" + callout + "</w:p>", "", "", Map.of()));
            var outside = DocxDocument.open(docs.input("<w:p>" + callout.replace("-33778", "-60000") + "</w:p>", "", "", Map.of()));
            try (var a = docs.pdf(inside); var b = docs.pdf(outside)) {
                var fill = new PDFRenderer(a).renderImage(0, 2);
                var tip = new PDFRenderer(b).renderImage(0, 2);
                require((fill.getRGB(32, 51) & 0xffffff) == 0x126599 && (fill.getRGB(16, 51) & 0xffffff) == 0xffffff
                        && (tip.getRGB(16, 51) & 0xffffff) == 0x126599, "框内尖端不得切入正文，框外尖端应保留 " + kind);
            }
        }
        String custom = rect.replace("<a:prstGeom prst=\"rect\"/>", """
                <a:custGeom><a:pathLst><a:path w="100" h="50">
                  <a:moveTo><a:pt x="0" y="0"/></a:moveTo><a:lnTo><a:pt x="100" y="0"/></a:lnTo>
                  <a:lnTo><a:pt x="0" y="50"/></a:lnTo><a:close/>
                </a:path></a:pathLst></a:custGeom>
                """);
        var triangle = DocxDocument.open(docs.input("<w:p>" + custom + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(triangle)) {
            var image = new PDFRenderer(file).renderImage(0);
            require((image.getRGB(20, 19) & 0xffffff) == 0x126599
                    && (image.getRGB(82, 55) & 0xffffff) == 0xffffff, "自定义轮廓未按独立坐标系缩放");
        }
        String curve = custom.replace("<a:lnTo><a:pt x=\"0\" y=\"50\"/></a:lnTo>", """
                <a:quadBezTo><a:pt x="100" y="50"/><a:pt x="0" y="50"/></a:quadBezTo>
                """);
        var curved = DocxDocument.open(docs.input("<w:p>" + curve + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(curved)) {
            var image = new PDFRenderer(file).renderImage(0, 2);
            // t = 0.5 时，曲线通过框内 (60,36)，即纸面 (72,48)。
            require((image.getRGB(138, 96) & 0xffffff) == 0x126599
                    && (image.getRGB(150, 96) & 0xffffff) == 0xffffff, "PDF 二次曲线的中点或方向错误");
        }
        String paths = rect.replace("<a:prstGeom prst=\"rect\"/>", """
                <a:custGeom><a:pathLst>
                  <a:path w="10" h="10" stroke="0">
                    <a:moveTo><a:pt x="0" y="0"/></a:moveTo><a:lnTo><a:pt x="10" y="0"/></a:lnTo>
                    <a:lnTo><a:pt x="10" y="2"/></a:lnTo><a:lnTo><a:pt x="0" y="2"/></a:lnTo><a:close/>
                  </a:path>
                  <a:path><a:moveTo><a:pt x="0" y="0"/></a:moveTo><a:close/></a:path>
                  <a:path w="20" h="20" fill="none">
                    <a:moveTo><a:pt x="5" y="10"/></a:moveTo><a:lnTo><a:pt x="15" y="10"/></a:lnTo>
                    <a:lnTo><a:pt x="15" y="20"/></a:lnTo>
                  </a:path>
                </a:pathLst></a:custGeom>
                <a:ln w="25400"><a:solidFill><a:srgbClr val="224488"/></a:solidFill></a:ln>
                """);
        var layers = DocxDocument.open(docs.input("<w:p>" + paths + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(layers)) {
            var image = new PDFRenderer(file).renderImage(0);
            require((image.getRGB(52, 12) & 0xffffff) == 0x126599
                    && (image.getRGB(52, 30) & 0xffffff) == 0xffffff
                    && (image.getRGB(52, 36) & 0xffffff) == 0x224488
                    && (image.getRGB(67, 44) & 0xffffff) == 0xffffff, "多路径的独立缩放、间隙或着色不正确");
        }
        String signature = rect.replace("<a:prstGeom prst=\"rect\"/>", """
                <a:custGeom><a:pathLst><a:path w="100" fill="none">
                  <a:moveTo><a:pt x="0" y="0"/></a:moveTo><a:lnTo><a:pt x="100" y="0"/></a:lnTo>
                </a:path></a:pathLst></a:custGeom>
                <a:ln w="25400"><a:solidFill><a:srgbClr val="224488"/></a:solidFill></a:ln>
                """);
        var signed = DocxDocument.open(docs.input("<w:p>" + signature + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(signed)) {
            var image = new PDFRenderer(file).renderImage(0, 2);
            require((image.getRGB(100, 24) & 0xffffff) == 0x224488
                    && (image.getRGB(100, 48) & 0xffffff) == 0xffffff, "签字线缺失或错误填充");
        }
        String line = rect.replace("<a:prstGeom prst=\"rect\"/>", """
                <a:xfrm flipV="1"/><a:prstGeom prst="straightConnector1"/>
                """).replace("</wps:spPr>", """
                <a:ln w="25400"><a:solidFill><a:srgbClr val="126599"/></a:solidFill>
                  <a:tailEnd type="triangle" len="lg" w="lg"/></a:ln></wps:spPr>
                """);
        var connector = DocxDocument.open(docs.input("<w:p>" + line + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(connector)) {
            var image = new PDFRenderer(file).renderImage(0, 3);
            require((image.getRGB(246, 43) & 0xffffff) == 0x126599
                    && (image.getRGB(246, 166) & 0xffffff) == 0xffffff, "连接线的末端箭头或翻转位置错误");
        }
        String vml = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:line style="position:absolute;flip:y" from="20pt,4pt" to="20pt,44pt" strokecolor="#126599">
                    <v:stroke startarrow="block" startarrowwidth="wide" endarrow="none" dashstyle="dash"/>
                  </v:line>
                </w:pict></w:r></w:p>
                """;
        var legacy = DocxDocument.open(docs.modern(vml));
        try (var file = docs.pdf(legacy)) {
            var image = new PDFRenderer(file).renderImage(0, 4);
            require((image.getRGB(139, 206) & 0xffffff) == 0x126599
                    && (image.getRGB(139, 82) & 0xffffff) == 0xffffff, "VML 起点箭头未随线段垂直翻转");
        }
        String seal = """
                <w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:oval style="position:absolute;margin-left:20pt;margin-top:6pt;width:48pt;height:48pt"
                          strokecolor="#126599" strokeweight="2pt">
                    <v:stroke dashstyle="%s" endcap="%s"/>
                  </v:oval>
                </w:pict></w:r></w:p>
                """;
        for (String pattern : List.of("1  1", "3 1 1 1", "1 1 2")) {
            boolean round = pattern.equals("1  1");
            var oval = DocxDocument.open(docs.modern(seal.formatted(pattern, round ? "round" : "flat")));
            try (var file = docs.pdf(oval)) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                int ink = 0;
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) if ((image.getRGB(x, y) >> 16 & 255) < 135) ink++;
                }
                double fraction = ink / (Math.PI * 48 * 2 * 16);
                double expected = round ? Math.PI / 8 : pattern.equals("3 1 1 1") ? 2d / 3 : 1;
                require(Math.abs(fraction - expected) < .07, "VML 圆点、交替线段或非法虚线退回实线 " + pattern + " " + fraction);
            }
        }
        String ellipse = rect.replace("prst=\"rect\"", "prst=\"ellipse\"").replace("</wps:wsp>", """
                <wps:txbx><w:txbxContent>%s</w:txbxContent></wps:txbx><wps:bodyPr/></wps:wsp>
                """.formatted(para("Q")));
        try (var file = docs.pdf(DocxDocument.open(docs.input("<w:p>" + ellipse + "</w:p>", "", "", Map.of())))) {
            require(Math.abs(positions(file).get("Q") - 30.92f) < .1, "椭圆文字区缺少几何内边距");
        }
        String aligned = rect.replace("</wps:wsp>", """
                <wps:txbx><w:txbxContent><w:p><w:pPr><w:spacing w:after="120"/></w:pPr>
                  <w:r><w:t>A</w:t></w:r></w:p></w:txbxContent></wps:txbx>
                <wps:bodyPr anchor="ctr"><a:noAutofit/></wps:bodyPr></wps:wsp>
                """);
        String noGap = aligned.replace("w:after=\"120\"", "w:after=\"0\"").replace(">A<", ">B<");
        try (var file = docs.pdf(DocxDocument.open(docs.modern("<w:p>" + aligned + noGap + "</w:p>")))) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 3) < .05, "居中文本框未计入末段的段后距");
        }
        String shallow = rectangle("<wp:wrapNone/>", 80, 16, 0).replace("</wps:wsp>", """
                <wps:txbx><w:txbxContent>
                  <w:p><w:hyperlink r:id="url"><w:r><w:t>g</w:t></w:r></w:hyperlink></w:p>
                  <w:p><w:hyperlink r:id="url"><w:r><w:t>K</w:t></w:r></w:hyperlink></w:p>
                </w:txbxContent></wps:txbx><wps:bodyPr><a:noAutofit/></wps:bodyPr></wps:wsp>
                """);
        var clipped = DocxDocument.open(docs.input("<w:p>" + shallow + "</w:p>", "",
                rel("url", "hyperlink", "https://example.org").replace("/>", " TargetMode=\"External\"/>"), Map.of()));
        try (var file = docs.pdf(clipped)) {
            var links = file.getPage(0).getAnnotations();
            require(links.size() == 1 && Math.abs(Lists.first(links).getRectangle().getLowerLeftY() - 95) < .01,
                    "文本框末行可见区域应向下扩至整磅边界，框外链接不应可点");
        }
        String box = rect.replace("<wps:spPr>", "<wps:spPr><a:xfrm rot=\"5400000\"/>")
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"")
                .replace("<wp:posOffset>0</wp:posOffset></wp:positionV>",
                        "<wp:posOffset>381000</wp:posOffset></wp:positionV>")
                .replace("</wps:wsp>", """
                        <wps:txbx><w:txbxContent>
                          <w:p><w:hyperlink r:id="url"><w:r><w:t>Q</w:t></w:r></w:hyperlink></w:p>
                          %s%s%s%s
                        </w:txbxContent></wps:txbx><wps:bodyPr><a:noAutofit/></wps:bodyPr></wps:wsp>
                        """.formatted(para("R"), para("S"), para("T"), para("U")));
        String label = para("A").replace("<w:p>", "<w:p><w:pPr><w:jc w:val=\"right\"/></w:pPr>");
        var rotated = DocxDocument.open(docs.input(label + "<w:p>" + box + "</w:p>", "",
                rel("url", "hyperlink", "https://example.org").replace("/>", " TargetMode=\"External\"/>"), Map.of()));
        try (var file = docs.pdf(rotated)) {
            var p = new PDFRenderer(file).renderImage(0);
            var link = Lists.first(file.getPage(0).getAnnotations()).getRectangle();
            require((p.getRGB(51, 80) & 0xffffff) == 0x126599 && link.getLowerLeftX() > 55
                    && link.getUpperRightY() > 96 && link.getUpperRightY() < 101, "旋转后链接偏离字形");
            for (int x = 16; x < 28; x++) for (int y = 18; y < 36; y++) {
                require((p.getRGB(x, y) & 0xffffff) == 0xffffff, "框外文字穿过了裁剪区");
            }
        }
    }

    private void gradients() throws IOException {
        // 与 Word 单独导出的 216×54 pt 矩形比对。PDF 轴先按绘制前的局部坐标检查。
        record Axis(String transform, String fixed, String line, float dx, float dy) {}
        for (var axis : List.of(
                new Axis("", "", "ang='2700000'", 135, -135),
                new Axis("", "", "ang='2700000' scaled='0'", 135, -135),
                new Axis("", "", "ang='2700000' scaled='1'", 25.412f, -101.647f),
                new Axis("flipH='1'", "", "ang='18900000' scaled='1'", -25.412f, 101.647f),
                new Axis("rot='2220000'", "rotWithShape='0'", "ang='1800000' scaled='1'", 266.655f, 12.296f))) {
            String linear = rectangle("<wp:wrapNone/>", 216, 54, 0)
                    .replace("<wps:spPr>", "<wps:spPr><a:xfrm " + axis.transform() + "/>")
                    .replace("<a:solidFill><a:srgbClr val=\"126599\"/></a:solidFill>", """
                            <a:gradFill %s><a:gsLst>
                              <a:gs pos="0"><a:srgbClr val="202020"/></a:gs>
                              <a:gs pos="100000"><a:srgbClr val="E0E0E0"/></a:gs>
                            </a:gsLst><a:lin %s/></a:gradFill>""".formatted(axis.fixed(), axis.line()));
            try (var file = docs.pdf(DocxDocument.open(docs.input("<w:p>" + linear + "</w:p>", "", "", Map.of())))) {
                var res = file.getPage(0).getResources();
                var shade = res.getShading(res.getShadingNames().iterator().next());
                var c = ((org.apache.pdfbox.pdmodel.graphics.shading.PDShadingType2) shade).getCoords().toFloatArray();
                require(Math.abs(c[2] - c[0] - axis.dx()) < .02f && Math.abs(c[3] - c[1] - axis.dy()) < .02f,
                        "线性渐变方向或长度偏差 " + axis + " " + Arrays.toString(c));
            }
        }
        String body = "<w:p>" + rectangle("<wp:wrapNone/>", 110, 64, 0).replace(
                "<a:solidFill><a:srgbClr val=\"126599\"/></a:solidFill>", """
                <a:gradFill><a:gsLst>
                  <a:gs pos="0"><a:srgbClr val="8064A2"><a:lumMod val="0"/><a:lumOff val="100000"/></a:srgbClr></a:gs>
                  <a:gs pos="100000"><a:srgbClr val="8064A2"/></a:gs>
                </a:gsLst><a:path path="circle"><a:fillToRect l="50000" r="50000" t="50000" b="50000"/></a:path>
                </a:gradFill>""") + "</w:p>";
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0);
            require((image.getRGB(67, 44) >>> 8 & 255) > 245 && (image.getRGB(16, 16) >>> 8 & 255) < 130,
                    "PDF 径向渐变方向错误");
        }
        for (String mode : List.of("rect", "shape")) {
            boolean corner = mode.equals("shape");
            String xml = body.replace("path=\"circle\"", "path=\"" + mode + "\"");
            if (corner) xml = xml.replace("l=\"50000\" r=\"50000\" t=\"50000\" b=\"50000\"",
                    "l=\"0\" r=\"100000\" t=\"0\" b=\"100000\"");
            var shaded = DocxDocument.open(docs.input(xml, "", "", Map.of()));
            try (var file = docs.pdf(shaded)) {
                var image = new PDFRenderer(file).renderImageWithDPI(0, 144);
                int middle = image.getRGB(134, 88) >>> 8 & 255;
                int left = image.getRGB(32, 32) >>> 8 & 255;
                int right = image.getRGB(238, 88) >>> 8 & 255;
                require(right < 121 && (corner ? left > 230 && middle > 160 && middle < 196
                        : left < 140 && middle > 245), "矩形路径渐变的焦点或边缘不符 " + mode + " "
                        + left + "/" + middle + "/" + right);
            }
        }
        String transparent = body.replace("path=\"circle\"", "path=\"rect\"")
                .replace("<a:lumMod val=\"0\"/><a:lumOff val=\"100000\"/>", "<a:alpha val=\"0\"/>")
                .replace("l=\"50000\" r=\"50000\" t=\"50000\" b=\"50000\"",
                        "l=\"25%\" r=\"25%\" t=\"25%\" b=\"25%\"");
        try (var file = docs.pdf(DocxDocument.open(docs.input(transparent, "", "", Map.of())))) {
            var image = new PDFRenderer(file).renderImageWithDPI(0, 144);
            int center = image.getRGB(107, 78) >>> 8 & 255;
            int midway = image.getRGB(52, 78) >>> 8 & 255;
            int edge = image.getRGB(28, 78) >>> 8 & 255;
            require(center > 245 && midway > 153 && midway < 200 && edge < 132,
                    "透明焦点矩形及渐变遮罩 " + center + "/" + midway + "/" + edge);
        }
    }
}

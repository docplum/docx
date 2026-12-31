package org.docplum.docx.checks.drawing;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.drawing.image.PictureRegion;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.R;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;

/** SmartArt 图解数据与节点角色。 */
public record DiagramChecks(DocxFixtures docs) {
    public void run() throws IOException {
        smartArt();
    }

    private void smartArt() throws IOException {
        String node = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                <w:r><w:drawing><wp:inline><wp:extent cx="1524000" cy="381000"/>
                  <wp:effectExtent l="19050" t="19050" r="0" b="0"/>
                  <a:graphic><a:graphicData>
                    <dgm:relIds xmlns:dgm="http://schemas.openxmlformats.org/drawingml/2006/diagram" r:dm="m" r:cs="c"/>
                  </a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>
                """;
        String data = """
                <dataModel xmlns="http://schemas.openxmlformats.org/drawingml/2006/diagram">
                  <ptLst><pt modelId="A" type="pres"><prSet presStyleLbl="node1" presStyleIdx="1" presStyleCnt="3"/></pt></ptLst>
                  <extLst><ext><dataModelExt relId="d"/></ext></extLst></dataModel>
                """;
        String colors = """
                <colorsDef xmlns="http://schemas.openxmlformats.org/drawingml/2006/diagram"
                  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <styleLbl name="node1"><txFillClrLst meth="span">
                    <a:srgbClr val="FF0000"/><a:srgbClr val="0000FF"/>
                  </txFillClrLst></styleLbl></colorsDef>
                """;
        String drawing = """
                <drawing xmlns="http://schemas.microsoft.com/office/drawing/2008/diagram"
                  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><spTree>
                  <sp modelId="A"><spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1524000" cy="381000"/></a:xfrm></spPr>
                  <style><a:fontRef idx="minor"><a:srgbClr val="FFFFFF"/></a:fontRef></style>
                  <txBody><a:bodyPr lIns="0"/><a:p><a:r><a:t>X</a:t></a:r>
                    <a:r><a:rPr><a:solidFill><a:srgbClr val="8E22EE"/></a:solidFill></a:rPr><a:t>Y</a:t></a:r>
                  </a:p></txBody></sp></spTree></drawing>
                """;
        String links = rel("m", "diagramData", "data.xml") + rel("c", "diagramColors", "colors.xml")
                + rel("d", "diagramDrawing", "drawing.xml");
        var parts = Map.of("word/data.xml", data.getBytes(UTF_8), "word/colors.xml", colors.getBytes(UTF_8),
                "word/drawing.xml", drawing.getBytes(UTF_8));
        String choice = node.replace("<w:drawing>", """
                <mc:AlternateContent xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"
                   xmlns:dgm="http://schemas.openxmlformats.org/drawingml/2006/diagram">
                  <mc:Choice Requires="dgm"><w:drawing>""").replace("</w:drawing>", """
                </w:drawing></mc:Choice><mc:Fallback><w:t>ALT</w:t></mc:Fallback></mc:AlternateContent>""");
        for (String mode : List.of("empty", "text", "missing", "broken", "blank")) {
            var payload = new HashMap<>(parts);
            String xml = switch (mode) {
                case "empty" -> choice.replace("<w:t>ALT</w:t>", "");
                case "missing" -> choice.replace("r:dm=\"m\"", "r:dm=\"absent\"");
                default -> choice;
            };
            if (mode.equals("broken")) payload.put("word/data.xml", "<bad".getBytes(UTF_8));
            if (mode.equals("blank")) payload.put("word/drawing.xml",
                    "<drawing xmlns=\"urn:test\"><spTree/></drawing>".getBytes(UTF_8));
            var art = DocxDocument.open(docs.input(xml, "", links, payload));
            boolean nativeArt = mode.equals("empty") || mode.equals("text");
            try (var pdf = docs.pdf(art)) {
                require(text(pdf, 1).equals(nativeArt ? "XY" : "ALT"),
                        "SmartArt 与兼容分支须按可用性择一呈现 " + mode + " " + text(pdf, 1));
            }
        }
        var doc = DocxDocument.open(docs.input(node, "", links, parts));
        try (var file = docs.pdf(doc)) {
            require(Math.abs(positions(file).get("X") - 13.5) < .05, "内嵌组合图的效果边距未计入文字位置");
            var raster = new PDFRenderer(file).renderImage(0, 3);
            int green = 0;
            for (int y = 36; y < 144; y++) {
                for (int x = 36; x < 120; x++) if ((raster.getRGB(x, y) & 0xffffff) == 0x00ff00) green++;
            }
            require(green > 3, "SmartArt 标签不能被旧布局中的白色字体遮掉");
        }
        // 文字矩形沿用旋转前的长宽。图形 270° 加竖文 90° 后，两行应在窄框中正向上下排列。
        String rect = "<a:off x=\"381000\" y=\"279400\"/><a:ext cx=\"762000\" cy=\"203200\"/>";
        String labelBox = drawing.substring(0, drawing.indexOf("<spPr>")) + """
                <spPr><a:xfrm rot="16200000">%s</a:xfrm></spPr>
                <txBody><a:bodyPr vert="vert" lIns="0" rIns="0" tIns="0" bIns="0" anchor="ctr"/>
                  <a:p><a:pPr algn="ctr"/><a:r><a:t>X</a:t></a:r></a:p>
                  <a:p><a:pPr algn="ctr"/><a:r><a:t>Y</a:t></a:r></a:p>
                </txBody><txXfrm>%s</txXfrm></sp></spTree></drawing>
                """.formatted(rect, rect);
        for (boolean crowded : List.of(false, true)) {
            var test = new HashMap<>(parts);
            var box = crowded ? labelBox.replace("</txBody>", "<a:p><a:r><a:t>Z</a:t></a:r></a:p>".repeat(6)
                    + "</txBody>") : labelBox;
            test.put("word/drawing.xml", box.getBytes(UTF_8));
            var sample = DocxDocument.open(docs.input(node.replace("381000", "762000"), "", links, test));
            var target = new ByteArrayOutputStream();
            var result = sample.withLayoutFonts(docs.fonts()).writePdf(target);
            if (!crowded) try (var file = Loader.loadPDF(target.toByteArray())) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("X") - 70) < 3 && Math.abs(x.get("Y") - 70) < 3 && y.get("Y") > y.get("X") + 8,
                        "SmartArt 竖题旋转后偏离文字矩形 " + x + " " + y);
            }
            require(result.warnings().stream().anyMatch(v -> v.contains("文本框内容超过")) == crowded,
                    "SmartArt 竖题按换轴前的高度判断溢出 " + result.warnings());
        }
        // Strict 的百分号记法和千分之一百分比整数必须产生相同的行距、段距和项目符号。
        String labels = """
                <a:pPr><a:lnSpc><a:spcPct val="90%"/></a:lnSpc>
                  <a:spcAft><a:spcPct val="35%"/></a:spcAft><a:buSzPct val="62.5%"/>
                  <a:buChar char="Q"/><a:defRPr sz="800"/></a:pPr>
                """;
        String percent = drawing.replace("<a:p><a:r>", "<a:p>" + labels + "<a:r>")
                .replace("</a:p>", "</a:p><a:p><a:r><a:rPr sz=\"800\"/><a:t>Z</a:t></a:r></a:p>");
        Map<String, Float> reference = null;
        for (String xml : List.of(percent.replace("90%", "90000").replace("35%", "35000")
                .replace("62.5%", "62500"), percent)) {
            var payload = new HashMap<>(parts);
            payload.put("word/drawing.xml", xml.getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(node, "", links, payload)))) {
                var y = positions(file, true);
                require(y.containsKey("Z") && y.get("X") < y.get("Z") && Math.abs(fontSizes(file).get("Q") - 5) < .1f
                        && (reference == null || reference.equals(y)), "图内百分号行距或项目符号尺寸不一致 " + y);
                reference = y;
            }
        }
        // 文件没有 diagramDrawing，节点也不一定按展示顺序存放。忽略重复边，不沿环重复输出。
        String missing = """
                <dataModel xmlns="http://schemas.openxmlformats.org/drawingml/2006/diagram"
                    xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <ptLst><pt modelId="0" type="doc"><prSet loTypeId="urn:test/pyramid1"/></pt>
                    <pt modelId="2"><t><a:p><a:r><a:t>B</a:t></a:r></a:p></t></pt>
                    <pt modelId="1"><t><a:p><a:r><a:t>A</a:t></a:r></a:p></t></pt>
                    <pt modelId="3" type="pres"><prSet presAssocID="1" presStyleLbl="node1"/></pt>
                  </ptLst>
                  <cxnLst><cxn srcId="0" destId="2" srcOrd="1"/><cxn type="parOf" srcId="0" destId="1" srcOrd="0"/>
                    <cxn type="parOf" srcId="2" destId="1" srcOrd="2"/></cxnLst>
                </dataModel>
                """;
        var fallback = DocxDocument.open(docs.input(node.replace("381000", "1016000"), "", links, Map.of(
                "word/data.xml", missing.getBytes(UTF_8),
                "word/colors.xml", colors.replace("txFillClrLst", "fillClrLst").getBytes(UTF_8))));
        require(fallback.warnings().stream().anyMatch(v -> v.contains("SmartArt")),
                "无图形缓存时应保留图解并提示使用近似布局");
        try (var file = docs.pdf(fallback)) {
            var y = positions(file, true);
            var raster = new PDFRenderer(file).renderImage(0, 2);
            int area = 0;
            for (int i = 0; i < raster.getWidth(); i++) for (int j = 0; j < raster.getHeight(); j++) {
                if ((raster.getRGB(i, j) & 0xffffff) == 0xff0000) area++;
            }
            require(y.get("B") > y.get("A") && area > 1500 && text(file, 1).replaceAll("\\s", "").equals("AB"),
                    "SmartArt 回退遗漏填色、重复节点或忽略数据边顺序");
        }
        // 有内容的绘图优先。只有组头时保留原生标签，空占位符不应生成额外图形。
        String header = drawing.substring(0, drawing.indexOf("<sp modelId="))
                + "<nvGrpSpPr/><grpSpPr/></spTree></drawing>";
        String source = missing.replace("</dataModel>", "<extLst><ext><dataModelExt relId=\"d\"/></ext></extLst></dataModel>");
        for (var expected : List.of("XY", "AB", "")) {
            var payload = new HashMap<>(parts);
            payload.put("word/data.xml", (expected.isEmpty() ? source.replace("<a:t>B", "<a:t>")
                    .replace("<a:t>A", "<a:t>") : source).getBytes(UTF_8));
            if (!expected.equals("XY")) payload.put("word/drawing.xml", header.getBytes(UTF_8));
            var sample = DocxDocument.open(docs.input(node.replace("381000", "1016000"), "", links, payload));
            try (var file = docs.pdf(sample)) {
                require(text(file, 1).equals(expected)
                                && sample.warnings().stream().anyMatch(w -> w.contains("近似绘制")) == expected.equals("AB"),
                        "图解空缓存选择不正确 " + expected + " " + sample.warnings());
            }
        }
        // 背景图在 data.xml 上解析。正文和已保存的绘图有相同关系 ID，不能串图或遮掉前景。
        var stripe = new BufferedImage(4, 2, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 2; y++) for (int x = 0; x < 4; x++) stripe.setRGB(x, y, x < 2 ? 0xff0000 : 0x1177cc);
        String bg = """
                <bg xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="%s">
                  <a:blipFill><a:blip r:embed="i"/><a:srcRect l="50000"/><a:stretch><a:fillRect/></a:stretch></a:blipFill>
                </bg>
                """.formatted(R);
        String decoy = rel("i", "image", "other.png");
        for (String mode : List.of("emptyTree", "noTree", "saved", "missing")) {
            var files = new HashMap<>(parts);
            files.put("word/data.xml", data.replace("<extLst>", bg + "<extLst>").getBytes(UTF_8));
            if (mode.equals("emptyTree")) files.put("word/drawing.xml", header.getBytes(UTF_8));
            if (mode.equals("noTree")) files.remove("word/drawing.xml");
            files.put("word/other.png", PictureRegion.png(stripe.getSubimage(0, 0, 2, 2)).bytes());
            files.put("word/_rels/drawing.xml.rels", rels(decoy).getBytes(UTF_8));
            files.put("word/source.png", PictureRegion.png(stripe).bytes());
            boolean shown = !mode.equals("missing");
            if (shown) files.put("word/_rels/data.xml.rels", rels(rel("i", "image", "source.png")).getBytes(UTF_8));
            var sample = DocxDocument.open(docs.input(choice, "", links + decoy, files));
            try (var file = docs.pdf(sample)) {
                var page = new PDFRenderer(file).renderImage(0, 3);
                boolean saved = mode.equals("saved") || !shown;
                int green = 0;
                for (int y = 36; y < 144; y++) for (int x = 36; x < 120; x++)
                    if ((page.getRGB(x, y) & 0xffffff) == 0x00ff00) green++;
                require((page.getRGB(108, 84) & 0xffffff) == (shown ? 0x1177cc : 0xffffff)
                                && text(file, 1).equals(saved ? "XY" : "") && (green > 3) == saved,
                        "SmartArt 的背景、图层次序或图片归属异常 " + mode + " " + text(file, 1));
            }
        }
        String process = missing.replace("pyramid1", "hProcess11").replace("</ptLst>", """
                  <pt type="pres" modelId="4"><prSet presAssocID="0" presName="root">
                    <presLayoutVars><dir val="%s"/></presLayoutVars></prSet></pt>
                  <pt type="pres" modelId="5"><prSet presAssocID="0" presName="arrow" presStyleLbl="bgShp"/>
                    <spPr>%s</spPr></pt></ptLst>
                """);
        String palette = colors.replace("node1", "bgShp").replace("txFillClrLst", "fillClrLst");
        for (String direction : List.of("norm", "rev", "hidden")) {
            boolean reversed = direction.equals("rev"), hidden = direction.equals("hidden");
            String paint = hidden ? "<a:noFill/>" : reversed
                    ? "<a:solidFill><a:srgbClr val=\"18785B\"/></a:solidFill>" : "";
            var sample = DocxDocument.open(docs.input(node.replace("381000", "1016000"), "", links, Map.of(
                    "word/data.xml", process.formatted(reversed ? "rev" : "norm", paint).getBytes(UTF_8),
                    "word/colors.xml", palette.getBytes(UTF_8))));
            try (var file = docs.pdf(sample)) {
                var x = positions(file);
                require(text(file, 1).equals("AB") && (x.get("A") < x.get("B")) != reversed,
                        "交错流程反向时应镜像显示节点，保留关系阅读顺序 " + x);
                var raster = new PDFRenderer(file).renderImage(0, 2);
                int tip = -1;
                for (int j = 0; j < raster.getHeight() && tip < 0; j++) for (int i = 0; i < raster.getWidth(); i++) {
                    if ((raster.getRGB(i, j) & 0xffffff) == (reversed ? 0x18785b : 0xff0000)) {
                        tip = i;
                        break;
                    }
                }
                require(hidden ? tip < 0 : (reversed ? tip > 0 && tip < 90 : tip > 200),
                        "交错流程箭头的方向、调色板、直接填充或无填充不正确 " + direction + " " + tip);
            }
        }
        // 两个节点共用点列。放大第一个标签时，两个节点的中心都右移；缩小不挤动邻点。
        String scaled = process.formatted("norm", "")
                .replace("<cxnLst>", "<cxnLst><cxn type=\"presOf\" srcId=\"1\" destId=\"3\"/>")
                .replace("presStyleLbl=\"node1\"", "presStyleLbl=\"node1\" custScaleX=\"%s\"");
        Map<String, Float> regular = null;
        for (String scale : List.of("100000", "200000", "200%", "75000", "NaN%")) {
            var sample = DocxDocument.open(docs.input(node.replace("381000", "1016000"), "", links, Map.of(
                    "word/data.xml", scaled.formatted(scale).getBytes(UTF_8), "word/colors.xml", palette.getBytes(UTF_8))));
            try (var file = docs.pdf(sample)) {
                var x = positions(file);
                if (regular == null) regular = x;
                float dx = scale.startsWith("2") ? 9 : 0;
                require(Math.abs(x.get("A") - regular.get("A") - dx) < .5
                                && Math.abs(x.get("B") - regular.get("B") - dx) < .5,
                        "交错流程的文字宽度与相邻节点位置错误 " + scale + " " + x);
            }
        }
        // 图解引用的布局或颜色缺失时仍可用 data 中的节点，独立的普通段落也应保留。
        for (boolean corrupt : List.of(false, true)) {
            var pieces = new HashMap<String, byte[]>();
            pieces.put("word/data.xml", missing.getBytes(UTF_8));
            if (corrupt) pieces.put("word/colors.xml", "<colorsDef>".getBytes(UTF_8));
            else pieces.put("word/colors.xml", colors.replace("txFillClrLst", "fillClrLst").getBytes(UTF_8));
            var withLayout = node.replace("r:dm=", "r:lo=\"lo\" r:dm=").replace("381000", "1016000");
            var partial = DocxDocument.open(docs.input(para("Q") + withLayout, "",
                    links + rel("lo", "diagramLayout", "layout.xml"), pieces));
            require(partial.warnings().stream().anyMatch(v -> v.contains("布局定义不可读"))
                    && (!corrupt || partial.warnings().stream().anyMatch(v -> v.contains("配色不可读"))),
                    "可选图解部件失效时应告警");
            try (var file = docs.pdf(partial)) {
                require(new PDFTextStripper().getText(file).replaceAll("\\s+", "").equals("QAB"),
                        "可选布局或配色损坏时图解或正文丢失");
            }
        }
        String layers = """
                <pt modelId="B" type="pres"><prSet presName="Caption" presStyleLbl="caption"/></pt>
                <pt modelId="C"/></ptLst>
                <cxnLst><cxn type="presOf" srcId="C" destId="A"/><cxn type="presOf" srcId="C" destId="B"/></cxnLst>
                """;
        String caption = """
                <styleLbl name="caption"><txFillClrLst>
                  <a:srgbClr val="0000FF"><a:hueOff val="-7200000"/><a:lumMod val="50000"/></a:srgbClr>
                </txFillClrLst></styleLbl></colorsDef>
                """;
        String layout = """
                <layoutDef xmlns="http://schemas.openxmlformats.org/drawingml/2006/diagram">
                  <layoutNode name="Caption" styleLbl="caption"><shape type="rect" hideGeom="1"/></layoutNode>
                </layoutDef>
                """;
        var cached = new HashMap<>(parts);
        cached.put("word/data.xml", data.replace("</ptLst>", layers).getBytes(UTF_8));
        cached.put("word/colors.xml", colors.replace("</colorsDef>", caption).getBytes(UTF_8));
        for (boolean hidden : List.of(true, false)) {
            cached.put("word/layout.xml", (hidden ? layout : layout.replace("hideGeom=\"1\"", "hideGeom=\"0\"")).getBytes(UTF_8));
            var diagram = DocxDocument.open(docs.input(node.replace("r:dm=", "r:lo=\"lo\" r:dm="), "",
                    links + rel("lo", "diagramLayout", "layout.xml"), cached));
            try (var file = docs.pdf(diagram)) {
                var raster = new PDFRenderer(file).renderImage(0, 3);
                int ink = 0;
                for (int y = 36; y < 144; y++) for (int x = 36; x < 120; x++) {
                    if ((raster.getRGB(x, y) & 0xffffff) == (hidden ? 0x008000 : 0x00ff00)) ink++;
                }
                require(ink > 3, "SmartArt 的文字颜色未遵守色相及亮度变换");
            }
        }
        var bullet = drawing.replace("<a:p>", """
                <a:p><a:pPr marL="254000" indent="-254000">
                  <a:buClr><a:srgbClr val="D43415"/></a:buClr><a:buSzPct val="75000"/>
                  <a:buFont typeface="Arial"/><a:buChar char="••"/></a:pPr>
                """);
        var marked = new HashMap<>(parts);
        marked.put("word/drawing.xml", bullet.getBytes(UTF_8));
        var item = DocxDocument.open(docs.input(node, "", links, marked));
        try (var file = docs.pdf(item)) {
            require(text(file, 1).equals("•XY") && Math.abs(positions(file).get("X") - 33.5) < .05,
                    "图内项目符号不得挤占正文或重复绘制");
        }
        smartArtRoles(node.replace("1524000", "2286000").replace("381000", "1016000")
                .replace("r:dm=", "r:lo=\"lo\" r:qs=\"q\" r:dm="),
                links + rel("lo", "diagramLayout", "layout.xml") + rel("q", "diagramQuickStyle", "quick.xml"));
    }

    private void smartArtRoles(String node, String links) throws IOException {
        String ns = """
                 xmlns="http://schemas.openxmlformats.org/drawingml/2006/diagram"
                 xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                """;
        String data = """
                <dataModel %s><ptLst><pt modelId="D" type="doc"><prSet loTypeId="urn:test/vList5"/></pt>
                  <pt modelId="C"><t><a:p><a:pPr/><a:r><a:t>C</a:t></a:r></a:p></t></pt>
                  <pt modelId="P"><t><a:p><a:r><a:t>P</a:t></a:r></a:p></t></pt>
                  <pt modelId="dir" type="pres"><prSet presAssocID="D"><presLayoutVars><dir val="norm"/></presLayoutVars></prSet></pt>
                  <pt modelId="sub" type="pres"><prSet presName="descendantText" presAssocID="P" presStyleLbl="fgAcc1"
                    presStyleIdx="1" presStyleCnt="3"><presLayoutVars><bulletEnabled val="1"/></presLayoutVars></prSet></pt>
                  <pt modelId="head" type="pres"><prSet presName="parentText" presAssocID="P" presStyleLbl="node1"/></pt>
                </ptLst><cxnLst><cxn srcId="D" destId="P"/><cxn srcId="P" destId="C" parTransId="arrow"/>
                  <cxn type="presOf" srcId="C" destId="sub"/><cxn type="presOf" srcId="P" destId="head"/>
                </cxnLst></dataModel>
                """.formatted(ns);
        var parts = new HashMap<String, byte[]>();
        parts.put("word/colors.xml", """
                <colorsDef %s>
                  <styleLbl name="node1"><fillClrLst><a:srgbClr val="0000FF"/></fillClrLst></styleLbl>
                  <styleLbl name="fgAcc1"><fillClrLst meth="span"><a:srgbClr val="FFFFFF"/>
                    <a:srgbClr val="FFFFFF"><a:alpha val="0"/></a:srgbClr></fillClrLst>
                    <txFillClrLst><a:srgbClr val="8800BB"/></txFillClrLst></styleLbl>
                  <styleLbl name="transition"><fillClrLst><a:srgbClr val="FF00AA"/><a:srgbClr val="00FFAA"/></fillClrLst></styleLbl>
                </colorsDef>
                """.formatted(ns).getBytes(UTF_8));
        parts.put("word/layout.xml", """
                <layoutDef %s><layoutNode name="descendantText"><alg type="tx"><param type="stBulletLvl" val="1"/></alg>
                  <shape type="rect"/></layoutNode><layoutNode name="image"><shape type="rect" blipPhldr="1"/></layoutNode>
                </layoutDef>
                """.formatted(ns).getBytes(UTF_8));
        parts.put("word/quick.xml", """
                <styleDef %s><styleLbl name="node1"><style><a:fontRef idx="minor">
                  <a:srgbClr val="EEFF00"/></a:fontRef></style></styleLbl></styleDef>
                """.formatted(ns).getBytes(UTF_8));
        // 子层在父层之前，两者的 presAssocID 相同。空子项不能添点或挤走唯一有字的项。
        String list = data.replace("</ptLst>", "<pt modelId=\"E\"><t><a:p/></t></pt></ptLst>")
                .replace("</cxnLst>", "<cxn srcId=\"P\" destId=\"E\" srcOrd=\"1\"/></cxnLst>");
        for (String marker : List.of("", "<a:buNone/>", "<a:buChar char=\"+\"/>")) {
            parts.put("word/data.xml", list.replace("<a:pPr/>", "<a:pPr>" + marker + "</a:pPr>").getBytes(UTF_8));
            var diagram = DocxDocument.open(docs.input(node, "", links, parts));
            try (var file = docs.pdf(diagram)) {
                var t = text(file, 1);
                var y = positions(file, true);
                require(t.equals(marker.isEmpty() ? "P•C" : marker.contains("buNone") ? "PC" : "P+C")
                                && Math.abs(y.get("P") - y.get("C")) < 10, "图解的空项、默认点或明示列表类型错误 " + t);
            }
        }
        // 纵向列表横移量按邻接的 64.8 磅标题算，纵移量按自身 64 磅高算。正向受右边界限制。
        float childX = 0, childY = 0, parentX = 0;
        for (String move : List.of("", "custLinFactNeighborX=\"-12500\" custLinFactNeighborY=\"6.25%\"",
                "custLinFactNeighborX=\"12500\" custLinFactNeighborY=\"invalid\"")) {
            parts.put("word/data.xml", list.replace("presName=\"descendantText\"",
                    "presName=\"descendantText\" " + move).getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(node, "", links, parts)))) {
                var x = positions(file);
                var y = positions(file, true);
                if (move.isEmpty()) {
                    childX = x.get("C");
                    childY = y.get("C");
                    parentX = x.get("P");
                }
                boolean inward = move.contains("-12500");
                require(Math.abs(x.get("C") - childX + (inward ? 8.1 : 0)) < .05
                                && Math.abs(y.get("C") - childY - (inward ? 4 : 0)) < .05
                                && Math.abs(x.get("P") - parentX) < .05 && text(file, 1).equals("P•C"),
                        "列表偏移应只移动指定层及其内容 " + move + " " + x + " " + y);
            }
        }
        parts.put("word/data.xml", list.replace("bulletEnabled val=\"1\"", "bulletEnabled val=\"0\"")
                .replace("<a:t>P", "<a:rPr><a:solidFill><a:srgbClr val=\"CD1324\"/></a:solidFill></a:rPr><a:t>P")
                .getBytes(UTF_8));
        var off = DocxDocument.open(docs.input(node, "", links, parts));
        try (var file = docs.pdf(off)) {
            require(!text(file, 1).contains("•"),
                    "关闭项目符号未生效");
        }
        var inherited = list.replace("<t><a:p><a:pPr/>", """
                <t><a:lstStyle><a:lvl1pPr><a:buNone/></a:lvl1pPr></a:lstStyle><a:p><a:pPr/>
                """);
        parts.put("word/data.xml", inherited.getBytes(UTF_8));
        var broken = new HashMap<>(parts);
        broken.put("word/quick.xml", "<styleDef>".getBytes(UTF_8));
        var partial = DocxDocument.open(docs.input(node, "", links, broken));
        try (var file = docs.pdf(partial)) {
            var t = text(file, 1);
            require(t.contains("P") && t.contains("C") && !t.contains("•")
                            && partial.warnings().stream().anyMatch(v -> v.contains("快速样式不可读")),
                    "损坏的快速样式不能阻止内容恢复或覆盖继承的 buNone " + t);
        }
        var stripes = new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 20; y++) for (int x = 0; x < 40; x++) {
            stripes.setRGB(x, y, x < 10 ? 0xff0000 : x < 30 ? 0x00ff00 : 0x0000ff);
        }
        parts.put("word/_rels/data.xml.rels", rels(rel("img", "image", "bars.png")).getBytes(UTF_8));
        parts.put("word/bars.png", PictureRegion.png(stripes).bytes());
        String picture = """
                <spPr><a:blipFill><a:blip r:embed="img"/>%s<a:stretch><a:fillRect/></a:stretch></a:blipFill></spPr>
                """;
        // 数据点只有图片，也不能被没有形状的绘图部件吞掉。
        var cachedImage = new HashMap<>(parts);
        cachedImage.put("word/drawing.xml", "<drawing xmlns=\"urn:test\"><spTree/></drawing>".getBytes(UTF_8));
        cachedImage.put("word/data.xml", """
                <dataModel %s><ptLst><pt modelId="P">%s</pt></ptLst>
                  <extLst><ext><dataModelExt relId="d"/></ext></extLst></dataModel>
                """.formatted(ns, picture.formatted("")).getBytes(UTF_8));
        var restored = DocxDocument.open(docs.input(node, "", links, cachedImage));
        try (var file = docs.pdf(restored)) {
            require(file.getPage(0).getResources().getXObjectNames().iterator().hasNext(),
                    "空图形缓存丢失了仅含图片的节点");
        }
        parts.put("word/data.xml", list.replace("<t><a:p/></t>", picture.formatted("") + "<t><a:p/></t>").getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(node, "", links, parts)))) {
            require(file.getPage(0).getResources().getXObjectNames().iterator().hasNext()
                            && text(file, 1).chars().filter(ch -> ch == '•').count() == 1,
                    "空文字的图片项应保留图片且不额外补点");
        }
        for (String crop : List.of("", "<a:srcRect r=\"25000\"/>")) {
            var image = "<pt modelId=\"thumb\" type=\"pres\"><prSet presName=\"image\" presAssocID=\"P\"/>"
                    + picture.formatted(crop) + "</pt>";
            var column = data.replace("vList5", "hList2").replace("</ptLst>", image + "</ptLst>");
            parts.put("word/data.xml", column.getBytes(UTF_8));
            var diagram = DocxDocument.open(docs.input(node, "", links, parts));
            try (var file = docs.pdf(diagram)) {
                var resources = file.getPage(0).getResources();
                var bitmap = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject)
                        resources.getXObject(resources.getXObjectNames().iterator().next());
                require(bitmap.getWidth() == (crop.isEmpty() ? 20 : 30) && bitmap.getHeight() == 20
                                && (bitmap.getImage().getRGB(0, 0) & 0xffffff) == (crop.isEmpty() ? 0x00ff00 : 0xff0000),
                        "横向列表的中心覆盖或明示裁剪错误");
            }
        }
        // 同一棵树只改 dir。横向层次翻转，纵向层次的前景色按色标中点的半透明白色叠到蓝底上。
        for (String dir : List.of("norm", "rev")) {
            parts.put("word/data.xml", data.replace("vList5", "hierarchy2").replace("norm", dir).getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(node, "", links, parts)))) {
                var x = positions(file);
                require((x.get("P") < x.get("C")) == dir.equals("norm"), "图解层次方向错误 " + x);
            }
        }
        String cards = data.replace("vList5", "hierarchy1").replace("parentText", "background")
                .replace("descendantText", "text").replace("srcId=\"P\" destId=\"head\"", "srcId=\"P\" destId=\"sub\"");
        parts.put("word/data.xml", cards.getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(node, "", links, parts)))) {
            var image = new PDFRenderer(file).renderImage(0, 2);
            int overlay = 0, backing = 0;
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y) & 0xffffff;
                if (rgb == 0x8080ff || rgb == 0x7f7fff) overlay++;
                if (rgb == 0x0000ff) backing++;
            }
            require(overlay > 500 && backing > 100, "图解的文字前景、背板或叠色错误 " + overlay + " " + backing);
        }
        var moved = new HashMap<>(parts);
        moved.put("word/layout.xml", """
                <layoutDef %s><layoutNode name="background" moveWith="text"/>
                  <layoutNode name="text"><shape type="roundRect"><adjLst><adj idx="1" val="0.1"/></adjLst></shape>
                    <constrLst><constr type="lMarg" refType="primFontSz" fact="0.3"/></constrLst>
                  </layoutNode></layoutDef>""".formatted(ns).getBytes(UTF_8));
        // 前景向右移四分之一个卡宽，背板跟随。左对齐文字按 12 磅字号加圆角内边距。
        moved.put("word/data.xml", cards.replace("presName=\"text\"", "presName=\"text\" custLinFactNeighborX=\"25000\"")
                .replace("<a:r><a:t>P", "<a:pPr algn=\"l\"/><a:r><a:rPr sz=\"1200\"/><a:t>P").getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(node, "", links, moved)))) {
            var x = positions(file);
            var image = new PDFRenderer(file).renderImage(0, 4);
            require(Math.abs(x.get("P") - 98.66) < .1 && (image.getRGB(360, 110) & 0xffffff) == 0x0000ff
                            && (image.getRGB(426, 214) & 0xffffff) != 0xffffff,
                    "层级图的文字内框、背板或连线折点没有跟随前景 " + x);
        }
        String transition = """
                <pt modelId="link" type="pres"><prSet presAssocID="arrow" presName="parTrans"
                  presStyleLbl="transition" presStyleIdx="0" presStyleCnt="2"/></pt>
                """;
        String radial = data.replace("vList5", "radial5").replace("</ptLst>", transition + "</ptLst>");
        parts.put("word/data.xml", radial.getBytes(UTF_8));
        var directed = DocxDocument.open(docs.input(node, "", links, parts));
        try (var file = docs.pdf(directed)) {
            var image = new PDFRenderer(file).renderImage(0, 5);
            int widest = 0, row = 0, bottom = -1;
            for (int y = 0; y < image.getHeight(); y++) {
                int ink = 0;
                for (int x = 0; x < image.getWidth(); x++) if ((image.getRGB(x, y) & 0xffffff) == 0xff00aa) ink++;
                if (ink > widest) { widest = ink; row = y; }
                if (ink > 0) bottom = y;
            }
            require(widest > 20 && bottom - row > 8, "放射图箭头的头部或下方箭杆丢失");
        }
    }
}

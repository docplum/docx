package org.docplum.docx.checks.drawing;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.typography.shaping.HarfBuzz;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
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
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;

/** 图框、竖排文字、手动换行和分组文字。 */
public record TextBoxChecks(DocxFixtures docs) {
    public void run() throws IOException {
        textBox();
        groupedTextBox();
        verticalTextBoxes();
    }

    private void boxInk(String body) throws IOException {
        String inkBox = body.replace("126599", "172033").replace(para("Last"), """
                <w:p>
                  <w:r><w:rPr><w:color w:val="auto"/></w:rPr><w:t>Auto</w:t></w:r>
                  <w:r><w:rPr><w:color w:val="D42B28"/></w:rPr><w:t>Fixed</w:t></w:r>
                  <w:r><w:rPr><w:shd w:fill="FFFFFF" w:val="clear"/></w:rPr><w:t>Light</w:t></w:r>
                </w:p>
                """);
        for (String ink : List.of("FFFFFF", "4FCD9B", "000000")) {
            String face = "<wps:style><a:fontRef idx=\"minor\"><a:srgbClr val=\"4FCD9B\"/></a:fontRef></wps:style>";
            String box = switch (ink) {
                case "4FCD9B" -> inkBox.replace("<wps:txbx>", face + "<wps:txbx>");
                case "000000" -> inkBox.replace("<a:srgbClr val=\"172033\"/>",
                        "<a:srgbClr val=\"172033\"><a:alpha val=\"0\"/></a:srgbClr>");
                default -> inkBox;
            };
            var sample = DocxDocument.open(docs.modern(box));
            try (var file = docs.pdf(sample)) {
                require(text(file, 1).equals("FirstAutoFixedLight"), "文本框改字色应保留原文");
                var raster = new PDFRenderer(file).renderImage(0, 3);
                int left = Math.round(positions(file).get("A") * 3);
                int base = Math.round(positions(file, true).get("A") * 3);
                int pixels = 0, rgb = Integer.parseInt(ink, 16);
                for (int y = base - 24; y < base; y++) {
                    for (int x = left; x < left + 24; x++) {
                        if ((raster.getRGB(x, y) & 0xffffff) == rgb) pixels++;
                    }
                }
                require(pixels > 4, "文本框 Auto 的实际墨色错误 " + ink);
            }
        }
    }

    private void textBox() throws IOException {
        String body = """
                <w:p xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
                     xmlns:wp14="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing">
                <w:r><w:drawing><wp:anchor>
                  <wp:positionH relativeFrom="column"><wp:align>center</wp:align></wp:positionH>
                  <wp:positionV relativeFrom="paragraph"><wp:posOffset>0</wp:posOffset></wp:positionV>
                  <wp:extent cx="2032000" cy="1016000"/><wp:wrapNone/>
                  <a:graphic><a:graphicData><wps:wsp>
                    <wps:spPr><a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="126599"/></a:solidFill></wps:spPr>
                    <wps:txbx><w:txbxContent>%s%s</w:txbxContent></wps:txbx>
                    <wps:bodyPr tIns="38100" bIns="38100"><a:spAutoFit/></wps:bodyPr>
                  </wps:wsp></a:graphicData></a:graphic>
                  <wp14:sizeRelH relativeFrom="margin"><wp14:pctWidth>50000</wp14:pctWidth></wp14:sizeRelH>
                </wp:anchor></w:drawing></w:r></w:p>
                """.formatted(para("First"), para("Last"));
        boxInk(body);
        String custom = """
                <a:custGeom>%s
                <a:pathLst><a:path w="10" h="10"><a:moveTo><a:pt x="0" y="0"/></a:moveTo>
                <a:lnTo><a:pt x="10" y="0"/></a:lnTo><a:lnTo><a:pt x="10" y="10"/></a:lnTo>
                <a:lnTo><a:pt x="0" y="10"/></a:lnTo><a:close/></a:path></a:pathLst></a:custGeom>
                """;
        String point = "<a:rect l=\"120\" t=\"80\" r=\"120\" b=\"80\"/>";
        for (String rect : List.of(point, "", "<a:rect l=\"0\" t=\"0\" r=\"r\" b=\"b\"/>",
                "<a:rect l=\"0\" t=\"0\" r=\"0\" b=\"b\"/>", "<a:rect l=\"0\" t=\"0\" r=\"r\" b=\"0\"/>")) {
            boolean visible = !rect.equals(point);
            String drawing = body.replace("<a:prstGeom prst=\"rect\"/>", custom.formatted(rect));
            var frameDoc = DocxDocument.open(docs.modern(drawing));
            try (var file = docs.pdf(frameDoc)) {
                var image = new PDFRenderer(file).renderImage(0);
                require(text(file, 1).contains("First") == visible
                                && (image.getRGB(151, 19) & 0xffffff) == 0x126599,
                        "自定义几何用文字矩形决定是否排文，不能连带丢失形状本体 " + rect);
            }
        }
        for (String frame : List.of("w:wrap=\"around\"", "w:wrap=\"none\"",
                "w:x=\"0\" w:y=\"1200\" w:hAnchor=\"page\" w:vAnchor=\"page\" w:w=\"800\"")) {
            String nested = body.replace(para("First"), para("First").replace("<w:p>",
                    "<w:p><w:pPr><w:framePr " + frame + "/></w:pPr>"));
            try (var file = docs.pdf(DocxDocument.open(docs.modern(nested)))) {
                var x = positions(file);
                var y = positions(file, true);
                require(x.get("F") > 40 && Math.abs(x.get("F") - x.get("L")) < .1f && y.get("F") < y.get("L"),
                        "图形内不能再次按外层纸张定位段落 " + frame + x + y);
            }
        }
        String centered = body.replace("<wps:bodyPr ", "<wps:bodyPr anchor=\"ctr\" ")
                .replace("<a:spAutoFit/>", "").replace(para("First"), para("A"));
        // 单个数字的页码框可能比左右内边距之和还窄。文本层有字不能证明页面上画出了字。
        String pageField = """
                <w:p><w:fldSimple w:instr="PAGE"><w:r><w:rPr><w:sz w:val="24"/></w:rPr>
                <w:t>2</w:t></w:r></w:fldSimple></w:p>
                """;
        String narrow = body.replace("2032000", "76835").replace("1016000", "175260")
                .replace("126599", "FFFFFF").replace(para("First") + para("Last"), pageField)
                .replace("<a:spAutoFit/>", "<a:noAutofit/>")
                .replace(body.substring(body.indexOf("<wp14:sizeRelH"), body.indexOf("</wp:anchor>")), "");
        for (boolean flush : new boolean[]{false, true}) {
            var label = DocxDocument.open(docs.modern(flush ? narrow.replace("<wps:bodyPr ",
                    "<wps:bodyPr lIns=\"0\" rIns=\"0\" ") : narrow));
            try (var file = docs.pdf(label)) {
                var raster = new PDFRenderer(file).renderImage(0, 4);
                int pixels = 0;
                for (int y = 0; y < raster.getHeight(); y++) {
                    for (int x = 0; x < raster.getWidth(); x++) {
                        if ((raster.getRGB(x, y) & 0xff) < 150) pixels++;
                    }
                }
                require(pixels > 10 && text(file, 1).contains("1"),
                        "窄页码框中的数字不能被横向剪掉 " + flush + " " + pixels + " " + text(file, 1));
            }
        }
        for (int height : new int[]{24, 60}) {
            String box = centered.replace("1016000", String.valueOf(height * 12700));
            float plain;
            try (var file = docs.pdf(DocxDocument.open(docs.modern(box.replace(para("Last"), ""))))) {
                plain = positions(file, true).get("A");
            }
            try (var file = docs.pdf(DocxDocument.open(docs.modern(box.replace(para("Last"), "<w:p/>"))))) {
                float offset = plain - positions(file, true).get("A");
                require(Math.abs(offset - (height == 60 ? 6 : 0)) < .1f, "文本框居中应保留能容纳的末尾空段 " + offset);
            }
        }
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var page = new PDFRenderer(file).renderImage(0);
            require(text(file, 1).equals("FirstLast") && (page.getRGB(65, 30) & 0xffffff) == 0xffffff
                    && (page.getRGB(68, 41) & 0xffffff) == 0x126599
                    && (page.getRGB(68, 43) & 0xffffff) == 0xffffff, "文本框未按两行文字收缩");
        }
        var pairs = body.replace(para("First"), para("AB"))
                .replace(para("Last"), "<w:p><w:r><w:rPr><w:snapToGrid w:val=\"0\"/></w:rPr><w:t>AC</w:t></w:r></w:p>");
        var grid = "<w:docGrid w:type=\"linesAndChars\" w:charSpace=\"8192\"/>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(pairs, grid, "", Map.of())))) {
            var x = positions(file);
            require(Math.abs(x.get("B") - x.get("C") - 2) < .06, "文本框内字符网格或局部关闭无效");
        }
        String inline = rectangle("", 72, 48, 0)
                .replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                .replace("</wp:anchor>", "</wp:inline>")
                .replace("</wps:wsp>", """
                        <wps:txbx><w:txbxContent>%s</w:txbxContent></wps:txbx>
                        <wps:bodyPr wrap="none"><a:noAutofit/></wps:bodyPr></wps:wsp>
                        """);
        inline = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>" + inline + "</w:p>";
        // 版心 216 磅。显式换行的短行与另起一段的短行有不同框宽，square 保留指定宽度。
        String shortRows = para("A") + para("Z");
        String manual = para("A</w:t><w:br/><w:t>Z");
        String wide = para("A " + "red green blue ".repeat(7) + "Z");
        for (var row : List.of(wide, manual, shortRows, "square")) {
            boolean square = row.equals("square");
            String value = square ? inline.replace("wrap=\"none\"", "wrap=\"square\"").formatted(shortRows)
                    : inline.formatted(row);
            var sample = DocxDocument.open(docs.modern(value));
            try (var file = docs.pdf(sample)) {
                var image = new PDFRenderer(file).renderImage(0);
                var x = positions(file);
                var y = positions(file, true);
                require(x.get("Z") < 228 && y.get("Z") > y.get("A") + 10
                                && ((image.getRGB(68, 50) & 0xffffff) == 0x126599) != row.equals(shortRows)
                                && ((image.getRGB(210, 50) & 0xffffff) == 0x126599) == (row.equals(wide) || row.equals(manual)),
                        "行内文字框应按内容和手动换行收放，长行须在版心内折行 " + row + " " + x + y);
            }
        }
        floatingLabelWidth(wide, manual);
        cellLabels();
        String longLabel = body.replace("<wps:bodyPr ", "<wps:bodyPr wrap=\"none\" ")
                .replace("<a:spAutoFit/>", "<a:noAutofit/>").replace(para("First") + para("Last"), wide);
        try (var file = docs.pdf(DocxDocument.open(docs.modern(longLabel)))) {
            var x = positions(file);
            var y = positions(file, true);
            require(x.get("A") >= 12 && x.get("Z") < 228 && y.get("Z") > y.get("A") + 10,
                    "居中浮动文字框应在版心内折行 " + x + y);
        }
        String label = body.replace("<wps:bodyPr ", "<wps:bodyPr wrap=\"none\" lIns=\"0\" rIns=\"0\" ")
                .replace(para("First") + para("Last"), """
                        <w:p><w:fldSimple w:instr=" PAGE "><w:r><w:t>456</w:t></w:r></w:fldSimple></w:p>
                        """);
        for (String side : List.of("outside", "inside")) {
            String aligned = label.replace(">center<", ">" + side + "<");
            String twoPages = aligned + "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>" + aligned;
            try (var file = docs.pdf(DocxDocument.open(docs.input(twoPages, "<w:pgNumType w:start=\"8\"/>", "", Map.of())))) {
                var x = positions(file);
                String left = side.equals("outside") ? "8" : "9";
                String right = side.equals("outside") ? "9" : "8";
                require(Math.abs(x.get(left) - 12) < .1 && x.get(right) > 215 && x.get(right) < 228,
                        "内外侧文本框应按实际页码对齐 " + side + " " + x);
            }
        }
        var number = DocxDocument.open(docs.input(label, "", "", Map.of()));
        try (var file = docs.pdf(number)) {
            float x = positions(file).get("1");
            require(x > 115 && x < 120, "单个页码应在版心正中，不得沿用三位数缓存或整个文本框宽度");
        }
        String fixedLabel = label.replace("<a:spAutoFit/>", "<a:noAutofit/>")
                .replace("</w:txbxContent>", "<w:p/></w:txbxContent>");
        var trailing = DocxDocument.open(docs.input(fixedLabel, "", "", Map.of()));
        try (var file = docs.pdf(trailing)) {
            float x = positions(file).get("1");
            require(x > 115 && x < 120, "末尾空段不应使不换行标签恢复原宽 " + x);
        }
        String lines = fixedLabel.replace("</w:txbxContent>", para("WXYZ") + "</w:txbxContent>");
        try (var file = docs.pdf(DocxDocument.open(docs.input(lines, "", "", Map.of())))) {
            var x = positions(file);
            var y = positions(file, true);
            require(x.get("W") > 99 && x.get("W") < 112 && Math.abs(x.get("1") - x.get("W")) < .1
                    && y.get("W") - y.get("1") > 20, "多段标签应按最宽段居中并保留空段占高 " + x + y);
        }
    }

    private void cellLabels() throws IOException {
        String cell = "<w:tbl><w:tblPr><w:tblLayout w:type=\"fixed\"/></w:tblPr>"
                + "<w:tblGrid><w:gridCol w:w=\"2080\"/></w:tblGrid><w:tr><w:tc><w:p>%s</w:p></w:tc></w:tr></w:tbl>";
        String box = rectangle("<wp:wrapNone/>", 100, 34, 0).replace("</wps:wsp>", """
                <wps:txbx><w:txbxContent><w:p><w:r><w:t>Alpha Beta Gamma Delta Epsilon</w:t></w:r>
                  <w:fldSimple w:instr=" PAGE "><w:r><w:t>9</w:t></w:r></w:fldSimple></w:p></w:txbxContent></wps:txbx>
                <wps:bodyPr wrap="none"><a:spAutoFit/></wps:bodyPr></wps:wsp>
                """);
        String tail = "<w:r><w:t>BODY</w:t></w:r>";
        // 格内相对纸张的环绕框随行定位。框宽决定框高，再决定相邻文字的避让。
        String wrapped = box.replace("<wp:wrapNone/>", SQUARE_WRAP)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"")
                .replace("Epsilon", "Epsilon Theta Zulu").replace("<wp:anchor ", "<wp:anchor layoutInCell=\"1\" ");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(cell.formatted(wrapped + tail))))) {
            var x = positions(file);
            var y = positions(file, true);
            require(x.get("Z") < 116 && y.get("Z") > y.get("A") + 8 && y.get("Y") > y.get("Z") + 4,
                    "格内环绕页码框须按格宽换行并按实高避让 " + x + y);
        }
        // 格内、正文中的自动增高框按同一组字宽断行；真实落页后页码从一位变成四位。
        String number = rectangle(SQUARE_WRAP, 90, 20, 0)
                .replace("<wp:anchor ", "<wp:anchor layoutInCell=\"1\" ")
                .replace("</wps:wsp>", """
                        <wps:txbx><w:txbxContent><w:p><w:pPr><w:spacing w:line="400" w:lineRule="exact"/></w:pPr>
                          <w:r><w:t>XXXXXXXXXXX</w:t></w:r>
                          <w:fldSimple w:instr=" PAGE "><w:r><w:t>9</w:t></w:r></w:fldSimple>
                        </w:p></w:txbxContent></wps:txbx>
                        <wps:bodyPr wrap="square"><a:spAutoFit/></wps:bodyPr></wps:wsp>
                        """);
        String mono = STYLES.replace("Calibri", "Courier New").replace("val=\"18\"", "val=\"20\"");
        // 组合图的外框固定，子框仍须按实际页码增高。正文和表格中的组合图都不能沿用旧缓存。
        String group = number.replace("cy=\"254000\"", "cy=\"889000\"")
                .replace("<wps:wsp>", """
                <wpg:wgp xmlns:wpg="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup">
                  <wpg:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1143000" cy="889000"/>
                  <a:chOff x="0" y="0"/><a:chExt cx="1143000" cy="889000"/></a:xfrm></wpg:grpSpPr><wps:wsp>
                """)
                .replace("<wps:spPr>", "<wps:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"1143000\" cy=\"254000\"/></a:xfrm>")
                .replace("</wps:wsp>", "</wps:wsp></wpg:wgp>");
        for (boolean grouped : List.of(false, true)) for (boolean inCell : List.of(false, true)) {
            String shape = grouped ? group : number;
            String content = inCell ? cell.formatted(shape.replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"") + tail)
                    : "<w:p>" + shape + tail + "</w:p>";
            var doc = DocxDocument.open(docs.input(content, "<w:pgNumType w:start=\"1234\"/>", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, mono));
            var out = new ByteArrayOutputStream();
            var result = doc.withLayoutFonts(docs.fonts()).writePdf(out);
            try (var file = Loader.loadPDF(out.toByteArray())) {
                var y = positions(file, true);
                // 数字可以提取时，第二行也必须仍在蓝色底框内。
                var image = new PDFRenderer(file).renderImage(0);
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("1") - y.get("X")) < .2f
                                && y.get("2") > y.get("1") + 15 && Math.abs(y.get("2") - y.get("4")) < .2f
                                && (image.getRGB(45, Math.round(y.get("4"))) & 0xffffff) == 0x126599
                                && result.warnings().stream().noneMatch(w -> w.contains("文本框内容")),
                        "框内页码须按最终数字换行并计入框高 " + grouped + " " + inCell + y + result.warnings());
            }
        }
    }

    // 框内的 wrap 和框外的绕排是两项独立设置。只在绘制时纠正宽度，宿主段落仍会让错位置。
    private void floatingLabelWidth(String wide, String manual) throws IOException {
        String square = SQUARE_WRAP;
        String floating = "<w:p>" + rectangle(square, 120, 72, 0).replace("</wps:wsp>", """
                <wps:txbx><w:txbxContent>%s</w:txbxContent></wps:txbx>
                <wps:bodyPr wrap="none"><a:noAutofit/></wps:bodyPr></wps:wsp>
                """) + "<w:r><w:t>K</w:t></w:r></w:p>";
        for (var outer : List.of(square, "<wp:wrapTopAndBottom/>", "<wp:wrapNone/>")) {
            String box = floating.replace(square, outer);
            for (var row : List.of(wide, manual, para("A</w:t><w:tab/><w:t>Z"))) {
                boolean tab = row.contains("<w:tab/>");
                var doc = DocxDocument.open(docs.modern(box.formatted(row)));
                try (var file = docs.pdf(doc)) {
                    var x = positions(file);
                    var y = positions(file, true);
                    require(x.get("A") >= 12 && x.get("Z") < 228
                                    && (y.get("Z") > y.get("A") + 10) == !tab
                                    && file.getNumberOfPages() == 1,
                            "浮框按栏限宽，制表符不应强制换行 " + outer + x + y);
                }
            }
        }
        for (boolean fixed : List.of(false, true)) {
            String value = floating.formatted(para("A"));
            if (fixed) value = value.replace("wrap=\"none\"", "wrap=\"square\"");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(value)))) {
                var x = positions(file);
                require(fixed ? x.get("K") >= 136 : x.get("K") > x.get("A") && x.get("K") < 65,
                        "绕排应取最终框宽，显式固定框维持原宽 " + fixed + x);
            }
        }
    }

    private void verticalTextBoxes() throws IOException {
        String anchored = """
                <w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:rect style="position:absolute;margin-left:%dpt;margin-top:%dpt;width:32pt;height:16pt;mso-position-vertical-relative:page;%s" stroked="f">
                    <v:textbox inset="0,0,0,0"><w:txbxContent><w:p><w:r><w:t>%s</w:t></w:r></w:p></w:txbxContent></v:textbox>
                  </v:rect>
                </w:pict></w:r>
                """;
        String fixed = anchored.formatted(32, 72, "mso-position-horizontal-relative:page;", "P");
        String vertical = PAGE + "<w:textDirection w:val=\"tbRl\"/>";
        String inSection = "<w:p>" + anchored.formatted(-90, 20, "", "A") + fixed + "</w:p>"
                + "<w:p><w:pPr><w:sectPr>" + vertical + "</w:sectPr></w:pPr>"
                + anchored.formatted(-90, 44, "", "B") + "</w:p>"
                + "<w:p>" + anchored.formatted(24, 20, "", "C") + "</w:p>";
        var sectionDoc = DocxDocument.open(docs.input(inSection, "", "", Map.of()));
        try (var file = docs.pdf(sectionDoc)) {
            var x = positions(file);
            require(file.getNumberOfPages() == 2 && Math.abs(x.get("A") - 138) < .1
                            && Math.abs(x.get("B") - 126) < .1 && Math.abs(x.get("P") - 32) < .1
                            && Math.abs(x.get("C") - 36) < .1, "竖排栏应从右向左推进，不能改变纸张和下一节参照 " + x);
        }
        // 段前已有 24pt 进度。换行后的 line 取 30pt 行首缩进，column 仍取段首。
        String relative = anchored.replace("vertical-relative:page", "vertical-relative:paragraph");
        String flow = """
                <w:p><w:pPr><w:spacing w:line="480" w:lineRule="exact"/></w:pPr></w:p>
                <w:p><w:pPr><w:ind w:left="600"/></w:pPr><w:r><w:t>X</w:t><w:br/></w:r>
                """ + relative.formatted(-120, 6, "", "D")
                + relative.formatted(40, 6, "mso-position-horizontal-relative:page;", "E")
                + relative.replace("relative:paragraph", "relative:line").formatted(-50, 6, "", "F")
                + anchored.formatted(24, 18, "mso-position-horizontal-relative:page;", "G") + "</w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(flow, "", "", Map.of(), vertical, STYLES)))) {
            var x = positions(file);
            var y = positions(file, true);
            require(file.getNumberOfPages() == 1 && Math.abs(x.get("D") - 84) < .1 && Math.abs(x.get("F") - 154) < .1
                            && Math.abs(y.get("D") - y.get("G")) < .1 && Math.abs(y.get("E") - y.get("G")) < .1
                            && Math.abs(y.get("F") - y.get("G") - 30) < .1,
                    "竖排的栏、段和行参照不能重复计入段进度 " + x + " " + y);
        }
        // 240 × 120pt 纸张的可排宽度为 216pt，正好容纳九个 24pt 段。
        String settings = rel("settings", "settings", "settings.xml");
        var modern = Map.of("word/settings.xml", MODERN);
        String line = """
                <w:p><w:pPr><w:widowControl w:val="0"/><w:spacing w:line="480" w:lineRule="exact" w:before="0" w:after="0"/>
                </w:pPr><w:r><w:t>A</w:t></w:r></w:p>
                """;
        String ten = line.repeat(9) + line.replace(">A<", ">Z<");
        String withBox = ten.substring(0, ten.lastIndexOf("</w:p>")) + relative.formatted(-64, 6, "", "Q") + "</w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(withBox, "", settings, modern, vertical, STYLES)))) {
            var x = positions(file, false, 2);
            require(file.getNumberOfPages() == 2 && file.getPage(0).getMediaBox().getWidth() == 240
                            && text(file, 1).contains("A") && !text(file, 1).contains("Z") && text(file, 2).contains("Z")
                            && Math.abs(x.getOrDefault("Q", -1f) - 164) < .1,
                    "竖排应沿纸宽分页，浮框在新页以右栏起点定位 " + file.getNumberOfPages() + " " + x);
        }
        // 独立分节各自换轴。连续节只有在纸面、书写轴都相同的情况下才能共用。
        String boundary = line.repeat(5) + line.replace("</w:pPr>", "<w:sectPr>" + vertical + "</w:sectPr></w:pPr>");
        String tail = line.repeat(2) + line.replace(">A<", ">Z<");
        String continuous = "<w:type w:val=\"continuous\"/>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(boundary + tail, "", settings, modern, PAGE, STYLES)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("AAAAAA") && text(file, 2).equals("AAZ"),
                    "独立节必须只在各自正文内换轴");
        }
        try (var file = docs.pdf(DocxDocument.open(docs.input(boundary + tail, "", settings, modern, continuous + vertical, STYLES)))) {
            require(file.getNumberOfPages() == 1 && text(file, 1).contains("Z") && text(file, 1).length() == 9,
                    "同向连续节要在原版心接排，保留两个节的内容");
        }
        try (var file = docs.pdf(DocxDocument.open(docs.input(boundary + tail, "", settings, modern, continuous + PAGE, STYLES)))) {
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("AAAA") && text(file, 3).equals("Z"),
                    "同页混向时必须共用原有方位，不能只转其中一节");
        }
        String mixed = ten + "<w:tbl><w:tblGrid><w:gridCol w:w=\"1080\"/></w:tblGrid><w:tr><w:tc>"
                + para("T") + "</w:tc></w:tr></w:tbl>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(mixed, "", settings, modern, vertical, STYLES)));
             var previous = docs.pdf(DocxDocument.open(docs.input(mixed, "", settings, modern, PAGE, STYLES)))) {
            require(file.getNumberOfPages() == previous.getNumberOfPages() && file.getNumberOfPages() > 2
                            && positions(file, true).equals(positions(previous, true)), "含表节应保留已有正文与表格方向");
        }
        if (docs.hasFont("msmincho.ttc")) {
            String body = """
                    <w:p><w:r><w:rPr><w:rFonts w:eastAsia="MS Mincho"/><w:sz w:val="24"/></w:rPr><w:t>甲乙</w:t></w:r>
                    """ + relative.formatted(20, 6, "mso-position-horizontal-relative:page;", "K")
                    + relative.replace("relative:paragraph", "relative:line").formatted(80, 6, "mso-position-horizontal-relative:page;", "L")
                    + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", settings, modern, vertical, STYLES)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("L") - y.get("K") - 12) < .1, "竖排行锚点应取前一个字的实际起点 " + y);
            }
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of(), vertical, STYLES)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("L") - y.get("K")) < .1, "旧版横排回退不得将字宽当作纵轴进度 " + y);
            }
        }
        String rect = rectangle("<wp:wrapNone/>", 36, 84, 0);
        String dml = rect.replace("</wps:wsp>", """
                <wps:txbx><w:txbxContent>%s</w:txbxContent></wps:txbx>
                <wps:bodyPr vert="vert" anchor="ctr"><a:noAutofit/></wps:bodyPr></wps:wsp>
                """.formatted(para("ABCD")));
        if (docs.hasFont("msmincho.ttc")) {
            String mark = """
                    <w:p><w:r><w:rPr><w:rFonts w:eastAsia="MS Mincho"/><w:sz w:val="28"/>
                    <w:color w:val="%s"/></w:rPr><w:t>（</w:t></w:r></w:p>
                    """;
            String box = dml.replace("vert=\"vert\"", "vert=\"eaVert\"").replace("126599", "FFFFFF")
                    .replace(para("ABCD"), mark.formatted("FF0000"));
            String horizontal = mark.formatted("0000FF").replace("<w:p>", "<w:p><w:pPr><w:ind w:left=\"1440\"/></w:pPr>");
            try (var file = docs.pdf(DocxDocument.open(docs.input("<w:p>" + box + "</w:p>" + horizontal, "", "", Map.of())))) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                var upright = new java.awt.Rectangle(-1, -1);
                var ordinary = new java.awt.Rectangle(-1, -1);
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int rgb = image.getRGB(x, y);
                    int diff = (rgb >> 16 & 255) - (rgb & 255);
                    if (diff > 40) upright.add(x, y);
                    if (diff < -40) ordinary.add(x, y);
                }
                require(!upright.isEmpty() && !ordinary.isEmpty() && upright.width > upright.height && ordinary.width < ordinary.height
                        && text(file, 1).equals("（（"), "同页横竖排应绘制不同形状并保留原括号 " + upright + ordinary);
            }
        }
        String vml = """
                <w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:rect style="position:absolute;width:36pt;height:84pt;v-text-anchor:middle" stroked="f">
                    <v:textbox inset="7.2pt,3.6pt,7.2pt,3.6pt" style="layout-flow:vertical">
                      <w:txbxContent>%s</w:txbxContent>
                    </v:textbox>
                  </v:rect>
                </w:pict></w:r>
                """.formatted(para("ABCD"));
        for (var box : List.of(dml, vml, dml.replace("vert=\"vert\"", "vert=\"vert270\""),
                vml.replace("layout-flow:vertical", "layout-flow:vertical;mso-layout-flow-alt:bottom-to-top"))) {
            boolean reverse = box.contains("vert270") || box.contains("bottom-to-top");
            var doc = DocxDocument.open(docs.input("<w:p>" + box + "</w:p>", "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var coords = new HashMap<String, Model.Point>();
                new PDFTextStripper() {
                    @Override protected void processTextPosition(org.apache.pdfbox.text.TextPosition t) {
                        var matrix = t.getTextMatrix();
                        coords.put(t.getUnicode(), new Model.Point(matrix.getTranslateX(), matrix.getTranslateY()));
                    }
                }.getText(file);
                var a = coords.get("A");
                var d = coords.get("D");
                require(a != null && d != null && Math.abs(a.x() - d.x()) < .1f && a.x() > 17 && a.x() < 43
                        && (reverse ? d.y() - a.y() : a.y() - d.y()) > 10, "PDF 文字方向、裁剪或居中错误 " + coords);
            }
        }
        String label = """
                <w:p><w:r><w:rPr><w:w w:val="75"/></w:rPr><w:t>甲乙</w:t></w:r>
                <w:r><w:t>Z</w:t></w:r></w:p>
                """;
        for (String frame : List.of(dml.replace("vert=\"vert\"", "vert=\"eaVert\""),
                vml.replace("layout-flow:vertical", "layout-flow:vertical-ideographic"))) {
            // 直立字的固定行距按段落兼容设置取基线。自动行距和行网格仍取原度量。
            for (boolean exact : List.of(true, false)) {
                String rule = "<w:spacing w:line=\"240\" w:lineRule=\"" + (exact ? "exact" : "auto") + "\"/>";
                String content = label.replace("<w:p>", "<w:p><w:pPr>" + rule + "</w:pPr>");
                String body = "<w:p>" + frame.replace(para("ABCD"), content) + "</w:p>";
                String grid = "<w:docGrid w:type=\"lines\" w:linePitch=\"360\"/>";
                float baseline = 0;
                for (boolean center : List.of(false, true)) {
                    String config = new String(MODERN, UTF_8).replace("<w:compat>",
                            center ? "<w:compat><w:spaceForUL/>" : "<w:compat>");
                    var sample = docs.input(body, grid, settings, Map.of("word/settings.xml", config.getBytes(UTF_8)));
                    try (var file = docs.pdf(DocxDocument.open(sample))) {
                        var x = positions(file);
                        if (!center) baseline = x.get("甲");
                        else require(Math.abs(x.get("甲") - baseline - (exact ? 3.6f : 0)) < .2,
                                "直立框文的基线应与正文和表格共用 spaceForUL " + exact + " " + x + " / " + baseline);
                    }
                }
            }
            var doc = DocxDocument.open(docs.input("<w:p>" + frame.replace(para("ABCD"), label) + "</w:p>", "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var glyphs = new HashMap<String, org.apache.pdfbox.util.Matrix>();
                new PDFTextStripper() {
                    @Override protected void processTextPosition(org.apache.pdfbox.text.TextPosition t) {
                        glyphs.put(t.getUnicode(), t.getTextMatrix());
                    }
                }.getText(file);
                var a = glyphs.get("甲");
                var b = glyphs.get("乙");
                require(a != null && b != null && glyphs.containsKey("Z")
                        && Math.abs(a.getTranslateX() - b.getTranslateX()) < .1
                        && a.getTranslateY() - b.getTranslateY() > 5
                        && a.getScaleX() > 0 && Math.abs(a.getScaleY() / a.getScaleX() - .75f) < .01
                        && Math.abs(glyphs.get("Z").getScaleX()) < .01, "竖排框应沿列缩放汉字，西文随行旋转 " + glyphs);
            }
        }
        manualLines();
        trailingSpaces(dml);
    }

    private void manualLines() throws IOException {
        // 段末字号相同，只有空行换行符的字号不同。用普通单行作参照，避免依赖字体绝对高度。
        String blank = """
                <w:p><w:r><w:rPr><w:sz w:val="%d"/></w:rPr><w:br/></w:r><w:r><w:t>%s</w:t></w:r></w:p>
                """;
        String sizes = para("A") + para("B") + blank.formatted(6, "C") + blank.formatted(36, "D");
        for (boolean exact : new boolean[]{true, false}) {
            String styles = exact ? STYLES : STYLES.replace("lineRule=\"exact\"", "lineRule=\"auto\"");
            try (var file = docs.pdf(DocxDocument.open(docs.input(sizes, "", "", Map.of(), PAGE, styles)))) {
                var y = positions(file, true);
                float line = y.get("B") - y.get("A");
                require(Math.abs(y.get("C") - y.get("B") - line * (exact ? 2 : 1 + 3f / 9)) < .25f
                        && Math.abs(y.get("D") - y.get("C") - line * (exact ? 2 : 3)) < .25f,
                        "空行应取换行符字号并保留固定行距 " + y);
            }
        }
        for (String type : List.of("page", "column")) {
            String text = """
                    <w:p><w:pPr><w:jc w:val="both"/></w:pPr>
                    <w:r><w:t>A B C</w:t><w:br w:type="%s"/><w:t>D</w:t></w:r></w:p>
                    """.formatted(type);
            var doc = DocxDocument.open(docs.input(text, "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                require(x.get("C") - x.get("A") < 40, "段中分页、分栏前不拉长文字 " + x);
            }
        }
        String lines = """
                <w:p><w:pPr><w:jc w:val="both"/></w:pPr><w:r><w:t>A B C</w:t><w:br w:clear="all"/>
                  <w:t>D E F</w:t><w:cr/><w:t>G H I</w:t></w:r></w:p>
                <w:p><w:pPr><w:jc w:val="left"/></w:pPr><w:r><w:t>J K L</w:t><w:br/><w:t>M</w:t></w:r></w:p>
                """;
        for (String option : List.of("", "<w:doNotExpandShiftReturn/>", "<w:doNotExpandShiftReturn w:val=\"true\"/>",
                "<w:doNotExpandShiftReturn w:val=\"0\"/>")) {
            boolean expand = option.isEmpty() || option.contains("\"0\"");
            String xml = "<w:settings xmlns:w=\"" + W + "\"><w:compat>" + option + "</w:compat></w:settings>";
            var doc = DocxDocument.open(docs.input(lines, "", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", xml.getBytes(UTF_8))));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                require((x.get("C") - x.get("A") > 60) == expand && (x.get("F") - x.get("D") > 60) == expand
                                && x.get("I") - x.get("G") < 40 && x.get("L") - x.get("J") < 40,
                        "仅两端对齐的手动换行前可伸展 " + option + " " + x);
            }
        }
    }

    private void trailingSpaces(String dml) throws IOException {
        String blanks = " ".repeat(48);
        String run = """
                <w:r><w:rPr><w:u w:val="single"/><w:color w:val="FF0000"/></w:rPr>
                  <w:t xml:space="preserve">%s</w:t></w:r>""";
        String tail = dml.replace(para("ABCD"), "<w:p>" + run.formatted(blanks) + "</w:p>");
        for (String option : List.of("<w:ulTrailSpace/>", "<w:ulTrailSpace w:val=\"true\"/>",
                "<w:ulTrailSpace w:val=\"false\"/>", "")) {
            boolean enabled = !option.isEmpty() && !option.contains("false");
            var settings = """
                    <w:settings xmlns:w="%s"><w:compat>%s</w:compat></w:settings>
                    """.formatted(W, option);
            String address = "<w:p><w:pPr><w:jc w:val=\"both\"/></w:pPr><w:r><w:t>A</w:t><w:br/></w:r>"
                    + run.formatted(blanks.repeat(3)) + "<w:r><w:t>B</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(address, "", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)))))) {
                var raster = new PDFRenderer(file).renderImage(0, 3);
                int first = raster.getWidth(), last = -1;
                for (int y = 0; y < raster.getHeight(); y++) for (int x = 0; x < raster.getWidth(); x++) {
                    int rgb = raster.getRGB(x, y);
                    if ((rgb >> 16 & 255) <= (rgb & 255) + 50) continue;
                    first = Math.min(first, x);
                    last = Math.max(last, x);
                }
                require(enabled ? Math.abs(first - 36) <= 1 && Math.abs(last - (raster.getWidth() - 37)) <= 1 : last < 0,
                        "两端对齐时整行下划线应遵守行尾开关并止于右边距 " + first + "/" + last);
                var y = positions(file, true);
                require(Math.abs(y.get("B") - y.get("A") - 24) < .2f, "填空线不得改变前后正文位置 " + y);
            }
            var doc = DocxDocument.open(docs.input("<w:p>" + tail + "</w:p>", "", rel("c", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8))));
            try (var file = docs.pdf(doc)) {
                var raster = new PDFRenderer(file).renderImage(0, 2);
                int from = raster.getHeight(), to = -1;
                for (int y = 0; y < raster.getHeight(); y++) {
                    for (int x = 0; x < raster.getWidth(); x++) {
                        int rgb = raster.getRGB(x, y);
                        if ((rgb >> 16 & 255) < (rgb & 255) + 50) continue;
                        from = Math.min(from, y);
                        to = y;
                    }
                }
                // 框高 84 磅，上下各留 3.6 磅。行尾的装饰在可写区域内结束。
                require(enabled ? Math.abs(from - 31) <= 2 && Math.abs(to - 184) <= 2 : to < 0,
                        "行尾空格的下划线超出竖排框，或未按设置显示 " + from + "/" + to);
            }
        }
        String field = """
                <w:p><w:sdt><w:sdtPr><w:tag w:val="Address"/><w:text/></w:sdtPr>
                  <w:sdtContent>%s</w:sdtContent></w:sdt></w:p>
                """.formatted(run.formatted(blanks));
        var form = DocxDocument.open(docs.input(field, "", "", Map.of())).withInteractiveForms();
        try (var file = docs.pdf(form)) {
            var fields = file.getDocumentCatalog().getAcroForm(null);
            require(fields != null && fields.getField("Address") instanceof PDTextField address
                    && !address.isReadOnly() && address.getValueAsString().isBlank(),
                    "行尾空白输入框被删除或不可填写");
        }
    }

    private void projectedText(String rect) throws IOException {
        String label = """
                <w:p xmlns:e="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="60"/><w:color w:val="0033BB"/>
                    <e:props3d e:extrusionH="127000"><e:extrusionClr><e:srgbClr e:val="FF0000"/></e:extrusionClr></e:props3d>
                  </w:rPr><w:t>HI</w:t></w:r>
                </w:p>
                """;
        for (var camera : List.of("perspectiveLeft", "perspectiveRight", "perspectiveFront", "")) {
            var scene = camera.isEmpty() ? "" : """
                    <a:scene3d><a:camera prst="%s"/><a:lightRig rig="threePt" dir="t"/></a:scene3d>
                    """.formatted(camera);
            String shape = rect.replace(para("A"), label).replace("126599", "FFFFFF")
                    .replace("</wps:bodyPr>", scene + "</wps:bodyPr>");
            try (var file = docs.pdf(DocxDocument.open(docs.input("<w:p>" + shape + "</w:p>", "", "", Map.of())))) {
                require(text(file, 1).equals("HI"), "投影不能丢失或重复文本");
                var image = new PDFRenderer(file).renderImage(0, 3);
                int red = 0, left = image.getWidth(), edge = image.getWidth();
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int rgb = image.getRGB(x, y);
                    int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
                    if (b > r + 55) left = Math.min(left, x);
                    if (r > Math.max(g, b) + 10) {
                        edge = Math.min(edge, x);
                        red++;
                    }
                }
                boolean side = camera.endsWith("Left") || camera.endsWith("Right");
                require(left < image.getWidth() && (side ? red > 60 && (edge < left) == camera.endsWith("Right") : red == 0),
                        "文字侧面应跟随文本框视角 " + camera + List.of(left, edge, red));
            }
        }
    }

    private java.awt.Rectangle headerWordArt(boolean fit, String attributes, String inset, int layer, int angle) throws IOException {
        String header = """
                <w:hdr xmlns:w="%s" xmlns:v="urn:schemas-microsoft-com:vml">
                  <w:p><w:r><w:pict><v:shapetype id="_x0000_t136"><v:textpath on="t" fitshape="%s"/></v:shapetype>
                    <v:shape type="#_x0000_t136" stroked="f" fillcolor="red"
                     style="position:absolute;width:100pt;height:40pt;rotation:%d;z-index:%d;
                            mso-position-horizontal:center;mso-position-horizontal-relative:margin;
                            mso-position-vertical:center;mso-position-vertical-relative:margin">
                      <v:textpath style="font-family:Calibri;font-size:1pt" string="H" %s/>%s
                    </v:shape>
                  </w:pict></w:r></w:p>
                </w:hdr>
                """.formatted(W, fit ? "t" : "f", angle, layer, attributes,
                inset.isEmpty() ? "" : "<v:textbox inset=\"" + inset + "\"/>");
        var doc = DocxDocument.open(docs.input("<w:p/>", "<w:headerReference w:type=\"default\" r:id=\"h\"/>",
                rel("h", "header", "header.xml"), Map.of("word/header.xml", header.getBytes(UTF_8))));
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0, 3);
            var box = new java.awt.Rectangle(-1, -1);
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y);
                if ((rgb >> 16 & 255) - (rgb & 255) > 80) box.add(x, y);
            }
            require(!box.isEmpty() && text(file, 1).equals("H"), "页眉艺术字丢失或文本重复");
            return box;
        }
    }

    private void drawingLanguages(String box) throws IOException {
        String defaults = """
                <a:lstStyle><a:lvl1pPr><a:defRPr lang="ur-PK" altLang="en-US">
                <a:latin typeface="Calibri"/><a:cs typeface="Tahoma"/></a:defRPr></a:lvl1pPr></a:lstStyle>""";
        String frame = box.substring(0, box.indexOf("<a:txBody>")) + """
                <a:txBody><a:bodyPr lIns="0" tIns="0" rIns="0" bIns="0"/>%s
                <a:p><a:pPr %s/><a:r><a:rPr %s/><a:t>%s</a:t></a:r></a:p>
                """ + box.substring(box.indexOf("</a:txBody>"));
        if (!docs.hasFont("Tahoma.ttf")
                || !docs.hasFont("Calibri.ttf")) return;
        // 同一图形 run 保留首尾的西文字体，中间的阿拉伯数字按 a:cs 与实际语言做地区选形。
        var outlines = new java.util.ArrayList<List<java.awt.geom.Area>>();
        for (String lang : List.of("", "fa-IR", "ur-IN")) {
            String attrs = lang.isEmpty() ? "" : "lang=\"" + lang + "\"";
            var doc = DocxDocument.open(docs.input(frame.formatted(defaults, "", attrs, "A۴۵۶۷B"), "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var names = characterFonts(file);
                require(text(file, 1).equals("A۴۵۶۷B") && names.get("A").contains("Calibri")
                        && names.get("۴").contains("Tahoma") && names.get("B").contains("Calibri"),
                        "图形文字的复杂字体不得覆盖相邻西文，原文应完整可复制 " + names);
                outlines.add(vectorOutlines(file));
            }
        }
        for (int i = 1; i <= 4; i++) {
            var urdu = Lists.first(outlines).get(i);
            boolean different = !HarfBuzz.version().isEmpty() && i != 2;
            require(!urdu.isEmpty() && urdu.equals(Lists.last(outlines).get(i))
                    && urdu.equals(outlines.get(1).get(i)) != different, "图形文字继承与地区选形错误 " + i);
        }
    }

    private void groupedTextBox() throws IOException {
        // 画布高 120 磅，版心只高 96 磅。Word 保留 150 磅的框宽和 6 磅的字距，链接覆盖整行。
        String scaled = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr><w:r><w:drawing>
                  <wp:inline><wp:extent cx="1905000" cy="1524000"/>
                    <a:graphic><a:graphicData>
                      <wpc:wpc xmlns:wpc="http://schemas.microsoft.com/office/word/2010/wordprocessingCanvas">
                        <wps:wsp xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
                          <wps:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1905000" cy="254000"/></a:xfrm>
                            <a:prstGeom prst="rect"/></wps:spPr>
                          <wps:txbx><w:txbxContent><w:p><w:bookmarkStart w:id="1" w:name="Mark"/>
                            <w:bookmarkEnd w:id="1"/><w:hyperlink w:anchor="Mark"><w:r><w:rPr>
                            <w:rFonts w:ascii="Courier New"/><w:sz w:val="20"/>
                          </w:rPr><w:t>ABCDEFGHIJKLMNOPQRSTUVWZ</w:t></w:r></w:hyperlink></w:p></w:txbxContent></wps:txbx>
                          <wps:bodyPr lIns="0" rIns="0" tIns="0" bIns="0"><a:noAutofit/></wps:bodyPr>
                        </wps:wsp>
                      </wpc:wpc>
                    </a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(scaled, "", "", Map.of())))) {
            var y = positions(file, true);
            var x = positions(file);
            var annotations = file.getPage(0).getAnnotations();
            require(file.getNumberOfPages() == 1 && y.get("A").equals(y.get("Z"))
                            && Math.abs(x.get("Z") - x.get("A") - 138) < .1f
                            && text(file, 1).equals("ABCDEFGHIJKLMNOPQRSTUVWZ")
                            && annotations.size() == 1 && Lists.first(annotations) instanceof PDAnnotationLink link
                            && link.getDestination() != null && Math.abs(link.getRectangle().getWidth() - 144) < .1f,
                    "超高行内画布应保留文字框、字号和内链矩形 " + x + y);
        }
        String letters = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml" xmlns:o="urn:schemas-microsoft-com:office:office">
                  <v:shapetype id="wave" o:spt="163" adj="10800"><v:textpath on="t" fitshape="t"/></v:shapetype>
                  <v:shape type="#wave" style="width:150pt;height:40pt" stroked="f" fillcolor="red" adj="%s">
                    <v:imagedata embosscolor="shadow add(51)"/>
                    <v:textpath style="font-family:Calibri;font-size:12pt" string="HHHHH&#10;"/>
                  </v:shape>
                </w:pict></w:r></w:p>
                """;
        for (String adj : List.of(",5400", "21600")) {
            var doc = DocxDocument.open(docs.input(letters.formatted(adj), "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var view = new PDFRenderer(file).renderImage(0, 2);
                var red = new java.awt.Rectangle(-1, -1);
                for (int y = 0; y < view.getHeight(); y++) for (int x = 0; x < view.getWidth(); x++)
                    if ((view.getRGB(x, y) & 255) < 128) red.add(x, y);
                require(text(file, 1).equals("HHHHH") && Math.abs(red.width - 300) < 4 && Math.abs(red.height - 80) < 5,
                        "仅有浮雕色的 imagedata 不能吞掉艺术字，字面须适配形框 " + red);
                int mid = 0;
                for (int y = red.y; y <= red.y + red.height; y++)
                    for (int x = red.x + 125; x < red.x + 175; x++)
                        if ((view.getRGB(x, y) & 255) < 128) mid = y - red.y;
                require(adj.startsWith(",") ? mid > 32 && mid < 51 : mid > 72, "艺术字调节点继承错误 " + mid);
            }
        }
        var bare = letters.formatted("").replace("#wave", "_x0000_t136").replace("&#10;", "");
        try (var file = docs.pdf(DocxDocument.open(docs.input(bare, "", "", Map.of())))) {
            require(text(file, 1).equals("HHHHH"), "旧格式省略 # 的内置艺术字仍需显示");
        }

        for (String type : List.of("136", "144")) {
            var curve = bare.replace("_x0000_t136", "#_x0000_t" + type).replace(
                    "<v:imagedata embosscolor=\"shadow add(51)\"/>",
                    "<v:path textpathok=\"t\" v=\"m0,0l21600,0,21600,21600,0,21600xe\"/>");
            var art = DocxDocument.open(docs.input(curve, "", "", Map.of()));
            try (var file = docs.pdf(art)) {
                require(text(file, 1).equals("HHHHH"),
                        "子路径不能吞掉或重复绘制预设艺术字 " + type);
            }
        }
        // 直线和弧形艺术字均沿视觉顺序放置已塑形的字簇，数字仍从左到右。
        var arabicArt = bare.replace("font-family:Calibri", "font-family:Times New Roman");
        for (String type : List.of("136", "144")) {
            var mixed = arabicArt.replace("_x0000_t136", "#_x0000_t" + type).replace("HHHHH", "A12 ببت Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(mixed, "", "", Map.of())))) {
                var x = positions(file);
                require(text(file, 1).equals("A12ببتZ") && x.get("A") < x.get("1") && x.get("1") < x.get("2")
                                && x.get("2") < x.get("ت") && x.get("ت") < x.get("ب") && x.get("ب") < x.get("Z"),
                        "艺术字的双向顺序或读回错误 " + type + x);
            }
        }
        var connected = arabicArt.replace("HHHHH", "ببت");
        var broken = arabicArt.replace("HHHHH", "ب\u200cب\u200cت");
        try (var joined = docs.pdf(DocxDocument.open(docs.input(connected, "", "", Map.of())));
             var separate = docs.pdf(DocxDocument.open(docs.input(broken, "", "", Map.of())))) {
            require(text(joined, 1).equals("ببت") && positions(joined).get("ب") > positions(separate).get("ب\u200c"),
                    "艺术字应区分连写和显式断连 " + positions(joined) + positions(separate));
        }
        var outer = headerWordArt(true, "fitshape=\"f\"", "", -1, 0);
        var fit = headerWordArt(true, "", "", -1, 0);
        var inset = headerWordArt(true, "", "4pt,2pt,10pt,6pt", -1, 0);
        var turn = headerWordArt(false, "fitshape=\"true\"", "", -1, 90);
        require(outer.equals(headerWordArt(true, "trim=\"t\"", "", -1, 0))
                && fit.equals(headerWordArt(true, "trim=\"f\"", "", -1, 0)), "trim 生效时字面应填充形框");
        require(outer.equals(headerWordArt(true, "", "0,0,0,0", -1, 0))
                && outer.equals(headerWordArt(true, "", "", 1, 0)), "前景和显式零内缩应保留原形框");
        require(Math.abs(fit.width / 3f - 85.6) < 1 && Math.abs(fit.height / 3f - 32.8) < 1
                && Math.abs(fit.getCenterX() - outer.getCenterX()) < 2 && Math.abs(fit.getCenterY() - outer.getCenterY()) < 2
                && Math.abs(turn.width - fit.height) <= 2 && Math.abs(turn.height - fit.width) <= 2,
                "页眉水印应在内边距中缩放，旋转仍绕外框中心 " + List.of(outer, fit, turn));
        require(Math.abs(inset.x - outer.x - 12) <= 2 && Math.abs(inset.y - outer.y - 6) <= 2
                && Math.abs(inset.width / 3f - 86) < 1 && Math.abs(inset.height / 3f - 32) < 1,
                "页眉水印不应重复扣除显式边距 " + inset);
        String matrix = """
                <a:xfrm><a:off x="0" y="0"/><a:ext cx="1016000" cy="889000"/></a:xfrm>
                """;
        String rect = rectangle("<wp:wrapNone/>", 80, 70, 0)
                .replace("<wps:wsp>", "<wpg:wgp xmlns:wpg=\"http://schemas.microsoft.com/office/word/2010/wordprocessingGroup\">"
                        + "<wpg:grpSpPr>" + matrix + "</wpg:grpSpPr><wps:wsp>")
                .replace("<wps:spPr>", "<wps:spPr>" + matrix)
                .replace("</wps:wsp>", """
                        <wps:txbx><w:txbxContent>%s</w:txbxContent></wps:txbx>
                        <wps:bodyPr><a:spAutoFit/></wps:bodyPr></wps:wsp></wpg:wgp>
                        """.formatted(para("A")));
        projectedText(rect);
        String artBox = rect.replace(para("A"), para("OZ"))
                .replace("<a:solidFill><a:srgbClr val=\"126599\"/></a:solidFill>", "<a:noFill/>")
                .replace("<a:spAutoFit/>", "<a:prstTxWarp prst=\"%s\"/><a:noAutofit/>");
        int plain = 0;
        for (var warp : List.of("textPlain", "textWave2", "textArchUp", "textNoShape", "unknown")) {
            var doc = DocxDocument.open(docs.input("<w:p>" + artBox.formatted(warp) + "</w:p>", "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var view = new PDFRenderer(file).renderImage(0, 2);
                int ink = 0;
                for (int y = 0; y < view.getHeight(); y++) for (int x = 0; x < view.getWidth(); x++)
                    if ((view.getRGB(x, y) & 255) < 128) ink++;
                require(ink > 10 && text(file, 1).equals("OZ"), "艺术字轮廓或原文丢失 " + warp);
                if (warp.equals("textPlain")) plain = ink;
                require(switch (warp) {
                    case "textPlain" -> ink > 1800;
                    case "textWave2" -> ink > 800 && ink != plain;
                    default -> ink < plain / 2;
                }, "文字未按变形类型使用框内空间 " + warp);
            }
        }
        String mirrorBox = artBox.formatted("textPlain").replace(para("OZ"), """
                <w:p><w:r><w:rPr xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml">
                <w14:reflection w14:blurRad="6350" w14:stA="65000" w14:endA="0" w14:endPos="72000"
                  w14:dist="25400" w14:dir="5400000" w14:fadeDir="5400000" w14:sx="100000" w14:sy="-100000"/>
                </w:rPr><w:t>OZ</w:t></w:r></w:p>
                """);
        var mirrored = DocxDocument.open(docs.input("<w:p>" + mirrorBox + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(mirrored)) {
            require(text(file, 1).equals("OZ"), "艺术字倒影不应重复 PDF 可选文本");
        }
        String canvas = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr><w:r><w:drawing><wp:inline><wp:extent cx="1270000" cy="508000"/>
                  <a:graphic><a:graphicData><lc:lockedCanvas xmlns:lc="http://schemas.openxmlformats.org/drawingml/2006/lockedCanvas">
                    <a:grpSpPr><a:xfrm><a:ext cx="0" cy="0"/><a:chExt cx="0" cy="0"/></a:xfrm></a:grpSpPr>
                    <a:grpSp><a:grpSpPr><a:xfrm><a:ext cx="2540000" cy="1270000"/><a:chExt cx="2540000" cy="1270000"/></a:xfrm></a:grpSpPr>
                      <a:sp><a:spPr><a:xfrm rot="5400000"><a:off x="508000" y="254000"/><a:ext cx="254000" cy="508000"/></a:xfrm>
                      <a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="284678"/></a:solidFill></a:spPr></a:sp>
                    </a:grpSp>
                  </lc:lockedCanvas></a:graphicData></a:graphic>
                </wp:inline></w:drawing></w:r></w:p>
                """;
        var locked = DocxDocument.open(docs.input(canvas, "", "", Map.of()));
        try (var file = docs.pdf(locked)) {
            var page = new PDFRenderer(file).renderImage(0);
            int pixels = 0;
            for (int y = 0; y < page.getHeight(); y++) for (int x = 0; x < page.getWidth(); x++) {
                if ((page.getRGB(x, y) & 0xffffff) == 0x284678) pixels++;
            }
            require(pixels > 3700 && pixels <= 4000, "锁定画布未按旋转后的实际外框缩放 " + pixels);
        }
        String row = """
                <a:p><a:pPr marL="165100" indent="-165100"><a:lnSpc><a:spcPct val="120000"/></a:lnSpc>
                <a:buFont typeface="Wingdings"/><a:buAutoNum type="arabicPeriod" startAt="3"/></a:pPr>
                <a:r><a:rPr sz="2000"><a:latin typeface="Arial"/></a:rPr><a:t>%s</a:t></a:r></a:p>
                """;
        String list = canvas.substring(0, canvas.indexOf("<a:grpSp>")) + """
                <a:sp><a:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1270000" cy="508000"/></a:xfrm>
                <a:prstGeom prst="rect"/><a:noFill/></a:spPr><a:txSp><a:txBody>
                <a:bodyPr lIns="0" tIns="0" bIns="0" rIns="0" numCol="2" spcCol="127000">
                <a:normAutofit fontScale="50000" lnSpcReduction="20000"/></a:bodyPr>
                """ + row.formatted("A") + row.formatted("B") + row.formatted("C") + row.formatted("D")
                + "</a:txBody><a:useSpRect/></a:txSp></a:sp>" + canvas.substring(canvas.indexOf("</lc:lockedCanvas>"));
        drawingLanguages(list);
        for (boolean rtl : new boolean[]{false, true}) {
            var doc = DocxDocument.open(docs.input(rtl ? list.replace("numCol=", "rtlCol=\"1\" numCol=") : list, "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(fontSizes(file).get("A") - 10) < .1f && text(file, 1).contains("6."),
                        "锁定画布按明确给出的比例缩小正文，重复的起始值应续编 " + text(file, 1));
                require(Math.abs(x.get("D") - x.get("A") - (rtl ? -55 : 55)) < .4f
                                && Math.abs(y.get("D") - y.get("A")) < .4f
                                && Math.abs(y.get("B") - y.get("A") - 11.5) < 1,
                        "锁定画布应按内框栏距和行距续排，末行应可见 " + x + " " + y);
            }
        }
        String more = row.formatted("E") + row.formatted("F") + row.formatted("G") + row.formatted("H");
        var packed = DocxDocument.open(docs.input(list.replace("</a:txBody>", more + "</a:txBody>"), "", "", Map.of()));
        try (var file = docs.pdf(packed)) {
            var x = positions(file);
            var y = positions(file, true);
            float height = y.get("H") - y.get("A");
            require(Math.abs(x.get("E") - x.get("A") - 55) < .4f && Math.abs(y.get("E") - y.get("A")) < .4f
                            && height > 27 && height < 33 && text(file, 1).contains("10."),
                    "给定字号比例仍放不下时，按框缩放应让最后一行可见 " + x + " " + y);
        }
        String reflected = rect.replace("<wpg:grpSpPr>" + matrix,
                        "<wpg:grpSpPr>" + matrix.replace("<a:xfrm>", "<a:xfrm flipV=\"1\">"))
                .replace("<wps:spPr>" + matrix, "<wps:spPr>" + matrix.replace("889000", "254000"))
                .replace("spAutoFit", "noAutofit");
        try (var file = docs.pdf(DocxDocument.open(docs.input("<w:p>" + reflected + "</w:p>", "", "", Map.of())))) {
            var page = new PDFRenderer(file).renderImage(0);
            require((page.getRGB(65, 22) & 0xffffff) == 0xffffff && (page.getRGB(65, 72) & 0xffffff) == 0x126599
                    && text(file, 1).equals("A"), "垂直翻转的组合应移动文字框且文字只出现一次");
        }
        for (boolean automatic : new boolean[]{true, false}) {
            String xml = automatic ? rect : rect.replace("spAutoFit", "noAutofit");
            var doc = DocxDocument.open(docs.input("<w:p>" + xml + "</w:p>", "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var img = new PDFRenderer(file).renderImage(0, 2);
                require(text(file, 1).equals("A") && (img.getRGB(120, 51) & 0xffffff) == 0x126599
                        && (img.getRGB(120, 78) & 0xffffff) == (automatic ? 0xffffff : 0x126599),
                        "组合内文字框未按设定自适应，或影响固定尺寸的框");
            }
        }
    }
}

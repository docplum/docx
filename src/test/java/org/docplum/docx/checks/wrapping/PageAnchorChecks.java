package org.docplum.docx.checks.wrapping;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.rejects;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.characterFonts;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.paragraphLines;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 浮图跨页、页脚空间、折行锚点与冲突解除。 */
public record PageAnchorChecks(DocxFixtures docs) {
    public void run() throws IOException {
        wrappingAtPageEdges();
    }

    private void anchorsOnSplitLines() throws IOException {
        // 图恰在自动折行点。锚点跟随后面的文字，同页的段落相对坐标仍从段首算起。
        String tiny = rectangle("<wp:wrapNone/>", 8, 6, 0).replace(
                "<wp:posOffset>0</wp:posOffset></wp:positionH>", "<wp:posOffset>1270000</wp:posOffset></wp:positionH>");
        String start = "<w:p><w:pPr><w:widowControl w:val=\"0\"/><w:ind w:right=\"3480\"/></w:pPr>"
                + "<w:r><w:t>MMMMM</w:t></w:r>";
        String end = "<w:r><w:t>MM</w:t></w:r></w:p>";
        for (String ref : List.of("paragraph", "page")) {
            var body = para("X").repeat(7) + start + tiny.replace("relativeFrom=\"paragraph\"", "relativeFrom=\"" + ref + "\"") + end;
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var renderer = new PDFRenderer(file);
                int y = ref.equals("page") ? 2 : 14;
                require(file.getNumberOfPages() == 2 && text(file, 1).endsWith("MMMMM") && text(file, 2).equals("MM")
                                && (renderer.renderImage(0).getRGB(115, y == 2 ? 2 : 98) & 0xffffff) != 0x126599
                                && (renderer.renderImage(1).getRGB(115, y) & 0xffffff) == 0x126599,
                        "行间锚点应随断行进入下页 " + ref + " " + text(file, 1));
            }
        }
        try (var file = docs.pdf(DocxDocument.open(docs.modern(start + tiny + end)))) {
            var raster = new PDFRenderer(file).renderImage(0);
            require((raster.getRGB(115, 14) & 0xffffff) == 0x126599
                    && (raster.getRGB(115, 26) & 0xffffff) != 0x126599, "同页段落锚点被第二行推低");
        }
        String square = SQUARE_WRAP;
        // 同一段两图有各自的源位置。第二个锚点落到续页，第一图不得被重画，正文也不能整段移页。
        String header = paragraphLines("H", 1, "<w:spacing w:line=\"920\" w:lineRule=\"exact\"/>");
        String narrow = "<w:p><w:pPr><w:widowControl w:val=\"0\"/>"
                + "<w:spacing w:line=\"200\" w:lineRule=\"exact\"/></w:pPr>";
        String row = "<w:r><w:t>A</w:t><w:br/></w:r>";
        String icon = rectangle(square, 20, 20, 0).replace(
                "<wp:posOffset>0</wp:posOffset></wp:positionH>", "<wp:posOffset>2032000</wp:posOffset></wp:positionH>");
        String later = icon.replace("0</wp:posOffset></wp:positionV>", "571500</wp:posOffset></wp:positionV>");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(header + narrow + icon.replace("126599", "CC0000")
                + row.repeat(7) + later + row.repeat(2) + "<w:r><w:t>B</w:t></w:r></w:p>")))) {
            var renderer = new PDFRenderer(file);
            var first = renderer.renderImage(0);
            var second = renderer.renderImage(1);
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("HAAAAAAA") && text(file, 2).equals("AAB")
                            && (first.getRGB(179, 61) & 0xffffff) == 0xcc0000
                            && (second.getRGB(179, 16) & 0xffffff) != 0xcc0000
                            && (second.getRGB(179, 60) & 0xffffff) == 0x126599,
                    "侧绕图片与锚点所在行分离 " + text(file, 1) + "/" + text(file, 2));
        }
        // 硬分页前没有文字，但有一幅侧绕图。分页后同段的另一幅图不应把前图一起带走。
        String before = icon.replace("126599", "CC0000");
        String pageBreak = "<w:r><w:br w:type=\"page\"/></w:r>";
        for (String after : List.of("", later)) {
            var body = header + narrow + before + pageBreak + after + "<w:r><w:t>B</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var renderer = new PDFRenderer(file);
                var first = renderer.renderImage(0);
                var second = renderer.renderImage(1);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("H") && text(file, 2).equals("B")
                                && (first.getRGB(179, 61) & 0xffffff) == 0xcc0000
                                && (second.getRGB(179, 16) & 0xffffff) != 0xcc0000
                                && ((second.getRGB(179, 60) & 0xffffff) == 0x126599) == !after.isEmpty(),
                        "硬分页前后的侧绕图丢失或落入同一页");
            }
        }
        // 页相对坐标只决定页内落点。不能在上一段预放分页符后的图，也不能在新页再画一遍。
        String onPaper = icon.replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
        var previous = header + narrow + "<w:r><w:t>A</w:t></w:r>" + pageBreak;
        var tail = "<w:r><w:t>B</w:t></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(previous + onPaper + tail)))) {
            var renderer = new PDFRenderer(file);
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("HA") && text(file, 2).equals("B")
                            && (renderer.renderImage(0).getRGB(179, 6) & 0xffffff) != 0x126599
                            && (renderer.renderImage(1).getRGB(179, 6) & 0xffffff) == 0x126599,
                    "硬分页后的页相对图提前落在上一页");
        }
        // 同段分栏前只有断点时仍有段首原点。负行偏移按目标栏和兼容模式限制。
        for (boolean old : List.of(false, true)) {
            var settings = old ? new String(MODERN, UTF_8).replace("\"15\"", "\"12\"").getBytes(UTF_8) : MODERN;
            var config = Map.of("word/settings.xml", settings);
            var rels = rel("cfg", "settings", "settings.xml");
            var shifted = icon.replace("2032000", "889000").replace(
                    "0</wp:posOffset></wp:positionV>", "-190500</wp:posOffset></wp:positionV>");
            var body = header + narrow + "<w:r><w:br w:type=\"column\"/></w:r>" + shifted + tail;
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "<w:cols w:num=\"2\" w:space=\"320\"/>", rels, config)))) {
                var first = new PDFRenderer(file).renderImage(0);
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("HB")
                                && (first.getRGB(200, old ? 47 : 16) & 0xffffff) == 0x126599
                                && (first.getRGB(200, old ? 16 : 47) & 0xffffff) != 0x126599,
                        "空分栏符后的段落锚点原点错误，旧版 " + old);
            }
            var inline = icon.replace("relativeFrom=\"paragraph\"", "relativeFrom=\"line\"").replace(
                    "0</wp:posOffset></wp:positionV>", "-190500</wp:posOffset></wp:positionV>");
            try (var file = docs.pdf(DocxDocument.open(docs.input(previous + inline + tail, "", rels, config)))) {
                var second = new PDFRenderer(file).renderImage(1);
                require(file.getNumberOfPages() == 2 && text(file, 2).equals("B")
                                && ((second.getRGB(179, 6) & 0xffffff) == 0x126599) == old
                                && (second.getRGB(179, 16) & 0xffffff) == 0x126599,
                        "续页行相对图的负偏移限制错误，旧版 " + old);
            }
        }
        // 旧版保留同页段首，新版以续栏起点为准。两者均按新栏计算横坐标。
        for (boolean old : List.of(false, true)) {
            String shift = icon.replace("2032000", "889000").replace(
                    "0</wp:posOffset></wp:positionV>", "254000</wp:posOffset></wp:positionV>");
            String body = header + narrow + row.repeat(3) + "<w:r><w:t>A</w:t><w:br w:type=\"column\"/></w:r>"
                    + row.repeat(2) + shift + "<w:r><w:t>B</w:t></w:r></w:p>";
            byte[] settings = old ? new String(MODERN, UTF_8).replace("\"15\"", "\"12\"").getBytes(UTF_8) : MODERN;
            var source = docs.input(body, "<w:cols w:num=\"2\" w:space=\"320\"/>", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var first = new PDFRenderer(file).renderImage(0);
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("HAAAAAAB")
                                && (first.getRGB(200, old ? 81 : 35) & 0xffffff) == 0x126599
                                && (first.getRGB(200, old ? 35 : 81) & 0xffffff) != 0x126599
                                && (first.getRGB(86, 81) & 0xffffff) != 0x126599,
                        "跨栏图的段首或栏原点错误，旧版 " + old);
            }
        }
        String fixed = rectangle(square, 216, 80, 0).replace("relativeFrom=\"paragraph\"", "relativeFrom=\"margin\"");
        for (String body : List.of("<w:p/><w:p>" + fixed + "</w:p>",
                "<w:p>" + rectangle(square, 216, 88, 0) + tiny + "</w:p>")) {
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                require(file.getNumberOfPages() == 1
                        && (new PDFRenderer(file).renderImage(0).getRGB(45, 90) & 0xffffff) == 0x126599,
                        "独占版心的图不应被空锚点段挤到下一页");
            }
        }
        // 随段落的侧绕图阻止回排。下一幅通栏固定图必须换页，不能盖住前图和已排的正文。
        String side = rectangle(square, 24, 22, 14).replace("126599", "CC0000");
        String pair = para("A") + "<w:p>" + side + "<w:r><w:t>B</w:t></w:r></w:p><w:p>" + fixed + "</w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.modern(pair)))) {
            var renderer = new PDFRenderer(file);
            var first = renderer.renderImage(0);
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("AB")
                    && (first.getRGB(22, 44) & 0xffffff) == 0xcc0000
                    && (first.getRGB(150, 28) & 0xffffff) != 0x126599
                    && (renderer.renderImage(1).getRGB(150, 28) & 0xffffff) == 0x126599,
                    "固定通栏图盖住了侧绕图或已排正文");
        }
        // Word 允许无环绕外框越出纸面，框上部可见的签名仍和锚点处于同一页。
        for (int height : new int[]{30, 50}) {
            String box = rectangle("<wp:wrapNone/>", 80, height, 0).replace("</wps:wsp>",
                    "<wps:txbx><w:txbxContent>" + para("B") + "</w:txbxContent></wps:txbx><wps:bodyPr/></wps:wsp>");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(para("X").repeat(6) + "<w:p>" + box + "</w:p>")))) {
                require(file.getNumberOfPages() == 1 && text(file, 1).endsWith("B"),
                        "无环绕文本框的下缘不应把可见签名挤到新页 " + height);
            }
        }
        // Word 也把越出纸底的组合图留在本页。第二个节点可以在文本层存在但不可见。
        for (int offset : new int[]{18, 46}) {
            String node = """
                    <wps:wsp><wps:spPr><a:xfrm><a:off x="0" y="%d"/><a:ext cx="1016000" cy="254000"/></a:xfrm>
                    <a:prstGeom prst="rect"/></wps:spPr><wps:txbx><w:txbxContent>%s</w:txbxContent></wps:txbx>
                    <wps:bodyPr/></wps:wsp>
                    """;
            String group = """
                    <wpg:wgp xmlns:wpg="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup">
                    <wpg:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1016000" cy="889000"/>
                    <a:chOff x="0" y="0"/><a:chExt cx="1016000" cy="889000"/></a:xfrm></wpg:grpSpPr>%s%s</wpg:wgp>
                    """.formatted(node.formatted(0, para("A")), node.formatted(offset * 12700, para("B")));
            String drawing = rectangle("<wp:wrapNone/>", 80, 70, 0).replaceFirst("(?s)<wps:wsp>.*?</wps:wsp>", group);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(para("X").repeat(6) + "<w:p>" + drawing + "</w:p>")))) {
                require(file.getNumberOfPages() == 1 && text(file, 1).endsWith("AB"),
                        "无环绕流程图不应丢失文本或改变锚点所在页 " + offset);
            }
        }
    }

    private void backWrapAnchor() throws IOException {
        String square = SQUARE_WRAP;
        // 首段两行，段后 20 磅。旧版方形环绕须给末行留出这段距离，现代版只检查行框。
        // 两种模式的图形都仍以段后距之后为原点，负一缇越界与恰好相接应当分开。
        for (int mode : new int[]{14, 15}) for (int shift : new int[]{-401, -400, -1, 0}) {
            var settings = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + mode + "\"");
            String first = rectangle(square, 42, 63, 0);
            String second = rectangle(square, 80, 42, 1).replace("126599", "BB7744")
                    .replace(">12700</wp:posOffset>", ">" + shift * 635 + "</wp:posOffset>");
            String row = "<w:p><w:pPr><w:spacing w:line=\"300\" w:lineRule=\"exact\" w:after=\"%d\"/></w:pPr>";
            String body = row.formatted(400) + first + "<w:r><w:t>D</w:t><w:br/><w:t>A</w:t></w:r></w:p>"
                    + row.formatted(0) + second + "<w:r><w:t>B</w:t></w:r></w:p>";
            var source = docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE, STYLES);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                int left = mode == 14 ? 59 : 12;
                int top = 62 + Math.round(shift / 20f);
                boolean cut = shift < (mode == 14 ? 0 : -400);
                var image = new PDFRenderer(file).renderImage(0);
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("D") - 59) < .2
                                && Math.abs(x.get("A") - (cut ? left + 85 : 59)) < .2
                                && Math.abs(x.get("B") - (left + 85)) < .2
                                && (image.getRGB(left + 65, top + 2) & 0xffffff) == 0xbb7744
                                && (image.getRGB(left + 65, top - 2) & 0xffffff) != 0xbb7744,
                        "矩形环绕影响末行时首行与图框位置应保持不变 " + mode + " " + shift + " " + x);
            }
        }
        // 第二个图以第一段避让后的空位为基准，负一缇就须给上一行留出空间。
        // 一旦接纳，不得跟着挪动后的文字重复定位。
        for (int mode : new int[]{14, 15}) for (String axis : List.of("paragraph", "line")) {
            var settings = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + mode + "\"");
            for (int shift : new int[]{-180, -1, 0, 1}) {
                String a = rectangle(square, 42, 30, 0);
                String b = rectangle(square, 80, 42, 1).replace("paragraph", axis).replace("126599", "BB7744")
                        .replace(">12700</wp:posOffset>", ">" + shift * 635 + "</wp:posOffset>");
                String row = "<w:p><w:pPr><w:spacing w:line=\"300\" w:lineRule=\"exact\"/></w:pPr>";
                String body = row + a + "<w:r><w:t>A</w:t></w:r></w:p>" + row + b + "<w:r><w:t>B</w:t></w:r></w:p>";
                var source = docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE, STYLES);
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    var x = positions(file);
                    int left = mode == 14 ? 59 : 12;
                    var image = new PDFRenderer(file).renderImage(0);
                    require(file.getNumberOfPages() == 1 && Math.abs(x.get("A") - (shift < 0 ? left + 85 : 59)) < .2
                                    && Math.abs(x.get("B") - (left + 85)) < .2
                                    && (image.getRGB(left + 65, 45) & 0xffffff) == 0xbb7744,
                            "相邻图形未按实际回伸范围避让 " + mode + " " + axis + " " + shift + " " + x);
                }
            }
        }
        for (int room : new int[]{22, 32, 38, 44}) {
            // B 的图距上文 2 磅。即使图能留在本页，也要在回排后检查 B 的首行。
            String prefix = para("A").replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\"" + (84 - room) * 20
                    + "\" w:lineRule=\"exact\"/></w:pPr>") + para("P");
            String shape = rectangle(square, 216, 18, 0).replace("distR=\"63500\"", "distT=\"25400\" distB=\"25400\"");
            String body = prefix + para("B").replace("</w:p>", shape + "</w:p>") + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                boolean stays = room == 44;
                require(file.getNumberOfPages() == 2 && text(file, 1).equals(stays ? "APB" : "AP")
                                && text(file, 2).equals(stays ? "Z" : "BZ"),
                        "回排未按锚点首行分配正文 " + room);
                var renderer = new PDFRenderer(file);
                for (int i = 0; i < 2; i++) {
                    var raster = renderer.renderImage(i);
                    require(((raster.getRGB(26, i == 0 ? 109 - room : 13) & 0xffffff) == 0x126599) == (i == (stays ? 0 : 1)),
                            "环绕图未随首次排入的锚点换页，或在旧页重画 " + room);
                }
            }
        }

        // 同一栏底余量下，图放得下与只放得下文字是两种相反的分栏结果。
        String cols = "<w:cols w:num=\"2\" w:space=\"300\"/>";
        String topBottom = "<wp:wrapTopAndBottom/>";
        record Split(int room, String wrap, int above, int mode, boolean priorMoves,
                     boolean anchorMoves, boolean pictureMoves) {}
        for (var split : List.of(
                new Split(22, square, 2, 15, true, true, false),
                new Split(32, square, 2, 15, false, true, false),
                new Split(22, topBottom, 2, 15, true, true, false),
                new Split(32, topBottom, 2, 15, false, true, false),
                new Split(17, topBottom, 2, 15, false, false, true),
                new Split(17, topBottom, 0, 15, false, true, true),
                new Split(17, topBottom, 0, 14, false, true, false))) {
            String prefix = para("A").replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\"" + (84 - split.room()) * 20
                    + "\" w:lineRule=\"exact\"/></w:pPr>") + para("P");
            String shape = rectangle(split.wrap(), 98, 18, 0).replace("distR=\"63500\"",
                    "distT=\"" + split.above() * 12700 + "\" distB=\"25400\"");
            String body = prefix + para("B").replace("</w:p>", shape + "</w:p>") + para("Z");
            var option = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + split.mode() + "\"");
            var source = docs.input(body, cols, rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", option.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                var image = new PDFRenderer(file).renderImage(0);
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("P") - (split.priorMoves() ? 127.5f : 12)) < .1f
                                && Math.abs(x.get("B") - (split.anchorMoves() ? 127.5f : 12)) < .1f
                                && ((image.getRGB(26, 109 - split.room()) & 0xffffff) == 0x126599) != split.pictureMoves()
                                && ((image.getRGB(147, 13) & 0xffffff) == 0x126599) == split.pictureMoves(),
                        "跨栏回排的图、前文或锚点行位置错误 " + split + x);
            }
        }
    }

    private void alignedTextOrigins() throws IOException {
        for (int mode : new int[]{14, 15}) for (String axis : List.of("paragraph", "line")) {
            var settings = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + mode + "\"");
            String first = "<w:p><w:pPr><w:spacing w:line=\"720\" w:lineRule=\"exact\"/></w:pPr></w:p>";
            StringBuilder p = new StringBuilder(first).append("<w:p><w:pPr><w:spacing w:before=\"120\" w:after=\"80\" "
                    + "w:line=\"480\" w:lineRule=\"exact\"/></w:pPr>");
            int x = 0;
            for (var alignment : List.of("top", "center", "bottom", "")) {
                String box = rectangle("<wp:effectExtent t=\"63500\" b=\"12700\"/><wp:wrapNone/>", 36, 18, 1)
                        .replace("paragraph", axis).replaceFirst(">0</wp:posOffset>", ">" + x * 12700 + "</wp:posOffset>");
                String value = alignment.isEmpty() ? "<wp:posOffset>0</wp:posOffset>" : "<wp:align>" + alignment + "</wp:align>";
                p.append(box.replace("<wp:posOffset>12700</wp:posOffset>", value));
                x += 52;
            }
            p.append("</w:p>");
            var source = docs.input(p.toString(), "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE, STYLES);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var image = new PDFRenderer(file).renderImage(0);
                // 段首 y=48，行的对齐范围含 6 磅段前、24 磅行高、4 磅段后。旧版行锚以起点对齐。
                int[] expected = axis.equals("paragraph") ? new int[]{53, 53, 53, 48}
                        : mode == 14 ? new int[]{53, 41, 29, 48} : new int[]{53, 58, 63, 48};
                for (int i = 0; i < expected.length; i++) {
                    int left = 28 + i * 52;
                    int y = 0;
                    while (y < image.getHeight() && (image.getRGB(left, y) & 0xffffff) != 0x126599) y++;
                    require(y == expected[i], "图形对齐参照错误 " + axis + " " + mode + " " + i + " " + y);
                }
            }
        }
    }

    private void mixedAnchorLines() throws IOException {
        String square = rectangle(SQUARE_WRAP, 216, 30, 0);
        String note = rectangle("<wp:wrapNone/>", 15, 7, 1)
                .replace("<wp:anchor ", "<wp:anchor relativeHeight=\"248800300\" ").replace("126599", "b93216");
        String paper = PAGE.replace("w:h=\"2400\"", "w:h=\"2640\"").replace("w:bottom=\"240\"", "w:bottom=\"480\"");
        String row = note.replace("paragraph", "line").replace("b93216", "019935")
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>1270000");
        for (int version : new int[]{14, 15}) for (int bottom : new int[]{60, 109, 116}) {
            String obstacle = rectangle("<wp:wrapTopAndBottom/>", 216, bottom, 0).replace("paragraph", "page");
            String paragraph = "<w:p><w:pPr><w:spacing w:before=\"80\" w:line=\"240\" w:lineRule=\"exact\"/></w:pPr>"
                    + obstacle + square + note + row + "<w:r><w:t>A</w:t></w:r></w:p>";
            var setting = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + version + "\"");
            var doc = docs.input(paragraph, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", setting.getBytes(UTF_8)), paper, STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var raster = new PDFRenderer(file).renderImage(0);
                int y = Math.min(108, bottom);
                int base = version == 14 && bottom > 92 ? y : 12;
                int line = version == 15 ? y : base;
                var pos = positions(file, true);
                require(file.getNumberOfPages() == 1 && Math.abs(pos.get("A") - (y + 13.6f)) < .2
                                && (raster.getRGB(18, base + 4) & 0xffffff) == 0xb93216
                                && (raster.getRGB(118, line + 4) & 0xffffff) == 0x019935,
                        "段落锚、行锚和段前距的避让结算 " + version + " " + bottom + " " + pos);
            }
        }
        // 同行四图，下排在 XML 中先出现。上图距正文 8 磅，偏移 20 磅恰好留出一行。
        // 少一缇时只有下排随行移动，上排不重复计入自身的避让量。
        String full = "<wp:wrapTopAndBottom/>";
        String side = SQUARE_WRAP;
        String right = rectangle(full, 80, 80, 120).replace("paragraph", "line")
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>1270000");
        String left = rectangle(side, 80, 80, 120).replace("paragraph", "line");
        for (int delta : new int[]{-1, 0, 1}) {
            String up = right.replace("1524000", Integer.toString(254000 + delta * 635));
            String lower = left + right;
            String upper = left.replace("1524000", "228600") + up;
            String images = (lower + upper).replace("<wp:anchor ", "<wp:anchor distT=\"101600\" distB=\"101600\" ");
            String line = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"exact\"/></w:pPr>";
            String body = line + "<w:r><w:t>A</w:t></w:r></w:p>" + line + images + "<w:r><w:t>B</w:t></w:r></w:p>";
            var doc = docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE.replace("2400", "8000"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var pos = positions(file, true);
                var image = new PDFRenderer(file).renderImage(0);
                int shift = delta < 0 ? 108 : 0;
                int down = 24 + 120 + shift;
                require(file.getNumberOfPages() == 1 && Math.abs(pos.get("B") - pos.get("A") - 12 - shift) < .2
                                && (image.getRGB(30, 50) & 0xffffff) == 0x126599
                                && (image.getRGB(130, 50) & 0xffffff) == 0x126599
                                && (image.getRGB(30, down + 5) & 0xffffff) == 0x126599
                                && (image.getRGB(130, down + 5) & 0xffffff) == 0x126599,
                        "行相对图按本行避让后的起点定位 " + delta + " " + pos);
            }
        }
    }

    private void legacyCollisionEdge() throws IOException {
        String wrap = SQUARE_WRAP;
        String first = rectangle(wrap, 130, 60, 0).replace("<wp:anchor ", "<wp:anchor allowOverlap=\"0\" ");
        var settings = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"14\"");
        // 纸高 120 磅，前图占 12–72。允许借用页边距，放得下的后图会贴纸底，过高则不强拉回。
        for (int height : new int[]{42, 60, 126}) {
            String last = rectangle(wrap, 130, height, 0).replace("126599", "B93216");
            var source = docs.input("<w:p>" + first + last + "<w:r><w:t>A</w:t></w:r></w:p>",
                    "", rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", settings.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var image = new PDFRenderer(file).renderImage(0);
                int top = height == 60 ? 60 : 72;
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("A")
                                && (image.getRGB(26, top - 1) & 0xffffff) == 0x126599
                                && (image.getRGB(26, top) & 0xffffff) == 0xb93216,
                        "旧版浮图碰撞后的纸底限制错误 " + height);
            }
        }
        // 页脚限制普通文字行的可用高度。纯图段仍可将整张纸用作浮图的容纳区域。
        String footer = "<w:ftr xmlns:w=\"" + W + "\">" + para("Footer") + "</w:ftr>";
        String fig = rectangle(wrap, 216, 120, 0);
        var doc = docs.input("<w:p>" + fig + "</w:p>", "<w:footerReference w:type=\"default\" r:id=\"f\"/>",
                rel("cfg", "settings", "settings.xml") + rel("f", "footer", "footer.xml"),
                Map.of("word/settings.xml", settings.getBytes(UTF_8), "word/footer.xml", footer.getBytes(UTF_8)));
        try (var file = docs.pdf(DocxDocument.open(doc))) {
            var image = new PDFRenderer(file).renderImage(0);
            require(file.getNumberOfPages() == 1 && text(file, 1).contains("Footer")
                            && (image.getRGB(128, 2) & 0xffffff) == 0x126599
                            && (image.getRGB(128, 118) & 0xffffff) == 0x126599,
                    "纯图段应保留纸高内的浮图及页脚文字");
        }
    }

    private void inlineRowHeight() throws IOException {
        String inline = rectangle("", 132, 96, 0)
                .replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                .replace("</wp:anchor>", "</wp:inline>");
        String notes = "<w:footnotes xmlns:w=\"" + W + "\"><w:footnote w:id=\"1\">"
                + para("NOTE") + "</w:footnote></w:footnotes>";
        String footer = "<w:ftr xmlns:w=\"" + W + "\">" + para("F") + "</w:ftr>";
        var parts = Map.of("word/settings.xml", MODERN, "word/footer.xml", footer.getBytes(UTF_8),
                "word/footnotes.xml", notes.getBytes(UTF_8));
        for (boolean page : List.of(false, true)) {
            for (boolean note : List.of(false, true)) {
                String br = page ? "<w:br w:type=\"page\"/>" : "<w:br/>";
                String call = note ? "<w:footnoteReference w:id=\"1\"/>" : "";
                String body = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>"
                        + "<w:r><w:t>HEAD</w:t>" + br + "</w:r>" + inline
                        + "<w:r><w:t>CODE</w:t>" + call + "</w:r></w:p>" + para("END");
                var doc = DocxDocument.open(docs.input(body, "<w:footerReference w:type=\"default\" r:id=\"f\"/>",
                        rel("f", "footer", "footer.xml") + rel("n", "footnotes", "footnotes.xml")
                                + rel("s1", "settings", "settings.xml"), parts));
                try (var file = docs.pdf(doc)) {
                    String ink = text(file, 1) + text(file, 2) + text(file, 3);
                    var image = new PDFRenderer(file).renderImage(1);
                    require(file.getNumberOfPages() == 3 && text(file, 1).equals("HEADF")
                                    && text(file, 2).startsWith("CODE") && text(file, 3).contains("END")
                                    && ink.indexOf("CODE") == ink.lastIndexOf("CODE")
                                    && (image.getRGB(50, 101) & 0xffffff) == 0x126599
                                    && (image.getRGB(50, 109) & 0xffffff) != 0x126599,
                            "复量行内图时没有按本行的实收文字保留净空 " + page + " " + note + " " + ink);
                    require(text(file, 3).contains("NOTE") == note && ink.indexOf("NOTE") == ink.lastIndexOf("NOTE")
                                    && file.getPage(1).getAnnotations().stream().filter(a -> a instanceof PDAnnotationLink)
                                    .count() == (note ? 1 : 0), "行内图后的续注或引用未随行落页 " + ink);
                }
            }
        }
        String start = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>";
        String edge = "<w:footerReference w:type=\"default\" r:id=\"f\"/>";
        String links = rel("f", "footer", "footer.xml") + rel("s1", "settings", "settings.xml");
        String side = rectangle(SQUARE_WRAP, 18, 10, 0);
        String head = "<w:r><w:t>HEAD</w:t><w:br w:type=\"page\"/></w:r>";
        String code = "<w:r><w:t>CODE</w:t></w:r>";
        // 前一页的障碍在分页后失效。后一页的侧图只影响实际相交的行带。
        for (int pitch : new int[]{0, 250, 260}) {
            String grid = pitch == 0 ? "" : "<w:docGrid w:type=\"lines\" w:linePitch=\"" + pitch + "\"/>";
            String body = start + (pitch == 0 ? side : "") + head + inline + code + "</w:p>" + para("END");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, edge + grid, links, parts)))) {
                require(file.getNumberOfPages() == 3 && text(file, 1).equals("HEADF")
                                && text(file, 2).equals("CODEF") && text(file, 3).equals("ENDF")
                                && (new PDFRenderer(file).renderImage(1).getRGB(30, 90) & 0xffffff) == 0x126599,
                        "网格下余白或前页锚点影响了行内图重排 " + pitch);
            }
        }
        String cell = "<w:tbl><w:tblGrid><w:gridCol w:w=\"4320\"/></w:tblGrid>"
                + row("", start + inline + code + "</w:p>") + "</w:tbl>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(cell + para("END"), edge, links, parts)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("CODEF") && text(file, 2).equals("ENDF"),
                    "普通格内行内图也需为同行文字留下空间");
        }
        // 缩图后第二行较大的 i 才能回到本行。文字的下伸量随断点更新。
        String mixed = start + inline.replace("1676400", "2603500") + """
                <w:r><w:t xml:space="preserve">g </w:t></w:r><w:r><w:rPr><w:sz w:val="60"/></w:rPr>
                <w:t>i</w:t></w:r></w:p>""";
        try (var file = docs.pdf(DocxDocument.open(docs.input(mixed + para("END"), edge, links, parts)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("giF") && text(file, 2).equals("ENDF"),
                    "缩图改变断点后没有复核新增的大字");
        }
        String visible = "<w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr><w:r><w:t>FOOT</w:t></w:r></w:p>";
        String foot = "<w:ftr xmlns:w=\"" + W + "\"><w:p/>" + visible + "</w:ftr>";
        var spaced = Map.of("word/settings.xml", MODERN, "word/footer.xml", foot.getBytes(UTF_8));
        String frame = rectangle(SQUARE_WRAP, 216, 96, 0)
                .replace("<wp:anchor ", "<wp:anchor allowOverlap=\"1\" ");
        String anchored = "<w:p>" + frame + "</w:p>" + para("END");
        try (var file = docs.pdf(DocxDocument.open(docs.input(anchored, edge, links, spaced)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("FOOT") && text(file, 2).equals("ENDFOOT")
                            && (new PDFRenderer(file).renderImage(0).getRGB(30, 105) & 0xffffff) == 0x126599,
                    "浮图可以借用页脚文字前的真实空白");
        }
        // 同一图框增加 12 磅描边就会遮住页脚。即使没有显式效果边界，也不能越过文字。
        String stroke = "<a:ln w=\"152400\"><a:solidFill><a:srgbClr val=\"D13921\"/></a:solidFill></a:ln>";
        String outlined = anchored.replace("</wps:spPr>", stroke + "</wps:spPr>");
        rejects(() -> docs.pdf(DocxDocument.open(docs.input(outlined, edge, links, spaced))).close());
        // 没有空段时，图身恰好落在版心内。仅有描边的情况保留定位，但应继续提示页脚遮挡。
        var tight = Map.of("word/settings.xml", MODERN,
                "word/footer.xml", foot.replace("<w:p/>", "").getBytes(UTF_8));
        String peer = side.replace("<wp:anchor ", "<wp:anchor allowOverlap=\"1\" ")
                .replace("<wps:spPr>", "<wps:spPr><a:xfrm rot=\"1800000\"/>");
        for (String body : List.of(anchored, outlined, anchored.replace(frame, peer + frame),
                outlined.replace("<w:p>", "<w:p>" + peer))) {
            var doc = DocxDocument.open(docs.input(body, edge, links, tight));
            var result = doc.withLayoutFonts(docs.fonts()).writePdf(new ByteArrayOutputStream());
            require(result.pages() == 2 && result.warnings().stream().anyMatch(w -> w.contains("页脚")) == body.contains(stroke),
                    "空锚行应按图形外沿提示页脚遮挡 " + result.warnings());
        }
        // 描边会遮住 CODE 的 C，单查文字提取和页数发现不了。量外沿时不得重复计入声明的 6 磅。
        int right = 0;
        for (boolean declared : List.of(false, true)) {
            String graph = inline.replace("</wps:spPr>", stroke + "</wps:spPr>");
            if (declared) graph = graph.replace("<a:graphic>",
                    "<wp:effectExtent l=\"76200\" r=\"76200\" t=\"76200\" b=\"76200\"/><a:graphic>");
            String body = start + head + graph + code + "</w:p>" + para("END");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, edge, links, parts)))) {
                var image = new PDFRenderer(file).renderImage(1, 4);
                int last = 0, first = image.getWidth();
                for (int x = 0; x < image.getWidth(); x++) {
                    if ((image.getRGB(x, 60 * 4) & 0xffffff) == 0xd13921) last = x;
                    for (int y = 94 * 4; y < 108 * 4; y++) {
                        if ((image.getRGB(x, y) & 0xffffff) == 0) first = Math.min(first, x);
                    }
                }
                require(file.getNumberOfPages() == 3 && text(file, 2).equals("CODEF") && last > 0
                                && first > last && first < image.getWidth() && (!declared || last == right),
                        "行内图缩放时笔画与文字冲突或重复外扩 " + last + "/" + first);
                right = last;
            }
        }
    }

    private void drawingPageSpace() throws IOException {
        inlineRowHeight();
        // 首页无页眉，可排 96 磅。普通页的页眉占 24 磅，从 24 到 108 只剩 84 磅。
        // 自动换页和显式分页都必须使用到达页的整栏净高。
        String head = "<w:hdr xmlns:w=\"" + W + "\">" + para("H").repeat(2) + "</w:hdr>";
        String inline = rectangle("", 160, 96, 0)
                .replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                .replace("</wp:anchor>", "</wp:inline>");
        String auto = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/>";
        String br = "<w:r><w:br w:type=\"page\"/></w:r>";
        String footer = "<w:ftr xmlns:w=\"" + W + "\">" + para("F") + "</w:ftr>";
        String foot = "<w:footerReference w:type=\"default\" r:id=\"f\"/>";
        for (boolean explicit : List.of(false, true)) {
            String body = para("A") + auto + (explicit ? "<w:pageBreakBefore/>" : "")
                    + "</w:pPr>" + inline + "</w:p>" + para("B");
            String part = "<w:titlePg/><w:headerReference w:type=\"default\" r:id=\"h\"/>" + foot;
            var doc = DocxDocument.open(docs.input(body, part, rel("s1", "settings", "settings.xml")
                            + rel("h", "header", "header.xml") + rel("f", "footer", "footer.xml"),
                    Map.of("word/settings.xml", MODERN, "word/header.xml", head.getBytes(UTF_8),
                            "word/footer.xml", footer.getBytes(UTF_8))));
            try (var file = docs.pdf(doc)) {
                var image = new PDFRenderer(file).renderImage(1);
                require(file.getNumberOfPages() == 3 && text(file, 1).equals("A")
                                && text(file, 2).equals("HHF") && text(file, 3).contains("B")
                                && (image.getRGB(150, 104) & 0xffffff) == 0x126599
                                && (image.getRGB(154, 104) & 0xffffff) != 0x126599,
                        "页眉改变整栏净高后，图像比例、前后正文或分页错误 " + explicit);
            }
        }
        // 分页符不占墨迹，单独成行的图片可以借用空白下页边距。
        String over = inline.replace("cy=\"1219200\"", "cy=\"1270000\"");
        try (var file = docs.pdf(DocxDocument.open(docs.modern(auto + "</w:pPr>" + over + br + "</w:p>" + para("B"))))) {
            require(file.getNumberOfPages() == 2 && text(file, 2).equals("B")
                            && (new PDFRenderer(file).renderImage(0).getRGB(22, 110) & 0xffffff) == 0x126599,
                    "尾部分页符不应改变单幅图的可用高度");
        }
        // 没有字的页脚也可能有底纹或边线。尾部分页符不能让图像越过可见的页脚装饰。
        for (String decoration : List.of("", "<w:shd w:val=\"clear\" w:fill=\"FF0000\"/>",
                "<w:pBdr><w:top w:val=\"single\" w:sz=\"16\" w:color=\"FF0000\"/></w:pBdr>")) {
            String blank = "<w:ftr xmlns:w=\"" + W + "\"><w:p><w:pPr>" + decoration + "</w:pPr></w:p></w:ftr>";
            for (String end : List.of("", br)) {
                var source = docs.input(auto + "</w:pPr>" + over + end + "</w:p>" + para("B"), foot,
                        rel("s1", "settings", "settings.xml") + rel("f", "footer", "footer.xml"),
                        Map.of("word/settings.xml", MODERN, "word/footer.xml", blank.getBytes(UTF_8)));
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    var image = new PDFRenderer(file).renderImage(0);
                    require((image.getRGB(22, 102) & 0xffffff) == 0x126599
                                    && ((image.getRGB(22, 110) & 0xffffff) == 0x126599) == decoration.isEmpty()
                                    && file.getNumberOfPages() == 2 && text(file, 2).contains("B"),
                            "页脚装饰与单图借用下边距冲突 " + decoration + end);
                }
            }
        }
        // 页脚图和正文图分处左右两侧。上下环绕带下容得下一整行时避让，
        // 否则保住行内图和同行文字，后文从实际行底继续。
        record Row(int rise, int height, int top, float baseline, int pages) {}
        for (var row : List.of(new Row(6, 96, 12, 105.6f, 2), new Row(42, 80, 12, 92, 1), new Row(72, 30, 41, 71, 1))) {
            String stripe = rectangle("<wp:wrapTopAndBottom/>", 12, 5, -row.rise())
                    .replaceFirst("<wp:posOffset>0", "<wp:posOffset>2540000");
            String mark = """
                    <w:ftr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                           xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><w:p>%s</w:p></w:ftr>
                    """.formatted(W, stripe);
            String picture = inline.replace("1219200", Integer.toString(row.height() * 12700));
            String body = auto + "</w:pPr>" + picture + "<w:r><w:t>X</w:t></w:r></w:p>" + para("Y");
            var doc = docs.input(body, foot, rel("s1", "settings", "settings.xml") + rel("f", "footer", "footer.xml"),
                    Map.of("word/settings.xml", MODERN, "word/footer.xml", mark.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var image = new PDFRenderer(file).renderImage(0);
                boolean together = row.pages() == 1;
                require(file.getNumberOfPages() == row.pages()
                                && text(file, 1).equals(together ? "XY" : "X") && (together || text(file, 2).equals("Y"))
                                && (image.getRGB(24, row.top() + 1) & 0xffffff) == 0x126599
                                && (image.getRGB(24, row.top() - 1) & 0xffffff) != 0x126599
                                && (image.getRGB(215, 110 - row.rise()) & 0xffffff) == 0x126599
                                && Math.abs(positions(file, true).get("X") - row.baseline()) < .25,
                        "页脚避让后图文位置或分页错误 " + row
                                + "，实际字面 " + characterFonts(file) + "，实际基线 " + positions(file, true));
            }
        }

        // 页脚贴版心底边，锚点只有段标记。正偏移可收短一缇，但不能重新扣整行或改变图高。
        for (int delta : new int[]{-1, 0, 1}) {
            String anchored = rectangle(SQUARE_WRAP, 216, 90, 6)
                    .replace("76200</wp:posOffset>", (76200 + delta * 635) + "</wp:posOffset>");
            if (delta == 1)
                anchored = "<w:bookmarkStart w:id=\"1\" w:name=\"pic\"/>" + anchored + "<w:bookmarkEnd w:id=\"1\"/>";
            var doc = DocxDocument.open(docs.input("<w:p>" + anchored + "</w:p>" + para("B"), foot,
                    rel("s1", "settings", "settings.xml") + rel("f", "footer", "footer.xml"),
                    Map.of("word/settings.xml", MODERN, "word/footer.xml", footer.getBytes(UTF_8))));
            try (var file = docs.pdf(doc)) {
                var image = new PDFRenderer(file).renderImage(0);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("F") && text(file, 2).contains("B")
                                && (image.getRGB(50, 19) & 0xffffff) == 0x126599
                                && (image.getRGB(50, 107) & 0xffffff) == 0x126599
                                && (image.getRGB(50, 109) & 0xffffff) != 0x126599,
                        "只有锚点的首行错误挤占浮图的位置 " + delta);
            }
        }
    }

    private void wrappingAtPageEdges() throws IOException {
        drawingPageSpace();
        alignedTextOrigins();
        legacyCollisionEdge();
        mixedAnchorLines();
        anchorsOnSplitLines();
        backWrapAnchor();
        // 段落锚点下缘进入下页边距时，旧版允许伸入并贴纸底，新版随锚点换页。
        for (var kind : new String[]{SQUARE_WRAP, "<wp:wrapTopAndBottom/>"}) {
            // 版心高 96 pt。图底恰好压线时，避让距离只把锚点首行推到版心底部。
            // 多一缇时，只有相对文字定位的对象保留行的原点。下一段应恰好在下一页出现一次。
            for (var axis : List.of("paragraph", "margin")) {
                for (int delta : new int[]{-1, 0, 1}) {
                    String frame = rectangle(kind, 216, 96, 0).replace("paragraph", axis)
                            .replace("cy=\"1219200\"", "cy=\"" + (1219200 + delta * 635) + "\"")
                            .replace("<wp:anchor ", "<wp:anchor distB=\"38100\" ");
                    // 空锚点也受同一边界约束。浮图只出现一次，后文须避开整块投影。
                    try (var file = docs.pdf(DocxDocument.open(docs.modern("<w:p>" + frame + "</w:p>" + para("B"))))) {
                        var renderer = new PDFRenderer(file);
                        require(file.getNumberOfPages() == 2 && text(file, 1).isEmpty() && text(file, 2).equals("B")
                                        && (renderer.renderImage(0).getRGB(128, 106) & 0xffffff) == 0x126599
                                        && (renderer.renderImage(1).getRGB(128, 106) & 0xffffff) != 0x126599,
                                "空锚点重复计入环绕高度或未保留投影 " + kind + " " + axis + " " + delta);
                    }
                    if (axis.equals("paragraph") && kind.contains("wrapSquare")) {
                        // 图底可以进空白下页边距。纸面边缘按图形实体判断，不能把环绕外距算进去。
                        String edge = "<w:p>" + frame.replace("cy=\"" + (1219200 + delta * 635),
                                "cy=\"" + (1371600 + delta * 635)) + "</w:p>" + para("B");
                        if (delta > 0) {
                            rejects(() -> docs.pdf(DocxDocument.open(docs.modern(edge))).close());
                        } else {
                            try (var file = docs.pdf(DocxDocument.open(docs.modern(edge)))) {
                                require(file.getNumberOfPages() == 2 && text(file, 2).equals("B")
                                                && (new PDFRenderer(file).renderImage(0).getRGB(128, 119) & 0xffffff) == 0x126599,
                                        "图底贴纸边时应保留图形及其环绕距离 " + delta);
                            }
                        }
                    }
                    String body = "<w:p>" + frame + "<w:r><w:t>A</w:t></w:r></w:p>" + para("B");
                    try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                        var pos = positions(file, true, 1);
                        float expected = delta > 0 && axis.equals("paragraph") ? 21.6f : 117.6f;
                        require(file.getNumberOfPages() == 2 && text(file, 1).equals("A") && text(file, 2).equals("B")
                                        && Math.abs(pos.get("A") - expected) < .1f,
                                "图底和环绕底边不可混用 " + kind + " " + axis + " " + delta + " " + pos);
                    }
                }
            }
            // 正文和图形都放得下时，Word 收短正偏移，将图形贴在版心底边。
            String offset = para("A").repeat(6) + "<w:p><w:r><w:t>B</w:t></w:r>"
                    + rectangle(kind, 30, 10, 80) + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(offset)))) {
                var raster = new PDFRenderer(file).renderImage(0);
                require(file.getNumberOfPages() == 1 && text(file, 1).endsWith("B")
                                && (raster.getRGB(26, 97) & 0xffffff) != 0x126599
                                && (raster.getRGB(26, 98) & 0xffffff) == 0x126599
                                && (raster.getRGB(26, 107) & 0xffffff) == 0x126599
                                && (raster.getRGB(26, 108) & 0xffffff) != 0x126599,
                        "段落浮图的正偏移未按版心余量收短 " + kind);
            }
            var anchored = para("A").repeat(6) + "<w:p>" + rectangle(kind, 30, 24, 20)
                    + "<w:r><w:t>B</w:t></w:r></w:p>";
            for (int version : new int[]{14, 15}) {
                var option = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + version + "\"");
                var source = docs.input(anchored, "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", option.getBytes(UTF_8)));
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    int end = version == 14 ? 1 : 2;
                    require(file.getNumberOfPages() == end && text(file, end).endsWith("B"),
                            "段落浮图与锚点分页有误 " + version + " " + kind);
                    var raster = new PDFRenderer(file).renderImage(end - 1);
                    int top = version == 14 ? 96 : 32;
                    require((raster.getRGB(26, top + 1) & 0xffffff) == 0x126599
                                    && (raster.getRGB(26, top - 1) & 0xffffff) != 0x126599,
                            "段落浮图贴边位置有误 " + version + " " + kind);
                }
            }
        }

        // 两侧环绕图任一张不允许重叠时，先向右，再向左，均放不下则下移并随锚点分页。
        String square = SQUARE_WRAP;
        // 收短正偏移后，文字行、段后距和浮图仍须放得下。段后距多一磅便得换页。
        for (int after : new int[]{8, 9}) {
            String body = para("A").repeat(5) + "<w:p><w:pPr><w:spacing w:after=\"" + after * 20
                    + "\"/></w:pPr>" + rectangle(square, 46, 16, 24) + "<w:r><w:t>B</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                int last = after == 8 ? 1 : 2;
                require(file.getNumberOfPages() == last && text(file, last).endsWith("B"),
                        "浮图向上收回时未保留段后距 " + after);
            }
        }

        record Placement(int width, boolean allowFirst, boolean allowNext, int x, int page) {}
        for (var placement : List.of(new Placement(48, true, true, 112, 1), new Placement(56, false, true, 180, 1),
                new Placement(80, true, false, 20, 1), new Placement(112, true, false, 112, 2))) {
            String first = rectangle(square, 80, 40, 24).replace("<wp:posOffset>0", "<wp:posOffset>1117600")
                    .replace("wp:anchor dist", "wp:anchor allowOverlap=\"" + placement.allowFirst() + "\" dist");
            String next = rectangle(square, placement.width(), 40, 24).replace("<wp:posOffset>0", "<wp:posOffset>1270000")
                    .replace("wp:anchor dist", "wp:anchor allowOverlap=\"" + placement.allowNext() + "\" dist")
                    .replace("126599", "CC3311");
            String body = "<w:p>" + first + "<w:r><w:t>A</w:t></w:r></w:p><w:p>" + next
                    + "<w:r><w:t>B</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                int last = placement.page();
                require(file.getNumberOfPages() == last && text(file, last).endsWith("B"), "避让后的锚点分页 " + placement);
                var p = new PDFRenderer(file).renderImage(last - 1);
                int x = placement.x();
                require((p.getRGB(x, 55) & 0xffffff) == 0xcc3311 && (p.getRGB(x - 1, 55) & 0xffffff) != 0xcc3311,
                        "避让浮图应按纸面范围定位 " + placement);
            }
        }

        // 标题与下段同页时，下一行放得下而随行浮图放不下，也不能把标题留在页尾。
        for (boolean keep : new boolean[]{false, true}) {
            String heading = "<w:p><w:pPr><w:keepNext w:val=\"" + keep + "\"/></w:pPr><w:r><w:t>H</w:t></w:r></w:p>";
            String body = para("A").repeat(5) + heading + "<w:p>" + rectangle(square, 40, 36, -1)
                    + "<w:r><w:t>B</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                require(file.getNumberOfPages() == 2 && text(file, keep ? 2 : 1).contains("H")
                                && text(file, 2).endsWith("B"),
                        "标题与下段浮图的分页 keepNext=" + keep);
            }
        }

        // 通栏答题框向上收回后容不下问题，题目和框须一起移到下页。
        var answer = rectangle(SQUARE_WRAP, 216, 48, 16);
        var task = para("A").repeat(6) + "<w:p>" + answer + "<w:r><w:t>B</w:t></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(task, "", "", Map.of())))) {
            require(file.getNumberOfPages() == 2 && text(file, 2).endsWith("B"), "答题框题目没有移到下一页");
            var renderer = new PDFRenderer(file);
            require((renderer.renderImage(0).getRGB(32, 90) & 0xffffff) != 0x126599
                            && (renderer.renderImage(1).getRGB(32, 40) & 0xffffff) == 0x126599,
                    "答题框脱离题目提前落到上一页");
        }

        // 页脚文字仍可选，后景图完整留在纸内并盖住页脚。
        var badge = rectangle(SQUARE_WRAP, 60, 12, 96)
                .replace("<wp:anchor ", "<wp:anchor behindDoc=\"1\" ")
                .replace("<wp:posOffset>0", "<wp:posOffset>-609600");
        String footer = "<w:ftr xmlns:w=\"" + W + "\">" + para("H") + "</w:ftr>";
        var doc = DocxDocument.open(docs.input("<w:p>" + badge + "</w:p>",
                "<w:footerReference w:type=\"default\" r:id=\"f\"/>", rel("f", "footer", "footer.xml"),
                Map.of("word/footer.xml", footer.getBytes(UTF_8))));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).contains("H"), "被正文图遮住的页脚文字仍须保留");
            var image = new PDFRenderer(file).renderImage(0);
            for (int y = 109; y < 119; y++) for (int x = 2; x < 58; x++)
                require((image.getRGB(x, y) & 0xffffff) == 0x126599, "正文环绕图越出纸边或被页脚覆盖");
        }
    }
}

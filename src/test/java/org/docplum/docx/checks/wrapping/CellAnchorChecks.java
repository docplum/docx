package org.docplum.docx.checks.wrapping;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.image.PictureRegion;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;

/** 单元格内绘图、合并、拆格和超链接。 */
public record CellAnchorChecks(DocxFixtures docs) {
    public void run() throws IOException {
        anchoredCell();
    }

    private void wrappedCellPage(BufferedImage swatch) throws IOException {
        // 前一页能放下锚点行，放不下 34 磅偏移后的 122 磅高图片。没有环绕的悬浮图不占用正文。
        String page = """
                <w:pgSz w:w="7040" w:h="8240"/>
                <w:pgMar w:top="720" w:bottom="720" w:left="720" w:right="720"/>
                """;
        String line = """
                <w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="360" w:lineRule="exact"/></w:pPr>
                %s<w:r><w:t>%s</w:t></w:r></w:p>
                """;
        String picture = """
                <w:r><w:drawing><wp:anchor layoutInCell="1">
                  <wp:positionH relativeFrom="column"><wp:posOffset>101600</wp:posOffset></wp:positionH>
                  <wp:positionV relativeFrom="paragraph"><wp:posOffset>431800</wp:posOffset></wp:positionV>
                  <wp:extent cx="1193800" cy="1549400"/>%s
                  <a:graphic><a:graphicData><pic:pic><pic:blipFill><a:blip r:embed="img"/></pic:blipFill>
                    <pic:spPr/></pic:pic></a:graphicData></a:graphic>
                </wp:anchor></w:drawing></w:r>
                """;
        String start = line.formatted("", "start")
                + "<w:tbl><w:tblPr><w:tblLayout w:type=\"fixed\"/></w:tblPr>"
                + "<w:tblGrid><w:gridCol w:w=\"5400\"/></w:tblGrid><w:tr><w:tc>";
        String end = "</w:tc></w:tr></w:tbl>" + line.formatted("", "end");
        var parts = Map.of("word/media/icon.png", PictureRegion.png(swatch).bytes());
        String link = rel("img", "image", "media/icon.png");
        for (String wrap : List.of("<wp:wrapTopAndBottom/>", SQUARE_WRAP, "<wp:wrapNone/>")) {
            boolean move = !wrap.equals("<wp:wrapNone/>");
            String body = start + line.formatted("", "first").repeat(12) + line.formatted(picture.formatted(wrap), "marker")
                    + line.formatted("", "tail").repeat(4) + end;
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", link, parts, page, STYLES)))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).contains("first".repeat(12))
                        && text(file, 1).contains("marker") != move
                        && text(file, 2).contains("marker") == move && text(file, 2).endsWith("end"),
                        "表内环绕图片应随锚点分页 " + wrap);
                var renderer = new PDFRenderer(file);
                require(((renderer.renderImage(0, 1).getRGB(60, 350) & 0xffffff) == 0xff0000) != move
                        && ((renderer.renderImage(1, 1).getRGB(60, 188) & 0xffffff) == 0xff0000) == move,
                        "表内浮图底部应留在锚点所在页，非环绕浮图不挤开正文 " + wrap);
            }
        }
        // 只有环绕图的末段可忽略结束标记。保留图高、同段正文和显式关闭时的空行。
        var modern = Map.of("word/media/icon.png", parts.get("word/media/icon.png"), "word/settings.xml", MODERN);
        String links = link + rel("c", "settings", "settings.xml");
        // 内容区高 340 磅，正文栏底 376 磅。整图 122 磅，正偏移刚好放下或多出一缇。
        // 新版超界时锚行留页，后文续片。两种模式都只绘制一次，原图不可缩放。
        for (boolean legacy : List.of(false, true)) for (int dy : List.of(4359, 4360, 4361)) {
            var setup = legacy ? new String(MODERN, UTF_8).replace("15", "12").getBytes(UTF_8) : MODERN;
            var entries = Map.of("word/media/icon.png", parts.get("word/media/icon.png"), "word/settings.xml", setup);
            String object = picture.formatted("<wp:wrapSquare wrapText='bothSides'/>")
                    .replace("paragraph", "page").replace("431800", Integer.toString(635 * dy));
            if (dy == 4360) object = object.replace("layoutInCell=", "distB='25400' layoutInCell=");
            String table = start.substring(start.indexOf("<w:tbl>")) + line.formatted(object, "A")
                    + line.formatted("", "B") + end;
            try (var file = docs.pdf(DocxDocument.open(docs.input(table, "", links, entries, page, STYLES)))) {
                boolean split = !legacy && dy > 4360;
                var renderer = new PDFRenderer(file);
                var first = renderer.renderImage(0);
                require(file.getNumberOfPages() == 2 && text(file, 1).equals(split ? "A" : "AB")
                                && text(file, 2).equals(split ? "Bend" : "end")
                                && first.getRGB(60, 255) == 0xffff0000 && first.getRGB(60, 375) == 0xffff0000
                                && first.getRGB(60, 377) == -1 && renderer.renderImage(1).getRGB(60, 255) == -1,
                        "格内浮图的栏底、锚行和续文 " + legacy + "/" + dy + " " + text(file, 1) + "/" + text(file, 2));
            }
        }
        // 续段清空上一张图的避让，不得把图的伸出量当成段后距扣掉下一段的一缇。
        String anchor = picture.formatted("<wp:wrapSquare wrapText='bothSides'/>")
                .replace("431800", "4318000");
        String firstRow = line.formatted(anchor, "A").replace("after=\"0\"", "after=\"240\"");
        for (int before : List.of(240, 241)) {
            String second = line.formatted(anchor, "B").replace("before=\"0\"", "before=\"" + before + "\"");
            String table = start.substring(start.indexOf("<w:tbl>")) + firstRow + second + line.formatted("", "C") + end;
            try (var file = docs.pdf(DocxDocument.open(docs.input(table, "", links, modern, page, STYLES)))) {
                var renderer = new PDFRenderer(file);
                require(file.getNumberOfPages() == 3 && text(file, 1).equals("A") && text(file, 2).equals("B")
                                && text(file, 3).equals("Cend")
                                && renderer.renderImage(0).getRGB(60, 375) == -1
                                && renderer.renderImage(1).getRGB(60, 375) == -1
                                && renderer.renderImage(0).getRGB(60, 389) == 0xffff0000
                                && renderer.renderImage(1).getRGB(60, 389) == 0xffff0000
                                && renderer.renderImage(2).getRGB(60, 389) == -1,
                        "续格重复结算图片或真实段距 " + before);
            }
        }
        // 固定内表先于正文放置，格内图片的下缘仍须结算到首片。
        String nested = "<w:tbl><w:tblPr><w:tblpPr w:vertAnchor='page' w:horzAnchor='margin'"
                + " w:tblpY='0' w:tblpX='0'/></w:tblPr><w:tblGrid><w:gridCol w:w='1600'/></w:tblGrid>"
                + "<w:tr><w:tc>" + line.formatted("", "Q") + "</w:tc></w:tr></w:tbl>";
        String exact = picture.formatted("<wp:wrapSquare wrapText='bothSides'/>")
                .replace("paragraph", "page").replace("431800", "2768600");
        String group = start.substring(start.indexOf("<w:tbl>")) + nested
                + line.formatted(exact, "A") + line.formatted("", "B") + end;
        try (var file = docs.pdf(DocxDocument.open(docs.input(group, "", links, modern, page, STYLES)))) {
            require(file.getNumberOfPages() == 2 && text(file, 2).equals("end")
                            && new PDFRenderer(file).renderImage(0).getRGB(60, 375) == 0xffff0000,
                    "格内预放内表后丢失首图的占位");
        }
        // 旧版同格两个段锚回移到同一格底时保留绘制次序，不抛错或凭空挪到其他页。
        String pairImage = anchor.replace("1549400", "190500").replace("4318000", "5080000");
        var oldSettings = new String(MODERN, UTF_8).replace("15", "12").getBytes(UTF_8);
        var oldCell = Map.of("word/media/icon.png", parts.get("word/media/icon.png"), "word/settings.xml", oldSettings);
        // 行图与段锚共享贴底判断。格外的下绕排距离只改变预留量，不能改变原图框的重合关系。
        for (String axis : List.of("paragraph", "page")) for (int distance : List.of(0, 635, 25400)) {
            String image = pairImage.replace("paragraph", axis);
            if (distance > 0) image = image.replace("layoutInCell=", "distB='" + distance + "' layoutInCell=");
            String pair = start.substring(start.indexOf("<w:tbl>")) + line.formatted(image, "A")
                    + line.formatted(image, "B") + line.formatted("", "C") + end;
            try (var file = docs.pdf(DocxDocument.open(docs.input(pair, "", links, oldCell, page, STYLES)))) {
                var commands = new org.apache.pdfbox.pdfparser.PDFStreamParser(file.getPage(0)).parse();
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("ABC") && text(file, 2).equals("end")
                                && commands.stream().filter(t -> t instanceof org.apache.pdfbox.contentstream.operator.Operator op
                                && op.getName().equals("Do")).count() == 2
                                && new PDFRenderer(file).renderImage(0).getRGB(60, 374) == 0xffff0000,
                        "旧版同格底的两张浮图必须各绘制一次 " + axis + "/" + distance);
            }
        }
        // 行图原位 386..401，纸底 412，栏底 376。新版在完整空栏也装不下时，位置保留并允许伸到页脚。
        String near = pairImage.replace("paragraph", "page").replace("5080000", "4445000");
        String atEdge = start.substring(start.indexOf("<w:tbl>")) + line.formatted(near, "A") + line.formatted("", "B") + end;
        for (boolean footer : List.of(false, true)) {
            var files = new java.util.HashMap<>(modern);
            if (footer) files.put("word/footer.xml", ("<w:ftr xmlns:w='" + W + "'>" + line.formatted("", "MMMMM") + "</w:ftr>").getBytes(UTF_8));
            var body = docs.input(atEdge, footer ? "<w:footerReference w:type='default' r:id='f'/>" : "",
                    links + (footer ? rel("f", "footer", "footer.xml") : ""), files, page.replace("w:top=", "w:footer='200' w:top="), STYLES);
            try (var file = docs.pdf(DocxDocument.open(body))) {
                var first = new PDFRenderer(file).renderImage(0);
                require(file.getNumberOfPages() == 2 && (first.getRGB(60, 390) == 0xffff0000)
                                && first.getRGB(60, 374) == -1,
                        "现代重测格的原位与纸面裁切 " + footer + " " + text(file, 1));
            }
        }
        // 不同源段的 page / margin 图片在格底试排相撞，重测时须随各自的段落落页。
        // 第二张图距栏底差一缇、贴底或过一缇。只有超界时才让后文随下一片排版。
        for (int dy : List.of(6499, 6500, 6501)) {
            var other = near.replace("page", "margin").replace("4445000", Integer.toString(dy * 635));
            var pairRows = start.substring(start.indexOf("<w:tbl>")) + line.formatted(near, "A")
                    + line.formatted(other, "B") + line.formatted("", "C") + end;
            try (var file = docs.pdf(DocxDocument.open(docs.input(pairRows, "", links, modern, page, STYLES)))) {
                var renderer = new PDFRenderer(file);
                var p1 = renderer.renderImage(0);
                var p2 = renderer.renderImage(1);
                require(file.getNumberOfPages() == 3 && text(file, 1).equals("A")
                                && text(file, 2).equals(dy > 6500 ? "B" : "BC")
                                && text(file, 3).equals(dy > 6500 ? "Cend" : "end")
                                && p1.getRGB(60, 390) == 0xffff0000 && p2.getRGB(60, 390) == -1
                                && p1.getRGB(60, 367) == -1 && p2.getRGB(60, 367) == 0xffff0000,
                        "格内行图与原段在同一片 " + dy + " " + text(file, 1) + "/" + text(file, 2));
            }
        }
        // 还给段落的图片不能改变表内标题的页码归属。两页各自取本页标题，不能回退到缓存 K。
        String title = line.replace("<w:pPr>", "<w:pPr><w:pStyle w:val='a'/>");
        String titles = start.substring(start.indexOf("<w:tbl>")) + title.formatted(near, "A")
                + title.formatted(near.replace("page", "margin").replace("4445000", "4126865"), "B")
                + line.formatted("", "C") + end;
        String styles = STYLES.replace("</w:styles>",
                "<w:style w:type='paragraph' w:styleId='a'><w:name w:val='heading 1'/></w:style></w:styles>");
        var files = new java.util.HashMap<>(modern);
        files.put("word/footer.xml", ("<w:ftr xmlns:w='" + W + "'><w:p><w:fldSimple w:instr='STYLEREF 1'>"
                + "<w:r><w:t>K</w:t></w:r></w:fldSimple></w:p></w:ftr>").getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(titles, "<w:footerReference w:type='default' r:id='f'/>",
                links + rel("f", "footer", "footer.xml"), files, page.replace("w:top=", "w:footer='200' w:top="), styles)))) {
            String first = text(file, 1), second = text(file, 2);
            require(first.equals("AA") && second.equals("BCB"),
                    "格内行图重排后丢失原段标题 " + first + "/" + second);
        }
        String top = picture.formatted("<wp:wrapTopAndBottom/>").replace("431800", "0");
        for (boolean hide : List.of(true, false)) for (String suffix : List.of("", "X")) {
            String body = start + "<w:tcPr><w:hideMark w:val=\"" + hide + "\"/></w:tcPr>"
                    + line.formatted(top, suffix) + end;
            var sample = docs.input(body, "", links, modern, page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                int height = 18 + 122 + (hide && suffix.isEmpty() ? 0 : 18);
                require(Math.abs(y.get("d") - y.get("s") - height) < .1 && text(file, 1).equals("start" + suffix + "end")
                        && (new PDFRenderer(file).renderImage(0).getRGB(60, 170) & 0xffffff) == 0xff0000,
                        "表内图片、结束标记与正文应分别计量 " + hide + suffix + y);
            }
        }
        String hidden = start + "<w:tcPr><w:hideMark/></w:tcPr>";
        String wrapped = line.formatted(top, "");
        try (var file = docs.pdf(DocxDocument.open(docs.input(hidden + wrapped + "<w:p/>" + end, "", links, modern, page, STYLES)))) {
            var y = positions(file, true);
            require(Math.abs(y.get("d") - y.get("s") - (18 + 122 + 18)) < .1, "隐藏空尾段不能连带删除前段标记 " + y);
        }
        String moved = hidden + line.formatted("", "first").repeat(12) + wrapped + end;
        try (var file = docs.pdf(DocxDocument.open(docs.input(moved, "", links, modern, page, STYLES)))) {
            var renderer = new PDFRenderer(file);
            require(file.getNumberOfPages() == 2 && text(file, 2).equals("end")
                    && (renderer.renderImage(0).getRGB(60, 300) & 0xffffff) == 0xffffff
                    && (renderer.renderImage(1).getRGB(60, 152) & 0xffffff) == 0xff0000,
                    "隐藏结束标记后仍须完整保留跨页图片");
        }
        // 同一张图刚好放得下，图下正文换页后应从续格首行开始。
        String fits = start + line.formatted("", "first").repeat(9)
                + line.formatted(picture.formatted("<wp:wrapTopAndBottom/>"), "marker")
                + line.formatted("", "Z") + line.formatted("", "tail").repeat(3) + end;
        try (var file = docs.pdf(DocxDocument.open(docs.input(fits, "", link, parts, page, STYLES)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).endsWith("marker") && text(file, 2).startsWith("Z")
                    && positions(file, true).get("Z") < 55, "续页不得重复避让上一页的浮图");
        }
    }

    // 独立边框以真实格框算图位。图形可用格内边距，超限时在边线内侧停下。
    private void cellAnchorBounds() throws IOException {
        String table = """
                <w:tbl><w:tblPr><w:tblW w:w="2000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                <w:tblCellMar><w:left w:w="100" w:type="dxa"/><w:right w:w="100" w:type="dxa"/></w:tblCellMar>
                %s</w:tblPr><w:tblGrid><w:gridCol w:w="2000"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:tcW w:w="2000" w:type="dxa"/><w:tcBorders>
                <w:left w:val="single" w:sz="64"/><w:right w:val="single" w:sz="64"/></w:tcBorders></w:tcPr>
                <w:p><w:r><w:t>A</w:t></w:r>%s</w:p></w:tc></w:tr></w:tbl>
                """;
        record Case(boolean separate, int offset, int left, int text) {}
        for (var c : List.of(new Case(true, 0, 38, 58), new Case(true, 75, 79, 38),
                new Case(true, -50, 33, 53), new Case(false, 0, 21, 41),
                new Case(false, 75, 92, 21), new Case(false, -50, 20, 40))) {
            String shape = rectangle(SQUARE_WRAP, 20, 18, 0)
                    .replace("distR=\"63500\"", "distR=\"0\" layoutInCell=\"1\"")
                    .replace("paragraph", "margin")
                    .replaceFirst(">0</wp:posOffset>", ">" + c.offset() * 12700 + "</wp:posOffset>");
            var spacing = c.separate() ? "<w:tblCellSpacing w:w=\"90\" w:type=\"dxa\"/>" : "";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(table.formatted(spacing, shape))))) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                int start = c.left() * 4, end = (c.left() + 20) * 4, y = (c.separate() ? 30 : 21) * 4;
                require(Math.abs(positions(file).get("A") - c.text()) < .25f
                                && (image.getRGB(start + 1, y) & 0xffffff) == 0x126599
                                && (image.getRGB(end - 1, y) & 0xffffff) == 0x126599,
                        "格内图形的边界与文字绕排须一致 " + c + " " + positions(file));
            }
        }
        // 同一表头在三张纸上重放。内外侧图形和避让文字必须一起换边，普通左右对齐不随页翻转。
        for (String align : List.of("inside", "outside", "left")) {
            String side = rectangle(SQUARE_WRAP, 20, 18, 0)
                    .replace("distR=\"63500\"", "distR=\"0\" layoutInCell=\"1\"")
                    .replace("paragraph", "margin")
                    .replace("<wp:posOffset>0</wp:posOffset></wp:positionH>", "<wp:align>" + align + "</wp:align></wp:positionH>");
            String body = table.formatted("", side).replace("<w:tr>", "<w:tr><w:trPr><w:tblHeader/></w:trPr>")
                    .replace("</w:tbl>", ("<w:tr><w:trPr><w:cantSplit/><w:trHeight w:val='1200'/></w:trPr>"
                            + "<w:tc>" + para("B") + "</w:tc></w:tr>").repeat(3) + "</w:tbl>");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                require(file.getNumberOfPages() == 3, "重复表头页数 " + align + " " + file.getNumberOfPages());
                for (int page = 1; page <= 3; page++) {
                    boolean left = align.equals("left") || align.equals("inside") == (page % 2 == 1);
                    var x = positions(file, false, page);
                    var image = new PDFRenderer(file).renderImage(page - 1, 2);
                    require(Math.abs(x.get("A") - (left ? 41 : 21)) < .25f
                                    && (image.getRGB((left ? 25 : 99) * 2, 21 * 2) & 0xffffff) == 0x126599,
                            "重复表头格内图形与文字绕排 " + align + "/" + page + " " + x);
                }
            }
        }
        // 图形跟随段落时，纵向仍随文字，横向 page 对齐和按格框绘制的图形共用边线中轴。
        for (String vertical : List.of("page", "paragraph", "line")) {
            String aligned = rectangle("<wp:wrapNone/>", 20, 12, 30)
                    .replace("distR=\"63500\"", "distR=\"0\" layoutInCell=\"1\"")
                    .replace("relativeFrom=\"column\"><wp:posOffset>0</wp:posOffset>",
                            "relativeFrom=\"page\"><wp:align>center</wp:align>")
                    .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"" + vertical + "\"");
            String body = table.replace("<w:left w:w=\"100\"", "<w:left w:w=\"340\"").formatted("", aligned);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                require((image.getRGB(56 * 4 + 1, 48 * 4) & 0xffffff) == 0x126599
                                && (image.getRGB(56 * 4 - 1, 48 * 4) & 0xffffff) != 0x126599
                                && (image.getRGB(76 * 4 - 1, 48 * 4) & 0xffffff) == 0x126599,
                        "格内水平居中不应随段落、行或格框锚定而改变 " + vertical);
            }
        }
        // Word 的格内无环绕图不撑高行，但垂直对齐要给图形的实际下缘留位置。
        String alignedCell = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr><w:tblGrid><w:gridCol w:w="2200"/></w:tblGrid>
                  <w:tr><w:trPr><w:trHeight w:val="960"/></w:trPr>
                  <w:tc><w:tcPr><w:vAlign w:val="%s"/></w:tcPr><w:p>%s</w:p></w:tc></w:tr>
                </w:tbl>
                """;
        float tail;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(alignedCell.formatted("top", "") + para("Z"))))) {
            tail = positions(file, true).get("Z");
        }
        record Art(boolean modern, String x, String y, String align, int height, int top) {}
        for (var art : List.of(new Art(true, "margin", "paragraph", "center", 24, 26),
                new Art(true, "page", "paragraph", "bottom", 24, 36),
                new Art(true, "column", "line", "center", 24, 26),
                new Art(true, "margin", "line", "top", 24, 16),
                new Art(true, "page", "paragraph", "center", 52, 16),
                new Art(false, "margin", "line", "center", 24, 26),
                new Art(false, "page", "paragraph", "center", 24, 16))) {
            String shape = rectangle("<wp:wrapNone/>", 24, art.height(), 4)
                    .replace("<wp:anchor ", "<wp:anchor layoutInCell=\"0\" ")
                    .replace("\"column\"", "\"" + art.x() + "\"").replace("\"paragraph\"", "\"" + art.y() + "\"");
            String body = alignedCell.formatted(art.align(), shape) + para("Z");
            var doc = DocxDocument.open(art.modern() ? docs.modern(body) : docs.input(body, "", "", Map.of()));
            try (var file = docs.pdf(doc)) {
                var image = new PDFRenderer(file).renderImage(0, 2);
                int x = !art.modern() && art.y().equals("paragraph") ? 12 : 44;
                int y = art.top() * 2;
                require((image.getRGB(x, y + 2) & 0xffffff) == 0x126599
                                && (image.getRGB(x, y - 2) & 0xffffff) != 0x126599
                                && Math.abs(positions(file, true).get("Z") - tail) < .1f,
                        "无环绕格内图的对齐与行高 " + art + " " + positions(file, true));
            }
        }
        // 无环绕的负偏移可以越过格线。page 以边框内沿为准，margin 和 column 以格内文字起点为准。
        for (var axis : List.of("page", "margin", "column")) {
            String shape = rectangle("<wp:wrapNone/>", 20, 12, 30)
                    .replace("relativeFrom=\"column\"", "relativeFrom=\"" + axis + "\"")
                    .replaceFirst(">0</wp:posOffset>", ">-101600</wp:posOffset>");
            var body = table.replace("<w:left w:w=\"100\"", "<w:left w:w=\"340\"").formatted("", shape);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                int x = axis.equals("page") ? 12 : 25;
                require(Math.abs(positions(file).get("A") - 33) < .25f
                                && (image.getRGB(x * 4 - 1, 48 * 4) & 0xffffff) != 0x126599
                                && (image.getRGB(x * 4 + 1, 48 * 4) & 0xffffff) == 0x126599,
                        "无环绕图的格内定位改变 " + axis + " " + positions(file));
            }
        }
    }

    private void splitRowAnchor() throws IOException {
        // 左格前两段共 30 磅，下一段放到续页。图由首片持有，下沿在 80 磅处。
        // 右格把首片撑到 90 磅，居中时向下移 5 磅，续页不再计入图的伸出量。
        String line = "<w:p><w:pPr><w:spacing w:lineRule='exact' w:line='300'/></w:pPr>%s</w:p>";
        String icon = rectangle("<wp:wrapSquare wrapText='bothSides'/>", 20, 50, 30)
                .replace("paragraph", "page").replace("distR=\"63500\"", "distR=\"0\" layoutInCell=\"1\"");
        String body = """
                <w:tbl><w:tblPr><w:tblW w:w="4000" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:vAlign w:val="center"/></w:tcPr>%s%s%s</w:tc>
                <w:tc>%s</w:tc></w:tr></w:tbl>
                """.formatted(line.formatted(""), line.formatted(icon),
                line.replace("300", "1500").formatted("<w:r><w:t>Z</w:t></w:r>"),
                line.formatted("<w:r><w:t>R</w:t></w:r>").repeat(7));
        try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
            var renderer = new PDFRenderer(file);
            var first = renderer.renderImage(0);
            require(file.getNumberOfPages() == 2 && text(file, 2).contains("Z")
                            && first.getRGB(21, 46) == -1 && first.getRGB(21, 47) == 0xff126599
                            && first.getRGB(21, 96) == 0xff126599 && first.getRGB(21, 97) == -1
                            && renderer.renderImage(1).getRGB(21, 60) == -1,
                    "格首图和它的环绕高度应当随同一片段结算");
        }
    }

    private void cellPictureLinks(String table, String icon, String imageRel, Map<String, byte[]> parts) throws IOException {
        // 40×30 磅图片，列宽 30 磅，行高 12 磅。每页能放 8 行，跨页只可借用本片的连续空行。
        String linked = icon.replace("cy=\"152400\"", "cy=\"381000\"").replace("w:lineRule=\"auto\"", "w:lineRule=\"exact\"")
                .replace("<a:graphic>", "<wp:docPr id=\"1\" name=\"P\"><a:hlinkClick r:id=\"click\"/></wp:docPr><a:graphic>");
        String links = imageRel + rel("click", "hyperlink", "https://example.org").replace("/>", " TargetMode=\"External\"/>");
        String blank = "<w:p/>";
        String firstPage = para("A") + blank.repeat(7);
        record Case(String before, int pages, int lineTop, boolean full) {}
        for (var c : List.of(new Case(para("A") + blank + blank, 1, 48, true),
                new Case(blank + para("A") + blank, 1, 48, false),
                new Case(firstPage + blank, 2, 24, false), new Case(firstPage + blank + blank, 2, 36, true))) {
            try (var file = docs.pdf(DocxDocument.open(docs.input(table.formatted(c.before() + linked), "", links, parts)))) {
                require(file.getNumberOfPages() == c.pages() && text(file, 1).equals("A")
                                && (c.pages() == 1 || file.getPage(0).getAnnotations().isEmpty()),
                        "格内文字或图片链接跨页位置错误 " + c);
                var page = file.getPage(c.pages() - 1);
                var annotations = page.getAnnotations();
                require(annotations.size() == 1 && Lists.first(annotations) instanceof PDAnnotationLink, "格内图片链接缺失 " + c);
                var rect = Lists.first(annotations).getRectangle();
                var ink = new PDFRenderer(file).renderImage(c.pages() - 1);
                int y = c.lineTop() + 4;
                require(ink.getRGB(27, y) == 0xffff0000 && ink.getRGB(38, y) == 0xff0000ff && ink.getRGB(46, y) == -1
                                && Math.abs(rect.getLowerLeftX() - 12) < .1 && Math.abs(rect.getUpperRightX() - 42) < .1,
                        "多段格内的图片和点击区域应同时裁到列边 " + c + rect);
                int top = Math.round(page.getMediaBox().getHeight() - rect.getUpperRightY());
                boolean visible = c.full() ? Math.abs(rect.getHeight() - 30) < .1
                        : top == c.lineTop() && rect.getHeight() > 0 && rect.getHeight() <= 12;
                require(visible && ink.getRGB(27, top + 1) == 0xffff0000 && ink.getRGB(27, top - 2) != 0xffff0000,
                        "图片和点击区域只能占用同片相邻的空行 " + c + rect);
            }
        }
        // 左格行内图按本格边线裁切，邻格给出的共边位于图片下方。右格外框仍应盖住宽于本格的内表底色。
        String twoCells = table.replace("<w:tc><w:p/></w:tc>", "<w:tc>%s</w:tc>");
        String borders = "<w:tcPr><w:tcBorders>%s</w:tcBorders></w:tcPr>";
        String edge = "<w:%s w:val=\"single\" w:sz=\"64\" w:color=\"000000\"/>";
        String inner = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr><w:tblGrid><w:gridCol w:w="2200"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:shd w:fill="FFEE00"/></w:tcPr><w:p/></w:tc></w:tr></w:tbl>
                """;
        for (boolean neighbor : List.of(false, true)) {
            String left = (neighbor ? "" : borders.formatted(edge.formatted("right"))) + blank + blank + linked;
            String right = borders.formatted((neighbor ? edge.formatted("left") : "") + edge.formatted("right")) + inner + blank;
            var source = docs.input(twoCells.formatted(left, right), "", links, parts);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var ink = new PDFRenderer(file).renderImage(0);
                var rect = Lists.first(file.getPage(0).getAnnotations()).getRectangle();
                require(ink.getRGB(40, 34) == (neighbor ? 0xff0000ff : 0xff000000) && ink.getRGB(44, 34) == 0xff000000
                                && Math.abs(rect.getUpperRightX() - (neighbor ? 42 : 38)) < .1,
                        "共边覆盖图片或点击范围未随宿主格裁切 " + neighbor + rect);
                require(ink.getRGB(110, 18) == 0xffffee00 && ink.getRGB(122, 18) == 0xff000000,
                        "内表底色遮住外框");
            }
        }
    }

    private void anchoredCell() throws IOException {
        cellAnchorBounds();
        splitRowAnchor();
        // 开启 doNotVertAlignCellWithSp 时，只有带浮动图形的格失去居中，旁格不变。
        String anchorCell = """
                <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1950"/><w:vAlign w:val="center"/></w:tcPr>
                <w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="360" w:lineRule="exact"/></w:pPr>
                %s<w:r><w:t>%s</w:t></w:r></w:p></w:tc>
                """;
        String floatRect = """
                <w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml"><v:rect id="floating"
                    style="position:absolute;margin-left:24pt;margin-top:9pt;width:36pt;height:18pt" filled="f"/>
                </w:pict></w:r>
                """;
        String anchoredRow = "<w:tbl><w:tblGrid><w:gridCol w:w=\"1950\"/><w:gridCol w:w=\"1950\"/></w:tblGrid>"
                + "<w:tr><w:trPr><w:trHeight w:hRule=\"exact\" w:val=\"1080\"/></w:trPr>"
                + anchorCell.formatted(floatRect, "A") + anchorCell.formatted("", "B") + "</w:tr></w:tbl>";
        record AnchorOption(int mode, int flag, boolean outside, float shift) {}
        for (var option : List.of(new AnchorOption(11, 1, false, 18), new AnchorOption(11, 0, false, 4.5f),
                new AnchorOption(15, 1, false, 4.5f), new AnchorOption(11, 1, true, 0))) {
            String opts = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:compatSetting w:name=\"compatibilityMode\""
                    + " w:val=\"" + option.mode() + "\" w:uri=\"http://schemas.microsoft.com/office/word\"/>"
                    + "<w:doNotVertAlignCellWithSp w:val=\"" + option.flag() + "\"/></w:compat></w:settings>";
            String rowContent = option.outside() ? anchoredRow.replace("<v:rect ", "<v:rect "
                    + "xmlns:o=\"urn:schemas-microsoft-com:office:office\" o:allowincell=\"f\" ") : anchoredRow;
            var sample = docs.input(rowContent, "", rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", opts.getBytes(UTF_8)), PAGE, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require(Math.abs(y.get("B") - y.get("A") - option.shift()) < .1,
                        "带浮动对象的格应按显式兼容设置确定对齐 " + option + y);
            }
        }
        String trailing = """
                <w:tbl><w:tblGrid><w:gridCol w:w="3000"/></w:tblGrid><w:tr>
                <w:tc><w:tcPr><w:hideMark w:val="%s"/></w:tcPr><w:p>
                <w:pPr><w:spacing w:line="280" w:lineRule="exact"/></w:pPr>
                <w:r><w:t>A</w:t>%s</w:r></w:p></w:tc></w:tr></w:tbl>
                """;
        for (boolean hide : new boolean[]{false, true}) {
            float original = 0;
            for (int breaks = 0; breaks <= 2; breaks++) {
                String body = trailing.formatted(hide, "<w:br/>".repeat(breaks)) + para("B");
                try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                    float y = positions(file, true).get("B");
                    if (breaks == 0) original = y;
                    require(Math.abs(y - original - 14 * Math.max(0, breaks - (hide ? 1 : 0))) < .05,
                            "hideMark 只应去掉尾部标记独占的一行 " + hide + " " + breaks + " " + y);
                }
            }
        }
        // 格尾仅有手动换行和书签。隐藏标记时，最后一行及其段后距同时不占格高。
        String hiddenEnd = """
                <w:tbl><w:tblGrid><w:gridCol w:w="3000"/></w:tblGrid><w:tr>
                  <w:tc><w:tcPr><w:hideMark w:val="%s"/></w:tcPr><w:p>
                    <w:pPr><w:spacing w:line="280" w:lineRule="exact" w:after="120"/></w:pPr>
                    <w:r><w:t>A</w:t>%s</w:r><w:bookmarkStart w:id="8" w:name="last"/><w:bookmarkEnd w:id="8"/>
                  </w:p></w:tc>
                </w:tr></w:tbl>
                """;
        for (int version : List.of(12, 15)) {
            String opts = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:compatSetting w:name=\"compatibilityMode\""
                    + " w:val=\"" + version + "\" w:uri=\"http://schemas.microsoft.com/office/word\"/></w:compat></w:settings>";
            for (boolean hide : List.of(false, true)) {
                float first = 0;
                for (int count = 0; count <= 2; count++) {
                    String body = hiddenEnd.formatted(hide, "<w:br/>".repeat(count)) + para("B");
                    var source = docs.input(body, "", rel("a", "settings", "settings.xml"),
                            Map.of("word/settings.xml", opts.getBytes(UTF_8)));
                    try (var file = docs.pdf(DocxDocument.open(source))) {
                        float y = positions(file, true).get("B");
                        if (count == 0) first = y;
                        float expected = 14 * count - (hide && count > 0 ? 20 : 0);
                        require(Math.abs(y - first - expected) < .1,
                                "格尾换行、段后距和隐藏标记未统一处理 " + version + " " + hide + " " + count + " " + (y - first));
                    }
                }
            }
        }
        // 固定列中只有一张过宽的行内图。裁到列边界，图像尺寸不变。表外复用同图时仍可完整显示。
        var swatch = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
        swatch.setRGB(0, 0, 0xff0000);
        swatch.setRGB(1, 0, 0x0000ff);
        wrappedCellPage(swatch);
        String icon = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                <w:r><w:drawing><wp:inline><wp:extent cx="508000" cy="152400"/>
                <a:graphic><a:graphicData><pic:pic><pic:blipFill><a:blip r:embed="img"/></pic:blipFill>
                <pic:spPr/></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>
                """;
        String fixed = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/>
                  <w:tblCellMar><w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="600"/><w:gridCol w:w="1600"/></w:tblGrid>
                  <w:tr><w:tc>%s</w:tc><w:tc><w:p/></w:tc></w:tr></w:tbl>
                """;
        String imageRel = rel("img", "image", "media/icon.png");
        var imageParts = Map.of("word/media/icon.png", PictureRegion.png(swatch).bytes());
        String floatIcon = icon.replace("<wp:inline>", """
                <wp:anchor layoutInCell="1" distL="0" distR="0">
                  <wp:positionH relativeFrom="column"><wp:posOffset>0</wp:posOffset></wp:positionH>
                  <wp:positionV relativeFrom="paragraph"><wp:posOffset>-101600</wp:posOffset></wp:positionV>
                """).replace("<a:graphic>", "<wp:effectExtent l=\"0\" t=\"0\" r=\"0\" b=\"12700\"/><wp:wrapNone/><a:graphic>")
                .replace("</wp:inline>", "</wp:anchor>").replace("w:lineRule=\"auto\"", "w:lineRule=\"exact\" w:after=\"200\"");
        String markRow = """
                <w:tbl><w:tblGrid><w:gridCol w:w="1800"/></w:tblGrid>
                <w:tr><w:trPr><w:trHeight w:val="960"/></w:trPr>
                <w:tc><w:tcPr><w:vAlign w:val="%s"/><w:hideMark w:val="%s"/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """;
        for (String align : List.of("bottom", "center", "top")) for (boolean hide : List.of(true, false)) {
            for (boolean marked : List.of(false, true)) {
                String src = marked ? floatIcon.replace("</w:p>", "<w:r><w:t>A</w:t></w:r></w:p>") : floatIcon;
                var parts = Map.of("word/media/icon.png", PictureRegion.png(swatch).bytes(), "word/settings.xml", MODERN);
                String sample = para("P") + markRow.formatted(align, hide, src) + para("Q");
                try (var file = docs.pdf(DocxDocument.open(docs.input(sample, "",
                        imageRel + rel("cfg", "settings", "settings.xml"), parts)))) {
                    var raster = new PDFRenderer(file).renderImage(0, 2);
                    // 格顶 24 磅、格高 48，图相对段顶部 -8 磅。隐藏时只按图伸出的 5 磅分配余量，
                    // 保留末行或有正文时仍需 12 磅行高和 10 磅段后距。
                    float slack = 48 - (hide && !marked ? 5 : 22);
                    float offset = align.equals("bottom") ? slack : align.equals("center") ? slack / 2 : 0;
                    int start = Math.round((16 + offset) * 2);
                    var y = positions(file, true);
                    require(y.containsKey("A") == marked && Math.abs(y.get("Q") - 81.6f) < .1f
                                    && (raster.getRGB(60, start - 1) & 0xffffff) != 0xff0000
                                    && (raster.getRGB(60, start) & 0xffffff) == 0xff0000
                                    && (raster.getRGB(60, start + 23) & 0xffffff) == 0xff0000
                                    && (raster.getRGB(60, start + 24) & 0xffffff) != 0xff0000,
                            "格尾标记应与无环绕浮图分开计量 " + align + "/" + hide + "/" + marked + " " + y);
                }
            }
        }
        cellPictureLinks(fixed, icon, imageRel, imageParts);
        try (var file = docs.pdf(DocxDocument.open(docs.input(fixed.formatted(icon) + icon, "", imageRel, imageParts)))) {
            var image = new PDFRenderer(file).renderImage(0, 1);
            require((image.getRGB(27, 18) & 0xffffff) == 0xff0000 && (image.getRGB(38, 18) & 0xffffff) == 0x0000ff
                    && (image.getRGB(46, 18) & 0xffffff) == 0xffffff && (image.getRGB(46, 34) & 0xffffff) == 0x0000ff,
                    "固定列的行内图片应保持比例并在列边界截断，不得盖住邻格或影响后续插图");
        }
        String shape = rectangle("<wp:wrapNone/>", 15, 8, 1)
                .replace("relativeFrom=\"column\"", "relativeFrom=\"margin\"")
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"topMargin\"");
        String table = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="2200"/></w:tblGrid>
                <w:tr><w:tc><w:p/></w:tc><w:tc><w:p/></w:tc></w:tr>
                <w:tr><w:tc><w:p/></w:tc><w:tc><w:p>%s</w:p></w:tc></w:tr></w:tbl>
                """;
        for (boolean modern : List.of(false, true)) {
            for (boolean local : List.of(false, true)) {
                String art = shape.replace("wp:anchor dist", "wp:anchor layoutInCell=\"" + (local ? 1 : 0) + "\" dist");
                String body = para("A") + table.formatted(art);
                var doc = DocxDocument.open(modern ? docs.modern(body) : docs.input(body, "", "", Map.of()));
                boolean inCell = modern || local;
                try (var file = docs.pdf(doc)) {
                    var image = new PDFRenderer(file).renderImage(0, 1);
                    require(((image.getRGB(101, 41) & 0xffffff) == 0x126599) == inCell
                            && ((image.getRGB(16, 5) & 0xffffff) == 0x126599) != inCell,
                            "格内浮图应相对目标单元格定位，旧模式允许脱离表格 " + modern + "/" + local);
                }
            }
        }
        // 交给整格绘制的环绕图仍参与占高与居中。隐藏结束标记时，图下不再排一行。
        String side = rectangle(SQUARE_WRAP, 75, 75, 6)
                .replace("relativeFrom=\"column\"", "relativeFrom=\"margin\"")
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"margin\"")
                .replace("<wp:anchor ", "<wp:anchor layoutInCell=\"1\" ");
        String merged = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="1800"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:vMerge w:val="restart"/><w:vAlign w:val="center"/>
                  <w:hideMark w:val="%s"/></w:tcPr><w:p>%s</w:p></w:tc>
                  <w:tc><w:p><w:pPr><w:spacing w:line="120" w:lineRule="exact"/></w:pPr></w:p></w:tc></w:tr>
                <w:tr><w:trPr><w:trHeight w:val="1560"/></w:trPr>
                  <w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc><w:tc><w:p/></w:tc></w:tr></w:tbl>
                """;
        for (boolean hide : List.of(false, true)) {
            String body = para("A") + merged.formatted(hide, side) + para("Z");
            var sample = docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE.replace("2400", "3600"), STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                var image = new PDFRenderer(file).renderImage(0, 2);
                require(Math.abs(y.get("Z") - y.get("A") - (hide ? 96 : 105)) < .1f
                                && ((image.getRGB(80, 61) & 0xffffff) == 0x126599) != hide
                                && (image.getRGB(80, 65) & 0xffffff) == 0x126599,
                        "格内环绕图的行高或垂直居中错误 " + hide + " " + y);
            }
        }
        String anchored = """
                <w:p><w:pPr><w:spacing w:line="960" w:lineRule="exact"/></w:pPr></w:p>
                <w:tbl><w:tblGrid><w:gridCol w:w="3000"/></w:tblGrid>
                <w:tr><w:tc><w:p>%s</w:p></w:tc></w:tr></w:tbl>
                """;
        for (boolean wrap : List.of(false, true)) {
            String kind = wrap ? SQUARE_WRAP : "<wp:wrapNone/>";
            String art = rectangle(kind, 40, 12, -20).replace("relativeFrom=\"column\"", "relativeFrom=\"margin\"");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(anchored.formatted(art))))) {
                var image = new PDFRenderer(file).renderImage(0, 1);
                require(((image.getRGB(30, 46) & 0xffffff) == 0x126599) != wrap
                                && ((image.getRGB(30, 66) & 0xffffff) == 0x126599) == wrap,
                        "相对段落的负偏移应保留，只有环绕图限于格顶 " + kind);
            }
        }
    }
}

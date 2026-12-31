package org.docplum.docx.checks.wrapping;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.drawing.image.PictureRegion;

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
import static org.docplum.docx.checks.WordXml.MONO_10;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.SQUARE_WRAP;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rectangle;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 绕排轮廓、行内高度、双向绕排和环绕清除。 */
public record ShapeWrapChecks(DocxFixtures docs) {
    public void run() throws IOException {
        wrapping();
    }

    private void wrappedIndent(String square) throws IOException {
        // 中央图遮住了居中站，后面还有右对齐站。先前文字留在左侧，独占右侧的 Tab 决定首行字高。
        String middle = rectangle(square, 24, 56, 0).replaceFirst("<wp:posOffset>0", "<wp:posOffset>1143000");
        String jump = """
                <w:p><w:pPr><w:tabs><w:tab w:val="center" w:pos="2160"/><w:tab w:val="right" w:pos="4320"/></w:tabs>
                  <w:spacing w:lineRule="auto"/><w:rPr><w:sz w:val="16"/></w:rPr></w:pPr>
                  %s<w:r><w:rPr><w:sz w:val="24"/></w:rPr><w:tab/><w:tab/></w:r></w:p>
                """;
        for (String prefix : List.of("", "<w:r><w:t>B</w:t></w:r>")) {
            String probe = "<w:p>" + middle + "<w:r><w:t>A</w:t></w:r></w:p>" + jump.formatted(prefix) + para("F");
            for (int size : new int[]{24, 16}) probe += """
                    <w:p><w:pPr><w:spacing w:lineRule="auto"/></w:pPr>
                      <w:r><w:rPr><w:sz w:val="%d"/></w:rPr><w:t>M</w:t></w:r></w:p>
                    """.formatted(size);
            try (var file = docs.pdf(DocxDocument.open(docs.modern(probe + para("Z"))))) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && (prefix.isEmpty() || positions(file).get("B") < 20)
                                && Math.abs(y.get("F") - y.get("A") - (y.get("Z") - y.get("F"))) < .1,
                        "左右可写区间的制表位、自动折行字号与段尾字号 " + positions(file) + y);
            }
        }
        String left = rectangle(square, 15, 42, 0).replace("distR=\"63500\"", "distR=\"190500\"")
                .replace("<w:r>", "<w:r><w:rPr><w:sz w:val=\"18\"/></w:rPr>");
        String right = rectangle(square, 15, 42, 0)
                .replaceFirst("<wp:posOffset>0</wp:posOffset>", "<wp:posOffset>1828800</wp:posOffset>");
        String row = """
                <w:p><w:pPr><w:ind w:left="120" w:right="500" w:firstLineChars="200"/></w:pPr>%s%s
                <w:r><w:rPr><w:rFonts w:eastAsia="MS Gothic"/><w:sz w:val="24"/></w:rPr>
                <w:t>甲乙丙丁戊己庚辛壬癸子</w:t></w:r></w:p>
                """.formatted(left, right);
        var legacy = DocxDocument.open(docs.input(row, "", "", Map.of()));
        if (!docs.hasFont("msgothic.ttc")) return;
        for (var source : List.of(legacy, DocxDocument.open(docs.modern(row)))) {
            try (var file = docs.pdf(source)) {
                var x = positions(file);
                var y = positions(file, true);
                require(Math.abs(x.get("甲") - 60) < .05 && Math.abs(x.get("壬") - 176) < .05
                        && Math.abs(x.get("子") - 42) < .05 && Math.abs(y.get("甲") - y.get("癸")) < .05
                        && y.get("子") > y.get("癸"), "两侧浮图之间的缩进、锚点字号与续行 " + x + y);
            }
        }
    }

    private void adjacentAnchors(String tight) throws IOException {
        // 固定的左右两框挡住整行。下一段环绕框向上伸，先排完上一段才知道它与正文相交。
        String paper = """
                <w:pgSz w:w="10800" w:h="9640"/>
                <w:pgMar w:top="720" w:bottom="720" w:left="720" w:right="720" w:header="360" w:footer="360"/>
                """;
        String tracking = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/>
                  <w:rPr><w:rFonts w:ascii="Arial"/><w:sz w:val="22"/></w:rPr>
                </w:pPr>%s</w:p>""";
        String left = rectangle(tight, 241, 240, 54).replace("paragraph", "page")
                .replace("<wp:anchor", "<wp:anchor allowOverlap=\"0\"")
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>-177800");
        String right = rectangle(tight, 243, 90, 54).replace("paragraph", "page")
                .replace("<wp:anchor", "<wp:anchor allowOverlap=\"0\"")
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>3028950");
        String overlay = rectangle("<wp:wrapNone/>", 12, 8, -20).replace("126599", "CC0000")
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>3028950");
        String label = "<w:r><w:rPr><w:rFonts w:ascii=\"Arial\"/><w:sz w:val=\"22\"/></w:rPr><w:t>%s</w:t></w:r>";
        int control = -1;
        for (int dy : new int[]{4, -14}) {
            String follow = rectangle(tight, 243, 63, dy).replaceFirst("<wp:posOffset>0", "<wp:posOffset>3028950")
                    .replace("<wp:anchor", "<wp:anchor allowOverlap=\"1\"");
            String sample = tracking.formatted(label.formatted("A")) + tracking.formatted(left + right)
                    + tracking.formatted(overlay + follow) + tracking.formatted(label.formatted("Z"));
            sample = sample.replace("distR=\"63500\"", "distT=\"45720\" distB=\"45720\" distL=\"114300\" distR=\"114300\"");
            try (var file = docs.pdf(DocxDocument.open(docs.input(sample, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), paper, STYLES)))) {
                var y = positions(file, true);
                var preview = new PDFRenderer(file).renderImage(0);
                int start = -1;
                for (int i = 0; i < preview.getHeight(); i++) {
                    if ((preview.getRGB(279, i) & 0xffffff) == 0xcc0000) {
                        start = i;
                        break;
                    }
                }
                if (dy > 0) control = start;
                // 对照页与回排页的红色无环绕标志相差六行，正文都在蓝框下方。
                require(file.getNumberOfPages() == 1 && control > 140 && control < 150 && y.get("Z") > 255
                                && (dy > 0 || Math.abs(start - control - 76) <= 1),
                        "固定框之后的段落锚重复下移或未避让 " + dy + " / " + start + " / " + control + " / " + y);
            }
        }
    }

    private void shapeAnchors(String square) throws IOException {
        String bar = rectangle(square, 216, 20, -8);
        String side = rectangle(square, 40, 40, 14);
        String stamp = rectangle("<wp:wrapNone/>", 12, 12, 25).replace("126599", "CC0000")
                .replace("<wp:posOffset>0</wp:posOffset>", "<wp:posOffset>762000</wp:posOffset>");
        String combined = "<w:p>" + stamp + side + bar + "</w:p>";
        String floating = stamp.replace("relativeFrom=\"paragraph\"", "relativeFrom=\"margin\"");
        String word = para("Z" + "A".repeat(90));
        float baseline;
        try (var file = docs.pdf(DocxDocument.open(docs.modern(word)))) {
            baseline = positions(file, true).get("Z");
        }
        try (var file = docs.pdf(DocxDocument.open(docs.modern(word.replace("<w:p>", "<w:p>" + floating))))) {
            require(Math.abs(positions(file, true).get("Z") - baseline) < .01f && text(file, 1).length() == 91,
                    "无环绕图形的锚点不能在长词之前单占一行");
        }
        for (boolean legacy : new boolean[]{true, false}) {
            var doc = DocxDocument.open(legacy ? docs.input(combined, "", "", Map.of()) : docs.modern(combined));
            try (var file = docs.pdf(doc)) {
                var page = new PDFRenderer(file).renderImage(0);
                require((page.getRGB(154, 7) & 0xffffff) == (legacy ? 0x126599 : 0xffffff)
                                && (page.getRGB(legacy ? 122 : 77, legacy ? 54 : 42) & 0xffffff) == 0xcc0000,
                        "旧版允许环绕图进入上页边距，首行绕到侧边时连同段落原点移动，现代版保持栏首 " + legacy);
            }
        }
        var wide = DocxDocument.open(docs.input("<w:p>" + bar + stamp + "</w:p>", "", "", Map.of()));
        try (var file = docs.pdf(wide)) {
            require((new PDFRenderer(file).renderImage(0).getRGB(77, 42) & 0xffffff) == 0xcc0000,
                    "仅跨过通栏横条、首行没有侧向环绕时不改变其他图形的原点");
        }
    }

    private void wrapPitch(String square, String tight) throws IOException {
        // 前框让正文整行下移。旧版只有按轮廓逐行避让时，后续环绕框才跟随这次下移。
        String tall = PAGE.replace("w:h=\"2400\"", "w:h=\"4800\"");
        for (int version : new int[]{14, 15}) for (String wrap : List.of(square, tight)) {
            String prior = rectangle(wrap, 216, 32, 19);
            String next = rectangle(square, 80, 32, 60).replace("126599", "b93216");
            String text = "<w:p><w:r><w:t>P</w:t></w:r></w:p><w:p>" + prior + "<w:r><w:t>A</w:t></w:r></w:p>"
                    + "<w:p>" + next + "<w:r><w:t>B</w:t></w:r></w:p>";
            String config = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + version + "\"");
            var doc = docs.input(text, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", config.getBytes(UTF_8)), tall, STYLES.replace("line=\"240\"", "line=\"300\""));
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var raster = new PDFRenderer(file).renderImage(0);
                int top = version == 14 && wrap.equals(tight) ? 147 : 102;
                var pos = positions(file, true);
                require(file.getNumberOfPages() == 1 && pos.get("B") > 78
                                && (raster.getRGB(14, top + 2) & 0xffffff) == 0xb93216
                                && (raster.getRGB(14, top - 2) & 0xffffff) != 0xb93216,
                        "相邻图形的文字避让和段落锚点 " + version + " " + top + " " + pos);
            }
        }
        String right = rectangle(square, 90, 26, 0).replaceFirst("<wp:posOffset>0", "<wp:posOffset>1600200");
        String align = """
                <w:p><w:pPr><w:ind w:right="%d"/><w:jc w:val="right"/></w:pPr>%s<w:r><w:t>A</w:t></w:r></w:p>
                """;
        // 两段相同的负右缩进，只有没有浮图遮挡的一段可以向页边距延伸。
        for (String object : List.of("", right)) {
            try (var plain = docs.pdf(DocxDocument.open(docs.modern(align.formatted(0, object))));
                 var file = docs.pdf(DocxDocument.open(docs.modern(align.formatted(-120, object))))) {
                float shift = positions(file).get("A") - positions(plain).get("A");
                require(Math.abs(shift - (object.isEmpty() ? 6 : 0)) < .1, "右缩进改变了图侧可用区 " + shift);
            }
        }
        String row = """
                <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="auto"/></w:pPr>%s<w:r><w:t>B</w:t></w:r></w:p>
                """;
        // 方形环绕上方能容下单倍字面却容不下双倍行高。旧模式按双倍行高避让。
        String image = rectangle(square, 216, 22, 15);
        for (boolean legacy : List.of(false, true)) {
            String body = para("A") + row.formatted(480, image);
            try (var file = docs.pdf(DocxDocument.open(legacy ? docs.input(body, "", "", Map.of()) : docs.modern(body)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("B") - y.get("A") - (legacy ? 49 : 12)) < 3,
                        "方形环绕应按兼容模式判断行底留白 " + y);
            }
        }
        // 紧密环绕向下求交的步长与倍数行距无关。图下的正常行距仍须保留。
        float priorY = 0, priorGap = 0;
        for (int multiple : List.of(1, 2)) {
            String body = row.formatted(240 * multiple, rectangle(tight, 216, 19, 0)) + para("C");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var y = positions(file, true);
                float gap = y.get("C") - y.get("B");
                if (multiple == 2) require(Math.abs(y.get("B") - priorY) < .15 && gap > priorGap + 6,
                        "紧密环绕的步长不应跟随倍数行距 " + y);
                priorY = y.get("B");
                priorGap = gap;
            }
        }
    }

    private void abovePicture() throws IOException {
        var page = PAGE.replace("2400", "5000");
        var font = STYLES.replace("Calibri", "Arial").replace("w:val=\"18\"", "w:val=\"22\"")
                .replace("w:line=\"240\" w:lineRule=\"exact\"", "w:line=\"276\" w:lineRule=\"auto\"");
        var wrap = "<wp:wrapTopAndBottom/>";
        for (int mode : new int[]{14, 15}) {
            var settings = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + mode + "\"");
            var parts = Map.of("word/settings.xml", settings.getBytes(UTF_8));
            String xml = rel("cfg", "settings", "settings.xml");
            String anchored = "<w:p>" + rectangle(wrap, 42, 40, -13) + "<w:r><w:t>C</w:t></w:r></w:p>";
            var path = docs.input(para("X") + para("P") + para("R") + anchored, "", xml, parts, page, STYLES);
            try (var file = docs.pdf(DocxDocument.open(path))) {
                var y = positions(file, true);
                require(Math.abs(y.get("X") - 21.6) < .1 && Math.abs(y.get("P") - 84.6) < .1
                                && Math.abs(y.get("R") - 96.6) < .1 && Math.abs(y.get("C") - 108.6) < .1,
                        "负偏移的上下环绕图应只把相交的两行移至图下 " + y);
            }
            // Arial 11 磅、115% 行距。七行后旧版锚点舍入至 113.8 磅，移开一个 twip 即可不碰前文。
            String diagram = rectangle(wrap, 42, 40, 0);
            for (int dy : new int[]{0, 635}) {
                var image = diagram.replace("<wp:posOffset>0</wp:posOffset></wp:positionV>",
                        "<wp:posOffset>" + dy + "</wp:posOffset></wp:positionV>");
                var body = para("P").repeat(6) + para("R") + "<w:p>" + image + "<w:r><w:t>C</w:t></w:r></w:p>";
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", xml, parts, page, font)))) {
                    var y = positions(file, true);
                    float distance = mode == 14 && dy == 0 ? 14.55f : 54.55f;
                    require(Math.abs(y.get("C") - y.get("R") - distance) < .1f,
                            "上下环绕需按兼容模式判断前一行是否与图框相交 " + mode + " " + dy + " " + y);
                }
            }
            // 图顶距锚点后的下一行约 16 磅。新版允许下留白和段后距与图片相交。
            var spaced = STYLES.replace("Calibri", "Times New Roman").replace("w:val=\"18\"", "w:val=\"22\"")
                    .replace("w:line=\"240\" w:lineRule=\"exact\"", "w:line=\"360\" w:lineRule=\"auto\"");
            var picture = "<w:p>" + rectangle(wrap, 42, 60, 35) + "</w:p>";
            for (int after : new int[]{0, 160}) {
                var blank = "<w:p><w:pPr><w:spacing w:after=\"" + after + "\"/></w:pPr></w:p>";
                var body = para("A") + picture + blank + para("B");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", xml, parts, page, spaced)))) {
                    var y = positions(file, true);
                    float shift = mode == 14 ? 19 + after / 20f : 0;
                    require(Math.abs(y.get("B") - y.get("A") - 114 - shift) < .15f,
                            "上下环绕应按相同行高规则判断图前的空段与锚点段 " + mode + " " + after + y);
                }
            }
            // 图下正好剩一行时，新版允许同页的 X、B 分处图的两侧。少一磅就要一起移页。
            var kept = para("A") + "<w:p>" + rectangle(wrap, 42, 60, 28) + "<w:r><w:t>P</w:t></w:r></w:p>"
                    + "<w:p><w:pPr><w:keepNext/><w:spacing w:after=\"160\"/></w:pPr><w:r><w:t>X</w:t></w:r></w:p>"
                    + para("B") + para("C");
            for (int room : new int[]{111, 112}) {
                var paper = PAGE.replace("2400", Integer.toString((room + 24) * 20));
                try (var file = docs.pdf(DocxDocument.open(docs.input(kept, "", xml, parts, paper, STYLES)))) {
                    boolean fits = mode == 15 && room == 112;
                    require(file.getNumberOfPages() == 2 && text(file, 1).equals(fits ? "APXB" : "AP")
                                    && text(file, 2).equals(fits ? "C" : "XBC"),
                            "与下段同页应考虑图片两侧的可用空间 " + mode + " " + room + " " + text(file, 1));
                }
            }
            // 图顶只压到倍数行距中的留白时，新版允许锚点行留在图上。
            var above = "<w:p>" + rectangle(wrap, 42, 40, 13) + "<w:r><w:t>A</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(above, "", xml, parts, page, font)))) {
                var y = positions(file, true);
                require((y.get("A") < 25) == (mode == 15), "上下环绕的下留白处理与兼容模式不符 " + y);
            }
        }
    }

    private void bidiWrap() throws IOException {
        // 旧版的栏相对标记取物理左端。即使正文从图右侧起排，左侧只要有 18 磅就仍是可写区。
        for (int twips : new int[]{359, 360, 361, 1560}) {
            String wrap = rectangle(SQUARE_WRAP, 36, 22, 0)
                    .replace("distR=\"63500\"", "distR=\"0\"").replaceFirst("<wp:posOffset>0", "<wp:posOffset>" + twips * 635);
            String tag = rectangle("<wp:wrapNone/>", 9, 8, 1).replace("126599", "DD2222");
            var old = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"14\"");
            var source = docs.input("<w:p><w:pPr><w:bidi/></w:pPr>" + wrap + tag + "</w:p>", "",
                    rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", old.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var image = new PDFRenderer(file).renderImage(0);
                int x = twips < 360 ? 70 : 16;
                require((image.getRGB(x, 17) & 0xffffff) == 0xdd2222,
                        "双向段落的无环绕标记应相对栏的物理左端定位 " + twips);
            }
        }
        // 版心 12..228，居中锚图占 90..126。两个行内块要先排右侧，再排左侧。
        String center = rectangle(SQUARE_WRAP, 36, 22, 0)
                .replace("distR=\"63500\"", "distR=\"0\"").replaceFirst("<wp:posOffset>0", "<wp:posOffset>990600");
        String first = rectangle("", 89, 12, 0).replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                .replace("</wp:anchor>", "</wp:inline>").replace("126599", "2222DD");
        String second = first.replace("1130300", "800100").replace("2222DD", "DD2222");
        for (boolean opposite : List.of(false, true)) {
            String spaces = "<w:r><w:rPr><w:rFonts w:ascii=\"Courier New\" w:cs=\"Courier New\"/>"
                    + "<w:sz w:val=\"20\"/><w:szCs w:val=\"20\"/><w:rtl w:val=\"" + (opposite ? 0 : 1)
                    + "\"/></w:rPr><w:t xml:space=\"preserve\">" + " ".repeat(14) + "</w:t></w:r>";
            String body = "<w:p><w:pPr><w:bidi/><w:jc w:val=\"center\"/><w:spacing w:line=\"240\" w:lineRule=\"auto\"/>"
                    + "</w:pPr>" + center + first + spaces + second + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var image = new PDFRenderer(file).renderImage(0);
                if (opposite) {
                    require((image.getRGB(125, 39) & 0xffffff) == 0x2222dd && (image.getRGB(95, 51) & 0xffffff) == 0xdd2222,
                            "反向空格应参与首词宽度和对齐，两个行内块从图下开始");
                } else {
                    require((image.getRGB(135, 17) & 0xffffff) == 0x2222dd && (image.getRGB(25, 17) & 0xffffff) == 0xdd2222,
                            "双向段落应从右向左使用同一行的两个可写区");
                }
            }
        }
    }

    private void contourGaps(String through) throws IOException {
        // 栏顶 70.85，图锚点 85.85，末行 235.85。高 91.75 的轮廓在 90 磅两侧，相邻坐标仅差约 0.004 磅。
        record Edge(int mode, int y, int extraEmu, int x) {}
        String paper = PAGE.replace("2400", "7200").replace("top=\"240\"", "top=\"1417\"");
        String lines = STYLES.replace("line=\"240\"", "line=\"300\"");
        for (var edge : List.of(new Edge(14, 21188, 127, 12), new Edge(14, 21189, 0, 82),
                new Edge(14, 21188, 635, 12), new Edge(15, 21188, 635, 82))) {
            String contour = through.replace("y=\"21600\"", "y=\"" + edge.y() + "\"");
            String shape = rectangle(contour, 65, 92, 60).replace("cy=\"1168400\"", "cy=\"1165225\"")
                    .replace(">762000<", ">" + (762000 + edge.extraEmu()) + "<");
            String lead = para("P") + "<w:p>" + shape + "<w:r><w:t>A</w:t></w:r></w:p>"
                    + "<w:p><w:pPr><w:spacing w:line=\"2700\" w:lineRule=\"exact\"/></w:pPr><w:r><w:t>B</w:t></w:r></w:p>";
            var settings = new String(MODERN, UTF_8).replace("\"15\"", "\"" + edge.mode() + "\"").getBytes(UTF_8);
            var doc = docs.input(lead + para("C"), "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings), paper, lines);
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("C") - edge.x()) < .1,
                        "轮廓相对高度和偏移分别量化后与行顶求交 " + edge + x);
            }
        }
        String square = SQUARE_WRAP;
        String narrow = rectangle(through, 32, 8, 14).replace("bothSides", "left")
                .replace("<wp:posOffset>0", "<wp:posOffset>101600");
        String first = rectangle(through, 80, 8, 14);
        String last = rectangle(through, 118, 8, 14).replace("<wp:posOffset>0", "<wp:posOffset>1244600");
        record Gap(int mode, String run, float x, float y) {}
        // 旧版左侧只有 8pt 时，只有方形环绕能回到右侧。新版 18pt 窄缝取决于左侧图形的环绕类型。
        for (var gap : List.of(new Gap(14, narrow, 12, 33.6f),
                new Gap(14, narrow.replace(through.replace("bothSides", "left"), square.replace("bothSides", "left")), 52, 21.6f),
                new Gap(14, rectangle(through, 207, 8, 14), 219, 21.6f),
                new Gap(14, rectangle(through, 208, 8, 14), 12, 33.6f),
                new Gap(15, first.replace(through, square) + last, 92, 21.6f),
                new Gap(15, first + last.replace(through, square), 12, 33.6f))) {
            String run = gap.run().replace("paragraph", "page").replace("distR=\"63500\"", "");
            String body = "<w:p>" + run + "<w:r><w:t>i</w:t></w:r></w:p>";
            var options = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + gap.mode() + "\"");
            var source = docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", options.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                float x = positions(file).get("i"), y = positions(file, true).get("i");
                require(Math.abs(x - gap.x()) < .1 && Math.abs(y - gap.y()) < .1,
                        "侧边和图间窄缝须按相邻轮廓排字 " + gap.mode() + " " + x + "/" + y);
            }
        }
    }

    private void transformedContours() throws IOException {
        // Word 实测。108 × 72 的 L 形轮廓位于 (46,77)，第 H、L、R 行从上到下穿过不同截面。
        String polygon = """
                <wp:wrapTight wrapText="right"><wp:wrapPolygon edited="1">
                  <wp:start x="0" y="0"/><wp:lineTo x="7200" y="0"/><wp:lineTo x="7200" y="12000"/>
                  <wp:lineTo x="21600" y="12000"/><wp:lineTo x="21600" y="21600"/>
                  <wp:lineTo x="0" y="21600"/><wp:lineTo x="0" y="0"/>
                </wp:wrapPolygon></wp:wrapTight>
                """;
        String tight = rectangle(polygon, 108, 72, 77).replace("paragraph", "page").replace("column", "page")
                .replace("<wp:posOffset>0", "<wp:posOffset>584200").replace("distR=\"63500\"", "")
                .replaceFirst("(?s)<wps:wsp>.*?</wps:wsp>", "%s");
        String through = tight.replace("wrapTight", "wrapThrough");
        String ext = "<a:off x=\"0\" y=\"0\"/><a:ext cx=\"1371600\" cy=\"914400\"/>";
        String shape = """
                <wps:wsp><wps:spPr><a:xfrm %s>%s</a:xfrm><a:custGeom><a:pathLst><a:path w="108" h="72">
                  <a:moveTo><a:pt x="0" y="0"/></a:moveTo><a:lnTo><a:pt x="36" y="0"/></a:lnTo>
                  <a:lnTo><a:pt x="36" y="40"/></a:lnTo><a:lnTo><a:pt x="108" y="40"/></a:lnTo>
                  <a:lnTo><a:pt x="108" y="72"/></a:lnTo><a:lnTo><a:pt x="0" y="72"/></a:lnTo><a:close/>
                </a:path></a:pathLst></a:custGeom><a:solidFill><a:srgbClr val="126599"/></a:solidFill></wps:spPr></wps:wsp>
                """;
        String group = """
                <wpg:wgp xmlns:wpg="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup">
                  <wpg:grpSpPr><a:xfrm %s>%s<a:chOff x="0" y="0"/><a:chExt cx="1371600" cy="914400"/>
                  </a:xfrm></wpg:grpSpPr>%s</wpg:wgp>
                """;
        String quarter = "rot=\"5400000\"", tilt = "rot=\"1800000\"";
        String child = shape.formatted(quarter + " flipH=\"1\"", ext);
        String cropped = """
                <pic:pic><pic:blipFill><a:blip r:embed="pic"/><a:srcRect l="10000" t="5000" r="20000" b="15000"/>
                </pic:blipFill><pic:spPr><a:xfrm %s>%s</a:xfrm><a:prstGeom prst="rect"/></pic:spPr></pic:pic>
                """.formatted(quarter, ext);
        var image = new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB);
        var parts = Map.of("word/settings.xml", MODERN, "word/p.png", PictureRegion.png(image).bytes());
        String rels = rel("cfg", "settings", "settings.xml") + rel("pic", "image", "p.png");
        String page = PAGE.replace("4800", "6000").replace("2400", "4800").replace("\"240\"", "\"360\"");
        String style = STYLES.replace("w:line=\"240\"", "w:line=\"160\"").replace("val=\"18\"", "val=\"14\"");
        record Probe(String run, float h, float l, float r) {}
        // 锁定画布把全部内部图元拟合到 wp 外框，内部变换不改变外层环绕。普通组仍按组的变换绕排。
        String canvas = """
                <lc:lockedCanvas xmlns:lc="http://schemas.openxmlformats.org/drawingml/2006/lockedCanvas">
                  <a:grpSpPr><a:xfrm %s>%s<a:chOff x="50800" y="25400"/><a:chExt cx="1828800" cy="685800"/>
                  </a:xfrm></a:grpSpPr><a:sp><a:spPr><a:xfrm rot="5400000" flipH="1">
                    <a:off x="177800" y="114300"/><a:ext cx="1346200" cy="444500"/></a:xfrm>
                    <a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="126599"/></a:solidFill>
                  </a:spPr></a:sp></lc:lockedCanvas>
                """;
        for (var probe : List.of(new Probe(tight.formatted(shape.formatted(quarter, ext)), 136, 96, 96),
                new Probe(through.formatted(shape.formatted(tilt + " flipV=\"1\"", ext)), 118.35f, 164.75f, 18),
                new Probe(tight.formatted(group.formatted("", ext, child)), 82, 82, 18),
                new Probe(tight.formatted(group.formatted(tilt, ext, child)), 101.71f, 93.74f, 138.67f),
                new Probe(through.formatted(canvas.formatted(tilt + " flipV=\"1\"", ext)), 82, 82, 18),
                new Probe(tight.formatted(canvas.formatted(quarter + " flipH=\"1\"", ext)), 82, 82, 18),
                new Probe(tight.formatted(cropped), 136, 96, 96),
                new Probe(tight.replace("y=\"21600\"", "y=\"27000\"").formatted(shape.formatted("", ext)), 82, 82, 154))) {
            var body = new StringBuilder();
            for (char c = 'A'; c <= 'Y'; c++) {
                body.append("<w:p>").append(c == 'A' ? probe.run() : "")
                        .append("<w:r><w:t>").append(c).append("</w:t></w:r></w:p>");
            }
            try (var file = docs.pdf(DocxDocument.open(docs.input(body.toString(), "", rels, parts, page, style)))) {
                var x = positions(file);
                require(file.getNumberOfPages() == 1 && x.size() == 25 && Math.abs(x.get("H") - probe.h()) < .1f
                                && Math.abs(x.get("L") - probe.l()) < .1f && Math.abs(x.get("R") - probe.r()) < .1f,
                        "轮廓只随宿主变换一次，子图变换或裁剪不能改写环绕点 " + probe.h() + "/" + probe.l() + "/" + probe.r() + x);
            }
        }
    }

    private void inlineWrapHeight(String square) throws IOException {
        // 初估空行不到 15 磅，32 磅的行内图才会碰到左侧障碍。图右还剩 121 磅。
        String side = rectangle(square, 90, 26, 15);
        String image = rectangle("", 120, 32, 0)
                .replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                .replace("</wp:anchor>", "</wp:inline>").replace("126599", "CC0000");
        String p = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>";
        for (int mode : new int[]{14, 15}) for (int extra : new int[]{-1, 0, 1}) {
            var inline = image.replace("1524000", Integer.toString(121 * 12700 + extra * 635));
            var options = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + mode + "\"");
            var src = docs.input(p + side + inline + "</w:p>" + para("Z"), "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", options.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(src))) {
                boolean below = mode == 15 && extra > 0;
                var raster = new PDFRenderer(file).renderImage(0);
                require((raster.getRGB(below ? 20 : 180, below ? 60 : 18) & 0xffffff) == 0xcc0000
                                && Math.abs(positions(file, true).get("Z") - (below ? 94.6 : 53.6)) < .1,
                        "行内图应按实收行高和版本选择侧面或下方 " + mode + "/" + extra);
            }
        }
        // 全行 196 磅，侧带 121 磅只能到软连字符。去掉行内图的前缀恢复全宽后仍应显示选中的横线。
        String face = MONO_10;
        String word = "A".repeat(17);
        String hint = "<w:r><w:t>" + word + "</w:t><w:softHyphen/><w:t>BBBB</w:t></w:r>";
        for (boolean beside : List.of(false, true)) {
            String body = p + (beside ? side : "") + hint + image.replace("1524000", "889000") + "</w:p>" + para("Z");
            var source = docs.input(body, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN), PAGE, face);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var y = positions(file, true);
                require(text(file, 1).equals(word + (beside ? "-" : "") + "BBBBZ")
                                && (y.get("B") > y.get("A")) == beside
                                && (!beside || y.get("A").equals(y.get("-"))) && y.get("Z") > y.get("B"),
                        "短前缀重新对齐时应保留选中的软连字符 " + beside + " " + y);
            }
        }
        // 混排大字与小图不放大轮廓步距，超出行高的行内图才提供新的实物下限。
        String shape = """
                <wp:wrapTight wrapText="bothSides"><wp:wrapPolygon>
                  <wp:start x="0" y="0"/><wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/>
                  <wp:lineTo x="21600" y="0"/><wp:lineTo x="0" y="0"/>
                </wp:wrapPolygon></wp:wrapTight>
                """;
        String large = "<w:r><w:rPr><w:sz w:val=\"32\"/></w:rPr><w:t>A</w:t></w:r>";
        for (int h : new int[]{0, 2}) for (int size : new int[]{0, 2, 18}) {
            var inline = size == 0 ? "" : rectangle("", 16, size, 0)
                    .replaceFirst("(?s)<wp:anchor.*?<wp:extent", "<wp:inline><wp:extent")
                    .replace("</wp:anchor>", "</wp:inline>");
            var body = p + rectangle(shape, 216, h, 4) + large + inline + "</w:p>" + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var y = positions(file, true);
                require(Math.abs(y.get("A") - (size == 18 ? 48 : 38.22)) < .1,
                        "实际相交范围与轮廓步距 " + h + "/" + size + " " + y);
            }
        }
        for (var align : List.of("left", "center")) {
            var start = p.replace("</w:pPr>", "<w:jc w:val=\"" + align + "\"/></w:pPr>");
            var body = start + side + "<w:r><w:t>A</w:t></w:r>" + image + "</w:p>" + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.modern(body)))) {
                var y = positions(file, true);
                require(Math.abs(positions(file).get("A") - (align.equals("left") ? 12 : 117.4)) < .1
                                && y.get("A") < 22 && y.get("Z") > 64 && y.get("Z") < 65
                                && (new PDFRenderer(file).renderImage(0).getRGB(180, 30) & 0xffffff) == 0xcc0000,
                        "高图转入次行后首行保留已定断点，按自己的行高恢复对齐 " + y);
            }
        }
    }

    // 同一个空锚段，分节符可落在本段、后一空段，或根本不存在。合并空段后仍须分得清。
    private void sectionAnchorMark() throws IOException {
        String marker = "<w:pPr><w:sectPr>" + PAGE + "</w:sectPr></w:pPr>";
        String join = "<w:type w:val=\"continuous\"/>";
        for (int offset : new int[]{0, 1}) {
            String box = rectangle(SQUARE_WRAP, 216, 32, 1)
                    .replace("<wp:posOffset>12700", "<wp:posOffset>" + offset * 635);
            for (String kind : List.of("ordinary", "attached", "separate", "text")) {
                boolean separate = kind.equals("separate");
                boolean ordinary = kind.equals("ordinary");
                boolean visible = kind.equals("text");
                String body = "<w:p>" + (ordinary || separate ? "" : marker) + box
                        + (visible ? "<w:r><w:t>A</w:t></w:r>" : "") + "</w:p>"
                        + (separate ? "<w:p>" + marker + "</w:p>" : "") + para("Z");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, ordinary ? "" : join,
                        rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN))))) {
                    var y = positions(file, true);
                    double bottom = 12 + offset / 20.0 + 32;
                    boolean shares = offset > 0 && kind.equals("attached");
                    require(file.getNumberOfPages() == 1 && text(file, 1).equals(visible ? "AZ" : "Z")
                                    && Math.abs(y.get("Z") - bottom - 9.6 - (shares ? 0 : 12)) < .15
                                    && (!visible || Math.abs(y.get("A") - bottom - 9.6) < .15)
                                    && (new PDFRenderer(file).renderImage(0).getRGB(24, 24) & 0xffffff) == 0x126599,
                            "连续分节标记与浮图上沿，后文仍按图底避让 " + kind + "/" + offset + " " + y);
                }
            }
        }
    }

    private void wrapping() throws IOException {
        sectionAnchorMark();
        transformedContours();
        abovePicture();
        bidiWrap();
        String fullPage = rectangle("<wp:wrapTopAndBottom/>", 200, 100, 12).replace("paragraph", "page");
        try (var file = docs.pdf(DocxDocument.open(docs.modern("<w:p>" + fullPage + "<w:r><w:t>A</w:t></w:r></w:p>")))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 1 && Math.abs(y.get("A") - 117.6f) < .1,
                    "版心已满时同段内容应从版心底部开始，不得挤回框顶 " + y);
        }

        // 两框之间只剩 10 pt。兼容模式 14 接受窄缝，后段相对栏的锚点也随行首移动。
        String narrowWrap = """
                <wp:wrapThrough wrapText="bothSides"><wp:wrapPolygon>
                  <wp:start x="0" y="0"/><wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/>
                  <wp:lineTo x="21600" y="0"/><wp:lineTo x="0" y="0"/>
                </wp:wrapPolygon></wp:wrapThrough>
                """;
        contourGaps(narrowWrap);
        String narrowLeft = rectangle(narrowWrap, 80, 48, 12).replace("paragraph", "page").replace("distR=\"63500\"", "");
        String label = rectangle(narrowWrap, 32, 20, 98).replace("paragraph", "page")
                .replace("<wp:posOffset>0", "<wp:posOffset>190500")
                .replace("</wps:wsp>", "<wps:txbx><w:txbxContent>" + para("B") + "</w:txbxContent></wps:txbx>"
                        + "<wps:bodyPr lIns=\"0\" tIns=\"0\" rIns=\"0\" bIns=\"0\"/></wps:wsp>");
        for (int edge : new int[]{138, 140}) {
            // 左边缘在 102 pt。宽 140 时右边缘超纸 2 pt，旧版会向左收回，缝只剩 8 pt。
            var right = rectangle(narrowWrap, edge, 48, 12).replace("paragraph", "page")
                    .replace("<wp:posOffset>0", "<wp:posOffset>1143000");
            // 负缩进只能借用栏外的空白，不应反过来扩大两幅图中间所需的宽度。
            for (int mode : new int[]{14, 15}) for (int indent : new int[]{0, -520}) {
                String start = indent == 0 ? "<w:p>" : "<w:p><w:pPr><w:ind w:left=\"" + indent + "\"/></w:pPr>";
                String narrowBody = start + narrowLeft + right + "</w:p>" + start + label + "</w:p>" + para("M");
                var options = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + mode + "\"");
                var source = docs.input(narrowBody, "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", options.getBytes(UTF_8)));
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    var x = positions(file);
                    boolean fits = mode == 14 && edge == 138;
                    // 轮廓下沿仍占据相接的行顶。M 下移后左边只剩 15pt，旧版足以排入，新版用右侧。
                    var y = positions(file, true);
                    require(Math.abs(x.get("M") - (fits ? 92 : mode == 14 ? 12 : 64)) < .1
                                    && Math.abs(y.get("M") - (fits ? 45.6f : 105.6f)) < .1
                                    && Math.abs(x.get("B") - (fits ? 107 : 27)) < .1,
                            "紧密环绕区与后段栏起点错误 " + mode + " " + edge + " " + indent + " " + x);
                }
            }
        }
        // 前段的 P 要给后面的定页框让位。再后一段的两个标签共用该处的栏起点。
        var narrowRight = rectangle(narrowWrap, 138, 48, 12).replace("paragraph", "page")
                .replace("<wp:posOffset>0", "<wp:posOffset>1143000");
        var label2 = label.replace(">B<", ">C<").replace(">190500<", ">850900<");
        var settings14 = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"14\"");
        for (var prefix : List.of("", para("P"))) {
            var sample = prefix + "<w:p>" + narrowLeft + narrowRight + "</w:p><w:p>" + label + label2 + "</w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(sample, "", rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings14.getBytes(UTF_8)))))) {
                var x = positions(file);
                require((prefix.isEmpty() || Math.abs(x.get("P") - 92) < .1)
                                && Math.abs(x.get("B") - 107) < .1 && Math.abs(x.get("C") - 159) < .1,
                        "定页图形回排或同段多锚点的栏起点错误 " + x);
            }
        }

        String square = SQUARE_WRAP;
        shapeAnchors(square);
        // 页眉的图框高 48 磅。轮廓只占上方 10 磅时，12 磅处的正文不受影响。
        for (boolean shortContour : List.of(false, true)) {
            String wrap = shortContour ? narrowWrap.replace("y=\"21600\"", "y=\"4500\"") : narrowWrap;
            String header = """
                    <w:hdr xmlns:w="%s" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                      xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing">
                      <w:p>%s</w:p></w:hdr>
                    """.formatted(W, rectangle(wrap, 100, 48, 0).replace("paragraph", "page"));
            var source = docs.input(para("A"), "<w:headerReference w:type=\"default\" r:id=\"h\"/>",
                    rel("h", "header", "header.xml") + rel("cfg", "settings", "settings.xml"),
                    Map.of("word/header.xml", header.getBytes(UTF_8), "word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require(Math.abs(x.get("A") - (shortContour ? 12 : 117)) < .1f, "页眉环绕轮廓挤窄了正文 " + x);
            }
        }
        adjacentAnchors(narrowWrap.replace("wrapThrough", "wrapTight"));
        inlineWrapHeight(square);
        wrapPitch(square, narrowWrap);
        wrappedIndent(square);
        for (int y : new int[]{0, 14}) {
            for (String rest : List.of("", "<w:t>B</w:t>")) {
                var start = "<w:p>" + rectangle(square, 80, 40, y);
                var entry = start + "<w:r><w:t>A</w:t><w:br w:clear=\"all\"/>" + rest + "</w:r></w:p>";
                try (var file = docs.pdf(DocxDocument.open(docs.modern(entry + para("Z"))))) {
                    var pos = positions(file, true);
                    require(Math.abs(pos.get("Z") - pos.get("A") - (y == 0 ? 52 : 24)) < .05,
                            "clear=all 应清除当前行绕排，下一行才遇到的图片仍允许侧排 " + pos);
                }
            }
        }

        // 正文宽 216 磅，矩形右距 5 磅。图侧剩余 18 磅能容下段末换行后的空行。
        for (int width : new int[]{193, 194, 216}) {
            String trailing = "<w:p>" + rectangle(square, width, 18, 14) + "<w:r><w:t>A</w:t><w:br/></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(trailing + para("Z"))))) {
                var y = positions(file, true);
                require(Math.abs(y.get("Z") - y.get("A") - (width == 193 ? 24 : 44)) < .05,
                        "末尾空行只在图侧无处可排时下移 " + width + " " + y);
            }
        }

        String body = para("A") + "<w:p>" + rectangle(square, 80, 23, -1)
                + "<w:r><w:t>B</w:t></w:r></w:p>" + para("C") + para("D");
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            var x = positions(file);
            require(Math.abs(x.get("A") - 97) < .1 && Math.abs(x.get("B") - 97) < .1
                    && Math.abs(x.get("C") - 97) < .1 && Math.abs(x.get("D") - 12) < .1,
                    "向上环绕未覆盖前段，或下方没有恢复版心宽度");
        }
        String across = para("A").repeat(4) + "<w:p>" + rectangle(square, 216, 24, 36)
                + "<w:r><w:t>B</w:t></w:r></w:p>" + para("C") + para("D").repeat(6) + para("E");
        var columns = "<w:cols w:num=\"2\" w:space=\"240\"/>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(across, columns, "", Map.of())))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("AAAABCDDDDDD")
                    && text(file, 2).equals("E"), "通栏浮图未贴合版心下缘或后栏文字与浮图重叠 " + text(file, 1));
        }
        // 上下环绕的同名间距只读锚点。图在行顶下方 16 磅，图上留 6 磅后首行必须移到图下。
        for (boolean anchored : List.of(false, true)) {
            String six = " distT=\"76200\" distB=\"76200\"";
            String pad = anchored ? " distT=\"0\" distB=\"0\"" : six;
            String diagram = rectangle("<wp:wrapTopAndBottom" + pad + "/>", 42, 20, 16);
            if (anchored) diagram = diagram.replace("<wp:anchor ", "<wp:anchor" + six + " ");
            var content = "<w:p>" + diagram + "<w:r><w:t>A</w:t></w:r></w:p>" + para("B");
            var rendered = DocxDocument.open(docs.input(content, "", "", Map.of()));
            try (var file = docs.pdf(rendered)) {
                var y = positions(file, true);
                require(Math.abs(y.get("A") - (anchored ? 63.6 : 21.6)) < .1
                                && Math.abs(y.get("B") - (anchored ? 75.6 : 57.6)) < .1,
                        "上下环绕的图文间距应来自锚点 " + y);
            }
        }
        // 上方只能放下文字本身时，段后距同样参与碰撞判断。下方还要留出图形效果的 2.5 磅。
        String centered = rectangle("<wp:effectExtent b=\"31750\"/><wp:wrapTopAndBottom/>", 42, 20, 16);
        for (int after : new int[]{0, 120}) {
            String p = "<w:p><w:pPr><w:spacing w:after=\"" + after + "\"/></w:pPr>" + centered
                    + "<w:r><w:t>A</w:t></w:r></w:p>";
            var wrapped = DocxDocument.open(docs.input(p + para("B"), "", "", Map.of()));
            try (var file = docs.pdf(wrapped)) {
                var y = positions(file, true);
                require(Math.abs(y.get("A") - (after == 0 ? 21.6 : 60.1)) < .1
                        && Math.abs(y.get("B") - (after == 0 ? 60.1 : 78.1)) < .1,
                        "上下环绕未考虑段后距，或图形跟随被挪动的行错位 " + y);
            }
        }
        String grid = "<w:tbl><w:tblGrid><w:gridCol w:w=\"3960\"/></w:tblGrid>";
        String fixed = grid.replace("<w:tbl>", "<w:tbl><w:tblPr><w:tblLayout w:type=\"fixed\"/></w:tblPr>");
        // 单元格 x=12..228，图宽 40、右侧效果 4。环绕时右边界为 224，不能再扣文字距离。
        String fullCell = fixed.replace("3960", "4320").replace("</w:tblPr>",
                "<w:tblCellMar><w:left w:w=\"100\" w:type=\"dxa\"/><w:right w:w=\"100\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr>");
        for (String vertical : List.of("margin", "paragraph")) {
            for (boolean wrapped : List.of(true, false)) {
                String shape = rectangle("<wp:effectExtent l=\"25400\" r=\"50800\"/>"
                                + (wrapped ? square : "<wp:wrapNone/>"), 40, 12, 6)
                        .replace("relativeFrom=\"column\"", "relativeFrom=\"margin\"")
                        .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"" + vertical + "\"")
                        .replaceFirst("<wp:posOffset>0", "<wp:posOffset>2286000");
                String content = fullCell + row("<w:trHeight w:val=\"720\"/>", "<w:p>" + shape + "</w:p>") + "</w:tbl>";
                var layout = DocxDocument.open(docs.modern(content));
                try (var file = docs.pdf(layout)) {
                    var image = new PDFRenderer(file).renderImage(0, 1);
                    require(((image.getRGB(185, 23) & 0xffffff) == 0x126599) == wrapped
                                    && ((image.getRGB(225, 23) & 0xffffff) == 0x126599) != wrapped,
                            "格内浮图与边界不符 " + vertical + "/" + wrapped);
                }
            }
        }
        // 后段的浮图上移到首行。两种模式都要让开文字，只有旧版跟随首行移动无环绕图。
        String note = rectangle("<wp:wrapNone/>", 32, 20, 0).replaceFirst(
                "<wp:posOffset>0", "<wp:posOffset>1016000")
                .replace("</wps:wsp>", "<wps:txbx><w:txbxContent>" + para("V") + "</w:txbxContent></wps:txbx>"
                        + "<wps:bodyPr lIns=\"0\" tIns=\"0\" rIns=\"0\" bIns=\"0\"/></wps:wsp>");
        for (int mode : new int[]{14, 15}) {
            for (int offset : new int[]{-24, -12, 0}) {
                String badge = rectangle(narrowWrap, 40, 32, offset);
                String cell = "<w:p>" + note + "</w:p>" + para("W") + "<w:p>" + badge + "</w:p>";
                String table = fixed + row("", cell) + row("", para("Z")) + "</w:tbl>";
                var options = new String(MODERN, UTF_8).replace("w:val=\"15\"", "w:val=\"" + mode + "\"");
                var source = docs.input(table, "", rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", options.getBytes(UTF_8)));
                try (var file = docs.pdf(DocxDocument.open(source))) {
                    var x = positions(file);
                    float left = x.get("Z");
                    require(Math.abs(x.get("W") - left - (offset < 0 ? 45 : 0)) < .1
                                    && Math.abs(x.get("V") - left - 80 - (mode == 14 && offset == -24 ? 45 : 0)) < .1,
                            "格内浮图应按实际覆盖的段落及兼容模式避让 " + mode + "/" + offset + " " + x);
                }
            }
        }
        for (String wrap : new String[]{square, "<wp:wrapNone/>", "<wp:wrapTopAndBottom/>"}) {
            String cell = "<w:p>" + rectangle(wrap, 40, 40, 0) + "<w:r><w:t>H</w:t></w:r></w:p>" + para("I");
            body = fixed + row("", cell) + "</w:tbl>" + para("J");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                var y = positions(file, true);
                var x = positions(file);
                float end = wrap.equals(square) ? 61.6f : wrap.contains("None") ? 45.6f : 85.6f;
                require(Math.abs(y.get("J") - end) < .1 && Math.abs(y.get("I") - y.get("H") - 12) < .1
                                && Math.abs(x.get("I") - x.get("H")) < .1 && (x.get("I") > 50) == wrap.equals(square),
                        "表格内浮图的环绕、行高或后续段落未随环绕方式变化 " + wrap + " x=" + x + " y=" + y);
            }
        }
        String colorBlanks = """
                <w:r><w:rPr><w:highlight w:val="yellow"/></w:rPr><w:t xml:space="preserve">%s</w:t></w:r>
                """.formatted(" ".repeat(48));
        for (boolean draw : new boolean[]{false, true}) {
            String cell = "<w:p>" + rectangle(square, 144, 40, 0) + colorBlanks + "</w:p>" + para("K");
            var options = new String(MODERN, UTF_8).replace("<w:compat>",
                    draw ? "<w:compat><w:ulTrailSpace/>" : "<w:compat>");
            var source = docs.input(fixed + row("", cell) + "</w:tbl>" + para("L"), "",
                    rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", options.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                var y = positions(file, true);
                require(x.get("K") > 156 && y.get("K") < 37 && y.get("L") < 65,
                        "格内高亮空格不能作为整词把后续文字推到浮图下方 " + x + y);
                var raster = new PDFRenderer(file).renderImage(0, 2);
                require(((raster.getRGB(370, 34) & 0xffffff) == 0xffff00) == draw
                                && (raster.getRGB(430, 34) & 0xffffff) == 0xffffff,
                        "行尾高亮应遵守 ulTrailSpace 并止于本格右缘 " + draw);
            }
        }

        // 只有一个字母的自动宽度列放不下图文并排，Word 会把这两段都移到图下。
        String narrow = "<w:p>" + rectangle(square, 40, 40, 0) + "<w:r><w:t>H</w:t></w:r></w:p>" + para("I");
        body = grid + row("", narrow) + "</w:tbl>" + para("J");
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
            var y = positions(file, true);
            require(Math.abs(y.get("H") - 61.6) < .1 && Math.abs(y.get("J") - 85.6) < .1,
                    "窄列内图片旁放不下文字时应改为上下排列");
        }
        String tight = """
                <wp:wrapTight wrapText="bothSides"><wp:wrapPolygon edited="0">
                  <wp:start x="0" y="0"/><wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/>
                  <wp:lineTo x="21600" y="0"/><wp:lineTo x="0" y="0"/>
                </wp:wrapPolygon></wp:wrapTight>
                """;
        String frame = rectangle(tight, 216, 25, 1);
        String shaded = "<w:p><w:pPr><w:shd w:val=\"clear\" w:fill=\"E3DFEE\"/></w:pPr>"
                + frame.replace("<wp:anchor ", "<wp:anchor behindDoc=\"1\" ")
                + "<w:r><w:t>P</w:t></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(shaded, "", "", Map.of())))) {
            var page = new PDFRenderer(file).renderImage(0);
            require((page.getRGB(50, 20) & 0xffffff) == 0x126599
                    && (page.getRGB(50, 54) & 0xffffff) == 0xe3dfee, "避让浮图时段落底纹只能填充文字区域");
        }
        String shadeStart = "<w:p><w:pPr><w:shd w:val=\"clear\" w:fill=\"E3DFEE\"/>"
                + "<w:spacing w:after=\"160\"/></w:pPr>";
        String side = shadeStart + rectangle(square, 80, 42, 0).replace("<wp:anchor ", "<wp:anchor behindDoc=\"1\" ")
                + "<w:r><w:t>N</w:t></w:r></w:p>" + shadeStart + "<w:r><w:t>M</w:t></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(side, "", "", Map.of())))) {
            var page = new PDFRenderer(file).renderImage(0);
            for (int y = 14; y < 50; y++)
                require((page.getRGB(50, y) & 0xffffff) == 0x126599, "同色段落间留白不应覆盖侧边的浮图");
        }
        String clear = frame.replace("<a:solidFill><a:srgbClr val=\"126599\"/></a:solidFill>",
                        "<a:noFill/><a:ln><a:noFill/></a:ln>")
                .replace("</wps:wsp>", "<wps:txbx><w:txbxContent>" + para("F").repeat(4)
                        + "</w:txbxContent></wps:txbx><wps:bodyPr lIns=\"0\" rIns=\"0\" tIns=\"38100\" bIns=\"38100\">"
                        + "<a:spAutoFit/></wps:bodyPr></wps:wsp>");
        for (String picture : new String[]{frame, clear}) {
            body = "<w:p>" + picture + "<w:r><w:t>P</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                float y = positions(file, true).get("P");
                float expected = picture.equals(frame) ? 57.6f : 45.6f;
                require(Math.abs(y - expected) < .2, "紧密环绕必须按整行步进并区分透明文本框，实际基线 " + y);
            }
        }
        for (int height : new int[]{24, 25}) {
            body = para("Z").repeat(6) + "<w:p>" + rectangle(square, 40, height, 0)
                    + "<w:r><w:t>W</w:t></w:r></w:p>";
            for (var legacy : new boolean[]{true, false}) {
                try (var file = docs.pdf(DocxDocument.open(legacy ? docs.input(body, "", "", Map.of()) : docs.modern(body)))) {
                    int page = legacy || height == 24 ? 1 : 2;
                    require(file.getNumberOfPages() == page && text(file, page).endsWith("W"),
                            "图框必须与锚点同页，临界高度 " + height + " 旧版 " + legacy);
                }
            }
        }
        body = "<w:p><w:r><w:t>Y</w:t><w:br/></w:r>" + rectangle("<wp:wrapNone/>", 10, 8, 0) + "</w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
            var image = new PDFRenderer(file).renderImage(0);
            require((image.getRGB(18, 17) & 0xffffff) == 0x126599 && (image.getRGB(18, 28) & 0xffffff) == 0xffffff,
                    "段尾浮图未相对段首定位");
        }
        for (String origin : List.of("paragraph", "line")) {
            var anchored = rectangle("<wp:wrapNone/>", 24, 4, 5)
                    .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"" + origin + "\"");
            var framed = "<w:p><w:pPr><w:pBdr><w:top w:val=\"single\" w:space=\"12\" w:sz=\"8\"/>"
                    + "</w:pBdr></w:pPr>" + anchored + "<w:r><w:t>B</w:t></w:r></w:p>";
            try (var file = docs.pdf(DocxDocument.open(docs.modern(framed)))) {
                var image = new PDFRenderer(file).renderImage(0);
                require((image.getRGB(30, 19) & 0xffffff) == 0x126599
                        && (image.getRGB(30, 32) & 0xffffff) != 0x126599, "段落上框错误下移浮图 " + origin);
            }
        }
    }
}

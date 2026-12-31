package org.docplum.docx.checks.chart;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.drawing.image.PictureRegion;

import org.apache.pdfbox.rendering.PDFRenderer;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.checkMissingSymbols;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.R;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;
import static org.docplum.docx.checks.chart.ChartSamples.BAR_CHART;
import static org.docplum.docx.checks.chart.ChartSamples.DRAWING;
import static org.docplum.docx.checks.chart.ChartSamples.TWO_SERIES;
import static org.docplum.docx.checks.chart.ChartSamples.chartDoc;
import static org.docplum.docx.checks.chart.ChartSamples.chartText;
import static org.docplum.docx.checks.chart.ChartSamples.sameChartImage;

/** 缓存图表的分类、数值、日期和绘制结果。 */
public record ChartRenderChecks(DocxFixtures docs) {
    public void run() throws IOException {
        charts();
    }

    private void chartPictureFills(String drawing, String chart) throws IOException {
        // 同名关系属于不同部件。裁掉左半张诱饵色，保留右半张上蓝下紫，检测图像方向和环形孔洞。
        var stripe = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++)
            stripe.setRGB(x, y, x < 4 ? 0xff0000 : y < 4 ? 0x1177cc : 0x9911cc);
        String point = """
                <c:dPt><c:idx val="1"/><c:spPr><a:blipFill>
                  <a:blip xmlns:r="%s" r:embed="pic"/><a:srcRect l="50000"/><a:stretch><a:fillRect/></a:stretch>
                </a:blipFill></c:spPr></c:dPt>
                """.formatted(R);
        String source = chart.replace("<c:cat>", point + "<c:cat>").replace(">20<", ">0<");
        for (String mode : List.of("pieChart", "doughnutChart", "barChart", "negative", "duplicate", "missing", "zero", "tile")) {
            boolean shown = !List.of("missing", "zero", "tile").contains(mode);
            String spec = source.replace("barChart", shown && !mode.equals("duplicate") ? mode : "pieChart");
            if (mode.equals("negative")) {
                spec = source.replace(">40<", ">-40<").replace("<c:min val=\"0\"", "<c:min val=\"-40\"")
                        .replace("<c:idx val=\"1\"/>", "<c:idx val=\"1\"/><c:invertIfNegative/>");
            }
            if (mode.equals("tile")) spec = spec.replace("<a:stretch><a:fillRect/></a:stretch>", "<a:tile/>");
            if (mode.equals("barChart")) {
                spec = spec.replace("</a:blipFill>", "</a:blipFill><a:ln><a:solidFill>"
                        + "<a:srgbClr val=\"801216\"><a:alpha val=\"50000\"/></a:srgbClr></a:solidFill></a:ln>");
            }
            if (mode.equals("duplicate")) {
                // 第二个系列用相同 c:idx，未声明图片填充。
                String other = chart.substring(chart.indexOf("<c:ser>"), chart.indexOf("</c:ser>") + 8);
                spec = source.replace("</c:barChart>", other + "</c:barChart>");
            }
            if (mode.equals("zero")) spec = spec.replace("<c:idx val=\"1\"", "<c:idx val=\"0\"");
            var files = new HashMap<String, byte[]>();
            files.put("word/charts/chart.xml", spec.getBytes(UTF_8));
            files.put("word/bait.png", PictureRegion.png(stripe.getSubimage(0, 0, 4, 8)).bytes());
            files.put("word/photo.png", PictureRegion.png(stripe).bytes());
            if (!mode.equals("missing")) files.put("word/charts/_rels/chart.xml.rels",
                    rels(rel("pic", "image", "../photo.png")).getBytes(UTF_8));
            String links = rel("chart", "chart", "charts/chart.xml") + rel("pic", "image", "bait.png");
            var doc = DocxDocument.open(docs.input(drawing, "", links, files));
            try (var file = docs.pdf(doc)) {
                var page = new PDFRenderer(file).renderImage(0, 3);
                var blue = new java.awt.Rectangle(-1, -1, -1, -1);
                var purple = new java.awt.Rectangle(-1, -1, -1, -1);
                for (int y = 0; y < page.getHeight(); y++) for (int x = 0; x < page.getWidth(); x++) {
                    int pixel = page.getRGB(x, y) & 0xffffff;
                    if (pixel == 0x1177cc) blue.add(x, y);
                    if (pixel == 0x9911cc) purple.add(x, y);
                    if (pixel == 0xff0000) throw new AssertionError(mode + " 图片裁切或关系归属错误");
                }
                require(blue.isEmpty() != shown && purple.isEmpty() != shown
                                && (!shown || blue.getMaxY() < purple.getMinY()),
                        mode + " 图表数据点图片缺失、方向错误或误用空点 " + blue + " " + purple);
                if (!shown) require(text(file, 1).contains("A&B"), mode + " 丢失其余图表");
                if (mode.equals("doughnutChart")) {
                    var box = blue.union(purple);
                    require((page.getRGB((int) box.getCenterX(), (int) box.getCenterY()) & 0xffffff) == 0xffffff,
                            "环形图图片填充覆盖了孔洞");
                }
                if (shown && !mode.equals("duplicate")) {
                    for (int alpha : new int[]{0, 50000, 100000}) {
                        var modified = spec.replace("r:embed=\"pic\"/>",
                                "r:embed=\"pic\"><a:alphaModFix amt=\"" + alpha + "\"/></a:blip>");
                        files.put("word/charts/chart.xml", modified.getBytes(UTF_8));
                        var sample = DocxDocument.open(docs.input(drawing, "", links, files));
                        pictureOpacity(sample, mode, alpha, page);
                    }
                }
            }
        }
    }

    private void pictureOpacity(DocxDocument doc, String mode, int alpha, BufferedImage opaque) throws IOException {
        try (var copy = docs.pdf(doc)) {
            var raster = new PDFRenderer(copy).renderImage(0, 3);
            if (alpha == 100000) {
                int w = opaque.getWidth(), h = opaque.getHeight();
                require(java.util.Arrays.equals(opaque.getRGB(0, 0, w, h, null, 0, w),
                        raster.getRGB(0, 0, w, h, null, 0, w)), mode + " 全不透明图片不应改变结果");
                return;
            }
            // 在已验证的蓝色区域内抽检红通道，半透明后应由 17 和白底 255 混合为 136。
            int mixed = 0, solid = 0;
            for (int y = 0; y < opaque.getHeight(); y++) for (int x = 0; x < opaque.getWidth(); x++) {
                if ((opaque.getRGB(x, y) & 0xffffff) != 0x1177cc) continue;
                int pixel = raster.getRGB(x, y) & 0xffffff;
                if (pixel == 0x1177cc) solid++;
                if (Math.abs((pixel >> 16) - (alpha == 0 ? 255 : 136)) <= 1) mixed++;
            }
            require(mixed > 20 && solid == 0, mode + " 数据点图片丢失或重复计算透明度 " + alpha);
        }
    }

    private void chartAutomaticTitle(String drawing, String chart) throws IOException {
        String named = chart.replaceFirst("<c:title>.*?</c:title>", "<c:title/><c:autoTitleDeleted val=\"0\"/>")
                .replace("<c:order val=\"0\"/>", "<c:order val=\"0\"/><c:tx><c:v>Rescue</c:v></c:tx>");
        String missing = "<c:ser><c:idx val=\"1\"/><c:order val=\"1\"/></c:ser>";
        for (String type : List.of("barChart", "lineChart")) {
            String spec = named.replace("barChart", type);
            var doc = chartDoc(docs, drawing, spec);
            try (var file = docs.pdf(doc)) {
                require(text(file, 1).contains("Rescue"),
                        "自动标题未使用唯一系列名 " + type);
            }
            String literal = chart.replace("A &amp; B", "Manual").replace("</c:title>", "</c:title><c:autoTitleDeleted val=\"1\"/>")
                    .replace("barChart", type);
            require(chartText(docs, chartDoc(docs, drawing, literal)).contains("Manual"),
                    "已关闭自动标题时仍须保留显式文字 " + type);
            for (String other : List.of(spec.replace("<c:title/>", "<c:title><c:tx/></c:title>"),
                    spec.replace("autoTitleDeleted val=\"0\"", "autoTitleDeleted val=\"1\""),
                    spec.replace("</c:ser>", "</c:ser>" + missing))) {
                require(!chartText(docs, chartDoc(docs, drawing, other)).contains("Rescue"),
                        "空标题、已删除标题或缺数值的第二系列不能自动采用首个系列名 " + type);
            }
        }
    }

    private void chartOpacity() throws IOException {
        String paint = """
                <a:srgbClr val="FF0000"><a:alpha val="40000"/><a:alphaMod val="50000"/>
                <a:alphaOff val="5000"/></a:srgbClr>""";
        String point = """
                <c:dPt><c:idx val="1"/><c:spPr><a:solidFill>
                  <a:srgbClr val="0000FF"><a:alpha val="50000"/></a:srgbClr>
                </a:solidFill></c:spPr></c:dPt>""";
        String base = BAR_CHART.replace("</c:plotArea>", "</c:plotArea><c:legend><c:legendPos val=\"b\"/></c:legend>");
        var plain = chartDoc(docs, DRAWING, base);
        var opaque = chartDoc(docs, DRAWING, base.replace("val=\"008040\"/>",
                "val=\"008040\"><a:alpha val=\"100000\"/></a:srgbClr>"));
        sameChartImage(docs, plain, opaque, "显式全不透明改变了普通图表");
        String chart = base.replace("<a:srgbClr val=\"008040\"/>", paint).replace("<c:cat>", point + "<c:cat>");
        var bars = chartDoc(docs, DRAWING, chart);
        try (var file = docs.pdf(bars)) {
            var image = new PDFRenderer(file).renderImage(0, 2);
            int red = 0, blue = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    int rgb = image.getRGB(x, y);
                    if ((rgb >> 16 & 255) == 255 && Math.abs((rgb & 255) - 191) <= 1) red++;
                    if ((rgb & 255) == 255 && Math.abs((rgb >> 16 & 255) - 127) <= 1) blue++;
                }
            }
            require(red > 80 && blue > 80, "图表系列或单点未按透明度混合白底 " + red + "/" + blue);
        }
    }

    private void barOutlines() throws IOException {
        String edge = """
                <a:ln w="25400"><a:solidFill><a:srgbClr val="FF0000">
                  <a:alpha val="50000"/></a:srgbClr></a:solidFill></a:ln>""";
        String point = "<c:dPt><c:idx val=\"1\"/><c:spPr>%s</c:spPr></c:dPt><c:cat>";
        String declared = BAR_CHART.replace("</c:spPr>", edge + "</c:spPr>");
        String translucent = declared.replace("val=\"008040\"/>",
                "val=\"008040\"><a:alpha val=\"85000\"/></a:srgbClr>");
        for (String dir : List.of("col", "bar")) {
            String both = translucent.replace("\"col\"", "\"" + dir + "\"")
                    .replace("<c:cat>", point.formatted("<a:ln w=\"9525\"/>"));
            var bars = chartDoc(docs, DRAWING, both);
            try (var file = docs.pdf(bars)) {
                var image = new PDFRenderer(file).renderImage(0, 3);
                int pink = 0;
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int rgb = image.getRGB(x, y);
                    if ((rgb >> 16 & 255) == 255 && Math.abs((rgb >> 8 & 255) - 127) <= 1
                            && Math.abs((rgb & 255) - 127) <= 1) pink++;
                }
                require(pink > 50, dir + " 柱边线未按 50% 透明度混合白底 " + pink);
            }
        }
        hollowBars(declared);
    }

    private void hollowBars(String declared) throws IOException {
        String empty = declared.replace("<a:solidFill><a:srgbClr val=\"008040\"/></a:solidFill>", "<a:noFill/>");
        for (String depth : List.of("standard", "clustered")) for (String shape : List.of("box", "cylinder")) {
            String volume = empty.replace("c:barChart", "c:bar3DChart").replace("clustered", depth)
                    .replace("</c:bar3DChart>", "<c:shape val=\"" + shape + "\"/></c:bar3DChart>");
            var doc = chartDoc(docs, DRAWING, volume);
            try (var file = docs.pdf(doc)) {
                var image = new PDFRenderer(file).renderImage(0, 2);
                int ink = 0, dark = 0;
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int rgb = image.getRGB(x, y);
                    int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
                    if (r == 255 && g == b && g < 180) {
                        ink++;
                        if (g < 110) dark++; // 白底对半混合约 127，重复描过一次约 64。
                    }
                }
                require(ink > 0 && dark == 0, depth + " " + shape + " 三维柱显色像素 " + ink + " 重复描边 " + dark);
            }
        }
    }

    private void charts() throws IOException {
        String drawing = DRAWING;
        String chart = BAR_CHART;
        String selected = "1" + Character.toString(0xe0100);
        try (var file = docs.pdf(chartDoc(docs, drawing, chart.replace(">One<", ">" + selected + "<")))) {
            require(text(file, 1).contains(selected), "图表标签没有保留完整的字素");
        }
        chartAutomaticTitle(drawing, chart);
        chartPictureFills(drawing, chart);
        chartOpacity();
        barOutlines();
        // 复用现有缓存图表，确认三维分支画出了数据区域，而不仅是页内占位和标题。
        String twoSeries = TWO_SERIES;
        for (String kind : List.of("bar3DChart", "pie3DChart", "line3DChart", "area3DChart", "surface3DChart")) {
            String source = (kind.equals("pie3DChart") ? chart : twoSeries).replace("barChart", kind);
            var projected = chartDoc(docs, drawing, source);
            try (var file = docs.pdf(projected)) {
                require(projected.warnings().stream().anyMatch(v -> v.contains("三维图表"))
                        && !text(file, 1).contains("Sheet1!"), kind + " 诊断或缓存引用错误");
                var image = new PDFRenderer(file).renderImage(0);
                int colored = 0;
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        int pixel = image.getRGB(x, y);
                        if (Math.abs((pixel >> 16 & 255) - (pixel >> 8 & 255)) > 24) colored++;
                    }
                }
                require(colored > 20, kind + " 数据区域空白");
            }
        }
        String pie = chart.replace("barChart", "pie3DChart")
                .replace("<c:barDir val=\"col\"/><c:grouping val=\"clustered\"/>", "")
                .replace("<c:spPr>", "<c:tx><c:v>Cost</c:v></c:tx><c:spPr>")
                .replace("<c:cat>", """
                        <c:dPt><c:idx val="0"/><c:spPr>
                          <a:solidFill><a:schemeClr val="accent3"/></a:solidFill>
                          <a:ln w="38100"><a:solidFill><a:srgbClr val="CF0123"/></a:solidFill></a:ln>
                        </c:spPr></c:dPt>
                        <c:dPt><c:idx val="1"/><c:spPr>
                          <a:solidFill><a:schemeClr val="accent2"/></a:solidFill>
                          <a:ln w="76200"><a:solidFill><a:srgbClr val="AC145E"/></a:solidFill></a:ln>
                        </c:spPr></c:dPt>
                        <c:dLbls><c:dLbl><c:idx val="0"/><c:delete val="1"/></c:dLbl>
                          <c:showSerName val="1"/><c:showCatName val="1"/><c:showPercent val="1"/>
                          <c:separator>|</c:separator></c:dLbls><c:cat>
                        """)
                .replace("</c:ser>", "</c:ser><c:dLbls><c:showVal val=\"1\"/></c:dLbls>");
        var labeled = chartDoc(docs, drawing, pie);
        try (var file = docs.pdf(labeled)) {
            String values = text(file, 1).replace(" ", "");
            require(values.contains("Cost|<Two>|40|67%") && !values.contains("20") && !values.contains("One"),
                    "饼图应按系列和单点设置显示标签，保留数值和百分比 " + values);
        }
        String table = chart.replace("</c:plotArea>", "<c:dTable><c:showKeys val=\"1\"/></c:dTable></c:plotArea>")
                .replace(">20<", ">23<").replace(">40<", ">37<").replace("ptCount val=\"2\"", "ptCount val=\"2147483647\"");
        try (var file = docs.pdf(chartDoc(docs, drawing, table))) {
            String values = text(file, 1);
            require(values.contains("23") && values.contains("37") && values.contains("<Two>"), "图表数据表缺少缓存值或分类");
        }
        var doc = chartDoc(docs, drawing, chart);
        try (var file = docs.pdf(doc)) {
            var s = text(file, 1);
            require(s.contains("A&B") && s.contains("One") && s.contains("<Two>") && !s.contains("Sheet1!"), "PDF 图表的文字不可复制");
            var pageImage = new PDFRenderer(file).renderImage(0);
            int[] count = new int[2];
            for (int y = 0; y < pageImage.getHeight(); y++) {
                for (int x = 0; x < pageImage.getWidth(); x++) {
                    if ((pageImage.getRGB(x, y) & 0xFFFFFF) == 0x008040) count[x < 120 ? 0 : 1]++;
                }
            }
            require(count[0] > 200 && Math.abs(count[1] - 2 * count[0]) < .14 * count[1],
                    "柱形图的宽高、填充或相对数值错误");
        }
        // 两个相邻缺字共用西文字体的度量，仍要分别占位，保留后面的可复制内容。
        String symbols = chart.replace("A &amp; B", "X&#x10FFFD;&#x10FFFD;Y").replace("One", "P&#x10FFFD;Q");
        var partial = chartDoc(docs, drawing, symbols);
        checkMissingSymbols(docs, partial, 3, "XY", "PQ");

        var empty = DocxDocument.open(docs.input(drawing, "", rel("chart", "chart", "charts/empty.xml"),
                Map.of("word/charts/empty.xml", "<chartSpace/>".getBytes(UTF_8))));
        require(!empty.warnings().isEmpty() && !chartText(docs, empty).contains("[图片]"), "缺少图表数据时应警告且不添加文字");

        String sunburst = """
                <cx:chartSpace xmlns:cx="http://schemas.microsoft.com/office/drawing/2014/chartex">
                  <cx:chartData><cx:data id="0">
                    <cx:strDim><cx:lvl><cx:pt idx="0">A</cx:pt><cx:pt idx="1">B</cx:pt></cx:lvl>
                      <cx:lvl><cx:pt idx="0">X</cx:pt><cx:pt idx="1">X</cx:pt><cx:pt idx="2">Y</cx:pt></cx:lvl></cx:strDim>
                    <cx:numDim><cx:lvl><cx:pt idx="0">10</cx:pt><cx:pt idx="1">20</cx:pt>
                      <cx:pt idx="2">30</cx:pt></cx:lvl></cx:numDim>
                  </cx:data></cx:chartData>
                  <cx:chart><cx:plotArea><cx:plotAreaRegion><cx:series layoutId="sunburst">
                    <cx:dataLabels><cx:visibility categoryName="1"/></cx:dataLabels><cx:dataId val="0"/>
                  </cx:series></cx:plotAreaRegion></cx:plotArea></cx:chart>
                </cx:chartSpace>
                """;
        String choice = drawing.replace("schemas.openxmlformats.org/drawingml/2006/chart",
                "schemas.microsoft.com/office/drawing/2014/chartex");
        String surface = """
                <mc:AlternateContent xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
                    <mc:Choice Requires="cx">%s</mc:Choice>
                    <mc:Fallback><w:p><w:r><w:t>Fallback</w:t></w:r></w:p></mc:Fallback>
                </mc:AlternateContent>
                """.formatted(choice);
        var ex = DocxDocument.open(docs.input(surface, "", rel("chart", "chartEx", "charts/ex.xml"),
                Map.of("word/charts/ex.xml", sunburst.getBytes(UTF_8))));
        try (var file = docs.pdf(ex)) {
            var s = text(file, 1);
            require(s.contains("A") && s.contains("Y") && !s.contains("Fallback"), "扩展图表重复绘制或标签丢失");
            new PDFRenderer(file).renderImage(0);
        }
        String tree = sunburst.replace("sunburst", "treemap").replace(">A<", ">AB<").replace("categoryName=\"1\"",
                "categoryName=\"1\" value=\"1\"").replace("</cx:dataLabels>",
                "<cx:dataLabelHidden idx=\"1\"/></cx:dataLabels>");
        var tiles = DocxDocument.open(docs.input(surface, "", rel("chart", "chartEx", "charts/ex.xml"),
                Map.of("word/charts/ex.xml", tree.getBytes(UTF_8))));
        try (var file = docs.pdf(tiles)) {
            var raster = new PDFRenderer(file).renderImage(0);
            int blue = 0, orange = 0;
            for (int y = 0; y < raster.getHeight(); y++) {
                for (int x = 0; x < raster.getWidth(); x++) {
                    int rgb = raster.getRGB(x, y) & 0xFFFFFF;
                    if (rgb == 0x5B9BD5) blue++;
                    if (rgb == 0xED7D31) orange++;
                }
            }
            require(blue > 5000 && orange > 5000 && Math.abs(blue - orange) < orange * .08,
                    "隐藏标签不能移除数据点，同权重的两组应各占一半");
            require(text(file, 1).contains("Y,30"), "矩形树图没有可提取的值");
        }
        String waterfall = """
                <cx:chartSpace xmlns:cx="http://schemas.microsoft.com/office/drawing/2014/chartex">
                  <cx:chartData><cx:data id="0">
                    <cx:numDim type="val"><cx:lvl><cx:pt idx="0">10</cx:pt><cx:pt idx="1">-6</cx:pt>
                      <cx:pt idx="2">-4</cx:pt><cx:pt idx="3">2</cx:pt></cx:lvl></cx:numDim>
                  </cx:data></cx:chartData>
                  <cx:chart><cx:title overlay="1"/><cx:plotArea>
                    <cx:plotAreaRegion><cx:series layoutId="waterfall">
                      <cx:dataLabels><cx:visibility value="1"/><cx:dataLabelHidden idx="1"/></cx:dataLabels>
                      <cx:dataId val="0"/><cx:layoutPr><cx:subtotals><cx:idx val="2"/></cx:subtotals></cx:layoutPr>
                    </cx:series></cx:plotAreaRegion>
                    <cx:axis id="0" hidden="1"><cx:catScaling/></cx:axis>
                    <cx:axis id="1" hidden="1"><cx:valScaling min="-10" max="10"/></cx:axis>
                  </cx:plotArea></cx:chart>
                </cx:chartSpace>
                """;
        String style = """
                <cs:chartStyle xmlns:cs="http://schemas.microsoft.com/office/drawing/2012/chartStyle"
                               xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <cs:dataPoint><cs:spPr><a:effectLst><a:outerShdw dist="12700" blurRad="25400">
                    <a:srgbClr val="101020"><a:alpha val="40000"/></a:srgbClr>
                  </a:outerShdw></a:effectLst></cs:spPr></cs:dataPoint>
                </cs:chartStyle>
                """;
        var bars = DocxDocument.open(docs.input(surface, "", rel("chart", "chartEx", "charts/ex.xml"),
                Map.of("word/charts/ex.xml", waterfall.getBytes(UTF_8),
                        "word/charts/_rels/ex.xml.rels", rels(rel("style", "chartStyle", "style.xml")).getBytes(UTF_8),
                        "word/charts/style.xml", style.getBytes(UTF_8))));
        try (var file = docs.pdf(bars)) {
            var raster = new PDFRenderer(file).renderImage(0);
            require(text(file, 1).contains("-4") && !text(file, 1).contains("-6"), "PDF 忽略瀑布图标签可见性");
            int first = -1, total = -1, last = -1;
            for (int y = 0; y < raster.getHeight(); y++) {
                if ((raster.getRGB(35, y) & 0xFFFFFF) == 0x5B9BD5) first = y;
                if ((raster.getRGB(128, y) & 0xFFFFFF) == 0xA5A5A5) total = y;
                if ((raster.getRGB(175, y) & 0xFFFFFF) == 0x5B9BD5) last = y;
            }
            require(first >= 0 && total > first + 8 && Math.abs(last - total) <= 1,
                    "负小计应从零开始，后一根增长柱从小计位置继续");
        }
        String whisker = """
                <cx:chartSpace xmlns:cx="http://schemas.microsoft.com/office/drawing/2014/chartex">
                  <cx:chartData><cx:data id="0"><cx:strDim type="cat"><cx:lvl>%s</cx:lvl></cx:strDim>
                    <cx:numDim type="val"><cx:lvl>%s</cx:lvl></cx:numDim></cx:data></cx:chartData>
                  <cx:chart><cx:plotArea><cx:plotAreaRegion><cx:series layoutId="boxWhisker">
                    <cx:dataId val="0"/><cx:layoutPr>
                      <cx:visibility outliers="false" nonoutliers="0" meanLine="0" meanMarker="false"/>
                    </cx:layoutPr></cx:series></cx:plotAreaRegion>
                    <cx:axis id="0"><cx:catScaling gapWidth="1"/><cx:tickLabels/></cx:axis>
                    <cx:axis id="1"><cx:valScaling/><cx:majorGridlines/><cx:tickLabels/></cx:axis>
                  </cx:plotArea></cx:chart>
                </cx:chartSpace>
                """;
        var names = new StringBuilder();
        var values = new StringBuilder();
        for (int i = 0; i < 9; i++) {
            names.append("<cx:pt idx=\"%d\">Set</cx:pt>".formatted(i));
            values.append("<cx:pt idx=\"%d\">%d</cx:pt>".formatted(i, i == 8 ? 99 : i));
        }
        whisker = whisker.formatted(names, values);
        var hidden = DocxDocument.open(docs.input(surface, "", rel("chart", "chartEx", "charts/ex.xml"),
                Map.of("word/charts/ex.xml", whisker.getBytes(UTF_8))));
        String hiddenTicks = chartText(docs, hidden);
        require(hiddenTicks.contains("8") && !hiddenTicks.contains("100"),
                "箱线图隐藏的离群点不应拉大坐标轴");
        String fixed = whisker.replace("outliers=\"false\"", "outliers=\"true\"")
                .replace("cx:valScaling/", "cx:valScaling min=\"0\" max=\"100\" majorUnit=\"25\"/");
        var shown = DocxDocument.open(docs.input(surface, "", rel("chart", "chartEx", "charts/ex.xml"),
                Map.of("word/charts/ex.xml", fixed.getBytes(UTF_8))));
        try (var file = docs.pdf(shown)) {
            String ticks = text(file, 1);
            require(ticks.contains("75") && ticks.contains("Set"), "箱线图坐标未写入 PDF");
        }
    }
}

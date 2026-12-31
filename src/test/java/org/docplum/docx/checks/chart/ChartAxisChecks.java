package org.docplum.docx.checks.chart;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;
import static org.docplum.docx.checks.chart.ChartSamples.BAR_CHART;
import static org.docplum.docx.checks.chart.ChartSamples.DRAWING;
import static org.docplum.docx.checks.chart.ChartSamples.TWO_SERIES;
import static org.docplum.docx.checks.chart.ChartSamples.chartDoc;
import static org.docplum.docx.checks.chart.ChartSamples.chartText;
import static org.docplum.docx.checks.chart.ChartSamples.sameChartImage;

/** 坐标轴、图例、标签密度和文本换行。 */
public record ChartAxisChecks(DocxFixtures docs) {
    public void run() throws IOException {
        chartAxesAndLegend(DRAWING, BAR_CHART);
        manualPieLegend(DRAWING, BAR_CHART);
        scatterAxes(DRAWING);
        categoryAxes(DRAWING, BAR_CHART);
        surfaceAxes(DRAWING, TWO_SERIES);
    }

    private void categoryAxes(String drawing, String chart) throws IOException {
        String floor = """
                <c:floor><c:spPr><a:solidFill><a:srgbClr val="E319BC">
                  <a:alpha val="50000"/></a:srgbClr></a:solidFill></c:spPr></c:floor>
                """;
        String columns = chart.replace("barChart", "bar3DChart")
                .replace("<c:plotArea>", floor + "<c:plotArea>")
                .replace("</c:bar3DChart>", "<c:gapDepth val=\"50\"/></c:bar3DChart>");
        String hiddenAxis = columns.replace("<c:catAx/>",
                "<c:catAx><c:spPr><a:ln><a:noFill/></a:ln></c:spPr></c:catAx>");
        var projected = chartDoc(docs, drawing, hiddenAxis);
        try (var file = docs.pdf(projected)) {
            var image = new PDFRenderer(file).renderImage(0, 3);
            int pink = 0;
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y);
                if ((rgb >> 16 & 255) > 210 && (rgb >> 8 & 255) < 165 && (rgb & 255) > 190) pink++;
            }
            require(pink > 30, "PDF 缺少投影到柱底的地板");
        }
        String axis = """
                <c:catAx><c:majorTickMark val="out"/><c:spPr><a:ln w="25400">
                  <a:solidFill><a:srgbClr val="EC2704"/></a:solidFill></a:ln></c:spPr></c:catAx>
                """;
        String source = chart.replace("<c:catAx/>", axis).replace("</c:scaling>", "</c:scaling><c:majorGridlines/>");
        var doc = chartDoc(docs, drawing, source);
        try (var file = docs.pdf(doc)) {
            // 基线经过两根柱子的底部时仍须连续可见。
            var image = new PDFRenderer(file).renderImage(0, 2);
            int longest = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                int run = 0;
                for (int x = 0; x < image.getWidth(); x++) {
                    run = (image.getRGB(x, y) & 0xFFFFFF) == 0xEC2704 ? run + 1 : 0;
                    longest = Math.max(longest, run);
                }
            }
            require(longest > image.getWidth() / 2, "PDF 的分类基线被柱底截断或被网格覆盖");
        }
    }

    private void surfaceAxes(String drawing, String twoSeries) throws IOException {
        String axes = """
                <c:catAx><c:majorTickMark val="out"/><c:spPr><a:ln w="19050">
                  <a:solidFill><a:srgbClr val="EF1342"/></a:solidFill></a:ln></c:spPr></c:catAx>
                <c:serAx><c:majorTickMark val="in"/><c:tickLblPos val="none"/><c:spPr><a:ln w="25400">
                  <a:solidFill><a:srgbClr val="479C07"/></a:solidFill></a:ln></c:spPr></c:serAx>
                """;
        String surface = twoSeries.replace("barChart", "surface3DChart").replace("<c:catAx/>", axes)
                .replace("<c:plotArea>", "<c:view3D><c:rotX val=\"15\"/><c:rotY val=\"20\"/>"
                        + "<c:rAngAx val=\"0\"/></c:view3D><c:plotArea>");
        var doc = chartDoc(docs, drawing, surface);
        String reverse = surface.replace("<c:catAx>", "<c:catAx><c:scaling><c:orientation val=\"maxMin\"/></c:scaling>");
        try (var first = docs.pdf(doc); var second = docs.pdf(chartDoc(docs, drawing, reverse))) {
            var image = new PDFRenderer(first).renderImage(0, 3);
            int category = 0, series = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    int rgb = image.getRGB(x, y) & 0xFFFFFF;
                    if (rgb == 0xEF1342) category++;
                    if (rgb == 0x479C07) series++;
                }
            }
            require(category > 50 && series > 50, "PDF 三维曲面底轴不可见");
            var a = positions(first);
            var b = positions(second);
            require(a.get("O") < a.get("T") && b.get("O") > b.get("T"), "反向曲面分类没有跟随底轴");
        }
    }

    private void scatterAxes(String drawing) throws IOException {
        String xml = """
                <c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart"
                              xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <c:chart><c:plotArea><c:scatterChart><c:scatterStyle val="marker"/>
                    <c:ser><c:idx val="0"/><c:order val="0"/>
                      <c:xVal><c:numLit><c:ptCount val="3"/><c:pt idx="0"><c:v>1</c:v></c:pt>
                        <c:pt idx="1"><c:v>100</c:v></c:pt><c:pt idx="2"><c:v>1000</c:v></c:pt></c:numLit></c:xVal>
                      <c:yVal><c:numLit><c:ptCount val="3"/><c:pt idx="0"><c:v>2</c:v></c:pt>
                        <c:pt idx="1"><c:v>4</c:v></c:pt><c:pt idx="2"><c:v>8</c:v></c:pt></c:numLit></c:yVal>
                    </c:ser><c:axId val="10"/><c:axId val="20"/></c:scatterChart>%s
                  </c:plotArea></c:chart>
                </c:chartSpace>
                """;
        String axis = """
                <c:valAx><c:axId val="%d"/><c:scaling><c:logBase val="%d"/><c:max val="%d"/>
                  <c:min val="1"/></c:scaling><c:axPos val="%s"/><c:txPr><a:p><a:pPr><a:defRPr>
                  <a:solidFill><a:srgbClr val="%s"/></a:solidFill></a:defRPr></a:pPr></a:p></c:txPr>
                  <c:crossAx val="%d"/></c:valAx>
                """;
        var x = axis.formatted(10, 10, 1000, "b", "BE1104", 20);
        var y = axis.formatted(20, 2, 16, "l", "5522AA", 10);
        var other = axis.formatted(30, 10, 100, "t", "660000", 40) + axis.formatted(40, 2, 32, "r", "000066", 30);
        var normal = chartDoc(docs, drawing, xml.formatted(x + y));
        var mixed = chartDoc(docs, drawing, xml.formatted(other + y + x));
        String point = "<c:pt idx=\"1\"><c:v>100</c:v></c:pt>";
        var sparse = chartDoc(docs, drawing, xml.formatted(x + y).replace(point, ""));
        var zero = chartDoc(docs, drawing, xml.formatted(x + y).replace(point, point.replace(">100<", ">0<")));
        require(sparse.warnings().stream().anyMatch(w -> w.contains("横坐标"))
                        && sparse.warnings().stream().noneMatch(w -> w.contains("非正"))
                        && zero.warnings().stream().anyMatch(w -> w.contains("非正"))
                        && zero.warnings().stream().noneMatch(w -> w.contains("缺少对应")),
                "散点图缺失配对坐标和对数轴上的零值需要分别报告");
        sameChartImage(docs, normal, mixed, "散点图的轴和点位应使用同一套坐标");
        sameChartImage(docs, normal, chartDoc(docs, drawing, xml.formatted(y + x)), "交换声明不应改变散点坐标");
        linearScatter(drawing, xml.replace("val=\"marker\"", "val=\"lineMarker\"").replace(">1000<", ">3<"));
    }

    private void linearScatter(String drawing, String source) throws IOException {
        String x = "<c:pt idx=\"1\"><c:v>100</c:v></c:pt>";
        String y = "<c:pt idx=\"1\"><c:v>4</c:v></c:pt>";
        String axes = "<c:valAx><c:axId val=\"10\"/></c:valAx><c:valAx><c:axId val=\"20\"/></c:valAx>";
        String linear = source.formatted(axes);
        String missingX = linear.replace(x, "").replace(">4<", ">99999<");
        String missingY = linear.replace(y, "").replace(">100<", ">99999<");
        var left = chartDoc(docs, drawing, missingX);
        var right = chartDoc(docs, drawing, missingY);
        require(left.warnings().stream().anyMatch(w -> w.contains("缺少对应的横坐标"))
                && right.warnings().isEmpty(),
                "未配对的 X 或 Y 应分别报告");
        String zero = "<c:dispBlanksAs val=\"zero\"/></c:chart>";
        String filled = linear.replace(y, "").replace("</c:chart>", zero);
        sameChartImage(docs, left, chartDoc(docs, drawing, missingX.replace("</c:chart>", zero)),
                "横坐标缺失时不能补零");
        sameChartImage(docs, chartDoc(docs, drawing, filled), chartDoc(docs, drawing, linear.replace(">4<", ">0<")),
                "显式补零需要可用的横坐标，只能补缺失的纵坐标");
        String single = "<c:valAx><c:axId val=\"10\"/></c:valAx>";
        sameChartImage(docs, chartDoc(docs, drawing, missingX.replace(axes, single)),
                chartDoc(docs, drawing, missingY.replace(axes, single)),
                "只声明一条数值轴也应使用配对的样本");
        String ordinal = linear.substring(0, linear.indexOf("<c:xVal>"))
                + linear.substring(linear.indexOf("</c:xVal>") + "</c:xVal>".length());
        sameChartImage(docs, chartDoc(docs, drawing, ordinal), chartDoc(docs, drawing, linear.replace(">100<", ">2<")),
                "整列横坐标缺失仍应使用序号");
        String disjoint = missingX.replace("<c:pt idx=\"0\"><c:v>2</c:v></c:pt>", "")
                .replace("<c:pt idx=\"2\"><c:v>8</c:v></c:pt>", "");
        var empty = chartDoc(docs, drawing, disjoint);
        require(empty.warnings().stream().anyMatch(w -> w.contains("缺少对应的横坐标")),
                "完全不相交的两列应报告缺少配对点");
        sameChartImage(docs, left, right, "PDF 绘制也只能使用成对坐标");
    }

    private void chartMarkerAxes(String drawing, String chart) throws IOException {
        String marker = """
                <c:marker><c:symbol val="square"/><c:size val="8"/><c:spPr>
                  <a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill>
                  <a:ln w="19050"><a:solidFill><a:srgbClr val="ED1234"/></a:solidFill></a:ln>
                </c:spPr></c:marker>""";
        String axes = """
                <c:catAx><c:majorTickMark val="none"/><c:minorTickMark val="in"/>
                  <c:spPr><a:ln w="12700"><a:solidFill><a:srgbClr val="6B18AB"/></a:solidFill></a:ln></c:spPr>
                  <c:tickMarkSkip val="2"/></c:catAx>
                <c:valAx>""";
        String props = """
                <c:majorTickMark val="in"/><c:minorTickMark val="out"/>
                <c:spPr><a:ln w="19050"><a:solidFill><a:srgbClr val="0589CA"/></a:solidFill></a:ln></c:spPr>
                <c:txPr><a:p><a:pPr><a:defRPr sz="1050" b="1"><a:latin typeface="Arial"/></a:defRPr></a:pPr></a:p></c:txPr>
                """;
        String line = chart.replace("barChart", "lineChart").replace("<c:barDir val=\"col\"/>", "")
                .replace("clustered", "standard").replace("<c:cat>", marker + "<c:cat>")
                .replace("<c:catAx/><c:valAx>", axes).replace("</c:scaling>", "</c:scaling>" + props)
                .replace("</c:valAx>", "<c:minorUnit val=\"5\"/></c:valAx>");
        var doc = chartDoc(docs, drawing, line);
        try (var file = docs.pdf(doc)) {
            var image = new PDFRenderer(file).renderImage(0, 3);
            int blue = 0, red = 0;
            for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y) & 0xffffff;
                if (rgb == 0x0589ca) blue++;
                if (rgb == 0xed1234) red++;
            }
            require(blue > 90 && red > 90, "PDF 缺少数值轴画笔或方标轮廓");
        }
        String title = """
                <c:title><c:tx><c:rich><a:p><a:r><a:rPr sz="800"/><a:t>Q</a:t></a:r></a:p></c:rich></c:tx>
                  <c:layout><c:manualLayout><c:xMode val="edge"/><c:yMode val="edge"/>
                    <c:x val=".12"/><c:y val=".15"/></c:manualLayout></c:layout></c:title>""";
        var named = chartDoc(docs, drawing, line.replace("</c:scaling>", "</c:scaling>" + title));
        var moved = chartDoc(docs, drawing, line.replace("</c:scaling>", "</c:scaling>" + title.replace(".12", ".22")));
        try (var a = docs.pdf(named); var b = docs.pdf(moved)) {
            // 标题旋转了 90 度，文字方向上的纵坐标对应图框横向。
            float dx = positions(b, true).get("Q") - positions(a, true).get("Q");
            require(Math.abs(Math.abs(dx) - 20) < .05 && Math.abs(positions(b).get("Q") - positions(a).get("Q")) < .05,
                    "标题的横向 edge 坐标应相对整个图框，不能跟随轴标字号或绘图区");
        }
    }

    private void chartLabelRows(String drawing, String plain) throws IOException {
        String custom = """
                <c:dLbls><c:dLbl><c:idx val="0"/><c:tx><c:rich><a:bodyPr wrap="none"/><a:lstStyle/>
                  <a:p><a:r><a:t>Quartz</a:t></a:r><a:br/><a:r><a:t>Zinc</a:t></a:r></a:p>
                </c:rich></c:tx><c:showLegendKey val="0"/></c:dLbl></c:dLbls>""";
        String labeled = plain.replace("<c:cat>", custom + "<c:cat>");
        for (String kind : List.of("barChart", "lineChart", "pieChart", "doughnutChart")) {
            var sample = chartDoc(docs, drawing, labeled.replace("barChart", kind));
            try (var file = docs.pdf(sample)) {
                var ys = positions(file, true);
                require(ys.get("Z") - ys.get("Q") > fontSizes(file).get("Q"), "图表数据标签叠印 " + kind + ys);
            }
        }
        // 色键属于标签首行，不能依赖另设图例。点级关闭优先于系列和图表组。
        String off = "<c:showLegendKey val=\"0\"/>";
        String on = "<c:showLegendKey val=\"1\"/>";
        // 未指定位置时也要给折线色键留位，不能退回只绘文字的分支。
        String line = labeled.replace("barChart", "lineChart").replace("<c:barDir val=\"col\"/>", "")
                .replace("val=\"clustered\"", "val=\"standard\"");
        var hidden = chartDoc(docs, drawing, line);
        var shown = chartDoc(docs, drawing, line.replace(off, on));
        try (var a = docs.pdf(hidden); var b = docs.pdf(shown)) {
            var old = positions(a);
            var now = positions(b);
            float dx = now.get("Q") - old.get("Q");
            require(dx > 4 && Math.abs(now.get("Z") - old.get("Z") - dx) < .1,
                    "折线色键必须为整组文字留位");
        }
        for (String kind : List.of("barChart", "lineChart")) {
            String source = labeled.replace("barChart", kind);
            if (kind.equals("lineChart")) source = source.replace(off, "<c:dLblPos val=\"t\"/>" + off);
            var plainKey = chartDoc(docs, drawing, source);
            var keyed = chartDoc(docs, drawing, source.replace(off, on));
            String series = source.replace("</c:dLbls>", on + "</c:dLbls>");
            String group = source.replace("</c:ser>", "</c:ser><c:dLbls>" + on + "</c:dLbls>");
            sameChartImage(docs, plainKey, chartDoc(docs, drawing, series), "单点关闭色键应覆盖系列设置 " + kind);
            sameChartImage(docs, keyed, chartDoc(docs, drawing, series.replace(off, "")),
                    "标签应继承系列色键 " + kind);
            sameChartImage(docs, keyed, chartDoc(docs, drawing, group.replace(off, "")),
                    "图表标签色键未按点、系列和图表组继承 " + kind);
            try (var a = docs.pdf(plainKey); var b = docs.pdf(keyed)) {
                var first = positions(a);
                var second = positions(b);
                float dx = second.get("Q") - first.get("Q");
                require(dx > 4 && Math.abs(second.get("Z") - first.get("Z") - dx) < .1
                        && Math.abs(positions(b, true).get("Q") - positions(a, true).get("Q")) < .1,
                        "色键需给整组文字留位，不得改变基线或丢行 " + kind);
            }
        }
        try (var a = docs.pdf(chartDoc(docs, drawing, labeled));
             var b = docs.pdf(chartDoc(docs, drawing, labeled.replace("<a:br/>", "</a:p><a:p/><a:p>")));
             var c = docs.pdf(chartDoc(docs, drawing, labeled.replace("</c:rich>", "<a:p/></c:rich>")))) {
            var first = positions(a, true);
            var middle = positions(b, true);
            var last = positions(c, true);
            float pitch = first.get("Z") - first.get("Q");
            require(Math.abs(first.get("Q") - middle.get("Q") - pitch) < .1 && Math.abs(first.get("Z") - middle.get("Z")) < .1
                    && Math.abs(first.get("Z") - last.get("Z") - pitch) < .1, "数据标签空段没有参与外框定位");
        }
        // 负值条的外置标签和分类名共用左侧。按分类列内沿留位后，不能把分类名再移到数值上。
        String negative = labeled.replace("val=\"col\"", "val=\"bar\"")
                .replace("<c:min val=\"0\"/><c:max val=\"40\"/>", "<c:min val=\"-40\"/><c:max val=\"0\"/>")
                .replace(">20<", ">-40<").replace(">40<", ">-20<");
        String low = negative.replace("<c:catAx/>", "<c:catAx><c:tickLblPos val=\"low\"/></c:catAx>");
        String near = negative.replace("<c:min val=\"-40\"/><c:max val=\"0\"/>", "<c:min val=\"-1\"/><c:max val=\"40\"/>")
                .replace(">-40<", ">40<").replace(">-20<", ">20<");
        try (var outside = docs.pdf(chartDoc(docs, drawing, low)); var axis = docs.pdf(chartDoc(docs, drawing, negative));
             var tight = docs.pdf(chartDoc(docs, drawing, near))) {
            var xs = positions(outside);
            require(Math.min(xs.get("Q"), xs.get("Z")) > xs.get("e") + fontSizes(outside).get("e") * .5f,
                    "横条值标签与左侧分类名相叠 " + xs);
            require(positions(axis).get("O") > xs.get("O") + 50 && positions(tight).get("O") >= 12,
                    "横条分类文字应跟随轴交点，过零点接近图框时也要留出净宽");
        }

        String category = plain.replace(">One<", ">Quartz&#10;Zinc<");
        for (String dir : List.of("col", "bar")) {
            try (var file = docs.pdf(chartDoc(docs, drawing, category.replace("val=\"col\"", "val=\"" + dir + "\"")))) {
                var ys = positions(file, true);
                require(ys.get("Z") - ys.get("Q") > fontSizes(file).get("Q"), "分类轴缓存换行丢失 " + dir + ys);
            }
        }
    }

    private void chartTextFlow(String drawing, String chart) throws IOException {
        String area = drawing.replace("2540000", "3556000").replace("1016000", "2667000");
        String plain = chart.replaceFirst("(?s)<c:title>.*?</c:title>", "");
        // 禁止自动折行仍应保留软换行和空段。标题多占一行，绘图区起点随之移动。
        String title = """
                <c:title><c:tx><c:rich><a:bodyPr wrap="none"/><a:lstStyle/>
                  <a:p><a:r><a:t>Quartz</a:t></a:r><a:br/><a:r><a:t>Zinc</a:t></a:r></a:p>
                </c:rich></c:tx><c:overlay val="0"/></c:title>""";
        String rich = plain.replace("<c:chart>", "<c:chart>" + title);
        var heading = chartDoc(docs, area, rich);
        try (var normal = docs.pdf(heading);
             var extra = docs.pdf(chartDoc(docs, area, rich.replace("</c:rich>", "<a:p/></c:rich>")))) {
            var first = positions(normal, true);
            require(first.get("Z") - first.get("Q") > 8, "标题文字叠印");
            require(positions(extra, true).get("4") - first.get("4") > 8, "标题尾空段没有参与绘图区布局");
        }

        chartLabelRows(drawing, plain);

        // 图表数据表与轴题共存时，inner 同时决定柱区和表头。改变 x、y 后，刻度和表头应一起平移。
        String frame = """
                <c:layout><c:manualLayout><c:layoutTarget val="inner"/><c:xMode val="edge"/><c:yMode val="edge"/>
                  <c:x val=".32"/><c:y val=".14"/><c:w val=".55"/><c:h val=".38"/></c:manualLayout></c:layout>""";
        String placed = plain.replace("<c:plotArea>", "<c:plotArea>" + frame)
                .replace("</c:plotArea>", "<c:dTable><c:showKeys val=\"1\"/></c:dTable></c:plotArea>")
                .replace(">One<", ">West<");
        try (var first = docs.pdf(chartDoc(docs, area, placed));
             var moved = docs.pdf(chartDoc(docs, area, placed.replace(".32", ".42").replace(".14", ".24")))) {
            var a = positions(first);
            var b = positions(moved);
            var y1 = positions(first, true);
            var y2 = positions(moved, true);
            float dx = b.get("4") - a.get("4");
            float dy = y2.get("4") - y1.get("4");
            require(dx > 6 && dy > 5 && Math.abs(b.get("W") - a.get("W") - dx) < .1
                            && Math.abs(y2.get("W") - y1.get("W") - dy) < .1,
                    "移动净绘图区后，表头和轴标应保持相对位置 " + a + b + y1 + y2);
        }

        String series = "North regional accounts and current operating Yields";
        String data = plain.replace(">20<", ">17<").replace(">40<", ">39<")
                .replace("<c:order val=\"0\"/>", "<c:order val=\"0\"/><c:tx><c:v>" + series + "</c:v></c:tx>")
                .replace(">One<", ">Quarterly change in the cost of Zinc production<");
        String table = "<c:dTable><c:showKeys val=\"1\"/><c:showOutline val=\"1\"/><c:txPr><a:bodyPr/></c:txPr></c:dTable>";
        String withTable = data.replace("</c:plotArea>", table + "</c:plotArea>");
        var sheet = chartDoc(docs, area, withTable);
        try (var file = docs.pdf(sheet)) {
            // 页高只够 96 磅，整个图会等比缩放。按成品字号检查行距。
            var rows = positions(file, true);
            require(rows.get("Z") > rows.get("Q") + 4 && rows.get("N") > rows.get("Z") + 4
                    && rows.get("Y") > rows.get("N") + 4, "数据表的表头、图例或行高错误 " + rows);
            require(Math.abs(rows.get("7") - rows.get("9")) < 1, "同一系列的数值未对齐");
        }
        String cached = withTable.replace(series, "North").replace("Quarterly change in the cost of Zinc production", "West");
        var one = chartDoc(docs, area, cached);
        var ended = chartDoc(docs, area, cached.replace("West", "West\n").replace("North", "North\n"));
        var extraLine = chartDoc(docs, area, cached.replace("West", "West\n\n").replace("North", "North\n\n"));
        try (var first = docs.pdf(one); var second = docs.pdf(ended); var third = docs.pdf(extraLine)) {
            var y = positions(first, true);
            var y2 = positions(second, true);
            var y3 = positions(third, true);
            for (String item : List.of("W", "N"))
                require(Math.abs(y.get(item) - y2.get(item)) < .05 && y3.get(item) < y.get(item) - 3,
                        "分类和系列名的末尾分隔符不应再开一行 " + item);
        }
        var side = chartDoc(docs, area, data.replace("</c:plotArea>",
                "</c:plotArea><c:legend><c:legendPos val=\"r\"/></c:legend>"));
        try (var file = docs.pdf(side)) {
            var rows = positions(file, true);
            require(rows.get("Y") - rows.get("N") > 6, "右侧图例应分行");
        }
    }

    private void chartTickDensity(String drawing, String auto) throws IOException {
        // 同一图幅与数据，表格占位后 12 pt 轴标需加大自动主单位。小字和明确的主单位仍保留原网格。
        String frame = drawing.replace("2540000", "3810000");
        String narrow = auto.replace(">-62<", ">0.0727<").replace(">-73<", ">0.084<").replace(
                "<c:scaling/>", """
                <c:scaling><c:min val="0.066"/><c:max val="0.086"/></c:scaling>
                <c:numFmt formatCode="0.00%%"/><c:txPr><a:p><a:pPr><a:defRPr sz="%d"/></a:pPr></a:p></c:txPr>
                %s""").replace("</c:valAx>", "</c:valAx><c:dTable/>");
        record Scale(int heightTwips, int size, String unit, int ticks) {}
        for (var trial : List.of(new Scale(2560, 1200, "", 5), new Scale(2560, 600, "", 11),
                new Scale(2560, 1200, "<c:majorUnit val=\"0.002\"/>", 11),
                // 轴长 100 pt 恰容十个间隔。轴端点相减的浮点误差不能吃掉一档。
                new Scale(3017, 1000, "", 5), new Scale(3018, 1000, "", 11), new Scale(3019, 1000, "", 11))) {
            // 默认测试纸正文仅高 96 pt，会把整个图等比缩小。这里需要在原尺寸检测刻度。
            String page = PAGE.replace("4800", "7200").replace("2400", "4800");
            String body = frame.replace("1016000", Integer.toString(trial.heightTwips() * 635));
            var sample = DocxDocument.open(docs.input(body, "", rel("chart", "chart", "charts/chart.xml"),
                    Map.of("word/charts/chart.xml", narrow.formatted(trial.size(), trial.unit()).getBytes(UTF_8)),
                    page, STYLES));
            try (var file = docs.pdf(sample)) {
                var ys = new java.util.ArrayList<Float>();
                new PDFTextStripper() {
                    @Override protected void processTextPosition(org.apache.pdfbox.text.TextPosition t) {
                        if ("%".equals(t.getUnicode())) ys.add(t.getYDirAdj());
                    }
                }.getText(file);
                require(ys.size() == trial.ticks(), "PDF 纵轴刻度数量错误 " + trial + ys);
                ys.sort(Float::compare);
                if (trial.unit().isEmpty()) for (int i = 1; i < ys.size(); i++)
                    require(ys.get(i) - ys.get(i - 1) >= trial.size() / 100f - .001f, "自动纵轴标签重叠 " + trial + ys);
            }
        }
    }

    private void manualPieLegend(String drawing, String chart) throws IOException {
        // 80×16 pt 能容纳这两个不同宽度的条目。按最长项等分会误排成两行并缩小字号。
        String layout = """
                <c:legend><c:legendPos val="b"/><c:layout><c:manualLayout>
                  <c:xMode val="edge"/><c:yMode val="edge"/><c:x val=".3"/><c:y val=".75"/>
                  <c:w val=".4"/><c:h val=".2"/></c:manualLayout></c:layout>
                  <c:txPr><a:p><a:pPr><a:defRPr sz="900" b="1"><a:latin typeface="Calibri"/></a:defRPr>
                  </a:pPr></a:p></c:txPr></c:legend>
                """;
        String spec = chart.replace("barChart", "doughnutChart").replaceFirst("(?s)<c:barDir.*?<c:ser>", "<c:ser>")
                .replace(">One<", ">X<").replace("&lt;Two&gt;", "MMMMM").replace("</c:chart>", layout + "</c:chart>");
        var doc = chartDoc(docs, drawing, spec);
        var shallow = chartDoc(docs, drawing, spec.replace("<c:h val=\".2\"", "<c:h val=\".125\""));
        var tight = chartDoc(docs, drawing, spec.replace("<c:y val=\".75\"", "<c:y val=\".5\"")
                .replace("<c:w val=\".4\"", "<c:w val=\".24\"").replace("<c:h val=\".2\"", "<c:h val=\".45\""));
        try (var a = docs.pdf(doc); var b = docs.pdf(tight); var c = docs.pdf(shallow)) {
            var size = fontSizes(a);
            var y = positions(a, true);
            var next = positions(b, true);
            require(Math.abs(y.get("X") - y.get("M")) < .1 && size.get("X") == 9 && size.get("M") == 9,
                    "手动图例应按各项真实宽度排满一行并保留声明字号 " + size);
            require(fontSizes(c).get("X") == 9, "单行已能容纳字号时不应额外扣除行距");
            require(next.get("M") > next.get("X") && text(b, 1).contains("MMMMM"), "窄图例应分行且保留完整名称");
        }
    }

    private void chartAxesAndLegend(String drawing, String chart) throws IOException {
        String auto = chart.replace("<c:scaling><c:min val=\"0\"/><c:max val=\"40\"/></c:scaling>", "<c:scaling/>")
                .replace("<c:majorUnit val=\"10\"/>", "").replace(">20<", ">-62<").replace(">40<", ">-73<");
        chartMarkerAxes(drawing, chart);
        chartTickDensity(drawing, auto);
        chartTextFlow(drawing, chart);
        String powers = chart.replace("<c:scaling><c:min val=\"0\"/><c:max val=\"40\"/>",
                        "<c:scaling><c:logBase val=\"10\"/><c:min val=\"1\"/><c:max val=\"1000\"/>")
                .replace(">20<", ">10<").replace(">40<", ">100<");
        for (boolean reverse : new boolean[]{false, true}) {
            String spec = reverse ? powers.replace("<c:min", "<c:orientation val=\"maxMin\"/><c:min") : powers;
            var doc = chartDoc(docs, drawing, spec);
            try (var file = docs.pdf(doc)) {
                // 10、100 在 1 至 1000 的对数轴上分别占三分之一、三分之二，反向后柱高仍为 1:2。
                var image = new PDFRenderer(file).renderImage(0, 2);
                var bars = new java.util.ArrayList<Integer>();
                int run = 0;
                for (int x = 0; x < image.getWidth(); x++) {
                    int height = 0;
                    for (int y = 0; y < image.getHeight(); y++)
                        if ((image.getRGB(x, y) & 0xffffff) == 0x008040) height++;
                    if (height > 0) run = Math.max(run, height);
                    else if (run > 0) {
                        bars.add(run);
                        run = 0;
                    }
                }
                require(bars.size() == 2 && Math.abs(2 * Lists.first(bars) - Lists.last(bars)) <= 2,
                        "对数柱高错误 " + reverse + " " + bars);
            }
        }
        var invalid = chartDoc(docs, drawing, powers.replace(">10<", ">-7<").replace("</c:plotArea>",
                "<c:dTable/></c:plotArea>"));
        require(invalid.warnings().stream().anyMatch(w -> w.contains("对数轴")) && chartText(docs, invalid).contains("-7"),
                "对数轴略过的非正值仍应保留在数据表");

        String first = chart.substring(chart.indexOf("<c:ser>"), chart.indexOf("</c:ser>") + 8);
        String extra = first.replace("val=\"0\"", "val=\"4\"").replace("008040", "FFFF00")
                .replace("<c:spPr>", "<c:tx><c:v>Hidden</c:v></c:tx><c:spPr>");
        String named = first.replace("<c:spPr>", """
                <c:tx><c:strRef><c:strCache><c:pt idx="3"><c:v>Budget</c:v></c:pt>
                <c:pt idx="0"><c:v>A.</c:v></c:pt></c:strCache></c:strRef></c:tx><c:spPr>""")
                .replace("srgbClr val=\"008040\"", "schemeClr val=\"accent2\"");
        String local = chart.replace(first, named + extra).replace("</c:chart>", """
                <c:legend><c:legendPos val="b"/><c:legendEntry><c:idx val="4"/><c:delete val="1"/>
                </c:legendEntry></c:legend></c:chart>""");
        String colors = """
                <a:clrScheme><a:accent2><a:srgbClr val="E97132"/></a:accent2></a:clrScheme>""";
        String theme = "<a:theme xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\">";
        var source = docs.input(drawing + drawing.replace("r:id=\"chart\"", "r:id=\"sibling\""), "",
                rel("chart", "chart", "charts/chart.xml") + rel("sibling", "chart", "charts/sibling.xml")
                        + rel("theme", "theme", "theme/theme.xml"),
                Map.of("word/charts/chart.xml", local.getBytes(UTF_8),
                        "word/charts/sibling.xml", chart.replace(first, named).getBytes(UTF_8),
                        "word/charts/_rels/chart.xml.rels", rels(rel("local", "themeOverride",
                                "../theme/local.xml")).getBytes(UTF_8),
                        "word/theme/theme.xml", (theme + "<a:themeElements>" + colors.replace("E97132", "ED7D31")
                                + "</a:themeElements></a:theme>").getBytes(UTF_8),
                        "word/theme/local.xml", (theme.replace("a:theme ", "a:themeOverride ") + colors
                                + "</a:themeOverride>").getBytes(UTF_8)));
        var doc = DocxDocument.open(source);
        try (var file = docs.pdf(doc)) {
            var label = text(file, 1);
            require(label.contains("A.Budget") && !label.contains("Hidden"), "PDF 图例与缓存不一致 " + label);
        }
        String declared = first.replace("val=\"0\"", "val=\"3\"")
                .replaceFirst("(?s)<c:numCache>.*?</c:numCache>", "<c:numCache><c:ptCount val=\"2\"/></c:numCache>");
        var empty = chartDoc(docs, drawing, local.replace(named, declared + named));
        String legendText = chartText(docs, empty);
        require(legendText.contains("Series4") && !legendText.contains("Hidden"),
                "有分类但没有数据点的系列仍应保留图例");

        String rotated = chart.replace("One", "Xxxxxxxxxxxx").replace("&lt;Two&gt;", "zzzzzzzzzzzZ")
                .replace("<c:valAx>", "<c:valAx><c:delete val=\"1\"/><c:crossBetween val=\"midCat\"/>");
        for (int rotation : new int[]{-2700000, 2700000}) {
            // 这里检查的是压窄后重字和字体子集仍可连续提取，须显式保留原文。缺省省略另测。
            String axis = "<c:catAx><c:txPr><a:bodyPr wrap=\"none\" rot=\"" + rotation + "\"/></c:txPr></c:catAx>";
            try (var file = docs.pdf(chartDoc(docs, drawing, rotated.replace("<c:catAx/>", axis)))) {
                var positions = positions(file);
                require(positions.get("X") > 12 && positions.get("Z") < 212, "首尾旋转标签超出图表 " + rotation);
                var segments = labelSegments(file);
                require(segments.stream().anyMatch(s -> s.indexOf("Xxxxxxxxxxxx") >= 0)
                                && segments.stream().anyMatch(s -> s.indexOf("zzzzzzzzzzzZ") >= 0),
                        "压窄旋转的连续重字应能完整提取 " + rotation + " " + segments);
            }
            // 组合附标可切到独立字体子集。把矩阵也一起重置会让阅读器在单词中猜出换行。
            String word = "Cafe\u0301";
            String mixed = rotated.replace("<c:catAx/>", axis).replace("Xxxxxxxxxxxx", word);
            try (var file = docs.pdf(chartDoc(docs, drawing, mixed))) {
                var segments = labelSegments(file);
                require(segments.stream().anyMatch(s -> s.indexOf(word) >= 0),
                        "旋转标签切换编码子集后应仍能连续提取 " + rotation + " " + segments);
            }
        }
        chartObliqueLabels(drawing, rotated);
    }

    private void chartObliqueLabels(String drawing, String rotated) throws IOException {
        // 两个分类名一起溢出，核对词边界、连续组合字素和可复制文字。
        String caption = "P&amp;Q " + "W".repeat(48);
        String combined = "e\u0301".repeat(40);
        String longNames = rotated.replace("Xxxxxxxxxxxx", caption).replace("zzzzzzzzzzzZ", combined);
        for (String props : new String[]{"vertOverflow=\"ellipsis\" wrap=\"square\"", ""}) {
            String axis = "<c:catAx><c:txPr><a:bodyPr rot=\"-2700000\" " + props + "/></c:txPr></c:catAx>";
            var doc = chartDoc(docs, drawing, longNames.replace("<c:catAx/>", axis));
            var output = new ByteArrayOutputStream();
            var result = doc.withLayoutFonts(docs.fonts()).writePdf(output);
            require(result.warnings().stream().filter(w -> w.startsWith("PDF 中斜排分类名")).count() == 1,
                    "应根据 PDF 最终文字报告一次截短提示");
            try (var file = Loader.loadPDF(output.toByteArray())) {
                var labels = labelSegments(file);
                require(labels.stream().anyMatch(s -> s.toString().equals("P&Q…"))
                                && labels.stream().anyMatch(s -> s.toString().matches("(?:e\u0301)+…")),
                        "斜排分类名应按词或完整字素取前缀 " + labels);
            }
        }
        for (String props : new String[]{"wrap=\"none\" vertOverflow=\"ellipsis\"", "vertOverflow=\"overflow\"",
                "vertOverflow=\"clip\""}) {
            String axis = "<c:catAx><c:txPr><a:bodyPr rot=\"2700000\" " + props + "/></c:txPr></c:catAx>";
            var doc = chartDoc(docs, drawing, longNames.replace("<c:catAx/>", axis));
            var output = new ByteArrayOutputStream();
            var result = doc.withLayoutFonts(docs.fonts()).writePdf(output);
            require(result.warnings().stream().noneMatch(w -> w.contains("斜排分类名")),
                    "不得越过显式换行、裁切与溢出设置添加省略号");
            try (var file = Loader.loadPDF(output.toByteArray())) {
                require(labelSegments(file).stream().noneMatch(s -> s.indexOf("…") >= 0), "PDF 误加省略号");
            }
        }
        var natural = chartDoc(docs, drawing, rotated.replace("Xxxxxxxxxxxx", "A…").replace("zzzzzzzzzzzZ", "B")
                .replace("<c:catAx/>", "<c:catAx><c:txPr><a:bodyPr rot=\"-2700000\"/></c:txPr></c:catAx>"));
        var result = natural.withLayoutFonts(docs.fonts()).writePdf(new ByteArrayOutputStream());
        require(result.warnings().stream().noneMatch(w -> w.contains("斜排分类名")),
                "原文的省略号不能触发截短告警");
    }

    private static List<StringBuilder> labelSegments(PDDocument file) throws IOException {
        // 检查解码后的同一文字对象。逐字分开时即使能取到各自坐标，阅读器也可能吞掉重字。
        var segments = new java.util.ArrayList<StringBuilder>();
        var reader = new PDFTextStripper() {
            @Override public void beginText() throws IOException {
                super.beginText();
                segments.add(new StringBuilder());
            }
            @Override protected void processTextPosition(org.apache.pdfbox.text.TextPosition t) {
                Lists.last(segments).append(t.getUnicode());
                super.processTextPosition(t);
            }
        };
        reader.getText(file);
        return segments;
    }
}

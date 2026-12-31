package org.docplum.docx.checks.chart;

import org.docplum.docx.checks.DocxFixtures;

import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.IOException;
import java.util.List;

import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.chart.ChartSamples.BAR_CHART;
import static org.docplum.docx.checks.chart.ChartSamples.DRAWING;
import static org.docplum.docx.checks.chart.ChartSamples.chartDoc;
import static org.docplum.docx.checks.chart.ChartSamples.chartText;
import static org.docplum.docx.checks.chart.ChartSamples.sameChartImage;

/** 绘图区、手工位置、三维投影和组合图。 */
public record ChartGeometryChecks(DocxFixtures docs) {
    public void run() throws IOException {
        chartOffsets(DRAWING, BAR_CHART);
        chartInnerBox(DRAWING, BAR_CHART);
        chartVolumes(DRAWING, BAR_CHART);
        columnLineCharts(DRAWING);
        zeroFillCharts(DRAWING);
        traceLimits(DRAWING, BAR_CHART);
        radarCharts(DRAWING);
    }

    private void traceLimits(String drawing, String chart) throws IOException {
        // 纵轴固定为 0..40。由 -40 连到 40 应在两分类的中点进入绘图区。
        String line = chart.replace("barChart", "lineChart")
                .replace("<c:barDir val=\"col\"/><c:grouping val=\"clustered\"/>", "")
                .replace("</c:ser>", "<c:smooth val=\"0\"/></c:ser>");
        String edge = line.replace(">20<", ">0<");
        String crossing = line.replace(">20<", ">-40<");
        String outside = crossing.replace(">40<", ">-20<");
        int full = seriesInk(drawing, edge).width();
        var visible = seriesInk(drawing, crossing);
        int half = visible.width();
        // 每磅两像素，线宽 2.25 磅。允许端帽和抗锯齿各占不到一个笔宽。
        require(full > 100 && Math.abs(2 * half - full) <= 6, "轴外折线没有从交点进入 " + full + "/" + half);
        require(seriesInk(drawing, outside).width() == 0,
                "轴外两点之间不能在边界上补画水平线");
        String reverse = crossing.replace("<c:scaling>", "<c:scaling><c:orientation val=\"maxMin\"/>");
        require(Math.abs(seriesInk(drawing, reverse).width() - half) <= 2, "反向数值轴改变了截取区间");
        String area = crossing.replace("lineChart", "areaChart");
        require(Math.abs(seriesInk(drawing, area).width() - half) <= 6, "面积图应先沿基线闭合再截取");
        String large = crossing.replace(">-40<", ">-1e300<").replace(">40<", ">1e300<");
        int narrow = seriesInk(drawing, large).width();
        require(narrow > 0 && narrow <= 6, "极大异号值之间的竖直笔迹丢失或横跨整幅图 " + narrow);
        int positive = seriesInk(drawing, large.replace("lineChart", "areaChart")).width();
        require(Math.abs(positive - half) <= 6, "面积图只应填满极大正值一侧 " + positive);
        String third = "<c:pt idx=\"2\"><c:v>-10</c:v></c:pt></c:numCache>";
        String curved = outside.replace("</c:numCache>", third).replace("ptCount val=\"2\"", "ptCount val=\"3\"")
                .replace("smooth val=\"0\"", "smooth val=\"1\"");
        require(seriesInk(drawing, curved).width() == 0, "完全在轴外的平滑线仍然可见");
        String extreme = curved.replace(">-40<", ">-1e300<").replace(">-20<", ">1e300<").replace(">-10<", ">-1e300<");
        int span = seriesInk(drawing, extreme).width();
        require(span > half && span < full, "平滑线两处极大异号值间的笔迹未按实际曲线截取 " + span);
        // 中间值为 40 时曲线在到达该点前越界。改为 38 时只有控制点超过 40。
        String peak = curved.replace(">-40<", ">34.3<").replace(">-20<", ">40<").replace(">-10<", ">17.8<");
        int crest = seriesInk(drawing, peak).top();
        String lower = peak.replace(">40<", ">38<");
        require(Math.abs(crest - visible.top()) <= 1 && seriesInk(drawing, lower).top() > crest,
                "平滑线要按实际曲线与轴边界的交点裁剪");
        String labeled = outside.replace("<c:cat>", "<c:marker><c:symbol val=\"square\"/></c:marker>"
                + "<c:dLbls><c:showVal val=\"1\"/></c:dLbls><c:cat>");
        var doc = chartDoc(docs, drawing, labeled);
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).contains("-40") && text(file, 1).contains("-20"),
                    "裁剪连线误删了离散标记或数值标签");
        }
    }

    private record Ink(int width, int top) {}

    private Ink seriesInk(String drawing, String chart) throws IOException {
        try (var file = docs.pdf(chartDoc(docs, drawing, chart))) {
            var page = new PDFRenderer(file).renderImage(0, 2);
            int first = page.getWidth(), last = -1, top = page.getHeight();
            for (int x = 0; x < page.getWidth(); x++) {
                for (int y = 0; y < page.getHeight(); y++) {
                    if ((page.getRGB(x, y) & 0xffffff) != 0x008040) continue;
                    first = Math.min(first, x);
                    top = Math.min(top, y);
                    last = x;
                    break;
                }
            }
            return new Ink(Math.max(0, last - first + 1), top);
        }
    }

    private void chartInnerBox(String drawing, String chart) throws IOException {
        // 坐标相对整张图（200×80 pt）。只移动净绘图区时分类轴随动，标题与手动图例不动。
        String box = """
                <c:layout><c:manualLayout><c:layoutTarget val="inner"/><c:xMode val="edge"/><c:yMode val="edge"/>
                <c:x val=".1"/><c:y val=".25"/><c:w val=".7"/><c:h val=".35"/></c:manualLayout></c:layout>
                """;
        String legend = """
                <c:legend><c:legendPos val="b"/><c:layout><c:manualLayout>
                  <c:xMode val="edge"/><c:yMode val="edge"/><c:x val=".22"/><c:y val=".8"/>
                  <c:w val=".5"/><c:h val=".2"/></c:manualLayout></c:layout></c:legend>
                """;
        String source = chart.replace("<c:plotArea>", "<c:plotArea>" + box)
                .replace("<c:spPr>", "<c:tx><c:v>Zebra</c:v></c:tx><c:spPr>")
                .replace("</c:chart>", legend + "</c:chart>");
        String moved = box.replace(".1\"", ".2\"").replace(".25\"", ".30\"");
        var first = chartDoc(docs, drawing, source);
        var next = chartDoc(docs, drawing, source.replace(box, moved));
        try (var a = docs.pdf(first); var b = docs.pdf(next)) {
            var start = positions(a);
            var end = positions(b);
            require(Math.abs(end.get("O") - start.get("O") - 20) < .1
                            && Math.abs(positions(b, true).get("O") - positions(a, true).get("O") - 4) < .1
                            && Math.abs(end.get("A") - start.get("A")) < .1
                            && Math.abs(end.get("Z") - start.get("Z")) < .1,
                    "移动净绘图区后应只平移相应轴和数据");
        }
        // 各分量均有效时，越过图框的净绘图区应平移。跨过千分之一不能丢失整个框。
        String flush = source.replace(box, box.replace(".1\"", ".30\""));
        String over = source.replace(box, box.replace(".1\"", ".302\""));
        sameChartImage(docs, chartDoc(docs, drawing, flush), chartDoc(docs, drawing, over),
                "右缘轻微超界应保留绘图区的宽高、纵向位置与手动图例");
        // 页左距 12 pt，数值轴只剩 2 pt。显示刻度时应保住字形，隐藏时仍采用原矩形。
        String edge = chart.replace("<c:plotArea>", "<c:plotArea>" + box.replace(".1\"", ".01\""));
        String hidden = edge.replace("</c:valAx>", "<c:tickLblPos val=\"none\"/></c:valAx>");
        try (var a = docs.pdf(chartDoc(docs, drawing, edge)); var b = docs.pdf(chartDoc(docs, drawing, hidden))) {
            var visible = positions(a);
            var off = positions(b);
            require(visible.get("4") >= 12 && !off.containsKey("4")
                            && visible.get("O") > off.get("O") + 5
                            && Math.abs(visible.get("A") - off.get("A")) < .1,
                    "手动绘图区应容纳可见刻度，隐藏的刻度和标题不应干扰定位");
        }
        // 净绘图区上移 0.8 pt 时，禁止覆盖的自动标题应随之避让，图内轴线不得因标题再平移。
        String tight = chart.replace("<c:plotArea>", "<c:plotArea>" + box.replace(".25\"", ".18\""))
                .replace("A &amp; B", "A by day").replace("</c:title>", "<c:overlay val=\"0\"/></c:title>");
        try (var a = docs.pdf(chartDoc(docs, drawing, tight));
             var b = docs.pdf(chartDoc(docs, drawing, tight.replace(".18\"", ".17\"")));
             var c = docs.pdf(chartDoc(docs, drawing, tight.replace("<c:overlay val=\"0\"", "<c:overlay val=\"1\"")))) {
            var start = positions(a, true);
            var end = positions(b, true);
            var allowed = positions(c, true);
            require(Math.abs(start.get("A") - end.get("A") - .8) < .1
                            && start.get("A") < allowed.get("A") - 1
                            && Math.abs(start.get("O") - allowed.get("O")) < .1,
                    "自动标题应给指定绘图区让位，且不推移数据");
        }
        var automatic = chartDoc(docs, drawing, chart);
        for (String invalid : List.of(box.replace("inner", "outer"), box.replace("edge", "factor"),
                box.replace("<c:w ", "<c:wMode val=\"edge\"/><c:w "), box.replace(".7\"", "1e-20\""),
                box.replace("<c:h val=\".35\"/>", ""), box.replace(".7\"", "2\""))) {
            sameChartImage(docs, automatic, chartDoc(docs, drawing, chart.replace("<c:plotArea>", "<c:plotArea>" + invalid)),
                    "外框或无有效宽高不得作为净绘图区");
        }
    }

    private void chartOffsets(String drawing, String chart) throws IOException {
        // 单点手动位移按图幅取值。旋转文字时只有数值轴方向受正负及反轴影响。
        String custom = """
                <c:dLbls>
                  <c:dLbl><c:idx val="0"/>%s<c:dLblPos val="outEnd"/></c:dLbl>
                  <c:dLbl><c:idx val="1"/>%s<c:dLblPos val="outEnd"/></c:dLbl>
                  <c:txPr><a:bodyPr rot="-5400000" lIns="38100" rIns="38100"/>
                    <a:p><a:pPr><a:defRPr sz="800"/></a:pPr></a:p></c:txPr>
                  <c:dLblPos val="ctr"/><c:showVal val="1"/>
                </c:dLbls></c:ser>
                """;
        String move = """
                <c:layout><c:manualLayout><c:x val=".02"/><c:y val=".08"/></c:manualLayout></c:layout>
                """;
        for (boolean reverse : new boolean[]{false, true}) {
            String base = chart.replace(">20<", ">-17<").replace(">40<", ">35<")
                    .replace("<c:min val=\"0\"/>", "<c:min val=\"-100\"/>")
                    .replace("<c:max val=\"40\"/>", "<c:max val=\"100\"/>")
                    .replace("<c:majorUnit val=\"10\"/>", "<c:tickLblPos val=\"none\"/>");
            if (reverse) base = base.replace("<c:scaling>", "<c:scaling><c:orientation val=\"maxMin\"/>");
            try (var first = docs.pdf(chartDoc(docs, drawing, base.replace("</c:ser>", custom.formatted("", ""))));
                 var next = docs.pdf(chartDoc(docs, drawing, base.replace("</c:ser>", custom.formatted(move, move))))) {
                // positions 沿文字方向取坐标。逆时针九十度时，前进方向朝纸顶，行进方向朝右。
                var a = positions(first);
                var b = positions(next);
                float d = reverse ? -6.4f : 6.4f;
                require(Math.abs(b.get("7") - a.get("7") - d) < .1 && Math.abs(b.get("5") - a.get("5") + d) < .1
                                && Math.abs(positions(next, true).get("5") - positions(first, true).get("5") - 4) < .1,
                        "旋转标签手动位移 " + reverse + " " + a + " " + b);
            }
        }

        // 移动标题只改变标题坐标，不能推移分类轴。
        String layout = """
                <c:layout><c:manualLayout><c:xMode val="edge"/><c:yMode val="edge"/>
                  <c:x val=".1"/><c:y val=".1"/></c:manualLayout></c:layout>
                """;
        String moved = layout.replace(".1", ".35");
        try (var first = docs.pdf(chartDoc(docs, drawing, chart.replace("</c:title>", layout + "</c:title>")));
             var next = docs.pdf(chartDoc(docs, drawing, chart.replace("</c:title>", moved + "</c:title>")))) {
            var a = positions(first);
            var b = positions(next);
            require(Math.abs(b.get("A") - a.get("A") - 50) < .1
                    && Math.abs(positions(next, true).get("A") - positions(first, true).get("A") - 20) < .1
                    && Math.abs(b.get("O") - a.get("O")) < .1, "图表标题的相对位置或分类轴偏移");
        }

        String labels = """
                <c:dLbls><c:txPr><a:bodyPr lIns="0" rIns="0"/></c:txPr><c:showVal val="1"/></c:dLbls>
                """;
        String bars = chart.replace("val=\"col\"", "val=\"bar\"").replace("</c:ser>", "</c:ser>" + labels)
                .replace(">20<", ">-17<").replace(">40<", ">35<").replace("<c:min val=\"0\"/>", "<c:min val=\"-40\"/>");
        for (String kind : List.of("barChart", "bar3DChart")) {
            for (boolean reverse : new boolean[]{false, true}) {
                String source = bars.replace("barChart", kind);
                if (reverse) source = source.replace("<c:scaling>", "<c:scaling><c:orientation val=\"maxMin\"/>");
                String shifted = source.replace("lIns=\"0\"", "lIns=\"114300\"").replace("rIns=\"0\"", "rIns=\"76200\"");
                try (var first = docs.pdf(chartDoc(docs, drawing, source)); var next = docs.pdf(chartDoc(docs, drawing, shifted))) {
                    var a = positions(first);
                    var b = positions(next);
                    require(Math.abs(b.get("7") - a.get("7") - (reverse ? 9 : -6)) < .1
                                    && Math.abs(b.get("5") - a.get("5") - (reverse ? -6 : 9)) < .1,
                            kind + " 横向标签内边距或反向轴错误 " + reverse);
                }
                if (!kind.equals("barChart")) continue;
                // 极短柱的文字从零轴起排，柱长变化时不能跨到轴的另一侧。
                String tiny = source.replace("<c:dLbls>", "<c:dLbls><c:dLblPos val=\"inEnd\"/>")
                        .replace("val=\"-40\"", "val=\"-4000\"").replace("val=\"40\"", "val=\"4000\"")
                        .replace("<c:majorUnit val=\"10\"/>", "<c:majorUnit val=\"2000\"/>");
                try (var first = docs.pdf(chartDoc(docs, drawing, tiny));
                     var next = docs.pdf(chartDoc(docs, drawing, tiny.replace(">-17<", ">-27<").replace(">35<", ">45<")))) {
                    var a = positions(first);
                    var b = positions(next);
                    require(Math.abs(b.get("7") - a.get("7")) < .1 && Math.abs(b.get("5") - a.get("5")) < .1,
                            "短柱标签未保留零轴一侧的空间 " + reverse + " " + a + " " + b);
                }
                // 柱内末端由实际数值端向内缩进。反轴时交换左右，点级居中只影响该点。
                for (boolean center : new boolean[]{false, true}) {
                    String point = center ? "<c:dLbl><c:idx val=\"0\"/><c:dLblPos val=\"ctr\"/></c:dLbl>" : "";
                    String ends = "<c:dLbls>" + point + "<c:dLblPos val=\"inEnd\"/>";
                    try (var first = docs.pdf(chartDoc(docs, drawing, source.replace("<c:dLbls>", ends)));
                         var next = docs.pdf(chartDoc(docs, drawing, shifted.replace("<c:dLbls>", ends)))) {
                        var a = positions(first);
                        var b = positions(next);
                        require(Math.abs(b.get("7") - a.get("7") - (center ? 0 : reverse ? -6 : 9)) < .1
                                        && Math.abs(b.get("5") - a.get("5") - (reverse ? 9 : -6)) < .1,
                                "柱内末端位置错误 " + reverse + "/" + center + " " + a + " " + b);
                    }
                }
            }
        }
    }

    private void zeroFillCharts(String drawing) throws IOException {
        // 第二系列没有自己的分类。补零后堆积折线在中间仍应经过第一系列的峰值 10。
        String source = """
                <c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart">
                  <c:chart><c:plotArea><c:%1$s><c:grouping val="%2$s"/>
                    <c:ser><c:idx val="0"/><c:order val="0"/>
                      <c:cat><c:strLit><c:pt idx="0"><c:v>A</c:v></c:pt><c:pt idx="1"><c:v>B</c:v></c:pt>
                        <c:pt idx="2"><c:v>C</c:v></c:pt><c:pt idx="3"><c:v>D</c:v></c:pt>
                        <c:pt idx="4"><c:v>E</c:v></c:pt></c:strLit></c:cat>
                      <c:val><c:numLit><c:pt idx="0"><c:v>1</c:v></c:pt><c:pt idx="1"><c:v>1</c:v></c:pt>
                        <c:pt idx="2"><c:v>10</c:v></c:pt><c:pt idx="3"><c:v>1</c:v></c:pt>
                        <c:pt idx="4"><c:v>1</c:v></c:pt></c:numLit></c:val></c:ser>
                    <c:ser><c:idx val="1"/><c:order val="1"/>%3$s
                      <c:val><c:numLit><c:ptCount val="5"/><c:pt idx="0"><c:v>2</c:v></c:pt>%4$s
                        <c:pt idx="4"><c:v>2</c:v></c:pt></c:numLit></c:val>%5$s</c:ser>
                  </c:%1$s><c:valAx><c:delete val="1"/></c:valAx><c:catAx><c:delete val="1"/></c:catAx>
                  </c:plotArea><c:dispBlanksAs val="zero"/></c:chart></c:chartSpace>
                """;
        String zeros = """
                <c:pt idx="1"><c:v>0</c:v></c:pt><c:pt idx="2"><c:v>0</c:v></c:pt><c:pt idx="3"><c:v>0</c:v></c:pt>""";
        String labels = "<c:dLbls><c:showVal val=\"1\"/></c:dLbls>";
        String marker = "<c:marker><c:symbol val=\"square\"/></c:marker>";
        for (String kind : List.of("lineChart", "areaChart", "line3DChart", "area3DChart")) {
            String smooth = kind.equals("lineChart") ? "<c:smooth val=\"0\"/>" : "";
            for (String option : kind.equals("lineChart") ? List.of("", labels, marker) : List.of("", labels)) {
                boolean standard = option.equals(marker);
                String template = standard ? source.replace("idx=\"4\"", "idx=\"2147483647\"")
                        .replace("ptCount val=\"5\"", "ptCount val=\"2147483647\"") : source;
                String group = standard ? "standard" : "stacked";
                var sparse = chartDoc(docs, drawing, template.formatted(kind, group, option, "", smooth));
                var filled = chartDoc(docs, drawing, template.formatted(kind, group, option, zeros, smooth));
                sameChartImage(docs, sparse, filled, kind + " 共享分类补零后路径、标记或标签不一致 " + option);
                if (option.equals(labels)) try (var file = docs.pdf(sparse)) {
                    require(text(file, 1).equals("20002"), kind + " 缺少共享分类中的零值标签");
                }
            }
            // 其余数值集中在 97 到 99 时，自动轴仍须包括补零点。负值反向验证上界。
            for (String sign : List.of("", "-")) {
                String band = source.replace(">1<", ">" + sign + "97<").replace(">10<", ">" + sign + "98<")
                        .replace(">2<", ">" + sign + "99<");
                var sparse = chartDoc(docs, drawing, band.formatted(kind, "standard", labels, "", smooth));
                var filled = chartDoc(docs, drawing, band.formatted(kind, "standard", labels, zeros, smooth));
                sameChartImage(docs, sparse, filled, kind + " 自动轴漏算补零点 " + sign + "97");
            }
        }
    }

    private void radarCharts(String drawing) throws IOException {
        String chart = """
                <c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart"
                              xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <c:chart><c:plotArea><c:radarChart><c:radarStyle val="standard"/>
                    <c:ser><c:idx val="0"/><c:order val="0"/>
                      <c:spPr><a:ln><a:solidFill><a:srgbClr val="008040"/></a:solidFill></a:ln></c:spPr>
                      <c:cat><c:strLit><c:pt idx="0"><c:v>North</c:v></c:pt>
                        <c:pt idx="1"><c:v>East</c:v></c:pt><c:pt idx="2"><c:v>West</c:v></c:pt></c:strLit></c:cat>
                      <c:val><c:numLit><c:pt idx="0"><c:v>32</c:v></c:pt><c:pt idx="1"><c:v>12</c:v></c:pt>
                        <c:pt idx="2"><c:v>28</c:v></c:pt></c:numLit></c:val></c:ser>
                  </c:radarChart><c:catAx/><c:valAx/></c:plotArea></c:chart>
                </c:chartSpace>
                """;
        // 同样的数据，90 磅高的图只够放 0、20、40 三个刻度；指定主单位时保留原步长。
        drawing = drawing.replace("1016000", "1143000");
        var narrow = chartDoc(docs, drawing.replace("2540000", "1016000"), chart.replace("North", "NorthWestNorthWest")
                .replace("<c:valAx/>", "<c:valAx><c:tickLblPos val=\"none\"/></c:valAx>"));
        try (var file = docs.pdf(narrow)) {
            require(text(file, 1).contains("NorthWestNorthWest"), "PDF 雷达图长分类名无法复制");
            var image = new PDFRenderer(file).renderImage(0, 2);
            boolean colored = false;
            for (int y = 0; y < image.getHeight() && !colored; y++) {
                for (int x = 0; x < image.getWidth() && !colored; x++) {
                    colored = (image.getRGB(x, y) & 0xFFFFFF) == 0x008040;
                }
            }
            require(colored, "PDF 窄雷达图只画了文字");
        }
    }

    private void projectedColumns(String drawing, String chart) throws IOException {
        String area = drawing.replace("2540000", "4572000").replace("1016000", "3048000");
        String source = chart.replace("barChart", "bar3DChart")
                .replace("<c:plotArea>", """
                        <c:view3D><c:rotX val="30"/><c:rotY val="30"/><c:rAngAx val="1"/></c:view3D>
                        <c:plotArea><c:layout><c:manualLayout><c:layoutTarget val="inner"/>
                        <c:xMode val="edge"/><c:yMode val="edge"/><c:x val=".2"/><c:y val=".1"/>
                        <c:w val=".7"/><c:h val=".75"/></c:manualLayout></c:layout>""")
                .replace("</c:bar3DChart>", "<c:gapDepth val=\"100\"/></c:bar3DChart>")
                .replace(">40<", ">50<")
                .replaceFirst("(?s)<c:valAx>.*?</c:valAx>", """
                        <c:valAx><c:majorGridlines><c:spPr><a:ln><a:solidFill>
                        <a:srgbClr val="0390AB"/></a:solidFill></a:ln></c:spPr></c:majorGridlines></c:valAx>""");
        var doc = chartDoc(docs, area, source);
        String ticks = chartText(docs, doc);
        require(ticks.contains("50") && !ticks.contains("60"), "三维柱图在主刻度处不应再进一级");
        // 显式的零点交叉与自动零点一致。按千显示不能改变主刻度区间，单位说明和轴标题分开定位。
        String units = source.replace("<c:catAx/>", "<c:catAx><c:crossesAt val=\"0\"/></c:catAx>")
                .replace(">20<", ">20000<").replace(">50<", ">50000<")
                .replace("</c:valAx>", """
                        <c:title><c:tx><c:rich><a:p><a:r><a:t>Sales</a:t></a:r></a:p></c:rich></c:tx></c:title>
                        <c:dispUnits><c:builtInUnit val="thousands"/><c:dispUnitsLbl><c:tx><c:rich>
                          <a:p><a:r><a:t>Thousands</a:t></a:r></a:p><a:p/>
                        </c:rich></c:tx></c:dispUnitsLbl></c:dispUnits></c:valAx>""");
        String projected = chartText(docs, chartDoc(docs, area, units));
        require(projected.contains("Sales") && projected.contains("Thousands")
                && projected.contains("50") && !projected.contains("60"), "计量单位挤入轴标题或改变了三维刻度");
        var layered = chartDoc(docs, area, units.replace("clustered", "standard"));
        try (var file = docs.pdf(layered)) {
            var labels = positions(file);
            require(labels.containsKey("T") && labels.containsKey("S"), "三维标准分组未绘出轴题和倍率");
        }
        String manual = units.replace("<c:dispUnitsLbl>", """
                <c:dispUnitsLbl><c:layout><c:manualLayout><c:xMode val="edge"/><c:yMode val="edge"/>
                  <c:x val=".07"/><c:y val=".4"/></c:manualLayout></c:layout>""")
                .replace("Thousands</a:t></a:r></a:p><a:p/>",
                        "Thousands</a:t></a:r></a:p><a:p><a:r><a:t>EUR</a:t></a:r></a:p>");
        var caption = chartDoc(docs, area, manual);
        try (var file = docs.pdf(caption)) {
            var columns = positions(file, true);
            require(Math.abs(columns.get("T") - columns.get("E")) > 3, "倍率说明的两行不可叠印");
        }
        String low = area.replace("3048000", "1524000");
        String dual = units.replace("clustered", "standard").replace("Thousands", "Thousands of units");
        try (var file = docs.pdf(chartDoc(docs, low, dual))) {
            var columns = positions(file, true);
            require(Math.abs(columns.get("S") - columns.get("T")) > 3,
                    "纵轴过短时自动标题和倍率应错列 " + columns);
        }
        String after = source.replace(">50<", ">50.01<");
        require(chartText(docs, chartDoc(docs, area, after)).contains("60"), "越过主刻度的数值不能被截平");
        String fixed = after.replace("<c:valAx>", "<c:valAx><c:scaling><c:max val=\"70\"/></c:scaling>")
                .replace("</c:valAx>", "<c:majorUnit val=\"7\"/></c:valAx>");
        try (var file = docs.pdf(chartDoc(docs, area, fixed))) {
            String words = text(file, 1);
            require(words.contains("70") && words.contains("63"), "三维柱图明示的上限和步长应优先 " + words);
        }
        String flat = source.replace("bar3DChart", "barChart")
                .replaceFirst("(?s)<c:view3D>.*?</c:view3D>", "").replace("<c:gapDepth val=\"100\"/>", "");
        require(chartText(docs, chartDoc(docs, area, flat)).contains("60"), "二维轴保留原有远端余量");
    }

    private void chartVolumes(String drawing, String source) throws IOException {
        projectedColumns(drawing, source);
        String plain = source.replace("barChart", "bar3DChart")
                .replace("<c:max val=\"40\"/>", "<c:max val=\"50\"/>");
        String axes = """
                <c:catAx><c:majorTickMark val="out"/><c:spPr><a:ln w="19050">
                  <a:solidFill><a:srgbClr val="A92145"/></a:solidFill></a:ln></c:spPr></c:catAx>
                <c:serAx><c:majorTickMark val="in"/><c:spPr><a:ln w="19050">
                  <a:solidFill><a:srgbClr val="7050C1"/></a:solidFill></a:ln></c:spPr></c:serAx>
                """;
        String withAxes = plain.replace("<c:catAx/>", axes).replace("</c:valAx>", """
                <c:majorTickMark val="cross"/><c:spPr><a:ln w="19050">
                <a:solidFill><a:srgbClr val="008080"/></a:solidFill></a:ln></c:spPr></c:valAx>""");
        for (String variant : List.of(withAxes, withAxes.replace("val=\"col\"", "val=\"bar\""),
                withAxes.replace("clustered", "standard"))) {
            var doc = chartDoc(docs, drawing, variant);
            try (var file = docs.pdf(doc)) {
                var page = new PDFRenderer(file).renderImage(0, 3);
                int along = 0, across = 0;
                for (int y = 0; y < page.getHeight(); y++) for (int x = 0; x < page.getWidth(); x++) {
                    int pixel = page.getRGB(x, y) & 0xffffff;
                    if (pixel == 0xA92145) along++;
                    if (pixel == 0x008080) across++;
                }
                require(along > 30 && across > 30, "三维 PDF 缺少彩色坐标轴 " + along + "/" + across);
            }
        }
        String bars = plain.replace("<c:spPr>", "<c:tx><c:v>Qty</c:v></c:tx><c:spPr>")
                .replace("<c:cat>", """
                        <c:dLbls><c:dLbl><c:idx val="0"/><c:delete val="1"/></c:dLbl>
                          <c:showCatName val="1"/><c:showSerName val="1"/><c:separator>|</c:separator>
                        </c:dLbls><c:cat>
                        """)
                .replace("</c:ser>", "</c:ser><c:dLbls><c:showVal val=\"1\"/></c:dLbls>");
        var captioned = chartDoc(docs, drawing, bars);
        try (var file = docs.pdf(captioned)) {
            String words = text(file, 1).replace(" ", "");
            require(words.contains("Qty|<Two>|40") && !words.contains("Qty|One"),
                    "三维柱形图遗漏系列名、分类或错误恢复了已删除的标签 " + words);
        }
        String disabled = bars.replace("<c:showCatName", "<c:showVal val=\"0\"/><c:showCatName");
        String shown = chartText(docs, chartDoc(docs, drawing, disabled));
        require(shown.contains("Qty|<Two>") && !shown.contains("Qty|<Two>|40") && !shown.contains("Qty|One"),
                "关闭数值应保留另外两个标签字段");
        for (String kind : List.of("box", "cylinder", "cone", "coneToMax", "pyramid", "pyramidToMax")) {
            String spec = "<c:shape val=\"" + kind + "\"/>";
            String shape = plain.replace("</c:bar3DChart>", spec + "</c:bar3DChart>");
            var column = chartDoc(docs, drawing, shape);
            require(column.warnings().stream().noneMatch(v -> v.contains("按方柱绘制")),
                    "已识别的立体形状仍警告降级为方柱 " + kind);
            if (kind.equals("box")) {
                sameChartImage(docs, column, chartDoc(docs, drawing, plain), "缺省柱体应保持长方体");
            } else {
                String own = plain.replace("</c:ser>", spec + "</c:ser><c:shape val=\"box\"/>");
                sameChartImage(docs, column, chartDoc(docs, drawing, own), "系列指定的柱形应优先 " + kind);
            }
            try (var file = docs.pdf(column)) {
                var page = new PDFRenderer(file).renderImage(0, 3);
                int top = 0, bottom = 0;
                int[] widths = new int[page.getHeight()];
                for (int y = 0; y < widths.length; y++) {
                    for (int x = 0; x < page.getWidth(); x++) {
                        int c = page.getRGB(x, y);
                        if ((c >> 8 & 255) - (c >> 16 & 255) > 30) widths[y]++;
                    }
                    if (widths[y] > 0) { if (top == 0) top = y; bottom = y; }
                }
                require(bottom - top > 20, kind + " 缺少柱体");
                int upper = widths[top + (bottom - top) / 6];
                int lower = widths[top + (bottom - top) * 4 / 5];
                boolean taper = kind.startsWith("cone") || kind.startsWith("pyramid");
                require(upper > 0 && (taper ? 4 * upper < lower : 4 * upper >= lower),
                        kind + " 顶部与底部宽度不相符 " + upper + "/" + lower);
            }
        }
    }

    private void columnLineCharts(String drawing) throws IOException {
        String columns = """
                <c:barChart><c:barDir val="col"/><c:grouping val="clustered"/>
                  <c:ser><c:tx><c:v>Count</c:v></c:tx>
                    <c:spPr><a:solidFill><a:srgbClr val="008040"/></a:solidFill></c:spPr>
                    <c:val><c:numLit><c:pt idx="0"><c:v>23</c:v></c:pt><c:pt idx="1"><c:v>27</c:v></c:pt></c:numLit></c:val>
                  </c:ser><c:dLbls><c:showVal val="0"/></c:dLbls>
                  <c:axId val="-11"/><c:axId val="-12"/>
                </c:barChart>
                """;
        String lines = """
                <c:lineChart><c:grouping val="standard"/>
                  <c:ser><c:tx><c:v>Trend</c:v></c:tx>
                    <c:spPr><a:ln w="25400"><a:solidFill><a:srgbClr val="C02040"/></a:solidFill></a:ln></c:spPr>
                    <c:dLbls><c:dLbl><c:idx val="1"/><c:delete val="1"/></c:dLbl></c:dLbls>
                    <c:cat><c:strLit><c:pt idx="0"><c:v>Jan</c:v></c:pt><c:pt idx="1"><c:v>Feb</c:v></c:pt></c:strLit></c:cat>
                    <c:val><c:numLit><c:pt idx="0"><c:v>73</c:v></c:pt><c:pt idx="1"><c:v>53</c:v></c:pt></c:numLit></c:val>
                  </c:ser><c:dLbls><c:showVal val="1"/></c:dLbls>
                  <c:axId val="-11"/><c:axId val="-12"/>
                </c:lineChart>
                """;
        String chart = """
                <c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart"
                        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <c:chart><c:plotArea>%s<c:catAx><c:axId val="-11"/></c:catAx>
                    <c:valAx><c:axId val="-12"/></c:valAx></c:plotArea>
                    <c:legend><c:legendPos val="b"/></c:legend></c:chart>
                </c:chartSpace>
                """;
        for (var groups : List.of(columns + lines, lines + columns)) {
            var doc = chartDoc(docs, drawing, chart.formatted(groups));
            require(doc.warnings().isEmpty(), "共轴组合图不应告警 " + doc.warnings());
            try (var file = docs.pdf(doc)) {
                var page = new PDFRenderer(file).renderImage(0, 2);
                String text = text(file, 1);
                require(text.contains("Jan") && text.contains("Feb") && text.contains("Trend") && text.contains("Count")
                        && text.contains("73") && !text.contains("53"), "共轴组合图缺少类别、图例或数值标签 " + text);
                int first = page.getWidth(), last = 0, low = 0, high = page.getHeight();
                // 只采绘图区，防止把图例里的短线当作数据。
                for (int y = 0; y < 130; y++) for (int x = 0; x < page.getWidth(); x++) {
                    int rgb = page.getRGB(x, y) & 0xffffff;
                    if (rgb == 0xc02040) {
                        first = Math.min(first, x);
                        last = Math.max(last, x);
                        low = Math.max(low, y);
                    } else if (rgb == 0x008040) high = Math.min(high, y);
                }
                require(last - first > 130 && low < high && high < 130, "折线和柱体没有共享数值范围");
            }
        }
        for (var other : List.of(lines.replace("-12", "-13"), lines.replace("standard", "stacked"))) {
            var doc = chartDoc(docs, drawing, chart.formatted(columns + other));
            require(doc.warnings().stream().anyMatch(w -> w.contains("组合图")) && !chartText(docs, doc).contains("Trend"),
                    "异轴或堆叠折线不能套用首组的数值轴");
        }
    }
}

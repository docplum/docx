package org.docplum.docx.checks.chart;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.typography.shaping.HarfBuzz;

import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.characterFonts;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.PdfProbe.vectorOutlines;
import static org.docplum.docx.checks.WordXml.R;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;
import static org.docplum.docx.checks.chart.ChartSamples.BAR_CHART;
import static org.docplum.docx.checks.chart.ChartSamples.DRAWING;
import static org.docplum.docx.checks.chart.ChartSamples.chartDoc;
import static org.docplum.docx.checks.chart.ChartSamples.chartText;
import static org.docplum.docx.checks.chart.ChartSamples.sameChartImage;

/** 图表数字格式、颜色、区域文字与饼图标签。 */
public record ChartLabelChecks(DocxFixtures docs) {
    public void run() throws IOException {
        chartLabelColors(DRAWING, BAR_CHART);
        chartRingLabels(DRAWING, BAR_CHART);
        chartPiePlacement(DRAWING, BAR_CHART);
        chartNumbers(DRAWING, BAR_CHART);
        splitPieCharts(DRAWING);
        chartLanguages(DRAWING, BAR_CHART);
    }

    private void chartNumbers(String drawing, String chart) throws IOException {
        String labels = """
                <c:dLbls>
                  <c:dLbl><c:idx val="0"/><c:tx><c:rich><a:p>
                    <a:fld type="VALUE"><a:t>[cached]</a:t></a:fld><a:r><a:t>%</a:t></a:r>
                  </a:p></c:rich></c:tx></c:dLbl>
                  <c:dLbl><c:idx val="1"/><c:tx><c:rich><a:p><a:r><a:t>5,5%</a:t></a:r></a:p></c:rich></c:tx></c:dLbl>
                  <c:dLbl><c:idx val="2"/><c:tx><c:rich><a:p><a:r><a:t>missing</a:t></a:r></a:p></c:rich></c:tx></c:dLbl>
                  <c:dLbl><c:idx val="3"/><c:delete val="1"/></c:dLbl>
                  <c:showVal val="1"/>
                </c:dLbls>
                """;
        String source = chart.replace("<c:cat>", labels + "<c:cat>").replace(">20<", ">34.3<")
                .replace("</c:numCache>", "<c:pt idx=\"3\"><c:v>17.8</c:v></c:pt></c:numCache>");
        for (String type : List.of("barChart", "lineChart")) {
            var doc = chartDoc(docs, drawing, source.replace("barChart", type));
            try (var file = docs.pdf(doc)) {
                String text = text(file, 1);
                require(text.contains("34.3%") && text.contains("5,5%") && !text.contains("[cached]")
                        && !text.contains("missing") && !text.contains("17.8"), type + " 字段、原文或稀疏标签错误");
            }
        }
        String pie = chart.replace("barChart", "pieChart")
                .replace("<c:barDir val=\"col\"/><c:grouping val=\"clustered\"/>", "")
                .replace("<c:cat>", "<c:dLbls><c:showVal val=\"1\"/></c:dLbls><c:cat>")
                .replace("<c:numCache>", "<c:numCache><c:formatCode>0%</c:formatCode>")
                .replace(">20<", ">0.4406<").replace("idx=\"1\"><c:v>40<", "idx=\"1\" formatCode=\"0.00%\"><c:v>0.0296<");
        try (var file = docs.pdf(chartDoc(docs, drawing, pie))) {
            String values = text(file, 1);
            require(values.contains("44%") && values.contains("2.96%"), "单点百分比精度或系列格式丢失 " + values);
        }
        String shares = pie.replace("0.4406", "1").replace("0.0296", "1")
                .replace("</c:numCache>", "<c:pt idx=\"2\"><c:v>1</c:v></c:pt></c:numCache>")
                .replace("showVal", "showPercent");
        String whole = chartText(docs, chartDoc(docs, drawing, shares));
        require(whole.split("33%", -1).length == 3 && whole.contains("34%"), "完整饼图默认占比应合计 100%");
        require(!chartText(docs, chartDoc(docs, drawing, shares.replace(">1</c:v>", ">-1</c:v>"))).contains("34%"),
                "含负数的系列不能套用整体取整");
        String hidden = shares.replace("<c:dLbls>", """
                <c:dLbls><c:dLbl><c:idx val="2"/><c:delete val="1"/></c:dLbl>
                """);
        String series = shares.substring(shares.indexOf("<c:ser>"), shares.indexOf("</c:ser>") + 8);
        for (String excluded : List.of(hidden, shares.replace(series, series + series),
                shares.replace("<c:ptCount val=\"2\"/>", "<c:ptCount val=\"4\"/>"))) {
            require(!chartText(docs, chartDoc(docs, drawing, excluded)).contains("34%"), "隐藏点、多系列、缺缓存不能按全系列分配百分比");
        }
        String precise = shares.replace("<c:dLbls>", "<c:dLbls><c:numFmt formatCode=\"0.00%\" sourceLinked=\"0\"/>");
        require(chartText(docs, chartDoc(docs, drawing, precise)).split("33\\.33%", -1).length == 4, "显式占比精度不能用默认整百分比替代");
        String anchored = chart.replace("</c:chartSpace>", "<c:userShapes xmlns:r=\"" + R + "\" r:id=\"anno\"/></c:chartSpace>");
        String boxes = """
                <c:userShapes xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart"
                 xmlns:cdr="http://schemas.openxmlformats.org/drawingml/2006/chartDrawing"
                 xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                 <cdr:relSizeAnchor><cdr:from><cdr:x>.2</cdr:x><cdr:y>.2</cdr:y></cdr:from>
                  <cdr:to><cdr:x>.9</cdr:x><cdr:y>.8</cdr:y></cdr:to>
                  <cdr:sp><cdr:txBody><a:p><a:r><a:t>$147</a:t></a:r></a:p></cdr:txBody></cdr:sp>
                 </cdr:relSizeAnchor>
                </c:userShapes>
                """;
        var annotated = DocxDocument.open(docs.input(drawing, "", rel("chart", "chart", "charts/chart.xml"), Map.of(
                "word/charts/chart.xml", anchored.getBytes(UTF_8),
                "word/charts/_rels/chart.xml.rels", rels(rel("anno", "chartUserShapes", "../drawings/note.xml")).getBytes(UTF_8),
                "word/drawings/note.xml", boxes.getBytes(UTF_8))));
        try (var file = docs.pdf(annotated)) {
            require(text(file, 1).contains("$147"), "图表附加框金额缺失");
        }
        String scaled = chart.replace("<c:valAx>", """
                <c:valAx><c:dispUnits><c:builtInUnit val="thousands"/>
                  <c:dispUnitsLbl><c:tx><c:rich><a:p><a:r><a:t>Tisuće</a:t></a:r></a:p></c:rich></c:tx></c:dispUnitsLbl>
                </c:dispUnits>
                """).replace("max val=\"40\"", "max val=\"50000\"").replace("majorUnit val=\"10\"", "majorUnit val=\"10000\"")
                .replace("<c:cat>", "<c:dLbls><c:numFmt formatCode=\"###\" sourceLinked=\"0\"/><c:showVal val=\"1\"/></c:dLbls><c:cat>")
                .replace(">20<", ">42493<").replace(">40<", ">0<");
        String grouped = scaled.replace("<c:cat><c:strLit>", "<c:cat><c:multiLvlStrRef><c:multiLvlStrCache><c:lvl>")
                .replace("</c:strLit>", """
                        </c:lvl><c:lvl><c:pt idx="0"><c:v>FY2026</c:v></c:pt></c:lvl></c:multiLvlStrCache></c:multiLvlStrRef>
                        """);
        var report = chartDoc(docs, drawing, grouped);
        try (var file = docs.pdf(report)) {
            String text = text(file, 1);
            require(text.contains("Tisuće") && text.contains("42") && text.contains("FY2026") && !text.contains("42493"),
                    "图表显示单位或多级分类丢失");
        }
        String hiddenLevels = grouped.replace("<c:catAx/>", "<c:catAx><c:noMultiLvlLbl val=\"1\"/></c:catAx>");
        require(!chartText(docs, chartDoc(docs, drawing, hiddenLevels)).contains("FY2026"), "隐藏的分类层级不应再输出");
        String vertical = chart.replace("<c:cat>", """
                <c:dLbls><c:txPr><a:bodyPr rot="-5400000"/></c:txPr>
                  <c:dLblPos val="ctr"/><c:numFmt formatCode="#,##0.0" sourceLinked="0"/><c:showVal val="1"/>
                </c:dLbls><c:cat>
                """).replace(">20<", ">22.25<");
        var upright = chartDoc(docs, drawing, vertical);
        try (var file = docs.pdf(upright)) {
            require(text(file, 1).contains("22.3"), "旋转后仍应按格式显示并复制数字");
        }
        String rich = chart.replace("<c:cat>", """
                <c:dLbls>
                  <c:dLbl><c:idx val="0"/><c:tx><c:rich><a:p>
                    <a:r><a:t>X=</a:t></a:r><a:fld type="VALUE"><a:t>old</a:t></a:fld>
                    <a:fld type="CUSTOM"><a:t>keep</a:t></a:fld>
                    <a:fld type="CATEGORYNAME"><a:t>old</a:t></a:fld>
                  </a:p></c:rich></c:tx></c:dLbl>
                  <c:dLbl><c:idx val="1"/><c:numFmt formatCode="0.00%" sourceLinked="1"/></c:dLbl>
                  <c:numFmt formatCode="0.00&quot;%&quot;" sourceLinked="0"/><c:showVal val="1"/>
                </c:dLbls><c:cat>
                """).replace("<c:numCache>", "<c:numCache><c:formatCode>0.0%</c:formatCode>")
                .replace(">20<", ">0.4406<").replace(">40<", ">0.2546<");
        var annotatedValue = chartDoc(docs, drawing, rich);
        try (var file = docs.pdf(annotatedValue)) {
            String result = text(file, 1);
            require(result.contains("X=0.44%keepOne") && result.contains("25.5%") && !result.contains("44.06%"),
                    "转义百分号、富文本未知字段或链接到源格式的标签未保留");
        }
        String money = chart.replace("<c:valAx>", """
                <c:valAx><c:numFmt formatCode="_(&quot;$&quot;* #,##0_);_(&quot;$&quot;* \\(#,##0\\);_(&quot;$&quot;* &quot;-&quot;??_);_(@_)"/>
                """).replace("min val=\"0\"", "min val=\"-1000\"").replace("max val=\"40\"", "max val=\"1000\"")
                .replace("majorUnit val=\"10\"", "majorUnit val=\"1000\"");
        try (var file = docs.pdf(chartDoc(docs, drawing, money))) {
            String values = text(file, 1);
            require(values.contains("$1,000") && values.contains("$-") && values.contains("$(1,000)"),
                    "会计坐标轴缺少金额或零值 " + values);
        }
    }

    private void splitPieCharts(String drawing) throws IOException {
        String split = "<c:splitType val=\"pos\"/><c:splitPos val=\"2\"/>";
        String source = """
                <c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart"
                              xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <c:chart><c:plotArea><c:ofPieChart><c:ofPieType val="pie"/><c:varyColors val="1"/>
                    <c:ser><c:idx val="0"/><c:order val="0"/>
                      <c:dPt><c:idx val="2"/><c:spPr><a:solidFill><a:srgbClr val="A32C23"/></a:solidFill></c:spPr></c:dPt>
                      <c:dPt><c:idx val="3"/><c:spPr><a:solidFill><a:srgbClr val="362071"/></a:solidFill></c:spPr></c:dPt>
                      <c:dPt><c:idx val="4"/><c:spPr><a:solidFill><a:srgbClr val="DAC411"/></a:solidFill></c:spPr></c:dPt>
                      <c:dLbls><c:showVal val="1"/></c:dLbls>
                      <c:val><c:numLit><c:ptCount val="4"/><c:pt idx="0"><c:v>122</c:v></c:pt>
                        <c:pt idx="1"><c:v>50</c:v></c:pt><c:pt idx="2"><c:v>20</c:v></c:pt>
                        <c:pt idx="3"><c:v>8</c:v></c:pt></c:numLit></c:val>
                    </c:ser>%s<c:serLines><c:spPr><a:ln><a:solidFill><a:srgbClr val="4CB3DF"/></a:solidFill></a:ln></c:spPr></c:serLines>
                  </c:ofPieChart></c:plotArea></c:chart>
                </c:chartSpace>
                """.formatted(split);
        for (String kind : List.of("pie", "bar")) {
            String chart = source.replace("val=\"pie\"", "val=\"" + kind + "\"");
            var doc = chartDoc(docs, drawing, chart);
            require(doc.warnings().isEmpty(), "复合饼图不应告警 " + doc.warnings());
            try (var file = docs.pdf(doc)) {
                String values = text(file, 1);
                for (String number : List.of("122", "50", "20", "8", "28")) {
                    require(values.contains(number),
                            kind + " 复合饼图缺少数值 " + number);
                }
            }
            for (String mode : List.of("<c:splitType val=\"val\"/><c:splitPos val=\"50\"/>",
                    "<c:splitType val=\"percent\"/><c:splitPos val=\"25\"/>",
                    "<c:splitType val=\"cust\"/><c:custSplit><c:secondPiePt val=\"3\"/><c:secondPiePt val=\"2\"/></c:custSplit>")) {
                sameChartImage(docs, doc, chartDoc(docs, drawing, chart.replace(split, mode)),
                        "复合饼图拆分边界、分母或自定义点顺序不一致 " + mode);
            }
        }
        String share = chartText(docs, chartDoc(docs, drawing, source.replace("showVal", "showPercent")));
        for (String pct : List.of("61%", "25%", "14%", "10%", "4%")) {
            require(share.contains(pct), "复合饼图副图占比误用分组总量 " + pct);
        }
        var unsupported = chartDoc(docs, drawing, source.replace(split, "<c:splitType val=\"auto\"/>"));
        String rendered = chartText(docs, unsupported);
        require(unsupported.warnings().stream().anyMatch(w -> w.contains("复合饼图"))
                && rendered.contains("122") && !rendered.contains("28"),
                "未明确拆分时应保留原始数据和警告");
    }

    private void chartPiePlacement(String drawing, String chart) throws IOException {
        // 图宽 200pt，圆心在 100pt，半径 30pt。含左页边距后的右缘为 142pt。
        String plot = """
                <c:plotArea><c:layout><c:manualLayout><c:xMode val="edge"/><c:yMode val="edge"/>
                <c:x val=".35"/><c:y val=".125"/><c:w val=".30"/><c:h val=".75"/></c:manualLayout></c:layout>
                """;
        String labels = """
                <c:dLbls><c:dLbl><c:idx val="0"/>
                  <c:layout><c:manualLayout><c:x val=".03"/></c:manualLayout></c:layout>
                  <c:dLblPos val="bestFit"/></c:dLbl>
                  <c:txPr><a:p><a:pPr><a:defRPr sz="500"><a:latin typeface="Arial"/></a:defRPr></a:pPr></a:p></c:txPr>
                  <c:showCatName val="1"/><c:showLeaderLines val="1"/>
                </c:dLbls>
                """;
        String spec = chart.replaceFirst("(?s)<c:title>.*?</c:title>", "").replace("<c:plotArea>", plot)
                .replace("barChart", "pieChart").replaceFirst("(?s)<c:barDir.*?<c:ser>", "<c:ser>")
                .replace("<c:cat>", labels + "<c:cat>").replace(">One<", ">Q<").replace("&lt;Two&gt;", "R")
                .replace(">40</c:v>", ">20</c:v>");
        String longName = spec.replace(">Q<", ">QQQ&#10;QQQ<");
        String tilt = "<c:view3D><c:rotX val=\"12\"/><c:rotY val=\"0\"/><c:perspective val=\"0\"/></c:view3D>";
        var shortLabel = chartDoc(docs, drawing, spec);
        var wide = chartDoc(docs, drawing, longName.replace("<c:dLblPos val=\"bestFit\"/>", ""));
        var flat = chartDoc(docs, drawing, longName.replace(".03", ".005"));
        var tilted = chartDoc(docs, drawing, longName.replace(".03", ".005").replace("pieChart", "pie3DChart")
                .replace("<c:plotArea>", tilt + "<c:plotArea>"));
        var fixed = chartDoc(docs, drawing, longName.replace("bestFit", "ctr"));
        try (var a = docs.pdf(shortLabel); var b = docs.pdf(wide); var c = docs.pdf(flat); var d = docs.pdf(tilted); var e = docs.pdf(fixed)) {
            require(positions(a).get("Q") < 142 && positions(b).get("Q") > 142
                            && positions(c).get("Q") < 142 && positions(d).get("Q") > 142 && positions(e).get("Q") < 142,
                    "自动饼图标签应同时考虑手动偏移、分行框和投影高度，保留显式居中");
            require(Math.abs(positions(a).get("R") - positions(b).get("R")) < .1,
                    "单点偏移不能改变另一点的标注");
        }

        String outside = spec.replace("bestFit", "outEnd");
        var normal = chartDoc(docs, drawing, outside.replace(".03", "0"));
        var moved = chartDoc(docs, drawing, outside.replace(".03", ".10"));
        var shifted = chartDoc(docs, drawing, outside.replace(".03", ".15"));
        var clipped = chartDoc(docs, drawing, outside.replace(".03", ".40"));
        var inward = chartDoc(docs, drawing, outside.replace(".03", "-.17"));
        var edge = chartDoc(docs, drawing, outside.replace("<c:x val=\".03\"/>", "<c:xMode val=\"edge\"/><c:x val=\".78\"/>"));
        try (var a = docs.pdf(normal); var b = docs.pdf(moved); var c = docs.pdf(shifted);
             var d = docs.pdf(clipped); var e = docs.pdf(inward); var f = docs.pdf(edge)) {
            float x = positions(a).get("Q");
            require(positions(b).get("Q") > x && Math.abs(positions(c).get("Q") - positions(b).get("Q") - 10) < .1,
                    "外标 factor 位移须相对图宽生效");
            require(Math.abs(positions(d).get("Q") - x) < .1 && Math.abs(positions(e).get("Q") - x) < .1,
                    "人工位置越界或压回饼面时须保留原栏");
            require(Math.abs(positions(f).get("Q") - 171) < .1 && Math.abs(positions(b).get("R") - positions(a).get("R")) < .1,
                    "外标 edge 指定框边，保留内边距和另一点位置");
        }

        // 旋转第一点，分别让它的中线与水平线成 30° 和 60°。
        String angle = outside.replace("<c:x val=\".03\"/>", "<c:x val=\".15\"/><c:y val=\".15\"/>")
                .replace("</c:pieChart>", "<c:firstSliceAng val=\"330\"/></c:pieChart>");
        var side = chartDoc(docs, drawing, angle);
        var upper = chartDoc(docs, drawing, angle.replace("330", "300"));
        try (var a = docs.pdf(normal); var b = docs.pdf(side); var c = docs.pdf(upper)) {
            float y = positions(a, true).get("Q") + 12;
            require(Math.abs(y - positions(b, true).get("Q") - 15) < .1
                            && Math.abs(y - positions(c, true).get("Q") - (15 * Math.sqrt(3) + 4.5)) < .1,
                    "饼图外标按扇区方向取侧边或顶角，保留标签框高度");
        }

        String fill = "<a:solidFill><a:srgbClr val=\"%s\"/></a:solidFill>";
        String area = "<c:spPr>" + fill + "</c:spPr>";
        String shiftedAuto = spec.replace(".03", ".25");
        record Surface(String paper, String sector, String ink, boolean outside) {}
        for (var color : List.of(new Surface("FFFFFF", "5B9BD5", "FEFEFE", false),
                new Surface("FFFFFF", "5B9BD5", "333333", true),
                new Surface("061122", "F5ECDD", "040B18", false),
                new Surface("061122", "F5ECDD", "F5ECDD", true),
                new Surface("DD7000", "091314", "42AA75", false))) {
            var painted = shiftedAuto.replace("</c:chart>", "</c:chart>" + area.formatted(color.paper))
                    .replace("<c:dLbls>", "<c:dPt><c:idx val=\"0\"/>" + area.formatted(color.sector) + "</c:dPt><c:dLbls>")
                    .replace("<a:latin", fill.formatted(color.ink) + "<a:latin");
            var doc = chartDoc(docs, drawing, painted);
            try (var file = docs.pdf(doc)) {
                float x = positions(file).get("Q");
                require((x > 142) == color.outside, "自动外移不应降低标签在实际底色上的对比度 " + color);
                var image = new PDFRenderer(file).renderImage(0, 4);
                int baseline = Math.round(positions(file, true).get("Q") * 4);
                int[] pixels = image.getRGB((int) (x * 4), baseline - 20, 20, 28, null, 0, 20);
                int ink = Integer.parseInt(color.ink, 16);
                require(Arrays.stream(pixels).anyMatch(rgb -> (rgb & 0xffffff) == ink), "PDF 未保留可见的标签字色 " + color);
            }
        }
        String pale = shiftedAuto.replace("<a:latin", fill.formatted("FEFEFE") + "<a:latin");
        var forced = chartDoc(docs, drawing, pale.replace("bestFit", "outEnd"));
        var boxed = chartDoc(docs, drawing, pale.replace("<c:dLblPos", area.formatted("061122") + "<c:dLblPos"));
        var translucent = chartDoc(docs, drawing, pale.replace("<c:dLblPos", area.formatted("061122")
                .replace("/>", "><a:alpha val=\"50000\"/></a:srgbClr>") + "<c:dLblPos"));
        try (var a = docs.pdf(forced); var b = docs.pdf(boxed); var c = docs.pdf(translucent)) {
            require(positions(a).get("Q") > 142 && positions(b).get("Q") > 142 && positions(c).get("Q") < 142,
                    "保留显式外标，按标签框底色判断，半透明底保留原位");
        }
    }

    private void chartRingLabels(String drawing, String chart) throws IOException {
        String move = "<c:layout><c:manualLayout><c:x val=\".16\"/><c:y val=\".05\"/></c:manualLayout></c:layout>";
        String labels = """
                <c:dLbls><c:dLbl><c:idx val="0"/>%s
                  <c:spPr><a:noFill/><a:ln><a:noFill/></a:ln></c:spPr>
                  <c:txPr><a:bodyPr wrap="square" lIns="88900" rIns="88900"/>
                    <a:p><a:pPr><a:defRPr sz="1000"/></a:pPr></a:p></c:txPr>
                </c:dLbl><c:txPr><a:p><a:pPr><a:defRPr sz="800"><a:latin typeface="Arial"/></a:defRPr></a:pPr></a:p></c:txPr>
                <c:showCatName val="1"/><c:showPercent val="1"/><c:showLeaderLines val="1"/>
                <c:leaderLines><c:spPr><a:ln w="12700"><a:solidFill><a:srgbClr val="315E7C"/></a:solidFill></a:ln></c:spPr></c:leaderLines>
                </c:dLbls>
                """.formatted(move);
        String plot = """
                <c:plotArea><c:layout><c:manualLayout><c:xMode val="edge"/><c:yMode val="edge"/>
                <c:x val=".25"/><c:y val=".10"/><c:w val=".50"/><c:h val=".80"/></c:manualLayout></c:layout>
                """;
        String spec = chart.replaceFirst("(?s)<c:title>.*?</c:title>", "").replace("<c:plotArea>", plot)
                .replace("barChart", "doughnutChart").replaceFirst("(?s)<c:barDir.*?<c:ser>", "<c:ser>")
                .replace("<c:cat>", labels + "<c:cat>").replace(">One<", ">QQQ Z<").replace("&lt;Two&gt;", "R");
        var moved = chartDoc(docs, drawing, spec);
        var auto = chartDoc(docs, drawing, spec.replace(move, ""));
        var clear = chartDoc(docs, drawing, spec.replace("88900", "0"));
        var edge = chartDoc(docs, drawing, spec.replace("<c:x val=\".16\"/>", "<c:xMode val=\"edge\"/><c:x val=\".16\"/>"));
        try (var a = docs.pdf(auto); var b = docs.pdf(moved); var c = docs.pdf(clear); var d = docs.pdf(edge)) {
            var ay = positions(a, true);
            var by = positions(b, true);
            var cy = positions(c, true);
            require(Math.abs(positions(b).get("Q") - positions(a).get("Q") - 32) < .1
                            && Math.abs(by.get("Q") - ay.get("Q") - 4) < .1
                            && Math.abs(by.get("R") - ay.get("R")) < .1 && positions(d).get("Q") < positions(a).get("Q") - 50,
                    "圆环透明标签的 factor 基于整图，edge 从图框起算，其他点不动");
            require(by.get("Z") - by.get("Q") > 10 && Math.abs(cy.get("Z") - cy.get("Q")) < .1
                            && text(b, 1).contains("33%") && text(b, 1).contains("67%"),
                    "单点字号和文字框内边距共同决定分行，分行后读回两个占比");
        }
        // 让首点移到另一点的自动位置。后一项未指定时让位，显式零偏移仍按原稿定位。
        String overlap = spec.replace(move, move.replace(".16", "-.21").replace(".05", ".30"));
        String fixed = overlap.replace("</c:dLbl>", "</c:dLbl><c:dLbl><c:idx val=\"1\"/>"
                + move.replace(".16", "0").replace(".05", "0") + "</c:dLbl>");
        try (var original = docs.pdf(auto); var free = docs.pdf(chartDoc(docs, drawing, overlap)); var manual = docs.pdf(chartDoc(docs, drawing, fixed))) {
            require(Math.abs(positions(free).get("Q") - positions(manual).get("Q")) < .1
                            && Math.abs(positions(free).get("R") - positions(original).get("R")) > 5
                            && Math.abs(positions(manual).get("R") - positions(original).get("R")) < .1,
                    "自动圆环标签应避开人工指定的位置，明示零偏移不得视为未指定");
        }
    }

    private void chartLabelColors(String drawing, String chart) throws IOException {
        String paint = "<a:solidFill><a:srgbClr val=\"%s\"/></a:solidFill>";
        String props = "<c:txPr><a:p><a:pPr><a:defRPr>" + paint + "</a:defRPr></a:pPr></a:p></c:txPr>";
        String group = "<c:dLbls>" + props.formatted("097E4B") + "<c:showVal val=\"1\"/></c:dLbls>";
        String point = "<c:dLbl><c:idx val=\"1\"/>" + props.formatted("002060") + "</c:dLbl>";
        String series = "<c:dLbls>" + point + props.formatted("D00167") + "</c:dLbls>";
        String source = chart.replace("<c:cat>", series + "<c:cat>").replace("</c:barChart>", group + "</c:barChart>");
        for (String kind : List.of("barChart", "lineChart", "pieChart")) {
            String spec = source.replace("barChart", kind);
            var doc = chartDoc(docs, drawing, spec);
            try (var file = docs.pdf(doc)) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
                require(Arrays.stream(pixels).anyMatch(rgb -> rgb == 0xff002060)
                                && Arrays.stream(pixels).anyMatch(rgb -> rgb == 0xffd00167),
                        "PDF 单点标签未按原始索引设置颜色 " + kind);
            }
        }
        String rich = "<c:tx><c:rich><a:p><a:r><a:rPr>" + paint.formatted("8800CC")
                + "</a:rPr><a:t>Tag</a:t></a:r></a:p></c:rich></c:tx>";
        // 点只给颜色时沿用组级小型大写。单点可显式关闭，也可改为等字号的全大写。
        String capitals = source.replace("barChart", "pie3DChart")
                .replace(props.formatted("097E4B"), props.formatted("097E4B")
                        .replace("<a:defRPr>", "<a:defRPr cap=\"small\" sz=\"1000\">"))
                .replace(props.formatted("002060"), rich.replace("Tag", "Qyz") + props.formatted("002060"));
        String local = props.formatted("002060").replace("<a:defRPr>", "<a:defRPr cap=\"%s\">");
        var reduced = chartDoc(docs, drawing, capitals);
        var normal = chartDoc(docs, drawing, capitals.replace(props.formatted("002060"), local.formatted("none")));
        var allCaps = chartDoc(docs, drawing, capitals.replace(props.formatted("002060"), local.formatted("all")));
        try (var a = docs.pdf(reduced); var b = docs.pdf(normal); var c = docs.pdf(allCaps)) {
            var small = fontSizes(a);
            var full = fontSizes(c);
            require(small.getOrDefault("Q", 0f) == 10 && small.getOrDefault("Y", 0f) == 8 && full.getOrDefault("Y", 0f) == 10
                            && text(b, 1).contains("Qyz"), "数据标签的大小写、字面和单点覆盖须一致");
        }
        // 同一有效样式的游程可覆盖标签设置。
        String inherited = capitals.replace("cap=\"small\"", "cap=\"all\"");
        String plainRun = rich.replace("Tag", "mA7").replace("<a:rPr>", "<a:rPr cap=\"none\">");
        String preservedCase = inherited.replace(rich.replace("Tag", "Qyz"), plainRun);
        String tiny = preservedCase.replace("cap=\"none\"", "cap=\"small\"");
        var original = chartDoc(docs, drawing, preservedCase);
        var smaller = chartDoc(docs, drawing, tiny);
        try (var a = docs.pdf(original); var b = docs.pdf(smaller)) {
            require(text(a, 1).contains("mA7") && fontSizes(b).getOrDefault("M", 0f) == 8
                            && fontSizes(b).getOrDefault("7", 0f) == 10,
                    "富文本游程应能关闭全大写或覆盖为小型大写，数字和大写字母保持字号");
        }

        String pattern = "<c:spPr><a:pattFill prst=\"pct75\">"
                + "<a:fgClr><a:srgbClr val=\"123455\"/></a:fgClr>"
                + "<a:bgClr><a:srgbClr val=\"157A54\"/></a:bgClr></a:pattFill></c:spPr>";
        String backed = source.replace(point, point.replace("</c:dLbl>", "<c:spPr><a:noFill/></c:spPr></c:dLbl>"))
                .replace(props.formatted("D00167"), pattern + props.formatted("FFFFFF"));
        for (String kind : List.of("pieChart", "pie3DChart", "doughnutChart", "barChart")) {
            var doc = chartDoc(docs, drawing, backed.replace("barChart", kind));
            try (var file = docs.pdf(doc)) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
                require(Arrays.stream(pixels).filter(rgb -> rgb == 0xff123455).count() > 50
                                && Arrays.stream(pixels).filter(rgb -> rgb == 0xff157a54).count() > 20,
                        "PDF 标签的前景和背景图案不能丢失 " + kind);
            }
        }

        String callout = "<c:extLst><c:ext uri=\"{CE6537A1-D6FC-4f65-9D91-7224C49458BB}\">"
                + "<c15:spPr xmlns:c15=\"http://schemas.microsoft.com/office/drawing/2012/chart\">"
                + "<a:prstGeom prst=\"wedgeRectCallout\"/></c15:spPr></c:ext></c:extLst>";
        String tag = backed.replace("barChart", "pie3DChart")
                .replace(pattern, pattern + "<c:showCatName val=\"1\"/><c:showLegendKey val=\"1\"/>" + callout);
        String tallDrawing = drawing.replace("1016000", "2540000");
        var card = chartDoc(docs, tallDrawing, tag);
        try (var file = docs.pdf(card);
             var explicit = docs.pdf(chartDoc(docs, tallDrawing, tag.replace(callout, "<c:separator>|</c:separator>" + callout)))) {
            String data = text(file, 1);
            require(data.contains("One") && data.contains("20") && !data.contains("One,") && text(explicit, 1).contains("One|20"),
                    "标注的缺省分隔不可覆盖明示值 " + data);
        }

        String frame = "<c:spPr><a:solidFill><a:srgbClr val=\"35728D\"><a:alpha val=\"75000\"/>"
                + "</a:srgbClr></a:solidFill></c:spPr>";
        String layout = "<c:layout><c:manualLayout><c:xMode val=\"factor\"/><c:x val=\".05\"/>"
                + "<c:y val=\"-.10\"/></c:manualLayout></c:layout>";
        String initial = source.replace(props.formatted("002060"), rich + frame).replace(">40<", ">18<");
        String top = "<c:dLblPos val=\"t\"/>";
        String marker = "<c:marker><c:symbol val=\"circle\"/><c:size val=\"5\"/></c:marker>";
        String line = initial.replace("barChart", "lineChart").replace("<c:dLbls><c:dLbl>", marker + "<c:dLbls><c:dLbl>")
                .replace(props.formatted("097E4B"), props.formatted("097E4B") + top);
        String bottom = line.replace(props.formatted("D00167"), props.formatted("D00167") + "<c:dLblPos val=\"b\"/>");
        String right = bottom.replace("</c:dLbl>", "<c:dLblPos val=\"r\"/></c:dLbl>");
        try (var upper = docs.pdf(chartDoc(docs, drawing, line));
             var larger = docs.pdf(chartDoc(docs, drawing, line.replace(marker, marker.replace("\"5\"", "\"11\""))));
             var lower = docs.pdf(chartDoc(docs, drawing, bottom));
             var beside = docs.pdf(chartDoc(docs, drawing, right))) {
            float y = positions(upper, true).get("g");
            require(Math.abs(y - positions(larger, true).get("g") - 3) < .1
                            && positions(lower, true).get("g") > y + 18
                            && positions(beside).get("g") > positions(lower).get("g") + 6
                            && positions(beside, true).get("g") > y + 8,
                    "折线标签位置应按图表组、系列、单点覆盖，并为实际标记留出半径");
        }
        // 标签仍能从 PDF 文本层提取，只有实际着色量才会暴露图框裁切。
        String plain = line.replaceFirst("(?s)<c:title>.*?</c:title>", "");
        // 不画标记仍需按标记尺寸留空。自动折线标签与显式右置走同一布局路径。
        String automatic = plain.replace(top, "").replace(frame, "");
        String hidden = automatic.replace("symbol val=\"circle\"", "symbol val=\"none\"");
        try (var on = docs.pdf(chartDoc(docs, drawing, automatic.replace(rich, rich + "<c:dLblPos val=\"r\"/>")));
             var off = docs.pdf(chartDoc(docs, drawing, hidden));
             var larger = docs.pdf(chartDoc(docs, drawing, hidden.replace("size val=\"5\"", "size val=\"11\"")));
             var unset = docs.pdf(chartDoc(docs, drawing, automatic.replace(marker, "")))) {
            float x = positions(off).get("g");
            require(Math.abs(x - positions(on).get("g")) < .1
                            && Math.abs(positions(larger).get("g") - x - 3) < .1
                            && Math.abs(positions(unset).get("g") - x - .5) < .1,
                    "折线标记的显隐、自动尺寸和显式直径须分别处理");
        }
        String zeroX = layout.replace(".05", "0");
        String sized = automatic.replace(rich, rich + props.formatted("8800CC")
                .replace("<a:defRPr>", "<a:defRPr sz=\"1200\">"));
        try (var on = docs.pdf(chartDoc(docs, drawing, sized));
             var zero = docs.pdf(chartDoc(docs, drawing, sized.replace(rich, zeroX + rich)));
             var absent = docs.pdf(chartDoc(docs, drawing, sized.replace(rich, zeroX.replace("<c:x val=\"0\"/>", "") + rich)))) {
            float y = positions(on, true).get("g");
            require(fontSizes(on).get("g") == 12 && Math.abs(positions(zero, true).get("g") - y + 8) < .1
                            && Math.abs(positions(absent, true).get("g") - y) < .1,
                    "单点字号和手动位移不依赖折线标签方向，明示 x=0 与省略 x 的纵向偏移不同");
        }
        // 同分类两个标签的自动框重合，手动偏移再越过右边界。沿边限位后须在图内实际着墨。
        String offsetSeries = automatic.substring(automatic.indexOf("<c:ser>"), automatic.indexOf("</c:ser>") + 8)
                .replace("<c:idx val=\"0\"/><c:order val=\"0\"/>", "<c:idx val=\"1\"/><c:order val=\"1\"/>")
                .replace(rich, layout.replace(".05", "1").replace("-.10", "0")
                        + rich.replace("Tag", "Box").replace("8800CC", "00864C"));
        String coincident = automatic.replace("</c:ser>", "</c:ser>" + offsetSeries);
        try (var file = docs.pdf(chartDoc(docs, drawing, coincident))) {
            var xs = positions(file);
            var image = new PDFRenderer(file).renderImage(0, 4);
            int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
            require(xs.get("x") > xs.get("g") + 10 && xs.get("x") - xs.get("g") < 150
                            && Arrays.stream(pixels).anyMatch(rgb -> rgb == 0xff00864c),
                    "折线手动标注越界时不能因自动框冲突而被整块裁掉 " + xs);
        }
        for (int rotation : new int[]{0, -5400000}) {
            String peak = plain.replace(frame, "")
                    .replace(props.formatted("D00167"), props.formatted("D00167")
                            .replace("<c:txPr>", "<c:txPr><a:bodyPr rot=\"" + rotation + "\"/>"));
            long[] ink = new long[2];
            for (int i = 0; i < 2; i++) {
                try (var file = docs.pdf(chartDoc(docs, drawing, i == 0 ? peak : peak.replace(">18<", ">40<")))) {
                    var image = new PDFRenderer(file).renderImage(0, 4);
                    int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
                    ink[i] = Arrays.stream(pixels).filter(rgb -> (rgb & 255) - (rgb >> 8 & 255) > 80
                            && (rgb >> 16 & 255) - (rgb >> 8 & 255) > 45).count();
                }
            }
            require(ink[0] > 0 && ink[1] > ink[0] * .75,
                    "折线上限的标签不应被裁切 " + rotation + " " + Arrays.toString(ink));
        }
        String high = plain.replace(">18<", ">25<");
        String low = line.substring(line.indexOf("<c:ser>"), line.indexOf("</c:ser>") + 8)
                .replace("<c:idx val=\"0\"/><c:order val=\"0\"/>", "<c:idx val=\"1\"/><c:order val=\"1\"/>")
                .replace(">18<", ">6<").replace("Tag", "Box");
        String pair = high.replace("</c:ser>", "</c:ser>" + low);
        try (var reference = docs.pdf(chartDoc(docs, drawing, pair))) {
            var pos = positions(reference, true);
            float delta = pos.get("x") - pos.get("g");
            String offset = layout.replace(".05", "0").replace("-.10", Float.toString(delta / 80));
            try (var moved = docs.pdf(chartDoc(docs, drawing, pair.replace(rich, offset + rich)))) {
                require(delta > 10 && Math.abs(positions(moved, true).get("g") - pos.get("g")) < .1,
                        "手动偏移不能覆盖后续系列的普通标签");
            }
        }
        for (int cross : new int[]{0, 10, 40}) {
            String colored = plain.replace("<c:catAx/>", "<c:catAx>" + props.formatted("BE1104")
                            + "<c:crossesAt val=\"" + cross + "\"/></c:catAx>")
                    .replace("</c:valAx>", props.formatted("5522AA") + "</c:valAx>");
            var doc = chartDoc(docs, drawing, colored);
            try (var file = docs.pdf(doc)) {
                var image = new PDFRenderer(file).renderImage(0, 4);
                int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
                require(Arrays.stream(pixels).anyMatch(rgb -> rgb == 0xffbe1104)
                                && Arrays.stream(pixels).anyMatch(rgb -> rgb == 0xff5522aa),
                        "PDF 中两条轴的文字应保留各自明示色 " + cross);
            }
        }
        String centered = line.replace("<c:min val=\"0\"/>", "<c:min val=\"-40\"/>");
        String crossed = centered.replace("<c:catAx/>",
                "<c:catAx><c:tickLblPos val=\"nextTo\"/><c:crossesAt val=\"-40\"/></c:catAx>");
        try (var zero = docs.pdf(chartDoc(docs, drawing, centered)); var edge = docs.pdf(chartDoc(docs, drawing, crossed))) {
            require(positions(edge, true).get("O") > positions(zero, true).get("O") + 8,
                    "分类标签应跟随显式轴交点，不能留在数据标签所在的零值附近");
        }
        for (String kind : List.of("barChart", "bar3DChart")) {
            String bars = initial.replace("barChart", kind);
            var shifted = chartDoc(docs, drawing, bars.replace(rich, layout + rich));
            try (var first = docs.pdf(chartDoc(docs, drawing, bars)); var next = docs.pdf(shifted)) {
                var a = positions(first);
                var b = positions(next);
                require(Math.abs(b.get("g") - a.get("g") - 10) < .1
                                && Math.abs(positions(next, true).get("g") - positions(first, true).get("g") + 8) < .1
                                && Math.abs(b.get("O") - a.get("O")) < .1,
                        "单点因子偏移应使用整图尺寸并保留相邻分类位置 " + kind);
            }
        }
        // 先量取相邻两系列的自动位置，再让第二个标签正好盖住第一项。
        String other = initial.substring(initial.indexOf("<c:ser>"), initial.indexOf("</c:ser>") + 8)
                .replace("<c:idx val=\"0\"/><c:order val=\"0\"/>", "<c:idx val=\"1\"/><c:order val=\"1\"/>")
                .replace("Tag", "Box");
        String columns = initial.replace("</c:ser>", "</c:ser>" + other);
        try (var reference = docs.pdf(chartDoc(docs, drawing, columns))) {
            var pos = positions(reference);
            float delta = pos.get("g") - pos.get("x");
            String offset = layout.replace(".05", Float.toString(delta / 200)).replace("-.10", "0");
            String withOffset = columns.replace(other, other.replace("<c:tx><c:rich>", offset + "<c:tx><c:rich>"));
            try (var moved = docs.pdf(chartDoc(docs, drawing, withOffset))) {
                require(Math.abs(delta) > 10 && Math.abs(positions(moved).get("x") - pos.get("x")) < .1,
                        "标签不能为满足手动偏移而覆盖同一分类中的其他数值");
            }
        }
        String pie = source.replace("barChart", "pieChart")
                .replace(props.formatted("002060"), rich.replace("8800CC", "FFFFFF").replace("Tag", "Running costs"));
        String wide = drawing.replace("2540000", "5715000").replace("1016000", "2540000");
        try (var file = docs.pdf(chartDoc(docs, wide, pie))) {
            var image = new PDFRenderer(file).renderImage(0, 2);
            int x = Math.round(positions(file).get("g") * 2), y = Math.round(positions(file, true).get("g") * 2);
            int[] pixels = image.getRGB(x - 8, y - 8, 16, 16, null, 0, 16);
            require(Arrays.stream(pixels).filter(rgb -> rgb != 0xffffffff).count() > 40,
                    "自动布局不能把明示白字移出放得下的扇区而在白纸上隐身");
        }
    }

    private void chartLanguages(String drawing, String chart) throws IOException {
        if (!docs.hasFont("tahoma.ttf")
                || !docs.hasFont("calibri.ttf")) return;
        String defaults = """
                <c:txPr><a:bodyPr/><a:p><a:pPr><a:defRPr lang="ur-PK" altLang="en-US">
                <a:latin typeface="Calibri"/><a:cs typeface="Tahoma"/></a:defRPr></a:pPr></a:p></c:txPr>""";
        String axis = """
                <c:catAx><c:txPr><a:bodyPr rot="-2700000"/><a:p><a:pPr>
                <a:defRPr %s/></a:pPr></a:p></c:txPr></c:catAx>""";
        var forms = new java.util.ArrayList<List<java.awt.geom.Area>>();
        for (var lang : List.of("", "lang=\"fa-IR\"", "lang=\"ur-IN\" altLang=\"fa-IR\"", "lang=\"en-US\" altLang=\"ur-IN\"")) {
            String xml = chart.replace("</c:chartSpace>", defaults + "</c:chartSpace>")
                    .replace("<c:catAx/>", axis.formatted(lang)).replace(">One<", ">X۴۵۶۷Z<");
            try (var file = docs.pdf(chartDoc(docs, drawing, xml))) {
                var names = characterFonts(file);
                require(names.keySet().containsAll(List.of("X", "۴", "Z")) && names.get("X").contains("Calibri")
                                && names.get("۴").contains("Tahoma") && names.get("Z").contains("Calibri"),
                        "图表复杂文字字体与相邻西文应按字素选槽 " + names);
                var outlines = vectorOutlines(file, "۴۵۶۷");
                require(outlines.size() == 4, "图表标签的地区数字无法提取 " + names);
                forms.add(outlines);
            }
        }
        for (int i = 0; i < 4; i++) {
            var source = Lists.first(forms).get(i);
            boolean changed = !HarfBuzz.version().isEmpty() && "۴۵۶۷".charAt(i) != '۵';
            require(source.equals(forms.get(1).get(i)) != changed && source.equals(forms.get(2).get(i))
                    && source.equals(forms.get(3).get(i)), "图表继承或覆盖的地区字形错误 " + i);
        }
    }
}

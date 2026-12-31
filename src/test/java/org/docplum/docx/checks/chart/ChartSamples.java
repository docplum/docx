package org.docplum.docx.checks.chart;

import org.apache.pdfbox.rendering.PDFRenderer;
import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import java.io.IOException;
import java.util.Arrays;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.rel;

final class ChartSamples {
    private ChartSamples() {}

    static final String DRAWING = """
            <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
              <w:r><w:drawing><wp:inline><wp:extent cx="2540000" cy="1016000"/>
                <a:graphic><a:graphicData>
                  <c:chart xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" r:id="chart"/>
                </a:graphicData></a:graphic></wp:inline></w:drawing></w:r>
            </w:p>
            """;

    static final String BAR_CHART = """
            <c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart"
                          xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <c:chart><c:title><c:tx><c:rich><a:p><a:r><a:t>A &amp; B</a:t></a:r></a:p></c:rich></c:tx></c:title>
                <c:plotArea><c:barChart><c:barDir val="col"/><c:grouping val="clustered"/>
                  <c:ser><c:idx val="0"/><c:order val="0"/>
                    <c:spPr><a:solidFill><a:srgbClr val="008040"/></a:solidFill></c:spPr>
                    <c:cat><c:strLit><c:pt idx="0"><c:v>One</c:v></c:pt>
                      <c:pt idx="1"><c:v>&lt;Two&gt;</c:v></c:pt></c:strLit></c:cat>
                    <c:val><c:numRef><c:f>Sheet1!A1:A2</c:f><c:numCache><c:ptCount val="2"/>
                      <c:pt idx="0"><c:v>20</c:v></c:pt><c:pt idx="1"><c:v>40</c:v></c:pt>
                    </c:numCache></c:numRef></c:val></c:ser>
                </c:barChart><c:catAx/><c:valAx><c:scaling><c:min val="0"/><c:max val="40"/></c:scaling>
                <c:majorUnit val="10"/></c:valAx></c:plotArea>
              </c:chart>
            </c:chartSpace>
            """;

    static final String TWO_SERIES = twoSeries();

    private static String twoSeries() {
        String chart = BAR_CHART;
        String points = chart.substring(chart.indexOf("<c:ser>"), chart.indexOf("</c:ser>") + 8);
        String second = points.replace("val=\"0\"", "val=\"1\"").replace("008040", "C04020")
                .replace(">20<", ">15<").replace(">40<", ">9<");
        return chart.replace("</c:barChart>", second + "</c:barChart>")
                .replace("<c:barDir val=\"col\"/><c:grouping val=\"clustered\"/>", "");
    }

    static DocxDocument chartDoc(DocxFixtures docs, String drawing, String xml) throws IOException {
        return DocxDocument.open(docs.input(drawing, "", rel("chart", "chart", "charts/chart.xml"),
                Map.of("word/charts/chart.xml", xml.getBytes(UTF_8))));
    }

    static String chartText(DocxFixtures docs, DocxDocument doc) throws IOException {
        try (var file = docs.pdf(doc)) {
            var output = new StringBuilder();
            for (int page = 1; page <= file.getNumberOfPages(); page++) output.append(text(file, page));
            return output.toString();
        }
    }

    static void sameChartImage(DocxFixtures docs, DocxDocument left, DocxDocument right, String message) throws IOException {
        try (var a = docs.pdf(left); var b = docs.pdf(right)) {
            var first = new PDFRenderer(a).renderImage(0, 2);
            var second = new PDFRenderer(b).renderImage(0, 2);
            int w = first.getWidth(), h = first.getHeight();
            require(w == second.getWidth() && h == second.getHeight()
                    && Arrays.equals(first.getRGB(0, 0, w, h, null, 0, w), second.getRGB(0, 0, w, h, null, 0, w)), message);
        }
    }
}

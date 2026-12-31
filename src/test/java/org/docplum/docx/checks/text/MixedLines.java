package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import java.io.IOException;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.rel;

final class MixedLines {
    private MixedLines() {}

    // 行宽取自 Word 中逐步缩窄段落得到的断行边界，实际 PDF 必须把后续文字留到下一行。
    static void checkMixedLine(DocxFixtures docs, String styles, int mode, int right, String mixed,
                               String first, String same, String next) throws IOException {
        String settings = """
                <w:settings xmlns:w="%s"><w:characterSpacingControl w:val="compressPunctuation"/>
                  <w:compat><w:useFELayout/>
                    <w:compatSetting w:name="compatibilityMode" w:val="%d" w:uri="http://schemas.microsoft.com/office/word"/>
                  </w:compat>
                </w:settings>
                """.formatted(W, mode);
        String body = "<w:p><w:pPr><w:ind w:right=\"" + right + "\"/><w:jc w:val=\"both\"/></w:pPr>"
                + "<w:r><w:t>" + mixed + "</w:t></w:r></w:p>";
        var sample = docs.input(body, "", rel("a", "settings", "settings.xml"),
                Map.of("word/settings.xml", settings.getBytes(UTF_8)), PAGE.replace("4800", "10720"), styles);
        try (var file = docs.pdf(DocxDocument.open(sample))) {
            var y = positions(file, true);
            require(Math.abs(y.get(first) - y.get(same)) < .1 && y.get(next) - y.get(first) > 5,
                    "中西文混排错误，兼容模式 " + mode + "，标点与词间空格应分别计量 " + y);
        }
    }
}

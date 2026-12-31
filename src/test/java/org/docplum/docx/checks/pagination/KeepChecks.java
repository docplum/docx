package org.docplum.docx.checks.pagination;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;

import java.io.IOException;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.paragraphLines;
import static org.docplum.docx.checks.WordXml.rel;

/** 段内同页、同页组与孤行控制。 */
public record KeepChecks(DocxFixtures docs) {
    public void run() throws IOException {
        paragraphGroups();
    }

    private void paragraphGroups() throws IOException {
        String page = PAGE.replace("2400", "3000"); // 每页容纳十行
        String next = "<w:keepNext/>", whole = "<w:keepLines/>";
        String mark = rel("s1", "settings", "settings.xml");
        for (int mode : new int[]{14, 15}) {
            byte[] flags = new String(MODERN, UTF_8).replace("15", String.valueOf(mode)).getBytes(UTF_8);
            var settings = Map.of("word/settings.xml", flags);
            // 页面可用 1920 缇。总行高相同，逐行取整后 242 缇会略超高，243 缇仍放得下。
            for (int line : new int[]{242, 243}) {
                String fixed = "<w:spacing w:line=\"%d\" w:lineRule=\"exact\"/>";
                String pair = paragraphLines("A", 1, next + fixed.formatted(1920 - 3 * line))
                        + paragraphLines("B", 3, whole + fixed.formatted(line));
                try (var file = docs.pdf(DocxDocument.open(docs.input(pair, "", mark, settings, PAGE, STYLES)))) {
                    boolean fits = line == 243;
                    require(file.getNumberOfPages() == (fits ? 1 : 2) && text(file, 1).equals(fits ? "ABBB" : "A")
                                    && (fits || text(file, 2).equals("BBB")),
                            "同页组超过一页时，末段仍按实际行高整体移页 " + mode + " / " + line);
                }
            }
            String tail = paragraphLines("C", 5, next + whole) + paragraphLines("D", 3, whole);
            for (boolean intact : new boolean[]{true, false}) {
                String first = paragraphLines("B", 4, next + (intact ? whole : "<w:widowControl w:val=\"0\"/>"));
                String body = para("A").repeat(4) + first + tail;
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", mark, settings, page, STYLES)))) {
                    if (intact || mode == 14) {
                        require(file.getNumberOfPages() == 3 && text(file, 1).equals("AAAA")
                                && text(file, 2).equals("BBBBCCCCC") && text(file, 3).equals("DDD"),
                                "过长的同页组应先换页，再按整段分页 " + mode + " / " + intact);
                    } else {
                        require(file.getNumberOfPages() == 2 && text(file, 1).equals("AAAABBB")
                                && text(file, 2).equals("BCCCCCDDD"), "新版未设段内同页的首段允许拆行");
                    }
                }
            }
            String longText = para("A").repeat(4) + paragraphLines("B", 23, whole);
            try (var file = docs.pdf(DocxDocument.open(docs.input(longText, "", mark, settings, page, STYLES)))) {
                require(file.getNumberOfPages() == 4 && text(file, 1).equals("AAAA")
                        && text(file, 2).equals("B".repeat(10)) && text(file, 3).equals("B".repeat(10))
                        && text(file, 4).equals("BBB"), "段内同页超长时只在段首先换页 " + mode);
            }
        }
        String body = para("A").repeat(8) + paragraphLines("B", 5, next + "<w:widowControl/>")
                + paragraphLines("C", 2, next + whole) + paragraphLines("D", 6, whole);
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", mark, Map.of("word/settings.xml", MODERN), page, STYLES)))) {
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("AAAAAAAABB")
                    && text(file, 2).equals("BBBCC") && text(file, 3).equals("DDDDDD"),
                    "段尾接连续标题时不得把续页的首行单独留在一页");
        }
    }
}

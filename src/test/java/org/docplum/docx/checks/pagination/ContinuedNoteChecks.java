package org.docplum.docx.checks.pagination;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.paragraphLines;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.row;

/** 脚注与尾注续排、合并格和跨栏引用。 */
public record ContinuedNoteChecks(DocxFixtures docs) {
    public void run() throws IOException {
        continuedNotes();
    }

    private void mergedFootnotes(String links, Map<String, byte[]> notes) throws IOException {
        String layout = """
                <w:tbl><w:tblGrid><w:gridCol w:w="1900"/><w:gridCol w:w="1100"/></w:tblGrid>
                  <w:tr><w:trPr><w:cantSplit/><w:tblHeader/></w:trPr>
                    <w:tc><w:p><w:r><w:t>H</w:t><w:footnoteReference w:id="1"/></w:r></w:p></w:tc><w:tc>%s</w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:vMerge w:val="restart"/></w:tcPr>%s</w:tc><w:tc>%s</w:tc></w:tr>
                  <w:tr><w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc><w:tc>%s</w:tc></w:tr>
                </w:tbl>
                """;
        // 合并格的续行能否留在首片取决于实际接纳的引用。第二页表头只重复引用。
        for (char reference : List.of('E', 'G')) {
            var story = new StringBuilder(para("P"));
            for (char c = 'A'; c <= 'O'; c++) {
                String p = paragraphLines(String.valueOf(c), 1, c == 'C' ? "<w:spacing w:before=\"60\"/>" : "");
                story.append(c == reference ? p.replace("</w:r>", "<w:footnoteReference w:id=\"2\"/></w:r>") : p);
            }
            String body = para("S") + layout.formatted(para("h"), story, para("x"), para("y")) + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", links, notes, PAGE.replace("2400", "3660"), STYLES)))) {
                String a = text(file, 1), b = text(file, 2);
                boolean early = reference == 'E';
                require(file.getNumberOfPages() == (early ? 2 : 3)
                                && a.equals(early ? "SH1hPABCDE2xyXXYY" : "SH1hPABCDEFxyXX")
                                && b.equals(early ? "H1hFGHIJKLMNOZ" : "H1hG2HIJKLMNOYY")
                                && (early || text(file, 3).equals("Z")),
                        "合并格拆片必须同步调整引用、脚注和重复表头 " + reference + " " + a + " / " + b + " " + file.getNumberOfPages());
                var calls = file.getPage(1).getAnnotations();
                require(calls.size() == (early ? 1 : 2) && ((PDAnnotationLink) Lists.last(calls)).getDestination()
                                instanceof PDPageDestination to && to.retrievePageNumber() == (early ? 0 : 1),
                        "合并格链接应落在注实际出现的页面");
            }
        }
    }

    private void noteTransitions(String links, String notes, String settings) throws IOException {
        var parts = Map.of("word/footnotes.xml", notes.formatted(W, paragraphLines("X", 6, "<w:keepLines/>"),
                para("Y")).getBytes(UTF_8), "word/settings.xml", settings.getBytes(UTF_8));
        String cols = "<w:cols w:num=\"2\" w:space=\"240\"/>";
        String sheet = PAGE.replace("4800", "6000");
        String article = """
                <w:p><w:pPr><w:spacing w:line="480" w:lineRule="exact"/>%s</w:pPr>
                  <w:r><w:t>A</w:t>%s</w:r></w:p>""";
        String call = "<w:footnoteReference w:id=\"1\"/>";
        // 正文行 24 磅、不可拆整注 84 磅。脚注差一缇放不下时，右栏仍可排正文。
        for (int height : List.of(2639, 2640, 2641)) {
            String body = article.formatted("", call + "<w:br w:type=\"column\"/>") + para("Z");
            String paper = sheet.replace("2400", Integer.toString(height));
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, cols, links, parts, paper, STYLES)))) {
                boolean deferred = height < 2640;
                require(file.getNumberOfPages() == 2 && text(file, deferred ? 2 : 1).contains("StartXXXXXX")
                                && positions(file, false, deferred ? 1 : 2).get("Z") == (deferred ? 156f : 12f),
                        "换栏时只能在换纸后兑现整注 " + height + " " + text(file, 1) + "/" + text(file, 2));
            }
        }

        // 预留归还后，两个正文栏分别容纳六行和八行。续注页可在每栏各排一行。
        for (int n : List.of(6, 14, 15, 16)) {
            String body = article.formatted("", call) + para("B").repeat(n) + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, cols, links, parts, sheet, STYLES)))) {
                int end = n == 6 ? 1 : n == 16 ? 3 : 2;
                String first = text(file, 1);
                require(file.getNumberOfPages() == Math.max(2, end) && text(file, 2).contains("StartXXXXXX")
                                && first.chars().filter(c -> c == 'B').count() == Math.min(n, 14)
                                && text(file, end).contains("Z"),
                        "整注移走后应归还首纸预留，且只进入一次续注页 " + n + " " + first);
            }
        }

        String boundary = "<w:sectPr>" + sheet + cols + "</w:sectPr>";
        for (String mode : List.of("continuous", "nextColumn", "nextPage")) {
            String body = article.formatted(boundary, call) + para("Z");
            String paper = "<w:type w:val=\"" + mode + "\"/>" + sheet;
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, cols, links, parts, paper, STYLES)))) {
                int count = mode.equals("nextPage") ? 3 : 2;
                require(file.getNumberOfPages() == count && text(file, 2).equals("StartXXXXXX")
                                && positions(file, false, count == 2 ? 1 : 3).get("Z")
                                == (mode.equals("nextColumn") ? 156f : 12f),
                        "分节应区分共纸、换栏和另起一页 " + mode);
            }
        }
        String paper = "<w:type w:val=\"nextColumn\"/>" + sheet;
        String body = article.formatted(boundary, "") + para("Z");
        // 分节后改栏距时，当前纸面仍使用原栏组。
        try (var joined = docs.pdf(DocxDocument.open(docs.input(body, cols.replace("240", "480"), links, parts, paper, STYLES)));
             var single = docs.pdf(DocxDocument.open(docs.input(body, "", links, parts, paper, STYLES)))) {
            require(joined.getNumberOfPages() == 1 && positions(joined).get("Z") == 156f
                            && single.getNumberOfPages() == 2 && positions(single).get("Z") == 12f,
                    "下一栏分节只有在可续用原栏组时才留页");
        }
    }

    // 空栏高八行。重复表头和带引用的首行各一行，脚注线一行，整注最多再放五行。
    private void tableNoteTransitions(String links, String notes, String settings) throws IOException {
        String cols = "<w:cols w:num=\"2\" w:space=\"240\"/>";
        String sheet = PAGE.replace("4800", "6000");
        String paper = "<w:type w:val=\"nextColumn\"/>" + sheet;
        String section = "<w:sectPr>" + sheet + cols + "</w:sectPr>";
        String lead = paragraphLines("A", 1, "<w:spacing w:line=\"480\" w:lineRule=\"exact\"/>" + section);
        String call = "<w:p><w:r><w:t>C</w:t><w:footnoteReference w:id=\"1\"/></w:r></w:p>";
        // 首行单独能放进空栏，但连脚注首行一起放不下。正文的首片和引用一起保留，脚注延后一次。
        for (int mode : List.of(14, 15)) for (int lines : List.of(1, 2)) for (boolean whole : List.of(false, true)) {
            String ref = call.replace("<w:p>", "<w:p><w:pPr><w:spacing w:line='1820' w:lineRule='exact'/></w:pPr>");
            String sample = "<w:tbl><w:tblGrid><w:gridCol w:w='4000'/></w:tblGrid>"
                    + row(whole ? "<w:cantSplit/>" : "", ref + para("B") + para("D")) + "</w:tbl>";
            var files = Map.of("word/footnotes.xml", notes.formatted(W, para("X").repeat(lines), para("Y")).getBytes(UTF_8),
                    "word/settings.xml", settings.replace("15", String.valueOf(mode)).getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(sample, "", links, files, PAGE, STYLES)))) {
                var first = text(file, 1);
                var next = text(file, 2);
                var calls = file.getPage(0).getAnnotations();
                require(file.getNumberOfPages() == 2 && first.equals("C1") && next.equals((mode == 14 ? "BDMore" : "BDStart") + "X".repeat(lines))
                                && calls.size() == 1 && ((PDAnnotationLink) Lists.first(calls)).getDestination()
                                instanceof PDPageDestination to && to.retrievePageNumber() == 1,
                        "空栏首格的引用与未排入的脚注 " + mode + "/" + whole + "/" + lines + " " + first + "/" + next);
            }
        }
        String table = "<w:tbl><w:tblGrid><w:gridCol w:w=\"2320\"/></w:tblGrid>"
                + row("<w:cantSplit/><w:tblHeader/>", para("H"))
                + row("", para("D").repeat(2) + call + para("E").repeat(9)) + "</w:tbl>";
        for (int n : List.of(5, 6, 9)) {
            String kept = paragraphLines("X", 1, "<w:keepNext/>").repeat(n - 1) + para("X");
            var parts = Map.of("word/footnotes.xml", notes.formatted(W, kept, para("Y")).getBytes(UTF_8),
                    "word/settings.xml", settings.getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(lead + table + para("Z"), cols, links, parts, paper, STYLES)))) {
                String first = text(file, 1), second = text(file, 2), third = text(file, 3);
                int page = n == 5 ? 2 : 3;
                require(first.equals("AHDD") && file.getNumberOfPages() == (n == 9 ? 4 : 3)
                                && second.startsWith("HC1") && (n == 5 ? second.contains("StartXXXXX") && third.endsWith("Z")
                                : second.equals("HC1EEEEEEHEEEZ") && third.equals("Start" + "X".repeat(Math.min(7, n))))
                                && (n < 9 || text(file, 4).equals("MoreXX")),
                        "脚注随实际表格片段排放，整注移页时正文继续留页 " + n + " " + first + "/" + second + "/" + third);
                var calls = file.getPage(1).getAnnotations();
                require(calls.size() == 1 && ((PDAnnotationLink) Lists.first(calls)).getDestination()
                                instanceof PDPageDestination to && to.retrievePageNumber() == page - 1,
                        "表格引用应指向脚注实际首片 " + n);
            }
        }
        // 第 2 页只容得下整注。拒收的续行必须在第 3 页按新的可用高度重试表头。
        String preceding = lead.replace("<w:t>A</w:t>", "<w:t>A</w:t><w:footnoteReference w:id=\"1\"/>");
        String kept = paragraphLines("X", 1, "<w:keepNext/>").repeat(6) + para("X");
        var parts = Map.of("word/footnotes.xml", notes.formatted(W, kept, para("Y")).getBytes(UTF_8),
                "word/settings.xml", settings.getBytes(UTF_8));
        String head = row("<w:cantSplit/><w:tblHeader/>", para("H"));
        for (boolean split : List.of(false, true)) {
            String rows = split ? row("", para("D").repeat(12)) : row("<w:cantSplit/>", para("D")).repeat(12);
            String body = preceding + "<w:tbl><w:tblGrid><w:gridCol w:w=\"2320\"/></w:tblGrid>"
                    + head + rows + "</w:tbl>" + para("Z");
            // 连续分节在原栏组内排两栏，下一栏分节只用右栏，单行长格在此切片。
            String layout = split ? paper : paper.replace("nextColumn", "continuous");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, cols, links, parts, layout, STYLES)))) {
                String first = text(file, 1), second = text(file, 2), third = text(file, 3);
                require(file.getNumberOfPages() == 3 && first.equals(split ? "A1HDDDDDDD" : "A1HDDDDDHDDDDD")
                                && second.equals("StartXXXXXXX") && third.equals(split ? "HDDDDDZ" : "HDDZ"),
                        "纯脚注页不放表头，下一页重试时恢复表头 " + first + "/" + second + "/" + third);
            }
        }
        // 同表第二条引用可与首个引用相邻，也可在下一栏。只有引用所在片段被接纳后，才并入续注。
        for (boolean split : List.of(false, true)) for (int second : List.of(4, 12)) {
            String firstNote = paragraphLines("X", 1, "<w:keepNext/>").repeat(5) + para("X");
            var paired = Map.of("word/footnotes.xml", notes.formatted(W, firstNote, para("Y")).getBytes(UTF_8),
                    "word/settings.xml", settings.getBytes(UTF_8));
            var data = new StringBuilder();
            for (int i = 1; i <= 12; i++) {
                String content = i < 3 ? para("D") : i == 3 ? call
                        : i == second ? call.replace("id=\"1\"", "id=\"2\"") : para("E");
                data.append(split ? content : row("<w:cantSplit/>", content));
            }
            String grid = "<w:tbl><w:tblGrid><w:gridCol w:w=\"2320\"/></w:tblGrid>" + head
                    + (split ? row("", data.toString()) : data) + "</w:tbl>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(lead + grid + para("Z"), cols, links, paired, paper, STYLES)))) {
                String page = text(file, 2);
                var calls = file.getPage(1).getAnnotations();
                require(file.getNumberOfPages() == 3 && text(file, 1).equals("AHDD")
                                && page.equals(second == 4 ? "HC1C2EEEEEHEEEZ" : "HC1EEEEEEHEEC2Z")
                                && text(file, 3).equals("StartXXXXXXY") && calls.size() == 2,
                        "同表引用应按实际片段一同续排 " + second + " " + split + " " + page + "/" + text(file, 3));
                for (var link : calls) require(((PDAnnotationLink) link).getDestination()
                                instanceof PDPageDestination to && to.retrievePageNumber() == 2,
                        "后续引用应链接至所在续注页");
            }
        }
    }

    private void carriedFootnotes() throws IOException {
        String links = rel("f", "footnotes", "footnotes.xml") + rel("p", "settings", "settings.xml");
        String notes = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:id="-1" w:type="separator"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="0" w:type="continuationSeparator"><w:p><w:r><w:continuationSeparator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="1">%s</w:footnote><w:footnote w:id="2">%s</w:footnote>
                </w:footnotes>
                """;
        String keep = "<w:keepLines/>";
        String cite = "<w:p><w:r><w:t>C</w:t><w:footnoteReference w:id=\"%d\"/></w:r></w:p>";
        String cell = cite.formatted(1) + cite.formatted(2) + para("D") + para("E");
        // 页底还放得下六行。第五行引用与两行脚注一起放不下，不能把另一格也截在第四行。
        for (boolean left : List.of(true, false)) {
            String plain = "<w:tc>" + para("L").repeat(7) + "</w:tc>";
            String cited = "<w:tc>" + para("R").repeat(4) + cite.formatted(1) + "</w:tc>";
            String table = "<w:tbl><w:tblGrid><w:gridCol w:w=\"2160\"/><w:gridCol w:w=\"2160\"/></w:tblGrid><w:tr>"
                    + (left ? plain + cited : cited + plain) + "</w:tr></w:tbl>";
            var files = Map.of("word/footnotes.xml", notes.formatted(W, paragraphLines("X", 2, keep), para("Y"))
                    .getBytes(UTF_8), "word/settings.xml", MODERN);
            try (var file = docs.pdf(DocxDocument.open(docs.input(para("A").repeat(2) + table, "", links, files)))) {
                String a = text(file, 1), b = text(file, 2);
                require(file.getNumberOfPages() == 2 && a.equals(left ? "AALLLLLLRRRR" : "AARRRRLLLLLL")
                                && b.equals(left ? "LC1XX" : "C1LXX"),
                        "同一行中无引用的格按剩余高度断开 " + left + " " + a + " / " + b);
            }
            // 余量 61 磅，最小行高使首片多排一行后仍可能等高。格片进度由断点决定。
            for (int floor : List.of(1199, 1200, 1201)) {
                String tr = "<w:tr><w:trPr><w:trHeight w:val=\"" + floor + "\"/></w:trPr>";
                String top = paragraphLines("A", 1, "<w:spacing w:line=\"4380\" w:lineRule=\"exact\"/>");
                var part = docs.input(top + table.replace("<w:tr>", tr), "", links, files, PAGE.replace("2400", "6080"), STYLES);
                try (var file = docs.pdf(DocxDocument.open(part))) {
                    String a = text(file, 1), b = text(file, 2);
                    require(file.getNumberOfPages() == 2 && a.equals(left ? "ALLLLLRRRR" : "ARRRRLLLLL")
                                    && b.equals(left ? "LLC1XX" : "C1LLXX"),
                            "表格最小高不应阻止无引用格继续排入 " + floor + "/" + left + " " + a + " / " + b);
                }
            }
        }
        for (boolean legacy : List.of(true, false)) for (boolean minimum : List.of(true, false)) {
            String table = "<w:tbl><w:tblGrid><w:gridCol w:w=\"3960\"/></w:tblGrid>"
                    + row(minimum ? "<w:trHeight w:val=\"720\"/>" : "", cell) + "</w:tbl>";
            var parts = Map.of("word/footnotes.xml", notes.formatted(W, paragraphLines("X", 2, keep),
                            paragraphLines("Y", 2, keep)).getBytes(UTF_8),
                    "word/settings.xml", new String(MODERN, UTF_8).replace("15", legacy ? "14" : "15").getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(para("A").repeat(2) + table, "", links, parts)))) {
                String a = text(file, 1), b = text(file, 2);
                // 兼容模式 14 明示最小高后，整行从第 2 页起排，两条脚注同页，末段续到第 3 页。
                boolean moved = legacy && minimum;
                if (moved) {
                    require(file.getNumberOfPages() == 3 && a.equals("AA") && b.equals("C1C2DXXYY")
                                    && text(file, 3).equals("E"), "旧版最小行高与脚注同页 " + a + " / " + b);
                } else {
                    require(file.getNumberOfPages() == 2 && a.equals(legacy ? "AAC1C2XX" : "AAC1XX")
                                    && b.equals(legacy ? "DEYY" : "C2DEYY"),
                            "表格续行与脚注应按兼容模式共同分页 " + legacy + " " + minimum + " " + a + " / " + b);
                }
                var link = (PDAnnotationLink) Lists.last(file.getPage(legacy && !minimum ? 0 : 1).getAnnotations());
                require(link.getDestination() instanceof PDPageDestination target && target.retrievePageNumber() == 1,
                        "续注引用应定位至脚注实际开始页");
            }
        }
        mergedFootnotes(links, Map.of("word/footnotes.xml", notes.formatted(W, paragraphLines("X", 2, keep),
                paragraphLines("Y", 2, keep)).getBytes(UTF_8), "word/settings.xml", MODERN));
        // 同页的表头及首个数据行各自带脚注。余量正好只差一缇时，不能先留下表头再移动数据行。
        String declared = new String(MODERN, UTF_8).replace("</w:settings>", """
                <w:footnotePr><w:footnote w:id="-1"/><w:footnote w:id="0"/></w:footnotePr></w:settings>
                """);
        // 临界值只检验收注规则。明确分隔符高 11 磅，避免缺 Calibri 时替代面的自然行高移动断点。
        String exactRule = notes.replace("<w:p><w:r><w:separator/>",
                "<w:p><w:pPr><w:spacing w:line=\"220\" w:lineRule=\"exact\"/></w:pPr><w:r><w:separator/>");
        var paired = Map.of("word/footnotes.xml", exactRule.formatted(W, paragraphLines("X", 2, keep),
                paragraphLines("Y", 2, keep)).getBytes(UTF_8), "word/settings.xml", declared.getBytes(UTF_8));
        // 一行 240 缇，分隔线和脚注共 700 缇。合并格引用须随格文一起移页，邻格仍可沿完整行界断开。
        String spanWithCall = """
                <w:tbl><w:tblGrid><w:gridCol w:w="2160"/><w:gridCol w:w="2160"/></w:tblGrid>
                <w:tr><w:tc><w:tcPr><w:vMerge w:val="restart"/></w:tcPr>%s</w:tc><w:tc>%s</w:tc></w:tr>
                """ + "<w:tr><w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p/></w:tc><w:tc>%s</w:tc></w:tr>".repeat(3)
                + "</w:tbl>";
        for (boolean merged : List.of(true, false)) {
            String testTable = spanWithCall.formatted(merged ? cite.formatted(1) : para("A"),
                    merged ? para("A") : cite.formatted(1), para("B"), para("C"), para("D"));
            for (int room : List.of(239, 240, 241, 480, 939, 940, 941)) {
                String lead = paragraphLines("P", 1, "<w:spacing w:line=\"" + (5600 - room) + "\" w:lineRule=\"exact\"/>");
                var test = docs.input(lead + testTable, "", links, paired, PAGE.replace("2400", "6080"), STYLES);
                try (var file = docs.pdf(DocxDocument.open(test))) {
                    String a = text(file, 1), b = text(file, 2);
                    String first = merged ? "C1A" : "AC1";
                    int page = room < 940 ? 1 : 0;
                    String kept = !merged ? "" : switch (room) {
                        case 240, 241 -> "A";
                        case 480 -> "AB";
                        case 939 -> "ABC";
                        default -> "";
                    };
                    String rest = kept.isEmpty() ? first + "BCD" : "C1" + "ABCD".substring(kept.length());
                    var calls = file.getPage(page).getAnnotations();
                    require(file.getNumberOfPages() == 2 && a.equals("P" + (page == 0 ? first + "XX" : kept))
                                    && b.equals(page == 0 ? "BCD" : rest + "XX") && calls.size() == 1
                                    && file.getPage(1 - page).getAnnotations().isEmpty()
                                    && ((PDAnnotationLink) Lists.first(calls)).getDestination() instanceof PDPageDestination to
                                    && to.retrievePageNumber() == page,
                            "穿过行界的引用与完整格引用不可混同 " + merged + " " + room + " " + a + " / " + b);
                }
            }
        }
        // 两条引用分属不同页。第一条脚注占 35 磅，邻格仍能放五行，另一格应停在第二条引用前。
        String two = "<w:tbl><w:tblGrid><w:gridCol w:w=\"2160\"/><w:gridCol w:w=\"2160\"/></w:tblGrid><w:tr>"
                + "<w:tc>" + para("L").repeat(7) + "</w:tc><w:tc>" + cite.formatted(1)
                + para("R").repeat(3) + cite.formatted(2) + "</w:tc></w:tr></w:tbl>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(two, "", links, paired)))) {
            String a = text(file, 1), b = text(file, 2);
            require(file.getNumberOfPages() == 2 && a.equals("LLLLLC1RRRXX") && b.equals("LLC2YY"),
                    "不能为下一条引用压短同表邻格或重复结算已入页的脚注 " + a + " / " + b);
        }
        // 余量可排六行，左右第六、第五行都有待移页的引用。左格可排到第五行。
        String staggered = two.replace(para("L").repeat(7), para("L").repeat(5) + cite.formatted(1) + para("L"))
                .replace(cite.formatted(1) + para("R"), para("R").repeat(2));
        String top = paragraphLines("A", 1, "<w:spacing w:line=\"4160\" w:lineRule=\"exact\"/>");
        var both = docs.input(top + staggered, "", links, paired, PAGE.replace("2400", "6080"), STYLES);
        try (var file = docs.pdf(DocxDocument.open(both))) {
            String a = text(file, 1), b = text(file, 2);
            require(file.getNumberOfPages() == 2 && a.equals("ALLLLLRRRR") && b.equals("C1LC2XXYY")
                            && file.getPage(0).getAnnotations().isEmpty() && file.getPage(1).getAnnotations().size() == 2,
                    "各格必须保留本格下一条引用之前可排的正文 " + a + " / " + b);
        }
        // 内表整行只有一条外层行带。右格末两行同进退，左格可在第六行引用之前独立断开。
        String nestedBody = para("L").repeat(5) + cite.formatted(1) + para("L");
        String pairedBody = paragraphLines("R", 4, "<w:widowControl/>").replace("</w:r>",
                "<w:br/><w:t>C</w:t><w:footnoteReference w:id=\"2\"/></w:r>");
        String labels = "<w:tr><w:trPr><w:tblHeader/></w:trPr><w:tc>" + para("H")
                + "</w:tc><w:tc>" + para("T") + "</w:tc></w:tr>";
        for (String anchor : List.of("inline", "page", "text")) {
            String position = anchor.equals("inline") ? ""
                    : "<w:tblpPr w:vertAnchor=\"" + anchor + "\" w:tblpY=\"0\" w:tblpXSpec=\"right\"/>";
            String inner = "<w:tbl><w:tblPr>" + position + "<w:tblW w:w=\"2160\" w:type=\"dxa\"/>"
                    + "<w:tblLayout w:type=\"fixed\"/></w:tblPr><w:tblGrid><w:gridCol w:w=\"2160\"/></w:tblGrid>"
                    + row("", nestedBody) + "</w:tbl>" + para("");
            String table = staggered.replace("<w:tr>", labels + "<w:tr>").replace(nestedBody, inner)
                    .replace(para("R").repeat(4) + cite.formatted(2), pairedBody);
            for (int room : List.of(1199, 1200, 1201, 1440)) {
                String lead = paragraphLines("A", 1, "<w:spacing w:line=\"" + (5360 - room) + "\" w:lineRule=\"exact\"/>");
                var test = docs.input(lead + table, "", links, paired, PAGE.replace("2400", "6080"), STYLES);
                try (var file = docs.pdf(DocxDocument.open(test))) {
                    String a = text(file, 1), b = text(file, 2);
                    require(file.getNumberOfPages() == 2 && a.equals(room < 1200 ? "AHTLLLLRRR" : "AHTLLLLLRRR")
                                    && b.equals(room < 1200 ? "HTLC1LRC2XXYY" : "HTC1LRC2XXYY")
                                    && file.getPage(0).getAnnotations().isEmpty() && file.getPage(1).getAnnotations().size() == 2,
                            "内表拆片、重复表头与脚注归属错误 " + anchor + "/" + room + " " + a + " / " + b);
                }
            }
        }
        // 两列内表右格的第二条引用先落页。左格后续容得下第一条时，不能按注号大小重用旧首片。
        String crossing = "<w:tbl><w:tblGrid><w:gridCol w:w=\"1080\"/><w:gridCol w:w=\"1080\"/></w:tblGrid><w:tr>"
                + "<w:tc>" + para("L").repeat(4) + cite.formatted(1) + para("L").repeat(3) + "</w:tc>"
                + "<w:tc>" + para("D") + cite.formatted(2) + para("D").repeat(6) + "</w:tc></w:tr></w:tbl>";
        String ordered = two.replace(para("L").repeat(7), crossing + para(""))
                .replace(cite.formatted(1) + para("R").repeat(3) + cite.formatted(2), para("Z").repeat(7));
        try (var file = docs.pdf(DocxDocument.open(docs.input(top + ordered, "", links, paired, PAGE.replace("2400", "6080"), STYLES)))) {
            String a = text(file, 1), b = text(file, 2);
            require(file.getNumberOfPages() == 2 && a.equals("ALLLDC2DZZZYY") && b.equals("LC1LLLDDDDDZZZZXX")
                            && file.getPage(0).getAnnotations().size() == 1 && file.getPage(1).getAnnotations().size() == 1,
                    "两列内表的首余片和引用归属错误 " + a + " / " + b);
        }
        String header = row("<w:cantSplit/><w:tblHeader/>", cite.formatted(1).replace(">C<", ">H<"));
        String begin = "<w:tbl><w:tblGrid><w:gridCol w:w=\"3960\"/></w:tblGrid>";
        for (int pitch : List.of(259, 260, 261)) {
            String lead = paragraphLines("A", 1, "<w:spacing w:line=\"" + pitch + "\" w:lineRule=\"exact\"/>");
            String table = begin + header + row("<w:cantSplit/>", cite.formatted(2)) + "</w:tbl>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(lead + table + para("Z"), "", links, paired)))) {
                String a = text(file, 1), b = text(file, 2);
                boolean moved = pitch > 260;
                require(file.getNumberOfPages() == 2 && a.equals(moved ? "A" : "AH1C2XXYY")
                                && b.equals(moved ? "H1C2ZXXYY" : "Z"),
                        "表头与首个数据行应合计脚注空间 " + pitch + " " + a + " / " + b);
                int targetPage = moved ? 1 : 0;
                var calls = file.getPage(targetPage).getAnnotations();
                require(calls.size() == 2, "两处引用都应落到实际页面");
                for (var call : calls) {
                    require(((PDAnnotationLink) call).getDestination() instanceof PDPageDestination target
                                    && target.retrievePageNumber() == targetPage,
                            "整组重排时不能保留试排页的脚注链接");
                }
            }
        }
        // 允许拆分时，不得提前为第二个片段的引用留位。重画表头不再次排出其脚注。
        String divided = begin + header + row("", para("D") + cite.formatted(2)) + "</w:tbl>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("A") + divided + para("Z"), "", links, paired)))) {
            String a = text(file, 1), b = text(file, 2);
            require(file.getNumberOfPages() == 2 && a.equals("AH1DXX") && b.equals("H1C2ZYY"),
                    "表头脚注只收一次，余下引用随单元格续片移动 " + a + " / " + b);
        }
        // 旧版允许第二条注独自续页，首个数据行仍在原页。续注开页也应复现下一行的表头。
        var older = Map.of("word/footnotes.xml", paired.get("word/footnotes.xml"),
                "word/settings.xml", declared.replace("15", "14").getBytes(UTF_8));
        String follow = begin + header + row("<w:cantSplit/>", cite.formatted(2))
                + row("<w:cantSplit/>", para("D")) + "</w:tbl>";
        String lead = paragraphLines("A", 1, "<w:spacing w:line=\"261\" w:lineRule=\"exact\"/>");
        try (var file = docs.pdf(DocxDocument.open(docs.input(lead + follow + para("Z"), "", links, older)))) {
            String a = text(file, 1), b = text(file, 2);
            require(file.getNumberOfPages() == 2 && a.equals("AH1C2XX") && b.equals("H1DZYY"),
                    "续注开页后应保留表头和对应的原页引用 " + a + " / " + b);
            var link = (PDAnnotationLink) Lists.first(file.getPage(1).getAnnotations());
            require(link.getDestination() instanceof PDPageDestination target && target.retrievePageNumber() == 0,
                    "重复表头中的链接仍应指向首次落页的注释");
        }
        // 容纳最后一个引用后，先尽量排入该注，再考虑同格无引用的后续文字。
        String sequence = cite.formatted(2) + para("D") + para("E") + para("F") + para("G") + para("H") + para("I");
        var loose = Map.of("word/footnotes.xml", notes.formatted(W, paragraphLines("X", 2, keep),
                paragraphLines("Y", 2, "<w:widowControl w:val=\"0\"/>")).getBytes(UTF_8), "word/settings.xml", MODERN);
        String withCall = begin + header + row("", sequence) + "</w:tbl>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("A") + withCall + para("Z"), "", links, loose)))) {
            String a = text(file, 1), b = text(file, 2);
            require(file.getNumberOfPages() == 2 && a.equals("AH1C2XXYY") && b.equals("H1DEFGHIZ"),
                    "拆格时应优先排入最后一个引用的脚注 " + a + " / " + b);
        }
        String marked = notes.replace("<w:separator/>", "<w:t>Start</w:t>")
                .replace("<w:continuationSeparator/>", "<w:t>More</w:t>");
        noteTransitions(links, marked, declared);
        tableNoteTransitions(links, marked, declared);
        var parts = Map.of("word/footnotes.xml", marked.formatted(W, paragraphLines("X", 7, keep), para("Y")).getBytes(UTF_8),
                "word/settings.xml", declared.getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(cite.formatted(1) + para("After"), "", links, parts)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("C1After") && text(file, 2).equals("StartXXXXXXX"),
                    "脚注整体移至次页时，原页仍排正文，新页使用普通分隔符 " + text(file, 2));
            var link = (PDAnnotationLink) Lists.first(file.getPage(0).getAnnotations());
            require(link.getDestination() instanceof PDPageDestination target && target.retrievePageNumber() == 1,
                    "整段脚注独占续页时，原页链接应指向续页");
        }
        var custom = Map.of("word/footnotes.xml", marked.formatted(W, paragraphLines("X", 10,
                        "<w:widowControl w:val=\"0\"/>"), para("Y")).getBytes(UTF_8),
                "word/settings.xml", declared.getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(cite.formatted(1), "", links, custom)))) {
            require(file.getNumberOfPages() == 2 && text(file, 1).contains("StartX") && text(file, 2).startsWith("MoreX"),
                    "同一脚注拆页后应保留自定义的续注分隔文字");
        }
        for (boolean legacy : new boolean[]{false, true}) {
            var split = Map.of("word/footnotes.xml", notes.formatted(W, paragraphLines("X", 10,
                            "<w:widowControl w:val=\"0\"/>"), para("Y")).getBytes(UTF_8),
                    "word/settings.xml", (legacy ? declared.replace("15", "14") : declared).getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(cite.formatted(1), "", links, split)))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).startsWith("C1X")
                        && (text(file, 1) + text(file, 2)).equals("C1" + "X".repeat(10)), "两页脚注应完整");
                var image = new PDFRenderer(file).renderImage(1, 2);
                boolean left = false, right = false;
                for (int y = 0; y < image.getHeight(); y++) {
                    if ((image.getRGB(200, y) & 255) < 230) left = true;
                    if ((image.getRGB(400, y) & 255) < 230) right = true;
                }
                require(left && right == legacy, "脚注续页分隔线应按兼容模式选择宽度 " + legacy + " " + left + " " + right);
            }

            // 续注已翻页时，只抵掉引用行自己的第一次分页。另一段的分页不能被提前消耗。
            String br = "<w:br w:type=\"page\"/>";
            for (String suffix : List.of(br, br + br, "</w:r></w:p><w:p><w:r>" + br)) {
                String body = cite.formatted(1).replace("</w:r>", suffix + "</w:r>") + para("D");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", links, split)))) {
                    int count = suffix.equals(br) ? 2 : 3;
                    require(file.getNumberOfPages() == count && text(file, count).contains("D")
                                    && (text(file, 1) + text(file, 2)).replace("D", "").equals("C1" + "X".repeat(10)),
                            "续注与显式分页的页数或正文归属错误 " + legacy + " " + suffix);
                }
            }
        }
    }

    private void continuedNotes() throws IOException {
        continuedEndnotes();
        carriedFootnotes();
        String settings = """
                <w:settings xmlns:w="%s"><w:footnotePr>
                  <w:footnote w:id="-1"/><w:footnote w:id="0"/>
                </w:footnotePr></w:settings>
                """.formatted(W);
        String footnotes = """
                <w:footnotes xmlns:w="%s">
                  <w:footnote w:id="-1" w:type="separator"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
                  <w:footnote w:id="0" w:type="continuationSeparator">
                    <w:p><w:r><w:continuationSeparator/></w:r></w:p>
                  </w:footnote>
                  <w:footnote w:id="1">%s</w:footnote>
                  <w:footnote w:id="2">%s%s</w:footnote>
                </w:footnotes>
                """.formatted(W, para("NoteA"), para("NoteB"), para("Tail"));
        String links = rel("f", "footnotes", "footnotes.xml") + rel("p", "settings", "settings.xml");
        var parts = Map.of("word/footnotes.xml", footnotes.getBytes(UTF_8), "word/settings.xml", settings.getBytes(UTF_8));
        String caption = para("A").repeat(5) + paragraphLines("Title", 1, "<w:keepNext/>")
                + "<w:p><w:r><w:t>Cite</w:t><w:footnoteReference w:id=\"1\"/></w:r></w:p>";
        try (var file = docs.pdf(DocxDocument.open(docs.input(caption, "", links, parts)))) {
            require(text(file, 1).equals("AAAAA") && text(file, 2).equals("TitleCite1NoteA"),
                    "标题须给下一段的脚注留位");
        }
        // 已有脚注时，浮表第一行的脚注仍影响标题能否留在本页。普通表格继续按行分页。
        String ref = "<w:p><w:r><w:t>R</w:t><w:footnoteReference w:id=\"%d\"/></w:r></w:p>";
        String lead = ref.formatted(1) + para("A").repeat(3) + paragraphLines("H", 1, "<w:keepNext/>");
        for (boolean placed : new boolean[]{true, false}) {
            String pos = placed ? "<w:tblPr><w:tblpPr w:vertAnchor=\"text\" w:tblpY=\"1\"/></w:tblPr>" : "";
            String table = "<w:tbl>" + pos + "<w:tblGrid><w:gridCol w:w=\"4320\"/></w:tblGrid>"
                    + row("", ref.formatted(2) + para("B").repeat(3)) + "</w:tbl>";
            try (var file = docs.pdf(DocxDocument.open(docs.input(lead + table, "", links, parts)))) {
                String a = text(file, 1), b = text(file, 2);
                require(file.getNumberOfPages() == 2 && a.equals(placed ? "R1AAANoteA" : "R1AAAHR2NoteA")
                                && b.equals(placed ? "HR2BBBNoteBTail" : "BBBNoteBTail"),
                        "浮表标题对首行脚注的预留不可外推到普通表格 " + placed + " " + a + " / " + b);
            }
        }
        for (boolean previous : new boolean[]{true, false}) {
            String cite = "<w:p><w:r><w:t>Cite</w:t><w:footnoteReference w:id=\"%s\"/></w:r></w:p>";
            String body = (previous ? cite.formatted(1) : para("Start")) + para("Fill").repeat(4)
                    + cite.formatted(2) + para("After");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", links, parts)))) {
                String a = text(file, 1), b = text(file, 2);
                require(file.getNumberOfPages() == 2 && a.endsWith(previous ? "Cite2NoteA" : "Cite1NoteB")
                        && b.equals(previous ? "AfterNoteBTail" : "AfterTail"),
                        "脚注引用与跨页续排错误 " + a + " / " + b);
                var link = (PDAnnotationLink) Lists.last(file.getPage(0).getAnnotations());
                require(link.getDestination() instanceof PDPageDestination target
                        && target.retrievePageNumber() == (previous ? 1 : 0), "脚注跳转页错误");
            }
        }
        String mark = "<w:r><w:t>Cite</w:t><w:footnoteReference w:id=\"%d\"/></w:r></w:p>";
        String spaced = "<w:p>" + mark.formatted(1) + para("Fill").repeat(3)
                + "<w:p><w:pPr><w:spacing w:after=\"160\"/></w:pPr>" + mark.formatted(2) + para("After");
        var modernParts = Map.of("word/footnotes.xml", footnotes.getBytes(UTF_8), "word/settings.xml",
                settings.replace("</w:settings>", """
                        <w:compat><w:compatSetting w:name="compatibilityMode" w:val="15"
                        w:uri="http://schemas.microsoft.com/office/word"/></w:compat></w:settings>""").getBytes(UTF_8));
        for (boolean legacy : new boolean[]{true, false}) {
            try (var file = docs.pdf(DocxDocument.open(docs.input(spaced, "", links, legacy ? parts : modernParts)))) {
                String a = text(file, 1), b = text(file, 2);
                require(file.getNumberOfPages() == 2 && a.endsWith(legacy ? "Cite2NoteA" : "FillNoteA")
                        && b.equals(legacy ? "AfterNoteBTail" : "Cite2AfterNoteBTail"),
                        "引用段落的段后距应参与脚注分页 " + a + " / " + b);
            }
        }
        // 已经放置的脚注也影响后面的普通段落。页面刚好放下四行，但段后距放不下。
        for (boolean legacy : new boolean[]{true, false}) {
            for (boolean widow : new boolean[]{true, false}) {
                String body = "<w:p>" + mark.formatted(1) + para("Fill") + """
                        <w:p><w:pPr><w:widowControl w:val="%s"/><w:spacing w:after="120"/></w:pPr>
                        <w:r><w:t>A</w:t><w:br/><w:t>B</w:t><w:br/><w:t>C</w:t><w:br/><w:t>D</w:t></w:r></w:p>
                        """.formatted(widow ? "1" : "0") + para("End");
                try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", links, legacy ? parts : modernParts)))) {
                    String a = text(file, 1), b = text(file, 2);
                    require(file.getNumberOfPages() == 2 && a.equals("Cite1Fill" + (legacy ? "ABCD" : widow ? "AB" : "ABC") + "NoteA")
                            && b.equals((legacy ? "" : widow ? "CD" : "D") + "End"),
                            "脚注上方正文末行和孤行处理错误 " + a + " / " + b);
                }
            }
        }
        String withNotice = settings.replace("</w:footnotePr>", "<w:footnote w:id=\"9\"/></w:footnotePr>");
        String entries = footnotes.replace("</w:footnotes>",
                "<w:footnote w:id=\"9\" w:type=\"continuationNotice\">" + para("Next") + "</w:footnote></w:footnotes>");
        var noticeParts = Map.of("word/footnotes.xml", entries.getBytes(UTF_8),
                "word/settings.xml", withNotice.getBytes(UTF_8));
        String reference = "<w:p><w:r><w:t>Cite</w:t><w:footnoteReference w:id=\"2\"/></w:r></w:p>";
        for (int count : new int[]{3, 4}) {
            String body = para("Line").repeat(count) + reference + para("After");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", links, noticeParts)))) {
                String a = text(file, 1), b = text(file, 2);
                require(file.getNumberOfPages() == 2 && (count == 3
                        ? a.endsWith("NoteBTail") && b.equals("After")
                        : a.endsWith("NoteBNext") && b.equals("AfterTail")), "续注提示占位或显示错误 " + a + " / " + b);
            }
        }
    }

    private void continuedEndnotes() throws IOException {
        String endnoteOptions = """
                <w:endnotePr>
                  <w:endnote w:id="-1"/><w:endnote w:id="0"/><w:endnote w:id="1"/>
                </w:endnotePr>
                """;
        String settings = "<w:settings xmlns:w=\"" + W + "\">" + endnoteOptions + "</w:settings>";
        String notes = """
                <w:endnotes xmlns:w="%s">
                  <w:endnote w:id="-1" w:type="separator">%s</w:endnote>
                  <w:endnote w:id="0" w:type="continuationSeparator">%s</w:endnote>
                  <w:endnote w:id="1" w:type="continuationNotice">%s</w:endnote>
                  <w:endnote w:id="2">%s</w:endnote>
                </w:endnotes>
                """.formatted(W, para("First"), para("Again"), para("Next"), para("N").repeat(11));
        String links = rel("e", "endnotes", "endnotes.xml") + rel("p", "settings", "settings.xml");
        String body = para("L").repeat(2) + "<w:p><w:r><w:t>C</w:t><w:endnoteReference w:id=\"2\"/></w:r></w:p>";
        var parts = Map.of("word/endnotes.xml", notes.getBytes(UTF_8), "word/settings.xml", settings.getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", links, parts)))) {
            require(file.getNumberOfPages() == 3 && text(file, 1).endsWith("FirstNNNNext")
                    && text(file, 2).equals("AgainNNNNNNNext") && text(file, 3).equals("AgainNN"),
                    "尾注在续页应使用续注分隔符，最后一页不显示续注提示");
        }

        String columns = "<w:cols w:num=\"2\" w:space=\"240\"/>";
        // 正文标记不能与续注分隔符 Again 重名，否则逐字坐标会取到后一处的 A。
        String pair = """
                <w:p><w:r><w:t>H</w:t><w:endnoteReference w:id="2"/><w:footnoteReference w:id="1"/></w:r></w:p>
                <w:p><w:r><w:t>B</w:t><w:endnoteReference w:id="3"/><w:footnoteReference w:id="2"/></w:r></w:p>
                """;
        String ends = notes.replace(para("N").repeat(11), para("X") + "</w:endnote><w:endnote w:id=\"3\">" + para("Y"));
        String feet = """
                <w:footnotes xmlns:w="%s"><w:footnote w:id="1">%s</w:footnote>
                  <w:footnote w:id="2">%s</w:footnote></w:footnotes>
                """.formatted(W, para("P"), para("Q"));
        String modern = new String(MODERN, UTF_8).replace("<w:compat>", endnoteOptions + "<w:compat>");
        // X 的引用在首节。按节放置时，noEndnote 顺延到没有引用的中节，末节不能吞掉尾注。
        for (boolean bySection : List.of(false, true)) for (boolean defer : List.of(false, true)) {
            String conf = modern.replace("<w:endnotePr>", "<w:endnotePr><w:pos w:val=\""
                    + (bySection ? "sectEnd" : "docEnd") + "\"/>");
            String boundary = "<w:p><w:pPr><w:sectPr>" + PAGE + "%s</w:sectPr></w:pPr></w:p>";
            String call = "<w:p><w:r><w:t>A</w:t><w:endnoteReference w:id=\"2\"/></w:r></w:p>";
            String article = call + boundary.formatted(defer ? "<w:noEndnote/>" : "") + para("B")
                    + boundary.formatted("<w:noEndnote w:val=\"0\"/>") + para("C");
            var sample = DocxDocument.open(docs.input(article, "<w:noEndnote/>", links, Map.of(
                    "word/endnotes.xml", ends.getBytes(UTF_8), "word/settings.xml", conf.getBytes(UTF_8))));
            try (var file = docs.pdf(sample)) {
                int expected = !bySection ? 3 : defer ? 2 : 1;
                require(file.getNumberOfPages() == 3 && text(file, expected).endsWith("FirstX"),
                        "尾注未按位置及延后标记接排到第 " + expected + " 页");
            }
        }
        String oneColumn = "<w15:footnoteColumns xmlns:w15=\"http://schemas.microsoft.com/office/word/2012/wordml\" w:val=\"1\"/>";
        for (int mode : new int[]{12, 15}) for (boolean balance : new boolean[]{true, false}) {
            String opts = mode == 12 ? settings.replace("</w:settings>", "<w:compat></w:compat></w:settings>") : modern;
            if (!balance) opts = opts.replace("<w:compat>", "<w:compat><w:noColumnBalance/>");
            var mixed = Map.of("word/endnotes.xml", ends.getBytes(UTF_8), "word/footnotes.xml", feet.getBytes(UTF_8),
                    "word/settings.xml", opts.getBytes(UTF_8));
            String layout = mode == 12 ? columns : columns + oneColumn;
            try (var file = docs.pdf(DocxDocument.open(docs.input(pair, layout, links + rel("f", "footnotes", "footnotes.xml"), mixed)))) {
                var x = positions(file);
                var y = positions(file, true);
                float dx = mode == 12 ? 0 : 114;
                require(file.getNumberOfPages() == 1 && Math.abs(x.get("B") - x.get("H") - dx) < .1f
                        && Math.abs(x.get("Y") - x.get("X") - 114) < .1f && Math.abs(x.get("P") - x.get("Q")) < .1f
                        && y.get("X") > y.get("B") && y.get("P") > y.get("X") && y.get("Q") > y.get("P")
                        && (mode == 12 ? y.get("Y") < y.get("X") && text(file, 1).contains("NextAgain")
                        : y.get("Y").equals(y.get("X")) && !text(file, 1).contains("Next")),
                        "旧版尾注接排至下一栏，新版分区平衡，脚注均在第一栏底部 " + mode + " " + x + y + text(file, 1));
            }
        }
        String longNotes = notes.replace(para("N").repeat(11), para("N").repeat(32));
        var extended = Map.of("word/endnotes.xml", longNotes.getBytes(UTF_8), "word/settings.xml", settings.getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, columns, links, extended)))) {
            String full = "Again" + "N".repeat(6) + "Next";
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("LLCiFirstNNNNext" + full)
                    && text(file, 2).equals(full + full) && text(file, 3).equals(full + "AgainNNNNN"),
                    "旧版尾注在每次换栏时显示续注分隔符与提示，最后一栏不显示提示");
        }
        var balanced = Map.of("word/endnotes.xml", longNotes.getBytes(UTF_8), "word/settings.xml", modern.getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, columns, links, balanced)))) {
            // Word 的续注首栏整体下移，版心内仍按八行计算。第二栏七行，最后一行留给提示。
            require(file.getNumberOfPages() == 3 && text(file, 1).equals("LLCiFirst" + "N".repeat(9) + "Next")
                    && text(file, 2).equals("Again" + "N".repeat(15) + "Next")
                    && text(file, 3).equals("Again" + "N".repeat(8)),
                    "新版中间页的续注分隔符只占第一栏，最后一页重新分栏且不能漏行");
        }
        String footer = "<w:ftr xmlns:w=\"" + W + "\">" + para("Floor") + "</w:ftr>";
        String tracked = longNotes.replace(para("N").repeat(32),
                para("N").repeat(16) + para("X") + para("Y") + para("N").repeat(14));
        var guarded = Map.of("word/endnotes.xml", tracked.getBytes(UTF_8), "word/settings.xml", modern.getBytes(UTF_8),
                "word/footer1.xml", footer.getBytes(UTF_8));
        for (boolean room : new boolean[]{false, true}) {
            String format = "<w:footerReference w:type=\"default\" r:id=\"ft\"/>" + columns;
            String page = room ? PAGE.replace("2400", "2640").replace("bottom=\"240", "bottom=\"480") : PAGE;
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, format, links + rel("ft", "footer", "footer1.xml"),
                    guarded, page, STYLES)))) {
                var x = positions(file, false, 2);
                var y = positions(file, true, 2);
                require(file.getNumberOfPages() == 3 && Math.abs(x.get("X") - (room ? 12 : 126)) < .1f
                        && Math.abs(x.get("Y") - 126) < .1f && y.get("F") > y.get("X") + 11
                        && (room ? y.get("X") > y.get("Y") + 95 : y.get("Y") > y.get("X") + 11),
                        "续注可用空白页边距，但不要与页脚叠印 " + x + y);
            }
        }
        String triple = "<w:cols w:num=\"3\" w:space=\"240\"/>";
        String head = "<w:p><w:pPr><w:sectPr>" + PAGE + triple + "</w:sectPr></w:pPr><w:r><w:t>S</w:t></w:r></w:p>";
        String rest = "<w:p><w:r><w:t>J</w:t><w:endnoteReference w:id=\"2\"/></w:r></w:p>" + para("K") + para("Z");
        var tail = Map.of("word/endnotes.xml", ends.getBytes(UTF_8), "word/settings.xml", modern.getBytes(UTF_8));
        try (var file = docs.pdf(DocxDocument.open(docs.input(head + rest, triple, links, tail, "<w:type w:val=\"nextColumn\"/>" + PAGE, STYLES)))) {
            var x = positions(file);
            var y = positions(file, true);
            require(file.getNumberOfPages() == 1 && x.get("J") > x.get("S") && x.get("J").equals(x.get("Z"))
                    && y.get("X") > y.get("Z") && x.get("X").equals(x.get("S")),
                    "跨节续栏的正文不可重新均分，尾注独立起栏 " + x + y);
        }
    }
}

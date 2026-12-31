package org.docplum.docx.cli;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.rejects;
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
import static org.docplum.docx.checks.WordXml.row;

/** 分栏均衡、网格节距、分页域及 CLI 测量。 */
public record ColumnChecks(DocxFixtures docs) {
    public void run() throws IOException {
        columns();
    }

    private void continuousNumbering(String boundary, String continuous) throws IOException {
        // 同一张纸只印一个页脚。分节前的换页能让下一节独占首页，分节后的换页已消耗新节首个页号。
        String control = """
                <w:footerReference w:type="first" r:id="f"/>%s<w:pgNumType w:start="4" w:fmt="lowerRoman"/>
                <w:titlePg/>
                """.formatted(continuous);
        String section = boundary.replace("</w:sectPr>", "<w:pgNumType w:start=\"11\"/></w:sectPr>");
        String field = "<w:fldSimple w:instr=\" PAGE \"><w:r><w:t>0</w:t></w:r></w:fldSimple>";
        String start = "<w:p>" + field + "</w:p>";
        String next = "<w:p><w:pPr><w:pageBreakBefore/></w:pPr>" + field + "</w:p>";
        String br = "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>";
        String footer = "<w:ftr xmlns:w=\"" + W + "\">" + para("F") + "</w:ftr>";
        var parts = Map.of("word/footer.xml", footer.getBytes(UTF_8));
        String refs = rel("f", "footer", "footer.xml");
        for (var lead : List.of(section, br + section, section + br)) {
            var data = docs.input(para("A") + lead + start + next, control, refs, parts);
            try (var file = docs.pdf(DocxDocument.open(data))) {
                if (lead.equals(section)) {
                    require(file.getNumberOfPages() == 2 && text(file, 1).equals("Axi") && text(file, 2).equals("v"),
                            "共用页沿用旧页号，正文 PAGE 格式跟随新节，续页从新节起始页号加一");
                } else if (lead.startsWith(br)) {
                    require(file.getNumberOfPages() == 3 && text(file, 2).equals("ivF") && text(file, 3).equals("v"),
                            "上一节结尾换页，新节应恢复首页页脚并重启页码");
                } else {
                    require(file.getNumberOfPages() == 3 && text(file, 2).equals("v") && text(file, 3).equals("vi"),
                            "下一节开头的换页已消耗新节首页");
                }
            }
        }
        String roman = boundary.replace("</w:sectPr>", "<w:pgNumType w:fmt=\"lowerRoman\"/></w:sectPr>");
        String override = field.replace(" PAGE ", " PAGE \\* ROMAN ");
        for (String kind : List.of("", continuous)) {
            var data = docs.input(start + roman + start + next.replace(field, field + override), kind, "", Map.of());
            try (var file = docs.pdf(DocxDocument.open(data))) {
                boolean shared = !kind.isEmpty();
                require(text(file, 1).equals(shared ? "i1" : "i")
                                && text(file, 2).equals(shared ? "2II" : "2")
                                && (shared || text(file, 3).equals("3III")),
                        "未写 pgNumType 的新节续页号，恢复十进制，并保留域指定的格式");
            }
        }
        String sharedTarget = """
                <w:p><w:fldSimple w:instr=" PAGEREF Part "><w:r><w:t>9</w:t></w:r></w:fldSimple>
                <w:fldSimple w:instr=" PAGEREF Part \\* Arabic "><w:r><w:t>99</w:t></w:r></w:fldSimple></w:p>
                """ + section + """
                <w:p><w:bookmarkStart w:id="5" w:name="Part"/><w:r><w:t>B</w:t></w:r>
                <w:bookmarkEnd w:id="5"/></w:p>""";
        var linked = DocxDocument.open(docs.input(sharedTarget, control, refs, parts));
        try (var file = docs.pdf(linked)) {
            require(text(file, 1).equals("xi11B"),
                    "书签沿用共用页的页号及目标节的数字格式。显式格式优先");
        }
        // 同一个域结果可被各节继承。连续节能挤下时合用页脚，移到下一页时必须选偶数页的部件。
        String references = "<w:footerReference w:type=\"default\" r:id=\"f\"/>"
                + "<w:footerReference w:type=\"even\" r:id=\"e\"/>";
        String dynamic = "<w:ftr xmlns:w=\"" + W + "\"><w:p><w:r><w:t>Odd 11</w:t></w:r>"
                + field.replace(">0<", ">11<") + field.replace(" PAGE ", " NUMPAGES ") + "</w:p></w:ftr>";
        var files = Map.of("word/footer.xml", dynamic.getBytes(UTF_8),
                "word/even.xml", dynamic.replace("Odd 11", "Even 11").getBytes(UTF_8),
                "word/settings.xml", ("<w:settings xmlns:w=\"" + W + "\"><w:evenAndOddHeaders/></w:settings>").getBytes(UTF_8));
        var relation = refs + rel("e", "footer", "even.xml") + rel("pages", "settings", "settings.xml");
        String marker = boundary.replace("</w:sectPr>", references + "</w:sectPr>");
        for (boolean move : new boolean[]{false, true}) {
            String body = para("Before") + (move ? br : "") + marker + para("After");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, continuous, relation, files)))) {
                int count = move ? 2 : 1;
                require(file.getNumberOfPages() == count && text(file, 1).contains("Odd111" + count)
                                && (!move || text(file, 2).contains("Even1122")),
                        "页脚模板、奇偶性或连续分节页码不一致");
            }
        }
        var restarted = DocxDocument.open(docs.input(para("A") + marker + para("B"),
                "<w:pgNumType w:start=\"4\" w:fmt=\"upperRoman\"/>", relation, files));
        try (var file = docs.pdf(restarted)) {
            require(text(file, 2).contains("Even11IV"), "节起始编号、显式格式及域外数字应分别保留");
        }
        var source = docs.input(para("A") + br + para("B"), references, relation, files);
        var original = DocxDocument.open(source);
        var damaged = Files.writeString(docs.dir().resolve("分页测量.ttf"), "bad");
        String hiddenRef = """
                <w:p><w:bookmarkStart w:id="1" w:name="PrintOnly"/><w:r><w:t>A</w:t></w:r><w:bookmarkEnd w:id="1"/>
                  <w:fldSimple w:instr=" PAGEREF PrintOnly "><w:r><w:rPr><w:webHidden/></w:rPr><w:t>99</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" PAGEREF Missing "><w:r><w:t>71</w:t></w:r></w:fldSimple></w:p>
                """;
        var printRef = DocxDocument.open(docs.input(hiddenRef, "", "", Map.of()));
        require(!printRef.warnings().isEmpty(), "读取文档时应报告缺失的引用目标");
        try (var file = docs.pdf(printRef)) {
            require(text(file, 1).equals("A171"), "webHidden 不应阻止打印时更新书签页码");
        }
        Path[] supplied = {damaged};
        var configured = original.withLayoutFonts(supplied).withFontFallback("Unknown", "Arial")
                .withInteractiveForms().withMissingSymbol(DocxDocument.MissingSymbol.BLANK);
        supplied[0] = null;
        rejects(() -> configured.writePdf(new ByteArrayOutputStream()));
        Path out = Files.writeString(docs.dir().resolve("分页测量.pdf"), "prior");
        rejects(() -> Main.convert(new String[] {source.toString(), out.toString(), "--font", damaged.toString()}));
        require(Files.readString(out).equals("prior")
                        && configured.withLayoutFonts().writePdf(new ByteArrayOutputStream()).pages() == 2,
                "字体读取错误不能改写已有文件，清空配置应恢复系统测量");
        if (docs.fonts().length > 0) {
            var shared = original.withLayoutFonts(docs.fonts()).withInteractiveForms();
            var args = new java.util.ArrayList<>(List.of(source.toString(), out.toString(), "--interactive-forms"));
            for (Path font : docs.fonts()) args.addAll(List.of("--font", font.toString()));
            Main.convert(args.toArray(String[]::new));
            try (var file = Loader.loadPDF(out.toFile())) {
                require(file.getNumberOfPages() == 2 && text(file, 2).contains("Even1122"),
                        "命令行分页结果与总页数字段不一致");
            }
            var repaired = configured.withLayoutFonts(docs.fonts());
            require(shared.writePdf(new ByteArrayOutputStream()).pages() == 2
                            && repaired.writePdf(out).pages() == 2,
                    "替换字体后的视图应恢复正确的分页");
            rejects(() -> configured.writePdf(new ByteArrayOutputStream()));
        }
        String twoPages = para("Start") + br + para("End");
        String header = """
                <w:hdr xmlns:w="%s"><w:p><w:bookmarkStart w:id="1" w:name="Top"/>
                <w:r><w:t>Running</w:t></w:r><w:bookmarkEnd w:id="1"/></w:p></w:hdr>
                """.formatted(W);
        for (String template : List.of(references, "<w:titlePg/>" + references.replace("even", "first"))) {
            boolean title = template.contains("titlePg");
            var sources = new java.util.HashMap<>(files);
            if (title) sources.remove("word/settings.xml");
            sources.put("word/header.xml", header.getBytes(UTF_8));
            String links = (title ? refs + rel("e", "footer", "even.xml") : relation) + rel("h", "header", "header.xml");
            String head = "<w:headerReference w:type=\"default\" r:id=\"h\"/>";
            String headers = head + head.replace("default", title ? "first" : "even");
            try (var file = docs.pdf(DocxDocument.open(docs.input(twoPages, headers + template, links, sources)))) {
                var first = text(file, 1);
                var second = text(file, 2);
                require(file.getNumberOfPages() == 2 && first.contains("Start") && !first.contains("End")
                                && first.contains(title ? "Even1112" : "Odd1112") && second.contains("End")
                                && second.contains(title ? "Odd1122" : "Even1122")
                                && first.contains("Running") && second.contains("Running"),
                        "跨页节丢失页眉、首页或奇偶页脚 " + template);
            }
        }
        String totalOnly = dynamic.replace(field.replace(">0<", ">11<"),
                field.replace("w:instr=", "w:fldLock=\"1\" w:instr=").replace(">0<", ">91<"));
        var locked = DocxDocument.open(docs.input(para("A") + br + para("B"),
                "<w:footerReference w:type=\"default\" r:id=\"f\"/>", refs,
                Map.of("word/footer.xml", totalOnly.getBytes(UTF_8))));
        try (var file = docs.pdf(locked)) {
            require(text(file, 1).contains("Odd11912") && text(file, 2).contains("Odd11912"),
                    "独立总页数应计算，已锁定的页号不应更新");
        }
        for (String flag : List.of("evenAndOddHeaders", "mirrorMargins")) {
            String options = "<w:settings xmlns:w=\"" + W + "\"><w:" + flag + "/></w:settings>";
            var facing = new HashMap<>(parts);
            facing.put("word/settings.xml", options.getBytes(UTF_8));
            String links = refs + rel("config", "settings", "settings.xml");
            var moved = docs.input(para("A") + br + section + start + next, control.replace("start=\"4\"", "start=\"3\""),
                    links, facing);
            try (var file = docs.pdf(DocxDocument.open(moved))) {
                require(file.getNumberOfPages() == 4 && text(file, 2).isEmpty() && text(file, 3).equals("iiiF")
                        && text(file, 4).equals("iv"), flag + " 整节移到奇数页时应补空白页并恢复首页页脚");
            }
            for (int first : new int[]{3, 4}) {
                var data = docs.input(para("A") + section + start + next, control.replace("start=\"4\"", "start=\"" + first + "\""),
                        links, facing);
                try (var file = docs.pdf(DocxDocument.open(data))) {
                    require(file.getNumberOfPages() == 2 && text(file, 1).equals("Axi") && text(file, 2).equals("iv"),
                            flag + " 连续分节的第二页应使用偶数页码，起始值 " + first);
                }
            }
        }
    }

    private void balancedColumnSpace(String continuous) throws IOException {
        String paper = """
                <w:pgSz w:w="9200" w:h="14400"/>
                <w:pgMar w:top="800" w:right="640" w:bottom="960" w:left="1000" w:header="720" w:footer="720"/>
                """;
        String first = "<w:p><w:pPr><w:sectPr>" + paper + "</w:sectPr></w:pPr></w:p>";
        String second = "<w:p><w:pPr><w:sectPr>" + continuous + paper
                + "<w:cols w:num=\"2\" w:space=\"360\"/></w:sectPr></w:pPr></w:p>";
        String row = """
                <w:p><w:pPr><w:spacing w:before="%d" w:after="%d" w:line="%d" w:lineRule="exact"/></w:pPr>
                <w:r><w:t>%s</w:t></w:r></w:p>
                """;
        StringBuilder parts = new StringBuilder(row.formatted(0, 240, 1600, "X")).append(first);
        for (int i = 0; i < 8; i++) {
            parts.append(row.formatted(i == 0 ? 240 : 0, i % 4 == 3 ? 240 : 0, 1280, Integer.toString(i)));
        }
        parts.append(second).append(row.formatted(0, 0, 300, "Y"));
        for (int mode : new int[]{14, 15}) {
            String settings = """
                    <w:settings xmlns:w="%s"><w:compat><w:useFELayout/>
                    <w:compatSetting w:name="compatibilityMode" w:val="%d" w:uri="http://schemas.microsoft.com/office/word"/>
                    </w:compat></w:settings>
                    """.formatted(W, mode);
            var sample = docs.input(parts.toString(), continuous, rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), paper, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var y = positions(file, true);
                require(Math.abs(y.get("Y") - (mode == 14 ? 414 : 424)) < .2f
                                && positions(file).get("4") > positions(file).get("3"),
                        "等宽分栏结束时应按兼容模式保留末段空白 " + mode + y);
            }
            // 换栏后的上边框全部计入续行，试排不能仍只留上半根共边。
            if (mode == 14) {
                String t = """
                        <w:tbl><w:tblPr><w:tblBorders>
                        <w:top w:val="single" w:sz="24"/><w:insideH w:val="single" w:sz="4"/>
                        <w:bottom w:val="single" w:sz="24"/></w:tblBorders><w:tblLayout w:type="fixed"/>
                        </w:tblPr><w:tblGrid><w:gridCol w:w="2000"/></w:tblGrid>
                        """ + row("", row.formatted(0, 0, 300, "A")) + row("", row.formatted(0, 0, 360, "B"))
                        + row("", row.formatted(0, 0, 360, "C")) + row("", row.formatted(0, 0, 360, "D")) + "</w:tbl>";
                String body = row.formatted(0, 0, 400, "H") + first + t + second + row.formatted(0, 0, 240, "Z");
                var columns = docs.input(body, continuous, rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8)), paper, STYLES);
                try (var file = docs.pdf(DocxDocument.open(columns))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    require(file.getNumberOfPages() == 1 && x.get("A").equals(x.get("B"))
                                    && x.get("C").equals(x.get("D")) && x.get("C") > x.get("B") + 100
                                    && Math.abs(y.get("D") - y.get("C") - 18.5f) < .2f && y.get("Z") > y.get("D"),
                            "连续节表格换栏后漏行或重叠 " + x + y);
                }
            }
            if (mode != 15) continue;
            // 长栏逐行累加时的浮点误差不能把恰好排满的 48 行判成 47 行。
            if (docs.hasFont("malgun.ttf")) {
                String section = "<w:sectPr>" + paper + "<w:cols w:num=\"2\" w:space=\"720\"/></w:sectPr>";
                String style = STYLES.replace("Calibri", "Malgun Gothic").replace("w:val=\"18\"", "w:val=\"14\"");
                String body = row.replace("w:lineRule=\"exact\"", "w:lineRule=\"auto\"");
                String line = body.formatted(0, 0, 216, "R");
                // 同样 96 行，末 9 行固定行距的临界值取自 Word 双栏试件。
                // 199、201 缇仍各 48 行，200 缇时第一栏多排一行。0 保持全篇自动行距。
                for (int tail : new int[]{0, 199, 200, 201}) {
                    String last = tail == 0 ? line : row.formatted(0, 0, tail, "R");
                    String ending = last.replace("</w:pPr>", section + "</w:pPr>");
                    String text = line.repeat(47) + body.formatted(0, 0, 216, "A")
                            + body.formatted(0, 0, 216, "B") + body.formatted(0, 0, 216, "C")
                            + line.repeat(37) + last.repeat(8) + ending + para("Z");
                    var full = docs.input(text, continuous, rel("a", "settings", "settings.xml"),
                            Map.of("word/settings.xml", settings.getBytes(UTF_8)), paper, style);
                    try (var file = docs.pdf(DocxDocument.open(full))) {
                        var x = positions(file);
                        var y = positions(file, true);
                        String left = tail == 200 ? "B" : "A";
                        String right = tail == 200 ? "C" : "B";
                        require(file.getNumberOfPages() == 1 && x.get(right) > x.get(left) + 100
                                        && y.get(left) > y.get(right) + 500 && y.get("Z") > y.get(left),
                                "双栏末九行行距 " + tail + " 换栏处或下一节位置异常 " + x + " " + y);
                    }
                }
            }
            // 连续分节的双栏标题只有一行。上一节段后距 10 磅和本节段前距 24 磅取大，
            // 试排不能跳过第一栏并用第二栏的首行间距推断栏高。
            String heading = row.formatted(0, 200, 240, "H")
                    .replace("</w:pPr>", "<w:sectPr>" + paper + "</w:sectPr></w:pPr>")
                    + row.formatted(480, 0, 240, "K") + second + row.formatted(0, 0, 240, "Z");
            var title = docs.input(heading, continuous, rel("a", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)), paper, STYLES);
            try (var file = docs.pdf(DocxDocument.open(title))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && x.get("H").equals(x.get("K"))
                                && Math.abs(y.get("K") - y.get("H") - 36) < .1f
                                && Math.abs(y.get("Z") - y.get("K") - 12) < .1f,
                        "连续节的单行标题应保留在第一栏并计入段前距 " + x + " / " + y);
            }
            // 上节已留 24 磅，下一节要求 12 或 24 磅。试排重复计入段前距会使左栏多排一行。
            for (int before : new int[]{240, 480}) {
                String four = row.formatted(0, 480, 240, "X")
                        .replace("</w:pPr>", "<w:sectPr>" + paper + "</w:sectPr></w:pPr>")
                        + row.formatted(before, 0, 240, "A") + row.formatted(0, 0, 240, "B")
                        + row.formatted(0, 0, 240, "C") + row.formatted(0, 0, 240, "D")
                        .replace("</w:pPr>", "<w:sectPr>" + continuous + paper
                                + "<w:cols w:num=\"2\" w:space=\"360\"/></w:sectPr></w:pPr>")
                        + row.formatted(0, 0, 240, "Y");
                var sampleRows = docs.input(four, continuous, rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8)), paper, STYLES);
                try (var file = docs.pdf(DocxDocument.open(sampleRows))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    require(file.getNumberOfPages() == 1 && x.get("C") > x.get("B") + 100
                                    && Math.abs(y.get("A") - y.get("C")) < .1f
                                    && Math.abs(y.get("Y") - y.get("A") - 24) < .1f,
                            "分栏试排重复计入已消耗的段距 " + before + " " + x + " / " + y);
                }
            }
            String table = "<w:tbl><w:tblGrid><w:gridCol w:w=\"2400\"/></w:tblGrid>"
                    + row("<w:trHeight w:hRule=\"exact\" w:val=\"800\"/>", row.formatted(0, 0, 360, "T"))
                    + row("<w:trHeight w:hRule=\"exact\" w:val=\"800\"/>", "<w:p/>").repeat(3) + "</w:tbl>";
            // 页内换栏的空段和可见段各带 4.1 磅段前距。页首只保留第二段。
            record Spacing(boolean pageTop, int after, float gap) {}
            for (var spacing : List.of(new Spacing(true, 0, 0), new Spacing(false, 0, 4.1f),
                    new Spacing(false, 40, 2.1f), new Spacing(false, 160, 0))) {
                String header = spacing.pageTop() ? "" : row.formatted(0, 0, 540, "H") + first;
                String body = header + row.formatted(0, 0, 360, "L") + row.formatted(0, 0, 580, "A").repeat(6)
                        + row.formatted(0, spacing.after(), 580, "B")
                        + row.formatted(82, 0, 360, "") + row.formatted(82, 0, 360, "R")
                        + table + second + row.formatted(0, 0, 280, "Z");
                var columns = docs.input(body, continuous, rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8)), paper, STYLES);
                try (var file = docs.pdf(DocxDocument.open(columns))) {
                    var y = positions(file, true);
                    require(file.getNumberOfPages() == 1 && positions(file).get("R") > positions(file).get("B")
                                    && Math.abs(y.get("R") - y.get("L") - 22.1f - spacing.gap()) < .2f
                                    && Math.abs(y.get("T") - y.get("R") - 18) < .2f,
                            "自动换栏后段前距或表格位置异常 " + spacing + y);
                }
            }
        }
    }

    // 试排接纳 A 后的浮图必须在同一轮内约束表格。D 换到窄栏后再按原列线落位，
    // 拒绝过的栏高不能把图重复带进下一轮，也不能把 Y、Z 推到纸后。
    private void balancedTableWindows() throws IOException {
        String paper = PAGE.replace("4800", "6000").replace("2400", "4400");
        String columns = """
                <w:cols w:equalWidth="0" w:num="2">
                  <w:col w:w="2720" w:space="400"/><w:col w:w="2400"/>
                </w:cols>
                """;
        String end = "<w:p><w:pPr><w:sectPr>" + paper + columns + "</w:sectPr></w:pPr><w:r><w:t>Y</w:t></w:r></w:p>";
        String table = """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="1440"/><w:jc w:val="%s"/>
                <w:tblLayout w:type="fixed"/><w:tblCellMar>
                  <w:left w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/>
                </w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="1440"/></w:tblGrid>
                """;
        for (String mark : List.of("B", "C", "D", "E", "F", "G")) {
            table += row("<w:trHeight w:val=\"400\" w:hRule=\"exact\"/>", para(mark));
        }
        table += "</w:tbl>";
        String side = rectangle(SQUARE_WRAP, 35, 18, 58);
        String top = rectangle("<wp:wrapTopAndBottom/>", 70, 22, 35);
        for (int mode : new int[]{14, 15}) {
            String settings = """
                    <w:settings xmlns:w="%s"><w:compat>
                    <w:compatSetting w:name="compatibilityMode" w:val="%d" w:uri="http://schemas.microsoft.com/office/word"/>
                    </w:compat></w:settings>
                    """.formatted(W, mode);
            for (String draw : List.of("", side, top, side + top)) {
                String anchors = pageAnchor(draw, 14);
                String body = para("A").replace("</w:p>", anchors + "</w:p>")
                        + table.formatted(draw.isEmpty() ? "center" : "left") + end + para("Z");
                var sample = docs.input(body, "<w:type w:val=\"continuous\"/>", rel("a", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8)), paper, STYLES);
                try (var file = docs.pdf(DocxDocument.open(sample))) {
                    var x = positions(file);
                    var y = positions(file, true);
                    boolean above = draw.contains(top), beside = draw.contains(side);
                    float offset = draw.isEmpty() ? 32 : beside && mode == 15 ? 37 : 0;
                    float first = above ? beside && mode == 14 ? 76 : 57 : 24;
                    require(file.getNumberOfPages() == 1 && x.keySet().containsAll(List.of("A", "B", "C", "D", "E", "F", "G", "Y", "Z"))
                                    && Math.abs(x.get("B") - 12 - offset) < .1
                                    && Math.abs(x.get("C") - (beside && !above ? 49 : 12 + offset)) < .1
                                    && Math.abs(x.get(above ? "D" : "E") - 168 - offset) < .1
                                    && Math.abs(y.get("B") - y.get("A") - first + 12) < .1 && y.get("Z") > y.get("Y"),
                            "不等宽栏表格避让、列线或分栏错误 " + mode + " " + above + " " + beside + x + y);
                }
            }
        }

        // 首栏 136 磅、末栏 120 磅。居中表沿用侧绕后的列线，右边缘 290.5 仍在纸内。
        // 靠右表沿原列线会越出纸面。换用末栏宽度后仍是续表，F 要落在页眉图下沿 41 磅处。
        String header = """
                <w:hdr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <w:p><w:pPr><w:spacing w:line="20" w:lineRule="exact"/></w:pPr>%s</w:p></w:hdr>
                """;
        String section = end.replace("<w:sectPr>", "<w:sectPr><w:headerReference w:type=\"default\" r:id=\"h\"/>");
        String links = rel("a", "settings", "settings.xml") + rel("h", "header", "header.xml");
        for (boolean center : List.of(true, false)) {
            String anchor = center ? pageAnchor(side, 14) : pageAnchor(rectangle(SQUARE_WRAP, 35, 14, 27), 173);
            String body = para("A") + table.formatted(center ? "center" : "right") + section + para("Z");
            var parts = Map.of("word/settings.xml", MODERN, "word/header.xml", header.formatted(W, anchor).getBytes(UTF_8));
            var sample = docs.input(body, "<w:type w:val=\"continuous\"/>", links, parts, paper, STYLES);
            try (var file = docs.pdf(DocxDocument.open(sample))) {
                var x = positions(file);
                var y = positions(file, true);
                float next = center ? 218.5f : 216;
                require(file.getNumberOfPages() == 1 && text(file, 1).equals("ABCDEFGYZ")
                                && Math.abs(x.get("D") - (center ? 62.5f : 76)) < .1
                                && Math.abs(x.get("E") - (center ? next : 76)) < .1
                                && Math.abs(x.get("F") - next) < .1 && Math.abs(x.get("G") - next) < .1
                                && Math.abs(y.get("F") - y.get("A") - (center ? 20 : 29)) < .1
                                && Math.abs(y.get("G") - y.get("F") - 20) < .1,
                        "页眉图旁的续表丢失列线或误作首行 " + center + " " + x + " / " + y);
            }
        }
    }

    private static String pageAnchor(String drawing, int left) {
        return drawing.replace("distR=\"63500\"", "distR=\"0\"")
                .replace("relativeFrom=\"column\"><wp:posOffset>0", "relativeFrom=\"page\"><wp:posOffset>" + left * 12700)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"");
    }

    // 两个等宽栏。正文行高 14 磅，分节标志 4 磅，三行加 28 磅的表格恰好 70 磅。
    // 表格高度参与容量校验，不能把整个表行当作文字行高。
    private void mixedTablePitch() throws IOException {
        String paper = PAGE.replace("4800", "6400").replace("2400", "4600");
        String marker = """
                <w:p><w:pPr><w:spacing w:line="80" w:lineRule="exact"/>
                  <w:sectPr>%s<w:cols w:num="2" w:space="360"/></w:sectPr></w:pPr>
                  <w:r><w:rPr><w:sz w:val="8"/></w:rPr><w:t>G</w:t></w:r></w:p>
                """.formatted(paper);
        String table = """
                <w:tbl><w:tblPr><w:tblW w:w="1600" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1600"/></w:tblGrid><w:tr><w:trPr><w:trHeight w:val="%d" w:hRule="exact"/></w:trPr>
                    <w:tc><w:tcPr><w:tcW w:w="1600" w:type="dxa"/></w:tcPr>%s</w:tc></w:tr></w:tbl>
                """;
        var option = rel("opt", "settings", "settings.xml");
        String row = """
                <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr>
                  <w:r><w:rPr><w:sz w:val="16"/></w:rPr><w:t>%s</w:t></w:r></w:p>
                """;
        record Example(int table, int last, int mark, boolean left) {}
        for (var probe : List.of(new Example(559, 280, 80, true), new Example(560, 280, 80, true),
                new Example(561, 280, 80, false),
                // 末尾两行均放不下和仅最后一行放不下，第二次试放的步长分别为 14 与 12 磅。
                new Example(326, 160, 37, true), new Example(493, 160, 81, false),
                // 第三行底边比试排上限仅多出不到一缇。给整行高度叠加二分余量会多排这一行。
                new Example(574, 280, 63, false))) {
            StringBuilder body = new StringBuilder();
            for (String c : List.of("A", "B", "C", "D", "E", "F"))
                body.append(row.formatted(c.equals("F") ? probe.last() : 280, c));
            String end = marker.replace("w:line=\"80\"", "w:line=\"" + probe.mark() + "\"");
            String doc = table.formatted(probe.table(), para("T")) + body + end + para("Z");
            var input = docs.input(doc, "<w:type w:val=\"continuous\"/>" + paper, option, Map.of("word/settings.xml", MODERN), "", STYLES);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && x.size() == 9
                                && Math.abs(x.get("C") - (probe.left() ? 12 : 169)) < .1f
                                && Math.abs(x.get("D") - 169) < .1f && Math.abs(y.get("B") - y.get("A") - 14) < .1f,
                        "连续节中表格与文字的栏高边界错误 " + probe + x + y);
            }
        }
        // 有空文本节点与完全没有 run 都是独立分节标记，不能增加下一节的起点。
        float first = 0;
        for (String suffix : List.of("", "<w:r><w:t/></w:r>")) {
            String mark = marker.substring(0, marker.indexOf("<w:r>")) + suffix + "</w:p>";
            StringBuilder body = new StringBuilder();
            for (String c : List.of("A", "B", "C", "D", "E", "F")) body.append(row.formatted(280, c));
            String doc = table.formatted(400, para("T")) + body + mark + para("Z");
            var input = docs.input(doc, "<w:type w:val=\"continuous\"/>" + paper, option, Map.of("word/settings.xml", MODERN), "", STYLES);
            try (var file = docs.pdf(DocxDocument.open(input))) {
                var x = positions(file);
                var y = positions(file, true);
                if (suffix.isEmpty()) first = y.get("Z");
                require(file.getNumberOfPages() == 1 && x.size() == 8 && Math.abs(x.get("C") - 169) < .1f
                                && Math.abs(y.get("Z") - first) < .1f,
                        "分节符后的空文字节点不能单独占行 " + suffix + x + y);
            }
        }
    }

    private void columns() throws IOException {
        mixedTablePitch();
        balancedTableWindows();
        String boundary = "<w:p><w:pPr><w:sectPr>" + PAGE.replace("w:left=\"240\"", "w:left=\"600\"")
                + "</w:sectPr></w:pPr></w:p>";
        String continuous = "<w:type w:val=\"continuous\"/>";
        var joined = DocxDocument.open(docs.input(para("A") + boundary + para("B"), continuous, "", Map.of()));
        try (var file = docs.pdf(joined)) {
            var x = positions(file);
            require(file.getNumberOfPages() == 1 && Math.abs(x.get("A") - 30) < .1 && Math.abs(x.get("B") - 12) < .1,
                    "连续分节未保留左右边距变化");
        }
        var split = DocxDocument.open(docs.input(para("A") + "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>"
                + boundary + para("B"), continuous, "", Map.of()));
        try (var file = docs.pdf(split)) {
            require(file.getNumberOfPages() == 2 && text(file, 2).equals("B"), "连续分节吞掉节尾显式分页");
        }
        continuousNumbering(boundary, continuous);
        balancedColumnSpace(continuous);
        // 五格正文，末行字号较小。不能因为后栏末行可舍的下留白稍多，就把第三行提前挪到后栏。
        String gridded = "<w:sectPr>" + PAGE + "<w:cols w:num=\"2\" w:space=\"240\"/>"
                + "<w:docGrid w:type=\"lines\" w:linePitch=\"480\"/></w:sectPr>";
        for (String labels : List.of("ABCDE", "ABCD")) {
            var rows = new StringBuilder();
            for (int i = 0; i < labels.length(); i++) {
                String size = "<w:rPr><w:sz w:val=\"" + (i < 3 ? 24 : 16) + "\"/></w:rPr>";
                rows.append("<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/>")
                        .append(size).append(i + 1 == labels.length() ? gridded : "").append("</w:pPr><w:r>")
                        .append(size).append("<w:t>").append(labels.charAt(i)).append("</w:t></w:r></w:p>");
            }
            var gridDoc = docs.input(rows + para("Z"), continuous, rel("s1", "settings", "settings.xml"),
                    Map.of("word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(gridDoc))) {
                var x = positions(file);
                var y = positions(file, true);
                require(file.getNumberOfPages() == 1 && x.get("B").equals(x.get("A")) && x.get("D") > x.get("A")
                                && x.get("C").equals(x.get(labels.length() == 5 ? "A" : "D"))
                                && Math.abs(y.get("B") - y.get("A") - 24) < .1f,
                        "连续节按整格平衡，奇数行应先排满前栏 " + labels + x + y);
            }
        }
        String codeFirst = boundary.replace("<w:pgSz ", "<w:pgSz w:code=\"258\" ");
        String codeMiddle = boundary.replace("<w:sectPr>", "<w:sectPr>" + continuous);
        String codeLetter = PAGE.replace("<w:pgSz ", "<w:pgSz w:code=\"1\" ");
        for (boolean coded : List.of(false, true)) {
            String codeBody = para("A") + (coded ? codeFirst : boundary) + para("B")
                    + (coded ? codeMiddle : codeMiddle.replace("<w:pgSz ", "<w:pgSz w:code=\"258\" ")) + para("C");
            var codePaper = DocxDocument.open(docs.input(codeBody, continuous, "", Map.of(), codeLetter, STYLES));
            try (var file = docs.pdf(codePaper)) {
                require(file.getNumberOfPages() == (coded ? 2 : 1) && text(file, 1).equals(coded ? "AB" : "ABC")
                                && (!coded || text(file, 2).equals("C")),
                        "同尺寸连续分节应与本页首节的纸型代码比较，不由中间节覆盖");
            }
        }
        String singleBreak = """
                <w:p><w:pPr><w:spacing w:before="360"/></w:pPr><w:r><w:br w:type="page"/></w:r></w:p>
                """;
        String reference = """
                <w:p><w:fldSimple w:instr=" PAGEREF Heading \\h "><w:r><w:t>9</w:t></w:r></w:fldSimple></w:p>
                """;
        for (String mark : List.of(singleBreak, boundary)) {
            String page = mark.replace("</w:pPr>", "</w:pPr><w:bookmarkStart w:id=\"7\" w:name=\"Heading\"/>");
            String title = "<w:p><w:r><w:t>Title</w:t></w:r><w:bookmarkEnd w:id=\"7\"/></w:p>";
            var withMark = DocxDocument.open(docs.input(reference + para("A").repeat(mark.equals(singleBreak) ? 6 : 7)
                    + page + title, "", "", Map.of()));
            try (var file = docs.pdf(withMark)) {
                require(file.getNumberOfPages() == 2 && text(file, 2).equals("Title") && text(file, 1).startsWith("2"),
                        "独立边界段落多出一页或引用指向上一页");
                require(Lists.first(file.getPage(0).getAnnotations()) instanceof PDAnnotationLink link
                        && link.getDestination() instanceof PDPageDestination target && target.retrievePageNumber() == 1,
                        "标题书签跳转必须跟随下一页正文");
            }
        }
        String spanning = singleBreak.replace("</w:p>", "<w:bookmarkStart w:id=\"7\" w:name=\"Heading\"/></w:p>");
        String ending = para("C").replace("</w:p>", "<w:bookmarkEnd w:id=\"7\"/></w:p>");
        try (var file = docs.pdf(DocxDocument.open(docs.input(reference + para("A") + spanning + para("B") + ending, "", "", Map.of())))) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 2 && text(file, 1).startsWith("2")
                            && Math.abs(y.get("2") - y.get("B")) < .1,
                    "分页后开始的跨段书签不应在标题前多占一行 " + y);
        }
        // 标记前可以有正文。分页后的跨段书签和零长度书签随下一段起排，真实空格仍要占行。
        for (String tail : List.of("", "<w:bookmarkEnd w:id=\"7\"/>",
                "<w:r><w:t xml:space=\"preserve\"> </w:t></w:r>")) {
            String page = """
                    <w:p><w:r><w:t>A</w:t><w:br w:type="page"/></w:r>
                      <w:bookmarkStart w:id="7" w:name="Heading"/>%s</w:p>
                    """.formatted(tail);
            var doc = DocxDocument.open(docs.modern(reference + page + para("B")
                    + (tail.startsWith("<w:bookmarkEnd") ? para("C") : ending)));
            try (var file = docs.pdf(doc)) {
                var y = positions(file, true);
                float extra = tail.contains("xml:space") ? 12 : 0;
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("2A") && text(file, 2).equals("BC")
                                && Math.abs(y.get("B") - y.get("2") - extra) < .1f
                                && Lists.first(file.getPage(0).getAnnotations()) instanceof PDAnnotationLink link
                                && link.getDestination() instanceof PDPageDestination target && target.retrievePageNumber() == 1,
                        "段末分页后的书签位置、链接或真实空格错误 " + tail + y);
            }
        }
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("A").repeat(8) + singleBreak + para("B"), "", "", Map.of())))) {
            require(file.getNumberOfPages() == 3 && text(file, 3).equals("B"), "正文已经满页时分页符仍需一个行框");
        }
        // 目录页最后一行已经占满，分节符上只有批注引用时不应再加一页。
        String commented = boundary.replace("</w:p>", """
                <w:commentRangeStart w:id="1"/><w:commentRangeEnd w:id="1"/>
                <w:r><w:rPr><w:sz w:val="24"/></w:rPr><w:commentReference w:id="1"/></w:r></w:p>""");
        var full = DocxDocument.open(docs.input(para("A").repeat(8) + commented + para("B"), "", "", Map.of()));
        try (var file = docs.pdf(full)) {
            require(file.getNumberOfPages() == 2 && text(file, 2).equals("B"), "分节符的批注产生了空白页");
        }
        String formatting = boundary.replace("</w:p>", "<w:r><w:rPr><w:b/></w:rPr></w:r></w:p>");
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("A").repeat(8) + formatting + para("B"), "", "", Map.of())))) {
            require(file.getNumberOfPages() == 2 && text(file, 2).equals("B"), "分节符上的纯格式空游程不应占行");
        }
        String visible = commented.replace("</w:r>", "<w:t>C</w:t></w:r>");
        var mixed = DocxDocument.open(docs.input(para("A") + visible + para("B"), "", "", Map.of()));
        try (var file = docs.pdf(mixed)) {
            require(text(file, 1).contains("C"), "分节处的批注误吞同一行正文");
        }
        var two = boundary.replace("</w:sectPr>", "<w:cols w:num=\"2\" w:space=\"360\"/></w:sectPr>");
        for (int mode : new int[]{14, 15}) {
            String settings = "<w:settings xmlns:w=\"" + W + "\"><w:compat><w:compatSetting"
                    + " w:name=\"compatibilityMode\" w:val=\"" + mode + "\"/></w:compat></w:settings>";
            String breaks = para("A") + "<w:p><w:pPr><w:sectPr>" + PAGE + "</w:sectPr></w:pPr>"
                    + "<w:r><w:t>T</w:t><w:br/><w:br/></w:r><w:bookmarkStart w:id=\"2\" w:name=\"AtEnd\"/>"
                    + "<w:bookmarkEnd w:id=\"2\"/></w:p>" + para("Z");
            try (var file = docs.pdf(DocxDocument.open(docs.input(breaks, "<w:type w:val=\"continuous\"/>",
                    rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", settings.getBytes(UTF_8)))))) {
                var y = positions(file, true);
                require(Math.abs(y.get("Z") - y.get("T") - (mode == 14 ? 24 : 36)) < .1f,
                        "旧版仅共享最后一个换行的段尾，书签不另占行 " + mode + y);
            }
            // 正文区 96 磅。最后一行 24 磅的网格允许舍去下半留白，但旧版的下一段仍从完整行框后算起。
            for (int first : new int[]{72, 74}) {
                String lines = """
                        <w:p><w:pPr><w:spacing w:line="%d" w:lineRule="exact"/></w:pPr><w:r><w:t>S</w:t></w:r></w:p>
                        <w:p><w:pPr><w:snapToGrid/><w:spacing w:line="240" w:lineRule="auto"/></w:pPr><w:r><w:t>Z</w:t></w:r></w:p>
                        <w:p><w:pPr><w:widowControl w:val="0"/></w:pPr><w:r><w:br w:type="page"/><w:t>E</w:t></w:r></w:p>
                        """.formatted(20 * first);
                var grid = docs.input(lines, "<w:docGrid w:type=\"lines\" w:linePitch=\"480\"/>",
                        rel("cfg", "settings", "settings.xml"), Map.of("word/settings.xml", settings.getBytes(UTF_8)));
                try (var file = docs.pdf(DocxDocument.open(grid))) {
                    int pages = mode == 14 && first > 72 ? 3 : 2;
                    require(file.getNumberOfPages() == pages && text(file, 1).equals("SZ") && text(file, pages).equals("E"),
                            "网格末行后的段首分页错误，兼容模式 " + mode + " 首行 " + first);
                }
            }
            String gridTable = "<w:tbl><w:tblPr><w:tblW w:w=\"4200\" w:type=\"dxa\"/><w:tblLayout w:type=\"fixed\"/></w:tblPr>"
                    + "<w:tblGrid><w:gridCol w:w=\"4200\"/></w:tblGrid>";
            String kept = para("S").repeat(6) + gridTable + row("", para("A")
                    + para("B").replace("<w:p>", "<w:p><w:pPr><w:keepNext/></w:pPr>") + para("C") + para("D")) + "</w:tbl>";
            var config = Map.of("word/settings.xml", settings.getBytes(UTF_8));
            try (var file = docs.pdf(DocxDocument.open(docs.input(kept, "", rel("cfg", "settings", "settings.xml"), config)))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("SSSSSS" + (mode == 15 ? "A" : "AB"))
                        && text(file, 2).equals(mode == 15 ? "BCD" : "CD"), "单元格内与下段同页的兼容模式 " + mode);
            }
            String floating = gridTable.replace("<w:tblPr>", """
                    <w:tblPr><w:tblpPr w:vertAnchor="text" w:horzAnchor="margin" w:tblpY="1"
                    w:leftFromText="142" w:rightFromText="142"/>""") + row("", para("T")) + "</w:tbl>";
            var anchored = docs.input(para("S") + floating + "<w:p><w:pPr><w:sectPr>" + PAGE + "</w:sectPr></w:pPr></w:p>"
                    + para("B"), continuous, rel("cfg", "settings", "settings.xml"), config);
            try (var file = docs.pdf(DocxDocument.open(anchored))) {
                var y = positions(file, true);
                require(text(file, 1).equals("STB") && Math.abs(y.get("B") - y.get("T") - 12) < .2,
                        "通栏浮表已经放下时空分节标记不应再占一行 " + mode);
            }
            String mark = "<w:p><w:pPr><w:sectPr>" + PAGE + "</w:sectPr></w:pPr></w:p>";
            // tblpY=1 在原点绘制，但绕排区还含一个缇。恰好 8 行高的页面放不下最后的正文。
            var atLimit = docs.input(para("S").repeat(6) + floating + mark + para("B"),
                    continuous, rel("cfg", "settings", "settings.xml"), config);
            try (var file = docs.pdf(DocxDocument.open(atLimit))) {
                require(file.getNumberOfPages() == 2 && text(file, 1).equals("SSSSSST") && text(file, 2).equals("B"),
                        "浮表在连续分节处的末行边界 " + mode);
            }
            var beside = docs.input(para("S") + floating.replace("4200", "1600") + mark + para("B"),
                    continuous, rel("cfg", "settings", "settings.xml"), config);
            try (var file = docs.pdf(DocxDocument.open(beside))) {
                var x = positions(file);
                var y = positions(file, true);
                require(x.get("B") > 98 && Math.abs(y.get("B") - y.get("T") - (mode == 15 ? 12 : 0)) < .2,
                        "连续分节丢失浮表右侧绕排范围 " + mode + x + y);
            }
            // 只剩浮表时旧版也没有可借用的正文行。换节后版心左沿改变，表旁仍可排字。
            String narrow = floating.replace("4200", "1600");
            for (var tail : List.of(boundary, boundary.replace("</w:p>", "<w:r><w:t/></w:r></w:p>"),
                    boundary.replace("</w:p>", "<w:r><w:t>P</w:t></w:r></w:p>"))) {
                var alone = docs.input(narrow + tail + para("B"), continuous, rel("cfg", "settings", "settings.xml"), config);
                try (var file = docs.pdf(DocxDocument.open(alone))) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("B") - y.get("T") - 12) < .2
                                    && (tail.contains(">P<") == y.containsKey("P")),
                            "浮表独占一节时的分节符须在表旁占一行 " + mode + y);
                }
            }
            // 通栏表远在页下方。下一节的前两行仍能利用其上方空间。
            String lower = floating.replace("vertAnchor=\"text\"", "vertAnchor=\"page\"")
                    .replace("tblpY=\"1\"", "tblpY=\"1200\"");
            var under = docs.input(lower + mark + para("B") + para("C"), continuous, rel("cfg", "settings", "settings.xml"), config);
            try (var file = docs.pdf(DocxDocument.open(under))) {
                var y = positions(file, true);
                require(Math.abs(y.get("T") - y.get("B") - 36) < .2 && Math.abs(y.get("C") - y.get("B") - 12) < .2,
                        "连续分节后未利用通栏浮表上方空间 " + mode + y);
            }
            String tableMark = """
                    <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                      <w:tblGrid><w:gridCol w:w="2000"/></w:tblGrid>
                      <w:tr><w:tc><w:p><w:r><w:t>A</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
                    """ + boundary.replace("<w:pPr>", "<w:pPr><w:spacing w:after=\"120\"/>") + para("B");
            var tableThenColumns = docs.input(tableMark, continuous, rel("cfg", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings.getBytes(UTF_8)));
            try (var file = docs.pdf(DocxDocument.open(tableThenColumns))) {
                var y = positions(file, true);
                require(Math.abs(y.get("B") - y.get("A") - (mode == 15 ? 30 : 12)) < .1,
                        "表后连续分节符的空行与段后距应按兼容模式处理 " + mode);
            }
            String end = "<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>" + two + para("B");
            if (mode == 14) {
                String ruled = """
                        <w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="2640"/></w:tabs>
                          <w:ind w:left="240"/></w:pPr><w:r><w:t>R</w:t></w:r>
                          <w:r><w:rPr><w:u w:val="thick"/></w:rPr><w:tab/></w:r>
                          <w:r><w:t>S</w:t></w:r><w:r><w:rPr><w:u w:val="single"/></w:rPr><w:tab/></w:r></w:p>
                        <w:p><w:pPr><w:spacing w:before="200"/></w:pPr>
                          <w:r><w:br w:type="column"/><w:t>T</w:t></w:r></w:p>
                        """;
                String panels = """
                        <w:cols w:equalWidth="0" w:num="2">
                          <w:col w:w="2640" w:space="120"/><w:col w:w="1560"/>
                        </w:cols>
                        """;
                var directory = DocxDocument.open(docs.input(ruled, panels, rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8))));
                try (var file = docs.pdf(directory)) {
                    var y = positions(file, true);
                    require(Math.abs(y.get("T") - y.get("R") - 10) < .1,
                            "旧版段首分栏符应保留下一栏的段前距 " + y);
                }
                for (String kind : List.of("page", "column")) {
                    String compat = settings.replace("<w:compat>", "<w:compat><w:suppressSpBfAfterPgBrk/>");
                    var suppressed = docs.input(ruled.replace("w:type=\"column\"", "w:type=\"" + kind + "\""),
                            panels, rel("cfg", "settings", "settings.xml"),
                            Map.of("word/settings.xml", compat.getBytes(UTF_8)));
                    try (var file = docs.pdf(DocxDocument.open(suppressed))) {
                        var y = positions(file, true);
                        require(file.getNumberOfPages() == (kind.equals("page") ? 2 : 1)
                                        && Math.abs(y.get("T") - y.get("R")) < .1f,
                                "显式忽略段首分页或换栏后的段前距 " + kind + y);
                    }
                }
                String many = para("J") + para("K") + para("L") + para("M")
                        + end.replace("w:num=\"2\"", "w:num=\"3\"");
                var doc = DocxDocument.open(docs.input(many, continuous, rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8))));
                try (var file = docs.pdf(doc)) {
                    var x = positions(file);
                    require(file.getNumberOfPages() == 1 && x.get("M") > x.get("J") + 45
                            && x.get("M") < x.get("J") + 100 && x.get("B") < x.get("J"),
                            "旧兼容模式应使用前两栏均分内容并在本页续排 " + x);
                }
            }
            for (int column = 1; column <= 2; column++) {
                String a = column == 1 ? para("A") : "<w:p><w:r><w:br w:type=\"column\"/><w:t>A</w:t></w:r></w:p>";
                var doc = DocxDocument.open(docs.input(a + end, continuous, rel("cfg", "settings", "settings.xml"),
                        Map.of("word/settings.xml", settings.getBytes(UTF_8))));
                try (var file = docs.pdf(doc)) {
                    boolean samePage = mode == 14 && column == 1;
                    require(samePage ? file.getNumberOfPages() == 1 && text(file, 1).equals("AB")
                                    : file.getNumberOfPages() == 2 && text(file, 1).equals("A") && text(file, 2).equals("B"),
                            "多栏节尾不应重复正文或强制跳过空栏，兼容模式 " + mode + " 栏 " + column);
                }
            }
        }
        String lead = "<w:p><w:pPr><w:spacing w:line=\"600\" w:lineRule=\"exact\"/><w:ind w:left=\"200\"/>"
                + "</w:pPr><w:r><w:t>X</w:t><w:br/><w:t>Y</w:t><w:br w:type=\"page\"/></w:r></w:p>";
        var mark = DocxDocument.open(docs.input(lead + boundary + para("Z"), continuous, "", Map.of()));
        try (var file = docs.pdf(mark)) {
            var y = positions(file, true);
            require(file.getNumberOfPages() == 2 && Math.abs(y.get("X") - 36) < .1
                            && Math.abs(y.get("Y") - 51.6) < .1 && Math.abs(positions(file).get("Y") - 40) < .1,
                    "节尾分页时应只改变末行行距，保留首行高度和段落缩进");
        }
        String tall = "<w:p><w:pPr><w:spacing w:line=\"1760\" w:lineRule=\"exact\"/></w:pPr>"
                + "<w:r><w:t>X</w:t></w:r></w:p>";
        var move = DocxDocument.open(docs.input(tall + boundary + para("Y"), continuous
                + "<w:cols w:num=\"2\" w:space=\"360\"/>", "", Map.of()));
        try (var file = docs.pdf(move)) {
            require(file.getNumberOfPages() == 2 && text(file, 2).equals("Y")
                    && Math.abs(positions(file).get("Y") - 12) < .1, "首栏高度不足时连续分节应移到下页首栏");
        }
        String anchor = rectangle("<wp:wrapNone/>", 20, 8, 17)
                .replace("<wp:posOffset>0</wp:posOffset>", "<wp:align>center</wp:align>");
        String markWithShape = "<w:p><w:r><w:t>A</w:t><w:br w:type=\"page\"/></w:r>" + anchor;
        for (boolean more : new boolean[]{false, true}) {
            String body = markWithShape + (more ? "<w:r><w:t>B</w:t></w:r>" : "") + "</w:p>" + para("C");
            try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", "", Map.of())))) {
                var renderer = new PDFRenderer(file);
                int page = more ? 1 : 0;
                require(file.getNumberOfPages() == 2 && text(file, 2).equals(more ? "BC" : "C")
                        && (renderer.renderImage(page).getRGB(120, 32) & 0xffffff) == 0x126599
                        && (renderer.renderImage(1 - page).getRGB(120, 32) & 0xffffff) == 0xffffff,
                        "只有分页后无同段文字时，段末的浮图才留在上一页");
            }
        }
        String second = para("A") + "<w:p><w:r><w:br w:type=\"column\"/></w:r></w:p><w:p>"
                + anchor + "<w:r><w:t>B</w:t></w:r></w:p>";
        var columns = DocxDocument.open(docs.input(second, "<w:cols w:num=\"2\" w:space=\"360\"/>", "", Map.of()));
        try (var file = docs.pdf(columns)) {
            var image = new PDFRenderer(file).renderImage(0);
            require((image.getRGB(178, 44) & 0xffffff) == 0x126599 && (image.getRGB(120, 44) & 0xffffff) == 0xffffff,
                    "第二栏的浮图应相对本栏居中");
        }
        String same = "<w:p><w:r><w:t>A</w:t><w:br w:type=\"column\"/></w:r>" + anchor
                + "<w:r><w:t>B</w:t></w:r></w:p>";
        var paired = DocxDocument.open(docs.input(same, "<w:cols w:num=\"2\" w:space=\"360\"/>", "", Map.of()));
        try (var file = docs.pdf(paired)) {
            var image = new PDFRenderer(file).renderImage(0);
            require((image.getRGB(178, 32) & 0xffffff) == 0x126599 && (image.getRGB(62, 32) & 0xffffff) == 0xffffff,
                    "段中分栏后浮图应跟随锚点去新栏");
        }
        String unequal = """
                <w:cols w:equalWidth="0" w:num="2" w:sep="1">
                  <w:col w:w="1080" w:space="360"/><w:col w:w="2880"/>
                </w:cols>
                """;
        var manual = DocxDocument.open(docs.input(same, unequal, "", Map.of()));
        try (var file = docs.pdf(manual)) {
            var x = positions(file);
            var image = new PDFRenderer(file).renderImage(0);
            require(Math.abs(x.get("A") - 12) < .1 && Math.abs(x.get("B") - 84) < .1
                    && (image.getRGB(156, 32) & 0xffffff) == 0x126599, "换栏后文字和图形未按新栏宽定位");
        }
        String flow = """
                <w:p><w:pPr><w:widowControl w:val="0"/><w:spacing w:line="240" w:lineRule="exact"/>
                  <w:ind w:firstLine="120"/></w:pPr><w:r><w:t>A</w:t>%s
                  <w:t>B</w:t><w:br/><w:t>C</w:t><w:br/><w:t>D</w:t></w:r></w:p>
                """.formatted("<w:br/>".repeat(7));
        try (var file = docs.pdf(DocxDocument.open(docs.input(flow, unequal, "", Map.of())))) {
            var x = positions(file);
            require(file.getNumberOfPages() == 1 && Math.abs(x.get("A") - 18) < .1
                            && Math.abs(x.get("B") - 12) < .1 && Math.abs(x.get("C") - 84) < .1
                            && Math.abs(x.get("D") - 84) < .1, "自动换栏丢失正文、重复首行缩进或移错栏");
        }
        // 页脚只占下方一小块，不能使换到宽栏的段落继续按窄栏折行。
        String stripe = rectangle(SQUARE_WRAP, 50, 1, 99)
                .replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"")
                .replaceFirst("<wp:posOffset>0", "<wp:posOffset>1524000");
        String footer = """
                <w:ftr xmlns:w="%s" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                       xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><w:p>%s</w:p></w:ftr>
                """.formatted(W, stripe);
        String tail = "<w:p><w:r><w:t>A</w:t><w:br w:type=\"column\"/><w:t>B test text in wider column C</w:t></w:r></w:p>";
        var wide = docs.input(tail, "<w:footerReference w:type=\"default\" r:id=\"f\"/>" + unequal,
                rel("f", "footer", "footer.xml") + rel("cfg", "settings", "settings.xml"),
                Map.of("word/footer.xml", footer.getBytes(UTF_8), "word/settings.xml", MODERN));
        try (var file = docs.pdf(DocxDocument.open(wide))) {
            var y = positions(file, true);
            require(Math.abs(positions(file).get("B") - 84) < .1 && y.get("B").equals(y.get("C")),
                    "页脚环绕使不等宽栏丢失实际宽度");
        }
        var doc = DocxDocument.open(docs.input(para("Column").repeat(12),
                "<w:cols w:num=\"2\" w:space=\"360\" w:sep=\"1\"/>", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            require(file.getNumberOfPages() == 1 && text(file, 1).split("Column", -1).length == 13,
                    "双栏未排在一页或发生漏字");
        }
    }
}

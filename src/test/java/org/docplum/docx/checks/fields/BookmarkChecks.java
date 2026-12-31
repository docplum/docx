package org.docplum.docx.checks.fields;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;

/** 书签引用、页码范围、目录与跨节书签。 */
public record BookmarkChecks(DocxFixtures docs) {
    public void run() throws IOException {
        simpleFieldScopes();
        bookmarks();
        shapedTargets();
    }

    private void shapedTargets() throws IOException {
        String refs = """
                <w:p><w:hyperlink w:anchor="Inner"><w:r><w:t>X</w:t></w:r></w:hyperlink>
                  <w:hyperlink w:anchor="Alias"><w:r><w:t>Y</w:t></w:r></w:hyperlink>
                  <w:fldSimple w:instr=" PAGEREF Alias "><w:r><w:t>1</w:t></w:r></w:fldSimple></w:p>
                """;
        String marks = """
                <w:bookmarkStart w:id="3" w:name="Inner"/><w:bookmarkStart w:id="4" w:name="Alias"/>
                <w:bookmarkEnd w:id="4"/><w:bookmarkEnd w:id="3"/>
                """;
        String run = "<w:r><w:rPr>%s</w:rPr><w:t>%s</w:t></w:r>";
        record Word(String left, String right, String props, boolean rtl) {}
        for (var word : List.of(new Word("a", "\u0301Q", "", false),
                new Word("سل", "ام", "<w:rFonts w:cs=\"Tahoma\"/><w:rtl/><w:szCs w:val=\"24\"/>", true),
                new Word("of", "fice", "<w14:ligatures w14:val=\"standard\"/>", false))) {
            String first = """
                    <w:p xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml">
                      <w:pPr><w:pageBreakBefore/>%s</w:pPr>
                    """.formatted(word.rtl() ? "<w:bidi/>" : "") + run.formatted(word.props(), word.left());
            String last = run.formatted(word.props(), word.right()) + "</w:p>";
            try (var bare = docs.pdf(DocxDocument.open(docs.modern(para("XY2") + first + last)));
                 var named = docs.pdf(DocxDocument.open(docs.modern(refs + first + marks + last)))) {
                var x = positions(bare, false, 2);
                var marked = positions(named, false, 2);
                require(!x.isEmpty() && x.equals(marked) && text(named, 2).equals(word.left() + word.right()),
                        "书签不应拆开字素或连字 " + word + x + marked);
                var links = named.getPage(0).getAnnotations();
                require(links.size() == 2 && text(named, 1).equals("XY2"), "连续书签的跳转或页码丢失 " + word);
                for (var annotation : links) {
                    require(annotation instanceof PDAnnotationLink link && link.getDestination() instanceof PDPageDestination page
                                    && page.retrievePageNumber() == 1,
                            "簇内书签应与字簇在同一页 " + word);
                }
            }
        }
    }

    private void referenceText() throws IOException {
        String fields = """
                <w:p><w:r><w:fldChar w:fldCharType="begin"/><w:instrText> REF </w:instrText>
                  <w:instrText> &quot;NAME&quot; \\h \\* MERGEFORMAT </w:instrText>
                  <w:fldChar w:fldCharType="separate"/><w:t>Stale</w:t><w:fldChar w:fldCharType="end"/></w:r>
                  <w:fldSimple w:instr=" REF name " w:fldLock="1"><w:r><w:t>L</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" REF name \\n "><w:r><w:t>7</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" REF lost \\h "><w:r><w:t>M</w:t></w:r></w:fldSimple></w:p>
                <w:bookmarkStart w:id="1" w:name="Name"/>
                <w:sdt><w:sdtPr><w:text/></w:sdtPr><w:sdtContent>
                  <w:p><w:pPr><w:pageBreakBefore/></w:pPr><w:r><w:t>Chris</w:t></w:r></w:p>
                </w:sdtContent></w:sdt><w:bookmarkEnd w:id="1"/>
                """;
        var name = DocxDocument.open(docs.input(fields, "", "", Map.of()));
        try (var file = docs.pdf(name)) {
            var links = file.getPage(0).getAnnotations();
            require(text(file, 1).equals("ChrisL7M") && text(file, 2).equals("Chris")
                    && links.size() == 1 && Lists.first(links) instanceof PDAnnotationLink link
                    && link.getDestination() instanceof PDPageDestination target && target.retrievePageNumber() == 1,
                    "REF 单段文字应更新，锁定、编号开关或无目标时仍用原值");
        }
        String variants = """
                <w:p><w:fldSimple w:instr=" REF One "/>
                  <w:fldSimple w:instr=" REF Many \\h "><w:r><w:t>B</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" REF Hidden "><w:r><w:t>C</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" REF Mixed "><w:r><w:t>D</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" REF Hard "><w:r><w:t>E</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:bookmarkStart w:id="1" w:name="One"/><w:r><w:t>A</w:t></w:r><w:bookmarkEnd w:id="1"/>
                  <w:bookmarkStart w:id="2" w:name="Many"/><w:r><w:t>X</w:t></w:r></w:p>
                <w:p><w:r><w:t>Y</w:t></w:r><w:bookmarkEnd w:id="2"/>
                  <w:bookmarkStart w:id="3" w:name="Hidden"/><w:r><w:rPr><w:vanish/></w:rPr><w:t>Secret</w:t></w:r>
                  <w:bookmarkEnd w:id="3"/><w:bookmarkStart w:id="4" w:name="Mixed"/>
                  <w:r><w:rPr><w:b/></w:rPr><w:t>Q</w:t></w:r><w:r><w:t>R</w:t></w:r><w:bookmarkEnd w:id="4"/></w:p>
                <w:p><w:bookmarkStart w:id="5" w:name="Hard"/><w:r><w:br w:type="page"/></w:r></w:p>
                <w:p><w:r><w:t>Z</w:t></w:r><w:bookmarkEnd w:id="5"/></w:p>
                """;
        var mixed = DocxDocument.open(docs.input(variants, "", "", Map.of()));
        try (var file = docs.pdf(mixed)) {
            require(text(file, 1).startsWith("ABCDE") && file.getNumberOfPages() == 2 && text(file, 2).equals("Z"),
                    "REF 不得引入隐藏文字、复合格式、段落或分页");
        }
        String start = "<w:bookmarkStart w:id=\"2\" w:name=\"Full\"/>";
        String end = "<w:bookmarkEnd w:id=\"2\"/>";
        String target = "<w:r><w:t>T</w:t></w:r>";
        String line = """
                <w:p><w:pPr><w:spacing w:before="40" w:after="80" w:line="240" w:lineRule="exact"/>
                <w:tabs><w:tab w:val="right" w:pos="4320"/></w:tabs></w:pPr>
                <w:r><w:t>%s</w:t></w:r><w:fldSimple w:instr=" REF Full "%s><w:r><w:t>C</w:t></w:r></w:fldSimple>
                <w:r><w:tab/><w:t>%s</w:t></w:r></w:p>
                """;
        for (String kind : List.of("paragraph", "control", "inline", "locked", "multiple")) {
            String inside = switch (kind) {
                case "control" -> "<w:sdt><w:sdtPr><w:text/></w:sdtPr><w:sdtContent>" + para("T")
                        + "</w:sdtContent></w:sdt>";
                case "multiple" -> para("T") + para("U");
                default -> para("T");
            };
            String source = kind.equals("inline") ? "<w:p>" + start + target + end + "</w:p>" : start + inside + end;
            String lock = kind.equals("locked") ? " w:fldLock=\"1\"" : "";
            String foot = "<w:ftr xmlns:w=\"" + W + "\">" + line.formatted("F", lock, "Z") + "</w:ftr>";
            var doc = docs.input(source + line.formatted("X", lock, "Y"), "<w:footerReference w:type=\"default\" r:id=\"f\"/>",
                    rel("f", "footer", "footer.xml") + rel("conf", "settings", "settings.xml"),
                    Map.of("word/footer.xml", foot.getBytes(UTF_8), "word/settings.xml", MODERN));
            try (var file = docs.pdf(DocxDocument.open(doc))) {
                var y = positions(file, true);
                float distance = kind.equals("paragraph") || kind.equals("control") ? 16 : 0;
                require(file.getNumberOfPages() == 1 && Math.abs(y.get("Z") - y.get("F") - distance) < .1f
                                && Math.abs(y.get("Y") - y.get("X") - distance) < .1f
                                && y.containsKey("C") == (kind.equals("locked") || kind.equals("multiple")),
                        "单段 REF 的段落标记或缓存错误 " + kind + y);
            }
        }
        String lead = """
                <w:p><w:pPr><w:rPr><w:vanish/></w:rPr></w:pPr><w:r><w:t>H</w:t></w:r></w:p>
                """;
        // 仅含分节信息的段落不增加正文块，前面的隐藏段落标记没有下一块可接。
        String boundary = "<w:p><w:pPr><w:sectPr><w:type w:val=\"continuous\"/>" + PAGE
                + "</w:sectPr></w:pPr><w:r><w:rPr/></w:r></w:p>";
        for (String prefix : List.of(lead, lead + lead.replace(">H<", ">K<"))) {
            var section = DocxDocument.open(docs.input(prefix + boundary + para("Q"), "<w:type w:val=\"nextPage\"/>",
                    rel("conf", "settings", "settings.xml"), Map.of("word/settings.xml", MODERN)));
            try (var file = docs.pdf(section)) {
                var y = positions(file, true);
                require(file.getNumberOfPages() == 2 && text(file, 2).equals("Q")
                                && text(file, 1).equals(prefix.equals(lead) ? "H" : "HK")
                                && (prefix.equals(lead) || Math.abs(y.get("H") - y.get("K")) < .1f),
                        "空分节段落不能吞掉前段内容或拆开已经相连的段落");
            }
        }
        try (var file = docs.pdf(DocxDocument.open(docs.modern(start + para("T") + end + lead + line.formatted("X", "", "Y"))))) {
            var y = positions(file, true);
            require(Math.abs(y.get("H") - y.get("X")) < .1f && y.get("Y") > y.get("X") + 5,
                    "前一隐藏段落标记不得吞掉 REF 生成的段落标记 " + y);
        }
    }

    private void referenceBoundaries() throws IOException {
        String body = """
                <w:p><w:fldSimple w:instr=" REF Name "><w:r><w:rPr><w:caps/></w:rPr><w:t>old</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" REF Ambiguous "><w:r><w:t>B</w:t></w:r></w:fldSimple>
                  <w:r><w:fldChar w:fldCharType="begin"/><w:instrText> REF Name </w:instrText>
                    <w:fldChar w:fldCharType="separate"/></w:r>
                  <w:fldSimple w:instr=" REF Name " w:fldLock="1"><w:r><w:t>C</w:t></w:r></w:fldSimple>
                  <w:r><w:fldChar w:fldCharType="end"/></w:r></w:p>
                <w:p><w:bookmarkStart w:id="1" w:name="Name"/><w:r><w:t>Ada</w:t></w:r><w:bookmarkEnd w:id="1"/></w:p>
                <w:p><w:bookmarkStart w:id="2" w:name="Ambiguous"/><w:r><w:t>X</w:t></w:r><w:bookmarkEnd w:id="2"/>
                  <w:bookmarkEnd w:id="2"/></w:p>
                """;
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("ADABCAdaX"),
                    "REF 应保留显式大写，不刷新边界重复或嵌套域的结果 " + text(file, 1));
        }
    }

    private void pageLabelCaps() throws IOException {
        String body = """
                <w:p><w:bookmarkStart w:id="1" w:name="Here"/><w:r><w:t>Q</w:t></w:r><w:bookmarkEnd w:id="1"/></w:p>
                <w:p><w:fldSimple w:instr=" PAGEREF Here "><w:r><w:rPr><w:caps/></w:rPr><w:t>old</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" PAGEREF Here "><w:r><w:rPr><w:caps w:val="0"/></w:rPr><w:t>old</w:t></w:r></w:fldSimple>
                </w:p>
                """;
        var doc = DocxDocument.open(docs.input(body, "<w:pgNumType w:fmt=\"lowerRoman\" w:start=\"4\"/>", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("QIViv"),
                    "引用行的 caps 只改变该处罗马页码的外观 " + text(file, 1));
        }
    }

    private void tocPrefix() throws IOException {
        String refs = """
                <w:p><w:fldSimple w:instr=" PAGEREF _Toc21 \\h "><w:r><w:t>8</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" PAGEREF Here "><w:r><w:t>9</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" PAGEREF _Toc22 "><w:r><w:t>7</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:bookmarkStart w:id="7" w:name="_Toc21"/><w:bookmarkStart w:id="8" w:name="Here"/>
                  <w:bookmarkStart w:id="9" w:name="_Toc22"/><w:bookmarkEnd w:id="9"/></w:p><w:p/>
                <w:p><w:pPr><w:pageBreakBefore/></w:pPr>
                  <w:r><w:lastRenderedPageBreak/><w:t>Title</w:t></w:r><w:bookmarkEnd w:id="7"/><w:bookmarkEnd w:id="8"/></w:p>
                """;
        var prefix = DocxDocument.open(docs.input(refs, "", "", Map.of()));
        try (var file = docs.pdf(prefix)) {
            require(text(file, 1).equals("211") && text(file, 2).equals("Title")
                            && Lists.first(file.getPage(0).getAnnotations()) instanceof PDAnnotationLink link
                            && link.getDestination() instanceof PDPageDestination target && target.retrievePageNumber() == 1,
                    "目录书签应跳过连续空段跟随标题，普通及空书签保持原位");
        }
    }

    private void sectionBookmarks() throws IOException {
        String end = """
                <w:p><w:pPr><w:spacing w:lineRule="exact" w:line="440"/><w:sectPr>%s</w:sectPr></w:pPr>
                  <w:bookmarkStart w:id="0" w:name="_GoBack"/><w:bookmarkEnd w:id="0"/>
                  <w:bookmarkStart w:id="1" w:name="Last"/><w:bookmarkEnd w:id="1"/></w:p>
                """.formatted(PAGE);
        String ref = """
                <w:p><w:fldSimple w:instr=" PAGEREF Last \\h "><w:r><w:t>9</w:t></w:r></w:fldSimple></w:p>
                """;
        var doc = DocxDocument.open(docs.modern(para("A").repeat(8) + end + ref));
        try (var file = docs.pdf(doc)) {
            require(file.getNumberOfPages() == 2 && text(file, 2).equals("1")
                            && Lists.first(file.getPage(1).getAnnotations()) instanceof PDAnnotationLink link
                            && link.getDestination() instanceof PDPageDestination target && target.retrievePageNumber() == 0,
                    "满页的分节书签不能另占一行，PAGEREF 和链接应指向前节末页");
        }
        try (var file = docs.pdf(DocxDocument.open(docs.input(para("A") + end + para("B"),
                "<w:type w:val=\"continuous\"/>", "", Map.of())))) {
            var y = positions(file, true);
            require(Math.abs(y.get("B") - y.get("A") - 12) < .1f, "空分节段中的书签不能加高连续正文 " + y);
        }
    }

    private void bookmarks() throws IOException {
        sectionBookmarks();
        referenceText();
        referenceBoundaries();
        pageLabelCaps();
        tocPrefix();
        String split = """
                <w:p><w:r><w:fldChar w:fldCharType="begin"/><w:instrText> IF "</w:instrText>
                  <w:fldChar w:fldCharType="begin"/><w:instrText> NUMPAGES </w:instrText>
                  <w:fldChar w:fldCharType="separate"/><w:instrText>6</w:instrText><w:fldChar w:fldCharType="end"/>
                  <w:instrText>" &gt; 1 "</w:instrText><w:fldChar w:fldCharType="begin"/>
                  <w:instrText> MERGEFIELD page </w:instrText><w:fldChar w:fldCharType="separate"/>
                  <w:t>HIDDEN</w:t></w:r><w:fldSimple w:instr=" PAGE "><w:r><w:t>INNER</w:t></w:r></w:fldSimple>
                  <w:r><w:fldChar w:fldCharType="end"/><w:instrText>"</w:instrText>
                  <w:fldChar w:fldCharType="separate"/><w:t>1/6</w:t><w:fldChar w:fldCharType="end"/></w:r></w:p>
                <w:p><w:r><w:fldChar w:fldCharType="begin"/><w:instrText> TOC </w:instrText>
                  <w:fldChar w:fldCharType="separate"/><w:fldChar w:fldCharType="begin"/>
                  <w:instrText> PAGEREF missing </w:instrText><w:fldChar w:fldCharType="separate"/>
                  <w:t>INDEX</w:t><w:fldChar w:fldCharType="end"/><w:fldChar w:fldCharType="end"/></w:r></w:p>
                <w:p><w:r><w:t>A</w:t><w:fldChar w:fldCharType="begin"/>
                  <w:instrText> IF "X" = "Y" "n" "b</w:instrText></w:r></w:p>
                <w:p><w:r><w:instrText>" </w:instrText><w:fldChar w:fldCharType="separate"/>
                  <w:t>B</w:t><w:fldChar w:fldCharType="end"/><w:t>C</w:t></w:r></w:p>
                <w:p><w:fldSimple w:instr=" SET example 42 "><w:r><w:t>stale</w:t></w:r></w:fldSimple></w:p>
                <w:p><w:r><w:fldChar w:fldCharType="begin"/><w:instrText> IF </w:instrText></w:r></w:p>
                <w:p><w:r><w:instrText>unclosed</w:instrText><w:t>KEEP</w:t></w:r></w:p>
                """;
        var instructions = DocxDocument.open(docs.input(split, "", "", Map.of()));
        try (var file = docs.pdf(instructions)) {
            var y = positions(file, true);
            require(text(file, 1).equals("1/6INDEXABCKEEP") && Math.abs(y.get("A") - y.get("C")) < .05,
                    "嵌套域只在结果区显示，跨段域代码不占行，未闭合域应保留下段正文，SET 不显示缓存 " + text(file, 1));
        }
        String body = """
                <w:p><w:pPr><w:pStyle w:val="TableofFigures"/></w:pPr>
                  <w:hyperlink w:anchor="PART"><w:r><w:rPr><w:rStyle w:val="25"/></w:rPr><w:t>Jump</w:t></w:r></w:hyperlink>
                  <w:fldSimple w:instr=" PAGEREF part \\h "><w:r><w:t>51</w:t></w:r></w:fldSimple>
                  <w:r><w:fldChar w:fldCharType="begin"/></w:r>
                  <w:r><w:instrText> HYPER</w:instrText></w:r><w:r><w:instrText>LINK \\l "pART" \\o "note" </w:instrText></w:r>
                  <w:r><w:fldChar w:fldCharType="separate"/><w:t>More</w:t><w:fldChar w:fldCharType="end"/></w:r>
                  <w:fldSimple w:instr=" PAGEREF Part " w:fldLock="true"><w:r><w:t>88</w:t></w:r></w:fldSimple>
                </w:p>
                <w:bookmarkStart w:id="7" w:name="Part"/>
                <w:p><w:pPr><w:pageBreakBefore/></w:pPr><w:r><w:t>Target</w:t></w:r></w:p>
                <w:bookmarkEnd w:id="7"/>
                """;
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        require(doc.warnings().isEmpty(), "图目录样式、段间书签或超链接域错误 " + doc.warnings());
        try (var file = docs.pdf(doc)) {
            require(file.getNumberOfPages() == 2 && text(file, 1).equals("Jump2More88") && text(file, 2).equals("Target"),
                    "预读前向书签或保留锁定域错误");
            var links = file.getPage(0).getAnnotations();
            require(links.size() == 3, "页码引用、超链接域或普通书签链接丢失");
            for (var annotation : links) {
                require(annotation instanceof PDAnnotationLink link && link.getDestination() instanceof PDPageDestination target
                        && target.retrievePageNumber() == 1, "段间书签应落在下一段的首行");
            }
        }
        String references = """
                <w:p><w:r><w:fldChar w:fldCharType="begin"/><w:instrText> PAGEREF PART </w:instrText>
                  <w:fldChar w:fldCharType="separate"/><w:t>31</w:t><w:fldChar w:fldCharType="end"/></w:r>
                  <w:fldSimple w:instr=" PAGEREF Part \\* Arabic "><w:r><w:t>32</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" PAGEREF Missing "><w:r><w:t>33</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" PAGEREF Part \\p "><w:r><w:t>below</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" PAGEREF Part \\# &quot;000&quot; "><w:r><w:t>005</w:t></w:r></w:fldSimple>
                  <w:fldSimple w:instr=" PAGEREF Part \\* Ordinal "><w:r><w:t>5th</w:t></w:r></w:fldSimple></w:p>
                """;
        var numbered = DocxDocument.open(docs.input(references + body.substring(body.indexOf("<w:bookmarkStart")),
                "<w:pgNumType w:start=\"4\" w:fmt=\"lowerRoman\"/>", "", Map.of()))
                .withLayoutFonts(docs.fonts()).withFontFallback("Unknown", "Arial").withInteractiveForms();
        try (var file = docs.pdf(numbered)) {
            require(text(file, 1).equals("v533below0055th"), "书签页码应采用分节起始页号和域格式，缺失书签或相对位置保留缓存");
        }
        String adjacent = """
                <w:p><w:pPr><w:ind w:right="3780"/></w:pPr>
                  <w:r><w:t xml:space="preserve">A B </w:t></w:r>
                  <w:bookmarkStart w:id="8" w:name="Word"/><w:bookmarkStart w:id="9" w:name="Alias"/>
                  <w:r><w:t>X1234</w:t></w:r><w:bookmarkEnd w:id="9"/><w:bookmarkEnd w:id="8"/>
                </w:p>
                <w:p><w:hyperlink w:anchor="Word"><w:r><w:t>Go</w:t></w:r></w:hyperlink></w:p>
                """;
        try (var file = docs.pdf(DocxDocument.open(docs.input(adjacent, "", "", Map.of())))) {
            var y = positions(file, true);
            require(y.get("A").equals(y.get("B")) && y.get("X") > y.get("B") && y.get("X").equals(y.get("4")),
                    "空格后的连续书签应保留单词前的换行机会");
            var link = (PDAnnotationLink) Lists.first(file.getPage(0).getAnnotations());
            var target = (org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination)
                    link.getDestination();
            require(target.getLeft() == 12 && target.getTop() == 96, "行首书签应跟随后面的单词移动到下一行");
        }
        var broken = DocxDocument.open(docs.input(body.replace("w:name=\"Part\"", "w:name=\"Other\""), "", "", Map.of()));
        require(broken.warnings().stream().anyMatch(s -> s.contains("书签")), "失效书签应报告");
        try (var file = docs.pdf(broken)) {
            require(text(file, 1).equals("Jump51More88") && file.getPage(0).getAnnotations().isEmpty(),
                    "失效书签应保留已有文字，不生成空的 PDF 跳转");
        }
    }

    private void simpleFieldScopes() throws IOException {
        String body = """
                <w:p><w:fldSimple w:instr=" REF Key ">
                  <w:del><w:fldSimple w:instr=" PAGE "/></w:del><w:r><w:t>stale</w:t></w:r>
                </w:fldSimple></w:p>
                <w:p><w:fldSimple w:instr=" REF Key ">
                  <w:fldSimple w:instr=" REF Key " w:fldLock="1"><w:r><w:t>locked</w:t></w:r></w:fldSimple>
                </w:fldSimple></w:p>
                <w:p><w:fldSimple w:instr=" REF Key ">
                  <w:r><w:t>cache</w:t><w:fldChar w:fldCharType="begin"/><w:instrText> IF </w:instrText></w:r>
                </w:fldSimple><w:r><w:t>body</w:t></w:r></w:p>
                <w:p><w:bookmarkStart w:name="Key" w:id="1"/><w:r><w:t>new</w:t></w:r><w:bookmarkEnd w:id="1"/></w:p>
                """;
        var doc = DocxDocument.open(docs.input(body, "", "", Map.of()));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("newlockedcachebodynew"),
                    "简单域只保护当前结果中的嵌套域，未闭合的子域不能吞掉域外正文");
        }
    }
}

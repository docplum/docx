package org.docplum.docx.checks.text;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.DocxDocument.OpenOptions;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;

import java.io.IOException;
import java.util.List;

import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.fontSizes;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.para;

/** Unicode 后端选择、跨超链接字素与复制文本。 */
public record TextBackendChecks(DocxFixtures docs) {
    public void run() throws IOException {
        optionalTypography();
        prefixedCharacters();
        characterBoundaries();
    }

    // 前置格式符可以和随后的数字同属一个字素，数字仍使用自己的字号、书签及链接。
    private void prefixedCharacters() throws IOException {
        var source = docs.modern(para("A\u0600123B") + para("C\u200e4D") + """
                <w:p><w:r><w:t>E\u0600\u0601</w:t></w:r>
                  <w:bookmarkStart w:id="1" w:name="Here"/><w:bookmarkEnd w:id="1"/>
                  <w:hyperlink w:anchor="Here"><w:r><w:rPr><w:sz w:val="26"/></w:rPr>
                    <w:t>5</w:t></w:r></w:hyperlink><w:r><w:t>F</w:t></w:r></w:p>
                """);
        for (var backend : List.of(DocxDocument.UnicodeBackend.JDK, DocxDocument.UnicodeBackend.ICU4J)) {
            try (var file = docs.pdf(DocxDocument.open(source, OpenOptions.DEFAULT.withUnicodeBackend(backend)))) {
                require(text(file, 1).equals("A123BC4DE5F") && fontSizes(file).get("5") == 13
                                && file.getPage(0).getAnnotations().stream().filter(a -> a instanceof PDAnnotationLink)
                                .count() == 1,
                        "字素开头的格式符不能吞掉可见文字或改变所属 run " + backend + " " + text(file, 1));
            }
        }
    }

    private static void characterBoundaries() {
        for (var backend : DocxDocument.UnicodeBackend.values()) {
            var unicode = UnicodeLayout.select(backend);
            for (var cluster : List.of("น้ำ", "🇫🇮", "👩\u200d💻", "🧑🏽\u200d🚒", "e\u0301", "\r\n")) {
                var ends = unicode.characters("X" + cluster + "Y");
                require(ends.length == 4 && ends[0] == 0 && ends[1] == 1 && ends[2] == 1 + cluster.length()
                        && ends[3] == 2 + cluster.length(), backend + " 扩展字素边界不正确 " + cluster);
            }
            for (var cluster : List.of("क्षि", "ক্ষি", "ക്ഷി", "ક્\u200dષ", "କ୍ଷ", "క్ష", "क्ष्म")) {
                var ends = unicode.characters(cluster + "A");
                require(ends.length == 3 && ends[1] == cluster.length(), backend + " 未保留辅音连写 " + cluster);
            }
            // 只约束两种后端共有的边界。孤立的连接符是否与后字合并取决于 Unicode 数据版本。
            for (var separate : List.of("कष", "क्\u200cष", "क़ष", "क्A")) {
                var ends = unicode.characters(separate);
                require(ends.length == 3 && ends[1] == separate.length() - 1, backend + " 错误合并 " + separate);
            }
        }
    }

    private void optionalTypography() throws IOException {
        var source = docs.modern(para("A12"));
        var automatic = DocxDocument.open(source);
        var jdk = DocxDocument.open(source, OpenOptions.DEFAULT.withUnicodeBackend(DocxDocument.UnicodeBackend.JDK));
        var requested = DocxDocument.open(source, OpenOptions.DEFAULT.withUnicodeBackend(DocxDocument.UnicodeBackend.ICU4J));
        var actual = automatic.textBackends();
        System.out.println("文字后端 " + actual.unicode() + "，HarfBuzz "
                + (actual.harfBuzzVersion().isEmpty() ? "未启用" : actual.harfBuzzVersion()));
        require(actual.unicode() == requested.textBackends().unicode()
                        && actual.unicode() != DocxDocument.UnicodeBackend.AUTO
                        && jdk.textBackends().unicode() == DocxDocument.UnicodeBackend.JDK
                        && actual.harfBuzzVersion().equals(jdk.textBackends().harfBuzzVersion())
                        && (actual.unicode() == DocxDocument.UnicodeBackend.ICU4J
                        || requested.textBackends().warnings().stream().anyMatch(s -> s.contains("ICU4J"))),
                "Unicode 选择和塑形应互相独立 " + actual);
        for (var renderer : List.of(jdk, requested, automatic)) {
            var copy = renderer.withLayoutFonts(docs.fonts()).withFontFallback("Other", "Calibri");
            require(copy.textBackends().equals(renderer.textBackends()), "链式配置改变文字后端");
            try (var doc = docs.pdf(copy)) {
                require(text(doc, 1).equals("A12"), "切换 Unicode 后端后丢字");
            }
        }
    }
}

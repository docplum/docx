package org.docplum.docx.checks;

import org.docplum.docx.DocxDocument;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.docplum.docx.checks.Assertions.require;

/** 从输出 PDF 独立提取字形和几何。按文字建索引时保留最后一个同名字形的位置。 */
public final class PdfProbe {
    private PdfProbe() {}

    public static String text(PDDocument file, int page) throws IOException {
        var reader = new PDFTextStripper();
        reader.setStartPage(page);
        reader.setEndPage(page);
        return reader.getText(file).replaceAll("\\s+", "");
    }

    public static Map<String, Float> positions(PDDocument file) throws IOException {
        return positions(file, false);
    }

    public static Map<String, Float> positions(PDDocument file, boolean vertical) throws IOException {
        return positions(file, vertical, 0);
    }

    public static Map<String, Float> positions(PDDocument file, boolean vertical, int page) throws IOException {
        return glyphs(file, page, vertical ? TextPosition::getYDirAdj : TextPosition::getXDirAdj);
    }

    public static Map<String, Float> endPositions(PDDocument file) throws IOException {
        return glyphs(file, 0, t -> t.getXDirAdj() + t.getWidthDirAdj());
    }

    private static <T> Map<String, T> glyphs(PDDocument file, int page, Function<TextPosition, T> measure)
            throws IOException {
        var positions = new HashMap<String, T>();
        var reader = new PDFTextStripper() {
            @Override protected void processTextPosition(TextPosition t) {
                positions.put(t.getUnicode(), measure.apply(t));
                super.processTextPosition(t);
            }
        };
        if (page > 0) {
            reader.setStartPage(page);
            reader.setEndPage(page);
        }
        reader.getText(file);
        return positions;
    }

    public static Map<String, Float> directions(PDDocument file) throws IOException {
        return glyphs(file, 0, TextPosition::getDir);
    }

    public static Map<String, String> characterFonts(PDDocument file) throws IOException {
        return glyphs(file, 0, t -> t.getFont().getName());
    }

    public static List<java.awt.geom.Area> vectorOutlines(PDDocument doc) throws IOException {
        return vectorOutlines(doc, null);
    }

    public static List<java.awt.geom.Area> vectorOutlines(PDDocument doc, String selected) throws IOException {
        var outlines = new java.util.ArrayList<java.awt.geom.Area>();
        new PDFTextStripper() {
            @Override protected void processTextPosition(org.apache.pdfbox.text.TextPosition t) {
                if (selected != null && !selected.contains(t.getUnicode())) return;
                var f = (org.apache.pdfbox.pdmodel.font.PDVectorFont) t.getFont();
                try {
                    outlines.add(new java.awt.geom.Area(f.getPath(t.getCharacterCodes()[0])));
                } catch (IOException badPath) {
                    throw new java.io.UncheckedIOException(badPath);
                }
            }
        }.getText(doc);
        return outlines;
    }

    public static Map<String, Float> fontSizes(PDDocument file) throws IOException {
        return glyphs(file, 0, TextPosition::getFontSize);
    }

    public static float yellowHeight(PDDocument file) throws IOException {
        var page = new PDFRenderer(file).renderImage(0, 4);
        int rows = 0;
        for (int y = 0; y < page.getHeight(); y++) {
            for (int x = 0; x < page.getWidth(); x++) {
                if ((page.getRGB(x, y) & 0xffffff) != 0xffff00) continue;
                rows++;
                break;
            }
        }
        return rows / 4f;
    }

    public static void checkMissingSymbols(DocxFixtures docs, DocxDocument doc, int count, String... surrounding) throws IOException {
        var original = doc.withLayoutFonts(docs.fonts());
        var blank = original.withMissingSymbol(DocxDocument.MissingSymbol.BLANK);
        var boxed = new ByteArrayOutputStream() {
            @Override public void close() { throw new AssertionError("关闭了调用方传入的输出流"); }
        };
        var drawn = original.writePdf(boxed);
        var stream = new ByteArrayOutputStream();
        var result = blank.writePdf(stream);
        require(original.warnings().stream().noneMatch(w -> w.contains("U+10FFFD"))
                && blank.warnings().stream().noneMatch(w -> w.contains("U+10FFFD")), "读取警告混入了 PDF 排版警告");
        require(drawn.warnings().stream().anyMatch(w -> w.contains("U+10FFFD") && w.contains("空框")),
                "PDF 未报告画空框的码位");
        require(result.warnings().stream().anyMatch(w -> w.contains("U+10FFFD") && w.contains("等宽空白")),
                "PDF 未报告留空的码位");
        try (var a = Loader.loadPDF(boxed.toByteArray()); var b = Loader.loadPDF(stream.toByteArray())) {
            require(a.getNumberOfPages() == drawn.pages() && b.getNumberOfPages() == result.pages()
                    && drawn.pages() == result.pages(), "缺字配置改变了页数或返回的页数与实际 PDF 不符");
            String actual = text(a, 1);
            for (String s : surrounding) require(actual.contains(s), "缺字相邻字符丢失 " + s + " / " + actual);
            require(actual.equals(text(b, 1)) && positions(a).equals(positions(b))
                    && positions(a, true).equals(positions(b, true)), "缺字配置不应改变文字或位置");
            var box = new PDFRenderer(a).renderImage(0, 4);
            var empty = new PDFRenderer(b).renderImage(0, 4);
            int pixels = 0;
            for (int y = 0; y < box.getHeight(); y++) {
                for (int x = 0; x < box.getWidth(); x++) {
                    if (box.getRGB(x, y) != empty.getRGB(x, y)) pixels++;
                }
            }
            require(pixels > 20 * count && pixels < 500 * count, "空框应只画出细轮廓，实际不同像素 " + pixels);
        }
    }
}

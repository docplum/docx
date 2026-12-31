package org.docplum.docx.internal.export.pdf;

import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.util.Matrix;

import java.awt.Color;
import java.io.IOException;
import java.util.List;

/** 页面外观中的短文本。容器确定剪裁、起点和缩放，文字只消费已定位的字簇。 */
final class PdfLabel {
    private PdfLabel() {}

    static void draw(PDPageContentStream out, PdfCanvas.Resources resources, PdfText.Run run, Matrix origin,
                     Color color, boolean form) throws IOException {
        out.saveGraphicsState();
        out.setNonStrokingColor(color);
        out.setStrokingColor(color);
        var glyphs = run.glyphs();
        for (int at = 0; at < glyphs.size();) {
            var placed = glyphs.get(at++);
            var a = placed.atom();
            var glyph = a.glyph();
            var style = a.textStyle();
            float size = style.fontSize();
            var m = origin.clone();
            m.translate(placed.x(), 0);
            if (glyph.missingSymbol()) {
                if (form) {
                    out.saveGraphicsState();
                    out.transform(m);
                    out.addRect(.1f * size, 0, .8f * size, .8f * size);
                    out.stroke();
                    out.restoreGraphicsState();
                } else resources.missingSymbol(out, a.code(), style, m);
                continue;
            }
            if (glyph.simulateItalic()) m.concatenate(new Matrix(1, 0, .21f, 1, 0, 0));
            if (style.scaleX() != 1) m.scale(style.scaleX(), 1);
            var mode = RenderingMode.FILL;
            if (glyph.simulateBold()) {
                out.setLineWidth(.02f * size + .12f);
                mode = RenderingMode.FILL_STROKE;
            }
            if (resources.drawBitmapGlyph(out, glyph, m, size)) mode = RenderingMode.NEITHER;
            out.beginText();
            out.setCharacterSpacing(0);
            out.setRenderingMode(mode);
            out.setTextMatrix(m);
            int start = at - 1;
            if (continuous(a)) {
                while (at < glyphs.size()) {
                    var next = glyphs.get(at).atom();
                    // 字体和编码可在同一文字对象内切换。变换或模拟样式变化时重设画笔和矩阵。
                    if (next.textStyle().fontSize() != size || next.textStyle().scaleX() != style.scaleX()
                            || next.glyph().simulateBold() != glyph.simulateBold()
                            || next.glyph().simulateItalic() != glyph.simulateItalic()
                            || !continuous(next)) break;
                    at++;
                }
            }
            showRun(out, resources, glyphs, start, at);
            out.endText();
        }
        out.restoreGraphicsState();
    }

    // 位图和缺字符号独立绘制。字簇与普通字共用文字矩阵，各自使用所属子集的编码。
    private static boolean continuous(PdfText.Atom a) {
        var glyph = a.glyph();
        return (glyph.font() instanceof PDType0Font || a.shaped())
                && glyph.sbix() == null && !glyph.missingSymbol();
    }

    // 旋转、压窄的标签中，分开的文字对象会让阅读器把相邻重字当成叠印去重。
    // TJ 只补 PDF 字宽与定稿字位之差，保留已排好的字距、缩放及字偶调整。
    private static void showRun(PDPageContentStream out, PdfCanvas.Resources resources, List<PdfText.Placed> glyphs,
                                int start, int end) throws IOException {
        var style = glyphs.get(start).atom().textStyle();
        float em = style.advance(1);
        // 不换行空格和塑形字簇可有独立的 ToUnicode 子集。只切换字体，避免斜排标签重置矩阵后被误判为换行。
        for (int at = start; at < end;) {
            var atom = glyphs.get(at).atom();
            boolean nbsp = atom.code() == 0xa0;
            var space = nbsp ? resources.fonts.spaceSubset(atom.glyph()) : null;
            var font = space == null ? OutlineSubset.outputFont(resources.document, atom.glyph().font()) : space;
            out.setFont(font, style.fontSize());
            if (at + 1 == end) {
                out.showText(atom.token());
                return;
            }
            int limit = at + 1;
            while (limit < end && glyphs.get(limit).atom().glyph().font() == atom.glyph().font()
                    && (glyphs.get(limit).atom().code() == 0xa0) == nbsp) limit++;
            var items = new Object[2 * (limit - at) - (limit == end ? 1 : 0)];
            int index = 0;
            for (; at < limit; at++) {
                var current = glyphs.get(at);
                var token = current.atom().token();
                items[index++] = token;
                if (at + 1 < end) {
                    var glyph = current.atom().glyph();
                    float nominal = (glyph.em() - glyph.boldAdvance()) * 1000;
                    // Type 0 的 /W 取整。塑形簇可重编码为独立子集，实际字宽与塑形进宽可能不同。
                    if (font instanceof PDType0Font) {
                        nominal = current.atom().shaped() ? font.getStringWidth(token) : Math.round(nominal);
                    }
                    items[index++] = nominal - 1000 * (glyphs.get(at + 1).x() - current.x()) / em;
                }
            }
            out.showTextWithPositioning(items);
        }
    }
}

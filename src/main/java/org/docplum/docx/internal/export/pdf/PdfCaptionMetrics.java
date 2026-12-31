package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.model.EmfText;
import org.docplum.docx.internal.model.text.ParagraphStyle.RunAlignment;
import org.docplum.docx.internal.model.text.TextStyle;

import java.awt.Shape;
import java.io.IOException;

/** 图元文件标签的基线和裁剪应以 PDF 实际选用的字形为准。 */
record PdfCaptionMetrics(PdfFonts fonts) implements EmfText.Metrics {
    @Override public void positions(String value, TextStyle style, float scaleX, float[] at) throws IOException {
        PdfFonts.Glyph previous = null;
        float unit = style.size() * scaleX;
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            var glyph = fonts.glyph(cp, style);
            int next = i + Character.charCount(cp);
            at[i] += glyph.kern(previous) * unit;
            at[next] = at[i] + glyph.em() * unit;
            previous = glyph;
            i = next;
        }
    }

    @Override public float ascent(int first, TextStyle style) throws IOException {
        return fonts.glyph(first, style).baselineOffset(RunAlignment.TOP, style.size());
    }

    @Override public Shape outline(String text, TextStyle style) throws IOException {
        var glyph = fonts.glyph(text.codePointAt(0), style);
        if (glyph.missingSymbol() || glyph.simulateBold() || glyph.simulateItalic() || glyph.sbix() != null) return null;
        return PdfTextEffects.outline(fonts, glyph, text, style, 0);
    }
}

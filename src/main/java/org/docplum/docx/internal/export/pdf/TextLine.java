package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.Painter;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.section.Section.LineNumbers;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Decoration;

import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.util.List;

/** 落行后的绘制位置。只对能精确还原墨迹的内容开放更窄的占用范围。 */
record TextLine(List<Painter> runs, ParagraphStyle style, LineNumbers numbers, CellGraphics.NumberBounds numberBounds,
                float origin, float tabOrigin, float width, float h, float spare, boolean rtl) implements Painter {
    @Override public void draw(PdfCanvas canvas, float l, float top) throws IOException {
        // 同一行绕图形成多个片段时，只按第一个片段的基线在栏外绘制一次。
        if (numbers != null) canvas.lineNumber(numbers, l - tabOrigin, top + origin);
        // 空白避让区可能有浮图，文字底纹必须跟随绕排后的实际片段。
        if (!style.shading().isEmpty()) {
            float x1 = style.shadingLeft();
            float x2 = width - style.right() + style.borders().right().space() + style.frameInset();
            canvas.paragraphBackground(l + x1, top, x2 - x1, h, style.shading());
        }
        boolean outside = style.align().equals("outside");
        if ((outside || style.align().equals("inside")) && outside == canvas.oddPage) l += spare;
        // 竖线制表位只在每行画线，不参与 Tab 光标定位。
        for (var stop : style.tabs()) {
            if (!stop.bar()) continue;
            float at = l + (rtl ? width - stop.position() : stop.position());
            canvas.stroke(at, top, at, top + h, new Edge(.25f, "000000"));
        }
        canvas.lineRuns(runs, l, top, numberBounds);
    }

    record Run(String value, PdfFonts.Glyph glyph, TextStyle style, String link, float x, float baseline,
               float width, float spacing) implements Painter {
        @Override public void draw(PdfCanvas canvas, float l, float top) throws IOException {
            canvas.lineText(value, glyph, style, link, l + x, top + baseline, width, spacing, false, null);
        }

        boolean bounds(PdfFonts fonts, float left, float top, Rectangle2D.Float result, double limit)
                throws IOException {
            if (glyph.missingSymbol() || glyph.source() == null || glyph.sbix() != null || !style.shading().isEmpty()
                    || link != null && !link.isEmpty() || !style.decoration().equals(Decoration.NONE)) return false;
            if (value.isBlank()) return true;
            float y = top + baseline - style.rise();
            // 固定行距可以小于字面，且下标可能伸出行框。先以整个字库最低点排除远离页脚的行。
            var face = glyph.source();
            float size = style.fontSize();
            float descent = Math.max(0, -face.getHeader().getYMin()) * size / face.getUnitsPerEm();
            if (y + descent + (glyph.simulateBold() ? size * .02f + .24f : 0) <= limit) return true;
            if (glyph.simulateBold() || glyph.simulateItalic()) return false;
            var path = PdfTextEffects.outline(fonts, glyph, value, style, spacing / style.scaleX());
            if (path == null) return false;
            var ink = path.getBounds2D();
            if (ink.isEmpty()) return false;
            float sx = style.scaleX();
            var bounds = new Rectangle2D.Float();
            bounds.setRect(left + x + sx * ink.getMinX(), y - ink.getMaxY(), sx * ink.getWidth(), ink.getHeight());
            if (result.isEmpty()) result.setRect(bounds);
            else result.add(bounds);
            return true;
        }
    }

    // 只用于判断能否借用额外空间。字形轮廓不可读时，仍可按正常行框排版。
    static Rectangle2D.Float bounds(PdfFonts fonts, Box box, float x, float y, double limit, boolean protectText) {
        if (box.painter() instanceof PageContent.Line field) box = field.fixed();
        if (box == null || !(box.painter() instanceof TextLine line) || !box.wraps().isEmpty()
                || line.numbers != null || line.numberBounds != null || !line.style.shading().isEmpty()
                || line.style.align().equals("inside") || line.style.align().equals("outside")
                || line.style.tabs().stream().anyMatch(ParagraphStyle.Tab::bar)) return null;
        var result = new Rectangle2D.Float(0, 0, -1, -1);
        try {
            for (var paint : line.runs) {
                if (!(paint instanceof Run run) || !run.bounds(fonts, x, y, result, limit)) return null;
                if (protectText && !run.value.isBlank() && !result.isEmpty()) {
                    float baseline = y + run.baseline - run.style.rise();
                    result.add(result.x, baseline - run.glyph.ascent() * run.style.fontSize());
                }
            }
            return result;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }
}

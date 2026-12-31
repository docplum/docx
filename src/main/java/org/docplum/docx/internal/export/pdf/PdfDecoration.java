package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Decoration;

import org.apache.pdfbox.pdmodel.PDPageContentStream;

import java.awt.Color;
import java.io.IOException;

/** 下划线和删除线在行内独立着色，线宽、偏移取自实际绘制的字体，按 300 dpi 对齐。 */
final class PdfDecoration {
    private static final float DOT = 72f / 300;
    private PdfDecoration() {}

    static void draw(PDPageContentStream out, float height, float x, float y, float width,
                     TextStyle style, PdfFonts.Glyph glyph, float bottom) throws IOException {
        float left = Math.round(x / DOT) * DOT;
        float right = Math.round((x + width) / DOT) * DOT;
        if (right <= left) return;
        // 固定文字框的位置先落到 twip，避免将来源于 EMU 的小数误差带入画线。
        float baseline = Float.isFinite(bottom) ? Math.round(y * 20) / 20f : y;
        float base = height - Math.round(baseline / DOT) * DOT;
        var font = glyph == null ? null : glyph.source();
        float em = style.fontSize() / DOT;
        float scale = font == null ? 0 : em / font.getUnitsPerEm();
        if (style.underline()) {
            var post = font == null ? null : font.getPostScript();
            boolean asian = glyph != null && glyph.eastAsian();
            int top = Math.round(post == null ? em * .12f : -post.getUnderlinePosition() * scale);
            int pen = Math.max(1, Math.round(post == null ? em / 18 : post.getUnderlineThickness() * scale));
            if (asian && font != null) {
                // Word 按设备点计算东亚文字的单下划线。先取整字高和字体降部，线宽按整磅字号计算。
                int descent = -Math.round(Math.round(em) * (float) font.getHorizontalHeader().getDescender()
                        / font.getUnitsPerEm());
                top = Math.max(0, Math.round(descent * .7f)) + 2;
                pen = Math.max(1, Math.round((float) Math.ceil(style.fontSize()) / (20 * DOT)));
            }
            var line = style.decoration();
            var ink = new Color(Integer.parseInt(line.color().isEmpty() ? style.color() : line.color(), 16));
            // 即使末行字形可见，下划线仍须止于文字框内边界。相切时不能留下一个抗锯齿像素。
            int room = Math.round((bottom - (height - base)) / DOT);
            if (!Float.isFinite(bottom)) {
                underline(out, left, right, base, top, pen, asian, line, ink);
            } else if (line.underline().equals("single") || line.wordsOnly()) {
                if (room > top) underline(out, left, right, base, top, Math.min(room - top, pen), asian, line, ink);
            } else if (room > 0) {
                out.saveGraphicsState();
                try {
                    out.addRect(left - em * DOT, height - bottom, right - left + 2 * em * DOT, height);
                    out.clip();
                    underline(out, left, right, base, top, pen, asian, line, ink);
                } finally {
                    out.restoreGraphicsState();
                }
            }
        }
        if (style.strike()) {
            var os = font == null ? null : font.getOS2Windows();
            int top = Math.round(os == null ? em * .28f : os.getStrikeoutPosition() * scale);
            int pen = Math.max(1, Math.round(os == null ? em / 18 : os.getStrikeoutSize() * scale));
            out.setNonStrokingColor(new Color(Integer.parseInt(style.color(), 16)));
            int delta = style.decoration().strikes() == 2 ? pen : 0;
            out.addRect(left, base + (top - delta - pen) * DOT, right - left, pen * DOT);
            if (delta > 0) out.addRect(left, base + top * DOT, right - left, pen * DOT);
            out.fill();
        }
    }

    private static void underline(PDPageContentStream out, float left, float right, float base,
                                  int top, int pen, boolean asian, Decoration line, Color ink) throws IOException {
        String kind = line.underline();
        boolean pair = kind.equals("double");
        if (pair || line.heavy() || line.wavy()) {
            if (!asian) top = (top + 1) / 2;
            int fine = asian ? pen : (pen + 1) / 2;
            int wide = asian ? pen * 2 : Math.max(fine + 4, pen * 5 / 4);
            if (line.wavy()) {
                wave(out, left, right, base - (top + .5f) * DOT, wide, line, ink);
                return;
            }
            if (pair) {
                out.setNonStrokingColor(ink);
                out.addRect(left, base - (top + wide + fine) * DOT, right - left, fine * DOT);
                pen = fine;
            } else pen = wide;
        }
        var pattern = switch (kind) {
            case "dotted", "dottedHeavy" -> new float[]{6, 6};
            case "dash", "dashedHeavy" -> new float[]{16, 8};
            case "dashLong", "dashLongHeavy" -> new float[]{33, 16};
            case "dotDash", "dashDotHeavy" -> new float[]{12, 4, 4, 4};
            case "dotDotDash", "dashDotDotHeavy" -> new float[]{9, 3, 3, 3, 3, 3};
            default -> null;
        };
        if (pattern == null) {
            out.setNonStrokingColor(ink);
            out.addRect(left, base - (top + pen) * DOT, right - left, pen * DOT);
            out.fill();
        } else {
            out.saveGraphicsState();
            out.setStrokingColor(ink);
            out.setLineCapStyle(0);
            out.setLineWidth(pen * DOT);
            for (int i = 0; i < pattern.length; i++) pattern[i] *= DOT;
            out.setLineDashPattern(pattern, 0);
            float y = base - (top + pen / 2f) * DOT;
            out.moveTo(left, y);
            out.lineTo(right, y);
            out.stroke();
            out.restoreGraphicsState();
        }
    }

    private static void wave(PDPageContentStream out, float left, float right, float top, int wide,
                             Decoration line, Color ink) throws IOException {
        out.saveGraphicsState();
        out.setStrokingColor(ink);
        out.setLineWidth(line.heavy() ? 4 * DOT : 0);
        boolean pair = line.underline().equals("wavyDouble");
        float height = Math.max(1, wide / (pair ? 4 : 2)) * DOT;
        int n = Numbers.clamp(Math.round((right - left) / (DOT * 5)), 1, 16384);
        float half = (right - left) / n;
        for (int j = 0; j < (pair ? 2 : 1); j++) {
            float y = top - 2 * height * j;
            out.moveTo(left, y);
            for (int i = 0; i < n; i++) {
                float x = left + i * half;
                float next = y + (i % 2 == 0 ? -height : height);
                out.curveTo(x + half * .4f, y, x + half * .6f, next, x + half, next);
                y = next;
            }
        }
        out.stroke();
        out.restoreGraphicsState();
    }
}

package org.docplum.docx.internal.typography.font;

import org.apache.fontbox.ttf.TrueTypeFont;

import java.io.IOException;

/** 从实际字库取得 Word 使用的进宽和行框，所有值均为 em，scaleUnits 为设计单位。 */
public record FaceMetrics(float advance, float average, float above, float below, float boldAdvance, int scaleUnits) {
    public static float syntheticAdvance(float em) { return Math.round(em / 50) / em; }

    public static FaceMetrics measure(TrueTypeFont font, FontCatalog.Candidate face, FontCatalog.Request request,
                                      int cp, int id, boolean bold, boolean eastAsian) throws IOException {
        String name = request.family();
        var h = font.getHorizontalHeader();
        float em = font.getUnitsPerEm();
        // 断行用原始 hmtx 前进宽度。PDF 的千分之一 em 取整会在长行中累加到足以改变断点。
        float width = font.getAdvanceWidth(id) / em;
        var os = font.getOS2Windows();
        float above = (h.getAscender() + h.getLineGap()) / em;
        float below = -h.getDescender() / em;
        // 部分 Mac 版 Helvetica 的 hhea 恰好一 em 且行间距为零，Word 在升部另留 1/5 em。
        if (face.index().names().contains("helvetica") && above + below == 1 && h.getLineGap() == 0) {
            above += .2f;
        }
        // Word 的 Times New Roman 在水平缩放后仅使用升降部，原宽行仍包含 hhea 行间空白。
        if (request.scaled() && face.index().names().contains("timesnewroman")) above = h.getAscender() / em;
        // 西文字体的行间空白过大时，改用 Windows 行框。
        if (!eastAsian && os != null && os.getWinAscent() > 0 && h.getLineGap() > em * .25f) {
            above = os.getWinAscent() / em;
            below = os.getWinDescent() / em;
        }
        // Word 对实际选中的 Browallia New 使用 OS/2 排印行框，直接命中与回退一致。
        // 分层彩色字面只在直接命中时使用该行框，回退和 sbix 位图仍取原行框。
        if (!eastAsian && os != null && os.getTypoAscender() > 0 && os.getTypoDescender() <= 0 && os.getTypoLineGap() >= 0) {
            boolean directColor = face.index().names().contains(name)
                    && font.getTableMap().containsKey("COLR") && font.getTableMap().containsKey("CPAL");
            if (directColor || face.index().names().contains("browallianew")) {
                above = (os.getTypoAscender() + os.getTypoLineGap()) / em;
                below = -os.getTypoDescender() / em;
            }
        }
        // Word 对 Arial Unicode MS 的复杂文字槽使用原始升降部，w:cs 和 w:rtl 均可选中。
        // 同一字形的普通文字仍有东亚行间留白，两种度量不能共用缓存。
        if (eastAsian && !(request.complexLeading() && face.index().names().contains(name))) {
            // Word 的东亚行框在 hhea 升降部上下各留 15%，不重复计入 lineGap。
            // 同一字体的 OS/2 WinAscent、WinDescent 可能含个别越界字形。
            int up = h.getAscender(), down = -h.getDescender();
            float lineUnits = em;
            if ((name.equals("simsun") || name.equals("宋体")) && face.index().names().contains("songtisc")) {
                // Mac 上用宋体-简代画 SimSun 时，仍按请求的宋体行框排版。
                // 宋体-简本身的 hhea 高 1.4 em，会把 12 磅的图片行挤到两格。
                lineUnits = 256;
                up = 220;
                down = 36;
            } else if (face.index().names().contains("microsoftyahei") && face.index().weight() == 700
                    && em == 2048 && up == 2167 && down == 536) {
                // Word 在这版微软雅黑粗体上沿用同族 Light 的行框，字宽仍来自粗体自身。
                up = 2210;
                down = 514;
            } else if (face.names().contains("stfangsong")) {
                // 华文仿宋按 head 中的实际字形范围排版，超出了 OS/2 行框。
                var bounds = font.getHeader();
                up = Math.max(up, bounds.getYMax());
                down = Math.max(down, -bounds.getYMin());
            }
            // 先在字体设计单位中取整再缩放。例如宋体每侧留白是 38/256 em。
            int leading = Math.round((up + down) * .15f);
            above = (up + leading) / lineUnits;
            below = (down + leading) / lineUnits;
        }
        // 模拟粗体的额外进宽只计有笔画的字符，以设计单位就近取整。真实粗体已经有自己的 hmtx。
        float boldAdvance = bold && !Character.isSpaceChar(cp) ? syntheticAdvance(em) : 0;
        float average = os != null && os.getAverageCharWidth() > 0 ? os.getAverageCharWidth() / em : .5f;
        int scaleUnits = request.scaled() && os != null && os.getAverageCharWidth() > 0 ? (int) em : 0;
        return new FaceMetrics(width + boldAdvance, average, above, below, boldAdvance, scaleUnits);
    }
}

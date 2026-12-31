package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.InlineBox;
import org.docplum.docx.internal.model.EastAsianText;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.PageUnits;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.typography.breaking.WordSpacing;
import org.docplum.docx.internal.typography.eastasia.EastAsianCharacters;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 组合文字仍按原字形、字体与链接绘制，行布局只需测量整个组合一次。 */
final class PdfEastAsian {
    private PdfEastAsian() {}

    private record Letter(int code, int token, PdfFonts.Glyph glyph, TextStyle style, String link,
                          float gap, float weight, float cached, float offset) {}

    static InlineBox layout(EastAsianText group, PdfFonts fonts, boolean turn) throws IOException {
        if (group.width() > 0) {
            var spaced = turn ? List.<Text>of() : group.spaced();
            return line(spaced.isEmpty() ? group.first() : spaced, fonts, group.width(),
                    turn ? null : group, turn, !spaced.isEmpty());
        }
        if (group.vertical()) {
            // 旋转后进宽是原行高，整串沿原字面中心对齐，不能逐字原地旋转。
            var row = line(group.first(), fonts, 0, group, false);
            float center = (row.up() - row.down()) / 2;
            float up = row.width() / 2 + center, down = row.width() / 2 - center;
            var box = new PdfLayout.Box(row.height(), row.painter());
            return new InlineBox(row.height(), Math.max(0, up), Math.max(0, down),
                    (canvas, x, y) -> canvas.vertical(box, PageUnits.nearestDot(x + row.up()), y + down, -90));
        }
        var first = line(group.first(), fonts, 0, group, turn);
        var second = line(group.second(), fonts, 0, group, turn);
        var style = group.style().fitted(1);
        float size = style.fontSize();
        var left = bracket(group, 0, style, fonts);
        var right = bracket(group, 1, style, fonts);
        float inner = Math.max(first.width(), second.width());
        float above = group.second().isEmpty() ? 0 : size / 2;
        float below = group.second().isEmpty() ? 0 : first.down() + second.up() - above;
        float up = Math.max(Math.max(left.up(), right.up()), above + first.up());
        float down = Math.max(Math.max(left.down(), right.down()), Math.max(first.down() - above, second.down() + below));
        return new InlineBox(left.width() + inner + right.width(), up, down, (canvas, x, y) -> {
            left.painter().draw(canvas, x, y);
            first.painter().draw(canvas, x + left.width(), y - above);
            second.painter().draw(canvas, x + left.width(), y + below);
            right.painter().draw(canvas, x + left.width() + inner, y);
        });
    }

    private static InlineBox bracket(EastAsianText group, int index, TextStyle style, PdfFonts fonts) throws IOException {
        if (group.brackets().isEmpty()) return InlineBox.EMPTY;
        var text = new Text(group.brackets().substring(index, index + 1), style, Lists.first(group.first()).link());
        return line(List.of(text), fonts, 0, null, false);
    }

    private static InlineBox line(List<Text> runs, PdfFonts fonts, float target,
                                  EastAsianText group, boolean turn) throws IOException {
        return line(runs, fonts, target, group, turn, false);
    }

    private static InlineBox line(List<Text> runs, PdfFonts fonts, float target, EastAsianText group,
                                  boolean turn, boolean spaced) throws IOException {
        if (runs.isEmpty()) return InlineBox.EMPTY;
        var letters = new ArrayList<Letter>();
        float width = 0, up = 0, down = 0, weights = 0, cached = 0, previousSpacing = 0;
        boolean fitted = group != null && target > 0;
        boolean balanced = fitted && group.paragraph().punctuation().balanceSpaces();
        Letter prior = null;
        var builder = fonts.text.grouped(turn);
        for (var run : runs) builder.add(run);
        for (var atom : builder.finish()) {
            if (atom.glyph() == null) continue;
            var run = (Text) atom.item();
            var style = spaced ? run.style() : run.style().fitted(1);
            if (group != null && !fitted && !group.vertical()) style = style.scaled(.5f);
            float size = style.fontSize();
            int cp = atom.code();
            var glyph = atom.glyph();
            float gap = 0, weight = 0;
            if (prior != null && !atom.attached()) {
                int previous = prior.code();
                // 前一字的字距落在本字之前。按全半角平衡时，全角所得份额是半角的两倍。
                weight = balanced && EastAsianCharacters.fullWidth(prior.style(), previous) ? 2 : 1;
                if (group != null && group.paragraph().spaceBetween(previous, cp)) {
                    gap = fitted || group.vertical()
                            ? WordSpacing.autoGap(group.paragraph(), previous, prior.style(), prior.glyph()) : size / 4;
                    if (fitted) {
                        gap *= prior.style().scaleX();
                        // 自动间距是前一字全角字位的四分之一，也应包含分散后的字距。
                        weight += balanced ? .5f : .25f;
                    }
                }
                weights += weight;
            }
            float offset = fitted ? glyph.baselineOffset(group.paragraph().runAlignment(),
                    style.vertical().equals("baseline") ? size : style.size()) : 0;
            float saved = previousSpacing * weight;
            cached += saved;
            var letter = new Letter(cp, atom.token().codePointAt(0), glyph, style, run.link(), gap, weight, saved, offset);
            letters.add(letter);
            // 附标保留独立字面和升降部，下一处间距仍从基字的格式与字位计算。
            if (!atom.attached()) {
                prior = letter;
                previousSpacing = run.style().tracking();
            }
            width += gap + style.advance(glyph.em());
            up = Math.max(up, size * glyph.ascent() + style.rise() - offset);
            down = Math.max(down, size * glyph.descent() - style.rise() + offset);
        }
        if (prior == null) return InlineBox.EMPTY;
        // 全半角混排时，末字字距可能记录整个定宽组的余数。仅在总进宽符合指定值时复用。
        cached += previousSpacing * (balanced && EastAsianCharacters.fullWidth(prior.style(), prior.code()) ? 2 : 1);
        boolean preserve = fitted && !spaced && cached > 0 && Math.abs(width + cached - target) < .05f;
        // 宽度不足才压缩字面。扩展时把差额分到字间，最后一个字不再附加缓存字距。
        float scale = !spaced && !preserve && target > 0 && target < width ? target / width : 1;
        float tracking = !spaced && !preserve && target > width && weights > 0 ? (target - width) / weights : 0;
        if (spaced && uniformSpacing(letters)) {
            var first = Lists.first(letters);
            var text = new StringBuilder();
            for (var letter : letters) text.appendCodePoint(letter.token());
            String value = text.toString();
            return new InlineBox(target, up, down, (canvas, x, y) -> canvas.text(value, first.glyph(),
                    first.style(), first.link(), x, y + first.offset(), target, first.style().tracking()));
        }
        return new InlineBox(target > 0 ? target : width, up, down, (canvas, x, y) -> {
            for (var letter : letters) {
                var style = scale == 1 ? letter.style() : letter.style().fitted(scale);
                float advance = style.advance(letter.glyph().em());
                x += letter.gap() * scale + (preserve ? letter.cached() : letter.weight() * tracking);
                canvas.text(Character.toString(letter.token()), letter.glyph(), style, letter.link(), x, y + letter.offset(),
                        advance, 0, turn && style.fonts().eastAsian(letter.code()));
                x += advance + style.tracking();
            }
        });
    }

    // 等距全角标签连续输出，避免复制时把字距读作空格。末字的尾距不影响任何字的起点。
    private static boolean uniformSpacing(List<Letter> letters) {
        var first = Lists.first(letters);
        var style = first.style();
        if (letters.size() < 2 || style.tracking() <= 0 || style.scaleX() != 1
                || style.paintsSpaces() || style.underline() || style.decoration().effects() != null
                || !first.link().isEmpty()) return false;
        for (var letter : letters) {
            var glyph = letter.glyph();
            var paint = letter == Lists.last(letters) ? letter.style().withTracking(style.tracking()) : letter.style();
            if (!style.equals(paint) || !letter.link().isEmpty() || glyph.font() != first.glyph().font()
                    || glyph.sbix() != null || glyph.missingSymbol() || glyph.simulateBold() || glyph.em() != 1
                    || letter.gap() != 0 || letter.offset() != first.offset()) return false;
        }
        return true;
    }
}

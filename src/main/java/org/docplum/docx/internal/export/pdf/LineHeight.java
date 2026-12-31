package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.model.EastAsianText;
import org.docplum.docx.internal.model.Equation;
import org.docplum.docx.internal.model.FormControl;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.HorizontalRule;
import org.docplum.docx.internal.model.Model.Hyphen;
import org.docplum.docx.internal.model.Model.LayeredText;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.RunAlignment;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Emphasis;

import java.io.IOException;
import java.util.List;

import static org.docplum.docx.internal.model.PageUnits.gridHeight;

/** 从同一行的字形和实物边界确定基线、占高和可共享的上方留白。绘制和分页复用同一结果。 */
final class LineHeight {
    record Result(float height, float origin, float below, float shareAbove,
                  float labelAbove, float labelBelow, float objectHeight, boolean exact,
                  boolean grid, boolean upright) {
        boolean hasPicture() { return objectHeight > 0; }
    }

    // 反算这一行减去多少图高才能放下。网格剩余空间一半在基线上方，另一半可舍弃。
    // 可以落在前一整格，也可以占足后一格并舍去下半留白。按能保留的最大实体高度计算。
    static float excess(ParagraphStyle style, float required, float below, float limit) {
        if (style.grid() <= 0) return required - limit;
        float snapped = style.snap(limit);
        float available = Math.max(snapped - style.grid(), 2 * limit - snapped);
        return required - below - available;
    }

    private final PdfFonts fonts;
    private final Writing writing;
    private final Paragraph p;
    private final ParagraphStyle style;
    private final RunAlignment alignment;
    private final int markerEnd;
    private final PdfText.LineMetrics textMetrics = new PdfText.LineMetrics();
    private float markerAscent, markerDescent, markAbove, markBelow;
    private float drawingTop, objectTop, pictureBelow, pictureMinimum;
    private boolean inline;
    private Atom pictureSpace;
    private float textSize;

    LineHeight(PdfFonts fonts, Writing writing, Paragraph p, int markerEnd) {
        this.fonts = fonts;
        this.writing = writing;
        this.p = p;
        this.style = p.style();
        this.alignment = style.runAlignment();
        this.markerEnd = markerEnd;
    }

    void include(Atom atom, Atom previous, int i) throws IOException {
        if (atom.content() instanceof PdfText.Label label) {
            for (var part : label.glyphs()) {
                include(part, previous, i);
                previous = part;
            }
            return;
        }
        // 旧兼容模式的纯图行取图前紧邻的空格或制表符。图后的空白不替换段末标记。
        if (atom.item() instanceof DrawingRun run && run.drawing().anchor() == null
                && previous != null && (previous.space() || previous.tab()) && i > markerEnd) {
            pictureSpace = previous;
        }
        float frameInset = textMetrics.frameInset(atom);
        // 普通空格与全角空格有宽度，但不以自身的字体抬高同行正文。NBSP 仍按正文计量。
        // 断行处生成的可选连字符按自身字号绘制，行高仍由正文确定。
        boolean contributes = !atom.space() && !(atom.item() instanceof Text t && t.hyphen() == Hyphen.OPTIONAL);
        if (contributes) textSize = Math.max(textSize, atom.size());
        TextStyle graphicStyle = null;
        if (atom.item() instanceof HorizontalRule rule) {
            objectTop = Math.max(objectTop, rule.thickness() + 2 * HorizontalRule.INSET);
            graphicStyle = rule.style();
        } else if (atom.glyph() != null && contributes) {
            var s = atom.textStyle();
            if (s == null) throw new IllegalStateException("缺少字形样式");
            // 符号字体的替代字形不应挤高正文行。上下标移动字面，行距按原字号计算。
            var metrics = i < markerEnd && p.marker().symbolBullet() && !atom.glyph().symbol()
                    ? fonts.glyph(' ', p.base()) : atom.lineFace(fonts, s);
            float above = metrics.ascent();
            float below = metrics.descent();
            if (atom.item() instanceof FormControl f && s.size() > 0) {
                if (f.flowText() && f.multiline()) below = Math.max(below, atom.height() / s.size() - above);
                else above = Math.max(above, atom.height() / s.size() - below);
            }
            if (!metrics.eastAsian() && atom.ideograph() && style.grid() == 0 && above + below < 1.35f) {
                float leading = (1.35f - above - below) / 2;
                above += leading;
                below += leading;
            }
            // 有正文时编号只抬高首行基线。空项目的行距待段落标记参与后计算。
            float offset = atom.baselineOffset(alignment);
            if (i < markerEnd) {
                markerAscent = Math.max(markerAscent, s.size() * above + (s.position() - offset));
                markerDescent = Math.max(markerDescent, s.size() * below - (s.position() - offset));
            } else {
                textMetrics.glyph(s, above, below, offset, frameInset);
                if (s.decoration().emphasis() != Emphasis.NONE && !writing.vertical()) {
                    float mark = s.fontSize() * (above + below) / 4;
                    if (s.decoration().emphasis() == Emphasis.UNDER_DOT) markBelow = Math.max(markBelow, mark);
                    else markAbove = Math.max(markAbove, mark);
                }
            }
        }
        if (atom.item() instanceof LayeredText) {
            float offset = atom.baselineOffset(alignment);
            textMetrics.include(atom.inline().up() - offset, atom.inline().down() + offset);
        } else if (atom.inline() != null && atom.item() instanceof EastAsianText group
                && (group.vertical() || group.width() > 0 && !writing.turnEastAsian())) {
            // 纵横混排取旋转后的行框，定宽文字与普通正文都由实际字形计高，不能用段落标记撑高。
            textMetrics.include(atom.inline().up(), atom.inline().down());
        } else if (atom.inline() != null && atom.item() instanceof Equation eq
                && !eq.legacy() && fonts.math(eq.style()).available()) {
            // OMML 的多倍行距只乘数学字体的常规行框。超出的字面由 MathLeading
            // 在上方留白，下方保留实际下伸部，与行内图共用超高部分的计算。
            var face = fonts.glyph('+', eq.style());
            float size = atom.size();
            textMetrics.include(size * face.ascent(), size * face.descent());
            objectTop = Math.max(objectTop, atom.inline().up() + size * fonts.math(face.source()).leading());
            pictureBelow = Math.max(pictureBelow, atom.inline().down());
        } else if (atom.inline() != null) {
            var metrics = fonts.glyph(' ', p.base());
            float padding = atom.item() instanceof Equation eq && !eq.legacy() ? atom.size() * .1f : 0;
            textMetrics.include(Math.max(p.base().size() * metrics.ascent(), atom.inline().up() + padding),
                    Math.max(p.base().size() * metrics.descent(), atom.inline().down() + padding));
        }
        if (atom.item() instanceof DrawingRun run) {
            float rise = run.position() - atom.baselineOffset(alignment);
            drawingTop = Math.max(drawingTop, atom.height() + rise);
            if (atom.content() instanceof InlineDrawing d && d.height() > 0) inline = true;
            pictureBelow = Math.max(pictureBelow, -rise);
            if (run.drawing().anchor() == null) graphicStyle = run.style();
        }
        // 新版行内图与标准横线用所在 run 的字高保底。旧版在下方按实际行末标记计高。
        if (graphicStyle != null && i >= markerEnd) {
            boolean underlined = atom.inlinePicture() && graphicStyle.underline();
            if (style.punctuation().modern() || underlined) {
                var metrics = atom.glyph() != null ? atom.glyph() : fonts.glyph(' ', graphicStyle);
                if (style.punctuation().modern())
                    pictureMinimum = Math.max(pictureMinimum, graphicStyle.size() * (metrics.ascent() + metrics.descent()));
                // 行内图上的下划线同文字一样占用本字号的下伸部。段落标记和浮图不改变这条基线。
                if (underlined)
                    pictureBelow = Math.max(pictureBelow, graphicStyle.size() * metrics.descent() - graphicStyle.position());
            }
        }
    }

    Result finish(ParagraphStyle leadingStyle, TextStyle endMark, int lastTab, List<Atom> row) throws IOException {
        // 图间的空格以及某些编辑器生成的零字号尾空格不产生额外的文字下伸部。
        boolean hasText = textMetrics.ascent() > 0 || textMetrics.descent() > 0;
        float picture = Math.max(objectTop, drawingTop);
        float objectHeight = picture + pictureBelow;
        boolean hasPicture = objectHeight > 0;
        boolean minimum = leadingStyle.rule().equals("atLeast");
        // 最小行距只为文字保留字面高度，纯图行取图框与指定行距的较大值。
        // 例如表单签字线高 1.5 磅，同行的制表符和空格不会把它撑到 10 磅正文的行高。
        if (minimum) pictureMinimum = 0;
        if (!hasText && pictureMinimum == 0 && (!hasPicture || !minimum && endMark != null)) {
            boolean before = hasPicture && !style.punctuation().modern() && pictureSpace != null
                    && pictureSpace.textStyle() != null && leadingStyle.rule().equals("auto");
            // 只有空格的自动折行取最后一个空格的字高，手动换行和段尾仍使用各自的标记。
            var mark = before ? pictureSpace.textStyle() : endMark == null ? p.base() : endMark;
            // 空白自动折行末的制表符保留在行内，按它的字号计高。硬换行、段末和纯图行有各自的标记。
            if (!hasPicture && endMark == null && lastTab >= markerEnd && row.get(lastTab).item() instanceof Text tab) {
                mark = tab.style();
            }
            textSize = mark.size();
            var metrics = before && pictureSpace.glyph() != null ? pictureSpace.glyph() : fonts.glyph(' ', mark);
            if (hasPicture) pictureMinimum = mark.size() * (metrics.ascent() + metrics.descent());
            else textMetrics.glyph(mark, metrics.ascent(), metrics.descent(),
                    PdfText.baselineOffset(metrics, alignment, mark), 0);
        }
        float ascent = textMetrics.ascent(), descent = textMetrics.descent();
        float markerRise = 0, labelAbove = markerAscent;
        if (markerAscent > 0 && !hasPicture && leadingStyle.grid() == 0 && leadingStyle.rule().equals("auto")) {
            if (!hasText) {
                // 空项目按编号和段落标记中较高的升部计算倍数行距，下伸部仍取段落标记。
                ascent = Math.max(ascent, markerAscent);
                markerAscent = 0;
            } else if (leadingStyle.line() < 1) {
                // 有正文时只压缩文字行高，编号超过正文升部的部分保留原高。
                markerRise = Math.max(0, markerAscent - ascent);
                markerAscent = 0;
            }
        }
        picture = Math.max(picture, markerAscent);
        float natural = Math.max(ascent + descent, pictureMinimum);
        // 只有行内图的行以所在文字的行框为下限。小图靠下，额外高度补在图像上方。
        if (!hasText && hasPicture) ascent = Math.max(0, pictureMinimum - pictureBelow);
        else if (hasPicture && style.punctuation().modern() && leadingStyle.grid() == 0 && leadingStyle.rule().equals("auto")) {
            // 新版图文混排保留下伸部，行内图字号高于正文时多出的空间补在基线上方。
            ascent = Math.max(ascent, pictureMinimum - Math.max(descent, pictureBelow));
        }
        boolean exact = leadingStyle.rule().equals("exact");
        boolean grid = leadingStyle.grid() > 0 && !exact;
        float textHeight = grid ? Math.max(natural, textSize) : natural;
        // 倍数行距只乘原字高。纯空行按段落标记移动后的整个行框计算。
        float overhang = hasText && !grid && leadingStyle.rule().equals("auto")
                ? textMetrics.excess(textHeight, pictureMinimum) : 0;
        float lineHeight = leadingStyle.lineHeight(textHeight - overhang) + overhang;
        // 多倍行距的增量在图文混排时也要保留。先比较图片和文字在基线以下的高度，再加留白。
        float extraHeight = (hasPicture || markerAscent > 0) && leadingStyle.rule().equals("auto")
                ? Math.max(0, lineHeight - natural) : 0;
        // 压缩行距时下伸部仍按指定倍数缩放，升降移出原行框的高度不参与压缩。
        float textBaseline = lineHeight >= natural ? ascent : overhang > 0
                ? lineHeight - descent * leadingStyle.line() : lineHeight * ascent / natural;
        float reduction = natural - lineHeight;
        boolean compact = inline && reduction > 0 && leadingStyle.rule().equals("auto") && !grid
                && !writing.vertical() && alignment == RunAlignment.BASELINE;
        // 图文混排压缩文字，实物仍按各自的物理边界占高。普通编号保留原基线。
        boolean mixed = compact && hasText && (markerEnd == 0 || p.marker().picture() != null);
        float up = Math.max(picture, mixed ? textBaseline : ascent);
        float down = Math.max(pictureBelow, mixed ? lineHeight - textBaseline : descent);
        // 只有图片超出压缩文字升部的部分可以借用段前留白，不能冲抵编号或公式的高度。
        float protectedTop = Math.max(textBaseline, Math.max(objectTop, markerAscent));
        float share = mixed ? Math.max(0, Math.min(ascent - textBaseline, drawingTop - protectedTop)) : 0;
        // 单幅行内图的自动行距按文字行高缩紧。基线随行底上移，图片本身不缩放。
        if (compact && !hasText && markerEnd == 0 && row.size() == 1
                && Lists.first(row).content() instanceof InlineDrawing drawing && drawing.fitsAbove(up - reduction)) {
            up -= reduction;
            picture = up;
        }
        float inkHeight = up + down;
        // 仅行内图时按完整 twip 对齐网格。EMU 余数不应让 288.035 磅的画布多占一格。
        float gridExtent = hasPicture && !hasText && grid ? (float) Math.floor(inkHeight * 20 + .0001) / 20 : inkHeight;
        float baseHeight = exact || (!hasPicture && markerAscent == 0) ? lineHeight + markerRise
                : Math.max(grid ? leadingStyle.snap(gridExtent) : inkHeight + extraHeight, lineHeight);
        // 着重号借用行距已有的留白。容不下时在网格计算后补足标记带，固定行距不变。
        float markHeight = markAbove + markBelow;
        boolean expandMarks = !exact && markHeight > 0 && baseHeight < natural + markHeight;
        float h = baseHeight + (expandMarks ? markHeight : 0);
        float below = 0;
        float added = minimum && grid ? Math.max(0, baseHeight - leadingStyle.snap(Math.max(textHeight, inkHeight))) : 0;
        if (leadingStyle.rule().equals("auto") || grid && minimum) {
            // 页底只需在基线下保留字面。最小行距超出网格的增量全部在字面上方。
            float spare = Math.max(0, baseHeight - added - Math.max(natural, inkHeight));
            below = grid ? gridHeight(spare / 2) : spare;
        }
        // 竖排以字面中心对齐；未启用 spaceForUL 的固定行距仍沿用横排的 4/5 位置。
        boolean upright = writing.vertical() && writing.turnEastAsian();
        float fixed = upright ? (style.spaceForUnderline() ? .5f : .8f) * h + .36f * textSize : style.fixedOrigin(h);
        float origin = exact ? fixed : grid ? (baseHeight + added + up - down) / 2
                + (expandMarks ? markAbove : -markBelow)
                : Math.max(picture, minimum ? lineHeight - down : textBaseline + markerRise) + markAbove;
        return new Result(h, origin, below, share, labelAbove, markerDescent, objectHeight, exact, grid, upright);
    }
}

package org.docplum.docx.internal.typography.breaking;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.typography.breaking.WordSpacing.Measured;

/**
 * 一段可调整字距的容量。选断点时逐字累积，定稿时用同一规则重放实际接纳的区间。
 * 重放允许换行插入的连字符、裁掉的空白和真正段尾改变容量，不继承已退回字符的压缩量。
 */
public final class LineCompression {
    private final ParagraphStyle style;
    private float total, automatic, marks, blanks;
    private boolean blanksFirst;

    public LineCompression(ParagraphStyle style) {
        this.style = style;
    }

    public float total() { return total; }
    public float automatic() { return automatic; }
    // 断词时全角空格按字位参与标点判断。定稿分配压缩量时它和其他空格共用倍率。
    public float marks() { return marks; }

    public boolean fitsAsWideText(Measured end) {
        return WordSpacing.fitsAsWideText(style, end, marks);
    }

    // 已补到半格的尾空格只占自然字宽。整段定稿时按实际接纳的标点容量重放。
    public float endPadding(Measured end) {
        return style.punctuation().modern() && fitsAsWideText(end) ? WordSpacing.balancePadding(end) : 0;
    }

    public float append(Measured left, Measured right, float gap, boolean paragraphEnd) {
        if (right.tab()) {
            total = automatic = marks = blanks = 0;
            blanksFirst = false;
            return 0;
        }
        automatic += gap;
        float amount = WordSpacing.compressible(style, left, right, paragraphEnd);
        total += amount;
        // 半格填写位本身不可压缩，紧随的开标点贡献的是标点余量。
        boolean balanced = WordSpacing.balancedBlank(left);
        if (!left.wordSpace() || balanced) marks += amount;
        if (left.space() && !balanced && amount > 0) {
            blanks += amount;
            // 括号自身也可能贡献余量。只有实际允许收紧的空格享有优先权。
            blanksFirst |= style.punctuation().squeezeWideSpace()
                    && (left.code() == 0x3000 || WordSpacing.chineseSpace(style))
                    || WordSpacing.legacyChineseLeft(style) && left.item() instanceof Text t && !t.halfSpaces();
        }
        return amount;
    }

    // 空格在当前行提供四分之一进宽的压缩量。回到上一个断点时，裁掉的尾空格不能参与比较。
    float wordSpaceShrink(float trailing) {
        return total - marks - trailing / 4;
    }

    private float autoRoom() {
        return WordSpacing.adjustAutoGaps(style) ? automatic / 2 : 0;
    }

    public float allowance(Measured atBreak, float trailing) {
        return WordSpacing.wordAllowance(style, atBreak, total, trailing) + autoRoom();
    }

    public float available() { return total + autoRoom(); }

    /** 悬挂和行尾留白已处理。先按实测字距分摊，再使用中西文自动间距。 */
    public Adjustment distribute(float excess) {
        if (excess <= 0) return Adjustment.NONE;
        float punctuation = 0, space = 0, scale = 1;
        if (total > 0) {
            if (blanksFirst) {
                space = Math.min(excess / blanks, 1);
                if (total > blanks) punctuation = Numbers.clamp((excess - blanks) / (total - blanks), 0, 1);
            } else {
                space = punctuation = Math.min(excess / total, 1);
            }
        }
        if (autoRoom() > 0) scale -= Numbers.clamp((excess - total) / automatic, 0, .5f);
        return new Adjustment(punctuation, space, scale);
    }

    public float width(float measured, Adjustment used) {
        measured -= total * used.punctuation + blanks * (used.space - used.punctuation);
        return measured - automatic * (1 - used.autoScale);
    }

    public record Adjustment(float punctuation, float space, float autoScale) {
        public static final Adjustment NONE = new Adjustment(0, 0, 1);

        // 文字起笔、段内分组和空白的底纹或下划线使用同一个实际扣减量。
        public float reduction(Measured left, float capacity) {
            float factor = left.space() && !WordSpacing.balancedBlank(left) ? space : punctuation;
            return factor * capacity;
        }
    }
}

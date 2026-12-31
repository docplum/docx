package org.docplum.docx.internal.typography.breaking;

import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.typography.breaking.WordSpacing.Measured;

import static org.docplum.docx.internal.typography.breaking.WordSpacing.balancePadding;

/**
 * 逐边界统计可伸展的字距。断行保存候选位置的权重，定稿按实际保留的字簇分配余量。
 * 断点前的词间空格和东亚文字到空格的边界各计一次，西文词内不凭字符数增加字距。
 */
public final class LineExpansion {
    // Word 同文异宽试排中，词间空格与四分之一字的中西文自动间距拉伸权重相同。
    static final int SPACE_WEIGHT = 16;
    private final ParagraphStyle style;
    private int spaces, priority, ordinary;
    private float wordWidth, interwordWidth;
    private boolean padded, fixedSpaces, afterAsian;

    public LineExpansion(ParagraphStyle style) {
        this.style = style;
    }

    void reset() {
        spaces = priority = ordinary = 0;
        wordWidth = interwordWidth = 0;
        padded = fixedSpaces = afterAsian = false;
    }

    /** 记录一处边界，返回是否按东亚普通字距处理空格的一侧。 */
    public boolean append(Measured left, Measured right, boolean expandable) {
        boolean fixed = balancePadding(left) > 0;
        // 平衡宽度时，夹在两个东亚字位间的半格两边同权。词间或连续空格仍优先拉伸。
        boolean halfCell = expandable && afterAsian && WordSpacing.balancedBlank(left)
                && right.eastAsianBreak() && !right.koreanWord();
        afterAsian = left.eastAsianBreak() && !left.koreanWord();
        if (expandable) {
            if (left.wordSpace()) spaces++;
            if (fixed) {
                if (!padded && !right.wordSpace()) ordinary++;
            } else if (left.wordSpace() && !halfCell) {
                priority++;
                wordWidth += left.width();
            } else ordinary++;
            fixedSpaces |= fixed;
        }
        // 后面出现正文后，空格才是词间距。连续空白内的候选断点仍能取得上一段已闭合的进宽。
        if (!right.space()) interwordWidth = wordWidth;
        padded = fixed;
        // 分散对齐已按视觉字簇或词给出完整的边界集，不能重新放开按词规则排除的空格前侧。
        boolean boundary = !expandable && !distributed(style) && right.wordSpace() && !left.wordSpace()
                && left.eastAsianBreak() && !left.koreanWord() && !right.koreanWord();
        if (boundary) ordinary++;
        return boundary || halfCell;
    }

    int spaces() { return spaces; }
    int ordinary() { return ordinary; }
    float interwordWidth() { return interwordWidth; }
    public float wordWidth() { return wordWidth; }

    public static boolean distributed(ParagraphStyle style) {
        return !style.rtl() && style.align().equals("distribute");
    }

    // 有自动间隔时先伸缩中西文间距，纯西文仍按词排。
    public boolean weighted(boolean asian, float automatic) {
        var p = style.punctuation();
        return spaces > 0 && asian && !fixedSpaces && automatic == 0
                && p.modern() && p.squeezeStops() && (style.align().equals("both") || distributed(style));
    }

    public record Spacing(float ordinary, float space) {}

    /**
     * 词间空格已先分得 preferred。普通字距追上其单位权重后，两者再平分余量。
     * 分别求只有普通边界和全部边界参与的解，取先满足宽度约束的一项。
     */
    public Spacing distribute(float remaining, float preferred) {
        if (priority == 0) return new Spacing(remaining / ordinary, 0);
        float shared = (remaining + preferred / SPACE_WEIGHT) / (ordinary + priority);
        float gap = ordinary == 0 ? 0 : Math.min(remaining / ordinary, shared);
        return new Spacing(gap, Math.max(0, remaining - gap * ordinary) / priority);
    }
}

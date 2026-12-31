package org.docplum.docx.internal.model;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Model.Border;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.typography.eastasia.EastAsianCharacters;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import java.util.ArrayList;
import java.util.List;

/** 一组连续的 w:fitText、纵横混排或双行合一文字。保留文字顺序和各段自己的字体及链接。 */
public record EastAsianText(List<Text> first, List<Text> second, float width, String brackets,
                            ParagraphStyle paragraph, boolean vertical) implements Inline {
    @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }

    @Override public TextStyle style() { return Lists.first(first).style(); }

    // 同一 fitText 的相邻文字共用一个排版框。中途切换字距或颜色不会截断起始文字的外框。
    @Override public Border runBorder() { return width > 0 ? Lists.first(first).runBorder() : Border.NONE; }

    // 部分 Word 文档把均匀分散的结果存为逐段字距，尾字常有单独的修正量。
    // 仅当全角字的总宽与 fitText 相符（每字允许半个字距刻度的舍入）时保留这些位置。
    // 明确的总宽已经包含网格增量，不能再逐字叠加网格。
    public List<Text> spaced() {
        if (width <= 0) return List.of();
        float natural = 0, tracking = 0;
        int count = 0;
        for (var run : first) {
            var value = run.value();
            for (int i = 0; i < value.length();) {
                int cp = value.codePointAt(i);
                i += Character.charCount(cp);
                if (UnicodeLayout.variationSelector(cp)) continue;
                if (!EastAsianCharacters.fullWidth(run.style(), cp)) return List.of();
                count++;
                natural += run.style().advance(1);
                tracking += run.style().tracking();
            }
        }
        float scale = Math.abs(width - natural - 2 * tracking) < Math.abs(width - natural - tracking) ? 2 : 1;
        // 缩窄字面后原有的正字距可能已经过大。全半角平衡时，全角字距的最小增量为两 twip。
        // 若连每个字间一个增量都放不下，保留缩放后的字面，把余量留在组末，不能改用单倍字距。
        if (paragraph.punctuation().balanceSpaces() && width >= natural && width - natural < (count - 1) / 10f
                && natural + 2 * tracking - width > count / 20f + .001f
                && first.stream().allMatch(t -> t.style().scaleX() < 1)) scale = 0;
        else if (Math.abs(width - natural - scale * tracking) > count * scale / 40 + .001f) return List.of();
        var adjusted = new ArrayList<Text>();
        for (var run : first) {
            var style = run.style();
            adjusted.add(new Text(run.value(), style.fitted(1).withTracking(style.tracking() * scale), run.link()));
        }
        return adjusted;
    }
}

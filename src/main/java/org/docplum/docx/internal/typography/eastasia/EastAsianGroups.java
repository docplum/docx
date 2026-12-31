package org.docplum.docx.internal.typography.eastasia;

import org.docplum.docx.internal.model.EastAsianText;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.LineLimits;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 收集行内东亚属性并按域展开后的文字划分合并范围。 */
public final class EastAsianGroups {
    private EastAsianGroups() {}

    public record Format(int id, float width, String brackets, boolean vertical) {}

    // 合并必须晚于域结果的解析，避免在原始列表上增删元素而改变表单和域的起止位置。
    public static List<Inline> group(List<Inline> items, Map<Text, Format> formats, ParagraphStyle paragraph,
                                     UnicodeLayout unicode) {
        var out = new ArrayList<Inline>();
        for (int i = 0; i < items.size();) {
            var item = items.get(i++);
            var format = formats.get(item);
            if (format == null) {
                out.add(item);
                continue;
            }
            var runs = new ArrayList<Text>();
            runs.add((Text) item);
            while (i < items.size() && format.equals(formats.get(items.get(i)))) {
                runs.add((Text) items.get(i++));
            }
            if (format.width() > 0 || format.vertical()) {
                out.add(new EastAsianText(List.copyOf(runs), List.of(), format.width(), "", paragraph, format.vertical()));
            } else {
                out.add(combine(runs, format.brackets(), paragraph, unicode));
            }
        }
        return out;
    }

    // 合并一个域展开后的连续区间，再按字素确定可用切点。原始 run 不能作为断点，
    // 例如假名与浊点可以位于两个颜色或链接不同的 run。
    private static EastAsianText combine(List<Text> runs, String brackets, ParagraphStyle paragraph,
                                         UnicodeLayout unicode) {
        var text = new StringBuilder();
        for (var run : runs) text.append(run.value());
        String value = text.toString();
        int[] edges = unicode.characters(value);
        record Cut(int run, int offset, float middle) {}
        var cuts = new ArrayList<Cut>();
        float total = 0;
        int previous = -1, index = 0, base = 0;
        for (int i = 0; i + 1 < edges.length; i++) {
            while (edges[i] >= base + runs.get(index).value().length()) base += runs.get(index++).value().length();
            var run = runs.get(index);
            int cp = value.codePointAt(edges[i]);
            float gap = gap(paragraph, run, previous, cp);
            if (previous >= 0 && (previous >= 0x2e80 || cp >= 0x2e80
                    || Character.isSpaceChar(previous) || paragraph.punctuation().breakWords())
                    && (!paragraph.punctuation().kinsoku()
                    || LineLimits.OPEN.indexOf(previous) < 0 && LineLimits.CLOSE.indexOf(cp) < 0)) {
                cuts.add(new Cut(index, edges[i] - base, 2 * total + gap));
            }
            total += advance(run, cp) + gap;
            previous = cp;
        }
        // 两行尽量等宽，等距时上行优先多一个字。
        float best = Float.POSITIVE_INFINITY;
        int split = -1, offset = 0;
        for (var cut : cuts) {
            float distance = Math.abs(cut.middle() - total);
            if (distance > best) continue;
            best = distance;
            split = cut.run();
            offset = cut.offset();
        }
        if (split < 0) return new EastAsianText(List.copyOf(runs), List.of(), 0, brackets, paragraph, false);
        var upper = new ArrayList<>(runs.subList(0, split));
        var lower = new ArrayList<Text>();
        var part = runs.get(split);
        if (offset > 0) upper.add(new Text(part.value().substring(0, offset), part.style(), part.link()));
        lower.add(new Text(part.value().substring(offset), part.style(), part.link()));
        lower.addAll(runs.subList(split + 1, runs.size()));
        return new EastAsianText(List.copyOf(upper), List.copyOf(lower), 0, brackets, paragraph, false);
    }

    private static float gap(ParagraphStyle paragraph, Text run, int left, int right) {
        return paragraph.spaceBetween(left, right) ? run.style().fontSize() / 4 : 0;
    }

    private static float advance(Text run, int cp) {
        return run.style().advance(run.style().fonts().eastAsian(cp) ? 1 : .5f);
    }
}

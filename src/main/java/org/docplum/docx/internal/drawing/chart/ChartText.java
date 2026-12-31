package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.geometry.TextEstimate;
import org.docplum.docx.internal.model.Chart;
import org.docplum.docx.internal.model.Chart.Align;
import org.docplum.docx.internal.model.Chart.Label;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.text.ParagraphStyle.CharGrid;
import org.docplum.docx.internal.model.text.RunFonts;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.ooxml.DrawingText;
import org.docplum.docx.internal.ooxml.styles.Styles;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import org.w3c.dom.Element;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 图表使用容器自己的选行规则。预布局估算进宽，最终排版使用实际字面的度量。 */
public final class ChartText {
    private final UnicodeLayout unicode;
    private final Chart.Metrics metrics;

    ChartText(UnicodeLayout unicode, Chart.Metrics metrics) {
        this.unicode = unicode;
        this.metrics = metrics;
    }

    static float textSize(Element node, float fallback) {
        return Numbers.clamp(number(attr(find(node, "defRPr"), "sz"), Math.round(fallback * 100)) / 100f, 1, 400);
    }

    float width(String value, TextStyle style) {
        if (value.isEmpty()) return 0;
        if (metrics == null) return TextEstimate.width(unicode, value, style);
        try {
            return metrics.width(value, style);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    // 字素不可拆。每次量取完整候选，保留相邻字形的连写、字偶距和字距。倍增试探后缩小区间，
    // 避免长串逐字扩展。第一个词已经过宽时留给文字框压缩，不能把一整段无进展地回排。
    private int fit(String text, TextStyle style, float limit, int[] ends, int start, boolean nbsp) {
        return fit(text, style, limit, ends, start, nbsp, "");
    }

    private int fit(String text, TextStyle style, float limit, int[] ends, int start, boolean nbsp, String suffix) {
        int lo = start + 1, hi = ends.length;
        for (long jump = 2; jump < ends.length - start; jump *= 2) {
            int next = start + (int) jump;
            if (width(row(text, ends[start], ends[next], nbsp) + suffix, style) > limit) {
                hi = next;
                break;
            }
            lo = next;
        }
        while (hi - lo > 1) {
            int next = lo + (hi - lo) / 2;
            if (width(row(text, ends[start], ends[next], nbsp) + suffix, style) > limit) hi = next;
            else lo = next;
        }
        return lo;
    }

    private static String row(String text, int start, int end, boolean nbsp) {
        while (end > start) {
            int c = text.codePointBefore(end);
            if (!Character.isWhitespace(c) && !(nbsp && c == '\u00a0')) break;
            end -= Character.charCount(c);
        }
        return text.substring(start, end);
    }

    List<String> wrap(String text, TextStyle style, float limit) {
        return wrap(text, style, limit, false);
    }

    List<String> wrap(String text, TextStyle style, float limit, boolean date) {
        return wrap(text, style, limit, date, false);
    }

    List<String> heading(String value, TextStyle style, Element title, float limit, float width, float height,
                         float pitch, boolean allowWrap) {
        var paragraphs = explicitLines(value);
        if (!allowWrap || "none".equals(attr(find(title, "bodyPr"), "wrap"))) return paragraphs;
        var lines = new ArrayList<String>();
        for (var p : paragraphs) lines.addAll(wrap(p, style, Math.min(limit, width * .8f)));
        return lines.size() * pitch <= height * .4f ? lines : paragraphs;
    }

    float pitch(String value, TextStyle style) {
        if (metrics == null) return style.size() * 1.2f;
        try {
            return metrics.pitch(value, style);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    // 富文本末尾的空段也占一行，缓存项末尾的分隔符只结束当前行。
    static List<String> explicitLines(String value) {
        return List.of(value.split("\\R", -1));
    }

    static List<String> cachedLines(String value) {
        return value.indexOf('\n') < 0 && value.indexOf('\r') < 0 ? List.of(value) : value.lines().toList();
    }

    // 一个标签只有一个锚点和外框，排斥区、手动位移及最终绘制共用实际分行和进宽。
    record LabelLines(List<String> lines, float width, float pitch) {
        float extra() { return (lines.size() - 1) * pitch; }

        void draw(List<Model.VectorMark> marks, float x, float y, TextStyle style, Align align, float angle) {
            if (lines.size() == 1) {
                marks.add(new Label(Lists.first(lines), x, y, style, align, angle, 0));
                return;
            }
            float center = switch (align) { case START -> width / 2; case END -> -width / 2; case MIDDLE -> 0; };
            float cos = (float) Math.cos(Math.toRadians(angle)), sin = (float) Math.sin(Math.toRadians(angle));
            float shift = -extra() / 2;
            for (var line : lines) {
                if (!line.isBlank()) marks.add(new Label(line, x + center * cos - shift * sin,
                        y + center * sin + shift * cos, style, Align.MIDDLE, angle, 0));
                shift += pitch;
            }
        }
    }

    LabelLines labelLines(String value, TextStyle style) {
        var lines = explicitLines(value);
        float longest = 0, step = 0;
        for (var line : lines) {
            longest = Math.max(longest, width(line, style));
            // 空行仍占一行，但没有字形，不能用它的回退行高撑大整组标签。
            if (lines.size() > 1 && !line.isBlank()) step = Math.max(step, pitch(line, style));
        }
        return new LabelLines(lines, longest, step);
    }

    // 数据表和图例独立换行。先在词边界折行，整词仍过宽时才沿字素拆分。
    List<String> cellLines(String value, TextStyle style, float limit, boolean dates, boolean wrap) {
        var lines = new ArrayList<String>();
        for (var part : cachedLines(value)) {
            for (var line : wrap ? wrap(part, style, limit, dates) : List.of(part)) {
                // 日期项只在分隔符处分行，避免把年份、数字和含句点的缩写切成零散几列。
                if (!wrap || dates || limit <= 0 || width(line, style) <= limit) {
                    lines.add(line);
                    continue;
                }
                var chars = unicode.characters(line);
                for (int i = 0; i + 1 < chars.length;) {
                    int end = fit(line, style, limit, chars, i, false);
                    lines.add(line.substring(chars[i], chars[end]));
                    i = end;
                }
            }
        }
        return lines;
    }

    List<String> categoryWords(String text, TextStyle style, float limit) {
        var lines = new ArrayList<String>();
        for (var part : cachedLines(text)) lines.addAll(words(part, style, limit));
        return lines;
    }

    private List<String> words(String text, TextStyle style, float limit) {
        var lines = wrap(text, style, limit);
        // Word 的分类标签允许在不换行空格处分词。只在通常的断行候选不够时启用，
        // 且仅删去用作切点的字符，保留行内的不换行空格。数据、图例及正文不使用这条规则。
        if (text.indexOf('\u00a0') >= 0 && lines.stream().anyMatch(line -> width(line, style) > limit)) {
            return wrap(text, style, limit, false, true);
        }
        return lines;
    }

    // 和普通分类名共用候选边界。只在首词过长时按字素取前缀，省略号一起测量。
    String abbreviate(String text, TextStyle style, float limit) {
        if (limit <= 0 || text.isBlank() || width(row(text, 0, text.length(), true), style) <= limit) return text;
        int[] chars = unicode.characters(text);
        int[] words = wordEnds(text, chars, false, true);
        int end = words[fit(text, style, limit, words, 0, true, "…")];
        String prefix = row(text, 0, end, true);
        if (prefix.isEmpty() || width(prefix + "…", style) > limit) {
            end = chars[fit(text, style, limit, chars, 0, true, "…")];
            prefix = row(text, 0, end, true);
        }
        // 连首个字素和省略号都放不下时，保留原有缩放，避免只剩下省略号。
        return prefix.isEmpty() || width(prefix + "…", style) > limit ? text : prefix + "…";
    }

    private int[] wordEnds(String text, int[] chars, boolean date, boolean nbsp) {
        var breaks = unicode.lines(nbsp ? text.replace('\u00a0', ' ') : text);
        return Arrays.stream(chars).filter(end -> {
            if (end > 1 && end < text.length()) {
                int next = text.codePointAt(end);
                // 图表数据表允许在日期分隔符后折行，缩略词内部的句点则不切开前后字母。
                if (date && text.charAt(end - 1) == '-' && Character.isDigit(next)) return true;
                if (text.charAt(end - 1) == '.' && Character.isLetter(next)
                        && Character.isLetter(text.codePointBefore(end - 1))) return false;
            }
            return Arrays.binarySearch(breaks, end) >= 0;
        }).toArray();
    }

    private List<String> wrap(String text, TextStyle style, float limit, boolean date, boolean nbsp) {
        if (limit <= 0 || width(text, style) <= limit) return List.of(text);
        var lines = new ArrayList<String>();
        var ends = wordEnds(text, unicode.characters(text), date, nbsp);
        for (int start = 0; start + 1 < ends.length;) {
            int end = fit(text, style, limit, ends, start, nbsp);
            lines.add(end + 1 == ends.length ? text.substring(ends[start]) : row(text, ends[start], ends[end], nbsp));
            start = end;
        }
        return lines;
    }

    List<String> categoryLines(String text, TextStyle style, float limit, boolean wrap) {
        float width = width(text, style);
        if (!wrap || width <= limit) return List.of(text);
        // 最多折成两行。两行都放不下时平分，避免只压缩第二行。
        var chars = unicode.characters(text);
        int split = chars[fit(text, style, Math.max(limit, width / 2), chars, 0, false)];
        return split == text.length() ? List.of(text) : List.of(text.substring(0, split), text.substring(split));
    }

    record CategoryColumn(List<List<String>> rows, float width, float pitch) {}

    // 横条图的分类轴先分行，再按实际最长行占宽。正式绘制复用相同的分行及行距。
    CategoryColumn column(List<String> categories, TextStyle style, float budget, float slot, boolean wrap) {
        float pitch = style.size() * 1.22f;
        float longest = 0;
        var rows = new ArrayList<List<String>>(categories.size());
        for (var text : categories) {
            var explicit = cachedLines(text);
            var lines = explicit;
            if (wrap && (explicit.size() + 1) * pitch <= slot && budget > 0) {
                var soft = new ArrayList<String>();
                for (var part : explicit) {
                    var split = wrap(part, style, budget);
                    soft.addAll(split.size() == 1 ? categoryLines(part, style, budget, true) : split);
                }
                if (soft.size() * pitch <= slot) lines = soft;
            }
            for (var line : lines) longest = Math.max(longest, width(line, style));
            rows.add(lines);
        }
        return new CategoryColumn(rows, Math.min(longest, budget), pitch);
    }

    static TextStyle textStyle(RunFonts fonts, float pt, String color) {
        return new TextStyle(fonts, pt, color, CellFill.NONE, false, false, TextStyle.Decoration.NONE, "baseline",
                0, 0, 0, CharGrid.NONE, false, false, TextStyle.Capitals.NORMAL, 1);
    }

    private static float offset(Element corner, String axis, float length) {
        var node = child(corner, axis);
        return node == null ? -1 : (float) ChartData.numeric(node.getTextContent(), -1) * length;
    }

    // chartUserShapes 的文字框以整图为参照。图表 Label 只有一种字形样式，沿用各段首个文字游程。
    record Note(String text, float x, TextStyle style, Align align) {}
    record Annotation(float y, float width, List<Note> notes) {}

    static List<Annotation> annotations(Styles styles, Styles.DrawingTheme theme, Element shapes, float w, float h) {
        var result = new ArrayList<Annotation>();
        for (var anchor : children(shapes)) {
            if ("relSizeAnchor".equals(anchor.getLocalName())) annotation(styles, theme, anchor, w, h, result);
        }
        return List.copyOf(result);
    }

    private static void annotation(Styles styles, Styles.DrawingTheme theme, Element anchor, float width, float height,
                                   List<Annotation> output) {
        var shape = child(anchor, "sp");
        var body = child(shape, "txBody");
        if (body == null || enabled(attr(find(shape, "cNvPr"), "hidden"))) return;
        var from = child(anchor, "from");
        var to = child(anchor, "to");
        float x = offset(from, "x", width), y = offset(from, "y", height);
        float right = offset(to, "x", width), bottom = offset(to, "y", height);
        if (x < 0 || y < 0 || right > width || bottom > height || x >= right || y >= bottom) return;
        var props = child(body, "bodyPr");
        x += number(attr(props, "lIns"), 91440) / 12700f;
        y += number(attr(props, "tIns"), 45720) / 12700f;
        right -= number(attr(props, "rIns"), 91440) / 12700f;
        if (x >= right) return;
        var notes = new ArrayList<Note>();
        var ref = child(child(shape, "style"), "fontRef");
        for (var block : DrawingText.read(body, styles, ref, theme.drawingColor(ref, "000000"), 11, "left")) {
            if (!(block instanceof Paragraph p)) continue;
            var text = new StringBuilder();
            for (var item : p.inlines()) {
                if (item instanceof Model.Text run) text.append(run.value());
                if (item == Model.Break.LINE) text.append('\n');
            }
            var align = switch (p.style().align()) {
                case "right" -> Align.END;
                case "center" -> Align.MIDDLE;
                default -> Align.START;
            };
            float start = align == Align.END ? right : align == Align.MIDDLE ? (x + right) / 2 : x;
            for (var part : text.toString().lines().toList()) {
                notes.add(new Note(part.stripTrailing(), start, p.base(), align));
            }
        }
        if (!notes.isEmpty()) output.add(new Annotation(y, right - x, List.copyOf(notes)));
    }

    List<Label> labels(Annotation box) {
        var labels = new ArrayList<Label>();
        float y = box.y;
        for (var note : box.notes) {
            var style = note.style;
            for (var line : wrap(note.text, style, box.width)) {
                if (!line.isBlank()) labels.add(new Label(line, note.x, y + style.size(), style, note.align, 0, box.width));
                y += 1.2f * style.size();
            }
        }
        return labels;
    }
}

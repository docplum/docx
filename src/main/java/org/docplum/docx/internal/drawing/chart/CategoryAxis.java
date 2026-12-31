package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.model.text.TextStyle;

import org.w3c.dom.Element;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.docplum.docx.internal.drawing.chart.ChartData.numeric;
import static org.docplum.docx.internal.ooxml.Xml.*;

/** 分类轴的方向、间隔和可见性在试排前确定。换行、刻度和数据点共用相同的分类位置。 */
final class CategoryAxis {
    final List<String> names;
    final boolean horizontal, reverse, between, dates, visible, hidden, wrap;
    final String position;
    final double crossing;
    private final int rotation, step;
    private final boolean daily, ellipsize, table, fixedBaseline;
    private final ChartText lettering;
    private final float width;

    CategoryAxis(ChartPlot plot, boolean horizontal, boolean reverse, boolean scatter, boolean table) {
        var data = plot.data;
        this.table = table;
        this.width = plot.width;
        this.lettering = plot.lettering;
        this.horizontal = horizontal;
        this.reverse = reverse;
        fixedBaseline = scatter || data.extended;
        Element axis = data.xAxis;
        var props = child(axis, "txPr");
        var body = child(props, "bodyPr");
        dates = axis != null && "dateAx".equals(axis.getLocalName());
        hidden = data.extended && ChartEx.flag(axis, "hidden", false);
        // 数据表通常替代分类标签。日期轴仍按独立的 delete / tickLblPos 决定是否显示。
        visible = data.extended ? !hidden && child(axis, "tickLabels") != null
                : (!table || dates) && ChartPlot.labels(axis);
        var labels = data.categories.values().stream();
        if (data.kind.equals("boxWhisker")) labels = labels.distinct();
        if (visible && !data.extended && "all".equals(attr(find(props, "defRPr"), "cap"))) {
            labels = labels.map(s -> s.toUpperCase(Locale.ROOT));
        }
        names = labels.toList();
        between = names.size() == 1 || child(data.plot, "dTable") != null
                || !"midCat".equals(val(child(data.yAxis, "crossBetween")));
        position = val(child(axis, "tickLblPos"));
        crossing = fixedBaseline ? 0 : numeric(val(child(axis, "crossesAt")), 0);
        wrap = !"none".equals(attr(body, "wrap"));
        rotation = number(attr(body, "rot"), -60000000);
        step = number(val(child(axis, "tickLblSkip")), 0);
        daily = dates && "days".equals(val(child(axis, "baseTimeUnit")));
        String overflow = attr(body, "vertOverflow");
        ellipsize = wrap && !dates && (overflow.isEmpty() || "ellipsis".equals(overflow));
    }

    float angle() {
        return automatic() ? 0 : Numbers.clamp(rotation / 60000f, -90, 90);
    }

    private boolean automatic() { return rotation == -60000000; }

    // 轴的交点只决定标签和刻度的基线，不能覆盖数据系列自己的零点。
    boolean middle(ChartAxis values) {
        return !horizontal && !fixedBaseline && values.low() < crossing && values.high() > crossing
                && (position.isEmpty() || position.equals("nextTo"));
    }

    boolean below(ChartAxis values) {
        return !horizontal && !fixedBaseline && !middle(values) && !position.equals("high") && visible;
    }

    int intervals() { return between ? names.size() : names.size() - 1; }

    int order(int index) { return reverse ? names.size() - 1 - index : index; }

    // 数据表和三维分层的文字取列中心，刻度取列边界。
    double columnCenter(int index) { return order(index) + .5; }

    float center(ChartArea area, int index) {
        return coordinate(area, (order(index) + (between ? .5f : 0)) / intervals());
    }

    float tick(ChartArea area, float fraction) {
        return coordinate(area, reverse ? 1 - fraction : fraction);
    }

    private float coordinate(ChartArea area, float fraction) {
        return horizontal ? area.y(fraction) : area.x(fraction);
    }

    // 类别标签归属的刻度不动。Word 先试整词折行，仍放不下时转向并为标签预留高度。
    // 显式的 0 度与未指定方向不同，后者在图表的 bodyPr 中还可能写成 -60000000。
    record Labels(int interval, float angle, float extra, float maxWidth,
                  Map<String, List<String>> rows, TextStyle style, Map<String, String> display, float inset) {
        // 交点改变标签的基线与可用空间，不改变分类轴本身的文字样式。
        static Labels single(TextStyle style, float slot) {
            return new Labels(1, 0, 0, slot * .96f, Map.of(), style, Map.of(), 0);
        }

        // 基线朝刻度内缩 0.35 em。旋转后还要为伸出基线的字形留出空间。
        float edgeInset() {
            return .65f * style.size() * (float) Math.abs(Math.sin(Math.toRadians(angle)));
        }

        float limit(float x, float width) {
            if (angle == 0 || Math.abs(angle) == 90) return maxWidth;
            float toEdge = angle < 0 ? x : width - x;
            float room = Math.max(.1f, (toEdge - edgeInset()) / (float) Math.cos(Math.toRadians(angle)));
            return maxWidth > 0 ? Math.min(maxWidth, room) : room;
        }
    }

    record Layout(ChartArea area, Labels labels, List<Map<Integer, String>> groups, float groupHeight) {}

    // 手动绘图区只使用框外净高。自动绘图区按实际行数和分组一次扣除横纵留白。
    Layout layout(ChartArea area, TextStyle style, boolean fixed, float axisWidth, float floor,
                  boolean below, List<Map<Integer, String>> groups, float em) {
        float room = Math.max(0, floor - area.bottom() - style.size() * 1.9f);
        float perGroup = groups.isEmpty() ? 0 : Math.min(em * 1.8f, room / groups.size());
        var labels = below ? measure(area, style, fixed, axisWidth, Math.max(0, room - groups.size() * perGroup))
                : Labels.single(style, area.width() / names.size());
        if (fixed) return new Layout(area, labels, groups, perGroup);
        float bottom = area.bottom() - labels.extra();
        if (!groups.isEmpty()) perGroup = Math.min(em * 1.8f, (bottom - area.top()) * .4f / groups.size());
        var reserved = new ChartArea(area.left() + (labels.angle() < 0 ? labels.inset() : 0), area.top(),
                area.right() - (labels.angle() > 0 ? labels.inset() : 0), bottom - groups.size() * perGroup);
        return new Layout(reserved, labels, groups, perGroup);
    }

    private Labels measure(ChartArea area, TextStyle style, boolean fixed, float axisWidth, float room) {
        float pt = style.size();
        var captions = new HashMap<String, List<String>>();
        float angle = angle();
        int stride = Numbers.clamp(step, 1, names.size());
        float slot = axisWidth / names.size();
        float[] widths = new float[names.size()];
        int rows = 1;
        float longest = 0;
        for (int i = 0; i < names.size(); i += stride) {
            var text = names.get(i);
            var lines = captions.computeIfAbsent(text, ChartText::cachedLines);
            rows = Math.max(rows, lines.size());
            for (var line : lines) widths[i] = Math.max(widths[i], lettering.width(line, style));
            longest = Math.max(longest, widths[i]);
        }
        // 日期与数据表共用一列时，用该列的净宽。独立日期轴仍留刻度标签之间的间隔。
        float padding = dates && table ? 0 : pt * .2f;
        if (angle == 0 && longest + padding > slot * stride) {
            if (!dates && wrap) {
                float allowed = fixed ? room : area.height() * .45f;
                var wrapped = wrappedAxis(area, style, stride, slot * stride, allowed);
                if (wrapped != null) return wrapped;
            }
            if (automatic()) {
                float space = slot * stride;
                if (step <= 0 && space < pt * 1.25f) {
                    stride = Numbers.clamp((int) Math.ceil(pt * 1.25f / slot), 1, names.size());
                    space = slot * stride;
                }
                angle = space < pt * (dates ? 1.8f : 1.55f) ? -90 : -45;
            } else if (step <= 0) {
                int skip = (int) Math.ceil((longest + padding) / slot);
                // 日期轴以天为单位且连续日期太密时，Word 优先标周。
                if (daily && skip > 2 && skip < 7) skip = 7;
                stride = Numbers.clamp(skip, 1, names.size());
            }
        }
        float added = (rows - 1) * pt * 1.22f;
        if (angle == 0) return new Labels(stride, 0, added, slot * stride * .96f, captions, style, Map.of(), 0);
        double radians = Math.toRadians(Math.abs(angle));
        float line = pt * 1.24f;
        double sin = Math.sin(radians), cos = Math.cos(radians);
        boolean ellipsis = ellipsize && Math.abs(angle) < 90;
        // 自动绘图区中，Word 给斜排分类名约一半净高。第一行已经预留，只分配额外高度。
        // 手动绘图区不能再收缩，图表下方的剩余空间才是上限。
        float available = fixed ? room : ellipsis ? Math.max(0, (area.height() - line) / 2)
                : Math.max(0, area.height()) * .4f;
        double offset = (line + added) * cos - line;
        float maxWidth = longest * sin + offset <= available ? 0 : Math.max(.1f, (float) ((available - offset) / sin));
        Map<String, String> display = Map.of();
        if (ellipsis && maxWidth > 0) {
            // 先按高度选定最终文字，再用实际前缀决定图高和两端留白。横向贴边另由 limit 处理。
            display = new HashMap<>();
            longest = 0;
            for (int i = 0; i < names.size(); i += stride) {
                if (widths[i] > maxWidth) {
                    float used = 0;
                    for (var value : captions.get(names.get(i))) {
                        String shown = display.computeIfAbsent(value, s -> lettering.abbreviate(s, style, maxWidth));
                        used = Math.max(used, lettering.width(shown, style));
                    }
                    widths[i] = used;
                }
                longest = Math.max(longest, widths[i]);
            }
        }
        float extra = Numbers.clamp((float) (longest * sin + offset), 0, available);
        var layout = new Labels(stride, angle, extra, maxWidth, captions, style, display, 0);
        if (fixed) return layout;
        // 各标签在正向、反向及居中分类轴上的距离不同。只为实际越界的标签缩入绘图区，
        // 仍超出水平预留的部分由该标签自行缩放，不能令整列或相反一侧的标签缩小。
        float span = area.width(), inset = 0;
        if (span > 0) for (int i = 0; i < widths.length; i += stride) {
            float x = center(area, i);
            float distance = angle < 0 ? x : width - x;
            float movement = (angle < 0 ? area.right() - x : x - area.left()) / span;
            float length = maxWidth > 0 ? Math.min(widths[i], maxWidth) : widths[i];
            float excess = layout.edgeInset() + length * (float) Math.cos(radians) - distance;
            if (movement > 0) inset = Math.max(inset, excess / movement);
        }
        return inset <= 0 ? layout : new Labels(stride, angle, extra, maxWidth, captions, style, display,
                Math.min(inset, span * .3f));
    }

    // 分类槽决定首选断点。若一个整词略宽，可在图框内借用同一行的邻接空白。
    // 量取实际中心距，保留分类文字的间隔。反向轴、跳过刻度及端点轴不假定等于一个槽宽。
    private Labels wrappedAxis(ChartArea area, TextStyle style, int stride, float slot, float room) {
        var captions = new HashMap<String, List<String>>();
        float gap = style.size() * .2f;
        float widest = slot;
        float previousX = 0;
        float[] previous = new float[0];
        int rows = 1;
        for (int i = 0; i < names.size(); i += stride) {
            var label = names.get(i);
            var lines = captions.computeIfAbsent(label, s -> lettering.categoryWords(s, style, slot));
            float x = center(area, i);
            float[] widths = new float[lines.size()];
            for (int j = 0; j < lines.size(); j++) {
                float span = widths[j] = lettering.width(lines.get(j), style);
                if (span > slot + gap || span > slot && span / 2 > Math.min(x, width - x)) return null;
                if (j < previous.length && (span > slot || previous[j] > slot)
                        && (span + previous[j]) / 2 + gap > Math.abs(x - previousX)) return null;
                widest = Math.max(widest, span);
            }
            rows = Math.max(rows, lines.size());
            previous = widths;
            previousX = x;
        }
        float extra = (rows - 1) * style.size() * 1.22f;
        return extra <= room ? new Labels(stride, 0, extra, widest, captions, style, Map.of(), 0) : null;
    }
}

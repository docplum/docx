package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.chart.ChartData.Series;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Capitals;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 标签按原始点索引求值。轴、系列缓存、标签和饼图占比各有自己的数字格式。 */
final class ChartLabels {
    // factor 相对自动位置，edge 指标签框左上角在图幅中的绝对位置。各轴独立继承。
    record Axis(float value, boolean edge, boolean specified) {
        static final Axis AUTO = new Axis(0, false, false);

        Axis with(Element layout, String name) {
            if (layout == null) return this;
            String mode = val(child(layout, name + "Mode"));
            if (!mode.isEmpty() && !mode.equals("factor") && !mode.equals("edge")) return AUTO;
            double v = ChartData.numeric(val(child(layout, name)), Double.NaN);
            if (Math.abs(v) <= 1) return new Axis((float) v, mode.equals("edge"), true);
            return mode.equals("edge") ? AUTO : this;
        }

        float shift(float extent, float start) { return value * extent - (edge ? start : 0); }
    }

    // 文字框边距逐级继承，标记周围的间隔和移入图幅的限位共用同一组值。
    record Body(Insets pad, boolean wrap, Element leaderLines, float angle) {
        static final Body DEFAULT = new Body(new Insets(1.5f, 3, 1.5f, 3), true, null, 0);

        Body with(Element owner) {
            var props = child(owner, "txPr");
            var body = child(props, "bodyPr");
            var lines = child(owner, "leaderLines");
            if (props == null && lines == null) return this;
            var inset = body == null ? pad : new Insets(side(body, "tIns", pad.top()), side(body, "rIns", pad.right()),
                    side(body, "bIns", pad.bottom()), side(body, "lIns", pad.left()));
            String mode = attr(body, "wrap");
            String rotation = attr(body, "rot");
            int raw = number(rotation, 0);
            float degrees = rotation.isEmpty() ? angle : raw == -60000000 ? 0 : Numbers.clamp(raw / 60000f, -90, 90);
            return new Body(inset, mode.isEmpty() ? wrap : !mode.equals("none"), lines == null ? leaderLines : lines, degrees);
        }

        // 每一侧的净空都以文字方向给出。标签在图幅中的外沿相对于旋转后的文字框量取。
        Insets projectedPadding() {
            if (angle == 0) return pad;
            double radians = Math.toRadians(angle);
            float c = (float) Math.cos(radians), s = (float) Math.abs(Math.sin(radians));
            return new Insets(c * pad.top() + s * (angle > 0 ? pad.left() : pad.right()),
                    c * pad.right() + s * (angle > 0 ? pad.top() : pad.bottom()),
                    c * pad.bottom() + s * (angle > 0 ? pad.right() : pad.left()),
                    c * pad.left() + s * (angle > 0 ? pad.bottom() : pad.top()));
        }

        private static float side(Element body, String name, float fallback) {
            return Math.max(0, number(attr(body, name), Math.round(fallback * 12700))) / 12700f;
        }
    }

    // 字号和大小写逐级继承。单点未指定时保留上层设置，cap="none" 显式关闭转换。
    record Appearance(String ink, float size, Capitals caps, Element frame, Axis across, Axis down, Element wedge, Body body) {
        static final Appearance EMPTY = new Appearance("", 0, Capitals.NORMAL, null, Axis.AUTO, Axis.AUTO, null, Body.DEFAULT);

        // 柱形与折线只接受相对于自动位置的平移。
        float x() { return across.edge ? 0 : across.value; }
        float y() { return down.edge ? 0 : down.value; }

        // Word 的普通折线标签以横坐标启用手动位移，显式零和省略不同。
        float lineY() { return across.specified ? y() : 0; }

        TextStyle style(TextStyle base) {
            if (size > 0 && size != base.size()) {
                base = base.scaled(size / base.size()).withTracking(base.tracking());
            }
            return base.withColor(or(ink, base.color())).withCaps(caps);
        }

        Appearance with(ChartData data, Element owner, Element text) {
            var props = child(owner, "txPr");
            String color = data.textColor(props, ink);
            var run = find(props, "defRPr");
            float pt = attr(run, "sz").isEmpty() ? size : ChartText.textSize(props, size);
            var capitals = cap(run, caps);
            var rich = child(text, "rich");
            if (rich != null) {
                var style = richStyle(data, rich, color, capitals);
                color = style.color;
                capitals = style.caps;
            }
            var shape = child(owner, "spPr") == null ? frame : owner;
            var layout = child(child(owner, "layout"), "manualLayout");
            // 图表可以在 c:spPr 保留画笔，在 c15:spPr 定义标注几何。点只覆盖自身指定的部分。
            var preset = child(child(owner, "spPr"), "prstGeom");
            for (var ext : children(child(owner, "extLst"))) {
                var geometry = child(child(ext, "spPr"), "prstGeom");
                if (geometry != null) preset = geometry;
            }
            var area = body.with(owner);
            if (frame == shape && pt == size && capitals == caps && color.equals(ink)
                    && layout == null && preset == null && area == body) return this;
            var callout = preset == null ? wedge : attr(preset, "prst").equals("wedgeRectCallout") ? preset : null;
            return new Appearance(color, pt, capitals, shape, across.with(layout, "x"), down.with(layout, "y"), callout, area);
        }
    }

    private record Spec(boolean deleted, boolean series, boolean category, boolean value, boolean percent,
                        String separator, Element template, ChartNumbers format, String position, boolean leaders, boolean legendKey,
                        Appearance appearance) {
        static final Spec EMPTY = new Spec(false, false, false, false, false, null, null, null, "", false, false, Appearance.EMPTY);

        private static boolean flag(Element owner, String key, boolean fallback) {
            var field = child(owner, key);
            return field == null ? fallback : on(field);
        }

        Spec with(Element owner, ChartData data) {
            if (owner == null) return this;
            var sep = child(owner, "separator");
            var text = child(owner, "tx");
            var fmt = child(owner, "numFmt");
            var numbers = fmt == null ? format : enabled(attr(fmt, "sourceLinked")) ? null
                    : ChartNumbers.parse(attr(fmt, "formatCode"));
            return new Spec(flag(owner, "delete", deleted), flag(owner, "showSerName", series),
                    flag(owner, "showCatName", category), flag(owner, "showVal", value),
                    flag(owner, "showPercent", percent), sep == null ? separator : sep.getTextContent(),
                    text == null ? template : text, numbers, or(val(child(owner, "dLblPos")), position),
                    flag(owner, "showLeaderLines", leaders), flag(owner, "showLegendKey", legendKey),
                    appearance.with(data, owner, text));
        }

        boolean visible() { return !deleted && (series || category || value || percent || template != null); }
    }

    private static Capitals cap(Element props, Capitals inherited) {
        return switch (attr(props, "cap")) {
            case "none" -> Capitals.NORMAL;
            case "all" -> Capitals.ALL;
            case "small" -> Capitals.SMALL;
            default -> inherited;
        };
    }

    private record RichStyle(String color, Capitals caps) {}

    // 一个标签只承载一种样式。颜色和大小写分别判断一致性，混用哪一项就只回退那一项。
    private static RichStyle richStyle(ChartData data, Element rich, String color, Capitals caps) {
        String ink = null;
        Capitals letters = null;
        for (var p : children(rich)) {
            if (!"p".equals(p.getLocalName())) continue;
            String base = data.textColor(child(p, "pPr"), color);
            for (var run : children(p)) {
                // 空文字不参与合并。域即使没有缓存文字，也可能在格式化时产生内容。
                var text = child(run, "t");
                if (!"fld".equals(run.getLocalName()) && (text == null || text.getTextContent().isEmpty())) continue;
                var props = child(run, "rPr");
                String current = data.styles.drawingColor(child(props, "solidFill"), base);
                var mode = cap(props, caps);
                ink = ink == null || ink.equals(current) ? current : color;
                letters = letters == null || letters == mode ? mode : caps;
            }
        }
        return new RichStyle(ink == null ? color : ink, letters == null ? caps : letters);
    }

    private final Series series;
    private final boolean doughnut;
    private final Map<Integer, String> categories;
    private final Spec defaults;
    private final Map<Integer, Spec> overrides = new HashMap<>();
    private final boolean wholeSeries;
    private final double divisor;

    ChartLabels(ChartData data, Series series) {
        this.series = series;
        doughnut = data.kind.equals("doughnutChart");
        categories = data.categories;
        wholeSeries = data.wholePie(series);
        divisor = data.display.divisor();
        var group = child(series.group(), "dLbls");
        var own = child(series.spec(), "dLbls");
        defaults = Spec.EMPTY.with(group, data).with(own, data);
        points(group, data);
        points(own, data);
    }

    private void points(Element labels, ChartData data) {
        for (var point : children(labels)) {
            if (!"dLbl".equals(point.getLocalName())) continue;
            int key = number(val(child(point, "idx")), -1);
            if (key >= 0) overrides.put(key, spec(key).with(point, data));
        }
    }

    private Spec spec(int key) { return overrides.getOrDefault(key, defaults); }
    boolean any() { return defaults.visible() || overrides.values().stream().anyMatch(Spec::visible); }
    String defaultPosition() { return defaults.position; }
    String position(int key) { return spec(key).position; }
    boolean leaders(int key) { return spec(key).leaders; }
    boolean legendKey(int key) { return spec(key).legendKey; }

    // 单点颜色沿用数据标签的原始索引和继承链。没有明示值时由排版位置决定内外文字的默认颜色。
    Appearance defaultAppearance() { return defaults.appearance; }
    Appearance appearance(int key) { return spec(key).appearance; }
    String color(int key, String fallback) { return or(appearance(key).ink, fallback); }

    TextStyle style(int key, TextStyle base) {
        return appearance(key).style(base);
    }

    String text(int key, double value) {
        return text(key, value / divisor, Double.NaN, 0);
    }

    String text(int key, double value, double fraction, int share) {
        var s = spec(key);
        if (!s.visible()) return "";
        // 字段替换后再统一转换。小型大写保留原文，交由度量和绘制共用的字形路径处理。
        return s.appearance.caps.apply(content(s, key, value, fraction, share));
    }

    private String content(Spec s, int key, double value, double fraction, int share) {
        String category = series.categories().getOrDefault(key, categories.getOrDefault(key, ""));
        // 同时显示金额和占比时，百分比格式只控制占比，金额仍按源数据的格式显示。
        boolean percentFormat = s.format != null && s.format.percent() && s.percent && Double.isFinite(fraction);
        String amount = (s.format == null || percentFormat ? series.format(key) : s.format).text(value);
        String ratio = !Double.isFinite(fraction) ? "" : percentFormat ? s.format.text(fraction) : share + "%";
        if (s.template != null) return custom(s.template, series.name(), category, amount, ratio);
        var parts = new ArrayList<String>(4);
        if (s.series && !series.name().isBlank()) parts.add(series.name());
        if (s.category && !category.isBlank()) parts.add(category);
        if (s.value && !amount.isBlank()) parts.add(amount);
        if (s.percent && !ratio.isBlank()) parts.add(ratio);
        boolean separate = s.appearance.wedge != null || doughnut;
        String separator = s.separator != null ? s.separator : separate ? "\n" : ", ";
        return String.join(separator, parts);
    }

    // a:fld 中的 a:t 可能只是本地化的占位提示。仅替换已知字段，普通文字及未知字段的缓存照抄。
    private static String custom(Element tx, String name, String category, String amount, String ratio) {
        var rich = child(tx, "rich");
        if (rich == null) return ChartData.caption(tx);
        var text = new StringBuilder();
        boolean first = true;
        for (var p : children(rich)) {
            if (!"p".equals(p.getLocalName())) continue;
            if (!first) text.append('\n');
            first = false;
            for (var run : children(p)) {
                var t = child(run, "t");
                String cached = t == null ? "" : t.getTextContent();
                if ("fld".equals(run.getLocalName())) {
                    text.append(switch (attr(run, "type").toUpperCase(Locale.ROOT)) {
                        case "VALUE" -> amount;
                        case "CATEGORYNAME" -> category;
                        case "SERIESNAME" -> name;
                        case "PERCENTAGE" -> ratio;
                        default -> cached;
                    });
                } else if ("br".equals(run.getLocalName())) text.append('\n');
                else text.append(cached);
            }
        }
        return text.toString();
    }

    // Word 对完整的单系列正数饼图用最大余数法分摊 100 个百分点。
    // 部分隐藏、自定义文字或显式精度均不参与。扇区角度仍使用未取整的比例。
    Map<Integer, Integer> shares(double total) {
        if (!wholeSeries) return Map.of();
        record Remainder(int key, double fraction) {}
        var remainders = new ArrayList<Remainder>();
        var result = new HashMap<Integer, Integer>();
        int remaining = 100;
        for (var point : series.values().entrySet()) {
            var s = spec(point.getKey());
            if (point.getValue() <= 0 || s.deleted || !s.percent || s.template != null || s.format != null) return Map.of();
            double pct = point.getValue() / total * 100;
            int whole = (int) pct;
            remaining -= whole;
            result.put(point.getKey(), whole);
            remainders.add(new Remainder(point.getKey(), pct - whole));
        }
        remainders.sort(Comparator.comparingDouble(Remainder::fraction).reversed());
        for (int i = 0; i < Math.min(remaining, remainders.size()); i++) {
            result.merge(remainders.get(i).key, 1, Integer::sum);
        }
        return result;
    }
}

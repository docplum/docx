package org.docplum.docx.internal.ooxml;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.geometry.VmlGeometry;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Orientation;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Model.Shadow;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 读取 VML 的样式字符串、尺寸、边距、描边和旋转。 */
public final class VmlProperties {
    private VmlProperties() {}

    // Word 还会把标题、浮雕颜色等写入普通图元的 imagedata。仅有这些属性不表示它是图片。
    static boolean legacyImage(Element owner) {
        var data = child(owner, "imagedata");
        if (data == null) return false;
        return !rel(data, "id").isBlank() || !rel(data, "pict").isBlank() || !attr(data, "src").isBlank()
                || !data.getAttributeNS("urn:schemas-microsoft-com:office:office", "relid").isBlank()
                || "image".equals(owner.getLocalName()) || "75".equals(legacyKind(owner, null));
    }

    static String legacyKind(Element owner, Element type) {
        String kind = type == null ? "" : type.getAttributeNS("urn:schemas-microsoft-com:office:office", "spt");
        if (!kind.isEmpty()) return kind;
        String ref = attr(owner, "type");
        if (ref.startsWith("#")) ref = ref.substring(1);
        return ref.startsWith("_x0000_t") ? ref.substring(8) : "";
    }

    public static float legacySize(Element node, String key) {
        return legacySize(node, key, 0);
    }

    static float legacySize(Element node, String key, float fallback) {
        String value = legacy(node, key);
        return value.isEmpty() ? fallback : styleSize(value, 0);
    }

    // 样式尺寸的裸数按缇处理，不能按 VML 描边、阴影偏移使用的像素换算。
    static float styleSize(String value, float invalid) {
        if (!value.endsWith("px")) return pt(value, invalid);
        float pixels = pt(value.substring(0, value.length() - 2) + "pt", Float.NaN);
        return Float.isFinite(pixels) ? pixels * .75f : invalid;
    }

    public static String legacy(Element node, String key) {
        return legacy(node, key, false);
    }

    private static String legacy(Element node, String key, boolean unique) {
        String found = null;
        for (String value : attr(node, "style").split(";")) {
            var kv = value.split(":", 2);
            if (kv.length != 2 || !key.equals(kv[0].strip())) continue;
            if (found != null) return "";
            found = kv[1].strip();
            if (!unique) break;
        }
        return found == null ? "" : found;
    }

    // 不能从截为零缇的尺寸或降级后缺失的浮动锚点推断原稿明示的零宽行内框。
    static boolean inlineZeroWidth(Element owner) {
        var box = child(owner, "textbox");
        String width = legacy(owner, "width", true);
        return width.matches("[+-]?(?:0+(?:[.]0*)?|[.]0+)(?:[a-z]{2})?") && styleSize(width, Float.NaN) == 0
                && legacy(owner, "position").isEmpty()
                && legacy(owner, "mso-width-percent").isEmpty() && legacy(owner, "mso-width-relative").isEmpty()
                && !"none".equalsIgnoreCase(legacy(owner, "mso-wrap-style"))
                && !"none".equalsIgnoreCase(legacy(box, "mso-wrap-style"));
    }

    static List<Float> legacyLengths(String pattern) {
        if (pattern.isBlank()) return List.of();
        String[] parts = pattern.strip().split("\\s+");
        if (parts.length % 2 != 0) return List.of();
        var result = new ArrayList<Float>();
        for (String part : parts) {
            int units = number(part, 0);
            if (units <= 0) return List.of();
            result.add((float) units);
        }
        return List.copyOf(result);
    }

    static String legacyDash(Element stroke) {
        return switch (attr(stroke, "dashstyle").toLowerCase(java.util.Locale.ROOT)) {
            case "longdash" -> "lgDash";
            case "longdashdot" -> "lgDashDot";
            case "longdashdotdot" -> "lgDashDotDot";
            case "shortdash" -> "sysDash";
            case "shortdot" -> "sysDot";
            case "shortdashdot" -> "sysDashDot";
            case "shortdashdotdot" -> "sysDashDotDot";
            case "dashdot" -> "dashDot";
            case "dash" -> "dash";
            case "dot" -> "dot";
            default -> "";
        };
    }

    static Point legacyPoint(String pair) {
        String[] values = pair.split(",", -1);
        if (values.length != 2) return null;
        float x = legacyLength(values[0].strip(), Float.NaN), y = legacyLength(values[1].strip(), Float.NaN);
        return Float.isFinite(x) && Float.isFinite(y) ? new Point(x, y) : null;
    }

    static float legacyLength(String value, float fallback) {
        if (value.endsWith("px")) value = value.substring(0, value.length() - 2);
        if (!value.isEmpty() && Character.isDigit(value.charAt(value.length() - 1))) {
            float pixels = pt(value + "pt", Float.NaN);
            return Float.isFinite(pixels) ? pixels * .75f : fallback;
        }
        return pt(value, fallback);
    }

    public static String legacyColor(String value) {
        return legacyColor(value, "000000");
    }

    public static String legacyColor(String value, String fallback) {
        String key = value.strip().split("\\s+", 2)[0];
        if (key.startsWith("#")) key = key.substring(1);
        if (key.matches("[0-9a-fA-F]{3}")) key = key.replaceAll("(.)", "$1$1");
        return Styles.presetColor(key, color(key, fallback));
    }

    static boolean disabled(String value) {
        return value.equals("0") || value.equals("false") || value.equals("off") || value.equals("f");
    }

    static Shadow legacyShadow(Element owner, Element type) {
        var spec = child(owner, "shadow");
        var base = child(type, "shadow");
        String on = or(attr(spec, "on"), attr(base, "on")).toLowerCase(java.util.Locale.ROOT);
        if (!on.equals("t") && !enabled(on)) return null;
        String kind = or(attr(spec, "type"), attr(base, "type"));
        // 无变换矩阵的 perspective 与 single 都使用第一组偏移。省略的分量各自缺省为 2pt。
        if (!(kind.isEmpty() || kind.equals("single") || kind.equals("perspective"))
                || !or(attr(spec, "matrix"), attr(base, "matrix")).isBlank()) return null;
        String[] offset = or(attr(spec, "offset"), attr(base, "offset")).split(",", -1);
        if (offset.length > 2) return null;
        float dx = legacyLength(or(offset[0].strip(), "2pt"), Float.NaN);
        float dy = offset.length == 1 ? 2 : legacyLength(or(offset[1].strip(), "2pt"), Float.NaN);
        float opacity = VmlGeometry.opacity(spec, base);
        if (!Float.isFinite(dx) || !Float.isFinite(dy) || opacity == 0) return null;
        String color = legacyColor(or(attr(spec, "color"), attr(base, "color")), "808080");
        return new Shadow(dx, dy, 0, color, opacity, 1, 1, new Point(0, 0));
    }

    static Gradient legacyGradient(Element owner, Element type, String primary, float width, float height) {
        var spec = child(owner, "fill");
        var base = child(type, "fill");
        if (primary.isEmpty() || !"gradient".equals(or(attr(spec, "type"), attr(base, "type")))
                || !or(attr(spec, "colors"), attr(base, "colors")).isEmpty()) return null;
        String secondary = legacyColor(or(attr(spec, "color2"), attr(base, "color2")), "FFFFFF");
        if (primary.equals(secondary)) return null;
        float angle = VmlGeometry.coordinate(or(attr(spec, "angle"), attr(base, "angle")));
        String raw = or(attr(spec, "focus"), attr(base, "focus")).strip();
        float focus = raw.endsWith("%") ? VmlGeometry.coordinate(raw.substring(0, raw.length() - 1)) / 100
                : VmlGeometry.coordinate(raw);
        if (!Float.isFinite(angle) || !Float.isFinite(focus) || Math.abs(focus) > 1) return null;
        // VML 零度为竖向，斜向色带以单位方框为基准，再拉伸到图形宽高。
        if (angle < 0) angle = (angle % 180 + 180) % 180;
        double rad = Math.toRadians(angle % 360);
        double direction = Math.atan2(width * Math.cos(rad), height * Math.sin(rad));
        // 焦点在首尾时为单向，负焦点交换两色。
        if (focus < 0) {
            String swap = primary;
            primary = secondary;
            secondary = swap;
            focus = 1 + focus;
        }
        var stops = new ArrayList<Gradient.Stop>();
        if (focus > 0) ramp(stops, 0, focus, primary, secondary);
        if (focus < 1) ramp(stops, focus, 1, secondary, primary);
        return new Gradient((float) Math.toDegrees(direction), null, List.copyOf(stops));
    }

    // Word 的双色渐变向亮端偏移。用分段色标近似各通道的二次曲线，保留原始端点色。
    private static void ramp(List<Gradient.Stop> stops, float start, float end, String from, String to) {
        if (stops.isEmpty()) stops.add(new Gradient.Stop(start, from, 1));
        int a = Integer.parseInt(from, 16), b = Integer.parseInt(to, 16);
        for (int i = 1; i < 8; i++) {
            float t = i / 8f;
            float position = start + (end - start) * t;
            if (position <= Lists.last(stops).position() || position >= end) continue;
            String color = Styles.rgb(shade(a >> 16, b >> 16, t), shade(a >> 8 & 255, b >> 8 & 255, t),
                    shade(a & 255, b & 255, t));
            stops.add(new Gradient.Stop(position, color, 1));
        }
        stops.add(new Gradient.Stop(end, to, 1));
    }

    private static double shade(int a, int b, double t) {
        double d = a > b ? t : 1 - t;
        return (Math.max(a, b) - Math.abs(b - a) * d * d) / 255;
    }

    static Edge legacyEdge(Element owner) { return legacyEdge(owner, null); }

    static Edge legacyEdge(Element owner, Element type) {
        var stroke = child(owner, "stroke");
        var base = child(type, "stroke");
        String color = legacyColor(or(attr(stroke, "color"), or(attr(owner, "strokecolor"),
                or(attr(base, "color"), attr(type, "strokecolor")))));
        float weight = legacyLength(or(attr(stroke, "weight"), or(attr(owner, "strokeweight"),
                or(attr(base, "weight"), attr(type, "strokeweight")))), .75f);
        if (disabled(or(attr(child(owner, "path"), "strokeok"), attr(child(type, "path"), "strokeok")))
                || disabled(or(attr(owner, "stroked"), attr(type, "stroked")))
                || disabled(or(attr(stroke, "on"), attr(base, "on")))) weight = 0;
        return new Edge(Math.max(0, weight), color);
    }

    static Insets legacyPadding(Element box) {
        // VML 的 inset 顺序为左、上、右、下，逗号之间可以省略单独一项。
        String[] values = attr(box, "inset").split(",", -1);
        float[] pad = {7.2f, 3.6f, 7.2f, 3.6f};
        for (int i = 0; i < Math.min(pad.length, values.length); i++) {
            pad[i] = legacyLength(values[i].strip(), pad[i]);
        }
        return new Insets(pad[1], pad[2], pad[3], pad[0]);
    }

    static Orientation legacyOrientation(Element element) {
        String raw = legacy(element, "rotation");
        float angle = raw.endsWith("fd") ? number(raw.substring(0, raw.length() - 2), 0) / 65536f
                : pt(raw + "pt", 0);
        String flip = legacy(element, "flip");
        return new Orientation((angle % 360 + 360) % 360, flip.contains("x"), flip.contains("y"));
    }
}

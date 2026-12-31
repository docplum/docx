package org.docplum.docx.internal.ooxml;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Marker;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.CharGrid;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphBorders;
import org.docplum.docx.internal.model.text.ParagraphStyle.Punctuation;
import org.docplum.docx.internal.model.text.ParagraphStyle.RunAlignment;
import org.docplum.docx.internal.model.text.ParagraphStyle.Tab;
import org.docplum.docx.internal.model.text.RunFonts;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Capitals;
import org.docplum.docx.internal.model.text.TextStyle.Decoration;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;
import static org.docplum.docx.internal.typography.font.FontNames.SYMBOL_KEYS;
import static org.docplum.docx.internal.typography.font.FontNames.fontKey;

/** DrawingML 的段落、字号、基线与 WordprocessingML 使用不同的单位。 */
public final class DrawingText {
    private DrawingText() {}

    // 图形缓存给出位置，取色则以数据模型中的呈现节点关联配色标签。段落或文字显式用色仍优先。
    public static Map<String, String> colors(Element model, Element definitions, Element layout, Styles styles) {
        return colors(model, definitions, layout, styles, "txFillClrLst");
    }

    public static Map<String, String> colors(Element model, Element definitions, Element layout, Styles styles, String kind) {
        var palettes = new HashMap<String, Palette>();
        for (var label : children(definitions)) {
            var list = child(label, kind);
            if (list == null) continue;
            // 没有主题部件时，Word 给未缓存的图解沿用当前 Office 的首强调色。
            var inks = children(list).stream().map(e -> styles.drawingValue(e,
                    kind.equals("fillClrLst") && val(e).equals("accent1") ? "156082" : "")).toList();
            if (!inks.isEmpty() && !inks.contains("")) {
                palettes.put(attr(label, "name"), new Palette(attr(list, "meth"), inks));
            }
        }
        if (palettes.isEmpty()) return Map.of();
        var result = new HashMap<String, String>();
        var labels = new HashMap<String, String>();
        if (layout != null) {
            var nodes = layout.getElementsByTagNameNS("*", "layoutNode");
            for (int i = 0; i < nodes.getLength(); i++) {
                var node = (Element) nodes.item(i);
                if (enabled(attr(child(node, "shape"), "hideGeom"))) {
                    labels.put(attr(node, "name"), attr(node, "styleLbl"));
                }
            }
        }
        var textNodes = new java.util.HashSet<String>();
        for (var point : children(child(model, "ptLst"))) {
            var props = child(point, "prSet");
            var palette = palettes.get(attr(props, "presStyleLbl"));
            String id = attr(point, "modelId");
            if (palette != null && !id.isEmpty()) {
                if (attr(props, "presStyleLbl").equals(labels.get(attr(props, "presName")))) textNodes.add(id);
                result.put(id, palette.at(number(attr(props, "presStyleIdx"), 0), number(attr(props, "presStyleCnt"), 1)));
            }
        }
        // 同一数据点可分别生成图形和仅显示文字的节点。缓存可能合并两者，只保留图形的 id。
        // 仅在 presOf 明确连到一对节点，且只有一个为文字层时，取该层的文字颜色。
        if (!textNodes.isEmpty()) {
            var targets = new HashMap<String, List<String>>();
            for (var conn : children(child(model, "cxnLst"))) {
                if (!"presOf".equals(attr(conn, "type")) || attr(conn, "srcId").isEmpty()) continue;
                targets.computeIfAbsent(attr(conn, "srcId"), key -> new ArrayList<>()).add(attr(conn, "destId"));
            }
            for (var ids : targets.values()) {
                if (ids.size() != 2 || textNodes.contains(Lists.first(ids)) == textNodes.contains(Lists.last(ids))) continue;
                int text = textNodes.contains(Lists.first(ids)) ? 0 : 1;
                result.put(ids.get(1 - text), result.get(ids.get(text)));
            }
        }
        return result;
    }

    private record Palette(String method, List<String> colors) {
        String at(int index, int count) {
            int last = colors.size() - 1;
            if (last == 0 || index <= 0) return Lists.first(colors);
            if (method.equals("repeat")) return colors.get(index % colors.size());
            if (count <= 1) return Lists.first(colors);
            double step = Math.min(index, count - 1);
            // cycle 在中点折返，span 从第一色到末色。Word 在 HSL 空间逐段插值。
            double t = method.equals("cycle") ? 2 * Math.min(step, count - step) / count : step / (count - 1);
            double at = t * last;
            int i = Math.min((int) at, last);
            if (i == last || at == i) return colors.get(i);
            return Styles.Hsl.of(colors.get(i)).mix(Styles.Hsl.of(colors.get(i + 1)), at - i);
        }
    }

    static List<Block> read(Element body, Styles styles, Element reference, String ink) {
        return read(body, styles, reference, ink, 0, "left");
    }

    public static List<Block> read(Element body, Styles styles, Element reference, String ink, float size, String alignment) {
        String theme = or(attr(reference, "idx"), "minor");
        String color = ink == null ? styles.drawingColor(reference, "000000") : ink;
        List<Block> result = new ArrayList<>();
        var last = childLastParagraph(body);
        var bodyPr = child(body, "bodyPr");
        var fit = child(bodyPr, "normAutofit");
        float scale = (float) Styles.fraction(attr(fit, "fontScale"), 1);
        if (!(scale > 0 && scale <= 1)) scale = 1;
        float reduction = (float) Styles.fraction(attr(fit, "lnSpcReduction"));
        // txSp 中段落的字号、对齐和编号外观来自图形自己的列表层级，独立于正文编号。
        var list = (scale != 1 || reduction > 0 || number(attr(bodyPr, "numCol"), 1) > 1)
                && body.getParentNode() instanceof Element parent && "txSp".equals(parent.getLocalName())
                ? child(body, "lstStyle") : null;
        var counters = new AutoNumber[9];
        var levels = child(body, "lstStyle");
        var common = child(child(levels, "defPPr"), "defRPr");
        var commonFont = common == null ? null : font(styles, theme, common, null, color);
        for (var p : children(body)) {
            if (!"p".equals(p.getLocalName())) continue;
            var props = child(p, "pPr");
            int level = Numbers.clamp(number(attr(props, "lvl"), 0), 0, 8);
            var defaultsAtLevel = child(list, "lvl" + (level + 1) + "pPr");
            var levelProps = child(levels, "lvl" + (level + 1) + "pPr");
            var inherited = child(levelProps, "defRPr");
            var defaults = font(styles, theme, child(props, "defRPr"),
                    inherited == null ? commonFont : font(styles, theme, inherited, commonFont, color), color);
            if (size > 0 && attr(child(props, "defRPr"), "sz").isEmpty()) defaults = defaults.scaled(size / defaults.style().size());
            var base = defaults.style();
            if (scale != 1) base = base.scaled(scale);
            var items = new ArrayList<Inline>();
            for (var run : children(p)) {
                switch (run.getLocalName()) {
                    case "r", "fld" -> {
                        var t = child(run, "t");
                        if (t == null) continue;
                        var style = font(styles, theme, child(run, "rPr"), defaults, color);
                        if (scale != 1) style = style.scaled(scale);
                        String value = t.getTextContent();
                        if ("all".equals(attr(child(run, "rPr"), "cap"))) value = value.toUpperCase(java.util.Locale.ROOT);
                        boolean first = items.isEmpty();
                        var start = style.append(styles, theme, items, value);
                        if (first) base = start;
                    }
                    case "br" -> items.add(Break.LINE);
                    default -> { }
                }
            }
            String align = switch (or(attr(props, "algn"), attr(defaultsAtLevel, "algn"))) {
                case "ctr" -> "center";
                case "r" -> "right";
                case "just" -> "both";
                case "" -> alignment;
                default -> "left";
            };
            var spacing = child(props, "lnSpc");
            boolean fixed = child(spacing, "spcPts") != null;
            float line = fixed ? number(val(child(spacing, "spcPts")), 100) / 100f
                    : (float) Styles.fraction(val(child(spacing, "spcPct")), 1);
            if (!fixed && reduction > 0 && reduction < line) line -= reduction;
            float before = result.isEmpty() ? 0 : gap(child(props, "spcBef"), base.size());
            float after = gap(child(props, "spcAft"), base.size());
            if (p == last && !"1".equals(attr(bodyPr, "spcFirstLastPara"))) after = 0;
            float left = number(attr(props, "marL"), 0) / 12700f;
            float indent = number(attr(props, "indent"), 0) / 12700f;
            var auto = items.isEmpty() ? null : child(props, "buAutoNum");
            var current = AutoNumber.next(counters[level], auto);
            counters[level] = current;
            java.util.Arrays.fill(counters, level + 1, counters.length, null);
            var marker = bullet(styles, props, defaultsAtLevel, base, indent, current);
            var tabs = marker.suffix().equals("tab") ? List.of(new Tab(left, "", "", true)) : List.<Tab>of();
            var style = paragraph(align, before, after, left, number(attr(props, "marR"), 0) / 12700f, indent,
                    line, fixed, tabs, flag(attr(props, "rtl"), flag(attr(levelProps, "rtl"), false)));
            result.add(new Paragraph(style, base, marker, List.copyOf(items)));
        }
        return List.copyOf(result);
    }

    private static ParagraphStyle paragraph(String align, float before, float after, float left, float right,
                                            float indent, float line, boolean fixed, List<Tab> tabs, boolean rtl) {
        return new ParagraphStyle(align, RunAlignment.BASELINE, false, before, after, after, left, right,
                indent, false, line, fixed ? "exact" : "auto", 0, false, false, false, false, false, CellFill.NONE,
                tabs, 36, 0, false, false, Punctuation.DEFAULT, false, false, "", null, null, ParagraphBorders.NONE,
                rtl, null);
    }

    // VML 的文字沿形框上下边界拉伸。保留显式分行，末尾的换行符不再多算一段。
    static List<Block> artwork(String value, TextStyle base) {
        var style = paragraph("center", 0, 0, 0, 0, 0, 1, false, List.of(), false);
        var marker = new Marker("", base, false, "", "");
        return value.lines().<Block>map(line -> new Paragraph(style, base, marker, List.of(new Text(line, base, "")))).toList();
    }

    static Decoration ink(String fill, Edge edge, float opacity) {
        if (edge.width() == 0 && opacity == 1) return Decoration.NONE;
        var pen = edge.width() > 0 ? new TextEffects.Pen(edge.width(), edge.color(), null, 1, "", "", false) : null;
        var paint = new TextEffects(fill, null, fill.isEmpty() ? 0 : opacity, pen, null, null, 0, null, null, 0, 0, null);
        return new Decoration("", "", 0, paint, Decoration.NONE.border(), Decoration.NONE.emphasis());
    }

    // Word 连续保存相同的 startAt 时仍续编，改变起始值或类型才重新起号。
    private record AutoNumber(String type, int start, int value) {
        static AutoNumber next(AutoNumber previous, Element auto) {
            if (auto == null) return null;
            String type = attr(auto, "type");
            int start = Numbers.clamp(number(attr(auto, "startAt"), 1), 1, 32767);
            int value = previous != null && type.equals(previous.type) && previous.start == start
                    ? previous.value + 1 : start;
            return new AutoNumber(type, start, value);
        }

        String label() {
            return switch (type) {
                case "arabicPeriod" -> value + ".";
                case "arabicPlain" -> String.valueOf(value);
                case "arabicParenBoth" -> "(" + value + ")";
                case "arabicParenR" -> value + ")";
                default -> "";
            };
        }
    }

    private static Marker bullet(Styles styles, Element props, Element level, TextStyle base, float indent, AutoNumber auto) {
        String chars = attr(child(props, "buChar"), "char");
        String mark = !chars.isEmpty() ? chars.substring(0, chars.offsetByCodePoints(0, 1))
                : auto == null ? "" : auto.label();
        if (mark.isEmpty()) return new Marker("", base, false, "", "");
        String family = attr(child(props, "buFont"), "typeface");
        if (family.isEmpty() && child(props, "buFontTx") == null) family = attr(child(level, "buFont"), "typeface");
        if (family.startsWith("+m")) family = styles.drawingFont(family.startsWith("+mj") ? "major" : "minor", false);
        // 数字编号沿用正文数字字体，不能用之前遗留的项目符号字体绘成图标。
        if (auto != null && SYMBOL_KEYS.contains(fontKey(family))) family = "";
        var face = base.withFont(family);
        var points = child(props, "buSzPts");
        var percent = child(props, "buSzPct");
        if (points == null && percent == null && child(props, "buSzTx") == null) {
            points = child(level, "buSzPts");
            percent = child(level, "buSzPct");
        }
        float size = base.size();
        if (points != null) {
            int value = number(val(points), 0);
            if (value >= 100 && value <= 400000) size = value / 100f;
        } else {
            double factor = Styles.fraction(val(percent));
            if (factor >= .25 && factor <= 4) size *= (float) factor;
        }
        var color = child(props, "buClr");
        if (color == null && child(props, "buClrTx") == null) color = child(level, "buClr");
        String ink = styles.drawingColor(color, base.color());
        var style = new TextStyle(face.fonts(), size, ink, CellFill.NONE, face.bold(), face.italic(), Decoration.NONE,
                "baseline", 0, 0, 0, CharGrid.NONE, false, false, Capitals.NORMAL, 1);
        return new Marker(mark, style, auto == null, indent < 0 ? "tab" : "space", "left");
    }

    private static Element childLastParagraph(Element parent) {
        for (var e : Lists.reversed(children(parent))) if ("p".equals(e.getLocalName())) return e;
        return null;
    }

    private static float gap(Element spacing, float size) {
        var fixed = child(spacing, "spcPts");
        return fixed != null ? number(val(fixed), 0) / 100f
                : (float) (Styles.fraction(val(child(spacing, "spcPct"))) * size);
    }

    private record Font(TextStyle style, String complex) {
        Font scaled(float factor) { return new Font(style.scaled(factor), complex); }

        // a:cs 只为复杂文字选面。Word 正文的 w:cs 会强制整段 run 选面，不能直接套在混排图形上。
        // 先按字素选择字体，避免把元音附标、连接符或代理对拆给另一张字体。
        TextStyle append(Styles styles, String theme, List<Inline> items, String value) {
            var run = style.fonts();
            String cs = complex;
            if (cs.startsWith("+m")) cs = styles.drawingComplexFont(cs.startsWith("+mj") ? "major" : "minor", run.languages().bidi());
            else if (cs.isEmpty() && !run.languages().bidi().isEmpty()) cs = styles.drawingComplexFont(theme, run.languages().bidi());
            var runs = style.drawingRuns(styles.unicode(), value, cs);
            items.addAll(runs);
            return Lists.first(runs).style();
        }
    }

    private static Font font(Styles styles, String theme, Element props, Font source, String color) {
        var inherited = source == null ? null : source.style();
        String latin = or(attr(child(props, "latin"), "typeface"),
                inherited == null ? styles.drawingFont(theme, false) : inherited.fonts().ascii());
        if (latin.startsWith("+m")) latin = styles.drawingFont(latin.startsWith("+mj") ? "major" : "minor", false);
        String east = or(attr(child(props, "ea"), "typeface"),
                inherited == null ? styles.drawingFont(theme, true) : inherited.fonts().eastAsia());
        if (east.startsWith("+m")) east = styles.drawingFont(east.startsWith("+mj") ? "major" : "minor", true);
        var languages = inherited == null ? styles.drawingLanguages() : inherited.fonts().languages();
        languages = languages.withDrawingTag(attr(props, "altLang")).withDrawingTag(attr(props, "lang"));
        var complex = or(attr(child(props, "cs"), "typeface"), source == null ? "" : source.complex());
        var direction = child(props, "rtl");
        boolean rtl = direction == null ? inherited != null && inherited.fonts().rtl() : on(direction);
        float size = number(attr(props, "sz"), inherited == null ? 1200 : Math.round(inherited.size() * 100)) / 100f;
        int baseline = number(attr(props, "baseline"), 0);
        String vertical = baseline > 0 ? "superscript" : baseline < 0 ? "subscript" : "baseline";
        var fonts = RunFonts.drawing(latin, east, "", rtl, languages);
        return new Font(new TextStyle(fonts, Math.max(.5f, size),
                styles.drawingColor(child(props, "solidFill"), inherited == null ? color : inherited.color()), CellFill.NONE,
                flag(attr(props, "b"), inherited != null && inherited.bold()),
                flag(attr(props, "i"), inherited != null && inherited.italic()),
                decoration(styles, props, inherited), vertical, 0, number(attr(props, "spc"), 0) / 100f,
                number(attr(props, "kern"), inherited == null ? 0 : Math.round(inherited.kernFrom() * 100)) / 100f,
                CharGrid.NONE, false, false, TextStyle.Capitals.NORMAL, 1), complex);
    }

    private static Decoration decoration(Styles styles, Element props, TextStyle inherited) {
        var old = inherited == null ? Decoration.NONE : inherited.decoration();
        String line = switch (attr(props, "u")) {
            case "" -> old.underline();
            case "none" -> "";
            case "sng" -> "single";
            case "dbl" -> "double";
            case "wavy" -> "wave";
            case "wavyDbl" -> "wavyDouble";
            default -> attr(props, "u");
        };
        int strikes = switch (attr(props, "strike")) {
            case "dblStrike" -> 2;
            case "sngStrike" -> 1;
            case "noStrike" -> 0;
            default -> old.strikes();
        };
        String color = child(props, "uFillTx") != null ? ""
                : styles.drawingColor(child(child(props, "uFill"), "solidFill"), old.color());
        var fx = TextEffects.drawing(styles, props, old.effects());
        return new Decoration(line, color, strikes, fx, old.border(), old.emphasis());
    }

    private static boolean flag(String v, boolean fallback) {
        return v.isEmpty() ? fallback : v.equals("1") || v.equals("true");
    }
}

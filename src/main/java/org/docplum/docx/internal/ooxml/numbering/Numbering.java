package org.docplum.docx.internal.ooxml.numbering;

import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.ooxml.styles.Styles;
import org.docplum.docx.internal.typography.font.SymbolCodes;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import static org.docplum.docx.internal.model.text.NumberText.format;
import static org.docplum.docx.internal.ooxml.Xml.*;

public final class Numbering {
    public record Label(String text, Element level, boolean eastAsianDigits) {
        // 章节页码只取第一个编号占位符到最后一个之间的内容，保留多级编号的内部连接符。
        public String chapter() {
            if (level == null || bullet() || text.isEmpty()) return "";
            String pattern = or(val(child(level, "lvlText")), "%1.");
            int first = pattern.indexOf('%'), last = pattern.lastIndexOf('%');
            int end = text.length() - (pattern.length() - last - 2);
            return first < 0 || last + 1 >= pattern.length() || first >= end || text.indexOf('%') >= 0
                    ? "" : text.substring(first, end);
        }

        public Element paragraphProperties() { return child(level, "pPr"); }
        public boolean bullet() { return val(numberFormat(level)).equals("bullet"); }
        // 编号格式也可填写纯字面标题，只有实际替换过占位符的文本才是自动编号。
        public boolean generated() {
            return !text.isEmpty() && !bullet() && !text.equals(val(child(level, "lvlText")));
        }
        public boolean hebrewLetters() {
            String format = val(numberFormat(level));
            return (format.equals("hebrew1") || format.equals("hebrew2"))
                    && text.codePoints().anyMatch(Character::isLetter)
                    && text.codePoints().filter(Character::isLetterOrDigit).allMatch(c -> c >= 0x05d0 && c <= 0x05ea);
        }
        public boolean decimalDigits() {
            if (text.isEmpty()) return false;
            String format = val(numberFormat(level));
            return (format.equals("decimal") || format.equals("decimalZero"))
                    && text.codePoints().anyMatch(Character::isDigit)
                    && text.codePoints().noneMatch(Character::isLetter);
        }
        public boolean ordinalText() { return "ordinalText".equals(val(numberFormat(level))); }
        public String pictureId() { return text.isEmpty() ? "" : val(child(level, "lvlPicBulletId")); }
        public String suffix() { return or(val(child(level, "suff")), "tab"); }
        public Model.LegacySpacing legacySpacing() {
            var legacy = child(level, "legacy");
            if (text.isEmpty() || !enabled(attr(legacy, "legacy"))) return null;
            float space = pt(attr(legacy, "legacySpace"), 0);
            float indent = pt(attr(legacy, "legacyIndent"), 0);
            return space < 0 || indent < 0 ? null : new Model.LegacySpacing(space, indent);
        }
        public String align() { return or(val(child(level, "lvlJc")), "left"); }
    }
    private record Level(Element spec, int start, boolean override, int restart) {}
    private record Definition(Level[] levels, boolean singleLevel) {}
    private static final class Counter {
        int value;
        int start;
        boolean active;

        void reset(int first) {
            start = first;
            active = false;
        }

        void take(int first) {
            value = first;
            active = true;
        }
    }

    private static final class Series {
        final String abstractId;
        final boolean singleLevel;
        final Level[] levels;
        final Counter[] counters;
        boolean overrideUsed;

        Series(String abstractId, boolean singleLevel, Level[] levels, Counter[] counters) {
            this.abstractId = abstractId;
            this.singleLevel = singleLevel;
            this.levels = levels;
            this.counters = counters;
        }
    }
    private final Map<String, Series> definitions;
    // 省略列表名时，延续最近实际使用的编号实例。级别来自段落或首域，不能从已绘制的前缀反推。
    private record ParagraphList(Series series, int index, String language) {}
    private ParagraphList paragraphList;
    // 旧式 AUTONUM 系列在同一正文流中共用计数，和 numId 列表互不影响。
    private final int[] outline = new int[9];
    private int depth, body;

    // LISTNUM 内置格式共用计数。同段后续域省略级别时，比首个域低一级。
    private final int[] listValues = new int[9];
    private String listFormat = "numberdefault";
    private int listDepth, paragraphDepth;

    public String listNumber(String[] code, boolean first, boolean marked) {
        boolean named = code.length > 1 && !code[1].startsWith("\\");
        var previous = named ? null : paragraphList;
        if (marked && previous == null) return "";
        String kind = named ? code[1].toLowerCase(Locale.ROOT) : listFormat;
        if (named && kind.length() >= 2 && kind.startsWith("\"") && kind.endsWith("\"")) {
            kind = kind.substring(1, kind.length() - 1);
        }
        if (previous == null && !kind.equals("legaldefault") && !kind.equals("numberdefault")
                && !kind.equals("outlinedefault")) {
            // 自定义列表及其后没有指定名称的域保留原结果。
            paragraphList = null;
            listFormat = "";
            return "";
        }
        boolean leading = first && !marked;
        int level = previous != null ? previous.index() + (leading ? 1 : 2)
                : first ? (named ? 1 : Math.max(1, paragraphDepth)) : paragraphDepth + 1;
        int start = -1;
        for (int i = named ? 2 : 1; i < code.length; i += 2) {
            if (i + 1 == code.length) return "";
            String value = code[i + 1];
            if (code[i].equalsIgnoreCase("\\l")) level = number(value, 0);
            else if (code[i].equalsIgnoreCase("\\s")) {
                start = number(value, -1);
                if (start < 0) return "";
            } else if (!code[i].equals("\\*") || !value.equalsIgnoreCase("MERGEFORMAT")) return "";
        }
        if (level < 1 || level > listValues.length) return "";
        if (previous != null) return continueList(previous, level - 1, start, leading);
        int index = level - 1;
        int value = start >= 0 ? start : level > listDepth ? 1 : listValues[index] + 1;
        if (value < 0) return "";
        if (listDepth < index) Arrays.fill(listValues, listDepth, index, 1);
        listValues[index] = value;
        listDepth = level;
        paragraphList = null;
        listFormat = kind;
        if (first) paragraphDepth = level;
        if (kind.equals("legaldefault")) {
            var label = new StringBuilder();
            for (int i = 0; i < level; i++) label.append(listValues[i]).append('.');
            return label.toString();
        }
        if (kind.equals("outlinedefault")) return outlineLabel(level, value);
        String label = format(value, switch (index % 3) {
            case 1 -> "lowerLetter";
            case 2 -> "lowerRoman";
            default -> "decimal";
        });
        return (level >= 4 && level <= 6 ? "(" : "") + label + (level <= 6 ? ")" : ".");
    }

    private String continueList(ParagraphList previous, int index, int start, boolean leading) {
        var series = previous.series();
        // 单级列表在同段后续域也沿用唯一一级。缺失层级、图片项目符号和纯文字标题不推断序号。
        if (series.singleLevel) index = 0;
        if (!numbered(series, index)) {
            paragraphList = null;
            return "";
        }
        var label = advance(series, index, previous.language(), start);
        // 同一段的子级域会占号，但不改变下段默认延续的级别。
        if (leading) paragraphList = new ParagraphList(series, index, previous.language());
        return label.text();
    }

    private static boolean numbered(Series series, int index) {
        var level = series.levels[index];
        if (level == null) return false;
        var spec = level.spec();
        String kind = val(numberFormat(spec));
        if ("bullet".equals(kind) || "none".equals(kind) || child(spec, "lvlPicBulletId") != null) return false;
        var pattern = child(spec, "lvlText");
        if (pattern == null) return true;
        String text = val(pattern);
        if (!text.contains("%" + (index + 1))) return false;
        for (int i = 0; i < series.levels.length; i++) {
            if ((i > index || series.levels[i] == null) && text.contains("%" + (i + 1))) return false;
        }
        return true;
    }

    private static String outlineLabel(int level, int value) {
        return switch (level) {
            case 1 -> format(value, "upperRoman") + ".";
            case 2 -> format(value, "upperLetter") + ".";
            case 4 -> format(value, "lowerLetter") + ")";
            case 5 -> "(" + value + ")";
            case 6, 8 -> "(" + format(value, "lowerLetter") + ")";
            case 7, 9 -> "(" + format(value, "lowerRoman") + ")";
            default -> value + ".";
        };
    }

    public String automatic(String[] code, int heading, boolean next) {
        if (next) {
            if (heading == 0) body++;
            else {
                depth = heading;
                outline[depth - 1]++;
                Arrays.fill(outline, depth, outline.length, 0);
                body = 0;
            }
        }
        int value = heading == 0 ? body : outline[heading - 1];
        if (code[0].equalsIgnoreCase("AUTONUMOUT")) return outlineLabel(heading, value);
        boolean legal = code[0].equalsIgnoreCase("AUTONUMLGL");
        String sep = ".", fmt = "decimal";
        boolean trailing = true;
        for (int i = 1; i < code.length; i++) {
            if (code[i].equalsIgnoreCase("\\e")) trailing = !legal;
            else if (code[i].equalsIgnoreCase("\\s") && i + 1 < code.length) {
                sep = code[++i];
                if (sep.length() >= 2 && sep.startsWith("\"") && sep.endsWith("\"")) {
                    sep = sep.substring(1, sep.length() - 1);
                }
                if (sep.codePointCount(0, sep.length()) != 1) return "";
            } else if (code[i].equals("\\*") && i + 1 < code.length) {
                fmt = switch (code[++i]) {
                    case "ROMAN" -> "upperRoman";
                    case "roman" -> "lowerRoman";
                    case "ALPHABETIC" -> "upperLetter";
                    case "alphabetic" -> "lowerLetter";
                    case "ARABIC", "Arabic", "arabic" -> "decimal";
                    case "MERGEFORMAT", "CHARFORMAT" -> fmt;
                    default -> "";
                };
                if (fmt.isEmpty()) return "";
            } else return "";
        }
        var text = new StringBuilder();
        if (legal) {
            int ancestors = heading == 0 ? depth : heading - 1;
            for (int i = 0; i < ancestors; i++) text.append(format(outline[i], fmt).strip()).append(sep);
        }
        text.append(format(value, fmt));
        if (trailing) text.append(sep);
        return text.toString();
    }

    // 跨框只延续段落列表的层级、计数和起始值覆盖。域保留各自的解释环境。
    public Numbering continueParagraphs() {
        var next = new Numbering(definitions);
        next.paragraphList = paragraphList;
        if (paragraphList != null) next.listFormat = "";
        return next;
    }

    private Numbering(Map<String, Series> definitions) {
        this.definitions = definitions;
    }

    public Numbering(Element root, Styles styles) {
        this(new HashMap<>());
        Map<String, Definition> abstracts = new HashMap<>();
        Map<String, String> targets = new HashMap<>();
        Map<String, String> links = new HashMap<>();
        Map<String, Counter[]> counters = new HashMap<>();
        for (var e : children(root)) {
            if ("num".equals(e.getLocalName())) targets.put(attr(e, "numId"), val(child(e, "abstractNumId")));
            if (!e.getLocalName().equals("abstractNum")) continue;
            var levels = new Level[9];
            for (var level : children(e)) {
                if (level.getLocalName().equals("lvl")) register(levels, level, level);
            }
            String id = attr(e, "abstractNumId");
            String style = val(child(e, "numStyleLink"));
            if (!style.isEmpty() && child(e, "lvl") == null) {
                String target = styles.numberingId(style);
                if (!target.isEmpty() && !"0".equals(target)) links.put(id, target);
            }
            abstracts.put(id, new Definition(levels, "singleLevel".equals(val(child(e, "multiLevelType")))));
        }
        // numStyleLink 编号样式指向 num，借用其抽象层级。实例覆盖与计数器属于各自的原始编号。
        // 每条间接引用只展开一次。遇到断链或环时保留空层级，实例仍可有自己的显式覆盖。
        for (String id : abstracts.keySet()) {
            if (!links.containsKey(id)) continue;
            var path = new ArrayList<String>();
            String target = id;
            while (links.containsKey(target)) {
                path.add(target);
                target = targets.get(links.remove(target));
            }
            var resolved = abstracts.get(target);
            if (resolved != null) for (String alias : path) abstracts.put(alias, resolved);
        }
        for (var e : children(root)) {
            if (!e.getLocalName().equals("num")) continue;
            String abstractId = val(child(e, "abstractNumId"));
            var definition = abstracts.get(abstractId);
            if (definition == null) continue;
            var base = definition.levels();
            var levels = base.clone();
            for (var overrides : children(e)) {
                if (overrides.getLocalName().equals("lvlOverride")) {
                    register(levels, overrides, child(overrides, "lvl"));
                }
            }
            // 相同 abstractNum 的编号实例共享计数，每个实例有自己的起始值覆盖。
            var shared = counters.computeIfAbsent(abstractId, key -> {
                var initial = new Counter[9];
                for (int i = 0; i < initial.length; i++) {
                    initial[i] = new Counter();
                    if (base[i] != null) initial[i].reset(base[i].start());
                }
                return initial;
            });
            definitions.put(attr(e, "numId"), new Series(abstractId, definition.singleLevel(), levels, shared));
        }
    }

    private static void register(Level[] levels, Element source, Element spec) {
        int index = number(attr(source, "ilvl"), 0);
        if (index < 0 || index >= levels.length) return;
        if (spec == null && levels[index] != null) spec = levels[index].spec();
        if (spec == null) return;
        int start = number(val(child(source, "startOverride")), number(val(child(spec, "start")), 1));
        // Word 忽略实例级 lvlOverride 中的 lvlRestart，沿用抽象层级的重启规则。
        int restart = levels[index] == null ? number(val(child(spec, "lvlRestart")), index) : levels[index].restart();
        levels[index] = new Level(spec, start, child(source, "startOverride") != null, restart);
    }

    public String definition(String id, int index) {
        var s = definitions.get(id);
        return s == null || "0".equals(id) || index < 0 || index >= s.levels.length || s.levels[index] == null
                ? "" : s.abstractId;
    }

    public Element level(String id, int index) {
        return definition(id, index).isEmpty() ? null : definitions.get(id).levels[index].spec();
    }

    private static Element numberFormat(Element level) {
        var direct = child(level, "numFmt");
        if (direct != null || level == null) return direct;
        for (var part : children(level)) {
            if (!"AlternateContent".equals(part.getLocalName())) continue;
            for (var branch : children(part)) {
                var format = child(branch, "numFmt");
                if (format == null) continue;
                if ("Fallback".equals(branch.getLocalName())) return format;
                if (!"Choice".equals(branch.getLocalName())
                        || !W14.equals(branch.lookupNamespaceURI(attr(branch, "Requires").strip()))) continue;
                // Word 读取数字例式时，非标准的位数、分隔符会得到普通十进制。
                // 不认识的自定义编号则保留文档指定的兼容分支。
                if (!"custom".equals(val(format)) || attr(format, "format").matches("0+1(, *0+2, *0+3, *(\\.\\.\\.|…))?")) {
                    return format;
                }
            }
        }
        return null;
    }

    private static String labelNumber(int value, Element format, boolean legal, String language) {
        String name = val(format);
        if ("custom".equals(name)) {
            int digits = switch (attr(format, "format")) {
                case "01, 02, 03, ..." -> 2;
                case "001, 002, 003, ..." -> 3;
                case "0001, 0002, 0003, ..." -> 4;
                case "00001, 00002, 00003, ..." -> 5;
                default -> 0;
            };
            // 两位例式等同 decimalZero。法律编号仅保留这一种前导零。
            if (digits == 2) name = "decimalZero";
            else {
                String text = Integer.toString(value);
                return legal || value < 0 || text.length() >= digits ? text : "0".repeat(digits - text.length()) + text;
            }
        }
        if (legal && !"decimalZero".equals(name)) name = "decimal";
        if ("ordinalText".equals(name)) return OrdinalText.format(value, language);
        // 匈牙利语数字序数的点号属于序数本身。保留模板后缀和法律编号的十进制覆盖。
        if ("ordinal".equals(name) && value >= 0 && Locale.forLanguageTag(language).getLanguage().equals("hu"))
            return value + ".";
        return "bullet".equals(name) || "none".equals(name) ? "" : format(value, name);
    }

    // STYLEREF \w 使用完整层级。按当前列表计数补足模板未包含的父级，不能从标题
    // 字面值推断父号，也不能把 %1.%2 这样的模板重复拼成 1.1.2。
    public String fullNumber(String id, int index, Label label, String language) {
        if (label.level() == null || label.bullet() || label.text().isBlank()) return "";
        var series = definitions.get(id);
        String number = label.text();
        while (index > 0) {
            var spec = series.levels[index].spec();
            String pattern = or(val(child(spec, "lvlText")), "%" + (index + 1) + ".");
            int first = 0;
            while (first <= index && !pattern.contains("%" + (first + 1))) first++;
            if (first > index) return "";
            if (first == 0) break;
            index = first - 1;
            if (series.levels[index] == null || !series.counters[index].active) return "";
            var parent = series.levels[index].spec();
            String prefix = or(val(child(parent, "lvlText")), "%" + (index + 1) + ".");
            for (int i = 0; i <= index; i++) {
                String token = "%" + (i + 1);
                if (!prefix.contains(token)) continue;
                if (series.levels[i] == null || !series.counters[i].active) return "";
                String value = labelNumber(series.counters[i].value, numberFormat(series.levels[i].spec()),
                        on(child(parent, "isLgl")), language);
                if (value.isEmpty()) return "";
                prefix = prefix.replace(token, value);
            }
            if (prefix.contains("%")) return "";
            // Word 在半角左括号前省去父级的尾点，全角左括号前保留。
            if (number.startsWith("(") && prefix.endsWith(".")) prefix = prefix.substring(0, prefix.length() - 1);
            number = prefix + number;
        }
        return number;
    }

    public Label next(String id, int index, String language) {
        var series = definitions.get(id);
        if (id.isEmpty() || id.equals("0")) return new Label("", null, false);
        if (series == null || index < 0 || index >= series.levels.length || series.levels[index] == null) {
            // 明写却无法解析的引用不能借用更早段落的列表。普通间隔段和取消标号不改变列表。
            paragraphList = null;
            return new Label("", null, false);
        }
        listFormat = "";
        var label = advance(series, index, language, -1);
        paragraphList = label.generated() && label.pictureId().isEmpty() ? new ParagraphList(series, index, language) : null;
        return label;
    }

    // 段落与续接它的 LISTNUM 只在这里消耗序号，并共同执行上级占号、下级重启与实例覆盖。
    private static Label advance(Series series, int index, String language, int start) {
        var levels = series.levels;
        var counts = series.counters;
        // 直接从子级开始时，被跳过的祖先也占用起始号。已有上级后，独立计数的层级不受跳级影响。
        boolean fromStart = !counts[0].active;
        for (int i = 0; i < index; i++) {
            if (levels[i] == null || counts[i].active) continue;
            if (fromStart || levels[i].restart() != 0) counts[i].take(levels[i].start());
        }
        // 重启值取自触发重启的实例。下一段可以引用同一 abstractNum 下另一个 numId。
        for (int i = index + 1; i < levels.length; i++) {
            if (levels[i] != null && levels[i].restart() > index) counts[i].reset(levels[i].start());
        }
        var level = levels[index];
        var counter = counts[index];
        // 切到新实例时，首个使用 startOverride 的层级重新起算。未要求重启的其他层级延续原计数。
        if (start >= 0) {
            counter.take(start);
            if (level.override()) series.overrideUsed = true;
        } else if (level.override() && !series.overrideUsed) {
            counter.take(level.start());
            series.overrideUsed = true;
        } else if (!counter.active) counter.take(counter.start);
        else counter.value++;
        var spec = level.spec();
        var label = child(spec, "lvlText");
        // 空编号仍消耗序号，并保留层级缩进，但不生成可见标号或额外的制表位。
        if (label != null && val(label).isEmpty() && (label.hasAttributeNS(W, "val")
                || label.hasAttributeNS(STRICT_W, "val") || label.hasAttribute("val")
                || enabled(attr(label, "null")))) return new Label("", spec, false);
        String marker = or(val(label), "%" + (index + 1) + ".");
        String format = val(numberFormat(spec));
        boolean eastAsianDigits = false;
        if ("bullet".equals(format)) {
            if (marker.codePointCount(0, marker.length()) == 1) {
                String font = attr(child(child(spec, "rPr"), "rFonts"), "ascii");
                marker = SymbolCodes.symbol(font, marker.codePointAt(0));
                // 普通项目符号的字面软连字符始终可见。先按符号字体解码，保留 Symbol 的上箭头。
                if (marker.equals("\u00ad")) marker = "-";
            }
            if (marker.isEmpty() || marker.startsWith("%")) {
                marker = switch (index % 3) { case 1 -> "○"; case 2 -> "▪"; default -> "•"; };
            }
        } else if ("none".equals(format) && val(label).isEmpty()) {
            marker = "";
        } else {
            boolean legal = on(child(spec, "isLgl"));
            for (int i = 0; i <= index; i++) {
                if (levels[i] == null) continue;
                var source = numberFormat(levels[i].spec());
                String fmt = val(source);
                String content = labelNumber(counts[i].active ? counts[i].value : counts[i].start, source, legal, language);
                String token = "%" + (i + 1);
                // Word 为生成的带圈、带括号和带点数字使用东亚字体。相同的字面常量或退回十进制时仍按原字体处理。
                if (marker.contains(token) && content.length() == 1 && content.charAt(0) >= '①' && content.charAt(0) <= '⒛'
                        && (fmt.equals("decimalEnclosedCircle") || fmt.equals("decimalEnclosedFullstop")
                        || fmt.equals("decimalEnclosedParen"))) eastAsianDigits = true;
                marker = marker.replace(token, content);
            }
        }
        return new Label(marker, spec, eastAsianDigits);
    }
}

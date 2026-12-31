package org.docplum.docx.internal.math;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Equation;
import org.docplum.docx.internal.model.Equation.Expr;
import org.docplum.docx.internal.model.Equation.Fence;
import org.docplum.docx.internal.model.Equation.Fraction;
import org.docplum.docx.internal.model.Equation.Matrix;
import org.docplum.docx.internal.model.Equation.Outline;
import org.docplum.docx.internal.model.Equation.Position;
import org.docplum.docx.internal.model.Equation.Radical;
import org.docplum.docx.internal.model.Equation.Role;
import org.docplum.docx.internal.model.Equation.Scripts;
import org.docplum.docx.internal.model.Equation.Sequence;
import org.docplum.docx.internal.model.Equation.Shift;
import org.docplum.docx.internal.model.Equation.Space;
import org.docplum.docx.internal.model.Equation.Token;
import org.docplum.docx.internal.model.Model.DistributedLabel;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.LayeredText;
import org.docplum.docx.internal.model.Model.Overstrike;
import org.docplum.docx.internal.model.Model.Ruby;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.TextStyle;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 仅解析旧式 EQ 域的排版语法。不能完整解释的域不输出指令碎片。 */
public final class LegacyEquation {
    private final String code;
    private final TextStyle style;
    private final char separator;
    private int pos;
    private boolean hasSwitch;

    private LegacyEquation(String code, TextStyle style) {
        this.code = code;
        this.style = style;
        separator = code.indexOf(';') >= 0 ? ';' : ',';
    }

    public record StyleChange(int offset, TextStyle style) {}

    public static Inline read(String instruction, TextStyle style, String link, List<StyleChange> changes,
                              boolean nested, List<Text> cache) {
        var parser = new LegacyEquation(instruction.stripTrailing(), style);
        try {
            parser.spaces();
            if (!parser.keyword().equals("eq")) return null;
            if (parser.code.regionMatches(true, parser.pos, "\\o", 0, 2)) {
                var layers = parser.overstrike(changes, link, !nested && cache.isEmpty());
                return cache.isEmpty() ? layers : distributed(layers, cache);
            }
            if (!cache.isEmpty()) return null;
            var value = parser.sequence(0);
            if (!parser.hasSwitch || parser.pos != parser.code.length()) return null;
            return new Equation(value, false, style, link, true);
        } catch (Invalid ignored) {
            return null;
        }
    }

    // 旧式均等分散用一层空格给出目标宽度。缓存只保存正文，逐字相同时保留其格式并补回宽度层。
    private static DistributedLabel distributed(LayeredText group, List<Text> cache) {
        if (!(group instanceof Overstrike) || !group.align().equals("justify") || group.layers().size() != 2) return null;
        var first = Lists.first(group.layers());
        var last = Lists.last(group.layers());
        boolean reversed = first.stream().allMatch(t -> t.value().isBlank());
        var padding = reversed ? first : last;
        if (!padding.stream().allMatch(t -> t.value().isBlank())) return null;
        var source = new StringBuilder();
        for (var t : reversed ? last : first) source.append(t.value());
        if (source.toString().isBlank()) return null;
        var shown = new StringBuilder();
        for (var t : cache) shown.append(t.value());
        if (source.compareTo(shown) != 0) return null;
        // 即使没有 w:bidi / w:rtl，文字本身也可能需要双向重排。
        var chars = shown.toString().toCharArray();
        if (java.text.Bidi.requiresBidi(chars, 0, chars.length)) return null;
        // 同一格式被拆成多个 run 时，按一串连续文字分散，避免复制时在 run 边界增加空格。
        var firstRun = Lists.first(cache);
        var content = cache.size() > 1 && cache.stream().allMatch(t -> t.style().equals(firstRun.style())
                && t.halfSpaces() == firstRun.halfSpaces())
                ? List.of(firstRun.part(shown.toString(), firstRun.halfSpaces())) : List.copyOf(cache);
        return new DistributedLabel(content, padding);
    }

    // 只接受完整的文字叠印。空格层用来指定宽度，不能 trim 或合并到上一层。
    private LayeredText overstrike(List<StyleChange> changes, String link, boolean allowStacked) throws Invalid {
        if (!take('\\') || !keyword().equals("o")) throw new Invalid();
        String align = "center";
        boolean explicit = take('\\');
        if (explicit) align = switch (keyword()) {
            case "al" -> "left";
            case "ar" -> "right";
            case "ac" -> "center";
            case "ad" -> "justify";
            default -> throw new Invalid();
        };
        if (!take('(')) throw new Invalid();
        // 旧式注音为分散对齐的上移文字和原位正文，双行标签为先上移再下移的两层文字。
        // 仅接受这两种完整结构，普通叠印仍不接受复合参数。
        boolean stacked = peek() == '\\';
        boolean distributed = stacked && align.equals("justify");
        // 子域指令不能拼成上下层。已有缓存时只允许普通叠印恢复宽度，移位的空格层不是补宽。
        // 上下层需要明确的逗号分隔。分号在不同地区还可能是文字，保留原有域结果。
        if (stacked && (!allowStacked || explicit && !distributed || separator != ',')) throw new Invalid();
        int raise = 0, lower = 0;
        var layers = new ArrayList<List<Text>>();
        var current = style;
        int next = 0;
        do {
            boolean first = layers.isEmpty();
            if (stacked && layers.size() == 2) throw new Invalid();
            // 分散对齐也能排双行标签。第二层是否有下移开关，决定首层是注音还是独立上移的文字。
            boolean moved = stacked && (first || !distributed || peek() == '\\');
            if (moved) {
                if (!take('\\') || !keyword().equals("s") || !take('\\')) throw new Invalid();
                String direction = keyword();
                if (direction.equals("up") && take('-')) direction = "do";
                if (!direction.equals(first ? "up" : "do")) throw new Invalid();
                int amount = number(-1);
                if (amount == 0 || !take('(')) throw new Invalid();
                if (first) raise = amount;
                else lower = amount;
            }
            int start = pos;
            // 复用参数边界。带转义或复合开关的参数不能用原指令偏移切分文字。
            if (!(sequence(1) instanceof Token t) || t.text().length() != pos - start
                    || t.text().codePoints().anyMatch(Character::isISOControl)) throw new Invalid();
            var layer = new ArrayList<Text>();
            while (start < pos) {
                while (next < changes.size() && changes.get(next).offset() <= start) current = changes.get(next++).style();
                if (current.hidden() || current.webHidden()) throw new Invalid();
                int end = next < changes.size() ? Math.min(pos, changes.get(next).offset()) : pos;
                layer.add(new Text(code.substring(start, end), current, link));
                start = end;
            }
            if (moved && !take(')')) throw new Invalid();
            layers.add(List.copyOf(layer));
        } while (take(separator));
        if (!take(')') || pos != code.length() || layers.size() < 2) throw new Invalid();
        if (!stacked) return new Overstrike(List.copyOf(layers), align);
        if (lower == 0) return new Ruby(List.of(Lists.last(layers), Lists.first(layers)), align, raise);
        return new Overstrike(List.of(shifted(Lists.first(layers), raise), shifted(Lists.last(layers), -lower)), align);
    }

    private static List<Text> shifted(List<Text> layer, int shift) {
        return layer.stream().map(t -> new Text(t.value(), t.style().shifted(shift), t.link())).toList();
    }

    private static final class Invalid extends Exception {}

    private char peek() { return pos < code.length() ? code.charAt(pos) : 0; }

    private boolean take(char c) {
        if (peek() != c) return false;
        pos++;
        return true;
    }

    private void spaces() {
        while (Character.isWhitespace(peek())) pos++;
    }

    private Token text(String s) { return new Token(s, Role.TEXT, style); }

    private Expr sequence(int depth) throws Invalid {
        var result = new ArrayList<Expr>();
        var literal = new StringBuilder();
        int parentheses = 0;
        while (pos < code.length()) {
            char c = peek();
            if (depth > 0 && parentheses == 0 && (c == ')' || c == separator)) break;
            pos++;
            if (c != '\\') {
                if (c == '(') parentheses++;
                if (c == ')' && --parentheses < 0) throw new Invalid();
                literal.append(c);
            } else if ("\\(),;".indexOf(peek()) >= 0) {
                literal.append(code.charAt(pos++));
            } else {
                if (!literal.isEmpty()) result.add(text(literal.toString()));
                literal.setLength(0);
                result.add(command(depth + 1));
                hasSwitch = true;
            }
        }
        if (parentheses != 0) throw new Invalid();
        if (!literal.isEmpty()) result.add(text(literal.toString()));
        return result.size() == 1 ? Lists.first(result) : new Sequence(List.copyOf(result));
    }

    private String keyword() throws Invalid {
        int start = pos;
        while (peek() >= 'a' && peek() <= 'z' || peek() >= 'A' && peek() <= 'Z') pos++;
        if (pos == start) throw new Invalid();
        var s = code.substring(start, pos).toLowerCase(Locale.ROOT);
        spaces();
        return s;
    }

    private int number(int fallback) throws Invalid {
        int start = pos, value = 0;
        while (peek() >= '0' && peek() <= '9') {
            value = 10 * value + code.charAt(pos++) - '0';
            if (value > Short.MAX_VALUE) throw new Invalid();
        }
        if (pos == start) {
            if (fallback < 0) throw new Invalid();
            return fallback;
        }
        spaces();
        return value;
    }

    private String bracket() throws Invalid {
        if (!take('\\') || pos >= code.length()) throw new Invalid();
        int cp = code.codePointAt(pos);
        pos += Character.charCount(cp);
        spaces();
        return Character.toString(cp);
    }

    private Expr command(int depth) throws Invalid {
        if (depth > 64) throw new Invalid();
        String op = keyword();
        int columns = 1, horizontal = 0, vertical = 0, offset = 0;
        String align = "center", left = "(", right = ")", sign = "∫";
        boolean underline = false, inline = false;
        var sides = new ArrayList<String>();
        while (take('\\')) {
            switch (op + "/" + keyword()) {
                case "a/al" -> align = "left";
                case "a/ac" -> align = "center";
                case "a/ar" -> align = "right";
                case "a/co" -> columns = number(-1);
                case "a/hs" -> horizontal = number(-1);
                case "a/vs" -> vertical = number(-1);
                case "b/lc" -> left = bracket();
                case "b/rc" -> right = bracket();
                case "b/bc" -> {
                    left = bracket();
                    right = switch (left) {
                        case "(" -> ")";
                        case "[" -> "]";
                        case "{" -> "}";
                        case "<" -> ">";
                        default -> left;
                    };
                }
                case "d/fo" -> offset = number(-1);
                case "d/li" -> underline = true;
                case "i/in" -> inline = true;
                case "i/pr" -> sign = "∏";
                case "i/su" -> sign = "∑";
                case "s/up" -> offset = number(2);
                case "s/do" -> offset = -number(2);
                case "x/to" -> sides.add("top");
                case "x/bo" -> sides.add("bottom");
                case "x/le" -> sides.add("left");
                case "x/ri" -> sides.add("right");
                default -> throw new Invalid();
            }
        }
        if (!take('(')) throw new Invalid();
        var args = new ArrayList<Expr>();
        do {
            args.add(sequence(depth));
        } while (take(separator));
        if (!take(')')) throw new Invalid();
        if (columns <= 0) throw new Invalid();
        int count = args.size();
        var first = Lists.first(args);
        var last = Lists.last(args);
        switch (op) {
            case "a" -> {
                var rows = new ArrayList<List<Expr>>();
                for (int j = 0; j < count; j += columns) {
                    rows.add(List.copyOf(args.subList(j, Math.min(j + columns, count))));
                }
                return new Matrix(List.copyOf(rows), align, horizontal, vertical);
            }
            case "b" -> {
                if (count == 1) return new Fence(new Token(left, Role.OPERATOR, style),
                        first, new Token(right, Role.OPERATOR, style), true);
            }
            case "d" -> {
                if (count == 1 && empty(first)) return new Space(offset, underline);
            }
            case "f" -> {
                if (count == 2) return new Fraction(first, last, "bar", style.color());
            }
            case "i" -> {
                if (count != 3) throw new Invalid();
                Token symbol = new Token(sign, Role.OPERATOR, style);
                Expr sub = empty(first) ? null : first, sup = empty(args.get(1)) ? null : args.get(1);
                var limits = new Scripts(symbol, sub, sup, inline ? Position.RIGHT : Position.ABOVE_BELOW);
                return new Sequence(List.of(limits, last));
            }
            case "l" -> {
                var list = new ArrayList<Expr>();
                for (var value : args) {
                    if (!list.isEmpty()) list.add(text(Character.toString(separator)));
                    list.add(value);
                }
                return new Sequence(List.copyOf(list));
            }
            case "r" -> {
                if (count <= 2) return new Radical(last, count == 1 ? null : first, style);
            }
            case "s" -> {
                if (count == 1) return new Shift(first, offset);
                if (offset == 0) return new Matrix(args.stream().map(List::of).toList(), "center", 0, 0);
            }
            case "x" -> {
                if (count == 1) return new Outline(first, sides.isEmpty()
                        ? List.of("left", "top", "right", "bottom") : List.copyOf(sides), List.of(), style.color());
            }
            default -> throw new Invalid();
        }
        throw new Invalid();
    }

    private static boolean empty(Expr value) {
        return value instanceof Sequence s && s.parts().isEmpty() || value instanceof Token t && t.text().isBlank();
    }
}

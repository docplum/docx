package org.docplum.docx.internal.model;

import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.text.TextStyle;

import java.util.List;
import java.util.Map;

/** OMML 的结构保留到输出阶段。根号、分数和上下标不提前展平为字符串。 */
public record Equation(Expr body, boolean display, TextStyle style, String link, boolean legacy,
                       String lineAlignment, Wrapping wrapping, boolean smallFractions) implements Inline {
    @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }

    public enum OperatorBreak { BEFORE, AFTER, REPEAT }
    public record Wrapping(OperatorBreak operator, String subtraction, float left, float right,
                           float indent, boolean wrapRight) {}

    public Equation(Expr body, boolean display, TextStyle style, String link, boolean legacy) {
        this(body, display, style, link, legacy, "", null, false);
    }

    public sealed interface Expr permits Sequence, Token, Scripts, Nary, Fraction, Radical, Fence, Matrix, Accent, Space,
            Shift, Phantom, Outline {
        <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E;
    }

    /** 节点只选择操作。子式的顺序、上下文和返回值由各后端决定。 */
    public interface Visitor<R, C, E extends Exception> {
        R visit(Sequence value, C context) throws E;
        R visit(Token value, C context) throws E;
        R visit(Scripts value, C context) throws E;
        R visit(Nary value, C context) throws E;
        R visit(Fraction value, C context) throws E;
        R visit(Radical value, C context) throws E;
        R visit(Fence value, C context) throws E;
        R visit(Matrix value, C context) throws E;
        R visit(Accent value, C context) throws E;
        R visit(Space value, C context) throws E;
        R visit(Shift value, C context) throws E;
        R visit(Phantom value, C context) throws E;
        R visit(Outline value, C context) throws E;
    }

    public record Sequence(List<Expr> parts, boolean function) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }

        public Sequence(List<Expr> parts) { this(parts, false); }
    }

    public enum Role { NUMBER, IDENTIFIER, OPERATOR, TEXT }
    public record Token(String text, Role role, TextStyle style, String script, boolean normal) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }

        public Token(String text, Role role, TextStyle style) { this(text, role, style, "roman", false); }

        // 拉丁、希腊字母和数字使用数学字母区。无对应字形时 PDF 仍可退回原字符。
        public int styled(int cp) {
            boolean bold = style.bold(), italic = style.italic();
            if (role == Role.NUMBER && cp >= '0' && cp <= '9') {
                int digits = switch (script) {
                    case "double-struck" -> 0x1d7d8;
                    case "sans-serif" -> bold ? 0x1d7ec : 0x1d7e2;
                    case "monospace" -> 0x1d7f6;
                    case "script", "fraktur" -> '0';
                    default -> bold ? 0x1d7ce : '0';
                };
                return digits + cp - '0';
            }
            if (role != Role.IDENTIFIER) return cp;
            if (cp >= 'A' && cp <= 'Z' || cp >= 'a' && cp <= 'z') {
                int index = cp <= 'Z' ? cp - 'A' : 26 + cp - 'a';
                return switch (script) {
                    case "double-struck" -> letter(cp, 0x1d538 + index, "CHNPQRZ", "ℂℍℕℙℚℝℤ");
                    case "monospace" -> 0x1d670 + index;
                    case "script" -> bold ? 0x1d4d0 + index
                            : letter(cp, 0x1d49c + index, "BEFHILMReglo", "ℬℰℱℋℐℒℳℛℯℊℓℴ");
                    case "fraktur" -> bold ? 0x1d56c + index : letter(cp, 0x1d504 + index, "CHIRZ", "ℭℌℑℜℨ");
                    case "sans-serif" -> 0x1d5a0 + (bold ? 52 : 0) + (italic ? 104 : 0) + index;
                    default -> {
                        if (!italic) yield bold ? 0x1d400 + index : cp;
                        if (!bold && cp == 'h') yield 'ℎ';
                        yield (bold ? 0x1d468 : 0x1d434) + index;
                    }
                };
            }
            int greek = switch (script) {
                case "double-struck", "monospace", "script", "fraktur" -> 0;
                case "sans-serif" -> !bold ? 0 : italic ? 0x1d790 : 0x1d756;
                default -> italic ? (bold ? 0x1d71c : 0x1d6e2) : (bold ? 0x1d6a8 : 0);
            };
            if (greek == 0) return cp;
            if (cp >= 'Α' && cp <= 'Ω' && cp != 0x3a2) return greek + cp - 'Α';
            if (cp >= 'α' && cp <= 'ω') return greek + 26 + cp - 'α';
            return cp;
        }

        // 数学字母区沿用早期已编码的符号，Word 的手写体小写 l 也使用 ℓ。
        private static int letter(int cp, int mapped, String originals, String symbols) {
            int i = originals.indexOf(cp);
            return i < 0 ? mapped : symbols.charAt(i);
        }
    }

    public enum Position { RIGHT, LEFT, ABOVE_BELOW }
    public record Scripts(Expr value, Expr sub, Expr sup, Position position) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }
    }

    public record Nary(Token symbol, Expr sub, Expr sup, boolean limits, boolean grow, Expr body) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }

        public static boolean integral(Token symbol) {
            if (symbol.text().isEmpty()) return false;
            int cp = symbol.text().codePointAt(0);
            return cp >= 0x222b && cp <= 0x2233;
        }
    }

    public record Fraction(Expr numerator, Expr denominator, String type, String color) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }
    }

    public record Radical(Expr value, Expr degree, TextStyle control) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }
    }

    public record Fence(Token start, Expr value, Token end, boolean grow) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }
    }

    public record Matrix(List<List<Expr>> rows, String align, int horizontal, int vertical,
                         int rowRule, int rowSpacing, boolean aligned, Map<Integer, Expr> labels) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }

        public Matrix(List<List<Expr>> rows, String align, int horizontal, int vertical,
                      int rowRule, int rowSpacing, boolean aligned) {
            this(rows, align, horizontal, vertical, rowRule, rowSpacing, aligned, Map.of());
        }

        public Matrix(List<List<Expr>> rows, String align, int horizontal, int vertical) {
            this(rows, align, horizontal, vertical, 0, 0, false);
        }

        public boolean numbered() { return !labels.isEmpty(); }

        // eqArr 的对齐点将一组分成右靠、左靠两列，末尾未配对的组居中。
        public String alignment(int column, int count) {
            if (!aligned) return align;
            if ((column & 1) != 0) return "left";
            return column + 1 == count ? "center" : "right";
        }
    }

    public record Space(int width, boolean underline) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }
    }

    public record Shift(Expr value, int rise) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }
    }

    public record Phantom(Expr value, boolean show, boolean zeroWidth, boolean zeroAscent, boolean zeroDescent)
            implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }
    }

    public record Outline(Expr value, List<String> sides, List<String> strikes, String color) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }
    }

    public record Accent(Expr value, Token mark, boolean below, boolean group, boolean markBase) implements Expr {
        @Override public <R, C, E extends Exception> R accept(Visitor<R, C, E> visitor, C context) throws E {
            return visitor.visit(this, context);
        }

        public Accent(Expr value, Token mark, boolean below) { this(value, mark, below, false, false); }
    }
}

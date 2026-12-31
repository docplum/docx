package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.InlineBox;
import org.docplum.docx.internal.export.pdf.PdfLayout.Painter;
import org.docplum.docx.internal.model.Equation;
import org.docplum.docx.internal.model.Equation.Accent;
import org.docplum.docx.internal.model.Equation.Expr;
import org.docplum.docx.internal.model.Equation.Fence;
import org.docplum.docx.internal.model.Equation.Fraction;
import org.docplum.docx.internal.model.Equation.Matrix;
import org.docplum.docx.internal.model.Equation.Nary;
import org.docplum.docx.internal.model.Equation.Outline;
import org.docplum.docx.internal.model.Equation.Phantom;
import org.docplum.docx.internal.model.Equation.Position;
import org.docplum.docx.internal.model.Equation.Radical;
import org.docplum.docx.internal.model.Equation.Role;
import org.docplum.docx.internal.model.Equation.Scripts;
import org.docplum.docx.internal.model.Equation.Sequence;
import org.docplum.docx.internal.model.Equation.Shift;
import org.docplum.docx.internal.model.Equation.Space;
import org.docplum.docx.internal.model.Equation.Token;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.typography.font.MathMetrics;
import org.docplum.docx.internal.typography.shaping.GlyphShape;

import org.apache.fontbox.ttf.OpenTypeFont;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 公式各子式使用同一基线坐标，向下为正。尺寸只取字形轮廓，不用数学字体为大算符预留的全行高度。 */
final class PdfMath implements Equation.Visitor<InlineBox, PdfMath.Level, IOException> {
    record Level(int depth, boolean display) {
        static final Level INLINE = new Level(0, false);
        static final Level DISPLAY = new Level(0, true);

        Level at(int depth, boolean display) {
            if (this.depth == depth && this.display == display) return this;
            if (depth == 0) return display ? DISPLAY : INLINE;
            return new Level(depth, display);
        }
    }

    private static final class Row {
        private final List<Painter> painters = new ArrayList<>();
        float width, up, down;

        void place(InlineBox b, float x, float y) {
            width = Math.max(width, x + b.width());
            up = Math.max(up, b.up() - y);
            down = Math.max(down, b.down() + y);
            painters.add((c, l, base) -> b.painter().draw(c, l + x, base + y));
        }

        void append(InlineBox b) { place(b, width, 0); }

        void center(InlineBox b, float width, float y) {
            place(b, (width - b.width()) / 2, y);
        }

        void rule(float x, float y, float length, Edge edge) {
            painters.add((c, l, base) -> c.stroke(l + x, base + y, l + x + length, base + y, edge));
            up = Math.max(up, edge.width() / 2 - y);
            down = Math.max(down, edge.width() / 2 + y);
        }

        InlineBox finish() {
            return new InlineBox(width, up, down, (canvas, x, y) -> {
                for (var painter : painters) painter.draw(canvas, x, y);
            });
        }
    }

    private final Equation equation;
    private final PdfFonts fonts;
    private final MathMetrics metrics;
    private final float textUp, textDown;
    private boolean cramped;
    private boolean underAccent;
    private boolean expandedRows;
    private float rowScale = 1;

    PdfMath(Equation equation, PdfFonts fonts) throws IOException {
        this.equation = equation;
        this.fonts = fonts;
        metrics = fonts.math(equation.style());
        // 旧式 EQ 的矩阵、上下限和分式按正文字体的整行排版，不用 OMML 的脚标缩放。
        if (equation.legacy()) {
            var line = fonts.glyph(' ', equation.style());
            textUp = line.ascent() * equation.style().fontSize();
            textDown = line.descent() * equation.style().fontSize();
        } else {
            textUp = textDown = 0;
        }
    }

    // 即使本页无需收紧，换到净高更小的页面后也必须重新检查行距。
    boolean usesHeight() { return expandedRows; }

    List<InlineBox> layout(float height) throws IOException {
        var parts = layout();
        if (!expandedRows || height <= 0) return parts;
        // 行距本身已超过整页时，按可用高度同比收紧行间空白，保留操作数的字号和最小净距。
        // 嵌套分式等可能占用两端预留的行框，此时再退回单倍行距。
        float available = height - em(0) * metrics.leading();
        float required = 0;
        for (var part : parts) required = Math.max(required, part.height());
        if (required <= available) return parts;
        rowScale = Math.max(0, (available - 2 * em(0)) / required);
        parts = layout();
        if (rowScale == 0 || parts.stream().noneMatch(part -> part.height() > available)) return parts;
        rowScale = 0;
        return layout();
    }

    private List<InlineBox> layout() throws IOException {
        var mode = equation.display() ? Level.DISPLAY : Level.INLINE;
        if (equation.body() instanceof Sequence seq) {
            var parts = new ArrayList<InlineBox>();
            var tail = sequence(seq, mode, parts);
            parts.add(tail.box());
            return parts;
        }
        return List.of(measure(equation.body(), mode));
    }

    private float em(int depth) {
        return scaled(equation.style().size(), depth);
    }

    private float scaled(float size, int depth) {
        return depth == 0 ? size : Math.max(.5f, (float) Math.floor(size * metrics.script(depth) * 2) / 2);
    }

    // 分母、下标和根号内部的上标少上移一些。仅当前子式及其子节点继承这一状态。
    private InlineBox cramped(Expr expr, Level mode) throws IOException {
        boolean prior = cramped;
        cramped = true;
        try {
            return measure(expr, mode);
        } finally {
            cramped = prior;
        }

    }

    private InlineBox measure(Expr expr, Level mode) throws IOException {
        return expr == null ? InlineBox.EMPTY : expr.accept(this, mode);
    }

    @Override public InlineBox visit(Token t, Level mode) throws IOException {
        return token(t, mode.depth);
    }

    @Override public InlineBox visit(Sequence s, Level mode) throws IOException {
        return sequence(s, mode, null).box();
    }

    @Override public InlineBox visit(Scripts s, Level mode) throws IOException {
        return scripts(s, mode).box();
    }

    @Override public InlineBox visit(Fence f, Level mode) throws IOException {
        return fence(f, mode, false).box();
    }

    @Override public InlineBox visit(Space s, Level mode) {
        var row = new Row();
        row.width = s.width();
        if (s.underline()) row.rule(0, 0, s.width(), pen(.5f));
        return row.finish();
    }

    @Override public InlineBox visit(Shift s, Level mode) throws IOException {
        var row = new Row();
        row.place(measure(s.value(), mode), 0, -s.rise());
        return row.finish();
    }

    @Override public InlineBox visit(Phantom p, Level mode) throws IOException {
        // 隐藏的子式仍参与度量，各方向的零尺寸属性独立生效。
        var body = measure(p.value(), mode);
        return new InlineBox(p.zeroWidth() ? 0 : body.width(), p.zeroAscent() ? 0 : body.up(),
                p.zeroDescent() ? 0 : body.down(), p.show() ? body.painter() : InlineBox.EMPTY.painter());
    }

    private boolean textFace(Token t) {
        return !equation.legacy() && ordinary(t)
                && !t.style().fonts().ascii().equalsIgnoreCase(equation.style().fonts().ascii());
    }

    private TextStyle tokenStyle(Token t, int depth) {
        var style = t.style();
        float size = scaled(style.size(), depth);
        if (textFace(t)) return style.scaled(size / style.size());
        return mathStyle(style, size, style.color());
    }

    private static TextStyle mathStyle(TextStyle style, float size, String color) {
        return new TextStyle(style.fonts(), size, color, style.shading(),
                false, false, style.decoration(), "baseline", 0, 0, 0, ParagraphStyle.CharGrid.NONE, false, false, TextStyle.Capitals.NORMAL, 1);
    }

    // 只替换同字体的数学字形，保留原始 ToUnicode。m:nor 文本不走这里。
    private int mathGlyph(PdfFonts.Glyph glyph, int cp, int depth, boolean vector) throws IOException {
        int id = glyph.id();
        int mapped = switch (cp) {
            case '\'' -> '′';
            case '*' -> '∗';
            case 0x1d456 -> vector ? 0x1d6a4 : 0;
            case 0x1d457 -> vector ? 0x1d6a5 : 0;
            default -> 0;
        };
        if (mapped != 0) {
            int alternate = glyph.source().getUnicodeCmapLookup().getGlyphId(mapped);
            if (alternate != 0) id = alternate;
        }
        return fonts.math(glyph.source()).scriptGlyph(id, depth);
    }

    private InlineBox token(Token t, int depth) throws IOException {
        return token(t, depth, true);
    }

    private InlineBox token(Token t, int depth, boolean terminal) throws IOException {
        var row = new Row();
        var style = t.style();
        var regular = tokenStyle(t, depth);
        float size = regular.size();
        // m:nor 以及旧格式中的普通文字使用自然语言的塑形结果。数学算符和伸展字形仍由数学字体定位。
        if (t.role() == Role.TEXT) {
            var run = fonts.text.line(t.text(), style.scaled(size / style.size()));
            if (equation.legacy()) {
                row.up = textUp;
                row.down = textDown;
            }
            for (var placed : run.glyphs()) {
                var atom = placed.atom();
                row.place(textInk(atom), placed.x(), 0);
            }
            row.width = run.width();
            return row.finish();
        }
        for (int i = 0; i < t.text().length();) {
            int cp = t.text().codePointAt(i);
            i += Character.charCount(cp);
            int mapped = t.styled(cp);
            var glyph = fonts.find(mapped, regular);
            if (glyph == null) {
                var original = style.scaled(size / style.size());
                row.append(glyph(cp, fonts.glyph(cp, original), original));
            } else {
                var face = equation.legacy() ? null : fonts.math(glyph.source());
                // 与结构控制字号不同时，Word 仍缩小字号，但不用数学脚标变体和字偶调整。
                boolean matched = style.size() == equation.style().size();
                int id = face == null ? glyph.id() : mathGlyph(glyph, mapped, matched ? depth : 0, underAccent);
                row.append(glyph(mapped, glyph, regular, id));
                if (terminal && matched && i == t.text().length() && face != null && t.role() == Role.IDENTIFIER) {
                    row.width += size * face.italicCorrection(id);
                }
            }
        }
        return row.finish();
    }

    private InlineBox textInk(PdfText.Atom atom) throws IOException {
        var glyph = atom.glyph();
        var style = atom.textStyle();
        if (atom.shape() == null) return ink(atom.token(), glyph, style);
        // 簇可能包含偏移的附标或重排过的字形，不能只取第一个码位的外接框。
        var font = glyph.source();
        var cff = font instanceof OpenTypeFont ot && ot.isPostScript() ? ot.getCFF().getFont() : null;
        var bounds = atom.shape().encoded().form().outline(font, cff).getBounds2D();
        float scale = style.fontSize() / 1000;
        return ink(atom.token(), glyph, style, (float) bounds.getMaxY() * scale, (float) -bounds.getMinY() * scale);
    }

    private InlineBox glyph(int cp, PdfFonts.Glyph glyph, TextStyle style) throws IOException {
        return glyph(cp, glyph, style, glyph.id());
    }

    private InlineBox glyph(int cp, PdfFonts.Glyph original, TextStyle style, int gid) throws IOException {
        var glyph = original;
        String text = Character.toString(cp);
        if (gid != original.id() && gid > 0 && gid < original.source().getNumberOfGlyphs()) {
            var variant = fonts.mathVariant(text, original.source(), gid);
            glyph = original.shaped(variant, gid);
            text = variant.encoded().token();
        }
        return ink(text, glyph, style);
    }

    private InlineBox ink(String text, PdfFonts.Glyph glyph, TextStyle style) throws IOException {
        var font = glyph.source();
        float size = style.fontSize();
        int id = glyph.id();
        float scale = size / font.getUnitsPerEm();
        float up, down;
        if (glyph.missingSymbol()) {
            up = Model.PrivateSymbol.HEIGHT * size;
            down = 0;
        } else if (font instanceof OpenTypeFont ot && ot.isPostScript()) {
            var bounds = GlyphShape.path(ot.getCFF().getFont(), id).getBounds2D();
            up = (float) bounds.getMaxY() * scale;
            down = (float) -bounds.getMinY() * scale;
        } else {
            var ink = font.getGlyph().getGlyph(id);
            up = ink == null ? 0 : ink.getYMaximum() * scale;
            down = ink == null ? 0 : -ink.getYMinimum() * scale;
        }
        return ink(text, glyph, style, up, down);
    }

    private InlineBox ink(String text, PdfFonts.Glyph glyph, TextStyle style, float up, float down) {
        float width = style.advance(glyph.em());
        // 首项底色已经由行布局覆盖整个公式。重复绘制会让后画的脚标底色盖住相邻字形。
        var inkStyle = !equation.legacy() && !style.shading().isEmpty() && style.shading().equals(equation.style().shading())
                ? style.withoutShading() : style;
        return new InlineBox(width, up, down, (canvas, x, y) ->
                canvas.text(text, glyph, inkStyle, equation.link(), x, y, width, 0));
    }

    private InlineBox symbol(String text, int depth) throws IOException {
        return token(new Token(text, Role.OPERATOR, equation.style()), depth);
    }

    // 脚标按字体指定的伸展标记避让。相邻操作数留白另看定界符要求的高度。
    private record Measured(InlineBox box, boolean extended, boolean large) {
        Measured(InlineBox box, boolean extended) { this(box, extended, false); }
    }

    // 只在最外层收集算符断点，分式、根式和脚标内部不能拆开。
    // 复合基式末尾的定界符决定右侧脚标是否需要避让。
    private Measured sequence(Sequence seq, Level mode, List<InlineBox> breaks) throws IOException {
        return sequence(seq, mode, breaks, null);

    }

    private Measured sequence(Sequence seq, Level mode, List<InlineBox> breaks, int[] columns)
            throws IOException {
        int depth = mode.depth;
        boolean extended = false;
        var row = new Row();
        var parts = seq.parts();
        boolean operand = false;
        boolean priorLarge = false;
        float thin = depth == 0 ? em(depth) / 6 : 0;
        for (int i = 0; i < parts.size(); i++) {
            // 整行共用算符上下文，只在对齐点截取已量好的片段。连续点保留空列。
            while (columns != null && breaks.size() < columns.length && columns[breaks.size()] <= i) {
                breaks.add(row.finish());
                row = new Row();
            }
            var expr = parts.get(i);
            var before = i > 0 ? parts.get(i - 1) : null;
            var after = i + 1 < parts.size() ? parts.get(i + 1) : null;
            String op = operator(expr);
            if (op.equals("\u2061")) {
                // APPLY FUNCTION 不显示占位字形，函数名紧接括号时也不留空。
                if (!(after instanceof Fence) && !operator(after).equals("(")) row.width += thin;
                operand = false;
                continue;
            }
            // 用同一份量算结果决定字距、脚标避让和最终绘制，多个参数的括号也能按实际高度留白。
            var delimiter = expr instanceof Fence f ? fence(f, mode, false) : null;
            boolean large = delimiter != null && delimiter.large();
            boolean dots = op.equals("…") || op.equals("⋯");
            String next = operator(after);
            // 乘除类算符两侧独立留白。正负号处于开头、关系符后或右括号、标点前时不加间距。
            boolean sign = op.equals("+") || op.equals("−") || op.equals("±") || op.equals("∓");
            boolean infix = sign && operand && !relation(next) && (next.isEmpty() || !")]}⟩,;:".contains(next));
            int units = relation(op) ? 5 : binary(op) || infix ? 4 : 0;
            // 相邻关系符只在外侧留白。等号右边的正负号仍属于右侧表达式。
            float pad = depth == 0 ? em(depth) * units / 18 : 0;
            float left = before == null || suppressesGap(before, true, op) ? 0 : pad;
            float right = after == null || suppressesGap(after, false, op) ? 0 : pad;
            boolean cut = columns == null && breaks != null && units > 0 && after != null;
            if (cut && equation.wrapping() != null && operand && expr instanceof Token symbol) {
                breaks.add(breakpoint(row.finish(), symbol, left, right, relation(op) ? 3 : infix ? 2 : 1));
                row = new Row();
                operand = priorLarge = extended = false;
                continue;
            }
            if (before != null) {
                row.width += left;
                if (seq.function()) {
                    if (large || expr instanceof Fraction) row.width += thin;
                    else if (delimiter == null) row.width += em(depth) / 6;
                } else if (!equation.legacy()) {
                    // 函数名前的细空格在脚标中仍保留，函数后的普通操作数则遵守脚标紧排。
                    if (expr instanceof Sequence fn && fn.function() && (factor(before) || before instanceof Fraction
                            || before instanceof Token t && t.text().isBlank())) row.width += em(depth) / 6;
                    else if (factor(before) && (spaced(expr, large) || dots)
                            || spaced(before, priorLarge) && factor(expr)
                            || before instanceof Fraction && fractionSpace(parts, i)) row.width += thin;
                }
            }
            if (op.equals("…") && (relation(operator(before)) || operator(before).equals("+")
                    || operator(before).equals("−"))) row.append(centeredDots((Token) expr, depth));
            else if (expr instanceof Token t && ordinary(after)) row.append(token(t, depth, false));
            else if (delimiter != null) row.append(delimiter.box());
            else row.append(measure(expr, mode));
            priorLarge = large;
            extended = delimiter != null && delimiter.extended();
            if (after != null) {
                if (dots && !relation(next)) {
                    row.width += thin;
                    if (next.equals(",") && spacesAfter(parts, i + 1) == 2) row.width += thin;
                }
                row.width += right;
                if (op.equals(";")) row.width += thin;
                if (op.equals(":") && !binary(next) && !(after instanceof Token t && t.text().startsWith(" "))) {
                    row.width += thin;
                }
                if (op.equals(",") || op.equals(".")) {
                    int count = spacesAfter(parts, i);
                    if (op.equals(",") && count == 2) {
                        // 逗号后双空格的宽度取决于显示层级，与该公式能否折行无关。
                        // 独立式留两字宽，行内式留半字宽，脚标内省略。
                        row.width += (mode.display ? 12 : 3) * thin;
                        i += 2;
                    } else if (count < 2 && !(plainNumber(before) && plainNumber(after))
                            && !(after instanceof Token t && t.normal() && t.text().startsWith(" "))) {
                        row.width += thin;
                        i += count;
                    }
                }
                if (cut && equation.wrapping() == null) {
                    breaks.add(row.finish());
                    row = new Row();
                }
            }
            operand = op.isEmpty() || dots || prefix(op) || ")]}⟩〗!∞".contains(op);
        }
        return new Measured(row.finish(), extended);

    }

    private InlineBox breakpoint(InlineBox body, Token symbol, float left, float right, int rank) throws IOException {
        var settings = equation.wrapping();
        var sign = token(symbol, 0);
        InlineBox end = settings.operator() == Equation.OperatorBreak.BEFORE ? null : sign;
        InlineBox start = settings.operator() == Equation.OperatorBreak.AFTER ? null : sign;
        if (settings.operator() == Equation.OperatorBreak.REPEAT && symbol.text().equals("−")) {
            if (settings.subtraction().equals("+-")) end = token(new Token("+", Role.OPERATOR, symbol.style()), 0);
            if (settings.subtraction().equals("-+")) start = token(new Token("+", Role.OPERATOR, symbol.style()), 0);
        }
        return DisplayMath.part(body, sign, left, right, end, start, rank);
    }

    private static int spacesAfter(List<Expr> parts, int i) {
        int count = 0;
        while (++i < parts.size() && parts.get(i) instanceof Token t && !t.normal() && t.text().equals(" ")) count++;
        return count;
    }

    // 分式右侧的分隔符、单位前的空白或不换行空格仍留细空格。只有末尾普通空格时不加宽。
    private static boolean fractionSpace(List<Expr> parts, int i) {
        if (!(parts.get(i) instanceof Token t) || t.normal()) return false;
        return t.role() == Role.OPERATOR && ",.;:".contains(t.text())
                || t.text().equals("\u00a0") || t.text().equals(" ") && i + spacesAfter(parts, i - 1) < parts.size();
    }

    // 加减号及关系符右侧的省略号使用轴线字形，复制文字时保留原编码。
    private InlineBox centeredDots(Token dots, int depth) throws IOException {
        var style = tokenStyle(dots, depth);
        var centered = fonts.find('⋯', style);
        var original = fonts.find('…', style);
        return original != null && centered != null && original.source() == centered.source()
                ? glyph('…', original, style, centered.id()) : token(dots, depth);
    }

    private String operator(Expr expr) {
        if (!(expr instanceof Token t) || t.role() != Role.OPERATOR) return "";
        // Unicode 上下标数字和独立的数学量符号仍是操作数。带上下限的运算由 Nary 处理。
        if (!equation.legacy() && t.text().length() == 1
                && "⁰¹²³⁴⁵⁶⁷⁸⁹₀₁₂₃₄₅₆₇₈₉∅∂∏∑%‰".contains(t.text())) return "";
        return t.text();
    }

    private static boolean binary(String op) {
        return !op.isEmpty() && "×÷·⋅∙•∗∘⋆⊗∪∩*".contains(op);
    }

    private static boolean relation(String op) {
        return !op.isEmpty() && "=≠≤≥<>≈≡∈∉→↔⇒⇏⋩↻⇔⟹⟸⟺∴∵".contains(op);
    }

    // 数学字母区的粗体、双线体数字之间，标点仍留细空格。
    private static boolean plainNumber(Expr expr) {
        if (!(expr instanceof Token t) || t.role() != Role.NUMBER) return false;
        int cp = t.text().codePointAt(0);
        return cp == t.styled(cp);
    }

    private static boolean ordinary(Expr expr) {
        return expr instanceof Token t && (t.role() == Role.IDENTIFIER || t.role() == Role.NUMBER);
    }

    private static Expr trailing(Expr expr) {
        return expr instanceof Sequence seq && !seq.parts().isEmpty() ? Lists.last(seq.parts()) : expr;
    }

    private static boolean factor(Expr expr) {
        return ordinary(expr) || expr instanceof Scripts || expr instanceof Fence
                || expr instanceof Sequence seq && seq.function();
    }

    private static boolean spaced(Expr expr, boolean extended) {
        return extended || expr instanceof Fraction || expr instanceof Nary
                || expr instanceof Sequence seq && seq.function();
    }

    // 前缀算符与跟随的关系符相接，遇到加减乘除仍能组成可断的二元运算。
    private boolean prefix(String op) {
        return !equation.legacy() && op.length() == 1 && "∀∃∇∆".contains(op);
    }

    private boolean suppressesGap(Expr expr, boolean previous, String neighbor) {
        if (!(expr instanceof Token t)) return false;
        if (t.normal() && t.text().isBlank()) return true;
        String op = operator(t);
        if (prefix(op)) return previous && relation(neighbor);
        return !op.isEmpty() && !(previous ? ")]}⟩〗!∞" : "([{⟨〖∞+−±∓…⋯√∃∑∅").contains(op);
    }

    @Override public InlineBox visit(Nary op, Level mode) throws IOException {
        int depth = mode.depth;
        boolean display = mode.display;
        float em = em(depth);
        var delimiter = op.body() instanceof Fence f ? fence(f, mode, false) : null;
        var operand = delimiter == null ? measure(op.body(), mode) : delimiter.box();
        var symbol = op.symbol();
        String text = symbol.text();
        float correction = 0;
        boolean extended = false;
        InlineBox base;
        if (text.codePointCount(0, text.length()) == 1) {
            int cp = text.codePointAt(0);
            var style = symbol.style().scaled(em / symbol.style().size());
            var glyph = fonts.glyph(cp, style);
            var face = fonts.math(glyph.source());
            float target = display ? face.operatorHeight(Nary.integral(symbol)) : 0;
            if (op.grow() && em > 0) {
                target = Math.max(target, delimiterHeight(operand, em, false) / em);
            }
            int id = face.verticalGlyph(glyph.id(), target);
            base = glyph(cp, glyph, style, id);
            if (display && id == glyph.id() && !glyph.missingSymbol()) base = stretch(base, em * 1.25f);
            extended = face.extended(id);
            correction = em * face.italicCorrection(id);
        } else base = token(symbol, depth);
        // 整个符号按数学轴居中。下限与上限相对同一基线计算，不能各自移动算符。
        var sign = new Row();
        sign.place(base, 0, (base.up() - base.down()) / 2 - em * metrics.axis());
        var row = new Row();
        var s = new Scripts(symbol, op.sub(), op.sup(), op.limits() ? Position.ABOVE_BELOW : Position.RIGHT);
        row.append(limits(s, sign.finish(), depth, extended, correction, null));
        // 右侧脚标与分式、展开的行内括号之间仍要留细空格，简单括号则紧跟脚标。
        if (op.limits() || op.sub() == null && op.sup() == null || !extended && delimiter == null
                || spaced(op.body(), delimiter != null && delimiter.large())
                || delimiter != null && !display && op.grow() && extended) row.width += em / 6;
        row.append(operand);
        return row.finish();

    }

    private record Letter(MathMetrics face, int id, float size, boolean vector, boolean matched) {
        float shift(MathMetrics.Corner corner, float height) {
            return matched ? size * face.kern(id, corner, height / size) : 0;
        }

        float correction() {
            return matched ? size * face.italicCorrection(id) : 0;
        }
    }

    private Letter single(Expr expr, int depth) throws IOException {
        boolean vector = expr instanceof Accent a && a.mark().text().equals("\u20d7") && accentGlyph(a, depth) != null;
        if (vector) expr = ((Accent) expr).value();
        if (!(expr instanceof Token t) || t.role() == Role.TEXT || t.text().codePointCount(0, t.text().length()) != 1) {
            return null;
        }
        var style = tokenStyle(t, depth);
        int cp = t.styled(t.text().codePointAt(0));
        var glyph = fonts.find(cp, style);
        if (glyph == null || style.size() <= 0) return null;
        var face = fonts.math(glyph.source());
        boolean matched = t.style().size() == equation.style().size();
        return new Letter(face, mathGlyph(glyph, cp, matched ? depth : 0, underAccent || vector), style.size(), vector, matched);
    }

    // OpenType MATH 在脚标与主体相邻的两个高度取较小字偶距。组合子式按盒子处理。
    private float scriptShift(Letter base, Expr child, int depth, boolean above,
                              float baseline, float baseEdge, float childEdge) throws IOException {
        var letter = single(child, depth + 1);
        var right = above ? MathMetrics.Corner.TOP_RIGHT : MathMetrics.Corner.BOTTOM_RIGHT;
        var left = above ? MathMetrics.Corner.BOTTOM_LEFT : MathMetrics.Corner.TOP_LEFT;
        float x = base.shift(right, baseEdge);
        float y = base.shift(right, baseline + childEdge);
        if (letter != null) {
            x += letter.shift(left, baseEdge - baseline);
            y += letter.shift(left, childEdge);
        }
        // 箭头不改变主体字母右侧的脚标起点。组合式按脚标靠近主体的一边取字偶距。
        float shift = base.vector() ? y : Math.min(x, y);
        return shift + (above ? base.correction() : 0);
    }

    // 前置脚标和未伸出底字的上下限不改变右侧字形。外层脚标仍需按底字的斜度和字偶距放置。
    private record ScriptBase(InlineBox box, Letter letter) {}

    private ScriptBase scripts(Scripts s, Level mode) throws IOException {
        int depth = mode.depth;
        if (equation.legacy()) {
            var base = measure(s.value(), mode);
            return new ScriptBase(legacyLimits(s, base, em(depth)), null);
        }
        InlineBox base;
        Letter letter;
        boolean extended = false;
        if (s.value() instanceof Fence f) {
            var measured = fence(f, mode, s.position() == Position.LEFT);
            base = measured.box();
            extended = measured.extended();
            letter = null;
        } else if (s.position() == Position.RIGHT && s.value() instanceof Sequence seq) {
            var measured = sequence(seq, mode, null);
            base = measured.box();
            extended = measured.extended();
            letter = null;
        } else if (s.value() instanceof Scripts child) {
            var inner = scripts(child, mode);
            base = inner.box();
            letter = inner.letter();
        } else {
            letter = single(s.value(), depth);
            base = letter != null && s.position() == Position.RIGHT && s.value() instanceof Token t
                    ? token(t, depth, false) : measure(s.value(), mode);
        }
        if (letter != null && s.position() == Position.RIGHT && (s.value() instanceof Scripts || letter.vector())) {
            float correction = letter.correction();
            base = new InlineBox(base.width() - correction, base.up(), base.down(), base.painter());
        }
        var row = new Row();
        float gap = s.sub() == null && s.sup() == null ? 0 : metrics.afterScript() * em(depth);
        if (s.position() == Position.LEFT) row.width = gap;
        row.append(limits(s, base, depth, extended, 0, letter));
        if (s.position() == Position.RIGHT) row.width += gap;
        if (s.position() == Position.RIGHT || s.position() == Position.ABOVE_BELOW && row.width > base.width()
                || s.value() instanceof Token t && t.role() != Role.IDENTIFIER) {
            letter = null;
        }
        return new ScriptBase(row.finish(), letter);

    }

    private InlineBox limits(Scripts s, InlineBox base, int depth, boolean extended, float correction,
                             Letter letter) throws IOException {
        if (s.sub() == null && s.sup() == null) return base;
        float em = em(depth);
        var script = new Level(depth + 1, false);
        var sup = measure(s.sup(), script);
        var sub = cramped(s.sub(), script);
        var row = new Row();
        if (s.position() == Position.ABOVE_BELOW) {
            if (letter != null && Math.max(sup.width(), sub.width()) + letter.correction() <= base.width()) {
                correction = letter.correction();
            }
            float center = Math.max(base.width(), Math.max(sup.width() - correction, sub.width() + correction));
            row.center(base, center, 0);
            // Word 把上限的最小抬升量留在字面下方。分母、根式和字母下伸部都要另计。
            float up = em * Math.max(metrics.upperLimitRise(), metrics.limitGap()) + sup.down();
            float down = Math.max(em * metrics.lowerLimitDrop(), em * metrics.lowerLimitGap() + sub.up());
            if (s.sup() != null) row.center(sup, center + correction, -base.up() - up);
            if (s.sub() != null) row.center(sub, center - correction, base.down() + down);
        } else {
            float up = Math.max(em * metrics.superscript(cramped), em * metrics.superscriptMin() + sup.down());
            // 叠加上下限与左右脚标共用主体的基线，不能把上限当作下一级的字面再抬高。
            boolean tall = extended || s.value() instanceof Fraction || s.value() instanceof Matrix
                    || s.value() instanceof Radical;
            // 西文字体、伸展的括号和已有上标按字面让位，普通括号沿用数学基线。
            var last = trailing(s.value());
            if (tall || s.value() instanceof Scripts prior && prior.position() == Position.RIGHT && prior.sup() != null
                    || s.value() instanceof Token t && t.style().size() > equation.style().size()
                    || last instanceof Token end && textFace(end)) {
                up = Math.max(up, base.up() - em * metrics.baselineDrop());
            }
            float down = Math.max(em * metrics.subscript(), sub.up() - em * metrics.subscriptMax());
            if (tall) down = Math.max(down, base.down() + em * metrics.subscriptDrop());
            if (s.sub() != null && s.sup() != null) {
                float extra = Math.max(0, sub.up() + sup.down() + em * metrics.scriptGap() - up - down);
                up += extra / 2;
                down += extra / 2;
            }
            boolean left = s.position() == Position.LEFT;
            float side = Math.max(sup.width(), sub.width());
            row.place(base, left ? side : 0, 0);
            if (s.sup() != null) {
                float shift = letter == null ? 0 : scriptShift(letter, s.sup(), depth, true, up, base.up(), -sup.down());
                row.place(sup, left ? side - sup.width() : base.width() + shift, -up);
            }
            if (s.sub() != null) {
                float shift = letter == null ? -correction : scriptShift(letter, s.sub(), depth, false, -down, -base.down(), sub.up());
                row.place(sub, left ? side - sub.width() : base.width() + shift, down);
            }
        }
        return row.finish();
    }

    private Edge pen(float width) {
        return new Edge(width, equation.style().color());
    }

    private InlineBox legacyLimits(Scripts s, InlineBox sign, float em) throws IOException {
        var sup = measure(s.sup(), Level.INLINE);
        var sub = measure(s.sub(), Level.INLINE);
        boolean integral = s.value() instanceof Token t && t.text().equals("∫");
        float line = textUp + textDown;
        var row = new Row();
        var base = stretch(sign, integral ? line + .8f * em : em);
        float center = (base.up() - base.down()) / 2 - em / 4;
        if (s.position() == Position.RIGHT) {
            row.place(base, 0, center);
            if (s.sup() != null) row.place(sup, base.width(), -em / 3);
            if (s.sub() != null) row.place(sub, base.width(), em * .6f);
        } else {
            float width = Math.max(base.width(), Math.max(sup.width(), sub.width()));
            row.center(base, width, center);
            if (s.sup() != null) row.center(sup, width, -Math.max(line, base.up() - center + sup.down()));
            if (s.sub() != null) row.center(sub, width, Math.max(line, base.down() + center + sub.up()));
            // 居中的上下限允许伸到后续被积式的上方或下方。
            row.width = (width + base.width()) / 2;
        }
        return row.finish();
    }

    @Override public InlineBox visit(Fraction f, Level mode) throws IOException {
        int depth = mode.depth;
        boolean display = mode.display;
        float em = em(depth);
        boolean linear = f.type().equals("lin"), skewed = f.type().equals("skw");
        // 显示式启用 smallFrac 时，非展示层的分子分母也使用下一级字号。
        boolean compact = f.type().equals("noBar") ? !display : !equation.display() || equation.smallFractions() && !display;
        int level = compact && !linear && !skewed && !equation.legacy() ? depth + 1 : depth;
        var operand = mode.at(level, display && linear);
        var num = measure(f.numerator(), operand);
        var den = cramped(f.denominator(), operand);
        if (skewed && !equation.legacy() && metrics.available() && em > 0) {
            var style = mathStyle(equation.style(), em, f.color());
            var slash = fonts.find('⁄', style);
            if (slash != null) return skewedFraction(num, den, style, slash);
        }
        var row = new Row();
        if (linear || skewed) {
            row.place(num, 0, skewed ? -em * .35f : 0);
            String slash = fonts.find('⁄', equation.style()) == null ? "/" : "⁄";
            var separator = symbol(slash, depth);
            float shift = linear && !equation.legacy() ? (separator.up() - separator.down()) / 2 - em * metrics.axis() : 0;
            row.place(separator, row.width, shift);
            row.place(den, row.width, skewed ? em * .15f : 0);
            return row.finish();
        }
        if (equation.legacy()) {
            float axis = em * .43f;
            row.width = Math.max(num.width(), den.width());
            row.center(num, row.width, -(axis + .25f + num.down()));
            row.center(den, row.width, den.up() + .25f - axis);
            row.rule(0, -axis, row.width, pen(.5f));
            return row.finish();
        }
        float axis = em * metrics.axis();
        float rule = f.type().equals("noBar") ? 0 : em * metrics.fractionRule();
        float up, down;
        if (rule == 0) {
            up = em * metrics.stackUp(display);
            down = em * metrics.stackDown(display);
            float extra = Math.max(0, em * metrics.stackGap(display) + num.down() + den.up() - up - down);
            up += extra / 2;
            down += extra / 2;
        } else {
            up = Math.max(em * metrics.fractionUp(display),
                    axis + rule / 2 + em * metrics.numeratorGap(display) + num.down());
            down = Math.max(em * metrics.fractionDown(display),
                    den.up() - axis + rule / 2 + em * metrics.denominatorGap(display));
        }
        // 只有内外两道分数线都存在时，外层横线才在两端各延长十分之一 em。
        row.width = Math.max(num.width() + (rule > 0 && hasBar(f.numerator()) ? em * .2f : 0),
                den.width() + (rule > 0 && hasBar(f.denominator()) ? em * .2f : 0));
        row.center(num, row.width, -up);
        row.center(den, row.width, down);
        if (rule > 0) row.rule(0, -axis, row.width, new Edge(rule, f.color()));
        return row.finish();

    }

    // 斜分式的两个子式分居数学轴两侧。水平间距取自 MATH，斜线本身不再额外占一个字符。
    private InlineBox skewedFraction(InlineBox num, InlineBox den, TextStyle style, PdfFonts.Glyph slash)
            throws IOException {
        float em = style.size(), axis = em * metrics.axis();
        float gap = em * metrics.skewedHorizontalGap(), half = em * metrics.skewedVerticalGap() / 2;
        float height = num.height() + den.height() + 2 * half;
        var face = fonts.math(slash.source());
        var separator = glyph('⁄', slash, style, face.fittingGlyph(slash.id(), height / em, false));
        // 上下子式不等高时，斜线在轴的两侧按各自的高度比例分配。
        float shift = height > 0 ? (den.height() - num.height()) / 2 * separator.height() / height : 0;
        float middle = Math.max(separator.width() / 2, num.width() + gap / 2);
        var row = new Row();
        row.place(num, middle - gap / 2 - num.width(), -axis - half - num.down());
        row.place(separator, middle - separator.width() / 2, (separator.up() - separator.down()) / 2 - axis + shift);
        row.place(den, middle + gap / 2, -axis + half + den.up());
        return row.finish();
    }

    private static boolean hasBar(Expr value) {
        return value instanceof Fraction f && f.type().equals("bar");
    }

    private InlineBox stretch(InlineBox glyph, float height) {
        if (glyph.height() >= height || glyph.height() <= 0) return glyph;
        float scale = height / glyph.height();
        return new InlineBox(glyph.width(), glyph.up() * scale, glyph.down() * scale, (canvas, x, y) ->
                canvas.stretch(glyph.painter(), x, y, scale));
    }

    private Measured vertical(Token symbol, float height, int depth) throws IOException {
        float size = em(depth);
        String text = symbol.text();
        if (equation.legacy() || text.codePointCount(0, text.length()) != 1 || size <= 0) {
            var box = token(symbol, depth);
            return new Measured(stretch(box, height), height > box.height());
        }
        int cp = text.codePointAt(0);
        var style = symbol.style().scaled(size / symbol.style().size());
        var glyph = fonts.glyph(cp, style);
        var face = fonts.math(glyph.source());
        int id = face.verticalGlyph(glyph.id(), height / size);
        var box = glyph(cp, glyph, style, id);
        return new Measured(stretch(box, height), face.extended(id) || height > box.height());
    }

    @Override public InlineBox visit(Radical r, Level mode) throws IOException {
        int depth = mode.depth;
        float em = em(depth);
        var body = cramped(r.value(), mode);
        var index = measure(r.degree(), mode.at(equation.legacy() ? depth : depth + 2, false));
        float rule = em * metrics.radicalRule();
        float top = body.up() + em * metrics.radicalGap(mode.display) + rule / 2;
        float required = top + body.down() + rule / 2;
        var row = new Row();
        float start, bottom;
        InlineBox root;
        if (equation.legacy()) {
            root = stretch(symbol("√", depth), required);
            start = Math.max(0, index.width() - root.width() / 2);
            bottom = Math.max(root.down(), body.down());
            top = Math.max(top, root.height() - bottom - rule / 2);
        } else {
            root = vertical(new Token("√", Role.OPERATOR, r.control()),
                    Math.max(required, 2 * (body.down() + em * metrics.axis())), depth).box();
            start = r.degree() == null ? 0 : Math.max(0, index.width() + em * (metrics.beforeDegree() + metrics.afterDegree()));
            float extra = Math.max(0, root.height() - required) / 2;
            top += extra;
            bottom = body.down() + extra;
        }
        if (r.degree() != null) row.place(index, equation.legacy() ? 0 : em * metrics.beforeDegree(),
                bottom - root.height() * metrics.degreeRaise() - index.down());
        row.place(root, start, root.up() - top - rule / 2);
        row.append(body);
        row.rule(start + root.width() - rule / 2, -top, body.width() + rule / 2, new Edge(rule, r.control().color()));
        row.up += equation.legacy() ? rule + (r.degree() == null ? em / 10 : em / 3) : em * metrics.radicalExtra();
        return row.finish();

    }

    // 以数学轴两侧较大者选变体。Word 允许小幅短于子式，定界符比大算符多收一档细空格。
    private float delimiterHeight(InlineBox inner, float em, boolean fence) {
        float axis = em * metrics.axis();
        float height = 2 * Math.max(inner.up() - axis, inner.down() + axis);
        return height - Math.min(em / 2, height / 10 + (fence ? em / 6 : 0));
    }

    private Measured fence(Fence f, Level mode, boolean leftScript) throws IOException {
        int depth = mode.depth;
        var row = new Row();
        var inner = measure(f.value(), mode);
        float axis = equation.legacy() ? (inner.up() - inner.down()) / 2 : em(depth) * metrics.axis();
        float height = equation.legacy() ? Math.max(0, inner.height() - textDown)
                : f.grow() ? delimiterHeight(inner, em(depth), true) : 0;
        // 同侧相邻的嵌套定界符包住较高子式时，外层按数学轴对称留白，避免内外两层重合。
        if (!equation.legacy() && f.grow() && metrics.available() && inner.height() >= em(depth) * metrics.delimitedHeight()
                && f.value() instanceof Sequence args && args.parts().size() == 1
                && trailing(Lists.first(args.parts())) instanceof Fence nested && nested.grow()
                && !f.end().text().isEmpty() && nested.end().text().equals(f.end().text())) {
            height = 2 * (Math.max(inner.up() - axis, inner.down() + axis) + em(depth) * metrics.leading());
        }
        var start = vertical(f.start(), height, depth);
        var end = vertical(f.end(), height, depth);
        var left = start.box();
        var right = end.box();
        row.place(left, 0, (left.up() - left.down()) / 2 - axis);
        row.append(inner);
        row.place(right, row.width, (right.up() - right.down()) / 2 - axis);
        // 脚标一侧留空时按子式本身让位。
        boolean extended = leftScript ? f.start().text().isEmpty() || start.extended()
                : f.end().text().isEmpty() || end.extended();
        // 普通括号也可能带 ExtendedShape 标记。按当前字体显示大算符的高度判断是否需留细空格。
        float minimum = metrics.operatorHeight(false) * em(depth);
        boolean large = minimum > 0 ? height > minimum : extended;
        return new Measured(row.finish(), f.grow() && extended, f.grow() && large);

    }

    private List<InlineBox> matrixRow(List<Expr> cells, Level mode, boolean aligned) throws IOException {
        var row = new ArrayList<InlineBox>(cells.size());
        if (!aligned || cells.size() < 2) {
            for (var cell : cells) row.add(measure(cell, mode));
            return row;
        }
        var parts = new ArrayList<Expr>();
        int[] columns = new int[cells.size() - 1];
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) columns[i - 1] = parts.size();
            if (cells.get(i) instanceof Sequence seq && !seq.function()) parts.addAll(seq.parts());
            else parts.add(cells.get(i));
        }
        row.add(sequence(new Sequence(parts), mode, row, columns).box());
        while (row.size() < cells.size()) row.add(InlineBox.EMPTY);
        return row;

    }

    private record NumberedRow(InlineBox body, InlineBox label, float baseline) {}

    // 固有宽度是主体及编号相接时的最小值。净宽确定后只平移已测量的盒。
    // 同一行的主体和编号连续写入 PDF，保证复制时编号不串行。
    private record Numbered(List<NumberedRow> rows, float bodyWidth, float labelWidth) implements Painter {
        @Override public void draw(PdfCanvas canvas, float x, float y) throws IOException {
            draw(canvas, x, y, bodyWidth + labelWidth);
        }

        void draw(PdfCanvas canvas, float x, float y, float width) throws IOException {
            float left = Math.min((width - bodyWidth) / 2, width - bodyWidth - labelWidth);
            for (var row : rows) {
                row.body().painter().draw(canvas, x + left, y + row.baseline());
                var label = row.label();
                if (label != null) label.painter().draw(canvas, x + width - label.width(), y + row.baseline());
            }
        }
    }

    static boolean placeNumbered(List<PdfText.Atom> row, PdfText.Atom atom, float available) {
        if (!(atom.inline().painter() instanceof Numbered numbered)) return false;
        for (var item : row) if (item != atom && !(item.item() instanceof Model.Bookmark)) return false;
        float width = Math.max(atom.width(), available);
        var box = new InlineBox(width, atom.inline().up(), atom.inline().down(),
                (canvas, x, y) -> numbered.draw(canvas, x, y, width));
        row.set(row.indexOf(atom), new PdfText.Atom(atom.item(), atom.code(), atom.glyph(), width,
                box.height(), box, 0, 0, 0));
        return true;
    }

    @Override public InlineBox visit(Matrix m, Level mode) throws IOException {
        int depth = mode.depth;
        int count = m.rows().size();
        int columns = m.rows().stream().mapToInt(List::size).max().orElse(0);
        float[] widths = new float[columns];
        float[] baselines = new float[count];
        var cells = new ArrayList<List<InlineBox>>();
        float em = em(depth), height = 0, firstTop = 0, priorBottom = 0, step = 0;
        if (!equation.legacy()) {
            var glyph = fonts.glyph('+', equation.style());
            float line = (glyph.ascent() + glyph.descent()) * em;
            step = switch (m.rowRule()) {
                case 1 -> line * 1.5f;
                case 2 -> line * 2;
                case 3 -> m.rowSpacing() / 20f;
                case 4 -> line * m.rowSpacing() / 2;
                default -> line;
            };
            if (step > line && count > 1) {
                expandedRows = true;
                step = Math.max(line, step * rowScale);
            }
        }
        float unalignedWidth = 0, labelWidth = 0;
        var labels = m.numbered() ? new InlineBox[count] : null;
        var rowMode = mode.at(depth, mode.display && !equation.legacy());
        for (int i = 0; i < count; i++) {
            var row = matrixRow(m.rows().get(i), rowMode, m.aligned());
            float top = textUp, bottom = textDown;
            if (labels != null && m.labels().containsKey(i)) {
                var label = measure(m.labels().get(i), mode);
                labels[i] = label;
                labelWidth = Math.max(labelWidth, label.width());
                top = Math.max(top, label.up());
                bottom = Math.max(bottom, label.down());
            }
            for (int j = 0; j < row.size(); j++) {
                var cell = row.get(j);
                if (m.aligned() && row.size() == 1) unalignedWidth = Math.max(unalignedWidth, cell.width());
                else widths[j] = Math.max(widths[j], cell.width());
                top = Math.max(top, cell.up());
                bottom = Math.max(bottom, cell.down());
            }
            if (equation.legacy()) {
                baselines[i] = height + top;
                height += top + bottom;
                if (i + 1 < count) height += m.vertical();
            } else {
                // rSp 指定基线间距。分式等高子式还需要上下两行的实际字面和公式留白。
                if (i == 0) firstTop = top;
                else height += Math.max(step, priorBottom + top + 2 * em * metrics.leading());
                baselines[i] = height;
                priorBottom = bottom;
            }
            cells.add(row);
        }
        var result = new Row();
        // 沿首行字面顶部和末行字面底部取中，数字、带下伸部的字母会影响大括号的变体。
        float up = equation.legacy() ? height / 2 + em * .45f
                : (height + priorBottom - firstTop) / 2 + em * metrics.axis();
        // 只把实际字形计入外层行高，矩阵内部的行间距不重复加在第一行和最后一行之外。
        float alignedWidth = 0;
        if (m.aligned()) {
            for (float width : widths) alignedWidth += width;
        }
        float extent = Math.max(unalignedWidth, alignedWidth);
        var numbered = labels == null ? null : new ArrayList<NumberedRow>();
        float bodyWidth = 0;
        for (int i = 0; i < count; i++) {
            var row = numbered == null ? result : new Row();
            float y = numbered == null ? baselines[i] - up : 0;
            if (m.aligned() && cells.get(i).size() == 1) {
                row.center(Lists.first(cells.get(i)), extent, y);
            } else {
                float left = (extent - alignedWidth) / 2;
                for (int j = 0; j < cells.get(i).size(); j++) {
                    var cell = cells.get(i).get(j);
                    float slack = widths[j] - cell.width();
                    float offset = switch (m.alignment(j, cells.get(i).size())) {
                        case "left" -> 0;
                        case "right" -> slack;
                        default -> slack / 2;
                    };
                    row.place(cell, left + offset, y);
                    left += widths[j] + (m.horizontal() < 0 ? em : m.horizontal());
                }
            }
            if (numbered != null) {
                bodyWidth = Math.max(bodyWidth, row.width);
                numbered.add(new NumberedRow(row.finish(), labels[i], baselines[i] - up));
            }
        }
        if (numbered == null) return result.finish();
        return new InlineBox(bodyWidth + labelWidth, Math.max(0, firstTop + up), Math.max(0, height + priorBottom - up),
                new Numbered(List.copyOf(numbered), bodyWidth, labelWidth));

    }

    @Override public InlineBox visit(Outline frame, Level mode) throws IOException {
        var body = measure(frame.value(), mode);
        if (!equation.legacy()) return borderBox(frame, body, em(mode.depth));
        float pad = 3;
        float up = body.up(), down = body.down(), width = body.width() + 2 * pad;
        Edge rule = pen(.5f);
        return new InlineBox(width, up + pad + 1, down + pad + 1, (canvas, x, y) -> {
            body.painter().draw(canvas, x + pad, y);
            if (frame.sides().contains("top")) canvas.stroke(x, y - up, x + width, y - up, rule);
            if (frame.sides().contains("bottom")) canvas.stroke(x, y + down, x + width, y + down, rule);
            if (frame.sides().contains("left")) canvas.stroke(x, y - up, x, y + down, rule);
            if (frame.sides().contains("right")) canvas.stroke(x + width, y - up, x + width, y + down, rule);
        });

    }

    private InlineBox borderBox(Outline frame, InlineBox body, float em) {
        float width = em * metrics.fractionRule();
        float pad = width + em / 6;
        var sides = frame.sides();
        float left = sides.contains("left") ? pad : 0;
        float right = sides.contains("right") ? pad : 0;
        float top = sides.contains("top") ? pad : 0;
        float bottom = sides.contains("bottom") ? pad : 0;
        var edge = new Edge(width, frame.color());
        return new InlineBox(body.width() + left + right, body.up() + top, body.down() + bottom, (canvas, x, y) -> {
            body.painter().draw(canvas, x + left, y);
            float l = x + (left > 0 ? width / 2 : 0);
            float end = x + left + body.width() + right;
            float r = end - (right > 0 ? width / 2 : 0);
            float t = y - body.up() - top + (top > 0 ? width / 2 : 0);
            float b = y + body.down() + bottom - (bottom > 0 ? width / 2 : 0);
            // 平头横线画到外框两端，补齐和竖线相遇处的外角。删除线仍从边框中线起笔。
            if (top > 0) canvas.stroke(x, t, end, t, edge);
            if (bottom > 0) canvas.stroke(x, b, end, b, edge);
            if (left > 0) canvas.stroke(l, t, l, b, edge);
            if (right > 0) canvas.stroke(r, t, r, b, edge);
            for (var strike : frame.strikes()) {
                switch (strike) {
                    case "strikeH" -> canvas.stroke(l, (t + b) / 2, r, (t + b) / 2, edge);
                    case "strikeV" -> canvas.stroke((l + r) / 2, t, (l + r) / 2, b, edge);
                    case "strikeBLTR" -> canvas.stroke(l, b, r, t, edge);
                    case "strikeTLBR" -> canvas.stroke(l, t, r, b, edge);
                }
            }
        });
    }

    private InlineBox group(Accent a, Level mode) throws IOException {
        int depth = mode.depth;
        float em = em(depth);
        var value = measure(a.value(), a.markBase() ? new Level(depth + 1, false) : mode);
        var symbol = a.mark();
        String text = symbol.text();
        if (text.isEmpty()) return value;
        InlineBox mark;
        if (text.codePointCount(0, text.length()) == 1 && em > 0) {
            int cp = text.codePointAt(0);
            var style = symbol.style().scaled(em / symbol.style().size());
            var glyph = fonts.glyph(cp, style);
            var face = fonts.math(glyph.source());
            float width = value.width() / em;
            int id = face.horizontalGlyph(glyph.id(), width);
            boolean brace = !equation.legacy() && !glyph.missingSymbol() && (cp == '⏞' || cp == '⏟');
            int fit = brace ? face.fittingGlyph(glyph.id(), width, true) : id;
            mark = glyph(cp, glyph, style, fit);
            if (fit == id && mark.width() > 0 && mark.width() < value.width() && !glyph.missingSymbol()) {
                List<MathMetrics.Part> parts = brace
                        ? face.brace(glyph.id(), width, glyph.source().getNumberOfGlyphs()) : List.of();
                mark = parts.isEmpty() ? glyph(cp, glyph, style.fitted(value.width() / mark.width()), id)
                        : assembled(text, glyph, style, width, parts);
            }
        } else mark = token(symbol, depth);
        var row = new Row();
        float width = Math.max(value.width(), mark.width());
        if (a.markBase()) {
            row.center(mark, width, 0);
            row.center(value, width, em * (a.below() ? -(.5f + metrics.axis()) : 2 * metrics.axis()));
        } else {
            float offset = a.below() ? Math.max(0, value.down() + mark.up() + em * metrics.lowerLimitGap())
                    : -Math.max(0, value.up() + mark.down() + em * metrics.limitGap());
            row.center(value, width, 0);
            row.center(mark, width, offset);
        }
        return row.finish();

    }

    private InlineBox assembled(String text, PdfFonts.Glyph glyph, TextStyle style, float width, List<MathMetrics.Part> parts)
            throws IOException {
        var inks = parts.stream().map(p -> new GlyphShape.Placement(p.glyph(), p.x() * 1000, 0)).toList();
        var form = new GlyphShape(inks, text, width * 1000);
        var source = glyph.source();
        var cff = source instanceof OpenTypeFont ot && ot.isPostScript() ? ot.getCFF().getFont() : null;
        var bounds = form.outline(source, cff).getBounds2D();
        var variant = fonts.mathAssembly(source, form);
        float scale = style.fontSize() / 1000;
        return ink(variant.encoded().token(), glyph.shaped(variant, glyph.id()), style,
                (float) bounds.getMaxY() * scale, (float) -bounds.getMinY() * scale);
    }

    private PdfFonts.Glyph accentGlyph(Accent a, int depth) throws IOException {
        String mark = a.mark().text();
        if (equation.legacy() || a.group() || a.below() || mark.codePointCount(0, mark.length()) != 1) return null;
        int cp = mark.codePointAt(0);
        if (cp == 0x305 || cp != 0x2d9 && Character.getType(cp) != Character.NON_SPACING_MARK) return null;
        if (em(depth) <= 0) return null;
        var glyph = fonts.find(cp, a.mark().style());
        if (glyph == null || cp == 0x20d7 && glyph.em() <= 0) return null;
        var face = fonts.math(glyph.source());
        return face.available() && (cp == 0x2d9 || cp == 0x20d7
                || Float.isFinite(face.accentOffset(glyph.id(), Float.NaN))) ? glyph : null;
    }

    private InlineBox attachedAccent(Accent a, PdfFonts.Glyph accent, Level mode) throws IOException {
        int depth = mode.depth;
        var style = mathStyle(a.mark().style(), em(depth), a.mark().style().color());
        var face = fonts.math(accent.source());
        int cp = a.mark().text().codePointAt(0);
        boolean arrow = cp == 0x20d7;
        Letter letter;
        InlineBox value;
        boolean prior = underAccent;
        underAccent = prior || arrow || a.value() instanceof Token;
        try {
            letter = single(a.value(), depth);
            value = measure(a.value(), mode);
        } finally {
            underAccent = prior;
        }
        // 以 TopAccentAttachment 对齐底字与重音，宽角帽取两端都落在底式内的最大水平变体。
        float size = style.size();
        float anchor = letter == null || !arrow && !letter.matched() ? value.width() / 2
                : letter.size() * letter.face().accentOffset(letter.id(), value.width() / (2 * letter.size()));
        float span = 2 * Math.min(anchor, value.width() - anchor);
        int id = arrow ? accent.id() : face.fittingGlyph(accent.id(), span / size, true);
        var mark = glyph(cp, accent, style, id);
        float x = anchor - face.accentOffset(id, mark.width() / (2 * size)) * size;
        float y = Math.min(0, face.accentBase() * size - value.up());
        var row = new Row();
        row.append(value);
        // 较长表达式只延长箭杆，保留箭头的原字形和进宽。
        if (arrow && value.width() > 2 * mark.width()) {
            x = value.width() - mark.width();
            row.rule(0, y + (mark.down() - mark.up()) / 2, x + size * .01f,
                    new Edge(size * face.fractionRule(), style.color()));
        }
        row.place(mark, x, y);
        row.width = value.width();
        return row.finish();

    }

    @Override public InlineBox visit(Accent a, Level mode) throws IOException {
        int depth = mode.depth;
        if (a.group()) return group(a, mode);
        var accent = accentGlyph(a, depth);
        if (accent != null) return attachedAccent(a, accent, mode);
        float em = em(depth);
        var row = new Row();
        var value = measure(a.value(), mode);
        float y = a.below() ? value.down() + em * .12f : -value.up() - em * .12f;
        String valueMark = a.mark().text();
        if (valueMark.equals("¯") || valueMark.equals("\u0305")) {
            row.append(value);
            float rule = em * metrics.fractionRule();
            if (!equation.legacy() && metrics.available()) {
                rule = em * metrics.barRule(a.below());
                float gap = em * metrics.barGap(a.below()) + rule / 2;
                y = a.below() ? value.down() + gap : -value.up() - gap;
            }
            row.rule(0, y, value.width(), new Edge(rule, a.mark().style().color()));
        } else {
            String mark = switch (valueMark) {
                case "\u0302" -> "^";
                case "\u0307" -> "˙";
                case "\u0308" -> "¨";
                case "\u0303" -> "~";
                case "\u20d7" -> "→";
                default -> valueMark;
            };
            var style = a.mark().style().scaled(em(depth + 1) / a.mark().style().size());
            int cp = mark.isEmpty() ? 0 : mark.codePointAt(0);
            // 音调的下沿通常高于基线，直接使用原字形的上下界。
            var glyph = cp != 0 && mark.length() == Character.charCount(cp)
                    ? glyph(cp, fonts.glyph(cp, style), style) : symbol(mark, depth + 1);
            float width = Math.max(value.width(), glyph.width());
            row.center(value, width, 0);
            row.center(glyph, width, a.below() ? y + glyph.up() : y - glyph.down());
        }
        return row.finish();

    }
}

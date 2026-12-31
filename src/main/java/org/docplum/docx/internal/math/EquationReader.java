package org.docplum.docx.internal.math;

import org.docplum.docx.internal.Lists;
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
import org.docplum.docx.internal.model.Equation.Token;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.RunFonts;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.ooxml.WordReader;
import org.docplum.docx.internal.ooxml.opc.WordPackage;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 读取 OMML，按段落和显式断点组装公式，保留与输出无关的数学结构。 */
public final class EquationReader {
    private EquationReader() {}

    public static String option(Element parent, String name, String fallback) {
        Element e = child(parent, name);
        if (e == null) return fallback;
        String value = e.getAttributeNS(e.getNamespaceURI(), "val");
        if (!value.isEmpty() || e.hasAttributeNS(e.getNamespaceURI(), "val")) return value;
        return or(val(e), fallback);
    }

    // 独立显示公式采用文档的数学边距及续行设置。关闭 dispDef 不影响二元算符断点的方向。
    public static Equation.Wrapping wrapping(Element math) {
        var operator = switch (option(math, "brkBin", "before")) {
            case "after" -> Equation.OperatorBreak.AFTER;
            case "repeat" -> Equation.OperatorBreak.REPEAT;
            default -> Equation.OperatorBreak.BEFORE;
        };
        boolean display = enabled(option(math, "dispDef", "1"));
        boolean right = display && child(math, "wrapRight") != null && enabled(option(math, "wrapRight", "1"));
        return new Equation.Wrapping(operator, option(math, "brkBinSub", "--"),
                display ? pt(option(math, "lMargin", ""), 0) : 0,
                display ? pt(option(math, "rMargin", ""), 0) : 0,
                display && !right ? Math.max(0, pt(option(math, "wrapIndent", ""), 72)) : 0, right);
    }

    // 数学 run 内的 w:br 和 w:cr 交给普通行内解析器处理。m:brk 属于数学运算符，不在此展开。
    public static Element withBreaks(Element element) {
        if (!formula(element) || find(element, "br") == null && find(element, "cr") == null) return element;
        var parts = split(element);
        if (parts.stream().noneMatch(EquationReader::breakRun)) return element;
        var view = element.getOwnerDocument().createElementNS(W, "w:p");
        // 拆出的段落不再挂到源 DOM 下，需保留原先继承的 xml:space。
        for (var node = element; node != null; node = node.getParentNode() instanceof Element p ? p : null) {
            String space = node.getAttributeNS(javax.xml.XMLConstants.XML_NS_URI, "space");
            if (space.isEmpty()) continue;
            view.setAttributeNS(javax.xml.XMLConstants.XML_NS_URI, "xml:space", space);
            break;
        }
        parts.forEach(view::appendChild);
        return view;
    }

    private static boolean formula(Element e) {
        return "oMath".equals(e.getLocalName()) || "oMathPara".equals(e.getLocalName());
    }

    private static boolean breakRun(Element e) {
        return "r".equals(e.getLocalName()) && (W.equals(e.getNamespaceURI()) || STRICT_W.equals(e.getNamespaceURI()))
                && (child(e, "br") != null || child(e, "cr") != null);
    }

    // 只拆最外层的公式和 run，保留各行的属性。分子、分母等嵌套操作数不能拆到正文。
    private static List<Element> split(Element formula) {
        var parts = new ArrayList<Element>();
        var items = WordReader.content(formula);
        var properties = items.stream().filter(e -> e.getLocalName().endsWith("Pr")).toList();
        Element group = null;
        for (var item : items) {
            String name = item.getLocalName();
            if (name.endsWith("Pr")) continue;
            String ns = item.getNamespaceURI();
            if (("br".equals(name) || "cr".equals(name)) && "r".equals(formula.getLocalName())
                    && (W.equals(ns) || STRICT_W.equals(ns))) {
                var run = item.getOwnerDocument().createElementNS(ns, "w:r");
                for (var pr : properties) {
                    if (ns.equals(pr.getNamespaceURI())) run.appendChild(pr.cloneNode(true));
                }
                run.appendChild(item.cloneNode(true));
                parts.add(run);
                group = null;
                continue;
            }
            var fragments = name.equals("oMath") || name.equals("r") ? split(item) : List.of((Element) item.cloneNode(true));
            for (var part : fragments) {
                if (breakRun(part)) {
                    parts.add(part);
                    group = null;
                    continue;
                }
                if (group == null) {
                    group = (Element) formula.cloneNode(false);
                    for (var pr : properties) group.appendChild(pr.cloneNode(true));
                    parts.add(group);
                }
                group.appendChild(part);
            }
        }
        return parts;
    }

    // 此处只保留解析本段所需的 DOM。样式与行内解析共用经过修订选择、拆行后的同一批节点。
    public record ParagraphContent(List<Element> items, String alignment, Map<Element, String> lines) {}

    public static ParagraphContent paragraph(Element paragraph, String fallback, boolean numbered) {
        if (paragraph == null) return new ParagraphContent(List.of(), "", Map.of());
        boolean standalone = formula(paragraph);
        var items = standalone ? List.of(paragraph) : WordReader.inlineContent(paragraph);
        if (items.stream().noneMatch(EquationReader::formula)) return new ParagraphContent(items, "", Map.of());

        // 编号和显式空格占用所在行，书签、校对标记及旧分页位置不占。每次显式换行后重新判断。
        boolean mixed = numbered && !standalone;
        boolean singleLine = true;
        var lines = new IdentityHashMap<Element, String>();
        var pending = new ArrayList<Element>();
        for (var item : items) {
            switch (item.getLocalName()) {
                case "pPr", "bookmarkStart", "bookmarkEnd", "proofErr", "commentRangeStart", "commentRangeEnd" -> {}
                case "oMathPara", "oMath" -> {
                    if (!mixed) pending.add(item);
                }
                case "r" -> {
                    for (var run : WordReader.inlineContent(item)) {
                        String tag = run.getLocalName();
                        if (tag.equals("br") || tag.equals("cr")) {
                            singleLine = false;
                            if (!mixed) align(pending, lines, fallback, false);
                            pending.clear();
                            mixed = false;
                        } else if (!tag.equals("rPr") && !tag.equals("lastRenderedPageBreak")
                                && !(tag.equals("t") && run.getTextContent().isEmpty())) mixed = true;
                    }
                }
                default -> mixed = true;
            }
        }
        String alignment = mixed ? "" : align(pending, lines, fallback, singleLine);
        return new ParagraphContent(items, singleLine ? alignment : "", lines);
    }

    // 第一处明示 jc 决定整行对齐。整段独立居中时，各公式仍按自己的 centerGroup 规则折行。
    private static String align(List<Element> pending, Map<Element, String> lines, String fallback, boolean whole) {
        if (pending.isEmpty()) return "";
        var first = Lists.first(pending);
        for (var item : pending) {
            if (child(child(item, "oMathParaPr"), "jc") != null) {
                first = item;
                break;
            }
        }
        String value = lineAlignment(first, fallback);
        String alignment = "centerGroup".equals(value) ? "center" : value;
        for (var item : pending) {
            String line = value;
            if (whole && alignment.equals("center")) {
                line = "centerGroup".equals(lineAlignment(item, fallback)) ? "centerGroup" : "center";
            }
            lines.put(item, line);
        }
        return alignment;
    }

    private static String lineAlignment(Element para, String fallback) {
        return switch (option(child(para, "oMathParaPr"), "jc", fallback)) {
            case "right" -> "right";
            case "left" -> "left";
            case "centerGroup" -> "centerGroup";
            default -> "center";
        };
    }

    public static Equation read(Element e, Styles styles, Styles.ParagraphContext p, WordPackage file, String link,
                                String lineAlignment) {
        boolean display = !lineAlignment.isEmpty();
        var reader = new Reader(styles, p, file, display);
        var body = reader.sequence(e);
        if (display && body instanceof Matrix array) body = numberedArray(e, array);
        // 公式轴沿用首个控制样式。首个 run 只供打印时，不能连带隐藏其他可见操作数。
        var style = reader.layoutStyle(e);
        return new Equation(body, display, style, link, false, lineAlignment,
                display ? styles.mathWrapping() : null, styles.smallFractions());
    }

    // 仅独立显示式的直属 eqArr 能使用所在行的宽度。保留数学语法树，在数组行的最后
    // 一个对齐区间内分离编号，不搜索分式、括号、普通文本或嵌套阵列中的字面 #。
    private static Matrix numberedArray(Element root, Matrix array) {
        while ("oMathPara".equals(root.getLocalName()) || "oMath".equals(root.getLocalName())) {
            var content = WordReader.content(root).stream().filter(s -> !s.getLocalName().endsWith("Pr")).toList();
            if (content.size() != 1) return array;
            root = Lists.first(content);
        }
        var properties = child(root, "eqArrPr");
        if (!"eqArr".equals(root.getLocalName()) || child(properties, "maxDist") == null
                || !enabled(option(properties, "maxDist", "1"))) return array;
        var rows = new ArrayList<>(array.rows());
        var labels = new HashMap<Integer, Expr>();
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            if (!(Lists.last(row) instanceof Sequence seq) || seq.function()) continue;
            var parts = seq.parts();
            int separator = -1;
            for (int j = 0; j < parts.size(); j++) {
                if (!(parts.get(j) instanceof Token t) || t.role() != Role.OPERATOR || !t.text().equals("#")) continue;
                if (separator >= 0 || j > 0 && parts.get(j - 1) instanceof Token prior && prior.text().endsWith("\\")) {
                    separator = -1;
                    break;
                }
                separator = j;
            }
            // 无主体、空编号、转义或多个分隔符都保留原文。
            if (separator < 0 || separator == 0 && row.size() == 1 || separator + 1 >= parts.size()) continue;
            var cells = new ArrayList<>(row);
            cells.set(cells.size() - 1, new Sequence(List.copyOf(parts.subList(0, separator))));
            rows.set(i, List.copyOf(cells));
            labels.put(i, new Sequence(List.copyOf(parts.subList(separator + 1, parts.size()))));
        }
        return labels.isEmpty() ? array : new Matrix(List.copyOf(rows), array.align(), array.horizontal(),
                array.vertical(), array.rowRule(), array.rowSpacing(), array.aligned(), Map.copyOf(labels));
    }

    private static final class Reader {
        private final Styles styles;
        private final Styles.ParagraphContext p;
        private final WordPackage file;
        private final boolean display;

        Reader(Styles styles, Styles.ParagraphContext p, WordPackage file, boolean display) {
            this.styles = styles;
            this.p = p;
            this.file = file;
            this.display = display;
        }

        private TextStyle mathStyle(TextStyle s, boolean bold, boolean italic) {
            return new TextStyle(new RunFonts(styles.mathFont(), s.fonts().eastAsia()), s.size(), s.color(), s.shading(),
                    bold, italic, s.decoration(), "baseline", 0, 0, 0, ParagraphStyle.CharGrid.NONE, false, s.webHidden(), TextStyle.Capitals.NORMAL, 1);
        }

        private TextStyle control(Element e) {
            var pr = child(child(e, e.getLocalName() + "Pr"), "ctrlPr");
            var word = child(pr, "rPr");
            var style = word == null ? p.base() : styles.text(p.styleId(), p.cell(), word);
            return mathStyle(style, false, false);
        }

        // Word 以首个 run 或首个结构的控制字号确定公式轴、分数线和上下标间距。
        // 其余结构仍各自取颜色，操作数也保留自己的字号。
        private TextStyle layoutStyle(Element parent) {
            for (var e : WordReader.content(parent)) {
                String name = e.getLocalName();
                if (name.endsWith("Pr")) continue;
                if (name.equals("oMath") || name.equals("oMathPara")) return layoutStyle(e);
                if (!name.equals("r")) return control(e);
                for (var pr : children(e)) {
                    if ("rPr".equals(pr.getLocalName()) && (W.equals(pr.getNamespaceURI())
                            || STRICT_W.equals(pr.getNamespaceURI()))) {
                        return mathStyle(styles.text(p.styleId(), p.cell(), pr), false, false);
                    }
                }
                break;
            }
            return mathStyle(p.base(), false, false);
        }

        private void run(Element r, List<Expr> parts, List<Expr> cells) {
            Element math = null, word = null;
            // m:rPr 与 w:rPr 允许同时存在，二者的局部名相同。
            for (var e : children(r)) {
                if (!"rPr".equals(e.getLocalName())) continue;
                if (W.equals(e.getNamespaceURI()) || STRICT_W.equals(e.getNamespaceURI())) word = e;
                else math = e;
            }
            var base = word == null ? p.base() : styles.text(p.styleId(), p.cell(), word);
            if (base.hidden()) return;
            boolean normal = child(math, "nor") != null && enabled(option(math, "nor", "1"));
            boolean literal = child(math, "lit") != null && enabled(option(math, "lit", "1"));
            String script = option(math, "scr", "roman");
            String variant = option(math, "sty", "i");
            boolean bold = variant.equals("b") || variant.equals("bi");
            boolean italic = variant.equals("i") || variant.equals("bi");
            switch (script) {
                case "double-struck", "monospace" -> { bold = false; italic = false; }
                case "script", "fraktur" -> italic = false;
            }
            var style = normal ? base : mathStyle(base, bold, italic);
            var fonts = child(word, "rFonts");
            boolean western = !attr(fonts, "ascii").isEmpty() || !attr(fonts, "hAnsi").isEmpty();
            // 无衬线希腊字母只有粗体和粗斜体。普通斜体应保持直立，避免 MathML 再次倾斜。
            var greekStyle = !normal && script.equals("sans-serif") && italic && !bold
                    ? mathStyle(base, false, false) : style;
            for (var t : WordReader.content(r)) {
                // 数学 run 也可嵌入指定字体的 Word 符号。保留键位映射后的字符，避免再次转换成数学斜体。
                if ("sym".equals(t.getLocalName()) || "symEx".equals(t.getLocalName())) {
                    var symbol = WordReader.symbol(t, base, "", file);
                    if (symbol != null) {
                        parts.add(new Token(symbol.value(), Role.TEXT, symbol.style(), "roman", true));
                    }
                    continue;
                }
                if (!"t".equals(t.getLocalName())) continue;
                String value = t.getTextContent();
                if (normal) {
                    parts.add(new Token(value, Role.TEXT, style, "roman", true));
                    continue;
                }
                for (int i = 0; i < value.length();) {
                    int cp = value.codePointAt(i);
                    i += Character.charCount(cp);
                    // 只有阵列行直属数学 run 的 & 是对齐点，普通文本和嵌套操作数保留原字符。
                    if (cp == '&' && cells != null) {
                        cells.add(new Sequence(List.copyOf(parts)));
                        parts.clear();
                        continue;
                    }
                    if (cp == '#' && cells != null && literal) {
                        parts.add(new Token("#", Role.TEXT, style, "roman", true));
                        continue;
                    }
                    Role role = Character.isLetter(cp) ? Role.IDENTIFIER : Character.isDigit(cp) ? Role.NUMBER
                            : Character.isWhitespace(cp) || Character.isSpaceChar(cp) ? Role.TEXT : Role.OPERATOR;
                    var token = new Token(Character.toString(cp == '-' ? '−' : cp), role,
                            cp >= 'Α' && cp <= 'ω' ? greekStyle : style, script, false);
                    // 指定西文字体的普通数字、字母沿用该字体。数学字母区和运算符仍取数学字体。
                    if (western && (role == Role.NUMBER || role == Role.IDENTIFIER)
                            && (cp < 128 || cp >= 'Α' && cp <= 'ω') && token.styled(cp) == cp) {
                        String family = cp < 128 ? base.fonts().ascii() : base.fonts().highAnsi();
                        token = new Token(token.text(), role, token.style().withFont(family), script, false);
                    }
                    parts.add(token);
                }
            }
        }

        private Expr arg(Element e, String name) {
            var arg = child(e, name);
            return arg == null ? null : sequence(arg);
        }

        private String property(Element e, String key, String fallback) {
            return option(child(e, e.getLocalName() + "Pr"), key, fallback);
        }

        private boolean flag(Element e, String key) {
            var properties = child(e, e.getLocalName() + "Pr");
            return child(properties, key) != null && enabled(option(properties, key, "1"));
        }

        private Token operator(Element e, String value) {
            var style = control(e);
            return new Token(value, Role.OPERATOR, style);
        }

        private List<Expr> arguments(Element parent) {
            return children(parent).stream().filter(e -> "e".equals(e.getLocalName())).map(this::sequence).toList();
        }

        private List<Expr> equationRow(Element e) {
            var cells = new ArrayList<Expr>();
            var last = sequence(e, cells);
            cells.add(last);
            return List.copyOf(cells);
        }

        private Expr sequence(Element parent) {
            return sequence(parent, null);
        }

        private Expr sequence(Element parent, List<Expr> cells) {
            var parts = new ArrayList<Expr>();
            for (var e : WordReader.content(parent)) {
                String name = e.getLocalName();
                if (name.endsWith("Pr")) continue;
                if (name.equals("r")) {
                    run(e, parts, cells);
                    continue;
                }
                Expr expr = switch (name) {
                    case "oMath", "oMathPara", "num", "den", "e", "sub", "sup", "deg", "lim", "fName" -> sequence(e);
                    case "sSup", "sSub", "sSubSup", "sPre" -> new Scripts(sequence(child(e, "e")),
                            arg(e, "sub"), arg(e, "sup"), name.equals("sPre") ? Position.LEFT : Position.RIGHT);
                    case "f" -> new Fraction(sequence(child(e, "num")), sequence(child(e, "den")),
                            property(e, "type", "bar"), control(e).color());
                    case "rad" -> new Radical(sequence(child(e, "e")), flag(e, "degHide") ? null : arg(e, "deg"), control(e));
                    case "d" -> {
                        var args = arguments(e);
                        var separator = args.size() > 1 ? operator(e, property(e, "sepChr", "|")) : null;
                        var items = new ArrayList<Expr>();
                        for (var item : args) {
                            if (!items.isEmpty()) items.add(separator);
                            items.add(item);
                        }
                        yield new Fence(operator(e, property(e, "begChr", "(")), new Sequence(List.copyOf(items)),
                                operator(e, property(e, "endChr", ")")), enabled(property(e, "grow", "1")));
                    }
                    case "nary" -> {
                        var symbol = operator(e, property(e, "chr", "∫"));
                        var defaults = Nary.integral(symbol) ? styles.integralLimits() : styles.naryLimits();
                        boolean limits = display && "undOvr".equals(property(e, "limLoc", defaults));
                        yield new Nary(symbol, flag(e, "subHide") ? null : arg(e, "sub"),
                                flag(e, "supHide") ? null : arg(e, "sup"), limits,
                                flag(e, "grow"), sequence(child(e, "e")));
                    }
                    case "limLow", "limUpp" -> new Scripts(sequence(child(e, "e")),
                            name.equals("limLow") ? arg(e, "lim") : null, name.equals("limUpp") ? arg(e, "lim") : null,
                            Position.ABOVE_BELOW);
                    case "m", "eqArr" -> {
                        var rows = name.equals("m") ? children(e).stream().filter(r -> "mr".equals(r.getLocalName()))
                                .map(this::arguments).toList() : children(e).stream().filter(r -> "e".equals(r.getLocalName()))
                                .map(this::equationRow).toList();
                        boolean aligned = name.equals("eqArr") && rows.stream().anyMatch(row -> row.size() > 1);
                        // MS-OI29500 §2.1.1696 两类数组均读取行距，省略 rSpRule 时按单倍处理。
                        int spacing = number(property(e, "rSp", ""), 0);
                        yield new Matrix(rows, "center", aligned ? 0 : -1, 0, number(property(e, "rSpRule", ""), 0),
                                spacing >= 0 && spacing <= 65535 ? spacing : 0, aligned);
                    }
                    case "bar" -> new Accent(sequence(child(e, "e")), operator(e, "¯"), "bot".equals(property(e, "pos", "bot")));
                    case "acc" -> new Accent(sequence(child(e, "e")), operator(e, property(e, "chr", "̂")), false);
                    case "groupChr" -> {
                        boolean below = "bot".equals(property(e, "pos", "bot"));
                        boolean markBase = below == "bot".equals(property(e, "vertJc", "top"));
                        yield new Accent(sequence(child(e, "e")), operator(e, property(e, "chr", "⏟")), below, true, markBase);
                    }
                    case "phant" -> {
                        boolean show = enabled(property(e, "show", "1"));
                        var value = sequence(child(e, "e"));
                        yield new Phantom(value, show, flag(e, "zeroWid"), flag(e, "zeroAsc"), flag(e, "zeroDesc"));
                    }
                    case "borderBox" -> {
                        var sides = new ArrayList<String>();
                        if (!flag(e, "hideTop")) sides.add("top");
                        if (!flag(e, "hideBot")) sides.add("bottom");
                        if (!flag(e, "hideLeft")) sides.add("left");
                        if (!flag(e, "hideRight")) sides.add("right");
                        var strikes = List.of("strikeH", "strikeV", "strikeBLTR", "strikeTLBR").stream()
                                .filter(key -> flag(e, key)).toList();
                        yield new Outline(sequence(child(e, "e")), List.copyOf(sides), strikes, control(e).color());
                    }
                    case "func" -> new Sequence(List.of(sequence(child(e, "fName")), sequence(child(e, "e"))), true);
                    default -> {
                        if (find(e, "t") != null) file.warn("部分公式结构以内部文本排版：" + name);
                        yield sequence(e);
                    }
                };
                parts.add(expr);
            }
            return parts.size() == 1 && (cells == null || cells.isEmpty()) ? Lists.first(parts) : new Sequence(List.copyOf(parts));
        }
    }
}

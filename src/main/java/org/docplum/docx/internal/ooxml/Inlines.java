package org.docplum.docx.internal.ooxml;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.math.EquationReader;
import org.docplum.docx.internal.math.LegacyEquation;
import org.docplum.docx.internal.model.FormControl;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.CheckBox;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.FieldKind;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Hyphen;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.LineBreak;
import org.docplum.docx.internal.model.Model.NoteCall;
import org.docplum.docx.internal.model.Model.NoteRule;
import org.docplum.docx.internal.model.Model.PositionTab;
import org.docplum.docx.internal.model.Model.Ruby;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.ooxml.fields.BookmarkText;
import org.docplum.docx.internal.ooxml.fields.HeadingFields;
import org.docplum.docx.internal.ooxml.numbering.Numbering;
import org.docplum.docx.internal.ooxml.opc.WordPackage;
import org.docplum.docx.internal.ooxml.styles.Styles;
import org.docplum.docx.internal.typography.eastasia.EastAsianCharacters;
import org.docplum.docx.internal.typography.eastasia.EastAsianGroups;
import org.docplum.docx.internal.typography.eastasia.PunctuationPairs;

import org.w3c.dom.Element;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static org.docplum.docx.internal.ooxml.WordReader.content;
import static org.docplum.docx.internal.ooxml.Xml.*;

final class Inlines {
    // Word 接受普通空白、NBSP 和全角空格作为域名分隔，窄不换行空格等仍属于词内。
    private static final Pattern FIELD_WORD = Pattern.compile("[^\\s\u00a0\u3000]+");
    private static final Pattern LINK = Pattern.compile(
            "(?i)^HYPERLINK\\s+(?:(\\\\l)\\s+)?(?:\"([^\"]+)\"|([^\\s\"]+))");
    private final WordPackage file;
    private final Styles styles;
    private final Numbering lists;
    private final BookmarkText references;
    private List<Integer> paragraphEnds;
    private boolean numbered;
    private boolean listNumbered;
    private final String part;
    private final Styles.ParagraphContext paragraph;
    private final Drawings drawings;
    private final AlternateContent alternatives = new AlternateContent();
    private final WordReader.ReadNote notes;
    private final String noteMark, pageFormat;
    private final List<Inline> items = new ArrayList<>();
    private FieldState current;
    // 跳过隐藏的结果后，不能误把空缓存当成新表单或待生成的公式。
    private int hiddenRuns;
    private IdentityHashMap<Text, EastAsianGroups.Format> formats;
    private final List<Range> controls = new ArrayList<>();

    private record Range(int start, int end, FormControl control) {}

    private static final class FieldState {
        private final StringBuilder instruction = new StringBuilder();
        final FieldState parent;
        final boolean simple;
        final int start;
        final boolean inInstruction;
        boolean result;
        boolean nested;
        final boolean locked;
        final Element field;
        final Element form;
        final int hiddenAtStart;
        TextStyle codeStyle;
        List<LegacyEquation.StyleChange> changes = List.of();

        // EQ 叠印可以分别设置各层的字体、字号和基线。偏移按未去空白的指令记录。
        void append(String text, TextStyle style) {
            if (text.isEmpty()) return;
            // 旧式复选框按指令起始 run 自动定尺寸。页码等文字域则取域名首字的格式。
            if (codeStyle == null && (child(form, "checkBox") != null || FIELD_WORD.matcher(text).find())) {
                codeStyle = style;
            }
            if (codeStyle != null && !style.equals(changes.isEmpty() ? codeStyle : Lists.last(changes).style())) {
                if (changes.isEmpty()) changes = new ArrayList<>();
                changes.add(new LegacyEquation.StyleChange(instruction.length(), style));
            }
            instruction.append(text);
        }

        String command() {
            var words = FIELD_WORD.matcher(instruction);
            if (!words.find()) return "";
            int arguments = words.find() ? words.start() : instruction.length();
            // 只将域名前后的分隔符等长替换。参数中的书签名、引号内文字和 EQ 格式偏移保持原样。
            for (int i = 0; i < arguments; i++) {
                char c = instruction.charAt(i);
                if (c == '\u00a0' || c == '\u3000') instruction.setCharAt(i, ' ');
            }
            return instruction.toString();
        }

        FieldState(int start, Element field, int hiddenAtStart, FieldState parent) {
            this.parent = parent;
            simple = "fldSimple".equals(field.getLocalName());
            if (simple) {
                instruction.append(attr(field, "instr"));
                result = true;
            }
            // IF 等指令内的子域只提供操作数。目录等域的结果区仍可包含可见的子域。
            inInstruction = parent != null && !parent.displaysResult();
            if (parent != null) parent.nested = true;
            this.hiddenAtStart = hiddenAtStart;
            this.start = start;
            this.field = field;
            form = child(field, "ffData");
            locked = List.of("1", "true", "on").contains(attr(field, "fldLock"));
        }

        boolean displaysResult() {
            return result && !inInstruction;
        }
    }

    // 复合域由 begin / separate / end 控制。简单域的结果区由 XML 限定，
    // 允许其中的控件独立读取，但不能越过外层复合域的边界。
    private boolean insideComplex() {
        for (var field = current; field != null; field = field.parent) {
            if (!field.simple) return true;
        }
        return false;
    }

    static void addBookmark(Element e, String pageFormat, List<? super Bookmark> target) {
        String name = attr(e, "name");
        if (!name.isBlank() && !"_GoBack".equals(name)) target.add(new Bookmark(name, pageFormat));
    }

    Inlines(WordPackage file, Styles styles, String part, Styles.ParagraphContext paragraph, Drawings drawings,
            WordReader.ReadNote notes, String noteMark, String pageFormat, Numbering lists, BookmarkText references) {
        this.lists = lists;
        this.references = references;
        this.pageFormat = pageFormat;
        this.notes = notes;
        this.noteMark = noteMark;
        this.drawings = drawings;
        this.file = file;
        this.styles = styles;
        this.part = part;
        this.paragraph = paragraph;
    }

    List<Inline> read(Element element, List<Bookmark> before) throws IOException {
        items.addAll(before);
        visit(element, paragraph.base(), "", paragraph.content().items(), paragraph.content().lines());
        // 块级内容控件或包住单元格的控件只能在其唯一段落中安放一次。
        var parent = element.getParentNode();
        if (parent instanceof Element tc && "tc".equals(tc.getLocalName())) parent = tc.getParentNode();
        if (parent instanceof Element body && "sdtContent".equals(body.getLocalName())
                && body.getParentNode() instanceof Element sdt && "sdt".equals(sdt.getLocalName())
                && body.getElementsByTagNameNS("*", "p").getLength() == 1 && !insideComplex() && controls.isEmpty()
                && hiddenRuns == 0) {
            control(sdt, before.size(), paragraph.base());
        }
        return balance(items);
    }

    private void control(Element sdt, int start, TextStyle base) {
        var value = file.forms().content(sdt, items.subList(start, items.size()), base);
        if (value != null) controls.add(new Range(start, items.size(), value));
    }

    // 静态字形始终按原流程排版。只有含可编辑域的段落才保存第二种视图，书签两边共用。
    List<Inline> formInlines() {
        if (controls.isEmpty()) return null;
        var editable = new ArrayList<Inline>();
        int previous = 0;
        for (var range : controls) {
            if (range.start() < previous || range.end() > items.size()) return null;
            editable.addAll(items.subList(previous, range.start()));
            for (var item : items.subList(range.start(), range.end())) {
                if (item instanceof Bookmark) editable.add(item);
            }
            editable.add(range.control());
            previous = range.end();
        }
        editable.addAll(items.subList(previous, items.size()));
        return balance(editable);
    }

    private static EastAsianGroups.Format eastAsianFormat(Element run, Element properties, boolean sameDirection) {
        if (properties == null || !sameDirection) return null;
        var fit = child(properties, "fitText");
        var layout = child(properties, "eastAsianLayout");
        if (fit == null && !enabled(attr(layout, "combine"))) {
            // MS-OI29500 §17.3.2.10。旋转整组 90° 向左，fitText 与双行合一优先，Word 忽略 vertCompress。
            return enabled(attr(layout, "vert")) ? new EastAsianGroups.Format(number(attr(layout, "id"), 0), 0, "", true) : null;
        }
        // MS-OI29500 §17.3.2.14。显式指定总宽时忽略双行合一和缓存字距。
        if (fit != null) {
            for (var node = run.getParentNode(); node instanceof Element e; node = node.getParentNode()) {
                if ("sdt".equals(e.getLocalName())) return null;
            }
            float width = pt(val(fit), 0);
            return width > 0 && width <= 1584 ? new EastAsianGroups.Format(number(attr(fit, "id"), 0), width, "", false) : null;
        }
        String brackets = switch (attr(layout, "combineBrackets")) {
            case "round" -> "()";
            case "square" -> "[]";
            case "angle" -> "<>";
            case "curly" -> "{}";
            default -> "";
        };
        return new EastAsianGroups.Format(number(attr(layout, "id"), 0), 0, brackets, false);
    }

    private List<Inline> balance(List<Inline> items) {
        // 格内忽略分页和分栏符，普通换行仍占行。域解析后才过滤，避免把跨分页的 REF 缓存当作纯文字刷新。
        if (paragraph.cell() != Styles.CellStyle.NONE && items.stream().anyMatch(LineBreak.class::isInstance)) {
            items = items.stream().filter(i -> !(i instanceof LineBreak b) || b.advance() == Break.LINE).toList();
        }
        if (formats != null) items = EastAsianGroups.group(items, formats, paragraph.style(), file.unicode());
        if (!styles.balanceSpaces()) return List.copyOf(items);
        // 中日文或新版分散对齐允许按字符断词时，西文单词间的普通空格也参与半角平衡。
        // 其他段落只平衡缩进、连续空格和紧邻东亚文字的空格。相邻文字可能在另一 run 中。
        var punctuation = paragraph.style().punctuation();
        boolean distributed = punctuation.modern() && !paragraph.style().rtl()
                && paragraph.style().align().equals("distribute");
        boolean balanceWords = punctuation.breakWords()
                && (punctuation.chinese() || punctuation.language() == PunctuationPairs.JAPANESE)
                || distributed && punctuation.wrapSpaces();
        var balanced = new ArrayList<Inline>();
        boolean afterThai = false;
        for (int index = 0; index < items.size(); index++) {
            if (!(items.get(index) instanceof Text text)) {
                if (!(items.get(index) instanceof Bookmark)) afterThai = false;
                balanced.add(items.get(index));
                continue;
            }
            // 同一个西文字体还配过另一东亚字体时，平衡空格按半格计。先收集，避免段落顺序影响结果。
            var run = text.style().fonts();
            if (!run.singleLatinFace() && !run.ascii().equalsIgnoreCase(run.eastAsia())) {
                styles.notePairedFont(run.ascii());
            }
            String s = text.value();
            int offset = 0;
            for (int i = 0; i < s.length();) {
                int cp = s.codePointAt(i);
                if (!isSpace(cp)) {
                    afterThai = cp >= 0x0e01 && cp <= 0x0e5b;
                    i += Character.charCount(cp);
                    continue;
                }
                // Word 对复杂文字槽和紧跟泰文的普通空格保留字体进宽。以空格前的文字为准，
                // 同段西文、段首缩进及作者写入的 U+3000 仍按各自规则处理。
                if (cp == ' ' && (afterThai || !run.complex().isEmpty())) {
                    while (i < s.length() && s.charAt(i) == ' ') i++;
                    continue;
                }
                // 仅同一 run 西文之后的 U+00A0 参与半角平衡。独立成串和东亚文字之后的
                // U+00A0 保留字体进宽，后续普通空格从头参与。原字符和禁断语义均保留。
                if (cp == 0xA0 && (i == 0 || text.style().fonts().eastAsian(s.codePointBefore(i)))) {
                    while (i < s.length() && s.charAt(i) == 0xA0) i++;
                    continue;
                }
                int end = i + 1;
                while (end < s.length() && isSpace(s.charAt(end))) end++;
                // 跨 run 的符号按它自己的字体槽判断，不继承空格所在 run 的东亚提示。
                boolean left = i == 0 ? besideSpace(items, index, -1) : besideSpace(text, s.codePointBefore(i));
                boolean right = end == s.length() ? besideSpace(items, index, 1) : besideSpace(text, s.codePointAt(end));
                if (end - i > 1 || left || right || cp == ' ' && balanceWords) {
                    if (i > offset) balanced.add(text.part(s.substring(offset, i), false));
                    balanced.add(text.part(s.substring(i, end), true));
                    offset = end;
                }
                i = end;
            }
            if (offset == 0) balanced.add(text);
            else if (offset < s.length()) balanced.add(text.part(s.substring(offset), false));
        }
        // 兼容选项同时影响显式字距：全角字与已平衡的空格使用两份字距，拉丁字母仍用一份。
        if (balanced.stream().noneMatch(i -> i instanceof Text t && adjustsTracking(t.style()))) {
            return List.copyOf(balanced);
        }
        var spaced = new ArrayList<Inline>();
        for (var item : balanced) {
            if (item instanceof Text t && adjustsTracking(t.style())) trackingSlots(t, spaced);
            else spaced.add(item);
        }
        return List.copyOf(spaced);
    }

    private static boolean adjustsTracking(TextStyle style) {
        return style.tracking() != 0 || style.chars().extra() != 0;
    }

    private static void trackingSlots(Text text, List<Inline> out) {
        var style = text.style().trackingSlot(false);
        // 同一 run可包含不同字面，先按字符与空格上下文分段。
        // 已平衡的空格沿用全角显式字距类别，但只取半格网格增量。
        var wide = style.trackingSlot(true);
        if (text.halfSpaces()) wide = wide.gridTracking(.5f);
        var narrow = style.gridTracking(.5f);
        var latin = style.fonts().westernGrid() ? style.gridTracking(1) : narrow;
        String value = text.value();
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            var current = text.halfSpaces() ? wide : balancedStyle(style, wide, narrow, latin, cp);
            int end = i + Character.charCount(cp);
            while (end < value.length()) {
                int next = value.codePointAt(end);
                if (!text.halfSpaces() && current != balancedStyle(style, wide, narrow, latin, next)) break;
                end += Character.charCount(next);
            }
            out.add(new Text(value.substring(i, end), current, text.link(), text.halfSpaces(),
                    text.position(), text.hyphen(), text.origin()));
            i = end;
        }
    }

    private static TextStyle balancedStyle(TextStyle style, TextStyle wide, TextStyle narrow, TextStyle latin, int cp) {
        if (EastAsianCharacters.fullWidth(style, cp)) return wide;
        // 拉丁字位的网格由东亚槽决定。半角假名和半角谚文仍取半格。
        if (cp >= 0xff61 && cp <= 0xffdc) return narrow;
        if (cp < 128 || cp < 0xff00 && Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN)
            return latin;
        return style;
    }

    private static boolean isSpace(int cp) { return cp == ' ' || cp == 0xA0; }

    private static boolean besideSpace(Text text, int cp) {
        return cp <= 32 || cp == 0xA0 || text.style().fonts().eastAsian(cp);
    }

    private boolean besideSpace(List<Inline> items, int start, int step) {
        for (int i = start + step; i >= 0 && i < items.size(); i += step) {
            if (items.get(i) instanceof Bookmark) continue;
            if (!(items.get(i) instanceof Text t) || t.value().isEmpty()) break;
            // 脚注、尾注中的自动注号不算正文。紧随其后的普通空格仍是段首空格。
            if (step < 0 && noteMark != null && t.noteReference()) break;
            int neighbor = step > 0 ? t.value().codePointAt(0) : t.value().codePointBefore(t.value().length());
            return besideSpace(t, neighbor);
        }
        return true;
    }

    private void visit(Element parent, TextStyle style, String link) throws IOException {
        visit(parent, style, link, WordReader.inlineContent(parent), Map.of());
    }

    private void visit(Element parent, TextStyle style, String link,
                       List<Element> parts, Map<Element, String> lines) throws IOException {
        for (var e : parts) {
            switch (e.getLocalName()) {
                case "sdt" -> {
                    int start = items.size();
                    int count = controls.size(), hidden = hiddenRuns;
                    var body = child(e, "sdtContent");
                    if (body == null) continue;
                    visit(body, style, link);
                    if (link.isEmpty() && !insideComplex() && controls.size() == count && hiddenRuns == hidden) {
                        control(e, start, style);
                    }
                }
                case "dir", "bdo" -> {
                    if (!W.equals(e.getNamespaceURI()) && !STRICT_W.equals(e.getNamespaceURI())) continue;
                    // w:dir 提升嵌入层级，w:bdo 强制方向。层级不改变字体槽或 w:rtl 的复杂文字属性。
                    int parentLevel = Math.abs(style.fonts().embedding());
                    if (parentLevel == 0 && paragraph.style().rtl()) parentLevel = 1;
                    int level = "rtl".equals(val(e)) ? (parentLevel + 1) | 1 : (parentLevel + 2) & ~1;
                    // 保留既有显式层级 1..61，超出时保留外层和所有文字。
                    int embedding = "bdo".equals(e.getLocalName()) ? -level : level;
                    visit(e, level <= 61 ? style.withEmbedding(embedding) : style, link);
                }
                case "r" -> {
                    var properties = child(e, "rPr");
                    var run = styles.text(paragraph, properties).withEmbedding(style.fonts().embedding());
                    if (run.hidden() || run.webHidden()) hiddenRuns++;
                    int start = items.size();
                    visit(e, run, link);
                    if (start == items.size()) continue;
                    var format = eastAsianFormat(e, properties, run.fonts().rtl() == paragraph.style().rtl());
                    if (format == null) continue;
                    for (int i = start; i < items.size(); i++) {
                        if (items.get(i) instanceof Text text && !text.webHidden() && text.hyphen() == null
                                && text.value().codePoints().noneMatch(Character::isISOControl)) {
                            if (formats == null) formats = new IdentityHashMap<>();
                            formats.put(text, format);
                        }
                    }
                }
                case "tbl" -> {
                    // 非标准导出有时直接把表格放进 w:p。Word 将表内文字接在前面的 run 后，
                    // 已有换行继续生效。普通嵌套表格属于 w:tc，仍由 Tables 处理。
                    if ("p".equals(parent.getLocalName()) && (W.equals(e.getNamespaceURI())
                            || STRICT_W.equals(e.getNamespaceURI()))) inlineTable(e, style, link);
                }
                case "hyperlink" -> {
                    String anchor = attr(e, "anchor");
                    String id = rel(e, "id");
                    String href = id.isEmpty() && !anchor.isBlank() ? "#" + anchor : file.hyperlink(part, id);
                    visit(e, style, href);
                }
                case "bookmarkStart" -> addBookmark(e, pageFormat, items);
                case "fldSimple" -> {
                    var state = new FieldState(items.size(), e, hiddenRuns, current);
                    current = state;
                    visit(e, style, link);
                    // 内层未闭合的指令不能吞掉简单域之后的正文。
                    current = state.parent;
                    finishField(state, style, link);
                }
                case "fldChar" -> {
                    String type = attr(e, "fldCharType");
                    if ("begin".equals(type)) {
                        current = new FieldState(items.size(), e, hiddenRuns, current);
                    } else if (current != null && current.simple) {
                        // 残缺的域标记不关闭外层复合域，保留本层已有结果。
                        current.nested = true;
                    } else if (current != null && "separate".equals(type)) {
                        current.result = true;
                    } else if (current != null && "end".equals(type)) {
                        var state = current;
                        current = state.parent;
                        finishField(state, style, link);
                    }
                }
                case "instrText" -> {
                    if (current != null && !current.simple) current.append(e.getTextContent(), style);
                }
                default -> {
                    if (current != null && !current.displaysResult()) continue;
                    String kind = e.getLocalName();
                    if ("footnoteReference".equals(kind) || "endnoteReference".equals(kind)) {
                        // 隐藏的是引用标记。注文本身的显隐由注区决定，自动注号仍按引用顺序计数。
                        var note = notes.read(e);
                        if (note == null) continue;
                        items.add(new NoteCall(note));
                        if (!style.hidden() && !note.mark().isEmpty()) items.add(new Text(note, style));
                    } else if (!style.hidden()) {
                        visible(e, style, link, lines);
                    }
                }
            }
        }
    }

    private void inlineTable(Element table, TextStyle style, String link) throws IOException {
        boolean firstRow = true;
        for (var row : content(table)) {
            if (!"tr".equals(row.getLocalName())) continue;
            if (!firstRow) items.add(new LineBreak(style));
            firstRow = false;
            boolean firstCell = true;
            for (var cell : content(row)) {
                if (!"tc".equals(cell.getLocalName())) continue;
                if (!firstCell) items.add(new Text("\t", style, link));
                firstCell = false;
                boolean first = true;
                for (var block : content(cell)) {
                    if (!"p".equals(block.getLocalName()) && !"tbl".equals(block.getLocalName())) continue;
                    if (!first) items.add(new LineBreak(style));
                    first = false;
                    if ("p".equals(block.getLocalName())) {
                        var content = EquationReader.paragraph(block, styles.mathAlignment(), !paragraph.marker().isEmpty());
                        visit(block, style, link, content.items(), content.lines());
                    } else inlineTable(block, style, link);
                }
            }
        }
    }

    private void finishField(FieldState field, TextStyle style, String enclosingLink) {
        if (field.inInstruction) return;
        String instruction = field.command();
        String code = instruction.trim();
        String[] parts = code.split("\\s+");
        String op = parts[0].toUpperCase(Locale.ROOT);
        var result = items.subList(field.start, items.size());
        boolean visible = hiddenRuns == field.hiddenAtStart && !style.hidden() && !style.webHidden();
        boolean standalone = visible && !insideComplex();
        if (op.equals("SET") && parts.length >= 3) {
            // §17.16.5.57。赋值域本身不显示缓存，保留书签及位于域外的 REF 结果。
            if (controls.isEmpty() || Lists.last(controls).end() <= field.start) {
                result.removeIf(i -> !(i instanceof Bookmark));
            }
        } else if (op.equals("LISTNUM") || op.equals("AUTONUMLGL") || op.equals("AUTONUM") || op.equals("AUTONUMOUT")) {
            if (!standalone) return;
            String label;
            if (op.equals("LISTNUM")) {
                // MS-OI29500 §2.1.484。嵌套域不计数。有段落编号时还要解析对应的列表级别。
                if (field.parent != null) return;
                boolean marked = !paragraph.marker().isEmpty() || !paragraph.pictureBullet().isEmpty();
                label = lists.listNumber(parts, !listNumbered, marked);
                if (!label.isEmpty()) listNumbered = true;
            } else {
                // AUTONUM 同段只递增一次。已有结果和锁定域保留原文，但仍占用序号。
                label = lists.automatic(parts, paragraph.style().heading(), !numbered);
                numbered = true;
            }
            if (field.locked || !result.isEmpty() || label.isEmpty()) return;
            if (field.codeStyle != null) style = field.codeStyle;
            if (!style.hidden() && !style.webHidden()) items.add(new Text(label, style, enclosingLink));
        } else if (op.equals("EQ")) {
            if (field.locked || !standalone) return;
            if (field.codeStyle != null) style = field.codeStyle;
            if (style.hidden() || style.webHidden()) return;
            List<Text> cache = List.of();
            if (!result.isEmpty()) {
                // 缓存仍是正文。文字层无法表达段落双向顺序、链接区域和字符框。
                if (protectedResult(field) || paragraph.style().rtl() || !enclosingLink.isEmpty()) return;
                cache = new ArrayList<>();
                for (var item : result) {
                    if (!(item instanceof Text t) || t.origin() != Text.Origin.CONTENT || t.hyphen() != null
                            || t.position() != null || !t.link().isEmpty() || t.style().hidden() || t.webHidden()
                            || t.style().fonts().rtl() || t.style().fonts().embedding() != 0 || t.style().paintsSpaces() || t.style().underline()
                            || formats != null && formats.containsKey(t)) return;
                    cache.add(t);
                }
            }
            var equation = LegacyEquation.read(instruction, style, enclosingLink, field.changes, field.nested, cache);
            if (equation != null) {
                result.clear();
                result.add(equation);
            } else if (result.isEmpty()) file.warn("旧式 EQ 公式没有缓存且无法完整解析");
        } else if (op.equals("FORMCHECKBOX") && child(field.form, "checkBox") != null) {
            // 域结果可以为空，也可以保留旧的显示文字。用当前值覆盖默认值，保留域内书签。
            var box = child(field.form, "checkBox");
            var state = child(box, "checked");
            boolean checked = on(state != null ? state : child(box, "default"));
            result.removeIf(i -> !(i instanceof Bookmark));
            if (field.codeStyle != null) style = field.codeStyle;
            if (style.hidden()) return;
            String size = val(child(box, "size"));
            float points = halfPoints(size, 0);
            if (points > 0) style = style.scaled(points / style.size());
            // 字号仍按该 run 的 sz / szCs 或显式 size 取值，静态和交互外观共用同一份方框格式。
            style = style.withFonts(style.fonts().forLegacyCheckBox());
            result.add(new CheckBox(val(child(field.form, "name")), checked, style));
            if (!field.locked && standalone && !style.webHidden()) {
                var control = file.forms().legacy(op, field.form, result, style);
                if (control != null) controls.add(new Range(field.start, items.size(), control));
            }
        } else if (op.equals("FORMTEXT") || op.equals("FORMDROPDOWN") || op.equals("MACROBUTTON")) {
            if (field.locked || !standalone) return;
            if (field.codeStyle != null) style = field.codeStyle;
            if (style.hidden() || style.webHidden()) return;
            var control = op.equals("MACROBUTTON") ? file.forms().button(field.field, code, result, style)
                    : file.forms().legacy(op, field.form, result, style);
            if (control != null) {
                // 静态视图仍使用原文，只保留缓存来源。交互视图按范围替换为控件。
                if (op.equals("FORMTEXT")) {
                    result.replaceAll(item -> item instanceof Text t && !t.noteReference()
                            ? carryFormat(t, t.formText()) : item);
                }
                // 旧式下拉域可以只存选项而不存显示文字。静态视图补出同一个选中值，
                // 有缓存时仍按原格式显示。范围包含补出的文字，交互视图只保留控件。
                if (op.equals("FORMDROPDOWN") && control.cached().isEmpty() && !control.value().isEmpty()) {
                    result.add(new Text(control.display(), control.style(), enclosingLink));
                }
                controls.add(new Range(field.start, items.size(), control));
            }
        } else if (op.equals("REF") && parts.length > 1) {
            // 内层域即便只产生一段文字，也不能被外层 REF 刷掉，尤其是锁定的域结果。
            if (field.locked || !visible || protectedResult(field)) return;
            reference(parts, result, field.codeStyle == null ? style : field.codeStyle, enclosingLink);
        } else if (op.equals("STYLEREF")) {
            if (field.locked || !standalone || result.stream().anyMatch(i -> !(i instanceof Text))) return;
            var ref = HeadingFields.parse(code, styles);
            if (ref == null) return;
            var cached = new StringBuilder();
            String link = enclosingLink;
            for (var item : result) {
                var t = (Text) item;
                if (t.webHidden() || t.style().hidden()) return;
                if (cached.isEmpty()) {
                    style = t.style();
                    link = t.link();
                }
                cached.append(t.value());
            }
            result.clear();
            items.add(new Field(FieldKind.STYLEREF, "", "", style, cached.toString(), link, ref));
        } else if (op.equals("PAGE") || op.equals("NUMPAGES") || op.equals("PAGEREF") && parts.length > 1) {
            if (field.locked) return;
            String bookmark = op.equals("PAGEREF") ? parts[1].replace("\"", "") : "";
            String format = op.equals("PAGE") ? pageFormat : "", link = "";
            boolean reference = op.equals("PAGEREF");
            boolean mergeFormat = false;
            for (int i = reference ? 2 : 1; i < parts.length; i++) {
                if (parts[i].equalsIgnoreCase("\\p")) return; // 相对位置字段保留原文。
                if (parts[i].equalsIgnoreCase("\\h") && !bookmark.isBlank()) link = "#" + bookmark;
                else if (parts[i].equals("\\*") && i + 1 < parts.length) {
                    if (parts[i + 1].equalsIgnoreCase("MERGEFORMAT")) mergeFormat = true;
                    format = switch (parts[++i]) {
                        case "ROMAN" -> "upperRoman";
                        case "roman" -> "lowerRoman";
                        case "ALPHABETIC" -> "upperLetter";
                        case "alphabetic" -> "lowerLetter";
                        case "Arabic", "ARABIC" -> "decimal";
                        default -> !reference || parts[i].equalsIgnoreCase("MERGEFORMAT")
                                || parts[i].equalsIgnoreCase("CHARFORMAT") ? format : null;
                    };
                    if (format == null) return;
                } else if (reference) {
                    // 未识别的相对位置、数字图样等不能按普通页码重写。
                    return;
                }
            }
            var cached = new StringBuilder();
            for (Inline item : result) {
                if (item instanceof Text text) {
                    cached.append(text.value());
                    if (link.isEmpty()) link = text.link();
                    style = text.style();
                }
            }
            // 刷新 PAGE、NUMPAGES 时 Word 采用域指令首个非空 run 的格式。
            // 简单域没有指令 run，沿用段落的文字样式，不继承段落标记。
            // MERGEFORMAT 保留已有结果格式。书签引用、锁定域与隐藏结果不参与。
            if (!reference && visible && (!mergeFormat || cached.isEmpty())) {
                if (field.codeStyle != null) style = field.codeStyle;
                else if (field.simple)
                    style = styles.text(paragraph, null).withEmbedding(style.fonts().embedding());
            }
            result.clear();
            if (!style.hidden()) items.add(new Field(FieldKind.valueOf(op), bookmark, format, style,
                    cached.toString(), link, null));
        } else if (op.equals("HYPERLINK")) {
            var match = LINK.matcher(code);
            if (match.find()) {
                String value = match.group(2) == null ? match.group(3) : match.group(2);
                String target = match.group(1) == null ? file.safeLink(value) : "#" + value;
                result.replaceAll(item -> item instanceof Text t ? carryFormat(t, t.withLink(target)) : item);
            }
        }
    }

    // 域替换发生在东亚组合文字归并之前。它的格式按原 run 身份保存。
    private Text carryFormat(Text source, Text target) {
        if (formats != null && source != target && formats.containsKey(source)) {
            formats.put(target, formats.remove(source));
        }
        return target;
    }

    private boolean protectedResult(FieldState field) {
        // 只保护实际访问过的嵌套域。删除修订、未选择的备用分支中也可能保留旧的域标记。
        return field.parent != null || field.nested
                || !controls.isEmpty() && Lists.last(controls).end() > field.start;
    }

    private void reference(String[] parts, List<Inline> result, TextStyle style, String link) {
        String name = parts[1];
        if (name.length() > 1 && name.startsWith("\"") && name.endsWith("\"")) {
            name = name.substring(1, name.length() - 1);
        }
        if (name.isBlank() || name.contains("\"") || name.contains("\\")) return;
        boolean plain = true;
        for (int i = 2; i < parts.length; i++) {
            if (parts[i].equalsIgnoreCase("\\h")) {
                if (link.isEmpty()) link = "#" + name;
            } else if (parts[i].equals("\\*") && i + 1 < parts.length && parts[i + 1].equalsIgnoreCase("MERGEFORMAT")) {
                i++;
            } else {
                // 编号、相对位置、格式开关等保留原结果。显式跳转与刷新文字互相独立。
                plain = false;
            }
        }
        for (int i = 0; i < result.size(); i++) {
            if (!(result.get(i) instanceof Text t) || t.noteReference() || t.position() != null || t.hyphen() != null
                    || t.value().contains("\t") || t.style().hidden() || t.webHidden()) {
                plain = false;
                continue;
            }
            if (i == 0) style = t.style();
            if (!style.equals(t.style()) || !t.link().isEmpty() || formats != null && formats.containsKey(t)) plain = false;
            if (!link.isEmpty() && t.link().isEmpty()) {
                result.set(i, carryFormat(t, t.withLink(link)));
            }
        }
        if (!plain || style.hidden() || style.webHidden()) return;
        var target = references.target(name);
        if (target == null) return;
        String value = target.text(styles);
        if (value.isBlank()) return;
        result.clear();
        addText(style.applyCaps(value), style, link);
        // 书签包围一个完整段落时，REF 还包含该段的段落标记。段内书签仅带文字。
        if (target.paragraphMark()) {
            if (paragraphEnds == null) paragraphEnds = new ArrayList<>();
            paragraphEnds.add(items.size());
        }
    }

    List<Integer> paragraphEnds(List<Inline> inlines) {
        // 复合排版或空格平衡重组了 run 时，原索引不能再用来分段。
        if (paragraphEnds == null || formats != null || items.size() != inlines.size()) return List.of();
        return paragraphEnds;
    }

    private void addText(String value, TextStyle style, String link) {
        var fonts = style.fonts();
        if (style.vertical().equals("baseline")) {
            items.add(new Text(value, style, link));
            return;
        }
        // 同一串上下标可能同时使用西文和东亚字体，两者的字号缩放不同。
        for (int i = 0; i < value.length();) {
            var family = fonts.family(value.codePointAt(i));
            int j = i + Character.charCount(value.codePointAt(i));
            while (j < value.length() && family.equals(fonts.family(value.codePointAt(j)))) {
                j += Character.charCount(value.codePointAt(j));
            }
            items.add(new Text(value.substring(i, j), style.indexFont(family), link));
            i = j;
        }
    }

    private void visible(Element e, TextStyle style, String link, Map<Element, String> lines) throws IOException {
        switch (e.getLocalName()) {
            case "t" -> {
                String value = style.applyCaps(runText(e));
                // Word 在 w:t 中直接显示 U+00AD，只有 softHyphen 元素才是可选断点。
                // 保留 U+2011 本身，让字体选择和字宽测量使用其原生字形。
                int start = 0;
                for (int i = value.indexOf('\u00ad'); i >= 0; i = value.indexOf('\u00ad', start)) {
                    if (start < i) addText(value.substring(start, i), style, link);
                    items.add(paragraph.style().punctuation().breakWords()
                            ? new Text("-", style, link) : new Text(Hyphen.NO_BREAK, style, link));
                    start = i + 1;
                }
                if (start < value.length()) addText(value.substring(start), style, link);
            }
            case "tab" -> items.add(new Text("\t", style, link));
            case "ptab" -> {
                String align = attr(e, "alignment");
                var stop = switch (align) {
                    case "left", "center", "right" ->
                            new PositionTab(align, "indent".equals(attr(e, "relativeTo")), attr(e, "leader"));
                    default -> null;
                };
                items.add(new Text("\t", style, link, false, stop));
            }
            case "noBreakHyphen" -> items.add(new Text(Hyphen.NO_BREAK, style, link));
            case "softHyphen" -> items.add(new Text(Hyphen.OPTIONAL, style, link));
            // 脚注和尾注不能在引用位置强制正文另起一页或一栏，Word 在注内按换行显示。
            case "br", "cr" -> {
                boolean br = "br".equals(e.getLocalName());
                Break advance = !br || noteMark != null ? Break.LINE : switch (attr(e, "type")) {
                    case "page" -> Break.PAGE;
                    case "column" -> Break.COLUMN;
                    default -> Break.LINE;
                };
                boolean justify = advance == Break.LINE && styles.expandManualLine() && paragraph.style().justifiesLines();
                if (advance == Break.LINE && paragraph.style().rtl() && e.getParentNode() instanceof Element run) {
                    style = styles.lineMark(paragraph, child(run, "rPr"), style);
                }
                items.add(new LineBreak(style, advance, br && "all".equals(attr(e, "clear")), justify, false,
                        br ? LineBreak.Origin.BR : LineBreak.Origin.CR));
            }
            case "ruby" -> ruby(e, style, link);
            case "drawing", "pict", "object" -> image(e, style, link);
            case "separator", "continuationSeparator" ->
                    items.add(new NoteRule("continuationSeparator".equals(e.getLocalName()), style));
            case "footnoteRef", "endnoteRef" -> {
                if (noteMark != null && !noteMark.isEmpty())
                    items.add(new Text(noteMark, style, link, false, null, null, Text.Origin.NOTE_REFERENCE));
            }
            case "oMath", "oMathPara" -> items.add(EquationReader.read(e, styles, paragraph, file, link,
                    lines.getOrDefault(e, "")));
            case "sym", "symEx" -> {
                var mark = WordReader.symbol(e, style, link, file);
                if (mark != null) items.add(mark);
            }
            default -> {
                if (plainRunWrapper(e)) visit(e, style, link);
            }
        }
    }

    // Word 会展开段落中无属性的非标准包装。只接受同一命名空间的纯文本 run，
    // 仍由普通行内路径处理字体和隐藏属性。不要递归展开扩展数据、控件或域。
    private static boolean plainRunWrapper(Element e) {
        String ns = e.getNamespaceURI();
        if (!e.hasChildNodes() || e.hasAttributes() || !W.equals(ns) && !STRICT_W.equals(ns)
                || !(e.getParentNode() instanceof Element p) || !"p".equals(p.getLocalName())
                || !ns.equals(p.getNamespaceURI())) return false;
        var runs = children(e);
        for (var run : runs) {
            if (!"r".equals(run.getLocalName()) || !ns.equals(run.getNamespaceURI())) return false;
            for (var part : children(run)) {
                String name = part.getLocalName();
                if (!ns.equals(part.getNamespaceURI()) || !"rPr".equals(name) && !"t".equals(name)) return false;
            }
        }
        return !runs.isEmpty();
    }

    private void ruby(Element ruby, TextStyle style, String link) {
        var settings = child(ruby, "rubyPr");
        float size = halfPoints(val(child(settings, "hpsBaseText")), 0);
        if (size <= 0) size = style.size();
        // Word 的基文按普通 run 继承字号。hpsBaseText 不替代缺省的 w:sz，仍供注音缺省值换算。
        var base = rubyText(child(ruby, "rubyBase"), 0, link);
        var reading = rubyText(child(ruby, "rt"), halfPoints(val(child(settings, "hps")), (int) size / 2f), link);
        if (base.isEmpty() || reading.isEmpty()) {
            items.addAll(base);
            items.addAll(reading);
            return;
        }
        String align = switch (val(child(settings, "rubyAlign"))) {
            case "left" -> "left";
            case "right" -> "right";
            case "distributeLetter" -> "justify";
            case "distributeSpace" -> "around";
            default -> "center";
        };
        float raise = Math.max(0, halfPoints(val(child(settings, "hpsRaise")), size));
        items.add(new Ruby(List.of(base, reading), align, raise));
    }

    private List<Text> rubyText(Element part, float fallback, String link) {
        var runs = new ArrayList<Text>();
        for (var r : content(part)) {
            if (!"r".equals(r.getLocalName())) continue;
            var properties = child(r, "rPr");
            var run = styles.text(paragraph, properties);
            if (run.hidden()) continue;
            if (run.webHidden()) hiddenRuns++;
            if (child(properties, "sz") == null && fallback > 0) run = run.scaled(fallback / run.size());
            for (var e : content(r)) {
                if (!"t".equals(e.getLocalName())) continue;
                var value = wordText(e).replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
                if (!value.isEmpty()) runs.add(new Text(value, run, link));
            }
        }
        return List.copyOf(runs);
    }

    private void image(Element drawing, TextStyle style, String link) throws IOException {
        int start = items.size();
        if ("pict".equals(drawing.getLocalName()) && child(drawing, "shapetype") != null
                && children(drawing).stream().allMatch(e -> "shapetype".equals(e.getLocalName()))) return;
        var rule = Drawings.horizontalRule(drawing, style);
        if (rule != null) {
            items.add(rule);
            return;
        }
        var layers = drawings.read(drawing, link, alternatives);
        if (layers.isEmpty() || layers.size() == 1
                && Lists.first(layers) instanceof Group group && group.children().isEmpty()) {
            var fallback = AlternateContent.diagramFallback(drawing);
            if (fallback != null) {
                visit(fallback, style, link);
                if (items.size() > start) return;
            }
        }
        for (var layer : layers) items.add(new DrawingRun(layer, style));
        if (layers.isEmpty()) {
            var props = find(drawing, "docPr");
            String alt = or(attr(props, "descr"), attr(props, "title"));
            if (!alt.isBlank()) items.add(new Text(alt, style, link));
        }
        // 控件替换仅适用单个预览，不能把同一 pict 的其余图层一并替换。
        if (!insideComplex() && link.isEmpty() && !style.webHidden()
                && (layers.isEmpty() || layers.size() == 1 && Lists.first(layers).anchor() == null)) {
            var field = file.forms().embedded(file, part, child(drawing, "control"), style);
            if (field != null) controls.add(new Range(start, items.size(), field));
        }
    }
}

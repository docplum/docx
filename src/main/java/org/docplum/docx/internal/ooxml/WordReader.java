package org.docplum.docx.internal.ooxml;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.math.EquationReader;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.BookmarkNames;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.Document;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.FieldKind;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Marker;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.Model.NoteDividers;
import org.docplum.docx.internal.model.Model.NoteRule;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Paragraph.DropCap;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.LayoutDefaults;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section;
import org.docplum.docx.internal.model.section.Section.Chapter;
import org.docplum.docx.internal.model.section.Section.Column;
import org.docplum.docx.internal.model.section.Section.Columns;
import org.docplum.docx.internal.model.section.Section.LineNumbers;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.text.NumberText;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphBorders;
import org.docplum.docx.internal.model.text.ParagraphStyle.Punctuation;
import org.docplum.docx.internal.model.text.ParagraphStyle.RunAlignment;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.ooxml.fields.BookmarkText;
import org.docplum.docx.internal.ooxml.fields.HeadingFields;
import org.docplum.docx.internal.ooxml.forms.ContentControls;
import org.docplum.docx.internal.ooxml.numbering.Numbering;
import org.docplum.docx.internal.ooxml.opc.PackageSource;
import org.docplum.docx.internal.ooxml.opc.WordPackage;
import org.docplum.docx.internal.ooxml.styles.FontTable;
import org.docplum.docx.internal.ooxml.styles.StyleTemplate;
import org.docplum.docx.internal.ooxml.styles.Styles;
import org.docplum.docx.internal.typography.font.FontFallbacks;
import org.docplum.docx.internal.typography.font.SymbolCodes;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.docplum.docx.internal.ooxml.Xml.*;
import static org.docplum.docx.internal.ooxml.styles.ParagraphProperties.directProperty;
import static org.docplum.docx.internal.ooxml.styles.ParagraphProperties.firstContent;

public final class WordReader {
    private final WordPackage file;
    private final String main;
    private final Element core;
    private final ContentControls controls;
    private final Styles styles;
    private final BookmarkText references;
    private final List<Element> items;
    private final Element lastSection;
    private final Element numbering;
    private String numberingPart;
    private Map<String, Drawings.BulletImage> pictureBullets;
    private final FontFallbacks fontFallbacks;
    private final boolean evenOdd;
    private final boolean facingPages;
    private final boolean mirrorMargins;
    private final boolean gutterAtTop;
    private final boolean solidBackground;
    private final boolean balance;
    private final boolean suppressBeforeAfterBreak;
    private final NoteStory footnotes;
    private final NoteStory endnotes;
    private final Map<String, Note> notes = new LinkedHashMap<>();
    private final Map<String, List<Block>> margins = new HashMap<>();
    private final Set<String> bookmarks = new HashSet<>();
    private final List<Field> pageRefs = new ArrayList<>();
    private final Set<String> bodyHeadings = new HashSet<>();
    private final Set<String> marginHeadings = new HashSet<>();

    public static Document read(PackageSource source, LayoutDefaults fallback, DocxDocument.OpenOptions options)
            throws IOException {
        var unicode = UnicodeLayout.select(options.unicodeBackend());
        var file = new WordPackage(source, unicode, options.maxEmbeddedWorkbookBytes());
        if (!unicode.warning().isEmpty()) file.warn(unicode.warning());
        return new WordReader(file, fallback, options).read();
    }

    private WordReader(WordPackage file, LayoutDefaults fallback, DocxDocument.OpenOptions options) throws IOException {
        this.file = file;
        main = file.mainPart(false);
        core = coreProperties();
        controls = options.refreshControls() ? new ContentControls(file, main, core) : null;
        var doc = story(main);
        var body = child(doc, "body");
        if (!"document".equals(doc.getLocalName()) || !(W.equals(doc.getNamespaceURI())
                || STRICT_W.equals(doc.getNamespaceURI())) || body == null) {
            throw new IOException("DOCX 主文档缺少 Word 正文");
        }
        var background = child(doc, "background");
        solidBackground = !attr(background, "color").isEmpty() && children(background).isEmpty();
        references = new BookmarkText(body);
        items = blockContent(body);
        lastSection = child(body, "sectPr");
        var settings = file.optional(main, "settings");
        mergeCompatibility(settings);
        file.forms().protection(child(settings, "documentProtection"));
        var fontTable = file.optional(main, "fontTable");
        Element template = options.styleTemplate() != null && on(child(settings, "linkStyles"))
                ? StyleTemplate.read(options.styleTemplate()) : null;
        var divIds = body.getElementsByTagNameNS(body.getNamespaceURI(), "divId");
        var web = divIds.item(0) == null ? null : file.optional(main, "webSettings");
        styles = new Styles(file.optional(main, "styles"), file.optional(main, "theme"), settings, fontTable,
                hasPaperSize() ? null : fallback, template, controls, options, web, divIds, file.unicode());
        fontFallbacks = FontTable.read(fontTable);
        numbering = file.optional(main, "numbering");
        footnotes = new NoteStory(false, settings);
        endnotes = new NoteStory(true, settings);
        evenOdd = on(child(settings, "evenAndOddHeaders"));
        mirrorMargins = on(child(settings, "mirrorMargins"));
        facingPages = evenOdd || mirrorMargins;
        gutterAtTop = on(child(settings, "gutterAtTop"));
        var compat = child(settings, "compat");
        balance = !on(child(compat, "noColumnBalance"));
        suppressBeforeAfterBreak = on(child(compat, "suppressSpBfAfterPgBrk"));
    }

    // 有的导出器把开关和命名选项写入不同的 compat。补全前段未声明的项，不改变原有冲突优先级。
    private static void mergeCompatibility(Element settings) {
        var groups = children(settings).stream().filter(e -> "compat".equals(e.getLocalName())).toList();
        if (groups.size() < 2) return;
        var first = Lists.first(groups);
        var declared = new HashSet<String>();
        for (var group : groups) {
            for (var option : children(group)) {
                String key = "compatSetting".equals(option.getLocalName()) ? attr(option, "name") : option.getLocalName();
                if (declared.add(key) && group != first) first.appendChild(option);
            }
        }
    }

    private Element story(String path) throws IOException {
        var story = file.xml(path, main.equals(path));
        if (controls != null) controls.refresh(story);
        return story;
    }

    private Element sectionEnd(int index) {
        return index == items.size() ? lastSection : directProperty(items.get(index), "sectPr");
    }

    private boolean nextContinuous(int end) {
        for (int i = end + 1; i <= items.size(); i++) {
            var properties = sectionEnd(i);
            if (properties != null) return "continuous".equals(val(child(properties, "type")));
        }
        return false;
    }

    // 与分页使用同一组有效节属性。历史修订、已删除的分节符和未选用的兼容分支不参与判断。
    private boolean hasPaperSize() {
        for (int i = items.size(); i >= 0; i--) {
            var size = child(sectionEnd(i), "pgSz");
            if (!attr(size, "w").isEmpty() || !attr(size, "h").isEmpty()) return true;
        }
        return false;
    }

    private Document read() throws IOException {
        var sections = new ArrayList<Section>();
        var part = new Part(main);
        var headers = new HashMap<String, List<Block>>();
        var footers = new HashMap<String, List<Block>>();
        // 节属性位于节尾。先确定边界，再把网格应用到本节所有正文和表格，编号跨节延续。
        int start = 0;
        float previousAfter = 0;
        for (int i = 0; i <= items.size(); i++) {
            boolean last = i == items.size();
            var end = sectionEnd(i);
            if (!last && end == null) continue;
            footnotes.section(end);
            endnotes.section(end);
            var paper = paper(end);
            part.drawings.paper = paper;
            part.bidiSection = on(child(end, "bidi"));
            part.verticalSection = "tbRl".equals(val(child(end, "textDirection")));
            var columns = columns(end, paper);
            part.grid = styles.grid(child(end, "docGrid"), columns.width(paper));
            // 连续分节可在同一页切换 PAGE 的数字格式。复用的页眉页脚在绘制时按所属页面解析。
            var pageNumber = child(end, "pgNumType");
            part.pageFormat = or(attr(pageNumber, "fmt"), "decimal");
            part.lineNumbers = styles.lineNumbers(child(end, "lnNumType"), sections.size(), columns.count(), part.grid);
            // 空分节符与上一段共用末行。名称和页号格式属于本节，不能挪到下一节的第一段。
            boolean emptyMark = !last && emptySectionMark(items.get(i));
            int stop = last || emptyMark ? i : i + 1;
            var blocks = part.blocks(items.subList(start, stop), Styles.CellStyle.NONE);
            var endBookmarks = new ArrayList<Bookmark>();
            boolean markLine = emptyMark && blocks.isEmpty();
            if (markLine) {
                part.block(items.get(i), blocks, Styles.CellStyle.NONE);
            } else if (emptyMark) {
                for (var node : content(items.get(i))) {
                    if ("bookmarkStart".equals(node.getLocalName())) Inlines.addBookmark(node, part.pageFormat, endBookmarks);
                }
                for (var target : endBookmarks) bookmarks.add(target.name());
            }
            // 文末表格补的行只借用默认段落的字号和间距，不带段饰。
            if (last && !blocks.isEmpty() && Lists.last(blocks) instanceof Table) {
                var tail = styles.paragraph(null, new Numbering(numbering, styles), part.grid, Styles.CellStyle.NONE);
                var s = tail.style();
                blocks.add(blank(emptyLine(s.before(), s.after(), s.line(), s.rule()), tail.base()));
            } else if (last && !blocks.isEmpty() && Lists.last(blocks) instanceof Paragraph p
                    && !p.style().pageBefore() && p.style().heading() == 0 && p.style().frame() == null
                    && p.hiddenEndMark()) {
                // 原稿已有末段，表后不再补行。书签沿用节尾落点，分页、分节及可见段饰保留。
                for (var item : p.inlines()) endBookmarks.add((Bookmark) item);
                Lists.removeLast(blocks);
            }
            var sectionMark = last ? null : styles.paragraph(items.get(i), new Numbering(numbering, styles), part.grid,
                    Styles.CellStyle.NONE);
            var mark = sectionMark == null ? null : sectionMark.style();
            // 旧版的浮表不提供可借用的正文行。整节只有浮表时，连续分节符也须保留自己的行高。
            if (sectionMark != null && emptyMark && !blocks.isEmpty() && Lists.last(blocks) instanceof Table
                    && nextContinuous(i) && (!styles.legacyLayout()
                    || blocks.stream().allMatch(b -> b instanceof Table table && table.position() != null))) {
                markLine = true;
                blocks.add(new Paragraph(mark, sectionMark.base(), sectionMark.marker(), List.of()));
            }
            // 分页符后紧跟独占一段的分节符，末行借用分节符的行距，仍沿用原段的对齐和缩进。
            if (mark != null && i > start && !blocks.isEmpty() && Lists.last(blocks) instanceof Paragraph p && !p.inlines().isEmpty()
                    && Lists.last(p.inlines()).advance() == Break.PAGE && emptyMark) {
                blocks.set(blocks.size() - 1, new Paragraph(p.style(), p.base(), p.marker(), p.inlines(), mark, p.formInlines(), p.initial()));
            }
            boolean trailingMark = markLine && !blocks.isEmpty() && Lists.last(blocks) instanceof Paragraph p
                    && p.marker().isEmpty() && Part.bookmarksOnly(p);
            var endMark = trailingMark ? Section.EndMark.OWN_LINE
                    : last || emptyMark ? Section.EndMark.NONE : Section.EndMark.ATTACHED;
            // 空标题即使只承载分节符，仍然结束上一标题的引用范围。保留锚点，不为它另排空行。
            Paragraph endHeading = null;
            if (mark != null && mark.heading() > 0 && sectionMark.marker().isEmpty()) {
                if (emptyMark && !markLine) {
                    endHeading = new Paragraph(mark, sectionMark.base(), sectionMark.marker(), List.of());
                } else if (!blocks.isEmpty() && Lists.last(blocks) instanceof Paragraph p
                        && p.initial() == null && p.style().styleId().equals(mark.styleId()) && Part.bookmarksOnly(p)) {
                    endHeading = p;
                }
            }
            sections.add(section(end, paper, columns, blocks, headers, footers, previousAfter, sections.isEmpty(),
                    endMark, endHeading, List.copyOf(endBookmarks), part.verticalSection));
            // 即使分节符不输出空行，其段后距仍会折抵下一节首段的段前距。要求累加时保留完整段前距。
            if (mark != null) previousAfter = mark.addSpacing() ? 0 : mark.after();
            start = i + 1;
        }
        HeadingFields.body(sections, bodyHeadings);
        bookmarks.addAll(notes.keySet());
        var names = BookmarkNames.of(bookmarks);
        boolean missingReference = false;
        for (var ref : pageRefs) {
            if (!names.resolve(ref.bookmark()).isEmpty()) continue;
            missingReference = true;
        }
        if (missingReference) file.warn("页码引用找不到对应的书签，保留原文缓存");
        return new Document(List.copyOf(sections), List.copyOf(notes.values()), file.warnings(),
                fontFallbacks, names, property("creator"),
                Set.copyOf(marginHeadings), styles.pairedFonts(), file.unicode());
    }

    private Element coreProperties() {
        try {
            return file.optional("", "core-properties");
        } catch (IOException ex) {
            file.warn("未能读取 DOCX 核心属性，已略过作者信息");
            return null;
        }
    }

    // 作者由包级核心属性指定。最后修改人、修订作者、批注作者都不是此字段的替代值。
    private String property(String name) {
        if (core == null || !"coreProperties".equals(core.getLocalName())) return "";
        for (var property : children(core)) {
            if (name.equals(property.getLocalName())
                    && "http://purl.org/dc/elements/1.1/".equals(property.getNamespaceURI())) {
                return property.getTextContent();
            }
        }
        return "";
    }

    private Paper paper(Element props) throws IOException {
        var size = child(props, "pgSz");
        var margin = child(props, "pgMar");
        float width = pt(attr(size, "w"), styles.fallback() == null ? 595.3f : styles.fallback().widthPt());
        float height = pt(attr(size, "h"), styles.fallback() == null ? 841.9f : styles.fallback().heightPt());
        // pgSz 的宽、高是页面实际尺寸，orient 描述纸张进纸方向，不再交换回退尺寸。
        float gutter = pt(attr(margin, "gutter"), 0);
        boolean rightGutter = on(child(props, "rtlGutter"));
        float top = pt(attr(margin, "top"), 72);
        // 负号表示固定边界。上装订线增加边距的绝对值，不能改变固定边界的语义。
        if (gutterAtTop) top += top < 0 ? -gutter : gutter;
        // Word 同时指定顶部装订和镜像时不互换左右边距，即使装订线宽度为零。
        var paper = new Paper(width, height,
                pt(attr(margin, "left"), 72) + (gutterAtTop || rightGutter ? 0 : gutter),
                pt(attr(margin, "right"), 72) + (!gutterAtTop && rightGutter ? gutter : 0),
                top,
                pt(attr(margin, "bottom"), 72), pt(attr(margin, "header"), 36),
                pt(attr(margin, "footer"), 36), number(attr(size, "code"), 0), mirrorMargins && !gutterAtTop);
        if (width <= 0 || height <= 0 || paper.textHeight() <= 0 || paper.textWidth() <= 0) {
            throw new IOException("DOCX 的页边距或纸张尺寸无效");
        }
        return paper;
    }

    private Columns columns(Element props, Paper paper) throws IOException {
        var cols = child(props, "cols");
        int count = Math.max(1, number(attr(cols, "num"), 1));
        float gap = Math.max(0, pt(attr(cols, "space"), 36));
        List<Column> sizes = List.of();
        if (List.of("0", "false", "off").contains(attr(cols, "equalWidth"))) {
            var parts = children(cols).stream().filter(e -> "col".equals(e.getLocalName())).toList();
            if (!parts.isEmpty()) {
                count = Math.min(parts.size(), Math.max(1, number(attr(cols, "num"), parts.size())));
                var custom = new ArrayList<Column>();
                float x = 0, gaps = 0;
                for (int i = 0; i < count; i++) {
                    var part = parts.get(i);
                    float w = pt(attr(part, "w"), 0);
                    float space = i + 1 < count ? Math.max(0, pt(attr(part, "space"), 0)) : 0;
                    custom.add(new Column(x, w));
                    x += w + space;
                    gaps += space;
                }
                gap = count == 1 ? 0 : gaps / (count - 1);
                if (custom.stream().allMatch(c -> c.width() > 0)) sizes = List.copyOf(custom);
                else file.warn("分栏缺少有效栏宽，已按平均栏宽排版");
            }
        }
        boolean separator = List.of("1", "true", "on").contains(attr(cols, "sep"));
        var columns = new Columns(count, gap, separator, balance, sizes);
        if (columns.width(paper) <= 0) throw new IOException("分栏间距超过页面正文宽度");
        return columns;
    }

    private static ParagraphStyle emptyLine(float before, float after, float line, String rule) {
        return new ParagraphStyle("left", RunAlignment.BASELINE, false, before, after, after, 0, 0, 0, false, line, rule, 0,
                false, false, false, false, false, CellFill.NONE, List.of(), 36, 0, false, false,
                Punctuation.DEFAULT, false, false, "", null, null, ParagraphBorders.NONE, false, null);
    }

    private static Paragraph blank(ParagraphStyle style, TextStyle base) {
        return new Paragraph(style, base, new Marker("", base, false, "", "left"), List.of());
    }

    private Paragraph implicitMargin(String name, TextStyle base) {
        var context = styles.marginStyle(name, new Numbering(numbering, styles));
        return context == null ? blank(emptyLine(0, 0, 1, "auto"), base)
                : blank(context.style(), context.base());
    }

    // §17.2.1 定义背景本身。Word 为纯色背景补齐首节缺失的页眉和页脚，只在页眉末尾追加默认段落。
    // 这些空段保留各自的样式，边框合并、绘制与占高沿用普通段落规则。
    // 只改该节的引用，后续继承的页眉随之保留，重新引用同一部件则按其原始高度布局。
    private void backgroundMargins(Map<String, List<Block>> headers, Map<String, List<Block>> footers, boolean titlePage) {
        var body = styles.paragraph(null, new Numbering(numbering, styles), Styles.Grid.NONE, Styles.CellStyle.NONE);
        var normal = blank(body.style(), body.base());
        var header = implicitMargin("header", body.base());
        var footer = implicitMargin("footer", body.base());
        for (String type : List.of("default", "first", "even")) {
            if (type.equals("even") && !evenOdd || type.equals("first") && !titlePage) continue;
            var content = new ArrayList<>(headers.getOrDefault(type, List.of(header)));
            content.add(normal);
            headers.put(type, List.copyOf(content));
            footers.putIfAbsent(type, List.of(footer));
        }
    }

    private Section section(Element props, Paper paper, Columns columns, List<Block> blocks, Map<String, List<Block>> headers,
                            Map<String, List<Block>> footers, float previousAfter, boolean firstSection,
                            Section.EndMark endMark, Paragraph endHeading, List<Bookmark> endBookmarks,
                            boolean verticalBody) throws IOException {
        for (var ref : children(props)) {
            String key = ref.getLocalName();
            if (!key.equals("headerReference") && !key.equals("footerReference")) continue;
            boolean header = key.equals("headerReference");
            String path = file.related(main, rel(ref, "id"), header ? "header" : "footer");
            if (path == null) {
                file.warn("找不到页眉或页脚关系");
                continue;
            }
            if (!margins.containsKey(path)) {
                var part = new Part(path);
                part.drawings.paper = paper;
                part.margin = true;
                var blocksInMargin = part.read(story(path));
                // 页眉页脚最后的隐藏空标记没有下一段可合并，也不另占一行。保留文字、书签和绘图。
                if (!blocksInMargin.isEmpty() && Lists.last(blocksInMargin) instanceof Paragraph last
                        && last.inlines().isEmpty() && last.hiddenEndMark()) {
                    Lists.removeLast(blocksInMargin);
                }
                margins.put(path, blocksInMargin);
            }
            (header ? headers : footers).put(or(attr(ref, "type"), "default"), margins.get(path));
        }
        if (firstSection && solidBackground) backgroundMargins(headers, footers, on(child(props, "titlePg")));
        var pageNumber = child(props, "pgNumType");
        String start = val(child(props, "type"));
        int firstNumber = number(attr(pageNumber, "start"), -1);
        // 对页文档重新起算页码时，新节的物理页应和标注页码同奇偶。
        // 显式奇偶分节优先，冲突的起始页码顺延至下一个相同奇偶的数字。
        if (firstNumber >= 0) {
            String parity = firstNumber % 2 == 0 ? "evenPage" : "oddPage";
            if (facingPages && (start.isEmpty() || start.equals("nextPage"))) start = parity;
            if (start.equals("oddPage") || start.equals("evenPage")) {
                if (!start.equals(parity)) firstNumber++;
                if (!facingPages) start = "nextPage";
            }
        }
        int level = number(attr(pageNumber, "chapStyle"), 0);
        var chapter = level < 1 || level > 9 ? null : new Chapter(level, switch (attr(pageNumber, "chapSep")) {
            case "colon" -> ":";
            case "period" -> ".";
            case "emDash" -> "—";
            case "enDash" -> "–";
            default -> "-";
        });
        return new Section(paper, List.copyOf(blocks), Map.copyOf(headers), Map.copyOf(footers),
                on(child(props, "titlePg")), evenOdd, facingPages, start,
                firstNumber, or(attr(pageNumber, "fmt"), "decimal"), chapter,
                val(child(props, "vAlign")), styles.legacyLayout(), suppressBeforeAfterBreak, columns, previousAfter,
                styles.pageBorders(child(props, "pgBorders")), endMark, endHeading, endBookmarks, verticalBody,
                endnotes.finishSection(props));
    }

    private static boolean emptySectionMark(Element paragraph) {
        if (directProperty(paragraph, "sectPr") == null) return false;
        // 空 run、范围边界没有可见内容。域和显式换行仍走正常解析。
        for (var node : content(paragraph)) {
            if ("pPr".equals(node.getLocalName()) || "commentRangeStart".equals(node.getLocalName())
                    || "commentRangeEnd".equals(node.getLocalName()) || "bookmarkStart".equals(node.getLocalName())
                    || "bookmarkEnd".equals(node.getLocalName())) continue;
            if (!"r".equals(node.getLocalName())) return false;
            for (var item : content(node)) {
                if ("t".equals(item.getLocalName()) && item.getTextContent().isEmpty()) continue;
                if (!"rPr".equals(item.getLocalName()) && !"commentReference".equals(item.getLocalName())) return false;
            }
        }
        return true;
    }

    // 删除段落标记会把仍可见的文字并到下一段。先在内存中的部件上合并，再读分节、样式和编号，
    // 使相邻段落判断、段内域和跨越原段尾的书签都能沿用正常解析路径。
    private static List<Element> blockContent(Element parent) {
        var blocks = content(parent);
        for (int i = 0; i < blocks.size(); i++) {
            var node = blocks.get(i);
            if ("br".equals(node.getLocalName()) && (W.equals(node.getNamespaceURI()) || STRICT_W.equals(node.getNamespaceURI()))) {
                i = recoverBreak(blocks, i);
            }
        }
        int out = 0;
        for (int i = 0; i < blocks.size(); i++) {
            int end = i;
            while (removedMark(blocks.get(end)) || continuedInstruction(blocks, end)) {
                int next = end + 1;
                while (next < blocks.size() && rangeMark(blocks.get(next))) next++;
                if (next == blocks.size() || !"p".equals(blocks.get(next).getLocalName())) break;
                end = next;
            }
            var target = blocks.get(end);
            if (end > i) {
                var first = firstContent(target);
                for (; i < end; i++) {
                    var source = blocks.get(i);
                    if (rangeMark(source)) {
                        target.insertBefore(source, first);
                    } else {
                        for (var run : children(source)) {
                            if (!"pPr".equals(run.getLocalName())) target.insertBefore(run, first);
                        }
                        source.getParentNode().removeChild(source);
                    }
                }
            }
            if (out > 0 && "p".equals(target.getLocalName())) {
                boundaryBookmarks(blocks.get(out - 1), target);
            }
            blocks.set(out++, target);
        }
        var normalized = blocks.subList(0, out);
        tocBookmarks(normalized);
        return normalized;
    }

    // Word 的目录书签可能从标题前几个空段开始。只有范围确实包住紧随的标题文字时才移到该段。
    private static void tocBookmarks(List<Element> blocks) {
        var pending = new LinkedHashMap<String, Element>();
        for (var p : blocks) {
            if (!"p".equals(p.getLocalName())) {
                pending.clear();
                continue;
            }
            if (pending.isEmpty() && child(p, "bookmarkStart") == null) continue;
            var first = firstContent(p);
            boolean text = false;
            boolean empty = directProperty(p, "sectPr") == null && directProperty(p, "numPr") == null;
            for (var e : children(p)) {
                switch (e.getLocalName()) {
                    case "pPr", "proofErr" -> { }
                    case "bookmarkStart" -> {
                        String id = attr(e, "id");
                        if (empty && !id.isEmpty() && attr(e, "name").startsWith("_Toc")) pending.put(id, e);
                    }
                    case "bookmarkEnd" -> {
                        var start = pending.remove(attr(e, "id"));
                        if (text && start != null && start.getParentNode() != p) p.insertBefore(start, first);
                    }
                    case "r" -> {
                        empty = false;
                        for (var item : children(e)) {
                            switch (item.getLocalName()) {
                                case "rPr", "lastRenderedPageBreak" -> { }
                                case "t" -> text |= !wordText(item).isBlank();
                                default -> pending.clear();
                            }
                        }
                    }
                    default -> {
                        empty = false;
                        pending.clear();
                    }
                }
            }
            if (!empty) pending.clear();
        }
    }

    // 有些标题书签从上一段的分页或分节标记开始。目录与 PAGEREF 指向书签内的首行正文。
    // 分页符后的书签不能单占一行。其前可以有正文，其后即使只有一个空格也必须保留该行。
    private static void boundaryBookmarks(Element previous, Element next) {
        if (!"p".equals(previous.getLocalName()) || child(previous, "bookmarkStart") == null) return;
        boolean boundary = directProperty(previous, "sectPr") != null;
        boolean empty = true;
        int afterBreak = -1;
        var marks = new ArrayList<Element>();
        var closed = new HashSet<String>();
        for (var node : content(previous)) {
            switch (node.getLocalName()) {
                case "pPr", "proofErr", "commentRangeStart", "commentRangeEnd" -> { }
                case "bookmarkEnd" -> {
                    closed.add(attr(node, "id"));
                    marks.add(node);
                }
                case "bookmarkStart" -> marks.add(node);
                case "r" -> {
                    for (var item : content(node)) {
                        switch (item.getLocalName()) {
                            case "rPr", "lastRenderedPageBreak", "commentReference" -> { }
                            case "br" -> {
                                boundary = "page".equals(attr(item, "type"));
                                if (boundary) afterBreak = marks.size();
                                else empty = false;
                            }
                            default -> { boundary = false; empty = false; }
                        }
                    }
                }
                default -> { boundary = false; empty = false; }
            }
        }
        if (!boundary) return;
        var ends = new HashSet<String>();
        for (var node : content(next)) {
            if ("bookmarkEnd".equals(node.getLocalName())) ends.add(attr(node, "id"));
        }
        var first = firstContent(next);
        var moved = new HashSet<String>();
        for (int i = 0; i < marks.size(); i++) {
            var mark = marks.get(i);
            String id = attr(mark, "id");
            if (id.isEmpty()) continue;
            if ("bookmarkStart".equals(mark.getLocalName())) {
                if (afterBreak >= 0 && i >= afterBreak || empty && !closed.contains(id) && ends.contains(id)) {
                    moved.add(id);
                }
            }
            // 分页后就地闭合的空书签两端一起移，不能移动分页前已开始的正文范围。
            if (moved.contains(id)) next.insertBefore(mark, first);
        }
    }

    // 部分生成器把 br 直接放在 body 或 tc 下。换行延续上段，换页和换栏从下段开始。
    // 用原节点保留 type、clear，后续仍走段内换行和正常分页逻辑。
    private static int recoverBreak(List<Element> blocks, int i) {
        var br = blocks.get(i);
        String type = attr(br, "type");
        if (!type.equals("page") && !type.equals("column") && i > 0 && "p".equals(blocks.get(i - 1).getLocalName())) {
            blocks.get(i - 1).appendChild(br);
            return i;
        }
        int next = i + 1;
        while (next < blocks.size() && "br".equals(blocks.get(next).getLocalName())) next++;
        if (next < blocks.size() && "p".equals(blocks.get(next).getLocalName())) {
            var p = blocks.get(next);
            var first = firstContent(p);
            for (; i < next; i++) p.insertBefore(blocks.get(i), first);
        }
        return next - 1;
    }

    // 分隔符之前的域代码可以跨段，不能因遇到段落标记就额外排一行。
    // 只在两侧紧邻 instrText 并且左段有未闭合的域时连接，保留缓存结果内部的分段。
    private static boolean continuedInstruction(List<Element> blocks, int index) {
        if (index + 1 >= blocks.size()) return false;
        var p = blocks.get(index);
        var next = blocks.get(index + 1);
        if (!"p".equals(p.getLocalName()) || !"p".equals(next.getLocalName())
                || child(child(next, "r"), "instrText") == null || directProperty(p, "sectPr") != null) return false;
        boolean open = false, instruction = false;
        for (var run : children(p)) {
            if (rangeMark(run)) continue;
            if (!"r".equals(run.getLocalName())) {
                open = false;
                continue;
            }
            for (var item : children(run)) {
                if ("rPr".equals(item.getLocalName())) continue;
                instruction = "instrText".equals(item.getLocalName());
                if (!instruction) open = "fldChar".equals(item.getLocalName()) && "begin".equals(attr(item, "fldCharType"));
            }
        }
        if (!open || !instruction) return false;
        // 没有分隔符或结束标记时不合并，避免把下段正文当成域代码吞掉（§17.16.18）。
        boolean continued = false;
        for (var run : children(next)) {
            if ("pPr".equals(run.getLocalName()) || rangeMark(run)) continue;
            if (!"r".equals(run.getLocalName())) return false;
            for (var item : children(run)) {
                switch (item.getLocalName()) {
                    case "rPr" -> {}
                    case "instrText" -> continued = true;
                    case "fldChar" -> {
                        String type = attr(item, "fldCharType");
                        return continued && ("separate".equals(type) || "end".equals(type));
                    }
                    default -> { return false; }
                }
            }
        }
        return false;
    }

    private static boolean removedMark(Element block) {
        if (!"p".equals(block.getLocalName())) return false;
        var mark = directProperty(block, "rPr");
        return child(mark, "del") != null || child(mark, "moveFrom") != null;
    }

    private static boolean rangeMark(Element block) {
        return switch (block.getLocalName()) {
            case "bookmarkStart", "bookmarkEnd", "commentRangeStart", "commentRangeEnd", "proofErr",
                    "moveFromRangeStart", "moveFromRangeEnd", "moveToRangeStart", "moveToRangeEnd" -> true;
            default -> false;
        };
    }

    public static Text symbol(Element e, TextStyle style, String link, WordPackage file) {
        // MS-DOCX 2.7.1.1。扩展元素及其属性使用独立命名空间，支持补充平面字符。
        boolean wide = "symEx".equals(e.getLocalName());
        String ns = e.getNamespaceURI();
        if (wide ? !W16SE.equals(ns) : !W.equals(ns) && !STRICT_W.equals(ns)) return null;
        try {
            String value = wide ? e.getAttributeNS(W16SE, "char") : attr(e, "char");
            int c = Integer.parseInt(value, 16);
            if (!Character.isValidCodePoint(c) || Character.getType(c) == Character.SURROGATE
                    || !wide && !Character.isBmpCodePoint(c)) throw new NumberFormatException();
            String family = wide ? e.getAttributeNS(W16SE, "font") : attr(e, "font");
            String mapped = SymbolCodes.symbol(family, c);
            if (mapped.isEmpty()) file.warn("未映射专用符号字体");
            else return new Text(mapped, family.isBlank() ? style : style.withFont(family), link);
        } catch (NumberFormatException ex) {
            file.warn("无效的符号编码");
        }
        return null;
    }

    // 展开块级包装后，段落的实际容器仍是正文、单元格或文本框。保持原 DOM 供控件和域读取。
    private static Element wrappingBlock(Element item) {
        if (!(item.getParentNode() instanceof Element parent)) return null;
        return switch (parent.getLocalName()) {
            case "sdtContent", "Choice", "Fallback" -> parent.getParentNode() instanceof Element outer ? outer : null;
            case "ins", "moveTo", "smartTag", "customXml" -> parent;
            default -> null;
        };
    }

    public static Element blockParent(Element item) {
        for (var wrapper = wrappingBlock(item); wrapper != null; wrapper = wrappingBlock(item)) item = wrapper;
        return item.getParentNode() instanceof Element parent ? parent : null;
    }

    // 只在块边界跨越外层包装。遇到相邻包装时沿用正文的可见性选择，不扫描整篇或进入表格。
    public static Element neighbor(Element item, boolean before) {
        for (var node = item; node != null; node = wrappingBlock(node)) {
            var found = visibleBlock(before ? node.getPreviousSibling() : node.getNextSibling(), before);
            if (found != null) return found;
        }
        return null;
    }

    public static Element edgeBlock(Element parent, boolean last) {
        return parent == null ? null : visibleBlock(last ? parent.getLastChild() : parent.getFirstChild(), last);
    }

    private static Element visibleBlock(Node start, boolean backwards) {
        for (var p = start; p != null; p = backwards ? p.getPreviousSibling() : p.getNextSibling()) {
            if (!(p instanceof Element e)) continue;
            if (blockNode(e)) return e;
            if (rangeMark(e) || e.getLocalName().endsWith("Pr") || "tblGrid".equals(e.getLocalName())) continue;
            var visible = content((Element) e.getParentNode(), List.of(e), ContentView.BLOCK);
            for (var part : backwards ? Lists.reversed(visible) : visible) if (blockNode(part)) return part;
        }
        return null;
    }

    private static boolean blockNode(Element item) {
        return switch (item.getLocalName()) {
            case "p", "tbl", "tc", "tr", "altChunk", "oMathPara", "oMath" -> true;
            default -> false;
        };
    }

    private enum ContentView { BLOCK, INLINE, PREVIEW }

    // 取修订后的可见内容。AlternateContent 只取一个分支，避免重复输出图片和文本。
    public static List<Element> content(Element parent) {
        return content(parent, ContentView.BLOCK);
    }

    // 保持控件边界和原始 DOM 身份，交由行内解析器读取锁定属性和交互内容。
    public static List<Element> inlineContent(Element parent) {
        return content(parent, ContentView.INLINE);
    }

    // 备用图配对先保留原有槽位。隐藏图元不读取媒体，也不能供其他位置补图。
    static List<Element> previewContent(Element parent) {
        return content(parent, ContentView.PREVIEW);
    }

    private static List<Element> content(Element parent, ContentView view) {
        return content(parent, children(parent), view);
    }

    private static List<Element> content(Element parent, List<Element> parts, ContentView mode) {
        List<Element> result = new ArrayList<>();
        for (var e : parts) {
            switch (e.getLocalName()) {
                case "del", "moveFrom" -> { }
                // 隐藏是已读懂的内容选择，在媒体读取、备用图和替代文字之前完成。
                case "drawing" -> {
                    if (mode == ContentView.PREVIEW || !DrawingProperties.hidden(e)) result.add(e);
                }
                case "oMath", "oMathPara" -> {
                    // 仅行内入口把数学 run 中的换行还原为正文断点。兄弟控件保留原锁定祖先。
                    var view = mode == ContentView.INLINE ? EquationReader.withBreaks(e) : e;
                    if (view == e) result.add(e);
                    else result.addAll(children(view));
                }
                case "sdt" -> {
                    if (mode == ContentView.INLINE) result.add(e);
                    else result.addAll(content(child(e, "sdtContent"), mode));
                }
                case "ins", "moveTo", "smartTag", "customXml" -> result.addAll(content(e, mode));
                case "AlternateContent" -> result.addAll(content(AlternateContent.select(parent, e), mode));
                default -> result.add(e);
            }
        }
        return result;
    }

    @FunctionalInterface
    interface ReadBlocks {
        List<Block> read(Element parent, Styles.CellStyle cell) throws IOException;

        default List<Block> read(Element parent) throws IOException {
            return read(parent, Styles.CellStyle.NONE);
        }
    }

    @FunctionalInterface
    interface ReadNote {
        Note read(Element reference) throws IOException;
    }

    private final class NoteStory {
        private final String kind;
        private final String path;
        private final boolean end;
        private final Map<String, Element> entries = new HashMap<>();
        private final List<Note> pendingEnds = new ArrayList<>();
        private String format;
        private int next;
        private final Element options;
        private NoteDividers dividers;
        private boolean beneathText;
        private int columns;

        NoteStory(boolean end, Element settings) throws IOException {
            this.end = end;
            kind = end ? "endnote" : "footnote";
            path = file.related(main, kind + "s");
            options = child(settings, kind + "Pr");
            format = or(val(child(options, "numFmt")), end ? "lowerRoman" : "decimal");
            next = number(val(child(options, "numStart")), 1);
        }

        void section(Element section) {
            var sectionOptions = child(section, kind + "Pr");
            // Word 的脚注落点取引用所在节。单独写在 settings 中的 pos 不会改变页底定位。
            beneathText = !end && "beneathText".equals(val(child(sectionOptions, "pos")));
            columns = end ? 0 : number(val(child(section, "footnoteColumns")), 0);
            format = or(val(child(sectionOptions, "numFmt")), format);
            if ("eachSect".equals(val(child(sectionOptions, "numRestart")))) {
                next = number(val(child(sectionOptions, "numStart")), 1);
            } else if (child(sectionOptions, "numStart") != null) {
                next = number(val(child(sectionOptions, "numStart")), next);
            }
        }

        // 尾注按文档设置选择输出位置。延后时保留原引用的编号和格式，末节总要接收剩余尾注。
        private List<Note> finishSection(Element section) {
            if (pendingEnds.isEmpty() || section != lastSection
                    && (!"sectEnd".equals(val(child(options, "pos"))) || on(child(section, "noEndnote"))))
                return List.of();
            var result = List.copyOf(pendingEnds);
            pendingEnds.clear();
            return result;
        }

        private List<Block> divider(Element entry, boolean continued) throws IOException {
            if (entry != null) return List.copyOf(new Part(path).read(entry));
            // 未指定分隔段落时使用正文默认字体的单倍行高，不继承正文的固定行距、缩进和段距。
            var style = emptyLine(0, 0, 1, "auto");
            var base = styles.paragraph(null, new Numbering(numbering, styles), Styles.Grid.NONE, Styles.CellStyle.NONE).base();
            var marker = new Marker("", base, false, "", "left");
            return List.of(new Paragraph(style, base, marker, List.of(new NoteRule(continued, base))));
        }

        private void load() throws IOException {
            Element normal = null, continued = null, notice = null;
            for (var node : children(story(path))) {
                if (!kind.equals(node.getLocalName())) continue;
                String id = attr(node, "id");
                String type = or(attr(node, "type"), "normal");
                if (type.equals("normal")) {
                    entries.put(id, node);
                } else if (children(options).stream().anyMatch(e -> kind.equals(e.getLocalName())
                        && id.equals(attr(e, "id")))) {
                    if (type.equals("separator")) normal = node;
                    if (type.equals("continuationSeparator")) continued = node;
                    if (type.equals("continuationNotice")) notice = node;
                }
            }
            dividers = new NoteDividers(divider(normal, false), divider(continued, true),
                    notice == null ? List.of() : List.copyOf(new Part(path).read(notice)));
        }

        Note read(Element reference, Styles.Grid grid) throws IOException {
            if (dividers == null && path != null) load();
            String id = attr(reference, "id");
            String key = kind + "-" + id;
            if (notes.containsKey(key)) return notes.get(key);
            var entry = entries.get(id);
            if (entry == null) {
                file.warn(end ? "找不到尾注正文" : "找不到脚注正文");
                return null;
            }
            String custom = attr(reference, "customMarkFollows");
            String mark = "1".equals(custom) || "true".equals(custom) ? "" : NumberText.format(next++, format);
            var part = new Part(path, mark);
            // 注文沿用引用所在节的网格，段落仍可用 snapToGrid 关闭。分隔线是独立的注释分隔段。
            part.grid = grid;
            var note = new Note(key, mark, end, List.copyOf(part.read(entry)), dividers, beneathText, columns);
            notes.put(key, note);
            if (end) pendingEnds.add(note);
            return note;
        }
    }

    private final class Part implements ReadBlocks {
        private final String path;
        private Styles.Grid grid = Styles.Grid.NONE;
        private LineNumbers lineNumbers;
        private String pageFormat = "";
        private final Numbering lists;
        private Numbering boxLists;
        private final Drawings drawings;

        private final String noteMark;
        private boolean margin;
        private boolean bidiSection;
        private boolean verticalSection;
        private final List<Bookmark> pendingBookmarks = new ArrayList<>();

        Part(String path) { this(path, null); }

        Part(String path, String noteMark) {
            this(path, noteMark, new Numbering(numbering, styles));
        }

        private Part(String path, String noteMark, Numbering lists) {
            this.path = path;
            this.lists = lists;
            this.noteMark = noteMark;
            drawings = new Drawings(file, styles, path, this::textBox);
        }

        private List<Block> textBox(Element box, Styles.CellStyle cell) throws IOException {
            // 同一部件的文本框按文档顺序延续自己的列表，和正文分开。
            boxLists = boxLists == null ? new Numbering(numbering, styles) : boxLists.continueParagraphs();
            var nested = new Part(path, null, boxLists);
            nested.margin = margin;
            nested.grid = grid.inTextBox();
            nested.drawings.paper = drawings.paper;
            return nested.read(box, cell);
        }

        private Note resolveNote(Element ref) throws IOException {
            if (!path.equals(main)) return null;
            return ("endnoteReference".equals(ref.getLocalName()) ? endnotes : footnotes).read(ref, grid);
        }

        @Override public List<Block> read(Element parent, Styles.CellStyle cell) throws IOException {
            return blocks(blockContent(parent), cell);
        }

        private List<Block> blocks(List<Element> items, Styles.CellStyle cell) throws IOException {
            List<Block> blocks = new ArrayList<>();
            DropCap pending = null;
            for (int i = 0; i < items.size();) {
                var e = items.get(i++);
                if ("tbl".equals(e.getLocalName())) {
                    pending = null;
                    int start = i - 1;
                    while (i < items.size() && Tables.adjacent(e, items.get(i))) i++;
                    Tables.read(items.subList(start, i), styles, this, cell != Styles.CellStyle.NONE, bidiSection, blocks);
                } else {
                    int start = blocks.size();
                    var initial = block(e, blocks, cell);
                    // 段间书签等标记已经登记，但不隔断首字与正文。
                    if (rangeMark(e)) continue;
                    int joinEnd = start;
                    while (i < items.size() && hiddenMark(e, blocks, start)) {
                        // 段间书签照常登记，不能让它把已隐藏的段落标记变回可见换段。
                        while (i < items.size() && rangeMark(items.get(i))) block(items.get(i++), blocks, cell);
                        if (i == items.size() || !"p".equals(items.get(i).getLocalName())) break;
                        e = items.get(i++);
                        int next = blocks.size();
                        block(e, blocks, cell);
                        // 空分节段落不产生正文块。REF 可能展开成多段，只合并实际产生的首块。
                        if (blocks.size() == next) break;
                        joinEnd = next + 1;
                    }
                    if (joinEnd > start) {
                        joinParagraphs(blocks.subList(start, joinEnd));
                        initial = null;
                    }
                    // 表格前全隐藏的段落仍参与编号计数，但不单独绘号或占行。书签随下一段输出。
                    if (i < items.size() && "tbl".equals(items.get(i).getLocalName()) && hiddenMark(e, blocks, start)
                            && blocks.size() == start + 1 && Lists.last(blocks) instanceof Paragraph p && bookmarksOnly(p)) {
                        for (var item : p.inlines()) pendingBookmarks.add((Bookmark) item);
                        Lists.removeLast(blocks);
                    }
                    // 找不到可承接的正文时原段照常输出，避免遗漏末尾或表格前的文字。
                    if (pending != null && initial == null && blocks.size() == start + 1
                            && Lists.last(blocks) instanceof Paragraph body && !body.style().floatingFrame()
                            && body.leadingPages() == 0 && !bookmarksOnly(body) && body.marker().isEmpty()) {
                        Lists.removeLast(blocks);
                        blocks.set(start - 1, new Paragraph(body.style(), body.base(), body.marker(), body.inlines(),
                                body.lastLine(), body.formInlines(), pending));
                    }
                    pending = initial;
                }
            }
            return blocks;
        }

        // 隐藏段落标记是样式分隔符，两个段落仍分别解析文字样式、域和书签。
        // 本机 Word 的兼容模式 14 和 15 都会显示只有 specVanish 而没有 vanish 的段落标记。
        private static boolean hiddenMark(Element paragraph, List<Block> blocks, int start) {
            // 基准文字样式已合并文档、表、段落、标记字符样式及直接属性。段内文字可独立显隐。
            return blocks.size() > start && Lists.last(blocks) instanceof Paragraph p && p.base().hidden()
                    && "p".equals(paragraph.getLocalName()) && directProperty(paragraph, "sectPr") == null;
        }

        private static boolean bookmarksOnly(Paragraph p) {
            return p.inlines().stream().allMatch(Bookmark.class::isInstance)
                    && (p.formInlines() == null || p.formInlines().stream().allMatch(Bookmark.class::isInstance));
        }

        private static void joinParagraphs(List<Block> blocks) {
            var end = (Paragraph) Lists.last(blocks);
            Paragraph first = null;
            var plain = new ArrayList<Inline>();
            var forms = new ArrayList<Inline>();
            boolean interactive = false;
            for (var block : blocks) {
                var p = (Paragraph) block;
                // 隐藏的空标记参与计数。显示首个可见段落的编号，没有可见内容则沿用末段。
                if (first == null && !bookmarksOnly(p)) first = p;
                plain.addAll(p.inlines());
                forms.addAll(p.forForms(true).inlines());
                interactive |= p.formInlines() != null;
            }
            blocks.clear();
            if (first == null) first = end;
            var style = first.style().joined(end.style());
            blocks.add(new Paragraph(style, end.base(), first.marker(), List.copyOf(plain), style,
                    interactive ? List.copyOf(forms) : null));
        }

        private DropCap block(Element e, List<Block> blocks, Styles.CellStyle cell) throws IOException {
            // 正文以外的故事各有自己的 Part，表格内的段落不参加正文计行。
            var numbers = cell == Styles.CellStyle.NONE ? lineNumbers : null;
            switch (e.getLocalName()) {
                // 包围整个段落或表格的书签位于块之间，落在下一段的首行，不产生额外空段。
                case "bookmarkStart" -> Inlines.addBookmark(e, pageFormat, pendingBookmarks);
                case "p" -> {
                    boolean sectionEnd = directProperty(e, "sectPr") != null;
                    var p = styles.paragraph(e, lists, grid, cell, numbers);
                    drawings.verticalBody = verticalSection && cell == Styles.CellStyle.NONE;
                    var reader = new Inlines(file, styles, path, p, drawings, this::resolveNote, noteMark, pageFormat, lists, references);
                    var inlines = reader.read(e, pendingBookmarks);
                    var formInlines = reader.formInlines();
                    pendingBookmarks.clear();
                    var marker = p.marker();
                    // 单独承载分页符的段落保留它的行高和分页，不在上一页留下一个孤立的项目符号。
                    if (marker.bullet() && !p.style().splitPageMark() && inlines.size() == 1
                            && Lists.first(inlines).advance() == Break.PAGE) {
                        marker = new Marker("", marker.style(), false, "", "left");
                    } else if (!p.pictureBullet().isEmpty()) {
                        if (pictureBullets == null) {
                            numberingPart = file.related(main, "numbering");
                            pictureBullets = Drawings.bulletImages(file, numberingPart, numbering);
                        }
                        var picture = drawings.bullet(numberingPart, pictureBullets.get(p.pictureBullet()), marker.style().size());
                        if (picture != null) {
                            marker = new Marker(marker.text(), marker.style(), true, marker.suffix(), marker.align(),
                                    "", "", picture, marker.legacy(), false);
                        }
                    }
                    for (var item : inlines) {
                        if (item instanceof Bookmark b) bookmarks.add(b.name());
                        if (item instanceof Field f) {
                            if (f.heading() != null) (margin ? marginHeadings : bodyHeadings).add(f.heading().styleId());
                            if (f.kind() == FieldKind.PAGEREF) pageRefs.add(f);
                        }
                    }
                    var mark = p.base();
                    // 书签、普通空格和软换行不提供正文行高。编号、图形、表单和硬分页保留自身度量。
                    if (p.style().rtl() && formInlines == null && marker.isEmpty() && inlines.stream().allMatch(item ->
                            item instanceof Bookmark || item.advance() == Break.LINE
                                    || item instanceof Text t && t.value().chars().allMatch(c -> c == ' '))) {
                        mark = styles.lineMark(p, directProperty(e, "rPr"), mark);
                    }
                    var paragraph = new Paragraph(p.style(), mark, marker, inlines, p.style(), formInlines);
                    // 旧版分节符可与最后一次手动换行或分页符共用行框，分页符受 splitPgBreakAndParaMark 控制。
                    if (styles.legacyLayout() && sectionEnd) {
                        paragraph = paragraph.endAtSectionBreak();
                    }
                    var ends = reader.paragraphEnds(inlines);
                    if (!ends.isEmpty() && e.getParentNode() instanceof Element story
                            && ("body".equals(story.getLocalName()) || "ftr".equals(story.getLocalName()))
                            && marker.isEmpty() && formInlines == null && !p.base().hidden() && !p.style().pageBefore()
                            && p.frame() == null && !sectionEnd
                            && inlines.stream().allMatch(item -> item instanceof Text || item instanceof Field)) {
                        int start = 0;
                        for (int end : ends) {
                            blocks.add(paragraph.withInlines(inlines.subList(start, end)));
                            start = end;
                        }
                        // REF 位于段尾时，原段落标记仍占一行。
                        blocks.add(paragraph.withInlines(inlines.subList(start, inlines.size())));
                        return null;
                    }
                    blocks.add(paragraph);
                    var frame = p.frame();
                    String kind = attr(frame, "dropCap");
                    if ((kind.equals("drop") || kind.equals("margin")) && marker.isEmpty() && formInlines == null
                            && !p.style().pageBefore() && !bookmarksOnly(paragraph)
                            && inlines.stream().allMatch(item -> item instanceof Bookmark || item instanceof Text t
                                    && t.value().indexOf('\t') < 0)) {
                        return new DropCap(paragraph, kind.equals("margin"), Math.max(0, pt(attr(frame, "hSpace"), 0)),
                                Math.max(0, number(attr(frame, "lines"), 0)));
                    }
                }
                case "altChunk" -> file.warn("未展开 altChunk 嵌入内容");
                case "oMathPara", "oMath" -> {
                    var view = EquationReader.withBreaks(e);
                    var p = styles.paragraph(view, lists, grid, cell, numbers);
                    List<Inline> math = view == e
                            ? List.of(EquationReader.read(e, styles, p, file, "", p.content().lines().getOrDefault(e, "")))
                            : new Inlines(file, styles, path, p, drawings, this::resolveNote, noteMark, pageFormat, lists, references)
                            .read(view, List.of());
                    blocks.add(new Paragraph(p.style(), p.base(), p.marker(), math));
                }
                default -> { }
            }
            return null;
        }
    }
}

package org.docplum.docx.internal.model;

import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.LineBreak;
import org.docplum.docx.internal.model.Model.Marker;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.TextStyle;

import java.util.ArrayList;
import java.util.List;

/** 正文段落和逐段解析的行内内容。 */
public record Paragraph(ParagraphStyle style, TextStyle base, Marker marker, List<Inline> inlines,
                        ParagraphStyle lastLine, List<Inline> formInlines, DropCap initial) implements Block {
    public Paragraph(ParagraphStyle style, TextStyle base, Marker marker, List<Inline> inlines,
                     ParagraphStyle lastLine, List<Inline> formInlines) {
        this(style, base, marker, inlines, lastLine, formInlines, null);
    }

    Paragraph(ParagraphStyle style, TextStyle base, Marker marker, List<Inline> inlines, ParagraphStyle lastLine) {
        this(style, base, marker, inlines, lastLine, null);
    }

    public Paragraph forForms(boolean interactive) {
        return interactive && formInlines != null ? withInlines(formInlines) : this;
    }

    public Paragraph(ParagraphStyle style, TextStyle base, Marker marker, List<Inline> inlines) {
        this(style, base, marker, inlines, style);
    }

    // 除行内内容外，段落本身是否还要绘制编号、首字或装饰。
    private boolean plainMark() {
        return marker.isEmpty() && initial == null && style.shading().isEmpty()
                && style.borders().equals(ParagraphStyle.ParagraphBorders.NONE);
    }

    // 纯段落标记可带书签。空格、图锚、编号和段落装饰仍有独立位置。
    public boolean emptyMark() {
        return plainMark() && inlines.stream().allMatch(Bookmark.class::isInstance);
    }

    // 末尾没有可拼接的后段。只有书签的隐藏段落标记可以保留目标而不产生空行。
    public boolean hiddenEndMark() {
        return base.hidden() && formInlines == null && emptyMark();
    }

    // 没有独立正文的锚点段。纯空段也满足，真实空格、列表编号和段落装饰均不满足。
    public boolean anchorsOnly() {
        return plainMark() && inlines.stream().allMatch(Paragraph::isAnchor);
    }

    // 锚点行与浮图共用高度时只看可见内容。书签仍要保留在原行，不参与仅含图形的块级合并。
    public boolean anchorMark() {
        return plainMark() && inlines.stream().allMatch(item -> item instanceof Bookmark || isAnchor(item));
    }

    private static boolean isAnchor(Inline item) {
        return item instanceof DrawingRun run && run.drawing().anchor() != null;
    }

    public record PageStart(int leading, boolean sharedMark) {
        static final PageStart NONE = new PageStart(0, false);
    }

    public int leadingPages() { return pageStart().leading(); }

    // 段首的手动分页不占用编号和首行缩进。书签随首行走，一个真实空格就足以结束段首。
    // 默认最后一个分页符与段落标记共用行框。分排时行框属于下一页，分页符只产生换页。
    // 编号或末尾浮图仍有自己的锚点，不能把它们当作纯分页段。
    public PageStart pageStart() {
        int pages = 0;
        for (var item : inlines) {
            if (item instanceof Bookmark) continue;
            if (item.advance() == Break.PAGE) pages++;
            else if (pages == 0) return PageStart.NONE;
            else if (item instanceof DrawingRun run && run.drawing().anchor() != null) return new PageStart(pages - 1, false);
            else return new PageStart(pages, false);
        }
        if (pages == 0) return PageStart.NONE;
        if (style.splitPageMark() && marker.isEmpty()) return new PageStart(pages, false);
        return new PageStart(pages - 1, marker.isEmpty());
    }

    public Paragraph afterPages(int pages) {
        if (pages == 0) return this;
        var rest = new ArrayList<Inline>(inlines.size() - pages);
        for (var item : inlines) {
            if (pages > 0 && item.advance() == Break.PAGE) pages--;
            else rest.add(item);
        }
        return withInlines(List.copyOf(rest));
    }

    // 标记不另占一行时，末次换行仍结束当前行，之前的空行、换行字号和书签都要保留。
    public Paragraph endAtSectionBreak() { return endAtBreak(false); }

    public Paragraph hideCellMark() { return endAtBreak(true); }

    private Paragraph endAtBreak(boolean hiddenCellMark) {
        boolean includePage = !hiddenCellMark && !style.splitPageMark();
        var text = endAtBreak(inlines, includePage);
        var forms = formInlines == null ? null : endAtBreak(formInlines, includePage);
        if (text == inlines && forms == formInlines) return this;
        // 末行只有被隐藏的格尾标记时，其段后距也不计入格高和垂直对齐。
        var resolved = hiddenCellMark ? style.withoutAfter() : style;
        return new Paragraph(resolved, base, marker, text, lastLine == style ? resolved : lastLine, forms, initial);
    }

    private List<Inline> endAtBreak(List<Inline> items, boolean includePage) {
        int end = items.size();
        while (end > 0 && items.get(end - 1) instanceof Bookmark) end--;
        if (end == 0 || !(items.get(end - 1) instanceof LineBreak br)) return items;
        boolean line = br.advance() == Break.LINE;
        if (!line && !(includePage && br.advance() == Break.PAGE)) return items;
        var result = new ArrayList<>(items.subList(0, end - 1));
        result.addAll(items.subList(end, items.size()));
        // 分页符与分节符合并时由段落标记决定行高。
        result.add(new LineBreak(line ? br.style() : base, Break.LINE, line && br.clearAll(), line && br.justify(), true));
        return List.copyOf(result);
    }

    // 分散对齐只有一个字时居中。新版 Word 也把指定总宽的文字组和行内图视作一个整体。
    public String alignment() {
        if (!style.align().equals("distribute") || !marker.isEmpty()) return style.align();
        boolean found = false;
        for (var item : inlines) {
            if (item instanceof Bookmark) continue;
            if (item.advance() == Break.LINE) {
                found = false;
                continue;
            }
            if (found || !singleUnit(item)) return style.align();
            found = true;
        }
        return found ? "center" : style.align();
    }

    private boolean singleUnit(Inline item) {
        if (item instanceof Text t) return !t.value().isBlank() && t.value().codePointCount(0, t.value().length()) == 1;
        if (item instanceof EastAsianText group) return style.punctuation().modern() && group.width() > 0;
        return item instanceof DrawingRun run && style.punctuation().modern() && run.drawing().anchor() == null;
    }

    public boolean singleInput() {
        boolean found = false;
        for (var item : inlines) {
            if (item instanceof Bookmark) continue;
            if (found || !(item instanceof FormControl f) || f.kind() != FormControl.Kind.TEXT
                    || f.width() > 0) return false;
            found = true;
        }
        return found;
    }

    public Paragraph withInlines(List<Inline> items) {
        return new Paragraph(style, base, marker, items, lastLine, null, initial);
    }
    public boolean sideWrap() {
        for (var item : inlines) if (item instanceof DrawingRun r && r.drawing().sideWrap()) return true;
        return false;
    }

    // 首字下沉在文件中独占一个框架段落，在版面上跟随后一个正文段的首行。
    public record DropCap(Paragraph text, boolean margin, float gap, int lines) {}
}

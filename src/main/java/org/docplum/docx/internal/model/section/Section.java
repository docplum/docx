package org.docplum.docx.internal.model.section;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Border;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.text.TextStyle;

import java.util.List;
import java.util.Map;

/** 节及其页眉页脚、栏和页码设置。 */
public record Section(Paper paper, List<Block> body, Map<String, List<Block>> headers,
                      Map<String, List<Block>> footers, boolean firstPage, boolean evenOdd, boolean facingPages,
                      String start, int pageStart, String pageFormat, Chapter chapter, String vertical, boolean legacy,
                      boolean suppressBeforeAfterBreak, Columns columns,
                      float previousAfter, PageBorders borders, EndMark endMark, Paragraph endHeading,
                      List<Bookmark> endBookmarks, boolean verticalBody, List<Note> endnotes) {
    // 最后保留的正文段是否携带分节符。另起的空分节段并入前段时，前段仍是普通段。
    public enum EndMark { NONE, OWN_LINE, ATTACHED }

    public boolean trailingMark() { return endMark == EndMark.OWN_LINE; }

    // 分节符有空间时按正常段落占位。仅有无环绕锚点时，分节符不单独开启新页，
    // 图形和书签仍属这一页。表后的连续分节标记可能只有一行空段。
    public boolean sharesPageEnd(boolean continuous, boolean followedBySection) {
        if (trailingMark()) return continuous;
        if (!followedBySection || body.isEmpty() || !(Lists.last(body) instanceof Paragraph p)
                || p.style().pageBefore() || p.style().floatingFrame() || p.style().lineNumbers() != null
                || p.inlines().isEmpty() || !p.anchorsOnly()) return false;
        return p.inlines().stream().noneMatch(item -> item instanceof DrawingRun run
                && run.drawing().anchor().wrap() != null);
    }

    public Section withBody(List<Block> content) {
        return with(paper, content);
    }

    public Section withPaper(Paper value) { return with(value, body); }

    private Section with(Paper paper, List<Block> content) {
        return new Section(paper, content, headers, footers, firstPage, evenOdd, facingPages, start, pageStart,
                pageFormat, chapter, vertical, legacy, suppressBeforeAfterBreak, columns, previousAfter,
                borders, endMark, endHeading, endBookmarks, verticalBody, endnotes);
    }

    // 首段的整页底图属于正文层，位于页眉页脚之上、正文文字之下。
    public boolean coverBackground() {
        if (body.isEmpty() || !(Lists.first(body) instanceof Paragraph p)) return false;
        for (var item : p.inlines()) {
            if (!(item instanceof DrawingRun run)) continue;
            var d = run.drawing();
            if (d.anchor() != null && d.anchor().behind() && d.anchor().wrap() == null
                    && d.width() >= paper.textWidth() && d.height() >= paper.textHeight()) return true;
        }
        return false;
    }

    public List<Block> margin(boolean header, boolean first, int number) {
        var source = header ? headers : footers;
        String type = first && firstPage ? "first" : evenOdd && number % 2 == 0 ? "even" : "default";
        return source.getOrDefault(type, List.of());
    }

    // 页眉、页脚的“浮于文字上方”只覆盖该层文字，不能盖住正文。
    // 包括表格内的图形和合并单元格移到行上的图形。
    public static boolean marginForeground(List<Block> blocks) {
        for (var block : blocks) {
            if (block instanceof Paragraph p) {
                for (var item : p.inlines()) {
                    if (item instanceof DrawingRun run && foreground(run)) return true;
                }
            } else if (block instanceof Table table) {
                for (var row : table.rows()) for (var cell : row.cells()) {
                    if (cell.rowDrawings().stream().anyMatch(Section::foreground)
                            || marginForeground(cell.blocks())) return true;
                }
            }
        }
        return false;
    }

    private static boolean foreground(DrawingRun run) {
        var anchor = run.drawing().anchor();
        return anchor != null && !anchor.behind();
    }

    public record Chapter(int level, String separator) {}

    public record PageBorders(Border top, Border right, Border bottom, Border left, String display, boolean fromPage,
                              boolean behind, boolean excludeHeader, boolean excludeFooter) {
        public boolean visible(boolean first) {
            if (top.edge().width() + right.edge().width() + bottom.edge().width() + left.edge().width() == 0) return false;
            return switch (display) {
                case "firstPage" -> first;
                case "notFirstPage" -> !first;
                default -> true;
            };
        }

        // 从纸边量到边线外沿，从正文量到边线内沿。未指定的一侧落在相应的基准线上。
        public Insets insets(Paper paper, boolean header, boolean footer) {
            if (fromPage) return new Insets(top.paperInset(), right.paperInset(), bottom.paperInset(), left.paperInset());
            float start = header && !excludeHeader ? Math.min(paper.header(), paper.top()) : paper.top();
            float end = footer && !excludeFooter ? Math.min(paper.footer(), paper.bottom()) : paper.bottom();
            return new Insets(start - top.extent(), paper.right() - right.extent(),
                    end - bottom.extent(), paper.left() - left.extent());
        }
    }

    public record Column(float left, float width) {}
    public record Columns(int count, float gap, boolean separator, boolean balance, List<Column> sizes) {
        public float width(Paper paper) { return (paper.textWidth() - (count - 1) * gap) / count; }
        public float width(Paper paper, int i) { return sizes.isEmpty() ? width(paper) : sizes.get(i).width(); }
        // equalWidth 只决定栏宽的读取方式。逐栏给定宽度时，栏距、起点可以不同而行宽相同。
        public boolean uniformWidth() {
            for (var column : sizes) if (column.width() != Lists.first(sizes).width()) return false;
            return true;
        }
        public float left(Paper paper, int i) {
            return paper.left() + (sizes.isEmpty() ? i * (width(paper) + gap) : sizes.get(i).left());
        }
        public float narrowest(Paper paper) {
            float width = width(paper, 0);
            for (var column : sizes) width = Math.min(width, column.width());
            return width;
        }
        public float separator(Paper paper, int i) {
            return (left(paper, i - 1) + width(paper, i - 1) + left(paper, i)) / 2;
        }
    }

    public record LineNumbers(int section, int countBy, int start, String restart, float distance, TextStyle style) {}
}

package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.FloatingTables.Combined;
import org.docplum.docx.internal.export.pdf.FloatingTables.Split;
import org.docplum.docx.internal.export.pdf.FloatingTables.TextGap;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.section.Paper;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/** 正在分页的行序列。浮表可临时替换源行，分组和行框始终取自当前视图，接纳后才写入来源索引。 */
final class PageRows {
    final BodyIndex index;
    private RowGroups groups;
    private FloatingTables.Pending pending;

    PageRows(BodyIndex index, List<Band> lines) {
        this.index = index;
        groups = new RowGroups(lines, index);
    }

    RowGroups groups() { return groups; }
    List<Band> lines() { return groups.lines; }
    Band get(int row) { return lines().get(row); }

    BodyIndex.TableAt anchor(int row) {
        return pending == null ? index.tables.get(get(row)) : null;
    }

    Combined combined() { return pending instanceof Combined box ? box : null; }

    FloatingTables.FirstSlice firstSlice() {
        return pending instanceof Split split ? split.fragment().anchor() : null;
    }

    PdfTables.RowExtent extent(int row) {
        return pending instanceof Split split ? split.first() : index.row(get(row));
    }

    /** 来源在预览前确定。换栏和临时表片都不会改变已经结清的段距。 */
    final class Source {
        private final int row;
        private final RowBreak transition;
        private final boolean continuous;
        final boolean ordinary;
        final float previous;

        Source(int row, RowBreak transition, boolean continuous, float gap) {
            this.row = row;
            this.transition = transition;
            this.continuous = continuous;
            ordinary = anchor(row) == null;
            previous = row == 0 ? index.previousAfter : gap;
        }

        Band current(boolean entered) throws IOException {
            return entered ? get(row).atStart() : get(row);
        }

        // 已定位的首片、强制断点及自动续栏共用同一份段距余额。
        TextGap spacing(Band line, Column at, TextGap beside, boolean entered) {
            var slice = firstSlice();
            float before;
            if (slice == null && (row == 0 && (continuous || !entered) || line.pageBefore() && index.legacy)) {
                before = line.remainingBefore(previous);
            } else if (slice == null && entered && (ordinary || transition.advance() != Break.LINE)) {
                before = transition.columnBefore(index, get(row), previous, at.insidePage, at.room);
            } else {
                before = entered || at.continuation ? 0 : beside != null ? beside.before()
                        : index.entryGap(lines(), row, line, at.gap, at.room);
                if (slice != null) before = slice.gap(at.paper, at.y, before);
            }
            return TextGap.line(before, at.gap, beside);
        }
    }

    /** 表头占地计入正文起点，定位表的参照点仍是放置表头前的栏坐标。 */
    record Column(Paper paper, float y, float gap, float origin, float room,
                  boolean continuation, boolean insidePage) {}

    // 原序列未换，但提前放表或接纳侧文已改写未排行的来源与同页关系。
    void regroup() { groups = groups.reflow(lines()); }

    void preview(int row, FloatingTables.Placement placement) {
        if (placement instanceof FloatingTables.Detached detached) {
            index.detach(get(row), detached);
            regroup();
        } else project((FloatingTables.Pending) placement);
    }

    private void project(FloatingTables.Pending proposal) {
        pending = proposal;
        if (pending instanceof Combined box) groups = groups.reflow(box.preview());
        else regroup();
    }

    // 注区缩短了可用窗口。前缀从原稿重建，不保留上次试排吸收的侧文和剩余行。
    boolean shorten(RowNotes.Selection selected, float top) throws IOException {
        if (!(pending instanceof Combined box)) return false;
        var prefix = box.prefix(selected, top + selected.window().skip());
        if (prefix == null) return false;
        project(prefix);
        return true;
    }

    // 只有整表替换过源行。切片的首行投影从未进入源索引，撤销时直接释放。
    boolean withdraw() {
        var box = combined();
        pending = null;
        if (box == null) return false;
        groups = groups.reflow(box.source());
        return true;
    }

    void locate(Integer block, Band line, int[] locations, int page) {
        if (block == null || locations == null) return;
        locations[block] = page;
        if (line.box().painter() instanceof FramedParagraphs group) {
            int end = group.frame().end(index.blocks, block);
            java.util.Arrays.fill(locations, block, end, page);
        }
    }

    void accept(Integer block, Band line, int[] locations, int page, Set<String> warnings) {
        if (combined() == null) locate(block, line, locations, page);
        if (pending instanceof Combined box) {
            index.accept(box, lines(), locations, page);
            if (!box.rest().isEmpty()) regroup();
        } else if (pending instanceof Split split) {
            index.accept(split, lines());
            if (split.fragment().fallback()) warnings.add("浮动表格超过一页，按跨页表格排版");
        }
        pending = null;
    }
}

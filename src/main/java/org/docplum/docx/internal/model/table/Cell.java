package org.docplum.docx.internal.model.table;

import org.docplum.docx.internal.model.Equation;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Edges;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.NoteCall;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.Paragraph;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/** 单元格的内容、续行边和内边距。 */
public record Cell(int column, int columns, int rows, float width, WidthType widthType, boolean noWrap,
                   boolean hidePictureMark, List<Block> blocks, CellFill fill, String align, Insets padding,
                   Edges borders, Writing writing, RowArt art, List<MergeEdge> mergeEdges) {
    // 行图顺序与原段落序号一一对应。替换动态域只改图内文字，不改变它的来源。
    public record RowArt(boolean legacyDocument, List<DrawingRun> runs, List<Integer> owners) {
        private static final RowArt LEGACY = new RowArt(true, List.of(), List.of());
        private static final RowArt MODERN = new RowArt(false, List.of(), List.of());

        public static RowArt of(boolean legacy, List<DrawingRun> runs, List<Integer> owners) {
            if (runs.isEmpty()) return legacy ? LEGACY : MODERN;
            return new RowArt(legacy, List.copyOf(runs), List.copyOf(owners));
        }

        // 省略一幅图时同时省略对应的段落序号，余下的图不能沿用前一幅的锚点。
        public RowArt map(UnaryOperator<DrawingRun> edit) {
            List<DrawingRun> kept = null;
            List<Integer> sources = null;
            for (int i = 0; i < runs.size(); i++) {
                var run = runs.get(i);
                var next = edit.apply(run);
                if (kept == null && next != run) {
                    kept = new ArrayList<>(runs.subList(0, i));
                    sources = new ArrayList<>(owners.subList(0, i));
                }
                if (kept != null && next != null) {
                    kept.add(next);
                    sources.add(owners.get(i));
                }
            }
            return kept == null ? this : of(legacyDocument, kept, sources);
        }
    }
    public List<DrawingRun> rowDrawings() { return art.runs(); }

    public enum WidthType { DXA, NIL, AUTO, PCT }

    public float leftInset() { return Math.max(padding.left(), borders.left().width() / 2); }
    public float rightInset() { return horizontalInset() - leftInset(); }

    // 共用格线时，起笔受左侧半边线限制，净宽只比较两侧声明之和与两条半边线之和。
    // 先把左内边距抬到格线内再加右内边距，会重复扣宽，尤其是两侧留白不对称的格子。
    public float horizontalInset() {
        float edges = (borders.left().width() + borders.right().width()) / 2;
        return Math.max(padding.left() + padding.right(), edges);
    }

    // 自动布局中的 noWrap 对绝对列宽和按内容测量的列有两种含义。
    public float reservedWidth() { return noWrap && width > 0 ? width : 0; }
    public boolean hasPreferredWidth() {
        return width > 0 || columns == 1 && width == 0 && (widthType == WidthType.DXA || widthType == WidthType.NIL);
    }
    public float contentMinimum(float minimum, float ideal) {
        return noWrap && !hasPreferredWidth() ? Math.max(minimum, ideal) : minimum;
    }

    public boolean textOnly() { return textOnly(false); }

    // 旧式显式制表位允许超出行宽，文字仍受所在单元格的左右边界限制。
    public boolean overflowTab() {
        for (var block : blocks) {
            if (!(block instanceof Paragraph p) || p.style().punctuation().modern() || p.style().tabs().isEmpty()) continue;
            for (var item : p.inlines()) {
                if (item instanceof Text t && t.value().indexOf('\t') >= 0) return textWith(Cell::lineContent);
            }
        }
        return false;
    }

    // PDF 的列宽测量会逐行取最大值，换行和公式均能度量，分页和分栏仍沿用原网格。
    public boolean textOnly(boolean measureLines) {
        return textWith(item -> measureLines && measurableLine(item));
    }

    public boolean measurable() {
        return textWith(item -> measurableLine(item) || item instanceof DrawingRun run && run.drawing().anchor() == null);
    }

    // 分片使用已经排好的行和引用。允许引用随所在行移动，不扩大列宽试排的范围。
    public boolean splittableText() { return textWith(NoteCall.class::isInstance); }

    // 注号已有正文进宽，NoteCall 只登记归属，不应让整表失去列宽度量。
    private static boolean measurableLine(Inline item) {
        return item instanceof NoteCall || lineContent(item);
    }

    private static boolean lineContent(Inline item) {
        return item.advance() == Break.LINE || item instanceof Equation;
    }

    private boolean textWith(Predicate<Inline> extra) {
        if (writing().vertical() || !rowDrawings().isEmpty()) return false;
        for (var block : blocks()) {
            if (!(block instanceof Paragraph p)) return false;
            for (var item : p.inlines()) {
                if (!(item instanceof Text || item instanceof Field || item instanceof Bookmark || extra.test(item))) return false;
            }
        }
        return true;
    }

    public float inlineWidth() {
        float min = 0;
        for (var block : blocks) {
            if (!(block instanceof Paragraph p)) continue;
            for (var item : p.inlines()) {
                if (!(item instanceof DrawingRun run) || run.drawing().anchor() != null) continue;
                var drawing = run.drawing();
                var effect = drawing.effect();
                min = Math.max(min, drawing.width() + effect.left() + effect.right() + p.style().frameLeft()
                        + p.style().right() + horizontalInset());
            }
        }
        return min;
    }

    public Cell withContent(List<Block> content, RowArt drawings) {
        return new Cell(column, columns, rows, width, widthType, noWrap, hidePictureMark, content, fill, align, padding,
                borders, writing, drawings, mergeEdges);
    }

    public Cell withVerticalPadding(float top, float bottom) {
        if (top == padding.top() && bottom == padding.bottom() && mergeEdges.isEmpty()) return this;
        var pad = new Insets(top, padding.right(), bottom, padding.left());
        return new Cell(column, columns, rows, width, widthType, noWrap, hidePictureMark, blocks, fill, align, pad, borders,
                writing, art, List.copyOf(mergeEdges));
    }

    public Cell extend(Edges next) {
        // 逐行构建时复用列表，整表读取完成后由 withVerticalPadding 冻结。
        List<MergeEdge> edges = rows == 1 ? new ArrayList<>() : mergeEdges;
        edges.add(new MergeEdge(borders.pageBottom(), next));
        return new Cell(column, columns, rows + 1, width, widthType, noWrap, hidePictureMark, blocks, fill, align, padding,
                borders.continued(next), writing, art, edges);
    }

    // 每个物理行界保留上一格的页底线和下一格的原始边。续格接表头用内部顶线，接页首用外框。
    public record MergeEdge(Edge bottom, Edges next) {}
}

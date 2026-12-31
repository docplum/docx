package org.docplum.docx.internal.model;

import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Component;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Shape;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/** 文流变换保持块的位置和顺序。只复制变动的路径，保留书签、制表位和表格边线依赖的对象身份。 */
public final class BlockEdits {
    private BlockEdits() {}

    // 内表延续所在文流。随行定位的图已经从段落提出，仍属于原格，需与行内图分别访问。
    public static List<Block> blocks(List<Block> source, UnaryOperator<Paragraph> paragraph,
                                     UnaryOperator<DrawingRun> drawing) {
        return replace(source, block -> {
            if (block instanceof Paragraph p) return paragraph.apply(p);
            var table = (Table) block;
            var rows = replace(table.rows(), row -> {
                var cells = replace(row.cells(), cell -> {
                    var art = cell.art().map(drawing);
                    var content = blocks(cell.blocks(), paragraph, drawing);
                    return content == cell.blocks() && art == cell.art() ? cell : cell.withContent(content, art);
                });
                return cells == row.cells() ? row : row.withCells(cells);
            });
            return rows == table.rows() ? table : table.withRows(rows);
        });
    }

    // 图内的文字另成文流，交给调用方决定上下文，例如框内标题不能成为后续正文的前置标题。
    public static DrawingRun textBoxes(DrawingRun run, UnaryOperator<List<Block>> content) {
        var next = textBoxes(run.drawing(), content);
        return next == run.drawing() ? run : new DrawingRun(next, run.style(), run.overBlankLines());
    }

    private static Drawing textBoxes(Drawing item, UnaryOperator<List<Block>> content) {
        if (item instanceof Shape shape && shape.text() != null) {
            var text = shape.text();
            var next = content.apply(text.blocks());
            return next == text.blocks() ? shape : shape.withText(text.withBlocks(next));
        }
        if (item instanceof Group group) {
            var children = replace(group.children(), child -> {
                var next = textBoxes(child.drawing(), content);
                return next == child.drawing() ? child : new Component(child.x(), child.y(), next);
            });
            return children == group.children() ? group : group.withChildren(children);
        }
        return item;
    }

    public static List<Inline> inlines(List<Inline> source, UnaryOperator<Inline> edit) {
        return replace(source, edit);
    }

    // 行内项可返回 null 表示省略。所在段落仍然存在，空段的段距和边框继续生效。
    private static <T> List<T> replace(List<T> source, UnaryOperator<T> edit) {
        List<T> changed = null;
        for (int i = 0; i < source.size(); i++) {
            T item = source.get(i);
            T next = edit.apply(item);
            if (changed == null && next != item) {
                changed = new ArrayList<>(source.size());
                changed.addAll(source.subList(0, i));
            }
            if (changed != null && next != null) changed.add(next);
        }
        return changed == null ? source : List.copyOf(changed);
    }
}

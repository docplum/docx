package org.docplum.docx.internal.model.drawing;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.effects.TextWarp;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphBorders;

import java.util.ArrayList;
import java.util.List;

/** 图形内文字及分栏设置。 */
public record TextBox(List<Block> blocks, Insets padding, String align, boolean autoFit, boolean noWrap,
                      float contourHeight, boolean positioned, boolean upright, float rotation, Writing writing, TextWarp warp,
                      TextColumns columns, boolean measureOnly, boolean verticalOverflow) {
    public TextBox(List<Block> blocks, Insets padding, String align, boolean autoFit, boolean noWrap,
                   float contourHeight, boolean positioned, boolean upright, float rotation, Writing writing, TextWarp warp) {
        this(blocks, padding, align, autoFit, noWrap, contourHeight, positioned, upright, rotation, writing, warp,
                TextColumns.SINGLE, false, false);
    }

    // 固定文本框常以若干空段给末行的整幅图片预留高度。保留每行和原基线，
    // 只有图片完全落在这段空白中时才放宽向上的裁切，不能覆盖文字或表格。
    public TextBox {
        if (!autoFit && !positioned && rotation == 0 && !writing.vertical() && warp == null) {
            float blank = 0;
            List<Block> adjusted = null;
            for (int i = 0; i < blocks.size(); i++) {
                var p = blocks.get(i) instanceof Paragraph paragraph ? paragraph : null;
                var fixed = p == null ? null : FixedPictureLine.of(p);
                if (fixed != null) {
                    float line = p.style().line();
                    var run = fixed.picture();
                    if (run == null) {
                        blank += line;
                        continue;
                    }
                    var pic = run.drawing();
                    if (blank > 0 && pic.height() + pic.effect().top() + pic.effect().bottom()
                            <= blank + p.style().fixedOrigin(line)) {
                        if (adjusted == null) adjusted = new ArrayList<>(blocks);
                        adjusted.set(i, p.withInlines(List.of(new DrawingRun(pic, run.style(), true))));
                    }
                }
                blank = 0;
            }
            if (adjusted != null) blocks = List.copyOf(adjusted);
        }
    }
    public int trailingBlanks() {
        int count = 0;
        for (var block : Lists.reversed(blocks)) {
            if (!(block instanceof Paragraph p) || !p.inlines().isEmpty() || !p.marker().isEmpty()
                    || !p.style().shading().isEmpty() || !p.style().borders().equals(ParagraphBorders.NONE)) break;
            count++;
        }
        return count;
    }

    /** 明示零宽的纯文本按换行结果占高。混合框保留图文、域和链接。 */
    public TextBox atZeroInlineWidth() {
        if (vertical() || noWrap || padding.left() != 0 || padding.right() != 0) return this;
        for (var block : blocks) {
            if (!(block instanceof Paragraph p) || !p.marker().isEmpty() || !p.style().shading().isEmpty()
                    || !p.style().borders().equals(ParagraphBorders.NONE)) return this;
            for (var item : p.inlines()) {
                if (!(item instanceof Text t) || t.origin() != Text.Origin.CONTENT
                        || t.link() != null && !t.link().isEmpty()) return this;
            }
        }
        return new TextBox(blocks, padding, align, autoFit, noWrap, contourHeight, positioned, upright,
                rotation, writing, warp, columns, true, verticalOverflow);
    }

    public TextBox withBlocks(List<Block> content) {
        return new TextBox(content, padding, align, autoFit, noWrap, contourHeight, positioned, upright,
                rotation, writing, warp, columns, measureOnly, verticalOverflow);
    }

    public TextBox inset(Insets extra) {
        return extra.equals(Insets.ZERO) ? this : new TextBox(blocks, padding.plus(extra), align, autoFit,
                noWrap, contourHeight, positioned, upright, rotation, writing, warp, columns, measureOnly, verticalOverflow);
    }

    public boolean vertical() { return writing.vertical(); }
    public float degrees() { return rotation + writing.degrees(); }

    public record TextColumns(int count, float gap, boolean rtl, boolean fit) {
        public static final TextColumns SINGLE = new TextColumns(1, 0, false, false);
        public float width(float available) { return (available - gap * (count - 1)) / count; }
    }
}

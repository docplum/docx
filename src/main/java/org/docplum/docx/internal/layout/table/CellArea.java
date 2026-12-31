package org.docplum.docx.internal.layout.table;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.drawing.Anchor;
import org.docplum.docx.internal.model.table.Cell;
import org.docplum.docx.internal.model.text.ParagraphStyle;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 格框以左右边线的中轴为界。内表、正文和图片在同一个实际格框内定位。 */
public record CellArea(Cell cell, boolean fixedParent, float width, float left, float right,
                       float innerLeft, float innerRight, float pageEdge, WrapFrame frame, List<Image> images) {
    // 纸面在分片后才能确定。两种横坐标共用格框和效果外沿，避免绘制时再次解释内外侧。
    public record Horizontal(float odd, float even) {
        public float at(boolean oddPage) { return oddPage ? odd : even; }
    }

    // 仅处理图身可放入整栏的格内环绕图。旧版以整格为界，新版段锚与首行一起换页。
    // 空栏重测时约束占位的下缘。新版使用原稿纵轴绘制，旧版沿用占位位置。
    public record WrapFrame(boolean legacy, float height, boolean modernDocument) {
        static final WrapFrame UNBOUND = new WrapFrame(false, Float.POSITIVE_INFINITY, false);

        static WrapFrame of(Table table, Cell cell, float height) {
            if (cell.writing().vertical() || !Float.isFinite(height)) return UNBOUND;
            // 内表即使位于旧稿也按新版网格分片。图片沿用原坐标还取决于文档兼容模式。
            return new WrapFrame(table.legacy(), height, !cell.art().legacyDocument());
        }

        public boolean localPicture(Drawing d) {
            var a = d.anchor();
            return Float.isFinite(height) && d instanceof Picture && d.height() <= height
                    && a.order().body() && a.y().align().isEmpty() && a.y().offset() > 0
                    && a.wrap() != null && a.usesCellWidth()
                    && (a.wrapsInCell() || a.y().relative().equals("paragraph"));
        }

        private boolean exceedsColumn(Drawing d) {
            return localPicture(d) && d.anchor().y().offset() + d.height() > height;
        }

        // 只识别被格底托住的旧版矩形图片。轮廓、旋转、效果外沿不代表实际图框。
        public boolean pinned(Drawing d, float top) {
            return legacy && d instanceof Picture p && exceedsColumn(d) && top == height - d.height()
                    && p.orientation().degrees() == 0 && p.effect().equals(Insets.ZERO)
                    && d.anchor().wrap().polygon().isEmpty() && d.anchor().wrap().allowsBeside();
        }

        // 新版只约束空栏中的占位，图像仍按原轴绘制。已能分页的格子使用 UNBOUND，
        // 不在这里改变绘制或裁切；旧版图的占位和绘制都随格底一起回移。
        public boolean usesOriginal(Drawing d) {
            return modernDocument && exceedsColumn(d);
        }

        public float top(Drawing d, float origin, float top) {
            if (!exceedsColumn(d)) return top;
            float last = height - d.height();
            return legacy && origin <= last ? last : origin + last;
        }

        public float reserve(Drawing d, float bottom) {
            if (bottom <= height || !localPicture(d)) return bottom;
            float distance = d.anchor().wrap().bottom();
            float full = d.anchor().y().offset() + d.height() + d.wrapInsets().bottom() + distance;
            return full <= height ? bottom : Math.max(height, bottom - distance);
        }

        Anchor.Axis axis(Drawing d) {
            var axis = d.anchor().cellY();
            if (!d.anchor().wrapsInCell()) return axis;
            float top = top(d, 0, axis.offset());
            return top == axis.offset() ? axis : new Anchor.Axis(axis.relative(), axis.align(), top,
                    axis.alignmentOffset(), axis.topMarginFraction());
        }
    }

    // 片段筛选不能改变图的原段。竖轴分别用于避让和绘制，只在空栏重测时分开。
    public record Image(int block, DrawingRun source, Drawing drawing, Horizontal horizontal,
                        Anchor.Axis vertical, Anchor.Axis drawingAxis) {
        Image bounded(WrapFrame frame) {
            var axis = frame.axis(drawing);
            return new Image(block, source, drawing, horizontal, axis, frame.usesOriginal(drawing) ? drawingAxis : axis);
        }
    }

    @FunctionalInterface
    public interface LabelLayout {
        Drawing fit(Drawing drawing, float width) throws IOException;
    }

    public static CellArea of(Table parent, TableGrid grid, Cell cell, float width) throws IOException {
        return of(parent, grid, cell, width, Float.POSITIVE_INFINITY, (shape, available) -> shape);
    }

    public static CellArea of(Table parent, TableGrid grid, Cell cell, float width, float height,
                              LabelLayout layout) throws IOException {
        var frame = WrapFrame.of(parent, cell, height);
        var borders = cell.borders().visual(parent.bidiVisual());
        float innerLeft = borders.left().width() / 2;
        float innerRight = width - borders.right().width() / 2;
        float left = parent.outer() == null ? cell.leftInset() : cell.padding().left() + innerLeft;
        float right = parent.outer() == null ? cell.rightInset() : cell.padding().right() + borders.right().width() / 2;
        List<Image> images = List.of();
        if (!cell.rowDrawings().isEmpty()) {
            var resolved = new ArrayList<Image>(cell.rowDrawings().size());
            var art = cell.art();
            for (int index = 0; index < art.runs().size(); index++) {
                var run = art.runs().get(index);
                var d = run.drawing();
                // 随行定位的框已从源段落提出，须按与原段落相同的规则先量外框再定位。
                if (!cell.writing().vertical()) d = layout.fit(d, Math.max(1, width - left - right));
                float odd = imageX(d, width, left, right, innerLeft, innerRight, true);
                float even = d.anchor().x().facingPages()
                        ? imageX(d, width, left, right, innerLeft, innerRight, false) : odd;
                var axis = d.anchor().cellY();
                resolved.add(new Image(art.owners().get(index), run, d, new Horizontal(odd, even), axis, axis));
            }
            images = List.copyOf(resolved);
        }
        return new CellArea(cell, grid.fixed(), width, left, right, innerLeft, innerRight, innerLeft, frame, images);
    }

    // 只替换竖向定位。已量好的图文框和奇偶页横坐标保持不变。
    public CellArea bounded() {
        if (images.isEmpty()) return this;
        var moved = images.stream().map(image -> image.bounded(frame)).toList();
        return new CellArea(cell, fixedParent, width, left, right, innerLeft, innerRight, pageEdge, frame, moved);
    }

    // 随行的图片已交回各自的原段，格片不再登记同一组图。
    public CellArea withoutImages() {
        return new CellArea(cell, fixedParent, width, left, right, innerLeft, innerRight, pageEdge, frame, List.of());
    }

    public CellArea unbounded() {
        return new CellArea(cell, fixedParent, width, left, right, innerLeft, innerRight, pageEdge, WrapFrame.UNBOUND, images);
    }

    public float imageX(Image image, Drawing d, boolean oddPage) {
        return image.drawing() == d ? image.horizontal().at(oddPage)
                : imageX(d, width, left, right, innerLeft, innerRight, oddPage);
    }

    private static float imageX(Drawing d, float width, float left, float right, float innerLeft, float innerRight,
                                boolean oddPage) {
        var a = d.anchor();
        if (a.outsideCell()) return a.x().position(d.width(), width, left, right, 0);
        var axis = d.horizontalAxis(oddPage);
        // 相对 page 时参照边线内沿，margin/column 则参照文字区。两者都允许明确偏移进入留白。
        float x = axis.relative().equals("page")
                ? innerLeft + axis.position(d.width(), innerRight - innerLeft, 0, 0, 0)
                : axis.position(d.width(), width, left, right, 0);
        return place(d, x, innerLeft, innerRight);
    }

    // 普通行图属于格框首片。格内环绕图与绕排文字一起落到首次接纳内容的片段。
    public CellArea fragment(boolean startsCell, boolean startsText) {
        if (images.isEmpty() || startsCell && startsText) return this;
        var active = images.stream().filter(img -> img.drawing().anchor().wrapsInCell() ? startsText : startsCell).toList();
        return new CellArea(cell, fixedParent, width, left, right, innerLeft, innerRight, pageEdge, frame, active);
    }

    // 换轴后以文字区为原点。page 仍参照物理左边框内沿，与旋转后的行长无关。
    public CellArea vertical(float length) {
        return vertical(cell, fixedParent, length, pageEdge - left);
    }

    // 内在宽度只测量纯文字，不依赖尚未求出的格框和页内位置。
    public static CellArea verticalText(Cell cell, float length) {
        return vertical(cell, false, length, 0);
    }

    private static CellArea vertical(Cell cell, boolean fixed, float length, float pageEdge) {
        return new CellArea(cell, fixed, length, 0, 0, 0, length, pageEdge, WrapFrame.UNBOUND, List.of());
    }

    public float contentWidth() { return Math.max(1, width - left - right); }

    // 文字所属的框与行所属的框使用相同参照。竖排格的列方向由物理边线另算。
    public boolean alignedToFrame(Anchor anchor) {
        return !cell.writing().vertical() && anchor.usesCellWidth() && !anchor.x().relative().equals("column");
    }

    // 字符坐标也相对文字区。转换到格框后与其他绕排对象共用内边界和效果外沿。
    public Horizontal characterPosition(Drawing d, float cursor) {
        float anchor = d.anchor().x().position(d.width(), contentWidth(), 0, 0, cursor);
        float x = place(d, anchor + left, innerLeft, innerRight) - left;
        return new Horizontal(x, x);
    }

    // 随段落或行定位时，旧版的列对齐还要计入段落缩进。返回相对于文字区的偏移。
    public Horizontal textPosition(Drawing d, ParagraphStyle style) {
        float odd = textX(d, style, true);
        return new Horizontal(odd, d.anchor().x().facingPages() ? textX(d, style, false) : odd);
    }

    public float textX(Drawing d, ParagraphStyle style, boolean oddPage) {
        var axis = d.horizontalAxis(oddPage);
        if (d.anchor().wrapsInCell() || alignedToFrame(d.anchor()))
            return imageX(d, width, left, right, innerLeft, innerRight, oddPage) - left;
        float x = axis.columnOffset(d.width(), contentWidth(), style);
        if (!axis.relative().equals("page")) x += left;
        else if (!d.anchor().outsideCell()) x += pageEdge;
        return place(d, x, innerLeft, innerRight) - left;
    }

    // 无环绕图的显式偏移允许跨格。参与绕排的对象可使用格内边距，但不能压到边线。
    private static float place(Drawing d, float x, float innerLeft, float innerRight) {
        var a = d.anchor();
        if (a.wrap() == null && !a.outsideCell()) return x;
        var insets = d.wrapInsets();
        boolean wrapped = a.wrap() != null && !a.outsideCell();
        float left = innerLeft + (wrapped ? insets.left() : 0);
        float right = innerRight - d.width() - (wrapped ? insets.right() : 0);
        return Numbers.clamp(x, left, Math.max(left, right));
    }
}

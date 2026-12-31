package org.docplum.docx.internal.model.drawing;

import org.docplum.docx.internal.model.Model.Orientation;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.text.ParagraphStyle;

import java.util.List;

/** 浮动对象使用的参考轴、环绕边界和绘制顺序。 */
public record Anchor(Axis x, Axis y, boolean behind, DrawingOrder order, Wrap wrap, CellLayout cellLayout,
                     boolean avoidOverlap, boolean verticalBody) {
    // 新版把 layoutInCell=0 的对象画在格内，但自动列宽仍尊重原稿退出格内排版的声明。
    // 以 line 为纵坐标的环绕图随该行排版，两种兼容模式下都计入列宽。
    public enum CellLayout { LOCAL, CONFINED, OUTSIDE }

    public boolean outsideCell() { return cellLayout == CellLayout.OUTSIDE; }

    public Anchor withAxes(Axis x, Axis y) {
        return new Anchor(x, y, behind, order, wrap, cellLayout, avoidOverlap, verticalBody);
    }

    // 仅无环绕对象已有纵排定位依据，环绕继续服从排文时测得的占位。
    public boolean verticalReference() {
        return verticalBody && wrap == null;
    }

    public boolean verticalColumn() {
        return verticalReference() && x.relative().equals("column");
    }

    public boolean horizontalColumn() {
        return !verticalReference() && x.relative().equals("column");
    }

    public float pageX(float extent, Paper paper) {
        return verticalColumn() ? x.verticalEdge(extent, paper, 0)
                : x.position(extent, paper.width(), paper.left(), paper.right(), 0);
    }

    public float horizontal(float extent, Paper paper, float column, float width, float cursor, ParagraphStyle style) {
        return verticalColumn() ? pageX(extent, paper) : x.horizontal(extent, paper, column, width, cursor, style);
    }

    // 横向参照格框或文字区，纵向再决定归本行还是归锚点段。对齐和环绕类型不改变归属。
    public boolean usesCellWidth() {
        return !outsideCell() && switch (x.relative()) {
            case "column", "margin", "page" -> true;
            default -> false;
        };
    }

    public boolean contributesToCellWidth() {
        return cellLayout == CellLayout.LOCAL && wrap != null && usesCellWidth();
    }

    public boolean wrapsInCell() {
        return wrap != null && usesCellWidth()
                && (y.relative().equals("page") || y.relative().equals("margin"));
    }

    // 格内页面与页边距纵锚以本格文字区开始。行内文流和图层随后一起应用单元格的 vAlign。
    public Axis cellY() {
        if (usesCellWidth() && (y.relative().equals("page") || y.relative().equals("margin"))) {
            float offset = y.align().isEmpty() ? y.offset() : 0;
            return new Axis("margin", "", wrap == null ? offset : Math.max(0, offset), y.alignmentOffset());
        }
        return y.relative().equals("page") && y.align().isEmpty()
                ? new Axis("margin", "", y.offset(), y.alignmentOffset()) : y;
    }

    // 浮动对象以所在纸张或单元格为纵向参照，不依赖锚点行的基线。
    public boolean frameRelative() {
        return wrap == null && pageAxes();
    }

    // 页坐标是否独立于行内光标与正文是否需要绕排是两个问题。栏起点由调用处提供。
    public boolean pageAxes() {
        if (x.relative().equals("character")) return false;
        return switch (y.relative()) {
            case "page", "margin", "topMargin", "bottomMargin" -> true;
            default -> false;
        };
    }

    // 保留按节折算的 offset 供流式排版使用。分页绘制时 topMargin 的比例按当页重新折算。
    public record Axis(String relative, String align, float offset, float alignmentOffset, float topMarginFraction) {
        public Axis(String relative, String align, float offset) { this(relative, align, offset, 0); }
        public Axis(String relative, String align, float offset, float alignmentOffset) {
            this(relative, align, offset, alignmentOffset, 0);
        }

        // 对齐参照图形连同效果的外框，绘制坐标落在图形本身。显式偏移只在百分比尺寸时包含效果。
        public Axis withInsets(float before, float after, boolean relativeSize) {
            if (relativeSize && topMarginFraction != 0) return new Axis(relative, align, offset, before, topMarginFraction);
            return switch (align) {
                case "center" -> new Axis(relative, align, offset, (before - after) / 2);
                case "right", "bottom", "outside" -> new Axis(relative, align, offset, -after);
                case "left", "top", "inside" -> new Axis(relative, align, offset, before);
                default -> relativeSize ? new Axis(relative, align, offset + before) : this;
            };
        }

        public float columnOffset(float extent, float width, ParagraphStyle style) {
            // 旧版的靠左、靠右对齐跟随段落缩进。居中与绝对偏移始终以栏为基准。
            if (!style.punctuation().modern()) {
                if (align.equals("left")) return style.left() + alignmentOffset;
                if (align.equals("right")) return width - extent - style.right() + alignmentOffset;
            }
            return position(extent, width, 0, 0, 0);
        }

        public boolean facingPages() {
            return align.equals("inside") || align.equals("outside");
        }

        public float horizontal(float extent, Paper paper, float column, float width, float cursor, ParagraphStyle style) {
            if (relative.equals("column")) return column + columnOffset(extent, width, style);
            return position(extent, paper.width(), paper.left(), paper.right(), cursor);
        }
        public float position(float extent, float page, float start, float end, float origin) {
            float base = switch (relative) {
                case "page", "topMargin", "leftMargin" -> 0;
                case "bottomMargin", "rightMargin" -> page - end;
                case "column", "margin" -> start;
                default -> origin;
            };
            float size = switch (relative) {
                case "page" -> page;
                case "topMargin", "leftMargin" -> start;
                case "bottomMargin", "rightMargin" -> end;
                default -> page - start - end;
            };
            return at(extent, base, size);
        }

        // tbRl 栏的居中和右对齐也以同一条边为准，页和页边距仍用各自的物理区域。
        public float verticalEdge(float extent, Paper paper, float progress) {
            return at(extent, paper.width() - paper.right() - progress, 0);
        }

        private float at(float extent, float base, float size) {
            return base + alignmentOffset + switch (align) {
                case "center" -> (size - extent) / 2;
                case "bottom", "right", "outside" -> size - extent;
                default -> offset;
            };
        }
    }

    // 轮廓属于带锚点的外框。子图形和效果可以重新组合，不能据此倒推外框的变换。
    public Anchor withContourTransform(Orientation turn, boolean swapped) {
        if (wrap == null || wrap.polygon().isEmpty() || !turn.changed()) return this;
        var transformed = new Wrap(wrap.top(), wrap.bottom(), wrap.left(), wrap.right(), wrap.side(),
                wrap.polygon(), wrap.originalAxes(), turn, swapped);
        return new Anchor(x, y, behind, order, transformed, cellLayout, avoidOverlap, verticalBody);
    }

    public record Wrap(float top, float bottom, float left, float right, Side side, List<Point> polygon,
                       boolean originalAxes, Orientation turn, boolean swapped) {
        private static final Orientation IDENTITY = new Orientation(0, false, false);

        // 无环绕由 Anchor.wrap == null 表达。整行避让和允许两侧排字不可共用缺省标记。
        public enum Side { TOP_BOTTOM, BOTH, LEFT, RIGHT, LARGEST }

        public Wrap(float top, float bottom, float left, float right, Side side, List<Point> polygon,
                    boolean originalAxes) {
            this(top, bottom, left, right, side, polygon, originalAxes, IDENTITY, false);
        }
        public Wrap(float top, float bottom) { this(top, bottom, 0, 0, Side.TOP_BOTTOM, List.of()); }
        public Wrap(float top, float bottom, float left, float right, Side side, List<Point> polygon) {
            this(top, bottom, left, right, side, polygon, false);
        }

        public boolean allowsBeside() { return side != Side.TOP_BOTTOM; }
        public boolean choosesSide() { return allowsBeside() && side != Side.BOTH; }

        public boolean rightOf(float leftSpace, float rightSpace) {
            return side == Side.RIGHT || side == Side.LARGEST && rightSpace > leftSpace;
        }

        public boolean leftOf(float leftSpace, float rightSpace) {
            return side == Side.LEFT || side == Side.LARGEST && leftSpace >= rightSpace;
        }
    }

    public record DrawingOrder(boolean body, boolean vml, long value, Scope scope) implements Comparable<DrawingOrder> {
        // 同一正文中，即使后页才出现重号，Word 也会让前页的 VML 盖住同层 DrawingML。
        // 每个部分只在读取时更新此标记，排版时无需保留源 XML 或层号集合。
        public static final class Scope {
            private boolean repeated;
            public void noteDuplicate() { repeated = true; }
        }

        private boolean aboveDrawingML() { return vml && scope.repeated; }

        @Override public int compareTo(DrawingOrder other) {
            if (body != other.body) return Boolean.compare(body, other.body);
            int kind = Boolean.compare(aboveDrawingML(), other.aboveDrawingML());
            return kind == 0 ? Long.compare(value, other.value) : kind;
        }
    }
}

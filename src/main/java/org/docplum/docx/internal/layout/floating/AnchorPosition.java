package org.docplum.docx.internal.layout.floating;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.text.ParagraphStyle;

import java.util.List;

import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

/** 正文试排和最后绘制共用的锚点约束。 */
public final class AnchorPosition {
    private AnchorPosition() {}

    /** 横向内外侧随纸面交替。旧版段落缩进只作用于显式左、右对齐，不能套在已经解出的内、外侧。 */
    public static float horizontal(Drawing d, Paper paper, boolean oddPage, float column, float width,
                                   float cursor, ParagraphStyle style) {
        var axis = d.horizontalAxis(oddPage);
        if (axis.relative().equals("column") && d.anchor().x().facingPages()) {
            return column + axis.position(d.width(), width, 0, 0, 0);
        }
        return axis.horizontal(d.width(), paper, column, width, cursor, style);
    }

    // margin 的起点是这一页实际的正文上缘，topMargin 等纸面区域仍按节设置解析。
    // 页眉环绕需要在正文定稿前按本次接纳的行高求一次，重排时用新的上缘重新投影。
    public static float vertical(Drawing d, Paper paper, float bodyTop, float bottomMargin, float origin) {
        var axis = d.anchor().y();
        if (axis.topMarginFraction() != 0) return bodyTop * axis.topMarginFraction() + axis.alignmentOffset();
        boolean margin = axis.relative().equals("margin");
        return axis.position(d.height(), paper.height(), margin ? bodyTop : paper.top(),
                margin ? bottomMargin : paper.bottom(), origin);
    }

    /** 已确定的版心。定位返回图框原点，绕排另加效果外沿和文档距离，绘图仍使用原点。 */
    public record Frame(Paper paper, boolean oddPage, float top, float bottom, List<TextWrap.Exclusion> footerZones,
                        float blockStart, float textBottom) {
        public Frame(Paper paper, boolean oddPage, float top, float bottom, List<TextWrap.Exclusion> footerZones,
                     float blockStart) {
            this(paper, oddPage, top, bottom, footerZones, blockStart, bottom);
        }

        // 无环绕对象相对接纳脚注后的版心定位。参与避让的对象沿用试排时的边界。
        public Frame withFootnotes(float noteTop) {
            return noteTop >= bottom ? this : new Frame(paper, oddPage, top, bottom, footerZones, blockStart, noteTop);
        }

        public Frame(Paper paper, boolean oddPage, float top, float bottom, List<TextWrap.Exclusion> footerZones) {
            this(paper, oddPage, top, bottom, footerZones, top);
        }

        public Point origin(Drawing d, float column, float width, float cursor, float origin, ParagraphStyle style) {
            return origin(d, column, width, cursor, origin, style, 0, top);
        }

        public Point textOrigin(Drawing d, float column, float width, float cursor, float paragraph, float line,
                                float lineBottom, float inline, ParagraphStyle style) {
            return origin(d, column, width, cursor, paragraph, line, inline, style, 0, lineBottom);
        }

        public Point origin(Drawing d, float column, float width, float cursor, float origin, ParagraphStyle style,
                            float columnShift, float lineBottom) {
            return origin(d, column, width, cursor, origin, origin, style.left(), style, columnShift, lineBottom);
        }

        private Point origin(Drawing d, float column, float width, float cursor, float paragraph, float line,
                             float inline, ParagraphStyle style, float columnShift, float lineBottom) {
            var a = d.anchor();
            boolean legacy = !style.punctuation().modern();
            // 纵排的段进度沿纸面从右向左。栏的右边取自段首，与纵轴选择段还是行无关。
            float x = a.verticalColumn()
                    ? d.horizontalAxis(oddPage).verticalEdge(d.width(), paper, paragraph - blockStart)
                    : horizontal(d, paper, oddPage, column, width, cursor, style);
            if (a.horizontalColumn()) x += columnShift;
            x = wrapLeft(d, x, paper.width(), legacy);
            var axis = a.y();
            // 段锚点从正文起边量起，行锚点从插入点所附字的起点量起。段进度不能再计入纵轴。
            float origin = switch (axis.relative()) {
                case "paragraph" -> a.verticalReference() ? top : paragraph;
                case "line" -> a.verticalReference() ? top + inline : line;
                default -> paragraph;
            };
            // 行对齐在旧版以行首为点，新版以实际行框为范围。整版高度只供页面类参照使用。
            boolean useText = !legacy && a.wrap() == null && (a.order().body() || !adjustedMargins());
            float end = useText ? textBottom : bottom;
            float y = axis.relative().equals("line")
                    ? axis.position(d.height(), legacy ? 0 : Math.max(0, lineBottom - line), 0, 0, origin)
                    : vertical(d, paper, top, paper.height() - end, origin);
            return new Point(x, wrapTop(d, x, y, lineBottom, legacy));
        }

        // 旧版沿用版心底边。新版只有正文或未撑开页边距的页眉、页脚才按脚注上沿定位。
        private boolean adjustedMargins() {
            return top > nearestLayoutUnit(paper.top()) || bottom < nearestLayoutUnit(paper.height() - paper.bottom());
        }

        // 上下环绕的组合图随段落偏移，整组不能越过纸底。页内绝对定位的图仅在禁止重叠时避让页脚。
        // 试排和画布必须使用同一纵坐标，否则文字仍会排在移动后的图片下面。
        private float wrapTop(Drawing d, float x, float y, float lineBottom, boolean legacy) {
            var anchor = d.anchor();
            if (anchor.wrap() == null || d.sideWrap()) return y;
            // 由试排提供行底，不能为了让图留栏而把它拉到锚点行上面。
            if (!legacy) y = fitOffset(d, y, Math.max(top, lineBottom), bottom);
            if (anchor.order().body()) {
                if (anchor.y().relative().equals("paragraph")) y = Math.max(legacy ? 0 : top, y);
                else if (legacy && anchor.x().relative().equals("column")) y = Math.max(0, y);
                if (legacy && followsText(d)) y = fitPaper(y, d.height(), paper);
            }
            if (!"page".equals(anchor.x().relative())) return y;
            if (d instanceof Model.Group && "paragraph".equals(anchor.y().relative()) && anchor.y().offset() > 0
                    && anchor.y().align().isEmpty()) {
                return fitPaper(y, d.height(), paper);
            }
            if (!anchor.avoidOverlap() || !"page".equals(anchor.y().relative())) return y;
            for (var zone : footerZones) {
                if (zone.left() < x + d.width() && zone.right() > x && y < zone.bottom()
                        && y + d.height() > zone.top() && zone.top() >= d.height()) {
                    y = zone.top() - d.height();
                }
            }
            return y;
        }
    }

    public static boolean followsText(Drawing d) {
        String origin = d.anchor().y().relative();
        return origin.equals("paragraph") || origin.equals("line");
    }

    // 随文浮图可借用下页边距，纸内能放下的图才收回纸底。避让后的实体外框也按此界限结算。
    public static float fitPaper(float top, float height, Paper paper) {
        return height <= paper.height() ? Math.min(top, paper.height() - height) : top;
    }

    // 新版段落锚点和行锚点的正偏移遇到版心底部时可以收短。图片和锚点行都要留在本页。
    public static float fitOffset(Drawing d, float y, float minimum, float bottom) {
        if (!d.anchor().order().body() || !followsText(d) || d.anchor().y().offset() <= 0) return y;
        float limit = bottom - d.height();
        return limit >= minimum - .01f ? Math.min(y, limit) : y;
    }

    // 正文环绕图需完整留在纸内。无环绕的背景装饰仍可跨过纸边裁切。
    public static float wrapLeft(Drawing d, float x, float width, boolean legacy) {
        var a = d.anchor();
        if (a.wrap() == null || !a.order().body() || !legacy && !followsText(d) || d.width() > width) return x;
        return Numbers.clamp(x, 0, width - d.width());
    }
}

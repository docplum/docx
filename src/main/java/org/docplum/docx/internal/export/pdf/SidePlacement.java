package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PageExclusions.FloatingPicture;
import org.docplum.docx.internal.export.pdf.PageExclusions.Window;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Positions;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Region;
import org.docplum.docx.internal.layout.floating.AnchorPosition;
import org.docplum.docx.internal.layout.floating.TextWrap;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.text.ParagraphStyle;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.docplum.docx.internal.layout.floating.AnchorPosition.followsText;

/** 本次试放的参照和碰撞范围。均栏候选只查自己的障碍，不读取已经过期的实排坐标。 */
record SidePlacement(Window area, AnchorPosition.Frame frame, int column, float left, float width, float top,
                     float bottom, float fitLimit, boolean moreColumns, boolean legacy) {

    @FunctionalInterface
    interface Measure {
        ParagraphPlan apply(ParagraphPlan.Space space) throws IOException;
    }

    // 旧版同页换栏保留段落纵坐标，行相对位置和水平栏界仍取新栏。新页从空窗口开始。
    record Origin(Paragraph source, float y) {}

    record Projection(List<FloatingPicture> pictures, ParagraphPlan.Space space, ParagraphPlan measured, Origin paragraph) {
        static final Projection EMPTY = new Projection(List.of(), null, null, null);
    }

    private Origin origin(Paragraph source, float y) {
        if (!legacy) return null;
        var previous = area.sides().paragraph();
        return previous != null && previous.source() == source ? previous : new Origin(source, y);
    }

    record Trial(ParagraphPlan.Space space, Measure measure, Function<List<FloatingPicture>, RowNotes> reserve) {
        float limit(SideAnchors.Site site, List<FloatingPicture> pictures, float bottom) throws IOException {
            return site.notes().isEmpty() ? bottom : reserve.apply(pictures).through(site.notes(), site.below());
        }
    }

    // 整段提前放图可能把另一处引用拉入锚点行。新注使候选失效时只重试一次，
    // 仅放纸面固定图和本组必带的图；后续锚点在正文真正到达时按新的页栏重算。
    Projection project(BodyIndex index, ParagraphPlan.Binding source, Paragraph p, Band lead,
                       Positions positions, float origin, float first, List<FloatingPicture> earlier,
                       Trial trial) throws IOException {
        var projected = place(index, source, p, lead, positions, origin, first, earlier, trial, true);
        return projected != null ? projected : place(index, source, p, lead, positions, origin, first, earlier, trial, false);
    }

    private Projection place(BodyIndex index, ParagraphPlan.Binding source, Paragraph p, Band lead,
                             Positions positions, float origin, float first, List<FloatingPicture> earlier,
                             Trial trial, boolean ahead) throws IOException {
        var space = trial.space();
        var paragraph = origin((Paragraph) index.blocks.get(source.block()), origin);
        var sides = area.sides().zones(column);
        Point shift = !p.style().punctuation().modern() && sides.stream().anyMatch(z -> z.wrap() != null)
                ? TextWrap.diagramOrigin(p, width, sides, first, lead.box().height(), lead.box().leadingBelow(), true)
                : new Point(0, 0);
        boolean breakMark = index.carriesSectionBreak(source.block()) && p.anchorMark();
        var pending = new ArrayList<>(earlier);
        var active = new ArrayList<>(space.obstacles());
        ParagraphPlan measured = null;
        var at = source;
        for (var item : p.inlines()) {
            if (!(item instanceof DrawingRun run) || !index.pending(run.drawing())) continue;
            var d = run.drawing();
            // 试排在同页前栏接纳的图尚未写回正文索引。
            if (area.sides().placed().stream().anyMatch(pic -> pic.drawing().anchor().order() == d.anchor().order())) continue;
            // 本组的图由正式接纳把关。提前放置的范围由源行决定，不能因前图重断行而变成必放。
            var initial = source.sides().find(d);
            if (initial != null && !initial.inRegion(source)) continue;
            boolean later = initial != null && initial.group() > source.ordinal() && followsText(d);
            if (later && !ahead) continue;
            if (later && !active.isEmpty() && measured == null) {
                measured = trial.measure().apply(space.withObstacles(active));
                at = measured.binding(0, source.absorbed());
            }
            var site = at == source ? initial : at.sides().find(d);
            boolean byParagraph = d.anchor().y().relative().equals("paragraph");
            float reference = positions.reference(d, byParagraph && paragraph != null ? paragraph.y() : origin);
            if (site != null) reference = site.reference(at, d, reference, first);
            float lineTop = Math.max(first, reference);
            float lineBottom = lineTop + lead.box().height() + lead.after();
            var pic = position(at.block(), d, reference + shift.y(), lineBottom, p.style(), shift.x());
            if (!legacy && area.obstacles().isEmpty()) {
                // 先为锚点行保留原位，当前栏余量短缺时让出整段。只有连空页也容不下图和段标记，
                // 才让纯锚的图与段标记共用高度。均栏的试高不能改变这个下限。
                boolean share = lineBottom - lineTop + d.height() > frame.bottom() - frame.top() && p.anchorMark();
                float minimum = share ? lineTop : lineBottom;
                pic = pic.fit(minimum, fitLimit);
            }
            pic = avoid(pic, pending);
            if (!later || site == null) {
                pending.add(pic);
                // 纯锚段携带连续分节符时，标记在行首落位，低于行首的图不挤走它。
                // pending 仍提交整幅图，后文及后节按实际外沿避让。
                var zone = pic.inColumn(left);
                if (!breakMark || zone.top() <= first) active.add(zone);
                measured = null;
                continue;
            }
            float end = site.required(at, pic, first, legacy);
            if (end > bottom + .01f) continue;
            pending.add(pic);
            float limit = trial.limit(site, pending, bottom);
            if (end > limit + .01f) {
                Lists.removeLast(pending);
                continue;
            }
            active.add(pic.inColumn(left));
            var wrapped = trial.measure().apply(space.withObstacles(active));
            var row = wrapped.binding(0, source.absorbed());
            var owner = row.sides().find(d);
            if (owner != null) {
                float revised = owner.required(row, pic, first, legacy);
                if (revised > bottom + .01f) {
                    Lists.removeLast(pending);
                    Lists.removeLast(active);
                    continue;
                }
                // 图侧的同一行可能合入后方的引用。只有引用或留白变化才重算注区。
                if (owner.below() != site.below() || !owner.notes().equals(site.notes()))
                    limit = trial.limit(owner, pending, bottom);
                if (revised > limit + .01f) return null;
            }
            measured = wrapped;
            at = row;
        }
        var selected = measured == null ? space.withObstacles(active) : measured.space();
        return new Projection(List.copyOf(pending.subList(earlier.size(), pending.size())), selected, measured, paragraph);
    }

    // 图底约束接纳这一行所需的净空，不推进正文。均栏和实排都以同一套纸面框检查。
    float required(List<FloatingPicture> pictures, BodyIndex index, Integer block, float at, float before, float room) {
        float height = 0;
        for (var pic : pictures) {
            if (followsText(pic.drawing())) {
                // 旧版允许随文图越过版心。已被纸底顶回上一段的图，不能压到已排的文字上。
                boolean pushed = pic.y() < at - .01f && pic.bottom() >= frame.paper().height() - .01f;
                if (!legacy || pushed) height = Math.max(height, pic.bottom() - at - before);
            } else if (!legacy && block != null && pic.block() == block && index.singleColumn != null
                    && !area.sides().picturesEmpty() && pic.y() < at - .01f && pic.bottom() > at
                    && pic.covers(left, width) && ((Paragraph) index.blocks.get(block)).anchorsOnly()) {
                // 前图已提交且无法回排。空锚点的通栏固定图需与其正文一同换页。
                if (pic.drawing().height() > room + .01f) height = Math.max(height, pic.drawing().height());
            }
        }
        return height;
    }

    // 回伸到锚点前的图在确定正文断点前只能试放，不能提前收短正偏移。
    FloatingPicture preview(int block, Drawing drawing, float origin, ParagraphStyle style, float shift,
                            List<FloatingPicture> pending) {
        return avoid(position(block, drawing, origin, origin, style, shift), pending);
    }

    FloatingPicture position(int block, Drawing drawing, float origin, float lineBottom, ParagraphStyle style,
                             float shift) {
        var paper = frame.paper();
        var anchor = drawing.anchor();
        var point = frame.origin(drawing, left, width, left, origin, style, shift, lineBottom);
        float x = point.x(), y = point.y();
        if (followsText(drawing)) {
            // 同页回排时，借给表行的图不能随自己推开的文字再次下移。新栏边界和碰撞仍需复查。
            y = area.sides().beforeRows(drawing, y);
            // 旧版随文图的负偏移可以进入上页边距，现代版式从本栏顶端开始。
            float inset = drawing instanceof Picture pic && pic.frame().swapped(pic.orientation())
                    ? pic.effect().top() : drawing.turnInset();
            float minimum = (style.punctuation().modern() ? top : 0) + inset;
            if (style.punctuation().modern()) y = Math.max(minimum, y);
            if (anchor.y().relative().equals("paragraph")) {
                y = paragraphY(drawing, x, y, origin, minimum);
            }
        }
        if (!style.punctuation().modern()) {
            if (anchor.x().relative().equals("column")) y = Math.max(0, y);
            if (followsText(drawing)) y = AnchorPosition.fitPaper(y, drawing.height(), paper);
        }
        return new FloatingPicture(block, drawing, x, y);
    }

    private float paragraphY(Drawing drawing, float x, float y, float origin, float minimum) {
        var anchor = drawing.anchor();
        var paper = frame.paper();
        // 先按实际锚点确定位置。任一图形禁止重叠时，才需要让开前一栏的通栏图片。
        if (!area.obstacles().isEmpty()) {
            for (var zone : area.obstacles().stream().sorted(java.util.Comparator.comparingDouble(Region::top)).toList()) {
                if (zone.drawing() != null && (anchor.avoidOverlap() || zone.drawing().anchor().avoidOverlap())
                        && x < zone.right() && x + drawing.width() > zone.left()
                        && y < zone.bottom() && y + drawing.height() > zone.top()) {
                    y = zone.bottom();
                }
            }
        }
        y = Math.max(minimum, y);
        // 通栏方形环绕框不能跟锚点一起推入右栏。框仍在锚点下方时，先在本页收短正偏移。
        if (moreColumns && y > origin && anchor.wrap().polygon().isEmpty()) {
            var zone = TextWrap.Exclusion.of(drawing, x, y);
            float limit = bottom - drawing.height() - drawing.wrapInsets().bottom();
            if (limit >= origin && zone.left() <= paper.left() && zone.right() >= paper.width() - paper.right()) {
                y = Math.min(y, limit);
            }
        }
        return y;
    }

    // 两侧环绕的图不能作为整行障碍物。图与图避让用实体边界，不含给文字留的间距。
    private FloatingPicture avoid(FloatingPicture at, List<FloatingPicture> pending) {
        var d = at.drawing();
        if (!followsText(d) || area.sides().picturesEmpty() && pending.isEmpty()) return at;
        var blockers = new ArrayList<FloatingPicture>();
        for (var list : List.of(area.sides().placed(), pending)) for (var other : list) {
            if (other.bottom() > at.y() && (d.anchor().avoidOverlap() || other.drawing().anchor().avoidOverlap()))
                blockers.add(other);
        }
        if (blockers.isEmpty()) return at;
        blockers.sort(java.util.Comparator.comparingDouble(FloatingPicture::x));
        float limit = legacy && d.anchor().x().relative().equals("column") ? left + width : frame.paper().width();
        float y = at.y();
        while (true) {
            // 先向右，兼容模式 15 起还可向左。两侧都没有足够空间就下移到下一条底边重试。
            float x = at.x(), below = Float.POSITIVE_INFINITY;
            for (var other : blockers) {
                if (other.bottom() <= y || y + d.height() <= other.y()) continue;
                below = Math.min(below, other.bottom());
                float right = other.x() + other.drawing().width();
                if (x < right && x + d.width() > other.x()) x = right;
            }
            if (x == at.x()) {
                if (y == at.y()) return at;
                // 旧版先完成碰撞避让，再收回越纸的实体边界。此时即使再次相交也不再避让。
                if (legacy) {
                    float inset = d.turnInset();
                    y = AnchorPosition.fitPaper(y - inset, d.height() + 2 * inset, frame.paper()) + inset;
                }
                return new FloatingPicture(at.block(), d, x, y);
            }
            if ((!legacy || y == at.y()) && x + d.width() <= limit + .01f)
                return new FloatingPicture(at.block(), d, x, y);
            if (!legacy) {
                x = at.x();
                for (var other : Lists.reversed(blockers)) {
                    if (other.bottom() <= y || y + d.height() <= other.y()) continue;
                    if (x < other.x() + other.drawing().width() && x + d.width() > other.x()) x = other.x() - d.width();
                }
                if (x >= 0) return new FloatingPicture(at.block(), d, x, y);
            }
            y = below;
        }
    }
}

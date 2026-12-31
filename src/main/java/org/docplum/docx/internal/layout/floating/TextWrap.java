package org.docplum.docx.internal.layout.floating;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.drawing.Anchor.Wrap;
import org.docplum.docx.internal.layout.paragraph.MarkerLayout;

import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

/** 从形状、浮表和页边区域取得排除区，按行高计算可排文字的连续区间。 */
public final class TextWrap {
    private TextWrap() {}

    // 方形环绕和新版轮廓的基本边缝宽度为 1/4 英寸。
    private static final float MIN_SIDE = 18;

    // 先用一行的高度与环绕区域求交，再合并同一行遇到的多个障碍物。
    public record Exclusion(float left, float right, float top, float bottom, Wrap wrap, List<Point> contour,
                            Source source, boolean includeTop) {
        public enum Source { BODY, MARGIN, TABLE }

        public boolean margin() { return source == Source.MARGIN; }

        public Exclusion(float left, float right, float top, float bottom, Wrap wrap, List<Point> contour) {
            this(left, right, top, bottom, wrap, contour, Source.BODY, false);
        }

        // 页眉或页脚的轮廓与外框共用一个平移。只有整行避让的表格才使用外接矩形。
        public Exclusion translated(float dx, float dy) {
            if (dx == 0 && dy == 0) return this;
            var points = contour.isEmpty() ? contour : contour.stream().map(p -> new Point(p.x() + dx, p.y() + dy)).toList();
            return new Exclusion(left + dx, right + dx, top + dy, bottom + dy, wrap, points, source, includeTop);
        }

        // 上下环绕先和目标栏求交，再扩至该栏的整行。不能在页眉脚试排时丢掉原始横向边界。
        public Exclusion across(float x, float width) {
            if (wrap == null || wrap.allowsBeside() || !intersectsX(x, x + width)) return this;
            return new Exclusion(x, x + width, top, bottom, wrap, List.of(), source, includeTop);
        }

        public Exclusion inColumn(float x, float width) {
            var local = across(x, width).translated(-x, 0);
            // 页边方形图默认按矩形切分，显式择侧仍约束正文。轮廓保留其独立的行距规则。
            boolean chooseSide = wrap != null && wrap.choosesSide();
            return new Exclusion(local.left, local.right, top, bottom, tight() || chooseSide ? wrap : null, local.contour, Source.MARGIN, includeTop);
        }

        public Exclusion(float left, float right, float top, float bottom) {
            this(left, right, top, bottom, null, List.of());
        }

        // 接触也须避让时，仅改变相交判定。不给图形、可拆片段或下一次投影增减一个缇。
        public Exclusion includingTop() {
            return new Exclusion(left, right, top, bottom, wrap, contour, source, true);
        }

        // 旧版方形环绕时，正文末行须连段后距一起避让，图框保留原坐标。
        public float tail(float after) {
            return wrap != null && !margin() && !tight() ? after : 0;
        }

        public boolean reachedBy(float end) {
            if (includeTop) return end >= top - .01f;
            return end > top + (wrap == null && !margin() ? .001f : .01f);
        }

        public boolean intersectsX(float start, float end) {
            return Math.max(left, start) < Math.min(right, end) - .001f;
        }

        // 表格按文字边缘选区时，实体外框可以伸入方形环绕留白，不能压到图形本身。
        public boolean sharesGap(float start, float end, float frameLeft, float frameRight) {
            if (margin() || wrap == null || !wrap.allowsBeside() || tight()) return false;
            return start >= right - .001f && frameLeft >= right - wrap.right() - .001f
                    || end <= left + .001f && frameRight <= left + wrap.left() + .001f;
        }

        public boolean intersects(Exclusion other) {
            return intersectsX(other.left(), other.right())
                    && Math.max(top, other.top()) < Math.min(bottom, other.bottom()) - .001f;
        }

        public boolean bothSides(float width) {
            return left >= MIN_SIDE && width - right >= MIN_SIDE;
        }

        public boolean spansColumn(float width) {
            return left < MIN_SIDE && width - right < MIN_SIDE;
        }

        public static Exclusion of(Drawing d, float x, float y) {
            var w = d.anchor().wrap();
            if (d instanceof Shape s && s.text() != null && s.text().contourHeight() >= 0) {
                var pad = s.textInsets();
                float width = Math.max(0, s.width() - pad.left() - pad.right());
                return new Exclusion(x - w.left(), x + width + w.right(), y - w.top(),
                        y + s.text().contourHeight() + w.bottom(), w, List.of());
            }
            if (!w.polygon().isEmpty()) return polygon(w, x, y, d.width(), d.height());
            var e = d.wrapInsets();
            return new Exclusion(x - w.left() - e.left(), x + d.width() + w.right() + e.right(),
                    y - w.top() - e.top(), y + d.height() + w.bottom() + e.bottom(), w, List.of());
        }

        // wp:wrapPolygon 以变换前的外框为基准，可以超出 0..21600。先在局部坐标翻转，再绕外框中心旋转。
        private static Exclusion polygon(Wrap w, float x, float y, float width, float height) {
            var turn = w.turn();
            float sx = (w.swapped() ? height : width) * (turn.flipH() ? -1 : 1);
            float sy = (w.swapped() ? width : height) * (turn.flipV() ? -1 : 1);
            float cx = x + width / 2, cy = y + height / 2;
            double angle = Math.toRadians(turn.degrees());
            double cos = Math.cos(angle), sin = Math.sin(angle);
            float left = Float.POSITIVE_INFINITY, top = left, right = -left, bottom = -left;
            // 先将原点和轮廓相对高度各自换成排版单位，再平移。先加再取整会错过恰好接触行顶的边。
            boolean upright = turn.degrees() == 0 && !turn.flipV();
            float origin = nearestLayoutUnit(Math.round(y * 20) / 20f);
            var points = new ArrayList<Point>(w.polygon().size());
            for (var p : w.polygon()) {
                float dx = (p.x() - .5f) * sx, dy = (p.y() - .5f) * sy;
                float px = cx + (float) (cos * dx - sin * dy);
                float py = upright
                        ? origin + nearestLayoutUnit((int) (p.y() * sy * 20f) / 20f)
                        : cy + (float) (sin * dx + cos * dy);
                points.add(new Point(px, py));
                left = Math.min(left, px);
                right = Math.max(right, px);
                top = Math.min(top, py);
                bottom = Math.max(bottom, py);
            }
            return new Exclusion(left - w.left(), right + w.right(), top - w.top(), bottom + w.bottom(), w, List.copyOf(points));
        }

        public boolean tight() { return wrap != null && !wrap.polygon().isEmpty(); }

        // 表格按整行避让轮廓的外接框，不再逐行切分多边形。
        public Exclusion tableBounds() {
            if (contour.isEmpty()) return this;
            var rect = new Wrap(wrap.top(), wrap.bottom(), wrap.left(), wrap.right(), wrap.side(), List.of());
            return new Exclusion(left, right, top, bottom, rect, List.of());
        }

        // 紧密和穿越环绕的轮廓下沿仍占据与其相接的行顶。矩形和无轮廓的文本框相接时已经可以排字。
        public boolean passed(float y) { return contour.isEmpty() ? y >= bottom - .01f : y > bottom + .001f; }

        private Interval cut(float width, float y, float h, boolean legacy) {
            if (passed(y) || h <= 0 || !reachedBy(y + h)) return null;
            float a = left, b = right;
            if (!contour.isEmpty()) {
                // 紧密型环绕按多边形在本行范围内的最左、最右交点折行。
                a = Float.POSITIVE_INFINITY;
                b = Float.NEGATIVE_INFINITY;
                // 旧版紧密和穿越型的上下距离不扩大轮廓，左右距离仍参与求交。
                float low = legacy ? y : y - wrap.bottom(), high = legacy ? y + h : y + h + wrap.top();
                var prev = Lists.last(contour);
                for (var next : contour) {
                    var p = prev;
                    prev = next;
                    float end = Math.max(p.y(), next.y());
                    if (Math.min(p.y(), next.y()) >= high) continue;
                    // 旧版轮廓差一个内部排版单位也能分开，新版仍按接触计算。
                    if (legacy ? nearestLayoutUnit(end) < nearestLayoutUnit(low) : end < low - .001f) continue;
                    float x1 = p.x(), x2 = next.x();
                    if (next.y() != p.y()) {
                        float slope = (next.x() - p.x()) / (next.y() - p.y());
                        x1 += slope * (Numbers.clamp(p.y(), low, high) - p.y());
                        x2 += slope * (Numbers.clamp(next.y(), low, high) - next.y());
                    }
                    a = Math.min(a, Math.min(x1, x2) - wrap.left());
                    b = Math.max(b, Math.max(x1, x2) + wrap.right());
                }
            }
            if (a >= b || a >= width || b <= 0) return null;
            if (wrap != null) {
                // 旧版方形环绕指定左侧但边缝不足时可改用右侧。明示轮廓仍遵守选边。
                if (wrap.rightOf(a, width - b)) a = 0;
                else if (wrap.leftOf(a, width - b) && (!legacy || tight() || a >= MIN_SIDE)) b = width;
            }
            return new Interval(a, b, tight());
        }
    }

    private record Interval(float left, float right, boolean tight) {}
    // x 从段落起笔一侧量起。浮动对象一直用物理坐标，只有切分出的可写区按阅读方向排列。
    // 谁确定了最近一次整行下移的终点，决定换栏和换纸时这一段空间是否会重新出现。
    // 轮廓随纵坐标改变。旧版浮表则在两侧确有可写行带、但首词均放不下时按行距下移。
    public record Clearance(float height, boolean margin, boolean contourStep, boolean wordStep, Exclusion boundary) {
        public static final Clearance NONE = new Clearance(0, false, false, false, null);

        public boolean stepped() { return contourStep || wordStep; }
    }

    public record Span(float x, float width, Clearance clearance, Span next) {
        public float skip() { return clearance.height(); }
        public boolean reachesEnd(float full) { return x + width >= full - .01f; }

        public float left(float full, float usedWidth, boolean rtl) {
            return rtl ? full - x - usedWidth : x;
        }

        // 列相对锚点从物理最左侧的可写区量起，文字才按段落的阅读方向选择起笔侧。
        public float columnLeft(float full, boolean rtl) {
            Span first = this;
            if (rtl) while (first.next != null) first = first.next;
            return first.left(full, first.width, rtl);
        }

        public Span fitting(float full, LineWidth line) {
            for (Span s = this; s != null; s = s.next) {
                if (s.width >= line.required(s, full)) return s;
            }
            return null;
        }
    }

    // 正缩进以栏边为基准，负缩进只能借用外侧页边距。首段、图形另一侧的续段及试排共用同一判定。
    public record LineWidth(float minimum, float shared, float start, float end, boolean rtl, MarkerLayout number,
                            float besideWord) {
        public LineWidth(float minimum, float shared, float start, float end, boolean rtl, MarkerLayout number) {
            this(minimum, shared, start, end, rtl, number, 0);
        }

        LineWidth intact() {
            return new LineWidth(minimum + besideWord, shared, start, end, rtl, number);
        }

        // 只看直接限定空隙的障碍。旧版轮廓任一侧允许 1/8 英寸。
        // 新版轮廓右侧必须超过 1/4 英寸，左侧相等即可。选边按物理方位判断。
        private float minimumGap(Interval before, Interval after, boolean legacy, boolean wrapping) {
            float right = Math.max(0, end);
            if (!wrapping) {
                float need = Math.max(1 + right, minimum - shared);
                return before == null || after == null ? Math.max(MIN_SIDE, need) : need;
            }
            boolean first = before != null && before.tight();
            boolean second = after != null && after.tight();
            if (legacy) return (first || second ? 9 : MIN_SIDE) + right;
            boolean tightOnLeft = rtl ? second : first;
            return (tightOnLeft ? MIN_SIDE + .05f : MIN_SIDE) + right;
        }

        float required(Span span, float full) {
            float overlap = Math.min(shared, span.x());
            float need = minimum - overlap;
            if (span.x() > 0) need -= Math.min(0, start);
            if (!span.reachesEnd(full)) need -= Math.min(0, end);
            // 负缩进与文字宽度相抵后可能为负。先收回内侧不能借用的页边距，再取可写宽度下限。
            return Math.max(1, number == null ? need : need + number.advance(span.x() - overlap));
        }
    }

    public static Span available(List<Exclusion> exclusions, float width, float y, float height, float below,
                                  float minimum, boolean legacy, float shared, float right) {
        return available(exclusions, width, y, height, below, legacy, new LineWidth(minimum, shared, 0, right, false, null));
    }

    public static Span available(List<Exclusion> exclusions, float width, float y, float height, float below,
                                  boolean legacy, LineWidth line) {
        return available(exclusions, width, y, height, below, legacy, line, 0, height - below);
    }

    public static Span available(List<Exclusion> exclusions, float width, float y, float height, float below,
                                  boolean legacy, LineWidth line, float after, float pitch) {
        float at = y;
        float right = Math.max(0, line.end());
        var cuts = new ArrayList<Interval>();
        var clearance = Clearance.NONE;
        while (true) {
            float end = Float.POSITIVE_INFINITY;
            Exclusion boundary = null;
            boolean margin = false;
            boolean contourStep = false, wordStep = false, contour = false, fullContour = false;
            float floor = at;
            boolean floorMargin = false;
            boolean wrapping = false;
            cuts.clear();
            for (var zone : exclusions) {
                // 新版环绕及旧版紧密环绕只检查实际行框，倍数行距下方的留白不计入碰撞。
                boolean trim = zone.margin() || zone.tight() || !legacy;
                var cut = zone.cut(width, at, trim ? height - below : height + zone.tail(after), legacy);
                if (cut == null) continue;
                cuts.add(line.rtl() ? new Interval(width - cut.right(), width - cut.left(), cut.tight()) : cut);
                if (zone.bottom() < end) {
                    end = zone.bottom();
                    boundary = zone;
                    margin = zone.margin();
                } else if (zone.bottom() == end) margin |= zone.margin();
                if (zone.wrap() != null && !zone.wrap().allowsBeside()) {
                    if (zone.bottom() > floor) {
                        floor = zone.bottom();
                        floorMargin = zone.margin();
                    } else if (zone.bottom() == floor) floorMargin |= zone.margin();
                }
                fullContour |= zone.tight() && zone.spansColumn(width);
                contourStep |= zone.tight();
                contour |= !zone.contour().isEmpty();
                wrapping |= zone.wrap() != null;
            }
            if (cuts.isEmpty()) return new Span(0, width, clearance, null);
            cuts.sort((a, b) -> Float.compare(b.right(), a.right()));
            Span result = null;
            float cursor = width;
            // 首行缩进只约束起笔处。同一行绕过图形之后，侧边只需容纳接下来的正文。
            Interval bound = null;
            for (var cut : cuts) {
                if (cursor - cut.right() >= line.minimumGap(cut, bound, legacy, wrapping))
                    result = new Span(cut.right(), cursor - cut.right(), clearance, result);
                // 后续行布局统一扣除右缩进，浮图切出的中间边界不再重复缩进。
                if (cut.left() + right < cursor) {
                    cursor = cut.left() + right;
                    bound = cut;
                }
            }
            if (cursor >= line.minimumGap(null, bound, legacy, wrapping)) result = new Span(0, cursor, clearance, result);
            // 旧版浮表只有一侧可写时允许在侧边拆词。两侧都可写时先选放得下首词的行带，
            // 两边均不足才按行距向下试排。两边本就窄于最小侧距时仍直接退到表底。
            if (result != null && result.next() != null && legacy && !wrapping && line.besideWord() > 0) {
                result = result.fitting(width, line.intact());
                wordStep = result == null;
            } else if (result != null) result = result.fitting(width, line);
            if (result != null) return result;
            // 矩形直接移至框底。紧密型轮廓随纵坐标而变，Word 按整行步进，重新求交。
            // 上下环绕先跨过绝对不可排的行带，再重新求交。侧边的轮廓不应让整段绕行
            // 按行距取整。独占整栏的紧密轮廓仍须逐行试探。
            if (floor > at && !fullContour) {
                end = floor;
                margin = floorMargin;
                contourStep = false;
            } else if ((contourStep || wordStep) && pitch > 0) {
                float rows = contour ? 1 : Math.max(1, (float) Math.ceil((end - at - .01f) / pitch));
                float next = at + rows * pitch;
                if (next > at) end = next;
            }
            // 只保留直接决定这次退让终点的矩形。按行距试探或跨过别的障碍后，
            // 不能从相同的末坐标推断本行仍紧跟在原对象之后。
            if (contourStep || wordStep || floor > at || margin) boundary = null;
            at = end;
            clearance = new Clearance(at - y, margin, clearance.contourStep() || contourStep,
                    clearance.wordStep() || wordStep, boundary);
        }
    }

    public static Point diagramOrigin(Paragraph paragraph, float width, List<Exclusion> zones) {
        float height = paragraph.style().lineHeight(1.2f * paragraph.base().size());
        return diagramOrigin(paragraph, width, zones, 0, height, 0, false);
    }

    public static Point diagramOrigin(Paragraph paragraph, float width, List<Exclusion> zones, float y,
                                      float height, float below, boolean measured) {
        if (paragraph.style().punctuation().modern()) return new Point(0, 0);
        float min = zones.stream().anyMatch(Exclusion::tight) ? 1 : paragraph.base().size() * 1.5f;
        var span = available(zones, width, y, height, below, min, true, 0, 0);
        // 整行越过矩形后，文字可以从图下起排，段落原点不跟随。紧密环绕按行步进，保留这段位移。
        boolean follows = span.width() < width || measured && span.clearance().stepped();
        return follows ? new Point(span.x(), span.skip()) : new Point(0, 0);
    }

    // 格内浮表统一避让已占区域。用含绕排外距的框选最近空位，再还原为绘制原点。
    public static Point placeCellTable(Table table, List<Exclusion> zones, float width,
                                       float x, float y, float extent, float height) {
        if (zones.isEmpty()) return new Point(x, y);
        var area = tableZone(table, x, y, extent, height);
        var shift = displacement(area, zones, width, !table.position().textOffset());
        return new Point(x + shift.x(), y + shift.y());
    }

    public static final Point NO_SHIFT = new Point(0, 0);

    // 格内浮表与随文图文框都在自己的横向参照中，先选最近的空位，再把同一位移用于绘制和绕排。
    public static Point displacement(Exclusion area, List<Exclusion> zones, float width, boolean keepAlignment) {
        if (zones.isEmpty() || zones.stream().noneMatch(area::intersects)) return NO_SHIFT;
        float required = area.right() - area.left();
        var slots = available(zones, width, area.top(), area.bottom() - area.top(), 0, required, false, 0, 0);
        // 页内固定位置遇到已占满整行的表时，整行下移。新行仍按原参照对齐，
        // 不在两侧各扣一次绕排外距。仍有旁排空间时，文字锚点与固定锚点共用下面的选位。
        if (keepAlignment && slots.skip() > 0 && slots.width() >= width
                && zones.stream().anyMatch(z -> z.spansColumn(width) && area.intersects(z))) {
            return new Point(0, slots.skip());
        }
        float shift = Float.POSITIVE_INFINITY;
        for (var slot = slots; slot != null; slot = slot.next()) {
            float last = slot.x() + slot.width() - required;
            if (last < slot.x()) continue;
            float dx = Numbers.clamp(area.left(), slot.x(), last) - area.left();
            if (Math.abs(dx) <= Math.abs(shift)) shift = dx;
        }
        return new Point(Float.isFinite(shift) ? shift : 0, slots.skip());
    }

    public static Exclusion tableZone(Table table, float x, float y, float width, float height) {
        var margin = table.wrapDistance();
        return new Exclusion(x - margin.left(), x + width + margin.right(),
                y - margin.top(), y + height + margin.bottom(), null, List.of(), Exclusion.Source.TABLE, false);
    }
}

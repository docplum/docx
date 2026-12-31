package org.docplum.docx.internal.model.drawing;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Orientation;
import org.docplum.docx.internal.model.Model.Point;

import java.util.ArrayList;
import java.util.List;

/** 绘图渐变和色标。 */
public record Gradient(float degrees, Point focus, List<Stop> stops, Insets focusRect,
                       boolean scaled, Orientation plane) {
    public Gradient(float degrees, Point focus, List<Stop> stops, Insets focusRect) {
        this(degrees, focus, stops, focusRect, false, new Orientation(0, false, false));
    }

    public Gradient(float degrees, Point focus, List<Stop> stops) {
        this(degrees, focus, stops, null);
    }

    // 矩形路径渐变从焦点矩形向四边分别插值。焦点退化为点或线时，梯形也可以是三角形。
    public record Panel(java.awt.geom.Path2D.Float outline, Gradient fill) {}

    public List<Panel> panels(float x, float y, float w, float h, float opacity) {
        var parts = new ArrayList<Panel>(5);
        if (w <= 0 || h == 0) return parts;
        float left = x + w * focusRect.left(), right = x + w * (1 - focusRect.right());
        float top = y + h * focusRect.top(), bottom = y + h * (1 - focusRect.bottom());
        float[] outerX = { x, x + w, x + w, x }, outerY = { y, y, y + h, y + h };
        float[] innerX = { left, right, right, left }, innerY = { top, top, bottom, bottom };
        // 各分区单独抗锯齿时，两个相邻三角形的交界会透出底色。
        // 不透明时先铺横向色带，再盖上下两面。透明渐变保留独立分区，避免重叠加深。
        boolean opaque = opacity == 1 && stops.stream().allMatch(stop -> stop.opacity() == 1);
        if (opaque || left != right && top != bottom) {
            var rect = new java.awt.geom.Rectangle2D.Float(
                    opaque ? x : left, opaque ? Math.min(y, y + h) : Math.min(top, bottom),
                    opaque ? w : right - left, opaque ? Math.abs(h) : Math.abs(bottom - top));
            var first = Lists.first(stops);
            parts.add(new Panel(new java.awt.geom.Path2D.Float(rect),
                    new Gradient(0, null, List.of(first, first.at(1)))));
        }
        for (int i : List.of(1, 3, 0, 2)) {
            int j = (i + 1) % 4;
            float inset = switch (i) {
                case 0 -> focusRect.top();
                case 1 -> focusRect.right();
                case 2 -> focusRect.bottom();
                default -> focusRect.left();
            };
            if (inset <= 0) continue;
            var path = new java.awt.geom.Path2D.Float();
            path.moveTo(outerX[i], outerY[i]);
            path.lineTo(outerX[j], outerY[j]);
            boolean strip = opaque && i % 2 == 1;
            path.lineTo(innerX[j], strip ? outerY[j] : innerY[j]);
            path.lineTo(innerX[i], strip ? outerY[i] : innerY[i]);
            path.closePath();
            if (!path.getBounds2D().isEmpty()) parts.add(new Panel(path, new Gradient(90 * (i - 1), null, stops)));
        }
        return parts;
    }

    public Gradient withStops(List<Stop> colors) {
        return new Gradient(degrees, focus, colors, focusRect, scaled, plane);
    }

    // 线性渐变沿色带的法线变化。先在渐变参照框内求覆盖四角的轴，再映回绘制坐标。
    public Point span(float w, float h) {
        double turn = Math.toRadians(plane.degrees());
        double x = Math.abs(Math.cos(turn)), y = Math.abs(Math.sin(turn));
        double width = x * w + y * h, height = x * h + y * w;
        double angle = Math.toRadians(degrees);
        if (scaled && width > 0 && height > 0 && width != height && degrees % 90 != 0) {
            // 单位方框内的法线按逆转置变换到排版后的实际宽高。
            angle = Math.atan2(Math.sin(angle) * width, Math.cos(angle) * height);
        }
        double length = (Math.abs(Math.cos(angle)) * width + Math.abs(Math.sin(angle)) * height) / 2;
        double dx = Math.cos(angle - turn) * length, dy = Math.sin(angle - turn) * length;
        return new Point((float) (plane.flipH() ? -dx : dx), (float) (plane.flipV() ? -dy : dy));
    }

    // 径向渐变的终圆以图形中心为圆心，覆盖四角。焦点可落在图形外，终圆仍须包含焦点。
    public float radius(float width, float height) {
        double dx = Math.abs(focus.x() - .5) * width, dy = Math.abs(focus.y() - .5) * height;
        return (float) Math.max(Math.hypot(width, height) / 2, Math.hypot(dx + 1, dy + 1));
    }

    public record Stop(float position, String color, float opacity) {
        public Stop at(float p) { return new Stop(p, color, opacity); }
    }
}

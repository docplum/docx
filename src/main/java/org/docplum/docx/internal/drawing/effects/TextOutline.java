package org.docplum.docx.internal.drawing.effects;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.geometry.ShapePath;

import java.awt.BasicStroke;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.GeneralPath;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.util.ArrayList;

/** 文本轮廓的虚线、端点和双线。SVG 和 PDF 使用相同的描边几何。 */
public final class TextOutline {
    private TextOutline() {}

    public static Shape border(Shape ink, TextEffects.Pen pen) {
        float w = pen.width();
        float[] dash = ShapePath.dashes(pen.dash(), w);
        boolean round = "rnd".equals(pen.cap());
        int cap = round ? BasicStroke.CAP_ROUND : BasicStroke.CAP_BUTT;
        float phase = 0;
        if (dash.length > 0) {
            // Word 将方头虚线画成等长矩形。圆头虚线的标称长度包含两端圆帽。
            ink = startAtTop(ink, round || "sq".equals(pen.cap()) || pen.doubleLine());
            if (round) {
                for (int i = 0; i < dash.length; i += 2) {
                    float trim = Math.min(w, dash[i]);
                    dash[i] -= trim;
                    dash[i + 1] += trim;
                    phase += dash[i] + dash[i + 1];
                }
                phase -= w;
            }
        } else dash = null;
        var band = new BasicStroke(w, cap, BasicStroke.JOIN_ROUND, 10, dash, phase).createStrokedShape(ink);
        if (!pen.doubleLine()) return band;
        // 用非零环绕规则叠加正向外带和反向间隙。翻转前后各一次，只反向笔画边界，
        // 不移动虚线起点。两条描边交叉时，一条的间隙不能把另一条抹掉。
        var flip = AffineTransform.getScaleInstance(1, -1);
        // 圆帽封住双线的端头，空隙到圆帽前为止，圆点因此也不会被挖空。
        var gap = new BasicStroke(w / 3, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10, dash, phase);
        var lines = new GeneralPath();
        lines.append(band, false);
        lines.append(gap.createStrokedShape(flip.createTransformedShape(ink)).getPathIterator(flip), false);
        return lines;
    }

    // 对照 Word 矢量路径，单线平头虚线从每个字形或内孔的最高点开始，
    // 圆头、方头及双线从展平后最高点前一段开始。仅调整虚线，不改变字形和文字层。
    private static Shape startAtTop(Shape ink, boolean previous) {
        var result = new GeneralPath();
        var path = ink.getPathIterator(null, previous ? .1 : .02);
        var xy = new float[6];
        var points = new ArrayList<Point2D.Float>();
        int top = 0;
        while (!path.isDone()) {
            int type = path.currentSegment(xy);
            if (type != PathIterator.SEG_CLOSE) {
                var p = new Point2D.Float(xy[0], xy[1]);
                if (points.isEmpty() || !p.equals(Lists.last(points))) {
                    if (!points.isEmpty() && p.y > points.get(top).y) top = points.size();
                    points.add(p);
                }
            }
            path.next();
            if (type != PathIterator.SEG_CLOSE && !path.isDone()
                    && path.currentSegment(xy) != PathIterator.SEG_MOVETO) continue;
            if (points.size() > 1 && Lists.last(points).equals(Lists.first(points))) Lists.removeLast(points);
            if (previous) top = top == 0 ? points.size() - 1 : top - 1;
            for (int i = 0; i < points.size(); i++) {
                var p = points.get((top + i) % points.size());
                if (i == 0) result.moveTo(p.x, p.y);
                else result.lineTo(p.x, p.y);
            }
            if (!points.isEmpty()) result.closePath();
            points.clear();
            top = 0;
        }
        return result;
    }
}

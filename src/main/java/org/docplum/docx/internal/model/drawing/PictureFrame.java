package org.docplum.docx.internal.model.drawing;

import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.drawing.effects.DrawingStroke;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Orientation;

import java.util.List;

/** 图片的变换、轮廓和边框参数。 */
public record PictureFrame(boolean ellipse, float rounding, Edge border, DrawingPaint paint, boolean centered,
                           boolean originalAxes, boolean clipAtLine, PictureSides sides, PicturePlane plane, float softEdge) {
    public PictureFrame(boolean ellipse, float rounding, Edge border, DrawingPaint paint, boolean centered,
                        boolean originalAxes, boolean clipAtLine, PictureSides sides, PicturePlane plane) {
        this(ellipse, rounding, border, paint, centered, originalAxes, clipAtLine, sides, plane, 0);
    }

    public PictureFrame(boolean ellipse, float rounding, Edge border, DrawingPaint paint, boolean centered,
                        boolean originalAxes, boolean clipAtLine, PictureSides sides) {
        this(ellipse, rounding, border, paint, centered, originalAxes, clipAtLine, sides, null);
    }
    public PictureFrame(boolean ellipse, float rounding, Edge border, DrawingPaint paint, boolean centered,
                        boolean originalAxes, boolean clipAtLine) {
        this(ellipse, rounding, border, paint, centered, originalAxes, clipAtLine, null);
    }
    public PictureFrame(boolean ellipse, float rounding, Edge border, String dash) {
        this(ellipse, rounding, border, new DrawingPaint(dash), false, false, false);
    }
    // Word 2007 的独立图片始终按原宽高占位；绘制和投影也不能再换一次轴。
    public boolean swapped(Orientation turn) { return !originalAxes && turn.swapped(); }
    public boolean rectangle() { return !ellipse && rounding == 0; }
    // 柔化从外沿到实色约为半径的 5/3，半透明轮廓也用于投影。
    public float fadeWidth() { return softEdge * 5 / 3; }
    public boolean vectorBorder() {
        return border.width() > 0 && (paint.banded() || paint.strokeGradient() != null
                || paint.strokeTile() != null || !paint.custom().isEmpty());
    }

    public java.awt.Shape borderBand(float w, float h) {
        // pic 的描边始终在图片外，algn=in 仅约束用图片填充的形状。
        float u = centered ? 0 : border.width() / 2;
        float width = w + 2 * u, height = h + 2 * u;
        float[] pattern = paint.pattern(border.width());
        boolean curvedDash = !centered && !rectangle() && !paint.compound().equals("sng") && pattern.length > 0;
        java.awt.Shape path = curvedDash ? DrawingStroke.pictureContour(w, h, radiusX(w, h), radiusY(w, h), u)
                : rectangle() ? new java.awt.geom.Rectangle2D.Float(-u, -u, width, height)
                : ellipse ? new java.awt.geom.Ellipse2D.Float(-u, -u, width, height)
                : new java.awt.geom.RoundRectangle2D.Float(-u, -u, width, height,
                        (radiusX(w, h) + u) * 2, (radiusY(w, h) + u) * 2);
        return DrawingStroke.band(path, border.width(), paint.compound(), centered && paint.inset(), pattern, "");
    }
    public float radiusX(float w, float h) { return ellipse ? w / 2 : rounding * Math.min(w, h); }
    public float radiusY(float w, float h) { return ellipse ? h / 2 : rounding * Math.min(w, h); }

    public record PictureSides(Edge top, Edge right, Edge bottom, Edge left) {}
    public record PicturePlane(ShapePath path, java.awt.Shape clip, java.awt.geom.AffineTransform view, List<Figure> shades) {}
}

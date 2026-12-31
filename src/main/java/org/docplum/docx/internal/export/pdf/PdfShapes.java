package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Shadow;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.model.drawing.Gradient.Stop;
import org.docplum.docx.internal.model.drawing.PictureFrame;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDFormContentStream;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB;
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroup;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.shading.PDShading;
import org.apache.pdfbox.pdmodel.graphics.shading.PDShadingType2;
import org.apache.pdfbox.pdmodel.graphics.shading.PDShadingType3;
import org.apache.pdfbox.pdmodel.graphics.shading.PDShadingType5;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.util.Matrix;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;

/** PDF 原生路径。参数 x、y 为 PDF 左下角坐标。 */
final class PdfShapes {
    private PdfShapes() {}

    // PDF 的曲线操作数为两个控制点和终点。二次曲线升阶时，各端点朝原控制点移动 2/3 得到新控制点。
    static void elevateQuadratic(float[] coords, float px, float py) {
        coords[4] = coords[2];
        coords[5] = coords[3];
        coords[2] = (coords[4] + 2 * coords[0]) / 3;
        coords[3] = (coords[5] + 2 * coords[1]) / 3;
        coords[0] = (px + 2 * coords[0]) / 3;
        coords[1] = (py + 2 * coords[1]) / 3;
    }

    static void append(PDPageContentStream out, PathIterator iterator) throws IOException {
        var c = new float[6];
        float x = 0, y = 0, startX = 0, startY = 0;
        while (!iterator.isDone()) {
            int type = iterator.currentSegment(c);
            switch (type) {
                case PathIterator.SEG_MOVETO -> {
                    startX = x = c[0];
                    startY = y = c[1];
                    out.moveTo(x, y);
                }
                case PathIterator.SEG_LINETO -> {
                    x = c[0];
                    y = c[1];
                    out.lineTo(x, y);
                }
                case PathIterator.SEG_QUADTO, PathIterator.SEG_CUBICTO -> {
                    if (type == PathIterator.SEG_QUADTO) elevateQuadratic(c, x, y);
                    x = c[4];
                    y = c[5];
                    out.curveTo(c[0], c[1], c[2], c[3], x, y);
                }
                case PathIterator.SEG_CLOSE -> {
                    x = startX;
                    y = startY;
                    out.closePath();
                }
                default -> throw new IOException("不支持的矢量路径");
            }
            iterator.next();
        }
    }

    static void vector(PDPageContentStream out, Figure shape) throws IOException {
        if (shape.opacity() <= 0) return;
        if (shape.opacity() < 1) {
            out.saveGraphicsState();
            alpha(out, shape.opacity(), shape.opacity());
        }
        append(out, shape.segments());
        if (!shape.fill().isEmpty()) out.setNonStrokingColor(color(shape.fill()));
        if (!shape.stroke().isEmpty()) {
            out.setStrokingColor(color(shape.stroke()));
            out.setLineWidth(shape.weight());
        }
        if (shape.fill().isEmpty()) out.stroke();
        else if (shape.stroke().isEmpty()) {
            if (shape.evenOdd()) out.fillEvenOdd();
            else out.fill();
        } else if (shape.evenOdd()) out.fillAndStrokeEvenOdd();
        else out.fillAndStroke();
        if (shape.opacity() < 1) out.restoreGraphicsState();
    }

    private static Color color(String value) { return new Color(Integer.parseInt(value, 16)); }

    static void picture(PDDocument document, PDPageContentStream out, PdfCanvas canvas, Picture pic, PDImageXObject image,
                        float x, float y, float w, float h) throws IOException {
        var turn = pic.orientation();
        var frame = pic.frame();
        var plane = frame.plane();
        if (plane != null && image != null) {
            out.saveGraphicsState();
            var path = plane.path();
            var transform = path.transform(x, y, w, h);
            out.transform(new Matrix(transform));
            if (!pic.link().isEmpty()) canvas.link(pic.link(), transform.createTransformedShape(plane.clip()));
            append(out, plane.clip().getPathIterator(null));
            out.clip();
            var view = new AffineTransform(plane.view());
            view.concatenate(new AffineTransform(path.width(), 0, 0, -path.height(), 0, path.height()));
            alpha(out, frame.paint().fillAlpha(), 1);
            out.drawImage(image, new Matrix(view));
            for (var face : plane.shades()) vector(out, face);
            out.restoreGraphicsState();
            return;
        }
        Matrix rotation = null;
        out.saveGraphicsState();
        // 裁剪轮廓、背景和描边与图片共用局部坐标，旋转不改变线宽。
        if (turn.changed()) {
            var matrix = new Matrix();
            matrix.translate(x + w / 2, y + h / 2);
            matrix.rotate(-Math.toRadians(turn.degrees()));
            matrix.scale(turn.flipH() ? -1 : 1, turn.flipV() ? -1 : 1);
            out.transform(matrix);
            rotation = matrix;
            if (frame.swapped(turn)) {
                float t = w;
                w = h;
                h = t;
            }
            x = -w / 2;
            y = -h / 2;
        }
        if (!pic.link().isEmpty()) {
            var box = new java.awt.geom.Rectangle2D.Float(x, y, w, h);
            canvas.link(pic.link(), rotation == null ? box : rotation.createAffineTransform().createTransformedShape(box));
        }
        boolean soft = frame.softEdge() > 0;
        if (soft) {
            float border = frame.border().width();
            float width = w + 2 * border, height = h + 2 * border;
            float band = Math.min(frame.fadeWidth(), Math.min(width, height) / 2);
            var core = new Insets(band / height, band / width, band / height, band / width);
            mask(document, out, new Gradient(0, null, EDGE_FADE, core), x - border, y - border, width, height);
        }
        boolean clip = !frame.rectangle() || !soft && pic.gradient() != null;
        if (clip) {
            out.saveGraphicsState();
            frame(out, frame, x, y, w, h, 0);
            out.clip();
        }
        if (!soft && pic.gradient() != null) {
            out.saveGraphicsState();
            gradient(document, out, pic.gradient(), x, y, w, h);
            out.restoreGraphicsState();
        }
        else if (!soft && !pic.fill().isEmpty()) {
            out.setNonStrokingColor(new Color(Integer.parseInt(pic.fill(), 16)));
            out.addRect(x, y, w, h);
            out.fill();
        }
        var paint = frame.paint();
        if (paint.fillAlpha() < 1) {
            out.saveGraphicsState();
            alpha(out, paint.fillAlpha(), paint.fillAlpha());
        }
        if (image != null) out.drawImage(image, x, y, w, h);
        else {
            var media = pic.media();
            out.saveGraphicsState();
            out.addRect(x, y, w, h);
            out.clip();
            var imageMatrix = new Matrix(w / media.width(), 0, 0, -h / media.height(), x, y + h);
            out.transform(imageMatrix);
            if (paint.fillAlpha() < 1) {
                // 先合成图元，再对整图应用一次透明度。逐层相乘会让重合处偏深。
                var group = isolated(document, new PDRectangle(media.width(), media.height()), COSName.DEVICERGB);
                // 同一个 Form 流可使用页面绘制接口，保留矢量、图案和可提取的文字。
                var form = new PDAppearanceStream(group.getCOSObject());
                try (var stream = new PDPageContentStream(document, form,
                        form.getCOSObject().createOutputStream(COSName.FLATE_DECODE))) {
                    new PdfCanvas(canvas, stream, group.getResources()).pictureLayers(media, new AffineTransform());
                }
                out.drawForm(group);
            } else {
                var placement = imageMatrix.createAffineTransform();
                if (rotation != null) placement.preConcatenate(rotation.createAffineTransform());
                canvas.pictureLayers(media, placement);
            }
            out.restoreGraphicsState();
        }
        if (paint.fillAlpha() < 1) out.restoreGraphicsState();
        if (clip) out.restoreGraphicsState();
        var edge = frame.border();
        var sides = frame.sides();
        if (sides != null) {
            // frame 使用自上向下的外框坐标，图片原点在左下。四边都画在图像外侧。
            PdfBorders.frame(out, y + h, x - sides.left().width(), -sides.top().width(),
                    x + w + sides.right().width(), h + sides.bottom().width(),
                    sides.top(), sides.right(), sides.bottom(), sides.left());
        } else if (frame.vectorBorder()) {
            var map = new AffineTransform(1, 0, 0, -1, x, y + h);
            paintBand(document, out, canvas, paint, edge, map.createTransformedShape(frame.borderBand(w, h)));
        } else if (edge.width() > 0) {
            out.setStrokingColor(new Color(Integer.parseInt(edge.color(), 16)));
            out.setLineWidth(edge.width());
            alpha(out, 1, paint.strokeAlpha());
            var pattern = paint.pattern(edge.width());
            if (pattern.length > 0) {
                out.setLineDashPattern(pattern, 0);
                // Word 的第一段从上边向右起笔。当前 PDF 路径则从下边起笔。
                out.transform(new Matrix(1, 0, 0, -1, 0, 2 * y + h));
            }
            // 图片描边在外侧。以图片填充的形状沿几何轮廓居中描边。
            frame(out, frame, x, y, w, h, frame.centered() ? 0 : edge.width() / 2);
            out.stroke();
        }
        out.restoreGraphicsState();
    }

    private static void frame(PDPageContentStream out, PictureFrame frame, float x, float y,
                              float w, float h, float offset) throws IOException {
        float width = w + offset * 2, height = h + offset * 2;
        if (frame.rectangle()) out.addRect(x - offset, y - offset, width, height);
        else rounded(out, x - offset, y - offset, width, height,
                frame.radiusX(w, h) + offset, frame.radiusY(w, h) + offset);
    }

    static void draw(PDDocument document, PDPageContentStream out, PdfCanvas canvas, Shape shape,
                     float x, float y, float w, float h) throws IOException {
        var path = shape.path();
        if (shape.shadow() != null || shape.glow() != null) shapeEffects(document, out, shape, x, y, w, h);
        if (path == null) paint(document, out, canvas, shape, null, x, y, w, h);
        else for (var c : path.contours()) paint(document, out, canvas, shape, c, x, y, w, h);
        if (path != null && !path.details().isEmpty()) {
            out.saveGraphicsState();
            out.transform(new Matrix(path.transform(x, y, w, h)));
            for (var layer : path.details()) vector(out, layer);
            out.restoreGraphicsState();
        }
    }

    static void alpha(PDPageContentStream out, float fill, float stroke) throws IOException {
        if (fill == 1 && stroke == 1) return;
        var state = new PDExtendedGraphicsState();
        if (fill < 1) state.setNonStrokingAlphaConstant(fill);
        if (stroke < 1) state.setStrokingAlphaConstant(stroke);
        out.setGraphicsStateParameters(state);
    }

    private static void paint(PDDocument document, PDPageContentStream out, PdfCanvas canvas,
                              Shape shape, ShapePath.Contour c, float x, float y, float w, float h) throws IOException {
        var path = shape.path();
        boolean interior = c == null || c.fill();
        boolean fill = interior && !shape.fill().isEmpty();
        boolean border = shape.strokeOutline() && (c == null || c.stroke());
        boolean evenOdd = c != null && c.outline().getPathIterator(null).getWindingRule() == PathIterator.WIND_EVEN_ODD;
        if (interior && shape.gradient() != null) {
            out.saveGraphicsState();
            path(out, path, c, x, y, w, h);
            if (evenOdd) out.clipEvenOdd();
            else out.clip();
            var gradient = c == null ? shape.gradient() : c.gradient(shape.gradient());
            gradient(document, out, gradient, x, y, w, h);
            out.restoreGraphicsState();
            fill = false;
        }
        boolean banded = border && path != null && (path.paint().banded() || path.paint().strokeGradient() != null);
        if (banded) border = false;
        if (fill || border) {
            out.saveGraphicsState();
            if (path != null) alpha(out, path.paint().fillAlpha(), path.paint().strokeAlpha());
            if (fill) {
                if (path != null && path.paint().fillTile() != null) out.setNonStrokingColor(canvas.pattern(path.paint().fillTile()));
                else out.setNonStrokingColor(color(c == null ? shape.fill() : c.color(shape.fill())));
            }
            if (border) {
                if (path != null && path.paint().strokeTile() != null) out.setStrokingColor(canvas.pattern(path.paint().strokeTile()));
                else out.setStrokingColor(color(shape.border().color()));
                setStroke(out, shape);
            }
            path(out, path, c, x, y, w, h);
            // 半透明线和点阵描边单独叠画。部分 PDF 阅读器合并填充和描边时会盖住点阵的内半边。
            if (fill && border && path != null && (path.paint().strokeAlpha() < 1 || path.paint().strokeTile() != null)) {
                if (evenOdd) out.fillEvenOdd();
                else out.fill();
                path(out, path, c, x, y, w, h);
                out.stroke();
            } else if (!fill) out.stroke();
            else if (border && evenOdd) out.fillAndStrokeEvenOdd();
            else if (border) out.fillAndStroke();
            else if (evenOdd) out.fillEvenOdd();
            else out.fill();
            out.restoreGraphicsState();
        }
        if (banded) {
            var transform = path.transform(x, y, w, h);
            var band = path.paint().banded()
                    ? transform.createTransformedShape(path.paint().band(shape, c.outline()))
                    : stroke(shape).createStrokedShape(transform.createTransformedShape(c.outline()));
            paintBand(document, out, canvas, path.paint(), shape.border(), band);
        }
    }

    private static void paintBand(PDDocument document, PDPageContentStream out, PdfCanvas canvas,
                                  DrawingPaint paint, Edge edge, java.awt.Shape band) throws IOException {
        var rect = band.getBounds2D();
        if (rect.isEmpty()) return;
        out.saveGraphicsState();
        append(out, band.getPathIterator(null));
        if (paint.strokeGradient() == null) {
            alpha(out, paint.strokeAlpha(), 1);
            if (paint.strokeTile() == null) out.setNonStrokingColor(color(edge.color()));
            else out.setNonStrokingColor(canvas.pattern(paint.strokeTile()));
            out.fill();
        } else {
            out.clip();
            gradient(document, out, paint.strokeGradient(), (float) rect.getX(), (float) rect.getY(),
                    (float) rect.getWidth(), (float) rect.getHeight());
        }
        out.restoreGraphicsState();
    }

    private static BasicStroke stroke(Shape shape) {
        float pen = shape.border().width();
        float[] lengths = shape.path() == null ? new float[0] : shape.path().paint().pattern(pen);
        return new BasicStroke(pen, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 8,
                lengths.length == 0 ? null : lengths, 0);
    }

    private static void setStroke(PDPageContentStream out, Shape shape) throws IOException {
        out.setLineWidth(shape.border().width());
        out.setMiterLimit(8);
        if (shape.path() != null) {
            var paint = shape.path().paint();
            float[] lengths = paint.pattern(shape.border().width());
            if (paint.roundDash()) {
                out.setLineCapStyle(BasicStroke.CAP_ROUND);
                // PDFium 会强行拉长零长度划段。给圆点留千分之一笔宽，从后续空隙扣回以保留节距。
                for (int i = 0; i < lengths.length; i += 2) {
                    if (lengths[i] != 0) continue;
                    lengths[i] = shape.border().width() / 1000;
                    lengths[i + 1] -= lengths[i];
                }
            }
            if (lengths.length > 0) out.setLineDashPattern(lengths, 0);
        }
    }

    private static void shapeEffects(PDDocument document, PDPageContentStream out, Shape shape,
                                    float x, float y, float w, float h) throws IOException {
        var path = ShapePath.shadowPath(shape);
        var paint = path.paint();
        float fillAlpha = shape.fill().isEmpty() ? 0 : paint.fillAlpha();
        if (shape.gradient() != null) {
            fillAlpha = 0;
            for (var stop : shape.gradient().stops()) fillAlpha = Math.max(fillAlpha, stop.opacity());
        }
        var fill = new Path2D.Float();
        var line = new Path2D.Float();
        for (var c : path.contours()) {
            if (c.fill() && fillAlpha > 0) fill.append(c.outline(), false);
            if (c.stroke() && shape.strokeOutline() && paint.strokeAlpha() > 0) {
                line.append(paint.banded() ? paint.band(shape, c.outline()) : c.outline(), false);
            }
        }
        boolean filled = fill.getCurrentPoint() != null, outlined = line.getCurrentPoint() != null;
        if (!filled && !outlined) return;
        var sh = shape.shadow();
        var map = path.transform(x, y, w, h);
        var bounds = path.inkBounds(shape);
        if (sh != null) map.concatenate(ShapePath.project(sh, bounds));
        // 外阴影先投影形状和光晕的合成轮廓，光晕本身仍贴合原图形。
        var halo = shape.glow();
        if (sh == null || halo != null || sh.blur() > 0 || filled && outlined) {
            var pen = outlined && !paint.banded() ? stroke(shape) : null;
            if (sh != null) PdfShadow.blurred(document, out, sh, map, bounds,
                    fill, fillAlpha, line, pen, paint.strokeAlpha(), halo);
            if (halo != null) PdfShadow.blurred(document, out, null, sh == null ? map : path.transform(x, y, w, h), bounds,
                    fill, fillAlpha, line, pen, paint.strokeAlpha(), halo);
            return;
        }
        out.saveGraphicsState();
        out.transform(new Matrix(map));
        append(out, (filled ? fill : line).getPathIterator(null));
        if (filled || paint.banded()) {
            alpha(out, (filled ? fillAlpha : paint.strokeAlpha()) * sh.opacity(), 1);
            out.setNonStrokingColor(color(sh.color()));
            out.fill();
        } else {
            out.setStrokingColor(color(sh.color()));
            setStroke(out, shape);
            alpha(out, 1, paint.strokeAlpha() * sh.opacity());
            out.stroke();
        }
        out.restoreGraphicsState();
    }

    private static void path(PDPageContentStream out, ShapePath path, ShapePath.Contour c,
                             float x, float y, float w, float h) throws IOException {
        if (c == null) out.addRect(x, y, w, h);
        else append(out, c.outline().getPathIterator(path.transform(x, y, w, h)));
    }

    static void gradient(PDDocument document, PDPageContentStream out, Gradient paint,
                                 float x, float y, float w, float h) throws IOException {
        if (paint.stops().stream().anyMatch(stop -> stop.opacity() < 1)) {
            mask(document, out, paint, x, y, w, h);
        }
        out.shadingFill(shading(document, paint, x, y, w, h, false));
    }

    // 从内向外近似高斯累积分布。四边共用同一透明度网格，保持源图片和描边可独立缩放。
    private static final List<Stop> EDGE_FADE = List.of(new Stop(0, "000000", 1),
            new Stop(.1f, "000000", .977f), new Stop(.3f, "000000", .841f), new Stop(.5f, "000000", .5f),
            new Stop(.7f, "000000", .159f), new Stop(.9f, "000000", .023f), new Stop(1, "000000", 0));

    private static PDTransparencyGroup isolated(PDDocument document, PDRectangle bounds, COSName colorSpace) {
        var group = new PDTransparencyGroup(document);
        group.setBBox(bounds);
        group.setResources(new PDResources());
        var attrs = new COSDictionary();
        attrs.setItem(COSName.S, COSName.TRANSPARENCY);
        attrs.setItem(COSName.CS, colorSpace);
        attrs.setBoolean(COSName.I, true);
        group.getCOSObject().setItem(COSName.GROUP, attrs);
        return group;
    }

    private static void mask(PDDocument document, PDPageContentStream out, Gradient paint,
                             float x, float y, float w, float h) throws IOException {
        var group = isolated(document, new PDRectangle(x, y, w, h), COSName.DEVICEGRAY);
        try (var stream = new PDFormContentStream(group)) {
            stream.shadingFill(shading(document, paint, x, y, w, h, true));
        }
        var mask = new COSDictionary();
        mask.setItem(COSName.S, COSName.LUMINOSITY);
        mask.setItem(COSName.G, group);
        var state = new PDExtendedGraphicsState();
        state.getCOSObject().setItem(COSName.SMASK, mask);
        out.setGraphicsStateParameters(state);
    }

    // 每行沿等色矩形走一圈，重复起点以闭合。一个连续网格避免四块分别裁剪时对角线上出现白缝。
    private static PDShadingType5 rectangular(PDDocument document, Gradient fill,
                                              float x, float y, float w, float h, boolean mask) throws IOException {
        var stream = document.getDocument().createCOSStream();
        var mesh = new PDShadingType5(stream);
        mesh.setShadingType(5);
        mesh.setVerticesPerRow(5);
        mesh.setBitsPerComponent(8);
        mesh.setBitsPerCoordinate(16);
        mesh.setColorSpace(mask ? PDDeviceGray.INSTANCE : PDDeviceRGB.INSTANCE);
        mesh.setDecodeValues(mask ? array(x, x + w, y, y + h, 0, 1) : array(x, x + w, y, y + h, 0, 1, 0, 1, 0, 1));
        try (var data = new DataOutputStream(stream.createOutputStream(COSName.FLATE_DECODE))) {
            var rect = fill.focusRect();
            for (int i = -1; i < fill.stops().size(); i++) {
                // 首行收缩到同一点，焦点有面积时用起始色填满中间。
                var stop = fill.stops().get(Math.max(i, 0));
                int rgb = Integer.parseInt(stop.color(), 16);
                float scale = 65535 * (1 - stop.position());
                int left = Math.round(rect.left() * scale), top = 65535 - Math.round(rect.top() * scale);
                int right = 65535 - Math.round(rect.right() * scale), bottom = Math.round(rect.bottom() * scale);
                if (i < 0 && (left == right || top == bottom)) continue;
                if (i < 0) {
                    right = left;
                    bottom = top;
                }
                for (int j = 0; j < 5; j++) {
                    data.writeShort(j == 1 || j == 2 ? right : left);
                    data.writeShort(j == 2 || j == 3 ? bottom : top);
                    if (mask) data.writeByte(Math.round(stop.opacity() * 255));
                    else {
                        data.writeByte(rgb >>> 16);
                        data.writeByte(rgb >>> 8);
                        data.writeByte(rgb);
                    }
                }
            }
        }
        return mesh;
    }

    private static PDShading shading(PDDocument document, Gradient fill, float x, float y, float w, float h,
                                     boolean mask) throws IOException {
        if (fill.focusRect() != null) return rectangular(document, fill, x, y, w, h, mask);
        float cx = x + w / 2, cy = y + h / 2;
        PDShadingType2 paint;
        if (fill.focus() == null) {
            var span = fill.span(w, h);
            float dx = span.x(), dy = -span.y();
            paint = new PDShadingType2(new COSDictionary());
            paint.setShadingType(2);
            paint.setCoords(array(cx - dx, cy - dy, cx + dx, cy + dy));
        } else {
            paint = new PDShadingType3(new COSDictionary());
            paint.setShadingType(3);
            float fx = x + fill.focus().x() * w, fy = y + (1 - fill.focus().y()) * h;
            paint.setCoords(array(fx, fy, 0, cx, cy, fill.radius(w, h)));
        }
        paint.setColorSpace(mask ? PDDeviceGray.INSTANCE : PDDeviceRGB.INSTANCE);
        var functions = new COSArray();
        var bounds = new COSArray();
        var encode = new COSArray();
        var steps = fill.stops();
        for (int i = 1; i < steps.size(); i++) {
            var part = new COSDictionary();
            part.setInt(COSName.FUNCTION_TYPE, 2);
            part.setItem(COSName.DOMAIN, array(0, 1));
            var start = steps.get(i - 1);
            var end = steps.get(i);
            part.setItem(COSName.C0, mask ? array(start.opacity()) : rgb(start.color()));
            part.setItem(COSName.C1, mask ? array(end.opacity()) : rgb(end.color()));
            part.setInt(COSName.N, 1);
            functions.add(part);
            if (i < steps.size() - 1) bounds.add(new COSFloat(steps.get(i).position()));
            encode.add(COSInteger.ZERO);
            encode.add(COSInteger.ONE);
        }
        var joined = new COSDictionary();
        joined.setInt(COSName.FUNCTION_TYPE, 3);
        joined.setItem(COSName.DOMAIN, array(0, 1));
        joined.setItem(COSName.FUNCTIONS, functions);
        joined.setItem(COSName.BOUNDS, bounds);
        joined.setItem(COSName.ENCODE, encode);
        paint.getCOSObject().setItem(COSName.FUNCTION, joined);
        return paint;
    }

    private static COSArray rgb(String hex) {
        return array(new Color(Integer.parseInt(hex, 16)).getRGBColorComponents(null));
    }

    private static COSArray array(float... values) {
        var result = new COSArray();
        result.setFloatArray(values);
        return result;
    }

    private static void rounded(PDPageContentStream out, float x, float y, float w, float h,
                                float rx, float ry) throws IOException {
        float dx = rx * .55228475f;
        float dy = ry * .55228475f;
        float r = x + w, t = y + h;
        out.moveTo(x + rx, y);
        out.lineTo(r - rx, y);
        out.curveTo(r - rx + dx, y, r, y + ry - dy, r, y + ry);
        out.lineTo(r, t - ry);
        out.curveTo(r, t - ry + dy, r - rx + dx, t, r - rx, t);
        out.lineTo(x + rx, t);
        out.curveTo(x + rx - dx, t, x, t - ry + dy, x, t - ry);
        out.lineTo(x, y + ry);
        out.curveTo(x, y + ry - dy, x + rx - dx, y, x + rx, y);
        out.closePath();
    }

    static void boxShadow(PDPageContentStream out, Shadow shadow, float x, float y,
                       float width, float height) throws IOException {
        // 用嵌套路径积分高斯分布。每层先扣除外层已经累积的不透明度。
        x += shadow.left(width);
        y += height - shadow.top(height);
        width *= Math.abs(shadow.scaleX());
        height *= Math.abs(shadow.scaleY());
        y -= height;
        int steps = shadow.blur() == 0 ? 1 : 24;
        double sum = 0;
        for (int i = 0; i < steps; i++) sum += weight(i, steps);
        out.saveGraphicsState();
        out.setNonStrokingColor(new Color(Integer.parseInt(shadow.color(), 16)));
        double remaining = sum;
        for (int i = 0; i < steps; i++) {
            float pad = shadow.blur() * (1 - (2 * i + 1f) / steps);
            float w = width + pad * 2, h = height + pad * 2;
            if (w <= 0 || h <= 0) break;
            double layer = weight(i, steps) * shadow.opacity();
            var state = new PDExtendedGraphicsState();
            state.setNonStrokingAlphaConstant((float) Math.min(1, layer / remaining));
            remaining -= layer;
            out.setGraphicsStateParameters(state);
            float radius = Numbers.clamp(pad * 1.5f, 0, Math.min(w, h) / 2);
            rounded(out, x - pad, y - pad, w, h, radius, radius);
            out.fill();
        }
        out.restoreGraphicsState();
    }

    private static double weight(int step, int steps) {
        double u = 1 - (2 * step + 1d) / steps;
        return Math.exp(-4.5 * u * u);
    }
}

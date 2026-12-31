package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.drawing.effects.TextOutline;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.model.text.TextStyle;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType3Font;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.util.Matrix;

import java.awt.Color;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.GeneralPath;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.io.IOException;

/** 文字坐标系内的效果层。正文仍由 PDF 字体绘制，反射和阴影不引入额外的可提取文字。 */
final class PdfTextEffects {
    private final PDDocument document;
    private final TextEffects fx;
    private final GeneralPath ink;
    private final PdfTextLayers.Layer face;
    private final Fill fill;
    private final boolean pathFill, afterStroke;
    private final RenderingMode mode;

    PdfTextEffects(PDDocument document, PDPageContentStream out, PdfFonts fonts, PdfFonts.Glyph glyph,
                   String text, TextStyle style, float spacing, float width, TextEffects fx) throws IOException {
        this.document = document;
        this.fx = fx;
        var line = fx.edge();
        boolean type3 = glyph.font() instanceof PDType3Font;
        boolean detail = fx.relief() != null || fx.innerShadow();
        boolean complex = line != null && (type3 || detail || fx.gradient() != null || line.patterned() || line.opacity() < 1);
        ink = fx.glow() != null || fx.shadow() != null || fx.reflection() != null || detail || complex || fx.gradient() != null
                ? outline(fonts, glyph, text, style, spacing) : null;
        boolean visible = ink != null && !ink.getBounds2D().isEmpty();
        var scene = fx.scene();
        float ascent = glyph.ascent() * style.fontSize(), descent = glyph.descent() * style.fontSize();
        fill = fx.gradient() == null ? null : fill(ink, fx.gradient(), width, style.fontSize(), ascent, descent);
        face = visible ? PdfTextLayers.draw(document, out, ink, fx, style, glyph, width) : null;
        if (visible && scene != null && (scene.dx() != 0 || scene.dy() != 0) && fx.opacity() > 0) {
            extrusion(document, out, ink, scene, fx);
        }
        pathFill = type3 && visible && fx.gradient() != null && width > 0;
        // 正视的不透明斜面应覆盖立体轮廓内半边。普通文字描边仍按原顺序绘制。
        boolean under = visible && fx.beveled() && scene == null && fx.relief().contour() != null
                && fx.outline() == null && fx.gradient() == null && fx.opacity() == 1;
        if (under) {
            out.saveGraphicsState();
            stroke(out, line);
            out.restoreGraphicsState();
        }
        afterStroke = complex && visible && !under;
        boolean stroke = line != null && !afterStroke && !under;
        if (stroke) {
            out.setStrokingColor(new Color(Integer.parseInt(line.color(), 16)));
            out.setLineWidth(line.width());
            out.setLineJoinStyle(1);
        }
        // 渐变使用 PDF 自身的文字裁剪，描边在填充之后画，不遮挡后续的普通文字。
        if (pathFill) mode = RenderingMode.NEITHER;
        else if (fx.opacity() == 0) mode = stroke ? RenderingMode.STROKE : RenderingMode.NEITHER;
        else if (fx.gradient() != null && !type3 && width > 0) {
            mode = RenderingMode.NEITHER_CLIP;
        } else mode = stroke || glyph.simulateBold() ? RenderingMode.FILL_STROKE : RenderingMode.FILL;
        if (mode.isClip() || afterStroke || pathFill || face != null) out.saveGraphicsState();
        // Type 3 忽略 Tr。文字只写一次，由同一字形路径承担可见的渐变填充。
        if (pathFill) alpha(out, 0, 0);
        else alpha(out, fx.opacity(), stroke ? line.opacity() : fx.opacity());
    }

    // 字形的各段轮廓扫过背面投影。所有侧面同向填充，交叠处不会抵消或重复叠加透明度。
    private static void extrusion(PDDocument document, PDPageContentStream out, GeneralPath ink,
                                  TextEffects.Scene view, TextEffects fx) throws IOException {
        float dx = view.dx(), dy = view.dy();
        var it = ink.getPathIterator(null, .05);
        var p = new float[6];
        float startX = 0, startY = 0, x = 0, y = 0;
        var wall = new GeneralPath();
        while (!it.isDone()) {
            int op = it.currentSegment(p);
            if (op == PathIterator.SEG_MOVETO) {
                startX = p[0];
                startY = p[1];
            } else {
                if (op == PathIterator.SEG_CLOSE) {
                    p[0] = startX;
                    p[1] = startY;
                }
                boolean forward = (p[0] - x) * dy > (p[1] - y) * dx;
                wall.moveTo(x, y);
                wall.lineTo(forward ? p[0] : x + dx, forward ? p[1] : y + dy);
                wall.lineTo(p[0] + dx, p[1] + dy);
                wall.lineTo(forward ? x + dx : p[0], forward ? y + dy : p[1]);
                wall.closePath();
            }
            x = p[0];
            y = p[1];
            it.next();
        }
        if (fx.relief().contour() != null) {
            out.saveGraphicsState();
            out.transform(Matrix.getTranslateInstance(dx, dy));
            stroke(document, out, ink, fx.relief().contour());
            out.restoreGraphicsState();
        }
        out.saveGraphicsState();
        alpha(out, fx.opacity(), fx.opacity());
        out.setNonStrokingColor(new Color(Integer.parseInt(view.side(), 16)));
        PdfShapes.append(out, wall.getPathIterator(null));
        out.fill();
        out.restoreGraphicsState();
    }

    RenderingMode mode() { return mode; }

    private static void alpha(PDPageContentStream out, float fill, float stroke) throws IOException {
        if (fill == 1 && stroke == 1) return;
        var state = new PDExtendedGraphicsState();
        state.setNonStrokingAlphaConstant(fill);
        state.setStrokingAlphaConstant(stroke);
        out.setGraphicsStateParameters(state);
    }

    void finish(PDPageContentStream out) throws IOException {
        if (pathFill) {
            out.restoreGraphicsState();
            out.saveGraphicsState();
            PdfShapes.append(out, ink.getPathIterator(null, .025));
            out.clip();
        }
        if (mode.isClip() || pathFill) {
            var bounds = fill.bounds();
            PdfShapes.gradient(document, out, fill.paint(), bounds.x, bounds.y, bounds.width, bounds.height);
        }
        if (mode.isClip() || pathFill || afterStroke || face != null) out.restoreGraphicsState();
        // 斜面只对字形内部的原描边着色，外侧立体轮廓在受光层之后绘制。
        if (afterStroke && fx.beveled() && fx.outline() != null) {
            out.saveGraphicsState();
            PdfShapes.append(out, ink.getPathIterator(null, .025));
            out.clip();
            stroke(out, fx.outline());
            out.restoreGraphicsState();
        }
        if (face != null) face.draw(document, out);
        if (afterStroke && (!fx.beveled() || fx.relief().contour() != null)) stroke(out, fx.edge());
    }

    private void stroke(PDPageContentStream out, TextEffects.Pen pen) throws IOException {
        stroke(document, out, ink, pen);
    }

    private static void stroke(PDDocument document, PDPageContentStream out, GeneralPath ink,
                               TextEffects.Pen pen) throws IOException {
        float w = pen.width();
        alpha(out, pen.opacity(), pen.opacity());
        if (!pen.patterned()) {
            out.setStrokingColor(new Color(Integer.parseInt(pen.color(), 16)));
            out.setLineJoinStyle(1);
            out.setLineWidth(w);
            PdfShapes.append(out, ink.getPathIterator(null, .025));
            out.stroke();
            return;
        }
        var band = TextOutline.border(ink, pen);
        PdfShapes.append(out, band.getPathIterator(null, .025));
        out.clip();
        var bounds = band.getBounds2D();
        float x = (float) bounds.getX(), y = (float) bounds.getY();
        float bw = (float) bounds.getWidth(), bh = (float) bounds.getHeight();
        if (pen.gradient() != null) PdfShapes.gradient(document, out, pen.gradient(), x, y, bw, bh);
        else {
            out.setNonStrokingColor(new Color(Integer.parseInt(pen.color(), 16)));
            out.addRect(x, y, bw, bh);
            out.fill();
        }
    }

    static void warp(PDDocument document, PDPageContentStream out, PdfWarp.Row row, Rectangle2D bounds)
            throws IOException {
        float advance = 0, ascent = 0, descent = 0;
        for (var part : row.parts()) {
            var style = part.style();
            ascent = Math.max(ascent, part.font().ascent() * style.fontSize());
            descent = Math.max(descent, part.font().descent() * style.fontSize());
            var fx = part.effects();
            var path = part.path();
            advance += part.advance();
            // Word 的透明艺术字仍可复制，没有字面和轮廓时也没有发光或阴影的遮罩。
            if (path.getBounds2D().isEmpty() || fx != null && fx.opacity() == 0 && fx.edge() == null) continue;
            out.saveGraphicsState();
            var face = fx == null ? null : PdfTextLayers.draw(document, out, path, fx, style, bounds);
            if (fx == null || fx.opacity() > 0) {
                out.saveGraphicsState();
                PdfShapes.append(out, path.getPathIterator(null));
                if (fx != null) alpha(out, fx.opacity(), fx.opacity());
                if (fx != null && fx.gradient() != null) {
                    out.clip();
                    var fill = path.getBounds2D();
                    PdfShapes.gradient(document, out, fx.gradient(), (float) fill.getX(), (float) fill.getY(),
                            (float) fill.getWidth(), (float) fill.getHeight());
                } else {
                    out.setNonStrokingColor(new Color(Integer.parseInt(part.color(), 16)));
                    out.fill();
                }
                out.restoreGraphicsState();
            }
            if (face != null) face.draw(document, out);
            if (fx != null && fx.edge() != null) stroke(document, out, path, fx.edge());
            out.restoreGraphicsState();
        }
        // 任意变形不能用 PDF 的 2×3 文字矩阵表达。路径可见，原文在相同区域仅写入一次。
        if (advance <= 0 || ascent + descent <= 0) return;
        var b = row.bounds();
        float scale = (float) b.getWidth() / advance;
        // 同行共享一个基线。首字可能很小，选区的上下界要容纳后面的不同字体和字号。
        float sy = (float) b.getHeight() / (ascent + descent);
        float baseline = (float) b.getY() + sy * descent;
        out.saveGraphicsState();
        alpha(out, 0, 0);
        out.beginText();
        out.setCharacterSpacing(0);
        out.setRenderingMode(RenderingMode.NEITHER);
        out.setTextMatrix(new org.apache.pdfbox.util.Matrix(scale, 0, 0, sy, (float) b.getX(), baseline));
        // 字面颜色或特效不同仍可能使用同一个字体。一次写入，避免 PDF 阅读器重排相邻字串。
        for (int index = 0; index < row.parts().size();) {
            var part = row.parts().get(index++);
            var text = new StringBuilder(part.text());
            while (index < row.parts().size()) {
                var next = row.parts().get(index);
                if (part.font().font() != next.font().font() || part.style().fontSize() != next.style().fontSize()) break;
                text.append(next.text());
                index++;
            }
            out.setFont(OutlineSubset.outputFont(document, part.font().font()), part.style().fontSize());
            out.showText(text.toString());
        }
        out.endText();
        out.restoreGraphicsState();
    }

    // 使用与颜色相同的渐变坐标生成灰度软蒙版，保留字形后的原背景和文字选择范围。
    // 使用排版时实际选中的字体、字形和前进宽度，避免系统字体替代造成重影。
    static GeneralPath outline(PdfFonts fonts, PdfFonts.Glyph first, String text, TextStyle style,
                                       float spacing) throws IOException {
        var source = first.source();
        if (first.font() instanceof PDType3Font font) {
            return OutlineSubset.textPath(font, source, text, style.fontSize(), spacing);
        }
        var glyphs = source.getGlyph();
        if (glyphs == null) return null;
        double scale = style.fontSize() / (double) source.getUnitsPerEm();
        var path = new GeneralPath();
        double x = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            var glyph = fonts.find(cp, style);
            if (glyph == null || glyph.font() != first.font()) return null;
            var data = glyphs.getGlyph(glyph.id());
            if (data != null) {
                path.append(data.getPath().getPathIterator(new AffineTransform(scale, 0, 0, scale, x, 0)), false);
            }
            x += (glyph.em() - glyph.boldAdvance()) * style.fontSize() + spacing;
            i += Character.charCount(cp);
        }
        return path;
    }

    record Fill(Gradient paint, Rectangle2D.Float bounds) {}

    static Fill fill(Shape ink, Gradient paint, float width, float size, float ascent, float descent) {
        // Word 的文字圆形渐变从行框内指定的焦点扩展到最远角。焦点可在字面之外。
        if (paint != null && paint.focus() != null && width > 0 && ascent + descent > 0) {
            float u = paint.focus().x(), v = paint.focus().y(), height = ascent + descent;
            float dx = width * Math.max(u, 1 - u), dy = height * Math.max(v, 1 - v);
            float x = u * width - dx, y = ascent - v * height - dy;
            var centered = new Gradient(0, new Model.Point(.5f, .5f), paint.stops());
            return new Fill(centered, new Rectangle2D.Float(x, y, 2 * dx, 2 * dy));
        }
        var bounds = new Rectangle2D.Float(0, -size * .2f, width, size);
        if (ink != null) bounds.add(ink.getBounds2D()); // 避免截掉重音、下伸笔画和斜体字边。
        return new Fill(paint, bounds);
    }
}

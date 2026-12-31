package org.docplum.docx.internal.model;

import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.PictureLayer;
import org.docplum.docx.internal.model.text.ParagraphStyle.LineLimits;
import org.docplum.docx.internal.model.text.TextStyle;

import java.awt.Font;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.docplum.docx.internal.drawing.metafile.MetafileFonts.CONTEXT;
import static org.docplum.docx.internal.drawing.metafile.MetafileFonts.MIDDLE;
import static org.docplum.docx.internal.drawing.metafile.MetafileFonts.font;

/** 保存每条文字记录的基准点。知道输出字体后再测量并裁掉不可见的部分。 */
public record EmfText(String value, TextStyle style, float scaleX, float x, float originY, boolean fromTop, int align,
                      Rectangle2D clip, float[] advances, float labelWidth, boolean upward) implements PictureLayer {
    @Override public <C, E extends Exception> void accept(PictureLayer.Visitor<C, E> visitor, C context) throws E {
        visitor.visit(this, context);
    }

    public EmfText(String value, TextStyle style, float scaleX, float x, float originY, boolean fromTop, int align,
                   Rectangle2D clip, float[] advances, float labelWidth) {
        this(value, style, scaleX, x, originY, fromTop, align, clip, advances, labelWidth, false);
    }

    public void crop(List<PictureLayer> out, Rectangle2D bounds, AffineTransform map) {
        if (upward) {
            var local = AffineTransform.getQuadrantRotateInstance(1);
            bounds = local.createTransformedShape(bounds).getBounds2D();
            local.concatenate(map);
            local.quadrantRotate(-1);
            map = local;
        }
        var visible = clip == null ? bounds : clip.createIntersection(bounds);
        if (visible.isEmpty()) return;
        float[] scaled = advances == null ? null : advances.clone();
        if (scaled != null) for (int i = 0; i < scaled.length; i++) scaled[i] *= (float) map.getScaleX();
        out.add(new EmfText(value, style.scaled((float) map.getScaleY()),
                (float) (scaleX * map.getScaleX() / map.getScaleY()),
                (float) (x * map.getScaleX() + map.getTranslateX()),
                (float) (originY * map.getScaleY() + map.getTranslateY()), fromTop, align,
                map.createTransformedShape(visible).getBounds2D(), scaled, labelWidth * (float) map.getScaleX(), upward));
    }

    public interface Metrics {
        void positions(String value, TextStyle style, float scaleX, float[] at) throws IOException;
        float ascent(int first, TextStyle style) throws IOException;
        Shape outline(String text, TextStyle style) throws IOException;
    }

    // 先测量输出字体的自然宽度，再校正原图中指定的间距和基准点。
    private float[] positions(Metrics fonts) throws IOException {
        int count = value.length();
        float[] at = new float[count + 1];
        if (fonts == null) {
            var glyphs = font(style).layoutGlyphVector(CONTEXT, value.toCharArray(), 0, count, Font.LAYOUT_LEFT_TO_RIGHT);
            for (int i = 0; i < glyphs.getNumGlyphs(); i++) {
                at[glyphs.getGlyphCharIndex(i)] = (float) glyphs.getGlyphPosition(i).getX() * scaleX;
            }
            at[count] = (float) glyphs.getGlyphPosition(glyphs.getNumGlyphs()).getX() * scaleX;
        } else {
            fonts.positions(value, style, scaleX, at);
        }
        if (advances != null) {
            // 开括号的空白在左侧，中点的空白在两侧。缩小字距时先让出空白，避免字形压到下一个字。
            float last = 0, pen = 0;
            for (int i = 0; i < count; i++) {
                float natural = at[i + 1] - last;
                last = at[i + 1];
                char c = value.charAt(i);
                float advance = i < advances.length ? advances[i] : natural;
                float gap = Math.max(0, natural - advance);
                at[i] = pen;
                if (LineLimits.OPEN.indexOf(c) >= 0) at[i] -= gap;
                if (MIDDLE.indexOf(c) >= 0) at[i] -= gap / 2;
                pen += advance;
            }
            at[count] = pen;
        }
        float start = x - (align == 6 ? at[count] / 2 : align == 2 ? at[count] : 0);
        for (int i = 0; i <= count; i++) at[i] += start;
        return at;
    }

    public interface Sink<T> { void draw(T item) throws IOException; }

    public record Run(String value, TextStyle style, float scaleX, float baseline, float[] origins, boolean explicit) {
        Run range(int start, int end) {
            if (start == 0 && end == value.length()) return this;
            return new Run(value.substring(start, end), style, scaleX, baseline,
                    Arrays.copyOfRange(origins, start, end + 1), explicit);
        }

        public void shadow(java.awt.Graphics2D g) {
            var old = g.getTransform();
            g.scale(scaleX, 1);
            g.setFont(font(style));
            for (int i = 0; i < value.length();) {
                int end = i + Character.charCount(value.codePointAt(i));
                g.drawString(value.substring(i, end), origins[i] / scaleX, baseline);
                i = end;
            }
            g.setTransform(old);
        }
    }

    // 完整保留的字符仍按文字输出。仅切口穿过的字转成轮廓，不携带切掉的字符串。
    private void clippedGlyphs(java.awt.font.GlyphVector glyphs, float left, float baseline,
                               double scale, Sink<Figure> shape) throws IOException {
        var transform = AffineTransform.getTranslateInstance(left, baseline);
        transform.scale(scale, 1);
        var path = new Path2D.Float();
        path.append(glyphs.getOutline().getPathIterator(transform, .05), false);
        var visible = PictureRegion.trim(path, clip);
        if (visible != null) shape.draw(new Figure(visible, style.color(), "", 0));
    }

    // 只在原图完整容纳而替代字体会被截断时收窄。按绘制轮廓的字体计算比例，
    // 保留原图裁剪范围，避免斜体末字的笔画越过步进终点。
    private boolean cutsLabel() {
        return x < clip.getMinX() - .001 || x + labelWidth > clip.getMaxX() + .001;
    }

    private boolean fitLabel(float[] origins, float baseline, Sink<Figure> shape) throws IOException {
        if (clip == null || labelWidth <= 0 || cutsLabel()) return false;
        int end = value.stripTrailing().length();
        boolean tooWide = origins[end] > clip.getMaxX() + .001;
        if (!tooWide && baseline - style.size() >= clip.getMinY() && baseline + .25f * style.size() <= clip.getMaxY())
            return false;
        var glyphs = font(style).layoutGlyphVector(CONTEXT, value.toCharArray(), 0, end, Font.LAYOUT_LEFT_TO_RIGHT);
        double width = glyphs.getGlyphPosition(glyphs.getNumGlyphs()).getX();
        if (width <= 0 || !tooWide && x + width * scaleX <= clip.getMaxX() + .001) return false;
        clippedGlyphs(glyphs, x, baseline, Math.min(scaleX, labelWidth / width), shape);
        return true;
    }

    // 字格的下沿可能在图例外，笔画仍完全在内。只在 PDF 能用实际字形确认时保留文字。
    private Shape measuredInk(Metrics fonts, float left, float baseline, int index, int next) throws IOException {
        if (fonts == null || style.underline() || style.strike()) return null;
        var path = fonts.outline(value.substring(index, next), style);
        if (path == null) return null;
        return new AffineTransform(scaleX, 0, 0, -1, left, baseline).createTransformedShape(path);
    }

    public void draw(Metrics fonts, Sink<Run> text, Sink<Figure> shape) throws IOException {
        float[] origins = positions(fonts);
        // 按实际选中的字体取升部，裁剪和绘制共用同一条基线。
        float baseline = originY;
        if (fromTop) {
            baseline += fonts == null ? font(style).getLineMetrics(value, CONTEXT).getAscent()
                    : fonts.ascent(value.codePointAt(0), style);
        }
        if (upward && labelWidth > 0 && clip != null
                && !clip.contains(x, baseline - style.size(), labelWidth, 1.25f * style.size())) {
            // 裁剪穿过原轴标题时只保留可见轮廓，不能导出少了几位数字的刻度或不可见的单位。
            var glyphs = font(style).layoutGlyphVector(CONTEXT, value.toCharArray(), 0, value.length(),
                    Font.LAYOUT_LEFT_TO_RIGHT);
            double width = glyphs.getGlyphPosition(glyphs.getNumGlyphs()).getX();
            if (width > 0) clippedGlyphs(glyphs, x, baseline, labelWidth / width, shape);
            return;
        }
        if ((upward || value.length() == 1) && labelWidth > 0 && origins[value.length()] > origins[0]) {
            float scale = scaleX * labelWidth / (origins[value.length()] - origins[0]);
            if (Float.isFinite(scale) && scale > 0) {
                new EmfText(value, style, scale, x, originY, fromTop, align, clip, null, 0, upward).draw(fonts, text, shape);
                return;
            }
        }
        if (fitLabel(origins, baseline, shape)) return;
        var run = new Run(value, style, scaleX, baseline, origins, advances != null);
        if (clip == null) {
            text.draw(run);
            return;
        }
        // 有原始步进、且横向被裁过的数值可能少掉若干位。保留笔画，避免复制出错误量级。
        boolean cutNumber = fonts != null && labelWidth > 0 && cutsLabel()
                && value.chars().anyMatch(Character::isDigit) && value.chars().noneMatch(Character::isLetter);
        int start = 0;
        for (int i = 0; i < value.length();) {
            int next = i + Character.charCount(value.codePointAt(i));
            float left = Math.min(origins[i], origins[next]);
            float width = Math.max(.001f, Math.abs(origins[next] - origins[i]));
            if (advances != null && !Character.isWhitespace(value.charAt(i))) {
                // 步进可能小于字本身的宽度。裁剪仍要覆盖当前字，不能把切掉的文字写入输出。
                width = Math.max(width, style.size() * scaleX);
            }
            var bounds = new Rectangle2D.Float(left, baseline - style.size(), width, 1.25f * style.size());
            if (cutNumber || !clip.contains(bounds)) {
                boolean overlap = clip.intersects(bounds);
                var ink = overlap ? measuredInk(fonts, origins[i], baseline, i, next) : null;
                if (!cutNumber && ink != null && clip.contains(ink.getBounds2D())) {
                    i = next;
                    continue;
                }
                if (start < i) text.draw(run.range(start, i));
                start = next;
                if (ink != null) {
                    var visible = PictureRegion.trim(ink, clip);
                    if (visible != null) shape.draw(new Figure(visible, style.color(), "", 0));
                } else if (overlap) {
                    var glyph = font(style).createGlyphVector(CONTEXT, value.substring(i, next));
                    clippedGlyphs(glyph, origins[i], baseline, scaleX, shape);
                }
            }
            i = next;
        }
        if (start < value.length()) text.draw(run.range(start, value.length()));
    }
}

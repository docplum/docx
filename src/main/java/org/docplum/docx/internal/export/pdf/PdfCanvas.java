package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.internal.drawing.image.PictureEffects;
import org.docplum.docx.internal.layout.floating.AnchorPosition;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.model.Chart;
import org.docplum.docx.internal.model.EmfText;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.Model.BitmapLayer;
import org.docplum.docx.internal.model.Model.BookmarkNames;
import org.docplum.docx.internal.model.Model.CheckBox;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.HorizontalRule;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.PictureLayer;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Model.PrivateSymbol;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.Model.WordArt;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.LineNumbers;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Emphasis;
import org.docplum.docx.internal.typography.font.FontIndex;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDPatternContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.color.PDColor;
import org.apache.pdfbox.pdmodel.graphics.color.PDPattern;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.graphics.pattern.PDTilingPattern;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination;
import org.apache.pdfbox.util.Matrix;

import java.awt.Color;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.docplum.docx.internal.model.PageUnits.nearestDot;

/** 布局统一从左上角向下计算，到这里才转换为 PDF 坐标。 */
final class PdfCanvas implements Closeable, PictureLayer.Visitor<AffineTransform, IOException> {

    static final class Resources {
        final PDDocument document;
        private final Map<Media, PDImageXObject> images = new HashMap<>();
        private final PictureEffects.Output pictures;
        private final PdfJpeg jpeg = new PdfJpeg();
        private record GlyphImage(PDImageXObject image, float left, float bottom, int ppem, boolean outline) {}
        private final Map<PdfFonts.Glyph, GlyphImage> glyphImages = new HashMap<>();
        private final Map<PdfShadow.Key, PdfShadow> shadows = new HashMap<>();
        private final Map<String, PDPageXYZDestination> anchors = new HashMap<>();
        private final Map<PDAnnotationLink, String> links = new HashMap<>();

        private final BookmarkNames names;
        private final DocxDocument.MissingSymbol missingSymbol;
        private final Set<String> warnings;
        final PdfFonts fonts;
        final PdfForms forms;
        private LineNumbers lastNumbers;
        private int lineNumber;

        Resources(PDDocument document, PdfFonts fonts, List<FontIndex.Source> paths, BookmarkNames names,
                  DocxDocument.MissingSymbol missingSymbol, Set<String> warnings) {
            this.pictures = new PictureEffects.Output(paths, warnings);
            this.fonts = fonts;
            this.document = document;
            this.names = names;
            this.missingSymbol = missingSymbol;
            this.warnings = warnings;
            this.forms = new PdfForms(this);
        }

        // 正文和图表共用占位轮廓，外部已设置文字的填充色与局部坐标。
        private static Rectangle2D.Float symbolInk(float size) {
            return new Rectangle2D.Float((PrivateSymbol.ADVANCE - PrivateSymbol.WIDTH) * size / 2, 0,
                    PrivateSymbol.WIDTH * size, PrivateSymbol.HEIGHT * size);
        }

        void missingSymbol(PDPageContentStream out, int cp, TextStyle style, Matrix matrix) throws IOException {
            var symbol = PrivateSymbol.of(style, cp);
            warnings.add(symbol.warning(missingSymbol));
            if (missingSymbol == DocxDocument.MissingSymbol.BOX) {
                float size = style.fontSize();
                out.saveGraphicsState();
                out.transform(matrix);
                // 填充环形轮廓，避免阅读器按最细一像素加粗矩形的描边。
                var ink = symbolInk(size);
                float edge = PrivateSymbol.BORDER * size;
                out.addRect(ink.x, 0, ink.width, ink.height);
                out.addRect(ink.x + edge, edge, ink.width - 2 * edge, ink.height - 2 * edge);
                out.fillEvenOdd();
                out.restoreGraphicsState();
            }
        }

        // 保留可搜索的文字。只有字形本身带位图且未要求叠加轮廓时才隐藏文字轮廓。
        boolean drawBitmapGlyph(PDPageContentStream out, PdfFonts.Glyph glyph, Matrix matrix, float size)
                throws IOException {
            if (glyph.sbix() == null) return false;
            var image = glyphImages.get(glyph);
            if (image == null && !glyphImages.containsKey(glyph)) {
                var font = glyph.source();
                var bitmap = glyph.sbix().read(glyph.id(), font.getNumberOfGlyphs());
                if (bitmap != null) {
                    var table = font.getGlyph();
                    var data = table == null ? null : table.getGlyph(glyph.id());
                    float left = (float) bitmap.x() / bitmap.ppem(), bottom = (float) bitmap.y() / bitmap.ppem();
                    if (data != null && data.getNumberOfContours() != 0) {
                        left += (float) data.getXMinimum() / font.getUnitsPerEm();
                        bottom += (float) data.getYMinimum() / font.getUnitsPerEm();
                    }
                    image = new GlyphImage(LosslessFactory.createFromImage(document, bitmap.image()),
                            left, bottom, bitmap.ppem(), bitmap.drawOutline());
                }
                glyphImages.put(glyph, image);
            }
            if (image == null) return false;
            out.saveGraphicsState();
            out.transform(matrix);
            float scale = size / image.ppem();
            out.drawImage(image.image(), size * image.left(), size * image.bottom(),
                    scale * image.image().getWidth(), scale * image.image().getHeight());
            out.restoreGraphicsState();
            return !image.outline();
        }

        void bitmap(PDPageContentStream out, Media media, Rectangle2D b) throws IOException {
            out.drawImage(image(media), new Matrix((float) b.getWidth(), 0, 0,
                    (float) -b.getHeight(), (float) b.getX(), (float) b.getMaxY()));
        }

        private PDImageXObject image(Media key) throws IOException {
            if (key.layers() != null) return null;
            var image = images.get(key);
            if (image == null) {
                var media = pictures.media(key);
                image = media.format().equals("jpeg")
                        ? jpeg.embed(document, media.bytes(), warnings)
                        : PdfRaster.embed(document, media.bytes());
                images.put(key, image);
            }
            return image;
        }

        void resolveLinks() throws IOException {
            for (var entry : links.entrySet()) {
                var destination = anchors.get(names.resolve(entry.getValue()));
                if (destination != null) entry.getKey().setDestination(destination);
                else entry.getKey().getPage().getAnnotations().remove(entry.getKey());
            }
        }
    }

    private final Resources resources;
    private final PDPage page;
    final Paper paper;
    private final float height;
    private final AnchorPosition.Frame anchors;
    private final Map<Drawing, Point> placed;
    private record Floating(Drawing drawing, float x, float top, CellGraphics.Clip clip) {
        private static final Comparator<Floating> ORDER = Comparator.comparing(Floating::body)
                .thenComparing(item -> !item.drawing.anchor().behind())
                .thenComparing(item -> item.drawing.anchor().order());

        boolean body() { return drawing.anchor().order().body(); }
    }
    private final List<Floating> floating = new ArrayList<>();
    private final PDPageContentStream out;
    private final PDResources paintResources;
    private PdfLayout.Box lowerHeader, lowerFooter;
    private PdfBorders.Page pageBorder;
    final PageContent content;

    final boolean oddPage;

    PdfCanvas(Resources resources, AnchorPosition.Frame anchors, PageContent content,
              Map<Drawing, Point> placed) throws IOException {
        this.anchors = anchors;
        this.placed = placed;
        oddPage = anchors.oddPage();
        this.resources = resources;
        this.content = content;
        this.paper = anchors.paper();
        height = paper.height();
        page = new PDPage(new PDRectangle(paper.width(), height));
        resources.document.addPage(page);
        out = new PDPageContentStream(resources.document, page);
        paintResources = page.getResources();
    }

    PdfCanvas(PdfCanvas pageCanvas, PDPageContentStream stream, PDResources paintResources) {
        this.paintResources = paintResources;
        resources = pageCanvas.resources;
        page = pageCanvas.page;
        paper = pageCanvas.paper;
        height = pageCanvas.height;
        anchors = pageCanvas.anchors;
        placed = pageCanvas.placed;
        content = pageCanvas.content;
        oddPage = pageCanvas.oddPage;
        out = stream;
    }

    float before;
    private boolean numbered;
    private final PdfLayout.AnchorCursor cursor = new PdfLayout.AnchorCursor();

    void anchored(PdfLayout.AnchoredLine line, float x, float top) throws IOException {
        cursor.enter(line, x, top, before);
        for (var source : line.drawings()) {
            var d = content.resolved(source);
            var point = placed.get(d);
            if (point == null) point = cursor.origin(anchors, source, d);
            positioned(d, point.x(), point.y());
        }
    }

    // 在最终绘制时才编号，试排、分栏平衡、浮图重排和跨页回退都不会消耗行号。
    void lineNumber(LineNumbers settings, float left, float baseline) throws IOException {
        var previous = resources.lastNumbers;
        boolean newSection = previous == null || settings.section() != previous.section();
        if (previous == null || settings.section() > previous.section() + 1
                || newSection && settings.restart().equals("newSection")
                || !numbered && settings.restart().equals("newPage")) {
            resources.lineNumber = settings.start();
        }
        resources.lastNumbers = settings;
        numbered = true;
        if (++resources.lineNumber % settings.countBy() != 0) return;
        var style = settings.style();
        if (style.hidden()) return;
        String value = Integer.toString(resources.lineNumber);
        float x = left - settings.distance();
        var digits = new PdfFonts.Glyph[value.length()];
        for (int i = 0; i < value.length(); i++) {
            digits[i] = resources.fonts.glyph(value.charAt(i), style);
            x -= style.advance(digits[i].em()) + style.tracking();
        }
        if (x < 0) return;
        for (int i = 0; i < value.length(); i++) {
            float width = style.advance(digits[i].em()) + style.tracking();
            text(value.substring(i, i + 1), digits[i], style, "", x, baseline, width, style.tracking());
            x += width;
        }
    }

    @FunctionalInterface
    interface Paint { void draw() throws IOException; }

    void body(BodyAxes axes, Paint content) throws IOException {
        var transform = axes.transform();
        if (transform == null) content.draw();
        else transformed(transform, content);
    }

    // PDF 注释和书签使用页面坐标，无法从内容流继承变换及裁剪。
    private AffineTransform coordinates = new AffineTransform();
    private Rectangle2D clip;
    private float decorationBottom = Float.POSITIVE_INFINITY;
    private Point textCenter;

    private void rotated(float degrees, float centerX, float centerY, Paint content) throws IOException {
        if (degrees == 0) {
            content.draw();
            return;
        }
        transformed(AffineTransform.getRotateInstance(-Math.toRadians(degrees), centerX, height - centerY), content);
    }

    private void transformed(AffineTransform turn, Paint content) throws IOException {
        var saved = coordinates;
        out.saveGraphicsState();
        try {
            coordinates = new AffineTransform(saved);
            coordinates.concatenate(turn);
            out.transform(new Matrix(turn));
            isolatedRows(content);
        } finally {
            coordinates = saved;
            out.restoreGraphicsState();
        }
    }

    void vertical(PdfLayout.Box content, float x, float y, int degrees) throws IOException {
        rotated(degrees, x, y, () -> content.draw(this, x, y));
    }

    private Rectangle2D bounds(float x, float y, float width, float h) {
        return bounds(new Rectangle2D.Float(x, height - y - h, width, h));
    }

    private Rectangle2D bounds(java.awt.Shape local) {
        var box = (coordinates.isIdentity() ? local : coordinates.createTransformedShape(local)).getBounds2D();
        return clip == null ? box : clip.createIntersection(box);
    }

    // 图文框可伸入页边距。以绘制位置和内容高度检查纸边，横向留白只在整框越界时提示。
    void checkFrameBounds(float x, float top, float width, float contentHeight) {
        if (contentHeight > 0 && (top < -1 || top + contentHeight > height + 1 || x >= paper.width() || x + width <= 0))
            resources.warnings.add("图文框内容超出纸张，部分内容可能不可见");
    }

    void clipped(PdfLayout.Box box, float x, float y, float left, float top, float width, float h) throws IOException {
        clipped(left, top, width, h, () -> box.draw(this, x, y));
    }

    private void clipped(float left, float top, float width, float h, Paint content) throws IOException {
        var saved = clip;
        out.saveGraphicsState();
        try {
            clip = bounds(left, top, width, h);
            out.addRect(left, height - top - h, width, h);
            out.clip();
            isolatedRows(content);
        } finally {
            clip = saved;
            out.restoreGraphicsState();
        }
    }

    private record PatternKey(CellFill tile, AffineTransform position) {}
    private final Map<PatternKey, PDColor> patterns = new HashMap<>();

    PDColor pattern(CellFill fill) throws IOException {
        // 从页顶对齐点阵，相邻单元格和分页切片都沿用同一原点。
        return pattern(fill, new AffineTransform(fill.dot(), 0, 0, fill.dot(), 0, nearestDot(height)));
    }

    private PDColor pattern(CellFill fill, AffineTransform position) throws IOException {
        var key = new PatternKey(fill, position);
        var cached = patterns.get(key);
        if (cached != null) return cached;
        var pattern = new PDTilingPattern();
        pattern.setPaintType(PDTilingPattern.PAINT_COLORED);
        pattern.setTilingType(PDTilingPattern.TILING_CONSTANT_SPACING_FASTER_TILING);
        pattern.setBBox(new PDRectangle(CellFill.SIDE, CellFill.SIDE));
        pattern.setXStep(CellFill.SIDE);
        pattern.setYStep(CellFill.SIDE);
        pattern.setMatrix(position);
        try (var tile = new PDPatternContentStream(pattern)) {
            var image = LosslessFactory.createFromImage(resources.document, fill.tile());
            image.setInterpolate(true);
            tile.drawImage(image, 0, 0, CellFill.SIDE, CellFill.SIDE);
        }
        var color = new PDColor(paintResources.add(pattern), new PDPattern(paintResources));
        patterns.put(key, color);
        return color;
    }

    void fill(float x, float top, float width, float h, CellFill fill) throws IOException {
        if (fill.mask() == 0) {
            fill(x, top, width, h, fill.background());
            return;
        }
        if (width <= 0 || h <= 0) return;
        out.saveGraphicsState();
        out.setNonStrokingColor(pattern(fill));
        out.addRect(x, height - top - h, width, h);
        out.fill();
        out.restoreGraphicsState();
    }

    void horizontalRule(float x, float top, float width, HorizontalRule rule) throws IOException {
        if (width <= 0) return;
        float h = rule.height();
        if (!rule.shaded()) {
            fill(x, top, width, h, rule.color());
            return;
        }
        float y = height - top - h;
        out.saveGraphicsState();
        out.addRect(x, y, width, h);
        float rim = HorizontalRule.RIM;
        if (h > 2 * rim && width > 2 * rim) out.addRect(x + rim, y + rim, width - 2 * rim, h - 2 * rim);
        out.clipEvenOdd();
        PdfShapes.gradient(resources.document, out, HorizontalRule.BEVEL, x, y, width, h);
        out.restoreGraphicsState();
    }

    void fill(float x, float top, float width, float h, String hex) throws IOException {
        if (hex.isEmpty() || width <= 0 || h <= 0) return;
        out.setNonStrokingColor(color(hex));
        out.addRect(x, height - top - h, width, h);
        out.fill();
    }

    private TableEdges tableLines = new TableEdges(this::border);

    TableEdges tableLines() { return tableLines; }

    // 内嵌表格的末行须在恢复旋转或解除裁剪前画完，不能提前结算外层表格。
    private void isolatedRows(Paint content) throws IOException {
        var previous = tableLines;
        tableLines = new TableEdges(this::border);
        try {
            content.draw();
            tableLines.finish();
        } finally {
            tableLines = previous;
        }
    }

    void textFrame(float x1, float y1, float x2, float y2, Edge edge) throws IOException {
        PdfBorders.frame(out, height, nearestDot(x1), nearestDot(y1), nearestDot(x2), nearestDot(y2),
                edge, edge, edge, edge);
    }

    void border(float x1, float y1, float x2, float y2, Edge edge) throws IOException {
        PdfBorders.draw(out, height, x1, y1, x2, y2, edge);
    }

    void stroke(float x1, float y1, float x2, float y2, Edge edge) throws IOException {
        if (edge.width() <= 0) return;
        out.setStrokingColor(color(edge.color()));
        out.setLineWidth(edge.width());
        out.moveTo(x1, height - y1);
        out.lineTo(x2, height - y2);
        out.stroke();
    }

    void text(String value, PdfFonts.Glyph glyph, TextStyle style, String link,
              float x, float baseline, float width, float spacing) throws IOException {
        text(value, glyph, style, link, x, baseline, width, spacing, false);
    }

    void text(String value, PdfFonts.Glyph glyph, TextStyle style, String link,
              float x, float baseline, float width, float spacing, boolean turn) throws IOException {
        float size = style.fontSize();
        // 公式、艺术字等没有普通段落的行框，取实际字形的升降部。
        textBackground(style, x, baseline - style.rise() - size * glyph.ascent(), width,
                size * (glyph.ascent() + glyph.descent()));
        lineText(value, glyph, style, link, x, baseline, width, spacing, turn, null);
    }

    // 着重号属于字形装饰，用路径绘制，防止复制时正文中多出句点。
    void emphasis(TextStyle style, float center, float baseline) throws IOException {
        float em = style.fontSize(), base = height - baseline + style.rise();
        var mark = style.decoration().emphasis();
        out.setNonStrokingColor(color(style.color()));
        if (mark == Emphasis.COMMA) {
            float y = base + em * 1.15f;
            out.moveTo(center - em * .09f, y);
            out.curveTo(center + em * .07f, y - em * .06f, center + em * .16f, y - em * .14f,
                    center + em * .13f, y - em * .2f);
            out.curveTo(center + em * .08f, y - em * .28f, center + em * .07f, y - em * .11f,
                    center - em * .09f, y - em * .02f);
            out.fill();
        } else {
            boolean circle = mark == Emphasis.CIRCLE, under = mark == Emphasis.UNDER_DOT;
            float y = base + em * (circle ? .95f : under ? -.31f : 1.08f);
            float r = em * (circle ? .095f : under ? .067f : .059f);
            PdfShapes.append(out, new Ellipse2D.Float(center - r, y - r, 2 * r, 2 * r).getPathIterator(null));
            if (circle) {
                r *= .7f;
                PdfShapes.append(out, new Ellipse2D.Float(center - r, y - r, 2 * r, 2 * r).getPathIterator(null));
            }
            out.fillEvenOdd();
        }
    }

    // 负缩进可以让文字悬出格边，段落底色却不能盖住邻格及格线。以当前格片为准，
    // 普通文字和段间留白共用边缘，不裁正文中的悬挂段或另起坐标系的文字框。
    void paragraphBackground(float x, float top, float width, float height, CellFill fill) throws IOException {
        if (cell != null && (x < cell.left() || x + width > cell.right())) {
            float right = Math.min(x + width, cell.right());
            x = Math.max(x, cell.left());
            width = right - x;
        }
        fill(x, top, width, height, fill);
    }

    void textBackground(TextStyle style, float x, float top, float width, float h) throws IOException {
        if (style.shading().isEmpty()) return;
        float y = nearestDot(top);
        fill(x, y, width, nearestDot(top + h) - y, style.shading());
    }

    void lineText(String value, PdfFonts.Glyph glyph, TextStyle style, String link,
                  float x, float baseline, float width, float spacing, boolean turn, Rectangle2D.Float cover)
            throws IOException {
        float size = style.fontSize();
        float y = baseline - style.rise();
        var color = color(style.color());
        out.setNonStrokingColor(color);
        float skew = glyph.simulateItalic() ? .21f : 0;
        // 在字面框内反转东亚字形。竖排的字符缩放沿进字方向作用于字高，不能把字面左右压窄。
        var matrix = turn ? new Matrix(0, 1, -style.scaleX(), skew, x + .86f * size * style.scaleX(), height - y - .14f * size)
                : new Matrix(1, 0, skew, 1, x, height - y);
        float paintSize = size;
        if (glyph.simulateBold()) {
            out.setStrokingColor(color);
            // Word 在 300 dpi 下用字号的 2% 加半个设备点描边。模拟粗体
            // 还会压缩字高并上移半个笔画，保持横向进宽和行框不变。
            float em = glyph.boldAdvance() > 0 ? nearestDot(size) : size;
            float pen = em * .02f + .12f;
            out.setLineWidth(pen);
            if (glyph.boldAdvance() > 0) {
                float offset = turn ? 0 : y - nearestDot(y);
                matrix.translate(0, offset + pen / 2 / 1.02f);
                if (glyph.eastAsian() && em > 0 && style.decoration().effects() == null) paintSize = em;
                matrix.scale(1, em / paintSize / 1.02f);
            }
        }
        if (!turn && style.scaleX() != 1) matrix.scale(style.scaleX(), 1);
        if (glyph.missingSymbol()) {
            resources.missingSymbol(out, value.codePointAt(0), style, matrix);
            decorate(style, link, x, y, width, glyph, cover);
            return;
        }
        // 字面按设备点缩放，字距补回原始进宽，避免长串的后续字形逐个偏移。
        float tracking = spacing / style.scaleX() + size * glyph.boldAdvance()
                + (size - paintSize) * (glyph.em() - glyph.boldAdvance());
        var mode = glyph.simulateBold() ? RenderingMode.FILL_STROKE : RenderingMode.FILL;
        var fx = style.decoration().effects();
        PdfTextEffects paint = null;
        if (resources.drawBitmapGlyph(out, glyph, matrix, paintSize)) {
            mode = RenderingMode.NEITHER;
        } else if (fx != null) {
            out.saveGraphicsState();
            var scene = fx.scene();
            if (scene != null && !turn) {
                float cx = textCenter != null ? textCenter.x() : x + width / 2;
                float cy = textCenter != null ? textCenter.y() : height - y + size / 3;
                // 文字背面在原平面上，以整个文本框的中心为轴，避免相邻字串分别缩放后出现空缝。
                out.transform(new Matrix(scene.sx(), 0, 0, scene.sy(),
                        (1 - scene.sx()) * cx - scene.dx() * scene.sx(),
                        (1 - scene.sy()) * cy - scene.dy() * scene.sy()));
            }
            out.transform(matrix);
            matrix = new Matrix();
            paint = new PdfTextEffects(resources.document, out, resources.fonts, glyph, value,
                    style, tracking, width / style.scaleX(), fx);
            mode = paint.mode();
        }
        showText(value, glyph, matrix, paintSize, tracking, mode);
        if (paint != null) {
            paint.finish(out);
            out.restoreGraphicsState();
        }
        decorate(style, link, x, y, width, glyph, cover);
    }

    private void showText(String value, PdfFonts.Glyph glyph, Matrix matrix, float paintSize, float tracking,
                          RenderingMode mode) throws IOException {
        // 同一字形可能分两份子集保存空格和不换行空格。只选择实际出字的字体，避免空子集。
        int firstNbsp = value.indexOf('\u00a0');
        var space = firstNbsp < 0 ? null : resources.fonts.spaceSubset(glyph);
        var regular = OutlineSubset.outputFont(resources.document, glyph.font());
        boolean inSpace = space != null && firstNbsp == 0;
        out.beginText();
        out.setFont(inSpace ? space : regular, paintSize);
        out.setRenderingMode(mode);
        out.setCharacterSpacing(tracking);
        out.setTextMatrix(matrix);
        int start = 0;
        if (space != null) {
            for (int i = firstNbsp; i < value.length(); i++) {
                boolean next = value.charAt(i) == '\u00a0';
                if (next == inSpace) continue;
                out.showText(value.substring(start, i));
                out.setFont(next ? space : regular, paintSize);
                start = i;
                inSpace = next;
            }
        }
        out.showText(value.substring(start));
        out.endText();
    }

    // 仅用于随公式高度伸展的根号、大算符和定界符，以字形基线为不动点。
    void stretch(PdfLayout.Painter glyph, float x, float baseline, float scale) throws IOException {
        out.saveGraphicsState();
        try {
            out.transform(new Matrix(1, 0, 0, scale, 0, (height - baseline) * (1 - scale)));
            glyph.draw(this, x, baseline);
        } finally {
            out.restoreGraphicsState();
        }
    }

    void form(PageContent.Widget widget, float x, float y) throws IOException {
        var area = bounds(x, y, widget.width(), widget.height())
                .createIntersection(new Rectangle2D.Float(0, 0, paper.width(), height));
        if (area.isEmpty()) return;
        var box = new PDRectangle((float) area.getX(), (float) area.getY(),
                (float) area.getWidth(), (float) area.getHeight());
        resources.forms.add(content.widget(widget, box.getWidth(), box.getHeight()), page, box);
    }

    void checkBox(CheckBox box, float x, float baseline, float width, float ascent, float lineTop, float lineHeight)
            throws IOException {
        var style = box.style();
        inlineBand(style.forSpace(), "", x, baseline, width, lineTop, lineHeight);
        // Word 在字框四周留出约一磅，勾选状态由对角线表示，不依赖符号字体。
        float inset = Math.min(1.08f, width / 4), size = width - 2 * inset;
        float left = x + inset - Math.min(.18f, inset / 2);
        float top = baseline - style.rise() - ascent + inset - Math.min(.12f, inset / 2);
        out.setStrokingColor(color(style.color()));
        out.setLineWidth(Math.min(.72f, size / 3));
        out.addRect(left, height - top - size, size, size);
        out.stroke();
        if (box.checked()) {
            var edge = new Edge(Math.min(.48f, size / 4), style.color());
            stroke(left, top, left + size, top + size, edge);
            stroke(left, top + size, left + size, top, edge);
        }
    }

    void inlineBand(TextStyle style, String link, float x, float baseline, float width, float top, float h)
            throws IOException {
        textBackground(style, x, top, width, h);
        decorate(style, link, x, baseline - style.rise(), width, null, null);
    }

    private void decorate(TextStyle style, String link, float x, float y, float width, PdfFonts.Glyph glyph,
                          Rectangle2D.Float cover) throws IOException {
        float size = style.fontSize();
        if (style.underline() || style.strike()) {
            if (glyph == null) glyph = resources.fonts.find(' ', style);
            // 只遮住原先落在后一段底色里的装饰线。直接缩短线长会重排波浪线。
            if (cover != null) out.saveGraphicsState();
            try {
                if (cover != null) {
                    out.addRect(x - size, height - y - size, width + 2 * size, 2 * size);
                    out.addRect(cover.x, height - cover.y - cover.height, cover.width, cover.height);
                    out.clipEvenOdd();
                }
                PdfDecoration.draw(out, height, x, y, width, style, glyph, decorationBottom);
            } finally {
                if (cover != null) out.restoreGraphicsState();
            }
        }
        link(link, x, y - size * .9f, width, size * 1.1f);
    }

    private CellGraphics cell;

    // 只限制完全越界的空段自动编号。保留提取层，部分悬挂、正文及项目符号仍按原位显示。
    void lineRuns(List<PdfLayout.Painter> runs, float l, float top, CellGraphics.NumberBounds number) throws IOException {
        Paint line = () -> {
            for (var run : runs) run.draw(this, l, top);
        };
        if (cell != null && number != null && number.outside(cell, l)) {
            clipped(cell.left(), 0, Math.max(0, cell.right() - cell.left()), height, line);
        } else line.draw();
    }

    void inCell(CellGraphics frame, Paint action) throws IOException {
        var outer = cell;
        cell = frame;
        try {
            action.draw();
        } finally {
            cell = outer;
        }
    }

    private float clearance;

    // 无环绕浮图到落页时才有坐标。只核对行内图向上伸入的纸面，避免一栏的图截断另一栏。
    boolean clearAbove(float x, float y, float width, float need) {
        if (clearance <= 0 || need > clearance + .001f) return false;
        if (cell != null || floating.isEmpty()) return true;
        var area = new Exclusion(x, x + width, y - need, y);
        for (var item : floating) {
            var d = item.drawing();
            if (!item.body() || d.anchor().wrap() != null) continue;
            // 旋转、组合等图形的可见部分可能越过标称外框。无法确认无交叠时仍裁到原行。
            if (!(d instanceof Shape s) || s.orientation().degrees() != 0
                    || s.shadow() != null || s.glow() != null || s.path() != null) return false;
            var e = d.effect();
            float edge = s.border().width() / 2;
            var occupied = new Exclusion(item.x() - e.left() - edge, item.x() + d.width() + e.right() + edge,
                    item.top() - e.top() - edge, item.top() + d.height() + e.bottom() + edge);
            if (area.intersects(occupied)) return false;
        }
        return true;
    }

    void imageLine(PdfLayout.Box line, float x, float y, float blank, boolean first) throws IOException {
        float previous = clearance;
        clearance = first && cell != null ? blank + cell.shift() : blank;
        try {
            line.draw(this, x, y);
        } finally {
            clearance = previous;
        }
    }

    void inline(InlineDrawing image, float x, float top) throws IOException {
        // 本行借用的留白在进入图形前已结算。组合和内框各自的行不能再次借用。
        clearance = 0;
        var drawing = image.run().drawing();
        float scale = image.scale();
        float w = drawing.width() * scale, h = drawing.height() * scale;
        var frame = cell;
        float left = frame == null ? x : frame.inlineX(drawing, x, w);
        var mask = frame == null ? null : frame.clip(drawing, left, top, w, h, height);
        inCell(null, () -> {
            if (image.scaleOutline()) {
                // 按缩后尺寸裁格，路径与笔画整体变换，链接使用同一坐标变换。
                var turn = new AffineTransform(scale, 0, 0, scale, left, height - top - h);
                var geometry = new Geometry(drawing, 0, height - drawing.height(), drawing.width(), drawing.height());
                masked(mask, () -> transformed(turn, geometry));
            } else paint(drawing, left, top, w, h, mask);
        });
    }

    void anchored(Drawing drawing, float x, float top, float column, float columnWidth, ParagraphStyle style)
            throws IOException {
        drawing = content.resolved(drawing);
        var point = placed.get(drawing);
        if (point == null) {
            // 无环绕、页边部件及格内对象没有正文排除区，使用所在行的最终位置。
            if (AnchorPosition.followsText(drawing)) top -= before;
            point = anchors.origin(drawing, column, columnWidth, x, top, style);
        }
        positioned(drawing, point.x(), point.y());
    }

    void outsideCell(Drawing d, Table table, float x, float rowTop) throws IOException {
        var point = table.outsidePoint(d.anchor(), paper, x, rowTop);
        positioned(d, point.x(), point.y());
    }

    void positioned(Drawing drawing, float x, float y) throws IOException {
        var mask = cell == null ? null : cell.clip(drawing, x, y, drawing.width(), drawing.height(), height);
        floating.add(new Floating(drawing, x, y, mask));
    }

    void pictureLayers(Media media, AffineTransform placement) throws IOException {
        out.setLineJoinStyle(1);
        out.setLineCapStyle(1);
        for (var layer : media.layers()) layer.accept(this, placement);
    }

    @Override public void visit(Figure shape, AffineTransform placement) throws IOException {
        PdfShapes.vector(out, shape);
    }

    @Override public void visit(Model.PatternLayer brush, AffineTransform placement) throws IOException {
        // PDF 平铺图案以页面为基准。叠加图片变换，并将图案的上边缘对齐设备原点。
        var position = new AffineTransform(coordinates);
        position.concatenate(placement);
        position.concatenate(brush.grid());
        position.scale(1, -1);
        out.setNonStrokingColor(pattern(brush.tile(), position));
        var it = brush.path().getPathIterator(null);
        boolean evenOdd = it.getWindingRule() == java.awt.geom.PathIterator.WIND_EVEN_ODD;
        PdfShapes.append(out, it);
        if (evenOdd) out.fillEvenOdd();
        else out.fill();
    }

    @Override public void visit(BitmapLayer bitmap, AffineTransform placement) throws IOException {
        resources.bitmap(out, bitmap.image(), bitmap.bounds());
    }

    @Override public void visit(EmfText label, AffineTransform placement) throws IOException {
        if (label.upward()) {
            out.saveGraphicsState();
            out.transform(new Matrix(0, -1, 1, 0, 0, 0));
        }
        label.draw(new PdfCaptionMetrics(resources.fonts), this::caption, path -> PdfShapes.vector(out, path));
        if (label.upward()) out.restoreGraphicsState();
    }

    private void caption(EmfText.Run caption) throws IOException {
        // 图元使用向下的 Y 轴。映射回画布已有的排字坐标，保留逐字间距和嵌入字体。
        out.saveGraphicsState();
        float scale = caption.scaleX();
        out.transform(new Matrix(scale, 0, 0, -1, 0, height));
        var value = caption.value();
        var style = caption.style();
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            int next = i + Character.charCount(cp);
            var glyph = resources.fonts.glyph(cp, style);
            text(value.substring(i, next), glyph, style, "", caption.origins()[i] / scale, caption.baseline(),
                    (caption.origins()[next] - caption.origins()[i]) / scale, 0);
            i = next;
        }
        out.restoreGraphicsState();
    }

    private void wordArt(WordArt art, float x, float y, float w, float h) throws IOException {
        var style = art.style();
        // 轮廓和出字共用一次排定的视觉字簇。子集编码用于取轮廓和绘制，原文由 ToUnicode 保留。
        var run = resources.fonts.text.line(art.value(), style);
        float advance = run.width();
        var ink = new Rectangle2D.Float();
        for (var placed : run.glyphs()) {
            var atom = placed.atom();
            Rectangle2D bounds;
            if (atom.glyph().missingSymbol()) {
                bounds = Resources.symbolInk(style.fontSize());
            } else {
                var path = PdfTextEffects.outline(resources.fonts, atom.glyph(), atom.token(), style, 0);
                if (path == null) continue;
                bounds = path.getBounds2D();
            }
            if (bounds.isEmpty()) continue;
            bounds.setRect(bounds.getX() + placed.x(), bounds.getY(), bounds.getWidth(), bounds.getHeight());
            if (ink.isEmpty()) ink.setRect(bounds);
            else ink.add(bounds);
        }
        if (ink.isEmpty()) return;
        boolean fill = !style.color().isEmpty(), stroke = art.stroke().width() > 0;
        out.saveGraphicsState();
        PdfShapes.alpha(out, art.opacity(), art.opacity());
        if (fill) out.setNonStrokingColor(color(style.color()));
        if (stroke) {
            out.setStrokingColor(color(art.stroke().color()));
            out.setLineWidth(art.stroke().width());
        }
        out.transform(new Matrix(w / art.width(), 0, 0, h / art.height(), x, y));
        boolean inText = false;
        for (var placed : run.glyphs()) {
            var atom = placed.atom();
            var glyph = atom.glyph();
            var place = new AffineTransform();
            if (art.arch()) {
                var point = art.archAt(placed.x() + atom.width() / 2, advance);
                place.translate(point.x(), point.y());
                place.rotate(point.dx(), point.dy());
                place.scale(point.scale(), point.scale());
                place.translate(-atom.width() / 2, 0);
            } else {
                var pad = art.padding();
                place.translate(pad.left(), pad.bottom());
                place.scale((art.width() - pad.left() - pad.right()) / ink.width,
                        (art.height() - pad.top() - pad.bottom()) / ink.height);
                place.translate(placed.x() - ink.x, -ink.y);
            }
            if (glyph.missingSymbol()) {
                if (inText) out.endText();
                inText = false;
                resources.missingSymbol(out, atom.code(), style, new Matrix(place));
                continue;
            }
            if (!inText) {
                out.beginText();
                out.setCharacterSpacing(0);
                out.setRenderingMode(stroke ? fill ? RenderingMode.FILL_STROKE : RenderingMode.STROKE : RenderingMode.FILL);
                inText = true;
            }
            if (glyph.simulateItalic()) place.shear(.21, 0);
            out.setFont(OutlineSubset.outputFont(resources.document, glyph.font()), style.size());
            out.setTextMatrix(new Matrix(place));
            out.showText(atom.token());
        }
        if (inText) out.endText();
        out.restoreGraphicsState();
    }

    private void masked(CellGraphics.Clip mask, Paint content) throws IOException {
        if (mask == null) content.draw();
        else clipped(mask.left(), mask.top(), mask.width(), mask.height(), content);
    }

    private void paint(Drawing source, float x, float top, float w, float h, CellGraphics.Clip mask) throws IOException {
        var drawing = resources.pictures.resolve(source);
        masked(mask, new Geometry(drawing, x, top, w, h));
        // Word 限制格内图形的外观，框内文字仍使用文本框自己的裁剪区。
        if (drawing instanceof Shape shape && shape.text() != null)
            rotated(shape.textRotation(), x + w / 2, top + h / 2, () -> textBox(shape, x, top, w, h));
    }

    // 图形外观在格内裁剪。组合子项用自己的坐标，框内文字由外层在裁剪结束后绘制。
    private final class Geometry implements Paint, Drawing.Visitor<IOException> {
        private final Drawing drawing;
        private final float x, top, w, h, bottom;

        Geometry(Drawing drawing, float x, float top, float w, float h) {
            this.drawing = drawing;
            this.x = x;
            this.top = top;
            this.w = w;
            this.h = h;
            this.bottom = height - top - h;
        }

        @Override public void draw() throws IOException { drawing.accept(this); }

        @Override public void visit(Picture picture) throws IOException {
            var image = resources.image(picture.media());
            var shadow = picture.shadow();
            if (shadow != null) {
                var key = new PdfShadow.Key(picture.media(), picture.orientation(), shadow, w, h,
                        picture.frame(), picture.gradient() != null || !picture.fill().isEmpty());
                var layer = resources.shadows.get(key);
                if (layer == null) {
                    layer = new PdfShadow(resources.document, image, key);
                    resources.shadows.put(key, layer);
                }
                layer.draw(out, x, bottom, w, h);
            }
            PdfShapes.picture(resources.document, out, PdfCanvas.this, picture, image, x, bottom, w, h);
        }

        @Override public void visit(Shape shape) throws IOException {
            float cx = x + w / 2, cy = top + h / 2;
            rotated(shape.orientation().degrees(), cx, cy, () -> {
                PdfShapes.draw(resources.document, out, PdfCanvas.this, shape, x, bottom, w, h);
                link(shape.link(), x, top, w, h);
            });
        }

        @Override public void visit(WordArt art) throws IOException {
            rotated(art.rotation(), x + w / 2, top + h / 2, () -> {
                wordArt(art, x, bottom, w, h);
                link(art.link(), x, top, w, h);
            });
        }

        @Override public void visit(Chart chart) throws IOException {
            content.chart(chart).draw(PdfCanvas.this, out, resources, x, bottom, w, h);
            link(chart.link(), x, top, w, h);
        }

        @Override public void visit(Group group) throws IOException {
            var extent = PageContent.Scale.of(group, w, h);
            if (group.scaled()) {
                // 锁定画布先画子对象（含旋转、文本和链接），再整体映射至页面。
                float ax = extent.x() * group.scaleX(), ay = extent.y() * group.scaleY();
                var scale = new AffineTransform(ax, 0, 0, ay, x * (1 - ax), (height - top) * (1 - ay));
                transformed(scale, () -> components(group, x, top, 1, 1));
            } else components(group, x, top, extent.x(), extent.y());
        }
    }

    private void components(Group group, float x, float top, float sx, float sy) throws IOException {
        for (var item : group.children()) {
            Drawing child = item.drawing();
            paint(child, x + item.x() * sx, top + item.y() * sy, child.width() * sx, child.height() * sy, null);
        }
    }

    private void textBox(Shape shape, float x, float y, float w, float h) throws IOException {
        var pad = shape.textInsets();
        var plan = content.frame(shape, w, h);
        if (!plan.warp().isEmpty()) {
            float space = nearestDot(Math.max(1, h - pad.top() - pad.bottom()));
            out.saveGraphicsState();
            out.transform(Matrix.getTranslateInstance(nearestDot(x + pad.left()), height - nearestDot(y + pad.top()) - space));
            var bounds = PdfWarp.bounds(plan.warp());
            for (var row : plan.warp()) PdfTextEffects.warp(resources.document, out, row, bounds);
            out.restoreGraphicsState();
            return;
        }
        if (plan.scaleY() < 1) {
            float sy = plan.scaleY();
            var scale = new AffineTransform(1, 0, 0, sy, 0, (height - y - pad.top()) * (1 - sy));
            transformed(scale, () -> textColumns(shape, plan, x, y));
        } else textColumns(shape, plan, x, y);
    }

    private void textColumns(Shape shape, TextBoxPlan plan, float x, float y) throws IOException {
        for (var column : plan.columns()) textColumn(shape, x + column.x(), y, column);
    }

    private void textColumn(Shape shape, float x, float y, TextBoxPlan.Column column) throws IOException {
        var text = shape.text();
        var pad = shape.textInsets();
        float w = column.width(), h = column.height(), space = column.space(), offset = column.offset();
        var content = column.content();
        float left = x + pad.left(), available = w - pad.left() - pad.right();
        rotated(text.degrees(), left + available / 2, y + pad.top() + space / 2, () -> {
            var saved = decorationBottom;
            var center = textCenter;
            textCenter = new Point(left + available / 2, height - y - pad.top() - space / 2);
            if (!text.positioned() && !text.autoFit()) decorationBottom = nearestDot(y + pad.top() + space);
            try {
                if (column.overflow() && !text.positioned() && !text.autoFit()) {
                    // Word 保留整段可选文字，垂直方向只显示落在内框中的部分。
                    var p = shape.path() == null ? Insets.ZERO : shape.path().padding();
                    float top = y + pad.top();
                    float bottom = top + space;
                    // 轴对齐时，Word 的垂直裁剪区向外扩到整磅边界，避免切掉末行字脚。
                    if (coordinates.isIdentity()) {
                        bottom = height - (float) Math.floor(height - bottom + .0001f);
                        top = height - (float) Math.ceil(height - top - .0001f);
                    }
                    float inset = text.upright() && shape.orientation().swapped() ? (w - h) / 2 : 0;
                    float clipX = text.vertical() ? left : x + inset + p.left();
                    float clipWidth = text.vertical() ? available : w - 2 * inset - p.left() - p.right();
                    // Word 的窄矩形仍从左内边距开始绘字。高度不足触发裁剪时，
                    // 横向至少包含两侧内边距，不能把已定位在框右边的页码全部裁掉。
                    if (!text.vertical() && !shape.swapTextAxes() && "rect".equals(shape.geometry())) {
                        clipWidth = Math.max(clipWidth, pad.left() + pad.right() - p.left() - p.right());
                    }
                    clipped(content, left, y + offset, clipX, top, Math.max(0, clipWidth), bottom - top);
                } else content.draw(this, left, y + offset);
            } finally {
                decorationBottom = saved;
                textCenter = center;
            }
        });
    }

    void underBody(PdfLayout.Box header, PdfLayout.Box footer) {
        lowerHeader = header;
        lowerFooter = footer;
    }

    void footer(PdfLayout.Box footer) throws IOException {
        float top = PdfMargin.footerTop(paper, footer.height());
        // 正文后景图伸入页脚时，图下的文字仍需可选，不应把脚注或正文改画到图下。
        if (footer.height() > 0 && floating.stream().anyMatch(f -> f.body() && f.drawing().anchor().behind()
                && f.top() < top + footer.height() && f.top() + f.drawing().height() > top)) {
            lowerFooter = footer;
        } else footer.draw(this, paper.left(), top);
    }

    void pageBorder(PdfBorders.Page border) { pageBorder = border; }

    private void layer(boolean behind) throws IOException {
        boolean frame = pageBorder != null && pageBorder.behind() == behind;
        boolean margins = behind && lowerFooter != null;
        if (!frame && !margins && floating.stream().noneMatch(item -> item.drawing().anchor().behind() == behind)) return;
        var mode = behind ? PDPageContentStream.AppendMode.PREPEND : PDPageContentStream.AppendMode.APPEND;
        try (var stream = new PDPageContentStream(resources.document, page, mode, true, true)) {
            if (frame && behind) pageBorder.draw(stream, paper.height());
            if (margins) {
                // 先画页眉页脚，仍保留文字和链接。正文的透明区域可以透出这些内容。
                var margin = new PdfCanvas(this, stream, paintResources);
                if (lowerHeader != null) lowerHeader.draw(margin, paper.left(), paper.header());
                lowerFooter.draw(margin, paper.left(), PdfMargin.footerTop(paper, lowerFooter.height()));
                margin.tableLines.finish();
                margin.floating.sort(Floating.ORDER);
                margin.layer(true);
                margin.floating.removeIf(item -> item.drawing().anchor().behind());
                margin.nestedDrawings();
            }
            var layer = new PdfCanvas(this, stream, paintResources);
            for (var item : floating) {
                Drawing drawing = item.drawing();
                if (drawing.anchor().behind() == behind) {
                    layer.paint(drawing, item.x(), item.top(), drawing.width(), drawing.height(), item.clip());
                }
            }
            layer.nestedDrawings();
            if (frame && !behind) pageBorder.draw(stream, paper.height());
        }
    }

    // 文本框中仍可能嵌套图形，沿用外层所在的内容流。
    private void nestedDrawings() throws IOException {
        for (int i = 0; i < floating.size(); i++) {
            var item = floating.get(i);
            var d = item.drawing();
            paint(d, item.x(), item.top(), d.width(), d.height(), item.clip());
        }
        tableLines.finish();
    }

    void bookmark(String name, float x, float y) {
        var destination = new PDPageXYZDestination();
        destination.setPage(page);
        var position = coordinates.transform(new Point2D.Float(x, height - y), null);
        destination.setLeft((int) Math.round(position.getX()));
        destination.setTop((int) Math.round(position.getY()));
        resources.anchors.putIfAbsent(name, destination);
    }

    private void link(String target, float x, float y, float width, float h) throws IOException {
        if (target.isEmpty()) return;
        link(target, new Rectangle2D.Float(x, height - y - h, width, h));
    }

    // 先合成图元、组和页面变换，再取一次外接框。先取外接框后旋转会放大点击范围。
    void link(String target, java.awt.Shape local) throws IOException {
        var area = bounds(local);
        if (area.isEmpty()) return;
        var link = new PDAnnotationLink();
        link.setRectangle(new PDRectangle((float) area.getX(), (float) area.getY(),
                (float) area.getWidth(), (float) area.getHeight()));
        link.setPage(page);
        var border = new PDBorderStyleDictionary();
        border.setWidth(0);
        link.setBorderStyle(border);
        if (target.startsWith("#")) {
            resources.links.put(link, target.substring(1));
        } else {
            var action = new PDActionURI();
            action.setURI(target);
            link.setAction(action);
        }
        page.getAnnotations().add(link);
    }

    private static Color color(String hex) { return new Color(Integer.parseInt(hex, 16)); }
    @Override public void close() throws IOException {
        try (out) { tableLines.finish(); }
        if (floating.isEmpty() && pageBorder == null && lowerFooter == null) return;
        floating.sort(Floating.ORDER);
        layer(true);
        layer(false);
    }
}

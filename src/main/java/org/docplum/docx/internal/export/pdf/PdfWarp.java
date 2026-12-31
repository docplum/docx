package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.drawing.geometry.DrawingGeometry;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.drawing.TextBox;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Capitals;
import org.docplum.docx.internal.typography.breaking.LineBreakRules;

import java.awt.geom.AffineTransform;
import java.awt.geom.GeneralPath;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.docplum.docx.internal.model.PageUnits.nearestDot;

/** 用实际 PDF 字体度量并沿变形路径排列字形。保留各段的原文和字体以生成可搜索的 PDF。 */
final class PdfWarp {
    private PdfWarp() {}

    // 路径从左上角量起。输出的字形以左下角为原点，原文仍用于检索与复制。
    record Ink(String text, TextStyle style, PdfFonts.Glyph font, GeneralPath path, float advance) {
        TextEffects effects() {
            var fx = style.decoration().effects();
            return fx == null ? null : fx.warped();
        }

        String color() {
            var fx = style.decoration().effects();
            return fx == null || fx.color().isEmpty() ? style.color() : fx.color();
        }
    }
    record Row(List<Ink> parts, Rectangle2D bounds) {}
    static Rectangle2D bounds(List<Row> rows) {
        Rectangle2D b = Lists.first(rows).bounds.getBounds2D();
        for (int i = 1; i < rows.size(); i++) b.add(rows.get(i).bounds);
        return b;
    }

    private record Letter(String value, TextStyle style, PdfFonts.Glyph glyph, float x, float step,
                          GeneralPath outline) {
        boolean blank() { return value.equals(" ") || value.equals("　"); }
        Text asText() { return new Text(value, style, ""); }
    }
    private record Line(List<Letter> letters, Rectangle2D ink, String align, float height, float advance) {
        double indent(double width) {
            return switch (align) {
                case "center" -> (width - advance) / 2;
                case "right", "end" -> width - advance;
                default -> 0;
            };
        }
    }

    // 同组内的每行按基线叠放。多组边界共用字面尺度，避免只有一个短词的区域被单独撑大。
    private record Region(List<Line> lines, int index, double[] heights, double bottom, double height,
                          double advance, double left, double width, double span) {
        static Region measure(List<Line> lines, int index, boolean along, List<Track> guides) {
            double[] offset = new double[lines.size()];
            double top = Lists.first(lines).ink.getMaxY();
            double bottom = Lists.first(lines).ink.getMinY();
            for (int j = 1; j < lines.size(); j++) {
                var line = lines.get(j);
                // Word 的多行包络实测为 1.15 倍行框，弧形则由相邻两行的墨迹高度分配半径。
                double gap = along ? .35 * lines.get(j - 1).ink.getHeight() + .65 * line.ink.getHeight()
                        : line.height * 1.15;
                offset[j] = offset[j - 1] + gap;
                top = Math.max(top, line.ink.getMaxY() - offset[j]);
                bottom = Math.min(bottom, line.ink.getMinY() - offset[j]);
            }
            double advance = lines.stream().mapToDouble(Line::advance).max().orElse(0);
            double left = lines.stream().mapToDouble(l -> l.indent(advance) + l.ink.getMinX()).min().orElse(0);
            double width = lines.stream().mapToDouble(l -> l.indent(advance) + l.ink.getMaxX()).max().orElse(0) - left;
            double span = along ? 1 : (guides.get(index * 2).length + guides.get(index * 2 + 1).length) / 2;
            return new Region(lines, index, offset, bottom, top - bottom, advance, left, width, span);
        }
    }

    private static boolean measure(List<Text> runs, Paragraph p, PdfFonts fonts,
                                   float width, List<Line> lines) throws IOException {
        var letters = new ArrayList<Letter>();
        float x = 0;
        for (var run : runs) {
            var style = run.style();
            // 仍需整段整形、字符装饰或条件断词时，保留原来的文字排版路径。
            if (run.hyphen() != null || style.fonts().rtl() || style.caps() == Capitals.SMALL || style.underline()
                    || style.paintsSpaces() || style.hidden()) return false;
            float size = style.fontSize();
            float em = nearestDot(size);
            if (!(size > 0 && em > 0)) return false;
            String value = run.value();
            for (int i = 0; i < value.length();) {
                int cp = value.codePointAt(i);
                int type = Character.getType(cp);
                if (Character.isISOControl(cp) || type == Character.FORMAT || fonts.unicode.continuation(cp)
                        || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK)
                    return false;
                var glyph = fonts.find(cp, style);
                if (glyph == null || glyph.missingSymbol()) return false;
                int next = i + Character.charCount(cp);
                String text = value.substring(i, next);
                var path = PdfTextEffects.outline(fonts, glyph, text, style, 0);
                if (path == null) return false;
                if (glyph.simulateBold() && !path.getBounds2D().isEmpty()) {
                    var inked = new java.awt.geom.Area(path);
                    var pen = new java.awt.BasicStroke(size * .02f + .12f);
                    inked.add(new java.awt.geom.Area(pen.createStrokedShape(path)));
                    path = new GeneralPath(inked);
                }
                float step = glyph.em() * em * style.scaleX() + style.tracking();
                if (!letters.isEmpty()) {
                    var last = Lists.last(letters);
                    if (last.style.fontSize() == size && last.style.kernArt() && style.kernArt()) {
                        float kern = glyph.kern(last.glyph) * em * style.scaleX();
                        x += kern;
                        if (kern != 0) letters.set(letters.size() - 1, new Letter(last.value, last.style,
                                last.glyph, last.x, last.step + kern, last.outline));
                    }
                }
                var move = AffineTransform.getTranslateInstance(x, style.rise());
                // 艺术字的 w:w 只缩放上面的前进宽度，字面按原宽映射到导轨。
                move.scale(em / size, em / size);
                if (glyph.simulateItalic()) move.shear(.21, 0);
                path.transform(move);
                letters.add(new Letter(text, style, glyph, x, step, path));
                x += step;
                i = next;
            }
        }
        if (letters.isEmpty()) return false;
        // 沿轨道拉伸前先排好各行。一个长词超出整行时仍可按字形断行。
        for (int first = 0; first < letters.size();) {
            float origin = letters.get(first).x;
            int end = first, lastBreak = first;
            while (end < letters.size()) {
                var a = letters.get(end);
                if (end > first && x - origin > width && !a.blank()) {
                    var prev = letters.get(end - 1);
                    if (LineBreakRules.canBreak(p.style().punctuation(), prev.asText(), a.asText())) lastBreak = end;
                    if (a.x + a.step - origin > width + .001f) {
                        if (lastBreak > first) end = lastBreak;
                        break;
                    }
                }
                end++;
            }
            Rectangle2D ink = null;
            float height = 0, advance = 0;
            for (int i = first; i < end; i++) {
                var a = letters.get(i);
                if (origin != 0) {
                    a.outline.transform(AffineTransform.getTranslateInstance(-origin, 0));
                    a = new Letter(a.value, a.style, a.glyph, a.x - origin, a.step, a.outline);
                    letters.set(i, a);
                }
                var bounds = a.outline.getBounds2D();
                if (!bounds.isEmpty()) {
                    if (ink == null) ink = bounds;
                    else ink.add(bounds);
                }
                height = Math.max(height, (a.glyph.ascent() + a.glyph.descent()) * nearestDot(a.style.fontSize()));
                if (!a.blank()) advance = a.x + a.step;
            }
            if (ink == null) return false;
            lines.add(new Line(letters.subList(first, end), ink, p.style().align(),
                    Math.max(height, (float) ink.getHeight()), advance));
            first = end;
        }
        return true;
    }

    private static List<Line> rows(TextBox box, PdfFonts fonts, float width) throws IOException {
        var result = new ArrayList<Line>();
        for (var block : box.blocks()) {
            if (!(block instanceof Paragraph p) || !p.marker().isEmpty() || p.style().rtl()) return List.of();
            var runs = new ArrayList<Text>();
            for (var item : p.inlines()) {
                if (item.advance() == Break.LINE) {
                    if (!measure(runs, p, fonts, width, result)) return List.of();
                    runs.clear();
                } else if (item instanceof Text t && t.link().isEmpty() && t.position() == null) {
                    runs.add(t);
                } else return List.of();
            }
            if (!measure(runs, p, fonts, width, result)) return List.of();
        }
        return result;
    }

    static List<Row> layout(TextBox box, PdfFonts fonts, float w, float h) throws IOException {
        if (box.vertical() || !(w > 0 && h > 0)) return List.of();
        // 沿单条曲线排字时按弧长缩排，显式换行、分段仍另起一条轨道。
        var preset = box.warp().preset();
        var adjustments = box.warp().adjustments();
        boolean along = DrawingGeometry.warpAlong(preset);
        var lines = rows(box, fonts, box.noWrap() || along ? Float.POSITIVE_INFINITY : w);
        if (lines.isEmpty()) return List.of();
        // 普通禁止换行时导轨跟随实测行宽。指定适配形框时仍用原框作变形边界。
        double offsetX = 0;
        if (box.noWrap() && !box.warp().fitShape()) {
            var longest = Lists.first(lines);
            for (var line : lines) if (line.advance > longest.advance) longest = line;
            float span = (float) Math.ceil((longest.advance - .001f) / .24f) * .24f;
            if (!(span > 0)) return List.of();
            offsetX = longest.indent(w) - longest.indent(span);
            w = span;
        }
        var guide = DrawingGeometry.warp(preset, w, h, adjustments);
        if (guide == null || guide.contours().isEmpty()) return List.of();
        var guides = guide.contours().stream().map(c -> new Track(c.outline())).toList();
        // 单轨道保持每个字形，双轨道将同一行的墨迹拉伸到两条曲线之间。
        int count = along ? guides.size() : guides.size() / 2;
        double tallest = lines.stream().mapToDouble(l -> l.ink.getHeight()).max().orElse(0);
        var regions = new ArrayList<Region>();
        for (int k = 0, begin = 0; k < count && begin < lines.size(); k++) {
            int end = begin + Numbers.ceilDiv(lines.size() - begin, count - k);
            regions.add(Region.measure(lines.subList(begin, end), k, along, guides));
            begin = end;
        }
        double height = regions.stream().mapToDouble(Region::height).max().orElse(0);
        double scale = regions.stream().mapToDouble(r -> r.width / r.span).max().orElse(0);
        if (!(scale > 0 && Double.isFinite(scale) && height > 0)) return List.of();
        var result = new ArrayList<Row>();
        for (var region : regions) {
            int k = region.index;
            double expansion = region.heights[region.lines.size() - 1];
            for (int j = 0; j < region.lines.size(); j++) {
                var line = region.lines.get(j);
                var track = guides.get(k);
                double extra = "textArchDown".equals(preset) ? region.heights[j] : expansion - region.heights[j];
                if (along && extra > 0) {
                    var outer = DrawingGeometry.warp(preset, (float) (w + 2 * extra), (float) (h + 2 * extra), adjustments);
                    if (outer == null || k >= outer.contours().size()) return List.of();
                    var shift = AffineTransform.getTranslateInstance(-extra, -extra);
                    track = new Track(shift.createTransformedShape(outer.contours().get(k).outline()));
                }
                double y = region.bottom + region.heights[j] - (height - region.height) / 2;
                double width = region.span * scale;
                double indent = line.indent(region.advance + width - region.width);
                var bounds = new Rectangle2D.Double(region.left - indent, y, width, height);
                var parts = new ArrayList<Ink>();
                Rectangle2D extent = null;
                for (var letter : line.letters) {
                    GeneralPath path = along ? track.place(letter, line, w, h, tallest + expansion)
                            : stretch(letter.outline, bounds, guides.get(2 * k), guides.get(2 * k + 1), h);
                    if (offsetX != 0) path.transform(AffineTransform.getTranslateInstance(offsetX, 0));
                    if (!path.getBounds2D().isEmpty()) {
                        if (extent == null) extent = path.getBounds2D();
                        else extent.add(path.getBounds2D());
                    }
                    parts.add(new Ink(letter.value, letter.style, letter.glyph, path,
                            (letter.glyph.em() - letter.glyph.boldAdvance()) * letter.style.fontSize()));
                }
                if (extent == null || extent.isEmpty() || !Double.isFinite(extent.getWidth() + extent.getHeight())) return List.of();
                // 相邻且同色同字体的字形作一次填充，避免字面重叠处重复混合透明色和阴影。
                var grouped = new ArrayList<Ink>();
                for (int start = 0; start < parts.size();) {
                    var first = parts.get(start);
                    float total = first.advance;
                    var raw = new StringBuilder(first.text);
                    int next = start + 1;
                    while (next < parts.size() && first.font.font() == parts.get(next).font.font()
                            && first.style.equals(parts.get(next).style)) {
                        var part = parts.get(next++);
                        total += part.advance;
                        raw.append(part.text);
                        first.path.append(part.path, false);
                    }
                    grouped.add(new Ink(raw.toString(), first.style, first.font, first.path, total));
                    start = next;
                }
                result.add(new Row(grouped, extent));
            }
        }
        // 同心圆等排布会使几行的外接框重叠。选择和复制按源文顺序分行，轮廓不移动。
        for (int i = 1; i < result.size(); i++) {
            if (result.get(i - 1).bounds.getMinY() >= result.get(i).bounds.getMaxY()) continue;
            Rectangle2D b = bounds(result);
            double step = b.getHeight() / result.size();
            for (int j = 0; j < result.size(); j++) {
                // 只划分竖向范围。短行若占了整块的宽度，阅读器可能把尾字插回上一行中间。
                var boxLine = result.get(j).bounds;
                var line = new Rectangle2D.Double(boxLine.getX(), b.getMaxY() - (j + 1) * step, boxLine.getWidth(), step);
                result.set(j, new Row(result.get(j).parts, line));
            }
            break;
        }
        return result;
    }

    // 连直线段也会在变形后弯曲。按相对字面宽度细分原路径，包括每个封闭轮廓的最后一段。
    private static GeneralPath stretch(GeneralPath source, Rectangle2D ink, Track top, Track bottom, float height) {
        // 平移同向等长的两条直线只需要仿射变换。保留字体里的贝塞尔曲线，避免把普通字形细分成折线。
        if (top.points.size() == 2 && bottom.points.size() == 2) {
            var a = Lists.first(top.points);
            var b = Lists.last(top.points);
            var c = Lists.first(bottom.points);
            var d = Lists.last(bottom.points);
            double dx = b.x - a.x, dy = b.y - a.y;
            if (dx == d.x - c.x && dy == d.y - c.y) {
                var transform = new AffineTransform(dx / ink.getWidth(), -dy / ink.getWidth(),
                        (a.x - c.x) / ink.getHeight(), (c.y - a.y) / ink.getHeight(), a.x, height - a.y);
                transform.translate(-ink.getX(), -ink.getMaxY());
                return new GeneralPath(transform.createTransformedShape(source));
            }
        }
        var dest = new GeneralPath(source.getWindingRule());
        var it = source.getPathIterator(null, ink.getHeight() / 2500);
        double x = 0, y = 0, x0 = 0, y0 = 0;
        double[] coord = new double[6];
        while (!it.isDone()) {
            int op = it.currentSegment(coord);
            double u = op == PathIterator.SEG_CLOSE ? x0 : (coord[0] - ink.getX()) / ink.getWidth();
            double v = op == PathIterator.SEG_CLOSE ? y0 : (ink.getMaxY() - coord[1]) / ink.getHeight();
            boolean first = op == PathIterator.SEG_MOVETO;
            if (first) { x0 = u; y0 = v; }
            int steps = first ? 1 : Math.max(1, (int) Math.ceil(Math.abs(u - x) * 192));
            for (int j = 1; j <= steps; j++) {
                double s = x + (u - x) * j / steps;
                double t = y + (v - y) * j / steps;
                var a = top.at(s);
                var b = bottom.at(s);
                double px = a.x + (b.x - a.x) * t;
                double py = height - (a.y + (b.y - a.y) * t);
                if (first) dest.moveTo(px, py);
                else dest.lineTo(px, py);
            }
            if (op == PathIterator.SEG_CLOSE) dest.closePath();
            x = u;
            y = v;
            it.next();
        }
        return dest;
    }

    // 按弧长定位。退化为一点的边界仍是有效导线，例如拱形内弧半径为零。
    private static final class Track {
        private final List<Point2D.Double> points = new ArrayList<>();
        private final double[] distance;
        private final double length;

        Track(java.awt.Shape shape) {
            var it = shape.getPathIterator(null, .002);
            double[] p = new double[6];
            while (!it.isDone()) {
                if (it.currentSegment(p) != PathIterator.SEG_CLOSE) {
                    var point = new Point2D.Double(p[0], p[1]);
                    if (points.isEmpty() || !Lists.last(points).equals(point)) points.add(point);
                }
                it.next();
            }
            if (points.isEmpty()) points.add(new Point2D.Double());
            distance = new double[points.size()];
            for (int j = 1; j < distance.length; j++) {
                distance[j] = distance[j - 1] + points.get(j - 1).distance(points.get(j));
            }
            length = distance[distance.length - 1];
        }

        Point2D.Double at(double fraction) {
            if (fraction <= 0 || length == 0) return Lists.first(points);
            if (fraction >= 1) return Lists.last(points);
            double d = fraction * length;
            int index = Arrays.binarySearch(distance, d);
            if (index >= 0) return points.get(index);
            int right = -index - 1;
            var a = points.get(right - 1);
            var b = points.get(right);
            double t = (d - distance[right - 1]) / (distance[right] - distance[right - 1]);
            return new Point2D.Double(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t);
        }

        GeneralPath place(Letter letter, Line line, float w, float h, double tallest) {
            if (length == 0) return new GeneralPath();
            double span = Math.max(w, h);
            double scale = span / (span + 2 * tallest);
            double step = Math.min(1, length / line.ink.getWidth());
            double center = letter.x + letter.step / 2;
            double s = .5 + (center - line.ink.getCenterX()) * step / length;
            var position = at(s);
            var start = at(s - .001);
            var end = at(s + .001);
            var transform = AffineTransform.getTranslateInstance(w / 2d, h / 2d);
            transform.scale(scale, scale);
            transform.translate(position.x - w / 2d, h / 2d - position.y);
            transform.rotate(end.x - start.x, start.y - end.y);
            transform.scale(step, step);
            var font = letter.glyph;
            float em = nearestDot(letter.style.fontSize());
            double lower = .35 * nearestDot(font.ascent() * em) - .65 * nearestDot(font.descent() * em);
            transform.translate(-center, -lower);
            return new GeneralPath(transform.createTransformedShape(letter.outline));
        }
    }
}

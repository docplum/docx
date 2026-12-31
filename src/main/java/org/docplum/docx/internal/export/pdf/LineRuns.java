package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.InlineBox;
import org.docplum.docx.internal.export.pdf.PdfLayout.Painter;
import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.model.Equation;
import org.docplum.docx.internal.model.FormControl;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Border;
import org.docplum.docx.internal.model.Model.CheckBox;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.HorizontalRule;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.Model.NoteRule;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.PageUnits;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.section.Section.LineNumbers;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.RunAlignment;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Emphasis;

import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.docplum.docx.internal.model.PageUnits.gridHeight;
import static org.docplum.docx.internal.export.pdf.PdfText.sum;
import static org.docplum.docx.internal.typography.breaking.WordSpacing.*;

/** 把已经定高、定宽、排好视觉顺序的一行转换成绘制操作和后续页级请求。 */
final class LineRuns {
    private final PdfFonts fonts;
    private final Writing writing;

    LineRuns(PdfFonts fonts, Writing writing) {
        this.fonts = fonts;
        this.writing = writing;
    }

    // 字体、颜色、书签或超链接会拆分 PDF 文本操作，框的范围取同一行内连续字形的并集。
    private static final class TextFrame {
        private final Border border;
        private final float left;
        private float top = Float.POSITIVE_INFINITY, bottom = Float.NEGATIVE_INFINITY;

        TextFrame(Border border, float left) {
            this.border = border;
            this.left = left;
        }

        void include(Atom atom, float baseline) {
            top = Math.min(top, baseline - atom.size() * atom.glyph().ascent());
            bottom = Math.max(bottom, baseline + atom.size() * atom.glyph().descent());
        }

        void include(InlineBox box, float baseline) {
            top = Math.min(top, baseline - box.up());
            bottom = Math.max(bottom, baseline + box.down());
        }

        float finish(List<Painter> runs, float x) {
            float right = x + border.extent();
            if (top < bottom) runs.add((c, l, y) -> c.textFrame(l + left, y + top - border.extent(),
                    l + right, y + bottom + border.extent(), border.edge()));
            return right;
        }
    }

    // 相邻文字先画底纹，再按原序绘制字形、下划线和链接。负字偶距可能让前字越过后字起点。
    private static final class TextBackgrounds implements Painter {
        private record Band(TextStyle style, float left, float top, float width, float height) {
            float right() { return left + width; }
        }
        private final List<Band> bands = new ArrayList<>();

        private Rectangle2D.Float cover(int i, float x, float top, float left, float width) {
            if (i >= bands.size()) return null;
            var next = bands.get(i);
            if (next.left() >= left + width || next.right() <= left) return null;
            float y = PageUnits.nearestDot(top + next.top());
            float h = PageUnits.nearestDot(top + next.top() + next.height()) - y;
            return h > 0 ? new Rectangle2D.Float(x + next.left(), y, next.width(), h) : null;
        }

        @Override public void draw(PdfCanvas canvas, float x, float top) throws IOException {
            for (int i = 0; i < bands.size(); i++) {
                var band = bands.get(i);
                float width = band.width();
                if (i + 1 < bands.size()) {
                    var next = bands.get(i + 1);
                    // 只裁去被后一段完全覆盖的底色，保留异高或逆向交叠后露出的部分。
                    if (next.top() == band.top() && next.height() == band.height()
                            && next.left() >= band.left() && next.right() >= band.right()) {
                        width = Math.min(width, next.left() - band.left());
                    }
                }
                canvas.textBackground(band.style(), x + band.left(), top + band.top(), width, band.height());
            }
        }
    }

    // Word 缩紧行距时有时裁掉图顶。这里只收回空白，原图与投影都必须完整落在新行内。
    Box prepare(Paragraph p, LineAlignment.Result placed, LineHeight.Result height, float width,
                boolean rtl, int markerEnd, float tabOrigin, LineNumbers numbers, InlineOrigins.Line origins,
                List<Note> notes, List<Bookmark> bookmarks) throws IOException {
        var row = placed.row();
        int measuredEnd = placed.measuredEnd(), trailing = placed.trailing();
        float x = placed.x(), spare = placed.spare();
        float h = height.height(), origin = height.origin(), below = height.below();
        boolean upright = height.upright(), exact = height.exact();
        var style = p.style();
        var alignment = style.runAlignment();
        var wraps = new ArrayList<PdfLayout.LineAnchor>();
        var requests = new ArrayList<PageContent.Request>();
        var numberBounds = CellGraphics.NumberBounds.of(p);
        boolean omitRules = !style.punctuation().underlineTrailing();
        // 自动行距的多余留白不着色。网格对齐时留白上下均分，固定行距按整行绘制。
        float highlightTop = height.grid() ? below : 0;
        float highlightHeight = h - below - highlightTop;

        List<Painter> runs = new ArrayList<>();
        // 图片本身没有字形着色步骤。段落标记的高亮仍覆盖项目符号和后缀制表符。
        if (markerEnd > 0 && p.marker().picture() != null && !p.marker().style().shading().isEmpty()) {
            int start = rtl ? row.size() - markerEnd : 0;
            float offset = x + sum(row.subList(0, start));
            float extent = sum(row.subList(start, start + markerEnd));
            runs.add((c, l, y) -> c.fill(l + offset, y, extent, h, p.marker().style().shading()));
        }
        TextFrame frame = null;
        TextBackgrounds backgrounds = null;
        int textStart = -1;
        float afterFrame = 0;
        int i = 0;
        while (i < row.size()) {
            var atom = row.get(i);
            if (atom.spacingTransparent()) {
                if (atom.item() instanceof Bookmark b) {
                    float anchor = x + afterFrame;
                    runs.add((c, l, y) -> c.bookmark(b.name(), l + anchor, y));
                }
                i++;
                continue;
            }
            // Word 的 ulTrailSpace 也决定行尾普通空格的字符底纹与边框是否延续。
            // 保留空格的进宽、字号和链接。整行只有空格时，不凭空生成字符框。
            boolean trailingBlank = !rtl && i >= trailing && (atom.wordSpace() || atom.fixedSpace());
            boolean hideFrame = trailingBlank && (omitRules || trailing == markerEnd);
            if (frame != null && (hideFrame || !frame.border.equals(atom.frame()))) {
                x = frame.finish(runs, x);
                frame = null;
                textStart = -1;
            }
            x += afterFrame;
            afterFrame = 0;
            x += placed.before(i);
            if (frame == null && !hideFrame && atom.frame().edge().width() > 0) {
                textStart = -1;
                frame = new TextFrame(atom.frame(), x);
                x += frame.border.extent();
            }
            float offset = x + atom.inset();
            float baseline = origin + (upright && exact && alignment == RunAlignment.CENTER
                    ? 0 : atom.baselineOffset(alignment));
            // 同行图片可能远高于文字。不能把相邻字符或行尾空格的底色拉到图片高度。
            var face = height.hasPicture() && !exact && atom.textStyle() != null ? atom.glyph() : null;
            float bandTop = face == null ? highlightTop : baseline - atom.textStyle().rise() - atom.size() * face.ascent();
            float bandHeight = trailingBlank && omitRules ? 0
                    : face == null ? highlightHeight : atom.size() * (face.ascent() + face.descent());
            if (i >= measuredEnd && atom.item() instanceof Text blank && atom.lineSpace() && frame == null) {
                if (origins != null) origins.mark(placed.order(), i, x, wraps, style);
                textStart = -1;
                float w = Math.min(atom.width(), width - style.right() - offset);
                var blankStyle = blank.style().forSpace(!omitRules || i < trailing);
                if (w > 0) runs.add((c, l, y) -> c.inlineBand(blankStyle, blank.link(), l + offset,
                        y + baseline, w, y + bandTop, bandHeight));
                x += atom.width();
                i++;
                continue;
            }
            if (atom.item() instanceof Text text && !atom.tab()) {
                if (textStart < 0) {
                    textStart = runs.size();
                    backgrounds = null;
                }
                var value = new StringBuilder();
                float tracking = atom.tracking(text);
                float spacing = placed.extra(i);
                boolean turn = writing.turnEastAsian() && atom.eastAsianBreak();
                int runStart = i;
                while (i < row.size()) {
                    if (i > runStart && (i == measuredEnd || omitRules && i == trailing
                            && text.style().paintsSpaces())) break;
                    var a = row.get(i);
                    if (i > runStart && writing.turnEastAsian() && (turn || a.eastAsianBreak())) break;
                    if (text.style().decoration().wordsOnly() && Character.isSpaceChar(a.code()) != Character.isSpaceChar(atom.code())) break;
                    if (a.item() != text || a.tab() || a.glyph().font() != atom.glyph().font()
                            || i > runStart && (atom.glyph().missingSymbol() || a.glyph().missingSymbol()
                                || atom.glyph().sbix() != null)
                            || a.glyph().boldAdvance() != atom.glyph().boldAdvance()
                            || atom.glyph().eastAsian() && atom.glyph().boldAdvance() > 0 && a.glyph().em() != atom.glyph().em()
                            || placed.extra(i) != spacing
                            || a.tracking(text) != tracking
                            || i > runStart && (a.inset() > 0 || row.get(i - 1).tail() > 0)
                            || i > runStart && placed.before(i) != 0) break;
                    if (origins != null) origins.mark(placed.order(), i, x, wraps, style);
                    if (numberBounds != null) numberBounds.include(a, x);
                    if (a.shape() == null) value.appendCodePoint(a.code());
                    else value.append(a.shape().encoded().token());
                    if (text.style().decoration().emphasis() != Emphasis.NONE && !writing.vertical()
                            && !a.space() && a.glyph().em() > 0 && !Character.isSpaceChar(a.code())) {
                        float center = x + a.inset() + text.style().advance(a.glyph().em()) / 2;
                        runs.add((c, l, y) -> c.emphasis(text.style(), l + center, y + baseline));
                    }
                    x += a.width() + spacing;
                    i++;
                }
                String run = value.toString();
                float end = x - row.get(i - 1).tail();
                // 压缩量在下一字起笔前扣除，空白的下划线和底纹也应停在该处。
                if (!rtl && frame == null && row.get(i - 1).space() && placed.reduction(i - 1) > 0) {
                    end = Math.max(offset, end - placed.reduction(i - 1));
                }
                // 尾空格仍按原宽推进，底纹和下划线只延伸到可用行宽。
                if (!rtl && i > trailing && text.style().paintsSpaces()) {
                    end = Math.max(offset, Math.min(end, width - style.right()));
                }
                float w = end - offset;
                boolean decorated = !omitRules || (rtl ? runStart >= trailing : runStart < trailing);
                var drawStyle = Character.isSpaceChar(atom.code()) ? text.style().forSpace(decorated) : text.style();
                // 固定行距从行底回推字面基线。降部先截取到 1/4096 磅，再对齐绘制网格。
                float inkBaseline = exact && !turn && atom.glyph().boldAdvance() > 0
                        ? h - PageUnits.nearestDot(gridHeight(h - baseline)) : baseline;
                if (frame != null) frame.include(atom, inkBaseline - drawStyle.rise());
                boolean shaded = !drawStyle.shading().isEmpty() && bandHeight > 0 && w > 0;
                boolean ruled = drawStyle.underline() || drawStyle.strike();
                if (shaded || ruled) {
                    if (backgrounds == null) {
                        backgrounds = new TextBackgrounds();
                        runs.add(textStart, backgrounds);
                    }
                    if (shaded) backgrounds.bands.add(new TextBackgrounds.Band(drawStyle, offset, bandTop, w, bandHeight));
                }
                var layer = backgrounds;
                int nextBand = ruled ? layer.bands.size() : -1;
                if (!ruled && !turn) {
                    runs.add(new TextLine.Run(run, atom.glyph(), drawStyle, text.link(), offset, inkBaseline, w,
                            tracking + spacing));
                } else {
                    runs.add((c, l, y) -> c.lineText(run, atom.glyph(), drawStyle, text.link(), l + offset,
                            y + inkBaseline, w, tracking + spacing, turn,
                            nextBand < 0 ? null : layer.cover(nextBand, l, y, offset, w)));
                }
            } else {
                // 不跨图片、制表符、公式等非正文对象移动底纹。
                if (origins != null) origins.mark(placed.order(), i, x, wraps, style);
                textStart = -1;
                // 编号后缀使用合成制表符，没有正文制表位。只延续编号本身的底色。
                if (markerEnd > 0 && i == (rtl ? row.size() - markerEnd : markerEnd - 1)
                        && atom.width() > 0 && p.marker().suffix().equals("tab")
                        && p.marker().picture() == null && !p.marker().style().shading().isEmpty()) {
                    runs.add((c, l, y) -> c.textBackground(p.marker().style(), l + offset, y + bandTop,
                            atom.width(), bandHeight));
                }
                if (atom.stop() != null && atom.item() instanceof Text t && atom.width() > 0) {
                    if (t.style().paintsSpaces()) {
                        runs.add((c, l, y) -> c.inlineBand(t.style().forSpace(), t.link(), l + offset,
                                y + baseline, atom.width(), y + bandTop, bandHeight));
                    }
                    leader(runs, atom.stop().leader(), t, x, baseline, Math.min(width, atom.width()));
                }
                var item = atom.item();
                if (atom.inline() != null) {
                    var inline = atom.inline();
                    if (frame != null) frame.include(inline, baseline);
                    // 公式首项的底纹通行，式内异色由公式绘制器叠加。
                    if (item instanceof Equation eq && !eq.legacy() && !eq.style().shading().isEmpty())
                        runs.add((c, l, y) -> c.fill(l + offset, y + bandTop, atom.width(), bandHeight, eq.style().shading()));
                    runs.add((c, l, y) -> inline.painter().draw(c, l + offset, y + baseline));
                } else if (Objects.requireNonNull(item) instanceof DrawingRun run) {
                    addWrap(wraps, run.drawing(), style, offset);
                    var inline = (InlineDrawing) atom.content();
                    PageContent.add(requests, run.drawing(), run.drawing().anchor() == null ? inline.scale() : 1);
                    var paint = run.style();
                    if (atom.inlinePicture() && (paint.underline() || paint.strike() || !paint.shading().isEmpty())) {
                        runs.add((c, l, y) -> c.inlineBand(paint, "", l + offset, y + baseline,
                                atom.width(), y + bandTop, bandHeight));
                    }
                    runs.add(inline.painter(offset, baseline, h, width, style, exact));
                } else if (item instanceof CheckBox box) {
                    runs.add((c, l, y) -> c.checkBox(box, l + offset, y + baseline,
                            atom.width(), atom.glyph().ascent() * atom.size(), y + bandTop, bandHeight));
                } else if (item instanceof FormControl field) {
                    float top = baseline - field.style().rise() + (field.flowText() && field.multiline()
                            ? -atom.glyph().ascent() * atom.size() : atom.glyph().descent() * atom.size() - atom.height());
                    var widget = new PageContent.Widget(field, atom.width(), atom.height());
                    requests.add(widget);
                    runs.add((c, l, y) -> c.form(widget, l + offset, y + top));
                } else if (item instanceof HorizontalRule rule) {
                    float top = (exact ? origin : h - below) - rule.lift() - rule.height();
                    runs.add((c, l, y) -> c.horizontalRule(l + offset, y + top, atom.width(), rule));
                } else if (item instanceof NoteRule rule) {
                    var pen = new Edge(Math.max(.5f, atom.size() / 20), rule.style().color());
                    float at = baseline - atom.size() / 4;
                    runs.add((c, l, y) -> c.stroke(l + offset, y + at,
                            l + offset + atom.width(), y + at, pen));
                }
                x += atom.width();
                if (placed.distribute() && fixedText(atom)) {
                    float gap = placed.extra(i);
                    // 新版定宽组的字符框不含组外间距，旧版字符框一直画到下一字。
                    if (frame != null && style.punctuation().modern()) afterFrame = gap;
                    else x += gap;
                }
                i++;
            }
        }
        if (frame != null) {
            x += placed.frameTail();
            if (!rtl && trailing < row.size()) x = Math.min(x, width - style.right() - frame.border.extent());
            frame.finish(runs, x);
        }
        if (origins != null) origins.finish(placed.x(), x, wraps, style);
        Painter line = new TextLine(runs, style, numbers, numberBounds, origin, tabOrigin, width, h, spare, rtl);
        if (height.labelAbove() > 0 && p.marker().picture() == null && p.initial() == null && p.formInlines() == null
                && p.inlines().stream().allMatch(Bookmark.class::isInstance)
                && style.shading().isEmpty() && p.marker().style().shading().isEmpty())
            line = new PdfLines.LabelOnly(line, origin, height.labelAbove(), height.labelBelow());
        return new Box(h, line, notes, bookmarks, below, wraps, List.copyOf(requests));
    }

    static List<PdfLayout.LineAnchor> pending(List<Atom> row, ParagraphStyle style) {
        var wraps = new ArrayList<PdfLayout.LineAnchor>();
        for (var atom : row)
            if (atom.item() instanceof DrawingRun run) addWrap(wraps, run.drawing(), style, Float.NaN);
        return wraps;
    }

    private static void addWrap(List<PdfLayout.LineAnchor> wraps, Drawing d, ParagraphStyle style, float cursor) {
        if (d.anchor() != null && d.anchor().wrap() != null && !d.sideWrap()) {
            wraps.add(new PdfLayout.LineAnchor(d, style, cursor));
        }
    }

    private void leader(List<Painter> runs, String leader, Text text, float left, float baseline, float width)
            throws IOException {
        int cp = switch (leader) {
            case "dot", "middleDot" -> leader.equals("dot") ? '.' : '·';
            case "hyphen" -> '-';
            case "underscore", "heavy" -> '_';
            default -> -1;
        };
        if (cp < 0) return;
        var glyph = fonts.glyph(cp, text.style());
        var style = text.style();
        boolean align = !writing.turnEastAsian() && !style.fonts().rtl() && style.tracking() >= 0
                && glyph.nativeFace() && !glyph.simulateBold() && !glyph.symbol();
        float step = style.advance(glyph.em()) + (align ? style.tracking() + glyph.scaleAdjustment(style) : 0);
        if (step <= 0) return;
        String mark = Character.toString(cp);
        // 字体子集把进宽取到千分之一 em，按实际编码宽度补回长串前导符累积的偏差。
        float tracking = align && glyph.font() instanceof org.apache.pdfbox.pdmodel.font.PDType0Font
                ? step - style.advance(glyph.font().getStringWidth(mark) / 1000) : 0;
        runs.add((c, l, y) -> {
            float start = l + left;
            int count;
            if (align) {
                // 前导符按页面原点起的整字格布置。单元格、缩进和栏位的实际位置到绘制时才已知。
                double first = Math.ceil(start / (double) step);
                count = (int) (Math.floor((start + width) / (double) step) - first);
                start = (float) (first * step);
            } else {
                count = (int) (width / step);
                start += (width - count * step) / 2;
            }
            if (count > 0) c.text(mark.repeat(count), glyph, style, text.link(),
                    start, y + baseline, count * step, tracking);
        });
    }
}

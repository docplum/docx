package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.Placed;
import org.docplum.docx.internal.export.pdf.PdfLayout.Painter;
import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Marker;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.drawing.FixedPictureLine;
import org.docplum.docx.internal.model.text.ParagraphStyle;

import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.List;

/** 行内图的进宽、占行高度和绘制比例。断行舍入不能反过来拉伸图像。 */
record InlineDrawing(DrawingRun run, float width, float height, float scale, Insets effect)
        implements PdfLayout.InlineContent {
    // 无框文的平面图形作为一个整体缩放，画笔与路径必须使用相同比例。
    private static boolean outlined(Shape s) {
        return s.strokeOutline() && s.text() == null && s.orientation().degrees() == 0;
    }

    boolean scaleOutline() {
        return scale < 1 && run.drawing() instanceof Shape s && outlined(s);
    }

    // 与文字进宽、字素和字符网格一起定稿。断行前只测一次外沿，放缩、分页和绘制共用。
    static void resolve(List<Atom> items, ParagraphStyle style, float height, Fit fit) {
        for (int i = 0; i < items.size(); i++) {
            if (!(items.get(i).item() instanceof DrawingRun run)) continue;
            float limit = fit == null ? height : fit.limit(run);
            var e = margins(run.drawing(), limit, style, items, i);
            items.set(i, new Atom(measure(run, limit, e)));
        }
    }

    private static Insets margins(Drawing drawing, float limit, ParagraphStyle style, List<Atom> items, int i) {
        var e = drawing.effect();
        // 固定行距和独立图文框已有裁剪语义。文字或旋转图形还要由各自的框定位。
        if (drawing.anchor() != null || !(drawing instanceof Shape s) || !outlined(s) || !adjustable(style)) return e;
        var ink = ShapePath.shadowPath(s).paintedInsets(s);
        // 单幅图连笔画都放不进整栏时，缩放整个外沿。自然行的上下笔画不另加行距。
        if (extent(s, ink) > limit) return ink;
        int step = PdfText.drawingRtl(items, i, 0, style.rtl()) ? -1 : 1;
        float left = Math.max(e.left(), ink.left() - clearance(items, i, -step));
        float right = Math.max(e.right(), ink.right() - clearance(items, i, step));
        return new Insets(e.top(), right, e.bottom(), left);
    }

    // 描边旁若有字面，只为已有空白不足的部分让位。书签和浮图锚点不占进宽。
    private static float clearance(List<Atom> items, int origin, int step) {
        float gap = 0;
        for (int i = origin + step; i >= 0 && i < items.size(); i += step) {
            var item = items.get(i);
            if (item.hardBreak() || item.tab()) break;
            if (item.item() instanceof DrawingRun r && r.drawing().anchor() == null) break;
            if (item.width() == 0) continue;
            if (!item.ignorableSpace()) return gap;
            gap += item.width();
        }
        return Float.POSITIVE_INFINITY;
    }

    private static float extent(Drawing drawing, Insets effect) {
        return drawing.height() + effect.top() + effect.bottom();
    }

    private static InlineDrawing measure(DrawingRun run, float availableHeight, Insets e) {
        var drawing = run.drawing();
        if (drawing.anchor() != null) return new InlineDrawing(run, 0, 0, 0, Insets.ZERO);
        float w = drawing.width() + e.left() + e.right();
        float h = extent(drawing, e);
        // 横向可以延伸至纸边。超高图片按可用高度缩放；组合内文字仍按原图框排字。
        float scale = Math.min(1, availableHeight / Math.max(1, h));
        if (scale < 1 && drawing instanceof Group group && !group.scaled()
                && group.children().stream().anyMatch(item -> item.drawing() instanceof Shape s && s.text() != null)) {
            return new InlineDrawing(run, w, h * scale, 1, e);
        }
        // 按每幅图自己的 EMU 尺寸取完整缇。效果外扩量单独加入，不能在整行求和后才取整。
        if (scale == 1 && drawing instanceof Picture && drawing.width() >= .05f) {
            float twips = (Math.round(drawing.width() * 12700d) / 635) / 20f;
            w = twips + e.left() + e.right();
        }
        return new InlineDrawing(run, w * scale, h * scale, scale, e);
    }

    // 留白只交给当前片段中的这一行。同一个源图在表头等位置可以出现多次。
    static Box imageLine(Box line, float blank, boolean first) {
        if (blank == 0 && !first) return line;
        return line.decorated(line.height(), (canvas, x, y) ->
                canvas.imageLine(line, x, y, blank, first), line.leadingBelow());
    }

    // 行内画布从本行基线向上展开。只借用这一页、这一栏已经排下的连续空段和段距。
    // 回排或拆分可能改写行序。提交框与源行不再一一对应时，到此为止。
    static float blankStart(BodyIndex index, List<Band> lines, int i, int block,
                            List<Placed> content, int column, float top) {
        int first = index.range(block).start();
        for (int k = content.size() - 1; k >= 0 && i > 0 && block > first; k--) {
            var previous = lines.get(--i);
            var placed = content.get(k);
            if (placed.column() != column || placed.box() != previous.box()
                    || placed.y() + placed.box().height() > top + .001f) break;
            var row = index.binding(previous);
            if (row == null || row.block() != --block) break;
            var fixed = FixedPictureLine.of(row.paragraph());
            if (fixed == null || fixed.picture() != null) break;
            top = placed.y();
        }
        return top;
    }

    static boolean canFit(Paragraph paragraph) {
        if (!adjustable(paragraph.style())) return false;
        for (var item : paragraph.inlines()) {
            if (item instanceof DrawingRun run && run.drawing().anchor() == null) return true;
        }
        return paragraph.marker().picture() != null;
    }

    private static boolean adjustable(ParagraphStyle style) {
        return !style.rule().equals("exact") && !style.floatingFrame();
    }

    // 图高和同行下伸量共同决定是否能进整栏。先按正常比例断行，再只调整实际超高行中的图。
    // 调整后图宽也会变化，必须整段重测，让断点、注号和图文位置一起更新。
    static final class Fit {
        private record Limit(int start, int end, float height) {}

        private final ParagraphStyle style;
        private final float height;
        private final float margin;
        private IdentityHashMap<DrawingRun, Limit> limits;
        private boolean changed;
        private DrawingRun natural;

        Fit(ParagraphStyle style, float height, float margin) {
            this.style = style;
            this.height = height;
            this.margin = margin;
        }

        float limit(DrawingRun run) {
            var prior = limits == null ? null : limits.get(run);
            return prior == null ? height : prior.height;
        }

        Box line(Box box, float displaced, List<Atom> atoms, int start, int end, boolean single) {
            // 先量图和同行文字本身。整行让位属于当前页栏，不能据此缩图，也不能跳过图高检查。
            float required = box.fitHeight() - displaced;
            if (required < height - .01f) return box;
            InlineDrawing image = null;
            for (int i = start; i < end; i++) {
                if (!(atoms.get(i).content() instanceof InlineDrawing item)) continue;
                var d = item.run.drawing();
                if (d.anchor() != null && d.anchor().wrap() == null) continue;
                if (image != null || d.anchor() != null || !(d instanceof Picture || d instanceof Shape s && s.text() == null))
                    return box;
                image = item;
            }
            if (image == null) return box;
            float extra = required - height;
            // 下页边只借给单独成段且没有脚注的图。保留实体高度，只改分页时的占高。
            if (single && margin > 0 && box.notes().isEmpty()) {
                if (image.scale < 1 && extent(image.run.drawing(), image.effect) <= height + margin) natural = image.run;
                if (extra > .01f && extra <= margin + .01f)
                    return box.resized(box.height(), box.height() - height);
            }
            if (extra <= .01f) return box;
            // 缩窄后，后一行的大号文字或脚注可能进入这一行。只有断点变化才需要再次求高。
            // 同行约束已经算过，文字或最小行距自身放不下时不能通过无限缩图来化解。
            var prior = limits == null ? null : limits.get(image.run);
            if (prior != null && prior.start == start && prior.end == end) return box;
            float next = image.height - LineHeight.excess(style, required, box.leadingBelow(), height);
            if (next > 0 && next < image.height && (prior == null || next < prior.height)) {
                if (limits == null) limits = new IdentityHashMap<>();
                limits.put(image.run, new Limit(start, end, next));
                changed = true;
            }
            return box;
        }

        ParagraphPlan measure(Measure measure) throws IOException {
            var normal = measure.at(this);
            if (natural != null) {
                // 试回原尺寸。增宽挤出新行或实体仍放不下时，舍弃整次试排。
                var expanded = new Fit(style, height, margin);
                expanded.limits = new IdentityHashMap<>();
                expanded.limits.put(natural, new Limit(-1, -1, height + margin));
                var original = measure.at(expanded);
                if (original.bands().size() == 1 && Lists.first(original.bands()).box().fitHeight() <= height + .01f)
                    return original;
            }
            while (changed) {
                changed = false;
                normal = measure.at(this);
            }
            return normal;
        }
    }

    @FunctionalInterface
    interface Measure {
        ParagraphPlan at(Fit fit) throws IOException;
    }

    static InlineDrawing bullet(Marker marker, float width, float height) {
        float scale = Math.min(marker.pictureScale(width), height / marker.pictureHeight());
        var run = new DrawingRun(marker.pictureForScale(scale), marker.style());
        return new InlineDrawing(run, marker.pictureWidth() * scale, marker.pictureHeight() * scale, scale, run.drawing().effect());
    }

    // 单独成行的图片只在缩紧后仍能容纳图像和阴影时跟随基线移动。
    boolean fitsAbove(float baseline) {
        if (scale != 1 || run.position() != 0 || !(run.drawing() instanceof Picture pic)
                || pic.appearance() != null && pic.appearance().extendsFrame()
                || pic.orientation().degrees() != 0 || pic.frame().border().width() > 0 || pic.frame().sides() != null) return false;
        float below = pic.effect().bottom();
        float above = baseline - below - pic.height();
        if (below < 0 || above < 0) return false;
        var shadow = pic.shadow();
        if (shadow == null) return true;
        float top = shadow.top(pic.height());
        return above + top >= shadow.blur()
                && top + pic.height() * Math.abs(shadow.scaleY()) + shadow.blur() <= pic.height() + below;
    }

    // Word 将行内矢量描边按基线定位，固定行高只控制进给。若混有位图、文字或填充，仍保护前行。
    private static boolean outlineOnly(Drawing drawing) {
        if (drawing instanceof Group group)
            return group.children().stream().allMatch(c -> outlineOnly(c.drawing()));
        return drawing instanceof Shape shape && shape.strokeOutline() && shape.text() == null
                && shape.fill().isEmpty() && shape.gradient() == null && shape.shadow() == null
                && shape.glow() == null && (shape.path() == null || shape.path().details().isEmpty());
    }

    Painter painter(float offset, float baseline, float lineHeight, float columnWidth, ParagraphStyle style, boolean exact) {
        var drawing = run.drawing();
        if (drawing.anchor() != null) {
            return (c, l, y) -> c.anchored(drawing, l + offset, y, l, columnWidth, style);
        }
        var e = effect;
        float top = baseline - run.position() - height + e.top() * scale;
        float drawWidth = drawing.width() * scale;
        float drawHeight = drawing.height() * scale;
        Painter image = (c, l, y) -> c.inline(this, l + offset + e.left() * scale, y + top);
        float bottom = top + drawHeight;
        // 即使外框未超出，外置描边也可能跨行。旋转图的两角可以横向伸出。
        boolean rotated = drawing instanceof Picture pic && pic.frame().clipAtLine();
        float pen = drawing instanceof Picture pic && !pic.frame().centered()
                && pic.shadow() == null && pic.orientation().degrees() == 0
                && !run.overBlankLines() && top >= 0 && bottom <= lineHeight ? pic.frame().border().width() : 0;
        boolean overflow = pen > 0 && (top < pen || bottom + pen > lineHeight);
        if (rotated || overflow || exact && (top < 0 && !run.overBlankLines() || bottom > lineHeight)
                && !outlineOnly(drawing)) {
            var inline = new Box(lineHeight, image);
            float side = rotated ? Math.max(drawWidth, drawHeight) : pen;
            float clipWidth = drawWidth + (e.left() + e.right()) * scale + 2 * side;
            boolean above = exact && !rotated && !overflow && top < 0 && bottom + e.bottom() * scale <= lineHeight + .001f;
            return (c, l, y) -> {
                if (above && c.clearAbove(l + offset, y, clipWidth, e.top() * scale - top)) image.draw(c, l, y);
                else c.clipped(inline, l, y, l + offset - side, y, clipWidth, lineHeight);
            };
        }
        return image;
    }
}

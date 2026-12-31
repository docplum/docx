package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.layout.floating.AnchorPosition;
import org.docplum.docx.internal.layout.table.CellArea;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.drawing.FixedPictureLine;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.BottomHyphen;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** 排版先测量再绘制。最终落页的对象携带页码和框文的定稿请求。 */
final class PdfLayout {
    private PdfLayout() {}

    @FunctionalInterface
    interface Painter {
        void draw(PdfCanvas canvas, float x, float top) throws IOException;
    }

    // 正文按段落方向定位。独立公式确定物理起点后，行内不能再次按段落方向倒序。
    record LinePosition(String alignment, float left, boolean rtl, LineTabs tabs) {
        LinePosition(String alignment, float left, boolean rtl) {
            this(alignment, left, rtl, LineTabs.LINE);
        }
    }

    sealed interface InlineContent permits InlineBox, InlineDrawing, PdfText.Label {}

    // 公式和组合文字以基线为原点，与从行顶开始的块级 Box 区分。
    record InlineBox(float width, float up, float down, Painter painter) implements InlineContent {
        static final InlineBox EMPTY = new InlineBox(0, 0, 0, (c, x, y) -> {});
        float height() { return up + down; }
    }

    // 段落样式决定旧版栏缩进，字符锚点还需要本行已经排出的进宽。
    record LineAnchor(Model.Drawing drawing, ParagraphStyle style, float cursor, float cellTop, boolean cell) {
        LineAnchor(Model.Drawing drawing, ParagraphStyle style, float cursor) {
            this(drawing, style, cursor, 0, false);
        }
        LineAnchor translated(float x, float y) {
            return cell ? new LineAnchor(drawing, style, cursor + x, cellTop + y, true) : this;
        }
    }

    // 当前段已经为浮表让出的距离，按段锚和行锚分别保留到换页换栏。
    record AnchorAdvance(float paragraph, float lines) {
        static final AnchorAdvance NONE = new AnchorAdvance(0, 0);
    }

    // 单独落位的浮图保留自身参照系，页内对齐可以直接从最终落位读取。
    record PositionedDrawing(Model.Drawing drawing) implements Painter {
        @Override public void draw(PdfCanvas canvas, float x, float top) throws IOException {
            canvas.positioned(canvas.content.resolved(drawing), x, top);
        }
    }

    // 浮图只挂到含锚点的行。空清单的行仍可能是本页、本栏的段首。
    record AnchoredLine(Object group, List<Model.Drawing> drawings, Box text, float indent,
                        float paragraphShift, float lineShift, AnchorAdvance advance, float after,
                        boolean retainParagraphOrigin, float width, ParagraphStyle style,
                        java.util.Map<Model.Drawing, Float> origins) implements Painter {
        AnchoredLine positioned(Box content, float paragraph, float line, AnchorAdvance prior) {
            return new AnchoredLine(group, drawings, content, indent, paragraph, line, prior, after,
                    retainParagraphOrigin, width, style, origins);
        }

        @Override public void draw(PdfCanvas canvas, float x, float top) throws IOException {
            canvas.anchored(this, x, top);
            text.draw(canvas, x, top);
        }
    }

    // 分节对齐和普通绘制共用相同的段首。每页从空状态开始，换栏或分页符后重新取首行。
    static final class AnchorCursor {
        private Object group;
        private float column, paragraphTop, lineTop, lineBottom;
        private AnchorAdvance advance = AnchorAdvance.NONE;
        private AnchoredLine line;

        void enter(AnchoredLine current, float x, float top, float before) {
            line = current;
            float anchor = top - before;
            lineBottom = top + current.text().height() + current.after();
            if (group != current.group() || column != x) {
                group = current.group();
                column = x;
                // 被浮表推至表底的是文字行，原段首仍是段落相对锚的纵向基准。
                advance = current.advance();
                paragraphTop = anchor - advance.paragraph() + (current.retainParagraphOrigin() ? 0 : current.paragraphShift());
            }
            lineTop = anchor + current.lineShift() - advance.lines();
        }

        Model.Point origin(AnchorPosition.Frame frame, Model.Drawing source, Model.Drawing drawing) {
            float x = column + line.indent();
            Float previous = line.origins().isEmpty() ? null : line.origins().get(source);
            float inline = previous == null ? line.style().left() : previous;
            return frame.textOrigin(drawing, x, line.width(), x, paragraphTop, lineTop, lineBottom, inline, line.style());
        }
    }

    record Box(float height, Painter painter, List<Model.Note> notes, List<Model.Bookmark> bookmarks, float leadingBelow,
               List<LineAnchor> wraps, List<PageContent.Request> requests) {
        Box(float height, Painter painter) { this(height, painter, List.of(), List.of(), 0, List.of(), List.of()); }

        // 改变占高或装饰边框时，保留段落所携带的全部内容。切片则由实际入片的子块重新组合。
        Box resized(float extent, float below) {
            return new Box(extent, painter, notes, bookmarks, below, wraps, requests);
        }

        Box decorated(float extent, Painter layer, float below) {
            return new Box(extent, layer, notes, bookmarks, below, wraps, requests);
        }

        // 段框只装饰文字，锚点留在外层供最终落位和分散对齐使用。行底包括上框，不含下框。
        Box framed(float extent, float above, Function<Box, Painter> frame) {
            if (!(painter instanceof AnchoredLine a)) return decorated(extent, frame.apply(this), leadingBelow);
            var text = a.text().decorated(above + height, frame.apply(a.text()), leadingBelow);
            var layer = a.positioned(text, a.paragraphShift(), a.lineShift(), a.advance());
            return decorated(extent, layer, leadingBelow);
        }

        static Box positioned(Model.Drawing drawing) {
            return new Box(0, new PositionedDrawing(drawing), List.of(), List.of(), 0, List.of(),
                    PageContent.drawing(drawing, 0));
        }

        static Box cellAnchor(Model.Drawing drawing, CellArea.Horizontal position, float dy, float available) {
            return new Box(0, (c, x, top) -> c.positioned(c.content.resolved(drawing), x + position.at(c.oddPage), top + dy),
                    List.of(), List.of(), 0, List.of(), PageContent.cellDrawing(drawing, available));
        }

        // 页尾可以舍去自动多倍行距带来的额外下留白，段内仍按完整行高推进。
        float fitHeight() { return height - leadingBelow; }

        // 随锚段绘制的无环绕图也登记在 wraps 中，只参与定位和格内垂直对齐。
        boolean hasWrapping() {
            for (var mark : wraps) if (mark.drawing().anchor().wrap() != null) return true;
            return false;
        }
        static final Box EMPTY = new Box(0, (c, x, y) -> {});
        Box offset(float dx, float dy) {
            if (dx == 0 && dy == 0) return this;
            var moved = wraps;
            for (int i = 0; i < wraps.size(); i++) {
                var mark = wraps.get(i);
                if (!mark.cell()) continue;
                if (moved == wraps) moved = new ArrayList<>(wraps);
                moved.set(i, mark.translated(dx, dy));
            }
            return new Box(Math.max(0, height + dy), (canvas, x, y) -> draw(canvas, x + dx, y + dy),
                    notes, bookmarks, leadingBelow, moved, requests);
        }

        Box overlay(Box other) {
            if (this == EMPTY) return other;
            if (other == EMPTY) return this;
            return new Box(Math.max(height, other.height), (canvas, x, y) -> {
                draw(canvas, x, y);
                other.draw(canvas, x, y);
            }, concat(notes, other.notes), concat(bookmarks, other.bookmarks), 0, concat(wraps, other.wraps),
                    concat(requests, other.requests));
        }

        static <T> List<T> concat(List<T> a, List<T> b) {
            if (a.isEmpty()) return b;
            if (b.isEmpty()) return a;
            var items = new ArrayList<>(a);
            items.addAll(b);
            return List.copyOf(items);
        }

        void draw(PdfCanvas canvas, float x, float y) throws IOException {
            painter.draw(canvas, x, y);
        }
    }

    record Placed(Box box, float x, float y, float before, int column, float clearance) {
        Placed(Box box, float x, float y, float before, int column) { this(box, x, y, before, column, 0); }
        Placed(Box box, float x, float y, float before) { this(box, x, y, before, 0); }
        Placed(Box box, float x, float y) { this(box, x, y, 0); }

        // 游标已经消费的侧绕净空没有文字。正文或表片只从实际行顶开始挡住后来的对象。
        float contentTop() { return y + clearance; }
        float contentBottom() { return y + box.fitHeight(); }

        void draw(PdfCanvas canvas, float left, float top) throws IOException {
            float previous = canvas.before;
            canvas.before = before;
            try {
                box.draw(canvas, x + left, y + top);
            } finally {
                canvas.before = previous;
            }
        }
    }

    record Cut(Band first, Band rest, float minimum) {}

    @FunctionalInterface
    interface Splitter {
        Cut split(float room, boolean force, float space) throws IOException;
    }

    // 换栏后的可见边框可能改变行高，拆行也必须使用新的尺寸。
    record Start(Box box, Splitter splitter, float bottomReserve, Box repeat) {
        Start(Band row, Box repeat) {
            this(row.box(), row.splitter(), row.bottomReserve(), repeat);
        }
    }

    @FunctionalInterface
    interface ColumnStart {
        Start measure(float space) throws IOException;
    }

    // before 是格内前一浮动对象造成的让位，below 是本行锚定对象伸出行框的高度。
    // 两者都不属于段距，不能在续格中按段前、段后距互相抵消。
    // artBelow 是无环绕图像超出行底的高度。它只参与对齐，不预留绕排空间，也不增加行高。
    // clears 是锚行的排斥约束。后文须越过伸出量才可落在同片，续片只继承真正的段后距。
    record CellSpace(float before, float below, CellWrap.Nested nested, FixedPictureLine fixedLine, float artBelow,
                     boolean clears) {
        CellSpace(float before, float below, CellWrap.Nested nested, FixedPictureLine fixedLine, float artBelow) {
            this(before, below, nested, fixedLine, artBelow, false);
        }

        CellSpace clearBelow() {
            return new CellSpace(before, below, nested, fixedLine, artBelow, true);
        }
        static final CellSpace NONE = new CellSpace(0, 0, null);

        CellSpace(float before, float below, CellWrap.Nested nested) {
            this(before, below, nested, null, 0);
        }

        CellSpace withBefore(float value) {
            return new CellSpace(value, below, nested, fixedLine, artBelow, clears);
        }

        CellSpace withBelow(float value) {
            return new CellSpace(before, value, nested, fixedLine, artBelow, clears);
        }

        CellSpace withArt(float overhang) {
            return new CellSpace(before, below, nested, fixedLine, overhang, clears);
        }

        static CellSpace of(float before, float below) {
            return before <= 0 && below <= 0 ? NONE : new CellSpace(Math.max(0, before), Math.max(0, below), null);
        }

        CellSpace framed(float bottom) {
            if (bottom <= 0 || below == 0 && artBelow == 0) return this;
            return new CellSpace(before, Math.max(0, below - bottom), nested, fixedLine, Math.max(0, artBelow - bottom), clears);
        }
    }

    // 同页约束先选出合法断点。断词只约束实际栏末这一行，不能把连续断词串成同页组。
    record LineEnd(boolean keepAtStart, BottomHyphen hyphen) {
        static final LineEnd FREE = new LineEnd(false, BottomHyphen.ALLOW);

        boolean moveLine() { return hyphen == BottomHyphen.MOVE_LINE; }

        boolean retryWord(float height, float room, float throughNext) {
            return hyphen == BottomHyphen.MOVE_WORD && height <= room + .01f && throughNext > room + .01f;
        }
    }

    /** 普通文字行整体分页。表格行可在单元格内拆分，repeat 是跨页时的表头。 */
    record Band(Box box, float before, float after, boolean pageBefore, Model.Break advance,
                boolean keepNext, Box repeat, Splitter splitter, ColumnStart columnStart,
                float bottomReserve, CellSpace cellSpace, LineEnd lineEnd) {
        // 每批行最多交给一个宿主。按块重排的格与页边内容还需要同一时刻的行号。
        sealed interface Target permits BodyIndex, CellWrap, FootnoteLine.Builder, PdfMargin.Sources {
            default void startBlock(int block, int row) {}
        }

        Band(Box box, float before, float after, boolean pageBefore, Model.Break advance,
             boolean keepNext, Box repeat, Splitter splitter, ColumnStart columnStart,
             float bottomReserve, CellSpace cellSpace) {
            this(box, before, after, pageBefore, advance, keepNext, repeat, splitter, columnStart, bottomReserve, cellSpace, LineEnd.FREE);
        }
        // 页底的共边补偿只参与断点判断，不是留在前页内的浮动内容。
        Band(Box box, float before, float after, boolean pageBefore, Model.Break advance,
             boolean keepNext, Box repeat, Splitter splitter, ColumnStart columnStart, float bottomReserve) {
            this(box, before, after, pageBefore, advance, keepNext, repeat, splitter, columnStart, bottomReserve, CellSpace.NONE);
        }
        Band(Box box, float before, float after, boolean pageBefore, Model.Break advance,
             boolean keepNext, Box repeat, Splitter splitter) {
            this(box, before, after, pageBefore, advance, keepNext, repeat, splitter, null, 0);
        }
        float fitHeight() { return box.fitHeight() + bottomReserve; }

        private boolean emptyColumnEnd() {
            return advance == Model.Break.COLUMN && box.fitHeight() == 0;
        }

        float gapAfter(float prior) { return Math.max(prior, before) + cellSpace.before(); }

        // 段首分栏符不把本段段前距加到原栏。新版仍占一行，旧版零高标记的前段余量由换栏时结算。
        float entryGap(float prior, float room, boolean separated) {
            if (!emptyColumnEnd()) return separated ? prior + before + cellSpace.before() : gapAfter(prior);
            return cellSpace.before() + (leadingBreak() || prior + cellSpace.before() > room ? 0 : prior);
        }
        // 已由本行段后距覆盖的伸出量不另推进，下一段仍按真实段距相抵。
        float clearance() { return cellSpace.clears() ? Math.max(0, cellSpace.below() - after) : 0; }
        float cellEnd() { return Math.max(after, Math.max(bottomReserve, cellSpace.below())); }

        Band withCellSpace(CellSpace space) {
            return new Band(box, before, after, pageBefore, advance, keepNext, repeat, splitter,
                    columnStart, bottomReserve, space, lineEnd);
        }

        // 连续分节时上一段的段后距已推进纵坐标。试排和落栏都只补差额。
        float remainingBefore(float consumed) { return Math.max(0, before - consumed); }

        // 续排时，上一页已容纳的段后距仍要折抵当前段前距。
        Band continued(float previousAfter) {
            return new Band(box, remainingBefore(previousAfter), after, false, advance,
                    keepNext, repeat, splitter, columnStart, bottomReserve, cellSpace, lineEnd);
        }

        // 单条脚注或尾注的首段由注区起排，不继承段前分页。段内硬分页与后续段的显式分页仍有效。
        Band noteStart() {
            return pageBefore ? continued(0) : this;
        }

        Band withBox(Box content) { return withBox(content, bottomReserve); }

        Band withBox(Box content, float reserve) {
            return new Band(content, before, after, pageBefore, advance,
                    keepNext, repeat, splitter, columnStart, reserve, cellSpace, lineEnd);
        }

        Band atStart() throws IOException { return atStart(Float.POSITIVE_INFINITY); }

        Band atStart(float space) throws IOException {
            if (columnStart == null) return this;
            var start = columnStart.measure(space);
            return new Band(start.box(), before, after, pageBefore, advance,
                    keepNext, start.repeat(), start.splitter(), null, start.bottomReserve(), cellSpace, lineEnd);
        }

        Band(Box box, float before, float after, boolean pageBefore, boolean pageAfter, boolean keepNext, Box repeat) {
            this(box, before, after, pageBefore, pageAfter ? Model.Break.PAGE : Model.Break.LINE, keepNext, repeat, null);
        }
        boolean pageAfter() { return advance != Model.Break.LINE; }
        // 纯段首分栏符在新版占一行，但不切断前后两段的间距折抵。
        // 前置的无环绕图不占行宽，仍属本段内容。书签不影响段首。
        float remainingAtBreak(float previous) {
            if (advance == Model.Break.COLUMN) {
                if (!emptyColumnEnd() || box.painter() instanceof AnchoredLine) return 0;
            } else if (!leadingBreak()) return 0;
            return remainingBefore(previous);
        }

        boolean leadingBreak() {
            return box == Box.EMPTY && pageAfter() || emptyColumnEnd() && box.height() == 0;
        }

        // 段首分栏符在新版保留原栏占高，但不要求在原栏容纳文字。边框起算于首个内容行。
        static int firstContent(List<Band> lines, int start) {
            while (start + 1 < lines.size()) {
                var line = lines.get(start);
                if (!line.leadingBreak() && !line.emptyColumnEnd()) break;
                start++;
            }
            return start;
        }

        Cut cut(float room, boolean force) throws IOException {
            return cut(room, force, room);
        }
        // 文字能放下、外框放不下时，表格也可能需要拆行。
        boolean canCut(float room) {
            return splitter != null && room > 0 && room < box.height() + Math.max(0, bottomReserve);
        }
        // room 是内容断点，space 是含表框可用的高度。只有表内脚注的试排会将两者分开。
        Cut cut(float room, boolean force, float space) throws IOException {
            return canCut(room) ? splitter.split(room, force, space) : null;
        }
    }

    // 分片时重建。内容定位、留白和避让都取已选中的行，测量可见范围无需再排一次。
    record Stack(List<Placed> items) implements Painter {
        @Override public void draw(PdfCanvas canvas, float x, float top) throws IOException {
            for (var placed : items) placed.draw(canvas, x, top);
        }
    }

    static Box stack(List<Band> bands) { return stack(bands, false); }

    // 浮表夹在正文之间时需要同一组行坐标，不能分段叠放再推算段距。
    static float stackPositions(List<Band> bands, List<Placed> content) {
        float y = 0;
        float gap = 0, occupied = 0;
        float blank = 0;
        boolean first = true;
        for (var band : bands) {
            y += band.gapAfter(gap);
            // 每次拆格都重建当前片。只累计相邻固定空行，段距、避让和上一片的留白不结转。
            var box = band.box();
            var fixed = band.cellSpace().fixedLine();
            if (fixed != null && fixed.picture() == null) blank += box.height();
            else {
                if (fixed != null) box = InlineDrawing.imageLine(box, blank, first);
                blank = 0;
                first = false;
            }
            content.add(new Placed(box, 0, y, band.remainingBefore(gap) + band.cellSpace().before()));
            y += band.box().height();
            // 浮动对象可以伸出正文行，不推进后文。拆格时每片只占用本片中的对象。
            if (band.cellSpace().below() > 0) occupied = Math.max(occupied, y + band.cellSpace().below());
            y += band.clearance();
            gap = band.after();
        }
        return Math.max(y + gap, occupied);
    }

    static Box stack(List<Band> bands, boolean reverseColumns) {
        var content = new ArrayList<Placed>();
        float height = stackPositions(bands, content);
        if (reverseColumns) {
            // 逆序排列各列的横向位置，保持文本写入顺序、段距和书签顺序。
            content.replaceAll(p -> new Placed(p.box(), p.x(), height - p.y() - p.box().height(), p.before()));
        }
        return new Box(height, new Stack(content), bands.stream().flatMap(b -> b.box().notes().stream()).toList(),
                bands.stream().flatMap(b -> b.box().bookmarks().stream()).toList(), 0, List.of(),
                content.stream().flatMap(p -> p.box().requests().stream()).toList());
    }
}

package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.layout.floating.TextWrap.Clearance;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.text.ParagraphStyle.BottomHyphen;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** 单段未提交的行及其源区间。试排只产生结果，接纳时才替换正文索引。 */
record ParagraphPlan(int block, Paragraph paragraph, Space space, List<Band> bands, List<Row> rows, SideAnchors sides, ParagraphText shaped,
                     float height, boolean usesHeight, float imageMargin, float before, float after) {
    // atom 指向选定表单表示、整簇塑形后的源序列，包含书签和手动换行，不含插入的连字符。
    // 行数只决定编号、首行、孤行等策略，不参与恢复源位置。独立记录已消费的空行和锚点。
    record Cursor(int atom, int line, int region, int anchor, int hyphens, boolean clear, float dropCap) {
        static final Cursor START = new Cursor(0, 0, 0, 0, 0, false, 0);
    }

    record Space(float width, List<Exclusion> obstacles, float top, float preceding, float limit,
                 boolean retainParagraphOrigin) {
        Space(float width, List<Exclusion> obstacles, float top, float preceding, float limit) {
            this(width, obstacles, top, preceding, limit, false);
        }

        Space {
            obstacles = List.copyOf(obstacles);
        }

        static Space column(float width) {
            return new Space(width, List.of(), 0, 0, Float.POSITIVE_INFINITY);
        }

        Space withObstacles(List<Exclusion> areas) {
            return areas == obstacles ? this : new Space(width, areas, top, preceding, limit, retainParagraphOrigin);
        }

        Space at(float y) {
            return y == top ? this : new Space(width, obstacles, y, 0, limit);
        }
    }

    // displaced 是已经画入首行坐标的整行让位。不能把它当作文字本身不可拆的高度。
    record Row(Cursor start, Cursor end, float y, boolean constrained, boolean wholeWord, Clearance displaced) {}

    // 格内源位置参与行归属。只有横向定位试排收集一个字符的坐标，提交的行不带这次试排的障碍。
    record Markers(Set<DrawingRun> sources, Set<DrawingRun> lines, DrawingRun character) {
        static final Markers NONE = new Markers(Set.of(), Set.of(), null);
    }

    // 同一栏底的一次退词限制只约束当前行的源起点。移入另一个栏或接纳本行后失效。
    static final class Trial {
        final Cursor origin;
        private final int block;
        private final boolean wholeWord;
        ParagraphText shaped;
        boolean usesHeight;
        final InlineDrawing.Fit pictures;
        final Markers markers;
        boolean afterCharacter;
        boolean marks(DrawingRun source) { return markers.sources().contains(source); }
        private final List<Row> rows = new ArrayList<>();
        private List<SideAnchors.Mark> sides = List.of();

        void side(SideAnchors.Mark mark) {
            if (sides.isEmpty()) sides = new ArrayList<>();
            sides.add(mark);
        }

        private Trial(int block, Cursor origin, boolean wholeWord, ParagraphText shaped,
                      InlineDrawing.Fit pictures, Markers markers) {
            this.markers = markers;
            this.pictures = pictures;
            this.block = block;
            this.origin = origin;
            this.wholeWord = wholeWord;
            this.shaped = shaped;
        }

        boolean allowsHyphen(int line) {
            return !wholeWord || line != origin.line();
        }

        void append(Cursor end, BottomHyphen bottom, float y, boolean constrained, Clearance displaced) throws IOException {
            var start = end();
            boolean restricted = !allowsHyphen(start.line());
            if (end.line() != start.line() + 1 || end.atom() < start.atom()
                    || restricted && bottom == BottomHyphen.MOVE_WORD)
                throw new IOException("段落续排未推进 段 " + block + " 行 " + start.line()
                        + " 源 " + start.atom() + "→" + end.atom() + " 断字 " + bottom);
            rows.add(new Row(start, end, y, constrained, restricted, displaced));
        }

        Cursor end() { return rows.isEmpty() ? origin : Lists.last(rows).end(); }
        List<Row> rows() { return List.copyOf(rows); }
    }

    ParagraphPlan {
        if (bands.size() != rows.size() || rows.isEmpty())
            throw new IllegalStateException("段落 " + block + " 的行框和来源不匹配");
        bands = List.copyOf(bands);
        rows = List.copyOf(rows);
    }

    // 页域回排只保留尚未加边框、避让和页末约束的静态行。按源段对象区分同文段落。
    // 同一 PdfFlow 内字体、文字方向、表单模式不变。行内图片、动态域、注、制表位等不进入这个表。
    static final class Initial {
        private final IdentityHashMap<Paragraph, ParagraphPlan> known = new IdentityHashMap<>();

        ParagraphPlan lines(PdfLines layout, int block, Paragraph p, float height, float margin,
                            float before, float after, float width) throws IOException {
            var prior = known.get(p);
            // 纯文字行使用段落自身的字号、行距和网格，版心高度只参与后续落页。
            if (prior != null && prior.block() == block && prior.space.width() == width
                    && prior.before == before && prior.after == after) return prior;
            var plan = measure(layout, block, p, height, margin, before, after, Space.column(width), Cursor.START,
                    false, prior == null ? null : prior.shaped);
            if (plan.shaped != null && p.initial() == null && p.marker().picture() == null)
                known.put(p, plan);
            return plan;
        }

        void clear() { known.clear(); }
    }

    // 普通段、重排和图形避让均走这一条路径。图像复量也必须同时替换行框和断点。
    static ParagraphPlan measure(PdfLines layout, int block, Paragraph p, float height, float margin,
                                 float before, float after, Space space, Cursor start, boolean moveWord) throws IOException {
        return measure(layout, block, p, height, margin, before, after, space, start, moveWord, null);
    }

    static ParagraphPlan measure(PdfLines layout, int block, Paragraph p, float height, float margin,
                                 float before, float after, Space space, Cursor start, boolean moveWord,
                                 ParagraphText shaped) throws IOException {
        return compose(layout, block, p, height, margin, before, after, space, start, moveWord, shaped,
                false, false, Markers.NONE);
    }

    private static ParagraphPlan compose(PdfLines layout, int block, Paragraph p, float height, float margin,
                                         float before, float after, Space space, Cursor start, boolean moveWord,
                                         ParagraphText shaped, boolean inCell, boolean follows, Markers markers) throws IOException {
        InlineDrawing.Measure measure = pictures -> {
            var trial = new Trial(block, start, moveWord, shaped, pictures, markers);
            var lines = layout.compose(p, space, height, before, after, inCell, trial, follows);
            return new ParagraphPlan(block, p, space, lines, trial.rows(),
                    SideAnchors.bind(trial.sides, trial.rows, lines),
                    trial.shaped, height, trial.usesHeight || p.marker().picture() != null, margin, before, after);
        };
        if (!InlineDrawing.canFit(p)) return measure.at(null);
        float spare = start.line() == 0 && p.marker().isEmpty() ? margin : 0;
        return new InlineDrawing.Fit(p.style(), height, spare).measure(measure);
    }

    // 格内拆段只复用文字源位置。行框和避让量由新格片的障碍决定，格内行高及表单规则仍生效。
    static ParagraphPlan cell(PdfLines layout, int block, Paragraph p, float height, float before, float after,
                              Space space, Binding resume, boolean follows, Markers markers) throws IOException {
        return compose(layout, block, p, height, 0, before, after, space,
                resume == null ? Cursor.START : resume.cursor(), false,
                resume == null ? null : resume.shaped(), true, follows, markers);
    }

    // 改变障碍时复用源段距和塑形结果。不能从已避让的行框反推段前距。
    ParagraphPlan remeasure(PdfLines layout, Space target) throws IOException {
        var initial = Lists.first(rows);
        return measure(layout, block, paragraph, height, imageMargin, before, after, target,
                initial.start(), initial.wholeWord(), shaped);
    }

    ParagraphPlan withBands(List<Band> result) {
        return result == bands ? this : new ParagraphPlan(block, paragraph, space, result, rows, sides,
                shaped, height, usesHeight, imageMargin, before, after);
    }

    // 起点已含段前距。用经过避让的实际断行计算末行位置，分开正文边缘和下一段锚点。
    record Edge(float top, float end, float after) {
        static Edge of(List<Band> lines, int start, int count, float top) {
            var last = lines.get(start);
            for (int i = 1; i < count; i++) {
                var next = lines.get(start + i);
                top += last.box().height() + next.gapAfter(last.after());
                last = next;
            }
            return new Edge(top, top + last.box().height(), last.after());
        }

        float bottom() { return end + after; }
    }

    int first() { return Lists.first(rows).start().line(); }
    int count() { return first() + rows.size(); }

    // 段尾属于源块。侧绕图移出文字序列会改变 atom，重排也会改变行号。
    // 仅在段中断开时，才需要按未消费的字簇、强制断点和锚点区分不同后缀。
    record SourceEnd(int block, boolean paragraphEnd, int atom, int region, int anchor) {}

    // 单独保存下一行的断点，不让已提交的行引用整份废弃后缀。
    record Binding(int block, Paragraph paragraph, Space space, Row row, SideAnchors sides,
                   ParagraphText shaped, int absorbed, float height, boolean usesHeight) {
        Cursor cursor() { return row.start(); }
        int ordinal() { return cursor().line(); }
        float width() { return space.width(); }

        SourceEnd sourceEnd(int lineCount) {
            if (ordinal() + 1 == lineCount) return new SourceEnd(block, true, 0, 0, 0);
            var end = row.end();
            return new SourceEnd(block, false, end.atom(), end.region(), end.anchor());
        }

        // 显式换栏或超过原栏底后，后续行已经解除旧障碍。退词不得再把它们带回来。
        Space atLine() { return row.constrained() ? space.at(row.y()) : Space.column(width()); }

        boolean needsMeasure(float width, float height) {
            return width() != width || usesHeight && this.height != height;
        }

        boolean fits(Space target) {
            return !row.wholeWord() && width() == target.width()
                    && (!row.constrained() && target.obstacles().isEmpty() || atLine().equals(target));
        }
    }

    Binding binding(int i, int absorbed) {
        return new Binding(block, paragraph, space, rows.get(i), sides, shaped, absorbed, height, usesHeight);
    }
}

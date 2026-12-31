package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.Placed;
import org.docplum.docx.internal.export.pdf.PdfLayout.PositionedDrawing;
import org.docplum.docx.internal.layout.floating.AnchorPosition;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.section.Section;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** 分页定稿后分配栏内余量。正文可整体平移或只拉开段距，浮图按纵轴参照系跟随。 */
final class PageJustification {
    private record Row(int index, boolean start, float after) {}

    private record Picture(int index, int column, Drawing drawing, Point origin) {
        float bottom() { return origin.y() + drawing.height(); }
        boolean covers(float y) { return origin.y() < y - .01f && bottom() > y + .01f; }
    }

    private final PageExclusions exclusions;

    PageJustification(PageExclusions exclusions) {
        this.exclusions = exclusions;
    }

    private final List<Row> rows = new ArrayList<>();
    private Section firstSection;
    private boolean active, mixedSections;

    void add(int index, Section section, boolean start, float after) {
        active |= section.vertical().equals("both");
        if (firstSection == null) firstSection = section;
        mixedSections |= firstSection != section;
        rows.add(new Row(index, start, after));
    }

    record Offsets(float whole, float[] parts) {
        static final Offsets NONE = new Offsets(0, null);

        float at(int index) { return parts == null ? whole : parts[index]; }

        // 段尾标记和脚注跟随正文。最后绘制的对象可能是固定于纸面的浮图。
        float after(int count) { return whole != 0 || count == 0 ? whole : at(count - 1); }
    }

    static float shift(Section section, float end, float limit, PageFootnotes notes) {
        float room = Math.max(0, limit - notes.groupBottom(end, limit));
        return switch (section.vertical()) {
            case "bottom" -> room;
            case "center" -> room / 2;
            default -> 0;
        };
    }

    // 上下环绕保留在锚点行，侧绕图独立落位。两者都只移动相对段落或行的图。
    private static Offsets uniform(float shift, int count, List<Picture> pictures, Map<Drawing, Point> placed) {
        placed.replaceAll((drawing, origin) -> AnchorPosition.followsText(drawing)
                ? new Point(origin.x(), origin.y() + shift) : origin);
        float[] parts = null;
        for (var pic : pictures) {
            if (AnchorPosition.followsText(pic.drawing())) continue;
            if (parts == null) {
                parts = new float[count];
                Arrays.fill(parts, shift);
            }
            parts[pic.index()] = 0;
        }
        return new Offsets(shift, parts);
    }

    Offsets resolve(List<Placed> content, AnchorPosition.Frame frame, float bottom, Map<Drawing, Point> placed,
                    PageContent prepared, float shift) {
        // 连续分节共用单栏时整页分配。已经在同页分成几段栏区时，Word 保留各区的自然高度。
        boolean spread = active && (!mixedSections || rows.stream().allMatch(row -> content.get(row.index()).column() == 0));
        if (!spread && shift == 0) return Offsets.NONE;
        var pictures = new ArrayList<Picture>();
        for (int i = 0; i < content.size(); i++) {
            var part = content.get(i);
            if (part.box().painter() instanceof PositionedDrawing pic) {
                pictures.add(new Picture(i, part.column(), pic.drawing(), new Point(part.x(), part.y())));
            }
        }
        if (!spread) return uniform(shift, content.size(), pictures, placed);
        float[] shifts = new float[content.size()];
        int first = 0;
        while (first < rows.size()) {
            // 回排可能换栏，以已经定稿的行位置为准。
            int column = content.get(rows.get(first).index()).column();
            int end = first + 1;
            while (end < rows.size() && content.get(rows.get(end).index()).column() == column) end++;
            distribute(column, rows.subList(first, end), content, frame, bottom, placed, shifts, prepared, pictures);
            first = end;
        }
        return new Offsets(0, shifts);
    }

    private void distribute(int column, List<Row> lines, List<Placed> content, AnchorPosition.Frame frame, float bottom,
                            Map<Drawing, Point> placed, float[] shifts, PageContent prepared, List<Picture> pictures) {
        var spans = new ArrayList<Picture>();
        for (var pic : pictures) if (pic.column() == column) spans.add(pic);
        var cursor = new PdfLayout.AnchorCursor();
        for (var row : lines) {
            var part = content.get(row.index());
            if (!(part.box().painter() instanceof PdfLayout.AnchoredLine layer)) continue;
            cursor.enter(layer, part.x(), part.y(), part.before());
            for (var source : layer.drawings()) {
                var d = prepared.resolved(source);
                spans.add(new Picture(-1, column, d, cursor.origin(frame, source, d)));
            }
        }

        var last = Lists.last(lines);
        var tail = content.get(last.index());
        float extent = tail.y() + tail.box().height() + last.after();
        for (var pic : spans) extent = Math.max(extent, pic.bottom());
        if (extent >= bottom) return;

        // 跨越段界的图形锁住该处间距，避免把同一幅图旁边的说明拆开。
        var gaps = new ArrayList<Float>();
        float stepLimit = Float.POSITIVE_INFINITY;
        for (var row : lines) {
            if (row != Lists.first(lines) && row.start()) {
                float y = content.get(row.index()).y();
                if (spans.stream().noneMatch(pic -> pic.covers(y))) gaps.add(y);
            }
            shifts[row.index()] = gaps.size();
            if (!gaps.isEmpty()) {
                float room = exclusions.roomBelow(row.index(), content.get(row.index()));
                stepLimit = Math.min(stepLimit, room / gaps.size());
            }
        }
        if (gaps.isEmpty()) return;
        // 每行累积前面所有段间距，以最先触及浮表的行约束统一增量。
        float step = Math.min(stepLimit, (bottom - extent) / gaps.size());
        for (var row : lines) shifts[row.index()] *= step;
        for (var pic : spans) {
            if (!AnchorPosition.followsText(pic.drawing())) continue;
            var origin = pic.origin();
            float dy = step * gaps.stream().filter(y -> y <= origin.y() + .01f).count();
            if (pic.index() >= 0) shifts[pic.index()] = dy;
            else placed.put(pic.drawing(), new Point(origin.x(), origin.y() + dy));
        }
    }
}


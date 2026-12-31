package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.Column;
import org.docplum.docx.internal.model.section.Section.Columns;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 同页共享一条分隔线。脚注按阅读顺序排入各栏，以最高一栏的实际高度给正文留位。 */
record FootnoteColumns(Columns declared, List<Column> lanes) {
    static FootnoteColumns of(Columns text, Paper paper, FootnoteArea area, int requested, boolean legacy) {
        // 兼容模式 14 的脚注随引用栏单独排列，不参与新版页底平衡。
        if (legacy || requested == 1) return null;
        // 指定脚注栏数时 Word 按半英寸重建栏间距。零或省略才沿用正文栏和间距。
        var cols = requested > 1 ? new Columns(requested, 36, false, true, List.of()) : text;
        if (cols.count() < 2 || cols.narrowest(paper) <= 0) return null;
        return project(cols, paper, area);
    }

    // 分隔线从可写区边缘开始，文字栏从原栏边缘开始。不能在缩窄后的区域重新等分。
    private static FootnoteColumns project(Columns cols, Paper paper, FootnoteArea area) {
        var lanes = new ArrayList<Column>();
        for (int i = 0; i < cols.count(); i++) {
            float x = cols.left(paper, i);
            float start = Math.max(x, area.left());
            float span = Math.min(x + cols.width(paper, i), area.left() + area.width()) - start;
            if (span < .99f) continue;
            lanes.add(new Column(start - area.left(), span));
        }
        return lanes.isEmpty() ? null : new FootnoteColumns(cols, List.copyOf(lanes));
    }

    FootnoteColumns continued(Paper paper, FootnoteArea area) {
        return project(declared, paper, area);
    }

    float width() { return Lists.first(lanes).width(); }

    private record Part(float left, List<FootnoteLine> rows) {}

    // 一个试排同时给出可直接绘制的各栏和未接纳的源后缀。不能拿新宽度产生的行数去切旧行。
    record Plan(List<Part> parts, List<FootnoteLine> tail, float height, float nextHeight) {
        boolean contains(String mark) {
            if (tail.isEmpty()) return true;
            for (var part : parts)
                for (var row : part.rows()) if (mark.equals(row.key())) return true;
            return false;
        }

        List<FootnoteLine> accepted() {
            return parts.stream().flatMap(part -> part.rows().stream()).toList();
        }

        Box layout(Band divider) {
            var result = divider.box();
            for (var part : parts) {
                var column = FootnoteLine.stack(part.rows());
                result = result.overlay(column.offset(part.left(), divider.box().height()));
            }
            return result;
        }
    }

    // 沿用正文的段内孤行、段中不分页和段间同页关系。
    private record Cut(int end, float used, float next, boolean reached) {}

    private static Cut columnEnd(List<FootnoteLine> rows, float limit, String through) {
        float y = 0, gap = 0, used = 0;
        int end = 0;
        boolean seen = false;
        for (int i = 0; i < rows.size(); i++) {
            Band line = rows.get(i).band();
            y += line.gapAfter(gap) + line.box().height();
            gap = line.after();
            if (y + gap > limit) return new Cut(end, used, y + gap, false);
            seen |= through != null && through.equals(rows.get(i).key());
            boolean keep = line.keepNext() || i == 0 && line.lineEnd().keepAtStart();
            if (!keep || line.pageAfter() || i + 1 == rows.size()) {
                end = i + 1;
                used = y + gap;
                if (seen || line.pageAfter()) break;
            }
        }
        return new Cut(end, used, Float.POSITIVE_INFINITY, seen);
    }

    Plan fit(List<FootnoteLine> rows, float limit) throws IOException {
        return fit(rows, limit, null, null);
    }

    private Plan fit(List<FootnoteLine> rows, float limit, String through, FootnoteLine.Trial measures) throws IOException {
        var parts = new ArrayList<Part>();
        float used = 0, next = Float.POSITIVE_INFINITY;
        for (var lane : lanes) {
            if (rows.isEmpty()) break;
            rows = FootnoteLine.inColumn(rows, lane.width(), measures);
            var cut = columnEnd(rows, limit, through);
            next = Math.min(next, cut.next());
            int end = cut.end();
            if (end == 0) break;
            used = Math.max(used, cut.used());
            parts.add(new Part(lane.left(), rows.subList(0, end)));
            var last = rows.get(end - 1).band();
            rows = rows.subList(end, rows.size());
            if (cut.reached() || last.pageAfter()) break;
        }
        return new Plan(List.copyOf(parts), rows, used, next);
    }

    // 栏数不等于脚注数。预留时追踪最后一个引用的首组，正式接纳时追踪全部来源。
    // 断点随每一栏的真实宽度变化，不能预先按最窄栏断行后再平分行数。
    private Plan balance(List<FootnoteLine> rows, String through) throws IOException {
        var measures = new FootnoteLine.Trial();
        var best = fit(rows, Float.POSITIVE_INFINITY, through, measures);
        float low = 0, high = best.height();
        // 每个断点给出能复用当前排法的高度区间。区间内部没有新行可以入栏，
        // 不能只缩小浮点误差、却一再从同一游标重排后栏。
        while (high - low > .001f) {
            float mid = (low + high) / 2;
            if (mid == low || mid == high) break;
            var trial = fit(rows, mid, through, measures);
            if (trial.tail().isEmpty() || through != null && trial.contains(through)) {
                best = trial;
                high = trial.height();
            } else low = trial.nextHeight();
        }
        return best;
    }

    float minimum(List<FootnoteLine> rows, String last, float notice) throws IOException {
        var prefix = balance(rows, last);
        if (notice == 0 || prefix.tail().isEmpty()) return prefix.height();
        return Math.min(prefix.height() + notice, balance(rows, null).height());
    }

    Box layout(Band divider, List<FootnoteLine> rows) throws IOException {
        var balanced = balance(rows, null);
        if (balanced.tail().isEmpty()) return balanced.layout(divider);
        // 只有整注预估可能跨硬分页。实际提交会在分页符处收尾。
        return FootnoteLine.stack(divider, rows);
    }
}

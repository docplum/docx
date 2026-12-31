package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.layout.paragraph.ParagraphSpacing;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.Paragraph;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 脚注断点和正文共享字簇游标。栏宽变化时只重排尚未接纳的后缀，不能按旧行号截断。 */
record FootnoteLine(Band band, String key, Source source, ParagraphPlan.Binding origin) {
    // 各脚注独立断行，注首和上条注尾仍在同一文本流中判断同样式段距。按首次引用顺序，
    // 不按 XML 条目的 id 排序。分隔线和尾注不参与相邻判断，跨页或重排也不改写源段。
    record Spacing(float before, float after) {
        static Map<Paragraph, Spacing> of(List<Note> notes) {
            if (notes.size() < 2) return Map.of();
            var blocks = notes.stream().filter(n -> !n.end()).flatMap(n -> n.body().stream()).toList();
            var result = new IdentityHashMap<Paragraph, Spacing>();
            for (int i = 0; i < blocks.size(); i++) {
                if (blocks.get(i) instanceof Paragraph p && (p.style().contextual()
                        || i > 0 && blocks.get(i - 1) instanceof Paragraph previous && previous.style().contextual())) {
                    result.put(p, new Spacing(ParagraphSpacing.before(p, blocks, i), ParagraphSpacing.after(p, blocks, i)));
                }
            }
            return result;
        }
    }

    interface Source {
        ParagraphPlan read(float width, ParagraphPlan.Cursor start, ParagraphText shaped) throws IOException;
    }

    // 只有真正的注首带书签。一个段落从中间重新起排时，不再添加第二个同名目标。
    private FootnoteLine first(String mark) {
        if (mark == null) return this;
        return new FootnoteLine(band.withBox(Endnotes.mark(band.box(), mark)).noteStart(), mark, source, origin);
    }

    static final class Builder implements Band.Target {
        private final List<FootnoteLine> rows = new ArrayList<>();

        void fixed(List<Band> bands) {
            for (var band : bands) rows.add(new FootnoteLine(band, null, null, null));
        }

        List<Band> paragraph(Source source, float width) throws IOException {
            var plan = source.read(width, ParagraphPlan.Cursor.START, null);
            append(rows, source, plan, null);
            return plan.bands();
        }

        List<FootnoteLine> finish(String key) {
            if (!rows.isEmpty()) rows.set(0, Lists.first(rows).first(key));
            return rows;
        }
    }

    private static void append(List<FootnoteLine> result, Source source, ParagraphPlan plan, String key) {
        for (int i = 0; i < plan.bands().size(); i++) {
            var line = new FootnoteLine(plan.bands().get(i), null, source, plan.binding(i, 0));
            result.add(i == 0 ? line.first(key) : line);
        }
    }

    // 仅在同一组试高之间重用静态段落。每个源段、目标宽度只保留最近一个起点，
    // 换行插入的连字符和孤行状态由完整游标区分。书签仍由本次进入的首行携带。
    static final class Trial {
        private record Target(Source source, float width) {}
        private final HashMap<Target, ParagraphPlan> recent = new HashMap<>();

        private ParagraphPlan measure(FootnoteLine line, float width) throws IOException {
            var start = line.origin.cursor();
            var text = line.origin.shaped();
            if (text == null) return line.source.read(width, start, null);
            var key = new Target(line.source, width);
            var plan = recent.get(key);
            if (plan == null || plan.shaped() != text || !start.equals(Lists.first(plan.rows()).start())) {
                plan = line.source.read(width, start, text);
                recent.put(key, plan);
            }
            return plan;
        }
    }

    static List<FootnoteLine> inColumn(List<FootnoteLine> rows, float width, Trial trial) throws IOException {
        List<FootnoteLine> adjusted = null;
        for (int i = 0; i < rows.size();) {
            var first = rows.get(i);
            var origin = first.origin;
            if (origin == null || origin.width() == width) {
                if (adjusted != null) adjusted.add(first);
                i++;
            } else {
                if (adjusted == null) adjusted = new ArrayList<>(rows.subList(0, i));
                var plan = trial == null ? first.source.read(width, origin.cursor(), origin.shaped()) : trial.measure(first, width);
                append(adjusted, first.source, plan, first.key);
                do i++; while (i < rows.size() && rows.get(i).source == first.source);
            }
        }
        return adjusted == null ? rows : adjusted;
    }

    static List<FootnoteLine> continued(List<FootnoteLine> rows, float after) {
        var first = Lists.first(rows);
        if (after <= 0 || first.band.before() == 0) return rows;
        var adjusted = new ArrayList<>(rows);
        adjusted.set(0, new FootnoteLine(first.band.continued(after), first.key, first.source, first.origin));
        return adjusted;
    }

    static Box stack(List<FootnoteLine> rows) {
        return PdfLayout.stack(rows.stream().map(FootnoteLine::band).toList());
    }

    static Box stack(Band divider, List<FootnoteLine> rows) {
        var all = new ArrayList<Band>(rows.size() + 1);
        all.add(divider);
        for (var line : rows) all.add(line.band);
        return PdfLayout.stack(all);
    }
}

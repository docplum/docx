package org.docplum.docx.internal.layout.pagination;

import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.BookmarkNames;
import org.docplum.docx.internal.model.Model.Document;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.FieldKind;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.Section;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 只索引已接纳的纸张。页域再测量与最终落页使用同一份结果。 */
public final class PageIndex {
    public record Sheet(String format, int number, List<Bookmark> marks,
                        List<Paragraph> tableHeadings) {}
    // first 和 limit 是新增纸张的半开区间。连续节第一块可能仍在 first 之前的页。
    public record Part(Section section, int first, int limit, int[] locations) {}
    private record PagePosition(int number, String format, int physical, String prefix) {}

    private final Map<String, PagePosition> bookmarks = new HashMap<>();
    private final HeadingPages headings = new HeadingPages();
    private final List<PagePosition> pages;

    public PageIndex(Document model, List<Sheet> sheets, List<Part> parts) {
        var prefixes = new String[sheets.size()];
        // 第一处带编号的标题之前，Word 使用该级第一个标题的编号。找不到指定级别就只显示页码。
        var chapters = new HashMap<Integer, String>();
        if (model.sections().stream().anyMatch(s -> s.chapter() != null)) {
            for (var section : model.sections()) {
                for (var block : section.body()) {
                    if (block instanceof Paragraph p && !p.marker().chapter().isEmpty()) {
                        chapters.putIfAbsent(p.style().heading(), p.marker().chapter());
                    }
                }
            }
        }
        // 重复表头多处绘制，源段落只在首片计入一次。按文档顺序合并，避免同页浮表绘制顺序影响首末标题。
        var located = new IdentityHashMap<Paragraph, Integer>();
        for (int page = 0; page < sheets.size(); page++) {
            for (var p : sheets.get(page).tableHeadings()) located.putIfAbsent(p, page + 1);
        }
        for (var part : parts) {
            var current = part.section();
            int before = part.first();
            int[] locations = part.locations();
            if (!chapters.isEmpty()) chapterNumbers(current, locations, before, part.limit(), chapters, prefixes);
            if (!model.marginHeadings().isEmpty()) {
                for (int j = 0; j < locations.length; j++) {
                    if (current.body().get(j) instanceof Paragraph p && p != current.endHeading()
                            && model.marginHeadings().contains(p.style().styleId())) {
                        headings.add(p, locations[j], false);
                    } else if (!located.isEmpty() && current.body().get(j) instanceof Table table) {
                        table.paragraphs(p -> {
                            var page = located.get(p);
                            if (page != null) headings.add(p, page, false);
                        });
                    }
                }
                var heading = current.endHeading();
                if (heading != null && model.marginHeadings().contains(heading.style().styleId())) {
                    headings.add(heading, part.limit(), true);
                }
            }
        }
        // 章号确定后按首次出现的位置登记书签。共用页沿用起始节页眉，但书签格式取自所属节。
        var positions = new ArrayList<PagePosition>(sheets.size());
        for (int i = 0; i < sheets.size(); i++) {
            var sheet = sheets.get(i);
            String prefix = prefixes[i] == null ? "" : prefixes[i];
            var target = new PagePosition(sheet.number(), sheet.format(), i + 1, prefix);
            positions.add(target);
            for (var mark : sheet.marks()) {
                String format = mark.pageFormat();
                var position = format.isEmpty() || format.equals(target.format()) ? target
                        : new PagePosition(target.number(), format, target.physical(), prefix);
                bookmarks.putIfAbsent(mark.name(), position);
            }
        }
        pages = List.copyOf(positions);
    }

    // 同页取最后一个匹配级别的标题，续页及之后的分节沿用。仅在分页后给新页的 PAGE 加前缀。
    private static void chapterNumbers(Section section, int[] locations, int next, int end,
                                       Map<Integer, String> chapters, String[] prefixes) {
        var chapter = section.chapter();
        String value = chapter == null ? null : chapters.get(chapter.level());
        for (int i = 0; i < section.body().size(); i++) {
            if (!(section.body().get(i) instanceof Paragraph p) || p.marker().chapter().isEmpty()) continue;
            chapters.put(p.style().heading(), p.marker().chapter());
            if (value != null && p.style().heading() == chapter.level()) {
                while (next < locations[i] - 1) prefixes[next++] = value + chapter.separator();
                value = p.marker().chapter();
            }
        }
        if (value != null) {
            while (next < end) prefixes[next++] = value + chapter.separator();
        }
    }

    /** 物理页号从 1 开始，分节重编号不改变此位置。 */
    public String value(Field field, BookmarkNames names, int physical) {
        var target = field.kind() == FieldKind.PAGEREF
                ? bookmarks.get(names.resolve(field.bookmark())) : pages.get(physical - 1);
        if (target == null) return field.cached();
        return field.heading() == null
                ? field.pageValue(target.number(), target.format(), pages.size(), target.prefix())
                : headings.value(field, target.physical());
    }
}

package org.docplum.docx.internal.layout.pagination;

import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Paragraph;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

// 共享页眉的段落对象不能写入本页的值。索引只在当前分页任务中使用。
final class HeadingPages {
    private record Range(Paragraph first, Paragraph last) {}
    private final Map<String, TreeMap<Integer, Range>> headings = new HashMap<>();

    void add(Paragraph p, int page, boolean sectionEnd) {
        if (page < 1) return;
        var series = headings.computeIfAbsent(p.style().styleId(), k -> new TreeMap<>());
        // 分节符上的空标题算作当页末标题。查找首标题时，在本页没有其他标题的情况下沿用前页末标题。
        var prior = series.floorEntry(page);
        Paragraph first = p;
        if (prior != null) {
            if (prior.getKey() == page) first = prior.getValue().first();
            else if (sectionEnd) first = prior.getValue().last();
        }
        series.put(page, new Range(first, p));
    }

    String value(Field field, int page) {
        var ref = field.heading();
        var series = headings.get(ref.styleId());
        if (series == null) return field.cached();
        var row = series.floorEntry(page);
        if (row == null) return ref.value(series.firstEntry().getValue().first(), field.cached());
        var range = row.getValue();
        return ref.value(row.getKey() == page && !ref.last() ? range.first() : range.last(), field.cached());
    }
}

package org.docplum.docx.internal.model.text;

import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.LineBreak;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Paragraph;

/** STYLEREF 的内置标题子集。正文按文档顺序，页眉页脚按实际落页选择标题。 */
public record HeadingReference(String styleId, Part part, boolean last) {
    public enum Part { TEXT, CHAPTER, NUMBER, FULL_NUMBER }

    public String value(Paragraph p, String cached) {
        if (p == null) return cached;
        if (part != Part.TEXT) {
            if (p.marker().chapter().isBlank()) return cached;
            if (part == Part.CHAPTER) return p.marker().chapter();
            String number = part == Part.FULL_NUMBER ? p.marker().fullNumber() : p.marker().text();
            return number.isBlank() ? cached : number.strip().replaceFirst("\\.+$", "");
        }
        var result = new StringBuilder();
        if (p.initial() != null) {
            for (var item : p.initial().text().inlines()) if (item instanceof Text t) result.append(t.value());
        }
        for (var item : p.inlines()) {
            if (item instanceof Text t) result.append(t.value());
            else if (!(item instanceof Bookmark || item instanceof LineBreak)) return cached;
        }
        // 确实命中空标题时，应清空上次缓存的标题文字。显式换行等复杂情况保留原缓存。
        String text = result.toString().strip();
        return text.isEmpty() && !p.inlines().stream().allMatch(Bookmark.class::isInstance) ? cached : text;
    }
}

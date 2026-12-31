package org.docplum.docx.internal.ooxml.fields;

import org.docplum.docx.internal.model.BlockEdits;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.Section;
import org.docplum.docx.internal.model.text.HeadingReference;
import org.docplum.docx.internal.model.text.HeadingReference.Part;
import org.docplum.docx.internal.ooxml.styles.Styles;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 解析 STYLEREF。正文在排版前解析，页眉和页脚的值留到分页后计算。 */
public final class HeadingFields {
    private HeadingFields() {}

    private static final Pattern CODE = Pattern.compile(
            "(?i)^STYLEREF\\s+(?:\"([^\"]+)\"|(\\S+))((?:\\s+.*)?)$");
    private static final Pattern NAME = Pattern.compile(
            "(?i)(?:heading|标题|標題|見出し|제목)\\s*([1-9])");

    public static int level(String name) {
        var match = NAME.matcher(name);
        return match.matches() ? Integer.parseInt(match.group(1)) : 0;
    }

    public static HeadingReference parse(String code, Styles styles) {
        var m = CODE.matcher(code);
        if (!m.matches()) return null;
        String name = m.group(1) == null ? m.group(2) : m.group(1);
        int level = name.matches("[1-9]") ? Integer.parseInt(name) : level(name);
        if (level == 0) return null;
        String id = styles.headingId(level);
        if (id == null) return null;
        boolean last = false;
        Part part = Part.TEXT;
        var switches = m.group(3).strip().split("\\s+");
        for (int i = 0; i < switches.length; i++) {
            switch (switches[i].toLowerCase(Locale.ROOT)) {
                case "" -> { }
                case "\\l" -> last = true;
                case "\\s", "\\n", "\\w" -> {
                    if (part != Part.TEXT) return null;
                    part = switch (switches[i].toLowerCase(Locale.ROOT)) {
                        case "\\s" -> Part.CHAPTER;
                        case "\\w" -> Part.FULL_NUMBER;
                        default -> Part.NUMBER;
                    };
                }
                case "\\*" -> {
                    if (++i == switches.length || !switches[i].equalsIgnoreCase("MERGEFORMAT")) return null;
                }
                default -> { return null; }
            }
        }
        return new HeadingReference(id, part, last);
    }

    // 正文和它的锚定对象按源顺序查找，不能让页眉页脚的“本页首个/末个”规则影响它们。
    public static void body(List<Section> sections, Set<String> wanted) {
        if (wanted.isEmpty()) return;
        var lookup = new Body(wanted, new HashMap<>());
        // 尚无前置标题时，Word 使用首个后续标题。表内标题也参与，框内文字不改变正文顺序。
        for (var section : sections) {
            for (var block : section.body()) {
                if (block instanceof Paragraph p) lookup.first(p);
                else ((Table) block).paragraphs(lookup::first);
            }
            lookup.first(section.endHeading());
        }
        for (int i = 0; i < sections.size(); i++) {
            var section = sections.get(i);
            var content = lookup.blocks(section.body(), true);
            if (content != section.body()) sections.set(i, section.withBody(content));
            lookup.seen(section.endHeading());
        }
    }

    private record Body(Set<String> wanted, Map<String, Paragraph> nearest) {
        void first(Paragraph p) {
            if (p != null && wanted.contains(p.style().styleId())) nearest.putIfAbsent(p.style().styleId(), p);
        }

        void seen(Paragraph p) {
            if (p != null && wanted.contains(p.style().styleId())) nearest.put(p.style().styleId(), p);
        }

        List<Block> blocks(List<Block> source, boolean main) {
            return BlockEdits.blocks(source, p -> {
                if (main) seen(p);
                var plain = BlockEdits.inlines(p.inlines(), this::inline);
                var form = p.formInlines() == null ? null : BlockEdits.inlines(p.formInlines(), this::inline);
                return plain == p.inlines() && form == p.formInlines() ? p
                        : new Paragraph(p.style(), p.base(), p.marker(), plain, p.lastLine(), form, p.initial());
            }, this::drawing);
        }

        private Inline inline(Inline item) {
            if (item instanceof DrawingRun run) return drawing(run);
            if (!(item instanceof Field f) || f.heading() == null) return item;
            String value = f.heading().value(nearest.get(f.heading().styleId()), f.cached());
            return new Text(value, f.style(), f.link());
        }

        private DrawingRun drawing(DrawingRun run) {
            return BlockEdits.textBoxes(run, content -> blocks(content, false));
        }
    }
}

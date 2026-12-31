package org.docplum.docx.internal.ooxml.forms;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.FormControl;
import org.docplum.docx.internal.model.FormControl.Kind;
import org.docplum.docx.internal.model.FormControl.Option;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.CheckBox;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.ooxml.opc.WordPackage;

import org.w3c.dom.Element;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.docplum.docx.internal.model.FormControl.Kind.*;
import static org.docplum.docx.internal.ooxml.Xml.*;

/** 只在能恢复可编辑值时生成表单。字段命名局限于本次读取，互不相关的同名域不能联动。 */
public final class WordForms {
    private final Set<String> used = new HashSet<>();
    private final Map<String, Integer> suffix = new HashMap<>();
    private boolean readOnly;
    private final Map<Element, EmbeddedControl> objects = new java.util.IdentityHashMap<>();
    private final Set<String> indexedParts = new HashSet<>();
    private final Map<String, String> groups = new HashMap<>();

    private void index(WordPackage file, String part, Element root) {
        var buttons = new HashMap<String, List<Element>>();
        var nodes = root.getElementsByTagNameNS("*", "control");
        for (int i = 0; i < nodes.getLength(); i++) {
            var ref = (Element) nodes.item(i);
            if (!(W.equals(ref.getNamespaceURI()) || STRICT_W.equals(ref.getNamespaceURI()))
                    || !(ref.getParentNode() instanceof Element shape)
                    || !List.of("object", "pict").contains(shape.getLocalName()) || !editable(ref)) continue;
            var value = EmbeddedControl.read(file, part, ref);
            if (value == null) continue;
            objects.put(ref, value);
            if (value.kind() == RADIO) buttons.computeIfAbsent(value.group(), ignored -> new ArrayList<>()).add(ref);
        }
        // 同一部件内至少两个有不同名字的候选项，且至多选中一项，才可以安全地生成互斥组。
        for (var group : buttons.values()) {
            if (group.size() < 2 || group.stream().map(objects::get).filter(EmbeddedControl::checked).count() > 1
                    || group.stream().map(objects::get).map(EmbeddedControl::name).distinct().count() != group.size()) {
                group.forEach(objects::remove);
            }
        }
    }

    public FormControl embedded(WordPackage file, String part, Element ref, TextStyle style) {
        if (ref == null || !editable(ref)) return null;
        if (indexedParts.add(part)) index(file, part, ref.getOwnerDocument().getDocumentElement());
        var control = objects.get(ref);
        if (control == null) return null;
        Kind kind = control.kind();
        String name = kind == RADIO ? groups.computeIfAbsent(part + "\n" + control.group(),
                ignored -> unique(control.group(), RADIO)) : unique(control.name(), kind);
        String label = or(control.caption(), or(control.name(), name));
        String value = switch (kind) {
            case RADIO -> control.name();
            case CHECK -> "Yes";
            case TEXT -> control.value();
            default -> "";
        };
        return new FormControl(kind, name, label, value, "", List.of(), control.checked(), control.maxLength(),
                control.multiline(), style, control.width(), control.height(), control.caption(), "", false);
    }

    public void protection(Element protection) {
        readOnly = flag(attr(protection, "enforcement"))
                && !List.of("none", "forms").contains(attr(protection, "edit"));
    }

    private String unique(String source, Kind kind) {
        // PDF 层级字段名保留句点作分隔符。
        String base = or(source.strip(), kind.name().toLowerCase(java.util.Locale.ROOT)).replace('.', '_');
        String key = base;
        while (!used.add(key)) key = base + "_" + suffix.merge(base, 2, (old, ignored) -> old + 1);
        return key;
    }

    private static boolean flag(String value) {
        return "1".equals(value) || "true".equalsIgnoreCase(value) || "on".equalsIgnoreCase(value);
    }

    boolean editable(Element element) {
        if (readOnly) return false;
        for (var node = element; node != null; node = node.getParentNode() instanceof Element p ? p : null) {
            switch (node.getLocalName()) {
                case "sdt" -> {
                    var properties = child(node, "sdtPr");
                    var lock = child(properties, "lock");
                    if (lock != null && !"unlocked".equals(val(lock)) || child(properties, "dataBinding") != null
                            || child(properties, "docPartObj") != null || child(properties, "group") != null) return false;
                }
                case "fldSimple" -> {
                    if (node != element) return false;
                }
                case "hyperlink", "txbxContent" -> { return false; }
                default -> { }
            }
        }
        return true;
    }

    private record Cache(String text, TextStyle style) {}

    private static Cache plain(List<Inline> items, TextStyle base) {
        var value = new StringBuilder();
        boolean first = true;
        for (var item : items) {
            if (item instanceof Text t && t.link().isEmpty()) {
                if (first) base = t.style();
                first = false;
                value.append(t.value());
            } else if (item.advance() == Break.LINE) value.append('\n');
            else if (!(item instanceof Bookmark)) return null;
        }
        if (base.hidden()) return null;
        return new Cache(value.toString(), base);
    }

    // 即使省略 w:richText，带占位说明且没有其他类型的 SDT 也可能是填写框。
    // 只接收能够无损表示的纯文本。保留图像、题录、页码以及混合格式内容的静态表示。
    private static boolean simpleRichText(Element properties, List<Inline> items, TextStyle style) {
        boolean input = false;
        for (var element : children(properties)) {
            switch (element.getLocalName()) {
                case "placeholder", "richText", "showingPlcHdr" -> input = true;
                case "rPr", "id", "tag", "alias", "appearance", "color", "tabIndex", "lock" -> { }
                default -> { return false; }
            }
        }
        return input && items.stream().noneMatch(i -> i instanceof Text t && !style.equals(t.style()));
    }

    public FormControl content(Element sdt, List<Inline> items, TextStyle base) {
        var pr = child(sdt, "sdtPr");
        if (pr == null || !editable(sdt) || find(child(sdt, "sdtContent"), "sdt") != null) return null;
        var cache = plain(items, base);
        if (cache == null) return null;
        String label = val(child(pr, "alias"));
        String key = or(val(child(pr, "tag")), label);
        String value = cache.text();
        String hint = "";
        if (on(child(pr, "showingPlcHdr"))) {
            hint = value;
            value = "";
        }
        var choices = new ArrayList<Option>();
        Kind kind;
        boolean checked = false;
        boolean multiline = false;
        var box = child(pr, "checkbox");
        if (box != null && W14.equals(box.getNamespaceURI())) {
            kind = CHECK;
            var state = child(box, "checked");
            if (state != null) checked = on(state);
            else if (!value.isEmpty()) {
                if (value.equals(symbol(box, "checkedState", "☒"))) checked = true;
                else if (!value.equals(symbol(box, "uncheckedState", "☐"))) return null;
            }
            value = "Yes";
        } else if (child(pr, "dropDownList") != null || child(pr, "comboBox") != null) {
            kind = child(pr, "comboBox") != null ? COMBO : CHOICE;
            var entries = child(pr, kind == COMBO ? "comboBox" : "dropDownList");
            var exports = new HashSet<String>();
            for (var entry : children(entries)) {
                if (!"listItem".equals(entry.getLocalName())) continue;
                String display = attr(entry, "displayText");
                String export = or(attr(entry, "value"), display);
                if (!exports.add(export)) return null;
                choices.add(new Option(export, or(display, export)));
            }
            if (choices.isEmpty() && kind == CHOICE) return null;
            String match = null;
            boolean ambiguous = false;
            for (var option : choices) {
                if (!value.isEmpty() && option.display().equals(value)) {
                    if (option.value().equals(attr(entries, "lastValue"))) {
                        match = option.value();
                        ambiguous = false;
                        break;
                    }
                    ambiguous = match != null;
                    match = option.value();
                }
            }
            if (ambiguous) return null;
            if (match != null) value = match;
            else if (value.isEmpty() && hint.isEmpty() && exports.contains(attr(entries, "lastValue"))) {
                value = attr(entries, "lastValue");
            }
            if (kind == CHOICE && !exports.contains(value)) {
                if (!value.isEmpty()) return null;
                choices.add(0, new Option("", hint));
            }
        } else if (child(pr, "date") != null) {
            kind = DATE;
            // 日期使用包内的日历日，不按运行机器的时区换算；没有可靠日期就保留原显示。
            if (!value.isEmpty()) {
                String date = or(attr(child(pr, "date"), "fullDate"), value);
                try {
                    value = LocalDate.parse(date.split("T", 2)[0]).toString();
                } catch (DateTimeException ex) {
                    return null;
                }
            }
        } else if (child(pr, "text") != null) {
            kind = TEXT;
            multiline = flag(attr(child(pr, "text"), "multiLine"));
            if (!multiline && value.contains("\n")) return null;
        } else if (simpleRichText(pr, items, cache.style())) {
            kind = TEXT;
            multiline = value.contains("\n");
        } else return null;
        String name = unique(key, kind);
        return new FormControl(kind, name, or(label, name), value, hint, choices, checked, 0,
                multiline, cache.style(), 0, 0, "", cache.text(), false);
    }

    private static String symbol(Element box, String property, String fallback) {
        try {
            return Character.toString(Integer.parseInt(val(child(box, property)), 16));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    public FormControl legacy(String op, Element data, List<Inline> items, TextStyle style) {
        if (data == null || !editable(data) || child(data, "enabled") != null && !on(child(data, "enabled"))) return null;
        String key = val(child(data, "name"));
        String label = or(val(child(data, "helpText")), val(child(data, "statusText")));
        if ("FORMCHECKBOX".equals(op) && Lists.last(items) instanceof CheckBox box) {
            String name = unique(key, CHECK);
            return new FormControl(CHECK, name, or(label, name), "Yes", "", List.of(), box.checked(), 0,
                    false, box.style());
        }
        var cache = plain(items, style);
        if (cache == null) return null;
        var choices = new ArrayList<Option>();
        Kind kind;
        int max = 0;
        boolean flowText = false;
        String value = cache.text();
        if (op.equals("FORMTEXT") && child(data, "textInput") != null) {
            var input = child(data, "textInput");
            String type = val(child(input, "type"));
            flowText = type.isEmpty() || type.equals("regular");
            if (!flowText && !type.equals("number") && !type.equals("date")) return null;
            kind = TEXT;
            max = Math.max(0, number(val(child(input, "maxLength")), 0));
            if (value.isBlank()) value = val(child(input, "default"));
        } else if (op.equals("FORMDROPDOWN") && child(data, "ddList") != null) {
            kind = CHOICE;
            var entries = child(data, "ddList");
            var exports = new HashSet<String>();
            for (var entry : children(entries)) {
                if (!"listEntry".equals(entry.getLocalName())) continue;
                if (!exports.add(val(entry))) return null;
                choices.add(new Option(val(entry), val(entry)));
            }
            int selected = number(val(child(entries, "result")), -1);
            if (selected < 0 && (value.isEmpty() || !exports.contains(value))) {
                selected = number(val(child(entries, "default")), 0);
            }
            if (selected >= choices.size()) return null;
            if (selected >= 0) value = choices.get(selected).value();
            if (!exports.contains(value)) return null;
        } else return null;
        String name = unique(key, kind);
        return new FormControl(kind, name, or(label, name), value, "", choices, false, max,
                value.contains("\n"), cache.style(), 0, 0, "", cache.text(), flowText);
    }

    public FormControl button(Element field, String instruction, List<Inline> items, TextStyle style) {
        if (!editable(field)) return null;
        var cache = plain(items, style);
        if (cache == null) return null;
        String[] parts = instruction.split("\\s+", 3);
        String caption = or(cache.text(), parts.length == 3 ? parts[2] : "");
        if (caption.isBlank() || caption.contains("\n")) return null;
        return new FormControl(BUTTON, unique("", BUTTON), caption, "", "", List.of(), false, 0,
                false, cache.style());
    }
}

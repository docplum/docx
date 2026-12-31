package org.docplum.docx.internal.model;

import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.text.TextStyle;

import java.util.List;

/** 一个控件对应一个可编辑值。多个单选项以同一 name 归组，按钮只保存标题。 */
public record FormControl(Kind kind, String name, String label, String value, String placeholder, List<Option> options,
                          boolean checked, int maxLength, boolean multiline, TextStyle style, float width, float height,
                          String caption, String cached, boolean flowText) implements Inline {
    @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }

    public enum Kind { TEXT, DATE, CHECK, RADIO, BUTTON, CHOICE, COMBO }

    public record Option(String value, String display) {}

    public FormControl(Kind kind, String name, String label, String value, String placeholder, List<Option> options,
                       boolean checked, int maxLength, boolean multiline, TextStyle style) {
        this(kind, name, label, value, placeholder, options, checked, maxLength, multiline, style, 0, 0, "", "", false);
    }

    public FormControl wrapped() {
        return new FormControl(kind, name, label, value, placeholder, options, checked, maxLength, true,
                style, width, height, caption, cached, flowText);
    }

    public FormControl {
        options = List.copyOf(options);
    }

    public boolean toggle() {
        return kind == Kind.CHECK || kind == Kind.RADIO;
    }

    public String display() {
        if (toggle()) return caption;
        if (kind == Kind.BUTTON) return label;
        for (var option : options) {
            if (option.value().equals(value)) return option.display();
        }
        return value;
    }
}

package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.model.FormControl;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.text.ParagraphStyle;

import java.awt.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 控件的初始外观。正文先按原稿分配矩形，外观只在矩形内换行、缩放，不改变正文行高。 */
record FormLayout(FormControl field, float side, float left, float preferred, float longest,
                  List<PdfText.Run> runs, Color color) {
    record Label(float scale, float x, float y, float step, float clipLeft, float clipWidth) {}

    static Atom measure(PdfFonts fonts, FormControl field, float width, float height) throws IOException {
        int cp = field.kind() == FormControl.Kind.CHECK && !field.cached().isEmpty()
                ? field.cached().codePointAt(0) : -1;
        var glyph = cp < 0 ? null : fonts.find(cp, field.style());
        boolean mark = glyph != null && !glyph.missingSymbol();
        if (!mark) glyph = fonts.glyph(' ', field.style());
        float size = field.style().fontSize();
        float line = (glyph.ascent() + glyph.descent()) * size;
        float w = field.width(), h = field.height();
        if (w <= 0) {
            if (mark) w = PdfText.controlMarkAdvance(field.style(), glyph);
            else if (field.toggle()) w = line + (field.caption().isEmpty() ? 0
                    : .4f * size + advance(fonts, field, field.caption()) * size);
            // Word 保留控件的单行缓存进宽，不能用外观的额外留白挤走后文。
            else if (!field.cached().isEmpty() && !field.cached().contains("\n")) {
                w = Math.max(size, advance(fonts, field, field.cached()) * size);
            } else {
                String label = field.display();
                if (label.isEmpty()) label = field.placeholder();
                float longest = 0;
                for (String row : label.split("\\n", -1)) {
                    longest = Math.max(longest, advance(fonts, field, row) * size);
                }
                w = Math.max(2.5f * size, longest + size);
            }
        }
        if (h <= 0) h = line * (field.multiline() ? Math.max(2, field.value().lines().count()) : 1);
        return new Atom(field, mark ? cp : -1, glyph, Math.max(1, Math.min(w, width)),
                Math.max(1, Math.min(h, height)));
    }

    private static float advance(PdfFonts fonts, FormControl field, String row) throws IOException {
        return fonts.text.line(row, field.style(), true).width() / field.style().fontSize();
    }

    // 旧式 FORMTEXT 的缓存文字可以跨行。段尾的长输入框优先沿用原段落的行数，
    // 为紧跟其后的句号等留出位置。矩形只有一个控件，不能将值拆成几个独立字段。
    static Atom fit(PdfFonts fonts, List<Atom> atoms, int index, FormControl field, float width, float used,
                    float height, ParagraphStyle style, boolean fillCell) throws IOException {
        var atom = atoms.get(index);
        float w = fillCell ? width : Math.min(width, atom.width());
        float h = atom.height();
        if (field.flowText() && !field.multiline() && field.value().equals(field.cached())
                && !field.value().isBlank() && !style.rule().equals("exact") && used + w >= width - field.style().size()) {
            float tail = 0;
            boolean last = true;
            for (int i = index + 1; i < atoms.size() && !atoms.get(i).hardBreak(); i++) {
                var a = atoms.get(i);
                if (a.item() instanceof Bookmark || a.ignorableSpace()) continue;
                if (a.code() < 0 || ".,;:!?，。；：！？)）".indexOf(a.code()) < 0) {
                    last = false;
                    break;
                }
                tail += a.width();
            }
            float room = width - used - tail;
            float size = field.style().fontSize();
            if (last && room > size && (used == 0 || room >= width / 2)) {
                float natural = advance(fonts, field, field.cached()) * size;
                if (natural > room + .01f) {
                    w = room;
                    int count = flowRows(fonts, field, room / size, width / size);
                    if (count > 1 && h * count <= height) {
                        field = field.wrapped();
                        h *= count;
                    }
                }
            }
        }
        if (field == atom.item() && w == atom.width()) return atom;
        return new Atom(field, atom.code(), atom.glyph(), w, h);
    }

    // 段末 FORMTEXT 仅用行数占位。首行扣掉前文和句末标点，续行有整段宽度。
    private static int flowRows(PdfFonts fonts, FormControl field, float first, float rest) throws IOException {
        return wrap(fonts, field, field.cached().split("\\R", -1), first, rest).size();
    }

    // 按完整行前缀测量，保留连写和字偶距。只留当前能放下的前缀，避免缓存所有候选的字形。
    private record Row(String text, PdfText.Run run) {}

    private static List<Row> wrap(PdfFonts fonts, FormControl field, String[] text, float first, float rest)
            throws IOException {
        var lines = new ArrayList<Row>();
        for (String row : text) {
            int[] edges = fonts.unicode.characters(row);
            int start = 0, previous = 0;
            PdfText.Run fit = null;
            for (int end : fonts.unicode.lines(row)) {
                if (end == 0 || Arrays.binarySearch(edges, end) < 0) continue;
                if (previous > start) {
                    var trial = fonts.text.line(row.substring(start, end).stripTrailing(), field.style(), true);
                    if (trial.width() / field.style().fontSize() > (lines.isEmpty() ? first : rest) + .001f) {
                        lines.add(new Row(row.substring(start, previous).stripTrailing(), fit));
                        start = previous;
                        fit = null;
                    } else fit = trial;
                }
                previous = end;
            }
            lines.add(new Row(row.substring(start).stripTrailing(), previous == row.length() ? fit : null));
        }
        return lines;
    }

    private static float room(float width, float left) {
        return Math.max(.1f, width - left - Math.min(2, width / 6));
    }

    static FormLayout prepare(PdfFonts fonts, FormControl field, float w, float h) throws IOException {
        float side = field.toggle() ? Math.min(Math.min(w, h), field.style().fontSize() * 1.08f) : 0;
        float left = field.toggle() ? side * 1.25f : Math.min(2, w / 6);
        if (w <= left || h <= 0 || field.toggle() && field.caption().isEmpty())
            return new FormLayout(field, side, left, 0, 0, List.of(), null);
        String value = field.display();
        boolean hint = value.isEmpty();
        String label = (hint ? field.placeholder() : value).replace('\t', ' ');
        float room = room(w, left);
        String[] text = label.split("\\R", -1);
        float points = field.style().fontSize();
        float size = Math.min(points, h / (1.15f * text.length));
        List<Row> rows = null;
        if (field.multiline() && !label.isBlank()) {
            float low = 0, high = size;
            for (int i = 0; i < 7; i++) {
                float trial = i == 0 ? high : (high + low) / 2;
                var wrapped = wrap(fonts, field, text, room / trial, room / trial);
                if (trial * 1.15f * wrapped.size() <= h + .01f) {
                    rows = wrapped;
                    size = low = trial;
                    if (i == 0) break;
                } else high = trial;
            }
        }
        if (rows == null) rows = Arrays.stream(text).map(line -> new Row(line, null)).toList();
        float max = 0;
        var runs = new ArrayList<PdfText.Run>(rows.size());
        for (var row : rows) {
            var run = row.run() == null ? fonts.text.line(row.text(), field.style(), true) : row.run();
            runs.add(run);
            max = Math.max(max, run.width() / points);
        }
        var color = hint ? new Color(0x657589) : new Color(Integer.parseInt(field.style().color(), 16));
        return new FormLayout(field, side, left, size, max, List.copyOf(runs), color);
    }

    // PDF 批注用两个角点存放矩形。以成品框投影已定稿的行，按下或切换状态时沿用同一结果。
    Label project(float w, float h) {
        if (runs.isEmpty()) return null;
        float size = preferred;
        if (longest > 0 && !(field.kind() == FormControl.Kind.TEXT && field.width() > 0 && !field.multiline()))
            size = Math.min(size, room(w, left) / longest);
        if (size <= 0) return null;
        float x = field.kind() == FormControl.Kind.BUTTON ? (w - longest * size) / 2 : left;
        float y = field.multiline() ? h - .91f * size : (h - .72f * size) / 2;
        // 单选与复选框只在左侧预留图标，右边不裁掉同样的宽度。
        return new Label(size / field.style().fontSize(), x, y, 1.15f * size, left / 2, w - left / 2 - Math.min(1, w / 12));
    }
}

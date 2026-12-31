package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.InlineBox;
import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.model.EastAsianText;
import org.docplum.docx.internal.model.Equation;
import org.docplum.docx.internal.model.FormControl;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.CheckBox;
import org.docplum.docx.internal.model.Model.DistributedLabel;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.HorizontalRule;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.LayeredText;
import org.docplum.docx.internal.model.Model.LineBreak;
import org.docplum.docx.internal.model.Model.NoteCall;
import org.docplum.docx.internal.model.Model.NoteRule;
import org.docplum.docx.internal.model.Model.Overstrike;
import org.docplum.docx.internal.model.Model.Ruby;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.text.ParagraphStyle;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.export.pdf.LineWrap.indents;
import static org.docplum.docx.internal.export.pdf.PdfText.sum;

/** 每次段落塑形独立收集行内对象。先合并字簇，再按最终区间确定图片和分散标签。 */
final class PdfInlines implements Inline.Visitor<IOException> {
    private final PdfFonts fonts;
    private final Writing writing;
    private final PageFields fields;
    private final float width, height;
    private final PdfText.Builder text;
    private boolean labels, drawings, usesHeight;

    PdfInlines(PdfFonts fonts, Writing writing, PageFields fields, float width, float height) {
        this.fonts = fonts;
        this.writing = writing;
        this.fields = fields;
        this.width = width;
        this.height = height;
        this.text = fonts.text.builder(writing.turnEastAsian(), true);
    }

    List<Atom> build(List<? extends Inline> inlines, ParagraphStyle style, ParagraphPlan.Trial trial) throws IOException {
        for (var item : inlines) {
            // 随行的格内浮图只登记源位置，不打断整词、字簇或连字。
            if (trial != null && item instanceof DrawingRun run && trial.marks(run)) {
                if (trial.markers.character() == run) trial.afterCharacter = text.markCharacter(run);
                else if (trial.markers.lines().contains(run)) text.mark(run);
                continue;
            }
            // 书签可以落在字簇内部。域即使能解析为普通文字，也先结束前段的塑形。
            if (!(item instanceof Text || item instanceof Bookmark)) text.flush();
            item.accept(this);
        }
        var list = text.finishOnGrid();
        if (drawings) InlineDrawing.resolve(list, style, height, trial == null ? null : trial.pictures);
        if (trial != null) trial.usesHeight = usesHeight;
        if (!labels) return list;

        var expanded = new ArrayList<Atom>(list.size());
        int start = -1;
        for (var atom : list) {
            if (!(atom.item() instanceof DistributedLabel label)) expanded.add(atom);
            else if (start < 0) start = expanded.size();
            else {
                float target = sum(runs(label.padding()), false);
                var indent = indents(style, expanded);
                float room = width - style.right() - Math.max(indent.first(), indent.rest());
                PdfText.distribute(expanded.subList(start, expanded.size()), target, room);
                start = -1;
            }
        }
        return expanded;
    }

    private List<Atom> runs(List<Text> runs) throws IOException {
        return fonts.text.runs(runs, writing.turnEastAsian());
    }

    @Override public void visit(Text t) throws IOException {
        text.add(t);
    }

    @Override public void visit(Field f) throws IOException {
        var title = fields.title(f);
        if (title != null) {
            text.add(title);
            return;
        }
        var number = fonts.text.fieldLabel(fields.placeholder(f), writing.turnEastAsian()).slot(f);
        text.items.add(fields.marginNumber(f) ? number.asMarginNumber() : number);
    }

    @Override public void visit(DrawingRun run) {
        text.items.add(new Atom(run, -1, null, 0, 0));
        drawings = true;
        usesHeight |= run.drawing().anchor() == null;
    }

    @Override public void visit(EastAsianText group) throws IOException {
        var spaced = writing.turnEastAsian() ? group.spaced() : List.<Text>of();
        if (!spaced.isEmpty()) {
            text.items.addAll(runs(spaced));
            return;
        }
        var part = PdfEastAsian.layout(group, fonts, writing.turnEastAsian());
        text.items.add(new Atom(group, -1, null, part.width(), part.height(), part, 0, 0, 0));
    }

    @Override public void visit(DistributedLabel label) throws IOException {
        // 域内文字随正文一起选形。成对标记隔开连字和网格，收尾后仍能找到实际字簇范围。
        var boundary = new Atom(label, -1, null, 0, 0);
        text.items.add(boundary);
        for (var t : label.content()) text.add(t);
        text.flush();
        text.items.add(boundary);
        labels = true;
    }

    @Override public void visit(Overstrike group) throws IOException { addLayers(group, 0); }

    @Override public void visit(Ruby ruby) throws IOException { addLayers(ruby, ruby.raise()); }

    private void addLayers(LayeredText group, float raise) throws IOException {
        var part = layered(group, raise);
        var first = Lists.first(Lists.first(group.layers()));
        var glyph = fonts.glyph(first.value().codePointAt(0), first.style());
        text.items.add(new Atom(group, -1, glyph, part.width(), part.height(), part, 0, 0, 0));
    }

    @Override public void visit(Equation eq) throws IOException {
        var math = new PdfMath(eq, fonts);
        for (var part : math.layout(height)) {
            text.items.add(new Atom(eq, -1, null, part.width(), part.height(), part, 0, 0, 0));
        }
        usesHeight |= math.usesHeight();
    }

    @Override public void visit(Bookmark b) {
        text.mark(b);
    }

    @Override public void visit(CheckBox box) throws IOException {
        // 旧式复选框的进宽是一行的自然高度，指定字号时也随字体的升降部变化。
        var glyph = fonts.glyph(' ', box.style());
        float side = (glyph.ascent() + glyph.descent()) * box.style().fontSize();
        text.items.add(new Atom(box, -1, glyph, side, side));
    }

    @Override public void visit(FormControl field) throws IOException {
        text.items.add(FormLayout.measure(fonts, field, width, height));
        usesHeight = true;
    }

    @Override public void visit(HorizontalRule rule) throws IOException {
        text.items.add(new Atom(rule, -1, fonts.glyph(' ', rule.style()), 0, 0));
    }

    @Override public void visit(NoteRule rule) throws IOException {
        text.items.add(new Atom(rule, -1, fonts.glyph(' ', rule.style()),
                rule.continued() ? width : Math.min(width, 144), 0));
    }

    @Override public void visit(NoteCall n) {
        text.items.add(new Atom(n, -1, null, 0, 0));
    }

    @Override public void visit(LineBreak br) {
        // 分栏符按所在 run 的字高给原栏留位，不能在生成行元素时丢掉它的字号。
        text.items.add(new Atom(br.advance() == Break.PAGE ? Break.PAGE : br, -1, null, 0, 0));
    }

    @Override public void visit(Break b) {
        text.items.add(new Atom(b, -1, null, 0, 0));
    }

    // 所有层共用基线，只在行内占最宽一层的进宽。按正文测量以保留字号、偏移和字符网格。
    private InlineBox layered(LayeredText group, float raise) throws IOException {
        record Layer(List<Atom> row, float lift, float width, int clusters) {}
        var layers = new ArrayList<Layer>();
        float span = 0, up = 0, down = 0;
        for (var layer : group.layers()) {
            var row = runs(layer);
            row.removeIf(a -> a.glyph() == null);
            float lift = layers.isEmpty() ? 0 : raise;
            float width = sum(row, false);
            span = Math.max(span, width);
            int clusters = 0;
            for (var a : row) {
                if (!a.attached()) clusters++;
                up = Math.max(up, a.size() * a.glyph().ascent() + a.textStyle().rise() + lift);
                down = Math.max(down, a.size() * a.glyph().descent() - a.textStyle().rise() - lift);
            }
            layers.add(new Layer(row, lift, width, clusters));
        }
        float extent = span;
        boolean vertical = writing.turnEastAsian();
        return new InlineBox(span, up, down, (canvas, x, y) -> {
            for (var layer : layers) {
                var row = layer.row();
                float baseline = y - layer.lift();
                float extra = extent - layer.width();
                int count = layer.clusters();
                boolean distribute = group.align().equals("justify") && count > 1;
                float gap = distribute ? extra / (count - 1)
                        : group.align().equals("around") && count > 0 ? extra / count : 0;
                float offset = switch (group.align()) {
                    case "left" -> 0;
                    case "right" -> extra;
                    case "around" -> gap / 2;
                    default -> distribute ? 0 : extra / 2;
                };
                // 分散对齐的等距字串用 PDF 字距表示。逐字另起文本块会让提取器补出空格。
                if (gap > 0 && count > 1 && !vertical
                        && group.link().isEmpty() && uniformLayer(row)) {
                    var first = Lists.first(row);
                    var value = new StringBuilder();
                    for (var a : row) value.appendCodePoint(a.code());
                    canvas.text(value.toString(), first.glyph(), first.textStyle(), "", x + offset, baseline,
                            extent - 2 * offset, first.tracking((Text) first.item()) + gap);
                    continue;
                }
                for (int i = 0; i < row.size(); i++) {
                    var a = row.get(i);
                    if (i > 0) offset += (a.attached() ? 0 : gap) + a.kern();
                    String value = a.token();
                    canvas.text(value, a.glyph(), a.textStyle(), group.link(), x + offset + a.inset(), baseline,
                            a.width() - a.inset() - a.tail(), a.tracking((Text) a.item()), vertical && a.eastAsianBreak());
                    offset += a.width();
                }
            }
        });
    }

    private static boolean uniformLayer(List<Atom> row) {
        var first = Lists.first(row);
        var style = first.textStyle();
        if (style.paintsSpaces() || style.underline() || style.decoration().effects() != null) return false;
        float spacing = first.tracking((Text) first.item());
        for (var a : row) {
            var glyph = a.glyph();
            if (!style.equals(a.textStyle()) || glyph.font() != first.glyph().font() || glyph.missingSymbol()
                    || glyph.sbix() != null || glyph.simulateBold() || a.shape() != null || a.kern() != 0
                    || a.inset() != 0 || a.tail() != 0 || a.tracking((Text) a.item()) != spacing) return false;
        }
        return true;
    }
}

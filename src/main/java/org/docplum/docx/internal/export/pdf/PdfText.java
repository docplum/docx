package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PdfLayout.InlineBox;
import org.docplum.docx.internal.export.pdf.PdfLayout.InlineContent;
import org.docplum.docx.internal.layout.paragraph.TabLayout;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.DistributedLabel;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.Hyphen;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.LineBreak;
import org.docplum.docx.internal.model.Model.Marker;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.text.ParagraphStyle.RunAlignment;
import org.docplum.docx.internal.model.text.ParagraphStyle.Tab;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Capitals;
import org.docplum.docx.internal.typography.breaking.HyphenationRules;
import org.docplum.docx.internal.typography.breaking.WordSpacing;
import org.docplum.docx.internal.typography.eastasia.EastAsianCharacters;
import org.docplum.docx.internal.typography.eastasia.PunctuationPairs;
import org.docplum.docx.internal.typography.font.FontKerning;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.docplum.docx.internal.typography.breaking.LineBreakRules.eastSlot;
import static org.docplum.docx.internal.typography.breaking.WordSpacing.clusterTracking;

/** 一份文档共用字素、实际字面、塑形与进宽。段落、图表、表单和公式各自确定分行和可用空间。 */
final class PdfText {
    private final PdfFonts fonts;

    PdfText(PdfFonts fonts) { this.fonts = fonts; }

    float paragraphMarkWidth(TextStyle style, boolean cellEnd) throws IOException {
        return style.advance(fonts.glyph(' ', style).paragraphMarkWidth(cellEnd));
    }

    // Word 在自然宽计算中以换行所在 run 度量标记。手动换行占四个空格，最多 12 磅；
    // 回车按普通段落标记计，内部插入的换行、分页和换栏不引入额外进宽。
    float breakMarkWidth(Inline item) throws IOException {
        if (!(item instanceof LineBreak br) || br.advance() != Break.LINE || br.endsParagraph()) return 0;
        var style = br.style();
        return switch (br.origin()) {
            case BR -> Math.min(12, 4 * style.advance(fonts.glyph(' ', style).spaceWidth()));
            case CR -> paragraphMarkWidth(style, false);
            case GENERATED -> 0;
        };
    }

    // 编号保留字形原宽。图标尺寸另受可用行高和空间约束。
    List<Atom> marker(Marker marker, boolean vertical) throws IOException {
        var style = marker.style();
        if (marker.symbolBullet() && !fonts.glyph(marker.text().codePointAt(0), style).symbol())
            style = marker.fallbackStyle();
        var text = builder(vertical, false);
        text.add(new Text(marker.text(), style, ""));
        return text.finishOnGrid();
    }

    // 纯文字层和域值不依赖版心大小。它们与正文共用字素、字距和字符网格的结算顺序。
    List<Atom> runs(List<Text> runs, boolean vertical) throws IOException {
        var text = builder(vertical, true);
        for (var run : runs) text.add(run);
        return text.finishOnGrid();
    }

    // 域作为整体断行。保留本轮实际字面，首尾分别参与相邻字符的规则，行高取所有字形。
    record Label(Text text, boolean vertical, List<Atom> glyphs, float width) implements InlineContent {
        Label resolve(PdfText layout, String value) throws IOException {
            return text.value().equals(value) ? this : layout.fieldLabel(text.part(value, false), vertical);
        }

        // 同一字体上同类等宽数字或字母互换不影响断行。仅凭总宽相同不能沿用邻字和行高。
        boolean sameLayout(Label other) {
            if (this == other) return true;
            if (Math.abs(width - other.width) > .001f || glyphs.size() != other.glyphs.size()) return false;
            for (int i = 0; i < glyphs.size(); i++) {
                var a = glyphs.get(i);
                var b = other.glyphs.get(i);
                if (a.shaped() || b.shaped()) return false;
                if (a.code() == b.code()) continue;
                if (a.code() >= 128 || b.code() >= 128 || !Character.isLetterOrDigit(a.code())
                        || Character.getType(a.code()) != Character.getType(b.code())
                        || a.glyph().font() != b.glyph().font() || a.width() != b.width()) return false;
            }
            return true;
        }

        Atom slot(Field source) {
            var first = glyphs.isEmpty() ? null : Lists.first(glyphs);
            // 域内空白或制表符不改变源项的类型，不能作为空白裁尾或按段落站点重新解释。
            int code = first == null || first.lineSpace() || first.tab() || first.breakHint() ? -1 : first.code();
            return new Atom(source, code, first == null ? null : first.glyph(), width, 0, this, 0, 0, 0);
        }
    }

    Label fieldLabel(Text value, boolean vertical) throws IOException {
        var glyphs = runs(List.of(value), vertical);
        return new Label(value, vertical, glyphs, sum(glyphs, false));
    }

    // 固定字符网格把单个东亚字符或整段连续西文居中放入能容纳它的最少格数。
    private static void snapToChars(List<Atom> items) {
        int i = 0;
        while (i < items.size()) {
            int start = i;
            var first = items.get(i++);
            if (first.spacingTransparent()) continue;
            float pitch = first.pitch();
            if (pitch == 0) continue;
            int last = start;
            float width = first.width();
            if (!first.eastAsianBreak() && !first.space()) {
                while (i < items.size()) {
                    var a = items.get(i);
                    if (a.spacingTransparent()) {
                        i++;
                        continue;
                    }
                    if (a.pitch() != pitch || a.eastAsianBreak() || a.space()) break;
                    width += a.width() + a.kern();
                    last = i++;
                }
            }
            float pad = Math.max(0, (pitch * (float) Math.ceil((width - .001f) / pitch) - width) / 2);
            if (pad == 0) continue;
            items.set(start, first.padded(pad, last == start ? pad : 0));
            if (last != start) items.set(last, items.get(last).padded(0, pad));
        }
    }

    // 空白层比列宽更长时不恢复分散宽度。始终保留原始字簇数，续排时仍能按同一位置换栏。
    static void distribute(List<Atom> row, float target, float width) {
        if (row.isEmpty() || target > width) return;
        // 需要逐簇塑形的文字无法作为一串等距字形写出，分散会被提字器识别为额外空格。
        for (var atom : row) if (atom.shape() != null) return;
        float extra = target - sum(row);
        if (extra <= 0) return;
        // 单字在已有网格留白之外再居中，多字只增加簇间距。
        float side = row.size() == 1 ? extra / 2 : 0;
        float gap = row.size() == 1 ? 0 : extra / (row.size() - 1);
        for (int i = 0; i < row.size(); i++) {
            var a = row.get(i);
            float advance = i == row.size() - 1 ? 2 * side : gap;
            var spacing = new Tracking(a.spacing().explicit(), a.spacing().total() + gap);
            row.set(i, new Atom(a.item(), a.code(), a.glyph(), a.width() + advance, a.height(), a.content(),
                    a.kern(), a.inset() + side, a.tail() + side, a.shape(), a.stop(), a.marginNumber(), a.markedSpace(), spacing));
        }
    }

    static float sum(List<Atom> row) { return sum(row, true); }

    static float sum(List<Atom> row, boolean frames) {
        float sum = 0;
        Atom previous = null;
        for (var a : row) {
            if (a.spacingTransparent()) continue;
            sum += a.width() + (previous == null ? 0 : a.kern());
            if (frames) sum += a.frameAdvance(previous);
            previous = a;
        }
        return sum;
    }

    // 上下标只缩放字面。段末标记和文字都以原字号确定行内对齐点。
    static float baselineOffset(PdfFonts.Glyph glyph, RunAlignment alignment, TextStyle style) throws IOException {
        return glyph.baselineOffset(alignment, style.vertical().equals("baseline") ? style.fontSize() : style.size());
    }

    // 混排的实际升部和下伸部可来自不同字面，但倍数行距只乘最高的单个字面行框。
    // w:position 改变上下缘，不改变字面自身的行高。
    static final class LineMetrics {
        private float ascent, descent, normalHeight;
        private TextStyle frameStyle;
        private float frameInset;

        // 边框照常绘制。Word 对以普通空格开头的同格式字符框不增加行高，
        // 格式变化后重新计算。旧式文本域把占位符当作框内内容，普通空白本身不贡献框高。
        float frameInset(Atom atom) {
            var frame = atom.frame();
            if (frame.edge().width() <= 0) {
                frameStyle = null;
                return 0;
            }
            var style = atom.textStyle();
            if (!style.sameFormat(frameStyle)) {
                frameStyle = style;
                frameInset = atom.wordSpace() ? 0 : frame.extent();
            }
            return Character.isSpaceChar(atom.code()) && !atom.formSpace() ? 0 : frameInset;
        }

        void include(float above, float below) {
            include(above, below, above + below);
        }

        private void include(float above, float below, float height) {
            ascent = Math.max(ascent, above);
            descent = Math.max(descent, below);
            normalHeight = Math.max(normalHeight, height);
        }

        void glyph(TextStyle style, float above, float below, float offset, float inset) {
            var fx = style.decoration().effects();
            float top = fx == null ? 0 : fx.above(), bottom = fx == null ? 0 : fx.below();
            float up = style.size() * above + inset, down = style.size() * below + inset;
            float rise = style.position() - offset;
            include(up + rise + top, down - rise + bottom, up + down + top + bottom);
        }

        float ascent() { return ascent; }
        float descent() { return descent; }

        float excess(float measured, float minimum) {
            return Math.max(0, measured - Math.max(minimum, normalHeight));
        }
    }

    record Atom(Inline item, int code, PdfFonts.Glyph glyph, float width, float height, InlineContent content,
                float kern, float inset, float tail, PdfScripts.Cluster shape, Tab stop,
                boolean marginNumber, boolean markedSpace, Tracking spacing) implements WordSpacing.Measured, FontKerning.Glyphs {
        Atom(Inline item, int code, PdfFonts.Glyph glyph, float width, float height, InlineContent content,
             float kern, float inset, float tail, PdfScripts.Cluster shape, Tab stop) {
            this(item, code, glyph, width, height, content, kern, inset, tail, shape, stop, false, markedSpace(code, shape),
                    glyph != null && item instanceof Text t ? measure(t.style(), glyph, code, shape) : Tracking.ZERO);
        }

        private Atom(Text text, int code, PdfFonts.Glyph glyph, float advance, PdfScripts.Cluster shape, Tracking spacing) {
            this(text, code, glyph, Math.max(0, advance), 0, null, 0, 0, 0, shape, null, false, markedSpace(code, shape), spacing);
        }

        Atom asMarginNumber() {
            return new Atom(item, code, glyph, width, height, content, kern, inset, tail, shape, stop, true, markedSpace, spacing);
        }

        @Override public Atom leading() {
            return content instanceof Label label && !label.glyphs().isEmpty() ? Lists.first(label.glyphs()) : this;
        }
        @Override public Atom trailing() {
            return content instanceof Label label && !label.glyphs().isEmpty() ? Lists.last(label.glyphs()) : this;
        }

        String token() { return shape == null ? Character.toString(code) : shape.encoded().token(); }
        @Override public int scalarCount() {
            return shape == null ? 1 : shape.logical().codePointCount(0, shape.logical().length());
        }
        @Override public int glyphCount() { return shape == null ? 1 : shape.encoded().form().inks().size(); }
        @Override public int glyphId(int index) {
            return shape == null ? glyph.id() : shape.encoded().form().inks().get(index).gid();
        }
        InlineBox inline() { return content instanceof InlineBox box ? box : null; }
        @Override public boolean hasBox() { return content instanceof InlineBox; }
        @Override public boolean shaped() { return shape != null; }
        @Override public boolean attached() { return shape != null && shape.attached(); }
        // 附标与空格在同一字面或分属不同字号时，底字都不能独自被裁去、拉伸或移行。
        private static boolean visibleMark(int cp) {
            return cp != 0x034f && Character.getType(cp) != Character.FORMAT
                    && !UnicodeLayout.variationSelector(cp) && UnicodeLayout.mark(cp);
        }

        private static boolean markedSpace(int code, PdfScripts.Cluster shape) {
            if (shape == null || !Character.isSpaceChar(code)) return false;
            var value = shape.logical();
            for (int i = 1; i < value.length();) {
                int cp = value.codePointAt(i);
                if (visibleMark(cp)) return true;
                i += Character.charCount(cp);
            }
            return false;
        }

        Atom withMark(int cp) {
            if (!lineSpace() || !visibleMark(cp)) return this;
            return new Atom(item, code, glyph, width, height, content, kern, inset, tail, shape, stop, marginNumber, true, spacing);
        }

        @Override public boolean joinedTo(WordSpacing.Measured next) {
            return next instanceof Atom b && item == b.item && shape != null && b.shape != null
                    && glyph.nativeFace() && b.glyph.nativeFace() && glyph.source() == b.glyph.source()
                    && shape.contextual(glyph.id()) && b.shape.contextual(b.glyph.id());
        }

        Atom lengthen(float extra) throws IOException {
            var text = (Text) item;
            var cluster = shape.lengthen(extra / text.style().advance(1));
            return cluster == shape ? this : PdfText.shaped(text, glyph, cluster);
        }

        Atom(Inline item, int code, PdfFonts.Glyph glyph, float width, float height, InlineContent content,
             float kern, float inset, float tail) {
            this(item, code, glyph, width, height, content, kern, inset, tail, null, null);
        }
        Atom(Inline item, int code, PdfFonts.Glyph glyph, float width, float height) {
            this(item, code, glyph, width, height, null, 0, 0, 0);
        }
        Atom(InlineDrawing graphic) {
            this(graphic.run(), -1, null, graphic.width(), graphic.height(), graphic, 0, 0, 0);
        }
        Atom positioned(TabLayout tab) { return positioned(tab.stop(), tab.width()); }
        Atom positioned(Tab tab, float extent) {
            return new Atom(item, '\t', null, extent, 0, null, 0, 0, 0, null, tab);
        }
        Atom padded(float left, float right) {
            return new Atom(item, code, glyph, width + left + right, height, content, kern, left, right, shape, stop, marginNumber, markedSpace, spacing);
        }
        @Override public float pitch() { return item instanceof Text t && !tab() ? t.style().chars().pitch() : 0; }
        // 只有整格字形才预留了可借出的半格。使用字体原始进宽，不把字符缩放或网格当成标点空白。
        @Override public boolean fullWidth() { return glyph != null && glyph.em() >= .99f; }
        @Override public float explicitSpacing() { return spacing.explicit(); }
        float tracking(Text text) {
            if (code == 0xA0 || text.halfSpaces()) return width - inset - tail - text.style().advance(glyph.em());
            return spacing.total();
        }
        float baselineOffset(RunAlignment alignment) throws IOException {
            if (alignment == RunAlignment.BASELINE) return 0;
            if (glyph != null) return PdfText.baselineOffset(glyph, alignment, textStyle());
            if (item instanceof DrawingRun run && run.drawing().anchor() == null) {
                return switch (alignment) {
                    case CENTER -> height * .5f;
                    case TOP -> height;
                    default -> 0;
                };
            }
            return 0;
        }
        // 断点入选才预留短横及新开的字符框。延续前一个实际字位的框时不重复计边。
        float breakAdvance(Atom previous) {
            return optionalHyphen() ? hyphenWidth() + frameAdvance(previous) : 0;
        }
        private float hyphenWidth() {
            return Math.max(0, spacing.advance(((Text) item).style(), glyph.em()));
        }
        // 软连字符仅在断点入选后着墨。保留其来源、字面和试排时的字距。
        Atom visibleHyphen() {
            return new Atom((Text) item, '-', glyph, hyphenWidth(), null, spacing);
        }
        // 普通手动换行只结束当前可写区。清除环绕、分栏、分页和段落结束才强制离开这一行。
        boolean continuesBeside() {
            return !hardBreak() || item instanceof LineBreak br && br.advance() == Break.LINE
                    && !br.clearAll() && !br.endsParagraph();
        }
        boolean opensEmptyLine(boolean splitPageMark) {
            if (item instanceof LineBreak br) return !br.endsParagraph();
            return item != Break.PAGE || splitPageMark;
        }
        boolean ideograph() { return EastAsianCharacters.ideograph(code); }
        TextStyle textStyle() {
            // 图形和换行符的样式用于定位，不计入字形的基线。
            return item instanceof DrawingRun || item instanceof LineBreak ? null : item.style();
        }
        private static boolean formSpace(int code, Text text) {
            return code == 0x2002 && text.origin() == Text.Origin.FORM_TEXT;
        }

        boolean formSpace() {
            return !shaped() && item instanceof Text t && formSpace(code, t);
        }

        // 旧式文本域的占位空格和窄不换行空格按原字体槽留高。
        // 带附标的空格需给整个字簇留高。原字体不可用时沿用实际绘制字面。
        PdfFonts.Glyph lineFace(PdfFonts fonts, TextStyle style) throws IOException {
            if (!formSpace() && code != 0x202F) return glyph;
            return spaceFace(fonts, style, glyph, code);
        }

        private static PdfFonts.Glyph spaceFace(PdfFonts fonts, TextStyle style, PdfFonts.Glyph glyph, int code)
                throws IOException {
            if (glyph.nativeFace()) return glyph;
            var space = fonts.find(' ', style.withFont(style.fonts().family(code)));
            return space != null && space.nativeFace() ? space : glyph;
        }

        @Override public float size() {
            var style = textStyle();
            return style == null ? 0 : style.fontSize();
        }
    }

    /** 供图表、控件和公式使用的一行。位置与进宽均为 pt，末簇不计尾字距。 */
    record Placed(Atom atom, float x) {}
    record Run(List<Placed> glyphs, float width) {}

    Run line(String value, TextStyle style) throws IOException {
        return line(value, style, false);
    }

    Run line(String value, TextStyle style, boolean form) throws IOException {
        var builder = new Builder(false, true, form ? Context.FORM : Context.TEXT);
        value = value.replace('\t', ' ');
        var run = style.fonts();
        if (run.languages().drawing() && !run.complex().isEmpty()) {
            for (var part : style.drawingRuns(fonts.unicode, value, run.complex())) builder.add(part);
        } else builder.add(new Text(value, style, ""));
        var row = visual(builder.finish(), 0, style.fonts().rtl(), null).row();
        var placed = new ArrayList<Placed>(row.size());
        float x = 0, spacing = 0;
        for (var a : row) {
            if (a.glyph() == null) continue;
            x += spacing + a.kern();
            placed.add(new Placed(a, x));
            spacing = a.explicitSpacing();
            x += a.width() - spacing;
        }
        return new Run(List.copyOf(placed), Math.max(0, x));
    }

    private enum Context { TEXT, FORM, GROUP }

    Builder builder(boolean vertical, boolean allowKerning) {
        return new Builder(vertical, allowKerning, Context.TEXT);
    }

    // 组合文字按整组宽度分配间隔。w:fitText 的缓存不能先移入单个字素的轮廓。
    Builder grouped(boolean vertical) {
        return new Builder(vertical, false, Context.GROUP);
    }

    private record Source(int start, Text text) {}
    private record Part(int start, int sourceEnd, Text owner, PdfFonts.Glyph glyph, List<TextStyle> marks) {}
    private record Boundary(int offset, Inline marker, boolean preceding) {
        // 合并成簇后，指向前字的标记落在簇后，指向后文的书签落在簇前。
        Boundary rebase(int start, int position) {
            return new Boundary(position + (preceding && offset > start ? 1 : 0), marker, preceding);
        }
    }
    private record Join(int start, int end, Atom atom) {}

    // 先保留原 run 与 UTF-16 起点。字素确定实际字体面，连写由相邻兼容字素共同塑形，
    // 最后才交给容器断行或重新排序。非文字对象和软连字符由调用方保留原有位置。
    final class Builder {
        final ArrayList<Atom> items = new ArrayList<>();
        private final boolean vertical, allowKerning;
        private final Context context;
        private final List<Source> sources = new ArrayList<>();
        private final StringBuilder input = new StringBuilder();
        private final StringBuilder word = new StringBuilder();
        private final List<Part> parts = new ArrayList<>();
        private ArrayDeque<Boundary> inText, inAtoms;
        private int sourceEnd, consumed;
        private boolean kerning, ligatures, wordKern, grid;
        private TextStyle westernPrefix;
        private Text reduced;
        private UnicodeLayout.Script script;

        private Builder(boolean vertical, boolean allowKerning, Context context) {
            this.vertical = vertical;
            this.allowKerning = allowKerning;
            this.context = context;
        }

        void add(Text t) throws IOException {
            grid |= t.style().chars().pitch() > 0;
            ligatures |= t.style().fonts().hasLigatures();
            kerning |= t.style().kern() || t.style().kernPunctuation();
            if (t.hyphen() == Hyphen.OPTIONAL) {
                flush();
                items.add(new Atom(t, 0xad, fonts.glyph('-', t.style()), 0, 0));
                return;
            }
            String value = t.hyphen() == Hyphen.NO_BREAK ? "-" : t.value();
            if (value.isEmpty()) return;
            sources.add(new Source(input.length(), t));
            input.append(value);
        }

        // 标记可落在字素或连写簇内部，实际字形和断行均保持整簇。
        void mark(Inline marker) {
            mark(marker, false);
        }

        // 字符参照取前一源字符的起点。格式控制符没有独立字面，起点是前一簇的末端。
        // 在塑形前保留这一边界，不把它挪到下一字或换行符之后。
        boolean markCharacter(Inline marker) {
            boolean after = !input.isEmpty() && Character.getType(input.codePointBefore(input.length())) == Character.FORMAT;
            mark(marker, !after);
            return after;
        }

        private void mark(Inline marker, boolean preceding) {
            if (inText == null) {
                inText = new ArrayDeque<>();
                inAtoms = new ArrayDeque<>();
            }
            inText.addLast(new Boundary(input.length(), marker, preceding));
        }

        // 输入按 UTF-16 计数，字形选择和大小写转换后不再从输出文字长度倒推原位置。
        private void beforeCluster(int end) {
            while (inText != null && !inText.isEmpty() && inText.getFirst().offset() < end) {
                bind(inAtoms, inText.removeFirst().rebase(consumed, items.size()));
            }
            consumed = end;
        }

        // 同一簇内可同时有书签和本次唯一的字符参照，按落位后的顺序登记。
        private static void bind(ArrayDeque<Boundary> queue, Boundary mark) {
            if (queue.isEmpty() || queue.getLast().offset() <= mark.offset()) queue.addLast(mark);
            else {
                var after = queue.removeLast();
                queue.addLast(mark);
                queue.addLast(after);
            }
        }

        void flush() throws IOException {
            if (!sources.isEmpty()) {
                String value = input.toString();
                int[] boundaries = fonts.unicode.characters(value);
                int at = 0;
                reduced = null;
                for (int i = 1; i < boundaries.length; i++) {
                    int start = boundaries[i - 1];
                    sourceEnd = boundaries[i];
                    boolean split = false;
                    while (start < boundaries[i]) {
                        while (at + 1 < sources.size() && sources.get(at + 1).start() <= start) {
                            at++;
                            reduced = null;
                        }
                        var t = sources.get(at).text();
                        int cp = value.codePointAt(start), end = boundaries[i];
                        int nextChar = start + Character.charCount(cp);
                        // 前置控制符与后面的基字可能同属一个字素。只跳过前缀，再按基字找所属 run。
                        // 簇内的连接符和选择符仍交给塑形，零宽空格保留为显式断点。
                        if (cp != 0x200b && control(cp)) {
                            start = nextChar;
                            continue;
                        }
                        if (nextChar < end && EastAsianCharacters.separateVoicing(cp, value.charAt(nextChar))) end = nextChar;
                        // 同一字素被显式格式切开后，非占位附标仍属于前面的基字。
                        if (split && nonspacing(cp) && attach(t, cp)) {
                            start = nextChar;
                            continue;
                        }
                        // 仅颜色、下划线或链接变化不拆簇。字号或字面不同的显式格式仍按原位置切分。
                        String link = t.link();
                        for (int j = at + 1; j < sources.size() && sources.get(j).start() < end; j++) {
                            var source = sources.get(j);
                            int nextCode = value.codePointAt(source.start());
                            if (control(nextCode)) continue;
                            var next = source.text();
                            if (!sameFace(t.style(), next.style(), cp)) {
                                if (nonspacing(nextCode)) link = uniqueLink(link, next.link());
                                end = source.start();
                                break;
                            }
                            link = uniqueLink(link, next.link());
                        }
                        emit(t.withLink(link), value, start, end, at);
                        split = true;
                        start = end;
                    }
                }
                finishWord();
                sources.clear();
                input.setLength(0);
            }
            // 段尾、空行及真实行内对象之前的书签仍须独立落位。
            while (inText != null && !inText.isEmpty()) {
                var last = inText.removeFirst();
                inAtoms.addLast(new Boundary(items.size(), last.marker(), last.preceding()));
            }
            consumed = 0;
            westernPrefix = null;
        }

        private static boolean control(int cp) {
            return UnicodeLayout.variationSelector(cp) || Character.getType(cp) == Character.FORMAT;
        }

        private static boolean nonspacing(int cp) {
            return Character.getType(cp) == Character.NON_SPACING_MARK
                    || Character.getType(cp) == Character.ENCLOSING_MARK;
        }

        private boolean attach(Text t, int cp) throws IOException {
            finishWord();
            int base = items.size() - 1;
            while (base >= 0 && items.get(base).attached()) base--;
            if (base < 0 || !(items.get(base).item() instanceof Text)) return false;
            var glyph = fonts.find(cp, t.style());
            if (glyph == null || glyph.missingSymbol() || glyph.symbol() || glyph.sbix() != null) return false;
            var shape = fonts.attachedMark(cp, glyph, items.get(base).width(), t.style());
            items.set(base, items.get(base).withMark(cp));
            items.add(new Atom(t, cp, glyph.shaped(shape, glyph.id()), 0, 0, null, 0, 0, 0, shape, null));
            return true;
        }

        private void emit(Text t, String value, int start, int end, int at) throws IOException {
            int cp = value.codePointAt(start);
            var style = t.style();
            if (cp != 0xa0) westernPrefix = cp >= ' ' && cp != 0x200b && !style.fonts().eastAsian(cp) ? style : null;
            else if (!style.sameFormat(westernPrefix)) westernPrefix = null;
            if (cp == '\n' || cp == '\r' || cp == '\t' || cp == 0x200b) {
                finishWord();
                beforeCluster(sourceEnd);
                items.add(cp == '\t' || cp == 0x200b ? new Atom(t, cp, null, 0, 0)
                        : new Atom(Break.LINE, -1, null, 0, 0));
                return;
            }
            // 小型大写仅缩小字面和普通空格。德文字体保留缩小的 ß。
            boolean smallSpace = cp == ' ' && !t.halfSpaces();
            if (style.caps() == Capitals.SMALL && (smallSpace || Character.isLowerCase(cp))) {
                boolean sharpS = cp == 'ß' && style.fonts().hyphenator() == HyphenationRules.DE;
                String source = value.substring(start, end);
                String upper = sharpS ? source : source.toUpperCase(Locale.ROOT);
                if (smallSpace || sharpS || !upper.equals(source)) {
                    if (reduced == null || style.fonts().hyphenator() != null || !reduced.link().equals(t.link())) {
                        reduced = new Text(style.fonts().hyphenator() == null ? t.value() : source,
                                style.reducedCapital(), t.link(), false, null, null, t.origin());
                    }
                    int[] edges = fonts.unicode.characters(upper);
                    for (int i = 1; i < edges.length; i++) cluster(reduced, upper, edges[i - 1], edges[i], at);
                    return;
                }
            }
            cluster(t, value, start, end, at);
        }

        // 同一字素可跨 run。半角浊音和半浊音有自己的字位，须保留各自的原始字距与网格。
        // 不在此处切开字素，仍按整簇选面、塑形、保留链接并生成 ToUnicode。
        private List<TextStyle> voicing(String value, int start, int end, int at) {
            int pos = start + Character.charCount(value.codePointAt(start));
            if (pos >= end || context == Context.GROUP || !EastAsianCharacters.spacingVoicing(value.charAt(pos)))
                return List.of();
            var marks = new ArrayList<TextStyle>();
            for (; pos < end; pos++) {
                if (!EastAsianCharacters.spacingVoicing(value.charAt(pos))) return List.of();
                while (at + 1 < sources.size() && sources.get(at + 1).start() <= pos) at++;
                marks.add(sources.get(at).text().style());
            }
            return marks;
        }

        private void cluster(Text t, String value, int start, int end, int at) throws IOException {
            int cp = value.codePointAt(start);
            var style = t.style();
            boolean single = end - start == Character.charCount(cp);
            var glyph = single ? fonts.find(cp, style) : fonts.find(cp, style, value.substring(start, end));
            if (glyph == null && !single) {
                // 没有任何候选能够承载整个组合时才保留可见分量。选择符不能单独占字位。
                for (int i = start; i < end;) {
                    int code = value.codePointAt(i);
                    int next = i + Character.charCount(code);
                    if (!control(code)) cluster(t, value, i, next, at);
                    i = next;
                }
                return;
            }
            if (glyph == null) glyph = context == Context.FORM ? fonts.placeholder(style, 1) : fonts.glyph(cp, style);
            int alternate = fonts.textVariant(cp, glyph, style.fonts(), vertical);
            PdfScripts.Cluster variant = null;
            if (alternate != glyph.id()) {
                variant = fonts.singleGlyph(Character.toString(cp), glyph.source(), alternate);
                glyph = glyph.shaped(variant, alternate);
            }
            var run = style.fonts();
            boolean adjacent = !parts.isEmpty() && canAppend(t, glyph);
            var joined = glyph.symbol() || glyph.sbix() != null ? null
                    : fonts.unicode.joiningScript(cp, run, adjacent ? script : null);
            boolean connected = joined != null;
            if (!adjacent || !connected || !script.canJoin(joined)) finishWord();
            if (!single || connected) {
                boolean kern = style.kernFrom() == 0 ? glyph.nativeFace() : style.kern();
                if (parts.isEmpty()) {
                    script = connected ? joined : fonts.unicode.script(cp, run);
                    wordKern = allowKerning && script.code().equals("Arab") && kern;
                } else wordKern &= kern;
                parts.add(new Part(word.length(), sourceEnd, t, glyph, single ? List.of() : voicing(value, start, end, at)));
                word.append(value, start, end);
                if (!connected) finishWord();
            } else {
                beforeCluster(sourceEnd);
                plain(items, t, cp, glyph, variant, westernPrefix != null);
            }
        }

        private boolean canAppend(Text t, PdfFonts.Glyph glyph) {
            var base = Lists.first(parts);
            var run = t.style().fonts();
            var prior = base.owner().style().fonts();
            return t.style().fontSize() == base.owner().style().fontSize()
                    && run.rtl() == prior.rtl() && run.embedding() == prior.embedding()
                    && run.ligatures().equals(prior.ligatures())
                    && base.glyph().source() == glyph.source()
                    && base.glyph().simulateBold() == glyph.simulateBold()
                    && base.glyph().simulateItalic() == glyph.simulateItalic();
        }

        private void finishWord() throws IOException {
            if (parts.isEmpty()) return;
            var first = Lists.first(parts);
            var clusters = fonts.shape(word.toString(), first.glyph(), first.owner().style().fonts(), script.rtl(), wordKern);
            int offset = 0, owner = 0;
            for (var cluster : clusters) {
                var part = parts.get(owner++);
                offset += cluster.logical().length();
                String link = part.owner().link();
                while (owner < parts.size() && parts.get(owner).start() < offset) {
                    var next = parts.get(owner++).owner();
                    link = uniqueLink(link, next.link());
                }
                beforeCluster(parts.get(owner - 1).sourceEnd());
                items.add(shaped(part.owner().withLink(link), part.glyph(), cluster, part.marks()));
            }
            if (clusters.isEmpty()) {
                // 某些后端将控制字形全部省略时，至少保留每个可见分量，不吞掉附标。
                for (int j = 0; j < parts.size(); j++) {
                    var part = parts.get(j);
                    beforeCluster(part.sourceEnd());
                    var t = part.owner();
                    int end = j + 1 == parts.size() ? word.length() : parts.get(j + 1).start();
                    for (int i = part.start(); i < end;) {
                        int cp = word.codePointAt(i);
                        if (!control(cp)) {
                            var glyph = i == part.start() ? part.glyph() : fonts.find(cp, t.style());
                            if (glyph == null) glyph = context == Context.FORM ? fonts.placeholder(t.style(), 1) : fonts.glyph(cp, t.style());
                            plain(items, t, cp, glyph, null, false);
                        }
                        i += Character.charCount(cp);
                    }
                }
            }
            word.setLength(0);
            parts.clear();
        }

        List<Atom> finishOnGrid() throws IOException { return finish(grid); }

        ArrayList<Atom> finish() throws IOException { return finish(false); }

        private ArrayList<Atom> finish(boolean snap) throws IOException {
            flush();
            var result = assemble(ligatures ? findLigatures(items) : List.of());
            if (allowKerning && kerning) applyKerning(result);
            if (snap) snapToChars(result);
            if (inAtoms == null || inAtoms.isEmpty()) return result;
            // 标记不打断字偶距和网格，也不在字簇之间制造新的宽度。
            var marked = new ArrayList<Atom>(result.size() + inAtoms.size());
            int from = 0;
            for (var boundary : inAtoms) {
                while (from < boundary.offset() && from < result.size()) marked.add(result.get(from++));
                marked.add(new Atom(boundary.marker(), -1, null, 0, 0));
            }
            while (from < result.size()) marked.add(result.get(from++));
            return marked;
        }

        // 连字会改变源位置对应的字簇序号。标记在连字内部时归到连字起点。
        private ArrayList<Atom> assemble(List<Join> joins) {
            if (joins.isEmpty()) return items;
            var result = new ArrayList<Atom>(items.size());
            var positions = inAtoms == null ? null : new ArrayDeque<Boundary>();
            int next = 0;
            for (int i = 0; i <= items.size();) {
                var join = next < joins.size() && joins.get(next).start() == i ? joins.get(next++) : null;
                int end = join == null ? i + 1 : join.end();
                while (inAtoms != null && !inAtoms.isEmpty() && inAtoms.getFirst().offset() < end) {
                    bind(positions, inAtoms.removeFirst().rebase(i, result.size()));
                }
                if (i < items.size()) result.add(join == null ? items.get(i) : join.atom());
                i = end;
            }
            inAtoms = positions;
            return result;
        }
    }

    // 多个互相冲突的目标不能合并成一个新热点，保留基字本来的链接。
    private static String uniqueLink(String current, String next) {
        if (current == null || next.isEmpty() || current.equals(next)) return current;
        return current.isEmpty() ? next : null;
    }

    private static boolean sameFace(TextStyle a, TextStyle b, int cp) {
        return a.fontSize() == b.fontSize() && a.bold() == b.bold() && a.italic() == b.italic()
                && a.fonts().family(cp).equals(b.fonts().family(cp)) && a.fonts().rtl() == b.fonts().rtl()
                && a.fonts().embedding() == b.fonts().embedding();
    }

    static boolean balancedBold(Atom space, Atom following) {
        if (!(space.item() instanceof Text t) || !t.halfSpaces() || !t.style().bold()) return false;
        return following.item() instanceof Text next && next.style().bold()
                && (next.halfSpaces() || following.glyph() != null && following.glyph().eastAsian())
                && t.style().scaleX() == next.style().scaleX() && t.style().size() == next.style().size()
                && t.style().fonts().eastAsia().equals(next.style().fonts().eastAsia());
    }

    // 选面和塑形完成后结算一次。显式字距用于断行与末字留白，总增量用于实际进宽和绘制。
    // 字偶距、字符网格居中留白和行内压缩只改变相邻位置，保留这一结果。
    private record Tracking(float explicit, float total) {
        private static final Tracking ZERO = new Tracking(0, 0);

        float advance(TextStyle style, float em) { return style.advance(em) + total; }
    }

    Atom autoHyphen(Text text) throws IOException {
        var style = text.style();
        var glyph = fonts.glyph('-', style);
        var spacing = measure(style, glyph, '-', null);
        return new Atom(text, '-', glyph, spacing.advance(style, glyph.em()), null, spacing);
    }

    // 缓存标记按控件字位计宽，不按正文符号再分配全半角字距。
    static float controlMarkAdvance(TextStyle style, PdfFonts.Glyph glyph) {
        return measure(style, glyph, 0, null).advance(style, glyph.em());
    }

    private static Tracking measure(TextStyle style, PdfFonts.Glyph glyph, int cp, PdfScripts.Cluster cluster) {
        return measure(style, glyph, cp, cluster, glyph.scaleAdjustment(style));
    }

    private static Tracking measure(TextStyle style, PdfFonts.Glyph glyph, int cp, PdfScripts.Cluster cluster,
                                    float adjustment) {
        float grid = style.chars().extra();
        boolean balanced = style.chars().balanceSpaces();
        if (grid != 0 && balanced && glyph.eastAsian()
                && EastAsianCharacters.halfGrid(style, cp, glyph.em(), glyph.nativeFace() && glyph.proportionalEastAsian())) {
            grid *= .5f;
        }
        float explicit = balanced && glyph.nativeFace()
                ? EastAsianCharacters.tracking(style, cp, glyph.em(), glyph.eastAsian(), glyph.proportionalEastAsian())
                : style.tracking();
        if (cluster != null) explicit = clusterTracking(explicit, cluster.logical());
        float total = explicit + grid + adjustment;
        return explicit == 0 && total == 0 ? Tracking.ZERO : new Tracking(explicit, total);
    }

    private void plain(List<Atom> atoms, Text text, int cp, PdfFonts.Glyph glyph, PdfScripts.Cluster variant,
                       boolean westernSpace) throws IOException {
        var style = text.style();
        // 旧式文本域的 EN 占位符沿用留高的字体槽。普通空格回退时按实际字形排。
        Tracking spacing;
        if (variant == null && !text.halfSpaces() && (cp == 0x2002 || cp == 0x2003)) {
            var face = Atom.formSpace(cp, text) ? Atom.spaceFace(fonts, style, glyph, cp) : glyph;
            spacing = measure(style, glyph, cp, null, glyph.fixedSpaceAdjustment(style, face, cp == 0x2002));
        } else {
            spacing = measure(style, glyph, cp, variant);
        }
        float width;
        if (text.halfSpaces()) {
            float em = glyph.nativeFace() && !glyph.eastAsian() && fonts.balancedAverage(style.fonts())
                    ? glyph.averageWidth() : glyph.balancedSpace();
            width = style.advance(em) + spacing.explicit();
        } else {
            // 西文版式的 U+00A0 按普通空格计宽。东亚版式只在西文之后借用该宽度，仍保留原字符。
            float em = cp == 0xA0 && (!style.fonts().eastSpacing() || westernSpace) ? glyph.spaceWidth() : glyph.em();
            width = spacing.advance(style, em);
        }
        var current = new Atom(text, cp, glyph, width, variant, spacing);
        // 平衡空格的半格宽度来自同一东亚字体。空格本身用西文字体，不一定带有模拟粗体进宽。
        if (glyph.eastAsian() && glyph.boldAdvance() > 0) {
            for (int j = atoms.size() - 1; j >= 0 && balancedBold(atoms.get(j), current); j--) {
                var a = atoms.get(j);
                var s = a.textStyle();
                float half = s.advance(glyph.balancedSpace()) + a.explicitSpacing();
                atoms.set(j, new Atom((Text) a.item(), a.code(), a.glyph(), half, null, a.spacing()));
            }
        }
        atoms.add(current);
    }

    // 选形后按实际相邻字形计算。比如 ff 合成一个字形后，后面的句点不能继续使用 f 与句点的字偶距。
    // 间距属于两个字形之间，不能并进前一字的字宽，否则换行后仍会残留。
    private void applyKerning(List<Atom> items) throws IOException {
        Atom previous = null;
        for (int i = 0; i < items.size(); i++) {
            var b = items.get(i);
            if (b.item() instanceof DistributedLabel || b.attached()) continue;
            var a = previous;
            previous = b;
            // 断字机会不占网格宽度，但会中断字偶距。书签不参与分词和配对。
            if (a == null || a.optionalHyphen() || b.optionalHyphen()) continue;
            if (!(a.item() instanceof Text left) || !(b.item() instanceof Text right) || a.glyph() == null || b.glyph() == null
                    || left.halfSpaces() || right.halfSpaces()) continue;
            float kern = a.fullWidth() && b.fullWidth()
                    ? PunctuationPairs.kern(left.style(), a.code(), right.style(), b.code()) : 0;
            if (kern == 0 && left.style().kern() && right.style().kern()
                    && left.style().fontSize() == right.style().fontSize()) {
                // 连写时已由塑形器应用的定位不可再叠加。阿拉伯词中显式关闭的区段也保持关闭。
                if (a.shape() != null && b.shape() != null && (a.shape().kerned() || b.shape().kerned()
                        || fonts.unicode.script(a.code(), left.style().fonts()).code().equals("Arab"))) continue;
                boolean western = latinPair(a.code()) && latinPair(b.code());
                // 隐式字偶距只借用西文字库的字对。全角标点继续由上面的语言规则控制。
                if ((left.style().kernFrom() == 0 || right.style().kernFrom() == 0)
                        && (!western || eastSlot(a) || eastSlot(b))) continue;
                boolean openType = right.style().fonts().openType() && western;
                boolean ligatures = left.style().fonts().hasLigatures() && right.style().fonts().hasLigatures();
                kern = right.style().advance(fonts.kern(a, b, openType, ligatures));
            }
            if (kern != 0) items.set(i, new Atom(b.item(), b.code(), b.glyph(), b.width(), b.height(), b.content(),
                    kern, b.inset(), b.tail(), b.shape(), b.stop(), b.marginNumber(), b.markedSpace(), b.spacing()));
        }
    }

    private static boolean latinPair(int cp) {
        if (cp < 0) return false;
        return switch (Character.UnicodeScript.of(cp)) {
            case LATIN, COMMON -> true;
            default -> false;
        };
    }

    private static boolean latin(Atom a) {
        return a.glyph() != null && a.shape() == null && !a.glyph().missingSymbol() && !a.glyph().symbol()
                && Character.isBmpCodePoint(a.code()) && Character.isLetter(a.code())
                && Character.UnicodeScript.of(a.code()) == Character.UnicodeScript.LATIN;
    }

    // 仅组合 BMP 拉丁字母，一个排版单位正好对应一个 UTF-16 单元。
    // 允许跨相邻的同样式 run，但不把颜色、链接或字体不同的字符合成一个字形。
    private List<Join> findLigatures(List<Atom> items) throws IOException {
        var result = new ArrayList<Join>();
        for (int i = 0; i < items.size();) {
            var first = items.get(i);
            if (!(first.item() instanceof Text text) || !text.style().fonts().hasLigatures() || !latin(first)) {
                i++;
                continue;
            }
            int begin = i;
            var word = new StringBuilder();
            while (i < items.size()) {
                var a = items.get(i);
                if (!(a.item() instanceof Text t) || !latin(a) || !t.style().sameFormat(text.style())
                        || !java.util.Objects.equals(t.link(), text.link()) || a.glyph().font() != first.glyph().font()) break;
                word.appendCodePoint(a.code());
                i++;
            }
            if (word.length() > 1) for (var ligature : fonts.ligatures(word.toString(), first.glyph(), text.style().fonts())) {
                int at = begin + ligature.offset();
                var cluster = ligature.cluster();
                var base = items.get(at).glyph();
                var glyph = shaped((Text) items.get(at).item(), base, cluster);
                result.add(new Join(at, at + cluster.logical().length(), glyph));
            }
        }
        return result;
    }

    private static Atom shaped(Text text, PdfFonts.Glyph glyph, PdfScripts.Cluster cluster) throws IOException {
        return shaped(text, glyph, cluster, List.of());
    }

    private static Atom shaped(Text text, PdfFonts.Glyph glyph, PdfScripts.Cluster cluster,
                               List<TextStyle> marks) throws IOException {
        var shaped = glyph.shaped(cluster, glyph.id());
        var spacing = measure(text.style(), shaped, cluster.first(), cluster);
        if (!marks.isEmpty() && cluster.distinctAdvances(marks.size() + 1)) {
            // 簇内每个字位之后的字距都移入轮廓；末位仍由行内末字、字距、绘制等规则统一处理。
            float unit = 1000 / text.style().advance(1);
            float shift = 0;
            float[] offsets = null;
            int pos = Character.charCount(cluster.first());
            for (int i = 0; i < marks.size(); i++) {
                shift += spacing.total();
                if (!Float.isFinite(shift * unit)) return shaped(text, glyph, cluster);
                if (shift != 0) {
                    if (offsets == null) offsets = new float[marks.size()];
                    offsets[i] = shift * unit;
                }
                spacing = measure(marks.get(i), shaped, cluster.logical().charAt(pos + i), null);
            }
            if (offsets != null) {
                cluster = cluster.spaced(offsets);
                shaped = glyph.shaped(cluster, glyph.id());
            }
        }
        float advance = text.style().advance(shaped.em()) + spacing.total();
        return new Atom(text, cluster.first(), shaped, advance, cluster, spacing);
    }

    // 断行按逻辑顺序完成。出图时根据嵌入层级重排，不反转英语、数字或连字内部的代码点。
    // gaps 和字素同步重排，调用方可按返回行的下标取用，分散对齐按视觉边界传 null。
    VisualOrder visual(List<Atom> row, int markerEnd, boolean rtl, Marker marker) throws IOException {
        if (row.isEmpty() || !rtl && row.stream().noneMatch(a -> a.shape() != null || rtl(a, false) || embedded(a) ||
                a.code() >= 0 && Character.getDirectionality(a.code()) == Character.DIRECTIONALITY_ARABIC_NUMBER)) {
            return new VisualOrder(row, null);
        }
        // 只投影本行已经选定的位置。相同外观的空格可能有不同的资格，镜像标点可能重新塑形。
        var result = new VisualOrder(row.size());
        if (!rtl && markerEnd > 0) {
            visualMarker(result, row, markerEnd, false, marker);
            result.add(row.get(markerEnd - 1), markerEnd - 1);
        }
        // 段落决定各方向串的先后，w:rtl 决定串内中性标点的方向。相邻的样式和链接不分割方向串。
        int i = rtl ? row.size() - 1 : markerEnd;
        int step = rtl ? -1 : 1;
        while (i >= markerEnd && i < row.size()) {
            // 制表位相对段落起点定位。混排时按段落方向分隔各列，不能让拉丁文字把 Tab 带到另一侧。
            if (row.get(i).tab()) {
                result.add(row.get(i), i);
                i += step;
                continue;
            }
            int start = i;
            boolean direction = runDirection(row, i, markerEnd, rtl, rtl);
            do i += step;
            while (i >= markerEnd && i < row.size() && !row.get(i).tab()
                    && runDirection(row, i, markerEnd, rtl, direction) == direction);
            var group = rtl ? row.subList(i + 1, start + 1) : row.subList(start, i);
            directional(result, group, direction, rtl ? i + 1 : start, true);
        }
        if (rtl && markerEnd > 0) {
            result.add(row.get(markerEnd - 1), markerEnd - 1);
            visualMarker(result, row, markerEnd, true, marker);
        }
        return result;
    }

    /** 双向处理只给出字素的排列与来源，不修改调用方的断点或调整位置。 */
    record VisualOrder(List<Atom> row, int[] source) {
        private VisualOrder(int size) {
            this(new ArrayList<>(size), new int[size]);
        }

        private void add(Atom atom, int index) {
            source[row.size()] = index;
            row.add(atom);
        }

        int logical(int index) { return source == null ? index : source[index]; }
    }

    // 编号按段落方向独立重排，后缀制表位不参与。RTL 的 12.3. 显示为 .12.3，数位顺序不变。
    private void visualMarker(VisualOrder result, List<Atom> row, int end, boolean rtl, Marker marker) throws IOException {
        var label = row.subList(0, end - 1);
        if (marker.bullet() || marker.picture() != null) {
            for (int i = 0; i < label.size(); i++) result.add(label.get(i), i);
        } else directional(result, label, rtl, 0, false);
    }

    private static boolean embedded(Atom atom) {
        return atom.item() instanceof Text t && t.style().fonts().embedding() != 0;
    }

    static boolean rtl(Atom atom, boolean fallback) {
        return atom.item() instanceof Text t ? t.style().fonts().rtl() : fallback;
    }

    // 行内图是中性对象。按逻辑前文归组，不能让从右向左的扫描将它并入后面的反向空格。
    private static boolean runDirection(List<Atom> row, int i, int markerEnd, boolean paragraph, boolean current) {
        return row.get(i).item() instanceof DrawingRun
                ? drawingRtl(row, i, markerEnd, paragraph) : rtl(row.get(i), current);
    }

    static boolean drawingRtl(List<Atom> row, int i, int markerEnd, boolean paragraph) {
        return i > markerEnd ? rtl(row.get(i - 1), paragraph) : paragraph;
    }

    // 仅含一种强方向的成对括号随内容定向，纯数字、混合书写和未闭合的括号仍由 BiDi 判定。
    // 只在求嵌入级别的临时串上等长替换，实际文字、字素和链接均使用原始 Atom。
    private static void resolvePairs(StringBuilder text, boolean rtl) {
        int[] opens = null;
        int depth = 0, left = -1, right = -1;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            if ("([{".indexOf(cp) >= 0) {
                if (opens == null) opens = new int[text.length()];
                opens[depth++] = i;
            } else if (depth > 0) {
                int close = ")]}".indexOf(cp);
                if (close >= 0) {
                    int start = opens[--depth];
                    if (text.charAt(start) != "([{".charAt(close)) depth = 0;
                    else if (rtl ? left > start && right < start : right > start && left < start) {
                        char mark = rtl ? '\u200e' : '\u200f';
                        text.setCharAt(start, mark);
                        text.setCharAt(i, mark);
                    }
                } else switch (Character.getDirectionality(cp)) {
                    case Character.DIRECTIONALITY_LEFT_TO_RIGHT -> left = i;
                    case Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> right = i;
                }
            }
            i += Character.charCount(cp);
        }
    }

    private void directional(VisualOrder result, List<Atom> group, boolean rtl, int start, boolean body) throws IOException {
        var text = new StringBuilder();
        var items = group.toArray(Atom[]::new);
        var levels = new byte[items.length];
        boolean hasEmbedding = false;
        for (var item : items) {
            text.appendCodePoint(item.code() < 0 ? 0xfffc : item.code());
            hasEmbedding |= embedded(item);
        }
        byte[] embeddings = null;
        if (hasEmbedding) {
            embeddings = new byte[text.length()];
            int at = 0;
            for (var item : items) {
                int next = at + Character.charCount(item.code());
                if (item.item() instanceof Text t) {
                    java.util.Arrays.fill(embeddings, at, next, (byte) t.style().fonts().embedding());
                }
                at = next;
            }
        }
        if (body && !hasEmbedding) resolvePairs(text, rtl);
        var order = fonts.unicode.levels(text.toString(), embeddings, rtl);
        int offset = 0;
        for (int i = 0; i < items.length; i++) {
            var atom = items[i];
            levels[i] = (byte) order.applyAsInt(offset);
            int cp = atom.code();
            offset += Character.charCount(cp);
            if ((levels[i] & 1) != 0 && cp >= 0 && Character.isMirrored(cp) && atom.item() instanceof Text t) {
                String logical = atom.shape() == null ? Character.toString(cp) : atom.shape().logical();
                var mirror = fonts.shape(logical, atom.glyph(), t.style().fonts(), true, false);
                if (!mirror.isEmpty()) items[i] = shaped(t, atom.glyph(), Lists.first(mirror));
            }
        }
        // 双向重排移动字素，保留基字后面不同字号附标的先后顺序。
        Integer[] indices = new Integer[items.length];
        for (int i = 0; i < indices.length; i++) indices[i] = i;
        for (int i = 0; i < items.length; i++) {
            if ((levels[i] & 1) == 0 || i + 1 == items.length || !items[i + 1].attached()) continue;
            int end = i + 1;
            while (end < items.length && items[end].attached()) levels[end++] = levels[i];
            java.util.Collections.reverse(java.util.Arrays.asList(indices).subList(i, end));
            i = end - 1;
        }
        if (items.length > 0) fonts.unicode.reorder(levels, indices);
        for (int index : indices) result.add(items[index], start + index);
    }

}

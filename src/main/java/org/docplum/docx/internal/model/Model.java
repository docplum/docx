package org.docplum.docx.internal.model;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.drawing.svg.SvgPicture;
import org.docplum.docx.internal.model.drawing.Anchor;
import org.docplum.docx.internal.model.drawing.Anchor.Axis;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.model.drawing.Gradient.Stop;
import org.docplum.docx.internal.model.drawing.PictureFrame;
import org.docplum.docx.internal.model.drawing.TextBox;
import org.docplum.docx.internal.model.section.Section;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.text.HeadingReference;
import org.docplum.docx.internal.model.text.NumberText;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphFrame;
import org.docplum.docx.internal.model.text.ParagraphStyle.Tab;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.typography.font.FontFallbacks;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.docplum.docx.internal.typography.font.FontNames.SYMBOL_KEYS;
import static org.docplum.docx.internal.typography.font.FontNames.fontKey;

/** 输出端共享的文档结构，除比例和像素外，长度单位均为磅。 */
public final class Model {
    private Model() {}

    public record Document(List<Section> sections, List<Note> notes, List<String> warnings, FontFallbacks fontFallbacks,
                           BookmarkNames bookmarks, String author,
                           Set<String> marginHeadings, Set<String> pairedFonts, UnicodeLayout unicode) {
        public Document withFonts(FontFallbacks fonts) {
            return new Document(sections, notes, warnings, fonts, bookmarks, author,
                    marginHeadings, pairedFonts, unicode);
        }
    }

    public record PrivateSymbol(String family, int code) {
        // Symbol 的 .notdef 字面宽高分别为 32/64 和 40/64 em，边厚 1/64 em。
        public static final float ADVANCE = .6f;
        public static final float WIDTH = .5f;
        public static final float HEIGHT = .625f;
        public static final float BORDER = 1f / 64;

        // Unicode 非字符与私用区都没有跨字库的通用含义，仅接受原字体提供的字形。
        public static boolean appliesTo(int cp) {
            return cp >= 0xe000 && (Character.getType(cp) == Character.PRIVATE_USE || noncharacter(cp));
        }

        private static boolean noncharacter(int cp) {
            return cp >= 0xfdd0 && cp <= 0xfdef || (cp & 0xffff) >= 0xfffe;
        }

        public static PrivateSymbol of(TextStyle style, int cp) {
            return new PrivateSymbol(style.fonts().family(cp), cp);
        }

        public String warning(DocxDocument.MissingSymbol mode) {
            String shown = mode == DocxDocument.MissingSymbol.BOX ? "空框" : "等宽空白";
            if (noncharacter(code)) {
                return "Unicode 非字符 U+%04X 在字体 %s 中无字形，已保留%s".formatted(code, family, shown);
            }
            return "字体 %s 缺少私用符号 U+%04X，已保留%s".formatted(family, code, shown);
        }
    }

    // Word 允许引用与声明只差大小写。跳转目标需恢复声明的拼写。
    // 若源文件存在大小写冲突，仍可精确匹配，不猜测歧义目标。
    public record BookmarkNames(Set<String> exact, Map<String, String> folded) {
        public static BookmarkNames of(Set<String> names) {
            var aliases = new HashMap<String, String>();
            for (var name : names) aliases.merge(name.toLowerCase(Locale.ROOT), name, (a, b) -> "");
            return new BookmarkNames(Set.copyOf(names), Map.copyOf(aliases));
        }

        public String resolve(String name) {
            return resolve(name, "");
        }

        // 没有声明时才允许退到其他名字空间。存在两个不同拼写时仍返回空。
        public String resolve(String name, String missing) {
            return exact.contains(name) ? name : folded.getOrDefault(name.toLowerCase(Locale.ROOT), missing);
        }
    }
    public record Note(String key, String mark, boolean end, List<Block> body, NoteDividers dividers,
                       boolean beneathText, int columns) {}
    public record NoteDividers(List<Block> normal, List<Block> continued, List<Block> notice) {}

    public sealed interface Block permits Paragraph, Table {
        default ParagraphFrame positionedFrame() {
            if (this instanceof Table table) return table.frame();
            var style = ((Paragraph) this).style();
            return style.pageFrame() ? style.frame() : null;
        }
    }

    // w:legacy 生效时，正文须同时给悬挂缩进、旧式缩进和编号后的最小间距留出位置。
    public record LegacySpacing(float space, float indent) {
        public float minimum(float hanging) { return Math.max(hanging, indent); }
    }

    public record Marker(String text, TextStyle style, boolean bullet, String suffix, String align, String chapter,
                         String fullNumber, Picture picture, LegacySpacing legacy, boolean generated) {
        public Marker(String text, TextStyle style, boolean bullet, String suffix, String align) {
            this(text, style, bullet, suffix, align, "", "", null, null, false);
        }

        public boolean isEmpty() { return text.isEmpty(); }
        public boolean leadingTextTab() {
            return picture == null && legacy == null && suffix.equals("tab")
                    && (align.equals("left") || align.equals("start"));
        }
        public int pictureCount() { return picture == null ? 0 : text.codePointCount(0, text.length()); }
        public float pictureWidth() { return picture.width() + picture.effect().left() + picture.effect().right(); }
        public float pictureHeight() { return picture.height() + picture.effect().top() + picture.effect().bottom(); }

        // PDF 画布拉伸图片时线宽按磅保持不变。整枚编号缩小时，外框也要一同缩放。
        public Picture pictureForScale(float scale) {
            var f = picture.frame();
            if (scale >= 1 || f.border().width() == 0) return picture;
            var edge = new Edge(f.border().width() * scale, f.border().color());
            var frame = new PictureFrame(f.ellipse(), f.rounding(), edge, f.paint(), f.centered(),
                    f.originalAxes(), f.clipAtLine());
            return new Picture(picture.media(), picture.width(), picture.height(), picture.alt(), picture.link(),
                    picture.effect(), picture.shadow(), picture.anchor(), picture.orientation(),
                    picture.fill(), picture.gradient(), frame, picture.appearance());
        }

        // 连续多个符号共用同一行的余宽。行窄时按相同比例缩放各个图标。
        public float pictureScale(float room) {
            return Math.min(1, Math.max(1, room) / (pictureWidth() * pictureCount()));
        }
        // Word 的 space 后缀使用同字号 Arial 的空格前进宽度，不跟随编号的字形字体。
        public float suffixSpace() {
            if (legacy != null) return legacy.space();
            if (!suffix.equals("space")) return 0;
            return Math.max(0, style.advance(569f / 2048) + (picture == null ? style.chars().extra() : 0));
        }
        public boolean symbolBullet() {
            return bullet && SYMBOL_KEYS.contains(fontKey(style.fonts().ascii()));
        }
        public TextStyle fallbackStyle() {
            // 普通字体的实心方块比 Wingdings 的同名符号大。
            return text.equals("■") && style.fonts().ascii().equalsIgnoreCase("Wingdings")
                    ? style.scaled(.75f) : style;
        }
    }

    public record Border(Edge edge, float space, boolean shadow) {
        public Border(Edge edge, float space) { this(edge, space, false); }
        public float shadowWidth() { return shadow ? edge.width() : 0; }
        public float paperInset() { return space + shadowWidth(); }
        public static final Border NONE = new Border(new Edge(0, "000000"), 0);
        public float extent() { return edge.width() + space; }
        public float paragraphHeight() { return extent() + shadowWidth(); }
    }

    public sealed interface Inline permits Text, EastAsianText, DrawingRun, Break, LineBreak, Field, Bookmark,
            NoteCall, NoteRule, HorizontalRule, CheckBox, FormControl, Equation, LayeredText {
        <E extends Exception> void accept(Visitor<E> visitor) throws E;

        /** 完整处理一段行内内容时逐项分派。局部查询仍由调用方按需筛选。 */
        interface Visitor<E extends Exception> {
            void visit(Text item) throws E;
            void visit(Bookmark item) throws E;
            void visit(Field item) throws E;
            void visit(Break item) throws E;
            void visit(LineBreak item) throws E;
            void visit(DrawingRun item) throws E;
            void visit(EastAsianText item) throws E;
            void visit(Overstrike item) throws E;
            void visit(Ruby item) throws E;
            void visit(DistributedLabel item) throws E;
            void visit(Equation item) throws E;
            void visit(CheckBox item) throws E;
            void visit(FormControl item) throws E;
            void visit(HorizontalRule item) throws E;
            void visit(NoteCall item) throws E;
            void visit(NoteRule item) throws E;
        }

        default TextStyle style() { return null; }
        default String link() { return ""; }
        default Border runBorder() {
            return this instanceof Text || this instanceof Field ? style().decoration().border() : Border.NONE;
        }
        default boolean webHidden() { return style() != null && style().webHidden(); }
        default Break advance() { return this instanceof Break b ? b : null; }
    }
    public sealed interface LayeredText extends Inline permits Overstrike, Ruby, DistributedLabel {
        List<List<Text>> layers();
        String align();
        @Override default TextStyle style() { return Lists.first(Lists.first(layers())).style(); }
        @Override default String link() { return Lists.first(Lists.first(layers())).link(); }
    }
    public record Overstrike(List<List<Text>> layers, String align) implements LayeredText {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }
    }

    // 含匹配缓存的分散对齐 EQ。空白只给出期望宽度，不是可复制的第二份文字。
    public record DistributedLabel(List<Text> content, List<Text> padding) implements LayeredText {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }

        @Override public List<List<Text>> layers() { return List.of(content, padding); }
        @Override public String align() { return "justify"; }
    }
    // 正文在前，注音使用独立的文字样式和基线。整个标注作为不可拆分的行内单元。
    public record Ruby(List<List<Text>> layers, String align, float raise) implements LayeredText {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }
    }
    public record NoteRule(boolean continued, TextStyle style) implements Inline {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }
    }
    // o:hrstd 按排版后的行宽占一行，VML 中的宽度可能只是旧的缓存值，甚至为零。
    public record HorizontalRule(float thickness, String color, boolean shaded, TextStyle style) implements Inline {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }

        public static final float RIM = .75f;
        public static final float INSET = 2.5f;
        // 标准立体线使用系统灰阶描边。实色线使用文档颜色。描边以线体边界为中心向两侧延伸。
        public static final Gradient BEVEL = new Gradient(90, null, List.of(new Stop(0, "A0A0A0", 1),
                new Stop(.25f, "BEBEBE", 1), new Stop(.5f, "D4D4D4", 1), new Stop(1, "E6E6E6", 1)));

        // Word 只在还能留下一缇线体时扣除八缇。更细的横线沿用声明的粗细。
        public float height() {
            float body = thickness > .4f ? Math.max(.05f, thickness - .4f) : thickness;
            return body + (shaded ? RIM : 0);
        }
        public float lift() { return style.position() + INSET + thickness - height() + (shaded ? RIM / 2 : 0); }
    }
    public record CheckBox(String name, boolean checked, TextStyle style) implements Inline {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }
    }
    public record NoteCall(Note note) implements Inline {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }
    }
    public record PositionTab(String align, boolean indent, String leader) {}
    public enum Hyphen { NO_BREAK, OPTIONAL }
    public record Text(String value, TextStyle style, String link, boolean halfSpaces, PositionTab position,
                       Hyphen hyphen, Origin origin) implements Inline {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }

        // 正文自动注号自带注区目标。注区内的同一编号仍可带用户指定的普通链接。
        public enum Origin { CONTENT, NOTE_CALL, NOTE_REFERENCE, FORM_TEXT }
        public boolean noteReference() { return origin == Origin.NOTE_CALL || origin == Origin.NOTE_REFERENCE; }
        public Text withLink(String target) {
            return target == null || target.equals(link) ? this
                    : new Text(value, style, target, halfSpaces, position, hyphen,
                            origin == Origin.NOTE_CALL ? Origin.NOTE_REFERENCE : origin);
        }
        public Text formText() {
            return new Text(value, style, link, halfSpaces, position, hyphen, Origin.FORM_TEXT);
        }
        public Text part(String value, boolean halfSpaces) {
            return new Text(value, style, link, halfSpaces, position, hyphen, origin);
        }

        public Text(Note note, TextStyle style) {
            this(note.mark(), style, "#" + note.key(), false, null, null, Origin.NOTE_CALL);
        }
        public Text(String value, TextStyle style, String link, boolean halfSpaces, PositionTab position) {
            this(value, style, link, halfSpaces, position, null, Origin.CONTENT);
        }
        public Text(Hyphen hyphen, TextStyle style, String link) {
            this(hyphen == Hyphen.OPTIONAL ? "\u00ad" : "\u2011", style, link, false, null, hyphen, Origin.CONTENT);
        }
        public Text(String value, TextStyle style, String link) { this(value, style, link, false); }
        public Text(String value, TextStyle style, String link, boolean halfSpaces) { this(value, style, link, halfSpaces, null); }

        public Tab tabStop(ParagraphStyle p, float cursor, float width) {
            if (position == null) return p.nextTab(cursor, false);
            // 绝对制表符忽略段落自定义站点。Word 的居中基准取栏宽，按缩进定位时左边界随之内移。
            float x = switch (position.align()) {
                case "right" -> width - p.right();
                case "center" -> (width + (position.indent() ? p.left() : 0)) / 2;
                default -> p.left();
            };
            return new Tab(x, position.align(), position.leader(), false);
        }
    }
    public record DrawingRun(Drawing drawing, TextStyle style, boolean overBlankLines) implements Inline {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }

        public DrawingRun(Drawing drawing, TextStyle style) { this(drawing, style, false); }
        public float position() { return drawing.anchor() == null ? style.position() : 0; }
    }
    public sealed interface Drawing permits Picture, Shape, Group, Chart, WordArt {
        <E extends Exception> void accept(Visitor<E> visitor) throws E;

        interface Visitor<E extends Exception> {
            void visit(Picture picture) throws E;
            void visit(Shape shape) throws E;
            void visit(Group group) throws E;
            void visit(Chart chart) throws E;
            void visit(WordArt art) throws E;
        }

        float width();
        float height();
        Anchor anchor();
        default String link() { return ""; }
        default Insets effect() { return Insets.ZERO; }

        // 形状绕中心转直角时，wp:extent 仍是未转动的外框，纵向外扩量与横向相反。
        // 图片已经按兼容模式在读入时换轴，组合内部的图形也不单独参与正文环绕。
        default float turnInset() {
            if (anchor() != null && anchor().wrap() != null && anchor().wrap().originalAxes()) return 0;
            return this instanceof Shape s && Math.abs(s.orientation().degrees()) % 180 == 90
                    ? (width() - height()) / 2 : 0;
        }

        default Insets wrapInsets() {
            float y = turnInset();
            var e = effect();
            if (y == 0) return e;
            // effectExtent 常已含转动后伸出的部分，内缩的一侧在转动后的边缘再留效果距离。
            return new Insets(rotatedEdge(e.top(), y), rotatedEdge(e.right(), -y),
                    rotatedEdge(e.bottom(), y), rotatedEdge(e.left(), -y));
        }

        private static float rotatedEdge(float edge, float delta) {
            return delta <= 0 ? edge + delta : Math.max(edge, delta);
        }

        // inside/outside 随纸面交替，分节重编号不翻转纸面。效果留白随最终方向选择。
        default Axis horizontalAxis(boolean oddPage) {
            var x = anchor().x();
            if (!x.facingPages()) return x;
            boolean right = x.align().equals("outside") == oddPage;
            return new Axis(x.relative(), right ? "right" : "left", 0).withInsets(effect().left(), effect().right(), false);
        }

        default boolean sideWrap() {
            return anchor() != null && anchor().wrap() != null && anchor().wrap().allowsBeside();
        }
    }

    public record Shadow(float dx, float dy, float blur, String color, float opacity,
                         float scaleX, float scaleY, Point origin) {
        public Shadow fromOpacity(float source) {
            return source == 1 ? this : new Shadow(dx, dy, blur, color, opacity * source, scaleX, scaleY, origin);
        }

        // 缩放围绕 algn 锚点进行。负值表示镜像，返回变换后包围盒的左、上边。
        public float left(float width) {
            return dx + width * ((1 - scaleX) * origin.x() + Math.min(0, scaleX));
        }

        public float top(float height) {
            return dy + height * ((1 - scaleY) * origin.y() + Math.min(0, scaleY));
        }
    }
    public record Orientation(float degrees, boolean flipH, boolean flipV) {
        public boolean swapped() { return ((int) ((degrees + 45) / 90) & 1) != 0; }
        public boolean changed() { return degrees != 0 || flipH || flipV; }

        // R(组) F(组) R(子) F(子)，单轴反射时子形状的旋转方向反转。
        public Orientation child(Orientation local) {
            if (!changed()) return local;
            float angle = degrees + (flipH != flipV ? -local.degrees : local.degrees);
            return new Orientation((angle + 360) % 360, flipH != local.flipH, flipV != local.flipV);
        }
    }
    public record Picture(Media media, float width, float height, String alt, String link, Insets effect,
                          Shadow shadow, Anchor anchor, Orientation orientation, String fill, Gradient gradient,
                          PictureFrame frame, Appearance appearance) implements Drawing {
        // 装饰层只替换输出外观，排版始终使用文档中的图片、锚点和效果边距。
        @FunctionalInterface public interface Appearance {
            Drawing render(Picture pixels, Consumer<String> warnings);
            default boolean extendsFrame() { return true; }
        }

        @Override public <E extends Exception> void accept(Drawing.Visitor<E> visitor) throws E { visitor.visit(this); }

        public Picture(Media media, float width, float height, String alt, String link, Insets effect,
                       Shadow shadow, Anchor anchor, Orientation orientation, String fill, Gradient gradient,
                       PictureFrame frame) {
            this(media, width, height, alt, link, effect, shadow, anchor, orientation, fill, gradient, frame, null);
        }

        public Picture source(Media pixels, Appearance effects) {
            return new Picture(pixels, width, height, alt, link, effect, shadow, anchor, orientation, fill, gradient, frame, effects);
        }
    }
    public record Point(float x, float y) {}

    // VML 普通艺术字按墨迹边界填满文字区。内边距只影响字面，不改变外框和旋转中心。
    public record WordArt(float width, float height, Anchor anchor, String value, TextStyle style,
                          Edge stroke, float opacity, float rotation, boolean arch, String link, Insets padding) implements Drawing {
        @Override public <E extends Exception> void accept(Drawing.Visitor<E> visitor) throws E { visitor.visit(this); }

        public WordArt(float width, float height, Anchor anchor, String value, TextStyle style,
                       Edge stroke, float opacity, float rotation, boolean arch, String link) {
            this(width, height, anchor, value, style, stroke, opacity, rotation, arch, link, Insets.ZERO);
        }

        public float archSize() { return Math.min(width(), style.size() * .6f); }
        public float archBaseline() { return archSize() * (.2f + height() / width() * .7f); }

        public record Tangent(double x, double y, double dx, double dy, double scale) {}

        // 左下角为原点，按字簇中心取半椭圆切线。字框和可见文字使用相同的弧长与缩放。
        public Tangent archAt(float center, float advance) {
            double rx = width / 2, ry = height / 2;
            double scale = Math.min(archSize() / style.size(), Math.PI * rx / advance);
            double angle = (center - advance / 2) * scale / rx;
            double sin = Math.sin(angle), cos = Math.cos(angle);
            return new Tangent(rx + rx * sin, ry + ry * cos - archBaseline(), rx * cos, -ry * sin, scale);
        }
    }

    public record Shape(String geometry, float width, float height, String fill, Edge border, TextBox text, Anchor anchor,
                        Gradient gradient, Shadow shadow, ShapePath path, Orientation orientation, Insets effect,
                        TextEffects.Glow glow, String alt, String link) implements Drawing {
        @Override public <E extends Exception> void accept(Drawing.Visitor<E> visitor) throws E { visitor.visit(this); }

        public Shape(String geometry, float width, float height, String fill, Edge border, TextBox text, Anchor anchor,
                     Gradient gradient, Shadow shadow, ShapePath path, Orientation orientation, Insets effect) {
            this(geometry, width, height, fill, border, text, anchor, gradient, shadow, path, orientation, effect, null, "", "");
        }

        public Shape(String geometry, float width, float height, String fill, Edge border, TextBox text, Anchor anchor) {
            this(geometry, width, height, fill, border, text, anchor, null, null, null, new Orientation(0, false, false), Insets.ZERO);
        }

        public boolean strokeOutline() { return border.width() > 0; }

        public Shape withText(TextBox content) {
            return new Shape(geometry, width, height, fill, border, content, anchor, gradient, shadow, path, orientation,
                    effect, glow, alt, link);
        }

        public Shape target(String description, String href) {
            return new Shape(geometry, width, height, fill, border, text, anchor, gradient, shadow, path, orientation,
                    effect, glow, description, href);
        }

        public enum Label { NONE, COLUMN, PAGE }

        public boolean horizontalLabel() {
            return text != null && geometry.equals("rect") && !text.vertical();
        }

        // bodyPr 的 wrap 控制框内文字，wp:wrap* 控制框外正文。横排文字矩形按所在栏限宽，
        // 即使正文需绕开它也必须先求宽。独立浮动页码到落页才知道显示值。
        public Label labelSizing() {
            if (text == null || !text.noWrap() || text.positioned() || text.warp() != null
                    || text.degrees() != 0 || orientation.degrees() != 0 || text.columns().count() != 1)
                return Label.NONE;
            boolean free = anchor != null && anchor.wrap() == null;
            boolean page = !horizontalLabel();
            boolean content = false;
            for (var block : text.blocks()) {
                if (!(block instanceof Paragraph p)) return Label.NONE;
                for (var item : p.inlines()) {
                    if (item instanceof Bookmark) continue;
                    if (item instanceof Field field) {
                        // 自由标签在落页后求宽。环绕框先用数字域的预留宽度，与外部文字一起参与回排。
                        if (free) page = true;
                        else if (anchor == null || field.kind() == FieldKind.STYLEREF) return Label.NONE;
                    } else if (item instanceof DrawingRun r && r.drawing() instanceof Picture pic && pic.anchor() == null) {
                        if (!free) return Label.NONE;
                        page = true;
                    } else if (!(item instanceof Text) && item.advance() != Break.LINE) return Label.NONE;
                    content = true;
                }
            }
            if (!content || page && !free) return Label.NONE;
            return page ? Label.PAGE : Label.COLUMN;
        }

        public boolean manualLine() {
            return text.blocks().stream().anyMatch(b -> b instanceof Paragraph p
                    && p.inlines().stream().anyMatch(i -> i.advance() == Break.LINE));
        }

        // 固定这次排版使用的宽度。原始形状不变，换栏可从原件重新测量。
        public Shape label(float width) {
            var label = new TextBox(text.blocks(), text.padding(), text.align(), text.autoFit(),
                    false, text.contourHeight(), text.positioned(), text.upright(),
                    text.rotation(), text.writing(), text.warp(), text.columns(), text.measureOnly(), text.verticalOverflow());
            return new Shape(geometry, width, height, fill, border, label, anchor, gradient, shadow, path, orientation, effect,
                    glow, alt, link);
        }

        public Shape fitted(float innerWidth, float innerHeight) {
            var pad = innerPadding();
            float w = text.autoFit() && !text.measureOnly() ? (swapTextAxes() ? innerHeight : innerWidth) + pad.left() + pad.right() : width;
            float h = text.autoFit() ? (swapTextAxes() ? innerWidth : innerHeight) + pad.top() + pad.bottom() : height;
            var fitted = text.contourHeight() < 0 ? text : new TextBox(text.blocks(), text.padding(), text.align(),
                    text.autoFit(), text.noWrap(), Math.min(text.contourHeight(), innerHeight), text.positioned(),
                    text.upright(), text.rotation(), text.writing(), text.warp(), text.columns(), text.measureOnly(),
                    text.verticalOverflow());
            return new Shape(geometry, w, h, fill, border, fitted, anchor, gradient, shadow, path, orientation, effect,
                    glow, alt, link);
        }

        // 水平翻转改变几何文字区，不镜像字形。垂直翻转同时让文字绕图形中心转半圈。
        public float textRotation() {
            return text.upright() || text.positioned() ? 0
                    : (orientation.degrees() + (orientation.flipV() ? 180 : 0)) % 360;
        }

        public boolean swapTextAxes() {
            return text.vertical() != (text.upright() && orientation.swapped());
        }

        private Insets innerPadding() {
            var p = text.padding();
            // txXfrm 给出了独立文字矩形，图形描边不会再次缩小它。
            if (text.positioned()) return p;
            // 描边以框线为中心，文字从描边内侧起算。
            float extra = (float) Math.floor(border.width() * 10) / 20;
            if (extra == 0) return p;
            return new Insets(p.top() + extra, p.right() + extra, p.bottom() + extra, p.left() + extra);
        }

        public Insets textInsets() {
            var p = innerPadding();
            if (!swapTextAxes()) return p;
            // 先绕物理内框中心交换排版宽高，再旋转文字。单独设置的文字旋转角不改变行宽。
            float delta = ((width - p.left() - p.right()) - (height - p.top() - p.bottom())) / 2;
            return new Insets(p.top() - delta, p.right() + delta, p.bottom() - delta, p.left() + delta);
        }
    }
    public record Component(float x, float y, Drawing drawing) {}
    public record Group(float width, float height, List<Component> children, Anchor anchor, Insets effect,
                        float scaleX, float scaleY) implements Drawing {
        @Override public <E extends Exception> void accept(Drawing.Visitor<E> visitor) throws E { visitor.visit(this); }

        public Group withChildren(List<Component> replacement) {
            return new Group(width, height, replacement, anchor, effect, scaleX, scaleY);
        }

        public Group(float width, float height, List<Component> children, Anchor anchor, Insets effect) {
            this(width, height, children, anchor, effect, 1, 1);
        }

        public boolean scaled() { return scaleX != 1 || scaleY != 1; }
    }
    // 图表标记与图元文件图层只有路径和图案两种交集。各自的处理者只需覆盖本族。
    public sealed interface VectorMark permits Figure, PatternLayer, Chart.Label, Chart.Panel, Chart.Clipped {
        <E extends Exception> void accept(Visitor<E> visitor) throws E;

        interface Visitor<E extends Exception> {
            void visit(Figure figure) throws E;
            void visit(PatternLayer pattern) throws E;
            void visit(Chart.Label label) throws E;
            void visit(Chart.Panel panel) throws E;
            void visit(Chart.PictureFill picture) throws E;
            void visit(Chart.ClippedFigure figure) throws E;
        }
    }

    public sealed interface PictureLayer permits Figure, BitmapLayer, EmfText, PatternLayer {
        <C, E extends Exception> void accept(Visitor<C, E> visitor, C context) throws E;

        interface Visitor<C, E extends Exception> {
            void visit(Figure figure, C context) throws E;
            void visit(PatternLayer pattern, C context) throws E;
            void visit(BitmapLayer bitmap, C context) throws E;
            void visit(EmfText text, C context) throws E;
        }
    }

    public record PatternLayer(java.awt.Shape path, CellFill tile, java.awt.geom.AffineTransform grid)
            implements VectorMark, PictureLayer {
        @Override public <C, E extends Exception> void accept(PictureLayer.Visitor<C, E> visitor, C context) throws E {
            visitor.visit(this, context);
        }

        @Override public <E extends Exception> void accept(VectorMark.Visitor<E> visitor) throws E { visitor.visit(this); }
    }
    public record BitmapLayer(Media image, java.awt.geom.Rectangle2D bounds) implements PictureLayer {
        @Override public <C, E extends Exception> void accept(PictureLayer.Visitor<C, E> visitor, C context) throws E {
            visitor.visit(this, context);
        }
    }
    public record Figure(java.awt.Shape path, String fill, String stroke, float weight, float opacity)
            implements VectorMark, PictureLayer {
        @Override public <C, E extends Exception> void accept(PictureLayer.Visitor<C, E> visitor, C context) throws E {
            visitor.visit(this, context);
        }

        @Override public <E extends Exception> void accept(VectorMark.Visitor<E> visitor) throws E { visitor.visit(this); }

        public Figure(java.awt.Shape path, String fill, String stroke, float weight) {
            this(path, fill, stroke, weight, 1);
        }

        public java.awt.geom.PathIterator segments() { return path.getPathIterator(null); }
        public boolean evenOdd() { return segments().getWindingRule() == java.awt.geom.PathIterator.WIND_EVEN_ODD; }
    }

    public record Media(byte[] bytes, String format, int width, int height, List<PictureLayer> layers, SvgPicture svg) {
        public Media(byte[] bytes, String format, int width, int height) {
            this(bytes, format, width, height, null, null);
        }

        public static Media vector(int width, int height, List<PictureLayer> layers) {
            return new Media(new byte[0], "svg", width, height, List.copyOf(layers), null);
        }
    }
    public enum Break implements Inline {
        LINE, PAGE, COLUMN;

        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }
    }
    public record LineBreak(TextStyle style, Break advance, boolean clearAll, boolean justify,
                            boolean endsParagraph, Origin origin) implements Inline {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }

        public enum Origin { BR, CR, GENERATED }

        public LineBreak(TextStyle style, Break advance, boolean clearAll, boolean justify, boolean endsParagraph) {
            this(style, advance, clearAll, justify, endsParagraph, Origin.GENERATED);
        }

        public LineBreak(TextStyle style, Break advance, boolean clearAll, boolean justify) {
            this(style, advance, clearAll, justify, false);
        }
        // 段内表格在解析时产生的分隔符不属于用户输入的手动换行。
        public LineBreak(TextStyle style) { this(style, Break.LINE, false, false); }
    }
    public enum FieldKind { PAGE, NUMPAGES, PAGEREF, STYLEREF }
    public record Field(FieldKind kind, String bookmark, String format, TextStyle style, String cached, String link,
                        HeadingReference heading) implements Inline {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }

        public String pageValue(int page, String pageFormat, int total, String prefix) {
            boolean count = kind == FieldKind.NUMPAGES;
            String fmt = format.isEmpty() && !count ? pageFormat : format;
            return style.applyCaps(count ? NumberText.format(total, fmt) : prefix + NumberText.format(page, fmt));
        }
    }
    public record Bookmark(String name, String pageFormat) implements Inline {
        @Override public <E extends Exception> void accept(Inline.Visitor<E> visitor) throws E { visitor.visit(this); }
    }

    public record Edge(float width, String color, boolean defined, String kind, float pen, int space) {
        public Edge(float width, String color, boolean defined, String kind, float pen) {
            this(width, color, defined, kind, pen, 0);
        }
        public Edge ink() { return space == 0 ? this : new Edge(width - space, color, defined, kind, pen); }
        public Edge(float width, String color, boolean defined) { this(width, color, defined, "single", width); }
        public Edge(float width, String color) { this(width, color, true); }
    }
    public record Edges(Edge top, Edge right, Edge bottom, Edge left, Edge down, Edge up, Edge pageTop, Edge pageBottom) {
        // bidiVisual 镜像逻辑左右边线。单元格斜线仍连接原来的两个物理角。
        public Edges visual(boolean rtl) {
            return rtl ? new Edges(top, left, bottom, right, down, up, pageTop, pageBottom) : this;
        }

        public Edges continued(Edges last) {
            return new Edges(top, right, last.bottom, left, down, up, pageTop, last.pageBottom);
        }
    }
    public record Insets(float top, float right, float bottom, float left) {
        public static final Insets ZERO = new Insets(0, 0, 0, 0);
        public Insets plus(Insets other) {
            return new Insets(top + other.top, right + other.right, bottom + other.bottom, left + other.left);
        }
    }
    // 表格的文字方向与行内的双向书写相互独立。正转为从上往下，反转为从下往上。
    public record Writing(int degrees, boolean turnEastAsian, boolean reverseColumns) {
        public static final Writing NORMAL = new Writing(0, false, false);
        public static Writing of(String value) {
            return switch (value) {
                case "tbRl", "rl" -> new Writing(90, false, false);
                case "btLr", "lr" -> new Writing(-90, false, false);
                case "tbRlV", "rlV" -> new Writing(90, true, false);
                case "tbLrV", "lrV" -> new Writing(90, true, true);
                case "lrTbV", "tbV" -> new Writing(0, true, false);
                default -> NORMAL;
            };
        }
        public boolean vertical() { return degrees != 0; }
    }
}

package org.docplum.docx.internal.model.text;

import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.model.Model.Border;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.text.ParagraphStyle.CharGrid;
import org.docplum.docx.internal.typography.eastasia.PunctuationPairs;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.docplum.docx.internal.typography.font.FontNames.fontKey;

/** 一次继承解析后的文字格式，保留上下标和字体选槽所需的原始信息。 */
public record TextStyle(RunFonts fonts, float size, String color, CellFill shading,
                        boolean bold, boolean italic, Decoration decoration,
                        String vertical, float position, Spacing spacing, float kernFrom, CharGrid chars,
                        boolean hidden, boolean webHidden, Capitals caps, float scaleX) {
    // 原始字距已经按样式继承和语言规则取整。全角分类和已分配的网格份额各自保留，
    // 避免在选面前把两者合成一个无法区分来源的数。
    public record Spacing(float raw, boolean wide, float fixedGrid) {
        private static final Spacing NONE = new Spacing(0, false, 0);

        private static Spacing plain(float value) {
            return value == 0 ? NONE : new Spacing(value, false, 0);
        }
    }

    public TextStyle(RunFonts fonts, float size, String color, CellFill shading,
                     boolean bold, boolean italic, Decoration decoration,
                     String vertical, float position, float tracking, float kernFrom, CharGrid chars,
                     boolean hidden, boolean webHidden, Capitals caps, float scaleX) {
        this(fonts, size, color, shading, bold, italic, decoration, vertical, position, Spacing.plain(tracking),
                kernFrom, chars, hidden, webHidden, caps, scaleX);
    }

    // 未指定字面的度量按字符类别取份额。PDF 正文由排版字面决定最终份额。
    public float tracking() {
        return (spacing.wide() ? 2 * spacing.raw() : spacing.raw()) + spacing.fixedGrid();
    }

    // 不同原值和网格份额可以给出相同的字距。只在比较有效格式时消去来源。
    public TextStyle nominalStyle() {
        return spacing.wide() || spacing.fixedGrid() != 0 ? withTracking(tracking()) : this;
    }

    public boolean sameFormat(TextStyle other) {
        if (other == this) return true;
        if (other == null || tracking() != other.tracking()) return false;
        return spacing.equals(other.spacing) ? equals(other) : nominalStyle().equals(other.nominalStyle());
    }

    // w:w 只改变字面及其进宽。w:spacing 是以磅计算的额外字距，不跟随水平缩放。
    public float advance(float em) { return em * fontSize() * scaleX; }
    public String applyCaps(String text) { return caps.apply(text); }
    public boolean kern() { return kernFrom == 0 ? fonts.implicitKerning() : kernFrom > 0 && fontSize() >= kernFrom; }
    public boolean kernArt() { return kernFrom == 0 || kern(); }
    public boolean kernPunctuation() {
        return fonts.punctuationKerning() && kern() && (kernFrom > 0
                || fonts.pairs() != PunctuationPairs.OTHER && fonts.pairs() != PunctuationPairs.KOREAN);
    }
    public boolean underline() { return !decoration.underline().isEmpty(); }
    public boolean strike() { return decoration.strikes() > 0; }
    public boolean paintsSpaces() {
        return underline() && !decoration.wordsOnly() || strike() || !shading.isEmpty()
                || decoration.border().edge().width() > 0;
    }

    public TextStyle forSpace() { return forSpace(true); }

    public TextStyle forSpace(boolean decorated) {
        if (!decoration.wordsOnly() && (decorated || !underline() && !strike())) return this;
        return new TextStyle(fonts, size, color, shading, bold, italic,
                new Decoration("", "", decorated ? decoration.strikes() : 0, decoration.effects(), decoration.border(),
                        decoration.emphasis()),
                vertical, position, spacing, kernFrom, chars, hidden, webHidden, caps, scaleX);
    }

    public TextStyle withFont(String family) {
        return withFont(family, bold, italic);
    }

    public TextStyle withCaps(Capitals value) {
        return caps == value ? this : new TextStyle(fonts, size, color, shading, bold, italic, decoration,
                vertical, position, spacing, kernFrom, chars, hidden, webHidden, value, scaleX);
    }

    public TextStyle withColor(String value) {
        return value.equals(color) ? this : new TextStyle(fonts, size, value, shading, bold, italic, decoration,
                vertical, position, spacing, kernFrom, chars, hidden, webHidden, caps, scaleX);
    }

    public TextStyle withFont(String family, boolean bold, boolean italic) {
        var chosen = family.isEmpty() ? fonts
                : new RunFonts(family, family, fonts.languages(), fonts.eastSpacing()).withEmbedding(fonts.embedding());
        return new TextStyle(chosen, size, color, shading,
                bold, italic, decoration, vertical, position, spacing, kernFrom, chars, hidden, webHidden, caps, scaleX);
    }

    public TextStyle withEmbedding(int level) {
        if (fonts.embedding() == level) return this;
        return withFonts(fonts.withEmbedding(level));
    }

    // DrawingML 的 a:cs 是候选字面，不能像正文 w:cs 那样强制整个标签使用复杂文字字体。
    // 以字素为单位选槽，避免拆开附标、连接符或代理对。图表实测宽和最终绘制均经过这里。
    public List<Text> drawingRuns(UnicodeLayout unicode, String value, String complex) {
        if (complex.isEmpty() || value.isEmpty()) return List.of(new Text(value, this, ""));
        var normal = fonts.complex().isEmpty() ? this : withFonts(RunFonts.drawing(
                fonts.ascii(), fonts.eastAsia(), "", fonts.rtl(), fonts.languages()));
        var script = fonts.complex().equals(complex) ? this : withFonts(RunFonts.drawing(
                fonts.ascii(), fonts.eastAsia(), complex, fonts.rtl(), fonts.languages()));
        var runs = new ArrayList<Text>();
        int start = 0;
        TextStyle current = normal;
        for (int pos : unicode.characters(value)) {
            if (pos == value.length()) break;
            int cp = value.codePointAt(pos);
            var selected = fonts.rtl() || unicode.letter(cp) || unicode.script(cp, fonts).rtl() ? script : normal;
            if (pos > 0 && selected != current) {
                runs.add(new Text(value.substring(start, pos), current, ""));
                start = pos;
            }
            current = selected;
        }
        runs.add(new Text(value.substring(start), current, ""));
        return runs;
    }

    public TextStyle withFonts(RunFonts selected) {
        return new TextStyle(selected, size, color, shading, bold, italic, decoration,
                vertical, position, spacing, kernFrom, chars, hidden, webHidden, caps, scaleX);
    }

    public TextStyle indexFont(String family) {
        if (family.equals(fonts.ascii())) return this;
        var selected = new RunFonts(family, family, family, fonts.eastHint(), fonts.chinese(), fonts.pairs(),
                fonts.implicitKerning(), fonts.punctuationKerning(), fonts.complex(), fonts.rtl(),
                fonts.ligatures(), fonts.openType(), fonts.numForm(), fonts.numSpacing(), fonts.hyphenator(),
                fonts.embedding(), fonts.languages(), fonts.eastSpacing());
        return new TextStyle(selected, size, color, shading, bold, italic, decoration, vertical, position,
                spacing, kernFrom, chars, hidden, webHidden, caps, scaleX);
    }

    public TextStyle withEastHint() {
        if (fonts.eastHint()) return this;
        var hint = new RunFonts(fonts.ascii(), fonts.highAnsi(), fonts.eastAsia(), true, fonts.chinese(),
                fonts.pairs(), fonts.implicitKerning(), fonts.punctuationKerning(), fonts.complex(), fonts.rtl(),
                fonts.ligatures(), fonts.openType(), fonts.numForm(), fonts.numSpacing(), fonts.hyphenator(),
                fonts.embedding(), fonts.languages(), fonts.eastSpacing());
        return new TextStyle(hint, size, color, shading, bold, italic, decoration, vertical, position,
                spacing, kernFrom, chars, hidden, webHidden, caps, scaleX);
    }

    public TextStyle withoutShading() {
        return new TextStyle(fonts, size, color, CellFill.NONE, bold, italic, decoration, vertical, position,
                spacing, kernFrom, chars, hidden, webHidden, caps, scaleX);
    }

    public TextStyle shifted(float offset) {
        return new TextStyle(fonts, size, color, shading, bold, italic, decoration, vertical, position + offset,
                spacing, kernFrom, chars, hidden, webHidden, caps, scaleX);
    }

    public TextStyle withTracking(float value) {
        return new TextStyle(fonts, size, color, shading, bold, italic, decoration, vertical, position, value, kernFrom, chars, hidden, webHidden, caps, scaleX);
    }

    // 无字符网格时也保留平衡标记。全角串在确定字面前只记录分类。
    public TextStyle trackingSlot(boolean wide) {
        if (spacing.raw() == 0 || !wide && (!fonts.eastHint() || chars.balanceSpaces())) return this;
        var balanced = new CharGrid(chars.extra(), chars.pitch(), true, chars.fixedHangul());
        return new TextStyle(fonts, size, color, shading, bold, italic, decoration, vertical, position,
                wide ? new Spacing(spacing.raw(), true, 0) : spacing, kernFrom, balanced, hidden, webHidden, caps, scaleX);
    }

    // 已知半角串及编号数字固定分配一次网格份额，不再按后备字形宽度折半。
    public TextStyle gridTracking(float share) {
        if (chars.extra() == 0) return this;
        return new TextStyle(fonts, size, color, shading, bold, italic, decoration, vertical, position,
                new Spacing(spacing.raw(), spacing.wide(), chars.extra() * share), kernFrom,
                CharGrid.NONE, hidden, webHidden, caps, scaleX);
    }

    public float halfCell() { return Math.max(0, advance(.5f) + chars.extra() / 2); }

    public TextStyle fitted(float scale) {
        return new TextStyle(fonts, size, color, shading, bold, italic, decoration, vertical, position,
                0, 0, CharGrid.NONE, hidden, webHidden, caps, scaleX * scale);
    }

    public TextStyle scaled(float ratio) {
        return new TextStyle(fonts, size * ratio, color, shading, bold, italic, decoration, vertical, position * ratio, tracking() * ratio, kernFrom, chars, hidden, webHidden, caps, scaleX);
    }
    // 小型大写仍按原字号计算行高和字符间距。
    public TextStyle reducedCapital() {
        return new TextStyle(fonts, size, color, shading, bold, italic, decoration, vertical, position,
                spacing, kernFrom, chars, hidden, webHidden, Capitals.REDUCED, scaleX);
    }

    // Word 按字族缩放上下标，再舍入到半磅。MS 明朝的三位脚注在 10.5 磅正文中为 6.5 磅。
    private enum IndexMetrics {
        WESTERN(.65f, .375f, .085f), CALIBRI(.341f, .085f), CAMBRIA(.245f, .075f),
        ARIAL_TIMES(.35f, .07f), COURIER(.30f, .10f), CONSOLAS(.43f, .085f),
        JAPANESE(.6f, .4f, .11f), APTOS_YU_MINCHO(.6f, .35f, .075f),
        SONG(.5f, .5f, .0625f), MING(.5f, .5f, 0);

        final float scale, up, down;

        // 这些字族的 OS/2 上下标高度为 1331/2048，近似为 .65 会把 15 磅的上标从 9.5 磅进到 10 磅。
        // 升降量按 Word 导出的基线差近似，不直接使用 OS/2 位移。
        IndexMetrics(float up, float down) {
            this(1331f / 2048, up, down);
        }

        IndexMetrics(float scale, float up, float down) {
            this.scale = scale;
            this.up = up;
            this.down = down;
        }
    }

    private IndexMetrics indexMetrics() {
        return switch (fontKey(fonts.ascii())) {
            case "calibri", "calibrilight" -> IndexMetrics.CALIBRI;
            case "cambria" -> IndexMetrics.CAMBRIA;
            case "arial", "timesnewroman" -> IndexMetrics.ARIAL_TIMES;
            case "couriernew" -> IndexMetrics.COURIER;
            case "consolas" -> IndexMetrics.CONSOLAS;
            case "msmincho", "mspmincho", "msgothic", "mspgothic", "ｍｓ明朝", "ｍｓｐ明朝",
                    "ｍｓゴシック", "ｍｓｐゴシック", "yugothic", "游ゴシック", "stsong", "华文宋体",
                    "bizud明朝medium", "bizudminchomedium" -> IndexMetrics.JAPANESE;
            case "yumincho", "游明朝", "aptos", "aptosdisplay", "aptosnarrow" -> IndexMetrics.APTOS_YU_MINCHO;
            case "mingliu", "細明體", "pmingliu", "新細明體" -> IndexMetrics.MING;
            case "simsun", "宋体", "simhei", "黑体",
                    "dengxian", "等线", "kaiti", "楷体", "fangsong", "仿宋", "fangsong_gb2312", "仿宋_gb2312" -> IndexMetrics.SONG;
            default -> IndexMetrics.WESTERN;
        };
    }

    private float halfPoint(float fraction) { return Math.round(size * fraction * 2) / 2f; }

    public float fontSize() {
        float points = vertical.equals("baseline") ? size : Math.max(.5f, halfPoint(indexMetrics().scale));
        // MS-OE376 §2.1.96 指出 Word 不固定减两磅。实测按原字号的 80% 舍入到半磅。
        return caps == Capitals.REDUCED ? Math.max(.5f, Math.round(points * .8f * 2) / 2f) : points;
    }
    public float rise() {
        return position + switch (vertical) {
            case "superscript" -> halfPoint(indexMetrics().up);
            case "subscript" -> -halfPoint(indexMetrics().down);
            default -> 0;
        };
    }

    public enum Emphasis { NONE, DOT, COMMA, CIRCLE, UNDER_DOT }

    public record Decoration(String underline, String color, int strikes, TextEffects effects, Border border, Emphasis emphasis) {
        public Decoration(String underline, String color, int strikes) {
            this(underline, color, strikes, null, Border.NONE, Emphasis.NONE);
        }
        public static final Decoration NONE = new Decoration("", "", 0);
        public boolean wordsOnly() { return underline.equals("words"); }
        public boolean heavy() { return underline.equals("thick") || underline.endsWith("Heavy"); }
        public boolean wavy() { return underline.equals("wave") || underline.startsWith("wavy"); }
    }

    public enum Capitals {
        NORMAL, ALL, SMALL, REDUCED;

        public String apply(String text) { return this == ALL ? text.toUpperCase(Locale.ROOT) : text; }
    }
}

package org.docplum.docx.internal.typography.shaping;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.text.RunFonts;
import org.docplum.docx.internal.typography.font.FontIndex;
import org.docplum.docx.internal.typography.font.OpenTypeLayout;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout.Script;

import org.apache.fontbox.ttf.NameRecord;
import org.apache.fontbox.ttf.TrueTypeFont;

import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.font.FontRenderContext;
import java.awt.font.TextAttribute;
import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 从已选字体取得字形与附标偏移。字形位置使用千分之一 em，交给断行器的进宽使用 em。 */
public final class GlyphShaper implements Closeable {
    private static final FontRenderContext CONTEXT = new FontRenderContext(null, true, true);
    private static final float EM = 1000;
    private final FontIndex index;
    private final UnicodeLayout unicode;
    private final HarfBuzz nativeFont;
    private Font fallback;
    private Boolean latinOnlyLayout;
    private boolean usedFallback;
    private final Map<Script, Map<Integer, Integer>> localized = new HashMap<>();
    private final TrueTypeFont source;

    public GlyphShaper(FontIndex index, TrueTypeFont source, UnicodeLayout unicode) throws IOException {
        this.unicode = unicode;
        this.index = index;
        this.source = source;
        nativeFont = HarfBuzz.open(index, source);
    }

    @Override public void close() {
        if (nativeFont != null) nativeFont.close();
    }

    public boolean usedFallback() { return usedFallback; }

    private Font fallback() throws IOException {
        if (fallback != null) return fallback;
        try {
            Font match = matchFace(Font.createFonts(index.path().toFile()), source);
            if (match == null) throw new IOException("未找到连写所需的字体 " + source.getName());
            fallback = match.deriveFont(EM);
            return fallback;
        } catch (FontFormatException e) {
            throw new IOException("无法读取连写所需的字体 " + source.getName(), e);
        }
    }

    private static Font matchFace(Font[] faces, TrueTypeFont source) throws IOException {
        String postScript = source.getName();
        for (var face : faces) if (face.getPSName().equals(postScript)) return face;
        // 部分 TTC 在 AWT 中以全名代替 PostScript 名。只接受同文件中全名和字形数唯一匹配的成员。
        var names = source.getNaming();
        if (names == null) return null;
        Font match = null;
        for (var face : faces) {
            if (face.getNumGlyphs() != source.getNumberOfGlyphs()) continue;
            String full = face.getFontName(Locale.ROOT);
            if (names.getNameRecords().stream().noneMatch(record ->
                    record.getNameId() == NameRecord.NAME_FULL_FONT_NAME && full.equals(record.getString()))) continue;
            if (match != null) return null;
            match = face;
        }
        return match;
    }

    // 例如乌尔都语数字虽然从左向右排，仍使用阿拉伯文字系统和 bidi 语言。
    public int localGlyph(int cp, int id, Script script) {
        if (nativeFont == null) {
            usedFallback = true;
            return id;
        }
        if (!nativeFont.localized(script)) return id;
        var variants = localized.computeIfAbsent(script, s -> new HashMap<>());
        return variants.computeIfAbsent(cp, c -> {
            var output = nativeFont.shape(Character.toString(c), script, false, "", false, false);
            return output != null && output.length == 1 && output[0].x() == 0 && output[0].y() == 0
                    ? output[0].gid() : id;
        });
    }

    // 由实际字体面解析基本字符和选择符。未映射的选择符在 HarfBuzz 中可能产生额外的零宽空格，
    // JDK 则可能只给出基本字形。两者都应保留已选的数字、地区或竖排变体及其原进宽。
    public int variationGlyph(String text, int base, RunFonts run) throws IOException {
        int cp = text.codePointAt(0);
        var script = unicode.shapingScript(text, run);
        var glyphs = positions(text, run, script, script.rtl(), false, Use.LAYOUT);
        if (glyphs.length != 1) return base;
        int id = glyphs[0].gid();
        if (id == base || id <= 0 || id >= source.getNumberOfGlyphs()) return base;
        return source.getUnicodeCmapLookup().getGlyphId(cp) == id ? base : id;
    }

    // 仅在旧式字体把全部替换和定位规则放在 latn 下时，避免把拉丁连字规则用于泰文声调。
    // 具有 thai、DFLT 或其他文字系统的字体按各自的塑形规则处理。
    private boolean latinOnlyLayout() throws IOException {
        if (latinOnlyLayout == null) {
            var tables = source.getTableMap();
            var sub = tables.get("GSUB");
            var pos = tables.get("GPOS");
            int latin = 0x6c61746e; // latn
            latinOnlyLayout = sub != null
                    && new OpenTypeLayout(ByteBuffer.wrap(source.getTableBytes(sub))).onlyScript(latin)
                    && (pos == null || new OpenTypeLayout(ByteBuffer.wrap(source.getTableBytes(pos))).onlyScript(latin));
        }
        return latinOnlyLayout;
    }

    private enum Use { COVERAGE, LAYOUT }

    private Position[] positions(String text, RunFonts run, Script script, boolean rtl, boolean kern, Use use)
            throws IOException {
        boolean legacyThai = script.code().equals("Thai") && latinOnlyLayout();
        // 部分阿拉伯字体把 ل + م 等常用连写放在 liga。只在未指定连字时采用标准连字。
        boolean arabicDefault = script.code().equals("Arab") && run.ligatures().isEmpty();
        if (nativeFont != null) {
            var result = nativeFont.shape(text, script, rtl, arabicDefault ? "standard" : run.ligatures(), legacyThai, kern);
            if (result != null) return result;
        }
        var chars = text.toCharArray();
        var font = fallback();
        // 同一字体面可先试选、后排字。只在排字时登记降级，候选探测不得改变文档诊断。
        if (use == Use.LAYOUT) usedFallback = true;
        boolean standard = arabicDefault || run.standardLigatures();
        if (kern || standard) font = font.deriveFont(Map.of(TextAttribute.LIGATURES, standard ? TextAttribute.LIGATURES_ON : 0,
                TextAttribute.KERNING, kern ? TextAttribute.KERNING_ON : 0));
        var vector = legacyThai ? font.createGlyphVector(CONTEXT, chars)
                : font.layoutGlyphVector(CONTEXT, chars, 0, chars.length, rtl ? Font.LAYOUT_RIGHT_TO_LEFT : Font.LAYOUT_LEFT_TO_RIGHT);
        var result = new Position[vector.getNumGlyphs()];
        float pen = 0;
        for (int i = 0; i < result.length; i++) {
            var p = vector.getGlyphPosition(i);
            // AWT 的字形度量不含 kern。启用时从定位后的笔尖取进宽，末字取整词的终点。
            float advance = kern ? (float) vector.getGlyphPosition(i + 1).getX() - pen
                    : vector.getGlyphMetrics(i).getAdvanceX();
            result[i] = new Position(vector.getGlyphCode(i), vector.getGlyphCharIndex(i), advance,
                    (float) p.getX() - pen, (float) p.getY());
            pen += advance;
        }
        return result;
    }

    public record Ligature(int offset, int gid, Cluster cluster) {}
    record Position(int gid, int index, float advance, float x, float y) {}
    public record Cluster(String logical, GlyphShape form, boolean simple) {}

    // 有些字体不为组合附标单独分配字形，但可以直接塑造整个字素。
    // 使用与正式输出一致的字体、脚本和方向探测，不能只查单码位 cmap。
    public boolean covers(String value, RunFonts run) throws IOException {
        var script = unicode.shapingScript(value, run);
        var letters = positions(value, run, script, script.rtl(), false, Use.COVERAGE);
        boolean visible = false;
        for (var g : letters) {
            if (g.gid() == 0xfffe || g.gid() == 0xffff) continue;
            if (g.gid() <= 0 || g.gid() >= source.getNumberOfGlyphs()) return false;
            visible = true;
        }
        return visible;
    }

    // 只替换字体实际合并的拉丁字母。其余字符仍走原字体子集，保留字偶距和可搜索的原文。
    public List<Ligature> ligatures(String word, RunFonts run) throws IOException {
        var letters = positions(word, run, unicode.shapingScript(word, run), false, false, Use.LAYOUT);
        if (letters.length >= word.length()) return List.of();
        var result = new ArrayList<Ligature>();
        for (int i = 0; i < letters.length; i++) {
            int start = letters[i].index();
            int end = i + 1 < letters.length ? letters[i + 1].index() : word.length();
            if (end <= start + 1 || i > 0 && letters[i - 1].index() == start) continue;
            int gid = letters[i].gid();
            if (gid <= 0 || gid >= source.getNumberOfGlyphs()) continue;
            String logical = word.substring(start, end);
            var form = new GlyphShape(List.of(new GlyphShape.Placement(gid, 0, 0)), logical, -1);
            result.add(new Ligature(start, gid, new Cluster(logical, form, true)));
        }
        return result;
    }

    // 断行按逻辑顺序，簇内字形保持塑形器返回的视觉顺序。只在字素边界和塑形簇边界重合时切开。
    public List<Cluster> shape(String text, RunFonts run, boolean rtl, boolean kern, float boldAdvance) throws IOException {
        var glyphs = positions(text, run, unicode.shapingScript(text, run), rtl, kern, Use.LAYOUT);
        var breaks = unicode.characters(text);
        int boundary = breaks.length - 1;
        int count = glyphs.length;
        int[] offsets = new int[count + 1];
        offsets[count] = text.length();
        for (int i = count - 1; i > 0; i--) {
            int at = glyphs[rtl ? count - 1 - i : i].index();
            // JDK 在附标重排后可能给出非单调的索引。向前归并，绝不切开代理对或拆分字素。
            while (boundary > 0 && breaks[boundary] > at) boundary--;
            offsets[i] = breaks[boundary];
        }
        var result = new ArrayList<Cluster>();
        for (int i = 0; i < count;) {
            int end = i + 1;
            while (end < count && offsets[end] == offsets[i]) end++;
            var marks = new ArrayList<GlyphShape.Placement>();
            float width = 0;
            for (int j = rtl ? count - end : i; j < (rtl ? count - i : end); j++) {
                var g = glyphs[j];
                if (g.gid() == 0xffff || g.gid() == 0xfffe) continue;
                // 正进宽字位之间计入模拟粗体的增量。附标保留相对基字的定位，不占新字位。
                // 末位增量和普通文字一样由字形度量及绘制字距共同兑现。
                if (width > 0 && g.advance() > 0) width += EM * boldAdvance;
                marks.add(new GlyphShape.Placement(g.gid(), width + g.x(), g.y()));
                width += g.advance();
            }
            if (marks.isEmpty()) return List.of();
            String logical = text.substring(offsets[i], offsets[end]);
            String value = logical;
            // 双向阅读器会再次镜像括号。字符映射应与页面上的可见字形对应。
            if (rtl && Character.isMirrored(logical.codePointAt(0)) && marks.size() == 1) {
                var codes = source.getUnicodeCmapLookup().getCharCodes(Lists.first(marks).gid());
                if (codes != null) {
                    for (int code : codes) if (Character.isMirrored(code)) {
                        value = Character.toString(code);
                        break;
                    }
                }
            }
            var form = new GlyphShape(List.copyOf(marks), value, Math.max(0, width));
            // 左向右的单字形可使用真实字体子集。连写、附标偏移、组合字形和进宽修正仍需合绘，
            // 尤其不能让跨 run 的阿拉伯字母在各段重新取整后错开。
            var ink = Lists.first(marks);
            boolean simple = !rtl && marks.size() == 1 && ink.x() == 0 && ink.y() == 0
                    && Math.abs(form.width() - source.getAdvanceWidth(ink.gid()) * EM / source.getUnitsPerEm()) < .001f;
            result.add(new Cluster(logical, form, simple));
            i = end;
        }
        return result;
    }
}

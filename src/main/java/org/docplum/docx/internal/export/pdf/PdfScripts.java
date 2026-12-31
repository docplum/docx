package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.text.RunFonts;
import org.docplum.docx.internal.typography.font.FontIndex;
import org.docplum.docx.internal.typography.shaping.GlyphShape;
import org.docplum.docx.internal.typography.shaping.GlyphShaper;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout.Script;

import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 将塑形后的文字簇分配到 PDF 字体子集，保留逻辑文字及单字形编码。 */
final class PdfScripts implements Closeable {
    private final GlyphShaper shaper;
    private final TrueTypeFont source;
    private final OutlineSubset subset;
    private final OutlineSubset singleGlyphs;

    record Cluster(String logical, float advance, OutlineSubset.Encoded encoded, int variationId, boolean kerned,
                   boolean attached, float boldAdvance) {
        Cluster(String logical, float advance, OutlineSubset.Encoded encoded, int variationId, boolean kerned) {
            this(logical, advance, encoded, variationId, kerned, false, 0);
        }

        Cluster(String logical, float advance, OutlineSubset.Encoded encoded) {
            this(logical, advance, encoded, 0, false);
        }

        int first() { return logical.codePointAt(0); }

        // 保守地限于已被字体换成上下文字形的单字。原样输出的孤立字形不能强行接笔。
        boolean contextual(int base) {
            var inks = encoded.form().inks();
            return logical.length() == 1 && inks.size() == 1 && Lists.first(inks).gid() != base;
        }

        // 只有一一对应且各自占宽的字形可以在字素内部留字距。不得移动零进宽的组合附标。
        boolean distinctAdvances(int count) {
            var form = encoded.form();
            var inks = form.inks();
            if (inks.size() != count || logical.codePointCount(0, logical.length()) != count) return false;
            float end = form.width();
            for (int i = count - 1; i >= 0; i--) {
                if (inks.get(i).x() >= end) return false;
                end = inks.get(i).x();
            }
            return true;
        }

        // 轮廓偏移以千分之一 em 表示。保留字形号、原始文字和一个可复制的字素编码。
        Cluster spaced(float[] offsets) throws IOException {
            var form = encoded.form();
            var inks = new ArrayList<>(form.inks());
            for (int i = 0; i < offsets.length; i++) {
                var ink = inks.get(i + 1);
                inks.set(i + 1, new GlyphShape.Placement(ink.gid(), ink.x() + offsets[i], ink.y()));
            }
            float width = Math.max(0, form.width() + offsets[offsets.length - 1]);
            var next = encoded.owner().shaped(new GlyphShape(List.copyOf(inks), form.text(), width));
            return new Cluster(logical, width / 1000, next, variationId, kerned, attached, boldAdvance);
        }

        Cluster lengthen(float extra) throws IOException {
            var next = encoded.lengthen(extra * 1000);
            return next == encoded ? this : new Cluster(logical, next.form().width() / 1000, next, variationId, kerned);
        }
    }

    record Ligature(int offset, int gid, Cluster cluster) {}

    PdfScripts(FontIndex index, TrueTypeFont source, boolean bold, UnicodeLayout unicode) throws IOException {
        this.source = source;
        subset = new OutlineSubset(source, bold);
        singleGlyphs = OutlineSubset.ligatures(source, bold);
        shaper = new GlyphShaper(index, source, unicode);
    }

    @Override public void close() { shaper.close(); }

    boolean usedFallback() { return shaper.usedFallback(); }

    int localGlyph(int cp, int id, Script script) { return shaper.localGlyph(cp, id, script); }

    int variationGlyph(String text, int base, RunFonts run) throws IOException {
        return shaper.variationGlyph(text, base, run);
    }

    boolean covers(String value, RunFonts run) throws IOException { return shaper.covers(value, run); }

    private Cluster encode(GlyphShaper.Cluster cluster, boolean kerned, float boldAdvance) throws IOException {
        var form = cluster.form();
        var target = cluster.simple() ? singleGlyphs : subset;
        float width = form.advance(source) / 1000;
        return new Cluster(cluster.logical(), width, target.shaped(form), 0, kerned, false, width > 0 ? boldAdvance : 0);
    }

    Cluster attachedMark(int cp, int gid, float offset) throws IOException {
        var text = Character.toString(cp);
        var placement = new GlyphShape.Placement(gid, 1000 * offset, 0);
        var form = new GlyphShape(List.of(placement), text, 0);
        return new Cluster(text, 0, subset.shaped(form), 0, false, true, 0);
    }

    List<Ligature> ligatures(String word, RunFonts run) throws IOException {
        var letters = shaper.ligatures(word, run);
        if (letters.isEmpty()) return List.of();
        var result = new ArrayList<Ligature>(letters.size());
        for (var letter : letters) {
            result.add(new Ligature(letter.offset(), letter.gid(), encode(letter.cluster(), false, 0)));
        }
        return result;
    }

    List<Cluster> shape(String text, RunFonts run, boolean rtl, boolean kern, float boldAdvance) throws IOException {
        var clusters = shaper.shape(text, run, rtl, kern, boldAdvance);
        var result = new ArrayList<Cluster>(clusters.size());
        for (var cluster : clusters) result.add(encode(cluster, kern, boldAdvance));
        return result;
    }

    void finish(PDDocument document) throws IOException {
        subset.finish(document);
        singleGlyphs.finish(document);
    }
}

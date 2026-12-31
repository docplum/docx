package org.docplum.docx.internal.typography.shaping;

import org.docplum.docx.internal.Lists;

import org.apache.fontbox.cff.CFFCIDFont;
import org.apache.fontbox.cff.CFFFont;
import org.apache.fontbox.ttf.TrueTypeFont;

import java.awt.geom.AffineTransform;
import java.awt.geom.GeneralPath;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 千分之一 em 的字形位置与对应原文。宽度为负时读取单个字形的原始进宽。 */
public record GlyphShape(List<Placement> inks, String text, float width) {
    public float advance(TrueTypeFont source) throws IOException {
        return width >= 0 ? width : (float) (source.getAdvanceWidth(Lists.first(inks).gid())
                * (1000d / source.getUnitsPerEm()));
    }

    // 低延展在连接处使用同一字体的延长符。它是字簇轮廓的一部分，原文不增字符。
    public GlyphShape lengthen(TrueTypeFont source, float available) throws IOException {
        var cmap = source.getUnicodeCmapLookup();
        int gid = cmap.getGlyphId(0x640), space = cmap.getGlyphId(' ');
        if (gid <= 0 || space <= 0 || width < 0) return this;
        float scale = 1000f / source.getUnitsPerEm();
        float step = source.getAdvanceWidth(gid) * scale;
        if (step <= 0) return this;
        // Word 实测首层最多约三个同字体空格。最后不足整段时回叠，不能越过字簇左边缘。
        float added = Math.min(available, 3 * source.getAdvanceWidth(space) * scale);
        if (added < step) return this;
        int count = (int) Math.ceil(added / step);
        var extended = new ArrayList<Placement>(inks.size() + count);
        for (int i = 0; i < count; i++) extended.add(new Placement(gid, Math.max(0, added - step * (i + 1)), 0));
        for (var ink : inks) extended.add(new Placement(ink.gid(), ink.x() + added, ink.y()));
        return new GlyphShape(List.copyOf(extended), text, width + added);
    }

    // 子集字形与文字效果共用同一条曲线。附标偏移已经在千分之一 em 坐标系中。
    public GeneralPath outline(TrueTypeFont source, CFFFont cff) throws IOException {
        double scale = 1000d / source.getUnitsPerEm();
        var result = new GeneralPath();
        for (var ink : inks) {
            GeneralPath glyph;
            if (cff != null) glyph = path(cff, ink.gid());
            else {
                var data = source.getGlyph().getGlyph(ink.gid());
                if (data == null) continue;
                glyph = data.getPath();
            }
            var transform = new AffineTransform(scale, 0, 0, scale, ink.x(), -ink.y());
            result.append(glyph.getPathIterator(transform), false);
        }
        return result;
    }

    public static GeneralPath path(CFFFont cff, int gid) throws IOException {
        int id = cff instanceof CFFCIDFont ? cff.getCharset().getCIDForGID(gid) : gid;
        return cff.getType2CharString(id).getPath();
    }
    public record Placement(int gid, float x, float y) {}
}

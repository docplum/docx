package org.docplum.docx.internal.typography.font;

import org.apache.fontbox.ttf.TrueTypeFont;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

/** 在同一字体内选择 GPOS、传统 kern 或 Apple kern，保留文档对连字的显式要求。 */
public final class FontKerning {
    private final Map<TrueTypeFont, GlyphClasses> classes = new HashMap<>();
    private final Map<TrueTypeFont, PairKerning> kerning = new HashMap<>();
    private final Map<TrueTypeFont, PairKerning.Apple> appleKerning = new HashMap<>();

    /** 一个簇最终输出的字形序列。普通单字同样提供视图，无须复制字形数组。 */
    public interface Glyphs {
        int glyphCount();
        int glyphId(int index);
        default int firstId() { return glyphId(0); }
        default int lastId() { return glyphId(glyphCount() - 1); }
    }

    // IgnoreMarks 与分散对齐共用实际字面的 GDEF。码点和零进宽都不足以判定附标。
    static final class GlyphClasses extends OpenTypeLayout {
        private GlyphClasses(ByteBuffer data) { super(data); }

        static GlyphClasses read(ByteBuffer gdef) {
            if (gdef == null || gdef.limit() < 12 || gdef.getShort(0) != 1) return null;
            int start = Short.toUnsignedInt(gdef.getShort(4));
            if (start < 12 || start > gdef.limit() - 4) return null;
            var table = new GlyphClasses(gdef.slice(start, gdef.limit() - start));
            int size = table.data.limit();
            return switch (table.u(0)) {
                case 1 -> size >= 6 && 6 + 2 * table.u(4) <= size ? table : null;
                case 2 -> 4 + 6 * table.u(2) <= size ? table : null;
                default -> null;
            };
        }

        boolean mark(int glyph) { return glyphClass(0, glyph) == 3; }

        int spacingGlyphs(Glyphs cluster) {
            int count = 0;
            for (int i = 0; i < cluster.glyphCount(); i++) {
                if (!mark(cluster.glyphId(i))) count++;
            }
            return Math.max(1, count);
        }
    }

    private GlyphClasses classes(TrueTypeFont font) throws IOException {
        if (!classes.containsKey(font)) {
            var table = font.getTableMap().get("GDEF");
            classes.put(font, table == null ? null : GlyphClasses.read(ByteBuffer.wrap(font.getTableBytes(table))));
        }
        return classes.get(font);
    }

    // 原有分散对齐每个完整簇只有一处拉伸点。分类表缺失或截断时沿用该权重。
    public int spacingGlyphs(TrueTypeFont font, Glyphs cluster) throws IOException {
        if (font == null || cluster.glyphCount() < 2) return 1;
        var glyphs = classes(font);
        return glyphs == null ? 1 : glyphs.spacingGlyphs(cluster);
    }

    public float adjustment(TrueTypeFont font, Glyphs left, Glyphs right, boolean openType, boolean ligatures)
            throws IOException {
        if (openType) {
            // Word 启用连字时不借用旧 kern 表。没有 GPOS 的字库和空功能表都遵循此规则。
            if (!font.getTableMap().containsKey("GPOS")) return ligatures ? 0 : legacyKern(font, left.lastId(), right.firstId());
            if (!kerning.containsKey(font)) kerning.put(font, PairKerning.read(font, classes(font)));
            var pairs = kerning.get(font);
            if (pairs != null && (ligatures || !pairs.empty())) {
                return (float) pairs.units(left, right) / font.getUnitsPerEm();
            }
        }
        return legacyKern(font, left.lastId(), right.firstId());
    }

    private float legacyKern(TrueTypeFont font, int left, int right) throws IOException {
        var table = font.getKerning();
        if (table == null) return 0;
        var pairs = table.getHorizontalKerningSubtable();
        if (pairs != null) return (float) pairs.getKerning(left, right) / font.getUnitsPerEm();
        var apple = appleKerning.get(font);
        if (apple == null) {
            apple = PairKerning.Apple.read(ByteBuffer.wrap(font.getTableBytes(table)));
            appleKerning.put(font, apple);
        }
        return (float) apple.units(left, right) / font.getUnitsPerEm();
    }
}

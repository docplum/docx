package org.docplum.docx.internal.typography.font;

import org.apache.fontbox.ttf.TrueTypeFont;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** OpenType MATH v1。位置按 em 归一化，缺少该表时采用比例近似。 */
public final class MathMetrics extends OpenTypeLayout {
    private final ByteBuffer constants;
    private final int units;
    private final OpenTypeLayout substitutions;
    private final List<Lookup> alternates;

    public static MathMetrics read(TrueTypeFont font) throws IOException {
        var table = font.getTableMap().get("MATH");
        if (table != null) {
            var bytes = ByteBuffer.wrap(font.getTableBytes(table));
            if (bytes.limit() >= 10 && bytes.getShort(0) == 1) {
                int offset = Short.toUnsignedInt(bytes.getShort(4));
                // 两个比例、两个最小高度、51 个 MathValueRecord，最后为根指数提升百分比。
                if (offset >= 10 && offset + 214 <= bytes.limit()) {
                    var gsub = font.getTableMap().get("GSUB");
                    return new MathMetrics(bytes, bytes.slice(offset, 214), font.getUnitsPerEm(), gsub == null
                            ? null : new OpenTypeLayout(ByteBuffer.wrap(font.getTableBytes(gsub))));
                }
            }
        }
        return new MathMetrics(null, null, 1, null);
    }

    private MathMetrics(ByteBuffer data, ByteBuffer constants, int units, OpenTypeLayout substitutions) {
        super(data);
        this.constants = constants;
        this.units = units;
        this.substitutions = substitutions;
        alternates = scriptLookups();
    }

    private List<Lookup> scriptLookups() {
        if (substitutions != null) {
            try {
                return substitutions.lookups(0x6d617468, 0x73737479, 3, 7); // math / ssty / AlternateSubst
            } catch (IndexOutOfBoundsException | ArithmeticException malformed) {
                // 可选的脚标字形不完整，不影响普通字形和数学常量。
            }
        }
        return List.of();
    }

    public int scriptGlyph(int id, int depth) {
        if (depth <= 0) return id;
        int level = Math.min(2, depth);
        var table = substitutions;
        try {
            int glyph = id;
            for (var lookup : alternates) {
                for (int sub : lookup.subtables()) {
                    if (table.u(sub) != 1) continue;
                    int index = table.coverage(table.offset(sub, sub + 2), glyph);
                    if (index < 0 || index >= table.u(sub + 4)) continue;
                    int set = table.offset(sub, sub + 6 + 2 * index);
                    if (table.u(set) > 0) glyph = table.u(set + 2 * Math.min(level, table.u(set)));
                    break;
                }
            }
            return glyph;
        } catch (IndexOutOfBoundsException | ArithmeticException malformed) {
            return id;
        }
    }

    public float delimitedHeight() {
        return constants == null ? 0 : Short.toUnsignedInt(constants.getShort(4)) / (float) units;
    }

    // 显示大算符需满足字体规定的最小高度。Cambria Math 的积分在 Word 中还需达到
    // 定界子式的高度，否则会停在比 Word 小一档的中间变体。
    public float operatorHeight(boolean integral) {
        if (constants == null) return 0;
        float height = Short.toUnsignedInt(constants.getShort(6)) / (float) units;
        return integral ? Math.max(height, delimitedHeight()) : height;
    }

    public int verticalGlyph(int id, float emHeight) { return variantGlyph(id, emHeight, false, false); }
    public int horizontalGlyph(int id, float emWidth) { return variantGlyph(id, emWidth, true, false); }
    public int fittingGlyph(int id, float size, boolean horizontal) { return variantGlyph(id, size, horizontal, true); }

    // MathVariants 的水平变体表紧跟垂直变体表，二者分别有覆盖表。
    private int construction(int id, boolean horizontal) {
        int variants = u(8);
        int coverageAt = variants + (horizontal ? 4 : 2);
        if (variants == 0 || u(coverageAt) == 0) return 0;
        int index = coverage(offset(variants, coverageAt), id);
        if (index < 0 || index >= u(variants + (horizontal ? 8 : 6))) return 0;
        if (horizontal) index += u(variants + 6);
        int record = variants + 10 + 2 * index;
        return u(record) == 0 ? 0 : offset(variants, record);
    }

    private int variantGlyph(int id, float size, boolean horizontal, boolean fit) {
        if (data == null || size <= 0) return id;
        try {
            int construction = construction(id, horizontal);
            if (construction == 0) return id;
            int extent = Math.round(size * units);
            int result = id;
            for (int i = 0; i < u(construction + 2); i++) {
                int record = construction + 4 + 4 * i;
                if (fit && u(record + 2) > extent) break;
                result = u(record);
                if (u(record + 2) >= extent) break;
            }
            return result;
        } catch (IndexOutOfBoundsException | ArithmeticException malformed) {
            return id;
        }
    }

    public record Part(int glyph, float x) {}

    // 只拼接有两端、中央和两侧伸展段的对称大括号。每个接头都须满足字体的重叠范围。
    public List<Part> brace(int id, float width, int glyphCount) {
        float extent = width * units;
        // 仅在单个 MathGlyphVariantRecord 的计量范围内展开，避免异常尺寸产生无界的部件序列。
        if (data == null || !(extent > 0 && extent <= 0xffff)) return List.of();
        try {
            int table = construction(id, true);
            if (table == 0 || u(table) == 0) return List.of();
            int assembly = offset(table, table);
            if (u(assembly + 4) != 5) return List.of();
            int minimum = u(u(8)), maximum = Integer.MAX_VALUE;
            int[] glyph = new int[5], advance = new int[5];
            for (int i = 0; i < 5; i++) {
                int p = assembly + 6 + 10 * i;
                glyph[i] = u(p);
                int start = u(p + 2), end = u(p + 4);
                advance[i] = u(p + 6);
                if (glyph[i] == 0 || glyph[i] >= glyphCount || u(p + 8) != i % 2
                        || advance[i] <= minimum || Math.max(start, end) > advance[i]) return List.of();
                if (i > 0) maximum = Math.min(maximum, start);
                if (i < 4) maximum = Math.min(maximum, end);
            }
            if (advance[0] != advance[4] || advance[1] != advance[3]) return List.of();
            int fixed = advance[0] + advance[2] + advance[4];
            float remaining = extent - fixed + 2 * minimum;
            int repeats = Math.max(0, (int) Math.ceil(remaining / (2 * (advance[1] - minimum))));
            float overlap = (fixed + 2f * repeats * advance[1] - extent) / (2 * repeats + 2);
            if (overlap < minimum || overlap > maximum) return List.of();
            var parts = new ArrayList<Part>();
            float x = 0;
            for (int i = 0; i < 5; i++) {
                int count = i % 2 == 0 ? 1 : repeats;
                for (int j = 0; j < count; j++) {
                    parts.add(new Part(glyph[i], x / units));
                    x += advance[i] - overlap;
                }
            }
            return parts;
        } catch (IndexOutOfBoundsException | ArithmeticException malformed) {
            return List.of();
        }
    }

    public boolean extended(int id) {
        if (data == null) return false;
        try {
            int info = u(6);
            return info != 0 && u(info + 4) != 0 && coverage(offset(info, info + 4), id) >= 0;
        } catch (IndexOutOfBoundsException | ArithmeticException malformed) {
            return false;
        }
    }

    public enum Corner { TOP_RIGHT, TOP_LEFT, BOTTOM_RIGHT, BOTTOM_LEFT }

    // 高度相对字形基线，向上为正。MathKern 的 n 个分界点对应 n+1 个调整值。
    public float kern(int id, Corner corner, float height) {
        if (data == null) return 0;
        try {
            int info = u(6);
            if (info == 0 || u(info + 6) == 0) return 0;
            int table = offset(info, info + 6);
            int index = coverage(offset(table, table), id);
            if (index < 0 || index >= u(table + 2)) return 0;
            int at = table + 4 + index * 8 + corner.ordinal() * 2;
            if (u(at) == 0) return 0;
            int pair = offset(table, at);
            int count = u(pair);
            int lo = 0, hi = count;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (height * units < data.getShort(pair + 2 + mid * 4)) hi = mid;
                else lo = mid + 1;
            }
            return data.getShort(pair + 2 + (count + lo) * 4) / (float) units;
        } catch (IndexOutOfBoundsException | ArithmeticException malformed) {
            return 0;
        }
    }

    public float italicCorrection(int id) { return adjustment(id, 0, 0); }

    public float accentOffset(int id, float fallback) { return adjustment(id, 2, fallback); }

    // OpenType MATH 的斜体修正和上标记锚点表都有按 Coverage 索引的 MathValueRecord 数组。
    private float adjustment(int id, int field, float fallback) {
        if (data == null) return fallback;
        try {
            int info = u(6);
            if (info == 0 || u(info + field) == 0) return fallback;
            int table = offset(info, info + field);
            int index = coverage(offset(table, table), id);
            if (index >= 0 && index < u(table + 2)) return data.getShort(table + 4 + index * 4) / (float) units;
        } catch (IndexOutOfBoundsException | ArithmeticException malformed) {
            // 可选的字形修正值缺失，使用调用方提供的默认位置。
        }
        return fallback;
    }

    private float value(int index, float fallback) {
        return data == null ? fallback : constants.getShort(8 + 4 * index) / (float) units;
    }

    public float script(int depth) {
        if (depth == 0) return 1;
        float ratio = data == null ? 0 : constants.getShort(depth == 1 ? 0 : 2) / 100f;
        return ratio > 0 && ratio <= 1 ? ratio : depth == 1 ? .72f : .6f;
    }

    public boolean available() { return constants != null; }
    public float leading() { return value(0, .15f); }
    public float axis() { return value(1, .27f); }
    public float accentBase() { return value(2, .5f); }
    public float subscript() { return value(4, .2f); }
    public float subscriptMax() { return value(5, .37f); }
    public float subscriptDrop() { return value(6, 0); }
    public float superscript(boolean cramped) { return value(cramped ? 8 : 7, .37f); }
    public float superscriptMin() { return value(9, .12f); }
    public float baselineDrop() { return value(10, .225f); }
    public float scriptGap() { return value(11, .15f); }
    public float afterScript() { return value(13, .04f); }
    public float limitGap() { return value(14, .065f); }
    public float upperLimitRise() { return value(15, 0); }
    public float lowerLimitGap() { return value(16, .065f); }
    public float lowerLimitDrop() { return value(17, 0); }
    public float stackUp(boolean display) { return display ? value(19, .76f) : value(18, .46f); }
    public float stackDown(boolean display) { return display ? value(21, .67f) : value(20, .38f); }
    public float stackGap(boolean display) { return display ? value(23, .32f) : value(22, .2f); }
    public float fractionUp(boolean display) { return display ? value(29, .76f) : value(28, .59f); }
    public float fractionDown(boolean display) { return display ? value(31, .67f) : value(30, .5f); }
    public float numeratorGap(boolean display) { return display ? value(33, .13f) : value(32, .065f); }
    public float fractionRule() { return value(34, .065f); }
    public float denominatorGap(boolean display) { return display ? value(36, .13f) : value(35, .065f); }
    public float skewedHorizontalGap() { return value(37, .39f); }
    public float skewedVerticalGap() { return value(38, .065f); }
    public float barGap(boolean below) { return value(below ? 42 : 39, .17f); }
    public float barRule(boolean below) { return value(below ? 43 : 40, .065f); }
    public float radicalGap(boolean display) { return display ? value(46, .17f) : value(45, .08f); }
    public float radicalRule() { return value(47, .065f); }
    public float radicalExtra() { return value(48, radicalRule()); }
    public float beforeDegree() { return value(49, 0); }
    public float afterDegree() { return value(50, -.4f); }
    public float degreeRaise() { return data == null ? .65f : constants.getShort(212) / 100f; }
}

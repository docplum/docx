package org.docplum.docx.internal.typography.font;

import org.apache.fontbox.ttf.TrueTypeFont;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** 水平字偶距。OpenType GPOS 只处理左到右的拉丁文字，仅调整第一字形的 xAdvance。 */
final class PairKerning extends OpenTypeLayout {
    // Apple 版 kern 用 32 位版本号和子表长度。只累加水平方向、非变体的格式 0 有序字形对。
    record Apple(List<ByteBuffer> subtables) {
        static Apple read(ByteBuffer data) {
            if (data.limit() < 8 || data.getInt(0) != 0x10000) return new Apple(List.of());
            var result = new ArrayList<ByteBuffer>();
            int count = data.getInt(4);
            int offset = 8;
            for (int i = 0; i < count && data.limit() - offset >= 8; i++) {
                int length = data.getInt(offset);
                if (length < 8 || length > data.limit() - offset) break;
                if (length >= 16 && data.getShort(offset + 4) == 0) {
                    int bytes = 6 * Short.toUnsignedInt(data.getShort(offset + 8));
                    if (bytes <= length - 16) result.add(data.slice(offset + 16, bytes));
                }
                offset += length;
            }
            return new Apple(List.copyOf(result));
        }

        int units(int left, int right) {
            int key = (left << 16) | right;
            int total = 0;
            for (var table : subtables) {
                int lo = 0, hi = table.limit() / 6 - 1;
                while (lo <= hi) {
                    int mid = (lo + hi) >>> 1;
                    int order = Integer.compareUnsigned(table.getInt(mid * 6), key);
                    if (order < 0) lo = mid + 1;
                    else if (order > 0) hi = mid - 1;
                    else {
                        total += table.getShort(mid * 6 + 4);
                        break;
                    }
                }
            }
            return total;
        }
    }

    private static final int MISS = Integer.MIN_VALUE;
    private final List<Lookup> lookups;
    private final FontKerning.GlyphClasses classes;

    PairKerning(ByteBuffer data, FontKerning.GlyphClasses glyphClasses) {
        super(data);
        lookups = pairs();
        classes = lookups.stream().anyMatch(Lookup::ignoreMarks) ? glyphClasses : null;
    }

    static PairKerning read(TrueTypeFont font, FontKerning.GlyphClasses classes) throws IOException {
        var table = font.getTableMap().get("GPOS");
        if (table == null) return null;
        try {
            var kern = new PairKerning(ByteBuffer.wrap(font.getTableBytes(table)), classes);
            if (!kern.empty()) return kern;
            // 明示没有定位功能和暂不支持的定位功能需要区别处理。
            int features = kern.u(6);
            return kern.u(0) == 1 && features >= 10 && kern.u(features) == 0 ? kern : null;
        } catch (IndexOutOfBoundsException | ArithmeticException invalid) {
            return null;
        }
    }

    boolean empty() {
        return lookups.isEmpty();
    }

    private List<Lookup> pairs() {
        var result = lookups(0x6c61746e, 0x6b65726e, 2, 9); // latn / kern / PairPos
        for (var lookup : result) {
            for (int sub : lookup.subtables()) {
                // 其他 ValueRecord（如修正第二个字形的位置）不能视为两字之间的间隙。
                if (u(sub) != 1 && u(sub) != 2 || u(sub + 4) != 4 || u(sub + 6) != 0) return List.of();
            }
        }
        return result;
    }

    private int edge(FontKerning.Glyphs cluster, int index, int step) {
        while (index >= 0 && index < cluster.glyphCount()) {
            int id = cluster.glyphId(index);
            if (!classes.mark(id)) return id;
            index += step;
        }
        return -1;
    }

    int units(FontKerning.Glyphs left, FontKerning.Glyphs right) {
        int total = 0;
        try {
            // 同一 kern 功能可以同时含有跳过和保留附标的 lookup。每个 lookup 只取对应的边界。
            int last = left.lastId(), first = right.firstId();
            int filteredLast = classes == null ? last : edge(left, left.glyphCount() - 1, -1);
            int filteredFirst = classes == null ? first : edge(right, 0, 1);
            for (var lookup : lookups) {
                int a = lookup.ignoreMarks() ? filteredLast : last;
                int b = lookup.ignoreMarks() ? filteredFirst : first;
                if (a < 0 || b < 0) continue;
                for (int sub : lookup.subtables()) {
                    int value = pair(sub, a, b);
                    if (value == MISS) continue;
                    // 同一 lookup 只取首个匹配（含显式零值），不同 lookup 才累加。
                    total += value;
                    break;
                }
            }
            return total;
        } catch (IndexOutOfBoundsException | ArithmeticException invalid) {
            return 0;
        }
    }

    private int pair(int sub, int left, int right) {
        int index = coverage(offset(sub, sub + 2), left);
        if (index < 0) return MISS;
        if (u(sub) == 1) {
            if (index >= u(sub + 8)) return MISS;
            int set = offset(sub, sub + 10 + 2 * index);
            int i = find(set + 2, u(set), 4, right);
            return i < 0 ? MISS : data.getShort(set + 4 + 4 * i);
        }
        int row = glyphClass(offset(sub, sub + 8), left);
        int col = glyphClass(offset(sub, sub + 10), right);
        int columns = u(sub + 14);
        if (row >= u(sub + 12) || col >= columns) return MISS;
        return data.getShort(Math.toIntExact(sub + 16L + 2L * ((long) row * columns + col)));
    }
}

package org.docplum.docx.internal.typography.font;

import java.nio.ByteBuffer;

import static org.docplum.docx.checks.Assertions.require;

/** 随主回归运行的包内检查。 */
public final class KerningChecks {
    private KerningChecks() {}

    public static void apple() {
        // Apple kern 1.0 的水平格式 0。字形号按无符号数排序，竖排子表和截断的记录不应混入。
        var data = ByteBuffer.allocate(8 + 3 * 28).putInt(0x10000).putInt(3);
        for (int coverage : new int[] {0, 0x8000, 0}) {
            data.putInt(28).putShort((short) coverage).putShort((short) 0);
            data.putShort((short) 2).putShort((short) 12).putInt(0x10000);
            data.putInt(0x00020003).putShort((short) 45).putInt(0x80010004).putShort((short) -60);
        }
        var apple = PairKerning.Apple.read(data.flip());
        require(apple.units(2, 3) == 90 && apple.units(0x8001, 4) == -120 && apple.units(4, 2) == 0,
                "Apple 水平字对的查找或累加错误");
        require(PairKerning.Apple.read(data.limit(data.limit() - 1)).units(0x8001, 4) == -60,
                "Apple 字距表不能读取截断的子表");
    }

    public static void ignoredMarks() {
        // latn / kern。第一个 lookup 跳过附标，(4, 6) 为 -85。第二个按紧邻字形，(5, 6) 为 +17。
        var gpos = words(1, 0, 10, 30, 46,
                1, 0x6c61, 0x746e, 8, 4, 0, 0, 0xffff, 1, 0,
                1, 0x6b65, 0x726e, 8, 0, 2, 0, 1,
                2, 6, 38,
                2, 8, 1, 8, 1, 12, 4, 0, 1, 18, 1, 1, 4, 1, 6, -85,
                2, 0, 1, 8, 1, 12, 4, 0, 1, 18, 1, 1, 5, 1, 6, 17);
        var left = new Sequence(4, 5, 5);
        var right = new Sequence(6);
        // 两种 GDEF ClassDef 格式都只将 5 归为 Mark。
        var ranges = words(1, 0, 12, 0, 0, 0, 2, 1, 5, 5, 3);
        for (var gdef : new ByteBuffer[]{words(1, 0, 12, 0, 0, 0, 1, 5, 1, 3), ranges}) {
            var classes = FontKerning.GlyphClasses.read(gdef);
            require(classes != null && classes.spacingGlyphs(left) == 1
                    && classes.spacingGlyphs(new Sequence(4, 5, 6)) == 2
                    && classes.spacingGlyphs(new Sequence(5, 5)) == 1,
                    "分散对齐按非附标字形计数，全为附标的簇也只留一个拉伸点");
            var pairs = new PairKerning(gpos, classes);
            require(pairs.units(left, right) == -68, "各 lookup 应独立处理附标并累加");
            require(pairs.units(new Sequence(4), new Sequence(5, 6)) == -85, "右侧前导附标未跳过");
            require(pairs.units(new Sequence(5), right) == 17, "全部为附标时不应丢失普通 lookup");
            require(pairs.units(new Sequence(4, 7), right) == 0, "不能越过未分类字形");
        }
        var truncated = FontKerning.GlyphClasses.read(ranges.limit(ranges.limit() - 2));
        require(truncated == null && new PairKerning(gpos, null).units(left, right) == 17
                && new PairKerning(gpos, truncated).units(left, right) == 17,
                "缺失或截断的 GDEF 不应改变相邻字形");
    }

    private record Sequence(int... ids) implements FontKerning.Glyphs {
        @Override public int glyphCount() { return ids.length; }
        @Override public int glyphId(int index) { return ids[index]; }
    }

    private static ByteBuffer words(int... values) {
        var data = ByteBuffer.allocate(2 * values.length);
        for (int value : values) data.putShort((short) value);
        return data.flip();
    }
}

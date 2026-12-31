package org.docplum.docx.internal.model;

/** 以磅表示 Word 的网格、段高与缩进精度。 */
public final class PageUnits {
    private PageUnits() {}

    // 量化绘制坐标时才用 300 dpi。度量、断行和分页不使用这个网格。
    public static float nearestDot(float pt) { return Math.round(pt * 300 / 72) * .24f; }

    public static float twipsUp(float value) {
        return (float) Math.ceil(Math.nextDown(value * 20)) / 20;
    }

    // Word 排版单位为 1/4096 磅。固定高度、平衡字距按最近值取整，网格间距及其倍数逐次向下取整。
    public static float nearestLayoutUnit(float pt) { return (float) (Math.rint(pt * 4096.0) / 4096); }
    public static float gridHeight(double pt) { return (float) (Math.floor(pt * 4096) / 4096); }

    // 字符缩进先截到 1/4096 磅，再各自取最近的整 twip。
    public static float indentPoints(float pt) {
        return Math.copySign(Math.round(gridHeight(Math.abs(pt)) * 20.0) / 20f, pt);
    }
}

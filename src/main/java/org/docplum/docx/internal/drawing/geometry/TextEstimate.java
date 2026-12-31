package org.docplum.docx.internal.drawing.geometry;

import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

/** 图表在没有字体度量时使用的近似进宽。真实排版优先使用选定字形的度量。 */
public final class TextEstimate {
    private TextEstimate() {}

    public static float clusterEm(int first) {
        return first >= 0x2e80 ? 1 : " ilIj.,:'".indexOf(first) >= 0 ? .24f
                : "wmMW".indexOf(first) >= 0 ? .8f : "rft-".indexOf(first) >= 0 ? .34f
                : "scz".indexOf(first) >= 0 ? .405f : first == '/' ? .38f : .51f;
    }

    public static float width(UnicodeLayout unicode, String value, TextStyle style) {
        int[] ends = unicode.characters(value);
        float em = 0;
        for (int i = 1; i < ends.length; i++) em += clusterEm(value.codePointAt(ends[i - 1]));
        return em * style.size() + Math.max(0, ends.length - 2) * style.tracking();
    }
}

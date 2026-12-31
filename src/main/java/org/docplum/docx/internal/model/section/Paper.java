package org.docplum.docx.internal.model.section;

/** 以磅计的纸面与页边距，保留上下页边距的原始正负号。 */
public record Paper(float width, float height, float left, float right, float signedTop, float signedBottom,
                    float header, float footer, int code, boolean mirrorMargins) {
    // 镜像跟随节页码的奇偶，交换已经计入侧边装订线的内外边距。
    public Paper forPage(int number) {
        if (!mirrorMargins || (number & 1) != 0 || left == right) return this;
        return new Paper(width, height, right, left, signedTop, signedBottom, header, footer, code, false);
    }

    // §17.6.11，负边距的绝对值是固定正文边界，允许与页眉页脚重叠。
    public float top() { return Math.abs(signedTop); }
    public float bottom() { return Math.abs(signedBottom); }

    // 页眉页脚连续制表时先把纸面两端分别量化到 1/16 磅，净宽再取整缇。
    public float marginTabEdge() {
        int span = Math.round((width - right) * 16) - Math.round(left * 16);
        return Math.round(span * 1.25f) / 20f;
    }

    public float bodyMargin(boolean headerEdge, float contentHeight) {
        float margin = headerEdge ? signedTop : signedBottom;
        if (margin < 0 || contentHeight == 0) return Math.abs(margin);
        return Math.max(margin, (headerEdge ? header : footer) + contentHeight);
    }
    // 比较本页起始节和待排节。相同尺寸的纸型编号若都非零也须相同。
    // 中间节省略编号时不能覆盖本页已有的编号，页首省略时则不限制后续节。
    public boolean canSharePage(Paper other) {
        return width == other.width && height == other.height && (code == 0 || other.code == 0 || code == other.code);
    }
    public float textWidth() { return width - left - right; }
    public float textHeight() { return height - top() - bottom(); }

    // 物理版心取本节页边距与当前页页眉页脚共同允许的高度。调用方传整页容量，不含均栏试高或正文余量。
    public float textHeight(float capacity) { return Math.min(textHeight(), capacity); }
}

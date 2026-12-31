package org.docplum.docx.internal.layout.paragraph;

import org.docplum.docx.internal.model.Model.Marker;
import org.docplum.docx.internal.model.text.ParagraphStyle;

/** 编号以段落首行位置为对齐点。图形会改变当前可写区，制表位始终相对栏边。 */
public record MarkerLayout(ParagraphStyle style, Marker marker, float first, float rest, float label) {
    public record Placement(float start, float extent) {
        public float body() { return start + extent; }
    }

    // 选侧和正式落位都从另一个可写区的原点重新找站。
    public float advance(float shift) {
        return place(first, Float.POSITIVE_INFINITY, shift).body() - first;
    }

    public Placement place(float indent, float width, float origin) {
        boolean right = marker.align().equals("right") || marker.align().equals("end");
        // 编号右端已经在正文起点，后缀也止于该处。正首行缩进及悬挂另找站点。
        boolean atIndent = right && first == rest && !style.rtl()
                && marker.picture() == null && marker.legacy() == null;
        float start = indent - (right ? label : marker.align().equals("center") ? label / 2 : 0);
        if (right && marker.legacy() == null && marker.picture() == null) start -= marker.suffixSpace();
        var legacy = marker.legacy();
        float extent;
        if (legacy != null) {
            extent = Math.max(legacy.minimum(rest - start), label + legacy.space());
        } else if (atIndent || !marker.suffix().equals("tab")) {
            extent = label + marker.suffixSpace();
        } else {
            float x = origin + start;
            // 标记实际越过站点时必须找下一站。右对齐直接使用锚点，避免减加字宽的浮点误差。
            float end = right ? origin + indent : x + label;
            extent = style.nextTab(end, true).position() - x;
        }
        if (marker.picture() != null)
            extent = Math.max(label, Math.min(extent, width - start - style.right()));
        return new Placement(start, extent);
    }
}

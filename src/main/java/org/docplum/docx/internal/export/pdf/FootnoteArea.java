package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.PageExclusions.FloatingPicture;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Region;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.model.section.Paper;

import java.util.List;

/** 页脚和脚注分隔线用纸面坐标。脚注行在这个可写区和原分栏的交集内排。 */
record FootnoteArea(float left, float width, float bottom) {
    static FootnoteArea margins(Paper paper, float top, float limit, float carriedWidth,
                                List<Exclusion> zones, boolean repeating) {
        var area = new FootnoteArea(paper.left(), paper.textWidth(), limit);
        if (!repeating || zones.size() != 1) return area;
        return area.around(top, Lists.first(zones), carriedWidth);
    }

    // 同行锚点还未提交。先按试排位置为注区报价，换栏或撤销时不在页面留下候选。
    FootnoteArea beside(float top, List<FloatingPicture> pictures, List<Region> pending) {
        var area = this;
        for (var pic : pictures) area = area.side(top, pic.zone());
        for (var region : pending) {
            if (region.drawing() != null)
                area = area.side(top, new Exclusion(region.left(), region.right(), region.top(), region.bottom(),
                        region.drawing().anchor().wrap(), List.of()));
        }
        return area;
    }

    private FootnoteArea side(float top, Exclusion zone) {
        var choice = around(top, zone, 0);
        // 正文锚点只约束当前脚注的侧区。页脚确定的实际栏底不能被尚未接纳的行修改。
        return choice.bottom == bottom ? choice : this;
    }

    private FootnoteArea around(float top, Exclusion zone, float carriedWidth) {
        var wrap = zone.wrap();
        if (wrap == null || !wrap.polygon().isEmpty() || wrap.choosesSide()
                || zone.top() >= bottom || zone.bottom() <= top) return this;
        float start = zone.left() - left, end = left + width - zone.right();
        float span = Math.max(start, end);
        if (span >= width || span < 1 && zone.bottom() > bottom) return this;
        // 沿用页脚矩形的实测选区规则。比较上方、较宽的一侧和下方的可用比例。
        float side = Math.max(0, span) / width;
        float a = (zone.top() - top) / (bottom - top), b = (bottom - zone.bottom()) / (bottom - top);
        float above = Math.max(2 * a - 1, a - .25f), below = Math.min(2 * b, b + .25f);
        if (above >= Math.max(side, below)) return new FootnoteArea(left, width, zone.top());
        // 上一页已分好的续注行不能直接平移至更窄的侧区。
        if (span < Math.max(1, carriedWidth) || below > side) return this;
        return new FootnoteArea(start >= end ? left : zone.right(), span, bottom);
    }
}

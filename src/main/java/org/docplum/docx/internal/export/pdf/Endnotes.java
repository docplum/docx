package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.model.section.Section.Columns;

import java.util.List;

/** 节尾有两段独立的内容。开始排注之前正文会增减行数，此后改变的是注的后缀。 */
final class Endnotes {
    private final Box continued;
    private final Box notice;
    private final BodyIndex index;
    private final Columns columns;
    private final int length;
    private int divider = -1;

    Endnotes(Box continued, Box notice, BodyIndex index, Columns columns, int length) {
        this.continued = continued;
        this.notice = notice;
        this.index = index;
        this.columns = columns;
        this.length = length;
    }

    Box continued() { return continued; }
    Box notice() { return notice; }
    Columns columns() { return columns; }
    boolean balanced() { return columns.count() > 1 && !index.legacy; }

    int start(int size) { return divider < 0 ? size - length : divider; }

    BodyIndex enter(int at, int size) {
        if (at != start(size)) return null;
        divider = at;
        return index;
    }

    boolean continuing(int at) { return divider >= 0 && at > divider; }

    // 旧版正文把后续脚注暂存到同页组末行，进入本节尾注前已结清。
    // 新版整注可能延后到页尾，仍由含尾注的节统一控制。
    boolean allowsBodyDeferral() { return index.legacy && divider < 0; }

    float reserve(List<Band> lines, int at, float room, Band line, boolean legacy) {
        if (divider < 0 || notice.height() == 0) return 0;
        // 旧版始终预留续注提示。新版只需判定余文能否排完，按当前栏已替换的行框计算。
        if (!legacy) {
            float height = 0;
            for (int i = at; i < lines.size(); i++) {
                var next = lines.get(i);
                if (i > at) height += next.gapAfter(lines.get(i - 1).after());
                height += i + 1 == lines.size() ? next.fitHeight() : next.box().height();
                if (height > room + .01f) break;
            }
            if (height <= room + .01f) return 0;
        }
        return line.after() + line.box().leadingBelow() + notice.height();
    }

    static Box mark(Box body, String key) {
        if (key == null) return body;
        return body.decorated(body.height(), (canvas, x, y) -> {
            canvas.bookmark(key, x, y);
            body.draw(canvas, x, y);
        }, body.leadingBelow());
    }
}

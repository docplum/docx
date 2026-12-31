package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.drawing.geometry.DrawingGeometry;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.model.Model.Component;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.drawing.TextBox;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.model.PageUnits.nearestDot;

/** 文本框的逻辑栏、可见边界和最终行。变换和 PDF 剪裁路径留给绘制端。 */
record TextBoxPlan(List<Column> columns, float scaleY, List<PdfWarp.Row> warp) {
    record Column(float x, float width, float height, float space, float offset, Box content, boolean overflow) {}

    // 对应已按内在内容定高的形状。保存真正参加测量的空间和行，不再用纸高替换原有度量高度。
    private enum Stage { FLOW, WRAPPED, FINAL_PAGE }
    private record Intrinsic(float width, float height, List<Band> lines, Stage stage, List<PageFields.Use> uses) {}

    static final class Layout {
        private final Map<Shape, Intrinsic> measured = new IdentityHashMap<>();
        private final Map<Group, List<PageFields.Use>> groups = new IdentityHashMap<>();
        private final PdfFlow flow;
        private final PdfFonts fonts;
        private final PdfLines text;

        Layout(PdfFlow flow, PdfFonts fonts, PdfLines text) {
            this.flow = flow;
            this.fonts = fonts;
            this.text = text;
        }

        // 正文、页边和单元格提出的随行图都在这里拟合。子框可变高，组合的外框和局部坐标系不变。
        Drawing fit(Drawing drawing, float columnWidth, float height) throws IOException {
            if (!(drawing instanceof Group group)) {
                return drawing instanceof Shape shape && shape.text() != null ? fit(shape, columnWidth, height) : drawing;
            }
            List<Component> children = null;
            List<PageFields.Use> uses = null;
            for (int i = 0; i < group.children().size(); i++) {
                var child = group.children().get(i);
                var fitted = fit(child.drawing(), 0, height);
                if (fitted == child.drawing()) continue;
                if (children == null) children = new ArrayList<>(group.children());
                children.set(i, new Component(child.x(), child.y(), fitted));
                var nested = sizingUses(fitted);
                if (!nested.isEmpty()) {
                    if (uses == null) uses = new ArrayList<>();
                    uses.addAll(nested);
                }
            }
            if (children == null) return group;
            var result = group.withChildren(List.copyOf(children));
            if (uses != null) groups.put(result, List.copyOf(uses));
            return result;
        }

        Shape fit(Shape shape, float columnWidth, float height) throws IOException {
            if (columnWidth > 0) {
                switch (shape.labelSizing()) {
                    case COLUMN -> { return label(shape, columnWidth, height); }
                    case PAGE -> {
                        // 自由页域框不影响正文，留到页值确定后一次求宽、求高。
                        if (shape.horizontalLabel()) return shape;
                    }
                    case NONE -> {}
                }
            }
            return fitContent(shape, height, Stage.FLOW);
        }

        List<PageFields.Use> sizingUses(Drawing drawing) {
            if (drawing instanceof Group group) return groups.getOrDefault(group, List.of());
            var content = measured.get(drawing);
            return content == null ? List.of() : content.uses();
        }

        private Shape fitContent(Shape shape, float height, Stage stage) throws IOException {
            if (stage != Stage.WRAPPED && !shape.text().autoFit() && shape.text().contourHeight() < 0) return shape;
            var pad = shape.textInsets();
            float width = boxWidth(shape.text(), shape.width() - pad.left() - pad.right(), height);
            var box = shape.text();
            // 沿弧排布时由轨道消化长行，自动高度只计手动分行，保留原来的外框宽度。
            float measure = box.autoFit() && !box.noWrap() && box.warp() != null && box.degrees() == 0
                    && DrawingGeometry.warpAlong(box.warp().preset()) ? idealWidth(box, width, height) : width;
            var uses = new ArrayList<PageFields.Use>();
            var lines = flow.boxBands(box, measure, height, uses);
            float extent = PdfLayout.stack(lines).height();
            // 装饰、复杂文字或缺少字形时按普通文字回退，不能继续使用单轨缩排后的高度。
            if (measure > width && PdfWarp.layout(box, fonts, width, extent).isEmpty()) {
                measure = width;
                uses.clear();
                lines = flow.boxBands(box, measure, height, uses);
                extent = PdfLayout.stack(lines).height();
            }
            var fitted = shape.fitted(width, extent);
            for (var line : lines) {
                for (var request : line.box().requests()) {
                    if (request instanceof PageContent.Line linked) uses.addAll(linked.uses());
                    // 只传播排入外框的子框依赖，已经撤回的试排不参与反馈。
                    else if (request instanceof PageContent.Graphic child) uses.addAll(sizingUses(child.source()));
                }
            }
            measured.put(fitted, new Intrinsic(measure, height, lines, stage, List.copyOf(uses)));
            return fitted;
        }

        // Word 按最宽段调整不换行文字框。宽度达到栏宽后，文字改在内框换行。
        // 同一段中的手动换行直接采用栏宽。边线在栏宽以外，内边距仍从边线内缘量起。
        Shape label(Shape shape, float width, float height) throws IOException {
            var stage = shape.anchor() != null && shape.anchor().wrap() != null ? Stage.WRAPPED : Stage.FLOW;
            return label(shape, width, height, stage);
        }

        Shape finalLabel(Shape shape, float width, float height) throws IOException {
            return label(shape, width, height, Stage.FINAL_PAGE);
        }

        private Shape label(Shape shape, float width, float height, Stage stage) throws IOException {
            float ideal = 0;
            boolean horizontal = shape.horizontalLabel();
            float limit = horizontal ? width + shape.border().width() : Float.POSITIVE_INFINITY;
            if (horizontal && shape.manualLine()) return fitContent(shape.label(limit), height, stage);
            for (var block : shape.text().blocks()) {
                var p = (Paragraph) block;
                ideal = Math.max(ideal, text.measure(p, shape.width(), height).ideal());
            }
            if (ideal > 0) {
                var pad = shape.textInsets();
                float natural = ideal + .01f + pad.left() + pad.right();
                shape = shape.label(Math.min(natural, limit));
            }
            return horizontal ? fitContent(shape, height, stage) : shape;
        }

        private float boxWidth(TextBox box, float available, float height) throws IOException {
            float width = Math.max(1, available);
            return box.noWrap() ? idealWidth(box, width, height) : width;
        }

        private float idealWidth(TextBox box, float width, float height) throws IOException {
            for (var block : box.blocks()) {
                if (block instanceof Paragraph p) width = Math.max(width, text.forWriting(box.writing()).measure(p, width, height).ideal() + .01f);
            }
            return width;
        }

        TextBoxPlan prepare(Shape shape, float w, float h, float pageHeight) throws IOException {
            var box = shape.text();
            if (box.measureOnly()) return EMPTY;
            var pad = shape.textInsets();
            float span = w - pad.left() - pad.right();
            float space = Math.max(1, h - pad.top() - pad.bottom());
            if (box.warp() != null && box.degrees() == 0) {
                var warp = PdfWarp.layout(box, fonts, nearestDot(span), nearestDot(space));
                if (!warp.isEmpty()) return new TextBoxPlan(List.of(), 1, warp);
            }
            var original = measured.get(shape);
            float height = original == null ? pageHeight : original.height();
            var columns = box.columns();
            float width = columns.width(boxWidth(box, span, height));
            // 落页后刚测过的自由框已使用本页域值，保留原行供 PageContent 合成。
            // 试排残留的请求、内栏变化或变形回退仍需按实际宽度重排。
            boolean reuse = original != null && Math.abs(original.width() - width) < .001f
                    && (original.stage() == Stage.FINAL_PAGE
                    || original.uses().isEmpty() && original.lines().stream().allMatch(line -> line.box().requests().isEmpty()));
            var lines = reuse ? original.lines() : flow.boxBands(box, width, height, null);
            int end = lines.size() - box.trailingBlanks();
            if (lines.isEmpty()) return EMPTY;
            if (columns.count() == 1) return new TextBoxPlan(List.of(column(shape, 0, w, h, lines, end)), 1, List.of());
            if (end <= 0) return EMPTY;
            var rows = lines.subList(0, Math.min(end, lines.size()));
            float room = columns.fit() ? fittedHeight(rows, columns.count(), space) : space;
            var result = new ArrayList<Column>();
            // rtlCol 仅反转栏位，不能改变段落方向或编号顺序。
            int first = 0;
            for (int i = 0; i < columns.count() && first < rows.size(); i++) {
                int next = i + 1 == columns.count() ? rows.size() : Math.max(first + 1, columnEnd(rows, first, room));
                int index = columns.rtl() ? columns.count() - 1 - i : i;
                result.add(column(shape, index * (width + columns.gap()), width + pad.left() + pad.right(),
                        room + pad.top() + pad.bottom(), rows.subList(first, next), next - first));
                first = next;
            }
            return new TextBoxPlan(List.copyOf(result), space / room, List.of());
        }
    }

    private static final TextBoxPlan EMPTY = new TextBoxPlan(List.of(), 1, List.of());

    // 用与 PdfLayout.stack 相同的段间距计量，返回下一栏首行。超高的单行交给调用者缩放或裁剪。
    private static int columnEnd(List<Band> lines, int start, float space) {
        float used = 0, gap = 0;
        for (int i = start; i < lines.size(); i++) {
            var band = lines.get(i);
            used += band.gapAfter(gap) + band.box().height();
            if (used > space + .01f) return i;
            gap = band.after();
        }
        return lines.size();
    }

    private static float fittedHeight(List<Band> lines, int count, float space) {
        float low = space, high = 0;
        for (var line : lines) high += line.before() + line.box().height() + line.after();
        float trial = space;
        for (int i = 0; i < 24 && high > low; i++) {
            int end = 0;
            for (int col = 0; col < count && end < lines.size(); col++) end = columnEnd(lines, end, trial);
            if (end == lines.size()) high = trial;
            else low = trial;
            if (high - low <= .01f) break;
            trial = (high + low) / 2;
        }
        return Math.max(high, space);
    }

    private static Column column(Shape shape, float x, float w, float h, List<Band> lines, int end) {
        var text = shape.text();
        var pad = shape.textInsets();
        float space = Math.max(1, h - pad.top() - pad.bottom());
        var content = PdfLayout.stack(lines);
        // 居中和底部对齐按整段高度定位。只有判断字形是否截断时，才扣除段后距和行距留白。
        float block = 0, ink = 0;
        if (end > 0) {
            var last = lines.get(end - 1);
            block = (end == lines.size() ? content : PdfLayout.stack(lines.subList(0, end))).height();
            ink = block - last.after() - last.box().leadingBelow();
        }
        float dy = switch (text.align()) {
            // 放得下末尾空段时它也参与居中，放不下时优先保留正文。
            case "ctr" -> (space - (content.height() <= space ? content.height() : block)) / 2;
            case "b" -> space - content.height();
            default -> 0;
        };
        // 独立文字矩形可比形状小，居中的多行文字允许向其上下两侧等量伸出。
        float offset = pad.top() + (text.positioned() ? dy : Math.max(0, dy));
        // 和 textInsets 使用同一排版轴。换轴后的文字高度沿原图形的宽度计算，中心不动。
        float edge = shape.swapTextAxes() ? (h - w) / 2 : 0;
        boolean overflow = text.positioned() ? offset < edge - 1 || offset + ink > h - edge + 1 : ink > space + 1;
        return new Column(x, w, h, space, offset, content, overflow);
    }
}

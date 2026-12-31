package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.Painter;
import org.docplum.docx.internal.model.Chart;
import org.docplum.docx.internal.model.FormControl;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.section.Paper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** 定稿发生在页号、标题和书签确定后，开启 PDF 内容流之前。相同表头在不同页有各自的结果。 */
final class PageContent {
    sealed interface Request permits Line, Graphic, Widget, TableHeading {}

    // 跨页表格只有首行真正落页后才能给页边的 STYLEREF 定位，试排时不分配页号。
    record TableHeading(Paragraph source) implements Request {}

    record Widget(FormControl field, float width, float height) implements Request {}

    @FunctionalInterface interface Composer {
        Box compose(Function<Field, String> labels) throws IOException;
    }

    record Line(List<PageFields.Use> uses, Composer composer, Box fixed) implements Request, Painter {
        Box compose(Function<Field, String> labels) throws IOException {
            return fixed == null ? composer.compose(labels) : fixed;
        }

        @Override public void draw(PdfCanvas canvas, float x, float top) throws IOException {
            canvas.content.lines.get(this).draw(canvas, x, top);
        }
    }

    record Graphic(Drawing source, float scale, float columnWidth, PageInputs.Facing side) implements Request {}

    static List<Request> drawing(Drawing drawing, float columnWidth) {
        return needsLayout(drawing) ? List.of(new Graphic(drawing, 1, columnWidth, null)) : List.of();
    }

    static List<Request> cellDrawing(Drawing drawing, float columnWidth) {
        var side = PageInputs.Facing.of(drawing);
        return side == null ? drawing(drawing, columnWidth) : List.of(new Graphic(drawing, 1, columnWidth, side));
    }

    static void add(List<Request> requests, Drawing drawing, float scale) {
        if (needsLayout(drawing)) requests.add(new Graphic(drawing, scale, 0, null));
    }

    private static boolean needsLayout(Drawing drawing) {
        return drawing instanceof Shape s && s.text() != null || drawing instanceof Group || drawing instanceof Chart;
    }

    // 组内子对象使用的局部比例。锁定画布由外层一次缩放，文字仍按原始子坐标排列。
    record Scale(float x, float y) {
        static Scale of(Group group, float w, float h) {
            return new Scale(group.width() > 0 ? w / group.width() : 1, group.height() > 0 ? h / group.height() : 1);
        }
    }

    private record Frame(float width, float height, TextBoxPlan plan) {}

    private final Map<Line, Box> lines = new IdentityHashMap<>();
    private final Map<Shape, Shape> labels = new IdentityHashMap<>();
    private final Map<Shape, List<Frame>> frames = new IdentityHashMap<>();

    private final Map<Widget, FormLayout> widgets = new IdentityHashMap<>();
    private final PdfChart.Layout charts;
    private final PdfFonts fonts;

    PageContent(PdfChart.Layout charts, PdfFonts fonts) {
        this.charts = charts;
        this.fonts = fonts;
    }

    // 控件注释必须位于可见的纸面上。仅当变换或裁剪改变了实际可用尺寸时重新适配外观。
    FormLayout widget(Widget source, float width, float height) throws IOException {
        if (Math.abs(width - source.width()) < .001f && Math.abs(height - source.height()) < .001f)
            return widgets.get(source);
        return FormLayout.prepare(fonts, source.field(), width, height);
    }

    PdfChart chart(Chart source) { return charts.get(source); }

    Drawing resolved(Drawing source) {
        return source instanceof Shape shape ? labels.getOrDefault(shape, shape) : source;
    }

    TextBoxPlan frame(Shape source, float width, float height) {
        for (var frame : frames.get(source)) {
            if (frame.width() == width && frame.height() == height) return frame.plan();
        }
        throw new IllegalStateException("文本框绘制尺寸与排版结果不一致");
    }

    final class Builder {
        private final TextBoxPlan.Layout layout;
        private final Paper paper;
        private final Function<Field, String> resolve;
        private final Set<String> warnings;

        Builder(TextBoxPlan.Layout layout, Paper paper, Function<Field, String> resolve, Set<String> warnings) {
            this.layout = layout;
            this.paper = paper;
            this.resolve = resolve;
            this.warnings = warnings;
        }

        void prepare(Box box) throws IOException {
            for (var request : box.requests()) {
                if (request instanceof TableHeading) continue; // 已由页索引消费，无单独绘制任务。
                if (request instanceof Line line) {
                    if (lines.containsKey(line)) continue;
                    var result = line.compose(resolve);
                    lines.put(line, result);
                    prepare(result);
                } else if (request instanceof Widget widget) {
                    if (widgets.containsKey(widget)) continue;
                    widgets.put(widget, FormLayout.prepare(fonts, widget.field(), widget.width(), widget.height()));
                } else if (request instanceof Graphic graphic) {
                    Drawing drawing = graphic.source();
                    // 格内直接属于行的对象未经过段落 fit，仍使用所在格的限宽。
                    if (drawing instanceof Shape s && s.anchor() != null && s.anchor().wrap() == null
                            && s.labelSizing() != Shape.Label.NONE) {
                        if (labels.containsKey(s)) continue;
                        float width = graphic.columnWidth() > 0 ? graphic.columnWidth() : paper.textWidth();
                        var label = layout.finalLabel(s, width, paper.height());
                        labels.put(s, label);
                        drawing = label;
                    }
                    prepare(drawing, drawing.width() * graphic.scale(), drawing.height() * graphic.scale());
                } else {
                    throw new IllegalStateException(request.getClass().getName());
                }
            }
        }

        private void prepare(Drawing drawing, float w, float h) throws IOException {
            if (drawing instanceof Group group) {
                var scale = group.scaled() ? new Scale(1, 1) : Scale.of(group, w, h);
                for (var item : group.children()) {
                    var child = item.drawing();
                    prepare(child, child.width() * scale.x(), child.height() * scale.y());
                }
            } else if (drawing instanceof Chart chart) {
                charts.prepare(chart);
            } else if (drawing instanceof Shape shape && shape.text() != null) {
                var sizes = frames.computeIfAbsent(shape, k -> new ArrayList<>());
                for (var frame : sizes) if (frame.width() == w && frame.height() == h) return;
                var plan = layout.prepare(shape, w, h, paper.height());
                sizes.add(new Frame(w, h, plan));
                for (var column : plan.columns()) {
                    if (column.overflow()) warnings.add("文本框内容超过框内可用高度");
                    prepare(column.content());
                }
            }
        }
    }
}

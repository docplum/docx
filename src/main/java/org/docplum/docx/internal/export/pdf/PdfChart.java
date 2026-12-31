package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.model.Chart;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.text.TextStyle;

import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.util.Matrix;

import java.awt.Color;
import java.io.IOException;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/** 图表在自身坐标系中定稿，同一原图可在多页上按不同比例绘制。 */
final class PdfChart {
    private record Key(String value, TextStyle style) {}

    // 仅在排一张图时保留试量结果。布局完成后丢弃未选中的候选断点。
    private static final class Labels implements Chart.Metrics {
        private final PdfText text;
        private final Map<Key, PdfText.Run> measured = new HashMap<>();

        Labels(PdfText text) { this.text = text; }

        PdfText.Run line(String value, TextStyle style) throws IOException {
            var key = new Key(value, style);
            var run = measured.get(key);
            if (run == null) {
                run = text.line(value, style);
                measured.put(key, run);
            }
            return run;
        }

        @Override public float width(String value, TextStyle style) throws IOException {
            return line(value, style).width();
        }

        @Override public float pitch(String value, TextStyle style) throws IOException {
            float above = 0, below = 0;
            for (var placed : line(value, style).glyphs()) {
                var face = placed.atom().glyph();
                above = Math.max(above, face.ascent());
                below = Math.max(below, face.descent());
            }
            return above + below > 0 ? style.size() * (above + below) : Chart.Metrics.super.pitch(value, style);
        }
    }

    static final class Layout {
        private final PdfText text;
        private final Set<String> warnings;
        private final Map<Chart, PdfChart> charts = new IdentityHashMap<>();

        Layout(PdfText text, Set<String> warnings) {
            this.text = text;
            this.warnings = warnings;
        }

        void prepare(Chart source) throws IOException {
            if (charts.containsKey(source)) return;
            var labels = new Labels(text);
            var resolved = source.layout(labels);
            if (resolved.marks().isEmpty()) {
                warnings.add("图表按实际字宽排版后绘图区不足，已保留文档预览布局");
                resolved = source;
            }
            if (resolved.hasAbbreviatedLabels()) warnings.add("PDF 中斜排分类名已用省略号截短，复制时只保留可见部分");
            charts.put(source, new PdfChart(resolved, labels));
        }

        PdfChart get(Chart chart) {
            var result = charts.get(chart);
            if (result == null) throw new IllegalStateException("绘制的图表未随所属行定稿");
            return result;
        }
    }

    private record Caption(PdfText.Run run, Matrix origin) {}
    private final Chart chart;
    private final Map<Chart.Label, Caption> captions = new IdentityHashMap<>();

    private PdfChart(Chart chart, Labels labels) throws IOException {
        this.chart = chart;
        for (var mark : chart.marks()) {
            if (!(mark instanceof Chart.Label label)) continue;
            var run = labels.line(label.text(), label.style());
            var origin = new Matrix();
            origin.translate(label.x(), label.y());
            origin.rotate(Math.toRadians(label.angle()));
            origin.scale(label.scale(run.width()), -1);
            origin.translate(label.offset(run.width()), 0);
            captions.put(label, new Caption(run, origin));
        }
    }

    void draw(PdfCanvas canvas, PDPageContentStream out, PdfCanvas.Resources resources,
              float x, float y, float w, float h)
            throws IOException {
        out.saveGraphicsState();
        out.addRect(x, y, w, h);
        out.clip();
        var placement = new Matrix(w / chart.width(), 0, 0, -h / chart.height(), x, y + h);
        out.transform(placement);
        out.setLineJoinStyle(1);
        out.setLineCapStyle(1);
        var marks = new Model.VectorMark.Visitor<IOException>() {
            @Override public void visit(Chart.Label label) throws IOException {
                var caption = captions.get(label);
                PdfLabel.draw(out, resources, caption.run(), caption.origin(), color(label.style().color()), false);
            }

            @Override public void visit(Chart.Panel panel) throws IOException {
                panel(out, resources, panel);
            }

            @Override public void visit(Model.PatternLayer pattern) throws IOException {
                pattern.accept(canvas, placement.createAffineTransform());
            }

            @Override public void visit(Model.Figure shape) throws IOException {
                PdfShapes.vector(out, shape);
            }

            private void clip(Chart.Clipped layer) throws IOException {
                out.saveGraphicsState();
                PdfShapes.append(out, layer.clip().getPathIterator(null));
                out.clip();
            }

            @Override public void visit(Chart.PictureFill picture) throws IOException {
                clip(picture);
                PdfShapes.alpha(out, picture.opacity(), 1);
                resources.bitmap(out, picture.image(), picture.clip().getBounds2D());
                out.restoreGraphicsState();
            }

            @Override public void visit(Chart.ClippedFigure path) throws IOException {
                clip(path);
                visit(path.figure());
                out.restoreGraphicsState();
            }
        };
        for (var mark : chart.marks()) mark.accept(marks);
        out.restoreGraphicsState();
    }

    private static void panel(PDPageContentStream out, PdfCanvas.Resources resources, Chart.Panel panel)
            throws IOException {
        out.saveGraphicsState();
        // 复用形状的渐变和阴影。图表局部坐标向下，PDF 渐变的纵轴向上。
        float w = panel.width(), h = panel.height();
        out.transform(new Matrix(1, 0, 0, -1, panel.x(), panel.y() + h));
        if (panel.shadow() != null) PdfShapes.boxShadow(out, panel.shadow().fromOpacity(panel.opacity()), 0, 0, w, h);
        PdfShapes.alpha(out, panel.opacity(), 1);
        out.addRect(0, 0, w, h);
        if (panel.gradient() != null) {
            out.clip();
            PdfShapes.gradient(resources.document, out, panel.gradient(), 0, 0, w, h);
        } else {
            out.setNonStrokingColor(color(panel.color()));
            out.fill();
        }
        out.restoreGraphicsState();
    }

    private static Color color(String value) { return new Color(Integer.parseInt(value, 16)); }
}

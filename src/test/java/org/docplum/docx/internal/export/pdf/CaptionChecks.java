package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.metafile.MetafileChecks;
import org.docplum.docx.internal.model.EmfText;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.ooxml.styles.FontTable;
import org.docplum.docx.internal.typography.font.FontIndex;

import org.apache.pdfbox.pdmodel.PDDocument;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

import static org.docplum.docx.checks.Assertions.require;

/** 随主回归运行的包内检查。 */
public final class CaptionChecks {
    private CaptionChecks() {}

    public static void labels(Model.Media image, Path[] fonts, ByteBuffer record) throws IOException {
        var letter = (EmfText) Lists.last(image.layers());
        try (var scratch = new PDDocument();
             var output = new PdfFonts(scratch, FontTable.read(null).with("DPBox", "Calibri"))) {
            output.load(FontIndex.supplied(fonts, null));
            var face = output.glyph('X', letter.style()).source();
            float unit = letter.style().size() / 12;
            float expected = unit * (2 + 12f * face.getHorizontalHeader().getAscender() / face.getUnitsPerEm());
            var lines = new java.util.ArrayList<EmfText.Run>();
            letter.draw(new PdfCaptionMetrics(output), lines::add, ignored -> { throw new AssertionError("完整图例应保留文字"); });
            require(lines.size() == 1 && Math.abs(Lists.first(lines).baseline() - expected) < .01f
                            && expected < ((Model.Figure) Lists.first(image.layers())).path().getBounds2D().getY(),
                    "EMF+ 图例应以实际替代字体的升部定位在横线上方");
            // 普通 EMR_EXTTEXTOUTW 的行顶也应按输出字体换算，显式基线保持原位。
            for (int align : new int[]{0, 24}) {
                var run = MetafileChecks.caption(record, align);
                lines.clear();
                run.draw(new PdfCaptionMetrics(output), lines::add, ignored -> { throw new AssertionError("未裁剪的图例应保留文字"); });
                var selected = output.glyph('X', run.style()).source();
                float y = 75 * 1.5f;
                if (align == 0) y += 36f * selected.getHorizontalHeader().getAscender() / selected.getUnitsPerEm();
                require(lines.size() == 1 && Lists.first(lines).value().equals("XXXX")
                                && Math.abs(Lists.first(lines).baseline() - y) < .01f,
                        "EMF 图例未按实际字体区分行顶和基线 " + align);
            }
            // 大写 X 没有下伸笔画。横线贴在基线下方仍能完整显示，切到字身时只能画可见部分。
            float size = letter.style().size();
            for (float bottom : new float[]{.08f, -.3f}) {
                var clip = new java.awt.geom.Rectangle2D.Float(0, -size, size * 2, size * (1 + bottom));
                var edge = new EmfText("X", letter.style(), 1, size / 2, 0, false, 0, clip, null, 0);
                var clipped = new java.util.ArrayList<Model.Figure>();
                lines.clear();
                edge.draw(new PdfCaptionMetrics(output), lines::add, clipped::add);
                if (bottom > 0) {
                    require(clipped.isEmpty() && lines.size() == 1 && Lists.first(lines).value().equals("X"),
                            "只裁到字格留白时应保留可复制的 PDF 文字");
                } else {
                    require(lines.isEmpty() && clipped.size() == 1
                                    && Lists.first(clipped).path().getBounds2D().getMaxY() <= clip.getMaxY() + .001,
                            "裁到笔画时不应输出完整文字");
                }
            }
            // 源图明示步进的数值标签，右边裁掉一位后不能留下另一个可复制的数值。
            for (boolean cut : new boolean[]{false, true}) {
                var clip = new java.awt.geom.Rectangle2D.Float(0, -size, (cut ? 1.6f : 3) * size, 2 * size);
                var labelRun = new EmfText("5000", letter.style(), 1, 0, 0, false, 0, clip, null, 2.1f * size);
                var clipped = new java.util.ArrayList<Model.Figure>();
                lines.clear();
                labelRun.draw(new PdfCaptionMetrics(output), lines::add, clipped::add);
                if (cut) {
                    require(lines.isEmpty() && !clipped.isEmpty()
                                    && clipped.stream().allMatch(p -> p.path().getBounds2D().getMaxX() <= clip.getMaxX() + .001),
                            "图表数值被原图横向截断后，只保留可见笔画");
                } else {
                    require(lines.size() == 1 && Lists.first(lines).value().equals("5000") && clipped.isEmpty(),
                            "完整的图表数值要能正确复制");
                }
            }
        }
    }
}

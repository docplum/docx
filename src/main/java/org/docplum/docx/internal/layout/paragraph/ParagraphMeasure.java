package org.docplum.docx.internal.layout.paragraph;

import org.docplum.docx.internal.model.Paragraph;

import java.io.IOException;

/** 段落在给定区域内的最小宽度、理想宽度与最宽不可分项。 */
@FunctionalInterface
public interface ParagraphMeasure {
    enum Context { BODY, CELL, CELL_END }

    record Widths(float minimum, float ideal, float widestAtom) {}

    Widths measure(Paragraph paragraph, float available, float height, Context context) throws IOException;
}

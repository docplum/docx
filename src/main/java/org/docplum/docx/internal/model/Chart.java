package org.docplum.docx.internal.model;

import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.Model.Shadow;
import org.docplum.docx.internal.model.Model.VectorMark;
import org.docplum.docx.internal.model.drawing.Anchor;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.model.text.TextStyle;

import java.io.IOException;
import java.util.List;

/** 图形和文字共用一个以磅为单位、左上角为原点的坐标系。 */
public record Chart(float width, float height, Anchor anchor, Insets effect, String link, Label title,
                    List<VectorMark> marks, Layout layout) implements Drawing {
    @Override public <E extends Exception> void accept(Drawing.Visitor<E> visitor) throws E { visitor.visit(this); }

    @FunctionalInterface
    public interface Metrics {
        float width(String value, TextStyle style) throws IOException;
        default float pitch(String value, TextStyle style) throws IOException { return style.size() * 1.2f; }
    }

    @FunctionalInterface
    public interface Layout {
        Chart resolve(Metrics metrics) throws IOException;
    }

    public Chart layout(Metrics metrics) throws IOException {
        return layout == null ? this : layout.resolve(metrics);
    }

    public boolean hasAbbreviatedLabels() {
        return marks.stream().anyMatch(mark -> mark instanceof Label label && label.abbreviated());
    }

    public enum Align { START, MIDDLE, END }

    /** 裁剪只作用于当前图元，后续标记和文字保留自己的边界。 */
    public sealed interface Clipped extends VectorMark permits PictureFill, ClippedFigure {
        java.awt.Shape clip();
    }

    public record PictureFill(java.awt.Shape clip, Media image, float opacity) implements Clipped {
        @Override public <E extends Exception> void accept(VectorMark.Visitor<E> visitor) throws E { visitor.visit(this); }
    }
    public record ClippedFigure(java.awt.Shape clip, Model.Figure figure) implements Clipped {
        @Override public <E extends Exception> void accept(VectorMark.Visitor<E> visitor) throws E { visitor.visit(this); }
    }

    public record Panel(float x, float y, float width, float height, String color, float opacity,
                        Gradient gradient, Shadow shadow) implements VectorMark {
        @Override public <E extends Exception> void accept(VectorMark.Visitor<E> visitor) throws E { visitor.visit(this); }
    }

    public record Label(String text, float x, float y, TextStyle style, Align align, float angle,
                        float maxWidth, String original) implements VectorMark {
        @Override public <E extends Exception> void accept(VectorMark.Visitor<E> visitor) throws E { visitor.visit(this); }

        public Label(String text, float x, float y, TextStyle style, Align align, float angle, float maxWidth) {
            this(text, x, y, style, align, angle, maxWidth, text);
        }

        public boolean abbreviated() { return !text.equals(original); }

        public float offset(float width) {
            return switch (align) { case START -> 0; case MIDDLE -> -width / 2; case END -> -width; };
        }

        public float scale(float width) {
            return maxWidth > 0 && width > maxWidth ? maxWidth / width : 1;
        }
    }
}

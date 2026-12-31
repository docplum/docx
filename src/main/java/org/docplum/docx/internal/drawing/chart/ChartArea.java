package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;

import java.util.ArrayList;
import java.util.List;

/** 图幅左上角为原点，单位为磅。横向比例从左向右，纵向比例从下向上。 */
record ChartArea(float left, float top, float right, float bottom) {
    float width() { return right - left; }
    float height() { return bottom - top; }
    float x(float fraction) { return left + width() * fraction; }
    float y(float fraction) { return bottom - height() * fraction; }

    /** 面积图在图面坐标下截取，三维曲面在投影前按数值划分色带。 */
    interface Vertex<T> {
        double value();
        T at(T end, double level);
    }

    static <T extends Vertex<T>> List<T> band(List<T> points, double low, double high) {
        return clip(clip(points, low, true), high, false);
    }

    private static <T extends Vertex<T>> List<T> clip(List<T> points, double level, boolean lower) {
        if (points.isEmpty()) return points;
        var result = new ArrayList<T>();
        var a = Lists.last(points);
        boolean inside = lower ? a.value() >= level : a.value() <= level;
        for (var b : points) {
            boolean accepted = lower ? b.value() >= level : b.value() <= level;
            if (inside != accepted) result.add(a.at(b, level));
            if (accepted) result.add(b);
            a = b;
            inside = accepted;
        }
        return result;
    }

    /** 标签、数据表和三维纵深结算后的坐标。散点图按横轴数值取点，其余图按分类取点。 */
    record Axes(ChartArea area, ChartAxis values, ChartAxis xs, CategoryAxis categories, Chart3D.Depth depth) {
        float category(int index) { return categories.center(area, index); }
        float baseline() { return value(categories.crossing); }
        float value(double v) {
            float fraction = values.fraction(v);
            return categories.horizontal ? area.x(fraction) : area.y(fraction);
        }

        float slot() {
            return (categories.horizontal ? area.height() : area.width()) / categories.names.size();
        }
    }
}

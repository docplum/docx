package org.docplum.docx.internal;

/** 排版和绘图使用同一套闭区间和向上取整语义。 */
public final class Numbers {
    private Numbers() {}

    public static int clamp(long value, int min, int max) {
        if (min > max) throw new IllegalArgumentException(min + " > " + max);
        // 先限幅再收窄。长路径的分段数等中间量可能超出 int。
        return (int) Math.max(min, Math.min(value, max));
    }

    public static float clamp(float value, float min, float max) {
        if (Float.isNaN(min)) throw new IllegalArgumentException("min is NaN");
        if (Float.isNaN(max)) throw new IllegalArgumentException("max is NaN");
        if (Float.compare(min, max) > 0) throw new IllegalArgumentException(min + " > " + max);
        return Math.max(min, Math.min(value, max));
    }

    public static double clamp(double value, double min, double max) {
        if (Double.isNaN(min)) throw new IllegalArgumentException("min is NaN");
        if (Double.isNaN(max)) throw new IllegalArgumentException("max is NaN");
        if (Double.compare(min, max) > 0) throw new IllegalArgumentException(min + " > " + max);
        return Math.max(min, Math.min(value, max));
    }

    public static int ceilDiv(int dividend, int divisor) {
        // 先扩位，Integer.MIN_VALUE 也能取相反数。
        return (int) -Math.floorDiv(-(long) dividend, divisor);
    }
}

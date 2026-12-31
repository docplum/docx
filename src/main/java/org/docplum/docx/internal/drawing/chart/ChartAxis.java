package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.drawing.chart.ChartData.numeric;
import static org.docplum.docx.internal.ooxml.Xml.attr;
import static org.docplum.docx.internal.ooxml.Xml.child;
import static org.docplum.docx.internal.ooxml.Xml.or;
import static org.docplum.docx.internal.ooxml.Xml.val;

/** 数值、刻度和分带使用同一原始值域。仅在映射到画面时应用对数和反向。 */
record ChartAxis(double low, double high, double step, ChartNumbers format, boolean reverse, Display display,
                 Domain domain, List<Double> powers) {
    record Domain(double base) {
        static final Domain LINEAR = new Domain(0);

        static Domain read(Element axis) {
            double base = numeric(val(child(child(axis, "scaling"), "logBase")), 0);
            return base >= 2 && base <= 1000 ? new Domain(base) : LINEAR;
        }

        boolean log() { return base > 0; }
        boolean accepts(double value) { return !log() || value > 0; }

        private double exponent(double value) {
            double e = Math.log(value) / Math.log(base);
            // 对数的浮点误差不能给 1000 这样的整数幂多添或少算一级。
            return Math.abs(e - Math.rint(e)) <= 4 * Math.ulp(e) ? Math.rint(e) : e;
        }

        private ChartAxis logarithmic(double a, double b, double min, double max, ChartNumbers format,
                                      boolean reverse, Display display, int capacity) {
            boolean fixedLow = a > 0, fixedHigh = b > 0;
            if (!fixedLow) a = min > 0 && Double.isFinite(min)
                    ? Math.max(Double.MIN_VALUE, Math.pow(base, Math.floor(exponent(min)))) : 1;
            if (!fixedHigh) b = max > 0 && Double.isFinite(max)
                    ? Math.min(Double.MAX_VALUE, Math.pow(base, Math.ceil(exponent(max)))) : base;
            if (!(b > a)) {
                if (fixedHigh && !fixedLow || a == Double.MAX_VALUE) a = Math.max(Double.MIN_VALUE, b / base);
                if (!(b > a)) b = Math.min(Double.MAX_VALUE, a * base);
            }
            int start = (int) Math.floor(exponent(a)) + 1;
            int end = (int) Math.ceil(exponent(b));
            int limit = capacity > 0 ? Math.min(100, capacity) : 100;
            int stride = Math.max(1, Numbers.ceilDiv(end - start + 1, limit));
            var ticks = new ArrayList<Double>();
            ticks.add(a);
            for (int i = start; i < end; i += stride) {
                double value = Math.pow(base, i);
                if (value > Lists.last(ticks) && value < b) ticks.add(value);
            }
            ticks.add(b);
            return new ChartAxis(a, b, 0, format, reverse, display, this, List.copyOf(ticks));
        }
    }

    private ChartAxis(double low, double high, double step, ChartNumbers format, boolean reverse, Display display) {
        this(low, high, step, format, reverse, display, Domain.LINEAR, List.of());
    }

    // 显示单位只影响刻度和数据标签。系列缓存、数据表和绘图坐标仍使用原值。
    record Display(double divisor, String caption) {
        static final Display RAW = new Display(1, "");

        static Display read(Element axis) {
            var units = child(axis, "dispUnits");
            if (units == null) return RAW;
            String name = val(child(units, "builtInUnit"));
            double divisor = switch (name) {
                case "hundreds" -> 1e2;
                case "thousands" -> 1e3;
                case "tenThousands" -> 1e4;
                case "hundredThousands" -> 1e5;
                case "millions" -> 1e6;
                case "tenMillions" -> 1e7;
                case "hundredMillions" -> 1e8;
                case "billions" -> 1e9;
                case "trillions" -> 1e12;
                default -> numeric(val(child(units, "custUnit")), 0);
            };
            String caption = ChartData.richCaption(child(child(units, "dispUnitsLbl"), "tx"));
            return divisor > 0 ? new Display(divisor, caption) : RAW;
        }
    }

    static ChartAxis scale(Element axis, double min, double max, boolean percent) {
        return scale(axis, min, max, percent, 0, Display.RAW, Domain.read(axis));
    }

    static ChartAxis scale(Element axis, double min, double max, boolean percent, int radarCapacity, Display display,
                           Domain domain) {
        return scale(axis, min, max, percent, radarCapacity, display, domain, 0);
    }

    static ChartAxis scale(Element axis, double min, double max, boolean percent, int radarCapacity, Display display,
                           Domain domain, int columnCapacity) {
        var limits = child(axis, "scaling");
        var extended = child(axis, "valScaling");
        var start = attr(extended, "min");
        var end = attr(extended, "max");
        double a = numeric(or(val(child(limits, "min")), start), Double.NaN);
        double b = numeric(or(val(child(limits, "max")), end), Double.NaN);
        String code = or(attr(child(axis, "numFmt"), "formatCode"), percent ? "0%" : "General");
        boolean reverse = val(child(limits, "orientation")).equals("maxMin");
        if (domain.log()) return domain.logarithmic(a, b, min, max, ChartNumbers.parse(code), reverse, display, radarCapacity);
        if (percent) {
            min = min < 0 ? -1 : 0;
            max = max > 0 || min == 0 ? 1 : 0;
        } else if (!Double.isFinite(max - min) || max == 0 && min == 0) {
            min = 0;
            max = 1;
        }
        if (max > 0 && (min < max * .84 || min == max)) min = Math.min(min, 0);
        if (min < 0 && (max > min * .84 || min == max)) max = Math.max(max, 0);
        double span = max - min;
        if (extended != null && min > 0 && Double.isNaN(a)) min -= span / 2;
        double unit = numeric(or(val(child(axis, "majorUnit")), attr(extended, "majorUnit")), 0);
        // 单层三维柱的正值零基线只需补齐完整主刻度，不叠加二维图的远端余量。
        // 仅固定一端时，以它为原点推算另一端。两端明示则只选主刻度。
        if (columnCapacity > 0 && min == 0 && max > 0 && (Double.isNaN(a) || a >= 0)) {
            double first = Double.isNaN(a) ? 0 : a;
            double last = Double.isNaN(b) ? max : b;
            if (last > first) {
                if (!(unit > 0)) unit = nice((last - first) / columnCapacity);
                // 例如 (0.14 - 0.10) / 0.01 略大于 4，不能因此再进一个刻度。
                double steps = (last - first) / unit;
                if (steps > 0 && steps <= 100) {
                    double extent = Math.max(1, Math.ceil(steps - 4 * Math.ulp(steps))) * unit;
                    if (Double.isNaN(a)) a = Double.isNaN(b) ? 0 : b - extent;
                    if (Double.isNaN(b)) b = first + extent;
                }
            }
        }
        boolean automatic = extended == null && radarCapacity == 0 && !(unit > 0);
        if (!(unit > 0)) {
            double count = extended == null ? 7.5 : 9;
            if (radarCapacity > 0) count = Math.min(radarCapacity, count);
            unit = percent ? .2 : nice((max - min) / count);
        } else if (radarCapacity > 0) {
            // 雷达图显式指定主单位时，顶点可以恰好落在外圈。
            span = 0;
        }
        // Word 同号数据不含零时，先以原始跨度选主刻度，再向零点拓展半个跨度。
        // 远端仍只留 5%，不可在近端重复叠加。显式端点与指定主刻度保持原语义。
        if (Double.isNaN(a)) a = min == 0 || percent ? min
                : Math.floor((min - span * (automatic && min > 0 ? .5 : .05)) / unit) * unit;
        if (Double.isNaN(b)) b = max == 0 || percent ? max
                : Math.ceil((max + span * (automatic && max < 0 ? .5 : .05)) / unit) * unit;
        if (!(b > a) || !Double.isFinite(b - a)) return new ChartAxis(0, 1, .2, ChartNumbers.GENERAL, false, display);
        // 文件可指定极小的主刻度。范围超出可绘制密度时，回到自动刻度。
        if ((b - a) / unit > 100 || !Double.isFinite(unit) || unit <= 0) unit = nice((b - a) / 7.5);
        return new ChartAxis(a, b, unit, ChartNumbers.parse(code), reverse, display);
    }

    private static double nice(double value) {
        double power = Math.pow(10, Math.floor(Math.log10(value)));
        double multiple = value / power;
        double unit = power * (multiple > 5 ? 10 : multiple > 2 ? 5 : multiple > 1 ? 2 : 1);
        return unit > 0 && Double.isFinite(unit) ? unit : value > 0 ? value : 1;
    }

    ChartAxis linearGrid(double end, double spacing) {
        return domain.log() ? this : new ChartAxis(low, end, spacing, format, reverse, display);
    }

    // 轴端点参与数据定位，标签太密时只增大自动主刻度，不改变数值范围和柱长。
    ChartAxis fitLabels(float span, float labelExtent) {
        if (domain.log() || span <= 0 || labelExtent <= 0 || intervals() < 2) return this;
        // 与刻度定位一样在图面长度上比较。十进制端点相减的误差不应让刚好一行的刻度跳级。
        float pitch = span * (float) (step / (high - low));
        if (pitch >= labelExtent) return this;
        double needed = (high - low) * labelExtent / span;
        if (!Double.isFinite(needed)) return this;
        return linearGrid(high, Math.min(high - low, nice(needed)));
    }

    int bands() {
        return domain.log() ? intervals() : Math.max(1, (int) Math.ceil((high - low) / step - 1e-7));
    }

    int intervals() { return domain.log() ? powers.size() - 1 : (int) Math.floor((high - low) / step + 1e-7); }
    double tick(int n) { return domain.log() ? powers.get(n) : low + n * step; }

    // log1p 保留相邻正数的距离。跨度过大时用对数差，避免先除法得到无穷大。
    private static double logDistance(double a, double b) {
        return b - a < a ? Math.log1p((b - a) / a) : Math.log(b) - Math.log(a);
    }

    // 连线要用未截断的比例求交点。对数域以外的零基线仍从最小值起算。
    double project(double n) {
        double v;
        if (!domain.log()) v = (n - low) / (high - low);
        else if (n <= 0) v = 0;
        else v = (n < low ? -logDistance(n, low) : logDistance(low, n)) / logDistance(low, high);
        if (Double.isNaN(v)) v = 0;
        return reverse ? 1 - v : v;
    }

    static float bounded(double projection) { return (float) Numbers.clamp(projection, 0, 1); }

    float fraction(double n) { return bounded(project(n)); }

    String label(double n) {
        return format.tick(Math.abs(n) < step * 1e-9 ? 0 : n / display.divisor);
    }
}

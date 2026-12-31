package org.docplum.docx.internal.layout.table;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.table.Cell;
import org.docplum.docx.internal.model.table.Cell.MergeEdge;
import org.docplum.docx.internal.model.table.Row;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Word 的 sz 是线型参数。双线等复合边框占用的空间还包括其他笔画以及笔画间的空隙。 */
public final class BorderRules {
    private BorderRules() {}

    // VML 的 CT_Border 与段落边框有不同的枚举拼写。换算后共用笔画和间隙。
    public static Edge vml(String type, float size, String color) {
        String kind = switch (type) {
            case "dot" -> "dotted";
            case "dash" -> "dashed";
            case "dashDotDot" -> "dotDotDash";
            case "dashedSmall" -> "dashSmallGap";
            case "thinThickSmall", "thickThinSmall", "thinThickLarge", "thickThinLarge" -> type + "Gap";
            case "thinThick", "thickThin" -> type + "MediumGap";
            case "thickBetweenThin" -> "thinThickThinMediumGap";
            case "thickBetweenThinSmall" -> "thinThickThinSmallGap";
            case "thickBetweenThinLarge" -> "thinThickThinLargeGap";
            case "HTMLOutset" -> "outset";
            case "HTMLInset" -> "inset";
            case "hairline" -> "single";
            case "single", "thick", "double", "dotDash", "triple", "wave", "doubleWave", "dashDotStroked",
                    "threeDEmboss", "threeDEngrave" -> type;
            default -> "none";
        };
        return border(kind, size, color);
    }

    public static Edge border(String kind, float size, String color) {
        if (size <= 0 || "none".equals(kind) || "nil".equals(kind)) return new Edge(0, color);
        var bands = stripes(kind, size);
        float width = 0;
        for (float value : bands) width += value;
        return new Edge(width, color, true, kind, size);
    }

    // 从上到下、从左到右。偶数下标为笔画，奇数下标为间隔。
    public static float[] stripes(String kind, float w) {
        float half = w / 2;
        return switch (kind) {
            case "double" -> new float[]{w, w, w};
            case "triple" -> new float[]{w, w, w, w, w};
            case "thinThickSmallGap" -> new float[]{w, .75f, .75f};
            case "thickThinSmallGap" -> new float[]{.75f, .75f, w};
            case "thinThickThinSmallGap" -> new float[]{.75f, .75f, w, .75f, .75f};
            case "thinThickMediumGap" -> new float[]{w, half, half};
            case "thickThinMediumGap" -> new float[]{half, half, w};
            case "thinThickThinMediumGap" -> new float[]{half, half, w, half, half};
            case "thinThickLargeGap" -> new float[]{1.5f, w, .75f};
            case "thickThinLargeGap" -> new float[]{.75f, w, 1.5f};
            case "thinThickThinLargeGap" -> new float[]{.75f, w, 1.5f, w, .75f};
            case "wave" -> new float[]{w == 1.5f ? 3.75f : 3};
            case "doubleWave" -> new float[]{5.25f};
            case "dashDotStroked" -> new float[]{3};
            case "threeDEmboss", "threeDEngrave" -> {
                float side = w < 3 ? .75f : 1.5f;
                yield new float[]{side, 0, w, 0, side};
            }
            default -> new float[]{w};
        };
    }

    public static float[] dashes(Edge edge) {
        float w = edge.pen();
        return switch (edge.kind()) {
            case "dotted" -> new float[]{w, w};
            case "dashed" -> new float[]{4*w, 4*w};
            case "dashSmallGap" -> new float[]{4*w, w};
            case "dotDash" -> new float[]{7*w, 3*w, 3*w, 3*w};
            case "dotDotDash" -> new float[]{6*w, 2*w, 2*w, 2*w, 2*w, 2*w};
            default -> null;
        };
    }

    // Word 的表内斜线按一笔绘制，粗线加倍，双线合成总宽度。
    public static float diagonalWidth(Edge edge) {
        if (edge.width() == 0) return 0;
        return switch (edge.kind()) {
            case "thick" -> 2 * edge.pen();
            case "dotted", "dashed", "dotDash", "dotDotDash" -> .24f;
            default -> edge.width();
        };
    }

    public static float[] diagonalDashes(Edge edge) {
        return switch (edge.kind()) {
            case "dotted" -> new float[]{.72f, .72f};
            case "dashed" -> new float[]{4.32f, 1.44f};
            case "dotDash" -> new float[]{2.16f, 1.44f, .72f, 1.44f};
            case "dotDotDash" -> new float[]{2.16f, 1.44f, .72f, 1.44f, .72f, 1.44f};
            default -> dashes(edge);
        };
    }

    // 立体表框的亮边保留明示色，暗边各通道减半。自动色有独立的灰阶，不能由黑色推断。
    public static String bevel(String rgb, boolean automatic, boolean light) {
        if (automatic) return light ? "F0F0F0" : "A0A0A0";
        return light ? rgb : "%06X".formatted((Integer.parseInt(rgb, 16) & 0xfefefe) >> 1);
    }

    // MS-OI29500 §17.4.66。线型顺序还用于相同权重下的选择，点线和虚线权重恒为 1。
    private static final List<String> ORDER = List.of("single", "thick", "double", "dotted", "dashed",
            "dotDash", "dotDotDash", "triple", "thinThickSmallGap", "thickThinSmallGap",
            "thinThickThinSmallGap", "thinThickMediumGap", "thickThinMediumGap", "thinThickThinMediumGap",
            "thinThickLargeGap", "thickThinLargeGap", "thinThickThinLargeGap", "wave", "doubleWave",
            "dashSmallGap", "dashDotStroked", "threeDEmboss", "threeDEngrave", "outset", "inset");

    private static float weight(Edge edge, int order) {
        if (order == 3 || order == 4) return 1;
        return edge.pen() * 8 * (order >= 5 ? order + 3 : order + 1);
    }

    private static int brightness(Edge edge) {
        int rgb = Integer.parseInt(edge.color(), 16);
        int green = rgb >> 8 & 255;
        int value = (rgb & 255) + 2 * green;
        return ((value + (rgb >> 16)) << 18) | (value << 8) | green;
    }

    private static Edge winner(Edge a, Edge b) {
        if (a.width() == 0) return b;
        if (b.width() == 0 || a.equals(b)) return a;
        int x = Math.max(0, ORDER.indexOf(a.kind())), y = Math.max(0, ORDER.indexOf(b.kind()));
        int priority = Float.compare(weight(a, x), weight(b, y));
        if (priority != 0) return priority > 0 ? a : b;
        if (x != y) return x > y ? a : b;
        return brightness(a) <= brightness(b) ? a : b;
    }

    // 每个相交区间只产生一个 Part，两格在换页前后仍可各自画出同一条线。
    public record Part(int from, int to, Edge edge, boolean shared) {}
    public record Outline(List<Part> top, List<Part> right, List<Part> bottom, List<Part> left) {}

    private static final class Side {
        final int start, end;
        final Edge edge;
        final List<MergeEdge> continuation;
        final boolean left;
        final List<Part> parts = new ArrayList<>();

        Side(int start, int end, Edge edge) {
            this(start, end, edge, List.of(), false);
        }

        Side(int start, int end, Edge edge, List<MergeEdge> continuation, boolean left) {
            this.start = start;
            this.end = end;
            this.edge = edge;
            this.continuation = continuation;
            this.left = left;
        }

        Edge at(int row) {
            if (row == start || continuation.isEmpty()) return edge;
            var below = continuation.get(row - start - 1).next();
            return left ? below.left() : below.right();
        }

        Edge resolved(int row, Side other) {
            return other == null ? at(row) : winner(at(row), other.at(row));
        }

        void gap(int until) {
            int at = parts.isEmpty() ? start : Lists.last(parts).to();
            if (at < until) append(at, until, null);
        }

        // 合并只省略内部横线。纵边每行都可单独设置，连续同色同宽的段仍应一笔画完。
        void append(int from, int until, Side opposite) {
            boolean shared = opposite != null;
            boolean split = !continuation.isEmpty() || shared && !opposite.continuation.isEmpty();
            while (from < until) {
                var rule = resolved(from, opposite);
                int to = split ? from + 1 : until;
                while (to < until && rule.equals(resolved(to, opposite))) to++;
                var part = new Part(from, to, rule, shared);
                parts.add(part);
                if (shared) opposite.parts.add(part);
                from = to;
            }
        }
        List<Part> lines() {
            gap(end);
            return List.copyOf(parts);
        }
    }

    private record Frame(Side top, Side right, Side bottom, Side left) {
        Outline finish() {
            return new Outline(top.lines(), right.lines(), bottom.lines(), left.lines());
        }
    }

    private static final class Joint {
        final List<Side> before = new ArrayList<>(), after = new ArrayList<>();

        void resolve() {
            if (before.isEmpty() || after.isEmpty()) return;
            // 跨行单元格的下边到达同一行的次序未必与列号一致。
            before.sort(Comparator.comparingInt(s -> s.start));
            after.sort(Comparator.comparingInt(s -> s.start));
            int i = 0, j = 0;
            while (i < before.size() && j < after.size()) {
                var a = before.get(i);
                var b = after.get(j);
                int from = Math.max(a.start, b.start), to = Math.min(a.end, b.end);
                if (from < to) {
                    a.gap(from);
                    b.gap(from);
                    a.append(from, to, b);
                }
                if (a.end <= b.end) i++;
                if (b.end <= a.end) j++;
            }
        }
    }

    // 重复表头下面的第一行由分页决定。沿用正常行之间的逐段冲突规则，允许两边的合并列不同。
    public static Map<Cell, List<Part>> underHeader(List<Cell> above, Map<Cell, Edge> below) {
        var joint = new Joint();
        var sides = new IdentityHashMap<Cell, Side>();
        for (var cell : above) {
            joint.before.add(new Side(cell.column(), cell.column() + cell.columns(), cell.borders().bottom()));
        }
        below.forEach((cell, top) -> {
            var side = new Side(cell.column(), cell.column() + cell.columns(), top);
            joint.after.add(side);
            sides.put(cell, side);
        });
        joint.resolve();
        var result = new IdentityHashMap<Cell, List<Part>>();
        sides.forEach((cell, side) -> result.put(cell, side.lines()));
        return result;
    }

    // 每次导出独立持有。边线依赖原表的格身份和相邻关系，与落页、列宽无关。
    // 解析域后重建的表即使值相同，也必须按新格重新求交。续页表头的共边另按实际首行求交。
    public static final class Outlines {
        private final Map<Table, Map<Cell, Outline>> tables = new IdentityHashMap<>();

        public Map<Cell, Outline> of(Table table) {
            return tables.computeIfAbsent(table, t -> outlines(t.rows(), t.outer() != null));
        }
    }

    // 按行列边界扫描，避免将大跨度合并单元格展开成二维矩阵。测量始终使用各格原有的边框尺寸。
    private static Map<Cell, Outline> outlines(List<Row> rows, boolean separate) {
        var frames = new IdentityHashMap<Cell, Frame>();
        var horizontal = new HashMap<Integer, Joint>();
        var vertical = new HashMap<Integer, Joint>();
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            for (var cell : row.cells()) {
                var e = cell.borders();
                int x = cell.column(), end = x + cell.columns(), bottom = i + cell.rows();
                var frame = new Frame(new Side(x, end, e.top()), new Side(i, bottom, e.right(), cell.mergeEdges(), false),
                        new Side(x, end, e.bottom()), new Side(i, bottom, e.left(), cell.mergeEdges(), true));
                frames.put(cell, frame);
                if (separate) continue;
                if (i > 0 && rows.get(i - 1).alignment().equals(row.alignment())) {
                    horizontal.computeIfAbsent(i, k -> new Joint()).after.add(frame.top());
                }
                if (bottom < rows.size() && rows.get(bottom).alignment().equals(row.alignment())) {
                    horizontal.computeIfAbsent(bottom, k -> new Joint()).before.add(frame.bottom());
                }
                vertical.computeIfAbsent(x, k -> new Joint()).after.add(frame.left());
                vertical.computeIfAbsent(end, k -> new Joint()).before.add(frame.right());
            }
        }
        horizontal.values().forEach(Joint::resolve);
        vertical.values().forEach(Joint::resolve);
        var result = new IdentityHashMap<Cell, Outline>();
        frames.forEach((cell, frame) -> result.put(cell, frame.finish()));
        return java.util.Collections.unmodifiableMap(result);
    }
}

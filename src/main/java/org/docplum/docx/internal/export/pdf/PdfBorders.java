package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.layout.pagination.PageOrnament;
import org.docplum.docx.internal.layout.table.BorderRules;
import org.docplum.docx.internal.model.Model.Border;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.PageBorders;

import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.util.Matrix;

import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import static org.docplum.docx.internal.model.PageUnits.nearestDot;

/** 页面、段落和表格共用的边线绘制。坐标以页面左上为原点，位置取整条复合边线的中心。 */
final class PdfBorders {
    private PdfBorders() {}

    @FunctionalInterface
    interface Stroke {
        void draw(float x1, float y1, float x2, float y2, Edge edge) throws IOException;
    }

    // 本机 Word 的页面边线按 300 dpi 量化。纸边间隔和线宽向下取整，正文侧的坐标取最近点。
    private static float floor(float pt) { return (float) Math.floor(pt * 300 / 72) * .24f; }

    // 表格末行的外框向内绘制。让取整后的笔触贴住表格底边。
    static float pen(Edge edge) { return Math.max(.24f, floor(edge.pen())); }

    static float bottomCenter(float center, Edge edge) {
        if (solid(edge.kind()) || BorderRules.dashes(edge) != null) {
            return center + edge.width() - pen(edge);
        }
        return center + edge.space();
    }

    // 表格的实线笔触从相同的设备网格起算。可用空间检查和绘制必须得到同一条边。
    static float firstDot(float center, Edge edge) {
        return nearestDot(center - edge.width() / 2);
    }

    private static boolean visible(float x1, float y1, float x2, float y2, Edge edge) {
        return edge.width() > 0 && edge.pen() > 0 && (x1 != x2 || y1 != y2);
    }

    @FunctionalInterface
    private interface Fill {
        void stripe(float at, float size, int tone) throws IOException;
    }

    // 跨过笔画之间的空隙。试放与绘制共用起点、网格取整和浮雕的笔宽。
    private static void stripes(float center, Edge edge, Fill fill) throws IOException {
        if (solid(edge.kind())) {
            fill.stripe(firstDot(center, edge), pen(edge), 0);
            return;
        }
        boolean raised = relief(edge);
        float[] widths = BorderRules.stripes(edge.kind(), edge.pen());
        float offset = raised ? firstDot(center, edge) - center : -edge.width() / 2;
        for (int i = 0; i < widths.length; i++) {
            float width = widths[i];
            if (i % 2 == 0) {
                if (raised) width = Math.max(.24f, floor(width));
                fill.stripe(center + offset, width, edge.kind().equals("threeDEngrave") ? 2 - i / 2 : i / 2);
            }
            offset += width;
        }
    }

    private static boolean patterned(String kind) {
        return kind.equals("wave") || kind.equals("doubleWave") || kind.equals("dashDotStroked");
    }

    // 逐笔试放，以免把复线中间的空隙也当作笔画。斜线和图案无法确认时回到正常分片。
    static final class Probe {
        private final Predicate<Rectangle2D> free;
        private boolean clear = true;

        Probe(Predicate<Rectangle2D> free) { this.free = free; }

        boolean clear() { return clear; }

        void border(float x1, float y1, float x2, float y2, Edge edge) throws IOException {
            if (!clear || !visible(x1, y1, x2, y2, edge)) return;
            boolean vertical = x1 == x2;
            if (edge.space() > 0 || !vertical && y1 != y2 || patterned(edge.kind()) || BorderRules.dashes(edge) != null) {
                clear = false;
                return;
            }
            stripes(vertical ? x1 : y1, edge, (at, pen, tone) -> clear &= free.test(vertical
                    ? new Rectangle2D.Float(at, Math.min(y1, y2), pen, Math.abs(y2 - y1))
                    : new Rectangle2D.Float(Math.min(x1, x2), at, Math.abs(x2 - x1), pen)));
        }
    }

    private static boolean solid(String kind) {
        return kind.equals("single") || kind.equals("thick") || kind.equals("outset") || kind.equals("inset");
    }

    private static Edge pageEdge(Edge edge) {
        if (edge.width() == 0) return edge;
        return BorderRules.border(edge.kind(), Math.max(.24f, floor(edge.pen())), edge.color());
    }

    // 先分别量化空隙和整个笔画宽度。仅以纸边为基准时，阴影才占用向内的留白。
    private static float paperInset(Border side, Edge ink) {
        return floor(side.space()) + (side.shadow() ? ink.width() : 0);
    }

    private record Line(float x1, float y1, float x2, float y2, Edge edge) {
        void visit(Stroke stroke) throws IOException { stroke.draw(x1, y1, x2, y2, edge); }
    }

    // 页框在接纳本页的页眉、页脚后定位一次。绘制与纸面试放消费同一组线段、装饰和阴影。
    record Page(boolean behind, List<PageOrnament.Bar> bars, List<Line> lines) {
        void draw(PDPageContentStream out, float height) throws IOException {
            for (var bar : bars) {
                out.setNonStrokingColor(new Color(Integer.parseInt(bar.color(), 16)));
                out.addRect(bar.x(), height - bar.y() - bar.height(), bar.width(), bar.height());
                out.fill();
            }
            Stroke stroke = (x1, y1, x2, y2, edge) -> PdfBorders.draw(out, height, x1, y1, x2, y2, edge);
            for (var line : lines) line.visit(stroke);
        }

        // 前景线会挡字，同色背景线也会令字不可辨。层次只决定绘制顺序，试放都保留笔画。
        boolean collect(List<Rectangle2D> areas) throws IOException {
            for (var bar : bars)
                areas.add(new Rectangle2D.Float(bar.x(), bar.y(), bar.width(), bar.height()));
            var probe = new Probe(areas::add);
            for (var line : lines) line.visit(probe::border);
            return probe.clear();
        }
    }

    static Page page(Paper paper, PageBorders frame, boolean first, boolean header, boolean footer) throws IOException {
        if (!frame.visible(first)) return null;
        var inset = frame.insets(paper, header, footer);
        var ornament = PageOrnament.layout(frame, paper, inset);
        if (ornament != null) {
            var bars = ornament.bars().stream().map(b -> new PageOrnament.Bar(
                    inset.left() + b.x(), inset.top() + b.y(), b.width(), b.height(), b.color())).toList();
            return new Page(frame.behind(), bars, List.of());
        }
        var top = pageEdge(frame.top().edge());
        var right = pageEdge(frame.right().edge());
        var bottom = pageEdge(frame.bottom().edge());
        var left = pageEdge(frame.left().edge());
        float x1 = frame.fromPage() ? paperInset(frame.left(), left)
                : nearestDot(inset.left() + frame.left().edge().width()) - left.width();
        float y1 = frame.fromPage() ? paperInset(frame.top(), top)
                : nearestDot(inset.top() + frame.top().edge().width()) - top.width();
        float x2 = frame.fromPage() ? nearestDot(paper.width()) - paperInset(frame.right(), right)
                : nearestDot(paper.width() - inset.right() - frame.right().edge().width()) + right.width();
        float y2 = frame.fromPage() ? nearestDot(paper.height()) - paperInset(frame.bottom(), bottom)
                : nearestDot(paper.height() - inset.bottom() - frame.bottom().edge().width()) + bottom.width();

        if (x2 <= x1 + left.width() + right.width() || y2 <= y1 + top.width() + bottom.width()) return null;
        float dx = frame.right().shadow() ? right.width() : 0;
        float dy = frame.bottom().shadow() ? bottom.width() : 0;
        // 右边与下边在外侧投影，透明的框内不能填黑。
        var bars = new ArrayList<PageOrnament.Bar>();
        if (dx > 0) bars.add(new PageOrnament.Bar(x2, y1 + top.width(), dx, y2 - y1 - top.width(), "000000"));
        if (dy > 0) {
            float start = x1 + (frame.left().shadow() ? left.width() : 0);
            bars.add(new PageOrnament.Bar(start, y2, x2 + dx - start, dy, "000000"));
        }
        var lines = new ArrayList<Line>();
        frame((a, b, c, d, edge) -> lines.add(new Line(a, b, c, d, edge)),
                x1, y1, x2, y2, top, right, bottom, left);
        return new Page(frame.behind(), List.copyOf(bars), List.copyOf(lines));
    }

    static void frame(PDPageContentStream out, float height, float x1, float y1, float x2, float y2,
                      Edge top, Edge right, Edge bottom, Edge left) throws IOException {
        frame((a, b, c, d, edge) -> draw(out, height, a, b, c, d, edge), x1, y1, x2, y2, top, right, bottom, left);
    }

    private static void frame(Stroke stroke, float x1, float y1, float x2, float y2,
                              Edge top, Edge right, Edge bottom, Edge left) throws IOException {
        int count = switch (top.kind()) { case "double" -> 2; case "triple" -> 3; default -> 1; };
        // 复合框按同心矩形封角，空隙不应被相邻方向的线条填住。
        if (count > 1 && matches(top, left) && matches(top, right) && matches(top, bottom)) {
            float w = top.pen();
            for (int i = 0; i < count; i++) {
                float offset = 2 * i * w;
                rectangle(stroke, x1 + offset, y1 + offset, x2 - offset, y2 - offset,
                        new Edge(w, top.color()), new Edge(w, right.color()),
                        new Edge(w, bottom.color()), new Edge(w, left.color()));
            }
        } else rectangle(stroke, x1, y1, x2, y2, top, right, bottom, left);
    }

    private static boolean matches(Edge a, Edge b) {
        return a.kind().equals(b.kind()) && a.pen() == b.pen();
    }

    private static void rectangle(Stroke stroke, float x1, float y1, float x2, float y2,
                                  Edge top, Edge right, Edge bottom, Edge left) throws IOException {
        float start = y1 + top.width(), end = y2 - bottom.width();
        if (x2 <= x1 + left.width() + right.width() || end <= start) return;
        float y = y1 + top.width() / 2;
        stroke.draw(x1, y, x2, y, top);
        y = y2 - bottom.width() / 2;
        stroke.draw(x1, y, x2, y, bottom);
        float x = x1 + left.width() / 2;
        stroke.draw(x, start, x, end, left);
        x = x2 - right.width() / 2;
        stroke.draw(x, start, x, end, right);
    }

    static void draw(PDPageContentStream out, float height, float x1, float y1, float x2, float y2,
                     Edge edge) throws IOException {
        if (!visible(x1, y1, x2, y2, edge)) return;
        var color = new Color(Integer.parseInt(edge.color(), 16));
        boolean vertical = x1 == x2;
        boolean diagonal = !vertical && y1 != y2;
        if (edge.space() > 0) {
            if (vertical) x1 = x2 = x1 + edge.space() / 2f;
            else y1 = y2 = y1 - edge.space() / 2f;
            edge = edge.ink();
        }
        var dash = diagonal ? BorderRules.diagonalDashes(edge) : BorderRules.dashes(edge);
        if (!diagonal && dash != null) {
            float from = vertical ? Math.min(y1, y2) : Math.min(x1, x2);
            float to = vertical ? Math.max(y1, y2) : Math.max(x1, x2);
            float across = (vertical ? x1 : y1) - edge.width() / 2;
            dashes(out, height, color, vertical, from, to, nearestDot(across), edge.pen(), dash);
            return;
        }
        if (diagonal) {
            out.saveGraphicsState();
            out.setStrokingColor(color);
            out.setLineWidth(BorderRules.diagonalWidth(edge));
            if (dash != null) out.setLineDashPattern(dash, 0);
            out.moveTo(x1, height - y1);
            out.lineTo(x2, height - y2);
            out.stroke();
            out.restoreGraphicsState();
            return;
        }

        String kind = edge.kind();
        if (patterned(kind)) {
            out.saveGraphicsState();
            out.transform(vertical ? new Matrix(0, -1, 1, 0, x1, height - Math.min(y1, y2))
                    : new Matrix(1, 0, 0, -1, Math.min(x1, x2), height - y1));
            out.setStrokingColor(color);
            pattern(out, edge, vertical ? Math.abs(y2 - y1) : Math.abs(x2 - x1));
            out.restoreGraphicsState();
            return;
        }
        var tones = relief(edge) ? tones(color) : null;
        float from = vertical ? height - Math.max(y1, y2) : Math.min(x1, x2);
        float length = vertical ? Math.abs(y2 - y1) : Math.abs(x2 - x1);
        stripes(vertical ? x1 : y1, edge, (at, pen, tone) -> {
            out.setNonStrokingColor(tones == null ? color : tones[tone]);
            if (vertical) out.addRect(at, from, pen, length);
            else out.addRect(from, height - at - pen, length, pen);
            out.fill();
        });
    }

    // 同一边框各段从页面原点计算虚线周期。用填充矩形表示独立的笔画，
    // 避免 PDF 查看器把极细的描边强制加粗。交界处的笔画按单元格边界裁切。
    private static void dashes(PDPageContentStream out, float height, Color color, boolean vertical,
                               float from, float to, float across, float size, float[] dash) throws IOException {
        // 在设备点上计算整段周期，避免浮点累加使远端的笔画错开一个像素。
        int dots = Math.max(1, (int) Math.floor(size * 300 / 72));
        float pen = dots * .24f;
        double period = 0;
        for (int i = 0; i < dash.length; i++) {
            dash[i] = Math.round(dash[i] / size) * (float) dots;
            period += dash[i];
        }
        // 与 nearestDot 使用同一精度，否则整点可能落入上一段。
        double origin = from / .24f;
        double first = Math.floor(origin / period) * period;
        double phase = origin - first;
        // 点划线先选取与段起点相交的笔画，再从整周期起点轮换长短笔的顺序。
        int offset = 0;
        double step = phase;
        while (offset + 2 < dash.length && step >= dash[offset] + dash[offset + 1]) {
            step -= dash[offset] + dash[offset + 1];
            offset += 2;
        }
        int count = (int) Math.ceil((to / .24 - first) / period);
        if (count > 16384 / (dash.length / 2)) {
            // 超长边框改用 PDF 虚线指令，保留相同的周期、相位和笔画宽度。
            float[] pattern = new float[dash.length];
            for (int i = 0; i < pattern.length; i++) pattern[i] = dash[(i + offset) % dash.length] * .24f;
            out.saveGraphicsState();
            out.setNonStrokingColor(Color.WHITE);
            if (vertical) out.addRect(across, height - to, pen, to - from);
            else out.addRect(from, height - across - pen, to - from, pen);
            out.fill();
            out.setStrokingColor(color);
            out.setLineWidth(pen);
            out.setLineDashPattern(pattern, (float) (phase * .24));
            float center = across + pen / 2;
            out.moveTo(vertical ? center : from, height - (vertical ? from : center));
            out.lineTo(vertical ? center : to, height - (vertical ? to : center));
            out.stroke();
            out.restoreGraphicsState();
            return;
        }
        // Word 在相邻笔画间实际绘制纸白色的间隔。保持绘制顺序，避免单元格底色透出，
        // 也避免低倍缩放时每个小矩形向外取整，让细虚线连成实线。
        for (int i = 0; i < count; i++) {
            double at = first + i * period;
            for (int j = 0; j < dash.length; j++) {
                float start = Math.max(from, (float) (at * .24));
                at += dash[(offset + j) % dash.length];
                float end = Math.min(to, (float) (at * .24));
                if (end <= start) continue;
                out.setNonStrokingColor(j % 2 == 0 ? color : Color.WHITE);
                if (vertical) out.addRect(across, height - end, pen, end - start);
                else out.addRect(start, height - across - pen, end - start, pen);
                out.fill();
            }
        }
    }

    // Word 的浮雕/凹刻边框按 0..240 的整数 HLS 计算。与 DrawingML 的连续调色分开。
    static boolean relief(Edge edge) {
        return edge.kind().equals("threeDEmboss") || edge.kind().equals("threeDEngrave");
    }

    private record Hls(int hue, int light, int saturation) {
        static Hls from(Color color) {
            int r = color.getRed(), g = color.getGreen(), b = color.getBlue();
            int high = Math.max(r, Math.max(g, b)), low = Math.min(r, Math.min(g, b));
            int delta = high - low, sum = high + low;
            int light = (sum * 240 + 255) / 510;
            if (delta == 0) return new Hls(0, light, 0);
            int span = light <= 120 ? sum : 510 - sum;
            int saturation = (delta * 240 + span / 2) / span;
            int red = ((high - r) * 40 + delta / 2) / delta;
            int green = ((high - g) * 40 + delta / 2) / delta;
            int blue = ((high - b) * 40 + delta / 2) / delta;
            int hue = high == r ? blue - green : high == g ? 80 + red - blue : 160 + green - red;
            return new Hls(Math.floorMod(hue, 240), light, saturation);
        }

        private static int channel(int hue, int low, int high) {
            int h = Math.floorMod(hue, 240);
            int value = h < 40 ? low + ((high - low) * h + 20) / 40 : h < 120 ? high :
                    h < 160 ? low + ((high - low) * (160 - h) + 20) / 40 : low;
            return (value * 255 + 120) / 240;
        }

        Color at(int l) {
            if (saturation == 0) {
                int v = l * 255 / 240;
                return new Color(v, v, v);
            }
            int high = l <= 120 ? (l * (240 + saturation) + 120) / 240
                    : l + saturation - (l * saturation + 120) / 240;
            int low = 2 * l - high;
            return new Color(channel(hue + 80, low, high), channel(hue, low, high), channel(hue - 80, low, high));
        }
    }

    private static Color[] tones(Color base) {
        if (Color.BLACK.equals(base)) return new Color[]{Color.LIGHT_GRAY, new Color(0x606060), Color.BLACK};
        if (Color.WHITE.equals(base)) return new Color[]{Color.WHITE, new Color(0xA0A0A0), Color.GRAY};
        var hls = Hls.from(base);
        int l = hls.light(), dark = l < 60 ? l : l < 120 ? l - 40 : l - 80;
        // 中间条带混合两次调色的结果，第二次基于第一次取整后得到的 RGB。
        Color a = hls.at(dark + 40);
        var mid = Hls.from(a);
        Color b = mid.at(Math.max(0, mid.light() - 60));
        Color blend = new Color((a.getRed() + b.getRed() + 1) / 2, (a.getGreen() + b.getGreen() + 1) / 2,
                (a.getBlue() + b.getBlue() + 1) / 2);
        return new Color[]{hls.at(dark + 80), blend, hls.at(dark)};
    }

    // 波浪是连续折线。异常超大页面放大周期，避免按不可信的页面长度生成无限路径。
    private static void pattern(PDPageContentStream out, Edge edge, float length) throws IOException {
        boolean two = edge.kind().equals("doubleWave");
        boolean slash = edge.kind().equals("dashDotStroked");
        float half = two ? 2.52f : slash ? 1.44f : edge.width() * .96f;
        int count = Numbers.clamp((long) Math.ceil(length / half), 1, 16384);
        float step = length / count;
        out.setLineWidth(slash ? .85f : 0);
        for (int line = 0; line < (two ? 2 : 1); line++) {
            float y = two ? (line == 0 ? -1.44f : 1.44f) : 0;
            float amp = two ? 1.08f : edge.width() * .44f;
            if (!slash) out.moveTo(0, y + amp);
            for (int i = 1; i <= count; i++) {
                if (slash) {
                    float x = step * (i - 1);
                    out.moveTo(x, 1.2f);
                    out.lineTo(Math.min(x + 2.4f, length), -1.2f);
                } else out.lineTo(step * i, y + (i % 2 == 0 ? amp : -amp));
            }
        }
        out.stroke();
    }
}

package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.chart.ChartArea.Axes;
import org.docplum.docx.internal.drawing.chart.ChartData.BarPaint;
import org.docplum.docx.internal.drawing.chart.ChartData.Datum;
import org.docplum.docx.internal.drawing.chart.ChartData.Ink;
import org.docplum.docx.internal.drawing.chart.ChartData.Pen;
import org.docplum.docx.internal.drawing.chart.ChartData.PointPicture;
import org.docplum.docx.internal.drawing.chart.ChartData.PointStyle;
import org.docplum.docx.internal.drawing.chart.ChartData.Series;
import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.model.Chart.Align;
import org.docplum.docx.internal.model.Chart.Label;
import org.docplum.docx.internal.model.Chart.Panel;
import org.docplum.docx.internal.model.Chart.PictureFill;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.PatternLayer;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Model.VectorMark;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.text.RunFonts;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.ooxml.DrawingProperties;

import org.w3c.dom.Element;

import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntFunction;

import static org.docplum.docx.internal.drawing.chart.ChartData.numeric;
import static org.docplum.docx.internal.drawing.chart.ChartData.title;
import static org.docplum.docx.internal.drawing.chart.ChartText.*;
import static org.docplum.docx.internal.model.Chart.Align.END;
import static org.docplum.docx.internal.model.Chart.Align.MIDDLE;
import static org.docplum.docx.internal.model.Chart.Align.START;
import static org.docplum.docx.internal.ooxml.Xml.*;

/** 两种输出共用的图表排版。先扣除标题、图例及轴标签的空间，再按数值定位绘图区内的元素。 */
final class ChartPlot {
    private final List<VectorMark> marks = new ArrayList<>();
    private final Map<Datum, PointPicture> pictures;
    final ChartData data;
    final List<Integer> keys;
    private final List<Series> barSeries, traceSeries;
    final float width, height;
    private final RunFonts fonts, titleFonts;
    private final boolean classic, radar, presetColumns, varyBars;
    private final boolean horizontal, stacked, percent, bars, scatter, reverseCategories;
    private final float overlap;
    final int gapWidth;
    final boolean rightAxis, surface;
    private final String axisColor;
    private final Ink gridInk;
    private final Chart3D projection;
    private final float titleSize;
    final ChartText lettering;
    final float size;
    private String legend = "";
    String paperColor = "";
    Label titleLabel;
    float left, right, top, bottom;

    ChartPlot(ChartData data, float width, float height, ChartText lettering, Map<Datum, PointPicture> pictures) {
        this.pictures = pictures;
        this.lettering = lettering;
        this.data = data;
        barSeries = data.combined ? data.series.stream().filter(s -> !s.line()).toList() : data.series;
        traceSeries = data.combined ? data.series.stream().filter(Series::line).toList() : data.series;
        this.width = width;
        this.height = height;
        keys = List.copyOf(data.categories.keySet());
        var defaults = child(data.space, "txPr");
        var title = child(data.chart, "title");
        var group = data.seriesGroup;
        horizontal = val(child(group, "barDir")).equals("bar");
        // 只有预设号、没有样式部件和根文字设置时，柱形与横条图仍用旧版文字度量和网格。
        int preset = number(val(find(data.space, "style")), 0);
        boolean plain = preset >= 100 && data.style == null && defaults == null;
        boolean legacyBar = plain && horizontal && data.kind.equals("barChart");
        presetColumns = plain && !horizontal && (data.kind.equals("barChart") || data.kind.equals("bar3DChart"));
        classic = !data.extended && find(title, "defRPr") == null && (data.office2010Lines
                || legacyBar || preset < 100);
        fonts = font(defaults, data.styles.drawingFont("minor", false));
        titleFonts = font(title, classic && child(title, "tx") != null ? "Arial" : fonts.ascii());
        bars = ChartData.barGroup(data.kind);
        varyBars = bars && barSeries.size() == 1 && on(child(group, "varyColors"));
        scatter = data.kind.equals("scatterChart");
        reverseCategories = "maxMin".equals(val(child(child(data.xAxis, "scaling"), "orientation")));
        rightAxis = !data.extended && !scatter && !horizontal
                && reverseCategories != "max".equals(val(child(data.yAxis, "crosses")));
        String grouping = val(child(group, "grouping"));
        percent = grouping.equals("percentStacked");
        stacked = percent || grouping.equals("stacked");
        overlap = Numbers.clamp(number(val(child(group, "overlap")), stacked ? 100 : 0), -100, 100) / 100f;
        gapWidth = Numbers.clamp(number(val(child(group, "gapWidth")), 150), 0, 500);
        radar = data.kind.equals("radarChart");
        surface = data.kind.equals("surface3DChart");
        float ratio = data.extended || radar ? 1 : Math.min(1, Math.min(width / 240, height / 128));
        size = textSize(child(data.yAxis, "txPr"), textSize(defaults, classic || presetColumns ? 10 : 9)) * ratio;
        float automatic = classic && child(title, "tx") == null ? (defaults == null ? 10 : 1.2f * textSize(defaults, 9))
                : classic || presetColumns ? 18 : 14;
        float fallback = textSize(title, textSize(child(data.style, "title"), automatic));
        var titleRun = find(child(title, "tx"), "rPr");
        titleSize = Numbers.clamp(number(attr(titleRun, "sz"), Math.round(fallback * 100)) / 100f, 1, 400) * ratio;
        var grid = child(data.yAxis, "majorGridlines");
        var gridStyle = data.extended ? child(data.style, "gridlineMajor") : null;
        var base = new Ink(data.office2010Lines || legacyBar || presetColumns ? "898989" : classic ? "000000" : "D9D9D9");
        gridInk = data.lineInk(grid, data.lineInk(gridStyle, base));
        axisColor = data.textColor(child(data.yAxis, "txPr"),
                data.textColor(defaults, styleInk("valueAxis", classic || presetColumns ? "000000" : "595959")));
        projection = data.kind.endsWith("3DChart") ? new Chart3D(this, axisColor) : null;
    }

    private String styleInk(String item, String fallback) {
        return data.styles.drawingColor(child(child(data.style, item), "fontRef"), fallback);
    }

    private void grid(float x1, float y1, float x2, float y2, boolean axis) {
        if (axis && data.extended) {
            var style = child(data.style, x1 == x2 ? "valueAxis" : "categoryAxis");
            line(x1, y1, x2, y2, data.lineInk(style, new Ink(gridInk.rgb())), .75f);
        } else line(x1, y1, x2, y2, gridInk, data.office2010Lines ? .5f : .75f);
    }

    void dataPoint(float x, float y, float w, float h, Ink color) {
        if (w <= 0 || h <= 0) return;
        var style = child(data.style, "dataPoint");
        var props = child(style, "spPr");
        if (color.visible()) {
            var gradient = DrawingProperties.gradient(data.styles, props, color.rgb());
            var shadow = DrawingProperties.shadow(data.styles, find(props, "outerShdw"));
            if (gradient == null && shadow == null) rect(x, y, w, h, color, Ink.NONE, 0);
            else marks.add(new Panel(x, y, w, h, color.rgb(), color.opacity(), gradient, shadow));
        }
        var line = child(props, "ln");
        float weight = number(attr(line, "w"), 0) / 12700f;
        if (weight > 0 && child(line, "solidFill") != null) {
            rect(x, y, w, h, Ink.NONE, data.lineInk(style, new Ink(color.rgb())), weight);
        }
    }

    String labelInk(boolean inside) {
        boolean dark = child(child(child(data.style, "chartArea"), "spPr"), "gradFill") != null;
        if (inside) return dark ? "424242" : "FEFEFE";
        return styleInk("dataLabel", "404040");
    }

    private RunFonts font(Element node, String fallback) {
        var chart = child(data.space, "txPr");
        var global = node == chart ? null : find(chart, "defRPr");
        var local = find(node, "defRPr");
        var rich = child(child(node, "tx"), "rich");
        // 多段标题仍由标签布局处理，不能用首个 run 的语言覆盖其余内容。
        var direct = rich != null && rich.getElementsByTagNameNS("*", "r").getLength() == 1
                ? child(find(rich, "r"), "rPr") : null;
        String latin = family(direct, "latin", family(local, "latin", fallback));
        String east = family(direct, "ea", family(local, "ea",
                family(global, "ea", data.styles.drawingFont("minor", true))));
        // 没有声明时保留图表原有默认值。只继承图表自己的文字属性，不借用外围正文的语言。
        var languages = new RunFonts.RunLanguages("", "", "", true);
        String complex = "";
        boolean rtl = false;
        for (var props : new Element[]{global, local, direct}) {
            if (props == null) continue;
            languages = languages.withDrawingTag(attr(props, "altLang")).withDrawingTag(attr(props, "lang"));
            complex = or(attr(child(props, "cs"), "typeface"), complex);
            if (child(props, "rtl") != null) rtl = on(child(props, "rtl"));
        }
        if (complex.startsWith("+m")) {
            complex = data.styles.drawingComplexFont(complex.startsWith("+mj") ? "major" : "minor", languages.bidi());
        }
        return RunFonts.drawing(latin, east, complex, rtl, languages);
    }

    private String family(Element props, String kind, String fallback) {
        String family = attr(child(props, kind), "typeface");
        if (family.startsWith("+mj") || family.startsWith("+mn")) {
            return data.styles.drawingFont(family.startsWith("+mj") ? "major" : "minor", kind.equals("ea"));
        }
        return or(family, fallback);
    }

    List<VectorMark> draw(List<ChartText.Annotation> annotations) {
        var props = child(data.space, "spPr");
        var area = child(data.style, "chartArea");
        var styled = child(area, "spPr");
        var paper = child(props, "noFill") == null ? data.ink(child(props, "solidFill"),
                data.ink(child(styled, "solidFill"), Ink.WHITE)) : Ink.NONE;
        var edge = data.lineInk(data.space, data.lineInk(area, new Ink(classic || presetColumns ? "868686" : "D9D9D9")));
        var gradient = DrawingProperties.gradient(data.styles, props == null ? styled : props, paper.rgb());
        // 透明图表缺少其他底色信息时以白纸估算，渐变背景不作纯色判断。
        paperColor = gradient != null ? "" : paper.visible() ? paper.rgb() : "FFFFFF";
        var rounded = child(data.space, "roundedCorners");
        if (gradient != null) {
            marks.add(new Panel(0, 0, width, height, paper.rgb(), 1, gradient, null));
            if (child(props, "ln") != null || child(styled, "ln") != null) rect(0, 0, width, height, Ink.NONE, edge, .75f);
        } else if (rounded == null ? classic : on(rounded)) {
            shape(new RoundRectangle2D.Float(0, 0, width, height, 20, 20), paper, edge, .75f);
        } else rect(0, 0, width, height, paper, edge, .75f);
        boolean ex = data.extended;
        left = size * (ex ? .6f : classic ? .65f : .72f);
        right = width - size * (ex ? .75f : classic ? 1.1f : 1.22f);
        top = size * (data.kind.equals("waterfall") ? 1.22f : data.office2010Lines ? 1.11f : 1.25f);
        bottom = height - size * (classic ? 1.1f : 1.2f);
        boolean ring = data.kind.equals("doughnutChart") && data.legend.isEmpty();
        if (radar || surface || ring) {
            left = top = surface ? 1.2f * size : 0;
            right = width - left;
            bottom = height - top;
        }
        var inner = innerPlot();
        List<Label> overlayTitle = List.of();
        if (!data.title.isBlank()) {
            var title = child(data.chart, "title");
            boolean automatic = classic && child(title, "tx") == null;
            float y = ex ? size * .8f + titleSize * .84f : automatic ? size * 1.95f : titleSize * (classic ? 1.35f : 1.5f);
            String color = data.textColor(title, styleInk("title", classic || presetColumns ? "000000" : "595959"));
            var direct = find(title, "defRPr");
            var propsTitle = child(child(data.style, "title"), "defRPr");
            var run = find(child(title, "tx"), "rPr");
            boolean bold = ChartEx.flag(run, "b", ChartEx.flag(direct, "b", ChartEx.flag(propsTitle, "b", automatic || presetColumns)));
            float spacing = number(or(attr(direct, "spc"), attr(propsTitle, "spc")), 0) / 100f;
            var text = textStyle(titleFonts, titleSize, color).withFont("", bold, false).withTracking(spacing);
            String heading = "all".equals(attr(direct, "cap")) ? data.title.toUpperCase(Locale.ROOT) : data.title;
            var layout = child(child(title, "layout"), "manualLayout");
            // 旧格式标题缺少 overlay 时，Word 允许标题占用绘图区。显式的 0 仍需保留标题高度。
            var overlay = child(title, "overlay");
            boolean titleOverlay = classic && overlay == null || on(overlay) || ChartEx.flag(title, "overlay", false);
            float step = titleSize * (ring ? 1.15f : 1.2f);
            if (ring) y = 7.5f + titleAscent(text);
            // 标题框的手动坐标只控制落位；允许换行时，按同一行宽估算标题高度和各行中心。
            var lines = lettering.heading(heading, text, title, titleWidth(), width, height, step,
                    !radar && !surface && !ex);
            if (lines.size() > 1) {
                if (!ring) step = lettering.pitch(String.join(" ", lines), text);
                // 只在手动分行已占满图幅时统一缩放标题，留出数据区。
                float scale = Math.min(1, height * .5f / (step * lines.size()));
                if (scale < 1) {
                    step *= scale;
                    text = text.scaled(scale);
                    y *= scale;
                }
            }
            if (!titleOverlay && inner != null && layout == null && lines.size() * step <= inner.y) {
                y = Math.min(y, inner.y - lines.size() * step + titleAscent(text));
            }
            float span = 0;
            for (String line : lines) span = Math.max(span, lettering.width(line, text));
            titleLabel = titleLabel(layout, heading.replace('\n', ' '), text, y, span);
            var placed = titleLines(titleLabel, lines, span, step);
            if (titleOverlay) overlayTitle = placed;
            else {
                marks.addAll(placed);
                y += (lines.size() - 1) * step;
                if (ring) top += 9 + step * lines.size();
                else if (radar || surface) top = Math.min(height / 2, top + 9 + titleSize * 1.22f);
                else top = ex ? size * 1.67f + titleSize * 1.2f : y + titleSize * (automatic ? 1.4f : classic ? .91f : 1.15f);
            }
        }
        boolean treemap = data.kind.equals("treemap");
        var hierarchy = treemap || data.kind.equals("sunburst") ? ChartEx.hierarchy(data) : null;
        if (hierarchy != null && (hierarchy.weight <= 0 || !Double.isFinite(hierarchy.weight))) return List.of();
        if (hierarchy != null) {
            left = size * .642f;
            right = width - left;
            top = data.title.isEmpty() ? left : top - size * .58f;
            bottom = height - left;
        }
        if (surface) {
            var axis = range(false);
            // 曲面图例显示实际数值分带。先预留横向图例高，沿投影后的数值轴估算可读的自动刻度密度。
            if (labels(data.yAxis) && child(data.yAxis, "majorUnit") == null && left < right && top < bottom) {
                float reserve = data.legend.equals("t") || data.legend.equals("b") ? surfaceLegendHeight() : 0;
                int capacity = projection.surfaceCapacity(axis, reserve);
                if (capacity < axis.intervals()) axis = range(false, capacity);
            }
            projection.bands(axis);
        }
        var legendBox = inner == null || data.legend.isEmpty() ? null : manualBox(child(data.chart, "legend"));
        float labelFloor = height;
        if (!data.legend.isEmpty() && legendBox == null) {
            float before = bottom;
            legend(hierarchy, null);
            if (bottom < before) labelFloor = bottom;
        } else if (legendBox != null && legendBox.y >= inner.y + inner.height) labelFloor = legendBox.y;
        if (inner == null && (left >= right || top >= bottom)) return List.of();
        switch (data.kind) {
            case "pieChart", "doughnutChart", "pie3DChart", "ofPieChart" ->
                    pie(ring, annotations.isEmpty() && child(data.space, "userShapes") == null
                            && overlayTitle.isEmpty() && legendBox == null);
            case "surface3DChart" -> { if (!projection.surface(gridInk)) return List.of(); }
            case "radarChart" -> radar();
            case "sunburst" -> new Sunburst(this).draw(hierarchy);
            case "treemap" -> new Treemap(this).draw(hierarchy);
            case "barChart", "bar3DChart", "lineChart", "areaChart", "line3DChart", "area3DChart", "stockChart", "scatterChart", "boxWhisker", "waterfall" -> cartesian(inner, labelFloor);
            default -> { return List.of(); }
        }
        // 明示矩形可能落在绘图区内，与覆盖式标题一样应在数据和背景之上。
        if (legendBox != null) legend(hierarchy, legendBox);
        marks.addAll(overlayTitle);
        for (var box : annotations) marks.addAll(lettering.labels(box));
        return List.copyOf(marks);
    }

    private float titleWidth() { return width - size * 2; }

    static float titleAscent(TextStyle text) { return .94f * text.size(); }

    private List<Label> titleLines(Label title, List<String> lines, float span, float step) {
        if (lines.size() == 1) return List.of(title);
        float half = Math.min(span, title.maxWidth()) / 2;
        float center = title.x() + (title.align() == START ? half : title.align() == END ? -half : 0);
        float y = Math.min(title.y(), height - (lines.size() - 1) * step - title.style().size() * .2f);
        var result = new ArrayList<Label>();
        for (String line : lines) {
            if (!line.isBlank()) result.add(new Label(line, center, y, title.style(), MIDDLE, 0, title.maxWidth()));
            y += step;
        }
        return result;
    }

    // 标题的手动坐标相对整张图。移动标题不改变原本分给绘图区的大小。
    private Label titleLabel(Element layout, String heading, TextStyle text, float y, float natural) {
        float x = width / 2, limit = titleWidth();
        Align align = MIDDLE;
        if (layout != null) {
            double dx = numeric(val(child(layout, "x")), Double.NaN);
            double dy = numeric(val(child(layout, "y")), Double.NaN);
            // edge 从文字框左上角计，factor 从自动布局位置计。文字框水平留白 3pt，垂直留白 1.5pt。
            if (Double.isFinite(dx) && width > 6) {
                boolean edge = val(child(layout, "xMode")).equals("edge");
                float half = Numbers.clamp(natural / 2, 0, (width - 6) / 2);
                x = (float) ((edge ? 3 : x) + dx * width);
                align = edge ? START : MIDDLE;
                if (x < 3 + (edge ? 0 : half)) {
                    x = 3;
                    align = START;
                } else if (x > width - 3 - (edge ? half * 2 : half)) {
                    x = width - 3;
                    align = END;
                }
                limit = align == MIDDLE ? 2 * Math.min(x, width - x) : align == START ? width - x : x;
            }
            if (Double.isFinite(dy) && height > text.size()) {
                float origin = val(child(layout, "yMode")).equals("edge") ? 1.5f + titleAscent(text) : y;
                y = Numbers.clamp((float) (origin + height * dy), .8f * text.size(), height - .2f * text.size());
            }
        }
        return new Label(heading, x, y, text, align, 0, limit);
    }

    // 饼图图例逐分类取色，不能因图例字号小于图标就把分类索引当成系列索引。
    private boolean lineLegend() {
        return radar || data.combined || data.kind.equals("lineChart") || scatter;
    }

    private float legendSymbol() {
        if (radar || data.office2010Lines) return 19.2f;
        if (data.extended && !data.kind.equals("boxWhisker")) return .8f * size;
        return lineLegend() ? size * 2.15f : size * .6f;
    }

    private float surfaceLegendHeight() {
        // 和雷达图一样，小图上不能让固定图例留白吃掉整个绘图区。
        return Math.min((bottom - top) * .6f, 12 + 1.2f * size);
    }

    private void legend(ChartEx.Node root, Rectangle2D.Float fixed) {
        var items = ChartLegend.entries(data, root, surface ? projection : null);
        if (items.isEmpty()) return;
        legend = data.legend;
        boolean side = legend.equals("r") || legend.equals("l") || legend.equals("tr");
        if (horizontal && !stacked && (side || projection != null)) items = Lists.reversed(items);
        boolean wide = data.kind.equals("waterfall") || root != null;
        var owner = child(data.chart, "legend");
        var radialBox = data.radial() ? manualBox(owner) : null;
        var props = child(owner, "txPr");
        float pt = radar || data.radial() ? textSize(owner, size) : size;
        boolean grid = !radar && !data.radial() && !surface && !data.extended;
        // 保留标题占用的空间。手动横框按明示字形和色键的实际宽度检查整行。
        boolean rowBox = radialBox != null && !side && (titleLabel == null || radialBox.y >= top);
        var text = fixed != null || grid || rowBox ? labelStyle(props, axisColor) : textStyle(fonts, pt, axisColor);
        float size = text.size();
        float sw = rowBox ? size * .6f : legendSymbol();
        float gap = radar ? 6 + .42f * size : size * (wide ? .88f : .8f);
        float indent = radar ? 2 : size * (wide ? .4f : .2f);
        float available = layoutWidth(fixed, side, size, grid);
        boolean wrap = !"none".equals(attr(child(props, "bodyPr"), "wrap"));
        var frame = fixed != null ? ChartLegend.Frame.FIXED : grid ? ChartLegend.Frame.AUTO : ChartLegend.Frame.SINGLE;
        var block = ChartLegend.measure(items, lettering, text, sw + indent, gap, available, side, wrap, frame);
        float total = block.width();
        float scale = Math.max(0, Math.min(1, available / Math.max(1, total)));
        if (data.radial() && (radialBox != null || !side && total > right - left)) {
            if (radialBox != null) reservePieLegend(owner, radialBox);
            // 各项宽度已含色键和缩进。比较同一矩形内的实际字号，避免刚超一行便缩小一半。
            scale = rowBox && block.lines() == 1
                    ? Math.min(1, Math.min(radialBox.width / total, radialBox.height / size)) : 0;
            if (scale < 1 && pieLegend(items, text.withColor(data.textColor(owner, axisColor)), block,
                    gap, radialBox, scale)) return;
            fixed = radialBox;
        }
        float x, y, extra = (block.lines() - 1) * 1.2f * size;
        float pitch = (radar || data.combined && !side ? 6 + size * 1.21f : size * 1.75f) + extra;
        if (fixed != null) {
            float row = fixed.height / block.rows();
            scale = Math.min(scale, row / (extra + size));
            x = fixed.x + (fixed.width - total * scale) / 2;
            y = fixed.y + (row - extra * scale) / 2;
            pitch = row;
        } else if (!side && (block.rows() > 1 || block.lines() > 1)) {
            scale = Math.max(0, Math.min(scale, (bottom - top) * .5f / (pitch * block.rows())));
            float reserve = pitch * block.rows() * scale;
            x = (width - total * scale) / 2;
            boolean above = legend.equals("t");
            y = (above ? top : bottom - reserve + (height - bottom) / 2) + (pitch - extra) * scale / 2;
            if (above) top += reserve;
            else bottom -= reserve;
        } else if (radar) {
            // 雷达图的图例在正方形绘图区以外单独占位，短线长度与字号无关。
            scale = Math.max(0, scale);
            boolean overlay = on(child(child(data.chart, "legend"), "overlay"));
            if (side) {
                float space = Math.min((right - left) * .6f, total * scale + 15);
                if (legend.equals("l")) {
                    x = left + 10.5f;
                    if (!overlay) left += space;
                } else {
                    x = right - space + 5;
                    if (!overlay) right -= space;
                }
                scale = Math.min(scale, (bottom - top) / ((items.size() - 1) * pitch + size));
                y = (top + bottom - (items.size() - 1) * pitch * scale) / 2;
            } else {
                x = (width - total * scale) / 2 + 1.7f * scale;
                boolean above = legend.equals("t");
                float offset = Math.min((bottom - top) * .6f, 12 + 1.21f * size);
                y = above ? top + offset / 2 + 3 : bottom - offset / 2 - 3;
                if (!overlay) {
                    if (above) top += offset;
                    else bottom -= offset;
                }
            }
        } else if (side) {
            float space = total * scale + size * (wide ? 2.08f : data.office2010Lines ? 1.44f : 1);
            if (legend.equals("l")) {
                x = left;
                left += space;
            } else {
                right -= space;
                x = right + size;
            }
            float extent = (block.rows() - 1) * pitch + extra;
            scale = Math.min(scale, (bottom - top) / (extent + size));
            y = (top + bottom - extent * scale) / 2;
        } else {
            x = (width - total * scale) / 2 + (wide ? size * .2f * scale : 0);
            if (legend.equals("t")) {
                y = top + size * (root != null ? 1.36f : wide ? .78f : .4f);
                top += surface ? surfaceLegendHeight() : size * (wide ? 3.2f : 2);
            } else {
                y = height - size * (wide ? 2 : classic ? 1.5f : 1.6f);
                bottom -= surface ? surfaceLegendHeight() : size * (wide ? 3.2f : classic ? 2.36f : 1.8f);
                if (classic && data.kind.equals("lineChart") && child(data.space, "txPr") != null) bottom -= size * .3f;
            }
        }
        if (scale <= 0) return;
        float start = x;
        for (int i = 0; i < items.size(); i++) {
            int column = i % block.columns().length;
            float slot = block.columns()[column];
            float icon = sw * scale;
            var entry = items.get(i);
            if (data.combined && !entry.series().line()) {
                var pen = entry.pen();
                rect(x, y - size * .25f * scale, icon, size * .5f * scale, entry.color(), pen.ink(), pen.weight());
            } else if (lineLegend()) {
                var item = entry.series();
                lineKey(marks, item, x, y, icon, item.weight() * scale, item.marker().size());
            } else if (data.kind.equals("stockChart")) {
                marker(entry.series(), x + icon / 2, y);
            } else if (wide) dataPoint(x, y - icon / 2, icon, icon, entry.color());
            else squareKey(marks, entry.color(), entry.pen(), x, y, icon);
            float drop = radar ? .35f * size - .75f : size * (wide ? .36f : .28f);
            float baseline = y + drop * scale;
            for (var part : block.captions().get(i)) {
                label(part, x + icon + indent * scale, baseline, text.scaled(scale), START, 0, (slot - sw) * scale);
                baseline += 1.2f * size * scale;
            }
            if (column + 1 == block.columns().length) {
                x = start;
                y += fixed == null ? pitch * scale : pitch;
            } else x += (slot + gap) * scale;
        }
    }

    private static void lineKey(List<VectorMark> marks, Series series, float x, float y, float width,
                                float weight, float markerSize) {
        shape(marks, new Line2D.Float(x, y, x + width, y), Ink.NONE, series.stroke(), weight);
        marker(marks, series, x + width / 2, y, markerSize);
    }

    private static void squareKey(List<VectorMark> marks, Ink color, Pen pen, float x, float y, float size) {
        if (size > 0) shape(marks, new Rectangle2D.Float(x, y - size / 2, size, size), color, pen.ink(), pen.weight());
    }

    private float layoutWidth(Rectangle2D.Float fixed, boolean side, float pt, boolean grid) {
        if (fixed != null) return fixed.width;
        if (!side) return width - 2 * pt;
        // 普通侧栏图例按图表外框的约三分之一分行，图标和内边距占用该预算。
        return grid ? Math.max(pt, width / 3 - .4f * pt) : (right - left) * .32f;
    }

    // inner 是坐标轴围出的净绘图区，不再扣除图例、标题和轴标签。
    // 三维投影、极坐标和带数据表的图仍由各自的布局处理。
    private Rectangle2D.Float innerPlot() {
        if (data.extended || projection != null || radar || data.radial() || child(data.plot, "dTable") != null) return null;
        return manualInner(true);
    }

    private Rectangle2D.Float manualInner(boolean fit) {
        var layout = child(child(data.plot, "layout"), "manualLayout");
        return "inner".equals(val(child(layout, "layoutTarget"))) ? manualBox(data.plot, fit) : null;
    }

    // 仅 edge 坐标和按图幅给出的宽高能直接解析成独立矩形。
    private Rectangle2D.Float manualBox(Element owner) {
        return manualBox(owner, false);
    }

    private Rectangle2D.Float manualBox(Element owner, boolean inner) {
        var layout = child(child(owner, "layout"), "manualLayout");
        if (!"edge".equals(val(child(layout, "xMode"))) || !"edge".equals(val(child(layout, "yMode")))
                || !"factor".equals(or(val(child(layout, "wMode")), "factor"))
                || !"factor".equals(or(val(child(layout, "hMode")), "factor"))) return null;
        double x = numeric(val(child(layout, "x")), -1), y = numeric(val(child(layout, "y")), -1);
        double w = numeric(val(child(layout, "w")), -1), h = numeric(val(child(layout, "h")), -1);
        if (x < 0 || y < 0 || w <= 0 || h <= 0) return null;
        if (inner) {
            // 净绘图区的起点与尺寸分别有效时，先保留尺寸并移回图框。图例与饼图仍需完整的有效矩形。
            if (x >= 1 || y >= 1 || w > 1 || h > 1) return null;
            x = Math.min(x, 1 - w);
            y = Math.min(y, 1 - h);
        } else if (x + w > 1.001 || y + h > 1.001) return null;
        var box = new Rectangle2D.Float((float) x * width, (float) y * height, (float) w * width, (float) h * height);
        return box.x + box.width > box.x && box.y + box.height > box.y ? box : null;
    }

    private void reservePieLegend(Element owner, Rectangle2D.Float box) {
        if (!on(child(owner, "overlay"))) {
            // 手动移过的图例不一定仍在 legendPos 那一侧，只扣除与绘图区不重叠的外沿。
            var area = manualBox(data.plot);
            if (area == null ? legend.equals("l") : box.x + box.width <= area.x) left = Math.max(left, box.x + box.width);
            else if (area == null ? legend.equals("r") : box.x >= area.x + area.width) right = Math.min(right, box.x);
            else if (area == null ? legend.equals("t") : box.y + box.height <= area.y) top = Math.max(top, box.y + box.height);
            else if (area == null || box.y >= area.y + area.height) bottom = Math.min(bottom, box.y);
        }
    }

    // 扇区名称常是完整的分类说明。先按最长项决定列数，再按每行的实际行数留高。
    private boolean pieLegend(List<ChartLegend> items, TextStyle style, ChartLegend.Grid grid, float gap,
                              Rectangle2D.Float box, float singleRowScale) {
        float pt = style.size(), longest = 0;
        for (float column : grid.columns()) longest = Math.max(longest, column);
        float space = box == null ? right - left : box.width;
        int columns = Numbers.clamp((int) ((space + gap) / (longest + gap + pt)), 1, items.size());
        float cell = Math.min((space + gap) / columns, longest + gap + pt);
        float indent = Math.min(pt, cell * .25f), limit = Math.max(1, cell - gap - indent);
        var wrapped = grid.captions().stream().map(lines -> lines.stream()
                .flatMap(part -> lettering.wrap(part, style, limit).stream()).toList()).toList();
        var rows = new float[(items.size() - 1) / columns + 1];
        for (int i = 0; i < items.size(); i++) {
            rows[i / columns] = Math.max(rows[i / columns], wrapped.get(i).size() * 1.2f * pt + 6);
        }
        float total = 0;
        for (float row : rows) total += row;
        float scale = Numbers.clamp((box == null ? (bottom - top) * .55f : box.height) / total, 0, 1);
        if (singleRowScale > scale) return false;
        if (box == null) {
            float block = total * scale;
            boolean above = legend.equals("t");
            box = new Rectangle2D.Float(left, above ? top : bottom - block, space, block);
            if (above) top += block;
            else bottom -= block;
        }
        float start = box.x + (space - columns * cell + gap) / 2;
        float y = box.y + (box.height - total * scale) / 2;
        float font = pt * scale, icon = Math.min(indent, font * .6f);
        var scaled = style.scaled(scale);
        for (int i = 0; i < items.size(); i++) {
            float x = start + i % columns * cell, center = y + rows[i / columns] * scale / 2;
            var entry = items.get(i);
            squareKey(marks, entry.color(), entry.pen(), x, center, icon);
            var lines = wrapped.get(i);
            float line = center - (lines.size() - 1) * font * .6f + font * .3f;
            for (String s : lines) {
                label(s, x + indent, line, scaled, START, 0, limit);
                line += font * 1.2f;
            }
            if ((i + 1) % columns == 0) y += rows[i / columns] * scale;
        }
        return true;
    }

    private ChartAxis range(boolean x) {
        return range(x, 0);
    }

    private ChartAxis range(boolean x, int radarCapacity) {
        var domain = x ? data.xDomain : data.yDomain;
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        if (stacked && !x) {
            double[] positive = new double[keys.size()], negative = new double[keys.size()];
            if (!domain.log()) min = max = 0;
            var totals = percent && domain.log() ? totals() : null;
            for (var s : data.series) {
                for (var entry : s.values().entrySet()) {
                    int i = column(entry.getKey());
                    double v = entry.getValue();
                    if (totals != null) v /= totals[i];
                    double value = v < 0 ? (negative[i] += v) : (positive[i] += v);
                    min = Math.min(min, value);
                    max = Math.max(max, value);
                }
            }
        } else {
            // 明示补零时，缺少共享分类的系列也会画出零点。只用缓存数值取范围会把它夹到窄区间边缘。
            if (!x && !domain.log() && "zero".equals(val(child(data.chart, "dispBlanksAs")))
                    && (data.combined || List.of("lineChart", "areaChart", "line3DChart", "area3DChart").contains(data.kind))
                    && traceSeries.stream().anyMatch(s -> s.values().size() < keys.size())) {
                min = max = 0;
            }
            for (var s : data.series) {
                for (double value : (x ? s.xs() : s.values()).values()) {
                    min = Math.min(min, value);
                    max = Math.max(max, value);
                }
            }
        }
        return ChartAxis.scale(x ? data.xAxis : data.yAxis, min, max, !x && percent, radarCapacity,
                x ? ChartAxis.Display.read(data.xAxis) : data.display, domain);
    }

    private TextStyle axisHeading(Element title) {
        var base = labelStyle(title, axisColor);
        var run = find(child(title, "tx"), "rPr");
        float pt = Numbers.clamp(number(attr(run, "sz"), Math.round(base.size() * 100)) / 100f, 1, 400);
        return textStyle(base.fonts(), pt, data.styles.drawingColor(child(run, "solidFill"), base.color()))
                .withFont("", ChartEx.flag(run, "b", ChartEx.flag(find(title, "defRPr"), "b", presetColumns || base.bold())), ChartEx.flag(run, "i", base.italic()))
                .withTracking(base.tracking());
    }

    private ChartSideText unitLabel(String caption) {
        var owner = child(child(data.yAxis, "dispUnits"), "dispUnitsLbl");
        return ChartSideText.measure(lettering, caption, axisHeading(owner),
                child(child(owner, "layout"), "manualLayout"));
    }

    private float tickGap(TextStyle style) {
        return style.size() * (data.extended && !rightAxis ? .73f : .92f);
    }

    private float valueLabelWidth(ChartAxis axis, TextStyle style) {
        float longest = 0;
        for (int i = 0; i <= axis.intervals(); i++)
            longest = Math.max(longest, lettering.width(axis.label(axis.tick(i)), style));
        return longest;
    }

    // 手动 inner 需要同时容纳数值刻度和末端分类标签。先平移原矩形，空间不足才缩短轴长。
    private Rectangle2D.Float fitTicks(Rectangle2D.Float inner, ChartAxis axis, TextStyle style,
                                       CategoryAxis scale, TextStyle labels) {
        var categories = scale.names;
        float margin = valueLabelWidth(axis, style) + tickGap(style) + 1;
        float halfLine = (style.size() + 1) / 2;
        if (margin >= width || 2 * halfLine >= height) return inner;
        float end = 0, foot = halfLine;
        if (labels != null && !categories.isEmpty()) {
            float em = labels.size();
            foot = Math.max(foot, em * 1.9f);
            int n = categories.size();
            float angle = scale.angle();
            String last = reverseCategories != rightAxis ? Lists.first(categories) : Lists.last(categories);
            float overhang = angle == 0 ? lettering.width(last, labels) / 2
                    : Math.abs(angle) == 90 ? 0 : .95f * em * (float) Math.abs(Math.sin(Math.toRadians(angle)));
            // 居中于刻度区间的标签已有半个区间可用。轴端与文字框共用两侧各 3 pt 的留白。
            float inset = scale.between ? Math.min(inner.width, width - margin) / (2 * n) : 0;
            // 水平分行的标签由各自的槽位约束，整句的宽度不能反过来挤窄这些槽位。
            if (angle == 0 && inset > 0) overhang = Math.min(overhang, inset);
            end = Math.max(0, 6 + overhang - inset);
        }
        // 额外留白不足时仍要保留原本可见的数值刻度。
        if (margin + end >= width) end = 0;
        if (halfLine + foot >= height) foot = halfLine;
        float w = Math.min(inner.width, width - margin - end);
        float h = Math.min(inner.height, height - halfLine - foot);
        float min = rightAxis ? end : margin, max = width - (rightAxis ? margin : end) - w;
        float x = Numbers.clamp(inner.x, min, Math.max(min, max));
        float y = Numbers.clamp(inner.y, halfLine, Math.max(halfLine, height - foot - h));
        return new Rectangle2D.Float(x, y, w, h);
    }

    private record AxisLabels(TextStyle values, TextStyle categories, TextStyle along, float height,
                              boolean showValues, boolean hideAxis) {}

    private AxisLabels axisLabels(CategoryAxis scale, ChartAxis axis) {
        boolean extended = data.extended;
        boolean hidden = extended && ChartEx.flag(data.yAxis, "hidden", false);
        boolean show = extended ? !hidden && child(data.yAxis, "tickLabels") != null : labels(data.yAxis);
        var axisProps = child(data.xAxis, "txPr");
        var categoryStyle = labelStyle(axisProps, axisColor);
        var baseStyle = textStyle(fonts, size, axisColor);
        // 图幅缩放只用于估算。显式的轴标字号、字族和字形同时用于量宽、排刻度和绘制。
        var valueProps = child(data.yAxis, "txPr");
        var defaults = child(data.space, "txPr");
        var valueStyle = extended || projection != null || valueProps == null && defaults == null ? baseStyle
                : labelFace(valueProps, axisColor, defaults);
        // 初始的单行留白以图表基础字号为上限，多行的增量随后按实际分类字号结算。
        var alongStyle = horizontal ? valueStyle
                : scatter && axisProps != null || !extended && !scale.dates && categoryStyle.size() < size ? categoryStyle : baseStyle;
        boolean middle = scale.middle(axis);
        float labelHeight = alongStyle.size() * (extended ? 1.36f : classic ? middle ? 0 : 1.36f : 2.12f);
        return new AxisLabels(valueStyle, categoryStyle, alongStyle, labelHeight, show, hidden);
    }

    private record BarLayout(Chart3D.Columns volumes, double[] totals, List<Map<Integer, BarLabel>> captions) {}

    private void cartesian(Rectangle2D.Float inner, float labelFloor) {
        float left = this.left, right = this.right, top = this.top, bottom = this.bottom;
        var xAxis = scatter ? range(true) : null;
        boolean box = data.kind.equals("boxWhisker");
        var waterfall = data.kind.equals("waterfall") ? new Waterfall(data, keys) : null;
        boolean extended = data.extended;
        var table = !extended && !horizontal && !scatter ? child(data.plot, "dTable") : null;
        var scale = new CategoryAxis(this, horizontal, reverseCategories, scatter, table != null);
        boolean dates = scale.dates, xLabels = scale.visible;
        var categories = scale.names;
        var boxes = box ? ChartEx.statistics(data, categories) : List.<ChartEx.Box>of();
        boolean layers = projection != null && !horizontal
                && (!bars || "standard".equals(val(child(data.seriesGroup, "grouping"))));
        double[] barTotals = bars && percent && !layers ? totals() : null;
        boolean projectedBars = bars && projection != null && !layers;
        var volumes = projectedBars ? projection.columns(stacked, barTotals) : null;
        var cluster = projectedBars ? projection.cluster(scale, barWidth(1), manualInner(false)) : null;
        var axis = box ? ChartEx.range(data, boxes) : waterfall != null ? waterfall.axis
                : cluster != null ? cluster.axis(bottom - top) : range(false);
        var styles = axisLabels(scale, axis);
        boolean yLabels = styles.showValues();
        var valueStyle = styles.values();
        var categoryStyle = styles.categories();
        float labelHeight = styles.height();
        int n = categories.size();
        boolean atBottom = scale.below(axis);
        String xTitle = title(data.xAxis, "Axis Title");
        String yTitle = title(data.yAxis, "Axis Title");
        String unit = yLabels ? axis.display().caption() : "";
        if (horizontal && !unit.isBlank()) {
            var inline = unit.replace('\n', ' ').strip();
            yTitle = yTitle.isBlank() ? inline : yTitle + " " + inline;
        }
        var units = horizontal || unit.isBlank() ? null : unitLabel(unit);
        String below = horizontal ? yTitle : xTitle, side = horizontal ? xTitle : yTitle;
        float sideWidth = (extended ? 2.1f : 1.7f) * size;
        var sideOwner = child(horizontal ? data.xAxis : data.yAxis, "title");
        var sideLayout = horizontal || extended ? null : child(child(sideOwner, "layout"), "manualLayout");
        if (!"edge".equals(val(child(sideLayout, "xMode"))) && !"edge".equals(val(child(sideLayout, "yMode")))) sideLayout = null;
        var sideStyle = units == null && inner == null && !presetColumns && sideLayout == null
                ? textStyle(fonts, table == null ? size * 1.1f : size, axisColor) : axisHeading(sideOwner);
        var heading = side.isBlank() ? null : ChartSideText.measure(lettering, side, sideStyle, sideLayout);
        boolean freeTitle = heading != null && heading.fixedX();
        boolean reverseValues = axis.reverse();
        var barLabels = bars ? barSeries.stream().map(s -> barLabels(s, reverseValues)).toList()
                : List.<Map<Integer, BarLabel>>of();
        ChartText.CategoryColumn column = null;
        float inset = size * .9f;
        // 横条图的分类文字可以占外侧独立一列，或跟随图内的数值轴交点。
        var dock = horizontal && xLabels && projection == null ? CategoryDock.of(scale.position, axis, scale.crossing) : null;
        float labelSpace = table == null && (horizontal ? yLabels : xLabels) ? labelHeight : 0;
        float titleSpace = below.isBlank() ? 0 : sideWidth;
        if (dock != null) {
            float budget = inner == null ? (right - left) / 2 - inset
                    : dock.available(inner, width) - size * 1.3f;
            float available = inner == null ? bottom - top - labelSpace - titleSpace : inner.height;
            column = lettering.column(categories, categoryStyle, Math.max(.1f, budget), available / n, scale.wrap);
        }
        float categoryEdge;
        float tableMargin = 0;
        if (inner == null) {
            float space = 0;
            if (column != null) space = dock.atAxis() ? 0 : column.width();
            else if (horizontal && xLabels) {
                for (var s : categories) space = Math.max(space, lettering.width(s, categoryStyle));
            } else if (!horizontal && yLabels) {
                space = valueLabelWidth(axis, valueStyle);
            }
            if (column == null && classic && !data.office2010Lines) space *= 1.08f;
            if (!horizontal && yLabels && dates) {
                space += size * .08f;
            }
            if (extended) {
                left += Math.min(styles.hideAxis() ? .15f * size : space + (box ? .70f : .735f) * size, (right - left) * .42f);
                if (!yLabels || waterfall != null && axis.high() <= 0) top -= .48f * size;
                if (!xLabels) bottom += (scale.hidden && box ? .45f : scale.hidden ? 0 : -.15f) * size;
            } else if (space > 0) {
                float margin = column != null ? space + inset : Math.min(space + tickGap(valueStyle), (right - left) * .42f);
                if (table != null) {
                    // 系列列和刻度占用同一侧的两个高度带，取两者的外沿。手动标题仍可独立放置。
                    if (!rightAxis) tableMargin = margin;
                    if (dates) left = Math.max(left, Math.min(10, margin));
                    else left += Math.min(presetColumns ? 10 : size * (projection == null ? 1.15f : 2), margin);
                    if (rightAxis) right -= Math.min(space + size * .5f, (right - left) * .35f);
                } else if (column != null ? dock.high() : rightAxis) right -= margin;
                else left += margin;
            }
            bottom -= labelSpace;
            if (classic && (horizontal || scatter)) {
                var along = horizontal ? axis : xAxis;
                right -= lettering.width(along.label(along.high()), styles.along()) * .54f;
            } else if (classic && "midCat".equals(val(child(data.yAxis, "crossBetween")))) {
                right -= measure(Lists.last(categories), size) * .54f;
            }
            if (units != null) {
                sideWidth += units.extra();
                if (heading != null && !freeTitle && heading.length() + units.length() + size > bottom - top - titleSpace)
                    sideWidth += 1.3f * sideStyle.size();
            }
            if (units != null || !side.isBlank() && (table == null || !freeTitle)) {
                if (rightAxis) right -= sideWidth;
                else left += sideWidth;
            }
            if (!below.isBlank()) {
                label(below, (left + right) / 2, bottom + (extended ? 1.64f : 1.6f) * size, size * 1.1f, axisColor, MIDDLE, 0, right - left);
                bottom -= titleSpace;
            }
            if (projection != null && bars && cluster == null && right > left && bottom > top) {
                float margin = Math.min(size, (right - left) * .1f);
                if (horizontal) {
                    left += margin * .75f;
                    right -= margin * (barLabels.stream().anyMatch(b -> !b.isEmpty()) ? 1.95f : 1);
                } else {
                    right -= margin;
                    if (table != null) {
                        left += margin * .65f;
                        right -= margin * 1.35f;
                    }
                }
            }
            // 外侧列先占位，条形及数值标签只可使用列内沿之间的净空。
            float start = dock != null && dock.low() ? left - inset : 0;
            float end = dock != null && dock.high() ? right + inset : width;
            if (right > left && bottom > top && horizontal && bars) {
                float origin = left;
                var reserved = reserveBarEnds(new ChartArea(left, top, right, bottom), axis, barLabels, start, end);
                left = reserved.left();
                right = reserved.right();
                if (dock != null && dock.atAxis()) {
                    left = dock.fit(left, right, origin + inset + column.width());
                }
            }
            categoryEdge = dock != null && dock.high() ? end : start;
        } else {
            if (yLabels && !horizontal && projection == null) {
                inner = fitTicks(inner, axis, valueStyle, scale, atBottom ? categoryStyle : null);
            }
            // 分类标签只使用框外的剩余高度折行。
            left = inner.x;
            right = left + inner.width;
            categoryEdge = dock != null && dock.high() ? right + inset : left - inset;
            top = inner.y;
            bottom = top + inner.height;
            if (!below.isBlank()) {
                var title = child(horizontal ? data.yAxis : data.xAxis, "title");
                var text = axisHeading(title);
                var caption = titleLabel(child(child(title, "layout"), "manualLayout"), below, text, labelFloor - .4f * text.size(), lettering.width(below, text));
                marks.add(caption);
                labelFloor = Math.min(labelFloor, caption.y() - text.size());
            }
        }
        if (right <= left || bottom <= top) return;
        float sideX = rightAxis ? width - size * .35f : table == null ? size * 1.35f : left + size * .35f;
        // ChartEx 在左侧内边距之后单独分配标题列，旋转基线取该列中心。
        if (extended) sideX = .6f * size + sideWidth / 2;
        ChartTable boxTable = null;
        if (table != null) {
            var text = labelStyle(child(table, "txPr"), axisColor);
            float end = bottom;
            if (legend.isEmpty() && below.isBlank()) {
                end = classic ? bottom + .3f * text.size() : Math.max(bottom, height - (dates ? text.size() : 5));
            }
            // 二维手动 inner 限定前轴和表格上沿。三维还要由投影决定前轴的实际位置。
            var requested = projection == null ? manualInner(true) : null;
            float minAxis = left + Math.max(0, tableMargin - size);
            if (requested != null && (requested.y >= end || requested.x + requested.width <= left)) requested = null;
            if (requested != null) {
                top = requested.y;
                minAxis = Math.max(minAxis, requested.x);
                right = requested.x + requested.width;
            }
            var constraint = new ChartTable.Axis(new ChartArea(left, top, right, bottom), cluster, minAxis);
            if (freeTitle && !rightAxis && yLabels) {
                float x = heading.baseline(width);
                float gap = tickGap(valueStyle);
                constraint = constraint.exclude(x - titleAscent(sideStyle) + gap,
                        x + .35f * sideStyle.size() + heading.extra() + valueLabelWidth(axis, valueStyle) + gap);
            }
            boxTable = ChartTable.layout(this, table, text, legendSymbol() / size,
                    end, constraint, dates, classic);
            left = boxTable.columns().start();
            if (requested != null) {
                float preferred = requested.y + requested.height + (xLabels ? labelHeight : 0);
                boxTable = boxTable.at(Math.min(boxTable.top(), preferred));
            }
            bottom = boxTable.top();
        }
        if (table != null && xLabels) bottom -= labelHeight;
        var measured = new ChartArea(left, top, right, bottom);
        if (units == null) ChartSideText.draw(this, measured, heading, null, sideX, 0);
        var groups = atBottom && scale.between ? data.categoryGroups() : List.<Map<Integer, String>>of();
        var columns = boxTable == null ? null : boxTable.columns();
        float span = columns != null ? columns.width() : cluster == null ? measured.width()
                : cluster.frontWidth(measured.width(), measured.height(), measured.left());
        var labels = scale.layout(measured, categoryStyle, inner != null, span, labelFloor, atBottom, groups, size);
        var background = labels.area();
        Chart3D.Plane plane;
        if (cluster != null) {
            // 只有自动框在分类名占位后改变了净空，才需要重新按比例约束前轴。
            if (columns == null && !background.equals(measured)) {
                span = cluster.frontWidth(background.width(), background.height(), background.left());
            }
            plane = cluster.fit(background, span, columns == null ? background.left() : columns.minimum());
            if (volumes != null) volumes.fit(plane.cluster(), barWidth(plane.axes().width()));
            // 只平移表格，日期轴等已留出的中间区域保持不变。
            if (boxTable != null) boxTable = boxTable.at(boxTable.top() + (plane.axes().bottom() - background.bottom()));
            background = plane.axes();
        } else if (projectedBars) {
            float bar = barWidth(horizontal ? background.height() : background.width());
            plane = projection.columnPlane(background, bar, horizontal, volumes, table != null);
        } else plane = new Chart3D.Plane(background);
        var front = plane.axes();
        // 图例、数据表、分类标签等均已占位。按最终轴长容纳一行标签，数值范围与数据坐标不变。
        if (yLabels && projection == null && !extended && !percent
                && child(data.yAxis, "majorUnit") == null && !axis.domain().log()) {
            if (horizontal) {
                float longest = valueLabelWidth(axis, valueStyle);
                axis = axis.fitLabels(front.width(), longest + .5f * valueStyle.size());
            } else axis = axis.fitLabels(front.height(), valueStyle.size());
        }
        var axes = new Axes(front, axis, xAxis, scale, plane.cluster());
        var plotFill = child(child(data.plot, "spPr"), "solidFill");
        if (plotFill != null) rect(background.left(), background.top(), background.width(), background.height(),
                data.ink(plotFill, Ink.NONE), Ink.NONE, 0);
        if (layers) {
            projection.layers(axes, stacked, percent, gridInk);
            if (boxTable != null) boxTable.draw(this, table, projection.frontX(false), projection.frontX(true), scale);
        } else {
            if (boxTable != null) boxTable.draw(this, table, background.left(), background.right(), scale);
            if (plane.floor() != null) marks.add(plane.floor());
        }
        // 各类投影都要在轴长与刻度确定后布置倍率说明，三维分层只接管绘图区。
        if (units != null) {
            float ticks = valueLabelWidth(axis, valueStyle) + tickGap(valueStyle);
            float gap = ticks + units.style().size() * .5f;
            ChartSideText.draw(this, front, heading, units,
                    rightAxis ? front.right() + gap : front.left() - gap - units.extra(), ticks);
        }
        if (layers) return;
        if (horizontal && xLabels && column == null) {
            column = lettering.column(categories, categoryStyle, front.left() - 1.3f * size, axes.slot(), scale.wrap);
        }
        drawAxes(axes, styles, new BarLayout(volumes, barTotals, barLabels), waterfall, boxes);
        if (xLabels && !scatter) {
            float edge = dock == null ? front.left() - inset : dock.atAxis() ? axes.baseline() - inset : categoryEdge;
            drawCategories(axes, labels, labelHeight, column, edge, dock != null && dock.high() ? START : END);
        }
    }

    // 绘制只消费已结算的坐标轴与标签。默认基线在柱体下方，显式基线覆盖柱底。
    private void drawAxes(Axes axes, AxisLabels styles, BarLayout columns, Waterfall waterfall, List<ChartEx.Box> boxes) {
        var axis = axes.values();
        var scale = axes.categories();
        boolean grid = child(data.yAxis, "majorGridlines") != null;
        var categoryLine = child(child(data.xAxis, "spPr"), "ln");
        var categoryPen = axisStroke(data.xAxis);
        boolean styled = !data.extended && !scatter && (!categoryPen.visible() || child(categoryLine, "solidFill") != null
                || !attr(categoryLine, "w").isEmpty() || (horizontal || projection != null) && explicitAxis(data.xAxis));
        var stroke = styled ? categoryPen : null;
        var area = axes.area();
        float baseline = axes.baseline();
        ticks(axes, axis, horizontal, grid, styles.showValues() ? styles.values() : null, stroke, scale.crossing);
        if (data.extended) {
            if (!styles.hideAxis()) grid(area.left(), area.top(), area.left(), area.bottom(), true);
            if (!scale.hidden && (!grid || gridInk.opacity() < 1)) {
                grid(area.left(), area.bottom(), area.right(), area.bottom(), true);
            }
            if (waterfall != null) waterfall.draw(this, axes);
            else ChartEx.boxes(this, axes, boxes);
        } else if (scatter) {
            ticks(axes, axes.xs(), true, child(data.xAxis, "majorGridlines") != null,
                    scale.visible ? styles.along() : null, null, 0);
            valueAxis(axes, styles.values().size());
            traces(axes, false);
        } else {
            if (stroke == null) {
                if (horizontal) line(baseline, area.top(), baseline, area.bottom(), gridInk, .75f);
                else if (axes.depth() != null || !grid || axis.low() != scale.crossing)
                    line(area.left(), baseline, area.right(), baseline, gridInk, .75f);
            }
            valueAxis(axes, styles.values().size());
            if (stroke == null && !horizontal && projection == null) {
                categoryTicks(axes, categoryPen, styles.categories().size());
            }
            if (bars) {
                var captions = bars(axes, columns);
                if (data.combined) traces(axes, false);
                marks.addAll(captions);
            } else if (data.kind.equals("stockChart")) stock(axes);
            else traces(axes, data.kind.equals("areaChart"));
            // 分类基线覆盖柱底。无色或删除轴只关闭自身，不应抹去同位置的主网格。
            if (stroke != null && stroke.visible()) categoryAxis(axes, stroke, styles.categories().size());
        }
    }

    private void drawCategories(Axes axes, CategoryAxis.Layout labels, float lineHeight,
                                CategoryColumn column, float edge, Align align) {
        var scale = axes.categories();
        var area = axes.area();
        var text = labels.labels();
        var style = text.style();
        float base = switch (scale.position) {
            case "high" -> area.top() - 1.9f * size;
            default -> scale.middle(axes.values()) ? axes.baseline() : area.bottom();
        };
        for (int i = 0; i < scale.names.size(); i += text.interval()) {
            if (horizontal) {
                var lines = column.rows().get(i);
                float y = axes.category(i) + .3f * style.size() - (lines.size() - 1) * column.pitch() / 2;
                for (var line : lines) {
                    if (!line.isBlank()) marks.add(new Label(line, edge, y, style, align, 0, column.width()));
                    y += column.pitch();
                }
            } else categoryLabel(scale.names.get(i), axes.category(i), base, text);
        }
        float y = area.bottom() + text.extra() + lineHeight;
        for (var group : labels.groups()) {
            categoryGroups(axes, group, y, labels.groupHeight());
            y += labels.groupHeight();
        }
    }

    // low、high 标明外侧。nextTo 依附实际交点，交点在左边界时同 low 一样需要整列净宽。
    private record CategoryDock(boolean high, float fraction) {
        static CategoryDock of(String position, ChartAxis axis, double crossing) {
            boolean next = position.isEmpty() || "nextTo".equals(position);
            return new CategoryDock("high".equals(position), next ? axis.fraction(crossing) : 0);
        }

        boolean atAxis() { return fraction > 0; }
        boolean low() { return !high && !atAxis(); }

        // 按已为外置数值留位的最终右端求解。左端 + 轴长 × 比例 ≥ 分类列所需净空。
        float fit(float left, float right, float minimum) {
            if (fraction >= 1 || minimum >= right) return left;
            return Math.max(left, (minimum - fraction * right) / (1 - fraction));
        }

        float available(Rectangle2D.Float inner, float width) {
            return high ? width - inner.x - inner.width : inner.x + fraction * inner.width;
        }
    }

    private void categoryGroups(Axes axes, Map<Integer, String> group, float base, float step) {
        var area = axes.area();
        float slot = axes.slot();
        int end = keys.size();
        for (var entry : Lists.reversed(new ArrayList<>(group.entrySet()))) {
            int start = column(entry.getKey());
            if (start < 0 || start >= end) continue;
            float width = (end - start) * slot;
            float x = reverseCategories ? area.right() - start * slot - width : area.left() + start * slot;
            label(entry.getValue(), x + width / 2, base + .65f * step, Math.min(size, step * .8f),
                    axisColor, MIDDLE, 0, width);
            line(x, area.bottom(), x, base + step, gridInk, .75f);
            end = start;
        }
        line(area.right(), area.bottom(), area.right(), base + step, gridInk, .75f);
    }

    String tableEdge() { return presetColumns ? "868686" : axisColor; }

    int column(int key) { return java.util.Collections.binarySearch(keys, key); }

    private void categoryLabel(String text, float x, float base, CategoryAxis.Labels layout) {
        float pt = layout.style().size();
        if (layout.rows().isEmpty()) {
            float y = base + pt * (data.extended ? 1.68f : 1.6f);
            for (var line : cachedLines(text)) {
                label(line, x, y, layout.style(), MIDDLE, 0, layout.maxWidth());
                y += pt * 1.22f;
            }
            return;
        }
        float angle = layout.angle();
        double radians = Math.toRadians(angle);
        float xx = x - .35f * pt * (float) Math.sin(radians);
        float y = base + pt * (.65f + .95f * (float) Math.cos(radians));
        Align align = angle < 0 ? END : angle > 0 ? START : MIDDLE;
        for (var line : layout.rows().get(text)) {
            if (!line.isBlank()) marks.add(new Label(layout.display().getOrDefault(line, line), xx, y,
                    layout.style(), align, angle, layout.limit(x, width), line));
            xx -= pt * 1.22f * (float) Math.sin(radians);
            y += pt * 1.22f * (float) Math.cos(radians);
        }
    }

    static boolean explicitAxis(Element axis) {
        return on(child(axis, "delete")) || child(child(axis, "spPr"), "ln") != null
                || child(axis, "majorTickMark") != null;
    }

    private float tickLength(Element axis, float em) {
        return projection != null || child(axis, "txPr") == null && child(data.space, "txPr") == null
                ? .32f * size : .3f * em;
    }

    // 轴线与刻度共用画笔。隐藏轴线不应关闭独立的标签或网格，反之亦然。
    private void valueAxis(Axes axes, float em) {
        var axis = axes.values();
        var area = axes.area();
        var pen = axisStroke(data.yAxis);
        if (!pen.visible()) return;
        boolean styled = bars && (horizontal || projection != null) ? explicitAxis(data.yAxis)
                : child(child(data.yAxis, "spPr"), "ln") != null;
        if (styled || classic && !scatter) {
            float x = rightAxis ? area.right() : area.left();
            if (horizontal) axisLine(pen, area.left(), area.bottom(), area.right(), area.bottom());
            else axisLine(pen, x, area.top(), x, area.bottom());
        }
        if (projection != null && !styled) return;
        float length = tickLength(data.yAxis, em);
        String minor = val(child(data.yAxis, "minorTickMark"));
        if (projection == null && !axis.domain().log() && tickVisible(minor)) {
            double unit = numeric(val(child(data.yAxis, "minorUnit")), 0);
            // 与主刻度同样约束过密的显式单位。自动次刻度以最终主刻度的五分之一分带。
            if (!(unit > 0) || (axis.high() - axis.low()) / unit > 100) unit = axis.step() / 5;
            if (unit > 0) valueTicks(axes, axis.linearGrid(axis.high(), unit), pen, minor, length * .75f);
        }
        valueTicks(axes, axis, pen, val(child(data.yAxis, "majorTickMark")), length);
    }

    private void valueTicks(Axes axes, ChartAxis axis, Pen pen, String mode, float length) {
        var area = axes.area();
        if (!tickVisible(mode)) return;
        for (int i = 0; i <= axis.intervals(); i++) {
            float pos = axes.value(axis.tick(i));
            if (horizontal) tick(mode, length, pos, area.bottom(), 0, 1, pen);
            else tick(mode, length, rightAxis ? area.right() : area.left(), pos, rightAxis ? 1 : -1, 0, pen);
        }
    }

    Pen axisStroke(Element axis) {
        var ln = child(child(axis, "spPr"), "ln");
        float weight = number(attr(ln, "w"), data.office2010Lines ? 6350 : 9525) / 12700f;
        var stroke = on(child(axis, "delete")) ? Ink.NONE : data.lineInk(axis, new Ink(or(gridInk.rgb(), axisColor)));
        return new Pen(stroke, weight);
    }

    void axisLine(Pen pen, float x1, float y1, float x2, float y2) {
        if (pen.visible() && (x1 != x2 || y1 != y2)) {
            line(x1, y1, x2, y2, pen.ink(), pen.weight());
        }
    }

    private void categoryAxis(Axes axes, Pen pen, float em) {
        var area = axes.area();
        float baseline = axes.baseline();
        if (horizontal) axisLine(pen, baseline, area.top(), baseline, area.bottom());
        else axisLine(pen, area.left(), baseline, area.right(), baseline);
        categoryTicks(axes, pen, em);
    }

    private void categoryTicks(Axes axes, Pen pen, float em) {
        String major = val(child(data.xAxis, "majorTickMark"));
        String minor = projection == null ? val(child(data.xAxis, "minorTickMark")) : "";
        if (!pen.visible() || !tickVisible(major) && !tickVisible(minor)) return;
        float length = tickLength(data.xAxis, em);
        int count = axes.categories().intervals();
        int skip = Math.max(1, number(val(child(data.xAxis, "tickMarkSkip")), 1));
        for (int i = 0; i <= count; i++) {
            if (i % skip != 0) continue;
            // 分类轴的次刻度落在相邻主刻度的中点。即使只显示次刻度，末端仍可见。
            if (tickVisible(minor)) {
                categoryTick(axes, pen, minor, length * .75f, Math.min(1, (i + skip * .5f) / count));
            }
            if (tickVisible(major)) categoryTick(axes, pen, major, length, (float) i / count);
        }
    }

    private void categoryTick(Axes axes, Pen pen, String mode, float length, float f) {
        float baseline = axes.baseline();
        float pos = axes.categories().tick(axes.area(), f);
        if (horizontal) tick(mode, length, baseline, pos, baseline == axes.area().right() ? 1 : -1, 0, pen);
        else tick(mode, length, pos, baseline, 0, baseline == axes.area().top() ? -1 : 1, pen);
    }

    private static boolean tickVisible(String mode) {
        return mode.equals("in") || mode.equals("out") || mode.equals("cross");
    }

    void majorTick(Element axis, float x, float y, int dx, int dy, Pen pen) {
        String mode = val(child(axis, "majorTickMark"));
        if (tickVisible(mode) && !on(child(axis, "delete"))) tick(mode, size * .32f, x, y, dx, dy, pen);
    }

    private void tick(String mode, float length, float x, float y, int dx, int dy, Pen pen) {
        float inside = mode.equals("out") ? 0 : length;
        float outside = mode.equals("in") ? 0 : length;
        axisLine(pen, x - dx * inside, y - dy * inside, x + dx * outside, y + dy * outside);
    }

    static boolean labels(Element axis) {
        return axis != null && !on(child(axis, "delete")) && !val(child(axis, "tickLblPos")).equals("none");
    }

    private void ticks(Axes axes, ChartAxis axis, boolean alongX, boolean grid, TextStyle style,
                       Pen stroke, double crossing) {
        var area = axes.area();
        var cluster = axes.depth();
        boolean opaqueBaseline = stroke != null && stroke.visible() && stroke.ink().opacity() == 1;
        for (int i = 0; i <= axis.intervals(); i++) {
            double v = axis.tick(i);
            boolean drawGrid = grid && !(opaqueBaseline && axis.fraction(v) == axis.fraction(crossing));
            if (alongX) {
                float x = area.x(axis.fraction(v));
                if (drawGrid && projection != null && gridInk.visible()) {
                    float d = size * .32f;
                    var shadow = gridInk.shade(-.42);
                    line(x, area.bottom(), x + d, area.bottom() - d, shadow, .75f);
                    line(x + d, area.top() - d, x + d, area.bottom() - d, shadow, .75f);
                } else if (drawGrid) line(x, area.top(), x, area.bottom(), gridInk, .75f);
                if (style != null) label(axis.label(v), x, area.bottom() + style.size() * 1.6f, style, MIDDLE, 0, 0);
            } else {
                float y = area.y(axis.fraction(v));
                if (cluster != null && (drawGrid || i == 0 && (stroke == null || stroke.visible()))) {
                    float dx = cluster.dx(), dy = cluster.dy();
                    if (dx != 0 || dy != 0) {
                        grid(area.left(), y, area.left() + dx, y - dy, false);
                        if (i == 0) grid(area.right(), y, area.right() + dx, y - dy, false);
                    }
                    grid(area.left() + dx, y - dy, area.right() + dx, y - dy, false);
                } else if (drawGrid) grid(area.left(), y, area.right(), y, false);
                if (style == null) continue;
                float x = rightAxis ? area.right() + tickGap(style) : area.left() - tickGap(style);
                label(axis.label(v), x, y + style.size() * (data.extended ? .36f : classic ? .31f : .27f),
                        style, rightAxis ? START : END, 0, 0);
            }
        }
    }

    private float barWidth(float span) {
        float gap = gapWidth / 100f;
        int count = stacked ? 1 : barSeries.size();
        float slot = span / keys.size();
        return slot / (1 + gap + (count - 1) * (1 - overlap));
    }

    // 旋转和柱内末端都依据最终文字框定位。图例键和可见外框也计入投影。
    private record BarLabel(LabelLines number, ValueStyle style, Insets pad, Rectangle2D bounds) {
        BarLabel(LabelLines number, ValueStyle style, Insets pad) {
            this(number, style, pad, style.angle == 0 && style.dock != ValueDock.INSIDE_END
                    ? null : style.frame(number, 0, 0, MIDDLE).getBounds2D());
        }

        private float gap(boolean horizontal, boolean high) {
            if (style.paint.visible()) return 3;
            return 3 + (horizontal ? (high ? pad.right() : pad.left()) : (high ? pad.bottom() : pad.top()));
        }

        // 两端各留净空。独立短柱的标签不能越过零轴，堆叠段则不能推向相邻段。
        float insideEnd(float base, float tip, boolean horizontal, boolean forward, boolean stacked) {
            float center = (float) (horizontal ? bounds.getCenterX() : bounds.getCenterY());
            float half = (float) (horizontal ? bounds.getWidth() : bounds.getHeight()) / 2;
            float span = Math.abs(tip - base);
            float fromBase = span - gap(horizontal, forward) - half;
            float min = gap(horizontal, !forward) + half;
            if (fromBase < min) fromBase = stacked ? span / 2 : min;
            return base + (forward ? fromBase : -fromBase) - center;
        }

        float fromZero(boolean rightward) {
            return gap(true, !rightward) + (float) bounds.getWidth();
        }

        float inset(boolean rightward) {
            return rightward ? pad.left() : pad.right();
        }

        // 文字框的两边留白不相等，旋转后的文字中心会偏离外框中心。
        float crossShift(boolean horizontal) {
            if (style.angle == 0 || style.paint.visible()) return 0;
            return (horizontal ? pad.top() - pad.bottom() : pad.left() - pad.right()) / 2;
        }

        float offset(boolean rightward) {
            if (style.angle == 0) return inset(rightward);
            return (style.paint.visible() ? 0 : inset(rightward)) + (float) bounds.getWidth() / 2;
        }

        float extent(boolean rightward) {
            if (style.angle != 0) return offset(rightward) + (float) bounds.getWidth() / 2;
            return (style.paint.visible() ? style.left + style.right : inset(rightward)) + number.width() + style.prefix();
        }
    }

    private boolean isFlatBarChart() {
        return data.kind.equals("barChart") && !data.combined;
    }

    private Map<Integer, BarLabel> barLabels(Series series, boolean reverse) {
        var captions = new ChartLabels(data, series);
        if (!captions.any()) return Map.of();
        var style = valueStyles(series, captions);
        var result = new HashMap<Integer, BarLabel>();
        series.values().forEach((k, v) -> {
            String label = captions.text(k, v);
            if (label.isBlank()) return;
            var face = style.apply(k);
            var body = captions.appearance(k).body();
            boolean flat = isFlatBarChart();
            // factor 在数值轴上按柱的伸展方向计。分类方向不随负值或反轴翻转。
            if (flat && face.shifted() && (v < 0) != reverse) face = face.reverseValueOffset(horizontal);
            var pad = flat ? body.projectedPadding() : body.pad();
            result.put(k, new BarLabel(lettering.labelLines(label, face.text), face, pad));
        });
        return result;
    }

    // 横向外置标签由最终格式化文字决定宽度。先给超出图框的部分留空间，
    // 同一套坐标再用于轴、柱体和标签，反向轴和负值均按实际端点判断。
    private ChartArea reserveBarEnds(ChartArea area, ChartAxis axis, List<Map<Integer, BarLabel>> labels,
                                     float startEdge, float endEdge) {
        float start = 0, end = 0;
        for (int i = 0; i < labels.size(); i++) {
            for (var entry : labels.get(i).entrySet()) {
                var caption = entry.getValue();
                var style = caption.style;
                boolean inside = style.dock == ValueDock.INSIDE_END;
                if (style.dock == ValueDock.CENTER || inside && stacked) continue;
                double value = barSeries.get(i).values().get(entry.getKey());
                boolean rightward = (value >= 0) != axis.reverse();
                // 柱内末端的标签在极短柱上仍要从零轴起容纳整个文字框。
                float f = axis.fraction(inside ? 0 : value);
                float span = rightward ? f : 1 - f;
                if (span <= 0) continue;
                float point = area.x(f);
                float available = rightward ? endEdge - point : point - startEdge;
                float needed = (inside ? caption.fromZero(rightward) : 3 + caption.extent(rightward))
                        + (rightward ? style.dx : -style.dx);
                if (needed <= available) continue;
                float extra = (needed - available + size) / span;
                if (rightward) end = Math.max(end, extra);
                else start = Math.max(start, extra);
            }
        }
        float limit = area.width() * .35f;
        return new ChartArea(area.left() + Math.min(limit, start), area.top(),
                area.right() - Math.min(limit, end), area.bottom());
    }

    private Ink barColor(PointStyle point, int column) {
        return varyBars && point.automaticFill() ? new Ink(data.styles.accent(column)) : point.fill();
    }

    BarPaint barPaint(Series series, int key, int column, double value) {
        var point = series.point(key);
        return point.bar(value, barColor(point, column), picture(series, key));
    }

    private List<VectorMark> bars(Axes axes, BarLayout layout) {
        var volumes = layout.volumes();
        var totals = layout.totals();
        var captions = layout.captions();
        var axis = axes.values();
        var cluster = axes.depth();
        if (barSeries.isEmpty()) return List.of();
        int count = stacked ? 1 : barSeries.size();
        float bar = barWidth(horizontal ? axes.area().height() : axes.area().width());
        double[] up = stacked ? new double[keys.size()] : null, down = stacked ? new double[keys.size()] : null;
        var labels = new ArrayList<VectorMark>();
        var placement = new HashMap<Integer, LabelSpace>();
        for (var series : captions) series.forEach((key, label) -> {
            if (label.style.shifted()) placement.computeIfAbsent(key, k -> new LabelSpace());
        });
        for (int j = 0; j < barSeries.size(); j++) {
            var series = barSeries.get(j);
            var labelsByPoint = captions.get(j);
            float offset = stacked ? 0 : (j - (count - 1) / 2f) * bar * (1 - overlap);
            for (var entry : series.values().entrySet()) {
                int key = entry.getKey(), i = column(key);
                double value = entry.getValue();
                if (percent && totals[i] == 0) continue;
                double v = percent ? value / totals[i] : value;
                double start = !stacked ? 0 : v < 0 ? down[i] : up[i];
                if (stacked) {
                    if (v < 0) down[i] += v;
                    else up[i] += v;
                }
                float p = axes.category(i) - bar / 2 + (horizontal != reverseCategories ? -offset : offset);
                float a = axes.value(start), b = axes.value(start + v);
                var paint = barPaint(series, key, i, value);
                if (volumes != null) {
                    volumes.bar(j, i, start, v, a, b, p, bar, horizontal, paint);
                } else {
                    float span = Math.abs(a - b), near = Math.min(a, b);
                    float x = horizontal ? near : p, y = horizontal ? p : near;
                    float w = horizontal ? span : bar, h = horizontal ? bar : span;
                    if (cluster != null) {
                        x += cluster.insetX();
                        y -= cluster.insetY();
                    }
                    if (projection != null) projection.box(x, y, w, h, bar, paint, cluster);
                    else if (w > 0 && h > 0) {
                        pointShape(new Rectangle2D.Float(x, y, w, h), paint.image(), paint.fill(),
                                paint.pen().ink(), paint.pen().weight());
                    }
                }
                var caption = labelsByPoint.get(key);
                if (caption != null) {
                    var space = placement.get(key);
                    var label = caption.style;
                    var text = caption.number;
                    float middle = p + bar / 2 + caption.crossShift(horizontal);
                    if (cluster != null) {
                        middle += cluster.dx() / 2;
                        a -= cluster.insetY();
                        b -= cluster.insetY();
                    } else if (volumes != null) {
                        middle += horizontal ? volumes.dy() : volumes.dx();
                        float shift = horizontal ? volumes.dx() : volumes.dy();
                        a += shift;
                        b += shift;
                    }
                    if (data.combined && label.dock == ValueDock.CENTER && Math.abs(a - b) < label.text.size()) {
                        // 短柱容不下居中数字时让出基线附近的折线及其标签。
                        float dy = (v >= 0) != axis.reverse() ? -label.text.size() * .65f : label.text.size();
                        label.place(labels, text, middle, b + dy, MIDDLE, space);
                    } else if (label.dock == ValueDock.INSIDE_END) {
                        boolean positive = (v >= 0) != axis.reverse();
                        boolean forward = horizontal ? positive : !positive;
                        float at = caption.insideEnd(a, b, horizontal, forward, stacked);
                        label.place(labels, text, horizontal ? at : middle,
                                horizontal ? middle + label.text.size() * .3f : at, MIDDLE, space);
                    } else if (label.dock == ValueDock.CENTER) {
                        float along = (a + b) / 2 + caption.crossShift(!horizontal);
                        label.place(labels, text, horizontal ? along : middle,
                                (horizontal ? middle : along) + label.text.size() * .3f, MIDDLE, space);
                    } else if (horizontal) {
                        // Word 横向外置标签从数值轴端点留 3pt，再计文字框内边距，与三维旋转角度无关。
                        boolean rightward = (v >= 0) != axis.reverse();
                        float distance = caption.offset(rightward);
                        var align = label.angle != 0 ? MIDDLE : rightward ? START : END;
                        float x = rightward ? b + 3 + distance : b - 3 - distance;
                        label.place(labels, text, x, middle + label.text.size() * .3f, align, space);
                    } else {
                        float shift = 3 + (cluster != null ? cluster.faceY()
                                : projection == null || volumes != null ? 0 : projection.labelShift(bar));
                        boolean above = (v >= 0) != axis.reverse();
                        float baseline;
                        if (label.angle != 0) {
                            float distance = shift + (float) caption.bounds.getHeight() / 2;
                            if (isFlatBarChart() && !label.paint.visible()) distance += above ? caption.pad.bottom() : caption.pad.top();
                            baseline = .3f * label.text.size() + (above ? -distance : distance);
                        } else baseline = above ? -shift - text.extra() / 2 : label.text.size() + text.extra() / 2;
                        label.place(labels, text, middle, b + baseline, MIDDLE, space);
                    }
                }
            }
        }
        return labels;
    }

    // 同一分类的柱形或折线标签，以及同一幅圆环的各标签，分别共享自己的占用区域。
    // 手动位置不安全时可回到自动位置，不改文字大小和颜色。
    final class LabelSpace {
        private final List<Rectangle2D> used = new ArrayList<>();

        void reserve(Rectangle2D box) {
            used.add(box);
        }

        // 手动位置优先。自动位置受阻，不能作为接受越过图幅的理由。
        Rectangle2D reserve(Rectangle2D normal, Rectangle2D requested) {
            var chosen = inside(requested) && (clear(requested) || !available(normal)) ? requested : normal;
            reserve(chosen);
            return chosen;
        }

        private boolean clear(Rectangle2D box) {
            return used.stream().noneMatch(box::intersects);
        }

        private Rectangle2D.Double within(Rectangle2D box, double x, double y, Insets pad) {
            double w = box.getWidth(), h = box.getHeight();
            // 先保住文本，内边距只有在整组容得下时才参与限位。
            double right = Math.max(0, width - w), bottom = Math.max(0, height - h);
            boolean across = pad.left() + pad.right() <= right;
            boolean down = pad.top() + pad.bottom() <= bottom;
            return new Rectangle2D.Double(Numbers.clamp(x, across ? pad.left() : 0, across ? right - pad.right() : right),
                    Numbers.clamp(y, down ? pad.top() : 0, down ? bottom - pad.bottom() : bottom), w, h);
        }

        // 明示方向只在最终旋转框超出图幅时让位。先取最短的入框平移，
        // 若移动后盖住标记，再从标记四侧选择最近的可用位置。手动绘图区和坐标轴不变。
        Rectangle2D fitMarker(Rectangle2D box, Point point, float gap) {
            if (inside(box)) return box;
            var fitted = within(box, box.getX(), box.getY(), Insets.ZERO);
            double x = fitted.x, y = fitted.y, w = fitted.width, h = fitted.height;
            if (gap == 0 || available(fitted)
                    && !fitted.intersects(point.x() - gap, point.y() - gap, gap * 2, gap * 2))
                return fitted;
            double distance = Double.POSITIVE_INFINITY;
            for (var candidate : List.of(
                    new Rectangle2D.Double(point.x() - gap - w, y, w, h),
                    new Rectangle2D.Double(point.x() + gap, y, w, h),
                    new Rectangle2D.Double(x, point.y() - gap - h, w, h),
                    new Rectangle2D.Double(x, point.y() + gap, w, h))) {
                double shift = Math.hypot(candidate.x - box.getX(), candidate.y - box.getY());
                if (shift < distance && available(candidate)) {
                    distance = shift;
                    fitted = candidate;
                }
            }
            return fitted;
        }

        private boolean inside(Rectangle2D box) {
            return box.getMinX() >= 0 && box.getMaxX() <= width && box.getMinY() >= 0 && box.getMaxY() <= height;
        }

        boolean available(Rectangle2D box) {
            return inside(box) && clear(box);
        }
    }

    // 标签的形状和位置由图表类型决定。底图、边线和透明度由同一份数据点外观决定。
    record LabelPaint(Ink fill, Ink edge, CellFill tile) {
        boolean visible() { return tile != null || fill.visible() || edge.visible(); }

        void draw(List<VectorMark> marks, Shape box) {
            if (tile != null) marks.add(new PatternLayer(box, tile, AffineTransform.getScaleInstance(tile.dot(), tile.dot())));
            shape(marks, box, tile == null ? fill : Ink.NONE, edge, .75f);
        }
    }

    LabelPaint labelPaint(ChartLabels.Appearance visual) {
        var style = visual.frame();
        var props = child(style, "spPr");
        var fill = child(props, "solidFill");
        return new LabelPaint(data.ink(fill, Ink.NONE), data.lineInk(style, Ink.NONE),
                DrawingPaint.tile(child(props, "pattFill"), null, data.styles));
    }

    // 色键占据标签首行前方的独立一列。Word 将文字连同此列对齐，旋转文字时色键仍水平。
    private record LabelKey(Series series, Ink color, Pen pen, float width, float advance) {
        // 7、10、15 磅单变量对照。线段长 1.92em，方块边长约 .55em，另留固定间隔。
        LabelKey(Series series, Ink color, Pen pen, float pt) {
            this(series, color, pen, (series.line() ? 1.92f : .55f) * pt, (series.line() ? 2.4f : 1.1f) * pt + 3);
        }

        void draw(List<VectorMark> marks, float start, float center) {
            float x = start + (advance - width) / 2 - .75f;
            if (series.line()) {
                lineKey(marks, series, x, center, width, series.weight(), Math.min(6, series.marker().size()));
            } else squareKey(marks, color, pen, x, center, width);
        }
    }

    private enum ValueDock { OUTSIDE, CENTER, INSIDE_END }

    private record ValueStyle(TextStyle text, ValueDock dock, LabelPaint paint,
                              float left, float right, float angle, float dx, float dy, LabelKey key) {
        boolean shifted() { return dx != 0 || dy != 0; }
        ValueStyle reverseValueOffset(boolean horizontal) {
            return new ValueStyle(text, dock, paint, left, right, angle, horizontal ? -dx : dx, horizontal ? dy : -dy, key);
        }
        float prefix() { return key == null ? 0 : key.advance; }
        float ascent() { return paint.visible() ? 1.12f : .8f; }

        float textStart(float x, Align align) {
            if (key == null || align == END) return x;
            return x + (align == START ? key.advance : key.advance / 2);
        }

        Shape frame(LabelLines number, float x, float y, Align align) {
            float size = text.size();
            boolean framed = paint.visible();
            float l = framed ? left : 0, r = framed ? right : 0;
            x = textStart(x, align);
            float w = number.width() + l + r;
            float start = x - (align == END ? w - r : align == MIDDLE ? w / 2 : l);
            Shape box = new Rectangle2D.Float(start, y - ascent() * size - number.extra() / 2,
                    w, (framed ? 1.6f : 1) * size + number.extra());
            if (angle != 0) box = AffineTransform.getRotateInstance(Math.toRadians(angle), x, y - .3f * size)
                    .createTransformedShape(box);
            if (key == null) return box;
            var bounds = box.getBounds2D();
            return new Rectangle2D.Double(bounds.getX() - key.advance, bounds.getY(),
                    bounds.getWidth() + key.advance, bounds.getHeight());
        }

        void place(List<VectorMark> marks, LabelLines number, float x, float y, Align align, LabelSpace space) {
            var box = space != null || paint.visible() || key != null ? frame(number, x, y, align) : null;
            Rectangle2D at = null;
            if (space != null) {
                var bounds = box.getBounds2D();
                if (shifted()) {
                    var moved = new Rectangle2D.Double(bounds.getX() + dx, bounds.getY() + dy,
                            bounds.getWidth(), bounds.getHeight());
                    at = space.reserve(bounds, moved);
                } else space.reserve(bounds);
            }
            draw(marks, number, x, y, align, box, at);
        }

        void draw(List<VectorMark> marks, LabelLines number, float x, float y, Align align, Shape box, Rectangle2D at) {
            var original = at == null ? null : box.getBounds2D();
            float tx = at == null ? 0 : (float) (at.getX() - original.getX());
            float ty = at == null ? 0 : (float) (at.getY() - original.getY());
            float size = text.size();
            // 旋转中心是标签框中心，并非基线原点。让文字与底色、边界共用此中心。
            float center = y - .3f * size + ty;
            x += tx;
            y += ty;
            if ((paint.visible() || key != null) && (tx != 0 || ty != 0)) {
                box = AffineTransform.getTranslateInstance(tx, ty).createTransformedShape(box);
            }
            if (paint.visible()) paint.draw(marks, box);
            if (key != null) {
                var bounds = box.getBounds2D();
                float start = (float) bounds.getX() + (paint.visible() ? left : 0);
                float centerY = (float) bounds.getY() + (ascent() - .35f) * size;
                key.draw(marks, start, centerY);
                x = textStart(x, align);
            }
            double radians = Math.toRadians(angle);
            if (angle != 0) {
                x -= (float) Math.sin(radians) * size * .3f;
                y = center + (float) Math.cos(radians) * size * .3f;
            }
            number.draw(marks, x, y, text, align, angle);
        }
    }

    private static Element labelProperties(Series series) {
        var props = child(child(series.spec(), "dLbls"), "txPr");
        return props == null ? child(child(series.group(), "dLbls"), "txPr") : props;
    }

    private TextStyle labelStyle(Element props, String fallback) {
        return labelFace(props, data.textColor(props, fallback));
    }

    private TextStyle labelFace(Element props, String color) {
        return labelFace(props, color, null);
    }

    private TextStyle labelFace(Element props, String color, Element defaults) {
        var def = find(props, "defRPr");
        var base = find(defaults, "defRPr");
        float pt = textSize(props, textSize(defaults, size));
        return textStyle(font(props, fonts.ascii()), pt, color)
                .withFont("", ChartEx.flag(def, "b", ChartEx.flag(base, "b", false)),
                        ChartEx.flag(def, "i", ChartEx.flag(base, "i", false)))
                .withTracking(number(attr(def, "spc"), number(attr(base, "spc"), 0)) / 100f);
    }

    private ValueDock valueDock(String position, boolean flatBars) {
        if (flatBars && "inEnd".equals(position)) return ValueDock.INSIDE_END;
        return stacked || "ctr".equals(position) ? ValueDock.CENTER : ValueDock.OUTSIDE;
    }

    private IntFunction<ValueStyle> valueStyles(Series series, ChartLabels labels) {
        var common = labels.defaultAppearance();
        boolean flatBars = isFlatBarChart();
        var inherited = valueDock(labels.defaultPosition(), flatBars);
        var base = valueStyle(series, common, inherited);
        return key -> {
            var point = labels.appearance(key);
            // 二维条柱的单点可以只覆盖位置。预留与绘制必须使用同一份最终决定。
            var dock = flatBars ? valueDock(labels.position(key), true) : inherited;
            var style = point == common && dock == inherited ? base : valueStyle(series, point, dock);
            if (!labels.legendKey(key) || !series.line() && !"barChart".equals(series.group().getLocalName())) return style;
            if (series.line() && series.weight() <= 0 && !series.marker().present()) return style;
            var pointStyle = series.point(key);
            var color = series.line() ? series.stroke() : barColor(pointStyle, column(key));
            return new ValueStyle(style.text, style.dock, style.paint, style.left, style.right,
                    style.angle, style.dx, style.dy, new LabelKey(series, color, pointStyle.pen(), style.text.size()));
        };
    }

    private ValueStyle valueStyle(Series series, ChartLabels.Appearance visual, ValueDock dock) {
        var props = labelProperties(series);
        var text = visual.style(labelFace(props, axisColor));
        boolean edgeLabel = horizontal && dock != ValueDock.CENTER;
        var body = visual.body();
        float left = edgeLabel ? body.pad().left() : text.size() * .3f;
        float right = edgeLabel ? body.pad().right() : text.size() * .3f;
        float angle = body.angle();
        boolean movable = angle == 0 || isFlatBarChart();
        float dy = series.line() && !data.combined ? visual.lineY() : visual.y();
        return new ValueStyle(text, dock, labelPaint(visual), left, right, angle,
                movable ? visual.x() * width : 0, movable ? dy * height : 0, null);
    }

    static String numberLabel(double value) {
        return ChartNumbers.GENERAL.text(value);
    }

    double[] totals() {
        double[] result = new double[keys.size()];
        for (var s : data.series) {
            for (var entry : s.values().entrySet()) result[column(entry.getKey())] += Math.abs(entry.getValue());
        }
        return result;
    }

    int[] traceColumns(Series series, boolean zero, boolean detailed) {
        // 折线和面积图共享分类。补零也需跟随下层的折点，并为标记、标签和平滑曲线保留中间点。
        // keys 仅含缓存中实际出现的分类或数值，不能用最大的 idx 或 ptCount 作为列数。
        if (zero && (stacked || detailed)) return java.util.stream.IntStream.range(0, keys.size()).toArray();
        return columns(series, zero);
    }

    // 键按 numCache 的实际索引升序保存。连续的空白填零只需保留区间两端。
    int[] columns(Series series, boolean zero) {
        var result = java.util.stream.IntStream.builder();
        int last = -1;
        for (int key : series.values().keySet()) {
            int i = column(key);
            if (zero && last + 1 < i) {
                result.add(last + 1);
                if (last + 2 < i) result.add(i - 1);
            }
            result.add(i);
            last = i;
        }
        if (zero && last + 1 < keys.size()) {
            result.add(last + 1);
            if (last + 2 < keys.size()) result.add(keys.size() - 1);
        }
        return result.build().toArray();
    }

    private void traces(Axes axes, boolean area) {
        var axis = axes.values();
        double[] cumulative = new double[keys.size()];
        double[] totals = percent ? totals() : null;
        var blanks = val(child(data.chart, "dispBlanksAs"));
        boolean bridge = !area && blanks.equals("span");
        // 散点图在生成成对坐标时已处理空值。分类图按各系列共用的索引补齐。
        boolean zero = !scatter && axis.domain().accepts(0) && (blanks.equals("zero") || area && blanks.equals("span"));
        String scatterStyle = val(child(data.seriesGroup, "scatterStyle"));
        // 先登记普通标签，再核对因子偏移。绘制仍按原系列顺序，后一个普通标签也能阻止前一项移入。
        var labels = new ArrayList<Runnable>();
        var placement = new HashMap<Integer, LabelSpace>();
        for (var series : traceSeries) {
            var markers = new ArrayList<Point>();
            var smooth = child(series.spec(), "smooth");
            if (smooth == null) smooth = child(series.group(), "smooth");
            boolean curve = !area && (smooth != null ? on(smooth)
                    : series.line() || scatterStyle.startsWith("smooth"));
            boolean draw = area || !scatterStyle.equals("marker") || classic || child(series.spec(), "spPr") != null;
            var trace = new ChartTrace(axes, series, area, curve, draw);
            var captions = new ChartLabels(data, series);
            boolean show = captions.any();
            var styles = (data.combined || series.line()) && show ? valueStyles(series, captions) : null;
            int[] indices = traceColumns(series, zero, show || series.marker().present() || curve);
            int previous = -1;
            for (int j = 0; j <= indices.length; j++) {
                int i = j < indices.length ? indices[j] : -1;
                int k = i < 0 ? -1 : keys.get(i);
                boolean gap = !bridge && !zero && i > previous + 1;
                if (i < 0 || gap) trace.finish(marks);
                if (i < 0) continue;
                previous = i;
                double v = series.values().getOrDefault(k, 0d);
                double val = percent ? totals[i] == 0 ? 0 : v / totals[i] : v;
                double base = cumulative[i];
                if (stacked) val = cumulative[i] += val;
                var point = trace.add(i, k, val, base);
                float x = point.x(), y = point.y();
                if (series.marker().present()) markers.add(point);
                if (show) {
                    String text = captions.text(k, v);
                    if (text.isBlank()) continue;
                    var resolved = styles == null ? null : styles.apply(k);
                    // 普通折线缺省右置。手动偏移、色键和图框约束均以同一自动位置为基点。
                    if (series.line()) {
                        String direction = captions.position(k);
                        if (direction.isEmpty() && !data.combined) direction = "r";
                        if (!direction.isEmpty() && markerLabel(labels, placement, series, k, resolved,
                                direction, captions.appearance(k).body().pad(), text, point)) continue;
                    }
                    var style = data.combined ? resolved : null;
                    var face = style != null ? style.text : basicLabel(captions, k, axisColor);
                    var lines = lettering.labelLines(text, face);
                    if (style != null) labels.add(() -> style.place(marks, lines, x,
                            y + (style.dock == ValueDock.CENTER ? face.size() * .3f : -3 - lines.extra() / 2), MIDDLE, null));
                    else labels.add(() -> lines.draw(marks, x + size * .65f, y + size * .3f, face, START, 0));
                }
            }
            for (var p : markers) marker(series, p.x(), p.y());
        }
        labels.forEach(Runnable::run);
    }

    // 标签以标记框为基准。隐藏标记只关闭绘制，标签仍保留该框的半径。
    private boolean markerLabel(List<Runnable> labels, Map<Integer, LabelSpace> placement, Series series,
                                int key, ValueStyle style, String direction, Insets pad, String text, Point point) {
        float gap = 3 + series.marker().size() / 2;
        float height = style.text.size();
        var lines = lettering.labelLines(text, style.text);
        float x = point.x(), y = point.y() + height / 3;
        var align = MIDDLE;
        switch (direction) {
            case "t" -> y -= gap + pad.bottom() + .6f * height + lines.extra() / 2;
            case "b" -> y += gap + pad.top() + .6f * height + lines.extra() / 2;
            case "r" -> {
                x += gap + pad.left();
                align = START;
            }
            case "l" -> {
                x -= gap + pad.right();
                align = END;
            }
            case "ctr" -> { }
            default -> { return false; }
        }
        var space = placement.computeIfAbsent(key, k -> new LabelSpace());
        var frame = style.frame(lines, x, y, align);
        var bounds = frame.getBounds2D();
        var fitted = space.fitMarker(bounds, point, direction.equals("ctr") ? 0 : gap);
        if (!style.shifted()) space.reserve(fitted);
        float start = x, baseline = y;
        var alignment = align;
        labels.add(() -> {
            Rectangle2D chosen = fitted;
            if (style.shifted()) {
                // 手动位移相对原始标记框。移入图幅后再检查同分类的标签冲突，绘制沿用已占位置。
                var manual = space.within(bounds, bounds.getX() + style.dx, bounds.getY() + style.dy,
                        style.paint.visible() ? Insets.ZERO : pad);
                chosen = space.reserve(fitted, manual);
            }
            style.draw(marks, lines, start, baseline, alignment, frame, chosen);
        });
        return true;
    }

    private void marker(Series s, float x, float y) {
        marker(marks, s, x, y, s.marker().size());
    }

    private static void marker(List<VectorMark> marks, Series s, float x, float y, float size) {
        var marker = s.marker();
        if (!marker.present()) return;
        float r = size / 2;
        Shape path = switch (marker.symbol()) {
            case "square" -> new Rectangle2D.Float(x - r, y - r, 2 * r, 2 * r);
            case "dash", "dot" -> new Line2D.Float(x - r, y, x + r, y);
            case "plus", "x" -> {
                var cross = new Path2D.Float();
                float h = marker.symbol().equals("x") ? r : 0;
                cross.moveTo(x - r, y - h);
                cross.lineTo(x + r, y + h);
                cross.moveTo(x - h, y + r);
                cross.lineTo(x + h, y - r);
                yield cross;
            }
            case "diamond", "triangle" -> {
                var polygon = new Path2D.Float();
                boolean diamond = marker.symbol().equals("diamond");
                polygon.moveTo(x, y - r);
                polygon.lineTo(x + r, diamond ? y : y + r);
                if (diamond) polygon.lineTo(x, y + r);
                polygon.lineTo(x - r, diamond ? y : y + r);
                polygon.closePath();
                yield polygon;
            }
            default -> new Ellipse2D.Float(x - r, y - r, 2 * r, 2 * r);
        };
        // 交叉符号的底色画在后面的方形上。其余标记沿同一个轮廓填充和描边。
        boolean cross = marker.symbol().equals("plus") || marker.symbol().equals("x");
        if (cross && marker.fill().visible()) {
            shape(marks, new Rectangle2D.Float(x - r, y - r, 2 * r, 2 * r), marker.fill(), Ink.NONE, 0);
        }
        shape(marks, path, cross ? Ink.NONE : marker.fill(), marker.stroke(), marker.weight());
    }

    private void stock(Axes axes) {
        var series = data.series;
        if (series.size() < 3) return;
        int high = series.size() - 3;
        var color = data.lineInk(child(data.seriesGroup, "hiLowLines"), new Ink("404040"));
        for (int i = 0; i < keys.size(); i++) {
            int k = keys.get(i);
            var a = series.get(high).values().get(k);
            var b = series.get(high + 1).values().get(k);
            var close = Lists.last(series).values().get(k);
            if (a == null || b == null || close == null) continue;
            float x = axes.category(i);
            line(x, axes.value(a), x, axes.value(b), color, .75f);
            var open = high > 0 ? series.get(high - 1).values().get(k) : null;
            if (open == null) {
                if (!Lists.last(series).marker().present()) dot(x, axes.value(close), 1.25f, Lists.last(series).fill());
                else marker(Lists.last(series), x, axes.value(close));
            }
            else {
                float w = axes.slot() * .4f;
                float y = axes.value(close), other = axes.value(open);
                rect(x - w / 2, Math.min(y, other), w, Math.max(.5f, Math.abs(y - other)),
                        open > close ? color : Ink.WHITE, color, .75f);
            }
        }
    }

    private void radar() {
        float cx = (left + right) / 2, cy = (top + bottom) / 2;
        float w = right - left, h = bottom - top;
        boolean categories = data.xAxis == null || labels(data.xAxis);
        boolean values = data.yAxis == null || labels(data.yAxis);
        float font = textSize(child(data.xAxis, "txPr"), size);
        int n = keys.size();
        // 每侧至多用约四分之一图宽排分类文字。按折行后的最长行留出空间。
        float limit = Math.max(w * .1f, w / 4 - 5);
        var captions = new ArrayList<List<String>>(n);
        float widest = 0;
        if (categories) {
            boolean wrap = h >= font * 9 || h >= font * 6 && w < font * 8;
            for (int key : keys) {
                var lines = lettering.categoryLines(data.categories.get(key), textStyle(fonts, font, axisColor), limit, wrap);
                captions.add(lines);
                for (var line : lines) widest = Math.max(widest, measure(line, font));
            }
            // 优先等比缩小极窄图的文字，再压缩仍然超宽的个别行，保留完整分类名。
            font *= Numbers.clamp(Math.min(limit / Math.max(widest, 1), h / (4 * font)), .6f, 1);
        }
        float vertical = categories ? 5.7f + font * 1.54f : 11;
        float horizontal = categories ? 8 + font * .3f + Math.min(limit, widest) : vertical;
        // 极窄的图也要给数据多边形留出半径。
        float radius = Math.min(w / 2 - horizontal, Math.max(h / 2 - vertical, h / 4 - 3));
        radius = Math.max(Math.min(w, h) * .06f, radius);
        // Word 按可用短边估算密度，不随分类标签换行而改变刻度。
        // 两端各留 5 磅。实测 6–18 磅刻度标签在直径两侧合计约占 2.712 em。
        int capacity = Math.max(1, (int) ((Math.min(w, h) - 10) / (2.712f * size)));
        var axis = range(false, capacity);
        float tickSize = size, tickX = cx - size;
        if (widest > limit && radius < size * 2) {
            // 分类名已占满两侧时，刻度贴近中轴，避免与左侧分类名重叠。
            tickSize = Numbers.clamp(radius / Math.max(1, axis.intervals()), size * .6f, size);
            tickX = cx - Math.min(tickSize, radius / 3);
        }
        for (int i = 0; i < captions.size(); i++) {
            double a = i * (2 * Math.PI) / n;
            float dx = (float) Math.sin(a), dy = (float) -Math.cos(a);
            boolean center = Math.abs(dx) < .001f;
            var lines = captions.get(i);
            float pitch = 1.22f * font;
            float d = radius * 1.04f + (center ? .61f * font + .75f + (lines.size() - 1) * pitch / 2 : 0);
            float y = cy + dy * d + .35f * font - .75f - (lines.size() - 1) * pitch / 2;
            for (String line : lines) {
                label(line, cx + dx * d, y, font, axisColor, center ? MIDDLE : dx > 0 ? START : END, 0,
                        measure(line, font) > limit ? limit : 0);
                y += pitch;
            }
        }
        for (int step = 0; step <= axis.intervals(); step++) {
            double v = axis.tick(step);
            float r = radius * axis.fraction(v);
            if (r > 0 && gridInk.visible()) {
                var path = new Path2D.Float();
                path.moveTo(cx, cy - r);
                for (int i = 1; i < n; i++) {
                    double a = i * (2 * Math.PI) / n;
                    path.lineTo(cx + (float) Math.sin(a) * r, cy - (float) Math.cos(a) * r);
                }
                path.closePath();
                shape(path, Ink.NONE, gridInk, .75f);
            }
        }
        for (var s : data.series) {
            var path = new Path2D.Float();
            boolean complete = true, start = true;
            for (int i = 0; i < n; i++) {
                double value = s.values().getOrDefault(keys.get(i), 0d);
                if (!axis.domain().accepts(value)) {
                    complete = false;
                    start = true;
                    continue;
                }
                double a = i * (2 * Math.PI) / n;
                float r = radius * axis.fraction(value);
                float x = cx + (float) Math.sin(a) * r, y = cy - (float) Math.cos(a) * r;
                if (start) path.moveTo(x, y);
                else path.lineTo(x, y);
                start = false;
                marker(s, x, y);
            }
            if (path.getCurrentPoint() == null) continue;
            if (complete) path.closePath();
            boolean filled = complete && val(child(data.seriesGroup, "radarStyle")).equals("filled");
            shape(path, filled ? s.fill() : Ink.NONE, s.stroke(), s.weight());
        }
        // 值轴穿过图内，网格、折线和不透明填充都不能盖住刻度字。
        if (values) {
            for (int step = 0; step <= axis.intervals(); step++) {
                double v = axis.tick(step);
                float r = radius * axis.fraction(v);
                label(axis.label(v), tickX, cy - r + tickSize * .35f, tickSize, axisColor, END, 0, 0);
            }
        }
    }

    private Map<Integer, Float> sliceOffsets() {
        if (!data.kind.equals("pieChart")) return Map.of();
        var series = Lists.first(data.series);
        var offsets = new HashMap<Integer, Float>();
        int uniform = number(val(child(series.spec(), "explosion")), 0);
        for (int k : series.values().keySet()) offsets.put(k, Numbers.clamp(uniform, 0, 400) / 100f);
        for (var point : children(series.spec())) {
            if (!"dPt".equals(point.getLocalName()) || child(point, "explosion") == null) continue;
            int key = number(val(child(point, "idx")), -1);
            offsets.replace(key, Numbers.clamp(number(val(child(point, "explosion")), uniform), 0, 400) / 100f);
        }
        return offsets;
    }

    private void pie(boolean ring, boolean unobstructed) {
        var box = manualBox(data.plot);
        if (data.split != null) {
            var props = labelProperties(Lists.first(data.series));
            var outer = labelFace(props, axisColor);
            var inside = classic ? outer : outer.withColor("FFFFFF");
            marks.addAll(data.split.draw(this, box, inside, outer));
            return;
        }
        if (box == null && projection != null) {
            float pad = Math.min(size * .2f, (bottom - top) * .1f);
            top += pad;
            bottom -= pad;
            if (legend.equals("b")) bottom -= Math.min(size * (classic ? .45f : .9f), (bottom - top) * .1f);
        }
        float cx = box != null ? box.x + box.width / 2
                : legend.equals("l") || legend.equals("r") ? (left + right) / 2 : width / 2;
        float cy = box != null ? box.y + box.height / 2 : (top + bottom) / 2;
        float w = box != null ? box.width : right - left, h = box != null ? box.height : bottom - top;
        float radius = Math.min(w, h) / 2;
        if (projection != null) {
            if (box == null && (legend.equals("b") || legend.equals("t") || legend.isEmpty())) {
                w = Math.max(w / 2, width - 3.5f * size);
            }
            radius = (float) projection.pieRadius(w, h);
        }
        boolean donut = data.kind.equals("doughnutChart");
        float hole = donut ? Numbers.clamp(number(val(child(data.seriesGroup, "holeSize")), 50), 10, 90) / 100f : 0;
        int rings = donut ? data.series.size() : 1;
        var labels = data.series.stream().limit(rings).map(s -> new ChartLabels(data, s)).toList();
        if (box == null) {
            boolean labeled = labels.stream().anyMatch(ChartLabels::any);
            if (ring) {
                // Word 无图例圆环先从标题以下的区域给标签留 1/8，再扣两边各 11pt。
                // 极小图幅保留至少半径的一半，文档指定的绘图区不再扣减。
                if (labeled) radius *= .875f;
                radius -= Math.min(11, radius / 2);
            } else if (labeled) radius *= .86f;
        }
        // 标签上方的净空按投影顶点计算。投影后的水平半径无法代表上下边界。
        float peak = projection == null ? cy - radius : projection.pieCaption(cx, cy, radius, 0, 1).y();
        float rx = projection == null ? radius : projection.pieHalfWidth(radius);
        var face = projection == null ? null : new Ellipse2D.Float(cx - rx, peak, 2 * rx,
                projection.pieCaption(cx, cy, radius, Math.PI, 1).y() - peak);
        var captions = new PieLabels(this, cx, cy, rx, face);
        var offsets = sliceOffsets();
        radius /= 1 + offsets.values().stream().max(Float::compare).orElse(0f);
        float thickness = radius * (1 - hole) / rings;
        for (int r = 0; r < rings; r++) {
            var series = data.series.get(r);
            var seriesLabels = labels.get(r);
            var props = labelProperties(series);
            var outer = labelFace(props, axisColor);
            var insideStyle = classic ? outer : outer.withColor("FFFFFF");
            float inner = radius * hole + r * thickness;
            double start = projection == null ? Math.toRadians(number(val(child(data.seriesGroup, "firstSliceAng")), 0))
                    : projection.rotation();
            double total = series.values().values().stream().mapToDouble(Math::abs).sum();
            if (total == 0 || !Double.isFinite(total)) continue;
            var shares = seriesLabels.shares(total);
            for (int k : keys) {
                var value = series.values().get(k);
                if (value == null) continue;
                double fraction = Math.abs(value) / total;
                double angle = (2 * Math.PI) * fraction, mid = start + angle / 2;
                float sin = (float) Math.sin(mid), cos = (float) Math.cos(mid);
                float distance = radius * offsets.getOrDefault(k, 0f);
                float x = cx + distance * sin, y = cy - distance * cos;
                var color = data.sectorColor(series, k);
                if (angle > 0) {
                    if (projection == null) slice(x, y, inner, inner + thickness, start, angle, color, picture(series, k));
                    else projection.slice(cx, cy, radius, start, angle, color, k);
                }
                String text = seriesLabels.text(k, value, fraction, shares.getOrDefault(k, (int) Math.round(fraction * 100)));
                if (!text.isBlank()) {
                    String align = seriesLabels.position(k);
                    float radial = donut || align.equals("ctr") ? .5f : align.equals("inEnd") ? .72f : .60f;
                    float d = inner + radial * thickness;
                    var position = projection == null
                            ? new Point(x + d * sin, y - d * cos)
                            : projection.pieCaption(cx, cy, radius, mid, radial);
                    var rim = projection == null
                            ? new Point(x + (inner + thickness) * sin, y - (inner + thickness) * cos)
                            : projection.pieCaption(cx, cy, radius, mid, 1);
                    var origin = projection == null && !donut ? new Point(x, y) : null;
                    var edge = projection == null ? rim : projection.pieBoundary(cx, cy, radius, mid, rim);
                    var slice = donut ? null : new PieLabels.Slice(origin, edge);
                    captions.add(text, seriesLabels.style(k, insideStyle), seriesLabels.style(k, outer), position, rim, angle,
                            donut && align.isEmpty() ? "ctr" : align, slice, seriesLabels, k, color.rgb());
                }
                start += angle;
            }
        }
        // 常规图例已从绘图区扣除。覆盖式标题、手动图例和附加形状没有完整的空白区描述。
        var legendElement = child(data.chart, "legend");
        marks.addAll(captions.layout(peak, unobstructed && !on(child(legendElement, "overlay"))
                && child(child(legendElement, "layout"), "manualLayout") == null));
    }

    void slice(float x, float y, float inner, float outer, double start, double angle, Ink fill) {
        slice(x, y, inner, outer, start, angle, fill, null);
    }

    private void slice(float x, float y, float inner, float outer, double start, double angle, Ink fill, PointPicture image) {
        var path = new Path2D.Double();
        double a = 90 - Math.toDegrees(start), span = Math.toDegrees(angle);
        path.append(new Arc2D.Double(x - outer, y - outer, 2 * outer, 2 * outer, a, -span, Arc2D.OPEN), false);
        if (inner > 0) path.append(new Arc2D.Double(x - inner, y - inner, 2 * inner, 2 * inner, a - span, span,
                Arc2D.OPEN), true);
        else path.lineTo(x, y);
        path.closePath();
        pointShape(path, image, fill, classic ? Ink.NONE : Ink.WHITE, data.extended ? .75f : 1.25f);
    }

    private PointPicture picture(Series series, int key) {
        return pictures.isEmpty() ? null : pictures.get(new Datum(series.order(), key));
    }

    void pointShape(Shape path, PointPicture image, Ink fill, Ink stroke, float weight) {
        if (image != null) {
            // Path2D 外框含圆弧的控制点。用实际占用区域裁切，孔洞、分离扇区和柱形共用同一坐标系。
            var clip = new Area(path);
            if (!clip.isEmpty()) {
                marks.add(new PictureFill(clip, image.media(), image.opacity()));
                fill = Ink.NONE;
            }
        }
        shape(path, fill, stroke, weight);
    }

    TextStyle basicLabel(ChartLabels labels, int key, String color) {
        return textStyle(fonts, size, labels.color(key, color)).withCaps(labels.appearance(key).caps());
    }

    float measure(String text, float pt) {
        return lettering.width(text, textStyle(fonts, pt, axisColor));
    }

    void label(String text, float x, float y, float pt, String color, Align align, float rotation, float available) {
        label(text, x, y, pt, color, align, rotation, available, fonts);
    }

    private void label(String text, float x, float y, float pt, String color, Align align,
                       float rotation, float available, RunFonts fonts) {
        label(text, x, y, textStyle(fonts, pt, color), align, rotation, available);
    }

    void label(String text, float x, float y, TextStyle style, Align align,
                       float rotation, float available) {
        text = text.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        if (text.isBlank() || style.size() <= 0) return;
        marks.add(new Label(text, x, y, style, align, rotation, available));
    }

    void line(float x1, float y1, float x2, float y2, Ink color, float weight) {
        shape(new Line2D.Float(x1, y1, x2, y2), Ink.NONE, color, weight);
    }

    void rect(float x, float y, float w, float h, Ink fill, Ink stroke, float weight) {
        if (w > 0 && h > 0) shape(new Rectangle2D.Float(x, y, w, h), fill, stroke, weight);
    }

    void dot(float x, float y, float radius, Ink color) {
        dot(x, y, radius, color, Ink.NONE);
    }

    void dot(float x, float y, float radius, Ink color, Ink stroke) {
        shape(new Ellipse2D.Float(x - radius, y - radius, 2 * radius, 2 * radius), color, stroke, .75f);
    }

    void shape(Shape path, Ink fill, Ink stroke, float weight) {
        shape(marks, path, fill, stroke, weight);
    }

    private static void shape(List<VectorMark> marks, Shape path, Ink fill, Ink stroke, float weight) {
        boolean body = fill.visible(), edge = weight > 0 && stroke.visible();
        if (!body && !edge) return;
        // 不同透明度须分开提交。同一透明度的面与轮廓（如三维拼面）保留在一条路径上。
        if (body && edge && fill.opacity() != stroke.opacity()) {
            marks.add(new Figure(path, fill.rgb(), "", 0, fill.opacity()));
            marks.add(new Figure(path, "", stroke.rgb(), weight, stroke.opacity()));
        } else marks.add(new Figure(path, body ? fill.rgb() : "", edge ? stroke.rgb() : "", edge ? weight : 0,
                body ? fill.opacity() : stroke.opacity()));
    }
}

package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.model.Chart;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.drawing.Anchor;
import org.docplum.docx.internal.ooxml.DrawingProperties;
import org.docplum.docx.internal.ooxml.opc.WordPackage;
import org.docplum.docx.internal.ooxml.opc.WordPackage.XmlPart;
import org.docplum.docx.internal.ooxml.styles.Styles;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import org.w3c.dom.Element;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiFunction;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 优先使用图表缓存。仅缺失时读取包内工作簿已保存的数据，不计算公式或刷新链接。 */
public final class ChartData {
    // 图表数据表保留原始缓存。数值轴的有效点集只生成一次，散点图的 X/Y 必须同时有效。
    record Samples(Map<Integer, Double> raw, Map<Integer, Double> values, Map<Integer, Double> xs,
                   int unpaired, boolean outsideDomain) {
        Samples(Map<Integer, Double> values, Map<Integer, Double> xs) {
            this(values, values, xs, 0, false);
        }

        static Samples project(Map<Integer, Double> raw, Map<Integer, Double> xs,
                               ChartAxis.Domain x, ChartAxis.Domain y, boolean zero) {
            if (!y.log() && !x.log() && (xs.isEmpty() || xs.keySet().equals(raw.keySet()))) {
                return new Samples(raw, xs);
            }
            // 散点只有横坐标时，明确要求补零才产生一个新点。对数轴上的零不在值域内。
            var candidates = raw;
            if (zero && y.accepts(0) && !xs.isEmpty()) {
                candidates = new TreeMap<>(raw);
                for (int key : xs.keySet()) candidates.putIfAbsent(key, 0d);
            }
            var visible = new TreeMap<Integer, Double>();
            var coordinates = new TreeMap<Integer, Double>();
            int unpaired = 0;
            for (var point : candidates.entrySet()) {
                var key = point.getKey();
                if (!y.accepts(point.getValue())) continue;
                if (!xs.isEmpty()) {
                    var horizontal = xs.get(key);
                    if (horizontal == null) {
                        unpaired++;
                        continue;
                    }
                    if (!x.accepts(horizontal)) continue;
                    coordinates.put(key, horizontal);
                }
                visible.put(key, point.getValue());
            }
            return new Samples(raw, visible, coordinates, unpaired, visible.size() + unpaired < candidates.size());
        }
    }

    // 数据点、图例和表格色键使用同一份画色。调色板和立体明暗只替换 RGB。
    record Ink(String rgb, float opacity) {
        static final Ink NONE = new Ink(""), WHITE = new Ink("FFFFFF");
        Ink(String rgb) { this(rgb, 1); }
        boolean visible() { return !rgb.isEmpty() && opacity > 0; }
        Ink withColor(String color) { return new Ink(color, opacity); }
        Ink shade(double amount) { return visible() ? withColor(Styles.mix(rgb, amount)) : this; }
    }

    // 未指定画色时继承整项。显式颜色自行解释 alpha 序列，只有占位色继承原透明度。
    Ink ink(Element fill, Ink fallback) {
        if (fill == null) return fallback;
        return new Ink(styles.drawingColor(fill, fallback.rgb()), DrawingPaint.opacity(fill, fallback.opacity()));
    }

    Ink lineInk(Element owner, Ink fallback) {
        return lineColor(child(child(owner, "spPr"), "ln"), fallback);
    }

    private Ink lineColor(Element line, Ink fallback) {
        if (child(line, "noFill") != null) return Ink.NONE;
        var fill = child(line, "solidFill");
        if (fill == null) return fallback;
        return ink(fill, fallback);
    }

    record Pen(Ink ink, float weight) {
        static final Pen NONE = new Pen(Ink.NONE, 0), BAR = new Pen(Ink.NONE, .75f);
        boolean visible() { return weight > 0 && ink.visible(); }
    }

    private Pen outline(Element line, Pen inherited) {
        if (line == null) return inherited;
        int width = number(attr(line, "w"), -1);
        return new Pen(lineColor(line, inherited.ink()), width < 0 ? inherited.weight() : width / 12700f);
    }

    record Marker(String symbol, float size, Ink fill, Ink stroke, float weight) {
        static final Marker NONE = new Marker("none", 0, Ink.NONE, Ink.NONE, 0);
        boolean present() { return !symbol.equals("none"); }
    }

    // 只有自动填色才允许在柱体分类顺序确定后改用分类色。noFill 与全透明都是明确声明。
    record PointStyle(Ink fill, Pen pen, boolean automaticFill, boolean invertNegative) {
        PointStyle(Ink fill, Pen pen) { this(fill, pen, false, false); }

        // 反色只替换纯色柱面。图片、无填充和显式线色（含全透明）有独立语义。
        BarPaint bar(double value, Ink color, PointPicture image) {
            if (image != null || !invertNegative || value >= 0 || color.rgb().isEmpty()) {
                return new BarPaint(color, pen, image);
            }
            var edge = pen.ink().rgb().isEmpty() ? new Pen(new Ink("000000"), pen.weight()) : pen;
            return new BarPaint(color.withColor("FFFFFF"), edge, null);
        }
    }

    record BarPaint(Ink fill, Pen pen, PointPicture image) {}

    record Series(int order, int index, String name, PointStyle style, Marker marker,
                  Map<Integer, String> categories, Samples samples, Map<Integer, PointStyle> points,
                  ChartNumbers format, Map<Integer, ChartNumbers> pointFormats, Element spec) {
        PointStyle point(int key) { return points.getOrDefault(key, style); }
        Ink fill() { return style.fill(); }
        Ink color(int key, Ink fallback) {
            var point = points.get(key);
            return point == null ? fallback : point.fill();
        }
        Ink stroke() { return style.pen().ink(); }
        Pen keyPen() { return barGroup(group().getLocalName()) ? style.pen() : Pen.NONE; }
        float weight() { return style.pen().weight(); }
        Map<Integer, Double> values() { return samples.values; }
        Map<Integer, Double> xs() { return samples.xs; }
        String legendName() { return child(spec, "tx") == null ? "Series " + (index + 1L) : name; }
        Element group() { return (Element) spec.getParentNode(); }
        boolean line() { return "lineChart".equals(group().getLocalName()); }
        Ink keyInk() {
            return switch (group().getLocalName()) {
                case "lineChart", "line3DChart", "radarChart", "scatterChart" -> stroke();
                default -> fill();
            };
        }
        ChartNumbers format(int key) { return pointFormats.getOrDefault(key, format); }
    }

    final Styles.DrawingTheme styles;
    final Element style;
    private final List<String> colors = new ArrayList<>();
    private final List<Element> variations = new ArrayList<>();
    private final boolean linear;
    final Element space, chart, plot, seriesGroup, xAxis, yAxis;
    final String kind, title, legend;
    final ChartAxis.Display display;
    final ChartAxis.Domain xDomain, yDomain;
    final SplitPie split;
    final List<Series> series = new ArrayList<>();
    final List<Series> legendSeries = new ArrayList<>();
    final List<Map<Integer, String>> hierarchy = new ArrayList<>();
    final Map<Integer, String> categories = new TreeMap<>();
    final boolean extended, office2010Lines, combined;
    private int declaredSeries;

    record Datum(int seriesOrder, int key) {}
    record PointPicture(Media media, float opacity) {}

    // 部件关闭前用图表自己的关系读取图片。布局重读 XML 时按系列出现顺序和缓存点编号复用，
    // c:idx 可能省略或重复，不能用它在系列之间传递图片。
    private Map<Datum, PointPicture> pointPictures(WordPackage file, String owner,
                                                   BiFunction<String, Element, Media> reader) {
        var images = new LinkedHashMap<Datum, PointPicture>();
        for (var row : series) {
            for (var point : children(row.spec())) {
                if (!"dPt".equals(point.getLocalName())) continue;
                var fill = child(child(point, "spPr"), "blipFill");
                var blip = child(fill, "blip");
                if (blip == null) continue;
                int key = number(val(child(point, "idx")), -1);
                var value = row.values().get(key);
                if (value == null || value == 0) continue;
                String mode = or(val(child(child(point, "pictureOptions"), "pictureFormat")), "stretch");
                if (!List.of("pieChart", "doughnutChart", "barChart").contains(row.group().getLocalName())
                        || child(fill, "tile") != null || !"stretch".equals(mode)) {
                    file.warn("图表的数据点图片填充方式暂不支持，已保留系列配色");
                    continue;
                }
                var image = reader.apply(owner, fill);
                if (image != null) {
                    images.put(new Datum(row.order(), key), new PointPicture(image, DrawingPaint.imageOpacity(blip)));
                }
            }
        }
        return Map.copyOf(images);
    }

    private record Parts(Styles.DrawingTheme theme, XmlPart spec, XmlPart style, XmlPart colors, WorkbookData fallback) {
        ChartData read(Element root) throws IOException {
            fallback.apply(root);
            return new ChartData(theme, root, style == null ? null : style.read(),
                    colors == null ? null : colors.read());
        }
    }

    // 打开文档时字库还未选定。保留相同的图表部件输入，两个输出在各自的度量环境中独立布局。
    private record Layout(Parts parts, UnicodeLayout unicode, List<ChartText.Annotation> annotations,
                          Map<Datum, PointPicture> pictures,
                          float width, float height, Anchor anchor, Insets effect, String link) implements Chart.Layout {
        @Override public Chart resolve(Chart.Metrics metrics) throws IOException {
            return compose(parts.read(parts.spec.read()), metrics);
        }

        Chart compose(ChartData data, Chart.Metrics metrics) throws IOException {
            var plot = new ChartPlot(data, width, height, new ChartText(unicode, metrics), pictures);
            try {
                var marks = plot.draw(annotations);
                return new Chart(width, height, anchor, effect, link, plot.titleLabel, marks, metrics == null ? this : null);
            } catch (UncheckedIOException ex) {
                throw ex.getCause();
            }
        }
    }

    public static Chart read(WordPackage file, Styles styles, String part, Element node,
                             float w, float h, Anchor anchor, Insets effect, String link,
                             BiFunction<String, Element, Media> pictureReader) throws IOException {
        var path = file.related(part, rel(node, "id"), "chart");
        if (path == null) path = file.related(part, rel(node, "id"), "chartEx");
        if (path == null || w <= 0 || h <= 0) return null;
        var theme = styles.drawingTheme().override(file.optional(path, "themeOverride"));
        var spec = file.layoutPart(path);
        var root = spec.read();
        var parts = new Parts(theme, spec, file.optionalLayoutPart(path, "chartStyle"),
                file.optionalLayoutPart(path, "chartColorStyle"), WorkbookData.read(file, path, root, null));
        return render(file, styles, parts, root, path, w, h, anchor, effect, link, pictureReader);
    }

    public static Chart embedded(WordPackage file, Styles styles, String owner, String id,
                                 float w, float h, Anchor anchor, String link) {
        try {
            var book = file.workbook(owner, id, true);
            if (book == null) return null;
            var spec = book.singleChart();
            if (spec == null) return null;
            var root = spec.read();
            var parts = new Parts(styles.drawingTheme(), spec, null, null, WorkbookData.read(file, null, root, book));
            return render(file, styles, parts, root, null, w, h, anchor, Insets.ZERO, link, null);
        } catch (IOException | IllegalArgumentException ex) {
            file.warn("无法读取嵌入工作簿的图表。" + ex.getMessage());
            return null;
        }
    }

    private static Chart render(WordPackage file, Styles styles, Parts parts, Element root, String path,
                                float w, float h, Anchor anchor, Insets effect, String link,
                                BiFunction<String, Element, Media> pictureReader) throws IOException {
        var data = parts.read(root);
        if (data.series.isEmpty() || data.categories.isEmpty()) return null;
        if (data.series.stream().anyMatch(s -> s.samples.unpaired() > 0)) {
            file.warn("散点图的缓存缺少对应的横坐标，未绘制未配对的点");
        }
        if (data.series.stream().anyMatch(s -> s.samples.outsideDomain())) {
            file.warn("图表的对数轴无法绘制非正数据点，已保留原始缓存和分类");
        }
        if (!data.extended && !data.combined
                && children(data.plot).stream().filter(e -> e.getLocalName().endsWith("Chart")).count() > 1) {
            file.warn("组合图暂只绘制首个图表组");
        }
        if (data.kind.equals("stockChart") && data.series.size() < 3) return null;
        if ((data.kind.equals("sunburst") || data.kind.equals("treemap")) && data.hierarchy.isEmpty()) return null;
        if (data.kind.equals("ofPieChart")) {
            if (data.series.size() != 1) {
                file.warn("复合饼图暂不支持多个数据系列");
                return null;
            }
            if (data.split == null) file.warn("复合饼图的拆分方式暂不支持或未形成两个有效分组，按普通饼图显示原始数据点");
        }
        // 内层图表的关系 ID 不能交给外层 DOCX 解释。
        var annotations = ChartText.annotations(styles, parts.theme, path == null ? null : data.userShapes(file, path), w, h);
        var pictures = path == null ? Map.<Datum, PointPicture>of() : data.pointPictures(file, path, pictureReader);
        var preview = new Layout(parts, file.unicode(), annotations, pictures, w, h, anchor, effect, link).compose(data, null);
        if (preview.marks().isEmpty()) return null;
        if (data.declaredSeries > data.series.size()) file.warn("图表部分系列缺少可用数值缓存，仅绘制其余系列");
        if (data.kind.endsWith("3DChart")) {
            file.warn("三维图表按原始序列投影，透视和材质为近似效果");
        }
        return preview;
    }

    private Element userShapes(WordPackage file, String path) {
        String id = rel(child(space, "userShapes"), "id");
        if (id.isBlank()) return null;
        try {
            String shapes = file.related(path, id, "chartUserShapes");
            if (shapes != null && file.hasPart(shapes)) return file.xml(shapes);
        } catch (IOException ex) {
            // 用户附加形状损坏时仍可独立绘制图表的数值缓存。
        }
        file.warn("图表附加形状不可用");
        return null;
    }

    private ChartData(Styles.DrawingTheme styles, Element root, Element style, Element colorStyle) {
        this.styles = styles;
        this.style = style;
        linear = "withinLinear".equals(attr(colorStyle, "meth"));
        for (var c : children(colorStyle)) {
            if (c.getLocalName().equals("variation")) variations.add(c);
            String hex = styles.drawingValue(c, "");
            if (!hex.isEmpty()) colors.add(hex);
        }
        space = root;
        chart = child(root, "chart");
        plot = child(chart, "plotArea");
        extended = child(root, "chartData") != null;
        var groups = children(plot).stream().filter(e -> e.getLocalName().endsWith("Chart")).toList();
        var cat = child(plot, "catAx");
        if (cat == null) cat = child(plot, "dateAx");
        var value = child(plot, "valAx");
        var bar = child(plot, "barChart");
        combined = !extended && groups.size() == 2 && sharedAxisColumnsAndLines(bar, child(plot, "lineChart"), cat, value);
        seriesGroup = extended ? child(plot, "plotAreaRegion") : combined ? bar : groups.isEmpty() ? null : Lists.first(groups);
        kind = extended ? attr(child(seriesGroup, "series"), "layoutId")
                : seriesGroup == null ? "" : seriesGroup.getLocalName();
        // 未附带样式部件和新式文字格式的 102 号预设使用旧式细线和刻度。
        office2010Lines = kind.equals("lineChart") && style == null && child(space, "txPr") == null
                && "102".equals(val(find(space, "style")));
        var key = child(chart, "legend");
        legend = key == null ? "" : or(val(child(key, "legendPos")), or(attr(key, "pos"), "r"));
        if (extended || kind.equals("scatterChart")) {
            var axes = children(plot).stream().filter(e -> e.getLocalName().equals(extended ? "axis" : "valAx")).toList();
            if (!extended) axes = scatterAxes(seriesGroup, axes);
            if (!axes.isEmpty()) cat = Lists.first(axes);
            if (axes.size() > 1) value = axes.get(1);
        }
        xAxis = cat;
        yAxis = value;
        xDomain = kind.equals("scatterChart") ? ChartAxis.Domain.read(xAxis) : ChartAxis.Domain.LINEAR;
        yDomain = radial() ? ChartAxis.Domain.LINEAR : ChartAxis.Domain.read(yAxis);
        display = ChartAxis.Display.read(yAxis);
        if (extended) extended();
        else if (combined) groups.forEach(this::standard);
        else if (seriesGroup != null) standard(seriesGroup);
        // 自动标题取唯一系列名。按声明计数，不能因缺缓存把多系列误判为单系列。
        // 旧饼图继续允许省略自动标题开关。显式标题（含空串）仍优先。
        boolean pie = kind.equals("pieChart") || kind.equals("pie3DChart") || kind.equals("ofPieChart");
        var auto = child(chart, "autoTitleDeleted");
        boolean single = groups.size() == 1 && declaredSeries == 1 && auto != null && !on(auto);
        String name = single && !legendSeries.isEmpty() ? Lists.first(legendSeries).name()
                : pie ? caption(child(child(seriesGroup, "ser"), "tx")) : "";
        title = single && child(chart, "title") == null ? name : title(chart, or(name, "Chart Title"));
        // 共用分类轴时，先按系列顺序合并有效分类（含显式空串），最后才为未命名的索引补序号。
        // 饼图等按自身系列取点，不能让其他系列改写已选点的名称。
        boolean shared = !extended && !radial() && !kind.equals("scatterChart");
        for (var s : series) {
            s.categories().forEach(categories::putIfAbsent);
            if (!shared) addOrdinals(s);
        }
        if (shared) series.forEach(this::addOrdinals);
        split = kind.equals("ofPieChart") && series.size() == 1 ? SplitPie.read(this) : null;
    }

    private void addOrdinals(Series series) {
        for (int index : series.samples.raw.keySet()) categories.putIfAbsent(index, Long.toString((long) index + 1));
    }

    // 散点图的两根轴都是 valAx。先选本组引用的轴对，再按轴所在边确定方向。
    // 引用、交叉关系或方向有歧义时沿用原有顺序，不擅自拼接不同坐标系。
    private static List<Element> scatterAxes(Element group, List<Element> axes) {
        var ids = axisIds(group);
        if (ids.size() != 2) return axes;
        var pair = axes.stream().filter(a -> ids.contains(val(child(a, "axId")))).toList();
        if (pair.size() != 2 || !crossPair(Lists.first(pair), Lists.last(pair))) return axes;
        String first = val(child(Lists.first(pair), "axPos"));
        String second = val(child(Lists.last(pair), "axPos"));
        if (List.of("b", "t").contains(first) && List.of("l", "r").contains(second)) return pair;
        if (List.of("l", "r").contains(first) && List.of("b", "t").contains(second)) return Lists.reversed(pair);
        return axes;
    }

    private static List<String> axisIds(Element group) {
        return children(group).stream().filter(e -> "axId".equals(e.getLocalName())).map(e -> val(e)).toList();
    }

    private static boolean crossPair(Element first, Element second) {
        String x = val(child(first, "axId"));
        String y = val(child(second, "axId"));
        return !x.isBlank() && !y.isBlank() && !x.equals(y)
                && y.equals(or(val(child(first, "crossAx")), y)) && x.equals(or(val(child(second, "crossAx")), x));
    }

    // 两组必须明确引用同一分类轴和数值轴。部分 Office 文件将 axId 写成带符号的十进制串。
    private static boolean sharedAxisColumnsAndLines(Element bar, Element line, Element cat, Element value) {
        if (bar == null || line == null || !"col".equals(val(child(bar, "barDir")))
                || !List.of("", "clustered", "standard").contains(val(child(bar, "grouping")))
                || !List.of("", "standard").contains(val(child(line, "grouping")))
                || child(value, "dispUnits") != null) return false;
        var x = val(child(cat, "axId"));
        var y = val(child(value, "axId"));
        if (!crossPair(cat, value)) return false;
        for (var group : List.of(bar, line)) {
            var ids = axisIds(group);
            if (ids.size() != 2 || !ids.contains(x) || !ids.contains(y)) return false;
        }
        return true;
    }

    // 只有标题元素存在、且未写入 tx 时，Office 才请求生成标题。显式空文本仍为空。
    static String title(Element owner, String generated) {
        var title = child(owner, "title");
        if (title == null) return "";
        var tx = child(title, "tx");
        if (tx == null) return on(child(owner, "autoTitleDeleted")) ? "" : generated;
        return "chart".equals(owner.getLocalName()) ? richCaption(tx) : caption(tx);
    }

    static String richCaption(Element tx) {
        var rich = child(tx, "rich");
        if (rich == null) return caption(tx);
        // 标题的显式段落、空段、软换行都是布局输入。txPr 下的示例段只定义样式。
        var text = new StringBuilder();
        boolean first = true;
        for (var p : children(rich)) {
            if (!"p".equals(p.getLocalName())) continue;
            if (!first) text.append('\n');
            first = false;
            for (var run : children(p)) {
                if ("br".equals(run.getLocalName())) text.append('\n');
                else {
                    var value = child(run, "t");
                    if (value != null) text.append(value.getTextContent());
                }
            }
        }
        return text.toString();
    }

    String palette(int index, int count) {
        if (colors.isEmpty()) return styles.accent(index);
        String base = colors.get(Math.floorMod(index, colors.size()));
        if (!linear || count <= 1) {
            if (variations.isEmpty()) return base;
            return Styles.transformColor(variations.get(index / colors.size() % variations.size()), base);
        }
        double step = (.42 * (2d * index - count)) / count;
        int rgb = Integer.parseInt(base, 16);
        double mix = 1 - Math.abs(step), white = Math.max(0, step);
        return Styles.rgb(Styles.blend((rgb >> 16) / 255d, mix, white),
                Styles.blend((rgb >> 8 & 255) / 255d, mix, white), Styles.blend((rgb & 255) / 255d, mix, white));
    }

    static String caption(Element tx) {
        if (tx == null) return "";
        var runs = tx.getElementsByTagNameNS("*", "t");
        var text = new StringBuilder();
        for (int i = 0; i < runs.getLength(); i++) text.append(runs.item(i).getTextContent());
        if (runs.getLength() != 0) return text.toString();
        // 系列名可以引用多格。缓存顺序由 pt/@idx 指定，稀疏索引和空格不产生额外名称。
        var source = cache(tx);
        if (source != null) {
            var parts = points(source);
            if (parts.size() == 1) return parts.values().iterator().next();
            return String.join(" ", parts.values().stream().filter(v -> !v.isBlank()).map(String::strip).toList());
        }
        var v = find(tx, "v");
        return v == null ? "" : v.getTextContent();
    }

    boolean radial() {
        return kind.equals("pieChart") || kind.equals("pie3DChart") || kind.equals("doughnutChart") || kind.equals("ofPieChart");
    }

    // 复合饼图的汇总点排在原系列末尾。稀疏缓存中它的索引未必等于已读取的值数。
    int summaryIndex(Series s) {
        var source = cache(child(s.spec(), "val"));
        int count = number(val(child(source, "ptCount")), 0);
        int last = categories.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1);
        return last == Integer.MAX_VALUE ? -1 : Math.max(count, last + 1);
    }

    boolean wholePie(Series s) {
        if (!radial() || kind.equals("ofPieChart") || declaredSeries != 1 || s.values().size() != categories.size()) return false;
        var count = child(cache(child(s.spec(), "val")), "ptCount");
        if (number(val(count), 0) > s.values().size()) return false;
        int index = 0;
        for (int key : s.values().keySet()) if (key != index++) return false;
        return true;
    }

    // 第一级是分类名，外层的每个点标出一段连续分类的开始索引。
    List<Map<Integer, String>> categoryGroups() {
        if (on(child(xAxis, "noMultiLvlLbl"))) return List.of();
        for (var s : series) {
            var levels = find(child(s.spec(), "cat"), "multiLvlStrCache");
            if (levels == null) continue;
            return children(levels).stream().filter(e -> "lvl".equals(e.getLocalName())).skip(1)
                    .map(ChartData::points).filter(m -> !m.isEmpty()).toList();
        }
        return List.of();
    }

    Ink sectorColor(Series series, int key) {
        return series.color(key, series.fill().withColor(palette(key, series.values().size())));
    }

    String textColor(Element props, String fallback) {
        return styles.drawingColor(child(find(props, "defRPr"), "solidFill"), fallback);
    }

    private Ink pointColor(Element props, Ink fallback) {
        var fill = child(props, "solidFill");
        if (radial()) {
            // 扇区目前以纯色面投影。每个点和相应图例共用该点渐变中间的色标。
            if (fill == null && child(props, "gradFill") != null) {
                var gradient = DrawingProperties.gradient(styles, props, fallback.rgb());
                if (gradient != null) {
                    var stop = gradient.stops().get(gradient.stops().size() / 2);
                    return new Ink(stop.color(), stop.opacity());
                }
            }
            // 缺少主题部件时仍按显式 accent 编号区分扇区和图例。仅有线条的点沿用分类色。
            String key = val(child(fill, "schemeClr"));
            if (key.startsWith("accent")) {
                int accent = number(key.substring(6), 0);
                if (accent >= 1 && accent <= 6) fallback = fallback.withColor(styles.accent(accent - 1));
            }
        }
        return ink(fill, fallback);
    }

    // Word 在系列和单点上分别解释反色开关。存在 dPt 时取其自身默认值，与标题样式无关。
    private static boolean invertNegative(Element owner) {
        var flag = child(owner, "invertIfNegative");
        return flag == null || on(flag);
    }

    // 柱体的 spPr 是一套画色。无 spPr 的单点沿用系列画色，显式 spPr 从图表默认值开始。
    private PointStyle barStyle(Element owner, Ink accent) {
        var props = child(owner, "spPr");
        var solid = child(props, "solidFill");
        var fill = child(props, "noFill") != null ? Ink.NONE : ink(solid, accent);
        return new PointStyle(fill, outline(child(props, "ln"), Pen.BAR),
                solid == null && fill.visible(), invertNegative(owner));
    }

    static boolean barGroup(String type) {
        return type.equals("barChart") || type.equals("bar3DChart");
    }

    private PointStyle seriesStyle(Element series, String type, Ink accent) {
        if (barGroup(type)) return barStyle(series, accent);
        var props = child(series, "spPr");
        var line = child(props, "ln");
        var lineFill = child(line, "solidFill");
        var stroke = ink(lineFill, accent);
        var fill = ink(child(props, "solidFill"), new Ink(or(stroke.rgb(), accent.rgb())));
        if (type.equals("pie3DChart")) {
            return new PointStyle(fill, outline(line, new Pen(Ink.NONE, 2)));
        }
        if (type.equals("scatterChart") && lineFill == null) {
            fill = ink(child(child(child(series, "marker"), "spPr"), "solidFill"), fill);
        }
        float weight = child(line, "noFill") != null ? 0 : Math.max(0,
                number(attr(line, "w"), office2010Lines ? 19050 : 28575) / 12700f);
        var pen = new Pen(lineFill == null ? fill : stroke, weight);
        return new PointStyle(fill, pen);
    }

    private Map<Integer, PointStyle> pointStyles(Element group, Element series, Ink accent,
                                                PointStyle base, int count) {
        var points = new LinkedHashMap<Integer, PointStyle>();
        var type = group.getLocalName();
        for (var item : children(series)) {
            if (!item.getLocalName().equals("dPt")) continue;
            int i = number(val(child(item, "idx")), -1);
            if (i < 0) continue;
            var props = child(item, "spPr");
            if (barGroup(type)) {
                points.put(i, props == null
                        ? new PointStyle(base.fill(), base.pen(), base.automaticFill(), invertNegative(item))
                        : barStyle(item, accent));
            } else if (props != null) {
                var fill = radial() && on(child(group, "varyColors"))
                        ? base.fill().withColor(palette(i, count)) : base.fill();
                var pen = type.equals("pie3DChart") ? outline(child(props, "ln"), base.pen()) : base.pen();
                points.put(i, new PointStyle(pointColor(props, fill), pen));
            }
        }
        return points;
    }

    private void standard(Element group) {
        String type = group.getLocalName();
        boolean scatter = type.equals("scatterChart");
        for (var s : children(group)) {
            if (!s.getLocalName().equals("ser")) continue;
            declaredSeries++;
            var source = cache(child(s, scatter ? "yVal" : "val"));
            var vals = numbers(source);
            // 已声明点数但所有点都为空的序列仍有图例。只有引用、没有缓存时不能推测其内容。
            if (vals.isEmpty() && number(val(child(source, "ptCount")), 0) <= 0) continue;
            var code = child(source, "formatCode");
            var valueFormat = code == null ? ChartNumbers.GENERAL : ChartNumbers.parse(code.getTextContent());
            var pointFormats = new LinkedHashMap<Integer, ChartNumbers>();
            for (var point : children(source)) {
                if (!"pt".equals(point.getLocalName()) || attr(point, "formatCode").isBlank()) continue;
                int key = number(attr(point, "idx"), -1);
                if (vals.containsKey(key)) pointFormats.put(key, ChartNumbers.parse(attr(point, "formatCode")));
            }
            var cat = cache(child(s, "cat"));
            var labels = points(cat);
            var formatCode = child(cat, "formatCode");
            var format = or(attr(child(xAxis, "numFmt"), "formatCode"), formatCode == null ? "" : formatCode.getTextContent());
            if ("dateAx".equals(xAxis == null ? "" : xAxis.getLocalName()) || dateFormat(format)) {
                boolean year1904 = on(child(space, "date1904"));
                var locale = Locale.forLanguageTag(or(val(child(space, "lang")), "en"));
                var month = switch (format.toLowerCase(Locale.ROOT).replace("\\-", "-")) {
                    case "mmm-yy" -> DateTimeFormatter.ofPattern("MMM-yy", locale);
                    case "mmm-yyyy" -> DateTimeFormatter.ofPattern("MMM-yyyy", locale);
                    default -> null;
                };
                labels.replaceAll((index, v) -> date(v, format, year1904, month));
            }
            var xs = scatter ? numbers(cache(child(s, "xVal"))) : Map.<Integer, Double>of();
            if (scatter && xs.isEmpty()) {
                for (int i : vals.keySet()) xs.put(i, i + 1d);
            }
            // 仅一侧有缓存的索引仍是折线的断口。完全没有横坐标时沿用序号作为横轴。
            for (int i : xs.keySet()) {
                if (!vals.containsKey(i)) labels.putIfAbsent(i, Long.toString((long) i + 1));
            }
            var marker = child(s, "marker");
            var accent = new Ink(styles.accent(legendSeries.size()));
            var style = seriesStyle(s, type, accent);
            int index = number(val(child(s, "idx")), declaredSeries - 1);
            var samples = Samples.project(vals, xs, xDomain, yDomain,
                    scatter && "zero".equals(val(child(chart, "dispBlanksAs"))));
            var points = pointStyles(group, s, accent, style, vals.size());
            var entry = new Series(declaredSeries - 1, index < 0 ? declaredSeries - 1 : index,
                    caption(child(s, "tx")), style, readMarker(group, marker, scatter, style.fill().rgb()),
                    labels, samples, points, valueFormat, pointFormats, s);
            legendSeries.add(entry);
            if (!vals.isEmpty()) series.add(entry);
        }
    }

    private Marker readMarker(Element group, Element marker, boolean scatter, String color) {
        var declared = val(child(marker, "symbol"));
        var symbol = or(declared, scatter || on(child(group, "marker")) ? "circle" : "none");
        boolean lineChart = group.getLocalName().equals("lineChart");
        if (symbol.equals("none") && !lineChart) return Marker.NONE;
        // Word 折线图自动标记的默认直径为 6 磅。明示符号（含 none）默认 5 磅，size 优先。
        int fallback = lineChart && (declared.isEmpty() || declared.equals("auto")) ? 6 : 5;
        float size = Numbers.clamp(number(val(child(marker, "size")), fallback), 2, 72);
        if (symbol.equals("none")) return new Marker(symbol, size, Ink.NONE, Ink.NONE, 0);
        var props = child(marker, "spPr");
        var fill = child(props, "solidFill");
        var line = child(props, "ln");
        var edge = child(line, "solidFill");
        // 线形标记原先只描线。未指定画笔时保留其线宽，闭合图形不凭空增加描边。
        float open = switch (symbol) {
            case "plus", "x" -> .9f;
            case "dot", "dash" -> .75f;
            default -> 0;
        };
        boolean strokeOnly = symbol.equals("dot") || symbol.equals("dash");
        var body = strokeOnly || child(props, "noFill") != null ? Ink.NONE : ink(fill, new Ink(open > 0 ? "" : color));
        float width = line == null ? open : Math.max(0, number(attr(line, "w"), 6350)) / 12700f;
        var stroke = child(line, "noFill") != null || width == 0 ? Ink.NONE : ink(edge, new Ink(color));
        return new Marker(symbol, size, body, stroke, width);
    }

    private void extended() {
        var data = new LinkedHashMap<String, Element>();
        for (var d : children(child(space, "chartData"))) {
            if (d.getLocalName().equals("data")) data.put(attr(d, "id"), d);
        }
        for (var s : children(seriesGroup)) {
            if (!s.getLocalName().equals("series")) continue;
            var d = data.get(val(child(s, "dataId")));
            var levels = children(child(d, "strDim")).stream().filter(e -> e.getLocalName().equals("lvl"))
                    .map(ChartData::points).toList();
            var values = numbers(child(child(d, "numDim"), "lvl"));
            if (values.isEmpty()) continue;
            if (hierarchy.isEmpty()) hierarchy.addAll(Lists.reversed(levels));
            var color = ink(child(child(s, "spPr"), "solidFill"), new Ink(styles.accent(series.size())));
            var pen = new Pen(color, 1);
            var overrides = new LinkedHashMap<Integer, PointStyle>();
            for (var point : children(s)) {
                if (!point.getLocalName().equals("dataPt")) continue;
                int i = number(attr(point, "idx"), -1);
                var fill = child(child(point, "spPr"), "solidFill");
                if (i >= 0 && fill != null) overrides.put(i, new PointStyle(ink(fill, color), pen));
            }
            series.add(new Series(series.size(), series.size(), caption(child(s, "tx")), new PointStyle(color, pen),
                    Marker.NONE, levels.isEmpty() ? Map.of() : Lists.first(levels), new Samples(values, Map.of()),
                    overrides, ChartNumbers.GENERAL, Map.of(), s));
        }
    }

    // 单圈饼图只取一个系列。不能让较早的无缓存引用替换当前已能绘制的有效缓存系列。
    static boolean shadowedPieReference(Element reference) {
        if (!(reference.getParentNode().getParentNode() instanceof Element series)
                || !"ser".equals(series.getLocalName()) || !(series.getParentNode() instanceof Element group)) return false;
        return switch (group.getLocalName()) {
            case "pieChart", "pie3DChart", "ofPieChart" -> children(group).stream()
                    .filter(s -> "ser".equals(s.getLocalName()) && !numbers(cache(child(s, "val"))).isEmpty())
                    .findFirst().map(selected -> selected != series).orElse(false);
            default -> false;
        };
    }

    private static Element cache(Element holder) {
        for (var group : children(holder)) {
            switch (group.getLocalName()) {
                case "strLit", "numLit" -> { return group; }
                case "multiLvlStrRef" -> { return find(group, "lvl"); }
                case "strRef" -> { return child(group, "strCache"); }
                case "numRef" -> { return child(group, "numCache"); }
                default -> { }
            }
        }
        return null;
    }

    // ptCount 和 idx 来自文件，不能据此预先分配。隐藏或缺失值保留原索引，避免后面的点左移。
    private static Map<Integer, String> points(Element cache) {
        var result = new TreeMap<Integer, String>();
        for (Element point : children(cache)) {
            if (!"pt".equals(point.getLocalName())) continue;
            int i = number(attr(point, "idx"), -1);
            if (i >= 0) result.put(i, (child(point, "v") == null ? point : child(point, "v")).getTextContent());
        }
        return result;
    }

    private static Map<Integer, Double> numbers(Element cache) {
        var result = new TreeMap<Integer, Double>();
        points(cache).forEach((index, s) -> {
            double value = numeric(s, Double.NaN);
            if (Double.isFinite(value)) result.put(index, value);
        });
        return result;
    }

    static double numeric(String input, double fallback) {
        try {
            double value = Double.parseDouble(input);
            return Double.isFinite(value) ? value : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static boolean dateFormat(String format) {
        String code = format.replaceAll("\"[^\"]*\"|\\[[^\\]]*]", "");
        return code.matches("(?i).*(yy|dd|mm|d[./-]m|m[./-]d).*");
    }

    private static String date(String value, String format, boolean year1904, DateTimeFormatter month) {
        double day = numeric(value, Double.NaN);
        if (!(day >= 0 && day <= 2958465)) return value;
        var start = year1904 ? LocalDate.of(1904, 1, 1)
                : LocalDate.of(1899, 12, day < 60 ? 31 : 30);
        var date = start.plusDays((long) day);
        if (month != null) return month.format(date);
        return switch (format.toLowerCase(Locale.ROOT)) {
            case "yyyy-mm-dd" -> date.toString();
            case "yyyy" -> Integer.toString(date.getYear());
            case "m/d" -> date.getMonthValue() + "/" + date.getDayOfMonth();
            default -> date.getMonthValue() + "/" + date.getDayOfMonth() + "/" + date.getYear();
        };
    }
}

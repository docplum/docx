package org.docplum.docx.internal.drawing.geometry;

import org.docplum.docx.internal.model.Model.Insets;

import org.w3c.dom.Element;

import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** ECMA-376-1 附录 H。只从库内读取公式，文档只提供预设名和数值调节点。 */
public final class DrawingGeometry {
    private static final double EMU = 12700;
    private static final double ANGLE = Math.PI / 10800000;
    private static final Map<String, Definition> SHAPES = load("presetShapeDefinitions.xml");

    private static final class Text {
        static final Map<String, Definition> WARPS = load("presetTextWarpDefinitions.xml");
    }

    private record Formula(String name, String[] terms) {}
    private record Step(String command, String[] terms) {}
    private record Path(int width, int height, String fill, boolean stroke, boolean extrude, List<Step> steps) {}
    private record Definition(List<Formula> defaults, List<Formula> guides, String[] rect, List<Path> paths) {}

    private static Map<String, Definition> load(String name) {
        // 将只读资源一次性转成命令，文档间不共享 DOM、求值变量或可变的几何路径。
        var result = new HashMap<String, Definition>();
        try (var input = DrawingGeometry.class.getResourceAsStream("ecma376/" + name)) {
            if (input == null) throw new IOException("找不到内置绘图定义 " + name);
            for (var shape : children(parse(input, name))) {
                var paths = new ArrayList<Path>();
                for (var path : children(child(shape, "pathLst"))) {
                    var steps = new ArrayList<Step>();
                    for (var command : children(path)) {
                        var op = command.getLocalName();
                        var args = new ArrayList<String>();
                        if (op.equals("arcTo")) {
                            for (String a : List.of("wR", "hR", "stAng", "swAng")) args.add(attr(command, a));
                        } else for (var pt : children(command)) {
                            args.add(attr(pt, "x"));
                            args.add(attr(pt, "y"));
                        }
                        steps.add(new Step(op, args.toArray(String[]::new)));
                    }
                    paths.add(new Path(number(attr(path, "w"), 0), number(attr(path, "h"), 0),
                            attr(path, "fill"), enabled(or(attr(path, "stroke"), "1")),
                            enabled(or(attr(path, "extrusionOk"), "1")), List.copyOf(steps)));
                }
                var r = child(shape, "rect");
                String[] box = r == null ? null : new String[]{attr(r, "l"), attr(r, "t"), attr(r, "r"), attr(r, "b")};
                // 此版附录 H 里 pie 的上、右边距写反。Word 用与 ellipse 相同的内接矩形。
                if ("pie".equals(shape.getLocalName())) box = new String[]{"il", "it", "ir", "ib"};
                // 图表标记先定义符号再定义底色。底色不能遮住符号。
                if (shape.getLocalName().startsWith("chart")) java.util.Collections.reverse(paths);
                result.put(shape.getLocalName(), new Definition(formulas(child(shape, "avLst")),
                        formulas(child(shape, "gdLst")), box, List.copyOf(paths)));
            }
            return Map.copyOf(result);
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static List<Formula> formulas(Element list) {
        return children(list).stream()
                .map(g -> new Formula(attr(g, "name"), attr(g, "fmla").strip().split("\\s+"))).toList();
    }

    public static boolean supports(String name) { return SHAPES.containsKey(name) || "upArrow".equals(name); }

    public static ShapePath shape(String name, float w, float h, Map<String, Integer> adjustments, String dash) {
        if (!(w > 0 && h > 0)) return null;
        // Word 将落在标注内部的尖端推到边缘，不向正文挖缺口。
        if (name.startsWith("wedge")) {
            double dx = adjustments.getOrDefault("adj1", -20833), dy = adjustments.getOrDefault("adj2", 62500);
            if (name.equals("wedgeEllipseCallout")) {
                double length = Math.hypot(dx, dy);
                if (length == 0) name = "ellipse";
                else if (length < 50000) adjustments = Map.of("adj1", (int) Math.round(dx * 50000 / length),
                        "adj2", (int) Math.round(dy * 50000 / length));
            } else if (Math.abs(dx) <= 50000 && Math.abs(dy) <= 50000) {
                name = name.equals("wedgeRoundRectCallout") ? "roundRect" : "rect";
                adjustments = Map.of("adj", adjustments.getOrDefault("adj3", 16667));
            }
        }
        // 2016 版重复了 upDownArrow，缺 upArrow。以相同调节点上下翻转 downArrow。
        if (name.equals("upArrow")) return build(SHAPES.get("downArrow"), w, h, adjustments, dash).mirror(false, true);
        return build(SHAPES.get(name), w, h, adjustments, dash);
    }

    // 奇数条路径分别承载文字，偶数条路径成对定义字面的上下包络。
    public static boolean warpAlong(String name) {
        var definition = Text.WARPS.get(name);
        return definition != null && definition.paths.size() % 2 != 0;
    }

    public static ShapePath warp(String name, float w, float h, Map<String, Integer> adjustments) {
        return build(Text.WARPS.get(name), w, h, adjustments, "");
    }

    public static Map<String, Integer> adjustments(Element preset) {
        var result = new HashMap<String, Integer>();
        for (var guide : children(child(preset, "avLst"))) {
            var f = attr(guide, "fmla").strip();
            if (f.startsWith("val ")) {
                try {
                    result.put(attr(guide, "name"), Integer.parseInt(f.substring(4).strip()));
                } catch (NumberFormatException ignored) {
                    // 非数值调节点继续使用对应预设的缺省值。
                }
            }
        }
        return result;
    }

    private static ShapePath build(Definition def, float w, float h, Map<String, Integer> adjustments, String dash) {
        if (def == null || !(w > 0 && h > 0)) return null;
        var values = new DrawingGeometry(w * EMU, h * EMU);
        for (var f : def.defaults) {
            Integer control = adjustments.get(f.name);
            values.variables.put(f.name, control == null ? values.evaluate(f.terms) : control.doubleValue());
        }
        // 相同名字的引导值可以被后续步骤更新（例如圆箭头）。
        for (var f : def.guides) values.variables.put(f.name, values.evaluate(f.terms));
        var paths = new ArrayList<ShapePath.Contour>();
        for (var path : def.paths) {
            var outline = values.draw(path);
            var scale = AffineTransform.getScaleInstance(path.width > 0 ? w / path.width : 1 / EMU,
                    path.height > 0 ? h / path.height : 1 / EMU);
            double tone = switch (path.fill) {
                case "lighten" -> .4;
                case "lightenLess" -> 50d / 255;
                case "darken" -> -.4;
                case "darkenLess" -> -50d / 255;
                default -> 0;
            };
            paths.add(new ShapePath.Contour(new Path2D.Float(outline, scale), !"none".equals(path.fill), path.stroke, tone, path.extrude));
        }
        Insets insets = Insets.ZERO;
        if (def.rect != null) {
            var a = values.resolve(def.rect);
            if (a[0] <= a[2] && a[1] <= a[3]) {
                insets = new Insets((float) (a[1] / EMU), w - (float) (a[2] / EMU),
                        h - (float) (a[3] / EMU), (float) (a[0] / EMU));
            }
        }
        return new ShapePath(w, h, List.copyOf(paths), insets, dash, List.of());
    }

    private final Map<String, Double> variables = new HashMap<>();

    private DrawingGeometry(double w, double h) {
        variables.put("t", 0d);
        variables.put("l", 0d);
        variables.put("w", w);
        variables.put("h", h);
        variables.put("r", w);
        variables.put("b", h);
        variables.put("hc", w / 2);
        variables.put("vc", h / 2);
        variables.put("ss", Math.min(w, h));
        variables.put("cd2", 10800000d);
        variables.put("cd4", 5400000d);
        variables.put("3cd4", 16200000d);
    }

    private double value(String name) {
        Double stored = variables.get(name);
        if (stored != null) return stored;
        int pos = name.indexOf('d');
        if (pos > 0) return variables.get(name.substring(0, pos)) / Integer.parseInt(name.substring(pos + 1));
        return Double.parseDouble(name);
    }

    private double[] resolve(String[] terms) {
        var values = new double[terms.length];
        for (int i = 0; i < terms.length; i++) values[i] = value(terms[i]);
        return values;
    }

    private double evaluate(String[] terms) {
        double x = value(terms[1]);
        double y = terms.length < 3 ? 0 : value(terms[2]);
        double z = terms.length < 4 ? 0 : value(terms[3]);
        double result = switch (terms[0]) {
            case "val" -> x;
            case "*/" -> z == 0 ? 0 : x * y / z;
            case "+-" -> x + y - z;
            case "+/" -> z == 0 ? 0 : (x + y) / z;
            case "?:" -> x > 0 ? y : z;
            case "pin" -> x > y ? x : Math.min(y, z);
            case "max" -> Math.max(x, y);
            case "min" -> Math.min(x, y);
            case "abs" -> Math.abs(x);
            case "mod" -> Math.hypot(x, Math.hypot(y, z));
            case "sqrt" -> Math.sqrt(Math.abs(x));
            case "at2" -> x == 0 && y == 0 ? 0 : Math.atan2(y, x) / ANGLE;
            case "cat2" -> x * Math.cos(Math.atan2(z, y));
            case "sat2" -> x * Math.sin(Math.atan2(z, y));
            case "sin" -> x * Math.sin(y * ANGLE);
            case "cos" -> x * Math.cos(y * ANGLE);
            case "tan" -> x * Math.tan(y * ANGLE);
            default -> throw new IllegalStateException("未知预设公式 " + terms[0]);
        };
        return Double.isFinite(result) ? result : 0;
    }

    private Path2D.Double draw(Path spec) {
        var path = new Path2D.Double();
        for (var step : spec.steps) {
            var a = resolve(step.terms);
            switch (step.command) {
                case "moveTo" -> path.moveTo(a[0], a[1]);
                case "lnTo" -> path.lineTo(a[0], a[1]);
                case "quadBezTo" -> path.quadTo(a[0], a[1], a[2], a[3]);
                case "cubicBezTo" -> path.curveTo(a[0], a[1], a[2], a[3], a[4], a[5]);
                case "arcTo" -> arc(path, a[0], a[1], a[2] * ANGLE, a[3] * ANGLE);
                case "close" -> path.closePath();
                default -> throw new IllegalStateException("未知预设路径 " + step.command);
            }
        }
        return path;
    }

    private static double parameter(double rx, double ry, double angle) {
        double sin = Math.sin(angle), cos = Math.cos(angle);
        if (rx == 0 || ry == 0) {
            if (Math.abs(sin) < 1e-12 || Math.abs(cos) < 1e-12) return Math.atan2(sin, cos);
        }
        return Math.atan2(rx * sin, ry * cos);
    }

    // OOXML 的角度从圆心沿射线量取。非正圆的参数角不同，且纵轴向下。
    private static void arc(Path2D.Double path, double rx, double ry, double start, double sweep) {
        if (rx < 0 || ry < 0 || rx == 0 && ry == 0 || sweep == 0) return;
        // 单轴半径为零时仍有沿另一轴的位移。按非零圆弧的极限保留四分之一圈的端点。
        double a = parameter(rx, ry, start);
        double b = parameter(rx, ry, start + sweep);
        double delta = b - a;
        if (Math.abs(sweep) >= 2 * Math.PI - 1e-10) delta = Math.copySign(2 * Math.PI, sweep);
        else if (delta < 0 && sweep > 0) delta += 2 * Math.PI;
        else if (delta > 0 && sweep < 0) delta -= 2 * Math.PI;
        var p = path.getCurrentPoint();
        double x = p.getX() - rx * (1 + Math.cos(a));
        double y = p.getY() - ry * (1 + Math.sin(a));
        path.append(new Arc2D.Double(x, y, 2 * rx, 2 * ry, -Math.toDegrees(a), -Math.toDegrees(delta), Arc2D.OPEN), true);
    }
}

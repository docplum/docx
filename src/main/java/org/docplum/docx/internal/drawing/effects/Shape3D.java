package org.docplum.docx.internal.drawing.effects;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.geometry.DrawingGeometry;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.drawing.geometry.VmlGeometry;
import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.docplum.docx.internal.model.Model.Component;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.drawing.Anchor;
import org.docplum.docx.internal.model.drawing.PictureFrame;
import org.docplum.docx.internal.model.drawing.PictureFrame.PicturePlane;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;

import java.awt.BasicStroke;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.docplum.docx.internal.ooxml.DrawingProperties.emu;
import static org.docplum.docx.internal.ooxml.Xml.*;

/** DrawingML 正交投影，局部原点仍在原框左上。PDF 和 SVG 复用同一批矢量面。 */
public final class Shape3D {
    private final AffineTransform projection;
    private final float dx, dy;
    private final String face, side, material;
    private final Lighting light;
    private final double azimuth;
    private final double flatness;
    private final float opacity;
    private final List<Figure> figures = new ArrayList<>();

    // 某些预设的备用 VML 带有文档实际保存的数值轮廓。只借用同一 Choice 的几何，保留原三维属性。
    public static ShapePath fallback(Element root, float width, float height) {
        if (root == null) return null;
        var props = switch (root.getLocalName()) {
            case "Choice" -> find(root, "spPr");
            case "spPr" -> root;
            default -> null;
        };
        if (child(props, "prstGeom") == null || child(props, "sp3d") == null || !"orthographicFront".equals(
                attr(child(child(props, "scene3d"), "camera"), "prst"))) return null;
        Element choice = root;
        while (!"Choice".equals(choice.getLocalName())) {
            if (!(choice.getParentNode() instanceof Element parent) || "wgp".equals(parent.getLocalName())) return null;
            choice = parent;
        }
        if (!(choice.getParentNode() instanceof Element alternate)
                || !"AlternateContent".equals(alternate.getLocalName())) return null;
        var pict = child(child(alternate, "Fallback"), "pict");
        var vml = child(pict, "shape");
        if (vml == null || children(pict).size() != 1 || child(vml, "imagedata") != null
                || child(vml, "textbox") != null) return null;
        return VmlGeometry.path(vml, width, height);
    }

    public static Shape project(Element props, Shape shape, Styles styles) {
        var scene = child(props, "scene3d");
        var camera = child(scene, "camera");
        var model = child(props, "sp3d");
        var bevel = child(model, "bevelT");
        float depth = Math.max(0, emu(model, "extrusionH"));
        float w = shape.width(), h = shape.height();
        if (!"orthographicFront".equals(attr(camera, "prst")) || w <= 0 || h <= 0
                || !DrawingPaint.solidColors(shape) || shape.fill().isEmpty()
                || child(props, "custGeom") != null || depth == 0 && bevel == null) return shape;
        var path = shape.path();
        // 正视、无挤出的不透明倒角不改变投影外轮廓，保留原轮廓和定位给阴影。
        boolean shadow = shape.shadow() != null;
        if (shadow && (depth > 0 || shape.strokeOutline() || !"matte".equals(attr(model, "prstMaterial"))
                || !List.of("threePt", "glow").contains(attr(child(scene, "lightRig"), "rig"))
                || path != null && path.paint().fillAlpha() != 1)) return shape;
        java.awt.Shape outline;
        if (path == null && "rect".equals(shape.geometry())) outline = new Rectangle2D.Float(0, 0, w, h);
        else if (path != null && path.contours().stream().allMatch(c -> c.tone() == 0)) {
            // 多路径预设可另给不可见的挤出轮廓。开放线条不补闭合边。
            var surface = new Area();
            for (var c : path.contours()) {
                if (c.extrude() && (c.fill() || !c.stroke())) surface.add(new Area(c.outline()));
            }
            if (surface.isEmpty()) return shape;
            outline = surface;
        } else return shape;
        var renderer = new Shape3D(shape, scene, model, styles, new Area(outline).getBounds2D());
        // 仅支持正面朝向观察者的场景。背面、侧视及透视相机保留原二维输出。
        if (renderer.projection.getDeterminant() <= 1e-8) return shape;
        if (shadow && !renderer.projection.isIdentity()) return shape;
        var body = new Area(outline);
        if (body.isEmpty()) return shape;
        float pen = shape.strokeOutline() ? shape.border().width() : 0;
        if (pen > 0 && body.isRectangular()) {
            var r = body.getBounds2D();
            body = new Area(new Rectangle2D.Double(r.getX() - pen / 2, r.getY() - pen / 2,
                    r.getWidth() + pen, r.getHeight() + pen));
        } else if (pen > 0) body.add(new Area(new BasicStroke(pen).createStrokedShape(body)));
        renderer.draw(body, depth, bevel, shape.strokeOutline() ? shape.border() : new Edge(0, ""));
        if (path != null && pen > 0) for (var part : path.contours()) {
            if (part.stroke() && !part.fill()) {
                // 正面已经绘过边缘，装饰线只补内部的笔画，避免倒角外多一圈轮廓。
                var stroke = new BasicStroke(pen);
                var ink = new Area(stroke.createStrokedShape(part.outline()));
                ink.subtract(new Area(stroke.createStrokedShape(outline)));
                if (!ink.isEmpty()) renderer.figures.add(new Figure(renderer.projection.createTransformedShape(ink),
                        shape.border().color(), "", 0));
            }
        }
        if (path != null) for (var part : path.details()) {
            renderer.figures.add(new Figure(renderer.projection.createTransformedShape(part.path()),
                    part.fill(), part.stroke(), part.weight(), part.opacity()));
        }
        var result = new ShapePath(w, h, shadow ? ShapePath.shadowPath(shape).contours() : List.of(),
                path == null ? Insets.ZERO : path.padding(), "",
                List.copyOf(renderer.figures));
        var a = shape.anchor();
        var e = shape.effect();
        // 文本框已在 Drawings.read 中按 effectExtent 调整。偏移定位时仍使用原框。
        if (!shadow && a != null && shape.text() == null) {
            a = a.withAxes(a.x().withInsets(e.left(), e.right(), false), a.y().withInsets(e.top(), e.bottom(), false));
        }
        return new Shape(shape.geometry(), w, h, shape.fill(), shape.border(), shape.text(), a,
                null, shape.shadow(), result, shape.orientation(), e, null, shape.alt(), shape.link());
    }

    private static double radians(Element rotation, String axis) {
        return Math.toRadians(number(attr(rotation, axis), 0) / 60000d);
    }

    // 仅有相机旋转也会改变正投影，不能要求图形同时设置挤出厚度。
    private static AffineTransform view(double lat, double lon, double rev, double x, double y) {
        var map = AffineTransform.getRotateInstance(-rev, x, y);
        map.translate(x, y);
        map.concatenate(new AffineTransform(Math.cos(lon), Math.sin(lat) * Math.sin(lon),
                0, Math.cos(lat), 0, 0));
        map.translate(-x, -y);
        return map;
    }

    private static AffineTransform front(Element props, float w, float h) {
        var camera = child(child(props, "scene3d"), "camera");
        if (!"orthographicFront".equals(attr(camera, "prst")) || number(attr(camera, "zoom"), 100000) != 100000
                || child(props, "sp3d") != null || child(props, "custGeom") != null) return null;
        var rot = child(camera, "rot");
        var map = view(radians(rot, "lat"), radians(rot, "lon"), radians(rot, "rev"), w / 2, h / 2);
        return map.getDeterminant() > 1e-8 ? map : null;
    }

    private static ShapePath projected(ShapePath path, AffineTransform view) {
        if (view.isIdentity()) return path;
        var faces = path.contours().stream().map(c -> new ShapePath.Contour(
                view.createTransformedShape(c.outline()), c.fill(), c.stroke(), c.tone(), c.extrude())).toList();
        return new ShapePath(path.width(), path.height(), faces, path.padding(), path.paint(), path.details());
    }

    public static Shape surface(Element props, Shape shape) {
        // 仅投影轮廓时沿用原描边画笔，渐变或图案描边仍可用。
        if (shape.text() != null || !DrawingPaint.solidFill(shape) || shape.fill().isEmpty() || shape.shadow() != null
                || shape.glow() != null || shape.orientation().changed()) return shape;
        var map = front(props, shape.width(), shape.height());
        if (map == null || map.isIdentity()) return shape;
        var path = ShapePath.shadowPath(shape);
        if (!path.details().isEmpty()) return shape;
        return new Shape(shape.geometry(), shape.width(), shape.height(), shape.fill(), shape.border(), null,
                shape.anchor(), null, null, projected(path, map), shape.orientation(), shape.effect(), null,
                shape.alt(), shape.link());
    }

    // 直接用图片填充的预设形状。纹理、各面的明暗与描边共用同一投影，版面仍用原来的占位。
    public static Drawing surface(Element props, Picture pic) {
        String preset = attr(child(props, "prstGeom"), "prst");
        float w = pic.width(), h = pic.height();
        var frame = pic.frame();
        if (preset.isEmpty() || !DrawingGeometry.supports(preset) || child(props, "sp3d") != null
                || pic.orientation().changed() || pic.shadow() != null || pic.media().layers() != null
                || !pic.fill().isEmpty() || pic.gradient() != null || w <= 0 || h <= 0) return pic;
        var map = child(props, "scene3d") == null ? new AffineTransform() : front(props, w, h);
        if (map == null || map.isIdentity() && (preset.equals("rect") || !frame.rectangle())) return pic;
        var path = ShapePath.read(props, w, h, frame.border(), pic.orientation(), frame.paint());
        if (path == null && preset.equals("rect")) {
            path = new ShapePath(w, h, List.of(new ShapePath.Contour(new Rectangle2D.Float(0, 0, w, h), true, true)),
                    Insets.ZERO, frame.paint(), List.of());
        }
        if (path == null || !path.details().isEmpty()) return pic;
        path = projected(path, map);
        var clip = new Area();
        for (var c : path.contours()) if (c.fill()) clip.add(new Area(c.outline()));
        if (clip.isEmpty()) return pic;
        var shades = path.contours().stream().filter(c -> c.fill() && c.tone() != 0)
                .map(c -> new Figure(c.outline(), c.tone() > 0 ? "FFFFFF" : "000000", "", 0,
                        (float) Math.abs(c.tone()))).toList();
        if (!shades.isEmpty() && (frame.paint().fillAlpha() < 1 || !PictureRegion.opaque(pic.media()))) shades = List.of();
        var backdrop = new PictureFrame(false, 0, new Edge(0, ""), frame.paint(), false, true, false,
                null, new PicturePlane(path, clip, map, shades));
        var image = new Picture(pic.media(), w, h, pic.alt(), pic.link(), Insets.ZERO, null, null, pic.orientation(),
                "", null, backdrop);
        var border = new Shape(preset, w, h, "", frame.border(), null, null, null, null, path, pic.orientation(), Insets.ZERO);
        return new Group(w, h, List.of(new Component(0, 0, image), new Component(0, 0, border)), pic.anchor(), pic.effect());
    }

    private Shape3D(Shape shape, Element scene, Element model, Styles styles, Rectangle2D bounds) {
        var rot = child(child(scene, "camera"), "rot");
        double lat = radians(rot, "lat"), lon = radians(rot, "lon"), rev = radians(rot, "rev");
        double x = bounds.getCenterX(), y = bounds.getCenterY();
        // 先按经度绕 Y 轴旋转，再按纬度绕 X 轴旋转。沿背面挤出单位深度在纸上偏移 (dx,dy)。
        projection = view(lat, lon, rev, x, y);
        double ex = Math.sin(lon), ey = -Math.sin(lat) * Math.cos(lon);
        dx = (float) (ex * Math.cos(rev) + ey * Math.sin(rev));
        dy = (float) (ey * Math.cos(rev) - ex * Math.sin(rev));
        face = shape.fill();
        side = styles.drawingColor(child(model, "extrusionClr"), face);
        material = attr(model, "prstMaterial");
        var lamp = child(scene, "lightRig");
        light = Lighting.preset(attr(lamp, "rig"));
        flatness = Math.max(.30, Math.max(shape.width(), shape.height()) / 310);
        opacity = switch (material) {
            case "clear" -> .46f;
            case "translucentPowder" -> .4f;
            default -> 1f;
        };
        azimuth = direction(lamp);
    }

    static double direction(Element lamp) {
        int turn = switch (attr(lamp, "dir")) {
            case "tr" -> 1;
            case "r" -> 2;
            case "br" -> 3;
            case "b" -> 4;
            case "bl" -> 5;
            case "l" -> 6;
            case "tl" -> 7;
            default -> 0;
        };
        return turn * Math.PI / 4 + radians(child(lamp, "rot"), "rev");
    }

    private AffineTransform plane(float z) {
        var matrix = AffineTransform.getTranslateInstance(dx * z, dy * z);
        matrix.concatenate(projection);
        return matrix;
    }

    private record Panel(double order, Figure figure) {}

    private void draw(Area body, float depth, Element bevel, Edge pen) {
        float h = bevel == null ? 0 : Math.max(0, number(attr(bevel, "h"), 76200) / 12700f);
        float w = bevel == null ? 0 : Math.max(0, number(attr(bevel, "w"), 76200) / 12700f);
        if (w <= 0 || h <= 0) w = h = 0;
        boolean wire = "legacyWireframe".equals(material);
        var back = plane(depth + h).createTransformedShape(body);
        // legacyWireframe 只显示黑色细棱，正背面和连接棱使用同一种笔画。
        if (wire) figures.add(new Figure(back, "", "000000", .25f));
        else if (opacity == 1) figures.add(new Figure(back, Styles.mix(side, -.7), "", 0));
        if (depth > 0) band(body, h + depth, h, 0, wire);
        if (wire) {
            figures.add(new Figure(projection.createTransformedShape(body), "", "000000", .25f));
            return;
        }
        // 在单位截面上分段，使倒角层数与文件内的绝对尺寸无关。
        var path = profile(attr(bevel, "prst")).getPathIterator(null, body.isRectangular() ? .001 : .004);
        var coords = new float[6];
        float inset = 0, z = h;
        String color = shade(0, 0, 1);
        var area = body;
        while (w > 0 && h > 0 && !path.isDone()) {
            if (path.currentSegment(coords) == PathIterator.SEG_LINETO) {
                coords[0] *= w;
                coords[1] *= h;
                if (inset == 0 && opacity == 1) {
                    figures.add(new Figure(plane(z).createTransformedShape(area), color, "", 0));
                }
                band(area, z, coords[1], coords[0] - inset, false);
                inset = coords[0];
                z = coords[1];
                area = new Area(body);
                if (inset > 0) area.subtract(new Area(new BasicStroke(2 * inset, BasicStroke.CAP_BUTT,
                        body.isPolygonal() ? BasicStroke.JOIN_MITER : BasicStroke.JOIN_ROUND).createStrokedShape(body)));
                if (area.isEmpty()) return;
            }
            path.next();
        }
        // 偏移后曲线交点可产生极多的微小线段。按展示尺寸简化后再交给 SVG/PDF。
        var front = new Path2D.Float();
        front.append(area.getPathIterator(plane(z), flatness), false);
        figures.add(new Figure(front, color,
                pen.width() > 0 && bevel == null ? pen.color() : "", pen.width() / 2, opacity));
    }

    // 预设倒角的近似截面从侧壁走向正面，横轴是向内缩进的比例，纵轴是离正面的深度比例。
    private static Path2D.Float profile(String preset) {
        var p = ShapePath.lines(0, 1);
        switch (preset) {
            case "coolSlant" -> {
                p.curveTo(0, .34, .32, .27, .46, .13);
                p.quadTo(.58, 0, 1, 0);
            }
            case "softRound" -> {
                p.curveTo(0, .18, .05, .04, .16, .04);
                p.quadTo(.48, .38, 1, .38);
            }
            case "convex" -> p.curveTo(.4, 1, .84, .86, 1, 0);
            case "slope" -> {
                p.quadTo(0, .2, .28, .2);
                p.lineTo(.48, .2);
                p.lineTo(.87, .74);
                p.quadTo(.9, .8, 1, .8);
            }
            case "divot" -> {
                p.quadTo(0, 0, .62, 0);
                p.lineTo(.66, .17);
                p.lineTo(.85, .17);
                p.quadTo(.9, 0, 1, 0);
            }
            case "riblet" -> {
                p.curveTo(0, .14, .83, .12, .89, .12);
                p.lineTo(.92, .19);
                p.lineTo(1, .12);
            }
            case "hardEdge" -> {
                p.lineTo(0, .34);
                p.lineTo(.46, .34);
                p.quadTo(.48, .75, 1, .75);
            }
            case "artDeco" -> {
                p.quadTo(.07, .72, .3, .72);
                p.quadTo(.47, 0, 1, 0);
            }
            case "angle" -> p.lineTo(1, 0);
            default -> p.curveTo(0, .448, .448, 0, 1, 0);
        }
        return p;
    }

    // 挤出面和倒角都由一圈四边形组成。隐面用绕序剔除，其余按视线方向由远到近覆盖。
    private void band(Area area, float outerDepth, float innerDepth, float shrink, boolean wire) {
        var outer = plane(outerDepth);
        var inner = plane(innerDepth);
        var parts = new ArrayList<Panel>();
        var path = area.getPathIterator(null, flatness);
        var p = new float[6];
        var points = new ArrayList<Point>();
        while (!path.isDone()) {
            int kind = path.currentSegment(p);
            if (kind == PathIterator.SEG_MOVETO) points.clear();
            if (kind != PathIterator.SEG_CLOSE) points.add(new Point(p[0], p[1]));
            else panels(points, parts, outer, inner, outerDepth - innerDepth, shrink, wire);
            path.next();
        }
        parts.sort(Comparator.comparingDouble(Panel::order));
        for (var part : parts) figures.add(part.figure());
    }

    private void panels(List<Point> points, List<Panel> parts, AffineTransform outer, AffineTransform inner,
                        float slope, float shrink, boolean wire) {
        int n = points.size();
        if (n > 2 && Lists.first(points).equals(Lists.last(points))) n--;
        for (int j = 0; j < n; j++) {
            var start = points.get(j);
            var end = points.get((j + 1) % n);
            float vx = end.x() - start.x(), vy = end.y() - start.y();
            double len = Math.hypot(vx, vy);
            if (len < .01) continue;
            float ox = (float) (-vy / len), oy = (float) (vx / len);
            float[] q = {start.x(), start.y(), end.x(), end.y(),
                    end.x() - shrink * ox, end.y() - shrink * oy,
                    start.x() - shrink * ox, start.y() - shrink * oy};
            if (shrink > 0) {
                miter(q, 4, end, points.get((j + 2) % n), ox, oy, shrink);
                miter(q, 6, points.get((j + n - 1) % n), start, ox, oy, shrink);
            }
            outer.transform(q, 0, q, 0, 2);
            inner.transform(q, 4, q, 4, 2);
            if (wire) {
                figures.add(new Figure(ShapePath.lines(q[0], q[1], q[6], q[7]), "", "000000", .25f));
            } else if ((q[2] - q[0]) * (q[1] - q[7]) > (q[3] - q[1]) * (q[0] - q[6])) {
                var color = shade(ox * slope, oy * slope, shrink);
                var panel = new Figure(ShapePath.polygon(q), color, color, .25f, opacity);
                parts.add(new Panel((q[0] + q[2]) * dx + (q[1] + q[3]) * dy, panel));
            }
        }
    }

    // 交点沿相邻法线的角平分线移动。锐角处限制斜接长度，防止细长尖端翻出轮廓。
    private static void miter(float[] q, int i, Point a, Point b, float ox, float oy, float shrink) {
        double vx = b.x() - a.x(), vy = b.y() - a.y();
        double len = Math.hypot(vx, vy);
        if (len < .01) return;
        double nx = -vy / len, ny = vx / len;
        double factor = shrink / Math.max(.3, 1 + nx * ox + ny * oy);
        q[i] += shrink * ox - (ox + nx) * factor;
        q[i + 1] += shrink * oy - (oy + ny) * factor;
    }

    // 光照预设描述主光、顶光、侧光、镜面反射与色温的相对强度。法线随灯架方向旋转，
    // 颜色从文档的主题色或 extrusionClr 计算，参数仅近似 Office 的预设，非规范中的绝对值。
    private record Lighting(double key, double top, double rim, double shine, double warmth) {
        static final Lighting THREE_POINT = new Lighting(1.1, .3, .01, .4, 0);

        static Lighting preset(String name) {
            return switch (name) {
                case "balanced" -> new Lighting(1.6, .6, .45, .25, 0);
                case "soft" -> new Lighting(.93, .48, .3, 0, 0);
                case "harsh" -> new Lighting(.85, .33, .05, .1, 0);
                case "flood" -> new Lighting(.95, .4, .02, .13, 0);
                case "contrasting" -> new Lighting(1, .5, .5, 0, 0);
                case "morning" -> new Lighting(.85, .05, .3, .035, .2);
                case "sunrise" -> new Lighting(.72, .06, .8, .03, .35);
                case "sunset" -> new Lighting(.42, .05, .2, .07, .48);
                case "chilly" -> new Lighting(1, .14, .12, .02, -.15);
                case "freezing" -> new Lighting(.7, .06, .68, .01, -.25);
                case "flat" -> new Lighting(1.7, .5, .9, .3, 0);
                case "twoPt" -> new Lighting(1.6, .14, .05, .2, 0);
                case "glow" -> new Lighting(1, .5, 1.5, 0, 0);
                case "brightRoom" -> new Lighting(1.25, 1.2, 2, .08, 0);
                default -> THREE_POINT;
            };
        }
    }

    public static String sideColor(Element lamp, String material, String base, double x, double y, double tilt) {
        // 从文字基线坐标转到形状坐标。俯仰时，上下侧面也接受一部分正面光。
        return shade(x, -y, Math.abs(y) * Math.tan(tilt), base, base, material,
                Lighting.preset(attr(lamp, "rig")), direction(lamp));
    }

    private String shade(double x, double y, double z) {
        return shade(x, y, z, face, side, material, light, azimuth);
    }

    private static String shade(double x, double y, double z, String face, String side, String material,
                                Lighting light, double azimuth) {
        double len = Math.sqrt(x * x + y * y + z * z);
        if (len == 0) return face;
        double nx = (x * Math.cos(azimuth) + y * Math.sin(azimuth)) / len;
        double ny = (y * Math.cos(azimuth) - x * Math.sin(azimuth)) / len;
        double nz = z / len;
        double intensity = light.key * nz + light.top * Math.max(0, -ny)
                + light.rim * Math.max(0, nx) + .35 * Math.max(0, -nx);
        if (nz < .99) intensity = Math.max(.008, intensity - .46 * nz * (ny + nx));
        double shine = light.shine * Math.pow(Math.max(0, .86 * nz - .5 * ny - .12 * nx), 22);
        if (nz > .999 && !light.equals(Lighting.THREE_POINT)) shine = light.shine * .6;
        shine += .1 * Math.pow(Math.max(0, -nx), 18);
        switch (material) {
            case "matte" -> shine = 0;
            case "metal" -> intensity *= 1.05;
            case "dkEdge" -> intensity *= .75;
            case "flat" -> { intensity = .5 + .5 * nz; shine = 0; }
            case "powder", "translucentPowder" -> shine += .02;
        }
        int base = Integer.parseInt(nz == 0 ? side : face, 16);
        double r = Styles.blend((base >> 16) / 255d, intensity * (1 + light.warmth), shine);
        double g = Styles.blend((base >> 8 & 255) / 255d, intensity, shine);
        double b = Styles.blend((base & 255) / 255d, intensity * (1 - light.warmth), shine);
        return Styles.rgb(r, g, b);
    }
}

package org.docplum.docx.internal.drawing.smartart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.drawing.geometry.DrawingGeometry;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.model.Model.Component;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Orientation;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.drawing.Anchor;
import org.docplum.docx.internal.model.drawing.PictureFrame;
import org.docplum.docx.internal.model.drawing.TextBox;
import org.docplum.docx.internal.ooxml.DrawingText;
import org.docplum.docx.internal.ooxml.opc.WordPackage;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;

import java.awt.geom.Ellipse2D;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 没有 diagramDrawing 时，按数据关系和已知的布局预设恢复可读的图。保留原尺寸。 */
public final class SmartArt {
    private static final Edge NONE = new Edge(0, "000000");
    private static final Orientation NORMAL = new Orientation(0, false, false);

    private static final class Node {
        final Element data;
        final List<Node> children = new ArrayList<>();
        Element picture;
        SmartArtRole image = SmartArtRole.NONE;
        SmartArtRole text = SmartArtRole.NONE, panel = SmartArtRole.NONE;
        SmartArtRole parentLink = SmartArtRole.NONE, siblingLink = SmartArtRole.NONE;
        Node parent;
        int level, span;
        float center, x, y;

        Node(Element data) {
            this.data = data;
            picture = child(child(data, "spPr"), "blipFill");
        }
    }

    private final WordPackage file;
    private final Styles styles;
    private final String part, link;
    private final float w, h;
    private final List<Component> parts = new ArrayList<>();
    private final List<Node> nodes = new ArrayList<>();
    private boolean reverse;

    public SmartArt(WordPackage file, Styles styles, String part, String link, float width, float height) {
        this.file = file;
        this.styles = styles;
        this.part = part;
        this.link = link;
        w = width;
        h = height;
    }

    public static boolean hasContent(Element model) {
        for (var p : children(child(model, "ptLst"))) {
            var picture = child(child(p, "spPr"), "blipFill");
            if (!rel(child(picture, "blip"), "embed").isEmpty()) return true;
            String type = attr(p, "type");
            if (!type.isEmpty() && !"node".equals(type) && !"asst".equals(type)) continue;
            var label = child(p, "t");
            if (label != null && !label.getTextContent().isBlank()) return true;
        }
        return false;
    }

    public Group draw(Element model, Element layout, Element colors, Element quick, Anchor anchor, Insets effect) throws IOException {
        if (w <= 0 || h <= 0) return null;
        var root = new Node(null);
        var byId = new LinkedHashMap<String, Node>();
        String preset = attr(layout, "uniqueId");
        var points = children(child(model, "ptLst"));
        for (var p : points) {
            String id = attr(p, "modelId");
            if (id.isEmpty()) continue;
            switch (attr(p, "type")) {
                case "doc" -> {
                    byId.put(id, root);
                    preset = or(attr(child(p, "prSet"), "loTypeId"), preset);
                }
                case "", "node", "asst" -> byId.put(id, new Node(p));
                default -> { }
            }
        }
        var roles = SmartArtRole.read(model, layout, colors, quick, styles);
        var links = new HashMap<String, SmartArtRole>();
        var arrow = SmartArtRole.NONE;
        for (var p : points) {
            var props = child(p, "prSet");
            String association = attr(props, "presAssocID");
            var role = roles.get(attr(p, "modelId"));
            if (role == null || association.isEmpty()) continue;
            var n = byId.get(association);
            if (n == root) {
                if ("arrow".equals(attr(props, "presName"))) arrow = role;
                var direction = child(child(props, "presLayoutVars"), "dir");
                if (direction != null) reverse = val(direction).equals("rev");
                continue;
            }
            String name = attr(props, "presName"), label = attr(props, "presStyleLbl");
            if (n == null) {
                if (name.equals("parTrans") || name.equals("sibTrans") || label.startsWith("parChTrans")) {
                    // 同一过渡可另带一个隐藏几何的文字层，不能让它覆盖可见连线。
                    var previous = links.get(association);
                    if (previous == null || previous.hidden(reverse)) links.put(association, role);
                }
                continue;
            }
            var picture = child(child(p, "spPr"), "blipFill");
            if (n.picture == null && picture != null) {
                n.picture = picture;
                n.image = role;
            }
            if (name.equals("descendantText") || name.equals("childNode") || name.startsWith("background")
                    || n.panel == SmartArtRole.NONE && (label.startsWith("node") || label.startsWith("fgAcc"))) {
                n.panel = role;
            }
            if (n.text.ink().isEmpty() && !role.ink().isEmpty()) n.text = role;
        }
        // srcOrd 是同一父节点下的序号。只认数据边，避免重复绘制呈现点或过渡点。
        var connections = new ArrayList<>(children(child(model, "cxnLst")));
        connections.sort(Comparator.comparingInt(c -> number(attr(c, "srcOrd"), 0)));
        for (var c : connections) {
            var from = byId.get(attr(c, "srcId"));
            // presAssocID 可同时指向父项和子项的展示层。只有 presOf 指定哪一层承载该数据点的文字。
            if (attr(c, "type").equals("presOf")) {
                var role = roles.get(attr(c, "destId"));
                if (from != null && role != null) from.text = role;
                continue;
            }
            if (!or(attr(c, "type"), "parOf").equals("parOf")) continue;
            var to = byId.get(attr(c, "destId"));
            if (from != null && to != null && to != root && from != to && to.parent == null) {
                from.children.add(to);
                to.parent = from;
                to.parentLink = links.getOrDefault(attr(c, "parTransId"), SmartArtRole.NONE);
                to.siblingLink = links.getOrDefault(attr(c, "sibTransId"), SmartArtRole.NONE);
            }
        }
        for (var n : byId.values()) if (n != root && n.parent == null) root.children.add(n);
        nodes.addAll(root.children);
        for (int i = 0; i < nodes.size(); i++) {
            Node n = nodes.get(i);
            for (Node child : n.children) child.level = n.level + 1;
            nodes.addAll(n.children);
        }
        // 环不可能接到有根树上。损坏的关系仍保留一次原始内容，避免沿环展开。
        for (var n : byId.values()) {
            if (n != root && n.level == 0 && n.parent != null && n.parent != root) {
                n.children.clear();
                n.parent = null;
                root.children.add(n);
                nodes.add(n);
            }
        }
        if (nodes.isEmpty()) return null;
        String kind = preset.substring(preset.lastIndexOf('/') + 1);
        boolean flat = root.children.size() == nodes.size();
        if (flat && kind.startsWith("pyramid")) pyramid();
        else if (flat && kind.equals("equation1")) equation();
        else if (kind.startsWith("radial") && root.children.size() == 1
                && Lists.first(nodes).children.size() == nodes.size() - 1) radial(kind.equals("radial5"));
        else if (kind.equals("hProcess11") && flat) process(arrow);
        else if ((kind.equals("hList2") || kind.equals("vList5")) && nodes.stream().allMatch(n -> n.level <= 1)) {
            if (roles.isEmpty()) list(root.children, kind.equals("hList2"));
            else if (kind.equals("hList2")) columns(root.children);
            else rows(root.children);
        } else if (!flat) hierarchy(root, kind);
        else list(root.children, w > h);
        file.warn("SmartArt 未保存图形布局，已按数据关系近似绘制");
        return new Group(w, h, List.copyOf(parts), anchor, effect);
    }

    private String fill(Node n) {
        return styles.drawingColor(child(child(n.data, "spPr"), "solidFill"), or(n.panel.fill(), styles.accent(0)));
    }

    private void draw(float x, float y, float width, float height, String fill, Edge line, java.awt.Shape outline) {
        var path = new ShapePath(width, height, outline, false, Insets.ZERO, "", List.of());
        parts.add(new Component(x, y, new Shape("custom", width, height, fill, line, null, null,
                null, null, path, NORMAL, Insets.ZERO)));
    }

    private void box(float x, float y, float width, float height, String fill) {
        parts.add(new Component(x, y, new Shape("rect", width, height, fill, NONE, null, null)));
    }

    private Insets preset(Node n, SmartArtRole role, String fallback, String fill, float x, float y,
                          float width, float height, float angle) {
        if (role.hidden(reverse)) return Insets.ZERO;
        var properties = child(n == null ? null : n.data, "spPr");
        var geometry = child(properties, "prstGeom");
        if (geometry == null) geometry = role.preset();
        String type = or(attr(geometry, "prst"), fallback);
        if (!DrawingGeometry.supports(type)) type = DrawingGeometry.supports(fallback) ? fallback : "rect";
        var solid = child(properties, "solidFill");
        float alpha = child(properties, "noFill") == null ? DrawingPaint.opacity(solid, role.alpha()) : 0;
        var paint = new DrawingPaint(alpha, 1, "", List.of(), null, "sng", false, null, null);
        var line = role.edge(styles, properties, 1, "");
        var turn = new Orientation((angle + 360) % 360, false, false);
        float bw = turn.swapped() ? height : width, bh = turn.swapped() ? width : height;
        var adjust = DrawingGeometry.adjustments(geometry);
        if ("roundRect".equals(type)) role.corner(adjust, reverse);
        var path = DrawingGeometry.shape(type, bw, bh, adjust, "");
        path = new ShapePath(bw, bh, path.contours(), path.padding(), paint, path.details());
        var gradient = role.gradient(styles, properties, fill);
        parts.add(new Component(x + (width - bw) / 2, y + (height - bh) / 2,
                new Shape(type, bw, bh, styles.drawingColor(solid, fill), line, null, null,
                        gradient, null, path, turn, Insets.ZERO)));
        var pad = path.padding();
        if (turn.degrees() == 90) return new Insets(pad.left(), pad.top(), pad.right(), pad.bottom());
        if (turn.degrees() == 270) return new Insets(pad.right(), pad.bottom(), pad.left(), pad.top());
        return pad;
    }

    private void picture(Node n, float x, float y, float width, float height, boolean circle) throws IOException {
        picture(n, x, y, width, height, circle, false);
    }

    private void picture(Node n, float x, float y, float width, float height, boolean circle, boolean thumbnail) throws IOException {
        if (n.picture == null) return;
        var blip = child(n.picture, "blip");
        var crop = child(n.picture, "srcRect");
        var fill = child(child(n.picture, "stretch"), "fillRect");
        var media = file.drawingImage(part, blip, crop, fill, null, thumbnail ? 0 : width, thumbnail ? 0 : height);
        if (media != null) {
            // 横向列表的方形图像占位符按中心覆盖，文档明示的裁剪或填充偏移仍优先。
            if (thumbnail && enabled(attr(n.image.shape(reverse), "blipPhldr")) && crop == null
                    && fill != null && !fill.hasAttributes() && media.width() != media.height()) {
                boolean wide = media.width() > media.height();
                float ratio = Math.min(media.width(), media.height()) / (float) Math.max(media.width(), media.height());
                String inset = Integer.toString(Math.min(49999, Math.round(50000 * (1 - ratio))));
                crop = n.picture.getOwnerDocument().createElement("srcRect");
                crop.setAttribute(wide ? "l" : "t", inset);
                crop.setAttribute(wide ? "r" : "b", inset);
                media = file.drawingImage(part, blip, crop, fill, null, 0, 0);
            }
            var edge = thumbnail ? n.image.edge(styles, null, 1, "") : NONE;
            var frame = new PictureFrame(circle, 0, edge, "");
            parts.add(new Component(x, y, new Picture(media, width, height, "", link, Insets.ZERO, null,
                    null, NORMAL, "", null, frame)));
        }
    }

    private void label(Node n, float x, float y, float width, float height, float size, String ink) {
        label(n, x, y, width, height, size, ink, "ctr");
    }

    private void label(Node n, float x, float y, float width, float height, float size, String ink, String align) {
        label(n, x, y, width, height, size, ink, align, "center", 0, false, null);
    }

    private void label(Node n, float x, float y, float width, float height, float size, String ink, String align,
                       String horizontal, float rotation, boolean listItem, Insets card) {
        var body = child(n.data, "t");
        if (body == null || body.getTextContent().isBlank()) return;
        var turn = new Orientation(rotation, false, false);
        float bw = turn.swapped() ? height : width, bh = turn.swapped() ? width : height;
        var ref = child(child(child(n.data, "prSet"), "style"), "fontRef");
        var font = n.text.reference("fontRef");
        String color = styles.drawingColor(ref, or(n.text.ink(), styles.drawingColor(font, ink)));
        if (ref == null) ref = font;
        float preferred = Math.max(.5f, Math.min(size, bh * (turn.swapped() ? .9f : .74f)));
        if (listItem && n.text.bullet(n.level)) body = bullets(body);
        var blocks = DrawingText.read(body, styles, ref, color, preferred, horizontal);
        var padding = Insets.ZERO;
        if (card != null) {
            // 层级卡的文字边距从几何内框算起，明示字号覆盖布局给出的首选字号。
            float em = blocks.isEmpty() || !(Lists.first(blocks) instanceof Paragraph first) ? size : first.base().size();
            float margin = n.text.horizontalMargin() * em;
            if (2 * margin + card.left() + card.right() < bw)
                padding = new Insets(0, margin + card.right(), 0, margin + card.left());
        }
        var text = new TextBox(blocks, padding, align, false, false, 0, false, false, 0, Writing.NORMAL, null);
        parts.add(new Component(x + (width - bw) / 2, y + (height - bh) / 2,
                new Shape("rect", bw, bh, "", NONE, text, null, null, null, null, turn, Insets.ZERO)));
    }

    // 只给没有明示项目符号类型的非空段补默认值，交给 DrawingText 处理字号、颜色和缩进。
    private static Element bullets(Element body) {
        var copy = (Element) body.cloneNode(true);
        for (var p : children(copy)) {
            if (!"p".equals(p.getLocalName()) || p.getTextContent().isBlank()) continue;
            var props = child(p, "pPr");
            if (props == null) {
                props = p.getOwnerDocument().createElementNS(p.getNamespaceURI(), "pPr");
                p.insertBefore(props, p.getFirstChild());
            }
            if (bulletType(props) != null) continue;
            int level = number(attr(props, "lvl"), 0);
            var explicit = bulletType(child(child(copy, "lstStyle"), "lvl" + (level + 1) + "pPr"));
            if (explicit != null) {
                props.appendChild(explicit.cloneNode(true));
                continue;
            }
            var mark = p.getOwnerDocument().createElementNS(p.getNamespaceURI(), "buChar");
            mark.setAttribute("char", "•");
            props.appendChild(mark);
        }
        return copy;
    }

    private static Element bulletType(Element props) {
        for (var e : children(props)) {
            switch (e.getLocalName()) {
                case "buNone", "buChar", "buAutoNum", "buBlip" -> { return e; }
            }
        }
        return null;
    }

    private void pyramid() throws IOException {
        int count = nodes.size();
        float unit = h / (count + .5f);
        for (int i = 0; i < count; i++) {
            var n = nodes.get(i);
            float top = i == 0 ? 0 : (i + .5f) * unit, bottom = (i + 1.5f) * unit;
            float bw = w * bottom / h, bh = bottom - top;
            float x = (w - bw) / 2, inset = bw * bh / (2 * bottom);
            draw(x, top, bw, bh, fill(n), new Edge(Math.min(1, bh / 10), "FFFFFF"),
                    ShapePath.polygon(inset, 0, bw - inset, 0, bw, bh, 0, bh));
            picture(n, x + inset / 2, top, bw - inset, bh, false);
            label(n, x, top, bw, bh, unit * .72f, "000000");
        }
    }

    private void disk(Node n, float cx, float cy, float d, float size, boolean tinted) throws IOException {
        float x = cx - d / 2, y = cy - d / 2;
        String color = or(n.text.fill(), fill(n));
        if (n.picture == null && (!tinted || n.text.point() != null)) {
            preset(n, n.text, "ellipse", color, x, y, d, d, 0);
        } else if (n.picture == null) {
            draw(x, y, d, d, Styles.mix(color, .6), new Edge(.6f, color),
                    new Ellipse2D.Float(0, 0, d, d));
        } else picture(n, x, y, d, d, true);
        label(n, x, y, d, d, size, tinted ? "000000" : "FFFFFF");
    }

    private void equation() throws IOException {
        int count = nodes.size();
        float gap = .58f * (1 + 2 * .14f);
        float d = Math.min(h, w / (count + (count - 1) * gap));
        float step = (1 + gap) * d * (reverse ? -1 : 1);
        float mid = h / 2;
        for (int i = 0; i < count; i++) {
            float x = w / 2 + (i - (count - 1) / 2f) * step;
            var n = nodes.get(i);
            disk(n, x, mid, d, d * .53f, true);
            if (i == 0) continue;
            var link = nodes.get(i - 1).siblingLink;
            float side = d * .58f;
            String color = or(link.fill(), Styles.mix(fill(n), .43));
            preset(null, link, i == count - 1 ? "mathEqual" : "mathPlus", color,
                    x - step / 2 - side / 2, mid - side / 2, side, side, 0);
        }
    }

    private void radial(boolean directed) throws IOException {
        var root = Lists.first(nodes);
        int count = root.children.size();
        float d = Math.min(w, h) / (1 + Math.max(2.4f, count / 2f));
        float radius = (Math.min(w, h) - d) / 2, x = w / 2, y = h / 2;
        double step = 2 * Math.PI / Math.max(1, count) * (reverse ? -1 : 1);
        if (directed && count > 0) {
            // radial5 的外圆直径为中心直径的 1.25 倍，两个圆间距为 0.4 倍。
            // 奇数个外圆的边界不对称，按真实包围盒居中。节点多时也要给相邻外圆留足空间。
            double r = count == 1 ? 1.525 : Math.max(1.525, .625 / Math.sin(Math.PI / count));
            double left = -.5, right = .5, top = -.5, bottom = .5;
            for (int i = 0; i < count; i++) {
                double cx = r * Math.sin(step * i), cy = -r * Math.cos(step * i);
                left = Math.min(left, cx - .625);
                right = Math.max(right, cx + .625);
                top = Math.min(top, cy - .625);
                bottom = Math.max(bottom, cy + .625);
            }
            float unit = (float) Math.min(w / (right - left), h / (bottom - top));
            d = 1.25f * unit;
            radius = (float) r * unit;
            x -= (float) (left + right) * unit / 2;
            y -= (float) (top + bottom) * unit / 2;
        }
        float size = d * (directed ? .27f : .25f);
        disk(root, x, y, d * .8f, size, false);
        for (int i = 0; i < count; i++) {
            var n = root.children.get(i);
            double a = step * i;
            float dx = radius * (float) Math.sin(a), dy = -radius * (float) Math.cos(a);
            if (directed && n.parentLink != SmartArtRole.NONE) {
                float gap = radius - .9f * d, side = Math.min(.32f * d, gap * .8f);
                float offset = (.4f * d + gap / 2) / radius;
                preset(null, n.parentLink, "rightArrow", or(n.parentLink.fill(), fill(n)),
                        x + dx * offset - side / 2, y + dy * offset - side / 2, side, side, (float) Math.toDegrees(a) - 90);
            } else {
                float dot = d * .14f;
                draw(x + dx * .46f - dot / 2, y + dy * .46f - dot / 2, dot, dot,
                        fill(n), NONE, new Ellipse2D.Float(0, 0, dot, dot));
            }
            disk(n, x + dx, y + dy, d, size, false);
        }
    }

    private void process(SmartArtRole arrow) throws IOException {
        // hProcess11 的点列占宽度的 90%，点间空隙为一个标签宽度的 5%。反向时从右边开始。
        // 缩小的文字仍占一个节点的宽度，放大的文字会推开相邻节点。
        var scales = new float[nodes.size()];
        double units = 0;
        for (int i = 0; i < nodes.size(); i++) {
            var props = child(nodes.get(i).text.point(), "prSet");
            float scale = (float) Styles.fraction(attr(props, "custScaleX"), 1);
            scales[i] = scale > 0 && Float.isFinite(scale) ? scale : 1;
            units += Math.max(1, scales[i]);
        }
        float span = w * .9f;
        double step = span / (units + .05 * (nodes.size() - 1)), offset = 0;
        float tip = Math.min(w / 4, h * .2f);
        float mid = h / 2, size = Math.min(14, span / nodes.size() / 6);
        String background = or(arrow.fill(), Styles.mix(fill(Lists.first(nodes)), .72));
        float angle = number(attr(arrow.shape(reverse), "rot"), reverse ? 180 : 0);
        preset(null, arrow, "notchedRightArrow", background, 0, mid - tip, w, 2 * tip, angle);
        for (int i = 0; i < nodes.size(); i++) {
            var n = nodes.get(i);
            double slot = step * Math.max(1, scales[i]);
            float x = (float) (offset + slot / 2);
            offset += slot + .05 * step;
            if (reverse) x = w - x;
            float d = (float) Math.min(slot, h * .1f);
            preset(n, n.panel, "ellipse", fill(n), x - d / 2, mid - d / 2, d, d, 0);
            picture(n, x - d / 2, mid - d / 2, d, d, true);
            boolean above = i % 2 == 0;
            float width = (float) (span * .8 * scales[i] / units);
            label(n, x - width / 2, above ? 0 : h * .62f, width, h * .38f,
                    size, "000000", above ? "b" : "t");
        }
    }

    // hList2。图像压在子列表左上角，父项文字在侧边，反向时交换左右。
    private void columns(List<Node> roots) throws IOException {
        float column = w / (roots.size() + .2f * (roots.size() - 1));
        float image = .33f * Math.min(column, h), strip = image / 2;
        float top = .66f * image, height = h * .78f;
        for (int i = 0; i < roots.size(); i++) {
            var n = roots.get(i);
            float left = (reverse ? roots.size() - i - 1 : i) * 1.2f * column;
            float panel = left + (reverse ? 0 : strip);
            float width = column - strip;
            preset(null, n.panel, "rect", or(n.panel.fill(), styles.accent(0)), panel, top, width, height, 0);
            float y = image * 1.1f, space = top + height - y;
            int turn = number(attr(n.text.shape(reverse), "rot"), reverse ? 90 : 270);
            label(n, left + (reverse ? width : 0), y, strip, space, strip * .86f, "000000", "ctr",
                    reverse ? "left" : "right", turn, false, null);
            items(n, panel, y, width, space, true);
            picture(n, left + (reverse ? column - image : 0), 0, image, image, false, true);
        }
    }

    // 展示节点的相邻偏移使用有符号比例。按该轴的邻接尺寸移动，不能移出整幅图解。
    private static float shifted(SmartArtRole role, String axis, float start, float basis, float limit) {
        double factor = Styles.fraction(attr(child(role.point(), "prSet"), "custLinFactNeighbor" + axis));
        return factor == 0 ? start : (float) Numbers.clamp(start + factor * basis, 0, Math.max(0, limit));
    }

    // vList5。子项共享一块底板。底板的旋转只改变形状和文字可用区域，文字仍水平。
    private void rows(List<Node> roots) throws IOException {
        float row = h / (roots.size() + .05f * (roots.size() - 1));
        float height = row * .8f;
        for (int i = 0; i < roots.size(); i++) {
            var n = roots.get(i);
            float label = n.children.isEmpty() ? w : w * .36f, width = w - label;
            float top = i * 1.05f * row, left = reverse ? width : 0;
            float x = reverse ? 0 : label, y = top + (row - height) / 2;
            var pad = Insets.ZERO;
            if (!n.children.isEmpty()) {
                // 横向相邻的是同一行的另一块，纵向则是相邻行中的同类块。
                x = shifted(n.panel, "X", x, label, w - width);
                y = shifted(n.panel, "Y", y, height, h - height);
                left = shifted(n.text, "X", left, width, w - label);
                top = shifted(n.text, "Y", top, row, h - row);
                var shape = n.panel.shape(reverse);
                float turn = number(attr(shape, "rot"), reverse ? -90 : 90);
                pad = preset(null, n.panel, or(attr(shape, "type"), "round2SameRect"),
                        or(n.panel.fill(), Styles.mix(styles.accent(0), .78)), x, y, width, height, turn);
                if (pad.left() + pad.right() >= width || pad.top() + pad.bottom() >= height) pad = Insets.ZERO;
            }
            preset(n, n.text, "roundRect", or(n.text.fill(), styles.accent(0)), left, top, label, row, 0);
            float image = n.picture == null ? 0 : Math.min(row, label * .4f);
            picture(n, left, top, image, image, false);
            label(n, left + image, top, label - image, row, Math.min(row * .62f, (label - image) / 3.5f), "FFFFFF");
            items(n, x + pad.left(), y + pad.top(), width - pad.left() - pad.right(),
                    height - pad.top() - pad.bottom(), false);
        }
    }

    private void items(Node n, float x, float y, float width, float height, boolean column) throws IOException {
        var items = n.children.stream().filter(item -> {
            var body = child(item.data, "t");
            return item.picture != null || body != null && !body.getTextContent().isBlank();
        }).toList();
        if (items.isEmpty() || width <= 0 || height <= 0) return;
        float slot = height / items.size();
        float size = Math.min(slot * .68f, width / (column ? 4 : 5.5f));
        float margin = size * (column ? .5f : .3f);
        for (var item : items) {
            float side = item.picture == null ? 0 : Math.min(slot, width * .4f);
            picture(item, x, y, side, side, false);
            label(item, x + side + margin, y, width - side - margin, slot, size, column ? "FFFFFF" : "000000",
                    column ? "t" : "ctr", "left", 0, true, null);
            y += slot;
        }
    }

    private void list(List<Node> roots, boolean across) throws IOException {
        float dx = across ? w / roots.size() : w, dy = across ? h : h / roots.size();
        for (int i = 0; i < roots.size(); i++) {
            var n = roots.get(i);
            float x = across ? i * dx : 0, y = across ? 0 : i * dy;
            float bw = dx * (across ? .92f : 1), bh = dy * .91f;
            float image = n.picture == null ? 0 : Math.min(bw, bh) / 3;
            float head = n.children.isEmpty() ? 1 : .36f;
            float a = across ? bw : bw * head, b = across ? bh * head : bh;
            box(x, y, a, b, fill(n));
            picture(n, x, y, image, image, false);
            label(n, x + image, y, a - image, b, Math.min(28, (a - image) / 4), "FFFFFF");
            for (int j = 0; j < n.children.size(); j++) {
                var item = n.children.get(j);
                float cw = across ? bw : bw - a, ch = (across ? bh - b : bh) / n.children.size();
                float left = across ? x : x + a, top = y + (across ? b : 0) + j * ch;
                box(left, top, cw, ch, Styles.mix(fill(item), .78));
                float side = item.picture == null ? 0 : Math.min(ch, cw * .4f);
                picture(item, left, top, side, side, false);
                label(item, left + side, top, cw - side, ch, Math.min(18, cw / 6), "000000");
            }
        }
    }

    // 每一片叶子占一个位置，父框居中覆盖自己的子树。自底向上计数，不递归读取输入图。
    private void hierarchy(Node root, String kind) throws IOException {
        boolean sideways = kind.equals("hierarchy2"), layered = kind.equals("hierarchy1");
        for (var n : Lists.reversed(nodes)) {
            n.span = Math.max(1, n.span);
            if (n.parent != null) n.parent.span += n.span;
        }
        int levels = 1 + nodes.stream().mapToInt(n -> n.level).max().orElse(0);
        int leaves = root.children.stream().mapToInt(n -> n.span).sum();
        float step = (sideways ? w : h) / (levels - .3f), unit = (sideways ? h : w) / (leaves - .25f);
        float bw = sideways ? .7f * step : .75f * unit;
        float bh = sideways ? .75f * unit : .7f * step;
        float startLevel = 0, offsetX = 0, offsetY = 0;
        if (sideways) {
            // hierarchy2 的框宽高比为 2，层间距为框宽的 .4，兄弟间距为框高的 .15。
            bw = Math.min(w / (levels + .4f * (levels - 1)), 2 * h / (leaves + .15f * (leaves - 1)));
            bh = bw / 2;
            step = 1.4f * bw;
            unit = 1.15f * bh;
            startLevel = (w - step * (levels - 1) - bw) / 2;
        } else if (layered) {
            // hierarchy1 的 composite 同时容纳背景框和偏移的文字框。以整个组合计算间距。
            float cell = Math.min(w / (leaves + .1f * (leaves - 1)), h / (.667f * (levels + .25f * (levels - 1))));
            bw = .9f * cell;
            bh = .635f * bw;
            offsetX = .1f * cell;
            offsetY = .095f * cell;
            step = .667f * 1.25f * cell;
            unit = 1.1f * cell;
            startLevel = (h - step * (levels - 1) - bh - offsetY) / 2;
        }
        root.level = -1;
        root.center = (sideways ? h : w) / 2;
        root.span = leaves;
        var order = new ArrayList<Node>();
        order.add(root);
        order.addAll(nodes);
        float line = Math.min(1.5f, Math.min(bw, bh) / 16);
        for (var n : order) {
            float start = n.center - unit * n.span / 2;
            for (var c : n.children) {
                c.center = start + unit * c.span / 2;
                start += unit * c.span;
            }
        }
        if (sideways || layered) {
            for (var n : Lists.reversed(nodes)) {
                if (!n.children.isEmpty()) n.center = (Lists.first(n.children).center + Lists.last(n.children).center) / 2;
                else if (layered && reverse) n.center = w - n.center;
            }
        }
        // 布局完成后再移动单个节点，不重排同级或后代。moveWith 让背板跟随前景文字框。
        for (var n : nodes) {
            float position = startLevel + n.level * step;
            n.x = sideways ? (reverse ? w - position - bw : position) : n.center - (bw + offsetX) / 2;
            n.y = sideways ? n.center - bh / 2 : position;
            String peer = attr(n.panel.definition(), "moveWith");
            if (sideways || layered && !peer.isEmpty() && peer.equals(attr(n.text.definition(), "name"))) {
                n.x = shifted(n.text, "X", n.x, bw, w - bw - offsetX);
                n.y = shifted(n.text, "Y", n.y, bh, h - bh - offsetY);
            }
        }
        // 连接背景中心，整组连线先画，防止线段横穿前景或文字。
        for (var n : nodes) for (var c : n.children) {
            if (c.parentLink.hidden(reverse)) continue;
            java.awt.Shape path;
            if (sideways) {
                path = ShapePath.lines(reverse ? n.x : n.x + bw, n.y + bh / 2,
                        reverse ? c.x + bw : c.x, c.y + bh / 2);
            } else {
                float x = n.x + bw / 2, end = c.x + bw / 2, from = n.y + bh;
                // 双层卡片从子节点往上量半个层间距，间距不包含前景框伸出的部分。
                float middle = layered ? c.y - (step - bh - offsetY) / 2 : (from + c.y) / 2;
                path = ShapePath.lines(x, from, x, middle, end, middle, end, c.y);
            }
            var outline = new ShapePath(w, h, path, true, Insets.ZERO, "", List.of());
            var pen = c.parentLink.edge(styles, null, line, styles.accent(0));
            parts.add(new Component(0, 0, new Shape("custom", w, h, "", pen, null,
                    null, null, null, outline, NORMAL, Insets.ZERO)));
        }
        // 计算位置时按层遍历，输出文字时按数据边依次读完整个分支，保持父项与子项相邻。
        var pending = new ArrayDeque<>(root.children);
        while (!pending.isEmpty()) {
            var n = pending.removeFirst();
            for (var c : Lists.reversed(n.children)) pending.addFirst(c);
            float x = n.x, y = n.y;
            if (sideways || layered) {
                boolean overlay = layered && n.text != SmartArtRole.NONE && n.panel != SmartArtRole.NONE && n.text != n.panel;
                String background = overlay ? or(n.panel.fill(), styles.accent(0)) : fill(n);
                var card = preset(overlay ? null : n, n.panel, "roundRect", background, x, y, bw, bh, 0);
                if (overlay) {
                    x += offsetX;
                    y += offsetY;
                    card = preset(n, n.text, "roundRect", or(n.text.fill(), "FFFFFF"), x, y, bw, bh, 0);
                }
                picture(n, x, y, bw, bh, false);
                float size = Math.min(bw * (layered ? .34f : .375f), bh * .74f);
                label(n, x, y, bw, bh, size, overlay ? "000000" : "FFFFFF", "ctr", "center", 0, false, card);
                continue;
            }
            String color = fill(n);
            var ref = child(child(child(n.data, "prSet"), "style"), "fontRef");
            if ("dk1".equals(val(child(ref, "schemeClr")))) color = Styles.mix(color, .34);
            float r = Math.min(bw, bh) / 5;
            draw(x, y, bw, bh, color, new Edge(line, styles.accent(0)),
                    new java.awt.geom.RoundRectangle2D.Float(0, 0, bw, bh, r, r));
            picture(n, x, y, bw, bh, false);
            label(n, x, y, bw, bh, Math.min(bw * .25f, bh * .6f), "FFFFFF");
        }
    }
}

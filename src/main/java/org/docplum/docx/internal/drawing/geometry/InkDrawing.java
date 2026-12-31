package org.docplum.docx.internal.drawing.geometry;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Model.Component;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.Model.Orientation;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.PictureLayer;
import org.docplum.docx.internal.model.drawing.Anchor;
import org.docplum.docx.internal.model.drawing.PictureFrame;
import org.docplum.docx.internal.ooxml.Drawings;
import org.docplum.docx.internal.ooxml.opc.WordPackage;

import org.w3c.dom.Element;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;

import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** MS-ODRAWXML §2.1.4 的 InkML 笔迹。只有整幅都可还原时，才用它替换兼容图片。 */
public final class InkDrawing {
    private static final String WPI = "http://schemas.microsoft.com/office/word/2010/wordprocessingInk";
    private static final String INK = "http://www.w3.org/2003/InkML";
    private static final Pattern VALUE = Pattern.compile(
            "\\s*+([!'\"]?)\\s*+(-?)\\s*+(\\*|#[0-9A-F]++|(?:[0-9]++(?:\\.[0-9]*+)?|\\.[0-9]++)(?:[eE][+-]?[0-9]++)?)\\s*+");

    private final Map<String, Source> contexts = new HashMap<>();
    private final Map<String, Brush> brushes = new HashMap<>();
    private final List<Figure> strokes = new ArrayList<>();
    private final Rectangle2D bounds = new Rectangle2D.Double();

    public static boolean supports(Element choice) {
        var drawing = child(choice, "drawing");
        var frame = child(drawing, "anchor");
        if (frame == null) frame = child(drawing, "inline");
        var data = child(child(frame, "graphic"), "graphicData");
        return inkPart(data, child(data, "contentPart"));
    }

    // wpi 标识 graphicData 的格式。contentPart 本身位于 w14 命名空间。
    private static boolean inkPart(Element data, Element content) {
        return WPI.equals(attr(data, "uri")) && content != null && W14.equals(content.getNamespaceURI())
                && "contentPart".equals(content.getLocalName()) && !rel(content, "id").isBlank();
    }

    public static Drawing read(WordPackage file, String part, Element frame, Element content, float width,
                               float height, String link, Anchor anchor) throws IOException {
        var data = child(child(frame, "graphic"), "graphicData");
        if (!inkPart(data, content) || !(width > 0 && height > 0)) return null;
        var transform = child(content, "xfrm");
        if (number(attr(transform, "rot"), 0) != 0 || enabled(attr(transform, "flipH"))
                || enabled(attr(transform, "flipV"))) return null;
        String path = file.related(part, rel(content, "id"), "customXml");
        if (path == null || !file.hasPart(path)) return null;
        Element root;
        try {
            root = file.xml(path);
        } catch (IOException ex) {
            if (ex.getCause() instanceof SAXException) return null;
            throw ex;
        }
        if (!INK.equals(root.getNamespaceURI()) || !"ink".equals(root.getLocalName())) return null;
        var meta = child(frame, "docPr");
        String click = rel(find(meta, "hlinkClick"), "id");
        if (!click.isEmpty()) link = file.hyperlink(part, click);
        try {
            var ink = new InkDrawing();
            ink.decode(root);
            return ink.drawing(width, height, anchor, Drawings.effects(frame), link,
                    or(attr(meta, "descr"), attr(meta, "title")));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private void decode(Element root) {
        for (var item : children(root)) {
            if (!"definitions".equals(item.getLocalName()) || !INK.equals(item.getNamespaceURI())) continue;
            for (var def : children(item)) {
                if (!INK.equals(def.getNamespaceURI())) continue;
                String id = "#" + def.getAttributeNS(XMLConstants.XML_NS_URI, "id");
                switch (def.getLocalName()) {
                    case "context" -> require(id.length() > 1 && contexts.put(id, source(def)) == null);
                    case "brush" -> require(id.length() > 1 && brushes.put(id, brush(def)) == null);
                }
            }
        }
        // traceGroup 仅决定顺序和分组。不要遍历 annotationXML 中可能嵌套的识别结果。
        var pending = new ArrayDeque<>(children(root));
        while (!pending.isEmpty()) {
            var item = pending.removeFirst();
            require(INK.equals(item.getNamespaceURI()));
            switch (item.getLocalName()) {
                case "traceGroup" -> {
                    for (var nested : Lists.reversed(children(item))) pending.addFirst(nested);
                }
                case "trace" -> trace(item);
                case "definitions", "annotation", "annotationXML" -> { }
                default -> throw new IllegalArgumentException();
            }
        }
        require(!strokes.isEmpty());
    }

    private record Source(int count, int x, int y, double dx, double dy, int pressure, int maximum) {}

    private static Source source(Element context) {
        var source = child(context, "inkSource");
        var channels = children(child(source, "traceFormat"));
        var names = new HashSet<String>();
        int x = -1, y = -1;
        int pressure = -1, maximum = 0;
        for (int i = 0; i < channels.size(); i++) {
            var channel = channels.get(i);
            require(INK.equals(channel.getNamespaceURI()) && "channel".equals(channel.getLocalName()));
            String name = attr(channel, "name");
            require(names.add(name));
            switch (name) {
                case "X" -> x = i;
                case "Y" -> y = i;
                case "F" -> {
                    pressure = i;
                    if ("integer".equals(attr(channel, "type")) && "dev".equals(attr(channel, "units"))
                            && "0".equals(or(attr(channel, "min"), "0"))) {
                        maximum = number(attr(channel, "max"), 0);
                    }
                }
                case "T", "Z", "SN", "OTx", "OTy", "OA", "OE", "OR", "RP", "RR", "RY", "TW", "TH", "TC" -> { }
                default -> throw new IllegalArgumentException();
            }
        }
        require(x >= 0 && y >= 0);
        return new Source(channels.size(), x, y, scale(source, channels.get(x)), scale(source, channels.get(y)),
                pressure, maximum);
    }

    private static double scale(Element source, Element channel) {
        for (var property : children(child(source, "channelProperties"))) {
            if (!"resolution".equals(attr(property, "name"))
                    || !attr(channel, "name").equals(attr(property, "channel"))) continue;
            String units = attr(property, "units");
            require(units.isEmpty() || units.startsWith("1/"));
            String unit = units.isEmpty() ? attr(channel, "units") : units.substring(2);
            double step = points(unit) / Double.parseDouble(attr(property, "value"));
            require(step > 0 && Double.isFinite(step));
            return step;
        }
        // Office 的设备默认分辨率不固定，不能据外接框猜比例。
        throw new IllegalArgumentException();
    }

    private static double points(String unit) {
        return switch (unit) {
            case "cm" -> 72 / 2.54;
            case "mm" -> 72 / 25.4;
            case "in" -> 72;
            case "pt" -> 1;
            default -> throw new IllegalArgumentException();
        };
    }

    private record Brush(float width, String color, float opacity, boolean ignorePressure) {}

    private static Brush brush(Element brush) {
        double width = 0, height = 0;
        String color = "000000";
        int transparency = 0;
        boolean ignorePressure = false;
        for (var property : children(brush)) {
            require(INK.equals(property.getNamespaceURI()) && "brushProperty".equals(property.getLocalName()));
            String value = attr(property, "value");
            switch (attr(property, "name")) {
                case "width" -> width = Double.parseDouble(value) * points(attr(property, "units"));
                case "height" -> height = Double.parseDouble(value) * points(attr(property, "units"));
                case "color" -> {
                    require(value.matches("#[0-9a-fA-F]{6}"));
                    color = value.substring(1);
                }
                case "transparency" -> transparency = Integer.parseInt(value);
                case "ignorePressure" -> ignorePressure = enabled(value);
                case "tip" -> require("ellipse".equals(value));
                case "rasterOp" -> require("copyPen".equals(value));
                case "fitToCurve" -> require("false".equals(value) || "0".equals(value));
                case "inkEffects" -> require("none".equals(value));
                case "antiAliased" -> { }
                default -> throw new IllegalArgumentException();
            }
        }
        require(transparency >= 0 && transparency <= 255 && Float.isFinite((float) width)
                && (float) width > 0 && (float) width == (float) height);
        return new Brush((float) width, color, 1 - transparency / 255f, ignorePressure);
    }

    // InkML §3.2.1。模式逐通道延续，每条笔迹重新开始。* 重用该通道上一次的编码值。
    private static final class Channel {
        char mode;
        double value, velocity, position;

        void next(String prefix, String sign, String token) {
            char next = prefix.isEmpty() ? (mode == 0 ? '!' : mode) : prefix.charAt(0);
            require(next == '!' || next == '\'' && mode != 0 || next == '"' && (mode == '\'' || mode == '"'));
            if ("*".equals(token)) {
                require(mode != 0 && prefix.isEmpty() && sign.isEmpty());
            } else {
                value = token.startsWith("#") ? Long.parseLong(token, 1, token.length(), 16) : Double.parseDouble(token);
                if (!sign.isEmpty()) value = -value;
            }
            mode = next;
            if (mode == '!') position = value;
            else {
                velocity = mode == '\'' ? value : velocity + value;
                position += velocity;
            }
            require(Double.isFinite(position));
        }
    }

    private void trace(Element trace) {
        var source = contexts.get(attr(trace, "contextRef"));
        var brush = brushes.get(attr(trace, "brushRef"));
        require(source != null && brush != null);
        boolean pressure = source.pressure >= 0 && !brush.ignorePressure;
        if (pressure) require(source.maximum > 0);
        require(children(trace).isEmpty() && "penDown".equals(or(attr(trace, "type"), "penDown")));
        String data = trace.getTextContent();
        var numbers = VALUE.matcher(data);
        var channels = new Channel[source.count];
        var path = new Path2D.Double();
        int offset = 0;
        boolean first = true;
        while (true) {
            for (int i = 0; i < channels.length; i++) {
                // 值可紧贴，如 12-7。每个通道都要消耗一个完整值，不能跳过损坏的点。
                require(numbers.region(offset, data.length()).lookingAt());
                if (channels[i] == null) channels[i] = new Channel();
                channels[i].next(numbers.group(1), numbers.group(2), numbers.group(3));
                offset = numbers.end();
            }
            double x = channels[source.x].position * source.dx;
            double y = channels[source.y].position * source.dy;
            require(Double.isFinite(x) && Double.isFinite(y));
            if (first) path.moveTo(x, y);
            else path.lineTo(x, y);
            first = false;
            if (offset == data.length()) break;
            require(data.charAt(offset++) == ',');
            // InkML 允许最后一个点带尾逗号。
            while (offset < data.length() && Character.isWhitespace(data.charAt(offset))) offset++;
            if (offset == data.length()) break;
            require(!pressure); // 多点笔迹的笔宽沿轨迹变化，仍整幅回退到兼容图片。
        }
        double width = brush.width;
        if (pressure) {
            // 单点压印一次。沿用 WPF StrokeNodeIterator 的归一化笔压，保持笔尖中心不变。
            double force = channels[source.pressure].position;
            require(force >= 0 && force <= source.maximum && force == Math.rint(force));
            width *= .25 + 1.5 * force / source.maximum;
        }
        var box = path.getBounds2D();
        double radius = width / 2;
        var outer = new Rectangle2D.Double(box.getX() - radius, box.getY() - radius,
                box.getWidth() + width, box.getHeight() + width);
        if (strokes.isEmpty()) bounds.setRect(outer);
        else bounds.add(outer);
        if (box.getWidth() == 0 && box.getHeight() == 0) {
            var dot = new Ellipse2D.Double(outer.x, outer.y, outer.width, outer.height);
            strokes.add(new Figure(dot, brush.color, "", 0, brush.opacity));
        } else {
            strokes.add(new Figure(path, "", brush.color, brush.width, brush.opacity));
        }
    }

    private Drawing drawing(float width, float height, Anchor anchor, Insets effect, String link, String alt) {
        // wp:extent 限定的是笔画中心轨迹。外层按原锚点排版，内部矢量视口须容纳两端的半个笔宽。
        double left = Math.floor(bounds.getMinX()), top = Math.floor(bounds.getMinY());
        double w = Math.ceil(bounds.getMaxX()) - left, h = Math.ceil(bounds.getMaxY()) - top;
        // 保留既有的千分之一单位坐标范围，越界的笔迹使用备用图。
        double limit = Integer.MAX_VALUE / 1000d;
        require(Math.abs(left) < limit && Math.abs(top) < limit && w > 0 && h > 0 && w < limit && h < limit);
        var move = AffineTransform.getTranslateInstance(-left, -top);
        var layers = new ArrayList<PictureLayer>();
        for (var s : strokes) {
            layers.add(new Figure(move.createTransformedShape(s.path()), s.fill(), s.stroke(), s.weight(), s.opacity()));
        }
        var media = Media.vector((int) w, (int) h, layers);
        var picture = new Picture(media, (float) w, (float) h, alt, link, Insets.ZERO, null, null,
                new Orientation(0, false, false), "", null, new PictureFrame(false, 0, new Edge(0, "000000"), ""));
        return new Group(width, height, List.of(new Component((float) left, (float) top, picture)), anchor, effect);
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException();
    }
}

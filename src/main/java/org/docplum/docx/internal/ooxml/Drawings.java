package org.docplum.docx.internal.ooxml;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.chart.ChartData;
import org.docplum.docx.internal.drawing.effects.DrawingBlur;
import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.drawing.effects.Shape3D;
import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.drawing.effects.TextWarp;
import org.docplum.docx.internal.drawing.geometry.Connectors;
import org.docplum.docx.internal.drawing.geometry.InkDrawing;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.drawing.geometry.VmlGeometry;
import org.docplum.docx.internal.drawing.image.PictureEffects;
import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.docplum.docx.internal.drawing.image.PictureTile;
import org.docplum.docx.internal.drawing.image.VmlPictureFill;
import org.docplum.docx.internal.drawing.smartart.SmartArt;
import org.docplum.docx.internal.drawing.svg.SvgPicture;
import org.docplum.docx.internal.layout.table.BorderRules;
import org.docplum.docx.internal.model.Model.Component;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Group;
import org.docplum.docx.internal.model.Model.HorizontalRule;
import org.docplum.docx.internal.model.Model.Insets;
import org.docplum.docx.internal.model.Model.Media;
import org.docplum.docx.internal.model.Model.Orientation;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.Model.WordArt;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.drawing.Anchor;
import org.docplum.docx.internal.model.drawing.Anchor.Axis;
import org.docplum.docx.internal.model.drawing.Anchor.DrawingOrder;
import org.docplum.docx.internal.model.drawing.Anchor.Wrap;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.model.drawing.PictureFrame;
import org.docplum.docx.internal.model.drawing.PictureFrame.PictureSides;
import org.docplum.docx.internal.model.drawing.TextBox;
import org.docplum.docx.internal.model.drawing.TextBox.TextColumns;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.text.ParagraphStyle.CharGrid;
import org.docplum.docx.internal.model.text.RunFonts;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Capitals;
import org.docplum.docx.internal.model.text.TextStyle.Decoration;
import org.docplum.docx.internal.ooxml.opc.WordPackage;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;

import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.ooxml.DrawingProperties.emu;
import static org.docplum.docx.internal.ooxml.DrawingProperties.matrixTurn;
import static org.docplum.docx.internal.ooxml.DrawingProperties.orientation;
import static org.docplum.docx.internal.ooxml.DrawingProperties.shadow;
import static org.docplum.docx.internal.ooxml.VmlProperties.*;
import static org.docplum.docx.internal.ooxml.Xml.*;

public final class Drawings {
    Paper paper;
    boolean verticalBody;
    private final WordPackage file;
    private final Styles styles;
    private final String part;
    private final WordReader.ReadBlocks text;
    private final Map<String, String> diagramColors;
    private Map<String, Element> vmlTypes;
    private final Map<Long, Element> levels = new HashMap<>();
    private final DrawingOrder.Scope orderScope = new DrawingOrder.Scope();

    Drawings(WordPackage file, Styles styles, String part, WordReader.ReadBlocks text) {
        this(file, styles, part, text, Map.of());
    }

    private Drawings(WordPackage file, Styles styles, String part, WordReader.ReadBlocks text,
                     Map<String, String> colors) {
        this.diagramColors = colors;
        this.file = file;
        this.styles = styles;
        this.part = part;
        this.text = text;
    }

    static boolean supportsShape(Element root) {
        return find(root, "wgp") != null || find(root, "wpc") != null
                || ShapePath.supports(attr(find(root, "prstGeom"), "prst"))
                || ShapePath.custom(find(root, "custGeom"), 1, 1) != null
                || Shape3D.fallback(root, 1, 1) != null;
    }

    private static List<Drawing> layer(Drawing drawing) {
        return drawing == null ? List.of() : List.of(drawing);
    }

    // 每个直接子图元独立占位。组合图和文本框内部的图层由其宿主读取，不能拆到外层或充当其预览。
    private List<Drawing> legacyLayers(Element pict, String link) throws IOException {
        var result = new ArrayList<Drawing>();
        for (var item : WordReader.content(pict)) {
            if (!"urn:schemas-microsoft-com:vml".equals(item.getNamespaceURI())
                    || "shapetype".equals(item.getLocalName()) || "hidden".equalsIgnoreCase(legacy(item, "visibility"))) continue;
            Drawing drawing;
            if ("line".equals(item.getLocalName())) {
                drawing = legacyLine(item);
            } else if (legacyImage(item)) {
                drawing = object(item, null, 0, 0, link, null);
            } else {
                drawing = legacyGraphic(item, legacyDimension(item, true), legacyDimension(item, false),
                        legacyAnchor(item), link);
                if (drawing == null && child(child(item, "textbox"), "txbxContent") != null) drawing = legacyBox(item);
            }
            if (drawing != null) result.add(inlineLegacy(drawing));
        }
        return result;
    }

    List<Drawing> read(Element drawing, String link, AlternateContent alternatives) throws IOException {
        if ("pict".equals(drawing.getLocalName())) return legacyLayers(drawing, link);
        if ("object".equals(drawing.getLocalName())) {
            var ole = child(drawing, "OLEObject");
            var shape = child(drawing, "shape");
            if ("Embed".equalsIgnoreCase(attr(ole, "Type")) && !"Icon".equalsIgnoreCase(attr(ole, "DrawAspect"))
                    && List.of("Excel.Chart.12", "Excel.Sheet.12").contains(attr(ole, "ProgID"))
                    && (attr(ole, "ShapeID").isEmpty() || attr(ole, "ShapeID").equals(attr(shape, "id")))) {
                return layer(excelObject(drawing, shape, ole, link));
            }
        }
        var frame = DrawingProperties.frame(drawing);
        Anchor anchor = null;
        if (frame != null && "anchor".equals(frame.getLocalName())) {
            var pos = anchor(frame);
            if (child(frame, "wrapNone") != null || pos.behind() || pos.wrap() != null) anchor = pos;
            else file.warn("带文字环绕的浮动对象已按行内对象排版");
        }
        var node = DrawingProperties.graphic(frame);
        if (node == null) node = drawing;
        var extent = child(frame, "extent");
        if (extent == null) extent = child(transform(node), "ext");
        float relativeWidth = relativeDimension(frame, true), relativeHeight = relativeDimension(frame, false);
        float width = relativeWidth > 0 ? relativeWidth : emu(extent, "cx");
        float height = relativeHeight > 0 ? relativeHeight : emu(extent, "cy");
        boolean textBox = child(node, "txbx") != null;
        // 图片在确定旋转是否换轴后再解析段落对齐。其余对象在这里采用同一效果外框。
        if (anchor != null && (textBox || !node.getLocalName().equals("pic") && alignedToText(anchor.y()))) {
            var extra = effects(frame);
            if (textBox && relativeWidth > 0) {
                // 竖排文本框保留保存的列宽。百分比高度仍决定每列可容纳的文字长度。
                if (writing(child(node, "bodyPr")).vertical() && emu(extent, "cx") > 0) width = emu(extent, "cx");
                else width = Math.max(1, width - extra.left() - extra.right());
            }
            if (textBox && relativeHeight > 0) height = Math.max(1, height - extra.top() - extra.bottom());
            var x = textBox ? anchor.x().withInsets(extra.left(), extra.right(), relativeWidth > 0) : anchor.x();
            anchor = anchor.withAxes(x, verticalAxis(anchor.y(), extra, relativeHeight > 0, 0));
        }
        boolean chart = "chart".equals(node.getLocalName());
        if (chart || "contentPart".equals(node.getLocalName())) {
            Drawing primary = chart ? ChartData.read(file, styles, part, node, width, height, anchor, effects(frame),
                    link, this::chartPicture) : InkDrawing.read(file, part, frame, node, width, height, link, anchor);
            if (primary != null) return List.of(primary);
            var preview = alternatives.preview(drawing);
            if (preview != null) return read(preview, link, alternatives);
            if (!chart) {
                file.warn("无法还原绘图内容部件，且未找到兼容图片");
                return List.of();
            }
            file.warn("图表类型暂不支持或缺少缓存数据");
            if (width > 0 && height > 0 && attr(child(frame, "docPr"), "descr").isBlank()
                    && attr(child(frame, "docPr"), "title").isBlank()) {
                return layer(new Shape("rect", width, height, "", new Edge(0, "000000"), null, anchor));
            }
            return List.of();
        }
        if ("relIds".equals(node.getLocalName()) && !rel(node, "dm").isEmpty()) {
            try {
                return layer(diagram(node, width, height, link, anchor, effects(frame)));
            } catch (IOException ex) {
                if (children(AlternateContent.diagramFallback(drawing)).isEmpty()) throw ex;
                file.warn("SmartArt 数据不可读，改用兼容内容");
                return List.of();
            }
        }
        return layer(object(node, frame, width, height, link, anchor));
    }

    private Drawing excelObject(Element node, Element shape, Element ole, String link) throws IOException {
        Drawing fallback = null;
        if (child(shape, "imagedata") != null) {
            try {
                fallback = object(node, null, 0, 0, link, null);
                if (fallback instanceof Picture) return fallback;
            } catch (IOException invalid) {
                file.warn("嵌入工作簿的预览图不可用");
            }
        }
        float width = legacySize(shape, "width", twips(attr(node, "dxaOrig"), 0) / 20f);
        float height = legacySize(shape, "height", twips(attr(node, "dyaOrig"), 0) / 20f);
        if (width > 0 && height > 0) {
            var chart = ChartData.embedded(file, styles, part, rel(ole, "id"), width, height, legacyAnchor(shape), link);
            if (chart != null) return chart;
        }
        if (fallback == null) file.warn("嵌入工作簿没有可用预览或无法唯一确定图表");
        return fallback;
    }

    // wp14 给出的百分比相对本节版心或纸张，零表示仍使用缓存尺寸。
    private float relativeDimension(Element frame, boolean horizontal) {
        var rel = child(frame, horizontal ? "sizeRelH" : "sizeRelV");
        var value = child(rel, horizontal ? "pctWidth" : "pctHeight");
        if (value == null) return 0;
        float fraction = number(value.getTextContent().strip(), 0) / 100000f;
        return relativeSize(attr(rel, "relativeFrom"), horizontal, fraction);
    }

    private float relativeSize(String from, boolean horizontal, float fraction) {
        if (paper == null || !(fraction > 0)) return 0;
        float base = switch (from) {
            case "page" -> horizontal ? paper.width() : paper.height();
            case "margin" -> horizontal ? paper.textWidth() : paper.textHeight();
            case "leftMargin" -> paper.left();
            case "rightMargin" -> paper.right();
            case "topMargin" -> paper.top();
            case "bottomMargin" -> paper.bottom();
            default -> 0;
        };
        return base > 0 ? base * fraction : 0;
    }

    // 模型和缓存布局在宿主部件上解析，形状与模型底图各用所在部件的图片关系。
    private Drawing diagram(Element refs, float width, float height, String link, Anchor anchor,
                            Insets effect) throws IOException {
        String path = file.related(part, rel(refs, "dm"), "diagramData");
        if (path != null) {
            var model = file.xml(path);
            var ext = find(model, "dataModelExt");
            String layout = file.related(part, attr(ext, "relId"), "diagramDrawing");
            var tree = child(diagramPart(layout, "已保存绘图"), "spTree");
            // 只有组头的缓存无法显示节点。空占位图仍保留原组和占位尺寸。
            boolean headerOnly = tree != null && children(tree).stream().allMatch(e ->
                    "nvGrpSpPr".equals(e.getLocalName()) || "grpSpPr".equals(e.getLocalName()));
            if (headerOnly && SmartArt.hasContent(model)) tree = null;
            String palette = file.related(part, rel(refs, "cs"), "diagramColors");
            var colors = diagramPart(palette, "配色");
            var definition = tree == null || colors != null
                    ? diagramPart(file.related(part, rel(refs, "lo"), "diagramLayout"), "布局定义") : null;
            Drawing art;
            if (tree != null) {
                var inks = colors == null ? Map.<String, String>of() : DrawingText.colors(model, colors, definition, styles);
                art = new Drawings(file, styles, layout, text, inks).group(tree, null, width, height, link, anchor,
                        effect, orientation(child(tree, "grpSpPr")));
            } else {
                art = new SmartArt(file, styles, path, link, width, height)
                        .draw(model, definition, colors,
                                diagramPart(file.related(part, rel(refs, "qs"), "diagramQuickStyle"), "快速样式"), anchor, effect);
            }
            var background = diagramBackground(model, path, width, height, link);
            if (background != null) {
                var layer = new Component(0, 0, background);
                if (art instanceof Group group) {
                    var items = new ArrayList<>(group.children());
                    items.add(0, layer);
                    return group.withChildren(List.copyOf(items));
                }
                // 图解可只有底图。若实际节点无法恢复，仍让外层选择兼容分支。
                if (art == null && !SmartArt.hasContent(model)) {
                    return new Group(width, height, List.of(layer), anchor, effect);
                }
            }
            if (art != null) return art;
        }
        file.warn("SmartArt 缺少已保存的绘图布局");
        return null;
    }

    // dgm:bg 的图片关系属于数据模型，与正文和缓存绘图中的同名关系互不相干。
    private Picture diagramBackground(Element model, String owner, float width, float height, String link) {
        var bg = child(model, "bg");
        if (child(child(bg, "blipFill"), "blip") == null || width <= 0 || height <= 0) return null;
        try {
            var image = new Drawings(file, styles, owner, text).object(bg, null, width, height, link, null);
            return image instanceof Picture picture ? picture : null;
        } catch (IOException malformed) {
            file.warn("SmartArt 背景图片不可读，已保留其余图解内容");
            return null;
        }
    }

    // 数据节点仍可用时，缺失的缓存、配色或布局不能让整份文档打不开。
    private Element diagramPart(String path, String name) {
        if (path == null) return null;
        try {
            return file.xml(path);
        } catch (IOException ex) {
            file.warn("SmartArt " + name + "不可读，已使用其余图解数据");
            return null;
        }
    }

    private static Element transform(Element node) {
        var group = child(node, "grpSpPr");
        return child(group == null ? child(node, "spPr") : group, "xfrm");
    }

    private Drawing object(Element node, Element frame, float width, float height, String link, Anchor anchor)
            throws IOException {
        return object(node, frame, width, height, link, anchor, new Orientation(0, false, false));
    }

    private Drawing object(Element node, Element frame, float width, float height, String link, Anchor anchor,
                           Orientation parent) throws IOException {
        if (child(node, "grpSpPr") != null || "wpc".equals(node.getLocalName())) {
            var turn = parent.child(orientation(child(node, "grpSpPr")));
            return group(node, frame, width, height, target(node, frame, link).link(), anchor, effects(frame), turn);
        }
        var properties = child(node, "spPr");
        var imageFill = child(node, "blipFill");
        if (imageFill == null) imageFill = child(properties, "blipFill");
        var blip = child(imageFill, "blip");
        var vml = frame == null && properties == null ? find(node, "imagedata") : null;
        if (vml == null && (blip == null || imageFill.getParentNode() == properties)) {
            var box = child(child(node, "txbx"), "txbxContent");
            var body = child(node, "txBody");
            var textShape = child(node, "txSp");
            if (body == null && find(textShape, "t") != null) body = child(textShape, "txBody");
            if (properties != null && (box != null || body != null || blip == null && supportsShape(properties))) {
                return shape(node, properties, box, body, width, height, anchor, frame, parent.child(orientation(properties)), link);
            }
        }
        if (blip == null && vml == null) {
            if (find(node, "txbxContent") != null) return inlineLegacy(legacyBox(node));
            if (child(node, "line") != null) {
                var line = legacyLine(child(node, "line"));
                if (line != null) return inlineLegacy(line);
            }
            file.warn(find(node, "chart") == null
                    ? "未支持的绘图对象，仅保留原有替代文字" : "图表缺少可用的预览图");
            return null;
        }
        String id = blip == null ? rel(vml, "id") : rel(blip, "embed");
        if (vml != null && width <= 0 && height <= 0) {
            var owner = (Element) vml.getParentNode();
            width = legacySize(owner, "width");
            height = legacySize(owner, "height");
            anchor = legacyAnchor(owner);
        }
        Media media = blip == null ? file.image(part, id, vml, null, PictureRegion.legacyTone(vml))
                : pictureMedia(part, imageFill, "", width, height);
        if (media == null) {
            // 已内嵌但无法解码的图仍有版面尺寸，不能让同一行后续图片上移覆盖正文。
            var meta = child(frame, "docPr");
            if (width > 0 && height > 0 && attr(meta, "descr").isBlank() && attr(meta, "title").isBlank()
                    && (file.related(part, id, "image") != null || !SvgPicture.reference(blip).isEmpty())) {
                return new Shape("rect", width, height, "", new Edge(0, "000000"), null, anchor);
            }
            return null;
        }
        if (width <= 0) width = height > 0 ? height * media.width() / media.height() : media.width() * .75f;
        if (height <= 0) height = width * media.height() / media.width();
        media = PictureTile.apply(media, child(imageFill, "tile"), width, height, file::warn);
        var target = target(node, frame, link);
        var insets = effects(frame);
        // extLst 中的 hiddenEffects 只供编辑时恢复，图片只应用当前生效的效果。
        var active = child(properties, "effectLst");
        if (active == null) active = child(properties, "effectDag");
        var shadow = shadow(styles, find(active, "outerShdw"));
        var orientation = blip == null ? legacyOrientation((Element) vml.getParentNode()) : orientation(properties);
        var turn = parent.child(orientation);
        var border = pictureFrame(node, properties, vml, blip, frame, turn);
        boolean swap = border.swapped(orientation);
        if (anchor != null && frame != null) {
            // 浮图的 posOffset 指向未旋转图框的左上角。换轴只改变占位，不能移动图心。
            float half = swap ? (width - height) / 2 : 0;
            var x = centeredOffset(anchor.x(), half);
            var y = alignedToText(anchor.y()) ? verticalAxis(anchor.y(), insets, false, half)
                    : centeredOffset(anchor.y(), -half);
            anchor = anchor.withAxes(x, y)
                    .withContourTransform(orientation, swap);
        }
        if (swap) {
            float previous = width;
            width = height;
            height = previous;
        }
        var picture = new Picture(media, width, height, target.alt(), target.link(),
                insets, shadow, anchor, turn, styles.drawingColor(child(properties, "solidFill"), ""),
                DrawingProperties.gradient(styles.drawingTheme(), properties, "", child(properties, "gradFill"), turn, true), border);
        if (properties != null && imageFill != null && imageFill.getParentNode() == properties) {
            return Shape3D.surface(properties, picture);
        }
        return "pic".equals(node.getLocalName()) && child(node, "blipFill") != null
                ? PictureEffects.apply(picture, styles, properties, file::warn) : picture;
    }

    private record Target(String alt, String link) {}

    // 外框和图元自己的非可视属性优先于外围 w:hyperlink。不能把框内文字或子图元的链接提给外框。
    private Target target(Element node, Element frame, String inherited) throws IOException {
        var outer = child(frame, "docPr");
        var inner = DrawingProperties.nonVisual(node);
        // 有 wp 外框时只用外框说明。内部兼容图片说明可能保存本地路径等元数据。
        var description = frame == null ? inner : outer;
        String alt = or(attr(description, "descr"), attr(description, "title"));
        String click = or(rel(child(outer, "hlinkClick"), "id"), rel(child(inner, "hlinkClick"), "id"));
        return new Target(alt, click.isEmpty() ? inherited : file.hyperlink(part, click));
    }

    private static boolean alignedToText(Axis axis) {
        return !axis.align().isEmpty() && (axis.relative().equals("paragraph") || axis.relative().equals("line"));
    }

    // Word 的段落对齐只有一个基准点。居中和底端也以原外框贴段首，再绕中心转动。
    private static Axis verticalAxis(Axis axis, Insets insets, boolean relativeSize, float half) {
        if (axis.relative().equals("paragraph") && !axis.align().isEmpty()) {
            return new Axis("paragraph", "top", 0, insets.top() - (axis.align().equals("top") ? 0 : half));
        }
        return axis.withInsets(insets.top(), insets.bottom(), relativeSize);
    }

    private static Axis centeredOffset(Axis axis, float delta) {
        return delta != 0 && axis.align().isEmpty() ? new Axis(axis.relative(), "", axis.offset() + delta) : axis;
    }

    public static Insets effects(Element frame) {
        var e = child(frame, "effectExtent");
        return new Insets(emu(e, "t"), emu(e, "r"), emu(e, "b"), emu(e, "l"));
    }

    // chOff 与 chExt 定义子坐标系。外层框只给出位置和缩放，本身不能代替子图形绘制。
    private Drawing group(Element node, Element host, float width, float height, String link, Anchor anchor,
                          Insets effect, Orientation groupTurn) throws IOException {
        var matrix = transform(node);
        var origin = child(matrix, "chOff");
        var size = child(matrix, "chExt");
        boolean locked = "lockedCanvas".equals(node.getLocalName());
        // 只有直接挂在 wp 外框上的普通组才旋转环绕轮廓。锁定画布和图解缓存的组变换均在外框之内完成。
        if (host != null && !locked && anchor != null) anchor = anchor.withContourTransform(groupTurn, false);
        // 锁定画布的外层 wp:extent 是最终显示尺寸，内部旋转仍在画布原坐标中完成。
        var frame = child(matrix, "ext");
        float cw = locked && emu(frame, "cx") > 0 ? emu(frame, "cx") : width;
        float ch = locked && emu(frame, "cy") > 0 ? emu(frame, "cy") : height;
        float sx = emu(size, "cx") > 0 ? cw / emu(size, "cx") : 1;
        float sy = emu(size, "cy") > 0 ? ch / emu(size, "cy") : 1;
        var components = new ArrayList<Component>();
        // 画布使用相对于左上角的 EMU 坐标，没有组变换。底色和边框分别在 bg 和 whole。
        if ("wpc".equals(node.getLocalName())) {
            var background = child(node, "bg");
            var solid = child(background, "solidFill");
            var fill = styles.drawingColor(solid, "");
            var gradient = gradient(background);
            var edge = outline(child(node, "whole"), null);
            if (!fill.isEmpty() || gradient != null || edge.width() > 0) {
                var effects = child(background, "effectLst");
                // bg 的模糊不能影响 whole 里的画布边框。
                boolean separateLine = edge.width() > 0 && !fill.isEmpty() && child(effects, "blur") != null;
                var plate = new Shape("rect", width, height, fill, separateLine ? new Edge(0, "000000") : edge,
                        null, null, gradient, null, null, new Orientation(0, false, false), Insets.ZERO);
                components.add(new Component(0, 0, fill.isEmpty() ? plate : DrawingBlur.apply(plate, effects)));
                if (separateLine) {
                    components.add(new Component(0, 0, new Shape("rect", width, height, "", edge, null, null)));
                }
            }
        }
        for (var item : WordReader.content(node)) {
            var placement = transform(item);
            if (placement == null || DrawingProperties.hidden(item)) continue;
            var offset = child(placement, "off");
            var extent = child(placement, "ext");
            float x = (emu(offset, "x") - emu(origin, "x")) * sx;
            float y = (emu(offset, "y") - emu(origin, "y")) * sy;
            float w = emu(extent, "cx") * sx, h = emu(extent, "cy") * sy;
            // 组的非等比缩放作用于旋转后的外接轴。中心仍按原坐标映射，局部旋转决定长宽所用的比例。
            if (sx != sy && matrixTurn(placement).swapped()) {
                float turnedWidth = emu(extent, "cx") * sy, turnedHeight = emu(extent, "cy") * sx;
                x += (w - turnedWidth) / 2;
                y += (h - turnedHeight) / 2;
                w = turnedWidth;
                h = turnedHeight;
            }
            var drawing = object(item, null, w, h, link, null, groupTurn);
            if (drawing == null) continue;
            // 先从子坐标系映射至组框，再绕组中心变换子框中心。图形自身绕子框中心变换。
            if (groupTurn.flipH()) x = cw - x - w;
            if (groupTurn.flipV()) y = ch - y - h;
            if (groupTurn.degrees() != 0) {
                double r = Math.toRadians(groupTurn.degrees());
                float dx = x + (w - cw) / 2, dy = y + (h - ch) / 2;
                x = (cw - w) / 2 + (float) (dx * Math.cos(r) - dy * Math.sin(r));
                y = (ch - h) / 2 + (float) (dx * Math.sin(r) + dy * Math.cos(r));
            }
            components.add(new Component(x, y, drawing));
        }
        var group = DrawingBlur.apply(new Group(width, height, List.copyOf(components), anchor, effect),
                child(child(node, "grpSpPr"), "effectLst"));
        if (locked && group instanceof Group canvas && width > 0 && height > 0) {
            // Word 按所有叶图形的实际外接框缩放锁定画布。保存的组框可为空、过大或裁掉旋转的角。
            var bounds = canvasBounds(canvas.children());
            if (bounds != null && !bounds.isEmpty()) {
                var items = canvas.children().stream().map(c ->
                        new Component(c.x() - bounds.x, c.y() - bounds.y, c.drawing())).toList();
                return new Group(width, height, items, anchor, effect, width / bounds.width, height / bounds.height);
            }
        }
        return group;
    }

    private static Rectangle2D.Float canvasBounds(List<Component> components) {
        Rectangle2D.Float bounds = null;
        for (var item : components) {
            var d = item.drawing();
            Rectangle2D.Float box;
            if (d instanceof Group g) {
                box = canvasBounds(g.children());
                if (box == null) continue;
                box.x = item.x() + box.x * g.scaleX();
                box.y = item.y() + box.y * g.scaleY();
                box.width *= g.scaleX();
                box.height *= g.scaleY();
            } else {
                float angle = d instanceof Shape s ? s.orientation().degrees()
                        : d instanceof Picture pic ? pic.orientation().degrees()
                        : d instanceof WordArt art ? art.rotation() : 0;
                // 直角旋转的线段可能只有一个有效维度，不能把 cos(π/2) 的残差当成缩放依据。
                double r = Math.toRadians(angle);
                double cos = Math.abs(angle % 180) == 90 ? 0 : Math.abs(Math.cos(r));
                double sin = angle % 180 == 0 ? 0 : Math.abs(Math.sin(r));
                float w = (float) (d.width() * cos + d.height() * sin);
                float h = (float) (d.width() * sin + d.height() * cos);
                box = new Rectangle2D.Float(item.x() + (d.width() - w) / 2, item.y() + (d.height() - h) / 2, w, h);
            }
            if (bounds == null) bounds = box;
            else bounds.add(box);
        }
        return bounds;
    }

    private Edge outline(Element props, Element style) {
        var line = child(props, "ln");
        var stroke = child(style, "lnRef");
        float pen = styles.themeLineWidth(stroke);
        if (line != null) {
            if (child(line, "noFill") != null) pen = 0;
            else if (!attr(line, "w").isEmpty()) pen = Math.max(0, emu(line, "w"));
            else if (pen == 0) pen = .75f;
        }
        // lnRef 的颜色替换主题线中的 phClr，再应用该线自己的变换。直接格式覆盖主题。
        String placeholder = styles.drawingColor(stroke, "000000");
        String base = styles.drawingColor(child(styles.themeLine(stroke), "solidFill"), placeholder);
        String color = styles.drawingColor(child(line, "solidFill"), base);
        var stops = child(child(line, "gradFill"), "gsLst");
        if (stops != null) color = styles.drawingColor(child(stops, "gs"), color);
        return new Edge(pen, color);
    }

    private DrawingPaint paint(Element props, Element style, float alpha, CellFill fillTile,
                               Orientation turn, boolean picture) {
        var line = child(props, "ln");
        var reference = child(style, "lnRef");
        var theme = styles.themeLine(reference);
        var brush = directFill(line);
        if (brush == null) brush = directFill(theme);
        var dash = child(line, "prstDash");
        var custom = child(line, "custDash");
        if (dash == null && custom == null) {
            dash = child(theme, "prstDash");
            custom = child(theme, "custDash");
        }
        float opacity = DrawingPaint.opacity(reference, 1);
        Gradient stroke = null;
        if (brush != null && "gradFill".equals(brush.getLocalName())) {
            var stops = child(brush, "gsLst");
            var first = child(stops, "gs");
            opacity = DrawingPaint.opacity(first, opacity);
            stroke = DrawingProperties.gradient(styles.drawingTheme(), props,
                    styles.drawingColor(reference, "000000"), brush, turn, picture);
        } else opacity = DrawingPaint.opacity(brush, opacity);
        String compound = or(attr(line, "cmpd"), attr(theme, "cmpd"));
        compound = switch (compound) {
            case "dbl", "thickThin", "thinThick", "tri" -> compound;
            default -> "sng";
        };
        boolean inset = "in".equals(or(attr(line, "algn"), attr(theme, "algn")));
        var strokeTile = DrawingPaint.tile(brush, reference, styles);
        // 点阵内部的前、背景分别携带透明度，不能再给整个图层乘一次占位色透明度。
        return new DrawingPaint(fillTile == null ? alpha : 1, strokeTile == null ? opacity : 1,
                val(dash), DrawingPaint.lengths(custom), stroke, compound, inset, fillTile, strokeTile);
    }

    private PictureFrame pictureFrame(Element node, Element props, Element vml, Element blip,
                                      Element frame, Orientation orientation) {
        var preset = child(props, "prstGeom");
        String geometry = attr(preset, "prst");
        float rounding = 0;
        if (geometry.equals("roundRect")) {
            rounding = 1f / 6;
            for (var guide : children(child(preset, "avLst"))) {
                String formula = attr(guide, "fmla");
                if (attr(guide, "name").equals("adj") && formula.startsWith("val ")) {
                    rounding = Numbers.clamp(number(formula.substring(4).strip(), 16667) / 100000f, 0, .5f);
                }
            }
        }
        var line = child(props, "ln");
        Edge edge;
        PictureSides sides = null;
        if (vml != null) {
            var owner = (Element) vml.getParentNode();
            var stroke = or(attr(owner, "stroked"), attr(child(owner, "stroke"), "on"));
            edge = stroke.equals("t") || enabled(stroke) ? legacyEdge(owner) : new Edge(0, "");
            // Word 旧式图片的四边框可独立于 VML 形状描边，即使 t75 默认关闭描边。
            var type = legacyType(owner);
            var top = imageSide(owner, type, "bordertop", edge);
            var right = imageSide(owner, type, "borderright", edge);
            var bottom = imageSide(owner, type, "borderbottom", edge);
            var left = imageSide(owner, type, "borderleft", edge);
            if (top.kind().equals("single") && top.equals(right) && top.equals(bottom) && top.equals(left)) {
                edge = top;
            } else if (top.width() + right.width() + bottom.width() + left.width() > 0) {
                sides = new PictureSides(top, right, bottom, left);
                edge = new Edge(0, "");
            } else edge = new Edge(0, "");
        } else if ("pic".equals(node.getLocalName())) {
            // 普通图片的空 a:ln、线宽和虚线类型本身不产生描边。图片填充的形状仍可继承主题线条。
            edge = directFill(line) == null ? new Edge(0, "") : outline(props, null);
        } else {
            edge = outline(props, child(node, "style"));
        }
        boolean centered = vml == null && !"pic".equals(node.getLocalName());
        var paint = paint(props, centered ? child(node, "style") : null,
                DrawingPaint.imageOpacity(blip), null, orientation, true);
        if (vml == null && !centered && edge.width() > 0 && paint.plain() && geometry.equals("rect")) {
            var camera = child(child(props, "scene3d"), "camera");
            var relief = child(props, "sp3d");
            if ("orthographicFront".equals(attr(camera, "prst")) && child(camera, "rot") == null
                    && child(relief, "bevelT") != null && emu(relief, "extrusionH") == 0) {
                // Word 的正视倒角沿边界居中。只画外半框，避免内半框遮住标尺等图像内容。
                edge = new Edge(edge.width() / 2, edge.color());
            }
        }
        boolean clipAtLine = frame != null && frame.getLocalName().equals("inline") && orientation.degrees() % 180 != 0;
        return new PictureFrame(geometry.equals("ellipse"), rounding, edge, paint, centered,
                frame == null ? blip != null : styles.originalDrawingAxes(), clipAtLine, sides);
    }

    private static Edge imageSide(Element owner, Element type, String name, Edge fallback) {
        var side = child(owner, name);
        if (side == null) side = child(type, name);
        if (side == null || !"urn:schemas-microsoft-com:office:word".equals(side.getNamespaceURI())) return fallback;
        String kind = attr(side, "type");
        if (kind.isEmpty()) return fallback;
        String office = "urn:schemas-microsoft-com:office:office";
        String key = name + "color";
        String paint = owner.getAttributeNS(office, key);
        if (paint.isEmpty() && type != null) paint = type.getAttributeNS(office, key);
        String color = paint.isEmpty() || "this".equals(paint) ? legacyEdge(owner, type).color() : legacyColor(paint);
        return BorderRules.vml(kind, number(attr(side, "width"), 0) / 8f, color);
    }

    private static Writing writing(Element body) {
        return switch (attr(body, "vert")) {
            case "vert" -> Writing.of("tbRl");
            case "vert270" -> Writing.of("btLr");
            case "eaVert" -> Writing.of("tbRlV");
            default -> Writing.NORMAL;
        };
    }

    // WPS 自定义几何的文字区和外形分开。仅当两端明确收成同一点时，保留形状，
    // 不再用外框尺寸排版文字。单轴收窄、缺省矩形和图解文字保留。
    private static boolean collapsedTextRect(Element props) {
        var rect = child(child(props, "custGeom"), "rect");
        if (rect == null) return false;
        String left = attr(rect, "l"), top = attr(rect, "t");
        return !left.isBlank() && left.equals(attr(rect, "r"))
                && !top.isBlank() && top.equals(attr(rect, "b"));
    }

    private Drawing shape(Element node, Element props, Element box, Element drawingText, float width, float height,
                          Anchor anchor, Element frame, Orientation orientation, String link) throws IOException {
        if (anchor != null) anchor = anchor.withContourTransform(orientation, false);
        float savedHeight = emu(child(frame, "extent"), "cy");
        var line = child(props, "ln");
        var style = child(node, "style");
        var background = child(style, "fillRef");
        int index = number(attr(background, "idx"), 0);
        String placeholder = index <= 0 || index == 1000 ? "" : styles.drawingColor(background, "");
        // 形状本身的填充（包括显式无填充）覆盖主题；phClr 由引用处提供。
        var direct = directFill(props);
        var fillSpec = direct == null ? styles.themeFill(index) : direct;
        var tile = DrawingPaint.tile(fillSpec, background, styles);
        String fill = fillSpec == null ? placeholder : switch (fillSpec.getLocalName()) {
            case "noFill", "blipFill" -> "";
            case "pattFill" -> tile == null ? placeholder : tile.foreground();
            case "solidFill" -> styles.drawingColor(fillSpec, placeholder);
            default -> placeholder;
        };
        var gradient = fillSpec != null && fillSpec.getLocalName().equals("gradFill")
                ? DrawingProperties.gradient(styles.drawingTheme(), props, placeholder, fillSpec, orientation, false) : null;
        var directEffects = child(props, "effectLst");
        var effects = directEffects;
        if (effects == null) effects = child(props, "effectDag");
        if (effects == null) effects = styles.themeEffect(child(style, "effectRef"));
        var preset = child(props, "prstGeom");
        String geometry = or(attr(preset, "prst"), "rect");
        var pen = outline(props, style);
        float alpha = DrawingPaint.opacity(fillSpec, DrawingPaint.opacity(background, 1));
        var path = ShapePath.read(props, width, height, pen, orientation,
                paint(props, style, alpha, tile, orientation, false));
        if (path == null && !ShapePath.supports(geometry)) path = Shape3D.fallback(props, width, height);
        TextBox content = null;
        boolean hasText = box == null ? drawingText != null : !collapsedTextRect(props);
        if (hasText) {
            var body = child(box == null ? drawingText : node, "bodyPr");
            var pad = new Insets(inset(body, "tIns", 3.6f), inset(body, "rIns", 7.2f),
                    inset(body, "bIns", 3.6f), inset(body, "lIns", 7.2f));
            var position = box == null ? child(node, "txXfrm") : null;
            if (position == null && box == null) position = child(child(node, "txSp"), "xfrm");
            if (position != null) pad = drawingInsets(node, position, width, height, pad);
            else if (path != null) pad = pad.plus(path.padding());
            var blocks = box == null
                    ? DrawingText.read(drawingText, styles, child(style, "fontRef"), diagramColors.get(attr(node, "modelId")))
                    : List.copyOf(text.read(box));
            // 无填充的框线仍可指定线宽，Word 把一半线宽留在文字内边距中。
            boolean hiddenLine = child(line, "noFill") != null;
            float inset = hiddenLine ? (float) Math.floor(emu(line, "w") * 10) / 20 : 0;
            if (inset > 0) pad = new Insets(pad.top() + inset, pad.right() + inset,
                    pad.bottom() + inset, pad.left() + inset);
            // 透明无边框文本框的紧密环绕受原有文字区限制。wp14 百分比和自动适应只改变外框。
            float limit = -1;
            if (hiddenLine && child(props, "noFill") != null && anchor != null && anchor.wrap() != null
                    && !anchor.wrap().polygon().isEmpty() && savedHeight > 0) {
                limit = Math.max(0, savedHeight - pad.top() - pad.bottom());
            }
            // 锁定画布的 txSp 使用组内给定的文字矩形，不能再按普通 Word 文本框的行高重设外框。
            boolean autoFit = child(body, "spAutoFit") != null && (box != null || child(node, "txSp") == null);
            boolean upright = enabled(attr(body, "upright"));
            float rotation = number(attr(body, "rot"), 0) / 60000f % 360;
            // SmartArt 的 txXfrm 给出相对形状的文字转角。反向旋转可抵消外框转角，
            // 例如 270° 的横框配 vert 时，文字按窄边换行，字形保持正立。
            if (!upright && position != null && "txXfrm".equals(position.getLocalName())) {
                float turn = orientation.child(matrixTurn(position)).degrees();
                rotation += turn > 180 ? turn - 360 : turn;
            }
            boolean noWrap = "none".equals(attr(body, "wrap"));
            var direction = writing(body);
            var warp = TextWarp.read(body);
            var columns = TextColumns.SINGLE;
            int count = number(attr(body, "numCol"), 1);
            if (drawingText != null && count > 1 && count <= 16 && !autoFit && !noWrap
                    && !direction.vertical() && rotation == 0 && warp == null) {
                var requested = new TextColumns(count, Math.max(0, emu(body, "spcCol")), enabled(attr(body, "rtlCol")),
                        child(body, "normAutofit") != null);
                if (requested.width(width - pad.left() - pad.right()) >= 1) columns = requested;
            }
            content = new TextBox(blocks, pad, attr(body, "anchor"), autoFit, noWrap, limit, position != null,
                    upright, rotation, direction, warp, columns, false, "overflow".equals(attr(body, "vertOverflow")));
        }
        boolean pictureBox = child(fillSpec, "blip") != null;
        var shade = shadow(styles, find(effects, "outerShdw"), pictureBox ? null : orientation);
        // 只取平面矢量形状明示的发光。框内文字和图片有独立的效果，暂不叠加软边。
        var halo = pictureBox || child(props, "sp3d") != null || child(directEffects, "softEdge") != null
                ? null : child(directEffects, "glow");
        float radius = emu(halo, "rad");
        float opacity = DrawingPaint.opacity(halo, 1);
        var glow = radius > 0 && opacity > 0
                ? new TextEffects.Glow(styles.drawingColor(halo, "000000"), radius, opacity) : null;
        var target = target(node, frame, link);
        var shape = new Shape(geometry, width, height, fill, pen, content, anchor,
                gradient, shade, path, orientation, effects(frame), glow, target.alt(), target.link());
        if (pictureBox) {
            // 填充的关系号属于定义所在部件。正文或页眉中同号图片不是主题图的后备。
            String owner = direct == null ? file.related(file.related("", "officeDocument"), "theme") : part;
            if (owner != null) return pictureShape(node, props, frame, fillSpec, shape, owner, placeholder);
        }
        if (child(props, "sp3d") != null) return Shape3D.project(props, shape, styles);
        if (child(props, "scene3d") != null) shape = Shape3D.surface(props, shape);
        return DrawingBlur.apply(shape, effects);
    }

    private PictureRegion.Tone tone(Element blip, String placeholder) {
        var duo = duotone(child(blip, "duotone"), placeholder);
        boolean gray = child(blip, "grayscl") != null;
        // 只合成验证过的两种不同效果。更长的序列或不认识的滤镜仍按原来的双色、灰度优先级降级。
        var fallback = duo != null ? duo : gray ? PictureRegion.Tone.GRAY : null;
        PictureRegion.Tone first = null, second = null;
        String kind = "";
        for (var effect : children(blip)) {
            String name = effect.getLocalName();
            if ("alphaModFix".equals(name) || "extLst".equals(name)) continue;
            var tone = colorEffect(effect, duo);
            if (tone == null) return fallback;
            if (tone instanceof PictureRegion.Lum l && l.gain() == 1 && l.midpoint() == 127.5) continue;
            if (first == null) {
                first = tone;
                kind = name;
            } else if (second == null && !kind.equals(name)) second = tone;
            else return fallback;
        }
        return second == null ? first : PictureRegion.Pair.of(first, second);
    }

    private PictureRegion.Tone duotone(Element duo, String placeholder) {
        if (duo == null) return null;
        var colors = children(duo);
        if (colors.size() != 2) return null;
        String dark = styles.drawingValue(colors.get(0), placeholder);
        String light = styles.drawingValue(colors.get(1), placeholder);
        if (dark.isEmpty() || light.isEmpty()) return null;
        return new PictureRegion.Duotone(Integer.parseInt(dark, 16), Integer.parseInt(light, 16));
    }

    private PictureRegion.Tone colorEffect(Element effect, PictureRegion.Tone duo) {
        switch (effect.getLocalName()) {
            case "duotone" -> { return duo; }
            case "grayscl" -> { return PictureRegion.Tone.GRAY; }
            case "lum" -> {
                double bright = Styles.fraction(attr(effect, "bright"));
                double contrast = Styles.fraction(attr(effect, "contrast"));
                if (Math.abs(bright) > 1 || Math.abs(contrast) > 1) return null;
                return PictureRegion.Lum.of(bright, contrast);
            }
            case "biLevel" -> {
                double threshold = Styles.fraction(attr(effect, "thresh"), -1);
                if (threshold < 0 || threshold > 1) return null;
                return new PictureRegion.BiLevel((int) Math.round(255 * threshold));
            }
            case "clrChange" -> {
                var from = child(effect, "clrFrom");
                var to = child(effect, "clrTo");
                String a = styles.drawingColor(from, ""), b = styles.drawingColor(to, "");
                if (a.isEmpty() || b.isEmpty()) return null;
                int source = Math.round(255 * DrawingPaint.opacity(from, 1)) << 24 | Integer.parseInt(a, 16);
                int target = Math.round(255 * DrawingPaint.opacity(to, 1)) << 24 | Integer.parseInt(b, 16);
                return new PictureRegion.Change(source, target, enabled(or(attr(effect, "useA"), "1")));
            }
            default -> { return null; }
        }
    }

    private Media pictureMedia(String owner, Element fill, String placeholder, float w, float h) throws IOException {
        var blip = child(fill, "blip");
        return file.drawingImage(owner, blip, child(fill, "srcRect"), child(child(fill, "stretch"), "fillRect"),
                tone(blip, placeholder), w, h);
    }

    private Media chartPicture(String owner, Element fill) {
        try {
            var media = pictureMedia(owner, fill, "", 0, 0);
            if (media == null || media.layers() == null) return media;
            file.warn("图表数据点暂不支持矢量图元填充，已保留系列配色");
        } catch (IOException malformed) {
            file.warn("图表数据点图片不可读，已保留系列配色");
        }
        return null;
    }

    // 图片作为形状的背景。锚点和环绕只属于外框，前景保留文字、轮廓和描边内边距。
    private Drawing pictureShape(Element node, Element props, Element frame, Element fill, Shape shape,
                                 String owner, String placeholder)
            throws IOException {
        var blip = child(fill, "blip");
        var image = pictureMedia(owner, fill, placeholder, shape.width(), shape.height());
        if (image == null) return shape;
        float w = shape.width(), h = shape.height();
        image = PictureTile.apply(image, child(fill, "tile"), w, h, file::warn);
        var turn = shape.orientation();
        var style = pictureFrame(node, props, null, blip, frame, turn);
        var background = new PictureFrame(style.ellipse(), style.rounding(), new Edge(0, ""),
                style.paint(), false, true, false);
        var picture = new Picture(image, w, h, shape.alt(), "", Insets.ZERO, shape.shadow(), null,
                turn, "", null, background);
        var foreground = new Shape(shape.geometry(), w, h, "", shape.border(), shape.text(),
                null, null, null, shape.path(), turn, Insets.ZERO, null, shape.alt(), shape.link());
        var decorated = PictureEffects.apply(picture, styles, props, file::warn);
        return new Group(w, h, List.of(new Component(0, 0, decorated), new Component(0, 0, foreground)),
                shape.anchor(), shape.effect());
    }

    // SmartArt 的 txXfrm 与形状 xfrm 使用同一个组坐标系，文字框通常小于图形外接矩形。
    private static Insets drawingInsets(Element node, Element text, float width, float height, Insets insets) {
        var outer = transform(node);
        float w = emu(child(outer, "ext"), "cx"), h = emu(child(outer, "ext"), "cy");
        float tw = emu(child(text, "ext"), "cx"), th = emu(child(text, "ext"), "cy");
        if (w <= 0 || h <= 0 || tw <= 0 || th <= 0) return insets;
        float dx = emu(child(text, "off"), "x") - emu(child(outer, "off"), "x");
        float dy = emu(child(text, "off"), "y") - emu(child(outer, "off"), "y");
        return new Insets(insets.top() + dy * height / h, insets.right() + (w - tw - dx) * width / w,
                insets.bottom() + (h - th - dy) * height / h, insets.left() + dx * width / w);
    }

    private static Element directFill(Element props) {
        for (var e : children(props)) {
            switch (e.getLocalName()) {
                case "solidFill", "noFill", "gradFill", "pattFill", "blipFill", "grpFill" -> { return e; }
            }
        }
        return null;
    }

    private Gradient gradient(Element props) {
        return DrawingProperties.gradient(styles, props, "");
    }

    // VML 没有 wp:effectExtent。行内图形的描边以轮廓为中心，外半边也要占据行高和字宽。
    // 只为行内最外层保留这一空间，定位图形和组内坐标不动。
    private static Drawing inlineLegacy(Drawing drawing) {
        if (drawing == null || drawing.anchor() != null) return drawing;
        var effect = legacyOverhang(drawing);
        if (effect.equals(Insets.ZERO)) return drawing;
        if (drawing instanceof Shape s) {
            return new Shape(s.geometry(), s.width(), s.height(), s.fill(), s.border(), s.text(), null,
                    s.gradient(), s.shadow(), s.path(), s.orientation(), effect, s.glow(), s.alt(), s.link());
        }
        if (drawing instanceof Group g) {
            return new Group(g.width(), g.height(), g.children(), null, effect, g.scaleX(), g.scaleY());
        }
        return drawing;
    }

    private static Insets legacyOverhang(Drawing drawing) {
        if (drawing instanceof Shape s && s.strokeOutline() && s.orientation().degrees() == 0) {
            float x = s.border().width() / 2, y = x;
            // 直线的平端不沿切向延长。
            if (s.geometry().equals("line")) {
                double length = Math.hypot(s.width(), s.height());
                if (length == 0) return Insets.ZERO;
                x *= (float) (s.height() / length);
                y *= (float) (s.width() / length);
            }
            return new Insets(y, x, y, x);
        }
        if (!(drawing instanceof Group g)) return Insets.ZERO;
        float left = 0, top = 0, right = 0, bottom = 0;
        for (var item : g.children()) {
            var child = item.drawing();
            var e = legacyOverhang(child);
            if (e.equals(Insets.ZERO)) continue;
            left = Math.max(left, e.left() - item.x());
            top = Math.max(top, e.top() - item.y());
            right = Math.max(right, item.x() + child.width() + e.right() - g.width());
            bottom = Math.max(bottom, item.y() + child.height() + e.bottom() - g.height());
        }
        return new Insets(top, right, bottom, left);
    }

    // v:group 下的图片、线段和路径共享一个锚点。遍历后代找第一张 imagedata 会丢掉其余图层。
    private Drawing legacyGraphic(Element owner, float width, float height, Anchor anchor, String link)
            throws IOException {
        var drawing = legacyObject(owner, width, height, anchor, link);
        return drawing instanceof Shape shape && !link.isEmpty() ? shape.target(attr(owner, "alt"), link) : drawing;
    }

    private Drawing legacyObject(Element owner, float width, float height, Anchor anchor, String link)
            throws IOException {
        String type = owner.getLocalName();
        if (!Float.isFinite(width) || !Float.isFinite(height) || width < 0 || height < 0) return null;
        // Word 也以 v:shape 的预设直线表示箭头。横线和竖线只有一个非零尺寸。
        if (type.equals("shape") && legacyKind(owner, null).equals("32")
                && (width > 0 || height > 0) && !legacyImage(owner)
                && child(child(owner, "textbox"), "txbxContent") == null) {
            return legacySegment(owner, width, height, anchor);
        }
        // 纯水平或垂直线段也可能由一个或多个零高度或零宽度的 VML 组合包裹。
        if (width == 0 || height == 0) {
            if (width == height) return null;
            if (type.equals("shape") && !legacyImage(owner) && child(owner, "textbox") == null
                    && child(owner, "textpath") == null) {
                var path = VmlGeometry.path(owner, width, height);
                if (path == null) return null;
                return legacyShape(owner, null, "line", width, height, legacyEdge(owner), null, anchor, path);
            }
            if (!type.equals("group")) return null;
        }
        if (legacyImage(owner)) return object(owner, null, width, height, link, null);
        if (type.equals("group")) {
            var space = VmlGeometry.read(owner, width, height);
            if (space == null) return null;
            var children = new ArrayList<Component>();
            boolean canvasBackground = "canvas".equals(attr(owner, "editas"));
            for (var item : children(owner)) {
                if ("hidden".equalsIgnoreCase(legacy(item, "visibility"))) continue;
                switch (item.getLocalName()) {
                    case "line" -> {
                        canvasBackground = false;
                        var from = space.point(attr(item, "from"));
                        var to = space.point(attr(item, "to"));
                        if (from == null || to == null) continue;
                        var line = legacySegment(item, to.x() - from.x(), to.y() - from.y(), null);
                        children.add(new Component(Math.min(from.x(), to.x()), Math.min(from.y(), to.y()), line));
                    }
                    case "group", "rect", "roundrect", "oval", "shape" -> {
                        // Word 将旧画布开头的空矩形或椭圆用作整幅背景，文字和图片仍按组坐标定位。
                        if (canvasBackground) {
                            canvasBackground = false;
                            String name = item.getLocalName();
                            if ((name.equals("rect") || name.equals("oval") || name.equals("roundrect"))
                                    && child(item, "textbox") == null && !legacyImage(item)
                                    && child(item, "textpath") == null) {
                                children.add(new Component(0, 0, legacyRect(item, width, height, null, null)));
                                continue;
                            }
                        }
                        float x = space.x(VmlGeometry.coordinate(legacy(item, "left")));
                        float y = space.y(VmlGeometry.coordinate(legacy(item, "top")));
                        if (!Float.isFinite(x) || !Float.isFinite(y)) continue;
                        float w = VmlGeometry.coordinate(legacy(item, "width")) * space.sx();
                        float h = VmlGeometry.coordinate(legacy(item, "height")) * space.sy();
                        var child = legacyGraphic(item, w, h, null, link);
                        if (child != null) children.add(new Component(x, y, child));
                        else file.warn("组合图中有未支持的 VML 形状");
                    }
                }
            }
            return children.isEmpty() ? null : new Group(width, height, List.copyOf(children), anchor, Insets.ZERO);
        }
        if (child(child(owner, "textbox"), "txbxContent") != null) return legacyBox(owner, width, height, anchor);
        var letters = child(owner, "textpath");
        // v:path 可与预设艺术字同时存在，仅有子路径并不取消 textpath。
        if (letters != null && attr(owner, "path").isBlank()) {
            String kind = legacyKind(owner, legacyType(owner));
            if (kind.equals("136") || kind.equals("144") || kind.equals("163")) {
                return wordArt(owner, letters, width, height, anchor, kind, link);
            }
        }
        var shape = legacyPreset(owner, width, height, anchor, null);
        if (shape == null) {
            // 部分 Word 画布用带显式描边的空图片框作为外边框。
            var stroke = attr(owner, "stroked");
            if (type.equals("rect") || attr(owner, "type").equals("#_x0000_t75")
                    && (stroke.equals("t") || enabled(stroke))) {
                shape = legacyRect(owner, width, height, null, anchor);
            } else {
                var template = legacyType(owner);
                var path = VmlGeometry.path(owner, template, width, height);
                var edge = legacyEdge(owner, template);
                if (path == null) {
                    // 未填充也没有描边的行内框只需保留尺寸。组合内用同一空图元撑开画布。
                    if (type.equals("shape") && anchor == null && letters == null
                            && edge.width() == 0 && legacyFill(owner, template).isEmpty())
                        return new Group(width, height, List.of(), null, Insets.ZERO);
                    return null;
                }
                shape = legacyShape(owner, template, "custom", width, height, edge, null, anchor, path);
            }
        }
        return VmlPictureFill.apply(owner, shape, file, part, link);
    }

    private Shape legacyRect(Element owner, float width, float height, TextBox box, Anchor anchor) {
        return legacyShape(owner, null, "rect", width, height, legacyEdge(owner), box, anchor, null);
    }

    private Shape legacyShape(Element owner, Element type, String geometry, float width, float height,
                              Edge edge, TextBox box, Anchor anchor, ShapePath path) {
        String fill = "line".equals(geometry) ? "" : legacyFill(owner, type);
        var stroke = child(owner, "stroke");
        var base = child(type, "stroke");
        var pattern = attr(stroke, "dashstyle").isEmpty() ? base : stroke;
        String dash = legacyDash(pattern);
        var custom = dash.isEmpty() ? legacyLengths(attr(pattern, "dashstyle")) : List.<Float>of();
        String compound = switch (or(attr(stroke, "linestyle"), attr(base, "linestyle"))) {
            case "thinThin" -> "dbl";
            case "thinThick" -> "thinThick";
            case "thickThin" -> "thickThin";
            case "thickBetweenThin" -> "tri";
            default -> "sng";
        };
        var background = legacyTile(child(owner, "fill"), child(type, "fill"), "type", fill);
        var outline = edge.width() > 0 ? legacyTile(stroke, base, "filltype", edge.color()) : null;
        boolean round = !custom.isEmpty() && compound.equals("sng")
                && "round".equalsIgnoreCase(or(attr(stroke, "endcap"), attr(base, "endcap")));
        var paint = new DrawingPaint(VmlGeometry.opacity(child(owner, "fill"), child(type, "fill")),
                VmlGeometry.opacity(stroke, base), dash, custom, null, compound, false, background, outline, round);
        // 纯色矩形保留原绘制路径。虚线、复合线或点阵需按实际轮廓绘制。
        if (!paint.plain() && path == null) {
            path = new ShapePath(width, height, new Rectangle2D.Float(0, 0, width, height),
                    false, Insets.ZERO, "", List.of());
        }
        if (path != null && !paint.equals(path.paint())) {
            path = new ShapePath(width, height, path.contours(), path.padding(), paint, path.details());
        }
        if (box != null) {
            var padding = VmlGeometry.textInsets(owner, type, width, height, legacy(owner, "flip"),
                    path == null ? Insets.ZERO : path.padding());
            box = box.inset(padding);
        }
        var gradient = legacyGradient(owner, type, fill, width, height);
        // Word 先转再镜像。VML 轮廓在局部坐标已镜像，单轴反射要反转剩余的旋转方向。
        var turn = legacyOrientation(owner);
        if (turn.flipH() != turn.flipV() && turn.degrees() != 0) {
            turn = new Orientation(360 - turn.degrees(), turn.flipH(), turn.flipV());
        }
        return new Shape(geometry, width, height, fill, edge, box, anchor, gradient,
                legacyShadow(owner, type), path, turn, Insets.ZERO);
    }

    private CellFill legacyTile(Element spec, Element base, String key, String primary) {
        if (primary.isEmpty() || !"pattern".equals(or(attr(spec, key), attr(base, key)))) return null;
        String id = or(rel(spec, "id"), rel(base, "id"));
        if (!id.isEmpty()) {
            try {
                Long mask = file.patternMask(part, id);
                if (mask != null) {
                    String secondary = or(attr(spec, "color2"), or(attr(base, "color2"), "white"));
                    return new CellFill(legacyColor(secondary), primary, mask);
                }
            } catch (IOException | IllegalArgumentException ignored) {
                // 图案是可选的绘制属性，损坏的贴图不能让其余文字和图形丢失。
            }
        }
        file.warn("未读取或不支持的 VML 图案，已保留主色");
        return null;
    }

    private Drawing wordArt(Element shape, Element path, float width, float height, Anchor anchor,
                            String kind, String link) {
        var type = legacyType(shape);
        var definition = child(type, "textpath");
        String value = attr(path, "string");
        String alpha = attr(child(shape, "fill"), "opacity");
        float opacity = alpha.endsWith("f") ? number(alpha.substring(0, alpha.length() - 1), 65536) / 65536f
                : pt(alpha + "pt", 1);
        String fill = legacyFill(shape);
        Edge edge = legacyEdge(shape);
        if (value.isBlank() || disabled(or(attr(path, "on"), attr(definition, "on")))
                || "hidden".equals(legacy(shape, "visibility"))
                || "none".equals(legacy(shape, "display")) || opacity <= 0 || fill.isEmpty() && edge.width() == 0) {
            return new Shape("rect", width, height, "", new Edge(0, "000000"), null, anchor);
        }
        if (attr(shape, "fillcolor").isEmpty() && attr(child(shape, "fill"), "color").isEmpty()
                && !fill.isEmpty()) fill = "000000";
        String family = legacy(path, "font-family");
        if (family.length() > 1 && (family.startsWith("\"") || family.startsWith("'"))
                && family.charAt(family.length() - 1) == family.charAt(0)) family = family.substring(1, family.length() - 1);
        family = or(family, "Arial");
        float size = legacySize(path, "font-size");
        String weight = legacy(path, "font-weight");
        boolean arch = kind.equals("144");
        boolean curved = kind.equals("163");
        var decoration = curved ? DrawingText.ink(fill, edge, Math.min(1, opacity)) : Decoration.NONE;
        var style = new TextStyle(new RunFonts(family, family), size > 0 ? size : 36, fill, CellFill.NONE,
                weight.equals("bold") || number(weight, 0) >= 600, legacy(path, "font-style").equals("italic"),
                decoration, "baseline", 0, 0, 0, CharGrid.NONE, false, false, Capitals.NORMAL, 1);
        if (curved) {
            var warp = VmlGeometry.deflateBottom(shape, type);
            var box = new TextBox(DrawingText.artwork(value, style), Insets.ZERO, "ctr", false, true, -1,
                    false, false, 0, Writing.NORMAL, warp);
            return new Shape("rect", width, height, "", new Edge(0, "000000"), box, anchor,
                    null, null, null, legacyOrientation(shape), Insets.ZERO);
        }
        float rotation = legacyOrientation(shape).degrees();
        // 页眉背景的直线艺术字默认适配文字区。trim 显式裁去字面外的空白时，字面按形框缩放。
        if (!arch && anchor != null && anchor.behind() && anchor.wrap() == null
                && "hdr".equals(shape.getOwnerDocument().getDocumentElement().getLocalName())) {
            String fit = or(attr(path, "fitshape"), attr(definition, "fitshape"));
            String trim = or(attr(path, "trim"), attr(definition, "trim"));
            if (("t".equals(fit) || enabled(fit)) && !("t".equals(trim) || enabled(trim))) {
                var pad = legacyPadding(child(shape, "textbox"));
                if (width > pad.left() + pad.right() && height > pad.top() + pad.bottom()) {
                    return new WordArt(width, height, anchor, value, style, edge, Math.min(1, opacity),
                            rotation, false, link, pad);
                }
            }
        }
        return new WordArt(width, height, anchor, value, style, edge, Math.min(1, opacity), rotation, arch, link);
    }

    // VML 独立线段以 from 为外接框起点。Word 将负的跨度截到零，镜像由 flip 控制。
    private Shape legacyLine(Element line) {
        // 独立线也可只用样式外框表示。偏移和翻转仍由锚点、线段各结算一次。
        if (!line.hasAttribute("from") && !line.hasAttribute("to")) {
            float width = styleSize(legacy(line, "width"), Float.NaN);
            float height = styleSize(legacy(line, "height"), Float.NaN);
            if (!(width >= 0 && height >= 0) || width == 0 && height == 0) return null;
            return legacySegment(line, width, height, legacyAnchor(line));
        }
        Point from = legacyPoint(attr(line, "from"));
        Point to = legacyPoint(attr(line, "to"));
        if (from == null || to == null) return null;
        float width = Math.max(0, to.x() - from.x()), height = Math.max(0, to.y() - from.y());
        var anchor = legacyAnchor(line);
        if (anchor != null) {
            var x = anchor.x();
            var y = anchor.y();
            anchor = anchor.withAxes(new Axis(x.relative(), x.align(), x.offset() + from.x()),
                    new Axis(y.relative(), y.align(), y.offset() + from.y()));
        }
        return legacySegment(line, width, height, anchor);
    }

    private Shape legacySegment(Element line, float dx, float dy, Anchor anchor) {
        float width = Math.abs(dx), height = Math.abs(dy);
        var stroke = child(line, "stroke");
        var edge = legacyEdge(line);
        String dash = legacyDash(stroke);
        String flip = legacy(line, "flip");
        float x = flip.contains("x") != (dx < 0) ? width : 0;
        float y = flip.contains("y") != (dy < 0) ? height : 0;
        var path = Connectors.legacyLine(stroke, width, height, x, y, edge, dash);
        return legacyShape(line, null, "line", width, height, edge, null, anchor, path);
    }

    record BulletImage(String id, float width, float height, Element crop, Element fill, Element picture) {}

    static String bulletSource(Element fill) {
        var blip = child(fill, "blip");
        return or(rel(blip, "embed"), SvgPicture.reference(blip));
    }

    private static BulletImage bulletImage(Element item) {
        for (var image : WordReader.content(item)) {
            if ("pict".equals(image.getLocalName())) {
                var data = find(image, "imagedata");
                if (data == null) continue;
                var shape = (Element) data.getParentNode();
                return new BulletImage(rel(data, "id"), legacySize(shape, "width"), legacySize(shape, "height"),
                        data, null, null);
            }
            if (!"drawing".equals(image.getLocalName())) continue;
            var frame = DrawingProperties.frame(image);
            var pic = child(child(child(frame, "graphic"), "graphicData"), "pic");
            var fill = child(pic, "blipFill");
            String id = bulletSource(fill);
            if (id.isEmpty()) continue;
            var extent = child(frame, "extent");
            if (extent == null) extent = child(transform(pic), "ext");
            return new BulletImage(id, emu(extent, "cx"), emu(extent, "cy"), child(fill, "srcRect"),
                    child(child(fill, "stretch"), "fillRect"), pic);
        }
        return null;
    }

    // DrawingML 的同一部件复用首个显示尺寸，VML 还须裁剪一致。绘制仍取各自的裁剪、旋转与边框。
    static Map<String, BulletImage> bulletImages(WordPackage file, String part, Element numbering) {
        Map<String, BulletImage> images = new HashMap<>();
        Map<PictureRegion, BulletImage> legacy = new HashMap<>();
        Map<String, BulletImage> modern = new HashMap<>();
        for (var item : WordReader.content(numbering)) {
            if (!"numPicBullet".equals(item.getLocalName())) continue;
            var data = bulletImage(item);
            if (data == null || !(data.width() > 0 && data.height() > 0)) continue;
            try {
                String target = file.related(part, data.id(), "image");
                if (target != null) {
                    var existing = data.picture() == null
                            ? legacy.putIfAbsent(PictureRegion.from(target, data.crop(), data.fill(), null), data)
                            : modern.putIfAbsent(target, data);
                    if (existing != null) data = new BulletImage(data.id(), existing.width(), existing.height(),
                            data.crop(), data.fill(), data.picture());
                }
            } catch (IOException invalid) {
                // 保留原定义，只有真正使用这个符号时才按普通图片报告关系或裁剪错误。
            }
            images.put(attr(item, "numPicBulletId"), data);
        }
        return images;
    }

    Picture bullet(String numbering, BulletImage data, float size) throws IOException {
        if (data == null) return null;
        var pic = data.picture();
        var blip = child(child(pic, "blipFill"), "blip");
        var media = pic == null ? file.image(numbering, data.id(), data.crop(), data.fill(), PictureRegion.legacyTone(data.crop()))
                : file.drawingImage(numbering, blip, data.crop(), data.fill(), tone(blip, ""), 0, 0);
        if (media == null) return null;
        var props = child(pic, "spPr");
        var turn = orientation(props);
        var frame = pic == null ? new PictureFrame(false, 0, new Edge(0, ""), "")
                : pictureFrame(pic, props, null, blip, null, turn);
        // DrawingML 编号随段落标记字号缩放。裁剪改变可见区域，不改变测量用的原图像素高度。
        var original = pic != null && (data.crop() != null || data.fill() != null)
                ? file.drawingImage(numbering, blip, null, null, null, 0, 0) : media;
        int pixels = original == null ? media.height() : original.height();
        float width = turn.swapped() ? data.height() : data.width();
        float height = turn.swapped() ? data.width() : data.height();
        float scale = 2 * (size - 2) / pixels;
        if (paper != null) scale = Math.min(scale, Math.min(paper.textWidth() / width,
                (paper.textHeight() - size) / height));
        if (!(scale > 0)) return null;
        if (pic != null) {
            frame = new PictureFrame(frame.ellipse(), frame.rounding(), frame.border(), frame.paint(),
                    false, false, false);
        }
        width *= scale;
        height *= scale;
        var extent = bulletExtent(width, height, turn, frame.border().width());
        return new Picture(media, width, height, "", "", extent, null, null, turn, "", null, frame);
    }

    // 图片以中心为轴旋转。直角旋转已经换轴，只把剩余角度和外描边投影到行内占位。
    private static Insets bulletExtent(float width, float height, Orientation turn, float edge) {
        double angle = Math.toRadians(Math.IEEEremainder(turn.degrees(), 90));
        if (angle == 0 && edge == 0) return Insets.ZERO;
        double cos = Math.cos(angle), sin = Math.abs(Math.sin(angle));
        float w = width + 2 * edge, h = height + 2 * edge;
        float dx = (float) Math.max(0, (w * cos + h * sin - width) / 2);
        float dy = (float) Math.max(0, (h * cos + w * sin - height) / 2);
        return new Insets(dy, dx, dy, dx);
    }

    private Shape legacyBox(Element node) throws IOException {
        var content = find(node, "txbxContent");
        // v:textbox 的宿主也可以是 v:rect。仅搜索 v:shape 会把这些文本框读成零宽零高。
        var textbox = content.getParentNode() instanceof Element parent ? parent : null;
        var vml = textbox != null && "textbox".equals(textbox.getLocalName())
                && textbox.getParentNode() instanceof Element owner ? owner : find(node, "shape");
        var shape = legacyBox(vml, legacyDimension(vml, true), legacyDimension(vml, false), legacyAnchor(vml));
        if (shape == null || shape.anchor() != null || shape.width() != 0 || shape.strokeOutline()
                || shape.orientation().degrees() != 0 || shape.text() == null) return shape;
        return inlineZeroWidth(vml) ? shape.withText(shape.text().atZeroInlineWidth()) : shape;
    }

    // 独立文本框用千分比记录相对纸张或版心的大小。组合内的子框另有局部坐标系。
    private float legacyDimension(Element vml, boolean horizontal) {
        String key = horizontal ? "width" : "height";
        String relative = "mso-" + key;
        float fraction = number(legacy(vml, relative + "-percent"), 0) / 1000f;
        float size = relativeSize(legacy(vml, relative + "-relative"), horizontal, fraction);
        if (size > 0) return size;
        // 单独的 VML 矩形文本框省略宽度时采用 50 磅。显式 0 仍是退化宽度。
        if (horizontal && "rect".equals(vml.getLocalName()) && legacy(vml, key).isEmpty()
                && child(vml, "textbox") != null) return 50;
        return legacySize(vml, key);
    }

    private Shape legacyBox(Element vml, float width, float height, Anchor anchor) throws IOException {
        var textbox = child(vml, "textbox");
        var content = child(textbox, "txbxContent");
        if (content == null) return null;
        String align = switch (legacy(vml, "v-text-anchor")) {
            case "middle", "middle-center" -> "ctr";
            case "bottom", "bottom-center" -> "b";
            default -> "t";
        };
        var direction = switch (legacy(textbox, "layout-flow")) {
            case "vertical" -> Writing.of("bottom-to-top".equals(legacy(textbox, "mso-layout-flow-alt"))
                    ? "btLr" : "tbRl");
            case "vertical-ideographic" -> Writing.of("tbRlV");
            default -> Writing.NORMAL;
        };
        String fit = legacy(textbox, "mso-fit-shape-to-text");
        boolean autoFit = fit.equals("t") || enabled(fit);
        var box = new TextBox(List.copyOf(text.read(content)), legacyPadding(textbox), align, autoFit,
                "none".equals(legacy(vml, "mso-wrap-style")), -1, false, false, 0, direction, null);
        var preset = legacyPreset(vml, width, height, anchor, box);
        return preset != null ? preset : legacyRect(vml, width, height, box, anchor);
    }

    // 类型声明可由同一部件的多幅图共享，实例的填充、描边和各个调节点可单独覆盖声明。
    private Element legacyType(Element owner) {
        String ref = attr(owner, "type");
        if (ref.startsWith("_x0000_t")) ref = "#" + ref;
        if (!ref.startsWith("#")) return null;
        if (vmlTypes == null) {
            vmlTypes = new java.util.HashMap<>();
            var types = owner.getOwnerDocument().getElementsByTagNameNS("urn:schemas-microsoft-com:vml", "shapetype");
            for (int i = 0; i < types.getLength(); i++) {
                var type = (Element) types.item(i);
                vmlTypes.putIfAbsent("#" + attr(type, "id"), type);
            }
        }
        return vmlTypes.get(ref);
    }

    private Shape legacyPreset(Element vml, float width, float height, Anchor anchor, TextBox box) {
        if (!(width > 0 && height > 0) || !attr(vml, "path").isBlank()
                || !attr(child(vml, "path"), "v").isBlank()) return null;
        var type = legacyType(vml);
        String kind = legacyKind(vml, type);
        String geometry = switch (kind) {
            case "1" -> "rect";
            case "2" -> "roundRect";
            case "3" -> "ellipse";
            case "5" -> "triangle";
            case "16" -> "cube";
            case "33", "34", "35", "36" -> "bentConnector" + (number(kind, 0) - 31);
            case "37", "38", "39", "40" -> "curvedConnector" + (number(kind, 0) - 35);
            case "47" -> "borderCallout1";
            case "48" -> "borderCallout2";
            case "50" -> "accentBorderCallout1";
            case "51" -> "accentBorderCallout2";
            case "61" -> "wedgeRectCallout";
            case "62" -> "wedgeRoundRectCallout";
            case "63" -> "wedgeEllipseCallout";
            case "67" -> "downArrow";
            case "85" -> "leftBracket";
            case "86" -> "rightBracket";
            case "87" -> "leftBrace";
            case "88" -> "rightBrace";
            case "109" -> "flowChartProcess";
            case "176" -> "flowChartAlternateProcess";
            case "185" -> "bracketPair";
            case "186" -> "bracePair";
            default -> switch (vml.getLocalName()) {
                case "roundrect" -> "roundRect";
                case "oval" -> "ellipse";
                default -> null;
            };
        };
        if (geometry == null) return null;
        var edge = legacyEdge(vml, type);
        var path = VmlGeometry.preset(vml, type, geometry, width, height, edge, legacy(vml, "flip"));
        if (path == null) return null;
        return legacyShape(vml, type, geometry, width, height, edge, box, anchor, path);
    }

    private static boolean officeFlag(Element shape, String name) {
        String value = shape.getAttributeNS("urn:schemas-microsoft-com:office:office", name);
        return "t".equals(value) || enabled(value);
    }

    static HorizontalRule horizontalRule(Element pict, TextStyle style) {
        if (!"pict".equals(pict.getLocalName())) return null;
        var rect = child(pict, "rect");
        if (rect == null || !"urn:schemas-microsoft-com:vml".equals(rect.getNamespaceURI())
                || !officeFlag(rect, "hr") || !officeFlag(rect, "hrstd") || children(pict).size() != 1
                || !rect.getAttributeNS("urn:schemas-microsoft-com:office:office", "hrpct").isEmpty()
                || legacyImage(rect) || find(rect, "txbxContent") != null
                || "absolute".equals(legacy(rect, "position"))) return null;
        // 标准横线的明示零高显示为一缇。不能把缺失或无法解析的声明也当成零。
        float height = styleSize(legacy(rect, "height"), Float.NaN);
        if (height < 0 || !Float.isFinite(height)) return null;
        String fill = legacyFill(rect);
        if (fill.isEmpty()) return null;
        return new HorizontalRule(Math.max(.05f, height), fill, !officeFlag(rect, "hrnoshade"), style);
    }

    private static String legacyFill(Element vml) { return legacyFill(vml, null); }

    private static String legacyFill(Element vml, Element type) {
        var fill = child(vml, "fill");
        var base = child(type, "fill");
        if (disabled(or(attr(child(vml, "path"), "fillok"), attr(child(type, "path"), "fillok")))
                || disabled(or(attr(vml, "filled"), attr(type, "filled")))
                || disabled(or(attr(fill, "on"), attr(base, "on")))) return "";
        String fallback = or(attr(base, "color"), or(attr(type, "fillcolor"), "white"));
        String paint = or(attr(fill, "color"), or(attr(vml, "fillcolor"), fallback));
        // VML 的系统色 window 在纸面上是白底。按颜色名匹配，保留 windowText 和显式填充。
        return "window".equalsIgnoreCase(paint.strip().split("\\s+", 2)[0]) ? "FFFFFF" : legacyColor(paint);
    }

    private DrawingOrder order(Element node, boolean vml, long value) {
        String root = node.getOwnerDocument().getDocumentElement().getLocalName();
        boolean body = !"hdr".equals(root) && !"ftr".equals(root);
        // Word 的 VML 衬底层以 -0x0f000000 为中心，DrawingML 的前后景都以 +0x0f000000 为中心。
        long level = vml && value < 0 ? value + 0x1e000000L : value;
        var previous = levels.putIfAbsent(level, node);
        if (previous != null && previous != node) orderScope.noteDuplicate();
        return new DrawingOrder(body, vml, level, orderScope);
    }

    private Anchor legacyAnchor(Element owner) {
        if (!"absolute".equals(legacy(owner, "position"))) return null;
        String type = attr(child(owner, "wrap"), "type");
        int z = number(legacy(owner, "z-index"), 0);
        float top = legacySize(owner, "mso-wrap-distance-top");
        float bottom = legacySize(owner, "mso-wrap-distance-bottom");
        Wrap wrap = switch (type) {
            case "topAndBottom" -> new Wrap(top, bottom);
            // VML 省略左右环绕距离时，Word 各留 9 磅。显式 0 仍然贴边。
            case "square", "tight", "through" -> new Wrap(top, bottom,
                    legacySize(owner, "mso-wrap-distance-left", 9), legacySize(owner, "mso-wrap-distance-right", 9),
                    wrapSide(attr(child(owner, "wrap"), "side")), List.of());
            default -> null;
        };
        if (wrap == null && !type.isEmpty() && !type.equals("none") && z >= 0) {
            file.warn("带文字环绕的浮动对象已按行内对象排版");
            return null;
        }
        boolean outside = styles.legacyLayout() && disabled(owner.getAttributeNS("urn:schemas-microsoft-com:office:office", "allowincell"));
        return new Anchor(legacyAxis(owner, true), legacyAxis(owner, false), z < 0,
                order(owner, true, z), wrap, outside ? Anchor.CellLayout.OUTSIDE : Anchor.CellLayout.LOCAL, false, verticalBody);
    }

    private static Wrap.Side wrapSide(String value) {
        return switch (value) {
            case "left" -> Wrap.Side.LEFT;
            case "right" -> Wrap.Side.RIGHT;
            case "largest" -> Wrap.Side.LARGEST;
            default -> Wrap.Side.BOTH;
        };
    }

    private static Axis legacyAxis(Element owner, boolean horizontal) {
        String key = "mso-position-" + (horizontal ? "horizontal" : "vertical");
        String relative = switch (legacy(owner, key + "-relative")) {
            case "page" -> "page";
            case "margin" -> "margin";
            case "char" -> "character";
            case "line" -> "line";
            default -> horizontal ? "column" : "paragraph";
        };
        String edge = horizontal ? "left" : "top";
        float offset = pt(legacy(owner, "margin-" + edge), legacySize(owner, edge));
        return new Axis(relative, legacy(owner, key), offset);
    }

    private static float inset(Element node, String key, float fallback) {
        return attr(node, key).isEmpty() ? fallback : emu(node, key);
    }

    private Anchor anchor(Element e) {
        boolean simple = "1".equals(attr(e, "simplePos")) || "true".equals(attr(e, "simplePos"));
        var pos = child(e, "simplePos");
        var x = simple ? new Axis("page", "", emu(pos, "x")) : axis(e, true);
        var y = simple ? new Axis("page", "", emu(pos, "y")) : axis(e, false);
        String behind = attr(e, "behindDoc");
        long order;
        try {
            order = Long.parseLong(attr(e, "relativeHeight"));
        } catch (NumberFormatException ex) {
            order = 0;
        }
        // 上下环绕的间距取自锚点。Word 14、15 还用左右间距判断页眉图是否进入版心。
        Wrap wrap = child(e, "wrapTopAndBottom") == null ? null
                : new Wrap(emu(e, "distT"), emu(e, "distB"), emu(e, "distL"), emu(e, "distR"),
                        Wrap.Side.TOP_BOTTOM, List.of(), styles.originalDrawingAxes());
        for (String name : List.of("wrapSquare", "wrapTight", "wrapThrough")) {
            var node = child(e, name);
            if (node == null) continue;
            var polygon = new ArrayList<Point>();
            // wp:wrapPolygon 中 21600 对应整个图框，不是 EMU。
            for (var p : children(child(node, "wrapPolygon"))) {
                if (p.getLocalName().equals("start") || p.getLocalName().equals("lineTo")) {
                    polygon.add(new Point(number(attr(p, "x"), 0) / 21600f, number(attr(p, "y"), 0) / 21600f));
                }
            }
            wrap = new Wrap(inset(node, "distT", emu(e, "distT")), inset(node, "distB", emu(e, "distB")),
                    inset(node, "distL", emu(e, "distL")), inset(node, "distR", emu(e, "distR")),
                    wrapSide(attr(node, "wrapText")), polygon.size() < 3 ? List.of() : List.copyOf(polygon), styles.originalDrawingAxes());
            break;
        }
        // 兼容模式 15 起，Word 将有文字环绕的 DrawingML 置于前景。wrapNone 仍按 behindDoc。
        boolean background = enabled(behind) && (styles.legacyLayout() || wrap == null);
        var cellLayout = Anchor.CellLayout.LOCAL;
        // 行锚跟随格内的文字行，无环绕和有环绕均如此。
        if (disabled(attr(e, "layoutInCell")) && !y.relative().equals("line"))
            cellLayout = styles.legacyLayout() ? Anchor.CellLayout.OUTSIDE : Anchor.CellLayout.CONFINED;
        return new Anchor(x, y, background, order(e, false, order), wrap, cellLayout,
                disabled(attr(e, "allowOverlap")), verticalBody);
    }

    private static final String WP14 = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing";

    private Axis axis(Element frame, boolean horizontal) {
        String name = horizontal ? "positionH" : "positionV";
        String relative = horizontal ? "column" : "paragraph";
        var position = child(frame, name);
        // Word 可分别包装两条轴。只在本锚点选一次分支，不能取到内部图形的坐标。
        if (position == null) {
            for (var alternate : children(frame)) {
                if (!"AlternateContent".equals(alternate.getLocalName())) continue;
                for (var choice : children(alternate)) {
                    if (!"Choice".equals(choice.getLocalName())) continue;
                    String requires = attr(choice, "Requires").strip();
                    if (requires.isEmpty() || !WP14.equals(choice.lookupNamespaceURI(requires))) continue;
                    var selected = child(choice, name);
                    var axis = percentAxis(frame, selected, horizontal);
                    if (axis != null) return axis;
                }
                position = child(child(alternate, "Fallback"), name);
                if (position != null) break;
            }
        }
        var align = child(position, "align");
        var offset = child(position, "posOffset");
        if (position != null && align == null && offset == null) {
            var axis = percentAxis(frame, position, horizontal);
            if (axis != null) return axis;
        }
        // 显式偏移在平移到参照系前按整缇向零截断。百分比位置保留其独立的参照尺寸。
        int twips = offset == null ? 0 : number(offset.getTextContent().trim(), 0) / 635;
        return new Axis(or(attr(position, "relativeFrom"), relative),
                align == null ? "" : align.getTextContent().trim(), twips / 20f);
    }

    private Axis percentAxis(Element frame, Element position, boolean horizontal) {
        var value = child(position, horizontal ? "pctPosHOffset" : "pctPosVOffset");
        if (value == null || !WP14.equals(value.getNamespaceURI())) return null;
        String from = attr(position, "relativeFrom");
        float base = relativeSize(from, horizontal, 1);
        // 与百分比尺寸不同，位置的负值和零都有效。参照区不可求时仍用兼容分支的 EMU。
        int pct = number(value.getTextContent().strip(), Integer.MIN_VALUE);
        if (pct == Integer.MIN_VALUE) return null;
        float fraction = pct / 100000f;
        // 无环绕浮图在分页后才能确定实际上边距。节的上边距为零也可能被页眉撑开。
        if (!horizontal && from.equals("topMargin") && paper != null && child(frame, "wrapNone") != null) {
            return new Axis(from, "", base * fraction, 0, fraction);
        }
        return base > 0 ? new Axis(from, "", base * fraction) : null;
    }
}

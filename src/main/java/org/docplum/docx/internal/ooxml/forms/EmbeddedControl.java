package org.docplum.docx.internal.ooxml.forms;

import org.docplum.docx.internal.model.FormControl.Kind;
import org.docplum.docx.internal.ooxml.VmlProperties;
import org.docplum.docx.internal.ooxml.opc.WordPackage;

import org.w3c.dom.Element;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.docplum.docx.internal.model.FormControl.Kind.BUTTON;
import static org.docplum.docx.internal.model.FormControl.Kind.CHECK;
import static org.docplum.docx.internal.model.FormControl.Kind.RADIO;
import static org.docplum.docx.internal.model.FormControl.Kind.TEXT;
import static org.docplum.docx.internal.ooxml.Xml.*;

/** 只读 Microsoft Forms 的属性包和 MS-OFORMS 数据块。未知类型、持久化方式或不完整的值沿用预览图。 */
record EmbeddedControl(Kind kind, String name, String caption, String group, String value, boolean checked,
                       int maxLength, boolean multiline, float width, float height) {
    private static final String AX = "http://schemas.microsoft.com/office/2006/activeX";

    static EmbeddedControl read(WordPackage file, String part, Element ref) {
        try {
            String target = file.related(part, rel(ref, "id"), "control");
            if (target == null) return null;
            Element root = file.xml(target);
            if (!AX.equals(root.getNamespaceURI()) || !"ocx".equals(root.getLocalName())) return null;
            String cls = root.getAttributeNS(AX, "classid").toUpperCase(Locale.ROOT);
            Kind kind = switch (cls) {
                case "{D7053240-CE69-11CD-A777-00DD01143C57}" -> BUTTON;
                case "{8BD21D50-EC42-11CE-9E0D-00AA006002F3}" -> RADIO;
                case "{8BD21D40-EC42-11CE-9E0D-00AA006002F3}" -> CHECK;
                case "{8BD21D10-EC42-11CE-9E0D-00AA006002F3}" -> TEXT;
                default -> null;
            };
            if (kind == null) return null;
            Map<String, String> properties = new HashMap<>();
            switch (root.getAttributeNS(AX, "persistence")) {
                case "persistPropertyBag" -> {
                    for (Element p : children(root)) {
                        if (!AX.equals(p.getNamespaceURI()) || !"ocxPr".equals(p.getLocalName())) continue;
                        String key = p.getAttributeNS(AX, "name").toLowerCase(Locale.ROOT);
                        if (properties.put(key, p.getAttributeNS(AX, "value")) != null) return null;
                    }
                }
                case "persistStreamInit", "persistStream", "persistStorage" -> {
                    var id = UUID.fromString(cls.substring(1, cls.length() - 1));
                    byte[] prefix = file.controlData(target, rel(root, "id"));
                    if (prefix != null && "persistStorage".equals(root.getAttributeNS(AX, "persistence"))) {
                        prefix = ControlStorage.contents(prefix, id);
                    }
                    if (prefix == null || !stream(prefix, id, kind, properties)) return null;
                }
                default -> { return null; }
            }
            String name = attr(ref, "name");
            String caption = properties.getOrDefault("caption", "");
            String group = properties.getOrDefault("groupname", "");
            String value = properties.getOrDefault("value", "");
            if (!yes(properties.getOrDefault("enabled", "1")) || !yes(properties.getOrDefault("visible", "1"))
                    || !no(properties.getOrDefault("locked", "0")) || !no(properties.getOrDefault("triplestate", "0"))
                    || !no(properties.getOrDefault("passwordchar", "0"))
                    || !properties.getOrDefault("controlsource", "").isBlank()) return null;
            if (kind == BUTTON && caption.isBlank()) return null;
            if (kind == RADIO && (name.isBlank() || name.equals("Off") || group.isBlank())) return null;
            if ((kind == RADIO || kind == CHECK) && !yes(value) && !no(value)) return null;
            boolean multiline = yes(properties.getOrDefault("multiline", "0"));
            if (kind == TEXT && !multiline && value.lines().count() > 1) return null;
            Element shape = child((Element) ref.getParentNode(), "shape");
            String shapeId = attr(ref, "shapeid");
            if (!shapeId.isEmpty() && !shapeId.equals(attr(shape, "id"))) return null;
            if ("absolute".equals(VmlProperties.legacy(shape, "position"))
                    || "hidden".equals(VmlProperties.legacy(shape, "visibility"))) return null;
            float width = VmlProperties.legacySize(shape, "width"), height = VmlProperties.legacySize(shape, "height");
            String[] size = properties.getOrDefault("size", "").split(";");
            if (size.length == 2) {
                if (width <= 0) width = number(size[0].strip(), 0) * (72f / 2540);
                if (height <= 0) height = number(size[1].strip(), 0) * (72f / 2540);
            }
            return new EmbeddedControl(kind, name, caption, group, value, yes(value),
                    Math.max(0, number(properties.get("maxlength"), 0)), multiline, width, height);
        } catch (IOException | BufferUnderflowException | IllegalArgumentException ex) {
            // 可选控件元数据损坏时仍保留 Word 提供的替代图。
            return null;
        }
    }

    private static boolean yes(String value) {
        return "1".equals(value) || "-1".equals(value) || "true".equalsIgnoreCase(value);
    }

    private static boolean no(String value) {
        return value.isEmpty() || "0".equals(value) || "false".equalsIgnoreCase(value);
    }

    // MS-OFORMS 2.2.1、2.2.5。mask 的位号决定属性顺序及对齐。0 表示在 ExtraDataBlock 中或无负载。
    private static final int[] COMMAND = {4, 4, 4, 4, 4, 0, 1, 2, 2, 0, 2};
    private static final int[] MORPH = {4, 4, 4, 4, 1, 1, 1, 1, 0, 2, 4, 2, 2, 2, 2, 2,
            1, 1, 1, 0, 1, 1, 4, 4, 4, 4, 4, 2, 2, 2, 0, 0, 4};

    private static boolean stream(byte[] bytes, UUID cls, Kind kind, Map<String, String> output) {
        ByteBuffer data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        // 部分容器在属性前附加 16 字节 CLSID，前三个字段为小端序。
        if (data.remaining() < 4) return false;
        if (data.getShort(0) != 0x0200 && !cls.equals(ControlStorage.classId(data))) return false;
        if (data.getShort() != 0x0200) return false;
        int length = Short.toUnsignedInt(data.getShort());
        if (data.remaining() < length) return false;
        data.limit(data.position() + length);
        boolean button = kind == BUTTON;
        long mask = button ? Integer.toUnsignedLong(data.getInt()) : data.getLong();
        int[] widths = button ? COMMAND : MORPH;
        if (mask >>> widths.length != 0 || (mask & (button ? 1 << 5 : 1 << 8)) == 0) return false;
        if (!button && ((mask & 0x40080000L) != 0 || (mask & 0x80000000L) == 0)) return false;
        int[] values = new int[widths.length];
        for (int i = 0; i < widths.length; i++) {
            int width = widths[i];
            if (width == 0 || (mask & (1L << i)) == 0) continue;
            align(data, width);
            values[i] = switch (width) {
                case 1 -> Byte.toUnsignedInt(data.get());
                case 2 -> Short.toUnsignedInt(data.getShort());
                default -> data.getInt();
            };
        }
        int flags = button ? 2 : 0;
        if ((mask & (1L << flags)) != 0 && (values[flags] & 6) != 2) return false;
        align(data, 4);
        output.put("size", data.getInt() + ";" + data.getInt());
        if (button) output.put("caption", string(data, values[3]));
        else {
            int display = switch (kind) { case CHECK -> 4; case RADIO -> 5; default -> 1; };
            if (values[9] != 0 || values[6] != 0 && values[6] != display) return false;
            output.put("maxlength", Integer.toString(values[3]));
            output.put("multiline", Boolean.toString((values[0] & (1 << 31)) != 0));
            output.put("value", string(data, values[22]));
            output.put("caption", string(data, values[23]));
            output.put("groupname", string(data, values[32]));
        }
        return true;
    }

    private static void align(ByteBuffer data, int width) {
        data.position((data.position() + width - 1) & -width);
    }

    private static String string(ByteBuffer data, int count) {
        int length = count & Integer.MAX_VALUE;
        if (length > data.remaining() || count >= 0 && (length & 1) != 0) throw new IllegalArgumentException();
        String value = new String(data.array(), data.position(), length,
                count < 0 ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_16LE);
        data.position(data.position() + length);
        align(data, 4);
        return value;
    }
}

package org.docplum.docx.internal.ooxml;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class Xml {
    private Xml() {}

    public static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    public static final String W14 = "http://schemas.microsoft.com/office/word/2010/wordml";
    static final String W16SE = "http://schemas.microsoft.com/office/word/2015/wordml/symex";
    public static final String STRICT_W = "http://purl.oclc.org/ooxml/wordprocessingml/main";
    private static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String STRICT_R = "http://purl.oclc.org/ooxml/officeDocument/relationships";

    public static Element parse(InputStream input, String part) throws IOException {
        return parse(input, part, false);
    }

    public static Element parse(InputStream input, String part, boolean mainDocument) throws IOException {
        try {
            var factory = DocumentBuilderFactory.newDefaultNSInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            // JDK 将 VML 的 equationxml 属性里每个 &quot; 等预定义转义也累计进 [xml]。
            // 仅将正文的两个 JAXP 出厂值统一为原有预算。保留显式配置和其他 XML 部件的限额。
            if (mainDocument && System.getProperty("java.xml.config.file") == null) {
                documentLimits(factory);
            }
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(input).getDocumentElement();
        } catch (ParserConfigurationException | SAXException ex) {
            throw new IOException("无法解析 DOCX 中的 XML 部件 " + part, ex);
        }
    }

    private static void documentLimits(DocumentBuilderFactory factory) throws ParserConfigurationException, SAXException {
        String general = "jdk.xml.maxGeneralEntitySizeLimit", total = "jdk.xml.totalEntitySizeLimit";
        Object single = factory.getAttribute(general), combined = factory.getAttribute(total);
        // 部分 DOM 工厂只返回显式设置过的属性。用同配置的 SAX 读取实际值，不能把 null 当作出厂值。
        if (single == null || combined == null) {
            var parser = saxParser();
            if (single == null) single = parser.getProperty(general);
            if (combined == null) combined = parser.getProperty(total);
        }
        documentLimit(factory, general, single, "0");
        documentLimit(factory, total, combined, "50000000");
    }

    private static void documentLimit(DocumentBuilderFactory factory, String key, Object value, String legacyDefault) {
        if (System.getProperty(key) == null && ("100000".equals(value) || legacyDefault.equals(value))) {
            factory.setAttribute(key, "1000000");
        }
    }

    private static SAXParser saxParser() throws ParserConfigurationException, SAXException {
        var factory = SAXParserFactory.newDefaultNSInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var parser = factory.newSAXParser();
        parser.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        parser.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return parser;
    }

    /** 按行读取工作表等大部件。与常规部件使用相同的 XML 限制。 */
    public static void streamXml(InputStream input, String part, DefaultHandler handler) throws IOException {
        try {
            saxParser().parse(input, handler);
        } catch (ParserConfigurationException | SAXException ex) {
            throw new IOException("无法读取 XML 部件 " + part, ex);
        }
    }

    public static List<Element> children(Element parent) {
        if (parent == null) return List.of();
        List<Element> elements = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) elements.add(e);
        }
        return elements;
    }

    public static Element child(Element parent, String name) {
        if (parent != null) {
            for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n instanceof Element e && name.equals(e.getLocalName())) return e;
            }
        }
        return null;
    }

    public static Element find(Element parent, String name) {
        if (parent == null) return null;
        return (Element) parent.getElementsByTagNameNS("*", name).item(0);
    }

    // xml:space 从最近的显式声明继承。转换器常在 document 或页脚根节点统一标记 preserve。
    // trim 只去掉 XML 普通空白，保留全角空格和不换行空格。
    public static String wordText(Element text) {
        String value = text.getTextContent();
        String trimmed = value.trim();
        if (value.length() == trimmed.length()) return value;
        return preserveSpace(text) ? value : trimmed;
    }

    private static boolean preserveSpace(Element text) {
        for (Node node = text; node instanceof Element e; node = e.getParentNode()) {
            String mode = e.getAttributeNS(XMLConstants.XML_NS_URI, "space");
            if ("preserve".equals(mode)) return true;
            if ("default".equals(mode)) break;
        }
        return false;
    }

    // w:t 中的文字换行在 Word 版面上占一个空格，真正断行使用 w:br 或 w:cr。
    // 仅在显示时折算，内容控件的缓存仍由 wordText 读取。
    public static String runText(Element text) {
        String value = wordText(text);
        if (value.indexOf('\r') >= 0) value = value.replace("\r\n", " ").replace('\r', ' ');
        if (value.indexOf('\t') >= 0 && !preserveSpace(text)) value = value.replace('\t', ' ');
        return value.replace('\n', ' ');
    }

    public static String attr(Element e, String key) {
        if (e == null) return "";
        String value = e.getAttributeNS(W, key);
        if (value.isEmpty()) value = e.getAttributeNS(STRICT_W, key);
        if (value.isEmpty() && W14.equals(e.getNamespaceURI())) value = e.getAttributeNS(W14, key);
        return value.isEmpty() ? e.getAttribute(key) : value;
    }

    public static String rel(Element e, String key) {
        if (e == null) return "";
        String value = e.getAttributeNS(R, key);
        return value.isEmpty() ? e.getAttributeNS(STRICT_R, key) : value;
    }

    public static String relationshipId(Attributes attrs) {
        String id = attrs.getValue(R, "id");
        return id == null ? attrs.getValue(STRICT_R, "id") : id;
    }

    public static String val(Element e) { return attr(e, "val"); }
    public static String or(String value, String fallback) { return value.isBlank() ? fallback : value; }

    public static boolean enabled(String value) {
        return value.equals("1") || value.equals("true") || value.equals("on");
    }

    public static boolean on(Element e) {
        if (e == null) return false;
        return switch (val(e).toLowerCase(Locale.ROOT)) {
            case "false", "0", "off", "no", "none" -> false;
            default -> true;
        };
    }

    public static int number(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    // 部分写入器将无单位的缇值和半磅字号写成小数。Word 向零截断，保留整数部分原有的范围校验。
    // 编号、标识符等非度量字段仍由 number 直接解析。
    private static String wholeMeasure(String value) {
        int dot = value.indexOf('.');
        return dot > 0 && value.matches("[+-]?[0-9]+[.][0-9]+") ? value.substring(0, dot) : value;
    }

    public static float halfPoints(String value, float fallback) {
        return value.endsWith("pt") ? pt(value, fallback) : number(wholeMeasure(value), Math.round(2 * fallback)) / 2f;
    }

    public static int twips(String value, int fallback) {
        if (value.isEmpty()) return fallback;
        if (!Character.isLetter(value.charAt(value.length() - 1))) return number(wholeMeasure(value), fallback);
        float points = pt(value, Float.NaN);
        return Float.isFinite(points) ? (int) (points * 20) : fallback;
    }

    public static float pt(String value, float fallback) {
        if (value.isEmpty()) return fallback;
        try {
            if (value.length() > 2) {
                float unit = switch (value.substring(value.length() - 2)) {
                    case "pt" -> 1;
                    case "in" -> 72;
                    case "cm" -> 72 / 2.54f;
                    case "mm" -> 72 / 25.4f;
                    case "pc", "pi" -> 12;
                    default -> 0;
                };
                if (unit > 0) {
                    float result = Float.parseFloat(value.substring(0, value.length() - 2)) * unit;
                    return Float.isFinite(result) ? result : fallback;
                }
            }
            return Integer.parseInt(wholeMeasure(value)) / 20f;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public static String color(String value, String fallback) {
        return value.matches("[0-9a-fA-F]{6}") ? value : fallback;
    }
}

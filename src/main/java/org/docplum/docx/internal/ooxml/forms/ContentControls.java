package org.docplum.docx.internal.ooxml.forms;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.section.LanguageDefaults;
import org.docplum.docx.internal.ooxml.opc.WordPackage;

import org.w3c.dom.Element;

import javax.xml.XMLConstants;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.FormatStyle;
import java.time.temporal.ChronoField;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.regex.Pattern;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 仅刷新 Word 的两种内置绑定。在拆分正文、表格和行内内容前修改本次读取的 DOM。 */
public final class ContentControls {
    private static final String CORE_ID = "{6C3C8BC8-F283-45AE-878A-BAB7291924A1}";
    private static final String COVER_ID = "{55AF091B-3C7A-41E3-B477-F2FDAA23CFDA}";
    private static final String CORE = "http://schemas.openxmlformats.org/package/2006/metadata/core-properties";
    private static final String DC = "http://purl.org/dc/elements/1.1/";
    private static final String COVER = "http://schemas.microsoft.com/office/2006/coverPageProps";
    private static final String STORE = "http://schemas.openxmlformats.org/officeDocument/2006/customXml";
    private static final Pattern PREFIX = Pattern.compile("xmlns:([\\w.-]+)\\s*=\\s*(['\"])([^'\"]+)\\2");
    private static final Pattern PATH = Pattern.compile("/([\\w.-]+):(\\w+)(?:\\[1])?/([\\w.-]+):(\\w+)(?:\\[1])?");
    private static final Pattern FORMAT = Pattern.compile("am/pm|AM/PM|d+|M+|Y+|y+|H+|h+|m+|s+|'[^']*'|[^A-Za-z']+");

    private final WordPackage file;
    private final String main;
    private final Element core;
    private final HashMap<Element, String> dateScripts = new HashMap<>();
    private boolean coverRead;
    private String publishDate;

    public ContentControls(WordPackage file, String main, Element core) {
        this.file = file;
        this.main = main;
        this.core = core;
    }

    public void refresh(Element story) {
        // DOM 的 NodeList 随树变化，先收集再替换。
        var nodes = story.getElementsByTagNameNS("*", "sdt");
        var controls = new ArrayList<Element>();
        for (int i = 0; i < nodes.getLength(); i++) controls.add((Element) nodes.item(i));
        for (var control : controls) {
            if (!W.equals(control.getNamespaceURI()) && !STRICT_W.equals(control.getNamespaceURI())) continue;
            var props = child(control, "sdtPr");
            var binding = child(props, "dataBinding");
            if (binding == null || !control.getNamespaceURI().equals(binding.getNamespaceURI())) continue;
            String id = attr(binding, "storeItemID");
            var content = child(control, "sdtContent");
            String value;
            if (CORE_ID.equalsIgnoreCase(id) && child(props, "text") != null
                    && matches(binding, CORE, "coreProperties", DC, "title")) {
                value = title();
            } else if (COVER_ID.equalsIgnoreCase(id) && child(props, "date") != null
                    && matches(binding, COVER, "CoverPageProperties", COVER, "PublishDate")) {
                value = date(child(props, "date"), content);
            } else continue;
            if (value == null || !replace(content, props, value)) {
                file.warn("部分标题或发布日期控件无法刷新，已保留缓存");
            }
        }
    }

    // 不执行文档给出的 XPath。只接受指向指定命名空间的两个直接步骤和可选的 [1]。
    private static boolean matches(Element binding, String rootNs, String root, String fieldNs, String field) {
        var path = PATH.matcher(attr(binding, "xpath").strip());
        if (!path.matches() || !path.group(2).equals(root) || !path.group(4).equals(field)) return false;
        var namespaces = new HashMap<String, String>();
        var mappings = attr(binding, "prefixMappings").strip();
        var prefix = PREFIX.matcher(mappings);
        int start = 0;
        while (start < mappings.length()) {
            if (!prefix.region(start, mappings.length()).lookingAt()
                    || namespaces.put(prefix.group(1), prefix.group(3)) != null) return false;
            start = prefix.end();
            while (start < mappings.length() && Character.isWhitespace(mappings.charAt(start))) start++;
        }
        return rootNs.equals(namespaces.get(path.group(1))) && fieldNs.equals(namespaces.get(path.group(3)));
    }

    private static boolean is(Element e, String namespace, String name) {
        return e != null && namespace.equals(e.getNamespaceURI()) && name.equals(e.getLocalName());
    }

    private static String property(Element root, String namespace, String name) {
        for (var e : children(root)) {
            if (is(e, namespace, name)) return children(e).isEmpty() ? e.getTextContent() : null;
        }
        return "";
    }

    private String title() {
        if (is(core, CORE, "coreProperties")) return property(core, DC, "title");
        try {
            // 没有属性部件时为空值。部件存在但损坏时不能据此删除缓存。
            if (file.related("", "core-properties") == null) return "";
        } catch (IOException ex) {
            return null;
        }
        return null;
    }

    private String readDate() throws IOException {
        for (String path : file.relatedParts(main, "customXml")) {
            var properties = file.optional(path, "customXmlProps");
            if (!is(properties, STORE, "datastoreItem")
                    || !COVER_ID.equalsIgnoreCase(properties.getAttributeNS(STORE, "itemID"))) continue;
            var data = file.xml(path);
            if (!is(data, COVER, "CoverPageProperties")) return null;
            return property(data, COVER, "PublishDate");
        }
        // 空绑定在 Word 打开后会清空日期，不使用控件里的旧 fullDate 或系统时间。
        return "";
    }

    private String date(Element options, Element content) {
        if (!coverRead) {
            coverRead = true;
            try {
                publishDate = readDate();
            } catch (IOException ex) {
                return null;
            }
        }
        if (publishDate == null || publishDate.isEmpty()) return publishDate;
        if ("text".equals(val(child(options, "storeMappedDataAs")))) return publishDate;
        if (!"gregorian".equals(or(val(child(options, "calendar")), "gregorian"))) return null;
        var run = find(content, "r");
        var language = child(child(run, "rPr"), "lang");
        String tag = or(val(child(options, "lid")), val(language));
        var locale = tag.isEmpty() ? Locale.getDefault(Locale.Category.FORMAT) : Locale.forLanguageTag(tag);
        if (locale.getLanguage().isEmpty()) return null;
        String mask = val(child(options, "dateFormat"));
        String raw = publishDate.strip();
        if (raw.isEmpty()) return "";
        LocalDateTime date;
        try {
            if (raw.contains("T")) {
                // 带偏移的发布时间先换算到本地。没有时区的值和纯日期按文档所写的日历日显示。
                var source = DateTimeFormatter.ISO_DATE_TIME.parse(raw);
                date = source.isSupported(ChronoField.OFFSET_SECONDS)
                        ? OffsetDateTime.from(source).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime()
                        : LocalDateTime.from(source);
            } else {
                date = LocalDate.parse(raw, DateTimeFormatter.ISO_DATE).atStartOfDay();
            }
        } catch (DateTimeException ex) {
            // Word 对无法解释为日期的绑定按原文字显示。
            return publishDate;
        }
        var formatter = format(mask, locale);
        return formatter == null ? null : formatter.withLocale(locale).format(date);
    }

    private static DateTimeFormatter format(String mask, Locale locale) {
        if (mask.isEmpty()) {
            // Word 的这两种短日期使用四位年份，JDK 27 的 SHORT 使用两位。
            return switch (locale.stripExtensions().toLanguageTag()) {
                case "en-AU" -> DateTimeFormatter.ofPattern("d/M/yyyy");
                case "ko-KR" -> DateTimeFormatter.ofPattern("yyyy. M. d.");
                default -> DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT);
            };
        }
        var builder = new DateTimeFormatterBuilder();
        var tokens = FORMAT.matcher(mask);
        int pos = 0;
        while (pos < mask.length()) {
            if (!tokens.region(pos, mask.length()).lookingAt()) return null;
            String token = tokens.group();
            switch (token) {
                case "d", "dd", "M", "MM", "MMM", "MMMM", "yy", "yyyy",
                        "H", "HH", "h", "hh", "m", "mm", "s", "ss" -> builder.appendPattern(token);
                case "ddd" -> builder.appendPattern("EEE");
                case "dddd" -> builder.appendPattern("EEEE");
                case "YY", "YYYY" -> builder.appendPattern(token.toLowerCase(Locale.ROOT));
                case "am/pm", "AM/PM" -> builder.appendPattern("a");
                default -> {
                    char first = token.charAt(0);
                    if (first < 128 && Character.isLetter(first)) return null;
                    builder.appendLiteral(first == '\'' ? token.substring(1, token.length() - 1) : token);
                }
            }
            pos = tokens.end();
        }
        return builder.toFormatter();
    }

    // 缓存可能分在多个 run，或包在段落、单元格外。先检查整个控件再替换，
    // 遇到其他控件、修订、域或图形时不做部分覆盖。
    private boolean replace(Element content, Element props, String value) {
        if (content == null) return false;
        var container = content;
        for (String tag : new String[]{"tc", "p"}) {
            var nested = child(container, tag);
            if (nested == null) continue;
            for (var e : children(container)) {
                if (e != nested && !"tcPr".equals(e.getLocalName())) return false;
            }
            container = nested;
        }
        var runs = new ArrayList<Element>();
        var cache = new StringBuilder();
        for (var e : children(container)) {
            switch (e.getLocalName()) {
                case "pPr", "proofErr", "bookmarkStart", "bookmarkEnd" -> { }
                case "r" -> {
                    if (!cachedText(e, cache)) return false;
                    runs.add(e);
                }
                default -> { return false; }
            }
        }
        boolean multiline = switch (attr(child(props, "text"), "multiLine")) {
            case "1", "true", "on" -> true;
            default -> false;
        };
        value = value.replace("\r\n", "\n").replace('\r', '\n');
        if (!multiline) value = value.replace("\n", "");
        // 相同的值保留原有分段和格式。发生变化时 Word 改用 sdtPr/rPr，不沿用旧文字格式。
        // showingPlcHdr 表示缓存的是填写提示。绑定没有值时没有旧数据需要清除。
        if (value.isEmpty() && on(child(props, "showingPlcHdr"))) return true;
        if (value.contentEquals(cache)) return true;
        if (!value.isEmpty()) {
            var doc = content.getOwnerDocument();
            var ns = content.getNamespaceURI();
            if (container == content && runs.isEmpty()
                    && content.getParentNode().getParentNode() instanceof Element parent) {
                switch (parent.getLocalName()) {
                    case "body", "tc", "hdr", "ftr", "footnote", "endnote", "txbxContent" -> {
                        container = doc.createElementNS(ns, "w:p");
                        content.appendChild(container);
                    }
                    case "p", "hyperlink" -> { }
                    default -> { return false; }
                }
            }
            var run = doc.createElementNS(ns, "w:r");
            var original = child(props, "rPr");
            var format = original == null ? doc.createElementNS(ns, "w:rPr") : (Element) original.cloneNode(true);
            run.appendChild(format);
            var date = child(props, "date");
            if (date != null) {
                String script = LanguageDefaults.script(Locale.forLanguageTag(val(child(date, "lid"))));
                if (script.equals("Hans") || script.equals("Hant") || script.equals("Jpan") || script.equals("Hang")) {
                    dateScripts.put(format, script);
                }
            }
            var lines = value.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) run.appendChild(doc.createElementNS(ns, "w:br"));
                var text = doc.createElementNS(ns, "w:t");
                text.setAttributeNS(XMLConstants.XML_NS_URI, "xml:space", "preserve");
                text.setTextContent(lines[i]);
                run.appendChild(text);
            }
            container.insertBefore(run, runs.isEmpty() ? null : Lists.first(runs));
        }
        for (var run : runs) container.removeChild(run);
        return true;
    }

    private static boolean cachedText(Element run, StringBuilder cache) {
        for (var item : children(run)) {
            switch (item.getLocalName()) {
                case "rPr", "lastRenderedPageBreak" -> { }
                case "t" -> cache.append(wordText(item));
                case "tab" -> cache.append('\t');
                case "noBreakHyphen" -> cache.append('\u2011');
                case "softHyphen" -> cache.append('\u00ad');
                case "br", "cr" -> {
                    if (!"textWrapping".equals(or(attr(item, "type"), "textWrapping"))) return false;
                    cache.append('\n');
                }
                default -> { return false; }
            }
        }
        return true;
    }

    public String dateScript(Element format) {
        return dateScripts.getOrDefault(format, "");
    }
}

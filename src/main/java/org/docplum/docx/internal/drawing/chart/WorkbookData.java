package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.ooxml.opc.EmbeddedWorkbook;
import org.docplum.docx.internal.ooxml.opc.WordPackage;
import org.w3c.dom.Element;
import org.xml.sax.Attributes;
import org.xml.sax.helpers.DefaultHandler;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 只补缺失的引用缓存。实际存在的空缓存、稀疏点和原图的格式均不改写。 */
record WorkbookData(Map<Reference, Points> data) {
    private static final WorkbookData EMPTY = new WorkbookData(Map.of());
    private record Reference(String formula, boolean numeric) {}
    private record Points(int count, Map<Integer, String> values) {}

    private static Map<Element, Reference> missing(Element space) {
        var result = new LinkedHashMap<Element, Reference>();
        for (var kind : List.of("num", "str")) {
            var refs = space.getElementsByTagNameNS(space.getNamespaceURI(), kind + "Ref");
            for (int i = 0; i < refs.getLength(); i++) {
                var ref = (Element) refs.item(i);
                var formula = child(ref, "f");
                if (formula != null && child(ref, kind + "Cache") == null && !ChartData.shadowedPieReference(ref)) {
                    result.put(ref, new Reference(formula.getTextContent().strip(), kind.equals("num")));
                }
            }
        }
        return result;
    }

    static WorkbookData read(WordPackage file, String path, Element space, EmbeddedWorkbook embedded) {
        String id = rel(child(space, "externalData"), "id");
        if (embedded == null && id.isEmpty()) return EMPTY;
        var ranges = new LinkedHashMap<Reference, Range>();
        for (var ref : missing(space).values()) {
            var range = Range.parse(ref);
            if (range != null) ranges.putIfAbsent(ref, range);
        }
        if (ranges.isEmpty()) return EMPTY;
        try {
            var book = embedded == null ? file.workbook(path, id, false) : embedded;
            if (book == null) return EMPTY;
            var shared = new HashMap<Integer, List<Slot>>();
            var sheets = new HashMap<String, Sheet>();
            var visible = child(child(space, "chart"), "plotVisOnly");
            boolean visibleOnly = visible == null || on(visible);
            for (var range : ranges.values()) {
                String sheet = book.worksheet(range.sheet);
                if (sheet == null) continue;
                var reader = sheets.computeIfAbsent(sheet, key -> new Sheet(shared, visibleOnly));
                reader.ranges.add(range);
            }
            book.read(sheets);
            if (!shared.isEmpty()) {
                String table = book.sharedStrings();
                if (table != null) book.read(Map.of(table, new Strings(shared)));
            }
            var result = new HashMap<Reference, Points>();
            ranges.forEach((key, range) -> {
                if (!range.values.isEmpty()) {
                    result.put(key, new Points(range.size(), Collections.unmodifiableMap(new TreeMap<>(range.values))));
                }
            });
            return result.isEmpty() ? EMPTY : new WorkbookData(Map.copyOf(result));
        } catch (IOException | IllegalArgumentException ex) {
            file.warn("图表关联的嵌入工作簿不可用，已保留图表缓存。" + ex.getMessage());
            return EMPTY;
        }
    }

    // 按需生成当前布局专有的缓存节点。模型只保留不可变的稀疏值，不保留工作簿或 DOM。
    void apply(Element space) {
        if (data.isEmpty()) return;
        var doc = space.getOwnerDocument();
        String ns = space.getNamespaceURI();
        missing(space).forEach((ref, key) -> {
            var points = data.get(key);
            if (points == null) return;
            var cache = doc.createElementNS(ns, key.numeric ? "numCache" : "strCache");
            var count = doc.createElementNS(ns, "ptCount");
            count.setAttribute("val", Integer.toString(points.count));
            cache.appendChild(count);
            points.values.forEach((index, value) -> {
                var pt = doc.createElementNS(ns, "pt");
                pt.setAttribute("idx", Integer.toString(index));
                var v = doc.createElementNS(ns, "v");
                v.setTextContent(value);
                pt.appendChild(v);
                cache.appendChild(pt);
            });
            ref.appendChild(cache);
        });
    }

    private record Cell(int row, int column) {
        private static final Pattern A1 = Pattern.compile("[$]?([A-Za-z]{1,3})[$]?([1-9][0-9]{0,6})");
        static Cell parse(String address) {
            var match = A1.matcher(address);
            if (!match.matches()) return null;
            int row = Integer.parseInt(match.group(2)), col = 0;
            for (char c : match.group(1).toCharArray()) col = col * 26 + Character.toUpperCase(c) - 'A' + 1;
            return row <= 1048576 && col <= 16384 ? new Cell(row, col) : null;
        }
    }

    private record Range(String sheet, Cell first, Cell last, boolean numeric, Map<Integer, String> values) {
        static Range parse(Reference ref) {
            String formula = ref.formula;
            int bang = formula.lastIndexOf('!');
            if (bang <= 0 || formula.indexOf('[') >= 0 || formula.indexOf(']') >= 0) return null;
            String sheet = formula.substring(0, bang);
            if (sheet.startsWith("'") && sheet.endsWith("'") && sheet.length() > 2) {
                sheet = sheet.substring(1, sheet.length() - 1).replace("''", "'");
            }
            int colon = formula.indexOf(':', bang);
            Cell start = Cell.parse(formula.substring(bang + 1, colon < 0 ? formula.length() : colon));
            Cell end = colon < 0 ? start : Cell.parse(formula.substring(colon + 1));
            // 只接受带工作表名的一行或一列 A1 地址。外部引用、函数、名称、二维区域均不推断。
            if (start == null || end == null || end.row < start.row || end.column < start.column
                    || start.row != end.row && start.column != end.column) return null;
            return new Range(sheet, start, end, ref.numeric, new HashMap<>());
        }
        int size() { return last.row - first.row + last.column - first.column + 1; }
        int index(Cell at) {
            if (at.row < first.row || at.row > last.row || at.column < first.column || at.column > last.column) return -1;
            return at.row - first.row + at.column - first.column;
        }
    }

    private record Slot(Range range, int index) {
        void put(String value) {
            range.values.put(index, value);
        }
    }

    // 仅收集直接字符串或富文本中的 t，不读拼音注音、扩展节点或公式文本。
    private abstract static class Text extends DefaultHandler {
        final StringBuilder text = new StringBuilder();
        int depth, capture;
        boolean saved;

        void resetText() {
            text.setLength(0);
            saved = false;
        }

        // 空 t 或字符串 v 也有值。公式、缺格与未保存的结果均未进入这里。
        void beginValue() {
            saved = true;
            capture = depth;
        }

        @Override public void characters(char[] chars, int offset, int n) {
            if (capture > 0 && capture == depth) text.append(chars, offset, n);
        }
        @Override public void endElement(String uri, String name, String qName) {
            if (capture == depth) capture = 0;
            depth--;
        }
    }

    private static final class Strings extends Text {
        private final Map<Integer, List<Slot>> shared;
        private List<Slot> slots;
        private int index;
        private boolean rich;
        Strings(Map<Integer, List<Slot>> shared) { this.shared = shared; }
        @Override public void startElement(String uri, String name, String qName, Attributes attrs) {
            depth++;
            if (!EmbeddedWorkbook.spreadsheet(uri)) return;
            if (depth == 2 && name.equals("si")) {
                slots = shared.get(index++);
                resetText();
            }
            if (depth == 3) rich = name.equals("r");
            if (slots != null && name.equals("t") && (depth == 3 || depth == 4 && rich)) beginValue();
        }
        @Override public void endElement(String uri, String name, String qName) {
            if (depth == 2 && slots != null) {
                if (saved) {
                    String value = text.toString();
                    for (var slot : slots) slot.put(value);
                }
                slots = null;
            }
            super.endElement(uri, name, qName);
        }
    }

    private static final class Sheet extends Text {
        final List<Range> ranges = new ArrayList<>();
        private final Map<Integer, List<Slot>> shared;
        private final List<Slot> slots = new ArrayList<>();
        private int row, column;
        private String type;
        private final boolean visibleOnly;
        private final BitSet hiddenColumns = new BitSet();
        private boolean sheetData, columns, hiddenRow, rich, inline;
        Sheet(Map<Integer, List<Slot>> shared, boolean visibleOnly) {
            this.shared = shared;
            this.visibleOnly = visibleOnly;
        }

        private static boolean hidden(Attributes attrs) {
            String value = attrs.getValue("hidden");
            return value != null && enabled(value);
        }

        @Override public void startElement(String uri, String name, String qName, Attributes attrs) {
            depth++;
            if (!EmbeddedWorkbook.spreadsheet(uri)) return;
            if (depth == 2) {
                sheetData = name.equals("sheetData");
                columns = visibleOnly && name.equals("cols");
            }
            if (depth == 3 && columns && name.equals("col") && hidden(attrs)) {
                int first = number(attrs.getValue("min"), 0), last = number(attrs.getValue("max"), 0);
                if (first > 0 && last >= first && last <= 16384) hiddenColumns.set(first, last + 1);
            }
            if (!sheetData) return;
            if (depth == 3 && name.equals("row")) {
                row = attrs.getValue("r") == null ? row + 1 : number(attrs.getValue("r"), 0);
                column = 0;
                hiddenRow = visibleOnly && hidden(attrs);
            }
            if (depth == 4 && name.equals("c")) {
                String address = attrs.getValue("r");
                var at = address == null ? new Cell(row, column + 1) : Cell.parse(address);
                if (at == null) return;
                column = at.column;
                if (hiddenRow || hiddenColumns.get(column)) return;
                inline = false;
                type = attrs.getValue("t");
                if (type == null) type = "n";
                for (var range : ranges) {
                    int index = range.index(at);
                    if (index >= 0 && (!range.numeric || type.equals("n"))) slots.add(new Slot(range, index));
                }
                resetText();
            }
            if (slots.isEmpty()) return;
            if (depth == 5) {
                inline = type.equals("inlineStr") && name.equals("is");
                if (name.equals("v") && !type.equals("inlineStr")) beginValue();
            }
            if (depth == 6) rich = name.equals("r");
            if (inline && name.equals("t") && (depth == 6 || depth == 7 && rich)) beginValue();
        }

        @Override public void endElement(String uri, String name, String qName) {
            if (depth == 4 && !slots.isEmpty()) {
                String value = text.toString();
                switch (type) {
                    case "n" -> {
                        if (Double.isFinite(ChartData.numeric(value, Double.NaN))) slots.forEach(slot -> slot.put(value));
                    }
                    case "str", "inlineStr" -> {
                        if (saved) slots.forEach(slot -> slot.put(value));
                    }
                    case "s" -> {
                        int index = number(value, -1);
                        if (index >= 0) shared.computeIfAbsent(index, key -> new ArrayList<>()).addAll(slots);
                    }
                    default -> { /* 错误、缺失或不支持的类型保留空位 */ }
                }
                slots.clear();
            }
            super.endElement(uri, name, qName);
        }
    }
}

package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.typography.shaping.GlyphShape;

import org.apache.fontbox.cff.CFFFont;
import org.apache.fontbox.ttf.OpenTypeFont;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType3Font;

import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.awt.geom.GeneralPath;
import java.awt.geom.PathIterator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * CFF 轮廓与使用专用字符映射的符号不能直接交给 PDFBox 的 Unicode TrueType 子集器。按 PDF Type 3
 * 分组，把所用字形的曲线和文字映射一起写入 PDF。字体权限检查与 TrueType 共用。
 */
final class OutlineSubset {
    private final TrueTypeFont source;
    private final boolean bold;
    private final boolean ligatures;
    private final List<Part> parts = new ArrayList<>();
    private final Map<Integer, Part> assigned = new HashMap<>();
    record Encoded(PDType3Font font, String token, OutlineSubset owner, GlyphShape form) {
        Encoded lengthen(float available) throws IOException {
            return owner.shaped(form.lengthen(owner.source, available));
        }
    }
    private final Map<GlyphShape, Encoded> shaped = new HashMap<>();

    OutlineSubset(TrueTypeFont source, boolean bold) {
        this(source, bold, false);
    }

    private OutlineSubset(TrueTypeFont source, boolean bold, boolean ligatures) {
        this.source = source;
        this.bold = bold;
        this.ligatures = ligatures;
    }

    static OutlineSubset ligatures(TrueTypeFont source, boolean bold) {
        boolean nativeGlyphs = !bold && !(source instanceof OpenTypeFont ot && ot.isPostScript());
        return new OutlineSubset(source, bold, nativeGlyphs);
    }

    PDType3Font font(int cp, int gid) throws IOException {
        Part used = assigned.get(cp);
        if (used != null) return used;
        var part = part();
        part.add(cp, new GlyphShape(List.of(new GlyphShape.Placement(gid, 0, 0)), Character.toString(cp), -1));
        assigned.put(cp, part);
        return part;
    }

    // 连写字母可有首、中、尾等不同字形，多个原字符也可合成一个字形。
    // 内部编码仅供 PDFBox 选取子集中的槽位，ToUnicode 始终指向来源字符。
    Encoded shaped(GlyphShape key) throws IOException {
        var cached = shaped.get(key);
        if (cached != null) return cached;
        var part = part();
        int token = 0xe000 + part.next;
        part.add(token, key);
        var result = new Encoded(part, Character.toString(token), this, key);
        shaped.put(key, result);
        return result;
    }

    private Part part() throws IOException {
        // 0 留给 .notdef，空格使用 32，避免阅读器误判词间距。
        if (parts.isEmpty() || Lists.last(parts).full()) {
            parts.add(new Part(source.getName() + (bold ? "-Bold" : ""), parts.size(), ligatures ? source : null));
        }
        return Lists.last(parts);
    }

    void finish(PDDocument document) throws IOException {
        if (parts.isEmpty()) return;
        var cff = source instanceof OpenTypeFont ot && ot.isPostScript() ? ot.getCFF().getFont() : null;
        for (var part : parts) {
            if (part.latin == null || part.embedded == part) part.write(document, source, cff, bold);
        }
    }

    // 连写字使用子集内部分配的槽位，不能再把槽位号当作原始 Unicode 查找字体。
    static GeneralPath textPath(PDType3Font font, TrueTypeFont source, String text, float size, float spacing)
            throws IOException {
        if (!(font instanceof Part part)) return null;
        var cff = source instanceof OpenTypeFont ot && ot.isPostScript() ? ot.getCFF().getFont() : null;
        var path = new GeneralPath();
        double x = 0, scale = size / 1000d;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            Integer code = part.codes.get(cp);
            if (code == null) return null;
            var form = part.forms[code];
            var transform = new AffineTransform(scale, 0, 0, scale, x, 0);
            path.append(form.outline(source, cff).getPathIterator(transform), false);
            x += form.advance(source) * scale + spacing;
            i += Character.charCount(cp);
        }
        return path;
    }

    // 拉丁连字仍用来源字体的 TrueType 度量。单独的 Type 3 轮廓只含少数字形，
    // 它的实际边界可能没有降部，部分阅读器会把这些字形判作另一行。
    static PDFont outputFont(PDDocument document, PDFont font) throws IOException {
        if (!(font instanceof Part part) || part.latin == null) return font;
        if (part.embedded == null) part.embedded = part.embed(document);
        return part.embedded;
    }

    private static final class LigatureFont extends PDType0Font {
        private final Map<Integer, Integer> glyphIds;

        LigatureFont(COSDictionary dictionary, Map<Integer, Integer> glyphIds) throws IOException {
            super(dictionary);
            this.glyphIds = glyphIds;
        }

        @Override protected byte[] encode(int token) {
            var gid = glyphIds.get(token);
            if (gid == null) throw new IllegalArgumentException("连字未分配到当前子集");
            return encodeGlyphId(gid);
        }
    }

    private static final class Part extends PDType3Font {
        private final TrueTypeFont latin;
        private PDFont embedded;
        private final Map<Integer, Integer> codes = new HashMap<>();
        private final GlyphShape[] forms = new GlyphShape[256];
        private int next = 1;

        Part(String name, int index, TrueTypeFont latin) throws IOException {
            super(dictionary(name + "-" + index));
            this.latin = latin;
        }

        boolean full() { return next > 255 || embedded != null; }

        // 首次绘制时排版已收集同一字体的字形。冻结这一组，后续新增的字形另开子集。
        private PDFont embed(PDDocument document) throws IOException {
            var glyphIds = new HashMap<Integer, Integer>();
            var unicode = new TreeMap<Integer, String>();
            for (var entry : codes.entrySet()) {
                var form = forms[entry.getValue()];
                int gid = Lists.first(form.inks()).gid();
                // 同一字形对应多种来源文字时，保留按来源分别编码的轮廓。
                if (unicode.put(gid, form.text()) != null) return this;
                glyphIds.put(entry.getKey(), gid);
            }
            var subset = PDType0Font.load(document, latin, true);
            subset.addGlyphsToSubset(unicode.keySet());
            subset.subset();
            var dictionary = subset.getCOSObject();
            dictionary.setItem(COSName.TO_UNICODE, stream(document, unicodeMap(unicode, true)));
            return new LigatureFont(dictionary, glyphIds);
        }

        void add(int cp, GlyphShape form) {
            int slot = cp == ' ' ? 32 : next++;
            codes.put(cp, slot);
            forms[slot] = form;
            if (next == 32) next++;
        }

        @Override protected byte[] encode(int unicode) {
            Integer code = codes.get(unicode);
            if (code == null) throw new IllegalArgumentException("字形未分配到当前子集");
            return new byte[]{code.byteValue()};
        }

        private static COSDictionary dictionary(String name) {
            var dict = new COSDictionary();
            dict.setItem(COSName.TYPE, COSName.FONT);
            dict.setItem(COSName.SUBTYPE, COSName.TYPE3);
            dict.setName(COSName.NAME, name);
            dict.setName(COSName.BASE_FONT, name);
            dict.setItem(COSName.RESOURCES, new COSDictionary());
            dict.setItem(COSName.CHAR_PROCS, new COSDictionary());
            dict.setItem(COSName.FONT_MATRIX, array(.001f, 0, 0, .001f, 0, 0));
            dict.setItem(COSName.FONT_BBOX, array(0, 0, 0, 0));
            var encoding = new COSDictionary();
            encoding.setItem(COSName.TYPE, COSName.ENCODING);
            encoding.setItem(COSName.DIFFERENCES, new COSArray());
            dict.setItem(COSName.ENCODING, encoding);
            return dict;
        }

        private void write(PDDocument document, TrueTypeFont source, CFFFont cff, boolean bold) throws IOException {
            var dict = getCOSObject();
            var procs = dict.getCOSDictionary(COSName.CHAR_PROCS);
            var names = dict.getCOSDictionary(COSName.ENCODING).getCOSArray(COSName.DIFFERENCES);
            var box = new Rectangle();
            int last = Math.max(32, next - 1);
            float[] widths = new float[last + 1];
            for (int code = 1; code <= last; code++) {
                var form = forms[code];
                if (form == null) continue;
                int cp = form.text().codePointAt(0);
                var path = form.outline(source, cff);
                var bounds = path.getBounds();
                if (bold && !bounds.isEmpty()) bounds.grow(14, 14);
                box.add(bounds);
                widths[code] = form.advance(source);
                String name = codes.getOrDefault(cp, -1) != code ? "glyph" + code
                        : cp == 32 ? "space" : cp <= 0xffff ? "uni%04X".formatted(cp) : "u%X".formatted(cp);
                names.add(COSInteger.get(code));
                names.add(COSName.getPDFName(name));
                procs.setItem(name, stream(document, outline(path.getPathIterator(null), bounds, widths[code], bold)));
            }
            dict.setItem(COSName.FONT_BBOX, array(box.x, box.y, box.x + box.width, box.y + box.height));
            dict.setInt(COSName.FIRST_CHAR, 0);
            dict.setInt(COSName.LAST_CHAR, last);
            dict.setItem(COSName.WIDTHS, array(widths));
            var unicode = new TreeMap<Integer, String>();
            for (int i = 1; i < forms.length; i++) if (forms[i] != null) unicode.put(i, forms[i].text());
            dict.setItem(COSName.TO_UNICODE, stream(document, unicodeMap(unicode, false)));
        }
    }

    private static COSArray array(float... values) {
        var array = new COSArray();
        for (float val : values) array.add(new COSFloat(val));
        return array;
    }

    private static PDStream stream(PDDocument doc, String content) throws IOException {
        var stream = new PDStream(doc);
        try (var out = stream.createOutputStream(COSName.FLATE_DECODE)) {
            out.write(content.getBytes(StandardCharsets.US_ASCII));
        }
        return stream;
    }

    private static String outline(PathIterator path, Rectangle b, float width, boolean bold) throws IOException {
        var s = new StringBuilder();
        s.append(width).append(" 0 ").append(b.x).append(' ').append(b.y).append(' ')
                .append(b.x + b.width).append(' ').append(b.y + b.height).append(" d1\n");
        // Type 3 不受文本绘制模式 Tr 影响。需要加粗时在字形内用同色描边，圆角避免尖点超出边框。
        if (bold) s.append("28 w 1 j\n");
        float[] coords = new float[6];
        float px = 0, py = 0;
        while (!path.isDone()) {
            char command = switch (path.currentSegment(coords)) {
                case PathIterator.SEG_MOVETO -> 'm';
                case PathIterator.SEG_LINETO -> 'l';
                case PathIterator.SEG_CUBICTO -> 'c';
                case PathIterator.SEG_QUADTO -> {
                    PdfShapes.elevateQuadratic(coords, px, py);
                    yield 'c';
                }
                case PathIterator.SEG_CLOSE -> 'h';
                default -> throw new IOException("字形含无法处理的曲线");
            };
            int count = command == 'c' ? 6 : command == 'h' ? 0 : 2;
            if (count > 0) {
                px = coords[count - 2];
                py = coords[count - 1];
            }
            for (int i = 0; i < count; i++) {
                float v = Math.round(coords[i] * 1000) / 1000f;
                if (v == (int) v) s.append((int) v);
                else s.append(v);
                s.append(' ');
            }
            s.append(command).append('\n');
            path.next();
        }
        s.append(bold ? 'B' : 'f');
        if (path.getWindingRule() == PathIterator.WIND_EVEN_ODD) s.append('*');
        return s.append('\n').toString();
    }

    private static String unicodeMap(Map<Integer, String> unicode, boolean wide) {
        var out = new StringBuilder("""
                /CIDInit /ProcSet findresource begin
                12 dict begin begincmap
                /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
                /CMapName /DocPlum-Docx-UCS def
                /CMapType 2 def
                1 begincodespacerange
                %s
                endcodespacerange
                """.formatted(wide ? "<0000> <FFFF>" : "<00> <FF>"));
        var pairs = new ArrayList<String>();
        var hex = HexFormat.of().withUpperCase();
        for (var entry : unicode.entrySet()) {
            int code = entry.getKey();
            String value = hex.formatHex(entry.getValue().getBytes(StandardCharsets.UTF_16BE));
            String cid = wide ? hex.toHexDigits((short) code) : hex.toHexDigits((byte) code);
            pairs.add("<" + cid + "> <" + value + ">\n");
        }
        for (int i = 0; i < pairs.size(); i += 100) {
            int end = Math.min(i + 100, pairs.size());
            out.append(end - i).append(" beginbfchar\n");
            for (int j = i; j < end; j++) out.append(pairs.get(j));
            out.append("endbfchar\n");
        }
        return out.append("endcmap CMapName currentdict /CMap defineresource pop end end\n").toString();
    }
}

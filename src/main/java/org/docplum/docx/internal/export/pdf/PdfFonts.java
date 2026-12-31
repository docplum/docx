package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.RunFonts;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.typography.breaking.WordSpacing;
import org.docplum.docx.internal.typography.font.FaceMetrics;
import org.docplum.docx.internal.typography.font.FontCatalog;
import org.docplum.docx.internal.typography.font.FontCatalog.Request;
import org.docplum.docx.internal.typography.font.FontFallbacks;
import org.docplum.docx.internal.typography.font.FontIndex;
import org.docplum.docx.internal.typography.font.FontKerning;
import org.docplum.docx.internal.typography.font.FontNames;
import org.docplum.docx.internal.typography.font.MathMetrics;
import org.docplum.docx.internal.typography.font.Sbix;
import org.docplum.docx.internal.typography.font.SymbolCodes;
import org.docplum.docx.internal.typography.shaping.GlyphShape;
import org.docplum.docx.internal.typography.shaping.GlyphShaper;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import org.apache.fontbox.ttf.CmapLookup;
import org.apache.fontbox.ttf.CmapTable;
import org.apache.fontbox.ttf.OpenTypeFont;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.fontbox.ttf.model.GsubData;
import org.apache.fontbox.ttf.model.Language;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType3Font;

import java.io.Closeable;
import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.docplum.docx.internal.typography.font.FontNames.fontKey;

/** 字体和子集仅在当前 PDF 内共享。字宽取自即将写入文件的同一个字体。 */
final class PdfFonts implements Closeable {
    record Glyph(PDFont font, float em, float averageWidth, float ascent, float descent,
                 boolean eastAsian, boolean nativeFace, boolean symbol, boolean proportionalEastAsian,
                 float boldAdvance, boolean simulateBold, boolean simulateItalic,
                 TrueTypeFont source, int id, int scaleUnits, Sbix sbix) implements WordSpacing.Face {
        // w:w 先将 OS/2 的平均字宽按百分比截为整数，再按该比例将单字进宽舍入到设计单位。
        // 字面仍使用原百分比，用字距兑现进宽差。缺少有效度量的字体和独立塑形的字簇不参与。
        float scaleAdjustment(TextStyle style) {
            return scaledAdvance(style, em) - style.advance(em);
        }

        private float scaledAdvance(TextStyle style, float design) {
            if (scaleUnits == 0 || style.scaleX() == 1) return style.advance(design);
            int average = Math.round(averageWidth * scaleUnits);
            int scaled = average * Math.round(100 * style.scaleX()) / 100;
            if (scaled == 0) return style.advance(design);
            long units = Math.round(Math.round(design * scaleUnits) * (double) scaled / average);
            return units * style.fontSize() / scaleUnits;
        }

        // Word 的 EN/EM 空格借横线的设计宽度和模拟粗体增量。PDF 仍写原空格，只调整进宽。
        float fixedSpaceAdjustment(TextStyle style, Glyph face, boolean en) throws IOException {
            int gid = face.nativeFace ? face.referenceGlyph(en ? 0x2013 : 0x2014) : 0;
            if (gid == 0) return scaleAdjustment(style);
            float width = face.designWidth(gid);
            if (face.simulateBold) width += FaceMetrics.syntheticAdvance(face.source.getUnitsPerEm());
            return face.scaledAdvance(style, width) - style.advance(em);
        }

        // 半角平衡时按模拟粗体的全角字宽折半。普通空格本身仍无笔画增量。
        float balancedSpace() throws IOException {
            return simulateBold && eastAsian ? (1 + FaceMetrics.syntheticAdvance(source.getUnitsPerEm())) / 2 : .5f;
        }

        // 字形编号 0 是 OpenType 的 .notdef，不把它作为可复制的 PDF 正文写出。
        boolean missingSymbol() { return id == 0; }

        Glyph shaped(PdfScripts.Cluster cluster, int glyphId) {
            // 选择符只替换字形和进宽。保留基本字符的字距、模拟样式和位图来源。
            if (cluster.variationId() != 0) {
                return new Glyph(cluster.encoded().font(), cluster.advance() + boldAdvance, averageWidth, ascent, descent,
                        eastAsian, nativeFace, symbol, proportionalEastAsian, boldAdvance, simulateBold, simulateItalic,
                        source, cluster.variationId(), scaleUnits, sbix);
            }
            float added = cluster.boldAdvance();
            return new Glyph(cluster.encoded().font(), cluster.advance() + added, averageWidth, ascent, descent,
                    eastAsian, nativeFace, false, proportionalEastAsian, added, added > 0, simulateItalic,
                    source, glyphId, 0, null);
        }

        // 上下留白参与行高，不参与对齐点的选取。这里只取字体原始的升部和降部。
        float baselineOffset(ParagraphStyle.RunAlignment alignment, float size) throws IOException {
            if (alignment == ParagraphStyle.RunAlignment.BASELINE) return 0;
            var h = source.getHorizontalHeader();
            float scale = size / source.getUnitsPerEm();
            return scale * switch (alignment) {
                case TOP -> h.getAscender();
                case CENTER -> (h.getAscender() + h.getDescender()) * .5f;
                case BOTTOM -> h.getDescender() * (eastAsian ? .75f : .5f);
                case BASELINE -> 0;
            };
        }

        float spaceWidth() throws IOException {
            return widthOrSelf(' ');
        }

        // 段落标记只借用当前字面的进宽，不写入子集，也不为虚拟字符触发缺字或换字体。
        float paragraphMarkWidth(boolean cellEnd) throws IOException {
            return widthOrSelf(cellEnd ? '¤' : '¶');
        }

        private float widthOrSelf(int cp) throws IOException {
            int gid = referenceGlyph(cp);
            return gid == 0 ? em : designWidth(gid);
        }

        private int referenceGlyph(int cp) throws IOException {
            return symbol ? 0 : source.getUnicodeCmapLookup().getGlyphId(cp);
        }

        private float designWidth(int gid) throws IOException {
            return (float) source.getAdvanceWidth(gid) / source.getUnitsPerEm();
        }

        float kern(Glyph previous) throws IOException {
            if (previous == null || previous.source() != source || previous.missingSymbol() || missingSymbol()) return 0;
            var table = source.getKerning();
            var pairs = table == null ? null : table.getHorizontalKerningSubtable();
            return pairs == null ? 0 : (float) pairs.getKerning(previous.id(), id) / source.getUnitsPerEm();
        }
    }
    private final PDDocument document;
    private final List<Closeable> files = new ArrayList<>();
    private final List<Face> fonts = new ArrayList<>();
    private final Map<Request, List<Face>> choices = new HashMap<>();
    private final FontKerning kerning = new FontKerning();
    private final Map<TrueTypeFont, MathMetrics> math = new HashMap<>();
    private final Map<ScriptKey, OutlineSubset> singleVariants = new HashMap<>();
    private record ScriptForms(TrueTypeFont font, String script) {}
    private final Map<ScriptForms, GsubData> forms = new HashMap<>();
    private final Map<TrueTypeFont, OutlineSubset> mathAssemblies = new HashMap<>();
    private final Map<TrueTypeFont, OutlineSubset> spaces = new HashMap<>();
    private final Map<TrueTypeFont, FontIndex> indices = new HashMap<>();
    private record ScriptKey(TrueTypeFont font, boolean bold) {}
    private final Map<ScriptKey, PdfScripts> scripts = new HashMap<>();
    private final Map<Request, Map<Integer, Glyph>> cache = new HashMap<>();

    private record ClusterRequest(Request request, String logical, RunFonts run) {}
    private final Map<ClusterRequest, Map<Integer, Glyph>> clusterCache = new HashMap<>();
    final PdfText text = new PdfText(this);

    private final FontFallbacks fontFallbacks;
    private final Set<String> pairedFonts;
    final UnicodeLayout unicode;

    PdfFonts(PDDocument document, FontFallbacks fontFallbacks) {
        this(document, fontFallbacks, Set.of(), UnicodeLayout.select(DocxDocument.UnicodeBackend.AUTO));
    }

    boolean balancedAverage(RunFonts run) {
        return run.singleLatinFace() || run.ascii().equals(run.highAnsi())
                && run.ascii().equalsIgnoreCase(run.eastAsia())
                && !pairedFonts.contains(fontKey(run.ascii()));
    }

    PdfFonts(PDDocument document, FontFallbacks fontFallbacks, Set<String> pairedFonts, UnicodeLayout unicode) {
        this.unicode = unicode;
        this.pairedFonts = pairedFonts;
        this.document = document;
        this.fontFallbacks = fontFallbacks;
    }

    void load(List<FontIndex.Source> supplied) throws IOException {
        for (var candidate : FontCatalog.load(supplied)) fonts.add(new Face(candidate));
    }

    int spacingGlyphs(PdfText.Atom cluster) throws IOException {
        return cluster.glyph() == null ? 1 : kerning.spacingGlyphs(cluster.glyph().source(), cluster);
    }

    float kern(PdfText.Atom left, PdfText.Atom right, boolean openType, boolean ligatures) throws IOException {
        var a = left.glyph();
        var b = right.glyph();
        if (a.source() != b.source() || a.missingSymbol() || b.missingSymbol()) return 0;
        return kerning.adjustment(b.source(), left, right, openType, ligatures);
    }

    MathMetrics math(TextStyle style) throws IOException {
        return math(glyph('+', style).source());
    }

    MathMetrics math(TrueTypeFont face) throws IOException {
        var metrics = math.get(face);
        if (metrics == null) math.put(face, metrics = MathMetrics.read(face));
        return metrics;
    }

    // 原字和变体可以在同一页并存。PDF 内部编码不同，ToUnicode 都指向原来的字符。
    PdfScripts.Cluster mathVariant(String text, TrueTypeFont face, int gid) throws IOException {
        return singleGlyph(text, face, gid);
    }

    PdfScripts.Cluster singleGlyph(String text, TrueTypeFont face, int gid) throws IOException {
        return singleGlyph(text, new ScriptKey(face, false), gid, false);
    }

    private PdfScripts.Cluster singleGlyph(String text, ScriptKey key, int gid, boolean variation) throws IOException {
        var subset = singleVariants.computeIfAbsent(key, k -> OutlineSubset.ligatures(k.font(), k.bold()));
        var form = new GlyphShape(List.of(new GlyphShape.Placement(gid, 0, 0)), text, -1);
        return new PdfScripts.Cluster(text, form.advance(key.font()) / 1000, subset.shaped(form), variation ? gid : 0, false);
    }

    // 同一字形可在同页分别启用不同特性。按脚本取替代表，不改变字体全局的 GSUB 状态。
    int textVariant(int cp, Glyph glyph, RunFonts run, boolean vertical) throws IOException {
        int id = glyph.id();
        boolean bracket = vertical && (cp == '（' || cp == '）');
        boolean digit = cp >= '0' && cp <= '9' && run.openType()
                && (run.numForm().equals("oldStyle") || run.numForm().equals("lining")
                || run.numSpacing().equals("proportional") || run.numSpacing().equals("tabular"));
        if (glyph.simulateBold() || glyph.missingSymbol() || glyph.symbol() || glyph.sbix() != null) return id;
        if (!bracket && !digit) {
            if (!Character.isLetterOrDigit(cp) || unicode.letter(cp) || !glyph.source().getTableMap().containsKey("GSUB"))
                return id;
            var language = unicode.script(cp, run);
            return language.tag().isEmpty() ? id : script(glyph).localGlyph(cp, id, language);
        }
        if (!glyph.nativeFace()) return id;
        var key = new ScriptForms(glyph.source(), bracket ? "hani" : "latn");
        var data = forms.get(key);
        if (data == null) {
            var table = glyph.source().getGsub();
            data = table == null ? GsubData.NO_DATA_FOUND : table.getGsubData(key.script());
            forms.put(key, data);
        }
        if (data == null || data == GsubData.NO_DATA_FOUND) return id;
        int result;
        if (bracket) {
            result = substitute(data, "vrt2", id);
            if (result == id) result = substitute(data, "vert", id);
        } else {
            result = switch (run.numForm()) {
                case "oldStyle" -> substitute(data, "onum", id);
                case "lining" -> substitute(data, "lnum", id);
                default -> id;
            };
            result = switch (run.numSpacing()) {
                case "proportional" -> substitute(data, "pnum", result);
                case "tabular" -> substitute(data, "tnum", result);
                default -> result;
            };
        }
        return result > 0 && result < glyph.source().getNumberOfGlyphs() ? result : id;
    }

    private static int substitute(GsubData data, String tag, int id) {
        if (!data.isFeatureSupported(tag)) return id;
        var feature = data.getFeature(tag);
        var keys = List.of(id);
        return feature.canReplaceGlyphs(keys) ? feature.getReplacementForGlyphs(keys) : id;
    }

    // 多段拼接符号需要整个组合轮廓。单字形 TrueType 子集只能记录一个原字形编号。
    PdfScripts.Cluster mathAssembly(TrueTypeFont face, GlyphShape form) throws IOException {
        var subset = mathAssemblies.computeIfAbsent(face, f -> new OutlineSubset(f, false));
        return new PdfScripts.Cluster(form.text(), form.advance(face) / 1000, subset.shaped(form));
    }

    // 普通空格与不换行空格可能共享字形编号。PDF 的反查表不能给同一编号赋两种字符。
    PDFont spaceSubset(Glyph glyph) throws IOException {
        if (!(glyph.font() instanceof PDType0Font)) return null;
        var face = glyph.source();
        var cmap = face.getUnicodeCmapLookup();
        int id = cmap.getGlyphId(0xA0);
        if (id == 0 || id != cmap.getGlyphId(' ')) return null;
        return spaces.computeIfAbsent(face, source -> new OutlineSubset(source, false)).font(0xA0, id);
    }

    Glyph glyph(int cp, TextStyle style) throws IOException {
        var result = find(cp, style);
        if (result != null) return result;
        if (Model.PrivateSymbol.appliesTo(cp)) {
            return placeholder(style, Model.PrivateSymbol.ADVANCE);
        }
        throw new IOException("未找到字符 U+%04X 的可用字形，请用 --font 指定覆盖该字符的字体".formatted(cp));
    }

    Glyph placeholder(TextStyle style, float em) throws IOException {
        var metrics = glyph(' ', style);
        return new Glyph(metrics.font(), em, metrics.averageWidth(), metrics.ascent(), metrics.descent(),
                false, false, true, false, 0, false, false, metrics.source(), 0, 0, null);
    }

    Glyph find(int cp, TextStyle style) throws IOException {
        return find(cp, style, null);
    }

    // 普通字符和字素的候选顺序相同，缓存隔离。含附标的组合回退不能改变后面的普通基字。
    Glyph find(int cp, TextStyle style, String logical) throws IOException {
        var request = FontCatalog.request(cp, style);
        String name = request.family();
        var glyphs = logical == null ? cache.computeIfAbsent(request, ignored -> new HashMap<>())
                : clusterCache.computeIfAbsent(new ClusterRequest(request, logical, style.fonts()), ignored -> new HashMap<>());
        var cached = glyphs.get(cp);
        if (cached != null || glyphs.containsKey(cp)) return cached;
        var candidates = choices.computeIfAbsent(request, key -> fonts.stream()
                .filter(f -> f.candidate.eligible(key, fontFallbacks))
                .sorted(Comparator.comparing(f -> f.candidate, FontCatalog.order(key, fontFallbacks))).toList());
        String value = Character.toString(cp);
        boolean fontSpecific = Model.PrivateSymbol.appliesTo(cp);
        int required = spacingMark(logical);
        for (var face : candidates) {
            if (required >= 0 && !face.index.mayContain(required)) continue;
            // 同一 F094 在另一字体中可能是无关图案。
            if (fontSpecific && !face.nativeNames.contains(name)) continue;
            int id = face.glyph(cp, request.family(), logical, style);
            if (id == 0) continue;
            if (face.pdf == null && face.outline == null) {
                // 字宽与 Unicode 映射均按单个码点计算。避免 PDFBox 的拉丁合字把 ti、ft 等回读为错误字符。
                var gsub = face.ttf.getGsubData();
                if (gsub != null && gsub != GsubData.NO_DATA_FOUND && gsub.getLanguage() == Language.LATIN) {
                    face.ttf.setEnableGsub(false);
                }
                face.pdf = PDType0Font.load(document, face.ttf, true);
            }
            try {
                boolean bold = style.bold() && face.index.weight() < 600 && face.symbols == null;
                PDFont pdf = face.outline == null ? face.pdf : (bold ? face.boldOutline : face.outline).font(cp, id);
                pdf.encode(value);
                var metrics = FaceMetrics.measure(face.ttf, face.candidate, request, cp, id, bold, face.eastAsianLeading);
                var glyph = new Glyph(pdf, metrics.advance(), metrics.average(), metrics.above(), metrics.below(),
                        face.eastAsian, face.nativeNames.contains(name), face.symbols != null,
                        face.proportionalEastAsian, metrics.boldAdvance(),
                        bold, style.italic() && !face.index.italic() && face.symbols == null, face.ttf, id,
                        metrics.scaleUnits(), face.index.sbix());
                glyphs.put(cp, glyph);
                return glyph;
            } catch (IllegalArgumentException ignored) {
                // 有 Unicode 映射但不能被当前 PDF 字体编码。
            }
        }
        glyphs.put(cp, null);
        return null;
    }

    // 可独立占位且无法规范合成或分解的双码点组合，缺少附标区间的字面无需加载。
    // 分解元音、异体选择符及复杂字素仍交给实际塑形器验证。
    private static int spacingMark(String logical) {
        if (logical == null) return -1;
        int offset = Character.charCount(logical.codePointAt(0));
        if (offset == logical.length()) return -1;
        int mark = logical.codePointAt(offset);
        return Character.getType(mark) == Character.COMBINING_SPACING_MARK
                && offset + Character.charCount(mark) == logical.length()
                && Normalizer.isNormalized(logical, Normalizer.Form.NFC)
                && Normalizer.isNormalized(logical, Normalizer.Form.NFKD) ? mark : -1;
    }

    private final class Face {
        final FontIndex index;
        TrueTypeFont ttf;
        final FontCatalog.Candidate candidate;
        final Set<String> nativeNames;
        boolean eastAsian, proportionalEastAsian, eastAsianLeading;
        CmapLookup cmap;
        PDType0Font pdf;
        OutlineSubset outline, boldOutline;
        Map<Integer, Integer> symbols;
        boolean unavailable;
        // 不同字重的请求可能再次尝试同一张备用字表。缺字记录仅在当前 PDF 内有效。
        final Set<Integer> absent = new HashSet<>();

        Face(FontCatalog.Candidate candidate) {
            this.candidate = candidate;
            index = candidate.index();
            nativeNames = index.names();
        }

        // Windows 符号表使用 F000 私用区。按实际字形编号取轮廓，PDF 的文字映射仍使用通用字符。
        private static Map<Integer, Integer> symbols(TrueTypeFont font, Set<String> names) throws IOException {
            String family = null;
            for (var name : FontNames.SYMBOL_FONTS) {
                if (names.contains(fontKey(name))) family = name;
            }
            if (family == null) return null;
            var map = font.getCmap().getSubtable(CmapTable.PLATFORM_WINDOWS, CmapTable.ENCODING_WIN_SYMBOL);
            if (map == null) return null;
            var lookup = new HashMap<Integer, Integer>();
            for (int code = 0xf020; code <= 0xf0ff; code++) {
                String value = SymbolCodes.symbol(family, code);
                int gid = map.getGlyphId(code);
                if (gid <= 0) continue;
                lookup.put(code, gid);
                if (!value.isEmpty()) lookup.putIfAbsent(value.codePointAt(0), gid);
                // 正文和复选框缓存也可能直接保存符号字节。只有该字体的符号表确有
                // 对应字形才登记别名，未映射的可打印文字仍可走普通字体回退。
                int index = code - 0xf000;
                if (index != 0x7f && index != 0xa0 && index != 0xad) lookup.putIfAbsent(index, gid);
            }
            return lookup;
        }

        int glyph(int cp, String family, String logical, TextStyle style) throws IOException {
            if (unavailable || !index.mayContain(cp) || absent.contains(cp)) return 0;
            boolean fresh = ttf == null;
            if (fresh) {
                if (symbols != null && (!nativeNames.contains(family) || !symbols.containsKey(cp))) return 0;
                try {
                    if (!open(cp, family)) return 0;
                } catch (IOException problem) {
                    if (candidate.strict()) {
                        throw new IOException("为 U+%04X 加载指定字体 %s 失败（%s）".formatted(cp, index.path(),
                                problem.getMessage()), problem);
                    }
                    unavailable = true;
                    return 0;
                }
            }
            // 只有通过完整字素核验的字体才归本文档持有。否则释放试开的字体及其轮廓，
            // 后续普通基字仍可重新选择这个候选。
            boolean accepted = false;
            try {
                int id = symbols == null ? cmap.getGlyphId(cp) : nativeNames.contains(family) ? symbols.getOrDefault(cp, 0) : 0;
                if (id == 0 || logical != null && !covers(logical, style, fresh)) return 0;
                if (fresh) {
                    files.add(ttf);
                    indices.put(ttf, index);
                }
                accepted = true;
                return id;
            } finally {
                if (fresh && !accepted) {
                    var rejected = ttf;
                    ttf = null;
                    cmap = null;
                    outline = boldOutline = null;
                    rejected.close();
                }
            }
        }

        private boolean covers(String logical, TextStyle style, boolean fresh) throws IOException {
            for (int i = Character.charCount(logical.codePointAt(0)); i < logical.length();) {
                int cp = logical.codePointAt(i);
                i += Character.charCount(cp);
                if (UnicodeLayout.variationSelector(cp) || Character.getType(cp) == Character.FORMAT) continue;
                if (symbols != null) return false;
                if (cmap.getGlyphId(cp) == 0) {
                    if (fresh) {
                        try (var probe = new GlyphShaper(index, ttf, unicode)) {
                            return probe.covers(logical, style.fonts());
                        }
                    }
                    var key = new ScriptKey(ttf, style.bold() && index.weight() < 600);
                    return script(key).covers(logical, style.fonts());
                }
            }
            return true;
        }

        // FontBox 解析每个集合成员时要读取轮廓数据。只保留真正参加排版的字体。
        private boolean open(int cp, String family) throws IOException {
            var font = index.open();
            try {
                var os = font.getOS2Windows();
                if (os != null && !FontIndex.canSubset(os.getFsType())) {
                    throw new IOException("字体不允许嵌入子集 " + index.path());
                }
                symbols = symbols(font, nativeNames);
                if (symbols == null) {
                    cmap = font.getUnicodeCmapLookup();
                    if (cmap.getGlyphId(cp) == 0) {
                        absent.add(cp);
                        return false;
                    }
                } else if (!nativeNames.contains(family) || !symbols.containsKey(cp)) return false;
                // 显式指定的旧 TrueType 字库可能只有轮廓而没有 OS/2。保留所选字面，
                // 用已有的 Type 3 轮廓和 Unicode 映射，避免交给要求 OS/2 的 TrueType 子集器。
                if (symbols != null || font instanceof OpenTypeFont ot && ot.isPostScript()
                        || os == null && candidate.strict()) {
                    outline = new OutlineSubset(font, false);
                    boldOutline = new OutlineSubset(font, true);
                } else if (os == null) {
                    // 非显式选用时仍按原有目录和系统字体顺序尝试下一个候选项。
                    throw new IOException("TrueType 字体缺少嵌入所需的 OS/2 表 " + index.path());
                }
                // 根据实际字库识别中日韩字体。扩展 B 字库不一定包含基本区的“一”。
                eastAsian = cmap != null && (cmap.getGlyphId(0x4e00) > 0 && cmap.getGlyphId(0x65e5) > 0
                        || nativeNames.contains("simsunextb"));
                // 有些韩文字体不含汉字。OS/2 的韩文音节位（56）和音节区两端只决定行框留白，
                // 不据此改变字距、网格和标点的既有判定。
                eastAsianLeading = eastAsian || cmap != null && os != null && (os.getUnicodeRange2() & (1L << 24)) != 0
                        && cmap.getGlyphId('가') > 0 && cmap.getGlyphId('힣') > 0;
                // 用东亚角括号的实际进宽识别比例排印。某些字体的韩文音节本身仍恰好占一格。
                int corner = eastAsian ? cmap.getGlyphId('「') : 0;
                proportionalEastAsian = corner != 0 && font.getAdvanceWidth(corner) < font.getUnitsPerEm();
                ttf = font;
                return true;
            } finally {
                if (ttf == null) {
                    cmap = null;
                    font.close();
                }
            }
        }
    }

    PdfScripts.Cluster variation(String value, Glyph glyph, RunFonts run) throws IOException {
        int id = glyph.symbol() ? glyph.id() : script(glyph).variationGlyph(value, glyph.id(), run);
        // Type 3 的模拟粗体需要在轮廓里描边。TrueType 继续由绘制端加粗。
        var key = new ScriptKey(glyph.source(), glyph.simulateBold() && glyph.font() instanceof PDType3Font);
        return singleGlyph(value, key, id, true);
    }

    List<PdfScripts.Cluster> shape(String value, Glyph glyph, RunFonts run, boolean rtl, boolean kern) throws IOException {
        // 普通单字变体用所选字形的 hmtx 度量。蒙古文等连写文字和附标即使只有两个码点也需完整塑形。
        if (UnicodeLayout.variationSelector(value.codePointBefore(value.length()))
                && value.codePointCount(0, value.length()) == 2 && !unicode.continuation(value.codePointAt(0))) {
            return List.of(variation(value, glyph, run));
        }
        // 独立字素沿用原字面的模拟粗体度量。上下文连写沿用塑形器的笔尖位置，不能拉开接笔。
        float added = rtl || unicode.continuation(value.codePointAt(0)) ? 0 : glyph.boldAdvance();
        return script(glyph).shape(value, run, rtl, kern, added);
    }

    // 异字号或异字面的非占位附标要保留自己的轮廓。若字体提供的是独立占位字形，
    // 把其字位中心与基字对齐。原本零宽的附标保留字体提供的负侧承。
    PdfScripts.Cluster attachedMark(int cp, Glyph glyph, float base, TextStyle style) throws IOException {
        float offset = glyph.em() > 0 ? -(glyph.em() + base / style.advance(1)) / 2 : 0;
        return script(glyph).attachedMark(cp, glyph.id(), offset);
    }

    List<PdfScripts.Ligature> ligatures(String word, Glyph glyph, RunFonts run) throws IOException {
        return script(glyph).ligatures(word, run);
    }

    boolean usedShapingFallback() {
        return scripts.values().stream().anyMatch(PdfScripts::usedFallback);
    }

    private PdfScripts script(Glyph glyph) throws IOException {
        return script(new ScriptKey(glyph.source(), glyph.simulateBold()));
    }

    private PdfScripts script(ScriptKey key) throws IOException {
        var script = scripts.get(key);
        if (script == null) {
            script = new PdfScripts(indices.get(key.font()), key.font(), key.bold(), unicode);
            files.add(script);
            scripts.put(key, script);
        }
        return script;
    }

    void finish() throws IOException {
        for (var script : scripts.values()) script.finish(document);
        for (var subset : singleVariants.values()) subset.finish(document);
        for (var subset : mathAssemblies.values()) subset.finish(document);
        for (var subset : spaces.values()) subset.finish(document);
        for (var face : fonts) {
            if (face.outline == null) continue;
            face.outline.finish(document);
            face.boldOutline.finish(document);
        }
    }

    @Override public void close() throws IOException {
        IOException error = null;
        for (Closeable file : Lists.reversed(files)) {
            try {
                file.close();
            } catch (IOException ex) {
                if (error == null) error = ex;
                else error.addSuppressed(ex);
            }
        }
        if (error != null) throw error;
    }
}

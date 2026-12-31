package org.docplum.docx.internal.ooxml.styles;

import org.docplum.docx.DocxDocument.OpenOptions;
import org.docplum.docx.FallbackLayout;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.effects.DrawingPaint;
import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.layout.pagination.PageOrnament;
import org.docplum.docx.internal.layout.table.BorderRules;
import org.docplum.docx.internal.math.EquationReader;
import org.docplum.docx.internal.model.Equation;
import org.docplum.docx.internal.model.Model.Border;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Marker;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.drawing.Anchor.Axis;
import org.docplum.docx.internal.model.drawing.Anchor.Wrap;
import org.docplum.docx.internal.model.section.LanguageDefaults;
import org.docplum.docx.internal.model.section.LayoutDefaults;
import org.docplum.docx.internal.model.section.Section.LineNumbers;
import org.docplum.docx.internal.model.section.Section.PageBorders;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.ParagraphStyle.BottomHyphen;
import org.docplum.docx.internal.model.text.ParagraphStyle.CharGrid;
import org.docplum.docx.internal.model.text.ParagraphStyle.Hyphenation;
import org.docplum.docx.internal.model.text.ParagraphStyle.CellFrame;
import org.docplum.docx.internal.model.text.ParagraphStyle.LineLimits;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphBorders;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphFrame;
import org.docplum.docx.internal.model.text.ParagraphStyle.CharacterSpacingControl;
import org.docplum.docx.internal.model.text.ParagraphStyle.Punctuation;
import org.docplum.docx.internal.model.text.ParagraphStyle.RunAlignment;
import org.docplum.docx.internal.model.text.ParagraphStyle.Tab;
import org.docplum.docx.internal.model.text.RunFonts;
import org.docplum.docx.internal.model.text.RunFonts.RunLanguages;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Capitals;
import org.docplum.docx.internal.model.text.TextStyle.Decoration;
import org.docplum.docx.internal.model.text.TextStyle.Emphasis;
import org.docplum.docx.internal.ooxml.Tables;
import org.docplum.docx.internal.ooxml.WordReader;
import org.docplum.docx.internal.ooxml.forms.ContentControls;
import org.docplum.docx.internal.ooxml.numbering.Numbering;
import org.docplum.docx.internal.typography.breaking.HyphenationRules;
import org.docplum.docx.internal.typography.eastasia.PunctuationPairs;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static org.docplum.docx.internal.model.PageUnits.gridHeight;
import static org.docplum.docx.internal.model.PageUnits.indentPoints;
import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;
import static org.docplum.docx.internal.ooxml.WordReader.edgeBlock;
import static org.docplum.docx.internal.ooxml.WordReader.neighbor;
import static org.docplum.docx.internal.ooxml.Xml.*;
import static org.docplum.docx.internal.ooxml.styles.ParagraphProperties.directProperty;
import static org.docplum.docx.internal.typography.font.FontNames.fontKey;

public final class Styles {
    private static final Pattern HEADING = Pattern.compile("(?i)(?:heading|标题)\\s*([1-9])");
    private static final Pattern TOC = Pattern.compile("(?i)(?:(?:toc|目录)\\s*[1-9]|table\\s*of\\s*figures|图表目录)");
    private final StyleSheet styles;
    private final DrawingTheme drawingTheme;
    private final UnicodeLayout unicode;
    private final RunLanguages drawingLanguages;
    private final Map<String, String> fonts = new HashMap<>();
    private final Element docDefaults, mapping;
    private final Map<String, WebDivision> divisions;
    private final ContentControls controls;
    private final List<Element> themeLines, themeFills, themeBackgrounds, themeEffects;

    private final float defaultTab;
    private final Hyphenation hyphenation;
    private final BottomHyphen bottomHyphen;
    private final boolean hangingTab;
    private final boolean numberingTab;
    private final CharacterSpacingControl characterSpacing;
    private final Map<PunctuationPairs, LineLimits> lineLimits;
    private final boolean strictFirstAndLastChars;
    private final boolean punctuationKerning;
    private final String eastLanguage;
    private final boolean eastAsianWestern;
    private final boolean fallbackEastLayout;
    private final boolean inferRunLayout;
    private final boolean adjustLineHeightInTable;
    private final boolean topAlignFloatingCells;
    private final boolean missingParagraphDefaults, missingRunDefaults;
    private final boolean addSpacing;
    private final boolean splitPageMark;
    private final float baseSize, defaultSize, indentUnit;
    private final boolean legacyLayout;
    private final boolean alignTablesRowByRow;
    private final int compatibility;
    private final boolean openType, overrideTableStyle;
    private final boolean keepFloatingTables;
    private final boolean eastAsianLayout, eastSpacing;
    private final boolean balanceSpaces, fixedHangul;
    private final HashSet<String> pairedFonts = new HashSet<>();
    private final boolean spaceForUnderline;
    private final boolean expandManualLine;
    private final boolean underlineTrailing;
    private final boolean alternateKinsoku;
    private final boolean excludeHeader, excludeFooter;
    private final String mathFont;
    private final String mathAlignment;
    private final boolean smallFractions;
    private final Equation.Wrapping mathWrapping;
    private final String integralLimits, naryLimits;

    private final LayoutDefaults fallback;
    private final String defaultLatin, defaultEast, defaultComplex;

    public void notePairedFont(String family) { pairedFonts.add(fontKey(family)); }
    public Set<String> pairedFonts() { return Set.copyOf(pairedFonts); }

    public LayoutDefaults fallback() { return fallback; }
    public boolean legacyLayout() { return legacyLayout; }
    public boolean topAlignFloatingCells() { return topAlignFloatingCells; }
    public boolean alignTablesRowByRow() { return alignTablesRowByRow; }
    public boolean originalDrawingAxes() { return compatibility < 14; }
    public boolean keepFloatingTables() { return keepFloatingTables; }
    public boolean balanceSpaces() { return balanceSpaces; }
    public boolean expandManualLine() { return expandManualLine; }
    public String mathFont() { return mathFont; }
    public String mathAlignment() { return mathAlignment; }
    public boolean smallFractions() { return smallFractions; }
    public Equation.Wrapping mathWrapping() { return mathWrapping; }
    public String integralLimits() { return integralLimits; }
    public String naryLimits() { return naryLimits; }

    public Styles(Element root, Element theme, Element settings, Element fontTable, LayoutDefaults noPaper,
                  Element template, ContentControls controls, OpenOptions options, Element web, NodeList divIds,
                  UnicodeLayout unicode) {
        this.unicode = unicode;
        this.controls = controls;
        divisions = WebDivision.read(web, divIds);
        var math = child(settings, "mathPr");
        mathFont = EquationReader.option(math, "mathFont", "Cambria Math");
        mathAlignment = EquationReader.option(math, "defJc", "centerGroup");
        mathWrapping = EquationReader.wrapping(math);
        smallFractions = child(math, "smallFrac") != null && enabled(EquationReader.option(math, "smallFrac", "1"));
        integralLimits = EquationReader.option(math, "intLim", "subSup");
        naryLimits = EquationReader.option(math, "naryLim", "undOvr");
        float tab = pt(val(child(settings, "defaultTabStop")), 36);
        defaultTab = tab >= 0 ? tab : 36;
        characterSpacing = switch (val(child(settings, "characterSpacingControl"))) {
            case "compressPunctuation" -> CharacterSpacingControl.COMPRESS_PUNCTUATION;
            case "compressPunctuationAndJapaneseKana" -> CharacterSpacingControl.COMPRESS_PUNCTUATION_AND_JAPANESE_KANA;
            default -> CharacterSpacingControl.DO_NOT_COMPRESS;
        };
        strictFirstAndLastChars = on(child(settings, "strictFirstAndLastChars"));
        lineLimits = lineLimits(settings, strictFirstAndLastChars);
        // MS-DOCX §2.3.5。未声明 compatibilityMode（含空 compat 或没有 settings）时使用 12。
        int compatibility = 12;
        // MS-DOCX §2.3.3 记为缺省关闭。Word 实测兼容模式 15 缺省开启，显式值优先。
        Boolean useOpenType = null, overrideTable = null;
        boolean allowBottom = false, moveLine = true;
        for (var setting : children(child(settings, "compat"))) {
            if ("compatibilityMode".equals(attr(setting, "name"))) compatibility = number(val(setting), 12);
            if (!"http://schemas.microsoft.com/office/word".equals(attr(setting, "uri"))) continue;
            switch (attr(setting, "name")) {
                case "enableOpenTypeFeatures" -> useOpenType = on(setting);
                case "overrideTableStyleFontSizeAndJustification" -> overrideTable = on(setting);
                case "allowHyphenationAtTrackBottom" -> allowBottom = on(setting);
                case "useWord2013TrackBottomHyphenation" -> moveLine = on(setting);
            }
        }
        legacyLayout = compatibility < 15;
        alignTablesRowByRow = legacyLayout && on(child(child(settings, "compat"), "alignTablesRowByRow"));
        // Word 2013 起不再使用旧的断字区。旧模式省略 hyphenationZone 时为 360 twip。
        hyphenation = on(child(settings, "autoHyphenation")) ? new Hyphenation(
                legacyLayout ? Math.max(0, pt(val(child(settings, "hyphenationZone")), 18)) : 0,
                Math.max(0, number(val(child(settings, "consecutiveHyphenLimit")), 0)),
                !on(child(settings, "doNotHyphenateCaps"))) : null;
        // 显式软连字符也受页底选项控制，不依赖自动断字词典。
        bottomHyphen = legacyLayout || allowBottom ? BottomHyphen.ALLOW
                : moveLine ? BottomHyphen.MOVE_LINE : BottomHyphen.MOVE_WORD;
        this.compatibility = compatibility;
        openType = useOpenType == null ? !legacyLayout : useOpenType;
        overrideTableStyle = overrideTable == null ? !legacyLayout : overrideTable;
        hangingTab = !legacyLayout || !on(child(child(settings, "compat"), "noTabHangInd"));
        numberingTab = !legacyLayout || !on(child(child(settings, "compat"), "doNotUseIndentAsNumberingTabStop"));
        spaceForUnderline = on(child(child(settings, "compat"), "spaceForUL"));
        splitPageMark = legacyLayout && on(child(child(settings, "compat"), "splitPgBreakAndParaMark"));
        addSpacing = on(child(child(settings, "compat"), "doNotUseHTMLParagraphAutoSpacing"));
        topAlignFloatingCells = legacyLayout && on(child(child(settings, "compat"), "doNotVertAlignCellWithSp"));
        adjustLineHeightInTable = on(child(child(settings, "compat"), "adjustLineHeightInTable"));
        excludeHeader = on(child(settings, "bordersDoNotSurroundHeader"));
        excludeFooter = on(child(settings, "bordersDoNotSurroundFooter"));
        docDefaults = child(root, "docDefaults");
        mapping = child(settings, "clrSchemeMapping");
        var runDefaults = child(docDefaults, "rPrDefault");
        missingRunDefaults = runDefaults == null;
        var defaultRun = child(runDefaults, "rPr");
        var language = child(defaultRun, "lang");
        String western = attr(language, "val");
        var locale = Locale.forLanguageTag(western);
        // Word 以文档默认西文语言判断 DE、DN 两端是否异类，不用 eastAsia 或段、文字块语言。
        // forLanguageTag 会截去非法后缀，仅对完整识别的东亚标签启用。
        eastAsianWestern = LanguageDefaults.eastAsian(LanguageDefaults.script(locale))
                && western.equalsIgnoreCase(locale.toLanguageTag());
        drawingLanguages = new RunLanguages(western, attr(language, "eastAsia"), attr(language, "bidi"), true);
        var compat = child(settings, "compat");
        // 仅在兼容开关明确启用时，才把文字装饰延伸到行尾空格。
        underlineTrailing = on(child(compat, "ulTrailSpace"));
        expandManualLine = !on(child(compat, "doNotExpandShiftReturn"));
        alternateKinsoku = on(child(compat, "useAltKinsokuLineBreakRules"));
        keepFloatingTables = on(child(compat, "doNotBreakWrappedTables"));

        // Word 区分缺失的 pPrDefault 和显式空节点。实测前者与自动行距 278/240、段后 8 磅一致，
        // 已声明的样式、表格和直接格式可分别覆盖这两项。
        missingParagraphDefaults = child(docDefaults, "pPrDefault") == null;
        themeLines = children(find(theme, "lnStyleLst"));
        themeFills = children(find(theme, "fillStyleLst"));
        themeBackgrounds = children(find(theme, "bgFillStyleLst"));
        themeEffects = children(find(theme, "effectStyleLst"));
        styles = new StyleSheet(root, template);
        // 默认字符属性缺失时，默认段落样式也可能已经声明东亚字体和语言。
        var eastFonts = child(defaultRun, "rFonts");
        if (missingRunDefaults && child(compat, "useFELayout") == null) {
            var normal = child(styles.originalParagraph(), "rPr");
            if (PunctuationPairs.forLanguage(attr(child(normal, "lang"), "eastAsia")) != PunctuationPairs.OTHER) {
                eastFonts = child(normal, "rFonts");
            }
        }
        eastAsianLayout = eastAsianLayout(compat, eastFonts, fontTable);
        // Word 仅在东亚版式或省略 rPrDefault 的隐式主题下平衡空格、收紧标点。
        // 显式空节点不会启用这两项。西文字偶距独立按文字属性处理。
        eastSpacing = eastAsianLayout || missingRunDefaults;
        balanceSpaces = eastSpacing && on(child(compat, "balanceSingleByteDoubleByteWidth"));
        fixedHangul = legacyLayout && balanceSpaces && on(child(compat, "displayHangulFixedWidth"));
        punctuationKerning = eastSpacing && !on(child(settings, "noPunctuationKerning"));
        // 空的 rPrDefault 取消隐式主题引用。此时不可把字体主题语言当成段落文字语言。
        String themeLanguage = attr(child(settings, "themeFontLang"), "eastAsia");
        String declared = or(attr(language, "eastAsia"), !missingRunDefaults && defaultRun == null ? "" : themeLanguage);
        // 空的 rPrDefault 只取消隐式主题，不影响正文显式设置的语言和字体。
        inferRunLayout = defaultRun == null && !eastAsianLayout && declared.isEmpty();
        Locale eastAsianLocale = options.eastAsianLocale();
        fallbackEastLayout = eastAsianLocale != null && declared.isEmpty() && themeLanguage.isEmpty()
                && !eastAsianLayout && child(compat, "useFELayout") == null && lineLimits.isEmpty()
                && !strictFirstAndLastChars;
        eastLanguage = fallbackEastLayout ? eastAsianLocale.toLanguageTag() : declared;
        fallback = styles.defaultStyle("paragraph") == null && child(defaultRun, "sz") == null
                && child(defaultRun, "szCs") == null ? noPaper : null;
        var palette = new HashMap<String, String>();
        for (var e : children(find(theme, "clrScheme"))) {
            for (var color : children(e)) {
                var hex = color(or(attr(color, "lastClr"), attr(color, "val")), "");
                if (!hex.isEmpty()) palette.put(e.getLocalName(), hex);
            }
        }
        var languages = child(settings, "themeFontLang");
        String latinScript = themeScript(languages, "val");
        String eastScript = themeScript(languages, "eastAsia");
        // 显式的 majorBidi/minorBidi 也能出现在西文字体槽，按主题语言查补充字体。
        String bidiScript = themeScript(languages, "bidi");
        for (String group : List.of("major", "minor")) {
            var set = find(theme, group + "Font");
            String latin = attr(child(set, "latin"), "typeface");
            String east = attr(child(set, "ea"), "typeface");
            String bidi = attr(child(set, "cs"), "typeface");
            String hans = "";
            for (var entry : children(set)) {
                String script = attr(entry, "script");
                if (script.isEmpty()) continue;
                String family = attr(entry, "typeface");
                if (!family.isEmpty()) fonts.put(group + "/" + script, family);
                // 文档主题语言可选择补充字体。仅由调用方提供的地区不能改写已填的主题字体。
                if (script.equals(bidiScript) && (bidi.isEmpty() || !attr(languages, "bidi").isEmpty())) {
                    bidi = or(family, bidi);
                }
                if (script.equals(eastScript) && (east.isEmpty() || fallback != null && !attr(languages, "eastAsia").isEmpty())) {
                    east = or(family, east);
                }
                if (script.equals("Hans")) hans = family;
            }
            // 有纸张设置时也应按文档声明的东亚主题语言填补空的 a:ea。无匹配项才沿用原候选。
            if (east.isEmpty() && (eastScript.isEmpty() || fallback == null)) east = hans;
            // 正文和文本框的西文主题槽按文档语言选择补充字体。图表的 +mn-lt、+mj-lt
            // 使用绘图主题自身的 latin，缺少默认样式和纸张时沿用调用方的地区回退。
            String wordLatin = fonts.getOrDefault(group + "/" + latinScript, latin);
            fonts.put(group + "Ascii", wordLatin);
            fonts.put(group + "HAnsi", wordLatin);
            fonts.put(group + "Latin", fallback == null ? latin : wordLatin);
            fonts.put(group + "EastAsia", east);
            fonts.put(group + "Bidi", bidi);
        }
        drawingTheme = new DrawingTheme(palette, fonts);
        // 纸张只决定调用方的回退配置能否生效。内置正文样式由 rPrDefault 的有无决定。
        // 缺少整个节点时，Word 隐式引用主题的正文字体。空节点仍允许各层明示引用主题。
        if (!missingRunDefaults && (fallback == null || !fallback.hasFontOverride())) {
            defaultLatin = defaultComplex = "Times New Roman";
            defaultEast = "宋体";
        } else {
            defaultLatin = or(missingRunDefaults ? fonts.get("minorAscii") : "",
                    fallback == null ? FallbackLayout.WORD.fontFamily() : fallback.fontFor(latinScript, "ascii"));
            defaultEast = or(missingRunDefaults ? fonts.get("minorEastAsia") : "",
                    fallback == null ? "宋体" : fallback.fontFor(eastScript, "eastAsia"));
            defaultComplex = or(missingRunDefaults ? fonts.get("minorBidi") : "",
                    fallback == null ? "Times New Roman" : fallback.fontFor(bidiScript, "cs"));
        }
        float builtInSize = missingRunDefaults ? FallbackLayout.WORD.fontSizePt() : 10;
        baseSize = fallback == null ? builtInSize : fallback.sizeOr(builtInSize);
        var normal = text(styles.defaultId("paragraph"), CellStyle.NONE);
        defaultSize = normal.size();
        // 左右字符缩进使用正文样式的全角进宽。这里计入字距，节网格的基准仍是字号。
        indentUnit = defaultSize + normal.tracking() * (balanceSpaces ? 2 : 1);
    }

    private static Map<PunctuationPairs, LineLimits> lineLimits(Element settings, boolean strictJapanese) {
        var limits = new HashMap<PunctuationPairs, LineLimits>();
        for (var e : children(settings)) {
            boolean before = "noLineBreaksBefore".equals(e.getLocalName());
            if (!before && !"noLineBreaksAfter".equals(e.getLocalName())) continue;
            var language = PunctuationPairs.forLanguage(attr(e, "lang"));
            if (language == PunctuationPairs.OTHER || strictJapanese && language == PunctuationPairs.JAPANESE) continue;
            // Word 在指定任一侧时整组使用自定义字符，另一侧未填则为空。日文严格模式优先。
            var old = limits.getOrDefault(language, LineLimits.EMPTY);
            limits.put(language, before ? new LineLimits(val(e), old.after()) : new LineLimits(old.before(), val(e)));
        }
        return Map.copyOf(limits);
    }

    // 主题语言属于文档。只有启用回退版式时才用调用方地区补缺。
    private String themeScript(Element languages, String attribute) {
        String tag = attr(languages, attribute);
        if (!tag.isEmpty()) return LanguageDefaults.script(Locale.forLanguageTag(tag));
        return fallback == null ? "" : fallback.script(attribute.equals("bidi") ? "cs" : attribute);
    }

    // 缺少文档默认字符属性时，正文的东亚字体或语言也能启用本段自动间距。
    // 同段混用不同语言时不将其中一个提升到段落的禁排、标点规则。
    private static final class RunHints {
        boolean spacing;
        boolean mixed;
        String language = "";

        void collect(Element parent) {
            for (var part : WordReader.content(parent)) {
                switch (part.getLocalName()) {
                    case "hyperlink", "fldSimple" -> collect(part);
                    case "r" -> {
                        if (child(part, "t") == null) continue;
                        var props = child(part, "rPr");
                        if (on(child(props, "vanish"))) continue;
                        String tag = attr(child(props, "lang"), "eastAsia");
                        if (!tag.isEmpty()) {
                            if (!language.isEmpty() && !language.equalsIgnoreCase(tag)) mixed = true;
                            language = tag;
                        }
                        if (!spacing) spacing = PunctuationPairs.forLanguage(tag) != PunctuationPairs.OTHER
                                || eastAsianLayout(null, child(props, "rFonts"), null);
                    }
                }
            }
        }
    }

    // 仅直接设定某个 run 的字体并不足以启用文档级东亚布局。
    private static boolean eastAsianLayout(Element compat, Element fonts, Element table) {
        for (var flag : children(compat)) {
            if (flag.getLocalName().equals("compatSetting")) break;
            if (flag.getLocalName().equals("useFELayout") && on(flag)) return true;
        }
        String theme = attr(fonts, "eastAsiaTheme");
        if (!theme.isEmpty()) return theme.endsWith("EastAsia");
        String family = fontKey(attr(fonts, "eastAsia"));
        if (family.isEmpty()) return false;
        for (var face : children(table)) {
            if (!family.equals(fontKey(attr(face, "name")))) continue;
            if (List.of("80", "81", "82", "86", "88").contains(val(child(face, "charset")))) return true;
        }
        // 文档可以不带字体表，常见的中日韩族名仍能从默认字体槽识别。
        if (family.codePoints().anyMatch(cp -> switch (Character.UnicodeScript.of(cp)) {
            case HAN, HANGUL, KATAKANA, HIRAGANA -> true;
            default -> false;
        })) return true;
        return family.contains("cjk") || switch (family) {
            case "simsun", "nsimsun", "simhei", "kaiti", "fangsong", "dengxian", "dengxianlight",
                    "microsoftyahei", "microsoftyaheiui", "microsoftyaheilight", "microsoftjhenghei",
                    "arialunicodems", "msmincho", "mspmincho", "msgothic", "mspgothic", "meiryo",
                    "yumincho", "yugothic", "malgungothic", "gulim", "batang" -> true;
            default -> false;
        };
    }

    // 多层属性不能按整棵节点覆盖。直接格式只有段后间距时，仍须继承样式中的行距。
    public static final class Properties {
        private final List<Element> layers = new ArrayList<>();
        private Element ignoredDefault;

        public Properties add(Element layer) {
            if (layer != null) layers.add(layer);
            return this;
        }

        public Properties overlay(Element layer) {
            if (layer == null) return this;
            var copy = new Properties();
            copy.layers.addAll(layers);
            copy.ignoredDefault = ignoredDefault;
            return copy.add(layer);
        }

        public Element effect(String name) {
            boolean colorOverride = false;
            for (var layer : Lists.reversed(layers)) {
                for (var n = layer.getFirstChild(); n != null; n = n.getNextSibling()) {
                    if (n instanceof Element e && name.equals(e.getLocalName()) && W14.equals(e.getNamespaceURI())) {
                        // 普通文字颜色可以替换继承的纯色。渐变或无填充需要显式的 textFill 才能覆盖。
                        return colorOverride && child(e, "solidFill") != null ? null : e;
                    }
                }
                if (name.equals("textFill") && child(layer, "color") != null) colorOverride = true;
            }
            return null;
        }

        // 同一层的重复字号按写入顺序覆盖，普通和复杂文字各自取最后一个声明。
        // 跨层优先级以及其他属性原有的合并规则不变。
        private static Element declaration(Element layer, String name) {
            if (layer == null) return null;
            if (!name.equals("sz") && !name.equals("szCs")) return child(layer, name);
            for (var n = layer.getLastChild(); n != null; n = n.getPreviousSibling()) {
                if (n instanceof Element e && name.equals(e.getLocalName())) return e;
            }
            return null;
        }

        public Element element(String name) {
            for (Element layer : Lists.reversed(layers)) {
                var e = declaration(layer, name);
                if (e != null && e == ignoredDefault) continue;
                // Word 忽略字符样式中的 webHidden，仍要继续查找段落样式和文档默认值。
                if (e != null && name.equals("webHidden") && layer.getParentNode() instanceof Element owner
                        && "style".equals(owner.getLocalName()) && "character".equals(StyleSheet.type(owner))) continue;
                if (e != null) return e;
            }
            return null;
        }

        // 边距和边框按边继承，明确指定的零值或 nil 也是一次覆盖。
        public Element side(String group, String key) {
            return side(group, key, true, false);
        }

        public Element side(String group, String key, boolean outside, boolean withinBand) {
            for (Element layer : Lists.reversed(layers)) {
                var parent = child(layer, group);
                if (parent == null) continue;
                // Word 重建内置普通表的左右边距。自定义派生样式、表、行与单元格的明示值仍逐侧覆盖。
                if ("tblCellMar".equals(group) && ("left".equals(key) || "right".equals(key))
                        && layer.getParentNode() instanceof Element style && "style".equals(style.getLocalName())
                        && builtinNormalTable(style)) continue;
                String name = key;
                if ("tcBorders".equals(group) && layer.getParentNode() instanceof Element owner) {
                    // MS-OI29500 §17.7.6.9。表级样式不从无条件的 tcPr 继承单元格边框。
                    if ("style".equals(owner.getLocalName())) continue;
                    if ("tblStylePr".equals(owner.getLocalName())) {
                        String area = attr(owner, "type");
                        if ("wholeTable".equals(area)) continue;
                        name = cellSide(area, key, outside, withinBand);
                    }
                }
                // 新旧写法并存时，单元格边距优先 start/end。边框仍按原有冲突规则处理。
                boolean margin = "tcMar".equals(group) || "tblCellMar".equals(group);
                var side = child(parent, name);
                if (margin || side == null) {
                    var logical = switch (name) {
                        case "left" -> child(parent, "start");
                        case "right" -> child(parent, "end");
                        default -> null;
                    };
                    if (logical != null) side = logical;
                }
                if (side != null) return side;
            }
            return null;
        }

        // 条件样式围住整个区域。行样式的左右框只画在两端，列样式的上下框同理。
        private static String cellSide(String area, String key, boolean outside, boolean withinBand) {
            boolean vertical = key.equals("left") || key.equals("right");
            boolean inner = switch (area) {
                case "firstRow", "lastRow" -> vertical && !outside;
                case "firstCol", "lastCol" -> !vertical && !outside;
                case "band1Horz", "band2Horz" -> vertical ? !outside : withinBand;
                case "band1Vert", "band2Vert" -> vertical ? withinBand : !outside;
                default -> false;
            };
            return inner ? vertical ? "insideV" : "insideH" : key;
        }

        String get(String name, String... keys) {
            for (Element layer : Lists.reversed(layers)) {
                var e = child(layer, name);
                for (String key : keys) {
                    var value = attr(e, key);
                    if (!value.isEmpty()) return value;
                }
            }
            return "";
        }

        public boolean flag(String name) { return on(element(name)); }

        // §17.7.3。各自的 basedOn 链取最近声明。粗斜体在表格、段落和字符样式之间切换，
        // 表格条件样式已依优先级排好，不能把整表和首行当成两次切换。直接格式始终定值。
        boolean toggle(String name) {
            boolean character = false, invert = false;
            for (var layer : Lists.reversed(layers)) {
                var value = child(layer, name);
                if (value == null) continue;
                if (layer.getParentNode() instanceof Element owner && "style".equals(owner.getLocalName())) {
                    String type = StyleSheet.type(owner);
                    if ("character".equals(type)) {
                        if (!character) invert = on(value);
                        character = true;
                        continue;
                    }
                    if ("paragraph".equals(type) && ("b".equals(name) || "i".equals(name)))
                        invert ^= tableToggle(name);
                }
                return invert != on(value);
            }
            return invert;
        }

        private boolean tableToggle(String name) {
            for (var layer : Lists.reversed(layers)) {
                if (!(layer.getParentNode() instanceof Element owner)) continue;
                if (!"tblStylePr".equals(owner.getLocalName())
                        && !("style".equals(owner.getLocalName()) && "table".equals(StyleSheet.type(owner)))) continue;
                var value = child(layer, name);
                if (value != null) return on(value);
            }
            return false;
        }

        Capitals capitals() {
            return toggle("caps") ? Capitals.ALL : toggle("smallCaps") ? Capitals.SMALL : Capitals.NORMAL;
        }

        boolean enabled(String name) {
            var value = element(name);
            return value == null || on(value);
        }
    }

    public String numberingId(String styleId) {
        for (var style : Lists.reversed(styles.chain(styleId, "numbering"))) {
            var num = child(child(style, "pPr"), "numPr");
            if (child(num, "numId") != null) return val(child(num, "numId"));
        }
        return "";
    }

    private void addCharacterStyle(Properties properties, String id) {
        for (var style : styles.chain(id, "character")) properties.add(child(style, "rPr"));
    }

    public record CellStyle(List<Element> sources, String background) {
        CellStyle(List<Element> sources) {
            this(sources, "");
        }

        public static final CellStyle NONE = new CellStyle(List.of());

        // 空属性组及仅设置行距类型的 spacing 不改变文字。只有单元格或表格属性时亦然。
        boolean formatsText() {
            for (var source : sources) {
                var run = child(source, "rPr");
                if (run != null && !children(run).isEmpty()) return true;
                for (var p : children(child(source, "pPr"))) {
                    if (!"spacing".equals(p.getLocalName())) return true;
                    var attributes = p.getAttributes();
                    for (int i = 0; i < attributes.getLength(); i++) {
                        String key = attributes.item(i).getLocalName();
                        if (key.startsWith("before") || key.startsWith("after") || key.equals("line")) return true;
                    }
                }
            }
            return false;
        }

        public Properties apply(Properties target, String key) {
            for (var source : sources) target.add(child(source, key));
            return target;
        }
    }

    private static boolean builtinNormalTable(Element style) {
        // 复制进文档的同名自定义样式可以与内置普通表同时存在。
        if (List.of("1", "true", "on").contains(attr(style, "customStyle"))) return false;
        String name = val(child(style, "name"));
        return "Normal Table".equals(name) || "Table Normal".equals(name);
    }

    // 表格样式既控制单元格，也能为其中的段落和文字提供格式。条件样式按条带、行列、角格依次覆盖。
    public final class TableStyle {
        private final List<Element> base;
        private final Map<String, List<Element>> parts = new HashMap<>();
        private final int look;
        private final int rowBand, colBand;

        // Word 的普通表格样式自带左右内边距。独立样式没有这一层，未解析到样式时仅留半磅。
        // 样式链、表格、行或单元格显式给出的边距仍由 Tables.pad 逐侧决定。
        public float horizontalMargin() {
            if (base.isEmpty() && styles.defaultStyle("table") == null) return .5f;
            return normalTable() ? 5.4f : 0;
        }

        public boolean normalTable() {
            Element root = base.isEmpty() ? styles.defaultStyle("table") : Lists.first(base);
            if (root == null) return false;
            String name = val(child(root, "name"));
            return name.isEmpty() ? "TableNormal".equals(attr(root, "styleId")) : builtinNormalTable(root);
        }

        private final Properties properties = new Properties();

        public Properties properties() {
            return properties;
        }

        public TableStyle(Element direct) {
            // 引用缺失或指向其他类型时按未指定处理。有效的表格样式只继承自己的父链。
            String id = styles.resolveOrDefault(val(child(direct, "tblStyle")), "table");
            base = styles.chain(id, "table");

            properties.add(child(child(docDefaults, "tblPrDefault"), "tblPr"));
            for (var style : base) {
                properties.add(child(style, "tblPr"));
                for (var e : children(style)) if ("tblStylePr".equals(e.getLocalName())) {
                    if (children(e).stream().anyMatch(prop -> !children(prop).isEmpty()))
                        parts.computeIfAbsent(attr(e, "type"), ignored -> new ArrayList<>()).add(e);
                }
            }
            properties.add(direct);
            int mask = tableLook(child(direct, "tblLook"));
            // 只有生效的首末行列才占用条带的位置。仅有角格样式时须同时选中对应的行、列。
            boolean nw = (mask & 0xa0) == 0xa0 && parts.containsKey("nwCell");
            boolean ne = (mask & 0x120) == 0x120 && parts.containsKey("neCell");
            boolean sw = (mask & 0xc0) == 0xc0 && parts.containsKey("swCell");
            boolean se = (mask & 0x140) == 0x140 && parts.containsKey("seCell");
            if (!nw && !ne && !parts.containsKey("firstRow")) mask &= ~0x20;
            if (!sw && !se && !parts.containsKey("lastRow")) mask &= ~0x40;
            if (!nw && !sw && !parts.containsKey("firstCol")) mask &= ~0x80;
            if (!ne && !se && !parts.containsKey("lastCol")) mask &= ~0x100;
            // MS-OI29500 §2.1.251、§2.1.253。按 0 处理未指定的组宽。先关闭该方向的条件样式，再保证取模时除数非零。
            int rows = bandSize(properties, "tblStyleRowBandSize");
            int columns = bandSize(properties, "tblStyleColBandSize");
            look = mask | (rows == 0 ? 0x200 : 0) | (columns == 0 ? 0x400 : 0);
            rowBand = Math.max(1, rows);
            colBand = Math.max(1, columns);
        }

        private int bandSize(Properties properties, String name) {
            // 内置普通表格不向派生样式传递条带宽度。直接设置和自定义父样式仍然有效。
            var size = properties.element(name);
            if (size == null) return 0;
            if (!base.isEmpty() && size.getParentNode() == child(Lists.first(base), "tblPr")
                    && base.size() > 1 && normalTable()) return 0;
            return number(val(size), 0);
        }

        // MS-OI29500 §2.1.160、§2.1.250。tblLook 只读表格本身，不从表格样式继承。
        private static int tableLook(Element flags) {
            if (flags == null) return 0x04A0;
            // 有任一分项时 Word 忽略旧位掩码，未写出的分项均开启。
            int mask = 0, bit = 0x20;
            boolean individual = false;
            for (String key : List.of("firstRow", "lastRow", "firstColumn", "lastColumn", "noHBand", "noVBand")) {
                String enabled = attr(flags, key);
                if (!enabled.isEmpty()) individual = true;
                if (enabled.isEmpty() || List.of("1", "true", "on").contains(enabled)) mask |= bit;
                bit <<= 1;
            }
            if (individual) return mask;
            String value = val(flags);
            return value.matches("[0-9A-Fa-f]{1,4}") ? Integer.parseInt(value, 16) : 0x04A0;
        }

        private boolean lastRow(int row, boolean bottom) {
            return bottom && (look & 0x40) != 0 && !(row == 0 && (look & 0x20) != 0 && parts.containsKey("firstRow"));
        }

        // 同一条带可跨多行或多列。跨列格按结束网格线判定右边。
        public record Band(boolean top, boolean right, boolean bottom, boolean left) {
            public static final Band NONE = new Band(false, false, false, false);
        }

        public Band band(int row, int col, int span) {
            if (rowBand == 1 && colBand == 1) return Band.NONE;
            int r = row - ((look & 0x20) != 0 ? 1 : 0);
            int c = col - ((look & 0x80) != 0 ? 1 : 0);
            return new Band(r % rowBand != 0, (c + span) % colBand != 0,
                    (r + 1) % rowBand != 0, c % colBand != 0);
        }

        public Properties row(int row, boolean bottom) {
            var result = new CellStyle(base).apply(new Properties(), "trPr");
            var extra = new ArrayList<>(parts.getOrDefault("wholeTable", List.of()));
            if ((look & 0x200) == 0) {
                int band = (row - ((look & 0x20) != 0 ? 1 : 0)) / rowBand;
                extra.addAll(parts.getOrDefault(band % 2 == 0 ? "band1Horz" : "band2Horz", List.of()));
            }
            if (row == 0 && (look & 0x20) != 0) extra.addAll(parts.getOrDefault("firstRow", List.of()));
            if (lastRow(row, bottom)) extra.addAll(parts.getOrDefault("lastRow", List.of()));
            return new CellStyle(extra).apply(result, "trPr");
        }

        public CellStyle cell(int row, int col, boolean bottom, boolean right) {
            if (parts.isEmpty()) return new CellStyle(base);
            var all = new ArrayList<>(base);
            all.addAll(parts.getOrDefault("wholeTable", List.of()));
            boolean firstRow = row == 0 && (look & 0x20) != 0;
            // 单列或单行同时命中两端时，有实质内容的首端样式优先。
            boolean lastRow = lastRow(row, bottom);
            boolean firstCol = col == 0 && (look & 0x80) != 0;
            boolean lastCol = right && (look & 0x100) != 0 && !(firstCol && parts.containsKey("firstCol"));
            // MS-OI29500 §2.1.246，条带重叠时列覆盖行，首末行列和角格再依次覆盖。
            if ((look & 0x200) == 0 && !firstRow && !lastRow) {
                int band = (row - ((look & 0x20) != 0 ? 1 : 0)) / rowBand;
                all.addAll(parts.getOrDefault(band % 2 == 0 ? "band1Horz" : "band2Horz", List.of()));
            }
            if ((look & 0x400) == 0 && !firstCol && !lastCol) {
                int band = (col - ((look & 0x80) != 0 ? 1 : 0)) / colBand;
                all.addAll(parts.getOrDefault(band % 2 == 0 ? "band1Vert" : "band2Vert", List.of()));
            }
            if (firstCol) all.addAll(parts.getOrDefault("firstCol", List.of()));
            if (lastCol) all.addAll(parts.getOrDefault("lastCol", List.of()));
            if (firstRow) all.addAll(parts.getOrDefault("firstRow", List.of()));
            if (lastRow) all.addAll(parts.getOrDefault("lastRow", List.of()));
            if (firstRow && firstCol) all.addAll(parts.getOrDefault("nwCell", List.of()));
            if (firstRow && lastCol) all.addAll(parts.getOrDefault("neCell", List.of()));
            if (lastRow && firstCol) all.addAll(parts.getOrDefault("swCell", List.of()));
            if (lastRow && lastCol) all.addAll(parts.getOrDefault("seCell", List.of()));
            return new CellStyle(all);
        }
    }

    private Properties paragraphProperties(String id, String property, CellStyle cell) {
        var base = child(child(docDefaults, property + "Default"), property);
        var result = cell.apply(new Properties().add(base), property);
        if (!overrideTableStyle && !cell.sources().isEmpty()) {
            // MS-DOCX §2.3.1。Word 实测 12 磅和左对齐让位于表格样式，11 磅仍生效。
            // 只略过默认段落样式中的这一项。派生样式、字符样式和直接格式仍可覆盖。
            var standard = child(styles.defaultStyle("paragraph"), property);
            String key = "rPr".equals(property) ? "sz" : "jc";
            var value = Properties.declaration(standard, key);
            if (value != null && ("sz".equals(key) ? halfPoints(val(value), 0) == 12
                    : "left".equals(val(value)) || "start".equals(val(value)))) {
                // 表样式没有明示这一项时，只有表格也设置了文字格式，文档默认值才参与。
                var source = result.element(key);
                boolean explicit = source != null && source.getParentNode() != base;
                // Word 把表样式或文档默认的 10 磅当成原始值，均不压过默认段落样式的 12 磅。
                boolean applies = key.equals("jc") || halfPoints(val(source), 10) != 10;
                if (applies && (explicit || cell.formatsText())) {
                    result.ignoredDefault = value;
                }
            }
        }
        for (var style : styles.chain(id, "paragraph")) result.add(child(style, property));
        return result;
    }

    public record ParagraphContext(ParagraphStyle style, TextStyle base, String styleId, Marker marker, CellStyle cell,
                                   CharGrid chars, BoxText box, String pictureBullet,
                                   EquationReader.ParagraphContent content, Element frame) {}

    public String headingId(int level) { return styles.headingId(level); }

    private Properties paragraphLayers(Element paragraph, String id, CellStyle cell) {
        var p = paragraphProperties(id, "pPr", cell);
        ParagraphProperties.append(paragraph, p);
        return p;
    }

    private String styleId(Element paragraph) {
        return styles.resolveOrDefault(val(directProperty(paragraph, "pStyle")), "paragraph");
    }

    // 度量合并行标记时不推进序号。hideMark 改用文档默认段距，字体仍沿用默认段落样式。
    public Paragraph continuationMark(Element paragraph, CellStyle cell) {
        var id = paragraph == null ? "" : styleId(paragraph);
        var mark = paragraph(paragraph, new Numbering(null, this), Grid.NONE, cell, id, null);
        return new Paragraph(mark.style(), mark.base(), mark.marker(), List.of());
    }

    private WebDivision adjacentDivision(Element paragraph, boolean before) {
        var other = neighbor(paragraph, before);
        return other != null && "p".equals(other.getLocalName())
                ? divisions.get(val(directProperty(other, "divId"))) : null;
    }

    // 同样式段落的间距判断跨段落、分节符与表格。每行末尾有一个使用默认段落样式的行结束标记。
    private boolean adjacentStyle(Element paragraph, String id, boolean before) {
        var sibling = neighbor(paragraph, before);
        if (sibling != null) {
            if ("p".equals(sibling.getLocalName())) return id.equals(styleId(sibling));
            if (!"tbl".equals(sibling.getLocalName())) return false;
            var firstRow = before ? null : edgeBlock(sibling, false);
            var firstCell = edgeBlock(firstRow, false);
            return id.equals(styleId(edgeBlock(firstCell, false)));
        }
        var cell = WordReader.blockParent(paragraph);
        if (cell == null || !"tc".equals(cell.getLocalName())) return false;
        var next = neighbor(cell, before);
        if (next != null && "tc".equals(next.getLocalName())) {
            next = edgeBlock(next, before);
            if (next == null) return false;
        } else if (before) {
            var row = WordReader.blockParent(cell);
            if (row != null && neighbor(row, true) == null) {
                next = neighbor(WordReader.blockParent(row), true);
                if (next == null) return false;
            }
        }
        return id.equals(styleId(next));
    }

    public record Grid(float line, float right, CharGrid chars) {
        public static final Grid NONE = new Grid(0, 0, CharGrid.NONE);
        // 文本框独立计算可用宽度，沿用所属节的行距和字符间距。固定网格的列数由外层版心算出。
        public Grid inTextBox() { return new Grid(line, 0, chars.pitch() > 0 ? CharGrid.NONE : chars); }
    }

    public Grid grid(Element node, float width) {
        String kind = attr(node, "type");
        if (!kind.equals("lines") && !kind.equals("linesAndChars") && !kind.equals("snapToChars")) return Grid.NONE;
        float line = gridHeight(Math.max(0, pt(attr(node, "linePitch"), 0)));
        if (kind.equals("lines")) return new Grid(line, 0, CharGrid.NONE);
        // charSpace 是相对 Normal 字号的增量，每磅 4096 单位。
        float extra = number(attr(node, "charSpace"), 0) / 4096f;
        float pitch = defaultSize + extra;
        if (pitch <= 0) return new Grid(line, 0, CharGrid.NONE);
        double columns = Math.floor((width + .001f) / pitch);
        if (kind.equals("snapToChars")) {
            return new Grid(line, 0, new CharGrid(0, (float) (width / Math.max(1, columns)), false, false));
        }
        // 旧版按每栏能容纳的完整字符数确定正文右边界。段落缩进在此基础上另计。
        // 旧版判断能否放下整列时将整行宽度截到 twip，实际排字仍用未取整的字符间距。
        // 否则 22 格比版心多 0.001 磅时，会错误地扣去一整格。
        float right = 0;
        if (legacyLayout) {
            columns = Math.ceil((Math.round(width * 20) + 1d) / (20 * (double) pitch)) - 1;
            if (columns > 0) right = width - (float) (columns * pitch);
        }
        // 版心按原始网格算列数。分配文字增量时，先把半格向下取整至排版单位，
        // 再以两份半格组成全格，保留负值向下取整的方向。
        if (balanceSpaces) extra = 2 * gridHeight(extra / 2);
        return new Grid(line, right, extra == 0 ? CharGrid.NONE : new CharGrid(extra, 0, balanceSpaces, fixedHangul));
    }

    private record ListReference(String id, int index, Element layer, Element indentSource) {}

    private ListReference listReference(Properties p, Numbering numbering) {
        String numId = "", levelId = "";
        Element reference = null;
        for (var layer : p.layers) {
            var num = child(layer, "numPr");
            if (child(num, "numId") != null || child(num, "ilvl") != null) reference = layer;
            numId = or(val(child(num, "numId")), numId);
            levelId = or(val(child(num, "ilvl")), levelId);
        }
        int index = number(levelId, 0);
        // 同一编号实例的某一级已绑定到另一段落样式时，不能让无关样式也消耗该序号。
        // 段落上的显式编号仍然生效，继承该样式的段落也保留原始引用。
        if (reference != null && reference.getParentNode() instanceof Element owner
                && "style".equals(owner.getLocalName())) {
            var level = numbering.level(numId, index);
            String linked = val(child(level, "pStyle"));
            var declared = child(child(styles.get(linked), "pPr"), "numPr");
            if (!linked.isEmpty() && !linked.equals(StyleSheet.id(owner))
                    && numId.equals(val(child(declared, "numId")))
                    && index == number(val(child(declared, "ilvl")), 0)) {
                // Word 不画标号、也不消耗序号，但仍按级别设置首行和续行的缩进。
                return new ListReference("", index, reference, child(level, "pPr"));
            }
        }
        return new ListReference(numId, index, reference, null);
    }

    public LineNumbers lineNumbers(Element spec, int section, int columns, Grid grid) {
        int step = number(attr(spec, "countBy"), 0);
        if (step < 1 || step > 100) return null;
        // §17.6.8 和 MS-OI29500 2.1.215。start 为跳过的行号个数。
        int start = Numbers.clamp(number(attr(spec, "start"), 0), 0, 32767);
        float distance = pt(attr(spec, "distance"), 0);
        var run = paragraphProperties(styles.defaultId("paragraph"), "rPr", CellStyle.NONE);
        addCharacterStyle(run, styles.named("character", "line number"));
        var digits = text(run, grid.chars(), "").gridTracking(balanceSpaces ? .5f : 1);
        return new LineNumbers(section, step, start, or(attr(spec, "restart"), "newPage"),
                distance > 0 ? distance : columns > 1 ? 9 : 18, digits);
    }

    public ParagraphContext paragraph(Element paragraph, Numbering numbering, Grid docGrid, CellStyle cell) {
        return paragraph(paragraph, numbering, docGrid, cell, null);
    }

    public ParagraphContext paragraph(Element paragraph, Numbering numbering, Grid docGrid, CellStyle cell, LineNumbers numbers) {
        return paragraph(paragraph, numbering, docGrid, cell, styleId(paragraph), numbers);
    }

    public ParagraphContext marginStyle(String name, Numbering numbering) {
        String id = styles.named("paragraph", name);
        return id.isEmpty() ? null : paragraph(null, numbering, Grid.NONE, CellStyle.NONE, id, null);
    }

    private ParagraphContext paragraph(Element paragraph, Numbering numbering, Grid docGrid, CellStyle cell,
                                       String id, LineNumbers numbers) {
        float grid = docGrid.line();
        var p = paragraphLayers(paragraph, id, cell);
        var markProperties = directProperty(paragraph, "rPr");
        var list = listReference(p, numbering);
        var baseProperties = runProperties(id, cell, markProperties);
        // 序数词读段落标记的语言。编号级别及正文首个文字块的语言不改写序数。
        String numberLanguage = list.id().isEmpty() ? "" : baseProperties.get("lang", "val");
        var label = numbering.next(list.id(), list.index(), numberLanguage);
        var levelProperties = label.paragraphProperties();
        if (levelProperties != null) {
            // 编号属性作用于引用级别的那一层。它覆盖低层样式，同层显式段落属性优先。
            p.layers.add(p.layers.indexOf(list.layer()), levelProperties);
        }
        var shade = shading(p.element("shd"));
        String background = or(shade.background(), cell.background());
        var box = boxText(paragraph);
        var base = text(baseProperties, docGrid.chars(), background, box);
        var indents = p;
        if (list.indentSource() != null) {
            indents = new Properties();
            for (var layer : p.layers) {
                if (layer == list.layer()) indents.add(list.indentSource());
                indents.add(layer);
            }
        } else if ("0".equals(list.id())) {
            // 取消编号会重置继承的左缩进和悬挂缩进，同级与后续层仍可重新指定。
            indents = new Properties();
            for (var layer : p.layers) {
                if ("0".equals(val(child(child(layer, "numPr"), "numId")))) indents = new Properties();
                indents.add(layer);
            }
        }
        // 字符单位与磅值在样式链中分别继承。非零字符值优先，显式零恢复到磅值。
        var start = indent(indents, "left", "start");
        var end = indent(p, "right", "end");
        var special = indent(indents, "firstLine", "hanging");
        // linesAndChars 的字符缩进按整格计，不能漏掉相对于正文字号的正负增量。
        // 段落和字符的 snapToGrid 分别影响行距与字距，不改变缩进使用的节网格。
        float extra = docGrid.chars().extra();
        float unit = Math.max(0, indentUnit + extra);
        float left = start.resolve(unit);
        float right = end.resolve(unit);
        if (cell == CellStyle.NONE && p.enabled("adjustRightInd")) right += docGrid.right();
        // 首行和悬挂缩进共用段首位置。域和超链接的起始标记有自己的字号，
        // 不能用展开后的首字反推，否则页码变化会反过来改变容纳页码的行宽。
        float firstSize = base.size();
        boolean glyphIndent = special.characters() != 0;
        if (glyphIndent && paragraph != null) {
            var origin = indentOrigin(paragraph);
            if (origin != null) {
                var initial = text(runProperties(id, cell, origin.properties()), docGrid.chars(), cell.background());
                glyphIndent = !origin.control();
                firstSize = initial.size() * initial.scaleX();
                // 字距不随字面缩放，平衡时加两次，网格只加一次。控制标记本身没有字距。
                if (glyphIndent) firstSize += initial.tracking() * (balanceSpaces ? 2 : 1);
            }
        }
        // 只有以字形为依据的缩进才等待选面产生的模拟粗体进宽。
        firstSize = Math.max(0, firstSize + extra);
        float first = glyphIndent ? special.raw(firstSize) : special.resolve(firstSize);
        // 字符单位的悬挂缩进以首行起点为基准，换行后右移。纯磅值的左缩进则是后续行的起点。
        if (first < 0 && (start.characters() != 0 || special.characters() != 0)) {
            left = (start.characters() == 0 ? 0 : left) - special.resolve(firstSize);
        }
        String rule = or(p.get("spacing", "lineRule"), "auto");
        String line = p.get("spacing", "line");
        float spacing = switch (rule) {
            case "exact", "atLeast" -> pt(line, base.size() * 1.2f);
            // 自动行距的单位是 1/240 行，Word 将 13.80pt 和 276 都读作 1.15 倍。
            default -> twips(line, missingParagraphDefaults ? 278 : 240) / 240f;
        };
        // Word 的带符号行高用负值表示固定行距。导入负的 w:line 后，
        // auto 和 atLeast 成为固定行距，exact 反向成为最小行距，均按 twip 解释。
        if (spacing < 0) {
            rule = rule.equals("exact") ? "atLeast" : "exact";
            spacing = -pt(line, 0);
        }
        int level = number(val(p.element("outlineLvl")), -1);
        int heading = level >= 0 && level < 9 ? level + 1 : 0;
        if (level == -1) {
            String name = or(val(child(styles.get(id), "name")), id);
            var match = HEADING.matcher(name);
            if (match.matches()) heading = number(match.group(1), 0);
            else if ("Title".equalsIgnoreCase(name) || "标题".equals(name)) heading = 1;
        }
        var tabs = new TreeMap<Float, Tab>();
        // 编号接管低层样式的首个编号制表位。编号级别及引用层自身的站点仍按顺序合并。
        boolean replaceNumberTab = label.level() != null;
        for (var layer : p.layers) {
            if (layer == levelProperties || layer == list.layer()) replaceNumberTab = false;
            for (var tab : children(child(layer, "tabs"))) {
                if (replaceNumberTab && val(tab).equals("num")) {
                    replaceNumberTab = false;
                    continue;
                }
                float pos = pt(attr(tab, "pos"), 0);
                if (val(tab).equals("clear")) tabs.remove(pos);
                else tabs.put(pos, new Tab(pos, val(tab), attr(tab, "leader"), true));
            }
        }
        // 悬挂缩进生成一个隐式左制表位，同位置的显式制表位优先。
        if (hangingTab && first < 0) tabs.putIfAbsent(left, new Tab(left, "left", "", numberingTab));
        // 明示空编号仍保留后缀。编号的制表符使用自己的站点，不能占掉正文中的制表符。
        if (first < 0 && label.level() != null && label.text().isEmpty()
                && val(child(label.level(), "lvlText")).isEmpty()) {
            if (label.suffix().equals("tab")) {
                first = ParagraphStyle.nextTab(tabs.values(), defaultTab, left + first, true).position() - left;
            } else if (label.suffix().equals("space")) {
                first += base.advance(569f / 2048);
            }
        }
        float pitch = grid;
        // 明示最小行距为零时按文字的自然高度排版。段前段后按行数计的间距、
        // 字符网格以及没有指定最小行距的段落仍使用原节网格。
        if (!p.enabled("snapToGrid") || cell != CellStyle.NONE && !adjustLineHeightInTable
                || rule.equals("atLeast") && spacing == 0) grid = 0;
        boolean inBox = paragraph != null && paragraph.getParentNode() instanceof Element parent
                && "txbxContent".equals(parent.getLocalName());
        // 框内段落的外层坐标已由图形确定。继承或明示的 framePr 不能将它重新放回纸面。
        // 保留原属性供首字下沉解析使用。
        boolean canPosition = cell == CellStyle.NONE && !inBox;
        var frame = p.element("framePr");
        String frameAlign = attr(frame, "xAlign");
        boolean anchored = "text".equals(attr(frame, "vAnchor")) && "margin".equals(attr(frame, "hAnchor"))
                && List.of("outside", "inside", "left", "center", "right").contains(frameAlign);
        // 未指定宽度的页眉页脚文字框由原来的栏内对齐路径定位，不占正文行高。
        boolean inMargin = anchored && paragraph != null && List.of("hdr", "ftr")
                .contains(paragraph.getOwnerDocument().getDocumentElement().getLocalName()) && pt(attr(frame, "w"), 0) <= 0;
        var position = canPosition && !inMargin ? pageFrame(frame, null) : null;
        if (canPosition && position == null && (anchored || "none".equals(attr(frame, "wrap")))) {
            // 自动宽度保留栏内对齐。明示的环绕仍约束同一页眉或页脚内的文字。
            var area = inMargin && List.of("around", "auto").contains(attr(frame, "wrap")) ? pageFrame(frame, null) : null;
            position = new ParagraphFrame(new Axis("column", frameAlign, 0),
                    new Axis("text", "", anchored ? pt(attr(frame, "y"), 0) : 0), 0, 0, false,
                    area == null ? null : area.wrap());
        }
        String alignment = or(val(p.element("jc")), "left");
        // Word 旧式表格优先级：默认段落的左对齐仅在有表文字格式时让位。
        // 没有表文字格式时，重复 docDefaults 的段落 jc 被当成未改动。派生样式仍按明示值。
        if (!overrideTableStyle && cell != CellStyle.NONE && p.ignoredDefault == null
                && !id.isEmpty() && id.equals(styles.defaultId("paragraph")) && !alignment.isEmpty()
                && alignment.equals(val(directProperty(paragraph, "jc")))
                && alignment.equals(val(child(child(child(docDefaults, "pPrDefault"), "pPr"), "jc")))) {
            String normal = val(child(child(styles.get(id), "pPr"), "jc"));
            if ("left".equals(normal) || "start".equals(normal)) alignment = normal;
        }
        if (position != null && !position.page()) alignment = or(frameAlign, alignment);
        var content = EquationReader.paragraph(paragraph, mathAlignment, !label.text().isEmpty());
        if (!content.alignment().isEmpty()) {
            alignment = content.alignment();
            first = 0;
        }
        boolean contextual = paragraph != null && p.flag("contextualSpacing");
        boolean rtl = p.flag("bidi");
        float before = space(paragraph, p, "before", pitch, list, numbering, cell);
        float requestedAfter = space(paragraph, p, "after", pitch, list, numbering, cell);
        var division = divisions.isEmpty() ? null : divisions.get(val(directProperty(paragraph, "divId")));
        if (division != null) {
            // div 的左右外边距是物理方向，段落缩进则按书写方向保存。
            left += rtl ? division.right() : division.left();
            right += rtl ? division.left() : division.right();
            before = Math.max(before, division.margin(adjacentDivision(paragraph, true), true));
            requestedAfter = Math.max(requestedAfter, division.margin(adjacentDivision(paragraph, false), false));
        }
        if (contextual && adjacentStyle(paragraph, id, true)) before = 0;
        float after = contextual && adjacentStyle(paragraph, id, false) ? 0 : requestedAfter;
        if (anchored && position != null && position.y().offset() == 0) before = 0;
        String declared = baseProperties.get("lang", "eastAsia");
        String language = or(declared, eastLanguage);
        // 文字块上的韩文标记可用于标点和间距，但仅段落或文档语言决定段首纯西文能否逐字折行。
        boolean koreanParagraph = PunctuationPairs.forLanguage(language) == PunctuationPairs.KOREAN;
        boolean autoSpace = !eastAsianWestern && (eastAsianLayout || fallbackEastLayout && declared.isEmpty());
        if (inferRunLayout) {
            var hints = new RunHints();
            hints.collect(paragraph);
            if (declared.isEmpty() && !hints.language.isEmpty()) {
                language = hints.mixed ? "" : hints.language;
                autoSpace = hints.spacing;
            } else {
                autoSpace |= hints.spacing || PunctuationPairs.forLanguage(declared) != PunctuationPairs.OTHER;
            }
        }
        // 新版非两端对齐的段落使用自然标点宽度。旧兼容模式在左对齐时也会挤压、悬挂标点。
        boolean adjust = legacyLayout || alignment.equals("both") || alignment.equals("distribute");
        boolean stops = !language.regionMatches(true, 0, "en", 0, 2);
        // 表格和形状文本框内仍可挤压标点空白，但不能把标点悬挂到文字区以外。
        var pairs = PunctuationPairs.forLanguage(language);
        boolean overflow = cell == CellStyle.NONE && pairs != PunctuationPairs.OTHER
                && adjust && p.enabled("overflowPunct");
        // Word 模式 15 省略 rPrDefault 且未平衡全半角宽度时，分散对齐按词拉开西文。
        // 即使只写出空的 rPrDefault，也恢复逐字符拉伸。
        // 泰语分散对齐则只在新版省略 rPrDefault 时逐字符拉开普通西文。
        boolean distributeByWord = alignment.equals("thaiDistribute") ? legacyLayout || !missingRunDefaults
                : !legacyLayout && missingRunDefaults && !balanceSpaces && !rtl && alignment.equals("distribute");
        var punctuation = new Punctuation(adjust ? characterSpacing : CharacterSpacingControl.DO_NOT_COMPRESS, pairs,
                overflow, eastSpacing, !inBox, p.enabled("kinsoku"), compatibility,
                stops, !p.enabled("wordWrap"), koreanParagraph,
                strictFirstAndLastChars, p.flag("topLinePunct"), balanceSpaces, distributeByWord,
                underlineTrailing && !rtl, alternateKinsoku, lineLimits,
                hyphenation != null && !p.flag("suppressAutoHyphens") && p.enabled("wordWrap") ? hyphenation : null, bottomHyphen);
        var runAlignment = switch (val(p.element("textAlignment"))) {
            case "center" -> RunAlignment.CENTER;
            case "top" -> RunAlignment.TOP;
            case "bottom" -> RunAlignment.BOTTOM;
            default -> RunAlignment.BASELINE;
        };
        // 自动行距的正值以 1/240 行为单位。页眉中常见的 14/240 空段不能按磅值加下限。
        if (!rule.equals("auto") || spacing <= 0) spacing = Math.max(.1f, spacing);
        var style = new ParagraphStyle(alignment, runAlignment, spaceForUnderline, before, after, requestedAfter,
                left, right, first, glyphIndent, spacing, rule, heading, p.flag("pageBreakBefore"),
                splitPageMark, p.flag("keepNext"), p.flag("keepLines"),
                cell == CellStyle.NONE || !legacyLayout ? p.enabled("widowControl") : p.flag("widowControl"),
                shade, List.copyOf(tabs.values()), defaultTab,
                grid, autoSpace && p.enabled("autoSpaceDE"), autoSpace && p.enabled("autoSpaceDN"), punctuation,
                p.flag("contextualSpacing"), addSpacing, id, position,
                cell != CellStyle.NONE && !inBox && frame != null ? cellFrame(p) : null, borders(p), rtl,
                numbers == null || position != null || p.flag("suppressLineNumbers") ? null : numbers);
        var labelProps = child(label.level(), "rPr");
        // 编号级别单设字体时仍沿用节的字符间距，除非编号明确关闭了网格。
        var markerProps = labelProps == null ? baseProperties : runProperties(id, cell, markProperties, labelProps);
        // 双向段落的自动十进制编号按 RTL 文字取字号、粗斜体和数字字体。保留显式开关和混排编号。
        boolean implicitBidi = rtl && markerProps.element("rtl") == null && markerProps.element("cs") == null;
        boolean bidiNumber = implicitBidi && label.decimalDigits();
        var markerStyle = base;
        if (labelProps != null || bidiNumber) {
            var markerGrid = labelProps != null && docGrid.chars().extra() == 0 ? CharGrid.NONE : docGrid.chars();
            markerStyle = text(markerProps, markerGrid, background, labelProps == null ? box : BoxText.NONE,
                    bidiNumber ? TextRole.BIDI_NUMBER : TextRole.RUN);
        }
        if (label.bullet()) {
            // 项目符号继承段落标记的字号和颜色；粗体、斜体由编号级别单独指定。
            String family = attr(child(labelProps, "rFonts"), "ascii");
            markerStyle = markerStyle.withFont(family, on(child(labelProps, "b")), on(child(labelProps, "i")));
        }
        // 双向段落中自动生成的希伯来字母和配套标点同取复杂文字字体。显式开关和混排编号沿用原选择。
        if (implicitBidi && label.hebrewLetters()) {
            String family = family(markerProps, "cs");
            if (!family.isEmpty()) markerStyle = markerStyle.indexFont(family);
        }
        if (label.eastAsianDigits()) markerStyle = markerStyle.withEastHint();
        String labelText = label.ordinalText() ? markerStyle.applyCaps(label.text()) : label.text();
        var marker = new Marker(labelText, markerStyle, label.bullet(), label.suffix(), label.align(),
                heading > 0 ? label.chapter() : "",
                heading > 0 ? numbering.fullNumber(list.id(), list.index(), label, numberLanguage) : "", null,
                label.legacySpacing(), label.generated());
        // 目录链接要识别原来的内置样式名。即使文件没有给出该样式的定义，也不应套上蓝色超链接格式。
        String declaredStyle = or(val(directProperty(paragraph, "pStyle")), id);
        return new ParagraphContext(style, base, declaredStyle, marker, cell, docGrid.chars(), box, label.pictureId(), content, frame);
    }

    // 格内 framePr 逐属性继承，坐标与同轴对齐值互斥。零偏移、自动环绕的普通段落
    // 即使写了左对齐、inline 或图文间距，仍与未写图文框的段落同组。
    private static CellFrame cellFrame(Properties p) {
        var x = cellAxis(or(p.get("framePr", "hAnchor"), "text"), p.get("framePr", "xAlign", "x"));
        var y = cellAxis(or(p.get("framePr", "vAnchor"), "margin"), p.get("framePr", "yAlign", "y"));
        String wrap = or(p.get("framePr", "wrap"), "auto");
        float width = Math.max(0, pt(p.get("framePr", "w"), 0));
        float height = frameHeight(pt(p.get("framePr", "h"), 0), p.get("framePr", "hRule"));
        if (width == 0 && height == 0 && wrap.equals("auto") && x.relative().equals("text")
                && y.relative().equals("margin") && x.align().isEmpty() && y.align().isEmpty()
                && x.offset() == 0 && y.offset() == 0) return null;
        return new CellFrame(x, y, width, height, wrap, Math.max(0, pt(p.get("framePr", "hSpace"), 0)),
                Math.max(0, pt(p.get("framePr", "vSpace"), 0)), p.flag("suppressOverlap"));
    }

    private static Axis cellAxis(String reference, String position) {
        return switch (position) {
            case "", "left", "inline" -> new Axis(reference, "", 0);
            case "center", "right", "top", "bottom", "inside", "outside" -> new Axis(reference, position, 0);
            default -> new Axis(reference, "", pt(position, 0));
        };
    }

    private static float frameHeight(float height, String rule) {
        return "auto".equals(rule) ? 0 : Math.max(0, height);
    }

    public ParagraphFrame tableFrame(Element first) {
        if (first == null) return null;
        var p = paragraphLayers(first, styleId(first), CellStyle.NONE);
        return pageFrame(p.element("framePr"), p);
    }

    // 首格段落的局部 framePr 逐属性覆盖样式。同一轴的对齐与坐标取自最近的同一层。
    // 定位必须保留明示 left，否则与后续同框题注分组时会把左对齐误当作零偏移。
    private record FrameSource(Element frame, Properties cascade) {
        String get(String key) {
            return cascade == null ? attr(frame, key) : cascade.get("framePr", key);
        }

        Element axis(String coordinate) {
            if (cascade == null) return frame;
            for (var layer : Lists.reversed(cascade.layers)) {
                var value = child(layer, "framePr");
                if (!attr(value, coordinate).isEmpty() || !attr(value, coordinate + "Align").isEmpty()) return value;
            }
            return null;
        }
    }

    private ParagraphFrame pageFrame(Element node, Properties layers) {
        if (node == null) return null;
        var frame = new FrameSource(node, layers);
        if (!List.of("", "none").contains(frame.get("dropCap"))) return null;
        Element xSource = frame.axis("x"), ySource = frame.axis("y");
        String align = attr(xSource, "xAlign");
        String yAlign = attr(ySource, "yAlign");
        String horizontal = or(frame.get("hAnchor"), "margin");
        String vertical = or(frame.get("vAnchor"), "margin");
        if (!List.of("page", "margin", "text").contains(vertical)
                || !List.of("page", "margin", "text").contains(horizontal)) return null;
        if (yAlign.equals("inline")) yAlign = "";
        float y = yAlign.isEmpty() ? pt(attr(ySource, "y"), 0) : 0;
        float width = pt(frame.get("w"), 0);
        String kind = frame.get("wrap");
        if (width <= 0 && align.isEmpty() && attr(xSource, "x").isEmpty()
                && yAlign.isEmpty() && attr(ySource, "y").isEmpty() && !kind.equals("around")) return null;
        if (!List.of("", "left", "center", "right", "inside", "outside").contains(align)) return null;
        float x = pt(attr(xSource, "x"), 0), declaredHeight = pt(frame.get("h"), 0);
        float h = Math.max(0, pt(frame.get("hSpace"), 0)), v = Math.max(0, pt(frame.get("vSpace"), 0));
        // Word 以相对文字的左对齐、零偏移和自动环绕表示普通段落。inline 不单独建立框。
        // 明示纸张或页边距横锚、非零尺寸、纵向对齐、around / notBeside / none 仍参与定位。
        if (width == 0 && declaredHeight == 0 && (align.isEmpty() || align.equals("left"))
                && x == 0 && y == 0 && yAlign.isEmpty() && (kind.isEmpty() || kind.equals("auto"))) {
            if (horizontal.equals("text")) return null;
            // 旧转换器在段落默认值中只写零尺寸、左对齐和零偏移。
            if (frame.get("hAnchor").isEmpty() && vertical.equals("margin") && h == 0 && v == 0
                    && kind.isEmpty()) return null;
        }
        float height = frameHeight(declaredHeight, frame.get("hRule"));
        // 兼容模式 14 及以前的零偏移按文字锚处理，忽略垂直环绕距离。显式 top 仍服从原纵锚。
        if (legacyLayout && yAlign.isEmpty() && y == 0) {
            vertical = "text";
            v = 0;
        }
        // Word 对文字锚应用 [MS-DOC] sprmPDyaAbs 中的负数位置码，单位仍为 twip。
        if (vertical.equals("text")) y = switch (yAlign) {
            case "top" -> -.2f;
            case "center" -> -.4f;
            case "bottom" -> -.6f;
            case "inside" -> -.8f;
            case "outside" -> -1f;
            default -> y;
        };
        // 图文框的 auto、around 允许侧排。仅 notBeside 排除整行。
        var wrap = kind.equals("none") ? null : new Wrap(v, v, h, h,
                kind.equals("notBeside") ? Wrap.Side.TOP_BOTTOM : Wrap.Side.BOTH, List.of());
        return new ParagraphFrame(new Axis(horizontal, align, align.isEmpty() ? x : 0),
                new Axis(vertical, yAlign, y), Math.max(0, width), height,
                height > 0 && "exact".equals(frame.get("hRule")), wrap);
    }

    public PageBorders pageBorders(Element e) {
        var source = child(e, "top");
        var top = shadowBorder(source);
        var right = shadowBorder(child(e, "right"));
        var bottom = shadowBorder(child(e, "bottom"));
        var left = shadowBorder(child(e, "left"));
        // 艺术页框以磅计宽。普通边线仍以八分之一磅计，混合边框不能按一张完整图案绘制。
        if (PageOrnament.supported(top, right, bottom, left)) {
            var edge = BorderRules.border(top.edge().kind(), number(attr(source, "sz"), 4), top.edge().color());
            top = right = bottom = left = new Border(edge, top.space());
        }
        return new PageBorders(top, right, bottom, left, attr(e, "display"), "page".equals(attr(e, "offsetFrom")),
                "back".equals(attr(e, "zOrder")), excludeHeader, excludeFooter);
    }

    private Border shadowBorder(Element side) {
        var base = border(side);
        return List.of("1", "true", "on").contains(attr(side, "shadow"))
                ? new Border(base.edge(), base.space(), true) : base;
    }

    private ParagraphBorders borders(Properties p) {
        if (p.element("pBdr") == null) return ParagraphBorders.NONE;
        return new ParagraphBorders(horizontalRule(p.side("pBdr", "top")), shadowBorder(p.side("pBdr", "right")),
                horizontalRule(p.side("pBdr", "bottom")), shadowBorder(p.side("pBdr", "left")),
                horizontalRule(p.side("pBdr", "between")));
    }

    private Border horizontalRule(Element side) {
        // 段落上、下及段间线的 none 只隐藏笔画，仍占用 space。nil 取消整条边。
        if (side != null && "none".equals(val(side))) {
            return new Border(Border.NONE.edge(), Math.max(0, number(attr(side, "space"), 0)));
        }
        return shadowBorder(side);
    }

    private Border border(Element side) {
        if (!on(side) || "nil".equals(val(side))) return Border.NONE;
        return new Border(edge(side), Math.max(0, number(attr(side, "space"), 0)));
    }

    public Edge edge(Element e) {
        if (e == null) return new Edge(0, "000000", false);
        return BorderRules.border(val(e), number(attr(e, "sz"), 4) / 8f,
                themed(e, "color", "themeColor", "000000"));
    }

    private record IndentOrigin(Element properties, boolean control) {}

    private static IndentOrigin indentOrigin(Element paragraph) {
        var nodes = paragraph.getElementsByTagNameNS("*", "*");
        for (int i = 0; nodes.item(i) instanceof Element node; i++) {
            switch (node.getLocalName()) {
                // 隐式起始标记只继承段落样式，不继承段尾标记和包内文字的直接格式。
                case "hyperlink", "sdt", "fldSimple" -> { return new IndentOrigin(null, true); }
                case "r" -> {
                    for (var item : children(node)) {
                        switch (item.getLocalName()) {
                            // 段首注音的基文决定字符缩进。rt 在 XML 中排在前面，字号不能用来量正文。
                            case "ruby" -> {
                                for (var run : WordReader.content(child(item, "rubyBase"))) {
                                    if ("r".equals(run.getLocalName()) && WordReader.content(run).stream()
                                            .anyMatch(t -> "t".equals(t.getLocalName()) && !wordText(t).isEmpty()))
                                        return new IndentOrigin(child(run, "rPr"), false);
                                }
                            }
                            case "fldChar", "tab" -> { return new IndentOrigin(child(node, "rPr"), true); }
                            case "t" -> {
                                if (!wordText(item).isEmpty()) return new IndentOrigin(child(node, "rPr"), false);
                            }
                            case "softHyphen", "noBreakHyphen" -> { return new IndentOrigin(child(node, "rPr"), false); }
                        }
                    }
                    // 浮图锚点属于外段，不能进入文本框查找内段文字。
                    if (find(node, "drawing") != null || find(node, "pict") != null)
                        return new IndentOrigin(child(node, "rPr"), false);
                }
            }
        }
        return null;
    }

    private record Indent(float points, int characters) {
        float raw(float size) { return characters == 0 ? points : size * characters / 100; }
        float resolve(float size) { return characters == 0 ? points : indentPoints(raw(size)); }
    }

    // 左右缩进有新旧属性名，首行与悬挂则是相反方向的同一个量。
    private static Indent indent(Properties p, String key, String preferred) {
        boolean signed = preferred.equals("hanging");
        String points = "";
        int characters = 0, fallback = 0;
        boolean negative = false;
        for (var layer : p.layers) {
            var ind = child(layer, "ind");
            if (ind == null) continue;
            var main = attr(ind, preferred);
            var raw = or(main, attr(ind, key));
            if (!raw.isEmpty()) {
                points = raw;
                negative = signed && !main.isEmpty();
            }
            var units = attr(ind, preferred + "Chars");
            var value = or(units, attr(ind, key + "Chars"));
            if (!value.isEmpty()) {
                characters = number(value, 0) * (signed && !units.isEmpty() ? -1 : 1);
                // 基础样式只写了字符值而后续又清零时，Word 仍把旧数值作为 twip 后备量。
                if (characters != 0) fallback = characters;
            }
        }
        return new Indent(points.isEmpty() ? fallback / 20f : pt(points, 0) * (negative ? -1 : 1), characters);
    }

    private float space(Element paragraph, Properties p, String name, float grid,
                        ListReference list, Numbering numbering, CellStyle cell) {
        String automatic = p.get("spacing", name + "Autospacing");
        if (!addSpacing && paragraph != null && (automatic.equals("1") || automatic.equals("true") || automatic.equals("on"))) {
            boolean before = name.equals("before");
            var container = WordReader.blockParent(paragraph);
            boolean inCell = container != null && "tc".equals(container.getLocalName());
            // 自动段距覆盖固定磅值。单元格末尾的列表保留段后距，普通段落不保留。
            var adjacent = neighbor(paragraph, before);
            String definition = numbering.definition(list.id(), list.index());
            if (adjacent == null && (before || inCell && definition.isEmpty())) return 0;
            // 紧跟浮表的锚定段落不加自动段前距，普通表格仍按相邻块处理。
            if (before && "tbl".equals(adjacent.getLocalName())
                    && Tables.position(adjacent, child(child(adjacent, "tblPr"), "tblpPr"),
                            legacyLayout, keepFloatingTables, false) != null) return 0;
            // 连续列表共用同一 abstractNum 时不产生自动段距。预读相邻段落不能推进编号。
            if (!definition.isEmpty() && adjacent != null && "p".equals(adjacent.getLocalName())) {
                var other = paragraphLayers(adjacent, styleId(adjacent), cell);
                var ref = listReference(other, numbering);
                if (definition.equals(numbering.definition(ref.id(), ref.index()))) return 0;
            }
            return 14;
        }
        // 行数与磅值各自沿样式链继承。显式 0 行只取消按行计量，仍使用继承的磅值。
        int count = number(p.get("spacing", name + "Lines"), 0);
        if (count > 0) return count * (grid > 0 ? grid : 12f) / 100;
        return pt(p.get("spacing", name), missingParagraphDefaults && name.equals("after") ? 8 : 0);
    }

    public boolean hiddenParagraph(Element p, CellStyle cell) {
        String id = styleId(p);
        if (!runProperties(id, cell, directProperty(p, "rPr")).toggle("vanish")) return false;
        return hiddenRuns(p, id, cell);
    }

    private boolean hiddenRuns(Element parent, String id, CellStyle cell) {
        for (var item : WordReader.content(parent)) {
            switch (item.getLocalName()) {
                case "pPr", "bookmarkStart", "bookmarkEnd", "proofErr" -> { }
                case "r" -> {
                    if (!runProperties(id, cell, child(item, "rPr")).toggle("vanish")) return false;
                }
                case "hyperlink" -> {
                    if (!hiddenRuns(item, id, cell)) return false;
                }
                default -> { return false; }
            }
        }
        return true;
    }

    public TextStyle text(String paragraphId, CellStyle cell, Element... properties) {
        return text(runProperties(paragraphId, cell, properties), CharGrid.NONE, cell.background());
    }

    public TextStyle text(ParagraphContext p, Element direct) {
        return text(runProperties(p.styleId(), p.cell(), direct), p.chars(),
                or(p.style().shading().background(), p.cell().background()), p.box());
    }

    public TextStyle lineMark(ParagraphContext p, Element direct, TextStyle original) {
        if (!p.style().rtl()) return original;
        return text(runProperties(p.styleId(), p.cell(), direct), p.chars(),
                or(p.style().shading().background(), p.cell().background()), p.box(), TextRole.BIDI_MARK)
                .withEmbedding(original.fonts().embedding());
    }

    private boolean tocLink(String paragraphId, String character) {
        if (character.isEmpty()) return false;
        if (!"Hyperlink".equalsIgnoreCase(character)
                && !"Hyperlink".equalsIgnoreCase(val(child(styles.get(character), "name")))) return false;
        return TOC.matcher(paragraphId).matches()
                || TOC.matcher(val(child(styles.get(paragraphId), "name"))).matches();
    }

    private Properties runProperties(String paragraphId, CellStyle cell, Element... properties) {
        var r = paragraphProperties(styles.resolveOrDefault(paragraphId, "paragraph"), "rPr", cell);
        for (var direct : properties) {
            String character = val(child(direct, "rStyle"));
            if (!tocLink(paragraphId, character)) {
                addCharacterStyle(r, character);
            }
            r.add(direct);
        }
        return r;
    }

    private Decoration decoration(Properties r, TextEffects effects) {
        Border frame = border(r.element("bdr"));
        var emphasis = switch (r.get("em", "val")) {
            case "dot" -> Emphasis.DOT;
            case "comma" -> Emphasis.COMMA;
            case "circle" -> Emphasis.CIRCLE;
            case "underDot" -> Emphasis.UNDER_DOT;
            default -> Emphasis.NONE;
        };
        int strikes = r.flag("dstrike") ? 2 : r.toggle("strike") ? 1 : 0;
        // Word 允许仅覆盖下划线颜色。空的 w:u 不会自行添加单线，显式 none 才关闭继承。
        String type = r.get("u", "val");
        if (type.isEmpty() || type.equals("none") || type.equals("0") || type.equals("off") || type.equals("false")) {
            return strikes == 0 && effects == null && frame == Border.NONE && emphasis == Emphasis.NONE
                    ? Decoration.NONE : new Decoration("", "", strikes, effects, frame, emphasis);
        }
        for (var layer : Lists.reversed(r.layers)) {
            var u = child(layer, "u");
            if (!attr(u, "color").isEmpty() || !attr(u, "themeColor").isEmpty()) {
                return new Decoration(type, themed(u, "color", "themeColor", ""), strikes, effects, frame, emphasis);
            }
        }
        return new Decoration(type, "", strikes, effects, frame, emphasis);
    }

    // 文本框只继承本框的默认字色和立体文字设置，不沿用外层组合或表格的属性。
    private record BoxText(String ink, Element body) {
        static final BoxText NONE = new BoxText("", null);
    }

    private BoxText boxText(Element p) {
        if (p == null || !(p.getParentNode() instanceof Element box) || !"txbxContent".equals(box.getLocalName())
                || !(box.getParentNode() instanceof Element txbx) || !"txbx".equals(txbx.getLocalName())
                || !(txbx.getParentNode() instanceof Element owner)) return BoxText.NONE;
        String ink = drawingColor(child(child(owner, "style"), "fontRef"), "");
        if (ink.isEmpty()) {
            var fill = child(child(owner, "spPr"), "solidFill");
            if (fill != null) ink = automaticInk(drawingColor(fill, ""), DrawingPaint.opacity(fill, 1));
        }
        return new BoxText(ink, child(owner, "bodyPr"));
    }

    private TextStyle text(Properties r, CharGrid chars, String background) {
        return text(r, chars, background, BoxText.NONE);
    }

    private TextStyle text(Properties r, CharGrid chars, String background, BoxText box) {
        return text(r, chars, background, box, TextRole.RUN);
    }

    private enum TextRole { RUN, BIDI_MARK, BIDI_NUMBER }

    private TextStyle text(Properties r, CharGrid chars, String background, BoxText box, TextRole role) {
        String highlight = highlight(val(r.element("highlight")));
        boolean rtl = role == TextRole.BIDI_NUMBER || r.flag("rtl");
        boolean complex = rtl || r.flag("cs");
        // sz 和 szCs 各自沿样式链解析。未设复杂文字字号时，普通文字的直接字号也不跨槽继承。
        // 双向段落的空行标记以 szCs 定高。段落方向不改变普通文字，也不切换标记的字体槽。
        String size = val(r.element(complex || role == TextRole.BIDI_MARK ? "szCs" : "sz"));
        float points = size.isEmpty() ? baseSize : halfPoints(size, 10);
        var setting = r.element("kern");
        String kern = val(setting);
        float kernFrom = halfPoints(kern, 0);
        // 负值表示显式关闭，零表示没有指定，正值保留字号门槛。
        if (setting != null && kernFrom == 0) kernFrom = -1;
        var effects = TextEffects.read(this, r, Math.max(.5f, points), box.body());
        var shade = highlight.isEmpty() ? shading(r.element("shd")) : new CellFill(highlight, "", 0);
        var color = r.element("color");
        String paper = or(shade.background(), background);
        String auto = paper.isEmpty() && !box.ink().isEmpty() ? box.ink() : automaticInk(paper);
        String ink = themed(color, "val", "themeColor", auto);
        String width = val(r.element("w"));
        int percent = number(width.endsWith("%") ? width.substring(0, width.length() - 1) : width, 100);
        // Word 对 ST_TextScale 的有效范围为 1 到 600，不能让异常值把整段文字压成零宽。
        float scaleX = percent >= 1 && percent <= 600 ? percent / 100f : 1;
        // rPrDefault 整体缺省时由应用决定默认字符属性。Word 对西文和部分东亚标点启用
        // 字偶距。空的 rPrDefault 仍算已提供，noPunctuationKerning 单独控制标点。
        boolean implicitKerning = setting == null && missingRunDefaults;
        var face = runFonts(r, implicitKerning, rtl);
        float tracking = pt(val(r.element("spacing")), 0);
        // 原始字距在全半角平衡加倍前先就近取到 1/4096 磅。跨文字段仍逐段取整。
        // fitText 的字距是整组宽度缓存，不参与普通文字的字距量化。
        if (r.element("fitText") == null)
            tracking = nearestLayoutUnit(tracking);
        if (!r.enabled("snapToGrid")) chars = CharGrid.NONE;
        // 关闭对齐网格只取消网格增量，显式字距仍遵循文档的全半角规则。
        if (fixedHangul && tracking != 0 && !chars.fixedHangul())
            chars = new CharGrid(chars.extra(), chars.pitch(), chars.balanceSpaces(), true);
        return new TextStyle(face, Math.max(.5f, points), effects == null ? ink : or(effects.color(), ink),
                shade, r.toggle(complex ? "bCs" : "b"),
                r.toggle(complex ? "iCs" : "i"), decoration(r, effects),
                or(val(r.element("vertAlign")), "baseline"),
                halfPoints(val(r.element("position")), 0), tracking, kernFrom, chars,
                r.toggle("vanish"), r.flag("webHidden"), r.capitals(), scaleX);
    }

    private RunFonts runFonts(Properties r, boolean implicitKerning, boolean rtl) {
        String ascii = family(r, "ascii");
        String high = family(r, "hAnsi");
        String east = family(r, "eastAsia");
        String language = or(r.get("lang", "eastAsia"), eastLanguage);
        var languages = new RunLanguages(r.get("lang", "val"), language, r.get("lang", "bidi"));
        String complex = rtl || r.flag("cs") ? or(family(r, "cs"), or(ascii, defaultComplex)) : "";
        String ligatures = val(r.element("ligatures"));
        if (!openType && !ligatures.isEmpty()) ligatures = "none";
        if (openType && missingRunDefaults && ligatures.isEmpty()) ligatures = "standard";
        // ASCII 和扩展西文分别沿样式链继承。只指定了其中一项时，另一项仍使用文档缺省字体。
        return new RunFonts(or(ascii, defaultLatin), or(high, defaultLatin),
                or(east, defaultEast), "eastAsia".equals(r.get("rFonts", "hint")),
                language.regionMatches(true, 0, "zh", 0, 2),
                PunctuationPairs.forLanguage(language), implicitKerning, punctuationKerning, complex, rtl,
                ligatures, openType, val(r.element("numForm")), val(r.element("numSpacing")),
                // MS-OI29500 §2.1.85，标为不校对的文字也不参与自动断字。
                hyphenation == null || r.flag("noProof") ? null : HyphenationRules.forLanguage(languages.western()),
                0, languages, eastSpacing);
    }

    private String family(Properties r, String slot) {
        for (var layer : Lists.reversed(r.layers)) {
            var f = child(layer, "rFonts");
            String theme = attr(f, slot.equals("cs") ? "cstheme" : slot + "Theme");
            // 仅对刚刷新的日期，东亚槽借用西文主题时按控件的 lid 查补充字体。
            // 已指定东亚字体的文字、未刷新控件和普通段落仍走原有选择。
            if (controls != null && slot.equals("eastAsia") && attr(f, slot).isEmpty()
                    && (theme.equals("majorHAnsi") || theme.equals("minorHAnsi"))) {
                String script = controls.dateScript(Lists.last(r.layers));
                if (!script.isEmpty()) {
                    String supplemental = fonts.get(theme.substring(0, 5) + "/" + script);
                    if (supplemental != null) return supplemental;
                }
            }
            String name = or(fonts.getOrDefault(theme, ""), attr(f, slot));
            if (!name.isEmpty()) return name;
        }
        // 文档显式请求了复杂文字主题，但主题的 cs 为空且没有可用的补充字体。
        // 只有确实未指定该槽时才允许沿用本段的西文字体。
        if (slot.equals("cs")) {
            String theme = r.get("rFonts", "cstheme");
            if (theme.equals("majorBidi") || theme.equals("minorBidi")) return defaultComplex;
        }
        return "";
    }

    private static final String[] ACCENTS = {"5B9BD5", "ED7D31", "A5A5A5", "FFC000", "4472C4", "70AD47"};

    public String accent(int index) {
        return drawingTheme.accent(index);
    }

    public String drawingFont(String group, boolean east) {
        return drawingTheme.drawingFont(group, east);
    }

    public UnicodeLayout unicode() { return unicode; }
    public RunLanguages drawingLanguages() { return drawingLanguages; }

    public String drawingComplexFont(String group, String tag) {
        return drawingTheme.drawingComplexFont(group, tag);
    }

    // DrawingML 样式矩阵从 1 开始。1001 起指向背景填充表。0 和 1000 不指定填充。
    public Element themeFill(int index) {
        return index > 1000 ? at(themeBackgrounds, index - 1000) : index == 1000 ? null : at(themeFills, index);
    }

    public Element themeEffect(Element reference) {
        return at(themeEffects, number(attr(reference, "idx"), 0));
    }

    private static Element at(List<Element> items, int index) {
        return index > 0 && index <= items.size() ? items.get(index - 1) : null;
    }

    public Element themeLine(Element reference) {
        return at(themeLines, number(attr(reference, "idx"), 0));
    }

    public float themeLineWidth(Element reference) {
        int index = number(attr(reference, "idx"), 0);
        if (index <= 0) return 0;
        if (index > themeLines.size()) return 1;
        var line = themeLines.get(index - 1);
        return child(line, "noFill") == null ? number(attr(line, "w"), 12700) / 12700f : 0;
    }

    // ECMA-376 §20.1.10.47。文档也可能使用 dk、med、lt 缩写和 grey 拼法。
    public static String presetColor(String key, String fallback) {
        return switch (key.toLowerCase(java.util.Locale.ROOT)) {
            case "aliceblue" -> "F0F8FF";
            case "antiquewhite" -> "FAEBD7";
            case "aqua", "cyan" -> "00FFFF";
            case "aquamarine" -> "7FFFD4";
            case "azure" -> "F0FFFF";
            case "beige" -> "F5F5DC";
            case "bisque" -> "FFE4C4";
            case "black" -> "000000";
            case "blanchedalmond" -> "FFEBCD";
            case "blue" -> "0000FF";
            case "blueviolet" -> "8A2BE2";
            case "brown" -> "A52A2A";
            case "burlywood" -> "DEB887";
            case "cadetblue" -> "5F9EA0";
            case "chartreuse" -> "7FFF00";
            case "chocolate" -> "D2691E";
            case "coral" -> "FF7F50";
            case "cornflowerblue" -> "6495ED";
            case "cornsilk" -> "FFF8DC";
            case "crimson" -> "DC143C";
            case "darkblue", "dkblue" -> "00008B";
            case "darkcyan", "dkcyan" -> "008B8B";
            case "darkgoldenrod", "dkgoldenrod" -> "B8860B";
            case "darkgray", "darkgrey", "dkgray", "dkgrey" -> "A9A9A9";
            case "darkgreen", "dkgreen" -> "006400";
            case "darkkhaki", "dkkhaki" -> "BDB76B";
            case "darkmagenta", "dkmagenta" -> "8B008B";
            case "darkolivegreen", "dkolivegreen" -> "556B2F";
            case "darkorange", "dkorange" -> "FF8C00";
            case "darkorchid", "dkorchid" -> "9932CC";
            case "darkred", "dkred" -> "8B0000";
            case "darksalmon", "dksalmon" -> "E9967A";
            case "darkseagreen", "dkseagreen" -> "8FBC8F";
            case "darkslateblue", "dkslateblue" -> "483D8B";
            case "darkslategray", "darkslategrey", "dkslategray", "dkslategrey" -> "2F4F4F";
            case "darkturquoise", "dkturquoise" -> "00CED1";
            case "darkviolet", "dkviolet" -> "9400D3";
            case "deeppink" -> "FF1493";
            case "deepskyblue" -> "00BFFF";
            case "dimgray", "dimgrey" -> "696969";
            case "dodgerblue" -> "1E90FF";
            case "firebrick" -> "B22222";
            case "floralwhite" -> "FFFAF0";
            case "forestgreen" -> "228B22";
            case "fuchsia", "magenta" -> "FF00FF";
            case "gainsboro" -> "DCDCDC";
            case "ghostwhite" -> "F8F8FF";
            case "gold" -> "FFD700";
            case "goldenrod" -> "DAA520";
            case "gray", "grey" -> "808080";
            case "green" -> "008000";
            case "greenyellow" -> "ADFF2F";
            case "honeydew" -> "F0FFF0";
            case "hotpink" -> "FF69B4";
            case "indianred" -> "CD5C5C";
            case "indigo" -> "4B0082";
            case "ivory" -> "FFFFF0";
            case "khaki" -> "F0E68C";
            case "lavender" -> "E6E6FA";
            case "lavenderblush" -> "FFF0F5";
            case "lawngreen" -> "7CFC00";
            case "lemonchiffon" -> "FFFACD";
            case "lightblue", "ltblue" -> "ADD8E6";
            case "lightcoral", "ltcoral" -> "F08080";
            case "lightcyan", "ltcyan" -> "E0FFFF";
            case "lightgoldenrodyellow", "ltgoldenrodyellow" -> "FAFAD2";
            case "lightgray", "lightgrey", "ltgray", "ltgrey" -> "D3D3D3";
            case "lightgreen", "ltgreen" -> "90EE90";
            case "lightpink", "ltpink" -> "FFB6C1";
            case "lightsalmon", "ltsalmon" -> "FFA07A";
            case "lightseagreen", "ltseagreen" -> "20B2AA";
            case "lightskyblue", "ltskyblue" -> "87CEFA";
            case "lightslategray", "lightslategrey", "ltslategray", "ltslategrey" -> "778899";
            case "lightsteelblue", "ltsteelblue" -> "B0C4DE";
            case "lightyellow", "ltyellow" -> "FFFFE0";
            case "lime" -> "00FF00";
            case "limegreen" -> "32CD32";
            case "linen" -> "FAF0E6";
            case "maroon" -> "800000";
            case "medaquamarine", "mediumaquamarine" -> "66CDAA";
            case "medblue", "mediumblue" -> "0000CD";
            case "medorchid", "mediumorchid" -> "BA55D3";
            case "medpurple", "mediumpurple" -> "9370DB";
            case "medseagreen", "mediumseagreen" -> "3CB371";
            case "medslateblue", "mediumslateblue" -> "7B68EE";
            case "medspringgreen", "mediumspringgreen" -> "00FA9A";
            case "medturquoise", "mediumturquoise" -> "48D1CC";
            case "medvioletred", "mediumvioletred" -> "C71585";
            case "midnightblue" -> "191970";
            case "mintcream" -> "F5FFFA";
            case "mistyrose" -> "FFE4E1";
            case "moccasin" -> "FFE4B5";
            case "navajowhite" -> "FFDEAD";
            case "navy" -> "000080";
            case "oldlace" -> "FDF5E6";
            case "olive" -> "808000";
            case "olivedrab" -> "6B8E23";
            case "orange" -> "FFA500";
            case "orangered" -> "FF4500";
            case "orchid" -> "DA70D6";
            case "palegoldenrod" -> "EEE8AA";
            case "palegreen" -> "98FB98";
            case "paleturquoise" -> "AFEEEE";
            case "palevioletred" -> "DB7093";
            case "papayawhip" -> "FFEFD5";
            case "peachpuff" -> "FFDAB9";
            case "peru" -> "CD853F";
            case "pink" -> "FFC0CB";
            case "plum" -> "DDA0DD";
            case "powderblue" -> "B0E0E6";
            case "purple" -> "800080";
            case "red" -> "FF0000";
            case "rosybrown" -> "BC8F8F";
            case "royalblue" -> "4169E1";
            case "saddlebrown" -> "8B4513";
            case "salmon" -> "FA8072";
            case "sandybrown" -> "F4A460";
            case "seagreen" -> "2E8B57";
            case "seashell" -> "FFF5EE";
            case "sienna" -> "A0522D";
            case "silver" -> "C0C0C0";
            case "skyblue" -> "87CEEB";
            case "slateblue" -> "6A5ACD";
            case "slategray", "slategrey" -> "708090";
            case "snow" -> "FFFAFA";
            case "springgreen" -> "00FF7F";
            case "steelblue" -> "4682B4";
            case "tan" -> "D2B48C";
            case "teal" -> "008080";
            case "thistle" -> "D8BFD8";
            case "tomato" -> "FF6347";
            case "turquoise" -> "40E0D0";
            case "violet" -> "EE82EE";
            case "wheat" -> "F5DEB3";
            case "white" -> "FFFFFF";
            case "whitesmoke" -> "F5F5F5";
            case "yellow" -> "FFFF00";
            case "yellowgreen" -> "9ACD32";
            default -> fallback;
        };
    }

    public DrawingTheme drawingTheme() { return drawingTheme; }

    public String drawingColor(Element fill, String fallback) {
        return drawingTheme.drawingColor(fill, fallback);
    }

    public String drawingValue(Element e, String fallback) {
        return drawingTheme.drawingValue(e, fallback);
    }

    /** 部件内的主题值快照。覆盖只替换明示键，显式颜色和色彩变换仍走同一个解析器。 */
    public static final class DrawingTheme {
        private final Map<String, String> palette;
        private final Map<String, String> fonts;

        private DrawingTheme(Map<String, String> palette, Map<String, String> fonts) {
            this.palette = Map.copyOf(palette);
            this.fonts = Map.copyOf(fonts);
        }

        public DrawingTheme override(Element part) {
            if (part == null) return this;
            var colors = new HashMap<>(palette);
            for (var key : children(child(part, "clrScheme"))) {
                var color = drawingColor(key, "");
                if (!color.isEmpty()) colors.put(key.getLocalName(), color);
            }
            var faces = new HashMap<>(fonts);
            for (String group : List.of("major", "minor")) {
                var set = child(child(part, "fontScheme"), group + "Font");
                String latin = attr(child(set, "latin"), "typeface");
                String east = attr(child(set, "ea"), "typeface");
                if (!latin.isBlank()) faces.put(group + "Latin", latin);
                if (!east.isBlank()) faces.put(group + "EastAsia", east);
                String complex = attr(child(set, "cs"), "typeface");
                if (!complex.isBlank()) faces.put(group + "Bidi", complex);
                for (var entry : children(set)) {
                    String script = attr(entry, "script"), family = attr(entry, "typeface");
                    if (!script.isBlank() && !family.isBlank()) faces.put(group + "/" + script, family);
                }
            }
            return new DrawingTheme(colors, faces);
        }

        public String accent(int index) {
            int i = Math.floorMod(index, ACCENTS.length);
            return palette.getOrDefault("accent" + (i + 1), ACCENTS[i]);
        }

        public String drawingFont(String group, boolean east) {
            return or(fonts.getOrDefault(group + (east ? "EastAsia" : "Latin"), ""), east ? "宋体" : "Calibri");
        }

        public String drawingComplexFont(String group, String tag) {
            String script = LanguageDefaults.script(Locale.forLanguageTag(tag));
            return or(fonts.getOrDefault(group + "/" + script, ""), fonts.getOrDefault(group + "Bidi", ""));
        }

        public String drawingColor(Element fill, String fallback) {
            for (var element : children(fill)) {
                switch (element.getLocalName()) {
                    case "srgbClr", "scrgbClr", "hslClr", "sysClr", "schemeClr", "prstClr" -> {
                        return drawingValue(element, fallback);
                    }
                }
            }
            return fallback;
        }

        public String drawingValue(Element e, String fallback) {
            switch (e.getLocalName()) {
                case "prstClr" -> { return transformColor(e, presetColor(val(e), fallback)); }
                case "srgbClr" -> { return transformColor(e, color(val(e), fallback)); }
                case "hslClr" -> {
                    var color = new Hsl(number(attr(e, "hue"), 0) / 21600000d,
                            fraction(attr(e, "sat")), fraction(attr(e, "lum")));
                    return transformColor(e, color.color());
                }
                case "scrgbClr" -> {
                    return transformColor(e, rgb(srgb(fraction(attr(e, "r"))),
                            srgb(fraction(attr(e, "g"))), srgb(fraction(attr(e, "b")))));
                }
                case "sysClr" -> { return transformColor(e, color(attr(e, "lastClr"), fallback)); }
                case "schemeClr" -> { }
                default -> { return fallback; }
            }
            String name = val(e);
            String token = switch (name) {
                case "bg1" -> "lt1";
                case "bg2" -> "lt2";
                case "tx1" -> "dk1";
                case "tx2" -> "dk2";
                default -> name;
            };
            String base = palette.getOrDefault(token, switch (token) {
                case "lt1" -> "FFFFFF";
                case "dk1" -> "000000";
                default -> fallback;
            });
            return transformColor(e, base);
        }
    }

    // DrawingML 的色相以一周为 1，hue / hueOff 的原始单位为 1/60000 度。变换之间保留浮点精度。
    public record Hsl(double hue, double saturation, double lightness) {
        public static Hsl of(String color) {
            int v = Integer.parseInt(color, 16);
            return of((v >> 16) / 255d, (v >> 8 & 255) / 255d, (v & 255) / 255d);
        }

        static Hsl of(double r, double g, double b) {
            double max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
            double l = (max + min) / 2, span = max - min;
            if (span == 0) return new Hsl(0, 0, l);
            double h = max == r ? (g - b) / span : max == g ? 2 + (b - r) / span : 4 + (r - g) / span;
            return new Hsl((h + 6) % 6 / 6, span / (2 * Math.min(l, 1 - l)), l);
        }

        public String mix(Hsl other, double t) {
            return new Hsl(hue + t * (other.hue - hue), saturation + t * (other.saturation - saturation),
                    lightness + t * (other.lightness - lightness)).color();
        }

        String color() {
            var c = channels(hue);
            return rgb(c[0], c[1], c[2]);
        }

        double[] channels(double angle) {
            double h = 12 * Numbers.clamp(angle, 0, 1);
            double l = Numbers.clamp(lightness, 0, 1);
            double a = Math.min(l, 1 - l) * Numbers.clamp(saturation, 0, 1);
            return new double[]{l - a * channel(h), l - a * channel((h + 8) % 12), l - a * channel((h + 4) % 12)};
        }

        private static double channel(double k) {
            return Numbers.clamp(Math.min(k - 3, 9 - k), -1, 1);
        }
    }

    // DrawingML 的 shade 和 tint 在 scRGB 的线性亮度上与黑、白混合。
    // lumMod / lumOff 则调整 HSL 亮度。按照 XML 中的次序应用，不对渐变色站重复变换。
    public static String transformColor(Element spec, String value) {
        if (spec == null || value.isEmpty() || !spec.hasChildNodes()) return value;
        int rgb = Integer.parseInt(value, 16);
        double[] c = {(rgb >> 16) / 255d, (rgb >> 8 & 255) / 255d, (rgb & 255) / 255d};
        for (var op : children(spec)) {
            String kind = op.getLocalName();
            double amount = fraction(val(op));
            if (kind.equals("shade") || kind.equals("tint")) {
                double mix = Numbers.clamp(amount, 0, 1);
                double white = kind.equals("tint") ? 1 - mix : 0;
                for (int i = 0; i < 3; i++) c[i] = blend(c[i], mix, white);
                continue;
            }
            if (kind.equals("hueOff") || kind.equals("hueMod") || kind.equals("hue")) {
                var hsl = Hsl.of(c[0], c[1], c[2]);
                double angle = number(val(op), 0) / 21600000d;
                c = hsl.channels(switch (kind) {
                    case "hueMod" -> hsl.hue() * amount;
                    case "hueOff" -> hsl.hue() + angle;
                    default -> angle;
                });
                continue;
            }
            double old = lightness(c);
            if (kind.equals("satMod") || kind.equals("satOff") || kind.equals("sat")) {
                double span = Math.min(old, 1 - old);
                if (span == 0) continue;
                double sat = (Math.max(c[0], Math.max(c[1], c[2])) - old) / span;
                double next = Numbers.clamp(switch (kind) {
                    case "satMod" -> sat * amount;
                    case "satOff" -> sat + amount;
                    default -> amount;
                }, 0, 1);
                // 灰色无色相。其余颜色保持色相和亮度，只改变距灰轴的距离。
                if (sat > 0) for (int i = 0; i < 3; i++) c[i] = old + (c[i] - old) * next / sat;
                continue;
            }
            double light = Numbers.clamp(switch (kind) {
                case "lumMod" -> old * amount;
                case "lumOff" -> old + amount;
                case "lum" -> amount;
                default -> old;
            }, 0, 1);
            setLightness(c, old, light);
        }
        return rgb(c[0], c[1], c[2]);
    }

    private static double lightness(double[] c) {
        return (Math.max(c[0], Math.max(c[1], c[2])) + Math.min(c[0], Math.min(c[1], c[2]))) / 2;
    }

    private static void setLightness(double[] c, double old, double light) {
        if (light == old) return;
        double scale = old == 0 || old == 1 ? 0 : Math.min(light, 1 - light) / Math.min(old, 1 - old);
        for (int i = 0; i < 3; i++) c[i] = light + scale * (c[i] - old);
    }

    public static double fraction(String value) {
        return fraction(value, 0);
    }

    public static double fraction(String value, int fallback) {
        if (!value.endsWith("%")) return number(value, fallback * 100000) / 100000d;
        try {
            double v = Double.parseDouble(value.substring(0, value.length() - 1));
            return Double.isFinite(v) ? v / 100 : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static String mix(String fill, double amount) {
        int value = Integer.parseInt(fill, 16);
        double[] channels = {(value >> 16) / 255d, (value >> 8 & 255) / 255d, (value & 255) / 255d};
        for (int i = 0; i < 3; i++) channels[i] = blend(channels[i], 1 - Math.abs(amount), Math.max(0, amount));
        return rgb(channels[0], channels[1], channels[2]);
    }

    public static double blend(double v, double mix, double white) {
        double linear = v <= .04045 ? v / 12.92 : Math.pow((v + .055) / 1.055, 2.4);
        return srgb(linear * mix + white);
    }

    private static double srgb(double linear) {
        return linear <= .0031308 ? 12.92 * linear : 1.055 * Math.pow(linear, 1 / 2.4) - .055;
    }

    public static String rgb(double r, double g, double b) {
        return "%02X%02X%02X".formatted(Math.round(Numbers.clamp(r, 0, 1) * 255),
                Math.round(Numbers.clamp(g, 0, 1) * 255), Math.round(Numbers.clamp(b, 0, 1) * 255));
    }

    public CellFill shading(Element e) {
        if (e == null) return CellFill.NONE;
        String background = shadingColor(e);
        long mask = CellFill.mask(val(e));
        if (mask == 0) return new CellFill(background, "", 0);
        return new CellFill(or(background, "FFFFFF"), themed(e, "color", "themeColor", "000000"), mask);
    }

    private String shadingColor(Element e) {
        if ("nil".equals(val(e))) return "";
        String pattern = val(e);
        String back = themed(e, "fill", "themeFill", "");
        if (pattern.equals("solid")) return themed(e, "color", "themeColor", "000000");
        if (!pattern.startsWith("pct")) return back;
        int tenths = switch (pattern) {
            case "pct12" -> 125;
            case "pct37" -> 375;
            case "pct62" -> 625;
            case "pct87" -> 875;
            default -> {
                int percent = number(pattern.substring(3), 0);
                yield percent > 0 && percent < 100 && percent % 5 == 0 ? percent * 10 : 0;
            }
        };
        if (tenths == 0) return back;
        // Word 将百分比图案输出为纯色。逐通道从底色向前景色取整，50% 黑盖白为 7F，白盖黑为 80。
        int bg = Integer.parseInt(or(back, "FFFFFF"), 16);
        int fg = Integer.parseInt(themed(e, "color", "themeColor", "000000"), 16);
        int result = 0;
        for (int shift = 0; shift < 24; shift += 8) {
            int from = bg >> shift & 255, to = fg >> shift & 255;
            int change = (Math.abs(to - from) * tenths + 500) / 1000;
            result |= (from + Integer.signum(to - from) * change) << shift;
        }
        return "%06X".formatted(result);
    }

    private static String automaticInk(String background) {
        return automaticInk(background, 1);
    }

    private static String automaticInk(String background, float opacity) {
        if (background.isEmpty()) return "000000";
        // Word 导出的灰阶色板在 4A 与 4B 之间切换自动字色。显式颜色始终优先。
        int rgb = Integer.parseInt(background, 16);
        int brightness = 299 * (rgb >> 16) + 587 * (rgb >> 8 & 255) + 114 * (rgb & 255);
        // 透明填充下方的内容未知。只在叠到白底上仍然够暗时用白字，避免透明黑框里的白字消失。
        return brightness * opacity + 255000 * (1 - opacity) < 74500 ? "FFFFFF" : "000000";
    }

    private String themed(Element e, String key, String themeKey, String fallback) {
        String theme = attr(e, themeKey);
        String cached = color(attr(e, key), fallback);
        if (theme.isEmpty() || theme.equals("none")) return cached;
        // DrawingML 的调色板简称不是正文主题色值。Word 直接使用缓存，不再调节亮度。
        if (theme.equals("lt1") || theme.equals("lt2") || theme.equals("dk1") || theme.equals("dk2")
                || theme.equals("hlink") || theme.equals("folHlink")) return cached;
        String mapped = switch (theme) {
            case "background1" -> or(attr(mapping, "bg1"), "light1");
            case "background2" -> or(attr(mapping, "bg2"), "light2");
            case "text1" -> or(attr(mapping, "t1"), "dark1");
            case "text2" -> or(attr(mapping, "t2"), "dark2");
            default -> or(attr(mapping, theme), theme);
        };
        String token = switch (mapped) {
            case "dark1" -> "dk1";
            case "dark2" -> "dk2";
            case "light1" -> "lt1";
            case "light2" -> "lt2";
            case "hyperlink" -> "hlink";
            case "followedHyperlink" -> "folHlink";
            default -> mapped;
        };
        String base = drawingTheme.palette.get(token);
        // 主题不可用时，RGB 是已经着色的缓存，不能再次应用深浅变换。
        if (base == null) return cached;
        String shade = attr(e, themeKey.equals("themeFill") ? "themeFillShade" : "themeShade");
        String tint = attr(e, themeKey.equals("themeFill") ? "themeFillTint" : "themeTint");
        String fraction = tint.isEmpty() ? shade : tint;
        if (fraction.length() != 2 || !HexFormat.isHexDigit(fraction.charAt(0))
                || !HexFormat.isHexDigit(fraction.charAt(1))) return base;
        double amount = Integer.parseInt(fraction, 16) / 255d;
        int rgb = Integer.parseInt(base, 16);
        double[] c = {(rgb >> 16) / 255d, (rgb >> 8 & 255) / 255d, (rgb & 255) / 255d};
        double old = lightness(c);
        // WordprocessingML 的 tint/shade 改 HSL 亮度，最终色阶向下取整。
        setLightness(c, old, old * amount + (tint.isEmpty() ? 0 : 1 - amount));
        return "%02X%02X%02X".formatted(channel(c[0]), channel(c[1]), channel(c[2]));
    }

    private static int channel(double value) {
        return Numbers.clamp((int) (value * 255 + 1e-8), 0, 255);
    }

    private static String highlight(String key) {
        return switch (key.toLowerCase(Locale.ROOT)) {
            case "yellow" -> "FFFF00";
            case "green" -> "00FF00";
            case "cyan" -> "00FFFF";
            case "magenta" -> "FF00FF";
            case "red" -> "FF0000";
            case "blue" -> "0000FF";
            case "darkblue" -> "000080";
            case "darkcyan" -> "008080";
            case "darkgreen" -> "008000";
            case "darkmagenta" -> "800080";
            case "darkred" -> "800000";
            case "darkyellow" -> "808000";
            case "darkgray" -> "808080";
            case "lightgray" -> "C0C0C0";
            case "black" -> "000000";
            case "white" -> "FFFFFF";
            default -> "";
        };
    }
}

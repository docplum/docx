package org.docplum.docx.cli;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.FallbackLayout;
import org.docplum.docx.internal.typography.font.FontFallbacks;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IllformedLocaleException;
import java.util.List;
import java.util.Locale;

public final class Main {
    private static final String USAGE = """
            DocPlum Docx
            用法
              java -jar docplum-docx.jar 输入.docx 输出.pdf [--font 字体文件或目录]...

            读取选项，默认保留控件缓存和文档样式
              --interactive-forms               生成可填写的 PDF 表单，默认静态，按钮不执行动作
              --refresh-controls                按包内绑定刷新标题和发布日期，空值清除旧值并保留已显示的占位提示
              --unicode auto|jdk|icu4j           选择 Unicode 实现并显示实际后端，默认 auto
              --max-embedded-workbook-bytes N   单个嵌入 XLSX 的展开字节上限，默认 0 不另设上限
              --style-template 文件             启用 linkStyles 时同步本地 DOCX 或 DOTX 的同名样式

            字体和缺字处理
              --font 本地字体文件或目录        可重复指定
              --east-asian-locale 语言地区     文档缺少东亚版式和语言时补入，例如 zh-CN、zh-TW、ja-JP、ko-KR
              --font-fallback 原字体=后备字体  可重复追加，优先使用原字体和文档指定的替代名
              --missing-symbol box|blank        默认 box 画空框，blank 留等宽空白，两者均警告

            缺省版式，仅在文档缺少纸张尺寸、默认正文样式和默认字号三项时生效
              --fallback-locale 语言地区       例如 zh-CN、zh-TW、ja-JP、ko-KR、en-US、en-GB
              --fallback-paper A4|Letter|宽x高  自定义宽高均用磅，例如 540x720
              --fallback-font 字体族名          同时指定各类文字缺少的字体，字体文件另用 --font
              --fallback-size 字号              单位为磅
            文档设置优先，单项参数覆盖地区预设。未指定时使用 Letter、Aptos、12 磅。
            """;

    private Main() {}

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--help")) {
            System.out.print(USAGE);
            return;
        }
        try {
            convert(args);
        } catch (IllegalArgumentException ex) {
            System.err.println(ex.getMessage());
            System.err.print(USAGE);
            System.exit(2);
        } catch (IOException ex) {
            System.err.println("转换失败，" + ex.getMessage());
            System.exit(1);
        }
    }

    private static float points(String value) {
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("无法识别磅值 " + value);
        }
    }

    private static Locale parseLocale(String locale) {
        try {
            return new Locale.Builder().setLanguageTag(locale.replace('_', '-')).build();
        } catch (IllformedLocaleException ex) {
            throw new IllegalArgumentException("无法识别语言地区 " + locale + "，例如 zh-CN 或 ja-JP");
        }
    }

    private static FallbackLayout layout(String locale, String paper, String family, String size) {
        var defaults = locale == null ? DocxDocument.OpenOptions.DEFAULT.fallbackLayout()
                : FallbackLayout.forLocale(parseLocale(locale));
        if (paper != null) {
            String name = paper.toLowerCase(Locale.ROOT);
            defaults = switch (name) {
                case "a4" -> defaults.withPaper(595.3f, 841.9f);
                case "letter" -> defaults.withPaper(612, 792);
                default -> {
                    String[] dims = name.split("x", -1);
                    if (dims.length != 2) throw new IllegalArgumentException("纸张应为 A4、Letter 或宽x高");
                    yield defaults.withPaper(points(dims[0]), points(dims[1]));
                }
            };
        }
        if (family != null) defaults = defaults.withFontFamily(family);
        if (size != null) defaults = defaults.withFontSize(points(size));
        return defaults;
    }

    static void convert(String[] args) throws IOException {
        if (args.length < 2) throw new IllegalArgumentException("请指定输入和输出文件");
        Path input = Path.of(args[0]);
        Path output = Path.of(args[1]);
        String name = args[1].toLowerCase(Locale.ROOT);
        if (!name.endsWith(".pdf")) {
            throw new IllegalArgumentException("请检查扩展名和转换参数");
        }
        var fonts = new ArrayList<Path>();
        record FontChoice(String family, String fallback) {}
        var choices = new ArrayList<FontChoice>();
        String locale = null, paper = null, family = null, size = null;
        DocxDocument.MissingSymbol missingSymbol = null;
        var options = DocxDocument.OpenOptions.DEFAULT;
        var seen = new HashSet<String>();
        for (int i = 2; i < args.length;) {
            String key = args[i++];
            if (!key.equals("--font") && !key.equals("--font-fallback") && !seen.add(key)) {
                throw new IllegalArgumentException("参数重复，" + key);
            }
            if (key.equals("--refresh-controls")) {
                options = options.withRefreshControls(true);
                continue;
            }
            if (key.equals("--interactive-forms")) continue;
            if (i == args.length || args[i].isBlank() || args[i].startsWith("--")) {
                throw new IllegalArgumentException("参数缺值，" + key);
            }
            String value = args[i++];
            switch (key) {
                case "--font" -> fonts.add(Path.of(value));
                case "--unicode" -> options = options.withUnicodeBackend(switch (value.toLowerCase(Locale.ROOT)) {
                    case "auto" -> DocxDocument.UnicodeBackend.AUTO;
                    case "jdk" -> DocxDocument.UnicodeBackend.JDK;
                    case "icu4j" -> DocxDocument.UnicodeBackend.ICU4J;
                    default -> throw new IllegalArgumentException("--unicode 应为 auto、jdk 或 icu4j");
                });
                case "--missing-symbol" -> missingSymbol = switch (value.toLowerCase(Locale.ROOT)) {
                    case "box" -> DocxDocument.MissingSymbol.BOX;
                    case "blank" -> DocxDocument.MissingSymbol.BLANK;
                    default -> throw new IllegalArgumentException("--missing-symbol 仅支持 box 或 blank");
                };
                case "--font-fallback" -> {
                    int split = value.indexOf('=');
                    if (split < 1 || split != value.lastIndexOf('=')) {
                        throw new IllegalArgumentException("--font-fallback 应为 原字体=后备字体");
                    }
                    choices.add(new FontChoice(FontFallbacks.checkedFamily(value.substring(0, split)),
                            FontFallbacks.checkedFamily(value.substring(split + 1))));
                }
                case "--max-embedded-workbook-bytes" -> {
                    try {
                        options = options.withMaxEmbeddedWorkbookBytes(Long.parseLong(value));
                    } catch (NumberFormatException ex) {
                        throw new IllegalArgumentException("--max-embedded-workbook-bytes 应为非负整数", ex);
                    }
                }
                case "--style-template" -> options = options.withStyleTemplate(Path.of(value));
                case "--fallback-locale" -> locale = value;
                case "--east-asian-locale" -> options = options.withEastAsianLocale(parseLocale(value));
                case "--fallback-paper" -> paper = value;
                case "--fallback-font" -> family = value;
                case "--fallback-size" -> size = value;
                default -> throw new IllegalArgumentException("当前输出格式不支持参数 " + key);
            }
        }
        // 先套用地区预设，再叠加单项版式，命令行中的排列顺序不影响优先级。
        options = options.withFallbackLayout(layout(locale, paper, family, size));
        var renderer = DocxDocument.open(input, options);
        if (missingSymbol != null) renderer = renderer.withMissingSymbol(missingSymbol);
        if (seen.contains("--interactive-forms")) renderer = renderer.withInteractiveForms();
        for (var choice : choices) renderer = renderer.withFontFallback(choice.family(), choice.fallback());
        if (!fonts.isEmpty()) renderer = renderer.withLayoutFonts(fonts.toArray(Path[]::new));
        var result = renderer.writePdf(output);
        List<String> warnings = result.warnings();
        System.out.println("PDF 共 " + result.pages() + " 页");
        if (seen.contains("--unicode")) {
            var backends = renderer.textBackends();
            String hb = backends.harfBuzzVersion();
            System.out.println("Unicode " + backends.unicode() + " " + backends.unicodeVersion()
                    + "，可用塑形器 " + (hb.isEmpty() ? "JDK" : "HarfBuzz " + hb));
            var all = new java.util.LinkedHashSet<>(warnings);
            all.addAll(backends.warnings());
            warnings = List.copyOf(all);
        }
        for (String message : warnings) System.err.println("提示，" + message);
        System.out.println("已生成 " + output);
    }
}

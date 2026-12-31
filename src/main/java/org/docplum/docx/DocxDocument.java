package org.docplum.docx;

import org.docplum.docx.internal.export.pdf.PdfFlow;
import org.docplum.docx.internal.model.Model;
import org.docplum.docx.internal.ooxml.WordReader;
import org.docplum.docx.internal.ooxml.opc.PackageSource;
import org.docplum.docx.internal.typography.font.FontIndex;
import org.docplum.docx.internal.typography.shaping.HarfBuzz;

import org.apache.pdfbox.io.RandomAccessRead;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 一次读取未加密的 DOCX，按需生成多个输出。不支持需要打开密码的文档。
 * <p>可传入本地路径、文件名、文件、字节数组、输入流或 PDFBox 随机读对象。
 * 本地文件、字节数组和随机读对象按需读取，普通输入流在内存中分块缓存压缩包。调用方负责关闭自己的输入。
 * 只有传入路径、文件名或文件时才能检查输出是否覆盖原件。
 * <p>解析完成后不再持有输入文件句柄。使用 {@code with...} 方法返回的新视图导出。
 * 输出到文件时先在目标目录写临时文件，再替换目标文件。
 * 读取警告见 {@link #warnings()}，实际 PDF 排版警告见 {@link PdfResult#warnings()}。
 */
public final class DocxDocument {
    /** 私用符号或 Unicode 非字符缺字时的处理。两种选项保留相同的排版宽度。 */
    public enum MissingSymbol {
        /** 画空框，默认选项。 */
        BOX,
        /** 保留空白。 */
        BLANK
    }

    /** 默认在 ICU4J 可用时采用它。选择 JDK 不影响原生 HarfBuzz 的独立探测。 */
    public enum UnicodeBackend {
        /** 优先采用可用的 ICU4J，否则采用 JDK。 */
        AUTO,
        /** 使用 JDK 的 Unicode 服务。 */
        JDK,
        /** 请求 ICU4J。不可用时使用 JDK 并提示。 */
        ICU4J
    }

    /**
     * 当前文档的 Unicode 实现及可用的塑形器。
     * @param unicode 实际采用的实现
     * @param unicodeVersion 该实现的版本号，采用 JDK 时为运行时版本
     * @param harfBuzzVersion 原生库版本，空字符串表示使用 JDK 塑形
     * @param warnings 探测后端时的警告
     */
    public record TextBackends(UnicodeBackend unicode, String unicodeVersion, String harfBuzzVersion,
                               List<String> warnings) {}

    /**
     * 六种输入共用的不可变读取配置。以 {@link #DEFAULT} 为起点，可跨文档复用。
     * 每个 {@code with...} 方法只替换指定项，返回新配置。
     */
    public static final class OpenOptions {
        /** 采用 Word 缺省版式和自动 Unicode 选择，保留控件缓存和文档字符间距设置。 */
        public static final OpenOptions DEFAULT = new OpenOptions(
                FallbackLayout.WORD, false, null, null, UnicodeBackend.AUTO, 0);

        private final FallbackLayout fallbackLayout;
        private final boolean refreshControls;
        private final Path styleTemplate;
        private final Locale eastAsianLocale;
        private final UnicodeBackend unicodeBackend;
        private final long maxEmbeddedWorkbookBytes;

        private OpenOptions(FallbackLayout fallbackLayout, boolean refreshControls, Path styleTemplate,
                            Locale eastAsianLocale, UnicodeBackend unicodeBackend, long maxEmbeddedWorkbookBytes) {
            this.fallbackLayout = fallbackLayout;
            this.refreshControls = refreshControls;
            this.styleTemplate = styleTemplate;
            this.eastAsianLocale = eastAsianLocale;
            this.unicodeBackend = unicodeBackend;
            this.maxEmbeddedWorkbookBytes = maxEmbeddedWorkbookBytes;
        }

        /** {@return 文档缺少版式时采用的配置} */
        public FallbackLayout fallbackLayout() { return fallbackLayout; }
        /** {@return 是否按包内绑定刷新支持的控件} */
        public boolean refreshControls() { return refreshControls; }
        /** {@return 指定的本地模板，未指定时为 {@code null}} */
        public Path styleTemplate() { return styleTemplate; }
        /** {@return 补充的东亚排版地区，未指定时为 {@code null}} */
        public Locale eastAsianLocale() { return eastAsianLocale; }
        /** {@return 请求的 Unicode 实现，实际选择见 {@link DocxDocument#textBackends()}} */
        public UnicodeBackend unicodeBackend() { return unicodeBackend; }
        /** {@return 每个嵌入工作簿的展开字节上限，0 表示不另设上限} */
        public long maxEmbeddedWorkbookBytes() { return maxEmbeddedWorkbookBytes; }

        /**
         * 为缺少版式的文档指定默认纸张和字体。
         * @param layout PDF 缺省版式，文档中的显式设置优先
         * @return 使用该缺省版式的新配置
         */
        public OpenOptions withFallbackLayout(FallbackLayout layout) {
            return new OpenOptions(Objects.requireNonNull(layout), refreshControls, styleTemplate,
                    eastAsianLocale, unicodeBackend, maxEmbeddedWorkbookBytes);
        }

        /**
         * 选择是否使用包内属性更新内容控件。
         * @param refresh 是否从包内绑定刷新支持的标题和发布日期控件，空值可能清除原内容
         * @return 指定控件刷新行为的新配置
         */
        public OpenOptions withRefreshControls(boolean refresh) {
            return new OpenOptions(fallbackLayout, refresh, styleTemplate,
                    eastAsianLocale, unicodeBackend, maxEmbeddedWorkbookBytes);
        }

        /**
         * 为请求同步样式的文档指定本地模板。
         * @param template 文档启用 {@code linkStyles} 时使用的本地 DOCX 或 DOTX，传 {@code null} 取消
         * @return 指定样式模板的新配置
         */
        public OpenOptions withStyleTemplate(Path template) {
            return new OpenOptions(fallbackLayout, refreshControls, template,
                    eastAsianLocale, unicodeBackend, maxEmbeddedWorkbookBytes);
        }

        /**
         * 补充东亚断行与混排规则，不改变纸张设置。
         * @param locale 文档未指定时补充的中日韩断行和混排地区，例如 {@link Locale#TAIWAN}，传 {@code null} 取消
         * @return 指定东亚排版地区的新配置
         * @throws IllegalArgumentException 地区的语言不是中文、日文或韩文
         */
        public OpenOptions withEastAsianLocale(Locale locale) {
            if (locale != null && !List.of("zh", "ja", "ko").contains(locale.getLanguage())) {
                throw new IllegalArgumentException("东亚排版地区应使用中文、日文或韩文，例如 zh-CN、zh-TW、ja-JP、ko-KR");
            }
            return new OpenOptions(fallbackLayout, refreshControls, styleTemplate,
                    locale, unicodeBackend, maxEmbeddedWorkbookBytes);
        }

        /**
         * 选择读取和排版时共用的 Unicode 实现。
         * @param backend 请求的 Unicode 实现，默认自动选择
         * @return 指定 Unicode 实现的新配置
         */
        public OpenOptions withUnicodeBackend(UnicodeBackend backend) {
            return new OpenOptions(fallbackLayout, refreshControls, styleTemplate,
                    eastAsianLocale, Objects.requireNonNull(backend), maxEmbeddedWorkbookBytes);
        }

        /**
         * 仅在需要回读嵌入工作簿时生效。超限时跳过该工作簿并提示，保留已有图表缓存或预览。
         * @param bytes 单个工作簿所有条目展开后的总字节数上限，0 表示不另设上限
         * @return 指定工作簿上限的新配置
         * @throws IllegalArgumentException 上限为负数
         */
        public OpenOptions withMaxEmbeddedWorkbookBytes(long bytes) {
            if (bytes < 0) throw new IllegalArgumentException("嵌入工作簿的展开字节上限不能为负数");
            return new OpenOptions(fallbackLayout, refreshControls, styleTemplate,
                    eastAsianLocale, unicodeBackend, bytes);
        }
    }

    private final Path source;
    private final Path template;
    private final Model.Document document;
    private final MissingSymbol missingSymbol;
    private final boolean interactiveForms;
    private final List<Path> layoutFonts;

    private DocxDocument(Path source, Path template, Model.Document document, MissingSymbol missingSymbol,
                         boolean interactiveForms, List<Path> layoutFonts) {
        this.source = source;
        this.template = template;
        this.document = document;
        this.missingSymbol = missingSymbol;
        this.interactiveForms = interactiveForms;
        this.layoutFonts = layoutFonts;
    }

    /**
     * 使用 {@link OpenOptions#DEFAULT} 读取本地文档。
     * @param source 本地 DOCX 文件
     * @return 已读取的文档
     * @throws IOException 无法打开或解析文档
     */
    public static DocxDocument open(Path source) throws IOException {
        return open(source, OpenOptions.DEFAULT);
    }

    /**
     * 按默认设置读取本地文件。相对路径以进程工作目录为基准。
     * @param fileName 本地文件名或路径，不解析 URL
     * @return 已读取的文档
     * @throws IOException 无法打开或解析文档
     * @throws java.nio.file.InvalidPathException 文件名无法转换为本地路径
     */
    public static DocxDocument open(String fileName) throws IOException {
        return open(fileName, OpenOptions.DEFAULT);
    }

    /**
     * 按默认设置读取本地文件，与传入其路径相同。
     * @param source 本地 DOCX 文件
     * @return 已读取的文档
     * @throws IOException 无法打开或解析文档
     */
    public static DocxDocument open(File source) throws IOException {
        return open(source, OpenOptions.DEFAULT);
    }

    /**
     * 按默认设置读取完整 DOCX 字节，返回后可复用数组。
     * @param source 完整的 DOCX 包
     * @return 已读取的文档
     * @throws IOException 无法读取或解析输入
     */
    public static DocxDocument open(byte[] source) throws IOException {
        return open(source, OpenOptions.DEFAULT);
    }

    /**
     * 按默认设置从当前位置读至流末尾。无需支持标记或回退，需在内存中容纳压缩包。
     * @param source 提供 DOCX 包的流，由调用方关闭
     * @return 已读取的文档
     * @throws IOException 无法读取或解析输入
     */
    public static DocxDocument open(InputStream source) throws IOException {
        return open(source, OpenOptions.DEFAULT);
    }

    /**
     * 按默认设置从偏移零开始按需读取，成功或失败均尝试恢复原位置。
     * @param source PDFBox 随机读对象，由调用方关闭，读取期间请勿并发使用
     * @return 已读取的文档
     * @throws IOException 无法读取、解析输入或恢复原位置
     */
    public static DocxDocument open(RandomAccessRead source) throws IOException {
        return open(source, OpenOptions.DEFAULT);
    }

    /**
     * 按指定选项读取本地 DOCX 文件，按需访问部件。返回前释放文件句柄。
     * @param source 本地 DOCX 文件
     * @param options 读取配置
     * @return 已读取的文档
     * @throws IOException 无法打开或解析文档
     */
    public static DocxDocument open(Path source, OpenOptions options) throws IOException {
        return read(() -> PackageSource.open(source), options);
    }

    /**
     * 按指定选项读取本地路径，不解析 URL。
     * @param fileName 本地文件名或路径
     * @param options 读取配置
     * @return 已读取的文档
     * @throws java.nio.file.InvalidPathException 文件名无法转换为本地路径
     * @throws IOException 无法打开或解析文档
     */
    public static DocxDocument open(String fileName, OpenOptions options) throws IOException {
        return open(Path.of(fileName), options);
    }

    /**
     * 按指定选项读取本地文件，与传入其路径相同。
     * @param source 本地 DOCX 文件
     * @param options 读取配置
     * @return 已读取的文档
     * @throws IOException 无法打开或解析文档
     */
    public static DocxDocument open(File source, OpenOptions options) throws IOException {
        return open(source.toPath(), options);
    }

    /**
     * 按指定选项读取完整 DOCX 字节。调用期间不要修改数组，返回后可复用。
     * @param source 完整的 DOCX 包
     * @param options 读取配置
     * @return 已读取的文档
     * @throws IOException 无法读取或解析输入
     */
    public static DocxDocument open(byte[] source, OpenOptions options) throws IOException {
        return read(() -> PackageSource.open(source), options);
    }

    /**
     * 从当前位置读至流末尾，在内存中分块缓存压缩包。
     * @param source 提供 DOCX 包的流，由调用方关闭
     * @param options 读取配置
     * @return 已读取的文档
     * @throws IOException 无法读取或解析输入
     */
    public static DocxDocument open(InputStream source, OpenOptions options) throws IOException {
        return read(() -> PackageSource.open(source), options);
    }

    /**
     * 从偏移零开始按需读取，成功或失败均尝试恢复原位置。
     * @param source PDFBox 随机读对象，由调用方关闭，读取期间请勿并发使用
     * @param options 读取配置
     * @return 已读取的文档
     * @throws IOException 无法读取、解析输入或恢复原位置
     */
    public static DocxDocument open(RandomAccessRead source, OpenOptions options) throws IOException {
        return read(() -> PackageSource.open(source), options);
    }

    @FunctionalInterface
    private interface Opener {
        PackageSource open() throws IOException;
    }

    private static DocxDocument read(Opener opener, OpenOptions options) throws IOException {
        // 先检查配置，再消耗一次性输入流。打开失败的资源由 PackageSource 释放。
        var defaults = Objects.requireNonNull(options).fallbackLayout().defaults();
        try (var input = opener.open()) {
            var model = WordReader.read(input, defaults, options);
            return new DocxDocument(input.original(), options.styleTemplate(), model, MissingSymbol.BOX, false, List.of());
        }
    }

    /**
     * 查询时会探测原生库。单个字体的塑形回退另见 {@link PdfResult#warnings()}。
     * @return 实际 Unicode 后端、塑形器版本及探测警告
     */
    public TextBackends textBackends() {
        var unicode = document.unicode();
        var warnings = new ArrayList<String>();
        if (!unicode.warning().isEmpty()) warnings.add(unicode.warning());
        if (!HarfBuzz.warning().isEmpty()) warnings.add(HarfBuzz.warning());
        return new TextBackends(unicode.backend(), unicode.version(), HarfBuzz.version(), List.copyOf(warnings));
    }

    /**
     * 设置私用符号和 Unicode 非字符的缺字处理。默认画空框。
     * @param mode 缺字占位方式
     * @return 采用该占位方式的新视图
     */
    public DocxDocument withMissingSymbol(MissingSymbol mode) {
        return new DocxDocument(source, template, document, Objects.requireNonNull(mode), interactiveForms, layoutFonts);
    }

    /**
     * 按顺序补充 PDF 后备字族。原字体和文档指定的替代名优先，重复调用追加候选。
     * @param family 文档请求的字族名
     * @param fallbacks 一个或多个后备字族名
     * @return 追加后备字族的新视图
     * @throws IllegalArgumentException 字族名无效或没有提供候选
     */
    public DocxDocument withFontFallback(String family, String... fallbacks) {
        var fonts = document.fontFallbacks().with(family, fallbacks);
        return new DocxDocument(source, template, document.withFonts(fonts), missingSymbol, interactiveForms, layoutFonts);
    }

    /**
     * 为 PDF 排版和内嵌 SVG 文字指定本地字体文件或目录。每次调用替换上次配置，传空列表恢复系统字体。
     * 目录递归查找 TTF、OTF、TTC 和 OTC，不跟随目录内的符号链接。
     * @param fonts 本地字体文件或目录，按顺序使用，导出时必须可读
     * @return 使用该字体来源的新视图
     */
    public DocxDocument withLayoutFonts(Path... fonts) {
        return new DocxDocument(source, template, document, missingSymbol, interactiveForms, List.of(fonts));
    }

    /**
     * 输出可编辑表单。默认静态，绑定或锁定的控件保持原样，按钮不附带任何动作。
     * @return 为支持的控件启用交互的新视图
     */
    public DocxDocument withInteractiveForms() {
        return new DocxDocument(source, template, document, missingSymbol, true, layoutFonts);
    }

    /**
     * 实际 PDF 排版警告见 {@link PdfResult#warnings()}。
     * @return 打开文档时的警告，不含 PDF 排版期间产生的警告
     */
    public List<String> warnings() {
        return document.warnings();
    }

    /**
     * Maven 调用方未引入可选的 JNA 时使用 JDK 塑形。运行时有 JNA 但 HarfBuzz 无法使用时，
     * 实际走回退的文档会在 warnings 中提示地区字形可能不同。
     * @param pages 生成的 PDF 页数
     * @param warnings 文档读取和本次 PDF 输出的警告
     */
    public record PdfResult(int pages, List<String> warnings) {}

    /**
     * 生成 PDF 文件，规则同 {@link #writePdf(Path)}。
     * @param fileName 本地输出文件名或路径
     * @return 页数和警告
     * @throws IOException 字体读取、排版或写入失败
     */
    public PdfResult writePdf(String fileName) throws IOException {
        return writePdf(Path.of(fileName));
    }

    /**
     * 生成 PDF 文件，规则同 {@link #writePdf(Path)}。
     * @param output 本地输出文件
     * @return 页数和警告
     * @throws IOException 字体读取、排版或写入失败
     */
    public PdfResult writePdf(File output) throws IOException {
        return writePdf(output.toPath());
    }

    /**
     * 使用当前视图的 {@link #withLayoutFonts(Path...) 字体配置} 生成 PDF 文件。
     * @param output 输出文件，不能与输入文件、模板或指定的字体文件相同
     * @return 页数和警告
     * @throws IOException 字体读取、排版或写入失败
     */
    public PdfResult writePdf(Path output) throws IOException {
        Path target = target(output);
        var sources = fonts(target);
        return writeFile(target, sources);
    }

    /**
     * 写入调用方持有的输出流。发生异常时应丢弃已写入的部分数据。
     * @param output 接收 PDF 的流，由调用方关闭
     * @return 页数和警告
     * @throws IOException 字体读取、排版或写入失败
     */
    public PdfResult writePdf(OutputStream output) throws IOException {
        return pdf(Objects.requireNonNull(output), fonts(null));
    }

    private PdfResult pdf(OutputStream output, List<FontIndex.Source> sources) throws IOException {
        return PdfFlow.write(document, output, sources, missingSymbol, interactiveForms);
    }

    private List<FontIndex.Source> fonts(Path target) throws IOException {
        return FontIndex.supplied(layoutFonts.toArray(Path[]::new), target);
    }

    private Path target(Path output) throws IOException {
        var path = output.toAbsolutePath().normalize();
        boolean exists = Files.exists(path);
        // 流和字节没有可保护的原路径。文件输入即使在读取后被删除，也仍保留原路径检查。
        if (path.equals(source) || exists && (Files.isDirectory(path)
                || source != null && !Files.notExists(source) && Files.isSameFile(path, source))) {
            throw new IOException("输出路径不能是输入文档或目录");
        }
        if (template != null && (path.equals(template.toAbsolutePath().normalize())
                || exists && Files.exists(template) && Files.isSameFile(path, template))) {
            throw new IOException("输出路径不能覆盖指定模板");
        }
        return path;
    }

    private PdfResult writeFile(Path path, List<FontIndex.Source> sources) throws IOException {
        Files.createDirectories(path.getParent());
        var temp = Files.createTempFile(path.getParent(), ".docplum-docx-", ".tmp");
        try {
            PdfResult result;
            try (var stream = Files.newOutputStream(temp)) {
                result = pdf(stream, sources);
            }
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            return result;
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}

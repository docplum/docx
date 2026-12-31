# DocPlum Docx release notes

## 0.1.2

DocPlum converts an unencrypted DOCX to PDF locally on Java 17 or later. Applications and the command line use the same layout engine. No Word installation or document service is required.

### Using the library

Add `org.docplum:docplum-docx:0.1.2` to your application. To use a checkout directly, run `mvn install` first. See the [Java API](docs/api.md) for inputs, configuration and stream ownership.

```java
var document = DocxDocument.open(input).withLayoutFonts(fontDirectory);
var result = document.writePdf(output);
System.out.println(result.pages());
result.warnings().forEach(System.err::println);
```

- Open a local file, byte array, stream or PDFBox `RandomAccessRead`. Write to a local file or an output stream. The caller owns any streams and readers it supplies.
- Render sections, columns, tables spanning pages, floating objects, headers, footers, notes, equations and charts. Embedded workbooks can supply saved values for missing chart data. The converter does not recalculate formulas.
- Configure local fonts and fallback families. Document settings govern East Asian spacing and hanging punctuation. Use `textBackends()` to check the active Unicode and shaping libraries.
- Export static form content by default or enable supported interactive PDF fields with `withInteractiveForms()`.

### Distribution and limits

The [build](docs/packaging.md) produces the library, sources and Javadoc. For the [CLI](docs/cli.md), keep `docplum-docx.jar` and its `lib/` directory together. The Maven dependency uses optional ICU4J and JNA only if included by the application. Fonts and native HarfBuzz are supplied by the host.

Encrypted documents and binary `.doc` files are unsupported. Pagination and glyphs can vary with the installed fonts and shaping libraries. Review conversion warnings and check important pages for substitution, clipping or overlap. Treat input documents as untrusted and set resource limits appropriate for your application.

### 中文说明

0.1.2 提供本地 DOCX 转 PDF 的 [Java 接口](docs/api.md)和[命令行](docs/cli.md)，最低要求 Java 17。可通过文件、字节数组、输入流或 PDFBox 随机读取接口打开文档，输出 PDF 后可查看页数和警告。[中文入门](README.zh-CN.md)包含 Maven 坐标和可运行示例。

本版支持多栏、跨页表格、浮动对象、页眉页脚、脚注、公式和图表。东亚字符间距和标点悬挂遵循原稿设置。嵌入工作簿只读取已有数据，不计算公式。默认输出静态表单，可选择生成受支持的可编辑控件。

请提供未加密的 DOCX 和覆盖原文的字体。字体、文字塑形库及其版本可能影响断行和分页。转换后请核对重要页面的替代字形、裁切和遮挡。

### License / 授权

DocPlum uses [MITNC-1.0](LICENSE), a source-available license with restrictions in Section 2. Review the [third-party notices](THIRD_PARTY_NOTICES.md) before redistribution.

DocPlum 采用 [MITNC-1.0](LICENSE) 源码可用许可。使用或分发前请阅读第 2 条的适用限制及[第三方声明](THIRD_PARTY_NOTICES.md)。

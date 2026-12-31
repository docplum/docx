# DocPlum Docx

[English](README.md) · [Java API](docs/api.md) · [命令行](docs/cli.md) · [发布说明](CHANGELOG.md) · [开发与测试](CONTRIBUTING.md)

DocPlum 使用 Java 17 或更高版本在本地将 DOCX 转为 PDF，无需启动 Microsoft Word 或转换服务。支持分节、分栏、表格跨页、图文绕排、页眉页脚、页码域和脚注等。

## 在本机试用

准备 JDK 17 或更高版本、Maven 3.9.x 和覆盖文档文字的本地字体。Maven 核心检查需要在系统或用户的标准字体目录中找到可嵌入的字体。在项目根目录执行下面的命令。示例只用 JDK 生成一份带表格的单页 DOCX，已有同名输入时会拒绝覆盖。再次转换可直接复用原样例。

```sh
mvn verify
java examples/CreateSample.java target/sample.docx
java -jar target/docplum-docx.jar target/sample.docx target/notes.pdf --unicode auto
```

打开 `target/notes.pdf`，检查标题 `Field notes` 和表格中的 `Clear skies`。单独复制命令行工具时保留 `docplum-docx.jar` 和同级的 `lib/`。运行 `java -jar target/docplum-docx.jar --help` 可查看完整选项。

## 从 Maven 项目调用

在应用的 POM 中添加以下依赖。如果所用仓库还没有 0.1.2，可先在本项目执行 `mvn install` 安装到本地。

```xml
<dependency>
  <groupId>org.docplum</groupId>
  <artifactId>docplum-docx</artifactId>
  <version>0.1.2</version>
</dependency>
```

```java
import java.io.IOException;
import java.nio.file.Path;
import org.docplum.docx.DocxDocument;

class Export {
    static void render(Path source, Path output, Path... fonts) throws IOException {
        var doc = DocxDocument.open(source).withLayoutFonts(fonts);
        var pdf = doc.writePdf(output.resolve("notes.pdf"));
        System.out.println(pdf.pages());
        pdf.warnings().forEach(System.err::println);
    }
}
```

仅支持**未加密的 DOCX**。`Path`、`File`、本地文件名、`byte[]`、`InputStream` 和 PDFBox 的 `RandomAccessRead` 均支持 `open(source)` 和 `open(source, options)`。从 `DocxDocument.OpenOptions.DEFAULT` 出发，[按需设置版式、模板和工作簿上限等选项](docs/api.md#choose-defaults-while-opening)。

[东亚字符间距和断行](docs/api.md#east-asian-character-spacing)遵循原稿。文档关闭标点压缩时，段落仍可允许标点悬挂。

本地文件和随机读对象按需读取。普通输入流会在内存中分块缓存压缩包，大文件建议用路径或随机读。`writePdf` 支持路径、文件、本地文件名和 `OutputStream`。调用方提供的流和随机读对象由调用方关闭，随机读会尝试恢复原位置。详见[输入与输出](docs/api.md#inputs)。

[完整示例](examples/Convert.java) 支持在输出目录之后追加字体文件或目录。macOS 和 Linux 可用以下命令运行，Windows 使用 `"target/docplum-docx.jar;target/lib/*"` 作为类路径。

```sh
java -cp 'target/docplum-docx.jar:target/lib/*' examples/Convert.java target/sample.docx target/sdk
```

## 接入注意事项

1. `withLayoutFonts` 指定 PDF 排版使用的本地字体文件或目录，引擎仍会搜索系统字体。命令行分发目录包含 ICU4J 和 JNA，Maven 使用方可自行决定是否引入。HarfBuzz 动态库由运行环境提供。排查跨机器差异时，先记录 `textBackends()`、字体文件和 JDK 版本。
2. `withFontFallback` 按顺序追加候选，原字体和文档指定的替代名优先。`withInteractiveForms()` 开启受支持的可编辑控件。
3. 转换成功仍可能出现字体替换、对象裁切和图表文字截短。请查看警告并抽查关键页面。嵌入式 Excel 只读取可用的缓存或已保存结果。可用 `--max-embedded-workbook-bytes` 限制每个嵌入工作簿的展开字节数，默认 0 不另设上限。
4. 处理外来文档时请自行限制进程资源，使用独立输出目录。原稿中的链接和作者等元数据可能出现在 PDF 中，公开前请核对。

[接口与格式边界](docs/api.md) 介绍模板、东亚地区、缺字符号、工作簿限制与诊断。`mvn test` 执行核心检查，`mvn verify` 还会生成主包、源码包和 API 文档。更多信息见[开发说明](CONTRIBUTING.md)、[排版架构](docs/architecture.md)和[分发说明](docs/packaging.md)。

## 授权

本项目使用 [MITNC-1.0](LICENSE)。第 2 条对 Anthropic 及定义内的其他主体设有限制，属于源码可用许可。请在使用或分发前阅读完整条款。依赖和随包数据的授权见[第三方声明](THIRD_PARTY_NOTICES.md)。

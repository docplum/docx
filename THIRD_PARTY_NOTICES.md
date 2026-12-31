# DocPlum Docx · 第三方组件与分发范围

DocPlum 自有代码和文档采用 [MITNC-1.0](LICENSE)。第三方组件、规则和数据各自适用下述许可。分发命令行程序时同时保留原依赖包及其中的声明。

## 运行时

命令行程序 `docplum-docx.jar` 从同目录的 `lib/` 加载下列 JAR。Maven 使用方按 POM 解析常规依赖，ICU4J 和 JNA 可分别选用。PDFBox、FontBox 和 Commons Logging 使用 [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)。

| 组件 | 版本 | 用途 | JAR 内的声明 |
| --- | --- | --- | --- |
| [Apache PDFBox](https://pdfbox.apache.org/) | 3.0.8 | PDF 对象、绘制、字体子集、链接 | `META-INF/LICENSE`、`META-INF/NOTICE`、`META-INF/DEPENDENCIES` |
| [Apache FontBox](https://pdfbox.apache.org/) | 3.0.8 | TrueType 字形、字宽和字体集合 | 同上 |
| [Apache PDFBox IO](https://pdfbox.apache.org/) | 3.0.8 | DOCX 包的随机读取与输入流缓存、PDF 底层读写 | 同上 |
| [Apache Commons Logging](https://commons.apache.org/proper/commons-logging/) | 1.4.0 | 依赖组件的日志 | `META-INF/LICENSE.txt`、`META-INF/NOTICE.txt` |
| [ICU4J](https://unicode-org.github.io/icu/) | 79.1 | Unicode 字素边界、文字系统、双向重排和局部断行 | [Unicode-3.0 及数据声明](https://raw.githubusercontent.com/unicode-org/icu/maint/maint-79/LICENSE)，随应用保留 `META-INF/ICU4J-LICENSE.txt` |
| [Java Native Access](https://github.com/java-native-access/jna) | 5.19.1 | 访问 HarfBuzz，JAR 含各平台的 JNA 原生桥。CLI 随包提供，Maven 下游可选 | `META-INF/LICENSE`，Apache-2.0 或 LGPL-2.1-or-later |
| [JSVG](https://github.com/weisJ/jsvg) | 2.2.0 | 将文档内的 SVG 绘制成 PDF 所用的图片 | `META-INF/LICENSE`，MIT |

PDFBox 和 FontBox 包含另有声明的数据及代码。分发时保留各 JAR 中的完整原文，包括 Adobe 字形资料和 Unicode 数据的声明。更新依赖后重新核对构建结果。

## 可选的 Unicode 与塑形依赖

只在 Maven 中引入 `org.docplum:docplum-docx` 时，ICU4J 和 JNA 都不会随之传递。两者均未安装时使用 JDK 的 Unicode 服务和文字塑形。JSVG、PDFBox 及其必需依赖仍由 Maven 引入。CLI 默认在相邻的 `lib/` 中提供 ICU4J 和 JNA。

若需要 ICU4J 的字素、书写系统和双向处理，在应用的 `<dependencies>` 中加入以下声明。其他依赖间接带入的可用 ICU4J 也会触发自动选择。使用 `DocxDocument.UnicodeBackend.JDK` 可以固定使用 JDK 的 Unicode 服务，原生塑形独立选择。

```xml
<dependency>
  <groupId>com.ibm.icu</groupId>
  <artifactId>icu4j</artifactId>
  <version>79.1</version>
  <scope>runtime</scope>
</dependency>
```

需要直接调用 HarfBuzz 时，在运行环境中安装与 JVM 架构匹配的动态库和依赖，并在应用的 `<dependencies>` 中加入以下声明。若其他依赖已带入 JNA，渲染器也会尝试使用它。

```xml
<dependency>
  <groupId>net.java.dev.jna</groupId>
  <artifactId>jna</artifactId>
  <version>5.19.1</version>
  <scope>runtime</scope>
</dependency>
```

这项声明只提供 JNA。调用 `textBackends()` 或首次使用有关字体时检查原生库。JNA 存在但动态库不可用、原生访问受限或文字需要回退时，实际受影响的 PDF 会通过 `PdfResult.warnings()` 提示。安装或替换库后请重启应用。若要求逐字复现，建议固定 JDK、字体和原生库版本。

本轮在 macOS arm64 验证 [HarfBuzz 15.2.0](https://github.com/harfbuzz/harfbuzz/releases/tag/15.2.0)。JNA 通过系统动态库加载 HarfBuzz，应用未打包该库及其本地依赖。找不到可用库或原生访问受限时使用 JDK 回退，地区字形和复杂文字可能有差别。将来若预装动态库，应同时核对[上游声明](https://github.com/harfbuzz/harfbuzz/blob/main/COPYING)和实际构建所带依赖。

## 随 JAR 分发的图形定义

[Ecma International 的 ECMA-376 第 1 部分](https://ecma-international.org/publications-and-standards/standards/ecma-376/)（第 5 版，2016 年，附录 H）提供 `OfficeOpenXML-DrawingMLGeometries.zip`。JAR 在 `org/docplum/docx/internal/drawing/geometry/ecma376/` 下原样保留其中的 `presetShapeDefinitions.xml` 和 `presetTextWarpDefinitions.xml`。公式求值和绘制由本项目实现。随上述两份 XML 保留 `META-INF/ECMA-376-LICENSE.txt` 中的 [Ecma 版权与许可声明](https://ecma-international.org/policies/by-ipr/ecma-text-copyright-policy/)。

## 字素边界数据

当 JDK 尚未实现 [Unicode 字素边界规则 GB9c](https://www.unicode.org/reports/tr29/tr29-43.html#GB9c) 时，`IndicConjuncts` 使用由 [Unicode 15.1.0 DerivedCoreProperties.txt](https://www.unicode.org/Public/15.1.0/ucd/DerivedCoreProperties.txt) 中 `Indic_Conjunct_Break` 属性归并而来的区间。数据版权及许可见 `META-INF/ICU4J-LICENSE.txt` 开头的 Unicode License V3。

## 随 JAR 分发的断字规则

JAR 原样包含 [hyph-utf8 的 19 份 TeX 断字数据](https://github.com/hyphenation/tex-hyphen/tree/master/hyph-utf8/tex/generic/hyph-utf8/patterns/tex)。文件在 `org/docplum/docx/internal/typography/breaking/hyph-<语言代码>.tex`，各文件头保留作者、版本和许可声明。本项目只读取模式和例外词表，不执行 TeX。运行时不需要下载文件。

| 语言代码 | 随包许可说明 |
| --- | --- |
| `en-us` | Gerard D.C. Kuiken 的美式英语规则，另附 `META-INF/HYPH-EN-US-LICENSE.txt` |
| `de-1996`、`en-gb`、`es`、`fr`、`it`、`pl`、`da` | 原件内的 MIT 或 MIT/X11 许可 |
| `nl`、`sk`、`uk`、`el-monoton` | MIT，另附 `META-INF/HYPH-MIT.txt` |
| `pt` | 原件内的 BSD 3-Clause 许可 |
| `fi` | 原件许可自由分发模式文件 |
| `ca`、`hr`、`ru`、`sv`、`tr` | 采用原件允许的 [LaTeX Project Public License 1.3c](https://www.latex-project.org/lppl/lppl-1-3c.txt)，另附 `META-INF/LPPL-1.3c.txt` |

## 本地验证资料

- 本机 JDK、Maven、Word、字体和测试工具均不随应用分发。生成 PDF 可能嵌入字体子集，使用者需按实际字体授权选择字体。
- 从公开网站取得的文档、原生 Word 导出件、个人文件及其转换结果均留在本地。公开下载不代表可随代码再分发。
- `.local/`、`font-cache/` 和 `target/` 已在忽略清单中。发布前单独核对拟分发的源码、样例和依赖。

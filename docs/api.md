# Java API guide

[Home](../README.md) · [中文入门](../README.zh-CN.md) · [CLI equivalents](cli.md) · [Architecture](architecture.md)

The library requires Java 17 or later. Application code uses `org.docplum.docx.DocxDocument` and `org.docplum.docx.FallbackLayout`. Run `mvn verify` and open `target/reports/apidocs/index.html` for signatures, defaults and exceptions. The same reference ships in `target/docplum-docx-javadoc.jar`.

See [packaging notes](packaging.md) for Maven installation, executable jars and direct compiler use.

## Convert a DOCX to PDF

[Convert.java](../examples/Convert.java) opens a local document, configures fonts and writes a PDF. `open` finishes reading the document before it returns. Each `with…` method returns a new configuration view, so keep its return value.

For forms, keep a static view for archiving and use `withInteractiveForms()` to create a second view for supported editable controls. Editable fields can change line breaks and the PDF page count. If an application links to a page or records coordinates, use the exported PDF from the same view to determine those positions.

## Inputs

Supply a complete **unencrypted DOCX**. A password to open the file, an encrypted ZIP or a legacy binary `.doc` is unsupported. An OLE signature can indicate either an encrypted Office package or an older document. Save an unencrypted DOCX before converting. A filename always denotes a local path. Relative paths start at the working directory.

Each method below also accepts [`OpenOptions options`](#choose-defaults-while-opening) as its second argument. All inputs use the same ZIP directory and part checks.

| Method on `DocxDocument` | Reading and ownership |
| --- | --- |
| `open(Path source)` | Opens a local package for random access and releases it before returning. |
| `open(File source)` | Uses `source.toPath()`. |
| `open(String fileName)` | Uses `Path.of(fileName)`. URL strings are never fetched. |
| `open(byte[] source)` | Reads directly from the supplied bytes. Keep them unchanged during the call. You may reuse the array afterwards. |
| `open(InputStream source)` | Reads from the current position to EOF on success. No mark or reset is needed. The caller closes the stream. An error may leave it partially consumed. |
| `open(RandomAccessRead source)` | Reads parts on demand with offset zero as the start of the package. Give the call exclusive use of the reader. On success or failure it attempts to restore the initial position. The caller closes the reader. A failure to restore is reported. |

The last type is `org.apache.pdfbox.io.RandomAccessRead`. You can close a supplied input after `open`, before exporting. A sequential stream needs one chunked in-memory copy of the **compressed** package during reading. Prefer a file or seekable source for large uploads. DocPlum creates no temporary input ZIP. The directory, parsed document and content used by the model also cost memory. A small ZIP can expand to a large document.

```java
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import org.docplum.docx.DocxDocument;

final class StreamExport {
    static DocxDocument.PdfResult convert(InputStream source, OutputStream pdf,
                                          Path... fonts) throws IOException {
        return DocxDocument.open(source).withLayoutFonts(fonts).writePdf(pdf);
    }
}
```

## Outputs

| Method on the configured view | Result |
| --- | --- |
| `writePdf(Path output)`, `writePdf(File output)`, `writePdf(String fileName)` | Writes a local file. Returns `PdfResult` with the page count and PDF diagnostics. |
| `writePdf(OutputStream output)` | Writes to the supplied stream and returns the same result type. |

The caller closes all supplied streams. If an export fails, discard any partial bytes. Stage an HTTP response first if it must be all or nothing. Keep separate destinations for concurrent jobs.

All file overloads create parent directories, write a temporary file next to the result and then replace the target. Existing output files can be replaced. Keep the source, template, font files and outputs separate. Only file inputs supply an original path for overwrite checks. When you supply bytes, a reader or streams, protect any backing paths yourself.

## Choose defaults while opening

`DocxDocument.open(source)` is equivalent to `DocxDocument.open(source, OpenOptions.DEFAULT)`. Each `with…` method returns a new immutable configuration and preserves the other settings. Reuse a configuration across documents. The example below sets a Japanese layout and an application-specific workbook limit. Font files and fallback families are configured on the resulting document.

```java
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import org.docplum.docx.DocxDocument;
import org.docplum.docx.DocxDocument.OpenOptions;
import org.docplum.docx.FallbackLayout;

final class ImportPolicy {
    static DocxDocument open(Path source, Path fonts) throws IOException {
        var defaults = FallbackLayout.forLocale(Locale.JAPAN)
                .withPaper(595.3f, 841.9f)
                .withFontSize(11f);
        var options = OpenOptions.DEFAULT
                .withFallbackLayout(defaults)
                .withEastAsianLocale(Locale.JAPAN)
                .withMaxEmbeddedWorkbookBytes(16L * 1024 * 1024);
        return DocxDocument.open(source, options)
                .withLayoutFonts(fonts)
                .withFontFallback("Example Sans", "Noto Sans CJK JP", "Yu Gothic");
    }
}
```

| Method on `OpenOptions` | Default | Effect |
| --- | --- | --- |
| `withFallbackLayout(FallbackLayout layout)` | `FallbackLayout.WORD` | Supply paper and font defaults when paper size, default body style and default font size are all absent. |
| `withRefreshControls(boolean refresh)` | `false` | Refresh supported title and publication-date bindings from package data. An empty bound value can clear old content. |
| `withStyleTemplate(Path template)` | `null` | Supply a local DOCX or DOTX for same-name styles when the document enables `linkStyles`. Pass `null` to clear it. |
| `withEastAsianLocale(Locale locale)` | `null` | Supply missing Chinese, Japanese or Korean line-breaking and mixed-script preferences, independent of the paper preset. Pass `null` to clear it. |
| `withUnicodeBackend(DocxDocument.UnicodeBackend backend)` | `AUTO` | Choose a Unicode implementation before the document is read. Inspect `textBackends()` for the actual choice. |
| `withMaxEmbeddedWorkbookBytes(long bytes)` | `0` | Limit expanded bytes per embedded workbook. Zero leaves the limit unset. Negative values are invalid. |

`FallbackLayout.WORD` supplies Letter, Aptos and 12 pt for minimal inputs. Document settings take precedence. `FallbackLayout.forLocale` selects paper by region and font defaults by language and script. Explicit settings override the preset. Dimensions must be finite and positive. The minimum fallback font size is 0.5 pt.

The workbook limit counts all entries in each workbook that needs reading, including unused entries. An exact fit is allowed. Exceeding the limit skips the workbook and raises a diagnostic. Existing chart caches and previews remain available. The option does not bound total DOCX size, process memory or the sum across workbooks.

## East Asian character spacing

DocPlum reads [`w:characterSpacingControl`](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.characterspacingcontrol?view=openxml-3.0.1) in the document settings. An omitted value leaves punctuation and kana uncompressed.

| Word setting | Effect in eligible lines |
| --- | --- |
| `doNotCompress` | Preserve the extra space in full-width punctuation and kana. |
| `compressPunctuation` | Let the line use available space in full-width punctuation. |
| `compressPunctuationAndJapaneseKana` | Also allow space in Japanese kana. |

The document setting controls the space available when fitting a line. It can change line breaks and pagination without scaling glyphs. In Word compatibility mode 15, justified and distributed paragraphs can use it. Left-aligned paragraphs retain natural punctuation widths. Earlier modes can also use compression with left alignment.

Check paragraph [hanging punctuation](https://learn.microsoft.com/en-us/dotnet/api/documentformat.openxml.wordprocessing.overflowpunctuation?view=openxml-3.0.1), automatic spacing around Latin text and digits, kerning, and line-start restrictions separately. A punctuation mark may hang outside the text area even with `doNotCompress`.

PDF uses the resolved paragraph layout, including Word paragraphs in tables and text boxes. Chart labels, drawing text and WordArt have their own text layout.

To change these rules, edit the source document. The SDK and CLI use the same rules from the file. An explicit `w:overflowPunct w:val="0"` prevents line-end hanging in the paragraph. The `w:kinsoku` setting independently controls prohibited line starts and ends. These settings do not clip or resize oversized content.

## Match fonts and shaping

1. Start with the original fonts. `withLayoutFonts` accepts font files and directories. The engine searches directories recursively for TTF, OTF, TTC and OTC files and skips symlinks inside them. Each call replaces the previous list. Explicit files are loaded first. The renderer still searches system fonts and supplements them with directory entries. An empty list removes the extra candidates. Keep the system font set fixed for reproducible comparisons.
2. For an unavailable family, `withFontFallback(family, alternatives...)` appends alternatives in order. The requested family and document-specified substitutes have priority. An alias alone cannot supply font bytes.
3. Record `textBackends()` with the JDK, dependency versions and font file hashes. The default `AUTO` uses ICU4J when available. `JDK` selects the JDK Unicode implementation. An unavailable explicit `ICU4J` request produces a warning and falls back to the JDK. Shaping is selected independently. An empty `harfBuzzVersion()` indicates JDK shaping.
4. Add [ICU4J and JNA](../THIRD_PARTY_NOTICES.md) to the consuming application when needed. A compatible native HarfBuzz library must be available to JNA. The CLI includes the optional Java libraries. An SDK consumer can therefore see different line breaks on the same computer.

For a missing private-use symbol or Unicode noncharacter, `withMissingSymbol(DocxDocument.MissingSymbol.BOX)` draws a box and `BLANK` reserves equal space. Both modes warn. This choice applies only to those symbol categories.

## Read diagnostics

| Where to look | What it describes |
| --- | --- |
| `document.warnings()` | Input features and warnings raised while reading the document |
| `document.textBackends().warnings()` | Backend discovery and configuration |
| `result.warnings()` | Document warnings plus font, layout and drawing diagnostics for this PDF |

Handle `IOException` for document, rendering and file failures. Validate configuration values and handle `IllegalArgumentException` for invalid options. A page count alone cannot establish that text is visible or that a form remains usable. For important documents, compare the first different line, table fragment, labels, notes and page edges.

## Format boundaries

| Feature | Behavior to plan for |
| --- | --- |
| Tables and floats | Repeated headings, nested tables, splits and wrapping share page space. An explicit off-page position or fixed row can still clip content. Some legacy layouts permit overlap. |
| Fields and forms | Page numbers and supported references depend on the final layout. Locked or unresolved fields can retain cached values. Bound or locked controls can remain static. Buttons have no actions. |
| Charts | Native chart caches have priority, including explicitly empty caches and sparse entries. When the cache node is missing, supported workbook lookups cover a sheet-qualified A1 cell, row or column range. Only saved formula results are used. DocPlum does not recalculate formulas, refresh remote links or run macros. |
| Excel OLE | A usable preview has priority. Without it, the renderer can use an unambiguous chart from a worksheet or chart sheet. It cannot reproduce an arbitrary worksheet as a page. |
| Chart labels | A long diagonal category label may end with an ellipsis. The PDF exposes the visible prefix. Two labels can share a truncated prefix. |
| Shapes | An explicitly collapsed point text area can suppress its text. An unrotated, wrapping horizontal inline VML box with explicit zero width, no relative width, no horizontal insets and no stroke can preserve height while hiding its text. Suppressed text is unavailable to extraction and screen readers. |
| Art and print | WordArt, artistic borders, legacy previews, chart effects and equation wrapping can differ from the originating application. Check the final print at the intended page size. |

## Handle external inputs

Run untrusted jobs with application-defined resource budgets and access to only the required input, fonts and output paths. Inspect the resulting links and document-provided text before publication. Check the PDF metadata as well. For example, DocPlum copies a nonblank author from the source document.

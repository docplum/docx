# DocPlum Docx

[简体中文](README.zh-CN.md) · [Java API](docs/api.md) · [Command line](docs/cli.md) · [Release notes](CHANGELOG.md) · [Contributing](CONTRIBUTING.md)

Convert DOCX documents to PDF locally with Java 17 or later. DocPlum lays out sections, columns, tables, floating objects, headers, footers, page fields and footnotes. It runs without Microsoft Word or a conversion service.

## Try it from source

Use JDK 17 or later, Maven 3.9.x and local fonts that cover the text. Maven’s core checks need an embeddable font in a standard system or user font directory. Run these commands in a fresh checkout. The sample generator uses only the JDK and creates a one-page input with a table. It refuses to overwrite an existing file.

```sh
mvn verify
java examples/CreateSample.java target/sample.docx
java -jar target/docplum-docx.jar target/sample.docx target/notes.pdf --unicode auto
```

Check for **Field notes** and the table entry **Clear skies** in `target/notes.pdf`. When moving the CLI, keep `docplum-docx.jar` next to its `lib/` directory. Use `--help` to list the options. The [CLI guide](docs/cli.md) covers fonts, forms, layout defaults and diagnostics.

## Use the Java library

Add this dependency to your application. If your repository does not yet carry 0.1.2, run `mvn install` in this checkout to install the same version locally.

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

Open an **unencrypted DOCX** using a `Path`, `File`, local filename, `byte[]`, `InputStream` or PDFBox `RandomAccessRead`. Every input supports `open(source)` and `open(source, options)`. Start with `DocxDocument.OpenOptions.DEFAULT` and [set only what you need](docs/api.md#choose-defaults-while-opening).

DocPlum reads [East Asian spacing and line breaking](docs/api.md#east-asian-character-spacing) from the document. A paragraph can allow hanging punctuation even when the document disables compression.

Local files and seekable inputs are read on demand. An input stream needs memory for the compressed package. `writePdf` accepts a path, file, local filename or `OutputStream`. You close the streams and readers you supply. See the [input and output contracts](docs/api.md#inputs) for cursor handling and file replacement.

The [runnable example](examples/Convert.java) accepts optional font files or directories after the output directory. To run it against the packaged library on macOS or Linux, use the sample input from above.

```sh
java -cp 'target/docplum-docx.jar:target/lib/*' examples/Convert.java target/sample.docx target/sdk
```

For Windows, use `"target/docplum-docx.jar;target/lib/*"` as the class path.

## Plan for real documents

- **Fonts.** Use `withLayoutFonts` to supply local font files or directories for PDF layout. The engine also searches system fonts. The CLI includes ICU4J and JNA in `lib/`. They are optional for Maven consumers. Native HarfBuzz is supplied by the host. Check `textBackends()` when comparing machines.
- **Output.** A successful export can include substitutions, clipped material or shortened chart labels. Read the diagnostics and check critical pages. Review [format coverage and limitations](docs/api.md#format-boundaries) before deploying.
- **Input.** Keep your own resource budgets and output directories. Review embedded media, links and metadata before redistributing converted documents.

## Develop

`mvn test` runs the core checks. `mvn verify` also builds the library, sources and public Javadoc. See [test selection and reproducibility](CONTRIBUTING.md#run-the-checks), the [layout design](docs/architecture.md) and [packaging notes](docs/packaging.md).

## License

[MITNC-1.0](LICENSE) is a source-available license with an exclusion covering Anthropic and the parties defined in Section 2. Read the full terms before using or redistributing this project. Dependencies and bundled data have [separate notices](THIRD_PARTY_NOTICES.md).

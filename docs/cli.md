# Command line

[Home](../README.md) · [API](api.md) · [Development](../CONTRIBUTING.md)

Use Java 17 or later. From the project root, run `mvn verify`. Use the JAR and all files in its sibling `lib/` directory. Run without the shell's wildcard expansion for font directories. CLI help and diagnostic messages are in Chinese.

```sh
java -jar target/docplum-docx.jar --help
java -jar target/docplum-docx.jar input.docx output/report.pdf --unicode auto
```

Supply the local path to an unencrypted DOCX followed by the output path ending in `.pdf`. Put options after the paths. Only `--font` and `--font-fallback` may be repeated. Quote paths and names that contain spaces. For byte arrays or streams use the [Java API](api.md#inputs).

## Document options

| Flag | Effect |
| --- | --- |
| `--interactive-forms` | Produce editable PDF fields for supported controls. The default is static. Editable fields can change PDF pagination. Buttons have no actions. |
| `--refresh-controls` | Refresh supported bound titles and publication dates from package values. The default keeps caches. |
| `--style-template FILE` | Provide a local DOCX or DOTX for documents that request linked styles. |
| `--max-embedded-workbook-bytes N` | Limit expanded bytes per embedded XLSX when reading missing chart data. A nonnegative integer is required. `0` is the default and adds no limit. |

## Text options

| Flag | Effect |
| --- | --- |
| `--font PATH` | Add a font file or directory for PDF layout. System font discovery stays active. |
| `--font-fallback "Family=Alternative"` | Append a fallback family. A font with that name must be available. |
| `--missing-symbol box` or `blank` | Draw a box (default) or reserve blank space for an unavailable private-use symbol or Unicode noncharacter. Both issue a warning. |
| `--unicode auto`, `jdk` or `icu4j` | Select the Unicode service and print the detected backend and available shaper. `auto` is the default. |
| `--east-asian-locale TAG` | Supply missing East Asian language and layout hints. Examples include `zh-TW`, `ja-JP` and `ko-KR`. |

For repeatable conversions on a server, pin both the supplied files and the system font set. The following example uses application-selected input and font paths.

```sh
java -jar target/docplum-docx.jar report.docx out/report.pdf \
  --font "/srv/fonts" --font-fallback "Example Sans=Noto Sans" \
  --unicode auto --max-embedded-workbook-bytes 16777216
```

The optional native shaper uses JNA. Depending on the JDK, the JVM may issue a native-access warning. If your deployment allows native access for **all** class-path code, the JVM option `--enable-native-access=ALL-UNNAMED` goes before `-jar`. For a Java-only deployment, see [SDK dependency selection](api.md#match-fonts-and-shaping).

## Layout defaults

Use these for minimal packages missing the paper size, default body style and default font size. Document values take precedence. Explicit fallback values override the fallback locale.

| Flag | Value |
| --- | --- |
| `--fallback-locale TAG` | Locale such as `en-US`, `en-GB` or `zh-CN` |
| `--fallback-paper SIZE` | `A4`, `Letter` or positive width and height in points, for example `540x720` |
| `--fallback-font FAMILY` | Family name for missing font choices |
| `--fallback-size POINTS` | Finite size in points, at least 0.5 |

## Results

- On success the program prints the output path and page count. A successful command can still write warnings to standard error.
- Invalid options or unsupported output extensions return exit code `2` with usage information. Conversion I/O errors return `1`.
- If a result differs across machines, start with `--unicode auto`, compare the exact font files, and check whether the original uses cached fields, linked styles or workbook data. Review [format boundaries](api.md#format-boundaries).

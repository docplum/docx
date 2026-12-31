# Contributing to DocPlum Docx

Start with the [sample](README.md#try-it-from-source) for a quick end-to-end check. For a rendering issue, read [how a document reaches the page](docs/architecture.md) and pick the smallest suite that covers the decision.

## Build locally

Use JDK 17 or later and Maven 3.9.x. Check `mvn -version` and `java -version` when switching JDKs. Maven compiles the same sources with `--release 17` on each JDK. Keep preview features and version-specific classes out of the library. The checks use headless Java2D. Maven supplies no font paths, so its core checks require an embeddable font installed in a standard system or user directory. No word processor or external test corpus is required.

```sh
mvn clean verify
```

The build runs the core checks, packages the application and its runtime libraries under `target/`, and attaches the source and Javadoc jars. Use `mvn install` if you want a second Maven project to consume the current snapshot. For a change to dependencies, check a clean build so stale libraries cannot affect the result.

## Run the checks

`mvn test` compiles the test sources and invokes `RenderChecks --core` through the Maven Exec plugin. Look for the selected suites and the exit status. Surefire's test count does not count these checks.

On macOS or Linux, the launcher packages the project and runs the selected checks against the jar. Set `JAVA_HOME` to run both steps with the same JDK. For a baseline change, repeat the build and full checks on JDK 17, 21, 25 and 27 with the same fonts. Compare outputs on one runtime first, then run the same jar on the other runtimes.

```sh
./scripts/check.sh --list
./scripts/check.sh --core
./scripts/check.sh --suite package
./scripts/check.sh --suite text.tabs
./scripts/check.sh --suite tables
```

`--list` marks the core selection. `--suite` accepts one full name or a group. Omit the selector for the full set. Each invocation builds its own small DOCX packages in a temporary directory. The runner stops at the first failure and prints the suite name before running it.

For geometry checks, supply licensed **font files** as positional arguments after the selector. For example, in a POSIX shell with a directory of TrueType files, set `FONT_DIR` to its path and run the following commands.

```sh
./scripts/check.sh --core "$FONT_DIR"/*.ttf
./scripts/check.sh --suite wrapping.pages "$FONT_DIR"/*.ttf
./scripts/check.sh "$FONT_DIR"/*.ttf
```

With an existing build you can run the Java entry point directly. Windows uses `;` between class path entries.

```sh
java -Djava.awt.headless=true -cp "target/docplum-docx.jar:target/lib/*:target/test-classes" org.docplum.docx.cli.RenderChecks --core
```

The core selection avoids checks that depend on particular font metrics. The full set includes cases with expected positions for specific fonts, including Calibri. The engine also searches system fonts. Some checks look for explicitly supplied files by base name and only run with those inputs. A directory argument enables discovery in the renderer but cannot satisfy those file-name checks. Inspect the missing-font list after a successful run. Other checks depend on available collections, versions or macOS fonts and can return early without a missing-file message. Record the actual fonts, JDK and optional backends when comparing results. See [font selection](docs/api.md#match-fonts-and-shaping).

## Report a rendering issue

1. Give the library version, JDK, operating system, API or CLI options, original fonts, available substitutes and `textBackends()`. Include the relevant diagnostics.
2. Share a minimal, redistributable DOCX or a recipe to create it. Remove private metadata, embedded workbooks, tracked changes, links, author names and image descriptions that reveal local paths.
3. Identify the first differing page and object. Explain the expected and observed output, including any missing content. If comparing with Word, include the export environment and a cropped reference where permitted.
4. For a performance issue, give input size, page count, heap, concurrency and whether the measurement includes opening, font discovery and output I/O. Separate the first call from subsequent calls.

## Change a layout rule

Put an input interpretation in the reader, a line decision in text layout, and a space or break decision in placement. Keep painting consistent with committed geometry. When a trial and the final placement need the same decision, trace their inputs to the component that owns the rule. Distinguish intentional compatibility behavior from a calculation or state error.

Extend the closest suite under [checks](src/test/java/org/docplum/docx/checks). Prefer small examples built with `WordXml` and `DocxFixtures`. Verify the visible or extractable result, add a counterexample and check the neighboring boundary. Avoid copying third-party files, machine paths or font binaries into the source tree. Describe the cases run, remaining limitations and any changes to output or public behavior. Review the [license](LICENSE) and [notices](THIRD_PARTY_NOTICES.md) before distributing contributions.

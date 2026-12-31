# Building and checking a distribution

[Home](../README.md) · [API](api.md) · [CLI](cli.md) · [Contributor checks](../CONTRIBUTING.md#run-the-checks)

Build the library and CLI from the same checkout with `mvn clean verify`. Run `mvn install` to resolve this version from your local Maven repository in another project.

## What Maven produces

From a clean working copy, run `mvn clean verify` with JDK 17 or later. Run the [core checks](../CONTRIBUTING.md#run-the-checks) with fonts available in the standard font directories. The local build uses a fixed base name. On installation, Maven uses the artifact ID and version from [the POM](../pom.xml).

| Path under `target/` | Use |
| --- | --- |
| `docplum-docx.jar` | Library, resources and command-line entry point |
| `lib/` | Runtime libraries for the command line |
| `docplum-docx-sources.jar` | Library sources and resources |
| `docplum-docx-javadoc.jar` | Documentation of the public Java package |
| `reports/apidocs/index.html` | Local entry point for the API documentation |

For Maven consumption, run `mvn install` and declare the dependency as shown in [the README](../README.md#use-the-java-library). Maven resolves PDFBox, JSVG and their transitive dependencies. ICU4J and JNA are optional. The command-line package provides both Java libraries. The native HarfBuzz library, fonts and JDK come from the host.

Keep `pdfbox-io` on both the compiler and runtime class paths. PDFBox already brings in this library. It provides the file reader and the `RandomAccessRead` interface used by the [public API](api.md#inputs).

The library and CLI share one ordinary jar for Java 17 and later. To check the bytecode target, run `javap -verbose -classpath target/docplum-docx.jar org.docplum.docx.DocxDocument` and look for major version 61 and minor version 0.

The executable jar has a manifest with relative `lib/` paths. Standard Maven consumption uses resolved dependencies on the class path. A separate `javac` invocation with path linting can warn about missing manifest paths when the jar is taken out of its distribution directory. With `-Werror` those warnings can fail compilation. For direct compiler use, keep the jar with its sibling `lib/` directory.

## Check the actual files

1. Check `mvn -version` and `java -version`. Build in a fresh directory to avoid carrying stale jars or resources into the distribution.
2. Run `jar tf target/docplum-docx.jar`. Check the main classes, drawing data, hyphenation patterns, license and [third-party notices](../THIRD_PARTY_NOTICES.md). Check the two companion jars as well. Keep local work directories (`.local/`, `reports/`, `validation/`), test outputs, external fonts, editor backups and third-party documents out of source archives and jars.
3. Use the [sample generator](../examples/CreateSample.java) and [conversion example](../examples/Convert.java) to check the PDF page count, title and table contents. Test the command line in a directory separate from the build. Move the full `lib/` directory with the jar.
4. Test the documented dependency in a second Maven project, first with its regular dependencies and then with the optional libraries you intend to use. Inspect the dependency tree and `textBackends()`. Keep fonts, JDK and shaping configuration fixed for layout comparisons.
5. Before redistributing a build, check the [license](../LICENSE), include the notices, retain dependency metadata and use checksums to identify the exact files tested.

## Publishing is separate

This build creates local artifacts. It does not sign them or submit a release. Before any publication, verify the group namespace, source repository, release version and tag, signing arrangements and the destination's [publishing requirements](https://central.sonatype.org/publish/requirements/). Keep signing keys and repository credentials out of project files.

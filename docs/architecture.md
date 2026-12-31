# How a document reaches the page

Start with the [API](api.md) for calls and defaults. This guide is for changing the renderer. Paths below are relative to [the implementation](../src/main/java/org/docplum/docx/internal). The supported entry points are in `org.docplum.docx` and the [CLI](cli.md).

## Follow a conversion

```text
DocxDocument.open
  PackageSource → named parts and independent streams
  WordPackage   → content types, relationships, media and package warnings
  WordReader    → settings, styles and content → document model
  with…         → export settings on a new view of the document
  writePdf      → PdfFlow → page content → PdfCanvas + PDFBox
```

The reader resolves Word settings and relationships into the document model. The model carries text, style, table and drawing data after the package closes. Typography supplies character boundaries, font metrics and shaping. Paragraph, table and floating-object rules use those measurements and the available space. `PdfFlow` coordinates pagination, including retries for page-dependent fields. The PDF drawing code uses the accepted page geometry, resolves links and finishes font embedding before PDFBox saves the document.

## Package boundary

The CLI and all six `DocxDocument.open` overload pairs use the same [immutable options](api.md#choose-defaults-while-opening). Each option is validated before the input is consumed. `WordReader` selects the Unicode backend once per document. The document retains its model and any known source path for output protection.

The JDK backend uses [extended grapheme clusters](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/regex/Pattern.html) (`\X`) for character boundaries. If the matcher splits Indic conjuncts, the Unicode layer joins them before returning character boundaries. Line breaking uses a separate line iterator. ICU4J provides its own boundaries when selected. Keep the JDK, text backend and font files fixed when comparing layout changes.

The outer package has one read path for both DOCX inputs and linked style templates.

1. `ooxml/opc/PackageSource` adapts each input to [PDFBox IO](https://pdfbox.apache.org/3.0/migration.html). It opens local files with `RandomAccessReadBufferedFile`, wraps arrays directly and buffers sequential streams in chunks. It closes its own readers on success or failure. For a caller-supplied random reader it restores the cursor instead. The caller closes supplied streams and readers.
2. `ZipDirectory` locates a single-volume ZIP or ZIP64 directory. A candidate end record must match the actual entry count and byte range. Duplicate UTF-8 names select the last entry. Opening a part checks its local header, data range and any descriptor against the index. See [PKWARE APPNOTE](https://pkware.cachefly.net/webdocs/casestudies/APPNOTE.TXT) sections 4.3 and 4.5.3.
3. `PartStream` keeps a separate cursor per part, reads only its compressed range and uses the JDK [Inflater](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/zip/Inflater.html) for raw DEFLATE. It checks size and CRC32 when the part is fully read. A size probe can stop after an image header. Unused media remain compressed.

Keep Word relationships and content selection in `WordPackage`. Each resolved embedded workbook has one reader for the lifetime of the package. Its first pass checks the entire workbook, including duplicate part names and expanded bytes in unused members. The index retains at most one read buffer of complete parts in ZIP order. A request that cannot be served from the index streams only through the last requested part. A failed validation never populates the cache.

## Find the owner of a decision

| First unexpected result | Start here | What to carry forward |
| --- | --- | --- |
| A source fails to open or selects different parts | `ooxml/opc/PackageSource`, `ZipDirectory`, `PartStream`, then `WordPackage` | Source kind, original cursor, ZIP metadata, first requested part, content type and relationship target. Reproduce with the `package` suite. |
| An inherited value or a missing object | `ooxml`, `ooxml/styles`, `Inlines`, `Drawings`, `Tables` | Selected representation, style, explicit zero, false and omitted values. Check the source part and its relationships. |
| An unexpected face or advance | `typography/font`, `typography/unicode`, `typography/shaping` and `export/pdf/PdfFonts` | Requested family, selected face, grapheme, shaped advance and backend. A family alias does not guarantee glyph coverage. |
| A line break, tab or line height | `layout/paragraph`, `typography/breaking`, `LineScanner`, `LineTabs`, `LineHeight` | Source span, usable band, accepted break, advances, tab group and line metrics. `PdfLines` composes a paragraph from these decisions. |
| A column width or border | `layout/table` | Grid and cell constraints, span, preferred width, border ownership and margins. Resolve percentages in the containing area. |
| A row or note moved to another page | `PdfTables`, `RowPlacement`, `RowNotes`, `PageFootnotes`, `PageRows` | Row source, accepted per-cell cuts, actual references and remaining space. Revisit both the current and the next fragment. |
| A float overlaps text | `layout/floating`, `FloatingTables`, `CellWrap`, `PageExclusions`, `FixedWrapPlan` | Reference axes, physical extent, wrapping distances, source fragment and page. Inside a cell, also check the row fragment. |
| A page, column or field changes during retry | `SectionPlan`, `ColumnBalance`, `PdfFlow`, `PageFields` | Original source cursor, break cause, reservations, field values and accepted target. Check progress across retries. |
| A chart label or picture is clipped | `drawing/chart`, `drawing/geometry`, `PdfChart` and `PdfCanvas` | Series, original text, measured lines, transforms, plot bounds and clip. Check the visible label and the text that can be copied. |
| A link, image, form or glyph goes missing in output | `PdfCanvas`, `PdfForms`, `PdfText` | Committed geometry, actual glyphs, destination or resource identity. Verify visible output as well as extraction. |

An unqualified class in the table is in `export/pdf` unless listed with an input or drawing package. [The test suites](../src/test/java/org/docplum/docx/checks) use the same subject areas.

## Extend a model family

The model selects the concrete type. Each traversal decides how to measure or paint it. A complete traversal implements a small visitor for its family. Add a method for a new variant so the compiler identifies every handler that needs a decision. Keep a local type check when an operation only needs a subset, such as collecting links or finding text runs.

| Family | Where the decision belongs |
| --- | --- |
| `Equation.Expr` | `PdfMath` measures boxes at a given level. Pass recursive context to children and leave siblings unchanged. |
| `Inline` | `PdfInlines` builds atoms for one paragraph. Preserve text buffering across bookmarks, flush at field boundaries and dispatch distributed labels separately from other layered text. |
| `Drawing` | `PdfCanvas` paints at the committed geometry. Layout still owns reservations and wrapping. |
| `PictureLayer` | Cropping, PDF painting and shadow masks traverse the same layers. Each traversal owns its transform or clipping context. |
| `VectorMark` | `PdfChart` renders chart marks, including clipped marks. A figure used inside a picture follows the picture traversal. |

Keep mutable state scoped to a single traversal. For example, a text box can contain a second inline sequence while the outer paragraph still has a pending bookmark.

## Trace a row with a footnote

Consider a table where the first two rows fit at the bottom of a column and a later row contains the first note reference.

1. Read table and cell properties, then establish the column grid and available cell width. Keep fixed and minimum heights distinct from measured content.
2. Measure the lines in each cell. A title, an empty paragraph, a line and a wrapping exclusion can each consume different amounts of space. Record the content position along with the height.
3. Try a placement against the current column, repeated heading, obstacles and notes. `RowPlacement` uses column-relative horizontal coordinates and paper-relative vertical coordinates. In the PDF layout, lengths are in points. One twip equals 1/20 point. Check source units before converting any XML value.
4. A trial must charge only the additional space for references accepted by its cut. An earlier note already on the page must stay reserved. If adding the later row also adds a note that no longer fits, try the earlier legal cut.
5. On acceptance, carry the unconsumed source to the next column or page. For a floating table, `TableSlice` describes the source row and per-cell offsets at each end, its physical zone and its note IDs. Repeated headers and continuation space have distinct owners. A trial rejected on the previous page must not emit a second reference or a stale exclusion.
6. At the new location, check the width, origin, available height and wrapping objects again. Reuse measurements only while the inputs that determine them still hold. A changed width can move the reference to a different line.

The same reasoning applies to a paragraph beside a float. `ParagraphPlan` records provisional lines, source positions and whether the available height affected measurement. Its binding decides when a new column requires fresh measurement. A split equation can need a different cut even at the same width. Every retry uses the destination writing direction. A resolved field can also change line boundaries or height at the same advance.

`PageExclusions` keeps committed paper coordinates distinct from the usable bands projected into a column. A group of floating tables commits together. Each member retains its own wrapping rectangle, source cut and references. Column balancing must include header and footer exclusions. `PageJustification` distributes remaining space after the break and preserves objects tied to paper coordinates.

## Follow visible content

- Select the drawing representation and check its own nonvisual properties before resolving media or emitting a fallback. A hidden child of a group does not hide its siblings.
- Keep a picture's layout identity when adding effects. Resolve paint opacity for each layer, then apply any whole-object opacity to the composed result.
- Check special symbols against the text being rendered. A field can resolve during pagination. Inspect the selected glyph and the PDF diagnostics for the resolved text.

## Check a change at its boundary

- Identify the earliest divergence with the same fonts and backends. Change the component that knows the original value. Check all consumers of its result.
- Include an example where the rule should apply, one where it must stay inactive, and the exact fit with a one-twip change on each side when geometry is involved. Combine the feature with a second column, a note, a split row or a repeated heading when those affect its inputs.
- Compare retained text, placement, actual ink, links and forms. Text can still be extracted outside a clip. Pixel equality alone will miss a broken destination or stale field.
- If Word clips text, record both the reference behavior and the intended result. Preserve supported exceptions with their trigger and a counterexample. Avoid file identifiers, document text and thresholds fitted to one screenshot.

See [Contributing](../CONTRIBUTING.md) for commands and a reproducible bug report.

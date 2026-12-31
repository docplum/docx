package org.docplum.docx.cli;

import org.docplum.docx.checks.DocumentChecks;
import org.docplum.docx.checks.EquationChecks;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.checks.chart.ChartAxisChecks;
import org.docplum.docx.checks.chart.ChartGeometryChecks;
import org.docplum.docx.checks.chart.ChartLabelChecks;
import org.docplum.docx.checks.chart.ChartRenderChecks;
import org.docplum.docx.checks.chart.EmbeddedWorkbookChecks;
import org.docplum.docx.checks.drawing.DiagramChecks;
import org.docplum.docx.checks.drawing.ImageRecordChecks;
import org.docplum.docx.checks.drawing.MetafileLayoutChecks;
import org.docplum.docx.checks.drawing.PictureColorChecks;
import org.docplum.docx.checks.drawing.PictureLayoutChecks;
import org.docplum.docx.checks.drawing.ShapeChecks;
import org.docplum.docx.checks.drawing.TextBoxChecks;
import org.docplum.docx.checks.drawing.VmlChecks;
import org.docplum.docx.checks.fields.BookmarkChecks;
import org.docplum.docx.checks.fields.NumberingChecks;
import org.docplum.docx.checks.fields.PageFieldChecks;
import org.docplum.docx.checks.pagination.ContinuedNoteChecks;
import org.docplum.docx.checks.pagination.FootnoteChecks;
import org.docplum.docx.checks.pagination.KeepChecks;
import org.docplum.docx.checks.pagination.MarginChecks;
import org.docplum.docx.checks.pagination.PageChecks;
import org.docplum.docx.checks.pagination.TableNoteChecks;
import org.docplum.docx.checks.table.FloatingTableBreakChecks;
import org.docplum.docx.checks.table.FloatingTableChecks;
import org.docplum.docx.checks.table.NestedTableChecks;
import org.docplum.docx.checks.table.RowFragmentChecks;
import org.docplum.docx.checks.table.TableFormatChecks;
import org.docplum.docx.checks.table.TableGridBoundaryChecks;
import org.docplum.docx.checks.table.TablePositionChecks;
import org.docplum.docx.checks.table.TableWidthChecks;
import org.docplum.docx.checks.table.TableWrapChecks;
import org.docplum.docx.checks.text.AlignmentChecks;
import org.docplum.docx.checks.text.BidiChecks;
import org.docplum.docx.checks.text.CharacterSpacingChecks;
import org.docplum.docx.checks.text.CharacterStyleChecks;
import org.docplum.docx.checks.text.EastAsianBreakChecks;
import org.docplum.docx.checks.text.EastAsianFontChecks;
import org.docplum.docx.checks.text.FontEffectChecks;
import org.docplum.docx.checks.text.FontTableChecks;
import org.docplum.docx.checks.text.GraphemeChecks;
import org.docplum.docx.checks.text.HyphenationRuleChecks;
import org.docplum.docx.checks.text.LineBreakChecks;
import org.docplum.docx.checks.text.ParagraphChecks;
import org.docplum.docx.checks.text.TabChecks;
import org.docplum.docx.checks.text.TextBackendChecks;
import org.docplum.docx.checks.wrapping.CellAnchorChecks;
import org.docplum.docx.checks.wrapping.ColumnAnchorChecks;
import org.docplum.docx.checks.wrapping.FrameChecks;
import org.docplum.docx.checks.wrapping.PageAnchorChecks;
import org.docplum.docx.checks.wrapping.ShapeWrapChecks;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * 无参数或直接传字体文件时运行全部模块。--core 只选与指定字体度量无关的用例。
 * --suite 可选完整名称或一级模块，例如 tables.fragments 或 tables。
 */
public final class RenderChecks {
    private RenderChecks() {}

    @FunctionalInterface
    private interface Check {
        void run(DocxFixtures docs) throws IOException;
    }

    private record Suite(String name, boolean core, Check check) {}

    private static final List<Suite> SUITES = List.of(
            new Suite("package", true, docs -> new DocumentChecks(docs).run()),
            new Suite("text.backends", true, docs -> new TextBackendChecks(docs).run()),
            new Suite("text.dictionaries", true, docs -> HyphenationRuleChecks.run()),
            new Suite("fonts.tables", true, docs -> new FontTableChecks(docs).run()),
            new Suite("drawing.records", true, docs -> new ImageRecordChecks(docs).run()),
            new Suite("tables.grid", true, docs -> new TableGridBoundaryChecks(docs).run()),
            new Suite("pagination.keep", true, docs -> new KeepChecks(docs).run()),
            new Suite("charts.workbook", true, docs -> new EmbeddedWorkbookChecks(docs).run()),
            new Suite("pagination.table-notes", true, docs -> new TableNoteChecks(docs).run()),
            new Suite("options.layout", false, docs -> new LayoutOptionChecks(docs).run()),
            new Suite("options.templates", false, docs -> new TemplateChecks(docs).run()),
            new Suite("fonts.fallback", false, docs -> new FontFallbackChecks(docs).run()),
            new Suite("fonts.east-asian", false, docs -> new EastAsianFontChecks(docs).run()),
            new Suite("fonts.clusters", false, docs -> new GraphemeChecks(docs).run()),
            new Suite("fonts.symbols", false, docs -> new SymbolChecks(docs).run()),
            new Suite("fonts.effects", false, docs -> new FontEffectChecks(docs).run()),
            new Suite("text.styles", false, docs -> new CharacterStyleChecks(docs).run()),
            new Suite("text.bidi", false, docs -> new BidiChecks(docs).run()),
            new Suite("text.breaks", false, docs -> new LineBreakChecks(docs).run()),
            new Suite("text.cjk", false, docs -> new EastAsianBreakChecks(docs).run()),
            new Suite("text.spacing", false, docs -> new CharacterSpacingChecks(docs).run()),
            new Suite("text.tabs", false, docs -> new TabChecks(docs).run()),
            new Suite("text.alignment", false, docs -> new AlignmentChecks(docs).run()),
            new Suite("text.paragraph", false, docs -> new ParagraphChecks(docs).run()),
            new Suite("fields.pages", false, docs -> new PageFieldChecks(docs).run()),
            new Suite("fields.bookmarks", false, docs -> new BookmarkChecks(docs).run()),
            new Suite("fields.numbering", false, docs -> new NumberingChecks(docs).run()),
            new Suite("fields.forms", false, docs -> new FormChecks(docs).run()),
            new Suite("drawing.vml", false, docs -> new VmlChecks(docs).run()),
            new Suite("drawing.colors", false, docs -> new PictureColorChecks(docs).run()),
            new Suite("drawing.images", false, docs -> new PictureLayoutChecks(docs).run()),
            new Suite("drawing.metafiles", false, docs -> new MetafileLayoutChecks(docs).run()),
            new Suite("drawing.text-boxes", false, docs -> new TextBoxChecks(docs).run()),
            new Suite("drawing.shapes", false, docs -> new ShapeChecks(docs).run()),
            new Suite("drawing.diagrams", false, docs -> new DiagramChecks(docs).run()),
            new Suite("charts.rendering", false, docs -> new ChartRenderChecks(docs).run()),
            new Suite("charts.geometry", false, docs -> new ChartGeometryChecks(docs).run()),
            new Suite("charts.axes", false, docs -> new ChartAxisChecks(docs).run()),
            new Suite("charts.labels", false, docs -> new ChartLabelChecks(docs).run()),
            new Suite("wrapping.shapes", false, docs -> new ShapeWrapChecks(docs).run()),
            new Suite("wrapping.pages", false, docs -> new PageAnchorChecks(docs).run()),
            new Suite("wrapping.cells", false, docs -> new CellAnchorChecks(docs).run()),
            new Suite("wrapping.columns", false, docs -> new ColumnAnchorChecks(docs).run()),
            new Suite("wrapping.frames", false, docs -> new FrameChecks(docs).run()),
            new Suite("tables.widths", false, docs -> new TableWidthChecks(docs).run()),
            new Suite("tables.nesting", false, docs -> new NestedTableChecks(docs).run()),
            new Suite("tables.positions", false, docs -> new TablePositionChecks(docs).run()),
            new Suite("tables.format", false, docs -> new TableFormatChecks(docs).run()),
            new Suite("tables.fragments", false, docs -> new RowFragmentChecks(docs).run()),
            new Suite("tables.floating", false, docs -> new FloatingTableChecks(docs).run()),
            new Suite("tables.continuation", false, docs -> new FloatingTableBreakChecks(docs).run()),
            new Suite("tables.exclusions", false, docs -> new TableWrapChecks(docs).run()),
            new Suite("pagination.margins", false, docs -> new MarginChecks(docs).run()),
            new Suite("pagination.pages", false, docs -> new PageChecks(docs).run()),
            new Suite("pagination.columns", false, docs -> new ColumnChecks(docs).run()),
            new Suite("pagination.notes", false, docs -> new FootnoteChecks(docs).run()),
            new Suite("pagination.continuation", false, docs -> new ContinuedNoteChecks(docs).run()),
            new Suite("equations", false, docs -> new EquationChecks(docs).run())
    );

    public static void main(String[] args) throws IOException {
        if (args.length == 1 && args[0].equals("--list")) {
            for (var suite : SUITES) {
                System.out.println(suite.name() + (suite.core() ? "  [core]" : ""));
            }
            return;
        }

        List<Suite> selected = SUITES;
        int start = 0;
        if (args.length > 0 && args[0].equals("--core")) {
            selected = SUITES.stream().filter(Suite::core).toList();
            start = 1;
        } else if (args.length > 0 && args[0].equals("--suite")) {
            if (args.length < 2) throw new IllegalArgumentException("--suite 后需要模块名，可用 --list 查看");
            String name = args[1];
            selected = SUITES.stream().filter(s -> s.name().equals(name) || s.name().startsWith(name + ".")).toList();
            if (selected.isEmpty()) throw new IllegalArgumentException("未知模块 " + name + "，可用 --list 查看");
            start = 2;
        }
        for (int i = start; i < args.length; i++) {
            if (args[i].startsWith("--")) throw new IllegalArgumentException("未知或重复的检查选项 " + args[i]);
        }
        var fonts = Arrays.stream(args, start, args.length).map(Path::of).toArray(Path[]::new);
        try (var docs = new DocxFixtures(fonts)) {
            System.out.println("检查模块 " + selected.size() + "/" + SUITES.size() + "，显式字体路径 " + fonts.length);
            for (var suite : selected) {
                System.out.println("运行 " + suite.name());
                suite.check().run(docs);
            }
            if (!docs.missingFonts().isEmpty()) {
                System.out.println("按文件名检查时未找到的显式字体 " + String.join(", ", docs.missingFonts()));
            }
        }
        System.out.println("已选模块检查通过，字体相关断言按实际环境执行");
    }
}

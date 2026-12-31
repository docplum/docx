package org.docplum.docx.internal.export.pdf;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.docplum.docx.DocxDocument;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.BodyIndex.TableAt;
import org.docplum.docx.internal.export.pdf.FloatingTables.TextGap;
import org.docplum.docx.internal.export.pdf.PageFootnotes.Calls;
import org.docplum.docx.internal.export.pdf.PageFootnotes.Footnotes;
import org.docplum.docx.internal.export.pdf.PageFootnotes.Placement;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.Placed;
import org.docplum.docx.internal.export.pdf.PdfLayout.Start;
import org.docplum.docx.internal.export.pdf.SectionPlan.Entry;
import org.docplum.docx.internal.export.pdf.SectionPlan.Join;
import org.docplum.docx.internal.export.pdf.PageExclusions.FloatingPicture;
import org.docplum.docx.internal.export.pdf.PageExclusions.Reservation;
import org.docplum.docx.internal.export.pdf.PageExclusions.Use;
import org.docplum.docx.internal.export.pdf.PageExclusions.Window;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Keep;
import org.docplum.docx.internal.export.pdf.TopBottomWrap.Region;
import org.docplum.docx.internal.export.pdf.RowBreak.Target;
import org.docplum.docx.internal.export.pdf.RowGroups.Group;
import org.docplum.docx.internal.layout.floating.AnchorPosition;
import org.docplum.docx.internal.layout.floating.TextWrap;
import org.docplum.docx.internal.layout.pagination.PageIndex;
import org.docplum.docx.internal.layout.table.CellArea;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.BookmarkNames;
import org.docplum.docx.internal.model.Model.Border;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.Document;
import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Edge;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.Model.NoteDividers;
import org.docplum.docx.internal.model.Model.NoteRule;
import org.docplum.docx.internal.model.Model.Picture;
import org.docplum.docx.internal.model.Model.Point;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.PageUnits;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.drawing.FixedPictureLine;
import org.docplum.docx.internal.model.drawing.TextBox;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.Columns;
import org.docplum.docx.internal.model.section.Section;
import org.docplum.docx.internal.model.table.Cell;
import org.docplum.docx.internal.model.text.ParagraphStyle.ParagraphBorders;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.typography.font.FontIndex;
import org.docplum.docx.internal.typography.shaping.HarfBuzz;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.docplum.docx.internal.export.pdf.BodyIndex.hasMarginWrap;
import static org.docplum.docx.internal.export.pdf.BodyIndex.marginPicture;
import static org.docplum.docx.internal.export.pdf.PdfLayout.stack;
import static org.docplum.docx.internal.layout.floating.AnchorPosition.followsText;
import static org.docplum.docx.internal.layout.floating.TextWrap.tableZone;
import static org.docplum.docx.internal.layout.paragraph.ParagraphSpacing.after;
import static org.docplum.docx.internal.layout.paragraph.ParagraphSpacing.before;
import static org.docplum.docx.internal.layout.paragraph.ParagraphSpacing.joins;
import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

public final class PdfFlow {
    private final PdfFonts fonts;
    private final PdfLines text;
    private final PdfTables tables;
    final TextBoxPlan.Layout textBoxes;
    private final List<Page> pages = new ArrayList<>();
    private final Set<String> warnings = new LinkedHashSet<>();
    private PageIndex pageIndex;
    private final PageFields fields;
    private final ParagraphPlan.Initial initial = new ParagraphPlan.Initial();
    private final BookmarkNames names;
    private Page page;
    private FixedWrapPlan.Replay replay = FixedWrapPlan.Replay.NONE;
    private int nextNumber = 1;
    private boolean justifyPages;
    private float lastNoteAfter;
    private final Map<Paragraph, FootnoteLine.Spacing> noteSpacing;
    private final SectionPlan.Notes placedNotes = new SectionPlan.Notes();

    private PdfFlow(PdfFonts fonts, BookmarkNames names, boolean interactiveForms, PageFields fields, List<Note> notes) {
        this.fonts = fonts;
        this.names = names;
        this.fields = fields;
        noteSpacing = FootnoteLine.Spacing.of(notes);
        text = new PdfLines(fonts, interactiveForms, fields);
        tables = new PdfTables(this, text, fields.inputs);
        textBoxes = new TextBoxPlan.Layout(this, fonts, text);
    }

    public static DocxDocument.PdfResult write(Document model, OutputStream output, List<FontIndex.Source> paths,
                                               DocxDocument.MissingSymbol missingSymbol, boolean interactiveForms) throws IOException {
        try (var document = new PDDocument(); var fonts = new PdfFonts(document, model.fontFallbacks(), model.pairedFonts(), model.unicode())) {
            var info = document.getDocumentInformation();
            info.setProducer("DocPlum Docx 1.0");
            if (!model.author().isBlank()) info.setAuthor(model.author());
            fonts.load(paths);
            var layout = paginated(model, fonts, interactiveForms);
            var charts = new PdfChart.Layout(fonts.text, layout.warnings);
            var resources = new PdfCanvas.Resources(document, fonts, paths, layout.names, missingSymbol, layout.warnings);
            for (var page : layout.pages) page.draw(resources, page.resolve(charts));
            resources.resolveLinks();
            fonts.finish();
            if (fonts.usedShapingFallback() && HarfBuzz.bridgePresent()) {
                layout.warnings.add(HarfBuzz.warning().isEmpty()
                        ? "部分文字未能使用 HarfBuzz，已回退到 JDK 塑形，地区字形可能不同" : HarfBuzz.warning());
            }
            document.save(output);
            return new DocxDocument.PdfResult(layout.pages.size(), List.copyOf(layout.warnings));
        }
    }

    private static PdfFlow paginated(Document model, PdfFonts fonts, boolean interactiveForms) throws IOException {
        var fields = new PageFields(model.marginHeadings());
        var layout = new PdfFlow(fonts, model.bookmarks(), interactiveForms, fields, model.notes());
        var acceptedSections = new HashMap<Integer, SectionPlan<Page>>();
        while (true) {
            layout.paginate(model, acceptedSections);
            var accepted = new PageFields.Accepted(fonts.text, layout.textBoxes);
            for (var page : layout.pages) page.collect(accepted);
            if (!fields.inputs.advance(accepted, layout.warnings)) {
                layout.initial.clear();
                return layout;
            }
        }
    }

    private SectionPlan.Boundary boundary() {
        return new SectionPlan.Boundary(pages.size(), page != null && page.oddSide, nextNumber, lastNoteAfter);
    }

    // 同页前文可能已分片或带注。每次试排按共页节组整组撤销和接纳，保留全部动态域依赖。
    private SectionPlan<Page> layoutGroup(Document model, int from, int limit) throws IOException {
        var draft = compose(model, from, limit);
        if (draft.pages().stream().noneMatch(p -> p.fixed.conflict())) return draft;
        var affected = new HashMap<Integer, FixedWrapPlan>();
        for (var p : draft.pages()) if (p.fixed.conflict()) affected.put(p.physical, p.fixed);
        withdraw(draft);
        try {
            replay = new FixedWrapPlan.Replay(affected);
            while (replay.active()) {
                var revised = compose(model, from, limit);
                var decision = replay.review(revised.start().physical() + 1, revised.pages().stream().map(p -> p.fixed).toList());
                if (decision.accept()) return revised.dependingOn(draft);
                withdraw(revised);
                draft = draft.dependingOn(revised);
                replay = decision.retry();
            }
        } finally {
            replay = FixedWrapPlan.Replay.NONE;
        }
        restore(draft);
        return draft;
    }

    private void withdraw(SectionPlan<Page> plan) {
        var start = plan.start();
        pages.subList(start.physical(), pages.size()).clear();
        page = pages.isEmpty() ? null : Lists.last(pages);
        nextNumber = start.nextNumber();
        lastNoteAfter = start.noteAfter();
        placedNotes.withdraw(plan.notes());
    }

    private SectionPlan<Page> compose(Document model, int from, int limit) throws IOException {
        var start = boundary();
        var parts = new ArrayList<PageIndex.Part>();
        warnings.clear();
        var entry = Entry.NEW_PAGE;
        var axes = BodyAxes.forGroup(model, from, limit);
        int lastObstacle = BodyIndex.lastRowObstacle(model.sections(), from, limit);
        for (int i = from; i < limit; i++) {
            boolean last = i == model.sections().size() - 1;
            Section next = last ? null : model.sections().get(i + 1);
            var nextAxes = i + 1 < limit ? axes.next(next) : BodyAxes.HORIZONTAL;
            int before = pages.size();
            Section current = model.sections().get(i);
            int[] locations = current.chapter() != null || !model.marginHeadings().isEmpty()
                    ? new int[current.body().size()] : null;
            entry = new SectionFlow(axes.layout(current), nextAxes.layout(next), locations, entry, axes,
                    i < lastObstacle).run();
            axes = nextAxes;
            if (!current.endBookmarks().isEmpty()) {
                page.sectionEnds.add(new SectionEnd(current.endBookmarks(), page.columnLeft(), page.y, page.content.size()));
            }
            parts.add(new PageIndex.Part(current, before, pages.size(), locations));
        }
        return new SectionPlan<>(start, boundary(), List.copyOf(pages.subList(start.physical(), pages.size())),
                List.copyOf(parts), placedNotes.finish(), List.copyOf(warnings), fields.inputs.dependencies());
    }

    private void restore(SectionPlan<Page> plan) {
        pages.addAll(plan.pages());
        page = Lists.last(pages);
        nextNumber = plan.end().nextNumber();
        lastNoteAfter = plan.end().noteAfter();
        placedNotes.restore(plan.notes());
    }

    private void paginate(Document model, Map<Integer, SectionPlan<Page>> plans)
            throws IOException {
        justifyPages = model.sections().stream().anyMatch(s -> s.vertical().equals("both"));
        if (!plans.isEmpty()) {
            pages.clear();
            page = null;
            nextNumber = 1;
            lastNoteAfter = 0;
            placedNotes.clear();
            pageIndex = null;
        }

        var parts = new ArrayList<PageIndex.Part>();
        var notices = new LinkedHashSet<>(model.warnings());
        boolean sameNotes = true;
        for (int from = 0, end; from < model.sections().size(); from = end) {
            end = SectionPlan.limit(model.sections(), from);
            var prior = plans.get(from);
            SectionPlan<Page> plan;
            if (prior != null && sameNotes && prior.usable(boundary(), fields.inputs)) {
                plan = prior;
                restore(plan);
            } else {
                plan = layoutGroup(model, from, end);
                if (prior != null && !prior.notes().equals(plan.notes())) sameNotes = false;
                plans.put(from, plan);
            }
            parts.addAll(plan.parts());
            notices.addAll(plan.warnings());
        }
        warnings.clear();
        warnings.addAll(notices);
        // 书签、页码前缀和页眉标题依赖全篇。复用行框也须重建索引，不能沿用旧页的域值。
        pageIndex = new PageIndex(model, pages.stream().map(Page::sheet).toList(), parts);
    }

    List<Band> bands(List<Block> blocks, float width, float height) throws IOException {
        return bands(blocks, width, height, text, null, null, 0);
    }

    CellWrap.Content cellBands(CellArea area, float height, float originalHeight) throws IOException {
        var layout = text.forCell(area.cell());
        return CellWrap.layout(area, tables, layout, (blocks, wrap) ->
                bands(blocks, area.contentWidth(), height, layout, wrap, area, originalHeight));
    }

    List<Band> boxBands(TextBox box, float width, float height, List<PageFields.Use> uses) throws IOException {
        var layout = text.forWriting(box.writing());
        var blocks = fields.boxText(box.blocks(), layout, uses);
        return bands(blocks, width, height, layout, null, null, 0);
    }

    private List<Band> bands(List<Block> blocks, float width, float height, PdfLines layout, Band.Target target,
                             CellArea area, float originalHeight) throws IOException {
        var wrap = target instanceof CellWrap w ? w : null;
        var index = target instanceof BodyIndex body ? body : null;
        var note = target instanceof FootnoteLine.Builder builder ? builder : null;
        var cell = area == null ? null : area.cell();
        var result = new ArrayList<Band>();
        if (wrap != null) wrap.prepare(result, blocks, height, originalHeight);
        int inlineUntil = 0;
        for (int i = 0; i < blocks.size(); i++) {
            var block = blocks.get(i);
            var range = index == null ? null : index.range(i);
            var owner = range == null ? blocks : range.blocks();
            int local = range == null ? i : i - range.start();
            if (target != null) target.startBlock(i, result.size());
            var positioned = i < inlineUntil ? null : block.positionedFrame();
            if (positioned != null) {
                int end = i + positioned.end(owner, local) - local;
                var group = blocks.subList(i, end);
                var band = paragraphFrame(group, width, height, index != null);
                var frame = (FramedParagraphs) band.box().painter();
                if (index != null && !positioned.exact() && frame.body().height() > height + .01f
                        && group.stream().anyMatch(Table.class::isInstance)) {
                    // 自动高图文框不能把整张表画到纸外。让表格及同框题注回到逐行分页。
                    warnings.add("图文框内的表格超过一页，按正文跨页排版");
                    inlineUntil = end;
                } else {
                    if (index != null) {
                        index.record(i, band, 1);
                        if (!band.pageBefore() && positioned.wrap() != null) {
                            float reach = !positioned.followsText() ? height
                                    : positioned.wrap().top() - positioned.y().offset();
                            index.lookBack(i, result, reach, frame, false);
                        }
                    }
                    result.add(band);
                    if (note != null) note.fixed(List.of(band));
                    i = end - 1;
                    continue;
                }
            }
            boolean floating = i >= inlineUntil && block instanceof Paragraph p && p.style().floatingFrame();
            if (note != null && !floating && block instanceof Paragraph p) {
                result.addAll(note.paragraph(noteSource(p, blocks, i, height, page.section.legacy()), width));
                continue;
            }
            List<Band> lines;
            if (block instanceof Paragraph p) {
                float before = before(p, owner, local), after = after(p, owner, local);
                var fitted = fit(layout.select(p), width, height);
                if (index != null && !floating) {
                    var plan = finish(index, initial.lines(layout, i, fitted, height, index.imageMargin,
                            before, after, width));
                    index.record(plan);
                    lines = plan.bands();
                    if (p.sideWrap() && !Lists.first(lines).pageBefore()) index.lookBack(i, p, result);
                } else {
                    var bands = wrap == null ? layout.layout(fitted, width, height, before, after, cell != null)
                            : wrap.paragraph(i, fitted, height, before, after, i + 1 == blocks.size());
                    bands = bordered(p, bands, owner, local, width, wrap == null ? List.of() : wrap.zones(),
                            cell, wrap != null && wrap.continued(i));
                    lines = cell != null && wrap == null && !floating
                            ? CellGraphics.fixedLine(cell, fitted, bands) : bands;
                }
            } else {
                var t = (Table) block;
                if (wrap != null && t.position() != null) {
                    lines = wrap.positioned(t, height, originalHeight, i);
                } else if (area != null) {
                    lines = tables.nested(t, area, height, originalHeight, result, i + 1 == blocks.size(), wrap);
                } else {
                    // Word 按节内最窄栏确定表格的可用宽度，包括尚未跨栏的百分比表格。
                    float available = index == null ? width : index.tableWidth;
                    var grid = tables.widths.grid(t, available, height, index == null ? null : index.singleColumn);
                    if (index != null) index.grids[i] = grid;
                    lines = tables.layout(t, available, height, 0, index == null ? null : index.rowExtents,
                            grid, originalHeight, 0);
                }
                if (index != null && t.position() != null && !lines.isEmpty()) {
                    index.registerTable(i, t, lines, result, replay.moved(t));
                }
            }
            int start = result.size();
            if (block instanceof Paragraph p && floating) {
                var frame = stack(lines).offset(0, p.style().frame().y().offset());
                result.add(new Band(frame.resized(0, 0), 0, 0, false, false, true, null));
            } else result.addAll(lines);
            if (cell != null && block instanceof Paragraph p && (wrap == null || !wrap.continued(i))) {
                fields.markHeading(p, result, start);
            }
            if (note != null) note.fixed(result.subList(start, result.size()));
            if (index != null && (floating || block instanceof Table) && result.size() > start) {
                index.record(i, result.get(Band.firstContent(result, start)), result.size() - start);
            }
            if (wrap != null) wrap.advance(result, start);
        }
        if (wrap != null) wrap.finish(result);
        return result;
    }

    private Band paragraphFrame(List<Block> group, float available, float height, boolean inBody) throws IOException {
        var first = Lists.first(group);
        var frame = first instanceof Paragraph p ? p.style().frame() : first.positionedFrame();
        float width = frame.width();
        if (width <= 0) {
            if (first instanceof Table t) width = t.frameWidth(tables.widths.width(t, available, height));
            else if (group.size() == 1)
                width = text.frameWidth((Paragraph) first, available, height);
            width = width > 0 ? Math.min(width, available) : available;
        }
        var rows = new ArrayList<Band>();
        float left = 0, right = 0;
        for (int j = 0; j < group.size(); j++) {
            if (group.get(j) instanceof Table t) {
                rows.addAll(tables.layout(t, width, height, 0));
                right = Math.max(right, t.frameOverhang());
                continue;
            }
            var p = (Paragraph) group.get(j);
            var borders = p.style().borders();
            float inset = p.style().frameInset();
            left = Math.max(left, inset + borders.left().extent() - p.style().frameLeft());
            right = Math.max(right, inset + borders.right().extent() - p.style().right());
            boolean last = j + 1 == group.size();
            var lines = text.layout(fit(text.select(p), width, height), width, height,
                    j == 0 && frame.page() ? 0 : before(p, group, j), last ? 0 : after(p, group, j), false);
            rows.addAll(bordered(p, lines, group, j, width));
            if (last && frame.height() > 0 && !lines.isEmpty() && !borders.equals(ParagraphBorders.NONE)) {
                float extra = frame.height() - stack(rows).height();
                if (extra > 0) {
                    // 只加长末行的侧边和下框，保持原有文字基线和段间距。
                    var row = Lists.last(lines);
                    var box = row.box();
                    var taller = row.withBox(box.resized(box.height() + extra, 0));
                    var extended = new ArrayList<>(lines);
                    extended.set(extended.size() - 1, taller);
                    rows.set(rows.size() - 1, Lists.last(bordered(p, extended, group, j, width)));
                }
            }
        }
        var body = stack(rows);
        boolean legacy = first instanceof Table t ? t.legacy() : !((Paragraph) first).style().punctuation().modern();
        var painter = new FramedParagraphs(first, frame, width, body, left, right, legacy ? 72 : 18);
        boolean pageBefore = first instanceof Paragraph p ? p.style().pageBefore() : ((Table) first).pageBefore(0);
        boolean keepNext = Lists.last(group) instanceof Paragraph p && p.style().keepNext();
        return new Band(body.decorated(0, painter, 0), 0, 0, pageBefore, Break.LINE,
                keepNext, null, null, null, inBody ? painter.fitHeight() : 0);
    }

    private Paragraph fit(Paragraph p, float width, float height) throws IOException {
        List<Inline> items = null;
        for (int i = 0; i < p.inlines().size(); i++) {
            if (!(p.inlines().get(i) instanceof DrawingRun run)) continue;
            var fitted = textBoxes.fit(run.drawing(), width, height);
            if (fitted == run.drawing()) continue;
            if (items == null) items = new ArrayList<>(p.inlines());
            items.set(i, new DrawingRun(fitted, run.style()));
        }
        return items == null ? p : p.withInlines(List.copyOf(items));
    }

    private static List<Band> bordered(Paragraph p, List<Band> lines, List<Block> blocks, int index, float width) {
        return bordered(p, lines, blocks, index, width, List.of());
    }

    private static List<Band> bordered(Paragraph p, List<Band> lines, List<Block> blocks, int index,
                                       float width, List<TextWrap.Exclusion> obstacles) {
        return bordered(p, lines, blocks, index, width, obstacles, null);
    }

    private static List<Band> bordered(Paragraph p, List<Band> lines, List<Block> blocks, int index,
                                       float width, List<TextWrap.Exclusion> obstacles, Cell cell) {
        return bordered(p, lines, blocks, index, width, obstacles, cell, false);
    }

    private static List<Band> bordered(Paragraph p, List<Band> lines, List<Block> blocks, int index,
                                       float width, List<TextWrap.Exclusion> obstacles, Cell cell, boolean continued) {
        var style = p.style();
        var borders = style.borders();
        // 绕排时相邻两段的实际边缘可能不同，不能跨过浮图填充整栏段间距。
        if (borders.equals(ParagraphBorders.NONE) && (style.shading().isEmpty() || !obstacles.isEmpty())) return lines;
        boolean previous = joins(blocks, index);
        boolean next = joins(blocks, index + 1);
        if (!previous && !next && borders.equals(ParagraphBorders.NONE)) return lines;
        float left = style.frameLeft() - borders.left().extent() - style.frameInset();
        float right = width - style.right() + borders.right().extent() + style.frameInset();
        // 只截去完全越过格界的段落侧线，仍保留悬挂文字、图片和部分位于格内的线。
        if (cell != null && !cell.writing().vertical()) {
            var l = borders.left();
            var r = borders.right();
            if (l.edge().width() > 0 && left + l.edge().width() < -cell.leftInset()) {
                left = -cell.leftInset();
                l = Border.NONE;
            }
            if (r.edge().width() > 0 && right - r.edge().width() > width + cell.rightInset()) {
                right = width + cell.rightInset();
                r = Border.NONE;
            }
            if (l != borders.left() || r != borders.right()) {
                borders = new ParagraphBorders(borders.top(), r, borders.bottom(), l, borders.between());
            }
        }
        // 同框时取上一段的线型和线下留白，本段设置的间隙在线上方。分页处只保留线下留白。
        var separator = previous ? ((Paragraph) blocks.get(index - 1)).style().borders().between() : Border.NONE;
        var joined = previous ? new Border(separator.edge(), separator.space() + borders.between().space(),
                separator.shadow()) : borders.top();
        var result = new ArrayList<Band>(lines.size());
        int first = continued ? -1 : Band.firstContent(lines, 0);
        if (first > 0) result.addAll(lines.subList(0, first));
        for (int i = Math.max(0, first); i < lines.size(); i++) {
            var band = lines.get(i);
            var top = i > first ? Border.NONE : joined;
            var bottom = i == lines.size() - 1 && !next ? borders.bottom() : Border.NONE;
            float above = i == first && previous ? band.before() : 0;
            float below = i == lines.size() - 1 && next ? band.after() : 0;
            // 页首的段间线只有下方留白。未声明段间线时，连续段落跨页不重画首段的上框。
            boolean joint = i == first && previous && top.extent() > 0;
            // 无底纹、无横框时才延伸到段距外沿。有底纹的竖框止于色块，同框段间由 above、below 衔接。
            boolean extend = style.shading().isEmpty();
            float startGap = extend && i == first && !previous && top.extent() == 0 ? band.before() : 0;
            float endGap = extend && i == lines.size() - 1 && !next && bottom.extent() == 0 ? band.after() : 0;
            var box = frame(band.box(), style, borders, left, right, top, bottom, above, below, joint, startGap, endGap);
            var start = joint ? frame(band.box(), style, borders, left, right, separator, bottom,
                    0, below, false, 0, endGap) : null;
            // 新版显式换栏、换页时，下框随末行进入目标栏。旧版和正常折行仍提前为下框留位。
            boolean reserveBottom = i + 1 < lines.size() && !(band.pageAfter() && style.punctuation().modern());
            float reserve = next ? borders.between().paragraphHeight()
                    : reserveBottom ? borders.bottom().paragraphHeight() : 0;
            result.add(new Band(box, band.before(), band.after(), band.pageBefore(), band.advance(),
                    band.keepNext(), band.repeat(), null, start == null ? null : space -> new Start(start, null, reserve, null), reserve,
                    band.cellSpace().framed(bottom.paragraphHeight()), band.lineEnd()));
        }
        return result;
    }

    private static void horizontal(PdfCanvas canvas, float left, float right, float y, Edge edge,
                                   ParagraphBorders borders) throws IOException {
        // 段落的独立凹刻/浮雕线向左右各延伸 6 个 300 dpi 设备点，与标称线宽无关。
        if (PdfBorders.relief(edge)) {
            left = PageUnits.nearestDot(left) - (borders.left().extent() > 0 ? 0 : 1.44f);
            right = PageUnits.nearestDot(right) + (borders.right().extent() > 0 ? 0 : 1.44f);
        }
        canvas.border(left, y, right, y, edge);
    }

    private static Box frame(Box content, ParagraphStyle style, ParagraphBorders borders, float left, float right,
                             Border top, Border bottom, float above, float below, boolean joint, float startGap, float endGap) {
        // 段落上框与段间线的阴影在横线前留出一条线宽，下框在横线后留出。
        float height = top.paragraphHeight() + content.height() + bottom.paragraphHeight();
        return content.framed(height, top.paragraphHeight(), text -> (canvas, x, y) -> {
            float l = x + left, r = x + right;
            float t = y + top.shadowWidth() + top.edge().width() / 2;
            float b = y + height - bottom.shadowWidth() - bottom.edge().width() / 2;
            float a = l + borders.left().edge().width() / 2, z = r - borders.right().edge().width() / 2;
            // 段间线跟随上一段的段后距。下一段只补足两段间距的差额，不能把线也向下推。
            float extra = Math.min(above, canvas.before);
            float rule = joint ? t + borders.between().space() - extra : t;
            // 底纹覆盖整段，包括悬挂编号、边框内距和相邻同框段落间的留白。
            // 前段已经画了段后距，实际段前距仅补差额，换栏时不要涂到栏顶以上。
            if (!style.shading().isEmpty()) {
                float x1 = x + style.shadingLeft(), x2 = r - borders.right().edge().width();
                canvas.paragraphBackground(x1, y + top.paragraphHeight() - top.space() - extra, x2 - x1,
                        top.space() + extra, style.shading());
                canvas.paragraphBackground(x1, y + height - bottom.paragraphHeight(), x2 - x1,
                        bottom.space() + below, style.shading());
            }
            // 段落或首行相对的浮图从上框外缘定位，行内内容仍从框内的上留白之后开始。
            new Placed(text, 0, top.paragraphHeight(), canvas.before + top.paragraphHeight()).draw(canvas, x, y);
            horizontal(canvas, l, r, rule, top.edge(), borders);
            horizontal(canvas, l, r, b, bottom.edge(), borders);
            float first = joint ? y - above : t - Math.min(above + startGap, Math.max(0, canvas.before));
            float last = b + below + endGap;
            // 只有右框和下框向外绘制实心投影，左框开关决定下方投影的起点。
            float dx = borders.right().shadowWidth(), dy = bottom.shadowWidth();
            if (dx > 0) {
                float start = joint ? first : first + top.edge().width() / 2;
                canvas.fill(r, start, dx, last + bottom.edge().width() / 2 - start, "000000");
            }
            if (dy > 0) {
                float start = l + borders.left().shadowWidth();
                canvas.fill(start, y + height - dy, r + dx - start, dy, "000000");
            }
            canvas.border(a, first, a, last, borders.left().edge());
            canvas.border(z, first, z, last, borders.right().edge());
        });
    }

    private Band separator(NoteDividers dividers, float width, float height, boolean continued) throws IOException {
        var blocks = continued ? dividers.continued() : dividers.normal();
        var body = stack(bands(blocks, width, height));
        return new Band(body, 0, 0, false, false, true, null);
    }

    private FootnoteLine.Source noteSource(Paragraph p, List<Block> blocks, int block, float height, boolean legacy) {
        var spacing = noteSpacing.get(p);
        float before = spacing == null ? before(p, blocks, block) : spacing.before();
        float after = spacing == null ? after(p, blocks, block) : spacing.after();
        return (width, start, shaped) -> {
            var fitted = fit(text.select(p), width, height);
            var plan = ParagraphPlan.measure(text, block, fitted, height, 0, before, after,
                    ParagraphPlan.Space.column(width), start, false, shaped);
            var lines = bordered(p, plan.bands(), blocks, block, width, List.of(), null, plan.first() > p.leadingPages());
            // 旧版在首段下方容不下下一段时放宽段间同页，仍遵守段内的孤行控制。
            if (legacy && block == 0 && Lists.last(lines).keepNext()) {
                lines = new ArrayList<>(lines);
                var last = Lists.last(lines);
                lines.set(lines.size() - 1, new Band(last.box(), last.before(), last.after(), last.pageBefore(),
                        last.advance(), false, last.repeat(), last.splitter(), last.columnStart(), last.bottomReserve(), last.cellSpace(), last.lineEnd()));
            }
            return plan.withBands(lines);
        };
    }

    private List<FootnoteLine> footnoteLines(Note note, Paper paper, float width, float reserved) throws IOException {
        var builder = new FootnoteLine.Builder();
        bands(note.body(), width, Math.max(1, paper.textHeight() - reserved), text, builder, null, 0);
        return builder.finish(note.key());
    }

    private Box notice(NoteDividers dividers, float width, float height) throws IOException {
        return dividers.notice().isEmpty() ? Box.EMPTY
                : stack(bands(dividers.notice(), width, height));
    }

    private Footnotes footnotes(Box box, Paper paper) throws IOException {
        return footnotes(box.notes(), paper, Calls.LINE, List.of(), List.of());
    }

    private Footnotes footnotes(List<Note> notes, Paper paper, Calls calls,
                                List<FloatingPicture> pictures, List<Region> pending) throws IOException {
        if (notes.isEmpty()) return Footnotes.NONE;
        var rows = new ArrayList<FootnoteLine>();
        var keys = new LinkedHashSet<String>();
        var first = Lists.first(notes);
        var dividers = first.dividers();
        var area = page.foot.format();
        if (area == null) {
            var bounds = page.noteBounds(paper);
            if (!page.section.legacy() && page.columns.count() > 1 && first.columns() != 1) {
                bounds = bounds.beside(page.start, page.exclusions.placed(), page.obstacles)
                        .beside(page.start, pictures, pending);
            }
            float width = bounds.width();
            var columns = FootnoteColumns.of(page.columns, page.columnPaper, bounds, first.columns(), page.section.legacy());
            area = new PageFootnotes.Format(separator(dividers, width, paper.textHeight(), false),
                    notice(dividers, width, paper.textHeight()), bounds, columns, first.beneathText());
        }
        int lastNote = 0;
        for (var note : notes) {
            if (placedNotes.contains(note.key()) || !keys.add(note.key())) continue;
            var lines = footnoteLines(note, paper, area.rowWidth(), area.overhead());
            if (!lines.isEmpty()) {
                lastNote = rows.size();
                rows.addAll(lines);
            }
        }
        return page.foot.plan(rows, dividers, area, lastNote, calls, lastNoteAfter);
    }

    private static TextStyle plainNoteRule(List<Block> blocks, boolean continuation) {
        if (blocks.size() == 1 && Lists.first(blocks) instanceof Paragraph p
                && p.style().borders().equals(ParagraphBorders.NONE) && p.style().shading().isEmpty()
                && p.marker().isEmpty() && p.inlines().size() == 1 && Lists.first(p.inlines()) instanceof NoteRule rule
                && rule.continued() == continuation) {
            return rule.style();
        }
        return null;
    }

    private Placement addNotes(Section section, Footnotes plan) throws IOException {
        return addNotes(section, plan, false);
    }

    private Placement addNotes(Section section, Footnotes plan, boolean carry) throws IOException {
        Placement placement = Placement.CURRENT;
        while (plan != Footnotes.NONE) {
            // 图上已接纳的片段只移动本次注体，下一栏按自己的宽度和注区重新试切。
            var trial = carry ? null : page.foot.trial(plan, page.noteRoom(plan), page.content.isEmpty());
            carry = false;
            if (trial != null) {
                lastNoteAfter = page.foot.commit(trial);
                if (trial.remainder() == null) break;
                plan = trial.remainder();
                // 新版的脚注分栏已满，正文仍可占用余栏。真正换页时再排续注。
                if (trial.format().columns() != null && page.bodyLimit() > page.columnTop() + .01f) break;
            }
            // 旧版脚注和正文共用同一列序。无论接纳了几行，下一可用区都先取同页余栏。
            boolean sameSheet = page.columnFootnotes() && page.hasNextColumn();
            if (sameSheet) page.advanceColumn();
            else page.finishColumns();
            plan = continuationArea(section, plan, trial != null, sameSheet);
            placement = sameSheet ? placement.acrossColumn() : Placement.NEXT_PAGE;
        }
        return placement;
    }

    private void continueNotes(Section section) throws IOException {
        addNotes(section, continuationArea(section, page.foot.remainder(), true, false));
    }

    private Footnotes continuationArea(Section section, Footnotes plan, boolean split, boolean sameSheet) throws IOException {
        // 兼容模式 15 的内置脚注线在续页仍为短线。保留文档单独指定的续注文字和线条样式。
        var rules = plan.dividers();
        var normal = plainNoteRule(rules.normal(), false);
        boolean continued = section.legacy() || split
                && (normal == null || !normal.equals(plainNoteRule(rules.continued(), true)));
        var area = plan.format();
        var divider = separator(rules, area.width(), section.paper().textHeight(), continued);
        var first = Lists.first(plan.rows()).band();
        float minimum = divider.box().height() + first.before() + first.box().height()
                + first.after() + area.notice().height();
        if (!sameSheet) newPage(section, page.axes, false, area.width(), null, minimum);
        var bounds = page.noteBounds(page.paper);
        var notice = area.notice();
        if (area.width() != bounds.width()) {
            divider = separator(rules, bounds.width(), page.paper.textHeight(), continued);
            notice = notice(rules, bounds.width(), page.paper.textHeight());
        }
        var columns = area.columns() == null ? null : area.columns().continued(page.columnPaper, bounds);
        return plan.atWidth(new PageFootnotes.Format(divider, notice, bounds, columns, area.beneathText()), lastNoteAfter);
    }

    // Word 先试排到脚注引用，再回退到能放下分隔线的最后一行。
    // 只在页尾进入分隔线区域时向前试排，避免把本来已越页的引用也计入本页。
    private static boolean reachesNote(BodyIndex body, List<Band> lines, int index, float room) {
        for (int i = index; i < lines.size(); i++) {
            var band = lines.get(i);
            if (i > index) {
                if (band.pageBefore()) return false;
                room -= body.gapAfter(lines, i, lines.get(i - 1).after());
            }
            if (band.pageAfter() || band.fitHeight() > room + .01f) return false;
            if (!band.box().notes().isEmpty()) return true;
            room -= band.box().height();
        }
        return false;
    }

    // 续行先确定目标栏的全部约束，再决定是否重排。首段的自身锚点仍由 reflow 在段距已知后定位。
    private ParagraphPlan.Space continuation(float width) {
        if (!page.hasSides() && page.marginZones.isEmpty()) return ParagraphPlan.Space.column(width);
        var zones = page.window().textZones(page.column, page.y, true);
        return new ParagraphPlan.Space(width, zones, page.y, 0, page.bodyLimit());
    }

    private static ParagraphPlan finish(BodyIndex index, ParagraphPlan plan) {
        int block = plan.block();
        var p = (Paragraph) index.blocks.get(block);
        var range = index.range(block);
        var bands = bordered(p, plan.bands(), range.blocks(), block - range.start(), plan.space().width(),
                plan.space().obstacles(), null, plan.first() > p.leadingPages());
        if (range.start() == block && range.bookmark() != null && plan.first() == 0 && Lists.first(bands).pageBefore()) {
            bands = new ArrayList<>(bands);
            bands.set(0, Lists.first(bands).noteStart());
        }
        return plan.withBands(bands);
    }

    private ParagraphPlan resume(BodyIndex index, ParagraphPlan.Binding row, ParagraphPlan.Space target,
                                 float height) throws IOException {
        return resume(index, row, target, height, false);
    }

    // 已消费的段首不再用新栏宽重演。每次从原字簇或控制符开始，段落锚点与文字一同续排。
    private ParagraphPlan resume(BodyIndex index, ParagraphPlan.Binding row, ParagraphPlan.Space target,
                                 float height, boolean moveWord) throws IOException {
        int block = row.block();
        var p = (Paragraph) index.blocks.get(block);
        var source = row.needsMeasure(target.width(), height) ? fit(page.bodyText.select(p), target.width(), height) : row.paragraph();
        var range = index.range(block);
        int local = block - range.start();
        return finish(index, ParagraphPlan.measure(page.bodyText, block, source, height, index.imageMargin,
                before(p, range.blocks(), local), after(p, range.blocks(), local), target, row.cursor(), moveWord, row.shaped()));
    }

    // 旧版把越过纸底的图片向上收回时，只有剩余宽度仍可排下前文及锚点首行才允许提前落图。
    // 提前画出后不能再把图移到下一页，窄缝可能把题目推到答题框的下一页。
    private void addFixedPictures(BodyIndex index, int block, Paragraph p, float origin, float width,
                                  List<FloatingPicture> pictures, List<TextWrap.Exclusion> zones) {
        float column = page.columnLeft();
        for (var item : p.inlines()) {
            if (!(item instanceof DrawingRun run) || !index.previewable(run.drawing())) continue;
            var pic = page.sidePlacement(page.window(), page.paper, page.column, width, page.bodyLimit())
                    .position(block, run.drawing(), origin, origin, p.style(), 0);
            pictures.add(pic);
            zones.add(pic.inColumn(column));
        }
    }

    private record FixedPreview(List<FloatingPicture> pictures, List<TextWrap.Exclusion> zones, Paragraph deferred) {}

    // 多个锚点可共同影响同一行。表底回排也只生成候选，未接纳时不写入分页状态。
    private FixedPreview fixedAhead(BodyIndex index, int block, Paragraph p, float first, float width, float height,
                                    float affectedTop) throws IOException {
        // 前段被通栏表推至表底时，查交集须从该行起算，锚点试排仍从其所在段开始。
        boolean fixedColumn = affectedTop < first;
        if (page.deferredPicture != null) return null;
        var candidate = index.ahead.get(block);
        boolean own = p.sideWrap() && index.pending(block);
        if (fixedColumn && own && !index.fixedPictures(p)) return null;
        if ((!fixedColumn || !own) && (candidate == null || !candidate.fixed() || !index.pending(candidate.block())))
            return null;
        var pictures = new ArrayList<FloatingPicture>();
        var zones = new ArrayList<TextWrap.Exclusion>();
        Paragraph deferred = null;
        if (own) {
            addFixedPictures(index, block, p, first, width, pictures, zones);
            if (fixedColumn && !anchorFits(index.blocks, block, block, first, width, height, zones)) return null;
        }
        float origin = first;
        for (var later = candidate; later != null && later.fixed(); later = index.ahead.get(later.block())) {
            origin += later.distance();
            int anchor = later.block();
            if (origin >= page.bodyLimit() || !index.pending(anchor)) break;
            if (later.throughNote() != null && !page.foot.reservedThrough(later.throughNote())) break;
            // 先按已接纳的图片试排到引用行。引用本来就在下栏时，不能把其图片留在本栏。
            if (page.hasNextColumn() && !anchorFits(index.blocks, block, anchor, first, width, height, zones)) break;
            int start = pictures.size();
            var next = fit((Paragraph) index.blocks.get(anchor), width, height);
            addFixedPictures(index, anchor, next, origin, width, pictures, zones);
            if (pictures.size() == start) break;
            // 后面没有其他图片，且这组图片不与前文相交时，留到锚点所在段再排。
            if (start == 0 && !index.ahead.containsKey(anchor)) {
                float predicted = origin;
                if (zones.stream().noneMatch(z -> z.top() < predicted - .01f && !z.passed(affectedTop))) {
                    zones.clear();
                    pictures.clear();
                    break;
                }
            }
            // 新图片可将引用挤至同页后栏，同时保留预排时的栏原点。
            if (anchorFits(index.blocks, block, anchor, first, width, height, zones, pictures, null)) continue;
            while (anchor > block + 1 && ((Paragraph) index.blocks.get(anchor - 1)).style().keepNext()) anchor--;
            // 封面整页框前的空段没有可被遮住的正文。让框在锚点处按原页边距定位，
            // 否则先把空段赶到框下，再把框赶到带有不同页眉的第二页。
            if (start != 0 || page.used() || !next.anchorsOnly()
                    || !index.blocks.subList(block, anchor).stream().allMatch(b ->
                    b instanceof Paragraph blank && blank.inlines().isEmpty() && blank.anchorsOnly())) {
                deferred = (Paragraph) index.blocks.get(anchor);
            }
            while (!pictures.isEmpty() && Lists.last(pictures).block() >= anchor) {
                Lists.removeLast(pictures);
                Lists.removeLast(zones);
            }
            break;
        }
        return new FixedPreview(pictures, zones, deferred);
    }

    private boolean anchorFits(List<Block> blocks, int from, int anchor, float y, float width, float height,
                               List<TextWrap.Exclusion> zones) throws IOException {
        return anchorFits(blocks, from, anchor, y, width, height, zones, List.of(), null);
    }

    // 固定图加入前只查引用原来能否落在本栏。加入后若跨栏，沿源断点续排，
    // 并以新栏重新投影图框。整页仍放不下才撤销这组图的预留。
    private boolean anchorFits(List<Block> blocks, int from, int anchor, float y, float width, float height,
                               List<TextWrap.Exclusion> zones, List<FloatingPicture> fixed,
                               FramedParagraphs.Area frame) throws IOException {
        int col = page.column;
        Window trial = null;
        float gap = 0;
        // 图文框自身不占正文行高，试排到它的前一段为止。图形还需放下引用行。
        int last = frame == null ? anchor : anchor - 1;
        for (int j = from; j <= last; j++) {
            if (!(blocks.get(j) instanceof Paragraph current)) return false;
            if (j != from) y += Math.max(gap, before(current, blocks, j));
            var cursor = ParagraphPlan.Cursor.START;
            while (true) {
                var p = fit(current, width, height);
                var space = new ParagraphPlan.Space(width, zones, y, 0, Float.POSITIVE_INFINITY);
                gap = after(p, blocks, j);
                var plan = ParagraphPlan.measure(page.bodyText, j, p, height, 0, 0, gap, space, cursor, false);
                int accepted = 0;
                for (var row : plan.bands()) {
                    y += row.before();
                    if (y + row.fitHeight() > page.bodyLimit(col) + .01f) break;
                    if (j == anchor && !row.keepNext() && plan.sides().reached(plan.first() + accepted)) return true;
                    y += row.box().height();
                    accepted++;
                }
                if (accepted == plan.bands().size()) break;
                if (fixed.isEmpty() && frame == null || ++col == page.columns.count()) return false;
                if (trial == null) {
                    trial = page.window().trial();
                    if (frame != null) trial.sides().commit(frame, page.column);
                    for (var at : fixed) trial.sides().commit(at, page.column);
                }
                cursor = plan.rows().get(accepted).start();
                y = page.columnArea.top(col);
                width = page.columns.width(page.columnPaper, col);
                zones = trial.sides().projected(col, y, page.marginZones, trial.obstacles(), List.of());
            }
        }
        return true;
    }

    // origin 是图形加入前锚段的起点。只有排除区实际回伸到本段，才需重排到锚点。
    private record LookBack(int from, int anchor, float first, ParagraphPlan.Edge edge,
                            float origin, float columnShift) {}

    private boolean previewWrap(BodyIndex index, LookBack span, float width, float height,
                                List<FloatingPicture> pictures, List<TextWrap.Exclusion> zones) throws IOException {
        var source = (Paragraph) index.blocks.get(span.anchor());
        if (span.origin() >= page.bodyLimit() || source == page.deferredPicture) return false;
        var next = fit(source, width, height);
        var trial = new ArrayList<>(pictures);
        var regions = new ArrayList<>(zones);
        float column = page.columnLeft();
        boolean reachesBack = false;
        for (var item : next.inlines()) {
            if (!(item instanceof DrawingRun run) || !index.previewable(run.drawing())) continue;
            var d = run.drawing();
            var pic = page.sidePlacement(page.window(), page.columnPaper, page.column, width, page.bodyLimit())
                    .preview(span.anchor(), d, span.origin(), next.style(), span.columnShift(), trial);
            if (pic.bottom() > page.bodyLimit() + .01f && (!index.legacy || pic.y() < page.y - .01f)) return false;
            var region = pic.inColumn(column);
            var edge = span.edge();
            reachesBack |= region.reachedBy(edge.end() + (index.legacy ? region.tail(edge.after()) : 0));
            trial.add(pic);
            regions.add(region);
        }
        if (!reachesBack) return false;
        // 版心能容下图框不代表还能容下被推开的锚段。栏内转栏可保留原图，
        // 需要换页时整组暂缓，不能在撤销环绕后又将同一张图画回原页。
        if (page.column + 1 == page.columns.count()
                && !anchorFits(index.blocks, span.from(), span.anchor(), span.first(), width, height, regions)) {
            page.deferredPicture = source;
            return false;
        }
        pictures.addAll(trial.subList(pictures.size(), trial.size()));
        zones.addAll(regions.subList(zones.size(), regions.size()));
        return true;
    }

    // 即使本行可复用，也可能有提前定位的图片。只有替换了源行才使同页链和拆组位置失效。
    private record WrapPlan(List<FloatingPicture> pictures, ParagraphPlan replacement, float prior,
                            SidePlacement.Origin paragraph) {}

    // 页首、栏首和段前距确定后，才能把页边距定位的图片与段落定位的图片放在同一坐标系中。
    // 只重排实际遇到环绕区的段落。锚点换页时重算，图形与文字都在落页后才写入页面。
    private WrapPlan reflow(BodyIndex index, int block, List<Band> lines, int start,
                            float width, float at, float prior, TextGap spacing, Keep keep) throws IOException {
        float height = page.paragraphHeight(index);
        float gap = spacing.before();
        var blocks = index.blocks;
        var p = fit(page.bodyText.select((Paragraph) blocks.get(block)), width, height);
        var lead = lines.get(start);
        var source = index.binding(lead);
        var active = new ArrayList<>(page.window().textZones(page.column, at, index.wrapsMargins(source)));
        var pictures = new ArrayList<FloatingPicture>();
        var paper = page.columnPaper;
        float column = page.columnLeft();
        // 避让应先于图形定位。先截断负偏移再整体下移，会把允许重叠的图形推得太低。
        var clean = AnchorLineSpace.of(lead, source).text();
        var intrinsic = AnchorLineSpace.of(clean, null);
        float verticalShift = page.clearance(page.window(), List.of(), intrinsic, keep,
                gap, page.column, at, prior, page.bodyLimit(), 0);
        float first = at + gap + verticalShift;
        boolean beginning = source.ordinal() == 0;
        var future = beginning ? index.ahead.get(block) : null;
        FramedParagraphs.Area aheadFrame = null;
        var preview = beginning && active.isEmpty() ? fixedAhead(index, block, p, first, width, height, first) : null;
        boolean anticipate = preview != null;
        if (anticipate) {
            pictures.addAll(preview.pictures());
            active.addAll(preview.zones());
            if (preview.deferred() != null) page.deferredPicture = preview.deferred();
        } else if (future != null && !future.fixed() && (future.frame() != null || index.pending(future.block())) && active.isEmpty()) {
            // 仅当锚点原本落在本栏时回排前文。图片仍使用未受自身影响的段落坐标。
            float origin = first + future.distance();
            if (origin < page.bodyLimit() && future.frame() != null) {
                // 文字锚被自己的环绕范围推开时，仍按回排前的坐标绘制，不能再次顺延框顶。
                if (future.frame().followsText()) {
                    if (page.upcoming != future.frame()) {
                        page.upcoming = future.frame();
                        page.frameOrigin = origin;
                    }
                    origin = page.frameOrigin;
                }
                if (page.deferred != future.frame()) {
                    aheadFrame = future.frame().area(paper, origin, page.oddSide);
                    active.add(aheadFrame.inColumn(column, width));
                }
            } else if (origin < page.bodyLimit()) {
                var edge = ParagraphPlan.Edge.of(lines, start, index.count(block), first);
                previewWrap(index, new LookBack(block, future.block(), first, edge, origin, 0), width, height, pictures, active);
            }
        }
        var positions = page.positions(clean.box(), gap, page.column, at, prior, page.bodyLimit(), p);
        // 本段的上下环绕图只推迟文字起点。用实际起点裁定可写宽度，否则已经越过
        // 的侧绕图会把首行挤到窄缝里，分页时再移到图下也无法还原这次断行。
        var pending = positions.regions();
        float textShift = pending.isEmpty() ? verticalShift : page.clearance(page.window(), pending, intrinsic,
                keep, gap, page.column, at, prior, page.bodyLimit(), 0);
        float before = before(p, blocks, block);
        boolean topWrap = at == page.start && !page.marginZones.isEmpty();
        float preceding = beginning ? spacing.clearance(before, prior, topWrap) : 0;
        var space = new ParagraphPlan.Space(width, active, at + gap + textShift, preceding, page.bodyLimit());
        if (future == null && !p.sideWrap() && source.shaped() != null && source.fits(space))
            return new WrapPlan(pictures, null, verticalShift, null);
        SidePlacement.Measure measure = target -> ParagraphPlan.measure(page.bodyText, block, p, height, index.imageMargin,
                before, after(p, blocks, block), target, source.cursor(), false, source.shaped());
        var own = SidePlacement.Projection.EMPTY;
        if (!anticipate && p.sideWrap()) {
            var placement = page.sidePlacement(page.window(), paper, page.column, width, page.bodyLimit());
            own = placement.project(index, source, p, lead, positions, at + Math.min(prior, gap) + verticalShift,
                    first, pictures, new SidePlacement.Trial(space, measure,
                            list -> page.rowNotes(paper, list, pending, page.bodyLimit())));
            pictures.addAll(own.pictures());
            space = own.space();
            active = new ArrayList<>(space.obstacles());
        }
        first = space.top();
        var plan = own.measured() == null ? measure.apply(space) : own.measured();
        var reflow = plan.bands();
        // 本段图形和文字避让后，下一段的文字锚才有确定的位置。若负偏移盖住本段，
        // 以避让后的坐标试排一次，两段仍能同页时固定该图，避免它随前文重复下移。
        int nextStart = start + index.count(block);
        if (beginning && index.singleColumn != null && future == null && p.sideWrap() && nextStart < lines.size()
                && block + 1 < index.range(block).end() && blocks.get(block + 1) instanceof Paragraph next
                && next.sideWrap() && index.pending(block + 1) && index.count(block + 1) > 0
                && !next.style().pageBefore() && !next.style().floatingFrame()
                && index.backReach(next) > 0
                && reflow.stream().allMatch(row -> row.advance() == Break.LINE && row.box().notes().isEmpty())) {
            var edge = ParagraphPlan.Edge.of(reflow, 0, reflow.size(), first);
            float anchor = edge.bottom();
            var follow = lines.get(nextStart).box();
            var offset = TextWrap.diagramOrigin(next, width, active, anchor, follow.height(), follow.leadingBelow(), true);
            var span = new LookBack(block, block + 1, first, edge, anchor + offset.y(), offset.x());
            if (previewWrap(index, span, width, height, pictures, active)) {
                space = new ParagraphPlan.Space(width, active, first, preceding, page.bodyLimit());
                plan = plan.remeasure(page.bodyText, space);
                reflow = plan.bands();
            }
        }
        // 页首只有段落锚定图片时，空段标记不应被自己的环绕区挤出本页。
        // 显式允许重叠的同段图片保留各自偏移。仅空白页脚允许借用下页边距。
        if (at == page.start && !pictures.isEmpty() && p.anchorsOnly() && p.marker().isEmpty()
                && pictures.size() == p.inlines().size() && reflow.size() == 1
                && first + Lists.first(reflow).box().fitHeight() > page.bodyLimit() + .01f) {
            float limit = page.anchorLimit();
            var anchored = new ArrayList<FloatingPicture>();
            for (var pic : pictures) {
                var d = pic.drawing();
                if (pic.block() != block || !(d instanceof Picture) || !d.anchor().y().relative().equals("paragraph")
                        || pictures.size() > 1 && d.anchor().avoidOverlap()) break;
                float y = d.anchor().y().position(d.height(), paper.height(), paper.top(), paper.bottom(),
                        at + Math.min(prior, gap));
                if (y < 0 || y + d.height() > limit + .01f) break;
                anchored.add(new FloatingPicture(block, d, pic.x(), y));
            }
            if (anchored.size() == pictures.size()) {
                active.subList(active.size() - pictures.size(), active.size()).clear();
                pictures = anchored;
                space = new ParagraphPlan.Space(width, active, first, preceding, Float.POSITIVE_INFINITY);
                plan = plan.remeasure(page.bodyText, space);
                reflow = plan.bands();
            }
        }
        plan = finish(index, plan.withBands(reflow));
        var updated = plan.bands();
        if (aheadFrame != null) {
            // 窄边能否容纳首词取决于实际排版。回排会把锚点挤出页面时，保留原文位置并推迟框。
            float bottom = first + future.distance();
            for (var row : updated) bottom += row.box().height();
            for (int i = 0; i < index.count(block); i++) bottom -= lines.get(start + i).box().height();
            if (bottom > page.bodyLimit() + .01f && (!page.hasNextColumn() || future.frame().followsText()
                    || !anchorFits(blocks, block, future.block(), first, width, height, active, List.of(), aheadFrame))) {
                page.deferred = future.frame();
                return new WrapPlan(pictures, null, 0, null);
            }
        }
        return new WrapPlan(pictures, plan, textShift, own.paragraph());
    }

    private FloatingTables tableLayout(BodyIndex index, List<Band> lines, float width, int committed) {
        var paper = page.columnPaper;
        float bottom = page.bodyLimit();
        var clearance = page.marginClearance(bottom);
        // 已落页的纯空段没有墨迹，但仍需能排在表下。只接受与本栏源行匹配的尾部空段。
        var blanks = new ArrayList<FloatingTables.PreviewLine>();
        float occupied = page.used() ? page.y : 0;
        for (int j = page.content.size() - 1; j >= 0 && committed > 0; j--) {
            var prior = lines.get(--committed);
            var binding = index.binding(prior);
            var placed = page.content.get(j);
            if (placed.box() != prior.box() || binding == null || !binding.paragraph().anchorsOnly()
                    || !binding.paragraph().inlines().isEmpty()) break;
            blanks.add(FloatingTables.PreviewLine.of(prior, binding, placed.y(), placed.before()));
            occupied = placed.y();
        }
        var body = new TextWrap.Exclusion(0, width, page.start, Math.max(page.start, occupied));
        return new FloatingTables(index, lines, width, paper, bottom, page.lineLimit(), body,
                Lists.reversed(blanks), clearance, page.columnTop(), page.hasNextColumn(), page.tableCursor(), page.exclusions);
    }

    // 整表跨越各栏，或有独立于均栏正文的固定位置时，先按纸面放置。
    // 全宽表阻挡整行。局部表只保留相应横向投影，正文仍按各栏净宽重断。
    private void spanningTable(Section section, BodyIndex index, List<Band> lines, boolean balance, int[] locations)
            throws IOException {
        var columns = section.columns();
        if (columns.count() == 1 || index.tables.size() != 1 || index.sectionWrap
                || index.blocks.stream().anyMatch(b -> b instanceof Paragraph p && p.style().floatingFrame())) return;
        var at = index.tables.values().iterator().next();
        var table = (Table) index.blocks.get(at.block());
        if (!page.marginZones.isEmpty() || page.exclusions.reachesStart(table)) return;
        var paper = page.columnPaper;
        var layout = tableLayout(index, lines, page.columnWidth(), 0);
        var frame = layout.frame(at.block(), paper.left());
        float extent = frame.extent(), x = paper.left() + frame.x();
        var axis = table.position().y();
        var zone = tableZone(table, x, 0, extent, 0);
        // 旧模式相对首格文字定位，左边距会把整张表向左移，不能把这段距离误算成右栏的余量。
        var firstCells = Lists.first(table.rows()).cells();
        float inset = table.legacy() && !firstCells.isEmpty() ? Lists.first(firstCells).leftInset() : 0;
        int first = 0;
        for (int j = 0; j < at.block(); j++) first += index.count(j);
        boolean spans = zone.left() <= paper.left() + 18 && zone.right() + inset >= paper.width() - paper.right() - 18;
        if (!spans) {
            if (!balance || !columns.balance()) return;
            var plan = layout.independent(frame, at, first, page.y, !page.used());
            if (plan == null) return;
            float bottom = Math.max(page.exclusions.tableEnd(), plan.top() + plan.rows().height());
            // 首行和表内引用共用物理注区。两者放不下时留给逐行分页处理续注，不提前占表。
            var next = lines.get(plan.end());
            if (!next.pageBefore() && !next.box().notes().isEmpty()) {
                var calls = new ArrayList<>(plan.rows().notes());
                calls.addAll(next.box().notes());
                if (bottom > previewBodyLimit(calls)) return;
            }
            var notes = footnotes(plan.rows(), page.columnPaper);
            PageFootnotes.Allocation allocation = null;
            if (notes != Footnotes.NONE) {
                if (page.foot.hasDeferred() || !page.foot.accepts(notes)) return;
                allocation = page.foot.trial(notes, page.foot.room(Math.max(page.bodyEnd(), bottom)), false);
                if (allocation == null || allocation.remainder() != null) return;
            }
            if (!placeIndependent(index, lines, plan, locations)) return;
            if (allocation != null) {
                lastNoteAfter = page.foot.commit(allocation);
                for (var note : plan.rows().notes()) placedNotes.add(note.key());
            }
            return;
        }
        if (!columns.uniformWidth() || lines.stream().anyMatch(b -> b.advance() != Break.LINE || b.pageBefore()
                || !b.box().notes().isEmpty() || b.repeat() != null)) return;
        int end = first + at.remaining(index);
        if (end > lines.size()) return;
        var candidate = layout.candidate(frame, first, at, 0);
        var rows = candidate.rows();
        float before = stack(lines.subList(0, first)).height();
        if (page.y + before + rows.height() > page.bodyLimit()) return;
        // 负偏移可回绕到锚点之前的行。普通文字锚点在换栏边界处则跟随后段。
        if (balance && !at.previous() && end < lines.size() && axis.relative().equals("text")) {
            var text = new ArrayList<>(lines);
            text.subList(first, end).clear();
            var trial = page.balancedLimits(new PageRows(index, text), 0, null);
            float bottom = trial == null ? page.columnLimit : Math.min(page.limit, trial.bottom());
            if (page.y + before + text.get(first).fitHeight() > bottom + .01f) before = 0;
        }
        var decision = layout.start(candidate, 0, page.y + before, page.capacity(), 0, false);
        if (!(decision instanceof FloatingTables.Start plan) || plan.fragment() != null) return;
        float y = page.y + before + plan.offset();
        if (y < 0 || y + rows.height() > page.bodyLimit()) return;
        var slice = candidate.slice(y).translated(paper.left(), 0);
        if (!page.exclusions.place(slice, page.tableCursor())) return;
        lines.subList(first, end).clear();
        index.tables.clear();
        if (locations != null) locations[at.block()] = pages.size();
        page.content.add(new Placed(rows, x, y));
        page.obstacles.add(new Region(y + zone.top(), y + rows.height() + zone.bottom(), zone.left(), zone.right()));
        page.columnBottom = Math.max(page.columnBottom, y + rows.height());
    }

    // 按本页已排脚注和候选内容新增的引用共同试算正文下沿。预看不提交引用，也不重复扣除已占空间。
    private float previewBodyLimit(List<Note> content) throws IOException {
        var plan = footnotes(content, page.paper, Calls.LINE, List.of(), List.of());
        return Math.min(page.bodyLimit(), page.foot.ceiling(page.foot.projectedHeight(plan)));
    }

    // 预看只生成候选绕排区。页内坐标和行数组须同时提交，不能让未采用的试排消耗锚点。
    // 续文或浮表伸入脚注区时不提前取走表格，仍由逐行分页决定拆分点。
    private boolean precedingTable(BodyIndex index, List<Band> lines, int start, Band initial, float width,
                                   TextGap entry, int[] locations) throws IOException {
        var layout = tableLayout(index, lines, width, start);
        var row = index.binding(lines.get(start));
        boolean continued = row != null && row.ordinal() > 0;
        // 新栏只接管已有断点的续段。整段仍按原有归属和分栏规则处理。
        if (index.singleColumn == null && !continued) return false;
        float column = page.columnLeft();
        var at = layout.preceding(start, initial, entry, column, page.y, page.start, index.legacy ? page.headerClearance() : 0,
                page.columnPaper.textHeight(page.capacity()));
        if (at == null || page.exclusions.reachesPriorColumn(page.column, at.zone())) return false;
        // 先落位的整表和待拆的首片可以分别占据两侧，不能相互覆盖或重复落位。
        if (page.hasSides() && (!at.reserveOnly() || page.exclusions.reservations(page.column).stream()
                .anyMatch(zone -> zone.intersects(at.zone())))) return false;
        if (at.reserveOnly()) {
            page.exclusions.reserve(page.column, new Reservation(at.zone(), (Table) index.blocks.get(at.block()), Use.PREVIEW), 0);
            return false;
        }
        ParagraphPlan trial = null;
        boolean adjacent = row != null && row.block() == at.block() - 1;
        // 舍去已提交前缀的旧锚点须与续行的实际源位置一致。
        boolean deferred = at.committed() > 0;
        if (deferred && (!adjacent || row.ordinal() != at.committed())) return false;
        // 续段不再经过段首绕排。无论浮表占整栏还是只挡住部分行，先用原游标重测余文。
        // 通栏表还须检查紧邻的完整前段能否留在本页。
        if (deferred || continued || adjacent && at.zone().spansColumn(width)) {
            var p = row.paragraph();
            if (p.initial() != null || row.ordinal() < p.leadingPages()) return false;
            var obstacles = new ArrayList<TextWrap.Exclusion>();
            obstacles.add(at.zone());
            page.exclusions.addMargins(obstacles, page.marginZones, page.column, page.y);
            var target = new ParagraphPlan.Space(width, obstacles, page.y + entry.before(),
                    entry.below(), page.bodyLimit());
            var plan = resume(index, row, target, page.paragraphHeight(index));
            var notes = plan.bands().stream().flatMap(b -> b.box().notes().stream()).toList();
            if (!layout.fitsContinuation(at, plan, previewBodyLimit(notes))) return false;
            if (deferred || continued) trial = plan;
        }
        if (!placeIndependent(index, lines, at, locations)) return false;
        if (trial != null) index.replace(lines, start, trial);
        page.columnBottom = Math.max(page.columnBottom, at.top() + at.rows().height());
        return true;
    }

    // 纸面定位和源锚点同时交接。是否推进本栏正文，取决于表与正文的关系。
    private boolean placeIndependent(BodyIndex index, List<Band> lines, FloatingTables.Ahead at, int[] locations) {
        if (!page.exclusions.place(at, page.tableCursor())) return false;
        index.tables.remove(at.anchor());
        lines.subList(at.from(), at.end()).clear();
        if (locations != null) locations[at.block()] = pages.size();
        page.content.add(new Placed(at.rows(), page.columnLeft() + at.x(), at.top(), 0, page.column));
        return true;
    }

    // 先前浮表的预留区参与文字锚点测量。当前浮表加入后的实际绕排不能反推自己的锚点。
    private float precedingHeight(BodyIndex index, List<Band> bands, float width,
                                  List<TextWrap.Exclusion> prior, FloatingTables.TextStart entry) throws IOException {
        var first = Lists.first(bands);
        var row = prior.isEmpty() ? null : index.binding(first);
        if (row != null) {
            var gap = entry.previous();
            var area = new ParagraphPlan.Space(width, prior, gap.before(), gap.below(), Float.POSITIVE_INFINITY);
            bands = resume(index, row, area, page.paragraphHeight(index)).bands();
        }
        return entry.height(bands);
    }

    private FloatingTables.Placement floatTable(BodyIndex index, TableAt at, List<Band> lines, int start,
                                                int columnStart, float width, float height, boolean moved,
                                                boolean continuous, Band entered) throws IOException {
        var blocks = index.blocks;
        int block = at.block();
        int endBlock = index.range(block).end();
        var table = (Table) blocks.get(block);
        var begin = TableSlice.Point.at(at.from());
        var projectedTable = page.exclusions.preview(table, at.previous(), begin);
        var placement = table.position();
        var layout = tableLayout(index, lines, width, start);
        int rowStart = at.previous() ? start + index.count(block - 1) : start;
        float column = page.columnLeft();
        float origin = page.y + (moved ? 0 : page.gap);
        var prior = page.exclusions.reservations(page.column, origin, projectedTable);
        var entry = layout.textStart(placement, start, moved, page.gap);
        float preceding = at.previous() ? precedingHeight(index, lines.subList(start, rowStart), width, prior, entry) : 0;
        var reference = layout.frame(at, projectedTable, page.columns);
        var proposal = layout.candidate(reference, rowStart, at, preceding, entered);
        boolean canMove = !moved && page.used();
        float header = index.legacy && placement.explicitOffset() && placement.textOffset() && origin > page.start
                ? Math.min(origin - page.start, page.headerClearance()) : 0;
        var result = layout.start(proposal, columnStart, origin, height, header, canMove, projectedTable, column);
        if (result instanceof FloatingTables.Advance advance) {
            if (at.previous()) {
                // 前段能留在当前页时让它先排，不能把表格首片的位移误加给前段首行。
                var initial = lines.get(start);
                float available = page.bodyLimit() - page.y - index.gapAfter(lines, start, page.gap);
                if (!placement.textOffset() || Group.fitsHeight(initial, initial.fitHeight(), available)) {
                    return new FloatingTables.Detached(lines.get(rowStart));
                }
            }
            return advance;
        }
        var positioned = layout.positioned(proposal, (FloatingTables.Start) result, origin, endBlock, continuous);
        var candidate = positioned.table();
        var target = positioned.start();
        // 拆片只使用表格自己的锚点。与前段合排的整表，按最终接纳的成员判定锚点归属。
        if (target.fragment() != null) {
            if (at.previous()) return new FloatingTables.Detached(lines.get(rowStart));
            return layout.split(candidate, target.fragment(), endBlock, height, page.physical);
        }
        var group = new FloatingTableGroup(layout, positioned, origin, column, height, prior);
        if (at.previous() && group.single() && !target.wrapsPrevious(placement))
            return new FloatingTables.Detached(lines.get(rowStart));

        var calls = candidate.rows().notes();
        // 本片引用在接纳时才提交。侧文与表下正文试排共享同一个扣注后的下沿。
        float textBottom = calls.isEmpty() ? page.bodyLimit() : previewBodyLimit(calls);
        var shifted = target.shifted();
        if (shifted != null && !shifted.fits(textBottom))
            return FloatingTables.Advance.PAGE;
        var body = new FloatingTableText(layout, positioned, group, entry, start, moved, height);
        return body.compose(page.physical, page.column, textBottom - origin, request -> {
            var p = request.source();
            var space = request.space();
            var zones = space.obstacles();
            int j = request.block();
            var flow = ParagraphPlan.measure(page.bodyText, j, fit(p, width, height), height, index.imageMargin,
                    request.spacing().before(), request.after(), space, ParagraphPlan.Cursor.START, false);
            if (index.legacy && candidate.full() && request.after() > 0) {
                var areas = layout.lastLineAreas(zones, flow.bands(), space.top());
                if (areas != zones) flow = flow.remeasure(page.bodyText, space.withObstacles(areas));
            }
            List<FloatingPicture> projected = List.of();
            var next = layout.followingText(block, flow, origin, group.wrapBottom());
            if (next != null) {
                var source = fit(page.bodyText.select(next.source()), width, height);
                var preview = fixedAhead(index, next.block(), source, next.first(), width, height, next.top());
                if (preview != null) {
                    var revised = next.project(page.bodyText, flow, preview.zones());
                    if (revised != flow) projected = preview.pictures();
                    flow = revised;
                }
            }
            flow = flow.withBands(bordered(p, flow.bands(), blocks, j, width, zones));
            return new FloatingTableText.Measured(flow, projected);
        });
    }

    private Endnotes appendEndnotes(List<Band> lines, Section section) throws IOException {
        var ends = section.endnotes();
        if (ends.isEmpty()) return null;
        int start = lines.size();
        var paper = section.paper();
        var dividers = Lists.first(ends).dividers();
        var divider = separator(dividers, paper.textWidth(), paper.textHeight(), false);
        lines.add(divider);
        // nextColumn 可能仍处于上节的栏组。新版独立均栏，旧版从正文所在栏接排。
        float height = Math.max(1, paper.textHeight() - divider.box().height());
        var index = BodyIndex.endnotes(section, ends, height, page.columns, page.columnPaper);
        float width = page.columns.width(page.columnPaper, index.legacy ? page.column : 0);
        lines.addAll(bands(index.blocks, width, height, text, index, null, 0));
        return new Endnotes(separator(dividers, paper.textWidth(), paper.textHeight(), true).box(),
                notice(dividers, paper.textWidth(), paper.textHeight()), index, page.columns, lines.size() - start);
    }

    /** 在连续的页栏中推进一节。以下状态只跨已接纳的行延续，试放的行带、占区和脚注预算均为局部值。 */
    private final class SectionFlow {
        private final Section section, next;
        private final BodyAxes axes;
        private final Paper paper;
        private final boolean continuous, balance, shareTables;
        private final Band trailingMark;
        private final Endnotes endnotes, columnNotes;
        private final float dividerHeight;
        private final PlacementTrials trials = new PlacementTrials();

        private PageRows rows;
        private int[] locations;
        private int columnStart;
        private RowBreak transition;
        private Placement notesPlaced = Placement.CURRENT;
        private FloatingTables.Following pending;
        private RowPlacement.Lane tableLane;

        SectionFlow(Section section, Section next, int[] locations, Entry entry, BodyAxes axes,
                    boolean laterObstacle) throws IOException {
            this.section = section;
            this.next = next;
            this.axes = axes;
            this.locations = locations;
            paper = section.paper();
            if (entry.join() == Join.PAGE) startSection(section, axes);
            continuous = entry.join() == Join.CONTINUOUS;
            balance = Join.between(section, next, page.paper) == Join.CONTINUOUS;
            if (continuous) {
                // 共用页沿用前节页眉、页码。对页排版还要让新节续页页码与物理页保持同奇偶。
                int start = section.pageStart();
                if (start >= 0) {
                    boolean shared = !section.facingPages() || page.oddSide == (start % 2 != 0);
                    nextNumber = shared ? start + 1 : start;
                }
                // 上节末段的段后距占用整栏。下一节从这条水平线起排，各栏的顶端相同。
                page.y += page.gap;
                page.gap = 0;
            }
            if (entry.join() != Join.COLUMN) page.beginColumns(section.columns(), paper);
            else if (!entry.enteredColumn()) page.advanceColumn();
            float width = page.columnWidth();
            float textHeight = paper.textHeight(page.capacity());
            var index = new BodyIndex(section, !page.marginZones.isEmpty() || page.exclusions.reachesStart(),
                    textHeight, page.columns, page.columnPaper, laterObstacle, balance);
            if (locations != null || justifyPages) index.trackStarts();
            var lines = bands(section.body(), width, textHeight, page.bodyText, index, null,
                    index.legacy && index.singleColumn != null ? paper.textHeight() : 0);
            if (entry.advance() == Break.LINE && entry.join() != Join.COLUMN)
                spanningTable(section, index, lines, balance, locations);
            // 与前节共页的空连续分节标记也不能独自溢出到一页，即便紧接的下一节明示另起页。
            trailingMark = !lines.isEmpty() && section.sharesPageEnd(balance || continuous, next != null)
                    ? Lists.last(lines) : null;
            if (continuous && section.trailingMark() && trailingMark != null && lines.size() == 1 && !trailingMark.pageBefore()
                    && trailingMark.advance() == Break.LINE) {
                for (var zone : page.exclusions.reservations(page.column)) {
                    if (zone.wrap() == null && zone.left() <= 0 && zone.right() >= width && zone.bottom() > page.y
                            && page.y + trailingMark.fitHeight() > zone.top() + .01f) {
                        if (!section.legacy()) page.y = zone.bottom();
                        lines.clear();
                        break;
                    }
                }
            }
            // 旧版尾注紧跟正文。新版多栏的正文与尾注独立平衡。
            endnotes = appendEndnotes(lines, section);
            columnNotes = endnotes != null && endnotes.balanced() ? endnotes : null;
            dividerHeight = dividerHeight(lines);
            rows = new PageRows(index, lines);
            if (balance || columnNotes != null) page.balance(rows, 0, columnNotes);
            if (dividerHeight > 0) page.reserveForNotes(rows, 0);
            transition = new RowBreak(entry.advance(), 0);
            shareTables = balance && section.columns().count() == 1 && next.columns().count() == 1;
        }

        private float dividerHeight(List<Band> lines) throws IOException {
            for (var line : lines) {
                if (!line.box().notes().isEmpty()) {
                    var dividers = Lists.first(line.box().notes()).dividers();
                    float height = separator(dividers, page.noteWidth(paper), paper.textHeight(), false).box().height();
                    if (section.legacy()) height += notice(dividers, paper.textWidth(), paper.textHeight()).height();
                    return height;
                }
            }
            return 0;
        }

        Entry run() throws IOException {
            for (int i = 0; i < rows.lines().size(); i++) {
                trials.consumed();
                var entering = endnotes == null ? null : endnotes.enter(i, rows.lines().size());
                boolean divider = entering != null && columnNotes != null;
                if (page.foot.hasDeferred() && (transition.leavesSheet(page.hasNextColumn())
                        || rows.get(i).pageBefore() || page.foot.endsBefore(rows.get(i)) || rows.anchor(i) != null)) {
                    notesPlaced = addNotes(section, page.foot.takeDeferred());
                    transition = transition.afterDeferred(notesPlaced, rows.index.binding(rows.get(i)));
                }
                if (entering != null) {
                    if (divider) {
                        page.finishColumns();
                        page.startColumns();
                        columnStart = i;
                    }
                    rows = new PageRows(entering, rows.lines());
                    locations = null;
                    pending = null;
                } else if (columnNotes != null && columnNotes.start(rows.lines().size()) + 1 == i) {
                    page.startColumns();
                    page.balance(rows, i, columnNotes);
                    columnStart = i;
                }
                place(i, divider);
            }
            var join = Join.between(section, next, page.paper);
            var following = join.end(transition.advance(), section.legacy(), page.hasNextColumn(), notesPlaced, page.foot);
            if (page.foot.hasDeferred() && following.leavesSheet()) {
                var placed = addNotes(section, page.foot.takeDeferred());
                // 同纸面分节的分页或末栏换栏可由续注兑现。下一页分节始终独立开页。
                if (placed == Placement.NEXT_PAGE && join != Join.PAGE)
                    following = new Entry(Join.CONTINUOUS, Break.LINE);
            }
            while (page.foot.remainder() != null) {
                page.finishColumns();
                continueNotes(section);
            }
            if (following.join() != Join.COLUMN) page.finishColumns();
            return following;
        }

        // 续注已经到达目标栏时只重建当前栏内的行框，不能再推进一次。
        private Band enter(int i, Target destination, boolean divider, Band remainder,
                           Integer paragraph, List<FloatingPicture> pictures) throws IOException {
            var index = rows.index;
            boolean toPage = destination == Target.PAGE;
            boolean arrivedWithNote = destination == Target.WITH_NOTE;
            var line = remainder == null ? rows.get(i) : remainder;
            boolean carry = endnotes != null && endnotes.continuing(i)
                    && (columnNotes == null || toPage || page.column + 1 == page.columns.count());
            if (carry && endnotes.notice().height() > 0
                    && page.y + page.gap + endnotes.notice().height() <= page.bodyLimit() + .01f) {
                page.add(endnotes.notice(), page.gap);
            }
            // 栏高不足时整节换页。试排已确认前一节的侧绕图挡住首栏时，改用同页后栏。
            boolean moveSection = continuous && i == 0 && page.section != section
                    && transition.advance() != Break.COLUMN && page.column == 0 && !page.skipFirstColumn;
            if (!arrivedWithNote && (toPage || moveSection || divider || !page.nextColumn(index, paragraph, pictures))) {
                if (addNotes(section, page.foot.takeDeferred()) == Placement.CURRENT) {
                    page.finishColumns();
                    if (moveSection) startSection(section, axes);
                    else if (page.foot.remainder() != null) continueNotes(section);
                    else newPage(section, axes, false, 0, line, 0);
                }
                if (carry) page.beginColumns(endnotes.columns(), paper);
                if (remainder == null) {
                    if (balance || columnNotes != null && !carry && !divider) page.balance(rows, i, columnNotes);
                    if (dividerHeight > 0) page.reserveForNotes(rows, i);
                }
            }
            if (remainder == null) {
                float width = page.columnWidth();
                rows.groups().resize(i, width, page.paragraphHeight(index),
                        continuation(width), PdfFlow.this::resume);
                line = rows.get(i);
            }
            if (carry) {
                page.continueEndnotes(endnotes.continued(), line.atStart().fitHeight());
                if (columnNotes != null) page.balance(rows, i, columnNotes);
            }
            return line;
        }

        private TextGap openTail(Band line, float width, FloatingTables.Following follow) throws IOException {
            var index = rows.index;
            var tail = index.tail;
            var beside = follow == null ? null : follow.gap();
            if (tail != null && line == tail.stop()) {
                page.finishColumns();
                index.tail = null;
            } else if (tail != null && tail.starts(index.binding(line))) {
                var area = page.exclusions.open(tail, page.column);
                if (area == null) {
                    index.tail = null;
                } else {
                    if (index.singleColumn != null && tail.table().position().y().align().isEmpty() && !area.spansColumn(width))
                        beside = TextGap.beside(line.before(), !index.legacy);
                    page.columnBottom = Math.max(page.columnBottom, page.y);
                    page.y = page.columnTop();
                    page.gap = 0;
                }
            }
            return beside;
        }

        private void place(int i, boolean divider) throws IOException {
            var index = rows.index;
            float width = page.columnWidth();
            rows.groups().resize(i, width, page.paragraphHeight(index), null, PdfFlow.this::resume);
            Band line = rows.get(i);
            Integer block = index.startOf(line);
            var follow = pending != null
                    && pending.starts(page.physical, page.column, index.binding(line)) ? pending : null;
            pending = null;
            var beside = openTail(line, width, follow);
            if (transition.standalone(index, line, page.y > page.bodyLimit() + .01f)) {
                transition = RowBreak.after(line, page.gap);
                return;
            }
            Integer paragraph = index.wrapStart(line);
            Band remainder = null;
            var extent = page.rowExtent(rows.extent(i), remainder);
            List<FloatingPicture> pictures = List.of();
            boolean entered = false;
            var source = rows.new Source(i, transition, continuous, page.gap);
            Target destination = transition.target(notesPlaced, page.used()
                    && (notesPlaced.needsPageBefore(line.pageBefore(), section.legacy())
                    || replay.deferred(line.box(), page.deferred, page.physical)
                    || index.deferred(line, page.deferredPicture)));
            notesPlaced = Placement.CURRENT;
            boolean fresh = !page.used();
            // 只有提交了切片才能前移来源。临时省略的表头、换栏边框与本栏宽度均不能带到下一次尝试。
            while (true) {
                RowPlacement.Start start = null;
                SidePlacement.Origin sideOrigin = null;
                boolean move = destination != Target.HERE;
                if (move) {
                    boolean arrivedWithNote = destination == Target.WITH_NOTE;
                    follow = null;
                    beside = null;
                    if (rows.withdraw()) paragraph = index.wrapStart(rows.get(i));
                    line = enter(i, destination, divider, remainder, paragraph, pictures);
                    entered = true;
                    // 原栏保留的图已随 nextColumn 提交。目标栏只能重新试排。
                    pictures = List.of();
                    width = page.columnWidth();
                    extent = page.rowExtent(rows.extent(i), remainder);
                    start = page.atColumnStart(line, extent, tableLane);
                    line = start.line();
                    // 续注或拆分有真实进展。只有未经消费的行在等价环境内再次入栏才构成回排循环。
                    if (!page.foot.isEmpty()) trials.consumed();
                    else trials.tryAt(PlacementTrials.Action.ENTER, i, index.binding(rows.get(i)), line, page.area(start.top()));
                    fresh = page.columnArea.base() == page.start && !arrivedWithNote && page.foot.isEmpty();
                    columnStart = i;
                }
                // 显式换栏、试放移页和当前页直接落下走相同的入口。只在目标版心提交绕排与行片。
                var pendingTable = rows.anchor(i);
                if (pendingTable != null) {
                    float capacity = page.columnPaper.textHeight(page.capacity());
                    page.exclusions.endLocalPreview((Table) index.blocks.get(pendingTable.block()));
                    var plan = floatTable(index, pendingTable, rows.lines(), i, columnStart, width, capacity, move, shareTables, line);
                    if (plan instanceof FloatingTables.Advance advance) {
                        destination = Target.from(advance);
                        continue;
                    }
                    rows.preview(i, plan);
                    if (rows.combined() != null) start = null;
                    line = rows.get(i);
                    paragraph = index.wrapStart(line);
                    extent = page.rowExtent(rows.extent(i), remainder);
                    if (move) line = line.atStart();
                }
                var columnAt = page.rowColumn(start);
                float origin = columnAt.origin();
                var spacing = source.spacing(line, columnAt, beside, entered);
                float gap = spacing.before();
                boolean bodyStart = (fresh || columnAt.continuation()) && origin == page.start;
                var original = rows.get(i);
                if ((bodyStart || follow != null && !index.legacy && paragraph != null)
                        && (section.columns().count() == 1 || bodyStart && !balance && !index.legacy)
                        && source.ordinary
                        && index.rowExtents != null && !page.hasSides()) {
                    // 只有整表已实际移出行流才能继续预看。首片只预留一次，仍由表格的锚点提交。
                    while (!index.tables.isEmpty()
                            && precedingTable(index, rows.lines(), i, line, width, spacing, locations)) {
                        rows.regroup();
                        if (original != rows.get(i)) line = source.current(entered);
                    }
                }
                var measured = index.binding(rows.get(i));
                if (paragraph == null && measured != null) paragraph = index.sideStart(measured, page.hasSides(), entered || fresh);
                float prepaid = 0;
                if (paragraph != null && measured != null && !measured.row().wholeWord()) {
                    page.exclusions.advance(page.column, page.y);
                    if (measured.row().constrained() || page.hasSides() || !page.marginZones.isEmpty() || index.ahead.containsKey(paragraph)
                            || ((Paragraph) index.blocks.get(paragraph)).sideWrap()) {
                        var wrap = reflow(index, paragraph, rows.lines(), i, width, page.y, page.gap,
                                spacing, page.keep(rows.groups(), i, columnStart));
                        pictures = wrap.pictures();
                        sideOrigin = wrap.paragraph();
                        prepaid = wrap.prior();
                        if (wrap.replacement() != null) {
                            rows.groups().replace(i, wrap.replacement());
                            line = source.current(entered);
                        }
                    }
                }
                line = rows.groups().forPage(page.columnPaper, page.capacity()).resolve(line);
                var rowAt = index.binding(rows.get(i));
                var lineSpace = AnchorLineSpace.of(line, rowAt);
                var regions = page.positions(lineSpace.text().box(), gap, page.column, origin,
                        page.gap, page.bodyLimit(), null).regions();
                var linked = page.keep(rows.groups(), i, columnStart);
                float rowBottom = start == null ? page.bodyLimit() : start.bottom(page.bodyLimit());
                boolean freshBody = fresh && endnotes == null;
                var trial = page.rowTrial(start == null ? page.window() : start.window(), index.rowAhead(rows.get(i)),
                        extent, start == null ? tableLane : start.lane(), line, linked, gap, regions, origin, rowBottom,
                        freshBody && page.section == section && pictures.isEmpty());
                var state = trial.window();
                var options = trial.placement();
                if (freshBody)
                    options = options.wholeRow(start, line, page.columnLeft(), origin + gap, page.clearFloor());
                var selected = page.rowNotes(paper, pictures, regions, options.bottom())
                        .select(options, line, origin + gap);
                if (rows.shorten(selected, origin + gap)) {
                    line = rows.get(i);
                    destination = Target.HERE;
                    continue;
                }
                var window = selected.window();
                gap += window.skip();
                var prior = !regions.isEmpty() && page.section == section && extent == null
                        && pictures.isEmpty() && endnotes == null && dividerHeight == 0
                        && !line.keepNext() && line.box().notes().isEmpty()
                        ? page.previousText(index, rows.lines(), i, paragraph, regions, gap) : null;
                if (prior == TopBottomWrap.Plan.ADVANCE) {
                    destination = Target.COLUMN;
                    continue;
                }
                float atY = prior == null ? origin : prior.y();
                int target = prior == null ? page.column : prior.column();
                boolean newColumn = prior != null && prior.columnStart() == i;
                if (newColumn) gap = RowBreak.NONE.columnBefore(index, rows.get(i), source.previous, page.columnArea.base() > page.start,
                        window.bottom() - atY);
                float skip = extent != null ? 0 : page.clearance(state, regions, lineSpace, linked, gap,
                        target, atY, newColumn ? 0 : page.gap, window.bottom(), prior == null ? prepaid : 0);
                if (prior != null && nearestLayoutUnit(atY + skip + gap + line.fitHeight()) > nearestLayoutUnit(window.bottom())) {
                    destination = Target.COLUMN;
                    continue;
                }
                var outcome = AnchorLineSpace.Outcome.FIT;
                float belowFrame = 0;
                var offer = selected.offer();
                float reserve = offer.reserve();
                float lineEnd = atY + gap + skip + line.box().fitHeight();
                if (fresh && extent == null && lineEnd + reserve > window.bottom() + .01f) {
                    float lineLimit = page.lineLimit();
                    var slot = lineSpace.place(rowAt, pictures, regions, page.columnLeft(), width,
                            atY + gap, Math.max(0, gap - page.gap), window.bottom(), lineLimit,
                            section.legacy() ? paper.height() : lineLimit, page.clearFloor(), skip, reserve,
                            freshBody && page.canExtend(lineSpace, window.bottom()),
                            skip + lineSpace.paid().height() > 0 && page.laterColumnFits(lineSpace.text(), gap, reserve, pictures, rowAt));
                    if (slot.outcome() == AnchorLineSpace.Outcome.NEXT) {
                        destination = Target.COLUMN;
                        continue;
                    }
                    outcome = slot.outcome();
                    line = slot.line();
                    skip = slot.before();
                    belowFrame = slot.atFoot();
                }
                gap += skip;
                boolean conflict = offer.conflict();
                if (conflict && (line.splitter() == null || section.legacy())) {
                    destination = Target.PAGE;
                    continue;
                }
                var budget = selected.budget(atY, gap, rows.firstSlice(), page.columns.count() == 1);
                if (endnotes != null && (columnNotes == null || page.column + 1 == page.columns.count()))
                    budget = budget.hold(endnotes.reserve(rows.lines(), i, budget.room(), line, section.legacy()));
                float room = budget.room();
                float height = !fresh && follow != null && follow.below()
                        ? index.belowTableHeight(line) : line.fitHeight();
                if (!fresh) {
                    if (!pictures.isEmpty()) {
                        var placement = page.sidePlacement(state, page.columnPaper, page.column, width, window.bottom());
                        height = Math.max(height, placement.required(pictures, index, paragraph, page.y, gap, room));
                    }
                    if (!section.legacy()) for (var region : regions) {
                        if (!followsText(region.drawing())) continue;
                        // 环绕留白允许越过版心底部。
                        height = Math.max(height, region.pictureBottom() - atY - gap);
                    }
                }
                if (!fresh && page.foot.isEmpty() && dividerHeight > 0 && page.columnBottomLimit() == page.limit
                        && line == rows.get(i) && line.box().notes().isEmpty()
                        && height + dividerHeight > room + .01f && reachesNote(index, rows.lines(), i, room)) {
                    budget = budget.hold(dividerHeight);
                    room = budget.room();
                }
                // 只撤回本栏末行的自动断字候选。已试放的图和源起点不变，正文与注区重新核算。
                if (rowAt != null && !line.keepNext() && i + 1 < rows.lines().size()
                        && line.lineEnd().retryWord(height, room, line.box().height() + rows.get(i + 1).fitHeight())) {
                    trials.tryAt(PlacementTrials.Action.MOVE_WORD, i, rowAt, line, page.area(page.y));
                    rows.groups().replace(i, resume(index, rowAt, rowAt.atLine(), page.paragraphHeight(index), true));
                    line = source.current(entered);
                    destination = Target.HERE;
                    continue;
                }
                boolean fullColumn = fresh && window.unobstructed(page.bodyLimit(), start);
                var position = new RowGroups.Position(state, target, atY + gap);
                var column = new RowGroups.Column(columnStart, fresh, page.capacity(),
                        page.columns, page.columnPaper, page.column);
                var admission = rows.groups().new Trial(i, line, column, position, budget)
                        .decide(height, fullColumn, PdfFlow.this::resume,
                                index.hasSideWrap && page.hasNextColumn() && pictures.isEmpty() ? page::following : null, page);
                if (admission instanceof RowGroups.Move transfer) {
                    pictures = Box.concat(pictures, transfer.pictures());
                    destination = transfer.advance() == Break.PAGE ? Target.PAGE : Target.COLUMN;
                    continue;
                }
                if (admission == RowGroups.Overflow.NO_ROOM) {
                    // 只合并放不下的分节标记，保留它的绘制及引用目标。
                    if (line == trailingMark && line.advance() == Break.LINE) {
                        rows.locate(block, line, locations, pages.size());
                        page.endMark(line.box(), gap);
                        break;
                    }
                    destination = Target.COLUMN;
                    continue;
                }
                var accepted = (RowGroups.Accepted) admission;
                var cut = accepted.cut();
                line = accepted.line();
                gap = window.acceptedGap(line, atY, gap);
                var acceptedTable = rows.combined();
                var cursor = replay.cursor(page.physical, target);
                var areas = page.exclusions.candidates(acceptedTable, extent, accepted, start, window, cursor, atY + gap);
                var retry = page.exclusions.check(areas, cursor);
                if (retry != null) {
                    destination = Target.from(retry);
                    continue;
                }
                // 窗口、脚注和同页投影均已接纳，未采纳的候选不能留下告警。
                outcome.report(warnings);
                if (prior != null) {
                    if (prior.column() != page.column) columnStart = prior.columnStart();
                    page.commit(prior);
                }
                if (trial.defer() != null) page.deferred = trial.defer();
                for (var area : areas) page.acceptTable(section, area);
                page.acceptObstacles(index, start, regions, sideOrigin, pictures);
                if (acceptedTable != null) {
                    page.commitPictures(index, acceptedTable.pictures(), null);
                    pending = acceptedTable.following();
                }
                var content = Endnotes.mark(lineSpace.placed(line, skip, belowFrame, follow), index.bookmark(block));
                page.columnLimit += budget.extension();
                rows.accept(block, line, locations, pages.size(), warnings);
                int placed;
                if (extent == null) {
                    float space = gap + belowFrame;
                    if (rowAt != null && FixedPictureLine.bodyArt(rowAt.paragraph())) {
                        float blank = page.blankAbove(index, rows.lines(), i, rowAt.block(), page.y + space);
                        content = InlineDrawing.imageLine(content, blank, false);
                    }
                    placed = page.add(content, space, 0, 0, lineSpace.clearance(line));
                } else {
                    tableLane = window.lane();
                    placed = page.add(content, gap, window.shift(), extent.topShift(page.physical));
                    page.fixed.observe(extent, page.content.get(placed), line, trial);
                    var flow = index.tail;
                    if (cut == null && flow != null && rows.get(i) == flow.last()
                            && columnStart >= flow.start() && page.y > page.columnTop()) {
                        page.exclusions.land(extent, window.shift(), page.columnTop(), page.y);
                    }
                }
                // 用实收行的位置分配段间余量。表格续片和段落续行都不是新块。
                if (justifyPages && line.box().height() > 0) {
                    page.justification.add(placed, section, block != null, line.after());
                }
                block = null;
                page.gap = RowBreak.trailing(line, source.previous);
                for (var note : line.box().notes()) placedNotes.add(note.key());
                var ready = budget.commit(accepted, fresh, page.bodyEnd(), endnotes);
                notesPlaced = addNotes(section, ready, selected.carry());
                if (cut == null) {
                    rows.groups().accepted(i, accepted.separate());
                    transition = RowBreak.after(line, source.previous).remaining(notesPlaced);
                    break;
                }
                trials.consumed();
                remainder = cut.rest();
                // 续行和段尾分页共用同一次续注结果。已换页的续行只需处理表头和边框。
                destination = Target.afterSplit(notesPlaced);
            }
        }
    }

    private void startSection(Section section, BodyAxes axes) throws IOException {
        // 连续分节整体移到下一张纸时，与普通分节一样按重新起算的页码选择奇偶面。
        boolean blank = page != null && switch (section.start()) {
            case "evenPage" -> !page.oddSide;
            case "oddPage" -> page.oddSide;
            case "continuous" -> section.facingPages() && section.pageStart() >= 0
                    && page.oddSide == (section.pageStart() % 2 != 0);
            default -> false;
        };
        if (blank) {
            // 补出的空白页使用下一节的纸张大小和方向，不打印页眉、页脚。
            newPage(section, axes, false, 0, null, 0);
            page.parityBlank = true;
        }
        newPage(section, axes, true, 0, null, 0);
    }

    private void newPage(Section section, BodyAxes axes, boolean first, float carriedNoteWidth, Band line,
                         float minimum) throws IOException {
        if (first && section.pageStart() >= 0) nextNumber = section.pageStart();
        page = new Page(section, axes, first, nextNumber++, carriedNoteWidth, line, minimum);
        var prior = replay.at(page.physical);
        if (prior != null) prior.reserve(section, page.exclusions, page.obstacles);
        pages.add(page);
    }

    // 书签和可见内容共享页坐标，但不能参与避让或把纸面标为已用。
    private record SectionEnd(List<Bookmark> marks, float x, float y, int count) {}
    private record PagePlan(AnchorPosition.Frame frame, Map<Drawing, Point> pictures,
                            PageJustification.Offsets offsets, List<Placed> notes, PageContent prepared) {}

    private final class Page implements RowGroups.Preview {
        @Override public Footnotes groupNotes(Box first) throws IOException {
            return footnotes(first, paper);
        }

        @Override public FloatingTables groupTables(BodyIndex body, List<Band> source, int committed) {
            return tableLayout(body, source, columnWidth(), committed);
        }

        final int physical = pages.size() + 1;
        final PageFields.Titles titles = new PageFields.Titles(physical);
        final boolean oddSide;
        final List<Region> obstacles = new ArrayList<>();
        final FixedWrapPlan fixed = new FixedWrapPlan();
        final PageExclusions exclusions = new PageExclusions();
        boolean skipFirstColumn;
        final List<TextWrap.Exclusion> marginZones = new ArrayList<>();
        final List<TextWrap.Exclusion> footerZones = new ArrayList<>();
        final Section section;
        final BodyAxes axes;
        final PdfLines bodyText;
        final boolean first;
        final Paper paper;
        final int number;
        final String format;
        final List<Placed> content = new ArrayList<>();
        final List<SectionEnd> sectionEnds = new ArrayList<>();
        final PageJustification justification = new PageJustification(exclusions);
        FramedParagraphs upcoming;
        FramedParagraphs deferred;
        Paragraph deferredPicture;
        float frameOrigin;
        final PageFootnotes foot;
        boolean parityBlank;
        final Box header;
        final Box footer;
        final PdfMargin.Floor floor;
        final float start;
        final float limit;
        float y;
        float gap;
        Columns columns;
        Paper columnPaper;
        int column;
        ColumnBalance.Area columnArea;
        float columnBottom, columnLimit, gapLimit;

        Page(Section section, BodyAxes axes, boolean first, int number, float carriedNoteWidth, Band line,
             float minimum) throws IOException {
            this.section = section;
            this.axes = axes;
            bodyText = text.forWriting(axes.writing());
            this.first = first;
            this.number = number;
            // 首页起始号决定装订面。补白照常翻面，之后的节内重编号只改变显示的页码。
            oddSide = pages.isEmpty() ? (number & 1) != 0 : !Lists.last(pages).oddSide;
            // 页号可续前节，数字格式只取当前节。未指定格式的节恢复十进制。
            format = section.pageFormat();
            paper = section.paper().forPage(number);
            // 超高页眉页脚会在确定纵向边界之前按首栏宽度试排正文。
            columns = section.columns();
            columnPaper = paper;
            var edges = margins(null, 0);
            if (!section.legacy() && edges.clipped()) {
                float reserve = carriedNoteWidth > 0 ? minimum : firstHeight(line);
                if (reserve > 0) {
                    var fitted = margins(edges, reserve);
                    float skip = carriedNoteWidth > 0 ? 0 : fitted.blocked(paper, columns.left(paper, 0),
                            columns.width(paper, 0), reserve);
                    edges = skip > 0 ? margins(edges, reserve + skip) : fitted;
                }
            }
            header = edges.header().box();
            footer = edges.footer().box();
            floor = new PdfMargin.Floor(paper, edges, fonts,
                    PdfBorders.page(paper, section.borders(), first, header.height() > 0, footer.height() > 0));
            start = edges.start(paper);
            limit = edges.limit(paper);
            marginZones.addAll(edges.header().zones());
            marginZones.addAll(edges.footer().zones());
            for (var zone : edges.footer().zones()) {
                if (!section.legacy() && zone.intersectsX(paper.left(), paper.width() - paper.right())) footerZones.add(zone);
            }
            marginZones.removeIf(zone -> zone.bottom() <= start || zone.top() >= limit);
            marginZones.sort(java.util.Comparator.comparingDouble(TextWrap.Exclusion::top));
            footerZones.sort(java.util.Comparator.comparingDouble(TextWrap.Exclusion::top).reversed());
            if (capacity() <= 0) throw new IOException("页眉和页脚占用了全部正文空间");
            var noteZones = columns.count() > 1 && !section.legacy() ? marginZones : footerZones;
            var noteArea = FootnoteArea.margins(paper, start, limit, carriedNoteWidth, noteZones,
                    !section.firstPage() && !section.evenOdd());
            foot = new PageFootnotes(section.legacy(), paper, start, limit, noteArea, footerZones);
            y = start;
            startColumns();
        }

        void beginColumns(Columns format, Paper current) {
            columns = format;
            columnPaper = current.forPage(number);
            startColumns();
        }

        private boolean hasSides() { return exclusions.active(column); }

        // 空白下页边距只供当前浮动对象的锚点使用，不能扩大整页或后续行的可用区域。
        private float anchorLimit() {
            if (!foot.isEmpty() || columns.count() != 1 || !footerZones.isEmpty()) return bodyLimit();
            for (var block : section.margin(false, first, number)) {
                if (!(block instanceof Paragraph p) || !p.emptyMark()) return bodyLimit();
            }
            return paper.height();
        }

        private void startColumns() {
            upcoming = null;
            skipFirstColumn = false;
            column = 0;
            columnArea = new ColumnBalance.Area(y);
            columnBottom = y;
            exclusions.begin(columns, columnPaper, y, oddSide, content.size());
            gapLimit = Float.POSITIVE_INFINITY;
            columnLimit = Math.min(limit, foot.nextSectionLimit());
        }

        private float columnTop() { return columnArea.top(column); }

        private SidePlacement sidePlacement(Window area, Paper reference, int col, float width, float bottom) {
            return new SidePlacement(area, anchors(reference), col, columns.left(columnPaper, col), width,
                    columnArea.top(col), bottom, columns.count() > 1 ? bottom : limit,
                    col + 1 < columns.count(), section.legacy());
        }

        private boolean canExtend(AnchorLineSpace line, float bottom) {
            return section.legacy() && foot.pageEmpty() && marginClearance(bottom).below()
                    && exclusions.behindKeptTable(column, line.paid().boundary());
        }

        private PdfMargin.Clearance marginClearance(float bottom) {
            boolean open = openMargin() && bottom >= columnPaper.height() - columnPaper.bottom() - .01f;
            return floor.clearance(open, foot.pageEmpty());
        }

        private boolean openMargin() {
            return foot.isEmpty() && footer.height() == 0 && footerZones.isEmpty();
        }

        // 版心以下能否容纳文字取决于实际页脚和注区。只有已经兑现到末栏底的空间能用。
        private float lineLimit() {
            return reachesMargin() ? Math.max(limit, floor.edge()) : columnLimit;
        }

        private boolean reachesMargin() {
            return columnLimit == limit && foot.isEmpty() && footerZones.isEmpty();
        }

        private PdfMargin.Floor clearFloor() {
            return reachesMargin() && columns.count() == 1 && bodyLimit() == limit
                    && obstacles.isEmpty() && marginZones.isEmpty() && !hasSides() ? floor : null;
        }

        private void continueEndnotes(Box separator, float firstHeight) {
            if (separator.height() + firstHeight > bodyLimit() - y + .01f) return;
            // 旧版在每个续栏重复分隔段并扣除其高度。新版只在续页首栏绘制，后栏仍从版心顶开始。
            if (!section.legacy()) {
                columnArea = new ColumnBalance.Area(y, separator.height(), lineLimit());
            }
            add(separator, 0);
        }

        // 旧版中每栏的脚注只限制其引用所在栏。换栏前固定它的落点，后续栏可以用足整栏高度。
        private boolean columnFootnotes() { return section.legacy() && columns.count() > 1; }

        private void endColumnNotes() {
            if (columnFootnotes() && !foot.isEmpty()) {
                exclusions.seal(foot.closeColumn(columnLeft(), y + gap, bodyLimit(), exclusions));
            }
        }

        boolean hasNextColumn() { return column + 1 < columns.count(); }

        // 只判断后栏是否存在能容纳首行和引用的空隙。页眉脚、纸面图沿用原位置，
        // 同段的栏相对锚点按目标栏定位。确定移栏后由正常入口按新宽度重新断行。
        private boolean laterColumnFits(Band text, float before, float notes, List<FloatingPicture> pictures,
                                        ParagraphPlan.Binding binding) {
            for (int c = column + 1; c < columns.count(); c++) {
                float top = columnArea.top(c);
                float bottom = columnArea.bottom(c, columnLimit);
                float width = columns.width(columnPaper, c);
                var positions = positions(text.box(), before, c, top, 0, bottom,
                        binding == null ? null : binding.paragraph());
                var zones = exclusions.projected(c, top, marginZones, obstacles, positions.regions());
                for (var pic : pictures) {
                    if (binding != null && pic.block() == binding.block()) {
                        float reference = positions.reference(pic.drawing(), top);
                        pic = sidePlacement(window(), columnPaper, c, width, bottom).position(pic.block(), pic.drawing(),
                                reference, reference + before + text.box().height() + text.after(), binding.paragraph().style(), 0);
                    }
                    zones.add(pic.inColumn(columns.left(columnPaper, c)));
                }
                float drop = PageExclusions.sideGap(zones, width, top + before, text.box().height(),
                        text.box().leadingBelow(), section.legacy());
                if (top + before + drop + text.box().fitHeight() + notes <= bottom + .01f) return true;
            }
            return false;
        }

        boolean nextColumn(BodyIndex index, Integer paragraph, List<FloatingPicture> preview) throws IOException {
            if (!hasNextColumn()) return false;
            // 正文组重排后不能再整体放下。先在原栏结清已接纳的引用，
            // 续注若已推进到下一栏或页，正文沿用它的落点。
            if (foot.holdsBody() && addNotes(section, foot.takeDeferred()) != Placement.CURRENT) return true;
            // 回伸到前文的图已在本栏定好位置。若连前文也被挤到后栏，先保留图，
            // 让后栏按实际交集绕排。换纸则直接舍弃整次试排，在新页求解。
            if (paragraph != null) commitPictures(index, preview, paragraph);
            advanceColumn();
            return true;
        }

        void advanceColumn() {
            endColumnNotes();
            columnBottom = Math.max(columnBottom, y + Math.min(gap, Math.max(0, gapLimit - y)));
            enterColumn(column + 1, columnArea.top(column + 1), 0);
        }

        // 正常换栏和图文一起回排到后栏均结束旧栏的临时避让，页内已定位的图仍由新栏按交集消费。
        private void enterColumn(int target, float top, float after) {
            column = target;
            exclusions.leaveColumn();
            upcoming = null;
            y = top;
            gap = after;
        }

        void finishColumns() {
            foot.endPreview();
            endColumnNotes();
            // 先前各栏已经计入其段后距。节尾只保留末栏超出该高度的剩余间距。
            gap = Math.min(gap, Math.max(0, gapLimit - y));
            gap = Math.max(0, gap - Math.max(0, columnBottom - y));
            y = Math.max(y, columnBottom);
            if (columns.separator() && column > 0) {
                float length = y - columnArea.base();
                var rule = new Box(0, (canvas, x, top) ->
                        canvas.stroke(x, top, x, top + length, new Edge(.75f, "000000")));
                for (int i = 1; i <= column; i++) {
                    content.add(new Placed(rule, columns.separator(columnPaper, i), columnArea.base()));
                }
            }
            columnLimit = limit;
        }

        // 脚注占满页底时，栏高必须在引用之前就确定，否则首栏已提交的正文会挤走整段脚注。
        void reserveForNotes(PageRows rows, int offset) throws IOException {
            var index = rows.index;
            var lines = rows.lines();
            int count = columns.count() - column;
            if (index.legacy || count < 2 || !foot.isEmpty() || foot.hasDeferred()
                    || !obstacles.isEmpty() || columnLimit < limit) return;
            float used = 0, after = gap, height = limit - columnArea.base();
            var preview = foot.preview();
            for (int i = offset; i < lines.size(); i++) {
                Band line = lines.get(i);
                if (i > offset && lines.get(i - 1).advance() == Break.PAGE || line.pageBefore()
                        || line.repeat() != null || !line.box().wraps().isEmpty()
                        || line.splitter() != null && !index.tables.containsKey(line)) break;
                var table = line.splitter() == null ? null
                        : tableLayout(index, lines, columnWidth(), i).noteTable(i, columnLeft());
                if (line.splitter() != null && (table == null || i == offset || lines.get(i - 1).pageAfter()
                        || lines.get(i - 1).keepNext() || table.rows().notes().isEmpty())) break;
                if (table == null) {
                    used += line.gapAfter(after) + line.box().height();
                    after = line.after();
                    if (used > count * height) break;
                    if (line.box().notes().isEmpty()) continue;
                }
                var plan = footnotes(table == null ? line.box() : table.rows(), columnPaper);
                if (plan == Footnotes.NONE) break;
                float need = preview.add(plan);
                float top = foot.ceiling(need);
                if (table != null && table.top() + table.rows().height() > top + .01f) break;
                if (columnArea.base() + used + after <= top) {
                    if (table != null) i = table.end() - 1;
                    continue;
                }
                float mandatory = foot.ceiling(plan.minimum());
                var trial = new ColumnBalance(columns, columnPaper, column, columnArea, capacity(), gap,
                        columnArea.base() > start, PdfFlow.this::resume,
                        index.hasSideWrap ? trialWrapping(window(), false) : null,
                        new ColumnBalance.Prefix(preview.lastReference(), table == null ? null : (Table) index.blocks.get(table.block()),
                                mandatory));
                var prefix = trial.fit(rows, offset, lines.size(), count, 0, height, false, false);
                if (prefix == null || !preview.extend(top, prefix.bottom()) || table != null) break;
            }
            preview.commit();
        }

        // 连续分节符结束多栏时，寻找能容纳本页剩余段落的最小栏高。保留显式换栏和不拆行的约束。
        void balance(PageRows rows, int offset, Endnotes endnotes) throws IOException {
            var lines = rows.lines();
            var index = rows.index;
            var first = offset < lines.size() ? index.tables.get(lines.get(offset)) : null;
            // 物理页高下先量出浮表和已吸收侧文的联合占用。得到暂定栏底后须以新净空重新试放。
            if (first != null && !first.previous() && endnotes == null && columns.count() > 1 && columns.balance()) {
                var original = lines.get(offset);
                var candidate = floatTable(index, first, lines, offset, offset, columnWidth(),
                        columnPaper.textHeight(capacity()), offset > 0, false, original);
                if (candidate instanceof FloatingTables.Combined combined) {
                    var trial = new BodyIndex.Trial(index, combined);
                    rows = new PageRows(trial.index, trial);
                }
            }
            var result = balancedLimits(rows, offset, endnotes);
            if (result == null) return;
            columnLimit = Math.min(limit, result.bottom());
            gapLimit = result.gapBottom();
            skipFirstColumn = result.skipFirstColumn();
        }

        private ColumnBalance.Wrapping trialWrapping(Window state, boolean wholeLines) {
            return new ColumnBalance.Wrapping(state, this::trialWrap, wholeLines);
        }

        // 试排只投影后段自己的锚点。跨段回绕由正式落页确定，候选索引不含后续预放图。
        private RowGroups.Projection following(BodyIndex.Trial trial, int first, float at, float prior, float before)
                throws IOException {
            var index = trial.index;
            var groups = new RowGroups(trial, index);
            int block = index.binding(trial.get(first)).block();
            var wrap = reflow(index, block, trial, first, columnWidth(), at, prior,
                    TextGap.line(before, prior, null), keep(groups, first, first));
            if (wrap.replacement() == null || wrap.pictures().isEmpty() || wrap.prior() > 0) return null;
            for (var pic : wrap.pictures()) {
                if (pic.bottom() > bodyLimit() + .01f || !pic.drawing().anchor().y().relative().equals("paragraph"))
                    return null;
            }
            groups.replace(first, wrap.replacement());
            return new RowGroups.Projection(groups.at(first), wrap.pictures());
        }

        // 侧绕避让增加正文实际占高。随段落定位的图底只要求容得下，不直接推进后面的文字。
        private ColumnBalance.Wrap trialWrap(Window state, BodyIndex index, Band source, Band line, Keep keep,
                                              float before, int col, float at, float after, float limit, RowPlacement.Lane lane,
                                              boolean entered) throws IOException {
            var measured = index.binding(source);
            var lineSpace = AnchorLineSpace.of(line, measured);
            var block = index.sideStart(measured, false, entered);
            var paragraph = block == null || !index.pending(block) ? null : (Paragraph) index.blocks.get(block);
            var positions = positions(lineSpace.text().box(), before, col, at, after, limit, paragraph);
            var pending = positions.regions();
            var extent = index.row(source);
            if (extent != null) {
                var row = rowWindow(state, extent.inColumn(columnPaper, columns, replay.cursor(physical, col), null), lane,
                        line, keep, before, pending, col, at, after, limit, false);
                return ColumnBalance.Wrap.table(row, pending);
            }
            float skip = clearance(state, pending, lineSpace, keep, before, col, at, after, limit, 0);
            float width = columns.width(columnPaper, col);
            float origin = at + skip + Math.min(after, before);
            var zones = state.textZones(col, at, index.wrapsMargins(measured));
            float side = PageExclusions.sideGap(zones, width, origin + lineSpace.paid().height(),
                    lineSpace.text().box().height() + Math.max(0, before - after),
                    line.box().leadingBelow(), index.legacy);
            float minimum = 0;
            var projected = SidePlacement.Projection.EMPTY;
            if (paragraph != null) {
                var placement = sidePlacement(state, columnPaper, col, width, limit);
                float first = at + before + skip + side;
                var space = new ParagraphPlan.Space(width, zones, first, 0, limit);
                projected = placement.project(index, measured, paragraph, line, positions, origin, first, List.of(),
                        new SidePlacement.Trial(space, target -> resume(index, measured, target, paragraphHeight(index)),
                                list -> rowNotes(columnPaper, list, pending, limit)));
                minimum = placement.required(projected.pictures(), index, block, at, before, limit - first);
            }
            return ColumnBalance.Wrap.text(lineSpace, skip, side, minimum, pending, projected);
        }

        private ColumnBalance.Limits balancedLimits(PageRows rows, int offset, Endnotes endnotes) throws IOException {
            var index = rows.index;
            var lines = rows.lines();
            // noColumnBalance 约束连续分节，现代版正文进入尾注时仍然均分。
            if (columns.count() == 1 || !columns.balance() && endnotes == null || offset >= lines.size()) return null;
            boolean body = endnotes != null && offset < endnotes.start(lines.size());
            // nextColumn 沿用已提交的栏组。进入独立尾注区前不能把同页前节和后节分开均分。
            if (body && column > 0) return null;
            int end = body ? endnotes.start(lines.size()) : lines.size();
            // 旧兼容模式下，紧接连续分节的手动分页要独占最后一栏。
            // 若前面的栏装不下正文，仍按整页高度排版，末栏分页照常生效。
            boolean reserved = index.legacy && lines.get(end - 1).advance() == Break.PAGE;
            // nextColumn 从实际进入的栏试排。已经结束的前栏不得再次提供行宽或容量。
            int count = columns.count() - column - (reserved ? 1 : 0);
            if (count < 2) return null;
            float low = 0, high = Math.min(columnLimit, bodyLimit()) - columnArea.base();
            boolean paragraphs = index.blocks.stream().allMatch(Paragraph.class::isInstance);
            boolean notesReady = body || !index.legacy && (paragraphs || index.tablesPlaced(exclusions));
            boolean anchored = false;
            Window fixed = null;
            var preview = foot.preview();
            for (int i = offset; i < end; i++) {
                Band band = lines.get(i);
                if (band.pageAfter() && !(reserved && i == end - 1)
                        || band.pageBefore() || band.repeat() != null) return null;
                if (!band.box().notes().isEmpty()) {
                    // 纯正文可按重排后的行绑定图与注。表格须已在纸面落位，不能把浮表或待拆表当作整行。
                    if (!notesReady) return null;
                    var plan = footnotes(band.box(), columnPaper);
                    if (plan != Footnotes.NONE) {
                        float footSpace = preview.add(plan);
                        high = Math.min(high, foot.ceiling(footSpace) - columnArea.base());
                    }
                }
                low = Math.max(low, band.fitHeight());
                anchored |= !band.box().wraps().isEmpty();
                var frame = FramedParagraphs.wrapping(band.box());
                if (frame == null) continue;
                anchored |= frame.followsText() || !frame.frame().fullLine();
                // 能均栏的候选必定包含余下的纸面框。按纸面位置预留一次，锚点之前的行也要避让。
                if (!frame.followsText()) {
                    if (fixed == null) fixed = window().trial();
                    fixed.sides().commit(frame, column, 0);
                }
            }
            if (low >= high) return null;
            boolean wholeGrid = !index.legacy && !index.hasSideWrap && endnotes == null
                    && paragraphs
                    && index.blocks.stream().anyMatch(b -> b instanceof Paragraph p && p.style().grid() > 0);
            boolean wraps = anchored || !obstacles.isEmpty() || exclusions.reachesStart()
                    || !marginZones.isEmpty()
                    || index.hasSideWrap
                    && index.blocks.stream().anyMatch(b -> b instanceof Paragraph p && p.sideWrap());
            var wrapping = fixed == null && !wraps ? null :
                    trialWrapping(fixed == null ? window() : fixed, !wraps);
            var balance = new ColumnBalance(columns, columnPaper, column, columnArea, capacity(), gap, columnArea.base() > start,
                    PdfFlow.this::resume, wrapping, null);
            boolean capAfter = index.legacy && !reserved && endnotes == null && columns.uniformWidth();
            return balance.fit(rows, offset, end, count, low, high, wholeGrid, capAfter);
        }

        // 初排和定稿分别在页域上下文里度量，正文首行保持正文的域语义。页脚的原点依赖最后接纳的
        // 行数，调整容量时重新投影本页所有锚点和排除区，不能只在原有绘制盒外追加文字。
        private PdfMargin.Pair margins(PdfMargin.Pair trial, float reserve) throws IOException {
            if (trial != null && !trial.reflow()) return trial.resize(paper, reserve);
            try (var sheet = fields.inputs.onSheet(oddSide);
                 var marginFields = fields.margin(paper, titles, section.chapter() != null,
                         f -> f.pageValue(number, format, 0, ""))) {
                PdfMargin.Measure layout = (above, height) -> margin(section.margin(above, first, number), above, height);
                return trial == null ? PdfMargin.Pair.initial(paper, layout) : trial.resize(paper, reserve, layout);
            }
        }

        // 首张纸还没有正文行框，只有页边内容装不下时才试排。首行上的脚注可整体延迟，
        // 是否放得下由脚注试排决定。真正的续注页已传入分隔线和首条注释的最小占高。
        private float firstHeight(Band line) throws IOException {
            if (line == null && !section.body().isEmpty()) {
                var first = Lists.first(section.body());
                if (!(first instanceof Paragraph) || first.positionedFrame() != null) return 0;
                var rows = bands(List.of(first), columns.width(paper, 0), paper.textHeight());
                if (!rows.isEmpty()) line = Lists.first(rows);
            }
            if (line == null || line.box().height() <= 0) return 0;
            return line.box().height() + Math.max(0, line.bottomReserve());
        }

        // 页眉和页脚中的表格以所在段为锚点，浮动行不计入页边距。先定普通文字高度，
        // 再从页底反推页脚原点。新版还要把与表格相交的页眉、页脚文字绕到两侧。
        private PdfMargin margin(List<Block> blocks, boolean header, float available) throws IOException {
            float width = paper.textWidth(), height = paper.height();
            boolean pageFooter = !header && !section.legacy();
            if (!hasMarginWrap(blocks, header, pageFooter)) {
                var sources = new PdfMargin.Sources(blocks.size());
                var lines = bands(blocks, width, height, text, sources, null, 0);
                return PdfMargin.rows(lines, available, sources);
            }
            // 将图形从文字中取出，按原始段落位置绘制，避免文字绕排时带动自己的锚点。
            record Graphic(Drawing drawing, float x, int index) {}
            var pictures = new ArrayList<Graphic>();
            var flow = new ArrayList<>(blocks);
            record Anchor(Table table, Box rows, float width, float x, int index) {}
            var anchors = new ArrayList<Anchor>();
            record Frame(int end, Band band, FramedParagraphs wrap) {}
            var frames = new java.util.LinkedHashMap<Integer, Frame>();
            for (int i = 0; i < blocks.size(); i++) {
                var block = blocks.get(i);
                if (block.positionedFrame() != null || BodyIndex.marginFrame(block)) {
                    int end = block.positionedFrame() == null ? i + 1 : block.positionedFrame().end(blocks, i);
                    var band = paragraphFrame(blocks.subList(i, end), width, height, false);
                    var group = (FramedParagraphs) band.box().painter();
                    frames.put(i, new Frame(end, band, BodyIndex.marginFrame(block) ? group : null));
                    i = end - 1;
                } else if (block instanceof Table t && t.position() != null) {
                    var grid = tables.widths.grid(t, width, height, null);
                    float extent = grid.width();
                    var rows = stack(tables.layout(t, width, height, 0, null, grid, 0, 0));
                    anchors.add(new Anchor(t, rows, extent, t.offset(paper, paper.left(), extent), i));
                } else if (blocks.get(i) instanceof Paragraph p && !p.style().floatingFrame()) {
                    var selected = text.select(p);
                    var items = new ArrayList<Inline>();
                    for (var item : selected.inlines()) {
                        if (marginPicture(item, header, pageFooter)) {
                            // 页眉页脚文本框自适应后，实际外框和绕排范围都按排完文字的高度计算。
                            var d = textBoxes.fit(((DrawingRun) item).drawing(), width, height);
                            float left = paper.left();
                            float x = AnchorPosition.horizontal(d, paper, oddSide, left, width, left, p.style()) - left;
                            pictures.add(new Graphic(d, x, i));
                        } else items.add(item);
                    }
                    flow.set(i, selected.withInlines(items));
                }
            }

            var sizing = new PdfMargin.Header(paper, header && !section.legacy()
                    && pictures.stream().anyMatch(pic -> pic.drawing().anchor().y().relative().equals("margin")));
            float[] starts = new float[blocks.size()];
            float[] ends = new float[blocks.size()];
            float[] anchorStarts = starts;
            var previous = PdfMargin.Projection.EMPTY;
            float anchoredHeight = 0;
            for (int pass = 0; ; pass++) {
                var ordinary = new ArrayList<Band>();
                var sources = new PdfMargin.Sources(blocks.size());
                float y = 0, gap = 0;
                for (int i = 0; i < blocks.size(); i++) {
                    sources.startBlock(i, ordinary.size());
                    starts[i] = y + gap;
                    var block = flow.get(i);
                    List<Band> lines;
                    var frame = frames.get(i);
                    if (frame != null) {
                        lines = List.of(frame.band());
                        i = frame.end() - 1;
                    } else if (block instanceof Table t && t.position() != null) continue;
                    else if (block instanceof Paragraph p && !p.style().floatingFrame()) {
                        float before = before(p, blocks, i);
                        var rows = text.layout(fit(p, width, height), width, height, before, after(p, blocks, i),
                                false, previous.text(), y + Math.max(before, gap), Math.max(0, before - gap));
                        lines = bordered(p, rows, blocks, i, width, previous.text());
                    } else if (header && block instanceof Table t && !previous.text().isEmpty()) {
                        var grid = tables.widths.grid(t, width, height, null);
                        lines = tables.layout(t, width, height, 0, null, grid, 0, 0);
                        if (!lines.isEmpty()) previous.placeTable(i, t, lines, width, grid.width(), y, gap);
                    } else lines = bands(List.of(block), width, height);
                    ordinary.addAll(lines);
                    for (var line : lines) {
                        y += line.gapAfter(gap) + line.box().height();
                        gap = line.after();
                    }
                    ends[i] = y;
                }
                float room = anchoredHeight > 0 ? anchoredHeight + paper.footer() : available;
                var slice = PdfMargin.rows(ordinary, room, sources);
                float occupied = anchoredHeight > 0 ? anchoredHeight : sizing.height(slice.box().height(), pass == 0);
                float top = header ? paper.header() : PdfMargin.footerTop(paper, occupied);
                float bodyTop = header ? sizing.bodyTop(occupied, pass == 0) : paper.top();
                float lift = 0;
                var objects = new PdfMargin.Anchors();
                for (var entry : frames.entrySet()) {
                    var group = entry.getValue().wrap();
                    int index = entry.getKey();
                    if (group != null && slice.acceptsBlock(index)) {
                        var zone = group.zone(paper, paper.left(), width, top + starts[index], oddSide);
                        objects.frame(zone.translated(0, -top));
                    }
                }
                for (var a : anchors) {
                    float at = starts[a.index()];
                    if (at > room || !slice.acceptsBlock(a.index())) break;
                    var axis = a.table().position().y();
                    float dy = axis.position(a.rows().height(), height, paper.top(), paper.bottom(), top + at) - top;
                    var zone = tableZone(a.table(), a.x(), dy, a.width(), a.rows().height());
                    objects.table(new Placed(a.rows(), a.x(), dy), zone, a.index(), axis.relative().equals("text"));
                    if (pageFooter && anchoredHeight == 0 && axis.relative().equals("page")) {
                        lift = Math.max(lift, PdfMargin.footerLift(zone, width, occupied));
                    }
                }
                // 后段以负偏移把图形放到表格旁时，避让后的表格不能反过来带动图形再向下移。
                if (header && pass == 0 && !pictures.isEmpty()
                        && flow.stream().anyMatch(b -> b instanceof Table t && t.position() == null))
                    anchorStarts = starts.clone();
                for (var pic : pictures) {
                    var axis = pic.drawing().anchor().y();
                    float at = header && axis.offset() < 0 ? anchorStarts[pic.index()] : starts[pic.index()];
                    if (at > room || !slice.acceptsBlock(pic.index())) break;
                    var d = pic.drawing();
                    float dy = AnchorPosition.vertical(d, paper, bodyTop, paper.bottom(), top + at) - top;
                    var zone = objects.picture(d, pic.x(), dy, header, width);
                    if (pageFooter && anchoredHeight == 0 && axis.relative().equals("page")
                            && flow.get(pic.index()) instanceof Paragraph p) {
                        lift = Math.max(lift, PdfMargin.footerLift(paper, text, p, d, zone, at, ends[pic.index()], occupied));
                    }
                }
                if (lift > .01f && occupied + lift <= available && pass < 3) {
                    anchoredHeight = occupied + lift;
                    previous = PdfMargin.Projection.EMPTY;
                    continue;
                }
                if (!section.legacy() && pass < 3) {
                    var projected = objects.projected(width);
                    if (!projected.equals(previous)) {
                        previous = projected;
                        continue;
                    }
                }
                return slice.placed(paper.left(), top, occupied, objects);
            }
        }

        boolean used() { return !content.isEmpty() || !foot.isEmpty(); }
        float capacity() { return limit - start; }
        float paragraphHeight(BodyIndex index) { return index.paragraphHeight(columnPaper, capacity()); }
        // 整页的垂直对齐和页下注使用实收下沿。随栏注单独检查本栏的连续净空。
        float bodyEnd() { return Math.max(exclusions.tableEnd(), Math.max(columnBottom, y + gap)); }

        // 随栏注还须在本栏的浮表间寻找连续净空。整页注以各栏和独立表的实收下沿为准。
        float noteRoom(Footnotes plan) {
            if (!columnFootnotes()) return foot.room(bodyEnd());
            float end = y + gap;
            return plan.format().column(exclusions, columnLeft()).room(end, foot.room(end));
        }

        RowNotes rowNotes(Paper source, List<FloatingPicture> pictures, List<Region> pending, float windowBottom) {
            float previous = columnFootnotes() ? Float.NEGATIVE_INFINITY : exclusions.tableEnd();
            if (column > 0 && !columnFootnotes()) previous = Math.max(previous, columnBottom);
            return new RowNotes(foot, section.legacy(), bodyLimit(), windowBottom, columnBottomLimit() < limit,
                    previous, (notes, calls) -> footnotes(notes, source, calls, pictures, pending));
        }

        private FootnoteArea noteBounds(Paper source) {
            return foot.bounds(noteWidth(source));
        }

        float noteWidth(Paper source) {
            return columnFootnotes() ? columnWidth() : foot.width(source.textWidth());
        }

        float columnBottomLimit() { return columnBottomLimit(column); }

        private float columnBottomLimit(int col) { return foot.bodyBottom(columnArea.bottom(col, columnLimit)); }

        float bodyLimit() { return bodyLimit(column); }

        private float bodyLimit(int col) {
            if (foot.isEmpty()) return columnBottomLimit(col);
            return foot.bodyBottom(Math.min(columnLimit, noteTop()));
        }

        private float noteTop() {
            float top = foot.ceiling(foot.height());
            return columnFootnotes() ? foot.format().column(exclusions, columnLeft()).latest(top, foot.height()) : top;
        }

        AnchorPosition.Frame anchors(Paper current) {
            return new AnchorPosition.Frame(current, oddSide, start, limit, footerZones);
        }

        private TopBottomWrap.Positions positions(Box box, float before, int col, float at, float after,
                                                  float bottom, Paragraph paragraph) {
            if (box.wraps().isEmpty()) return TopBottomWrap.Positions.EMPTY;
            return wrap(bottom).positions(anchors(columnPaper), box, col, at + Math.min(after, before),
                    Math.max(0, before - after), paragraph);
        }

        TopBottomWrap wrap(float bottom) {
            return new TopBottomWrap(columns, columnPaper, columnTop(), bottom, section.legacy());
        }

        TopBottomWrap.Plan previousText(BodyIndex index, List<Band> lines, int at, Integer block,
                                        List<Region> pending, float before) throws IOException {
            if (!obstacles.isEmpty() || !foot.isEmpty() || !footerZones.isEmpty() || !marginZones.isEmpty()
                    || section.columns() != columns || exclusions.hasReservations(column) && exclusions.picturesEmpty()) return null;
            TopBottomWrap.Rewrap rewrap = null;
            if (!exclusions.picturesEmpty()) {
                if (block == null || columns.count() != 1) return null;
                for (var pic : exclusions.placed()) {
                    String axis = pic.drawing().anchor().y().relative();
                    if (pic.block() >= block || !axis.equals("page") && !axis.equals("margin")) return null;
                }
                var zones = exclusions.placed().stream().map(pic -> pic.inColumn(columnLeft())).toList();
                rewrap = (line, top) -> rewrapSide(index, line, top, zones);
            }
            return wrap(bodyLimit()).project(content, lines, at, new TopBottomWrap.Cursor(column, y, gap),
                    before, pending, rewrap, index, block);
        }

        // 移入侧绕区时仅接受等高单行。宽度改变引起换行时，已有内容留页，锚点重试。
        Box rewrapSide(BodyIndex index, Band line, float top, List<TextWrap.Exclusion> zones) throws IOException {
            float bottom = top + line.box().height();
            if (zones.stream().noneMatch(z -> z.top() < bottom && z.bottom() > top)) return line.box();
            var block = index.wrapStart(line);
            if (block == null || index.count(block) != 1) return null;
            float height = paragraphHeight(index);
            var p = fit(bodyText.select((Paragraph) index.blocks.get(block)), index.tableWidth, height);
            p = p.withInlines(p.inlines().stream().filter(item ->
                    !(item instanceof DrawingRun run && run.drawing().sideWrap())).toList());
            var rows = bodyText.layout(p, index.tableWidth, height, line.before(), line.after(), false, zones, top);
            if (rows.size() != 1) return null;
            var box = Lists.first(bordered(p, rows, index.blocks, block, index.tableWidth, zones)).box();
            return Math.abs(box.height() - line.box().height()) <= .01f ? box : null;
        }

        void commit(TopBottomWrap.Plan plan) {
            if (!plan.rows().isEmpty()) {
                content.clear();
                content.addAll(plan.rows());
            }
            columnBottom = Math.max(columnBottom, plan.previousBottom());
            if (column == plan.column()) y = plan.y();
            else enterColumn(plan.column(), plan.y(), plan.y() == columnArea.top(plan.column()) ? 0 : gap);
        }

        Keep keep(RowGroups groups, int i, int columnStart) throws IOException {
            var lines = groups.lines;
            if (obstacles.isEmpty() || !lines.get(i).keepNext() || groups.continuing(i)) return Keep.NONE;
            var group = groups.forPage(columnPaper, capacity()).entry(i, columnStart);
            return groups.insideBlock(i, group) || group.height() > capacity()
                    ? Keep.NONE : Keep.of(lines, i, group, group.height());
        }

        private void acceptObstacles(BodyIndex index, RowPlacement.Start start, List<Region> regions,
                                     SidePlacement.Origin sideOrigin, List<FloatingPicture> pictures) throws IOException {
            if (start != null && start.header() != null) {
                var header = start.header();
                add(start.line().repeat(), header.skip(), header.shift(), 0);
            }
            if (!regions.isEmpty() || !pictures.isEmpty()) {
                fixed.observe(content, columnPaper, columns, regions, pictures);
                obstacles.addAll(regions);
            }
            exclusions.accept(sideOrigin);
            commitPictures(index, pictures, null);
        }

        private PageRows.Column rowColumn(RowPlacement.Start entry) {
            float origin = entry == null || entry.header() == null ? y : entry.top();
            return new PageRows.Column(columnPaper, y, gap, origin, bodyLimit() - origin,
                    content.isEmpty() && !foot.isEmpty(), column > 0 && columnArea.base() > start);
        }

        private Window window() {
            return new Window(obstacles, exclusions, marginZones);
        }

        private float clearance(Window state, List<Region> pending, AnchorLineSpace line, Keep keep, float before,
                                int column, float y, float gap, float bottom, float prior) {
            pending = state.sides().withCoverage(column, pending);
            if (pending.isEmpty() && state.obstacles().isEmpty()) return 0;
            return line.remaining(wrap(bottom), state.obstacles(), pending, keep, before, column, y, gap, prior);
        }

        private RowPlacement.Trial rowTrial(Window state, BodyIndex.RowAhead ahead, PdfTables.RowExtent row,
                                             RowPlacement.Lane lane, Band line, Keep keep, float before,
                                             List<Region> pending, float top, float bottom, boolean pageStart) {
            if (row == null) return new RowPlacement.Trial(state, RowPlacement.free(0, bottom), null);
            return RowPlacement.trial(state, ahead, deferred, column, top + before, bodyLimit(),
                    fixed.project(state, row, ahead, replay, physical),
                    w -> rowWindow(w, row, lane, line, keep, before, pending, column, top, gap, bottom, pageStart));
        }

        // 表格保持原列宽，只避开与本行相交的环绕区。正文以本栏为原点，页眉页脚以纸张为原点。
        // 旧版中正文先避让通栏页眉，文字锚点上的显式浮表偏移仍相对避让前的坐标。
        float headerClearance() {
            float top = start;
            for (var zone : marginZones) {
                var z = zone.across(paper.left(), paper.textWidth());
                if (z.top() <= top && z.left() < paper.left() + 18 && z.right() > paper.left() + paper.textWidth() - 18)
                    top = Math.max(top, z.bottom());
            }
            return top - start;
        }

        RowPlacement.Start atColumnStart(Band source, PdfTables.RowExtent extent, RowPlacement.Lane lane) throws IOException {
            source = tables.forSheet(source, oddSide);
            // 注区只缩短当前正文余量。可在完整栏内重放的表头仍与首行同进退。
            float limit = section.legacy() ? bodyLimit() : columnLimit;
            var trial = RowPlacement.Start.headerTrial(source, section.legacy());
            var state = window();
            var header = trial == null ? null : rowWindow(state, extent, lane,
                    trial, Keep.NONE, 0, List.of(), column, y, gap, limit, false);
            var placed = RowPlacement.Start.measure(source, y, lane, header, state);
            if (section.legacy() || header == null || header.skip() == 0) return placed;
            // 新版优先在图下连续放置表头和首片。脚注或栏底使图下容不下首片时，
            // 改在当前图上方试切。首片一旦选定，正式排版使用同一窗口。
            var cuts = state.earlier(column, y, y + header.skip());
            if ((header.alternative() == null && cuts.isEmpty()) || fitsStart(placed)) return placed;
            // 合并侧绕及上下环绕的候选，按从近到远的顺序，每条上沿只试一次。
            // 侧绕保留本次求出的对齐区。上下环绕需先排除同一上沿起的整宽障碍，再按缩短的窗口定位。
            var windows = new java.util.TreeMap<Float, RowPlacement>();
            for (var candidate = header.alternative(); candidate != null; candidate = candidate.alternative())
                windows.put(candidate.bottom(), candidate);
            for (float edge : cuts) windows.put(edge, null);
            for (var entry : windows.descendingMap().entrySet()) {
                float edge = entry.getKey();
                var prior = state.before(edge);
                var above = entry.getValue();
                if (above == null) above = rowWindow(prior, extent, lane, trial, Keep.NONE, 0,
                        List.of(), column, y, gap, Math.min(limit, edge), false);
                var earlier = RowPlacement.Start.measure(source, y, lane, above, prior);
                if (fitsStart(earlier)) return earlier;
            }
            return placed;
        }

        private boolean fitsStart(RowPlacement.Start start) throws IOException {
            if (start.header() == null) return false;
            float bottom = start.bottom(bodyLimit());
            var notes = rowNotes(paper, List.of(), List.of(), bottom);
            var offer = notes.first(start.line(), bottom - start.top());
            if (offer == null) return false;
            if (offer.plan() == Footnotes.NONE) return true;
            // 行片只能占图上方，脚注仍按整页落位。不能因缩短正文窗口而忽略图对注区的遮挡。
            var bounds = offer.plan().format().bounds();
            float height = foot.projectedHeight(offer.plan());
            float end = foot.bottom(height);
            return obstacles.stream().noneMatch(r -> r.drawing() != null && r.top() < end
                    && r.bottom() > end - height + .01f && r.crosses(bounds.left(), bounds.width()));
        }

        private RowPlacement rowWindow(Window state, PdfTables.RowExtent row, RowPlacement.Lane tableLane, Band line, Keep keep,
                                       float before, List<Region> pending, int col, float top, float after, float bottom,
                                       boolean pageStart) {
            var space = AnchorLineSpace.of(line, null);
            RowPlacement.Clearance above = at -> clearance(state, pending, space, keep,
                    before, col, at - before, after, bottom, 0);
            // 重复表头在此定稿。即使没有侧绕、无需追踪行的横向范围，也要避开目标栏的整宽障碍。
            if (row == null) return RowPlacement.free(above.above(top + before), bottom);
            return state.row(row, tableLane, col, top <= columnArea.top(col) + .01f,
                    top + before, line, bottom, above,
                    RowPlacement.Scope.of(state, row, columnFootnotes(), pageStart && pending.isEmpty()));
        }

        private PlacementTrials.Area area(float at) {
            return new PlacementTrials.Area(first, oddSide, column, columnLeft(), columnWidth(), columnTop(), at,
                    bodyLimit(), gap, columnBottom, marginZones, exclusions.zones(column), obstacles);
        }

        private float columnWidth() { return columns.width(columnPaper, column); }

        private float columnLeft() {
            return columns.left(columnPaper, column);
        }

        private PdfTables.RowExtent rowExtent(PdfTables.RowExtent row, Band remainder) {
            return row == null ? null : row.inColumn(columnPaper, columns, tableCursor(), remainder);
        }

        private FixedWrapPlan.Cursor tableCursor() { return replay.cursor(physical, column); }

        private void acceptTable(Section owner, PageExclusions.TablePlacement candidate) {
            var area = exclusions.commit(candidate, content);
            if (area == null) return;
            fixed.observe(section, owner, columnPaper, content, area, replay.at(physical));
            tableCursor().land(area.slice());
        }

        void commitPictures(BodyIndex index, List<FloatingPicture> pictures, Integer moved) {
            for (var at : pictures) {
                if (moved != null && at.block() <= moved) continue;
                addPicture(at);
                index.placed.add(at.drawing().anchor().order());
            }
        }

        void addPicture(FloatingPicture at) {
            exclusions.commit(at, column);
            append(new Placed(Box.positioned(at.drawing()), at.x(), at.y(), 0, column));
        }

        void endMark(Box box, float before) {
            // 合并标记不截短前一段的段后距。无环绕图可以按原稿指定偏移伸入页边距或纸外。
            content.add(new Placed(box, columnLeft(), y + before, Math.max(0, before - gap)));
            y = bodyLimit();
            gap = 0;
        }

        private boolean foregroundMargins() {
            return Section.marginForeground(section.margin(true, first, number))
                    || Section.marginForeground(section.margin(false, first, number));
        }

        float blankAbove(BodyIndex index, List<Band> lines, int i, int block, float top) {
            if (section.verticalBody() || foregroundMargins()) return 0;
            float from = InlineDrawing.blankStart(index, lines, i, block, content, column, top);
            if (from >= top) return 0;
            float edge = Math.max(from, Math.max(start, paper.header() + header.height()));
            return window().freeAbove(column, section.legacy(), edge, top);
        }

        private int append(Placed part) {
            content.add(part);
            return content.size() - 1;
        }

        void add(Box box, float gap) { add(box, gap, 0, 0); }

        int add(Box box, float gap, float dx, float dy) { return add(box, gap, dx, dy, 0); }

        int add(Box box, float gap, float dx, float dy, float clearance) {
            float left = columnLeft() + dx;
            float top = y + gap + dy;
            var frame = FramedParagraphs.wrapping(box);
            if (frame != null) {
                if (frame == upcoming) top = frameOrigin;
                var position = exclusions.commit(frame, column, top);
                fixed.observe(frame, position.area());
                box = frame.shift(box, position.shift());
            }
            int placed = append(new Placed(box, left, top, Math.max(0, gap - this.gap), column, clearance));
            y += gap + box.height();
            return placed;
        }

        PageIndex.Sheet sheet() {
            var marks = new ArrayList<Bookmark>();
            for (var part : content) marks.addAll(part.box().bookmarks());
            for (var end : sectionEnds) marks.addAll(end.marks());
            marks.addAll(foot.completed().bookmarks());
            marks.addAll(foot.box().bookmarks());
            return new PageIndex.Sheet(axes.sheet(section).pageFormat(), number, marks, fields.headings(content));
        }

        String field(Field field) { return pageIndex.value(field, names, physical); }

        void collect(PageFields.Accepted accepted) throws IOException {
            if (parityBlank) return;
            accepted.collect(titles, this::field);
            accepted.collect(header, this::field, true, oddSide);
            for (var part : content) accepted.collect(part.box(), this::field, false, oddSide);
            for (var part : foot.placed(0, 0)) accepted.collect(part.box(), this::field, false, oddSide);
            accepted.collect(footer, this::field, true, oddSide);
        }

        // 不将试排过的形状写入成品。正文与页边的框分别继承其来源的域和东亚间距语义。
        private PageContent finish(PdfChart.Layout charts) throws IOException {
            var result = new PageContent(charts, fonts);
            if (parityBlank) return result;
            var builder = result.new Builder(textBoxes, axes.paper(paper), this::field, warnings);
            try (var sheet = fields.inputs.onSheet(oddSide)) {
                try (var marginFields = fields.finalPage(paper, this::field)) {
                    builder.prepare(header);
                    builder.prepare(footer);
                }
                try (var bodyFields = fields.finalPage(null, this::field)) {
                    for (var part : content) builder.prepare(part.box());
                    for (var part : foot.placed(0, 0)) builder.prepare(part.box());
                }
            }
            return result;
        }

        // 所有分节和续注定稿以后冻结页内坐标。绘制、链接和段尾书签共用同一组偏移。
        PagePlan resolve(PdfChart.Layout charts) throws IOException {
            Map<Drawing, Point> placed = new IdentityHashMap<>();
            for (var region : obstacles) {
                if (region.origin() != null) placed.put(region.drawing(), region.origin());
            }
            var base = anchors(paper);
            if (!foot.isEmpty() && !columnFootnotes()) base = base.withFootnotes(noteTop());
            var frame = axes.frame(base);
            float bottom = bodyLimit();
            var prepared = finish(charts);
            var offsets = justification.resolve(content, frame, bottom, placed, prepared,
                    PageJustification.shift(section, bodyEnd(), bottom, foot));
            float noteLeft = foot.isEmpty() ? foot.left() : foot.format().bounds().left();
            var notes = foot.placed(noteLeft, foot.top(bodyEnd() + offsets.after(content.size()), bottom));
            return new PagePlan(frame, placed, offsets, notes, prepared);
        }

        void draw(PdfCanvas.Resources resources, PagePlan layout) throws IOException {
            try (var canvas = new PdfCanvas(resources, layout.frame(), layout.prepared(), layout.pictures())) {
                // 奇偶分节自动补出的空页计入页数，不显示页眉、页脚和页码。
                if (parityBlank) return;
                canvas.pageBorder(floor.frame());
                boolean separate = first && section.coverBackground() || foregroundMargins();
                if (!separate) header.draw(canvas, paper.left(), paper.header());
                canvas.body(axes, () -> {
                    for (int i = 0; i < content.size(); i++) content.get(i).draw(canvas, 0, layout.offsets().at(i));
                    for (var end : sectionEnds) {
                        float top = end.y() + layout.offsets().after(end.count());
                        for (var target : end.marks()) canvas.bookmark(target.name(), end.x(), top);
                    }
                });
                for (var part : layout.notes()) part.draw(canvas, 0, 0);
                if (separate) canvas.underBody(header, footer);
                else canvas.footer(footer);
            }
        }
    }
}

package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.export.pdf.LineWrap.Indents;
import org.docplum.docx.internal.export.pdf.PdfLayout.Band;
import org.docplum.docx.internal.export.pdf.PdfLayout.Box;
import org.docplum.docx.internal.export.pdf.PdfLayout.CellSpace;
import org.docplum.docx.internal.export.pdf.PdfLayout.LineEnd;
import org.docplum.docx.internal.export.pdf.PdfLayout.LinePosition;
import org.docplum.docx.internal.export.pdf.PdfLayout.Painter;
import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.layout.floating.TextWrap.Clearance;
import org.docplum.docx.internal.layout.floating.TextWrap.Exclusion;
import org.docplum.docx.internal.layout.paragraph.MarkerLayout;
import org.docplum.docx.internal.layout.paragraph.ParagraphMeasure.Context;
import org.docplum.docx.internal.layout.paragraph.ParagraphMeasure;
import org.docplum.docx.internal.layout.paragraph.TabLayout;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.Inline;
import org.docplum.docx.internal.model.Model.LineBreak;
import org.docplum.docx.internal.model.Model.Marker;
import org.docplum.docx.internal.model.Model.Note;
import org.docplum.docx.internal.model.Model.NoteCall;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.Paragraph.DropCap;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.section.Section.LineNumbers;
import org.docplum.docx.internal.model.table.Cell;
import org.docplum.docx.internal.model.text.ParagraphStyle.BottomHyphen;
import org.docplum.docx.internal.model.text.ParagraphStyle.Punctuation;
import org.docplum.docx.internal.model.text.ParagraphStyle;
import org.docplum.docx.internal.model.text.TextStyle.Capitals;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.typography.breaking.HyphenationRules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

import static org.docplum.docx.internal.export.pdf.LineWrap.indents;
import static org.docplum.docx.internal.export.pdf.PdfText.sum;
import static org.docplum.docx.internal.typography.breaking.LineBreakRules.*;
import static org.docplum.docx.internal.typography.breaking.WordSpacing.*;

/** 按已塑形的文字和行内对象断行，确定段落位置后合并同字体的文字操作。 */
final class PdfLines {
    private final PdfFonts fonts;

    private final Writing writing;

    private final boolean interactiveForms;

    private final PageFields fields;

    PdfLines(PdfFonts fonts, boolean interactiveForms, PageFields fields) {
        this(fonts, Writing.NORMAL, interactiveForms, fields);
    }

    Paragraph select(Paragraph p) {
        return p.forForms(interactiveForms);
    }

    private PdfLines(PdfFonts fonts, Writing writing, boolean interactiveForms, PageFields fields) {
        this.fields = fields;
        this.interactiveForms = interactiveForms;
        this.fonts = fonts;
        this.writing = writing;
    }

    PdfLines forCell(Cell cell) {
        return forWriting(cell.writing());
    }

    PdfLines forWriting(Writing mode) {
        return mode.turnEastAsian() ? new PdfLines(fonts, mode, false, fields) : this;
    }

    // 绕排把一行切成几段。段内的文字、图片和公式已换算到同一对齐点，
    // 段间沿这个点拼合，不能在还不知道另一侧行高时把两侧顶边直接贴齐。
    private record LinePart(Box box, float origin, float shareAbove, float objectHeight) {
        LinePart(Box box, float origin) { this(box, origin, 0, 0); }

        static final LinePart EMPTY = new LinePart(Box.EMPTY, 0);

        LinePart append(LinePart next, float x, float y) {
            if (this == EMPTY) return x == 0 && y == 0 ? next : new LinePart(next.box.offset(x, y), next.origin + y);
            float common = Math.max(origin, next.origin + y);
            return new LinePart(box.offset(0, common - origin).overlay(next.box.offset(x, common - next.origin)), common);
        }
    }

    private record Line(Box box, Break advance, float before, BottomHyphen bottom, int nextAtom,
                        int consecutive, boolean clear, float y, boolean constrained, Clearance displaced,
                        boolean continuesFormula) {
        Line(Box box, Break advance, int next, float before, float y) {
            this(box, advance, before, BottomHyphen.ALLOW, next, 0, false, y, false, Clearance.NONE, false);
        }
    }

    private record Initial(Box box, float reserved) {}

    private Initial initial(DropCap cap, float width, float height, float before) throws IOException {
        var text = cap.text();
        var style = text.style();
        var letters = atoms(text, width, height);
        float ink = sum(letters);
        // Word 写回的字号、基线偏移和行距已经包含下沉行数。再次按行数缩放会放大两次。
        var box = line(text, new LinePosition("left", 0, style.rtl()), letters, ink, null, false, 0, style, text.base(), 0, null, null, null).box();
        float extent = ink + cap.gap();
        float dx = cap.margin() ? -extent : 0;
        var painted = box.decorated(Math.max(0, box.height() - before), (canvas, x, y) -> {
            if (style.rule().equals("exact") && ink > 0) {
                // 固定高的首字框要裁去多字组合中伸入下一行的下伸部。
                canvas.clipped(box, x + dx, y - before, x + dx, y - before, ink, box.height());
            } else box.draw(canvas, x + dx, y - before);
        }, 0);
        return new Initial(painted, cap.margin() ? 0 : extent);
    }

    List<Band> layout(Paragraph p, float width, float height, float before, float after, boolean inCell) throws IOException {
        return layout(p, width, height, before, after, inCell, List.of(), 0);
    }

    List<Band> layout(Paragraph p, float full, float height, float before, float after, boolean inCell,
                      List<Exclusion> avoid, float y) throws IOException {
        return layout(p, full, height, before, after, inCell, avoid, y, 0);
    }

    List<Band> layout(Paragraph p, float full, float height, float before, float after, boolean inCell,
                      List<Exclusion> avoid, float y, float preceding) throws IOException {
        return layout(p, full, height, before, after, inCell, avoid, y, preceding, null);
    }

    List<Band> layout(Paragraph p, float full, float height, float before, float after, boolean inCell,
                      List<Exclusion> avoid, float y, float preceding, ParagraphPlan.Trial trial) throws IOException {
        return layout(p, full, height, before, after, inCell, avoid, y, preceding, trial, Float.POSITIVE_INFINITY);
    }

    List<Band> layout(Paragraph p, float full, float height, float before, float after, boolean inCell,
                      List<Exclusion> avoid, float y, float preceding, ParagraphPlan.Trial trial, float limit) throws IOException {
        return layout(p, full, height, before, after, inCell, avoid, y, preceding, trial, limit, false);
    }

    List<Band> layout(Paragraph p, float full, float height, float before, float after, boolean inCell,
                      List<Exclusion> avoid, float y, float preceding, ParagraphPlan.Trial trial, float limit,
                      boolean afterCellFloat) throws IOException {
        // 无须保存断点的整格也要复用分片同一套图文试排。普通文字格照常直接排出行框。
        var space = new ParagraphPlan.Space(full, avoid, y, preceding, limit);
        if (inCell && trial == null && InlineDrawing.canFit(p)) {
            return ParagraphPlan.cell(this, -1, p, height, before, after, space, null, afterCellFloat,
                    ParagraphPlan.Markers.NONE).bands();
        }
        return compose(p, space, height, before, after, inCell, trial, afterCellFloat);
    }

    List<Band> compose(Paragraph p, ParagraphPlan.Space area, float height, float before, float after, boolean inCell,
                       ParagraphPlan.Trial trial, boolean afterCellFloat) throws IOException {
        float full = area.width();
        float y = area.top();
        var avoid = area.obstacles();
        p = select(p);
        var resume = trial == null ? ParagraphPlan.Cursor.START : trial.origin;
        int accepted = resume.line();
        int leading = p.leadingPages();
        p = p.afterPages(leading);
        // 同段正文已经进入下一页，原页的绕排区不再占用新页空间。
        if (leading > accepted) avoid = List.of();
        Initial cap = p.initial() == null ? null : initial(p.initial(), full, height, before);
        if (cap != null && cap.reserved() > 0 && accepted <= leading) {
            avoid = new ArrayList<>(avoid);
            avoid.add(new Exclusion(0, cap.reserved(), y, y + cap.box().height()));
        }
        var shaped = trial == null ? null : trial.shaped;
        if (shaped != null && !shaped.matches(fonts, writing, p)) shaped = null;
        var pictures = trial == null ? null : trial.pictures;
        List<Atom> atoms = shaped == null ? atoms(p, full, height, trial) : shaped.atoms();
        boolean fillCell = interactiveForms && inCell && p.singleInput();
        var anchors = new ParagraphAnchors(p.style(), inCell, area, resume);
        if (shaped == null) anchors.collect(atoms, leading, writing, trial);
        var lines = new ArrayList<Line>();
        for (int i = accepted; i < leading; i++) lines.add(new Line(Box.EMPTY, Break.PAGE, 0, 0, y));
        var style = p.style();
        String horizontal = p.alignment();
        DisplayMath formula = null;
        int latinPrefix = shaped == null ? latinPrefix(style.punctuation(), atoms) : shaped.latinPrefix();
        var hyphens = style.punctuation().hyphenation();
        BitSet cuts = shaped != null ? shaped.cuts() : hyphens == null ? null : hyphenation(atoms, style.punctuation());
        if (trial != null && shaped == null)
            trial.shaped = ParagraphText.capture(fonts, writing, p, atoms, latinPrefix, cuts);
        int consecutive = resume.hyphens();
        int start = resume.atom();
        if (start > atoms.size()) throw new IOException("续排位置超出段落 " + start + "/" + atoms.size());
        var scanner = new LineScanner(fonts, fields, style, atoms, full, height, inCell, fillCell, latinPrefix, cuts);
        Box emptyLine = avoid.isEmpty() ? Box.EMPTY : line(p, new LinePosition(horizontal, 0, style.rtl()),
                List.of(), full, null, false, 0, style, p.base(), 0, null, null, null).box();
        var wrap = new LineWrap(p, atoms, latinPrefix, area.withObstacles(avoid), leading, height,
                fields.inMargin(), this::marker);
        LineWrap.Retry retry = null;
        LinePart partial = LinePart.EMPTY;
        boolean clearAll = resume.clear();
        int lineStart = start;
        do {
            int ordinal = accepted + lines.size();
            boolean first = ordinal == leading && partial == LinePart.EMPTY;
            // 页边文字的段落标记可能远小于首个字。每行应以首字的实际行框试排绕行区。
            Box natural = emptyLine;
            if (fields.inMargin() && wrap.constrained() && partial == LinePart.EMPTY && start < atoms.size()
                    && atoms.get(start).item() instanceof Text && atoms.get(start).glyph() != null && !atoms.get(start).tab()) {
                var firstBox = line(p, new LinePosition(horizontal, 0, style.rtl()), List.of(atoms.get(start)), full, null, false, 0,
                        style, null, 0, null, null, null).box();
                if (firstBox.fitHeight() > natural.fitHeight()) natural = firstBox;
            }
            var choice = wrap.select(new LineWrap.Start(ordinal, start, partial != LinePart.EMPTY, clearAll,
                    y, natural, retry));
            var lane = choice.lane();
            var span = lane.span();
            var retained = choice.retained();
            float left = lane.left(), width = lane.width();
            boolean separate = choice.separate();
            int fitEnd = retained == null ? atoms.size() : retained.end();
            formula = separate ? null : DisplayMath.fit(formula, atoms, start, fitEnd, lane.space(), left, width);
            boolean allowHyphen = cuts != null && (trial == null || trial.allowsHyphen(ordinal))
                    && (hyphens.limit() == 0 || consecutive < hyphens.limit());
            var attempt = scanner.scan(start, lane, retained, formula, separate, allowHyphen);
            if (formula == null && attempt.preferNext()) {
                retry = choice.nextBand();
                continue;
            }
            var cut = attempt.cut();
            int end = cut.end();
            boolean hard = cut.hard(), wrapped = cut.wrapped();
            Break advance = cut.advance();
            boolean page = advance == Break.PAGE;
            var content = attempt.content(choice.marker(), p.base(), anchors.origins());
            var row = content.atoms();
            int markerEnd = content.markerEnd();
            boolean leadingBreak = page && row.isEmpty() && end + 1 < atoms.size();
            var endMark = cut.endMark(p, atoms);
            // 手动换行沿用自动折行的对齐分配，但不改变尾空格、软连字符和行末字号的处理。
            boolean expand = hard && atoms.get(end).item() instanceof LineBreak br && br.justify();
            var placement = formula == null ? new LinePosition(horizontal, left, style.rtl(), content.tabs())
                    : formula.place(row);
            var part = leadingBreak ? LinePart.EMPTY : line(p, placement, row, width,
                    wrapped || expand ? following(atoms, end) : null, !hard && !wrapped, markerEnd,
                    page && end + 1 == atoms.size() ? p.lastLine() : style, endMark, span.x(),
                    partial == LinePart.EMPTY ? style.lineNumbers() : null, attempt.slots(), content.origins());
            // 仅起排首行能消费已有的段前留白。绕排区和续行不再向上借位。
            if (first && !wrap.constrained() && before > 0) before -= Math.min(before, part.shareAbove());
            var box = part.box();
            // 书签留在分栏符所在栏，但不构成正文。使用裁去末尾空格前的进度，保留真实空格和编号。
            if (attempt.emptyColumn() && markerEnd == 0) {
                // 新版仍保留原栏高度，旧版只落书签。
                if (style.punctuation().modern()) box = box.resized(box.height(), box.height());
                else box = row.isEmpty() ? Box.EMPTY : box.resized(0, 0);
            }
            var result = wrap.check(choice, cut, box, part.objectHeight(), inCell ? 0 : after);
            if (result instanceof LineWrap.Retry again) {
                retry = again;
                continue;
            }
            retry = null;
            span = result.span();
            if (first) anchors.firstBand(span, wrap.hasPicture());
            // 续行遇到前一页的通栏对象时，只在原页留出间距。换页后从新页的正文顶端开始。
            // 格内后续段落首行也可能被前一个锚点推低。单列避让量，拆格时才可扣回前页已留出的部分。
            float whole = span.width() == full && partial == LinePart.EMPTY ? span.skip() : 0;
            // 新页栏重排的第一行也按当前障碍重新避让。这段距离属于新行，不能随旧栏的段前距清零。
            boolean continuation = !first && !lines.isEmpty();
            float clearance = continuation || afterCellFloat && leading == 0 ? whole : 0;
            float offset = span.left(full, width, style.rtl());
            if (box != part.box()) part = new LinePart(box, part.origin());
            var composed = partial.append(part, offset, span.skip() - clearance);
            box = composed.box();
            // clear=all 只清除换行符所在行的环绕，新行才遇到的图仍可从侧边排起。
            clearAll = hard && span.width() < full && atoms.get(end).item() instanceof LineBreak br && br.clearAll();
            start = cut.next();
            if (span.next() != null && start < atoms.size() && atoms.get(end).continuesBeside()) {
                var next = wrap.beside(span, start);
                if (next != null) {
                    partial = composed;
                    retry = LineWrap.Retry.beside(next);
                    continue;
                }
            }
            partial = LinePart.EMPTY;
            // MS-DOCX §2.3.7–8。控制已选断点的分页行为，保留手动断词。
            var policy = cut.bottom(style.punctuation().bottomHyphen());
            if (cuts != null) consecutive = !row.isEmpty() && Lists.last(row).code() == '-' ? consecutive + 1 : 0;
            lines.add(new Line(box, advance, clearance, policy, start, consecutive, clearAll, y, wrap.constrained(),
                    whole > clearance ? span.clearance() : Clearance.NONE, formula != null && formula.continues()));
            // 跨过两侧可写区仍算同一行。只有单独占行的编号和段末空行可不消费源字符。
            if (trial != null && start <= lineStart && !separate && start < atoms.size())
                throw new IOException("段落行未消费文字 行 " + ordinal + " 源 " + lineStart + "→" + start + " 栏宽 " + full);
            lineStart = start;
            y += box.height() + clearance;
            // 浮表、图形的绕排区域使用当前页栏坐标，不能越过显式分页或分栏符。
            if (!inCell && advance != Break.LINE) wrap.leaveColumn();
            if (hard && start == atoms.size() && !wrap.hasMarker(accepted + lines.size())
                    && atoms.get(end).opensEmptyLine(style.splitPageMark())) {
                float below = 0;
                // 段末换行后的空行也要避让通栏图，普通换行仍可排在图侧。
                if (wrap.constrained() && atoms.get(end).item() instanceof LineBreak br && br.advance() == Break.LINE)
                    below = wrap.emptyClearance(y, natural, clearAll);
                lines.add(new Line(line(p, new LinePosition(horizontal, wrap.continuationIndent(), style.rtl()), List.of(), width, null, true, 0, style, p.base(), span.x(),
                        style.lineNumbers(), null, null).box(), Break.LINE, start, below, y));
            }
        } while (start < atoms.size() || wrap.hasMarker(accepted + lines.size()));

        var bands = new ArrayList<Band>();
        float capRemaining = cap == null ? 0 : accepted == 0 ? cap.box().height() : resume.dropCap();
        for (int i = 0; i < lines.size(); i++) {
            int ordinal = accepted + i;
            boolean last = i == lines.size() - 1;
            // 旧版单元格按剩余空间拆行，行级 cantSplit 与 keepNext 由表格处理。
            boolean modern = style.punctuation().modern();
            var current = lines.get(i);
            boolean keep = last ? (!inCell || modern) && style.keepNext() && (modern || accepted + lines.size() - leading == 1 || style.keepLines())
                    : (!inCell || modern) && (current.continuesFormula() || style.keepLines()
                    || style.widowControl() && (ordinal == leading || i == lines.size() - 2));
            Box body = current.box();
            if (pictures != null)
                body = pictures.line(body, current.displaced().height(), atoms, trial.end().atom(), current.nextAtom(),
                        lines.size() == 1 && !current.constrained());
            if (cap != null) {
                capRemaining -= body.height() + current.before();
                // 首字与绕排的正文共同分页。正文很短时为下一段保留首字未占完的高度。
                if (capRemaining > .01f) keep = true;
                float extent = last ? body.height() + Math.max(0, capRemaining) : body.height();
                if (ordinal == leading) body = cap.box().overlay(body);
                body = body.resized(extent, body.leadingBelow());
            }
            body = anchors.attach(body, current.nextAtom(), current.advance(), ordinal == leading, last, after);
            if (trial != null) {
                var cursor = new ParagraphPlan.Cursor(current.nextAtom(), ordinal + 1, anchors.region(), anchors.consumed(),
                        current.consecutive(), current.clear(), Math.max(0, capRemaining));
                trial.append(cursor, current.bottom(), current.y(), current.constrained(), current.displaced());
            }
            // 连续的段首分页只跨页。段前距由紧邻首个行框的最后一个分页符带入新页。
            float gap = (ordinal == Math.max(0, leading - 1) ? before : 0) + (inCell ? 0 : current.before());
            var cellSpace = inCell ? CellSpace.of(current.before(), 0) : CellSpace.NONE;
            var end = !last && current.advance() == Break.LINE
                    ? new LineEnd(style.widowControl(), current.bottom()) : LineEnd.FREE;
            bands.add(new Band(body, gap, last ? after : 0,
                    ordinal == 0 && style.pageBefore(), current.advance(), keep && current.advance() == Break.LINE,
                    null, null, null, 0, cellSpace, end));
        }
        return bands;
    }

    // 按原词求断点，再映射回字形。相邻 run 可以组成一词，但不能从字形簇内部断开。
    private static BitSet hyphenation(List<Atom> atoms, Punctuation punctuation) {
        var text = new HyphenationRules.Passage();
        int[] offsets = new int[atoms.size()];
        for (int i = 0; i < atoms.size(); i++) {
            var a = atoms.get(i);
            offsets[i] = text.length();
            if (a.item() instanceof Bookmark) continue;
            var rules = a.item() instanceof Text t && !t.noteReference() && a.glyph() != null
                    && !a.glyph().missingSymbol() && !a.glyph().symbol() ? t.style().fonts().hyphenator() : null;
            if (a.shape() != null) text.append(a.shape().logical(), rules);
            else if (rules != null && a.item() instanceof Text t && t.style().caps() == Capitals.REDUCED) {
                // 一个原字母可能展开为多个小型大写字形，如 ﬀ → FF，只在源字符边界断词。
                if (i > 0 && atoms.get(i - 1).item() == t) offsets[i] = -1;
                else text.append(t.value(), rules);
            } else text.append(a.noBreakHyphen() ? 0x2011 : a.code() < 0 ? ' ' : a.code(), rules);
        }
        var points = text.breaks(punctuation.hyphenation().capitals(), punctuation.modern());
        if (points.isEmpty()) return null;
        BitSet result = new BitSet();
        for (int i = 1; i < offsets.length; i++) {
            if (offsets[i] >= 0 && points.get(offsets[i])) result.set(i);
        }
        return result;
    }

    private List<Atom> marker(Marker marker, float width, float height) throws IOException {
        if (marker.isEmpty()) return List.of();
        if (marker.picture() == null) return fonts.text.marker(marker, writing.turnEastAsian());
        var icon = new Atom(InlineDrawing.bullet(marker, width, height));
        return java.util.Collections.nCopies(marker.pictureCount(), icon);
    }

    boolean blockedBy(Paragraph p, float width, float height, Exclusion zone, float at, float bottom)
            throws IOException {
        return LineWrap.blocksStart(p.style(), atoms(p, width, height), width, fields.inMargin(), zone, at, bottom);
    }

    // 同一套断行机会分别量出最长的不可分割片段，以及仅在显式换行处断开的自然行宽。
    ParagraphMeasure.Widths measure(Paragraph p, float available, float height) throws IOException {
        return measure(p, available, height, Context.BODY);
    }

    // 单段自动图文框的空白仍有自然宽度。Word 量空段的段落标记或纯空格段的第一个空格。
    // 这不改变正文的行尾舍空、格内最小宽度或实际绘制内容。
    float frameWidth(Paragraph source, float available, float height) throws IOException {
        var p = select(source);
        var items = atoms(p, available, height);
        if (p.marker().isEmpty() && p.initial() == null
                && items.stream().allMatch(a -> a.item() instanceof Bookmark || a.wordSpace() && a.ignorableSpace())) {
            var style = p.style();
            var first = items.stream().filter(Atom::wordSpace).findFirst();
            float width = first.isPresent() ? (float) first.get().advance(style, null)
                    : fonts.text.paragraphMarkWidth(p.base(), false);
            return indents(style, items).first() + width + style.right();
        }
        return measure(p, available, height, Context.BODY, items).ideal();
    }

    ParagraphMeasure.Widths measure(Paragraph p, float available, float height, Context context) throws IOException {
        // 自动列宽按 Word 缓存的文字断点计算。控件整块的宽度不能挤窄相邻单元格。
        var items = atoms(p.inlines().isEmpty() ? select(p) : p, available, height);
        return measure(p, available, height, context, items);
    }

    private ParagraphMeasure.Widths measure(Paragraph p, float available, float height, Context context,
                                            List<Atom> items) throws IOException {
        boolean inCell = context != Context.BODY;
        var style = p.style();
        // 空列仍由表格收取格边距。只有结束标记或书签时，无正文需要为缩进及编号后的制表位留宽。
        if (inCell && items.stream().allMatch(a -> a.item() instanceof Bookmark)) {
            return new ParagraphMeasure.Widths(0, 0, 0);
        }
        if (inCell && p.marker().isEmpty()) {
            var formula = DisplayMath.measure(items);
            if (formula != null) return formula;
        }
        int latinPrefix = latinPrefix(style.punctuation(), items);
        // 旧版自动列宽只计算整段的共同左缩进，实际排字仍保留首行缩进或悬挂。
        var indent = inCell && !style.punctuation().modern() && p.marker().isEmpty()
                ? new Indents(style.frameLeft(), style.frameLeft()) : indents(style, items);
        float left = indent.first();
        if (!p.marker().isEmpty()) {
            float label = sum(marker(p.marker(), available - left - style.right(), height));
            left = new MarkerLayout(style, p.marker(), left, indent.rest(), label)
                    .place(left, available, 0).body();
        }
        var hyphens = inCell ? style.punctuation().hyphenation() : null;
        var cuts = hyphens == null ? null : hyphenation(items, style.punctuation());
        var boundary = new BreakCursor<Atom>(style.punctuation());
        boolean modernCell = inCell && style.punctuation().modern();
        // 新版左端越过格界时，行的自然宽包括末尾标记。最短断点与实际换行不变。
        boolean overhang = modernCell && left < 0;
        double line = left, word = left, minimum = 0, ideal = 0, widest = 0, unit = 0, end = 0;
        for (int i = 0; i < items.size(); i++) {
            var a = items.get(i);
            if (a.item() instanceof Bookmark) continue;
            if (a.hardBreak()) {
                boundary.reset();
                if (overhang && end > 0) ideal = Math.max(ideal, end + fonts.text.breakMarkWidth(a.item()));
                overhang = modernCell && indent.rest() < 0;
                line = word = indent.rest();
                end = 0;
                continue;
            }
            if (a.spacingTransparent()) {
                boundary.advance(a);
                continue;
            }
            var prev = boundary.source();
            var measured = boundary.measured();
            // 未解析的 Tab 没有 stop，无法判断它与下一站间能否折行。
            var tab = a.tab() ? TabLayout.measure(style, items, i, (float) line, LineTabs.limit(p, available), available) : null;
            if (tab != null) a = a.positioned(tab);
            boolean newWord = (tab == null || !tab.usesIndent(style, available))
                    && (tab != null && measured != null && tab.separateWidth(measured)
                    || boundary.canBreakBefore(a, i < latinPrefix, fields.inMargin()));
            if (newWord && prev.optionalHyphen()) minimum = Math.max(minimum, word + prev.breakAdvance(measured));
            // 自动列宽只要求能放下相邻断点之间的词段和行末连字符，整词仍参与自然行宽。
            if (!newWord && cuts != null && cuts.get(i) && prev != null && prev.item() instanceof Text t) {
                float dash = fonts.text.autoHyphen(t).width();
                minimum = Math.max(minimum, word + hyphenAdvance(style, dash, between(style, prev, a) + a.width()));
                newWord = true;
            }
            double advance = a.advance(style, measured);
            line += advance;
            if (newWord) word = indent.rest();
            word += newWord ? a.advance(style, null) : advance;
            // 词间空格已累加到 line，后面还有文字时自然计入。行尾的空格是否撑宽单元格
            // 取决于断行规则，与空格上的下划线或底纹无关。绘制仍保留这些装饰。
            boolean occupiesWidth = inCell ? !a.space() || style.punctuation().wrapCellSpaces() : !a.ignorableSpace();
            if (occupiesWidth) {
                minimum = Math.max(minimum, word);
                end = line;
                ideal = Math.max(ideal, line);
                // 必须在词内折行时，每行至少仍应容下一个字形及相应的段落缩进。
                if (measured == null) unit = line;
                else if (a.attached() || sameNoteMark(measured, a)) unit += advance;
                else unit = indent.rest() + a.width() + a.frameAdvance(null);
                widest = Math.max(widest, unit);
            }
            boundary.advance(a);
        }
        if (overhang && end > 0) {
            ideal = Math.max(ideal, end + fonts.text.paragraphMarkWidth(p.base(), context == Context.CELL_END));
        }
        // 有实际输入，即便只剩行尾空格或显式换行，仍需容纳正文起点。
        if (inCell && minimum == 0 && ideal == 0 && widest == 0) {
            minimum = ideal = widest = Math.max(0, left);
        }
        // 新版自动列宽不让负右缩进降低文字所需宽度。实际排字仍允许越过单元格右界。
        float right = modernCell ? Math.max(0, style.right()) : style.right();
        return new ParagraphMeasure.Widths((float) Math.max(0, minimum + right), (float) Math.max(0, ideal + right),
                (float) Math.max(0, Math.min(widest, minimum) + right));
    }

    private List<Atom> atoms(Paragraph paragraph, float width, float height) throws IOException {
        return atoms(paragraph, width, height, null);
    }

    private List<Atom> atoms(Paragraph p, float width, float height, ParagraphPlan.Trial trial) throws IOException {
        return new PdfInlines(fonts, writing, fields, width, height).build(p.inlines(), p.style(), trial);
    }

    PdfText.Label fieldLabel(Text value) throws IOException {
        return fonts.text.fieldLabel(value, writing.turnEastAsian());
    }

    // 分页后才能确定页码。重新测量含域的那一行，包括依赖后文宽度的右对齐制表位和前导符。
    private LineScanner.Content resolve(java.util.function.Function<Field, String> labels, Paragraph p, List<Atom> row,
                                        LinePosition placement, float origin, float width, int markerEnd,
                                        InlineOrigins.Line origins) throws IOException {
        var style = p.style();
        float tabLimit = LineTabs.limit(p, width);
        var resolved = new ArrayList<Atom>(row.size());
        var mapped = origins;
        for (int i = 0; i < row.size(); i++) {
            var atom = row.get(i);
            if (atom.item() instanceof Field f) {
                var label = (PdfText.Label) atom.content();
                for (var part : label.resolve(fonts.text, labels.apply(f)).glyphs())
                    resolved.add(atom.marginNumber() ? part.asMarginNumber() : part);
            } else resolved.add(atom);
            if (origins != null && i == origins.index()) mapped = origins.at(resolved.size() - 1);
        }
        placement.tabs().position(style, resolved, placement.left() + origin, width, markerEnd, tabLimit);
        return new LineScanner.Content(resolved, markerEnd, placement.tabs(), mapped);
    }

    private LinePart line(Paragraph p, LinePosition placement, List<Atom> row, float width, Atom following,
                     boolean lastLine, int markerEnd,
                     ParagraphStyle leadingStyle, TextStyle endMark, float tabOrigin, LineNumbers numbers,
                     PageFields.Slots slots, InlineOrigins.Line origins) throws IOException {
        var vertical = new LineHeight(fonts, writing, p, markerEnd);
        var alignment = new LineAlignment(p, placement, row, markerEnd, following, lastLine);
        var notes = new ArrayList<Note>();
        var bookmarks = new ArrayList<Bookmark>();
        List<PageFields.Use> uses = null;
        Atom previous = null;
        for (int i = 0; i < row.size(); i++) {
            var atom = row.get(i);
            if (atom.item() instanceof Bookmark b) {
                bookmarks.add(b);
                continue;
            }
            if (i >= alignment.measuredEnd()) continue;
            if (atom.item() instanceof NoteCall call && !call.note().end()) notes.add(call.note());
            if (atom.item() instanceof Field field) {
                if (uses == null) uses = new ArrayList<>();
                uses.add(new PageFields.Use(field, (PdfText.Label) atom.content(),
                        slots == null ? Float.POSITIVE_INFINITY : slots.room(field)));
            }
            alignment.include(atom, i);
            vertical.include(atom, previous, i);
            previous = atom;
        }
        var height = vertical.finish(leadingStyle, endMark, alignment.lastTab(), row);
        Box box;
        if (uses == null) {
            var placed = alignment.finish(fonts, placement.left(), width);
            box = new LineRuns(fonts, writing).prepare(p, placed, height, width, placement.rtl(), markerEnd,
                    tabOrigin, numbers, origins, notes, bookmarks);
        } else {
            // 页码变化时以逻辑行重算站点与字距，不能复用预估宽度的视觉行。
            var capture = origins != null && origins.anchor() != null ? origins : null;
            var request = fields.line(List.copyOf(uses), labels -> {
                var resolved = resolve(labels, p, row, placement, tabOrigin, width + tabOrigin, markerEnd, capture);
                return line(p, placement, resolved.atoms(), width, following, lastLine, markerEnd,
                        leadingStyle, endMark, tabOrigin, numbers, null, resolved.origins()).box();
            });
            // 格内字符锚按本轮实际占位求插入点。仅借用锚点，定稿仍按落页值合成原请求。
            var wraps = capture == null ? LineRuns.pending(row, p.style())
                    : request.compose(f -> fields.placeholder(f).value()).wraps();
            box = new Box(height.height(), request, notes, bookmarks, height.below(), wraps, List.of(request));
        }
        return new LinePart(box, height.origin(), height.shareAbove(), height.objectHeight());
    }

    // 空编号按已选字体、样式及基线保留自身高度，供容器判断能否与前一行共享留白。
    record LabelOnly(Painter line, float baseline, float up, float down) implements Painter {
        public void draw(PdfCanvas canvas, float x, float top) throws IOException { line.draw(canvas, x, top); }
    }

}

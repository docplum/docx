package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.export.pdf.PdfText.Label;
import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Field;
import org.docplum.docx.internal.model.Model.FieldKind;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.text.ParagraphStyle.Punctuation;
import org.docplum.docx.internal.typography.breaking.LineBreakRules;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** 域值只从已经落页的行反馈。缓存只供初排，锁定域在读入时就是普通文字。 */
final class PageFields {
    // 源节点决定域身份。重复页眉的标题内容属于具体的一张纸，页码的保留宽度可以跨页共享。
    record Site(Field field, int physical) implements PageInputs.Key {
        static Site number(Field field) { return new Site(field, 0); }
        @Override public int hashCode() { return 31 * System.identityHashCode(field) + physical; }
        @Override public boolean equals(Object other) {
            return other instanceof Site s && field == s.field && physical == s.physical;
        }
    }

    static final class Titles {
        private final int physical;
        private Set<Site> references;

        Titles(int physical) { this.physical = physical; }

        Site record(Field field) {
            if (references == null) references = new HashSet<>();
            var site = new Site(field, physical);
            references.add(site);
            return site;
        }
    }

    final PageInputs inputs = new PageInputs();
    private final Set<String> marginHeadings;
    private Scope active;

    PageFields(Set<String> marginHeadings) {
        this.marginHeadings = marginHeadings;
    }

    void markHeading(Paragraph p, List<PdfLayout.Band> lines, int start) {
        if (!marginHeadings.contains(p.style().styleId()) || start == lines.size()) return;
        int at = PdfLayout.Band.firstContent(lines, start);
        var line = lines.get(at);
        var box = line.box();
        var requests = PdfLayout.Box.concat(box.requests(), List.of(new PageContent.TableHeading(p)));
        lines.set(at, line.withBox(new PdfLayout.Box(box.height(), box.painter(), box.notes(), box.bookmarks(),
                box.leadingBelow(), box.wraps(), requests)));
    }

    List<Paragraph> headings(List<PdfLayout.Placed> content) {
        if (marginHeadings.isEmpty()) return List.of();
        var result = new ArrayList<Paragraph>();
        for (var part : content) {
            for (var request : part.box().requests()) {
                if (request instanceof PageContent.TableHeading h) result.add(h.source());
            }
        }
        return List.copyOf(result);
    }

    // 普通正文按段试排，尚不知道页号。页边已有候选页号，框内定稿时还知道章号、书签和实际总页数。
    final class Scope implements AutoCloseable {
        private final Scope enclosing = active;
        private final Paper margin;
        private final Titles titles;
        private final boolean chapter, resolved;
        private final Function<Field, String> resolve;

        private Scope(Paper margin, Titles titles, boolean chapter, boolean resolved, Function<Field, String> resolve) {
            this.titles = titles;
            this.margin = margin;
            this.chapter = chapter;
            this.resolved = resolved;
            this.resolve = resolve;
        }

        @Override public void close() { active = enclosing; }
    }

    Scope margin(Paper paper, Titles titles, boolean chapter, Function<Field, String> resolve) {
        return active = new Scope(paper, titles, chapter, false, resolve);
    }

    Scope finalPage(Paper margin, Function<Field, String> resolve) {
        return active = new Scope(margin, null, false, true, resolve);
    }

    boolean inMargin() { return active != null && active.margin != null; }

    // 无章节前缀的页边 PAGE 在本页已经定值。实际字面与共用的占位宽度不同，
    // 页脚和绘制都使用实际行；总页数、交叉引用和依赖标题的域仍等页索引确定。
    PageContent.Line line(List<Use> uses, PageContent.Composer composer) throws IOException {
        boolean fixed = inMargin() && !active.chapter
                && uses.stream().allMatch(u -> u.field().kind() == FieldKind.PAGE);
        return new PageContent.Line(uses, composer, fixed ? composer.compose(active.resolve) : null);
    }

    boolean marginNumber(Field field) {
        return inMargin() && (field.kind() == FieldKind.PAGE || field.kind() == FieldKind.NUMPAGES);
    }

    float tabEdge(float edge, boolean inCell) {
        return !inMargin() || inCell ? edge : Math.min(edge, active.margin.marginTabEdge());
    }

    // 正文的标题引用已按源顺序消解。页边在知道本页标题后走普通字簇和断行，不能把整个标题当作一个数字。
    Text title(Field field) {
        if (field.kind() != FieldKind.STYLEREF || active == null) return null;
        if (active.resolved) return text(field, active.resolve.apply(field));
        var value = inputs.value(active.titles.record(field));
        return value == null ? null : text(field, value);
    }

    Text placeholder(Field field) {
        if (active != null && active.resolved) return text(field, active.resolve.apply(field));
        var fixed = field.kind() == FieldKind.STYLEREF ? null : inputs.value(Site.number(field));
        if (fixed != null) return text(field, fixed);
        if (inMargin() && field.kind() == FieldKind.PAGE && !active.chapter)
            return text(field, active.resolve.apply(field));
        return text(field, field.cached().isEmpty() ? "1" : field.cached());
    }

    private static Text text(Field field, String value) { return new Text(value, field.style(), field.link()); }

    // 同一普通文字框内所有行属于同一张纸。数字可以随相邻字簇断开，仍按原域逐项反馈占位。
    // 试排读缓存或已接纳的占位，定稿再读本页实际值。页边的独立页码槽仍按原规则处理。
    List<Block> boxText(List<Block> blocks, PdfLines layout, List<Use> uses) throws IOException {
        if (inMargin()) return blocks;
        List<Block> result = null;
        for (int i = 0; i < blocks.size(); i++) {
            if (!(blocks.get(i) instanceof Paragraph source)) continue;
            var p = layout.select(source);
            var items = p.inlines();
            var expanded = items;
            for (int j = 0; j < items.size(); j++) {
                if (!(items.get(j) instanceof Field f)
                        || f.kind() != FieldKind.PAGE && f.kind() != FieldKind.NUMPAGES) continue;
                var value = placeholder(f);
                if (expanded == items) expanded = new ArrayList<>(items);
                expanded.set(j, value);
                if (uses != null) uses.add(new Use(f, layout.fieldLabel(value), Float.POSITIVE_INFINITY));
            }
            if (expanded != items) {
                if (result == null) result = new ArrayList<>(blocks);
                result.set(i, p.withInlines(List.copyOf(expanded)));
            }
        }
        return result == null ? blocks : List.copyOf(result);
    }

    // 空位属于本次候选行。退回断点、择栏或舍弃整个页眉时，不向下一候选泄漏。
    static final class Slots {
        private Map<Field, Float> rooms;

        // 只共享 PAGE 自己的空位。标点跟随页码，正文和 NUMPAGES 可以独立折行。
        void followingText(Punctuation rules, List<Atom> atoms, int index, float room) {
            var atom = atoms.get(index);
            if (!(atom.item() instanceof Field field) || field.kind() != FieldKind.PAGE) return;
            for (int i = index + 1; i < atoms.size(); i++) {
                var suffix = atoms.get(i);
                if (suffix.item() instanceof Bookmark) continue;
                if (!LineBreakRules.pageSuffix(rules, suffix)) break;
                room -= suffix.width();
            }
            fit(field, atom.width(), room);
        }

        void afterTab(Atom next, float room) {
            if (next != null && next.item() instanceof Field field && field.kind() == FieldKind.PAGE) {
                fit(field, next.width(), room);
            }
        }

        private void fit(Field field, float width, float room) {
            if (width > room + .001f) return;
            if (rooms == null) rooms = new IdentityHashMap<>();
            rooms.merge(field, room, Math::min);
        }

        float room(Field field) { return rooms == null ? Float.POSITIVE_INFINITY : rooms.getOrDefault(field, Float.POSITIVE_INFINITY); }
    }

    record Use(Field field, Label allocated, float room) {}

    // 同一源域可能出现在重复表头或多页页脚。身份按源节点，不能合并同名而不同位置的域。
    private static final class Demand {
        Label widest, allocated;
        float slot = Float.POSITIVE_INFINITY;
        boolean sharedNumber, wrapped;

        void add(Use use, Label label, boolean shared) {
            sharedNumber |= shared;
            slot = Math.min(slot, use.room());
            if (widest != null && label.width() <= widest.width()) return;
            allocated = use.allocated();
            widest = label;
        }

        boolean changed() {
            // 页边 PAGE 用本页号码。只有宽页码装不进窄页码可用的空位时才在整组统一占位。
            return sharedNumber ? widest.width() > slot + .001f : !widest.sameLayout(allocated);
        }
    }

    static final class Accepted {
        final Map<PageInputs.Facing, Boolean> sides = new HashMap<>();
        private final Map<Site, String> titles = new HashMap<>();
        private final PdfText measure;
        private final Map<Field, Demand> demand = new IdentityHashMap<>();

        private final TextBoxPlan.Layout boxes;

        Accepted(PdfText measure, TextBoxPlan.Layout boxes) {
            this.boxes = boxes;
            this.measure = measure;
        }

        boolean hasTitles() { return !titles.isEmpty(); }

        void collect(Titles page, Function<Field, String> resolve) {
            if (page.references != null) {
                for (var site : page.references) titles.put(site, resolve.apply(site.field()));
            }
        }

        void collect(PdfLayout.Box box, Function<Field, String> resolve, boolean margin, boolean odd) throws IOException {
            for (var request : box.requests()) {
                // 每个候选框独立持有其直接域。只读已落页的对象，不递归追踪嵌套图形。
                List<Use> uses;
                if (request instanceof PageContent.Graphic graphic) {
                    // 重复表头共享首份行布局。只反馈第一次接纳该锚点的纸面。
                    if (!margin && graphic.side() != null) sides.putIfAbsent(graphic.side(), odd);
                    uses = boxes.sizingUses(graphic.source());
                } else if (request instanceof PageContent.Line line) uses = line.uses();
                else continue;
                for (var use : uses) {
                    var field = use.field();
                    // 标题域可以是多行带格式文本，不当作一个页码扩展列宽。
                    if (field.kind() == FieldKind.STYLEREF) continue;
                    var label = use.allocated().resolve(measure, resolve.apply(field));
                    var current = demand.computeIfAbsent(field, k -> new Demand());
                    current.wrapped |= request instanceof PageContent.Graphic;
                    current.add(use, label, margin && field.kind() == FieldKind.PAGE);
                }
            }
        }

        Map<Site, String> next(Map<Site, String> prior) {
            var result = new HashMap<>(prior);
            result.putAll(titles);
            demand.forEach((field, d) -> {
                var key = Site.number(field);
                // 初排可以收回宽缓存。环绕框一旦按落页值留宽，后续只扩不缩，
                // 避免短页码把本框拉回前页、长页码又把它挤走。实际文字仍按本页解析。
                if (d.wrapped && prior.containsKey(key) && d.widest.width() < d.allocated.width()) return;
                if (d.changed()) result.put(key, d.widest.text().value());
            });
            return result;
        }
    }
}

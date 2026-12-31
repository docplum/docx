package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.layout.pagination.PageIndex.Part;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 以能共享一张纸的连续节为最小撤回单元。节内页、段落位置、脚注及警告必须一起接纳。 */
record SectionPlan<P>(Boundary start, Boundary end, List<P> pages, List<Part> parts, List<String> notes,
                      List<String> warnings, Set<PageInputs.Key> reads) {
    record Boundary(int physical, boolean odd, int nextNumber, float noteAfter) {}

    // 节尾事件只在共页范围内传递。页首已消费分页符，不能再从上一组的尾行读一次。
    record Entry(Join join, Break advance, boolean enteredColumn) {
        Entry(Join join, Break advance) { this(join, advance, false); }

        static final Entry NEW_PAGE = new Entry(Join.PAGE, Break.LINE);

        boolean leavesSheet() { return join == Join.PAGE || advance == Break.PAGE; }
    }

    enum Join {
        PAGE, CONTINUOUS, COLUMN;

        private static Join requested(Section next) {
            if (next == null) return PAGE;
            return switch (next.start()) {
                case "continuous" -> CONTINUOUS;
                case "nextColumn" -> COLUMN;
                default -> PAGE;
            };
        }

        static Join between(Section section, Section next, Paper sheet) {
            var join = requested(next);
            if (join == PAGE || !sheet.canSharePage(next.paper())) return PAGE;
            if (join == COLUMN) {
                // 同栏数在原栏组接排。新栏距、栏宽与页边距在下一张纸才生效。
                int count = section.columns().count();
                if (count < 2 || count != next.columns().count()) return PAGE;
            }
            return join;
        }

        Entry end(Break last, boolean legacy, boolean moreColumns,
                  PageFootnotes.Placement notes, PageFootnotes foot) {
            if (this == PAGE) return Entry.NEW_PAGE;
            if (this == COLUMN) {
                // 旧版节尾的脚注可能已带正文进入下一栏。下一节沿用该栏，不再向前走一次。
                boolean entered = notes == PageFootnotes.Placement.NEXT_COLUMN;
                return last != Break.PAGE && (moreColumns || entered)
                        ? new Entry(COLUMN, Break.LINE, entered) : Entry.NEW_PAGE;
            }
            // 旧版固定在页底的脚注属于上节。连续节接在注区之后，不能重新使用正文与注区之间的空白。
            if (foot.closesSection()) return Entry.NEW_PAGE;
            // 旧版的节尾分页在仍有空栏时只结束当前栏。连续节从栏底继续。
            return new Entry(CONTINUOUS, legacy && moreColumns && last == Break.PAGE ? Break.LINE : last);
        }
    }

    static int limit(List<Section> sections, int first) {
        int end = first + 1;
        while (end < sections.size() && Join.requested(sections.get(end)) != Join.PAGE) end++;
        return end;
    }

    // 当前选择同时依赖两次试排读到的动态域与纸张奇偶。
    SectionPlan<P> dependingOn(SectionPlan<P> other) {
        if (reads.containsAll(other.reads)) return this;
        var dependencies = new HashSet<>(reads);
        dependencies.addAll(other.reads);
        return new SectionPlan<>(start, end, pages, parts, notes, warnings, Set.copyOf(dependencies));
    }

    boolean usable(Boundary at, PageInputs inputs) {
        return start.equals(at) && !inputs.affected(reads);
    }

    // 只记本组首次落纸的注，避免给每一节复制此前所有注。撤回后仍按实际接纳顺序重建去重集。
    static final class Notes {
        private final Set<String> placed = new HashSet<>();
        private final List<String> added = new ArrayList<>();

        void clear() { placed.clear(); added.clear(); }
        boolean contains(String key) { return placed.contains(key); }
        void add(String key) { if (placed.add(key)) added.add(key); }
        void withdraw(List<String> notes) { placed.removeAll(notes); }
        void restore(List<String> notes) { placed.addAll(notes); }

        List<String> finish() {
            var committed = List.copyOf(added);
            added.clear();
            return committed;
        }
    }
}

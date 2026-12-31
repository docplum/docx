package org.docplum.docx.internal.layout.table;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.table.Cell;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

/** 表格列网格。自动布局的内容测量留给排版器。 */
public record TableGrid(float[] sizes, float width, boolean fixed) {
    // 缺少实格内容的列至少留 5 缇，跨列格再按各列尚需的宽度分配。
    static final float EMPTY_COLUMN = .25f;

    TableGrid(float[] sizes, float width) {
        this(sizes, width, false);
    }

    @FunctionalInterface
    public interface InnerWidth {
        float measure(Table inner) throws IOException;
    }

    @FunctionalInterface
    interface CellMinimum {
        float measure(Cell cell) throws IOException;
    }

    public static TableGrid resolve(TableSizing plan, InnerWidth measure) throws IOException {
        return resolve(plan, measure, cell -> 0);
    }

    static TableGrid resolve(TableSizing plan, InnerWidth measure, CellMinimum content) throws IOException {
        var table = plan.table();
        float target = plan.extent();
        float space = plan.space();
        int count = plan.columns().size();
        float[] sizes = new float[count];
        for (int i = 0; i < count; i++) sizes[i] = plan.columns().get(i);
        if (!plan.fixed()) {
            return count == 1 || plan.contentSized() ? new TableGrid(sizes, target)
                    : nested(table, sizes, target, space, measure, content);
        }

        // 同一列取各行单独声明的最大首选宽度。没有声明或为 auto 时才回到 tblGrid。
        var hints = new Declarations(count);
        var percents = new BitSet(count);
        float[] absolute = hints.widths, ratio = new float[count], minimum = new float[count];
        Arrays.fill(minimum, EMPTY_COLUMN);
        var merged = new ArrayList<Cell>();
        for (var row : table.rows()) for (var cell : row.cells()) {
            if (cell.columns() > 1) {
                merged.add(cell);
                continue;
            }
            int col = cell.column();
            minimum[col] = Math.max(minimum[col], minimumWidth(cell));
            if (cell.widthType() == Cell.WidthType.PCT) {
                // 0% 也按比例列分配，只占格内最低宽度。绝对零宽则与其他绝对列一起伸缩。
                percents.set(col);
                ratio[col] = Math.max(ratio[col], -cell.width());
            } else {
                // 独立边框的 tcW 不含格间距，网格已包含。最外侧多留一份间距。
                float gap = cellGap(row.spacing(), col, col + 1, count);
                boolean declared = cell.widthType() == Cell.WidthType.DXA;
                hints.add(col, declared ? Math.max(minimum[col], cell.width() + gap) : sizes[col]);
            }
        }
        for (int i = 0; i < count; i++) if (absolute[i] > 0) sizes[i] = absolute[i];
        // 跨列单元格共用一份边距。已经满足的约束不重复计入。
        for (var cell : merged) {
            float extra = minimumWidth(cell);
            int end = cell.column() + cell.columns();
            for (int i = cell.column(); i < end && extra > 0; i++) extra -= minimum[i];
            if (extra <= 0) continue;
            float span = sum(sizes, cell.column(), end);
            for (int i = cell.column(); i < end; i++) minimum[i] += extra * sizes[i] / span;
        }

        // 各行共用相同格间距时，百分比和最小列宽都在净宽上分配，最后一次性还原格间距。
        float unit = Lists.first(table.rows()).spacing();
        boolean spaced = unit > 0 && table.width() != 0 && !percents.isEmpty() && merged.isEmpty()
                && table.rows().stream().allMatch(r -> r.spacing() == unit && r.cells().size() == count);
        if (spaced) target = Math.max(0, target - rowGaps(unit, count));
        float preferred = 0, lower = 0, percentMin = 0, required = 0, intrinsic = 0;
        for (int i = 0; i < count; i++) {
            // 同一列兼有绝对宽度和百分比时，前者也参与整表自动宽度的计算。
            float declared = Math.max(absolute[i], minimum[i]);
            intrinsic += declared;
            if (ratio[i] > 0) required = Math.max(required, declared / ratio[i]);
        }
        float fraction = limitPercentages(ratio);
        for (int i = 0; i < count; i++) {
            if (spaced) sizes[i] -= cellGap(unit, i, i + 1, count);
            sizes[i] = Math.max(sizes[i], minimum[i]);
            if (percents.get(i)) {
                percentMin += minimum[i];
            } else {
                lower += minimum[i];
                preferred += sizes[i];
            }
        }
        if (table.width() == 0) {
            // 表宽自动时，0% 列仍预留格内下限，不从相邻列的绝对声明再扣一次。
            target = fraction > 0 ? Math.max(intrinsic, naturalWidth(space, fraction, preferred, required))
                    : preferred > 0 ? preferred + percentMin : intrinsic;
        }
        target = Math.max(lower + percentMin, target);
        float percentWidth = preferred == 0 ? target : Math.max(percentMin, Math.min(target * fraction, target - lower));
        if (!percents.isEmpty()) {
            if (fraction == 0 && preferred == 0) {
                // 全部为 0% 时没有可扩展的绝对列，先均分，再保护每格下限。
                Arrays.fill(ratio, 1);
                fraction = count;
            }
            percentages(sizes, ratio, minimum, fraction, percentWidth, percents);
        }

        // 压缩只作用于扣除单元格边距和最小内容宽度后的部分。扩张则按整列分配。
        float room = target - percentWidth;
        for (int i = 0; i < count; i++) if (!percents.get(i)) {
            if (room >= preferred) sizes[i] *= room / preferred;
            else if (preferred > lower) {
                sizes[i] = minimum[i] + (sizes[i] - minimum[i]) * (room - lower) / (preferred - lower);
            }
        }
        if (spaced) {
            for (int i = 0; i < count; i++) sizes[i] += cellGap(unit, i, i + 1, count);
            target += rowGaps(unit, count);
        }
        // 下一层内表继承本次实际采用的分列方式。原表上的固定布局声明仍供行高和裁剪使用。
        var grid = rounded(sizes, target);
        return new TableGrid(grid.sizes(), grid.width(), true);
    }

    // 独立边框的 tcW 不含格间距。相邻格各承担一份，表格最外侧多留一份。
    static float cellGap(float unit, int start, int end, int columns) {
        return unit * (2 + (start == 0 ? 1 : 0) + (end == columns ? 1 : 0));
    }

    static float rowGaps(float unit, int cells) {
        return 2 * unit * (cells + 1);
    }

    // 自动表宽同时满足百分比列反推的宽度，以及其余列在剩余比例中需要的宽度。
    static float naturalWidth(float space, float fraction, float other, float required) {
        float natural = fraction < 1 ? other / (1 - fraction) : other > 0 ? space : 0;
        return Math.min(space, Math.max(required, natural));
    }

    // 自动布局时，内表的固有下限连同外沿和父格内边距构成列宽下限。
    // 各行共用列网格。内表所在行的相邻格即使为空，其他行同列的文字和行内图仍需参与分配。
    private static TableGrid nested(Table table, float[] sizes, float target, float space,
                                    InnerWidth measure, CellMinimum content) throws IOException {
        float[] minimum = null, reserved = null;
        float totalGrid = sum(sizes, 0, sizes.length);
        boolean adjust = table.width() == 0;
        for (var row : table.rows()) for (var cell : row.cells()) {
            // 横跨整行的单元格没有相邻列，无需重新分配列宽。
            if (cell.columns() == sizes.length || cell.writing().vertical()) continue;
            for (var block : cell.blocks()) {
                if (!(block instanceof Table inner)) continue;
                float width = measure.measure(inner);
                if (width <= 0) continue;
                if (minimum == null) {
                    minimum = new float[sizes.length];
                    reserved = new float[sizes.length];
                }
                int start = cell.column(), end = start + cell.columns();
                float span = sum(sizes, start, end);
                float pad = cell.horizontalInset();
                float need = pad + outerWidth(inner, width);
                // 已按首选表宽分配的列能容纳自适应内表时，保留该列界。
                adjust |= inner.width() > 0 || need > span * target / totalGrid + .01f;
                for (int i = start; i < end; i++) {
                    minimum[i] = Math.max(minimum[i], need * sizes[i] / span);
                    reserved[i] = Math.max(reserved[i], pad * sizes[i] / span);
                }
            }
        }
        if (minimum == null || !adjust) return new TableGrid(sizes, target);
        // 图片连同段落缩进是内容需求，原网格不是它的上限。各列空间不足时只保留格边距，
        // 其余需求同内表一起按比例收紧。图片固有尺寸保持不变，越出格片的部分由绘制阶段裁切。
        boolean constrained = false;
        for (var row : table.rows()) for (var cell : row.cells()) {
            if (cell.columns() != 1) continue;
            int col = cell.column();
            float padding = cell.horizontalInset();
            reserved[col] = Math.max(reserved[col], padding);
            minimum[col] = Math.max(minimum[col], minimumWidth(cell));
            float width = Math.max(cell.inlineWidth(), content.measure(cell));
            if (width > minimum[col]) {
                minimum[col] = width;
                constrained = true;
            }
        }
        float limit = Math.max(target, space);
        float need = sum(minimum, 0, sizes.length);
        if (constrained && need > limit && sum(sizes, 0, sizes.length) <= limit + .01f) {
            float width = squeeze(sizes, limit, need, reserved, minimum);
            return rounded(sizes, width);
        }
        for (int i = 0; i < sizes.length; i++) sizes[i] = Math.max(minimum[i], sizes[i]);
        float total = sum(sizes, 0, sizes.length);
        if (table.width() == 0) target = Math.max(target, Math.min(total, space));
        if (total > target) {
            // 保留每列下限，只按比例压缩可让出的空间。
            float lower = sum(minimum, 0, sizes.length);
            target = Math.max(lower, target);
            float scale = total > lower ? (target - lower) / (total - lower) : 0;
            for (int i = 0; i < sizes.length; i++) sizes[i] = minimum[i] + (sizes[i] - minimum[i]) * scale;
        }
        return new TableGrid(sizes, target);
    }

    static float outerWidth(Table inner, float width) {
        var cells = Lists.first(inner.rows()).cells();
        if (cells.isEmpty()) return width;
        return width + Math.max(0, inner.indent()) + (Lists.first(cells).borders().left().width()
                + Lists.last(cells).borders().right().width()) / 2;
    }

    private static float minimumWidth(Cell cell) {
        return cell.horizontalInset() + 1;
    }

    private static boolean recordBoundary(float[] ends, Cell cell) {
        int start = cell.column(), end = start + cell.columns();
        float x = ends[start] + cell.width();
        boolean consistent = (start == 0 || ends[start] != 0)
                && (ends[end] == 0 || Math.abs(ends[end] - x) <= .01f);
        ends[end] = x;
        return consistent;
    }

    // 含行尾留空的表格按每行 tcW 复原共同列界。缺列、交错续格或相互矛盾时无法反推。
    static float[] declaredGrid(Table table) {
        int n = table.grid().size();
        float[] ends = new float[n + 1];
        ends[n] = table.width();
        float extent = table.width();
        for (var row : table.rows()) {
            int next = 0;
            for (var cell : row.cells()) {
                if (cell.column() != next || cell.width() <= 0 || !recordBoundary(ends, cell)) return null;
                next += cell.columns();
            }
            if (next + row.after() != n) return null;
            // 行尾的绝对首选宽可补足原表宽，较小的值不能把其他行的格子挤窄。
            if (row.after() > 0) {
                if (row.afterWidth() < 0) return null;
                extent = Math.max(extent, ends[next] + row.afterWidth());
            }
        }
        ends[n] = extent;
        float[] sizes = new float[n];
        for (int i = 0; i < n; i++) {
            if (ends[i + 1] <= ends[i]) return null;
            sizes[i] = ends[i + 1] - ends[i];
        }
        return sizes;
    }

    // 独立格取同列最大的绝对首选宽。只有合并格的列，须能从各行一致的 tcW 边界还原。
    // 保存的 tblGrid 可能已包含排字后的压缩量，不能再按表宽压缩一次。
    static Declarations protectedDeclarations(Table table) {
        if (table.rows().stream().noneMatch(r -> r.cells().stream()
                .anyMatch(c -> c.columns() == 1 && c.reservedWidth() > 0))) return null;
        int n = table.grid().size();
        var hints = new Declarations(n);
        float[] widths = hints.widths, ends = new float[n + 1];
        var reserved = new BitSet(n);
        boolean consistent = true, hasSpan = false;
        for (var row : table.rows()) for (var cell : row.cells()) {
            if (!cell.measurable() || cell.columns() == 1 && cell.width() <= 0) return null;
            int start = cell.column(), end = start + cell.columns();
            if (cell.noWrap()) reserved.set(start, end);
            if (cell.columns() == 1) hints.add(start, cell.width());
            else hasSpan = true;
            consistent &= recordBoundary(ends, cell);
        }
        // 旧版无跨列且仅部分列禁止换行时，先保护相邻可换行列的最长词。
        if (table.legacy() && !hasSpan && reserved.cardinality() < n) return null;
        for (int i = 0; i < n; i++) if (widths[i] == 0) {
            if (!consistent || !reserved.get(i) || ends[i + 1] <= ends[i]) return null;
            widths[i] = ends[i + 1] - ends[i];
        }
        return hints;
    }

    // 每列的绝对首选宽与能否精确还原原网格是两件事。同列不同声明取最大值，
    // 合并格只补足跨度的差额。内容下限由实测文字和图片另外提供。
    static final class Declarations {
        private final float[] widths;
        private boolean consistent = true;

        Declarations(int count) { widths = new float[count]; }

        void add(int column, float width) {
            float previous = widths[column];
            if (previous != 0 && Math.abs(previous - width) > .01f) consistent = false;
            widths[column] = Math.max(previous, width);
        }

        // 普通表的首选总宽不能消除同列声明之间的冲突，仍需按各列最大声明分配。
        boolean flexible(Table table) {
            return table.position() == null && (table.width() <= 0 || !consistent);
        }

        // 完整的独立列即使没有跨格也可联合分配。同宽声明沿用直接列宽路径。
        static Declarations forSpans(Table table) {
            var hints = new Declarations(table.grid().size());
            boolean span = false;
            for (var row : table.rows()) for (var cell : row.cells()) {
                span |= cell.columns() > 1 || cell.rows() > 1;
                if (cell.columns() == 1 && cell.width() > 0) hints.add(cell.column(), cell.width());
            }
            if (!span && (table.position() != null || hints.consistent || !hints.covered())) return null;
            return hints;
        }

        private boolean covered() {
            return hasWidths(widths, 0, widths.length);
        }

        // 浮表只有精确还原列声明才能调整锚点网格。普通表把尚未满足的首选宽补到跨度末列。
        float[] preferred(List<Cell> cells, boolean exact) {
            if (!covered() || exact && !consistent) return null;
            for (var cell : cells) {
                if (cell.columns() == 1 || cell.width() <= 0) continue;
                int end = cell.column() + cell.columns();
                if (!preferSpan(widths, cell.column(), end, cell.width(), exact)) return null;
            }
            return widths;
        }
    }

    static boolean hasWidths(float[] widths, int start, int end) {
        for (int i = start; i < end; i++) if (widths[i] <= 0) return false;
        return true;
    }

    // 跨格声明约束的是右边界。前面的列界已知时，只有末列需要补上余量。
    static boolean preferSpan(float[] widths, int start, int end, float width, boolean exact) {
        float extra = width - sum(widths, start, end);
        if (exact && Math.abs(extra) > .01f) return false;
        if (extra > .01f) widths[end - 1] += extra;
        return true;
    }

    // 较窄的格已将列撑宽时，跨格的可用宽和分配权重都要计入该列的实际下限。
    // 未撑满的局部跨格先逐列补齐，剩余部分在尚有余量的列中均分。
    static void growSpan(float[] grid, float[] minimum, int start, int end, float need) {
        float current = sum(minimum, start, end);
        if (current >= need) return;
        float preferred = 0;
        for (int i = start; i < end; i++) preferred += Math.max(grid[i], minimum[i]);
        float total = preferred + current;
        if (total <= 0) return;
        float extra = need - current;
        // 与最终列宽相同，按整缇判断是否撑宽。相加的浮点尾差不能改变分配策略。
        boolean exceeds = Math.round(20d * need) > Math.round(20d * preferred);
        for (int i = start; i < end; i++) {
            float share = (Math.max(grid[i], minimum[i]) + minimum[i]) / total;
            if (exceeds) {
                minimum[i] = Math.max(minimum[i], need * share);
            } else {
                float add = Math.min(extra * share, Math.max(0, grid[i] - minimum[i]));
                minimum[i] += add;
                extra -= add;
            }
        }
        if (exceeds) return;
        while (extra > .001f) {
            int free = 0;
            for (int i = start; i < end; i++) if (grid[i] > minimum[i]) free++;
            if (free == 0) {
                // 按整缇未撑宽但实际文字仍略长，把尾差保留在跨格的右边界。
                minimum[end - 1] += extra;
                break;
            }
            float share = extra / free;
            for (int i = start; i < end; i++) {
                float add = Math.min(share, Math.max(0, grid[i] - minimum[i]));
                minimum[i] += add;
                extra -= add;
            }
        }
    }

    private static float sum(float[] sizes, int start, int end) {
        float total = 0;
        for (int i = start; i < end; i++) total += sizes[i];
        return total;
    }

    static TableGrid fitText(float target, float space, float[] requested, float[] pad,
                             float[] minimum, float[] ideal) {
        int n = requested.length;
        boolean percent = requested[0] < 0;
        float[] sizes = new float[n];
        float natural = 0, fraction = 0;
        for (int i = 0; i < n; i++) {
            if (percent) {
                requested[i] = -requested[i];
                fraction += requested[i];
                natural = Math.max(natural, Math.max(ideal[i], minimum[i]) / requested[i]);
            } else {
                sizes[i] = Math.max(requested[i], minimum[i]);
                natural += sizes[i];
            }
        }
        float lower = sum(minimum, 0, n);
        float width = Math.min(Math.max(space, target), Math.max(lower, target > 0 ? target : natural));
        if (width < lower) {
            width = squeeze(sizes, width, lower, pad, minimum);
        } else if (percent) {
            percentages(sizes, requested, minimum, fraction, width);
        } else {
            // 绝对宽度列只按能让出的空间收窄，扩张时按首选宽度的比例放大。
            for (int i = 0; i < n; i++) {
                if (width >= natural) sizes[i] *= width / natural;
                else sizes[i] = minimum[i] + (sizes[i] - minimum[i]) * (width - lower) / (natural - lower);
            }
        }
        return new TableGrid(sizes, width);
    }

    // 不可断文字超过整表可用宽度时，保留各列的内边距和边框，只等比压缩文字区。
    static float squeeze(float[] sizes, float width, float lower, float[] pad, float[] minimum) {
        float inset = sum(pad, 0, sizes.length);
        width = Math.max(width, inset);
        float scale = lower > inset ? (width - inset) / (lower - inset) : 0;
        for (int i = 0; i < sizes.length; i++) sizes[i] = pad[i] + (minimum[i] - pad[i]) * scale;
        return width;
    }

    // 固定和自动布局都按列序使用百分比。先合并同列声明，再限制累计值。
    static float limitPercentages(float[] fractions) {
        float used = 0;
        for (int i = 0; i < fractions.length; i++) {
            fractions[i] = Math.min(fractions[i], 1 - used);
            used += fractions[i];
        }
        return used;
    }

    // 过窄的百分比列先保留最小宽度，所需空间由仍能收窄的列均摊。
    static void percentages(float[] sizes, float[] ratio, float[] minimum, float fraction, float width) {
        var active = new BitSet(ratio.length);
        active.set(0, ratio.length);
        percentages(sizes, ratio, minimum, fraction, width, active);
    }

    private static void percentages(float[] sizes, float[] ratio, float[] minimum,
                                    float fraction, float width, BitSet active) {
        float[] slack = new float[sizes.length];
        int count = 0;
        float deficit = 0;
        for (int i = active.nextSetBit(0); i >= 0; i = active.nextSetBit(i + 1)) {
            float ideal = fraction > 0 ? width * ratio[i] / fraction : 0;
            sizes[i] = Math.max(ideal, minimum[i]);
            deficit += sizes[i] - ideal;
            slack[count++] = sizes[i] - minimum[i];
        }
        if (deficit <= 0) return;
        Arrays.sort(slack, 0, count);
        for (int i = 0; i < count; i++) {
            float share = deficit / (count - i);
            if (share > slack[i] && i + 1 < count) {
                deficit -= slack[i];
                continue;
            }
            for (int j = 0; j < sizes.length; j++) {
                if (active.get(j)) sizes[j] = Math.max(minimum[j], sizes[j] - share);
            }
            return;
        }
    }

    // 先逐列取整到 twip，再从首列开始补齐差额。若改为累计长度取整，
    // 中文恰好排满的窄格可能把最后一个字换到下一行。
    static TableGrid rounded(float[] sizes, float width) {
        return rounded(sizes, width, null);
    }

    static TableGrid rounded(float[] sizes, float width, float[] minimum) {
        return rounded(sizes, width, minimum, null);
    }

    static TableGrid rounded(float[] sizes, float width, float[] minimum, float[] margins) {
        long target = Math.round(20d * width);
        long remaining = target;
        for (int i = 0; i < sizes.length; i++) {
            long twips = Math.round(20d * sizes[i]);
            sizes[i] = twips / 20f;
            remaining -= twips;
        }
        // Word 在补足舍入余量时，先恢复错开列的边距，从同格的下一列借宽，格的右界不变。
        if (remaining > 0 && margins != null) {
            for (int i = 1; i + 1 < sizes.length; i++) {
                float need = Math.round((margins[i] - sizes[i]) * 20) / 20f;
                if (need <= 0 || sizes[i + 1] - need < margins[i + 1]) continue;
                sizes[i] += need;
                sizes[i + 1] -= need;
            }
        }
        for (int i = 0; i < sizes.length && remaining != 0; i++) {
            int step = Long.signum(remaining);
            // 首列若刚好放得下最长单词，扣一个 twip 也会断行。先从仍有余量的列扣。
            if (step < 0 && minimum != null && Math.round(sizes[i] * 20d) <= Math.round(minimum[i] * 20d)) continue;
            sizes[i] += step / 20f;
            remaining -= step;
        }
        if (remaining < 0 && minimum != null) {
            for (int i = 0; i < sizes.length && remaining < 0; i++) {
                long spare = Math.max(0, Math.round(sizes[i] * 20d) - Math.round(minimum[i] * 20d));
                long extra = Math.min(-remaining, spare);
                sizes[i] -= extra / 20f;
                remaining += extra;
            }
        }
        return new TableGrid(sizes, target / 20f);
    }
}

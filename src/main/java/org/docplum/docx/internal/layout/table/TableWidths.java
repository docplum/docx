package org.docplum.docx.internal.layout.table;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.layout.paragraph.ParagraphMeasure;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.DrawingRun;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.table.Cell;
import org.docplum.docx.internal.model.table.Row;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;

import static org.docplum.docx.internal.model.PageUnits.twipsUp;

/** 表格列宽分配。由排版端提供段落测量，列宽计算不分配页面，也不接触 PDF 字体。 */
public final class TableWidths {
    private final ParagraphMeasure text;
    private final VerticalMeasure vertical;

    public record StackWidth(float width, float extra) {}

    @FunctionalInterface
    public interface VerticalMeasure {
        StackWidth measure(Cell cell, float length, float space, int lines) throws IOException;
    }

    public TableWidths(ParagraphMeasure text, VerticalMeasure vertical) {
        this.text = text;
        this.vertical = vertical;
    }

    public TableGrid nested(Table table, CellArea parent, float height) throws IOException {
        return grid(TableSizing.of(table, parent.contentWidth(), parent), height, null);
    }

    public TableGrid grid(Table table, float available, float height, Paper paper) throws IOException {
        return grid(TableSizing.of(table, available), height, paper);
    }

    private TableGrid grid(TableSizing plan, float height, Paper paper) throws IOException {
        var table = plan.table();
        float available = plan.available();
        float space = plan.space();
        var needs = new Demands(plan, paper, height);
        var grid = TableGrid.resolve(plan,
                inner -> needs.intrinsic(inner).minimum(),
                cell -> cell.textOnly(true) ? needs.minimumWidth(cell) : 0);
        if (plan.fixed()) return grid;
        var cols = grid.sizes();
        if (table.width() > 0 && table.outer() == null && table.position() == null && table.frame() == null
                && cols.length > 1 && (!table.legacy() && grid.width() <= space
                || paper != null && table.width() > available && sum(cols, 0, cols.length) > grid.width() + .01f)) {
            var measured = protectedGrid(table, grid, available, needs, paper);
            if (measured != null) return measured;
        }
        if (paper != null && table.outer() == null && table.frame() == null && !table.legacy()
                && !table.bidiVisual() && cols.length > 1 && table.width() > 0
                && table.rows().stream().anyMatch(r -> r.cells().stream().anyMatch(c -> c.columns() == cols.length))) {
            var grown = wideMergedGrid(table, grid, needs, paper);
            if (grown != null) return grown;
        }
        if (table.outer() == null && table.frame() == null
                && (paper != null || table.width() <= 0 && table.position() == null)) {
            var measured = spanGrid(table, grid, needs, paper);
            // 横向锚点决定表格落位。浮表的跨列约束和普通表相同，扩张前仍需检验纸张边界。
            if (measured != null && table.position() != null && measured.width() > grid.width()) {
                var first = Lists.first(table.rows()).cells();
                if (first.isEmpty() || !fitsOnPaper(table, paper, available, measured.width(),
                        Lists.first(first).borders().left().width() / 2,
                        Lists.last(first).borders().right().width() / 2)) measured = null;
            }
            if (measured != null) return measured;
        }
        if (autoColumns(table, plan.contentSized())) {
            return autoFit(table, needs, cols, plan.preferred());
        }
        // 未超出原列界的行内图无需触发重排。存在溢出时同时度量独立列与合并格。
        boolean inline = plan.inlineOverflow() && table.outer() == null && table.position() == null
                && table.frame() == null && table.width() <= available;
        var requested = plan.preferredWidths(true, inline);
        // auto 表已经用完容器宽度时，过窄的绝对列也要给行内图留位，只能从相邻列借宽。
        boolean full = table.width() == 0 && grid.width() >= space && cols.length > 1
                && table.outer() == null && table.position() == null && table.frame() == null;
        if (requested == null && (table.width() > 0 || full) && needsMeasuredWidth(plan)) {
            // 初算网格可能已为内表留位。重算所有列的下限时，从原始格宽分配。
            for (int i = 0; i < cols.length; i++) cols[i] = plan.columns().get(i);
            requested = cols;
        }
        if (requested != null) return fitText(needs, requested);
        float width = grid.width();
        float total = sum(cols, 0, cols.length);
        // 按已解析列比缩表前，先核对是否会把原能放下的 noWrap 格压到
        // 内容下限以下。原来就放不下的格不能用于外推整表宽度，越过版心仍需核对纸面。
        if (table.width() < 0 && width < total) {
            float required = width;
            for (var row : table.rows()) for (var cell : row.cells()) {
                if (!cell.noWrap() || cell.widthType() != Cell.WidthType.PCT || cell.writing().vertical()) continue;
                float span = sum(cols, cell.column(), cell.column() + cell.columns());
                if (span <= 0) continue;
                float minimum = needs.of(cell).minimum(cell, inset(table, row, cell));
                if (minimum > span || minimum <= width * span / total) continue;
                required = Math.max(required, twipsUp(minimum) * total / span);
            }
            if (required > width) {
                // 每列有一致的百分比声明时，合并标题只约束跨度。先向有余量的相邻列借宽。
                var declared = inline || table.outer() != null ? null : plan.preferredWidths(true, true);
                if (declared != null && declared[0] < 0) return fitText(needs, declared);
                if (needs.textSpace(width, required) >= required) width = required;
            }
        }
        // 已设置每格宽度的表格应沿用合并后的网格。只有在容器还有空间时才尝试放宽不可断的长词。
        if (table.width() == 0 && total < space) {
            var grown = cols.clone();
            for (var row : table.rows()) for (var cell : row.cells()) {
                if (cell.writing().vertical()) continue;
                float minimum = needs.of(cell).textMinimum();
                expand(grown, cell, minimum + cell.horizontalInset());
            }
            float adjusted = sum(grown, 0, grown.length);
            if (adjusted > total && adjusted <= space) return new TableGrid(grown, adjusted);
        }
        for (int i = 0; i < cols.length; i++) cols[i] = width * cols[i] / total;
        return new TableGrid(cols, width);
    }

    // 内表向父格申报下限时，沿用本表真正分配列宽时的内容测量条件。
    private static boolean autoColumns(Table table, boolean contentSized) {
        return contentSized || uniformSingleColumn(table);
    }

    // 单列自动表的各行指定相同 tcW 时，按该首选宽和不可断内容排版。保存的网格可能仍是整栏宽。
    private static boolean uniformSingleColumn(Table table) {
        // 绝对表宽同样只是自动布局的首选宽度。单列没有相邻列可借宽，也要满足内容下限。
        if (table.grid().size() != 1 || table.width() < 0) return false;
        float preferred = 0;
        for (var row : table.rows()) {
            if (row.cells().size() != 1) return false;
            var cell = Lists.first(row.cells());
            if (cell.width() <= 0 || preferred > 0 && cell.width() != preferred || !cell.textOnly(true)) return false;
            preferred = cell.width();
        }
        return preferred > 0;
    }

    public float width(Table table, float available, float height) throws IOException {
        return grid(table, available, height, null).width();
    }

    // 通栏格中的不可断文字可能撑开整个自动表。先取独立列下限，
    // 再按文档顺序处理跨格。后面的短跨格不能反过来挪动前面通栏格已经分配好的列线。
    private TableGrid wideMergedGrid(Table table, TableGrid grid, Demands needs, Paper paper)
            throws IOException {
        float space = needs.space;
        int n = grid.sizes().length;
        record Span(int start, int end, float need) {}
        var spans = new ArrayList<Span>();
        float[] minimum = new float[n];
        boolean grow = false;
        // 保存的 tblGrid 可能已被长词撑开。能还原各行的共同列界时，留空部分和跨格一起重新分配。
        float[] declared = table.width() > space && table.rows().stream().anyMatch(row -> row.after() > 0)
                ? TableGrid.declaredGrid(table) : null;
        if (declared != null) Arrays.fill(minimum, TableGrid.EMPTY_COLUMN);
        for (var row : table.rows()) {
            for (var cell : row.cells()) {
                if (cell.width() <= 0 || cell.rows() != 1 || cell.noWrap() || !cell.textOnly(true)) return null;
                float content = needs.of(cell).minimum();
                float need = content + cell.horizontalInset();
                int start = cell.column(), end = start + cell.columns();
                if (cell.columns() == 1) minimum[start] = Math.max(minimum[start], need);
                else spans.add(new Span(start, end, need));
                // 占满本行实列的格可撑开整表，留白列的宽度另按跨列约束分配。
                boolean whole = cell.columns() == n;
                boolean partial = declared != null && start == 0 && cell.columns() > 1 && end + row.after() == n;
                if ((whole || partial) && need > (whole ? grid.width() : cell.width()) + .01f) grow = true;
            }
        }
        if (!grow) return null;
        var basis = declared != null ? declared : grid.sizes();
        for (var span : spans) TableGrid.growSpan(basis, minimum, span.start(), span.end(), span.need());
        if (declared != null) {
            for (int i = 0; i < n; i++) minimum[i] = twipsUp(minimum[i]);
        }
        float width = sum(minimum, 0, n);
        if (declared != null && width < grid.width()) return null;
        var first = Lists.first(table.rows()).cells();
        if (first.isEmpty()) return null;
        float left = Lists.first(first).borders().left().width() / 2;
        float right = Lists.last(first).borders().right().width() / 2;
        // 首选宽在版心内时只扩至可用宽度。已经超出版心的表可继续向页边距内伸展。
        float limit = space - left - right;
        if (grid.width() <= limit && width > limit) {
            for (int i = 0; i < n; i++) minimum[i] *= limit / width;
            width = limit;
        }
        if (!fitsOnPaper(table, paper, paper.textWidth(), width, left, right)) return null;
        return new TableGrid(minimum, width);
    }

    // 绝对宽度 noWrap 保留首选宽，不要求整段同排。先计独立列，再给跨列中不可断的词补宽。
    // 可换行列先让出余量。各列下限相加仍放不下时，保留边距并按版心压缩。
    private TableGrid protectedGrid(Table table, TableGrid grid, float available, Demands needs,
                                    Paper paper) throws IOException {
        float space = needs.space;
        float target = grid.width();
        var hints = TableGrid.protectedDeclarations(table);
        if (hints == null) return null;
        int n = table.grid().size();
        float[] pad = new float[n], minimum = new float[n];
        var merged = new ArrayList<Cell>();
        for (var row : table.rows()) for (var cell : row.cells()) {
            int i = cell.column();
            pad[i] = Math.max(pad[i], cell.horizontalInset());
            if (cell.columns() == 1) minimum[i] = Math.max(minimum[i], needs.minimumWidth(cell));
            else merged.add(cell);
        }
        if (sum(pad, 0, n) >= space) return null;
        // 跨格声明先补齐首选列。再以独立列的内容下限为准，跨格只补足还缺的宽度。
        var widths = hints.preferred(merged, false);
        if (widths == null) return null;
        for (int i = 0; i < n; i++) if (minimum[i] == 0) minimum[i] = widths[i];
        merged.sort(java.util.Comparator.comparingInt(Cell::columns));
        needs.fitDeclaredSpans(widths, minimum, merged);
        // 超出版心的自动表可能已按不可断文字撑宽。列宽下限合计已达首选宽度，保存的网格能容纳各列，
        // 且连同边框仍能落在纸上时，保留这组列界，避免按表格首选宽度再次压缩。
        if (paper != null && table.width() > available) {
            var first = Lists.first(table.rows()).cells();
            if (first.isEmpty() || sum(minimum, 0, n) < target - .01f) return null;
            for (int i = 0; i < n; i++) if (minimum[i] > grid.sizes()[i] + .01f) return null;
            float saved = sum(grid.sizes(), 0, n);
            float left = Lists.first(first).borders().left().width() / 2;
            float right = Lists.last(first).borders().right().width() / 2;
            return fitsOnPaper(table, paper, available, saved, left, right) ? new TableGrid(grid.sizes(), saved) : null;
        }
        var fit = TableGrid.fitText(target, space, widths, pad, minimum, widths);
        return TableGrid.rounded(fit.sizes(), fit.width(), sum(minimum, 0, n) <= fit.width() ? minimum : null);
    }

    // 能还原独立列的首选宽时，同一跨度只取一次最宽的不可断内容。
    // 先满足独立列，再与绝对表宽共用跨列分配规则，最后按版心压缩。
    private TableGrid fitSpans(List<Cell> cells, float[] preferred, Demands needs, float target) throws IOException {
        float space = needs.space;
        int n = preferred.length;
        float[] minimum = new float[n], margins = new float[n];
        for (var cell : cells) {
            if (cell.columns() != 1) continue;
            int i = cell.column();
            minimum[i] = Math.max(minimum[i], needs.minimumWidth(cell));
            margins[i] = Math.max(margins[i], cell.horizontalInset());
        }
        if (sum(margins, 0, n) >= space) return null;
        needs.fitDeclaredSpans(preferred, minimum, cells);
        space = needs.textSpace(target, sum(minimum, 0, n));
        return TableGrid.fitText(target, space, preferred, margins, minimum, preferred);
    }

    // 一行的跨列格可能只与另一行的跨列格部分重合。先满足窄格的不可断宽度，
    // 再按原网格比例分配宽格多出的部分，避免重叠列被重复计宽。
    private TableGrid spanGrid(Table table, TableGrid grid, Demands needs, Paper paper)
            throws IOException {
        float space = needs.space;
        var hints = TableGrid.Declarations.forSpans(table);
        if (hints == null) return null;
        int n = grid.sizes().length;
        float[] minimum = new float[n], margins = new float[n], ideals = grid.sizes(), widths = new float[n + 1];
        for (int i = 0; i < n; i++) widths[i + 1] = widths[i] + ideals[i];
        float width = grid.width(), total = widths[n];
        if (total <= 0) return null;
        boolean expanded = false;
        var cells = new ArrayList<Cell>();
        // 只有一个非首列的 auto 格且能按跨格边界反推宽度时，可沿用网格。
        // 多个 auto 格或首列的 auto 格需要同列的独立绝对宽度作依据。
        int residual = -1;
        var spanned = new BitSet();
        boolean consistent = table.width() > 0 && Math.abs(total - table.width()) <= .01f;
        boolean complete = true;
        for (var row : table.rows()) {
            int last = 0;
            for (var cell : row.cells()) {
                if (cell.width() < 0 || !cell.textOnly(true)) return null;
                if (cell.noWrap() && (cell.columns() == 1 || cell.width() == 0 || table.width() <= 0 || table.legacy())) {
                    return null;
                }
                if (last != cell.column() || cell.rows() != 1) complete = false;
                last = cell.column() + cell.columns();
                if (cell.width() == 0 && cell.columns() == 1) {
                    // 明示 dxa 0 不能靠跨格余量回填，仍须有同列正宽才能沿用此网格。
                    if (cell.widthType() == Cell.WidthType.DXA || residual >= 0 || cell.column() == 0) complete = false;
                    residual = cell.column();
                } else if (cell.width() > 0) {
                    if (Math.abs(widths[last] - widths[cell.column()] - cell.width()) > .01f) consistent = false;
                    if (cell.columns() > 1) spanned.set(cell.column(), last);
                }
                cells.add(cell);
            }
            if (last != n) complete = false;
        }
        if (residual >= 0) {
            if (!consistent) return null;
            // 跨列标题不能锁住有后续自动格需求的独立列。交给联合分配时复用同一份需求。
            var claims = needs.columns();
            if (!claims.fits(ideals)) return null;
            if (!complete || !spanned.get(residual)) {
                for (var cell : cells) {
                    if (cell.columns() == 1 && cell.width() == 0 && !claims.positive().get(cell.column())) return null;
                }
            }
        }
        // 浮表只有能精确还原声明才可调整锚点网格。自动表以外的总宽沿用已换算的首选宽。
        boolean flexible = hints.flexible(table);
        boolean fitColumns = table.width() == 0 || flexible;
        var preferred = residual < 0 && (flexible || complete && table.position() != null)
                ? hints.preferred(cells, !flexible) : null;
        if (table.position() != null && preferred == null) return null;
        if (fitColumns && preferred != null) {
            var fit = fitSpans(cells, preferred, needs, table.width() != 0 ? width : 0);
            if (fit != null) return fit;
        }
        // 没有纸面参照时，冲突或缺列的网格不能用页面剩余空间扩张。
        if (paper == null) return null;
        cells.sort(java.util.Comparator.comparingDouble(c -> widths[c.column() + c.columns()] - widths[c.column()]));
        for (var cell : cells) {
            float pad = cell.horizontalInset();
            float low = Math.max(.05f, pad + needs.of(cell).minimum());
            // 只有跨格带 noWrap 且首选宽已被不可断词覆盖时，无须另行预留。
            if (cell.reservedWidth() > low) return null;
            int start = cell.column(), end = start + cell.columns();
            float requested = widths[end] - widths[start];
            if (low > requested * width / total + .01f) expanded = true;
            float deficit = low - sum(minimum, start, end);
            if (requested <= 0) return null;
            if (deficit <= 0) continue;
            if (cell.columns() == 1) minimum[start] = low;
            else TableGrid.growSpan(ideals, minimum, start, end, low);
            for (int i = start; i < end; i++) {
                margins[i] = Math.min(minimum[i], Math.max(margins[i], pad * ideals[i] / requested));
            }
        }
        // 自动表的网格总宽超过版心时，即使没有列跌破最低宽度，也只能按各列可让出的空间收缩。
        boolean shrink = table.width() == 0 && width < total - .01f;
        if (!expanded && !shrink) return residual >= 0 ? grid : null;
        if (table.width() > 0) {
            space = needs.gridSpace(width, sum(minimum, 0, n));
            if (space == 0) return null;
        }
        if (sum(margins, 0, n) > Math.max(space, width)) return null;
        return TableGrid.fitText(table.width() == 0 ? 0 : width, space, ideals, margins, minimum, ideals);
    }

    // 绝对格宽一致时，除行内图及缩进外，单列内表的不可断宽度也参与分配。
    // 和长词共用测量逻辑，只压缩各列能让出的空间。
    private static boolean needsMeasuredWidth(TableSizing plan) {
        var table = plan.table();
        boolean measure = plan.inlineOverflow();
        for (var row : table.rows()) for (var cell : row.cells()) {
            if (cell.columns() != 1 || cell.width() != plan.columns().get(cell.column())
                    || cell.writing().vertical()) return false;
            for (var block : cell.blocks()) {
                if (block instanceof Paragraph) continue;
                if (table.width() == 0 || !(block instanceof Table inner) || row.cells().size() != table.grid().size() || cell.rows() != 1
                        || table.position() != null || table.outer() != null || inner.position() != null || inner.outer() != null
                        || inner.width() < 0 || inner.fixed() || inner.grid().size() != 1) return false;
                for (var line : inner.rows()) for (var item : line.cells()) {
                    if (!item.textOnly(true) || item.rows() != 1 || item.width() <= 0 || item.noWrap()) return false;
                }
                measure = true;
            }
        }
        return measure;
    }

    private record InnerSize(float minimum, float ideal) {}

    // 各宽度均为净内容需求。文字、内表取并集；格内边距、格间距和跨列分配由使用方处理。
    private record Content(float textMinimum, float textIdeal, float hard, float innerMinimum, float innerIdeal) {
        float minimum() { return Math.max(textMinimum, innerMinimum); }
        float ideal() { return Math.max(textIdeal, innerIdeal); }

        float minimum(Cell cell, float margin) {
            return cell.contentMinimum(margin + Math.max(.05f, minimum()), margin + textIdeal);
        }
    }

    // 独立列的首个正宽覆盖先前的自动格。其后的自动格在跨列分配完毕后仍可要求更宽。
    private record ColumnClaims(BitSet declared, BitSet positive, float[] widths, float[] following) {
        float preferred(int i, float width) { return Math.max(width, twipsUp(following[i])); }

        boolean fits(float[] grid) {
            for (int i = positive.nextSetBit(0); i >= 0; i = positive.nextSetBit(i + 1)) {
                if (preferred(i, grid[i]) > grid[i] + .01f) return false;
            }
            return true;
        }
    }

    private static float absoluteWidth(Table table, Row row, Cell cell) {
        if (table.outer() == null || cell.width() <= 0) return cell.width();
        int start = cell.column();
        return cell.width() + TableGrid.cellGap(row.spacing(), start, start + cell.columns(), table.grid().size());
    }

    private static float inset(Table table, Row row, Cell cell) {
        return table.outer() == null ? cell.horizontalInset()
                : separateLeft(row, cell) + separateRight(row, cell, table.grid().size()) + separatePadding(cell);
    }

    // 每次求网格独立测量。首选宽、跨列和自动表可以依次试算，但不能重新塑形同一段。
    // 换栏、换页、域更新或父格获得实际净宽后不复用本次需求。
    private final class Demands {
        final TableSizing plan;
        final Table table;
        final Paper paper;
        final float available, space, height;
        final IdentityHashMap<Cell, Content> cells = new IdentityHashMap<>();
        final IdentityHashMap<Table, InnerSize> tables = new IdentityHashMap<>();
        private ColumnClaims claims;

        Demands(TableSizing plan, Paper paper, float height) {
            this.plan = plan;
            this.table = plan.table();
            this.paper = paper;
            this.available = plan.available();
            this.space = plan.space();
            this.height = height;
        }

        // 普通列、跨列和含自动格的表共用同一剩余宽度。浮表及反向表仍沿用自身的坐标限制。
        float textSpace(float target, float minimum) {
            if (table.position() != null || table.bidiVisual()) return space;
            // 纸面拒绝扩张时，仍能在原首选宽内重分列宽，不能重新放开到整个版心。
            float fit = gridSpace(target, minimum);
            return fit > 0 ? fit : target;
        }

        // 首选宽已经按容器换算，百分比不能再扣缩进。越过正文时，整表能落纸才可继续扩张。
        // 返回零时撤销这次网格扩张，保留原来的列界或在剩余空间内分配。
        float gridSpace(float target, float minimum) {
            if (target <= 0 || paper == null || table.frame() != null
                    || table.rows().isEmpty()) return space;
            var row = Lists.first(table.rows());
            if (row.cells().isEmpty()) return space;
            boolean inline = table.position() == null && !table.bidiVisual();
            // 独立格距已经在列需求与容器净宽中结算。纸面边界以外框为准，不再叠加格边距。
            var outer = table.outer();
            float left = (outer == null ? Lists.first(row.cells()).borders().left() : outer.left()).width() / 2;
            float right = (outer == null ? Lists.last(row.cells()).borders().right() : outer.right()).width() / 2;
            float limit = outer != null ? space : inline ? plan.autoFitLimit(row.alignment())
                    : table.legacy() ? space : available - left - right;
            if (minimum <= target) return space;
            boolean inside = target <= limit + .01f;
            if (inside && !inline) return space;
            if (inline && available != paper.textWidth()) return inside ? limit : 0;
            // 版心决定可分配的宽度。独立格距表的缩进未扣进该宽度，仍须按各行的实际落位核对外框。
            float proposed = inside ? Math.min(limit, minimum) : minimum;
            return fitsOnPaper(table, paper, available, proposed, left, right) ? proposed : 0;
        }

        // 只有段界和显式换行强制另起竖列。自动折行取决于最终行高，不能反向撑宽列。
        private static int verticalLines(Cell cell) {
            if (!cell.writing().vertical() || cell.width() != 0 || cell.rows() != 1
                    || !cell.rowDrawings().isEmpty()) return 0;
            int lines = 0;
            for (var block : cell.blocks()) {
                if (!(block instanceof Paragraph p) || p.initial() != null || p.style().floatingFrame()) return 0;
                lines++;
                for (var item : p.inlines()) {
                    if (item.advance() == Break.LINE) lines++;
                    else if (!(item instanceof Text || item instanceof Bookmark)) return 0;
                }
            }
            return lines;
        }

        ColumnClaims columns() throws IOException {
            if (claims == null) claims = declarations(table, false);
            return claims;
        }

        // 内表向父格申报需求时还没有可继承的列界，正式分列才使用当前容器的网格。
        List<Float> sourceGrid(Table owner, boolean intrinsic) {
            return intrinsic ? owner.grid() : plan.columns();
        }

        ColumnClaims declarations(Table owner, boolean intrinsic) throws IOException {
            var columns = sourceGrid(owner, intrinsic);
            int n = columns.size();
            var declared = new BitSet(n);
            var positive = new BitSet(n);
            float[] widths = new float[n], following = new float[n];
            for (var row : owner.rows()) for (var cell : row.cells()) {
                if (cell.columns() != 1) continue;
                int i = cell.column();
                if (cell.hasPreferredWidth()) {
                    declared.set(i);
                    if (positive.get(i)) continue;
                    // dxa 0 保留零宽声明，nil 在没有正宽时回退到原网格。
                    if (cell.widthType() == Cell.WidthType.NIL) widths[i] = columns.get(i);
                    if (cell.width() > 0) {
                        positive.set(i);
                        widths[i] = absoluteWidth(owner, row, cell);
                        following[i] = 0;
                    }
                } else if (!intrinsic && declared.get(i) && cell.width() == 0) {
                    following[i] = Math.max(following[i], inset(owner, row, cell) + of(cell).ideal());
                }
            }
            return new ColumnClaims(declared, positive, widths, following);
        }

        Content of(Cell cell) throws IOException {
            var known = cells.get(cell);
            if (known != null) return known;
            int lines = verticalLines(cell);
            if (lines > 1) {
                var stack = vertical.measure(cell, height, space, lines);
                if (stack != null) {
                    var content = new Content(stack.width(), stack.width(), stack.extra(), 0, 0);
                    cells.put(cell, content);
                    return content;
                }
            }
            // 相对行和相对段落的浮图存放位置不同，给自动列的净宽约束相同。
            // 定位偏移和文字避让距离只影响摆放，不能叠加为图宽。
            float graphic = 0;
            if (!cell.writing().vertical()) {
                for (var run : cell.rowDrawings()) graphic = Math.max(graphic, wrappedWidth(run));
            }
            float low = 0, high = 0, hard = 0, innerLow = 0, innerHigh = 0;
            var blocks = cell.blocks();
            for (int i = 0; i < blocks.size(); i++) {
                var block = blocks.get(i);
                if (block instanceof Table nested) {
                    var demand = intrinsic(nested);
                    innerLow = Math.max(innerLow, TableGrid.outerWidth(nested, demand.minimum()));
                    innerHigh = Math.max(innerHigh, TableGrid.outerWidth(nested, demand.ideal()));
                } else if (block instanceof Paragraph p) {
                    if (cell.writing().vertical()) {
                        float width = p.style().lineHeight(p.base().size() * 1.2f);
                        low = Math.max(low, width);
                        high = Math.max(high, width);
                    } else {
                        for (var item : p.inlines()) {
                            if (item instanceof DrawingRun run) graphic = Math.max(graphic, wrappedWidth(run));
                        }
                        var context = i + 1 == blocks.size()
                                ? ParagraphMeasure.Context.CELL_END : ParagraphMeasure.Context.CELL;
                        var measure = text.measure(p, space, height, context);
                        low = Math.max(low, measure.minimum());
                        high = Math.max(high, measure.ideal());
                        hard = Math.max(hard, measure.widestAtom());
                    }
                }
            }
            var content = new Content(Math.max(low, graphic), Math.max(high, graphic), Math.max(hard, graphic),
                    innerLow, innerHigh);
            cells.put(cell, content);
            return content;
        }

        private static float wrappedWidth(DrawingRun run) {
            var d = run.drawing();
            return d.anchor() != null && d.anchor().contributesToCellWidth() ? d.width() : 0;
        }

        float minimumWidth(Cell cell) throws IOException {
            float width = twipsUp(cell.horizontalInset() + of(cell).minimum());
            return Math.max(.05f, Math.max(cell.reservedWidth(), width));
        }

        // 声明已按列还原。先留出独立列不可断的宽度，再按每段跨度的最大需求补差。
        // 即使跨格禁止换行，也不能按各列当前词长的比例把已能容纳它的列线挤开。
        void fitDeclaredSpans(float[] preferred, float[] minimum, List<Cell> cells) throws IOException {
            for (int i = 0; i < preferred.length; i++) preferred[i] = Math.max(preferred[i], minimum[i]);
            if (cells.isEmpty()) return;
            record Span(int start, int end) {}
            var spans = new LinkedHashMap<Span, Float>();
            for (var cell : cells) {
                if (cell.columns() == 1) continue;
                int start = cell.column();
                spans.merge(new Span(start, start + cell.columns()), minimumWidth(cell), Math::max);
            }
            spans.forEach((span, need) -> TableGrid.growSpan(preferred, minimum, span.start(), span.end(), need));
        }

        // 父格分列时内表还没有百分比基准。先传递不可断内容的下限及理想宽度，
        // 待父格分配后再按真实净宽求解 tblW、tcW。外沿由接收的父格计入。
        InnerSize intrinsic(Table inner) throws IOException {
            var known = tables.get(inner);
            if (known != null) return known;
            InnerSize size;
            if (inner.width() > 0 && (inner.fixed() || !autoColumns(inner, inner.needsContentWidths()))) {
                size = new InnerSize(inner.width(), inner.width());
            } else {
                var columns = measureColumns(inner, this, null, 0);
                // 自动布局的绝对宽度也是首选。仅用不可断内容提高下限，不能让整段理想宽反推父格。
                float minimum = Math.max(inner.width(), columns.minimumWidth());
                size = new InnerSize(minimum, inner.width() > 0 ? minimum : columns.idealWidth());
            }
            tables.put(inner, size);
            return size;
        }
    }

    // 已声明首选宽度的自动布局仍要让不可断的词占足空间。内边距单独计，
    // 即使所有词都放不下、需要强制折行，也只能压缩文字所在的部分。
    private static boolean fitsOnPaper(Table table, Paper paper, float available, float width, float left, float right) {
        if (table.position() != null) {
            float x = paper.left() + table.offset(paper, paper.left(), width);
            return x >= left && x + width + right <= paper.width();
        }
        for (var row : table.rows()) {
            float x = paper.left() + table.alignedOffset(available, width, row.alignment()) + table.separateBorderShift();
            if (x < left || x + width + right > paper.width()) return false;
        }
        return true;
    }

    private TableGrid fitText(Demands needs, float[] requested) throws IOException {
        var table = needs.table;
        var plan = needs.plan;
        float space = plan.space();
        int n = requested.length;
        float[] pad = new float[n], minimum = new float[n], ideal = new float[n];
        var spans = new ArrayList<RequiredSpan>();
        for (var row : table.rows()) for (var cell : row.cells()) {
            int i = cell.column();
            float margin = cell.horizontalInset();
            // 空白列的下限保留一个 twip。额外预留会挤压相邻不可断的文字和行内对象。
            var content = needs.of(cell);
            float low = content.minimum(cell, margin);
            // 已知首选宽时，内表只保证下限，不能按父格还未分配的百分比反推首选宽。
            float high = margin + content.textIdeal();
            if (cell.columns() == 1) {
                pad[i] = Math.max(pad[i], margin);
                minimum[i] = Math.max(minimum[i], low);
                ideal[i] = Math.max(ideal[i], high);
            } else spans.add(new RequiredSpan(i, i + cell.columns(), low));
        }
        // 跨列格只补足各列合计还容不下的部分，不向第一列重复计入边距。
        for (var span : spans) TableGrid.growSpan(requested[0] < 0 ? ideal : requested, minimum,
                span.start(), span.end(), span.width());
        float target = plan.preferred();
        reserveColumns(table, minimum, requested, Math.max(space, target));
        space = needs.textSpace(target, sum(minimum, 0, n));
        return TableGrid.fitText(target, space, requested, pad, minimum, ideal);
    }

    private record RequiredSpan(int start, int end, float width) {}

    private record ColumnWidths(float[] minimum, float[] ideal, BitSet flexible, float[] compressionFloor,
                                float[] crossing, List<RequiredSpan> required, float proportional) {
        float minimumWidth() { return sum(minimum, 0, minimum.length); }
        float idealWidth() { return Math.max(proportional, sum(ideal, 0, ideal.length)); }
    }

    // 同一份内容度量供父表求下限和本表实际分配列宽使用。列网格可能只是等宽占位值。
    private ColumnWidths measureColumns(Table table, Demands needs, float[] grid, float target)
            throws IOException {
        float space = needs.space;
        boolean intrinsic = grid == null;
        var columns = needs.sourceGrid(table, intrinsic);
        int n = columns.size();
        float proportional = 0;
        var claims = intrinsic ? needs.declarations(table, true) : needs.columns();
        var declared = claims.declared();
        float[] min = new float[n], ideal = new float[n], specified = claims.widths().clone(), margins = new float[n];
        float[] percentages = null, crossing = null, stacked = null;
        Row[] percentRows = null;
        var required = new ArrayList<RequiredSpan>();
        var breaks = new BitSet(n);
        var independent = new BitSet(n);
        boolean absolute = target > 0 && !declared.isEmpty();
        for (int pass = 0; pass < 2; pass++) {
            for (var row : table.rows()) for (var cell : row.cells()) {
                // 先量独立列，再按已有列宽比例补上跨列单元格缺少的宽度。
                if (pass == 0) breaks.set(cell.column());
                if ((cell.columns() == 1) != (pass == 0)) continue;
                // 独立边框的内边距、整条边线和格间距要逐项计入，不能按折叠边框取两者较大值。
                float pad = inset(table, row, cell);
                var content = needs.of(cell);
                float low = pad + content.minimum(), high = pad + content.ideal(), hard = pad + content.hard();
                low = cell.contentMinimum(low, high);
                int start = cell.column();
                // 内表的百分比以自然宽反推理想总宽，不能预先套父表的可用宽度。
                if (intrinsic && cell.width() < 0) proportional = Math.max(proportional, high / -cell.width());
                if (pass == 0) {
                    independent.set(start);
                    margins[start] = Math.max(margins[start], pad);
                    if (cell.writing().vertical() && content.hard() > 0) {
                        if (stacked == null) stacked = new float[n];
                        stacked[start] = Math.max(stacked[start], hard);
                    }
                    min[start] = Math.max(min[start], low);
                    ideal[start] = Math.max(ideal[start], high);
                    // 同列同时有绝对宽度和百分比时，沿用固定表格的百分比优先级。
                    if (cell.widthType() == Cell.WidthType.PCT && !intrinsic) {
                        if (percentages == null) {
                            percentages = new float[n];
                            percentRows = new Row[n];
                        }
                        if (percentRows[start] == null || -cell.width() > percentages[start]) {
                            percentages[start] = -cell.width();
                            percentRows[start] = row;
                        }
                    }
                } else {
                    int end = start + cell.columns();
                    float requested = absoluteWidth(table, row, cell);
                    if (requested < 0) requested = intrinsic ? 0 : -requested * (target > 0 ? target : space);
                    boolean measured = absolute && cell.width() > 0 && independent.nextClearBit(start) >= end;
                    boolean anchored = measured && declared.nextClearBit(start) >= end - 1;
                    if (anchored) TableGrid.preferSpan(ideal, start, end, requested, false);

                    // 上下两行错开合并且都没有独立列时，Word 不把整词宽度分摊成各子列的下限。
                    // 仍记录该宽度，空间不足时避免把整格缩成零宽。
                    int next = breaks.nextSetBit(start + 1);
                    if (absolute && next >= 0 && next < start + cell.columns() && cell.width() == 0
                            && !cell.noWrap() && cell.textOnly() && sum(min, start, start + cell.columns()) == 0) {
                        if (crossing == null) crossing = new float[n];
                        expand(crossing, cell, low);
                        required.add(new RequiredSpan(start, start + cell.columns(), hard));
                    } else {
                        // 若独立列已给出了各自的首选宽，跨格应先使用各列余量，不能等比例放大已达上限的窄列。
                        boolean autoSpan = cell.width() == 0 && target > 0 && !intrinsic && !absolute
                                && TableGrid.hasWidths(ideal, start, end);
                        if (anchored || autoSpan) TableGrid.growSpan(ideal, min, start, end, low);
                        else expand(min, cell, low);
                        // 没有独立格提供边距时，跨列下限和压缩基准必须同时计入这一格的边距。
                        int first = independent.nextSetBit(start);
                        if (first < 0 || first >= start + cell.columns()) expand(margins, cell, pad);
                    }
                    // 错开合并时，中间网格列没有独立的格。两侧格的文字已经量过，这一列只参加边距压缩。
                    int middle = start + 1;
                    if (target == 0 && table.outer() == null && cell.columns() == 2 && middle + 1 < n
                            && breaks.get(middle) && !independent.get(middle) && min[middle] == 0
                            && independent.get(start) && independent.get(middle + 1)
                            && columns.get(middle) > cell.borders().right().width() / 2) {
                        margins[middle] = Math.max(margins[middle], pad);
                    }
                    // 前面的列界待定时，noWrap 的宽度由后面的预留步骤分配，避免重复撑宽。
                    if (!anchored && (!measured || !cell.noWrap())) {
                        expand(ideal, cell, requested > 0 ? Math.max(low, requested) : high);
                    }
                }
            }
            // 指定表宽时先按独立列的 tcW 建立首选宽，再保留满足跨列约束后的宽度。
            if (percentages != null) absolute = false;
            if (absolute) for (int i = 0; i < n; i++) {
                if (!declared.get(i)) continue;
                if (pass == 0) ideal[i] = specified[i] == 0 ? 0 : Math.max(min[i], specified[i]);
                else specified[i] = ideal[i];
            }
        }
        reserveColumns(table, min, absolute ? ideal : specified, Math.max(space, target));
        if (crossing != null) {
            float demand = 0;
            for (int i = 0; i < n; i++) demand += twipsUp(Math.max(specified[i], Math.max(min[i], crossing[i])));
            if (demand > target) {
                for (int i = 0; i < n; i++) min[i] = Math.max(min[i], crossing[i]);
                required.clear();
            }
        }
        for (int i = 0; i < n; i++) {
            if (crossing == null || crossing[i] == 0 || min[i] > 0) min[i] = Math.max(.05f, twipsUp(min[i]));
            ideal[i] = twipsUp(ideal[i]);
            if (percentRows != null && percentRows[i] != null) continue;
            if (declared.get(i)) {
                ideal[i] = claims.preferred(i, specified[i]);
                // 正宽表后续按指定宽保护各列，同样使用合并后的需求。
                if (target > 0 || specified[i] == 0) specified[i] = Math.max(min[i], ideal[i]);
                if (target == 0 && !intrinsic) min[i] = Math.max(min[i], specified[i]);
            } else if (!intrinsic && ideal[i] == 0 && n > 1) ideal[i] = grid[i];
            ideal[i] = Math.max(ideal[i], min[i]);
        }
        if (percentages != null) {
            float total = TableGrid.limitPercentages(percentages);
            if (target == 0) {
                float other = 0, demand = 0;
                for (int i = 0; i < n; i++) {
                    if (percentages[i] <= 0) other += ideal[i];
                    else demand = Math.max(demand, ideal[i] / percentages[i]);
                }
                target = TableGrid.naturalWidth(space, total, other, demand);
            }
            boolean complete = total > 0 && Arrays.stream(percentRows).allMatch(row -> row != null);
            for (int i = 0; i < n; i++) {
                Row row = percentRows[i];
                if (row == null) continue;
                float unit = table.outer() == null ? 0 : row.spacing();
                float basis = Math.max(0, target - TableGrid.rowGaps(unit, row.cells().size()));
                float edge = TableGrid.cellGap(unit, i, i + 1, n);
                percentages[i] = percentages[i] * basis + edge;
                specified[i] = ideal[i] = Math.max(min[i], percentages[i]);
            }
            // 有的行省略 tcW，但整张表仍可给出一套完整百分比。与同列逐行明示时一样，
            // 某列容不下整词的缺口由其余列均摊。格间距已算入各列，不再按原百分比扣一次。
            if (complete && target > 0) {
                TableGrid.percentages(specified, percentages, min, sum(percentages, 0, n), target);
                System.arraycopy(specified, 0, ideal, 0, n);
            } else {
                // 百分比只覆盖部分列时，先保护这些列，再给同表的绝对列分配余量。
                protect(min, percentages, target);
            }
        }
        if (absolute || percentages != null) protect(min, specified, target);
        // 最宽的一行按单行格参与收缩。段界和硬换行无法合并，额外行框与段距需先保留。
        // 若连这部分都放不下，仍按原有边距压缩，不能将整表推到纸外。
        if (stacked != null) {
            for (int i = 0; i < n; i++) stacked[i] = Math.max(stacked[i], margins[i]);
            if (sum(stacked, 0, n) <= Math.max(space, target)) margins = stacked;
        }
        // 多余空间优先给自动列。百分比与绝对列混用且没有自动列时，只扩张绝对列。
        var flexible = new BitSet(n);
        if (!intrinsic && target > 0) {
            for (int i = 0; i < n; i++) if (specified[i] == 0) flexible.set(i);
            if (flexible.isEmpty() && percentRows != null) {
                for (int i = 0; i < n; i++) if (percentRows[i] == null) flexible.set(i);
            }
        }
        return new ColumnWidths(min, ideal, flexible, margins, crossing, required, proportional);
    }

    private TableGrid autoFit(Table table, Demands needs, float[] grid, float target) throws IOException {
        var columns = measureColumns(table, needs, grid, target);
        int n = grid.length;
        float[] min = columns.minimum(), ideal = columns.ideal();
        float[] crossing = columns.crossing();
        var required = columns.required();
        float minWidth = columns.minimumWidth(), idealWidth = columns.idealWidth();
        float space = needs.textSpace(target, minWidth);
        float width = Math.min(Math.max(space, target), Math.max(minWidth, target > 0 ? target : idealWidth));
        if (width < minWidth) {
            var floor = columns.compressionFloor();
            // 错位合并产生的虚列没有独立内容。取消一 twip 保底后，在零和完整边距间插值。
            // 此时下限可小于边距，不能在 squeeze 中把差值截为零。
            boolean staggered = false;
            for (int i = 1; i + 1 < n; i++) {
                if (min[i] != .05f || floor[i] <= min[i]) continue;
                minWidth -= min[i];
                min[i] = 0;
                staggered = true;
            }
            // 若去掉保底量后已能排下，只做取整，不再按反向比例拉伸零宽列。
            if (minWidth <= width) return TableGrid.rounded(min, width, null, floor);
            width = TableGrid.squeeze(grid, width, minWidth, floor, min);
            return TableGrid.rounded(grid, width, null, staggered ? floor : null);
        }
        var flex = columns.flexible();
        if (width > idealWidth && !flex.isEmpty()) {
            float total = 0;
            for (int i = flex.nextSetBit(0); i >= 0; i = flex.nextSetBit(i + 1)) total += ideal[i];
            if (total > 0 && total < idealWidth) {
                float growth = (width - idealWidth) / total;
                for (int i = flex.nextSetBit(0); i >= 0; i = flex.nextSetBit(i + 1)) ideal[i] += ideal[i] * growth;
                return TableGrid.rounded(ideal, width);
            }
        }
        for (int i = 0; i < n; i++) {
            if (width == minWidth) grid[i] = min[i];
            else if (width >= idealWidth) grid[i] = ideal[i] * width / idealWidth;
            else grid[i] = min[i] + (ideal[i] - min[i]) * (width - minWidth) / (idealWidth - minWidth);
        }
        // 长段落会把相邻跨格压窄到连一个字形都放不下。检查的是整格，不能要求每个子列均分字宽。
        if (!required.isEmpty() && required.stream().anyMatch(s -> sum(grid, s.start(), s.end()) < s.width())) {
            // 沿用已能容纳整词的列比例，只预留单字与边距。多个跨格共用同一列时取较大值。
            for (var span : required) {
                float total = sum(crossing, span.start(), span.end());
                if (total == 0) continue;
                float share = Math.min(1, span.width() / total);
                for (int i = span.start(); i < span.end(); i++) min[i] = Math.max(min[i], twipsUp(crossing[i] * share));
            }
            protect(min, grid, width);
            return TableGrid.rounded(min, width);
        }
        return TableGrid.rounded(grid, width, min);
    }

    // 按整 twip 为每格留足文字宽度，按比例分配后再取整各列的最终宽度。
    // 仅分配内容最小宽度之外的余量，空间不够时按缺口比例收缩首选宽度。
    private static void protect(float[] minimum, float[] preferred, float limit) {
        float available = limit - sum(minimum, 0, minimum.length);
        if (available <= 0) return;
        float need = 0;
        for (int i = 0; i < minimum.length; i++) need += Math.max(0, preferred[i] - minimum[i]);
        if (need <= 0) return;
        float share = Math.min(1, available / need);
        for (int i = 0; i < minimum.length; i++) minimum[i] += share * Math.max(0, preferred[i] - minimum[i]);
    }

    // 独立边框的坐标落在边线中轴。边线外半计入偏移，内半与单元格内边距一起扣除。
    public static float separateLeft(Row row, Cell cell) {
        return (cell.column() == 0 ? row.edgeGap() : row.spacing()) + cell.borders().left().width() / 2;
    }

    public static float separateRight(Row row, Cell cell, int columns) {
        return (cell.column() + cell.columns() == columns ? row.edgeGap() : row.spacing()) + cell.borders().right().width() / 2;
    }

    public static float separatePadding(Cell cell) {
        return cell.padding().left() + cell.padding().right()
                + (cell.borders().left().width() + cell.borders().right().width()) / 2;
    }

    // 先留出每列不可分的内容。保护 tcW 只能使用剩余宽度，否则会把旁边能放下的整词拆开。
    // 跨格沿用合并前的首选列界。按最小词宽比例扩张会挤压本应能放下的相邻列。
    private static void reserveColumns(Table table, float[] minimum, float[] preferred, float limit) {
        float[] reserved = null;
        for (var row : table.rows()) for (var cell : row.cells()) {
            float width = cell.noWrap() && cell.widthType() == Cell.WidthType.NIL && cell.columns() == 1
                    ? preferred[cell.column()] : cell.reservedWidth();
            if (width == 0) continue;
            if (reserved == null) reserved = minimum.clone();
            int start = cell.column(), end = start + cell.columns();
            if (cell.columns() > 1 && TableGrid.hasWidths(preferred, start, end)) {
                TableGrid.growSpan(preferred, reserved, start, end, width);
            } else expand(reserved, cell, width);
        }
        if (reserved != null) protect(minimum, reserved, limit);
    }

    private static void expand(float[] widths, Cell cell, float desired) {
        int start = cell.column(), end = start + cell.columns();
        float current = sum(widths, start, end);
        if (desired <= current) return;
        for (int i = start; i < end; i++) {
            widths[i] = current > 0 ? desired * widths[i] / current : desired / cell.columns();
        }
    }

    public static float sum(float[] values, int start, int end) {
        float total = 0;
        for (int i = start; i < end; i++) total += values[i];
        return total;
    }
}

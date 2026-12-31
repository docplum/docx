package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.chart.ChartData.Ink;
import org.docplum.docx.internal.drawing.chart.ChartEx.Node;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.model.Chart.Align.START;
import static org.docplum.docx.internal.ooxml.Xml.child;
import static org.docplum.docx.internal.ooxml.Xml.val;

/** 矩形树图按每个父节点下的正权重分配面积，缓存中的原始顺序只决定配色和同权重时的先后。 */
final class Treemap {
    private record Tile(Node node, double x, double y, double width, double height) {}

    private final ChartPlot plot;
    private final ArrayDeque<Tile> pending = new ArrayDeque<>();
    private final List<Tile> titles = new ArrayList<>();
    private final boolean parent, banner;
    private final ChartEx.HierarchyLabels labels;
    private final float size;

    Treemap(ChartPlot plot) {
        this.plot = plot;
        var data = Lists.first(plot.data.series);
        labels = new ChartEx.HierarchyLabels(plot.data);
        String mode = val(child(child(data.spec(), "layoutPr"), "parentLabelLayout"));
        parent = labels.category && !"none".equals(mode);
        banner = parent && "banner".equals(mode);
        size = plot.size;
    }

    void draw(Node root) {
        pending.add(new Tile(root, plot.left, plot.top, plot.right - plot.left, plot.bottom - plot.top));
        while (!pending.isEmpty()) {
            var tile = pending.remove();
            var node = tile.node();
            if (node.children.isEmpty()) {
                leaf(tile);
                continue;
            }
            if (node.depth == 1 && parent) {
                float title = size * 2.4f;
                if (tile.width() > size * 1.5f && tile.height() > title) {
                    titles.add(tile);
                    if (banner) {
                        plot.rect((float) tile.x(), (float) tile.y(), (float) tile.width(), title,
                                new Ink("A6A6A6"), Ink.WHITE, size / 6);
                        tile = new Tile(node, tile.x(), tile.y() + title, tile.width(), tile.height() - title);
                    }
                }
            }
            partition(tile);
        }
        // 组标题放在所有子块上层，避免后绘制的色块覆盖文字。
        for (var tile : titles) {
            text(tile.node().label, tile, true);
        }
    }

    private void leaf(Tile tile) {
        Node node = tile.node();
        plot.rect((float) tile.x(), (float) tile.y(), (float) tile.width(), (float) tile.height(),
                node.color, Ink.WHITE, size / 6);
        text(labels.text(node), tile, false);
    }

    private void text(String label, Tile tile, boolean title) {
        float width = (float) tile.width(), height = (float) tile.height();
        if (label.isBlank() || width < size * .55f || height < size) return;
        float room = Math.max(size * .51f, width - 1.5f * size);
        float pitch = size * 1.21f;
        int fit = Math.max(1, (int) (height / pitch));
        var lines = title ? List.<String>of() : ChartEx.labelLines(label, size, room, fit);
        if (lines.isEmpty()) {
            lines = List.of(label);
            room = Math.max(room, width - size * .35f);
        }
        float cap = Math.min(size * .84f, (height - pitch * (lines.size() - 1)) / 2 - size * .35f);
        float y = (float) (tile.y() + (title ? 1.54f * size : height - cap - pitch * (lines.size() - 1)));
        for (var line : lines) {
            float start = (float) tile.x() + (width - room) / 2;
            if (title) start = (float) tile.x() + size * .75f;
            plot.label(line, start, y, size, "FFFFFF", START, 0, title ? width - 1.5f * size : room);
            y += pitch;
        }
    }

    private void partition(Tile tile) {
        List<Node> children = tile.node().byWeight(false);
        var partition = new ArrayList<Tile>(children.size());
        double x = tile.x(), y = tile.y(), width = tile.width(), height = tile.height();
        double remaining = tile.node().weight;
        for (int i = 0; i < children.size() && remaining > 0 && width > 0 && height > 0;) {
            // 先沿短边铺一条。加入下一个矩形后，若该矩形的宽高比偏离 1 更多，则另起一条。
            boolean row = width < height;
            double best = Double.POSITIVE_INFINITY, sum = 0;
            int end = i;
            while (end < children.size()) {
                double weight = children.get(end).weight;
                double next = sum + weight;
                double along = weight / next, across = next / remaining;
                double ratio = row ? width * along / (height * across) : width * across / (height * along);
                double score = Math.abs(1 - ratio);
                if (end > i && score > best) break;
                best = score;
                sum = next;
                end++;
            }
            double share = end == children.size() ? 1 : Math.min(1, sum / remaining);
            double start = row ? x : y;
            for (; i < end; i++) {
                var child = children.get(i);
                double fraction = child.weight / sum;
                double w = width * (row ? fraction : share), h = height * (row ? share : fraction);
                var next = new Tile(child, row ? start : x, row ? y : start, w, h);
                partition.add(next);
                start += row ? w : h;
            }
            if (row) {
                y += height * share;
                height *= 1 - share;
            } else {
                x += width * share;
                width *= 1 - share;
            }
            remaining -= sum;
        }
        for (var next : Lists.reversed(partition)) pending.addFirst(next);
    }
}

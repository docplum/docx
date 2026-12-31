package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.model.Model.Drawing;
import org.docplum.docx.internal.model.drawing.Anchor.DrawingOrder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 试排向上一轮已落纸的结果取值。只有读过变更项的节组需要撤回。 */
final class PageInputs {
    sealed interface Key permits PageFields.Site, Facing {}

    // 同层的不同图形也可有相同的 relativeHeight。拟合外框会复制图形，保留的是原锚点的次序对象。
    record Facing(DrawingOrder source) implements Key {
        static Facing of(Drawing d) {
            return d.sideWrap() && d.anchor().x().facingPages() ? new Facing(d.anchor().order()) : null;
        }

        @Override public int hashCode() { return System.identityHashCode(source); }
        @Override public boolean equals(Object other) { return other instanceof Facing f && f.source == source; }
    }

    private record Snapshot(Map<PageFields.Site, String> fields, Set<Facing> even) {
        Set<Key> changes(Snapshot next) {
            var changed = new HashSet<Key>();
            changed.addAll(fields.keySet());
            changed.addAll(next.fields.keySet());
            changed.removeIf(key -> Objects.equals(fields.get(key), next.fields.get(key)));
            for (var key : even) if (!next.even.contains(key)) changed.add(key);
            for (var key : next.even) if (!even.contains(key)) changed.add(key);
            return changed;
        }
    }

    private final List<Snapshot> previous = new ArrayList<>();
    private Snapshot current = new Snapshot(Map.of(), Set.of());
    private Set<Key> changed = Set.of();
    private final Set<Key> reads = new HashSet<>();
    private boolean last;

    boolean affected(Set<Key> sites) { return !java.util.Collections.disjoint(sites, changed); }

    Set<Key> dependencies() {
        var result = Set.copyOf(reads);
        reads.clear();
        return result;
    }

    String value(PageFields.Site site) {
        reads.add(site);
        return current.fields.get(site);
    }

    // 普通正文和表格最初还没有页号。页边试排与框内定稿已知纸面，无需跨轮猜测。
    private Boolean knownSide;

    final class Sheet implements AutoCloseable {
        private final Boolean saved = knownSide;
        private Sheet(boolean odd) { knownSide = odd; }
        @Override public void close() { knownSide = saved; }
    }

    Sheet onSheet(boolean odd) { return new Sheet(odd); }

    boolean odd(Drawing drawing) {
        if (knownSide != null) return knownSide;
        var key = Facing.of(drawing);
        if (key == null) return true;
        reads.add(key);
        return !current.even.contains(key);
    }

    boolean advance(PageFields.Accepted accepted, Set<String> warnings) {
        if (last) {
            warnings.add("标题域与分页未能稳定，已按实际标题绘制，标题换行可能不准确");
            return false;
        }
        var even = new HashSet<>(current.even);
        accepted.sides.forEach((key, odd) -> {
            if (odd) even.remove(key);
            else even.add(key);
        });
        var next = new Snapshot(accepted.next(current.fields), even);
        if (current.equals(next)) return false;
        if (previous.size() >= 8 || previous.contains(next)) {
            if (!even.equals(current.even)) warnings.add("格内图片的内外侧避让与分页未能稳定，已保留最后一次完整分页");
            // 标题一旦展开成字簇便无法在画布上替换。振荡时撤回展开，避免印上过期标题。
            if (!accepted.hasTitles()) {
                if (!current.fields.equals(next.fields)) warnings.add("页码域占位与分页未能稳定，已保留最后一次完整分页并显示实际域值");
                return false;
            }
            last = true;
            var labels = new HashMap<>(current.fields);
            if (!labels.keySet().removeIf(site -> site.physical() > 0)) {
                warnings.add("标题域与分页未能稳定，已按实际标题绘制，标题换行可能不准确");
                return false;
            }
            next = new Snapshot(labels, current.even);
        }
        changed = current.changes(next);
        previous.add(current);
        current = next;
        return true;
    }
}

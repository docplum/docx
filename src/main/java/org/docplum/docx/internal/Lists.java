package org.docplum.docx.internal;

import java.util.AbstractList;
import java.util.List;
import java.util.NoSuchElementException;

/** 有序内容的首尾访问和逆序读取。空列表没有首项或末项。 */
public final class Lists {
    private Lists() {}

    public static <T> T first(List<T> items) {
        if (items.isEmpty()) throw new NoSuchElementException();
        return items.get(0);
    }

    public static <T> T last(List<T> items) {
        if (items.isEmpty()) throw new NoSuchElementException();
        return items.get(items.size() - 1);
    }

    public static <T> T removeLast(List<T> items) {
        if (items.isEmpty()) throw new NoSuchElementException();
        return items.remove(items.size() - 1);
    }

    /** 只读视图。样式级联和绘制顺序共用原列表，不复制或翻转它。 */
    public static <T> List<T> reversed(List<T> items) {
        return new AbstractList<>() {
            @Override public int size() { return items.size(); }
            @Override public T get(int index) { return items.get(size() - 1 - index); }
        };
    }
}

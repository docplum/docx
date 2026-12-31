package org.docplum.docx.internal.typography.font;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** GPOS、GSUB 共用的文字系统、功能和查找表。MATH 也用相同的字形覆盖表。 */
public class OpenTypeLayout {
    final ByteBuffer data;

    public OpenTypeLayout(ByteBuffer data) {
        this.data = data;
    }

    public boolean onlyScript(int tag) {
        if (data.limit() < 10 || u(0) != 1) return false;
        int list = u(4);
        return list >= 10 && list + 8 <= data.limit() && u(list) == 1 && data.getInt(list + 2) == tag;
    }

    record Lookup(int[] subtables, boolean ignoreMarks) {}

    // 使用指定文字系统的默认语言，缺失才使用 DFLT。保留原表中的 lookup 顺序。
    List<Lookup> lookups(int scriptTag, int featureTag, int lookupType, int extension) {
        if (u(0) != 1) return List.of();
        int scripts = u(4), features = u(6), list = u(8);
        int script = 0;
        for (int i = 0; i < u(scripts); i++) {
            int p = scripts + 2 + 6 * i;
            int tag = data.getInt(p);
            if (tag == 0x44464c54) script = offset(scripts, p + 4); // DFLT
            if (tag == scriptTag) {
                script = offset(scripts, p + 4);
                break;
            }
        }
        if (script == 0 || u(script) == 0) return List.of();
        int language = offset(script, script);
        var indices = new TreeSet<Integer>();
        for (int i = -1; i < u(language + 4); i++) {
            int idx = u(language + (i < 0 ? 2 : 6 + 2 * i));
            if (idx >= u(features)) continue;
            int record = features + 2 + 6 * idx;
            if (data.getInt(record) != featureTag) continue;
            int feature = offset(features, record + 4);
            for (int j = 0; j < u(feature + 2); j++) {
                int lookup = u(feature + 4 + 2 * j);
                if (lookup < u(list)) indices.add(lookup);
            }
        }

        var result = new ArrayList<Lookup>();
        for (int index : indices) {
            int lookup = offset(list, list + 2 + 2 * index);
            int type = u(lookup), flags = u(lookup + 2);
            if (type != lookupType && type != extension || (flags & ~8) != 0) continue;
            int count = u(lookup + 4);
            if (count == 0) continue;
            var subtables = new int[count];
            for (int i = 0; i < count; i++) {
                int sub = offset(lookup, lookup + 6 + 2 * i);
                if (type == extension) { // ExtensionPos 和 ExtensionSubst 的 Offset32 以扩展表自身为原点。
                    if (u(sub) != 1 || u(sub + 2) != lookupType) return List.of();
                    int distance = data.getInt(sub + 4);
                    if (distance < 8) return List.of();
                    sub = Math.addExact(sub, distance);
                }
                subtables[i] = sub;
            }
            result.add(new Lookup(subtables, (flags & 8) != 0));
        }
        return result;
    }

    int coverage(int start, int id) {
        if (u(start) == 1) return find(start + 4, u(start + 2), 2, id);
        if (u(start) != 2) return -1;
        int i = find(start + 4, u(start + 2), 6, id);
        int p = start + 4 + 6 * i;
        return i < 0 ? -1 : u(p + 4) + id - u(p);
    }

    int glyphClass(int start, int id) {
        if (u(start) == 1) {
            int i = id - u(start + 2);
            return i < 0 || i >= u(start + 4) ? 0 : u(start + 6 + 2 * i);
        }
        if (u(start) != 2) throw new IndexOutOfBoundsException();
        int i = find(start + 4, u(start + 2), 6, id);
        return i < 0 ? 0 : u(start + 8 + 6 * i);
    }

    // Coverage、ClassDef、PairSet 均按字形编号升序排列。六字节记录为闭区间。
    int find(int start, int count, int stride, int id) {
        int lo = 0, hi = count - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int p = start + mid * stride;
            int first = u(p);
            if (id < first) hi = mid - 1;
            else if (id > (stride == 6 ? u(p + 2) : first)) lo = mid + 1;
            else return mid;
        }
        return -1;
    }

    int offset(int base, int at) {
        return Math.addExact(base, u(at));
    }

    int u(int p) {
        return Short.toUnsignedInt(data.getShort(p));
    }
}

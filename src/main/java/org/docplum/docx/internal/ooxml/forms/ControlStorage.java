package org.docplum.docx.internal.ooxml.forms;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.UUID;

/**
 * MS-CFB §2.2–2.6。只读取小型 Microsoft Forms 存储根目录下的 contents 属性流。
 * 调用方读取的前缀最多容纳一个 FAT 扇区能寻址的数据，截断、嵌套和未知布局均沿用预览。
 */
final class ControlStorage {
    private static final int END = -2;

    private final byte[] bytes;
    private final int size;
    private final ByteBuffer fat;
    private final BitSet used = new BitSet();

    private ControlStorage(byte[] bytes) {
        this.bytes = bytes;
        var h = little(bytes);
        require(h.getLong(0) == 0xE11AB1A1E011CFD0L && h.getShort(28) == (short) 0xfffe);
        int version = h.getShort(26);
        require(version == 3 && h.getShort(30) == 9 || version == 4 && h.getShort(30) == 12);
        size = 1 << h.getShort(30);
        require(bytes.length % size == 0 && bytes.length / size - 1 <= size / 4
                && h.getShort(32) == 6 && h.getInt(56) == 4096 && h.getInt(44) == 1
                && h.getInt(68) == END && h.getInt(72) == 0);
        int sector = h.getInt(76);
        fat = h.slice(offset(sector), size).order(ByteOrder.LITTLE_ENDIAN);
        require(fat.getInt(sector * 4) == -3);
    }

    static byte[] contents(byte[] bytes, UUID expected) {
        if (bytes.length < 512) return null;
        return new ControlStorage(bytes).read(expected);
    }

    private static ByteBuffer little(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("不支持的控件存储结构");
    }

    private int offset(int sector) {
        require(sector >= 0 && sector < bytes.length / size - 1 && !used.get(sector));
        used.set(sector);
        return (sector + 1) * size;
    }

    private byte[] chain(int sector, int length) {
        var out = new ByteArrayOutputStream();
        while (sector != END) {
            out.write(bytes, offset(sector), size);
            sector = fat.getInt(sector * 4);
        }
        byte[] result = out.toByteArray();
        if (length < 0) return result;
        require(length <= result.length && length > result.length - size);
        return java.util.Arrays.copyOf(result, length);
    }

    private int length(ByteBuffer directory, int base) {
        long n = directory.getLong(base + 120);
        require(n > 0 && n <= bytes.length);
        return (int) n;
    }

    private byte[] read(UUID expected) {
        var h = little(bytes);
        var dir = little(chain(h.getInt(48), -1));
        require(dir.limit() >= 128 && dir.get(66) == 5);
        dir.position(80);
        require(expected.equals(classId(dir)));
        int record = -1;
        var pending = new ArrayDeque<Integer>();
        var seen = new BitSet();
        pending.add(dir.getInt(76));
        while (!pending.isEmpty()) {
            int id = pending.remove();
            if (id == -1) continue;
            require(id > 0 && id < dir.limit() / 128 && !seen.get(id));
            seen.set(id);
            int at = 128 * id;
            require(dir.get(at + 66) == 2 && dir.getInt(at + 76) == -1);
            pending.add(dir.getInt(at + 68));
            pending.add(dir.getInt(at + 72));
            int size = dir.getShort(at + 64);
            require(size >= 2 && size <= 64 && size % 2 == 0 && dir.getShort(at + size - 2) == 0);
            String name = new String(dir.array(), at, size - 2, StandardCharsets.UTF_16LE);
            if ("contents".equalsIgnoreCase(name)) {
                require(record == -1);
                record = at;
            }
        }
        require(record > 0);
        int n = length(dir, record);
        int sector = dir.getInt(record + 116);
        if (n >= 4096) return chain(sector, n);

        int count = h.getInt(64);
        require(count > 0 && count <= bytes.length / size);
        var miniFat = little(chain(h.getInt(60), count * size));
        var stream = chain(dir.getInt(116), length(dir, 0));
        byte[] result = new byte[n];
        seen.clear();
        for (int i = 0; i < n; i += 64) {
            require(sector >= 0 && sector < stream.length / 64 && sector < miniFat.limit() / 4 && !seen.get(sector));
            seen.set(sector);
            System.arraycopy(stream, sector * 64, result, i, Math.min(64, n - i));
            sector = miniFat.getInt(sector * 4);
        }
        require(sector == END);
        return result;
    }

    static UUID classId(ByteBuffer data) {
        long most = (Integer.toUnsignedLong(data.getInt()) << 32)
                | (Short.toUnsignedLong(data.getShort()) << 16) | Short.toUnsignedLong(data.getShort());
        return new UUID(most, Long.reverseBytes(data.getLong()));
    }
}

package org.docplum.docx.internal.export.pdf;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceCMYK;
import org.apache.pdfbox.pdmodel.graphics.color.PDICCBased;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

import java.awt.color.CMMException;
import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

final class PdfJpeg {
    private static final byte[] ICC = "ICC_PROFILE\0".getBytes(StandardCharsets.US_ASCII);
    private static final int PREFIX = 18; // marker, length, identifier, sequence, count
    private static final int HEADER = 132; // ICC header and tag count

    private record Part(int start, int end) {}

    // 同文档的不同照片可共用配置。相同照片仍走 PdfCanvas 的图像缓存。
    private final Map<ByteBuffer, PDICCBased> profiles = new HashMap<>();

    PDImageXObject embed(PDDocument pdf, byte[] jpeg, Set<String> warnings) throws IOException {
        PDImageXObject result;
        try {
            result = JPEGFactory.createFromByteArray(pdf, jpeg);
        } catch (IllegalArgumentException failure) {
            // ImageIO may reject ICC metadata before PDFBox can embed the compressed image.
            var profile = profile(jpeg);
            if (profile == null || profile.valid(jpeg)) throw failure;
            var image = JPEGFactory.createFromByteArray(pdf, profile.remove(jpeg));
            warnings.add("JPEG 的 ICC 色彩配置损坏，已忽略该配置并保留原压缩图像");
            return image;
        }
        // 原样写入 DCT 数据不会让阅读器自动使用 APP2。保留四色源的配置和原有反相解码。
        if (result.getColorSpace() instanceof PDDeviceCMYK) {
            var profile = profile(jpeg);
            if (profile != null && profile.valid(jpeg)) {
                var space = cmyk(pdf, profile.read(jpeg, profile.size()));
                if (space != null) result.setColorSpace(space);
            }
        }
        return result;
    }

    private static Profile profile(byte[] jpeg) {
        ByteBuffer input = ByteBuffer.wrap(jpeg);
        if (input.remaining() < 2 || input.getShort() != (short) 0xffd8) return null;
        Part[] parts = null;
        int size = 0;
        while (true) {
            if (input.remaining() < 2 || input.get() != -1) return null;
            while (input.hasRemaining() && jpeg[input.position()] == -1) input.get();
            if (input.remaining() < 3) return null;
            int marker = input.get() & 0xff;
            int start = input.position() - 2;
            int length = input.getShort() & 0xffff;
            if (length < 2 || length - 2 > input.remaining()) return null;
            if (marker == 0xda) break; // Never scan entropy-coded data for a marker.
            if (marker == 0 || marker == 1 || marker >= 0xd0 && marker <= 0xd9) return null;
            int end = input.position() + length - 2;
            if (marker == 0xe2 && length >= PREFIX - 2
                    && Arrays.equals(jpeg, start + 4, start + 4 + ICC.length, ICC, 0, ICC.length)) {
                int index = (jpeg[start + 16] & 0xff) - 1;
                int count = jpeg[start + 17] & 0xff;
                if (parts == null) parts = new Part[count];
                if (parts.length != count || index < 0 || index >= count || parts[index] != null) return null;
                parts[index] = new Part(start, end);
                size += end - start - PREFIX;
            }
            input.position(end);
        }
        if (parts == null) return null;
        for (var part : parts) if (part == null) return null;
        return new Profile(parts, size);
    }

    private record Profile(Part[] parts, int size) {
        // 按序号重组。文件内的物理顺序只影响损坏配置的剔除。
        private byte[] read(byte[] jpeg, int length) {
            var result = ByteBuffer.allocate(length);
            for (var part : parts) {
                int data = part.start + PREFIX;
                result.put(jpeg, data, Math.min(result.remaining(), part.end - data));
            }
            return result.array();
        }

        boolean valid(byte[] jpeg) {
            var header = ByteBuffer.wrap(read(jpeg, HEADER));
            int declared = header.getInt(0);
            return declared >= HEADER && declared <= size && header.getInt(36) == 0x61637370 // acsp
                    && Integer.toUnsignedLong(header.getInt(128)) <= (declared - HEADER) / 12;
        }

        byte[] remove(byte[] jpeg) {
            Arrays.sort(parts, Comparator.comparingInt(Part::start));
            var result = ByteBuffer.allocate(jpeg.length - size - parts.length * PREFIX);
            int from = 0;
            for (Part part : parts) {
                result.put(jpeg, from, part.start - from);
                from = part.end;
            }
            return result.put(jpeg, from, jpeg.length - from).array();
        }
    }

    private PDICCBased cmyk(PDDocument pdf, byte[] bytes) throws IOException {
        var key = ByteBuffer.wrap(bytes).asReadOnlyBuffer();
        var cached = profiles.get(key);
        if (cached != null) return cached;
        try {
            var profile = ICC_Profile.getInstance(bytes);
            if (profile.getColorSpaceType() != ColorSpace.TYPE_CMYK) return null;
        } catch (IllegalArgumentException | CMMException ignored) {
            // JPEG 已可正常嵌入。当配置与颜色通道不匹配或无法识别时保留 DeviceCMYK。
            return null;
        }
        var color = new PDICCBased(pdf);
        var stream = color.getPDStream();
        stream.getCOSObject().setInt(COSName.N, 4);
        stream.getCOSObject().setItem(COSName.ALTERNATE, PDDeviceCMYK.INSTANCE);
        try (var out = stream.createOutputStream(COSName.FLATE_DECODE)) {
            out.write(bytes);
        }
        profiles.put(key, color);
        return color;
    }
}

package org.docplum.docx.internal.export.pdf;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.filter.Filter;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.color.PDColorSpace;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.zip.DeflaterOutputStream;

/** 无损嵌入非 JPEG 媒体。索引色和灰度直接从源栅格分块写入，不保留展开的整幅色面。 */
final class PdfRaster {
    // 块长是 8 的倍数，单色蒙版只在行末补齐字节。
    private static final int BLOCK_PIXELS = 8192;

    private PdfRaster() {}

    static PDImageXObject embed(PDDocument document, byte[] bytes) throws IOException {
        var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes));
        var raster = ImageIO.read(input);
        if (raster == null) {
            input.close();
            throw new IOException("无法解码图片");
        }
        var model = raster.getColorModel();
        if (model instanceof IndexColorModel palette) {
            // 只有按黑、白顺序编码的二值图可直接把下标当作灰度。
            if (raster.getType() == BufferedImage.TYPE_BYTE_BINARY && palette.getPixelSize() == 1
                    && palette.getMapSize() == 2
                    && palette.getRGB(0) == 0xff000000 && palette.getRGB(1) == 0xffffffff) {
                return LosslessFactory.createFromImage(document, raster);
            }
            return indexed(document, raster);
        }
        boolean grayWithAlpha = model.getColorSpace() == ColorSpace.getInstance(ColorSpace.CS_GRAY)
                && model.getTransferType() == DataBuffer.TYPE_BYTE
                && model.hasAlpha() && !model.isAlphaPremultiplied()
                && model.getComponentSize(0) == 8 && model.getComponentSize(1) == 8;
        if (raster.getType() == BufferedImage.TYPE_BYTE_GRAY || grayWithAlpha) {
            var image = grayscale(document, raster, 0);
            if (grayWithAlpha) image.getCOSObject().setItem(COSName.SMASK, grayscale(document, raster, 1));
            return image;
        }
        return LosslessFactory.createFromImage(document, raster);
    }

    private static PDImageXObject indexed(PDDocument document, BufferedImage raster) throws IOException {
        var image = plane(document, raster, PDDeviceRGB.INSTANCE, 8);
        boolean binary = raster.getTransparency() == Transparency.BITMASK;
        var mask = raster.getTransparency() == Transparency.OPAQUE ? null
                : plane(document, raster, PDDeviceGray.INSTANCE, binary ? 1 : 8);
        int[] pixels = new int[Math.min(raster.getWidth(), BLOCK_PIXELS)];
        byte[] rgb = new byte[pixels.length * 3];
        byte[] alpha = mask == null ? null : new byte[binary ? (pixels.length + 7) / 8 : pixels.length];
        try (var color = new Flate(image); var opacity = mask == null ? null : new Flate(mask)) {
            for (int y = 0; y < raster.getHeight(); y++) {
                for (int x = 0; x < raster.getWidth();) {
                    int n = Math.min(pixels.length, raster.getWidth() - x);
                    raster.getRGB(x, y, n, 1, pixels, 0, n);
                    for (int j = 0, b = 0; j < n; j++) {
                        int argb = pixels[j];
                        rgb[b++] = (byte) (argb >>> 16);
                        rgb[b++] = (byte) (argb >>> 8);
                        rgb[b++] = (byte) argb;
                    }
                    color.write(rgb, 0, n * 3);
                    if (opacity != null) {
                        int count = packAlpha(pixels, n, binary, alpha);
                        opacity.write(alpha, 0, count);
                    }
                    x += n;
                }
            }
        }
        if (mask != null) image.getCOSObject().setItem(COSName.SMASK, mask);
        return image;
    }

    private static int packAlpha(int[] pixels, int n, boolean binary, byte[] alpha) {
        if (!binary) {
            for (int j = 0; j < n; j++) alpha[j] = (byte) (pixels[j] >>> 24);
            return n;
        }
        int bytes = (n + 7) / 8;
        Arrays.fill(alpha, 0, bytes, (byte) 0);
        for (int j = 0; j < n; j++) {
            if ((pixels[j] >>> 24) != 0) alpha[j / 8] |= (byte) (0x80 >>> (j % 8));
        }
        return bytes;
    }

    private static PDImageXObject plane(PDDocument document, BufferedImage raster, PDColorSpace space, int bits)
            throws IOException {
        var image = new PDImageXObject(document);
        image.getCOSObject().setItem(COSName.FILTER, COSName.FLATE_DECODE);
        image.setBitsPerComponent(bits);
        image.setWidth(raster.getWidth());
        image.setHeight(raster.getHeight());
        image.setColorSpace(space);
        return image;
    }

    // 灰阶图的样本已经是显示灰值。经 getRGB 再取一个通道会把灰度 105 提亮到 172。
    private static PDImageXObject grayscale(PDDocument document, BufferedImage raster, int band) throws IOException {
        var image = plane(document, raster, PDDeviceGray.INSTANCE, 8);
        byte[] block = new byte[Math.min(raster.getWidth(), BLOCK_PIXELS)];
        var channel = raster.getRaster().createChild(0, 0, raster.getWidth(), raster.getHeight(),
                0, 0, new int[]{band});
        try (var stream = new Flate(image)) {
            for (int y = 0; y < raster.getHeight(); y++) {
                for (int x = 0; x < raster.getWidth();) {
                    int n = Math.min(block.length, raster.getWidth() - x);
                    channel.getDataElements(x, y, n, 1, block);
                    stream.write(block, 0, n);
                    x += n;
                }
            }
        }
        return image;
    }

    // PDFBox 带过滤器的输出流在关闭时才压缩，会先缓存全部原样本。
    private static final class Flate extends DeflaterOutputStream {
        Flate(PDImageXObject image) throws IOException {
            super(image.getCOSObject().createRawOutputStream());
            def.setLevel(Filter.getCompressionLevel());
        }
    }
}

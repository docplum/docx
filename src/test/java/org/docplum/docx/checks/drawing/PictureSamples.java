package org.docplum.docx.checks.drawing;

import javax.imageio.ImageIO;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static org.docplum.docx.checks.WordXml.rel;

final class PictureSamples {
    private PictureSamples() {}

    static final String PICTURE = """
            <w:p><w:r><w:drawing><wp:inline>
            <wp:extent cx="381000" cy="254000"/>
            <a:graphic><a:graphicData><pic:pic>
            <pic:blipFill><a:blip r:embed="img"/><a:srcRect l="50000"/></pic:blipFill>
            <pic:spPr><a:xfrm flipH="1"/></pic:spPr>
            </pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>
            """;

    static final String IMAGE_REL = rel("img", "image", "media/image.png");

    static ByteArrayOutputStream colorBands() throws IOException {
        var pixels = new BufferedImage(6, 2, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 6; x++) pixels.setRGB(x, y, x < 3 ? 0x00ff00 : x < 5 ? 0xff0000 : 0x0000ff);
        }
        var png = new ByteArrayOutputStream();
        ImageIO.write(pixels, "PNG", png);
        return png;
    }

    // 无压缩、单行的分色 TIFF。每个色块有 16 个像素，便于在 JPEG 中取样。
    static byte[] separated() {
        int w = 48;
        int[][] tags = {
                {256, 4, 1, w}, {257, 4, 1, 1}, {258, 3, 4, 134}, {259, 3, 1, 1}, {262, 3, 1, 5},
                {273, 4, 1, 142}, {277, 3, 1, 4}, {278, 4, 1, 1}, {279, 4, 1, 4 * w}, {284, 3, 1, 1}
        };
        var out = ByteBuffer.allocate(142 + 4 * w).order(LITTLE_ENDIAN);
        out.putShort((short) 0x4949).putShort((short) 42).putInt(8).putShort((short) tags.length);
        for (var tag : tags) out.putShort((short) tag[0]).putShort((short) tag[1]).putInt(tag[2]).putInt(tag[3]);
        out.putInt(0).putLong(0x0008000800080008L);
        for (int x = 0; x < w; x++) out.putInt(x < 16 ? 0 : x < 32 ? 0x000000ff : 0xff000000);
        return out.array();
    }
}

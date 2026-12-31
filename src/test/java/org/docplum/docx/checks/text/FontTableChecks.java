package org.docplum.docx.checks.text;

import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.docplum.docx.internal.typography.font.KerningChecks;
import org.docplum.docx.internal.typography.font.Sbix;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.docplum.docx.checks.Assertions.require;

/** 合成 kern、GPOS、GDEF 和 sbix 字体表。 */
public record FontTableChecks(DocxFixtures docs) {
    public void run() throws IOException {
        KerningChecks.apple();
        KerningChecks.ignoredMarks();
        bitmapRecords();
    }

    private void bitmapRecords() throws IOException {
        var dot = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        dot.setRGB(0, 0, 0xff0088aa);
        byte[] png = PictureRegion.png(dot).bytes();
        var data = ByteBuffer.allocate(50 + png.length);
        data.putShort((short) 1).putShort((short) 3).putInt(1).putInt(12);
        data.putShort((short) 32).putShort((short) 72);
        data.putInt(20).putInt(20).putInt(30).putInt(38 + png.length);
        data.putShort((short) -1).putShort((short) 2).putInt(0x64757065).putShort((short) 2);
        data.putInt(0).putInt(0x706e6720).put(png);
        Path part = Files.write(docs.dir().resolve("color.sbix"), data.array());
        var sbix = new Sbix(part, 0, data.capacity());
        var b = sbix.read(1, 3);
        require(b != null && b.x() == -1 && b.y() == 2 && b.ppem() == 32 && b.drawOutline()
                        && b.image().getRGB(0, 0) == 0xff0088aa && sbix.read(0, 3) == null,
                "sbix 共用图片应保留各自原点，无位图的字形仍用轮廓");
        data.putShort(40, (short) 1);
        Files.write(part, data.array());
        require(sbix.read(1, 3) == null && new Sbix(part, 0, 50).read(2, 3) == null,
                "sbix 循环引用、越界偏移应回退至轮廓");
    }
}

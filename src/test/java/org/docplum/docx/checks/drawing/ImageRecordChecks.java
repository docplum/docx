package org.docplum.docx.checks.drawing;

import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.drawing.effects.TextEffects;
import org.docplum.docx.internal.drawing.effects.TextOutline;
import org.docplum.docx.internal.drawing.image.PictureRegion;
import org.docplum.docx.internal.drawing.metafile.MetafileChecks;
import org.docplum.docx.internal.ooxml.Xml;
import org.docplum.docx.internal.ooxml.opc.PackageSource;
import org.docplum.docx.internal.ooxml.opc.WordPackage;

import javax.imageio.ImageIO;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;
import static org.docplum.docx.checks.drawing.PictureSamples.separated;

/** TIFF、JPEG 分色、WMF 与 EMF 记录和笔画。 */
public record ImageRecordChecks(DocxFixtures docs) {
    public void run() throws IOException {
        separatedImages();
        MetafileChecks.records();
        outlineDashes();
    }

    private static void outlineDashes() {
        // 顶部横笔画前有一条四磅长的竖线，改变路径的起点也不应改变点线的位置。
        var path = new java.awt.geom.GeneralPath();
        path.moveTo(40, 26);
        path.lineTo(10, 26);
        path.lineTo(10, 30);
        path.lineTo(40, 30);
        path.closePath();
        var dots = TextOutline.border(path, new TextEffects.Pen(2, "000000", null, 1, "dot", "rnd", true));
        require(dots.contains(10, 28) && dots.contains(16, 30) && !dots.contains(13, 30),
                "双线圆点不应空心或偏离竖线与横线");
        var flat = TextOutline.border(path, new TextEffects.Pen(2, "000000", null, 1, "dot", "flat", false));
        require(flat.contains(11, 30) && !flat.contains(16, 30), "平头点线应从顶部起算");
        path.append(new java.awt.geom.Rectangle2D.Float(20, 14, 5, 22), false);
        var bands = TextOutline.border(path, new TextEffects.Pen(3, "000000", null, 1, "solid", "", true));
        require(!bands.contains(15, 30) && bands.contains(15, 29) && bands.contains(20, 29),
                "双线中部应留空，交叉处仍应保留另一条描边");
    }

    private void separatedImages() throws IOException {
        var path = docs.dir().resolve("separated.docx");
        byte[] tiff = separated();
        var jpeg = new ByteArrayOutputStream();
        require(ImageIO.write(ImageIO.read(new ByteArrayInputStream(tiff)), "jpeg", jpeg), "无法生成 CMYK JPEG");
        String links = rels(rel("a", "image", "a.tif") + rel("b", "image", "b.jpg"));
        DocxFixtures.writePackage(path, Map.of("word/_rels/document.xml.rels", links.getBytes(UTF_8),
                "word/a.tif", tiff, "word/b.jpg", jpeg.toByteArray()));
        try (var source = PackageSource.open(path)) {
            var pkg = new WordPackage(source);
            String part = "word/document.xml";
            var media = pkg.image(part, "a", null, null);
            require(media != null && media.format().equals("png"), "CMYK TIFF 不可静默丢图");
            var rgb = ImageIO.read(new ByteArrayInputStream(media.bytes()));
            require(!rgb.getColorModel().hasAlpha() && (rgb.getRGB(8, 0) & 255) > 240
                    && (rgb.getRGB(40, 0) & 255) < 64, "CMYK 黑版不能解释为 alpha 或反色");
            var original = pkg.image(part, "b", null, null);
            require(Arrays.equals(original.bytes(), jpeg.toByteArray()), "无裁剪 JPEG 应保留原始数据");
            var crop = Xml.parse(new ByteArrayInputStream("<srcRect l='25%' r='25%'/>".getBytes(UTF_8)), part);
            var clipped = pkg.image(part, "b", crop, null);
            var pixels = ImageIO.read(new ByteArrayInputStream(clipped.bytes()));
            int cyan = pixels.getRGB(12, 0);
            require(pixels.getWidth() == 24 && (cyan >>> 24) == 255 && ((cyan >>> 16) & 255) < 64
                    && (cyan & 255) > 160, "裁剪 CMYK JPEG 后应保留中间的青色块");
        }
        var rgba = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        rgba.setRGB(0, 0, 0x770055ff);
        var roundTrip = ImageIO.read(new ByteArrayInputStream(PictureRegion.png(rgba).bytes()));
        require(roundTrip.getRGB(0, 0) == 0x770055ff, "RGBA 必须保留颜色与透明度");
    }
}

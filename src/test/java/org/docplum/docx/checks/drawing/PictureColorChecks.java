package org.docplum.docx.checks.drawing;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.drawing.image.PictureRegion;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;

import javax.imageio.ImageIO;

import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.R;
import static org.docplum.docx.checks.WordXml.para;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;
import static org.docplum.docx.checks.drawing.PictureSamples.IMAGE_REL;
import static org.docplum.docx.checks.drawing.PictureSamples.PICTURE;

/** 分色转换、灰度、ICC 配置和主题填充。 */
public record PictureColorChecks(DocxFixtures docs) {
    public void run() throws IOException {
        indexedPngs();
        grayBlip(PICTURE, IMAGE_REL);
        colorBlip(PICTURE, IMAGE_REL);
        themePictureFill();
    }

    private void indexedPngs() throws IOException {
        // 横跨一次分块边界，再留下一个不满八位的尾字节。第二行互换两色。
        int width = 8201;
        for (int opacity : List.of(255, 0, 73)) {
            int[] colors = {0xffd91531, (opacity << 24) | 0x047ac9};
            int bits = opacity == 0 ? 1 : 8;
            var palette = new IndexColorModel(bits, 2, colors, 0, true, -1, java.awt.image.DataBuffer.TYPE_BYTE);
            var image = new BufferedImage(width, 2, bits == 1 ? BufferedImage.TYPE_BYTE_BINARY
                    : BufferedImage.TYPE_BYTE_INDEXED, palette);
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < width; x++) image.getRaster().setSample(x, y, 0, (x + y) % 2);
            }
            var parts = Map.of("word/media/image.png", PictureRegion.png(image).bytes());
            String body = PICTURE.replace("<a:srcRect l=\"50000\"/>", "");
            try (var pdf = docs.pdf(DocxDocument.open(docs.input(body, "", IMAGE_REL, parts)))) {
                var resources = pdf.getPage(0).getResources();
                var bitmap = (PDImageXObject) resources.getXObject(resources.getXObjectNames().iterator().next());
                var mask = bitmap.getSoftMask();
                require(opacity == 255 ? mask == null : mask != null && mask.getBitsPerComponent() == bits,
                        "索引色图片软蒙版位深错误 " + opacity);
                var rgb = bitmap.getOpaqueImage();
                var decoded = bitmap.getImage();
                for (int y = 0; y < 2; y++) {
                    for (int x = 0; x < width; x++) {
                        int argb = colors[(x + y) % 2];
                        if ((rgb.getRGB(x, y) & 0xffffff) != (argb & 0xffffff)
                                || (decoded.getRGB(x, y) >>> 24) != (argb >>> 24)) {
                            throw new AssertionError("索引色或透明度损失 " + opacity + " @ " + x + "," + y);
                        }
                    }
                }
            }
        }
    }

    private void themePictureFill() throws IOException {
        String theme = """
                <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="%s">
                <a:bgFillStyleLst><a:blipFill><a:blip r:embed="same"><a:duotone>
                  <a:schemeClr val="phClr"/><a:srgbClr val="4090F0"/>
                </a:duotone></a:blip><a:stretch/></a:blipFill></a:bgFillStyleLst></a:theme>""".formatted(R);
        var bars = new BufferedImage(3, 1, BufferedImage.TYPE_INT_RGB);
        bars.setRGB(1, 0, 0x808080);
        bars.setRGB(2, 0, 0xffffff);
        var other = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        other.setRGB(0, 0, 0xff0000);
        String rel = rel("t", "theme", "theme/test.xml") + rel("same", "image", "media/other.png");
        var parts = Map.of("word/media/other.png", PictureRegion.png(other).bytes(),
                "word/media/source.png", PictureRegion.png(bars).bytes(), "word/theme/test.xml", theme.getBytes(UTF_8),
                "word/theme/_rels/test.xml.rels", rels(rel("same", "image", "../media/source.png")).getBytes(UTF_8));
        String shape = """
                <w:r><w:drawing xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
                    xmlns:rel="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
                    xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
                  <wp:anchor><mc:AlternateContent><mc:Choice Requires="rel">
                    <wp:positionH relativeFrom="margin"><rel:pctPosHOffset>25000</rel:pctPosHOffset></wp:positionH>
                  </mc:Choice><mc:Fallback><wp:positionH relativeFrom="page"><wp:posOffset>127000</wp:posOffset>
                  </wp:positionH></mc:Fallback></mc:AlternateContent>
                  <wp:positionV relativeFrom="margin"><rel:pctPosVOffset>%d</rel:pctPosVOffset></wp:positionV>
                  <wp:extent cx="1524000" cy="381000"/><wp:wrapNone/><a:graphic><a:graphicData><wps:wsp>
                    <wps:spPr><a:prstGeom prst="rect"/>%s</wps:spPr>
                    <wps:style><a:fillRef idx="1001"><a:schemeClr val="%s"/></a:fillRef></wps:style>%s
                  </wps:wsp></a:graphicData></a:graphic></wp:anchor></w:drawing></w:r>""";
        String label = "<wps:txbx><w:txbxContent>" + para("Label") + "</w:txbxContent></wps:txbx><wps:bodyPr/>";
        String body = "<w:p>" + shape.formatted(-5000, "", "dk1", label)
                + shape.formatted(35000, "", "lt1", "") + shape.formatted(75000, "<a:noFill/>", "dk1", "") + "</w:p>";
        var doc = DocxDocument.open(docs.input(body, "", rel, parts));
        try (var file = docs.pdf(doc)) {
            var b = new PDFRenderer(file).renderImage(0);
            require(text(file, 1).equals("Label") && b.getRGB(74, 10) == 0xff000000
                            && b.getRGB(60, 10) == 0xffffffff && b.getRGB(172, 10) == 0xff4090f0
                            && b.getRGB(74, 52) == 0xffffffff && b.getRGB(172, 52) == 0xff4090f0
                            && b.getRGB(172, 90) == 0xffffffff,
                    "主题图的部件关系、双色、负百分比位置、无文字形状或无填充覆盖错误");
        }
    }

    private void colorBlip(String picture, String imageRel) throws IOException {
        // 复用同一张图和同一半幅裁剪。包含相差 1 和 2 的邻色、半透明白、75% 边界和彩色样本。
        var source = new BufferedImage(12, 1, BufferedImage.TYPE_INT_ARGB);
        source.setRGB(6, 0, 6, 1, new int[]{-1, 0xfffefefe, 0xfffdfdfd, 0x80ffffff, 0xffbfbfbf, 0xff3250be}, 0, 6);
        var parts = Map.of("word/media/image.png", PictureRegion.png(source).bytes());
        String replace = """
                <a:clrChange><a:clrFrom><a:srgbClr val="FFFFFF"/></a:clrFrom>
                  <a:clrTo><a:srgbClr val="00FF00"><a:alpha val="0"/></a:srgbClr></a:clrTo></a:clrChange>
                """;
        String threshold = "<a:biLevel thresh='75000'/>";
        String lift = "<a:lum bright='30000'/>";
        var body = new StringBuilder();
        for (var effect : List.of(replace, replace.replace("<a:clrChange>", "<a:clrChange useA='0'>"),
                "<a:biLevel thresh='75000'/>", "<a:lum bright='10000' contrast='10000'/>",
                "<a:extLst><a:biLevel thresh='0'/></a:extLst>",
                threshold + replace, replace + threshold, lift + threshold, threshold + lift,
                "<a:grayscl/>" + replace.replace("FFFFFF", "3250BE"))) {
            body.append(picture.replace("r:embed=\"img\"/>", "r:embed=\"img\">" + effect + "</a:blip>"));
        }
        var labels = DocxDocument.open(docs.input(body.toString(), "", imageRel, parts));
        try (var file = docs.pdf(labels)) {
            var colors = new java.util.HashSet<Integer>();
            for (var page : file.getPages()) {
                var resources = page.getResources();
                for (var name : resources.getXObjectNames()) {
                    if (resources.getXObject(name) instanceof org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject image) {
                        colors.add(image.getImage().getRGB(5, 0));
                    }
                }
            }
            require(colors.containsAll(List.of(0xff000000, 0xff4466e0, 0xff3250be, 0xff4d4d4d)),
                    "PDF 图片滤镜丢失或共用错误缓存");
        }
        var blocks = new BufferedImage(32, 8, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 8; y++) for (int x = 0; x < 32; x++) {
            blocks.setRGB(x, y, x < 16 ? 0xf5f5f5 : 0xe8e8e8);
        }
        var jpeg = new ByteArrayOutputStream();
        ImageIO.write(blocks, "jpeg", jpeg);
        jpegProfiles(picture, imageRel, jpeg.toByteArray());
        String keyed = picture.replace("<a:srcRect l=\"50000\"/>", "")
                .replace("r:embed=\"img\"/>", "r:embed=\"img\">" + replace + "</a:blip>");
        var photo = DocxDocument.open(docs.input(keyed, "", imageRel.replace("image.png", "image.jpg"),
                Map.of("word/media/image.jpg", jpeg.toByteArray())));
        try (var file = docs.pdf(photo)) {
            var resources = file.getPage(0).getResources();
            var names = resources.getXObjectNames().iterator();
            require(names.hasNext(), "JPEG 替色需要透明图层");
            var image = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject) resources.getXObject(names.next());
            var result = image.getImage();
            require(result.getRGB(8, 4) >>> 24 == 0 && result.getRGB(24, 4) >>> 24 == 255,
                    "JPEG 应按每通道容差去除近白色，保留超出阈值的浅灰");
        }
    }

    private static byte[] withProfile(byte[] plain, int offset, byte[] profile) {
        int length = profile.length;
        var source = ByteBuffer.allocate(plain.length + length + 36).put(plain, 0, offset);
        for (int i = 0; i < 2; i++) {
            int n = i == 0 ? 64 : length - 64;
            source.putShort((short) 0xffe2).putShort((short) (n + 16)).put("ICC_PROFILE\0".getBytes(UTF_8))
                    .put((byte) (i + 1)).put((byte) 2).put(profile, i * 64, n);
        }
        return source.put(plain, offset, plain.length - offset).array();
    }

    private void cmykProfiles(String picture, byte[] rgb) throws IOException {
        // 使用现有 PDFBox 的四色配置生成测试数据，不依赖系统配置文件。
        class CMYK extends org.apache.pdfbox.pdmodel.graphics.color.PDDeviceCMYK {
            byte[] profile() throws IOException { return getICCProfile().getData(); }
        }
        var profile = new CMYK().profile();
        var raster = ImageIO.read(new ByteArrayInputStream(PictureSamples.separated()));
        var jpeg = new ByteArrayOutputStream();
        require(ImageIO.write(raster, "jpeg", jpeg), "无法生成四色 JPEG");
        var plain = jpeg.toByteArray();
        var a = withProfile(plain, 2, profile);
        var b = withProfile(plain, 4 + Short.toUnsignedInt(ByteBuffer.wrap(plain).getShort(4)), profile);
        var mismatch = withProfile(plain, 2, rgb);
        var parts = Map.of("word/media/a.jpg", a, "word/media/b.jpg", b,
                "word/media/c.jpg", plain, "word/media/d.jpg", mismatch);
        String body = "", rels = "";
        for (String id : List.of("a", "b", "c", "d")) {
            body += picture.replace("<a:srcRect l=\"50000\"/>", "").replace("r:embed=\"img\"", "r:embed=\"" + id + "\"");
            rels += rel(id, "image", "media/" + id + ".jpg");
        }
        try (var file = docs.pdf(DocxDocument.open(docs.input(body, "", rels, parts)))) {
            var res = file.getPage(0).getResources();
            var spaces = new java.util.HashSet<org.apache.pdfbox.cos.COSStream>();
            int matched = 0, direct = 0;
            for (var name : res.getXObjectNames()) {
                var pic = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject) res.getXObject(name);
                byte[] data;
                try (var raw = pic.getCOSObject().createRawInputStream()) { data = raw.readAllBytes(); }
                if (Arrays.equals(a, data) || Arrays.equals(b, data)) {
                    var space = pic.getColorSpace();
                    require(space instanceof org.apache.pdfbox.pdmodel.graphics.color.PDICCBased, "四色图未使用源配置");
                    var icc = (org.apache.pdfbox.pdmodel.graphics.color.PDICCBased) space;
                    require(icc.getNumberOfComponents() == 4 && Arrays.equals(profile, icc.getPDStream().toByteArray()),
                            "四色图的通道或 ICC 片段次序错误");
                    spaces.add(icc.getPDStream().getCOSObject());
                    matched++;
                } else {
                    require((Arrays.equals(plain, data) || Arrays.equals(mismatch, data))
                                    && pic.getColorSpace() instanceof org.apache.pdfbox.pdmodel.graphics.color.PDDeviceCMYK,
                            "无配置或通道不匹配的四色图应保留原处理");
                    direct++;
                }
            }
            require(matched == 2 && direct == 2 && spaces.size() == 1, "四色图与共用配置数量错误");
        }
    }

    private void jpegProfiles(String picture, String imageRel, byte[] jpeg) throws IOException {
        // 两个 ICC 片段后还有与配置无关的 APP2，必须按原字节保留。
        var profile = java.awt.color.ICC_Profile.getInstance(java.awt.color.ColorSpace.CS_sRGB).getData();
        int offset = 4 + Short.toUnsignedInt(ByteBuffer.wrap(jpeg).getShort(4));
        var plain = ByteBuffer.allocate(jpeg.length + 8).put(jpeg, 0, offset)
                .putInt(0xffe20006).putInt(0x4d504600).put(jpeg, offset, jpeg.length - offset).array();
        for (boolean complete : List.of(true, false)) {
            int length = complete ? profile.length : 160;
            byte[] original = withProfile(plain, offset, Arrays.copyOf(profile, length));
            var doc = DocxDocument.open(docs.input(picture.replace("<a:srcRect l=\"50000\"/>", ""),
                    "", imageRel.replace("image.png", "image.jpg"), Map.of("word/media/image.jpg", original)));
            var output = new ByteArrayOutputStream();
            var result = doc.withLayoutFonts(docs.fonts()).writePdf(output);
            require(result.warnings().stream().anyMatch(s -> s.contains("ICC")) != complete, "ICC 提示错误");
            try (var pdf = Loader.loadPDF(output.toByteArray())) {
                var res = pdf.getPage(0).getResources();
                var pic = (org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject)
                        res.getXObject(res.getXObjectNames().iterator().next());
                try (var raw = pic.getCOSObject().createRawInputStream()) {
                    require(Arrays.equals(complete ? original : plain, raw.readAllBytes()),
                            "只能移除损坏的 ICC 分片，不能重编码 JPEG 或删除其他 APP2");
                }
            }
        }
        cmykProfiles(picture, profile);
    }

    private void grayBlip(String picture, String imageRel) throws IOException {
        // 同一裁剪、同一图片部件，只有第二个引用应用灰度。保留透明与半透明像素的底色。
        var src = new BufferedImage(6, 1, BufferedImage.TYPE_INT_ARGB);
        src.setRGB(0, 0, 6, 1, new int[]{-1, -1, -1, 0xffff0000, 0x8000ff00, 0x000000ff}, 0, 6);
        var parts = Map.of("word/media/image.png", PictureRegion.png(src).bytes());
        String effect = picture.replace("r:embed=\"img\"/>",
                "r:embed=\"img\"><a:grayscl/><a:alphaModFix amt=\"50000\"/></a:blip>");
        String hidden = picture.replace("r:embed=\"img\"/>", "r:embed=\"img\"><a:extLst><a:grayscl/></a:extLst></a:blip>");
        var doc = DocxDocument.open(docs.input(hidden + effect, "", imageRel, parts));
        try (var file = docs.pdf(doc)) {
            var resources = file.getPage(0).getResources();
            int original = 0, gray = 0;
            for (var name : resources.getXObjectNames()) {
                if (resources.getXObject(name) instanceof org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject bitmap) {
                    int red = bitmap.getOpaqueImage().getRGB(0, 0);
                    if (red == 0xffff0000) original++;
                    if (red == 0xff363636) gray++;
                }
            }
            require(original == 1 && gray == 1, "PDF 同一图片的彩色与灰度引用相互污染");
        }
    }
}

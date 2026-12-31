package org.docplum.docx.checks.drawing;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.drawing.metafile.EmfBitmap;
import org.docplum.docx.internal.drawing.metafile.Metafile;
import org.docplum.docx.internal.drawing.metafile.MetafileChecks;
import org.docplum.docx.internal.export.pdf.CaptionChecks;
import org.docplum.docx.internal.model.EmfText;
import org.docplum.docx.internal.model.Model;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import javax.imageio.ImageIO;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.rel;

/** 图元文件、剪裁、轴标题与 PDF 图例。 */
public record MetafileLayoutChecks(DocxFixtures docs) {
    public void run() throws IOException {
        metafiles();
    }

    private static byte[] wmf() {
        var out = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x9ac6cdd7).putShort((short) 0).putShort((short) 0).putShort((short) 0);
        out.putShort((short) 200).putShort((short) 100).putShort((short) 96).putInt(0);
        short checksum = 0;
        for (int i = 0; i < 20; i += 2) checksum ^= out.getShort(i);
        out.putShort(checksum);
        out.putShort((short) 1).putShort((short) 9).putShort((short) 0x300).putInt(0)
                .putShort((short) 3).putInt(7).putShort((short) 0);
        out.putInt(5).putShort((short) 0x20b).putShort((short) 100).putShort((short) 0);
        out.putInt(5).putShort((short) 0x20c).putShort((short) -100).putShort((short) 200);
        out.putInt(4).putShort((short) 0x012d).putShort((short) 0x8008);
        for (int i = 0; i < 2; i++) {
            out.putInt(7).putShort((short) 0x02fc).putShort((short) 0).putInt(i == 0 ? 0xff : 0xee8800).putShort((short) 0);
            out.putInt(4).putShort((short) 0x012d).putShort((short) i);
            out.putInt(7).putShort((short) 0x041b).putShort((short) 100).putShort((short) (100 * (i + 1)))
                    .putShort((short) 0).putShort((short) (100 * i));
        }
        out.putInt(3).putShort((short) 0);
        out.putInt(28, (out.position() - 22) / 2);
        return Arrays.copyOf(out.array(), out.position());
    }

    private static byte[] emf() {
        var out = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(1).putInt(88).putInt(0).putInt(0).putInt(199).putInt(99)
                .putInt(0).putInt(0).putInt(5000).putInt(2500).putInt(0x464d4520).putInt(65536)
                .putInt(0).putInt(6).putInt(2).putInt(0).putInt(0).putInt(0)
                .putInt(1200).putInt(800).putInt(300).putInt(200);
        out.putInt(39).putInt(24).putInt(1).putInt(0).putInt(0x408000).putInt(0);
        out.putInt(37).putInt(12).putInt(1);
        out.putInt(37).putInt(12).putInt(0x80000008);
        out.putInt(86).putInt(40).putInt(0).putInt(0).putInt(199).putInt(99).putInt(3);
        for (int v : new int[]{0, 0, 199, 0, 0, 99}) out.putShort((short) v);
        out.putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
        out.putInt(48, out.position());
        return Arrays.copyOf(out.array(), out.position());
    }

    // 两像素一行的 24 位 DIB，文件里的扫描行须补齐四字节。
    private static void dib(ByteBuffer out, int operation, int left, int right) {
        out.putInt(81).putInt(128).putInt(0).putInt(0).putInt(199).putInt(41);
        out.putInt(0).putInt(0).putInt(0).putInt(0).putInt(2).putInt(1);
        out.putInt(80).putInt(40).putInt(120).putInt(8).putInt(0).putInt(operation).putInt(200).putInt(42);
        out.putInt(40).putInt(2).putInt(1).putShort((short) 1).putShort((short) 24);
        out.putInt(0).putInt(8).putLong(0).putLong(0);
        out.putLong(left | ((long) right << 24));
    }

    private static void compressedMetafile() throws IOException {
        // 5×2 像素。底行跳过一格，写三个索引和一个填充字节，末格用重复段，顶行纯红。
        byte[] bits = {0,2,1,0, 0,3,1,0,1,0, 1,1, 0,0, 5,1, 0,1, 0,0};
        for (boolean blt : new boolean[]{true, false}) {
            int header = blt ? 108 : 80;
            int record = header + 48 + bits.length;
            var out = ByteBuffer.allocate(88 + record + 20).order(ByteOrder.LITTLE_ENDIAN);
            out.put(emf(), 0, 88).putInt(48, out.capacity()).putInt(52, 3);
            out.putInt(blt ? 77 : 81).putInt(record).putLong(0).putInt(199).putInt(41).putLong(0);
            if (blt) {
                out.putInt(200).putInt(42).putInt(MetafileChecks.COPY).putInt(1).putInt(0);
                out.putFloat(1).putLong(0).putFloat(1).putLong(0).putLong(0);
            } else out.putInt(1).putInt(0).putInt(3).putInt(2);
            out.putInt(header).putInt(48).putInt(header + 48).putInt(bits.length);
            if (blt) out.putInt(3).putInt(2);
            else out.putInt(0).putInt(MetafileChecks.COPY).putInt(200).putInt(42);
            out.putInt(40).putInt(5).putInt(2).putShort((short) 1).putShort((short) 8)
                    .putInt(1).putInt(bits.length).putLong(0).putInt(2).putInt(0).putInt(0x0000ff).putInt(0xff0000);
            int pos = out.position();
            out.put(bits).putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
            var tile = (Model.BitmapLayer) Lists.first(Metafile.decode(out.array()).layers());
            var image = ImageIO.read(new ByteArrayInputStream(tile.image().bytes()));
            require(image.getWidth() == 3 && image.getHeight() == 2 && tile.bounds().getWidth() > 100
                    && image.getRGB(1, 0) == 0xffff0000 && image.getRGB(1, 1) == 0xff0000ff
                    && image.getRGB(0, 1) == 0xffff0000 && image.getRGB(2, 1) == 0xffff0000,
                    "拉伸位图的调色板、扫描行方向或源裁剪错误");
            for (int i : new int[]{2, 6, 14, 17}) {
                out.put(pos + i, (byte) 9);
                require(Metafile.decode(out.array()) == null, "无效的 RLE8 不能输出半张图 " + i);
                out.put(pos + i, bits[i]);
            }
            if (blt) {
                out.putFloat(88 + 60, 1);
                require(Metafile.decode(out.array()) == null, "不能忽略源位图的剪切变换");
            }
        }
    }

    private static void emfLabel(ByteBuffer out, int x, int right, String text) {
        out.putInt(84).putInt(100).putInt(x).putInt(43).putInt(199).putInt(99);
        out.putInt(1).putFloat(25).putFloat(25).putInt(x).putInt(75).putInt(4).putInt(76).putInt(4);
        out.putInt(0).putInt(42).putInt(right).putInt(100).putInt(84);
        out.put(text.getBytes(java.nio.charset.StandardCharsets.UTF_16LE));
        // 原设备的步长故意过大。照抄 Dx 会把字符串的后半截移出图框。
        out.putInt(100).putInt(100).putInt(100).putInt(100);
    }

    private static java.awt.Rectangle axisInk(PDDocument file) throws IOException {
        var image = new PDFRenderer(file).renderImage(0, 4);
        var ink = new java.awt.Rectangle(0, 0, -1, -1);
        for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
            if ((image.getRGB(x, y) & 0xff) < 128) ink.add(x, y);
        }
        return ink;
    }

    private static void scaledAxisTitle() {
        var bytes = MetafileChecks.axisTitle(false);
        var emf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        int world = 0;
        while (emf.getInt(world) != 35) world += emf.getInt(world + 4); // EMR_SETWORLDTRANSFORM
        for (float scale : new float[]{.9375f, 1f}) {
            float cos = scale * (float) Math.cos(3 * Math.PI / 2);
            emf.position(world + 8).putFloat(cos).putFloat(-scale).putFloat(scale).putFloat(cos);
            var vertical = Metafile.decode(bytes);
            require(vertical != null && vertical.layers().size() == 1 && Lists.first(vertical.layers()) instanceof EmfText t
                    && t.upward() && t.x() == -90 && t.originY() == 50 && t.value().equals("Axis (£)")
                    && t.labelWidth() == 48 * scale, "缩放后的 270° 标题应保留原文、参考点和步进");
            emf.putFloat(world + 8, 1e-12f);
            require(Metafile.decode(bytes) == null, "斜排不得按直角旋转处理");
            float sin = scale * (float) Math.sin(2 * Math.PI);
            emf.position(world + 8).putFloat(scale).putFloat(sin).putFloat(-sin).putFloat(scale);
            var horizontal = Metafile.decode(bytes);
            require(horizontal != null && horizontal.layers().size() == 1 && Lists.first(horizontal.layers()) instanceof EmfText t
                    && !t.upward() && t.x() == 50 && t.originY() == 90 && t.value().equals("Axis (£)")
                    && t.style().size() == 14 * scale, "完整一周的旋转在缩放后仍应保留水平标题");
            emf.putFloat(world + 12, 1e-12f);
            require(Metafile.decode(bytes) == null, "实际剪切不得当成旋转尾数");
        }
    }

    private void axisTitle(String item, boolean compatible) throws IOException {
        var src = MetafileChecks.axisTitle(compatible);
        String links = rel("axis", "image", "media/axis.emf");
        var media = Map.of("word/media/axis.emf", src);
        String body = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>"
                + item.formatted("axis", "<a:srcRect t=\"20000\"/>") + "</w:p>";
        var doc = DocxDocument.open(docs.input(body, "", links, media));
        try (var file = docs.pdf(doc)) {
            var reader = new PDFTextStripper();
            reader.setSortByPosition(true);
            require(text(file, 1).equals("Axis(£)") && reader.getText(file).strip().equals("Axis (£)"),
                    "PDF 旋转轴标题、空格及单位应可检索且只出现一次");
            var ink = axisInk(file);
            require(ink.width > 0 && ink.height > 2 * ink.width, "PDF 轴标题应在纵向可见 " + ink);
        }
        var cut = DocxDocument.open(docs.input(body.replace("20000", "74000"), "", links, media));
        try (var file = docs.pdf(cut)) {
            require(text(file, 1).isEmpty() && !axisInk(file).isEmpty(), "被截断的轴标签应只保留可见轮廓");
        }
    }

    private void mixedMetafile(String item) throws IOException {
        var out = ByteBuffer.allocate(1200).order(ByteOrder.LITTLE_ENDIAN);
        out.put(emf(), 0, 88);
        dib(out, 0x00cc0020, 0x0000ff, 0x0000ff);
        dib(out, 0x00ee0086, 0, 0xffffff);
        int mask = out.position();
        dib(out, 0x008800c6, 0xffffff, 0xff0000);
        int font = out.position();
        out.putInt(82).putInt(332).putInt(1).putInt(-24).putInt(0).putInt(0).putInt(0).putInt(400).putLong(0);
        out.put("Arial".getBytes(java.nio.charset.StandardCharsets.UTF_16LE)).position(font + 332);
        out.putInt(37).putInt(12).putInt(1);
        out.putInt(18).putInt(12).putInt(1);
        out.putInt(22).putInt(12).putInt(24);
        int label = out.position();
        emfLabel(out, 5, 200, "A&B9");
        emfLabel(out, 130, 120, "HIDE");
        emfLabel(out, 166, 200, "CROP");
        out.putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
        out.putInt(48, out.position()).putInt(52, 12);
        byte[] data = Arrays.copyOf(out.array(), out.position());
        String body = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>"
                + item.formatted("mixed", "<a:srcRect r=\"20000\"/>") + "</w:p>";
        var doc = DocxDocument.open(docs.input(body, "", rel("mixed", "image", "media/m.emf"), Map.of("word/media/m.emf", data)));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("A&B9"), "PDF 丢失图元文字或保留了被裁掉的字符");
            var img = new PDFRenderer(file).renderImage(0, 2);
            require((img.getRGB(64, 36) & 0xffffff) == 0x0000ff && (img.getRGB(240, 36) & 0xffffff) == 0xff0000,
                    "PDF 图元蒙版、颜色或坐标有误");
        }
        var legend = ByteBuffer.wrap(data.clone()).order(ByteOrder.LITTLE_ENDIAN);
        legend.putInt(font + 16, 13).putInt(label + 52, 0x804);
        legend.position(label + 84).putInt(19).putInt(14).putInt(25).putInt(0);
        var leading = (EmfText) Metafile.decode(legend.array()).layers().stream()
                .filter(t -> t instanceof EmfText).findFirst().orElseThrow();
        leading.draw(null, run -> {
            var x = run.origins();
            float unit = x[0] / 5; // 设备原点后的第 5 个单位
            require("A&B9".equals(run.value()) && unit > 0 && Math.abs(x[1] - x[0] - 19 * unit) < .001
                    && Math.abs(x[3] - x[0] - 58 * unit) < .001 && x[4] > x[3],
                    "带平均字宽的 EMF 图例应按 Dx 排字，末步进为零仍要保留末字");
        }, f -> { throw new AssertionError("完整的图例应保留文本"); });
        legend.putChar(label + 82, '٩');
        require(Metafile.decode(legend.array()) == null, "不能把未转换的数字当作 ETO_NUMERICSLATIN 成品");
        var spaced = ByteBuffer.wrap(data.clone()).order(ByteOrder.LITTLE_ENDIAN);
        spaced.position(label + 76).put("提　　出".getBytes(java.nio.charset.StandardCharsets.UTF_16LE));
        spaced.putInt(24).putInt(10).putInt(10).putInt(24);
        var form = DocxDocument.open(docs.input(body, "", rel("mixed", "image", "media/m.emf"),
                Map.of("word/media/m.emf", spaced.array())));
        try (var file = docs.pdf(form)) {
            var x = positions(file);
            // 整图含两端共 201 个设备点，右裁 20% 后 120 磅对应原图 150 磅。
            require(Math.abs(x.get("出") - x.get("提") - 44 * 150f / 201) < .1f,
                    "裁剪缩放后应按图内字距排字 " + x);
        }
        var crop = ByteBuffer.wrap(data.clone()).order(ByteOrder.LITTLE_ENDIAN);
        crop.position(88);
        dib(crop, 0xcc0020, 0xff, 0xff0000);
        crop.putInt(88 + 32, 1).putInt(88 + 40, 1);
        var tile = (Model.BitmapLayer) Lists.first(Metafile.decode(crop.array()).layers());
        var red = ImageIO.read(new ByteArrayInputStream(tile.image().bytes()));
        require(red.getWidth() == 1 && red.getRGB(0, 0) == 0xffff0000 && tile.bounds().getWidth() > 100,
                "EMF 放大右侧裁片时应保留目标宽度");
        crop.putInt(88 + 32, 2);
        require(Metafile.decode(crop.array()) == null, "EMF 不得取出源图之外的像素");

        var rtl = ByteBuffer.wrap(data.clone()).order(ByteOrder.LITTLE_ENDIAN);
        rtl.putInt(label + 52, 0x80);
        require(Metafile.decode(rtl.array()) == null, "不可忽略多字 RTL 顺序");
        rtl.putInt(label + 44, 1).putChar(label + 76, '(');
        require(Metafile.decode(rtl.array()) == null, "不可忽略 RTL 镜像");
        rtl.putChar(label + 76, '.');
        require(Metafile.decode(rtl.array()).layers().stream().anyMatch(l -> l instanceof EmfText t
                && ".".equals(t.value())), "单独的 RTL 句点丢失");

        var empty = ByteBuffer.allocate(data.length + 100).order(ByteOrder.LITTLE_ENDIAN);
        empty.put(data, 0, 88).putInt(76).putInt(100).putLong(0).putInt(-1).putInt(-1);
        empty.putInt(88 + 40, 0xcc0020).position(188).put(data, 88, data.length - 88);
        empty.putInt(48, empty.capacity()).putInt(52, 13);
        require(Metafile.decode(empty.array()).layers().size() == Metafile.decode(data).layers().size(),
                "空边界的 EMR_BITBLT 不应使整图丢失");
        empty.putLong(88 + 16, 0);
        require(Metafile.decode(empty.array()) == null, "含端点的 1×1 边界不能跳过缺失的源图");
        for (int offset : new int[]{mask + 68, label + 48, label + 72}) {
            var bad = data.clone();
            ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).putInt(offset, Integer.MAX_VALUE);
            require(Metafile.decode(bad) == null, "损坏的图文记录不能输出半张图，偏移 " + offset);
        }
    }

    private static ByteBuffer plusRecord(ByteBuffer out, int type, int flags, int length) {
        return out.putShort((short) type).putShort((short) flags).putInt(12 + length).putInt(length);
    }

    private static void plusComment(ByteBuffer out, int start) {
        int length = out.position() - start;
        out.putInt(start, 70).putInt(start + 4, length).putInt(start + 8, length - 12).putInt(start + 12, 0x2b464d45);
    }

    private void plusGetDC(String item) throws IOException {
        // 双格式头，但蓝底只存在于 EMF+。GDI 文字在填充与描边之间，画笔和路径分属两条注释。
        var out = ByteBuffer.allocate(1200).order(ByteOrder.LITTLE_ENDIAN);
        int version = 0xdbc01002;
        out.put(emf(), 0, 88).position(104);
        plusRecord(out, 0x4001, 1, 16).putInt(version).putInt(1).putInt(96).putInt(96);
        plusRecord(out, 0x4030, 2, 4).putFloat(1);
        int transform = out.position();
        plusRecord(out, 0x402a, 0, 24).putFloat(.5f).putLong(0).putFloat(.5f).putFloat(20).putFloat(30);
        plusRecord(out, 0x4008, 0x300, 76).putInt(version).putInt(7).putInt(0);
        for (int v : new int[]{0, 0, 0, 120, 320, 120, 320, 0, 240, -40, 80, -40, 0, 0}) out.putFloat(v);
        int types = out.position();
        out.put(new byte[]{0, 1, 1, 1, 3, 3, (byte) 0x83, 0});
        plusRecord(out, 0x4014, 0x8000, 4).putInt(0xff4f81bd);
        plusRecord(out, 0x4004, 0, 0);
        plusComment(out, 88);
        int font = out.position();
        out.putInt(82).putInt(332).putInt(2).putInt(-24).putInt(0).putInt(0).putInt(0).putInt(400).putLong(0);
        out.put("Arial".getBytes(java.nio.charset.StandardCharsets.UTF_16LE)).position(font + 332);
        out.putInt(37).putInt(12).putInt(2);
        out.putInt(18).putInt(12).putInt(1);
        out.putInt(22).putInt(12).putInt(24);
        int ink = out.position() + 8;
        out.putInt(24).putInt(12).putInt(0xffffff);
        emfLabel(out, 60, 200, "READ");
        int second = out.position();
        out.position(second + 16);
        plusRecord(out, 0x4008, 0x201, 52).putInt(version).putInt(0).putInt(0x488).putInt(0).putFloat(8)
                .putInt(2).putFloat(0).putInt(2).putFloat(0).putFloat(1).putInt(version).putInt(0).putInt(0xff385d8a);
        plusRecord(out, 0x4015, 0, 4).putInt(1);
        plusRecord(out, 0x402b, 0, 0);
        plusComment(out, second);
        int end = out.position();
        out.position(end + 16);
        plusRecord(out, 0x4002, 0, 0);
        plusComment(out, end);
        out.putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
        out.putInt(48, out.position()).putInt(52, 11).putInt(56, 3);
        byte[] data = Arrays.copyOf(out.array(), out.position());
        var image = Metafile.decode(data);
        require(image != null && image.layers().size() == 3
                        && image.layers().get(0) instanceof Model.Figure bg && bg.fill().equals("4F81BD")
                        && Math.abs(bg.path().getBounds2D().getWidth() / image.width() - 160d / 201) < .001
                        && image.layers().get(1) instanceof EmfText label && label.value().equals("READ")
                        && image.layers().get(2) instanceof Model.Figure outline && outline.fill().equals("385D8A"),
                "EMF+ 不能漏掉跨注释的曲线、画笔或改变 GetDC 文字层次");
        String body = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>"
                + item.formatted("dc", "") + "</w:p>";
        var doc = DocxDocument.open(docs.input(body, "", rel("dc", "image", "media/dc.emf"), Map.of("word/media/dc.emf", data)));
        try (var file = docs.pdf(doc)) {
            var page = new PDFRenderer(file).renderImage(0, 4);
            int white = 0;
            for (int y = 100; y < 145; y++) for (int x = 170; x < 370; x++) {
                if ((page.getRGB(x, y) & 0xffffff) == 0xffffff) white++;
            }
            require(text(file, 1).equals("READ") && (page.getRGB(110, 110) & 0xffffff) == 0x4f81bd
                            && white > 50 && white < 4500,
                    "PDF 应保留蓝底与一份可见且可提取的 GetDC 白字");
        }
        for (int offset : new int[]{types + 5, second + 8, second + 16 + 12 + 36}) {
            var bad = data.clone();
            bad[offset] ^= 1;
            require(Metafile.decode(bad) == null, "残缺的 EMF+ 不得只输出 GetDC 文字 " + offset);
        }
        var unfinished = data.clone();
        unfinished[end + 16] = 0x1e; // 同长度的抗锯齿提示代替 EndOfFile。
        require(Metafile.decode(unfinished) == null, "EMF 的结束记录不能代替 EMF+ 的结束记录");
        // 只有状态和 GetDC 的 Dual 仍有完整的 GDI 图形和文字。没有 EMF+ 绘制时，不依赖状态支持程度。
        byte[] fallback = emf();
        var state = ByteBuffer.allocate(1200).order(ByteOrder.LITTLE_ENDIAN);
        state.put(data, 0, 88).position(104);
        plusRecord(state, 0x4001, 1, 16).putInt(version).putInt(1).putInt(96).putInt(96);
        plusRecord(state, 0x4024, 1, 0);
        plusRecord(state, 0x4030, 2, 4).putFloat(1);
        plusRecord(state, 0x4004, 0, 0);
        plusComment(state, 88);
        state.put(fallback, 88, fallback.length - 88 - 20);
        int color = state.position() + ink - font;
        state.put(data, font, second - font).putInt(color, 0);
        int closing = state.position();
        state.put(data, end, data.length - end);
        state.putInt(48, state.position()).putInt(52, 14);
        var gdi = Arrays.copyOf(state.array(), state.position());
        var recovered = Metafile.decode(gdi);
        require(recovered != null && recovered.layers().size() == 2
                        && Lists.first(recovered.layers()) instanceof Model.Figure triangle && triangle.fill().equals("008040")
                        && Lists.last(recovered.layers()) instanceof EmfText title && title.value().equals("READ"),
                "只有状态的 EMF+ 注释不能吞掉 GetDC 内部的 GDI 图文");
        var restored = DocxDocument.open(docs.input(body, "", rel("dc", "image", "media/dc.emf"), Map.of("word/media/dc.emf", gdi)));
        try (var file = docs.pdf(restored)) {
            var page = new PDFRenderer(file).renderImage(0, 4);
            require(text(file, 1).equals("READ") && (page.getRGB(110, 110) & 0xffffff) == 0x008040,
                    "PDF 应保留 GDI 形状和一份可提取的文字");
        }
        for (int offset : new int[]{96, 119, closing + 16}) {
            var bad = gdi.clone();
            bad[offset] ^= 1;
            require(Metafile.decode(bad) == null, "仅有状态的双格式也须验证注释长度、版本和结束记录 " + offset);
        }
        // 用同长度的未实现状态替代末尾的 ResetWorldTransform。已经读过填充、GDI 文字和描边。
        // 回退须重新验证 GDI，不能留下前一遍的图形或第二份文字，也不能误把 Only 交给 GDI。
        var mixed = data.clone();
        var bytes = ByteBuffer.wrap(mixed).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putShort(end - 12, (short) 0x4024).putShort(end - 10, (short) 1).putInt(ink, 0);
        var replayed = Metafile.decode(mixed);
        require(replayed != null && replayed.layers().size() == 1
                        && Lists.first(replayed.layers()) instanceof EmfText once && once.value().equals("READ")
                        && once.style().color().equals("000000"),
                "Dual 遇未实现的记录应重新读取 GDI 且不得重复已有图层");
        bytes.putShort(106, (short) 0);
        require(Metafile.decode(mixed) == null, "Only 缺少独立 GDI 副本，不能仅保留掉色的文字");
        bytes.putShort(106, (short) 1).putShort(transform, (short) 0x402c).putShort(transform + 2, (short) 0x2000);
        bytes.putInt(font, 0x7777);
        require(Metafile.decode(mixed) == null, "回退仍须拒绝不支持的 GDI 操作");
        // 在下一条 EMF+ 记录之后插入 GDI 备用图。Dual 继续走原有 GDI 分支，Only 忽略备用图。
        out.position(end).put(fallback, 88, fallback.length - 88 - 20).put(data, end, data.length - end);
        out.putInt(48, out.position()).putInt(52, 15);
        var copy = Arrays.copyOf(out.array(), out.position());
        var dual = Metafile.decode(copy);
        require(dual != null && dual.layers().size() == 2 && Lists.first(dual.layers()) instanceof EmfText
                        && Lists.last(dual.layers()) instanceof Model.Figure alt && alt.fill().equals("008040")
                        && alt.stroke().isEmpty(), "双格式图不得叠加备用图或对 NULL_PEN 描边");
        ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN).putShort(106, (short) 0);
        var only = Metafile.decode(copy);
        require(only != null && only.layers().size() == 3 && only.layers().get(1) instanceof EmfText
                        && Lists.last(only.layers()) instanceof Model.Figure edge && edge.fill().equals("385D8A"),
                "GetDC 在下一条 EMF+ 记录处结束");
    }

    private void plusMetafile(String item) throws IOException {
        // 独立 EMF+，96 dpi 下 72 磅的横线占 96 个设备像素。叠加半透明描边及文字。
        var out = ByteBuffer.allocate(768).order(ByteOrder.LITTLE_ENDIAN);
        out.put(emf(), 0, 88).putInt(70).putLong(0).putInt(0x2b464d45);
        int version = 0xdbc01002;
        plusRecord(out, 0x4001, 0, 16).putInt(version).putInt(1).putInt(96).putInt(96);
        plusRecord(out, 0x4030, 3, 4).putFloat(1);
        plusRecord(out, 0x4025, 0, 4).putInt(0);
        plusRecord(out, 0x402c, 0, 24).putFloat(1).putLong(0).putFloat(1).putFloat(15).putFloat(30);
        int path = out.position();
        plusRecord(out, 0x4008, 0x300, 32).putInt(version).putInt(2).putInt(0)
                .putLong(0).putFloat(72).putFloat(0).putInt(0x100);
        plusRecord(out, 0x4008, 0x201, 32).putInt(version).putLong(0).putInt(0).putFloat(3)
                .putInt(version).putInt(0).putInt(0x800066aa);
        int line = out.position();
        plusRecord(out, 0x4015, 0x8000, 4).putInt(1);
        plusRecord(out, 0x4026, 0, 4).putInt(0);
        plusRecord(out, 0x4008, 0x602, 36).putInt(version).putFloat(12).putInt(3).putLong(0)
                .putInt(5).put("DPBox".getBytes(java.nio.charset.StandardCharsets.UTF_16LE)).putShort((short) 0);
        plusRecord(out, 0x4008, 0x703, 60).putInt(version).putInt(0x6804);
        out.position(out.position() + 36).putFloat(1).putLong(0).putInt(0);
        int label = out.position();
        plusRecord(out, 0x401c, 0x8002, 32).putInt(0xff000000).putInt(3).putInt(1)
                .putFloat(15).putFloat(2).putLong(0).putChar('X').putShort((short) 0);
        plusRecord(out, 0x4002, 0, 0);
        out.putInt(92, out.position() - 88).putInt(96, out.position() - 100);
        out.putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
        out.putInt(48, out.position()).putInt(52, 3);
        var data = Arrays.copyOf(out.array(), out.position());
        var image = Metafile.decode(data);
        require(image != null && image.layers().size() == 2 && Lists.first(image.layers()) instanceof Model.Figure rule
                && rule.fill().equals("0066AA") && Math.abs(rule.opacity() - .502) < .001
                && Math.abs(rule.path().getBounds2D().getWidth() / image.width() - 96d / 201) < .001
                && Lists.last(image.layers()) instanceof EmfText,
                "EMF+ 页单位、线宽、颜色或坐标恢复错误");
        var record = ByteBuffer.allocate(100).order(ByteOrder.LITTLE_ENDIAN);
        emfLabel(record, 5, 200, "XXXX");
        CaptionChecks.labels(image, docs.fonts(), record);
        String body = "<w:p>" + item.formatted("plus", "<a:srcRect r=\"10000\"/>") + "</w:p>";
        var doc = DocxDocument.open(docs.input(body, "", rel("plus", "image", "media/p.emf"), Map.of("word/media/p.emf", data)))
                .withFontFallback("DPBox", "Calibri");
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("X"), "EMF+ 图例未进入 PDF");
        }
        plusTransparency(body, data.clone(), line);
        for (int index : new int[]{path + 16, path + 24, line + 12, label + 20, label + 4, label + 44}) {
            var bad = data.clone();
            ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).putInt(index, Integer.MAX_VALUE);
            require(Metafile.decode(bad) == null, "损坏的 EMF+ 不可输出半张图，偏移 " + index);
        }
    }

    private void plusTransparency(String body, byte[] data, int line) throws IOException {
        // 加宽 EMF+ 画笔，取样时避开阴影边缘的插值区域。
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putFloat(line - 16, 9);
        // 重画半透明横线。整图透明度作用在重合后的墨迹上，投影取相同的覆盖率。
        var overlap = Arrays.copyOf(data, data.length + 16);
        System.arraycopy(data, line, overlap, line + 16, data.length - line);
        var records = ByteBuffer.wrap(overlap).order(ByteOrder.LITTLE_ENDIAN);
        records.putInt(48, overlap.length).putInt(92, records.getInt(92) + 16).putInt(96, records.getInt(96) + 16);
        String source = body.replace("<w:p>", "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>")
                .replace("</pic:spPr>", """
                <a:effectLst><a:outerShdw dist="508000" dir="5400000">
                <a:srgbClr val="FF0000"/></a:outerShdw></a:effectLst></pic:spPr>""")
                .replace("r:embed=\"plus\"/>", "r:embed=\"plus\"><a:alphaModFix amt=\"%s\"/></a:blip>");
        var clear = data.clone();
        ByteBuffer.wrap(clear).order(ByteOrder.LITTLE_ENDIAN).putInt(line - 4, 0x0066aa);
        record Sample(byte[] image, int opacity, int white) {}
        for (var sample : new Sample[]{new Sample(data, 100000, 127), new Sample(data, 50000, 191),
                new Sample(overlap, 50000, 159), new Sample(overlap, 0, 255), new Sample(clear, 100000, 255)}) {
            var doc = DocxDocument.open(docs.input(source.formatted(sample.opacity()), "",
                    rel("plus", "image", "media/p.emf"), Map.of("word/media/p.emf", sample.image())))
                    .withFontFallback("DPBox", "Calibri");
            try (var file = docs.pdf(doc)) {
                require(text(file, 1).equals("X"), "透明组合必须保留一次可提取图例");
                var raster = new PDFRenderer(file).renderImage(0, 4);
                // 蓝线红通道和向下 40 磅的红影绿通道均应只剩透出的白底。
                int rule = raster.getRGB(45 * 4, 24 * 4) >> 16 & 255;
                int shadow = raster.getRGB(45 * 4, (24 + 40) * 4) >> 8 & 255;
                require(Math.abs(rule - sample.white()) < 5 && Math.abs(shadow - sample.white()) < 5,
                        "EMF+ 矢量或投影透明度错误 " + rule + "/" + shadow + "，应为 " + sample.white());
            }
        }
    }

    private void embeddedMetafile() {
        byte[] embedded = emf(), base = wmf();
        var bits = ByteBuffer.wrap(embedded).order(ByteOrder.LITTLE_ENDIAN);
        short checksum = -1;
        while (bits.hasRemaining()) checksum ^= bits.getShort();
        var both = ByteBuffer.allocate(base.length + 2 * 44 + embedded.length).order(ByteOrder.LITTLE_ENDIAN);
        both.put(base, 0, 40);
        for (int offset : new int[]{0, 48}) {
            int size = offset == 0 ? 48 : embedded.length - offset;
            both.putInt((44 + size) / 2).putShort((short) 0x0626).putShort((short) 15).putShort((short) (34 + size))
                    .putInt(0x43464d57).putInt(1).putInt(0x10000).putShort(offset == 0 ? checksum : (short) 0)
                    .putInt(0).putInt(2).putInt(size).putInt(embedded.length - offset - size).putInt(embedded.length)
                    .put(embedded, offset, size);
        }
        both.put(base, 40, base.length - 40).putInt(28, (both.capacity() - 22) / 2);
        require(Lists.first(Metafile.decode(both.array()).layers()) instanceof Model.Figure triangle
                && "008040".equals(triangle.fill()), "完整的两段 WMFC 应还原内嵌 EMF");
        both.putShort(40 + 22, (short) (checksum + 1));
        require(Metafile.decode(both.array()).layers().size() == 2, "WMFC 校验不符时仍可使用完整 WMF");
        both.putInt(40 + 36, 0);
        require(Metafile.decode(both.array()) == null, "WMFC 两段长度相悖时不得越过记录边界");
        both.putInt(40 + 40, Integer.MAX_VALUE);
        require(Metafile.decode(both.array()) == null, "分配内嵌图之前应校验实际长度");
    }

    private static void printPreview() {
        var out = ByteBuffer.allocate(320).order(ByteOrder.LITTLE_ENDIAN);
        out.put(wmf(), 0, 40).putInt(34, 38);
        out.putInt(6).putShort((short) 0x0626).putShort((short) 38).putShort((short) 2).putShort((short) 1);
        out.putInt(9).putShort((short) 0x0626).putShort((short) 15).putShort((short) 8).put("MSPUBEPS".getBytes(UTF_8));
        int data = out.position();
        out.putInt(7).putShort((short) 0x0626).putShort((short) 37).putShort((short) 3)
                .putShort((short) 1).put((byte) '%').put((byte) 0);
        out.putInt(4).putShort((short) 0x0104).putShort((short) 11);
        out.putInt(7).putShort((short) 0x041b).putShort((short) 80).putShort((short) 120).putInt(0);
        out.putInt(4).putShort((short) 0x0104).putShort((short) 13);
        int bitmap = out.position();
        int and = 0x008800c6, paint = 0x00ee0086;
        for (int op : new int[]{and, paint}) {
            out.putInt(38).putShort((short) 0x0f43).putInt(op).putShort((short) 0)
                    .putShort((short) 1).putShort((short) 2).putInt(0)
                    .putShort((short) 10).putShort((short) 120).putInt(0);
            var pair = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN);
            if (op == and) dib(pair, op, 0xffffff, 0);
            else dib(pair, op, 0, 0x0000ff);
            out.put(pair.array(), 80, 48);
        }
        out.putInt(3).putShort((short) 0).putInt(28, (out.position() - 22) / 2);
        byte[] bytes = Arrays.copyOf(out.array(), out.position());
        var image = Metafile.decode(bytes);
        require(image != null && image.layers().size() == 1 && Lists.first(image.layers()) instanceof Model.BitmapLayer,
                "WMF 应只画一次成对位图，不能画打印占位矩形");
        for (int at : new int[]{data + 6, data + 8, data + 10, bitmap + 10, bitmap + 76 + 10}) {
            var bad = ByteBuffer.wrap(bytes.clone()).order(ByteOrder.LITTLE_ENDIAN);
            bad.putShort(at, (short) 7);
            require(Metafile.decode(bad.array()) == null, "不能跳过无法识别的打印记录或调色板 " + at);
        }
    }

    private void classicMetafile(String item) throws IOException {
        var out = ByteBuffer.allocate(360).order(ByteOrder.LITTLE_ENDIAN);
        out.put(wmf(), 0, 40).putInt(34, 37);
        out.putInt(4).putShort((short) 0x0102).putShort((short) 1);
        out.putInt(4).putShort((short) 0x012e).putShort((short) 24);
        int font = out.position();
        out.putInt(28).putShort((short) 0x02fb).putShort((short) -20).putLong(0);
        out.position(font + 24).put("Arial".getBytes(UTF_8)).position(font + 56);
        out.putInt(4).putShort((short) 0x012d).putShort((short) 0);
        int label = out.position();
        out.putInt(9).putShort((short) 0x0a32).putShort((short) 80).putShort((short) 10)
                .putShort((short) 3).putShort((short) 0).put((byte) 0x93).put((byte) 'A').put((byte) 0x94).put((byte) 0);
        out.putInt(7).putShort((short) 0x02fc).putShort((short) 0).putInt(0x336699).putShort((short) 0);
        out.putInt(4).putShort((short) 0x012d).putShort((short) 1);
        int brush = out.position();
        out.putInt(9).putShort((short) 0x061d).putInt(0x00f00021).putShort((short) 1)
                .putShort((short) 90).putShort((short) 1).putShort((short) 1);
        out.putInt(3).putShort((short) 0x001e);
        for (int n : new int[]{200, 100}) {
            out.putInt(7).putShort((short) (n == 200 ? 0x0416 : 0x0415))
                    .putShort((short) 40).putShort((short) n).putInt(0);
        }
        int bitmap = out.position();
        out.putInt(37).putShort((short) 0x0b41).putInt(0xcc0020).putShort((short) 1).putShort((short) 2)
                .putInt(0).putShort((short) 40).putShort((short) 200).putInt(0);
        var sample = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN);
        dib(sample, 0xcc0020, 0x0000ff, 0xff0000);
        out.put(sample.array(), 80, 48);
        out.putInt(4).putShort((short) 0x0127).putShort((short) -1);
        out.putInt(3).putShort((short) 0).putInt(28, (out.position() - 22) / 2);
        byte[] bytes = Arrays.copyOf(out.array(), out.position());
        String body = "<w:p><w:pPr><w:spacing w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>"
                + item.formatted("classic", "") + "</w:p>";
        var doc = DocxDocument.open(docs.input(body, "", rel("classic", "image", "media/c.wmf"),
                Map.of("word/media/c.wmf", bytes)));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("“A”"), "PDF 没有保留 WMF 的文字");
        }
        var local = bytes.clone();
        local[font + 19] = 1;
        require(Metafile.decode(local) == null, "本机字符集不明确时不应猜测高位字符");
        local[label + 14] = 'B';
        local[label + 16] = 'C';
        require(Metafile.decode(local) != null, "WMF 系统默认字符集中的 ASCII 字符不可丢失");
        local[font + 19] = (byte) 204;
        local[label + 14] = (byte) 0xc6;
        var cyrillic = Metafile.decode(local);
        require(cyrillic != null && cyrillic.layers().stream()
                .anyMatch(layer -> layer instanceof EmfText t && "ЖAC".equals(t.value())), "WMF 西里尔字符集");
        local[font + 19] = (byte) 128;
        local[label + 14] = (byte) 0x93;
        local[label + 15] = (byte) 0xfa;
        require(Metafile.decode(local).layers().stream().anyMatch(l -> l instanceof EmfText t
                && "日C".equals(t.value())), "WMF 日语双字节字符集");
        local[label + 16] = (byte) 0x93;
        require(Metafile.decode(local) == null, "WMF 不能补猜残缺的双字节字符");
        var rotated = ByteBuffer.wrap(bytes.clone()).order(ByteOrder.LITTLE_ENDIAN);
        rotated.putShort(font - 2, (short) 0).putShort(font + 10, (short) 900);
        rotated.put(label + 14, (byte) 'A').put(label + 16, (byte) 'C');
        require(Lists.first(Metafile.decode(rotated.array()).layers()) instanceof Model.Figure tick
                && tick.path().getBounds2D().getHeight() > tick.path().getBounds2D().getWidth(),
                "WMF 旋转刻度应沿纵轴绘制");
        rotated.putShort(font + 10, (short) 200);
        require(Metafile.decode(rotated.array()) == null, "未支持的角度不得转成横排");

        var pat = ByteBuffer.allocate(bytes.length + 24).order(ByteOrder.LITTLE_ENDIAN);
        pat.put(bytes, 0, brush).putInt(12).putShort((short) 0x0940).putInt(0xf00021).putInt(0).putShort((short) 0)
                .putShort((short) -1).putShort((short) 90).putShort((short) 2).putShort((short) 1)
                .put(bytes, brush, bytes.length - brush).putInt(28, (pat.capacity() - 22) / 2);
        require(Metafile.decode(pat.array()).layers().get(1) instanceof Model.Figure f
                && f.fill().equals("996633") && f.path().getBounds2D().getY() == 1, "WMF 无位图画刷的负高度");
        pat.putInt(brush + 6, 0xcc0020);
        require(Metafile.decode(pat.array()) == null, "WMF 缺少源位图时不得当作画刷");
        embeddedMetafile();
        printPreview();
        // META_DIBBITBLT 没有单独的源宽高，绘制区与位图都是 2 × 1。
        var blit = ByteBuffer.allocate(bytes.length - 4).order(ByteOrder.LITTLE_ENDIAN);
        blit.put(bytes, 0, bitmap).putInt(35).putShort((short) 0x0940).putInt(0xcc0020)
                .putInt(0).putShort((short) 1).putShort((short) 2).putInt(0)
                .put(bytes, bitmap + 26, bytes.length - bitmap - 26);
        blit.putInt(28, (blit.capacity() - 22) / 2).putInt(34, 35);
        var classic = Metafile.decode(blit.array());
        require(classic != null && classic.layers().stream().anyMatch(Model.BitmapLayer.class::isInstance),
                "WMF 非拉伸位图丢失");
        for (int at : new int[]{label + 10, brush + 6, bitmap + 6, bitmap + 26, bitmap + 58}) {
            var bad = bytes.clone();
            ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).putInt(at, Integer.MAX_VALUE);
            require(Metafile.decode(bad) == null, "不完整的 WMF 不得部分输出 " + at);
        }
    }

    // 等比例映射下窗口坐标向上，区域剪裁按设备像素，矩形剪裁仍在逻辑坐标中。
    private static void isotropicMetafile() {
        var src = emf();
        var out = ByteBuffer.allocate(1100).order(ByteOrder.LITTLE_ENDIAN);
        out.put(src, 0, 88);
        out.putInt(17).putInt(12).putInt(7);
        out.putInt(9).putInt(16).putInt(2400).putInt(2400);
        out.putInt(75).putInt(64).putInt(48).putInt(5);
        out.putInt(32).putInt(1).putInt(1).putInt(16);
        for (int i = 0; i < 2; i++) out.putInt(20).putInt(25).putInt(90).putInt(65);
        out.putInt(30).putInt(24).putInt(90).putInt(-45).putInt(255).putInt(-210);
        out.put(src, 88, 48);
        out.putInt(43).putInt(24).putInt(30).putInt(-30).putInt(300).putInt(-270);
        out.putInt(75).putInt(16).putInt(0).putInt(5);
        int font = out.position();
        out.putInt(82).putInt(332).putInt(2).putInt(-24).putInt(0).putInt(0).putInt(0).putInt(400).putLong(0);
        out.put("Arial".getBytes(java.nio.charset.StandardCharsets.UTF_16LE)).position(font + 332);
        out.putInt(37).putInt(12).putInt(2);
        out.putInt(18).putInt(12).putInt(1);
        out.putInt(22).putInt(12).putInt(24);
        int label = out.position();
        emfLabel(out, 90, 200, "1234");
        out.putFloat(label + 32, -25).putInt(label + 40, -120).putInt(label + 52, 0);
        out.putInt(11).putInt(16).putInt(1200).putInt(1200);
        out.putInt(38).putInt(28).putInt(3).putInt(0).putInt(5).putInt(0).putInt(0);
        out.putInt(37).putInt(12).putInt(3);
        out.putInt(43).putInt(24).putInt(10).putInt(20).putInt(50).putInt(60);
        out.putInt(95).putInt(52).putInt(4).putLong(0).putLong(0).putInt(0).putInt(1).putLong(0).putLong(0);
        out.putInt(37).putInt(12).putInt(4);
        out.putInt(43).putInt(24).putInt(60).putInt(20).putInt(90).putInt(60);
        out.putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
        out.putInt(48, out.position()).putInt(52, 23).putInt(56, 5);
        var data = Arrays.copyOf(out.array(), out.position());
        var media = Metafile.decode(data);
        require(media != null && media.layers().size() == 4, "等比例图丢了绘制记录");
        double x = media.width() / 201d, y = media.height() / 101d;
        var box = ((Model.Figure) Lists.first(media.layers())).path().getBounds2D();
        require(Math.abs(box.getX() - 30 * x) < .01 && Math.abs(box.getY() - 25 * y) < .01
                && Math.abs(box.getMaxX() - 85 * x) < .01 && Math.abs(box.getMaxY() - 65 * y) < .01,
                "设备裁剪区与反向逻辑矩形的交集错误 " + box);
        require(media.layers().get(1) instanceof EmfText t && t.value().equals("1234")
                && Math.abs(t.originY() - 40 * y) < .01 && Math.abs(t.style().size() - 8 * y) < .01,
                "向上的坐标系不应翻转兼容模式的文字");
        var wide = (Model.Figure) media.layers().get(2);
        var cosmetic = (Model.Figure) media.layers().get(3);
        double pixel = Math.sqrt(x * y);
        require(Math.abs(wide.weight() - 2.5 * pixel) < .001 && Math.abs(cosmetic.weight() - pixel) < .001,
                "等比例映射下实线宽度按逻辑单位换算，设备笔应保留一个像素");
        box = wide.path().getBounds2D();
        require(Math.abs(box.getY() - 10 * y) < .01 && Math.abs(box.getMaxX() - 25 * x) < .01,
                "明示视口范围未生效 " + box);
        var record = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        record.putInt(font + 20, 900).putInt(label - 4, 0); // 旋转文字按左上角定位。
        var turned = Metafile.decode(data);
        require(turned != null && turned.layers().get(1) instanceof Model.Figure f
                && f.path().getBounds2D().getHeight() > f.path().getBounds2D().getWidth(),
                "旋转刻度应保留字形方向");
        record.putInt(font + 20, 450);
        require(Metafile.decode(data) == null, "无法处理的旋转不应生成不完整图像");
    }

    private static void clippedWmfPens() throws IOException {
        // 同一裁剪区内的三条水平线，窗口倒置。宽 1 映射成 0.2 像素，中心落在 y=200.2。
        var out = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        out.put(wmf(), 0, 68).putInt(34, 8);
        out.putShort(46, (short) 4000).putShort(56, (short) -4000).putShort(58, (short) 8000);
        out.putInt(7).putShort((short) 0x0416).putShort((short) 0).putShort((short) 7000)
                .putShort((short) 4000).putShort((short) 1000);
        // 上方的异或矩形让整图走像素合成，随后恢复普通画笔。
        int mode = out.position() + 6;
        out.putInt(4).putShort((short) 0x0104).putShort((short) 7);
        out.putInt(7).putShort((short) 0x041b).putShort((short) 3700).putShort((short) 2000)
                .putShort((short) 3800).putShort((short) 1500);
        out.putInt(4).putShort((short) 0x0104).putShort((short) 13);
        for (short i = 0; i < 3; i++) {
            short y = (short) (2999 - 1000 * i);
            out.putInt(8).putShort((short) 0x02fa).putShort((short) (i == 2 ? 5 : 6))
                    .putShort((short) (i == 1 ? 11 : 1)).putShort((short) 0).putInt(0);
            out.putInt(4).putShort((short) 0x012d).putShort(i);
            out.putInt(8).putShort((short) 0x0325).putShort((short) 2)
                    .putShort((short) 0).putShort(y).putShort((short) 8000).putShort(y);
        }
        out.putInt(3).putShort((short) 0);
        out.putInt(28, (out.position() - 22) / 2);
        var bytes = Arrays.copyOf(out.array(), out.position());
        var media = Metafile.decode(bytes);
        require(media != null && Lists.first(media.layers()) instanceof Model.BitmapLayer, "WMF 异或图未合成");
        var png = ((Model.BitmapLayer) Lists.first(media.layers())).image();
        var pixels = ImageIO.read(new ByteArrayInputStream(png.bytes()));
        for (int x = 0; x < pixels.getWidth(); x++) {
            int ink = x >= 200 && x < 1400 ? 0xff000000 : 0;
            require(pixels.getRGB(x, 200) == ink && pixels.getRGB(x, 199) == 0 && pixels.getRGB(x, 201) == 0,
                    "WMF 细轮廓应连续、单像素且不越过裁剪区");
            int rows = 0;
            for (int y = 398; y <= 402; y++) if (pixels.getRGB(x, y) >>> 24 != 0) rows++;
            require(rows == (ink == 0 ? 0 : 2) && pixels.getRGB(x, 400) == ink && pixels.getRGB(x, 600) == 0,
                    "粗线应保持原宽，NULL_PEN 和背景应保持透明");
        }
        bytes[mode] = 13;
        var vector = Metafile.decode(bytes);
        require(vector != null && vector.layers().size() == 3 && vector.layers().get(1) instanceof Model.Figure line
                        && Math.abs(line.path().getBounds2D().getHeight() - .025) < .0001,
                "非合成的 WMF 细线须保留原始矢量宽度");
    }

    private static void rasterMetafiles() throws IOException {
        // 两个相交的红色异或矩形覆盖蓝底。相交位置应恢复蓝色，单次覆盖为品红色。
        var out = ByteBuffer.allocate(384).order(ByteOrder.LITTLE_ENDIAN);
        out.put(wmf(), 0, 68).putInt(34, 9);
        out.putInt(7).putShort((short) 0x0416).putShort((short) 0).putShort((short) 200)
                .putShort((short) 100).putShort((short) 0);
        out.putInt(9).putShort((short) 0x00f7).putShort((short) 0x300).putShort((short) 2)
                .putInt(0xff0000).putInt(0xff);
        out.putInt(4).putShort((short) 0x0234).putShort((short) 0);
        int brush = out.position();
        for (int i = 0; i < 2; i++) {
            out.putInt(7).putShort((short) 0x02fc).putShort((short) 0).putInt(0x01000000 | i).putShort((short) 0);
            out.putInt(4).putShort((short) 0x012d).putShort((short) (i + 1));
            if (i == 1) out.putInt(4).putShort((short) 0x0104).putShort((short) 7);
            out.putInt(7).putShort((short) 0x041b).putShort((short) 100).putShort((short) (200 - i * 50)).putInt(0);
        }
        out.putInt(7).putShort((short) 0x041b).putShort((short) 100).putShort((short) 200)
                .putShort((short) 0).putShort((short) 50);
        out.putInt(3).putShort((short) 0);
        if (out.position() % 4 != 0) out.putShort((short) 0);
        out.putInt(28, (out.position() - 22) / 2);
        var bytes = Arrays.copyOf(out.array(), out.position());
        var image = Metafile.decode(bytes);
        require(image != null && Lists.first(image.layers()) instanceof Model.BitmapLayer,
                "WMF 的调色板、倒置坐标和逐像素异或应当一同生效");
        var tile = ((Model.BitmapLayer) Lists.first(image.layers())).image();
        var pixels = ImageIO.read(new ByteArrayInputStream(tile.bytes()));
        require(pixels.getRGB(pixels.getWidth() / 10, 1) == 0xffff00ff
                && pixels.getRGB(pixels.getWidth() / 2, 1) == 0xff0000ff, "重复异或未恢复底色");
        bytes[brush + 8] = 2;
        require(Metafile.decode(bytes) == null, "调色板越界不能回落到黑色");

        // 一行 3 个像素，源/目标矩形沿用补齐后的 4。只能用于完整的 32 位 SRCCOPY。
        out.clear().put(emf(), 0, 88).putInt(16, 3).putInt(20, 0).putInt(52, 3);
        int start = out.position();
        dib(out, MetafileChecks.COPY, 0, 0);
        out.putInt(start + 4, 132).putInt(start + 40, 4).putInt(start + 60, 12)
                .putInt(start + 72, 4).putInt(start + 76, 1).putInt(start + 84, 3)
                .putShort(start + 94, (short) 32).putInt(start + 100, 12);
        out.putInt(start + 120, 0xff0000).putInt(0x00ff00);
        out.putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
        out.putInt(48, out.position());
        bytes = Arrays.copyOf(out.array(), out.position());
        var bitmap = ImageIO.read(new ByteArrayInputStream(EmfBitmap.decode(bytes)));
        require(bitmap.getWidth() == 3 && bitmap.getRGB(0, 0) == 0xffff0000
                && bitmap.getRGB(2, 0) == 0xff00ff00, "补齐字节不应变成空白列");
        bytes[start + 40] = 5;
        require(EmfBitmap.decode(bytes) == null, "超出补齐范围的位图必须拒绝");

        // 单幅黑白 SRCAND 图的白色保留底色，黑色必须可见。
        out.clear().put(emf(), 0, 88);
        dib(out, 0x008800c6, 0, 0xffffff);
        out.putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
        out.putInt(48, out.position()).putInt(52, 3);
        byte[] single = Arrays.copyOf(out.array(), out.position());
        var logo = Metafile.decode(single);
        require(logo != null && Lists.first(logo.layers()) instanceof Model.BitmapLayer, "单幅黑白 SRCAND 遗失");
        var layer = (Model.BitmapLayer) Lists.first(logo.layers());
        var mask = ImageIO.read(new ByteArrayInputStream(layer.image().bytes()));
        require(mask.getRGB(0, 0) == 0xff000000 && mask.getRGB(1, 0) >>> 24 == 0, "黑白标志不应反相或盖住底图");
        single[88 + 120] = 1;
        require(Metafile.decode(single) == null, "彩色 SRCAND 依赖背景，不可当作纯黑白蒙版");

        // Y 轴朝上的世界坐标。两像素第一行红、第二行蓝，映射后蓝色在上。
        out.clear().put(emf(), 0, 88);
        out.putInt(35).putInt(32).putFloat(1).putFloat(0).putFloat(0).putFloat(-1).putFloat(0).putFloat(42);
        int dib = out.position();
        dib(out, MetafileChecks.COPY, 0, 0);
        out.putInt(dib + 40, 1).putInt(dib + 44, 2).putInt(dib + 84, 1).putInt(dib + 88, 2);
        out.putInt(dib + 120, 0x0000ff).putInt(dib + 124, 0xff0000);
        out.putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
        out.putInt(48, out.position()).putInt(52, 4);
        var flipped = Metafile.decode(Arrays.copyOf(out.array(), out.position()));
        require(flipped != null && Lists.first(flipped.layers()) instanceof Model.BitmapLayer, "镜像变换丢失位图");
        layer = (Model.BitmapLayer) Lists.first(flipped.layers());
        var laser = ImageIO.read(new ByteArrayInputStream(layer.image().bytes()));
        require(laser.getRGB(0, 0) == 0xff0000ff && laser.getRGB(0, 1) == 0xffff0000
                && Math.abs(layer.bounds().getMinY()) < .001, "倒置坐标的位图须按目标轴翻转一次");
    }

    private static void clipMetafile() {
        var out = ByteBuffer.allocate(400).order(ByteOrder.LITTLE_ENDIAN);
        var src = emf();
        out.put(src, 0, 88);
        out.putInt(59).putInt(8).putInt(27).putInt(16).putLong(0);
        out.putInt(54).putInt(16).putInt(50).putInt(0);
        out.putInt(54).putInt(16).putInt(50).putInt(99);
        out.putInt(54).putInt(16).putInt(0).putInt(99);
        out.putInt(61).putInt(8).putInt(60).putInt(8);
        int clip = out.position();
        out.putInt(67).putInt(12).putInt(5);
        out.put(src, 88, src.length - 88);
        out.putInt(48, out.position()).putInt(52, 14);
        var bytes = Arrays.copyOf(out.array(), out.position());
        var media = Metafile.decode(bytes);
        require(media != null && Lists.first(media.layers()) instanceof Model.Figure figure
                && Math.abs(figure.path().getBounds2D().getMaxX() - 50 * media.width() / 201d) < .01,
                "EMF 的矩形路径没有裁切后面的三角形");
        // 将右下顶点移到 x=20。外接矩形不变，斜边外的部分必须被裁掉。
        bytes[clip - 40] = 20;
        media = Metafile.decode(bytes);
        require(media != null && Lists.first(media.layers()) instanceof Model.Figure shape
                && shape.path().contains(20, 48) && !shape.path().contains(44, 48),
                "EMF 的非矩形剪裁不能退化为外接矩形");
        bytes[clip + 8] = 3;
        require(Metafile.decode(bytes) == null, "不支持的路径裁剪模式不得忽略");

        out.clear().put(src, 0, 88);
        out.putInt(30).putInt(24).putLong(0).putInt(80).putInt(99);
        out.putInt(29).putInt(24).putInt(15).putInt(8).putInt(35).putInt(32);
        out.put(src, 88, src.length - 88);
        out.putInt(48, out.position()).putInt(52, 8);
        media = Metafile.decode(Arrays.copyOf(out.array(), out.position()));
        require(media != null && Lists.first(media.layers()) instanceof Model.Figure fill
                && fill.path().contains(10, 10) && !fill.path().contains(20, 20)
                && fill.path().contains(40, 20) && !fill.path().contains(90, 20),
                "排除框须保留孔洞，并继续遵守先前的裁剪范围");

        // 开放的圆头折线完全位于裁剪区内时，可用原始描边。后半段穿过裁剪边界，仍要裁掉越界部分。
        out.clear().put(src, 0, 88);
        out.putInt(30).putInt(24).putLong(0).putInt(80).putInt(99);
        out.putInt(27).putInt(16).putInt(10).putInt(10);
        out.putInt(54).putInt(16).putInt(50).putInt(20);
        out.putInt(54).putInt(16).putInt(120).putInt(30);
        out.putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
        out.putInt(48, out.position()).putInt(52, 6);
        media = Metafile.decode(Arrays.copyOf(out.array(), out.position()));
        require(media != null && media.layers().size() == 2 && Lists.first(media.layers()) instanceof Model.Figure line
                        && line.stroke().equals("000000") && line.fill().isEmpty() && line.weight() > 0
                        && Lists.last(media.layers()) instanceof Model.Figure edge && edge.fill().equals("000000")
                        && edge.path().getBounds2D().getMaxX() <= 80 * media.width() / 201d + .001,
                "谱图要保留完整线段的细描边，只裁到边界的线段才转为可见轮廓");

        // 把一个矩形选为元区域，再清除当前裁剪。清除后仍不能画出元区域。
        out.clear().put(src, 0, 88);
        out.putInt(75).putInt(64).putInt(48).putInt(5);
        out.putInt(32).putInt(1).putInt(1).putInt(16);
        for (int i = 0; i < 2; i++) out.putLong(0).putInt(40).putInt(99);
        out.putInt(28).putInt(8).putInt(75).putInt(16).putInt(0).putInt(5);
        out.put(src, 88, src.length - 88);
        out.putInt(48, out.position()).putInt(52, 9);
        bytes = Arrays.copyOf(out.array(), out.position());
        media = Metafile.decode(bytes);
        require(media != null && Lists.first(media.layers()) instanceof Model.Figure figure
                && Math.abs(figure.path().getBounds2D().getMaxX() - 40 * media.width() / 201d) < .01,
                "重置绘图剪裁不能越过已保存的元区域");
        bytes[88 + 24] = 2;
        require(Metafile.decode(bytes) == null, "不能把截断的多矩形区域当作单个外接框");
        // 给同一组三点换用平头、圆角的几何笔。闭合时可以保留细描边，折线仍需还原平头。
        out.clear().put(src, 0, 124);
        out.putInt(95).putInt(56).putInt(2).putInt(56).putInt(0).putInt(56).putInt(0)
                .putInt(0x10200).putInt(1).putInt(0).putInt(0x0000FF).putInt(0).putInt(0).putInt(0);
        out.putInt(37).putInt(12).putInt(2);
        int polygon = out.position();
        out.put(src, 136, src.length - 136);
        out.putInt(48, out.position()).putInt(52, 7).putInt(56, 3);
        bytes = Arrays.copyOf(out.array(), out.position());
        media = Metafile.decode(bytes);
        require(media.layers().size() == 1 && Lists.first(media.layers()) instanceof Model.Figure f
                && f.fill().equals("008040") && f.stroke().equals("FF0000") && f.weight() > 0,
                "完整的闭合图案没有保留描边，缩小时细线可能消失");
        bytes[polygon] = 87;
        media = Metafile.decode(bytes);
        require(media.layers().size() == 1 && Lists.first(media.layers()) instanceof Model.Figure f
                && f.fill().equals("FF0000") && f.stroke().isEmpty(), "开放路径的平头不能变成圆头");
        out.position(polygon);
        out.putInt(30).putInt(24).putLong(0).putInt(60).putInt(96);
        out.put(src, 136, src.length - 136);
        out.putInt(48, out.position()).putInt(52, 8);
        media = Metafile.decode(Arrays.copyOf(out.array(), out.position()));
        require(media.layers().size() == 2, "部分裁剪后应同时保留填充和笔画");
        for (var layer : media.layers()) {
            require(layer instanceof Model.Figure f && f.path().getBounds2D().getMaxX() < 61,
                    "部分裁剪的图案或描边越过裁剪区");
        }
    }

    private static void dashedMetafile() {
        var out = ByteBuffer.allocate(220).order(ByteOrder.LITTLE_ENDIAN);
        out.put(emf(), 0, 88);
        out.putInt(95).putInt(60).putInt(1).putLong(0).putLong(0).putInt(0x12207)
                .putInt(3).putInt(0).putInt(0xff).putInt(0).putInt(2).putInt(8).putInt(8);
        out.putInt(37).putInt(12).putInt(1);
        out.putInt(27).putInt(16).putInt(0).putInt(10).putInt(54).putInt(16).putInt(70).putInt(10);
        out.putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
        out.putInt(48, out.position()).putInt(52, 6);
        var bytes = Arrays.copyOf(out.array(), out.position());
        var chart = Metafile.decode(bytes);
        require(chart != null && Lists.first(chart.layers()) instanceof Model.Figure line
                && line.fill().equals("FF0000") && line.path().contains(3, 9)
                && line.path().contains(12, 9) && !line.path().contains(32, 9) && line.path().contains(54, 9),
                "Word 的自定义几何笔按笔宽缩放虚线及间隙");
        bytes[88 + 48] = 3;
        require(Metafile.decode(bytes) == null, "不得越过画笔记录读取虚线段长度");
    }

    private void patternBrush(String item) throws IOException {
        var base = emf();
        var bytes = ByteBuffer.allocate(base.length - 24 + 116 + 152).order(ByteOrder.LITTLE_ENDIAN);
        // 用带四字节对齐空隙的双色 DIB 替换实色画刷，点阵每行一个点。
        bytes.put(base, 0, 88).putInt(94).putInt(116).putInt(1).putInt(0)
                .putInt(36).putInt(48).putInt(84).putInt(32).putInt(0);
        bytes.putInt(40).putInt(8).putInt(8).putInt(0x10001).putInt(0).putInt(32).putLong(0)
                .putInt(2).putInt(0).putInt(0x336699).putInt(0xF1AB55);
        for (int i = 0; i < 8; i++) bytes.putInt(1 << i);
        bytes.putInt(13).putInt(16).putInt(3).putInt(4);
        bytes.put(base, 112, base.length - 112 - 20);
        bytes.putInt(37).putInt(12).putInt(0x80000011);
        bytes.putInt(18).putInt(12).putInt(1);
        bytes.putInt(22).putInt(12).putInt(24);
        emfLabel(bytes, 5, 200, "42.7");
        // emfLabel 的默认步长故意超出裁剪窗。这里给四个字符写入实际可容纳的步长。
        bytes.position(bytes.position() - 16).putInt(7).putInt(7).putInt(4).putInt(7);
        bytes.put(base, base.length - 20, 20).putInt(48, bytes.capacity()).putInt(52, 11);
        var label = "<w:p>" + item.formatted("em", "<a:srcRect t=\"25000\"/>") + "</w:p>";
        var doc = DocxDocument.open(docs.input(label, "", rel("em", "image", "media/b.emf"),
                Map.of("word/media/b.emf", bytes.array())));
        try (var file = docs.pdf(doc)) {
            var page = file.getPage(0).getResources();
            require(page.getPatternNames().iterator().hasNext() && !page.getXObjectNames().iterator().hasNext(),
                    "PDF 应保留真实点阵与矢量边界");
            String actual = text(file, 1);
            require(actual.equals("42.7"), "图案不应使数据标签随整张图被栅格化 " + actual);
        }
        String half = label.replace("r:embed=\"em\"/>", "r:embed=\"em\"><a:alphaModFix amt=\"50000\"/></a:blip>");
        var translucent = DocxDocument.open(docs.input(half, "", rel("em", "image", "media/b.emf"),
                Map.of("word/media/b.emf", bytes.array())));
        try (var file = docs.pdf(translucent)) {
            var page = file.getPage(0).getResources();
            var layers = page.getXObjectNames().iterator();
            require(layers.hasNext(), "整图透明度须作用于合成后的图层");
            var art = page.getXObject(layers.next());
            require(art instanceof org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject group
                    && group.getResources().getPatternNames().iterator().hasNext() && text(file, 1).equals("42.7"),
                    "透明图层必须在自己的资源字典中保留点阵，数据标签只出现一次");
        }
        bytes.putInt(88 + 36 + 8, -8);
        var image = Metafile.decode(bytes.array());
        require(image != null && Lists.first(image.layers()) instanceof Model.PatternLayer area
                        && area.tile().mask() == 0x0102040810204080L,
                "负高度 DIB 从顶行开始");
        for (int bad : new int[]{0, 36, 83, Integer.MAX_VALUE}) {
            bytes.putInt(88 + 24, bad);
            require(Metafile.decode(bytes.array()) == null, "错误或重叠的点阵偏移 " + bad);
        }
    }

    private void metafiles() throws IOException {
        compressedMetafile();
        // 22 字节的 Placeable 前缀使文件和标准 WMF 数据的双字边界相差一个字。
        var wm = wmf();
        var legacy = ByteBuffer.allocate(wm.length + 8).order(ByteOrder.LITTLE_ENDIAN);
        legacy.put(wm, 0, 60).putInt(4).putShort((short) 0x0105).putShort((short) 1)
                .put(wm, 60, wm.length - 60).putInt(28, (legacy.capacity() - 22) / 2);
        var logo = Metafile.decode(legacy.array());
        require(logo != null && logo.layers().size() == 2
                && logo.layers().get(1) instanceof Model.Figure f && f.fill().equals("0088EE"),
                "WMF 的旧状态记录 META_SETRELABS 不应使后续图形消失");
        legacy.putShort(64, (short) 0x7fff);
        require(Metafile.decode(legacy.array()) == null, "不能跳过未知的 WMF 指令");
        var padded = ByteBuffer.allocate(wm.length + 12).order(ByteOrder.LITTLE_ENDIAN);
        padded.put(wm, 0, 40).put(wm, 40, 10).put(wm, 40, wm.length - 40).putShort((short) 0);
        padded.putInt(28, (padded.capacity() - 22) / 2);
        var aligned = Metafile.decode(padded.array());
        require(aligned != null && aligned.layers().size() == Metafile.decode(wm).layers().size(),
                "按标准 WMF 头对齐的末尾填充不得使整图丢失");
        padded.putShort(padded.capacity() - 2, (short) 1);
        require(Metafile.decode(padded.array()) == null, "EOF 后非零数据不能当作填充");
        padded.putShort(padded.capacity() - 2, (short) 0);
        padded.putInt(28, padded.getInt(28) - 1);
        require(Metafile.decode(padded.array()) == null, "WMF 头部给出的文件大小仍须精确匹配");

        String item = """
                <w:r><w:drawing><wp:inline><wp:extent cx="1524000" cy="381000"/>
                  <a:graphic><a:graphicData><pic:pic><pic:blipFill><a:blip r:embed="%s"/>%s</pic:blipFill>
                    <pic:spPr><a:prstGeom prst="rect"/></pic:spPr></pic:pic></a:graphicData></a:graphic>
                </wp:inline></w:drawing></w:r>
                """;
        String body = """
                <w:p><w:pPr><w:spacing w:line="360" w:lineRule="auto"/></w:pPr>
                """ + item.formatted("wm", "<a:srcRect l=\"50000\"/>") + item.formatted("em", "") + "</w:p>";
        String links = rel("wm", "image", "media/a.wmf") + rel("em", "image", "media/b.emf");
        var doc = DocxDocument.open(docs.input(body, "", links, Map.of("word/media/a.wmf", wmf(), "word/media/b.emf", emf())));
        // 图片部件中，WMF 声明范围以外可另有全零填充。流内仍要求完整记录和合法 EOF。
        var published = ByteBuffer.allocate(wm.length + 82 + 5).order(ByteOrder.LITTLE_ENDIAN);
        published.put(wm, 0, 40).putInt(41).putShort((short) 0x0626).putShort((short) 15).putShort((short) 72)
                .put("MSPUB3  ".getBytes(UTF_8)).putInt(0x10000).putInt(72).putInt(1).putInt(6).putInt(1)
                .put(new byte[44]).put(wm, 40, wm.length - 40);
        published.putInt(28, (published.position() - 22) / 2).putInt(34, 41);
        byte[] part = published.array();
        var embedded = DocxDocument.open(docs.input(body, "", links, Map.of("word/media/a.wmf", part, "word/media/b.emf", emf())));
        try (var file = docs.pdf(embedded)) {
            require((new PDFRenderer(file).renderImage(0).getRGB(29, 31) & 0xffffff) == 0x0088ee,
                    "带元数据和包尾填充的 WMF 必须绘出");
        }
        for (int at : new int[]{part.length - 1, 78, 62}) {
            byte[] invalidPart = part.clone();
            invalidPart[at] ^= 1;
            require(Metafile.decodePart(invalidPart, true) == null, "不可忽略非零尾部、未知数据或错误内长 " + at);
        }
        published.putInt(28, published.getInt(28) - 1);
        require(Metafile.decodePart(part, true) == null, "EOF 记录不得跨出 WMF 声明范围");

        try (var file = docs.pdf(doc)) {
            var raster = new PDFRenderer(file).renderImage(0);
            require((raster.getRGB(29, 31) & 0xffffff) == 0x0088ee
                    && (raster.getRGB(22, 43) & 0xffffff) == 0x008040
                    && (raster.getRGB(116, 67) & 0xffffff) == 0xffffff,
                    "图元文件裁剪、默认兼容模式的图片折行或三角形轮廓不对");
            require(!file.getPage(0).getResources().getXObjectNames().iterator().hasNext(),
                    "矢量图片不应被栅格化");
        }
        var bad = emf();
        ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).putInt(160, Integer.MAX_VALUE);
        var invalid = DocxDocument.open(docs.input(body, "", links, Map.of("word/media/a.wmf", wmf(), "word/media/b.emf", bad)));
        try (var file = docs.pdf(invalid)) {
            var page = new PDFRenderer(file).renderImage(0);
            require(!invalid.warnings().isEmpty() && (page.getRGB(29, 31) & 0xffffff) == 0x0088ee
                    && (page.getRGB(22, 43) & 0xffffff) == 0xffffff,
                    "损坏的图元记录不得保留半张图，也不能干扰其他图片");
        }
        patternBrush(item);
        axisTitle(item, false);
        axisTitle(item, true);
        scaledAxisTitle();
        mixedMetafile(item);
        plusMetafile(item);
        plusGetDC(item);
        classicMetafile(item);
        rasterMetafiles();
        clippedWmfPens();
        clipMetafile();
        dashedMetafile();
        isotropicMetafile();
    }
}

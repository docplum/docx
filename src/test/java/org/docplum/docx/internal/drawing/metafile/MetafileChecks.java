package org.docplum.docx.internal.drawing.metafile;

import org.docplum.docx.internal.Lists;
import org.docplum.docx.internal.model.EmfText;
import org.docplum.docx.internal.model.Model;

import javax.imageio.ImageIO;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;

/** 随主回归运行的包内检查。 */
public final class MetafileChecks {
    private MetafileChecks() {}

    public static final int COPY = EmfBitmap.COPY;

    public static EmfText caption(ByteBuffer record, int align) throws IOException {
        var mapped = new EmfTextReader.Face("DPBox", -24, false, false, false, false, 0,
                java.nio.charset.StandardCharsets.UTF_16LE);
        return (EmfText) EmfTextReader.read(record.slice(8, 92).order(ByteOrder.LITTLE_ENDIAN), mapped,
                align, "000000", java.awt.geom.AffineTransform.getScaleInstance(1.5, 1.5));
    }

    public static void records() throws IOException {
        spacing();
        rotatedLabels();
        advancedLabels();
        currentPoint();
        rightToLeft();
        classicImage();
        bitBlt();
        patternMask();
        classicText();
        tableLabel();
        patternColors();
        alphaBlend();
        mirror();
        plusBitmap();
        paletteAndMesh();
    }

    private static void spacing() throws IOException {
        var sjis = java.nio.charset.Charset.forName("windows-31j");
        var labelBytes = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
        labelBytes.putShort(4, (short) 7).position(8).put("提A　出".getBytes(sjis)).position(16);
        for (int dx : new int[] {15, 0, 6, 10, 0, 15, 0}) labelBytes.putShort((short) dx);
        var face = new EmfTextReader.Face("MS Mincho", -15, false, false, false, false, 0, sjis);
        var line = (EmfText) EmfTextReader.classic(labelBytes, face, 24, "000000", new java.awt.geom.AffineTransform());
        line.draw(null, run -> require(run.origins()[3] == 31, "WMF 应合并同一个双字节字符的步进量"),
                path -> { throw new AssertionError("未裁剪的表头应保留文字"); });
        // 记录的 Dx 足以容纳标签时，不必额外容纳末尾空格。缩放不能冲破裁剪框。
        var western = new EmfTextReader.Face("Arial", -40, false, true, false, false, 0, EmfTextReader.ANSI);
        var record = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN);
        record.putShort(4, (short) 3).position(8).put("17 ".getBytes(UTF_8)).position(12);
        record.putShort((short) 15).putShort((short) 15).putShort((short) 10);
        var identity = new java.awt.geom.AffineTransform();
        var axis = (EmfText) EmfTextReader.classic(record, western, 24, "000000", identity);
        for (int width : new int[]{18, 30, 80}) {
            var layers = new java.util.ArrayList<Model.PictureLayer>();
            axis.crop(layers, new java.awt.geom.Rectangle2D.Double(0, -45, width, 60), identity);
            var visible = new StringBuilder();
            var shapes = new java.util.ArrayList<Model.Figure>();
            ((EmfText) Lists.first(layers)).draw(null, r -> visible.append(r.value()), shapes::add);
            if (width == 30) {
                require(visible.isEmpty() && shapes.size() == 1, "原步进刚好可容纳时应完整缩放两个数字");
                var ink = Lists.first(shapes).path();
                require(ink.intersects(0, -45, 15, 60) && ink.intersects(15, -45, 15, 60)
                                && ink.getBounds2D().getMaxX() <= width + .001,
                        "包含标签的裁剪区应保留两位数字并裁掉斜体越界笔画");
            } else if (width == 80) {
                require(visible.toString().equals("17 ") && shapes.isEmpty(), "宽度足够时应保留可检索文字");
            } else {
                require(visible.isEmpty() && shapes.size() == 1, "源图已截断的标签不得擅自缩小补全");
            }
        }
    }

    private static void rotatedLabels() throws IOException {
        var face = new EmfTextReader.Face("Arial", -20, false, false, false, false, 0, EmfTextReader.ANSI);
        double cos = Math.cos(Math.PI / 2);
        var map = new AffineTransform(cos, -1, 1, cos, 30, 90);
        var bottom = (Model.Figure) EmfTextReader.position("123", 0, 0, face, 8, "000000", map, false);
        var base = (Model.Figure) EmfTextReader.position("123", 0, 0, face, 24, "000000", map, false);
        var a = bottom.path().getBounds2D();
        var b = base.path().getBounds2D();
        require(a.getHeight() > a.getWidth() && a.getMaxX() < b.getMaxX() && a.getY() == b.getY(),
                "90° 的轴标题须沿旋转后的字框底边定位");
        var oblique = new AffineTransform(.001, -1, 1, .001, 30, 90);
        try {
            EmfTextReader.position("123", 0, 0, face, 8, "000000", oblique, false);
            throw new AssertionError("真实斜角不能被近似成直角");
        } catch (IllegalArgumentException expected) { }
        var symbol = ByteBuffer.allocate(26).order(ByteOrder.LITTLE_ENDIAN);
        symbol.putShort((short) -20).put(13, (byte) 2).position(18).put("Symbol".getBytes(UTF_8));
        var record = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN);
        record.putShort(4, (short) 2).put(8, (byte) 0xae).put(9, (byte) 0xa5);
        var label = EmfTextReader.classic(record, EmfTextReader.Face.classic(symbol), 24, "000000", new AffineTransform());
        require(label instanceof EmfText text && text.value().equals("→∞"), "WMF 的符号键位不能当作西文编码");
    }

    private static ByteBuffer enhanced() {
        var out = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(1).putInt(88).putLong(0).putInt(199).putInt(99);
        out.position(40).putInt(0x464d4520).putInt(65536).putInt(56, 3);
        return out.position(88);
    }

    private static byte[] finish(ByteBuffer out) {
        int count = 2;
        for (int i = 88; i < out.position(); i += out.getInt(i + 4)) count++;
        out.putInt(14).putInt(20).putInt(0).putInt(16).putInt(20);
        out.putInt(48, out.position()).putInt(52, count);
        return Arrays.copyOf(out.array(), out.position());
    }

    private static BufferedImage pixels(byte[] data) throws IOException {
        var media = Metafile.decode(data);
        require(media != null && media.layers().size() == 1 && Lists.first(media.layers()) instanceof Model.BitmapLayer,
                "图元记录应生成一幅位图");
        var bitmap = (Model.BitmapLayer) Lists.first(media.layers());
        return ImageIO.read(new ByteArrayInputStream(bitmap.image().bytes()));
    }

    public static byte[] axisTitle(boolean compatible) {
        var out = enhanced();
        out.putInt(18).putInt(12).putInt(1).putInt(22).putInt(12).putInt(24);
        int font = out.position();
        out.putInt(82).putInt(332).putInt(1).putInt(-14).position(font + 40);
        out.put("Arial".getBytes(java.nio.charset.StandardCharsets.UTF_16LE)).position(font + 332);
        out.putInt(37).putInt(12).putInt(1);
        if (compatible) {
            // LOGFONTW 的 lfEscapement 和 lfOrientation 均为 900，参考点仍在原设备坐标系中。
            out.putInt(font + 20, 900).putInt(font + 24, 900);
        } else {
            float cos = (float) Math.cos(Math.PI / 2);
            out.putInt(35).putInt(32).putFloat(cos).putFloat(-1).putFloat(1).putFloat(cos).putFloat(50).putFloat(90);
        }
        out.putInt(84).putInt(124).putLong(0).putInt(199).putInt(99).putInt(compatible ? 1 : 2).putLong(0);
        out.putInt(compatible ? 50 : 0).putInt(compatible ? 90 : 0);
        out.putInt(8).putInt(76).putInt(0).putLong(0).putLong(0).putInt(92);
        out.put("Axis (£)".getBytes(java.nio.charset.StandardCharsets.UTF_16LE));
        for (int dx : new int[]{9, 7, 3, 7, 4, 5, 8, 5}) out.putInt(dx);
        return finish(out);
    }

    private static void advancedLabels() {
        var out = enhanced();
        out.putInt(18).putInt(12).putInt(1);
        int font = out.position();
        out.putInt(82).putInt(332).putInt(1).putInt(-14).putInt(0).putInt(900).putInt(900);
        out.position(font + 40).put("Test".getBytes(java.nio.charset.StandardCharsets.UTF_16LE));
        out.position(font + 332).putInt(37).putInt(12).putInt(1);
        out.putInt(84).putInt(88).putLong(0).putInt(199).putInt(99).putInt(2).putLong(0);
        out.putInt(32).putInt(50).putInt(2).putInt(76).putInt(0).putLong(0).putLong(0).putInt(80);
        out.putChar('カ').putChar('ー').putInt(13).putInt(11);
        var bytes = finish(out);
        var media = Metafile.decode(bytes);
        require(media != null && Lists.first(media.layers()) instanceof EmfText t && t.value().equals("カー")
                && t.upward() && t.fromTop() && t.x() == -50 && t.originY() == 32 && t.labelWidth() == 24,
                "GM_ADVANCED 的字形与基线同向时，旋转文字应保留原文、行顶和步进");
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(font + 24, 0);
        require(Metafile.decode(bytes) == null, "基线和字形方向不一致时不可整体旋转");
    }

    private static void currentPoint() {
        var out = enhanced();
        out.putInt(18).putInt(12).putInt(1).putInt(22).putInt(12).putInt(25);
        out.putInt(27).putInt(16).putInt(32).putInt(18);
        out.putInt(84).putInt(84).putLong(0).putInt(199).putInt(99).putInt(2).putLong(0);
        out.putInt(80).putInt(44).putInt(1).putInt(76).putInt(0).putLong(0).putLong(0).putInt(80);
        out.putInt('A').putInt(9);
        int end = out.position();
        var result = Metafile.decode(finish(out));
        require(result != null && Lists.first(result.layers()) instanceof EmfText t && t.x() == 32 && t.originY() == 18,
                "TA_UPDATECP 应使用当前点而非记录中的参考点");
        out.position(end).putInt(54).putInt(16).putInt(50).putInt(20);
        require(Metafile.decode(finish(out)) == null, "不可从上一条文字的起点误画后续线段");
        out.position(end).putInt(35).putInt(32).putFloat(2).putLong(0).putFloat(.5f).putFloat(5).putFloat(3);
        out.put(out.array(), end - 84, 84).putChar(out.position() - 8, 'B');
        var bytes = finish(out);
        result = Metafile.decode(bytes);
        require(result != null && result.layers().size() == 2 && Lists.last(result.layers()) instanceof EmfText t
                && t.value().equals("B") && t.x() == 87 && t.originY() == 12,
                "连续 TA_UPDATECP 应先结算上一条逻辑步进，再应用下一条设备映射");
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(end - 12, 0);
        require(Metafile.decode(bytes) == null, "没有 Dx 时不能猜测下一条文字的起点");
    }

    private static void rightToLeft() {
        var out = enhanced();
        out.putInt(18).putInt(12).putInt(1).putInt(22).putInt(12).putInt(0x118);
        out.putInt(84).putInt(88).putLong(0).putInt(199).putInt(99).putInt(1).putLong(0);
        out.putInt(20).putInt(40).putInt(2).putInt(76).putInt(0x80).putLong(0).putLong(0).putInt(80);
        int offset = out.position();
        out.putChar('ن').putChar('ص').putInt(12).putInt(12);
        byte[] bytes = finish(out);
        var result = Metafile.decode(bytes);
        if (new java.awt.Font("Arial", java.awt.Font.PLAIN, 12).canDisplayUpTo("نص") == -1) {
            require(result != null && Lists.first(result.layers()) instanceof Model.Figure f
                    && f.path().intersects(20, 24, 24, 24), "RTL 图注应连写并落在记录指定的基线范围");
        } else require(result == null, "缺少 RTL 字形时不得输出方块");
        var text = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        text.putChar(offset, 'A');
        require(Metafile.decode(bytes) == null, "不能对混排文字整段反序");
        text.putChar(offset, '(').putChar(offset + 2, ')');
        require(Metafile.decode(bytes) == null, "仅含镜像标点时不能擅自推断文字方向");
    }

    private static void classicImage() throws IOException {
        var out = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        out.putShort((short) 1).putShort((short) 9).putShort((short) 0x300).putInt(0).putShort((short) 1);
        out.putInt(38).putShort((short) 0).putInt(5).putShort((short) 0x020c).putShort((short) 1).putShort((short) 2);
        out.putInt(15).putShort((short) 0x0626).putShort((short) 15).putShort((short) 20);
        out.putInt(-1).putShort((short) 4).putInt(10).putInt(0x6445724d);
        int name = out.position();
        out.putShort((short) 4).put("Draw".getBytes(UTF_8));
        out.putInt(16).putShort((short) 0x0626).putShort((short) 15).putShort((short) 22);
        out.putInt(-1).putShort((short) 0).putLong(0).putInt(2).putInt(1);
        out.putInt(8).putShort((short) 0x0626).putShort((short) 15).putShort((short) 6).putInt(-1).putShort((short) 1);
        out.putInt(38).putShort((short) 0x0f43).putInt(0x008800c6).putShort((short) 0);
        for (int i = 0; i < 2; i++) out.putShort((short) 1).putShort((short) 2).putInt(0);
        out.putInt(40).putInt(2).putInt(1).putShort((short) 1).putShort((short) 24);
        out.putInt(0).putInt(8).putLong(0).putLong(0).putLong(0xffffff000000L);
        int last = out.position() - 8;
        out.putInt(3).putShort((short) 0).putInt(6, out.position() / 2);
        byte[] bytes = Arrays.copyOf(out.array(), out.position());
        var image = pixels(bytes);
        require(image.getRGB(0, 0) == 0xff000000 && image.getRGB(1, 0) == 0, "WMF 单幅 SRCAND 应保留黑色和透明区");
        bytes[name]++;
        require(Metafile.decode(bytes) == null, "应用程序说明长度不符时不得跳过注释");
        bytes[name]--;
        bytes[last]++;
        require(Metafile.decode(bytes) == null, "非黑白 SRCAND 无法脱离背景处理");
    }

    private static void bitBlt() throws IOException {
        var out = enhanced();
        out.putInt(29).putInt(24).putInt(1).putInt(0).putInt(2).putInt(1);
        int start = out.position();
        out.putInt(76).putInt(160).putLong(0).putInt(2).putInt(0).putLong(0);
        out.putInt(3).putInt(1).putInt(COPY).putInt(5).putInt(0);
        out.putFloat(1).putLong(0).putFloat(1).putFloat(-4).putInt(0).putLong(0);
        out.putInt(100).putInt(52).putInt(152).putInt(8);
        out.putInt(40).putInt(4).putInt(1).putShort((short) 1).putShort((short) 16);
        out.putInt(3).putInt(8).putLong(0).putLong(0).putInt(0xf800).putInt(0x07e0).putInt(0x001f);
        out.putLong(0x001f07e0f8000000L);
        var bytes = finish(out);
        var image = pixels(bytes);
        require(image.getWidth() == 3 && image.getRGB(0, 0) == 0xffff0000 && image.getRGB(1, 0) == 0
                && image.getRGB(2, 0) == 0xff0000ff, "BITBLT 的 565 色、源平移和排除裁剪应当共同生效");
        var bad = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        bad.putFloat(start + 68, -3.5f);
        require(Metafile.decode(bytes) == null, "非整数源平移不可截断");
        bad.putFloat(start + 68, -4).putInt(start + 40, EmfBitmap.BRUSH_MASK);
        require(Metafile.decode(bytes) == null, "不能把彩色图像当作二值画刷蒙版");
        bad.putShort(start + 154, (short) 0).putShort(start + 156, (short) 0).putShort(start + 158, (short) -1);
        image = pixels(bytes);
        require(image.getRGB(0, 0) == 0xffffffff && image.getRGB(2, 0) == 0, "黑源应取画刷，白源应保留目标");
    }

    private static void paint(ByteBuffer out, int brush, int operation) {
        out.putInt(37).putInt(12).putInt(brush);
        int start = out.position();
        out.putInt(76).putInt(100).putLong(0).putInt(7).putInt(7).putLong(0);
        out.putInt(8).putInt(8).putInt(operation).putLong(0).putFloat(1).putLong(0).putFloat(1);
        out.position(start + 100);
    }

    private static void patternMask() throws IOException {
        var out = enhanced();
        out.putInt(39).putInt(24).putInt(1).putInt(0).putInt(0x332211).putInt(0);
        out.putInt(94).putInt(112).putInt(2).putInt(0).putInt(32).putInt(48).putInt(80).putInt(32);
        out.putInt(40).putInt(8).putInt(-8).putShort((short) 1).putShort((short) 1);
        out.putInt(0).putInt(32).putLong(0).putLong(0).putInt(0).putInt(0xffffff);
        out.putInt(0x80).position(out.position() + 28);
        paint(out, 1, 0x005a0049);
        paint(out, 2, 0x00a000c9);
        int end = out.position();
        paint(out, 1, 0x005a0049);
        var image = pixels(finish(out));
        require(image.getRGB(0, 0) == 0 && image.getRGB(1, 0) == 0xff112233 && image.getRGB(0, 7) == 0xff112233,
                "两次异或和点阵与运算须保留图例底色及透明点");
        require(Metafile.decode(finish(out.position(end))) == null, "缺少第二次异或不能输出半张图");
    }

    private static void classicText() {
        var out = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        out.putShort((short) 1).putShort((short) 9).putShort((short) 0x300).putInt(0).putShort((short) 1);
        out.putInt(16).putShort((short) 0).putInt(5).putShort((short) 0x20c).putShort((short) 32).putShort((short) 80);
        out.putInt(9).putShort((short) 0x626).putShort((short) 15).putShort((short) 8).putInt(-1).putShort((short) 0);
        int length = out.position();
        out.putShort((short) 0);
        out.putInt(10).putShort((short) 0x626).putShort((short) 15).putShort((short) 10);
        out.put("TNPP".getBytes(UTF_8)).putShort((short) 0).putShort((short) 2).putShort((short) 1);
        out.putInt(4).putShort((short) 0x102).putShort((short) 1);
        out.putInt(5).putShort((short) 0x231).putInt(1);
        int font = out.position();
        out.putInt(16).putShort((short) 0x2fb).putShort((short) -12).putLong(0).putInt(0xee000000).putInt(0);
        out.put("Test CE\0".getBytes(UTF_8)).putInt(4).putShort((short) 0x12d).putShort((short) 0);
        out.putInt(8).putShort((short) 0x521).putShort((short) 4).putInt(0x9f64f3a3).putInt(0);
        out.putInt(4).putShort((short) 0x1f0).putShort((short) 0);
        out.putInt(15).putShort((short) 0x2fb).putShort((short) -12).putShort((short) 5).putLong(0).putInt(0).putShort((short) 0);
        out.put("Arial\0".getBytes(UTF_8)).putInt(4).putShort((short) 0x12d).putShort((short) 0);
        out.putInt(8).putShort((short) 0xa32).putShort((short) 0).putShort((short) 53).putInt(1).putChar('(');
        out.putInt(3).putShort((short) 0).putInt(6, out.position() / 2);
        var data = Arrays.copyOf(out.array(), out.position());
        var image = Metafile.decode(data);
        require(image != null && Lists.first(image.layers()) instanceof EmfText label && label.value().equals("Łódź")
                && label.style().fonts().ascii().equals("Test"), "按 Windows-1250 解码并解析东欧字族后缀");
        require(Lists.last(image.layers()) instanceof EmfText t && t.value().equals("(") && t.x() == 53,
                "有平均字宽的单个字符仍须放在指定位置");
        data[font + 19] = 0;
        image = Metafile.decode(data);
        require(image != null && Lists.first(image.layers()) instanceof EmfText t && t.style().fonts().ascii().equals("Test CE"),
                "没有东欧字符集标记时应保留字族原名");
        data[font + 19] = (byte) 238;
        data[length]++;
        require(Metafile.decode(data) == null, "不接受长度错误的 WMF 分组记录");
    }

    private static void tableLabel() {
        var out = enhanced();
        out.putInt(18).putInt(12).putInt(1).putInt(22).putInt(12).putInt(24);
        out.putInt(84).putInt(100).putLong(0).putInt(99).putInt(49).putInt(1).putLong(0);
        out.putInt(10).putInt(30).putInt(4).putInt(76).putInt(0).putLong(0).putLong(0).putInt(84);
        out.putChar('S').putChar('u').putChar('m').putChar('\t').putInt(9).putInt(7).putInt(10);
        int last = out.position();
        var bytes = finish(out.putInt(0));
        var image = Metafile.decode(bytes);
        require(image != null && Lists.first(image.layers()) instanceof EmfText t && t.value().equals("Sum")
                && t.labelWidth() == 26, "EMF 合计行的零步进尾 Tab 不得导致整图缺失或改变前文宽度");
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(last, 10);
        require(Metafile.decode(bytes) == null, "有步进的尾 Tab 不得擅自删除");
    }

    private static void bitfields(ByteBuffer out, int w, int h) {
        out.putInt(40).putInt(w).putInt(h).putShort((short) 1).putShort((short) 32);
        out.putInt(3).putInt(w * h * 4).putLong(0).putLong(0).putInt(0xff0000).putInt(0xff00).putInt(0xff);
    }

    private static void patternColors() {
        var out = enhanced();
        out.putInt(94).putInt(340).putInt(1).putInt(0).putInt(32).putInt(52).putInt(84).putInt(256);
        bitfields(out, 8, 8);
        int bits = out.position();
        for (int i = 0; i < 64; i++) out.putInt(i == 56 ? 0xffcc33 : 0x225588);
        int first = out.position();
        paint(out, 1, 0x00f00021);
        out.putInt(first + 12 + 32, 0); // 零宽 PATCOPY 不产生图层。
        paint(out, 1, 0x00f00021);
        out.putInt(84).putInt(76).putLong(0).putInt(199).putInt(99).putInt(1).putLong(0);
        out.putLong(0).putLong(0).putInt(0x10).putLong(0).putLong(0).putInt(0); // 空的 ETO_GLYPH_INDEX。
        var bytes = finish(out);
        var media = Metafile.decode(bytes);
        require(media != null && media.layers().size() == 1 && Lists.first(media.layers()) instanceof Model.PatternLayer p
                && p.tile().tile().getRGB(0, 0) == 0xffffcc33 && p.tile().tile().getRGB(0, 7) == 0xff225588,
                "自底向上的 32 位双色画刷须按像素还原，不能因空文字或零宽填充丢图");
        bytes[bits]++;
        require(Metafile.decode(bytes) == null, "三色点阵不能压缩成双色画刷");
    }

    private static void alphaBlend() throws IOException {
        var out = enhanced();
        int start = out.position();
        out.putInt(114).putInt(176).putLong(0).putInt(1).putInt(1).putLong(0);
        out.putInt(1).putInt(2).putInt(0x01ff0000).putInt(1).putInt(0);
        out.putFloat(1).putLong(0).putFloat(1).putLong(0).putLong(0);
        out.putInt(108).putInt(52).putInt(160).putInt(16).putInt(1).putInt(2);
        bitfields(out, 2, 2);
        out.putInt(0).putInt(0xff2266aa).putInt(0xffffffff).putInt(0x80800000);
        var bytes = finish(out);
        var image = pixels(bytes);
        require(image.getWidth() == 1 && image.getRGB(0, 0) == 0x80ff0000 && image.getRGB(0, 1) == 0xff2266aa,
                "ALPHABLEND 须按源矩形取样、还原预乘透明度并保持扫描行方向");
        var bad = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        bad.putInt(start + 44, 2);
        require(Metafile.decode(bytes) == null, "ALPHABLEND 源区不能越界");
        bad.putInt(start + 44, 1).putInt(start + 172, 0x80ff0000);
        require(Metafile.decode(bytes) == null, "预乘色值不可大于 alpha");
    }

    private static void mirror() throws IOException {
        var out = enhanced();
        out.putInt(35).putInt(32).putFloat(-1).putLong(0).putFloat(1).putFloat(2).putFloat(0);
        int start = out.position();
        out.putInt(81).putInt(140).putLong(0).putInt(1).putInt(0).putInt(2).putInt(0);
        out.putLong(0).putInt(2).putInt(1).putInt(80).putInt(52).putInt(132).putInt(8);
        out.putInt(0).putInt(COPY).putInt(-2).putInt(1);
        bitfields(out, 2, 1);
        out.putInt(0xaa6677).putInt(0xffcc33);
        var bytes = finish(out);
        require(pixels(bytes).getRGB(0, 0) == 0xffaa6677, "窗口与 STRETCHDIBITS 目标矩形两次翻转应抵消");
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(start + 24, 0).putInt(start + 72, 2);
        require(pixels(bytes).getRGB(0, 0) == 0xffffcc33, "仅窗口翻转时应镜像像素");
    }

    private static ByteBuffer plus(ByteBuffer out, int type, int flags, int length) {
        return out.putShort((short) type).putShort((short) flags).putInt(length + 12).putInt(length);
    }

    private static void plusBitmap() throws IOException {
        var out = enhanced();
        int start = out.position();
        out.putInt(70).putLong(0).putInt(0x2b464d45);
        plus(out, 0x4001, 0, 16).putInt(0xdbc01002).putInt(1).putInt(96).putInt(96);
        plus(out, 0x4030, 2, 4).putFloat(1);
        plus(out, 0x4023, 0, 0);
        plus(out, 0x4008, 0x800, 24).putInt(0xdbc01002).putLong(0).putInt(-1).putLong(0);
        plus(out, 0x4008, 0x501, 36).putInt(0xdbc01002).putInt(1).putInt(1).putInt(2);
        int stride = out.position();
        out.putInt(4).putInt(0xe200b).putInt(0).putInt(0x80008000).putInt(0xff555555);
        plus(out, 0x401a, 1, 40).putInt(0).putInt(2).putLong(0).putFloat(1).putFloat(2);
        out.putLong(0).putFloat(10).putFloat(20);
        plus(out, 0x4002, 0, 0);
        int length = out.position() - start;
        out.putInt(start + 4, length).putInt(start + 8, length - 12);
        out.putInt(70).putInt(60).putInt(48).putInt(0x43494447).putInt(0x40000004).putLong(0).putLong(0);
        out.putInt(1).putInt(0x50444620).putInt(0).putInt(4).putInt(44).putInt(0);
        var bytes = finish(out);
        var image = pixels(bytes);
        require(image.getRGB(0, 0) == 0x8000ff00 && image.getRGB(0, 1) == 0xff555555,
                "EMF+ 应按行绘制 PARGB 主图，不能误用 EOF 后附带的备用格式");
        var bad = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        bad.putInt(stride, 8);
        require(Metafile.decode(bytes) == null, "EMF+ 图像步长与声明数据不符");
        bad.putInt(stride, 4).putInt(start + length + 52, 45);
        require(Metafile.decode(bytes) == null, "备用格式偏移与长度越界仍需拒绝");
    }

    private static void paletteAndMesh() throws IOException {
        var out = enhanced();
        out.putInt(49).putInt(20).putInt(1).putShort((short) 0x300).putShort((short) 1).putInt(0x665544);
        out.putInt(48).putInt(12).putInt(1).putInt(52).putInt(8);
        out.putInt(35).putInt(32).putFloat(2).putLong(0).putFloat(2).putLong(0);
        out.putInt(15).putInt(20).putInt(2).putInt(3).putInt(0x01000000);
        out.putInt(118).putInt(108).putLong(0).putLong(0).putInt(3).putInt(2).putInt(2);
        int first = out.position();
        for (int i = 0; i < 3; i++) {
            out.putInt(i == 1 ? 8 : 0).putInt(i == 2 ? 8 : 0);
            out.putShort((short) (i == 1 ? 0x1100 : 0x1000)).putShort((short) 0x2000).putInt(0x3000);
        }
        out.putInt(0).putInt(1).putInt(2).putInt(2).putInt(1).putInt(0);
        var bytes = finish(out);
        var media = Metafile.decode(bytes);
        require(media != null && media.layers().size() == 2
                && Lists.first(media.layers()) instanceof Model.Figure dot && dot.fill().equals("445566")
                && dot.path().contains(4.5, 6.5) && dot.path().getBounds2D().getWidth() == 1,
                "调色板颜色、逻辑坐标和单设备像素大小须同时生效");
        require(Lists.last(media.layers()) instanceof Model.Figure mesh && mesh.fill().equals("102030")
                && mesh.path().contains(3, 3) && !mesh.path().contains(10, 10),
                "同色三角形反向重叠不能挖空网格或超出边界");
        var bad = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        bad.putShort(first + 8, (short) 0x7000);
        media = Metafile.decode(bytes);
        require(media != null && media.layers().size() == 2 && Lists.last(media.layers()) instanceof Model.BitmapLayer,
                "真实渐变应保留已有图层，按顶点颜色插值");
        var layer = (Model.BitmapLayer) Lists.last(media.layers());
        var image = ImageIO.read(new ByteArrayInputStream(layer.image().bytes()));
        int x = image.getWidth() / 2, y = image.getHeight() / 2;
        require(layer.bounds().getWidth() == 16 && layer.bounds().getHeight() == 16
                        && (image.getRGB(0, 0) >> 16 & 255) >= 0x6e
                        && (image.getRGB(x, 0) >> 16 & 255) >= 0x3e && (image.getRGB(x, 0) >> 16 & 255) <= 0x41
                        && image.getRGB(0, y) == image.getRGB(x, 0) && (image.getRGB(x, 0) & 0xffff) == 0x2030
                        && image.getRGB(x, y) >>> 24 == 0,
                "三角形内部应按坐标插值，网格外必须保持透明");
        bad.putShort(first + 24 + 2, (short) 0x6000);
        media = Metafile.decode(bytes);
        var colored = (Model.BitmapLayer) Lists.last(media.layers());
        image = ImageIO.read(new ByteArrayInputStream(colored.image().bytes()));
        require((image.getRGB(x, 0) >> 8 & 255) > 60 && (image.getRGB(0, y) >> 8 & 255) < 34,
                "第二个顶点的绿色分量必须独立插值");
        bad.putShort(first + 24 + 2, (short) 0x2000).putInt(first + 48, 3);
        require(Metafile.decode(bytes) == null, "渐变网格中的越界索引不可绘制");
        bad.putShort(first + 8, (short) 0x1000).putInt(first + 48, 3);
        require(Metafile.decode(bytes) == null, "三角形顶点索引越界不可绘制");
    }
}

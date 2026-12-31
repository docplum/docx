package org.docplum.docx.internal.drawing.metafile;

import org.docplum.docx.internal.model.EmfText;
import org.docplum.docx.internal.model.Model.Figure;
import org.docplum.docx.internal.model.Model.PictureLayer;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.model.text.ParagraphStyle.CharGrid;
import org.docplum.docx.internal.model.text.RunFonts;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.model.text.TextStyle.Decoration;
import org.docplum.docx.internal.typography.eastasia.EastAsianCharacters;
import org.docplum.docx.internal.typography.font.FontNames;
import org.docplum.docx.internal.typography.font.SymbolCodes;

import java.awt.Font;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.docplum.docx.internal.drawing.metafile.Metafile.check;
import static org.docplum.docx.internal.drawing.metafile.MetafileFonts.CONTEXT;
import static org.docplum.docx.internal.drawing.metafile.MetafileFonts.MIDDLE;
import static org.docplum.docx.internal.drawing.metafile.MetafileFonts.font;

/** 从 WMF、EMF、EMF+ 的字体与文字记录取得原文、步进和定位信息。 */
final class EmfTextReader {
    private EmfTextReader() {}

    static final Charset ANSI = Charset.forName("windows-1252");
    // SYMBOL_CHARSET 的字节是字体键位，只有 LOGFONT 自身的名字按单字节读取。
    private static final Charset SYMBOL_BYTES = StandardCharsets.ISO_8859_1;

    record Face(String family, float height, boolean bold, boolean italic, boolean underline, boolean strike,
                int turns, Charset charset, boolean specifiedWidth, boolean sameOrientation) implements Metafile.Item {
        Face(String family, float height, boolean bold, boolean italic, boolean underline, boolean strike,
             int turns, Charset charset) {
            this(family, height, bold, italic, underline, strike, turns, charset, false, true);
        }
        private static int quarterTurns(int angle, int orientation) {
            return (orientation == 0 || orientation == angle) && angle % 900 == 0
                    ? Math.floorMod(angle / 900, 4) : -1;
        }

        static Face read(ByteBuffer body) throws IOException {
            // ihFont 后是 LOGFONTW。字体名固定占用 32 个 WCHAR。
            check(body.capacity() >= 96);
            var name = body.slice(32, 64);
            int end = 0;
            while (end < name.limit() && name.getShort(end) != 0) end += 2;
            String family = StandardCharsets.UTF_16LE.newDecoder().decode(name.limit(end)).toString();
            int turns = quarterTurns(body.getInt(12), body.getInt(16));
            return new Face(family, body.getInt(4), body.getInt(20) >= 600,
                    body.get(24) != 0, body.get(25) != 0, body.get(26) != 0,
                    turns, StandardCharsets.UTF_16LE, body.getInt(8) != 0, body.getInt(12) == body.getInt(16));
        }

        // WMF 的 LOGFONT 用短整型和字节串。系统默认字符集不确定，只读其 ASCII 子集。
        static Face classic(ByteBuffer body) throws IOException {
            check(body.capacity() >= 18 && body.capacity() <= 50);
            int n = 0;
            while (18 + n < body.capacity() && body.get(18 + n) != 0) n++;
            int code = Byte.toUnsignedInt(body.get(13));
            var charset = switch (code) {
                case 0 -> ANSI;
                case 1 -> StandardCharsets.US_ASCII;
                case 2 -> SYMBOL_BYTES;
                case 162 -> Charset.forName("windows-1254"); // TURKISH_CHARSET
                case 128 -> Charset.forName("windows-31j"); // SHIFTJIS_CHARSET（Windows 代码页 932）
                case 204 -> Charset.forName("windows-1251");
                case 238 -> Charset.forName("windows-1250"); // EASTEUROPE_CHARSET
                default -> null;
            };
            String family = (charset == null ? ANSI : charset).newDecoder().decode(body.slice(18, n)).toString();
            check(family.codePoints().noneMatch(Character::isISOControl));
            // 旧 Windows 字体名可附上代码页标记。只有东欧字符集的 CE 后缀映射到基础字族。
            if (code == 238 && family.length() > 3 && family.endsWith(" CE"))
                family = family.substring(0, family.length() - 3);
            // WMF 的 lfEscapement 以十分之一度记。lfWidth 是选字时的平均宽度，不代表单个字形的步进。
            int turns = quarterTurns(body.getShort(4), body.getShort(6));
            return new Face(family, body.getShort(0), body.getShort(8) >= 600,
                    body.get(10) != 0, body.get(11) != 0, body.get(12) != 0,
                    turns, charset, body.getShort(2) != 0, body.getShort(4) == body.getShort(6));
        }

        String decode(ByteBuffer bytes) throws IOException {
            check(charset != null);
            if (charset != SYMBOL_BYTES) return charset.newDecoder().decode(bytes).toString();
            check(FontNames.SYMBOL_KEYS.contains(FontNames.fontKey(family)));
            var result = new StringBuilder();
            while (bytes.hasRemaining()) {
                String glyph = SymbolCodes.symbol(family, Byte.toUnsignedInt(bytes.get()));
                check(!glyph.isEmpty());
                result.append(glyph);
            }
            return result.toString();
        }

        TextStyle style(String color, float size) {
            return new TextStyle(new RunFonts(family, family), size, color, CellFill.NONE, bold, italic,
                    new Decoration(underline ? "single" : "", "", strike ? 1 : 0),
                    "baseline", 0, 0, 0, CharGrid.NONE, false, false, TextStyle.Capitals.NORMAL, 1);
        }
    }

    static PictureLayer read(ByteBuffer r, Face face, int align, String color, AffineTransform map) throws IOException {
        return read(r, face, align, color, map, r.getInt(28), r.getInt(32), null);
    }

    static PictureLayer read(ByteBuffer r, Face face, int align, String color, AffineTransform map,
                             int x, int y, Shape clip) throws IOException {
        // offString 和 offDx 从整个 EMR 记录开头计量，r 已跳过 8 字节头。
        int count = r.getInt(36), text = r.getInt(40), advances = r.getInt(64);
        check(count > 0 && text >= 76 && text % 2 == 0 && text + 2L * count <= r.capacity() + 8L);
        check(advances == 0 || advances >= 76 && advances % 4 == 0 && advances + 4L * count <= r.capacity() + 8L);
        check(advances == 0 || text + 2L * count <= advances || advances + 4L * count <= text);
        var chars = StandardCharsets.UTF_16LE.newDecoder().decode(r.slice(text - 8, count * 2)).toString();
        // 表格图元的末尾分隔符有时保存在字符串里，但没有字形或步进。
        // 保留其余 Dx 与原字符的一一对应。内嵌或有步进的控制符仍拒绝绘制。
        if (count > 1 && advances != 0 && chars.endsWith("\t") && r.getInt(advances - 8 + 4 * (count - 1)) == 0) {
            count--;
            chars = chars.substring(0, count);
        }
        // ETO_NUMERICSLATIN 对符号和已有的西文数字没有影响。其他数字仍需转换后才能使用原步进。
        if ((r.getInt(44) & 0x800) != 0) check(chars.codePoints().noneMatch(c -> c > '9' && Character.isDigit(c)));
        // 记录和设备上下文都可以指定 RTL。单个非镜像字符（例如句点）无需重新排序。
        if ((r.getInt(44) & 0x80) != 0 || (align & 0x100) != 0) {
            align &= ~0x100;
            if (count > 1) return rightToLeft(chars, face, align, color, map, x, y, r, advances);
            check(!Character.isMirrored(chars.charAt(0)));
        }
        boolean compatible = r.getInt(16) == 1;
        // GM_ADVANCED 可分别旋转基线和字形。两者平行时仍可作为整体旋转。
        if (face != null && face.turns() > 0) check(compatible || face.sameOrientation());
        if (compatible && map.getScaleY() < 0 && map.getShearY() == 0 && map.getShearX() == 0) {
            // GM_COMPATIBLE 只变换文字锚点，字形仍正立。旋转角来自 LOGFONT 的基线方向。
            map = new AffineTransform(map);
            map.translate(0, 2d * y);
            map.scale(1, -1);
        }
        // 东亚竖排字体将单个汉字或全角假名横置。270° 的文字基线使它回正，参考点在字框右上角。
        if (face != null && face.family().startsWith("@") && face.turns() == 3 && count == 1
                && (Character.isIdeographic(chars.charAt(0)) || EastAsianCharacters.ideograph(chars.charAt(0))
                    && Character.getType(chars.charAt(0)) == Character.OTHER_LETTER)
                && !face.specifiedWidth() && face.height() < 0
                && align == 0 && map.getShearX() == 0 && map.getShearY() == 0) {
            var horizontal = new Face(face.family().substring(1), face.height(), face.bold(), face.italic(),
                    face.underline(), face.strike(), 0, face.charset());
            long left = x + (long) face.height();
            check(left >= Integer.MIN_VALUE);
            return position(chars, (int) left, y, horizontal, align, color, map, true);
        }
        // 兼容模式下，TA_TOP 指向行顶，负字高指定 em 高。按输出字体取升部，避免误裁图例。
        boolean fromTop = compatible && (align & 24) == 0 && face != null && face.height() < 0 && face.turns() == 0;
        float rotatedWidth = 0;
        if (face != null && face.specifiedWidth()) {
            // lfWidth 仅为平均字宽。图例的实际字距取自 EMRTEXT 的 Dx 数组。
            check(advances != 0 && (align & 6) == 0);
            if (face.turns() != 0) {
                check(count == 1);
                rotatedWidth = r.getInt(advances - 8);
                check(rotatedWidth > 0);
            }
        }
        // 世界变换和 LOGFONT 都能指定旋转，只让单次向上旋转交给文字层。
        boolean fontUp = face != null && face.turns() == 1
                && map.getShearX() == 0 && map.getShearY() == 0 && map.getScaleX() > 0 && map.getScaleY() > 0;
        boolean advancedFont = !compatible && fontUp;
        if ((clip == null || clip instanceof Rectangle2D) && advances != 0 && face != null
                && (fontUp || !compatible && face.turns() == 0 && upward(map))
                && !face.family().startsWith("@") && !face.specifiedWidth()
                && !face.underline() && !face.strike()
                && (align == 24 || advancedFont && align == 0) && face.height() < 0
                && chars.chars().allMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN
                        || c <= 0xff && !Character.isISOControl(c) && Character.getType(c) != Character.FORMAT
                        || advancedFont && EastAsianCharacters.ideograph(c) && Character.isLetter(c))) {
            var label = axis(chars, face, color, map, x, y, r, advances - 8, align == 0);
            // 狭窄的字框可能切到字母的下伸部，改成逐字轮廓会让可检索的单词缺字。
            if (label != null && (clip == null || clip.contains(label.originY() - (label.fromTop() ? 0 : label.style().size()),
                    -label.x() - label.labelWidth(), label.style().size() * 1.25, label.labelWidth()))) return label;
        }
        var run = position(chars, x, y, face, align, color, map, fromTop, rotatedWidth);
        if (rotatedWidth > 0) return run;
        if (face.specifiedWidth()) {
            check(run instanceof EmfText && chars.codePointCount(0, count) == count);
            var t = (EmfText) run;
            // 有些绘图程序将末项写为 0。它不再决定后续字符的位置，末字仍有自然宽度。
            int length = count;
            if (count > 1 && r.getInt(advances - 8 + 4 * (count - 1)) == 0) length--;
            float[] steps = new float[length];
            float width = 0;
            for (int i = 0; i < length; i++) {
                steps[i] = (float) (r.getInt(advances - 8 + 4 * i) * map.getScaleX());
                width += steps[i];
                check(steps[i] > 0 && Float.isFinite(width));
            }
            return new EmfText(chars, t.style(), t.scaleX(), t.x(), t.originY(), t.fromTop(), t.align(),
                    null, count == 1 ? null : steps, count == 1 ? width : 0);
        }
        return advances == 0 ? run : withSpacing(run, map, r, advances - 8, count, 0);
    }

    // 只在已校验的水平、左对齐记录上结算 TA_UPDATECP。Dx 使用逻辑单位，
    // 下一段才应用当前设备映射。没有明确步进时不得以替代字体估算终点。
    static Integer nextTextX(ByteBuffer r, Face face, int align, int x) {
        int dx = r.getInt(64);
        if (dx == 0 || face.turns() != 0 || (align & 0x106) != 0 || (r.getInt(44) & 0x80) != 0) return null;
        long at = x;
        for (int i = 0; i < r.getInt(36); i++) {
            int step = r.getInt(dx - 8 + 4 * i);
            if (step <= 0) return null;
            at += step;
        }
        return at > Integer.MAX_VALUE ? null : (int) at;
    }

    // 旋转余量相对于同一输出轴的主分量计算。直接取缩放后主分量的 ULP，
    // 会让相同角度在缩放跨过 2 的幂时改变判定。cos(3π/2) 在单位轴的一个 ULP 内。
    private static final double AXIS_EPSILON = Math.ulp(1d);

    private static boolean upward(AffineTransform map) {
        return map.getShearX() > 0 && map.getShearY() < 0
                && Math.abs(map.getScaleX()) <= map.getShearX() * AXIS_EPSILON
                && Math.abs(map.getScaleY()) <= -map.getShearY() * AXIS_EPSILON;
    }

    // 把图元坐标 (x, y) 换到局部的 (-y, x)，交给原有文字层测量和裁剪。
    private static EmfText axis(String chars, Face face, String color, AffineTransform map,
                                int x, int y, ByteBuffer record, int dx, boolean fromTop) {
        // 局部 X 沿图上负 Y 前进，字高沿图上 X 方向度量。参考点始终按原映射定位。
        float sx = (float) (face.turns() == 1 ? map.getScaleY() : -map.getShearY());
        float sy = (float) (face.turns() == 1 ? map.getScaleX() : map.getShearX());
        float size = -face.height() * sy;
        var point = map.transform(new java.awt.geom.Point2D.Double(x, y), null);
        float left = (float) -point.getY(), top = (float) point.getX();
        if (!(size > 0 && sx > 0) || !Float.isFinite(size + sx / sy + left + top)) return null;
        // 显式 Dx 给出标签总宽。换字体后逐字照抄会使字形相撞或替换原文中的空格。
        float width = 0;
        for (int i = 0; i < chars.length(); i++) {
            float distance = record.getInt(dx + 4 * i) * sx;
            width += distance;
            if (distance == 0 && chars.length() == 1) break; // 单个字符的零步进保留自然宽度。
            if (!(distance > 0) || !Float.isFinite(width)) return null;
        }
        return new EmfText(chars, face.style(color, size), sx / sy, left, top, fromTop, 0, null, null, width, true);
    }

    // 纯 RTL 图注需要整段塑形，不能按原字符顺序逐字绘制。只处理带完整 Dx 的水平基线，
    // 保留记录总宽和连写字形。混排、字形缺失、装饰线等仍交由整图回退。
    private static Figure rightToLeft(String chars, Face face, int align, String color, AffineTransform map,
                                      int x, int y, ByteBuffer r, int advances) {
        check(face != null && face.turns() == 0 && !face.specifiedWidth() && !face.underline() && !face.strike()
                && align == 24 && advances != 0 && map.getShearX() == 0 && map.getShearY() == 0
                && new java.text.Bidi(chars, java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).isRightToLeft());
        var run = (EmfText) position(chars, x, y, face, align, color, map, false);
        Font f = font(run.style());
        check(f.canDisplayUpTo(chars) == -1);
        var glyphs = f.layoutGlyphVector(CONTEXT, chars.toCharArray(), 0, chars.length(), Font.LAYOUT_RIGHT_TO_LEFT);
        double width = 0;
        for (int i = 0; i < chars.length(); i++) {
            int step = r.getInt(advances - 8 + i * 4);
            check(step >= 0);
            width += step * map.getScaleX();
        }
        double natural = glyphs.getGlyphPosition(glyphs.getNumGlyphs()).getX();
        check(natural > 0 && width > 0 && Double.isFinite(width));
        var transform = AffineTransform.getTranslateInstance(run.x(), run.originY());
        transform.scale(width / natural, 1);
        return new Figure(transform.createTransformedShape(glyphs.getOutline()), color, "", 0);
    }

    static PictureLayer textOut(ByteBuffer r, Face face, int align, String color, AffineTransform map) throws IOException {
        int count = Short.toUnsignedInt(r.getShort(0));
        int offset = 2 + ((count + 1) & ~1);
        check(count > 0 && r.capacity() == offset + 4 && face != null && !face.specifiedWidth());
        var chars = face.decode(r.slice(2, count));
        return position(chars, r.getShort(offset + 2), r.getShort(offset), face, align, color, map, false);
    }

    static PictureLayer classic(ByteBuffer r, Face face, int align, String color, AffineTransform map) throws IOException {
        int count = r.getShort(4);
        int start = r.getShort(6) == 0 ? 8 : 16;
        int end = start + ((count + 1) & ~1);
        boolean gaps = count > 1 && r.capacity() == end + (count - 1) * 2;
        check(count > 0 && (r.capacity() == end || r.capacity() == end + count * 2 || gaps));
        // 单独给出左端点的单字符没有后继字距，允许自然字宽。多字符不能忽略字体的平均宽度。
        check(face != null && (!face.specifiedWidth() || count == 1 && face.turns() == 0 && (align & 6) == 0));
        var chars = face.decode(r.slice(start, count));
        var run = position(chars, r.getShort(2), r.getShort(0), face, align, color, map, false);
        if (gaps) {
            // 有些图表只存 n−1 个间距。只对单字节文字使用这些位置，末字采用自身宽度。
            check(chars.length() == count && (align & 6) == 0);
            if (!(run instanceof EmfText text)) return run;
            var positions = new float[count - 1];
            for (int i = 0; i < positions.length; i++) {
                positions[i] = (float) (r.getShort(end + 2 * i) * map.getScaleX());
                check(positions[i] > 0 && Float.isFinite(positions[i]));
            }
            return new EmfText(chars, text.style(), text.scaleX(), text.x(), text.originY(), false, 0, null, positions, 0);
        }
        return r.capacity() == end ? run : withSpacing(run, map, r, end, count, start);
    }

    // 全角空格和居中标点在比例字体里可能只占半格。换字库后仍须按图内的 Dx 排这些记录，
    // 否则表头末字会落在原裁剪区外。普通标签继续从记录参考点按输出字体测量。
    private static PictureLayer withSpacing(PictureLayer layer, AffineTransform map, ByteBuffer r,
                                            int pos, int count, int byteStart) {
        if (!(layer instanceof EmfText t) || t.value().length() < 2
                || t.value().codePointCount(0, t.value().length()) != t.value().length()) return layer;
        // 单向、左对齐的西文标签只保留原记录的可见总宽。逐字套用窄字体的 Dx 会让替代字体重叠。
        boolean label = t.align() == 0 && count == t.value().length() && t.value().chars().allMatch(c -> c >= 32 && c < 127);
        if (!label && t.value().chars().noneMatch(c -> c == '\u3000' || MIDDLE.indexOf(c) >= 0)) return layer;
        var steps = new float[t.value().length()];
        float width = 0;
        boolean compact = false;
        for (int i = 0, j = 0; i < steps.length; i++) {
            int distance;
            if (byteStart == 0) {
                distance = r.getInt(pos + 4 * i);
            } else {
                // WMF 按字节存步进。支持的字符集中，只有 Windows-31J 有双字节字符。
                int b = Byte.toUnsignedInt(r.get(byteStart + j));
                distance = r.getShort(pos + 2 * j++);
                if (count != steps.length && (b >= 0x81 && b <= 0x9f || b >= 0xe0 && b <= 0xfc)) {
                    distance += r.getShort(pos + 2 * j++);
                }
            }
            steps[i] = (float) (distance * map.getScaleX());
            width += steps[i];
            char c = t.value().charAt(i);
            if ((c == '\u3000' || MIDDLE.indexOf(c) >= 0) && steps[i] < t.style().size() * t.scaleX()) compact = true;
            if (steps[i] <= 0 || !Float.isFinite(width)) return layer;
        }
        if (label) {
            for (int i = steps.length - 1; i >= 0 && t.value().charAt(i) == ' '; i--) width -= steps[i];
            if (width <= 0) return layer;
        } else if (!compact) return layer;
        return new EmfText(t.value(), t.style(), t.scaleX(), t.x(), t.originY(), t.fromTop(), t.align(), t.clip(),
                label ? null : steps, label ? width : 0);
    }

    static PictureLayer position(String chars, int left, int top, Face face, int align, String color,
                                 AffineTransform map, boolean fromTop) {
        return position(chars, left, top, face, align, color, map, fromTop, 0);
    }

    private static PictureLayer position(String chars, int left, int top, Face face, int align, String color,
                                         AffineTransform map, boolean fromTop, float rotatedWidth) {
        check(face != null && face.turns() >= 0 && face.height() != 0 && (align & ~30) == 0);
        int turns = face.turns();
        // 按原矩阵定位锚点，仅将旋转余量视为零。
        if (upward(map)) {
            map = new AffineTransform(map);
            map.translate(left, top);
            left = top = 0;
            map.setTransform(map.getShearX(), 0, 0, -map.getShearY(), map.getTranslateX(), map.getTranslateY());
            turns = (turns + 1) % 4;
        }
        // sin(2π) 的尾数约为 2.45e-16，完整一周需按单位轴的两个 ULP 判定。
        check(map.getScaleX() > 0 && map.getScaleY() > 0
                && Math.abs(map.getShearX()) <= map.getScaleX() * (2 * AXIS_EPSILON)
                && Math.abs(map.getShearY()) <= map.getScaleY() * (2 * AXIS_EPSILON));
        check(chars.codePoints().noneMatch(Character::isISOControl));
        float sx = (float) map.getScaleX(), sy = (float) map.getScaleY();
        float size = Math.abs(face.height()) * sy;
        check(Float.isFinite(size) && size > 0 && Float.isFinite(sx / sy));
        var style = face.style(color, size);
        if (face.height() > 0) {
            // 正数为字格高，负数为 em 高。
            float cell = font(style).getLineMetrics(chars, CONTEXT).getHeight();
            check(cell > 0);
            style = face.style(color, size * (size / cell));
        }
        if (turns != 0) {
            // 旋转的图表刻度保留为矢量轮廓，后续沿用图层的裁剪、缩放和导出。
            Font f = font(style);
            check((align == 0 || align == 8 || align == 24)
                    && !face.underline() && !face.strike() && f.canDisplayUpTo(chars) == -1);
            var characters = chars.toCharArray();
            check(!java.text.Bidi.requiresBidi(characters, 0, characters.length));
            var glyphs = f.layoutGlyphVector(CONTEXT, characters, 0, characters.length, Font.LAYOUT_LEFT_TO_RIGHT);
            var transform = new AffineTransform(map);
            transform.translate(left, top);
            transform.quadrantRotate(-turns);
            transform.scale(1d / sy, 1d / sy);
            if (rotatedWidth > 0) {
                double natural = glyphs.getGlyphPosition(glyphs.getNumGlyphs()).getX();
                check(natural > 0);
                transform.scale(rotatedWidth * (double) sy / natural, 1);
            }
            if (align != 24) {
                var metrics = f.getLineMetrics(chars, CONTEXT);
                transform.translate(0, align == 8 ? -metrics.getDescent() : metrics.getAscent());
            }
            return new Figure(transform.createTransformedShape(glyphs.getOutline()), color, "", 0);
        }
        float y = (float) (map.getTranslateY() + map.getScaleY() * top + map.getShearY() * left);
        if (!fromTop && (align & 24) != 24) {
            var metrics = font(style).getLineMetrics(chars, CONTEXT);
            y += (align & 8) == 0 ? metrics.getAscent() : -metrics.getDescent();
        }
        float x = (float) (map.getTranslateX() + map.getScaleX() * left + map.getShearX() * top);
        check(Float.isFinite(x + y));
        return new EmfText(chars, style, sx / sy, x, y, fromTop, align & 6, null, null, 0);
    }
}

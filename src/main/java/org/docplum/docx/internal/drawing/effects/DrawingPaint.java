package org.docplum.docx.internal.drawing.effects;

import org.docplum.docx.internal.Numbers;
import org.docplum.docx.internal.drawing.geometry.ShapePath;
import org.docplum.docx.internal.model.Model.Shape;
import org.docplum.docx.internal.model.drawing.Gradient;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.ooxml.styles.Styles;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.List;

import static org.docplum.docx.internal.ooxml.Xml.*;

/** 只保存由形状或图片自身决定的绘制参数，不能把透明度附加到整个文本框。 */
public record DrawingPaint(float fillAlpha, float strokeAlpha, String dash, List<Float> custom, Gradient strokeGradient,
                           String compound, boolean inset, CellFill fillTile, CellFill strokeTile, boolean roundDash) {
    public DrawingPaint(float fillAlpha, float strokeAlpha, String dash, List<Float> custom, Gradient strokeGradient,
                        String compound, boolean inset, CellFill fillTile, CellFill strokeTile) {
        this(fillAlpha, strokeAlpha, dash, custom, strokeGradient, compound, inset, fillTile, strokeTile, false);
    }

    public DrawingPaint(String dash) {
        this(1, 1, dash, List.of(), null, "sng", false, null, null);
    }

    // 复合线的透明间隙和完全内置的描边都不能由单支居中画笔表达。
    public boolean banded() { return inset || !compound.equals("sng"); }

    public java.awt.Shape band(Shape shape, java.awt.Shape path) {
        float width = shape.border().width();
        return DrawingStroke.band(path, width, compound, inset, pattern(width), shape.geometry());
    }

    // 图案的前景色、渐变的首色只能用作占位。将面或线转换成单色几何前须核对实际画笔。
    static boolean solidFill(Shape shape) {
        return shape.gradient() == null && (shape.path() == null || shape.path().paint().fillTile == null);
    }

    static boolean solidColors(Shape shape) {
        return solidFill(shape) && (!shape.strokeOutline() || shape.path() == null || shape.path().paint().solidStroke());
    }

    private boolean solidStroke() {
        return strokeGradient == null && strokeTile == null;
    }

    public boolean plain() {
        return !banded() && fillAlpha == 1 && strokeAlpha == 1 && solidStroke() && custom.isEmpty()
                && fillTile == null && (dash.isEmpty() || dash.equals("solid"));
    }

    // a:ds 的 d、sp 相对于线宽，文档可同时使用整数和百分数字符串。
    public static List<Float> lengths(Element custom) {
        if (custom == null) return List.of();
        var result = new ArrayList<Float>();
        boolean visible = false;
        for (var stop : children(custom)) {
            if (!"ds".equals(stop.getLocalName())) continue;
            float d = (float) Styles.fraction(attr(stop, "d"));
            float space = (float) Styles.fraction(attr(stop, "sp"));
            if (!Float.isFinite(d) || !Float.isFinite(space) || d < 0 || space < 0) return List.of();
            visible |= d > 0 || space > 0;
            result.add(d);
            result.add(space);
        }
        return visible ? List.copyOf(result) : List.of();
    }

    public float[] pattern(float pen) {
        if (custom.isEmpty()) return ShapePath.dashes(dash, pen);
        float[] lengths = new float[custom.size()];
        for (int i = 0; i < lengths.length; i++) {
            // VML 的数值节距包含圆帽。两端各占半笔宽，1 1 应是相隔一笔宽的圆点。
            float units = custom.get(i);
            if (roundDash) units += i % 2 == 0 ? -1 : 1;
            lengths[i] = units * pen;
            if (!Float.isFinite(lengths[i])) return new float[0];
        }
        return lengths;
    }

    public static CellFill tile(Element fill, Element reference, Styles styles) {
        return tile(fill, reference, styles.drawingTheme());
    }

    public static CellFill tile(Element fill, Element reference, Styles.DrawingTheme styles) {
        if (fill == null || !fill.getLocalName().equals("pattFill")) return null;
        String name = or(attr(fill, "prst"), "pct5");
        long mask = presetMask(name);
        if (mask == 0) return null;
        long edge = switch (name) {
            case "dnDiag" -> 0x41A05028_140A0582L;
            case "upDiag" -> 0x82050A14_2850A041L;
            case "diagCross" -> 0x42A55A24_245AA542L;
            default -> 0L;
        };
        var fg = child(fill, "fgClr");
        var bg = child(fill, "bgClr");
        String base = styles.drawingColor(reference, "");
        float alpha = opacity(reference, 1);
        return new CellFill(bg == null ? "FFFFFF" : styles.drawingColor(bg, or(base, "FFFFFF")),
                fg == null ? "000000" : styles.drawingColor(fg, or(base, "000000")), mask, 1,
                bg == null ? 1 : opacity(bg, alpha), fg == null ? 1 : opacity(fg, alpha), edge);
    }

    // Word 打印的 8 × 8 图案，百分比名称并非精确的着色面积。
    private static long presetMask(String name) {
        return switch (name) {
            case "pct5" -> 0x80000000_08000000L;
            case "pct10" -> 0x80000800_80000800L;
            case "pct20" -> 0x88002200_88002200L;
            case "pct25" -> 0x88228822_88228822L;
            case "pct30" -> 0xAA44AA11_AA44AA11L;
            case "pct40" -> 0xAA55AA51_AA55AA15L;
            case "pct50" -> 0xAA55AA55_AA55AA55L;
            case "pct60" -> 0xEE55BB55_EE55BB55L;
            case "pct70" -> 0x77DD77DD_77DD77DDL;
            case "pct75" -> 0x77FFDDFF_77FFDDFFL;
            case "pct80" -> 0xEFFFFEFF_EFFFFEFFL;
            case "pct90" -> 0xFFFFFFF7_FFFFFF7FL;
            case "horz" -> 0xFF000000_00000000L;
            case "vert" -> 0x80808080_80808080L;
            case "ltHorz" -> 0xFF000000_FF000000L;
            case "ltVert" -> 0x88888888_88888888L;
            case "dkHorz" -> 0xFFFF0000_FFFF0000L;
            case "dkVert" -> 0xCCCCCCCC_CCCCCCCCL;
            case "narHorz" -> 0xFF00FF00_FF00FF00L;
            case "narVert" -> 0x55555555_55555555L;
            case "dashHorz" -> 0xF0000000_0F000000L;
            case "dashVert" -> 0x80808080_08080808L;
            case "cross", "lgGrid" -> 0xFF808080_80808080L;
            case "dnDiag" -> 0x80402010_08040201L;
            case "upDiag" -> 0x01020408_10204080L;
            case "wdDnDiag" -> 0xC1E07038_1C0E0783L;
            case "wdUpDiag" -> 0x83070E1C_3870E0C1L;
            case "ltDnDiag" -> 0x88442211_88442211L;
            case "ltUpDiag" -> 0x11224488_11224488L;
            case "dkDnDiag" -> 0xCC663399_CC663399L;
            case "dkUpDiag" -> 0x3366CC99_3366CC99L;
            case "dashDnDiag" -> 0x00008844_22110000L;
            case "dashUpDiag" -> 0x00001122_44880000L;
            case "diagCross" -> 0x81422418_18244281L;
            case "smCheck" -> 0x99666699_99666699L;
            case "lgCheck" -> 0xF0F0F0F0_0F0F0F0FL;
            case "smGrid" -> 0xFF888888_FF888888L;
            case "dotGrid" -> 0xAA008000_80008000L;
            case "smConfetti" -> 0x80084002_10012004L;
            case "lgConfetti" -> 0xB130031B_D8C00C8DL;
            case "horzBrick" -> 0xFF808080_FF080808L;
            case "diagBrick" -> 0x01020408_18244281L;
            case "solidDmnd" -> 0x10387CFE_7C381000L;
            case "openDmnd" -> 0x82442810_28448201L;
            case "dotDmnd" -> 0x80002200_08002200L;
            case "plaid" -> 0xAA55AA55_F0F0F0F0L;
            case "sphere" -> 0x77898F8F_7798F8F8L;
            case "weave" -> 0x88542245_88142251L;
            case "divot" -> 0x00100810_00800180L;
            case "shingle" -> 0x03844830_0C020101L;
            case "wave" -> 0x001825C0_001825C0L;
            case "trellis" -> 0xFF66FF99_FF66FF99L;
            case "zigZag" -> 0x81422418_81422418L;
            default -> 0;
        };
    }

    // w14 文字效果的 alpha 含义不同，仍交由 TextEffects 解释。
    public static float opacity(Element fill, float placeholder) {
        for (var color : children(fill)) {
            switch (color.getLocalName()) {
                case "srgbClr", "scrgbClr", "sysClr", "prstClr", "schemeClr", "hslClr" -> {
                    double value = val(color).equals("phClr") ? placeholder : 1;
                    for (var effect : children(color)) {
                        String amount = val(effect);
                        if (amount.isEmpty()) continue;
                        value = Numbers.clamp(switch (effect.getLocalName()) {
                            case "alpha" -> Styles.fraction(amount);
                            case "alphaMod" -> value * Styles.fraction(amount);
                            case "alphaOff" -> value + Styles.fraction(amount);
                            default -> value;
                        }, 0, 1);
                    }
                    return (float) value;
                }
            }
        }
        return placeholder;
    }

    public static float imageOpacity(Element blip) {
        float alpha = 1;
        for (var effect : children(blip)) {
            String amount = attr(effect, "amt");
            if ("alphaModFix".equals(effect.getLocalName()) && !amount.isEmpty()) {
                alpha = (float) Numbers.clamp(alpha * Styles.fraction(amount), 0, 1);
            }
        }
        return alpha;
    }
}

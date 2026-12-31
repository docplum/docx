package org.docplum.docx.internal.model.table;

import java.awt.image.BufferedImage;

/** 表格、段落、字符底纹和图形的双色点阵。按行从左到右取位，1 为前景色，0 为底色。 */
public record CellFill(String background, String foreground, long mask, float dot,
                       float backgroundAlpha, float foregroundAlpha, long edgeMask) {
    // 底纹和 VML 按 300 dpi 重复点阵，DrawingML 预设图案每点占 1 磅。
    public static final int SIDE = 8;
    public static final float DOT = 72f / 300;

    public static final CellFill NONE = new CellFill("", "", 0);

    public CellFill(String background, String foreground, long mask) {
        this(background, foreground, mask, DOT, 1, 1, 0);
    }

    public boolean isEmpty() { return background.isEmpty(); }

    public static long mask(String pattern) {
        return switch (pattern) {
            case "horzStripe" -> 0xFFFFFFFF_00000000L;
            case "vertStripe" -> 0xF0F0F0F0_F0F0F0F0L;
            case "reverseDiagStripe" -> 0xF0783C1E_0F87C3E1L;
            case "diagStripe" -> 0x0F1E3C78_F0E1C387L;
            case "horzCross" -> 0xF0F0F0F0_0F0F0F0FL;
            case "diagCross" -> 0xFF7E3C7E_FFE7C3E7L;
            case "thinHorzStripe" -> 0xFFFF0000_00000000L;
            case "thinVertStripe" -> 0xC0C0C0C0_C0C0C0C0L;
            case "thinReverseDiagStripe" -> 0xC0603018_0C060381L;
            case "thinDiagStripe" -> 0x03060C18_3060C081L;
            case "thinHorzCross" -> 0xFFFFC0C0_C0C0C0C0L;
            case "thinDiagCross" -> 0xD87070D8_8D07078DL;
            default -> 0L;
        };
    }

    // 细斜线两侧的点逐通道取中间色，不能按前景色实涂。
    public String edgeColor() {
        int bg = Integer.parseInt(background, 16);
        int fg = Integer.parseInt(foreground, 16);
        int result = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            int sum = (bg >> shift & 255) + (fg >> shift & 255);
            result |= (sum + 1) / 2 << shift;
        }
        return "%06X".formatted(result);
    }

    public float edgeAlpha() { return (backgroundAlpha + foregroundAlpha) / 2; }

    private static int argb(String color, float alpha) {
        return Integer.parseInt(color, 16) | Math.round(alpha * 255) << 24;
    }

    public BufferedImage tile() {
        int bg = argb(background, backgroundAlpha), fg = argb(foreground, foregroundAlpha);
        int edge = edgeMask == 0 ? 0 : argb(edgeColor(), edgeAlpha());
        int type = backgroundAlpha == 1 && foregroundAlpha == 1 ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB;
        // DrawingML 每个点按 8 × 8 像素输出，避免阅读器插值时吞掉单点网格线。
        int scale = dot == 1 ? 8 : 1;
        var image = new BufferedImage(SIDE * scale, SIDE * scale, type);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                long bit = Long.MIN_VALUE >>> (y / scale * SIDE + x / scale);
                image.setRGB(x, y, (mask & bit) != 0 ? fg : (edgeMask & bit) != 0 ? edge : bg);
            }
        }
        return image;
    }
}

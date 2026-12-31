package org.docplum.docx.internal.drawing.metafile;

import org.docplum.docx.internal.model.text.TextStyle;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.TextAttribute;
import java.util.Map;

/** WMF 和 EMF 解析与轮廓回退所用的系统字体。 */
public final class MetafileFonts {
    private MetafileFonts() {}

    public static final FontRenderContext CONTEXT = new FontRenderContext(null, true, true);

    public static final String MIDDLE = "・：；";

    public static Font font(TextStyle style) {
        int flags = (style.bold() ? Font.BOLD : 0) | (style.italic() ? Font.ITALIC : 0);
        var face = new Font(style.fonts().ascii(), flags, 1);
        if (Font.DIALOG.equals(face.getFamily(java.util.Locale.ROOT))) face = new Font("Arial", flags, 1);
        return face.deriveFont(style.size()).deriveFont(Map.of(TextAttribute.KERNING, TextAttribute.KERNING_ON));
    }
}

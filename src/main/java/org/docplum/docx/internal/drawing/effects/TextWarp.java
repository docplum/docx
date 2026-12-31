package org.docplum.docx.internal.drawing.effects;

import org.docplum.docx.internal.drawing.geometry.DrawingGeometry;

import org.w3c.dom.Element;

import java.util.Map;

import static org.docplum.docx.internal.ooxml.Xml.attr;
import static org.docplum.docx.internal.ooxml.Xml.child;

/** 艺术字的变形路径。fitShape 表示字面适配形框宽度。 */
public record TextWarp(String preset, Map<String, Integer> adjustments, boolean fitShape) {
    public static TextWarp read(Element body) {
        var spec = child(body, "prstTxWarp");
        String name = attr(spec, "prst");
        if (name.isEmpty() || "textNoShape".equals(name)) return null;
        return new TextWarp(name, Map.copyOf(DrawingGeometry.adjustments(spec)), false);
    }
}

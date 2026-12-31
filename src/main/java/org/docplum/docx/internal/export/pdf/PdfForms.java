package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.model.FormControl;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout;

import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.color.PDColor;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceRGB;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceCharacteristicsDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceEntry;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDComboBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDPushButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDRadioButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDTerminalField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.apache.pdfbox.pdmodel.interactive.form.PDVariableText;
import org.apache.pdfbox.util.Matrix;

import java.awt.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.model.FormControl.Kind.*;

/** 在最终页面生成 AcroForm。排版试算期间不创建字段，也不把原值烙在页面底图里。 */
final class PdfForms {
    private static final Color BACKGROUND = new Color(0xf7faff);
    private static final Color BORDER = new Color(0x8495aa);
    private static final Color INK = new Color(0x22588f);
    private static final String DA = "/Helv 0 Tf 0 g";
    private final PdfCanvas.Resources resources;
    private final PDDocument document;
    private final PdfFonts fonts;
    private final Map<String, PDTerminalField> fields = new HashMap<>();
    private final Map<PDType0Font, COSName> choiceFonts = new HashMap<>();
    private PDType1Font latin;
    private PDAcroForm form;

    PdfForms(PdfCanvas.Resources resources) {
        this.resources = resources;
        this.document = resources.document;
        this.fonts = resources.fonts;
    }

    void add(FormLayout layout, PDPage page, PDRectangle box) throws IOException {
        var f = layout.field();
        if (form == null) {
            form = new PDAcroForm(document);
            var defaults = new PDResources();
            // 默认外观供阅读器编辑时使用。初始外观则使用正文的实际字形和字体子集。
            latin = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            defaults.put(COSName.HELV, latin);
            form.setDefaultResources(defaults);
            form.setDefaultAppearance(DA);
            form.setNeedAppearances(false);
            document.getDocumentCatalog().setAcroForm(form);
        }
        var field = fields.get(f.name());
        List<PDAnnotationWidget> widgets = new ArrayList<>();
        if (field == null) {
            field = create(f);
            fields.put(f.name(), field);
            form.getFields().add(field);
        } else widgets.addAll(field.getWidgets());

        var widget = new PDAnnotationWidget();
        widget.setRectangle(box);
        widget.setPage(page);
        widget.setPrinted(true);
        widget.setParent(field);
        widgets.add(widget);
        field.setWidgets(widgets);
        page.getAnnotations().add(widget);

        var ap = new PDAppearanceDictionary();
        float w = box.getWidth(), h = box.getHeight();
        var label = layout.project(w, h);
        if (f.toggle()) {
            var states = new COSDictionary();
            states.setItem(COSName.Off, paint(layout, label, w, h, false, null));
            var on = COSName.getPDFName(f.value());
            states.setItem(on, paint(layout, label, w, h, true, null));
            ap.setNormalAppearance(new PDAppearanceEntry(states));
            widget.setAppearanceState(f.checked() ? on : COSName.Off);
            if (f.checked() || widgets.size() == 1) {
                var value = f.checked() ? on : COSName.Off;
                field.getCOSObject().setItem(COSName.V, value);
                field.getCOSObject().setItem(COSName.DV, value);
            }
        } else {
            var editFont = f.options().isEmpty() ? null : choiceFont(f);
            ap.setNormalAppearance(paint(layout, label, w, h, false, editFont));
            // 阅读器在改值时会重建外观，需要同时声明边框与背景。
            var mk = new PDAppearanceCharacteristicsDictionary(new COSDictionary());
            mk.setBorderColour(new PDColor(BORDER.getRGBColorComponents(null), PDDeviceRGB.INSTANCE));
            mk.setBackground(new PDColor(BACKGROUND.getRGBColorComponents(null), PDDeviceRGB.INSTANCE));
            var border = new PDBorderStyleDictionary();
            border.setWidth(1);
            widget.setBorderStyle(border);
            widget.setAppearanceCharacteristics(mk);
            if (f.kind() == BUTTON) {
                widget.setHighlightingMode("P");
                mk.setNormalCaption(f.label());
                ap.setDownAppearance(paint(layout, label, w, h, true, null));
            }
        }
        widget.setAppearance(ap);
    }

    private PDTerminalField create(FormControl f) {
        PDTerminalField field = switch (f.kind()) {
            case CHECK -> new PDCheckBox(form);
            case RADIO -> new PDRadioButton(form);
            case BUTTON -> new PDPushButton(form);
            case TEXT, DATE -> {
                var text = new PDTextField(form);
                if (f.maxLength() > 0) text.setMaxLen(f.maxLength());
                text.setMultiline(f.multiline());
                yield text;
            }
            case CHOICE, COMBO -> {
                var combo = new PDComboBox(form);
                combo.setEdit(f.kind() == COMBO);
                combo.setOptions(f.options().stream().map(FormControl.Option::value).toList(),
                        f.options().stream().map(FormControl.Option::display).toList());
                yield combo;
            }
        };
        field.setPartialName(f.name());
        field.setAlternateFieldName(f.kind() == RADIO ? f.name() : f.label());
        if (field instanceof PDVariableText text) {
            text.setDefaultAppearance(DA);
            // setValue 会立即用默认的西文字体重建外观，遇到非西文会丢字。
            text.getCOSObject().setString(COSName.V, f.value());
            text.getCOSObject().setString(COSName.DV, f.value());
        }
        return field;
    }

    // 初次显示的选项可能只有英文，阅读器换选项时却需要从未画过的汉字。
    // 只补齐当前选项的实际字形，保持字体权限检查和正文一致，不嵌入整套系统字体。
    private PDType0Font choiceFont(FormControl f) throws IOException {
        var codes = new java.util.LinkedHashSet<Integer>();
        for (var option : f.options()) option.display().codePoints().forEach(codes::add);
        if (f.kind() == COMBO) f.value().codePoints().forEach(codes::add);
        // 选择符与连接控制符属于初始外观的字簇，不能单独向阅读器的编辑字体请求字形。
        codes.removeIf(cp -> UnicodeLayout.variationSelector(cp) || Character.getType(cp) == Character.FORMAT);
        PDType0Font choice = null;
        for (int cp : codes) {
            try {
                latin.encode(Character.toString(cp));
            } catch (IllegalArgumentException unsupported) {
                var glyph = fonts.find(cp, f.style());
                if (glyph == null || !(glyph.font() instanceof PDType0Font type0)) return null;
                choice = type0;
                break;
            }
        }
        if (choice == null) return null;
        if (f.kind() == COMBO) {
            for (int cp = 32; cp < 127; cp++) codes.add(cp);
        }
        // DA 只能指定一种字体。多种文字找不到共同字体时沿用阅读器的后备策略。
        try {
            for (int cp : codes) choice.encode(Character.toString(cp));
        } catch (IllegalArgumentException unsupported) {
            return null;
        }
        for (int cp : codes) choice.addToSubset(cp);
        var key = choiceFonts.get(choice);
        if (key == null) {
            key = COSName.getPDFName("Choice" + choiceFonts.size());
            choiceFonts.put(choice, key);
            form.getDefaultResources().put(key, choice);
        }
        ((PDComboBox) fields.get(f.name())).setDefaultAppearance("/" + key.getName() + " 0 Tf 0 g");
        return choice;
    }

    private PDAppearanceStream paint(FormLayout layout, FormLayout.Label label, float w, float h,
                                     boolean active, PDType0Font editFont) throws IOException {
        var f = layout.field();
        var ap = new PDAppearanceStream(document);
        ap.setResources(new PDResources());
        ap.setBBox(new PDRectangle(w, h));
        try (var out = new PDPageContentStream(document, ap)) {
            float inset = Math.min(.35f, Math.min(w, h) / 4);
            out.setLineWidth(2 * inset);
            out.setStrokingColor(BORDER);
            if (f.toggle()) {
                float side = layout.side();
                float r = side * .421f;
                float x = f.caption().isEmpty() ? w / 2 : side / 2;
                out.setNonStrokingColor(Color.WHITE);
                out.setStrokingColor(INK);
                if (f.kind() == RADIO) circle(out, x, h / 2, r);
                else out.addRect(x - r, h / 2 - r, 2 * r, 2 * r);
                out.fillAndStroke();
                if (active) {
                    if (f.kind() == RADIO) {
                        out.setNonStrokingColor(INK);
                        circle(out, x, h / 2, .58f * r);
                        out.fill();
                    } else {
                        out.setLineWidth(.31f * r);
                        out.moveTo(x - r * .67f, h / 2 + .04f * r);
                        out.lineTo(x - r * .15f, h / 2 - .54f * r);
                        out.lineTo(x + r * .68f, h / 2 + .56f * r);
                        out.stroke();
                    }
                }
                label(out, layout, label, h, false);
            } else {
                out.setNonStrokingColor(f.kind() == BUTTON ? new Color(active ? 0xcedef0 : 0xe6eef7) : BACKGROUND);
                out.addRect(inset, inset, w - 2 * inset, h - 2 * inset);
                out.fillAndStroke();
                // 预留未选项的编辑字形，即使初始外观没有使用该字体。
                if (editFont != null) {
                    out.beginText();
                    out.setFont(editFont, f.style().fontSize());
                    out.endText();
                }
                out.beginMarkedContent(COSName.TX);
                label(out, layout, label, h, active);
                out.endMarkedContent();
            }
        }
        return ap;
    }

    private static void circle(PDPageContentStream out, float x, float y, float r) throws IOException {
        float t = .552285f * r;
        out.moveTo(x + r, y);
        out.curveTo(x + r, y + t, x + t, y + r, x, y + r);
        out.curveTo(x - t, y + r, x - r, y + t, x - r, y);
        out.curveTo(x - r, y - t, x - t, y - r, x, y - r);
        out.curveTo(x + t, y - r, x + r, y - t, x + r, y);
        out.closePath();
    }

    private void label(PDPageContentStream out, FormLayout layout, FormLayout.Label label, float h, boolean down)
            throws IOException {
        if (label == null) return;
        out.addRect(label.clipLeft(), 0, label.clipWidth(), h);
        out.clip();
        float y = label.y() - (down ? .5f : 0);
        for (var run : layout.runs()) {
            var matrix = new Matrix(label.scale(), 0, 0, label.scale(), label.x(), y);
            PdfLabel.draw(out, resources, run, matrix, layout.color(), true);
            y -= label.step();
        }
    }
}

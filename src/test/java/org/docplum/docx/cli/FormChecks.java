package org.docplum.docx.cli;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.checks.DocxFixtures;
import org.docplum.docx.internal.Lists;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDComboBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDPushButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDRadioButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import javax.imageio.ImageIO;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.docplum.docx.checks.Assertions.require;
import static org.docplum.docx.checks.PdfProbe.positions;
import static org.docplum.docx.checks.PdfProbe.text;
import static org.docplum.docx.checks.WordXml.MODERN;
import static org.docplum.docx.checks.WordXml.PAGE;
import static org.docplum.docx.checks.WordXml.R;
import static org.docplum.docx.checks.WordXml.STYLES;
import static org.docplum.docx.checks.WordXml.W;
import static org.docplum.docx.checks.WordXml.rel;
import static org.docplum.docx.checks.WordXml.rels;

/** 表单读写、可编辑控件、嵌入控件和外观流。 */
public record FormChecks(DocxFixtures docs) {
    public void run() throws IOException {
        formFields();
        interactiveForms();
        discardedFieldTrial();
        embeddedControls();
    }

    // 首行很窄，输入框退到续行。试放时的窄宽度不能污染原件或跟进下一行。
    private void discardedFieldTrial() throws IOException {
        String source = """
                <w:p><w:pPr><w:ind w:firstLine="%d"/></w:pPr>
                <w:r><w:t xml:space="preserve">A </w:t>%s</w:r>
                <w:r><w:fldChar w:fldCharType="begin"><w:ffData><w:name w:val="Entry"/>
                <w:enabled w:val="1"/><w:textInput/></w:ffData></w:fldChar><w:instrText> FORMTEXT </w:instrText>
                <w:fldChar w:fldCharType="separate"/><w:t>WIDE WIDE WIDE WIDE</w:t><w:fldChar w:fldCharType="end"/></w:r>
                <w:r><w:t>Z</w:t></w:r></w:p>""";
        for (boolean modern : List.of(false, true)) {
            float natural = 0;
            for (int indent : new int[] {0, 3599, 3600, 3601}) {
                String body = source.formatted(indent, indent == 0 ? "<w:br/>" : "");
                var path = modern ? docs.modern(body) : docs.input(body, "", "", Map.of());
                try (var file = docs.pdf(DocxDocument.open(path).withInteractiveForms())) {
                    var field = file.getDocumentCatalog().getAcroForm(null).getField("Entry");
                    var widgets = field.getWidgets();
                    require(widgets.size() == 1 && field.getValueAsString().equals("WIDE WIDE WIDE WIDE"),
                            "移到续行的输入框应只出现一次并保留原值");
                    var box = Lists.first(widgets).getRectangle();
                    var y = positions(file, true);
                    if (indent == 0) natural = box.getWidth();
                    require(natural > 37 && y.get("Z") > y.get("A") && Math.abs(box.getWidth() - natural) < .01f
                                    && Math.abs(positions(file).get("Z") - box.getUpperRightX()) < .01f,
                            "续行须按实际行宽重排输入框和后文 " + modern + "/" + indent + " " + box + " " + natural);
                }
            }
        }
    }

    // 自造的 MS-CFB 根存储，contents 从第 1 个小扇区回到第 0 个，验证按链而非物理顺序读取。
    private static byte[] storedControl(byte[] value) {
        var b = ByteBuffer.allocate(2560).order(ByteOrder.LITTLE_ENDIAN);
        b.putLong(0xe11ab1a1e011cfd0L);
        b.position(24).putShort((short) 62).putShort((short) 3).putShort((short) 0xfffe)
                .putShort((short) 9).putShort((short) 6);
        b.position(44).putInt(1).putInt(1).putInt(0).putInt(4096).putInt(2).putInt(1)
                .putInt(-2).putInt(0).putInt(0);
        while (b.position() < 512) b.putInt(-1);
        b.putInt(-3).putInt(-2).putInt(-2).putInt(-2);
        while (b.position() < 1024) b.putInt(-1);
        for (int i = 0; i < 2; i++) {
            int start = 1024 + i * 128;
            byte[] name = ((i == 0 ? "Root Entry" : "contents") + "\0")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
            b.position(start).put(name);
            b.position(start + 64).putShort((short) name.length).put((byte) (i == 0 ? 5 : 2)).put((byte) 1)
                    .putInt(-1).putInt(-1).putInt(i == 0 ? 1 : -1);
            if (i == 0) b.put(value, 0, 16);
            b.position(start + 116).putInt(i == 0 ? 3 : 1).putLong(i == 0 ? 128 : value.length);
        }
        b.position(1536).putInt(-2).putInt(0);
        while (b.position() < 2048) b.putInt(-1);
        b.put(value, 64, value.length - 64).position(2112).put(value, 0, 64);
        return b.array();
    }

    private void embeddedControls() throws IOException {
        String object = """
                <w:r><w:object xmlns:v="urn:schemas-microsoft-com:vml">
                  <v:shape id="s%1$s" style="width:64pt;height:16pt"><v:imagedata r:id="preview"/></v:shape>
                  <w:control w:shapeid="s%1$s" r:id="%1$s" w:name="%1$s"/>
                </w:object></w:r>
                """;
        String ax = "http://schemas.microsoft.com/office/2006/activeX";
        String radio = "{8BD21D50-EC42-11CE-9E0D-00AA006002F3}";
        String bag = """
                <ax:ocx xmlns:ax="%s" ax:classid="%s" ax:persistence="persistPropertyBag">
                  <ax:ocxPr ax:name="Caption" ax:value="%s"/><ax:ocxPr ax:name="GroupName" ax:value="%s"/>
                  <ax:ocxPr ax:name="Value" ax:value="1"/><ax:ocxPr ax:name="Enabled" ax:value="%s"/>
                </ax:ocx>
                """;
        String binary = """
                <ax:ocx xmlns:ax="%s" xmlns:r="%s" ax:classid="%s" ax:persistence="persistStreamInit" r:id="data"/>
                """.formatted(ax, R, radio);
        String binaryRel = rels("""
                <Relationship Id="data" Type="http://schemas.microsoft.com/office/2006/relationships/activeXControlBinary"
                    Target="value.bin"/>
                """);
        // 带 CLSID 的 MS-OFORMS OptionButton，压缩值、UTF-16 标题、压缩组名。
        var bytes = ByteBuffer.allocate(68).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0x8bd21d50).putShort((short) 0xec42).putShort((short) 0x11ce).putLong(0xf3026000aa000d9eL)
                .putShort((short) 0x200).putShort((short) 48).putLong(0x180c00140L).putInt(5)
                .putInt(0x80000001).putInt(8).putInt(0x80000004).putInt(2258).putInt(564)
                .putInt('0').put("Beta".getBytes(java.nio.charset.StandardCharsets.UTF_16LE)).put("Room".getBytes(UTF_8));
        var parts = new HashMap<String, byte[]>();
        var image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(40, 10, BufferedImage.TYPE_INT_RGB), "PNG", image);
        parts.put("word/preview.png", image.toByteArray());
        parts.put("word/a.xml", bag.formatted(ax, radio, "Alpha", "Room", 1).getBytes(UTF_8));
        parts.put("word/b.xml", binary.getBytes(UTF_8));
        parts.put("word/_rels/b.xml.rels", binaryRel.getBytes(UTF_8));
        parts.put("word/value.bin", bytes.array());
        parts.put("word/c.xml", bag.formatted(ax, "{D7053240-CE69-11CD-A777-00DD01143C57}",
                "Press &amp; wait", "", -1).getBytes(UTF_8));
        parts.put("word/d.xml", bag.formatted(ax, radio, "Solo", "Other", 1).getBytes(UTF_8));
        parts.put("word/e.xml", bag.formatted(ax, radio, "Disabled", "Room", 0).getBytes(UTF_8));
        parts.put("word/f.xml", binary.getBytes(UTF_8));
        parts.put("word/_rels/f.xml.rels", binaryRel.replace("value.bin", "short.bin").getBytes(UTF_8));
        parts.put("word/short.bin", Arrays.copyOf(bytes.array(), 29));
        StringBuilder body = new StringBuilder();
        StringBuilder links = new StringBuilder(rel("preview", "image", "preview.png"));
        for (String id : List.of("a", "b", "c", "d", "e", "f", "ext")) {
            if (id.equals("ext")) links.append(rel(id, "control", "a.xml").replace("/>", " TargetMode=\"External\"/>"));
            else links.append(rel(id, "control", id + ".xml"));
            body.append("<w:p>").append(object.formatted(id)).append("</w:p>");
        }
        var doc = DocxDocument.open(docs.input(body.toString(), "", links.toString(), parts));
        var enabled = doc.withInteractiveForms();
        var output = new ByteArrayOutputStream();
        try (var file = docs.pdf(enabled)) {
            var form = file.getDocumentCatalog().getAcroForm(null);
            var group = (PDRadioButton) form.getField("Room");
            var button = (PDPushButton) form.getField("c");
            var widget = Lists.first(button.getWidgets());
            require(form.getFields().size() == 2 && group.getWidgets().size() == 2 && group.getValue().equals("a")
                    && group.getOnValues().containsAll(List.of("a", "b")) && widget.getAction() == null
                    && widget.getAppearance().getDownAppearance() != null && widget.getHighlightingMode().equals("P"),
                    "PDF 单选组缺少选项或按钮缺少按压外观");
            var down = widget.getAppearance().getDownAppearance().getAppearanceStream();
            require(appearanceText(file, widget.getNormalAppearanceStream()).equals("Press & wait")
                            && appearanceText(file, down).equals("Press & wait"),
                    "按钮按下前后都应保留标题");
            var states = Lists.first(group.getWidgets()).getAppearance().getNormalAppearance().getSubDictionary();
            for (var state : states.values()) {
                require(appearanceText(file, state).equals("Alpha"), "单选框切换状态后丢失标题");
            }
            group.setValue("b");
            file.save(output);
        }
        try (var file = Loader.loadPDF(output.toByteArray())) {
            var group = (PDRadioButton) file.getDocumentCatalog().getAcroForm(null).getField("Room");
            require(group.getValue().equals("b") && Lists.first(group.getWidgets()).getAppearanceState().getName().equals("Off")
                    && Lists.last(group.getWidgets()).getAppearanceState().getName().equals("b"), "单选组保存后未保持互斥");
        }
        formRectangles(object.formatted("a"), ax, image.toByteArray());
        String equation = "<m:oMath><m:r><m:t>1</m:t><w:br/><m:t>2</m:t></m:r></m:oMath>";
        String mixed = """
                <w:p>%s%s%s</w:p>
                <w:sdt><w:sdtPr><w:lock w:val="contentLocked"/></w:sdtPr><w:sdtContent>
                  <w:p>%s<w:sdt><w:sdtPr><w:tag w:val="Inner"/><w:text/></w:sdtPr>
                    <w:sdtContent><w:r><w:t>Static</w:t></w:r></w:sdtContent></w:sdt></w:p>
                </w:sdtContent></w:sdt>
                """.formatted(object.formatted("a"), equation, object.formatted("b"), equation);
        var controls = DocxDocument.open(docs.input(mixed, "", links.toString(), parts)).withInteractiveForms();
        try (var file = docs.pdf(controls)) {
            var form = file.getDocumentCatalog().getAcroForm(null);
            require(form != null && form.getFields().size() == 1 && form.getField("Room") instanceof PDRadioButton group
                    && group.getWidgets().size() == 2 && text(file, 1).contains("Static"),
                    "公式内换行改变了 PDF 的可填写控件或丢失了锁定值");
        }
        parts.put("word/b.xml", binary.replace("persistStreamInit", "persistStorage").getBytes(UTF_8));
        byte[] stored = storedControl(bytes.array());
        parts.put("word/value.bin", stored);
        var compound = DocxDocument.open(docs.input(body.toString(), "", links.toString(), parts)).withInteractiveForms();
        try (var file = docs.pdf(compound)) {
            var form = file.getDocumentCatalog().getAcroForm(null);
            var group = (PDRadioButton) form.getField("Room");
            require(group.getValue().equals("a") && group.getWidgets().size() == 2
                            && group.getOnValues().containsAll(List.of("a", "b")),
                    "复合存储中的单选组丢失选项或选中值");
        }
        for (int at : new int[]{76, 1024 + 80, 1152 + 68, 1152 + 120, 1540}) {
            var bad = stored.clone();
            ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN).putInt(at, at == 1540 || at == 1220 ? 1 : Integer.MAX_VALUE);
            parts.put("word/value.bin", bad);
            var preview = DocxDocument.open(docs.input(body.toString(), "", links.toString(), parts)).withInteractiveForms();
            try (var file = docs.pdf(preview)) {
                var form = file.getDocumentCatalog().getAcroForm(null);
                require(form != null && form.getField("Room") == null && form.getField("c") instanceof PDPushButton button
                                && appearanceText(file, Lists.first(button.getWidgets()).getNormalAppearanceStream()).equals("Press & wait"),
                        "无效的复合存储不应留下单个单选项或影响其他控件 " + at);
            }
        }
    }

    // 把初始外观放到临时页，直接核查可见字形行。字段值正确并不能证明 AP 已按实际矩形排好。
    private static String appearanceText(PDDocument file,
                                         org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream stream)
            throws IOException {
        var page = new org.apache.pdfbox.pdmodel.PDPage();
        file.addPage(page);
        try {
            try (var out = new org.apache.pdfbox.pdmodel.PDPageContentStream(file, page)) {
                out.drawForm(stream);
            }
            var reader = new PDFTextStripper();
            reader.setStartPage(file.getNumberOfPages());
            reader.setEndPage(file.getNumberOfPages());
            return reader.getText(file).strip();
        } finally {
            file.removePage(page);
        }
    }

    private void formRectangles(String object, String ax, byte[] preview) throws IOException {
        String edit = """
                <ax:ocx xmlns:ax="%s" ax:classid="{8BD21D10-EC42-11CE-9E0D-00AA006002F3}" ax:persistence="persistPropertyBag">
                  <ax:ocxPr ax:name="MultiLine" ax:value="1"/><ax:ocxPr ax:name="Value" ax:value="%s"/>
                </ax:ocx>""";
        String props = """
                <w:rPr><w:rFonts w:ascii="%1$s" w:hAnsi="%1$s" w:cs="%1$s"/>
                  <w:sz w:val="%2$d"/><w:szCs w:val="%2$d"/><w:lang w:val="%3$s" w:bidi="%3$s"/></w:rPr>""";
        String para = """
                <w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/><w:ind w:left="%d"/></w:pPr>%s</w:p>""";
        String links = rel("a", "control", "a.xml") + rel("preview", "image", "preview.png");
        for (String mode : List.of("normal", "clip", "outside", "turn", "thai", "short")) {
            boolean thai = mode.equals("thai") || mode.equals("short");
            if (thai && !docs.hasFont("thsarabun.ttf"))
                continue;
            String value = thai ? "การพัฒนาคุณภาพการศึกษา" : "Alpha Bravo Charlie Delta Foxtrot";
            var parts = Map.of("word/a.xml", edit.formatted(ax, value).getBytes(UTF_8), "word/preview.png", preview);
            boolean turn = mode.equals("turn");
            int height = turn ? 28 : mode.equals("short") ? 30 : 60;
            int indent = mode.equals("clip") ? -900 : mode.equals("outside") ? -1980 : 0;
            String style = thai ? props.formatted("TH SarabunPSK", 34, "th-TH") : props.formatted("Calibri", 24, "en-US");
            String body = para.formatted(indent, object.replace("<w:r>", "<w:r>" + style)
                    .replace("64pt;height:16pt", (turn ? 64 : 76) + "pt;height:" + height + "pt"));
            if (turn) body = """
                    <w:tbl><w:tblPr><w:tblW w:w="1800" w:type="dxa"/><w:tblLayout w:type="fixed"/></w:tblPr>
                    <w:tblGrid><w:gridCol w:w="1800"/></w:tblGrid><w:tr><w:trPr><w:trHeight w:val="1600" w:hRule="exact"/>
                    </w:trPr><w:tc><w:tcPr><w:tcW w:w="1800" w:type="dxa"/><w:textDirection w:val="tbRl"/></w:tcPr>
                    %s</w:tc></w:tr></w:tbl>""".formatted(body);
            var doc = DocxDocument.open(docs.input(body, "", links, parts)).withInteractiveForms();
            try (var file = docs.pdf(doc)) {
                var form = file.getDocumentCatalog().getAcroForm(null);
                if (mode.equals("outside")) {
                    require(form == null, "完全位于纸外的控件不应创建空字段");
                    continue;
                }
                var widget = Lists.first(form.getField("a").getWidgets());
                var stream = widget.getNormalAppearanceStream();
                var box = stream.getBBox();
                String lines = appearanceText(file, stream);
                require(Math.abs(box.getWidth() - (turn ? 28 : indent < 0 ? 43 : 76)) < .01f
                                && Math.abs(box.getHeight() - (turn ? 64 : height)) < .01f
                                && lines.replaceAll("\\s+", "").equals(value.replace(" ", "")),
                        "表单变换或裁剪后的外观尺寸或内容不正确 " + mode + "/" + lines);
                if (thai && doc.textBackends().unicode() == DocxDocument.UnicodeBackend.ICU4J)
                    require(lines.lines().count() == (height == 60 ? 3 : 2), "泰文表单自适应断行不正确 " + lines);
                if (!thai && (turn || indent < 0))
                    require(lines.lines().count() == 5, "控件未按可见矩形折行 " + lines);
            }
        }
    }

    private void interactiveForms() throws IOException {
        String inputField = """
                <w:r><w:fldChar w:fldCharType="begin"%s><w:ffData><w:name w:val="Entry"/>
                  <w:enabled w:val="%s"/><w:textInput><w:maxLength w:val="12"/></w:textInput>
                </w:ffData></w:fldChar><w:instrText> FORMTEXT </w:instrText><w:fldChar w:fldCharType="separate"/>
                <w:t>%s</w:t><w:fldChar w:fldCharType="end"/></w:r>
                """;
        String same = """
                <w:p><w:sdt><w:sdtPr><w:tag w:val="Code"/><w:dropDownList%s>
                <w:listItem w:displayText="Same" w:value="A"/><w:listItem w:displayText="Same" w:value="B"/>
                </w:dropDownList></w:sdtPr><w:sdtContent><w:r><w:t>Same</w:t></w:r></w:sdtContent></w:sdt></w:p>
                """;
        String hidden = """
                <w:p><w:sdt><w:sdtPr><w:tag w:val="Hidden"/><w:text/></w:sdtPr><w:sdtContent>
                <w:r><w:rPr><w:vanish/></w:rPr><w:t>Unseen</w:t></w:r></w:sdtContent></w:sdt></w:p>
                """;
        var guarded = DocxDocument.open(docs.modern(hidden + same.formatted("") + same.formatted(" w:lastValue=\"B\"")))
                .withInteractiveForms();
        try (var file = docs.pdf(guarded)) {
            var form = file.getDocumentCatalog().getAcroForm(null);
            require(form.getFields().size() == 1 && form.getField("Code").getValueAsString().contains("B")
                            && !text(file, 1).contains("Unseen"),
                    "重名选项未按明确的导出值选择");
        }
        String data = """
                <w:sdt><w:sdtPr><w:alias w:val="A &amp; B"/><w:tag w:val="Entry"/><w:text/></w:sdtPr>
                  <w:sdtContent><w:p><w:r><w:t>Displayed</w:t></w:r></w:p></w:sdtContent></w:sdt>
                <w:p><w:sdt><w:sdtPr><w:alias w:val="Pick"/><w:showingPlcHdr/><w:dropDownList>
                  <w:listItem w:value="one" w:displayText="One"/><w:listItem w:value="two" w:displayText="Two"/>
                </w:dropDownList></w:sdtPr><w:sdtContent><w:r><w:t>Choose</w:t></w:r></w:sdtContent></w:sdt>
                <w:sdt><w:sdtPr><w:alias w:val="Combo"/><w:comboBox>
                  <w:listItem w:value="x" w:displayText="&lt;custom&gt;"/></w:comboBox></w:sdtPr>
                  <w:sdtContent><w:r><w:t>Other</w:t></w:r></w:sdtContent></w:sdt></w:p>
                <w:p><w:r><w:fldChar w:fldCharType="begin"><w:ffData><w:name w:val="Legacy"/><w:ddList>
                  <w:result w:val="1"/><w:default w:val="0"/><w:listEntry w:val="A"/><w:listEntry w:val="B"/>
                </w:ddList></w:ffData></w:fldChar><w:instrText>FORMDROPDOWN</w:instrText>
                  <w:fldChar w:fldCharType="separate"/><w:t>OLD</w:t><w:fldChar w:fldCharType="end"/></w:r>
                <w:sdt xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml">
                  <w:sdtPr><w:tag w:val="Accept"/><w14:checkbox><w14:checked w14:val="1"/></w14:checkbox></w:sdtPr>
                  <w:sdtContent><w:r><w:t>X</w:t></w:r></w:sdtContent></w:sdt>
                <w:sdt><w:sdtPr><w:tag w:val="Date"/><w:date w:fullDate="2026-08-19T19:00:00Z"/></w:sdtPr>
                  <w:sdtContent><w:r><w:t>August 19</w:t></w:r></w:sdtContent></w:sdt></w:p>
                <w:p><w:sdt><w:sdtPr><w:tag w:val="Note"/><w:text w:multiLine="1"/></w:sdtPr>
                  <w:sdtContent><w:r><w:t>Line 1</w:t><w:br/><w:t>&lt;/Note&gt;</w:t></w:r></w:sdtContent></w:sdt></w:p>
                <w:p><w:sdt><w:sdtPr><w:alias w:val="Prompt"/><w:placeholder><w:docPart w:val="DefaultPlaceholder"/>
                  </w:placeholder><w:showingPlcHdr/></w:sdtPr>
                  <w:sdtContent><w:r><w:t>Your name</w:t></w:r></w:sdtContent></w:sdt></w:p>
                <w:p><w:sdt><w:sdtPr><w:dataBinding w:xpath="/title"/><w:text/></w:sdtPr>
                  <w:sdtContent><w:r><w:t>Bound</w:t></w:r></w:sdtContent></w:sdt>
                <w:sdt><w:sdtPr><w:lock w:val="contentLocked"/></w:sdtPr><w:sdtContent>
                  <w:sdt><w:sdtPr><w:text/></w:sdtPr><w:sdtContent><w:r><w:t>Static</w:t></w:r></w:sdtContent></w:sdt>
                </w:sdtContent></w:sdt>
                <w:fldSimple w:instr="MACROBUTTON IgnoreMe Press"><w:r><w:t>Press</w:t></w:r></w:fldSimple></w:p>
                """ + "<w:p>" + inputField.formatted("", "1", "First")
                + inputField.formatted(" w:fldLock=\"1\"", "1", "Locked") + inputField.formatted("", "0", "Disabled")
                + inputField.formatted("", "1", "&quot;&lt;test&gt;") + "</w:p>";
        Path source = docs.input(data, "", "", Map.of());
        var original = DocxDocument.open(source);
        var doc = original.withInteractiveForms().withMissingSymbol(DocxDocument.MissingSymbol.BLANK);
        var output = docs.dir().resolve("表单.pdf");
        Main.convert(new String[]{source.toString(), output.toString(), "--interactive-forms"});
        try (var file = Loader.loadPDF(output.toFile())) {
            var form = file.getDocumentCatalog().getAcroForm(null);
            require(form != null && form.getFields().size() == 11 && form.getField("Accept") instanceof PDCheckBox box
                            && box.isChecked(), "命令行未保留交互控件或复选框状态");
        }
        try (var file = docs.pdf(original)) {
            require(file.getDocumentCatalog().getAcroForm(null) == null, "默认 PDF 不应出现可填写控件");
        }
        var stream = new ByteArrayOutputStream();
        try (var file = docs.pdf(doc)) {
            var form = file.getDocumentCatalog().getAcroForm(null);
            require(form != null && form.getFields().size() == 11 && !form.getNeedAppearances(), "表单数量或外观不正确");
            require(form.getField("Prompt").getValueAsString().isEmpty(),
                    "富文本占位说明不应作为填写值");
            require(form.getField("Note") instanceof PDTextField note && note.isMultiline()
                    && note.getValue().equals("Line 1\n</Note>"), "多行文本被截断");
            require(form.getField("Entry_2") instanceof PDTextField text && text.getMaxLen() == 12
                    && text.getValue().equals("First"), "同名旧式文本域被合并或缺少长度限制");
            require(form.getField("Pick") instanceof PDComboBox pick && !pick.isEdit()
                    && pick.getOptionsDisplayValues().equals(List.of("Choose", "One", "Two"))
                    && form.getField("Combo") instanceof PDComboBox combo && combo.isEdit()
                    && combo.getValue().equals(List.of("Other")), "下拉和组合框属性或显示值丢失");
            require(form.getField("Accept") instanceof PDCheckBox box && box.isChecked()
                    && form.getField("button") instanceof PDPushButton, "按钮和复选框类型或初始状态错误");
            require(form.getField("Date").getValueAsString().equals("2026-08-19")
                    && ((PDComboBox) form.getField("Legacy")).getValue().equals(List.of("B")), "日期或旧式选项错误");
            for (var field : form.getFields()) {
                var widget = Lists.first(field.getWidgets());
                require(widget.isPrinted() && widget.getPage() != null && widget.getNormalAppearanceStream() != null
                        && widget.getAction() == null && !widget.getCOSObject().containsKey("AA")
                        && !field.getCOSObject().containsKey("AA"), "控件缺少打印外观或带有动作");
            }
            form.getField("Entry_2").setValue("Revised");
            form.getField("Pick").setValue("two");
            form.getField("Combo").setValue("Free");
            ((PDCheckBox) form.getField("Accept")).unCheck();
            file.save(stream);
        }
        try (var file = Loader.loadPDF(stream.toByteArray())) {
            var form = file.getDocumentCatalog().getAcroForm(null);
            require(form.getField("Entry").getValueAsString().equals("Displayed")
                    && form.getField("Entry_2").getValueAsString().equals("Revised")
                    && ((PDComboBox) form.getField("Pick")).getValue().equals(List.of("two"))
                    && ((PDComboBox) form.getField("Combo")).getValue().equals(List.of("Free"))
                    && !((PDCheckBox) form.getField("Accept")).isChecked(), "另存后丢失填写值或同名字段相互覆盖");
        }
        String dropdown = """
                <w:p><w:r><w:fldChar w:fldCharType="begin"%s><w:ffData><w:name w:val="Dept"/>
                  <w:ddList>%s<w:listEntry w:val="Arts"/><w:listEntry w:val="Science"/><w:listEntry w:val=""/></w:ddList>
                </w:ffData></w:fldChar><w:instrText> FORMDROPDOWN </w:instrText>%s
                <w:fldChar w:fldCharType="end"/></w:r></w:p>
                """;
        String emptyLists = dropdown.formatted("", "", "")
                + dropdown.formatted("", "<w:default w:val=\"1\"/>", "<w:fldChar w:fldCharType=\"separate\"/>")
                + dropdown.formatted(" w:fldLock=\"1\"", "", "");
        var lists = DocxDocument.open(docs.input(emptyLists, "", "", Map.of()));
        try (var file = docs.pdf(lists)) {
            require(new PDFTextStripper().getText(file).replaceAll("\\s+", "").equals("ArtsScience"),
                    "未写域缓存的下拉选项丢失或错误刷新了锁定域");
        }
        try (var file = docs.pdf(lists.withInteractiveForms())) {
            var form = file.getDocumentCatalog().getAcroForm(null);
            require(form.getFields().size() == 2 && ((PDComboBox) form.getField("Dept")).getValue().equals(List.of("Arts"))
                    && ((PDComboBox) form.getField("Dept_2")).getValue().equals(List.of("Science"))
                    && new PDFTextStripper().getText(file).isBlank(), "交互下拉选项错误或重复写入静态文字");
        }
        if (docs.hasFont("Simsun.ttc")) {
            // 首次显示时没有汉字，切换到从未在正文出现的选项后还要能重建外观。
            String cn = """
                    <w:p><w:sdt><w:sdtPr><w:alias w:val="Time"/><w:dropDownList>
                      <w:listItem w:value="any" w:displayText="Any"/>
                      <w:listItem w:value="am" w:displayText="上午 10:00"/>
                      <w:listItem w:value="pm" w:displayText="下午 14:00"/>
                    </w:dropDownList></w:sdtPr><w:sdtContent>
                      <w:r><w:rPr><w:rFonts w:eastAsia="宋体"/></w:rPr><w:t>Any</w:t></w:r></w:sdtContent>
                    </w:sdt></w:p>
                    """;
            stream.reset();
            try (var file = docs.pdf(DocxDocument.open(docs.input(cn, "", "", Map.of())).withInteractiveForms())) {
                file.getDocumentCatalog().getAcroForm(null).getField("Time").setValue("pm");
                file.save(stream);
            }
            try (var file = Loader.loadPDF(stream.toByteArray())) {
                var form = file.getDocumentCatalog().getAcroForm(null);
                require(((PDComboBox) form.getField("Time")).getValue().equals(List.of("pm")), "中文下拉值丢失");
                form.flatten();
                require(new PDFTextStripper().getText(file).replace(" ", "").contains("下午14:00"),
                        "修改中文下拉框后未保存选项的显示字形");
            }
        }
        String protection = "<w:settings xmlns:w=\"" + W + "\"><w:documentProtection w:enforcement=\"1\""
                + " w:edit=\"readOnly\"/></w:settings>";
        var locked = DocxDocument.open(docs.input(data, "", rel("cfg", "settings", "settings.xml"),
                Map.of("word/settings.xml", protection.getBytes(UTF_8))));
        try (var file = docs.pdf(locked.withInteractiveForms())) {
            require(file.getDocumentCatalog().getAcroForm(null) == null, "只读文档出现可填写控件");
        }
    }

    private void formFields() throws IOException {
        String field = """
                <w:r><w:fldChar w:fldCharType="begin"><w:ffData><w:name w:val="Q&amp;%s"/>
                  <w:checkBox><w:size w:val="18"/><w:default w:val="1"/>%s</w:checkBox></w:ffData>
                </w:fldChar></w:r><w:bookmarkStart w:id="%s" w:name="Box%s"/>
                <w:r><w:instrText> FORM</w:instrText></w:r>
                <w:r><w:instrText>CHECKBOX </w:instrText></w:r>%s
                <w:r><w:fldChar w:fldCharType="end"/></w:r><w:bookmarkEnd w:id="%s"/>
                """;
        String cached = "<w:r><w:fldChar w:fldCharType=\"separate\"/><w:t>OLD</w:t></w:r>";
        String delimited = field.replace("> FORM<", ">&#160;FORM<")
                .replace(">CHECKBOX <", ">CHECKBOX&#12288;\\* MERGEFORMAT<");
        String cases = "<w:p>" + delimited.formatted(1, "", 1, 1, "", 1)
                + delimited.formatted(2, "<w:checked w:val=\"0\"/>", 2, 2, cached, 2)
                    .replace("Type=\"begin\"", "Type=\"begin\" w:fldLock=\"1\"")
                + field.replace(" FORM", " FORM&#160;").formatted(3, "", 3, 3, cached, 3)
                + field.replace(" FORM", "&#8239;FORM").formatted(4, "", 4, 4, cached, 4)
                + "<w:r><w:t>Q&#160;Z</w:t></w:r></w:p>";
        var separated = DocxDocument.open(docs.modern(cases));
        try (var file = docs.pdf(separated.withInteractiveForms())) {
            var form = file.getDocumentCatalog().getAcroForm(null);
            require(form.getFields().size() == 1 && ((PDCheckBox) form.getField("Q&1")).isChecked(),
                    "域名跨 run 或含不换行空格时仍应识别可填写的复选框并遵守锁定");
        }
        String body = "<w:p>" + field.formatted(1, "", 1, 1, "", 1)
                + field.formatted(2, "<w:checked w:val=\"0\"/>", 2, 2, cached, 2)
                + "<w:r><w:t>Z</w:t></w:r></w:p>";
        var doc = DocxDocument.open(docs.modern(body));
        try (var file = docs.pdf(doc)) {
            require(text(file, 1).equals("Z"), "复选框不应重复显示过期的缓存文字");
            require(file.getDocumentCatalog().getAcroForm(null) == null, "静态复选框误生成表单");
            float width = (positions(file).get("Z") - 12) / 2;
            require(width > 8 && width < 16, "复选框未按字号占位");
            var image = new PDFRenderer(file).renderImage(0, 6);
            int[] ink = new int[2];
            for (int i = 0; i < 2; i++) {
                int x = Math.round((12 + (i + .5f) * width) * 6);
                for (int y = 0; y < 180; y++) if ((image.getRGB(x, y) & 255) < 128) ink[i]++;
            }
            require(ink[1] >= 6 && ink[0] > ink[1] + 1, "选中框的交叉线或未选框的轮廓丢失");
        }

        try (var file = docs.pdf(doc.withInteractiveForms())) {
            var form = file.getDocumentCatalog().getAcroForm(null);
            require(form.getFields().size() == 2 && ((PDCheckBox) form.getField("Q&1")).isChecked()
                    && !((PDCheckBox) form.getField("Q&2")).isChecked(), "交互复选框丢失原名或状态");
        }
        // 首段指令只有一个空格。只改变其复杂文字字族不应改变框宽，改变 szCs 应生效。
        String automatic = field.replace("<w:size w:val=\"18\"/>", "<w:sizeAuto/>")
                .replace("<w:instrText> FORM", """
                        <w:rPr><w:rFonts w:ascii="Calibri" w:cs="David"/><w:rtl/>
                        <w:sz w:val="14"/><w:szCs w:val="24"/></w:rPr>
                        <w:instrText xml:space="preserve"> </w:instrText></w:r>
                        <w:r><w:instrText>FORM""");
        String controls = "<w:p>" + automatic.formatted(1, "", 1, 1, "", 1)
                + automatic.replace("David", "Calibri").formatted(2, "", 2, 2, "", 2)
                + automatic.replace("val=\"24\"", "val=\"32\"").formatted(3, "", 3, 3, "", 3)
                + "</w:p>";
        var autoDoc = DocxDocument.open(docs.modern(controls));
        try (var file = docs.pdf(autoDoc.withInteractiveForms())) {
            var form = file.getDocumentCatalog().getAcroForm(null);
            float first = Lists.first(form.getField("Q&1").getWidgets()).getRectangle().getWidth();
            float second = Lists.first(form.getField("Q&2").getWidgets()).getRectangle().getWidth();
            float third = Lists.first(form.getField("Q&3").getWidgets()).getRectangle().getWidth();
            require(Math.abs(first - second) < .02f && third > second * 1.25f,
                    "复选框应沿用指令起始处的西文字体和复杂文字字号 " + first + "/" + second + "/" + third);
        }
        String justified = """
                <w:p><w:pPr><w:jc w:val="both"/></w:pPr>
                  <w:r><w:t xml:space="preserve">A </w:t></w:r>%s
                  <w:r><w:t>B</w:t><w:br/><w:t>C&#160;</w:t></w:r>%s
                  <w:r><w:t>D</w:t><w:br/><w:t xml:space="preserve">E </w:t></w:r>%s
                  <w:r><w:t>F</w:t></w:r>
                </w:p>
                """.formatted(field.formatted(4, "", 4, 4, "", 4), field.formatted(5, "", 5, 5, "", 5),
                        field.formatted(6, "", 6, 6, "", 6));
        String western = STYLES
                .replace("</w:rPr></w:rPrDefault>",
                        "<w:lang w:val=\"en-GB\" w:eastAsia=\"en-GB\"/></w:rPr></w:rPrDefault>");
        for (boolean suppress : new boolean[]{false, true}) {
            byte[] settings = suppress ? new String(MODERN, UTF_8).replace("<w:compat>",
                    "<w:compat><w:doNotExpandShiftReturn/>").getBytes(UTF_8) : MODERN;
            var source = docs.input(justified, "", rel("conf", "settings", "settings.xml"),
                    Map.of("word/settings.xml", settings), PAGE, western);
            try (var file = docs.pdf(DocxDocument.open(source))) {
                var x = positions(file);
                require((suppress ? x.get("B") < 60 : x.get("B") > 180)
                        && x.get("D") < 60 && x.get("F") < 60,
                        "复选框前的普通空格应只在允许拉宽的两端对齐行分配余宽 " + x);
            }
        }
        body = """
                <w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>
                  <w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="1800"/></w:tblGrid>
                  <w:tr><w:trPr><w:trHeight w:val="900"/></w:trPr><w:tc><w:p/></w:tc>
                    <w:tc><w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml"
                       xmlns:o="urn:schemas-microsoft-com:office:office">
                      <v:line style="position:absolute" o:allowincell="f" from="15pt,20pt" to="105pt,20pt"
                       strokecolor="#146CC0" strokeweight="2pt"/>
                    </w:pict></w:r></w:p></w:tc>
                  </w:tr>
                </w:tbl>
                """;
        for (boolean legacy : new boolean[]{true, false}) {
            doc = DocxDocument.open(legacy ? docs.input(body, "", "", Map.of()) : docs.modern(body));
            require(doc.warnings().isEmpty(), "读取表单填写线不应产生警告");
            try (var file = docs.pdf(doc)) {
                var image = new PDFRenderer(file).renderImage(0, 2);
                require(((image.getRGB(100, 64) & 0xffffff) == 0x146cc0) == legacy
                        && ((image.getRGB(300, 64) & 0xffffff) == 0x146cc0) != legacy, "VML 线条未按兼容模式选择参照点");
            }
        }
    }
}

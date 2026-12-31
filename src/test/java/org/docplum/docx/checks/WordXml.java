package org.docplum.docx.checks;

import static java.nio.charset.StandardCharsets.UTF_8;

/** 共用 OOXML 片段。页面与段落几何使用缇，绘图辅助方法接收磅。 */
public final class WordXml {
    private WordXml() {}

    public static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";

    public static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";

    public static final String PAGE = """
            <w:pgSz w:w="4800" w:h="2400"/>
            <w:pgMar w:top="240" w:bottom="240" w:left="240" w:right="240" w:header="0" w:footer="0"/>
            """;

    public static final String TYPES = """
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Default Extension="png" ContentType="image/png"/>
              <Override PartName="/word/document.xml"
                ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
            </Types>
            """;

    public static final String STYLES = """
            <w:styles xmlns:w="%s">
              <w:docDefaults>
                <w:pPrDefault><w:pPr><w:spacing w:line="240" w:lineRule="exact"/></w:pPr></w:pPrDefault>
                <w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri"/><w:sz w:val="18"/></w:rPr></w:rPrDefault>
              </w:docDefaults>
              <w:style w:type="paragraph" w:styleId="Indented">
                <w:pPr><w:ind w:left="200" w:hanging="200"/></w:pPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="16"><w:name w:val="toc 1"/></w:style>
              <w:style w:type="character" w:styleId="25"><w:name w:val="Hyperlink"/>
                <w:rPr><w:color w:val="0000FF"/><w:u w:val="single"/></w:rPr>
              </w:style>
              <w:style w:type="table" w:styleId="Keep"><w:trPr><w:cantSplit/></w:trPr></w:style>
            </w:styles>
            """.formatted(W);

    // 测试同一字形或词内断点时，两类西文要显式使用同一字体。
    public static final String LATIN_STYLES = STYLES.replace("w:ascii=\"Calibri\"",
            "w:ascii=\"Calibri\" w:hAnsi=\"Calibri\"");

    public static final String MONO_10 = LATIN_STYLES.replace("Calibri", "Courier New").replace("w:val=\"18\"", "w:val=\"20\"");
    public static final String SQUARE_WRAP = "<wp:wrapSquare wrapText=\"bothSides\"/>";

    public static final byte[] MODERN = """
                <w:settings xmlns:w="%s"><w:compat>
                  <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
                </w:compat></w:settings>
                """.formatted(W).getBytes(UTF_8);

    // 下面的嵌套与定位试件以 108 twip 内边距为坐标基准，显式给出，避免依赖普通表格样式。
    public static final String TABLE_PADDING = """
            <w:tblCellMar><w:left w:type="dxa" w:w="108"/><w:right w:type="dxa" w:w="108"/></w:tblCellMar>""";

    public static String rel(String id, String type, String target) {
        return "<Relationship Id=\"" + id + "\" Type=\"" + R + "/" + type + "\" Target=\"" + target + "\"/>";
    }

    public static String rels(String items) {
        return "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + items + "</Relationships>";
    }

    public static String para(String text) {
        return "<w:p><w:r><w:t>" + text + "</w:t></w:r></w:p>";
    }

    public static String row(String props, String paragraphs) {
        return "<w:tr><w:trPr>" + props + "</w:trPr><w:tc>" + paragraphs + "</w:tc></w:tr>";
    }

    public static String paragraphLines(String letter, int count, String props) {
        String content = "<w:t>" + letter + "</w:t>";
        return "<w:p><w:pPr>" + props + "</w:pPr><w:r>" + content
                + ("<w:br/>" + content).repeat(count - 1) + "</w:r></w:p>";
    }

    public static String rectangle(String wrapping, int width, int height, int offset) {
        return """
                <w:r><w:drawing xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
                <wp:anchor distR="63500">
                  <wp:positionH relativeFrom="column"><wp:posOffset>0</wp:posOffset></wp:positionH>
                  <wp:positionV relativeFrom="paragraph"><wp:posOffset>%d</wp:posOffset></wp:positionV>
                  <wp:extent cx="%d" cy="%d"/>%s
                  <a:graphic><a:graphicData><wps:wsp>
                    <wps:spPr><a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="126599"/></a:solidFill></wps:spPr>
                  </wps:wsp></a:graphicData></a:graphic>
                </wp:anchor></w:drawing></w:r>
                """.formatted(offset * 12700, width * 12700, height * 12700, wrapping);
    }

    public static String wordPartType(String part) {
        return "<Override PartName=\"/word/" + part + ".xml\" ContentType=\"application/vnd.openxmlformats-"
                + "officedocument.wordprocessingml." + part + "+xml\"/>";
    }

    public static final String FLOATING_TABLE = """
            <w:tbl><w:tblPr>
              <w:tblpPr w:horzAnchor="page" w:vertAnchor="text" w:tblpX="201" w:tblpY="1" w:rightFromText="80"/>
              <w:tblW w:w="1600" w:type="dxa"/><w:tblLayout w:type="fixed"/>
              <w:tblCellMar><w:top w:w="60"/><w:bottom w:w="40"/></w:tblCellMar></w:tblPr>
              <w:tblGrid><w:gridCol w:w="1600"/></w:tblGrid><w:tr><w:trPr>
              <w:trHeight w:val="800" w:hRule="atLeast"/></w:trPr>
              <w:tc><w:tcPr><w:shd w:fill="126599"/></w:tcPr>%s</w:tc></w:tr>
            </w:tbl>
            """.formatted(para("Cell"));
}

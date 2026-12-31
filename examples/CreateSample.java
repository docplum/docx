import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Generate a small DOCX from scratch with JDK 17 or later. No fonts or office documents are bundled. */
public final class CreateSample {
    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("Usage: java examples/CreateSample.java output.docx");
        }
        Path output = Path.of(args[0]).toAbsolutePath();
        Files.createDirectories(output.getParent());
        try (var zip = new ZipOutputStream(Files.newOutputStream(output, StandardOpenOption.CREATE_NEW))) {
            part(zip, "[Content_Types].xml", """
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                      <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                      <Override PartName="/word/document.xml"
                          ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                    </Types>
                    """);
            part(zip, "_rels/.rels", """
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Target="word/document.xml"
                          Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument"/>
                    </Relationships>
                    """);
            part(zip, "word/document.xml", """
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:body>
                        <w:p>
                          <w:pPr><w:spacing w:after="240"/></w:pPr>
                          <w:r>
                            <w:rPr><w:b/><w:color w:val="145469"/><w:sz w:val="40"/></w:rPr>
                            <w:t>Field notes</w:t>
                          </w:r>
                        </w:p>
                        <w:p><w:r><w:t>Observations recorded at the north entrance.</w:t></w:r></w:p>
                        <w:tbl>
                          <w:tblPr>
                            <w:tblW w:type="dxa" w:w="7200"/>
                            <w:tblBorders>
                              <w:bottom w:val="single" w:sz="8" w:color="145469"/>
                              <w:insideH w:val="single" w:sz="4" w:color="9DBEBF"/>
                            </w:tblBorders>
                          </w:tblPr>
                          <w:tblGrid><w:gridCol w:w="2400"/><w:gridCol w:w="4800"/></w:tblGrid>
                          <w:tr>
                            <w:tc><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Time</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Weather</w:t></w:r></w:p></w:tc>
                          </w:tr>
                          <w:tr>
                            <w:tc><w:p><w:r><w:t>09:15</w:t></w:r></w:p></w:tc>
                            <w:tc><w:p><w:r><w:t>Clear skies</w:t></w:r></w:p></w:tc>
                          </w:tr>
                        </w:tbl>
                        <w:p/>
                        <w:sectPr><w:pgSz w:w="11906" w:h="16838"/></w:sectPr>
                      </w:body>
                    </w:document>
                    """);
        }
        System.out.println(output);
    }

    private static void part(ZipOutputStream zip, String name, String xml) throws IOException {
        var entry = new ZipEntry(name);
        entry.setTimeLocal(java.time.LocalDateTime.of(2000, 1, 1, 0, 0));
        zip.putNextEntry(entry);
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}

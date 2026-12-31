import org.docplum.docx.DocxDocument;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;

/** Convert a DOCX to PDF with optional local fonts on Java 17 or later. */
public final class Convert {
    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            throw new IllegalArgumentException("Usage: Convert input.docx output-directory [font-file-or-directory ...]");
        }
        Path output = Path.of(args[1]);
        Path[] fonts = Arrays.stream(args).skip(2).map(Path::of).toArray(Path[]::new);
        var doc = DocxDocument.open(args[0]).withLayoutFonts(fonts);
        var backends = doc.textBackends();
        System.out.println(backends.unicode() + " " + backends.unicodeVersion());
        backends.warnings().forEach(System.err::println);

        var result = doc.writePdf(output.resolve("notes.pdf"));
        System.out.println("PDF pages = " + result.pages());
        result.warnings().forEach(System.err::println);
    }
}

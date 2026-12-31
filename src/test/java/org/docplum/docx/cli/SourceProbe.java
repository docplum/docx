package org.docplum.docx.cli;

import org.docplum.docx.DocxDocument.OpenOptions;
import org.docplum.docx.internal.model.Model.Document;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.section.LayoutDefaults;
import org.docplum.docx.internal.model.text.TextStyle;
import org.docplum.docx.internal.ooxml.WordReader;
import org.docplum.docx.internal.ooxml.opc.PackageSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

/** 在本机字体替换之前检查原稿指定的字族、样式和缓存。仅用于普通正文段落。 */
record SourceProbe(Document document) {
    static final LayoutDefaults WORD = new LayoutDefaults(612, 792, null, null, Locale.ROOT);

    static SourceProbe read(Path source) throws IOException {
        return read(source, WORD, OpenOptions.DEFAULT);
    }

    static SourceProbe read(Path source, LayoutDefaults defaults, OpenOptions options) throws IOException {
        try (var input = PackageSource.open(source)) {
            return new SourceProbe(WordReader.read(input, defaults, options));
        }
    }

    Paragraph paragraph(int index) {
        return (Paragraph) document.sections().get(0).body().get(index);
    }

    TextStyle style(String token) {
        for (var section : document.sections()) {
            for (var block : section.body()) {
                if (block instanceof Paragraph paragraph) {
                    for (var inline : paragraph.inlines()) {
                        if (inline instanceof Text run && run.value().contains(token)) return run.style();
                    }
                }
            }
        }
        throw new AssertionError("正文中未找到 " + token);
    }
}

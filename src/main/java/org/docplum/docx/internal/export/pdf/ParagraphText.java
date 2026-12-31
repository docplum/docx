package org.docplum.docx.internal.export.pdf;

import org.docplum.docx.internal.export.pdf.PdfText.Atom;
import org.docplum.docx.internal.model.Model.Bookmark;
import org.docplum.docx.internal.model.Model.Break;
import org.docplum.docx.internal.model.Model.LineBreak;
import org.docplum.docx.internal.model.Model.Text;
import org.docplum.docx.internal.model.Model.Writing;
import org.docplum.docx.internal.model.Paragraph;

import java.util.BitSet;
import java.util.List;

/** 同一 PDF 内未施加行内间距的静态字簇及原词断点。仅重用度量，不重用行、边框和浮动坐标。 */
record ParagraphText(PdfFonts fonts, Writing writing, Paragraph source, List<Atom> atoms, int latinPrefix, BitSet cuts) {
    // 只接受与栏宽、高度、页码和当前行位置无关的内容。表单初始尺寸依赖容器。
    static boolean reusable(Paragraph p) {
        for (var item : p.inlines()) {
            if (item instanceof Text t && t.position() == null && !t.noteReference() && t.value().indexOf('\t') < 0) continue;
            if (!(item instanceof Bookmark || item instanceof Break || item instanceof LineBreak)) return false;
        }
        return true;
    }

    static ParagraphText capture(PdfFonts fonts, Writing writing, Paragraph p, List<Atom> atoms,
                                 int latinPrefix, BitSet cuts) {
        return reusable(p) ? new ParagraphText(fonts, writing, p, List.copyOf(atoms), latinPrefix, cuts) : null;
    }

    boolean matches(PdfFonts owner, Writing mode, Paragraph p) {
        return fonts == owner && writing.equals(mode) && source.style() == p.style()
                && source.inlines().equals(p.inlines());
    }
}

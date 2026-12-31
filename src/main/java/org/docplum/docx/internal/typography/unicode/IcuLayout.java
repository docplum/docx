package org.docplum.docx.internal.typography.unicode;

import org.docplum.docx.DocxDocument;
import org.docplum.docx.internal.typography.unicode.UnicodeLayout.WritingSystem;

import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.lang.UProperty;
import com.ibm.icu.lang.UScript;
import com.ibm.icu.text.Bidi;
import com.ibm.icu.text.BreakIterator;
import com.ibm.icu.util.VersionInfo;

import java.util.Locale;
import java.util.function.IntUnaryOperator;

import static org.docplum.docx.internal.typography.unicode.UnicodeLayout.boundaries;

/** 可选依赖隔离在这一处。某些打包方式只保留了类，缺少实际运行所需的字典或双向数据。 */
final class IcuLayout extends UnicodeLayout {
    private final WritingSystem[] scripts = new WritingSystem[UCharacter.getIntPropertyMaxValue(UProperty.SCRIPT) + 1];

    private IcuLayout() {
        super("");
        for (int i = 0; i < scripts.length; i++) {
            scripts[i] = new WritingSystem(UScript.getShortName(i), UScript.isRightToLeft(i));
        }
    }

    static UnicodeLayout checked() {
        var layout = new IcuLayout();
        var levels = layout.levels("אב", new byte[2], true);
        Object[] items = {0, 1};
        layout.reorder(new byte[]{(byte) levels.applyAsInt(0), (byte) levels.applyAsInt(1)}, items);
        // 检查实际行为，兼容由其他依赖带入且具备所需能力的版本。
        if (!items[0].equals(1) || !layout.system('ع').rtl() || layout.characters("क्षि").length != 2
                || layout.lines("ภาษาไทย").length < 3) {
            return new UnicodeLayout("ICU4J " + layout.version() + " 的文字边界或双向数据不兼容，已使用 JDK Unicode");
        }
        return layout;
    }

    @Override public DocxDocument.UnicodeBackend backend() { return DocxDocument.UnicodeBackend.ICU4J; }
    @Override public String version() { return VersionInfo.ICU_VERSION.toString(); }

    @Override public int[] characters(String value) {
        var iter = BreakIterator.getCharacterInstance(Locale.ROOT);
        iter.setText(value);
        return boundaries(value, iter::next);
    }

    @Override public int[] lines(String value) {
        var iter = BreakIterator.getLineInstance(Locale.ROOT);
        iter.setText(value);
        return boundaries(value, iter::next);
    }

    @Override public IntUnaryOperator levels(String value, byte[] embeddings, boolean rtl) {
        int direction = rtl ? Bidi.DIRECTION_RIGHT_TO_LEFT : Bidi.DIRECTION_LEFT_TO_RIGHT;
        var order = embeddings == null ? new Bidi(value, direction)
                : new Bidi(value.toCharArray(), 0, embeddings, 0, value.length(), direction);
        return order::getLevelAt;
    }

    @Override public void reorder(byte[] levels, Object[] items) {
        Bidi.reorderVisually(levels, 0, items, 0, items.length);
    }

    @Override WritingSystem system(int cp) { return scripts[UScript.getScript(cp)]; }
}

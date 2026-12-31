package org.docplum.docx.internal.typography.unicode;

/** 对非负十进制数逐位换字，不插入计数单位。 */
public final class DecimalDigits {
    private DecimalDigits() {}

    public static String digits(int n, String glyphs) {
        var value = new StringBuilder(Integer.toString(n));
        for (int i = 0; i < value.length(); i++) value.setCharAt(i, glyphs.charAt(value.charAt(i) - '0'));
        return value.toString();
    }
}

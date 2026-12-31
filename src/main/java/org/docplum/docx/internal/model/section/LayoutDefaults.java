package org.docplum.docx.internal.model.section;

import java.util.Locale;

/** 文件没有指定纸面或字体时才使用。保留字号是否由调用方指定的信息。 */
public record LayoutDefaults(float widthPt, float heightPt, String explicitFont, Float explicitSize, Locale locale) {
    public String fontFamily() { return explicitFont == null ? "Aptos" : explicitFont; }

    // 显式设置 12 磅与省略字号有区别，例如空 rPrDefault 的内置字号为 10 磅。
    public float sizeOr(float defaultSize) { return explicitSize == null ? defaultSize : explicitSize; }

    public boolean hasFontOverride() { return explicitFont != null || !locale.equals(Locale.ROOT); }

    public String script(String slot) {
        String script = LanguageDefaults.script(locale);
        return switch (slot) {
            case "eastAsia" -> LanguageDefaults.eastAsian(script) ? script : "";
            case "cs" -> LanguageDefaults.eastAsian(script) ? "" : script;
            default -> "";
        };
    }

    public String fontFor(String themeScript, String slot) {
        if (explicitFont != null) return explicitFont;
        String script = themeScript.isEmpty() ? script(slot) : themeScript;
        return LanguageDefaults.bodyFont(script, fontFamily());
    }
}

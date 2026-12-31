package org.docplum.docx;

import org.docplum.docx.internal.model.section.LanguageDefaults;
import org.docplum.docx.internal.model.section.LayoutDefaults;
import org.docplum.docx.internal.typography.font.FontFallbacks;

import java.util.Locale;
import java.util.Objects;

/**
 * 仅在整份文档同时缺少纸张尺寸、默认正文样式和默认字号时使用。长度单位为磅。
 * 可以复用同一份配置，with 系列方法返回新对象，文档显式格式始终优先。
 */
public final class FallbackLayout {
    /** 默认采用 Letter 纸，按文字系统补充正文用字。 */
    public static final FallbackLayout WORD = new FallbackLayout(612, 792, null, null, Locale.ROOT);

    private final float widthPt, heightPt;
    private final Float explicitSize;
    private final String explicitFont;
    private final Locale locale;

    /**
     * 显式指定纸张、所有文字的备用字体和字号。
     * @param widthPt 纸宽，有限正数
     * @param heightPt 纸高，有限正数
     * @param fontFamily 备用字族名
     * @param fontSizePt 备用字号，至少 0.5 磅
     * @throws IllegalArgumentException 尺寸、字族名或字号无效
     */
    public FallbackLayout(float widthPt, float heightPt, String fontFamily, float fontSizePt) {
        this(widthPt, heightPt, FontFallbacks.checkedFamily(fontFamily), fontSizePt, Locale.ROOT);
    }

    private FallbackLayout(float widthPt, float heightPt, String explicitFont, Float fontSizePt, Locale locale) {
        if (!Float.isFinite(widthPt) || !Float.isFinite(heightPt) || widthPt <= 0 || heightPt <= 0) {
            throw new IllegalArgumentException("回退纸张的宽度和高度必须是有限正数");
        }
        if (fontSizePt != null && (!Float.isFinite(fontSizePt) || fontSizePt < .5f)) {
            throw new IllegalArgumentException("回退字号必须是至少 0.5 磅的有限数");
        }
        this.widthPt = widthPt;
        this.heightPt = heightPt;
        this.explicitFont = explicitFont;
        this.explicitSize = fontSizePt;
        this.locale = locale;
    }

    /**
     * 地区决定纸张，语言和书写系统决定补充字体。未指定地区时保留内置纸张。
     * @param locale 包含语言或地区的设置
     * @return 对应的版式
     * @throws IllegalArgumentException 未指定语言和地区
     */
    public static FallbackLayout forLocale(Locale locale) {
        Objects.requireNonNull(locale);
        if (locale.getLanguage().isEmpty() && locale.getCountry().isEmpty()) {
            throw new IllegalArgumentException("请提供语言或地区，例如 zh-CN");
        }
        var layout = new FallbackLayout(WORD.widthPt, WORD.heightPt, null, null, locale);
        if (locale.getCountry().isEmpty() && locale.getUnicodeLocaleType("rg") == null) return layout;
        return LanguageDefaults.letter(locale) ? layout : layout.withPaper(595.3f, 841.9f);
    }

    /**
     * 指定备用纸张。
     * @param widthPt 纸宽
     * @param heightPt 纸高
     * @return 替换纸张尺寸后的版式
     * @throws IllegalArgumentException 尺寸不是有限正数
     */
    public FallbackLayout withPaper(float widthPt, float heightPt) {
        return new FallbackLayout(widthPt, heightPt, explicitFont, explicitSize, locale);
    }

    /**
     * 为所有文字指定备用字族。
     * @param family 字族名
     * @return 替换字族后的版式
     * @throws IllegalArgumentException 字族名为空或包含控制字符
     */
    public FallbackLayout withFontFamily(String family) {
        return new FallbackLayout(widthPt, heightPt, FontFallbacks.checkedFamily(family), explicitSize, locale);
    }

    /**
     * 指定备用字号。
     * @param points 字号，至少 0.5 磅
     * @return 替换字号后的版式
     * @throws IllegalArgumentException 字号小于 0.5 或不是有限数
     */
    public FallbackLayout withFontSize(float points) {
        return new FallbackLayout(widthPt, heightPt, explicitFont, points, locale);
    }

    /** {@return 备用纸宽，单位为磅} */
    public float widthPt() { return widthPt; }

    /** {@return 备用纸高，单位为磅} */
    public float heightPt() { return heightPt; }

    /** {@return 备用字号，未指定时返回 12 磅} */
    public float fontSizePt() { return defaults().sizeOr(12); }

    /** {@return 默认正文字族名} */
    public String fontFamily() { return defaults().fontFamily(); }

    /**
     * 字族名与排版所用的本地字体文件路径分别指定。
     * @return 正文的东亚字族名
     */
    public String eastAsiaFontFamily() { return defaults().fontFor("", "eastAsia"); }

    LayoutDefaults defaults() {
        return new LayoutDefaults(widthPt, heightPt, explicitFont, explicitSize, locale);
    }
}

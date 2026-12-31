package org.docplum.docx.internal.drawing.chart;

import org.docplum.docx.internal.Lists;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Pattern;

/** 图表数值轴、数据标签和数据表共用的数字格式。仅在读图时使用，每份缓存独立解析。 */
final class ChartNumbers {
    static final ChartNumbers GENERAL = new ChartNumbers(null, null, null);
    private static final Pattern DIGITS = Pattern.compile("(?:#,##0|0{1,32}|#+)(?:\\.0{0,32}#{0,32})?");
    private final Section positive, negative, zero;

    private ChartNumbers(Section positive, Section negative, Section zero) {
        this.positive = positive;
        this.negative = negative;
        this.zero = zero;
    }

    private record Section(String prefix, DecimalFormat digits, String suffix, boolean percent) {
        String text(double value) {
            if (digits == null) return prefix;
            if (value == 0 && digits.getMinimumIntegerDigits() == 0 && digits.getMinimumFractionDigits() == 0) {
                return prefix + suffix;
            }
            var amount = BigDecimal.valueOf(Math.abs(value));
            return prefix + digits.format(percent ? amount.movePointRight(2) : amount) + suffix;
        }
    }

    // 只把数字占位符交给 DecimalFormat。引号和转义内的百分号是字面值，
    // 会计格式的 _ 与 * 用于留空和填充，不是要绘制的字符。
    static ChartNumbers parse(String code) {
        if (code.isBlank() || code.equalsIgnoreCase("General")) return GENERAL;
        var sections = new ArrayList<Section>(3);
        var prefix = new StringBuilder();
        var suffix = new StringBuilder();
        var literal = prefix;
        DecimalFormat digits = null;
        boolean percent = false;
        for (int i = 0; i <= code.length();) {
            char ch = i == code.length() ? ';' : code.charAt(i);
            i++;
            if (ch == ';') {
                sections.add(new Section(prefix.toString(), digits, suffix.toString(), percent));
                if (sections.size() == 3) break; // 第四段只用于文本。
                prefix.setLength(0);
                suffix.setLength(0);
                literal = prefix;
                digits = null;
                percent = false;
            } else if (ch == '"' || ch == '[') {
                int end = code.indexOf(ch == '"' ? '"' : ']', i);
                if (end < 0) return GENERAL;
                String part = code.substring(i, end);
                if (ch == '"') literal.append(part);
                else if (part.startsWith("$")) literal.append(part, 1, part.indexOf('-') < 0 ? part.length() : part.indexOf('-'));
                else if (!part.matches("(?i)black|blue|cyan|green|magenta|red|white|yellow|color\\d+")) return GENERAL;
                i = end + 1;
            } else if (ch == '\\' || ch == '_' || ch == '*') {
                if (i == code.length()) return GENERAL;
                if (ch == '\\') literal.append(code.charAt(i));
                i++;
            } else if (ch == '#' || ch == '0') {
                int start = i - 1;
                while (i < code.length() && "#0,.".indexOf(code.charAt(i)) >= 0) i++;
                String pattern = code.substring(start, i);
                if (digits != null || !DIGITS.matcher(pattern).matches()) return GENERAL;
                digits = new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.ROOT));
                digits.setRoundingMode(RoundingMode.HALF_UP);
                literal = suffix;
            } else if (ch == '%') {
                percent = true;
                literal.append(ch);
            } else if (ch == '?' && sections.size() == 2 && digits == null) {
                // 会计格式的零值常为带对齐空位的 "-"??。
            } else if (" +-()$£€¥".indexOf(ch) >= 0) {
                literal.append(ch);
            } else {
                // 日期、科学计数法、条件格式等不在本数字子集内，保留原数值。
                return GENERAL;
            }
        }
        return new ChartNumbers(Lists.first(sections), sections.size() > 1 ? sections.get(1) : null,
                sections.size() > 2 ? sections.get(2) : null);
    }

    String text(double value) {
        if (!Double.isFinite(value)) return "";
        if (positive == null) return BigDecimal.valueOf(value).round(MathContext.DECIMAL64).stripTrailingZeros().toPlainString();
        if (value == 0 && zero != null) return zero.text(0);
        if (value < 0 && negative != null) return negative.text(value);
        return (value < 0 ? "-" : "") + positive.text(value);
    }

    boolean percent() { return positive != null && positive.percent; }

    String tick(double value) {
        if (!Double.isFinite(value)) return "";
        if (positive != null) return text(value);
        if (Math.abs(value) > 1e10 || value != 0 && Math.abs(value) < 1e-5) {
            return String.format(Locale.ROOT, "%.3g", value);
        }
        return BigDecimal.valueOf(value).round(MathContext.DECIMAL32).stripTrailingZeros().toPlainString();
    }
}

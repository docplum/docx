package org.docplum.docx.internal.typography.font;

/** 符号字体的旧编码到 Unicode 的映射。 */
public final class SymbolCodes {
    private SymbolCodes() {}

    // w:sym 与 w:lvlText 都可能储存旧符号字体的字节值或其 F000 私用区映射。
    public static String symbol(String family, int code) {
        if (!Character.isValidCodePoint(code)) return "";
        int index = code >= 0xf000 && code <= 0xf0ff ? code - 0xf000 : code;
        String font = FontNames.fontKey(family);
        if (font.equals("symbol")) {
            // Symbol 使用键盘键位编码希腊字母，私用区符号需先还原键位。
            if (index >= 'A' && index <= 'Z') return Character.toString("ΑΒΧΔΕΦΓΗΙϑΚΛΜΝΟΠΘΡΣΤΥςΩΞΨΖ".charAt(index - 'A'));
            if (index >= 'a' && index <= 'z') return Character.toString("αβχδεφγηιϕκλμνοπθρστυϖωξψζ".charAt(index - 'a'));
            String mapped = switch (index) {
                case 0x2d -> "−";
                case 0xa3 -> "≤";
                case 0xa5 -> "∞";
                case 0xa7 -> "♣";
                case 0xa8 -> "♦";
                case 0xa9 -> "♥";
                case 0xaa -> "♠";
                case 0xab -> "↔";
                case 0xac -> "←";
                case 0xad -> "↑";
                case 0xae -> "→";
                case 0xaf -> "↓";
                case 0xb0 -> "°";
                case 0xb1 -> "±";
                case 0xb3 -> "≥";
                case 0xb4 -> "×";
                case 0xb6 -> "∂";
                case 0xb7 -> "•";
                case 0xb8 -> "÷";
                case 0xb9 -> "≠";
                case 0xba -> "≡";
                case 0xbb -> "≈";
                case 0xbe -> "―"; // 水平延长线
                case 0xd5 -> "∏";
                case 0xd6 -> "√";
                case 0xe5 -> "∑";
                default -> "";
            };
            if (!mapped.isEmpty()) return mapped;
        }
        if (font.equals("webdings")) {
            String mapped = switch (index) {
                case 0x21 -> "🕷";
                case 0x28 -> "🗨";
                case 0x2a -> "🗰";
                case 0x41 -> "🏗";
                case 0x4e -> "👁";
                case 0x61 -> "✔";
                case 0x69 -> "🛈";
                case 0x71 -> "🗘";
                case 0xa7 -> "🕮";
                case 0xb7 -> "🎬";
                default -> "";
            };
            if (!mapped.isEmpty()) return mapped;
        }
        if (font.equals("wingdings2")) {
            String mapped = switch (index) {
                case 0x50 -> "✓";
                case 0x51 -> "🗵";
                case 0x52 -> "☑";
                case 0x53 -> "⮽";
                case 0x54 -> "☒";
                case 0x55 -> "⮾";
                case 0x56 -> "⮿";
                case 0x57 -> "🛇";
                case 0x58 -> "⦸";
                case 0x59 -> "🙱";
                case 0x5a -> "🙴";
                case 0x97 -> "●";
                default -> "";
            };
            if (!mapped.isEmpty()) return mapped;
        }
        if (font.equals("wingdings")) {
            String mapped = switch (index) {
                case 0x2a -> "🖂";
                case 0x46 -> "☞";
                case 0x4e -> "🕱";
                case 0x50 -> "🏱";
                case 0x6c -> "●";
                case 0x6e -> "■";
                case 0x6f -> "🞏";
                case 0x71 -> "❑";
                case 0x75 -> "◆";
                case 0x76 -> "❖";
                case 0xa7 -> "▪";
                case 0xa8 -> "◻";
                case 0xd8 -> "➢";
                case 0xe0 -> "→";
                case 0xe8 -> "➔";
                case 0xfa -> "―";
                case 0xfb -> "✗";
                case 0xfc -> "✓";
                case 0xfd -> "☒";
                case 0xfe -> "☑";
                default -> "";
            };
            if (!mapped.isEmpty()) return mapped;
        }
        if (font.equals("wingdings3")) {
            if (index >= 0x21 && index <= 0x29) return Character.toString("⭠⭢⭡⭣⭦⭧⭩⭨⭰".charAt(index - 0x21));
            if (index == 0x84) return "▶";
        }
        // 旧式符号字体可以把同一个字形写作 0094 或 F094。保留同一私用区码位。
        if (code >= 0x20 && code <= 0xff && (FontNames.SYMBOL_KEYS.contains(font)
                || font.equals("marlett") || font.equals("bookshelfsymbol7"))) {
            return Character.toString(0xf000 + code);
        }
        // 未知私用码保留到输出阶段，只有选定实际字体后才能判断字形是否存在。
        if (Character.isISOControl(code)) return "";
        return Character.toString(code);
    }
}

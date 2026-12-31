package org.docplum.docx.internal.typography.breaking;

import org.docplum.docx.internal.Lists;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import static java.lang.Character.UnicodeScript.*;

/** 随包的 TeX 断字模式。语言由文档指定，最短前缀、后缀取各文件的 typesetting 值。 */
public enum HyphenationRules {
    US("en-us", 2, 3), GB("en-gb", 2, 3), DE("de-1996"), ES("es"), FR("fr"),
    PT("pt", 2, 3), IT("it"), NL("nl"), PL("pl"), UK("uk"), EL("el-monoton", 1, 1),
    SK("sk", 2, 3), DA("da"), FI("fi"), RU("ru"), SV("sv"), TR("tr"), CA("ca"), HR("hr");

    private final String resource;
    private final int left, right;
    private final Locale locale;
    private final Character.UnicodeScript script;

    HyphenationRules(String code) { this(code, 2, 2); }

    HyphenationRules(String code, int left, int right) {
        this.resource = "hyph-" + code + ".tex";
        this.left = left;
        this.right = right;
        this.locale = Locale.forLanguageTag(code);
        this.script = switch (locale.getLanguage()) {
            case "ru", "uk" -> CYRILLIC;
            case "el" -> GREEK;
            default -> LATIN;
        };
    }

    public static HyphenationRules forLanguage(String tag) {
        if (tag.isEmpty()) return null;
        // 不用系统区域猜英语拼写，也不把旧德语和多调希腊语套进现代拼写规则。
        var locale = Locale.forLanguageTag(tag);
        String variant = locale.getVariant();
        return switch (locale.getLanguage()) {
            case "en" -> switch (locale.getCountry()) {
                case "US", "CA", "AU" -> US;
                case "GB" -> GB;
                default -> null;
            };
            case "de" -> variant.contains("1901") ? null : DE;
            case "el" -> variant.equalsIgnoreCase("polyton") ? null : EL;
            case "es" -> ES;
            case "fr" -> FR;
            case "pt" -> PT;
            case "it" -> IT;
            case "nl" -> NL;
            case "pl" -> PL;
            case "uk" -> UK;
            case "sk" -> SK;
            case "da" -> DA;
            case "fi" -> FI;
            case "ru" -> RU;
            case "sv" -> SV;
            case "tr" -> TR;
            case "ca" -> CA;
            case "hr" -> HR;
            default -> null;
        };
    }

    private static final Pattern WORD = Pattern.compile("\\p{L}[\\p{L}\\p{M}]*+(?:['’][\\p{L}\\p{M}]++)*+");
    private static final Pattern ADDRESS = Pattern.compile("(?i)(?:https?://|ftp://|www\\.)\\S++|(?<!\\S)\\S*?@\\S++");
    private static final Map<HyphenationRules, Dictionary> DICTIONARIES = new ConcurrentHashMap<>();

    // 样式和书签不拆词。地址、混合语言和显式断点不再自动断字。
    public static final class Passage {
        private record Span(int start, HyphenationRules language) {}
        private final StringBuilder text = new StringBuilder();
        private final ArrayList<Span> spans = new ArrayList<>();

        public int length() { return text.length(); }

        public void append(String value, HyphenationRules language) {
            if (value.isEmpty()) return;
            mark(language);
            text.append(value);
        }

        public void append(int code, HyphenationRules language) {
            mark(language);
            text.appendCodePoint(code);
        }

        private void mark(HyphenationRules language) {
            if (spans.isEmpty() || Lists.last(spans).language() != language) spans.add(new Span(text.length(), language));
        }

        public BitSet breaks(boolean capitals, boolean modern) {
            var result = new BitSet();
            if (spans.isEmpty() || spans.size() == 1 && Lists.first(spans).language() == null) return result;
            var words = WORD.matcher(text);
            var addresses = ADDRESS.matcher(text);
            int span = 0;
            boolean hasAddress = addresses.find();
            while (words.find()) {
                int start = words.start(), end = words.end();
                while (hasAddress && addresses.end() <= start) hasAddress = addresses.find();
                if (hasAddress && addresses.start() < end) continue;
                while (span + 1 < spans.size() && spans.get(span + 1).start() <= start) span++;
                var rules = spans.get(span).language();
                if (rules == null || end - start < rules.left + rules.right
                        || span + 1 < spans.size() && spans.get(span + 1).start() < end
                        || start > 0 && joined(rules, start, -1, modern)
                        || end < text.length() && joined(rules, end, 1, modern)) continue;
                // 德语文献中，单字母作者缩写后的姓氏保守地保留整词。
                if (rules == DE && initialBefore(start)) continue;
                rules.apply(words.group(), capitals, modern, start, result);
            }
            return result;
        }

        private boolean initialBefore(int start) {
            return start >= 3 && Character.isUpperCase(text.codePointAt(start))
                    && text.charAt(start - 1) == ' ' && text.charAt(start - 2) == '.'
                    && Character.isUpperCase(text.charAt(start - 3))
                    && (start == 3 || !Character.isLetterOrDigit(text.codePointBefore(start - 3)));
        }

        private boolean joined(HyphenationRules rules, int at, int step, boolean modern) {
            int c = step < 0 ? text.codePointBefore(at) : text.codePointAt(at);
            // 旧版 Word 只对连接符前的词断字，兼容模式 15 起两侧分别断字。
            // 两侧必须都是字母。保留地址、编号和单侧连接号的保护。
            if ((c == '-' || c == '/') && rules.splitCompound(modern, step)) {
                if (step < 0 && at > 1 && Character.isLetter(text.codePointBefore(at - 1))
                        || step > 0 && at + 1 < text.length() && Character.isLetter(text.codePointAt(at + 1))) return false;
            }
            return Character.isLetterOrDigit(c) || Character.getType(c) == Character.NON_SPACING_MARK
                    || "_#@/-\u00ad\u2011".indexOf(c) >= 0;
        }
    }

    private boolean splitCompound(boolean modern, int step) {
        // 仅使用两种兼容模式下都核对过词内断点的语言。
        return switch (this) {
            case US, GB, DE, ES, FR, PT, IT, NL, PL, DA, FI, RU, SV, TR, CA -> modern || step > 0;
            default -> false;
        };
    }

    private void apply(String original, boolean capitals, boolean modern, int start, BitSet result) {
        // 英语所有格不参与词典例外和词尾最少字母数的判断，也不改变词干的大小写属性。
        int suffix = original.length() - 2;
        if ((this == US || this == GB) && suffix > 0 && "'’ʼ".indexOf(original.charAt(suffix)) >= 0
                && (original.endsWith("s") || original.endsWith("S"))) original = original.substring(0, suffix);
        if (!capitals && original.equals(original.toUpperCase(locale))) return;
        String word = Normalizer.normalize(original, Normalizer.Form.NFC)
                .replace('’', '\'').replace('ʼ', '\'').toLowerCase(locale);
        // Word 同词异宽实测，兼容模式 15 会提高部分语言的最短后缀，旧版仍取词典下限。
        int minRight = !modern ? right : switch (this) {
            case DE, FI, FR, IT, ES, NL, PL, DA, RU, TR, CA -> 3;
            default -> right;
        };
        if (word.length() < left + minRight) return;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (c != '\'' && Character.UnicodeScript.of(c) != script) return;
        }
        var dictionary = DICTIONARIES.computeIfAbsent(this, Dictionary::new);
        var cuts = dictionary.points(word, left, minRight);
        // 只在查表时合成重音字母。回写原文 UTF-16 位置，不能在字母与组合符之间断行。
        if (word.length() == original.length()) {
            for (int i = cuts.nextSetBit(0); i >= 0; i = cuts.nextSetBit(i + 1)) result.set(start + i);
        } else {
            int offset = 0;
            for (int i = 0; i < original.length(); i++) {
                if (Character.getType(original.charAt(i)) == Character.NON_SPACING_MARK) continue;
                if (cuts.get(offset++)) result.set(start + i);
            }
        }
    }

    // 只读取原件中模式、例外词表这两个数据块，不执行 TeX 命令。每种语言首次使用时读取一次。
    private static final class Dictionary {
        private final Map<String, byte[]> patterns = new HashMap<>();
        private final Map<String, BitSet> exceptions = new HashMap<>();
        private int longest;

        Dictionary(HyphenationRules rules) {
            try (var input = HyphenationRules.class.getResourceAsStream(rules.resource)) {
                if (input == null) throw new IOException("缺少断字规则 " + rules.resource);
                String data = new String(input.readAllBytes(), StandardCharsets.UTF_8).replaceAll("%[^\\r\\n]*", "");
                var blocks = Pattern.compile("\\\\(patterns|hyphenation)\\s*\\{([^}]*)}").matcher(data);
                while (blocks.find()) {
                    boolean list = blocks.group(1).equals("hyphenation");
                    for (String token : blocks.group(2).strip().split("\\s+")) {
                        if (list) exception(token, rules);
                        else pattern(token);
                    }
                }
                if (patterns.isEmpty()) throw new IOException("断字规则为空 " + rules.resource);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            // 追加 Word 实测词例，保留词典已有的例外。德语 Office 单独成词或接在连字符后都不拆开。
            if (rules == DE) exception("office", rules);
            if (rules == US) {
                for (String word : new String[]{"acknowledge", "acknowl-edged", "at-tend-ance", "chem-is-try",
                        "cre-a-tive", "da-vid", "de-for-mation", "de-moc-racy", "for-mation", "genio", "ge-nii",
                        "in-for-mation", "julia", "knowledge", "med-i-cal", "med-i-cally", "pho-tog-raphy",
                        "ro-meo", "tu-i-tion"}) {
                    exception(word, rules);
                }
            }
        }

        private void pattern(String token) {
            var key = new StringBuilder();
            var weights = new byte[token.length() + 1];
            for (int i = 0; i < token.length(); i++) {
                char c = token.charAt(i);
                if (c >= '0' && c <= '9') weights[key.length()] = (byte) (c - '0');
                else key.append(c);
            }
            patterns.put(key.toString(), Arrays.copyOf(weights, key.length() + 1));
            longest = Math.max(longest, key.length());
        }

        private void exception(String token, HyphenationRules rules) {
            var word = new StringBuilder();
            var breaks = new BitSet();
            for (int i = 0; i < token.length(); i++) {
                if (token.charAt(i) == '-') breaks.set(word.length());
                else word.append(token.charAt(i));
            }
            breaks.clear(0, rules.left);
            exceptions.putIfAbsent(word.toString(), breaks);
        }

        private BitSet points(String word, int left, int right) {
            var exception = exceptions.get(word);
            // 模式与例外共享本次排版的后缀下限，不能改写其他文档复用的原始断点。
            if (exception != null) return exception.get(0, word.length() - right + 1);
            // 两端的点只用于匹配词界。重叠规则取最大权重，奇数允许断开。
            String key = "." + word + ".";
            var weights = new byte[key.length() + 1];
            for (int i = 0; i < key.length(); i++) {
                for (int j = i + 1; j <= Math.min(key.length(), i + longest); j++) {
                    var matches = patterns.get(key.substring(i, j));
                    if (matches == null) continue;
                    for (int k = 0; k < matches.length; k++) {
                        if (matches[k] > weights[i + k]) weights[i + k] = matches[k];
                    }
                }
            }
            var result = new BitSet();
            for (int i = left; i <= word.length() - right; i++) {
                if ((weights[i + 1] & 1) != 0) result.set(i);
            }
            return result;
        }
    }
}

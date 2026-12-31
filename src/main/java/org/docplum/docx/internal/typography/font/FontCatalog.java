package org.docplum.docx.internal.typography.font;

import org.docplum.docx.internal.model.text.RunFonts.Slot;
import org.docplum.docx.internal.model.text.TextStyle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.docplum.docx.internal.typography.font.FontNames.fontKey;

/** 按实际字族、文档替代关系、样式和来源顺序匹配候选字体。打开字库及输出编码由使用方负责。 */
public final class FontCatalog {
    private FontCatalog() {}

    public record Request(String family, boolean bold, boolean italic, String fallback,
                          String languageFallback, boolean scaled, boolean complexLeading) {}

    public static Request request(int cp, TextStyle style) {
        var fonts = style.fonts();
        var slot = fonts.slot(cp);
        String name = fontKey(fonts.family(slot));
        // 缺少指定的复杂文字字体时，Word 的阿拉伯字母与西文标点使用不同的备用字体。
        boolean complexFace = slot == Slot.COMPLEX;
        String fallback = "";
        String languageFallback = "";
        String symbol = FontFallbacks.geometricFont(cp);
        if (!symbol.isEmpty()) {
            fallback = fontKey(symbol);
        } else if (complexFace) {
            fallback = cp >= 0x590 && cp <= 0x8ff ? "timesnewroman" : "cambria";
        } else if (cp >= 0x1100 && Character.UnicodeScript.of(cp) == Character.UnicodeScript.HANGUL) {
            fallback = "batang";
        } else if (Character.isIdeographic(cp) || cp >= 0x3041 && cp < 0x3100
                || cp >= '①' && cp <= '⒛' && slot == Slot.EAST_ASIA) {
            // 东亚字体槽中的带圈、带括号和带点编号需要全角后备，否则字宽可能跨过悬挂制表位。
            // 只在原字族、文档和调用方的候选均不含此字时，才尝试适合该文字的本机字体。
            if (Character.isIdeographic(cp) && FontNames.usesJhengHei(name)) fallback = "microsoftjhenghei";
            languageFallback = switch (fonts.pairs()) {
                case JAPANESE -> "msmincho";
                case TRADITIONAL -> "pmingliu";
                case KOREAN -> "batang";
                default -> "simsun";
            };
        }
        return new Request(name, style.bold(), style.italic(), fallback, languageFallback, style.scaleX() != 1,
                complexFace && name.equals("arialunicodems"));
    }

    public record Candidate(FontIndex index, Set<String> names, boolean supplied, boolean strict) {
        // 文件列表提供可用字体，不等于对每个缺字都选用区段占位符。保留明确指定的字族和后备。
        public boolean eligible(Request request, FontFallbacks fallbacks) {
            if (!index.lastResort()) return true;
            String family = request.family();
            if (index.names().contains(family) || index.names().contains(fontKey(fallbacks.defaultName(family)))) return true;
            return fallbacks.names(family).stream().map(FontNames::fontKey).anyMatch(index.names()::contains);
        }

        private int rank(Request request, Map<String, Integer> order, String alternate) {
            // 先找真实族名（包括字体文件中的本地化名称）。近似别名不能抢在文档和调用方前面。
            int rank = order.size();
            for (String name : index.names()) rank = Math.min(rank, order.getOrDefault(name, rank));
            if (rank < order.size()) return rank;
            if (names.contains(request.family())) return rank;
            if (!alternate.isEmpty() && index.names().contains(alternate)) return rank + 1;
            if (!alternate.isEmpty() && names.contains(alternate)) return rank + 2;
            if (!request.fallback().isEmpty() && index.names().contains(request.fallback())) return rank + 3;
            if (!request.languageFallback().isEmpty() && index.names().contains(request.languageFallback())) return rank + 4;
            // 指定目录仅扩展可用字族，不能让按文件名排第一的字体接管所有未匹配的文字。
            return rank + (supplied && !strict ? 6 : 5);
        }

        private int styleDistance(Request request) {
            int score = strict ? 0 : 2000;
            if (index.italic() != request.italic()) score += 1000;
            return score + Math.abs(index.weight() - (request.bold() ? 700 : 400));
        }
    }

    public static Comparator<Candidate> order(Request request, FontFallbacks fontFallbacks) {
        var order = new HashMap<String, Integer>();
        order.put(request.family(), 0);
        for (String other : fontFallbacks.names(request.family())) order.putIfAbsent(fontKey(other), order.size());
        String alternate = fontKey(fontFallbacks.defaultName(request.family()));
        return Comparator.comparingInt((Candidate f) -> f.rank(request, order, alternate))
                .thenComparingInt(f -> f.styleDistance(request)).thenComparing(f -> !f.supplied());
    }

    public static List<Candidate> load(List<FontIndex.Source> supplied) throws IOException {
        var fonts = new ArrayList<Candidate>();
        var loaded = new HashSet<Path>();
        for (var src : supplied) {
            if (src.explicitFile() && loaded.add(src.path())) read(fonts, src.path(), true, true);
        }
        for (Path path : systemCandidates()) {
            if (!Files.isRegularFile(path)) continue;
            try {
                if (loaded.add(path.toRealPath())) read(fonts, path, false, false);
            } catch (IOException ignored) {
                // 可选系统字体在扫描后可能已经不可用。
            }
        }
        for (var src : supplied) {
            if (loaded.add(src.path())) read(fonts, src.path(), true, false);
        }
        if (fonts.isEmpty()) throw new IOException("找不到可嵌入的字体，请使用 --font 指定 TTF、OTF 或字体集合");
        return fonts;
    }

    private static void read(List<Candidate> fonts, Path path, boolean supplied, boolean strict) throws IOException {
        try {
            var entries = FontIndex.read(path);
            if (strict && entries.isEmpty()) {
                throw new IOException("字体不含可嵌入子集的 TrueType 或 CFF 轮廓 " + path);
            }
            for (var entry : entries) fonts.add(new Candidate(entry, aliases(entry), supplied, strict));
        } catch (IOException ex) {
            // 目录中可能混有损坏或不支持的字库。单独指定的文件仍然报告错误。
            if (strict) throw ex.getMessage() == null ? new IOException("无法读取字体文件 " + path, ex) : ex;
        }
    }

    private static Set<String> aliases(FontIndex index) {
        var names = new HashSet<>(index.names());
        if (names.contains("arial") || names.contains("liberationsans")) {
            names.add("osaka");
            names.add("centurygothic");
        }
        if (names.contains("heitisc")) {
            names.add("dengxian");
            names.add("dengxianlight");
            names.add("等线");
            names.add("microsoftyahei");
        }
        if (names.contains("yumincho") && index.trueType()) names.add("yumincho+36pkanamedium");
        // SimSun 和宋体共享近似后备，不盖过原字族、文档和调用方的选择。
        if (names.contains("songtisc")) names.add("simsun");
        if (names.contains("simsun")) names.add("宋体");
        if (names.contains("heitisc") || names.contains("simhei")) {
            names.add("黑体");
            names.add("方正小标宋简体");
        }
        if (names.contains("microsoftyahei")) names.add("微软雅黑");
        if (names.contains("microsoftjhenghei")) names.add("微軟正黑體");
        if (names.contains("stfangsong")) names.add("华文仿宋");
        if (names.contains("fangsong")) {
            names.add("仿宋");
            names.add("仿宋_gb2312");
        }
        if (names.contains("kaiti")) {
            names.add("楷体");
            names.add("楷体_gb2312");
        }
        if (names.contains("couriernew") || names.contains("dejavusansmono")) names.add("consolas");
        if (names.contains("applesymbols") || names.contains("segoeuisymbol")) names.add("applecoloremoji");
        return names;
    }

    private static List<Path> systemCandidates() {
        List<Path> paths = new ArrayList<>();
        String os = System.getProperty("os.name", "");
        if (os.startsWith("Mac")) {
            var root = Path.of("/System/Library/Fonts/Supplemental");
            for (String family : List.of("Times New Roman", "Arial", "Verdana", "Georgia", "Tahoma",
                    "Trebuchet MS", "Courier New", "Comic Sans MS", "Impact")) {
                for (String variant : List.of("", " Bold", " Italic", " Bold Italic")) {
                    paths.add(root.resolve(family + variant + ".ttf"));
                }
            }
            paths.add(Path.of("/System/Library/Fonts/Helvetica.ttc"));
            paths.add(Path.of("/System/Library/Fonts/HelveticaNeue.ttc"));
            paths.add(Path.of("/System/Library/Fonts/Avenir.ttc"));
            paths.add(root.resolve("Songti.ttc"));
            paths.add(Path.of("/System/Library/Fonts/STHeiti Medium.ttc"));
            paths.add(root.resolve("Arial Unicode.ttf"));
            paths.add(Path.of("/Library/Fonts/Arial Unicode.ttf"));
            paths.add(Path.of("/System/Library/Fonts/Apple Symbols.ttf"));
            for (String name : FontNames.SYMBOL_FONTS) paths.add(root.resolve(name + ".ttf"));
        } else if (os.startsWith("Windows")) {
            var root = Path.of(System.getenv().getOrDefault("WINDIR", "C:\\Windows"), "Fonts");
            for (String name : List.of("times.ttf", "timesbd.ttf", "timesi.ttf", "timesbi.ttf",
                    "arial.ttf", "arialbd.ttf", "ariali.ttf", "arialbi.ttf",
                    "verdana.ttf", "verdanab.ttf", "verdanai.ttf", "verdanaz.ttf",
                    "georgia.ttf", "georgiab.ttf", "georgiai.ttf", "georgiaz.ttf", "tahoma.ttf", "tahomabd.ttf",
                    "trebuc.ttf", "trebucbd.ttf", "trebucit.ttf", "trebucbi.ttf", "cour.ttf", "courbd.ttf",
                    "calibri.ttf", "calibrib.ttf", "calibrii.ttf", "calibriz.ttf", "cambria.ttc", "cambriab.ttf",
                    "segoeui.ttf", "segoeuib.ttf", "segoeuii.ttf", "segoeuiz.ttf", "simsun.ttc",
                    "msyh.ttc", "msyhbd.ttc", "msjh.ttc", "msjhbd.ttc", "simhei.ttf", "simkai.ttf", "simfang.ttf", "consola.ttf", "seguisym.ttf",
                    "symbol.ttf", "wingding.ttf", "wingdng2.ttf", "wingdng3.ttf", "webdings.ttf")) {
                paths.add(root.resolve(name));
            }
        } else {
            var root = Path.of("/usr/share/fonts/truetype");
            for (String family : List.of("Serif", "Sans", "Mono")) {
                for (String variant : List.of("Regular", "Bold", "Italic", "BoldItalic")) {
                    paths.add(root.resolve("liberation2/Liberation" + family + "-" + variant + ".ttf"));
                }
            }
            for (String name : List.of("dejavu/DejaVuSans.ttf", "dejavu/DejaVuSans-Bold.ttf", "dejavu/DejaVuSansMono.ttf", "wqy/wqy-zenhei.ttc",
                    "wqy/wqy-microhei.ttc", "droid/DroidSansFallbackFull.ttf", "arphic/uming.ttc",
                    "noto/NotoSansSC-Regular.ttf", "noto/NotoSerifSC-Regular.ttf")) {
                paths.add(root.resolve(name));
            }
        }
        // 已知字体的次序也决定了无匹配时的最后选择。仅在其后补齐本机标准目录。
        var home = Path.of(System.getProperty("user.home"));
        var roots = new ArrayList<Path>();
        if (os.startsWith("Mac")) {
            roots.add(Path.of("/System/Library/Fonts"));
            roots.add(Path.of("/Library/Fonts"));
            roots.add(home.resolve("Library/Fonts"));
        } else if (os.startsWith("Windows")) {
            roots.add(Path.of(System.getenv().getOrDefault("WINDIR", "C:\\Windows"), "Fonts"));
            String local = System.getenv("LOCALAPPDATA");
            if (local != null && !local.isBlank()) roots.add(Path.of(local, "Microsoft", "Windows", "Fonts"));
        } else {
            roots.add(Path.of("/usr/share/fonts"));
            roots.add(Path.of("/usr/local/share/fonts"));
            roots.add(home.resolve(".local/share/fonts"));
            roots.add(home.resolve(".fonts"));
        }
        for (var root : roots) {
            if (!Files.isDirectory(root)) continue;
            try {
                paths.addAll(FontIndex.directory(root));
            } catch (IOException ignored) {
                // 系统目录不一定可读。
            }
        }
        return paths;
    }
}

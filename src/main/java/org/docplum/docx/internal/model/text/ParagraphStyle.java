package org.docplum.docx.internal.model.text;

import org.docplum.docx.internal.model.Model.Block;
import org.docplum.docx.internal.model.Model.Border;
import org.docplum.docx.internal.model.Paragraph;
import org.docplum.docx.internal.model.Table;
import org.docplum.docx.internal.model.drawing.Anchor.Axis;
import org.docplum.docx.internal.model.drawing.Anchor.Wrap;
import org.docplum.docx.internal.model.section.Paper;
import org.docplum.docx.internal.model.section.Section.LineNumbers;
import org.docplum.docx.internal.model.table.CellFill;
import org.docplum.docx.internal.typography.eastasia.EastAsianCharacters;
import org.docplum.docx.internal.typography.eastasia.PunctuationPairs;

import java.util.List;
import java.util.Map;

import static org.docplum.docx.internal.model.PageUnits.gridHeight;
import static org.docplum.docx.internal.model.PageUnits.indentPoints;
import static org.docplum.docx.internal.model.PageUnits.nearestLayoutUnit;

/** 段落的有效属性，包含文档网格和按语言选择的禁排规则。 */
public record ParagraphStyle(String align, RunAlignment runAlignment, boolean spaceForUnderline,
                             float before, float after, float requestedAfter, float left, float right,
                             float firstIndent, boolean glyphIndent, float line, String rule, int heading,
                             boolean pageBefore, boolean splitPageMark, boolean keepNext, boolean keepLines,
                             boolean widowControl, CellFill shading, List<Tab> tabs, float defaultTab,
                             float grid, boolean autoLatin, boolean autoDigit, Punctuation punctuation,
                             boolean contextual, boolean addSpacing, String styleId, ParagraphFrame frame, CellFrame cellFrame,
                             ParagraphBorders borders, boolean rtl, LineNumbers lineNumbers) {
    public boolean justifiesLines() {
        return align.equals("both") || align.equals("thaiDistribute");
    }

    // 延展等级决定折行预留和余宽分配。段落方向只参与选择可以延伸的连写笔画。
    public static boolean stretchWords(String align) {
        return switch (align) {
            case "both", "lowKashida", "mediumKashida", "highKashida" -> true;
            default -> false;
        };
    }

    // 占比只用于选择断点，不缩放字形或改变字距。
    public float kashidaFit() {
        return switch (align) {
            case "mediumKashida" -> .9f;
            case "highKashida" -> .8f;
            default -> 1;
        };
    }

    // Word 的 autoSpaceDN/DE 将 CJK 兼容单位和方块文字视为东亚文字。
    // 这只决定相邻间距，不改变字形宽度或断行类别。中点、长音符及带圈字符仍按原规则排版。
    private static boolean autoSpaceEastAsian(int cp) {
        if (cp >= 0x3300 && cp <= 0x33ff) return true;
        // 独立排字的假名浊音、半浊音继承东亚类别。合成字形只按基字计一次。
        int type = Character.getType(cp);
        if (type == Character.NON_SPACING_MARK) return EastAsianCharacters.ideograph(cp);
        if (type != Character.OTHER_LETTER) return false;
        return switch (Character.UnicodeScript.of(cp)) {
            case HAN -> Character.isIdeographic(cp);
            case HIRAGANA, KATAKANA, HANGUL -> true;
            default -> false;
        };
    }

    public boolean spaceBetween(int left, int right) {
        if (left < 0 || right < 0 || !autoDigit && !autoLatin) return false;
        boolean east = autoSpaceEastAsian(left);
        if (east == autoSpaceEastAsian(right)) return false;
        int other = east ? right : left;
        return autoDigit && other >= '0' && other <= '9'
                || autoLatin && (other < 0xff21 || other > 0xff5a)
                // Ⅰ、Ⅱ 等罗马数字属于拉丁文字系统，但不在汉字旁额外留白。
                && Character.getType(other) != Character.LETTER_NUMBER
                && Character.UnicodeScript.of(other) == Character.UnicodeScript.LATIN;
    }

    // 样式分隔符前的段落确定起点、缩进和对齐，最后一个可见段落标记决定行距和段后距。
    public ParagraphStyle joined(ParagraphStyle end) {
        return this == end ? this : joined(end, end.after);
    }

    public ParagraphStyle withoutAfter() {
        return after == 0 ? this : joined(this, 0);
    }

    private ParagraphStyle joined(ParagraphStyle end, float after) {
        return new ParagraphStyle(align, runAlignment, spaceForUnderline, before, after, end.requestedAfter, left, right,
                firstIndent, glyphIndent, end.line, end.rule, heading != 0 ? heading : end.heading,
                pageBefore, splitPageMark, end.keepNext, keepLines, widowControl, shading, tabs, defaultTab,
                grid, autoLatin, autoDigit, punctuation, contextual, addSpacing, styleId, frame, cellFrame,
                borders, rtl, lineNumbers);
    }

    public float first(float boldAdvance) {
        return glyphIndent ? indentPoints(firstIndent * (1 + boldAdvance)) : firstIndent;
    }
    public float first() { return first(0); }
    public boolean floatingFrame() { return frame != null; }
    public boolean pageFrame() { return frame != null && frame.page(); }
    // Word 图文框的段落边线另向两侧各外扩 6 个 300 dpi 设备点。
    public float frameInset() { return pageFrame() && !borders.equals(ParagraphBorders.NONE) ? 1.44f : 0; }
    public float frameLeft() { return left + Math.min(0, first()); }

    // 单独的左侧竖线与底纹之间留白。同框段间的底色也应从相同位置开始。
    public float shadingLeft() {
        boolean leftOnly = borders.right().extent() == 0 && borders.top().extent() == 0
                && borders.bottom().extent() == 0;
        return frameLeft() - frameInset() - (leftOnly ? 0 : borders.left().space());
    }

    public boolean alignsEndSpaces() {
        return !rtl && punctuation.wrapSpaces() && (align.equals("center") || align.equals("right") || align.equals("end"));
    }

    public float fixedOrigin(float height) {
        // 固定行距通常只留 1/5 给降部。spaceForUL 使行内对齐点也在固定行框中移动。
        if (spaceForUnderline) {
            if (runAlignment == RunAlignment.TOP) return height * .2f;
            if (runAlignment == RunAlignment.CENTER) return height * .5f;
        }
        return height * .8f;
    }
    public Tab nextTab(float cursor, boolean numbering) {
        return nextTab(tabs, defaultTab, cursor, numbering);
    }

    public static Tab nextTab(Iterable<Tab> tabs, float defaultTab, float cursor, boolean numbering) {
        Tab hanging = null;
        for (var tab : tabs) {
            if (tab.bar()) continue;
            // 编号恰好填满悬挂缩进时，后缀制表符不再跳到下一站。普通 Tab 仍须前进。
            // 普通 Tab 用游标所在的 twip 与站点比较。差距不足一整 twip 时仍可能在前一格。
            if (numbering ? tab.position() < cursor
                    : Math.round(tab.position() * 20) <= Math.round(cursor * 20)) continue;
            if (!numbering || tab.numbering()) return tab;
            hanging = tab;
        }
        // 可用站点已在上面处理。默认间距为零时留在原地，不再向前找网格。
        if (defaultTab == 0) return new Tab(cursor, "", "", true);
        // 带缩进的连续 Tab 会经过减、加两次运算，游标可能只比上一站少几个浮点单位。
        float position = ((float) Math.floor((cursor + .001f) / defaultTab) + 1) * defaultTab;
        // 旧版 doNotUseIndentAsNumberingTabStop 让显式站点优先。没有可用站点时，
        // Word 在悬挂位置和下一个默认制表位中取靠前者。
        if (hanging != null && hanging.position() < position) return hanging;
        return new Tab(position, "", "", true);
    }
    public float lineHeight(float natural) {
        if (rule.equals("exact")) return nearestLayoutUnit(line);
        float single = snap(natural);
        if (rule.equals("atLeast")) return Math.max(single, line);
        // 多倍行距以一格为单位。大号文字已占数格时，不能再把占用格数乘以倍数。
        if (grid <= 0) return single * line;
        // 自动行距以行的 1/240 表示。还原分子，避免浮点近似使整格多丢一个单位。
        double multiple = Math.rint(line * 240.0) / 240;
        return Math.max(single, gridHeight(grid * multiple));
    }
    public float snap(float value) {
        // 网格已按 1/4096 磅截取。以 15.6 磅为例，12 磅细明体比一格高约 0.0095 磅，仍须占两格。
        return grid > 0 ? Math.max(1, (float) Math.ceil(value / grid)) * grid : value;
    }

    public record ParagraphBorders(Border top, Border right, Border bottom, Border left, Border between) {
        // Word 用四条外边判定是否同框，段间线可以只在其中一段声明。
        public boolean sameFrame(ParagraphBorders other) {
            return top.equals(other.top) && right.equals(other.right) && bottom.equals(other.bottom)
                    && left.equals(other.left) && (between.equals(other.between)
                    || !equals(NONE) && !other.equals(NONE));
        }

        public static final ParagraphBorders NONE = new ParagraphBorders(Border.NONE, Border.NONE, Border.NONE,
                Border.NONE, Border.NONE);
    }

    // 文档可以按语言替换行首、行尾的禁排字符。空字符串表示该侧不禁排。
    public record LineLimits(String before, String after) {
        public static final String OPEN = "（《〈【〔［｛「『“‘([{";
        public static final String CLOSE = "，。！？：；、）》〉】〕］｝」』”’…,.!?:;%)]}％";
        public static final LineLimits EMPTY = new LineLimits("", "");

        // Word 对自定义禁排表在原顺序上查找首个不小于目标的字符。重排或线性搜索都会改变非升序文档的断行。
        private static boolean contains(String set, int cp) {
            if (Character.isSupplementaryCodePoint(cp)) return set.indexOf(cp) >= 0;
            int low = 0, high = set.length();
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (set.charAt(mid) < cp) low = mid + 1;
                else high = mid;
            }
            return low < set.length() && set.charAt(low) == cp;
        }

        public boolean noStart(int cp) { return contains(before, cp); }
        public boolean noEnd(int cp) { return contains(after, cp); }
    }

    public enum BottomHyphen { ALLOW, MOVE_LINE, MOVE_WORD }
    public record Hyphenation(float zone, int limit, boolean capitals) {}

    public enum CharacterSpacingControl {
        DO_NOT_COMPRESS, COMPRESS_PUNCTUATION, COMPRESS_PUNCTUATION_AND_JAPANESE_KANA
    }

    public record Punctuation(CharacterSpacingControl spacing, PunctuationPairs language, boolean overflowPunct, boolean eastAsianLayout,
                              boolean allowHanging, boolean kinsoku,
                              int compatibility, boolean forbidInitialStops, boolean breakWords, boolean koreanParagraph,
                              boolean strictJapanese,
                              boolean topLine, boolean balanceSpaces, boolean distributeByWord,
                              boolean underlineTrailing, boolean alternateKinsoku, Map<PunctuationPairs, LineLimits> limits,
                              Hyphenation hyphenation, BottomHyphen bottomHyphen) {
        public static final Punctuation DEFAULT = new Punctuation(CharacterSpacingControl.DO_NOT_COMPRESS,
                PunctuationPairs.OTHER, false, false, false, true, 15, true,
                false, false, false, false, false, false, true, false, Map.of(), null, BottomHyphen.ALLOW);

        public boolean compress() { return spacing != CharacterSpacingControl.DO_NOT_COMPRESS; }

        public boolean compressKana() { return spacing == CharacterSpacingControl.COMPRESS_PUNCTUATION_AND_JAPANESE_KANA; }

        public boolean modern() { return compatibility >= 15; }

        // 固定框可按原稿许可收紧标点留白，实际悬挂还须服从容器的限制。
        public boolean hang() { return overflowPunct && allowHanging; }

        public boolean chinese() {
            return language == PunctuationPairs.SIMPLIFIED || language == PunctuationPairs.TRADITIONAL;
        }

        // 韩文的 wordWrap 开关控制按词或音节换行，不能由此推断尾空格占据对齐宽度。
        public boolean wrapSpaces() {
            return breakWords && language != PunctuationPairs.KOREAN;
        }

        // 表格内仅东亚版式下的按字符断行会把尾空格计入列宽，并允许它们独自换行。
        public boolean wrapCellSpaces() {
            return eastAsianLayout && wrapSpaces();
        }

        public boolean squeezeWideSpace() {
            return modern() && compress() && !balanceSpaces && squeezeStops();
        }

        public boolean squeezeStops() {
            return chinese() || language == PunctuationPairs.JAPANESE;
        }
    }

    // 同一行中不同字号和行内图共用的对齐点，与段落水平方向、单元格垂直方向无关。
    public enum RunAlignment { BASELINE, CENTER, TOP, BOTTOM }

    // 同格相邻段按有效框属性决定能否合并段距，不参与整表或单段定位。
    // 页级定位会合并 auto 和 around 的侧排规则，格内仍要区分两者并保留 none 的环绕距离。
    public record CellFrame(Axis x, Axis y, float width, float height, String wrap,
                            float horizontalSpace, float verticalSpace, boolean suppressOverlap) {}

    // 同一图文框可以由相邻多段组成。正文和页眉页脚各自在自己的块序列内分组。
    public record ParagraphFrame(Axis x, Axis y, float width, float height, boolean exact, Wrap wrap) {
        public boolean page() { return !x.relative().equals("column"); }
        public boolean followsText() { return y.relative().equals("text"); }
        public float left(Paper paper, float extent) { return left(paper, extent, true); }
        public float left(Paper paper, float extent, boolean odd) {
            var axis = x;
            if (!odd && (x.align().equals("inside") || x.align().equals("outside"))) {
                axis = new Axis(x.relative(), x.align().equals("inside") ? "right" : "left", 0);
            }
            return axis.position(extent, paper.width(), paper.left(), paper.right(), paper.left());
        }
        public float top(Paper paper, float extent, float origin, boolean odd) {
            if (followsText()) return origin + y.offset();
            var axis = y;
            if (y.align().equals("inside") || y.align().equals("outside")) {
                boolean above = y.align().equals("inside") == odd;
                // 相对纸张的内外侧取页眉或页脚距离的一半。相对页边距则使用版心的上下沿。
                if (y.relative().equals("page")) return above ? paper.header() / 2
                        : Math.max(0, paper.height() - paper.footer() / 2 - extent);
                axis = new Axis(y.relative(), above ? "top" : "bottom", 0);
            }
            return Math.max(0, axis.position(extent, paper.height(), paper.top(), paper.bottom(), 0));
        }
        public boolean fullLine() { return wrap != null && !wrap.allowsBeside(); }
        public int end(List<Block> blocks, int index) {
            int i = index + 1;
            while (i < blocks.size() && equals(blocks.get(i).positionedFrame())) {
                var next = blocks.get(i);
                if (next instanceof Paragraph p ? p.style().pageBefore() : ((Table) next).pageBefore(0)) break;
                i++;
            }
            return i;
        }
    }

    public record Tab(float position, String align, String leader, boolean numbering) {
        // 小数点或数字后的第一个非千分位字符成为对齐点。
        public static boolean decimalPoint(int cp, boolean digits) {
            return cp == '.' || digits && cp != ',' && !digit(cp);
        }
        public static boolean digit(int cp) { return cp >= '0' && cp <= '9'; }
        public boolean bar() { return "bar".equals(align); }
        public boolean right() { return "right".equals(align) || "end".equals(align); }

        public boolean aligned() { return right() || align.equals("center") || align.equals("decimal"); }

        // 显式站点可以进入正的右缩进。兼容模式 15 下，超过栏宽的站点重新受段落右边界约束。
        public float textLimit(ParagraphStyle style, float width) {
            float edge = width - style.right();
            if (align.isEmpty() || position < edge - .001f) return edge;
            if (!style.punctuation().modern()) return Float.POSITIVE_INFINITY;
            return position <= width + .001f ? width : edge;
        }
    }

    public record CharGrid(float extra, float pitch, boolean balanceSpaces, boolean fixedHangul) {
        public static final CharGrid NONE = new CharGrid(0, 0, false, false);
    }
}

package com.sparrow.sensitivefilter.core.rule;

import com.sparrow.sensitivefilter.core.SensitiveMatch;
import com.sparrow.sensitivefilter.core.SensitiveRule;
import com.sparrow.sensitivefilter.core.SensitiveSuspectReporter;
import com.sparrow.sensitivefilter.core.SensitiveType;
import com.sparrow.sensitivefilter.core.internal.NormalizedText;
import com.sparrow.sensitivefilter.core.internal.QuotedText;
import com.sparrow.sensitivefilter.core.internal.Separators;
import com.sparrow.sensitivefilter.core.internal.TextNormalizer;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import com.sparrow.sensitivefilter.core.wordbank.WordBankLoader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 邻近（上下文）判定：提示词 + 邻近值。
 *
 * <p>这是"敏感信息出现时机、形式都不可预测"这个场景的主力：
 * {@code 密码：123456} 里的 {@code 123456} 本身毫无特征，只有<b>提示词 + 邻近关系</b>能定位它。
 *
 * <p>取值规则刻意保守：
 * <ul>
 *   <li>同行取值必须紧跟<b>分隔符</b>（{@code ： : = = →}），否则 {@code 密码错误次数} 这种普通文案
 *       会被当成"提示词 + 值"；</li>
 *   <li>跨行取值只认"提示词所在行的下一非空行"，最多向后看 2 行、单行 ≤ 200 字符 ——
 *       否则一句"密码"会把后面几十行日志全部屏蔽。</li>
 * </ul>
 *
 * <p>提示词在、值定位不到时，记为<b>疑似项</b>（不脱敏、不放行沉默），交由导出链路决定要不要人工复核。
 */
public final class ContextRule implements SensitiveRule, SensitiveSuspectReporter {

    /** 规则 ID。 */
    public static final String ID = "context-hint";

    /** 跨行取值时最多向后看的行数。 */
    private static final int MAX_LOOKAHEAD_LINES = 2;

    /** 跨行取值的最大行长。 */
    private static final int MAX_VALUE_LINE_LENGTH = 200;

    /** 值的终止字符。 */
    private static final String VALUE_TERMINATORS = " \t,;，；、。";

    /**
     * 长度上限索引：键空间与 {@link FieldNameMatcher} 一致（normalizeFieldName）。
     *
     * <p>不能直接查 {@link WordBank#valueLimits()}：词库侧存的是 normalizeForCompare（保留
     * {@code - _ .} 与空格），提示词查找用 normalizeFieldName（删除它们）—— 直接查原 map 时，
     * 含分隔符的提示词会静默取不到上限，{@code set-cookie: abcdef} 配了上限 3 仍被整段脱敏。
     */
    private final Map<String, Integer> valueLimits;
    /** 紧邻提示词的长度上限索引，键空间同上。 */
    private final Map<String, Integer> adjacentValueLimits;
    private final List<Hint> hints = new ArrayList<>();
    private final List<Hint> adjacentHints = new ArrayList<>();
    private final Map<String, SensitiveType> contextHintTypes = new LinkedHashMap<>();
    private final FieldNameMatcher fieldMatcher;

    public ContextRule(WordBank wordBank) {
        this.fieldMatcher = new FieldNameMatcher(wordBank);
        this.valueLimits = normalizedLimits(wordBank.valueLimits());
        this.adjacentValueLimits = normalizedLimits(wordBank.adjacentValueLimits());
        for (Map.Entry<SensitiveType, Set<String>> entry : wordBank.contextHints().entrySet()) {
            // 人名提示词由 PersonNameRule 按"只取 2~4 个汉字"的专用取值口径处理；
            // 这里若也收进来，通用 readValue 会把反引号/转义换行/后续文案一起吞掉。
            if (entry.getKey() == SensitiveType.PERSON_NAME) {
                continue;
            }
            for (String hint : entry.getValue()) {
                if (!hint.isEmpty()) {
                    int maxLength = valueLimits.getOrDefault(
                            TextNormalizer.normalizeFieldName(hint), Integer.MAX_VALUE);
                    hints.add(new Hint(entry.getKey(), hint, hintPattern(hint), maxLength));
                    contextHintTypes.putIfAbsent(hint, entry.getKey());
                }
            }
        }
        for (Map.Entry<SensitiveType, Set<String>> entry : wordBank.adjacentHints().entrySet()) {
            if (entry.getKey() == SensitiveType.PERSON_NAME) {
                continue;
            }
            for (String hint : entry.getValue()) {
                if (!hint.isEmpty()) {
                    int maxLength = adjacentValueLimits.getOrDefault(
                            TextNormalizer.normalizeFieldName(hint), WordBankLoader.DEFAULT_ADJACENT_MAX_LENGTH);
                    adjacentHints.add(new Hint(entry.getKey(), hint, hintPattern(hint), maxLength));
                }
            }
        }
    }

    /**
     * 把词库的长度上限索引重建成 normalizeFieldName 键空间。
     *
     * <p>同一个键在两种归一化下可能重合（{@code set-cookie} 与 {@code setCookie}），
     * 重合时取更严格的上限：上限放宽会多脱敏，宁严勿松。
     *
     * @param source 词库原始上限索引
     * @return 按 normalizeFieldName 建键的上限索引
     */
    private static Map<String, Integer> normalizedLimits(Map<String, Integer> source) {
        if (source.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> limits = new LinkedHashMap<>();
        source.forEach((name, limit) ->
                limits.merge(TextNormalizer.normalizeFieldName(name), limit, Math::min));
        return Map.copyOf(limits);
    }

    private static Pattern hintPattern(String hint) {
        return Pattern.compile(Pattern.quote(hint), Pattern.CASE_INSENSITIVE);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public SensitiveType type() {
        return SensitiveType.CUSTOM;
    }

    @Override
    public List<SensitiveMatch> detect(String content) {
        return detectWithSuspects(content).matches();
    }

    @Override
    public List<String> reportSuspects(String content) {
        return detectWithSuspects(content).suspects();
    }

    /**
     * 一次扫描同时产出命中与疑似项。
     *
     * <p>命中与疑似本来就是同一次逐行扫描的两个产物，分成两遍会让过滤热路径多扫一遍全文
     * （实测约占邻近规则耗时的 28%）—— 而疑似项通常为空。
     *
     * @param content 待检测文本
     * @return 命中与疑似项
     */
    public ScanResult detectWithSuspects(String content) {
        List<SensitiveMatch> matches = new ArrayList<>();
        List<String> suspects = new ArrayList<>();
        if (content == null || content.isEmpty() || (hints.isEmpty() && adjacentHints.isEmpty())) {
            return new ScanResult(matches, suspects);
        }
        for (Line line : lines(content)) {
            scanLine(content, line.start(), line.end(), matches, suspects);
        }
        return new ScanResult(matches, suspects);
    }

    /**
     * 一次邻近扫描的结果。
     *
     * @param matches  命中区间
     * @param suspects 定位不到值的提示词类型（不含原文）
     */
    public record ScanResult(List<SensitiveMatch> matches, List<String> suspects) {
    }

    /**
     * 扫描一行。
     *
     * @param content  全文
     * @param start    行起始下标
     * @param end      行结束下标（不含换行符）
     * @param matches  命中收集器
     * @param suspects 疑似收集器
     */
    private void scanLine(String content, int start, int end, List<SensitiveMatch> matches,
                          List<String> suspects) {
        String rawLine = content.substring(start, end);
        NormalizedText normalized = TextNormalizer.normalizeValue(rawLine);
        if (normalized.text().isEmpty()) {
            return;
        }
        for (Hint hint : hints) {
            Matcher matcher = hint.pattern().matcher(normalized.text());
            while (matcher.find()) {
                int hintEnd = start + normalized.originalEnd(matcher.end() - 1);
                handleHint(content, start, end, hint, hintEnd, matches, suspects);
            }
        }
        scanAdjacentHints(content, start, end, normalized, matches);
        // 行内没有引号就不可能有引号片段：省掉每行一次 ArrayList 分配与整行扫描。
        if (rawLine.indexOf('"') >= 0 || rawLine.indexOf('\'') >= 0) {
            scanQuotedSegments(content, start, end, matches);
        }
    }

    /**
     * 紧邻形态：提示词与值之间没有分隔符，支持三种默认写法：
     * {@code 密码abc}、{@code 密码 abc}、{@code 密码是abc / 密码为abc}。
     *
     * <p>只对使用方在示例里显式声明的紧邻提示词生效（中文词条由加载器自动补齐），
     * 不是把普通文案里的“密码 + 任意词”都当值 —— 那会把 {@code 密码错误次数} 整段脱敏。
     * 取值要求：
     * <ul>
     *   <li>值必须在提示词/空白/“是/为”之后；</li>
     *   <li>值只收英文/数字与 {@code _ . @ + - % /}，遇到汉字、空白、标点即停止；</li>
     *   <li>长度不超过该提示词的 max-value-length（默认 64）。</li>
     * </ul>
     *
     * @param content    全文
     * @param start      行起点
     * @param end        行终点（不含换行）
     * @param normalized 归一化后的整行
     * @param matches    命中收集器
     */
    private void scanAdjacentHints(String content, int start, int end, NormalizedText normalized,
                                   List<SensitiveMatch> matches) {
        for (Hint hint : adjacentHints) {
            Matcher matcher = hint.pattern().matcher(normalized.text());
            while (matcher.find()) {
                int hintEnd = start + normalized.originalEnd(matcher.end() - 1);
                int valueStart = relaxedValueStart(content, hintEnd, end);
                if (valueStart < 0) {
                    continue;
                }
                int valueEnd = valueStart;
                while (valueEnd < end && isAdjacentValueChar(content.charAt(valueEnd))) {
                    valueEnd++;
                }
                int length = valueEnd - valueStart;
                if (length > 0 && length <= hint.maxLength()) {
                    matches.add(new SensitiveMatch(valueStart, valueEnd, hint.type(), ID));
                }
            }
        }
    }

    /**
     * 紧邻形态允许的三种写法：直接紧贴、隔空白、隔“是/为”。
     *
     * <p>只在显式登记为紧邻的提示词上生效，并且值仍必须是英文/数字 token；
     * 所以 {@code 密码错误次数} 这种“提示词 + 中文文案”不会被当成值。
     *
     * @param content  全文
     * @param hintEnd  提示词结束下标
     * @param lineEnd  行结束下标
     * @return 值起点；没有合法值返回 -1
     */
    private static int relaxedValueStart(String content, int hintEnd, int lineEnd) {
        int cursor = hintEnd;
        while (cursor < lineEnd && isRelaxedSpace(content.charAt(cursor))) {
            cursor++;
        }
        if (cursor < lineEnd && (content.charAt(cursor) == '是' || content.charAt(cursor) == '为')) {
            cursor++;
            while (cursor < lineEnd && isRelaxedSpace(content.charAt(cursor))) {
                cursor++;
            }
        }
        if (cursor >= lineEnd || !isAdjacentValueStart(content.charAt(cursor))) {
            return -1;
        }
        return cursor;
    }

    private static boolean isRelaxedSpace(char c) {
        return c == ' ' || c == '\t' || c == '\u00A0' || c == '\u3000';
    }

    /** 紧邻值的首字符必须是英文/数字或常见口令符号；分隔符、空白、汉字都不算。 */
    private static boolean isAdjacentValueStart(char c) {
        return Character.isLetterOrDigit(c) || "_@+-.%/".indexOf(c) >= 0;
    }

    /** 紧邻值的后续字符：不含汉字、空白、冒号/等号与常见分隔标点，避免吞掉下一个字段。 */
    private static boolean isAdjacentValueChar(char c) {
        if (Character.isWhitespace(c)) {
            return false;
        }
        if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
            return false;
        }
        return "，。；、,;:：=＝→{}[]\"'<>()?&".indexOf(c) < 0;
    }

    /**
     * 「引号里的敏感词 + 下一个引号片段是值」这一形态。
     *
     * <p>典型场景是 HTML 属性：{@code <input type="password" value="abc123">}。
     * 敏感词出现在<b>属性值</b>里而不是键名里，键值规则看不见它。
     *
     * <p>取值条件刻意收紧：
     * <ul>
     *   <li>引号片段内容必须<b>恰好等于</b>某个敏感字段名或提示词 ——
     *       {@code msg="the password is wrong"} 这种整句不算；</li>
     *   <li>下一个片段必须紧跟在 {@code :} / {@code =}（含全角 {@code ：} / {@code ＝}）之后 ——
     *       {@code {"password":{"k":"v"}}} 里下一个片段是对象的键，不是值，不取。</li>
     * </ul>
     *
     * @param content 全文
     * @param start   行起始
     * @param end     行结束
     * @param matches 命中收集器
     */
    private void scanQuotedSegments(String content, int start, int end, List<SensitiveMatch> matches) {
        String line = content.substring(start, end);
        List<QuotedText.Segment> segments = QuotedText.segments(line);
        for (int i = 0; i + 1 < segments.size(); i++) {
            QuotedText.Segment current = segments.get(i);
            SensitiveType type = resolveHintType(current.content(line));
            if (type == null) {
                continue;
            }
            QuotedText.Segment next = segments.get(i + 1);
            // 下一个片段必须由分隔符引出，否则它更可能是另一个键而不是值。
            // 全角写法必须与半角并列：分隔符在原文上判定，归一化管不到它。
            int before = next.quoteIndex() - 1;
            if (before < 0) {
                continue;
            }
            char separator = line.charAt(before);
            if (separator != ':' && separator != '=' && separator != '：' && separator != '＝') {
                continue;
            }
            if (next.isEmpty()) {
                // 空引号没有值：构造零长区间会抛"命中区间非法"，那是程序 bug 不是命中
                continue;
            }
            // 下一个片段自己就是敏感词：它是又一个键/属性名，不是值。
            // <input value="password" placeholder="Password"> 里 placeholder 的内容会被当成密码脱掉，
            // 而它与真正的值（<input type="password" value="abc">）在结构上完全同形 —— 只能靠内容区分。
            if (resolveHintType(next.content(line)) != null) {
                continue;
            }
            matches.add(new SensitiveMatch(start + next.contentStart(), start + next.contentEnd(), type, ID));
        }
    }

    /**
     * 把一个片段内容解析成敏感类型：先是敏感字段名，再是上下文提示词。
     *
     * @param content 片段内容
     * @return 类型；不是敏感词返回 {@code null}
     */
    private SensitiveType resolveHintType(String content) {
        if (content == null || content.isEmpty()) {
            return null;
        }
        SensitiveType byField = fieldMatcher.match(content);
        if (byField != null) {
            return byField;
        }
        return contextHintTypes.get(TextNormalizer.normalizeForCompare(content));
    }

    /**
     * 处理一处提示词：找值，找不到就记疑似。
     *
     * @param content  全文
     * @param lineStart 行起始
     * @param lineEnd   行结束
     * @param hint      提示词
     * @param hintEnd   提示词在原文中的结束下标
     * @param matches   命中收集器
     * @param suspects  疑似收集器
     */
    private void handleHint(String content, int lineStart, int lineEnd, Hint hint, int hintEnd,
                            List<SensitiveMatch> matches, List<String> suspects) {
        int cursor = skipSpaces(content, hintEnd, lineEnd);
        if (cursor < lineEnd && Separators.isValueSeparator(content.charAt(cursor))) {
            cursor = skipSpaces(content, cursor + 1, lineEnd);
            int[] span = readValue(content, cursor, lineEnd);
            if (span != null) {
                // 超长值不截断脱敏：截断会把后半段明文留在日志里，按“没取到有效值”处理并记疑似
                if (span[1] - span[0] <= hint.maxLength()) {
                    add(matches, span, hint.type());
                } else {
                    addSuspect(suspects, hint.type());
                }
                return;
            }
            // 明确写了空引号值（密码：""）：值是空，不是"没值"。
            // 落到跨行判定会把下一行整行脱敏（密码：""\n用户登录成功 → 用户名没了）。
            if (isEmptyQuotedValue(content, cursor, lineEnd)) {
                return;
            }
            // 有分隔符但没值：可能是"密码：" 单独一行，落到跨行判定
        } else if (cursor < lineEnd) {
            // 提示词后面紧跟普通文字（如"密码错误"）：不是"提示词 + 值"，直接跳过
            return;
        }

        // 跨行取值
        int[] span = readNextLineValue(content, lineEnd);
        if (span != null) {
            if (span[1] - span[0] <= hint.maxLength()) {
                add(matches, span, hint.type());
            } else {
                addSuspect(suspects, hint.type());
            }
            return;
        }
        addSuspect(suspects, hint.type());
    }

    private static void addSuspect(List<String> suspects, SensitiveType type) {
        if (!suspects.contains(type.name())) {
            suspects.add(type.name());
        }
    }

    /**
     * 分隔符后是否是一个完整但内容为空的引号片段（{@code 密码：""}）。
     *
     * @param content 全文
     * @param start   分隔符后的起点（已跳过空白）
     * @param limit   行结束下标
     * @return 是否为空引号值
     */
    private static boolean isEmptyQuotedValue(String content, int start, int limit) {
        if (start >= limit) {
            return false;
        }
        char first = content.charAt(start);
        if (first != '"' && first != '\'') {
            return false;
        }
        QuotedText.Segment segment = QuotedText.segmentAt(content, start, limit);
        return segment != null && segment.isEmpty();
    }

    /**
     * 读取下一非空行作为值。
     *
     * @param content  全文
     * @param lineEnd  当前行结束下标
     * @return 值区间；取不到返回 {@code null}
     */
    private int[] readNextLineValue(String content, int lineEnd) {
        int position = nextLineStart(content, lineEnd);
        int lookedAhead = 0;
        while (position < content.length() && lookedAhead < MAX_LOOKAHEAD_LINES) {
            int lineStop = content.indexOf('\n', position);
            lineStop = lineStop < 0 ? content.length() : lineStop;
            String candidate = content.substring(position, lineStop);
            String trimmed = candidate.trim();
            if (!trimmed.isEmpty()) {
                if (trimmed.length() > MAX_VALUE_LINE_LENGTH || containsHint(trimmed) || looksLikeField(trimmed)) {
                    return null;
                }
                int start = position + candidate.indexOf(trimmed);
                return new int[]{start, start + trimmed.length()};
            }
            position = lineStop + 1;
            lookedAhead++;
        }
        return null;
    }

    /**
     * 当前行终止符之后的位置。
     *
     * <p>不能从 {@code lineEnd} 直接开始：那是行尾回车/换行符（CR/LF）的位置，
     * 第一轮会读到当前行的终止符并把 {@code lookedAhead} 加一，于是“向后看 2 行”实际只覆盖 1 行。
     *
     * @param content 全文
     * @param lineEnd 当前行结束下标（不含换行符）
     * @return 下一行起始下标
     */
    private static int nextLineStart(String content, int lineEnd) {
        int position = lineEnd;
        if (position < content.length() && content.charAt(position) == '\r') {
            position++;
        }
        if (position < content.length() && content.charAt(position) == '\n') {
            position++;
        }
        return position;
    }

    /**
     * 候选行是否本身像"另一个字段"。
     *
     * <p>形如 {@code 用户名：admin} 的行是又一条字段，不是上一条提示词的值。
     * 把它当成值会把整行脱敏，等于日志没法看。
     *
     * @param candidate 候选行
     * @return 是否像字段
     */
    private boolean looksLikeField(String candidate) {
        for (int i = 0; i < candidate.length(); i++) {
            if (Separators.isNextKeySeparator(candidate.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 候选值里是否含另一个提示词：是的话它更可能是又一句提示，而不是值。
     *
     * @param candidate 候选值
     * @return 是否含提示词
     */
    private boolean containsHint(String candidate) {
        String normalized = TextNormalizer.normalizeForCompare(candidate);
        for (Hint hint : hints) {
            if (normalized.contains(hint.normalized())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 读取一个值 token。
     *
     * @param content  全文
     * @param start    起点
     * @param limit    行结束下标
     * @return 值区间；没有值返回 {@code null}
     */
    private int[] readValue(String content, int start, int limit) {
        if (start >= limit) {
            return null;
        }
        char first = content.charAt(start);
        if (first == '"' || first == '\'') {
            // 与引号片段形态共用同一份转义口径：\" 不能提前闭合，否则值只脱敏一半
            QuotedText.Segment segment = QuotedText.segmentAt(content, start, limit);
            if (segment == null || segment.isEmpty()) {
                return null;
            }
            return new int[]{segment.contentStart(), segment.contentEnd()};
        }
        int end = start;
        while (end < limit && VALUE_TERMINATORS.indexOf(content.charAt(end)) < 0) {
            end++;
        }
        return end > start ? new int[]{start, end} : null;
    }

    private static int skipSpaces(String content, int from, int limit) {
        int cursor = from;
        while (cursor < limit && isSpaceChar(content.charAt(cursor))) {
            cursor++;
        }
        return cursor;
    }

    /**
     * 与空格等价的字符：制表符、回车，以及所有 {@code Zs}/{@code Zl}/{@code Zp} 字符。
     *
     * <p>按类别判定而不是列码点：日志里粘一个 {@code U+2000} 或 {@code U+2028} 肉眼完全看不出来，
     * 白名单永远比实际可选字符少一个。
     *
     * @param c 字符
     * @return 是否视为空白
     */
    private static boolean isSpaceChar(char c) {
        return c == ' ' || c == '\t' || c == '\r' || TextNormalizer.isSpaceLike(c);
    }

    private static void add(List<SensitiveMatch> matches, int[] span, SensitiveType type) {
        matches.add(new SensitiveMatch(span[0], span[1], type, ID));
    }

    /**
     * 把全文切成行，保留每行的起止下标。
     *
     * <p>行尾的 {@code \r} 必须切掉：Windows 日志是 {@code \r\n}，留着它会让"值"被读成那个回车，
     * 症状是脱敏后原文变成 {@code 密码：[REDACTED]\n123456} —— 密码还在，看着却已经处理过了。
     *
     * @param content 全文
     * @return 每行一个区间
     */
    private static List<Line> lines(String content) {
        List<Line> result = new ArrayList<>();
        int start = 0;
        while (start <= content.length()) {
            int stop = content.indexOf('\n', start);
            if (stop < 0) {
                result.add(new Line(start, trimCarriageReturn(content, start, content.length())));
                break;
            }
            result.add(new Line(start, trimCarriageReturn(content, start, stop)));
            start = stop + 1;
        }
        return result;
    }

    private static int trimCarriageReturn(String content, int start, int end) {
        return end > start && content.charAt(end - 1) == '\r' ? end - 1 : end;
    }

    /**
     * 一行在原文中的区间。
     *
     * @param start 起始下标
     * @param end   结束下标（不含换行符）
     */
    private record Line(int start, int end) {
    }

    /**
     * 提示词。
     *
     * @param type       敏感类型
     * @param normalized 规范化后的提示词
     * @param pattern    匹配用的正则（大小写不敏感）
     * @param maxLength  取值的最大长度
     */
    private record Hint(SensitiveType type, String normalized, Pattern pattern, int maxLength) {
    }

    /**
     * 供自检使用：当前生效的提示词清单。
     *
     * @return 提示词集合
     */
    Set<String> activeHints() {
        Set<String> result = new LinkedHashSet<>();
        hints.forEach(hint -> result.add(hint.normalized()));
        return result;
    }
}

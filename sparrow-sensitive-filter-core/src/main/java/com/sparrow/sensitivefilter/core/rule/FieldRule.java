package com.sparrow.sensitivefilter.core.rule;

import com.sparrow.sensitivefilter.core.SensitiveMatch;
import com.sparrow.sensitivefilter.core.SensitiveRule;
import com.sparrow.sensitivefilter.core.SensitiveType;
import com.sparrow.sensitivefilter.core.internal.Separators;
import com.sparrow.sensitivefilter.core.internal.TextNormalizer;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 敏感字段 / 键值对检测规则。
 *
 * <p>同时覆盖普通文本键值对与 JSON 里的 {@code "key":"value"} —— 两者的结构是一样的，
 * 用一套规则处理，避免"文本路径命中、JSON 路径漏判"这种分裂。
 *
 * <p>两处细节是踩过坑才定下来的：
 * <ul>
 *   <li>无引号的值<b>不跨空白、不含大括号、不含 ? 与 &amp;</b>：早期版本用宽松正则，
 *       {@code {"db":{"secret":"abc"}}} 会被 "db" 这个非敏感键整段吞掉，后面的 secret 根本轮不到；
 *       排除 {@code ?} 与 {@code &amp;} 则是为了让 {@code url=https://x?token=abc} 里的查询参数
 *       能被继续扫描 —— URL 里的 token 是最常见的泄漏点之一。</li>
 *   <li>键名允许含<b>不可见格式字符与空格类字符</b>：{@code pass\u200Bword=1}、
 *       {@code pass\u00A0word=1} 里插一个肉眼看不见的字符就能让整条规则失效；
 *       这些字符由归一化统一删除，所以键名匹配必须先把它们一起收进来。</li>
 * </ul>
 */
public final class FieldRule implements SensitiveRule {

    /** 规则 ID。 */
    public static final String ID = "field-name";

    /**
     * 不可见字符：与 {@link TextNormalizer#isInvisible(char)} 同一份定义。
     *
     * <p>这里再抄一份字符类，改一侧漏改另一侧，症状是"键名进了归一化才对得上，但正则压根没匹配上"。
     */
    private static final String INVISIBLE = TextNormalizer.INVISIBLE_CLASS;

    /** 与空格肉眼无异的字符：不算分隔符、也不该断开键名，交给归一化统一折叠掉。 */
    private static final String SPACE_LIKE = TextNormalizer.SPACE_LIKE_CLASS;

    /**
     * 键名字符类：字母 / 数字 / 下划线 / 连字符 / 点 / 不可见格式字符 / 两种空格类字符。
     *
     * <p>抽成常量是为了让“正则里的键类”和“回扫键起点时的 isKeyChar”保持同一口径 ——
     * 两处各写一份，改了正则漏改回扫，症状是“正则能匹配、扫描却从错位置开始”。
     */
    private static final String KEY_CHARS = "\\p{L}\\p{N}_\\-." + INVISIBLE + SPACE_LIKE;

    /**
     * 键值对。命名组 {@code sep} 记录分隔符位置，供“以分隔符为锚点”的扫描校验；
     * 不再直接用 {@code Matcher.find()} 逐起点重扫长无分隔符文本（那会退化为 O(n²)）。
     */
    private static final Pattern KEY_VALUE = Pattern.compile(
            // 键类里的空格类必须排除 ASCII 空格（&&[^\u0020]）：否则回扫键起点会连空格一起吞进去。
            "(?<key>[\"']?[" + KEY_CHARS + "&&[^\\u0020]]+[\"']?)\\s*"
                    // 分隔符必须同时接受全角写法（＝ 与 ：）：词库与文本两侧都按"全角转半角"归一化，
                    // 唯独分隔符在原文上判定，于是"密码＝123456"这类全角写法会整条漏杀。
                    // 单字符分隔符取自 Separators.VALUE_SEPARATORS（含 →）：三处各写一份时，
                    // 箭头只进了邻近规则与词库加载器，password→abc 于是整条明文残留。
                    + "(?<sep>=>|->|:=|=|:|：|＝|→|(?=\\s*\\[))"
                    // 分隔符后的空白最多跨 2 个换行（＝ 最多看下 2 行），与 ContextRule 的口径一致。
                    // 早期写成 \s*：它没有上限，password: 后面隔三行的一段普通文案也会被当成密码脱敏。
                    + "[ \\t]*(?:\\r?\\n[ \\t]*){0,2}"
                    // 引号值支持转义：{"password":"a\"b"} 若不认 \" ，值会在那个引号处截断，
                    // 结果是 "password":"[REDACTED]"b"} —— 密码脱了一半、JSON 结构还被脱坏了。
                    // 内层字符类与整个重复组都用「占有量词」：Java 正则的 (?:…)* 在长输入上会
                    // 按重复次数递归，一个 5K 字符的引号值就能把栈打爆（StackOverflowError）。
                    // 这里的分支互斥（字符类已排除 \ 与引号，\\. 一定以 \ 开头），不需要回溯，
                    // 改成占有量词不改变任何匹配结果，实测纯文本与大量转义都不再爆栈。
                    + "(?<value>\"(?:[^\"\\\\\\r\\n]++|\\\\.)*+\"|'(?:[^'\\\\\\r\\n]++|\\\\.)*+'"
                    + "|\\[[^\\]\\r\\n]*\\]"
                    // 标识符类值优先：以字母数字开头时，允许 = : / % 等敏感值常见字符，
                    // 否则 Cookie: sid=abc / password=a=b / credential=user:pass 只会脱敏前半段，
                    // 后半段明文留在日志里（比完全不脱敏更危险，因为看起来已经处理过）。
                    // 但仍在空白、中文、逗号分号、括号、? 与 & 处停止：
                    // - "password=secret后缀保留" 只脱敏 secret，不吞后缀文案；
                    // - "url=https://x?token=abc" 的查询参数还能被继续扫描。
                    // 标识符里允许不可见字符：否则 "abc\u200B123" 只会脱敏前三个字符。
                    + "|[A-Za-z0-9_.@+\\-" + INVISIBLE + "]"
                    + "[^\\s" + SPACE_LIKE + ",;，；、{}\\[\\]?&\\p{IsHan}]*"
                    + "|[^\\s" + SPACE_LIKE + ",;，；、{}\\[\\]?&]+)");

    /**
     * 认证头形如 {@code Authorization: Bearer <token>}：值是"方案 + 凭据"两段，只脱敏第一段会漏。
     *
     * <p>只允许同一行内的空白：早期写成 {@code ^\s+}（含换行）时，{@code Authorization: Bearer\nuser=jack}
     * 会把下一行的 {@code user=jack} 整个当成凭据脱掉 —— 下一个字段的键一起消失，日志结构被破坏。
     */
    private static final Pattern AUTH_CREDENTIAL = Pattern.compile("^[ \\t]+([^ \\t,;，；\\r\\n]+)");

    /** 常见的认证方案词。值本身就是方案词时，凭据在紧随其后的空白之后。 */
    private static final Set<String> AUTH_SCHEMES = Set.of("bearer", "basic", "negotiate", "digest");

    private static final String TRAILING_PUNCTUATION = ".,;:，。；\"'";

    /** 逐层反转义的最大层数：真实报文 1~2 层，16 层已远超需要，同时挡住病态输入。 */
    private static final int MAX_UNESCAPE_DEPTH = 16;

    private final FieldNameMatcher matcher;
    private final boolean parseJsonStringValues;

    public FieldRule(WordBank wordBank) {
        this.matcher = new FieldNameMatcher(wordBank);
        this.parseJsonStringValues = wordBank.parseJsonStringValues();
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public SensitiveType type() {
        // 具体类型由命中的词条决定，本方法只表示"这是一个自定义来源的规则"
        return SensitiveType.CUSTOM;
    }

    @Override
    public List<SensitiveMatch> detect(String content) {
        List<SensitiveMatch> matches = new ArrayList<>();
        if (content == null || content.isEmpty()) {
            return matches;
        }
        matches.addAll(detectText(content));
        if (parseJsonStringValues) {
            // 转义嵌套只做文本层面的“逐层反转义 + 同一套正则重扫”，不解析 JSON：
            // 生产上 JSON 报文经常被截断，结构化解析会整段失败；
            // 而反转义是纯字符串替换，截断的报文照样能命中。
            detectEscapedLayers(content, matches);
        }
        return matches;
    }

    /**
     * 在文本上逐层反转义，对每一层用同一套键值正则重扫，并把命中区间映射回原文。
     *
     * <p>三层写法共用同一条路径：
     * {@code {"password":"abc"}} 是原文本身；{@code {"msg":"{\"password\":\"abc\"}"}}
     * 反转义一层后就能被正则看见；{@code {\"msg\":\"{\\\"password\\\":\\\"abc\\\"}\"}}
     * 反转义两层。层与层之间靠“解码字符 → 原文区间”的映射把位置还原，
     * 因此脱敏仍然只落在最内层的值上，外层转义与结构不变。
     *
     * <p>不解析 JSON 是刻意的：报文过长被截断时结构化解析会整段失败，
     * 而这里每层都只是字符串替换，截断的输入仍能命中已有片段。
     *
     * @param content 原文
     * @param matches 命中收集器
     */
    private void detectEscapedLayers(String content, List<SensitiveMatch> matches) {
        String current = content;
        List<int[]> levelStarts = new ArrayList<>();
        List<int[]> levelEnds = new ArrayList<>();
        for (int depth = 0; depth < MAX_UNESCAPE_DEPTH; depth++) {
            Unescaped next = unescapeOnce(current);
            if (next == null) {
                return;
            }
            levelStarts.add(next.starts());
            levelEnds.add(next.ends());
            for (SensitiveMatch match : detectText(next.text())) {
                int start = match.start();
                int end = match.end();
                for (int level = levelStarts.size() - 1; level >= 0; level--) {
                    int[] starts = levelStarts.get(level);
                    int[] ends = levelEnds.get(level);
                    if (start < 0 || end > starts.length || end <= start) {
                        start = -1;
                        break;
                    }
                    start = starts[start];
                    end = ends[end - 1];
                }
                if (start >= 0 && end > start) {
                    matches.add(new SensitiveMatch(start, end, match.type(), match.ruleId()));
                }
            }
            current = next.text();
        }
    }

    /**
     * 用键值正则扫一遍原文。
     *
     * @param content 文本
     * @return 命中列表
     */
    private List<SensitiveMatch> detectText(String content) {
        List<SensitiveMatch> matches = new ArrayList<>();
        Matcher matcher = KEY_VALUE.matcher(content);
        int cursor = 0;
        while (cursor < content.length()) {
            int separator = nextSeparator(content, cursor);
            if (separator < 0) {
                break;
            }
            int keyStart = keyStartBefore(content, separator);
            if (keyStart < 0 || keyStart < cursor) {
                cursor = separator + 1;
                continue;
            }
            // 从键起点锚定匹配，而不是让 find() 在每个起点重扫到结尾：
            // 长无分隔符文本上，后者的失败尝试次数与长度同阶，单次过滤会退化为 O(n²)。
            matcher.region(keyStart, content.length());
            if (!matcher.lookingAt() || matcher.start("sep") != separator) {
                cursor = separator + 1;
                continue;
            }
            int matchEnd = matcher.end();
            String rawKey = stripQuotes(matcher.group("key"));
            FieldNameMatcher.KeyDecision decision = this.matcher.decide(rawKey);
            SensitiveType type = decision.type();
            if (type != null) {
                String rawValue = matcher.group("value");
                int[] span = valueSpan(content, matcher.start("value"), matcher.end("value"), rawValue, type, rawKey);
                if (span != null && !crossLineValueIsNextKey(content, matcher.end("key"), span[0], span[1])) {
                    String value = content.substring(span[0], span[1]);
                    // 示例可以给单条词条设 max-value-length：超长的“值”按不命中处理，
                    // 不能只脱敏前 N 个字符 —— 那会把后半段明文留在日志里。
                    if (!value.isEmpty() && value.length() <= decision.limit()) {
                        matches.add(new SensitiveMatch(span[0], span[1], type, ID));
                    }
                }
                // 命中键的值内部不再扫描：引号值里的 password=... 属于同一个值，
                // 跨行取到的“下一行另一个字段”也不该被这条命中再次拆开。
                cursor = matchEnd;
                continue;
            }
            // 键名不敏感时从值起点继续扫描：日志常把内层 JSON / 键值对整段塞进一个字符串值，
            // 跳过整个值会漏掉里面的敏感字段。用值起点而不是匹配末尾，
            // 是为了让值开头那个引号仍算“可回扫的键边界”。
            cursor = matcher.start("value");
        }
        return matches;
    }

    /**
     * 从 from 起找下一个可能的分隔符起点。
     *
     * <p>这里只做“候选”判定，是否真是分隔符由锚定后的正则确认；候选集合必须覆盖
     * {@link #KEY_VALUE} 里所有分隔符的首字符（含 {@code ->} 的 {@code -} 与方括号断言）。
     *
     * @param content 全文
     * @param from    起始下标
     * @return 候选起点；没有返回 -1
     */
    private static int nextSeparator(String content, int from) {
        for (int i = Math.max(from, 0); i < content.length(); i++) {
            char c = content.charAt(i);
            if (Separators.isValueSeparator(c) || c == '[') {
                return i;
            }
            if (c == '-' && i + 1 < content.length() && content.charAt(i + 1) == '>') {
                return i;
            }
        }
        return -1;
    }

    /**
     * 从分隔符回扫键起点：跳过 {@code \s*}、可选尾引号、键字符、可选首引号。
     *
     * <p>键类在这里必须与 {@link #KEY_CHARS} 完全同口径；两处漂移会让正则能匹配、
     * 扫描却从错位置开始，症状是“某些键突然不命中”。
     *
     * @param content   全文
     * @param separator 分隔符起点
     * @return 键起点；没有键返回 -1
     */
    private static int keyStartBefore(String content, int separator) {
        int cursor = separator;
        while (cursor > 0 && isRegexWhitespace(content.charAt(cursor - 1))) {
            cursor--;
        }
        if (cursor > 0 && isQuote(content.charAt(cursor - 1))) {
            // 只有“键的包裹引号”才跳过：引号前面紧贴分隔符时，它是值的开引号
            // （{@code "msg":"password=abc"}），跳过它会连值一起跳过，里面的键就再也扫不到。
            char before = cursor >= 2 ? content.charAt(cursor - 2) : '\0';
            if (!isSeparatorChar(before)) {
                cursor--;
            }
        }
        int keyEnd = cursor;
        while (cursor > 0 && isKeyChar(content, cursor - 1)) {
            cursor--;
        }
        if (cursor == keyEnd) {
            return -1;
        }
        if (cursor > 0 && isQuote(content.charAt(cursor - 1))) {
            char before = cursor >= 2 ? content.charAt(cursor - 2) : '\0';
            if (!isSeparatorChar(before)) {
                cursor--;
            }
        }
        return cursor;
    }

    /** 键值分隔符：出现在引号前面时，那个引号是值的开引号而不是键的包裹引号。 */
    private static boolean isSeparatorChar(char c) {
        return Separators.isValueSeparator(c);
    }

    /** Java 正则 \s 的默认字符集；不要用 Character.isWhitespace，它比 \s 宽。 */
    private static boolean isRegexWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }

    /**
     * 与 {@link #KEY_CHARS} 同一口径的键字符判定。
     *
     * <p>按<b>码点</b>判定而不是按 {@code char}：正则里的 {@code \p{L}} 走 {@code codePointAt}，
     * 对代理对按 char 判会得出 false，两侧算出的键起点就不同了 —— 注释写着"必须同口径"却不同口径，
     * 属于埋雷。
     *
     * @param content 全文
     * @param index   位置
     * @return 该位置的码点是否属于键字符
     */
    private static boolean isKeyChar(String content, int index) {
        char c = content.charAt(index);
        if (c == '_' || c == '-' || c == '.' || TextNormalizer.isSpaceLike(c)) {
            return true;
        }
        if (TextNormalizer.isInvisible(c)) {
            return true;
        }
        int codePoint = content.codePointAt(index);
        int type = Character.getType(codePoint);
        return type == Character.UPPERCASE_LETTER || type == Character.LOWERCASE_LETTER
                || type == Character.TITLECASE_LETTER || type == Character.MODIFIER_LETTER
                || type == Character.OTHER_LETTER || type == Character.DECIMAL_DIGIT_NUMBER
                || type == Character.LETTER_NUMBER || type == Character.OTHER_NUMBER;
    }

    /**
     * 跨行取到的"值"其实是下一行的另一个字段。
     *
     * <p>{@code password:\nuser=jack} 里 {@code user} 后面紧跟 {@code =} —— 它是下一个键，
     * 不是密码。ContextRule 有同样的 {@code looksLikeField} 判定；这里必须一致，
     * 否则同一段文本在两条规则里得到相反的结论：一条把 {@code user} 脱敏，一条不脱。
     *
     * <p>只在<b>跨行</b>时判：同行 {@code a=b:c} 这种值后面再跟冒号是正常内容。
     *
     * @param content    全文
     * @param keyEnd     键名结束下标
     * @param valueStart 值起始下标
     * @param valueEnd   值结束下标
     * @return 是否应当放弃这个值
     */
    private static boolean crossLineValueIsNextKey(String content, int keyEnd, int valueStart, int valueEnd) {
        // 只看键名结束到值起点：中间有换行才说明这是"跨行取到的值"。
        if (content.substring(keyEnd, Math.min(valueStart, content.length())).indexOf('\n') < 0) {
            return false;
        }
        // 跨行取到的值本身含分隔符（user=jack / token=abc）：它是下一行的字段，不是值。
        // 值里允许 = : / 之后，user=jack 会被整段吞进 value，必须在这里回判，
        // 否则 password:\nuser=jack 会把下一个字段脱掉。
        for (int i = valueStart; i < valueEnd; i++) {
            if (Separators.isNextKeySeparator(content.charAt(i))) {
                return true;
            }
        }
        int cursor = valueEnd;
        while (cursor < content.length() && (content.charAt(cursor) == ' ' || content.charAt(cursor) == '\t')) {
            cursor++;
        }
        return cursor < content.length() && Separators.isNextKeySeparator(content.charAt(cursor));
    }

    /**
     * 计算真正需要脱敏的值区间。
     *
     * <p>引号 / 方括号内的内容才脱敏，括号本身保留 —— 否则 JSON 会从
     * {@code {"password":"abc"}} 变成 {@code {"password":[REDACTED]}}，直接损坏结构。
     *
     * @param content  全文
     * @param start    值匹配起点
     * @param end      值匹配终点
     * @param rawValue 原始值文本
     * @param type     命中的敏感类型
     * @param rawKey   命中的键名（Cookie / Set-Cookie 需要整行处理）
     * @return 区间 [start, end)；无需脱敏时返回 {@code null}
     */
    private int[] valueSpan(String content, int start, int end, String rawValue, SensitiveType type, String rawKey) {
        int valueStart = start;
        int valueEnd = end;
        boolean quoted = false;
        char first = rawValue.charAt(0);
        char last = rawValue.charAt(rawValue.length() - 1);
        // 开引号前可能有任意个反斜杠（转义文档里是 \"、\\\" 等）；闭合处必须回到同一层数。
        int openQuotes = 0;
        while (openQuotes < rawValue.length() && rawValue.charAt(openQuotes) == '\\') {
            openQuotes++;
        }
        boolean hasOpenQuote = openQuotes < rawValue.length() && isQuote(rawValue.charAt(openQuotes));
        if (hasOpenQuote && rawValue.length() > openQuotes + 1) {
            int closeQuotes = 0;
            int tail = rawValue.length() - 1;
            if (isQuote(rawValue.charAt(tail))) {
                int cursor = tail - 1;
                while (cursor >= 0 && rawValue.charAt(cursor) == '\\') {
                    cursor--;
                    closeQuotes++;
                }
            }
            boolean closed = closeQuotes == openQuotes && tail > openQuotes
                    && isQuote(rawValue.charAt(tail));
            // 截断的报文里引号不闭合：保留开引号，只脱敏其后的内容，
            // 否则会把引号一起替换掉，日志结构看着就坏了。
            valueStart = start + openQuotes + 1;
            valueEnd = closed ? end - closeQuotes - 1 : end;
            quoted = true;
        } else if (rawValue.length() >= 2 && first == '[' && last == ']') {
            // 方括号整体替换：保留括号会变成 [[REDACTED]]，而方括号不是 JSON 语法，没有保留的必要
            valueStart = start;
            valueEnd = end;
        } else {
            // 无引号的值：去掉结尾标点，避免把句末的逗号一起替换掉
            while (valueEnd > valueStart && TRAILING_PUNCTUATION.indexOf(content.charAt(valueEnd - 1)) >= 0) {
                valueEnd--;
            }
        }
        if (valueEnd <= valueStart) {
            return null;
        }
        if (type == SensitiveType.PERSON_NAME) {
            // 人名只取信号后的 2~4 个汉字：不能沿用通用值边界，否则
            // "姓名：`张三`\n\n## 后续" 会把反引号、转义换行和 Markdown 标题一起替换掉。
            int[] nameSpan = PersonNameRule.hanNameSpan(content, valueStart, valueEnd);
            if (nameSpan != null) {
                return nameSpan;
            }
            if (PersonNameRule.isHanOrWrappedStart(content, valueStart, valueEnd)) {
                // 以汉字/包裹符开头却取不到合法长度（过长或已脱敏）：不退回通用 token 值，
                // 否则二次过滤会把 `[REDACTED]` 连同反引号再替换一遍，破坏幂等与结构。
                return null;
            }
        }
        if (!quoted && isCookieHeader(rawKey)) {
            // Cookie / Set-Cookie 的整行值是一条凭据：多个 name=value 对不能只脱敏第一对。
            // 只延伸到本行末尾（CR/LF 之前），不跨行。
            int lineEnd = valueEnd;
            while (lineEnd < content.length() && content.charAt(lineEnd) != '\n' && content.charAt(lineEnd) != '\r') {
                lineEnd++;
            }
            valueEnd = lineEnd;
        }
        if (type == SensitiveType.AUTH) {
            valueEnd = extendAuthScheme(content, valueStart, valueEnd);
        }
        return new int[]{valueStart, valueEnd};
    }

    /**
     * 是否是 Cookie / Set-Cookie 头。
     *
     * @param rawKey 键名（已去引号）
     * @return 是否 Cookie 头
     */
    private static boolean isCookieHeader(String rawKey) {
        String normalized = TextNormalizer.normalizeFieldName(rawKey);
        return "cookie".equals(normalized) || "setcookie".equals(normalized);
    }

    /**
     * {@code Authorization: Bearer xxx} 的值延伸到凭据末尾。
     *
     * <p>只在<b>值本身就是认证方案词</b>时延伸：否则 {@code Authorization: token} 这种
     * 单段值会被错接到下一个无关的词上，把本不该脱敏的内容一起吞掉。
     *
     * @param content 全文
     * @param start   值起点
     * @param end     值终点
     * @return 延伸后的终点
     */
    private int extendAuthScheme(String content, int start, int end) {
        String value = content.substring(start, end).trim().toLowerCase(Locale.ROOT);
        if (!AUTH_SCHEMES.contains(value)) {
            return end;
        }
        // 用 region 而不是 substring(end)：后者每次命中都要复制从命中点到文末的全部字符，
        // 命中数 × 全文长度 —— 一条日志里几百个 Authorization 头时开销随命中数线性放大。
        Matcher m = AUTH_CREDENTIAL.matcher(content);
        m.region(end, content.length());
        // region 之后 start()/end() 已经是原文的绝对下标，不能再叠加 end 偏移。
        return m.lookingAt() ? m.end() : end;
    }

    /**
     * 剥掉键名两端的引号，<b>首尾各自独立</b>判断。
     *
     * <p>早期要求首尾引号成对才剥离，而 {@link #KEY_VALUE} 的键组允许只带一个引号 ——
     * 于是 {@code log: "password=abc"}、{@code {"password=abc}、{@code password"=abc} 里的引号
     * 留在键名中，规范化后查不到词条，整条键值对被放行、密码明文残留。日志里带引号的键值对极常见。
     *
     * @param raw 正则取到的原始键名
     * @return 去掉两端引号的键名
     */
    private static String stripQuotes(String raw) {
        int start = 0;
        int end = raw.length();
        if (end > start && isQuote(raw.charAt(start))) {
            start++;
        }
        if (end > start && isQuote(raw.charAt(end - 1))) {
            end--;
        }
        return raw.substring(start, end);
    }

    private static boolean isQuote(char c) {
        return c == '"' || c == '\'';
    }

    /**
     * 一层反转义的结果：文本 + 每个解码字符对应的原文区间（左闭右开）。
     *
     * <p>映射必须逐字符记录：{@code \"} 两个原文字符变成一个解码字符，
     * 命中区间若直接按下标套回原文，会整体错位 —— 脱敏位置一错，结构与内容都会坏。
     */
    private record Unescaped(String text, int[] starts, int[] ends) {
    }

    /**
     * 反转义一层 JSON 转义序列。
     *
     * <p>只解码会影响“按键值能否被看见”的四种：{@code \"}、{@code \\}、{@code \/}、
     * {@code \\uXXXX}。刻意不解码 {@code \n} / {@code \t}：那会把日志里的换行变成真换行，
     * 凭空改变行结构，进而影响“最多看 2 行”的取值口径。
     *
     * <p>非法转义（如 {@code \x}）原样保留，不抛错 —— 这里是在猜文本结构，
     * 遇到不属于 JSON 转义的反斜杠就当普通字符，不能因此让整条过滤失败。
     *
     * @param content 当前层文本
     * @return 下一层文本与映射；没有任何转义可解时返回 {@code null}
     */
    private static Unescaped unescapeOnce(String content) {
        // 没有反斜杠就不可能有转义：直接返回，省掉两个 int[length] 与一整轮全文拷贝。
        // 绝大多数日志行一个反斜杠都没有，这笔分配原本每层都要付一次。
        if (content.indexOf('\\') < 0) {
            return null;
        }
        int[] starts = new int[content.length()];
        int[] ends = new int[content.length()];
        StringBuilder out = new StringBuilder(content.length());
        int count = 0;
        int cursor = 0;
        boolean changed = false;
        while (cursor < content.length()) {
            char c = content.charAt(cursor);
            if (c == '\\' && cursor + 1 < content.length()) {
                char escaped = content.charAt(cursor + 1);
                String decoded = null;
                int consumed = 2;
                switch (escaped) {
                    case '"' -> decoded = "\"";
                    case '\\' -> decoded = "\\";
                    case '/' -> decoded = "/";
                    case 'u' -> {
                        if (cursor + 5 < content.length()) {
                            int code = 0;
                            boolean valid = true;
                            for (int i = 2; i < 6; i++) {
                                int digit = Character.digit(content.charAt(cursor + i), 16);
                                if (digit < 0) {
                                    valid = false;
                                    break;
                                }
                                code = code * 16 + digit;
                            }
                            if (valid) {
                                decoded = String.valueOf((char) code);
                                consumed = 6;
                            }
                        }
                    }
                    default -> {
                        // 非 JSON 转义：按普通字符处理
                    }
                }
                if (decoded != null) {
                    out.append(decoded);
                    starts[count] = cursor;
                    ends[count] = cursor + consumed;
                    count++;
                    cursor += consumed;
                    changed = true;
                    continue;
                }
            }
            out.append(c);
            starts[count] = cursor;
            ends[count] = cursor + 1;
            count++;
            cursor++;
        }
        if (!changed) {
            return null;
        }
        return new Unescaped(out.toString(), java.util.Arrays.copyOf(starts, count),
                java.util.Arrays.copyOf(ends, count));
    }
}

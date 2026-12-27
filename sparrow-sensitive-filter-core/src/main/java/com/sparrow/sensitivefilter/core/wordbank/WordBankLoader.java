package com.sparrow.sensitivefilter.core.wordbank;

import com.sparrow.sensitivefilter.core.SensitiveType;
import com.sparrow.sensitivefilter.core.internal.TextNormalizer;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * 词库加载器：yml 示例 → {@link WordBank}。
 *
 * <p>使用方只写“一段示例 + 其中哪一段敏感”，加载器负责展开成字段名 / 提示词 / 紧邻提示词。
 * 运行期只有一套匹配实现，示例格式不会产生第二条判定路径。
 *
 * <p>示例的形态由 <b>敏感片段前面的字符</b> 决定，确定性规则，不做猜测：
 * <ul>
 *   <li>{@code 密码：abc} —— 敏感片段紧跟在分隔符后：把 {@code 密码} 登记为字段名；
 *       纯中文词条同时登记为邻近提示词（保留“提示词在、值定位不到”的疑似上报）。</li>
 *   <li>{@code 密码abc} —— 没有分隔符：把 {@code 密码} 登记为紧邻提示词，值必须是紧随其后的
 *       英文/数字 token；这是唯一允许“提示词后不带分隔符”的形态，且必须由使用方在示例里显式给出。</li>
 *   <li>{@code abc} 单独出现（敏感片段等于整段示例）没有可复用的上下文，直接拒绝：
 *       字面值匹配容易把普通文本当敏感值，也会把真实口令写进词库。</li>
 * </ul>
 *
 * <p>解析一律<b>响亮失败</b>：版本缺失、未知键、示例形态不成立、同名词条冲突，都直接抛
 * {@link WordBankLoadException}，不静默忽略。
 */
public final class WordBankLoader {

    /** 内置词库在 classpath 中的默认位置。 */
    public static final String DEFAULT_CLASSPATH_LOCATION = "wordbank/sensitive-wordbank.yml";

    /** 只有格式类才有“按格式识别”这回事；disabled-patterns 只能写这些类型。 */
    private static final Set<SensitiveType> PATTERN_TYPES = Set.of(
            SensitiveType.PHONE, SensitiveType.ID_CARD, SensitiveType.EMAIL,
            SensitiveType.BANK_CARD, SensitiveType.JWT, SensitiveType.PRIVATE_KEY);

    /** 顶层允许出现的键。拼错一个字母会让整段配置被静默丢弃。 */
    private static final Set<String> TOP_LEVEL_KEYS = Set.of(
            "version", "samples", "exempt-names", "exempt-values", "disabled-patterns",
            "default-adjacent-max-value-length", "parse-json-string-values");

    /** 单条示例允许出现的键。 */
    private static final Set<String> SAMPLE_KEYS = Set.of("text", "sensitive", "type", "max-value-length");

    /**
     * 示例里敏感片段前面允许的分隔符。
     *
     * <p>与运行期同一份单点定义（{@link com.sparrow.sensitivefilter.core.internal.Separators}），
     * 额外接受 {@code >}：示例写成 {@code password=>abc} 时，敏感片段前一个字符是 {@code >}。
     */
    private static final String SEPARATORS =
            com.sparrow.sensitivefilter.core.internal.Separators.VALUE_SEPARATORS + ">";

    /** 紧邻形态没有显式 max-value-length 时的默认值：足够覆盖口令/验证码，又不会吞掉整行。 */
    public static final int DEFAULT_ADJACENT_MAX_LENGTH = 64;

    private WordBankLoader() {
    }

    /**
     * 从 classpath 加载词库。
     *
     * @param location classpath 位置，如 {@code wordbank/sensitive-wordbank.yml}
     * @return 词库
     */
    public static WordBank loadFromClasspath(String location) {
        String path = location.startsWith("classpath:") ? location.substring("classpath:".length()) : location;
        try (InputStream in = WordBankLoader.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new WordBankLoadException("词库文件不存在：" + path);
            }
            return load(in, path);
        } catch (IOException e) {
            throw new WordBankLoadException("词库文件读取失败：" + path, e);
        }
    }

    /**
     * 从文件加载词库。
     *
     * @param path 文件路径
     * @return 词库
     */
    public static WordBank loadFromFile(Path path) {
        if (!Files.exists(path)) {
            throw new WordBankLoadException("词库文件不存在：" + path);
        }
        try (InputStream in = Files.newInputStream(path)) {
            return load(in, path.toString());
        } catch (IOException e) {
            throw new WordBankLoadException("词库文件读取失败：" + path, e);
        }
    }

    /**
     * 从流加载词库。
     *
     * @param in     输入流
     * @param origin 来源描述，用于错误信息
     * @return 词库
     */
    public static WordBank load(InputStream in, String origin) {
        Object root;
        try {
            LoaderOptions options = new LoaderOptions();
            // 重复键必须报错：SnakeYAML 默认后者覆盖前者，连警告都不一定看得见。
            options.setAllowDuplicateKeys(false);
            // 词库一律 UTF-8。InputStreamReader 默认用 REPLACE 悄悄吞掉非法字节：
            // GBK 编码的中文提示词会变成一串 U+FFFD，加载成功、但永远不命中 —— 最难查的一类静默失效。
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            Yaml yaml = new Yaml(new SafeConstructor(options));
            root = yaml.load(new InputStreamReader(in, decoder));
        } catch (RuntimeException e) {
            String hint = hasEncodingFailure(e) ? "（词库必须是 UTF-8）" : "";
            throw new WordBankLoadException("词库解析失败" + hint + "：" + origin, e);
        }
        if (!(root instanceof Map)) {
            throw new WordBankLoadException("词库格式错误：" + origin + " 顶层必须是映射");
        }
        Map<String, Object> map = asMap(root, "顶层", origin);
        rejectUnknownKeys(map, TOP_LEVEL_KEYS, "顶层", origin);

        int version = requireVersion(map, origin);
        Integer defaultAdjacentMaxValueLength = optionalPositiveInt(
                map.get("default-adjacent-max-value-length"), "default-adjacent-max-value-length", origin);
        boolean parseJsonStringValues = optionalBoolean(
                map.get("parse-json-string-values"), "parse-json-string-values", origin, true);
        Samples samples = readSamples(map.get("samples"), origin, defaultAdjacentMaxValueLength);

        Set<String> exemptFields = new LinkedHashSet<>();
        for (String name : readStrings(map.get("exempt-names"), "exempt-names", origin)) {
            String normalized = TextNormalizer.normalizeFieldName(name);
            if (!normalized.isEmpty()) {
                exemptFields.add(normalized);
            }
        }
        Set<String> exemptValues = new LinkedHashSet<>();
        for (String value : readStrings(map.get("exempt-values"), "exempt-values", origin)) {
            exemptValues.add(TextNormalizer.normalizeForCompare(value.trim()));
        }

        Set<SensitiveType> enabledPatterns = new LinkedHashSet<>(PATTERN_TYPES);
        for (String typeName : readStrings(map.get("disabled-patterns"), "disabled-patterns", origin)) {
            SensitiveType type = parseType(typeName, origin);
            if (!PATTERN_TYPES.contains(type)) {
                throw new WordBankLoadException("disabled-patterns 只能写格式类类型，'" + typeName
                        + "' 不能关闭：" + origin + " 支持：" + PATTERN_TYPES);
            }
            enabledPatterns.remove(type);
        }

        return new WordBank(version, samples.fields(), samples.contextHints(), samples.adjacentHints(),
                exemptFields, exemptValues, enabledPatterns, parseJsonStringValues,
                samples.valueLimits(), samples.adjacentValueLimits());
    }

    /**
     * 解析后的示例词条。
     *
     * @param fields              字段名
     * @param contextHints        邻近提示词
     * @param adjacentHints       紧邻提示词
     * @param valueLimits         字段/邻近取值长度上限
     * @param adjacentValueLimits 紧邻取值长度上限
     */
    private record Samples(Map<SensitiveType, Set<String>> fields,
                           Map<SensitiveType, Set<String>> contextHints,
                           Map<SensitiveType, Set<String>> adjacentHints,
                           Map<String, Integer> valueLimits,
                           Map<String, Integer> adjacentValueLimits) {
    }

    /**
     * 逐条解析 samples。
     *
     * @param value  原始 samples 值
     * @param origin 来源
     * @param defaultAdjacentMaxValueLength 紧邻形态的顶层默认取值上限；为 null 表示未配置
     * @return 展开后的词条
     */
    private static Samples readSamples(Object value, String origin, Integer defaultAdjacentMaxValueLength) {
        if (value == null) {
            throw new WordBankLoadException("词库缺少 samples 段：" + origin
                    + "（用法：每条示例给出 text、sensitive、type；max-value-length 可选）");
        }
        if (!(value instanceof List<?> list)) {
            throw new WordBankLoadException("词库 samples 必须是列表：" + origin);
        }
        if (list.isEmpty()) {
            throw new WordBankLoadException("词库为空：" + origin + " samples 段没有任何示例");
        }

        Map<SensitiveType, Set<String>> fields = new LinkedHashMap<>();
        Map<SensitiveType, Set<String>> contextHints = new LinkedHashMap<>();
        Map<SensitiveType, Set<String>> adjacentHints = new LinkedHashMap<>();
        Map<String, SensitiveType> fieldTypes = new LinkedHashMap<>();
        Map<String, SensitiveType> hintTypes = new LinkedHashMap<>();
        Map<String, SensitiveType> adjacentTypes = new LinkedHashMap<>();
        Map<String, Integer> valueLimits = new LinkedHashMap<>();
        Map<String, Integer> adjacentValueLimits = new LinkedHashMap<>();

        for (int i = 0; i < list.size(); i++) {
            String scope = "samples[" + i + "]";
            Map<String, Object> sample = asMap(list.get(i), scope, origin);
            rejectUnknownKeys(sample, SAMPLE_KEYS, scope, origin);
            String text = requireString(sample.get("text"), scope + ".text", origin);
            String sensitive = requireString(sample.get("sensitive"), scope + ".sensitive", origin);
            SensitiveType type = parseType(requireString(sample.get("type"), scope + ".type", origin), origin);
            if (PATTERN_TYPES.contains(type)) {
                throw new WordBankLoadException(scope + ".type 不能是格式类类型 '" + type.name()
                        + "'：格式类由内置算法识别，不能通过示例定义：" + origin);
            }
            Integer maxLength = optionalPositiveInt(sample.get("max-value-length"), scope + ".max-value-length", origin);

            int index = text.indexOf(sensitive);
            if (sensitive.isEmpty() || index < 0 || text.indexOf(sensitive, index + 1) >= 0) {
                throw new WordBankLoadException(scope + ".sensitive 必须是非空、在 text 中恰好出现一次的片段："
                        + origin);
            }
            if (index == 0) {
                throw new WordBankLoadException(scope + ".sensitive 不能从 text 开头就出现："
                        + "没有前缀就无法推导字段名/提示词，请给出前后文：" + origin);
            }

            int separator = separatorBefore(text, index);
            String name;
            if (separator >= 0) {
                name = nameBefore(text, separator);
            } else {
                // 无分隔符形态：允许“提示词 + 空白 + 值”“提示词 + 是/为 + 值”和直接紧贴。
                // 示例里出现哪种都登记为同一条提示词，运行期三种写法共用一套紧邻取值。
                String prefix = text.substring(0, index).strip();
                if (prefix.endsWith("是") || prefix.endsWith("为")) {
                    prefix = prefix.substring(0, prefix.length() - 1).strip();
                }
                name = nameToken(prefix);
            }
            if (name.isEmpty()) {
                throw new WordBankLoadException(scope + " 的敏感片段前没有可用的字段名/提示词：" + origin);
            }
            String normalizedField = TextNormalizer.normalizeFieldName(name);
            if (normalizedField.isEmpty()) {
                throw new WordBankLoadException(scope + " 的字段名规范化后为空：" + origin);
            }
            String normalizedHint = TextNormalizer.normalizeForCompare(name);
            boolean chineseHint = containsHan(name);
            int adjacentLimit = maxLength != null
                    ? maxLength
                    : (defaultAdjacentMaxValueLength != null
                            ? defaultAdjacentMaxValueLength
                            : DEFAULT_ADJACENT_MAX_LENGTH);

            if (separator >= 0) {
                mergeField(fields, fieldTypes, type, normalizedField, scope, origin);
                if (chineseHint) {
                    // 中文词条同时具备三种形态：键值对、带分隔符的邻近、无分隔符紧邻。
                    // 这样使用方只配一条，密码：abc / 密码 abc / 密码是abc / 密码为abc 都能覆盖。
                    mergeHint(contextHints, hintTypes, type, normalizedHint, scope, origin);
                    mergeHint(adjacentHints, adjacentTypes, type, normalizedHint, scope, origin);
                    mergeLimit(adjacentValueLimits, normalizedHint, adjacentLimit, scope, origin);
                }
                if (maxLength != null) {
                    mergeLimit(valueLimits, normalizedHint, maxLength, scope, origin);
                }
            } else {
                mergeHint(adjacentHints, adjacentTypes, type, normalizedHint, scope, origin);
                mergeLimit(adjacentValueLimits, normalizedHint, adjacentLimit, scope, origin);
                if (chineseHint) {
                    // 反向补齐：只配了紧邻形态时，键值/分隔符形态也一并可用。
                    mergeField(fields, fieldTypes, type, normalizedField, scope, origin);
                    mergeHint(contextHints, hintTypes, type, normalizedHint, scope, origin);
                    if (maxLength != null) {
                        mergeLimit(valueLimits, normalizedHint, maxLength, scope, origin);
                    }
                }
            }
        }
        return new Samples(fields, contextHints, adjacentHints, valueLimits, adjacentValueLimits);
    }

    /**
     * 敏感片段前是否是分隔符（允许中间夹空白与闭合引号）。
     *
     * @param text  示例全文
     * @param index 敏感片段起点
     * @return 分隔符下标；没有返回 -1
     */
    private static int separatorBefore(String text, int index) {
        int cursor = index - 1;
        while (cursor >= 0 && (text.charAt(cursor) == ' ' || text.charAt(cursor) == '\t')) {
            cursor--;
        }
        if (cursor >= 0 && (text.charAt(cursor) == '"' || text.charAt(cursor) == '\'')) {
            cursor--;
            while (cursor >= 0 && (text.charAt(cursor) == ' ' || text.charAt(cursor) == '\t')) {
                cursor--;
            }
        }
        return cursor >= 0 && SEPARATORS.indexOf(text.charAt(cursor)) >= 0 ? cursor : -1;
    }

    /**
     * 取分隔符前的词条名：先取最后一个空白分隔的 token，再剥掉两端的引号/括号。
     *
     * @param text       示例全文
     * @param separator  分隔符下标
     * @return 词条名；取不到返回空串
     */
    private static String nameBefore(String text, int separator) {
        return nameToken(text.substring(0, separator));
    }

    /**
     * 从一个片段里取最后一个 token，并剥掉非词条字符。
     *
     * @param prefix 片段
     * @return 词条名；取不到返回空串
     */
    private static String nameToken(String prefix) {
        String trimmed = prefix.strip();
        int start = 0;
        for (int i = trimmed.length() - 1; i >= 0; i--) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c) || "{[,(;|".indexOf(c) >= 0) {
                start = i + 1;
                break;
            }
        }
        String token = trimmed.substring(start);
        int left = 0;
        int right = token.length();
        while (left < right && !isNameChar(token.charAt(left))) {
            left++;
        }
        while (right > left && !isNameChar(token.charAt(right - 1))) {
            right--;
        }
        return token.substring(left, right);
    }

    /**
     * 词条名字符：字母 / 数字 / {@code _ - .} / 不可见格式字符。
     *
     * @param c 字符
     * @return 是否属于词条名
     */
    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.'
                || TextNormalizer.isInvisible(c);
    }

    /**
     * 词条里是否含汉字。
     *
     * @param name 词条名
     * @return 是否含汉字
     */
    private static boolean containsHan(String name) {
        for (int i = 0; i < name.length(); i++) {
            if (Character.UnicodeScript.of(name.charAt(i)) == Character.UnicodeScript.HAN) {
                return true;
            }
        }
        return false;
    }

    private static void mergeField(Map<SensitiveType, Set<String>> target, Map<String, SensitiveType> types,
                                   SensitiveType type, String name, String scope, String origin) {
        SensitiveType previous = types.putIfAbsent(name, type);
        if (previous != null && previous != type) {
            throw new WordBankLoadException(scope + " 的字段名 '" + name + "' 已登记为 " + previous
                    + "，不能同时登记为 " + type + "：" + origin);
        }
        target.computeIfAbsent(type, key -> new LinkedHashSet<>()).add(name);
    }

    private static void mergeHint(Map<SensitiveType, Set<String>> target, Map<String, SensitiveType> types,
                                  SensitiveType type, String name, String scope, String origin) {
        SensitiveType previous = types.putIfAbsent(name, type);
        if (previous != null && previous != type) {
            throw new WordBankLoadException(scope + " 的提示词 '" + name + "' 已登记为 " + previous
                    + "，不能同时登记为 " + type + "：" + origin);
        }
        target.computeIfAbsent(type, key -> new LinkedHashSet<>()).add(name);
    }

    private static void mergeLimit(Map<String, Integer> limits, String name, int limit, String scope, String origin) {
        Integer previous = limits.putIfAbsent(name, limit);
        if (previous != null && previous != limit) {
            throw new WordBankLoadException(scope + " 的 max-value-length 与同名词条冲突：'" + name
                    + "' 已配置 " + previous + "，这里又配置 " + limit + "：" + origin);
        }
    }

    private static boolean optionalBoolean(Object value, String key, String origin, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Boolean flag)) {
            throw new WordBankLoadException("词库 " + key + " 必须是布尔值："
                    + origin + "（写成了 " + value + "）");
        }
        return flag;
    }

    private static Integer optionalPositiveInt(Object value, String key, String origin) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Integer number) || number <= 0) {
            throw new WordBankLoadException("词库 " + key + " 必须是正整数：" + origin + "（实际为 " + value + "）");
        }
        return number;
    }

    private static String requireString(Object value, String key, String origin) {
        if (!(value instanceof String text) || text.isEmpty()) {
            throw new WordBankLoadException("词库 " + key + " 必须是非空字符串：" + origin);
        }
        return text;
    }

    /**
     * 异常链里是否有字符编码失败。
     *
     * @param error 异常
     * @return 是否编码失败
     */
    private static boolean hasEncodingFailure(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof CharacterCodingException) {
                return true;
            }
        }
        return false;
    }

    private static int requireVersion(Map<String, Object> map, String origin) {
        Object version = map.get("version");
        if (version == null) {
            throw new WordBankLoadException("词库缺少 version 字段：" + origin
                    + "（版本缺失会让 golden 与词库的配套关系无从校验）");
        }
        if (version instanceof Integer v) {
            return v;
        }
        throw new WordBankLoadException("词库 version 必须是整数：" + origin);
    }

    /**
     * 未知键必须报错。
     *
     * <p>YAML 解析器对多余的键一声不吭：把 {@code exempt-values} 写成 {@code exempt-value}，
     * 加载成功、豁免为空、已打码的值会被再脱敏一层 —— 只有启动日志里的“豁免 0 项”能看出异常。
     *
     * @param map    映射
     * @param known  允许的键
     * @param scope  配置段名，用于错误信息
     * @param origin 来源描述
     */
    private static void rejectUnknownKeys(Map<String, Object> map, Set<String> known, String scope, String origin) {
        List<String> unknown = map.keySet().stream()
                .filter(key -> !known.contains(key))
                .sorted()
                .toList();
        if (!unknown.isEmpty()) {
            throw new WordBankLoadException("词库出现未知键 " + unknown + "（配置段：" + scope + "）：" + origin
                    + "（未知键会被静默丢弃，所以必须响亮失败；允许的键："
                    + known.stream().sorted().toList() + "）");
        }
    }

    private static Map<String, Object> asMap(Object value, String key, String origin) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Map<?, ?> raw)) {
            throw new WordBankLoadException("词库 " + key + " 段必须是映射：" + origin);
        }
        // 键必须是字符串：yml 写成 `123: [password]` 时，SnakeYAML 会给出 Integer 键。
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String stringKey)) {
                throw new WordBankLoadException("词库 " + key + " 的键必须是字符串，实际为 '"
                        + entry.getKey() + "'：" + origin);
            }
            result.put(stringKey, entry.getValue());
        }
        return result;
    }

    private static List<String> readStrings(Object value, String key, String origin) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new WordBankLoadException("词库 " + key + " 必须是列表：" + origin);
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof String s)) {
                throw new WordBankLoadException("词库 " + key + " 只能包含字符串：" + origin);
            }
            result.add(s);
        }
        return result;
    }

    private static SensitiveType parseType(String typeName, String origin) {
        for (SensitiveType type : SensitiveType.values()) {
            if (type.name().equalsIgnoreCase(typeName)) {
                return type;
            }
        }
        throw new WordBankLoadException("词库出现未知敏感类型 '" + typeName + "'：" + origin
                + " 支持的类型：" + java.util.Arrays.toString(SensitiveType.values()));
    }
}

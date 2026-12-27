package com.sparrow.sensitivefilter.core.rule;

import com.sparrow.sensitivefilter.core.SensitiveType;
import com.sparrow.sensitivefilter.core.internal.TextNormalizer;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 敏感字段名匹配。
 *
 * <p>命中规则（按顺序）：
 * <ol>
 *   <li><b>全名相等</b>：规范化后的整个键名与词库条目相同（{@code apiKey}、{@code dbPassword}）；</li>
 *   <li><b>末位词相等</b>：切词后的最后一个词命中（{@code user_password} → password）；</li>
 *   <li><b>末尾词序列相等</b>：末位多个词拼起来命中多词词条（{@code Hai-Api-Key} → apikey、
 *       {@code Hai-user-name} → username）；</li>
 *   <li><b>中文后缀</b>：末位词为纯中文时，允许以词库条目结尾（{@code 用户密码} → 密码）。</li>
 * </ol>
 *
 * <p>刻意<b>不做</b>任意包含匹配：{@code passwordHash}、{@code passwordPolicy} 里的 password
 * 并不是密码本身，包含匹配会把它们一锅端 —— 误杀比漏杀更消耗使用者对工具的信任。
 * 末位词规则让"password 在末尾才算数"这条语义自然成立。
 *
 * <p>词条在构造期建索引：早期每次匹配都要遍历"类型 × 词条"两遍，词库变大后这条路径会随词条数线性变慢。
 * 索引只影响查找方式，命中语义与原来的"全名相等 → 末位词相等 → 中文后缀"完全一致。
 */
public final class FieldNameMatcher {

    private final Map<String, SensitiveType> byNormalizedName;
    /** 中文后缀匹配的候选集；只有末位词是纯中文时才会遍历。 */
    private final List<Map.Entry<String, SensitiveType>> allNames;
    private final Set<String> exemptFieldNames;
    private final Map<String, Integer> valueLimits;
    /** 与 {@link #valueLimits} 同键空间、但保留插入顺序的副本，供中文后缀遍历。 */
    private final List<Map.Entry<String, Integer>> allLimits;

    public FieldNameMatcher(WordBank wordBank) {
        // 键空间只有一种：normalizeFieldName。字段名与长度上限都按它建索引 ——
        // 早期上限按 normalizeForCompare 建索引（保留分隔符），于是词库写 set-cookie 时
        // setCookie= / set_cookie= 命中了敏感键、长度上限却静默失效，同一个词条两套口径。
        Map<String, SensitiveType> index = new HashMap<>();
        for (Map.Entry<SensitiveType, Set<String>> entry : wordBank.fields().entrySet()) {
            for (String name : entry.getValue()) {
                index.merge(TextNormalizer.normalizeFieldName(name), entry.getKey(), FieldNameMatcher::better);
            }
        }
        this.byNormalizedName = Map.copyOf(index);
        this.allNames = List.copyOf(index.entrySet());
        Set<String> exempt = new HashSet<>();
        wordBank.exemptFieldNames().forEach(name -> exempt.add(TextNormalizer.normalizeFieldName(name)));
        this.exemptFieldNames = Set.copyOf(exempt);
        Map<String, Integer> limits = new LinkedHashMap<>();
        wordBank.valueLimits().forEach((name, limit) ->
                limits.merge(TextNormalizer.normalizeFieldName(name), limit, Math::min));
        this.valueLimits = Map.copyOf(limits);
        this.allLimits = List.copyOf(limits.entrySet());
    }

    /**
     * 一个键的判定结果。
     *
     * @param type  命中的敏感类型；未命中为 {@code null}
     * @param limit 该键的取值长度上限；未配置为 {@link Integer#MAX_VALUE}
     */
    public record KeyDecision(SensitiveType type, int limit) {
    }

    /**
     * 一次给出类型与长度上限。
     *
     * <p>字段规则对每个敏感键既要类型又要上限；分成两次调用时，{@code tokenize} 与两次规范化
     * 会各算一遍 —— 键名匹配是热路径，同一个键算两遍纯属浪费。
     *
     * @param rawKey 原始键名
     * @return 判定结果
     */
    public KeyDecision decide(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return new KeyDecision(null, Integer.MAX_VALUE);
        }
        String normalizedFull = TextNormalizer.normalizeFieldName(rawKey);
        if (normalizedFull.isEmpty() || exemptFieldNames.contains(normalizedFull)) {
            return new KeyDecision(null, Integer.MAX_VALUE);
        }
        SensitiveType best = byNormalizedName.get(normalizedFull);
        int limit = valueLimits.getOrDefault(normalizedFull, Integer.MAX_VALUE);

        List<String> tokens = TextNormalizer.tokenize(rawKey);
        if (!tokens.isEmpty()) {
            String last = tokens.get(tokens.size() - 1);
            String normalizedLast = TextNormalizer.normalizeFieldName(last);
            if (!normalizedLast.isEmpty() && !exemptFieldNames.contains(normalizedLast)) {
                best = better(best, byNormalizedName.get(normalizedLast));
                limit = Math.min(limit, valueLimits.getOrDefault(normalizedLast, Integer.MAX_VALUE));
                // 中文复合键没有分隔符可切，只能按后缀匹配；
                // 仅对纯中文末位词开放，避免英文键退化成任意包含匹配。
                if (isAllHan(last)) {
                    for (Map.Entry<String, SensitiveType> entry : allNames) {
                        if (normalizedLast.endsWith(entry.getKey())) {
                            best = better(best, entry.getValue());
                        }
                    }
                    for (Map.Entry<String, Integer> entry : allLimits) {
                        if (normalizedLast.endsWith(entry.getKey())) {
                            limit = Math.min(limit, entry.getValue());
                        }
                    }
                }
            }
            // 末尾多词拼起来命中多词词条：Hai-Api-Key → apiKey、Hai-user-name → username。
            // 只在 ≥2 个词时做；单末位词已在上面处理，避免重复。词条内容仍只来自词库。
            for (int from = tokens.size() - 2; from >= 0; from--) {
                String joined = TextNormalizer.normalizeFieldName(String.join("", tokens.subList(from, tokens.size())));
                if (joined.isEmpty() || exemptFieldNames.contains(joined)) {
                    continue;
                }
                best = better(best, byNormalizedName.get(joined));
                limit = Math.min(limit, valueLimits.getOrDefault(joined, Integer.MAX_VALUE));
            }
        }
        return new KeyDecision(best, limit);
    }

    /**
     * 匹配字段名对应的敏感类型。
     *
     * @param rawKey 原始键名
     * @return 命中的类型；未命中返回 {@code null}
     */
    public SensitiveType match(String rawKey) {
        return decide(rawKey).type();
    }

    /**
     * 取该键对应的值长度上限。
     *
     * <p>与 {@link #match(String)} 同口径：全名、末位词、中文后缀都可能命中，
     * 多个词条给出不同上限时取<b>最严格</b>的那个 —— 放宽上限会多脱敏，
     * 而这里的上限来自使用方示例，宁严勿松。
     *
     * @param rawKey 原始键名
     * @return 最大长度；没有配置返回 {@link Integer#MAX_VALUE}
     */
    public int valueLimit(String rawKey) {
        return decide(rawKey).limit();
    }

    private static boolean isAllHan(String token) {
        for (int i = 0; i < token.length(); i++) {
            if (Character.UnicodeScript.of(token.charAt(i)) != Character.UnicodeScript.HAN) {
                return false;
            }
        }
        return !token.isEmpty();
    }

    private static SensitiveType better(SensitiveType current, SensitiveType candidate) {
        if (candidate == null) {
            return current;
        }
        if (current == null) {
            return candidate;
        }
        return candidate.priority() > current.priority() ? candidate : current;
    }
}

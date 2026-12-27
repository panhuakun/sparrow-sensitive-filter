package com.sparrow.sensitivefilter.core;

import com.sparrow.sensitivefilter.core.internal.RangeMerger;
import com.sparrow.sensitivefilter.core.internal.RedactionEngine;
import com.sparrow.sensitivefilter.core.internal.TextChunker;
import com.sparrow.sensitivefilter.core.rule.ContextRule;
import com.sparrow.sensitivefilter.core.rule.FieldRule;
import com.sparrow.sensitivefilter.core.rule.PatternRule;
import com.sparrow.sensitivefilter.core.rule.PersonNameRule;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 默认过滤器实现：汇总各规则命中 → 合并区间 → 统一替换。
 *
 * <p>检测器只负责"找到区间"，替换统一交给 {@link RedactionEngine}。让每个检测器各自改字符串，
 * 替换顺序会互相影响，症状是同一个敏感值有时被替换两次、有时只替换一半。
 */
public final class DefaultSensitiveContentFilter implements SensitiveContentFilter {

    /**
     * 内置规则 ID。
     *
     * <p>内置规则不走注册表（它们是内核的一部分，不是可插拔业务规则），所以"到底有几条内置规则"
     * 只能在这里声明一次 —— 启动自检打印它，免得日志里写死一个数字，加了规则却没人改日志。
     */
    public static final List<String> BUILT_IN_RULE_IDS = List.of(
            FieldRule.ID, PatternRule.ID, ContextRule.ID, PersonNameRule.ID);

    private final WordBank wordBank;
    private final SensitiveRuleRegistry registry;
    private final RedactionStrategy configuredStrategy;
    private final FilterOptions defaultOptions;

    /**
     * 内置规则只建一次。
     *
     * <p>规则本身无状态（正则与词库快照都不可变），每次请求重新构造纯属浪费；
     * 更麻烦的是"内置规则不进注册表"，于是它们既不出现在启动自检里、也无法被替换 ——
     * 集中在这里持有，至少让"内置规则有哪些"只有一个出处。
     */
    private final FieldRule fieldRule;
    private final PatternRule patternRule;
    private final ContextRule contextRule;
    private final PersonNameRule personNameRule;

    public DefaultSensitiveContentFilter(WordBank wordBank, SensitiveRuleRegistry registry,
                                         RedactionStrategy configuredStrategy) {
        this(wordBank, registry, configuredStrategy, FilterOptions.defaults());
    }

    public DefaultSensitiveContentFilter(WordBank wordBank, SensitiveRuleRegistry registry,
                                         RedactionStrategy configuredStrategy, FilterOptions defaultOptions) {
        // 初始化期能判定的缺失就别留到运行时：构造完才发现"没有词库/没有注册表"，
        // 症状会变成第一次过滤时的一句裸 NPE，排障时看不出是配置漏了。
        this.wordBank = require(wordBank, "词库");
        this.registry = require(registry, "规则注册表");
        this.configuredStrategy = configuredStrategy;
        this.defaultOptions = require(defaultOptions, "默认过滤选项");
        this.fieldRule = new FieldRule(wordBank);
        this.patternRule = new PatternRule(wordBank);
        this.contextRule = new ContextRule(wordBank);
        this.personNameRule = new PersonNameRule(wordBank);
    }

    private static <T> T require(T value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + "不能为空：缺少它时过滤器无法工作（配置缺失必须显式失败）");
        }
        return value;
    }

    @Override
    public String filter(String content) {
        return filterWithDetails(content, defaultOptions).content();
    }

    @Override
    public String filter(String content, FilterOptions options) {
        return filterWithDetails(content, options).content();
    }

    @Override
    public FilterResult filterWithDetails(String content) {
        return filterWithDetails(content, defaultOptions);
    }

    @Override
    public FilterResult filterWithDetails(String content, FilterOptions options) {
        if (options == null) {
            throw new IllegalArgumentException("过滤选项不能为空：请传 FilterOptions.defaults() 或显式构造");
        }
        if (content == null) {
            return FilterResult.untouched(null);
        }
        if (content.isEmpty()) {
            return FilterResult.untouched(content);
        }

        List<SensitiveMatch> matches = new ArrayList<>();
        Set<String> suspects = new LinkedHashSet<>();

        // 长文本按块扫描：单块送进规则的正则长度有界，语义由块边界与上下文重叠保证。
        // 命中按「起始位置属于哪一块」归属，所以跨块的行对不会在相邻两块里各记一次。
        for (TextChunker.Chunk chunk : TextChunker.split(content, options.maxLength())) {
            String slice = chunk.scanStart() == 0 && chunk.scanEnd() == content.length()
                    ? content
                    : content.substring(chunk.scanStart(), chunk.scanEnd());
            int coreStart = chunk.coreStart() - chunk.scanStart();
            int coreEnd = chunk.coreEnd() - chunk.scanStart();

            if (options.enableField()) {
                collectOwned(matches, detectSafely(fieldRule, slice), coreStart, coreEnd, chunk.scanStart());
            }
            if (options.enablePattern()) {
                collectOwned(matches, detectSafely(patternRule, slice), coreStart, coreEnd, chunk.scanStart());
            }
            if (options.enableContext()) {
                ContextRule.ScanResult scan = detectContextSafely(slice);
                collectOwned(matches, scan.matches(), coreStart, coreEnd, chunk.scanStart());
                suspects.addAll(scan.suspects());
                // 人名提示词归在上下文层：开关与 ContextRule 共用 enableContext，避免新增 API 选项。
                collectOwned(matches, detectSafely(personNameRule, slice), coreStart, coreEnd, chunk.scanStart());
            }
            for (SensitiveRule rule : registry.getRules()) {
                collectOwned(matches, detectSafely(rule, slice), coreStart, coreEnd, chunk.scanStart());
                if (rule instanceof SensitiveSuspectReporter reporter) {
                    suspects.addAll(reportSuspectsSafely(reporter, rule, slice));
                }
            }
        }

        // 豁免统一在一处判定：值本身命中豁免名单（如已打码的 ***）就不再脱敏，
        // 否则每个规则各判一次，改豁免口径时必然漏改某一处。
        // 豁免名单为空时整段跳过：否则每个命中都要先 substring 再规范化一遍。
        if (!wordBank.exemptValues().isEmpty()) {
            matches.removeIf(match -> wordBank.isExemptValue(content.substring(match.start(), match.end())));
        }

        Set<SensitiveType> types = new LinkedHashSet<>();
        Set<String> ruleIds = new LinkedHashSet<>();
        List<SensitiveMatch> merged = RangeMerger.merge(matches);
        if (merged.size() > FilterOptions.DEFAULT_MAX_MATCHES) {
            throw new SensitiveFilterExecutionException("单条命中区间数超过上限 "
                    + FilterOptions.DEFAULT_MAX_MATCHES + "：不截断，按过滤失败处理");
        }
        merged.forEach(match -> {
            types.add(match.type());
            ruleIds.add(match.ruleId());
        });

        if (!suspects.isEmpty() && options.fallback() == FallbackPolicy.BLOCK_RECORD) {
            // 识别不确定 + 兜底策略为屏蔽：整条替换掉，不让疑似记录混进导出文件
            return new FilterResult(options.replacement(), true, true, merged.size(),
                    types, ruleIds, List.copyOf(suspects));
        }

        RedactionStrategy strategy = configuredStrategy != null
                ? configuredStrategy
                : (matchedText, type) -> options.replacement();
        String redacted = RedactionEngine.redact(content, merged, strategy);

        return new FilterResult(redacted, !merged.isEmpty(), false, merged.size(),
                types, ruleIds, List.copyOf(suspects));
    }

    /**
     * 只收本块负责区间内起始的命中，并把下标平移回全文。
     *
     * <p>为什么不收起点落在上下文里的命中：同一命中会被相邻两块都看到，
     * 按起点归属才能保证每个命中只统计一次（合并阶段也不会留下两个来源）。
     *
     * @param target    全局命中收集器
     * @param detected  规则在扫描窗口内的产出（下标相对窗口）
     * @param coreStart 本块负责区间在窗口内的起点
     * @param coreEnd   本块负责区间在窗口内的终点
     * @param origin    窗口起点在全文中的下标
     */
    private static void collectOwned(List<SensitiveMatch> target, List<SensitiveMatch> detected,
                                     int coreStart, int coreEnd, int origin) {
        for (SensitiveMatch match : detected) {
            if (match.start() >= coreStart && match.start() < coreEnd) {
                target.add(new SensitiveMatch(match.start() + origin, match.end() + origin,
                        match.type(), match.ruleId(), match.priority()));
            }
        }
    }

    /**
     * 执行自定义规则，异常一律转成专用异常。
     *
     * <p>不允许把规则异常吞掉后继续 —— 那等于"这条规则没生效"，而调用方无从察觉。
     *
     * @param rule    规则
     * @param content 文本
     * @return 命中列表
     */
    private List<SensitiveMatch> detectSafely(SensitiveRule rule, String content) {
        try {
            // 校验与打优先级必须在同一个 try 里：规则返回的列表若含 null 元素，
            // 校验阶段的 NPE 会绕过异常转译，变成"程序 bug"而不是"过滤失败"。
            return withPriority(checked(rule.detect(content), rule.id(), content), rule);
        } catch (SensitiveFilterException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new SensitiveFilterExecutionException("规则执行异常：" + rule.id(), e);
        }
    }

    /**
     * 收集自定义规则的疑似项，异常同样转成专用异常。
     *
     * <p>疑似项收集是过滤链路的一部分：它抛出的异常若原样冒出去，症状与"检测器崩溃"一样，
     * 但调用方从异常类型上看不出来。同一层的 {@link #detectSafely} 怎么处理，这里就怎么处理。
     *
     * @param reporter 疑似项报告器
     * @param rule     产出它的规则
     * @param content  文本
     * @return 疑似项列表
     */
    private static List<String> reportSuspectsSafely(SensitiveSuspectReporter reporter, SensitiveRule rule,
                                                     String content) {
        try {
            List<String> reported = reporter.reportSuspects(content);
            if (reported == null) {
                throw new SensitiveFilterExecutionException("规则返回 null 而不是疑似列表：" + rule.id());
            }
            return reported;
        } catch (SensitiveFilterException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new SensitiveFilterExecutionException("规则执行异常：" + rule.id(), e);
        }
    }

    /**
     * 邻近规则：一次扫描同时拿到命中与疑似项。
     *
     * <p>内置规则也走同一层异常转译 —— 早期它们直接调用，规则内部抛出的
     * {@link IllegalArgumentException}（例如零长区间）会原样冒出去，调用方
     * {@code catch SensitiveFilterException} 兜不住。
     *
     * @param content 文本
     * @return 命中与疑似项
     */
    private ContextRule.ScanResult detectContextSafely(String content) {
        try {
            ContextRule.ScanResult scan = contextRule.detectWithSuspects(content);
            if (scan == null) {
                throw new SensitiveFilterExecutionException("规则返回 null 而不是扫描结果：" + contextRule.id());
            }
            List<SensitiveMatch> tagged = withPriority(
                    checked(scan.matches(), contextRule.id(), content), contextRule);
            return new ContextRule.ScanResult(tagged, scan.suspects());
        } catch (SensitiveFilterException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new SensitiveFilterExecutionException("规则执行异常：" + contextRule.id(), e);
        }
    }

    /**
     * 给命中打上规则的优先级。
     *
     * <p>规则自己不可能知道"合并阶段会怎么用它"，所以由这里补：合并只拿到命中列表，
     * 不补的话 {@link SensitiveRule#priority()} 就是一条配了不生效的死契约。
     *
     * <p>规则<b>没有显式声明</b>优先级时（{@code priority() == type().priority()}，即走了接口默认实现），
     * 保留命中自带的类型优先级 —— 内置规则产出的类型是具体的（PASSWORD / TOKEN…），
     * 用规则级那层粗粒度值（CUSTOM=10）覆盖它，会让日志与统计里的优先级失去意义。
     *
     * @param detected 规则产出
     * @param rule     产出它的规则
     * @return 带优先级的命中（无需调整时原样返回，不额外分配）
     */
    private static List<SensitiveMatch> withPriority(List<SensitiveMatch> detected, SensitiveRule rule) {
        int declared = rule.priority();
        if (declared == rule.type().priority()) {
            return detected;
        }
        List<SensitiveMatch> result = new ArrayList<>(detected.size());
        for (SensitiveMatch match : detected) {
            result.add(new SensitiveMatch(match.start(), match.end(), match.type(), match.ruleId(), declared));
        }
        return result;
    }

    /**
     * 校验规则产出的区间必须落在原文内。
     *
     * <p>不校验的后果不是"抛个下标越界"那么简单：异常会从 {@code substring} 里冒出来，
     * 类型是 {@link StringIndexOutOfBoundsException} —— 调用方 catch {@link SensitiveFilterException}
     * 兜不住，等于把"过滤失败"伪装成"程序 bug"。越界区间也绝不能被静默丢弃，
     * 那会把一段可能含敏感内容的数据原样导出。
     *
     * @param detected 规则产出
     * @param ruleId   规则 ID
     * @param content  原文
     * @return 原样返回，便于链式调用
     */
    private static List<SensitiveMatch> checked(List<SensitiveMatch> detected, String ruleId, String content) {
        if (detected == null) {
            throw new SensitiveFilterExecutionException("规则返回 null 而不是空列表：" + ruleId);
        }
        for (SensitiveMatch match : detected) {
            if (match == null) {
                throw new SensitiveFilterExecutionException("规则 " + ruleId
                        + " 返回了 null 命中元素（列表里不能有 null，否则会让程序 bug 伪装成过滤失败）");
            }
            if (match.end() > content.length()) {
                throw new SensitiveFilterExecutionException("规则 " + ruleId + " 返回越界区间 ["
                        + match.start() + ", " + match.end() + ")，原文长度 " + content.length());
            }
        }
        return detected;
    }
}

package com.sparrow.sensitivefilter.core;

import com.sparrow.sensitivefilter.core.registry.DefaultSensitiveRuleRegistry;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import com.sparrow.sensitivefilter.core.wordbank.WordBankLoader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 敏感内容过滤的统一入口。
 *
 * <p>业务侧只认这一个接口：同步调用、HTTP 端点、批处理导出都走同一套判定与替换，
 * 不会出现"同一段文本在不同入口判定结果不同"。
 */
public interface SensitiveContentFilter {

    /**
     * 使用默认选项过滤文本。
     *
     * @param content 原始文本；{@code null} 返回 {@code null}
     * @return 脱敏后的文本
     */
    String filter(String content);

    /**
     * 使用指定选项过滤文本。
     *
     * @param content 原始文本；{@code null} 返回 {@code null}
     * @param options 过滤选项
     * @return 脱敏后的文本
     */
    String filter(String content, FilterOptions options);

    /**
     * 过滤文本并返回统计结果。
     *
     * @param content 原始文本
     * @return 过滤结果，不含任何命中原文
     */
    FilterResult filterWithDetails(String content);

    /**
     * 过滤文本并返回统计结果，同时使用指定选项。
     *
     * @param content 原始文本
     * @param options 过滤选项
     * @return 过滤结果，不含任何命中原文
     */
    FilterResult filterWithDetails(String content, FilterOptions options);

    /**
     * 创建使用内置默认词库的实例（不依赖 Spring 容器）。
     *
     * @return 过滤器实例
     */
    static SensitiveContentFilter createDefault() {
        return builder()
                .wordBank(WordBankLoader.loadFromClasspath(WordBankLoader.DEFAULT_CLASSPATH_LOCATION))
                .build();
    }

    /**
     * 构造过滤器。
     *
     * @return 构造器
     */
    static Builder builder() {
        return new DefaultSensitiveContentFilter.BuilderImpl();
    }

    /**
     * 过滤器构造器。
     */
    interface Builder {

        /**
         * 指定词库。
         *
         * @param wordBank 词库
         * @return 构造器
         */
        Builder wordBank(WordBank wordBank);

        /**
         * 注册自定义规则。
         *
         * @param rule 规则
         * @return 构造器
         */
        Builder addRule(SensitiveRule rule);

        /**
         * 批量注册自定义规则。
         *
         * @param rules 规则集合
         * @return 构造器
         */
        Builder addRules(Collection<SensitiveRule> rules);

        /**
         * 指定脱敏策略。
         *
         * @param strategy 脱敏策略
         * @return 构造器
         */
        Builder redactionStrategy(RedactionStrategy strategy);

        /**
         * 指定默认选项（不传 options 调用时生效）。
         *
         * @param options 默认选项
         * @return 构造器
         */
        Builder defaultOptions(FilterOptions options);

        /**
         * 构建过滤器。
         *
         * @return 过滤器
         */
        SensitiveContentFilter build();
    }

    /**
     * 默认构造器实现。
     *
     * <p>放在接口的默认方法里是为了让"普通 Java 工程"只依赖一个接口就能构造实例，
     * 不必认识实现类。
     */
    final class BuilderImpl implements Builder {

        private WordBank wordBank;
        private final List<SensitiveRule> rules = new ArrayList<>();
        private RedactionStrategy strategy;
        private FilterOptions defaultOptions = FilterOptions.defaults();

        @Override
        public Builder wordBank(WordBank wordBank) {
            this.wordBank = wordBank;
            return this;
        }

        @Override
        public Builder addRule(SensitiveRule rule) {
            this.rules.add(rule);
            return this;
        }

        @Override
        public Builder addRules(Collection<SensitiveRule> rules) {
            this.rules.addAll(rules);
            return this;
        }

        @Override
        public Builder redactionStrategy(RedactionStrategy strategy) {
            this.strategy = strategy;
            return this;
        }

        @Override
        public Builder defaultOptions(FilterOptions options) {
            this.defaultOptions = options;
            return this;
        }

        @Override
        public SensitiveContentFilter build() {
            if (wordBank == null) {
                throw new IllegalStateException("必须指定词库：没有词库的过滤器等于什么都不脱敏");
            }
            DefaultSensitiveRuleRegistry registry = new DefaultSensitiveRuleRegistry();
            registry.registerAll(rules);
            return new DefaultSensitiveContentFilter(wordBank, registry, strategy, defaultOptions);
        }
    }
}

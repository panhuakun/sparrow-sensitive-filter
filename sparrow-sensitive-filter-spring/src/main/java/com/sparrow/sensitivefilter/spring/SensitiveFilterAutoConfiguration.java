package com.sparrow.sensitivefilter.spring;

import com.sparrow.sensitivefilter.core.DefaultSensitiveContentFilter;
import com.sparrow.sensitivefilter.core.FilterOptions;
import com.sparrow.sensitivefilter.core.RedactionStrategy;
import com.sparrow.sensitivefilter.core.SensitiveContentFilter;
import com.sparrow.sensitivefilter.core.SensitiveRule;
import com.sparrow.sensitivefilter.core.SensitiveRuleRegistry;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import com.sparrow.sensitivefilter.core.wordbank.WordBankLoader;
import java.nio.file.Path;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 组件自动配置。
 *
 * <p>只做 Spring 适配：配置绑定、Bean 注册、把容器里的自定义规则接进内核。
 * 任何检测与脱敏逻辑都不在这里 —— 那些是内核的职责，Spring 侧再写一份必然漂移。
 */
@AutoConfiguration
@EnableConfigurationProperties(SensitiveFilterProperties.class)
@ConditionalOnProperty(prefix = "sparrow.sensitive-filter", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class SensitiveFilterAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(SensitiveFilterAutoConfiguration.class);

    /**
     * 词库加载：支持 classpath 与外部文件两种位置。
     *
     * @param location 词库位置
     * @return 词库
     */
    static WordBank loadWordBank(String location) {
        if (location == null || location.isBlank()) {
            throw new IllegalStateException("词库位置不能为空：没有词库的过滤器等于什么都不脱敏");
        }
        if (location.startsWith("file:")) {
            return WordBankLoader.loadFromFile(Path.of(location.substring("file:".length())));
        }
        if (location.startsWith("classpath:")) {
            return WordBankLoader.loadFromClasspath(location);
        }
        // 裸绝对路径按文件系统解析：否则 /etc/wordbank.yml 会被当成 classpath，
        // 报"文件不存在"时使用者完全看不出解析方式选错了。
        Path path = Path.of(location);
        if (path.isAbsolute()) {
            return WordBankLoader.loadFromFile(path);
        }
        return WordBankLoader.loadFromClasspath(location);
    }

    /**
     * 规则注册表：容器里的规则延迟加载，避免静默漏注册。
     *
     * @param provider 容器里的规则提供器
     * @return 注册表
     */
    @Bean
    @ConditionalOnMissingBean(SensitiveRuleRegistry.class)
    public SpringRuleRegistry sensitiveRuleRegistry(ObjectProvider<SensitiveRule> provider) {
        return new SpringRuleRegistry(provider);
    }

    /**
     * 显式注册入口。
     *
     * @param registry 注册表
     * @return 注册器
     */
    @Bean
    @ConditionalOnMissingBean
    public SensitiveRuleRegistrar sensitiveRuleRegistrar(SensitiveRuleRegistry registry) {
        return new SensitiveRuleRegistrar(registry);
    }

    /**
     * 词库：独立成 Bean，既能让宿主工程直接注入，也能用同类型 Bean 整体替换。
     *
     * <p>加载失败一律在启动期抛出 —— 词库位置写错却"用了默认词库继续跑"，
     * 结果就是"以为在用自己的词库"，而日志里没有任何异常。
     *
     * @param properties 配置
     * @return 词库
     */
    @Bean
    @ConditionalOnMissingBean
    public WordBank sensitiveWordBank(SensitiveFilterProperties properties) {
        return loadWordBank(properties.wordbank().location());
    }

    /**
     * 过滤器本体。
     *
     * <p>{@link RedactionStrategy} 从容器取：业务声明了 Bean 却不生效，正是“配了不生效”的典型症状。
     * 容器里有多个策略时 {@code getIfAvailable()} 会响亮失败，不替使用者随便挑一个。
     *
     * @param wordBank         词库
     * @param registry         规则注册表
     * @param properties       配置
     * @param redactionStrategy 脱敏策略提供器（可为空）
     * @return 过滤器
     */
    @Bean
    @ConditionalOnMissingBean
    public SensitiveContentFilter sensitiveContentFilter(WordBank wordBank,
                                                          SensitiveRuleRegistry registry,
                                                          SensitiveFilterProperties properties,
                                                          ObjectProvider<RedactionStrategy> redactionStrategy) {
        return new DefaultSensitiveContentFilter(wordBank, registry,
                redactionStrategy.getIfAvailable(), toFilterOptions(properties));
    }

    /**
     * 启动自检：把"用的是哪个词库、装了几条规则"打印出来。
     *
     * <p>没有这条日志，规则漏注册与"词库位置配错、回落到默认词库"都是查不出来的 ——
     * 症状是"过滤没按预期生效"，但没有任何报错。
     *
     * @param registry   规则注册表
     * @param wordBank   词库
     * @param properties 配置
     * @return 启动回调
     */
    @Bean
    public ApplicationRunner sensitiveFilterStartupLogger(SensitiveRuleRegistry registry, WordBank wordBank,
                                                          SensitiveFilterProperties properties,
                                                          ObjectProvider<SensitiveRule> containerRules) {
        return args -> {
            // 只有本组件提供的注册表需要"把容器 Bean 读进来"这一步；宿主整体替换注册表时由它自己负责。
            var rules = registry instanceof SpringRuleRegistry springRegistry
                    ? springRegistry.loadContainerRules()
                    : registry.getRules();
            if (!(registry instanceof SpringRuleRegistry) && containerRules.orderedStream().findAny().isPresent()) {
                // 宿主自带注册表 + 容器里有 SensitiveRule Bean：组件的自动接入路径被 @ConditionalOnMissingBean
                // 跳过，这些规则不会生效。只打 INFO 的话，"自定义规则 0 条"看不出是漏注册还是本来就没有。
                log.warn("容器里存在 SensitiveRule Bean，但规则注册表由宿主提供（{}），"
                        + "组件不会自动接入这些规则；请自行注册，否则它们静默不生效", registry.getClass().getName());
            }
            log.info("敏感内容过滤组件已就绪：词库 {}（version={}，字段 {} 项，提示词 {} 项，紧邻提示词 {} 项，格式类 {} 种）",
                    properties.wordbank().location(), wordBank.version(), wordBank.allFieldNames().size(),
                    wordBank.contextHints().values().stream().mapToInt(Set::size).sum(),
                    wordBank.adjacentHints().values().stream().mapToInt(Set::size).sum(),
                    wordBank.enabledPatterns().size());
            log.info("内置规则 {} 条 {}；自定义规则 {} 条 {}",
                    DefaultSensitiveContentFilter.BUILT_IN_RULE_IDS.size(),
                    DefaultSensitiveContentFilter.BUILT_IN_RULE_IDS,
                    rules.size(), rules.stream().map(SensitiveRule::id).toList());
        };
    }

    /**
     * 配置 → 过滤选项。
     *
     * @param properties 配置
     * @return 过滤选项
     */
    static FilterOptions toFilterOptions(SensitiveFilterProperties properties) {
        var detectors = properties.detectors();
        return new FilterOptions(
                properties.replacement(),
                detectors.field(),
                detectors.pattern(),
                detectors.context(),
                properties.maxLength(),
                properties.fallback());
    }
}

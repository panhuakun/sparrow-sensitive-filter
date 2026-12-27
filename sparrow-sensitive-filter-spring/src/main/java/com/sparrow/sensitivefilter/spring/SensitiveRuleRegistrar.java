package com.sparrow.sensitivefilter.spring;

import com.sparrow.sensitivefilter.core.SensitiveRule;
import com.sparrow.sensitivefilter.core.SensitiveRuleRegistry;

/**
 * 业务自定义规则的显式注册入口。
 *
 * <p>给不适合走 Spring Bean 的场景用（例如规则需要运行时参数、要按条件动态构造）。
 * 容器里的 {@link SensitiveRule} Bean 由自动配置自动接入，不需要在这里重复登记。
 *
 * <p>依赖接口而不是 {@link SpringRuleRegistry}：宿主整体替换规则注册表时，这个入口仍应可用。
 */
public final class SensitiveRuleRegistrar {

    private final SensitiveRuleRegistry registry;

    public SensitiveRuleRegistrar(SensitiveRuleRegistry registry) {
        this.registry = registry;
    }

    /**
     * 注册一条自定义规则。
     *
     * @param rule 规则
     */
    public void register(SensitiveRule rule) {
        registry.register(rule);
    }
}

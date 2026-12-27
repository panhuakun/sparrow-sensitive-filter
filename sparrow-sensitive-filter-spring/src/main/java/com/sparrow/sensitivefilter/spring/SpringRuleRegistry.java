package com.sparrow.sensitivefilter.spring;

import com.sparrow.sensitivefilter.core.SensitiveRule;
import com.sparrow.sensitivefilter.core.SensitiveRuleRegistry;
import com.sparrow.sensitivefilter.core.registry.DefaultSensitiveRuleRegistry;
import java.util.Collection;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 规则注册表：把 Spring 容器里的规则接进内核。
 *
 * <p><b>为什么必须延迟加载</b>：在自动配置里直接 {@code objectProvider.orderedStream().forEach(...)}
 * 会踩一个不报错的坑 —— 自动配置执行时，业务规则 Bean 可能还没实例化（{@code @Lazy}、
 * 条件装配、后置 Bean 都会这样），于是规则被<b>静默漏注册</b>。症状是"规则明明
 * {@code @Component} 了却不生效"，而且没有任何报错。
 *
 * <p>这里改成：第一次真正用到规则集合时才解析容器 Bean，此后固化。
 * 无论业务 Bean 什么时候就绪，规则都一定进得来。
 *
 * <p>存储与并发语义直接复用内核的 {@link DefaultSensitiveRuleRegistry}：早期这里复制了一份
 * 注册/注销逻辑，结果两边的异常类型与空值校验悄悄漂移了。这里只保留"什么时候把容器 Bean 读进来"，
 * 其余只有一份实现。
 */
public final class SpringRuleRegistry implements SensitiveRuleRegistry {

    private final DefaultSensitiveRuleRegistry delegate = new DefaultSensitiveRuleRegistry();
    private final ObjectProvider<SensitiveRule> provider;
    private volatile boolean containerLoaded;
    /**
     * 容器规则加载失败的原因。
     *
     * <p>不记住它的话，第二次 {@code getRules()} 会重新走一遍注册：前一次已经注册成功的规则
     * 这次会报"规则 ID 重复"，把真正的冲突原因（某条规则占用了内置 ID）盖掉 —— 排障时看到的是
     * 一个误导性的错误。
     */
    private volatile RuntimeException loadFailure;

    public SpringRuleRegistry(ObjectProvider<SensitiveRule> provider) {
        this.provider = provider;
    }

    @Override
    public void register(SensitiveRule rule) {
        delegate.register(rule);
    }

    @Override
    public boolean unregister(String ruleId) {
        return delegate.unregister(ruleId);
    }

    @Override
    public Collection<SensitiveRule> getRules() {
        // 快路径不能省：getRules 在每次过滤时都会被调用，已加载后还进 synchronized
        // 会让所有请求在同一个 monitor 上串行一小段。
        if (!containerLoaded) {
            loadContainerRules();
        }
        return delegate.getRules();
    }

    /**
     * 容器规则是否已经成功加载。
     *
     * @return 是否已加载
     */
    public boolean isContainerLoaded() {
        return containerLoaded;
    }

    /**
     * 主动触发容器规则加载（启动自检用）。
     *
     * @return 已加载的规则集合
     */
    public Collection<SensitiveRule> loadContainerRules() {
        synchronized (this) {
            if (!containerLoaded) {
                if (loadFailure != null) {
                    throw loadFailure;
                }
                try {
                    provider.orderedStream().forEach(delegate::register);
                } catch (RuntimeException e) {
                    loadFailure = e;
                    throw e;
                }
                containerLoaded = true;
            }
        }
        return delegate.getRules();
    }
}

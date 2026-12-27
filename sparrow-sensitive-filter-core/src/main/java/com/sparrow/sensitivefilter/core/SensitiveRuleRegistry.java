package com.sparrow.sensitivefilter.core;

import java.util.Collection;

/**
 * 规则注册中心。
 *
 * <p>实现必须保证：过滤进行中看到的规则集合是<b>一致快照</b> —— 运行期更新规则时用原子替换
 * 整个快照的方式，而不是就地修改集合，否则并发过滤会读到"改了一半"的规则集。
 */
public interface SensitiveRuleRegistry {

    /**
     * 注册一条规则。
     *
     * <p>重复 ID 的处理由实现决定：默认启动失败；可显式配置为覆盖。
     *
     * @param rule 规则
     */
    void register(SensitiveRule rule);

    /**
     * 注销一条规则。
     *
     * @param ruleId 规则 ID
     * @return 是否确实移除了该规则
     */
    boolean unregister(String ruleId);

    /**
     * 取当前规则快照。
     *
     * @return 不可变规则集合
     */
    Collection<SensitiveRule> getRules();
}

package com.sparrow.sensitivefilter.core.registry;

import com.sparrow.sensitivefilter.core.DefaultSensitiveContentFilter;
import com.sparrow.sensitivefilter.core.SensitiveFilterExecutionException;
import com.sparrow.sensitivefilter.core.SensitiveRule;
import com.sparrow.sensitivefilter.core.SensitiveRuleRegistry;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 默认规则注册中心。
 *
 * <p>用 {@link AtomicReference} 持有整张规则表：注册/注销 = 原子替换整张表。
 * 过滤过程中读到的永远是某个时刻的完整快照，不会读到"改了一半"的规则集。
 *
 * <p>重复规则 ID 默认<b>抛错</b>：静默覆盖会让"我配的规则没生效"变成无从查证的事。
 * 内置规则不在注册表里，但它们的 ID 仍然保留 —— 自定义规则占用同名 ID 会直接失败，
 * 否则统计与合并取舍里会出现两个同名来源。
 */
public final class DefaultSensitiveRuleRegistry implements SensitiveRuleRegistry {

    private final AtomicReference<Map<String, SensitiveRule>> rules = new AtomicReference<>(Map.of());
    private final Set<String> reservedIds;

    public DefaultSensitiveRuleRegistry() {
        this(DefaultSensitiveContentFilter.BUILT_IN_RULE_IDS);
    }

    /**
     * @param reservedIds 保留 ID（通常是内置规则 ID）；注册这些 ID 会直接失败
     */
    public DefaultSensitiveRuleRegistry(Collection<String> reservedIds) {
        this.reservedIds = reservedIds == null ? Set.of() : Set.copyOf(reservedIds);
    }

    @Override
    public void register(SensitiveRule rule) {
        if (rule == null) {
            throw new SensitiveFilterExecutionException("规则不能为空");
        }
        String id = rule.id();
        if (id == null || id.isBlank()) {
            throw new SensitiveFilterExecutionException("规则 ID 不能为空");
        }
        // 内置规则不在注册表里（它们是内核的一部分），但 ID 仍然全局唯一：
        // 自定义规则占用 field-name 时若不报错，统计与合并取舍都会出现两个同名来源。
        if (reservedIds.contains(id)) {
            throw new SensitiveFilterExecutionException("规则 ID 与内置规则冲突：" + id + "（内置规则 ID 保留）");
        }
        rules.updateAndGet(current -> {
            if (current.containsKey(id)) {
                throw new SensitiveFilterExecutionException("规则 ID 重复：" + id + "（不静默覆盖，请改 ID 或先注销）");
            }
            Map<String, SensitiveRule> next = new LinkedHashMap<>(current);
            next.put(id, rule);
            // 不用 Map.copyOf：它不保证迭代顺序，注册顺序与启动自检顺序会变得不可预期
            return Collections.unmodifiableMap(next);
        });
    }

    /**
     * 批量注册规则。
     *
     * @param toRegister 待注册规则
     */
    public void registerAll(Collection<SensitiveRule> toRegister) {
        toRegister.forEach(this::register);
    }

    @Override
    public boolean unregister(String ruleId) {
        if (ruleId == null) {
            return false;
        }
        AtomicBoolean removed = new AtomicBoolean(false);
        rules.updateAndGet(current -> {
            if (!current.containsKey(ruleId)) {
                return current;
            }
            removed.set(true);
            Map<String, SensitiveRule> next = new LinkedHashMap<>(current);
            next.remove(ruleId);
            return Collections.unmodifiableMap(next);
        });
        return removed.get();
    }

    @Override
    public Collection<SensitiveRule> getRules() {
        return rules.get().values();
    }
}

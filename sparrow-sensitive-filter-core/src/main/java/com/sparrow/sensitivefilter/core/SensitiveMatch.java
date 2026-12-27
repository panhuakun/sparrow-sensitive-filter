package com.sparrow.sensitivefilter.core;

/**
 * 一处命中：区间 + 类型 + 规则标识 + 规则级优先级。
 *
 * <p>区间为 Java {@link String} 的 UTF-16 索引，必须落在原始输入内。检测器返回的区间若越界，
 * 不是"忽略后继续"，而是过滤失败 —— 静默丢弃一个越界区间，等于把一段可能含敏感内容的数据
 * 原样导出。
 *
 * <p>{@code priority} 必须跟着命中一起走：合并阶段只拿得到命中列表，拿不到产出它的规则。
 * 早期版本没带这个值，于是 {@link SensitiveRule#priority()} 写多少都不生效 ——
 * 一个"配了没用"的契约比没有这个契约更糟。
 *
 * @param start    起始下标（含）
 * @param end      结束下标（不含）
 * @param type     敏感类型
 * @param ruleId   命中规则 ID，全局唯一，用于统计与排障
 * @param priority 规则级优先级，越大越优先；无显式声明时等于 {@link SensitiveType#priority()}
 */
public record SensitiveMatch(int start, int end, SensitiveType type, String ruleId, int priority) {

    /**
     * 以类型优先级作为规则级优先级的便捷构造。
     *
     * @param start  起始下标（含）
     * @param end    结束下标（不含）
     * @param type   敏感类型
     * @param ruleId 命中规则 ID
     */
    public SensitiveMatch(int start, int end, SensitiveType type, String ruleId) {
        this(start, end, type, ruleId, type == null ? 0 : type.priority());
    }

    public SensitiveMatch {
        if (start < 0 || end <= start) {
            throw new IllegalArgumentException("命中区间非法：start=" + start + ", end=" + end);
        }
        if (type == null) {
            throw new IllegalArgumentException("命中类型不能为空");
        }
        if (ruleId == null || ruleId.isBlank()) {
            throw new IllegalArgumentException("命中规则 ID 不能为空");
        }
    }
}

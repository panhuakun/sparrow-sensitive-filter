package com.sparrow.sensitivefilter.core;

import java.util.List;

/**
 * 规则的唯一 SPI：内置规则与业务自定义规则实现同一个接口，走同一个注册中心。
 *
 * <p>刻意不保留第二个功能重叠的"检测器接口" —— 两套注册入口必然漂移，症状是
 * "同一段文本在不同入口判定结果不同"，而这种差异从报错里反推不出来。
 *
 * <p><b>实现约束</b>：
 * <ul>
 *   <li>实现必须<b>线程安全且无状态</b>：同一个实例会被并发调用；</li>
 *   <li>检测不得修改入参；</li>
 *   <li>返回的区间必须落在原文内，非法区间会被上层判定为过滤失败。</li>
 * </ul>
 */
public interface SensitiveRule {

    /**
     * 规则 ID，全局唯一。重复 ID 默认导致启动失败，不允许静默覆盖 —— 静默覆盖会让
     * "我配的规则没生效"变成一件无从查证的事。
     *
     * @return 规则 ID
     */
    String id();

    /**
     * 该规则产出的命中类型。
     *
     * @return 敏感类型
     */
    SensitiveType type();

    /**
     * 合并冲突时的规则优先级，数值越大越优先。默认实现返回 {@link SensitiveType#priority()}。
     *
     * <p>过滤器会把这里的值带进 {@link SensitiveMatch#priority()}，合并时<b>先比它、再比类型优先级</b>。
     * 不覆写就等于"按类型优先级"，覆写即可让自定义规则压过内置规则。
     *
     * @return 优先级
     */
    default int priority() {
        return type().priority();
    }

    /**
     * 在文本中查找命中。
     *
     * @param content 待检测文本，不会被修改
     * @return 命中列表，无命中返回空列表
     */
    List<SensitiveMatch> detect(String content);
}

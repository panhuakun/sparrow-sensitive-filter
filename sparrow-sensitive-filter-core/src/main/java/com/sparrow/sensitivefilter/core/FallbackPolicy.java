package com.sparrow.sensitivefilter.core;

/**
 * 识别不确定时的兜底策略。
 *
 * <p>注意它与 fail-closed 是<b>两件事</b>：
 * <ul>
 *   <li>fail-closed 管的是<b>处理失败</b>（检测器异常、词库不可用、区间非法）—— 一律抛错中止，绝不返回原文；</li>
 *   <li>兜底管的是<b>识别不确定</b>（出现了敏感提示词但定位不到值）—— 放行还是屏蔽，是产品取舍。</li>
 * </ul>
 * 人已拍板"尽量识别、不承诺 100%"，因此默认 {@link #MARK_AND_PASS}：放行但留下痕迹，
 * 让导出链路能把疑似记录挑出来人工复核，而不是默默丢进导出文件。
 */
public enum FallbackPolicy {

    /** 标记疑似并放行原文（疑似项写入 {@link FilterResult#suspects()}）。 */
    MARK_AND_PASS,

    /** 整条记录屏蔽（内容整体替换，{@link FilterResult#blocked()} 为 {@code true}）。 */
    BLOCK_RECORD
}

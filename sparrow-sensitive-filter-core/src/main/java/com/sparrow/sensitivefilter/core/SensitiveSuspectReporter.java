package com.sparrow.sensitivefilter.core;

/**
 * 可选能力接口：规则能报告"疑似存在但没能定位到值"的提示词。
 *
 * <p>这不是第二条规则注册路径 —— 规则仍然只通过 {@link SensitiveRule} 注册。
 * 它只是让某些规则（目前是邻近判定）能额外交出一份"我看到了提示词，但没敢动"的清单，
 * 供导出链路挑出疑似记录人工复核。
 *
 * <p>为什么要有它：漏杀无法完全靠规则消除。与其让"提示词出现了但值没被脱敏"这件事
 * 悄无声息，不如显式记一笔，让调用方知道哪些记录值得再看一眼。
 */
public interface SensitiveSuspectReporter {

    /**
     * 报告疑似项。
     *
     * @param content 待检测文本
     * @return 疑似项标签（如敏感类型名），<b>不含任何原文片段</b>
     */
    java.util.List<String> reportSuspects(String content);
}

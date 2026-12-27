package com.sparrow.sensitivefilter.start;

import java.util.List;

/**
 * 本地端点的入参校验。
 *
 * <p>内核的 {@code max-length} 是<b>分块大小</b>而不是输入上限（超过它会在行首自动分块），
 * 所以端点必须自己有上限：否则一个 50MB 的 JSON body 会先被 Jackson 全量绑定成字符串，
 * 再在 Tomcat 工作线程上同步扫描，堆上同时留着原文与脱敏结果。
 *
 * <p>这两个上限只服务本地联调（{@code server.address=127.0.0.1}），不是对外 API 契约。
 */
final class RequestLimits {

    /** 单条文本的字符数上限。 */
    static final int MAX_CONTENT_LENGTH = 1 << 20;

    /** 批量请求的条数上限。 */
    static final int MAX_BATCH_SIZE = 1000;

    private RequestLimits() {
    }

    /**
     * 校验单条文本。
     *
     * @param content 文本
     */
    static void requireContent(String content) {
        if (content == null) {
            throw new InvalidFilterRequestException("content 不能为空");
        }
        if (content.length() > MAX_CONTENT_LENGTH) {
            throw new InvalidFilterRequestException(
                    "content 超过长度上限 " + MAX_CONTENT_LENGTH + " 字符");
        }
    }

    /**
     * 校验批量文本。
     *
     * @param contents 文本列表
     */
    static void requireContents(List<String> contents) {
        if (contents == null) {
            throw new InvalidFilterRequestException("contents 不能为空");
        }
        if (contents.size() > MAX_BATCH_SIZE) {
            throw new InvalidFilterRequestException("contents 条数超过上限 " + MAX_BATCH_SIZE);
        }
        for (String content : contents) {
            // null 元素会变成空行静默进导出文件：必须显式拒绝
            requireContent(content);
        }
    }
}

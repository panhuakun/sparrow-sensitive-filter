package com.sparrow.sensitivefilter.start;

/**
 * 请求参数非法（本地端点专用）。
 *
 * <p>为什么不用 {@link IllegalArgumentException}：过滤链路内部也会抛 IAE（规则产出的区间非法、
 * 宿主自定义的 {@code RedactionStrategy} 抛错），用裸 IAE 做参数校验时，
 * 异常处理器分不清"调用方传错了"与"服务端过滤失败"，会把内部失败伪装成 400 ——
 * 调用方以为是自己请求有问题，不会去查服务端日志。
 */
public class InvalidFilterRequestException extends RuntimeException {

    /**
     * @param message 面向调用方的说明（不含原文）
     */
    public InvalidFilterRequestException(String message) {
        super(message);
    }
}

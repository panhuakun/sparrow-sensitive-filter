package com.sparrow.sensitivefilter.start;

import com.sparrow.sensitivefilter.core.SensitiveFilterException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 本地端点的异常 → HTTP 状态码映射。
 *
 * <p>只服务于 start 工程（本地联调）。没有这层映射时，过滤失败会变成 500 + 堆栈：
 * 调用方分不清"过滤失败，必须中止输出"与"程序 bug"，前者绝不能降级为返回原文。
 *
 * <p>响应体<b>不回显异常消息</b>：异常消息里虽然约定不含原文，但把内部规则 ID 与
 * 边界信息暴露给调用方没有收益，排障看服务端日志更直接。
 *
 * <p>作用范围收窄到本模块的两个 Controller：不收窄的话，宿主自己的 Controller 抛出的
 * {@link IllegalArgumentException} 也会被改写成这里的 ProblemDetail。
 */
@RestControllerAdvice(assignableTypes = {SensitiveFilterController.class, CsvExportController.class})
public class FilterExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(FilterExceptionHandler.class);

    /**
     * 过滤失败 → 500：必须中止，绝不返回原文。
     *
     * @param e 过滤异常
     * @return 问题详情
     */
    @ExceptionHandler(SensitiveFilterException.class)
    public ProblemDetail handleFilterFailure(SensitiveFilterException e) {
        log.error("敏感内容过滤失败，已中止输出", e);
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "过滤失败，已中止输出（不会返回原文）");
        detail.setTitle("过滤失败");
        return detail;
    }

    /**
     * 入参非法 → 400。
     *
     * <p>只认专用异常类型：过滤链路内部抛出的 {@link IllegalArgumentException}（区间非法、
     * 宿主自定义脱敏策略抛错）不能被当成"调用方传错了"，那会让真正的服务端失败伪装成 400。
     *
     * @param e 参数异常
     * @return 问题详情
     */
    @ExceptionHandler(InvalidFilterRequestException.class)
    public ProblemDetail handleBadRequest(InvalidFilterRequestException e) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        detail.setTitle("请求参数非法");
        return detail;
    }

    /**
     * 请求体不是合法 JSON → 400，且与其它 400 同一形状（按 title 分支的调用方不会漏判）。
     *
     * @param e 解析异常
     * @return 问题详情
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(HttpMessageNotReadableException e) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "请求体不是合法的 JSON");
        detail.setTitle("请求参数非法");
        return detail;
    }
}

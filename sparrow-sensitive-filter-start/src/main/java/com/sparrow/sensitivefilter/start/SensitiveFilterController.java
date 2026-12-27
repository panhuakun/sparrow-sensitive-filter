package com.sparrow.sensitivefilter.start;

import com.sparrow.sensitivefilter.core.FilterResult;
import com.sparrow.sensitivefilter.core.SensitiveContentFilter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 本地端到端验证端点。
 *
 * <p>只服务于本地联调与人工核对：返回脱敏结果与统计，<b>不返回任何命中原文</b>。
 */
@RestController
@RequestMapping("/api/sensitive-filter")
public class SensitiveFilterController {

    private final SensitiveContentFilter filter;

    public SensitiveFilterController(SensitiveContentFilter filter) {
        this.filter = filter;
    }

    /**
     * 过滤单条文本。
     *
     * @param request 请求
     * @return 脱敏结果与统计
     */
    @PostMapping("/filter")
    public FilterResponse filter(@RequestBody FilterRequest request) {
        RequestLimits.requireContent(request.content());
        FilterResult result = filter.filterWithDetails(request.content());
        return FilterResponse.from(result);
    }

    /**
     * 批量过滤：逐条处理，与日志列表导出场景一致。
     *
     * @param request 请求
     * @return 逐条结果
     */
    @PostMapping("/filter/batch")
    public BatchFilterResponse filterBatch(@RequestBody BatchFilterRequest request) {
        RequestLimits.requireContents(request.contents());
        List<FilterResponse> results = request.contents().stream()
                .map(content -> FilterResponse.from(filter.filterWithDetails(content)))
                .toList();
        return new BatchFilterResponse(results);
    }

    /**
     * 过滤请求。
     *
     * @param content 待过滤文本
     */
    public record FilterRequest(String content) {
    }

    /**
     * 批量过滤请求。
     *
     * @param contents 待过滤文本列表
     */
    public record BatchFilterRequest(List<String> contents) {
    }

    /**
     * 单条过滤响应。
     *
     * @param content         脱敏后的文本
     * @param filtered        是否发生替换
     * @param blocked         是否整条屏蔽
     * @param matchCount      合并后的命中区间数
     * @param sensitiveTypes  命中的敏感类型
     * @param ruleIds         命中的规则 ID
     * @param suspects        疑似项类型（不含原文）
     */
    public record FilterResponse(
            String content,
            boolean filtered,
            boolean blocked,
            int matchCount,
            Set<String> sensitiveTypes,
            Set<String> ruleIds,
            List<String> suspects) {

        static FilterResponse from(FilterResult result) {
            return new FilterResponse(
                    result.content(),
                    result.filtered(),
                    result.blocked(),
                    result.matchCount(),
                    // 保序：FilterResult 里已经是有序集合，这里再 toSet() 会退化成 HashSet，
                    // 同一段文本每次响应的数组顺序都可能不同。
                    result.sensitiveTypes().stream().map(Enum::name)
                            .collect(Collectors.toCollection(LinkedHashSet::new)),
                    result.ruleIds(),
                    result.suspects());
        }
    }

    /**
     * 批量过滤响应。
     *
     * @param results 逐条结果
     */
    public record BatchFilterResponse(List<FilterResponse> results) {
    }
}

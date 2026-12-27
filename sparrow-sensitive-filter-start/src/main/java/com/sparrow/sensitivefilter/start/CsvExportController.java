package com.sparrow.sensitivefilter.start;

import com.sparrow.sensitivefilter.core.FilterResult;
import com.sparrow.sensitivefilter.core.SensitiveContentFilter;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 日志导出端点：脱敏 → CSV 编码 → 下载。
 *
 * <p>顺序不能反：<b>先脱敏再编码</b>。反过来做，编码会改变内容形态（加引号、加前缀单引号），
 * 脱敏就可能漏掉一部分。
 *
 * <p>导出必须走 {@code filterWithDetails} 而不是 {@code filter}：疑似项与"整条屏蔽"是
 * {@link FilterResult} 的一部分，用 {@code filter} 会把它们丢掉 —— 识别不确定的记录于是
 * 原样混进导出文件，没有任何标记可供人工复核。
 */
@RestController
@RequestMapping("/api/sensitive-filter")
public class CsvExportController {

    private final SensitiveContentFilter filter;

    public CsvExportController(SensitiveContentFilter filter) {
        this.filter = filter;
    }

    /**
     * 导出为 CSV。
     *
     * @param request 请求
     * @return CSV 文件
     */
    @PostMapping("/export/csv")
    public ResponseEntity<byte[]> exportCsv(@RequestBody CsvExportRequest request) {
        RequestLimits.requireContents(request.contents());
        List<CsvLogExporter.Row> rows = request.contents().stream()
                .map(this::toRow)
                .toList();
        byte[] body = CsvLogExporter.exportRows(rows);

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"logs.csv\"")
                // 必须带 charset：只写 text/csv 时客户端按 ISO-8859-1 解码，中文与复核标记全是乱码
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(body);
    }

    private CsvLogExporter.Row toRow(String content) {
        FilterResult result = filter.filterWithDetails(content);
        return new CsvLogExporter.Row(result.content(), note(result));
    }

    /**
     * 复核标记：整条屏蔽优先，其次是疑似类型。
     *
     * @param result 过滤结果
     * @return 标记文本；无需复核时为空串
     */
    private static String note(FilterResult result) {
        if (result.blocked()) {
            return "已整条屏蔽";
        }
        if (!result.suspects().isEmpty()) {
            return "疑似:" + String.join("|", result.suspects());
        }
        return "";
    }

    /**
     * 导出请求。
     *
     * @param contents 日志记录
     */
    public record CsvExportRequest(List<String> contents) {
    }
}

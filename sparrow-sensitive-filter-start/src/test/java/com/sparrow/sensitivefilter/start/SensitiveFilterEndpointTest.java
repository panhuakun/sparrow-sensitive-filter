package com.sparrow.sensitivefilter.start;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 端到端装配验证：自动配置 → 词库 → 过滤器 → 端点。
 *
 * <p>这里不启 Web 容器，直接调用端点方法：验的是"装配是否正确、内容是否真的脱敏"，
 * HTTP 层的真实链路另行在本地启动后用 curl 验证。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class SensitiveFilterEndpointTest {

    @Autowired
    private SensitiveFilterController filterController;

    @Autowired
    private CsvExportController csvExportController;

    @Test
    @DisplayName("单条过滤：敏感值被替换，响应里不残留原文")
    void filtersSingleRecord() {
        var response = filterController.filter(new SensitiveFilterController.FilterRequest("password=123456"));

        assertThat(response.content()).isEqualTo("password=[REDACTED]");
        assertThat(response.filtered()).isTrue();
        assertThat(response.matchCount()).isEqualTo(1);
        assertThat(response.sensitiveTypes()).containsExactly("PASSWORD");
        assertThat(response.content()).doesNotContain("123456");
    }

    @Test
    @DisplayName("端点过滤：api key 头与人名规则生效，反引号/转义换行等结构保留")
    void filtersApiKeyAndPersonNames() {
        var response = filterController.filter(new SensitiveFilterController.FilterRequest(
                "Hai-Api-Key: dummy-api-key 姓名：`张三`\\n\\n## 后续"));

        assertThat(response.content()).isEqualTo("Hai-Api-Key: [REDACTED] 姓名：`[REDACTED]`\\n\\n## 后续");
        assertThat(response.sensitiveTypes()).contains("SECRET", "PERSON_NAME");
    }

    @Test
    @DisplayName("批量过滤：逐条处理，互不影响")
    void filtersBatch() {
        var request = new SensitiveFilterController.BatchFilterRequest(List.of(
                "password=123456",
                "orderId=123456",
                "手机号 13800138000"));

        var response = filterController.filterBatch(request);

        assertThat(response.results()).hasSize(3);
        assertThat(response.results().get(0).content()).isEqualTo("password=[REDACTED]");
        assertThat(response.results().get(1).content()).isEqualTo("orderId=123456");
        assertThat(response.results().get(2).content()).isEqualTo("手机号 [REDACTED]");
    }

    @Test
    @DisplayName("响应里的敏感类型保序：同一段文本的数组顺序不能随机")
    void sensitiveTypesKeepOrder() {
        var response = filterController.filter(
                new SensitiveFilterController.FilterRequest("password=1 token=2"));

        assertThat(response.sensitiveTypes()).containsExactly("PASSWORD", "TOKEN");
    }

    @Test
    @DisplayName("CSV 导出：含 BOM、脱敏生效、公式注入被前缀单引号拦住")
    void exportsCsvSafely() {
        var request = new CsvExportController.CsvExportRequest(List.of(
                "password=123456",
                "=SUM(A1:A2)"));

        var response = csvExportController.exportCsv(request);
        String body = new String(response.getBody(), StandardCharsets.UTF_8);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(body).startsWith("\uFEFF");
        assertThat(body).doesNotContain("123456");
        assertThat(body).contains("'=SUM(A1:A2)");
    }

    @Test
    @DisplayName("CSV 导出带复核标记列：识别不确定的记录必须能被人挑出来")
    void exportsReviewMarkerForSuspects() {
        // 提示词在、值定位不到：内容原样导出，但必须打上疑似标记，否则混在文件里没人复核
        var request = new CsvExportController.CsvExportRequest(List.of("密码：", "password=123456"));

        var response = csvExportController.exportCsv(request);
        String body = new String(response.getBody(), StandardCharsets.UTF_8);

        assertThat(body).contains("序号,日志内容,复核标记");
        assertThat(body).contains("疑似:PASSWORD");
        assertThat(body).doesNotContain("123456");
    }

    @Test
    @DisplayName("null 文本必须显式拒绝：静默变空行会让导出文件少一条记录而无从察觉")
    void rejectsNullContent() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> filterController.filter(new SensitiveFilterController.FilterRequest(null)))
                .isInstanceOf(InvalidFilterRequestException.class);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> filterController.filterBatch(
                        new SensitiveFilterController.BatchFilterRequest(java.util.Arrays.asList("password=1", null))))
                .isInstanceOf(InvalidFilterRequestException.class);
    }

    @Test
    @DisplayName("超过长度/条数上限必须拒绝：max-length 是分块大小，不是输入上限")
    void rejectsOversizedInput() {
        String tooLong = "x".repeat(RequestLimits.MAX_CONTENT_LENGTH + 1);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> filterController.filter(new SensitiveFilterController.FilterRequest(tooLong)))
                .isInstanceOf(InvalidFilterRequestException.class)
                .hasMessageContaining(String.valueOf(RequestLimits.MAX_CONTENT_LENGTH));

        var many = java.util.Collections.nCopies(RequestLimits.MAX_BATCH_SIZE + 1, "password=1");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> filterController.filterBatch(new SensitiveFilterController.BatchFilterRequest(many)))
                .isInstanceOf(InvalidFilterRequestException.class);
    }
}

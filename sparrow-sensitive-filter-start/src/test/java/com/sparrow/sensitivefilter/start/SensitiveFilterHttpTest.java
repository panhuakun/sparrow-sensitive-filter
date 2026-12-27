package com.sparrow.sensitivefilter.start;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.context.WebApplicationContext;

/**
 * 真实 HTTP 链路：Spring MVC 分发 + JSON 序列化 + 异常 → 状态码映射。
 *
 * <p>与 {@link SensitiveFilterEndpointTest} 互补：那个测试直接调用 Controller 方法，
 * 验的是装配；这里走完 DispatcherServlet，验的是"对外行为"（状态码、响应字段、错误体）。
 *
 * <p>上限调到 10，才能在一条小输入上触发分块，而不必构造 64 KB 字符串。
 */
@SpringBootTest(properties = "sparrow.sensitive-filter.max-length=10")
class SensitiveFilterHttpTest {

    @Autowired
    private WebApplicationContext context;

    private RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToApplicationContext(context).build();
    }

    @Test
    @DisplayName("HTTP 过滤：响应字段与脱敏结果正确")
    void filtersOverHttp() {
        client.post().uri("/api/sensitive-filter/filter")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"content\":\"pwd=abc\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.content").isEqualTo("pwd=[REDACTED]")
                .jsonPath("$.filtered").isEqualTo(true)
                .jsonPath("$.matchCount").isEqualTo(1);
    }

    @Test
    @DisplayName("HTTP 过滤：api key 头 / 人名提示词同样生效，结构保留")
    void filtersApiKeyAndPersonNameOverHttp() {
        client.post().uri("/api/sensitive-filter/filter")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"content\":\"Hai-Api-Key: dummy\\n姓名：张三\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.content").isEqualTo("Hai-Api-Key: [REDACTED]\n姓名：[REDACTED]")
                .jsonPath("$.filtered").isEqualTo(true);
    }

    @Test
    @DisplayName("输入超过分块大小 → 200：内部自动分块，不再返回 413 让调用方重试")
    void longInputIsChunkedInsteadOfPayloadTooLarge() {
        client.post().uri("/api/sensitive-filter/filter")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"content\":\"pwd=abc\\npwd=def\\npwd=ghi\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.content").isEqualTo("pwd=[REDACTED]\npwd=[REDACTED]\npwd=[REDACTED]")
                .jsonPath("$.matchCount").isEqualTo(3);
    }

    @Test
    @DisplayName("批量请求缺少 contents → 400，而不是 NPE 变 500")
    void missingContentsReturnsBadRequest() {
        client.post().uri("/api/sensitive-filter/filter/batch")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.title").isEqualTo("请求参数非法");
    }

    @Test
    @DisplayName("content 为 null → 400：静默返回 200 + content:null 会让调用方以为过滤成功")
    void nullContentReturnsBadRequest() {
        client.post().uri("/api/sensitive-filter/filter")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"content\":null}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.title").isEqualTo("请求参数非法");
    }

    @Test
    @DisplayName("非法 JSON → 400，且与其它 400 同一形状（按 title 分支的调用方不会漏判）")
    void malformedJsonReturnsBadRequest() {
        client.post().uri("/api/sensitive-filter/filter")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{not json")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.title").isEqualTo("请求参数非法");
    }

    @Test
    @DisplayName("CSV 导出走 HTTP：带复核标记列")
    void exportsCsvOverHttp() {
        client.post().uri("/api/sensitive-filter/export/csv")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"contents\":[\"password=123456\",\"密码：\"]}")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .value(body -> {
                    org.assertj.core.api.Assertions.assertThat(body).contains("复核标记");
                    org.assertj.core.api.Assertions.assertThat(body).contains("疑似:PASSWORD");
                    org.assertj.core.api.Assertions.assertThat(body).doesNotContain("123456");
                });
    }
}

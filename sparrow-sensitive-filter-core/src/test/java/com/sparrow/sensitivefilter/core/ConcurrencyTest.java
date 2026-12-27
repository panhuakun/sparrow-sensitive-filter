package com.sparrow.sensitivefilter.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.sparrow.sensitivefilter.core.registry.DefaultSensitiveRuleRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 并发契约：过滤器必须线程安全，规则快照必须始终是完整的一代。
 *
 * <p>这两条是文档 §4.5 / §4.6 的硬约束，只靠"实现看起来无状态"不算数。
 */
class ConcurrencyTest {

    private static final int THREADS = 8;

    @Test
    @DisplayName("多线程并发过滤：每一条结果都与单线程完全一致")
    void concurrentFilteringIsConsistent() throws Exception {
        SensitiveContentFilter filter = SensitiveContentFilter.builder()
                .wordBank(TestWordBanks.standard())
                .build();
        String input = "password=123456 token=abc\n密码：\nsecret\norderId=123456 13800138000";
        FilterResult expected = filter.filterWithDetails(input);

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            List<Callable<FilterResult>> tasks = new ArrayList<>();
            for (int i = 0; i < THREADS * 100; i++) {
                tasks.add(() -> filter.filterWithDetails(input));
            }
            for (Future<FilterResult> future : pool.invokeAll(tasks)) {
                FilterResult actual = future.get(10, TimeUnit.SECONDS);
                assertThat(actual.content()).isEqualTo(expected.content());
                assertThat(actual.matchCount()).isEqualTo(expected.matchCount());
                assertThat(actual.filtered()).isEqualTo(expected.filtered());
                assertThat(actual.sensitiveTypes()).containsExactlyInAnyOrderElementsOf(expected.sensitiveTypes());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("并发 + 跨块大输入：每线程结果与单线程基线逐字一致")
    void concurrentChunkedFilteringIsConsistent() throws Exception {
        SensitiveContentFilter filter = SensitiveContentFilter.builder()
                .wordBank(TestWordBanks.standard())
                .build();
        StringBuilder sb = new StringBuilder();
        // 450 行 × 2 处命中 = 900（上限 1000），每行填充 200 字符让总长超过 64KB 走分块路径
        for (int i = 0; i < 450; i++) {
            sb.append("x".repeat(200)).append(" password=p").append(i)
                    .append(" token=t").append(i).append('\n');
        }
        String input = sb.toString();
        assertThat(input.length()).isGreaterThan(FilterOptions.DEFAULT_MAX_LENGTH);
        FilterResult expected = filter.filterWithDetails(input);

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            List<Callable<FilterResult>> tasks = new ArrayList<>();
            for (int i = 0; i < THREADS * 4; i++) {
                tasks.add(() -> filter.filterWithDetails(input));
            }
            for (Future<FilterResult> future : pool.invokeAll(tasks)) {
                FilterResult actual = future.get(30, TimeUnit.SECONDS);
                assertThat(actual.content()).isEqualTo(expected.content());
                assertThat(actual.matchCount()).isEqualTo(expected.matchCount());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("并发注册 / 注销：读到的快照始终完整，不会出现半加载态")
    void concurrentRegistrationKeepsSnapshotsComplete() throws Exception {
        DefaultSensitiveRuleRegistry registry = new DefaultSensitiveRuleRegistry();
        int perThread = 50;

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            List<Callable<Void>> registrations = new ArrayList<>();
            for (int thread = 0; thread < THREADS; thread++) {
                int base = thread * perThread;
                registrations.add(() -> {
                    for (int i = 0; i < perThread; i++) {
                        registry.register(new NoopRule("r-" + (base + i)));
                    }
                    return null;
                });
            }
            for (Future<Void> future : pool.invokeAll(registrations)) {
                future.get(10, TimeUnit.SECONDS);
            }

            assertThat(registry.getRules()).hasSize(THREADS * perThread);
            assertThat(registry.getRules()).extracting(SensitiveRule::id).doesNotHaveDuplicates();

            List<Callable<Void>> removals = new ArrayList<>();
            for (int i = 0; i < THREADS * perThread; i += 2) {
                String id = "r-" + i;
                removals.add(() -> {
                    registry.unregister(id);
                    return null;
                });
            }
            for (Future<Void> future : pool.invokeAll(removals)) {
                future.get(10, TimeUnit.SECONDS);
            }

            assertThat(registry.getRules()).hasSize(THREADS * perThread / 2);
        } finally {
            pool.shutdownNow();
        }
    }

    private record NoopRule(String id) implements SensitiveRule {

        @Override
        public SensitiveType type() {
            return SensitiveType.CUSTOM;
        }

        @Override
        public List<SensitiveMatch> detect(String content) {
            return List.of();
        }
    }
}

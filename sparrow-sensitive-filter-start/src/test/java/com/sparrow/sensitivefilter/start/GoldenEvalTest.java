package com.sparrow.sensitivefilter.start;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.sparrow.sensitivefilter.core.FilterOptions;
import com.sparrow.sensitivefilter.core.FilterResult;
import com.sparrow.sensitivefilter.core.SensitiveContentFilter;
import com.sparrow.sensitivefilter.core.SensitiveType;
import com.sparrow.sensitivefilter.core.wordbank.WordBank;
import com.sparrow.sensitivefilter.core.wordbank.WordBankLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 判卷：golden 词例 + 预算阈值。
 *
 * <p><b>判卷口径</b>：
 * <ul>
 *   <li>逐条用例失败<b>只报告</b>，不直接判失败 —— 允许一定比例的漏杀/误杀是阈值存在的意义；</li>
 *   <li>只有<b>漏杀率 / 误杀率超阈值</b>才判失败；</li>
 *   <li>基础设施问题（词库版本不配套、用例文件缺失、格式非法）直接判失败 ——
 *       这些问题不能被"阈值还差一点"掩盖过去。</li>
 * </ul>
 */
class GoldenEvalTest {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    /** evals 目录：默认相对本模块（`<repo>/sparrow-sensitive-filter-start` → `<repo>/evals`）。 */
    private static final Path EVALS = Path.of(System.getProperty("evals.dir", "../evals"));

    @Test
    @DisplayName("判卷：golden 用例的漏杀率 / 误杀率在预算内")
    void goldenMeetsThresholds() throws Exception {
        Budgets budgets = loadBudgets();
        WordBank wordBank = WordBankLoader.loadFromClasspath(WordBankLoader.DEFAULT_CLASSPATH_LOCATION);

        // 词库与 golden 必须配套：版本不一致说明 golden 绑的是另一批词条，判卷结果没有意义
        if (wordBank.version() != budgets.wordbankVersion()) {
            throw new IllegalStateException("词库版本 " + wordBank.version()
                    + " 与判卷预算声明的版本 " + budgets.wordbankVersion() + " 不一致：换词库必须同步换 golden");
        }

        SensitiveContentFilter filter = SensitiveContentFilter.builder().wordBank(wordBank).build();

        List<GoldenCase> cases = loadCases();
        // filtered 偏差按漏杀/误杀率判定；显式给出的 types/suspects/content 是逐条契约，
        // 偏差直接失败。两类混在一起会让“精确断言”永远只是打印信息。
        List<String> rateFailures = new ArrayList<>();
        List<String> contractFailures = new ArrayList<>();
        List<String> reports = new ArrayList<>();
        List<String> overBudget = new ArrayList<>();
        int expectedHit = 0;
        int expectedMiss = 0;
        int falseNegative = 0;
        int falsePositive = 0;

        // 预算里声明的单条长度上限必须与代码默认值一致：两边各写一个数字，改一边就是"预算看着没超、实际早超了"
        org.assertj.core.api.Assertions.assertThat(FilterOptions.DEFAULT_MAX_LENGTH)
                .as("budgets.maxInputLength 必须等于 FilterOptions 默认分块大小")
                .isEqualTo(budgets.maxInputLength());
        org.assertj.core.api.Assertions.assertThat(FilterOptions.DEFAULT_MAX_MATCHES)
                .as("budgets.maxMatchesPerRecord 必须等于运行时命中上限")
                .isEqualTo(budgets.maxMatchesPerRecord());

        for (GoldenCase goldenCase : cases) {
            // 逐行版本必须与词库配套；只看 budgets 的版本会让整份 golden 悄悄过期
            if (goldenCase.wordbankVersion() != wordBank.version()) {
                throw new IllegalStateException("判卷用例 " + goldenCase.id() + " 的 wordbank-version="
                        + goldenCase.wordbankVersion() + " 与词库 version=" + wordBank.version()
                        + " 不一致：换词库必须同步换 golden");
            }
            FilterResult result = filter.filterWithDetails(goldenCase.input());
            // 单条命中区间数超上限视为异常：它不是"过滤效果差一点"，而是"这段文本形态不对"
            if (result.matchCount() > budgets.maxMatchesPerRecord()) {
                overBudget.add(goldenCase.id() + " 命中 " + result.matchCount()
                        + " 段（预算 ≤ " + budgets.maxMatchesPerRecord() + "）");
            }
            boolean expectFiltered = Boolean.TRUE.equals(goldenCase.expect().filtered());
            boolean actualFiltered = result.filtered();

            if (expectFiltered) {
                expectedHit++;
            } else {
                expectedMiss++;
            }
            if (actualFiltered != expectFiltered) {
                if (expectFiltered) {
                    falseNegative++;
                } else {
                    falsePositive++;
                }
                rateFailures.add(goldenCase.id() + " 期望脱敏=" + expectFiltered + " 实际=" + actualFiltered
                        + " 输入=[" + goldenCase.input() + "]");
            }
            if (goldenCase.expect().types() != null) {
                for (String type : goldenCase.expect().types()) {
                    if (!result.sensitiveTypes().contains(SensitiveType.valueOf(type))) {
                        contractFailures.add(goldenCase.id() + " 缺少期望类型 " + type
                                + " 实际类型=" + result.sensitiveTypes());
                    }
                }
                // 多余类型只报告不判失败：子集比对，留给阈值与人工判断
                for (SensitiveType actual : result.sensitiveTypes()) {
                    if (!goldenCase.expect().types().contains(actual.name())) {
                        reports.add(goldenCase.id() + " 多出类型 " + actual.name());
                    }
                }
            }
            if (goldenCase.expect().suspects() != null) {
                for (String suspect : goldenCase.expect().suspects()) {
                    if (!result.suspects().contains(suspect)) {
                        contractFailures.add(goldenCase.id() + " 缺少期望疑似项 " + suspect
                                + " 实际疑似项=" + result.suspects());
                    }
                }
            }
            if (goldenCase.expect().content() != null && !goldenCase.expect().content().equals(result.content())) {
                // 精确比对脱敏后的文本：钉住"替换位置正确"，只看 filtered=true 抓不到"脱敏到了别处"
                contractFailures.add(goldenCase.id() + " 脱敏后文本不符" + System.lineSeparator()
                        + "  期望=[" + goldenCase.expect().content() + "]" + System.lineSeparator()
                        + "  实际=[" + result.content() + "]");
            }
        }

        double falseNegativeRate = expectedHit == 0 ? 0d : (double) falseNegative / expectedHit;
        double falsePositiveRate = expectedMiss == 0 ? 0d : (double) falsePositive / expectedMiss;

        System.out.printf("[判卷] 用例 %d 条（期望脱敏 %d / 期望保留 %d），漏杀 %d 条（%.2f%%，预算 ≤ %.2f%%），"
                        + "误杀 %d 条（%.2f%%，预算 ≤ %.2f%%）%n",
                cases.size(), expectedHit, expectedMiss,
                falseNegative, falseNegativeRate * 100, budgets.maxFalseNegativeRate() * 100,
                falsePositive, falsePositiveRate * 100, budgets.maxFalsePositiveRate() * 100);
        rateFailures.forEach(failure -> System.out.println("[判卷][未通过用例] " + failure));
        contractFailures.forEach(failure -> System.out.println("[判卷][契约失败] " + failure));
        reports.forEach(report -> System.out.println("[判卷][报告] " + report));

        org.assertj.core.api.Assertions.assertThat(contractFailures)
                .as("显式给出的 types / suspects / content 是逐条契约，不得失败")
                .isEmpty();
        org.assertj.core.api.Assertions.assertThat(falseNegativeRate)
                .as("漏杀率必须落在预算内（预算 %.2f%%）", budgets.maxFalseNegativeRate() * 100)
                .isLessThanOrEqualTo(budgets.maxFalseNegativeRate());
        org.assertj.core.api.Assertions.assertThat(falsePositiveRate)
                .as("误杀率必须落在预算内（预算 %.2f%%）", budgets.maxFalsePositiveRate() * 100)
                .isLessThanOrEqualTo(budgets.maxFalsePositiveRate());
        org.assertj.core.api.Assertions.assertThat(overBudget)
                .as("单条命中区间数不得超过预算 maxMatchesPerRecord")
                .isEmpty();
    }

    @Test
    @DisplayName("判卷：性能实测在预算内（共享构建机允许 tolerance 倍余量）")
    void performanceMeetsBudget() {
        Budgets budgets = loadBudgets();
        WordBank wordBank = WordBankLoader.loadFromClasspath(WordBankLoader.DEFAULT_CLASSPATH_LOCATION);
        SensitiveContentFilter filter = SensitiveContentFilter.builder().wordBank(wordBank).build();

        String input = buildBenchmarkInput(budgets.benchmarkInputChars());
        for (int i = 0; i < 200; i++) {
            filter.filter(input);
        }

        int rounds = budgets.benchmarkRounds();
        double[] latencies = new double[rounds];
        long start = System.nanoTime();
        for (int i = 0; i < rounds; i++) {
            long one = System.nanoTime();
            filter.filter(input);
            latencies[i] = (one - start) / 1_000_000.0;
            start = one;
        }
        Arrays.sort(latencies);
        double p99 = latencies[(int) Math.ceil(rounds * 0.99) - 1];
        double avg = Arrays.stream(latencies).average().orElse(0);
        long totalStart = System.nanoTime();
        for (int i = 0; i < rounds; i++) {
            filter.filter(input);
        }
        double throughput = rounds / ((System.nanoTime() - totalStart) / 1_000_000_000.0);

        // 容差方向必须一致：延迟上限“除以”容差（允许更慢），吞吐下限“乘以”容差（允许更低）。
        // 以前 P99 也乘容差，20ms × 0.5 = 10ms，反而比预算更严，慢机器上会随机红灯。
        double maxP99 = budgets.maxLatencyMsP99() / budgets.perfToleranceFactor();
        double minThroughput = budgets.minThroughputPerSec() * budgets.perfToleranceFactor();

        System.out.printf("[性能] 输入 %d 字符，%d 轮：平均 %.3f ms，P99 %.3f ms，吞吐 %.0f 次/秒"
                        + "（预算 P99 ≤ %.0f ms，吞吐 ≥ %.0f 次/秒，已含容差 ×%.2f）%n",
                input.length(), rounds, avg, p99, throughput,
                maxP99, minThroughput, budgets.perfToleranceFactor());

        org.assertj.core.api.Assertions.assertThat(p99)
                .as("P99 延迟超出预算（P99 ≤ %.0f ms，已含容差）", maxP99)
                .isLessThanOrEqualTo(maxP99);
        org.assertj.core.api.Assertions.assertThat(throughput)
                .as("吞吐低于预算（≥ %.0f 次/秒，已含容差）", minThroughput)
                .isGreaterThanOrEqualTo(minThroughput);
    }

    private static Budgets loadBudgets() {
        Path file = EVALS.resolve("budgets.json");
        if (!Files.exists(file)) {
            throw new IllegalStateException("判卷预算文件不存在：" + file.toAbsolutePath());
        }
        try {
            Budgets budgets = MAPPER.readValue(file.toFile(), Budgets.class);
            if (budgets.perfToleranceFactor() <= 0) {
                throw new IllegalStateException("判卷预算 perfToleranceFactor 必须为正数："
                        + budgets.perfToleranceFactor());
            }
            return budgets;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("判卷预算文件解析失败：" + file.toAbsolutePath(), e);
        }
    }

    private static List<GoldenCase> loadCases() throws Exception {
        Path goldenDir = EVALS.resolve("golden");
        if (!Files.isDirectory(goldenDir)) {
            throw new IllegalStateException("判卷用例目录不存在：" + goldenDir.toAbsolutePath());
        }
        List<GoldenCase> cases = new ArrayList<>();
        try (Stream<Path> files = Files.list(goldenDir)) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".jsonl")).sorted().toList()) {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (String line : lines) {
                    if (line.isBlank() || line.strip().startsWith("#")) {
                        continue;
                    }
                    GoldenCase goldenCase = MAPPER.readValue(line, GoldenCase.class);
                    if (goldenCase.id() == null || goldenCase.input() == null || goldenCase.expect() == null) {
                        throw new IllegalStateException("判卷用例格式非法（缺 id / input / expect）：" + line);
                    }
                    cases.add(goldenCase);
                }
            }
        }
        if (cases.isEmpty()) {
            throw new IllegalStateException("判卷用例为空：" + goldenDir.toAbsolutePath());
        }
        return cases;
    }

    /**
     * 生成性能基线输入：贴近真实日志（既含敏感项，也含普通字段）。
     *
     * @param targetChars 目标长度
     * @return 输入文本
     */
    private static String buildBenchmarkInput(int targetChars) {
        StringBuilder sb = new StringBuilder();
        while (sb.length() < targetChars) {
            sb.append("2026-11-20 INFO  user=jack orderId=1234567890 msg=服务正常 ");
            sb.append("password=secret123 phone=13800138000 token=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abc ");
            sb.append("耗时 12ms status=OK\n");
        }
        return sb.substring(0, targetChars);
    }

    /**
     * 判卷预算。
     *
     * @param wordbankVersion        绑定的词库版本
     * @param maxInputLength         默认分块大小
     * @param maxLatencyMsP99        P99 延迟上限
     * @param minThroughputPerSec    吞吐下限
     * @param maxMatchesPerRecord    单条最大命中数
     * @param maxFalseNegativeRate   漏杀率上限
     * @param maxFalsePositiveRate   误杀率上限
     * @param benchmarkInputChars    性能基线输入长度
     * @param benchmarkRounds        性能基线轮数
     * @param perfToleranceFactor    性能容差系数
     */
    record Budgets(
            @JsonProperty("wordbankVersion") int wordbankVersion,
            @JsonProperty("maxInputLength") int maxInputLength,
            @JsonProperty("maxLatencyMsP99") double maxLatencyMsP99,
            @JsonProperty("minThroughputPerSec") double minThroughputPerSec,
            @JsonProperty("maxMatchesPerRecord") int maxMatchesPerRecord,
            @JsonProperty("maxFalseNegativeRate") double maxFalseNegativeRate,
            @JsonProperty("maxFalsePositiveRate") double maxFalsePositiveRate,
            @JsonProperty("benchmarkInputChars") int benchmarkInputChars,
            @JsonProperty("benchmarkRounds") int benchmarkRounds,
            @JsonProperty("perfToleranceFactor") double perfToleranceFactor) {
    }

    /**
     * 一条判卷用例。
     *
     * @param id              用例 ID
     * @param input           输入
     * @param expect          期望
     * @param wordbankVersion 绑定的词库版本
     */
    record GoldenCase(String id, String input, Expect expect,
                      @JsonProperty("wordbank-version") int wordbankVersion) {
    }

    /**
     * 期望结果。
     *
     * @param filtered 是否应当脱敏（判卷主口径，精确比对）
     * @param types    必须命中的敏感类型（子集比对；多余类型只报告不判失败）
     * @param suspects 必须出现的疑似项（子集比对）
     * @param content  期望的脱敏后文本（精确比对；给出即钉住"替换位置正确"）
     */
    record Expect(Boolean filtered, List<String> types, List<String> suspects, String content) {
    }
}

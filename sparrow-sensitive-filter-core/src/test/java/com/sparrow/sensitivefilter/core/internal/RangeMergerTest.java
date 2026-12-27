package com.sparrow.sensitivefilter.core.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.sparrow.sensitivefilter.core.SensitiveMatch;
import com.sparrow.sensitivefilter.core.SensitiveType;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 区间合并的确定性：同一批命中无论检测器执行顺序如何，合并结果都一样。
 *
 * <p>此前只有过滤器层的间接覆盖，"规则优先级 &gt; 类型优先级"钉住了，规则 ID 字典序这一级
 * 从未被断言 —— 而它正是"同一条日志在不同机器上脱敏结果不同"这类问题的最后一道防线。
 */
class RangeMergerTest {

    private static SensitiveMatch match(int start, int end, SensitiveType type, String ruleId, int priority) {
        return new SensitiveMatch(start, end, type, ruleId, priority);
    }

    @Test
    @DisplayName("空输入与 null 输入返回空列表")
    void emptyInput() {
        assertThat(RangeMerger.merge(List.of())).isEmpty();
        assertThat(RangeMerger.merge(null)).isEmpty();
    }

    @Test
    @DisplayName("不重叠的区间原样保留，按起点升序")
    void keepsDisjointRanges() {
        List<SensitiveMatch> merged = RangeMerger.merge(List.of(
                match(10, 20, SensitiveType.TOKEN, "b", 10),
                match(0, 5, SensitiveType.PASSWORD, "a", 10)));

        assertThat(merged).extracting(SensitiveMatch::start).containsExactly(0, 10);
    }

    @Test
    @DisplayName("重叠区间合并为并集，类型与规则取优先级更高的那个")
    void mergesOverlapKeepingHigherPriority() {
        List<SensitiveMatch> merged = RangeMerger.merge(List.of(
                match(0, 10, SensitiveType.TOKEN, "low", 10),
                match(5, 20, SensitiveType.PASSWORD, "high", 90)));

        assertThat(merged).hasSize(1);
        assertThat(merged.get(0).start()).isZero();
        assertThat(merged.get(0).end()).isEqualTo(20);
        assertThat(merged.get(0).ruleId()).isEqualTo("high");
        assertThat(merged.get(0).type()).isEqualTo(SensitiveType.PASSWORD);
    }

    @Test
    @DisplayName("规则优先级相同比类型优先级")
    void typePriorityBreaksTie() {
        List<SensitiveMatch> merged = RangeMerger.merge(List.of(
                match(0, 10, SensitiveType.CUSTOM, "a", 50),
                match(5, 20, SensitiveType.PASSWORD, "b", 50)));

        assertThat(merged).hasSize(1);
        assertThat(merged.get(0).type()).isEqualTo(SensitiveType.PASSWORD);
    }

    @Test
    @DisplayName("优先级与类型都相同：规则 ID 字典序小的胜出，且与输入顺序无关")
    void ruleIdBreaksFinalTieDeterministically() {
        SensitiveMatch a = match(0, 10, SensitiveType.TOKEN, "rule-a", 50);
        SensitiveMatch b = match(5, 20, SensitiveType.TOKEN, "rule-b", 50);

        List<SensitiveMatch> forward = RangeMerger.merge(List.of(a, b));
        List<SensitiveMatch> reversed = RangeMerger.merge(List.of(b, a));

        assertThat(forward).hasSize(1);
        assertThat(forward.get(0).ruleId()).isEqualTo("rule-a");
        assertThat(reversed.get(0).ruleId()).isEqualTo("rule-a");
        assertThat(reversed.get(0).end()).isEqualTo(forward.get(0).end());
    }

    @Test
    @DisplayName("Integer.MIN_VALUE 优先级不得因取负溢出而反转顺序")
    void extremePriorityDoesNotOverflow() {
        List<SensitiveMatch> merged = RangeMerger.merge(List.of(
                match(0, 10, SensitiveType.TOKEN, "min", Integer.MIN_VALUE),
                match(5, 20, SensitiveType.TOKEN, "max", Integer.MAX_VALUE)));

        assertThat(merged.get(0).ruleId()).isEqualTo("max");
    }
}

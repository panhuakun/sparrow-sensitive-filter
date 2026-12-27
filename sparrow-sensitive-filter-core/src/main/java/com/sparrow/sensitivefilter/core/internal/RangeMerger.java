package com.sparrow.sensitivefilter.core.internal;

import com.sparrow.sensitivefilter.core.SensitiveMatch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 命中区间的合并与冲突取舍。
 *
 * <p>合并规则必须是<b>确定性</b>的：同一批命中，无论检测器执行顺序如何，合并结果都一样。
 * 否则"同一条日志在不同机器上脱敏结果不同"这种问题将无法复现。
 */
public final class RangeMerger {

    /**
     * 排序口径：起点升序 → 终点降序（长的在前，包含关系才能被正确合并）→ 规则优先级降序
     * → 类型优先级降序 → 规则 ID 升序。
     *
     * <p>提成常量：它每次合并都要用，写在方法里等于每次请求重建 5 个 Comparator。
     */
    private static final Comparator<SensitiveMatch> ORDER = Comparator
            .comparingInt(SensitiveMatch::start)
            .thenComparing(Comparator.comparingInt(SensitiveMatch::end).reversed())
            // 用 reversed() 而不是 -priority：后者在 priority=Integer.MIN_VALUE 时会溢出
            .thenComparing(Comparator.comparingInt(SensitiveMatch::priority).reversed())
            .thenComparing(Comparator.comparingInt((SensitiveMatch m) -> m.type().priority()).reversed())
            .thenComparing(SensitiveMatch::ruleId);

    private RangeMerger() {
    }

    /**
     * 合并重叠区间。
     *
     * <p>取舍顺序：规则优先级（{@link SensitiveMatch#priority()}）→ 类型优先级 → 规则 ID 字典序。
     * 全部可比较，无随机性。
     *
     * @param matches 各检测器产出的命中
     * @return 合并后的区间列表，按起始下标升序
     */
    public static List<SensitiveMatch> merge(List<SensitiveMatch> matches) {
        if (matches == null || matches.isEmpty()) {
            return List.of();
        }
        List<SensitiveMatch> sorted = new ArrayList<>(matches);
        sorted.sort(ORDER);

        List<SensitiveMatch> merged = new ArrayList<>();
        SensitiveMatch current = sorted.get(0);
        for (int i = 1; i < sorted.size(); i++) {
            SensitiveMatch next = sorted.get(i);
            if (next.start() < current.end()) {
                // 重叠：合并区间，保留优先级更高的类型、规则与优先级
                SensitiveMatch keep = higherPriority(next, current) ? next : current;
                current = new SensitiveMatch(current.start(), Math.max(current.end(), next.end()),
                        keep.type(), keep.ruleId(), keep.priority());
            } else {
                merged.add(current);
                current = next;
            }
        }
        merged.add(current);
        return List.copyOf(merged);
    }

    private static boolean higherPriority(SensitiveMatch candidate, SensitiveMatch incumbent) {
        if (candidate.priority() != incumbent.priority()) {
            return candidate.priority() > incumbent.priority();
        }
        if (candidate.type().priority() != incumbent.type().priority()) {
            return candidate.type().priority() > incumbent.type().priority();
        }
        return candidate.ruleId().compareTo(incumbent.ruleId()) < 0;
    }
}

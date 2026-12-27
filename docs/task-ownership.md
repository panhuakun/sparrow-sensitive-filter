# 任务所有权表（并行期维护）

> 规则：**重叠即串行**；共享文件先冻结；合并顺序写死。
> 表由 `scripts/task.mjs list` 的输出对照维护，人工确认后更新。

## 当前任务

| 任务 | 分支 / worktree | 独占文件 | 端口 | 状态 | 合并顺序 |
|---|---|---|---|---|---|
| — | — | — | — | 当前无并行任务 | — |

## 冻结区（并行期间任何任务都不得改，改前先解冻）

| 文件 / 目录 | 原因 |
|---|---|
| `AGENTS.md` | 人机边界、人拥有资产清单、不可破坏约束 |
| `.agents/skills/**` | 技能唯一源；改这里等于改流程 |
| `docs/models.md` | 模型档位表；AI 不得自升档位 |
| `docs/task-ownership.md` | 本表（并行期间需人维护） |
| `sparrow-sensitive-filter-core/src/main/resources/wordbank/sensitive-wordbank.yml` | 词条内容 = 判卷输入的一部分，人拥有 |
| `evals/**/golden/**`、`evals/budgets.json` | 判卷标准与性能预算，人拥有 |
| `pom.xml` / 各模块 pom | 依赖与构建/门禁配置，人拥有 |

> 本项目**不接 CI**，G1 门禁在本机 `mvn -q clean verify` 执行；门禁配置仍属人拥有。

## 独占约定

- 一个任务一张卡，卡上写明「范围 / 非目标 / 验收标准 / 所有权」。
- 两个任务可能改同一文件 → 不要并行，改成串行。
- 公共类型、常量、配置若两个任务都要动 → 先由一个任务改完，另一个基于新结果做。
- 合并顺序显式指定：谁先合、谁 rebase，写在卡上。

## 用法

```bash
node scripts/task.mjs add <name>     # 建 worktree + 分配端口（冲突直接失败）
node scripts/task.mjs list            # 看板：分支 / worktree / 端口 / 状态
node scripts/task.mjs start <name>    # 起该任务运行态
node scripts/task.mjs stop <name>     # 停该任务运行态
node scripts/task.mjs remove <name>   # 停 → 删 worktree → 释放端口（顺序不可反）
```

端口基线 **8786**（本工程专用）。**端口冲突必须显式失败，绝不静默换端口。**

同时在飞的任务 ≤ 3（超过这个数，人就成瓶颈，验收滞后、返工成本飙升）。

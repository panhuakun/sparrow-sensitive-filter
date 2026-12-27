# sparrow-sensitive-filter

**敏感词 / 内容风控过滤服务** —— Sparrow 家族工程之一。

> **状态：可运行实现已落地。** 三模块工程（core / spring / start）已创建，`mvn clean verify` 通过；
> 技术栈：**Java 21 + Spring Boot 4.0.10 + Jackson 3**，坐标 `com.sparrow` / `sparrow-sensitive-filter-*`，
> 形态为 **core + spring 包装 + start（本地启动与测试，不参与 install/deploy）**，词库以 **yml 配置**承载。
> `evals/` 判卷（105 条 golden + 预算阈值）已建立并随门禁一起跑。
> 实现契约见 [`docs/implementation-plan.md`](docs/implementation-plan.md)。
> 使用方接入（怎么用自己的日志样本产出词库配置）：见 [`docs/consumer-config-guide.md`](docs/consumer-config-guide.md)。

## 现在能跑什么

```bash
mvn -q clean verify        # 构建 + 单测 + 集成测试 + 判卷 + 性能门禁（日常门禁）
node scripts/test/task.test.mjs     # 并行隔离脚本自测（node:test，零依赖）
```

> **本项目不接 CI**：门禁全部在本机执行，交付附命令输出与退出码；「没有 CI / 没有 lint」是已拍板取舍，不是待办。

业务工程门禁命令（见 `AGENTS.md`「Setup commands」）：

```bash
mvn -q clean verify        # 构建 + 单测 + 集成测试 + 判卷 + 性能门禁
mvn -q test                # 只跑单测
mvn -q -DskipTests install # 本地启动/单独构建 start 前：把 core/spring 装进本地仓库
mvn -q -pl sparrow-sensitive-filter-start test   # 只跑判卷与性能（需先 install）
mvn -q -pl sparrow-sensitive-filter-start spring-boot:run   # 本地启动（需先 install；端口 8786）
mvn -q dependency:tree     # 依赖清单复核
```

本地端到端验证端点（start 工程）：

```
POST http://127.0.0.1:8786/api/sensitive-filter/filter        # 单条过滤
POST http://127.0.0.1:8786/api/sensitive-filter/filter/batch  # 批量过滤
POST http://127.0.0.1:8786/api/sensitive-filter/export/csv    # 导出 CSV（BOM + 公式注入防护）
```
## 制度速查（单人 + AI）

```
1. 派活必给任务卡：目标 / 范围 / 非目标 / 验收标准 / 上下文 / 所有权。
   "非目标" 最有效 —— 不写，AI 就会扩张范围。
2. 改动的范围越靠核心（契约、词库格式、匹配语义、判卷标准），越要陪跑逐行 review，不许它自己做主。
3. AI 说"完成"不算完成：没有命令输出 / 截图 / 数字，就是没做完。
4. 验收顺序：先看「未覆盖/未验证」→ 再看证据 → 再看根因那句话 → 最后才读 diff。
5. 根因必须是类级别的一句话（"X 机制缺失，所以任何 Y 都会命中"），不是"这个坏了"。
6. 每次修复都要扫同族：同一模式在别处？其他入口？其他归一化维度？邻近失败形态？
7. 词库内容与格式 / 匹配语义 / API 契约 / 性能预算 / 判卷标准 = 人拥有，AI 不得自行修改。
8. 并行任务文件所有权不许重叠；重叠就串行。同时在飞的任务 ≤ 3。
9. 每个 AI 任务一个 worktree + 一套端口（基线 8786）；端口冲突直接失败，不许自动改。
10. 截图和日志只给路径，不入库。
11. 同一件活做第二次，就做成技能（.agents/skills/）。
12. 提交要小步、每批次一次、任务要分段、坑要写进 AGENTS.md 或技能。
13. 合并和上线永远留一个人工闸门。
```

## 制度落地件

| 文件 | 作用 |
|---|---|
| `AGENTS.md` | 人机边界、人拥有资产清单、交付证据规则、易错点速查、并行规则 |
| `.agents/skills/issue-fix/` | 修缺陷全流程（复现 → 根因 → 同族 → 抽象层修 → 表驱动测试 → 交付说明） |
| `.agents/skills/verify/` | 真实运行态验证 + before/after 证据 |
| `.agents/skills/contract-change/` | 契约变更：影响面清单 + 人工放行 |
| `scripts/task.mjs` | 并行任务隔离（worktree + 独占端口 + 注册表） |
| `scripts/test/task.test.mjs` | 隔离脚本自测 |
| `docs/task-ownership.md` | 任务所有权表与冻结区 |
| `docs/ai-collaboration-templates.md` | 任务卡 / 交付说明模板（R/C/L 分级） |
| `docs/collaboration-rhythm.md` | 协作节奏、闸门流程、验收窗口、复核点 |
| `docs/models.md` | 模型档位表（人维护；未登记一律 C3） |

制度来源：`C:/work/git/sparrow-dev-rule/single-person-ai-collab-guide.md`（通用版，跨项目生效）。

## 开源协议

本项目采用 [Apache License 2.0](LICENSE) 开源。

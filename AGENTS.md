# AGENTS.md

sparrow-sensitive-filter —— **敏感词 / 内容风控过滤服务**（Sparrow 家族工程之一，宿主在 `git@gitee.com:phk07083224/sparrow-sensitive-filter.git`）。

> **当前状态：可运行实现已落地。** 三模块工程（core / spring / start）已创建并通过 `mvn clean verify`；
> 技术栈已拍板（见下节），实现契约见 `docs/implementation-plan.md`。
> `evals/`（判卷 golden + budgets）已放行并建立，随 `mvn clean verify` 一起跑。
> 制度部分（人机边界、人拥有资产、交付证据、任务隔离）已经生效 —— 从现在起就按它执行。

制度来源：`C:/work/git/sparrow-dev-rule/single-person-ai-collab-guide.md`（通用版，跨项目生效）。
家族范例：`C:/work/git/sparrow-guard/`（同一套制度的已落地版本，可直接对照抄法）。

---

## 技术栈（已拍板，人拥有）

技术选型由人拍板，**AI 不得自行更改**；要改走 `contract-change` 流程。

| 项 | 结论 |
|---|---|
| 语言与运行时 | **Java 21** —— 源码与编译级别统一 `release 21` |
| 框架 | **Spring Boot 4.0.x**（锁定 4.0.10；Spring Framework 7 / Jakarta EE 11；与家族 `sparrow-db-rpc` 的 3.3.x **不同步**，是本工程独立拍板的结果） |
| JSON | **Jackson 3** —— `tools.jackson.*`（注解仍是 `com.fasterxml.jackson.annotation`）；版本由父工程 BOM 管理 |
| 构建 | Maven 多模块 |
| 坐标 | groupId `com.sparrow`，artifactId `sparrow-sensitive-filter-*`，包名 `com.sparrow.sensitivefilter.*` |
| 服务形态 | **可嵌入库 + 本地启动工程** —— `core`（内核）+ `spring`（Spring 包装/自动配置）+ `start`（本地启动与测试，**不参与 install / deploy**） |
| 词库形态 | **yml 配置** —— 词条以 yml 承载（内联或外部词库文件），不用 txt/csv/json |

> 详细实现契约见 `docs/implementation-plan.md`（已拍板决策台账 + API 契约 + 词库契约 + 实施批次）。

## Setup commands

```bash
mvn -q clean verify        # 构建 + 单测 + 集成测试（verify 阶段）
mvn -q test                # 只跑单测
mvn -q -pl sparrow-sensitive-filter-core test   # 只跑内核模块单测
mvn -q -DskipTests install # 本地启动/单独构建 start 前：把 core/spring 装进本地仓库
mvn -q -pl sparrow-sensitive-filter-start test              # 只跑判卷与性能（需先 install）
mvn -q -pl sparrow-sensitive-filter-start spring-boot:run   # 本地启动（需先 install；端口 8786）
mvn -q package             # 产出 jar（start 模块不产出可发布件）
mvn -q dependency:tree     # 依赖清单：新增或变更依赖时人工复核
```

隔离脚本自测（零依赖，不需要装任何包）：

```bash
node scripts/test/task.test.mjs
```

## 提交闸门（G1~G4，本项目不接 CI）

**已拍板：本项目没有 CI，也不接 CI。** 门禁全部在本机执行；「没有 CI / 没有流水线 / 没有 lint」不是待办、不是缺陷，AI 不得在交付或建议里重复提出。lint 暂未接入工具，不列为待办；若要接入由人拍板。

| 闸门 | 本项目落地 | 判据 |
|---|---|---|
| G0 路由 | 派活前在任务卡上标 `R0~R3`；`R3` 一律 L3 逐行或人直接落笔 | 未标风险级不许开工 |
| G1 机械 | 本机 `mvn -q clean verify`；diff 路径 ⊆ 任务卡范围；无新增 skip / 依赖 / 敏感信息 | 任一不满足不许提交 |
| G2 复算 | 证据 = 可重跑命令 + 退出码；同机干净 worktree 重跑一致 | 重跑不一致按造假处理 |
| G3 评审 | `R2` 以上换一个模型评审，只给任务卡 / diff / 证据，不给对话历史 | 根因未到类 / 同族未真扫 / 断言被放宽 → 打回 |
| G4 人闸 | 隔夜或换会话验收；`R3` 与人拥有资产逐行读 | 不在产出它的会话里合并 |

- 紧急合并用 `hotfix!:` 前缀，24 小时内补齐证据；只绕证据复算，不绕 G1 与人拥有资产。
- **约束优先级（不许并列）**：`AGENTS.md` > `.agents/skills/**` > 任务卡 > AI 默认判断。上位覆盖下位；任务卡与技能打架 → 停手上报，不许自己折中。

## Project layout

**已落地（制度件）**

```
.agents/skills/        技能唯一源（issue-fix / verify / contract-change）
.claude/skills/        符号链接，指向 .agents/skills/ —— 不要在链接里改内容
scripts/task.mjs       并行任务隔离：add / list / start / stop / remove
scripts/test/          隔离脚本自测
docs/                  制度模板 / 协作节奏 / 模型档位 + implementation-plan.md（实施方案）
```

**业务工程布局（core / spring / start / evals 均已创建）**

```
sparrow-sensitive-filter-core/     内核：归一化 / 词库查询 / 命中判定 —— 唯一真源，纯 Java，不依赖 Spring
sparrow-sensitive-filter-spring/  Spring 包装工程：yml 绑定 + 自动配置 + 业务规则接入内核
sparrow-sensitive-filter-start/   本地启动与测试工程：全量配置 + 端到端端点 + 判卷脚本，不参与 install / deploy
evals/                             判卷：golden 词例 + budgets.json（★ 人拥有）
```

## Code style

- **Java 21**：源码与编译级别统一 `release 21`；**禁止**使用 21 以上的语法或 API（构建 JDK 可能更新，产物要能在 JDK 21 上跑）。
- 包名 `com.sparrow.sensitivefilter.*`（Java 包名不带连字符）；Maven artifactId 用 `sparrow-sensitive-filter-*`。
- 公共 API 必须有 javadoc，写**约束与原因**，不写「做了什么」。
- 注释解释**为什么**，不解释做了什么；特别注明某个「看起来该简化」的写法是因为踩过什么坑。
- 失败一律**响亮化**：配置缺失、词库不可用、输入非法都必须显式抛错，**不得**降级为「悄悄放行 + 打日志」。
  （唯一例外：放行/拦截策略本身属于人拥有资产，见下节。）
- 能在构造/初始化时判定的配置错误，就不要留到运行时。
- **归一化 / 匹配策略 / 豁免判定各只能有一份实现**（落在 core）；其它入口只做转发，不另写一份。
- yml 词库文件一律 **UTF-8**；词条字段名属人拥有资产，改字段名走 `contract-change`。
- 单元测试用 JUnit 5，**表驱动**覆盖整类（入口 × 词条形态 × 归一化变体 × 状态）。
- 依赖下载走国内镜像：本机 Maven 已配阿里云镜像（`C:\Users\Administrator\.m2\settings.xml`）。

---

## 人机边界（AI 协作）

**AI 可以自己做主**：实现代码、单测、样板代码、重构、文档、跑验证命令并整理证据、扫描同族用例。

**必须先问人（人拥有，AI 不得自行决定）**：

- **技术选型与架构边界** —— 语言、运行时、服务形态、词库加载方式、模块拆分。
- **词库契约** —— 词条格式、词库文件布局、词库与代码的版本配套规则。
- **匹配语义** —— 最长匹配还是首个命中、白名单/豁免词的优先级、**fail-open 还是 fail-closed**（词库加载失败时放行还是拒绝）。
- **API 契约** —— 对外接口形态、请求/响应字段、错误码语义、状态码。
- **性能预算** —— 吞吐 QPS、P99 延迟上限、单次请求最大文本长度、内存上限。
- **判卷标准** —— golden 词例、误杀率/漏杀率阈值、评估预算（见下节清单）。
- **依赖增删与包版本、构建与门禁配置**。
- **密钥、对外发布、合并上线**。

> **铁律**：越靠核心（匹配语义、词库契约、性能预算、判卷标准），越要**陪跑 + 逐行 review**；越靠外围（样板、注释、文档）越可抽样。

**改动范围越靠核心，越要逐行读**；不要用「AI 说完成了」当验收结论。

## 人拥有资产清单（AI 改动需人工复核）

| 资产 | 路径（落地后回填具体路径） | 原因 |
|---|---|---|
| 词库与词条文件 | `sparrow-sensitive-filter-core/src/main/resources/wordbank/sensitive-wordbank.yml` | 词条内容 = 判卷输入的一部分，AI 擅自加词等于改测试数据 |
| 词库格式与版本规则 | 同上文件 + `docs/implementation-plan.md` §3 | 改名/改格式 = 静默失效，最难查 |
| 匹配语义与优先级规则 | `docs/implementation-plan.md` §6-§7（规则优先级 / 豁免顺序 / 合并取舍） | 改它等于改产品行为 |
| 性能预算与阈值 | `evals/budgets.json` | 放宽预算就能自己给自己发 Pass |
| 判卷标准 | `evals/golden/**`（绑定词库版本） | golden 属于人 |
| API 契约与错误码 | `docs/implementation-plan.md` §4（`SensitiveContentFilter` / `FilterOptions` / `FilterResult` / 异常分型） | 对外行为 |
| 构建与门禁配置 | `pom.xml` / 各模块 pom | 改门禁 = 自己放行自己 |
| 规则源与模型档位 | `AGENTS.md` / `.agents/skills/**` / `docs/models.md` | 放宽规则或自升档位 = 自己给自己发通行证 |
| 任何涉及密钥/权限/对外发布的文件 | 当前无；新增时一律人拥有 | 不可逆 |

## 交付证据规则

AI 说「完成」**不等于**完成。交付消息必须包含证据，三者至少一种：

1. **命令输出** —— 完整输出或关键行 + **退出码**；
2. **截图** —— 同状态、同尺寸的 before/after **绝对路径**；
3. **同机数字对比** —— before/after 数字表 + 工具版本行。

diff 摘要**不能**替代上面三种（它只说明「改了哪些文件」，不是「改动有效」的证据）。

**证据必须可重跑**：写成命令 + 退出码（可附 commit sha），能在同机干净 worktree 上重跑一致。本项目没有 `evidence` 脚本，也没有 CI 代跑 —— 手写的结论不算证据。

**交付消息开头带三行**：`Model: <family>-<version>` / `Risk: R0~R3` / `Task-Level: L1~L3`，便于事后归因返工与降档。

**每条交付必含「未覆盖 / 未验证」清单** —— 这一栏不许省，它是 AI 唯一会主动暴露自己的地方。没有脚本时，从本轮的测试/判卷/性能输出与探查范围反推，**不许写「无」**；截图等不可复算项必须显式标注。

**根因写成类级别一句话**：`<机制> 缺失/不对，所以任何 <X> 都会命中`。
反例：「词没过滤出来」；正例：「文本侧与词库侧各自实现了一套归一化函数且规则不同，所以任何包含全角字符或大小写变体的词条都不会命中」。

**必须扫同族**：修一处就要 `grep` 同函数/同配置键/同错误串，逐个配置项、逐个入口、逐个平台分支过一遍，并在交付里写明「扫了哪些、改了哪些、哪些没改及原因」。

**判卷标准不许偷改**：golden、阈值、断言、预算属于人。发现标准过时 → **停下说明，交人决定**，不得为了让测试变绿而改期望值、放宽断言或跳过用例。

**先自己跑，再问**：不要甩环境清单给用户；区分「没复现」与「不是 bug」。只有「缺的信息会阻塞下一步诊断」才问。

## 验收顺序（人侧）

1. 先读「未覆盖 / 未验证」清单
2. 再看证据是否对得上目标、能否在 3 分钟内重跑
3. 再看根因那句话是否类级别
4. 最后才读 diff（核心契约改动仍需逐行）

**不在产出它的会话里合并**：隔一夜或至少换一个新会话再看。`R2` 以上按风险加权抽样，`R3` 与人拥有资产逐行读 + 自己跑一遍。连续 2 轮验收不过就熔断：换模型 → 降档 → 只做诊断 → 人接手，不许第 3 轮硬试。

## 并行任务与隔离

- **同时在飞的任务 ≤ 3**；文件所有权**不许重叠**，重叠即串行；共享文件先冻结。
- 每个任务一个 worktree + 一套独占端口：

```bash
node scripts/task.mjs add <name>     # 建 worktree + 分配端口（冲突直接失败）
node scripts/task.mjs list            # 看板：分支 / worktree / 端口 / 状态
node scripts/task.mjs start <name>    # 起该任务运行态
node scripts/task.mjs stop <name>     # 停该任务运行态
node scripts/task.mjs remove <name>   # 停 → 删 worktree → 释放端口（顺序不可反）
```

- **端口基线 8786**（本工程专用，与家族其它工程错开）。**端口冲突必须响亮失败，绝不静默换端口** —— 静默换端口会让人误以为改动跑在自己知道的那个实例上。
- 所有权表：`docs/task-ownership.md`；合并顺序写死在里面。

## Commit conventions

- **小步提交**：每完成一个批次就提交一次，不攒到最后。
- Conventional commits：`feat:` / `fix:` / `docs:` / `refactor:` / `test:` / `chore:`。
- 直接提交到当前分支，不新建分支（任务隔离用 worktree 分支 `task/<name>`，由人合并）。
- AI 提交信息末尾带三行（便于事后统计返工）：
  ```
  Model: <family>-<version>   Task-Level: L?   Risk: R?
  Gates: G1 pass / G2 recomputed
  ```
- 文档只描述**当前**状态，不写历史变更记录、不写「早期版本……」这类对比。
- 截图与日志**只给路径，不入库**。

## 易错点速查

> 规则：**本节每一条都应当是「违反就会出事」的硬约束**。业务代码落地后，逐条把「待验证」升级为「具体文件:行 + 症状」。
> 坑的来源分两档：**【已验证】**＝本工程实测过；**【领域通用】**＝敏感词过滤领域的通用坑，代码落地后必须回填本工程的具体位置。

1. **【领域通用】归一化只能有一份实现。** 大小写、全半角、繁简、零宽字符、Unicode 规范化必须由**同一个函数**处理文本与词库两侧。
   两侧各写一份 ⇒ 必然漂移，症状是「配好的词不命中」，且改一个只影响一条路径。
2. **【领域通用】匹配策略必须唯一。** 最长匹配 / 首个命中只能有一套语义；不同入口（同步 API / HTTP / 批处理）不得各选各的。
   症状是同一段文本在不同入口判定结果不同。
3. **【领域通用】豁免词优先级必须写死并前置。** 白名单 / 豁免规则必须先于敏感词判定；顺序反了就是误杀。
4. **【领域通用】词库热更新不得出现半加载态。** 更新期间旧词库必须仍然可用；新词库加载失败时行为（保留旧库 / 报错）属于人拥有资产。
5. **【领域通用】词库与代码版本配套。** 判卷用的 golden 词例绑定具体词库版本；换词库必须同步换 golden，否则「通过」只是换了一批数据。
6. **【领域通用】fail-open / fail-closed 是产品决策，不是实现细节。** 词库不可用时放行还是拒绝 —— 属于人拥有资产，AI 不得自行决定。
7. **【已验证·技术栈】Jackson 3 的三个坑。** 包名 `com.fasterxml.jackson.*` → `tools.jackson.*`（**注解包名不变**，别全量替换 import）；
   `ObjectMapper` 不可变 → 必须 `JsonMapper.builder()…build()`；`JacksonException` 已继承 `RuntimeException` → 原来 `catch (IOException e)` 的地方语义变了。
   症状：编译不过，或异常不再被捕获而向上冒泡。
8. **【已验证·技术栈】Spring Boot 4 的三个坑。** `@ConfigurationProperties` **不再支持 public 字段直接绑定** → 一律构造器绑定；
   `@SpringBootTest` **默认不再提供 MockMvc / TestRestTemplate** → 显式 `@AutoConfigureMockMvc` 或用 `RestTestClient`；
   **Undertow 已被移除** → 只能用 Tomcat / Jetty。
9. **【领域通用】Spring 容器里的自定义规则会静默漏注册。** 自动配置里直接取容器 Bean 建规则快照，业务规则 Bean 尚未实例化时就拿不到 ——
   症状是"规则明明 `@Component` 了却不生效"，且不报错。解法：延迟注册 / 显式 registrar / 启动时打印已注册规则数自检，三选一。
10. **【已验证·本工程】字段名分隔符常量写成 `"\\r"` 会把字母 r 一起删掉。**
    Java 里 `"\\r"` 是"反斜杠 + r"两个字符，不是回车 —— 于是 `password` 被规范化成 `passwod`，全库失配。
    症状：所有字段类判定静默失效，一个都命中不了；写这类常量必须用真正的转义 `"\r"`。
11. **【已验证·本工程】键值正则的"值"部分必须排除大括号与方括号，且分隔符后要允许空白。**
    值写成 `[^\s,;]+` 时，`{"db":{"secret":"abc"}}` 会被外层那个非敏感键 `db` 连整个对象一起吞掉，
    后面的 secret 根本轮不到扫描；分隔符后漏掉 `\s*` 时，`密码: 123456` 这种"冒号 + 空格"写法直接不命中。
    症状：嵌套 JSON 漏判、冒号后带空格的键值漏判；两类都要有单测钉住。
12. **【已验证·本工程】"提示词 + 值"的邻近判定必须要求分隔符，否则普通文案被当成凭据。**
    `密码错误次数为3次` 若按"提示词后面随便跟一段就是值"，会把"错误次数为3次"整段脱敏。
    本工程的口径：同行取值必须紧跟 `： : ＝ = →`，跨行取值只认"提示词行的下一非空行"，最多看 2 行。
13. **【已验证·本工程】键名切词必须把"中英文交界"当词边界。**
    `日志password=secret` 若不切，整段中文连同 password 会被当成一个键名，末位词不是 password → 敏感字段名直接漏判。
    症状：**含中文前缀的日志整段漏杀**，而纯英文日志全正常，最难自查。
14. **【已验证·本工程】键值正则的"值"不能吞掉紧跟的中文文案。**
    值写成宽松字符类时，`password=secret后缀保留` 会把后缀一起替换掉 —— 敏感值是脱敏了，可日志信息也毁了。
    本工程口径：以标识符字符开头时，允许 `=` `:` `/` `%` 等敏感值常见字符
    （`Cookie: sid=abc`、`password=a=b` 不能被只脱敏前半段），但仍在空白、中文、
    逗号分号、括号、`?` 与 `&` 处停止；`?`/`&` 留给 URL 查询参数继续扫描。
    Cookie / Set-Cookie 的整行值按一条凭据处理：多个 `name=value` 对一起脱敏。
15. **【已验证·本工程】不可见字符不能靠码点白名单拦。**
    `TextNormalizer` 早期只列了 5 个零宽码点，实测软连字符（U+00AD）、U+180E、U+2061、LRM（U+200E）、
    变体选择符（U+FE0F）**各自**都能让 `pass\u00ADword=123456` 整条过关（7 种变体只拦住 1 种）。
    现口径：`Character.getType(c) == FORMAT` + 变体选择符区间 `U+FE00–FE0F` 与 U+034F；
    **不收全部 `Mn`**（泰文/印地文标记参与拼写，一刀切会把文本切碎）。
    症状：键名侧漏杀；值侧更隐蔽 —— `password=abc\u200B123` 只脱敏 `abc`，`123` 明文留在日志里。
16. **【已验证·本工程】分隔符判定作用在原文上，归一化管不到它。**
    正则与邻近判定都在**原始字符**上找 `： : = →`，而全角 `＝`（U+FF1D）不在其中 ⇒ `密码＝123456`、`password＝x` 全部漏杀，
    且 `ContextRule` 连疑似项都不记（走的是"提示词后面紧跟普通文字"那条分支）。
    结论：每加一个归一化维度，**必须同时检查"原文上判定的字符集合"**，否则归一化只覆盖了一半路径。
17. **【已验证·本工程】Windows 日志的 `\r` 会被当成"值"。**
    `ContextRule` 按 `\n` 切行却把行尾 `\r` 留在行内，于是 `密码：\r\n123456` 被读成"值是 `\r`" ——
    输出 `密码：[REDACTED]\n123456`：**看着已脱敏，密码原样在下一行**。切行时必须把 `\r` 一并切掉。
18. **【已验证·本工程】`@ConfigurationProperties` 的嵌套键与平铺属性名不能错配。**
    `application.yml` 写 `wordbank.location`，record 却声明 `wordbankLocation`（只绑 `wordbank-location`）⇒
    Relaxed Binding **不会**把点号当成驼峰，那行配置被静默丢弃；只是默认值恰好相同才没暴露。
    症状：改词库位置不生效、"以为在用外部词库、其实还是内置的"。配置键的层级必须由 record 结构定义，
    并加一条"改配置 → 真的换词库"的测试。
19. **【已验证·本工程】规则产出的区间必须显式校验。**
    `SensitiveMatch` 只校验 `start ≥ 0`、`end > start`，不校验 `end ≤ 原文长度` ⇒ 越界区间会让
    `substring` 抛 `StringIndexOutOfBoundsException`，调用方 `catch SensitiveFilterException` 兜不住，
    "过滤失败"被伪装成"程序 bug"。现在 `DefaultSensitiveContentFilter` 统一校验并转成
    `SensitiveFilterExecutionException`（含规则返回 null 列表、列表里的 null 元素，
    以及内置规则 —— 内置规则也必须走同一层异常转译，否则它们内部抛出的
    `IllegalArgumentException` 同样会绕过调用方的 `catch SensitiveFilterException`）。
    内置规则 ID 也是保留字：自定义规则占用 `field-name` / `pattern` / `context-hint`
    必须失败，否则统计与合并取舍里会出现两个同名来源。
20. **【已验证·本工程】引号值必须认转义，跨行取值必须封顶。**
    值写成 `"[^"\r\n]*"` 时，`{"password":"a\"b"}` 会在 `\"` 的引号处截断 ⇒ 输出
    `{"password":"[REDACTED]"b"}`：值漏一半、JSON 结构还被脱坏。现在写成 `"(?:[^"\\\r\n]|\\.)*"`。
    另外分隔符后的空白早期是 `\s*`（无上限），`password:` 后面隔三行的一段文案都会被当成密码；
    现在限定最多 2 个换行（与 `ContextRule` 的"最多看 2 行"对齐），且**跨行取到的值若后面紧跟分隔符就丢弃**
    （`password:\nuser=jack` 里的 `user` 是下一个键，不是值）。
21. **【已验证·本工程】规则级优先级必须随命中一起传递，否则 `priority()` 是死契约。**
    合并阶段只拿得到 `SensitiveMatch` 列表，拿不到产出它的规则。`priority()` 不写进命中 ⇒
    自定义规则写多少都不生效（文档 §7.3 说"规则优先级先于类型优先级"，实现却只比类型）。
    现在 `SensitiveMatch` 带 `priority`，过滤器负责把 `rule.priority()` 填进去；
    规则不覆写时保留命中自带的类型优先级（内置规则产出的是 PASSWORD/TOKEN 这类具体类型，不该被 CUSTOM=10 覆盖掉）。
22. **【已验证·本工程】引号取值必须认转义，且邻近规则不能另写一份。**
    `ContextRule` 早期有两条取引号值的路径，一条 `indexOf`、一条正则 `"[^"]*"`，都不认转义 ——
    `密码："a\"b"` 与 `<input type="password" value="a\"b">` 都在 `\"` 处截断，输出
    `密码："[REDACTED]"b"`：值漏一半、结构还坏了，而同一形态在 `FieldRule` 里正常。
    现在两条路径共用 `internal/QuotedText`，与字段规则的 `"(?:[^"\\\r\n]++|\\.)*+"` 同口径。
    每加一种引号形态，先问"是不是又写了一份"。
    空引号值（`密码：""`）是"值为空"，不是"没值"：不能落到跨行取值，否则下一行整行被脱敏
    （`密码：""\n用户登录成功` → 用户名没了）。
23. **【已验证·本工程】词库加载必须拒绝未知键。**
    SnakeYAML 对多余的键一声不吭：把 `exempt-values` 拼成 `exempt-value`，加载成功、豁免为空、
    `password=***` 会被再脱敏一层，只有启动日志里的"豁免 0 项"能看出异常。
    现在顶层与每条 sample 都做未知键校验，拼错直接启动失败 —— 配置拼写错误属于
    "必须响亮失败"的那一类。
    重复键、非字符串键、非 UTF-8 编码同样必须失败：SnakeYAML 默认后者覆盖前者，
    `InputStreamReader` 默认把非法字节替换成 U+FFFD（GBK 词库会加载成功但中文提示词永远不命中）。
24. **【已验证·本工程】不要留"配了不生效"的开关。**
    `enableJson` 存在过一段时间却没有任何实现：关掉它 JSON 照样脱敏（JSON 的 `"key":"value"`
    与普通键值对本来就是同一个结构，由字段规则统一判定）。这种开关比没有开关更糟 ——
    使用者会据此以为"某类内容已关闭/已开启"。已删除；`core` 的 `jackson-core` 依赖（零 import）也一并删除。
25. **【已验证·本工程】认证头延伸只能在同一行内。**
    `Authorization: Bearer\nuser=jack` 若用 `\s+` 找凭据，会把下一行 `user=jack` 整个吃掉
    （下一个字段的键一起消失，日志结构被破坏）。现在只允许 `[ \t]+`，且凭据 token 不跨行。

## 配套落地件

| 文件 | 作用 |
|---|---|
| `.agents/skills/issue-fix/SKILL.md` | 修缺陷全流程：复现 → 根因 → 同族 → 抽象层修 → 表驱动测试 → 交付说明 |
| `.agents/skills/verify/SKILL.md` | 在真实运行态验证改动并产出 before/after 证据 |
| `.agents/skills/contract-change/SKILL.md` | 契约变更（词库格式 / 匹配语义 / API / 性能预算）：强制影响面清单 + 人工放行 |
| `scripts/task.mjs` | 并行任务隔离（worktree + 独占端口 + 注册表） |
| `scripts/test/task.test.mjs` | 隔离脚本自测 |
| `docs/task-ownership.md` | 任务所有权表与冻结区 |
| `docs/implementation-plan.md` | 实施方案：决策台账 / API 契约 / 词库契约 / 实施批次 |
| `docs/ai-collaboration-templates.md` | 任务卡 / 交付说明模板（含 R/C/L 分级） |
| `docs/collaboration-rhythm.md` | 协作节奏、闸门流程、验收窗口、复核点 |
| `docs/models.md` | 模型档位表（人维护；未登记一律 C3） |

> `.agents/skills/` 是技能的**唯一源**；`.claude/skills/` 是符号链接，**不要在链接里改内容**。
> 制度来源：`C:/work/git/sparrow-dev-rule/single-person-ai-collab-guide.md`（当前对齐 v1.2；本项目按「无 CI」落地）。

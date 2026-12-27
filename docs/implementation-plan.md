# sparrow-sensitive-filter 实施方案（最终版）

> 本文档是 `sparrow-sensitive-filter` 的**落地依据**，取代此前的初步方案。
> 文档只描述**当前**状态与已拍板决策，不写变更历史。
> 与 `AGENTS.md` 冲突时，以 `AGENTS.md`（制度）为准；本文描述实现细节。

---

## 0. 决策台账（已拍板，AI 不得自行更改）

| 决策项 | 结论 | 拍板时间 |
|---|---|---|
| 语言与运行时 | Java 21（源码与编译级别统一 `release 21`） | 2026-11-18 |
| 框架 | **Spring Boot 4.0.x**（锁定 4.0.10；Spring Framework 7 / Jakarta EE 11，最低 JDK 17，用 JDK 21） | 2026-11-20 |
| JSON | **Jackson 3**（`tools.jackson.*`，注解仍是 `com.fasterxml.jackson.annotation`） | 2026-11-20 |
| 坐标 | groupId `com.sparrow`，artifactId `sparrow-sensitive-filter-*`，包名 `com.sparrow.sensitivefilter.*` | 2026-11-20 |
| 工程数量 | **3 个**：core / spring 包装工程 / start 工程 | 2026-11-20 |
| 词库形态 | **yml 承载**（内联或外部文件），不用 txt/csv/json | 2026-11-20 |
| 词库写法 | **示例式 `samples`**：`text` + `sensitive`，加载期展开为字段名/提示词/紧邻提示词；不再提供 `fields` / `contextHints` / `patterns` 段 | 2026-11-24 |
| 识别目标 | **尽量识别并脱敏替换，不承诺 100%** —— 追求高召回，允许少量漏判与误判 | 2026-11-20 |
| 兜底策略 | 识别不确定时**默认标记并放行**（可配置为整条记录屏蔽） | 2026-11-20 |
| 判卷标准与性能预算 | **已放行**：`evals/golden/**` + `evals/budgets.json`（漏杀 ≤5%、误杀 ≤2%、P99 ≤20ms、吞吐 ≥300/秒） | 2026-11-20 |
| CI / 流水线 | **不接 CI**：门禁在本机执行（`mvn -q clean verify`），证据由命令输出与退出码承担；「没有 CI」不是待办 | 2026-11-22 |

> Spring Boot 4.x 与家族 `sparrow-db-rpc`（3.3.4 / Jackson 2.17.2）**不同步**，是本工程独立拍板的结果，不是笔误。

### 0.1 Boot 4 / Jackson 3 的既有坑（写在这里，避免踩第二遍）

| 坑 | 表现 | 本工程的应对 |
|---|---|---|
| Jackson 3 包名迁移 | `com.fasterxml.jackson.databind` → `tools.jackson.databind`；**注解包名不变** | core 不用 Jackson（JSON 由字段规则判定）；start 的判卷用 `tools.jackson.databind` |
| `ObjectMapper` 可变 → `JsonMapper` 不可变 | 直接 `new ObjectMapper()` 配置在 Jackson 3 里不再可变 | 需要 mapper 时一律 `JsonMapper.builder()…build()`，构建一次全局复用 |
| `JacksonException` 继承 `RuntimeException` | 原来 `catch (IOException e)` 的地方语义变了 | 捕获 Jackson 异常时显式 catch `JacksonException` |
| Boot 4 自动配置模块化 | `spring-boot-autoconfigure` 拆成 70+ 模块 | 自研自动配置只需 `AutoConfiguration.imports`（Boot 3 起的机制，Boot 4 不变） |
| `@ConfigurationProperties` 不再支持 public 字段直接绑定 | 字段绑定报错 | 一律用 **构造器绑定**（record 或构造器 + setter） |
| `@SpringBootTest` 默认不再提供 MockMvc/TestRestTemplate | 测试报缺 bean | 显式加 `@AutoConfigureMockMvc`，或用 Boot 4 的 `RestTestClient` |
| Undertow 已被移除 | 换容器报错 | start 工程用默认 Tomcat 11 |

---

## 1. 场景与目标

**使用场景**：系统页面展示采集到的日志列表，用户需要把日志**导出成文件**给其他人看。日志里可能出现密码等敏感信息，且**出现时机与出现形式不可预测**（可能是键值对、可能跨行、可能在 JSON 里、也可能只是一句"密码："后面跟一行数字）。

**目标**：在日志对外输出之前，尽可能识别出敏感内容并做不可逆替换，**不修改原始日志存储**。

**非目标**（明确不做，避免范围蔓延）：

- 不承诺 100% 识别。任意字符串在没有字段名、格式特征、上下文的情况下无法可靠判断是否为密码。
- 不做输出格式编码。CSV/Excel 的公式注入、HTML 转义属于导出层职责，本组件只管"哪些片段是敏感的"。
- 不做持久化、不引入数据库 / Redis / AI 服务。

---

## 2. 工程结构（3 个模块）

```text
sparrow-sensitive-filter/                    ← 父工程（聚合 + 依赖管理 + 门禁）
├── pom.xml
│
├── sparrow-sensitive-filter-core/            ← 内核：归一化 / 词库 / 判定 / 脱敏
│   ├── pom.xml
│   └── src/main/java/com/sparrow/sensitivefilter/core/
│       ├── SensitiveContentFilter.java          统一入口（接口 + 工厂）
│       ├── DefaultSensitiveContentFilter.java   默认实现
│       ├── FilterOptions.java                   单次调用的行为开关
│       ├── FilterResult.java                    结果（含统计，不含原文）
│       ├── SensitiveType.java                   敏感类型枚举
│       ├── SensitiveRule.java                   **唯一** 规则 SPI
│       ├── SensitiveMatch.java                  命中区间
│       ├── SensitiveRuleRegistry.java           规则注册中心（不可变快照）
│       ├── RedactionStrategy.java               脱敏策略（整段替换 / 部分掩码）
│       ├── FallbackPolicy.java                  识别不确定时的兜底策略
│       ├── SensitiveFilterException.java        异常基类
│       ├── rule/                                 内置规则：字段 / 键值（含 JSON）/ 格式 / 邻近
│       ├── wordbank/                             词库模型与加载
│       └── internal/                             归一化、位置映射、区间合并
│
├── sparrow-sensitive-filter-spring/          ← Spring 包装工程：yml 绑定 + 自动配置 + 规则接入
│   ├── pom.xml
│   └── src/main/
│       ├── java/com/sparrow/sensitivefilter/spring/
│       │   ├── SensitiveFilterProperties.java
│       │   ├── SensitiveFilterAutoConfiguration.java
│       │   └── SensitiveRuleRegistrar.java      业务规则显式注册入口
│       └── resources/META-INF/spring/
│           └── org.springframework.boot.autoconfigure.AutoConfiguration.imports
│
├── sparrow-sensitive-filter-start/           ← 本地启动与测试工程（不 install / 不 deploy）
│   ├── pom.xml
│   └── src/main/
│       ├── java/com/sparrow/sensitivefilter/start/
│       │   ├── SensitiveFilterStartApplication.java
│       │   ├── SensitiveFilterController.java   /filter 与 /filter/batch
│       │   ├── CsvExportController.java         /export/csv
│       │   ├── CsvLogExporter.java              CSV 编码（UTF-8 BOM / 公式注入防护）
│       │   └── FilterExceptionHandler.java      异常 → HTTP 状态码（500 / 400）
│       └── resources/application.yml            **全量配置**（词库 + 开关 + 端口）
│
└── evals/                                    ← 判卷：golden 词例 + budgets.json（★ 人拥有）
    ├── budgets.json
    └── golden/
```

### 2.1 三模块职责

| 能力 | core | spring | start |
|---|---|---|---|
| 归一化 / 词库加载 / 命中判定 / 区间合并 / 脱敏替换 | ✓ | | |
| 内置检测器与内置规则 | ✓ | | |
| 规则注册中心、不可变快照、原子替换 | ✓ | | |
| yml 配置绑定 | | ✓ | |
| Spring Bean 注册与自动配置 | | ✓ | |
| Spring 容器里的自定义规则接入 Core | | ✓ | |
| 可运行的启动工程 + 全量配置 | | | ✓ |
| 对外发布 / 被其它工程依赖 | ✓ | ✓ | ✗ |

### 2.2 依赖方向

```text
start ──> spring ──> core ──> SnakeYAML（仅词库 yml 解析）
```

> `start` 另外依赖 Jackson 3：只用于判卷脚本读 `budgets.json` / `golden/*.jsonl`。

硬约束：

- `core` **不依赖** Spring Framework / Spring Boot / Spring Context（用 `maven-enforcer-plugin` 的 `bannedDependencies` 挡住）。
- `spring` 依赖 `core`；`start` 依赖 `spring`。
- `core` **不依赖** Jackson：JSON 里的 `"key":"value"` 与普通键值对是同一个结构，不需要独立解析器。
  除 SnakeYAML（词库 yml）与日志门面外，`core` 保持零第三方依赖。

### 2.3 start 工程不参与发布

`sparrow-sensitive-filter-start/pom.xml` 中显式声明：

```xml
<properties>
    <maven.install.skip>true</maven.install.skip>
    <maven.deploy.skip>true</maven.deploy.skip>
</properties>
```

- 它**参与 reactor 构建**（`mvn clean verify` 会构建并测试它），但产物不进本地仓库、不发布到远端。
- 其它工程**不得**依赖它；`core` 与 `spring` 才是对外交付物。
- 端口：`server.port: 8786`（与本仓库端口基线一致；隔离任务的端口由 `scripts/task.mjs` 在 8786 之上分配，不冲突）。

---

## 3. 词库契约（yml，人拥有）

词库是**判卷输入的一部分**。AI 不得自行增删词条 —— 增删词条等于改判卷数据，走 `contract-change`。

### 3.1 文件结构

内置词库：`sparrow-sensitive-filter-core/src/main/resources/wordbank/sensitive-wordbank.yml`
外部覆盖：启动工程可用 `sparrow.sensitive-filter.wordbank.location` 指向外部文件。
使用方如何依据自己的日志样本产出词库（采样 → 抽词条 → 校准 → 回归集）：见 [`consumer-config-guide.md`](consumer-config-guide.md)；该文是操作指南，不改变本节契约。

> 词库只保留**一份**，放在 core 里：普通 Java 工程与 Spring 工程共用同一个文件。
> 放两份必然漂移，而漂移的表现是"某些部署环境脱敏，某些环境不脱敏"——最难查的那种问题。

```yaml
version: 1                       # 词库版本；golden 词例必须绑定同一版本

default-adjacent-max-value-length: 64     # 可选：紧邻形态未单独写 max-value-length 时的默认上限
parse-json-string-values: true           # 可选：逐层反转义后再扫描，嵌套只脱最内层（默认 true）

samples:                         # 每条：一段示例 + 其中哪一段敏感
  - {text: "password=abc", sensitive: "abc", type: PASSWORD}
  - {text: "密码：abc", sensitive: "abc", type: PASSWORD}
  - {text: "密码abc", sensitive: "abc", type: PASSWORD, max-value-length: 10}

exempt-values: ["***", "******", "[REDACTED]", "[redacted]"]  # 已打码的值不再脱敏
exempt-names: []                 # 名字像敏感但值不敏感的字段名

disabled-patterns: []            # 关闭某类格式检测，如 [PHONE, BANK_CARD]
```

### 3.2 契约要点

- **使用方只写示例**：`text` 是示例文本，`sensitive` 是其中要脱敏的片段，必须在 `text` 中恰好出现一次。`text` 含冒号/等号时必须加引号。
- **形态由敏感片段前的字符决定，确定性展开**：
  - 前面是分隔符（`： : ＝ = → >`）→ 把分隔符前的词条登记为字段名；纯中文词条同时登记为邻近提示词。
  - 前面没有分隔符 → 登记为**紧邻提示词**：运行期支持 `提示词abc`、`提示词 abc`、`提示词是abc`、`提示词为abc` 四种写法；值只收英文/数字，最长受 `max-value-length` 约束（默认 64）。
  - 敏感片段等于整段示例 → **拒绝**：没有可复用的上下文，字面值匹配既易误杀，也容易把真实口令写进词库。
- **`type` 必填**；格式类类型（`PHONE` 等）不能通过示例定义。`PERSON_NAME` 可由示例声明为字段名 / 提示词 / 紧邻提示词。
- **`max-value-length` 可选**：该词条最多脱敏多少字符，超长按“没取到有效值”处理，**不截断脱敏**；分隔符/字段形态与紧邻形态都生效。
- **顶层 `default-adjacent-max-value-length` 可选**：只约束紧邻形态；不写时紧邻默认 64，字段/邻近不设上限。
- **顶层 `parse-json-string-values` 可选**：默认 `true`；开启时逐层反转义再扫描，`{"msg":"{\"password\":\"abc\"}"}` 这类嵌套只脱最内层；设 `false` 只按原文扫一遍。
- **字段名匹配基于规范化后的完整相等或显式别名**，不做任意 `contains`。规范化 = 去 `_` `-` `.` 后小写（`user_password` → `userpassword`），命中判定在规范化后进行。多词词条支持“末尾词序列相等”：`Hai-Api-Key` → `apiKey`、`Hai-user-name` → `username`，但单个 `key` / `name` 不匹配。用户 / 工号标识同理：`work.id`、`user.id`、`Hai-user-code` 由 `workId` / `userId` / `userCode` 命中（类型 `CUSTOM`），单个 `id` / `code` 不匹配。
- **豁免优先级高于一切敏感判定**：命中 `exempt-names` / `exempt-values` 的值直接跳过，不再脱敏。
- **格式类默认全开**，只在 `disabled-patterns` 里列要关闭的类型。
- **词库版本与 golden 绑定**：`evals/golden/**` 每行 `wordbank-version` 与 `evals/budgets.json` 的 `wordbankVersion` 必须与词库 `version` 一致；换词库必须同步换 golden。
- **词库内容不得写在 YAML 之外的地方**：Java 里只保留**算法**（身份证校验位、Luhn、字段名规范化规则、邻近窗口长度），不保留**词条内容**。
- yml 文件一律 UTF-8；未知键、未知类型、同名词条类型/长度冲突一律加载期失败。

---

## 4. Core 对外 API 契约

### 4.1 统一入口

```java
package com.sparrow.sensitivefilter.core;

public interface SensitiveContentFilter {

    String filter(String content);

    String filter(String content, FilterOptions options);

    FilterResult filterWithDetails(String content);

    /**
     * 过滤文本并返回统计，同时使用指定选项。
     */
    FilterResult filterWithDetails(String content, FilterOptions options);

    static SensitiveContentFilter createDefault() { ... }
}
```

约定：

- `null` 输入 → 返回 `null`；空串 → 返回空串；无命中 → 返回原文。
- **处理失败一律抛 `SensitiveFilterException` 及其子类，绝不回退返回原文。**
- **过滤单元 = 一条日志记录**（一条 message，**可含多行**）。调用方按记录切分，**不按行切** —— 按行切会让 JSON 碎掉、邻近判定失效。
- 单次输入长度**不再设上限**：超过 `FilterOptions.maxLength` 的文本在内部按行首分块扫描
  （块间带跨行上下文，命中按起点归属去重），任意总长都会被完整过滤。
  `maxLength` 的含义是**分块大小**，不是拒绝阈值。
- **分块不得改变判定语义**：块边界只落在行首；单行超过分块大小时整行作为一块（不从中切，
  否则引号值/整行 Cookie 会被切成两半）；PEM 私钥块跨行时窗口扩展到整块。
  自定义规则的 `detect` 会被按块多次调用，实现不得依赖"一次拿到全文"。

### 4.2 FilterOptions

```java
public record FilterOptions(
        String replacement,          // 全局兜底替换串
        boolean enableField,         // 字段名 / 键值对（含 JSON 的 "key":"value"）
        boolean enablePattern,       // 格式类（手机号 / 身份证 / JWT / 私钥 等）
        boolean enableContext,       // 邻近（提示词 + 邻近值）与人名规则
        int maxLength,               // 分块大小（单次扫描最大字符数），默认 65536
        FallbackPolicy fallback      // 识别不确定时的兜底：MARK_AND_PASS / BLOCK_RECORD
) {
    public static FilterOptions defaults() { ... }
}
```

> 没有 JSON 开关：JSON 里的 `"key":"value"` 与普通键值对是同一个结构，由字段规则统一判定
> （"文本路径命中、JSON 路径漏判"这种分裂正是要避免的）。转义引号（`"a\"b"`）、数字/布尔值都在同一条规则内处理。

### 4.3 FilterResult

```java
public record FilterResult(
        String content,                 // 脱敏后的文本
        boolean filtered,               // 是否发生替换
        boolean blocked,                // 是否整条屏蔽（仅 BLOCK_RECORD 策略下可能为 true）
        int matchCount,                 // **合并后**的区间数（不是各检测器命中数之和）
        Set<SensitiveType> sensitiveTypes,
        Set<String> ruleIds,            // 只含规则 ID，不含命中片段
        List<String> suspects           // 疑似未定位的提示词标签（如 "PASSWORD"），**不含值**
) {}
```

结果**不保存**原始敏感值、命中片段或任何可逆映射。

### 4.4 敏感类型

```java
public enum SensitiveType {
    PRIVATE_KEY, PASSWORD, SECRET, TOKEN, JWT, AUTH, SESSION,
    PHONE, ID_CARD, BANK_CARD, EMAIL, PERSON_NAME, CUSTOM
}
```

每个类型自带 `priority()`：合并冲突时类型优先级高者胜。**不依赖枚举声明顺序** ——
声明顺序一旦被后人调整，合并结果就会静默改变。`PERSON_NAME` 位于 `EMAIL(45)` 与 `CUSTOM(10)` 之间（`40`）：
人名属于个人信息，但不盖过凭据 / 证件类判定。

### 4.5 唯一规则 SPI

```java
public interface SensitiveRule {

    String id();                       // 全局唯一，重复时按注册策略报错，不静默覆盖

    SensitiveType type();

    int priority();                    // 合并冲突时的取舍依据，越大越优先

    List<SensitiveMatch> detect(String content);
}
```

- **只有这一个 SPI**。内置规则与业务自定义规则实现同一个接口，走同一个注册中心 —— 避免出现两套注册路径后行为漂移。
- 实现必须**线程安全且无状态**（可被并发调用）。
- `SensitiveMatch` = `(start, end, type, ruleId)`，区间为 UTF-16 索引，须满足 `0 <= start < end <= content.length()`；**非法区间视为过滤失败**，不得忽略后继续。

### 4.6 规则注册中心

```java
public interface SensitiveRuleRegistry {
    void register(SensitiveRule rule);
    void unregister(String ruleId);
    Collection<SensitiveRule> getRules();     // 返回不可变快照
}
```

- 启动后使用**不可变快照**；运行期更新用**原子替换**整个快照，保证并发过滤时规则集合一致。
- 重复 ID：默认**启动失败**（响亮失败），可显式配置为覆盖。
- 规则集合为空时 → **启动期失败**，不静默放行（"配置缺失必须显式抛错"）。

### 4.7 脱敏策略

```java
public interface RedactionStrategy {
    String apply(String matchedText, SensitiveType type);
}
```

- 默认实现 `FullReplacementStrategy`：整段替换为 `FilterOptions.replacement`。
- 可注册按类型区分的策略（如手机号 `138****5678`、身份证保留前 6 后 4）。
- **默认全部类型都是整段替换**（最安全）；部分掩码是可选增强，需业务显式启用。

### 4.8 异常

| 异常 | 触发 | 调用方应对 |
|---|---|---|
| `SensitiveFilterException`（基类） | —— | 捕获它兜底 |
| `SensitiveFilterExecutionException` | 检测器内部错误、非法区间、词库不可用 | **中止导出**，绝不返回原文 |

异常消息**不得拼接原始输入、命中片段或敏感值**。

---

## 5. 归一化规格（唯一真源）

文本侧与词库侧必须使用**同一套**归一化函数 —— 两边各写一份必然漂移，症状是"配好的词不命中"，且改一处只影响一条路径。

归一化分两级：

| 级别 | 内容 | 是否改变长度 | 用途 |
|---|---|---|---|
| **L1 等长** | 全角 ASCII → 半角、全角空格 → 半角、大小写折叠 | 否（逐字符 1:1 映射） | 字段名 / 键名比较；可直接在原文上定位 |
| **L2 变长** | 零宽字符（U+200B-200D、U+2060、U+FEFF）删除 | 是 | 值内容判定；**必须带位置映射表**回映原文 |

规则：

1. L1 逐字符映射，**任何会改变长度的折叠都不做**（含 `İ` 小写化这类特例）—— 长度一变，位置映射就得跟着复杂化，收益却只体现在个别字符上。
2. L2 处理时维护 `int[] originalOffsets` 映射表（归一化下标 → 原文下标），命中区间据此回映到原文；区间终点取"下一个归一化字符的原文下标"，保证被删除的零宽字符也被覆盖，不留残余。
3. 归一化只在**判定阶段**使用；**替换永远作用在原文**。
4. 归一化入口只有一处：`internal/TextNormalizer`，文本侧与词库侧都调它。
5. **v1 不做繁简转换**：完整繁简映射需要词典级数据，内核不引入这类依赖。词库侧把简体与繁体写法各写一条即可覆盖，"两侧规则不同"的问题也就不存在。

---

## 6. 检测与判定分层

```
输入（一条日志记录，可多行）
   │
   ├─ L1 精确命中：敏感字段名 → 键值对 / JSON key 的值
   ├─ L2 格式命中：手机号 / 身份证 / 邮箱 / 银行卡 / JWT / PEM 私钥
   ├─ L3 邻近命中：敏感提示词 → 后继值（下一非空行 / 同行冒号后 / 下一 token）
   │
   └─ 汇总 → 区间校验 → 合并 → 统一替换
```

| 层 | 判定依据 | 典型用例 | 状态 |
|---|---|---|---|
| L1 | 字段名（规范化后相等 / 别名） | `password=123456`、`"db":{"secret":"abc"}` | **P0** |
| L2 | 值的格式特征 + 合理性校验 | `13800138000`、`JWT xxx.yyy.zzz` | **P0** |
| L3 | 提示词 + 邻近关系 | `密码：\n123456`、`姓名：张三`、`张三<user@example.com>` | **P0**（本场景的核心） |
| L4 兜底 | 出现提示词但定位不到值 | `密码：<未取值>` | **P0**（默认标记放行） |

**L1 字段名匹配规则**（`rule/FieldNameMatcher`，按顺序）：

1. **全名相等**：规范化后整个键名与词库条目相同 —— `apiKey`、`dbPassword`。
2. **末位词相等**：切词后的最后一个词命中 —— `user_password` → `password`。
3. **末尾词序列相等**：末位多个词拼接后命中多词词条 —— `Hai-Api-Key` → `apiKey`、`Hai-user-name` → `username`；单个 `key` / `name` 不匹配。
4. **中文后缀**：末位词为纯中文时，允许以词库条目结尾 —— `用户密码` → `密码`。

切词边界 = 分隔符（`_ - . 空格`）+ 驼峰边界 + **中英文交界**。
中英文交界必须是边界：`日志password=secret` 若不切，整段中文会被当成一个键名，
末位词就不是 password，敏感字段名直接漏判 —— 而"日志里直接写 password="恰恰是最常见形态。

刻意**不做任意包含匹配**：`passwordHash`、`passwordPolicy` 里的 password 不是密码本身，
包含匹配会把它们一锅端。末位词规则让"password 在末尾才算数"这条语义自然成立。

**转义嵌套一律在文本层面处理**：不解析 JSON。三层写法共用同一条路径 ——
`{"password":"abc"}` 是原文本身；`{"msg":"{\"password\":\"abc\"}"}` 需要反转义一层；
`{\"msg\":\"{\\\"password\\\":\\\"abc\\\"}\"}` 需要反转义两层。实现是“逐层反转义 + 同一套键值正则重扫”，
每层都记录“解码字符 → 原文区间”的映射，命中再映射回原文，所以只替换最内层的值，
外层转义与结构保持不变。键名里的 `\uXXXX` 也在同一层反转义里解码（`{"pass\u0077ord":"abc"}`）。

选文本层面而不是结构化解析，是因为生产上的 JSON 报文经常因为过长被截断，
结构化解析会整段失败，而反转义与正则都不要求输入完整 —— 截断的报文仍能命中已有片段：

```text
{"password":"abc            → {"password":"[REDACTED]
{"msg":"{\"password\":\"abc → {"msg":"{\"password":"[REDACTED]
```

映射必须逐字符记录：`\"` 两个原文字符变成一个解码字符，命中区间直接按下标套回原文会整体错位。

**开关与边界**：`parse-json-string-values` 默认 `true`，控制是否做“逐层反转义 + 值内继续扫描”；
设为 `false` 时只按原文扫一遍（引号值整体视为一个值，不再往里看）。
反转义只解码 `\"`、`\\`、`\/`、`\uXXXX`，不解码 `\n` / `\t` —— 那会把日志里的换行变成真换行，
凭空改变行结构，进而影响“最多看 2 行”的取值口径。层数上限 16，实测 16 层转义嵌套仍能只脱内层。

**值内继续扫描**：键名不敏感时（例如 `msg`），从值的起点继续扫描，所以塞在字符串里的
`{\"password\":...}` 能被看见；键名敏感时值内部不再扫描 —— 引号值里的 `password=...`
属于同一个值，重复扫描只会把同一段内容拆成两个来源。

**值的边界**：以标识符字符开头时，允许 `=` `:` `/` `%` 等敏感值常见字符，
避免 `Cookie: sid=abc`、`password=a=b` 只脱敏前半段；但在空白、中文、逗号分号、括号、
`?` 与 `&` 处停止 —— `password=secret后缀保留` 只脱敏 `secret`，
`url=https://x?token=abc` 的查询参数还能被继续扫描。以中文开头时取整个词。
Cookie / Set-Cookie 的整行值按一条凭据处理：多个 `name=value` 对一起脱敏，不跨行。

**L3 邻近判定的窗口**（防止把后续几十行全屏蔽）：

- 同行：`提示词` + 分隔符（`： : = = →`）→ 同行剩余 token（到行尾或下一个分隔符）。
- 跨行：提示词所在行的**下一非空行**，且该行长度 ≤ 200 字符、且不含其它提示词、也不像另一个字段。
- 最多向后看 **2 行**，超出即放弃（记为 suspect）。
- **引号片段形态**：引号包裹的内容恰好等于敏感字段名或提示词时，其后第一个由 `:` 或 `=`
  引出的引号片段视为值 —— `<input type="password" value="abc123">` 属于这一类。
  下一个片段必须由 `:` / `=` 引出，否则它更可能是另一个键（`{"password":{"k":"v"}}` 不取）。
- **紧邻形态**（中文词条自动具备；英文词条需显式配无分隔符 sample）：支持 `密码abc`、`密码 abc`、`密码是abc`、`密码为abc` 四种写法；值只收英文/数字与 `_ . @ + - % /`，遇到汉字、空白、标点即停止；值长度受该词条 `max-value-length` 约束（默认 64），超长按“没取到有效值”处理并记疑似。
- **人名规则（`person-name`）**：读取词库中 `type: PERSON_NAME` 的中文提示词（如 `姓名`、`发件人`、`收件人`、`联系人`、`负责人`），只取分隔符（`： : = ＝ → >`）后紧随的 2~4 个汉字，不吞引号/反引号/转义换行/后续文案；连续汉字超过 4 个按没取到有效值处理，不截断脱敏。另支持邮箱显示名形态 `张三<user@example.com>` 与已脱敏邮箱的 `张三<[REDACTED]>`。`user_name` / `user.name` / `Hai-user-name` 等用户名键由字段规则整段替换值（明文、URL 编码、Base64 一并替换，不解码）。`ContextRule` 跳过 `PERSON_NAME` 提示词，避免通用取值吞掉结构字符。

**L4 兜底语义**（与 fail-closed 区分清楚）：

| 概念 | 触发条件 | 行为 |
|---|---|---|
| **fail-closed** | **处理失败**（检测器抛异常、词库不可用、区间非法） | 抛异常，中止导出 —— 绝不放行原文 |
| **兜底（识别不确定）** | 提示词存在但值定位不到 | 默认 `MARK_AND_PASS`：放行 + 记入 `suspects`；可配置 `BLOCK_RECORD` 整条屏蔽 |

用户已明确"尽量识别并脱敏替换，不承诺 100%"，因此**兜底默认放行并标记**，不默认整条屏蔽。

---

## 7. 区间合并与替换

1. 汇总各检测器命中。
2. 校验区间边界；非法 → `SensitiveFilterExecutionException`。
3. 重叠区间合并为**一个**区间。取舍规则（确定性，可测）：
   - 优先级：规则的 `priority()` 大者胜；
   - 同优先级：`SensitiveType.priority()` 大者胜；
   - 再同：`ruleId` 字典序小者胜。
4. **同一区域只替换一次**，不叠加、不重复替换。
5. 按起始位置**从后向前**替换，避免前面的替换改变后续索引。
6. `matchCount` = 合并后的区间数。

---

## 8. 失败策略（fail-closed 落点）

| 失败形态 | 行为 |
|---|---|
| 词库文件缺失 / 解析失败 / 为空 | **启动期失败**（响亮抛错），不静默放行 |
| 词库版本与 golden 不匹配 | 判卷时失败（不是运行时） |
| 规则 ID 重复 | 默认**启动期失败**；可显式配置覆盖 |
| 规则集合为空 | **启动期失败** |
| 检测器执行异常 | 抛 `SensitiveFilterExecutionException`，中止导出 |
| 命中区间非法 | 同上 |
| 单行超过分块大小 | 整行作为一块扫描，不切行、不报错 |
| 单条命中区间数超上限 | 抛 `SensitiveFilterExecutionException`，**不截断**（截断可能把残余敏感内容导出） |

> 当前版本**不支持词库热更新**：词库在启动期加载，变更需重启服务。
> 如果以后实现热更新，必须保留旧词库、禁止半加载态，更新失败不得降级为空库。

---

## 9. Spring 包装工程（`sparrow-sensitive-filter-spring`）

### 9.1 配置

```yaml
sparrow:
  sensitive-filter:
    enabled: true
    replacement: "[REDACTED]"
    max-length: 65536
    fallback: MARK_AND_PASS          # MARK_AND_PASS | BLOCK_RECORD
    wordbank:
      location: classpath:wordbank/sensitive-wordbank.yml
    detectors:
      field: true
      pattern: true
      context: true
```

配置原则：**YAML 管参数与词条，Java 管算法**。不在 YAML 里写复杂正则，不在 YAML 里写真实密码 / Token / 密钥。

`SensitiveFilterProperties` 用**构造器绑定**（Boot 4 不再支持 public 字段直接绑定）。

### 9.2 自动配置

```java
@AutoConfiguration
@EnableConfigurationProperties(SensitiveFilterProperties.class)
@ConditionalOnProperty(prefix = "sparrow.sensitive-filter", name = "enabled",
                       havingValue = "true", matchIfMissing = true)
public class SensitiveFilterAutoConfiguration { ... }
```

注册文件 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 内容为该类的全限定名。

### 9.3 自定义规则的接入（**启动顺序坑，必须延迟注册**）

在自动配置里直接 `objectProvider.orderedStream().forEach(registry::register)` 会踩坑：业务规则 Bean 若尚未实例化（`@Lazy`、条件装配、后置 Bean），**规则会被静默漏注册** —— 典型症状是"规则明明 `@Component` 了却不生效"，且不报错。

对策（三选一，推荐 a）：

- **a. 延迟注册**：`SensitiveContentFilter` 持有规则的 `Supplier`，首次使用时才解析并固化到规则快照；快照固化后规则集合不再变化。
- **b. 显式注册**：提供 `SensitiveRuleRegistrar`，业务侧显式 `registrar.register(new MerchantSecretRule())`。
- **c. 启动自检**：注册完成后打印"已加载规则数 + 规则 ID 列表"，并提供端点/方法核对。

无论哪种，**不得**出现"规则没注册上但没有任何提示"的情况。

---

## 10. start 工程（本地启动与测试）

- `SensitiveFilterStartApplication`：标准 `@SpringBootApplication`。
- `application.yml`：**全量配置**（词库位置、各检测器开关、兜底策略、端口 8786）。
- 提供本地验证端点（仅本地/测试用）：
  - `POST /filter` —— 传入一段文本，返回脱敏结果与统计（不含原文片段）。
  - `POST /filter/batch` —— 传入多条记录，返回逐条结果，便于人眼核对。
  - `POST /export/csv` —— 先脱敏再编码，产出 CSV（UTF-8 BOM + 公式注入防护）。
  - 错误语义：过滤失败 → 500（不回显内部消息）；参数非法 → 400。
    映射只在 start 工程生效，core / spring 不绑定 HTTP。
- **不参与 install / deploy**（见 §2.3）。
- 端点默认只绑定本机，且不返回任何命中原文。

---

## 11. 性能预算（已放行）

预算属于人拥有资产，已于 2026-11-20 放行，落盘在 `evals/budgets.json`。

| 指标 | 预算 | 实测基线（本机 JDK 25，单线程，10 KB 输入 × 1000 次） |
|---|---|---|
| 单次扫描分块大小 | 65536 字符（超过则按行首分块，不拒绝输入） | — |
| 单条 P99 延迟 | ≤ 20 ms（10 KB 输入） | P99 0.507–0.796 ms，平均 0.42–0.70 ms |
| 吞吐 | ≥ 300 次/秒（单线程，10 KB 输入） | 1500–2490 次/秒（随机器负载波动） |
| 内存上限 | 规则快照常驻 ≤ 32 MB | — |
| 邻近判定窗口 | 向后 ≤ 2 行，单行 ≤ 200 字符 | — |
| 最大命中数 | 单条 ≤ 1000 个区间（超出抛错，不截断） | — |

实测口径：`输入 10336 字符，1000 轮：平均 0.42–0.70 ms，P99 0.51–0.80 ms，吞吐 1500–2490 次/秒`
（同一台机器，随负载波动）。吞吐预算仍取 300：预算数值属人拥有资产，本轮未调整；
当前实测留出 5 倍以上余量，仍能拦住灾难性回归。
门禁比较时再乘 `perfToleranceFactor = 0.5`（允许比预算慢 2 倍）。

---

## 12. 判卷标准（已放行）

`evals/` 结构：

```text
evals/
├── budgets.json                 # 性能与阈值预算
├── README.md                    # 判卷口径与换词库的规矩
└── golden/
    ├── fields.golden.jsonl      # 字段名类用例
    ├── kv.golden.jsonl          # 键值对类用例
    ├── json.golden.jsonl        # JSON 类用例
    ├── patterns.golden.jsonl    # 格式类用例
    ├── context.golden.jsonl     # 邻近/上下文类用例
    ├── adjacent.golden.jsonl    # 紧邻（无分隔符）类用例
    ├── person-names.golden.jsonl # 人名（提示词 / 显示名 / 键值）类用例
    └── exemptions.golden.jsonl  # 豁免类用例
```

每行格式：

```json
{"id":"kv-001","input":"password=123456","expect":{"filtered":true,"types":["PASSWORD"]},"wordbank-version":3}
```

判卷口径（已放行）：

- **漏杀率** ≤ 5%（`expect.filtered=true` 但实际未脱敏的比例）。
- **误杀率** ≤ 2%（`expect.filtered=false` 但实际被脱敏的比例）。
- `expect.types` / `expect.suspects` / `expect.content` 是**逐条契约**：显式给出就必须满足，偏差直接判失败；
  多余类型只报告不判失败。
- `expect.filtered` 偏差只报告，按漏杀率/误杀率判定 —— 允许一定比例漏杀/误杀正是阈值存在的意义。
- **基础设施问题直接判失败**：词库版本与用例声明不一致、用例文件缺失、格式非法。
- 判卷跑在 `sparrow-sensitive-filter-start`（本地测试工程，不发布）里，随 `mvn clean verify` 一起跑。

当前判卷结果：**122 条用例，漏杀 0（0.00%），误杀 0（0.00%）**。

> 换词库必须三处同步：词库文件 `version`、golden 每行 `wordbank-version`、`budgets.json` 的 `wordbankVersion`。
> 对不上直接判失败 —— 防止"换了词库却用旧 golden 判通过"。

---

## 13. 测试矩阵

**表驱动**，覆盖整类：入口 × 词条形态 × 归一化变体 × 状态。

| 维度 | 取值 |
|---|---|
| 入口 | 同步 API / start 工程 HTTP 端点 / 判卷脚本 |
| 词条形态 | 键值对 / JSON（单行、多行 pretty、值换行）/ 邻近上下文 / 引号片段（HTML 属性）/ 纯格式值 / URL 查询参数 / SQL 片段 / 命令行参数 / 中英文混排 |
| 归一化变体 | 大小写 / 全角 / 零宽字符 / 下划线连字符 / 驼峰 / 中英文交界 |
| 位置 | 文本首 / 中段 / 尾 / 一行多项 / 跨行 |
| 状态 | 命中 / 豁免 / 无命中 / 疑似 / 分块 / 非法 JSON / 检测器抛异常 |

必测用例：

- `password=123456` → 值被替换
- `PASSWORD=123` → 被替换（大小写）
- `user_password=123` → 按规则被替换（下划线）
- `日志password=secret` → 被替换（**中英文交界**；不切词则整段中文被当成键名）
- `{"db":{"secret":"abc"}}` → secret 被替换（嵌套 JSON）
- `{"password":"123"}` → JSON Value 被替换，且**保留原始排版**
- 多行 pretty JSON 与"值换行"的 JSON → 被替换
- `url=https://example.com?token=abc` → **token 被替换**（URL 查询参数）
- `Cookie: sessionId=abc123` / `Set-Cookie: sid=abc; Path=/` → **整段 Cookie 值被替换**（多个 `name=value` 对一起处理）
- `password=a=b` / `credential=user:pass` → 全段替换（值里的 `=` `:` 不是分隔符；只脱敏前半段等于把后半段明文留在日志里）
- `app start --password=abc123` → 被替换（命令行参数）
- `SELECT * FROM t WHERE pwd='abc123'` → 被替换（SQL 片段 + 单引号值）
- `<input type="password" value="abc123">` → **值被替换**（引号片段形态）
- 不完整 JSON → 退回普通文本检测，不跳过
- `密码：\n123456` → 邻近判定命中
- 同一片段被多条规则命中 → **只替换一次**
- 长文本中段命中 → **只有敏感片段被替换，周围内容原样保留**
- `orderId=123456` / `tokenizer=abc` / `accessTokenExpires=123` → **保留**（不得因含敏感词根被脱敏）
- `passwordPolicy=xxx` → **保留**（末位词规则 + 豁免）
- `Hai-Api-Key: xxx` / `x-api-key=xxx` → 被替换（多词后缀匹配 `apiKey`）
- `user_name=xxx` / `user.name=xxx` / `Hai-user-name` → 值整段替换（`PERSON_NAME`，编码值不解码也一起替换）
- `work.id=xxx` / `user.id=xxx` / `Hai-user-code=xxx` → 值整段替换（`CUSTOM`；`workId` / `userId` / `userCode` 命中，单个 `id` / `code` 不匹配）
- `姓名：张三` / `发件人：李四` / `张三<[REDACTED]>` → 只替换姓名，不吞反引号、转义换行与后续文案
- 无信号裸人名 `| 2 | 赵帅 |` → 保留（已知边界）
- `password=***` → **保留**（值形态豁免）
- 检测器抛异常 → **不返回原文**
- 长文本 → 自动分块后仍完整脱敏（不抛限长异常）
- 长引号值（≥5K 字符）→ 不触发正则栈溢出，照常脱敏
- 多线程并发过滤 → 结果正确、规则一致
- Core 在**完全没有 Spring 依赖**的工程中可编译可运行（enforcer + 独立 smoke test）

**有意不覆盖的形态**见 `evals/README.md`「已知边界」：英文键名与值只隔一个空格、值在提示词之前、
无信号的裸值、跨空白的值、繁简变体、密文 —— 记在文档里而不是留白，免得"没覆盖"看起来像"覆盖了"。

---

## 14. 实施批次与门禁

| 批次 | 内容 | 交付判据 | 状态 |
|---|---|---|---|
| 1 | 父工程 + 三模块骨架 + 门禁 + enforcer | `mvn -q clean verify` 通过；`start` 未进本地仓库 | ✅ 已完成 |
| 2 | Core：归一化 + 词库加载 + 规则注册 + 区间合并 + 脱敏引擎 + 字段/键值检测 | 表驱动单测覆盖 L1 | ✅ 已完成 |
| 3 | Core：格式检测 + 邻近检测 + 兜底 + 豁免 | 表驱动单测覆盖 L2/L3/L4 | ✅ 已完成 |
| 4 | spring 包装工程：配置绑定 + 自动配置 + 延迟注册 + 启动自检 | 自动配置测试 + 规则生效验证 | ✅ 已完成 |
| 5 | start 工程：全量配置 + 端到端端点 + 导出链路（CSV 公式注入防护、UTF-8 BOM） | 本地实跑证据 | ✅ 已完成 |
| 6 | `evals/` golden + budgets + 性能基线 + 文档 | 判卷脚本输出 + 性能数字 | ✅ 已完成（2026-11-20 放行） |

门禁命令：

```bash
mvn -q clean verify                                          # 全量：构建 + 单测 + 集成测试
mvn -q -pl sparrow-sensitive-filter-core test                # 只跑内核单测
mvn -q -DskipTests install                                   # 本地启动/单独构建 start 前：装 core/spring
mvn -q -pl sparrow-sensitive-filter-start spring-boot:run     # 本地启动（需先 install；端口 8786）
mvn -q dependency:tree                                        # 依赖清单复核
```

**本项目不接 CI**：以上命令即 G1 门禁，在本机执行并交付退出码与关键行；G2 复算用同机干净 worktree 重跑。
「没有 CI / 没有流水线」不是待办项。依赖下载走国内镜像（本机 Maven 已配阿里云镜像 `C:\Users\Administrator\.m2\settings.xml`）。Spring Boot / Jackson 版本由**父工程 BOM 管理**，子模块不得自行覆盖版本号。

---

## 15. 影响面清单（技术栈变更 · contract-change 记录）

| 项 | 内容 |
|---|---|
| 变更的契约要素 | 框架版本（3.3.x → 4.x）、JSON 库（Jackson 2.17.2 → Jackson 3）、工程数量（2 → 3）、坐标与包名 |
| 变更前 → 变更后 | 见 §0 决策台账 |
| 兼容性 | **不兼容**：Boot 4 移除 Undertow、Jackson 3 包名迁移、`JacksonException` 变 RuntimeException、`@ConfigurationProperties` 不再支持字段绑定。本工程为新建工程，无存量调用方受影响 |
| 受影响的模块与文件 | 全部（新建）；`AGENTS.md` 技术栈表与布局同步更新 |
| 受影响的错误码 / 响应语义 | 新增 `SensitiveFilterExecutionException` 错误语义（输入超长不再报错：内部分块处理） |
| 需要同步更新的判卷标准 | `evals/golden/**` 已按新契约建立（wordbank-version 1） |
| 需要人提供的资源 | 真实日志样本（用于误杀率验证与性能基线） |
| 回滚方式 | 全部为新增文件，回滚 = 删除三模块 + 还原 `AGENTS.md` |
| 人工放行记录 | 2026-11-20 由人在会话中直接拍板：Spring Boot 4（后定为 4.0.10）/ Jackson 3 / 坐标 `com.sparrow.sensitivefilter.*` / 三模块 / 词库 yml / 尽量识别不承诺 100%；同日放行判卷标准与性能预算 |

---

## 16. 待人确认项

| 项 | 现状 | 状态 |
|---|---|---|
| 性能预算数值（§11） | 见 §11 表 | ✅ 已放行（2026-11-20） |
| 误杀率 / 漏杀率阈值（§12） | 漏杀 ≤ 5%、误杀 ≤ 2% | ✅ 已放行（2026-11-20） |
| 脱敏粒度 | 默认全部整段替换；部分掩码按类型可选 | 已按建议落地，可改 |
| JSON 是否保留原始排版 | **保留**（键值扫描定位原文区间，不重序列化） | 已按建议落地，可改 |
| 兜底策略 | 默认 `MARK_AND_PASS` | 已按建议落地，可改 |
| Spring Boot 4.x 具体版本 | 锁定 **4.0.10**（4.0.x 末版） | ✅ 已放行（2026-11-20） |

# 使用方配置指南：从真实数据到自己的词库

> 本文面向**接入方**（把本组件嵌进自己系统、或按 `start` 工程部署的人），说明怎样依据自己的日志样本产出一份合适的词库 yml。
> 词库格式与匹配语义的权威定义见 [`implementation-plan.md`](implementation-plan.md) §3 / §6；本文只讲**操作方法**，不新增契约。
> 使用方自己产出的词库与回归样本属于使用方自己的数据资产，由使用方评审维护。

---

## 1. 先划清边界：什么能靠配置解决

| 需求 | 能否只改配置 |
|---|---|
| 自己的业务键名（`dbPassword`、`payToken`、`用户口令`…） | ✅ 写一条 sample（如 `text: "dbPassword=abc"`, `sensitive: "abc"`） |
| 自己的中文/英文提示词（`密码`、`口令`、`密钥`…） | ✅ 写一条 sample（如 `text: "密码：abc"`, `sensitive: "abc"`） |
| 无分隔符的紧邻形态（`密码abc` / `密码 abc` / `密码是abc` / `密码为abc`） | ✅ 写一条无分隔符 sample（如 `text: "密码abc"`, `sensitive: "abc"`）；中文词条会自动补齐四种写法 |
| 人名（`姓名：`、`发件人：` 等提示词后的 2~4 个汉字；`user_name` / `user.name` / `Hai-user-name` 键值） | ✅ 写一条 sample（如 `text: "姓名：abc"`, `sensitive: "abc"`, `type: PERSON_NAME`；键值写 `user_name=abc`） |
| 用户 / 工号标识（`work.id`、`user.id`、`Hai-user-code`、`userId`、`userCode` 等键值） | ✅ 整段替换；写一条 sample（如 `text: "user.id=abc"`, `sensitive: "abc"`, `type: CUSTOM`），多词键按末尾词序列相等命中 |
| 名字像敏感但值不敏感（`authorization: none`、schema 里的 `"password":{"type":"string"}`） | ✅ 加进 `exempt-names` |
| 值本身已打码（`***`、`[MASKED]`） | ✅ 加进 `exempt-values` |
| 关掉某类格式检测（订单号被当成手机号） | ✅ `disabled-patterns: [PHONE]` |
| 加**新的格式正则**（车牌号、IP 段…） | ❌ 格式只有内置 6 种，改代码 |
| 加**新的敏感类型** | ❌ 改枚举 + 规则 |
| 改匹配语义（包含匹配、窗口行数、值边界） | ❌ 属匹配契约 |
| 改完不重启就生效 | ❌ 当前不支持热更新，需重启 |

一句话：**YAML 管词条与开关，Java 管算法**。凡是“换一种判定方式”的需求，都不是配置问题。

---

## 2. 准备样本

1. **采样要覆盖形态，不只覆盖数量。** 至少各取一批：键值对（`k=v`、`k: v`）、JSON（单行/多行）、多行文本、SQL、命令行参数、URL、HTML 属性、中英文混排。
2. **样本必须先去敏再保存。** 不要把真实口令/密钥写进样本文件、更不要写进词库。需要保留“形态”时用等长假值替换。
3. **每条样本一个人工期望值。** 建议直接写成 jsonl（与 `evals/golden/**` 同形，但放在你自己的目录、用自己的版本号）：

```json
{"id":"my-001","input":"2026-11-20 10:00:01 INFO 日志password=abc123 登录失败","expect":{"filtered":true,"types":["PASSWORD"]},"wordbank-version":1}
{"id":"my-002","input":"passwordPolicy=STRONG","expect":{"filtered":false},"wordbank-version":1}
```

> 不要直接把本仓库的 `evals/golden/**` 当自己的判卷集：它绑定的是本工程内置词库的版本与词条。

---

## 3. 从样本里抽候选词条

目标是产出三张候选清单，**全部要人工过一遍再加**。

### 3.1 键名候选（写成 sample 的 `text` / `sensitive`）

```powershell
# 抓 k=v / k: v 形态的键名，按出现次数排序
$keys = Get-Content .\samples.log -Encoding UTF8 |
  Select-String -Pattern '(?i)\b([A-Za-z_][A-Za-z0-9_.\-]{0,40})\s*[=:]' -AllMatches |
  ForEach-Object { $_.Matches } |
  ForEach-Object { $_.Groups[1].Value.ToLowerInvariant() }
$keys | Group-Object | Sort-Object Count -Descending |
  Select-Object -First 100 Count, Name
```

```powershell
# 抓 JSON 键名
Select-String -Path .\samples.log -Pattern '"([A-Za-z_][A-Za-z0-9_.\-]{0,40})"\s*:' -AllMatches |
  ForEach-Object { $_.Matches } | ForEach-Object { $_.Groups[1].Value } |
  Group-Object | Sort-Object Count -Descending
```

筛除噪声键（`timestamp`、`level`、`msg`、`thread`、`traceId`…），剩下的人工判断哪些是敏感键。

**加词条的三条硬规则：**

1. **只加完整业务键名，不加词根。** 匹配是“规范化后全名相等 → 末位词相等 → 纯中文后缀”，不是 contains。加 `pass` 不会命中 `userpass`；加 `id`、`no`、`key` 会大面积误杀。
2. **不用写分隔符变体。** 词库侧与文本侧都做归一化（去 `_ - . 空格`、全角转半角、小写），`dbPassword` 与 `db_password` 等价，写一条即可。
3. **中文键名按后缀生效。** `用户密码`、`登录口令` 这类纯中文末位词，只要以词条结尾就命中。

### 3.2 提示词候选（写成 sample 的 `text` / `sensitive`）

```powershell
# 抓"中文提示词 + 分隔符"的形态
Select-String -Path .\samples.log -Pattern '([\u4e00-\u9fa5]{2,8})\s*[:：=]' -AllMatches |
  ForEach-Object { $_.Matches } | ForEach-Object { $_.Groups[1].Value } |
  Group-Object | Sort-Object Count -Descending
```

提示词能在这些位置生效：

- 同行分隔符（`： : = ＝ = →`）之后；
- 提示词行的**下一非空行**（该行 ≤ 200 字符、不含其它提示词、不像另一个字段）；
- 引号片段形态（`<input type="password" value="...">`）。
- 无分隔符紧邻形态（`密码abc` / `密码 abc` / `密码是abc` / `密码为abc`）：值只收英文/数字与 `_ . @ + - % /`，默认最长 64 字符。

**最多向后看 2 行**，且值不能跨空白。英文键名与值只隔一个空格（`--password abc123`）配了也不命中；中文提示词可通过紧邻 sample 覆盖 `密码 abc` —— 见 §7。

### 3.3 格式类（对应 `disabled-patterns`）

先**全开**跑样本，按误杀情况再关。内置格式带合理性校验（身份证校验位、银行卡 Luhn、JWT 三段结构、PEM 块头），纯数字的订单号/流水号通常不会被误判；真正误杀多来自“长度像手机号的编号”，关掉 `PHONE` 前先确认业务里确实有手机号要脱敏。

---

## 4. 写出词库 yml

最小可用模板（**这是模板，不是本工程词库**；类型名必须与 `SensitiveType` 枚举一致）：

```yaml
version: 1                      # 使用方自己的版本号，每次改词条都要递增

default-adjacent-max-value-length: 64    # 可选：紧邻形态未单独写 max-value-length 时的默认上限
parse-json-string-values: true           # 可选：逐层反转义后再扫描，嵌套只脱最内层（默认 true）

samples:                        # 每条：一段示例 + 其中哪一段敏感
  - {text: "password=abc", sensitive: "abc", type: PASSWORD}
  - {text: "payPassword=abc", sensitive: "abc", type: PASSWORD}
  - {text: "apiKey=abc", sensitive: "abc", type: SECRET}
  - {text: "accessToken=abc", sensitive: "abc", type: TOKEN}
  - {text: "密码：abc", sensitive: "abc", type: PASSWORD}
  - {text: "口令：abc", sensitive: "abc", type: PASSWORD}
  - {text: "密钥：abc", sensitive: "abc", type: SECRET}
  # 无分隔符紧邻形态：密码abc / 密码 abc / 密码是abc / 密码为abc 共用；max-value-length 可选
  - {text: "密码abc", sensitive: "abc", type: PASSWORD, max-value-length: 10}

exempt-values: ["***", "[MASKED]", "<redacted>"]  # 值豁免，先于一切敏感判定
exempt-names: []                                  # 字段名豁免（重手段，见下）

disabled-patterns: []           # 默认全开；如 [PHONE, BANK_CARD]
```

要点：

- `samples` **不能为空**，空了启动直接失败。
- `text` 是示例，`sensitive` 必须是其中恰好出现一次的片段；`sensitive` 等于整段会被拒绝（没有前后文就无法复用）。
- `text` 里含冒号/等号时**必须加引号**（如 `text: "密码：abc"`），否则 YAML 会把它当成映射。
- 敏感片段前面是分隔符（`： : ＝ = → >`）→ 分隔符前的词条成为字段名；纯中文词条同时成为邻近提示词。
- JSON 示例（如 `{"password":"abc"}`）按字段展开。转义嵌套不靠解析 JSON：先逐层反转义，再用同一套键值规则重扫，并把命中映射回原文，所以 `{"msg":"{\"password\":\"abc\"}"}` 与 `{\"msg\":\"{\\\"password\\\":\\\"abc\\\"}\"}` 都只脱最内层的值；报文被截断时同样能命中。
- 敏感片段前面没有分隔符 → 紧邻提示词（如 `密码abc`）；支持紧贴、隔空白、隔“是/为”，值只收英文/数字，`密码错误` 不会被误杀。
- `type` **必填**；`PHONE / ID_CARD / EMAIL / BANK_CARD / JWT / PRIVATE_KEY` 是格式类，不能写进 `type`，只能用 `disabled-patterns` 关闭。`PERSON_NAME` 用于人名：中文提示词（`姓名`、`发件人` 等）只取分隔符后的 2~4 个汉字，`user_name=abc` 这类键值则整段替换（支持 URL 编码 / Base64）。
- `max-value-length` 可选：该词条最多脱敏多少字符；超长值按“没取到有效值”处理，**不截断脱敏**。
- 顶层 `default-adjacent-max-value-length` 可选：只约束紧邻形态；不写时紧邻默认 64，字段/邻近不设上限。
- 顶层 `parse-json-string-values` 可选，默认 `true`：开启时逐层反转义再扫描，字符串里再套一层（`\\\"password`）也按层处理，只脱最内层；设为 `false` 只按原文扫一遍。反转义是纯文本操作，不要求报文是合法 JSON，截断的报文照样命中。
- 文件必须 UTF-8；未知键、重复键、非字符串键、同名词条类型/长度冲突都会**启动报错**，不会静默忽略。
- 不要在 yml 里写真实密码/Token，也不要写正则（没有这个位置）。

指向外部词库：

```yaml
sparrow:
  sensitive-filter:
    wordbank:
      location: file:/opt/conf/my-wordbank.yml
```

启动日志会打印实际生效的词库位置、版本与词条数 —— **改完先看这行**，这是“配了到底生效没有”的唯一自检。

---

## 5. 校准循环

```
样本 → 跑过滤 → 分类（漏杀/误杀/suspects）→ 改词库 → 重启 → 再跑 → 固化回归集
```

本地起服务（需先 `mvn -q -DskipTests install`）：

```bash
mvn -q -pl sparrow-sensitive-filter-start spring-boot:run
```

批量跑样本（PowerShell，注意 UTF-8 字节流，否则中文提示词会乱码）：

```powershell
$contents = Get-Content .\samples.jsonl -Encoding UTF8 |
  ForEach-Object { ($_ | ConvertFrom-Json).input }
$json = @{ contents = $contents } | ConvertTo-Json -Depth 3 -Compress
$bytes = [Text.Encoding]::UTF8.GetBytes($json)
$resp = Invoke-RestMethod -Uri http://127.0.0.1:8786/api/sensitive-filter/filter/batch `
  -Method Post -ContentType 'application/json; charset=utf-8' -Body $bytes
$resp.results | Select-Object filtered, matchCount, sensitiveTypes, suspects
```

响应字段：`content`（脱敏后文本）、`filtered`、`blocked`、`matchCount`、`sensitiveTypes`、`ruleIds`、`suspects`。**不返回命中原文**，所以核对方式是比对 `content` 与样本输入。

按下面这张表处置，不要凭感觉加词：

| 现象 | 处置 |
|---|---|
| 该脱敏没脱敏，键名未命中 | 把**完整键名**写成一条 sample（`text: "完整键名=abc"`, `sensitive: "abc"`；先确认不是分隔符/大小写问题） |
| 该脱敏没脱敏，是提示词形态 | 写成 sample（`text: "提示词：abc"`）；确认值在分隔符后、或下一非空行、且不超过 2 行 |
| 该脱敏没脱敏，是紧邻形态 | 写成无分隔符 sample（`text: "提示词abc"`）；值只收英文/数字，且默认 ≤64 字符 || 该脱敏没脱敏，格式类 | 检查 `disabled-patterns` 是否关掉了对应类型 |
| 该脱敏没脱敏，属 §7 已知边界 | **接受**，写进你自己的“已知边界”清单，不要为它放宽全局规则 |
| 不该脱敏却脱敏了 | 优先加 `exempt-names` / `exempt-values`；其次收窄词条（删掉过短的词根） |
| 格式类误杀明显 | 把该类型加进 `disabled-patterns`；关前确认业务里这类数据确实不在导出范围 |
| 出现 `suspects` | 人工看那条文本：提示词在但值没定位到。必要时调 `fallback` |

`fallback` 二选一：`MARK_AND_PASS`（默认，放行并记 `suspects`）或 `BLOCK_RECORD`（整条屏蔽）。**改了会影响导出行为**，属使用方产品决策，别为了“测试全绿”随手改。

迭代节奏建议：每次只改一类（键名 / 提示词 / 豁免 / 格式），改完立刻重跑同一批样本，否则分不清是哪条改动起的作用。

---

## 6. 固化回归集

1. 抽样 50~200 条，人工标注 `expect.filtered`（能给 `expect.content` 更好，能钉住“替换位置正确、周围没被误伤”）。
2. 每条带 `wordbank-version`，与你词库的 `version` 一致；**每次改词条就递增 `version` 并同步回归集**。
3. 回归集放进版本库，跟词库一起评审；CI 没有就写成本机脚本，至少做到“改词库必重跑”。
4. 统计两个数：漏杀率 = 该脱敏却没脱敏 / 该脱敏；误杀率 = 不该脱敏却脱敏 / 不该脱敏。用你自己的验收阈值（本工程的 5% / 2% 只是本工程的预算，不构成对你的要求）。

---

## 7. 已知边界：配了也不会命中

以下形态是“尽量识别、不承诺 100%”的取舍，**加词条无解**（同 [`../evals/README.md`](../evals/README.md)）：

| 形态 | 例子 | 原因 |
|---|---|---|
| 英文键名与值只隔一个空格 | `app start --password abc123` | 英文键名不自动获得紧邻匹配；中文提示词可用 `密码 abc` 的紧邻 sample 覆盖 |
| 值在提示词之前 | `abc123 是密码` | 只能记为 `suspects`，供人工复核 |
| 无任何信号的裸值 | `login failed with secret abc123` | 无字段名/格式/上下文 |
| 跨空白的值 | `password=abc def` | 值以空白为界，只脱敏 `abc` |
| 繁简变体 | `詞典` | 内核不做繁简转换；词库侧简繁各写一条即可 |
| 密文 / 编码值 | Base64、加密串 | 无法可靠判断；但 `user_name` 等已识别的键值会整段替换，不要求解码 |
| 无信号裸人名 | 表格单元格 `\| 2 \| 赵帅 \|`、正文里的 `给沈志豪发条短信` | 没有提示词 / 键值 / 显示名信号；不做全量 2~4 汉字扫描（误杀面过大）；需要按名单拦截时由使用方写自定义 `SensitiveRule` |
| 值内再嵌套键值对 | `msg=password=123456` | 值按整体处理，二次扫描会误杀文案 |

如果业务上必须覆盖某条，那是**匹配语义变更**，需要改代码并走契约评审，不是配置能解决的。

---

## 8. 上线前检查清单

- [ ] 词库文件 UTF-8，`version` 已递增，回归集版本同步
- [ ] 启动日志打印的词库位置 / 版本 / 词条数符合预期（不是还在用内置词库）
- [ ] 用真实样本跑过一轮，漏杀 / 误杀都在自己的阈值内
- [ ] `max-length` 是分块大小而不是输入上限：按你最长的单条日志填一个合理的扫描块即可（超大单行会整行扫描）
- [ ] `replacement` 已确认（会直接出现在对外文件里）
- [ ] `fallback` 与 `detectors` 开关是团队确认过的，不是调试残留
- [ ] 样本与词库里没有真实口令/密钥
- [ ] 明确“改词库要重启”，并在发布流程里留了这一步

---

## 附录 A：给使用方 AI 的提示词（可直接粘贴）

> 用法：把提示词和**已去敏**的样本（建议 jsonl，每行至少含 `id`、`input`）一起发给你的模型；
> 首次用它产出词库，之后用第二段做迭代。产出必须**由人评审后**再落盘 —— 模型不知道你的业务语义。
> 两段提示词都刻意把“配置解决不了什么”写死，避免模型用加词条去假装覆盖。
>
> **产出是初稿，不是最终配置**：模型只能从样本里归纳候选词条，判不了“这个键在你们业务里算不算敏感”，
> 也验证不了真实运行态结果。落盘前至少还要补齐三样：业务侧对“敏感”的定义、真实回跑的分类结果、人工评审。
> **不要把未去敏的原始日志直接发给外部模型** —— 那等于把要防的东西先泄露一次；样本先打码，或改用本地模型。

### A.1 首次生成

```text
你是 sparrow-sensitive-filter 的词库配置工程师。任务：根据我提供的（已去敏）日志样本，产出一份可直接落盘的词库 yml。

## 先确认输入
开始前检查我是否给了这些；缺哪项就先问，最多 5 个问题，不要猜：
1. 已去敏的日志样本（每条一行，或 jsonl 带 input 字段）
2. 业务上哪些键/提示词算敏感（只给结论即可）
3. 现有词库 yml（首次生成可以没有）
4. 导出范围（全量日志 / 指定接口 / 指定业务）
5. 单条日志最大长度、替换串

## 硬约束（违反即错）
1. yml 只允许这些顶层键：version、samples、exempt-values、exempt-names、disabled-patterns、default-adjacent-max-value-length、parse-json-string-values。拼错键名会让服务启动失败，不要自创键。
2. version 必填整数；每次改词条必须 +1。
3. samples 必填且非空；每条必须有 text 与 sensitive，sensitive 必须是 text 中恰好出现一次的片段，且不能等于整段 text。
4. type 必填；只能取：PRIVATE_KEY、PASSWORD、SECRET、TOKEN、JWT、AUTH、SESSION、PHONE、ID_CARD、BANK_CARD、EMAIL、PERSON_NAME、CUSTOM；PHONE / ID_CARD / EMAIL / BANK_CARD / JWT / PRIVATE_KEY 不能写进 sample.type。PERSON_NAME 的中文提示词只取分隔符后的 2~4 个汉字；user_name 等键值整段替换。
5. max-value-length 可选，必须是正整数；超长值按“没取到有效值”处理，不截断。
6. disabled-patterns 只能写格式类类型：PHONE、ID_CARD、EMAIL、BANK_CARD、JWT、PRIVATE_KEY。
7. yml 里不能写正则、不能写真实密码/Token/密钥、不能写代码。
8. 文件必须是 UTF-8。

## 样本怎么写（匹配语义，别按“包含”理解）
- 归一化：去 _ - . 空格 制表 换行、全角转半角、删不可见格式字符、转小写。所以 dbPassword 与 db_password 等价，不要写两种。
- 字段名命中顺序：① 规范化后全名相等 → ② 切词后末位词相等（切词边界 = 分隔符 + 驼峰 + 中英文交界）→ ③ 末位词为纯中文时按后缀结尾。
- 不做任意包含：passwordHash、tokenizer、accessTokenExpires 不会因为含 password/token 而命中；user_password、日志password 会。
- 只给完整业务键名/提示词；禁止用 id、no、key、pass 这类短词根做前缀（会大面积误杀）。
- 中文键名靠后缀：用户密码、登录口令 会被“密码”/“口令”的 sample 命中。
- 无分隔符形态必须写成紧邻 sample（如 text: 密码abc）；中文词条支持 密码abc / 密码 abc / 密码是abc / 密码为abc 四种写法，值只收英文/数字与 _ . @ + - % /，遇到汉字、标点即停止。
- exempt-values 会去空白、去不可见字符、小写后比较，***、[MASKED] 照写即可。
- exempt-names 是重手段：只有某键在所有场景下值都不敏感才用；不要为了消一条误杀就豁免真实凭据键。

## 提示词怎么加（sample 的 text 用中文前缀）
- 有分隔符：text: 密码：abc → 同行分隔符 ： : = ＝ → 之后取值；也支持提示词下一非空行（≤200 字符、不含其它提示词、不像另一个字段）与引号片段形态。
- 无分隔符：text: 密码abc → 紧邻取值，支持紧贴/空白/是/为，值只收英文/数字。
- 最多向后看 2 行；有分隔符时值不能跨空白。
- 所以英文键名 `--password abc123`（只隔一个空格）、`abc123 是密码`（值在前）、无信号裸值 都不会命中；中文提示词的 `密码 abc / 密码是abc / 密码为abc` 由紧邻 sample 覆盖。

## 工作流程
1. 统计样本里出现的键名与提示词（给出出现次数），标出候选。
2. 有依据的写入 yml；不确定的放“待确认”，不要写入。
3. 输出后自检：键名拼写、类型名、samples 非空、version、UTF-8 安全字符。

## 输出格式（严格按顺序）
### 1. 结论摘要（3 行内：新增多少键名/提示词/豁免、关闭了哪些格式检测、风险点）
### 2. 完整 yml（可直接整份替换，带简短注释）
### 3. 逐条依据表
| 词条 | 类型 | 依据（样本 ID 或出现次数） | 误杀风险 |
### 4. 待确认（需要我拍板的事实，不要替我做决定）
### 5. 仍无法覆盖的样本
| 样本 ID | 形态 | 为什么配置解决不了 |
### 6. 验证命令（跑这批样本、看 filtered/suspects 的 PowerShell 或 curl）
```

### A.2 校准迭代

```text
你是 sparrow-sensitive-filter 的词库维护者。我给你：当前词库 yml、一批真实（已去敏）样本、以及每条的实际结果（filtered/types/suspects/脱敏后文本）。请只做最小必要改动。

规则：
1. 先分类：漏杀（应脱敏未脱敏）、误杀（不应脱敏被脱敏）、命中但位置/范围不对、suspects（提示词在但值没定位到）、已知边界。
2. 漏杀优先补完整键名或提示词；误杀优先补豁免或删掉过短词根；格式类误杀才考虑关 pattern。
3. 禁止为了让样本变绿而：关掉检测器、豁免真实凭据键、把短词根加进词库、放宽我对“敏感”的定义。
4. 属于已知边界（英文键名只隔一个空格、值在提示词之前、无信号裸值、跨空白、繁简、密文、值内嵌套键值对）的，不要硬配，列进“无法覆盖”。
5. 一次只改一类；每条改动必须对应至少一条样本 ID，写不出依据的改动不要提。
6. 输出：① 分类统计 ② 完整新版 yml（version +1）③ 改动表（词条/动作/依据样本/预期影响/风险）④ 仍然失败的样本与原因 ⑤ 需要改代码才能覆盖的需求（明确说“配置解决不了”）。
```

> 评审时的最小检查：模型有没有自创键名、有没有加短词根、有没有把“配置解决不了”包装成“已覆盖”、`version` 有没有递增。四条任一不满足，整份打回。

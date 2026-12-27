# 判卷标准（evals）

> 词例与阈值属**人拥有资产**。改这里 = 改判卷标准，走 `contract-change` 流程；
> **不得**为了让构建变绿而放宽阈值、删用例或改期望值。

## 目录

```text
evals/
├── budgets.json            # 性能与阈值预算
└── golden/
    ├── fields.golden.jsonl # 敏感字段名
    ├── kv.golden.jsonl     # 键值对形态
    ├── json.golden.jsonl   # JSON
    ├── patterns.golden.jsonl # 格式类
    ├── context.golden.jsonl # 邻近（提示词 + 邻近值）
    ├── adjacent.golden.jsonl # 紧邻（紧贴/空白/是/为，无字段分隔符）
    ├── person-names.golden.jsonl # 人名（提示词 / 显示名 / 键值）
    └── exemptions.golden.jsonl # 豁免
```

## 用例格式（每行一条 JSON）

```json
{"id":"field-001","input":"password=123456","expect":{"filtered":true,"types":["PASSWORD"]},"wordbank-version":1}
```

| 字段 | 必填 | 含义 |
|---|---|---|
| `id` | 是 | 用例 ID，全局唯一，便于报告里定位 |
| `input` | 是 | 输入文本（一条日志记录，可含换行，用 `\n` 转义） |
| `expect.filtered` | 是 | **是否应当脱敏** —— 判卷主口径，精确比对 |
| `expect.types` | 否 | 必须命中的敏感类型；**子集**比对，多余类型只报告不判失败 |
| `expect.suspects` | 否 | 必须出现的疑似项（提示词存在但值定位不到） |
| `expect.content` | 否 | **期望的脱敏后文本**，精确比对 —— 给出即钉住"替换位置正确、周围内容未被误伤" |
| `wordbank-version` | 是 | 绑定的词库版本 |

## 判卷口径

1. **`filtered` 偏差只报告，按漏杀率 / 误杀率判定** —— 允许一定比例的漏杀/误杀，正是阈值存在的意义：
   - 漏杀率 = 期望脱敏却没脱敏的条数 ÷ 期望脱敏的条数，预算 ≤ 5%
   - 误杀率 = 不该脱敏却脱敏的条数 ÷ 期望保留的条数，预算 ≤ 2%
2. **显式给出的 `types` / `suspects` / `content` 是逐条契约，偏差直接判失败**；
   `types` 多出的类型只报告，不判失败。否则“精确比对”永远只是打印信息。
3. **基础设施问题直接判失败**：词库版本与用例声明不一致、用例文件缺失、格式非法。
   这些问题不能被"阈值还差一点"掩盖过去。
4. **性能预算**同样在门禁里：实测 P99 与吞吐对比 `budgets.json`。
   延迟上限除以容差（允许更慢），吞吐下限乘以容差（允许更低）；当前 0.5 = 允许慢 2 倍。
   共享构建机负载不可控，硬卡 100% 会变成随机红灯。

## 跑法

```bash
mvn -q clean verify          # 全量构建 + 单测 + 判卷 + 性能门禁
# 只跑判卷与性能：start 依赖 core/spring，先 install 才能单独构建 start
mvn -q -DskipTests install
mvn -q -pl sparrow-sensitive-filter-start test
```

判卷跑在 `sparrow-sensitive-filter-start`（本地启动与测试工程）里，产物不发布。
evals 目录默认按 `../evals` 定位，可用 `-Devals.dir=<绝对路径>` 覆盖。

## 已知边界（有意不覆盖的形态）

下列形态**当前不脱敏**，是"尽量识别、不承诺 100%"的边界，不是 bug。记在这里是为了
不让"没覆盖"看起来像"覆盖了"：

| 形态 | 例子 | 为什么不做 |
|---|---|---|
| 英文键名与值只隔一个空格 | `app start --password abc123` | 英文键名不自动获得紧邻匹配；中文提示词可用 `密码 abc` 的紧邻 sample 覆盖 |
| 值在提示词之前 | `abc123 是密码` | 只能记为疑似项（`suspects`），供人工复核 |
| 无任何信号的裸值 | `login failed with secret abc123` | 没有字段名、格式特征、上下文，无从判断 |
| 跨空白的值 | `password=abc def` | 值以空白为界，只脱敏 `abc` |
| 繁简变体 | 詞典 里的 `詞` | 内核不做繁简转换（需词典级依赖），词库侧把简繁两种写法各写一条即可覆盖 |
| 密文 / 编码后的值 | Base64、加密串 | 无法可靠判断是否为敏感内容；已识别的 `user_name` 等键值会整段替换，不要求解码 |
| 无信号裸人名 | 表格单元格 `\| 2 \| 赵帅 \|`、正文里的 `给沈志豪发条短信` | 没有提示词 / 键值 / 显示名信号；不做全量 2~4 汉字扫描（误杀面过大） |
| 值内部再嵌套的键值对 | `msg=password=123456`、`{"msg":"password=123456"}` | 值按整体处理；二次扫描会把 `msg=password: please change` 这类文案误杀，属匹配语义取舍 |

## 换词库的规矩

1. 改 `sparrow-sensitive-filter-core/src/main/resources/wordbank/sensitive-wordbank.yml` 的词条；
2. **同时**把该文件的 `version` 递增；
3. **同时**把 `evals/golden/**` 每行的 `wordbank-version` 改成同一个值；
4. **同时**把 `evals/budgets.json` 的 `wordbankVersion` 改成同一个值。

三处版本对不上，判卷会直接失败 —— 这不是麻烦，是防止"换了词库却用旧 golden 判通过"，
那等于用一批旧数据给自己发 Pass。

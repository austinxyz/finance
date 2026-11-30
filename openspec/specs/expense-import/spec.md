# expense-import Specification

## Purpose
把每月各家银行/支付平台导出的 CSV，经规则分类与跨账户去重后，聚合成 `expense_records`
所需的「按 `expense_period` × `minor_category_id` 的月度金额」并写入数据库，
取代逐笔手输。

写入前先与远端对账：本次聚合有的小类写入，本次没有的**报告给用户**而非删除 ——
后端对开启 `is_protected` 的家庭拒绝一切删除。报告保证被修正规则淘汰的小类
不会在库中无声残留，清除动作由用户在应用内完成。

## Requirements

### Requirement: 目录驱动的来源发现

系统 SHALL 从 `~/finance-data/<YYYY-MM>/` 目录读取当月所有 CSV 文件，
按文件表头自动识别所属机构，并从目录名推导记账期间。
用户 MUST NOT 需要逐个列出文件名或手动指定期间。

#### Scenario: 识别目录下的多家 CSV

- **WHEN** `~/finance-data/2026-08/` 下有 Chase checking、Chase 信用卡、BOA、PayPal 四份 CSV
- **THEN** 系统识别出四个来源，报告每个文件解析出的交易笔数与所用解析器名
- **AND** 记账期间取为 `2026-08`

#### Scenario: 表头无法识别

- **WHEN** 目录下某个 CSV 的表头不匹配任何已注册解析器
- **THEN** 系统报错并打印该文件的表头内容与已注册解析器清单
- **AND** 拒绝继续处理，退出码非 0

#### Scenario: 目录不存在

- **WHEN** 指定期间对应的目录不存在
- **THEN** 系统报错并指出期望的目录路径，不创建空目录、不静默按零开支处理

### Requirement: 交易按交易日期归属期间

系统 SHALL 按每笔交易自身的日期归属 `expense_period`，
而非按文件所在目录或信用卡账单周期。
落在目录期间之外的交易 MUST 被过滤，且过滤笔数 MUST 报告给用户。

#### Scenario: CSV 含跨期交易

- **WHEN** `2026-08/` 目录下的 Chase 文件含 3 笔 2026-09 的交易
- **THEN** 这 3 笔被排除在 2026-08 的聚合之外
- **AND** 控制台报告「已过滤 3 笔非本期交易」，说明它们将在下月目录中处理

### Requirement: 规则驱动的可追溯分类

系统 SHALL 依据 `rules.toml` 中按文件顺序排列的规则对每笔交易分类，
第一条命中的规则生效。每笔交易的分类结果 MUST 携带命中的规则名。
规则文件 MUST NOT 包含兜底规则；未命中任何规则的交易归为 `UNKNOWN`。

分类动作限于：`EXPENSE`（计入统计）、`INCOME`、`TRANSFER`、`FUNDING`、`IGNORE`、`UNKNOWN`。
只有 `EXPENSE` 计入月度聚合。

规则 MAY 通过 `direction`（`"in"` / `"out"`）限定只匹配入账或出账。
`amount_min` / `amount_max` 比较的是金额绝对值，无法表达方向 ——
当同一关键词在两个方向上语义不同时（如网球：刷卡支出要计，球友还款是过路钱不计），
必须靠 `direction` 区分。非法取值 MUST 在加载期报错。

#### Scenario: 每笔分类可追溯

- **WHEN** 分类完成后生成 `review.csv`
- **THEN** 每一行都含「命中规则」列，值为具名规则或空（对应 `UNKNOWN`）
- **AND** 不存在被静默归类而无规则名的 `EXPENSE` 行

#### Scenario: 规则顺序决定优先级

- **WHEN** `rules.toml` 中「信用卡还款」规则排在商户规则之前
- **AND** 一笔描述为 `Payment to Chase card ending in NNNN` 的交易被处理
- **THEN** 它被判为 `TRANSFER`，不被任何商户规则抢走

#### Scenario: 规则文件非法时加载期失败

- **WHEN** `rules.toml` 中某条 `EXPENSE` 规则缺少 `category`，或 `category` 不在启用小类中，
  或 `desc` 正则非法，或 `FUNDING` 规则缺少 `funding_target`
- **THEN** 系统在加载阶段报错并指明是第几条规则、规则名、以及具体问题
- **AND** 不处理任何交易

### Requirement: 跨账户去重

系统 SHALL 保证同一笔真实消费只被计入一次。
信用卡消费 MUST 只从信用卡账单计入，对应的 checking 还款 MUST 判为 `TRANSFER`。
经 PayPal / Venmo 支付的消费 MUST 只从该平台账单计入，
对应的 checking 充值 MUST 判为 `FUNDING`。

#### Scenario: 信用卡还款不重复计账

- **WHEN** Chase checking 含一笔 `-4028.11` 的 `LOAN_PMT`（还 Chase 信用卡）
- **AND** Chase 信用卡账单含当月各笔消费
- **THEN** checking 的还款判为 `TRANSFER` 不计入
- **AND** 月度开支只反映信用卡账单上的消费明细

#### Scenario: PayPal 充值不重复计账

- **WHEN** Chase checking 含 3 笔 `PAYPAL INST XFER` 共 `-161.59`
- **AND** 同目录含 PayPal 账单，其中有对应的消费明细
- **THEN** checking 的 3 笔判为 `FUNDING` 不计入
- **AND** 月度开支只反映 PayPal 账单上的消费分类

### Requirement: 分类内退款冲抵

系统 SHALL 在聚合阶段将同一小类内的退款（正向金额）与消费冲抵，取净额。
净额 MUST NOT 作为负数或零提交给后端（`@DecimalMin("0.01")` 会拒绝）。

#### Scenario: 退款冲抵后仍为正

- **WHEN** 「食/饮食」当月有消费 `-100.00` 和退款 `+25.00`
- **THEN** 该小类聚合为 `75.00` 并提交

#### Scenario: 退款导致净额非正

- **WHEN** 某小类当月净额为 `0` 或负数
- **THEN** 该小类不出现在提交内容中
- **AND** 若远端已存在该小类的 USD 记录，由对账报告为残留（见「对账式写入」）

### Requirement: 写入闸门 — 未分类交易

系统 SHALL 在存在 `UNKNOWN` 交易时拒绝写入数据库，
并列出每笔的日期、金额、描述，退出码非 0。
`--allow-unknown` 开关 MAY 覆盖此闸门，将 `UNKNOWN` 归入「其他/未分类」
（`minor_category_id = 80`），且 MUST 在控制台明确打印被兜底的笔数与总金额。

#### Scenario: 有未分类交易时拒写

- **WHEN** 当月有 7 笔交易未命中任何规则
- **AND** 用户执行写入命令且未加 `--allow-unknown`
- **THEN** 系统拒绝写入，逐笔列出这 7 笔，提示在 `rules.toml` 补规则
- **AND** 数据库未发生任何变更

#### Scenario: 显式逃生舱

- **WHEN** 用户加 `--allow-unknown` 执行
- **THEN** 这 7 笔归入 `minor_category_id = 80`
- **AND** 控制台打印「7 笔未分类共 $X 已归入 其他/未分类」

### Requirement: 写入闸门 — 充值缺口

系统 SHALL 在存在 `FUNDING` 交易、但目录中缺少其 `funding_target` 对应来源的 CSV 时，
拒绝写入并指名缺失来源。`--allow-gaps` 开关 MAY 覆盖。

#### Scenario: 有 PayPal 充值但缺 PayPal 账单

- **WHEN** Chase checking 含 `funding_target = "paypal"` 的充值共 `$161.59`
- **AND** 目录中没有被识别为 PayPal 来源的文件
- **THEN** 系统拒绝写入，报告「有 PayPal 充值 $161.59 但缺 PayPal CSV，这部分开支会漏计」

### Requirement: 写入闸门 — 来源缺失

系统 SHALL 依据配置中声明的预期来源清单，检查目录是否包含每一家的 CSV，
缺任何一家即拒绝写入并指名。标记为 `manual` 的来源 MUST 每月提示用户手工补录，
且 MUST NOT 被当作已覆盖。`--allow-missing-sources` 开关 MAY 覆盖。

此闸门存在的理由：信用卡账单若漏导，在其他任何 CSV 中都不留痕迹
（不像 PayPal 充值会在 checking 留下记录），前两道闸门都无法发现，
月度总额会静默偏小。

#### Scenario: 信用卡账单漏导

- **WHEN** 预期来源清单含 `robinhood_card`
- **AND** 目录中没有对应文件
- **THEN** 系统拒绝写入并报告「缺少来源 robinhood_card」

#### Scenario: 标记为 manual 的来源

- **WHEN** `robinhood_card` 在配置中标记为 `manual`（确认无 CSV 导出）
- **THEN** 系统不因其缺失而拒写
- **AND** 每次运行提示「robinhood_card 需在 ExpenseBatchUpdate 页手工补录」

### Requirement: 重跑幂等

系统 SHALL 保证同一目录连续执行两次写入后，数据库状态一致，且不产生重复明细行。

明细的身份 SHALL 为 `来源 + 账号 + 交易日期 + 金额 + 原始摘要` 的哈希，
**外加该来源文件内相同哈希的出现序号**。序号 MUST 在导入端按文件内出现次序计算，
MUST NOT 按入库顺序计算 —— 重新下载的 CSV 行序不保证稳定，
按入库顺序计算会让部分重导产生重复行。

序号的作用域 MUST 是单个文件，MUST NOT 是整个期间。决定性的场景是两份**重叠**的
导出：同一笔交易在两个文件里各出现一次。按文件编号时两边都是 1，身份相同，
去重把它们合成一条；按期间编号会变成 1 和 2，两条不同身份双双入库，
当月金额翻倍。重叠导出在一次导入之内就会发生，所以这个作用域不能放宽。

没有序号则同一天、同一商户、同一金额的两笔真实交易会被认作一笔，
第二笔静默消失。

#### Scenario: 连跑两次

- **WHEN** 对同一目录连续执行两次写入命令
- **THEN** 第二次执行后该期间的明细与第一次完全相同
- **AND** 每个来源哈希 + 序号的组合仍只有一行

#### Scenario: 同日同额同商户两笔

- **WHEN** CSV 中含两笔均为 `2026-12-12 / SAMPLE CAFE / $18.00` 的交易
- **THEN** 入库为两条明细（序号 1 与 2）
- **AND** 重跑后仍是两条，不增不减

#### Scenario: 重新下载后行序改变

- **WHEN** 同一期间的 CSV 被重新下载，行序与首次不同但内容相同
- **THEN** 重跑不产生任何新增明细

### Requirement: 凭据与鉴权

系统 SHALL 从环境变量 `FINANCE_API_BASE`、`FINANCE_USERNAME`、`FINANCE_PASSWORD`
读取连接信息，登录换取 JWT 后调用 API。凭据 MUST NOT 出现在仓库中。

`family_id` MUST 在批量写入请求中携带。虽然 controller 会用
`AuthHelper.getFamilyIdFromAuth` 覆盖它，但 `@Valid` 在方法体之前执行，
而该字段带 `@NotNull` —— 省略它会在校验阶段被拒（HTTP 400），覆盖逻辑根本没机会运行。
客户端 SHALL 通过 `GET /api/family/default` 取得该值，
该端点使用同一个 `getFamilyIdFromAuth`，因此发送值与服务端替换值必然一致。

#### Scenario: 凭据缺失

- **WHEN** 执行写入命令但未设置 `FINANCE_PASSWORD`
- **THEN** 系统报错指明缺少哪个环境变量
- **AND** 不尝试写入、不静默跳过写入步骤

#### Scenario: 登录失败

- **WHEN** 凭据错误导致登录返回非成功响应
- **THEN** 系统报告认证失败并退出，退出码非 0
- **AND** 不进行任何写入或删除

#### Scenario: 携带 family id

- **WHEN** 客户端发起批量写入
- **THEN** 请求体含 `familyId`，取自 `GET /api/family/default`
- **AND** 未取得该值时拒绝发起写入，而非发送空值触发 400

#### Scenario: 默认不写库

- **WHEN** 用户未加写入开关执行命令
- **THEN** 系统只生成 `review.csv` 与聚合预览，不发起任何 API 调用
- **AND** 无需设置凭据即可完成分类核对

### Requirement: 金融数据不进仓库

CSV 原始文件 SHALL 存放于仓库外的目录（默认 `~/finance-data/`），路径可配置。
仓库中 MUST NOT 出现任何含账号、余额或商户明细的文件。
本地产出物（`review.csv` 等）MUST 被 `.gitignore` 排除。

#### Scenario: 产出物不被提交

- **WHEN** 工具生成 `review.csv` 与聚合预览到输出目录
- **THEN** 这些路径已被 `.gitignore` 覆盖
- **AND** `git status` 中不出现它们

### Requirement: 明细推送与派生聚合重算

系统 SHALL 推送**逐笔明细**而非按小类聚合的月度金额。
聚合由后端从明细重算（见 `expense-detail` 的「明细为准，聚合派生」）。

推送 SHALL 按来源哈希做 upsert，MUST NOT 采用「整期替换」语义 ——
整期替换会抹掉用户的手工改动。

远端有、本次明细中没有的小类，其派生聚合行 SHALL 由后端在重算时清零或移除，
仅限派生行；用户手工维护的聚合行仍禁止删除。

推送响应 MUST 包含服务端的处理结果：新增笔数、因手工改动而跳过的笔数、
以及被跳过的笔的标识。客户端 MUST NOT 自行推断这些数字。

纯手工明细（无来源哈希）MUST NOT 被本工具更新或删除。

#### Scenario: 修正规则后旧小类归零

- **WHEN** 首次运行因规则错误给「娱乐/娱乐健身」写入 `$500`
- **AND** 用户修正 `rules.toml` 后重跑，本次明细中该小类无任何笔
- **THEN** 该小类的派生聚合行被清零或移除
- **AND** 库中不再残留无明细支撑的 `$500`

#### Scenario: 不触碰手工明细

- **WHEN** 远端 2026-12 的「食/饮食」同时存在导入的 USD 明细与用户手录的 CNY 明细
- **THEN** 导入明细被 upsert
- **AND** 手录的 CNY 明细既不被更新也不被删除

#### Scenario: 响应带回跳过计数

- **WHEN** 推送的 327 笔中有 3 笔在库中已被手工改动
- **THEN** 响应中 `skipped = 3` 并列出这 3 笔的标识
- **AND** 命令行据此打印「跳过 3 笔手工改动」

### Requirement: 手工改动在重跑时默认保留

库中标记为「手工改动」的明细，重跑导入 SHALL 默认跳过：
按哈希认出同一笔后保留库中改后的版本，MUST NOT 写入 CSV 侧的值，
最终仍是一条记录而非两条。

系统 SHALL 报告跳过的笔数。改动的是分类还是金额 SHALL 一视同仁 ——
但当改动的是金额时，该笔会长期与银行 CSV 不符，这是用户选择的结果，
系统 MUST NOT 悄悄用 CSV 的值覆盖回去。

#### Scenario: 改过分类的笔

- **WHEN** 某笔曾被手工从「食/饮食」改为「子女/学费」，随后重跑导入
- **THEN** 该笔仍为「子女/学费」
- **AND** 命令行报告「跳过 1 笔手工改动」

#### Scenario: 改过金额的笔

- **WHEN** 某笔金额曾被手工从 `$100` 改为 `$80`，随后重跑导入
- **THEN** 该笔金额仍为 `$80`
- **AND** 系统不把它改回 `$100`，也不额外新增一笔

### Requirement: 强制重建需多重确认且列出损失

系统 SHALL 提供强制重建选项，丢弃指定期间的全部**导入明细**（含其上的手工改动）
并从 CSV 重新导入。纯手工明细 MUST NOT 在重建范围内。

执行前系统 MUST 列出将被丢弃的手工改动的笔数与清单，并要求多于一次的确认。
MUST NOT 在未展示损失清单的情况下执行。

#### Scenario: 重建前展示损失

- **WHEN** 用户对 2026-12 发起强制重建，该期间有 3 笔手工改动、2 笔纯手工笔
- **THEN** 系统列出这 3 笔的日期、摘要与改动内容
- **AND** 明确告知 2 笔纯手工笔不在重建范围内
- **AND** 在用户完成多重确认前不执行任何删除

#### Scenario: 重建后的状态

- **WHEN** 用户确认并完成重建
- **THEN** 该期间导入明细与 CSV 完全一致，无任何手工改动标记
- **AND** 2 笔纯手工笔仍在
- **AND** 该期间聚合按重建后的明细重算

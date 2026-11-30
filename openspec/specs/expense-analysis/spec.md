## Purpose

在 `expense-tracking` 记录之上做统计：年度大类/小类汇总、月度趋势、
预算执行对比、年度总结与跨年趋势。所有金额按目标币种折算后呈现。

> **逆向说明**：本 spec 由既有实现逆向而成（`ExpenseAnalysisController`、
> `ExpenseAnalysisService`），描述的是当前真实行为。
> 其中**汇率处理**有三处与 `CLAUDE.md` 的多币种规则不符，
> 逐条列在文末 —— 它们是待处置项，不是需求。

## Requirements

### Requirement: 年度分类汇总

系统 SHALL 提供按年度的大类汇总（`GET /annual/major-categories`）与
小类汇总（`GET /annual/minor-categories`），金额按请求指定的币种折算。

#### Scenario: 查询年度大类汇总

- **WHEN** 用户请求某年度的大类汇总
- **THEN** 返回各大类的合计金额，已折算为目标币种

#### Scenario: 空年度

- **WHEN** 查询一个没有任何开支记录的年度
- **THEN** 返回空结果，不报错

### Requirement: 月度趋势覆盖全部 12 个月

`GET /annual/monthly-trend` SHALL 返回该年度 1–12 月的序列，
**无记录的月份也要出现在结果中**（金额为零），而不是被略过。

缺月被略过会让前端图表的横轴断裂，也看不出「那个月真的没花钱」
与「那个月的数据没录」的区别。

#### Scenario: 年中才开始记账

- **WHEN** 某年度只有 7–12 月有记录
- **THEN** 返回 12 个月的序列，1–6 月金额为零

### Requirement: 预算执行对比

`GET /budget-execution` SHALL 把 `expense_budgets` 里设定的年度预算
与实际开支逐小类对比，给出执行率。

#### Scenario: 未设预算的小类

- **WHEN** 某小类有开支但没有设定预算
- **THEN** 该小类仍出现在结果中，预算侧为零

### Requirement: 年度总结可增量重算

系统 SHALL 提供年度总结的读取（`GET /annual/summary`）与
**显式重算**（`POST /annual/summary/calculate`）。

总结是**物化**的（`annual_expense_summary` 表），不是每次查询实时算 ——
因此底层记录变更后，总结不会自动跟进，需要显式触发重算。

#### Scenario: 记录变更后读取总结

- **WHEN** 开支记录被修改，但未触发重算
- **THEN** `GET /annual/summary` 返回的仍是上次重算的结果

### Requirement: 年度总结含资产负债调整项

年度总结 SHALL 在基础开支之外携带调整项：

| 字段 | 含义 |
|---|---|
| `baseExpenseAmount` | 基础开支 |
| `specialExpenseAmount` | 特殊开支 |
| `assetAdjustment` | 资产调整 |
| `liabilityAdjustment` | 负债调整 |
| `actualExpenseAmount` | 实际开支 |

所有五项 SHALL 按同一转换率一并折算，不得只折算其中一部分。

#### Scenario: 以非 USD 币种查看年度总结

- **WHEN** 用户以 CNY 查看年度总结
- **THEN** 五个金额字段全部按同一转换率折算

### Requirement: 跨年趋势与分类趋势

系统 SHALL 提供年度总额的跨年趋势（`GET /annual/trend`）、
分类的跨年趋势（`GET /annual/category-trend`）
与年度汇总表（`GET /annual/summary-table`）。

#### Scenario: 跨年分类趋势

- **WHEN** 用户查询某小类近几年的变化
- **THEN** 返回该小类逐年的金额序列

---

### Requirement: 多序列月度趋势

系统 SHALL 提供一个查询，在一条时间轴上同时返回多条月度序列：
月总支出、日常支出（`expense_type = FIXED_DAILY`）、
不定期大项（`expense_type = LARGE_IRREGULAR`）、
以及调用方指定的任意多个大类或小类。

所有被选中的序列 MUST 在一次请求中全部返回 ——
前端切换某条线的显隐 MUST NOT 触发重新查询。
每条序列 MUST 带稳定的序列标识，供前端做显隐与配色。

`expense_type` SHALL 取自小类定义，MUST NOT 逐笔覆盖 ——
否则同一小类的笔分属不同类型时，「日常支出」这条线的口径无法定义。

**「月总支出」SHALL 为 `expense_records` 的裸合计**，
MUST NOT 包含资产/负债调整。调整额是年度概念，按月摊出的值没有任何明细支撑、
也无法钻取。该定义 SHALL 在页面上写明，因为它与年度分析页的「实际支出」
本来就不相等。

#### Scenario: 四条线一次返回

- **WHEN** 请求总支出、日常、不定期大项，外加「住」大类
- **THEN** 一次响应返回四条序列，每条含该区间每个月的值
- **AND** 每条序列带各自的标识

#### Scenario: 某月某条线无数据

- **WHEN** 区间内某月「住」大类没有任何开支记录
- **THEN** 该月该序列的值为 0
- **AND** 该月仍出现在序列中，不被跳过（否则曲线会错位）

#### Scenario: 完全没有数据的区间

- **WHEN** 查询的区间内一条开支记录都没有
- **THEN** 返回各序列全为 0 的完整月份列表
- **AND** 不返回空数组让前端误判为「接口坏了」

### Requirement: 时间轴支持按年与自由起止

系统 SHALL 支持两种时间轴：按年（固定该年 1–12 月）与自由起止月份（可跨年连续）。

自由起止 MUST 返回起止之间的**每一个**月份，含两端，跨年处不断开、不重排。
起始月晚于结束月 SHALL 被拒绝并说明原因。

#### Scenario: 跨年区间

- **WHEN** 查询 2025-03 至 2026-11
- **THEN** 返回 21 个连续月份点，顺序为时间升序
- **AND** 2025-12 与 2026-01 之间不断开

#### Scenario: 起止颠倒

- **WHEN** 起始月为 2026-11、结束月为 2025-03
- **THEN** 返回 400 并说明起始月不得晚于结束月

### Requirement: 月度趋势的币种处理

查询 SHALL 接受 `currency` 参数，取值为具体币种或 `All`。

`All` MUST 表示「把各币种折算为 USD 后相加」，
MUST NOT 被实现为对 `currency` 字段的等值过滤 ——
等值过滤会让 `All` 匹配不到任何记录、返回空列表，
前端的 `v-if="xxx.length > 0"` 随即把整块图藏掉，
表现为图表整块消失而非「暂无数据」提示。

`All` 时响应中回报的币种标识 SHALL 为 `USD`，MUST NOT 为 `All` ——
金额已折算，前端需要一个真实货币符号来格式化。

折算 SHALL 通过 `ExchangeRateService.findRate(currency, date)` 取得汇率，
MUST NOT 直接使用 `ExchangeRateRepository`，也 MUST NOT 使用
`getExchangeRate(currency, date)`。

两者的区别是致命的：`getExchangeRate` 查不到汇率时**返回 1.0**，于是
`¥5798.47` 会静默变成 `$5798.47` 混进合计，而算出来的数字看上去完全正常。
`findRate` 返回 `Optional`，让「没有汇率」这件事可以被调用方看见；
凡是要把金额相加的地方，缺汇率 MUST 报错而不是继续算。

汇率 SHOULD 按 `(币种, 月份)` 在一次请求内记忆化 —— 同一个月的几百条记录
用的是同一个汇率，逐条查就是几百次往返。缓存键 MUST 含月份，
否则 12 月的开支会按 1 月的汇率折算。

#### Scenario: 缺少汇率

- **WHEN** 区间内存在 `CNY` 记录，而该月没有 CNY 汇率
- **AND** `currency = All`
- **THEN** 查询报错并点名缺失的币种与日期
- **AND** MUST NOT 按 1:1 折算后返回一个看上去正常的合计

#### Scenario: All 含人民币记录

- **WHEN** 区间内某月同时有 `USD $100` 与 `CNY ¥700` 的开支，`currency = All`
- **THEN** 该月的值为两者折算为 USD 后的合计，CNY 部分不被丢弃
- **AND** 响应中的币种标识为 `USD`

#### Scenario: 指定单一币种

- **WHEN** `currency = CNY`
- **THEN** 只统计 `currency = CNY` 的记录，不折算
- **AND** 响应中的币种标识为 `CNY`

#### Scenario: 某币种当月无记录

- **WHEN** `currency = CNY` 且某月没有任何 CNY 开支
- **THEN** 该月值为 0 且月份仍在序列中

### Requirement: 区间统计

查询 SHALL 为每条序列返回区间统计：合计、月均、最高月及其金额。
月均 SHALL 以区间内的月份数为除数，而非固定 12。

#### Scenario: 跨年区间的月均

- **WHEN** 区间为 2025-03 至 2026-11（21 个月），某序列合计 `$251,330.42`
- **THEN** 月均为合计除以 21，而不是除以 12

#### Scenario: 最高月

- **WHEN** 某序列在 2026-06 取得区间最大值
- **THEN** 统计中的最高月为 `2026-06` 及其金额
- **AND** 与序列数据中的最大点一致

## 汇率处理：三处与项目规则不符

`CLAUDE.md` 的多币种规则要求：**逐记录**用
`ExchangeRateService.getExchangeRate(currency, date)` 折算，
**不得**直接使用 `ExchangeRateRepository`。本能力三处违反。

### 1. 汇率缺失时静默按 1.0 处理 —— 最危险的一处

```java
BigDecimal rate = rateMap.get(currency);
if (rate == null) {
    // If rate not found, use 1.0 (no conversion)
    rate = BigDecimal.ONE;
}
```

某币种在该年度找不到汇率时，`convertToUSD` 把它**当作 USD 原样返回**。
一笔 1000 CNY 的开支会被计成 1000 USD —— 虚高约 7 倍，
且**没有任何报错、日志或标记**，结果看上去完全正常。

这是本项目里最典型的「数字错了但看不出来」的失真。

**处置建议**：缺汇率时抛异常或在响应中显式标记该币种未折算，
让调用方知道这个数不可信。当前的静默兜底比报错更糟。

### 2. 直接使用 `ExchangeRateRepository`

`loadExchangeRates` 注入并调用 `exchangeRateRepository`，
而非 `ExchangeRateService` —— 绕过后者的缓存，
正是 `CLAUDE.md` 明令禁止的写法。

### 3. 按**年末**单一汇率折算全年，而非逐记录按其期间折算

`loadExchangeRates(year)` 取每个币种在该年 12-31 之前最近的一条汇率，
全年所有月份共用这一个值。

`CLAUDE.md` 要求的是逐记录按该记录自身的日期取汇率
（开支记录的日期由 `expensePeriod` 解析得到，`YearMonth.atEndOfMonth()`）。

年内汇率波动较大时，两种算法的结果会明显不同。
当前做法在「年度汇总」语境下有其合理性（全年用同一口径便于跨类比较），
但它是一个**未被记录的设计选择**，还是**实现偏差**，需要确认。

---

## 与 expense-tracking 的分工

- 记录层（`expense-tracking`）：只存原币种，不折算
- 分析层（本能力）：折算发生在这里

例外是 `income-tracking` —— 收入在**写入时**就把 `amount_usd` 固化了，
与开支的处理方式不同。做跨收支的分析时要留意这个不对称。

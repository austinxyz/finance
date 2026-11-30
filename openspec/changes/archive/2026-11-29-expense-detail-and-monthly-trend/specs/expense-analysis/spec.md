## ADDED Requirements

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

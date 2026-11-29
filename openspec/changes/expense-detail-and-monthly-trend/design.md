## Context

`expense_records` 是「期间 × 小类 × 币种」的快照表，由 `run.py --post` 推送聚合金额，
或由 `ExpenseBatchUpdate.vue` 手填。逐笔交易只存在于 Python 侧的 `Txn` 对象里，
`aggregate_totals` 求和之后即丢弃。读侧（`ExpenseAnalysisService`、
`annual_expense_summary` 存储过程）全部建立在聚合之上，且都是年粒度。

本 change 在写入侧插入一层明细，让聚合变成派生物；并在读侧加一个多序列月度查询。

三个既有事实约束了设计：

- `families.is_protected = true`（family 1 开着）时 `DataProtectionService` 拒绝一切删除，
  且 `operation` 只是一个自由文本 `String`，没有类型维度。
- `uk_period_category` 不含 `currency`，而 `ExpenseService.batchSaveExpenseRecords`
  已按 `...AndCurrency` 查重 —— 实体与服务已经矛盾。
- 三个开支 DTO 都带 `@DecimalMin("0.01")`，退款（负数）进不来。

## Goals / Non-Goals

**Goals:**

- 明细入库，聚合派生，两者永不不一致。
- 导入可重跑而不吞掉手工改动。
- 月度趋势一次查询返回多条序列。
- 既有读侧（年度汇总、预算、存储过程）零改动。

**Non-Goals:**

- 不回灌历史明细；不重写解析器为 Java；不改存储过程算法；不做滚动窗口。
- 不把 `annual_expense_summary` 改成从明细直算 —— 它继续读 `expense_records`。

## Decisions

### D1. 明细独立建表，聚合保留并派生

新建 `expense_detail_records` 表，与 `expense_records` 并存。

**为什么不废掉聚合表：** 读侧（年度汇总、预算对比、存储过程、现有三个分析页）
全部依赖它；废掉等于重写整个读侧。且历史期间没有明细，聚合表是它们唯一的载体。

**为什么不只靠视图：** 派生值需要被存储过程读取并参与年度物化，
视图在每次年度重算时会放大成全表扫描。

**替代方案：** 明细表加 `is_aggregate` 标志共用一张表 —— 否决，
两种行的字段集合与唯一约束完全不同，混在一张表里每个查询都要带过滤条件。

### D2. 身份 = 内容哈希 + 文件内序号

`source_hash` = `SHA-256(source | account | txn_date | amount | description)`，
另存 `occurrence` 整数 = 该来源文件内相同哈希的出现次序（从 1 起）。
唯一索引建在 `(family_id, source_hash, occurrence)` 上。

序号在 **Python 侧** 计算（解析文件时顺序递增），随载荷一起推送。
后端不重新计算 —— 后端看不到文件，只能按入库顺序算，而那正是会出错的方式。

**替代方案：** 用银行交易号 —— Chase/BOA 的 CSV 没有这一列，不可行。

### D3. 聚合重算：同步，同事务，按期间粒度

任何改动明细的服务方法在提交前调用
`ExpenseDetailService.recalculateAggregate(familyId, period)`，
该方法按 `(minor_category_id, currency)` 分组求和并 upsert 到 `expense_records`，
同时清零/移除本次分组中不再出现的派生行。

**为什么同步：** 一个期间几百笔，一次分组求和很便宜。
异步换来的是「改完之后分析页还是旧数字」，对一个给人看的记账系统是倒退。

**替代方案：** 脏期间标记 + 定时任务 —— 否决，见上。

### D4. 删除策略加枚举维度

`DataProtectionService` 新增

```
validateDeleteOperation(Long familyId, ProtectedDataType type, String operation)
```

`ProtectedDataType` 为枚举，每个值声明 `deletableWhenProtected`。
`EXPENSE_DETAIL` 与 `DERIVED_EXPENSE_AGGREGATE` 为 `true`，其余为 `false`。
现有 6 个调用点（`AssetService` ×2、`ExpenseService`、`IncomeService`、
`LiabilityService` ×2）显式传入各自类型。旧的两参数重载**不保留** ——
保留它就等于留了一条默认绕过的路，而 C7a 要求新类型默认继承禁删。

例外被使用时 `@Slf4j` 记录结构化日志（family、period、count、operator）。
不建审计表：本项目没有审计基础设施，为一个开关单建一张表是过度设计。

### D5. 「月总支出」= 裸合计

多序列查询的总支出序列为 `expense_records` 按月求和，不含资产/负债调整。
调整额是年度概念（`annual_expense_summary.asset_adjustment` 等），
按月摊出的值没有明细支撑、无法钻取，且会与年度页的数字在口径上纠缠不清。
前端在图注写明这一点。

### D6. 折算逐笔按交易日

明细折算调用 `ExchangeRateService.getExchangeRate(currency, date)`，
**每条记录调用一次**（该服务有内部缓存），
MUST NOT 注入 `ExchangeRateRepository`。
明细用自身的 `txn_date`；聚合行用 `YearMonth.parse(expensePeriod).atEndOfMonth()`。

既有分析层预载年级 `rateMap` 的做法不改 —— 那是它自己的历史包袱。
代价是混币种期间「明细合计」与「分析页月额」可能差分，已在需求 D4 中接受。

### D7. 新建两个页面，不改造 `analysis/trend`

`analysis/trend` 只有 USD/CNY（无 `All`），且用预设滚动窗口按钮 ——
正是 Non-Goals 排除的形态。改造它要拿掉用户现有的控件，那是另一件事。

## API

| 方法 | 路径 | 说明 |
|---|---|---|
| `POST` | `/api/expenses/details/batch` | 批量 upsert 明细（按 `source_hash + occurrence`）。响应 `{ success, data: { inserted, updated, skipped, skippedRows[] } }` |
| `POST` | `/api/expenses/details/rebuild` | 强制重建一个期间的导入明细。必须带 `confirm` 与 `period` 回显 |
| `GET` | `/api/expenses/details` | 分页查询。参数 `familyId, period, majorCategoryId, minorCategoryId, currency, source, minAmount, maxAmount, keyword, page, size` |
| `POST` | `/api/expenses/details` | 手工新增一笔 |
| `PUT` | `/api/expenses/details/{id}` | 手工修改（打 `manually_edited` 标记） |
| `DELETE` | `/api/expenses/details/{id}` | 手工删除 |
| `GET` | `/api/expenses/details/period-status` | 期间三态：`NEVER_IMPORTED` / `HAS_DETAIL` / `IMPORTED_EMPTY` |
| `GET` | `/api/expenses/analysis/monthly-series` | 多序列趋势。参数 `familyId, startPeriod, endPeriod`（或 `year`）、`currency`、`series`（逗号分隔：`TOTAL,FIXED_DAILY,LARGE_IRREGULAR,major:3,minor:82`） |

既有 `POST /api/expenses/records/batch` **保留不动**，供无明细期间使用。

## 复用 vs 新建

| | 复用 | 新建 |
|---|---|---|
| Service | `ExchangeRateService`、`AuthHelper`、`TimeService`、`ExpenseService` | `ExpenseDetailService` |
| Repository | `ExpenseRecordRepository`、`ExpenseCategoryMinorRepository` | `ExpenseDetailRecordRepository` |
| Analysis | `ExpenseAnalysisService`（加方法，不新建类） | — |
| 前端 API | `frontend/src/api/expense.js`（加函数） | — |
| 前端页面 | — | `ExpenseDetail.vue`、`ExpenseMonthlyTrend.vue` |

所有新服务用构造器注入（`@RequiredArgsConstructor`），不出现静态调用与业务逻辑内 `new`，
以便 Mockito 打桩。

## 数据访问模式

- `expense_detail_records`：**append-mostly**，按 `(family_id, expense_period)` 批量读。
  不是时间序列快照 —— 可改可删，与 `asset_records` 的 append-only 规则不同。
- `expense_records`：**快照**，靠 upsert 维护，有明细时为派生值。
- `annual_expense_summary`：**物化**，不自动更新，仍由存储过程重算。

索引：`(family_id, expense_period)`、`(family_id, minor_category_id)`、
唯一 `(family_id, source_hash, occurrence)`、`(family_id, expense_period, manually_edited)`。

## Risks / Trade-offs

- **[唯一键迁移在已有数据上失败]**（同期间同小类已存在多币种行会在加约束时冲突）
  → 迁移脚本先跑一条检测查询列出冲突行，人工处理后再加约束；脚本不自动合并。
- **[`DataProtectionService` 签名变更漏改调用点]** → 不保留旧重载，编译期即报错，
  不可能漏。
- **[明细表增长]**（每月数百行，数年上万行）→ 索引如上；查询默认限定当月；
  `GET /details` 强制分页，无分页参数时服务端给默认值而非返回全量。
- **[逐笔折算与年级折算的分差]** → 已接受；验收按分级容差，不追求逐分相等。
- **[同步重算让批量导入变慢]**（327 笔逐笔触发重算会是 327 次分组求和）
  → 批量端点在**整批写完后**重算一次，不是每笔一次。
- **[负金额流入老路径]**（旧聚合端点仍带 `@DecimalMin`）→ 明细用独立 DTO，
  不复用 `BatchExpenseRecordRequest`；老路径的校验不动。

## Migration Plan

1. 迁移 SQL：检测 `expense_records` 中同 `(family_id, expense_period, minor_category_id)`
   的多币种冲突行并输出；无冲突则 `DROP INDEX uk_period_category` 并以含 `currency`
   的四列重建。
2. `ddl-auto=update` 自动建 `expense_detail_records`（新表，无风险）。
3. 后端上线：新端点 + `DataProtectionService` 签名变更。旧端点行为不变，
   `run.py` 旧版本仍可工作。
4. `run.py` 切到明细推送。
5. 前端两个新页面 + 路由 + Sidebar。

**回滚：** 后端回退上一镜像；`expense_detail_records` 留着不删
（旧代码不读它，无副作用）；唯一键迁移不回滚 —— 四列约束对旧代码同样成立。

## Open Questions

无阻塞项。实现期待定的细节：`series` 参数的具体编码形式（逗号分隔串 vs 重复参数）、
`period-status` 是否与 `GET /details` 合并为一个响应以省一次往返。
两者都不影响数据模型，由实现时按实际调用形态决定。

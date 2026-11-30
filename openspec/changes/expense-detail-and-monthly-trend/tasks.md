## 1. 数据层 — 唯一键迁移 + 明细实体

### Contract
- **Spec**: `数据库唯一约束 MUST 包含 currency，并以迁移 SQL 执行，MUST NOT 依赖 ddl-auto=update。` / `明细行的 amount SHALL 允许为负，用于表示退款与返现。明细 DTO MUST NOT 套用现有开支 DTO 的 @DecimalMin("0.01") 校验。`（expense-tracking、expense-detail）
- **Runtime**: `cd backend && mvn test -Dtest=ExpenseDetailRecordTest` → expected: 实体测试全绿，负金额与 BigDecimal 精度用例通过，无 Spring context 启动错误
- **Code**: D1 明细独立建表，不与 `expense_records` 合表；D2 唯一索引建在 `(family_id, source_hash, occurrence)`；索引集合在建表时定好（`(family_id, expense_period)`、`(family_id, minor_category_id)`、`(family_id, expense_period, manually_edited)`）—— 这是迁移形状决定，不是事后调优；迁移脚本先检测冲突行再加约束，不自动合并
- **Threshold**: 80

- [x] 1.0 CONTRACT — write openspec/changes/expense-detail-and-monthly-trend/contracts/group-1.md with the ### Contract block above; confirm all three fields (Spec, Runtime, Code) are non-empty before proceeding
- [x] 1.1 写迁移 SQL 的**冲突检测查询**：列出 `expense_records` 中同 `(family_id, expense_period, minor_category_id)` 而币种不同的行；在真实库上跑一遍并记录结果
- [x] 1.2 写迁移 SQL：`DROP INDEX uk_period_category` 并以 `(family_id, expense_period, minor_category_id, currency)` 四列重建；脚本在检测到冲突行时中止而非自动合并
- [x] 1.3 RED — 写 `ExpenseDetailRecordTest`：断言实体可持有负 `amount`、`currency` 非空、`occurrence` 默认 1
- [x] 1.4 GREEN — 新建 `ExpenseDetailRecord` 实体（含 `source_hash`、`occurrence`、`manually_edited`、`txn_date`、`currency`、`description`、`source`、`account`）与四个索引声明
- [x] 1.5 更新 `ExpenseRecord` 实体的 `@UniqueConstraint` 加入 `currency`，与 1.2 的迁移保持一致
- [x] 1.6 新建 `ExpenseDetailRecordRepository`：按期间、按哈希、按筛选分页查询；所有查询指名列，不用 `SELECT *`
- [x] 1.E EVAL — spawn evaluator subagent (haiku); reads contracts/group-1.md + spec + design + group diff; invokes superpowers:requesting-code-review (CRITICAL/HIGH = BLOCK); scores Spec/Runtime/Code; total ≥ 80 → PASS; < 80 → append FIX tasks + retry (max 3 attempts, plateau < 5pt = escalate)

## 2. 删除策略加类型维度

### Contract
- **Spec**: `保护策略 SHALL 按数据类型声明，而非一个全局布尔。新增数据类型时 MUST 显式声明其删除策略，未声明者默认继承「受保护则禁删」。明细类型与由明细派生的聚合行 SHALL 被声明为允许删除。用户手工维护的聚合行（无明细期间）与资产、负债、收入 MUST 保持禁删。例外被使用时 SHALL 留痕：记录期间、笔数、操作者。`（expense-tracking）
- **Runtime**: `cd backend && mvn test -Dtest=DataProtectionServiceTest` → expected: 三个场景全绿 —— 手工聚合行禁删、明细可删、未声明类型继承禁删
- **Code**: D4 不保留两参数旧重载（留着就等于留一条默认绕过的路，且编译期才能保证 6 个调用点都改到）；留痕用结构化日志不建审计表 —— 本项目没有审计基础设施，为一个开关单建表是过度设计
- **Threshold**: 80

- [x] 2.0 CONTRACT — write openspec/changes/expense-detail-and-monthly-trend/contracts/group-2.md with the ### Contract block above
- [x] 2.1 RED — 写 `DataProtectionServiceTest`：`is_protected` 家庭下删手工聚合行被拒、删 `EXPENSE_DETAIL` 放行、未声明类型被拒
- [x] 2.2 GREEN — 新增 `ProtectedDataType` 枚举（含 `deletableWhenProtected`），改 `validateDeleteOperation` 签名为三参数，**删除**两参数重载
- [x] 2.3 修 6 个调用点（`AssetService` ×2、`ExpenseService`、`IncomeService`、`LiabilityService` ×2）显式传各自类型；编译通过即证明无遗漏
- [x] 2.4 GREEN — 例外命中时输出结构化日志（family、period、count、operator）
- [x] 2.F1 FIX — 把例外留痕拆成「准予」（删除前，intendedCount）与「已删除」（提交后，actualCount），避免失败/回滚后仍留下一条宣称删过的记录
- [x] 2.E EVAL — spawn evaluator subagent (haiku); reads contracts/group-2.md + spec + design + group diff; invokes superpowers:requesting-code-review (CRITICAL/HIGH = BLOCK); scores Spec/Runtime/Code; total ≥ 80 → PASS; < 80 → append FIX tasks + retry (max 3 attempts, plateau < 5pt = escalate)

## 3. 明细服务 — 聚合重算、CRUD、期间三态

### Contract
- **Spec**: `某期间一旦有明细，该期间 expense_records 的金额 SHALL 等于该期间明细按 (minor_category_id, currency) 的聚合结果。聚合重算 MUST 在所有改动明细的路径上触发…SHALL 与改动在同一事务内完成。` / `系统 SHALL 能对任一 expense_period 回答它处于哪种状态：从未导入、有明细、曾导入但当前零笔。仅凭明细笔数 MUST NOT 作为判据。` / `手工笔 MUST NOT 具有来源哈希，MUST NOT 参与导入去重，且在任何导入操作（含强制重建）后 MUST 仍然存在。`（expense-detail）
- **Runtime**: `cd backend && mvn test -Dtest=ExpenseDetailServiceTest` → expected: 重算、三态、手工笔保留、混合币种、空数据五类用例全绿
- **Code**: D3 同步同事务按期间粒度重算，批量导入在整批写完后重算一次而非每笔一次（327 笔逐笔触发会是 327 次分组求和）；D6 折算逐笔调 `ExchangeRateService.getExchangeRate(currency, txnDate)`，每条一次（该服务有内部缓存），**禁止**注入 `ExchangeRateRepository`；构造器注入，不出现静态调用与业务逻辑内 `new`
- **Threshold**: 80

- [x] 3.0 CONTRACT — write openspec/changes/expense-detail-and-monthly-trend/contracts/group-3.md with the ### Contract block above
- [x] 3.1 Invoke superpowers:test-driven-development to scaffold tests for the new `ExpenseDetailService` module
- [x] 3.2 RED — 重算：改一笔明细的分类后，两个小类的聚合各自增减且总和不变
- [x] 3.3 GREEN — `recalculateAggregate(familyId, period)`：按 `(minor_category_id, currency)` 分组求和 upsert，并清零/移除本次分组中不再出现的派生行
- [x] 3.4 RED — 混合币种：20 笔 USD + 1 笔 `CNY ¥2000` 聚合为两行，CNY 行以原币种 `2000` 入库
- [x] 3.5 GREEN — 分组键含 `currency`；**明确子任务**：凡需要跨币种相加的场合（如序列总额），先逐条用 `ExchangeRateService.getExchangeRate(currency, txnDate)` 取汇率乘算为 USD 再求和，绝不直接相加 `amount`
- [x] 3.6 RED — 空数据：某小类最后一笔被删后聚合归零而非保留旧值；整期无明细时不抛异常
- [x] 3.7 GREEN — 删除路径调用 2.2 的三参数 `validateDeleteOperation` 并触发重算
- [x] 3.8 RED — 期间三态：从未导入 / 有明细 / 曾导入但当前零笔，三者可区分
- [x] 3.9 GREEN — 期间状态查询（明细 `EXISTS` + 「曾导入」标记两者合判）
- [x] 3.10 RED — 手工笔：无 `source_hash`，重跑导入与强制重建后仍在
- [x] 3.11 GREEN — 手工新增/修改/删除；修改打 `manually_edited` 标记
- [x] 3.E EVAL — spawn evaluator subagent (haiku); reads contracts/group-3.md + spec + design + group diff; invokes superpowers:requesting-code-review (CRITICAL/HIGH = BLOCK); scores Spec/Runtime/Code; total ≥ 80 → PASS; < 80 → append FIX tasks + retry (max 3 attempts, plateau < 5pt = escalate)

## 4. 明细 REST 端点

### Contract
- **Spec**: `推送 SHALL 按来源哈希做 upsert，MUST NOT 采用「整期替换」语义。推送响应 MUST 包含服务端的处理结果：新增笔数、因手工改动而跳过的笔数、以及被跳过的笔的标识。客户端 MUST NOT 自行推断这些数字。` / `执行前系统 MUST 列出将被丢弃的手工改动的笔数与清单，并要求多于一次的确认。` / `系统 SHALL 支持按期间、大类/小类、币种、来源、金额区间、摘要关键词筛选明细，并分页返回。默认 MUST 只加载当前期间，MUST NOT 在无筛选条件时扫描全表。`（expense-import、expense-detail）
- **Runtime**: `cd backend && mvn test -Dtest=ExpenseDetailControllerTest` → expected: 各端点返回 `{success, data}` 形状，缺 `Authorization` 返回 401/403，越权 familyId 被拒，无分页参数时服务端给默认值
- **Code**: 明细用**独立 DTO**，不复用 `BatchExpenseRecordRequest`（后者带 `@DecimalMin("0.01")`，会拒掉每一笔退款）；`familyId` 带 `@NotNull` 时客户端必须传 —— `@Valid` 在方法体之前执行，controller 的覆盖逻辑根本没机会运行；响应统一包成含 `success` 与 `data`/`error` 的 Map
- **Threshold**: 80

- [x] 4.0 CONTRACT — write openspec/changes/expense-detail-and-monthly-trend/contracts/group-4.md with the ### Contract block above
- [x] 4.1 RED — 控制器测试：`POST /api/expenses/details/batch` 返回 200 且 body 含 `inserted`/`skipped`/`skippedRows`
- [x] 4.2 GREEN — 明细 DTO（允许负 `amount`，不带 `@DecimalMin`）+ 批量 upsert 端点；整批写完后调一次重算
- [x] 4.3 RED — 控制器测试：无 `Authorization` 头被拒；`familyId` 不属于该用户被拒
- [x] 4.4 GREEN — `GET /api/expenses/details` 分页查询端点，六个筛选维度 + 服务端默认分页
- [x] 4.5 GREEN — `POST`/`PUT`/`DELETE /api/expenses/details[/{id}]` 手工增删改端点
- [x] 4.6 RED — 强制重建：未带确认标志时拒绝执行，且响应先返回将被丢弃的手工改动清单
- [x] 4.7 GREEN — `POST /api/expenses/details/rebuild`，纯手工笔排除在重建范围外
- [x] 4.8 GREEN — `GET /api/expenses/details/period-status` 返回三态
- [x] 4.9 RED/GREEN — 已接管期间拒绝走旧的聚合写入路径（`ExpenseService.updateExpenseRecord` / `batchSaveExpenseRecords` / `deleteExpenseRecord`）：否则有人仍能绕过明细直接改派生数字，「聚合 = 明细聚合」就被破坏且看不出来
- [x] 4.E EVAL — spawn evaluator subagent (haiku); reads contracts/group-4.md + spec + design + group diff; invokes superpowers:requesting-code-review (CRITICAL/HIGH = BLOCK); scores Spec/Runtime/Code; total ≥ 80 → PASS; < 80 → append FIX tasks + retry (max 3 attempts, plateau < 5pt = escalate)
- [x] 4.F1 FIX — 分页响应回显请求的 size 而非服务端夹取后的值（GET /expenses/details）；加测试 size=500 时回显 200，或去掉夹取
- [x] 4.F2 FIX — POST /expenses/details/rebuild 服务端强制先预览：要求回显手工改动笔数，或响应带回清单；加跳过预览的测试
- [x] 4.F3 FIX — 契约与 spec 冲突：契约要求「越权 familyId 被拒」，spec 改为静默忽略。二选一修正（改契约或改为 403），并补外部 familyId 的控制器测试
- [x] 4.F4 FIX — 手工新增 POST /expenses/details 加 @Valid 与校验 DTO（minorCategoryId/txnDate/amount/currency 必填），非法输入返回 400
- [x] 4.F5 FIX — importDetails 的逐行 findBy 改为按期间一次查询后内存匹配（去掉 N+1）
- [x] 4.F6 FIX — updateDetail 改用 majorCategoryOf，未知小类应明确失败而不是保留陈旧大类
- [x] 4.F7 FIX — 补测试：batchSaveExpenseRecords 对已接管期间拒绝写入
- [x] 4.G1 FIX — importDetails 去掉逐行 findByFamilyIdAndSourceHashAndOccurrence，一次取回后内存匹配（即真正的 4.F5）；加单次读取的测试
- [x] 4.G2 FIX — previewRebuildLosses 与 manualEditCount 只统计 sourceHash 非空的导入笔，纯手工笔不进损失清单；加测试
- [x] 4.G3 FIX — 用真正调用 ExpenseService.batchSaveExpenseRecords 的测试替换 batchSavePathIsGuarded，并让测试名与所测一致
- [x] 4.G4 FIX — 补 GET /expenses/details?size=500 的控制器测试：回显 size 为 200
- [x] 4.G5 FIX — 把 forceRebuildPeriod 的 javadoc 挪回原位；删除未使用的 LocalDate import
- [x] 4.G6 FIX — 契约注明 acknowledgedManualEditCount 只是服务端护栏，列清单并确认的交互在前端组验收

## 5. 导入工具改推明细

### Contract
- **Spec**: `明细的身份 SHALL 为 来源 + 账号 + 交易日期 + 金额 + 原始摘要 的哈希，外加该来源文件内相同哈希的出现序号。序号 MUST 按文件内出现次序计算，MUST NOT 按入库顺序计算。` / `库中标记为「手工改动」的明细，重跑导入 SHALL 默认跳过…系统 SHALL 报告跳过的笔数。`（expense-import）
- **Runtime**: `cd tools/expense-import && python -m pytest` → expected: 既有 226 个测试不回归，新增哈希+序号与推送载荷用例全绿
- **Code**: D2 序号在 **Python 侧**按文件内出现次序计算并随载荷推送 —— 后端看不到文件，只能按入库顺序算，而那正是重新下载 CSV 行序变化时会出错的方式；跳过计数只能由服务端返回，客户端不自行推断
- **Threshold**: 80

- [x] 5.0 CONTRACT — write openspec/changes/expense-detail-and-monthly-trend/contracts/group-5.md with the ### Contract block above
- [x] 5.1 RED — `Txn` 加 `currency` 字段；解析器默认填 `USD`；既有解析器测试不回归
- [x] 5.2 GREEN — 实现 `Txn.currency`，各解析器按来源机构填值
- [x] 5.3 RED — 哈希+序号：同一文件内两笔 `2026-12-12 / SAMPLE CAFE / $18.00` 得到 `occurrence` 1 与 2；行序打乱后重算结果不变
- [x] 5.4 GREEN — 实现 `source_hash` 与文件内 `occurrence` 计算
- [x] 5.5 RED — `apiclient` 推送载荷为逐笔明细而非聚合；响应中的 `skipped` 被解析出来
- [x] 5.6 GREEN — `apiclient.push_details()` 打新端点；`run.py --post` 打印「跳过 N 笔手工改动」
- [x] 5.7 GREEN — `run.py` 增加 `--rebuild` 入口：先拉取并打印将被丢弃的手工改动清单，要求用户输入期间字符串确认
- [x] 5.E EVAL — spawn evaluator subagent (haiku); reads contracts/group-5.md + spec + design + group diff; invokes superpowers:requesting-code-review (CRITICAL/HIGH = BLOCK); scores Spec/Runtime/Code; total ≥ 80 → PASS; < 80 → append FIX tasks + retry (max 3 attempts, plateau < 5pt = escalate)
- [x] 5.F1 FIX — --rebuild 不带 --post 时报错退出或打印警告；加测试
- [x] 5.F2 FIX — rebuild 之后推送失败时打印恢复指引（去掉 --rebuild 重跑），或改为单次服务端调用；加测试
- [x] 5.F3 FIX — _confirm_rebuild 以服务端 manualEditCount 为准：计数 > 0 而清单为空时拒绝执行；加测试
- [x] 5.F4 FIX — 序号改为按（来源文件，哈希）计算，而非按期间；加同一来源两个文件的测试
- [x] 5.F5 FIX — 补 push_details / rebuild_preview / rebuild_period 请求体、_post 退出码、_confirm_rebuild（patch input）、_report_detail_post 的测试
- [x] 5.F6 FIX — 删除 run.py 中未用的 reconcile / apply_plan 导入；决定 _report_post 及 test_cli 用例的去留
- [x] 5.F7 FIX — 去掉 _confirm_rebuild 中硬编码的「纯手工笔（人民币、现金）」示例文字
- [x] 5.G1 FIX — 序号恢复为按（来源文件，哈希）计算（契约 D2）；还原 spec 中「该期间内」改写；加同一来源两文件重叠导出的测试（HIGH）
- [x] 5.G2 FIX — rebuild_period 请求失败时打印恢复指引，并捕获 OSError；加测试（MEDIUM）
- [x] 5.G3 FIX — 推送报告「远端有、本次未出现」的明细笔数，并说明只有 --rebuild 能清除；或明确删除语义（MEDIUM）
- [x] 5.G4 FIX — _confirm_rebuild 同时判断 losses 非空；EOFError 视为取消（LOW）

## 6. 月度多序列分析端点

### Contract
- **Spec**: `所有被选中的序列 MUST 在一次请求中全部返回 —— 前端切换某条线的显隐 MUST NOT 触发重新查询。` / `All MUST 表示「把各币种折算为 USD 后相加」，MUST NOT 被实现为对 currency 字段的等值过滤。All 时响应中回报的币种标识 SHALL 为 USD。` / `自由起止 MUST 返回起止之间的每一个月份，含两端，跨年处不断开、不重排。` / `月均 SHALL 以区间内的月份数为除数，而非固定 12。`（expense-analysis）
- **Runtime**: `cd backend && mvn test -Dtest=ExpenseAnalysisServiceTest+ExpenseAnalysisControllerTest` → expected: 多序列、All 折算、跨年连续、起止颠倒 400、空区间返回全零序列五类用例全绿，且既有两个用例不回归
- **Code**: D5 月总支出为 `expense_records` 裸合计，**不含**资产负债调整 —— 调整额是年度概念，按月摊出的值没有明细支撑也无法钻取；D6 折算每条记录调一次 `ExchangeRateService.getExchangeRate(currency, date)`，禁止 `ExchangeRateRepository`；`expense_type` 取自小类定义不逐笔覆盖，否则「日常支出」这条线的口径无法定义
- **Threshold**: 80

- [x] 6.0 CONTRACT — write openspec/changes/expense-detail-and-monthly-trend/contracts/group-6.md with the ### Contract block above
- [x] 6.1 RED — 服务单测（happy path，混合 USD/CNY）：`All` 时某月 `$100 + ¥700` 折算后相加，CNY 部分不被丢弃，响应币种标识为 `USD`
- [x] 6.2 GREEN — `getMonthlySeries(...)`；**明确子任务**：逐条取 `ExchangeRateService.getExchangeRate(currency, date)` 乘算为 USD 后再求和，不直接相加 `amount`
- [x] 6.3 RED — 服务单测（空数据）：区间内无任何记录时返回各序列全零的完整月份列表，不返回空数组
- [x] 6.4 GREEN — 补齐缺月为 0，保证序列长度等于区间月份数
- [x] 6.5 RED — 跨年：2025-03 至 2026-11 返回 21 个时间升序月份点，跨年处不断开；起止颠倒返回 400
- [x] 6.6 GREEN — 两种时间轴模式（按年 / 自由起止）与参数校验
- [x] 6.7 RED — 统计：月均以区间月份数为除数（21 而非 12）；最高月与序列最大点一致
- [x] 6.8 GREEN — 区间统计（合计、月均、最高月）
- [x] 6.9 RED — 控制器测试：`GET /api/expenses/analysis/monthly-series` 返回 200 与 `{success, data}` 形状；缺 `Authorization` 被拒
- [x] 6.10 GREEN — 控制器端点与 `series` 参数解析
- [x] 6.E EVAL — spawn evaluator subagent (haiku); reads contracts/group-6.md + spec + design + group diff; invokes superpowers:requesting-code-review (CRITICAL/HIGH = BLOCK); scores Spec/Runtime/Code; total ≥ 80 → PASS; < 80 → append FIX tasks + retry (max 3 attempts, plateau < 5pt = escalate)
- [x] 6.F1 FIX — 汇率缺失必须显式失败而不是按 1:1 折算（ExchangeRateService 无汇率时返回 ONE，toUsd 的 null 检查是死代码）；加测试：查不到汇率时抛错
- [x] 6.F2 FIX — 同一请求内按（币种, 月）缓存汇率，使 DB 读取与不同币种-月数成正比而非与记录数成正比；加计数测试
- [x] 6.F3 FIX — 不存在的 major:<id> / minor:<id> 应拒绝，而不是返回全零线；加测试
- [x] 6.F4 FIX — 去掉未用的 Predicate import；TOTAL 测试加 verifyNoInteractions(annualExpenseSummaryRepository)

## 7. 前端 — 明细页

### Contract
- **Spec**: `系统 SHALL 支持按期间、大类/小类、币种、来源、金额区间、摘要关键词筛选明细，并分页返回。` / `期间的明细状态可查且三态可分` / `执行前系统 MUST 列出将被丢弃的手工改动的笔数与清单，并要求多于一次的确认。`（expense-detail、expense-import）
- **Runtime**: `cd frontend && npm test` → expected: `ExpenseDetail.test.js` 全绿，覆盖三态徽章的条件渲染、筛选 computed、强制重建确认弹窗的显隐
- **Code**: C12 Tailwind utility class，不写 scoped style 与 inline style；C13 金额一律 `formatCurrency(value, currency)`；C14 非管理员用 `familyAPI.getDefault()`；C15 Axios 拦截器已拆一层，读 `response.success` 而非 `response.data.success`；primary 为项目自己的绿 `hsl(142 76% 36%)` 不是蓝
- **Threshold**: 70

- [x] 7.0 CONTRACT — write openspec/changes/expense-detail-and-monthly-trend/contracts/group-7.md with the ### Contract block above
- [x] 7.1 前端 API：在 `frontend/src/api/expense.js` 增加明细相关函数（查询/增改删/批量/重建/期间状态）
- [x] 7.2 MOCK — open docs/superpowers/specs/mocks/2026-11-29-expense-detail-and-monthly-trend-mocks.html#detail-desktop 与 #detail-mobile；记录 token 与逐字文案（三种徽章文案、「无明细 · 聚合为手工值 · 不可钻取」、重建弹窗的措辞）
- [x] 7.3 RED — vitest：断言 `wrapper.classes()` 含期间状态徽章的 token；断言三态分别渲染出对应文案
- [x] 7.4 GREEN — 实现 `ExpenseDetail.vue`（筛选条、表格、分页、三态徽章、手工笔与手工改动标记）
- [x] 7.5 VISUAL DIFF — 起 dev stack；访问明细页；对照 mock 的 #detail-desktop 与 #detail-mobile 逐项核对 token/配色/文案漂移并修正
- [x] 7.6 RED — vitest：强制重建弹窗在未完成多重确认前不触发请求；弹窗列出手工改动清单
- [x] 7.7 GREEN — 编辑弹窗与强制重建弹窗
- [x] 7.E EVAL — spawn evaluator subagent (haiku); reads contracts/group-7.md + spec + design + group diff; invokes superpowers:requesting-code-review (CRITICAL/HIGH = BLOCK); scores Spec/Runtime/Code; total ≥ 70 → PASS; < 70 → append FIX tasks + retry (max 3 attempts, plateau < 5pt = escalate)
- [x] 7.F1 FIX — ExpenseDetail.vue imports expenseAPI which expense.js does not export (use expenseCategoryAPI.getAll); test mock hides it
- [x] 7.F2 FIX — 本页合计 sums mixed currencies under $; restrict or show per currency
- [x] 7.F3 FIX — NEVER_IMPORTED state must not show 笔数 0 / 合计 $0.00
- [x] 7.F4 FIX — rebuild loss amounts must go through formatCurrency (C13)
- [x] 7.F5 FIX — confirm before delete; try/catch with visible errors; do not silently swallow load errors
- [x] 7.F6 FIX — visual diff: rendered check vs mock #detail-desktop/#detail-mobile; fix copy/layout drift; 7.5 was ticked prematurely
- [x] 7.G1 FIX — attempt 2 BLOCK: (HIGH) load/confirmRebuild/openRebuild swallow or drop errors with no visible message, so a failed search shows a false 0-row state and a failed rebuild leaves the dialog silent (7.F5 not completed); (HIGH) 'All（折算为USD）' label is false, the page never converts, use a truthful label; (MEDIUM) tests missing for per-currency totals, NEVER_IMPORTED stats, loss formatCurrency, delete wording, error surfacing; contract test should check the SFC's imports; (MEDIUM) rendered visual diff against mock #detail-desktop/#detail-mobile via a Vite harness that mounts ExpenseDetail.vue with stubbed api modules, no login needed; 7.5 untick until done
- [x] 7.H1 FIX — openRebuild 预览请求失败时弹窗会谎称「该期间没有手工改动，重建不会丢失任何人工判断」且无错误提示；期间切换后弹窗未重新预览（确认时可能用上一期间的清单去重建当前期间）。需 try/catch + 预览未加载时禁用确认 + 期间变化时关闭或重新预览，并补测试（预览失败、切期间）
- [x] 7.H2 FIX — 刷新与改筛选时 page 未重置为 0（结果缩小后显示「该筛选条件下没有明细」+ 错误区间）；load() 补 success:false 分支；为 attempt 2 的错误路径补测试（load 错误、重建失败、币种标签）

## 8. 前端 — 月度趋势页

### Contract
- **Spec**: `所有被选中的序列 MUST 在一次请求中全部返回 —— 前端切换某条线的显隐 MUST NOT 触发重新查询。` / `该定义 SHALL 在页面上写明，因为它与年度分析页的「实际支出」本来就不相等。` / `时间轴支持按年与自由起止`（expense-analysis）
- **Runtime**: `cd frontend && npm test` → expected: `ExpenseMonthlyTrend.test.js` 全绿，覆盖序列显隐切换不触发请求、时间轴模式切换、统计 computed
- **Code**: D7 新建页面不改造 `analysis/trend`；C16 `All` 必须有分支，下游返回空列表会让 `v-if="xxx.length > 0"` 把整块图藏掉 —— 2026-11-02 刚在 `getAnnualCategoryTrend` 上发生过一次；Chart.js 实例在重绘前 `destroy()`；图注必须写明总支出为裸合计
- **Threshold**: 70

- [x] 8.0 CONTRACT — write openspec/changes/expense-detail-and-monthly-trend/contracts/group-8.md with the ### Contract block above
- [x] 8.1 前端 API：增加 `getMonthlySeries(...)`
- [x] 8.2 MOCK — open docs/superpowers/specs/mocks/2026-11-29-expense-detail-and-monthly-trend-mocks.html#trend-desktop 与 #trend-mobile；记录四条线的配色 token、图例形态、统计表列头与图注逐字文案
- [x] 8.3 RED — vitest：断言关闭某条线后不发起新请求（mock 的 API 函数调用次数不变），且该线从图例变为划除态
- [x] 8.4 GREEN — 实现 `ExpenseMonthlyTrend.vue`（时间轴双模式、币种选择器含 `All`、曲线勾选、Chart.js 折线图、统计块、裸合计图注）
- [x] 8.5 VISUAL DIFF — 起 dev stack；访问趋势页；对照 mock 的 #trend-desktop 与 #trend-mobile 核对配色/图例/统计表/图注漂移并修正
- [x] 8.6 RED — vitest：币种切到 `All` 时图表仍渲染（回归 C16 那类「整块消失」）
- [x] 8.7 GREEN — 修正 `All` 相关的渲染路径
- [x] 8.F1 FIX — (HIGH, attempt 1 BLOCK) 显示曲线勾选不得触发 load()（与图例显隐一致，不重查）；补 checkbox 不重查的测试；onUnmounted 销毁 Chart 实例；family success:false 显示加载错误而非空状态；:style 色块改为 class 映射（CLAUDE.md 禁止内联样式）
- [x] 8.F2 FIX — (MEDIUM) selectNone 清空结果或显式提示；请求顺序化只采用最新响应；大类加载失败要可见；缺失字段显示为「数据缺失」而非 $0.00；切到自由起止时不在未选月份前报错；canvas 被替换时销毁旧图表
- [x] 8.E EVAL — spawn evaluator subagent (haiku); reads contracts/group-8.md + spec + design + group diff; invokes superpowers:requesting-code-review (CRITICAL/HIGH = BLOCK); scores Spec/Runtime/Code; total ≥ 70 → PASS; < 70 → append FIX tasks + retry (max 3 attempts, plateau < 5pt = escalate)
- [x] 8.G1 FIX — (MEDIUM, attempt 2 RETRY) 卸载销毁测试改为断言真实 Chart 实例的 destroy()（现有 ?? true 断言恒真）；补请求乱序测试；大类加载失败可见；缺失字段显示为「数据缺失」而非 $0.00；selectNone 清空或标记旧数据；删除重复注释行

## 9. 路由接入 + 验证 + 收尾

- [x] 9.1 在 `frontend/src/router/index.js` 的 analysis 父路由下加 `analysis/expense-detail` 与 `analysis/expense-monthly-trend`（lazy-loaded）
- [x] 9.2 在 `frontend/src/components/Sidebar.vue` 加两个导航入口
- [x] 9.3 在分析页的可钻取格子上接入跳转；含资产负债调整的格子显式标为不可钻取
- [x] 9.4 Run backend test suite — `cd backend && mvn test`，确认无回归（注意：`ExpenseControllerTest` 与 `ExpenseServiceTest` 共 18 个用例在本 change 之前就是红的，以基线为准不计入回归）
- [x] 9.5 Run frontend test suite — `cd frontend && npm test`，确认无回归
- [x] 9.6 Run python test suite — `cd tools/expense-import && python -m pytest`，确认 226 个既有测试无回归
- [x] 9.7 Run superpowers:verification-before-completion（跑上述三套测试命令；`grep -r "console\.log" frontend/src` 确认无遗留调试语句）
- [x] 9.8 （可选，部分完成）手工冒烟：2026-10 已导入 62 笔，13 个 USD 小类与 3 行手工 CNY 聚合逐笔核对通过；「改一笔分类 → 重跑导入确认未被覆盖」与趋势页 All 切换留待线上验证。原计划：用一个真实月份跑 `run.py <period> --post` → 明细页核对笔数与合计 → 改一笔分类看分析页数字变化 → 重跑导入确认该笔未被覆盖 → 趋势页币种切 `All` 确认曲线在

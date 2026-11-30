### Contract
- **Spec**: `推送 SHALL 按来源哈希做 upsert，MUST NOT 采用「整期替换」语义。推送响应 MUST 包含服务端的处理结果：新增笔数、因手工改动而跳过的笔数、以及被跳过的笔的标识。客户端 MUST NOT 自行推断这些数字。` / `执行前系统 MUST 列出将被丢弃的手工改动的笔数与清单，并要求多于一次的确认。` / `系统 SHALL 支持按期间、大类/小类、币种、来源、金额区间、摘要关键词筛选明细，并分页返回。默认 MUST 只加载当前期间，MUST NOT 在无筛选条件时扫描全表。`（expense-import、expense-detail）
- **Runtime**: `cd backend && mvn test -Dtest=ExpenseDetailControllerTest` → expected: 各端点返回 `{success, data}` 形状，缺 `Authorization` 返回 401；按 id 访问别家明细返回 403 且错误信息与「不存在」一致；查询参数里的别家 `familyId` 被静默限定到调用方家庭（`AuthHelper` 的既有行为，本 change 不改）；无分页参数时服务端默认当月、50 条/页，且回报实际生效的页大小
- **Code**: 明细用**独立 DTO**，不复用 `BatchExpenseRecordRequest`（后者带 `@DecimalMin("0.01")`，会拒掉每一笔退款）；`familyId` 带 `@NotNull` 时客户端必须传 —— `@Valid` 在方法体之前执行，controller 的覆盖逻辑根本没机会运行；响应统一包成含 `success` 与 `data`/`error` 的 Map
- **Threshold**: 80

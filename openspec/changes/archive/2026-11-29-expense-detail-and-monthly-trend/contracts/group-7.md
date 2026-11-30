### Contract
- **Spec**: `系统 SHALL 支持按期间、大类/小类、币种、来源、金额区间、摘要关键词筛选明细，并分页返回。` / `期间的明细状态可查且三态可分` / `执行前系统 MUST 列出将被丢弃的手工改动的笔数与清单，并要求多于一次的确认。`（expense-detail、expense-import）
- **Runtime**: `cd frontend && npm test` → expected: `ExpenseDetail.test.js` 全绿，覆盖三态徽章的条件渲染、筛选 computed、强制重建确认弹窗的显隐
- **Code**: C12 Tailwind utility class，不写 scoped style 与 inline style；C13 金额一律 `formatCurrency(value, currency)`；C14 非管理员用 `familyAPI.getDefault()`；C15 Axios 拦截器已拆一层，读 `response.success` 而非 `response.data.success`；primary 为项目自己的绿 `hsl(142 76% 36%)` 不是蓝
- **Threshold**: 70

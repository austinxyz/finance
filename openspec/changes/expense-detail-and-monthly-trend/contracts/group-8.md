### Contract
- **Spec**: `所有被选中的序列 MUST 在一次请求中全部返回 —— 前端切换某条线的显隐 MUST NOT 触发重新查询。` / `该定义 SHALL 在页面上写明，因为它与年度分析页的「实际支出」本来就不相等。` / `时间轴支持按年与自由起止`（expense-analysis）
- **Runtime**: `cd frontend && npm test` → expected: `ExpenseMonthlyTrend.test.js` 全绿，覆盖序列显隐切换不触发请求、时间轴模式切换、统计 computed
- **Code**: D7 新建页面不改造 `analysis/trend`；C16 `All` 必须有分支，下游返回空列表会让 `v-if="xxx.length > 0"` 把整块图藏掉 —— 2026-11-02 刚在 `getAnnualCategoryTrend` 上发生过一次；Chart.js 实例在重绘前 `destroy()`；图注必须写明总支出为裸合计
- **Threshold**: 70

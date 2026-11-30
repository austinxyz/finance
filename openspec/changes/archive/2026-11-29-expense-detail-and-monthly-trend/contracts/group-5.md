### Contract
- **Spec**: `明细的身份 SHALL 为 来源 + 账号 + 交易日期 + 金额 + 原始摘要 的哈希，外加该来源文件内相同哈希的出现序号。序号 MUST 按文件内出现次序计算，MUST NOT 按入库顺序计算。` / `库中标记为「手工改动」的明细，重跑导入 SHALL 默认跳过…系统 SHALL 报告跳过的笔数。`（expense-import）
- **Runtime**: `cd tools/expense-import && python -m pytest` → expected: 既有 226 个测试不回归，新增哈希+序号与推送载荷用例全绿
- **Code**: D2 序号在 **Python 侧**按文件内出现次序计算并随载荷推送 —— 后端看不到文件，只能按入库顺序算，而那正是重新下载 CSV 行序变化时会出错的方式；跳过计数只能由服务端返回，客户端不自行推断
- **Threshold**: 80

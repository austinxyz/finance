### Contract
- **Spec**: `保护策略 SHALL 按数据类型声明，而非一个全局布尔。新增数据类型时 MUST 显式声明其删除策略，未声明者默认继承「受保护则禁删」。明细类型与由明细派生的聚合行 SHALL 被声明为允许删除。用户手工维护的聚合行（无明细期间）与资产、负债、收入 MUST 保持禁删。例外被使用时 SHALL 留痕：记录期间、笔数、操作者。`（expense-tracking）
- **Runtime**: `cd backend && mvn test -Dtest=DataProtectionServiceTest` → expected: 三个场景全绿 —— 手工聚合行禁删、明细可删、未声明类型继承禁删
- **Code**: D4 不保留两参数旧重载（留着就等于留一条默认绕过的路，且编译期才能保证 6 个调用点都改到）；留痕用结构化日志不建审计表 —— 本项目没有审计基础设施，为一个开关单建表是过度设计
- **Threshold**: 80

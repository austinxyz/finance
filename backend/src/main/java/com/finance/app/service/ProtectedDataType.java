package com.finance.app.service;

/**
 * 受数据保护策略管辖的数据类型。
 *
 * <p>为什么要按类型分，而不是一个全局开关：家庭开启 {@code is_protected} 的本意是
 * 护住手输的真实财务历史。支出明细不属于这一类 —— 它由 CSV 重新导入即可恢复，
 * 由它派生的聚合行同理。把这两类一律禁删的后果是：规则改动淘汰掉的小类会在库里
 * 留下一个没有任何交易支撑的数字，而那恰好违反「聚合 = 明细聚合」这条不变量。
 *
 * <p><b>默认是禁删。</b>新增类型时若不显式传 {@code true}，它就继承禁删 ——
 * 这样「忘了想这件事」的结果是保守的那一边，而不是悄悄获得删除权限。
 */
public enum ProtectedDataType {

    /** 资产账户与其时序记录 —— 手输孤本，禁删。 */
    ASSET,

    /** 负债账户与其时序记录 —— 手输孤本，禁删。 */
    LIABILITY,

    /** 收入记录 —— 手输孤本，禁删。 */
    INCOME,

    /** 用户手工维护的月度聚合开支记录（无明细期间）—— 手输孤本，禁删。 */
    EXPENSE_RECORD,

    /** 支出明细 —— 可由 CSV 重新导入，允许删除。 */
    EXPENSE_DETAIL(true),

    /** 由明细派生的聚合开支行 —— 可由明细重算，允许删除。 */
    DERIVED_EXPENSE_AGGREGATE(true),

    /** 投资交易 —— 手输孤本，禁删。 */
    INVESTMENT_TRANSACTION,

    /** 房产记录 —— 手输孤本，禁删。 */
    PROPERTY_RECORD,

    /** 开支预算 —— 手输孤本，禁删。 */
    EXPENSE_BUDGET,

    /** 现金流报告 —— 手输参数的产物，禁删。 */
    RUNWAY_REPORT;

    private final boolean deletableWhenProtected;

    ProtectedDataType() {
        this(false);
    }

    ProtectedDataType(boolean deletableWhenProtected) {
        this.deletableWhenProtected = deletableWhenProtected;
    }

    /**
     * 该类型在 {@code is_protected = true} 的家庭下是否仍允许删除。
     */
    public boolean isDeletableWhenProtected() {
        return deletableWhenProtected;
    }
}

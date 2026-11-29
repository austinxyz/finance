package com.finance.app.service;

/**
 * 一个记账期间的明细状态。
 *
 * <p>为什么要三态：{@link #NEVER_IMPORTED} 与 {@link #IMPORTED_EMPTY} 的明细笔数
 * 都是 0，含义却相反 —— 前者的聚合是用户手输的值，必须保留；后者的聚合应当为零，
 * 沿用旧值就是在显示一个没有任何交易支撑的数字。只数笔数的实现会把两者混为一谈。
 */
public enum PeriodDetailStatus {

    /** 从未导入过。聚合是手工维护的值，不可钻取。 */
    NEVER_IMPORTED,

    /** 有明细。聚合由明细派生，可钻取。 */
    HAS_DETAIL,

    /** 曾导入，当前零笔（被删空或整期重建后为空）。聚合应为零。 */
    IMPORTED_EMPTY
}

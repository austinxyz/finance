package com.finance.app.service.expense;

import java.math.BigDecimal;
import java.util.List;

/**
 * 月度多序列查询的结果。
 *
 * <p>所有被选中的序列一次返回：前端切换某条线的显隐不得触发重新查询。
 *
 * <p>{@code periods} 是区间内**每一个**月份，含两端。某条线在某月没有数据时
 * 填 0 而不是跳过 —— 跳过会让曲线错位，把后一个月的值画到前一个月的位置上。
 */
public record MonthlySeriesResult(List<String> periods,
                                  String currency,
                                  List<Series> series) {

    /**
     * 一条线。{@code key} 与请求里的 seriesKey 一一对应，前端靠它做显隐与配色。
     *
     * @param values 与 {@code periods} 等长且一一对应
     * @param average 除数是区间月份数，不是固定 12
     */
    public record Series(String key,
                         String label,
                         List<BigDecimal> values,
                         BigDecimal total,
                         BigDecimal average,
                         String peakPeriod,
                         BigDecimal peakAmount) {
    }
}

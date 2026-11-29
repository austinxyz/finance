package com.finance.app.service.expense;

import java.util.List;

/**
 * 月度多序列查询的入参。
 *
 * @param currency 具体币种，或 {@code All}（各币种折算为 USD 后相加）
 * @param seriesKeys 要画哪几条线：{@code TOTAL}、{@code FIXED_DAILY}、
 *        {@code LARGE_IRREGULAR}、{@code major:<id>}、{@code minor:<id>}
 */
public record MonthlySeriesRequest(Long familyId,
                                   String startPeriod,
                                   String endPeriod,
                                   String currency,
                                   List<String> seriesKeys) {
}

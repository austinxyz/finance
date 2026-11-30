package com.finance.app.service.expense;

import java.math.BigDecimal;

/**
 * 一个币种的合计。
 *
 * <p>刻意不提供「总和」字段：把 ¥30298 当成 $30298 加进美元，
 * 得到的数既不是美元也不是人民币，而且看上去完全正常。
 * 要折算请显式走 {@code ExchangeRateService}。
 */
public record CurrencyTotal(String currency, BigDecimal amount) {
}

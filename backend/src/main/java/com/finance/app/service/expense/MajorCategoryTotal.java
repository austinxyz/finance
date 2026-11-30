package com.finance.app.service.expense;

import java.math.BigDecimal;

/**
 * 一个大类在一个币种下的合计。
 *
 * <p>一个大类可能有多条（USD 一条、CNY 一条）—— 合成一条就得折算，
 * 而不折算直接相加会得到一个既不是美元也不是人民币的数。
 */
public record MajorCategoryTotal(Long majorCategoryId, String currency, BigDecimal amount) {
}

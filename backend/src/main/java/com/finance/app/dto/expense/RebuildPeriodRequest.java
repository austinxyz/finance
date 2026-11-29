package com.finance.app.dto.expense;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 强制重建一个期间的导入明细。
 *
 * <p>{@code confirmedPeriod} 必须与 {@code expensePeriod} 逐字相同 ——
 * 这是让「手滑点到」无法生效的那道闩：用户得把期间重新敲一遍。
 * 纯手工笔不在重建范围内。
 */
@Data
public class RebuildPeriodRequest {

    @NotNull(message = "familyId 不能为空")
    private Long familyId;

    @NotBlank(message = "expensePeriod 不能为空")
    private String expensePeriod;

    /** 用户重新敲一遍的期间。不匹配则拒绝执行。 */
    private String confirmedPeriod;

    /**
     * 调用方确认的「将被丢弃的手工改动笔数」，取自重建预览接口。
     *
     * <p>这个数猜不出来，所以它同时也是「你确实看过那份清单」的证据。
     * 与服务端实际统计不一致时拒绝执行 —— 可能是清单看的是另一个期间，
     * 也可能是看完之后数据又变了，两种都该让人重看一遍。
     */
    private Integer acknowledgedManualEditCount;
}

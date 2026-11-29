package com.finance.app.dto.expense;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 一笔支出明细的读侧表示。
 *
 * <p>只放服务端真的会填的字段。分类名称与折算后的 USD 值留到前端那一组再加 ——
 * 声明了却永远是 null 的字段比没有这个字段更糟，调用方会以为它有值。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ExpenseDetailDTO {

    private Long id;

    @NotNull(message = "交易日期不能为空")
    private LocalDate txnDate;
    private String expensePeriod;
    private Long majorCategoryId;

    @NotNull(message = "小类不能为空")
    private Long minorCategoryId;

    /**
     * 原币种金额，<b>可为负</b>（退款、返现）。
     * 这里刻意不加 {@code @DecimalMin} —— 加了每一笔退款都会在进服务之前被拒。
     */
    @NotNull(message = "金额不能为空")
    private BigDecimal amount;

    @NotBlank(message = "币种不能为空")
    private String currency;

    private String source;
    private String account;
    private String description;

    /** 用户备注。与 description（银行原文）分开，互不覆盖。 */
    private String note;

    /** 手工笔为 null —— 它不参与导入去重。 */
    private String sourceHash;
    private Integer occurrence;

    /** 被人改过。重跑导入会跳过这一笔。 */
    private Boolean manuallyEdited;
}

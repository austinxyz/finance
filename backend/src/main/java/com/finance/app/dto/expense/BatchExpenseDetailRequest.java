package com.finance.app.dto.expense;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 导入侧批量推送明细。
 *
 * <p><b>金额不设下限校验。</b>现有的 {@code BatchExpenseRecordRequest} 等三个 DTO
 * 都带 {@code @DecimalMin("0.01")}，照抄过来会让每一笔退款在进入系统之前就被拒绝，
 * 而退款在小类内对冲正是月度数字算得对的前提。
 *
 * <p>{@code familyId} 带 {@code @NotNull}：controller 虽然会用
 * {@code AuthHelper.getFamilyIdFromAuth} 覆盖它，但 {@code @Valid} 在方法体<b>之前</b>
 * 执行 —— 不传会在校验阶段就被拒（HTTP 400），覆盖逻辑根本没机会运行。
 */
@Data
public class BatchExpenseDetailRequest {

    @NotNull(message = "familyId 不能为空")
    private Long familyId;

    @NotBlank(message = "expensePeriod 不能为空")
    private String expensePeriod;

    @NotNull(message = "details 不能为空")
    @Size(min = 1, message = "至少要有一笔明细")
    @Valid
    private List<DetailItem> details;

    @Data
    public static class DetailItem {

        @NotNull(message = "交易日期不能为空")
        private LocalDate txnDate;

        @NotNull(message = "小类不能为空")
        private Long minorCategoryId;

        /** 可为负 —— 退款。这里<b>不要</b>加 @DecimalMin。 */
        @NotNull(message = "金额不能为空")
        private BigDecimal amount;

        @NotBlank(message = "币种不能为空")
        private String currency;

        @NotBlank(message = "来源不能为空")
        private String source;

        private String account;
        private String description;
        private String rawType;

        /** 内容哈希。缺它的笔会被当作手工笔，永远不参与去重。 */
        @NotBlank(message = "sourceHash 不能为空")
        private String sourceHash;

        /**
         * 该来源文件内相同哈希的出现序号，从 1 起。
         * 由导入端按文件内出现顺序计算 —— 服务端看不到文件，算不了这个。
         */
        @NotNull(message = "occurrence 不能为空")
        private Integer occurrence;
    }
}

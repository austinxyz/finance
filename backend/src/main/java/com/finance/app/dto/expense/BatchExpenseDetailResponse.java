package com.finance.app.dto.expense;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 批量推送明细的结果。
 *
 * <p>{@code skipped} 与 {@code skippedRows} 由服务端给出，客户端不自行推断 ——
 * 哪些笔被人改过只有库里知道。命令行据此打印「跳过 N 笔手工改动」。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class BatchExpenseDetailResponse {

    private int inserted;
    private int updated;

    /** 本次推送中不再出现、因而被清掉的导入笔数。 */
    private int removed;

    /** 因为已被手工改动而保留原样、未被 CSV 覆盖的笔数。 */
    private int skipped;

    /** 被跳过的笔，供命令行逐条列出，让用户知道是哪几笔。 */
    private List<SkippedRow> skippedRows;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SkippedRow {
        private Long id;
        private String sourceHash;
        private Integer occurrence;
        private String description;
    }
}

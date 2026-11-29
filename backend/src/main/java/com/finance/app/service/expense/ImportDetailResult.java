package com.finance.app.service.expense;

import com.finance.app.model.ExpenseDetailRecord;

import java.util.List;

/**
 * 批量导入明细的结果。
 *
 * <p>{@code skipped} 与 {@code skippedRows} 必须由服务端给出：哪些笔被人改过
 * 只有库里知道，导入端推完之后无从推断。命令行据此打印「跳过 N 笔手工改动」。
 */
public record ImportDetailResult(int inserted,
                                 int updated,
                                 int skipped,
                                 List<ExpenseDetailRecord> skippedRows) {
}

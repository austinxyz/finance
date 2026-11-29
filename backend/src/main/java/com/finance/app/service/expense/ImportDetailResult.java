package com.finance.app.service.expense;

import com.finance.app.model.ExpenseDetailRecord;

import java.util.List;

/**
 * 批量导入明细的结果。
 *
 * <p>{@code skipped} 与 {@code skippedRows} 必须由服务端给出：哪些笔被人改过
 * 只有库里知道，导入端推完之后无从推断。命令行据此打印「跳过 N 笔手工改动」。
 *
 * <p>{@code removed} 是本次推送中<b>不再出现</b>而被清掉的导入笔数 ——
 * 规则改动（例如某商户改判为 IGNORE）会让一笔从 CSV 侧消失，留着它就是让一笔
 * 已经不算开支的交易继续计入聚合。
 */
public record ImportDetailResult(int inserted,
                                 int updated,
                                 int skipped,
                                 int removed,
                                 List<ExpenseDetailRecord> skippedRows) {
}

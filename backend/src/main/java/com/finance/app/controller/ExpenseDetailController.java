package com.finance.app.controller;

import com.finance.app.dto.expense.BatchExpenseDetailRequest;
import com.finance.app.dto.expense.BatchExpenseDetailResponse;
import com.finance.app.dto.expense.ExpenseDetailDTO;
import com.finance.app.dto.expense.RebuildPeriodRequest;
import com.finance.app.model.ExpenseDetailRecord;
import com.finance.app.security.AuthHelper;
import com.finance.app.service.PeriodDetailStatus;
import com.finance.app.service.expense.ExpenseDetailService;
import com.finance.app.service.expense.ImportDetailResult;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 支出明细 REST 端点。
 *
 * <p>既有的 {@code POST /expenses/records/batch}（按小类聚合写入）<b>保留不动</b>，
 * 供尚未由明细接管的历史期间使用。
 */
@RestController
@RequestMapping("/expenses/details")
@RequiredArgsConstructor
@Slf4j
public class ExpenseDetailController {

    private final ExpenseDetailService detailService;
    private final AuthHelper authHelper;

    private static final int DEFAULT_PAGE_SIZE = 50;

    // ============ 导入 ============

    /**
     * 批量推送明细（按来源哈希 upsert）。
     *
     * <p>响应里的 {@code skipped} / {@code skippedRows} 由服务端给出 ——
     * 哪些笔被人改过只有库里知道，导入端推完之后无从推断。
     */
    @PostMapping("/batch")
    public ResponseEntity<Map<String, Object>> batchImport(
            @Valid @RequestBody BatchExpenseDetailRequest request,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
            Long familyId = authHelper.getAuthorizedFamilyId(authHeader, request.getFamilyId());
            Long userId = authHelper.getUserIdFromAuth(authHeader);

            List<ExpenseDetailRecord> incoming = request.getDetails().stream()
                    .map(item -> toEntity(item, familyId, request.getExpensePeriod()))
                    .collect(Collectors.toList());

            ImportDetailResult result = detailService.importDetails(
                    familyId, request.getExpensePeriod(), incoming, userId);

            BatchExpenseDetailResponse payload = new BatchExpenseDetailResponse(
                    // 顺序跟着 DTO 的字段声明走：inserted, updated, removed, skipped
                    result.inserted(), result.updated(), result.removed(), result.skipped(),
                    result.skippedRows().stream()
                            .map(r -> new BatchExpenseDetailResponse.SkippedRow(
                                    r.getId(), r.getSourceHash(), r.getOccurrence(), r.getDescription()))
                            .collect(Collectors.toList()));

            return ResponseEntity.ok(ok(payload));
    }

    private ExpenseDetailRecord toEntity(BatchExpenseDetailRequest.DetailItem item,
                                         Long familyId, String period) {
        ExpenseDetailRecord d = new ExpenseDetailRecord();
        d.setFamilyId(familyId);
        d.setExpensePeriod(period);
        d.setTxnDate(item.getTxnDate());
        d.setMinorCategoryId(item.getMinorCategoryId());
        d.setAmount(item.getAmount());
        d.setCurrency(item.getCurrency());
        d.setSource(item.getSource());
        d.setAccount(item.getAccount());
        d.setDescription(item.getDescription());
        d.setRawType(item.getRawType());
        d.setSourceHash(item.getSourceHash());
        d.setOccurrence(item.getOccurrence());
        return d;
    }

    // ============ 查询 ============

    /**
     * 明细分页查询。
     *
     * <p>分页参数缺省时由服务端给默认值 —— 明细表的行数远超其余任何表，
     * 一次无界查询就是一次全表扫描。
     */
    @GetMapping
    public ResponseEntity<Map<String, Object>> search(
            @RequestParam(required = false) Long familyId,
            @RequestParam(required = false) String period,
            @RequestParam(required = false) Long majorCategoryId,
            @RequestParam(required = false) Long minorCategoryId,
            @RequestParam(required = false) String currency,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) BigDecimal minAmount,
            @RequestParam(required = false) BigDecimal maxAmount,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "false") boolean allPeriods,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) int size,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Long targetFamily = authHelper.getAuthorizedFamilyId(authHeader, familyId);

        // 不指定期间时默认只查当月。明细表的行数远超其余任何表，一次无界查询
        // 就是一次全表扫描；要跨期间必须显式说 allPeriods=true。
        String effectivePeriod = period;
        if ((effectivePeriod == null || effectivePeriod.isBlank()) && !allPeriods) {
            effectivePeriod = java.time.YearMonth.now().toString();
        }

        Page<ExpenseDetailRecord> result = detailService.search(
                    targetFamily, effectivePeriod, majorCategoryId, minorCategoryId, currency,
                    source, minAmount, maxAmount, keyword, page, size);

            Map<String, Object> data = new HashMap<>();
            data.put("content", result.getContent().stream().map(this::toDto).collect(Collectors.toList()));
            data.put("totalElements", result.getTotalElements());
            data.put("totalPages", result.getTotalPages());
            data.put("page", result.getNumber());
            // 回报实际生效的页大小，不是请求值 —— service 会把它夹到 1..200，
            // 原样回显会让调用方以为自己要的 500 条生效了
            data.put("size", result.getSize());
            // 整个筛选结果的合计，不是当前页的 —— 前端只有这一页，自己算不出来
            data.put("totals", detailService.sumSearch(
                    targetFamily, effectivePeriod, majorCategoryId, minorCategoryId,
                    currency, source, minAmount, maxAmount, keyword));
            // 大类合计条，刻意不传 majorCategoryId：选中一个大类之后，
            // 条上仍要能看到并切到其余大类
            data.put("majorTotals", detailService.sumByMajor(
                    targetFamily, effectivePeriod, minorCategoryId,
                    currency, source, minAmount, maxAmount, keyword));
            return ResponseEntity.ok(ok(data));
    }

    private ExpenseDetailDTO toDto(ExpenseDetailRecord d) {
        ExpenseDetailDTO dto = new ExpenseDetailDTO();
        dto.setId(d.getId());
        dto.setTxnDate(d.getTxnDate());
        dto.setExpensePeriod(d.getExpensePeriod());
        dto.setMajorCategoryId(d.getMajorCategoryId());
        dto.setMinorCategoryId(d.getMinorCategoryId());
        dto.setAmount(d.getAmount());
        dto.setCurrency(d.getCurrency());
        dto.setSource(d.getSource());
        dto.setAccount(d.getAccount());
        dto.setDescription(d.getDescription());
        dto.setNote(d.getNote());
        dto.setSourceHash(d.getSourceHash());
        dto.setOccurrence(d.getOccurrence());
        dto.setManuallyEdited(d.getManuallyEdited());
        return dto;
    }

    /**
     * 筛选器用的来源选项。取自该家庭实际存在的数据，不是写死的解析器清单 ——
     * 写死的话新加解析器要改两处，漏改就选不到。
     */
    @GetMapping("/sources")
    public ResponseEntity<Map<String, Object>> sources(
            @RequestParam(required = false) Long familyId,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Long targetFamily = authHelper.getAuthorizedFamilyId(authHeader, familyId);
        return ResponseEntity.ok(ok(detailService.listSources(targetFamily)));
    }

    // ============ 期间状态 ============

    @GetMapping("/period-status")
    public ResponseEntity<Map<String, Object>> periodStatus(
            @RequestParam(required = false) Long familyId,
            @RequestParam String period,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
            Long targetFamily = authHelper.getAuthorizedFamilyId(authHeader, familyId);
            PeriodDetailStatus status = detailService.getPeriodStatus(targetFamily, period);

            Map<String, Object> data = new HashMap<>();
            data.put("period", period);
            data.put("status", status.name());
            data.put("drillable", status == PeriodDetailStatus.HAS_DETAIL);
            // 有聚合金额但没有明细支撑的部分。不报的话，明细页会静默少掉
            // 这些钱，而徽章还在说「可钻取」
            data.put("undrillableTotals", detailService.undrillableTotals(targetFamily, period));
            // 同样的钱按大类摊开，供大类合计条显示 —— 否则一个只有人民币的
            // 大类（如 2026-11 的人情 ¥40,000）在条上完全不存在
            data.put("undrillableByMajor", detailService.undrillableByMajor(targetFamily, period));
            return ResponseEntity.ok(ok(data));
    }

    // ============ 强制重建 ============

    /**
     * 重建将丢弃哪些手工改动。调用方必须先把这份清单给用户看过。
     */
    @GetMapping("/rebuild-preview")
    public ResponseEntity<Map<String, Object>> rebuildPreview(
            @RequestParam(required = false) Long familyId,
            @RequestParam String period,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
            Long targetFamily = authHelper.getAuthorizedFamilyId(authHeader, familyId);
            List<ExpenseDetailRecord> losses = detailService.previewRebuildLosses(targetFamily, period);

            Map<String, Object> data = new HashMap<>();
            data.put("period", period);
            data.put("manualEditCount", losses.size());
            data.put("losses", losses.stream().map(this::toDto).collect(Collectors.toList()));
            return ResponseEntity.ok(ok(data));
    }

    @PostMapping("/rebuild")
    public ResponseEntity<Map<String, Object>> rebuild(
            @Valid @RequestBody RebuildPeriodRequest request,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
            Long familyId = authHelper.getAuthorizedFamilyId(authHeader, request.getFamilyId());
            Long userId = authHelper.getUserIdFromAuth(authHeader);

            // 回显必须逐字相同。service 层也有同一道检查 —— 规格约束的是这个能力，
            // 换一个调用入口不该就能绕过。
            if (request.getConfirmedPeriod() == null
                    || !request.getConfirmedPeriod().equals(request.getExpensePeriod())) {
                return ResponseEntity.badRequest().body(
                        fail("强制重建需要重新输入期间以确认，且必须与待重建的期间一致"));
            }

            int deleted = detailService.forceRebuildPeriod(
                    familyId, request.getExpensePeriod(), request.getConfirmedPeriod(),
                    request.getAcknowledgedManualEditCount(), userId);

            Map<String, Object> data = new HashMap<>();
            data.put("deleted", deleted);
            data.put("period", request.getExpensePeriod());
            return ResponseEntity.ok(ok(data));
    }

    // ============ 手工增删改 ============

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(
            @Valid @RequestBody ExpenseDetailDTO dto,
            @RequestParam(required = false) Long familyId,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
            Long targetFamily = authHelper.getAuthorizedFamilyId(authHeader, familyId);
            Long userId = authHelper.getUserIdFromAuth(authHeader);

            ExpenseDetailRecord input = new ExpenseDetailRecord();
            input.setFamilyId(targetFamily);
            input.setTxnDate(dto.getTxnDate());
            input.setExpensePeriod(dto.getExpensePeriod());
            input.setMajorCategoryId(dto.getMajorCategoryId());
            input.setMinorCategoryId(dto.getMinorCategoryId());
            input.setAmount(dto.getAmount());
            input.setCurrency(dto.getCurrency());
            input.setDescription(dto.getDescription());
            input.setNote(dto.getNote());

            return ResponseEntity.ok(ok(toDto(detailService.createManualDetail(input, userId))));
    }

    @PutMapping("/{id}")
    public ResponseEntity<Map<String, Object>> update(
            @PathVariable Long id,
            @RequestBody ExpenseDetailDTO dto,
            @RequestParam(required = false) Long familyId,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Long targetFamily = authHelper.getAuthorizedFamilyId(authHeader, familyId);
        Long userId = authHelper.getUserIdFromAuth(authHeader);
        return ResponseEntity.ok(ok(toDto(detailService.updateDetail(
                id, targetFamily, dto.getMinorCategoryId(), dto.getAmount(),
                dto.getCurrency(), dto.getDescription(), dto.getNote(), userId))));
    }

    /**
     * 删除一笔。操作者从 token 推导，<b>不从请求体取</b> ——
     * 留痕记的必须是真正动手的人，不是调用方声称的身份。
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> delete(
            @PathVariable Long id,
            @RequestParam(required = false) Long familyId,
            @RequestHeader(value = "Authorization", required = false) String authHeader) {
        Long targetFamily = authHelper.getAuthorizedFamilyId(authHeader, familyId);
        Long userId = authHelper.getUserIdFromAuth(authHeader);
        detailService.deleteDetail(id, targetFamily, userId);
        return ResponseEntity.ok(ok(Map.of("deleted", id)));
    }

    // ============ 响应信封 ============

    private Map<String, Object> ok(Object data) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", true);
        body.put("data", data);
        return body;
    }

    private Map<String, Object> fail(String message) {
        Map<String, Object> body = new HashMap<>();
        body.put("success", false);
        body.put("message", message);
        return body;
    }
}

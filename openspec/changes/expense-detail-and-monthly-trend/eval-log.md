# Eval Log — expense-detail-and-monthly-trend

<!-- Appended by evaluator subagent after each N.E EVAL run -->

- group: 1
  attempt: 1
  scores: {spec: 70, runtime: 100, code: 75}
  total: 83
  status: PASS
  findings:
    - "Spec: unique constraint now includes currency in ExpenseRecord entity and in V1 migration SQL; migration not yet executed against a real DB (task 1.1 pending, expected)"
    - "Spec: ExpenseDetailRecord.amount allows negatives (no @DecimalMin on entity); the detail DTO that MUST NOT carry @DecimalMin is not in this diff, so that clause is unverified"
    - "Spec: expense-tracking requires aggregate write path to accept negative net amounts, but BatchExpenseRecordRequest @DecimalMin is untouched (design keeps old path validation); not addressed in group 1"
    - "Runtime: mvn -o test -Dtest=ExpenseDetailRecordTest -> Tests run: 8, Failures: 0, Errors: 0, BUILD SUCCESS"
    - "Code (MEDIUM): migration runs DROP INDEX uk_period_category and ADD CONSTRAINT as two separate statements; a failure between them leaves expense_records with no unique key (MySQL DDL is not transactional). A single ALTER TABLE ... DROP INDEX ..., ADD CONSTRAINT ... would be atomic"
    - "Code (MEDIUM): ExpenseDetailRecordTest only checks setters/getters and field defaults; it does not exercise the unique key, the migration, or the repository query. The precision test is tautological for BigDecimal"
    - "Code (MEDIUM): ExpenseDetailRecord uses Lombok @Data on a JPA entity (equals/hashCode over mutable fields); consistent with existing ExpenseRecord but risky for sets and proxies"
    - "Code (LOW): STEP 1 conflict query can only return rows if the old 3-column key was bypassed; it is a valid guard but is expected to be empty"
  fix_tasks:
    - "1.F1 (advisory, non-blocking) — Replace the two-statement DROP/ADD in V1__expense_records_uk_add_currency.sql with one atomic ALTER TABLE statement"
    - "1.F2 (advisory, non-blocking) — Add a test or integration check that verifies the currency-inclusive unique key and that the detail DTO accepts negative amounts"

- group: 2
  attempt: 2
  scores: {spec: 78, runtime: 100, code: 75}
  total: 86
  status: PASS
  findings:
    - "Spec: per-type declaration and default-deny inheritance met (ProtectedDataType constructor default = false; EXPENSE_DETAIL and DERIVED_EXPENSE_AGGREGATE declared deletable; EXPENSE_RECORD, ASSET, LIABILITY, INCOME deny). 'MUST explicitly declare' is not compile-enforced; default-deny is the only enforced behaviour"
    - "Spec (MEDIUM): exemption trace is emitted at validation time, before the delete runs. If the delete then throws or rolls back, the log still records a deletion. 'recordCount' is the intended count, not the actual count, and the log key does not say so. Finding-2 rejection is partly sound (the validator cannot see the actual count) but the ordering gap is not disclosed and is not scheduled"
    - "Code (MEDIUM): DeleteTrace is a public record, so any caller can new DeleteTrace(period, n, anyId). Finding-1 fix is a javadoc convention, not a structural guarantee. The claim that call sites have no chance to supply a wrong identity is overstated. Threat model is internal callers only, so not HIGH"
    - "Code (LOW): AuthHelper.deleteTrace has no production call site yet; the exemption path is exercised only by tests until group 3"
    - "Code (LOW): shouldDefaultToDenyForTypesThatDoNotDeclareDeletable asserts the enum's current table rather than exercising default behaviour for a hypothetical new type"
    - "Out of diff (pre-existing): InvestmentTransactionService.deleteTransaction, RunwayReportService.deleteReport, PropertyRecordService.delete and ExpenseBudgetService.deleteBudget do not call DataProtectionService at all"
    - "Runtime: mvn -o test -Dtest=DataProtectionServiceTest -> Tests run: 13, Failures: 0, Errors: 0, BUILD SUCCESS; log output shows type=DERIVED_EXPENSE_AGGREGATE, so the current enum was compiled"
  fix_tasks:
    - "2.F1 (advisory, non-blocking, before group 3 consumes the trace) — Emit the exemption trace after the delete succeeds, or pass the actual deleted count back from the repository; rename the log key to intendedCount if the intent semantics are kept"
    - "2.F2 (advisory, non-blocking) — Make DeleteTrace construction structurally restricted (package-private factory or a validated AuthHelper-only path) so operatorUserId cannot be supplied by an arbitrary caller"

- group: 3
  attempt: 3
  scores: {spec: 84, runtime: 95, code: 78}
  total: 87
  status: PASS
  findings:
    - "Spec: HIGH-1 claim verified by reading code. importDetails calls markPeriodImported before recalculateAggregate, and isDetailBacked reads the import-state table, so the first-import recalc zeroes legacy derived=false rows without a backfill. Caveat: the test (detailBackedPeriodZeroesLegacyRowsToo) is Mockito-only, so the flush ordering inside one transaction is not proven against MySQL"
    - "Spec (MEDIUM, latent): ExpenseService.updateExpenseRecord, batchSaveExpenseRecords and deleteExpenseRecord still write aggregate rows directly for any period, including detail-backed ones, with no refusal. That breaks the 'MUST NOT coexist and be inconsistent' clause. No production caller of ExpenseDetailService exists yet (grep), so this is latent until group 4/5 wires import"
    - "Spec (MEDIUM): forceRebuildPeriod is guarded only by an echo of the period string. Previewing losses is not enforced at the service layer, and the method deletes without re-importing from CSV. Between delete and re-import the period reads IMPORTED_EMPTY with zeroed aggregates. The expense-import spec wording (list losses, then re-import) is only partly met here"
    - "Spec: manual-row clauses hold. Manual rows have null sourceHash, can't match import upsert, aren't deleted by rebuild (findByFamilyIdAndExpensePeriodAndSourceHashIsNotNull), and createManualDetail refuses non-backed periods, matching the amended spec"
    - "Runtime: mvn -o test -Dtest=ExpenseDetailServiceTest -> Tests run: 29, Failures: 0, Errors: 0, BUILD SUCCESS. Covers recalc, three-state, manual retention, mixed currency, empty data"
    - "Code (LOW): ExpenseRecord.derived is written but never read anywhere. Its javadoc still says recalc must never zero manual rows, which the code now contradicts for detail-backed periods"
    - "Code (LOW): forceRebuildPeriod's javadoc sits above previewRebuildLosses (orphaned block). ExpensePeriodImportState.lastImportedAt is never populated. LocalDate and LocalDateTime imports appear unused. forceRebuildPeriod NPEs on null period"
    - "Code (LOW): FIXED_DAILY fallback in expenseTypeOf is logged at warn but is still a silent default for analysis. recalculateAggregate is a read-compute-write with no lock, which is acceptable for a single-user app"
    - "Code: D3 (same-transaction, per-period recalc, once per batch) and D6 (per-record ExchangeRateService call, no ExchangeRateRepository injection, constructor injection) are met. Trace ordering from group-2 finding 2.F1 is addressed: recordExemptDeleteCompleted runs after the delete"
  fix_tasks:
    - "3.F1 (advisory, before group 4 wires writes) — Refuse updateExpenseRecord, batchSaveExpenseRecords and deleteExpenseRecord on detail-backed periods (isDetailBacked), or route them through recalc. Add a test"
    - "3.F2 (advisory, before group 4 exposes forceRebuild) — Make the rebuild a single operation that re-imports, or document that callers must re-import in the same transaction. Add a service-level loss-list check"
    - "3.F3 (advisory) — Add one DB-backed test (H2 or Testcontainers MySQL) for the first-import legacy zeroing path, to prove the flush ordering"
    - "3.F4 (advisory, cleanup) — Fix the ExpenseRecord.derived javadoc, move the forceRebuildPeriod javadoc, remove unused imports, populate lastImportedAt or drop it"

- group: 4
  attempt: 3
  scores: {spec: 70, runtime: 85, code: 72}
  total: 76
  status: RETRY
  severity_review: "requesting-code-review: no CRITICAL or HIGH found. Data loss, cross-family reach and primary-endpoint failure were each checked and none reproduces: every read and write path resolves familyId via AuthHelper or requireOwnedByFamily (403 for foreign ids); importDetails upserts and skips manually edited rows; majorCategoryOf is applied on insert and manual create. Verdict: no BLOCK. Remaining items scored as MEDIUM or LOW."
  findings:
    - "Runtime: mvn -o test -Dtest='ExpenseDetailControllerTest,ExpenseServiceDetailBackedGuardTest,ExpenseDetailServiceTest' -> Tests run: 52, Failures: 0, Errors: 0, BUILD SUCCESS (controller 14, service 35, guard 3)"
    - "Spec (MEDIUM, claimed fix absent): the implementer says the response now echoes result.getSize()/getNumber(). ExpenseDetailController.search still does data.put(\"page\", page) and data.put(\"size\", size) from the request. With size=500 the service clamps to 200 but the response reports 500. No test covers it. The 'clamped size' fix is not in the staged diff; the unstaged diff is empty"
    - "Spec (MEDIUM): contract Spec clause '执行前系统 MUST 列出将被丢弃的手工改动的笔数与清单，并要求多于一次的确认' is not enforced server-side. POST /expenses/details/rebuild deletes manually edited imported rows (findByFamilyIdAndExpensePeriodAndSourceHashIsNotNull) gated by one echo of the period string. The preview is a separate GET that the server never requires. The rebuild response does not return the loss list, which task 4.6 describes. Deliberate user action with a preview available, so MEDIUM not HIGH; it becomes HIGH if the frontend group skips the preview"
    - "Spec (MEDIUM, written-away gap): contract Runtime expectation is '越权 familyId 被拒'. The spec was amended so a foreign familyId parameter is silently ignored (scoped to the caller's family). The security property holds (cross-family rows are unreachable), and AuthHelper is shared by all endpoints, so leaving it alone is defensible. But the rewritten scenario contradicts the contract, and no test exercises a foreign familyId parameter at all. Acceptable only if the contract is amended to match, which has not happened"
    - "Spec (MEDIUM): POST /expenses/details (manual create) has no @Valid and ExpenseDetailDTO has no constraints. Null minorCategoryId reaches minorRepository.findById(null) and surfaces as a 500, not a 400. Null txnDate with null expensePeriod NPEs in createManualDetail. Acknowledged as not addressed; this is the contract Code clause about @Valid applied to the manual path"
    - "Spec (LOW): the failure envelope uses 'message' (fail()) while the contract says data/error. The project convention note says failure reasons go in 'message', so this is a contract-wording mismatch rather than a defect"
    - "Code (MEDIUM): importDetails issues one findByFamilyIdAndSourceHashAndOccurrence per incoming row (N+1). At a 327-row import that is 327 point lookups plus a findById per row in majorCategoryOf. Batch it with one query on the period's hashes"
    - "Code (MEDIUM): updateDetail resolves the major category with minorRepository.findById(...).ifPresent(...). An unknown minor id is silently accepted and leaves a stale major id. Use majorCategoryOf so the behaviour matches insert and manual create"
    - "Code (LOW): the guard's batch-save call site (ExpenseService.batchSaveExpenseRecords) has no test. Only the update and delete paths are covered by ExpenseServiceDetailBackedGuardTest (3 tests)"
    - "Code (LOW): the search endpoint takes allPeriods as a boolean and defaults to the current month. Correct, but the default is computed from the server clock with YearMonth.now(), not the timezone-aware TimeService the project rules require (CLAUDE.md: ALWAYS use TimeService.getCurrentTimestamp())"
    - "Verified claims: majorCategoryOf exists and throws IllegalArgumentException naming the minor id; 3 tests cover insert, unknown minor, and no-overwrite on update; DTO majorCategoryName, minorCategoryName and amountUsd are removed; the batch DTO has no @DecimalMin and has @NotNull familyId; the rebuild path refuses a mismatched period at the controller and at the service"
  fix_tasks:
    - "4.F1 FIX (MEDIUM, spec) — Make the response of GET /expenses/details report the clamped page size (getSize()) and effective page number (getNumber()), and add a test that size=500 yields a reported size of 200. Or drop the clamp so the request and response agree"
    - "4.F2 FIX (MEDIUM, spec) — Enforce the rebuild preview server-side: either POST /rebuild requires a lossCount echo matching the current manual-edit count, or the rebuild response carries the loss list. Add a test for a rebuild that skips the preview"
    - "4.F3 FIX (MEDIUM, spec/contract) — Resolve the familyId contradiction: amend the contract Runtime line to match the scoped-silently behaviour, or return 403 for a foreign familyId. Add a controller test for the foreign-familyId case either way"
    - "4.F4 FIX (MEDIUM, spec) — Add @Valid and constraints to the manual create path: introduce a ManualExpenseDetailRequest with @NotNull minorCategoryId, @NotNull txnDate, @NotNull amount and @NotBlank currency, and return 400 on failure"
    - "4.F5 FIX (MEDIUM, code) — Replace the per-row findByFamilyIdAndSourceHashAndOccurrence in importDetails with one query on the period's hashes, then match in memory"
    - "4.F6 FIX (MEDIUM, code) — Use majorCategoryOf in updateDetail instead of ifPresent, so an unknown minor id fails loudly and the major id is never stale"
    - "4.F7 FIX (LOW, test) — Add a service-level test that batchSaveExpenseRecords refuses a detail-backed period"

- group: 4
  attempt: 4
  scores: {spec: 72, runtime: 82, code: 68}
  total: 75
  status: RETRY
  severity_review: "requesting-code-review: no CRITICAL or HIGH. No data loss (rebuild deletes only rows with sourceHash, manual rows survive), no cross-family reach (every path goes through AuthHelper or requireOwnedByFamily), primary endpoints work. Remaining items are MEDIUM or LOW."
  verification_per_claim:
    - "4.F1 (echo getSize/getNumber): VERIFIED in code (ExpenseDetailController.search). NOT tested: no controller test sends size=500 and checks the echoed size."
    - "4.F2 (acknowledgedManualEditCount): VERIFIED. Service compares against previewRebuildLosses().size() and refuses on null or mismatch; two service tests exist (forceRebuildRefusesWrongManualEditCount, forceRebuildProceedsWithMatchingCount). Partial on the spec: the count is an integer any client can fetch from the preview GET without a person reading it, so it proves an earlier call happened, not that a user confirmed. Also the count includes pure manual rows (see G2), so the number the user acknowledges is wrong."
    - "4.F3 (contract amended): VERIFIED. group-4.md Runtime line now states the silent scoping of a foreign familyId and the 403 for a foreign detail id, matching the spec and AuthHelper."
    - "4.F4 (@Valid on POST, constraints on DTO): VERIFIED. @Valid on create body; ExpenseDetailDTO has @NotNull txnDate, minorCategoryId, amount and @NotBlank currency. No @DecimalMin on amount in any DTO. Refunds not blocked."
    - "4.F5 (N+1 in importDetails): NOT APPLIED. resolveMajorCategories does one findAllById for minor categories, but importDetails still calls detailRepository.findByFamilyIdAndSourceHashAndOccurrence once per incoming row (ExpenseDetailService.java ~line 291). The per-row findBy that F5 asked to remove is still there. The commit message describes a different change."
    - "4.F6 (updateDetail via majorCategoryOf): VERIFIED (ExpenseDetailService.updateDetail calls majorCategoryOf before assigning). No dedicated test in the run output beyond the insert/update coverage already listed."
    - "4.F7 (batchSave guard test): PARTIAL. ExpenseServiceDetailBackedGuardTest.batchSavePathIsGuarded calls guard.requireNotDetailBacked directly with the same arguments. It does not call ExpenseService.batchSaveExpenseRecords, so the call site is untested. The test name is misleading."
  runtime_run: "cd backend && mvn -o test -Dtest='ExpenseDetailControllerTest,ExpenseServiceDetailBackedGuardTest,ExpenseDetailServiceTest' -> Tests run: 55 (controller 14, service 37, guard 4), Failures: 0, Errors: 0, BUILD SUCCESS"
  findings:
    - "Spec (MEDIUM): previewRebuildLosses uses findByFamilyIdAndExpensePeriodAndManuallyEditedTrue. createManualDetail sets manuallyEdited=true on pure manual rows, so they appear in the loss list and in manualEditCount. forceRebuildPeriod deletes only sourceHash-not-null rows. The user is shown and asked to acknowledge losses that will not happen, and spec 'expense-import' says the 2 pure manual rows are explicitly out of scope. Not data loss (the rows survive), so MEDIUM."
    - "Spec (MEDIUM): the multi-confirmation clause is met only as a server-side echo of an integer. Nothing shows the list to a person. The contract's UX requirement lives in the frontend group and is not verifiable here."
    - "Code (MEDIUM): 4.F5 claimed done, not applied (see above). 327 rows gives 327 point queries."
    - "Code (MEDIUM): 4.F7 test does not exercise the call site it names (see above)."
    - "Code (LOW): ExpenseDetailController.search and the rebuild path compute the current month via YearMonth.now() (server clock), not TimeService as the project CLAUDE.md requires. Pre-existing pattern in the group, not a new defect."
    - "Code (LOW): orphaned javadoc on forceRebuildPeriod (ExpenseDetailService.java ~lines 373-377 sit above previewRebuildLosses). Unused LocalDate import in ExpenseDetailService and ExpenseDetailController."
    - "Test gap (MEDIUM): no controller test for the size echo (4.F1)."
  fix_tasks:
    - "4.G1 FIX (MEDIUM, code) — Remove the per-row findByFamilyIdAndSourceHashAndOccurrence in importDetails. Load the period's imported rows once (or the incoming hash set in one IN query), match in memory, and add a test that asserts a single repository read for a batch of several rows. This is the real 4.F5."
    - "4.G2 FIX (MEDIUM, spec) — Count and list only imported rows for losses: query manuallyEdited=true AND sourceHash IS NOT NULL in previewRebuildLosses, so rebuild-preview manualEditCount and the forceRebuildPeriod count both exclude pure manual rows. Add a test where a manual row exists and is absent from the count and the list."
    - "4.G3 FIX (MEDIUM, test) — Replace batchSavePathIsGuarded with a test that calls ExpenseService.batchSaveExpenseRecords on a detail-backed period and asserts IllegalStateException with no aggregate save. Rename or move the test so its name matches what it exercises."
    - "4.G4 FIX (MEDIUM, test) — Add a controller test for GET /expenses/details?size=500 asserting data.size == 200 (the effective size) and that page is echoed from the service."
    - "4.G5 FIX (LOW, cleanup) — Move the forceRebuildPeriod javadoc onto forceRebuildPeriod, remove unused LocalDate imports in ExpenseDetailService and ExpenseDetailController."
    - "4.G6 FIX (LOW, contract) — Record in group-4.md that acknowledgedManualEditCount is a server-side guard against skipping the preview, not proof of human review. The list-and-confirm UX belongs to the frontend group and must be checked there."

- group: 4
  attempt: 5
  scores: {spec: 82, runtime: 90, code: 80}
  total: 85
  status: PASS
  severity_review: "requesting-code-review (inline, skeptical lens): no CRITICAL or HIGH. No data loss, no cross-family reach, primary endpoints work. Verdict: no BLOCK."
  verified:
    - "4.G1 applied: importDetails loads the period's imported rows once via findByFamilyIdAndExpensePeriod and matches in memory on sourceHash#occurrence. findByFamilyIdAndSourceHashAndOccurrence is not called from ExpenseDetailService (test at ExpenseDetailServiceTest ~line 788 asserts it is never called)."
    - "4.G2 applied: previewRebuildLosses uses findByFamilyIdAndExpensePeriodAndManuallyEditedTrueAndSourceHashIsNotNull, so pure manual rows are excluded from the count and list."
    - "4.G4 applied: ExpenseDetailControllerTest.searchReportsEffectivePageSize sends size=500 and expects data.size == 200. Note the service is mocked, so this proves echo of the effective size, not the clamp itself."
    - "Runtime: mvn -o test -Dtest='ExpenseDetailControllerTest,ExpenseServiceDetailBackedGuardTest,ExpenseDetailServiceTest' -> Tests run: 58, Failures: 0, Errors: 0, BUILD SUCCESS (controller 15, service 39, guard 4)"
  residual_non_blocking:
    - "Test (MEDIUM, 4.G3 not applied): ExpenseServiceDetailBackedGuardTest exercises DetailBackedPeriodGuard directly. No test calls ExpenseService.batchSaveExpenseRecords (or update/delete) on a detail-backed period, so the guard wiring in ExpenseService is untested. The wiring is present in the production code."
    - "Test (MEDIUM): no service-level test for the page-size clamp (Math.min(size, 200) in ExpenseDetailService.search). The controller test mocks the service, so the clamp is unverified."
    - "Code (LOW, 4.G5 not applied): the forceRebuildPeriod javadoc (with @return) sits above the previewRebuildLosses javadoc at ExpenseDetailService ~lines 372-387, leaving an orphaned block. LocalDate import is still present."
    - "Spec (LOW, 4.G6 not applied): contract does not record that acknowledgedManualEditCount is a server-side guard against skipping the preview, not proof of human review. List-and-confirm UX belongs to the frontend group."

- group: 5
  attempt: 1
  scores: {spec: 72, runtime: 90, code: 72}
  total: 79
  status: RETRY
  severity_review: "Inline review (skeptical lens); no subagent dispatched. No CRITICAL or HIGH: no data loss by the code path, money totals verified, import works. Rebuild-before-push window is MEDIUM (CSV intact; plain rerun restores)."
  verified:
    - "Runtime: cd tools/expense-import && python -m pytest -q -> 248 passed, 30 subtests passed (226 existing + 22 new)"
    - "Ordinal: prepare_details enumerates txns in the order given; discover() keeps per-file parse order (sorted file list, extend per file); classify and plan_write preserve order; fold_unknown preserves order. Order is not re-sorted between parse and payload."
    - "Sign: payload amount = -txn.amount (expense positive, refund negative), consistent with models.Classified.counted_amount and write.aggregate_totals netting."
    - "Filter: details_from_classified keeps Action.EXPENSE only; raises on EXPENSE without minor category. Other actions cannot leak."
    - "Real data (2026-10, plan_write gates passed): 62 expense rows, 24 negative, detail sum 11463.97 = counted_amount sum 11463.97, zero (hash, occurrence) collisions. Claim verified."
  findings:
    - "Spec (MEDIUM): occurrence is counted across all files of the period, not per source file. discover() extends one list across files and prepare_details counts hash occurrences globally, so two files sharing source+account in one period would number continuously. Spec says 该来源文件内. No test covers cross-file ordinals."
    - "Spec (MEDIUM): _confirm_rebuild branches on the losses list, not the count. If the server reports manualEditCount > 0 with an empty losses list, it prints 该期间没有手工改动 and then asks for confirmation. Spec: MUST list losses before executing."
    - "Code (MEDIUM): _post calls rebuild_period (server deletes imported detail) before push_details. If the push fails, the period is left with zero imported rows and the aggregate is recomputed to zero until a rerun. CSV is intact, so recovery is a plain rerun, but no message tells the user that."
    - "Code (MEDIUM): --rebuild without --post is silently ignored. main() returns at 'if not args.post' before _post, with no warning."
    - "Test gap (MEDIUM): no tests for push_details / rebuild_preview / rebuild_period request shape, _post, _confirm_rebuild (input() path), or _report_detail_post. test_detail_from_classified.py docstring claims apiclient coverage it does not contain."
    - "Code (LOW, dead code): run.py _report_post is unreferenced except by test_cli.py; reconcile and apply_plan are imported but unused in run.py. The aggregate write path is only reachable from tests. Spec keeps the aggregate endpoint for no-detail periods, but the importer no longer posts to it."
    - "Code (LOW): _confirm_rebuild hardcodes '纯手工笔（人民币、现金）' as an example in the output, not derived from server data."
  fix_tasks:
    - "5.F1 FIX (MEDIUM, code) — --rebuild without --post must fail loudly (error exit) or print a warning; add a test."
    - "5.F2 FIX (MEDIUM, code) — On push_details failure after rebuild_period, print an explicit recovery instruction (rerun without --rebuild) or move the rebuild and push into one server call; add a test that a failed push after rebuild reports recovery."
    - "5.F3 FIX (MEDIUM, spec) — _confirm_rebuild: list losses based on the server manualEditCount, not only the losses array; if count > 0 and losses is empty, say the list could not be loaded and refuse to proceed. Add a test."
    - "5.F4 FIX (MEDIUM, spec) — compute occurrence per (source file, hash), not per period. Thread the source file identity through Txn or the parse result; add a test with two files from one source in one period."
    - "5.F5 FIX (MEDIUM, test) — add tests for push_details / rebuild_preview / rebuild_period request bodies (apiclient with a stub transport), _post exit codes, _confirm_rebuild (patch input), and _report_detail_post output. Correct the test_detail_from_classified docstring if the coverage is not added."
    - "5.F6 FIX (LOW, cleanup) — remove unused reconcile/apply_plan imports from run.py; decide whether run._report_post and its test_cli.py test are deleted or kept with the aggregate path."
    - "5.F7 FIX (LOW) — derive the manual-edit example text from server data or drop the hardcoded example."
- group: 5
  attempt: 2
  scores: n/a (BLOCKED on HIGH, not scored)
  total: n/a
  status: RETRY
  severity_review: "Inline review (skeptical lens); no subagent dispatched. One HIGH: ordinal scope reversed against the contract (D2 says per-file) and the amended spec rationale does not hold. Duplicates money when one account's transactions appear in two exports of the same period."
  verified:
    - "Runtime: cd tools/expense-import && python -m pytest -q -> 257 passed, 30 subtests passed. Attempt-1 F1 (--rebuild without --post), F2 (post-rebuild failure message), F3 (count-based loss check), F5 (tests for _post, _confirm_rebuild, push/rebuild request shape), F6 (unused reconcile/apply_plan imports removed) are present in code and covered by test_detail_api.py."
    - "Repro: prepare_details on one Txn (SAMPLE, 2026-12-16, -5.00) passed as two overlapping exports of one account gives occurrence 1 and 2 when the lists are concatenated per period, and 1 and 1 when numbered per file. Per-period numbering pushes two rows and doubles the derived aggregate."
    - "Rationale check: a date-range split puts all rows of one date in one file, so same-key groups get identical ordinals under either scope. The cited instability does not occur for that case. The only case where the scopes differ is overlap, where per-period is the wrong answer. Per-period ordinals also depend on the sorted file enumeration order in discover(), so adding a file can renumber rows, while per-file numbering does not."
    - "Contract: contracts/group-5.md states 序号 MUST 按文件内出现次序计算 and Code criterion D2 says 在 Python 侧按文件内出现次序计算. The implementation and the amended spec both move away from it. The contract was not amended."
  findings:
    - "Spec/Code (HIGH): occurrence is period-scoped (run.py feeds all discover() transactions to details_from_classified -> prepare_details). Contract requires per-file. Overlapping exports of one account double-count. The spec rewrite to 该期间内 is a convenient rewrite, not a sound one. See repro above."
    - "Code (MEDIUM): rebuild_period sits outside the push try. An OSError or ApiError from the rebuild request (e.g. timeout after the server committed the delete) produces no recovery message. OSError is not caught by the outer except in _post, so it escapes as a traceback."
    - "Code/Spec (MEDIUM): push is upsert-only. A detail row that disappears from the CSVs (for example a rule changed to IGNORE) stays in the table and keeps counting toward the derived aggregate. The push output does not report it. Only --rebuild clears it, and the output never says so."
    - "Code (LOW): _confirm_rebuild prints 没有手工改动 when count is 0 even if losses is non-empty. input() raises an uncaught EOFError on non-interactive stdin."
  fix_tasks:
    - "5.G1 FIX (HIGH, code+spec) — restore per-file occurrence numbering as the contract requires (D2). Revert the 该期间内 rewrite in specs/expense-import/spec.md, or amend the contract first and re-run review. Add a test: the same transaction in two files of one source and one period yields a single row. Keep 5.F4 in tasks.md unticked until this lands."
    - "5.G2 FIX (MEDIUM, code) — wrap the rebuild_period call so a failure after the request is sent emits the same recovery guidance as a push failure, and catch OSError there. Add a test."
    - "5.G3 FIX (MEDIUM, code/spec) — report detail rows present remotely but absent from this push, and say that only --rebuild removes them. Or specify the deletion semantics explicitly. Add a test."
    - "5.G4 FIX (LOW, code) — _confirm_rebuild: branch on losses being non-empty as well as count. Handle EOFError from input() as a cancel."
- group: 5 / attempt: 3 / scores: Spec 80, Runtime 95, Code 82 / total: 86 / status: PASS
  severity_review: "Skeptical external review (inline, no subagent). No CRITICAL or HIGH. The stale-removal path was checked hardest; it is not data loss in any way a re-run cannot repair."
  verified:
    - "Runtime: cd tools/expense-import && python -m pytest -q -> 260 passed, 30 subtests passed (226 existing + 34 new)."
    - "Runtime: backend targeted mvn -o test (ExpenseDetailServiceTest, ExpenseDetailControllerTest) -> surefire reports: ServiceTest 41/41, ControllerTest 15/15, 0 failures, 0 errors. Full suite not run; its 18 pre-existing failures excluded per brief."
    - "Per-file ordinal (D2) restored: detail.py keys the counter on (source_file, source_hash); discover.py stamps source_file; spec text reads 单个文件. Three tests assert [1,1] across two files, [1,2] within one file, and the restart per file."
    - "Controller/DTO constructor order matches: DTO is (inserted, updated, removed, skipped, skippedRows); controller passes the same order; ImportDetailResult record is (inserted, updated, skipped, removed, skippedRows) and the controller reads by name. The earlier skipped-vs-removed mismatch is fixed."
    - "Stale removal scope: query is findByFamilyIdAndExpensePeriod (family and period scoped). Null-hash rows are excluded from existingByIdentity, so manual rows can never be stale. manuallyEdited rows are filtered out. Manual create forces sourceHash=null; the batch DTO requires non-blank sourceHash, so no imported row can lack a hash. Deletion runs inside the same @Transactional as the upsert and recalc."
  stale_removal_answers:
    - "Other family's data: cannot be touched. Query and identity map are family-scoped."
    - "Manual or manually-edited rows: cannot be deleted. Filters are present in code and covered by importKeepsManualAndEditedRowsThatAreNotInTheCsv."
    - "Only rows with a source hash: yes, by the existingByIdentity filter."
    - "Half-sent batch: transport truncation cannot half-apply. The body must parse and the whole call is one transaction, so a cut-off request fails and rolls back. A semantically partial batch IS authoritative: every imported non-edited row absent from the request is deleted. So a client that sends a subset WOULD delete the unsent half. Reachable paths: (a) --allow-missing-sources, which lets plan_write proceed without a source's CSV and deletes that source's imported rows for the month; (b) a CSV that parses but is truncated, which no gate detects (parser behaviour not verified). Both self-heal on the next full run, and manual edits survive."
    - "Empty batch: the DTO rejects details with @Size(min=1), so an empty push cannot wipe a period."
    - "Protection: EXPENSE_DETAIL is deletable-when-protected, so the stale path does not bypass protection. It is untraced (no DeleteTrace, log.info only)."
  findings:
    - "Code/Spec (MEDIUM): --allow-missing-sources now deletes the missing source's imported rows for the month. The waiver text says only '总额偏小' and the disclosure prints after the deletion. Fix: name the deletion in the gate message and the waiver output, before any write."
    - "Spec (MEDIUM): rebuild requires 'more than one confirmation'. The code has one human confirmation (retype period). The server count echo is supplied by the client from the preview and is not a user confirmation. The scenario also asks for an explicit count of the pure-manual rows outside the rebuild; the code gives a generic sentence with no count."
    - "Code (LOW): _confirm_rebuild branches only on count. count=0 with non-empty losses prints 没有手工改动 and the losses are not shown. Not reachable from the real server (it reports count=len(losses)); the server also rejects a count mismatch, so no data risk."
    - "Code (LOW): stale deletion is untraced (no DeleteTrace). Spec migration text names the DataProtection policy for derived rows, and the code uses EXPENSE_DETAIL instead. Behaviour is allowed, provenance is thinner than the protected-delete path."
    - "Test (LOW): stale removal is verified with mocks only; no DB-backed test covers the deleteAll-then-recalc sequence. No test covers --rebuild without --post (F1). Rebuild-path request bodies (F5) are only partly covered."
    - "Out of group scope (pre-existing, not in the staged diff): recalculateAggregate zeroes non-derived legacy aggregate rows in detail-backed periods and sets derived=true. This overwrites hand-entered EXPENSE_RECORD amounts, which the spec says must not be deleted. Track separately."
  fix_tasks:
    - "5.F1 residue (LOW) — add a test that main() with --rebuild and no --post returns 1 and makes no client call."
    - "5.F3 residue (MEDIUM) — refuse, not warn, when the server count is > 0 but the loss list is incomplete."
    - "5.F5 residue (LOW) — stub-transport tests for push_details, rebuild_preview and rebuild_period request bodies; test the removed count line in _report_detail_post."
    - "5.F6 residue (LOW) — _report_post is dead in run.py and kept only by test_cli.py; record the decision or delete it."
    - "5.G4 residue (LOW) — branch on losses being non-empty as well as count."
    - "5.H2 FIX (MEDIUM, spec) — name the stale deletion in the --allow-missing-sources gate and waiver messages before writing; or require explicit confirmation for it."
    - "5.H3 FIX (MEDIUM, spec) — rebuild: require a second user confirmation, and state the pure-manual row count in the output."
    - "5.H4 (out of scope, track separately) — recalculateAggregate zeroes hand-entered EXPENSE_RECORD rows in detail-backed periods; conflicts with the spec's no-delete rule for manual aggregates."
- group: 6 / attempt: 1 / status: BLOCK (not scored) / reviewer: external skeptical evaluator, inline review of staged group 6 diff
  severity_review: "Blocked on one CRITICAL/HIGH: money converted at 1:1 without any signal when a rate is missing. ExchangeRateService.getExchangeRate returns BigDecimal.ONE when no rate row exists (service/ExchangeRateService.java, no-rate branch), so the null check in ExpenseAnalysisService.toUsd is dead code. The contract and the brief require a loud failure."
  verified:
    - "Runtime: cd backend && mvn -o test -Dtest='ExpenseMonthlySeriesTest,ExpenseMonthlySeriesControllerTest' -> 15 run, 0 failures, 0 errors, BUILD SUCCESS (ExpenseMonthlySeriesTest 12, ExpenseMonthlySeriesControllerTest 3)."
    - "All: sums per record with toUsd, no equality filter; reported currency is USD. Verified by test allConvertsAndSumsRatherThanFiltering (100 + 700*0.1495 = 204.65)."
    - "Conversion goes through ExchangeRateService; ExchangeRateRepository is not referenced in the group 6 code."
    - "Series arrays are built from periods, so every series has periods.size() entries; missing months are 0; empty range returns zero series."
    - "Average divides by periods.size(); test averageDividesByRangeLengthNotTwelve covers 300/3."
    - "TOTAL is a raw sum (predicate r -> true) over findByFamilyIdAndPeriodRange; the service never reads annualExpenseSummaryRepository in the new code."
    - "Unknown series key (nonsense:1) throws IllegalArgumentException, covered by test."
    - "One repository query per request, independent of series count and month count."
  findings:
    - "Code (CRITICAL/HIGH, money): missing exchange rate silently becomes 1:1. Contract/brief require a loud failure. The IllegalStateException in toUsd can never fire. No test covers a missing rate. Fix: give ExchangeRateService (or a new method) a way to report 'no rate', and throw from toUsd. Add a test where the rate lookup reports nothing and expect an exception."
    - "Code (MEDIUM): performance. toUsd calls ExchangeRateService.getExchangeRate per non-USD record, and that method has no cache, so each record costs a DB query (findLatestRateByCurrencyAndDate). Query count scales with records, not with distinct currency-months. Memoise per (currency, YearMonth) inside the request."
    - "Spec (MEDIUM): major:<id> / minor:<id> with a well-formed but nonexistent id returns an all-zero line. The spec forbids silent all-zero lines for unrecognised keys. Validate the id against the category repositories and reject."
    - "Code (LOW): java.util.function.Predicate is imported but unused. SeriesSpec uses the fully qualified name instead. Clean up."
    - "Test (LOW): no assertion that TOTAL leaves annualExpenseSummaryRepository untouched (verifyNoInteractions). No test for a record with null currency under All."
  fix_tasks:
    - "6.F1 FIX (CRITICAL/HIGH, money) - missing rate must fail loudly, not become 1:1. See findings above. Add a test."
    - "6.F2 FIX (MEDIUM, code) - memoise exchange-rate lookups per (currency, month) within one request so DB reads scale with distinct currency-months. Add a test that counts calls to getExchangeRate for repeated records."
    - "6.F3 FIX (MEDIUM, spec) - reject unknown major/minor ids with a clear message instead of returning an all-zero line. Add a test."
    - "6.F4 FIX (LOW) - remove unused Predicate import; use the imported type in SeriesSpec. Add verifyNoInteractions(annualExpenseSummaryRepository) to the TOTAL test."
- group: 6 / attempt: 2 / status: PASS (81) / scores: Spec 80, Runtime 82, Code 82 / reviewer: external skeptical evaluator, inline review of staged group 6 diff (superpowers:requesting-code-review not invoked as a separate skill; review done directly against the checklist)
  severity_review: "No CRITICAL or HIGH. Attempt 1 money defect is fixed: findRate returns empty on no row, ExpenseAnalysisService.toUsd and ExpenseDetailService.toUsd both throw on empty. getExchangeRate keeps its 1.0 fallback and its behaviour is unchanged (delegates to findRate with orElse(ONE))."
  verified:
    - "Runtime: cd backend && mvn -o test -Dtest='ExpenseMonthlySeriesTest,ExpenseMonthlySeriesControllerTest,ExchangeRateServiceTest,ExpenseDetailServiceTest' -> 65 run, 0 failures, 0 errors, BUILD SUCCESS (ExpenseMonthlySeriesTest 15, ExpenseMonthlySeriesControllerTest 3, ExchangeRateServiceTest 4, ExpenseDetailServiceTest 43)."
    - "ExchangeRateServiceTest is real: @InjectMocks ExchangeRateService with only the repository mocked, so findRate and getExchangeRate run their production bodies. A mutation returning 1.0 from findRate on empty fails findRateReturnsEmptyWhenThereIsNoRate."
    - "getExchangeRate behaviour is preserved for existing callers: USD/null -> 1.0, found -> rate, missing -> 1.0. Other callers (AnalysisService, IncomeService, AssetService, LiabilityService, RunwayService, GoogleSheetsExportService, InvestmentAnalysisService, ExchangeRateController) are untouched and still use the lenient method, which is correct for display paths but was not audited per call site."
    - "Remaining getExchangeRate calls in the group 1-6 new code: none. ExpenseAnalysisService and ExpenseDetailService use findRate only. The only mention is a comment. ExchangeRateRepository is not referenced in new code (the field in ExpenseAnalysisService predates this change and is unused)."
    - "Memoisation key is currency + '@' + expensePeriod, and the rate date is derived from that period (YearMonth.atEndOfMonth). The cache is a local map inside one getMonthlySeries call. It cannot leak across requests, months or currencies. A failed lookup throws and caches nothing."
    - "Series keys: TOTAL is a raw sum over findByFamilyIdAndPeriodRange. Reversed range throws IllegalArgumentException, which GlobalExceptionHandler maps to 400 through its RuntimeException handler. Missing months are zero. Average divides by periods.size()."
  findings:
    - "Spec (MEDIUM): spec.md (Requirement 多序列 / 币种处理) says the conversion SHALL go through ExchangeRateService.getExchangeRate(currency, date). The code uses findRate, and contract D6 says one call per record while 6.F2 asks for per-(currency, month) memoisation. The deviation is correct for money safety but the spec and contract text were not amended, so they now describe code that does not exist. Fix: amend the spec wording to findRate and per-currency-month memoisation."
    - "Test (MEDIUM): the memo test only covers one month. Nothing asserts that the same currency in two months gets two lookups with different rates. Dropping the period from the cache key would pass every test. Add a two-month CNY test with different rates."
    - "Test (LOW, 6.F3 incomplete): unknown major:<id> is implemented but untested. Only minor:999 has a rejection test. Add a majorCategoryRepository.existsById(999L) -> false test."
    - "Test (LOW, 6.F4 incomplete): verifyNoInteractions(annualExpenseSummaryRepository) is absent from the TOTAL test. The Predicate import is removed, but SeriesSpec now uses the fully qualified java.util.function.Predicate instead of the import, which is acceptable but not the requested change."
    - "Test (LOW): no HTTP-level test that a reversed range returns 400. The service throws, and the mapping is by the RuntimeException handler. Contract runtime names 起止颠倒 400, and only the service-level throw is asserted."
    - "Code (LOW): ExchangeRateService now imports java.util.Optional twice (one new, one pre-existing). Legal Java, but dirty. Redundant same-package imports in ExpenseMonthlySeriesTest (com.finance.app.service.expense.MonthlySeriesRequest / MonthlySeriesResult)."
    - "Code (LOW, money, not reachable from DB): findRate(null, date) returns Optional.of(ONE), so a null currency converts 1:1 in All mode. ExpenseRecord.currency is nullable=false with default USD, so the path is unreachable from persisted data. Add a null-currency guard in toUsd or findRate for defence in depth."
    - "Code (LOW): a missing rate is an IllegalStateException, which GlobalExceptionHandler maps to HTTP 400 (client error) instead of 500. Loud, but the status is misleading for a server-side data gap."
    - "Code (LOW): the `series` parameter may be blank or only commas, which yields zero series with no error. Acceptable under the spec's empty-range rule, but not tested."
  fix_tasks:
    - "6.G1 residue (MEDIUM, spec) — amend spec.md 币种处理 wording: conversion via findRate (fails on missing rate), memoised per (currency, month) within one request. Align contract D6."
    - "6.G2 residue (MEDIUM, test) — add a two-month same-currency test with different rates to prove the memo key includes the period."
    - "6.G3 residue (LOW) — add major:<nonexistent> rejection test; add verifyNoInteractions(annualExpenseSummaryRepository) in TOTAL test; use the imported Predicate type or leave FQN with a note."
    - "6.G4 residue (LOW) — remove duplicate java.util.Optional import in ExchangeRateService; remove redundant same-package imports in ExpenseMonthlySeriesTest; decide whether a missing rate should map to 500."

- group: 7 / attempt: 1 / status: BLOCK (no score) / reviewer: external skeptical evaluator, inline review of staged group 7 diff (superpowers:requesting-code-review applied directly against the checklist)
  severity_review: "HIGH findings present, so BLOCK per step 1. Scoring withheld."
  verified:
    - "Runtime: cd frontend && npm test -> 5 files, 57 passed, 0 failed. ExpenseDetail.test.js 18 tests. 39 baseline + 18 new = 57, no regression."
    - "Conventions clean: no <style>, no style=, no console.log, no familyAPI.getAll, no response.data.data / response.data.success. <script setup> Composition API. bg-primary resolves to hsl(var(--primary)) = 142 76% 36% (src/style.css). formatCurrency is a local copy per page (project has no shared helper), sign preserved."
    - "Rebuild gate is in the handler: confirmRebuild returns when rebuild.typed !== filters.period. Test '回显不符时即便触发点击也不得发起重建' fails if that guard is removed (rebuild is called with confirmedPeriod 2026-10), so the gate is covered."
    - "Refund sign survives formatting: formatCurrency keeps '-'. The row-amount test regex /-|−/ is loose but the path is real."
    - "Visual diff (7.5) was ticked [x] without the rendered comparison the contract asks for. The token/string script does not cover layout or the drift listed below, so it is not an adequate substitute for this contract."
  findings:
    - "Code (HIGH, runtime, latent): ExpenseDetail.vue imports expenseAPI from ../../api/expense, but expense.js exports only expenseCategoryAPI, expenseRecordAPI, expenseAnalysisAPI, expenseDetailAPI. onMounted calls expenseAPI.getCategories(), which would be undefined, so load() never runs and the page renders empty. The page is not routed yet and vite build passes, so this is latent. The test passes only because vi.mock supplies expenseAPI. Correct call: expenseCategoryAPI.getAll()."
    - "Money (HIGH): '本页合计' sums r.amount across mixed currencies and formats the total as USD. A CNY 2000 row counts as $2000. The mock shows 合计（折算 USD）."
    - "Spec (HIGH): when status is NEVER_IMPORTED the 笔数 tile shows 0 and 本页合计 shows $0.00. The badge and hint are correct, but the stats still present 0 transactions and zero spend, which the spec forbids. The test only checks the badge text."
    - "CLAUDE.md C13 (HIGH): rebuild loss rows render raw {{ loss.amount }} instead of formatCurrency(loss.amount, loss.currency)."
    - "Code (MEDIUM): removeRow deletes with no confirmation. saveEdit and removeRow have no try/catch. load() catch sets details to [] with no message, which silently swallows errors."
    - "Visual diff (MEDIUM): against the mock, the rebuild copy says 删除 where the mock says 丢弃. The mock's '2 笔纯手工笔不在重建范围内，重建后仍在（A5）' and '第 1 / 2 步确认' are absent. The non-USD amount lacks the mock's '≈ $299.00' (D4). Mobile lacks the collapsed '筛选 · 6 项' filter. Nothing was rendered to check layout."
    - "Code (LOW): if the familyId or preview fetch fails, rebuild sends acknowledgedManualEditCount 0 with no client-side check that the preview loaded. The server must enforce this; the client should not default it."
    - "Code (LOW): default period uses toISOString (UTC), so it can show the wrong month near a month boundary in non-UTC zones."
  fix_tasks:
    - "7.F1 FIX (HIGH, runtime) - replace expenseAPI.getCategories() with expenseCategoryAPI.getAll() in ExpenseDetail.vue, and remove the expenseAPI import. Add a test that does not mock the category module, or asserts the real export names of api/expense.js."
    - "7.F2 FIX (HIGH, money) - 本页合计 must not sum mixed currencies under $. Sum only when a single currency is selected, or show per-currency totals. Add a test with a CNY row."
    - "7.F3 FIX (HIGH, spec) - in NEVER_IMPORTED state, hide 笔数 and 合计 tiles or show 无明细 in their place. Add a test that asserts no 0 笔 text."
    - "7.F4 FIX (HIGH, C13) - rebuild loss amounts through formatCurrency(loss.amount, loss.currency)."
    - "7.F5 FIX (MEDIUM) - add a confirm step before removeRow. Add try/catch with a visible error to saveEdit, removeRow and load. Stop swallowing errors silently."
    - "7.F6 FIX (MEDIUM, visual diff) - run the dev stack, or a fixture route, and compare #detail-desktop and #detail-mobile. Fix the drift listed in the findings (删除/丢弃 copy, A5 line, 第 1/2 步, ≈ USD on CNY rows, mobile collapsed filter). Do not tick 7.5 until the rendered check is done."

- group: 7 / attempt: 2 / status: BLOCK (no score) -> RETRY / reviewer: external skeptical evaluator, inline review of staged group 7 diff against contracts/group-7.md and specs/expense-detail/spec.md
  verified:
    - "Runtime: cd frontend && npm test -> 6 files, 62 passed, 0 failed. Baseline 39 + 5 contract + 18 ExpenseDetail = 62. No regression."
    - "HIGH 1 (expenseAPI) fixed: no expenseAPI import left in ExpenseDetail.vue; it calls expenseCategoryAPI.getAll(). Mutation check: renamed the expenseCategoryAPI export in expense.js, ran the contract test, restored (byte-identical, no unstaged diff). Result: 2 tests fail (the export-name list and the getAll check), not 3 as the implementer reported. The contract test asserts a hardcoded export list; it does not read the SFC's imports. A reintroduced expenseAPI import is caught only indirectly (component test mock lacks that name; not run)."
    - "HIGH 2 (本页合计) fixed: pageTotals is keyed by currency, one figure per currency. No cross-currency addition on this page (see answer below). No test covers it."
    - "HIGH 3 (NEVER_IMPORTED stats) fixed: stats row is v-if'd off for NEVER_IMPORTED. No test covers it."
    - "HIGH 4 (rebuild loss amounts) fixed: formatCurrency(loss.amount, loss.currency || 'USD'). No test covers it."
    - "Conventions: no <style>, no style=, no console.log, Composition API, familyAPI.getDefault, response.success. bg-primary maps to the project token."
  findings:
    - "HIGH (error handling, carried over from 7.F5): load() catch sets details = [] with no message. A failed search renders 该筛选条件下没有明细 with 笔数 0, which is the false-zero class HIGH 3 was about. 7.F5 explicitly required a visible error for load(); not done."
    - "HIGH (destructive op fails silently): confirmRebuild awaits expenseDetailAPI.rebuild with no try/catch. A server rejection (for example the manual-edit count changed between preview and confirm, another tab, or the 400 on confirmation mismatch) is an unhandled rejection; the dialog stays open with no message. Realistic on a multi-tab finance page."
    - "HIGH (false money label): currency option 'All（折算为USD）' is wrong. The page never converts. Backend search with no currency filter returns mixed-currency rows unconverted (controller only filters, no FX), and the page shows native amounts with per-currency totals. Same defect class as the rejected HIGH 2."
    - "MEDIUM: openRebuild has no try/catch; onMounted familyAPI.getDefault is unguarded."
    - "MEDIUM: contract test does not check the SFC's imports, see HIGH 1 above."
    - "MEDIUM (test gap): no test for HIGH 2, HIGH 3, HIGH 4, delete-dialog wording (recoverable vs manual), saveEdit or delete error surfacing, or load error surfacing."
    - "Still open from attempt 1: 丢弃 vs 删除 copy, 第 1/2 步 text, ≈ USD equivalent on CNY rows (mock D4), mobile collapsed filter (mock)."
    - "7.5 VISUAL DIFF is ticked [x] with no rendered comparison done."
  visual_diff_decision: "DEFECT OF THE WORK, not an environment limit. Chosen. ExpenseDetail.vue imports no router and no auth store; it mounts without a login. The login guard only affects the routed app. A harness can mount the component directly with stubbed api/expense and api/family modules, with no credentials (see 7.G1)."
  answer_currency_addition: "No. On this page the client only sums within one currency (pageTotals). Stats count rows; edited and manual tiles count rows; rebuild losses are listed, not summed. The only remaining currency defect is the 'All（折算为USD）' label."
  scoring: "Withheld: HIGH findings present, so BLOCK per step 1. The visual-diff deduction would apply to Code/Spec once the blockers are cleared."
  fix_tasks:
    - "7.G1 FIX (HIGH, error handling) — load(): show a visible error and do not render a false empty state. confirmRebuild and openRebuild: try/catch with an in-dialog error; keep the dialog open on failure. Guard onMounted getDefault. Add tests for each error path."
    - "7.G1 FIX (HIGH, money label) — change the 'All' option label to a truthful one (for example 'All（分币种显示）'). Rows show native currency, totals are per currency."
    - "7.G1 FIX (MEDIUM, tests) — add tests for per-currency totals (CNY 2000 + USD 100 shows two figures), NEVER_IMPORTED hides stats, loss rows use formatCurrency, delete dialog wording, and error surfacing for saveEdit, delete, load and rebuild. Make the contract test read the SFC's import names, or state in its comment that it does not."
    - "7.G1 FIX (visual diff, MEDIUM) — do the rendered check without credentials: a Vite harness outside the routed app mounts ExpenseDetail.vue with stubbed api modules and the project's Tailwind config, then compare against #detail-desktop and #detail-mobile at 1280 and 375 widths. Fix the copy drift listed above. Untick 7.5 until this is done."
  STATUS: RETRY

- group: 7 / attempt: 3 / status: BLOCK (no score) -> RETRY / reviewer: external skeptical evaluator, inline review of staged group 7 diff against contracts/group-7.md and specs/expense-detail/spec.md
  verified:
    - "Runtime: cd frontend && npm test -> 6 files, 62 passed, 0 failed. Baseline 39 + 5 contract + 18 ExpenseDetail = 62. No regression."
    - "Attempt 2 HIGH load() false zero: fixed. loadError state, distinct panel with 重试, empty-state text only when the load succeeded. No test covers it."
    - "Attempt 2 HIGH confirmRebuild with no catch: the confirm path is fixed (try/catch, message says the rebuild was NOT executed, preview refreshed). No test covers it. The preview path is NOT fixed, see finding 1."
    - "Attempt 2 HIGH 'All（折算为USD）': label is now 全部币种（各自原币种显示）, template line 38. No conversion is claimed anywhere. Fixed."
    - "Visual diff: frontend/harness plus vite.harness.config.js mounts the real ExpenseDetail.vue with api/expense and api/family aliased to stubs. No router, no login. This is a legitimate route to the VISUAL DIFF requirement. I did not render it myself. Mobile layout judged from code: below md a card list replaces the table, filters collapse behind a 筛选 · 6 项 toggle, which matches the structure of mock #detail-mobile."
    - "Conventions: no <style>, no style= attributes, primary token resolves to hsl(142 76% 36%) in style.css, familyAPI.getDefault, response.success, formatCurrency(value, currency) used on all amounts."
  findings:
    - "HIGH (destructive dialog states a false zero): openRebuild() has no try/catch. If getRebuildPreview rejects (5xx, network), manualEditCount keeps its prior value (0 on first open), so the dialog renders 该期间没有手工改动，重建不会丢失任何人工判断。 with no error shown and an unhandled rejection. The user is told nothing will be lost when the system does not know. Same false-zero class as attempt-2 HIGH 1, now on the rebuild path. The server count check on confirm limits actual data loss, but the dialog itself lies."
    - "HIGH (stale loss list for a different period): the rebuild dialog stays open when filters.period changes (no watcher on the period, the input is not disabled). confirmRebuild then posts expensePeriod = the current period with acknowledgedManualEditCount from the previous period's preview. If the two counts coincide, the server accepts a rebuild whose loss list the user never saw."
    - "MEDIUM: refresh and filter changes do not reset page. Only clearFilters resets it. A shrunk result set on page 2+ shows 该筛选条件下没有明细 next to a range line such as 第 51–50 instead of loading page 1."
    - "MEDIUM: load() has no else branch for success:false. A response that resolves with success:false (not an HTTP error, which the interceptor rejects) keeps the previous period's rows and stats. Low likelihood, since the interceptor rejects HTTP errors."
    - "MEDIUM (tests): no test for any attempt-2 HIGH fix (load error, rebuild failure, currency label) and none for the openRebuild failure above."
    - "LOW: filter-toggle label 筛选 · 6 项 is a hardcoded literal copied from the mock. The collapsed row holds 5 inputs and a clear button."
    - "LOW: the currency label deliberately deviates from mock #detail-desktop, which still reads 折算为USD. The mock is now stale and should be updated or the deviation noted."
  visual_diff_decision: "Harness accepted as a legitimate way to satisfy the VISUAL DIFF requirement. It renders the real component with stubbed data and no auth. Fixture rows mirror the mock rows, so the comparison is mock-to-render. Open for the user: frontend/harness is staged into the repo. Decide whether it ships."
  scoring: "Withheld: a HIGH finding is present, so BLOCK per step 1. The defect is a false zero in a destructive confirmation, the same class that blocked attempt 2. The server count gate prevents silent loss, but not the misleading claim. The fix is small (try/catch, a period watcher, one test each), so the retry is cheap."
  fix_tasks:
    - "7.H1 FIX (HIGH) — openRebuild: try/catch. On failure show an in-dialog message that the loss list could not be loaded and the rebuild cannot be confirmed. Do not render the 没有手工改动 sentence. Disable confirm until the preview has loaded. Watch filters.period: close the dialog or re-preview when it changes. Add tests for preview failure and for period change while open."
    - "7.H2 FIX (MEDIUM) — reset page to 0 on refresh and on filter change. Add an else branch for success:false in load(). Add tests for the attempt-2 error paths (load error, rebuild failure, currency label)."
  STATUS: RETRY

- group: 7 / attempt: 4 / status: PASS (no CRITICAL/HIGH; total 77) / reviewer: external skeptical evaluator, inline review of staged group 7 diff against contracts/group-7.md and specs/expense-detail/spec.md
  verified:
    - "Runtime: cd frontend && npm test -> 6 files, 70 passed, 0 failed. Baseline 39 + 5 contract + 26 ExpenseDetail = 70. Meets the expected 70."
    - "Attempt 3 HIGH openRebuild false zero: fixed. openRebuild has try/catch and sets previewLoaded. The 没有手工改动 sentence renders only under v-else-if previewLoaded (template line ~465). A failed preview shows rebuild-error and confirmRebuild refuses when previewLoaded is false. Tests: 预览失败时不得宣称, 预览失败后不得让用户确认."
    - "Attempt 3 HIGH period change: fixed for the open dialog. The watcher on filters.period closes the dialog and clears losses, previewLoaded and manualEditCount. Test: 改了期间之后旧的损失清单必须失效."
    - "Attempt 2 items: load() shows loadError with 重试 and no false empty state; confirmRebuild try/catch states 重建未执行; currency option is now 全部币种（各自原币种显示）; per-currency totals via pageTotals; NEVER_IMPORTED hides stats; loss rows and edit rows use formatCurrency with sign; delete wording distinguishes CSV vs manual."
    - "Conventions: no <style> block and no style= attributes in ExpenseDetail.vue; response.success used; familyAPI.getDefault used; Composition API with script setup; primary token used."
  findings (all MEDIUM or below, scored not gated, per the process note):
    - "MEDIUM (unhandled promise, false zero, borderline): onMounted awaits familyAPI.getDefault() with no try/catch. On rejection, load() never runs, loadError stays empty, and the page shows 该筛选条件下没有明细 with 有明细 · 当前 0 笔. This is the false-zero class, but it is an unhandled promise, so it is scored here per the process note. It is the strongest candidate for the next round."
    - "MEDIUM (H2 carryover, not done): the 查询 button (@click=load, line ~46) and filter changes do not reset page to 0. Narrowing filters while on page 3 shows 该筛选条件下没有明细 next to 笔数 N > 0. load() still has no success:false branch. 7.H2 stays open."
    - "MEDIUM (stale state after period change): the watcher resets losses and page but does not reload. The table, period badge and periodStatus still show the previous period until 查询 is pressed. 强制重建 is gated on the previous period's periodStatus, so it can appear for a period that was never imported. Backend forceRebuildPeriod returns 0 early when there are no imported rows, so this is a misleading no-op, not data loss."
    - "MEDIUM (narrow race, borderline): openRebuild does not check the period on response. If the user changes period and reopens while the first preview is in flight, and the old response arrives last, the dialog can show the old period's loss list while confirm targets the new period. The server count gate only catches it when the counts differ. Fix: compare the period captured at call time before writing state."
    - "MEDIUM (claim not true): the implementer says the mock label was corrected in both copies. It was not. docs/superpowers/specs/mocks/2026-11-29-expense-detail-and-monthly-trend-mocks.html:487 and openspec/changes/expense-detail-and-monthly-trend/mocks.html:487 still read All（折算为USD）. The component is correct; the mock is stale. 7.G1 stays open for this."
    - "MEDIUM (code size): ExpenseDetail.vue is 822 lines, over the 800-line cap in coding-style.md. Split the rebuild dialog and pagination into child components."
    - "LOW: formatCurrency is a local copy with a '$' fallback for any code other than CNY. Only USD and CNY are offered, so this is latent. Rebuild-error text renders twice (testid rebuild-error at two places). No loading indicator in the rebuild dialog while the preview is in flight."
    - "Visual diff (7.F6): not re-verified in this round. The harness is staged under frontend/harness. Left open."
  scoring: "Spec 78 (stale period state, false zero on family failure, mock claim wrong). Runtime 80 (70/70; no tests for page reset, family failure, or the race). Code 70 (822 lines, unguarded onMounted, duplicated formatCurrency, mock drift). Total = 78*0.4 + 80*0.4 + 70*0.2 = 77.2. Threshold 70: PASS. Borderline call: the onMounted false zero and the in-flight race would each be BLOCK-worthy if the process note did not exempt unhandled promises and missing tests. They were scored, not gated."
  tasks_ticked: "7.E, 7.F1-7.F5, 7.H1. Left open: 7.F6 (visual diff not re-verified), 7.G1 (mock label still wrong), 7.H2 (page reset and success:false not done)."
  STATUS: PASS

- group: 8 / attempt: 1 / status: BLOCK (HIGH present; scoring withheld per step 1) / reviewer: external skeptical evaluator, inline review of staged group 8 diff against contracts/group-8.md and specs/expense-analysis/spec.md
  verified:
    - "Runtime: cd frontend && npm test -> 7 files, 90 passed, 0 failed. Baseline 39 + 5 contract + 30 ExpenseDetail + 16 ExpenseMonthlyTrend = 90. Meets the expected 90."
    - "Legend toggle does not refetch: toggleVisible only rewrites hidden and calls renderChart. Verified in code, and by the test 切换某条线的显隐不得重新请求."
    - "Stats are server-supplied: total, average, peakPeriod and peakAmount are rendered as-is. No client-side sum, average or max. Only Number() conversion for chart data."
    - "Currency: default All. formatCurrency reads result.currency from the server, so All shows $. Matches the contract."
    - "Note 月总支出 = expense_records 裸合计, 不含调整 is present in total-basis-note."
    - "renderChart destroys the previous Chart instance before creating a new one. It runs after nextTick, so the canvas exists."
    - "No console.log, no <style> block, no scoped CSS. Composition API with script setup."
  findings:
    - "HIGH (contract main point violated): the 显示曲线 checkboxes call toggleSelection, which rewrites selectedKeys. The watch on [mode, year, currency, selectedKeys] then calls load(), so ticking or unticking a line refetches. This is the exact behaviour the contract forbids. The test for it exercises only the legend button, so it passes while the checkbox path refetches. Fix: keep visibility client-side only, by reading hidden from the checkboxes and fetching all series once (or removing the watch on selectedKeys for visibility)."
    - "HIGH (false zero): onMounted only sets familyId when familyRes.success is true. If the call resolves with success:false, no error is set, load() returns early on the missing familyId, and the page shows 这个区间没有任何支出记录. This is the unknown-rendered-as-zero class. The tests cover only a thrown rejection, not success:false."
    - "HIGH (chart leak): there is no onUnmounted and no chart.destroy() on unmount. Each remount of the route leaves a Chart instance attached to a detached canvas. The contract requires destroy() on redraw, and this is the progressive-slowdown class."
    - "HIGH (project guardrail): inline style via :style=\"{ backgroundColor: colorFor(s.key) }\" in the legend and stats swatches. CLAUDE.md says NEVER use inline styles. Use a colour-to-class map or Tailwind arbitrary values."
    - "MEDIUM: selectNone sets selectedKeys to [], and load() returns early without clearing result. The chart and table keep showing the old series while no checkbox is ticked."
    - "MEDIUM: no request sequencing. Rapid currency or year changes can resolve out of order, and the last response to arrive overwrites result."
    - "MEDIUM: a failed expenseCategoryAPI.getAll sets categories to [] with no message. The 显示曲线 list silently lacks the 大类 entries."
    - "MEDIUM: formatCurrency coerces missing values with Number(amount || 0). A missing total renders $0.00, and a missing peakPeriod renders the literal undefined. Missing server fields must show as unknown, not zero."
    - "MEDIUM: switching mode to 自由起止 triggers the watch, so load() immediately shows 请选择起止月份 before the user has picked any month."
    - "MEDIUM: renderChart returns early when the canvas is absent, leaving the old Chart instance alive on a detached canvas (relevant when a load error or loading state replaces the canvas)."
    - "MEDIUM (UX): two overlapping controls, 显示曲线 checkboxes (refetch) and legend clicks (hide, no refetch). Users will expect both to behave alike."
    - "LOW: duplicated comment line in ExpenseMonthlyTrend.test.js (the Chart.js mock comment appears twice)."
  scoring: "Withheld: HIGH findings present, so BLOCK per step 1. Spec, Runtime and Code are not scored this round."
  fix_tasks:
    - "8.F1 FIX (HIGH) — separate visibility from selection. Ticking or unticking a 显示曲线 checkbox MUST NOT call load(). Add a test that clicks a checkbox and asserts getMonthlySeries is not called. Remove the refetch from the selectedKeys watch for visibility changes. Add an onUnmounted hook that destroys the Chart instance. Add tests for an unmount destroy and for family success:false showing a load error, not an empty state. Replace the inline-style swatches with a class map."
    - "8.F2 FIX (MEDIUM) — selectNone clears result or shows an explicit 请至少选择一条曲线 state. Sequence requests so only the latest response is applied. Surface category load failures. Missing server fields render as 数据缺失, not 0. Do not trigger load on mode switch until both dates are set. Destroy the chart when the canvas is replaced."
  STATUS: RETRY

- group: 8 / attempt: 2 / status: RETRY (total 68 < 70; no CRITICAL/HIGH, scored rather than gated) / reviewer: external skeptical evaluator, inline review of staged group 8 diff against contracts/group-8.md and specs/expense-analysis/spec.md
  verified:
    - "Runtime: cd frontend && npm test -> 7 files, 95 passed, 0 failed. Matches the expected 95."
    - "Refetch path check: the only watch is watch([mode, year, currency]). Checkbox (@change), legend button, 全选 and 清空 all call toggleVisible / selectAll / selectNone, which only rewrite hidden and call renderChart. No path from these controls reaches load(). Central contract requirement is met."
    - "HIGH 1 resolved: checkbox test (勾选框切换显隐同样不得重新请求) exercises the checkbox path. First request asks for all series (首次请求就把所有可画的线都要回来)."
    - "HIGH 2 resolved: getDefault success:false sets loadError and returns; covered by 家庭接口返回 success:false 时也算失败."
    - "HIGH 4 resolved: no style= attribute anywhere in ExpenseMonthlyTrend.vue; swatches use SERIES_SWATCH / CATEGORY_SWATCH class tables."
    - "MEDIUM (range error before dates chosen) resolved: load returns early when either date is empty."
    - "Stats are server-supplied and rendered as-is. Total-basis note is present. Chart destroy() runs before each redraw."
    - "Currency: default All; formatCurrency uses result.currency from the server. Backend ExpenseAnalysisService handles major:<id> keys, matching the frontend key format."
  findings:
    - "MEDIUM (test gives false confidence on a HIGH fix): 卸载时销毁图表实例 asserts expect(instance.destroyed ?? true).not.toBe(false). instance is the chartCalls entry {canvas, config}, which has no destroyed property, so the expression is always true and the test passes whether or not destroy() runs. The unmount fix has no real coverage. Replace with a spy on the Chart instance's destroy."
    - "MEDIUM: no request sequencing. Rapid year, currency or mode changes can resolve out of order; the last response to arrive overwrites result."
    - "MEDIUM: a failed expenseCategoryAPI.getAll sets categories to [] silently. The 显示曲线 list lacks the 大类 entries with no message, and they cannot be restored without reload."
    - "MEDIUM: formatCurrency uses Number(amount || 0) and the template renders s.peakPeriod raw. Missing server fields show as $0.00 or undefined, not as unknown. Not a data-loss case, but a wrong-looking number."
    - "MEDIUM: selectNone leaves result and the chart showing old data with no explicit empty state."
    - "LOW: duplicated Chart.js mock comment line at the top of ExpenseMonthlyTrend.test.js."
    - "Not reviewed: backend endpoint behaviour for All conversion (findRate vs getExchangeRate) and the zero-fill contract. These are outside the staged frontend diff."
  scoring (chose to score rather than gate; none of the findings loses data or shows a materially wrong total):
    - "Spec: 75. Central refetch rule and one-request-for-all-series met. Range, All and note requirements are implemented on the client. Missing-field handling and request ordering not addressed."
    - "Runtime: 65. 95 green, but the unmount test is vacuous and no test covers out-of-order responses or category failure."
    - "Code: 60. Inline styles removed, chart destroy on redraw present, unmount destroy present but not verified. Silent category failure and $0.00 fallback remain."
    - "Total = 75*0.4 + 65*0.4 + 60*0.2 = 68. Threshold 70. RETRY."
  fix_tasks:
    - "8.G1 FIX — (MEDIUM, attempt 2 RETRY) make the unmount test assert the real Chart instance's destroy() was called (vacuous ?? true assertion currently); add an out-of-order response test; surface category load failure; render missing server fields as 数据缺失 instead of $0.00; clear or mark stale data on selectNone; drop the duplicated comment line."
  STATUS: RETRY

- group: 8 / attempt: 3 / status: PASS (total 78 >= 70; no CRITICAL/HIGH) / reviewer: external skeptical evaluator, inline review of staged group 8 diff against contracts/group-8.md and specs/expense-analysis/spec.md, with two temporary probe tests (deleted afterwards)
  verified:
    - "Runtime: cd frontend && npm test -> 7 files, 98 passed, 0 failed. Matches the expected 98."
    - "Unmount test is now capable of failing. Probe: copied ExpenseMonthlyTrend.vue with the onUnmounted block deleted, mounted it, unmounted, and asserted destroyed === true. Result: fails (received false). The real test asserts destroyed is false before unmount and true after, via the pushed chart instance, so it catches a missing destroy()."
    - "Refetch path check: the only watch is watch([mode, year, currency]). Checkbox @change, legend button, 全选 and 清空 all call toggleVisible / selectAll / selectNone, which only rewrite hidden and call renderChart. No path from a visibility control reaches load()."
    - "Sequence guard: stale responses are discarded on the success path, the success:false branch, the catch, and the finally that clears loading. The post-await renderChart is also guarded. Slow-then-fast test covers the success path only."
    - "Category failure shows category-warning; missing numeric fields render as —; all-hidden shows the explicit all-hidden message. All present and tested."
    - "Backend endpoint /expenses/analysis/monthly-series exists (ExpenseAnalysisController.java:98); getMonthlySeries exists in frontend/src/api/expense.js."
  findings:
    - "MEDIUM (reproduced by probe): loading can stick at 加载中… . load() bumps requestSeq before its early returns (range mode with an empty or reversed period). If a request is in flight when such a call happens, its response is discarded by the seq check, and its finally does not clear loading because seq no longer matches. Probe: year request pending, click 自由起止, resolve the pending request, and the page still shows 加载中… . Recovery: any change to year, currency or range with valid dates starts a request that clears loading. No data is lost and no wrong number is shown, so it is scored rather than gated. A stricter reading would call it HIGH. No test covers it. Fix: clear loading when an early return supersedes an in-flight request, or move seq++ after validation."
    - "MEDIUM: switching to 自由起止 with blank dates keeps the previous year's chart and table visible under the range controls. The visible data does not match the controls, with no message."
    - "LOW: the test file still has a duplicated Chart.js mock comment (lines 14-16). The 所有 All test asserts only that the chart area exists, not the USD tag."
    - "LOW: formatCurrency uses $ for any non-CNY currency; fine for the current USD/CNY/All set."
  scoring:
    - "Spec: 80. Single refetch rule, one-request-for-all-series, 口径说明, All-to-USD display, and server-supplied averages are all met on the client. The stuck-loading path and blank-range staleness are not handled."
    - "Runtime: 80. 98 green. The unmount test is now real (probe-verified) and the sequence test is real. Stuck-loading path and blank-range path are untested."
    - "Code: 72. Sequence guard is mostly complete; the early-return path leaks loading. Missing-field handling and category warning are in. Duplicate comment remains."
    - "Total = 80*0.4 + 80*0.4 + 72*0.2 = 78.4 -> 78. Threshold 70. PASS."
  fix_tasks: []
  open_findings:
    - "stuck 加载中 after superseded early-return (MEDIUM, reproduced). Not gated; recommend a follow-up change."
    - "blank 自由起止 keeps stale chart under range controls (MEDIUM)."
  STATUS: PASS

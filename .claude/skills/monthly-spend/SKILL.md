---
name: Monthly Spend
description: Answer "how much did I spend this month" from the statement CSVs, with an honest note on how complete the number is. Use when the user asks about monthly spending, category breakdowns, or month-over-month comparison. Read-only — never writes to the database.
---

# Monthly Spend

Answers 「这个月花了多少」 from the CSVs in `~/finance-data/<YYYY-MM>/`.

## Why this is separate from `run.py`

`run.py` writes to the database, so its three gates **refuse** the run when the
numbers would be wrong. Correct for writing — wrong for asking.

A question deserves an answer plus a note on how much to trust it. So
`spend.py` never blocks; it prints the total and then says what is missing.

| | `run.py` | `spend.py` |
|---|---|---|
| purpose | write records | answer a question |
| gates | refuse | report |
| touches DB | yes (`--post`) | never |

## Usage

```bash
cd tools/expense-import
python spend.py 2026-09              # one month
python spend.py 2026-09 --vs 2026-08 # month over month
python spend.py 2026-09 --root PATH  # non-default CSV root
```

Classifies fresh from the CSVs each run using `rules.toml` — it does not read
what was already posted, so the DB and this can disagree. That is intended:
this answers "what do the statements say", not "what is recorded".

## Reading the output

Three blocks: **total + category bars**, optional **环比**, then **可信度**.

The 可信度 block is the point. Report the number *and* its caveats together —
quoting the total alone is the one way to misuse this tool.

Four things can undermine a month:

- **读不了的文件** — a statement sitting in the directory in a format no parser
  handles. Parseable: `.csv`, plus BOA's space-aligned `.txt`. Not parseable:
  `.pdf`. When this appears next to a 缺来源 warning, these files are usually
  the explanation — re-download as CSV rather than hunting for a statement
  that is already on disk.

- **缺来源** — a whole institution's statement is absent. The total is short by
  however much ran through that account, and you cannot bound the error from
  inside the data. Check the 读不了的文件 line first; if nothing there explains
  it, fetch the statement before trusting the figure. If the source genuinely
  had no activity that month, declare it in the period directory's
  `NO-ACTIVITY` file (one source id per line, `#` comments allowed). It then
  counts as covered, but is still named in the output — it passed the gate on
  someone's assertion rather than on data, and that assertion is what a reader
  of the total is trusting.
- **未分类** — transactions no rule matched. They are excluded from the
  category bars, so the total is short by that amount. The output clusters them
  by guessed category to show which rules to add; the clustering is a *hint for
  the human*, never a classification.
- **充值缺口** — money moved to Venmo/PayPal with no statement to show where it
  then went.

`✅ 六个来源齐全，无未分类` means the figure stands on its own.

## When a month is incomplete

Don't paper over it. Say the number is short and why, then offer to fix the
cause:

- missing source → the user downloads that CSV into `~/finance-data/<YYYY-MM>/`
- unclassified → add rules to `rules.toml` (see its header for matcher fields),
  re-run, repeat until zero

A 环比 against an incomplete month is meaningless — the script says so, and you
should too. August's $16,667 vs September's $2,254 looks like a 86% drop and is
mostly just September missing BOA, which carries the mortgage.

## Currency

Every parser yields USD today; `Txn` has no currency field. A non-USD source
would need that field added before this could split by currency, so the
`USD` in the output is an assumption, not a measurement. Don't present
per-currency breakdowns until `Txn.currency` exists.

## Don't

- Don't quote the total without the 可信度 block.
- Don't use the `_HINTS` clustering as classification — it exists to suggest
  rules to a human.
- Don't reach for `run.py --post` here. This skill is read-only.

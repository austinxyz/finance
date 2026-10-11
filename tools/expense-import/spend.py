#!/usr/bin/env python3
"""What did I spend this month? — a read-only view over the statement CSVs.

    python spend.py 2026-09
    python spend.py 2026-09 --vs 2026-08

``run.py`` exists to write to the database, so its three gates refuse the run
whenever the numbers would be wrong. That is right for writing and wrong for
asking. A question deserves an answer plus an honest note on how much to trust
it, not a refusal.

So this never blocks. It prints the total, and underneath it says what is
missing — unclassified transactions, absent sources, top-ups with no statement
— because a spending figure with a silent hole in it is worse than one that
names its hole.
"""

from __future__ import annotations

import argparse
import re
import sys
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from decimal import Decimal
from pathlib import Path

from importer.classify import load_rules
from importer.discover import DiscoveryError, data_root, discover, period_dir
from importer.gates import check_funding_gaps, check_missing_sources, check_unknown
from importer.models import Action, Classified
from importer.report import Categories
from importer.sources import load_sources
from importer.write import aggregate_totals

HERE = Path(__file__).parent

#: Every parser currently yields USD. Txn has no currency field, so a non-USD
#: source would need one before this script could separate by currency — the
#: grouping below is a placeholder that keeps the shape right for that day.
ASSUMED_CURRENCY = "USD"


@dataclass
class MonthView:
    period: str
    totals: dict[int, Decimal] = field(default_factory=dict)
    rows: list[Classified] = field(default_factory=list)
    source_ids: set[str] = field(default_factory=set)
    filtered_out: int = 0
    unknown: list[Classified] = field(default_factory=list)
    missing_sources: list[str] = field(default_factory=list)
    funding_gaps: dict[str, Decimal] = field(default_factory=dict)
    ignored: list[Path] = field(default_factory=list)
    declared_empty: set[str] = field(default_factory=set)

    @property
    def total(self) -> Decimal:
        return sum(self.totals.values(), Decimal("0"))

    @property
    def unknown_total(self) -> Decimal:
        return sum((abs(c.txn.amount) for c in self.unknown if c.txn.is_outflow), Decimal("0"))

    @property
    def is_complete(self) -> bool:
        return not self.unknown and not self.missing_sources and not self.funding_gaps


def load_month(period: str, root: str | None) -> MonthView:
    cats = Categories.load(HERE / "categories.toml")
    rules = load_rules(HERE / "rules.toml", valid_categories=cats.ids)
    declared = load_sources(HERE / "sources.toml")

    from importer.classify import classify

    found = discover(period_dir(period, root=root))
    rows = classify(found.transactions, rules)

    sources = check_missing_sources(declared, found.covered_source_ids)
    funding = check_funding_gaps(rows, found.source_ids)

    return MonthView(
        period=period,
        totals=aggregate_totals(rows),
        rows=rows,
        source_ids=found.source_ids,
        filtered_out=found.filtered_out,
        unknown=check_unknown(rows).offenders,
        missing_sources=sources.missing,
        funding_gaps=funding.missing_totals,
        ignored=found.ignored,
        declared_empty=found.declared_empty,
    )


def _bar(value: Decimal, peak: Decimal, width: int = 24) -> str:
    if peak <= 0:
        return ""
    return "█" * max(1, int(width * float(value) / float(peak)))


def print_month(view: MonthView, cats: Categories) -> None:
    flag = "" if view.is_complete else "   ⚠️ 数字不完整，见下方"
    print(f"\n{view.period} 开支  ${view.total:,.2f} {ASSUMED_CURRENCY}{flag}")
    print("─" * 62)

    if not view.totals:
        print("  （没有归类开支）")
        return

    ordered = sorted(view.totals.items(), key=lambda kv: -kv[1])
    peak = ordered[0][1]
    for cid, amount in ordered:
        label = f"{cats.major(cid)}/{cats.minor(cid)}"
        print(f"  {label:<20} ${amount:>10,.2f}  {_bar(amount, peak)}")


def print_trust(view: MonthView, cats: Categories) -> None:
    """The part that makes the number usable: what is missing from it."""
    if view.is_complete:
        # An unreadable file undermines nothing when every source is accounted
        # for and nothing is unclassified — it is a duplicate, like a PDF kept
        # alongside the CSV it repeats. Still worth naming, because next month
        # the same file might be the only copy; but as a note, not a warning
        # that downgrades a month which is in fact complete.
        print(f"\n✅ 六个来源齐全，无未分类 —— 这个数可以直接用")
        if view.declared_empty:
            # Shown even on a clean month: this source passed the gate because
            # someone asserted it was empty, not because data arrived. The
            # assertion is what the reader is trusting, so name it.
            ids = ", ".join(sorted(view.declared_empty))
            print(f"   （{ids} 本月已声明无活动，见 NO-ACTIVITY）")
        if view.ignored:
            names = ", ".join(p.name for p in view.ignored)
            print(f"   （另有读不了的文件，本月各来源都已齐备: {names}）")
        return

    print(f"\n可信度")
    print("─" * 62)

    if view.missing_sources:
        print(f"  ⚠️ 缺 {len(view.missing_sources)} 个来源: {', '.join(view.missing_sources)}")
        print(f"     这些账户的开支完全没算进去，总额必然偏小")

    if view.ignored:
        # Printed next to the missing-source warning on purpose: when both
        # appear, these files are usually the explanation, and the fix is to
        # re-download in a readable format rather than to go hunting for a
        # statement that is already on disk.
        names = ", ".join(p.name for p in view.ignored)
        print(f"  ⚠️ {len(view.ignored)} 个文件读不了: {names}")
        if view.missing_sources:
            print(f"     缺的来源可能就在这些文件里 —— 换成 CSV 重新下载")

    if view.unknown:
        pct = (
            f"，相当于已分类开支的 {view.unknown_total / view.total * 100:.0f}%"
            if view.total > 0
            else ""
        )
        print(f"  ⚠️ {len(view.unknown)} 笔未分类共 ${view.unknown_total:,.2f}{pct}")
        for hint in _rule_hints(view.unknown):
            print(f"     {hint}")

    for target, amount in view.funding_gaps.items():
        print(f"  ⚠️ {target} 充值 ${amount:,.2f} 无对应账单，这部分开支没算进去")

    if view.filtered_out:
        print(f"  · 已过滤 {view.filtered_out} 笔非本期交易（会在对应月份处理）")


#: Merchant words that reliably indicate a category, used only to group the
#: unclassified list into actionable suggestions — never to classify anything.
_HINTS = [
    ("餐饮", r"(?i)(noodle|pho |grill|japanese|fusion|melt|mama|cocolini|sushi|kitchen|cafe|restaurant|bbq|taco|pizza)"),
    ("加油/交通", r"(?i)(speedway|chevron|shell|arco|parkwhiz|parking|toll)"),
    ("娱乐/门票", r"(?i)(ticketmaster|parks|eventbrite|cinema|theat)"),
    ("订阅/年费", r"(?i)(annual membership|render\.com|subscription|\.com$)"),
    ("医疗", r"(?i)(kp |kaiser|clinic|dental|medical)"),
]


def _rule_hints(unknown: list[Classified]) -> list[str]:
    """Cluster unclassified rows so the user sees which rule to add, not a list."""
    buckets: dict[str, list[Classified]] = defaultdict(list)
    for row in unknown:
        for name, pattern in _HINTS:
            if re.search(pattern, row.txn.description):
                buckets[name].append(row)
                break
        else:
            buckets["其他"].append(row)

    out = []
    for name, rows in sorted(buckets.items(), key=lambda kv: -sum(abs(r.txn.amount) for r in kv[1])):
        total = sum(abs(r.txn.amount) for r in rows)
        samples = ", ".join(r.txn.description[:22] for r in rows[:3])
        more = f" 等 {len(rows)} 笔" if len(rows) > 3 else ""
        out.append(f"看着像{name}（${total:,.2f}）: {samples}{more}")
    return out


def print_comparison(cur: MonthView, prev: MonthView, cats: Categories) -> None:
    print(f"\n环比 {prev.period} → {cur.period}")
    print("─" * 62)

    delta = cur.total - prev.total
    pct = f"{delta / prev.total * 100:+.1f}%" if prev.total > 0 else "n/a"
    print(f"  ${prev.total:,.2f}  →  ${cur.total:,.2f}   ({pct})")

    if not prev.is_complete or not cur.is_complete:
        print(f"  ⚠️ 其中至少一个月的数据不完整，这个对比不作数")

    moves = []
    for cid in set(cur.totals) | set(prev.totals):
        before = prev.totals.get(cid, Decimal("0"))
        after = cur.totals.get(cid, Decimal("0"))
        if before != after:
            moves.append((after - before, cid, before, after))

    if not moves:
        return

    print(f"\n  变化最大的分类")
    for change, cid, before, after in sorted(moves, key=lambda m: -abs(m[0]))[:6]:
        label = f"{cats.major(cid)}/{cats.minor(cid)}"
        arrow = "↑" if change > 0 else "↓"
        print(f"    {label:<20} ${before:>9,.2f} → ${after:>9,.2f}   {arrow} ${abs(change):,.2f}")


def main(argv: list[str] | None = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")

    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("period", help="记账期间 YYYY-MM")
    ap.add_argument("--vs", metavar="YYYY-MM", help="与另一个月对比")
    ap.add_argument("--root", help=f"CSV 根目录，默认 {data_root()}")
    args = ap.parse_args(argv)

    cats = Categories.load(HERE / "categories.toml")

    try:
        cur = load_month(args.period, args.root)
    except DiscoveryError as exc:
        print(f"{exc}", file=sys.stderr)
        return 2

    print_month(cur, cats)

    if args.vs:
        try:
            prev = load_month(args.vs, args.root)
            print_comparison(cur, prev, cats)
        except DiscoveryError as exc:
            print(f"\n（无法对比 {args.vs}: {exc}）", file=sys.stderr)

    print_trust(cur, cats)
    print()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

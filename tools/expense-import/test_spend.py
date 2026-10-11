"""Tests for spend.py — the read-only monthly view.

The risk in this module is not a crash, it is a *plausible wrong number*: a
total that looks fine while silently omitting an institution. So these tests
concentrate on `is_complete` and on the arithmetic that feeds the caveats,
rather than on print formatting.
"""

from datetime import date
from decimal import Decimal

import pytest

from importer.models import Action, Classified, Txn
from spend import MonthView, _rule_hints


def txn(desc: str, amount: str, source: str = "chase_card") -> Txn:
    return Txn(
        source=source,
        account="x",
        txn_date=date(2026, 9, 15),
        description=desc,
        amount=Decimal(amount),
        raw_type="Sale",
    )


def unknown(desc: str, amount: str) -> Classified:
    return Classified(txn=txn(desc, amount), action=Action.UNKNOWN)


class TestIsComplete:
    """A month is trustworthy only when all three defects are absent."""

    def test_clean_month_is_complete(self):
        view = MonthView(period="2026-09", totals={1: Decimal("100")})
        assert view.is_complete

    def test_unknown_rows_make_it_incomplete(self):
        view = MonthView(period="2026-09", unknown=[unknown("MYSTERY", "-10")])
        assert not view.is_complete

    def test_missing_source_makes_it_incomplete(self):
        view = MonthView(period="2026-09", missing_sources=["paypal"])
        assert not view.is_complete

    def test_funding_gap_makes_it_incomplete(self):
        view = MonthView(period="2026-09", funding_gaps={"venmo": Decimal("50")})
        assert not view.is_complete


class TestTotals:
    def test_total_sums_categories(self):
        view = MonthView(
            period="2026-09",
            totals={1: Decimal("10.50"), 2: Decimal("20.25")},
        )
        assert view.total == Decimal("30.75")

    def test_total_of_empty_month_is_zero_not_error(self):
        assert MonthView(period="2026-09").total == Decimal("0")

    def test_unknown_total_counts_outflows_as_positive(self):
        view = MonthView(
            period="2026-09",
            unknown=[unknown("A", "-10.00"), unknown("B", "-5.50")],
        )
        assert view.unknown_total == Decimal("15.50")

    def test_unknown_total_excludes_inflows(self):
        """A refund we failed to classify is not unreported spending.

        Counting it would overstate the hole in the total and send the user
        hunting for a rule that would not change the number.
        """
        view = MonthView(
            period="2026-09",
            unknown=[unknown("CHARGE", "-30.00"), unknown("REFUND", "12.00")],
        )
        assert view.unknown_total == Decimal("30.00")


class TestRuleHints:
    """Clustering exists to tell a human which rule to write. Nothing else
    may depend on it, so it only has to be useful, not exhaustive."""

    def test_groups_restaurants_together(self):
        hints = _rule_hints([unknown("PHO MAMA", "-20"), unknown("THEMELT", "-10")])
        assert len(hints) == 1
        assert "餐饮" in hints[0]
        assert "30.00" in hints[0]

    def test_unmatched_merchant_falls_to_other(self):
        hints = _rule_hints([unknown("ZZQQ INDUSTRIES", "-5")])
        assert "其他" in hints[0]

    def test_largest_bucket_comes_first(self):
        """Ordered by money, so the rule worth writing first is listed first."""
        hints = _rule_hints(
            [unknown("PHO MAMA", "-5"), unknown("TM *TICKETMASTER", "-600")]
        )
        assert "娱乐" in hints[0]

    def test_each_row_lands_in_exactly_one_bucket(self):
        """Overlapping patterns must not double-count a transaction."""
        rows = [
            unknown("NV PARKS VALLEY FIRE", "-15"),  # matches 娱乐 and 加油/交通
            unknown("PHO MAMA", "-20"),
        ]
        hints = _rule_hints(rows)
        total = sum(
            Decimal(h.split("$")[1].split("）")[0].replace(",", "")) for h in hints
        )
        assert total == Decimal("35")

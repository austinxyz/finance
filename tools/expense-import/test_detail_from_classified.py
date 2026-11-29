"""从分类结果到明细载荷，以及 apiclient 的推送形状。"""

from __future__ import annotations

from datetime import date
from decimal import Decimal

import pytest

from importer.detail import details_from_classified
from importer.models import Action, Classified, Txn


def txn(desc: str, amount: str, day: int = 3) -> Txn:
    return Txn(
        source="chase_checking",
        account="ChaseXXXX",
        txn_date=date(2026, 12, day),
        description=desc,
        amount=Decimal(amount),
    )


def expense(desc: str, amount: str, minor: int, day: int = 3) -> Classified:
    return Classified(txn=txn(desc, amount, day), action=Action.EXPENSE,
                      minor_category_id=minor)


def transfer(desc: str, amount: str) -> Classified:
    return Classified(txn=txn(desc, amount), action=Action.TRANSFER)


class TestDetailsFromClassified:
    def test_only_expenses_become_details(self):
        # review CSV 里每一笔都在，但只有 EXPENSE 该进明细 ——
        # 转账、收入、充值进来就会把月度总额算大。
        rows = details_from_classified([
            expense("SAMPLE GROCERY", "-84.12", 67),
            transfer("WIRE IN", "26700.00"),
        ])
        assert len(rows) == 1
        assert rows[0]["minorCategoryId"] == 67

    def test_carries_minor_category(self):
        rows = details_from_classified([expense("SAMPLE VALLEY HIGH SCH", "-280.80", 82)])
        assert rows[0]["minorCategoryId"] == 82

    def test_refund_keeps_its_negative_sign(self):
        rows = details_from_classified([expense("SAMPLE RETAIL REFUND", "32.50", 70)])
        assert rows[0]["amount"] == "-32.50"

    def test_same_day_same_amount_still_gets_ordinals(self):
        rows = details_from_classified([
            expense("SAMPLE CAFE", "-18.00", 67),
            expense("SAMPLE CAFE", "-18.00", 67),
        ])
        assert [r["occurrence"] for r in rows] == [1, 2]

    def test_unclassified_expense_is_refused(self):
        # action=EXPENSE 却没有小类是矛盾状态。静默丢掉它，月度总额就会
        # 比 review CSV 少一笔，而且两边都不报错。
        bad = Classified(txn=txn("???", "-10.00"), action=Action.EXPENSE,
                         minor_category_id=None)
        with pytest.raises(ValueError, match="小类"):
            details_from_classified([bad])

    def test_empty_input_is_fine(self):
        assert details_from_classified([]) == []

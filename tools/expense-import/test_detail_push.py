"""明细推送：身份计算与载荷形状。

与聚合推送的区别在于身份：聚合按小类去重，明细按「内容哈希 + 文件内序号」
去重。序号必须在这里算 —— 服务端看不到文件，只能按入库顺序算，而那在
重新下载 CSV 导致行序变化时会产生重复行。
"""

from __future__ import annotations

from datetime import date
from decimal import Decimal

import pytest

from importer.models import Txn
from importer.detail import detail_identity, prepare_details


def txn(desc: str, amount: str, day: int = 3, source: str = "chase_checking",
        account: str = "ChaseXXXX", source_file: str = "a.csv") -> Txn:
    return Txn(
        source=source,
        account=account,
        txn_date=date(2026, 12, day),
        description=desc,
        amount=Decimal(amount),
        source_file=source_file,
    )


class TestTxnCurrency:
    def test_defaults_to_usd(self):
        # 现有解析器全部产 USD，但字段必须存在 —— 手工录入的人民币笔
        # 需要它，没有这个字段就无处落币种。
        assert txn("SAMPLE GROCERY", "-84.12").currency == "USD"

    def test_can_be_overridden(self):
        t = Txn(
            source="manual",
            account="cash",
            txn_date=date(2026, 12, 18),
            description="国内现金",
            amount=Decimal("-2000.00"),
            currency="CNY",
        )
        assert t.currency == "CNY"


class TestDetailIdentity:
    def test_same_content_gives_same_hash(self):
        a = txn("SAMPLE CAFE", "-18.00")
        b = txn("SAMPLE CAFE", "-18.00")
        assert detail_identity(a) == detail_identity(b)

    def test_different_amount_gives_different_hash(self):
        assert detail_identity(txn("SAMPLE CAFE", "-18.00")) != detail_identity(
            txn("SAMPLE CAFE", "-19.00")
        )

    def test_different_account_gives_different_hash(self):
        # 同一天同一商户同一金额，但刷的是另一张卡 —— 是两笔
        assert detail_identity(txn("SAMPLE CAFE", "-18.00", account="ChaseAAAA")) != (
            detail_identity(txn("SAMPLE CAFE", "-18.00", account="ChaseBBBB"))
        )

    def test_hash_is_hex_sha256(self):
        h = detail_identity(txn("SAMPLE CAFE", "-18.00"))
        assert len(h) == 64
        assert all(c in "0123456789abcdef" for c in h)


class TestOccurrence:
    def test_single_row_gets_one(self):
        rows = prepare_details([txn("SAMPLE CAFE", "-18.00")])
        assert rows[0]["occurrence"] == 1

    def test_same_day_same_merchant_same_amount_gets_distinct_ordinals(self):
        # 真实存在的情况：同一天在同一家店刷了两笔一样的钱。
        # 没有序号的话两笔会被认作一笔，第二笔静默消失。
        rows = prepare_details([
            txn("SAMPLE CAFE", "-18.00"),
            txn("SAMPLE CAFE", "-18.00"),
        ])
        assert [r["occurrence"] for r in rows] == [1, 2]
        assert rows[0]["sourceHash"] == rows[1]["sourceHash"]

    def test_ordinal_follows_file_order_not_sort_order(self):
        # 序号按文件内出现次序算。若改成按金额或日期排序后再编号，
        # 重新下载一份行序不同的 CSV 就会把序号对调，造成重复行。
        rows = prepare_details([
            txn("SAMPLE CAFE", "-18.00", day=5),
            txn("SAMPLE CAFE", "-18.00", day=5),
            txn("SAMPLE CAFE", "-18.00", day=5),
        ])
        assert [r["occurrence"] for r in rows] == [1, 2, 3]

    def test_distinct_rows_each_start_at_one(self):
        rows = prepare_details([
            txn("SAMPLE CAFE", "-18.00"),
            txn("SAMPLE GROCERY", "-84.12"),
        ])
        assert [r["occurrence"] for r in rows] == [1, 1]


class TestPayloadShape:
    def test_amount_is_positive_for_an_outflow(self):
        # 机构的符号约定是「负数是花出去」，而开支金额在系统里记正数。
        rows = prepare_details([txn("SAMPLE GROCERY", "-84.12")])
        assert rows[0]["amount"] == "84.12"

    def test_refund_stays_negative(self):
        # 退款是真的负数，不能连同符号一起翻过来 —— 翻了就变成一笔支出。
        rows = prepare_details([txn("SAMPLE RETAIL REFUND", "32.50")])
        assert rows[0]["amount"] == "-32.50"

    def test_carries_source_and_account(self):
        rows = prepare_details([txn("SAMPLE GROCERY", "-84.12")])
        assert rows[0]["source"] == "chase_checking"
        assert rows[0]["account"] == "ChaseXXXX"

    def test_carries_transaction_date_not_folder_period(self):
        rows = prepare_details([txn("SAMPLE GROCERY", "-84.12", day=3)])
        assert rows[0]["txnDate"] == "2026-12-03"

    def test_does_not_carry_major_category(self):
        # 小类到大类的映射是服务端的事实，客户端不该参与
        rows = prepare_details([txn("SAMPLE GROCERY", "-84.12")])
        assert "majorCategoryId" not in rows[0]

    def test_currency_travels_with_the_row(self):
        rows = prepare_details([txn("SAMPLE GROCERY", "-84.12")])
        assert rows[0]["currency"] == "USD"

class TestOverlappingExports:
    """两份重叠的导出里同一笔交易各出现一次时，必须合成一条。

    真实场景：先下了 10/1–10/31，后来又下了 10/15–11/15 丢进同一个目录。
    序号若按期间计数，这笔会拿到 1 和 2 两个不同身份，双双入库，当月金额翻倍 ——
    而且两边都不会报错。
    """

    def test_same_txn_in_two_files_gets_the_same_identity(self):
        rows = prepare_details([
            txn("SAMPLE DINER", "-5.00", day=16, source_file="oct-1-31.csv"),
            txn("SAMPLE DINER", "-5.00", day=16, source_file="oct-15-nov-15.csv"),
        ])
        assert [r["occurrence"] for r in rows] == [1, 1], "重叠导出里的同一笔应同号"
        assert rows[0]["sourceHash"] == rows[1]["sourceHash"]
        # 身份完全相同 → 服务端按 (哈希, 序号) upsert 后只剩一条
        assert len({(r["sourceHash"], r["occurrence"]) for r in rows}) == 1

    def test_genuine_duplicates_within_one_file_stay_distinct(self):
        # 同一个文件里的两笔是真的刷了两次，不能被合并
        rows = prepare_details([
            txn("SAMPLE CAFE", "-18.00", source_file="a.csv"),
            txn("SAMPLE CAFE", "-18.00", source_file="a.csv"),
        ])
        assert len({(r["sourceHash"], r["occurrence"]) for r in rows}) == 2

    def test_ordinal_restarts_in_each_file(self):
        rows = prepare_details([
            txn("SAMPLE CAFE", "-18.00", source_file="a.csv"),
            txn("SAMPLE CAFE", "-18.00", source_file="a.csv"),
            txn("SAMPLE CAFE", "-18.00", source_file="b.csv"),
        ])
        assert [r["occurrence"] for r in rows] == [1, 2, 1]


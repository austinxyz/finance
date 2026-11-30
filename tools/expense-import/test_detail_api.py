"""推送明细的请求形状，以及 run.py 的 --post / --rebuild 两条路径。

这些路径此前没有测试覆盖：它们是真正动数据库的地方，而错在这里的代价
（把一个月删空、或者把手工改动悄悄覆盖掉）恰恰是最大的。
"""

from __future__ import annotations

import argparse
from datetime import date
from decimal import Decimal

import pytest

import run
from importer.apiclient import ApiError, FinanceApiClient
from importer.models import Action, Classified, Txn


class FakeClient:
    """记下每次调用，不发网络请求。"""

    def __init__(self, preview=None, push_result=None, push_error=None):
        self.calls: list[tuple] = []
        self._preview = preview or {"data": {"manualEditCount": 0, "losses": []}}
        self._push_result = push_result or {
            "data": {"inserted": 0, "updated": 0, "skipped": 0, "skippedRows": []}
        }
        self._push_error = push_error

    def login(self):
        self.calls.append(("login",))

    def load_family_id(self):
        self.calls.append(("load_family_id",))

    def rebuild_preview(self, period):
        self.calls.append(("rebuild_preview", period))
        return self._preview

    def rebuild_period(self, period, acknowledged):
        self.calls.append(("rebuild_period", period, acknowledged))
        return {"data": {"deleted": 1}}

    def push_details(self, period, details):
        self.calls.append(("push_details", period, len(details)))
        if self._push_error:
            raise self._push_error
        return self._push_result

    def names(self):
        return [c[0] for c in self.calls]


def classified(minor=67, amount="-84.12"):
    return Classified(
        txn=Txn(
            source="chase_checking",
            account="ChaseXXXX",
            txn_date=date(2026, 12, 3),
            description="SAMPLE GROCERY",
            amount=Decimal(amount),
        ),
        action=Action.EXPENSE,
        minor_category_id=minor,
    )


class Prepared:
    def __init__(self, rows):
        self.rows = rows


def args_for(post=True, rebuild=False):
    return argparse.Namespace(post=post, rebuild=rebuild)


class TestApiClientPayload:
    def test_push_details_requires_family_id(self):
        client = FinanceApiClient(base_url="http://x/api", username="u", password="p")
        with pytest.raises(ApiError, match="family id"):
            client.push_details("2026-12", [])

    def test_rebuild_period_requires_family_id(self):
        client = FinanceApiClient(base_url="http://x/api", username="u", password="p")
        with pytest.raises(ApiError, match="family id"):
            client.rebuild_period("2026-12", 0)


class TestPostPath:
    def test_pushes_details_and_reports(self, monkeypatch, capsys):
        fake = FakeClient(push_result={
            "data": {"inserted": 2, "updated": 1, "skipped": 0, "skippedRows": []}
        })
        monkeypatch.setattr(run.FinanceApiClient, "from_env", staticmethod(lambda: fake))

        rc = run._post(args_for(), "2026-12", Prepared([classified()]), cats=None)

        assert rc == 0
        assert "push_details" in fake.names()
        assert "rebuild_period" not in fake.names()
        out = capsys.readouterr().out
        assert "新增 2" in out and "更新 1" in out

    def test_reports_skipped_rows_from_the_server(self, monkeypatch, capsys):
        # 跳过数只有服务端知道，客户端不能自己推断
        fake = FakeClient(push_result={
            "data": {
                "inserted": 1, "updated": 0, "skipped": 1,
                "skippedRows": [{"id": 7, "description": "SAMPLE VALLEY HIGH SCH"}],
            }
        })
        monkeypatch.setattr(run.FinanceApiClient, "from_env", staticmethod(lambda: fake))

        run._post(args_for(), "2026-12", Prepared([classified()]), cats=None)

        out = capsys.readouterr().out
        assert "跳过 1 笔手工改动" in out
        assert "SAMPLE VALLEY HIGH SCH" in out
        assert "--rebuild" in out

    def test_refuses_when_an_expense_has_no_category(self, monkeypatch, capsys):
        fake = FakeClient()
        monkeypatch.setattr(run.FinanceApiClient, "from_env", staticmethod(lambda: fake))
        bad = Classified(txn=classified().txn, action=Action.EXPENSE, minor_category_id=None)

        rc = run._post(args_for(), "2026-12", Prepared([bad]), cats=None)

        assert rc == 1
        assert "push_details" not in fake.names()


class TestRebuildPath:
    def test_requires_typing_the_period_back(self, monkeypatch, capsys):
        fake = FakeClient(preview={"data": {"manualEditCount": 0, "losses": []}})
        monkeypatch.setattr("builtins.input", lambda _: "2026-11")

        assert run._confirm_rebuild(fake, "2026-12") is False
        assert "rebuild_period" not in fake.names()

    def test_lists_the_losses_before_asking(self, monkeypatch, capsys):
        fake = FakeClient(preview={"data": {
            "manualEditCount": 1,
            "losses": [{"txnDate": "2026-12-05", "description": "SAMPLE VALLEY HIGH SCH",
                        "amount": "280.80"}],
        }})
        monkeypatch.setattr("builtins.input", lambda _: "2026-12")

        assert run._confirm_rebuild(fake, "2026-12") is True

        out = capsys.readouterr().out
        assert "SAMPLE VALLEY HIGH SCH" in out, "重建前必须把将丢弃的改动摆出来"
        assert ("rebuild_period", "2026-12", 1) in fake.calls

    def test_refuses_on_a_truncated_loss_list(self, monkeypatch, capsys):
        # 服务端说 3 笔，清单只给了 1 笔。重建不可撤销，而用户只看到 1 笔 ——
        # 让他对着不全的清单签字，和闭着眼睛签没区别。打印警告不够：
        # 警告在滚动的输出里，确认提示紧跟其后，照样会被一路敲过去。
        fake = FakeClient(preview={"data": {
            "manualEditCount": 3,
            "losses": [{"txnDate": "2026-12-05", "description": "A", "amount": "1.00"}],
        }})
        monkeypatch.setattr("builtins.input", lambda _: "2026-12")

        assert run._confirm_rebuild(fake, "2026-12") is False
        assert "rebuild_period" not in fake.names(), "清单不全时一笔都不该删"

        out = capsys.readouterr().out
        assert "清单不完整" in out

    def test_a_complete_loss_list_still_goes_through(self, monkeypatch):
        # 拒绝的条件是「清单不全」，不是「有手工改动」——
        # 搞混的话强制重建就彻底没法用了
        fake = FakeClient(preview={"data": {
            "manualEditCount": 2,
            "losses": [
                {"txnDate": "2026-12-05", "description": "A", "amount": "1.00"},
                {"txnDate": "2026-12-06", "description": "B", "amount": "2.00"},
            ],
        }})
        monkeypatch.setattr("builtins.input", lambda _: "2026-12")

        assert run._confirm_rebuild(fake, "2026-12") is True

    def test_warns_how_to_recover_when_push_fails_after_a_rebuild(self, monkeypatch, capsys):
        # 重建已经清空了该期间，推送又失败 —— 不说这句，用户面对的是
        # 一个报错和一个空月份，不知道数据还回不回得来
        fake = FakeClient(
            preview={"data": {"manualEditCount": 0, "losses": []}},
            push_error=ApiError("连接超时"),
        )
        monkeypatch.setattr(run.FinanceApiClient, "from_env", staticmethod(lambda: fake))
        monkeypatch.setattr("builtins.input", lambda _: "2026-12")

        rc = run._post(args_for(rebuild=True), "2026-12", Prepared([classified()]), cats=None)

        assert rc == 1
        err = capsys.readouterr().err
        assert "已被重建清空" in err
        assert "--post" in err and "不要再加 --rebuild" in err

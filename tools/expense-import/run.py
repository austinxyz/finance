#!/usr/bin/env python3
"""Classify a month of bank statements into expense categories.

    python run.py 2026-08              # classify only — no network, no credentials
    python run.py 2026-08 --post       # reconcile the period into the database

Reads every CSV in ``~/finance-data/<period>/``, identifies each institution by
its header, classifies transactions against ``rules.toml``, and aggregates by
minor category. Writing is opt-in and guarded by three gates; without ``--post``
nothing leaves the machine.
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

from importer import aggregate, classify, load_rules, print_summary, write_review
from importer.apiclient import ApiError, CredentialsError, FinanceApiClient
from importer.discover import DiscoveryError, data_root, discover, period_dir
from importer.detail import details_from_classified
from importer.report import Categories, write_batch_preview
from importer.sources import SourceConfigError, load_sources
from importer.write import WriteBlocked, plan_write

HERE = Path(__file__).parent


def _force_utf8_stdout() -> None:
    """Windows consoles default to a legacy codepage that mangles Chinese output."""
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")


def build_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    ap.add_argument("period", help="记账期间 YYYY-MM，同时也是目录名")
    ap.add_argument("--root", help=f"CSV 根目录，默认 {data_root()}")
    ap.add_argument("--outdir", type=Path, default=HERE / "out", help="产出目录")
    ap.add_argument("--rules", type=Path, default=HERE / "rules.toml")
    ap.add_argument("--categories", type=Path, default=HERE / "categories.toml")
    ap.add_argument("--sources", type=Path, default=HERE / "sources.toml")

    ap.add_argument(
        "--post", action="store_true", help="写入数据库（默认只分类不写）"
    )
    ap.add_argument(
        "--rebuild",
        action="store_true",
        help="强制重建该期间的导入明细（会丢弃其上的手工改动，手工笔不受影响）",
    )
    gates = ap.add_argument_group(
        "闸门逃生舱",
        "默认三道闸门全部拒写。每个开关都会在控制台打印它放行了什么。",
    )
    gates.add_argument(
        "--allow-unknown", action="store_true", help="未分类交易归入「其他/未分类」"
    )
    gates.add_argument(
        "--allow-gaps", action="store_true", help="接受充值缺口带来的漏计"
    )
    gates.add_argument(
        "--allow-missing-sources", action="store_true", help="接受来源缺失"
    )
    return ap


def main(argv: list[str] | None = None) -> int:
    _force_utf8_stdout()
    args = build_parser().parse_args(argv)

    try:
        cats = Categories.load(args.categories)
        rules = load_rules(args.rules, valid_categories=cats.ids)
        declared = load_sources(args.sources)
        found = discover(period_dir(args.period, root=args.root))
    except (DiscoveryError, SourceConfigError, ValueError, FileNotFoundError) as exc:
        print(f"{exc}", file=sys.stderr)
        return 2

    for source in found.sources:
        suffix = f"，已过滤 {source.filtered_out} 笔非本期" if source.filtered_out else ""
        print(f"读取 {source.path.name}: {source.count} 笔  [{source.source}]{suffix}")
    if found.filtered_out:
        print(f"共过滤 {found.filtered_out} 笔非 {found.period} 交易（将在对应月份目录处理）")

    rows = classify(found.transactions, rules)

    args.outdir.mkdir(parents=True, exist_ok=True)
    review_path = args.outdir / f"review-{found.period}.csv"
    write_review(rows, cats, review_path)
    print_summary(rows, aggregate(rows), cats)
    print(f"\n明细核对: {review_path}")

    try:
        prepared = plan_write(
            rows=rows,
            declared_sources=declared,
            present_source_ids=found.covered_source_ids,
            allow_unknown=args.allow_unknown,
            allow_gaps=args.allow_gaps,
            allow_missing_sources=args.allow_missing_sources,
        )
    except WriteBlocked as exc:
        print(f"\n{exc}", file=sys.stderr)
        return 1

    _report_waivers(prepared)

    preview_path = args.outdir / f"batch-preview-{found.period}.json"
    write_batch_preview({found.period: prepared.totals}, cats, preview_path)
    print(f"导入预览: {preview_path}")

    if not args.post:
        if args.rebuild:
            # 静默忽略最糟：用户以为重建跑过了
            print(
                "\n--rebuild 需要与 --post 一起用（它要连数据库），本次未做任何改动。",
                file=sys.stderr,
            )
            return 1
        print("\n（未加 --post，未写入数据库）")
        return 0

    return _post(args, found.period, prepared, cats)


def _report_waivers(prepared) -> None:
    """Every escape hatch that fired says so — silence would defeat the gate."""
    if prepared.fold_summary.count:
        print(
            f"\n--allow-unknown: {prepared.fold_summary.count} 笔未分类共 "
            f"${prepared.fold_summary.total:,.2f} 已归入「其他/未分类」"
        )
    for target, amount in prepared.waived_gaps.items():
        print(f"--allow-gaps: {target} 充值 ${amount:,.2f} 无对应账单，这部分漏计")
    if prepared.waived_sources:
        print(f"--allow-missing-sources: 缺少 {', '.join(prepared.waived_sources)}，总额偏小")
    for source_id in prepared.manual_reminders:
        print(f"提示: {source_id} 无 CSV 导出，需在 ExpenseBatchUpdate 页手工补录")
    for source_id in prepared.pending_notices:
        print(f"提示: {source_id} 的解析器尚未实现，本月未覆盖")


def _post(args, period: str, prepared, cats: Categories) -> int:
    """推送逐笔明细。聚合由后端从明细重算，这里不再直接写月度金额。"""
    try:
        details = details_from_classified(prepared.rows)
    except ValueError as exc:
        print(f"\n写入失败: {exc}", file=sys.stderr)
        return 1

    try:
        client = FinanceApiClient.from_env()
        client.login()
        client.load_family_id()

        rebuilt = False
        if args.rebuild:
            if not _confirm_rebuild(client, period):
                return 1
            rebuilt = True

        try:
            response = client.push_details(period, details)
        except (ApiError, OSError) as exc:
            if rebuilt:
                # 重建已经把该期间清空了。不说这句的话，用户看到的是一个
                # 失败提示和一个空月份，不知道数据还能不能回来。
                print(
                    f"\n写入失败: {exc}\n"
                    f"注意：{period} 的导入明细已被重建清空，但本次推送没有成功。"
                    f"CSV 仍在原处，重跑 `python run.py {period} --post` 即可恢复"
                    f"（不要再加 --rebuild）。",
                    file=sys.stderr,
                )
                return 1
            raise
    except (CredentialsError, ApiError, OSError) as exc:
        # OSError 一并接住：网络层的超时不该以 traceback 的形式糊在用户脸上
        print(f"\n写入失败: {exc}", file=sys.stderr)
        return 1

    _report_detail_post(response, period, len(details))
    return 0


def _confirm_rebuild(client: FinanceApiClient, period: str) -> bool:
    """重建前把将丢弃的手工改动摆在用户面前，并要求逐字回显期间。

    不可撤销，而手工改动恰恰是用户花心思做出的判断 —— 不列出来就执行，
    等于让人闭着眼睛签字。
    """
    preview = client.rebuild_preview(period).get("data", {})
    losses = preview.get("losses", [])
    count = preview.get("manualEditCount", len(losses))

    print(f"\n强制重建 {period}：将删除该期间全部导入笔并从 CSV 重新导入。")
    print("无来源哈希的手工笔不在重建范围内，重建后仍在。")

    # 判断依据是服务端给的笔数，不是清单长度。两者不一致时（例如响应被截断）
    # 按长度判断会打印「没有手工改动」然后照样删掉它们。
    if count:
        print(f"\n以下 {count} 笔手工改动会永久丢失：")
        for row in losses:
            print(
                f"  {row.get('txnDate', '?')}  {row.get('description', '')}"
                f"  {row.get('amount', '')}"
            )
        if len(losses) != count:
            # 直接拒绝，而不是打印警告后照样问。重建不可撤销，而用户只看到
            # 其中一部分 —— 对着不全的清单签字和闭着眼睛签没区别。警告会淹在
            # 滚动的输出里，确认提示紧跟其后，照样会被一路敲过去。
            print(
                f"  （服务端报 {count} 笔，清单里只有 {len(losses)} 笔 —— "
                f"清单不完整，已取消。请到应用里核对后再决定）"
            )
            return False
    else:
        print("\n该期间没有手工改动，重建不会丢失任何人工判断。")

    try:
        typed = input(f"\n确认请重新输入期间 ({period})，其他任意键取消: ").strip()
    except EOFError:
        # 非交互式运行（CI、管道）时 input() 直接 EOF。默认取消 ——
        # 一个不可撤销的删除不该因为「没人能回答」而被当成同意。
        print("\n无法读取确认输入（非交互式运行），已取消。", file=sys.stderr)
        return False

    if typed != period:
        print("已取消，未做任何改动。")
        return False

    client.rebuild_period(period, count)
    print(f"已重建 {period}，接下来推送本次解析出的明细。")
    return True


def _report_detail_post(response: dict, period: str, pushed: int) -> None:
    data = response.get("data", {}) if isinstance(response, dict) else {}
    inserted = data.get("inserted", 0)
    updated = data.get("updated", 0)
    skipped = data.get("skipped", 0)
    removed = data.get("removed", 0)

    print(f"\n{period} 推送明细 {pushed} 笔：新增 {inserted}，更新 {updated}。")

    if removed:
        # 规则改动把某些交易改判成非开支之后，它们从 CSV 侧消失，服务端一并
        # 清掉。这里要说一声 —— 否则月度金额变小了，没人知道是为什么。
        print(f"清除 {removed} 笔已不在 CSV 中的旧明细（规则改动使它们不再算开支）。")

    if skipped:
        # 跳过数只有服务端知道 —— 哪些笔被人改过记在库里
        print(f"跳过 {skipped} 笔手工改动（保留库中改后的版本，未被 CSV 覆盖）：")
        for row in data.get("skippedRows", []):
            print(f"  {row.get('description', '')}  (id={row.get('id')})")
        print("要让 CSV 覆盖这些笔，用 --rebuild 重建整个期间。")


def _report_post(result, plan, period: str, cats: Categories) -> None:
    """Say what the write did, and what it deliberately left alone.

    Kept separate from the request handling so it can be exercised directly —
    a reporting bug surfaces only after a real write has already landed, which
    is the worst moment to discover one.
    """
    print(f"\n已写入 {period}:")
    for cid in result.posted_categories:
        print(f"  写入  {cats.major(cid)}/{cats.minor(cid)}  ${plan.to_post[cid]:,.2f}")
    if not result.posted_categories:
        print("  无变化（库中状态已与本地聚合一致）")
    if result.preserved:
        print(f"  保留  {len(result.preserved)} 条非 USD 记录未触碰")

    if not result.stale:
        return

    total = sum(r.amount for r in result.stale)
    print(f"\n{'!' * 62}")
    print(f"以下 {len(result.stale)} 个小类已不在本月聚合中，但库里还有记录，共 ${total:,.2f}")
    print(f"{'!' * 62}")
    for record in result.stale:
        cid = record.minor_category_id
        print(f"  {cats.major(cid)}/{cats.minor(cid)}  ${record.amount:,.2f}  (id={record.id})")
    print(
        "本工具不执行删除 —— 后端对本家庭开启了 is_protected，"
        "禁止删除资产/负债/收入/支出记录。\n"
        "请到 ExpenseBatchUpdate 页把这些小类清零，或直接删除对应记录。"
    )


if __name__ == "__main__":
    raise SystemExit(main())

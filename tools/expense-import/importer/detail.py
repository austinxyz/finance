"""把分类后的交易变成可推送的明细行。

与聚合推送的根本区别是**身份**。聚合按 `(期间, 小类, 币种)` 去重 —— 一个月
一个小类只有一行，重跑覆盖即可。明细没有这样的天然键：银行的 CSV 不给流水号，
同一天在同一家店刷同样的钱是真实存在的。所以身份只能由内容算出来，再加上
一个序号把同值的笔区分开。

序号必须在**这里**算，不能交给服务端：服务端看不到文件，只能按入库顺序编号，
而重新下载的 CSV 行序不保证稳定 —— 按入库顺序编号时，一次部分重导就会产生
重复行，正是去重要防的那件事。

序号的作用域是**单个文件**，不是整个期间。关键的场景是两份**重叠**的导出：
下了 10/1–10/31，后来又下了 10/15–11/15，于是同一笔交易在两个文件里各出现
一次。按文件编号时两边都是 1，身份相同，去重把它们合成一条；按期间编号会变成
1 和 2，两条不同身份双双入库，当月金额直接翻倍。

重叠导出是一次导入之内就会发生的事，所以这个作用域不能放宽。
"""

from __future__ import annotations

import hashlib
from collections import defaultdict
from decimal import Decimal

from .models import Action, Classified, Txn

# 分隔符取一个不会出现在任何字段里的控制字符。用逗号之类的可见字符时，
# "A,B" + "C" 和 "A" + "B,C" 会算出同一个哈希。
_SEP = "\x1f"


def detail_identity(txn: Txn) -> str:
    """一笔交易的内容哈希。

    取 `来源 + 账号 + 交易日期 + 金额 + 原始摘要`。金额按原样取字符串 ——
    把 Decimal 格式化成浮点会让 84.12 和 84.120 算出不同的值。
    """
    parts = [
        txn.source,
        txn.account,
        txn.txn_date.isoformat(),
        str(txn.amount),
        txn.description,
    ]
    return hashlib.sha256(_SEP.join(parts).encode("utf-8")).hexdigest()


def prepare_details(txns: list[Txn]) -> list[dict]:
    """把交易列成推送给后端的明细载荷。

    保持传入顺序 —— 序号就是按这个顺序编的，而这个顺序是文件内的出现顺序。

    金额翻符号：机构的约定是「负数是花出去」，而系统里开支记正数。退款因此
    变成负数，这是对的 —— 它在小类内对冲，正是月度数字算得准的前提。
    """
    # 计数键带上文件：同一笔交易出现在两份重叠的导出里时，两边都从 1 起，
    # 身份因此相同，去重会把它们合成一条。
    seen: dict[tuple[str, str], int] = defaultdict(int)
    rows: list[dict] = []

    for txn in txns:
        source_hash = detail_identity(txn)
        key = (txn.source_file, source_hash)
        seen[key] += 1

        rows.append(
            {
                "txnDate": txn.txn_date.isoformat(),
                # 服务端会用它推出大类，所以这里不带 majorCategoryId ——
                # 小类到大类的映射是服务端的事实。
                "minorCategoryId": None,
                "amount": str(-txn.amount),
                "currency": txn.currency,
                "source": txn.source,
                "account": txn.account,
                "description": txn.description,
                "rawType": txn.raw_type,
                "sourceHash": source_hash,
                "occurrence": seen[key],
            }
        )

    return rows


def details_from_classified(rows: list[Classified]) -> list[dict]:
    """把分类结果里的开支笔变成明细载荷。

    只取 ``Action.EXPENSE``。review CSV 里每一笔都在（收入、转账、充值、忽略、
    未分类），但只有开支该进明细 —— 别的进来就会把月度总额算大。

    ``action=EXPENSE`` 却没有小类是矛盾状态，这里报错而不是跳过：跳过的话
    月度总额会比 review CSV 少一笔，而两边都不会说一声。
    """
    expenses: list[Classified] = []
    for row in rows:
        if row.action is not Action.EXPENSE:
            continue
        if row.minor_category_id is None:
            raise ValueError(
                f"开支笔缺小类，无法推送: {row.txn.txn_date} {row.txn.description} "
                f"{row.txn.amount}"
            )
        expenses.append(row)

    payloads = prepare_details([row.txn for row in expenses])
    for payload, row in zip(payloads, expenses):
        payload["minorCategoryId"] = row.minor_category_id
    return payloads

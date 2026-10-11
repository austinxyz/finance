"""Bank of America checking activity, space-aligned text report.

BOA offers the same activity as CSV (see ``boa_checking``) or as this text
report. Same institution, same columns, same sign convention — only the
delimiter differs, so it registers under the **same source id**. The
missing-source gate identifies an institution; a second id would make a month
whose BOA arrived as .txt look like a month with no BOA at all.

Fields are separated by runs of spaces, and descriptions contain single spaces
of their own (``Zelle payment to SAMPLE VENDOR``). Splitting on whitespace
would shred them, and column offsets drift with the width of the longest
description, so neither works. What is reliable is the tail: every transaction
row ends with an amount and a running balance. Anchoring on those two money
tokens leaves the description as whatever sits between the date and them.
"""

from __future__ import annotations

import re

from ..models import Txn
from .base import register
from .boa_checking import BoaCheckingParser

#: Date, description, amount, running balance. The two trailing money tokens are
#: what makes a line a transaction: the opening-balance row carries a date and a
#: running balance but no amount, and fails this pattern — which is the point.
#: A parser keyed on "line starts with a date" would turn that row into a
#: transaction worth the entire account balance.
_ROW = re.compile(
    r"^(\d{2}/\d{2}/\d{4})"      # date
    r"\s{2,}(.*?)"               # description, lazy so the tail wins
    r"\s{2,}(-?[\d,]+\.\d{2})"   # amount
    r"\s{2,}(-?[\d,]+\.\d{2})\s*$"  # running balance, discarded
)

#: Header fields in order, as a 2+-space-separated run. Requiring the wide gaps
#: is what stops this parser claiming the CSV variant, whose header line is
#: comma-separated and would otherwise read as one unsplit field.
_HEADER = re.compile(
    r"Date\s{2,}Description\s{2,}Amount\s{2,}Running Bal\.", re.IGNORECASE
)

#: The summary block is 5 lines plus blanks; scan a little past it.
_HEADER_SEARCH_ROWS = 12


@register
class BoaCheckingTxtParser(BoaCheckingParser):
    source = "boa_checking"

    @classmethod
    def locate_header(cls, path) -> int | None:
        if path.suffix.lower() == ".csv":
            return None
        try:
            lines = path.read_text(encoding="utf-8-sig").splitlines()
        except UnicodeDecodeError:
            return None
        for index, line in enumerate(lines[:_HEADER_SEARCH_ROWS]):
            if _HEADER.search(line):
                return index
        return None

    def parse(self, path) -> list[Txn]:
        account = self.account_label(path)
        header_row = self.locate_header(path)
        if header_row is None:
            raise ValueError(f"{path.name}: 找不到 {self.source} 的表头")

        out: list[Txn] = []
        lines = path.read_text(encoding="utf-8-sig").splitlines()
        for line in lines[header_row + 1 :]:
            match = _ROW.match(line)
            if match is None:
                # Blank lines, the opening-balance row, any trailing footer.
                continue
            raw_date, description, amount, _running = match.groups()
            txn = self.parse_row(
                {
                    "Date": raw_date,
                    "Description": " ".join(description.split()),
                    "Amount": amount,
                },
                account,
            )
            if txn is not None:
                out.append(txn)
        return out

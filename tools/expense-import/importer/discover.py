"""Directory-driven source discovery.

One directory per accounting period: ``~/finance-data/2026-08/``. Drop each
institution's CSV in and the period is read off the directory name — no file
list, no ``--period`` flag.

Statements routinely spill past the period they were exported for (a file pulled
on Sep 6 carries early-September rows). Those transactions are attributed by
their own date, filtered out here, and **counted** — a silently dropped
transaction looks identical to one that was never exported.
"""

from __future__ import annotations

import os
import re
from dataclasses import dataclass, field, replace
from pathlib import Path

from .models import Txn
from .parsers import parser_for

#: Directory names are the accounting period itself.
_PERIOD_RE = re.compile(r"^(\d{4})-(\d{2})$")

#: Extensions discover will hand to a parser. BOA exports checking activity as
#: either CSV or a space-aligned .txt, so extension alone does not identify a
#: format — the parser registry still sniffs the header.
_PARSEABLE_SUFFIXES = {".csv", ".txt"}

#: Optional file declaring which sources had no activity this period. One
#: source id per line; ``#`` starts a comment. It lives in the period directory
#: beside the statements, because that is where the evidence for the claim is.
NO_ACTIVITY_FILE = "NO-ACTIVITY"

#: Environment variable overriding where the statement directories live.
DEFAULT_DATA_ROOT_ENV = "FINANCE_DATA_ROOT"

#: Default location — deliberately outside the repository. Statements carry
#: account numbers, balances and merchant names; keeping them out of the working
#: tree means no .gitignore mistake or forced add can commit them.
DEFAULT_DATA_ROOT = Path.home() / "finance-data"


class DiscoveryError(Exception):
    """Raised when a directory cannot be turned into a clean set of transactions."""


@dataclass(frozen=True)
class SourceResult:
    """One CSV file's contribution to the period."""

    source: str          # parser id, e.g. "chase_checking"
    path: Path
    count: int           # transactions kept (in period)
    filtered_out: int    # transactions dropped (out of period)


@dataclass(frozen=True)
class DiscoveryResult:
    period: str
    sources: list[SourceResult] = field(default_factory=list)
    transactions: list[Txn] = field(default_factory=list)
    filtered_out: int = 0

    #: Files in the directory this tool cannot read — a PDF statement, a stray
    #: note. Reported rather than dropped: "the source is absent" and "the
    #: source is sitting right there in a format I cannot parse" need different
    #: fixes, and rendering them identically sends you looking for a statement
    #: you already downloaded.
    ignored: list[Path] = field(default_factory=list)

    #: Sources declared to have had no activity this period, via NO-ACTIVITY.
    #: Deliberately **not** merged into ``source_ids``: both satisfy the
    #: missing-source gate, but only one actually contributed transactions, and
    #: folding them together would let a dead source look alive for as long as
    #: someone keeps writing its name in that file.
    declared_empty: set[str] = field(default_factory=set)

    @property
    def covered_source_ids(self) -> set[str]:
        """What the missing-source gate should treat as accounted for."""
        return self.source_ids | self.declared_empty

    @property
    def source_ids(self) -> set[str]:
        """Parser ids present in this directory — what the source gate checks against."""
        return {s.source for s in self.sources}


def data_root(override: str | Path | None = None) -> Path:
    """Where the per-period statement directories live.

    Precedence: explicit override (CLI) → ``FINANCE_DATA_ROOT`` → the default
    outside the repo.
    """
    if override is not None:
        return Path(override)
    from_env = os.environ.get(DEFAULT_DATA_ROOT_ENV)
    if from_env:
        return Path(from_env)
    return DEFAULT_DATA_ROOT


def period_dir(period: str, root: str | Path | None = None) -> Path:
    """Directory holding ``period``'s statements, e.g. ``~/finance-data/2026-08``."""
    return data_root(root) / period_from_dirname(period)


def period_from_dirname(name: str) -> str:
    """Validate and return a ``YYYY-MM`` period read from a directory name."""
    match = _PERIOD_RE.match(name)
    if not match:
        raise DiscoveryError(
            f"目录名 {name!r} 不是有效期间，期望 YYYY-MM 格式（如 2026-08）"
        )
    month = int(match.group(2))
    if not 1 <= month <= 12:
        raise DiscoveryError(
            f"目录名 {name!r} 的月份 {month:02d} 无效，期望 YYYY-MM 格式，月份为 01-12"
        )
    return name


def _read_no_activity(directory: Path) -> set[str]:
    """Source ids declared to have had no activity, from ``NO-ACTIVITY``.

    An unrecognised id is an error rather than a no-op. Silently ignoring one
    would leave the gate still reporting that source missing, and the natural
    reading of that is "the marker file does not work" — sending you to debug
    the tool instead of the typo.
    """
    from .parsers.base import registered_sources

    path = directory / NO_ACTIVITY_FILE
    if not path.is_file():
        return set()

    known = registered_sources()
    declared: set[str] = set()
    for lineno, raw in enumerate(path.read_text(encoding="utf-8-sig").splitlines(), 1):
        line = raw.split("#", 1)[0].strip()
        if not line:
            continue
        if line not in known:
            raise DiscoveryError(
                f"{path}:{lineno} 声明了未知来源 {line!r}\n"
                f"已注册的来源: {', '.join(sorted(known))}"
            )
        declared.add(line)
    return declared


def discover(directory: Path) -> DiscoveryResult:
    """Parse every CSV in ``directory``, keeping only transactions in its period.

    Raises DiscoveryError — never creates the directory, never guesses a parser.
    """
    directory = Path(directory)
    if not directory.is_dir():
        raise DiscoveryError(
            f"目录不存在: {directory}\n"
            f"请先创建该目录并放入当月各家 CSV（本工具不会自动创建）"
        )

    period = period_from_dirname(directory.name)

    files = sorted(
        p for p in directory.iterdir() if p.is_file() and p.name != NO_ACTIVITY_FILE
    )
    declared_empty = _read_no_activity(directory)
    csv_paths = [p for p in files if p.suffix.lower() in _PARSEABLE_SUFFIXES]
    ignored = [p for p in files if p.suffix.lower() not in _PARSEABLE_SUFFIXES]
    if not csv_paths:
        detail = ""
        if ignored:
            names = ", ".join(p.name for p in ignored)
            detail = f"\n目录里有本工具读不了的文件: {names}"
        raise DiscoveryError(f"目录 {directory} 下没有可解析的账单文件{detail}")

    sources: list[SourceResult] = []
    kept: list[Txn] = []
    for path in csv_paths:
        try:
            parser = parser_for(path)
        except ValueError as exc:
            # A .csv sitting in a period directory is unambiguously meant to be
            # a statement, so failing to parse one is fatal: parser_for's
            # message names the file, its header and the registered parsers —
            # the diagnostics needed to add one.
            if path.suffix.lower() == ".csv":
                raise DiscoveryError(str(exc)) from exc
            # A .txt is ambiguous — BOA exports checking activity as one, but so
            # does any stray note. Report it instead of either crashing the
            # month over a readme or, worse, dropping a statement in silence.
            ignored.append(path)
            continue

        parsed = parser.parse(path)
        # 盖上文件名：明细去重的序号按文件计数，解析之后就无从知道一笔来自哪里。
        parsed = [replace(t, source_file=path.name) for t in parsed]
        in_period = [t for t in parsed if t.period == period]
        sources.append(
            SourceResult(
                source=parser.source,
                path=path,
                count=len(in_period),
                filtered_out=len(parsed) - len(in_period),
            )
        )
        kept.extend(in_period)

    return DiscoveryResult(
        period=period,
        sources=sources,
        transactions=kept,
        filtered_out=sum(s.filtered_out for s in sources),
        ignored=ignored,
        declared_empty=declared_empty,
    )

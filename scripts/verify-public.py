#!/usr/bin/env python3
"""verify-public: check from outside that an address of the app is behind the password.

    python scripts/verify-public.py <address>

The address is the one to check (the public one, or a LAN one that goes through the proxy), without any
credentials in it. The user name and the password come from the environment (PUBLIC_USER and PUBLIC_PASSWORD)
or are asked for; they are never taken from the command line, never put in the address and never printed.

It checks, for a list of paths: 401 without credentials, 401 with wrong ones; then 200 for `/` and not 401
for the other paths with the right ones; and that the response to `/` carries the headers that keep the site
out of search engines. It exits 0 only if every check passes.

It cannot see what is outside the connection: that the tunnel has one public hostname only, that the router
does not forward the LAN port, that HTTPS only is on. `docs/public-access.md` has the list to check by hand.
Standard library only.
"""
from __future__ import annotations

import argparse
import base64
import getpass
import http.client
import os
import sys
import urllib.error
import urllib.request
from urllib.parse import urlsplit

# 首页、SPA 的一个路由、API（登录端点本身）、静态资源。
# API 必须在清单里：密码层只要在某个 location 里被关掉，最可能被关的就是 /api/。
PATHS = ("/", "/analysis/expense-detail", "/api/auth/login", "/api/family/default", "/assets/probe.js")
HEADERS = {
    "X-Robots-Tag": "noindex",
    "X-Content-Type-Options": "nosniff",
    "Referrer-Policy": "no-referrer",
}
TIMEOUT = 20
BODY = 2048
# 不伪装浏览器：一个说清自己是谁的 UA。被上游的 bot 规则挡住时，该在上游放行它，
# 而不是在这里假装成别的东西 —— 核验工具骗过了防护，核验的就不再是真实路径。
USER_AGENT = "finance-verify-public/1.0 (+docs/public-access.md)"


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):  # a redirect is an answer, not something to follow
        return None


def _basic(user: str, password: str) -> str:
    return "Basic " + base64.b64encode(f"{user}:{password}".encode("utf8")).decode("ascii")


def fetch(base: str, path: str, authorization: str | None) -> tuple[int | None, dict[str, str], bytes, str]:
    """The status, headers, body and the reason nothing answered (empty when something did)."""
    request = urllib.request.Request(base + path, method="GET")
    request.add_header("User-Agent", USER_AGENT)
    if authorization:
        request.add_header("Authorization", authorization)
    opener = urllib.request.build_opener(_NoRedirect)
    try:
        with opener.open(request, timeout=TIMEOUT) as response:
            return response.status, {k.lower(): v for k, v in response.headers.items()}, response.read(BODY), ""
    except urllib.error.HTTPError as error:
        return error.code, {k.lower(): v for k, v in error.headers.items()}, error.read(BODY), ""
    except (urllib.error.URLError, OSError, ValueError, http.client.HTTPException) as error:
        return None, {}, b"", f"{type(error).__name__}: {error}"


def preflight(base: str) -> str:
    """Empty when the address is answered by the proxy; otherwise why it is not worth checking.

    Without this the checks below report a password failure for every path whenever something in front of
    the proxy -- no route, no tunnel, a Cloudflare rule -- answered instead of it. Those lines name a
    question that was never put to nginx, so they are not failures, they are fiction. The first real event
    of a run is this one request, and if it did not reach the proxy the only honest output is why.
    """
    status, _, body, reason = fetch(base, "/", None)
    if status is None:
        return f"没有连上 {base} —— {reason}"
    if status in (200, 401):
        return ""
    note = " ".join(body.decode("utf8", "replace").split())[:120]
    return f"{base}/ 回的是 {status}，不是代理的 401 —— 请求没到 nginx" + (f"（{note}）" if note else "")


def credentials() -> tuple[str, str]:
    user = os.environ.get("PUBLIC_USER") or input("user: ")
    password = os.environ.get("PUBLIC_PASSWORD") or getpass.getpass("password: ")
    return user, password


def checks(base: str, user: str, password: str) -> list[tuple[bool, str]]:
    right = _basic(user, password)
    wrong = _basic(user, password + "-wrong")
    results: list[tuple[bool, str]] = []
    for path in PATHS:
        status, *_ = fetch(base, path, None)
        results.append((status == 401, f"{path} without credentials answers 401"))
        status, *_ = fetch(base, path, wrong)
        results.append((status == 401, f"{path} with wrong credentials answers 401"))
    home_status, home_headers = None, {}
    for path in PATHS:
        status, headers, _, _ = fetch(base, path, right)
        if path == "/":
            home_status, home_headers = status, headers
            results.append((status == 200, "/ with the right credentials answers 200"))
        else:
            results.append(
                (status is not None and status not in (401, 403), f"{path} with the right credentials is not refused")
            )
    for name, needle in HEADERS.items():
        ok = home_status == 200 and needle in home_headers.get(name.lower(), "").lower()
        results.append((ok, f"the response to / has the header {name}"))
    return results


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Check that an address of the app is behind the password.")
    parser.add_argument("address", help="the address to check, without credentials")
    args, extra = parser.parse_known_args(argv)
    if extra:
        # Not echoed: it may be a password.
        print("verify-public: unexpected arguments; credentials are never taken from the command line", file=sys.stderr)
        return 2

    try:
        parts = urlsplit(args.address)
    except ValueError:
        print("verify-public: the address is not valid", file=sys.stderr)
        return 2
    if parts.scheme not in ("http", "https") or not parts.hostname:
        print("verify-public: the address must be an http or https address", file=sys.stderr)
        return 2
    if parts.username is not None or parts.password is not None or "@" in parts.netloc:
        print("verify-public: the address must not contain credentials", file=sys.stderr)
        return 2
    base = f"{parts.scheme}://{parts.netloc}"

    try:
        user, password = credentials()
    except (EOFError, KeyboardInterrupt):
        print("verify-public: no credentials (set PUBLIC_USER and PUBLIC_PASSWORD, or answer the prompts)", file=sys.stderr)
        return 2
    blocked = preflight(base)
    if blocked:
        print(f"verify-public: {blocked}", file=sys.stderr)
        print("verify-public: 一项都没查 —— 先让这个地址能到代理，再跑一遍", file=sys.stderr)
        return 2
    results = checks(base, user, password)
    for ok, label in results:
        print(f"{'PASS' if ok else 'FAIL'} {label}")
    failed = sum(1 for ok, _ in results if not ok)
    print(f"{len(results) - failed} passed, {failed} failed")
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())

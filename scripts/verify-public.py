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


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):  # a redirect is an answer, not something to follow
        return None


def _basic(user: str, password: str) -> str:
    return "Basic " + base64.b64encode(f"{user}:{password}".encode("utf8")).decode("ascii")


def fetch(base: str, path: str, authorization: str | None) -> tuple[int | None, dict[str, str]]:
    """The status and the headers of a GET, or (None, {}) when nothing answered."""
    request = urllib.request.Request(base + path, method="GET")
    if authorization:
        request.add_header("Authorization", authorization)
    opener = urllib.request.build_opener(_NoRedirect)
    try:
        with opener.open(request, timeout=TIMEOUT) as response:
            return response.status, {k.lower(): v for k, v in response.headers.items()}
    except urllib.error.HTTPError as error:
        return error.code, {k.lower(): v for k, v in error.headers.items()}
    except (urllib.error.URLError, OSError, ValueError, http.client.HTTPException):
        return None, {}


def credentials() -> tuple[str, str]:
    user = os.environ.get("PUBLIC_USER") or input("user: ")
    password = os.environ.get("PUBLIC_PASSWORD") or getpass.getpass("password: ")
    return user, password


def checks(base: str, user: str, password: str) -> list[tuple[bool, str]]:
    right = _basic(user, password)
    wrong = _basic(user, password + "-wrong")
    results: list[tuple[bool, str]] = []
    for path in PATHS:
        status, _ = fetch(base, path, None)
        results.append((status == 401, f"{path} without credentials answers 401"))
        status, _ = fetch(base, path, wrong)
        results.append((status == 401, f"{path} with wrong credentials answers 401"))
    home_status, home_headers = None, {}
    for path in PATHS:
        status, headers = fetch(base, path, right)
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
    results = checks(base, user, password)
    for ok, label in results:
        print(f"{'PASS' if ok else 'FAIL'} {label}")
    failed = sum(1 for ok, _ in results if not ok)
    print(f"{len(results) - failed} passed, {failed} failed")
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())

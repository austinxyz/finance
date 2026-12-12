#!/usr/bin/env python3
"""make-htpasswd: make the password file for the proxy of the public entrance.

    python scripts/make-htpasswd.py <path-of-the-new-file> [--user NAME] [--force]

It makes a random password (24 letters and digits), shows it once on the terminal and writes one line
`user:{SSHA}hash` to the file: the password itself is never written. `{SSHA}` is a salted SHA-1, which nginx
reads (Windows has no `crypt`, and a 24 character random password does not depend on a slow hash). Put the file
outside any folder that is synchronised or committed, and give its path as PUBLIC_HTPASSWD_FILE on the NAS.
It will not replace a file that exists unless you pass --force. Standard library only.
"""
from __future__ import annotations

import argparse
import base64
import hashlib
import os
import re
import secrets
import string
import sys
from pathlib import Path

PASSWORD_LENGTH = 24
SALT_BYTES = 16
USER_PATTERN = re.compile(r"[A-Za-z0-9._-]{1,32}")
ALPHABET = string.ascii_letters + string.digits


def make_password() -> str:
    return "".join(secrets.choice(ALPHABET) for _ in range(PASSWORD_LENGTH))


def ssha_line(user: str, password: str, salt: bytes | None = None) -> str:
    """`user:{SSHA}` and base64 of SHA1(password + salt) followed by the salt, which is what nginx checks."""
    salt = secrets.token_bytes(SALT_BYTES) if salt is None else salt
    digest = hashlib.sha1(password.encode("utf8") + salt).digest()
    return f"{user}:{{SSHA}}" + base64.b64encode(digest + salt).decode("ascii")


def _refusal(message: str) -> int:
    print(f"make-htpasswd: {message}", file=sys.stderr)
    return 2


def _write(target: Path, line: str, force: bool) -> None:
    data = (line + "\n").encode("ascii")
    if not force:
        # "x" fails if the file appeared since the check: never replace what the user did not agree to replace.
        with open(target, "xb") as handle:
            handle.write(data)
        return
    temporary = target.with_name(target.name + ".new")
    with open(temporary, "wb") as handle:
        handle.write(data)
    os.replace(temporary, target)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Make the password file for the proxy of the public entrance.")
    parser.add_argument("path", help="where to write the new file (outside any synchronised or committed folder)")
    parser.add_argument("--user", default="owner", help="the user name (letters, digits, . _ -, at most 32)")
    parser.add_argument("--force", action="store_true", help="replace the file if it exists")
    args = parser.parse_args(argv)

    if not USER_PATTERN.fullmatch(args.user):
        return _refusal("the user name must be 1 to 32 of letters, digits, '.', '_' or '-'")
    target = Path(args.path)
    if target.is_dir():
        return _refusal("the path is a directory")
    if not target.parent.is_dir():
        return _refusal("the folder of the path does not exist")
    if target.exists() and not args.force:
        return _refusal("the file exists; nothing was changed (use --force to replace it)")

    password = make_password()
    try:
        _write(target, ssha_line(args.user, password), args.force)
    except OSError as error:
        return _refusal(f"could not write the file ({error.strerror or 'error'})")
    print(f"wrote {target}")
    print(f"user: {args.user}")
    print(f"password: {password}")
    print("The password is shown only now and is not in the file. Keep it in your password manager.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

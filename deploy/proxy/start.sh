#!/bin/sh
# Start the proxy only when there is a usable password file, otherwise stop.
#
# The compose file mounts the password file read-only at /run/htpasswd/source. If the host path does not
# exist Docker creates a directory there, and an empty or broken file would leave nginx with nothing to
# check against. In every such case this script exits with an error and nginx never runs: the proxy must
# not come up without the password.
#
# The file is copied (not used in place) because a file made over a network share can have an owner and a
# mode the nginx worker cannot read; this script runs as root and gives the copy to the nginx group, mode 640.
set -eu

SOURCE="${HTPASSWD_SOURCE:-/run/htpasswd/source}"
TARGET="${HTPASSWD_TARGET:-/etc/nginx/.htpasswd}"
GROUP="${HTPASSWD_GROUP:-nginx}"
NGINX="${NGINX_CMD:-nginx}"

fail() {
    echo "proxy: $1" >&2
    exit 1
}

[ -e "$SOURCE" ] || fail "the password file is missing (set PUBLIC_HTPASSWD_FILE to a file on the host)"
[ ! -d "$SOURCE" ] || fail "the password file path is a directory (the host path does not exist)"
[ -f "$SOURCE" ] || fail "the password file is not a regular file (is PUBLIC_HTPASSWD_FILE set to a file?)"
[ -s "$SOURCE" ] || fail "the password file is empty"

# Windows line endings come out of files made on the local machine; nginx wants plain ones.
TMP="$(mktemp)"
trap 'rm -f "$TMP"' EXIT
tr -d '\r' < "$SOURCE" > "$TMP"

# At least one line of the form user:hash (a comment line does not count).
grep -Eq '^[^#:[:space:]][^:[:space:]]*:[^[:space:]]+' "$TMP" || fail "the password file has no user:hash line"

cp "$TMP" "$TARGET"
chown "root:$GROUP" "$TARGET"
chmod 640 "$TARGET"
# exec replaces this shell, so the EXIT trap would not run: remove the temporary copy of the hash now.
rm -f "$TMP"

exec "$NGINX" -g "daemon off;"

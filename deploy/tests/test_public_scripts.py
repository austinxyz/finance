"""公网入口的两个脚本：生成密码文件、从外面验证确实在密码后面。"""
import base64
import hashlib
import os
import re
import subprocess
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
MAKE = ROOT / "scripts" / "make-htpasswd.py"
VERIFY = ROOT / "scripts" / "verify-public.py"
STDLIB = {"argparse", "base64", "getpass", "hashlib", "http", "os", "re", "secrets", "string", "sys", "urllib", "pathlib", "__future__", "typing", "socket", "ssl"}


def run(script, *args, env=None, stdin=None):
    import os

    environment = {"PATH": os.environ.get("PATH", ""), "PYTHONIOENCODING": "utf-8"}
    # Windows 的 Winsock 要 SystemRoot 才能加载服务提供者；少了它，子进程里每一次
    # 连接都是 WinError 10106。脚本以前把连不上咽掉，于是这些用例在 Windows 上
    # 全绿而一个请求都没发出去 —— 绿的是「什么都没发生」。
    for name in ("SystemRoot", "SystemDrive", "COMSPEC"):
        if os.environ.get(name):
            environment[name] = os.environ[name]
    environment.update(env or {})
    return subprocess.run(
        [sys.executable, "-I", str(script), *args],
        capture_output=True, text=True, env=environment, input=stdin, timeout=60,
    )


def imports_of(path):
    source = path.read_text(encoding="utf8")
    return {line.split()[1].split(".")[0] for line in source.splitlines() if line.startswith(("import ", "from "))}


@pytest.mark.parametrize("script", [MAKE, VERIFY])
def test_the_scripts_use_only_the_standard_library(script):
    assert imports_of(script) <= STDLIB


# --- make-htpasswd.py ---------------------------------------------------------


def nginx_accepts(line, password):
    """What nginx does with a {SSHA} entry: the first 20 bytes are SHA1(password + salt), the rest is the salt."""
    user, _, stored = line.partition(":")
    assert stored.startswith("{SSHA}")
    raw = base64.b64decode(stored[len("{SSHA}"):], validate=True)
    digest, salt = raw[:20], raw[20:]
    return len(salt) >= 8 and hashlib.sha1(password.encode() + salt).digest() == digest


def password_of(result):
    found = re.findall(r"^password: (\S+)$", result.stdout, re.M)
    assert len(found) == 1, result.stdout
    return found[0]


def test_a_new_file_has_one_line_that_checks_against_the_printed_password(tmp_path):
    target = tmp_path / "htpasswd"
    result = run(MAKE, str(target))
    assert result.returncode == 0, result.stderr
    password = password_of(result)
    lines = target.read_bytes().decode("utf8").split("\n")
    assert lines[-1] == "" and len(lines) == 2
    assert b"\r" not in target.read_bytes()
    assert lines[0].startswith("owner:{SSHA}")
    assert nginx_accepts(lines[0], password)
    assert not nginx_accepts(lines[0], password + "x")


def test_the_password_is_long_random_shown_once_and_never_written(tmp_path):
    first = run(MAKE, str(tmp_path / "a"))
    second = run(MAKE, str(tmp_path / "b"))
    one, two = password_of(first), password_of(second)
    assert len(one) >= 20 and len(two) >= 20 and one != two
    assert (first.stdout + first.stderr).count(one) == 1
    assert one not in (tmp_path / "a").read_text(encoding="utf8")


def test_the_salt_differs_between_runs(tmp_path):
    run(MAKE, str(tmp_path / "a"))
    run(MAKE, str(tmp_path / "b"))
    assert (tmp_path / "a").read_text() != (tmp_path / "b").read_text()


def test_the_user_can_be_chosen(tmp_path):
    target = tmp_path / "htpasswd"
    assert run(MAKE, str(target), "--user", "alice").returncode == 0
    assert target.read_text(encoding="utf8").startswith("alice:{SSHA}")


@pytest.mark.parametrize("user", ["", "a:b", "a b", "a" * 33, "tab\there", "line\nbreak", "ü"])
def test_a_bad_user_name_is_refused_and_nothing_is_written(tmp_path, user):
    target = tmp_path / "htpasswd"
    result = run(MAKE, str(target), "--user", user)
    assert result.returncode != 0 and not target.exists()
    assert "password:" not in result.stdout


def test_an_existing_file_is_refused_and_unchanged_unless_forced(tmp_path):
    target = tmp_path / "htpasswd"
    target.write_text("old:{SSHA}keep\n", encoding="utf8")
    refused = run(MAKE, str(target))
    assert refused.returncode != 0 and target.read_text(encoding="utf8") == "old:{SSHA}keep\n"
    assert "password:" not in refused.stdout
    forced = run(MAKE, str(target), "--force")
    assert forced.returncode == 0
    assert nginx_accepts(target.read_text(encoding="utf8").splitlines()[0], password_of(forced))


def test_a_directory_or_a_missing_parent_is_refused(tmp_path):
    assert run(MAKE, str(tmp_path)).returncode != 0
    assert run(MAKE, str(tmp_path / "no-such-dir" / "htpasswd")).returncode != 0


# --- verify-public.py ---------------------------------------------------------

# 这几条只在类 Unix 上有意义。在 Windows 上红不是代码的问题：
#   - start.sh 的 chown：Windows 的 git-bash 没有 root 用户
#   - getpass：Windows 从控制台读，不从 stdin 读，所以喂不进密码
#   - 本地 HTTP 测试服务器在 Windows 上会卡住
# 跳过 = 这些行为**在这台机器上没有被验证**。镜像跑的是 Linux，所以
# 真正该信的是 Linux 上的那一次运行；在 Windows 上看到全绿不等于验过了。
_UNIX_ONLY = pytest.mark.skipif(
    os.name == "nt",
    reason="仅限类 Unix：Windows 没有 root 用户，getpass 不读 stdin（镜像内行为未在此验证）",
)

USER, PASSWORD = "owner", "correct-horse-battery-staple-9"
GOOD_HEADERS = {"X-Robots-Tag": "noindex, nofollow", "X-Content-Type-Options": "nosniff", "Referrer-Policy": "no-referrer"}


def server(*, open_paths=(), accept_any_password=False, drop_header=None):
    expected = "Basic " + base64.b64encode(f"{USER}:{PASSWORD}".encode()).decode()

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            given = self.headers.get("Authorization", "")
            allowed = self.path in open_paths or given == expected or (accept_any_password and given.startswith("Basic "))
            self.send_response(200 if allowed else 401)
            if not allowed:
                self.send_header("WWW-Authenticate", 'Basic realm="x"')
            for name, value in GOOD_HEADERS.items():
                if name != drop_header:
                    self.send_header(name, value)
            self.send_header("Content-Length", "2")
            self.end_headers()
            self.wfile.write(b"ok")

        def log_message(self, *args):
            pass

    httpd = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd


@pytest.fixture()
def serve():
    started = []

    def make(**kwargs):
        httpd = server(**kwargs)
        started.append(httpd)
        return f"http://127.0.0.1:{httpd.server_address[1]}"

    yield make
    for httpd in started:
        httpd.shutdown()


CREDENTIALS = {"PUBLIC_USER": USER, "PUBLIC_PASSWORD": PASSWORD}


@_UNIX_ONLY
def test_a_good_deployment_passes_every_check(serve):
    result = run(VERIFY, serve(), env=CREDENTIALS)
    assert result.returncode == 0, result.stdout + result.stderr
    assert "FAIL" not in result.stdout and result.stdout.count("PASS") >= 5


def test_a_path_open_without_credentials_fails(serve):
    result = run(VERIFY, serve(open_paths=("/api/auth/login",)), env=CREDENTIALS)
    assert result.returncode != 0 and "FAIL" in result.stdout and "/api/auth/login" in result.stdout


def test_wrong_credentials_that_are_accepted_fail(serve):
    result = run(VERIFY, serve(accept_any_password=True), env=CREDENTIALS)
    assert result.returncode != 0 and "FAIL" in result.stdout


@pytest.mark.parametrize("header", list(GOOD_HEADERS))
def test_a_missing_response_header_fails(serve, header):
    result = run(VERIFY, serve(drop_header=header), env=CREDENTIALS)
    assert result.returncode != 0 and header in result.stdout


def test_right_credentials_that_are_refused_fail(serve):
    result = run(VERIFY, serve(), env={"PUBLIC_USER": USER, "PUBLIC_PASSWORD": "wrong-password-here-1234"})
    assert result.returncode != 0 and "FAIL" in result.stdout


def test_an_address_with_credentials_is_refused_before_any_request(serve):
    base = serve().replace("http://", f"http://{USER}:{PASSWORD}@")
    result = run(VERIFY, base, env=CREDENTIALS)
    assert result.returncode != 0
    assert PASSWORD not in result.stdout + result.stderr


def test_the_password_is_never_printed_or_passed_as_an_argument(serve):
    result = run(VERIFY, serve(accept_any_password=True), env=CREDENTIALS)
    assert PASSWORD not in result.stdout + result.stderr
    assert "--password" not in VERIFY.read_text(encoding="utf8")
    refused = run(VERIFY, serve(), "--password", PASSWORD, env=CREDENTIALS)
    assert refused.returncode != 0 and PASSWORD not in refused.stdout + refused.stderr


@_UNIX_ONLY
def test_the_credentials_can_come_from_a_prompt(serve):
    result = run(VERIFY, serve(), stdin=f"{USER}\n{PASSWORD}\n")
    assert result.returncode == 0, result.stdout + result.stderr
    assert PASSWORD not in result.stdout


def test_an_address_that_does_not_answer_fails(serve):
    result = run(VERIFY, "http://127.0.0.1:9", env=CREDENTIALS)
    assert result.returncode != 0


def test_a_garbage_answer_is_a_failed_check_not_a_crash():
    import socket

    listener = socket.socket()
    listener.bind(("127.0.0.1", 0))
    listener.listen(5)

    def answer():
        while True:
            try:
                connection, _ = listener.accept()
            except OSError:
                return
            connection.recv(4096)
            connection.sendall(b"this is not http\r\n\r\n")
            connection.close()

    threading.Thread(target=answer, daemon=True).start()
    try:
        result = run(VERIFY, f"http://127.0.0.1:{listener.getsockname()[1]}", env=CREDENTIALS)
    finally:
        listener.close()
    # 垃圾应答 = 没有任何东西好好答话，所以和连不上同一类：报原因，别打 18 行假 FAIL。
    # 这个用例保的是「不崩」，不是「一定要打 FAIL」。
    assert result.returncode == 2 and "Traceback" not in result.stderr
    assert "answers 401" not in result.stdout and result.stderr.strip()


def test_a_malformed_address_or_closed_input_is_refused_with_a_message_not_a_crash(serve):
    bad = run(VERIFY, "http://[::1", env=CREDENTIALS)
    assert bad.returncode == 2 and "Traceback" not in bad.stderr
    closed = run(VERIFY, serve(), stdin="")
    assert closed.returncode == 2 and "Traceback" not in closed.stderr


# —— 连不上 / 被中间层挡住，不能报成「密码层坏了」——————————————————
#
# 真实事故：Cloudflare 的 Browser Integrity Check 在边缘回了 403（error code: 1010），
# 请求根本没到 NAS。脚本却打了 18 行 FAIL，每一行都在说某个路径「没有要密码」。
# 那 18 行全是假的：它们描述的是一次从未发生的问询。连不上就得说连不上。

def _refusing_server(status, body=b"error code: 1010\n"):
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(status)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *args):
            pass

    httpd = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd


def test_an_address_that_does_not_answer_says_so_instead_of_faking_18_checks():
    result = run(VERIFY, "http://127.0.0.1:9", env=CREDENTIALS)
    assert result.returncode != 0
    combined = result.stdout + result.stderr
    # 一行都不许出现：没问过的问题不能有答案。
    assert "answers 401" not in combined
    assert "is not refused" not in combined


def test_a_middlebox_refusal_is_reported_as_such_not_as_a_missing_password():
    httpd = _refusing_server(403)
    try:
        base = f"http://127.0.0.1:{httpd.server_address[1]}"
        result = run(VERIFY, base, env=CREDENTIALS)
        assert result.returncode != 0
        combined = result.stdout + result.stderr
        assert "answers 401" not in combined
        assert "403" in combined
    finally:
        httpd.shutdown()

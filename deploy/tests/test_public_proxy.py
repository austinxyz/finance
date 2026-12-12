"""公网入口的 proxy 镜像：nginx 配置、启动脚本、Dockerfile。

这一层守的是密码本身。finance 自己有登录，但那个登录没有任何限流 ——
密码层一旦被绕过或关掉，公网上就是一个可以无限猜密码的登录页，
后面是全部资产、负债与逐笔消费。
"""
import os
import re
import stat
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
PROXY = ROOT / "deploy" / "proxy"
CONF = PROXY / "default.conf"
START = PROXY / "start.sh"
DOCKERFILE = PROXY / "Dockerfile"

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

PRIVATE_RANGES = ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")


def conf_text() -> str:
    return CONF.read_text(encoding="utf8")


def code_lines(text: str) -> str:
    """The file without comments, so a comment cannot satisfy or break a check."""
    return "\n".join(line.split("#", 1)[0] for line in text.splitlines())


def location_blocks(text: str) -> list[str]:
    blocks = []
    for match in re.finditer(r"\blocation\b[^{]*\{", text):
        depth, index = 1, match.end()
        while depth and index < len(text):
            depth += {"{": 1, "}": -1}.get(text[index], 0)
            index += 1
        blocks.append(text[match.start() : index])
    return blocks


def server_level(text: str) -> str:
    """The text of the server block with the location blocks cut out."""
    code = code_lines(text)
    start = code.index("server {")
    body = code[start:]
    for block in location_blocks(body):
        body = body.replace(block, "")
    return body


# --- the nginx config ---------------------------------------------------------


def test_the_password_is_required_at_the_server_level_and_never_switched_off():
    code = code_lines(conf_text())
    assert re.search(r'auth_basic\s+"[^"]+";', server_level(conf_text()))
    assert "auth_basic_user_file /etc/nginx/.htpasswd;" in server_level(conf_text())
    assert not re.search(r"auth_basic\s+off", code)
    assert all("auth_basic" not in block for block in location_blocks(code))


def test_the_proxy_forwards_only_to_the_frontend():
    # 只能指向前端。前端的 nginx 自己把 /api/ 转给后端，所以这一层
    # 永远不需要知道后端在哪 —— 它也就没法被配错成直连后端。
    targets = re.findall(r"proxy_pass\s+([^;]+);", code_lines(conf_text()))
    assert targets and set(targets) == {"http://frontend:80"}
    assert "backend" not in code_lines(conf_text())


def test_the_api_is_behind_the_password_too():
    # 密码写在 server 层，没有任何 location 关掉它，所以 /api/ 自然也在后面。
    # 单独给 /api/ 开一个 location 并忘了这一点，是这类配置最常见的破法。
    code = code_lines(conf_text())
    for block in location_blocks(code):
        assert "auth_basic" not in block, "location 里不得出现 auth_basic"
    assert re.search(r"location\s+/\s*\{", code), "必须有一个兜住全部路径的 location /"


def test_the_login_endpoint_has_its_own_tighter_limit():
    # finance 的登录服务端没有限流。密码层挡住了外人，但这一条是第二道：
    # 拿到外层密码的人（或局域网里的人）仍不该能每秒猜几十次。
    code = code_lines(conf_text())
    assert re.search(r"limit_req_zone\s+\$binary_remote_addr\s+zone=login:\d+m\s+rate=\d+r/m;", code)
    login = [b for b in location_blocks(code) if "/api/auth/login" in b]
    assert login, "缺少 /api/auth/login 的 location"
    assert re.search(r"limit_req\s+zone=login\b", login[0])


def test_the_forwarded_headers_are_set_and_not_appended_to():
    code = code_lines(conf_text())
    assert re.search(r"proxy_set_header\s+Host\s+\$host;", code)
    assert re.search(r"proxy_set_header\s+X-Forwarded-Host\s+\$host;", code)
    assert re.search(r"proxy_set_header\s+X-Forwarded-Proto\s+\$forwarded_proto;", code)
    # Replaced by the address the proxy saw, never appended to what the client sent.
    assert re.search(r"proxy_set_header\s+X-Forwarded-For\s+\$remote_addr;", code)
    assert "$proxy_add_x_forwarded_for" not in code


def test_only_http_and_https_pass_as_the_forwarded_scheme():
    code = code_lines(conf_text())
    block = re.search(r"map\s+\$http_x_forwarded_proto\s+\$forwarded_proto\s*\{([^}]*)\}", code).group(1)
    entries = {tuple(line.split()) for line in block.split(";") if line.strip()}
    assert entries == {("default", "$scheme"), ('"http"', "http"), ('"https"', "https")}


def test_the_body_and_the_wait_fit_the_app():
    code = code_lines(conf_text())
    size = re.search(r"client_max_body_size\s+(\d+)([mM]);", code)
    assert size and int(size.group(1)) >= 12
    # Cloudflare 免费档 100 秒就放弃源站（524），等更久没有意义。
    assert re.search(r"proxy_read_timeout\s+100s;", code)


@pytest.mark.parametrize("header", ["X-Robots-Tag", "X-Content-Type-Options", "Referrer-Policy"])
def test_the_response_headers_are_always_set_at_the_server_level_only(header):
    code = code_lines(conf_text())
    assert re.search(rf'add_header\s+{header}\s+"[^"]+"\s+always;', server_level(conf_text()))
    assert all("add_header" not in block for block in location_blocks(code))


def test_the_robots_header_forbids_indexing():
    assert 'add_header X-Robots-Tag "noindex, nofollow" always;' in code_lines(conf_text())


def test_the_real_address_is_trusted_only_from_private_ranges():
    code = code_lines(conf_text())
    assert re.search(r"real_ip_header\s+CF-Connecting-IP;", code)
    trusted = re.findall(r"set_real_ip_from\s+([^;]+);", code)
    assert trusted and set(trusted) <= set(PRIVATE_RANGES)


def test_requests_are_limited_per_address_with_429():
    code = code_lines(conf_text())
    assert re.search(r"limit_req_zone\s+\$binary_remote_addr\s+zone=\w+:\d+m\s+rate=\d+r/s;", code)
    assert re.search(r"limit_req\s+zone=\w+\s+burst=\d+", code)
    assert re.search(r"limit_req_status\s+429;", code)


def test_no_websocket_upgrade_and_no_server_tokens():
    code = code_lines(conf_text())
    assert "Upgrade" not in code and "$http_upgrade" not in code
    assert re.search(r"server_tokens\s+off;", code)


def test_the_logs_go_to_the_standard_streams():
    code = code_lines(conf_text())
    assert "access_log /dev/stdout" in code and "error_log /dev/stderr" in code


def test_the_config_holds_no_real_host_or_address():
    text = conf_text()
    assert "austinxyz" not in text.lower()
    assert "finance.austinxyz" not in text.lower()
    addresses = set(re.findall(r"\b\d{1,3}(?:\.\d{1,3}){3}(?:/\d+)?\b", text))
    assert addresses <= set(PRIVATE_RANGES)
    assert "eyJ" not in text  # the start of a tunnel token


# --- the start script ---------------------------------------------------------


GOOD = "owner:{SSHA}c2FsdGVkaGFzaGJ5dGVzMTIzNDU2Nzg5MGFiY2RlZg==\n"


@pytest.fixture()
def run(tmp_path):
    marker = tmp_path / "nginx-args"
    fake = tmp_path / "fake-nginx"
    fake.write_text(f'#!/bin/sh\necho "$@" > "{marker}"\n', encoding="utf8")
    fake.chmod(0o755)
    target = tmp_path / "htpasswd"

    def go(source: Path | None):
        env = {
            "PATH": os.environ["PATH"],
            "HTPASSWD_SOURCE": str(source) if source is not None else str(tmp_path / "missing"),
            "HTPASSWD_TARGET": str(target),
            "HTPASSWD_GROUP": "root",
            "NGINX_CMD": str(fake),
            **({"TMPDIR": os.environ["TMPDIR"]} if "TMPDIR" in os.environ else {}),
        }
        result = subprocess.run(["sh", str(START)], capture_output=True, text=True, env=env, timeout=30)
        return result, target, marker

    return go


def refused(result, marker):
    assert result.returncode != 0
    assert result.stderr.strip() != ""
    assert result.stdout == ""
    assert not marker.exists(), "nginx must never start without a usable password file"


def test_a_missing_source_stops_the_start(run):
    result, target, marker = run(None)
    refused(result, marker)
    assert not target.exists()


def test_a_directory_as_source_stops_the_start(run, tmp_path):
    directory = tmp_path / "dir"
    directory.mkdir()
    result, target, marker = run(directory)
    refused(result, marker)
    assert not target.exists()


@pytest.mark.parametrize(
    "content",
    ["", "\n\n", "   \n", "justauser\n", "user:\n", ":hash\n", "# a comment:only\n"],
)
def test_an_empty_or_unusable_file_stops_the_start(run, tmp_path, content):
    source = tmp_path / "source"
    source.write_text(content, encoding="utf8")
    result, target, marker = run(source)
    refused(result, marker)
    assert not target.exists()


@_UNIX_ONLY
def test_a_good_file_is_copied_with_a_private_mode_and_nginx_starts(run, tmp_path):
    source = tmp_path / "source"
    source.write_text(GOOD, encoding="utf8")
    result, target, marker = run(source)
    assert result.returncode == 0, result.stderr
    assert target.read_text(encoding="utf8") == GOOD
    assert stat.S_IMODE(target.stat().st_mode) == 0o640
    assert marker.read_text(encoding="utf8").strip() == "-g daemon off;"


@_UNIX_ONLY
def test_windows_line_endings_are_converted(run, tmp_path):
    source = tmp_path / "source"
    source.write_bytes(GOOD.replace("\n", "\r\n").encode("utf8"))
    result, target, marker = run(source)
    assert result.returncode == 0, result.stderr
    assert b"\r" not in target.read_bytes()
    assert target.read_text(encoding="utf8") == GOOD


@_UNIX_ONLY
def test_no_temporary_copy_of_the_hash_is_left_behind(run, tmp_path, monkeypatch):
    scratch = tmp_path / "scratch"
    scratch.mkdir()
    monkeypatch.setenv("TMPDIR", str(scratch))
    source = tmp_path / "source"
    source.write_text(GOOD, encoding="utf8")
    result, _, _ = run(source)
    assert result.returncode == 0, result.stderr
    assert list(scratch.iterdir()) == []


def test_the_password_never_reaches_the_output(run, tmp_path):
    source = tmp_path / "source"
    source.write_text(GOOD, encoding="utf8")
    result, _, _ = run(source)
    assert "SSHA" not in result.stdout + result.stderr


# --- the Dockerfile -----------------------------------------------------------


def test_the_image_is_pinned_and_runs_the_start_script():
    text = DOCKERFILE.read_text(encoding="utf8")
    base = re.search(r"^FROM\s+(\S+)", text, re.M).group(1)
    assert base.startswith("nginx:") and ":latest" not in base and base != "nginx:alpine"
    assert re.search(r"COPY\s+default\.conf\s+/etc/nginx/conf\.d/default\.conf", text)
    assert re.search(r"COPY\s+start\.sh\s+", text)
    assert re.search(r'ENTRYPOINT\s+\["sh",\s*"/start\.sh"\]', text)
    assert "ENV" not in text and "TOKEN" not in text.upper()


def test_the_files_keep_plain_line_endings_so_the_image_runs_them():
    attributes = (ROOT / ".gitattributes").read_text(encoding="utf8")
    assert "*.sh text eol=lf" in attributes and "*.conf text eol=lf" in attributes
    for path in (START, CONF, DOCKERFILE):
        assert b"\x0d" not in path.read_bytes(), path.name

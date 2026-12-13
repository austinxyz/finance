"""前端容器的 nginx：把应用 JWT 从 X-App-Token 翻译回 Authorization。

为什么需要这一层翻译：公网入口的那道 Basic 密码和应用的 JWT 抢同一个
Authorization 头。浏览器拿到 Basic 凭据后会自动给同源请求带上，而 axios 登录后
会用 `Bearer <jwt>` 覆盖它 —— 外层 nginx 于是看不到 Basic，回 401 并重新弹框，
登录后每一个 API 调用都死。所以前端改发 X-App-Token，由这里翻译成后端认识的
`Authorization: Bearer`。后端 153 处 @RequestHeader 一处都不用动。

翻译必须是「有就换、没有就原样透传」：LAN 直连、导入工具、以及登录请求本身都
不带 X-App-Token，它们的 Authorization 不能被抹掉。
"""
import re
import shutil
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]
CONF = ROOT / "frontend" / "nginx.conf"
REQUEST_JS = ROOT / "frontend" / "src" / "api" / "request.js"


def code_lines(text: str) -> str:
    """去掉注释，免得注释里的字样满足或破坏断言。"""
    return "\n".join(line.split("#", 1)[0] for line in text.splitlines())


def api_block() -> str:
    text = code_lines(CONF.read_text(encoding="utf8"))
    match = re.search(r"location\s+/api/\s*\{", text)
    assert match, "frontend/nginx.conf 里没有 /api/ 的 location"
    depth, index = 1, match.end()
    while depth and index < len(text):
        depth += {"{": 1, "}": -1}.get(text[index], 0)
        index += 1
    return text[match.start() : index]


def test_the_api_location_sets_authorization_from_the_app_token():
    assert re.search(r"proxy_set_header\s+Authorization\s+\$\w+\s*;", api_block()), (
        "/api/ 没有改写 Authorization：带 Bearer 的请求会被外层密码层挡掉"
    )


def test_a_request_without_the_app_token_keeps_its_own_authorization():
    """没带 X-App-Token 时必须透传 $http_authorization，而不是置空。

    置空会让 LAN 直连和导入工具在到达后端前丢掉 Bearer —— 全部 401。
    """
    text = code_lines(CONF.read_text(encoding="utf8"))
    match = re.search(r"map\s+\$http_x_app_token\s+\$(\w+)\s*\{(.*?)\n\}", text, re.S)
    assert match, "没有 map $http_x_app_token：无法区分「带了」和「没带」"
    body = match.group(2)
    assert "$http_authorization" in body, "map 的 default 没有透传原来的 Authorization"
    assert "Bearer $http_x_app_token" in body, "map 没有把 token 包成 Bearer"
    assert f"proxy_set_header Authorization ${match.group(1)}" in " ".join(api_block().split())


def test_the_frontend_sends_the_token_in_the_app_header_not_authorization():
    source = REQUEST_JS.read_text(encoding="utf8")
    assert "X-App-Token" in source, "前端还在用 Authorization 发 JWT"
    assert not re.search(r"headers\.Authorization\s*=", source), (
        "前端仍然覆盖 Authorization —— 会把浏览器的 Basic 凭据顶掉"
    )


@pytest.mark.skipif(not shutil.which("docker"), reason="没有 docker：nginx 语法未在此验证")
def test_the_config_is_valid_nginx():
    """真的让 nginx 解析一遍。文本断言证明不了配置能启动。"""
    result = subprocess.run(
        # nginx 在解析期就要解析上游名字，容器里没有 backend —— 给它一个假的，
        # 这里要验的是配置语法，不是服务发现。
        ["docker", "run", "--rm", "--add-host", "backend:127.0.0.1",
         "-v", f"{CONF.as_posix()}:/etc/nginx/conf.d/default.conf:ro",
         "nginx:1.27-alpine", "nginx", "-t"],
        capture_output=True, text=True, timeout=180,
    )
    assert result.returncode == 0, result.stdout + result.stderr

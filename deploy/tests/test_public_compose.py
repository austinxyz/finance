"""公网入口的 compose、变量示例与构建脚本。

这一层守的是「不开 public 配置档时，部署和以前一字不差」。
公网部分一旦让局域网部署多需要一个变量，升级那天 NAS 会起不来，
而现象是「拉了新镜像就坏了」，没人会想到是公网功能带进来的。
"""
import re
from pathlib import Path

import pytest
import yaml

ROOT = Path(__file__).resolve().parents[2]
COMPOSE = ROOT / "docker-compose.yml"
ENV_EXAMPLE = ROOT / ".env.example"
BUILD = ROOT / "build-multiarch.sh"
SKILL = ROOT / ".claude" / "skills" / "docker-build-push" / "SKILL.md"

# 公网部分出现之前，局域网部署就已经需要的变量。
ORIGINAL_REQUIRED = {"DB_HOST", "DB_PORT", "DB_NAME", "DB_USER", "DB_PASSWORD", "JWT_SECRET"}

HOME_SERVICES = {"backend", "frontend", "backup"}
PUBLIC_SERVICES = {"proxy", "cloudflared"}


@pytest.fixture(scope="module")
def compose():
    return yaml.safe_load(COMPOSE.read_text(encoding="utf8"))


@pytest.fixture(scope="module")
def services(compose):
    return compose["services"]


# --- 局域网部署不受影响 -------------------------------------------------------


def test_the_home_deployment_is_unchanged(services):
    for name in HOME_SERVICES:
        assert "profiles" not in services[name], f"{name} 不该被关进配置档"
    assert services["frontend"]["ports"] == ["3000:80"]
    assert services["backend"]["ports"] == ["8080:8080"]


def test_the_public_services_are_in_the_public_profile_only(services):
    assert set(services) == HOME_SERVICES | PUBLIC_SERVICES
    for name in PUBLIC_SERVICES:
        assert services[name]["profiles"] == ["public"]


def test_no_new_variable_is_required_for_the_home_deployment():
    # `${VAR:?...}` 是「不设就拒绝启动」。公网部分的变量一个都不能是这种。
    required = set(re.findall(r"\$\{(\w+):\?", COMPOSE.read_text(encoding="utf8")))
    assert required <= ORIGINAL_REQUIRED


# --- 暴露面 -------------------------------------------------------------------


def test_neither_public_service_publishes_a_port(services):
    # proxy 只给 cloudflared 用，cloudflared 只往外拨。
    # 任何一个发布到宿主机，就等于在局域网上多开一个没人看管的口子。
    for name in PUBLIC_SERVICES:
        assert "ports" not in services[name], f"{name} 不该发布端口"
    assert "expose" not in services["cloudflared"]


def test_only_the_proxy_bridges_the_two_networks(compose, services):
    # cloudflared 只在 edge 网络上。Cloudflare 后台哪怕配错，
    # 它也够不到 frontend、backend 和 backup。
    edge = compose["networks"]["edge"]
    assert edge["name"] == "finance-public-edge"
    assert set(services["proxy"]["networks"]) == {"finance-network", "edge"}
    assert services["cloudflared"]["networks"] == ["edge"]
    for name in HOME_SERVICES:
        assert services[name]["networks"] == ["finance-network"]


def test_the_backend_port_is_not_reachable_from_the_edge(services):
    # 导入工具直接打 8080，所以这个端口要留着 —— 但它只在局域网上。
    # cloudflared 不在 finance-network 上，这一条钉住那个前提。
    assert "edge" not in services["backend"].get("networks", [])


# --- proxy 本身 ---------------------------------------------------------------


def test_the_proxy_image_and_the_password_file(services):
    proxy = services["proxy"]
    assert proxy["image"].endswith("/finance-proxy:latest")
    assert proxy["restart"] == "unless-stopped"
    assert proxy["depends_on"] == ["frontend"]
    # 路径没设时落到 /dev/null，start.sh 会拒绝启动 —— 代理不可能在没有密码时跑起来。
    assert proxy["volumes"] == ["${PUBLIC_HTPASSWD_FILE:-/dev/null}:/run/htpasswd/source:ro"]
    assert not any("PASSWORD" in str(k).upper() for k in proxy.get("environment", {}))


def test_the_proxy_has_a_health_check_that_counts_401_as_healthy(services):
    # 整站在密码后面，所以 401 才是「nginx 活着且密码层生效」。
    # 用 200 当健康，密码层被关掉时反而会显示健康。
    check = services["proxy"]["healthcheck"]
    assert check["test"][0] == "CMD-SHELL" and "401" in check["test"][1]
    assert check["retries"] >= 3


def test_the_connector_waits_for_a_healthy_proxy_and_is_pinned(services):
    connector = services["cloudflared"]
    assert connector["depends_on"] == {"proxy": {"condition": "service_healthy"}}
    assert re.fullmatch(r"cloudflare/cloudflared:\$\{CLOUDFLARED_TAG:-\d{4}\.\d+\.\d+\}", connector["image"])
    assert "--no-autoupdate" in str(connector["command"])
    assert connector["environment"] == {"TUNNEL_TOKEN": "${TUNNEL_TOKEN:-}"}
    assert connector["restart"] == "unless-stopped"


def test_the_logs_are_rotated(services):
    # 公网入口的日志按请求增长，不转储会把 NAS 的盘写满。
    for name in PUBLIC_SERVICES:
        options = services[name]["logging"]["options"]
        assert options["max-size"] and options["max-file"]


def test_the_compose_file_holds_no_secret(services):
    text = COMPOSE.read_text(encoding="utf8")
    assert "eyJ" not in text, "疑似隧道 token"
    # 10.0.0.20 之类的内网地址也不进仓库
    assert not re.search(r"\b(?!127\.|0\.)\d{1,3}(\.\d{1,3}){3}\b", text)


# --- 变量示例 -----------------------------------------------------------------


def test_the_new_variable_names_are_listed_with_placeholders():
    text = ENV_EXAMPLE.read_text(encoding="utf8")
    for name in ("PUBLIC_HTPASSWD_FILE", "TUNNEL_TOKEN", "CLOUDFLARED_TAG"):
        assert re.search(rf"^#?\s*{name}=", text, re.M), name
    assert "eyJ" not in text
    assert re.search(r"--profile public", text)


def test_the_new_variables_are_commented_out_so_the_home_deployment_needs_none():
    for line in ENV_EXAMPLE.read_text(encoding="utf8").splitlines():
        if re.match(r"\s*(PUBLIC_HTPASSWD_FILE|TUNNEL_TOKEN|CLOUDFLARED_TAG)=", line):
            pytest.fail(f"可选变量不该是生效的一行: {line.split('=')[0]}")


# --- 构建脚本 -----------------------------------------------------------------


def test_the_build_script_builds_the_proxy_image_from_its_folder():
    script = BUILD.read_text(encoding="utf8")
    assert "finance-proxy" in script
    assert "deploy/proxy" in script
    for name in ("finance-backend", "finance-frontend", "finance-backup"):
        assert name in script


def test_the_build_skill_names_the_proxy_image():
    assert "finance-proxy" in SKILL.read_text(encoding="utf8")

# 公网访问

让 NAS 上的 finance 能从外网用 `https://<子域名>.<你的域名>` 打开，进门先输一个随机长密码，再是 app 自己的登录。局域网的 `http://<NAS 地址>:3000` 照旧，**只有 app 的登录，没有那道密码**。

做法：Cloudflare Tunnel 连到 NAS 上的 `proxy` 容器（nginx，Basic Auth），`proxy` 再转给前端，前端自己把 `/api/` 转给后端。这部分是可选的，放在 compose 的 `public` 配置档里，不加 `--profile public` 时部署和以前一字不差。

## 为什么已经有登录了，还要那道密码

finance 的登录用 BCrypt 存密码，这一块是好的。但它**在服务端没有任何限流**：没有失败锁定、没有延迟、没有告警。登录页一旦直接摆在公网上，就是一个可以无限次猜密码的靶子，而后面是全部资产、负债、收入和逐笔消费。

那道密码做的事不是「不信任你的登录」，是**让登录页根本不可达**：

- 暴露面从「整个 Spring Boot + 几十个端点」缩成「一个 nginx Basic Auth」。
- app 里任何一个认证绕过的 bug，都得先过这道门才够得着。
- 代价只是浏览器多记一个密码。

另外 proxy 还给 `/api/auth/login` 单开了一条更紧的限流（12 次/分钟）。那是第二道：拿到外层密码的人，仍不该能每秒猜几十次应用密码。

文档里的 `<...>` 都是占位符。真实的域名、token、密码只放你自己的 NAS、`.env` 和密码管理器，不要提交进仓库，也不要贴进聊天。

## 一、在你自己的电脑上生成密码文件

```powershell
python scripts/make-htpasswd.py <新文件的路径>
```

- 路径放在**任何同步或提交的目录之外**。文件里只有密码的哈希，不是密码本身。
- 脚本随机生成 24 位密码，**只在终端显示这一次**，马上存进密码管理器。
- 想换用户名加 `--user 名字`（默认 `owner`）。文件已存在时脚本会拒绝，要覆盖加 `--force`。

把这个文件放到 NAS 上一个固定位置（例如经 SMB 复制过去），记下它在 NAS 上的路径。

## 二、建 Cloudflare 隧道，拿 token

1. 打开 Cloudflare Zero Trust 后台，左侧 **Networks → Tunnels**。
2. **Create a tunnel**，连接器选 **Cloudflared**，取个名字（例如 `finance`）。
3. 到 "Install and run a connector" 这一步选 **Docker** 标签页。页面会给一条 `docker run ... --token ...` 命令，**不要执行它**，只复制 `--token` 后面那一长串。

这串 token 等于一把能把你的 NAS 接到公网的钥匙：只填进 NAS 上的 `.env`，不要提交、不要贴进聊天、不要存进同步目录。

## 三、在 NAS 上启动

在 NAS 放 compose 文件和 `.env` 的目录里，往 `.env` 加三项（名字见 `.env.example`）：

```
COMPOSE_PROFILES=public
PUBLIC_HTPASSWD_FILE=<密码文件在 NAS 上的路径>
TUNNEL_TOKEN=<上一步的 token>
```

`COMPOSE_PROFILES=public` 是让 `proxy` 和 `cloudflared` 真的起来：它们在 `public` 配置档里，不指定配置档就不会启动。用 UGOS 的图形界面部署时没有「配置档」这个选项，靠 `.env` 里的这一行最省事；用终端时加 `--profile public` 也一样。**不写这一行也不加 `--profile`，只会看到 backend / frontend / backup 三个容器** —— 这是最常见的「怎么没有隧道」。

先在你的电脑上发布镜像（`./build-multiarch.sh <版本>`，它一并构建 `finance-proxy`），然后在 NAS 上：

```
docker compose --profile public pull
docker compose --profile public up -d
docker compose --profile public ps
```

`proxy` 应该是 `healthy`，`cloudflared` 在它之后启动。

## 四、在 Cloudflare 后台配那唯一的一条 Public Hostname

**容器起来之后**再配（顺序反了，隧道会先显示不健康，容易误以为配错了）。该隧道的 **Public Hostname** 页，**只加一条**：

| 字段 | 值 |
|---|---|
| Subdomain | `<子域名>` |
| Domain | `<你的域名>` |
| Path | 留空 |
| Type | `HTTP` |
| URL | `proxy:80` |

保存后 Cloudflare 会自动建 CNAME。

**不要再加任何别的条目，尤其不要把 URL 指向 `backend:8080`。** 后端是裸 API，没有那道密码。即使配错了，`cloudflared` 也只在 `finance-public-edge` 这张网上，到不了 backend —— 但多一条条目仍然是多一个暴露面。

## 五、验证

在你的电脑上：

```powershell
python scripts/verify-public.py https://<子域名>.<你的域名>
```

脚本会提示输入用户名和密码（不回显）。也可以设环境变量 `PUBLIC_USER` 和 `PUBLIC_PASSWORD`。**不要把密码写进命令行或地址里。** 它检查首页、一个 SPA 路由、**两个 `/api/` 路径**和一个静态资源：不带密码和带错密码都要是 401，带对密码能进，响应头里有 `noindex`、`nosniff`、`no-referrer`。

`/api/` 在清单里是有意的：密码层万一在某个 location 里被关掉，最可能被关的就是它。

全部通过才算正常；任何一项失败都不要把地址发给别人。

脚本看不到的东西，要你**手工核对**：

- [ ] Cloudflare 的这条隧道里**只有一条** Public Hostname，URL 是 `proxy:80`。
- [ ] 路由器上**没有**对 `3000`（前端）、`8080`（后端 API）、`5000`（备份 webhook）做端口转发或 UPnP。**8080 是裸 API，转发它等于把这整套门全绕过。**
- [ ] Cloudflare 里 **Always Use HTTPS** 已开，HSTS 在 Cloudflare 上设（不在 nginx 里设）。
- [ ] 用公网地址登录一次，再做一个慢操作（例如打开分析页、导出 Google Sheets），确认没有 524。
- [ ] 公网上单个动作要在 100 秒内完成（Cloudflare 免费档的上限，超过会得到 524）。

## 六、还没做的事（知道就好）

这套门解决的是「谁能走到门口」。下面几条在门内，暴露到公网后仍然值得做：

- **登录没有服务端限流**。proxy 那条 12 次/分钟是按 IP 的，换 IP 就重新开始。真正的修法是服务端按账号失败计数 + 锁定。
- **多个控制器写着 `@CrossOrigin(origins = "*")`**。JWT 存在 localStorage、靠请求头发送，所以别的站点读不到它；但这个写法没有理由保留。
- **JWT 有效期 24 小时**。token 一旦泄露，有效一整天。
- 导入工具直接打 `http://<NAS>:8080/api`，所以 8080 这个端口要留着 —— 但它只该在局域网上。

## 七、出问题时

```
docker compose --profile public ps
docker compose --profile public logs proxy
docker compose --profile public logs cloudflared
```

| 现象 | 常见原因 |
|---|---|
| 只有 backend / frontend / backup，没有 proxy 和 cloudflared | 没启用 `public` 配置档：`.env` 里加 `COMPOSE_PROFILES=public`（或命令里加 `--profile public`），再重新部署 |
| `proxy` 一直重启，日志写 "password file ..." | 密码文件路径没设、是目录、是空文件或里面没有 `用户:哈希` 一行。这是有意的：没有密码文件，代理不会启动 |
| `proxy` 是 `starting` 或 `unhealthy` | 前端还没起来，或 nginx 配置有错，看 `logs proxy` |
| `cloudflared` 反复重启 | `TUNNEL_TOKEN` 没设、设空了或粘错了（最常见是把整条 `docker run ... --token X` 命令贴了进去） |
| 浏览器 502 或 1033 | Public Hostname 的 URL 不是 `proxy:80`，或隧道没连上 |
| 登录接口返回 429 | 触到了那条 12 次/分钟的限流。等一分钟；如果是正常使用就太紧了，调 `default.conf` 里的 `zone=login` |
| 一直弹用户名密码框 | 外层密码不对；用户名默认是 `owner`，除非生成时改了。这一步还没到 app 的登录 |
| `verify-public.py` 每一条都 FAIL，连「没密码时该 401」也 FAIL | 多半根本没连上。脚本现在会先探一次、打出原因就退出；若打的是 `error code: 1010`，是 Cloudflare 的 Browser Integrity Check 按 User-Agent 挡掉了核验工具 —— 请求没到 NAS，和密码层无关。在 Cloudflare 给这个 hostname 加一条跳过 BIC 的 WAF 规则（或关掉 BIC），别去伪装成浏览器：核验工具骗过了防护，核验的就不是真实路径 |
| 外层密码过了、登录页出来了，一登录又弹用户名密码框 | 外层 Basic 和应用 JWT 抢 `Authorization` 头。前端必须用 `X-App-Token` 发 JWT，由前端容器的 nginx 翻译回 `Authorization: Bearer`。弹框 = 前端镜像是旧的（还在用 `Authorization` 覆盖），重新构建并拉取 frontend 镜像 |
| 输对了外层密码，app 登录说密码错 | 两个密码是两回事：外层是 `make-htpasswd.py` 生成的，app 的是 `users` 表里的 |

## 八、换密码、轮换 token、下架

- **换外层密码**：在电脑上 `python scripts/make-htpasswd.py <路径> --force`，把新文件放到 NAS 上原来的位置，然后 `docker compose --profile public restart proxy`。旧密码立刻失效。
- **token 泄露或怀疑泄露**：在 Cloudflare 后台这条隧道里轮换 token，更新 NAS 上的 `.env`，`docker compose --profile public up -d --force-recreate cloudflared`。
- **下架**：`docker compose --profile public down`，再到 Cloudflare 后台删掉这条 Public Hostname。局域网部署不受影响。
- `cloudflared` 的版本固定在 `CLOUDFLARED_TAG`，proxy 镜像跟着你发布的版本号；升级是有意的一步，不会自动发生。

## 九、测试

```
python -m pytest deploy/tests
```

在 Windows 上会有 5 条跳过（`chown`、`getpass`、本地 HTTP 服务器在 Windows 上的行为）。**跳过意味着那些行为在这台机器上没有被验证** —— 镜像跑的是 Linux，真正该信的是 Linux 上的那一次运行。

# 公网入口的 proxy：nginx 加那道密码，挡在前端前面。
# 镜像里只有一份配置和一个脚本，没有任何密钥；密码文件在运行时挂进来。
FROM nginx:1.27-alpine

COPY default.conf /etc/nginx/conf.d/default.conf
COPY start.sh /start.sh

# 官方 entrypoint 会跳过没有执行位的脚本，所以用 sh 显式跑它。
ENTRYPOINT ["sh", "/start.sh"]

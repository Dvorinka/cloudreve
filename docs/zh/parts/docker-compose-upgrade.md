```bash
# 选项 A：运行 migrate.sh（可安全重复执行；备份 compose 文件、替换镜像、重启）
curl -sSL https://raw.githubusercontent.com/Dvorinka/cloudreve/master/migrate.sh | sh

# 选项 B：纯 Compose
docker compose pull
docker compose up -d
```

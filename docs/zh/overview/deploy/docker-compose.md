# 使用 Docker Compose 部署 {#deploy-with-docker-compose}

使用 Docker Compose 可以部署多个用于支持 Cloudreve 运行的容器，包括数据库和 Redis。

## 前置准备 {#prerequisites}

请参考 [Docker 安装文档](https://docs.docker.com/engine/install/) 安装 Docker 和 Docker Compose。

## 一键安装 {#one-command-install}

启动 Docker Compose 部署最快的方式是使用安装脚本。它会检查 Docker，生成 `docker-compose.yml`，拉取镜像，启动服务，并安装 `cr`/`cloudreve-cli` 终端客户端：

```bash
curl -sSL https://raw.githubusercontent.com/Dvorinka/cloudreve/master/install.sh | sh
```

脚本会自动识别操作系统与架构，支持 Linux、macOS 和 Windows（Docker Desktop）。安装完成后，Cloudreve 将运行在 5212 端口，并随附 PostgreSQL 与 Redis。

完成后，访问 `http://localhost:5212` 并注册一个账户，首个注册的账户会被设置为管理员。

## 备选：手动 Compose {#manual-compose}

如果你希望自行管理 Compose 文件，请使用本 Fork 镜像编写 `docker-compose.yml`：

```yaml
services:
  cloudreve:
    image: ghcr.io/dvorinka/cloudreve:latest
    container_name: cloudreve-backend
    depends_on:
      - postgresql
      - redis
    restart: unless-stopped
    ports:
      - 5212:5212
      - 6888:6888
      - 6888:6888/udp
    environment:
      - CR_CONF_Database.Type=postgres
      - CR_CONF_Database.Host=postgresql
      - CR_CONF_Database.User=cloudreve
      - CR_CONF_Database.Name=cloudreve
      - CR_CONF_Database.Port=5432
      - CR_CONF_Database.MaxOpenConns=200
      - CR_CONF_Redis.Server=redis:6379
    volumes:
      - backend_data:/cloudreve/data

  postgresql:
    image: postgres:17
    container_name: postgresql
    restart: unless-stopped
    environment:
      - POSTGRES_USER=cloudreve
      - POSTGRES_DB=cloudreve
      - POSTGRES_HOST_AUTH_METHOD=trust
    volumes:
      - database_postgres:/var/lib/postgresql/data

  redis:
    image: redis:latest
    container_name: redis
    restart: unless-stopped
    volumes:
      - redis_data:/data

volumes:
  backend_data:
  database_postgres:
  redis_data:
```

然后启动：

```bash
docker compose pull && docker compose up -d
```

本 Fork 是上游 Cloudreve 的无缝替代品：相同的 schema 血缘、相同的 `/cloudreve/data` 卷布局、相同的 `CR_CONF_*` 环境变量、相同的 5212 端口。现有账户、文件、分享和设置会保留 — 架构迁移会在首次启动时自动运行。升级前请先备份数据卷和数据库。

## 从上游 Cloudreve 迁移 {#migrating-from-upstream}

已经使用 Docker Compose 运行上游 `cloudreve/cloudreve`？使用 `migrate.sh` 切换到本 Fork。它会备份 Compose 文件、替换镜像并重启 — 你的卷、数据库和配置会被保留：

```bash
curl -sSL https://raw.githubusercontent.com/Dvorinka/cloudreve/master/migrate.sh | sh
```

如果 Compose 文件位于其他目录，请传入目录路径：

```bash
curl -sSL https://raw.githubusercontent.com/Dvorinka/cloudreve/master/migrate.sh | sh -s -- /path/to/compose/dir
```

迁移只替换容器镜像（`cloudreve/cloudreve` → `ghcr.io/dvorinka/cloudreve:latest`），不会安装其他内容。

## 下一步 {#next-steps}

Cloudreve 默认会监听 5212 端口。你可以在浏览器中访问 `http://localhost:5212` 进入 Cloudreve。请注册一个账户，首个注册的账户会被设置为管理员。

至此，Cloudreve 已经启动成功并监听 5212 端口，请继续前往 [后续步骤](./configure) 页面，完善你的部署。

## 常见问题 {#common-issues}

::: details 容器一直重启？

先找到重启的容器，然后查看日志：

```bash
docker logs -f 容器ID
```

:::

::: details 如何更新 Cloudreve？

对于 Docker Compose，再次运行 [`migrate.sh`](https://raw.githubusercontent.com/Dvorinka/cloudreve/master/migrate.sh)（可安全重复执行），或直接：

```bash
docker compose pull && docker compose up -d
```

对于单容器，停止并删除当前容器，再使用相同卷启动新容器：

```bash
docker stop cloudreve && docker rm cloudreve
docker run -d --name cloudreve --restart unless-stopped \
  -p 5212:5212 -v backend_data:/cloudreve/data \
  ghcr.io/dvorinka/cloudreve:latest
```

你还需要参考 [更新 Cloudreve](../../maintain/upgrade) 页面，完成后续流程。

:::

::: details Cloudreve 报错 `Please specify license key by ...`

本 Fork 没有 Pro 版本，`CR_LICENSE_KEY` 会被忽略，Pro 级功能已作为免费功能重新实现。你可以安全地忽略授权密钥相关提示。

:::

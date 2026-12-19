# Deploy with Docker Compose {#deploy-with-docker-compose}

Using Docker Compose you can deploy multiple containers to support Cloudreve's operation, including database and Redis.

## Prerequisites {#prerequisites}

Please refer to the [Docker installation documentation](https://docs.docker.com/engine/install/) to install Docker and Docker Compose.

## One-Command Install {#one-command-install}

The fastest way to get a Docker Compose deployment running is the easy install script. It checks for Docker, writes a `docker-compose.yml`, pulls the images, starts the stack, and installs the `cr`/`cloudreve-cli` terminal client:

```bash
curl -sSL https://raw.githubusercontent.com/Dvorinka/cloudreve/master/install.sh | sh
```

The script auto-detects your OS/arch and works on Linux, macOS, and Windows (Docker Desktop). It starts Cloudreve on port 5212 with PostgreSQL and Redis.

After it finishes, open `http://localhost:5212` and register an account — the first registered account becomes the administrator.

## Alternative: Manual Compose {#manual-compose}

If you prefer to manage the compose file yourself, write a `docker-compose.yml` using the fork image:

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

Then start it:

```bash
docker compose pull && docker compose up -d
```

This fork is a drop-in replacement for upstream Cloudreve: same schema lineage, same `/cloudreve/data` volume layout, same `CR_CONF_*` env vars, same port 5212. Existing accounts, files, shares, and settings carry over — schema migrations run automatically on first boot. Back up your data volume and database first, as with any upgrade.

## Migrating from Upstream Cloudreve {#migrating-from-upstream}

Already running upstream `cloudreve/cloudreve` with Docker Compose? Use `migrate.sh` to switch to this fork. It backs up your compose file, swaps the image, and restarts — your volumes, database, and config are preserved:

```bash
curl -sSL https://raw.githubusercontent.com/Dvorinka/cloudreve/master/migrate.sh | sh
```

If your compose file lives elsewhere, pass the directory:

```bash
curl -sSL https://raw.githubusercontent.com/Dvorinka/cloudreve/master/migrate.sh | sh -s -- /path/to/compose/dir
```

Migration swaps only the container image (`cloudreve/cloudreve` → `ghcr.io/dvorinka/cloudreve:latest`) and installs nothing else.

## Next Steps {#next-steps}

Cloudreve will listen on port 5212 by default. You can access Cloudreve by visiting `http://localhost:5212` in your browser. Please register an account; the first registered account will be set as the administrator.

At this point, Cloudreve has started successfully and is listening on port 5212. Please continue to the [Next Steps](./configure) page to complete your deployment.

## Common Issues {#common-issues}

::: details Container keeps restarting?

First, find the restarting container, then check the logs:

```bash
docker logs -f container_ID
```

:::

::: details How to upgrade Cloudreve?

For Docker Compose, run [`migrate.sh`](https://raw.githubusercontent.com/Dvorinka/cloudreve/master/migrate.sh) again (it is safe to re-run), or simply:

```bash
docker compose pull && docker compose up -d
```

For a single container, stop and remove the old container, then start a new one with the same volume:

```bash
docker stop cloudreve && docker rm cloudreve
docker run -d --name cloudreve --restart unless-stopped \
  -p 5212:5212 -v backend_data:/cloudreve/data \
  ghcr.io/dvorinka/cloudreve:latest
```

You also need to refer to the [Upgrade Cloudreve](../../maintain/upgrade) page to complete the subsequent process.

:::

::: details Cloudreve reports `Please specify license key by ...`

This fork has no Pro tier — `CR_LICENSE_KEY` is ignored and Pro-class features are reimplemented as free features. You can safely disregard license-key messages.

:::

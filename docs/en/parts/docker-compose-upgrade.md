```bash
# Option A: run migrate.sh (safe to re-run; backs up compose file, swaps image, restarts)
curl -sSL https://raw.githubusercontent.com/Dvorinka/cloudreve/master/migrate.sh | sh

# Option B: plain compose
docker compose pull
docker compose up -d
```

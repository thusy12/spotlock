#!/usr/bin/env bash
# Run in the dedicated Ubuntu demo directory.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ $(uname -m) == aarch64 ]]
umask 077
if [[ ! -e .env ]]; then
  for key in POSTGRES_PASSWORD SPOTLOCK_DEMO_PASSWORD KEYCLOAK_ADMIN_PASSWORD SPOTLOCK_ORDER_CLIENT_SECRET SPOTLOCK_NOTIFICATION_SECRET SPOTLOCK_TICKET_SIGNING_KEY; do
    echo "$key=$(openssl rand -hex 32)"
  done > .env
fi
if ! grep -q '^SPOTLOCK_ADMISSION_SECRET=' .env; then
  echo "SPOTLOCK_ADMISSION_SECRET=$(openssl rand -hex 32)" >> .env
fi
# Only the order service needs a Keycloak client in the guest demo.
python3 - <<'PY'
import json
from pathlib import Path
realm = json.loads(Path('infra/keycloak/spotlock-realm.json').read_text())
realm.pop('users', None)
realm['clients'] = [c for c in realm['clients'] if c['clientId'] != 'spotlock-web']
for client in realm['clients']:
    if client['clientId'] == 'order-service':
        client['secret'] = '${SPOTLOCK_ORDER_CLIENT_SECRET}'
Path('infra/demo-realm.json').write_text(json.dumps(realm))
PY
chmod 644 infra/demo-realm.json
dc=(sudo docker compose --env-file .env -p spotlock-demo -f infra/docker-compose.yml -f infra/demo.compose.yml --profile infra)
"${dc[@]}" config -q
# Init scripts do not run on an existing PostgreSQL volume.
ensure_ai_database() {
  "${dc[@]}" up -d --wait postgres
  "${dc[@]}" exec -T postgres psql -X -v ON_ERROR_STOP=1 -U spotlock -d postgres <<'SQL'
SELECT 'CREATE DATABASE spotlock_ai' WHERE NOT EXISTS (
    SELECT 1 FROM pg_database WHERE datname = 'spotlock_ai'
)
\gexec
SQL
}
case "${1:-private}" in
  private)
    ensure_ai_database
    "${dc[@]}" stop caddy
    "${dc[@]}" up -d --build --wait notifications gateway
    ;;
  free|public)
    grep -Eq '^API_HOST=[a-z0-9-]+\.duckdns\.org$' .env
    grep -Eq '^PAGES_HOST=[a-z0-9-]+\.pages\.dev$' .env
    if [[ $1 == public ]]; then
      grep -Eq '^SPOTLOCK_STRIPE_TEST_KEY=(sk|rk)_test_[A-Za-z0-9]+$' .env
      grep -Eq '^SPOTLOCK_STRIPE_WEBHOOK_SECRET=whsec_[A-Za-z0-9]+$' .env
    else
      dc=(sudo env SPOTLOCK_STRIPE_TEST_KEY= SPOTLOCK_STRIPE_WEBHOOK_SECRET= "${dc[@]:1}")
    fi
    ensure_ai_database
    "${dc[@]}" up -d --build --wait
    "${dc[@]}" exec -T caddy caddy reload --config /etc/caddy/Caddyfile
    ;;
  *) exit 2 ;;
esac
curl -fs --retry 45 --retry-all-errors --retry-delay 2 http://127.0.0.1:18080/booking/v3/api-docs -o /dev/null
for seed in demo-studio demo-checkout; do
  "${dc[@]}" exec -T postgres psql -v ON_ERROR_STOP=1 -U spotlock -d spotlock_booking < "infra/$seed.sql"
done
curl -fsS http://127.0.0.1:18080/public/demo-studio/offerings | python3 -c 'import sys,json; assert any(row["name"]=="Studio Tour" for row in json.load(sys.stdin))'
python3 infra/demo-mcp.py --vm
"${dc[@]}" ps

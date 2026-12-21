#!/usr/bin/env bash
# Run only on a disposable GitHub runner after Maven verify and the web build.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]] || exit 1
export POSTGRES_PASSWORD=$(openssl rand -hex 24)
export SPOTLOCK_DEMO_PASSWORD=$(openssl rand -hex 24)
export KEYCLOAK_ADMIN_PASSWORD=$(openssl rand -hex 24)
export SPOTLOCK_TICKET_SIGNING_KEY=$(openssl rand -hex 32)
compose=(docker compose -f infra/docker-compose.yml --profile infra)
"${compose[@]}" up -d --wait postgres redis kafka keycloak
db=("${compose[@]}" exec -T postgres psql -v ON_ERROR_STOP=1 -U spotlock -d spotlock_booking)
"${db[@]}" -c 'CREATE DATABASE spotlock_order'
kc=http://localhost:8081
token=$(curl -fsS "$kc/realms/master/protocol/openid-connect/token" -d "client_id=admin-cli&username=admin&password=$KEYCLOAK_ADMIN_PASSWORD&grant_type=password" | jq -er .access_token)
clients="$kc/admin/realms/spotlock/clients"
client=$(curl -fsS -H "Authorization: Bearer $token" "$clients?clientId=order-service" | jq -er '.[0].id')
SPOTLOCK_ORDER_CLIENT_SECRET=$(curl -fsS -X POST -H "Authorization: Bearer $token" "$clients/$client/client-secret" | jq -er .value)
export SPOTLOCK_ORDER_CLIENT_SECRET
for service in booking-service order-service gateway; do
  java -Xmx384m -jar services/"$service"/target/"$service"-*.jar --server.address=127.0.0.1 > "$RUNNER_TEMP/$service.log" 2>&1 &
done
wait_http() {
  curl --retry 45 --retry-delay 2 --retry-all-errors -fsS "$1" -o /dev/null
}
wait_http http://127.0.0.1:8080/booking/v3/api-docs
until_ready() {
  for attempt in {1..90}; do
    if grep -q 'Started OrderApplication in' "$RUNNER_TEMP/order-service.log"; then return; fi
    sleep 1
  done
  return 1
}
until_ready
"${db[@]}" < infra/demo-studio.sql
"${db[@]}" < infra/demo-checkout.sql
"${db[@]}" < infra/demo-seats.sql
cd web
./node_modules/.bin/vite preview --host localhost --port 5173 --strictPort &
wait_http http://localhost:5173/widget-demo.html
npm run test:e2e

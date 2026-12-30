#!/usr/bin/env bash
# Builds both images and checks what the README promises about them. Uses its own project name, so it never touches
# the data of a stack you already have running.
set -euo pipefail
cd "$(dirname "$0")/.."
export COMPOSE_PROJECT_NAME=agentic-sdlc-test SHORTENER_PORT="${SHORTENER_PORT:-18080}" SHORTENER_API_KEY=container-test-key
base="http://localhost:$SHORTENER_PORT"
trap 'status=$?; [ $status -eq 0 ] || docker compose logs --tail 60; docker compose --profile tools down --volumes; exit $status' EXIT

check() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: expected '$2', got '$3'"; exit 1; fi; }
status() { curl -s -o /dev/null -w '%{http_code}' "$@"; }

# Only the build is retried, because library servers sometimes refuse a busy CI network. The checks never are.
for attempt in 1 2 3; do
  if docker compose --profile tools build; then break; fi
  [ $attempt -lt 3 ] || exit 1
  sleep 30
done

echo "== service with PostgreSQL"
docker compose up --detach --wait --wait-timeout 120
check "management needs a key" 401 "$(status "$base/api/links/any1")"
check "create" 201 "$(status -X POST "$base/api/links" -H "X-Api-Key: $SHORTENER_API_KEY" \
  -H 'Content-Type: application/json' -d '{"url":"https://example.com/kept","alias":"kept"}')"
check "redirect" "302 https://example.com/kept" "$(curl -s -o /dev/null -w '%{http_code} %{redirect_url}' "$base/kept")"
check "service is not root" 10001 "$(docker compose exec -T url-shortener id -u)"
docker compose up --detach --wait --wait-timeout 120 --force-recreate
check "links survive new containers" 302 "$(status "$base/kept")"
check "so do clicks" 2 "$(curl -s "$base/api/links/kept/stats" -H "X-Api-Key: $SHORTENER_API_KEY" | sed -n 's/.*"totalClicks":\([0-9]*\).*/\1/p')"
if SHORTENER_API_KEY='' timeout 90 docker compose run --rm --no-deps url-shortener >/tmp/nokey.log 2>&1; then nokey=started; else nokey=refused; fi
check "no key, no start" "refused 1" "$nokey $(grep -c 'set SHORTENER_API_KEY' /tmp/nokey.log | sed 's/[1-9][0-9]*/1/')"

echo "== orchestrator"
check "orchestrator is not root" 10001 "$(docker compose run --rm --entrypoint id sdlc -u)"
image="$(docker compose --profile tools config --images | grep sdlc-test-sdlc)"
docker run --rm --network none --cap-drop ALL "$image" run brownfield --auto-approve | tee /tmp/offline.log
check "a full replay run needs no network" 1 "$(grep -cx COMPLETED /tmp/offline.log)"
docker compose run --rm sdlc run ambiguous >/tmp/first.log
run="$(sed -n 's/^Run \([^ ]*\).*/\1/p' /tmp/first.log)"
docker compose run --rm sdlc answer "$run" "Block configured domains" --as tester >/tmp/second.log
check "a run continues in a new container" 1 "$(grep -cx WAITING_FOR_APPROVAL /tmp/second.log)"
echo "All container checks passed."

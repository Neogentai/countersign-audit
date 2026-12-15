#!/usr/bin/env bash
# End-to-end durability check against the Compose stack: an acknowledged event survives a restart of
# the app AND of Postgres, and deduplication still holds afterwards.
#
#   docker compose up --build -d --wait && scripts/restart-check.sh
set -euo pipefail
cd "$(dirname "$0")/.."

BASE=${BASE_URL:-http://localhost:8080}
tenant="restart-check-$(date +%s)"
writer=$(scripts/token.sh "$tenant" svc-restart-check "audit:write")
reader=$(scripts/token.sh "$tenant" auditor-1 "audit:read")
event='{"eventId":"evt-restart","kind":"ACCESS","serviceName":"dataset-query","userId":"user-b","datasetId":"dataset-a","occurredAt":"2026-10-22T14:00:00Z","recordCount":25}'

post_status() {
  curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/v1/audit/events" \
    -H "Authorization: Bearer $writer" -H 'Content-Type: application/json' -d "$event"
}
total() {
  curl -s -G "$BASE/v1/audit/access" -H "Authorization: Bearer $reader" \
    --data-urlencode datasetId=dataset-a --data-urlencode from=2026-10-22T00:00:00Z \
    --data-urlencode to=2026-10-23T00:00:00Z | grep -o '"totalRecordCount":[0-9]*' | cut -d: -f2
}
wait_ready() {
  for _ in $(seq 1 90); do
    curl -fs "$BASE/q/health/ready" >/dev/null 2>&1 && return 0
    sleep 1
  done
  echo "service did not become ready" >&2
  return 1
}
expect() { # expect <label> <actual> <expected>
  if [[ "$2" == "$3" ]]; then echo "ok   $1 ($2)"; else echo "FAIL $1: got $2, want $3" >&2; exit 1; fi
}

wait_ready
expect "first POST is accepted"            "$(post_status)" 201
expect "total before restarts"             "$(total)" 25

docker compose restart app >/dev/null && wait_ready
expect "total after app restart"           "$(total)" 25
expect "replay after app restart is no-op" "$(post_status)" 200

docker compose restart db >/dev/null && sleep 3 && wait_ready
expect "total after Postgres restart"      "$(total)" 25
expect "replay after Postgres restart"     "$(post_status)" 200
echo "PASS: acknowledged events survived app and database restarts"

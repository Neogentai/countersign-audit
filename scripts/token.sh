#!/usr/bin/env bash
# Mint a demo RS256 JWT signed with the LOCAL-ONLY dev key in dev-keys/.
#
#   scripts/token.sh <tenantId> <sub> "<space-delimited scopes>" [ttlSeconds]
#   scripts/token.sh tenant-a svc-dataset-query "audit:write"
#   scripts/token.sh tenant-a auditor-1 "audit:read" 3600
#
# Needs only bash and openssl (Git Bash on Windows has both).
set -euo pipefail

if [[ $# -lt 3 ]]; then
  sed -n '2,8p' "$0"
  exit 64
fi

tenant=$1
sub=$2
scope=$3
ttl=${4:-3600}
key=${JWT_PRIVATE_KEY:-"$(dirname "$0")/../dev-keys/privateKey.pem"}
issuer=${AUDIT_JWT_ISSUER:-https://issuer.countersign.local}
audience=${AUDIT_JWT_AUDIENCE:-countersign-audit}

b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }

now=$(date +%s)
header=$(printf '{"alg":"RS256","typ":"JWT"}' | b64url)
payload=$(printf '{"iss":"%s","aud":"%s","sub":"%s","tenantId":"%s","scope":"%s","iat":%d,"exp":%d}' \
  "$issuer" "$audience" "$sub" "$tenant" "$scope" "$now" "$((now + ttl))" | b64url)
signature=$(printf '%s.%s' "$header" "$payload" | openssl dgst -sha256 -sign "$key" -binary | b64url)
printf '%s.%s.%s\n' "$header" "$payload" "$signature"

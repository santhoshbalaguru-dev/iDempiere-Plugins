#!/usr/bin/env bash
# test-ai.sh: logs in and sends sample questions to the AI service.
# Usage: ./test-ai.sh            (uses defaults)
#        ./test-ai.sh "your own question"
set -euo pipefail

BASE="${BASE:-http://localhost:8081}"
USER_NAME="${IDEMPIERE_USER:-GardenAdmin}"
PASSWORD="${IDEMPIERE_PASSWORD:-GardenAdmin}"
CLIENT_ID="${CLIENT_ID:-11}"
ROLE_ID="${ROLE_ID:-102}"
ORG_ID="${ORG_ID:-11}"
WAREHOUSE_ID="${WAREHOUSE_ID:-103}"

# 1. Health check
echo "== Health =="
curl -s -o /dev/null -w "HTTP %{http_code}\n" "$BASE/actuator/health"

# 2. Login
echo "== Login =="
LOGIN_BODY=$(printf '{"userName":"%s","password":"%s","clientId":%s,"roleId":%s,"organizationId":%s,"warehouseId":%s}' \
  "$USER_NAME" "$PASSWORD" "$CLIENT_ID" "$ROLE_ID" "$ORG_ID" "$WAREHOUSE_ID")

LOGIN_RES=$(curl -s -w '\n%{http_code}' -X POST "http://localhost:8443/api/v1/auth/login" \
  -H "Content-Type: application/json" -d "$LOGIN_BODY")
CODE=$(echo "$LOGIN_RES" | tail -n1)
BODY=$(echo "$LOGIN_RES" | sed '$d')

if [ "$CODE" != "200" ]; then
  echo "Login failed (HTTP $CODE): $BODY" >&2
  exit 1
fi
TOKEN=$(echo "$BODY" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
echo "Token received (${#TOKEN} chars)"

# 3. Ask questions (same conversation)
CONV_ID=""
ask() {
  local q="$1" payload res code body
  if [ -z "$CONV_ID" ]; then
    payload=$(printf '{"message":"%s"}' "$q")
  else
    payload=$(printf '{"message":"%s","conversationId":"%s"}' "$q" "$CONV_ID")
  fi
  echo
  echo "Q: $q"
  res=$(curl -s -w '\n%{http_code}' -X POST "$BASE/api/v1/chat" \
    -H "Authorization: Bearer $TOKEN" \
    -H "Content-Type: application/json" \
    --max-time 120 -d "$payload")
  code=$(echo "$res" | tail -n1)
  body=$(echo "$res" | sed '$d')
  if [ "$code" != "200" ]; then
    echo "A: FAILED (HTTP $code) $body"
    return
  fi
  [ -z "$CONV_ID" ] && CONV_ID=$(echo "$body" | sed -n 's/.*"conversationId":"\([^"]*\)".*/\1/p')
  echo "A: $(echo "$body" | sed -n 's/.*"answer":"\(.*\)"}$/\1/p' | sed 's/\\n/\n   /g; s/\\"/"/g')"
}

if [ $# -gt 0 ]; then
  ask "$*"
else
  ask "Show pending purchase orders"
  ask "Show pending sales orders"
  ask "Which invoices are overdue?"
  ask "How much stock do we have of Azalea Bush?"
  ask "Who are our top 5 customers this year?"
  ask "What is the status of document 800001?"
fi

# 4. Negative tests
echo
echo "== Negative tests =="
echo -n "No token  -> "
curl -s -o /dev/null -w "HTTP %{http_code} (expect 401)\n" -X POST "$BASE/api/v1/chat" \
  -H "Content-Type: application/json" -d '{"message":"hi"}'
echo -n "Bad token -> "
curl -s -o /dev/null -w "HTTP %{http_code} (expect 401)\n" -X POST "$BASE/api/v1/chat" \
  -H "Authorization: Bearer not-a-real-token" -H "Content-Type: application/json" -d '{"message":"hi"}'

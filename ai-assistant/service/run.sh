#!/usr/bin/env bash
# Loads .env, then starts the service with the provider named in LLM_PROVIDER.
set -euo pipefail
cd "$(dirname "$0")"

if [ ! -f .env ]; then
  echo "Missing .env. Create it with: cp .env.example .env" >&2
  exit 1
fi

set -a
# shellcheck disable=SC1091
source .env
set +a

exec mvn spring-boot:run -Dspring-boot.run.profiles="${LLM_PROVIDER:-ollama}"

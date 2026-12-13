#!/usr/bin/env bash
# Browser walk-through of the partner portal against the running dev stack, in a throw-away Playwright container.
# Needs: docker, the stack up in dev mode with partner-service, payment-service and the partner-portal container
# (docker compose up -d partner-service payment-service partner-portal), the gateway serving /partners.
# Saves screenshots to partner-portal/tests/ui/out/. Signs in as the OWNER of a TEMPORARY partner made through the staff API
# by temppartner.py (tempowner-xxxx@adera.local with a temporary mini app), removed again when the run ends, also on failure.
# PARTNER_EMAIL=<address> uses an existing partner account instead (nothing is created or removed; its authenticator secret
# must be in tests/ui/out/.partner-totp-<email>.json, or it is enrolled on first sign-in and stored there).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../../.." && pwd)"
mkdir -p "$here/out"
if [ -n "${PARTNER_EMAIL:-}" ]; then
  email="$PARTNER_EMAIL"
else
  email="$(cd "$repo" && python3 -I partner-portal/tests/ui/temppartner.py create | tail -1)"
  trap '(cd "$repo" && python3 -I partner-portal/tests/ui/temppartner.py remove "$email")' EXIT
fi
docker run --rm --network host --ipc=host \
  -e PARTNER_EMAIL="$email" -e SCRIPT="${SCRIPT:-walkthrough.mjs}" -e GATEWAY_URL="${GATEWAY_URL:-http://127.0.0.1:9080}" \
  -v "$here":/work \
  mcr.microsoft.com/playwright:v1.63.0-noble \
  bash -c 'mkdir -p /tmp/pw && cd /tmp/pw && npm init -y >/dev/null && npm install --no-audit --no-fund playwright@1.63.0 >/dev/null && cp /work/${SCRIPT:-walkthrough.mjs} /tmp/pw/ && node ${SCRIPT:-walkthrough.mjs}'

#!/bin/sh
# Writes /partners/config.json from environment variables when the container starts, so one image serves dev and prod.
# Only non-secret settings belong here: the file is public to anyone who can load the portal.
set -eu
out=/usr/share/nginx/html/partners/config.json

esc() { printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g'; }
opt() { # opt NAME VALUE -> "name": "value", (skipped when empty)
  if [ -n "$2" ]; then printf '  "%s": "%s",\n' "$1" "$(esc "$2")"; fi
}

hints=false
case "${PARTNER_PORTAL_DEV_HINTS:-false}" in true|TRUE|1|yes) hints=true ;; esac

{
  printf '{\n'
  opt mailpitUrl "${PARTNER_PORTAL_MAILPIT_URL:-}"
  opt supportEmail "${PARTNER_PORTAL_SUPPORT_EMAIL:-}"
  printf '  "devHints": %s\n}\n' "$hints"
} > "$out"

#!/bin/sh
# Replaces every CHANGE_ME in deploy/production/.env with a random secret (24 random bytes, hex).
# Safe to re-run: values you already set are kept. Prints nothing secret.
set -eu
ENV_FILE="${1:-$(dirname "$0")/.env}"
[ -f "$ENV_FILE" ] || { echo "No $ENV_FILE - copy env.example first." >&2; exit 1; }
tmp="$ENV_FILE.tmp.$$"
count=0
while IFS= read -r line || [ -n "$line" ]; do
  case "$line" in
    *=CHANGE_ME)
      printf '%s=%s\n' "${line%%=*}" "$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')"
      count=$((count + 1)) ;;
    *) printf '%s\n' "$line" ;;
  esac
done < "$ENV_FILE" > "$tmp"
# Overwrite in place (no rename): keeps the file's owner, and works where a rename is blocked.
cat "$tmp" > "$ENV_FILE"
rm -f "$tmp"
chmod 600 "$ENV_FILE" 2>/dev/null || true
echo "Generated $count secret(s) in $ENV_FILE."
echo "Owner and admin passwords: grep -E '^(DEMO_OWNER|ADMIN)_PASSWORD=' $ENV_FILE"

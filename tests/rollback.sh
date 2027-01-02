set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export LAB_CONTEXT=fixture LOG="$tmp/log"
export PREVIOUS="example/core@sha256:$(printf 'a%.0s' {1..64})"
candidate="example/core@sha256:$(printf 'b%.0s' {1..64})"
cat >"$tmp/kubectl" <<'SCRIPT'
#!/bin/bash
echo "$*" >>"$LOG"
case "$*" in
  *"get deployment core"*) echo "$PREVIOUS" ;;
  *"rollout status deployment/core"*) grep -q "core=$PREVIOUS" "$LOG" ;;
esac
SCRIPT
chmod +x "$tmp/kubectl"
if PATH="$tmp:$PATH" bash infra/k8s/release.sh "$candidate"; then exit 1; fi
grep -q "deployment/core core=$candidate" "$LOG"
grep -q "deployment/core core=$PREVIOUS" "$LOG"
grep -q "services/http:core:8080" "$LOG"

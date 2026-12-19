#!/usr/bin/env bash
# Every third-party action must be referenced by its full commit hash. A tag can be moved to other code, which would
# then run with this repository's tokens. Actions of this repository (uses: ./...) are exempt.
set -euo pipefail
cd "$(dirname "$0")/.."

unpinned=$(grep -rnE '^[[:space:]]*(-[[:space:]]+)?uses:[[:space:]]*[^[:space:]#]+' .github/workflows .github/actions \
  | grep -vE 'uses:[[:space:]]*\./' \
  | grep -vE 'uses:[[:space:]]*[^@[:space:]]+@[0-9a-f]{40}([[:space:]]+#.*)?$' || true)

if [[ -n "$unpinned" ]]; then
  echo "Not pinned to a commit hash (write owner/repo@<40 hex characters> # vX.Y.Z):" >&2
  echo "$unpinned" >&2
  exit 1
fi
echo "All third-party actions are pinned to a commit hash."

#!/usr/bin/env bash
# Crypto-agility drill: PDFs signed by the backend's PAdES signer (RSA, ECDSA P-256/P-384, Ed25519; with and without an
# RFC 3161 timestamp; one changed after signing) validated by an independent validator, EU DSS, in a throwaway
# container. Nothing is installed on this machine: DSS is resolved inside the container, the repository is mounted
# read-only, and the image is removed afterwards (KEEP_IMAGE=1 keeps it).
#
#   scripts/pades-validation-drill.sh
#   MAVEN_OFFLINE=1 DOCKER_NETWORK=host scripts/pades-validation-drill.sh   # backend from ~/.m2 only; host network
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IMAGE=registerwerk-pades-validate:drill
M2="${MAVEN_REPO_DIR:-$HOME/.m2}"
mkdir -p "$M2"

cleanup() {
  if [ "${KEEP_IMAGE:-0}" != 1 ]; then
    docker rmi -f "$IMAGE" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

network=()
if [ -n "${DOCKER_NETWORK:-}" ]; then
  network=(--network "$DOCKER_NETWORK")
fi
if [ -n "${GITHUB_ACTIONS:-}" ]; then
  "$ROOT/scripts/docker-build-retry.sh" -t "$IMAGE" "$ROOT/deploy/pades-validate"
else
  docker build "${network[@]}" -t "$IMAGE" "$ROOT/deploy/pades-validate"
fi
docker run --rm "${network[@]}" -e MAVEN_OFFLINE="${MAVEN_OFFLINE:-}" \
  -v "$ROOT:/src:ro" -v "$M2:/root/.m2" "$IMAGE"

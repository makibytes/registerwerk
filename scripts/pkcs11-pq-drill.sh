#!/usr/bin/env bash
# Crypto-agility drill: the backend's PKCS#11 signing backend against a PKCS#11 3.2 soft token (kryoptic) in a
# throwaway container. Nothing is installed on this machine: the image holds the token, OpenSC and a JDK 25, the
# repository is mounted read-only, and the image is removed afterwards (KEEP_IMAGE=1 keeps it).
#
#   scripts/pkcs11-pq-drill.sh
#   MAVEN_OFFLINE=1 DOCKER_NETWORK=host scripts/pkcs11-pq-drill.sh   # reuse ~/.m2 only; host network for builds
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
IMAGE=registerwerk-pkcs11-pq:drill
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
  "$ROOT/scripts/docker-build-retry.sh" -t "$IMAGE" "$ROOT/deploy/pkcs11-pq"
else
  docker build "${network[@]}" -t "$IMAGE" "$ROOT/deploy/pkcs11-pq"
fi
docker run --rm "${network[@]}" -e MAVEN_OFFLINE="${MAVEN_OFFLINE:-}" \
  -v "$ROOT:/src:ro" -v "$M2:/root/.m2" "$IMAGE"

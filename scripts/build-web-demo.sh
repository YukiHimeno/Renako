#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

echo "==> Building :app-web:wasmJsBrowserDistribution ..."
./gradlew :app-web:wasmJsBrowserDistribution --no-daemon

DIST_DIR="$ROOT_DIR/app-web/build/dist/wasmJs/productionExecutable"
TARGET_DIR="$ROOT_DIR/site/demo"

if [ ! -d "$DIST_DIR" ]; then
  echo "Error: Build output directory not found: $DIST_DIR" >&2
  exit 1
fi

echo "==> Syncing compiled Web Demo artifacts to $TARGET_DIR ..."
rm -rf "$TARGET_DIR"
mkdir -p "$TARGET_DIR"
cp -R "$DIST_DIR"/. "$TARGET_DIR"/

echo "==> Done! Files in site/demo:"
ls -lh "$TARGET_DIR"

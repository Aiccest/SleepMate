#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VENDOR="$ROOT/vendor"

MILI_REPO="https://github.com/kevinzhow/mili-tts.git"
MILI_REV="72c36fb7873e4e01b6928cb77bc3e277a4cde4f3"
CHIBI_REPO="https://github.com/kevinzhow/chibi_tts_flutter.git"
CHIBI_REV="f0da3a1bb62d09ccec84401378bc63c64692b373"

checkout_sparse() {
  local repo="$1" rev="$2" dir="$3"
  shift 3
  if [[ ! -d "$dir/.git" ]]; then
    git clone --filter=blob:none --no-checkout "$repo" "$dir"
  fi
  git -C "$dir" fetch --depth 1 origin "$rev"
  git -C "$dir" sparse-checkout init --cone
  git -C "$dir" sparse-checkout set "$@"
  git -C "$dir" checkout --detach "$rev"
  test "$(git -C "$dir" rev-parse HEAD)" = "$rev"
}

mkdir -p "$VENDOR"
checkout_sparse "$MILI_REPO" "$MILI_REV" "$VENDOR/mili-tts" zh_frontend en_frontend web/wasm
checkout_sparse "$CHIBI_REPO" "$CHIBI_REV" "$VENDOR/chibi_tts_flutter" rust

echo "Pinned upstream source checkouts are ready."

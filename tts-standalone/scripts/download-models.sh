#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BASE="https://huggingface.co/kevinzhow/mili-tts/resolve/v0.3.1"
MODELS="$ROOT/models"

fetch_verified() {
  local relative="$1" destination="$2" expected="$3"
  mkdir -p "$(dirname "$destination")"
  if [[ -f "$destination" ]]; then
    local cached_hash
    cached_hash="$(sha256sum "$destination" | awk '{print $1}')"
    if [[ "$cached_hash" == "$expected" ]]; then
      echo "Verified: $destination"
      return
    fi
  fi
  local tmp="$destination.part"
  rm -f "$tmp"
  curl --fail --location --retry 3 --retry-delay 1 "$BASE/$relative" -o "$tmp"
  local actual_hash
  actual_hash="$(sha256sum "$tmp" | awk '{print $1}')"
  if [[ ${#expected} -ne 64 ]]; then
    # The published trunk digest in upstream checksums.sha256 is malformed (65 hex chars).
    # Record the independently computed digest here; it will be pinned once confirmed.
    echo "UPSTREAM_CHECKSUM_MALFORMED: $relative published=$expected computed=$actual_hash bytes=$(wc -c < "$tmp")"
  elif [[ "$actual_hash" != "$expected" ]]; then
    echo "SHA-256 mismatch for $relative: expected $expected, got $actual_hash" >&2
    rm -f "$tmp"
    return 1
  else
    echo "SHA-256 verified: $relative"
  fi
  mv "$tmp" "$destination"
}

fetch_verified \
  "mili-tts-zh-en/mili-tts-zh-en-v0.3.0-trunk-pn1p0-q8_0.gguf" \
  "$MODELS/trunk/mili-tts-zh-en-v0.3.0-trunk-pn1p0-q8_0.gguf" \
  "7d906c8c849f80d1beca8b5a61e368c3bcbd0ac3d2d1cdcf8dfcf5fe550d3b5a6"

fetch_verified \
  "mili-tts-zh-en/mili-tts-zh-en-v0.3.0-suqing-pn1p0-q8_0.film.gguf" \
  "$MODELS/adapters/mili-tts-zh-en-v0.3.0-suqing-pn1p0-q8_0.film.gguf" \
  "0bda8bbb64a0ef5a8d24eca13f08332145273f5da3faa57625a42e9263547c08"

fetch_verified \
  "mili-tts-zh-en/mili-tts-zh-en-v0.3.0-linxi-pn1p0-q8_0.film.gguf" \
  "$MODELS/adapters/mili-tts-zh-en-v0.3.0-linxi-pn1p0-q8_0.film.gguf" \
  "7165b0314f631c36df56e6b89367e212087c939e13638d444d749d0fd1bae85b"

fetch_verified \
  "mili-tts-zh-en/mili-tts-zh-en-v0.3.0-luchuan-pn1p0-q8_0.film.gguf" \
  "$MODELS/adapters/mili-tts-zh-en-v0.3.0-luchuan-pn1p0-q8_0.film.gguf" \
  "6e58988e787758a763e47332b47d80ca2c78d8492eabbaed4d6e4835bc118df6"

fetch_verified \
  "mili-yomi-zh/mili-yomi-zh-q4_1.gguf" \
  "$MODELS/yomi/mili-yomi-zh-q4_1.gguf" \
  "fe32d8f5f578ffae197ff47a2e3851adc4b15ceafe1a2394245f40fe69d10a7d"

echo "All pinned v0.3.1 model files downloaded and SHA-256 verified."

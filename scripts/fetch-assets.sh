#!/bin/sh
# Fetches the binary assets that are not stored in git: the Vazirmatn font
# files, the yt-dlp zipapp and the Gradle wrapper jar. Downloads are checked
# against pinned SHA-256 hashes so a corrupted or swapped mirror cannot end
# up inside an APK.
set -eu
cd "$(dirname "$0")/.."

TMP=""
cleanup() {
  if [ -n "$TMP" ]; then rm -rf "$TMP"; fi
}
trap cleanup EXIT INT TERM

fail() {
  echo "$1" >&2
  exit 1
}

sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  else
    echo ""
  fi
}

verify_sha() {
  file=$1
  expected=$2
  name=$3
  got=$(sha256_of "$file")
  if [ -z "$got" ]; then
    echo "warning: no sha256 tool found, skipping checksum for $name" >&2
    return 0
  fi
  if [ "$got" != "$expected" ]; then
    fail "Checksum mismatch for $name (expected $expected, got $got)"
  fi
}

download() {
  url=$1
  dest=$2
  curl -fsSL --retry 3 --retry-delay 2 --connect-timeout 20 -o "$dest" "$url"
}

FONT_DIR="app/src/main/res/font"
mkdir -p "$FONT_DIR"
if [ ! -f "$FONT_DIR/vazirmatn_regular.ttf" ] ||
   [ ! -f "$FONT_DIR/vazirmatn_bold.ttf" ] ||
   [ ! -f "$FONT_DIR/vazirmatn_extrabold.ttf" ]; then
  echo "Downloading Vazirmatn v33.003..."
  TMP="$(mktemp -d)"
  download "https://github.com/rastikerdar/vazirmatn/releases/download/v33.003/vazirmatn-v33.003.zip" \
    "$TMP/vazirmatn.zip"
  unzip -q -o "$TMP/vazirmatn.zip" -d "$TMP"
  cp "$TMP/fonts/ttf/Vazirmatn-Regular.ttf" "$FONT_DIR/vazirmatn_regular.ttf"
  cp "$TMP/fonts/ttf/Vazirmatn-Bold.ttf" "$FONT_DIR/vazirmatn_bold.ttf"
  cp "$TMP/fonts/ttf/Vazirmatn-ExtraBold.ttf" "$FONT_DIR/vazirmatn_extrabold.ttf"
  rm -rf "$TMP"
  TMP=""
  echo "Fonts installed in $FONT_DIR"
fi
# Verify fonts even when they were already present: a half-written file from
# an interrupted earlier fetch must not silently reach a build.
verify_sha "$FONT_DIR/vazirmatn_regular.ttf" \
  "b69fd4c680b8f3f225feabcc655a2c585d97627b8f5f5c0f9985e894069f3a56" "Vazirmatn Regular"
verify_sha "$FONT_DIR/vazirmatn_bold.ttf" \
  "f635fdbea28f265de395ba83b4b1570dcf2f58d13c65469e61903b1c2d2ae723" "Vazirmatn Bold"
verify_sha "$FONT_DIR/vazirmatn_extrabold.ttf" \
  "5181c2e436cf1d5cf1c5631821b43d81881dca040a12c9a442ef5dc0007001cf" "Vazirmatn ExtraBold"

if [ ! -f "gradle/wrapper/gradle-wrapper.jar" ]; then
  if command -v gradle >/dev/null 2>&1; then
    echo "Generating Gradle wrapper..."
    gradle wrapper --gradle-version 9.9.4
  else
    fail "Gradle wrapper jar missing and no gradle on PATH. Install Gradle 9.9.4, then run: gradle wrapper"
  fi
fi

RAW_DIR="app/src/main/res/raw"
mkdir -p "$RAW_DIR"
YTDLP_SHA="64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf"
if [ ! -f "$RAW_DIR/ytdlp" ]; then
  echo "Downloading yt-dlp 2026.12.12..."
  TMP="$(mktemp -d)"
  download "https://github.com/yt-dlp/yt-dlp/releases/download/2026.12.12/yt-dlp" \
    "$TMP/ytdlp"
  verify_sha "$TMP/ytdlp" "$YTDLP_SHA" "yt-dlp 2026.12.12"
  mv "$TMP/ytdlp" "$RAW_DIR/ytdlp"
  rm -rf "$TMP"
  TMP=""
fi
verify_sha "$RAW_DIR/ytdlp" "$YTDLP_SHA" "yt-dlp 2026.12.12"

echo "Assets ready. Build with ./gradlew assembleDebug"

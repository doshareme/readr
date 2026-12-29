#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TTS_MAIN_DIR="$ROOT_DIR/tts/src/main"
ASSETS_DIR="$TTS_MAIN_DIR/assets"
JNI_LIBS_DIR="$TTS_MAIN_DIR/jniLibs"
WORK_DIR="${TMPDIR:-/tmp}/readr-pocket-tts"

SHERPA_VERSION="${SHERPA_VERSION:-v1.13.2}"
SHERPA_VERSION_NUMBER="${SHERPA_VERSION#v}"
RUNTIME_AAR="sherpa-onnx-${SHERPA_VERSION_NUMBER}.aar"
RUNTIME_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/${SHERPA_VERSION}/${RUNTIME_AAR}"

MODEL_DIR="sherpa-onnx-pocket-tts-int8-2026-01-26"
MODEL_ARCHIVE="${MODEL_DIR}.tar.bz2"
MODEL_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/${MODEL_ARCHIVE}"

download() {
  local url="$1"
  local output="$2"
  if command -v curl >/dev/null 2>&1; then
    curl -fL "$url" -o "$output"
  elif command -v wget >/dev/null 2>&1; then
    wget -O "$output" "$url"
  else
    echo "Install curl or wget, then rerun this script." >&2
    exit 1
  fi
}

copy_runtime_libs() {
  local runtime_root="$1"
  for abi in arm64-v8a armeabi-v7a x86 x86_64; do
    local abi_dir="$JNI_LIBS_DIR/$abi"
    mkdir -p "$abi_dir"
    local libs
    libs="$(find "$runtime_root" -path "*/${abi}/*" -type f -name "lib*.so" -print)"
    if [ -z "$libs" ]; then
      echo "Warning: no sherpa-onnx runtime libraries found for ${abi}." >&2
      continue
    fi
    find "$runtime_root" -path "*/${abi}/*" -type f -name "lib*.so" -exec cp {} "$abi_dir/" \;
  done
}

mkdir -p "$WORK_DIR" "$ASSETS_DIR" "$JNI_LIBS_DIR"

echo "Downloading sherpa-onnx Android runtime ${SHERPA_VERSION}..."
download "$RUNTIME_URL" "$WORK_DIR/$RUNTIME_AAR"
rm -rf "$WORK_DIR/runtime"
mkdir -p "$WORK_DIR/runtime"
unzip -q "$WORK_DIR/$RUNTIME_AAR" -d "$WORK_DIR/runtime"
copy_runtime_libs "$WORK_DIR/runtime"

echo "Downloading Pocket-TTS model..."
download "$MODEL_URL" "$WORK_DIR/$MODEL_ARCHIVE"
rm -rf "$ASSETS_DIR/$MODEL_DIR"
tar -xjf "$WORK_DIR/$MODEL_ARCHIVE" -C "$ASSETS_DIR"

if [ ! -f "$ASSETS_DIR/$MODEL_DIR/lm_flow.int8.onnx" ]; then
  echo "Pocket-TTS model did not unpack to $ASSETS_DIR/$MODEL_DIR as expected." >&2
  exit 1
fi

echo "Installed Pocket-TTS assets:"
echo "  $ASSETS_DIR/$MODEL_DIR"
echo "  $JNI_LIBS_DIR"

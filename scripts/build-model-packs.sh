#!/usr/bin/env bash
# Builds the zips shipped in Readr's on-demand Play asset packs:
#   pocket_tts_pack/src/main/assets/pocket-tts.zip   Pocket-TTS model + all speaker samples
#   phonon_tts_pack/src/main/assets/phonon-tts.zip   Phonon 31M model + all 10 voices
#   ask_model_part{1,2}_pack/src/main/assets/ask-model.part{1,2}
#                                                    Qwen3.5-4B Mixed INT4 (.litertlm), split in two
#                                                    because Play allows 1.5 GB per asset pack
# Needs about 6 GB free while it runs. SKIP_ASK=1 skips the Ask model.
# Sources are pinned (same URLs/revisions the app falls back to). Run before
# ./gradlew :app:bundleRelease. Outputs are git-ignored.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${TMPDIR:-/tmp}/readr-model-packs"
mkdir -p "$WORK"

fetch() { # url output — resumes an interrupted download
  [ -s "$2" ] && return 0
  curl -fL --retry 5 --retry-delay 3 -C - -sS -A "Readr-Build" "$1" -o "$2.part" \
    || { echo "Download failed: $1" >&2; exit 1; }
  mv -f "$2.part" "$2"
}
check_sha() { # file sha256
  local actual; actual="$(shasum -a 256 "$1" | cut -d' ' -f1)"
  [ "$actual" = "$2" ] || { echo "Checksum mismatch for $1 ($actual)" >&2; rm -f "$1"; exit 1; }
}

# ---------- Pocket-TTS ----------
POCKET_DIR="sherpa-onnx-pocket-tts-int8-2026-01-26"
VOICE_REV="323332d33f997de8394f24a193e1a76df720e01a"
voice() { echo "https://huggingface.co/kyutai/tts-voices/resolve/$VOICE_REV/$1"; }

P="$WORK/pocket"; rm -rf "$P/stage"; mkdir -p "$P/stage/model" "$P/stage/voices"
fetch "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/$POCKET_DIR.tar.bz2" "$P/$POCKET_DIR.tar.bz2"
tar -xjf "$P/$POCKET_DIR.tar.bz2" -C "$P/stage/model" --strip-components=1
for pair in \
  "alba.wav alba-mackenna/casual.wav" \
  "anna.wav vctk/p228_023_enhanced.wav" \
  "vera.wav vctk/p229_023_enhanced.wav" \
  "george.wav vctk/p315_023_enhanced.wav" \
  "jane.wav vctk/p339_023_enhanced.wav" \
  "marius.wav voice-donations/Selfie.wav" \
  "javert.wav voice-donations/Butter.wav" \
  "bill_boerst.wav voice-zero/bill_boerst.wav" \
  "caro_davy.wav voice-zero/caro_davy.wav" \
  "peter_yearsley.wav voice-zero/peter_yearsley.wav" \
  "stuart_bell.wav voice-zero/stuart_bell.wav"; do
  set -- $pair
  fetch "$(voice "$2")" "$P/voices-cache-$1"
  cp "$P/voices-cache-$1" "$P/stage/voices/$1"
done
cat > "$P/stage/NOTICE.txt" <<'TXT'
Pocket-TTS by Kyutai (CC BY 4.0), ONNX export by k2-fsa/sherpa-onnx.
Speaker samples from kyutai/tts-voices: VCTK (CC BY 4.0), Alba MacKenna (CC BY 4.0),
Kyutai voice donations (CC0), Voice-Zero (CC0).
TXT
OUT="$ROOT/pocket_tts_pack/src/main/assets"; mkdir -p "$OUT"; rm -f "$OUT/pocket-tts.zip"
(cd "$P/stage" && zip -q -r -9 -X "$OUT/pocket-tts.zip" .)

# ---------- Phonon ----------
PH_REPO="gradium/phonon-31m-en"; PH_REV="a924866d9e6e2ad91fc3c797d3ef28587f021026"
H="$WORK/phonon"; rm -rf "$H/stage"; mkdir -p "$H/stage/voices"
while read -r name sha; do
  fetch "https://huggingface.co/$PH_REPO/resolve/$PH_REV/$name?download=true" "$H/$name"
  check_sha "$H/$name" "$sha"
  cp "$H/$name" "$H/stage/$name"
done <<'LIST'
config.json b5d0f88353638370d94035b7d73d7d6577c0554d78f8d7ecfd40490aae39ae85
tokenizer.json 691a00068fa7b989f2f3e5ae5daa2d1a5bb319f2d5360deafcfb19a8bb6e7936
default-voice.safetensors dc537478eaadc1a5257fcda2e3501ab81e14c111a5d95a5838f350db2afd0f1a
model.q8.gguf a7d9aad2cd6dc66473f24a08bc6d2939030ef4d751ef82349361fbef3272dbae
LIST
while read -r name id; do
  fetch "https://huggingface.co/gradium/phonon-voices/resolve/main/voices/$id.safetensors?download=true" "$H/voice-$name.safetensors"
  cp "$H/voice-$name.safetensors" "$H/stage/voices/$name.safetensors"
done <<'LIST'
Zoey NbpkqMVS3CJeq2j8
Juniper NIWIOv5vTi5eRMj8
Everly vjFyp2BcCyTlUmYb
Harper 4SZHfMpw-p46Ywgs
Hadley bXwrkHhURL1VFJdG
Easton LMDIYE0Oa377Qh6Z
Micah 40QrMVgAxFiUnP9f
Trevor 0zLApsZfVLLNaEGl
Russell _6Aslh2DxfmnRLmP
Preston qIxlZ7Ei8KvWlyQH
LIST
echo "Phonon 31M and Phonon voices by Gradium (Apache-2.0)." > "$H/stage/NOTICE.txt"
OUT="$ROOT/phonon_tts_pack/src/main/assets"; mkdir -p "$OUT"; rm -f "$OUT/phonon-tts.zip"
(cd "$H/stage" && zip -q -r -9 -X "$OUT/phonon-tts.zip" .)

# ---------- Ask model: Qwen3.5-4B, split for Play's 1.5 GB per-pack limit ----------
if [ "${SKIP_ASK:-0}" != "1" ]; then
  ASK_REV="598393e9548d831df216fe6b528be305769f1119"
  ASK_FILE="Qwen3.5-4B_mixed_int4.litertlm"
  ASK_SHA="878e5d1926ecc4930e24c62de43a7038edeeb0c57446231086b139892984a5fd"
  PART_BYTES=1400000000 # Must match PartBytes in AskModelStore.kt.
  A="$WORK/ask"; mkdir -p "$A"
  fetch "https://huggingface.co/litert-community/Qwen3.5-4B/resolve/$ASK_REV/$ASK_FILE?download=true" "$A/$ASK_FILE"
  check_sha "$A/$ASK_FILE" "$ASK_SHA"
  O1="$ROOT/ask_model_part1_pack/src/main/assets"; O2="$ROOT/ask_model_part2_pack/src/main/assets"
  mkdir -p "$O1" "$O2"
  head -c "$PART_BYTES" "$A/$ASK_FILE" > "$O1/ask-model.part1"
  tail -c +"$((PART_BYTES + 1))" "$A/$ASK_FILE" > "$O2/ask-model.part2"
  [ "$(cat "$O1/ask-model.part1" "$O2/ask-model.part2" | shasum -a 256 | cut -d' ' -f1)" = "$ASK_SHA" ] \
    || { echo "Ask model parts don't rebuild the original file" >&2; exit 1; }
  rm -f "$A/$ASK_FILE" # Keep only the parts.
fi

ls -lh "$ROOT"/*_pack/src/main/assets/*

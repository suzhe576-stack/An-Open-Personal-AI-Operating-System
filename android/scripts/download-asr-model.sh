#!/usr/bin/env bash
# Download the sherpa-onnx bilingual streaming ASR model files needed by Android.
# Source: k2-fsa/sherpa-onnx (Apache-2.0)
set -euo pipefail

ASSET_DIR="$(cd "$(dirname "$0")/../app/src/main/assets/sherpa-onnx-streaming-zipformer-small-bilingual-zh-en" && pwd)"
ARCHIVE="sherpa-onnx-streaming-zipformer-small-bilingual-zh-en-2023-02-16.tar.bz2"
URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${ARCHIVE}"

cd /tmp
if [ ! -f "$ARCHIVE" ]; then
  echo "Downloading $ARCHIVE (~458 MB, only 3 .onnx files are extracted)..."
  curl -L --fail --retry 3 -o "$ARCHIVE" "$URL"
fi

echo "Extracting required files into $ASSET_DIR ..."
tar -xjf "$ARCHIVE" -C "$ASSET_DIR" --strip-components=1 \
  --wildcards "*/encoder-epoch-99-avg-1.int8.onnx" \
  "*/decoder-epoch-99-avg-1.onnx" \
  "*/joiner-epoch-99-avg-1.int8.onnx" \
  "*/tokens.txt"

echo "Done. Model files:"
ls -lh "$ASSET_DIR"

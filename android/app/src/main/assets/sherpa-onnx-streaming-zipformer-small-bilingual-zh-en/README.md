# sherpa-onnx Streaming ASR Model (Bilingual zh-en)

The `.onnx` model weights are **not committed to this repository** (they total ~47 MB).
Download them before building the Android app:

```bash
bash android/scripts/download-asr-model.sh
```

This fetches the official `sherpa-onnx-streaming-zipformer-small-bilingual-zh-en-2023-02-16`
release from [k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0)
and extracts the 4 required files into this directory:

- `encoder-epoch-99-avg-1.int8.onnx`
- `decoder-epoch-99-avg-1.onnx`
- `joiner-epoch-99-avg-1.int8.onnx`
- `tokens.txt` (already included)

See [`THIRD_PARTY_NOTICES.md`](../../../../THIRD_PARTY_NOTICES.md) for license details.

# Standalone Mili TTS

This directory is the only scope of the `feature/mili-tts-standalone` branch's TTS work. It is an independent Rust TTS runtime and CLI; it does not depend on SleepMate, Android, alarms, audio playback UI, or application services.

## Target

- Mili-TTS v0.3.1 bilingual frontends (Mandarin, English, code-switching).
- One shared `zh-en-l1-1` Q8_0 trunk, loaded exactly once.
- Three bundled FiLM adapters: Suqing (苏晴), Linxi (林溪), and Luchuan (陆川).
- Neural Mandarin polyphone/prosody frontend (`mili-yomi-zh`).
- Offline inference and in-memory adapter switching; no adapter downloads.
- A small host CLI first, then a reusable native library/API. Platform bindings are explicitly out of scope until the Rust engine is proven.

## Pinned upstreams

- Mili-TTS source: `kevinzhow/mili-tts@72c36fb7873e4e01b6928cb77bc3e277a4cde4f3`
- FiLM-capable Rust runtime: `kevinzhow/chibi_tts_flutter@f0da3a1bb62d09ccec84401378bc63c64692b373`

Important: the older `chibi_tts_flutter@53753fa...` revision used by the previous SleepMate prototype is not the selected runtime. Mili v0.3.1's own WebAssembly manifest pins the newer `f0da3a1...` revision, and its Rust source uses `chibi_tts::film::FilmAdapter`, `Model::synthesize_with_film`, and the shared trunk + adapter-handle model.

## Model layout

Model files are supplied at build/test time and are not committed:

```
models/
  trunk/mili-tts-zh-en-v0.3.0-trunk-pn1p0-q8_0.gguf
  adapters/
    mili-tts-zh-en-v0.3.0-suqing-pn1p0-q8_0.film.gguf
    mili-tts-zh-en-v0.3.0-linxi-pn1p0-q8_0.film.gguf
    mili-tts-zh-en-v0.3.0-luchuan-pn1p0-q8_0.film.gguf
  yomi/
    mili-yomi-zh-v3-q4_1.gguf
```

The v0.3.1 release fixes the Luchuan adapter while keeping the v0.3.0 trunk, Suqing and Linxi adapters unchanged. Use the v0.3.1 release artifacts/checksums when wiring downloads or CI.

## Acceptance gates

1. Build the Rust workspace against the pinned FiLM-capable runtime.
2. Load the trunk once and all three adapters; reject incompatible/corrupt GGUF files.
3. Run Chinese, English, and mixed-language regression prompts through all three voices.
4. Verify outputs are finite, non-silent, distinct across voices, and deterministic when switching back to a previously selected adapter with a fixed seed.
5. Verify the neural Yomi model is loaded once and frontend falls back safely only when explicitly configured.
6. Measure actual host and Android sizes/performance separately; upstream desktop benchmarks are not Android measurements.

No Android/JNI implementation is considered complete until the native Rust engine passes these gates.

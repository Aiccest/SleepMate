# Standalone Mili TTS

This directory contains an independent Rust TTS engine. It does not depend on SleepMate, Android, alarms, audio playback UI, or application services.

## Target

- Mili-TTS v0.3.1 bilingual engine (Mandarin, English, and code-switching).
- One shared zh-en-l1-1 Q8_0 trunk, loaded once.
- Three bundled FiLM adapters: Suqing (苏晴), Linxi (林溪), and Luchuan (陆川).
- Open-ended voice registry: custom IDs can register additional Mili-compatible FiLM adapters without changing an enum or recompiling the voice list.
- Neural Mandarin polyphone/prosody frontend (mili-yomi-zh v3).
- Offline inference and in-memory adapter switching.
- Reuse the upstream bilingual sentence splitting and token/stress alignment implementation.

## Pinned upstream source

- Mili-TTS: kevinzhow/mili-tts@72c36fb7873e4e01b6928cb77bc3e277a4cde4f3
- FiLM-capable chibi runtime: kevinzhow/chibi_tts_flutter@f0da3a1bb62d09ccec84401378bc63c64692b373
- Model release: Hugging Face kevinzhow/mili-tts@v0.3.1

The upstream Mili WebAssembly crate already contains the full Rust pipeline: bilingual frontend, Yomi integration, trunk loading, FiLM adapter loading, synthesis and peak limiting. This project wraps that engine for a standalone native library rather than duplicating the phonemizer.

The chibi repository stores its Cargo workspace under rust/, and Mili stores its crates in subdirectories. Run the bootstrap script before Cargo commands. It checks out both exact source revisions into the ignored vendor/ directory and patches chibi packages to their actual crate paths.

## Model assets

Run bash ./scripts/download-models.sh to download and SHA-256 verify the immutable v0.3.1 model set. Model files are not committed to Git.

~~~text
models/
  trunk/mili-tts-zh-en-v0.3.0-trunk-pn1p0-q8_0.gguf
  adapters/
    mili-tts-zh-en-v0.3.0-suqing-pn1p0-q8_0.film.gguf
    mili-tts-zh-en-v0.3.0-linxi-pn1p0-q8_0.film.gguf
    mili-tts-zh-en-v0.3.0-luchuan-pn1p0-q8_0.film.gguf
  yomi/mili-yomi-zh-q4_1.gguf
~~~

The v0.3.1 release keeps the v0.3.0 shared trunk and Suqing/Linxi adapters unchanged, and updates the Luchuan adapter. The Yomi Q4_1 file is pinned to the same immutable release revision. Upstream lists the trunk plus three adapters at about 5.45 MB total; Yomi adds another 1.88 MiB, so the complete model set is about 7.4 MB decimal (not counting the Rust runtime or executable).

## Build

~~~sh
cd tts-standalone
bash ./scripts/bootstrap.sh
bash ./scripts/download-models.sh
cargo check
MILI_MODELS_DIR="$PWD/models" cargo test -- --nocapture
~~~

The Rust API accepts model bytes and provides one shared trunk plus a dynamic voice registry. Register the bundled adapters with IDs `suqing`, `linxi`, and `luchuan`; additional compatible adapters can be registered under caller-defined IDs and display names. `register_voice` loads and validates the adapter before publishing it in the registry. Training a new adapter is not part of this inference library: a custom voice must first be produced by a compatible adapter-training/export workflow. File-based model-directory loading and a command-line interface are follow-up work; neither is claimed complete yet.

## Acceptance gates

1. Build the native Rust workspace against the pinned upstream sources.
2. Load the trunk once, Yomi once, and all three adapters; reject corrupt or incompatible GGUF files.
3. Run Chinese, English, and mixed-language regression prompts through all three voices.
4. Verify finite, non-silent, distinct outputs and deterministic switch-back with a fixed seed.
5. Measure actual host and Android sizes/performance separately. Upstream desktop benchmarks are not Android measurements.

The `real_models` integration test loads the pinned trunk, Yomi model, and all three adapters, then synthesizes Mandarin, English, and mixed-language prompts for every voice. CI downloads the small release assets, verifies their SHA-256 digests, and runs this test against the actual GGUF files.

No Android/JNI implementation is considered complete until the native Rust engine passes these gates.

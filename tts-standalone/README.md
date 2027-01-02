# Standalone Mili TTS

This directory contains an independent Rust TTS engine. It does not depend on SleepMate, Android, alarms, audio playback UI, or application services.

## Target

- Mili-TTS v0.3.1 bilingual engine (Mandarin, English, and code-switching).
- One shared zh-en-l1-1 Q8_0 trunk, loaded once.
- Three bundled FiLM adapters: Suqing (苏晴), Linxi (林溪), and Luchuan (陆川).
- Open-ended voice registry for additional compatible FiLM adapters.
- Neural Mandarin polyphone/prosody frontend (mili-yomi-zh v3).
- Offline inference and in-memory adapter switching.
- Sentence-level streaming callback API; chunks can be written or consumed as soon as they are synthesized.

## Pinned upstream source

- Mili-TTS: kevinzhow/mili-tts@72c36fb7873e4e01b6928cb77bc3e277a4cde4f3
- FiLM-capable chibi runtime: kevinzhow/chibi_tts_flutter@f0da3a1bb62d09ccec84401378bc63c64692b373
- Model release: Hugging Face kevinzhow/mili-tts@v0.3.1

The upstream Mili WebAssembly crate contains the bilingual frontend, Yomi integration, trunk loading, FiLM adapter loading, synthesis and peak limiting. This project wraps that engine for a standalone native library.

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

## Build and run

~~~sh
cd tts-standalone
bash ./scripts/bootstrap.sh
bash ./scripts/download-models.sh
cargo check
MILI_MODELS_DIR="$PWD/models" cargo test --release -- --nocapture
cargo run --release --bin mili-tts -- --models models --voice suqing --text "你好，Hello world。" --output speech.wav --benchmark
# Or read a long UTF-8 document without putting it on the command line:
cargo run --release --bin mili-tts -- --models models --voice suqing --text-file ./input.txt --output speech.wav --benchmark
~~~

The benchmark reports first-chunk latency, total synthesis wall time, generated audio duration, and real-time factor (RTF). RTF below 1.0 means synthesis completed faster than real-time on the machine running the command. These are host measurements; Android performance must be measured on the target device.

## Rust API

TtsEngine::from_model_dir("models") loads the shared trunk, Yomi frontend, and three bundled adapters. Additional compatible adapters can be imported with register_voice_file.

For applications that need the complete waveform, use synthesize(). For lower buffering and incremental playback/file writing, use synthesize_streaming():

~~~rust
let summary = engine.synthesize_streaming(
    "第一句。Second sentence. 中英混合。",
    "suqing",
    None,
    0.0,
    1234,
    |chunk| {
        audio_output.write(&chunk.audio)?;
        Ok(())
    },
)?;
println!("{} chunks, {} samples at {} Hz",
    summary.chunks, summary.samples, summary.sample_rate);
~~~

The callback is synchronous and invoked once per sentence. It can forward each sentence-sized waveform to a playback queue or file writer; callback errors stop synthesis. This is sentence-level incremental delivery, not token-level streaming: the upstream model still synthesizes each sentence before delivering that chunk.

The CLI writes mono PCM16 WAV incrementally instead of collecting the entire output waveform in memory. Use exactly one of `--text` and `--text-file`; `--text-file` reads UTF-8 input and is suitable for long documents. WAV data is first written to a unique temporary file beside the destination, finalized, then renamed into place, so synthesis/callback failures do not leave a partial file masquerading as the requested output. To import a compatible adapter for a one-off run, add `--adapter path/to/custom.film.gguf --voice my-voice --voice-name "My Voice"`.

## Acceptance gates

1. Build the native Rust workspace against the pinned upstream sources.
2. Load the trunk once, Yomi once, and all three adapters; reject corrupt or incompatible GGUF files.
3. Run Chinese, English, and mixed-language regression prompts through all three voices.
4. Verify finite/non-silent outputs, peak limiting, distinct voices and deterministic output.
5. Verify streaming chunks concatenate to the same waveform as synthesize().
6. Exercise long-form streaming and ensure callback errors stop generation immediately.
7. Record host first-chunk latency, total synthesis time, audio duration and RTF.
8. Measure host and Android sizes/performance separately. Desktop CI results are not Android measurements.

No Android/JNI implementation is considered complete until the native Rust engine passes these gates.

## Android native build

The runtime crate also emits a `cdylib` so it can be linked as a native shared library. With the Android NDK installed and the Rust target added, build the arm64-v8a library with:

```sh
rustup target add aarch64-linux-android
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android23-clang"
cargo build --release --manifest-path tts-standalone/Cargo.toml --lib --target aarch64-linux-android
```

This produces a native Rust shared library, not yet a JNI/Kotlin API. The Android CI job checks cross-compilation only; loading models and measuring latency/audio on a physical Android device remain separate acceptance gates.

## Independent Android APK

A native, independently installable Android app lives in `android/standalone-app/`. It is not the Flutter CI host and does not depend on SleepMate. The app provides text entry, the three bundled voices, offline synthesis/playback, and import of compatible FiLM adapter files. It packages the five pinned GGUF assets in the APK; first launch copies them into app-private storage before initializing the process-scoped engine.

The CI workflow builds and uploads debug and optimized release APKs. The APKs target arm64-v8a and Android API 23+ (Android 6.0+); devices must run a 64-bit ARM Android userspace. They are intended for sideload testing. CI verifies that both native libraries and every model file are present in the APK. This packaging check is not a substitute for real-device playback validation.

Build locally after installing the Android SDK/NDK and Gradle 8.9:

```sh
bash tts-standalone/scripts/bootstrap.sh
bash tts-standalone/scripts/download-models.sh
# Build the arm64 Rust runtime and copy its .so to android/src/main/jniLibs/arm64-v8a/
gradle --no-daemon -p tts-standalone/android/standalone-app :app:assembleDebug
```

The generated APK is `android/standalone-app/app/build/outputs/apk/debug/app-debug.apk`. Imported adapter files are copied into app-private storage and registered for the current process. The runtime retains aligned model buffers for process lifetime; adapter removal/replacement and reinitializing the engine in the same process are not supported.

## Native C ABI (Flutter / JNI bridge)

The runtime also builds as a native shared library (`cdylib`) and exposes a small
C ABI in `runtime/include/mili_tts.h`. The API supports engine creation from the model directory, sample-rate lookup,
sentence-sized float32 mono PCM callbacks, explicit destruction, dynamic adapter
registration, voice existence checks, and voice metadata enumeration. UTF-8 strings are required. A speed value of zero
selects the engine's language-calibrated default.

Build for Android arm64-v8a (with the Android NDK installed and the Rust target
added):

```sh
cargo build --release --manifest-path tts-standalone/Cargo.toml --lib --target aarch64-linux-android
```

The shared library is
`tts-standalone/target/aarch64-linux-android/release/libmili_tts_standalone.so`. Copy it into
the Android application's `jniLibs/arm64-v8a/` directory and include
`runtime/include/mili_tts.h` from the JNI bridge. The audio callback's sample
pointer is valid only for the duration of the callback; copy samples before
returning if playback is asynchronous.

The repository now includes a minimal Android JNI/AudioTrack bridge under `android/src/main`. The bridge calls the C ABI synchronously and writes each sentence-sized float32 mono chunk to a streaming `AudioTrack`. It is built and ELF-checked in CI together with the Rust runtime.

### Integrate into an Android host

1. Copy the contents of `tts-standalone/android/src/main/` into the Android application's `app/src/main/` directory. This includes the Kotlin class, CMake project, and the `jniLibs` directory created during CI. For a local build, first build the Rust library and copy it to `app/src/main/jniLibs/arm64-v8a/libmili_tts_standalone.so`.
2. In the app module's Gradle configuration, enable CMake and restrict this initial bridge to arm64-v8a:

```kotlin
android {
    defaultConfig {
        minSdk = 23
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake { cppFlags += "-std=c++17" }
        }
    }
    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt") }
    }
}
```

3. Put the complete model directory in app-private storage, preserving the `trunk/`, `yomi/`, and `adapters/` subdirectories, then construct the player with that directory's absolute path.
4. Call synthesis off the main thread. The callback writes synchronously to `AudioTrack`, so synthesis returns after the generated audio has been played or an error occurs:

```kotlin
// Keep one player for the lifetime of the Android process.
// Do not use .use {} or close it after each synthesis.
val player = MiliTtsPlayer(filesDir.resolve("mili-models").absolutePath)
withContext(Dispatchers.IO) {
    player.synthesize("你好，Hello world。", voiceId = "suqing")
}
```

The built-in voice IDs are `suqing`, `linxi`, and `luchuan`. Speed `0f` selects the engine's language-calibrated default. The Android player is process-scoped: do not treat it as `Closeable` and do not close it after each synthesis. Its terminal `shutdownForProcessExit()` method is only for final process teardown; because the pinned runtime retains model buffers for process lifetime, a new engine cannot be initialized in the same process afterward. The JNI bridge targets Android API 23+ and arm64-v8a. API 23 compatibility still requires physical-device validation. A Flutter plugin and Dart MethodChannel client are also included in this package.

### Flutter API

Add the local package to the Flutter application's `pubspec.yaml`:

```yaml
dependencies:
  mili_tts_standalone:
    path: ../path/to/SleepMate/tts-standalone
```

Copy the model asset directory to app-private storage (for example with `path_provider`), then use the Dart client:

```dart
import 'package:mili_tts_standalone/mili_tts.dart';

final tts = MiliTts();
await tts.initialize(modelDirectory: modelsDirectory);
await tts.synthesize(
  text: '你好，Hello world。',
  voiceId: 'suqing',
);
await tts.dispose();
```

The MethodChannel plugin serializes calls on a worker thread. `initialize` loads the model once; `synthesize` resolves after playback drains; `dispose` performs terminal native engine teardown. Supported built-in voice IDs are `suqing`, `linxi`, and `luchuan`. Flutter receives platform errors as `PlatformException`. The pinned upstream runtime retains aligned model buffers for process lifetime, so Android permits only one engine initialization attempt per process. Repeated `initialize` calls using the same model directory are idempotent, including after a FlutterEngine detach/reattach; a different directory is rejected. FlutterEngine detachment does not destroy the process-scoped player. After explicit `dispose`, restart the app process before initializing again. This is an intentional safety limit, not a model-unload implementation.

CI verifies both native shared libraries and uploads them together. It does not replace physical-device testing: model loading, actual AudioTrack output, interruption behavior, latency, memory use, and packaging still need validation on an Android device.


### Android system TTS voices and cancellation

Android system TTS settings expose exactly one selectable locale: Chinese (China, `zh-CN`). English (United States/United Kingdom), Chinese (Taiwan), Chinese (Hong Kong), and language-only requests are not advertised or accepted by the system TTS service. The locale is backed by the single `default` system voice; the actual Suqing, Linxi, Luchuan, or imported adapter is selected in the app's voice picker. Individual adapters are not independently selectable as Android system voices. The bilingual model itself remains capable of reading English and mixed-language text.

System TTS cancellation is cooperative at sentence-chunk boundaries. The upstream native runtime synthesizes a complete sentence before invoking the PCM callback, so `onStop()` cannot interrupt CPU work in the middle of a sentence. A long sentence may therefore continue synthesizing until its next callback before cancellation is observed. Cancellation is not an immediate native abort.

### Voice registry and model-memory lifetime

The Android/Flutter bridge exposes `registerVoice`, `hasVoice`, and `availableVoices` after engine initialization. Adapter registration is append-only for the lifetime of the process: the pinned upstream runtime requires aligned model buffers with a static lifetime and deliberately retains those buffers. Importing an adapter validates the GGUF/FiLM structure against the loaded trunk while its bytes are still ordinarily owned, then retains an aligned buffer only after validation succeeds. This prevents malformed files from consuming process-lifetime aligned memory. If the subsequent upstream registration unexpectedly fails after validation, the retained allocation still cannot be reclaimed; do not repeatedly retry files that fail registration. A failed initial engine load can likewise retain some model buffers, so the Android wrapper deliberately consumes its one initialization attempt even when initialization fails; restart the app process before retrying. Destroying the engine does not reclaim those model/adapter allocations. The Android wrapper enforces one engine initialization attempt per process (including failed initialization attempts) to prevent accidental repeated trunk/model allocation; after `dispose`, a process restart is required before another initialization. Duplicate adapter IDs are rejected before allocating another aligned adapter buffer. Adapter removal/replacement is not currently supported. This memory-lifetime limitation must be resolved or explicitly budgeted before treating unrestricted user imports as production-ready.

# Mili TTS standalone Android app

This is a native Android application, separate from SleepMate and separate from the Flutter CI host. It uses the reusable `:mili-tts-android` library module and bundles the pinned offline model assets into the APK.

## Build

From the repository root:

```sh
bash tts-standalone/scripts/bootstrap.sh
bash tts-standalone/scripts/download-models.sh
# Build the arm64 native runtime first and place it in android/src/main/jniLibs/arm64-v8a/
gradle --no-daemon -p tts-standalone/android/standalone-app :app:assembleDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. First launch copies the verified bundled trunk, Yomi model, and three built-in adapters into app-private storage. Inference and playback are offline. Compatible FiLM adapters can be imported from local document storage.

The runtime retains model buffers for process lifetime. The application therefore keeps one player for the process and does not recreate or dispose it on Activity recreation.

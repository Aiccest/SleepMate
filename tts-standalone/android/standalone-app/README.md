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


## Use Mili as the Android system text-to-speech engine

This APK also registers an Android `TextToSpeechService`, so it can be selected as the
phone's preferred TTS engine (not just used from the Mili app).

1. Install the Mili TTS APK and open it once so the bundled offline models can be installed.
2. Open Android Settings and find **Text-to-speech output** (on many devices:
   **Settings → Accessibility → Text-to-speech output**; Samsung may place it under
   **General management → Text-to-speech**).
3. Under **Preferred engine**, choose **Mili TTS**.
4. The Android system TTS service exposes one system voice for Chinese (China).
   To choose Suqing, Linxi, Luchuan, or an imported adapter, open the Mili TTS app
   and select the voice there. System TTS uses the voice currently selected in the app.
5. Test it with the system **Play** button or an app that uses Android's TextToSpeech API.

The engine is offline after its first-run model installation. System TTS output is
streamed as 16-bit PCM through Android's synthesis callback. The APK is currently
arm64-v8a only. Actual device/OEM settings behavior and audible output still need
verification on physical phones.

import 'package:flutter/services.dart';

/// Flutter MethodChannel client for the standalone offline Mili TTS engine.
///
/// Call [initialize] once with the absolute path to the model directory.
/// [synthesize] completes only after the generated audio has drained from
/// Android AudioTrack. Calls are serialized by the native plugin.
class MiliTts {
  static const MethodChannel _channel = MethodChannel('dev.mili.tts/methods');

  Future<void> initialize({required String modelDirectory}) {
    return _channel.invokeMethod<void>('initialize', {
      'modelDirectory': modelDirectory,
    });
  }

  Future<void> synthesize({
    required String text,
    required String voiceId,
    double speed = 0,
    double pitchShift = 0,
    int seed = 0,
  }) {
    return _channel.invokeMethod<void>('synthesize', {
      'text': text,
      'voiceId': voiceId,
      'speed': speed,
      'pitchShift': pitchShift,
      'seed': seed,
    });
  }

  Future<void> dispose() {
    return _channel.invokeMethod<void>('dispose');
  }
}

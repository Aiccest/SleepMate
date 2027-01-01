import 'package:flutter/services.dart';

/// Metadata for an installed Mili voice.
class MiliVoice {
  const MiliVoice({required this.id, required this.displayName, required this.builtIn});

  final String id;
  final String displayName;
  final bool builtIn;

  factory MiliVoice.fromMap(Map<Object?, Object?> value) => MiliVoice(
        id: value['id']! as String,
        displayName: value['displayName']! as String,
        builtIn: value['builtIn']! as bool,
      );
}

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

  Future<void> registerVoice({
    required String id,
    required String displayName,
    required String adapterPath,
  }) {
    return _channel.invokeMethod<void>('registerVoice', {
      'id': id,
      'displayName': displayName,
      'adapterPath': adapterPath,
    });
  }

  Future<bool> hasVoice({required String id}) async {
    return await _channel.invokeMethod<bool>('hasVoice', {'id': id}) ?? false;
  }

  Future<List<MiliVoice>> availableVoices() async {
    final values = await _channel.invokeListMethod<Object?>('availableVoices');
    return (values ?? const <Object?>[])
        .whereType<Map<Object?, Object?>>()
        .map(MiliVoice.fromMap)
        .toList(growable: false);
  }

  Future<void> dispose() {
    return _channel.invokeMethod<void>('dispose');
  }
}

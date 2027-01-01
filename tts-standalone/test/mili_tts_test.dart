import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mili_tts_standalone/mili_tts.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const channel = MethodChannel('dev.mili.tts/methods');
  final calls = <MethodCall>[];

  setUp(() {
    calls.clear();
    channel.setMockMethodCallHandler((call) async {
      calls.add(call);
      switch (call.method) {
        case 'hasVoice':
          return true;
        case 'availableVoices':
          return <Object?>[
            <String, Object?>{
              'id': 'suqing',
              'displayName': '苏晴',
              'builtIn': true,
            },
            <String, Object?>{
              'id': 'custom',
              'displayName': '自定义',
              'builtIn': false,
            },
          ];
        default:
          return null;
      }
    });
  });

  tearDown(() {
    channel.setMockMethodCallHandler(null);
  });

  test('forwards initialize, synthesize, voice registration and dispose', () async {
    final tts = MiliTts();

    await tts.initialize(modelDirectory: '/data/user/0/app/files/models');
    await tts.synthesize(
      text: '你好，Hello world。',
      voiceId: 'suqing',
      speed: 1.05,
      pitchShift: -0.1,
      seed: 42,
    );
    await tts.registerVoice(
      id: 'custom',
      displayName: '自定义',
      adapterPath: '/data/user/0/app/files/custom.film.gguf',
    );
    expect(await tts.hasVoice(id: 'custom'), isTrue);
    await tts.dispose();

    expect(calls.map((call) => call.method), [
      'initialize',
      'synthesize',
      'registerVoice',
      'hasVoice',
      'dispose',
    ]);
    expect(calls[0].arguments, {
      'modelDirectory': '/data/user/0/app/files/models',
    });
    expect(calls[1].arguments, {
      'text': '你好，Hello world。',
      'voiceId': 'suqing',
      'speed': 1.05,
      'pitchShift': -0.1,
      'seed': 42,
    });
    expect(calls[2].arguments, {
      'id': 'custom',
      'displayName': '自定义',
      'adapterPath': '/data/user/0/app/files/custom.film.gguf',
    });
    expect(calls[3].arguments, {'id': 'custom'});
  });

  test('decodes built-in and imported voice metadata', () async {
    final voices = await MiliTts().availableVoices();

    expect(voices, hasLength(2));
    expect(voices[0].id, 'suqing');
    expect(voices[0].displayName, '苏晴');
    expect(voices[0].builtIn, isTrue);
    expect(voices[1].id, 'custom');
    expect(voices[1].displayName, '自定义');
    expect(voices[1].builtIn, isFalse);
  });
}

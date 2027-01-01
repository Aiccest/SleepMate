use mili_tts_standalone::TtsEngine;
use std::path::PathBuf;

#[test]
fn real_v031_models_load_synthesize_and_hot_swap() {
    let root = match std::env::var("MILI_MODELS_DIR") {
        Ok(root) => root,
        Err(error) => {
            // Local developer runs may omit the large model download, but CI must
            // never report this integration test as passed without loading GGUFs.
            if std::env::var("CI").as_deref() == Ok("true") {
                panic!("MILI_MODELS_DIR is required in CI; refusing to skip real-model coverage ({error})");
            }
            eprintln!("skipping real model test for local run: MILI_MODELS_DIR is not set");
            return;
        }
    };
    let root = PathBuf::from(root);
    let mut engine = TtsEngine::from_model_dir(&root).expect("load trunk, Yomi, and bundled voices");
    assert_eq!(engine.sample_rate(), 24_000);

    let official = engine.available_voices();
    assert_eq!(official.len(), 3);
    assert!(official.iter().all(|voice| voice.built_in));

    engine.register_voice_file(
        "my-imported-voice",
        "导入的自定义音色",
        root.join("adapters/mili-tts-zh-en-v0.3.0-suqing-pn1p0-q8_0.film.gguf"),
    ).expect("register external adapter");
    let missing_adapter = root.join("adapters/this-file-must-not-be-read.gguf");
    let duplicate_error = engine.register_voice_file(
        "my-imported-voice",
        "Duplicate ID",
        &missing_adapter,
    ).expect_err("duplicate voice ID must be rejected before reading or allocating an adapter");
    assert!(duplicate_error.contains("already registered"));
    let blank_id_error = engine.register_voice_file(
        "   ",
        "Blank ID",
        &missing_adapter,
    ).expect_err("blank voice ID must be rejected before reading an adapter");
    assert!(blank_id_error.contains("must not be empty"));

    let too_long_id = "v".repeat(1024);
    let long_id_error = engine.register_voice_file(
        &too_long_id,
        "Long ID",
        &missing_adapter,
    ).expect_err("voice ID over 1023 UTF-8 bytes must be rejected before reading an adapter");
    assert!(long_id_error.contains("voice id exceeds the 1023-byte UTF-8 limit"));

    let too_long_name = "n".repeat(1024);
    let long_name_error = engine.register_voice_file(
        "long-display-name",
        &too_long_name,
        &missing_adapter,
    ).expect_err("display name over 1023 UTF-8 bytes must be rejected before reading an adapter");
    assert!(long_name_error.contains("voice display name exceeds the 1023-byte UTF-8 limit"));

    assert!(engine.has_voice("my-imported-voice"));
    assert_eq!(engine.available_voices().len(), 4);
    assert!(engine.available_voices().iter().any(|voice| voice.id == "my-imported-voice" && !voice.built_in));

    let prompts = [
        ("zh", "我们的太阳系有八大行星：水星、金星、地球。"),
        ("en", "Have you ever noticed how quiet the city feels right after an evening summer rain?"),
        ("cs", "这个 audio pipeline 的 latency 非常低：不仅支持离线推理，还能实时切换三个不同的 voice。"),
    ];

    for (language, text) in prompts {
        let mut audio_by_voice = Vec::new();
        for voice_id in ["suqing", "linxi", "luchuan"] {
            let speech = engine.synthesize(text, voice_id, None, 0.0, 1234)
                .unwrap_or_else(|e| panic!("{language}/{voice_id} synthesis failed: {e}"));
            assert!(!speech.audio.is_empty(), "{language}/{voice_id} returned no audio");
            assert!(speech.audio.iter().all(|sample| sample.is_finite()), "{language}/{voice_id} returned NaN/Inf");
            let peak = speech.audio.iter().fold(0.0f32, |max, sample| max.max(sample.abs()));
            let rms = (speech.audio.iter().map(|sample| sample * sample).sum::<f32>() / speech.audio.len() as f32).sqrt();
            assert!(peak <= 0.99001, "{language}/{voice_id} peak {peak} exceeds limiter");
            assert!(rms > 0.001, "{language}/{voice_id} is silent or near-silent: RMS={rms}");
            audio_by_voice.push((voice_id, speech.audio));
        }

        assert_ne!(audio_by_voice[0].1, audio_by_voice[1].1, "{language}: Suqing and Linxi should differ");
        assert_ne!(audio_by_voice[0].1, audio_by_voice[2].1, "{language}: Suqing and Luchuan should differ");
        assert_ne!(audio_by_voice[1].1, audio_by_voice[2].1, "{language}: Linxi and Luchuan should differ");

        let imported = engine.synthesize(text, "my-imported-voice", None, 0.0, 1234).expect("synthesize imported adapter");
        assert_eq!(imported.audio, audio_by_voice[0].1, "{language}: imported adapter mismatch");
        let repeated = engine.synthesize(text, "suqing", None, 0.0, 1234).expect("repeat Suqing");
        assert_eq!(repeated.audio, audio_by_voice[0].1, "{language}: voice switch changed deterministic output");

        let mut streamed_audio = Vec::new();
        let mut chunk_indices = Vec::new();
        let summary = engine.synthesize_streaming(text, "suqing", None, 0.0, 1234, |chunk| {
            chunk_indices.push(chunk.sentence_index);
            streamed_audio.extend_from_slice(&chunk.audio);
            Ok(())
        }).expect("streaming synthesis");
        assert_eq!(streamed_audio, audio_by_voice[0].1, "{language}: streaming waveform differs");
        assert_eq!(summary.samples, streamed_audio.len());
        assert_eq!(summary.chunks, chunk_indices.len());
        assert_eq!(chunk_indices, (0..summary.chunks).collect::<Vec<_>>());
        assert_eq!(summary.sample_rate, 24_000);
    }

    // Long-form regression: make sure a sequence of short sentences is emitted
    // incrementally and can be consumed without collecting a full Speech object.
    let long_text = "今天天气很好，我们开始测试长文本合成。".repeat(12);
    let mut long_chunks = 0usize;
    let mut long_samples = 0usize;
    let long_summary = engine.synthesize_streaming(&long_text, "suqing", None, 0.0, 9876, |chunk| {
        assert_eq!(chunk.sentence_index, long_chunks);
        long_chunks += 1;
        long_samples += chunk.audio.len();
        Ok(())
    }).expect("long text streaming synthesis");
    assert!(long_chunks >= 12, "expected sentence chunks, got {long_chunks}");
    assert_eq!(long_summary.chunks, long_chunks);
    assert_eq!(long_summary.samples, long_samples);
    assert!(long_samples > 24_000, "expected more than one second of audio");

    // A consumer error must stop the stream immediately and be returned unchanged.
    let mut callbacks = 0usize;
    let error = engine.synthesize_streaming(
        "第一句。第二句。第三句。", "suqing", None, 0.0, 42,
        |_chunk| {
            callbacks += 1;
            Err("consumer stopped".to_string())
        },
    ).expect_err("callback error should abort synthesis");
    assert_eq!(error, "consumer stopped");
    assert_eq!(callbacks, 1, "synthesis continued after callback requested stop");
}

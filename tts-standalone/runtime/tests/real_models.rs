use mili_tts_standalone::TtsEngine;
use std::path::PathBuf;

#[test]
fn real_v031_models_load_synthesize_and_hot_swap() {
    let Ok(root) = std::env::var("MILI_MODELS_DIR") else {
        eprintln!("skipping real model test: MILI_MODELS_DIR is not set");
        return;
    };
    let root = PathBuf::from(root);

    // Exercise the same directory-based API that standalone library consumers use.
    let mut engine = TtsEngine::from_model_dir(&root).expect("load trunk, Yomi, and bundled voices");
    assert_eq!(engine.sample_rate(), 24_000);

    let official = engine.available_voices();
    assert_eq!(official.len(), 3);
    assert!(official.iter().all(|voice| voice.built_in));

    // Import a compatible adapter under an arbitrary ID. It is intentionally the same
    // Suqing adapter here so the imported voice should reproduce Suqing bit-for-bit.
    engine.register_voice_file(
        "my-imported-voice",
        "导入的自定义音色",
        root.join("adapters/mili-tts-zh-en-v0.3.0-suqing-pn1p0-q8_0.film.gguf"),
    ).expect("register external adapter");
    assert!(engine.has_voice("my-imported-voice"));
    assert_eq!(engine.available_voices().len(), 4);
    assert!(engine.available_voices().iter().any(|voice| {
        voice.id == "my-imported-voice" && !voice.built_in
    }));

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

        // Imported adapter and the original adapter are expected to match exactly.
        let imported = engine.synthesize(text, "my-imported-voice", None, 0.0, 1234)
            .expect("synthesize imported adapter");
        assert_eq!(imported.audio, audio_by_voice[0].1, "{language}: imported adapter mismatch");

        // Switching away and back with the same seed must be deterministic.
        let repeated = engine.synthesize(text, "suqing", None, 0.0, 1234).expect("repeat Suqing");
        assert_eq!(repeated.audio, audio_by_voice[0].1, "{language}: voice switch changed deterministic output");
    }
}

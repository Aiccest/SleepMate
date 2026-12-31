use mili_tts_standalone::TtsEngine;
use std::{fs, path::PathBuf};

fn leak_file(path: PathBuf) -> &'static [u8] {
    let bytes = fs::read(&path).unwrap_or_else(|e| panic!("read {}: {e}", path.display()));
    chibi_core::memory::leak_aligned(&bytes)
}

#[test]
fn real_v031_models_load_synthesize_and_hot_swap() {
    let Ok(root) = std::env::var("MILI_MODELS_DIR") else {
        eprintln!("skipping real model test: MILI_MODELS_DIR is not set");
        return;
    };
    let root = PathBuf::from(root);

    let trunk = leak_file(root.join("trunk/mili-tts-zh-en-v0.3.0-trunk-pn1p0-q8_0.gguf"));
    let yomi = leak_file(root.join("yomi/mili-yomi-zh-q4_1.gguf"));

    let mut engine = TtsEngine::from_trunk_bytes(trunk).expect("load shared trunk");
    assert_eq!(engine.sample_rate(), 24_000);
    engine.load_yomi_bytes(&yomi).expect("load neural Yomi frontend");

    let adapters = [
        ("suqing", "苏晴", "adapters/mili-tts-zh-en-v0.3.0-suqing-pn1p0-q8_0.film.gguf"),
        ("linxi", "林溪", "adapters/mili-tts-zh-en-v0.3.0-linxi-pn1p0-q8_0.film.gguf"),
        ("luchuan", "陆川", "adapters/mili-tts-zh-en-v0.3.0-luchuan-pn1p0-q8_0.film.gguf"),
    ];

    for (id, name, relative) in adapters {
        let bytes = leak_file(root.join(relative));
        engine.register_voice(id, name, bytes, true).unwrap_or_else(|e| panic!("register {id}: {e}"));
    }

    let voices = engine.available_voices();
    assert_eq!(voices.len(), 3);
    assert!(voices.iter().all(|voice| voice.built_in));

    let prompts = [
        ("zh", "我们的太阳系有八大行星：水星、金星、地球。"),
        ("en", "Have you ever noticed how quiet the city feels right after an evening summer rain?"),
        ("cs", "这个 audio pipeline 的 latency 非常低：不仅支持离线推理，还能实时切换三个不同的 voice。"),
    ];

    for (language, text) in prompts {
        let mut audio_by_voice = Vec::new();
        for (voice_id, _, _) in adapters {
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

        // Switching away and back with the same seed must be deterministic.
        let repeated = engine.synthesize(text, "suqing", None, 0.0, 1234).expect("repeat Suqing");
        assert_eq!(repeated.audio, audio_by_voice[0].1, "{language}: voice switch changed deterministic output");
    }
}

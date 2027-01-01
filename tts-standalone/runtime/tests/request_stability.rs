use mili_tts_standalone::TtsEngine;
use std::path::PathBuf;

fn load_real_engine() -> Option<TtsEngine> {
    let root = match std::env::var("MILI_MODELS_DIR") {
        Ok(root) => PathBuf::from(root),
        Err(error) if std::env::var("CI").as_deref() == Ok("true") => {
            panic!("MILI_MODELS_DIR is required in CI; refusing to skip request validation ({error})");
        }
        Err(_) => {
            eprintln!("skipping real-model request validation: MILI_MODELS_DIR is not set");
            return None;
        }
    };
    Some(TtsEngine::from_model_dir(root).expect("load pinned v0.3.1 model assets"))
}

#[test]
fn rejects_invalid_requests_before_running_inference() {
    let Some(engine) = load_real_engine() else { return };

    assert!(engine.synthesize("", "suqing", None, 0.0, 1)
        .err().expect("empty text must fail").contains("text must not be empty"));
    assert!(engine.synthesize("hello", "missing-voice", None, 0.0, 1)
        .err().expect("unknown voice must fail").contains("not registered"));

    for speed in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY, 0.0, -0.5] {
        let error = engine.synthesize("hello", "suqing", Some(speed), 0.0, 1)
            .err().expect("invalid speed must be rejected");
        assert!(error.contains("speed must be a finite positive number"), "unexpected speed error: {error}");
    }

    for pitch in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
        let error = engine.synthesize("hello", "suqing", None, pitch, 1)
            .err().expect("non-finite pitch must be rejected");
        assert!(error.contains("pitch_shift must be finite"), "unexpected pitch error: {error}");
    }
}

#[test]
fn repeated_synthesis_is_finite_nonempty_and_deterministic() {
    let Some(engine) = load_real_engine() else { return };
    let prompt = "连续合成稳定性测试。This checks repeated inference on one engine.";

    let baseline = engine.synthesize(prompt, "suqing", None, 0.0, 0x5eed)
        .expect("baseline synthesis");
    assert!(!baseline.audio.is_empty());
    assert!(baseline.audio.iter().all(|sample| sample.is_finite()));
    assert!(baseline.audio.iter().any(|sample| sample.abs() > 1.0e-7));

    for iteration in 0..5 {
        let repeated = engine.synthesize(prompt, "suqing", None, 0.0, 0x5eed)
            .unwrap_or_else(|error| panic!("iteration {iteration} failed: {error}"));
        assert!(!repeated.audio.is_empty(), "iteration {iteration} returned no audio");
        assert!(repeated.audio.iter().all(|sample| sample.is_finite()),
            "iteration {iteration} returned NaN/Inf");
        assert_eq!(repeated.audio, baseline.audio,
            "fixed-seed output changed on iteration {iteration}");
    }
}

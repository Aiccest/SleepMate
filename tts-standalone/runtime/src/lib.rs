//! Standalone native wrapper around the upstream Mili v0.3.1 Rust engine.
//! This crate intentionally has no dependency on SleepMate or Android.

use std::{collections::HashMap, path::Path};
use mili_web::Mili;

mod ffi;

fn read_model_file(path: &Path) -> Result<Vec<u8>, String> {
    std::fs::read(path)
        .map_err(|error| format!("failed to read model {}: {error}", path.display()))
}

fn validate_trunk_bytes(trunk_bytes: &[u8]) -> Result<(), String> {
    // Validate the complete model layout while the file is still ordinarily owned.
    let trunk_file = chibi_core::gguf::read(trunk_bytes)?;
    let _trunk = chibi_tts::model::Model::new(&trunk_file)?;
    Ok(())
}

fn validate_adapter_bytes(trunk_bytes: &[u8], adapter_bytes: &[u8]) -> Result<(), String> {
    // Use the exact upstream GGUF and FiLM validation while bytes are still owned.
    let trunk_file = chibi_core::gguf::read(trunk_bytes)?;
    let trunk = chibi_tts::model::Model::new(&trunk_file)?;
    let adapter_file = chibi_core::gguf::read(adapter_bytes)?;
    let _adapter = chibi_tts::film::FilmAdapter::new(&adapter_file, &trunk.config)?;
    Ok(())
}

pub type VoiceId = String;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VoiceInfo {
    pub id: VoiceId,
    pub display_name: String,
    pub built_in: bool,
}

/// One sentence-sized unit emitted by the streaming synthesis API.
#[derive(Debug, Clone)]
pub struct SpeechChunk {
    pub sentence_index: usize,
    pub audio: Vec<f32>,
    pub durations: Vec<u32>,
    pub f0: Vec<f32>,
}

/// Aggregate information returned after all streaming chunks have been delivered.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SpeechSummary {
    pub chunks: usize,
    pub samples: usize,
    pub sample_rate: u32,
}

pub struct Speech {
    pub audio: Vec<f32>,
    pub durations: Vec<u32>,
    pub f0: Vec<f32>,
}

struct RegisteredVoice {
    info: VoiceInfo,
    adapter_handle: usize,
}

pub struct TtsEngine {
    engine: Mili,
    trunk_bytes: &'static [u8],
    voices: HashMap<VoiceId, RegisteredVoice>,
}

// The JNI voice-info bridge currently copies each UTF-8 field into a 1024-byte
// caller-owned buffer, including the trailing NUL byte.
const MAX_VOICE_METADATA_BYTES: usize = 1023;

fn validate_voice_metadata(id: &str, display_name: &str) -> Result<(), String> {
    if id.trim().is_empty() {
        return Err("voice id must not be empty".to_string());
    }
    if display_name.trim().is_empty() {
        return Err("voice display name must not be empty".to_string());
    }
    if id.len() > MAX_VOICE_METADATA_BYTES {
        return Err(format!("voice id exceeds the {}-byte UTF-8 limit", MAX_VOICE_METADATA_BYTES));
    }
    if display_name.len() > MAX_VOICE_METADATA_BYTES {
        return Err(format!("voice display name exceeds the {}-byte UTF-8 limit", MAX_VOICE_METADATA_BYTES));
    }
    Ok(())
}

impl TtsEngine {
    /// Load the complete bundled model directory: one trunk, one Yomi frontend, and
    /// the three official FiLM adapters. Model buffers remain aligned and alive
    /// for the process lifetime, as required by the upstream runtime.
    pub fn from_model_dir(root: impl AsRef<Path>) -> Result<Self, String> {
        let root = root.as_ref();
        // Yomi's upstream loader copies into its own aligned, RAII-managed storage.
        // Load it before retaining the trunk so a malformed Yomi file cannot leak trunk memory.
        let yomi_path = root.join("yomi/mili-yomi-zh-q4_1.gguf");
        let yomi = read_model_file(&yomi_path)?;
        let mut engine = Mili::new();
        engine.load_yomi_bytes(&yomi)
            .map_err(|error| format!("invalid Yomi model {}: {error}", yomi_path.display()))?;

        // Validate every bundled file while all buffers are still ordinarily owned.
        // A missing or malformed adapter must not leak the already-read trunk or earlier adapters.
        let trunk_path = root.join("trunk/mili-tts-zh-en-v0.3.0-trunk-pn1p0-q8_0.gguf");
        let trunk = read_model_file(&trunk_path)?;
        validate_trunk_bytes(&trunk)
            .map_err(|error| format!("invalid trunk model {}: {error}", trunk_path.display()))?;

        let built_in = [
            ("suqing", "苏晴", "adapters/mili-tts-zh-en-v0.3.0-suqing-pn1p0-q8_0.film.gguf"),
            ("linxi", "林溪", "adapters/mili-tts-zh-en-v0.3.0-linxi-pn1p0-q8_0.film.gguf"),
            ("luchuan", "陆川", "adapters/mili-tts-zh-en-v0.3.0-luchuan-pn1p0-q8_0.film.gguf"),
        ];
        let mut adapters = Vec::with_capacity(built_in.len());
        for (id, name, relative_path) in built_in {
            let path = root.join(relative_path);
            let adapter = read_model_file(&path)?;
            validate_adapter_bytes(&trunk, &adapter)
                .map_err(|error| format!("invalid adapter {}: {error}", path.display()))?;
            adapters.push((id, name, adapter));
        }

        // All fallible file reads and model-format validation are complete.
        let trunk = chibi_core::memory::leak_aligned(&trunk);
        engine.load_trunk_static(trunk)?;
        let mut engine = Self { engine, trunk_bytes: trunk, voices: HashMap::new() };
        for (id, name, adapter) in adapters {
            let adapter = chibi_core::memory::leak_aligned(&adapter);
            engine.register_voice(id, name, adapter, true)?;
        }
        Ok(engine)
    }

    pub fn register_voice_file(
        &mut self,
        id: impl Into<String>,
        display_name: impl Into<String>,
        path: impl AsRef<Path>,
    ) -> Result<(), String> {
        let id = id.into();
        let display_name = display_name.into();
        validate_voice_metadata(&id, &display_name)?;
        if self.voices.contains_key(&id) {
            return Err(format!("voice '{}' is already registered", id));
        }
        // Validate with the same upstream loader before allocating process-lifetime memory.
        let path = path.as_ref();
        let bytes = read_model_file(path)?;
        validate_adapter_bytes(self.trunk_bytes, &bytes)
            .map_err(|error| format!("invalid adapter {}: {error}", path.display()))?;
        let bytes = chibi_core::memory::leak_aligned(&bytes);
        self.register_voice(id, display_name, bytes, false)
    }

    pub fn from_trunk_bytes(bytes: &'static [u8]) -> Result<Self, String> {
        let mut engine = Mili::new();
        engine.load_trunk_static(bytes)?;
        Ok(Self { engine, trunk_bytes: bytes, voices: HashMap::new() })
    }

    pub fn load_yomi_bytes(&mut self, bytes: &[u8]) -> Result<(), String> {
        self.engine.load_yomi_bytes(bytes)
    }

    pub fn register_voice(
        &mut self,
        id: impl Into<String>,
        display_name: impl Into<String>,
        bytes: &'static [u8],
        built_in: bool,
    ) -> Result<(), String> {
        let id = id.into();
        let display_name = display_name.into();
        validate_voice_metadata(&id, &display_name)?;
        if self.voices.contains_key(&id) {
            return Err(format!("voice '{}' is already registered", id));
        }
        let adapter_handle = self.engine.load_adapter_static(bytes)?;
        let info = VoiceInfo { id: id.clone(), display_name, built_in };
        self.voices.insert(id, RegisteredVoice { info, adapter_handle });
        Ok(())
    }

    pub fn available_voices(&self) -> Vec<VoiceInfo> {
        let mut voices: Vec<_> = self.voices.values().map(|v| v.info.clone()).collect();
        voices.sort_by(|a, b| a.id.cmp(&b.id));
        voices
    }

    pub fn has_voice(&self, id: &str) -> bool {
        self.voices.contains_key(id)
    }

    pub fn sample_rate(&self) -> u32 {
        self.engine.sample_rate()
    }

    fn validate_request(&self, text: &str, voice_id: &str, speed_override: Option<f32>, pitch_shift: f32) -> Result<usize, String> {
        if text.trim().is_empty() {
            return Err("text must not be empty".to_string());
        }
        if !pitch_shift.is_finite() {
            return Err("pitch_shift must be finite".to_string());
        }
        if let Some(speed) = speed_override {
            if !speed.is_finite() || speed <= 0.0 {
                return Err("speed must be a finite positive number".to_string());
            }
        }
        self.voices.get(voice_id)
            .map(|voice| voice.adapter_handle)
            .ok_or_else(|| format!("voice adapter '{}' is not registered", voice_id))
    }

    /// Synthesize sentence-sized chunks as soon as each sentence is ready.
    /// The callback is synchronous and can forward chunks to a playback queue or file.
    /// Returning an error from the callback stops synthesis and propagates that error.
    /// This is sentence-level delivery, not token-level streaming.
    pub fn synthesize_streaming<F>(
        &self,
        text: &str,
        voice_id: &str,
        speed_override: Option<f32>,
        pitch_shift: f32,
        seed: u32,
        mut on_chunk: F,
    ) -> Result<SpeechSummary, String>
    where
        F: FnMut(&SpeechChunk) -> Result<(), String>,
    {
        let adapter = self.validate_request(text, voice_id, speed_override, pitch_shift)?;
        let sentences = self.engine.read_bilingual(text);
        if sentences.is_empty() {
            return Err("text did not produce any pronounceable sentences".to_string());
        }

        let mut total_samples = 0usize;
        let mut chunk_count = 0usize;

        for (index, sentence) in sentences.iter().enumerate() {
            let speed = speed_override.unwrap_or(sentence.default_speed);
            if !speed.is_finite() || speed <= 0.0 {
                return Err("speed must be a finite positive number".to_string());
            }
            let result = self.engine.synthesize_with_adapter(
                &sentence.symbols, &sentence.tones, adapter, speed, pitch_shift,
                seed.wrapping_add(index as u32),
            )?;
            let chunk = SpeechChunk {
                sentence_index: index,
                audio: result.audio().to_vec(),
                durations: result.durations().to_vec(),
                f0: result.f0().to_vec(),
            };
            if chunk.audio.is_empty() {
                return Err(format!("synthesis returned an empty audio chunk at sentence {index}"));
            }
            if chunk.audio.iter().any(|sample| !sample.is_finite()) {
                return Err(format!("synthesis returned non-finite audio at sentence {index}"));
            }
            total_samples = total_samples.saturating_add(chunk.audio.len());
            on_chunk(&chunk)?;
            chunk_count += 1;
        }

        if total_samples == 0 {
            return Err("synthesis returned no audio samples".to_string());
        }
        Ok(SpeechSummary { chunks: chunk_count, samples: total_samples, sample_rate: self.sample_rate() })
    }

    /// Convenience API that collects all sentence chunks into one waveform.
    pub fn synthesize(
        &self,
        text: &str,
        voice_id: &str,
        speed_override: Option<f32>,
        pitch_shift: f32,
        seed: u32,
    ) -> Result<Speech, String> {
        let mut speech = Speech { audio: Vec::new(), durations: Vec::new(), f0: Vec::new() };
        self.synthesize_streaming(text, voice_id, speed_override, pitch_shift, seed, |chunk| {
            speech.audio.extend_from_slice(&chunk.audio);
            speech.durations.extend_from_slice(&chunk.durations);
            speech.f0.extend_from_slice(&chunk.f0);
            Ok(())
        })?;
        Ok(speech)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn real_yomi_frontend_resolves_polyphones_and_emits_prosodic_boundaries() {
        let root = match std::env::var("MILI_MODELS_DIR") {
            Ok(root) => root,
            Err(error) => {
                if std::env::var("CI").as_deref() == Ok("true") {
                    panic!("MILI_MODELS_DIR is required in CI for Yomi frontend coverage ({error})");
                }
                eprintln!("skipping real Yomi frontend test: MILI_MODELS_DIR is not set");
                return;
            }
        };
        let engine = TtsEngine::from_model_dir(root).expect("load trunk, Yomi, and bundled voices");

        // The three context-dependent readings are xing2, hang2, and hang2.
        // Inspect frontend output directly rather than inferring pronunciation from audio.
        let text = "一行人去中国银行，行长出来迎接";
        let sentences = engine.engine.read_bilingual(text);
        assert_eq!(sentences.len(), 1, "polyphone prompt should remain one sentence");
        let pinyin = &sentences[0].pinyin;
        assert!(pinyin.iter().any(|p| p == "xing2"), "expected 行 in 一行人 to resolve as xing2; got {pinyin:?}");
        assert!(
            pinyin.iter().filter(|p| p.as_str() == "hang2").count() >= 2,
            "expected 银行 and 行长 to resolve as hang2; got {pinyin:?}"
        );

        // Verify punctuation and neural prosodic break tokens survive bilingual
        // sentence reading; this checks frontend structure, not subjective audio quality.
        let prosody = engine.engine.read_bilingual(
            "今天，我们先读短句。接下来读一个更长的句子，看看停顿是否合理。"
        );
        assert!(!prosody.is_empty(), "Chinese prosody prompt produced no sentences");
        let symbols: Vec<&str> = prosody.iter().flat_map(|s| s.symbols.iter().map(String::as_str)).collect();
        assert!(symbols.iter().any(|s| *s == ","), "Chinese comma was lost: {symbols:?}");
        assert!(symbols.iter().any(|s| *s == "."), "Chinese full stop was lost: {symbols:?}");
        assert!(
            symbols.iter().any(|s| *s == "#1" || *s == "#2"),
            "expected at least one prosodic break token; got {symbols:?}"
        );

        let mixed = engine.engine.read_bilingual(
            "这个 audio pipeline 的 latency 很低，我们继续测试 streaming output。"
        );
        assert!(!mixed.is_empty(), "mixed-language prompt produced no sentences");
        assert!(
            mixed.iter().any(|s| s.language == "cs"),
            "expected code-switched frontend sentence; got {:?}",
            mixed.iter().map(|s| s.language).collect::<Vec<_>>()
        );
    }

    #[test]
    fn voice_ids_are_open_ended_strings_not_a_fixed_enum() {
        let custom = VoiceInfo {
            id: "my-custom-voice".to_string(),
            display_name: "My Custom Voice".to_string(),
            built_in: false,
        };
        assert_eq!(custom.id, "my-custom-voice");
        assert!(!custom.built_in);
    }

    #[test]
    fn empty_voice_id_is_rejected_before_loading_adapter() {
        assert!(validate_voice_metadata("   ", "Voice").is_err());
    }

    #[test]
    fn voice_metadata_must_fit_the_jni_utf8_buffers() {
        let max = "v".repeat(MAX_VOICE_METADATA_BYTES);
        let too_long = "v".repeat(MAX_VOICE_METADATA_BYTES + 1);
        assert!(validate_voice_metadata(&max, "Voice").is_ok());
        assert!(validate_voice_metadata(&too_long, "Voice").is_err());
        assert!(validate_voice_metadata("voice", &too_long).is_err());

        // The limit is in UTF-8 bytes, not Unicode scalar values.
        let multibyte = "音".repeat(MAX_VOICE_METADATA_BYTES / 3 + 1);
        assert!(validate_voice_metadata("voice", &multibyte).is_err());
    }
}

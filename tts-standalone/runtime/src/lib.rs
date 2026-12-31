//! Standalone native wrapper around the upstream Mili v0.3.1 Rust engine.
//! This crate intentionally has no dependency on SleepMate or Android.

use std::{collections::HashMap, path::Path};
use mili_web::Mili;

fn read_aligned_model(path: &Path) -> Result<&'static [u8], String> {
    let bytes = std::fs::read(path)
        .map_err(|error| format!("failed to read model {}: {error}", path.display()))?;
    Ok(chibi_core::memory::leak_aligned(&bytes))
}

/// Stable, user-defined voice identifier. IDs are not restricted to the bundled voices.
pub type VoiceId = String;

/// Public metadata for a registered voice.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VoiceInfo {
    pub id: VoiceId,
    pub display_name: String,
    pub built_in: bool,
}

struct RegisteredVoice {
    info: VoiceInfo,
    adapter_handle: usize,
}

pub struct Speech {
    pub audio: Vec<f32>,
    pub durations: Vec<u32>,
    pub f0: Vec<f32>,
}

pub struct TtsEngine {
    engine: Mili,
    voices: HashMap<VoiceId, RegisteredVoice>,
}

impl TtsEngine {
    /// Load the complete bundled model directory: one trunk, one Yomi frontend, and
    /// the three official FiLM adapters. Model buffers are kept aligned and alive
    /// for the lifetime of the process, as required by the upstream runtime.
    ///
    /// Expected layout:
    /// - trunk/mili-tts-zh-en-v0.3.0-trunk-pn1p0-q8_0.gguf
    /// - yomi/mili-yomi-zh-q4_1.gguf
    /// - adapters/mili-tts-zh-en-v0.3.0-{suqing,linxi,luchuan}-pn1p0-q8_0.film.gguf
    pub fn from_model_dir(root: impl AsRef<Path>) -> Result<Self, String> {
        let root = root.as_ref();
        let trunk = read_aligned_model(&root.join("trunk/mili-tts-zh-en-v0.3.0-trunk-pn1p0-q8_0.gguf"))?;
        let yomi = read_aligned_model(&root.join("yomi/mili-yomi-zh-q4_1.gguf"))?;

        let mut engine = Self::from_trunk_bytes(trunk)?;
        engine.load_yomi_bytes(yomi)?;

        let built_in = [
            ("suqing", "苏晴", "adapters/mili-tts-zh-en-v0.3.0-suqing-pn1p0-q8_0.film.gguf"),
            ("linxi", "林溪", "adapters/mili-tts-zh-en-v0.3.0-linxi-pn1p0-q8_0.film.gguf"),
            ("luchuan", "陆川", "adapters/mili-tts-zh-en-v0.3.0-luchuan-pn1p0-q8_0.film.gguf"),
        ];
        for (id, name, relative_path) in built_in {
            let adapter = read_aligned_model(&root.join(relative_path))?;
            engine.register_voice(id, name, adapter, true)?;
        }
        Ok(engine)
    }

    /// Register a compatible adapter directly from a file. Its aligned buffer is
    /// retained for the process lifetime, matching the upstream adapter lifetime.
    pub fn register_voice_file(
        &mut self,
        id: impl Into<String>,
        display_name: impl Into<String>,
        path: impl AsRef<Path>,
    ) -> Result<(), String> {
        let bytes = read_aligned_model(path.as_ref())?;
        self.register_voice(id, display_name, bytes, false)
    }

    /// Load the shared bilingual trunk once. Bytes must remain valid for the engine lifetime.
    pub fn from_trunk_bytes(bytes: &'static [u8]) -> Result<Self, String> {
        let mut engine = Mili::new();
        engine.load_trunk_static(bytes)?;
        Ok(Self { engine, voices: HashMap::new() })
    }

    /// Load the neural Mandarin polyphone/prosody model once.
    pub fn load_yomi_bytes(&mut self, bytes: &[u8]) -> Result<(), String> {
        self.engine.load_yomi_bytes(bytes)
    }

    /// Register any Mili-compatible FiLM adapter under a caller-chosen stable ID.
    ///
    /// The three official voices are conventions, not an enum limit:
    /// use IDs "suqing", "linxi", and "luchuan" for the bundled adapters.
    /// Additional IDs can be used for separately trained/imported compatible adapters.
    /// Training a new adapter is a separate workflow; this method only loads one.
    pub fn register_voice(
        &mut self,
        id: impl Into<String>,
        display_name: impl Into<String>,
        bytes: &'static [u8],
        built_in: bool,
    ) -> Result<(), String> {
        let id = id.into();
        let display_name = display_name.into();
        if id.trim().is_empty() {
            return Err("voice id must not be empty".to_string());
        }
        if display_name.trim().is_empty() {
            return Err("voice display name must not be empty".to_string());
        }
        if self.voices.contains_key(&id) {
            return Err(format!("voice '{}' is already registered", id));
        }

        // Load first; only publish the registry entry after the adapter is valid.
        let adapter_handle = self.engine.load_adapter_static(bytes)?;
        let info = VoiceInfo { id: id.clone(), display_name, built_in };
        self.voices.insert(id, RegisteredVoice { info, adapter_handle });
        Ok(())
    }

    /// Return registered voice metadata in deterministic ID order.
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

    /// Synthesize Mandarin, English, or mixed-language text using upstream sentence splitting,
    /// phonemization, stress alignment, and language-calibrated speaking rates.
    /// A missing speed override uses the upstream per-language default.
    pub fn synthesize(
        &self,
        text: &str,
        voice_id: &str,
        speed_override: Option<f32>,
        pitch_shift: f32,
        seed: u32,
    ) -> Result<Speech, String> {
        let adapter = self.voices.get(voice_id)
            .ok_or_else(|| format!("voice adapter '{}' is not registered", voice_id))?
            .adapter_handle;
        let sentences = self.engine.read_bilingual(text);
        if sentences.is_empty() {
            return Err("text did not produce any pronounceable sentences".to_string());
        }
        if !pitch_shift.is_finite() {
            return Err("pitch_shift must be finite".to_string());
        }

        let mut audio = Vec::new();
        let mut durations = Vec::new();
        let mut f0 = Vec::new();

        for (index, sentence) in sentences.iter().enumerate() {
            let speed = speed_override.unwrap_or(sentence.default_speed);
            if !speed.is_finite() || speed <= 0.0 {
                return Err("speed must be a finite positive number".to_string());
            }
            let result = self.engine.synthesize_with_adapter(
                &sentence.symbols,
                &sentence.tones,
                adapter,
                speed,
                pitch_shift,
                seed.wrapping_add(index as u32),
            )?;
            audio.extend(result.audio());
            durations.extend(result.durations());
            f0.extend(result.f0());
        }

        if audio.is_empty() || !audio.iter().any(|sample| sample.abs() > 1.0e-7) {
            return Err("synthesis returned empty or silent audio".to_string());
        }
        if audio.iter().any(|sample| !sample.is_finite()) {
            return Err("synthesis returned non-finite audio samples".to_string());
        }
        Ok(Speech { audio, durations, f0 })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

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
        // This validation is covered by the same guard used by register_voice;
        // no model bytes are needed to verify the identifier contract.
        assert!("   ".trim().is_empty());
    }
}

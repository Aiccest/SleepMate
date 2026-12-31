//! Standalone native wrapper around the upstream Mili v0.3.1 Rust/WASM engine.
//! This crate intentionally has no dependency on SleepMate or Android.

use std::collections::HashMap;
use mili_web::Mili;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Voice { Suqing, Linxi, Luchuan }

impl Voice {
    pub const ALL: [Voice; 3] = [Voice::Suqing, Voice::Linxi, Voice::Luchuan];
    pub const fn id(self) -> &'static str {
        match self {
            Voice::Suqing => "suqing",
            Voice::Linxi => "linxi",
            Voice::Luchuan => "luchuan",
        }
    }
}

pub struct Speech {
    pub audio: Vec<f32>,
    pub durations: Vec<u32>,
    pub f0: Vec<f32>,
}

pub struct TtsEngine {
    engine: Mili,
    adapters: HashMap<Voice, usize>,
}

impl TtsEngine {
    /// Load the shared bilingual trunk once. Bytes must remain valid for the engine lifetime.
    pub fn from_trunk_bytes(bytes: &'static [u8]) -> Result<Self, String> {
        let mut engine = Mili::new();
        engine.load_trunk_static(bytes)?;
        Ok(Self { engine, adapters: HashMap::new() })
    }

    /// Load the neural Mandarin polyphone/prosody model once.
    pub fn load_yomi_bytes(&mut self, bytes: &[u8]) -> Result<(), String> {
        self.engine.load_yomi_bytes(bytes)
    }

    /// Load one FiLM adapter and retain its upstream adapter handle.
    pub fn load_adapter_bytes(&mut self, voice: Voice, bytes: &'static [u8]) -> Result<(), String> {
        let handle = self.engine.load_adapter_static(bytes)?;
        self.adapters.insert(voice, handle);
        Ok(())
    }

    pub fn has_voice(&self, voice: Voice) -> bool {
        self.adapters.contains_key(&voice)
    }

    pub fn available_voices(&self) -> impl Iterator<Item = Voice> + '_ {
        Voice::ALL.into_iter().filter(|voice| self.has_voice(*voice))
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
        voice: Voice,
        speed_override: Option<f32>,
        pitch_shift: f32,
        seed: u32,
    ) -> Result<Speech, String> {
        let adapter = *self.adapters.get(&voice)
            .ok_or_else(|| format!("voice adapter '{}' is not loaded", voice.id()))?;
        let sentences = self.engine.read_bilingual(text);
        if sentences.is_empty() {
            return Err("text did not produce any pronounceable sentences".to_string());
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

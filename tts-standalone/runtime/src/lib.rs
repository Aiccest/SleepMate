//! Standalone Mili-TTS runtime.
//!
//! Owns one shared bilingual trunk and hot-swappable FiLM voice adapters.
//! This crate intentionally has no dependency on SleepMate or Android.

use std::collections::HashMap;

use chibi_tts::film::FilmAdapter;
use chibi_tts::model::{Model, Options};
use zh_frontend::{MiliYomiZh, ZhFrontend};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Voice {
    Suqing,
    Linxi,
    Luchuan,
}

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
    frontend: ZhFrontend,
    yomi: Option<MiliYomiZh>,
    trunk: Model<'static>,
    symbols_to_id: HashMap<String, usize>,
    adapters: HashMap<Voice, FilmAdapter<'static>>,
}

impl TtsEngine {
    /// Load the shared trunk once. The bytes must remain valid for the engine lifetime.
    pub fn from_trunk_bytes(bytes: &'static [u8]) -> Result<Self, String> {
        let file = chibi_core::gguf::read(bytes)?;
        let trunk = Model::new(&file)?;
        let symbols_to_id = trunk.config.symbols.iter().enumerate()
            .map(|(id, symbol)| (symbol.clone(), id)).collect();

        Ok(Self {
            frontend: ZhFrontend::new(),
            yomi: None,
            trunk,
            symbols_to_id,
            adapters: HashMap::new(),
        })
    }

    /// Load the neural Mandarin polyphone/prosody model once.
    pub fn load_yomi_bytes(&mut self, bytes: &[u8]) -> Result<(), String> {
        self.yomi = Some(MiliYomiZh::from_bytes(bytes)?);
        Ok(())
    }

    /// Load one voice adapter. The adapter bytes must remain valid for the engine lifetime.
    pub fn load_adapter_bytes(&mut self, voice: Voice, bytes: &'static [u8]) -> Result<(), String> {
        let file = chibi_core::gguf::read(bytes)?;
        let adapter = FilmAdapter::new(&file, &self.trunk.config)?;
        self.adapters.insert(voice, adapter);
        Ok(())
    }

    pub fn has_voice(&self, voice: Voice) -> bool {
        self.adapters.contains_key(&voice)
    }

    pub fn available_voices(&self) -> impl Iterator<Item = Voice> + '_ {
        Voice::ALL.into_iter().filter(|voice| self.has_voice(*voice))
    }

    pub fn sample_rate(&self) -> u32 {
        self.trunk.config.sample_rate as u32
    }

    /// Mandarin-only synthesis entry point. Bilingual sentence segmentation is the next layer.
    pub fn synthesize_zh(
        &self,
        text: &str,
        voice: Voice,
        speed: f32,
        pitch_shift: f32,
        seed: u32,
    ) -> Result<Speech, String> {
        let adapter = self.adapters.get(&voice)
            .ok_or_else(|| format!("voice adapter '{}' is not loaded", voice.id()))?;

        let frontend_output = match self.yomi.as_ref() {
            Some(yomi) => self.frontend.to_zh_l1_with_neural(text, yomi),
            None => self.frontend.to_zh_l1(text),
        };

        let ids: Vec<usize> = frontend_output.symbols.iter()
            .map(|symbol| self.symbols_to_id.get(symbol)
                .copied()
                .ok_or_else(|| format!("unknown model symbol: {symbol}")))
            .collect::<Result<_, _>>()?;

        let stress: Vec<usize> = frontend_output.tones.iter()
            .map(|tone| usize::from(*tone))
            .collect();

        let options = Options {
            voice: 0,
            speed,
            pitch_shift,
            pitch_range: 1.0,
            seed,
        };

        let output = self.trunk.synthesize_with_film::<String>(
            &ids, &stress, &options, Some(adapter), None, None, Ok,
        )?;

        Ok(Speech {
            audio: output.audio,
            durations: output.durations.iter().map(|duration| *duration as u32).collect(),
            f0: output.f0,
        })
    }
}

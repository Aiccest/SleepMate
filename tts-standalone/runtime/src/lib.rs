//! Standalone Mili-TTS runtime.
//!
//! The runtime owns one shared bilingual trunk and a set of hot-swappable FiLM
//! voice adapters. It intentionally has no dependency on SleepMate or Android.

use std::collections::HashMap;

use chibi_tts::film::FilmAdapter;
use chibi_tts::model::{Model, Options};
use zh_frontend::{MiliYomiZh, ZhFrontend};

/// The three built-in voice adapters shipped by the application.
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

/// A loaded trunk plus all voice adapters. The trunk is never reloaded on voice switch.
pub struct TtsEngine {
    frontend: ZhFrontend,
    yomi: Option<MiliYomiZh>,
    trunk: Model<'static>,
    symbols_to_id: HashMap<String, usize>,
    adapters: HashMap<Voice, FilmAdapter<'static>>,
}

impl TtsEngine {
    /// Build the shared trunk from aligned, process-lifetime model bytes.
    ///
    /// Adapter and Yomi loading are added in the next implementation step.
    pub fn from_trunk_bytes(bytes: &'static [u8]) -> Result<Self, String> {
        let file = chibi_core::gguf::read(bytes)?;
        let trunk = Model::new(&file)?;
        let symbols_to_id = trunk
            .config
            .symbols
            .iter()
            .enumerate()
            .map(|(id, symbol)| (symbol.clone(), id))
            .collect();

        Ok(Self {
            frontend: ZhFrontend::new(),
            yomi: None,
            trunk,
            symbols_to_id,
            adapters: HashMap::new(),
        })
    }

    pub fn sample_rate(&self) -> u32 {
        self.trunk.config.sample_rate as u32
    }

    pub fn available_voices(&self) -> &'static [Voice] {
        &Voice::ALL
    }
}

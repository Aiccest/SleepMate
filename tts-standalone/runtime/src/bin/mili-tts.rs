use mili_tts_standalone::TtsEngine;
use std::{
    env,
    error::Error,
    fs::{self, File, OpenOptions},
    path::{Path, PathBuf},
    time::{Instant, SystemTime, UNIX_EPOCH},
};

struct Args {
    models: PathBuf,
    voice: String,
    text: Option<String>,
    text_file: Option<PathBuf>,
    output: PathBuf,
    speed: Option<f32>,
    pitch: f32,
    seed: u32,
    adapter: Option<PathBuf>,
    voice_name: String,
    benchmark: bool,
}

fn usage() {
    eprintln!(
        "Mili offline TTS\n\
         Usage: mili-tts (--text TEXT | --text-file FILE) [options]\n\
         Options:\n\
           --models DIR       Model directory (default: models)\n\
           --voice ID         Voice ID (default: suqing)\n\
           --text TEXT        Text to synthesize\n\
           --text-file FILE   Read UTF-8 text from a file\n\
           --output FILE      Output mono PCM16 WAV (default: speech.wav)\n\
           --speed VALUE      Speaking speed override (default: language calibrated)\n\
           --pitch VALUE      Pitch shift (default: 0)\n\
           --seed VALUE       Synthesis seed (default: 0)\n\
           --adapter FILE     Import a compatible FiLM adapter for --voice\n\
           --voice-name NAME  Display name for the imported adapter\n\
           --benchmark        Print first-chunk latency, total time and RTF\n\
           --help             Show this help"
    );
}

fn parse_args() -> Result<Args, Box<dyn Error>> {
    let mut args = env::args().skip(1);
    let mut parsed = Args {
        models: PathBuf::from("models"),
        voice: "suqing".to_string(),
        text: None,
        text_file: None,
        output: PathBuf::from("speech.wav"),
        speed: None,
        pitch: 0.0,
        seed: 0,
        adapter: None,
        voice_name: "Imported voice".to_string(),
        benchmark: false,
    };

    while let Some(flag) = args.next() {
        let value = |args: &mut std::iter::Skip<std::env::Args>, flag: &str| {
            args.next().ok_or_else(|| format!("missing value for {flag}"))
        };
        match flag.as_str() {
            "--help" | "-h" => { usage(); std::process::exit(0); }
            "--models" => parsed.models = PathBuf::from(value(&mut args, "--models")?),
            "--voice" => parsed.voice = value(&mut args, "--voice")?,
            "--text" => parsed.text = Some(value(&mut args, "--text")?),
            "--text-file" => parsed.text_file = Some(PathBuf::from(value(&mut args, "--text-file")?)),
            "--output" => parsed.output = PathBuf::from(value(&mut args, "--output")?),
            "--speed" => parsed.speed = Some(value(&mut args, "--speed")?.parse()?),
            "--pitch" => parsed.pitch = value(&mut args, "--pitch")?.parse()?,
            "--seed" => parsed.seed = value(&mut args, "--seed")?.parse()?,
            "--adapter" => parsed.adapter = Some(PathBuf::from(value(&mut args, "--adapter")?)),
            "--voice-name" => parsed.voice_name = value(&mut args, "--voice-name")?,
            "--benchmark" => parsed.benchmark = true,
            unknown => return Err(format!("unknown argument: {unknown}").into()),
        }
    }

    if parsed.text.is_some() == parsed.text_file.is_some() {
        return Err("provide exactly one of --text or --text-file".into());
    }
    if let Some(speed) = parsed.speed {
        if !speed.is_finite() || speed <= 0.0 {
            return Err("--speed must be a finite positive number".into());
        }
    }
    if !parsed.pitch.is_finite() {
        return Err("--pitch must be finite".into());
    }
    Ok(parsed)
}

fn create_temp_output(output: &Path) -> Result<(PathBuf, File), Box<dyn Error>> {
    let parent = output.parent().filter(|p| !p.as_os_str().is_empty()).unwrap_or(Path::new("."));
    let name = output.file_name().ok_or("output path must include a file name")?.to_string_lossy();
    for attempt in 0..32u32 {
        let nonce = SystemTime::now().duration_since(UNIX_EPOCH)?.as_nanos();
        let temp = parent.join(format!(".{name}.{}.{}.{}.tmp", std::process::id(), nonce, attempt));
        match OpenOptions::new().write(true).create_new(true).open(&temp) {
            Ok(file) => return Ok((temp, file)),
            Err(error) if error.kind() == std::io::ErrorKind::AlreadyExists => continue,
            Err(error) => return Err(error.into()),
        }
    }
    Err("could not allocate a unique temporary WAV file".into())
}

fn run() -> Result<(), Box<dyn Error>> {
    let args = parse_args()?;
    let text = match (&args.text, &args.text_file) {
        (Some(text), None) => text.clone(),
        (None, Some(path)) => fs::read_to_string(path)
            .map_err(|error| format!("failed to read UTF-8 text file {}: {error}", path.display()))?,
        _ => unreachable!("argument validation enforces exactly one text source"),
    };
    if text.trim().is_empty() {
        return Err("input text must not be empty".into());
    }

    let mut engine = TtsEngine::from_model_dir(&args.models)?;
    if let Some(adapter) = args.adapter {
        engine.register_voice_file(args.voice.clone(), args.voice_name, adapter)?;
    }

    let spec = hound::WavSpec {
        channels: 1,
        sample_rate: engine.sample_rate(),
        bits_per_sample: 16,
        sample_format: hound::SampleFormat::Int,
    };
    let (temp_path, file) = create_temp_output(&args.output)?;
    let writer = match hound::WavWriter::new(file, spec) {
        Ok(writer) => writer,
        Err(error) => {
            let _ = fs::remove_file(&temp_path);
            return Err(error.into());
        }
    };

    let started = Instant::now();
    let mut first_chunk_ms: Option<f64> = None;
    let mut writer = writer;
    let synthesis = engine.synthesize_streaming(
        &text, &args.voice, args.speed, args.pitch, args.seed,
        |chunk| {
            first_chunk_ms.get_or_insert_with(|| started.elapsed().as_secs_f64() * 1000.0);
            for sample in &chunk.audio {
                let pcm = (sample.clamp(-1.0, 1.0) * i16::MAX as f32).round() as i16;
                writer.write_sample(pcm).map_err(|error| error.to_string())?;
            }
            Ok(())
        },
    );

    let summary = match synthesis {
        Ok(summary) => summary,
        Err(error) => {
            drop(writer);
            let _ = fs::remove_file(&temp_path);
            return Err(error.into());
        }
    };
    if let Err(error) = writer.finalize() {
        let _ = fs::remove_file(&temp_path);
        return Err(error.into());
    }

    if let Err(error) = fs::rename(&temp_path, &args.output) {
        let _ = fs::remove_file(&temp_path);
        return Err(format!("failed to publish WAV at {}: {error}", args.output.display()).into());
    }

    let elapsed = started.elapsed();
    let audio_seconds = summary.samples as f64 / summary.sample_rate as f64;
    let rtf = elapsed.as_secs_f64() / audio_seconds;

    eprintln!(
        "Wrote {} at {} Hz using voice '{}' ({} chunks, {} samples)",
        args.output.display(), summary.sample_rate, args.voice, summary.chunks, summary.samples
    );
    if args.benchmark {
        eprintln!(
            "Benchmark: first_chunk_ms={:.2}, total_ms={:.2}, audio_seconds={:.2}, RTF={:.3}",
            first_chunk_ms.unwrap_or_default(),
            elapsed.as_secs_f64() * 1000.0,
            audio_seconds,
            rtf
        );
    }
    Ok(())
}

fn main() {
    if let Err(error) = run() {
        eprintln!("mili-tts: {error}");
        usage();
        std::process::exit(2);
    }
}

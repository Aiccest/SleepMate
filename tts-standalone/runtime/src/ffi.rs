//! Stable C ABI for Flutter/JNI and other native hosts.
//!
//! Each engine handle is caller-owned, must be destroyed exactly once, and must
//! not be used concurrently or after destruction. Audio pointers passed to the
//! callback are valid only until that callback returns.

use super::TtsEngine;
use std::{
    ffi::{c_char, c_void, CStr},
    panic::{catch_unwind, AssertUnwindSafe},
    ptr,
};

pub type AudioCallback = Option<
    unsafe extern "C" fn(
        user_data: *mut c_void,
        samples: *const f32,
        sample_count: usize,
        sample_rate: u32,
    ) -> i32,
>;

fn write_error(buffer: *mut c_char, capacity: usize, message: &str) {
    if buffer.is_null() || capacity == 0 {
        return;
    }
    let bytes = message.as_bytes();
    let count = bytes.len().min(capacity - 1);
    unsafe {
        ptr::copy_nonoverlapping(bytes.as_ptr(), buffer.cast::<u8>(), count);
        *buffer.add(count) = 0;
    }
}

fn ffi_result(
    error_buffer: *mut c_char,
    error_capacity: usize,
    operation: impl FnOnce() -> Result<(), String>,
) -> i32 {
    match catch_unwind(AssertUnwindSafe(operation)) {
        Ok(Ok(())) => 0,
        Ok(Err(message)) => {
            write_error(error_buffer, error_capacity, &message);
            1
        }
        Err(_) => {
            write_error(error_buffer, error_capacity, "panic caught at FFI boundary");
            2
        }
    }
}

/// Create an engine from a model directory. Returns 0 on success.
#[no_mangle]
pub unsafe extern "C" fn mili_tts_create(
    model_dir: *const c_char,
    out_engine: *mut *mut TtsEngine,
    error_buffer: *mut c_char,
    error_capacity: usize,
) -> i32 {
    ffi_result(error_buffer, error_capacity, || {
        if model_dir.is_null() || out_engine.is_null() {
            return Err("model_dir and out_engine must not be null".into());
        }
        *out_engine = ptr::null_mut();
        let path = CStr::from_ptr(model_dir)
            .to_str()
            .map_err(|e| format!("model_dir is not UTF-8: {e}"))?;
        let engine = TtsEngine::from_model_dir(path)?;
        *out_engine = Box::into_raw(Box::new(engine));
        Ok(())
    })
}

/// Destroy a handle returned by mili_tts_create. Null is accepted.
#[no_mangle]
pub unsafe extern "C" fn mili_tts_destroy(engine: *mut TtsEngine) {
    if !engine.is_null() {
        drop(Box::from_raw(engine));
    }
}

/// Return the engine sample rate, or zero for a null handle.
#[no_mangle]
pub unsafe extern "C" fn mili_tts_sample_rate(engine: *const TtsEngine) -> u32 {
    engine.as_ref().map(TtsEngine::sample_rate).unwrap_or(0)
}

/// Synthesize text and deliver sentence-sized float32 mono PCM chunks.
#[no_mangle]
pub unsafe extern "C" fn mili_tts_synthesize(
    engine: *const TtsEngine,
    text: *const c_char,
    voice_id: *const c_char,
    speed: f32,
    pitch_shift: f32,
    seed: u32,
    callback: AudioCallback,
    user_data: *mut c_void,
    error_buffer: *mut c_char,
    error_capacity: usize,
) -> i32 {
    ffi_result(error_buffer, error_capacity, || {
        if engine.is_null() || text.is_null() || voice_id.is_null() {
            return Err("engine, text and voice_id must not be null".into());
        }
        let callback = callback.ok_or_else(|| "audio callback must not be null".to_string())?;
        let text = CStr::from_ptr(text)
            .to_str()
            .map_err(|e| format!("text is not UTF-8: {e}"))?;
        let voice = CStr::from_ptr(voice_id)
            .to_str()
            .map_err(|e| format!("voice_id is not UTF-8: {e}"))?;
        let speed_override = if speed == 0.0 { None } else { Some(speed) };
        let engine = &*engine;
        engine.synthesize_streaming(
            text,
            voice,
            speed_override,
            pitch_shift,
            seed,
            |chunk| {
                let result = unsafe {
                    callback(user_data, chunk.audio.as_ptr(), chunk.audio.len(), engine.sample_rate())
                };
                if result == 0 {
                    Ok(())
                } else {
                    Err(format!("audio callback aborted synthesis ({result})"))
                }
            },
        )?;
        Ok(())
    })
}

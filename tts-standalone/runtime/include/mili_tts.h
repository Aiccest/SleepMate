#ifndef MILI_TTS_H
#define MILI_TTS_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct MiliTtsEngine MiliTtsEngine;

/* samples is mono float32 PCM and is valid only until the callback returns.
 * Return 0 to continue; nonzero aborts synthesis. */
typedef int32_t (*MiliTtsAudioCallback)(
    void *user_data,
    const float *samples,
    size_t sample_count,
    uint32_t sample_rate
);

/* Status: 0 success, 1 ordinary error, 2 caught Rust panic. */
int32_t mili_tts_create(
    const char *model_dir_utf8,
    MiliTtsEngine **out_engine,
    char *error_buffer,
    size_t error_capacity
);

void mili_tts_destroy(MiliTtsEngine *engine);
uint32_t mili_tts_sample_rate(const MiliTtsEngine *engine);

/* Dynamic voice registry. Buffers are caller-owned UTF-8 strings. */
int32_t mili_tts_register_voice_file(
    MiliTtsEngine *engine,
    const char *voice_id_utf8,
    const char *display_name_utf8,
    const char *adapter_path_utf8,
    char *error_buffer,
    size_t error_capacity
);
int32_t mili_tts_has_voice(const MiliTtsEngine *engine, const char *voice_id_utf8);
size_t mili_tts_voice_count(const MiliTtsEngine *engine);
int32_t mili_tts_voice_info(
    const MiliTtsEngine *engine,
    size_t index,
    char *id_buffer,
    size_t id_capacity,
    char *name_buffer,
    size_t name_capacity,
    int32_t *built_in_out,
    char *error_buffer,
    size_t error_capacity
);

/* speed=0 selects the language-calibrated default. */
int32_t mili_tts_synthesize(
    const MiliTtsEngine *engine,
    const char *text_utf8,
    const char *voice_id_utf8,
    float speed,
    float pitch_shift,
    uint32_t seed,
    MiliTtsAudioCallback callback,
    void *user_data,
    char *error_buffer,
    size_t error_capacity
);

#ifdef __cplusplus
}
#endif

#endif

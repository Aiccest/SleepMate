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

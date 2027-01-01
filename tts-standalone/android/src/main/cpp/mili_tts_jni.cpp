#include <jni.h>
#include <cstdint>
#include <limits>
#include "mili_tts.h"

namespace {
struct CallbackContext {
    JNIEnv* env;
    jobject player;
    jmethodID on_chunk;
};

jint forward_audio(void* opaque, const float* samples, size_t count, uint32_t sample_rate) {
    auto* context = static_cast<CallbackContext*>(opaque);
    JNIEnv* env = context->env;
    if (count > static_cast<size_t>(std::numeric_limits<jsize>::max())) return 1;

    jfloatArray chunk = env->NewFloatArray(static_cast<jsize>(count));
    if (chunk == nullptr) return 1;
    env->SetFloatArrayRegion(chunk, 0, static_cast<jsize>(count), samples);
    if (!env->ExceptionCheck()) {
        env->CallIntMethod(context->player, context->on_chunk, chunk,
                           static_cast<jint>(sample_rate));
    }
    const bool failed = env->ExceptionCheck();
    env->DeleteLocalRef(chunk);
    return failed ? 1 : 0;
}

void throw_state(JNIEnv* env, const char* message) {
    if (env->ExceptionCheck()) return;
    jclass type = env->FindClass("java/lang/IllegalStateException");
    if (type != nullptr) {
        env->ThrowNew(type, message);
        env->DeleteLocalRef(type);
    }
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeCreate(JNIEnv* env, jobject, jstring model_dir) {
    if (model_dir == nullptr) {
        throw_state(env, "model directory must not be null");
        return 0;
    }
    const char* path = env->GetStringUTFChars(model_dir, nullptr);
    if (path == nullptr) return 0;

    MiliTtsEngine* engine = nullptr;
    char error[512] = {};
    const int32_t status = mili_tts_create(path, &engine, error, sizeof(error));
    env->ReleaseStringUTFChars(model_dir, path);
    if (status != 0) {
        throw_state(env, error[0] ? error : "failed to create Mili TTS engine");
        return 0;
    }
    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeDestroy(JNIEnv*, jobject, jlong handle) {
    mili_tts_destroy(reinterpret_cast<MiliTtsEngine*>(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeSynthesize(
    JNIEnv* env, jobject player, jlong handle, jstring text, jstring voice,
    jfloat speed, jfloat pitch, jint seed) {
    if (handle == 0 || text == nullptr || voice == nullptr) {
        throw_state(env, "engine, text and voice must be valid");
        return;
    }

    const char* text_utf8 = env->GetStringUTFChars(text, nullptr);
    if (text_utf8 == nullptr) return;
    const char* voice_utf8 = env->GetStringUTFChars(voice, nullptr);
    if (voice_utf8 == nullptr) {
        env->ReleaseStringUTFChars(text, text_utf8);
        return;
    }

    jclass type = env->GetObjectClass(player);
    jmethodID callback = type == nullptr ? nullptr :
        env->GetMethodID(type, "onAudioChunk", "([FI)I");
    if (type != nullptr) env->DeleteLocalRef(type);
    if (callback == nullptr) {
        env->ReleaseStringUTFChars(text, text_utf8);
        env->ReleaseStringUTFChars(voice, voice_utf8);
        if (!env->ExceptionCheck()) throw_state(env, "onAudioChunk callback is missing");
        return;
    }

    CallbackContext context{env, player, callback};
    char error[512] = {};
    const int32_t status = mili_tts_synthesize(
        reinterpret_cast<MiliTtsEngine*>(handle), text_utf8, voice_utf8,
        speed, pitch, static_cast<uint32_t>(seed), forward_audio, &context,
        error, sizeof(error));
    env->ReleaseStringUTFChars(text, text_utf8);
    env->ReleaseStringUTFChars(voice, voice_utf8);

    if (status != 0 && !env->ExceptionCheck()) {
        throw_state(env, error[0] ? error : "Mili TTS synthesis failed");
    }
}

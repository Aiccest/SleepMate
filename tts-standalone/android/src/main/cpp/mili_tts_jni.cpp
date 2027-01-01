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


extern "C" JNIEXPORT void JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeRegisterVoice(
    JNIEnv* env, jobject, jlong handle, jstring voice_id, jstring display_name, jstring adapter_path) {
    if (handle == 0 || voice_id == nullptr || display_name == nullptr || adapter_path == nullptr) {
        throw_state(env, "engine, voice id, display name and adapter path must be valid");
        return;
    }
    const char* id = env->GetStringUTFChars(voice_id, nullptr);
    if (id == nullptr) return;
    const char* name = env->GetStringUTFChars(display_name, nullptr);
    if (name == nullptr) { env->ReleaseStringUTFChars(voice_id, id); return; }
    const char* path = env->GetStringUTFChars(adapter_path, nullptr);
    if (path == nullptr) {
        env->ReleaseStringUTFChars(voice_id, id);
        env->ReleaseStringUTFChars(display_name, name);
        return;
    }
    char error[512] = {};
    const int32_t status = mili_tts_register_voice_file(
        reinterpret_cast<MiliTtsEngine*>(handle), id, name, path, error, sizeof(error));
    env->ReleaseStringUTFChars(voice_id, id);
    env->ReleaseStringUTFChars(display_name, name);
    env->ReleaseStringUTFChars(adapter_path, path);
    if (status != 0) throw_state(env, error[0] ? error : "failed to register voice");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeHasVoice(JNIEnv* env, jobject, jlong handle, jstring voice_id) {
    if (handle == 0 || voice_id == nullptr) {
        throw_state(env, "engine and voice id must be valid");
        return JNI_FALSE;
    }
    const char* id = env->GetStringUTFChars(voice_id, nullptr);
    if (id == nullptr) return JNI_FALSE;
    const int32_t result = mili_tts_has_voice(reinterpret_cast<MiliTtsEngine*>(handle), id);
    env->ReleaseStringUTFChars(voice_id, id);
    if (result < 0) {
        throw_state(env, "failed to query voice registry");
        return JNI_FALSE;
    }
    return result == 1 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeAvailableVoices(JNIEnv* env, jobject, jlong handle) {
    if (handle == 0) {
        throw_state(env, "engine is not initialized");
        return nullptr;
    }
    const size_t count = mili_tts_voice_count(reinterpret_cast<MiliTtsEngine*>(handle));
    if (count > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
        throw_state(env, "too many registered voices");
        return nullptr;
    }
    jclass string_class = env->FindClass("java/lang/String");
    jclass string_array_class = env->FindClass("[Ljava/lang/String;");
    if (string_class == nullptr || string_array_class == nullptr) return nullptr;
    jobjectArray voices = env->NewObjectArray(static_cast<jsize>(count), string_array_class, nullptr);
    if (voices == nullptr) return nullptr;

    for (size_t index = 0; index < count; ++index) {
        char id[1024] = {};
        char name[1024] = {};
        char error[512] = {};
        int32_t built_in = 0;
        const int32_t status = mili_tts_voice_info(
            reinterpret_cast<MiliTtsEngine*>(handle), index, id, sizeof(id),
            name, sizeof(name), &built_in, error, sizeof(error));
        if (status != 0) {
            throw_state(env, error[0] ? error : "failed to read voice metadata");
            return nullptr;
        }
        jobjectArray item = env->NewObjectArray(3, string_class, nullptr);
        if (item == nullptr) return nullptr;
        jstring id_value = env->NewStringUTF(id);
        jstring name_value = env->NewStringUTF(name);
        jstring built_value = env->NewStringUTF(built_in ? "true" : "false");
        if (id_value == nullptr || name_value == nullptr || built_value == nullptr) return nullptr;
        env->SetObjectArrayElement(item, 0, id_value);
        env->SetObjectArrayElement(item, 1, name_value);
        env->SetObjectArrayElement(item, 2, built_value);
        env->SetObjectArrayElement(voices, static_cast<jsize>(index), item);
        env->DeleteLocalRef(id_value);
        env->DeleteLocalRef(name_value);
        env->DeleteLocalRef(built_value);
        env->DeleteLocalRef(item);
        if (env->ExceptionCheck()) return nullptr;
    }
    env->DeleteLocalRef(string_class);
    env->DeleteLocalRef(string_array_class);
    return voices;
}

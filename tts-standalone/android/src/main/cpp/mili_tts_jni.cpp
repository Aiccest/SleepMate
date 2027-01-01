#include <jni.h>
#include <cstdint>
#include <exception>
#include <limits>
#include <string>
#include <vector>
#include "mili_tts.h"
#include "mili_tts_utf.h"

namespace {
struct CallbackContext {
    JNIEnv* env;
    jobject player;
    jmethodID on_chunk;
};

struct ScopedStringChars {
    JNIEnv* env;
    jstring value;
    const jchar* chars;
    ~ScopedStringChars() {
        if (chars != nullptr) env->ReleaseStringChars(value, chars);
    }
};

jint forward_audio(void* opaque, const float* samples, size_t count, uint32_t sample_rate) {
    auto* context = static_cast<CallbackContext*>(opaque);
    JNIEnv* env = context->env;
    if (count > static_cast<size_t>(std::numeric_limits<jsize>::max())) return 1;

    jfloatArray chunk = env->NewFloatArray(static_cast<jsize>(count));
    if (chunk == nullptr) return 1;
    env->SetFloatArrayRegion(chunk, 0, static_cast<jsize>(count), samples);
    jint callback_status = 1;
    if (!env->ExceptionCheck()) {
        callback_status = env->CallIntMethod(
            context->player, context->on_chunk, chunk, static_cast<jint>(sample_rate));
    }
    const bool failed = env->ExceptionCheck();
    env->DeleteLocalRef(chunk);
    // Propagate the Kotlin PCM sink result instead of silently reporting success.
    return (failed || callback_status != 0) ? 1 : 0;
}

void throw_state(JNIEnv* env, const char* message) {
    if (env->ExceptionCheck()) return;
    jclass type = env->FindClass("java/lang/IllegalStateException");
    if (type != nullptr) {
        env->ThrowNew(type, message);
        env->DeleteLocalRef(type);
    }
}

bool to_utf8(JNIEnv* env, jstring value, std::string& output, const char* field) {
    const jsize length = env->GetStringLength(value);
    if (env->ExceptionCheck()) return false;
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) return false;
    const ScopedStringChars release{env, value, chars};
    std::vector<uint16_t> utf16(static_cast<size_t>(length));
    for (jsize i = 0; i < length; ++i) utf16[static_cast<size_t>(i)] = chars[i];
    if (!mili_tts::jni_utf::utf16_to_utf8(utf16.data(), utf16.size(), output)) {
        throw_state(env, (std::string(field) + " contains invalid UTF-16 or embedded NUL").c_str());
        return false;
    }
    return true;
}

jstring from_utf8(JNIEnv* env, const std::string& value) {
    std::vector<uint16_t> utf16;
    if (!mili_tts::jni_utf::utf8_to_utf16(value, utf16)) {
        throw_state(env, "native string is not valid UTF-8");
        return nullptr;
    }
    if (utf16.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
        throw_state(env, "native string is too long");
        return nullptr;
    }
    // JNI requires a valid pointer even when the requested string length is zero.
    static constexpr jchar empty_string = 0;
    const jchar* chars = utf16.empty()
        ? &empty_string
        : reinterpret_cast<const jchar*>(utf16.data());
    return env->NewString(chars, static_cast<jsize>(utf16.size()));
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeCreate(JNIEnv* env, jobject, jstring model_dir) try {
    if (model_dir == nullptr) {
        throw_state(env, "model directory must not be null");
        return 0;
    }
    std::string path;
    if (!to_utf8(env, model_dir, path, "model directory")) return 0;

    MiliTtsEngine* engine = nullptr;
    char error[512] = {};
    const int32_t status = mili_tts_create(path.c_str(), &engine, error, sizeof(error));
    if (status != 0) {
        throw_state(env, error[0] ? error : "failed to create Mili TTS engine");
        return 0;
    }
    return reinterpret_cast<jlong>(engine);
} catch (const std::exception& error) {
    throw_state(env, error.what());
    return 0;
} catch (...) {
    throw_state(env, "unexpected native exception");
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeDestroy(JNIEnv* env, jobject, jlong handle) try {
    mili_tts_destroy(reinterpret_cast<MiliTtsEngine*>(handle));
} catch (const std::exception& error) {
    throw_state(env, error.what());
    return;
} catch (...) {
    throw_state(env, "unexpected native exception");
    return;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeSynthesize(
    JNIEnv* env, jobject player, jlong handle, jstring text, jstring voice,
    jfloat speed, jfloat pitch, jint seed) try {
    if (handle == 0 || text == nullptr || voice == nullptr) {
        throw_state(env, "engine, text and voice must be valid");
        return;
    }

    std::string text_utf8, voice_utf8;
    if (!to_utf8(env, text, text_utf8, "text") ||
        !to_utf8(env, voice, voice_utf8, "voice id")) return;

    jclass type = env->GetObjectClass(player);
    jmethodID callback = type == nullptr ? nullptr :
        env->GetMethodID(type, "onAudioChunk", "([FI)I");
    if (type != nullptr) env->DeleteLocalRef(type);
    if (callback == nullptr) {
        if (!env->ExceptionCheck()) throw_state(env, "onAudioChunk callback is missing");
        return;
    }

    CallbackContext context{env, player, callback};
    char error[512] = {};
    const int32_t status = mili_tts_synthesize(
        reinterpret_cast<MiliTtsEngine*>(handle), text_utf8.c_str(), voice_utf8.c_str(),
        speed, pitch, static_cast<uint32_t>(seed), forward_audio, &context,
        error, sizeof(error));

    if (status != 0 && !env->ExceptionCheck()) {
        throw_state(env, error[0] ? error : "Mili TTS synthesis failed");
    }
} catch (const std::exception& error) {
    throw_state(env, error.what());
    return;
} catch (...) {
    throw_state(env, "unexpected native exception");
    return;
}


extern "C" JNIEXPORT void JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeRegisterVoice(
    JNIEnv* env, jobject, jlong handle, jstring voice_id, jstring display_name, jstring adapter_path) try {
    if (handle == 0 || voice_id == nullptr || display_name == nullptr || adapter_path == nullptr) {
        throw_state(env, "engine, voice id, display name and adapter path must be valid");
        return;
    }
    std::string id, name, path;
    if (!to_utf8(env, voice_id, id, "voice id") ||
        !to_utf8(env, display_name, name, "display name") ||
        !to_utf8(env, adapter_path, path, "adapter path")) return;
    char error[512] = {};
    const int32_t status = mili_tts_register_voice_file(
        reinterpret_cast<MiliTtsEngine*>(handle), id.c_str(), name.c_str(), path.c_str(), error, sizeof(error));
    if (status != 0) throw_state(env, error[0] ? error : "failed to register voice");
} catch (const std::exception& error) {
    throw_state(env, error.what());
    return;
} catch (...) {
    throw_state(env, "unexpected native exception");
    return;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeHasVoice(JNIEnv* env, jobject, jlong handle, jstring voice_id) try {
    if (handle == 0 || voice_id == nullptr) {
        throw_state(env, "engine and voice id must be valid");
        return JNI_FALSE;
    }
    std::string id;
    if (!to_utf8(env, voice_id, id, "voice id")) return JNI_FALSE;
    const int32_t result = mili_tts_has_voice(reinterpret_cast<MiliTtsEngine*>(handle), id.c_str());
    if (result < 0) {
        throw_state(env, "failed to query voice registry");
        return JNI_FALSE;
    }
    return result == 1 ? JNI_TRUE : JNI_FALSE;
} catch (const std::exception& error) {
    throw_state(env, error.what());
    return JNI_FALSE;
} catch (...) {
    throw_state(env, "unexpected native exception");
    return JNI_FALSE;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeAvailableVoices(JNIEnv* env, jobject, jlong handle) try {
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
        jstring id_value = from_utf8(env, std::string(id));
        jstring name_value = from_utf8(env, std::string(name));
        jstring built_value = from_utf8(env, built_in ? std::string("true") : std::string("false"));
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
} catch (const std::exception& error) {
    throw_state(env, error.what());
    return nullptr;
} catch (...) {
    throw_state(env, "unexpected native exception");
    return nullptr;
}

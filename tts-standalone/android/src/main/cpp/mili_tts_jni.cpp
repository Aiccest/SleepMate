#include <jni.h>
#include <cstdint>
#include <limits>
#include <string>
#include <vector>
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

bool to_utf8(JNIEnv* env, jstring value, std::string& output, const char* field) {
    const jsize length = env->GetStringLength(value);
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) return false;
    output.clear();
    output.reserve(static_cast<size_t>(length) * 3);
    auto append = [&output](uint32_t cp) {
        if (cp <= 0x7f) output.push_back(static_cast<char>(cp));
        else if (cp <= 0x7ff) {
            output.push_back(static_cast<char>(0xc0 | (cp >> 6)));
            output.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
        } else if (cp <= 0xffff) {
            output.push_back(static_cast<char>(0xe0 | (cp >> 12)));
            output.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
            output.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
        } else {
            output.push_back(static_cast<char>(0xf0 | (cp >> 18)));
            output.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3f)));
            output.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
            output.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
        }
    };
    bool valid = true;
    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xd800 && cp <= 0xdbff) {
            if (i + 1 >= length || chars[i + 1] < 0xdc00 || chars[i + 1] > 0xdfff) {
                valid = false; break;
            }
            cp = 0x10000 + ((cp - 0xd800) << 10) + (chars[++i] - 0xdc00);
        } else if (cp >= 0xdc00 && cp <= 0xdfff) {
            valid = false; break;
        }
        if (cp == 0) { valid = false; break; }
        append(cp);
    }
    env->ReleaseStringChars(value, chars);
    if (!valid) {
        throw_state(env, (std::string(field) + " contains an unpaired surrogate or embedded NUL").c_str());
        return false;
    }
    return true;
}

jstring from_utf8(JNIEnv* env, const std::string& value) {
    const auto* bytes = reinterpret_cast<const unsigned char*>(value.data());
    size_t offset = 0;
    std::vector<jchar> utf16;
    while (offset < value.size()) {
        uint32_t cp;
        size_t extra;
        const unsigned char lead = bytes[offset++];
        if (lead < 0x80) { cp = lead; extra = 0; }
        else if ((lead & 0xe0) == 0xc0) { cp = lead & 0x1f; extra = 1; }
        else if ((lead & 0xf0) == 0xe0) { cp = lead & 0x0f; extra = 2; }
        else if ((lead & 0xf8) == 0xf0) { cp = lead & 0x07; extra = 3; }
        else { throw_state(env, "native string is not valid UTF-8"); return nullptr; }
        if (extra > value.size() - offset) {
            throw_state(env, "native string is not valid UTF-8"); return nullptr;
        }
        for (size_t i = 0; i < extra; ++i) {
            if ((bytes[offset + i] & 0xc0) != 0x80) {
                throw_state(env, "native string is not valid UTF-8"); return nullptr;
            }
            cp = (cp << 6) | (bytes[offset + i] & 0x3f);
        }
        offset += extra;
        if ((extra == 1 && cp < 0x80) || (extra == 2 && cp < 0x800) ||
            (extra == 3 && cp < 0x10000) || cp > 0x10ffff ||
            (cp >= 0xd800 && cp <= 0xdfff)) {
            throw_state(env, "native string is not valid UTF-8"); return nullptr;
        }
        if (cp <= 0xffff) utf16.push_back(static_cast<jchar>(cp));
        else {
            cp -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xd800 + (cp >> 10)));
            utf16.push_back(static_cast<jchar>(0xdc00 + (cp & 0x3ff)));
        }
    }
    if (utf16.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
        throw_state(env, "native string is too long"); return nullptr;
    }
    return env->NewString(utf16.empty() ? nullptr : utf16.data(), static_cast<jsize>(utf16.size()));
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeCreate(JNIEnv* env, jobject, jstring model_dir) {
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
}


extern "C" JNIEXPORT void JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeRegisterVoice(
    JNIEnv* env, jobject, jlong handle, jstring voice_id, jstring display_name, jstring adapter_path) {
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
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_mili_tts_MiliTtsPlayer_nativeHasVoice(JNIEnv* env, jobject, jlong handle, jstring voice_id) {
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
}

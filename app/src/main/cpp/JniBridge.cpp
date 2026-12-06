// Copied from DistillPod's app/src/main/cpp/JniBridge.cpp at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: Libretto's class
// (io.github.andrepaim.libretto.speech.NativeWhisper); the result is returned as UTF-8 bytes,
// decoded in Kotlin, because a phrase can end inside a multi-byte character, which NewStringUTF
// does not accept; the thread count is passed in; defaultThreads() is new; no C++ exception
// leaves the small entry points (issue #81).
#include <jni.h>
#include "WhisperBridge.h"
#include <memory>
#include <mutex>
#include <unordered_map>

namespace {
// Shared ownership protects the flag during inference, including concurrent cancellation.
// Opaque IDs avoid exposing native pointers to callers.
std::mutex registry_mutex;
std::unordered_map<jlong, std::shared_ptr<std::atomic<bool>>> cancellations;
jlong next_id = 1;
std::shared_ptr<std::atomic<bool>> lookup(jlong id) {
    std::lock_guard<std::mutex> lock(registry_mutex);
    auto found = cancellations.find(id);
    if (found == cancellations.end()) throw std::invalid_argument("Invalid transcription operation");
    return found->second;
}
// A C++ exception must not cross the JNI boundary (it would end the process): it becomes Java's.
void throwJava(JNIEnv* env, const char* message) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}
}

extern "C" JNIEXPORT jint JNICALL Java_io_github_andrepaim_libretto_speech_NativeWhisper_defaultThreads(JNIEnv*, jobject) {
    return default_threads();
}
extern "C" JNIEXPORT jlong JNICALL Java_io_github_andrepaim_libretto_speech_NativeWhisper_createOperation(JNIEnv* env, jobject) {
    try {
        auto flag = std::make_shared<std::atomic<bool>>(false);
        std::lock_guard<std::mutex> lock(registry_mutex);
        const auto id = next_id;
        cancellations.emplace(id, std::move(flag));
        ++next_id; // only once the entry is in: a failed insertion publishes nothing
        return id;
    } catch (const std::exception& e) {
        throwJava(env, e.what());
    } catch (...) {
        throwJava(env, "The transcription operation could not be created");
    }
    return 0;
}
extern "C" JNIEXPORT void JNICALL Java_io_github_andrepaim_libretto_speech_NativeWhisper_cancelOperation(JNIEnv* env, jobject, jlong id) {
    try {
        std::lock_guard<std::mutex> lock(registry_mutex);
        auto found = cancellations.find(id);
        if (found != cancellations.end()) found->second->store(true);
    } catch (const std::exception& e) {
        throwJava(env, e.what());
    }
}
extern "C" JNIEXPORT void JNICALL Java_io_github_andrepaim_libretto_speech_NativeWhisper_releaseOperation(JNIEnv* env, jobject, jlong id) {
    try {
        std::lock_guard<std::mutex> lock(registry_mutex);
        cancellations.erase(id);
    } catch (const std::exception& e) {
        throwJava(env, e.what());
    }
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_io_github_andrepaim_libretto_speech_NativeWhisper_transcribeOperation(JNIEnv* env, jobject instance, jlong id, jstring model, jfloatArray audio, jstring language, jint threads) {
    try {
        auto cancelled = lookup(id);
        if (cancelled->load()) throw TranscriptionCancelled();
        const auto size = env->GetArrayLength(audio);
        if (size == 0 || size > 16000 * 60 * 10) throw std::invalid_argument("Expected a nonempty clip of at most ten minutes");
        const char* model_chars = env->GetStringUTFChars(model, nullptr);
        if (!model_chars) return nullptr;
        const std::string path(model_chars); env->ReleaseStringUTFChars(model, model_chars);
        const char* lang_chars = env->GetStringUTFChars(language, nullptr);
        if (!lang_chars) return nullptr;
        const std::string lang(lang_chars); env->ReleaseStringUTFChars(language, lang_chars);
        std::vector<float> samples(size);
        env->GetFloatArrayRegion(audio, 0, size, samples.data());
        if (env->ExceptionCheck()) return nullptr;
        const auto cls = env->GetObjectClass(instance);
        const auto method = env->GetMethodID(cls, "reportProgress", "(I)V");
        env->DeleteLocalRef(cls);
        if (!method) return nullptr;
        const auto result = transcribe_clip(path, samples, lang, cancelled.get(), [&](int value) {
            if (!env->ExceptionCheck()) env->CallVoidMethod(instance, method, value);
            if (env->ExceptionCheck()) cancelled->store(true);
        }, threads);
        if (env->ExceptionCheck()) return nullptr;
        const auto bytes = env->NewByteArray(static_cast<jsize>(result.size()));
        if (!bytes) return nullptr;
        env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(result.size()), reinterpret_cast<const jbyte*>(result.data()));
        return bytes;
    } catch (const TranscriptionCancelled& e) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/util/concurrent/CancellationException"), e.what());
    } catch (const std::exception& e) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
    }
    return nullptr;
}

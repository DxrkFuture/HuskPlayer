#include "StreamBridgeJni.h"
#include <android/log.h>
#include <algorithm>
#include <cstring>

#define LOG_TAG "StreamBridgeJni"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)

namespace {
JavaVM*   g_jvm               = nullptr;
jclass    g_bridgeClass       = nullptr;
jmethodID g_openStream        = nullptr;
jmethodID g_isSeekable        = nullptr;
jmethodID g_readStream        = nullptr;
jmethodID g_seekStream        = nullptr;
jmethodID g_abortStream       = nullptr;
jmethodID g_closeStream       = nullptr;
jmethodID g_onMetadata        = nullptr;

class JniEnvScope {
public:
    JniEnvScope() {
        if (!g_jvm) return;
        jint status = g_jvm->GetEnv(reinterpret_cast<void**>(&env_), JNI_VERSION_1_6);
        if (status == JNI_EDETACHED) {
            if (g_jvm->AttachCurrentThread(&env_, nullptr) == JNI_OK) {
                attached_ = true;
            } else {
                env_ = nullptr;
            }
        } else if (status != JNI_OK) {
            env_ = nullptr;
        }
    }

    ~JniEnvScope() {
        if (attached_ && g_jvm) {
            g_jvm->DetachCurrentThread();
        }
    }

    JNIEnv* get() const { return env_; }

private:
    JNIEnv* env_ = nullptr;
    bool attached_ = false;
};

jstring new_utf_safe(JNIEnv* env, const std::string& s) {
    jstring js = env->NewStringUTF(s.c_str());
    if (!js && env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    return js;
}
} // namespace

void stream_jni_init(JavaVM* vm, JNIEnv* env) {
    g_jvm = vm;
    if (!env) return;

    jclass localCls = env->FindClass("com/dxrkfuture/usbhuskplayer/streaming/NetworkStreamBridge");
    if (!localCls) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        LOGE("Failed to find NetworkStreamBridge class");
        return;
    }

    g_bridgeClass = static_cast<jclass>(env->NewGlobalRef(localCls));
    env->DeleteLocalRef(localCls);
    if (!g_bridgeClass) return;

    g_openStream  = env->GetStaticMethodID(g_bridgeClass, "openStream", "(Ljava/lang/String;)J");
    g_isSeekable  = env->GetStaticMethodID(g_bridgeClass, "isStreamSeekable", "(J)Z");
    g_readStream  = env->GetStaticMethodID(g_bridgeClass, "readStream", "(J[BI)I");
    g_seekStream  = env->GetStaticMethodID(g_bridgeClass, "seekStream", "(JJI)J");
    g_abortStream = env->GetStaticMethodID(g_bridgeClass, "abortStream", "(J)V");
    g_closeStream = env->GetStaticMethodID(g_bridgeClass, "closeStream", "(J)V");
    g_onMetadata  = env->GetStaticMethodID(g_bridgeClass, "onNativeStreamMetadata", "(Ljava/lang/String;Ljava/lang/String;)V");

    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        LOGE("Failed to resolve NetworkStreamBridge static methods");
        stream_jni_shutdown(env);
    }
}

void stream_jni_shutdown(JNIEnv* env) {
    if (g_bridgeClass && env) {
        env->DeleteGlobalRef(g_bridgeClass);
    }
    g_bridgeClass = nullptr;
    g_openStream = g_isSeekable = g_readStream = g_seekStream = g_abortStream = g_closeStream = g_onMetadata = nullptr;
}

int64_t stream_open(const std::string& url) {
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_openStream) return -1;

    jstring jUrl = new_utf_safe(env, url);
    if (!jUrl) return -1;

    jlong handle = env->CallStaticLongMethod(g_bridgeClass, g_openStream, jUrl);
    env->DeleteLocalRef(jUrl);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -1;
    }
    return static_cast<int64_t>(handle);
}

bool stream_is_seekable(int64_t handle) {
    if (handle <= 0) return false;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_isSeekable) return false;

    jboolean res = env->CallStaticBooleanMethod(g_bridgeClass, g_isSeekable, static_cast<jlong>(handle));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    return res == JNI_TRUE;
}

int stream_read(int64_t handle, uint8_t* dst, int size) {
    if (handle <= 0 || !dst || size <= 0) return -1;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_readStream) return -1;

    jbyteArray jBuf = env->NewByteArray(static_cast<jsize>(size));
    if (!jBuf) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return -1;
    }

    jint n = env->CallStaticIntMethod(g_bridgeClass, g_readStream, static_cast<jlong>(handle), jBuf, static_cast<jint>(size));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(jBuf);
        return -1;
    }

    if (n > 0) {
        jsize toCopy = std::min<jsize>(n, static_cast<jsize>(size));
        env->GetByteArrayRegion(jBuf, 0, toCopy, reinterpret_cast<jbyte*>(dst));
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            env->DeleteLocalRef(jBuf);
            return -1;
        }
        env->DeleteLocalRef(jBuf);
        return static_cast<int>(toCopy);
    }

    env->DeleteLocalRef(jBuf);
    return static_cast<int>(n);
}

int64_t stream_seek(int64_t handle, int64_t offset, int whence) {
    if (handle <= 0) return -1;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_seekStream) return -1;

    jlong res = env->CallStaticLongMethod(
            g_bridgeClass, g_seekStream,
            static_cast<jlong>(handle),
            static_cast<jlong>(offset),
            static_cast<jint>(whence));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return -1;
    }
    return static_cast<int64_t>(res);
}

void stream_abort(int64_t handle) {
    if (handle <= 0) return;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_abortStream) return;

    env->CallStaticVoidMethod(g_bridgeClass, g_abortStream, static_cast<jlong>(handle));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}

void stream_close(int64_t handle) {
    if (handle <= 0) return;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_closeStream) return;

    env->CallStaticVoidMethod(g_bridgeClass, g_closeStream, static_cast<jlong>(handle));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}

void stream_emit_metadata(const std::string& title, const std::string& artist) {
    if (title.empty() && artist.empty()) return;
    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env || !g_bridgeClass || !g_onMetadata) return;

    jstring jTitle = new_utf_safe(env, title);
    jstring jArtist = new_utf_safe(env, artist);
    if (!jTitle || !jArtist) {
        if (jTitle) env->DeleteLocalRef(jTitle);
        if (jArtist) env->DeleteLocalRef(jArtist);
        return;
    }
    env->CallStaticVoidMethod(g_bridgeClass, g_onMetadata, jTitle, jArtist);
    env->DeleteLocalRef(jTitle);
    env->DeleteLocalRef(jArtist);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
}

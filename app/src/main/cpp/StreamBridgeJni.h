#pragma once

#include <jni.h>
#include <cstdint>
#include <string>

void stream_jni_init(JavaVM* vm, JNIEnv* env);
void stream_jni_shutdown(JNIEnv* env);

int64_t stream_open(const std::string& url);
bool stream_is_seekable(int64_t handle);
int stream_read(int64_t handle, uint8_t* dst, int size);
int64_t stream_seek(int64_t handle, int64_t offset, int whence);
void stream_abort(int64_t handle);
void stream_close(int64_t handle);
void stream_emit_metadata(const std::string& title, const std::string& artist);

jstring jni_utf8_to_jstring(JNIEnv* env, const char* str);
std::string redact_url_for_log(const std::string& raw);

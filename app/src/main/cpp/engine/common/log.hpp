#pragma once

#if defined(__ANDROID__)
#include <android/log.h>
#define ENF_LOG_TAG "EnforcerNative"
#define ENF_LOGI(...) __android_log_print(ANDROID_LOG_INFO, ENF_LOG_TAG, __VA_ARGS__)
#define ENF_LOGW(...) __android_log_print(ANDROID_LOG_WARN, ENF_LOG_TAG, __VA_ARGS__)
#define ENF_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, ENF_LOG_TAG, __VA_ARGS__)
#else
#include <cstdio>
#define ENF_LOGI(...) do { std::fprintf(stdout, "[INFO] " __VA_ARGS__); std::fprintf(stdout, "\n"); } while (0)
#define ENF_LOGW(...) do { std::fprintf(stderr, "[WARN] " __VA_ARGS__); std::fprintf(stderr, "\n"); } while (0)
#define ENF_LOGE(...) do { std::fprintf(stderr, "[ERR ] " __VA_ARGS__); std::fprintf(stderr, "\n"); } while (0)
#endif

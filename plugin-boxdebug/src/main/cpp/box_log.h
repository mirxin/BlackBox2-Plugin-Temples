#pragma once

#include <android/log.h>

#define BD_TAG "BoxDebugNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, BD_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, BD_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, BD_TAG, __VA_ARGS__)

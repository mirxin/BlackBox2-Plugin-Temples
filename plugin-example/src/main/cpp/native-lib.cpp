#include <jni.h>
#include <android/log.h>

#define LOG_TAG "ExampleNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_plugin_NativeBridge_native_1hello(JNIEnv *env, jclass) {
    LOGI("native_hello called");
    return env->NewStringUTF("Hello World from native code");
}

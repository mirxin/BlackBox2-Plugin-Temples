#include <jni.h>
#include <dobby.h>
#include <android/log.h>
#include <mutex>

#define LOG_TAG "KiritoNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// ============ 目标函数 ============
// noinline 只能阻止编译期内联，不能阻止 LTO/链接期优化
// 真正防止被内联的手段在下面 native_hello 中通过 volatile 函数指针调用
extern "C" __attribute__((noinline, visibility("default")))
const char *plugin_greeting() {
    return "Hello World from native code";
}

// ============ 替换函数 ============
static const char *hooked_greeting() {
    return "Hello World through Dobby";
}

// ============ Hook 安装 ============
static std::once_flag hook_once;
static const char *(*orig_greeting)() = nullptr;

static void install_greeting_hook() {
    std::call_once(hook_once, [] {
        void *target = reinterpret_cast<void *>(plugin_greeting);
        LOGI("plugin_greeting address = %p", target);

        int ret = DobbyHook(
                target,
                reinterpret_cast<dobby_dummy_func_t>(hooked_greeting),
                reinterpret_cast<dobby_dummy_func_t *>(&orig_greeting));

        // 打印 DobbyHook 返回值：0 = RS_SUCCESS, -1 = RS_FAILED
        LOGI("DobbyHook returned = %d (%s)", ret, ret == 0 ? "SUCCESS" : "FAILED");

        if (ret != 0) {
            LOGE("DobbyHook failed! address=%p", target);
        } else {
            LOGI("orig_greeting = %p", reinterpret_cast<void *>(orig_greeting));
        }
    });
}

// ============ JNI 入口 ============
extern "C" JNIEXPORT jstring JNICALL
Java_com_kirito_plugin_Entry_native_1hello(JNIEnv *env, jclass) {
    install_greeting_hook();

    // 正确写法：volatile 修饰的是函数指针变量本身，而不是返回类型
    const char *(*volatile fn)() = plugin_greeting;
    const char *result = fn();

    LOGI("native_hello result = %s", result);

    return env->NewStringUTF(result);
}
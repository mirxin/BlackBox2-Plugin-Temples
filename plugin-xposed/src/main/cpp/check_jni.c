// 关掉本进程的 ART CheckJNI（-Xcheck:jni）。
//
// 为什么需要：宿主 APK 是 debuggable 包（debug 构建 / 带 FLAG_DEBUGGABLE），AMS 的
// ProcessList 会给每个进程的 runtimeFlags 加上 Zygote.DEBUG_ENABLE_CHECKJNI，
// 于是访客进程一启动就带着 -Xcheck:jni。Xposed 模块的 native 代码普遍不是
// CheckJNI-clean 的 —— 典型就是 VHax（libsdhbd.so）在 handleLoadPackage 里拿
// CallVoidMethod 去调 java.lang.Throwable.initCause（声明返回 Throwable），
// CheckJNI 的 CheckMethodAndSig 在「进入 Java 之前」就 abort 整个访客进程：
//
//   JNI DETECTED ERROR IN APPLICATION: the return type of CallVoidMethodV does not
//   match java.lang.Throwable java.lang.Throwable.initCause(java.lang.Throwable)
//       in call to CallVoidMethodV
//       from void dev.debugger.VHax.XposedInit.handleLoadPackage(...)
//
// 栈顶是 libart 的 CheckMethodAndSig / CheckJNI::CallMethodV，Java 侧的 try/catch
// 根本接不到（进程 SIGABRT）。关掉 CheckJNI 之后这条调用按普通 JNI 语义执行：
// 方法照常被调用、返回值被忽略，模块正常跑完。
//
// 真机上的行为也与这里一致：CheckJNI 本来就只对 debuggable 应用打开，正常发布
// 的应用进程没有它。虚拟化环境把宿主进程的 debuggable 属性「传染」给了访客，
// 这里只是把它恢复成非 debuggable 应用的样子。
//
// ---------------------------------------------------------------------------
// 符号解析：为什么必须用 xDL
// ---------------------------------------------------------------------------
// 第一版 `dlopen("libart.so") + dlsym` 直接失败：
//   E XposedCheckJni: dlopen(libart.so) failed: library "libart.so" not found
//   W linker: library "/apex/com.android.art/lib64/libart.so" ... is not accessible
//             for the namespace: [name="clns-10", ...]
// libart 在 APEX 里，不在应用的 classloader-namespace 搜索路径中。
//
// 第二版自己从内存解析 .dynsym 也不行：ART 用 hidden visibility 编译，这些 C++
// 内部符号不在 .dynsym，而在 .symtab / .gnu_debugdata —— 那两处只在**磁盘文件**里。
//
// 现在直接用 xDL（Bcore/box-native/xDL，MIT，仓库内 vendored）：它绕开 linker
// 命名空间、按需读文件、必要时解 xz，一次调用就把三张表都覆盖了。
//
// **xDL 必须编进 libxposed.so 自己**，不能指望从宿主的 libvmcore.so 里解析：
// 插件是以 System.load(绝对路径) 加载的，linker 会给它建**独立命名空间**
// （日志里是 `clns-10`，default_library_paths 只有插件自己的目录），宿主的
// libvmcore.so 不在这个命名空间里，xdl_* 会解析不到。这与 plugin-kirito 直接
// 编入 Dobby-latest 的做法一致（见它的 CMakeLists）。
//
// 只需要一个符号：art::JavaVMExt::SetCheckJniEnabled(bool)
//   _ZN3art9JavaVMExt18SetCheckJniEnabledEb
// 它把线程表里**每个线程**的 env->functions 一起换成非检查版，模块自己起的线程
// 也不会漏。取 JavaVMExt* 的办法：JavaVMExt 单继承 JavaVM 且 JavaVM 只有
// `functions` 一个成员（偏移 0），所以 GetJavaVM 拿到的指针就是 JavaVMExt*。

#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include <jni.h>

#include <android/log.h>
#include <stdbool.h>
#include <stddef.h>
#include <string.h>

// xDL 是宿主 libvmcore.so 导出的 C API（Bcore/box-native/xDL/include/xdl.h）。
// 插件用 compileOnly 依赖宿主的 native 头文件目录，运行期由已加载的 libvmcore.so
// 提供符号 —— 与 xin.micro.blackbox.lsplant.LSPlantHook 的用法完全一样。
#include <xdl.h>

#define LOG_TAG "XposedCheckJni"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define SYM_SET_CHECK_JNI "_ZN3art9JavaVMExt18SetCheckJniEnabledEb"
#define SYM_IS_CHECK_JNI "_ZNK3art9JavaVMExt17IsCheckJniEnabledEv"
#define LIBART_NAME "libart.so"

typedef bool (*set_check_jni_fn)(void *vm, bool enabled);
typedef bool (*is_check_jni_fn)(const void *vm);

// 进程内只做一次（成功失败都算做过，重试没有意义：符号表不会变）。
static bool g_attempted;
static bool g_disabled;

// 在 libart 里查一个符号：先 .dynsym（快），再 .symtab / .gnu_debugdata（hidden 符号）。
static void *resolve_libart_symbol(void *handle, const char *name) {
    void *address = xdl_sym(handle, name, NULL);
    if (address != NULL) return address;

    address = xdl_dsym(handle, name, NULL);
    if (address != NULL) LOGI("%s resolved from .symtab/.gnu_debugdata", name);
    return address;
}

static bool disable_check_jni(JNIEnv *env) {
    JavaVM *vm = NULL;
    if ((*env)->GetJavaVM(env, &vm) != JNI_OK || vm == NULL) {
        LOGE("GetJavaVM failed, cannot disable CheckJNI");
        return false;
    }

    // xdl_open 对「已加载的 so」是解析内存 + 按需读文件，不会真的 dlopen，
    // 所以这里没有副作用。找不到就说明 libart 不在这个进程里（不可能）。
    void *handle = xdl_open(LIBART_NAME, XDL_DEFAULT);
    if (handle == NULL) {
        LOGE("xdl_open(%s) failed, CheckJNI stays enabled", LIBART_NAME);
        return false;
    }

    void *set_address = resolve_libart_symbol(handle, SYM_SET_CHECK_JNI);
    void *is_address = resolve_libart_symbol(handle, SYM_IS_CHECK_JNI);
    xdl_close(handle);

    if (set_address == NULL) {
        LOGE("%s not found in %s, CheckJNI stays enabled", SYM_SET_CHECK_JNI, LIBART_NAME);
        return false;
    }

    set_check_jni_fn set_enabled = (set_check_jni_fn)set_address;
    is_check_jni_fn is_enabled = (is_check_jni_fn)is_address;
    const bool before = is_enabled != NULL ? is_enabled(vm) : true;
    set_enabled(vm, false);
    if (is_enabled != NULL && is_enabled(vm)) {
        LOGE("SetCheckJniEnabled(false) did not take effect");
        return false;
    }
    LOGI("CheckJNI %s -> off (JavaVMExt::SetCheckJniEnabled, all threads)",
         before ? "on" : "already off");
    return true;
}

JNIEXPORT jboolean JNICALL
Java_com_blackbox_plugin_xposed_CheckJniSupport_native_1disableCheckJni(JNIEnv *env, jclass clazz) {
    (void)clazz;
    if (g_attempted) {
        return g_disabled ? JNI_TRUE : JNI_FALSE;
    }
    g_attempted = true;
    g_disabled = disable_check_jni(env);
    return g_disabled ? JNI_TRUE : JNI_FALSE;
}

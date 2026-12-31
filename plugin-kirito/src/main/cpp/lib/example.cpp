#include <android/log.h>
#include <dlfcn.h>
#include <unistd.h>
#include <thread>
#include <chrono>
#include <string>
#include <fstream>
#include <atomic>
#include <cstring>
#include <errno.h>

#define LOG_TAG "InjectDemo"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#include "dobby.h"
#include "symbol_finder.h"
#include "DobbyHookHelper.h"

// ==================== 全局变量 ====================
static std::atomic<bool> g_should_exit{false};
static uintptr_t g_hook_target_addr = 0;
static void *g_self_handle = nullptr; // 自身 SO 句柄

// 原函数指针（参数用 void* 占位，因为我们不关心具体数据结构）
using ConvertFunc = void (*)(const void *src, void *dst);
static ConvertFunc original_func = nullptr;

// ==================== 工具函数 ====================
uintptr_t get_libclient_base(const char *libname)
{
    std::ifstream maps("/proc/self/maps");
    std::string line;
    while (std::getline(maps, line))
    {
        if (line.find(libname) != std::string::npos)
        {
            size_t dash = line.find('-');
            if (dash != std::string::npos)
            {
                std::string addr_str = line.substr(0, dash);
                return (uintptr_t)strtoul(addr_str.c_str(), nullptr, 16);
            }
        }
    }
    return 0;
}

static void onLibraryLoad();

// 获取自身 SO 句柄
void *GetSelfHandle()
{
    if (g_self_handle)
        return g_self_handle;

    Dl_info info;
    if (dladdr((void *)onLibraryLoad, &info))
    {
        g_self_handle = dlopen(info.dli_fname, RTLD_NOLOAD | RTLD_NOW);
        if (g_self_handle)
        {
            LOGI("Got self handle: %p (%s)", g_self_handle, info.dli_fname);
        }
        else
        {
            g_self_handle = dlopen(info.dli_fname, RTLD_NOW);
            LOGI("Got self handle via dlopen: %p", g_self_handle);
        }
    }
    return g_self_handle;
}

// ==================== Hook 替换函数 ====================
void my_replace_function(const void *src, void *dst)
{
    SIDE_LOGI("陀螺仪数据已置零! type=%d, sensor=%d", dst->type, dst->sensor);

    if (original_func)
    {
        original_func(src, dst);
    }
}

// ==================== SO 卸载函数 ====================
void UnloadSelf()
{
    LOGI("========== Unloading SO ==========");

    if (g_hook_target_addr != 0)
    {
        int ret = DobbyDestroy((void *)g_hook_target_addr);
        LOGI("DobbyDestroy result: %d", ret);
        g_hook_target_addr = 0;
    }

    void *handle = GetSelfHandle();
    if (handle)
    {
        dlclose(handle);
    }
}

// ==================== 主入口 ====================
void MainMethod()
{
    LOGI("MainMethod started");

    GetSelfHandle();

    uintptr_t libbase = get_libclient_base("libsensorservice.so");
    if (libbase == 0)
    {
        LOGE("libsensorservice.so not found");
        return;
    }

    SymbolFinder finder("libsensorservice.so");
    uintptr_t offset = finder.FindSymbol(
        "_ZN7android8hardware7sensors4V1_014implementation20convertToSensorEventERKNS2_5EventEP15sensors_event_t");

    if (offset != 0)
    {
        uintptr_t addr = libbase + offset;
        g_hook_target_addr = addr;
        LOGI("Found symbol at: %p", (void *)addr);

        int ret = DobbyHookWithProtect(
            (void *)addr,
            (void *)my_replace_function,
            (void **)&original_func);

        LOGI("Hook result: %s", ret == 0 ? "SUCCESS" : "FAILED");
    }
    else
    {
        LOGE("Symbol not found!");
    }
}

// ==================== SO 加载入口 ====================
__attribute__((constructor)) static void onLibraryLoad()
{
    LOGI("========== Library loaded! PID: %d ==========", getpid());

    std::thread([]()
                {
        std::this_thread::sleep_for(std::chrono::milliseconds(500));
        MainMethod(); })
        .detach();
}
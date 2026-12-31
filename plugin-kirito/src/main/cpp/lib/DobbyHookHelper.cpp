// DobbyHookHelper.cpp
#include "DobbyHookHelper.h"
#include <android/log.h>

#define LOG_TAG "DobbyHookHelper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

/**
 * 计算页对齐后的起始地址和长度
 */
static void CalculateAlignedRange(void *addr, size_t len, void **out_aligned_addr, size_t *out_aligned_len) {
    long page_size = getpagesize();
    uintptr_t target = (uintptr_t)addr;
    
    // 向下页对齐
    uintptr_t aligned_start = target & ~(page_size - 1);
    
    // 计算结束地址（向上页对齐）
    uintptr_t aligned_end = (target + len + page_size - 1) & ~(page_size - 1);
    size_t aligned_len = aligned_end - aligned_start;
    
    *out_aligned_addr = (void *)aligned_start;
    *out_aligned_len = aligned_len;
}

int MakeMemoryRWX(void *addr, size_t len) {
    void *aligned_addr = nullptr;
    size_t aligned_len = 0;
    CalculateAlignedRange(addr, len, &aligned_addr, &aligned_len);
    
    if (aligned_len == 0) {
        LOGE("MakeMemoryRWX: invalid length");
        return -1;
    }
    
    LOGI("MakeMemoryRWX: addr=%p, len=%zu -> aligned_addr=%p, aligned_len=%zu", 
         addr, len, aligned_addr, aligned_len);
    
    int ret = mprotect(aligned_addr, aligned_len, PROT_READ | PROT_WRITE | PROT_EXEC);
    if (ret != 0) {
        LOGE("mprotect RWX failed: %d", ret);
        return -1;
    }
    
    return 0;
}

int RestoreMemoryRX(void *addr, size_t len) {
    void *aligned_addr = nullptr;
    size_t aligned_len = 0;
    CalculateAlignedRange(addr, len, &aligned_addr, &aligned_len);
    
    if (aligned_len == 0) {
        LOGE("RestoreMemoryRX: invalid length");
        return -1;
    }
    
    LOGI("RestoreMemoryRX: addr=%p, len=%zu -> aligned_addr=%p, aligned_len=%zu", 
         addr, len, aligned_addr, aligned_len);
    
    int ret = mprotect(aligned_addr, aligned_len, PROT_READ | PROT_EXEC);
    if (ret != 0) {
        LOGE("mprotect RX failed: %d", ret);
        return -1;
    }
    
    return 0;
}

int DobbyHookWithProtect(void *target_addr, void *replace_func, void **origin_func) {
    if (target_addr == nullptr || replace_func == nullptr) {
        LOGE("DobbyHookWithProtect: invalid parameters");
        return -1;
    }
    
    LOGI("DobbyHookWithProtect: target=%p, replace=%p", target_addr, replace_func);
    
    // 计算需要修改的内存区域大小（通常Hook需要修改至少一个页，这里按2页算保险）
    long page_size = getpagesize();
    size_t protect_len = page_size * 2;  // 前后各一页，覆盖可能的跨页情况
    
    // 1. 修改内存为RWX
    if (MakeMemoryRWX(target_addr, protect_len) != 0) {
        LOGE("Failed to make memory RWX");
        return -1;
    }
    
    // 2. 执行Hook
    int ret = DobbyHook(target_addr, replace_func, origin_func);
    
    if (ret != 0) {
        LOGE("DobbyHook failed: %d", ret);
        // Hook失败，但内存权限已经被改了，尝试恢复
        RestoreMemoryRX(target_addr, protect_len);
        return -1;
    }
    
    LOGI("DobbyHook success! origin_func=%p", origin_func ? *origin_func : nullptr);
    
    // 3. 恢复内存权限为RX（如果不需要再修改的话）
    // 注意：有些场景可能需要保持RWX，比如后续还要修改，这里根据需求决定
    // RestoreMemoryRX(target_addr, protect_len);
    
    return 0;
}

/**
 * 更安全的版本：Hook完成后自动恢复RX权限
 */
int DobbyHookWithProtectAndRestore(void *target_addr, void *replace_func, void **origin_func) {
    if (target_addr == nullptr || replace_func == nullptr) {
        LOGE("DobbyHookWithProtectAndRestore: invalid parameters");
        return -1;
    }
    
    LOGI("DobbyHookWithProtectAndRestore: target=%p, replace=%p", target_addr, replace_func);
    
    long page_size = getpagesize();
    size_t protect_len = page_size * 2;
    
    // 1. 修改内存为RWX
    if (MakeMemoryRWX(target_addr, protect_len) != 0) {
        LOGE("Failed to make memory RWX");
        return -1;
    }
    
    // 2. 执行Hook
    int ret = DobbyHook(target_addr, replace_func, origin_func);
    
    // 3. 恢复内存权限（无论成功与否都恢复）
    if (RestoreMemoryRX(target_addr, protect_len) != 0) {
        LOGE("Warning: Failed to restore memory RX");
    }
    
    if (ret != 0) {
        LOGE("DobbyHook failed: %d", ret);
        return -1;
    }
    
    LOGI("DobbyHookWithProtectAndRestore success! origin_func=%p", 
         origin_func ? *origin_func : nullptr);
    
    return 0;
}
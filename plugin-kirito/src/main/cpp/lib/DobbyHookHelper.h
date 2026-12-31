// DobbyHookHelper.h
#ifndef DOBBY_HOOK_HELPER_H
#define DOBBY_HOOK_HELPER_H

#include <stdint.h>
#include <unistd.h>
#include <sys/mman.h>
#include "dobby.h"

#ifdef __cplusplus
extern "C" {
#endif

/**
 * 带内存页权限自动修改的DobbyHook封装
 * 
 * @param target_addr   要Hook的目标函数地址
 * @param replace_func  替换函数地址
 * @param origin_func   输出原始函数指针（用于调用原函数）
 * @return              0=成功, -1=失败
 */
int DobbyHookWithProtect(void *target_addr, void *replace_func, void **origin_func);

/**
 * 安全的内存页权限修改（RWX）
 * 
 * @param addr  目标地址（会自动向下页对齐）
 * @param len   需要修改的长度（会自动按页对齐）
 * @return      0=成功, -1=失败
 */
int MakeMemoryRWX(void *addr, size_t len);

/**
 * 恢复内存页权限为RX（只读+执行）
 * 
 * @param addr  目标地址（会自动向下页对齐）
 * @param len   需要修改的长度（会自动按页对齐）
 * @return      0=成功, -1=失败
 */
int RestoreMemoryRX(void *addr, size_t len);

/**
 * Hook完成后自动恢复RX权限
 */
int DobbyHookWithProtectAndRestore(void *target_addr, void *replace_func, void **origin_func);

#ifdef __cplusplus
}
#endif

#endif
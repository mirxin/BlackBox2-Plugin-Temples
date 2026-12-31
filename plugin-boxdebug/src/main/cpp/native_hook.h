#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace bd {

/** /proc/self/maps 里同一路径聚合出来的一个模块（通常是 .so）。 */
struct ModuleInfo {
    std::string name;  // 文件名，如 libc.so
    std::string path;  // 完整路径，可能为空
    uintptr_t base = 0;  // 首条映射起始地址（offset 为 0 的那条）
    uintptr_t end = 0;   // 最后一条映射结束地址
    uint64_t size = 0;
};

std::vector<ModuleInfo> list_modules();

struct SymbolInfo {
    std::string name;
    uintptr_t address = 0;
    uint64_t size = 0;
    int bind = 0;
    int type = 0;
};

/** 读取模块符号表，limit 为 0 表示不限。结果按地址排序。 */
std::vector<SymbolInfo> list_symbols(uintptr_t base, const std::string& path, size_t limit);

/** 按名字精确查符号，找不到返回 0。 */
uintptr_t find_symbol(uintptr_t base, const std::string& path, const std::string& name);

struct HookInfo {
    int id = 0;
    std::string name;
    std::string module;
    uintptr_t target = 0;
    bool active = false;
    uint64_t calls = 0;
};

/** 最多同时存在的 native hook 数量（stub 池大小）。 */
int max_hooks();

/** 对函数地址下 hook。失败返回 -1。name/module 只用于展示。 */
int hook_at(uintptr_t target, const std::string& name, const std::string& module);

bool unhook(int id);

std::vector<HookInfo> list_hooks();

struct CallRecord {
    int hook = 0;
    uint64_t time_ms = 0;
    uint64_t tid = 0;
    uint64_t args[8] = {0};
    uint64_t ret = 0;
};

/** 取走最多 max 条调用记录（取走后从缓冲区删除）。 */
std::vector<CallRecord> take_calls(size_t max);

void clear_calls();

}  // namespace bd

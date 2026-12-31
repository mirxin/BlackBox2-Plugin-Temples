#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace bd {

struct ElfSymbol {
    std::string name;
    uintptr_t address = 0;
    uint64_t size = 0;
    int bind = 0;   // STB_LOCAL / STB_GLOBAL / STB_WEAK
    int type = 0;   // STT_FUNC / STT_OBJECT / STT_NOTYPE ...
};

/**
 * 读取一个已加载 so 的符号表。
 *
 * <p>主路径是**内存里的 ELF**：从 load bias 读 ELF header -> PT_DYNAMIC -> .dynsym，
 * 因此即使 so 是从 APK 里直接映射的（没有独立文件可读）也能拿到导出符号。
 * 如果映射路径是一个可直接打开的文件，再追加它的 .symtab（未 strip 时才有本地符号）。</p>
 *
 * @param bias  模块基址（maps 里 offset 为 0 的那条映射的起始地址，直接填进去即可，
 *              函数内部会按首个 PT_LOAD 的 vaddr 折算 load bias）
 * @param path  maps 里记录的路径，可能为空（匿名映射）
 * @param max   最多返回多少个符号，0 表示不限
 */
std::vector<ElfSymbol> read_symbols(uintptr_t bias, const std::string& path, size_t max);

}  // namespace bd

#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace bd {

/** /proc/self/maps 里的一行（只保留本工具关心的字段）。 */
struct MemoryRegion {
    uintptr_t start = 0;
    uintptr_t end = 0;
    int prot = 0;          // PROT_READ / PROT_WRITE / PROT_EXEC
    uint64_t offset = 0;   // 映射的文件偏移，用 start - offset 反推 so 的 load bias
    std::string path;
};

std::vector<MemoryRegion> read_maps();

size_t page_size();

/** 通过 raw syscall 读自身内存：crc 模块 hook 了 libc 的 process_vm_readv。 */
size_t read_self_memory(uintptr_t address, void* out, size_t size);

/** 写自身内存，必要时临时加写权限。返回是否整段写入成功。 */
bool write_memory(uintptr_t address, const void* data, size_t size);

/** 该地址所在映射的 PROT_* 组合，找不到返回 -1。 */
int protection_of(uintptr_t address);

/** 搜索值类型。数字类型按自身宽度对齐匹配，Float / Double 用相对误差比较。 */
enum ValueType : int {
    TYPE_BYTE = 1,
    TYPE_WORD = 2,
    TYPE_DWORD = 4,
    TYPE_QWORD = 8,
    TYPE_FLOAT = 10,
    TYPE_DOUBLE = 11,
    TYPE_UTF8 = 12,
};

bool value_matches(uintptr_t address, int type, const uint8_t* pattern,
                   size_t pattern_size, double epsilon);

/**
 * 在 [start, end) 内搜索值，最多返回 limit 个地址。
 *
 * 分块读取，块之间留出 pattern-1 的重叠，避免漏掉跨块匹配；读不到的页直接跳过。
 */
std::vector<uintptr_t> search_range(uintptr_t start, uintptr_t end, int type,
                                    const uint8_t* pattern, size_t pattern_size,
                                    double epsilon, size_t limit);

/** 在上一次搜索结果里筛出仍然匹配的地址（模糊搜索的第二轮）。 */
std::vector<uintptr_t> filter_addresses(const std::vector<uintptr_t>& addresses, int type,
                                        const uint8_t* pattern, size_t pattern_size,
                                        double epsilon);

/** 把字节值格式化成一段便于阅读的文本（十六进制，按 16 字节分组）。 */
std::string hex_dump(uintptr_t address, const uint8_t* data, size_t size);

}  // namespace bd

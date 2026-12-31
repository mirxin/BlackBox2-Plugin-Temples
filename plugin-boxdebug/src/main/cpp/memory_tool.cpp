#include "memory_tool.h"

#include "box_log.h"

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <unistd.h>

namespace bd {
namespace {

constexpr size_t kScanChunk = 1u << 20;  // 每攒够 1 MiB 扫一次

size_t align_down(size_t value, size_t alignment) {
    return value & ~(alignment - 1);
}

size_t align_up(size_t value, size_t alignment) {
    return align_down(value + alignment - 1, alignment);
}

/** 解析一行 maps。返回 false 表示这行格式不认识。 */
bool parse_line(const char* line, MemoryRegion* out) {
    unsigned long long start = 0;
    unsigned long long end = 0;
    char perms[5] = {0};
    unsigned long long offset = 0;
    // 64951c2000-64951c3000 r--p 00000000 /data/app/xxx/base.apk
    if (sscanf(line, "%llx-%llx %4s %llx", &start, &end, perms, &offset) != 4) {
        return false;
    }
    out->start = static_cast<uintptr_t>(start);
    out->end = static_cast<uintptr_t>(end);
    out->offset = static_cast<uint64_t>(offset);
    out->prot = 0;
    if (perms[0] == 'r') out->prot |= PROT_READ;
    if (perms[1] == 'w') out->prot |= PROT_WRITE;
    if (perms[2] == 'x') out->prot |= PROT_EXEC;

    out->path.clear();
    // 行内第 5 个空格之后是路径（可能是空的）。
    const char* cursor = line;
    int spaces = 0;
    while (*cursor != '\0' && spaces < 5) {
        if (*cursor == ' ') spaces++;
        cursor++;
    }
    while (*cursor == ' ') cursor++;
    if (*cursor != '\0') {
        std::string path(cursor);
        while (!path.empty() && (path.back() == '\n' || path.back() == '\r')) {
            path.pop_back();
        }
        out->path = path;
    }
    return true;
}

bool float_matches(const uint8_t* data, const uint8_t* pattern, double epsilon) {
    float value = 0;
    float expected = 0;
    memcpy(&value, data, sizeof(value));
    memcpy(&expected, pattern, sizeof(expected));
    if (std::isnan(value) || std::isnan(expected)) {
        return false;
    }
    const double diff = static_cast<double>(value) - static_cast<double>(expected);
    const double scale = std::max(1.0, std::fabs(static_cast<double>(expected)));
    return std::fabs(diff) <= epsilon * scale;
}

bool double_matches(const uint8_t* data, const uint8_t* pattern, double epsilon) {
    double value = 0;
    double expected = 0;
    memcpy(&value, data, sizeof(value));
    memcpy(&expected, pattern, sizeof(expected));
    if (std::isnan(value) || std::isnan(expected)) {
        return false;
    }
    const double scale = std::max(1.0, std::fabs(expected));
    return std::fabs(value - expected) <= epsilon * scale;
}

/** 缓冲区里 [start, start + size) 这段是否匹配。 */
bool matches_at(const uint8_t* start, int type, const uint8_t* pattern, size_t pattern_size,
                double epsilon) {
    switch (type) {
        case TYPE_FLOAT:
            return float_matches(start, pattern, epsilon);
        case TYPE_DOUBLE:
            return double_matches(start, pattern, epsilon);
        default:
            return memcmp(start, pattern, pattern_size) == 0;
    }
}

/**
 * 在已经读进内存的一段数据里扫描，把命中地址追加到 out。
 *
 * scan_extent 是本次要提交的字节数：它之后的字节只是留给跨块匹配的重叠区。
 * 对齐按绝对地址算，所以结果只会在 alignment 的整数倍地址上出现。
 */
void scan_buffer(const std::vector<uint8_t>& buffer, uintptr_t base, size_t scan_extent,
                 int type, const uint8_t* pattern, size_t pattern_size, double epsilon,
                 size_t alignment, size_t limit, std::vector<uintptr_t>* out) {
    if (buffer.empty() || scan_extent == 0 || out->size() >= limit) {
        return;
    }
    const size_t first = static_cast<size_t>(align_up(base, alignment) - base);
    for (size_t offset = first;
         offset < scan_extent && offset + pattern_size <= buffer.size(); offset += alignment) {
        if (matches_at(buffer.data() + offset, type, pattern, pattern_size, epsilon)) {
            out->push_back(base + offset);
            if (out->size() >= limit) {
                return;
            }
        }
    }
}

}  // namespace

std::vector<MemoryRegion> read_maps() {
    std::vector<MemoryRegion> regions;
    FILE* file = fopen("/proc/self/maps", "re");
    if (file == nullptr) {
        LOGE("unable to open /proc/self/maps");
        return regions;
    }
    char line[512];
    while (fgets(line, sizeof(line), file) != nullptr) {
        MemoryRegion region;
        if (parse_line(line, &region) && region.end > region.start) {
            regions.push_back(region);
        }
    }
    fclose(file);
    return regions;
}

size_t page_size() {
    static const size_t size = [] {
        const long value = sysconf(_SC_PAGESIZE);
        return value > 0 ? static_cast<size_t>(value) : 4096u;
    }();
    return size;
}

size_t read_self_memory(uintptr_t address, void* out, size_t size) {
    if (out == nullptr || size == 0 || address == 0) {
        return 0;
    }
    struct iovec local;
    struct iovec remote;
    local.iov_base = out;
    local.iov_len = size;
    remote.iov_base = reinterpret_cast<void*>(address);
    remote.iov_len = size;

    // 走 raw syscall：宿主的 crc 模块 hook 了 libc 的 process_vm_readv，
    // 当 pid == self 时会返回被替换过的字节。
    const long copied = syscall(__NR_process_vm_readv, getpid(), &local, 1UL, &remote, 1UL, 0UL);
    if (copied <= 0) {
        return 0;
    }
    return static_cast<size_t>(copied) > size ? size : static_cast<size_t>(copied);
}

int protection_of(uintptr_t address) {
    for (const MemoryRegion& region : read_maps()) {
        if (address >= region.start && address < region.end) {
            return region.prot;
        }
    }
    return -1;
}

bool write_memory(uintptr_t address, const void* data, size_t size) {
    if (address == 0 || data == nullptr || size == 0) {
        return false;
    }
    const size_t page = page_size();
    const uintptr_t first_page = align_down(address, page);
    const uintptr_t last_page = align_down(address + size - 1, page);
    const size_t span = last_page - first_page + page;
    const int original = protection_of(address);

    // MAP_SHARED 的只读文件映射不允许 mprotect(PROT_WRITE)，所以先试 mprotect，
    // 失败再退回 /proc/self/mem（内核对 MAP_PRIVATE 映射仍然允许写）。
    if (mprotect(reinterpret_cast<void*>(first_page), span,
                 (original > 0 ? original : (PROT_READ | PROT_EXEC)) | PROT_WRITE) == 0) {
        memcpy(reinterpret_cast<void*>(address), data, size);
        if (original > 0) {
            mprotect(reinterpret_cast<void*>(first_page), span, original);
        }
        return true;
    }

    const int fd = open("/proc/self/mem", O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        LOGW("unable to open /proc/self/mem: %s", strerror(errno));
        return false;
    }
    const ssize_t written = pwrite(fd, data, size, static_cast<off_t>(address));
    close(fd);
    if (written != static_cast<ssize_t>(size)) {
        LOGW("pwrite /proc/self/mem failed at %p: %s", reinterpret_cast<void*>(address),
             written < 0 ? strerror(errno) : "short write");
        return false;
    }
    return true;
}

bool value_matches(uintptr_t address, int type, const uint8_t* pattern,
                   size_t pattern_size, double epsilon) {
    if (pattern == nullptr || pattern_size == 0) {
        return false;
    }
    uint8_t buffer[256];
    // 文本类型按实际长度比，其余类型按自身宽度比（pattern_size 由 Java 侧按宽度生成）。
    const size_t need = pattern_size;
    if (need > sizeof(buffer)) {
        return false;
    }
    if (read_self_memory(address, buffer, need) != need) {
        return false;
    }
    return matches_at(buffer, type, pattern, pattern_size, epsilon);
}

std::vector<uintptr_t> search_range(uintptr_t start, uintptr_t end, int type,
                                    const uint8_t* pattern, size_t pattern_size,
                                    double epsilon, size_t limit) {
    std::vector<uintptr_t> results;
    if (pattern == nullptr || pattern_size == 0 || end <= start || limit == 0) {
        return results;
    }

    // UTF-8 按字节对齐；数字类型按自身宽度对齐，同一份数据就不会被打出多份结果。
    const size_t alignment = type == TYPE_UTF8 ? 1 : std::min<size_t>(pattern_size, 8);
    const size_t keep = pattern_size - 1;  // 跨块匹配需要保留的重叠字节
    const size_t page = page_size();

    std::vector<uint8_t> stream;
    stream.reserve(kScanChunk + keep);
    uintptr_t stream_base = 0;
    // 一次读一大块：process_vm_readv 遇到不可读页只返回前半段，不会失败，
    // 所以按页读纯属自找 syscall 开销。
    std::vector<uint8_t> read_buffer(kScanChunk);

    uintptr_t cursor = start;
    while (cursor < end && results.size() < limit) {
        const size_t want = static_cast<size_t>(
                std::min<uintptr_t>(kScanChunk, end - cursor));
        const size_t copied = read_self_memory(cursor, read_buffer.data(), want);
        if (copied == 0) {
            // 这一块完全读不到：把已攒下的数据整段扫掉（后面不会再来数据，
            // 所以不需要再留跨块重叠区），再跳过一页继续找可读映射。
            if (!stream.empty()) {
                scan_buffer(stream, stream_base, stream.size(), type, pattern, pattern_size,
                            epsilon, alignment, limit, &results);
            }
            stream.clear();
            cursor += page;
            continue;
        }

        if (stream.empty()) {
            stream_base = cursor;
        }
        stream.insert(stream.end(), read_buffer.begin(), read_buffer.begin() + copied);

        if (stream.size() >= kScanChunk + keep) {
            scan_buffer(stream, stream_base, kScanChunk, type, pattern, pattern_size, epsilon,
                        alignment, limit, &results);
            stream.erase(stream.begin(), stream.begin() + kScanChunk);
            stream_base += kScanChunk;
        }
        cursor += copied;
    }

    if (!stream.empty() && results.size() < limit) {
        // 最后一块：后面不会再有数据，重叠区也要一起扫，否则区间末尾的匹配会被漏掉。
        // scan_buffer 自己会用 offset + pattern_size <= buffer.size() 兜住越界。
        scan_buffer(stream, stream_base, stream.size(), type, pattern, pattern_size, epsilon,
                    alignment, limit, &results);
    }
    return results;
}

std::vector<uintptr_t> filter_addresses(const std::vector<uintptr_t>& addresses, int type,
                                        const uint8_t* pattern, size_t pattern_size,
                                        double epsilon) {
    std::vector<uintptr_t> results;
    results.reserve(addresses.size());
    for (uintptr_t address : addresses) {
        if (value_matches(address, type, pattern, pattern_size, epsilon)) {
            results.push_back(address);
        }
    }
    return results;
}

std::string hex_dump(uintptr_t address, const uint8_t* data, size_t size) {
    std::string out;
    out.reserve(size * 4);
    char line[128];
    for (size_t offset = 0; offset < size; offset += 16) {
        const size_t count = std::min<size_t>(16, size - offset);
        snprintf(line, sizeof(line), "%016llx  ",
                 static_cast<unsigned long long>(address + offset));
        out.append(line);
        for (size_t i = 0; i < count; i++) {
            snprintf(line, sizeof(line), "%02x ", data[offset + i]);
            out.append(line);
            if (i == 7) {
                out.append(" ");
            }
        }
        for (size_t i = count; i < 16; i++) {
            out.append("   ");
            if (i == 7) {
                out.append(" ");
            }
        }
        out.append(" |");
        for (size_t i = 0; i < count; i++) {
            const uint8_t value = data[offset + i];
            out.push_back(value >= 0x20 && value < 0x7f ? static_cast<char>(value) : '.');
        }
        out.append("|\n");
    }
    return out;
}

}  // namespace bd

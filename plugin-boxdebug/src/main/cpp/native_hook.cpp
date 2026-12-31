#include "native_hook.h"

#include "box_log.h"
#include "elf_image.h"
#include "memory_tool.h"

#include <dobby.h>
#include <sys/syscall.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <ctime>
#include <cstring>
#include <map>
#include <mutex>

namespace bd {
namespace {

constexpr int kMaxHooks = 24;
constexpr size_t kMaxRecords = 1024;
constexpr int kPendingDepth = 64;

/**
 * 一条调用记录。参数在进入目标函数时写入，返回值在目标函数返回后补写，
 * 所以一条记录天然把「参数 + 返回值」配对在一起。
 *
 * <p>seq 用来判断这条记录是否已经被新调用覆盖（环形缓冲区回绕），
 * 也用来判断记录是否已经完整（returned）。</p>
 */
struct SlotRecord {
    uint32_t seq = 0;
    int hook = 0;
    uint64_t time_ms = 0;
    uint64_t tid = 0;
    uint64_t args[8] = {0};
    uint64_t ret = 0;
    bool returned = false;
};

struct HookSlot {
    bool used = false;
    int id = 0;
    uintptr_t target = 0;
    std::string name;
    std::string module;
    std::atomic<uint64_t> calls{0};
};

HookSlot g_slots[kMaxHooks];
std::mutex g_lock;
int g_next_id = 1;

SlotRecord g_records[kMaxRecords];
std::atomic<uint32_t> g_record_write{0};
std::atomic<uint32_t> g_record_cursor{0};

/** 每个线程一个 LIFO，记录「正在执行中的 hook 调用」的返回地址。 */
struct PendingEntry {
    uintptr_t lr = 0;
    uint32_t record = 0;
};
thread_local PendingEntry g_pending[kPendingDepth];
thread_local int g_pending_depth = 0;

uint64_t now_ms() {
    timespec ts{};
    clock_gettime(CLOCK_REALTIME, &ts);
    return static_cast<uint64_t>(ts.tv_sec) * 1000u +
           static_cast<uint64_t>(ts.tv_nsec) / 1000000u;
}

uint64_t current_tid() {
    return static_cast<uint64_t>(syscall(__NR_gettid));
}

std::string base_name(const std::string& path) {
    const size_t slash = path.rfind('/');
    return slash == std::string::npos ? path : path.substr(slash + 1);
}

bool has_elf_magic(uintptr_t address) {
    unsigned char magic[4] = {0};
    if (read_self_memory(address, magic, sizeof(magic)) != sizeof(magic)) {
        return false;
    }
    return magic[0] == 0x7f && magic[1] == 'E' && magic[2] == 'L' && magic[3] == 'F';
}

bool is_pseudo_path(const std::string& path) {
    return path.empty() || path[0] != '/';
}

}  // namespace

// 以下是 native_hook_asm.S 直接 bl 的入口，必须留在匿名 namespace 之外：
// 放进匿名 namespace 会拿到内部链接，汇编那个编译单元就链接不到它们。

// 24 个跳板在 native_hook_asm.S 里，签名各不相同，这里用函数指针表统一寻址。
extern "C" void bd_stub_0();
extern "C" void bd_stub_1();
extern "C" void bd_stub_2();
extern "C" void bd_stub_3();
extern "C" void bd_stub_4();
extern "C" void bd_stub_5();
extern "C" void bd_stub_6();
extern "C" void bd_stub_7();
extern "C" void bd_stub_8();
extern "C" void bd_stub_9();
extern "C" void bd_stub_10();
extern "C" void bd_stub_11();
extern "C" void bd_stub_12();
extern "C" void bd_stub_13();
extern "C" void bd_stub_14();
extern "C" void bd_stub_15();
extern "C" void bd_stub_16();
extern "C" void bd_stub_17();
extern "C" void bd_stub_18();
extern "C" void bd_stub_19();
extern "C" void bd_stub_20();
extern "C" void bd_stub_21();
extern "C" void bd_stub_22();
extern "C" void bd_stub_23();

const dobby_dummy_func_t g_stubs[kMaxHooks] = {
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_0), reinterpret_cast<dobby_dummy_func_t>(bd_stub_1),
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_2), reinterpret_cast<dobby_dummy_func_t>(bd_stub_3),
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_4), reinterpret_cast<dobby_dummy_func_t>(bd_stub_5),
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_6), reinterpret_cast<dobby_dummy_func_t>(bd_stub_7),
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_8), reinterpret_cast<dobby_dummy_func_t>(bd_stub_9),
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_10), reinterpret_cast<dobby_dummy_func_t>(bd_stub_11),
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_12), reinterpret_cast<dobby_dummy_func_t>(bd_stub_13),
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_14), reinterpret_cast<dobby_dummy_func_t>(bd_stub_15),
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_16), reinterpret_cast<dobby_dummy_func_t>(bd_stub_17),
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_18), reinterpret_cast<dobby_dummy_func_t>(bd_stub_19),
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_20), reinterpret_cast<dobby_dummy_func_t>(bd_stub_21),
        reinterpret_cast<dobby_dummy_func_t>(bd_stub_22), reinterpret_cast<dobby_dummy_func_t>(bd_stub_23),
};

// 跳板会按槽位下标读 origin，必须在本库内直接寻址（不能被 GOT 间接化）。
extern "C" __attribute__((visibility("hidden"))) void* bd_origins[kMaxHooks] = {};

extern "C" __attribute__((visibility("hidden"))) uint32_t bd_record_call(
        int slot, const uint64_t* regs) {
    const uint32_t index = g_record_write.fetch_add(1, std::memory_order_relaxed);
    if (slot < 0 || slot >= kMaxHooks || regs == nullptr) {
        return index;
    }
    SlotRecord& record = g_records[index % kMaxRecords];
    record.seq = index;
    record.hook = g_slots[slot].id;
    record.time_ms = now_ms();
    record.tid = current_tid();
    record.ret = 0;
    record.returned = false;
    for (int i = 0; i < 8; i++) {
        record.args[i] = regs[i];
    }
    g_slots[slot].calls.fetch_add(1, std::memory_order_relaxed);
    return index;
}

/**
 * 返回 0 表示已登记，非 0 表示嵌套太深——跳板会退化成纯尾调用。
 *
 * <p>嵌套太深时这条记录永远等不到返回值，而 {@link take_calls} 遇到未返回的记录会停下
 * 等待以保序，所以这里必须把它标成已完成，否则读取端会永久卡在这一条上。</p>
 */
extern "C" __attribute__((visibility("hidden"))) int bd_push_pending(
        uintptr_t lr, uint32_t record) {
    if (g_pending_depth >= kPendingDepth) {
        SlotRecord& dropped = g_records[record % kMaxRecords];
        if (dropped.seq == record) {
            dropped.returned = true;
        }
        return 1;
    }
    g_pending[g_pending_depth].lr = lr;
    g_pending[g_pending_depth].record = record;
    g_pending_depth++;
    return 0;
}

/** 补写返回值，并把真实的返回地址交回跳板。 */
extern "C" __attribute__((visibility("hidden"))) uintptr_t bd_record_return(
        const uint64_t* regs) {
    if (g_pending_depth <= 0) {
        LOGW("native hook return without pending entry");
        return 0;
    }
    const PendingEntry entry = g_pending[--g_pending_depth];
    SlotRecord& record = g_records[entry.record % kMaxRecords];
    if (record.seq == entry.record) {
        record.ret = regs != nullptr ? regs[0] : 0;
        record.returned = true;
    }
    return entry.lr;
}

std::vector<ModuleInfo> list_modules() {
    std::vector<ModuleInfo> modules;
    std::map<std::string, std::vector<MemoryRegion>> groups;
    std::vector<MemoryRegion> anonymous;
    for (const MemoryRegion& region : read_maps()) {
        if (is_pseudo_path(region.path)) {
            if (has_elf_magic(region.start)) {
                anonymous.push_back(region);
            }
            continue;
        }
        groups[region.path].push_back(region);
    }

    for (const auto& entry : groups) {
        const std::string& path = entry.first;
        const std::vector<MemoryRegion>& regions = entry.second;
        if (regions.empty()) {
            continue;
        }
        ModuleInfo module;
        module.path = path;
        module.name = base_name(path);
        module.base = regions.front().start;
        module.end = regions.back().end;
        // 映射起点不一定是 ELF 头（比如先映射了一段对齐填充），找真正有魔数的那条。
        for (const MemoryRegion& region : regions) {
            if (has_elf_magic(region.start)) {
                module.base = region.start;
                break;
            }
        }
        module.end = std::max(module.end, module.base);
        module.size = module.end - module.base;
        modules.push_back(std::move(module));
    }

    for (const MemoryRegion& region : anonymous) {
        ModuleInfo module;
        module.path = region.path;
        module.name = region.path.empty() ? "anonymous" : region.path;
        module.base = region.start;
        module.end = region.end;
        module.size = region.end - region.start;
        modules.push_back(std::move(module));
    }

    std::sort(modules.begin(), modules.end(), [](const ModuleInfo& a, const ModuleInfo& b) {
        return a.base < b.base;
    });
    return modules;
}

std::vector<SymbolInfo> list_symbols(uintptr_t base, const std::string& path, size_t limit) {
    std::vector<SymbolInfo> output;
    for (ElfSymbol& symbol : read_symbols(base, path, limit)) {
        SymbolInfo info;
        info.name = std::move(symbol.name);
        info.address = symbol.address;
        info.size = symbol.size;
        info.bind = symbol.bind;
        info.type = symbol.type;
        output.push_back(std::move(info));
    }
    return output;
}

uintptr_t find_symbol(uintptr_t base, const std::string& path, const std::string& name) {
    if (name.empty()) {
        return 0;
    }
    for (const SymbolInfo& symbol : list_symbols(base, path, 0)) {
        if (symbol.name == name) {
            return symbol.address;
        }
    }
    return 0;
}

int max_hooks() {
    return kMaxHooks;
}

int hook_at(uintptr_t target, const std::string& name, const std::string& module) {
    if (target == 0) {
        return -1;
    }
    std::lock_guard<std::mutex> guard(g_lock);
    int slot = -1;
    for (int i = 0; i < kMaxHooks; i++) {
        if (g_slots[i].used && g_slots[i].target == target) {
            return g_slots[i].id;  // 同一地址重复 hook：直接复用
        }
        if (!g_slots[i].used && slot < 0) {
            slot = i;
        }
    }
    if (slot < 0) {
        LOGW("native hook slots exhausted");
        return -1;
    }

    dobby_dummy_func_t origin = nullptr;
    const int result = DobbyHook(reinterpret_cast<void*>(target), g_stubs[slot], &origin);
    if (result != 0 || origin == nullptr) {
        LOGW("DobbyHook failed at %p: %d", reinterpret_cast<void*>(target), result);
        return -1;
    }
    bd_origins[slot] = reinterpret_cast<void*>(origin);
    g_slots[slot].used = true;
    g_slots[slot].id = g_next_id++;
    g_slots[slot].target = target;
    g_slots[slot].name = name;
    g_slots[slot].module = module;
    g_slots[slot].calls.store(0, std::memory_order_relaxed);
    return g_slots[slot].id;
}

bool unhook(int id) {
    std::lock_guard<std::mutex> guard(g_lock);
    for (int i = 0; i < kMaxHooks; i++) {
        if (!g_slots[i].used || g_slots[i].id != id) {
            continue;
        }
        // 先把跳板指回原始函数，再从 Dobby 的拦截器表里摘除，避免窗口期跳到空指针。
        void* origin = bd_origins[i];
        bd_origins[i] = nullptr;
        const int result = DobbyDestroy(reinterpret_cast<void*>(g_slots[i].target));
        g_slots[i].used = false;
        g_slots[i].id = 0;
        g_slots[i].target = 0;
        g_slots[i].name.clear();
        g_slots[i].module.clear();
        if (result != 0) {
            LOGW("DobbyDestroy failed: %d (origin %p)", result, origin);
        }
        return true;
    }
    return false;
}

std::vector<HookInfo> list_hooks() {
    std::vector<HookInfo> hooks;
    std::lock_guard<std::mutex> guard(g_lock);
    for (const HookSlot& slot : g_slots) {
        if (!slot.used) {
            continue;
        }
        HookInfo info;
        info.id = slot.id;
        info.name = slot.name;
        info.module = slot.module;
        info.target = slot.target;
        info.active = true;
        info.calls = slot.calls.load(std::memory_order_relaxed);
        hooks.push_back(std::move(info));
    }
    return hooks;
}

std::vector<CallRecord> take_calls(size_t max) {
    std::vector<CallRecord> output;
    if (max == 0) {
        return output;
    }
    const uint32_t write = g_record_write.load(std::memory_order_relaxed);
    uint32_t cursor = g_record_cursor.load(std::memory_order_relaxed);
    // 写入端跑得太快时，只保留最近 kMaxRecords 条。
    if (write - cursor > kMaxRecords) {
        cursor = write - static_cast<uint32_t>(kMaxRecords);
    }
    while (cursor < write && output.size() < max) {
        const SlotRecord& record = g_records[cursor % kMaxRecords];
        if (record.seq != cursor) {
            cursor++;  // 已被新记录覆盖
            continue;
        }
        if (!record.returned) {
            break;  // 还没返回：留着下次再取，保证顺序
        }
        CallRecord call;
        call.hook = record.hook;
        call.time_ms = record.time_ms;
        call.tid = record.tid;
        for (int i = 0; i < 8; i++) {
            call.args[i] = record.args[i];
        }
        call.ret = record.ret;
        output.push_back(call);
        cursor++;
    }
    g_record_cursor.store(cursor, std::memory_order_relaxed);
    return output;
}

void clear_calls() {
    g_record_write.store(0, std::memory_order_relaxed);
    g_record_cursor.store(0, std::memory_order_relaxed);
}

}  // namespace bd

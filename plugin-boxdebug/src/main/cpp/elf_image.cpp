#include "elf_image.h"

#include "box_log.h"
#include "memory_tool.h"

#include <elf.h>

#include <algorithm>
#include <cstring>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace bd {
namespace {

constexpr size_t kMaxStrtabSize = 32u << 20;  // 名字表撑死几十 MB，超过就当数据坏了
constexpr size_t kSymChunk = 512;            // 一次读 512 个符号项

bool read_exact(uintptr_t address, void* out, size_t size) {
    return size == 0 || read_self_memory(address, out, size) == size;
}

size_t align_down_vaddr(uint64_t value) {
    const size_t page = page_size();
    return static_cast<size_t>(value) & ~(page - 1);
}

/** 从 .gnu_hash 推断符号表项数。 */
size_t gnu_hash_count(uintptr_t address) {
    uint32_t header[4] = {0};
    if (!read_exact(address, header, sizeof(header))) {
        return 0;
    }
    const uint32_t buckets = header[0];
    const uint32_t symoffset = header[1];
    const uint32_t bloom_size = header[2];
    if (buckets == 0 || buckets > (1u << 22) || bloom_size > (1u << 22)) {
        return 0;
    }
    // Elf64 的 bloom 每项 8 字节。
    const uintptr_t bucket_address = address + 16 + static_cast<uintptr_t>(bloom_size) * 8;
    uint32_t last = 0;
    std::vector<uint32_t> buffer(1024);
    for (uint32_t done = 0; done < buckets; ) {
        const uint32_t want = std::min<uint32_t>(static_cast<uint32_t>(buffer.size()), buckets - done);
        if (!read_exact(bucket_address + static_cast<uintptr_t>(done) * 4, buffer.data(),
                        want * 4)) {
            return 0;
        }
        for (uint32_t i = 0; i < want; i++) {
            last = std::max(last, buffer[i]);
        }
        done += want;
    }
    if (last < symoffset) {
        return 0;
    }
    // 链式区每个元素的最低位为 1 表示该项是该桶最后一个符号。
    const uintptr_t chain = bucket_address + static_cast<uintptr_t>(buckets) * 4;
    uint32_t index = last;
    uint32_t value = 0;
    constexpr uint32_t kMaxSymbols = 4u << 20;
    while (index - last < kMaxSymbols) {
        if (!read_exact(chain + static_cast<uintptr_t>(index - symoffset) * 4, &value, 4)) {
            break;
        }
        index++;
        if (value & 1u) {
            break;
        }
    }
    return index;
}

/** 从 DT_HASH 的 nchain 拿符号表项数。 */
size_t sysv_hash_count(uintptr_t address) {
    uint32_t header[2] = {0};
    if (!read_exact(address, header, sizeof(header))) {
        return 0;
    }
    return header[1];
}

/** 复制 strtab 里偏移处的一个 C 字符串。 */
const char* name_at(const std::vector<char>& strtab, uint64_t offset) {
    if (offset == 0 || offset >= strtab.size()) {
        return nullptr;
    }
    return strtab.data() + offset;
}

/**
 * 已加载 ELF 的 DYNAMIC 段里，d_ptr 通常已经被动态链接器重定位成绝对地址；
 * 少数情况下拿到的是文件内的 vaddr，用 load bias 兜底。
 */
uintptr_t resolve_ptr(uintptr_t load_bias, uint64_t value) {
    if (value == 0) {
        return 0;
    }
    if (value >= load_bias) {
        return static_cast<uintptr_t>(value);
    }
    return load_bias + static_cast<uintptr_t>(value);
}

void append_dynsym(uintptr_t load_bias, const Elf64_Dyn* dyn, size_t dyn_count,
                   size_t max, std::vector<ElfSymbol>* out) {
    uint64_t symtab = 0;
    uint64_t strtab = 0;
    uint64_t strsz = 0;
    size_t syment = sizeof(Elf64_Sym);
    uint64_t hash = 0;
    uint64_t gnu_hash = 0;
    for (size_t i = 0; i < dyn_count; i++) {
        const Elf64_Dyn& entry = dyn[i];
        switch (entry.d_tag) {
            case DT_SYMTAB: symtab = entry.d_un.d_ptr; break;
            case DT_STRTAB: strtab = entry.d_un.d_ptr; break;
            case DT_STRSZ: strsz = entry.d_un.d_val; break;
            case DT_SYMENT: syment = entry.d_un.d_val; break;
            case DT_HASH: hash = entry.d_un.d_ptr; break;
            case DT_GNU_HASH: gnu_hash = entry.d_un.d_ptr; break;
            default: break;
        }
    }
    if (symtab == 0 || strtab == 0 || syment != sizeof(Elf64_Sym)) {
        return;
    }
    const uintptr_t symtab_address = resolve_ptr(load_bias, symtab);
    const uintptr_t strtab_address = resolve_ptr(load_bias, strtab);

    size_t count = gnu_hash != 0 ? gnu_hash_count(resolve_ptr(load_bias, gnu_hash)) : 0;
    if (count == 0 && hash != 0) {
        count = sysv_hash_count(resolve_ptr(load_bias, hash));
    }
    if (count == 0) {
        // 退化路径：用 strtab - symtab 的距离估项数（两者地址顺序稳定时有效）。
        const uintptr_t gap = strtab_address > symtab_address ? strtab_address - symtab_address : 0;
        count = gap / syment;
    }
    if (count == 0) {
        return;
    }

    size_t strtab_size = strsz != 0 ? static_cast<size_t>(strsz) : 0;
    if (strtab_size == 0) {
        strtab_size = std::min<size_t>(kMaxStrtabSize, count * 32);
    }
    strtab_size = std::min(strtab_size, kMaxStrtabSize);
    std::vector<char> names(strtab_size);
    if (!read_exact(strtab_address, names.data(), strtab_size)) {
        names.resize(read_self_memory(strtab_address, names.data(), strtab_size));
    }
    if (names.empty()) {
        return;
    }
    // 名字表被截断时最后一个名字没有结尾 0，补一个，避免 assign() 读越过缓冲区。
    names.push_back('\0');

    std::vector<Elf64_Sym> chunk(kSymChunk);
    for (size_t offset = 0; offset < count; offset += kSymChunk) {
        const size_t want = std::min(kSymChunk, count - offset);
        if (!read_exact(symtab_address + offset * syment, chunk.data(), want * syment)) {
            break;
        }
        for (size_t i = 0; i < want; i++) {
            if (max != 0 && out->size() >= max) {
                return;
            }
            const Elf64_Sym& sym = chunk[i];
            if (sym.st_shndx == SHN_UNDEF || sym.st_value == 0) {
                continue;
            }
            const char* name = name_at(names, sym.st_name);
            if (name == nullptr || name[0] == '\0') {
                continue;
            }
            const size_t remaining = names.size() - static_cast<size_t>(sym.st_name);
            ElfSymbol symbol;
            symbol.name.assign(name, strnlen(name, remaining));
            symbol.address = load_bias + sym.st_value;
            symbol.size = sym.st_size;
            symbol.bind = ELF64_ST_BIND(sym.st_info);
            symbol.type = ELF64_ST_TYPE(sym.st_info);
            out->push_back(std::move(symbol));
        }
    }
}

/** 追加文件里的 .symtab（只有未 strip 的 so 才有）。 */
void append_symtab(uintptr_t load_bias, const std::string& path, size_t max,
                   std::vector<ElfSymbol>* out) {
    if (path.empty()) {
        return;
    }
    const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        return;
    }
    struct stat info {};
    if (fstat(fd, &info) != 0 || info.st_size <= (off_t) sizeof(Elf64_Ehdr)) {
        close(fd);
        return;
    }
    const size_t size = static_cast<size_t>(info.st_size);
    void* mapped = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (mapped == MAP_FAILED) {
        return;
    }
    const auto* base = static_cast<const uint8_t*>(mapped);
    const auto* ehdr = reinterpret_cast<const Elf64_Ehdr*>(base);
    if (memcmp(ehdr->e_ident, ELFMAG, SELFMAG) != 0 || ehdr->e_ident[EI_CLASS] != ELFCLASS64 ||
        ehdr->e_shentsize != sizeof(Elf64_Shdr) || ehdr->e_shoff == 0 ||
        ehdr->e_shoff + (uint64_t) ehdr->e_shnum * sizeof(Elf64_Shdr) > size) {
        munmap(mapped, size);
        return;
    }
    const auto* sections = reinterpret_cast<const Elf64_Shdr*>(base + ehdr->e_shoff);
    for (size_t i = 0; i < ehdr->e_shnum; i++) {
        const Elf64_Shdr& section = sections[i];
        if (section.sh_type != SHT_SYMTAB || section.sh_entsize != sizeof(Elf64_Sym)) {
            continue;
        }
        if (section.sh_link >= ehdr->e_shnum) {
            continue;
        }
        const Elf64_Shdr& strings = sections[section.sh_link];
        if (strings.sh_offset + strings.sh_size > size ||
            section.sh_offset + section.sh_size > size) {
            continue;
        }
        const char* strtab = reinterpret_cast<const char*>(base + strings.sh_offset);
        const size_t strtab_size = static_cast<size_t>(strings.sh_size);
        const size_t count = static_cast<size_t>(section.sh_size / section.sh_entsize);
        const auto* symbols = reinterpret_cast<const Elf64_Sym*>(base + section.sh_offset);
        for (size_t index = 0; index < count; index++) {
            if (max != 0 && out->size() >= max) {
                munmap(mapped, size);
                return;
            }
            const Elf64_Sym& sym = symbols[index];
            if (sym.st_shndx == SHN_UNDEF || sym.st_value == 0 || sym.st_name >= strtab_size) {
                continue;
            }
            const char* name = strtab + sym.st_name;
            if (name[0] == '\0') {
                continue;
            }
            const size_t remaining = strtab_size - static_cast<size_t>(sym.st_name);
            ElfSymbol symbol;
            symbol.name.assign(name, strnlen(name, remaining));
            symbol.address = load_bias + sym.st_value;
            symbol.size = sym.st_size;
            symbol.bind = ELF64_ST_BIND(sym.st_info);
            symbol.type = ELF64_ST_TYPE(sym.st_info);
            out->push_back(std::move(symbol));
        }
    }
    munmap(mapped, size);
}

}  // namespace

std::vector<ElfSymbol> read_symbols(uintptr_t bias, const std::string& path, size_t max) {
    std::vector<ElfSymbol> symbols;
    if (bias == 0) {
        return symbols;
    }
    Elf64_Ehdr header{};
    if (!read_exact(bias, &header, sizeof(header))) {
        LOGW("unable to read ELF header at %p", reinterpret_cast<void*>(bias));
        return symbols;
    }
    if (memcmp(header.e_ident, ELFMAG, SELFMAG) != 0 ||
        header.e_ident[EI_CLASS] != ELFCLASS64 || header.e_phoff == 0 ||
        header.e_phentsize != sizeof(Elf64_Phdr)) {
        LOGW("not an ELF64 image at %p", reinterpret_cast<void*>(bias));
        return symbols;
    }

    const size_t phnum = std::min<size_t>(header.e_phnum, 512);
    std::vector<Elf64_Phdr> headers(phnum);
    if (phnum == 0 || !read_exact(bias + header.e_phoff, headers.data(),
                                  phnum * sizeof(Elf64_Phdr))) {
        return symbols;
    }

    // 头部的 e_phoff 是文件偏移。第一个 PT_LOAD 的 p_offset 通常为 0，
    // 所以整个头部可以按 "内存地址 = 基址 + 文件偏移" 读出来。
    uint64_t min_vaddr = UINT64_MAX;
    const Elf64_Phdr* dynamic = nullptr;
    for (const Elf64_Phdr& phdr : headers) {
        if (phdr.p_type == PT_LOAD) {
            min_vaddr = std::min<uint64_t>(min_vaddr, phdr.p_vaddr);
        } else if (phdr.p_type == PT_DYNAMIC) {
            dynamic = &phdr;
        }
    }
    if (min_vaddr == UINT64_MAX) {
        return symbols;
    }
    // load bias 的定义：运行时地址 = load bias + p_vaddr。
    // 传进来的 bias 是 maps 里 offset 为 0 的那条映射的起始地址，它对应
    // 首个 PT_LOAD 的对齐后 vaddr，所以扣掉它才是真正的 load bias。
    const size_t vaddr_base = align_down_vaddr(min_vaddr);
    const uintptr_t load_bias = bias >= vaddr_base ? bias - vaddr_base : bias;

    if (dynamic != nullptr) {
        const size_t count = static_cast<size_t>(dynamic->p_filesz / sizeof(Elf64_Dyn));
        std::vector<Elf64_Dyn> entries(std::min<size_t>(count, 4096));
        if (!entries.empty() &&
            read_exact(load_bias + dynamic->p_vaddr, entries.data(),
                       entries.size() * sizeof(Elf64_Dyn))) {
            append_dynsym(load_bias, entries.data(), entries.size(), max, &symbols);
        }
    }

    if (max == 0 || symbols.size() < max) {
        append_symtab(load_bias, path, max, &symbols);
    }

    std::sort(symbols.begin(), symbols.end(), [](const ElfSymbol& a, const ElfSymbol& b) {
        if (a.address != b.address) {
            return a.address < b.address;
        }
        return a.name < b.name;
    });
    return symbols;
}

}  // namespace bd

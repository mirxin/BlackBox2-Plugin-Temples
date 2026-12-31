#include "symbol_finder.h"
#include <android/log.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <cstring>
#include <fstream>

#define LOG_TAG "[SymbolFinder]"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// ==================== 构造函数 ====================

SymbolFinder::SymbolFinder(std::string_view so_name) : so_name_(so_name) {
    LOGD("SymbolFinder constructor: %s", so_name_.c_str());

    if (!FindModuleBase()) {
        LOGE("Failed to find module base for %s", so_name_.c_str());
        return;
    }

    LOGD("Module base: %p", base);

    // 打开SO文件
    int fd = open(so_name_.c_str(), O_RDONLY);
    if (fd < 0) {
        LOGE("Failed to open %s", so_name_.c_str());
        return;
    }

    // 获取文件大小
    size = lseek(fd, 0, SEEK_END);
    if (size <= 0) {
        LOGE("lseek failed for %s", so_name_.c_str());
        close(fd);
        return;
    }

    // mmap映射文件
    header = mmap(nullptr, size, PROT_READ, MAP_SHARED, fd, 0);
    close(fd);

    if (header == MAP_FAILED) {
        LOGE("mmap failed for %s", so_name_.c_str());
        header = nullptr;
        return;
    }

    if (!IsValidElf()) {
        LOGE("Invalid ELF file: %s", so_name_.c_str());
        munmap(header, size);
        header = nullptr;
        return;
    }

    auto* ehdr = static_cast<ElfW(Ehdr)*>(header);
    auto* shdr = reinterpret_cast<ElfW(Shdr)*>(reinterpret_cast<uintptr_t>(header) + ehdr->e_shoff);
    
    // 获取节头字符串表
    auto* shstrtab = reinterpret_cast<const char*>(
        reinterpret_cast<uintptr_t>(header) + shdr[ehdr->e_shstrndx].sh_offset);

    LOGD("Parsing section headers, count=%d", ehdr->e_shnum);

    for (int i = 0; i < ehdr->e_shnum; i++) {
        auto* section = &shdr[i];
        const char* name = shstrtab + section->sh_name;

        switch (section->sh_type) {
            case SHT_DYNSYM: {
                dynsym_start = reinterpret_cast<ElfW(Sym)*>(
                    reinterpret_cast<uintptr_t>(header) + section->sh_offset);
                LOGD("Found .dynsym at %p", dynsym_start);
                break;
            }
            case SHT_SYMTAB: {
                if (strcmp(name, ".symtab") == 0) {
                    symtab_start = reinterpret_cast<ElfW(Sym)*>(
                        reinterpret_cast<uintptr_t>(header) + section->sh_offset);
                    symtab_count = section->sh_size / section->sh_entsize;
                    LOGD("Found .symtab at %p, count=%u", symtab_start, symtab_count);
                }
                break;
            }
            case SHT_STRTAB: {
                if (strcmp(name, ".dynstr") == 0) {
                    strtab_start = reinterpret_cast<const char*>(
                        reinterpret_cast<uintptr_t>(header) + section->sh_offset);
                    LOGD("Found .dynstr at %p", strtab_start);
                }
                if (strcmp(name, ".strtab") == 0) {
                    symstr_offset = section->sh_offset;
                    LOGD("Found .strtab at offset 0x%llx", symstr_offset);
                }
                break;
            }
            case SHT_HASH: {
                auto* d_un = reinterpret_cast<ElfW(Word)*>(
                    reinterpret_cast<uintptr_t>(header) + section->sh_offset);
                nbucket_ = d_un[0];
                bucket_ = d_un + 2;
                chain_ = bucket_ + nbucket_;
                LOGD("Found .hash: nbucket=%u, bucket=%p, chain=%p", 
                     nbucket_, bucket_, chain_);
                break;
            }
            case SHT_GNU_HASH: {
                auto* d_buf = reinterpret_cast<ElfW(Word)*>(
                    reinterpret_cast<uintptr_t>(header) + section->sh_offset);
                gnu_nbucket_ = d_buf[0];
                gnu_symndx_ = d_buf[1];
                gnu_bloom_size_ = d_buf[2];
                gnu_shift2_ = d_buf[3];
                gnu_bloom_filter_ = reinterpret_cast<ElfW(Addr)*>(d_buf + 4);
                gnu_bucket_ = reinterpret_cast<ElfW(Word)*>(
                    gnu_bloom_filter_ + gnu_bloom_size_);
                gnu_chain_ = gnu_bucket_ + gnu_nbucket_ - gnu_symndx_;
                LOGD("Found .gnu.hash: nbucket=%u, symndx=%u, bloom_size=%u, shift2=%u",
                     gnu_nbucket_, gnu_symndx_, gnu_bloom_size_, gnu_shift2_);
                break;
            }
        }
    }

    LOGI("SymbolFinder initialized for %s", so_name_.c_str());
}

// ==================== 析构函数 ====================

SymbolFinder::~SymbolFinder() {
    if (header) {
        munmap(header, size);
        header = nullptr;
    }
}

// ==================== 从maps查找模块基址 ====================

bool SymbolFinder::FindModuleBase() {
    std::ifstream maps("/proc/self/maps");
    if (!maps.is_open()) {
        LOGE("Failed to open /proc/self/maps");
        return false;
    }

    std::string line;
    bool found = false;

    while (std::getline(maps, line)) {
        // 查找包含so_name的行，且权限为r-xp或r--p
        if (line.find(so_name_) != std::string::npos &&
            (line.find("r-xp") != std::string::npos || 
             line.find("r--p") != std::string::npos)) {
            
            LOGD("Found in maps: %s", line.c_str());
            
            // 解析基址
            size_t pos = line.find('-');
            if (pos != std::string::npos) {
                std::string addr_str = line.substr(0, pos);
                base = reinterpret_cast<void*>(strtoul(addr_str.c_str(), nullptr, 16));
                found = true;
                
                // 更新完整路径
                auto begin = line.find_last_of(' ');
                if (begin != std::string::npos) {
                    std::string path = line.substr(begin + 1);
                    if (!path.empty() && path.back() == '\n') {
                        path.pop_back();
                    }
                    if (path.find(so_name_) != std::string::npos) {
                        so_name_ = path;
                        LOGD("Updated path: %s", so_name_.c_str());
                    }
                }
                break;
            }
        }
    }

    maps.close();
    return found;
}

// ==================== ELF哈希查找 ====================

ElfW(Addr) SymbolFinder::ElfLookup(std::string_view name, uint32_t hash) const {
    if (nbucket_ == 0 || bucket_ == nullptr || chain_ == nullptr || 
        dynsym_start == nullptr || strtab_start == nullptr) {
        return 0;
    }

    for (auto n = bucket_[hash % nbucket_]; n != 0; n = chain_[n]) {
        auto* sym = dynsym_start + n;
        if (name == strtab_start + sym->st_name) {
            LOGD("ELF hash found: %s at 0x%llx", name.data(), sym->st_value);
            return sym->st_value;
        }
    }
    return 0;
}

// ==================== GNU哈希查找 ====================

ElfW(Addr) SymbolFinder::GnuLookup(std::string_view name, uint32_t hash) const {
    static constexpr auto bloom_mask_bits = sizeof(ElfW(Addr)) * 8;

    if (gnu_nbucket_ == 0 || gnu_bloom_size_ == 0 || 
        gnu_bloom_filter_ == nullptr || gnu_bucket_ == nullptr || 
        gnu_chain_ == nullptr || dynsym_start == nullptr || strtab_start == nullptr) {
        return 0;
    }

    auto bloom_word = gnu_bloom_filter_[(hash / bloom_mask_bits) % gnu_bloom_size_];
    uintptr_t mask = 0
                     | (uintptr_t)1 << (hash % bloom_mask_bits)
                     | (uintptr_t)1 << ((hash >> gnu_shift2_) % bloom_mask_bits);
    
    if ((mask & bloom_word) == mask) {
        auto sym_index = gnu_bucket_[hash % gnu_nbucket_];
        if (sym_index >= gnu_symndx_) {
            do {
                auto* sym = dynsym_start + sym_index;
                if (((gnu_chain_[sym_index] ^ hash) >> 1) == 0 &&
                    name == strtab_start + sym->st_name) {
                    LOGD("GNU hash found: %s at 0x%llx", name.data(), sym->st_value);
                    return sym->st_value;
                }
            } while ((gnu_chain_[sym_index++] & 1) == 0);
        }
    }
    return 0;
}

// ==================== 线性查找 ====================

ElfW(Addr) SymbolFinder::LinearLookup(std::string_view name) const {
    if (symtab_start == nullptr || symtab_count == 0) {
        return 0;
    }

    // 使用缓存加速
    std::string name_str(name);
    auto it = symtab_cache_.find(name_str);
    if (it != symtab_cache_.end()) {
        if (it->second != nullptr) {
            LOGD("Linear cache hit: %s at 0x%llx", name.data(), it->second->st_value);
            return it->second->st_value;
        }
        return 0;
    }

    // 构建缓存（只构建一次）
    if (symtab_cache_.empty()) {
        LOGD("Building symbol cache...");
        for (ElfW(Word) i = 0; i < symtab_count; i++) {
            auto* sym = symtab_start + i;
            unsigned int st_type = ELF_ST_TYPE(sym->st_info);
            const char* st_name = reinterpret_cast<const char*>(
                reinterpret_cast<uintptr_t>(header) + symstr_offset + sym->st_name);
            
            if ((st_type == STT_FUNC || st_type == STT_OBJECT) && sym->st_size > 0) {
                symtab_cache_[st_name] = sym;
            }
        }
        LOGD("Symbol cache built, count=%zu", symtab_cache_.size());
    }

    // 查找
    auto it2 = symtab_cache_.find(name_str);
    if (it2 != symtab_cache_.end()) {
        LOGD("Linear lookup found: %s at 0x%llx", name.data(), it2->second->st_value);
        return it2->second->st_value;
    }

    return 0;
}

// ==================== 公共查找接口 ====================

ElfW(Addr) SymbolFinder::FindSymbol(std::string_view symbol_name) {
    if (!IsValid()) {
        LOGE("SymbolFinder not initialized");
        return 0;
    }

    LOGD("FindSymbol: %s", symbol_name.data());

    uint32_t gnu_hash = GnuHash(symbol_name);
    uint32_t elf_hash = ElfHash(symbol_name);

    // 1. GNU哈希查找
    auto offset = GnuLookup(symbol_name, gnu_hash);
    if (offset > 0) {
        LOGI("Found %s at 0x%llx in %s (gnu hash)", 
             symbol_name.data(), offset, so_name_.c_str());
        return offset;
    }

    // 2. ELF哈希查找
    offset = ElfLookup(symbol_name, elf_hash);
    if (offset > 0) {
        LOGI("Found %s at 0x%llx in %s (elf hash)", 
             symbol_name.data(), offset, so_name_.c_str());
        return offset;
    }

    // 3. 线性查找
    offset = LinearLookup(symbol_name);
    if (offset > 0) {
        LOGI("Found %s at 0x%llx in %s (linear lookup)", 
             symbol_name.data(), offset, so_name_.c_str());
        return offset;
    }

    LOGW("Symbol %s not found in %s", symbol_name.data(), so_name_.c_str());
    return 0;
}

// ==================== 哈希计算函数 ====================

uint32_t SymbolFinder::ElfHash(std::string_view name) {
    uint32_t h = 0;
    for (char c : name) {
        h = (h << 4) + static_cast<unsigned char>(c);
        uint32_t g = h & 0xf0000000;
        if (g != 0) {
            h ^= g >> 24;
        }
        h &= ~g;
    }
    return h;
}

uint32_t SymbolFinder::GnuHash(std::string_view name) {
    uint32_t h = 5381;
    for (char c : name) {
        h = h * 33 + static_cast<unsigned char>(c);
    }
    return h;
}

// ==================== 验证ELF头 ====================

bool SymbolFinder::IsValidElf() const {
    if (header == nullptr) return false;
    
    auto* ehdr = static_cast<ElfW(Ehdr)*>(header);
    return ehdr->e_ident[EI_MAG0] == ELFMAG0 &&
           ehdr->e_ident[EI_MAG1] == ELFMAG1 &&
           ehdr->e_ident[EI_MAG2] == ELFMAG2 &&
           ehdr->e_ident[EI_MAG3] == ELFMAG3;
}
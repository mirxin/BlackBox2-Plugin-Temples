#ifndef SYMBOL_FINDER_H
#define SYMBOL_FINDER_H

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>
#include <elf.h>

// 根据架构选择ELF类型
#if defined(__LP64__)
#define ElfW(type) Elf64_##type
#else
#define ElfW(type) Elf32_##type
#endif

class SymbolFinder {
public:
    /**
     * 构造函数
     * @param so_name SO文件名（如 "libexample.so"）
     */
    explicit SymbolFinder(std::string_view so_name);
    ~SymbolFinder();

    /**
     * 根据名称查找符号地址
     * @param symbol_name 符号名称
     * @return 符号地址（相对于SO基址的偏移），失败返回0
     */
    ElfW(Addr) FindSymbol(std::string_view symbol_name);

    /**
     * 获取SO基址
     */
    void* GetBase() const { return base; }

    /**
     * 是否有效
     */
    bool IsValid() const { return base != nullptr && header != nullptr; }

private:
    /**
     * 从/proc/self/maps查找模块基址
     */
    bool FindModuleBase();

    /**
     * 通过GNU哈希查找
     */
    ElfW(Addr) GnuLookup(std::string_view name, uint32_t hash) const;

    /**
     * 通过ELF哈希查找
     */
    ElfW(Addr) ElfLookup(std::string_view name, uint32_t hash) const;

    /**
     * 通过线性查找（遍历符号表）
     */
    ElfW(Addr) LinearLookup(std::string_view name) const;

    /**
     * 计算ELF哈希值
     */
    static uint32_t ElfHash(std::string_view name);

    /**
     * 计算GNU哈希值
     */
    static uint32_t GnuHash(std::string_view name);

    /**
     * 检查ELF头是否有效
     */
    bool IsValidElf() const;

private:
    std::string so_name_;                           // SO文件名
    void* base = nullptr;                          // SO基址
    void* header = nullptr;                       // ELF头映射
    size_t size = 0;                              // 文件大小

    // 符号表相关
    ElfW(Sym)* dynsym_start = nullptr;           // 动态符号表起始
    ElfW(Sym)* symtab_start = nullptr;           // 符号表起始
    const char* strtab_start = nullptr;          // 字符串表起始
    ElfW(Word) symtab_count = 0;                 // 符号数量
    ElfW(Off) symstr_offset = 0;                 // 字符串表偏移

    // ELF哈希表
    ElfW(Word) nbucket_ = 0;
    ElfW(Word)* bucket_ = nullptr;
    ElfW(Word)* chain_ = nullptr;

    // GNU哈希表
    ElfW(Word) gnu_nbucket_ = 0;
    ElfW(Word) gnu_symndx_ = 0;
    ElfW(Word) gnu_bloom_size_ = 0;
    ElfW(Word) gnu_shift2_ = 0;
    ElfW(Addr)* gnu_bloom_filter_ = nullptr;
    ElfW(Word)* gnu_bucket_ = nullptr;
    ElfW(Word)* gnu_chain_ = nullptr;

    // 线性查找缓存
    mutable std::unordered_map<std::string, ElfW(Sym)*> symtab_cache_;
};

#endif // SYMBOL_FINDER_H
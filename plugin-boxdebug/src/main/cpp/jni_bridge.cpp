#include "elf_image.h"
#include "memory_tool.h"
#include "native_hook.h"

#include <jni.h>
#include <sys/mman.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "box_log.h"

namespace {

std::string to_string(JNIEnv* env, jstring value) {
    if (value == nullptr) {
        return {};
    }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

/** 把一列字符串塞进 String[]。 */
jobjectArray to_array(JNIEnv* env, const std::vector<std::string>& items) {
    jclass string_class = env->FindClass("java/lang/String");
    if (string_class == nullptr) {
        return nullptr;
    }
    jobjectArray array = env->NewObjectArray(static_cast<jsize>(items.size()), string_class,
                                             nullptr);
    if (array == nullptr) {
        return nullptr;
    }
    for (size_t i = 0; i < items.size(); i++) {
        jstring item = env->NewStringUTF(items[i].c_str());
        if (item == nullptr) {
            continue;
        }
        env->SetObjectArrayElement(array, static_cast<jsize>(i), item);
        env->DeleteLocalRef(item);
    }
    return array;
}

jlongArray to_array(JNIEnv* env, const std::vector<uintptr_t>& items) {
    jlongArray array = env->NewLongArray(static_cast<jsize>(items.size()));
    if (array == nullptr || items.empty()) {
        return array;
    }
    std::vector<jlong> values(items.size());
    for (size_t i = 0; i < items.size(); i++) {
        values[i] = static_cast<jlong>(items[i]);
    }
    env->SetLongArrayRegion(array, 0, static_cast<jsize>(values.size()), values.data());
    return array;
}

std::vector<uint8_t> to_bytes(JNIEnv* env, jbyteArray value) {
    std::vector<uint8_t> bytes;
    if (value == nullptr) {
        return bytes;
    }
    const jsize size = env->GetArrayLength(value);
    if (size <= 0) {
        return bytes;
    }
    bytes.resize(static_cast<size_t>(size));
    env->GetByteArrayRegion(value, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    return bytes;
}

std::vector<uintptr_t> to_addresses(JNIEnv* env, jlongArray value) {
    std::vector<uintptr_t> addresses;
    if (value == nullptr) {
        return addresses;
    }
    const jsize size = env->GetArrayLength(value);
    if (size <= 0) {
        return addresses;
    }
    std::vector<jlong> raw(static_cast<size_t>(size));
    env->GetLongArrayRegion(value, 0, size, raw.data());
    addresses.reserve(raw.size());
    for (jlong item : raw) {
        addresses.push_back(static_cast<uintptr_t>(item));
    }
    return addresses;
}

std::string hex64(uint64_t value) {
    char buffer[32];
    snprintf(buffer, sizeof(buffer), "%llx", static_cast<unsigned long long>(value));
    return buffer;
}

}  // namespace

extern "C" {

/** 模块列表：每项 "base|size|name|path"。 */
JNIEXPORT jobjectArray JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeListModules(JNIEnv* env, jclass) {
    std::vector<std::string> items;
    for (const bd::ModuleInfo& module : bd::list_modules()) {
        std::string line = hex64(module.base);
        line += '|';
        line += hex64(module.size);
        line += '|';
        line += module.name;
        line += '|';
        line += module.path;
        items.push_back(std::move(line));
    }
    return to_array(env, items);
}

/** 内存区间：每项 "start|end|prot|path"。 */
JNIEXPORT jobjectArray JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeListRegions(JNIEnv* env, jclass) {
    std::vector<std::string> items;
    for (const bd::MemoryRegion& region : bd::read_maps()) {
        std::string line = hex64(region.start);
        line += '|';
        line += hex64(region.end);
        line += '|';
        line += static_cast<char>((region.prot & PROT_READ) ? 'r' : '-');
        line += static_cast<char>((region.prot & PROT_WRITE) ? 'w' : '-');
        line += static_cast<char>((region.prot & PROT_EXEC) ? 'x' : '-');
        line += '|';
        line += region.path;
        items.push_back(std::move(line));
    }
    return to_array(env, items);
}

/** 符号表：每项 "address|size|bind|type|name"。 */
JNIEXPORT jobjectArray JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeListSymbols(JNIEnv* env, jclass, jlong base,
                                                       jstring path, jint limit) {
    const std::string module_path = to_string(env, path);
    const size_t max = limit > 0 ? static_cast<size_t>(limit) : 0;
    std::vector<std::string> items;
    for (const bd::SymbolInfo& symbol :
         bd::list_symbols(static_cast<uintptr_t>(base), module_path, max)) {
        std::string line = hex64(symbol.address);
        line += '|';
        line += hex64(symbol.size);
        line += '|';
        line += std::to_string(symbol.bind);
        line += '|';
        line += std::to_string(symbol.type);
        line += '|';
        line += symbol.name;
        items.push_back(std::move(line));
    }
    return to_array(env, items);
}

JNIEXPORT jlong JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeFindSymbol(JNIEnv* env, jclass, jlong base,
                                                      jstring path, jstring name) {
    const std::string module_path = to_string(env, path);
    const std::string symbol_name = to_string(env, name);
    return static_cast<jlong>(
            bd::find_symbol(static_cast<uintptr_t>(base), module_path, symbol_name));
}

JNIEXPORT jint JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeMaxHooks(JNIEnv*, jclass) {
    return bd::max_hooks();
}

JNIEXPORT jint JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeHook(JNIEnv* env, jclass, jlong target,
                                                 jstring name, jstring module) {
    return bd::hook_at(static_cast<uintptr_t>(target), to_string(env, name),
                       to_string(env, module));
}

JNIEXPORT jboolean JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeUnhook(JNIEnv*, jclass, jint id) {
    return bd::unhook(id) ? JNI_TRUE : JNI_FALSE;
}

/** 已下 hook 列表：每项 "id|target|module|name|calls"。 */
JNIEXPORT jobjectArray JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeListHooks(JNIEnv* env, jclass) {
    std::vector<std::string> items;
    for (const bd::HookInfo& hook : bd::list_hooks()) {
        std::string line = std::to_string(hook.id);
        line += '|';
        line += hex64(hook.target);
        line += '|';
        line += hook.module;
        line += '|';
        line += hook.name;
        line += '|';
        line += std::to_string(hook.calls);
        items.push_back(std::move(line));
    }
    return to_array(env, items);
}

/** 调用记录：每项 "hook|time|tid|ret|arg0,arg1,...,arg7"。 */
JNIEXPORT jobjectArray JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeTakeCalls(JNIEnv* env, jclass, jint max) {
    std::vector<std::string> items;
    const size_t limit = max > 0 ? static_cast<size_t>(max) : 64;
    for (const bd::CallRecord& call : bd::take_calls(limit)) {
        std::string line = std::to_string(call.hook);
        line += '|';
        line += std::to_string(call.time_ms);
        line += '|';
        line += std::to_string(call.tid);
        line += '|';
        line += hex64(call.ret);
        line += '|';
        for (int i = 0; i < 8; i++) {
            if (i > 0) {
                line += ',';
            }
            line += hex64(call.args[i]);
        }
        items.push_back(std::move(line));
    }
    return to_array(env, items);
}

JNIEXPORT void JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeClearCalls(JNIEnv*, jclass) {
    bd::clear_calls();
}

JNIEXPORT jlongArray JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeSearch(JNIEnv* env, jclass, jlong start,
                                                   jlong end, jint type, jbyteArray pattern,
                                                   jdouble epsilon, jint limit) {
    const std::vector<uint8_t> bytes = to_bytes(env, pattern);
    if (bytes.empty()) {
        return to_array(env, std::vector<uintptr_t>{});
    }
    return to_array(env, bd::search_range(static_cast<uintptr_t>(start),
                                          static_cast<uintptr_t>(end), type, bytes.data(),
                                          bytes.size(), epsilon,
                                          limit > 0 ? static_cast<size_t>(limit) : 256));
}

JNIEXPORT jlongArray JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeFilter(JNIEnv* env, jclass, jlongArray addresses,
                                                   jint type, jbyteArray pattern,
                                                   jdouble epsilon) {
    const std::vector<uint8_t> bytes = to_bytes(env, pattern);
    const std::vector<uintptr_t> input = to_addresses(env, addresses);
    return to_array(env, bd::filter_addresses(input, type, bytes.data(), bytes.size(), epsilon));
}

JNIEXPORT jbyteArray JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeRead(JNIEnv* env, jclass, jlong address,
                                                 jint size) {
    if (size <= 0 || size > (1 << 20)) {
        return nullptr;
    }
    std::vector<uint8_t> buffer(static_cast<size_t>(size));
    const size_t copied = bd::read_self_memory(static_cast<uintptr_t>(address), buffer.data(),
                                               buffer.size());
    if (copied == 0) {
        return nullptr;
    }
    buffer.resize(copied);
    jbyteArray result = env->NewByteArray(static_cast<jsize>(buffer.size()));
    if (result == nullptr) {
        return nullptr;
    }
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(buffer.size()),
                            reinterpret_cast<const jbyte*>(buffer.data()));
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeWrite(JNIEnv* env, jclass, jlong address,
                                                  jbyteArray data) {
    const std::vector<uint8_t> bytes = to_bytes(env, data);
    if (bytes.empty()) {
        return JNI_FALSE;
    }
    return bd::write_memory(static_cast<uintptr_t>(address), bytes.data(), bytes.size())
                   ? JNI_TRUE
                   : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeHexDump(JNIEnv* env, jclass, jlong address,
                                                    jint size) {
    const jint clamped = std::clamp<jint>(size, 0, 4096);
    if (clamped == 0) {
        return env->NewStringUTF("");
    }
    std::vector<uint8_t> buffer(static_cast<size_t>(clamped));
    const size_t copied = bd::read_self_memory(static_cast<uintptr_t>(address), buffer.data(),
                                               buffer.size());
    if (copied == 0) {
        return env->NewStringUTF("无法读取该地址");
    }
    buffer.resize(copied);
    const std::string dump = bd::hex_dump(static_cast<uintptr_t>(address), buffer.data(),
                                          buffer.size());
    return env->NewStringUTF(dump.c_str());
}

JNIEXPORT jint JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeProtection(JNIEnv*, jclass, jlong address) {
    return bd::protection_of(static_cast<uintptr_t>(address));
}

JNIEXPORT jboolean JNICALL
Java_com_boxdebug_nativebridge_NativeBridge_nativeMatches(JNIEnv* env, jclass, jlong address,
                                                    jint type, jbyteArray pattern,
                                                    jdouble epsilon) {
    const std::vector<uint8_t> bytes = to_bytes(env, pattern);
    if (bytes.empty()) {
        return JNI_FALSE;
    }
    return bd::value_matches(static_cast<uintptr_t>(address), type, bytes.data(), bytes.size(),
                             epsilon)
                   ? JNI_TRUE
                   : JNI_FALSE;
}

}  // extern "C"

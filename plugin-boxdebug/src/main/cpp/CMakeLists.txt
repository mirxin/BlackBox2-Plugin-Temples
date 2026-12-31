cmake_minimum_required(VERSION 3.22.1)
project(boxdebug_plugin)

# 插件自带一份 Dobby（与 kirito 插件相同的做法）。宿主自己的 hook 机制层只编进
# libvmpreload / libvmcore，插件拿不到，所以这里单独 add_subdirectory。
set(DOBBY_GENERATE_SHARED ON CACHE BOOL "Build Dobby as a shared library" FORCE)
set(DOBBY_DEBUG OFF CACHE BOOL "Disable Dobby debug logging" FORCE)
set(BUILD_EXAMPLE OFF CACHE BOOL "Disable Dobby examples" FORCE)
set(BUILD_TEST OFF CACHE BOOL "Disable Dobby tests" FORCE)

# src/main/cpp -> 插件模块 -> plugins -> 仓库根 是 4 层，Dobby-latest 在
# Bcore/box-native 下，所以还要再往上一层。
get_filename_component(DOBBY_SOURCE_DIR
        "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../Bcore/box-native/Dobby-latest"
        ABSOLUTE)
add_subdirectory("${DOBBY_SOURCE_DIR}" dobby_build)

# 通用 hook 跳板是手写汇编（.S 需要 ASM 语言支持，大写后缀才走预处理器）。
enable_language(ASM)

add_library(boxdebug SHARED
        jni_bridge.cpp
        memory_tool.cpp
        elf_image.cpp
        native_hook.cpp
        native_hook_asm.S)

target_compile_features(boxdebug PRIVATE cxx_std_17)

find_library(log_lib log)
target_link_libraries(boxdebug PRIVATE dobby ${log_lib})

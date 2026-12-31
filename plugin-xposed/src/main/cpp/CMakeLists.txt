cmake_minimum_required(VERSION 3.22.1)
project(xposed_plugin)

# 本插件只有一个小 native 库：关掉本进程的 ART CheckJNI（见 check_jni.c）。
# 方法 hook 不走这里 —— Xposed 的 hook 全部通过宿主的
# xin.micro.blackbox.lsplant.LSPlantHook（libvmcore.so）完成，所以不引 Dobby、
# 不引 lsplant。
add_library(xposed SHARED check_jni.c)

target_compile_definitions(xposed PRIVATE _GNU_SOURCE)

# ---------------------------------------------------------------------------
# xDL（Bcore/box-native/xDL，MIT，仓库内 vendored）
#
# 必须编进 libxposed.so 自己，不能指望从宿主 libvmcore.so 解析 xdl_*：插件是
# System.load(绝对路径) 加载的，linker 给它建的是**独立命名空间**（日志里
# `clns-10`，default_library_paths 只有插件目录），宿主的库不在里面。
# 这与 plugin-kirito 直接编入 Dobby-latest 的做法一致。
#
# 用 STATIC 而不是 SHARED：xDL 的符号不需要对外导出，静态链进来还能让 linker
# 丢掉没用到的部分。
# ---------------------------------------------------------------------------
# src/main/cpp -> 插件模块 -> plugins -> 仓库根 是 4 层，xDL 在
# Bcore/box-native 下，所以还要再往上一层（与 plugin-kirito 找 Dobby 同款路径）。
set(XDL_SOURCE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../Bcore/box-native/xDL)
file(GLOB XDL_SOURCES CONFIGURE_DEPENDS "${XDL_SOURCE_DIR}/*.c")
add_library(xdl STATIC ${XDL_SOURCES})
target_include_directories(xdl PUBLIC
        ${XDL_SOURCE_DIR}
        ${XDL_SOURCE_DIR}/include
)
# xDL 上游用 -Weverything -Werror 自测；这里只保证编译通过，不接管告警级别。
target_compile_options(xdl PRIVATE -Wall)

target_include_directories(xposed PRIVATE ${XDL_SOURCE_DIR}/include)

# xDL 的 xdl_lzma.c 在运行期从系统 liblzma.so 动态取符号（不是编译期依赖），
# 所以这里不需要链接 xz。
find_library(log_lib log)
find_library(dl_lib dl)
target_link_libraries(xposed PRIVATE xdl ${log_lib} ${dl_lib})

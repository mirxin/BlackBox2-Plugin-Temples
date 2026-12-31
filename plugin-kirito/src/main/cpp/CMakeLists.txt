cmake_minimum_required(VERSION 3.22.1)
project(kirito_plugin)

set(DOBBY_GENERATE_SHARED ON CACHE BOOL "Build Dobby as a shared library" FORCE)
set(DOBBY_DEBUG OFF CACHE BOOL "Disable Dobby debug logging" FORCE)
set(BUILD_EXAMPLE OFF CACHE BOOL "Disable Dobby examples" FORCE)
set(BUILD_TEST OFF CACHE BOOL "Disable Dobby tests" FORCE)

get_filename_component(DOBBY_SOURCE_DIR
	"${CMAKE_CURRENT_SOURCE_DIR}/../../../../../Bcore/box-native/Dobby-latest"
	ABSOLUTE)
add_subdirectory("${DOBBY_SOURCE_DIR}" dobby_build)

add_library(kirito SHARED native-lib.cpp)

find_library(log_lib log)
target_link_libraries(kirito PRIVATE dobby ${log_lib})

cmake_minimum_required(VERSION 3.22.1)
project(example_plugin)

add_library(example SHARED native-lib.cpp)

find_library(log_lib log)
target_link_libraries(example PRIVATE ${log_lib})

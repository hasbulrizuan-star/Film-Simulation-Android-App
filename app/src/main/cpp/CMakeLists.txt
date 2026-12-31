cmake_minimum_required(VERSION 3.22.1)
project(filmsim_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_FLAGS_RELEASE "${CMAKE_CXX_FLAGS_RELEASE} -O3 -ffast-math -DNDEBUG")

option(FILMSIM_ENABLE_LIBRAW "Link vendored LibRaw for RAW sensor decoding" OFF)

add_library(filmsim_native SHARED
    filmsim_engine.cpp
    pureraw_denoise.cpp
    raw_decoder.cpp
)

target_include_directories(filmsim_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

if(FILMSIM_ENABLE_LIBRAW AND EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/third_party/LibRaw/CMakeLists.txt")
    add_subdirectory(third_party/LibRaw)
    target_compile_definitions(filmsim_native PRIVATE FILMSIM_HAS_LIBRAW=1)
    target_link_libraries(filmsim_native PRIVATE raw_r)
endif()

find_library(log-lib log)
target_link_libraries(filmsim_native PRIVATE ${log-lib} android)

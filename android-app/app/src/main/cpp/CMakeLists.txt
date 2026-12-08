cmake_minimum_required(VERSION 3.22.1)
project(jarvis_node LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LIBNODE_DIR "${CMAKE_CURRENT_LIST_DIR}/../../../libnode")

add_library(libnode SHARED IMPORTED)
set_target_properties(libnode PROPERTIES
    IMPORTED_LOCATION "${LIBNODE_DIR}/bin/${ANDROID_ABI}/libnode.so"
)

add_library(jarvis_node SHARED native-lib.cpp)
target_include_directories(jarvis_node PRIVATE "${LIBNODE_DIR}/include/node")

find_library(log-lib log)
target_link_libraries(jarvis_node libnode ${log-lib})

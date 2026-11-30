cmake_minimum_required(VERSION 3.22)
project(airc_harmony)

set(MODULE_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/../../..)
set(COMPOSE_LIBS ${MODULE_ROOT}/oh_modules/@cpf-kmp-cmp/compose/libs/${OHOS_ARCH})

set(BORINGSSL_SOURCE "${MODULE_ROOT}/../.local/boringssl")
if(NOT EXISTS "${BORINGSSL_SOURCE}/CMakeLists.txt")
    message(FATAL_ERROR "Run python3 scripts/prepare-harmony-crypto.py before building the HarmonyOS HAP")
endif()
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPENSSL_NO_ASM ON CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(CMAKE_C_ARCHIVE_FINISH "${CMAKE_AR} s <TARGET>")
set(CMAKE_CXX_ARCHIVE_FINISH "${CMAKE_AR} s <TARGET>")
add_subdirectory("${BORINGSSL_SOURCE}" "${CMAKE_CURRENT_BINARY_DIR}/boringssl" EXCLUDE_FROM_ALL)

add_library(entry SHARED napi_init.cpp wireless_adb.cpp wireless_napi.cpp mirror_decoder.cpp)
target_compile_options(entry PRIVATE -fexceptions)
set_target_properties(ssl crypto PROPERTIES POSITION_INDEPENDENT_CODE ON)
target_compile_options(ssl PRIVATE -Wno-unused-command-line-argument)
target_compile_options(crypto PRIVATE -Wno-unused-command-line-argument)
target_compile_options(fipsmodule PRIVATE -Wno-unused-command-line-argument)
set_target_properties(entry PROPERTIES CXX_VISIBILITY_PRESET hidden)
target_link_options(entry PRIVATE "-Wl,--exclude-libs,ALL")
target_link_options(entry PRIVATE "-Wl,--no-as-needed")
target_link_libraries(entry PRIVATE
    ssl
    crypto
    libace_napi.z.so
    librawfile.z.so
    libnative_media_core.so
    libnative_media_vdec.so
    libnative_window.so
    ${MODULE_ROOT}/libs/${OHOS_ARCH}/libairc.so
    ${COMPOSE_LIBS}/libskikobridge.so
    ${COMPOSE_LIBS}/libc++_shared.so
)

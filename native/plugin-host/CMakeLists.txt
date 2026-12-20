cmake_minimum_required(VERSION 3.22)

# plugin-host: an x86-64 Linux (glibc) program that loads Bambu's official,
# unmodified network plugin and speaks length-prefixed JSON on stdin/stdout.
# On the phone it runs under an x86-64 emulator.

project(plugin_host LANGUAGES C CXX)

if(NOT CMAKE_SYSTEM_NAME STREQUAL "Linux" OR NOT CMAKE_SYSTEM_PROCESSOR MATCHES "^(x86_64|AMD64|amd64)$")
  message(FATAL_ERROR "plugin-host is built for x86-64 Linux only (got ${CMAKE_SYSTEM_NAME}/${CMAKE_SYSTEM_PROCESSOR})")
endif()

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(PLUGIN_HOST_WARNINGS -Wall -Wextra -Werror)

add_executable(plugin-host src/main.cpp src/json.cpp src/frames.cpp)
target_compile_definitions(plugin-host PRIVATE _GLIBCXX_USE_CXX11_ABI=1)
target_compile_options(plugin-host PRIVATE ${PLUGIN_HOST_WARNINGS})
target_link_libraries(plugin-host PRIVATE ${CMAKE_DL_LIBS} pthread)
# Export orca_host_resolve() so libnss_orcahost.so.2 can find it.
set_target_properties(plugin-host PROPERTIES ENABLE_EXPORTS ON)

# glibc NSS module for the guest sysroot: "hosts: files orcahost".
add_library(nss_orcahost SHARED src/nss_orcahost.c)
set_target_properties(nss_orcahost PROPERTIES PREFIX "lib" SUFFIX ".so.2" C_STANDARD 11)
target_compile_options(nss_orcahost PRIVATE ${PLUGIN_HOST_WARNINGS})
target_link_libraries(nss_orcahost PRIVATE ${CMAKE_DL_LIBS})

# Test-only stand-in for libbambu_networking.so. Never shipped.
add_library(fake_bambu_networking SHARED tests/fake_plugin.cpp)
target_compile_definitions(fake_bambu_networking PRIVATE _GLIBCXX_USE_CXX11_ABI=1)
target_compile_options(fake_bambu_networking PRIVATE ${PLUGIN_HOST_WARNINGS})
target_link_libraries(fake_bambu_networking PRIVATE ${CMAKE_DL_LIBS} pthread)

# A stand-in for Bambu's camera library (libBambuSource.so) in the selftest.
add_library(fake_bambu_source SHARED tests/fake_bambu_source.cpp)
target_compile_options(fake_bambu_source PRIVATE ${PLUGIN_HOST_WARNINGS})

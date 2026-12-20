cmake_minimum_required(VERSION 3.22)

project(orca_mobile_native LANGUAGES C)

add_library(orca_mobile_gateway STATIC
    src/orca_mobile_gateway_stub.c
)
target_include_directories(orca_mobile_gateway PUBLIC include)
target_compile_features(orca_mobile_gateway PUBLIC c_std_11)
target_compile_options(orca_mobile_gateway PRIVATE -Wall -Wextra -Werror)

add_executable(orca_mobile_gateway_header_smoke tests/header_smoke.c)
target_link_libraries(orca_mobile_gateway_header_smoke PRIVATE orca_mobile_gateway)
target_include_directories(orca_mobile_gateway_header_smoke PRIVATE include)
target_compile_features(orca_mobile_gateway_header_smoke PRIVATE c_std_11)
target_compile_options(orca_mobile_gateway_header_smoke PRIVATE -Wall -Wextra -Werror)

enable_testing()
add_test(NAME orca_mobile_gateway_header_smoke COMMAND orca_mobile_gateway_header_smoke)

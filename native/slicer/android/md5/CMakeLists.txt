# Stands in for OpenSSL::Crypto in the Android engine (MD5 only; see include/openssl/md5.h).
add_library(orcahandy_md5 STATIC md5.c)
target_include_directories(orcahandy_md5 PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/include)
set_target_properties(orcahandy_md5 PROPERTIES POSITION_INDEPENDENT_CODE ON)
add_library(OpenSSL::Crypto ALIAS orcahandy_md5)
add_library(OpenSSL::SSL ALIAS orcahandy_md5)

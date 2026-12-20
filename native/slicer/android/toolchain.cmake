# The Android arm64 toolchain for the native slicing engine ("The native engine"):
# every dependency and the engine itself are built with it, so all the static libraries agree on the
# ABI, the API level and the C++ runtime. Follows OrcaMicro's android-arm64.toolchain.cmake (AGPL-3.0).
#
# Environment: ANDROID_NDK_ROOT (required), OH_PREFIX (the dependencies' install prefix, optional).
if(NOT DEFINED ENV{ANDROID_NDK_ROOT})
    message(FATAL_ERROR "Set ANDROID_NDK_ROOT to the Android NDK")
endif()

set(ANDROID_ABI "arm64-v8a" CACHE STRING "" FORCE)
# OrcaHandy's minSdk.
set(ANDROID_PLATFORM "android-28" CACHE STRING "" FORCE)
set(ANDROID_STL "c++_static" CACHE STRING "" FORCE)
# Android 15+ phones may use 16 KB pages.
set(ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES ON CACHE BOOL "" FORCE)

include("$ENV{ANDROID_NDK_ROOT}/build/cmake/android.toolchain.cmake")

# OrcaSlicer's autotools recipes read this for --host.
set(TOOLCHAIN_PREFIX "aarch64-linux-android")

# The dependencies OrcaSlicer pins (OCCT, oneTBB 2021.5, CGAL) use library features the NDK's libc++
# dropped with C++17, and trip a few of newer clang's errors.
string(APPEND CMAKE_CXX_FLAGS
    " -D_LIBCPP_ENABLE_CXX17_REMOVED_FEATURES"
    " -D_LIBCPP_ENABLE_CXX17_REMOVED_UNARY_BINARY_FUNCTION"
    " -D_LIBCPP_ENABLE_CXX17_REMOVED_AUTO_PTR"
    " -D_LIBCPP_ENABLE_CXX17_REMOVED_RANDOM_SHUFFLE"
    " -D_LIBCPP_ENABLE_CXX17_REMOVED_BINDERS"
    " -Wno-register"
    " -Wno-error=enum-constexpr-conversion"
    " -Wno-deprecated-declarations")

# The NDK limits find_* to its sysroot; the dependency prefix is added as another root, so what is
# installed there is found and the build machine's own libraries never are.
if(DEFINED ENV{OH_PREFIX})
    list(APPEND CMAKE_FIND_ROOT_PATH "$ENV{OH_PREFIX}")
endif()

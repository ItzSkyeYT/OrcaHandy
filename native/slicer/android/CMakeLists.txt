# SPDX-License-Identifier: AGPL-3.0-or-later
# OrcaHandy's native Android engine: the same driver as the x86-64 stepping stone
# (../orcahandy_slicer.cpp), built for arm64 against libslic3r. Added to OrcaSlicer's build tree by
# orcaslicer-2.5.3-android-engine.patch when ORCAHANDY_ENGINE is on; build_engine.sh runs it.
#
# A program, not a JNI library: the app starts it as a child process exactly as before (a crash in
# the engine can't take the app down, and Stop just ends the process). Shipped as
# jniLibs/arm64-v8a/liborcahandy_slicer.so so Android extracts it to nativeLibraryDir.

add_executable(orcahandy_slicer ../orcahandy_slicer.cpp ../nanosvg.cpp)
target_include_directories(orcahandy_slicer PRIVATE ${CMAKE_SOURCE_DIR}/src ${CMAKE_SOURCE_DIR}/deps_src)
target_link_libraries(orcahandy_slicer PRIVATE libslic3r cereal::cereal boost_libs orcahandy_md5)
target_link_options(orcahandy_slicer PRIVATE
    "LINKER:--gc-sections"
    # Android 15+ phones may use 16 KB pages.
    "LINKER:-z,max-page-size=16384")
set_target_properties(orcahandy_slicer PROPERTIES OUTPUT_NAME orcahandy-slicer)

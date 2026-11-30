cmake_minimum_required(VERSION 3.22)
project(mioterminal C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
add_compile_options(-Wall -Wextra -Wno-unused-parameter -fvisibility=hidden)

# 16 KB page alignment (NDK r28+ already defaults to it; stated explicitly so it never regresses).
set(MIO_LINK_OPTIONS -Wl,-z,max-page-size=16384 -Wl,--gc-sections)

# JNI bridge for pseudo-terminals.
add_library(pty SHARED pty.c)
target_link_options(pty PRIVATE ${MIO_LINK_OPTIONS})

# adb launcher. An executable, named lib*.so so that the APK installer extracts it to
# nativeLibraryDir, the only place a targetSdk >= 29 app may execve() its own files from.
add_executable(libadbexec.so adbexec.c)
target_link_options(libadbexec.so PRIVATE ${MIO_LINK_OPTIONS})
set_target_properties(libadbexec.so PROPERTIES RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")

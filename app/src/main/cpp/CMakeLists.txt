cmake_minimum_required(VERSION 3.22.1)
project("walight_jni" C)

add_library(walight_jni SHARED walight_jni.c)

target_link_options(walight_jni PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(walight_jni PRIVATE log dl)

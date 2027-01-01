cmake_minimum_required(VERSION 3.22.1)
project(mili_tts_jni LANGUAGES CXX)

add_library(mili_tts_standalone SHARED IMPORTED)
set_target_properties(mili_tts_standalone PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libmili_tts_standalone.so"
    IMPORTED_SONAME "libmili_tts_standalone.so"
)

add_library(mili_tts_jni SHARED mili_tts_jni.cpp)
target_include_directories(mili_tts_jni PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}/../../../../runtime/include"
)
target_compile_features(mili_tts_jni PRIVATE cxx_std_17)
target_link_libraries(mili_tts_jni PRIVATE mili_tts_standalone log)

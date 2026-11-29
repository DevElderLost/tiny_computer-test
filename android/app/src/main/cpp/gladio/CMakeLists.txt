# Gladio (dari Winlator): renderer OpenGL di proses aplikasi. libGL guest (libGL.so.1 Gladio, glibc) mengirim perintah GL
# lewat ring buffer ashmem; renderer ini menjalankannya lewat OpenGL ES dan hasilnya dikirim ke window X++ lewat AHardwareBuffer.
# Helper libwinlator yang dipakai hanya ring buffer, array, dan ashmem: memakai salinan di ../vortek/winlator.
cmake_minimum_required(VERSION 3.22.1)

file(GLOB GLADIO_SOURCES CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/src/*.c)
add_library(gladiorenderer SHARED
    ${GLADIO_SOURCES}
    ../vortek/winlator/src/ring_buffer.c
    ../vortek/winlator/src/arrays.c
    ../vortek/winlator/src/sysvshared_memory.c)
target_compile_options(gladiorenderer PRIVATE -O2 -Wno-unused-function -Wimplicit-function-declaration)
# Ketat hanya untuk sumber Gladio sendiri. arrays.c/ring_buffer.c/sysvshared_memory.c (salinan libwinlator, juga dipakai Vortek)
# punya peringatan "discards qualifiers" yang di Winlator tidak dijadikan error karena dikompilasi sebagai libwinlator terpisah.
set_source_files_properties(${GLADIO_SOURCES} PROPERTIES COMPILE_OPTIONS -Werror=incompatible-pointer-types)
target_compile_definitions(gladiorenderer PRIVATE GL_SERVER)
# libGL guest memakai layout ring buffer lama (header 16 byte): ring_buffer.c yang sama dengan Vortek, mode legacy.
option(GLADIO_LEGACY_RING "libGL Gladio guest memakai layout ring lama" ON)
if(GLADIO_LEGACY_RING)
    target_compile_definitions(gladiorenderer PRIVATE VORTEK_LEGACY_ICD)
endif()
target_include_directories(gladiorenderer PRIVATE include ../vortek/winlator/include)
target_link_libraries(gladiorenderer log android EGL GLESv2 GLESv3)

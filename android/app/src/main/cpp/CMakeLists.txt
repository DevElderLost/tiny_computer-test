cmake_minimum_required(VERSION 3.22.1)
project("tiny_native" C CXX)

# Wayland compositor + Vulkan present (dari DroidDeck) memakai C biasa; tanpa -Werror.
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O2 -Wno-unused-function -Wimplicit-function-declaration")

# Setiap library dihubungkan dengan segmen LOAD 16 KB (kernel Android 15+ dengan page 16 KB).
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
set(CMAKE_EXE_LINKER_FLAGS "${CMAKE_EXE_LINKER_FLAGS} -Wl,-z,max-page-size=16384")

# --- bawaan Tiny Computer: soket audio mikrofon ---
add_library(native-socket SHARED native-socket.cpp)
find_library(log-lib log)
target_link_libraries(native-socket ${log-lib})

# --- audio native langsung ke Android (tanpa PulseAudio): soket unix dari plugin ALSA di guest -> AAudio ---
add_library(tinyaudio SHARED tinyaudio/tinyaudio_core.c tinyaudio/tinyaudio_jni.cpp tinyaudio/tinyaudio_mic.cpp)
target_include_directories(tinyaudio PRIVATE tinyaudio)
target_link_libraries(tinyaudio aaudio ${log-lib})

# --- dari DroidDeck ---
# Loader driver Turnip (dipakai compositor untuk dmabuf import).
add_subdirectory(adrenotools)

# Compositor Wayland dalam proses (libdroiddeckwayland.so). Mesin frame generation
# (LSFG/Win-FG) tidak disertakan: CMake waylandcomp otomatis memakai stub.
add_subdirectory(waylandcomp)

# Pagar memori (store fence) untuk ring input palsu (FakeInputWriter).
add_library(sdnative SHARED sdnative/sdnative.c)
target_link_libraries(sdnative log)

# --- X++ native X server (dari Winlator Ludashi): pilihan Display server di Pengaturan Desktop ---
add_subdirectory(xpp)

# --- Vortek (dari Winlator): renderer Vulkan guest -> Android, tampil lewat window X++ ---
add_subdirectory(vortek)

# --- Gladio (dari Winlator): renderer OpenGL guest -> GLES di proses aplikasi ---
add_subdirectory(gladio)

# --- Lapisan Vulkan VK_LAYER_TINY_features (extra/vkfeatures) untuk Wine bionic ---
# DXVK 2.4.1+ meminta TransformFeedback.geometryStreams (dan multiViewport) tanpa menanyakan dukungan; Turnip Adreno 6xx
# menjawab VK_ERROR_FEATURE_NOT_PRESENT (-8). Lapisan membuang bit yang tidak dimiliki driver sebelum vkCreateDevice.
# Sumber yang sama dengan build glibc di kontainer (CI); vk_layer.h Vulkan-Headers v1.3.302 diletakkan di extra/vkfeatures/android-include.
set(TINY_VKF_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../extra/vkfeatures)
add_library(VkLayer_tiny_features SHARED ${TINY_VKF_DIR}/vkfeatures.c)
target_include_directories(VkLayer_tiny_features PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/vortek/include
    ${CMAKE_CURRENT_SOURCE_DIR}/vortek/include/vulkan
    ${TINY_VKF_DIR}/android-include)
target_compile_options(VkLayer_tiny_features PRIVATE -fvisibility=hidden)

# --- libfakeinput bionic (extra/fakeinput) untuk Wine bionic/Proton, LD_PRELOAD oleh bionic_launch.sh ---
# Sumber yang sama dengan build glibc di kontainer (CI), tetapi dibangun NDK dan memuat pengalihan opendir/inotify
# /dev/input + /dev (FAKE_BIONIC_DEVDIR=1) seperti Winlator. Dipreload ke proses Wine, jadi runtime C++ harus statis
# (ANDROID_STL=c++_shared berlaku global; libc++_shared.so tidak ada di LD_LIBRARY_PATH Wine).
set(TINY_FAKEINPUT_SRC ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../extra/fakeinput/fakeinput_steam.cpp)
add_library(fakeinput_bionic SHARED ${TINY_FAKEINPUT_SRC})
set_target_properties(fakeinput_bionic PROPERTIES CXX_STANDARD 17 CXX_STANDARD_REQUIRED ON)
target_compile_options(fakeinput_bionic PRIVATE -O2 -fvisibility=hidden -Wno-attributes -Wno-nonnull-compare)
target_link_options(fakeinput_bionic PRIVATE -static-libstdc++ -Wl,--exclude-libs,ALL)
target_link_libraries(fakeinput_bionic dl log)

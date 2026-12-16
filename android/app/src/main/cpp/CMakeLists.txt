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

# --- libtinydevdir (extra/fakeinput/devdir_redirect.c): pengalihan opendir("/dev/input") + /dev untuk Wine bionic ---
# Di-preload bionic_launch.sh SETELAH libfakeinput paket core. C murni tanpa libc++ (ikut ke semua proses Wine).
add_library(tinydevdir SHARED ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../extra/fakeinput/devdir_redirect.c)
target_compile_options(tinydevdir PRIVATE -O2 -fvisibility=hidden)
target_link_options(tinydevdir PRIVATE -Wl,--exclude-libs,ALL)
target_link_libraries(tinydevdir dl)

# --- libtinysysfs: sysfs palsu evdev, hanya di-preload pada backend pad evdev ---
add_library(tinysysfs SHARED ${CMAKE_CURRENT_SOURCE_DIR}/../../../../../extra/fakeinput/sysfs_redirect.c)
target_compile_options(tinysysfs PRIVATE -O2 -fvisibility=hidden)
target_link_libraries(tinysysfs dl)

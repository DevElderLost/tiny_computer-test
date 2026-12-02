#include <jni.h>
#include <dlfcn.h>
#include <stdlib.h>
#include <libgen.h>
#include <sys/stat.h>

#include "vk_context.h"
#include "vortek_serializer.h"
#include "request_handler.h"
#include "vulkan_helper.h"
#include "jni_utils.h"
#include "vortek_log.h"

#include "adrenotools/driver.h"

VulkanWrapper vulkanWrapper = {0};
bool vortekSerializerCastVkObject = true;

static void* openVulkanLibrary(JNIEnv* env, jstring nativeLibraryDir, jstring libvulkanPath) {
    void* libvulkan;
    if (libvulkanPath) {
        const char* nativeLibraryDirC = (*env)->GetStringUTFChars(env, nativeLibraryDir, NULL);
        const char* libvulkanPathC = (*env)->GetStringUTFChars(env, libvulkanPath, NULL);
        const char* libvulkanName = basename(libvulkanPathC);

        char libvulkanDir[PATH_MAX] = {0};
        strcpy(libvulkanDir, dirname(libvulkanPathC));
        strcat(libvulkanDir, "/");

        char* tmpDir;
        asprintf(&tmpDir, "%s%s", libvulkanDir, "tmp");
        mkdir(tmpDir, S_IRWXU | S_IRWXG);

        libvulkan = adrenotools_open_libvulkan(RTLD_NOW | RTLD_LOCAL, ADRENOTOOLS_DRIVER_CUSTOM, tmpDir, nativeLibraryDirC, libvulkanDir, libvulkanName, NULL, NULL);

        (*env)->ReleaseStringUTFChars(env, nativeLibraryDir, nativeLibraryDirC);
        (*env)->ReleaseStringUTFChars(env, libvulkanPath, libvulkanPathC);
    }
    else libvulkan = dlopen(LIBVULKAN_PATH, RTLD_NOW | RTLD_LOCAL);

    if (!libvulkan) vortekLog("gagal membuka libvulkan host: %s", dlerror());
    else vortekLog("libvulkan host terbuka (%s)", libvulkanPath ? "adrenotools" : LIBVULKAN_PATH);
    return libvulkan;
}

/* Daftar ekstensi device driver host yang dipilih (adrenotools bila libvulkanPath ada, selain itu libvulkan sistem),
   untuk pilihan Exposed Extensions; padanan GPUHelper.vkGetDeviceExtensions Winlator. */
JNIEXPORT jobjectArray JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_vkGetDeviceExtensions(JNIEnv *env, jclass clazz,
                                                                             jstring nativeLibraryDir,
                                                                             jstring libvulkanPath) {
    VkInstanceCreateInfo createInfo = {0};
    createInfo.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    VkExtensionProperties* properties = NULL;
    jobjectArray stringArray = NULL;
    VkInstance instance = VK_NULL_HANDLE;
    PFN_vkDestroyInstance destroyInstance = NULL;

    void* libvulkan = openVulkanLibrary(env, nativeLibraryDir, libvulkanPath);
    if (!libvulkan) goto done;

    PFN_vkCreateInstance createInstance = (PFN_vkCreateInstance)dlsym(libvulkan, "vkCreateInstance");
    destroyInstance = (PFN_vkDestroyInstance)dlsym(libvulkan, "vkDestroyInstance");
    PFN_vkEnumeratePhysicalDevices enumDevices = (PFN_vkEnumeratePhysicalDevices)dlsym(libvulkan, "vkEnumeratePhysicalDevices");
    PFN_vkEnumerateDeviceExtensionProperties enumExtensions = (PFN_vkEnumerateDeviceExtensionProperties)dlsym(libvulkan, "vkEnumerateDeviceExtensionProperties");
    if (!createInstance || !destroyInstance || !enumDevices || !enumExtensions) goto done;

    if (createInstance(&createInfo, NULL, &instance) != VK_SUCCESS) { instance = VK_NULL_HANDLE; goto done; }

    uint32_t deviceCount = 1;
    VkPhysicalDevice physicalDevice;
    VkResult result = enumDevices(instance, &deviceCount, &physicalDevice);
    if ((result != VK_SUCCESS && result != VK_INCOMPLETE) || deviceCount == 0) goto done;

    uint32_t propertyCount = 0;
    if (enumExtensions(physicalDevice, NULL, &propertyCount, NULL) != VK_SUCCESS || propertyCount == 0) goto done;

    properties = calloc(propertyCount, sizeof(VkExtensionProperties));
    if (!properties || enumExtensions(physicalDevice, NULL, &propertyCount, properties) != VK_SUCCESS) goto done;

    stringArray = (*env)->NewObjectArray(env, propertyCount, (*env)->FindClass(env, "java/lang/String"), 0);
    for (uint32_t i = 0; i < propertyCount; i++) {
        jstring string = (*env)->NewStringUTF(env, properties[i].extensionName);
        (*env)->SetObjectArrayElement(env, stringArray, i, string);
        (*env)->DeleteLocalRef(env, string);
    }

done:
    if (instance && destroyInstance) destroyInstance(instance, NULL);
    if (properties) free(properties);
    if (!stringArray) stringArray = (*env)->NewObjectArray(env, 0, (*env)->FindClass(env, "java/lang/String"), 0);
    if (libvulkan) dlclose(libvulkan);
    return stringArray;
}

JNIEXPORT void JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_setSpoofMultiViewport(JNIEnv *env, jclass clazz, jboolean enabled) {
    vortekSpoofMultiViewport = enabled == JNI_TRUE;
    vortekLog("multiViewport spoof: %s", vortekSpoofMultiViewport ? "aktif" : "mati (fitur dilaporkan apa adanya)");
}

JNIEXPORT jlong JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_createVkContext(JNIEnv *env,
                                                                                  jobject obj,
                                                                                  jint clientFd,
                                                                                  jobject options) {
    VkContext* context = createVkContext(env, obj, clientFd, options);
    return context ? (jlong)context : 0;
}

JNIEXPORT void JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_destroyVkContext(JNIEnv *env,
                                                                                   jobject obj,
                                                                                   jlong contextPtr) {
    destroyVkContext(env, (VkContext*)contextPtr);
}

JNIEXPORT void JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_initVulkanWrapper(JNIEnv *env,
                                                                                    jobject obj,
                                                                                    jstring nativeLibraryDir,
                                                                                    jstring libvulkanPath) {
    void* libvulkan = openVulkanLibrary(env, nativeLibraryDir, libvulkanPath);
    initVulkanWrapper(&vulkanWrapper, libvulkan);
    vortekLog("wrapper Vulkan siap: vkCreateInstance=%p", (void*)vulkanWrapper.vkCreateInstance);
}

JNIEXPORT jboolean JNICALL
Java_com_example_tiny_1computer_vortek_VortekRenderer_handleExtraDataRequest(JNIEnv *env,
                                                                                         jobject obj,
                                                                                         jlong contextPtr,
                                                                                         int requestId,
                                                                                         int requestLength) {
    return handleExtraDataRequest((VkContext*)contextPtr, requestId, requestLength);
}
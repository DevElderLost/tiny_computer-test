/*
 * VK_LAYER_TINY_features: lapisan Vulkan untuk guest (aarch64 glibc) yang melaporkan fitur device tertentu sebagai
 * tersedia walau driver aslinya tidak mengakuinya. Dipasang hanya saat Turnip Linux di kontainer dipakai (bukan Vortek).
 *
 * Latar belakang: Turnip Adreno 610 melaporkan multiViewport = false. DXVK menolak membuat device D3D11 tanpa fitur itu
 * ("Maximum supported feature level: 0", D3D_FEATURE_LEVEL_11_0 not supported), sehingga jendela game hitam. Vortek
 * (renderer Winlator) lolos karena memaksa fitur itu menjadi true di vulkan_helper.c (checkDeviceFeatures) dan membuangnya
 * lagi saat vkCreateDevice (disableUnsupportedDeviceFeatures). Lapisan ini menirukan dua langkah yang sama:
 *
 *  - vkGetPhysicalDeviceFeatures / vkGetPhysicalDeviceFeatures2(KHR): fitur yang dipilih dilaporkan VK_TRUE.
 *  - vkCreateDevice: fitur inti yang diminta aplikasi tetapi TIDAK didukung driver asli dimatikan sebelum diteruskan,
 *    supaya driver tidak menjawab VK_ERROR_FEATURE_NOT_PRESENT (sama dengan disableUnsupportedDeviceFeatures milik
 *    Vortek). Fitur yang memang didukung driver tidak disentuh.
 *
 * Risiko: aplikasi yang benar-benar memakai banyak viewport sekaligus (viewport array / shaderOutputViewportIndex)
 * bisa salah gambar. Game D3D11 biasa memakai satu viewport, jadi umumnya aman.
 *
 * Env TINY_VK_SPOOF_FEATURES:
 *   (kosong/tidak ada)  hanya multiViewport (satu-satunya fitur yang terbukti false di Adreno 610)
 *   none / 0            lapisan meneruskan semuanya apa adanya
 *   all                 semua fitur yang dipaksa Vortek (lihat k_feats di bawah)
 *   a,b,c               daftar nama VkPhysicalDeviceFeatures dipisah koma, mis. multiViewport,logicOp
 *
 * Env TINY_VK_FEATURES_DEBUG=1: catat ke stderr fitur inti yang dibuang, daftar ekstensi device yang diminta, tipe struktur
 * di rantai pNext, dan hasil vkCreateDevice (untuk mencari penyebab VK_ERROR_FEATURE_NOT_PRESENT).
 *
 * Dibangun oleh extra/vkfeatures/build.sh; Launcher mengaktifkannya lewat VK_INSTANCE_LAYERS + VK_LAYER_PATH.
 */
#define _GNU_SOURCE
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <vulkan/vulkan.h>
#include <vulkan/vk_layer.h>

#define TINY_EXPORT __attribute__((visibility("default")))

/* ---- daftar fitur yang boleh dilaporkan palsu (sama dengan checkDeviceFeatures milik Vortek) ---- */
struct feat { const char *name; size_t off; };
#define F(n) { #n, offsetof(VkPhysicalDeviceFeatures, n) }
static const struct feat k_feats[] = {
    F(multiViewport), F(textureCompressionBC), F(depthClamp), F(depthBiasClamp), F(fillModeNonSolid),
    F(sampleRateShading), F(samplerAnisotropy), F(shaderClipDistance), F(shaderCullDistance),
    F(occlusionQueryPrecise), F(independentBlend), F(fullDrawIndexUint32), F(logicOp),
    F(shaderImageGatherExtended), F(variableMultisampleRate), F(dualSrcBlend), F(imageCubeArray),
    F(drawIndirectFirstInstance), F(fragmentStoresAndAtomics), F(multiDrawIndirect), F(tessellationShader),
};
#define NFEAT (sizeof(k_feats) / sizeof(k_feats[0]))
static unsigned char g_on[NFEAT];       /* 1 = fitur ini dilaporkan palsu */
static int g_any;
static int g_debug;                     /* TINY_VK_FEATURES_DEBUG=1 */

static void read_env(void) {
    memset(g_on, 0, sizeof(g_on));
    g_any = 0;
    const char *dbg = getenv("TINY_VK_FEATURES_DEBUG");
    g_debug = dbg && *dbg && *dbg != '0';
    const char *e = getenv("TINY_VK_SPOOF_FEATURES");
    if (!e || !*e) e = "multiViewport";
    if (!strcmp(e, "none") || !strcmp(e, "0")) return;
    if (!strcmp(e, "all")) {
        for (size_t i = 0; i < NFEAT; i++) g_on[i] = 1;
        g_any = 1;
        return;
    }
    char *copy = strdup(e);
    if (!copy) return;
    for (char *save = NULL, *tok = strtok_r(copy, ", ", &save); tok; tok = strtok_r(NULL, ", ", &save))
        for (size_t i = 0; i < NFEAT; i++)
            if (!strcmp(tok, k_feats[i].name)) { g_on[i] = 1; g_any = 1; }
    free(copy);
}

static VkBool32 *slot(VkPhysicalDeviceFeatures *f, size_t i) { return (VkBool32 *)((char *)f + k_feats[i].off); }

static void spoof_features(VkPhysicalDeviceFeatures *f) {
    if (!f) return;
    for (size_t i = 0; i < NFEAT; i++) if (g_on[i]) *slot(f, i) = VK_TRUE;
}

/* nama semua fitur inti Vulkan 1.0, urutan sama dengan VkPhysicalDeviceFeatures (untuk log debug) */
static const char *const k_all_names[] = {
    "robustBufferAccess", "fullDrawIndexUint32", "imageCubeArray", "independentBlend", "geometryShader",
    "tessellationShader", "sampleRateShading", "dualSrcBlend", "logicOp", "multiDrawIndirect",
    "drawIndirectFirstInstance", "depthClamp", "depthBiasClamp", "fillModeNonSolid", "depthBounds", "wideLines",
    "largePoints", "alphaToOne", "multiViewport", "samplerAnisotropy", "textureCompressionETC2",
    "textureCompressionASTC_LDR", "textureCompressionBC", "occlusionQueryPrecise", "pipelineStatisticsQuery",
    "vertexPipelineStoresAndAtomics", "fragmentStoresAndAtomics", "shaderTessellationAndGeometryPointSize",
    "shaderImageGatherExtended", "shaderStorageImageExtendedFormats", "shaderStorageImageMultisample",
    "shaderStorageImageReadWithoutFormat", "shaderStorageImageWriteWithoutFormat",
    "shaderUniformBufferArrayDynamicIndexing", "shaderSampledImageArrayDynamicIndexing",
    "shaderStorageBufferArrayDynamicIndexing", "shaderStorageImageArrayDynamicIndexing", "shaderClipDistance",
    "shaderCullDistance", "shaderFloat64", "shaderInt64", "shaderInt16", "shaderResourceResidency",
    "shaderResourceMinLod", "sparseBinding", "sparseResidencyBuffer", "sparseResidencyImage2D",
    "sparseResidencyImage3D", "sparseResidency2Samples", "sparseResidency4Samples", "sparseResidency8Samples",
    "sparseResidency16Samples", "sparseResidencyAliased", "variableMultisampleRate", "inheritedQueries",
};
#define NALL (sizeof(VkPhysicalDeviceFeatures) / sizeof(VkBool32))
_Static_assert(sizeof(k_all_names) / sizeof(k_all_names[0]) == NALL, "k_all_names harus sama dengan jumlah fitur inti");

/* matikan fitur inti yang diminta aplikasi tetapi tidak dimiliki driver asli [real] (semua, bukan hanya yang dipalsukan) */
static void strip_unsupported(VkPhysicalDeviceFeatures *want, const VkPhysicalDeviceFeatures *real) {
    VkBool32 *w = (VkBool32 *)want;
    const VkBool32 *r = (const VkBool32 *)real;
    for (size_t i = 0; i < NALL; i++) {
        if (!w[i] || r[i]) continue;
        w[i] = VK_FALSE;
        if (g_debug) fprintf(stderr, "[tiny_features] fitur dibuang (driver tidak punya): %s\n", k_all_names[i]);
    }
}

static void debug_create(const VkDeviceCreateInfo *ci) {
    fprintf(stderr, "[tiny_features] vkCreateDevice: %u ekstensi diminta:", ci->enabledExtensionCount);
    for (uint32_t i = 0; i < ci->enabledExtensionCount; i++) fprintf(stderr, " %s", ci->ppEnabledExtensionNames[i]);
    fprintf(stderr, "\n[tiny_features] rantai pNext (sType):");
    for (const VkBaseInStructure *p = (const VkBaseInStructure *)ci->pNext; p; p = p->pNext) fprintf(stderr, " %d", (int)p->sType);
    fprintf(stderr, "\n");
}

/* ---- dispatch per instance / device, dicari lewat kunci dispatch (kata pertama handle) ---- */
struct inst {
    void *key;
    VkInstance handle;
    PFN_vkGetInstanceProcAddr gipa;
    PFN_vkDestroyInstance destroy;
    PFN_vkGetPhysicalDeviceFeatures gpdf;
    PFN_vkGetPhysicalDeviceFeatures2 gpdf2;
    struct inst *next;
};
struct dev {
    void *key;
    PFN_vkGetDeviceProcAddr gdpa;
    PFN_vkDestroyDevice destroy;
    struct dev *next;
};

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static struct inst *g_insts;
static struct dev *g_devs;

static void *key_of(const void *handle) { return *(void *const *)handle; }

static struct inst *inst_find(void *key) {
    pthread_mutex_lock(&g_lock);
    struct inst *i = g_insts;
    while (i && i->key != key) i = i->next;
    pthread_mutex_unlock(&g_lock);
    return i;
}
static struct dev *dev_find(void *key) {
    pthread_mutex_lock(&g_lock);
    struct dev *d = g_devs;
    while (d && d->key != key) d = d->next;
    pthread_mutex_unlock(&g_lock);
    return d;
}

/* ---- fitur dilaporkan palsu ---- */
static VKAPI_ATTR void VKAPI_CALL tiny_GetPhysicalDeviceFeatures(VkPhysicalDevice pd, VkPhysicalDeviceFeatures *f) {
    struct inst *i = inst_find(key_of(pd));
    if (!i || !i->gpdf) return;
    i->gpdf(pd, f);
    spoof_features(f);
}

static VKAPI_ATTR void VKAPI_CALL tiny_GetPhysicalDeviceFeatures2(VkPhysicalDevice pd, VkPhysicalDeviceFeatures2 *f2) {
    struct inst *i = inst_find(key_of(pd));
    if (!i || !i->gpdf2) return;
    i->gpdf2(pd, f2);
    spoof_features(&f2->features);
}

/* ---- siklus hidup instance/device ---- */
static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL tiny_GetDeviceProcAddr(VkDevice device, const char *name);
static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL tiny_GetInstanceProcAddr(VkInstance instance, const char *name);

static VKAPI_ATTR VkResult VKAPI_CALL tiny_CreateInstance(const VkInstanceCreateInfo *ci, const VkAllocationCallbacks *cb,
                                                          VkInstance *out) {
    VkLayerInstanceCreateInfo *chain = (VkLayerInstanceCreateInfo *)ci->pNext;
    while (chain && !(chain->sType == VK_STRUCTURE_TYPE_LOADER_INSTANCE_CREATE_INFO && chain->function == VK_LAYER_LINK_INFO))
        chain = (VkLayerInstanceCreateInfo *)chain->pNext;
    if (!chain) return VK_ERROR_INITIALIZATION_FAILED;
    PFN_vkGetInstanceProcAddr next_gipa = chain->u.pLayerInfo->pfnNextGetInstanceProcAddr;
    chain->u.pLayerInfo = chain->u.pLayerInfo->pNext;       /* lapisan berikutnya melihat rantai tanpa kita */

    PFN_vkCreateInstance next_create = (PFN_vkCreateInstance)next_gipa(VK_NULL_HANDLE, "vkCreateInstance");
    if (!next_create) return VK_ERROR_INITIALIZATION_FAILED;
    VkResult r = next_create(ci, cb, out);
    if (r != VK_SUCCESS) return r;

    struct inst *i = calloc(1, sizeof(*i));
    if (!i) return r;                                       /* tanpa dispatch: lapisan diam, instance tetap jalan */
    i->key = key_of(*out);
    i->handle = *out;
    i->gipa = next_gipa;
    i->destroy = (PFN_vkDestroyInstance)next_gipa(*out, "vkDestroyInstance");
    i->gpdf = (PFN_vkGetPhysicalDeviceFeatures)next_gipa(*out, "vkGetPhysicalDeviceFeatures");
    i->gpdf2 = (PFN_vkGetPhysicalDeviceFeatures2)next_gipa(*out, "vkGetPhysicalDeviceFeatures2");
    if (!i->gpdf2) i->gpdf2 = (PFN_vkGetPhysicalDeviceFeatures2)next_gipa(*out, "vkGetPhysicalDeviceFeatures2KHR");
    pthread_mutex_lock(&g_lock);
    read_env();
    i->next = g_insts; g_insts = i;
    pthread_mutex_unlock(&g_lock);
    return r;
}

static VKAPI_ATTR void VKAPI_CALL tiny_DestroyInstance(VkInstance instance, const VkAllocationCallbacks *cb) {
    void *key = key_of(instance);
    struct inst *i = inst_find(key);
    PFN_vkDestroyInstance next = i ? i->destroy : NULL;
    pthread_mutex_lock(&g_lock);
    for (struct inst **pp = &g_insts; *pp; pp = &(*pp)->next)
        if ((*pp)->key == key) { struct inst *dead = *pp; *pp = dead->next; free(dead); break; }
    pthread_mutex_unlock(&g_lock);
    if (next) next(instance, cb);
}

static VKAPI_ATTR VkResult VKAPI_CALL tiny_CreateDevice(VkPhysicalDevice pd, const VkDeviceCreateInfo *ci,
                                                        const VkAllocationCallbacks *cb, VkDevice *out) {
    VkLayerDeviceCreateInfo *chain = (VkLayerDeviceCreateInfo *)ci->pNext;
    while (chain && !(chain->sType == VK_STRUCTURE_TYPE_LOADER_DEVICE_CREATE_INFO && chain->function == VK_LAYER_LINK_INFO))
        chain = (VkLayerDeviceCreateInfo *)chain->pNext;
    if (!chain) return VK_ERROR_INITIALIZATION_FAILED;
    PFN_vkGetInstanceProcAddr next_gipa = chain->u.pLayerInfo->pfnNextGetInstanceProcAddr;
    PFN_vkGetDeviceProcAddr next_gdpa = chain->u.pLayerInfo->pfnNextGetDeviceProcAddr;
    chain->u.pLayerInfo = chain->u.pLayerInfo->pNext;

    struct inst *in = inst_find(key_of(pd));
    PFN_vkCreateDevice next_create = in ? (PFN_vkCreateDevice)next_gipa(in->handle, "vkCreateDevice") : NULL;
    if (!next_create) return VK_ERROR_INITIALIZATION_FAILED;

    /* fitur yang diminta aplikasi: lewat pEnabledFeatures (salinan lokal) atau VkPhysicalDeviceFeatures2 di pNext
     * (diubah di tempat lalu dipulihkan setelah panggilan, rantai pNext milik pemanggil tidak boleh berubah) */
    VkDeviceCreateInfo ci2 = *ci;
    VkPhysicalDeviceFeatures copy;
    VkPhysicalDeviceFeatures2 *f2 = NULL;
    VkPhysicalDeviceFeatures f2_saved;
    if (g_any && in && in->gpdf) {
        VkPhysicalDeviceFeatures real;
        memset(&real, 0, sizeof(real));
        in->gpdf(pd, &real);                                /* tanpa lapisan ini: nilai asli driver */
        if (ci->pEnabledFeatures) {
            copy = *ci->pEnabledFeatures;
            strip_unsupported(&copy, &real);
            ci2.pEnabledFeatures = &copy;
        } else {
            for (VkBaseOutStructure *s = (VkBaseOutStructure *)ci->pNext; s; s = s->pNext)
                if (s->sType == VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2) { f2 = (VkPhysicalDeviceFeatures2 *)s; break; }
            if (f2) {
                f2_saved = f2->features;
                strip_unsupported(&f2->features, &real);
            }
        }
    }

    if (g_debug) debug_create(ci);
    VkResult r = next_create(pd, &ci2, cb, out);
    if (f2) f2->features = f2_saved;
    if (g_debug) fprintf(stderr, "[tiny_features] vkCreateDevice -> %d\n", (int)r);
    if (r != VK_SUCCESS) return r;

    struct dev *d = calloc(1, sizeof(*d));
    if (!d) return r;
    d->key = key_of(*out);
    d->gdpa = next_gdpa;
    d->destroy = (PFN_vkDestroyDevice)next_gdpa(*out, "vkDestroyDevice");
    pthread_mutex_lock(&g_lock);
    d->next = g_devs; g_devs = d;
    pthread_mutex_unlock(&g_lock);
    return r;
}

static VKAPI_ATTR void VKAPI_CALL tiny_DestroyDevice(VkDevice device, const VkAllocationCallbacks *cb) {
    void *key = key_of(device);
    struct dev *d = dev_find(key);
    PFN_vkDestroyDevice next = d ? d->destroy : NULL;
    pthread_mutex_lock(&g_lock);
    for (struct dev **pp = &g_devs; *pp; pp = &(*pp)->next)
        if ((*pp)->key == key) { struct dev *dead = *pp; *pp = dead->next; free(dead); break; }
    pthread_mutex_unlock(&g_lock);
    if (next) next(device, cb);
}

/* ---- penyelesaian nama fungsi ---- */
static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL tiny_GetDeviceProcAddr(VkDevice device, const char *name) {
    if (!strcmp(name, "vkGetDeviceProcAddr")) return (PFN_vkVoidFunction)tiny_GetDeviceProcAddr;
    if (!strcmp(name, "vkDestroyDevice")) return (PFN_vkVoidFunction)tiny_DestroyDevice;
    struct dev *d = dev_find(key_of(device));
    return d && d->gdpa ? d->gdpa(device, name) : NULL;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL tiny_GetInstanceProcAddr(VkInstance instance, const char *name) {
    if (!strcmp(name, "vkGetInstanceProcAddr")) return (PFN_vkVoidFunction)tiny_GetInstanceProcAddr;
    if (!strcmp(name, "vkCreateInstance")) return (PFN_vkVoidFunction)tiny_CreateInstance;
    if (!strcmp(name, "vkDestroyInstance")) return (PFN_vkVoidFunction)tiny_DestroyInstance;
    if (!strcmp(name, "vkCreateDevice")) return (PFN_vkVoidFunction)tiny_CreateDevice;
    if (!strcmp(name, "vkGetDeviceProcAddr")) return (PFN_vkVoidFunction)tiny_GetDeviceProcAddr;
    if (!instance) return NULL;
    struct inst *i = inst_find(key_of(instance));
    if (!i || !i->gipa) return NULL;
    /* fungsi fitur hanya ditawarkan bila ada di bawah kita (instance Vulkan 1.0 tidak punya Features2) */
    if (!strcmp(name, "vkGetPhysicalDeviceFeatures")) return i->gpdf ? (PFN_vkVoidFunction)tiny_GetPhysicalDeviceFeatures : NULL;
    if (!strcmp(name, "vkGetPhysicalDeviceFeatures2") || !strcmp(name, "vkGetPhysicalDeviceFeatures2KHR"))
        return i->gpdf2 ? (PFN_vkVoidFunction)tiny_GetPhysicalDeviceFeatures2 : NULL;
    return i->gipa(instance, name);
}

TINY_EXPORT VKAPI_ATTR VkResult VKAPI_CALL vkNegotiateLoaderLayerInterfaceVersion(VkNegotiateLayerInterface *v) {
    if (!v || v->sType != LAYER_NEGOTIATE_INTERFACE_STRUCT) return VK_ERROR_INITIALIZATION_FAILED;
    if (v->loaderLayerInterfaceVersion > 2) v->loaderLayerInterfaceVersion = 2;
    v->pfnGetInstanceProcAddr = tiny_GetInstanceProcAddr;
    v->pfnGetDeviceProcAddr = tiny_GetDeviceProcAddr;
    v->pfnGetPhysicalDeviceProcAddr = NULL;
    return VK_SUCCESS;
}

/*
 * ICD Vortek guest, antarmuka loader v5: lapisan tipis di depan ICD Vortek 2.1 asli (aset vortek/libvulkan_vortek.so).
 *
 * ICD asli (prebuilt dari Winlator, tanpa sumber) hanya mengekspor dua fungsi dan SELALU menjawab antarmuka loader
 * versi 3, apa pun yang diminta loader. Loader Vulkan yang baru memperingatkan hal itu untuk driver Vulkan 1.1+
 * (Policy #LDP_DRIVER_7: "supports Vulkan 1.1, but only supports loader interface version 3").
 *
 * Shim ini dipasang di /usr/lib/libvulkan_vortek.so (path di manifest ICD), lalu memuat ICD asli yang disalin ke
 * /usr/lib/libvulkan_vortek_core.so dan meneruskan semua pemanggilan ke sana:
 *   - vk_icdNegotiateLoaderICDInterfaceVersion: menjawab min(versi loader, 5)
 *   - vk_icdGetInstanceProcAddr: diteruskan apa adanya ke ICD asli (semua fungsi Vulkan tetap milik ICD asli)
 *   - vk_icdGetPhysicalDeviceProcAddr (antarmuka v4+): NULL; ICD asli tidak punya fungsi level physical-device
 *     di luar yang sudah dikenal loader lewat vk_icdGetInstanceProcAddr
 *
 * Dukungan XCB (VK_KHR_xcb_surface): ICD asli hanya punya vkCreateXlibSurfaceKHR, padahal aplikasi berbasis xcb
 * (mis. Zed/gpui + wgpu, yang memberi handle jendela Xcb) tidak bisa membuat surface tanpa ekstensi itu. Shim:
 *   - menambahkan "VK_KHR_xcb_surface" ke vkEnumerateInstanceExtensionProperties (hanya bila ICD asli punya xlib)
 *   - vkCreateInstance: ekstensi xcb dibuang dari daftar yang diteruskan (diganti xlib bila belum ada); host sudah
 *     melewati ekstensi surface karena Android tidak punya WSI X11
 *   - vkCreateXcbSurfaceKHR -> vkCreateXlibSurfaceKHR milik ICD asli (yang hanya memakai id window, bukan Display)
 *   - vkGetPhysicalDeviceXcbPresentationSupportKHR -> VK_TRUE
 * Matikan dengan env TINY_VORTEK_NO_XCB=1.
 *
 * Sengaja TANPA header Vulkan (hanya typedef minimal) supaya bisa dibangun dengan cross compiler aarch64 saja.
 * Env TINY_VORTEK_CORE mengganti path ICD asli (uji); TINY_VORTEK_ICD_DEBUG=1 mencatat pemuatan ke stderr.
 * Dibangun oleh extra/vortek-icd-shim/build.sh.
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define SHIM_EXPORT __attribute__((visibility("default")))
#define SHIM_MAX_INTERFACE_VERSION 5
#define SHIM_VK_ERROR_INITIALIZATION_FAILED (-3)
#define SHIM_VK_ERROR_INCOMPATIBLE_DRIVER (-9)

#define SHIM_VK_ERROR_OUT_OF_HOST_MEMORY (-1)
#define SHIM_VK_INCOMPLETE 5
#define SHIM_STRUCTURE_TYPE_XLIB_SURFACE_CREATE_INFO_KHR 1000004000

#define DEFAULT_CORE "/usr/lib/libvulkan_vortek_core.so"
#define EXT_XCB "VK_KHR_xcb_surface"
#define EXT_XLIB "VK_KHR_xlib_surface"

typedef void (*shim_vkvoidfn)(void);
typedef shim_vkvoidfn (*shim_gipa_fn)(void *instance, const char *name);

static pthread_once_t g_once = PTHREAD_ONCE_INIT;
static void *g_core;
static shim_gipa_fn g_core_gipa;

static int debug_on(void) {
    const char *e = getenv("TINY_VORTEK_ICD_DEBUG");
    return e && *e && *e != '0';
}

static void load_core(void) {
    const char *path = getenv("TINY_VORTEK_CORE");
    if (!path || !*path) path = DEFAULT_CORE;
    /* RTLD_LOCAL: simbol util ICD asli (ArrayList_*, RingBuffer_*, ...) tidak bocor ke aplikasi guest */
    g_core = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (!g_core) {
        fprintf(stderr, "[tiny] vortek icd shim: gagal memuat %s: %s\n", path, dlerror());
        return;
    }
    g_core_gipa = (shim_gipa_fn)dlsym(g_core, "vk_icdGetInstanceProcAddr");
    if (!g_core_gipa) {
        fprintf(stderr, "[tiny] vortek icd shim: %s tidak punya vk_icdGetInstanceProcAddr\n", path);
        dlclose(g_core);
        g_core = NULL;
        return;
    }
    if (debug_on()) fprintf(stderr, "[tiny] vortek icd shim: ICD asli dimuat dari %s\n", path);
}

static int core_ready(void) {
    pthread_once(&g_once, load_core);
    return g_core_gipa != NULL;
}

/* ---- Struktur minimal (tata letak identik dengan header Vulkan) ---- */
typedef struct { char extensionName[256]; uint32_t specVersion; } shim_ext_props;
typedef struct {
    int sType; const void *pNext; uint32_t flags; const void *pApplicationInfo;
    uint32_t enabledLayerCount; const char *const *ppEnabledLayerNames;
    uint32_t enabledExtensionCount; const char *const *ppEnabledExtensionNames;
} shim_instance_ci;
typedef struct { int sType; const void *pNext; uint32_t flags; void *connection; uint32_t window; } shim_xcb_ci;
typedef struct { int sType; const void *pNext; uint32_t flags; void *dpy; unsigned long window; } shim_xlib_ci;

typedef int (*fn_enum_inst_ext)(const char *, uint32_t *, shim_ext_props *);
typedef int (*fn_create_instance)(const shim_instance_ci *, const void *, void **);
typedef int (*fn_create_xlib_surface)(void *, const shim_xlib_ci *, const void *, uint64_t *);

static int xcb_disabled(void) {
    const char *e = getenv("TINY_VORTEK_NO_XCB");
    return e && *e && *e != '0';
}

static int shim_vkEnumerateInstanceExtensionProperties(const char *layer, uint32_t *count, shim_ext_props *props) {
    if (!core_ready()) return SHIM_VK_ERROR_INITIALIZATION_FAILED;
    fn_enum_inst_ext core = (fn_enum_inst_ext)g_core_gipa(NULL, "vkEnumerateInstanceExtensionProperties");
    if (!core) return SHIM_VK_ERROR_INITIALIZATION_FAILED;
    if (layer || !count || xcb_disabled()) return core(layer, count, props);

    uint32_t n = 0;
    int r = core(NULL, &n, NULL);
    if (r != 0) return r;
    shim_ext_props *all = calloc((size_t)n + 1, sizeof(*all));
    if (!all) return SHIM_VK_ERROR_OUT_OF_HOST_MEMORY;
    uint32_t got = n;
    r = core(NULL, &got, all);
    if (r != 0 && r != SHIM_VK_INCOMPLETE) { free(all); return r; }
    n = got;

    int hasXlib = 0, hasXcb = 0;
    for (uint32_t i = 0; i < n; i++) {
        if (!strcmp(all[i].extensionName, EXT_XLIB)) hasXlib = 1;
        if (!strcmp(all[i].extensionName, EXT_XCB)) hasXcb = 1;
    }
    if (hasXlib && !hasXcb) {
        strncpy(all[n].extensionName, EXT_XCB, sizeof(all[n].extensionName) - 1);
        all[n].specVersion = 6;
        n++;
    }

    if (!props) { *count = n; free(all); return 0; }
    uint32_t out = *count < n ? *count : n;
    memcpy(props, all, (size_t)out * sizeof(*all));
    *count = out;
    free(all);
    return out < n ? SHIM_VK_INCOMPLETE : 0;
}

static int shim_vkCreateInstance(const shim_instance_ci *ci, const void *alloc, void **instance) {
    if (!core_ready()) return SHIM_VK_ERROR_INITIALIZATION_FAILED;
    fn_create_instance core = (fn_create_instance)g_core_gipa(NULL, "vkCreateInstance");
    if (!core) return SHIM_VK_ERROR_INITIALIZATION_FAILED;
    if (!ci || !ci->enabledExtensionCount || !ci->ppEnabledExtensionNames) return core(ci, alloc, instance);

    int hasXcb = 0, hasXlib = 0;
    for (uint32_t i = 0; i < ci->enabledExtensionCount; i++) {
        if (!strcmp(ci->ppEnabledExtensionNames[i], EXT_XCB)) hasXcb = 1;
        if (!strcmp(ci->ppEnabledExtensionNames[i], EXT_XLIB)) hasXlib = 1;
    }
    if (!hasXcb) return core(ci, alloc, instance);

    /* Host/ICD asli hanya mengenal xlib: buang xcb, pastikan xlib ada. */
    const char **names = malloc(((size_t)ci->enabledExtensionCount + 1) * sizeof(*names));
    if (!names) return SHIM_VK_ERROR_OUT_OF_HOST_MEMORY;
    uint32_t n = 0;
    for (uint32_t i = 0; i < ci->enabledExtensionCount; i++)
        if (strcmp(ci->ppEnabledExtensionNames[i], EXT_XCB) != 0) names[n++] = ci->ppEnabledExtensionNames[i];
    if (!hasXlib) names[n++] = EXT_XLIB;
    shim_instance_ci copy = *ci;
    copy.enabledExtensionCount = n;
    copy.ppEnabledExtensionNames = names;
    int r = core(&copy, alloc, instance);
    free(names);
    if (debug_on()) fprintf(stderr, "[tiny] vortek icd shim: vkCreateInstance xcb->xlib hasil=%d\n", r);
    return r;
}

static int shim_vkCreateXcbSurfaceKHR(void *instance, const shim_xcb_ci *ci, const void *alloc, uint64_t *surface) {
    if (!ci || !surface || !core_ready()) return SHIM_VK_ERROR_INITIALIZATION_FAILED;
    fn_create_xlib_surface core = (fn_create_xlib_surface)g_core_gipa(instance, "vkCreateXlibSurfaceKHR");
    if (!core) return SHIM_VK_ERROR_INITIALIZATION_FAILED;
    /* ICD asli tidak memakai libX11: dpy tidak pernah dibuka, hanya id window yang diteruskan ke host. */
    shim_xlib_ci x = {SHIM_STRUCTURE_TYPE_XLIB_SURFACE_CREATE_INFO_KHR, NULL, 0, ci->connection, (unsigned long)ci->window};
    int r = core(instance, &x, alloc, surface);
    if (debug_on()) fprintf(stderr, "[tiny] vortek icd shim: vkCreateXcbSurfaceKHR window=0x%x -> xlib hasil=%d\n", ci->window, r);
    return r;
}

static uint32_t shim_vkGetPhysicalDeviceXcbPresentationSupportKHR(void *physicalDevice, uint32_t queueFamilyIndex,
                                                                  void *connection, uint32_t visualId) {
    (void)physicalDevice; (void)queueFamilyIndex; (void)connection; (void)visualId;
    return 1; /* VK_TRUE: Turnip/Vortek mendukung present dari queue grafis */
}

static shim_vkvoidfn shim_override(void *instance, const char *name) {
    if (!instance) {
        if (!strcmp(name, "vkEnumerateInstanceExtensionProperties")) return (shim_vkvoidfn)shim_vkEnumerateInstanceExtensionProperties;
        if (!strcmp(name, "vkCreateInstance")) return (shim_vkvoidfn)shim_vkCreateInstance;
        return NULL;
    }
    if (xcb_disabled()) return NULL;
    if (!strcmp(name, "vkCreateXcbSurfaceKHR")) return (shim_vkvoidfn)shim_vkCreateXcbSurfaceKHR;
    if (!strcmp(name, "vkGetPhysicalDeviceXcbPresentationSupportKHR")) return (shim_vkvoidfn)shim_vkGetPhysicalDeviceXcbPresentationSupportKHR;
    return NULL;
}

SHIM_EXPORT int vk_icdNegotiateLoaderICDInterfaceVersion(uint32_t *supportedVersion) {
    if (!supportedVersion) return SHIM_VK_ERROR_INITIALIZATION_FAILED;
    if (!core_ready()) return SHIM_VK_ERROR_INCOMPATIBLE_DRIVER;
    if (*supportedVersion > SHIM_MAX_INTERFACE_VERSION) *supportedVersion = SHIM_MAX_INTERFACE_VERSION;
    if (debug_on()) fprintf(stderr, "[tiny] vortek icd shim: antarmuka loader v%u\n", *supportedVersion);
    return 0;
}

SHIM_EXPORT shim_vkvoidfn vk_icdGetInstanceProcAddr(void *instance, const char *name) {
    if (!name || !core_ready()) return NULL;
    shim_vkvoidfn over = shim_override(instance, name);
    if (over) return over;
    return g_core_gipa(instance, name);
}

SHIM_EXPORT shim_vkvoidfn vk_icdGetPhysicalDeviceProcAddr(void *instance, const char *name) {
    (void)instance; (void)name;
    return NULL;
}
